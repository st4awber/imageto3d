package com.zhongguan.imageto3d.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhongguan.imageto3d.export.ExportOutcome
import com.zhongguan.imageto3d.export.SceneExporter
import com.zhongguan.imageto3d.inference.GenerationStats
import com.zhongguan.imageto3d.inference.Scene3D
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 生成结果的内存持有者 + 导出入口。
 *
 * 为什么不走导航参数：一个 26.8 万顶点的网格约 14.7 MB，
 * 序列化进 Bundle 会远超 TransactionTooLargeException 的阈值。
 * 用 Activity 级 ViewModel 传递引用，预览页直接读取同一份对象。
 */
class SceneHolder(app: Application) : AndroidViewModel(app) {

    data class Result(
        val scene: Scene3D,
        val stats: GenerationStats,
        val sourcePath: String,
    )

    /** 导出进度与结果。 */
    sealed interface ExportState {
        data object Idle : ExportState
        data object Exporting : ExportState
        data class Done(val outcome: ExportOutcome.Saved) : ExportState
        data class Failed(val reason: String) : ExportState
    }

    private val exporter = SceneExporter(app.applicationContext)
    private val history = com.zhongguan.imageto3d.export.ExportHistory(app.applicationContext)

    /** 导出历史（最新在前）。 */
    val exportHistory: StateFlow<List<com.zhongguan.imageto3d.export.ExportRecord>> =
        history.records.stateIn(
            viewModelScope,
            kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000),
            emptyList(),
        )

    fun clearHistory() {
        viewModelScope.launch { history.clear() }
    }

    private val _result = MutableStateFlow<Result?>(null)
    val result: StateFlow<Result?> = _result.asStateFlow()

    private val _exportState = MutableStateFlow<ExportState>(ExportState.Idle)
    val exportState: StateFlow<ExportState> = _exportState.asStateFlow()

    fun put(scene: Scene3D, stats: GenerationStats, sourcePath: String) {
        _result.value = Result(scene, stats, sourcePath)
        _exportState.value = ExportState.Idle
    }

    /** 该场景将导出的格式（用于按钮文案）。 */
    fun formatLabel(): String = when (_result.value?.scene) {
        is Scene3D.Mesh -> "GLB"
        is Scene3D.Points -> "PLY"
        null -> "—"
    }

    fun export() {
        val current = _result.value ?: return
        if (_exportState.value is ExportState.Exporting) return
        viewModelScope.launch {
            _exportState.value = ExportState.Exporting
            val outcome = exporter.export(current.scene)
            _exportState.value = when (outcome) {
                is ExportOutcome.Saved -> ExportState.Done(outcome)
                is ExportOutcome.Failure -> ExportState.Failed(outcome.reason)
            }
        }
    }

    fun resetExportState() {
        _exportState.value = ExportState.Idle
    }

    fun clear() {
        _result.value = null
        _exportState.value = ExportState.Idle
    }
}
