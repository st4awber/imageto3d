package com.zhongguan.imageto3d.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhongguan.imageto3d.modeldownload.DownloadError
import com.zhongguan.imageto3d.modeldownload.DownloadScheduler
import com.zhongguan.imageto3d.modeldownload.DownloadState
import com.zhongguan.imageto3d.modeldownload.ModelManifest
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import com.zhongguan.imageto3d.modeldownload.StorageGuard
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SettingsUiState(
    val manifest: ModelManifest? = null,
    val download: DownloadState = DownloadState.Idle,
    val cachedBytes: Long = 0L,
    val manifestError: String? = null,
    val storageFreeBytes: Long = 0L,
    val backgroundActive: Boolean = false,
)

class SettingsViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = ModelRepository(app)
    private val scheduler = DownloadScheduler(app)
    private val _ui = MutableStateFlow(SettingsUiState())
    val ui: StateFlow<SettingsUiState> = _ui.asStateFlow()

    private var downloadJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val free = StorageGuard.freeBytes(repo.modelsRoot())
            try {
                val manifest = repo.loadManifest()
                val missing = repo.verify(manifest)
                val cached = repo.cachedBytes()
                _ui.value = _ui.value.copy(
                    manifest = manifest,
                    cachedBytes = cached,
                    manifestError = null,
                    storageFreeBytes = free,
                    download = if (missing.isEmpty()) DownloadState.Installed else DownloadState.Idle,
                )
            } catch (e: Exception) {
                _ui.value = _ui.value.copy(
                    manifestError = e.message ?: "清单读取失败",
                    storageFreeBytes = free,
                )
            }
        }
    }

    /** 前台下载：用户在设置页盯着进度时使用。 */
    fun startDownload() {
        val manifest = _ui.value.manifest ?: return
        if (downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch {
            repo.download(manifest).collect { s ->
                _ui.value = _ui.value.copy(download = s)
                if (s is DownloadState.Installed) {
                    _ui.value = _ui.value.copy(cachedBytes = repo.cachedBytes())
                }
            }
        }
    }

    /** 后台下载：切后台/锁屏仍继续，进程被回收后靠 .part 幂等续传。 */
    fun startBackgroundDownload() {
        scheduler.start()
        _ui.value = _ui.value.copy(backgroundActive = true)
    }

    fun cancelDownload() {
        repo.cancel()
        downloadJob?.cancel()
        downloadJob = null
        scheduler.cancel()
        _ui.value = _ui.value.copy(download = DownloadState.Cancelled, backgroundActive = false)
    }

    fun clearCache() {
        viewModelScope.launch {
            downloadJob?.cancel()
            downloadJob = null
            scheduler.cancel()
            repo.clearCache()
            refresh()
        }
    }

    fun errorText(error: DownloadError): String = when (error) {
        is DownloadError.Network -> "网络错误（HTTP ${error.httpCode ?: "-"}）：${error.reason}"
        is DownloadError.Sha256Mismatch -> "校验失败：${error.fileName}"
        is DownloadError.SizeMismatch -> "文件大小不符：${error.fileName}"
        is DownloadError.StorageInsufficient ->
            "存储不足：需要 ${formatBytes(error.needBytes)}，可用 ${formatBytes(error.freeBytes)}"
        is DownloadError.ManifestInvalid -> "清单无效：${error.reason}"
        is DownloadError.Cancelled -> "已取消"
        is DownloadError.Unknown -> "未知错误：${error.reason}"
    }

    companion object {
        fun formatBytes(b: Long): String = when {
            b >= 1L shl 30 -> String.format("%.2f GB", b / (1L shl 30).toDouble())
            b >= 1L shl 20 -> String.format("%.1f MB", b / (1L shl 20).toDouble())
            b >= 1L shl 10 -> String.format("%.1f KB", b / (1L shl 10).toDouble())
            else -> "$b B"
        }
    }
}
