package com.zhongguan.imageto3d.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhongguan.imageto3d.modeldownload.ManifestValidator
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import com.zhongguan.imageto3d.modeldownload.StorageGuard
import com.zhongguan.imageto3d.ui.settings.SettingsViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 模型就绪状态。首页与设置页共享同一个 ViewModel，保证跨页刷新。 */
enum class ModelState { UNKNOWN, READY, MISSING, INVALID }

data class ModelStatus(
    val state: ModelState = ModelState.UNKNOWN,
    val sizeText: String = "",
    val errorText: String? = null,
)

/**
 * 单一真相源：模型是否可用。
 *
 * 之前把状态存在导航层的局部 remember 里，导致「设置页返回后首页不刷新」。
 * 改为 Activity 级 ViewModel 后，任一页刷新都会同步到另一页。
 */
class ModelStateViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = ModelRepository(app)
    private val _status = MutableStateFlow(ModelStatus())
    val status: StateFlow<ModelStatus> = _status.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            try {
                val manifest = repo.loadManifest()
                val missing = repo.verify(manifest)
                _status.value = ModelStatus(
                    state = if (missing.isEmpty()) ModelState.READY else ModelState.MISSING,
                    sizeText = SettingsViewModel.formatBytes(manifest.totalBytes),
                )
            } catch (e: ManifestValidator.InvalidManifest) {
                _status.value = ModelStatus(state = ModelState.INVALID, errorText = e.message)
            } catch (e: IllegalArgumentException) {
                _status.value = ModelStatus(state = ModelState.INVALID, errorText = e.message)
            } catch (e: Exception) {
                _status.value = ModelStatus(
                    state = ModelState.INVALID,
                    errorText = e.message ?: "清单读取失败",
                )
            }
        }
    }

    fun freeSpaceText(): String = SettingsViewModel.formatBytes(StorageGuard.freeBytes(repo.modelsRoot()))
}
