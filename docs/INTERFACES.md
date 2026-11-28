# INTERFACES.md — 关键接口定义（阶段 0，仅签名，无实现）

> 约定：全部为 `interface` / `data class` / `sealed` 的形状定义。实现留到阶段 1–5。
> 设计原则：**A 与 A′（以及未来的 B）只替换 `DepthEstimator` 或整个 `ImageTo3DEngine`，下游零改动。**

---

## 1. 统一引擎接口（A / A′ / B 共用）

```kotlin
package com.zhongguan.imageto3d.inference

/** 一次生成的输入。sourceUri 只在本机使用，永不离开进程。 */
data class GenerationRequest(
    val sourceUri: Uri,                 // content:// 或 file://（FileProvider）
    val target: OutputTarget = OutputTarget.MESH,   // MESH | POINT_CLOUD
    val maxTextureSize: Int = 2048,
    val meshStride: Int = 1,            // 1 = 518x518 全网格；2 = 降采样
)

enum class OutputTarget { MESH, POINT_CLOUD }

/** 五阶段进度。stage 与需求中的进度条一一对应。 */
sealed interface GenerationProgress {
    val stage: Stage
    val fractionInStage: Float      // 0f..1f

    enum class Stage { PREPROCESS, INFERENCE, POSTPROCESS, MESHING, FINALIZING }

    data class Running(
        override val stage: Stage,
        override val fractionInStage: Float,
        val note: String? = null,   // 日志摘要（UI 只显示最近一行）
    ) : GenerationProgress

    data class Log(val line: String) : GenerationProgress   // 追加到日志摘要
}

/** 引擎能力，用于 UI 与 EngineRegistry 选择。 */
data class EngineCapabilities(
    val id: String,                        // "melange-depth" | "ort-depth" | "idol-3dgs"
    val displayName: String,
    val supportsOffline: Boolean,          // 权重已落盘即可离线
    val requiresApiLevel: Int,             // Melange=31, ORT=26, Idol=31
    val estimatedFootprintBytes: Long,
    val outputKind: OutputTarget,
)

interface ImageTo3DEngine {
    val capabilities: EngineCapabilities

    /** 权重是否已就绪（本地清单校验通过），用于"离线可生成"的 UI 判定。 */
    suspend fun isModelReady(): Boolean

    /**
     * 生成。必须在 Dispatchers.Default 调用；协程取消须在阶段边界生效。
     * 不抛受检异常，失败以 GenerationResult.Failure 返回。
     */
    suspend fun generate(
        request: GenerationRequest,
        onProgress: (GenerationProgress) -> Unit,
    ): GenerationResult

    /** 释放 native 会话/纹理等资源。 */
    suspend fun release()
}

sealed interface GenerationResult {
    data class Success(val scene: Scene3D, val stats: GenerationStats) : GenerationResult
    data class Failure(val error: GenerationError) : GenerationResult
}

data class GenerationStats(
    val vertexCount: Int,
    val triangleCount: Int,
    val elapsedMs: Long,
    val inferenceMs: Long,
    val meshBytesEstimate: Long,
)

/** 生成失败的封闭错误集——UI 只做文案映射，不解析字符串。 */
sealed class GenerationError(val code: String) {
    class ModelNotReady(val missing: List<String>) : GenerationError("E_MODEL_NOT_READY")
    class StorageInsufficient(val needBytes: Long, val freeBytes: Long) : GenerationError("E_STORAGE")
    class OutOfMemory(val stage: GenerationProgress.Stage) : GenerationError("E_OOM")
    class DecodeFailed(val reason: String) : GenerationError("E_DECODE")
    class InferenceFailed(val reason: String) : GenerationError("E_INFERENCE")
    class Cancelled : GenerationError("E_CANCELLED")
    class Unknown(val reason: String) : GenerationError("E_UNKNOWN")
}
```

---

## 2. 深度后端抽象（D-02 的落点）

```kotlin
package com.zhongguan.imageto3d.inference.depth

/** (1,3,518,518) float32 [0,1] → (1,518,518) relative inverse depth，larger = closer。 */
class DepthMap(
    val values: FloatArray,     // size = width * height
    val width: Int,
    val height: Int,
) {
    /** 2/98 分位鲁棒范围；用于后续归一化，避免极端值压缩动态范围。 */
    val robustLo: Float
    val robustHi: Float
    fun normalized(index: Int): Float   // → [0,1]，1 = 最近
}

interface DepthEstimator {
    val modelId: String
    /** 只做会话/权重的载入，不做推理。 */
    suspend fun load(onProgress: (Float) -> Unit)
    suspend fun infer(preprocessed: FloatArray /* NCHW, 518*518*3 */): DepthMap
    fun close()
}

// 实现 A：ZETIC Melange（SDK 自行管理下载与缓存）
class MelangeDepthEstimator(
    // ZeticMLangeModel(context, personalKey, modelName, ...)  —— API 见 RESEARCH_NOTES.md
) : DepthEstimator

// 实现 A′：ONNX Runtime Mobile + 我方自托管权重
class OrtDepthEstimator(
    private val modelFile: File,        // getExternalFilesDir("models")/.../model.onnx
) : DepthEstimator
```

---

## 3. 几何与场景

```kotlin
package com.zhongguan.imageto3d.inference

/** 预览与导出共享的同一份几何。positions/normals/uvs 为交错前的独立数组。 */
class MeshData(
    val positions: FloatArray,      // xyz * vertexCount
    val normals: FloatArray,
    val uvs: FloatArray,
    val indices: IntArray,          // 三角形列表
    val texture: Bitmap,            // 原图，已缩放到 maxTextureSize 内
) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3
}

class PointCloudData(
    val positions: FloatArray,
    val colors: ByteArray,          // rgb * vertexCount
)

sealed interface Scene3D {
    data class Mesh(val data: MeshData) : Scene3D
    data class Points(val data: PointCloudData) : Scene3D
}

/** 深度 → 3D 浮雕。参数来自 AppConfig（FOV_Y=60°, PLANE_Z=2.0, RELIEF_DEPTH=0.4, EDGE_THRESHOLD=0.07）。 */
interface MeshBuilder {
    fun build(depth: DepthMap, source: Bitmap, stride: Int): MeshData
    fun buildPointCloud(depth: DepthMap, source: Bitmap, stride: Int): PointCloudData
}
```

---

## 4. 渲染接口

```kotlin
package com.zhongguan.imageto3d.render

/** GLSurfaceView/GLTextureView 内部持有；UI 只调这几个方法。 */
interface SceneRenderer {
    fun setScene(scene: Scene3D)          // 主线程调用，内部 post 到 GL 线程
    fun resetView()                        // 双击复位
    fun release()
}

/** 手势 → 相机参数，单一入口便于单测。 */
class OrbitCamera(
    var yawDeg: Float = 0f,
    var pitchDeg: Float = 0f,
    var distance: Float = 3f,
    val fovYDeg: Float = 60f,
) {
    fun rotate(dxPx: Float, dyPx: Float)   // 单指拖动
    fun zoom(scaleFactor: Float)           // 双指捏合
    fun reset()
    fun viewProjectionMatrix(aspect: Float): FloatArray
}
```

---

## 5. 模型下载（硬约束 3 的落点）

```kotlin
package com.zhongguan.imageto3d.modeldownload

data class ModelFileEntry(
    val name: String,          // "model.onnx"
    val url: String,           // HTTPS，支持 Range
    val sha256: String,        // 小写十六进制
    val sizeBytes: Long,
)

data class ModelManifest(
    val modelId: String,       // "depth-anything-v2-small"
    val version: String,       // "v1.0.0"
    val license: String,       // "Apache-2.0"
    val licenseUrl: String,
    val totalBytes: Long,
    val files: List<ModelFileEntry>,
)

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Checking(val fileIndex: Int, val fileCount: Int) : DownloadState
    data class Downloading(
        val fileIndex: Int,
        val fileCount: Int,
        val bytesDone: Long,
        val bytesTotal: Long,
        val bytesPerSec: Long,
    ) : DownloadState
    data class Verifying(val fileIndex: Int) : DownloadState
    data object Installed : DownloadState
    data class Failed(val error: DownloadError, val retryable: Boolean) : DownloadState
    data object Cancelled : DownloadState
}

sealed class DownloadError(val code: String) {
    class Network(val httpCode: Int?, val reason: String) : DownloadError("E_NET")
    class Sha256Mismatch(val file: String, val expected: String, val actual: String) : DownloadError("E_SHA")
    class StorageInsufficient(val needBytes: Long, val freeBytes: Long) : DownloadError("E_STORAGE")
    class ServerUnsupported(val reason: String) : DownloadError("E_SERVER")  // 不支持 Range
}

interface ModelDownloader {
    /** 可重复调用：已存在且 SHA256 匹配的文件直接跳过（断点续传 + 幂等）。 */
    fun download(manifest: ModelManifest, targetDir: File): Flow<DownloadState>
    fun cancel()
    /** 返回缺失/损坏的文件名列表；空列表表示就绪。 */
    suspend fun verifyAll(manifest: ModelManifest, targetDir: File): List<String>
    suspend fun clear(targetDir: File)
}

interface StorageGuard {
    fun freeBytes(path: File): Long
    fun requireForDownload(manifest: ModelManifest, targetDir: File): StorageCheck
    fun requireForExport(estimatedBytes: Long): StorageCheck
    data class StorageCheck(val ok: Boolean, val needBytes: Long, val freeBytes: Long)
}
```

---

## 6. 导出

```kotlin
package com.zhongguan.imageto3d.export

interface SceneExporter {
    val mimeType: String           // "model/gltf-binary" | "application/octet-stream"
    val extension: String          // "glb" | "ply"
    suspend fun export(scene: Scene3D, fileNameBase: String): ExportOutcome
}

sealed interface ExportOutcome {
    data class Saved(val uri: Uri, val displayPath: String, val bytes: Long) : ExportOutcome
    data class Failure(val reason: String) : ExportOutcome
}

/** 文件名规则：imageto3d_yyyyMMdd_HHmmss.glb */
interface MediaStoreExporter {
    suspend fun save(relativeDir: String, fileName: String, mimeType: String,
                     write: (OutputStream) -> Unit): ExportOutcome
}
```

---

## 7. `assets/model_config.json` 结构（阶段 2 落地）

```json
{
  "schemaVersion": 1,
  "models": [
    {
      "id": "depth-anything-v2-small",
      "version": "v1.0.0",
      "license": "Apache-2.0",
      "licenseUrl": "https://huggingface.co/depth-anything/Depth-Anything-V2-Small",
      "inputSize": 518,
      "totalBytes": 0,
      "files": [
        {
          "name": "model.onnx",
          "url": "https://MODEL_HOST/depth-anything-v2-small/model.onnx",
          "sha256": "TODO_FILL_AFTER_UPLOAD",
          "sizeBytes": 0
        }
      ]
    }
  ]
}
```

> `url` / `sha256` / `sizeBytes` 三项**必须**由实测下载后回填（阶段 2 提供一个 `tools/hash_model.ps1` 生成器）；占位值在代码中会被 `ManifestValidator` 拒绝并给出 `E_MANIFEST_PLACEHOLDER`，**不允许静默跑通**。

---

## 8. 状态机（UI 单一真相源）

```kotlin
sealed interface GenerationUiState {
    data object Idle : GenerationUiState
    data class Running(val progress: GenerationProgress, val recentLog: List<String>) : GenerationUiState
    data class Ready(val scene: Scene3D, val stats: GenerationStats) : GenerationUiState
    data class Error(val error: GenerationError) : GenerationUiState
    data object Cancelled : GenerationUiState
}
```
