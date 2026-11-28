package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap
import android.net.Uri

/** 五阶段进度，与 PLAN.md 及 UI 进度条一一对应。 */
enum class Stage(val label: String) {
    PREPROCESS("预处理"),
    INFERENCE("推理"),
    POSTPROCESS("后处理"),
    MESHING("建网"),
    FINALIZING("收尾"),
}

/** 产物模式。 */
enum class GenerationMode {
    /** 场景模式：全幅点云 → 预览 + PLY。 */
    SCENE,

    /** 模型模式：框选 → 裁剪 → 三角化 + 封口 → GLB。 */
    MODEL,
}

/** 生成请求。sourceUri 仅在本机使用。 */
data class GenerationRequest(
    val sourceUri: Uri,
    val meshStride: Int = 1,
    val maxTextureSize: Int = 2048,
    val outputTarget: OutputTarget = OutputTarget.MESH,
    /** 场景/模型双模式。 */
    val mode: GenerationMode = GenerationMode.SCENE,
    /**
     * 模型模式下的框选区域（归一化坐标）。
     * 传归一化而非像素，是因为 UI 不知道深度图分辨率。
     */
    val selection: SelectionHint? = null,
)

enum class OutputTarget { MESH, POINT_CLOUD }

sealed interface GenerationProgress {
    val stage: Stage

    data class Running(
        override val stage: Stage,
        val fraction: Float,
        val note: String? = null,
    ) : GenerationProgress

    /** 日志摘要行；不属于阶段进度，故单独建模。 */
    data class Log(val line: String) : GenerationProgress {
        override val stage: Stage get() = Stage.PREPROCESS
    }
}

/**
 * 单目深度图。
 *
 * 不同模型的输出语义相反，统一在 [direction] 里标注一次，
 * [normalized] 负责翻转，保证**下游永远看到「1 = 最近」**。
 */
class DepthMap(
    val values: FloatArray,
    val width: Int,
    val height: Int,
    /** 原始深度的方向。默认 INVERSE（DA v2），DA3 需传 DIRECT。 */
    val direction: DepthDirection = DepthDirection.INVERSE,
) {
    /** 2/98 分位鲁棒范围，避免极端值压缩动态范围。 */
    val robustLo: Float
    val robustHi: Float

    init {
        val step = maxOf(1, values.size / 100_000)
        val sample = ArrayList<Float>(values.size / step + 1)
        var i = 0
        while (i < values.size) {
            sample.add(values[i])
            i += step
        }
        val sorted = sample.toFloatArray().apply { sort() }
        val loIdx = ((sorted.size - 1) * 0.02f).toInt()
        val hiIdx = ((sorted.size - 1) * 0.98f).toInt()
        robustLo = sorted[loIdx]
        robustHi = maxOf(sorted[hiIdx], robustLo + 1e-6f)
    }

    /** 归一化到 [0,1]，**恒为 1 = 最近**，与模型方向无关。 */
    fun normalized(index: Int): Float {
        val t = ((values[index] - robustLo) / (robustHi - robustLo)).coerceIn(0f, 1f)
        return if (direction == DepthDirection.INVERSE) t else 1f - t
    }
}

/** 模型输出的深度语义。 */
enum class DepthDirection {
    /** 值越大越近（inverse depth / disparity）。DA v2 Small 属此类。 */
    INVERSE,

    /** 值越大越远（direct depth）。DA3 属此类。 */
    DIRECT,
}

/** 预览与导出共享的同一份几何。 */
class MeshData(
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    val indices: IntArray,
    /**
     * 纹理。允许为 null —— 纯几何测试（GLB 容器结构、索引类型、accessor 契约）
     * 不需要真实 Bitmap，而 android.graphics.Bitmap 在 JVM 单测中未实现。
     * 生产路径永远非空（由 buildLetterboxTexture 保证）。
     */
    val texture: Bitmap?,
) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3

    /** 粗略显存/内存占用估算，用于 UI 与导出提示。 */
    fun estimatedBytes(): Long =
        positions.size * 4L + normals.size * 4L + uvs.size * 4L + indices.size * 4L
}

class PointCloudData(
    val positions: FloatArray,
    val colors: ByteArray,
    /**
     * 每点两个方向的深度斜率（归一化 Short，±SLOPE_RANGE 个「间距」）。
     * null 表示没有（旧数据/导入点云），此时渲染退化为各向同性。
     */
    val slopes: ShortArray? = null,
    /**
     * 深度图边长（建网时的采样分辨率，如 518）。
     * 渲染层需要它把「1 个深度像素」换算成屏幕像素：
     *   sizePx = gridStep × 视口高 / depthSize
     */
    val depthSize: Int = 518,
    /** 建网步长（深度像素/点）。用于换算 gridStep。 */
    val gridStep: Int = 1,
) {
    val pointCount: Int get() = positions.size / 3

    /** 一个点对应的深度像素间距（用于点大小换算）。 */
    val pixelSpan: Float get() = gridStep.toFloat()

    /** 网格步长 / 焦距 —— 世界间距随深度的增长速率。 */
    var stepOverFocal: Float = 0f
}

sealed interface Scene3D {
    data class Mesh(val data: MeshData) : Scene3D
    data class Points(val data: PointCloudData) : Scene3D
}

data class GenerationStats(
    val vertexCount: Int,
    val triangleCount: Int,
    val totalMs: Long,
    val preprocessMs: Long,
    val inferenceMs: Long,
    val postprocessMs: Long,
    val meshingMs: Long,
)

sealed interface GenerationResult {
    /**
     * 成功。
     *
     * [depth] 与 [projector] 是多视角配准所需的附加信息：
     * 单图预览/导出用不到，配准时必须有（ORB 特征点要靠它们反投影成 3D）。
     * 默认 null，保持既有调用点不变。
     */
    data class Success(
        val scene: Scene3D,
        val stats: GenerationStats,
        val depth: DepthMap? = null,
        val projector: PinholeProjector? = null,
    ) : GenerationResult
    data class Failure(val error: GenerationError) : GenerationResult
}

/** 封闭错误集。UI 只做文案映射，不解析字符串。 */
sealed class GenerationError(val code: String) {
    class ModelNotReady(val missing: List<String>) : GenerationError("E_MODEL_NOT_READY")
    class StorageInsufficient(val needBytes: Long, val freeBytes: Long) : GenerationError("E_STORAGE")
    class OutOfMemory(val stage: Stage) : GenerationError("E_OOM")
    class DecodeFailed(val reason: String) : GenerationError("E_DECODE")
    class InferenceFailed(val reason: String) : GenerationError("E_INFERENCE")
    class Cancelled : GenerationError("E_CANCELLED")
    class Unknown(val reason: String) : GenerationError("E_UNKNOWN")
}