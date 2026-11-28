package com.zhongguan.imageto3d.inference

import android.content.Context
import android.os.Build
import com.zhongguan.imageto3d.modeldownload.EngineKind
import com.zhongguan.imageto3d.modeldownload.ModelManifest
import com.zhongguan.imageto3d.modeldownload.ModelRepository

/**
 * 引擎选择。
 *
 * 当前只接 ONNX Runtime（A′，默认）；Melange（A）需要 Personal Key 且 minSdk 31，
 * Idol（B）需要 8.5GB 权重与 GPU delegate，二者作为后续分支预留。
 */
object EngineRegistry {

    class NoEngineAvailable(message: String) : Exception(message)

    suspend fun create(context: Context, repository: ModelRepository): ImageTo3DEngine {
        val manifest = repository.loadManifest()
        return createFor(context, repository, manifest)
    }

    fun createFor(
        context: Context,
        repository: ModelRepository,
        manifest: ModelManifest,
    ): ImageTo3DEngine = when (manifest.engine) {
        EngineKind.ORT -> {
            require(Build.VERSION.SDK_INT >= 26) { "ORT 需要 API 26+" }
            OrtDepthEngine(context, repository, manifest)
        }
        EngineKind.MELANGE -> throw NoEngineAvailable(
            "Melange 后端尚未接入（需要 Personal Key 且 minSdk 31），请使用 ORT 后端",
        )
    }
}
