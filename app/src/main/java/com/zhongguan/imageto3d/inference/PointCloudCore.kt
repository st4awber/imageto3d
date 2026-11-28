package com.zhongguan.imageto3d.inference

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 纯几何点云构建（不依赖 Android Bitmap，可在 JVM 单测直接跑）。
 *
 * 与 SceneBuilder 的分工：
 *  - 本类负责 位置反投影 + 光照烘焙 的数学部分
 *  - SceneBuilder 负责取色（需要 Bitmap）并调用本类
 *
 * 这样拆分的目的是让「Z 跨度 / 透视展宽」这些验收指标可以被单元测试锁定，
 * 而不是只能在真机上看截图。
 */
object PointCloudCore {

    /**
     * 可注入的日志回调。
     *
     * 不直接调 android.util.Log：该类在 JVM 单测中未实现（"Method i not mocked"），
     * 会让整个纯几何层的测试全军覆没。生产代码在 SceneBuilder 里注入真实实现。
     */
    var logger: ((String) -> Unit)? = null

    data class Options(
        val targetWidth: Int = ProjectionConstants.DEFAULT_POINTCLOUD_WIDTH,
        val bakeLighting: Boolean = true,
        val edgeCullThreshold: Float = 0.05f,
    )

    data class BuildStats(
        val pointCount: Int,
        val zMin: Float,
        val zMax: Float,
        val zSpan: Float,
        val nearXSpan: Float,
        val farXSpan: Float,
        val elapsedMs: Long,
        /** 分阶段耗时，用于定位性能瓶颈。 */
        val projectMs: Long = 0,
        val cullMs: Long = 0,
        val statsMs: Long = 0,
    ) {
        val widthRatio: Float get() = if (nearXSpan <= 1e-6f) 0f else farXSpan / nearXSpan
    }

    /**
     * 只算位置与光照系数，颜色由调用方填充。
     *
     * @return positions(N*3)、shade(N)、对应的源像素坐标(N*2)、几何统计
     */
    data class Geometry(
        val positions: FloatArray,
        val shades: FloatArray,
        val srcX: FloatArray,
        val srcY: FloatArray,
        val stats: BuildStats,
    ) {
        val count: Int get() = positions.size / 3
    }

    fun buildGeometry(
        depth: DepthMap,
        projector: PinholeProjector,
        options: Options = Options(),
        mask: SelectionMask? = null,
    ): Geometry {
        val start = System.currentTimeMillis()

        val width = options.targetWidth.coerceIn(16, ProjectionConstants.MAX_POINTCLOUD_WIDTH)
        val height = max(1, (width.toFloat() * depth.height / depth.width).toInt())
        val stepX = depth.width.toFloat() / width
        val stepY = depth.height.toFloat() / height

        // 预计算归一化 LUT，热路径不再重复做 min/max/clamp
        val lut = DepthSampler.buildNormalizedLut(depth)
        val dw = depth.width
        val dh = depth.height

        val maxPoints = width * height
        val posBuf = FloatArray(maxPoints * 3)
        val shadeBuf = FloatArray(maxPoints)
        val sxBuf = FloatArray(maxPoints)
        val syBuf = FloatArray(maxPoints)
        var count = 0
        var zMin = Float.MAX_VALUE
        var zMax = -Float.MAX_VALUE

        val projectStart = System.currentTimeMillis()
        val p = FloatArray(3)
        for (r in 0 until height) {
            val srcY = r * stepY
            for (c in 0 until width) {
                val srcX = c * stepX

                if (mask != null) {
                    val mx = srcX.toInt().coerceIn(0, mask.width - 1)
                    val my = srcY.toInt().coerceIn(0, mask.height - 1)
                    if (!mask.isSelected(mx, my)) continue
                }

                // stepX/stepY 常为整数（500 宽 / 518 深 ≈ 1.036，非整数），
                // 但采样点固定，可避免重复的 coerceIn。
                val d = DepthSampler.sampleBilinearLut(lut, dw, dh, srcX, srcY)

                if (options.edgeCullThreshold > 0f) {
                    val g = DepthSampler.localGradient(
                        depth,
                        srcX.toInt().coerceIn(0, depth.width - 1),
                        srcY.toInt().coerceIn(0, depth.height - 1),
                    )
                    if (g > options.edgeCullThreshold) continue
                }
                // 说明：localGradient 内部已对深度做归一化，此处不再重复采样

                projector.project(srcX, srcY, d, p)
                posBuf[count * 3] = p[0]
                posBuf[count * 3 + 1] = p[1]
                posBuf[count * 3 + 2] = p[2]
                if (p[2] < zMin) zMin = p[2]
                if (p[2] > zMax) zMax = p[2]

                shadeBuf[count] = if (options.bakeLighting) {
                    lambertShadeLut(lut, dw, dh, srcX, srcY, d)
                } else 1f
                sxBuf[count] = srcX
                syBuf[count] = srcY
                count++
            }
        }

        val projectMs = System.currentTimeMillis() - projectStart
        val copyStart = System.currentTimeMillis()

        val positions = posBuf.copyOf(count * 3)
        val shades = shadeBuf.copyOf(count)
        val srcXs = sxBuf.copyOf(count)
        val srcYs = syBuf.copyOf(count)
        val copyMs = System.currentTimeMillis() - copyStart

        val statsStart = System.currentTimeMillis()
        val coreStats = computeStats(positions, count, zMin, zMax, 0L)
        val statsMs = System.currentTimeMillis() - statsStart
        val stats = coreStats.copy(
            elapsedMs = System.currentTimeMillis() - start,
            projectMs = projectMs + copyMs,
            statsMs = statsMs,
        )
        logger?.invoke(
            "geometry n=" + count + " span=" + stats.zSpan + " widthRatio=" + stats.widthRatio +
                " project+cull=" + stats.projectMs + "ms stats=" + stats.statsMs + "ms",
        )
        return Geometry(positions, shades, srcXs, srcYs, stats)
    }

    /** LUT 版 Lambert：热路径用，避免每点 16 次重复归一化。 */
    private fun lambertShadeLut(
        lut: FloatArray,
        width: Int,
        height: Int,
        x: Float,
        y: Float,
        centerDepth: Float,
    ): Float {
        val eps = 1.5f
        val dl = DepthSampler.sampleBilinearLut(lut, width, height, x - eps, y)
        val dr = DepthSampler.sampleBilinearLut(lut, width, height, x + eps, y)
        val du = DepthSampler.sampleBilinearLut(lut, width, height, x, y - eps)
        val dd = DepthSampler.sampleBilinearLut(lut, width, height, x, y + eps)

        val maxDelta = max(
            max(abs(dl - centerDepth), abs(dr - centerDepth)),
            max(abs(du - centerDepth), abs(dd - centerDepth)),
        )
        if (maxDelta > 0.3f) return 1f

        val gx = (dr - dl) * 0.5f
        val gy = (dd - du) * 0.5f
        var nx = -gx
        var ny = gy
        val nz = 1f
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-6f) return 1f
        nx /= len
        ny /= len

        val lx = -0.45f
        val ly = 0.55f
        val lz = 0.70f
        val dot = max(0f, nx * lx + ny * ly + (nz / len) * lz)
        return 0.62f + 0.38f * dot
    }

    private fun lambertShade(depth: DepthMap, x: Float, y: Float, centerDepth: Float): Float {
        val eps = 1.5f
        val dl = DepthSampler.sampleBilinear(depth, x - eps, y)
        val dr = DepthSampler.sampleBilinear(depth, x + eps, y)
        val du = DepthSampler.sampleBilinear(depth, x, y - eps)
        val dd = DepthSampler.sampleBilinear(depth, x, y + eps)

        val maxDelta = max(
            max(abs(dl - centerDepth), abs(dr - centerDepth)),
            max(abs(du - centerDepth), abs(dd - centerDepth)),
        )
        if (maxDelta > 0.3f) return 1f

        val gx = (dr - dl) * 0.5f
        val gy = (dd - du) * 0.5f
        var nx = -gx
        var ny = gy
        val nz = 1f
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-6f) return 1f
        nx /= len
        ny /= len

        val lx = -0.45f
        val ly = 0.55f
        val lz = 0.70f
        val dot = max(0f, nx * lx + ny * ly + (nz / len) * lz)
        return 0.62f + 0.38f * dot
    }

    /** 2/98 分位跨度，抗离群点。 */
    private fun robustSpan(values: MutableList<Float>): Float {
        if (values.size < 5) return 0f
        values.sort()
        val lo = values[(values.size * 0.02f).toInt().coerceIn(0, values.size - 1)]
        val hi = values[(values.size * 0.98f).toInt().coerceIn(0, values.size - 1)]
        return if (hi > lo) hi - lo else 0f
    }

    private fun computeStats(
        positions: FloatArray,
        n: Int,
        zMin: Float,
        zMax: Float,
        elapsedMs: Long,
    ): BuildStats {
        if (n == 0) return BuildStats(0, 0f, 0f, 0f, 0f, 0f, elapsedMs)

        // 按 |z| 排序：相机朝 -z，z 为负数，直接按有符号值排序会把"最远"
        // 当成"最近"。|z| 才是到相机平面的距离，小 = 近。
        val absZ = FloatArray(n) { abs(positions[it * 3 + 2]) }
        val sorted = absZ.copyOf().also { it.sort() }
        val nearCut = sorted[(n * 0.10f).toInt().coerceIn(0, n - 1)]
        val farCut = sorted[(n * 0.90f).toInt().coerceIn(0, n - 1)]

        // 用 2/98 分位衡量跨度，而不是 min/max：
        // 实测真实照片时，近处 10% 的点里混入极少数 X 极大的离群点
        // （遮挡边界处的错误反投影），min/max 会被它们主导，
        // 导致跨度比算成 0.30（应 > 2.0）。分位数对该问题免疫。
        val nearXs = ArrayList<Float>(1024)
        val farXs = ArrayList<Float>(1024)
        for (i in 0 until n) {
            val z = absZ[i]
            val x = positions[i * 3]
            if (z <= nearCut) nearXs.add(x)
            if (z >= farCut) farXs.add(x)
        }
        val nearSpan = robustSpan(nearXs)
        val farSpan = robustSpan(farXs)

        return BuildStats(
            pointCount = n,
            zMin = zMin,
            zMax = zMax,
            zSpan = if (zMax > zMin) zMax - zMin else 0f,
            nearXSpan = nearSpan,
            farXSpan = farSpan,
            elapsedMs = elapsedMs,
        )
    }
}
