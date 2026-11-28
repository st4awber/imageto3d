package com.zhongguan.imageto3d.ui.generating

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhongguan.imageto3d.inference.EngineRegistry
import com.zhongguan.imageto3d.inference.GenerationError
import com.zhongguan.imageto3d.inference.GenerationProgress
import com.zhongguan.imageto3d.inference.GenerationRequest
import com.zhongguan.imageto3d.inference.GenerationResult
import com.zhongguan.imageto3d.inference.GenerationMode
import com.zhongguan.imageto3d.inference.GenerationStats
import com.zhongguan.imageto3d.inference.SelectionHint
import com.zhongguan.imageto3d.inference.OutputTarget
import com.zhongguan.imageto3d.inference.Scene3D
import com.zhongguan.imageto3d.inference.Stage
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** 生成页 UI 状态。 */
sealed interface GeneratingUiState {
    data object Idle : GeneratingUiState

    data class Running(
        val stage: Stage,
        val fraction: Float,
        val note: String?,
        val log: List<String>,
        val elapsedMs: Long,
    ) : GeneratingUiState

    data class Ready(
        val scene: Scene3D,
        val stats: GenerationStats,
        val sourcePath: String,
    ) : GeneratingUiState

    data class Error(val error: GenerationError) : GeneratingUiState
    data object Cancelled : GeneratingUiState
}

class GeneratingViewModel(app: Application) : AndroidViewModel(app) {

    private val context = app.applicationContext
    private val repository = ModelRepository(context)
    private val _state = MutableStateFlow<GeneratingUiState>(GeneratingUiState.Idle)
    val state: StateFlow<GeneratingUiState> = _state.asStateFlow()

    private var job: Job? = null

    fun start(
        sourcePath: String,
        target: OutputTarget = OutputTarget.MESH,
        mode: GenerationMode = GenerationMode.SCENE,
        selection: SelectionHint? = null,
    ) {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            val startAt = System.currentTimeMillis()
            val log = mutableListOf<String>()

            _state.value = GeneratingUiState.Running(
                stage = Stage.PREPROCESS,
                fraction = 0f,
                note = "准备中",
                log = log.toList(),
                elapsedMs = 0,
            )

            val engine = try {
                EngineRegistry.create(context, repository)
            } catch (e: Throwable) {
                _state.value = GeneratingUiState.Error(
                    GenerationError.Unknown(e.message ?: "引擎初始化失败"),
                )
                return@launch
            }

            try {
                val request = GenerationRequest(
                    sourceUri = Uri.fromFile(File(sourcePath)),
                    meshStride = 1,
                    outputTarget = target,
                    mode = mode,
                    selection = selection,
                )
                val result = engine.generate(request) { p ->
                    when (p) {
                        is GenerationProgress.Running -> {
                            val note = p.note
                            if (note != null && log.lastOrNull() != note) {
                                log.add(note)
                            }
                            _state.value = GeneratingUiState.Running(
                                stage = p.stage,
                                fraction = p.fraction,
                                note = note,
                                log = log.toList(),
                                elapsedMs = System.currentTimeMillis() - startAt,
                            )
                        }
                        is GenerationProgress.Log -> log.add(p.line)
                    }
                }
                _state.value = when (result) {
                    is GenerationResult.Success -> GeneratingUiState.Ready(
                        scene = result.scene,
                        stats = result.stats,
                        sourcePath = sourcePath,
                    )
                    is GenerationResult.Failure -> {
                        val err = result.error
                        if (err is GenerationError.Cancelled) {
                            GeneratingUiState.Cancelled
                        } else {
                            GeneratingUiState.Error(err)
                        }
                    }
                }
            } finally {
                engine.release()
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        _state.value = GeneratingUiState.Cancelled
    }

    fun errorText(error: GenerationError): String = when (error) {
        is GenerationError.ModelNotReady -> "模型未就绪，缺少：" + error.missing.joinToString()
        is GenerationError.StorageInsufficient -> "存储不足"
        is GenerationError.OutOfMemory -> "内存不足（" + error.stage.label + "阶段）"
        is GenerationError.DecodeFailed -> "图片解码失败：" + error.reason
        is GenerationError.InferenceFailed -> "推理失败：" + error.reason
        is GenerationError.Cancelled -> "已取消"
        is GenerationError.Unknown -> "出错：" + error.reason
    }
}
