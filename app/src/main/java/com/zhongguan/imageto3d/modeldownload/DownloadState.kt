package com.zhongguan.imageto3d.modeldownload

/** 下载状态机。UI 只消费该类型，不解析字符串。 */
sealed interface DownloadState {
    data object Idle : DownloadState

    /** 校验本地已有文件（幂等入口：已就绪则不下载）。 */
    data class Checking(val fileIndex: Int, val fileCount: Int, val fileName: String) : DownloadState

    data class Downloading(
        val fileIndex: Int,
        val fileCount: Int,
        val fileName: String,
        val bytesDone: Long,
        val bytesTotal: Long,
        val bytesPerSec: Long,
        val resumed: Boolean,
    ) : DownloadState {
        val overallFraction: Float
            get() = if (bytesTotal <= 0) 0f else (bytesDone.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f)
    }

    data class Verifying(val fileIndex: Int, val fileCount: Int, val fileName: String) : DownloadState

    data object Installed : DownloadState

    data class Failed(val error: DownloadError) : DownloadState

    data object Cancelled : DownloadState
}

/** 封闭错误集。retryable 决定 UI 是否显示"重试"。 */
sealed class DownloadError(val code: String, val retryable: Boolean) {
    class Network(val httpCode: Int?, val reason: String) : DownloadError("E_NET", retryable = true)
    class Sha256Mismatch(val fileName: String, val expected: String, val actual: String) :
        DownloadError("E_SHA", retryable = true)
    class SizeMismatch(val fileName: String, val expected: Long, val actual: Long) :
        DownloadError("E_SIZE", retryable = true)
    class StorageInsufficient(val needBytes: Long, val freeBytes: Long) :
        DownloadError("E_STORAGE", retryable = false)
    class ManifestInvalid(val reason: String) : DownloadError("E_MANIFEST", retryable = false)
    class Cancelled : DownloadError("E_CANCELLED", retryable = true)
    class Unknown(val reason: String) : DownloadError("E_UNKNOWN", retryable = true)
}
