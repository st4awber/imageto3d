package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 点云几何的验收断言（阶段 5 的 5.4 验收标准）。
 *
 * 这些是本阶段的核心：
 *  - Z 跨度 > 2.0（旧平面浮雕只有 0.74）
 *  - 远近展宽比 > 2.0（旧浮雕没有透视锥，恒为 1.0）
 *  - 近点 |worldZ| < 远点 |worldZ|（锁死 (1-d) 方向）
 */
class SceneBuilderTest {

    /** 构造一个「中心近、四周远」的径向深度图。 */
    private fun radialDepth(size: Int = 64): DepthMap {
        val v = FloatArray(size * size)
        val c = (size - 1) / 2f
        for (y in 0 until size) {
            for (x in 0 until size) {
                val dx = (x - c) / c
                val dy = (y - c) / c
                val r = kotlin.math.sqrt(dx * dx + dy * dy)
                // 中心 1（近）、边缘 0（远）
                v[y * size + x] = (1f - r.coerceIn(0f, 1f)) * 100f
            }
        }
        return DepthMap(v, size, size)
    }

    private fun projector(size: Int = 64) =
        PinholeProjector.create(size, size, null)

    @Test
    fun z_span_exceeds_acceptance_threshold() {
        val depth = radialDepth()
        val g = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 64, bakeLighting = false, edgeCullThreshold = 0f),
        )
        println("Z_SPAN=" + g.stats.zSpan + " ZMIN=" + g.stats.zMin + " ZMAX=" + g.stats.zMax)
        assertTrue("Z 跨度应 > 2.0，实际 " + g.stats.zSpan, g.stats.zSpan > 2.0f)
    }

    @Test
    fun near_far_width_ratio_passes() {
        val depth = radialDepth()
        val g = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 64, bakeLighting = false, edgeCullThreshold = 0f),
        )
        println("WIDTH_RATIO=" + g.stats.widthRatio +
            " nearX=" + g.stats.nearXSpan + " farX=" + g.stats.farXSpan)
        assertTrue("远近展宽比应 > 2.0，实际 " + g.stats.widthRatio, g.stats.widthRatio > 2.0f)
    }

    @Test
    fun near_points_have_smaller_abs_z() {
        val depth = radialDepth()
        val g = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 64, bakeLighting = false, edgeCullThreshold = 0f),
        )
        // 中心像素（最近）与边缘像素（最远）的 |z|
        val size = 64
        val centerIdx = (size / 2) * size + size / 2
        var centerZ = 0f
        var edgeZ = 0f
        for (i in 0 until g.count) {
            val sx = g.srcX[i].toInt()
            val sy = g.srcY[i].toInt()
            if (sx == size / 2 && sy == size / 2) centerZ = abs(g.positions[i * 3 + 2])
            if (sx == 0 && sy == 0) edgeZ = abs(g.positions[i * 3 + 2])
        }
        println("NEAR_ABS_Z=" + centerZ + " FAR_ABS_Z=" + edgeZ)
        assertTrue("中心（近）|z| 必须小于边缘（远）", centerZ < edgeZ)
    }

    @Test
    fun point_count_matches_target_width() {
        val depth = radialDepth()
        val g = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 32, bakeLighting = false, edgeCullThreshold = 0f),
        )
        // 32 宽的正方形 → 约 1024 点
        println("POINTS=" + g.count)
        assertTrue("点数应接近 targetWidth^2", g.count in 900..1100)
    }

    @Test
    fun edge_cull_reduces_points() {
        val depth = radialDepth()
        val noCull = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 48, bakeLighting = false, edgeCullThreshold = 0f),
        )
        val culled = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 48, bakeLighting = false, edgeCullThreshold = 0.05f),
        )
        println("NO_CULL=" + noCull.count + " CULLED=" + culled.count)
        assertTrue("边缘剔除应减少点数", culled.count <= noCull.count)
        assertTrue("不应把点全剔掉", culled.count > noCull.count / 2)
    }

    @Test
    fun shade_is_in_valid_range() {
        val depth = radialDepth()
        val g = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 48, bakeLighting = true, edgeCullThreshold = 0f),
        )
        var min = Float.MAX_VALUE
        var max = -Float.MAX_VALUE
        for (s in g.shades) {
            if (s < min) min = s
            if (s > max) max = s
        }
        println("SHADE_MIN=" + min + " SHADE_MAX=" + max)
        assertTrue("光照系数应在 [0.6,1.0]，实际 min=" + min, min >= 0.6f)
        assertTrue("光照系数不应超过 1.02，实际 max=" + max, max <= 1.02f)
    }

    @Test
    fun mask_limits_points() {
        val depth = radialDepth()
        val mask = SelectionMask.fromRect(SelectionHint(16, 16, 48, 48), 64, 64)
        val full = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 64, bakeLighting = false, edgeCullThreshold = 0f),
        )
        val masked = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 64, bakeLighting = false, edgeCullThreshold = 0f),
            mask,
        )
        println("FULL=" + full.count + " MASKED=" + masked.count)
        assertTrue("掩码应显著减少点数", masked.count < full.count)
        // 32x32 / 64x64 = 1/4
        val ratio = masked.count.toFloat() / full.count
        assertTrue("应约为 1/4，实际 " + ratio, abs(ratio - 0.25f) < 0.06f)
    }

    @Test
    fun no_nan_in_positions() {
        val depth = radialDepth()
        val g = PointCloudCore.buildGeometry(
            depth, projector(),
            PointCloudCore.Options(targetWidth = 32, bakeLighting = true, edgeCullThreshold = 0.05f),
        )
        assertTrue("位置不得含 NaN", g.positions.none { it.isNaN() })
        assertTrue("位置不得含 Inf", g.positions.none { it.isInfinite() })
    }
}
