package com.zhongguan.imageto3d.ui.multiview

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhongguan.imageto3d.inference.EngineRegistry
import com.zhongguan.imageto3d.inference.GenerationMode
import com.zhongguan.imageto3d.inference.GenerationRequest
import com.zhongguan.imageto3d.inference.GenerationResult
import com.zhongguan.imageto3d.inference.GenerationStats
import com.zhongguan.imageto3d.inference.MultiViewAligner
import com.zhongguan.imageto3d.inference.OutputTarget
import com.zhongguan.imageto3d.inference.PointCloudData
import com.zhongguan.imageto3d.inference.PointCloudFuser
import com.zhongguan.imageto3d.inference.Scene3D
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 多视角拍摄会话 + 处理管线。
 *
 * 管线：
 *  1. 逐张跑单目深度 → N 份 PointCloudData
 *  2. 以第 1 张为基准，依次用 ORB 配准求出与基准的相似变换
 *  3. 把所有变换应用到各自的点云
 *  4. 体素下采样融合成一份
 */
class MultiViewViewModel(app: Application) : AndroidViewModel(app) {

    /** 一张已拍照片。 */
    data class Shot(val path: String, val index: Int)

    /** 会话阶段。 */
    sealed interface Phase {
        data class Capturing(
            val shots: List<Shot>,
            val limit: ShotLimitPolicy.Limit,
        ) : Phase {
            val canAdd: Boolean get() = shots.size < limit.max
            val canFinish: Boolean get() = shots.size >= limit.min
            val suggested: Int get() = limit.suggested
            val progress: Float
                get() = (shots.size.toFloat() / limit.suggested).coerceIn(0f, 1f)
            /** 预计剩余耗时（毫秒）。 */
            val estimatedMs: Int
                get() = ShotLimitPolicy.estimateMillis(shots.size)
        }

        data class Processing(
            val done: Int,
            val total: Int,
            val message: String,
        ) : Phase

        data class Done(
            val scene: Scene3D,
            val stats: GenerationStats,
            val shotCount: Int,
            val note: String = "",
        ) : Phase

        data class Failed(val reason: String) : Phase
    }

    private val context = app.applicationContext
    private val repository = ModelRepository(context)

    private val limit: ShotLimitPolicy.Limit = run {
        val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE)
            as android.app.ActivityManager
        ShotLimitPolicy.forDevice(am.memoryClass, am.isLowRamDevice)
    }

    private val _phase = MutableStateFlow<Phase>(Phase.Capturing(emptyList(), limit))
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val shots = ArrayList<Shot>()
    private var job: Job? = null

    fun addShot(path: String): Boolean {
        val cur = _phase.value
        if (cur !is Phase.Capturing) return false
        if (!cur.canAdd) return false
        if (shots.any { it.path == path }) return false
        // 外部路径（Debug 测试用）不需要拷贝；相机产出的已在私有目录
        shots.add(Shot(path, shots.size))
        _phase.value = Phase.Capturing(shots.toList(), limit)
        return true
    }

    fun removeLast(): Boolean {
        if (shots.isEmpty()) return false
        val removed = shots.removeAt(shots.size - 1)
        runCatching { File(removed.path).delete() }
        _phase.value = Phase.Capturing(shots.toList(), limit)
        return true
    }

    fun reset() {
        job?.cancel()
        job = null
        shots.forEach { runCatching { File(it.path).delete() } }
        shots.clear()
        _phase.value = Phase.Capturing(emptyList(), limit)
    }

    /** 当前上限，供 UI 显示。 */
    val currentLimit: ShotLimitPolicy.Limit get() = limit

    /** 开始处理。 */
    fun startProcessing() {
        val cur = _phase.value
        if (cur !is Phase.Capturing || !cur.canFinish) return
        if (job?.isActive == true) return

        val paths = shots.map { it.path }
        job = viewModelScope.launch {
            _phase.value = Phase.Processing(0, paths.size, "准备中…")

            // 逐张推理
            val clouds = ArrayList<PointCloudData>(paths.size)
            val bitmaps = ArrayList<Bitmap>(paths.size)
            val depths = ArrayList<com.zhongguan.imageto3d.inference.DepthMap>(paths.size)
            val projectors = ArrayList<com.zhongguan.imageto3d.inference.PinholeProjector>(paths.size)
            var totalInferenceMs = 0L

            val engine = try {
                EngineRegistry.create(context, repository)
            } catch (e: Throwable) {
                _phase.value = Phase.Failed("引擎初始化失败：" + (e.message ?: "未知"))
                return@launch
            }

            try {
                for ((i, path) in paths.withIndex()) {
                    _phase.value = Phase.Processing(i, paths.size, "分析第 " + (i + 1) + " 张…")
                    val request = GenerationRequest(
                        sourceUri = Uri.fromFile(File(path)),
                        meshStride = 1,
                        outputTarget = OutputTarget.POINT_CLOUD,
                        mode = GenerationMode.SCENE,
                        selection = null,
                    )
                    val r = engine.generate(request) { }
                    when (r) {
                        is GenerationResult.Success -> {
                            val scene = r.scene
                            if (scene !is Scene3D.Points) {
                                _phase.value = Phase.Failed("第 " + (i + 1) + " 张没有产出点云")
                                return@launch
                            }
                            clouds.add(scene.data)
                            totalInferenceMs += r.stats.inferenceMs + r.stats.meshingMs
                            val bmp = decode(path)
                            if (bmp != null) bitmaps.add(scaleForFeatures(bmp)) else bitmaps.add(emptyBitmap())

                            // 深度图与投影器是配准的必需输入
                            val d = r.depth
                            val pr = r.projector
                            if (d != null && pr != null) {
                                depths.add(d)
                                projectors.add(pr)
                            }
                        }
                        is GenerationResult.Failure -> {
                            _phase.value = Phase.Failed("第 " + (i + 1) + " 张处理失败：" + r.error.code)
                            return@launch
                        }
                    }
                }
            } finally {
                engine.release()
            }

            if (clouds.size < 2) {
                _phase.value = Phase.Failed("有效点云不足 2 份")
                return@launch
            }

            // 配准 + 融合
            _phase.value = Phase.Processing(paths.size, paths.size, "配准各视角…")
            val fused = withContext(Dispatchers.Default) {
                registerAndFuse(clouds, bitmaps, depths, projectors)
            }
            bitmaps.forEach { runCatching { it.recycle() } }

            when (fused) {
                is FuseOutcome.Ok -> _phase.value = Phase.Done(
                    scene = Scene3D.Points(fused.data),
                    stats = GenerationStats(
                        vertexCount = fused.data.pointCount,
                        triangleCount = 0,
                        totalMs = totalInferenceMs,
                        preprocessMs = 0,
                        inferenceMs = totalInferenceMs,
                        postprocessMs = 0,
                        meshingMs = 0,
                    ),
                    shotCount = clouds.size,
                    note = fused.note,
                )
                is FuseOutcome.Fail -> _phase.value = Phase.Failed(fused.reason)
            }
        }
    }

    /** 拼接多行说明用（避免在字符串里写转义换行）。 */
    private val SEP = System.lineSeparator()

    private sealed interface FuseOutcome {
        data class Ok(val data: PointCloudData, val note: String) : FuseOutcome
        data class Fail(val reason: String) : FuseOutcome
    }

    /**
     * 以第 0 片为基准，求其余各片到基准的相似变换，然后统一融合。
     *
     * 为什么统一变换而不是逐对串联：
     *  串联（0→1→2→…）会累积误差，第 5 片可能偏离很远。
     *  全部对基准做一次，误差不累积。
     */
    private fun registerAndFuse(
        clouds: List<PointCloudData>,
        bitmaps: List<Bitmap>,
        depths: List<com.zhongguan.imageto3d.inference.DepthMap>,
        projectors: List<com.zhongguan.imageto3d.inference.PinholeProjector>,
    ): FuseOutcome {
        val base = clouds[0]

        // 特征能用吗：位图有效 + 深度/投影器齐备
        val canRegister = bitmaps[0].width > 8 &&
            depths.size == clouds.size &&
            projectors.size == clouds.size

        val aligned = ArrayList<Pair<FloatArray, ByteArray>>(clouds.size)
        aligned.add(base.positions to base.colors)

        var okCount = 0
        var failCount = 0
        val notes = StringBuilder()

        for (i in 1 until clouds.size) {
            val other = clouds[i]

            // 用 ICP 直接配准点云。
            //
            // 之前用 ORB 特征匹配失败（实测：双向匹配仅 28 对、汉明距离中位 61/256、
            // RANSAC 内点 14.3%、尺度算出 0.24），根本原因是特征在照片上检测、
            // 深度在图 518×518 上采样，两者不同源；而 ICP 输入就是现成点云，数据一致。
            val t0 = System.currentTimeMillis()
            val result = runCatching {
                com.zhongguan.imageto3d.inference.IcpAligner.align(base.positions, other.positions)
            }.getOrNull()
            android.util.Log.i(
                "ImageTo3D",
                "icp shot$i: " + (result?.let {
                    "ok=" + it.ok + " iter=" + it.iterations + " rms=" + it.rms +
                        " pairs=" + it.correspondences + " ratio=" + it.inlierRatio +
                        " scale=" + it.transform.scale
                } ?: "null") + " ms=" + (System.currentTimeMillis() - t0),
            )

            if (result == null || !result.ok) {
                aligned.add(other.positions to other.colors)
                failCount++
                notes.append("第 ").append(i + 1).append(" 张配准失败（")
                    .append(
                        when {
                            result == null -> "点云太小或退化"
                            !result.converged -> "未收敛，对应率 " +
                                String.format("%.0f%%", result.inlierRatio * 100)
                            else -> "对应率过低 " + String.format("%.0f%%", result.inlierRatio * 100)
                        },
                    ).append("）；")
                continue
            }

            // 应用相似变换
            val src = other.positions
            val n = src.size / 3
            val moved = FloatArray(src.size)
            val tmp = FloatArray(3)
            val tr = result.transform
            for (k in 0 until n) {
                tr.apply(src[k * 3], src[k * 3 + 1], src[k * 3 + 2], tmp)
                moved[k * 3] = tmp[0]
                moved[k * 3 + 1] = tmp[1]
                moved[k * 3 + 2] = tmp[2]
            }
            aligned.add(moved to other.colors)
            okCount++
            notes.append("第 ").append(i + 1).append(" 张：scale=")
                .append(String.format("%.3f", tr.scale))
                .append(" 对应率 ").append(String.format("%.0f%%", result.inlierRatio * 100))
                .append(" RMS=").append(String.format("%.4f", result.rms))
                .append(" ").append(result.iterations).append(" 次迭代）；")
        }

        val fused = PointCloudFuser.fuse(aligned)
        android.util.Log.i(
            "ImageTo3D",
            "fuse: in=" + fused.inputPoints + " out=" + fused.outputPoints +
                " voxel=" + fused.voxelSize + " ok=" + okCount + " fail=" + failCount,
        )
        val data = PointCloudData(
            positions = fused.positions,
            colors = fused.colors,
            depthSize = base.depthSize,
            gridStep = base.gridStep,
        ).also { it.stepOverFocal = base.stepOverFocal }

        if (okCount == 0) {
            return FuseOutcome.Ok(
                data,
                "已叠加 " + clouds.size + " 片（未配准，可能错位）：" + notes,
            )
        }
        return FuseOutcome.Ok(
            data,
            "配准 " + okCount + "/" + (clouds.size - 1) + " 片，融合 " + fused.inputPoints +
                " 点 → " + fused.outputPoints + " 点（体素 " +
                String.format("%.4f", fused.voxelSize) + "）" + SEP + notes,
        )
    }

    /**
     * 特征检测用的位图：限制长边，避免 ORB 在 4000×3000 上跑太久。
     *
     * 同时要保证与深度图的对应关系不变（只等比缩放，不裁剪）。
     */
    private fun scaleForFeatures(src: Bitmap): Bitmap {
        val maxEdge = 1024
        val longEdge = maxOf(src.width, src.height)
        if (longEdge <= maxEdge) return src
        val k = maxEdge.toFloat() / longEdge
        val w = (src.width * k).toInt().coerceAtLeast(8)
        val h = (src.height * k).toInt().coerceAtLeast(8)
        return runCatching { Bitmap.createScaledBitmap(src, w, h, true) }.getOrDefault(src)
    }

    private fun decode(path: String): Bitmap? = runCatching {
        BitmapFactory.decodeFile(path)
    }.getOrNull()

    private fun emptyBitmap(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    fun cancel() {
        job?.cancel()
        job = null
        _phase.value = Phase.Capturing(shots.toList(), limit)
    }
}