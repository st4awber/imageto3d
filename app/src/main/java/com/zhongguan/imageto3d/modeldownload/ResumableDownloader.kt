package com.zhongguan.imageto3d.modeldownload

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 断点续传下载器。
 *
 * 关键设计：
 *  1. 先写 `<name>.part`，校验通过后才原子改名 —— 断电/杀进程不会留下"看起来完整"的坏文件。
 *  2. 重进时若 `.part` 存在则用 HTTP Range 从断点续传；服务端不支持 Range 时从头重下。
 *  3. 已存在且 SHA256 匹配的最终文件直接跳过 —— 幂等，可反复调用。
 *  4. 取消：协程取消在读写块边界生效；取消后 `.part` 保留，下次可续传。
 */
class ResumableDownloader(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val maxRetries: Int = 3,
    private val freeSpaceProbe: StorageGuard.FreeSpaceProbe = StorageGuard.androidProbe,
    /**
     * 外部取消信号。用于 WorkManager 取消等场景：协程取消只在阻塞 IO 块边界生效，
     * 而 WorkManager 的 isStopped 需要轮询，故提供显式布尔信号供宿主桥接。
     */
    private val externalCancel: (() -> Boolean)? = null,
) {

    private val cancelFlag = AtomicBoolean(false)

    fun cancel() {
        cancelFlag.set(true)
    }

    /** 任一取消信号生效即视为取消。 */
    private fun isCancelled(): Boolean = cancelFlag.get() || externalCancel?.invoke() == true

    fun download(manifest: ModelManifest, targetDir: File): Flow<DownloadState> = flow {
        // 仅重置内部标志；外部信号由宿主（如 WorkManager）负责生命周期
        cancelFlag.set(false)
        if (!targetDir.exists()) targetDir.mkdirs()

        // 1) 完整性检查（幂等入口）
        if (isCancelled()) {
            emit(DownloadState.Cancelled)
            return@flow
        }

        val missing = mutableListOf<ModelFileEntry>()
        manifest.files.forEachIndexed { index, entry ->
            currentCoroutineContext().ensureActive()
            emit(DownloadState.Checking(index, manifest.files.size, entry.name))
            if (!isIntact(File(targetDir, entry.name), entry)) missing += entry
        }

        if (missing.isEmpty()) {
            emit(DownloadState.Installed)
            return@flow
        }

        // 2) 存储检查
        val storage = StorageGuard.requireForDownload(
            missing.sumOf { it.sizeBytes },
            targetDir,
            freeSpaceProbe,
        )
        if (!storage.ok) {
            emit(DownloadState.Failed(DownloadError.StorageInsufficient(storage.needBytes, storage.freeBytes)))
            return@flow
        }

        // 3) 逐文件下载
        for (entry in manifest.files) {
            currentCoroutineContext().ensureActive()
            if (isCancelled()) {
                emit(DownloadState.Cancelled)
                return@flow
            }
            val finalFile = File(targetDir, entry.name)
            if (isIntact(finalFile, entry)) continue

            val index = manifest.files.indexOf(entry)
            val result = withRetry(entry, targetDir, index, manifest.files.size) { fileIndex ->
                transferWithProgress(fileIndex, manifest.files.size, entry, targetDir)
            }

            when (result) {
                is FileResult.Ok -> Unit
                is FileResult.Cancelled -> {
                    emit(DownloadState.Cancelled)
                    return@flow
                }
                is FileResult.Fail -> {
                    emit(DownloadState.Failed(result.error))
                    return@flow
                }
            }

            emit(DownloadState.Verifying(index, manifest.files.size, entry.name))
            if (!isIntact(finalFile, entry)) {
                val actual = if (finalFile.exists()) Sha256.ofFile(finalFile) else "MISSING"
                finalFile.delete()
                emit(DownloadState.Failed(DownloadError.Sha256Mismatch(entry.name, entry.sha256, actual)))
                return@flow
            }
        }

        emit(DownloadState.Installed)
    }.flowOn(Dispatchers.IO)

    private sealed interface FileResult {
        data object Ok : FileResult

        /**
         * 取消与失败必须区分：UI 上"已取消"和"下载失败"是完全不同的语义，
         * 混在一起会让用户以为出了错误。因此单列一个结果类型。
         */
        data object Cancelled : FileResult
        data class Fail(val error: DownloadError) : FileResult
    }

    private suspend fun withRetry(
        entry: ModelFileEntry,
        targetDir: File,
        index: Int,
        count: Int,
        block: suspend (Int) -> FileResult,
    ): FileResult {
        var last: DownloadError? = null
        for (attempt in 0..maxRetries) {
            if (isCancelled()) return FileResult.Cancelled
            try {
                val r = block(index)
                if (r is FileResult.Ok) return r
                if (r is FileResult.Cancelled) return r
                last = (r as FileResult.Fail).error
                if (!last.retryable) return r
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                last = DownloadError.Network(null, e.message ?: "IO 错误")
            } catch (e: Exception) {
                last = DownloadError.Unknown(e.message ?: e::class.java.simpleName)
            }
            if (attempt < maxRetries) delay(1000L * (attempt + 1))
        }
        return FileResult.Fail(last ?: DownloadError.Unknown("下载失败"))
    }

    /** 单次传输，进度直接 emit 到 flow 作用域。 */
    private suspend fun FlowCollector<DownloadState>.transferWithProgress(
        index: Int,
        count: Int,
        entry: ModelFileEntry,
        targetDir: File,
    ): FileResult {
        val partFile = File(targetDir, entry.name + ".part")
        val finalFile = File(targetDir, entry.name)
        val existing = if (partFile.exists()) partFile.length() else 0L

        val conn = (URL(entry.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("Accept-Encoding", "identity")
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }

        try {
            val code = conn.responseCode
            if (code !in listOf(HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL)) {
                return FileResult.Fail(DownloadError.Network(code, conn.responseMessage ?: "HTTP $code"))
            }
            val resumed = existing > 0 && code == HttpURLConnection.HTTP_PARTIAL
            val startOffset = if (resumed) existing else 0L
            if (!resumed) partFile.delete()

            var written = startOffset
            var lastEmit = 0L
            var lastTime = System.currentTimeMillis()
            var rate = 0L
            val buf = ByteArray(64 * 1024)

            RandomAccessFile(partFile, "rw").use { raf ->
                raf.setLength(startOffset)
                raf.seek(startOffset)
                conn.inputStream.use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (isCancelled()) return FileResult.Cancelled
                        val n = input.read(buf)
                        if (n <= 0) break
                        raf.write(buf, 0, n)
                        written += n

                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 200) {
                            val dt = (now - lastTime).coerceAtLeast(1)
                            rate = ((written - lastEmit) * 1000L) / dt
                            lastEmit = written
                            lastTime = now
                            emit(
                                DownloadState.Downloading(
                                    fileIndex = index,
                                    fileCount = count,
                                    fileName = entry.name,
                                    bytesDone = written,
                                    bytesTotal = entry.sizeBytes,
                                    bytesPerSec = rate,
                                    resumed = resumed,
                                ),
                            )
                        }
                    }
                }
            }

            if (written != entry.sizeBytes) {
                return FileResult.Fail(DownloadError.SizeMismatch(entry.name, entry.sizeBytes, written))
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            emit(
                DownloadState.Downloading(
                    fileIndex = index,
                    fileCount = count,
                    fileName = entry.name,
                    bytesDone = written,
                    bytesTotal = entry.sizeBytes,
                    bytesPerSec = rate,
                    resumed = resumed,
                ),
            )
            return FileResult.Ok
        } finally {
            conn.disconnect()
        }
    }

    private fun isIntact(file: File, entry: ModelFileEntry): Boolean =
        file.exists() && file.length() == entry.sizeBytes && Sha256.ofFile(file) == entry.sha256

    /** 完整性复检：返回缺失或损坏的文件名列表。 */
    suspend fun verifyAll(manifest: ModelManifest, targetDir: File): List<String> =
        manifest.files.filterNot { isIntact(File(targetDir, it.name), it) }.map { it.name }
}
