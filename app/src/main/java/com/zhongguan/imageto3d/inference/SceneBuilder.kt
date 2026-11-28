package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap
import android.util.Log

/**
 * 场景几何构建（针孔透视反投影）。
 *
 * 与旧的平面浮雕的本质区别：
 *  旧：x/y 固定在平面，只有 z 摆动，是位移贴图；Z 跨度恒为 0.92，无透视锥
 *  新：x/y/z 都由 (像素, 深度) 反投影得到，是真实透视锥；Z 跨度 3.0
 *
 * 本类只负责**取色**（需要 Bitmap）；几何与统计全部委托给 [PointCloudCore]。
 * 之所以这样拆：
 *  1. PointCloudCore 不依赖 Android，可在 JVM 单测直接验证
 *  2. 避免两份 distinct 的几何/统计实现漂移（曾因重复实现导致修复不生效）
 */
object SceneBuilder {

    private const val TAG = "ImageTo3D"

    init {
        PointCloudCore.logger = { msg -> Log.i(TAG, msg) }
        InflationCore.logger = { msg -> Log.i(TAG, msg) }
    }

    /** 构建参数。 */
    data class Options(
        val targetWidth: Int = ProjectionConstants.DEFAULT_POINTCLOUD_WIDTH,
        val enhanceColors: Boolean = true,
        val bakeLighting: Boolean = true,
        val edgeCullThreshold: Float = 0.05f,
    )

    /** 构建结果，附带验收用几何统计。 */
    data class BuildStats(
        val pointCount: Int,
        val zMin: Float,
        val zMax: Float,
        val zSpan: Float,
        val nearXSpan: Float,
        val farXSpan: Float,
        val elapsedMs: Long,
        val projectMs: Long = 0,
        val statsMs: Long = 0,
    ) {
        val widthRatio: Float get() = if (nearXSpan <= 1e-6f) 0f else farXSpan / nearXSpan

        companion object {
            fun from(core: PointCloudCore.BuildStats) = BuildStats(
                pointCount = core.pointCount,
                zMin = core.zMin,
                zMax = core.zMax,
                zSpan = core.zSpan,
                nearXSpan = core.nearXSpan,
                farXSpan = core.farXSpan,
                elapsedMs = core.elapsedMs,
                projectMs = core.projectMs,
                statsMs = core.statsMs,
            )
        }
    }

    /**
     * 首次调用预热：JIT/类加载的开销计入 buildMs 会严重失真
     * （实测首次 20s、后续 269ms）。用一个极小规模跑一遍把类加载摊掉。
     */
    private var warmedUp = false

    private fun warmUp() {
        if (warmedUp) return
        warmedUp = true
        runCatching {
            val s = 8
            val d = DepthMap(FloatArray(s * s) { 1f }, s, s)
            val pr = PinholeProjector(focalPx = s.toFloat(), width = s, height = s)
            PointCloudCore.buildGeometry(
                d, pr,
                PointCloudCore.Options(targetWidth = 8, bakeLighting = true, edgeCullThreshold = 0f),
            )
        }
    }

    /** 立体补全配置。 */
    data class InflateOptions(
        val enabled: Boolean = true,
        /** C1：最厚处相对深度的比例。0.20 比 0.35 收敛，形状更接近原物体。 */
        val strength: Float = 0.20f,
        /** 背面亮度系数。0.82 让背面可辨，不再全黑。 */
        val darken: Float = 0.82f,
        /** C2：局部曲率调制强度。平坦面打折，曲面保持 → 消除「气球感」。 */
        val curvatureMix: Float = 0.75f,
        /** 过渡层数。2 层足够填缝，比 3 层省 25% 点数。 */
        val layers: Int = 2,
    )

    /** 场景模式：全幅点云。mask 为 null 表示全幅。 */
    fun buildPointCloud(
        depth: DepthMap,
        source: Bitmap,
        projector: PinholeProjector,
        options: Options = Options(),
        mask: SelectionMask? = null,
        inflate: InflateOptions = InflateOptions(),
    ): Pair<PointCloudData, BuildStats> {
        // 预热不计入计时
        warmUp()

        val start = System.currentTimeMillis()

        // 1) 几何（纯 Kotlin，可单测）
        val coreOptions = PointCloudCore.Options(
            targetWidth = options.targetWidth,
            bakeLighting = options.bakeLighting,
            edgeCullThreshold = options.edgeCullThreshold,
        )
        val geo = PointCloudCore.buildGeometry(depth, projector, coreOptions, mask)
        val n = geo.count

        // 2) 取色（需要 Bitmap）
        val sw = source.width
        val sh = source.height
        val pixels = IntArray(sw * sh)
        source.getPixels(pixels, 0, sw, 0, 0, sw, sh)

        val colors = ByteArray(n * 3)
        for (i in 0 until n) {
            val tx = ((geo.srcX[i] / depth.width) * sw).toInt().coerceIn(0, sw - 1)
            val ty = ((geo.srcY[i] / depth.height) * sh).toInt().coerceIn(0, sh - 1)
            val px = pixels[ty * sw + tx]
            var red = ((px shr 16) and 0xFF) / 255f
            var green = ((px shr 8) and 0xFF) / 255f
            var blue = (px and 0xFF) / 255f

            if (options.enhanceColors) {
                val luma = 0.299f * red + 0.587f * green + 0.114f * blue
                red = (luma + (red - luma) * 1.18f - 0.5f) * 1.06f + 0.5f
                green = (luma + (green - luma) * 1.18f - 0.5f) * 1.06f + 0.5f
                blue = (luma + (blue - luma) * 1.18f - 0.5f) * 1.06f + 0.5f
            }
            val shade = geo.shades[i]
            red *= shade
            green *= shade
            blue *= shade

            colors[i * 3] = (red.coerceIn(0f, 1f) * 255f).toInt().toByte()
            colors[i * 3 + 1] = (green.coerceIn(0f, 1f) * 255f).toInt().toByte()
            colors[i * 3 + 2] = (blue.coerceIn(0f, 1f) * 255f).toInt().toByte()
        }

        val stats = BuildStats.from(geo.stats).copy(
            elapsedMs = System.currentTimeMillis() - start,
        )
        Log.i(
            TAG,
            "pointcloud n=" + n + " zSpan=" + stats.zSpan +
                " widthRatio=" + stats.widthRatio + " ms=" + stats.elapsedMs,
        )
        // 传入深度图尺寸与步长，供渲染层换算点大小
        val gridStep = (depth.width + options.targetWidth - 1) / options.targetWidth

        // 逐点深度斜率：用于渲染时按表面朝向算点大小。
        // 对每个点取左右/上下邻点的深度差，编码成 Short。
        val slopes = ShortArray(n * 2)
        run {
            val dw = depth.width
            val dh = depth.height
            val focal = projector.focalPx
            // 深度→世界 z 的换算：与 PointCloudCore 一致
            val scale = ProjectionConstants.DEPTH_SCALE
            val bias = ProjectionConstants.DEPTH_BIAS
            fun zAt(sx: Float, sy: Float): Float {
                val ix = sx.toInt().coerceIn(0, dw - 1)
                val iy = sy.toInt().coerceIn(0, dh - 1)
                val d = depth.normalized(iy * dw + ix)
                return (1f - d) * scale + bias
            }
            for (i in 0 until n) {
                val px = geo.srcX[i]
                val py = geo.srcY[i]
                val z = zAt(px, py)
                val spacing = z * gridStep / focal
                val leftZ = zAt(px - gridStep, py)
                val rightZ = zAt(px + gridStep, py)
                val topZ = zAt(px, py - gridStep)
                val bottomZ = zAt(px, py + gridStep)
                slopes[i * 2] = com.zhongguan.imageto3d.render.PointFootprint
                    .slope(z, leftZ, rightZ, spacing)
                // 图像行向下，世界 y 向上，所以上下要交换
                slopes[i * 2 + 1] = com.zhongguan.imageto3d.render.PointFootprint
                    .slope(z, bottomZ, topZ, spacing)
            }
        }

        // 3) 立体补全：造背面，解决「转过去是空的」
        var finalPos = geo.positions
        var finalCol = colors
        var backCount = 0
        if (inflate.enabled && inflate.strength > 0f) {
            val solidMask = mask?.let { m ->
                BooleanArray(depth.width * depth.height) { i ->
                    m.isSelected(i % depth.width, i / depth.width)
                }
            }
            val inf = InflationCore.inflate(
                positions = geo.positions,
                colors = colors,
                srcX = geo.srcX,
                srcY = geo.srcY,
                depthWidth = depth.width,
                depthHeight = depth.height,
                solid = solidMask,
                strength = inflate.strength,
                darken = inflate.darken,
                curvatureMix = inflate.curvatureMix,
                layers = inflate.layers,
            )
            finalPos = inf.positions
            finalCol = inf.colors
            backCount = inf.addedPoints
            Log.i(
                TAG,
                "inflate: front=" + n + " back=" + backCount +
                    " maxThickness=" + inf.maxThickness,
            )
        }

        // inflate 会让点数翻倍，但斜率只对前壳有意义；
        // 背面点直接用 0（各向同性），避免复用错误的斜率。
        val finalSlopes = if (finalPos.size / 3 == n) slopes else {
            val s = ShortArray((finalPos.size / 3) * 2)
            System.arraycopy(slopes, 0, s, 0, slopes.size)
            s
        }

        return PointCloudData(
            positions = finalPos,
            colors = finalCol,
            slopes = finalSlopes,
            depthSize = depth.width,
            gridStep = gridStep.coerceAtLeast(1),
        ).also { it.stepOverFocal = gridStep / projector.focalPx } to stats
    }
}
