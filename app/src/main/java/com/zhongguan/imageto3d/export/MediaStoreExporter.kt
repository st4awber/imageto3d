package com.zhongguan.imageto3d.export

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 导出到系统 Downloads。
 *
 * 路径：`Download/ImageTo3D/imageto3d_yyyyMMdd_HHmmss.ply|glb`
 *
 * 用 MediaStore 而不是 SAF：一次点击即保存，文件在系统「下载」里可见。
 * 写入流程：`IS_PENDING=1` → 写入 → `IS_PENDING=0`，避免半成品被索引。
 *
 * API 26–28 没有 RELATIVE_PATH，降级为直写公共 Downloads 目录
 * （需要 WRITE_EXTERNAL_STORAGE，manifest 里已声明 maxSdkVersion=28）。
 */
class MediaStoreExporter(private val context: Context) {

    fun buildFileName(format: ExportFormat, when_: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(when_)
        return "imageto3d_$stamp.${format.extension}"
    }

    /**
     * 写入 Downloads。
     *
     * @param write 写入回调，由调用方提供具体格式的 writer
     */
    fun save(
        format: ExportFormat,
        fileName: String,
        write: (java.io.OutputStream) -> Unit,
    ): ExportOutcome {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(format, fileName, write)
        } else {
            saveLegacy(format, fileName, write)
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun saveViaMediaStore(
        format: ExportFormat,
        fileName: String,
        write: (java.io.OutputStream) -> Unit,
    ): ExportOutcome {
        val relativePath = Environment.DIRECTORY_DOWNLOADS + "/" + SUB_DIR
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, format.mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        val uri: Uri = try {
            resolver.insert(collection, values) ?: return ExportOutcome.Failure("无法在 Downloads 创建文件")
        } catch (e: Exception) {
            Log.e(TAG, "insert failed", e)
            return ExportOutcome.Failure("创建文件失败：${e.message}", e)
        }

        return try {
            var bytes = 0L
            resolver.openOutputStream(uri)?.use { os ->
                val counting = CountingOutputStream(os)
                write(counting)
                counting.flush()
                bytes = counting.count
            } ?: return ExportOutcome.Failure("无法打开输出流")

            // 置为非 pending，让文件对用户可见
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)

            ExportOutcome.Saved(
                uri = uri,
                displayPath = relativePath + "/" + fileName,
                bytes = bytes,
                format = format,
            )
        } catch (e: Exception) {
            Log.e(TAG, "write failed", e)
            // 失败时删除半成品
            runCatching { resolver.delete(uri, null, null) }
            ExportOutcome.Failure("写入失败：${e.message}", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        format: ExportFormat,
        fileName: String,
        write: (java.io.OutputStream) -> Unit,
    ): ExportOutcome {
        return try {
            val dir = java.io.File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                SUB_DIR,
            )
            if (!dir.exists() && !dir.mkdirs()) {
                return ExportOutcome.Failure("无法创建目录：${dir.absolutePath}")
            }
            var target = java.io.File(dir, fileName)
            // 重名时加后缀
            var i = 1
            while (target.exists()) {
                val base = fileName.substringBeforeLast(".")
                val ext = fileName.substringAfterLast(".")
                target = java.io.File(dir, "${base}_$i.$ext")
                i++
            }
            var bytes = 0L
            target.outputStream().use { os ->
                val counting = CountingOutputStream(os)
                write(counting)
                counting.flush()
                bytes = counting.count
            }
            ExportOutcome.Saved(
                uri = Uri.fromFile(target),
                displayPath = "Download/" + SUB_DIR + "/" + target.name,
                bytes = bytes,
                format = format,
            )
        } catch (e: Exception) {
            Log.e(TAG, "legacy write failed", e)
            ExportOutcome.Failure("写入失败：${e.message}", e)
        }
    }

    /** 统计已写入字节数，用于结果提示。 */
    private class CountingOutputStream(private val delegate: java.io.OutputStream) :
        java.io.OutputStream() {
        var count: Long = 0
            private set

        override fun write(b: Int) {
            delegate.write(b)
            count++
        }

        override fun write(b: ByteArray) {
            delegate.write(b)
            count += b.size
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    private companion object {
        const val TAG = "ImageTo3D"
        const val SUB_DIR = "ImageTo3D"
    }
}
