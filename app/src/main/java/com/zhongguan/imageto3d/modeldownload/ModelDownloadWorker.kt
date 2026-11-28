package com.zhongguan.imageto3d.modeldownload

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf

/**
 * 后台模型下载。
 *
 * 用 WorkManager 是为了满足三条要求：
 *  1. 用户切到后台/锁屏后下载继续；
 *  2. 进程被系统回收后，重新调度时借助 `.part` + SHA256 幂等续传；
 *  3. 用户取消时能通过 `isStopped` 协同取消（而不是被直接杀掉）。
 *
 * 注意：WorkManager 的取消是「请求式」的，阻塞 IO 不会立刻中断，
 * 因此把 `isStopped` 桥接成下载器的 externalCancel 信号，在读写块边界尽快退出。
 */
class ModelDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val repo = ModelRepository(applicationContext)

        val manifest = try {
            repo.loadManifest()
        } catch (e: Exception) {
            return Result.failure(workDataOf(KEY_ERROR to (e.message ?: "清单无效")))
        }

        // isStopped 桥接为外部取消信号：WorkManager 的取消是请求式的，
        // 阻塞 IO 不会立刻中断，需要我们在读写块边界主动退出。
        val downloader = ResumableDownloader(externalCancel = { isStopped })
        val dir = repo.modelDir(manifest).apply { mkdirs() }

        var last: DownloadState = DownloadState.Idle
        try {
            downloader.download(manifest, dir).collect { state ->
                last = state
                if (isStopped) {
                    downloader.cancel()
                    return@collect
                }
                if (state is DownloadState.Downloading) {
                    setProgress(
                        workDataOf(
                            KEY_DONE to state.bytesDone,
                            KEY_TOTAL to state.bytesTotal,
                            KEY_FILE to state.fileName,
                        ),
                    )
                }
            }
        } catch (e: Exception) {
            return Result.retry()
        }

        return when (val s = last) {
            is DownloadState.Installed -> Result.success()
            is DownloadState.Failed -> when {
                !s.error.retryable -> Result.failure(workDataOf(KEY_ERROR to s.error.code))
                runAttemptCount < 3 -> Result.retry()
                else -> Result.failure(workDataOf(KEY_ERROR to s.error.code))
            }
            is DownloadState.Cancelled -> Result.failure(workDataOf(KEY_ERROR to "E_CANCELLED"))
            else -> Result.retry()
        }
    }

    companion object {
        const val UNIQUE_NAME = "model-download"
        const val KEY_DONE = "bytes_done"
        const val KEY_TOTAL = "bytes_total"
        const val KEY_FILE = "file"
        const val KEY_ERROR = "error"
    }
}
