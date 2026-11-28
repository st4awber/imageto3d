package com.zhongguan.imageto3d.inference

import kotlinx.coroutines.flow.Flow

/** 引擎能力描述，供 EngineRegistry 选择与设置页展示。 */
data class EngineCapabilities(
    val id: String,
    val displayName: String,
    val requiresApiLevel: Int,
    val estimatedFootprintBytes: Long,
    val outputTarget: OutputTarget,
)

/**
 * 统一引擎接口。A（Melange）/ A′（ONNX Runtime）/ B（Idol）都实现它，
 * 下游建网、渲染、导出代码不感知具体后端。
 */
interface ImageTo3DEngine {
    val capabilities: EngineCapabilities

    /** 权重是否已就绪；用于"离线可生成"判定。 */
    suspend fun isModelReady(): Boolean

    /**
     * 生成。必须在 Dispatchers.Default 调度；取消须在阶段边界生效。
     * 不抛受检异常，失败以 GenerationResult.Failure 返回。
     */
    suspend fun generate(
        request: GenerationRequest,
        onProgress: (GenerationProgress) -> Unit,
    ): GenerationResult

    /** 释放 native 会话等资源。 */
    fun release()
}
