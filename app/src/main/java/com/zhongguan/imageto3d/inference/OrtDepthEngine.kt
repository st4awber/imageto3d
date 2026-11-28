package com.zhongguan.imageto3d.inference

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import com.zhongguan.imageto3d.BuildConfig
import com.zhongguan.imageto3d.camera.ImageLoader
import com.zhongguan.imageto3d.modeldownload.ModelManifest
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ONNX Runtime 端侧深度引擎（方案 A′）。
 *
 * 契约（阶段 2 实测确认）：
 *  - 输入 pixel_values: float32 [1,3,S,S]，值域 [0,1]（或 ImageNet 归一化）
 *  - 输出 predicted_depth: float32 [1,H',W']，relative inverse depth（大 = 近）
 *  - 图内不含归一化，需在预处理阶段完成
 */
class OrtDepthEngine(
    private val context: Context,
    private val repository: ModelRepository = ModelRepository(context),
    private val manifest: ModelManifest,
) : ImageTo3DEngine {

    override val capabilities = EngineCapabilities(
        id = "ort-depth",
        displayName = "ONNX Runtime · Depth Anything V2 Small",
        requiresApiLevel = 26,
        estimatedFootprintBytes = manifest.totalBytes,
        outputTarget = OutputTarget.MESH,
    )

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null

    /** 最近一次几何构建统计，供 UI 与测试读取。 */
    @Volatile
    var lastBuildStats: SceneBuilder.BuildStats? = null
        private set

    /** 模型模式产出的网格（场景模式为 null），供导出使用。 */
    @Volatile
    var lastMesh: MeshData? = null
        private set

    /** 模型模式使用的掩码，供 UI 显示选中比例。 */
    @Volatile
    var lastMask: SelectionMask? = null
        private set

    override suspend fun isModelReady(): Boolean = withContext(Dispatchers.IO) {
        runCatching { repository.verify(manifest).isEmpty() }.getOrDefault(false)
    }

    private suspend fun ensureSession(): OrtSession = withContext(Dispatchers.Default) {
        session?.let { return@withContext it }

        // 用 primary 标记选主文件：DA3 是 .onnx(.data) 双文件，
        // 只按顺序取第一个容易拿到权重文件。
        val modelFile: File = repository.fileFor(manifest, manifest.primaryFile.name)
        if (!modelFile.exists()) {
            throw IllegalStateException("模型文件不存在：${modelFile.absolutePath}")
        }

        val e = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            // NNAPI 在部分 SoC 上会静默回退或崩溃，先只用 CPU/XNNPACK，稳定优先。
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceAtMost(4))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val s = e.createSession(modelFile.absolutePath, opts)
        env = e
        session = s
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "session ready: inputs=${s.inputNames} outputs=${s.outputNames}")
        }
        s
    }

    override suspend fun generate(
        request: GenerationRequest,
        onProgress: (GenerationProgress) -> Unit,
    ): GenerationResult {
        val totalStart = System.currentTimeMillis()
        var bitmap: Bitmap? = null
        var texture: Bitmap? = null

        return try {
            // ---- 1. 解码 ----
            onProgress(GenerationProgress.Running(Stage.PREPROCESS, 0f, "解码图片"))
            val preStart = System.currentTimeMillis()
            bitmap = withContext(Dispatchers.IO) {
                ImageLoader.decode(context, request.sourceUri, maxEdge = 2048)
            }
            currentCoroutineContext().ensureActive()

            // ---- 2. 预处理 ----
            onProgress(GenerationProgress.Running(Stage.PREPROCESS, 0.5f, "重采样到 ${manifest.inputSize}×${manifest.inputSize}"))
            val prepared = PreProcessor.process(bitmap, manifest.inputSize, manifest.normalize)
            val preMs = System.currentTimeMillis() - preStart
            currentCoroutineContext().ensureActive()

            // ---- 3. 推理 ----
            onProgress(GenerationProgress.Running(Stage.INFERENCE, 0f, "运行深度估计"))
            val inferStart = System.currentTimeMillis()
            val depth = runInference(prepared)
            val inferMs = System.currentTimeMillis() - inferStart
            withContext(Dispatchers.IO) { DebugArtifacts.saveDepth(context, depth) }
            currentCoroutineContext().ensureActive()

            // ---- 4. 后处理 ----
            onProgress(GenerationProgress.Running(Stage.POSTPROCESS, 0.5f, "归一化深度"))
            val postStart = System.currentTimeMillis()
            val stride = effectiveStride(request.meshStride, bitmap, depth)
            val postMs = System.currentTimeMillis() - postStart
            currentCoroutineContext().ensureActive()

            // ---- 5. 几何构建（可通过 GeometryConfig 切回浮雕做 A/B）----
            onProgress(GenerationProgress.Running(Stage.MESHING, 0f, "构建几何"))
            val geomStart = System.currentTimeMillis()

            val scene: Scene3D = when (GeometryConfig.active) {
                GeometryBackend.PINHOLE -> buildPinhole(bitmap, depth, request)
                GeometryBackend.RELIEF -> buildReliefLegacy(bitmap, depth, request, stride).also {
                    texture = (it as Scene3D.Mesh).data.texture
                }
            }
            val meshMs = System.currentTimeMillis() - geomStart

            if (scene is Scene3D.Mesh) {
                // 统计先落盘，便于无真机时从设备拉取核对
                val s = GenerationStats(
                    vertexCount = scene.data.vertexCount,
                    triangleCount = scene.data.triangleCount,
                    totalMs = System.currentTimeMillis() - totalStart,
                    preprocessMs = preMs,
                    inferenceMs = inferMs,
                    postprocessMs = postMs,
                    meshingMs = meshMs,
                )
                withContext(Dispatchers.IO) { DebugArtifacts.saveMeshStats(context, scene.data, s) }
            }

            onProgress(GenerationProgress.Running(Stage.FINALIZING, 1f, "完成"))

            val stats = when (scene) {
                is Scene3D.Mesh -> GenerationStats(
                    vertexCount = scene.data.vertexCount,
                    triangleCount = scene.data.triangleCount,
                    totalMs = System.currentTimeMillis() - totalStart,
                    preprocessMs = preMs,
                    inferenceMs = inferMs,
                    postprocessMs = postMs,
                    meshingMs = meshMs,
                )
                is Scene3D.Points -> GenerationStats(
                    vertexCount = scene.data.pointCount,
                    triangleCount = 0,
                    totalMs = System.currentTimeMillis() - totalStart,
                    preprocessMs = preMs,
                    inferenceMs = inferMs,
                    postprocessMs = postMs,
                    meshingMs = meshMs,
                )
            }
            // depth / projector 供多视角配准使用；单图路径忽略它们
            GenerationResult.Success(scene, stats, depth, lastProjector)
        } catch (e: kotlinx.coroutines.CancellationException) {
            GenerationResult.Failure(GenerationError.Cancelled())
        } catch (e: OutOfMemoryError) {
            GenerationResult.Failure(GenerationError.OutOfMemory(Stage.MESHING))
        } catch (e: Throwable) {
            Log.e(TAG, "generate failed", e)
            GenerationResult.Failure(GenerationError.Unknown(e.message ?: e::class.java.simpleName))
        }
    }

    private fun effectiveStride(requested: Int, bitmap: Bitmap, depth: DepthMap): Int {
        if (requested > 1) return requested
        // 低内存设备自动降采样，避免 OOM
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val lowRam = am.isLowRamDevice
        val vertices = depth.width.toLong() * depth.height
        return when {
            lowRam -> 2
            vertices > 300_000 -> 2
            else -> 1
        }
    }

    /**
     * 针孔透视反投影（生产路径）。
     *
     * 关键：焦距按三级回退解析，且必须与**深度图坐标系**一致。
     * 深度图已 letterbox 到 S×S，因此投影器尺寸用 (S,S)，
     * 焦距也要按 S 的比例换算，否则透视会与画面不匹配。
     */
    private var geometryWarmedUp = false

    /**
     * 本次生成使用的投影器。
     *
     * 多视角配准需要它把特征点像素坐标反投影成 3D —— 但那发生在 generate()
     * 返回之后，所以用成员变量带出来。生成是串行的，不存在并发覆盖。
     */
    private var lastProjector: PinholeProjector? = null

    /** 首次几何构建的 JIT 预热不能计入耗时统计（实测首 20s、后续 269ms）。 */
    private fun warmUpGeometry() {
        if (geometryWarmedUp) return
        geometryWarmedUp = true
        runCatching {
            val s = 8
            val d = DepthMap(FloatArray(s * s) { 1f }, s, s)
            SceneBuilder.buildPointCloud(
                d,
                Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888),
                PinholeProjector(focalPx = s.toFloat(), width = s, height = s),
                SceneBuilder.Options(targetWidth = 8, edgeCullThreshold = 0f),
            )
        }
    }

    private suspend fun buildPinhole(
        bitmap: Bitmap,
        depth: DepthMap,
        request: GenerationRequest,
    ): Scene3D {
        warmUpGeometry()
        val s = depth.width
        // 用原图长边推算焦距，再按 letterbox 后的 S 等比缩放
        val rawFocal = runCatching {
            FocalLengthResolver.resolve(context, request.sourceUri, bitmap.width, bitmap.height)
        }.getOrNull()
        val focalSource = rawFocal?.source ?: "estimated"
        val focalAtSource = rawFocal?.focalPx ?: FocalLengthResolver.estimate(bitmap.width, bitmap.height)
        val focalAtDepth = focalAtSource * (s.toFloat() / maxOf(bitmap.width, bitmap.height))

        val projector = PinholeProjector.create(s, s, focalAtDepth)
        lastProjector = projector
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "projector focal=" + projector.focalPx + " src=" + focalSource + " depthSize=" + s)
        }

        val lowRam = (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
            .isLowRamDevice
        val options = SceneBuilder.Options(
            targetWidth = GeometryConfig.targetWidth(lowRam),
        )

        // 模型模式：把归一化选区换算成与深度图同尺寸的掩码。
        //
        // SelectionHint.toMask 内部会按有无 polygon 自动选择：
        //  多边形 → 扫描线栅格化；矩形 → 原来的快速路径。
        // 所以这里不需要判断形态，调用方也无感。
        val mask = if (request.mode == GenerationMode.MODEL) {
            val h = request.selection ?: RectSelection.defaultHint(s, s)
            h.toMask(s, s)
        } else {
            null
        }

        if (request.mode == GenerationMode.MODEL && mask != null) {
            // 模型模式：三角化 + 背面封口，产出 Mesh
            val tex = buildLetterboxTexture(bitmap, s, 1024)
            val result = ModelMeshBuilder.build(depth, bitmap, projector, mask, tex)
            Log.i(TAG, "model mode: vertex=" + result.mesh.vertexCount +
                " tri=" + result.mesh.triangleCount + " ms=" + result.stats.elapsedMs)
            lastBuildStats = result.stats
            lastMesh = result.mesh
            lastMask = mask
            return Scene3D.Mesh(result.mesh)
        }

        val (cloud, stats) = SceneBuilder.buildPointCloud(depth, bitmap, projector, options, mask)
        Log.i(
            TAG,
            "pinhole stats: n=" + stats.pointCount + " zSpan=" + stats.zSpan +
                " widthRatio=" + stats.widthRatio + " total=" + stats.elapsedMs +
                "ms project=" + stats.projectMs + "ms stats=" + stats.statsMs + "ms",
        )
        lastBuildStats = stats
        lastMesh = null
        lastMask = null
        return Scene3D.Points(cloud)
    }

    /**
     * 旧版平面浮雕（仅用于 A/B 回滚对比）。
     * 算法内联在此，不调用已废弃的 ReliefMeshBuilder。
     */
    private fun buildReliefLegacy(
        bitmap: Bitmap,
        depth: DepthMap,
        request: GenerationRequest,
        stride: Int,
    ): Scene3D {
        val tex = buildLetterboxTexture(bitmap, manifest.inputSize, request.maxTextureSize)
        val step = stride.coerceAtLeast(1)
        val cols = (depth.width + step - 1) / step
        val rows = (depth.height + step - 1) / step
        val planeH = 2f * ProjectionConstants.PLANE_Z *
            kotlin.math.tan(Math.toRadians(ProjectionConstants.FOV_Y_DEGREES / 2.0)).toFloat()
        val planeW = planeH * depth.width / depth.height
        val relief = planeW * ProjectionConstants.RELIEF_DEPTH_RATIO

        val positions = FloatArray(cols * rows * 3)
        val normals = FloatArray(cols * rows * 3)
        val uvs = FloatArray(cols * rows * 2)
        var vi = 0
        for (r in 0 until rows) {
            val py = r * step
            val v = py.toFloat() / (depth.height - 1).coerceAtLeast(1)
            for (c in 0 until cols) {
                val px = c * step
                val u = px.toFloat() / (depth.width - 1).coerceAtLeast(1)
                val d = depth.normalized(py * depth.width + px)
                positions[vi * 3] = (u - 0.5f) * planeW
                positions[vi * 3 + 1] = -(v - 0.5f) * planeH
                positions[vi * 3 + 2] = (d - 0.5f) * relief
                uvs[vi * 2] = u
                uvs[vi * 2 + 1] = v
                vi++
            }
        }
        val idx = ArrayList<Int>(cols * rows * 6)
        for (r in 0 until rows - 1) {
            for (c in 0 until cols - 1) {
                val i00 = r * cols + c
                val i10 = r * cols + c + 1
                val i01 = (r + 1) * cols + c
                val i11 = (r + 1) * cols + c + 1
                idx.add(i00); idx.add(i01); idx.add(i10)
                idx.add(i10); idx.add(i01); idx.add(i11)
            }
        }
        val indices = idx.toIntArray()
        // 面积加权法线
        var i = 0
        while (i < indices.size) {
            val a = indices[i] * 3
            val b = indices[i + 1] * 3
            val c = indices[i + 2] * 3
            val e1x = positions[b] - positions[a]
            val e1y = positions[b + 1] - positions[a + 1]
            val e1z = positions[b + 2] - positions[a + 2]
            val e2x = positions[c] - positions[a]
            val e2y = positions[c + 1] - positions[a + 1]
            val e2z = positions[c + 2] - positions[a + 2]
            val nx = e1y * e2z - e1z * e2y
            val ny = e1z * e2x - e1x * e2z
            val nz2 = e1x * e2y - e1y * e2x
            for (v in intArrayOf(a, b, c)) {
                normals[v] += nx
                normals[v + 1] += ny
                normals[v + 2] += nz2
            }
            i += 3
        }
        var j = 0
        while (j < normals.size) {
            val len = kotlin.math.sqrt(
                normals[j] * normals[j] + normals[j + 1] * normals[j + 1] + normals[j + 2] * normals[j + 2],
            )
            if (len > 1e-8f) {
                normals[j] /= len; normals[j + 1] /= len; normals[j + 2] /= len
            } else {
                normals[j + 2] = 1f
            }
            j += 3
        }
        return Scene3D.Mesh(MeshData(positions, normals, uvs, indices, tex))
    }

    /**
     * 生成与深度图同构的纹理：等比缩放到 [size]×[size]，空白处补中性灰。
     *
     * 必须与 [PreProcessor.process] 使用完全相同的 letterbox 几何，
     * 否则 UV 采样的像素与网格顶点不对应，表现为纹理撕裂。
     */
    private fun buildLetterboxTexture(source: Bitmap, size: Int, maxSize: Int): Bitmap {
        val canvasSize = size.coerceAtMost(maxSize.coerceAtLeast(64))
        val scale = minOf(canvasSize.toFloat() / source.width, canvasSize.toFloat() / source.height)
        val drawW = (source.width * scale).toInt().coerceAtLeast(1)
        val drawH = (source.height * scale).toInt().coerceAtLeast(1)
        val offX = (canvasSize - drawW) / 2
        val offY = (canvasSize - drawH) / 2

        val scaled = Bitmap.createScaledBitmap(source, drawW, drawH, true)
        val out = Bitmap.createBitmap(canvasSize, canvasSize, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(out).apply {
            drawColor(android.graphics.Color.rgb(127, 127, 127))
            drawBitmap(scaled, offX.toFloat(), offY.toFloat(), null)
        }
        if (scaled !== source) scaled.recycle()
        return out
    }

    /** 执行一次前向，返回 (1,S,S) 深度图。 */
    private suspend fun runInference(prepared: PreProcessor.Result): DepthMap =
        withContext(Dispatchers.Default) {
            val s = ensureSession()
            val inputName = s.inputNames.first()

            val expected = 3 * prepared.size * prepared.size
            check(prepared.data.size == expected) {
                "预处理输出元素数 ${prepared.data.size} 应为 $expected (3×${prepared.size}×${prepared.size})"
            }

            // 必须传 FloatBuffer，不能传 ByteBuffer：
            // ORT 的 Java API 在只给 ByteBuffer 时会把它按"元素数"解释，
            // 导致 4 倍膨胀（每个 float 占 4 字节）。实测报错：
            //   Shape [1,3,518,518], requires 804972 elements
            //   but the buffer has 3219888 elements
            val floatBuffer = ByteBuffer.allocateDirect(prepared.data.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(prepared.data)
                    rewind()
                }

            val shape = longArrayOf(1, 3, prepared.size.toLong(), prepared.size.toLong())
            OnnxTensor.createTensor(env, floatBuffer, shape).use { input ->
                s.run(mapOf(inputName to input)).use { output ->
                    val tensor = output[0] as OnnxTensor
                    val info = tensor.info as ai.onnxruntime.TensorInfo
                    val dims = info.shape
                    val floats = FloatArray(tensor.floatBuffer.remaining())
                    tensor.floatBuffer.get(floats)

                    val (w, h) = when (dims.size) {
                        3 -> dims[2].toInt() to dims[1].toInt()
                        4 -> dims[3].toInt() to dims[2].toInt()
                        else -> error("意外的输出维度：${dims.joinToString()}")
                    }
                    if (BuildConfig.DEBUG) {
                        Log.d(TAG, "output shape=${dims.joinToString("x")} floats=${floats.size}")
                    }
                    check(floats.size == w * h) {
                        "输出元素数 ${floats.size} 与 ${w}x$h 不符"
                    }
                    // 按清单声明的方向构造：DIRECT_DEPTH（DA3）会让 normalized()
                    // 自动翻转，保证下游始终是「1 = 近」。
                    DepthMap(floats, w, h, directionOf(manifest.outputKind))
                }
            }
        }

    override fun release() {
        // OrtEnvironment 是进程级单例，close 会让同进程后续会话不可用，
        // 只关闭 session，环境交给进程生命周期。
        runCatching { session?.close() }
        session = null
    }

    private companion object {
        const val TAG = "ImageTo3D"

        /**
         * 把清单里的 outputKind 字符串映射成枚举。
         *
         * 默认按 INVERSE 处理（DA v2 的既有行为），未知值也退回 INVERSE ——
         * 这样老清单不会因为新增字段而行为突变。
         */
        fun directionOf(kind: String): DepthDirection = when (kind.uppercase()) {
            "DIRECT_DEPTH", "DIRECT", "DEPTH" -> DepthDirection.DIRECT
            else -> DepthDirection.INVERSE
        }
    }
}
