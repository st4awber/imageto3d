package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 针孔反投影的正确性。
 *
 * 最关键的一条是 near_points_are_closer_than_far_points：
 * 它锁死 (1-d) 的方向，防止有人把公式改回 d*SCALE+BIAS（会得到反透视）。
 */
class PinholeProjectorTest {

    private fun projector(w: Int = 518, h: Int = 518, focal: Float = 570f) =
        PinholeProjector(focal, w, h)

    @Test
    fun near_points_are_closer_than_far_points() {
        val p = projector()
        // d = 1 表示最近，d = 0 表示最远
        val nearZ = abs(p.project(259f, 259f, 1f)[2])
        val farZ = abs(p.project(259f, 259f, 0f)[2])
        println("NEAR_Z=" + nearZ + " FAR_Z=" + farZ + " ratio=" + (farZ / nearZ))
        assertTrue("近点应更近（|z| 更小），实际 near=" + nearZ + " far=" + farZ, nearZ < farZ)
        // 远近比应显著大于 1，否则透视为空谈
        assertTrue("far/near 应 > 2.0，实际 " + (farZ / nearZ), farZ / nearZ > 2.0f)
    }

    @Test
    fun z_span_matches_constants() {
        val p = projector()
        val nearZ = abs(p.project(0f, 0f, 1f)[2])
        val farZ = abs(p.project(0f, 0f, 0f)[2])
        val span = farZ - nearZ
        println("Z_SPAN=" + span)
        assertEquals("z 跨度应等于 DEPTH_SCALE", ProjectionConstants.DEPTH_SCALE, span, 1e-4f)
        assertTrue("验收要求 z 跨度 > 2.0", span > 2.0f)
    }

    @Test
    fun z_bounds_are_bias_and_bias_plus_scale() {
        val p = projector()
        assertEquals(ProjectionConstants.DEPTH_BIAS, p.depthToZ(1f), 1e-4f)
        assertEquals(
            ProjectionConstants.DEPTH_BIAS + ProjectionConstants.DEPTH_SCALE,
            p.depthToZ(0f),
            1e-4f,
        )
    }

    @Test
    fun perspective_cone_widens_with_distance() {
        val p = projector(518, 518, 570f)
        // 同一像素位置，远处应得到更大的 |x|（透视锥展宽）
        val nearX = abs(p.project(518f, 259f, 1f)[0])
        val farX = abs(p.project(518f, 259f, 0f)[0])
        println("NEAR_X=" + nearX + " FAR_X=" + farX + " ratio=" + (farX / nearX))
        assertTrue("远处 X 跨度应更大", farX > nearX)
        assertTrue("展宽比应 > 2.0", farX / nearX > 2.0f)
    }

    @Test
    fun center_pixel_maps_to_zero_xy() {
        val p = projector()
        val v = p.project(p.cx, p.cy, 0.5f)
        assertEquals(0f, v[0], 1e-4f)
        assertEquals(0f, v[1], 1e-4f)
    }

    @Test
    fun y_axis_is_flipped() {
        val p = projector()
        // 图像上方（py 小）应对应世界 y 正方向
        val top = p.project(p.cx, 0f, 0.5f)
        val bottom = p.project(p.cx, 518f, 0.5f)
        assertTrue("图像顶端应对应世界 +y", top[1] > 0f)
        assertTrue("图像底端应对应世界 -y", bottom[1] < 0f)
    }

    @Test
    fun focal_scaling_shrinks_world_extent() {
        val wide = PinholeProjector(300f, 518, 518)
        val tele = PinholeProjector(3000f, 518, 518)
        val wideX = abs(wide.project(518f, 259f, 0.5f)[0])
        val teleX = abs(tele.project(518f, 259f, 0.5f)[0])
        assertTrue("焦距越大视野越窄（|x| 越小）", teleX < wideX)
        // 焦距 10 倍 → 位移 1/10
        assertEquals(wideX / 10f, teleX, wideX * 0.01f)
    }

    @Test
    fun estimate_focal_used_when_null() {
        val p = PinholeProjector.create(800, 600, null)
        val expected = 800 * ProjectionConstants.ESTIMATED_FOCAL_RATIO
        assertEquals(expected, p.focalPx, 1e-3f)
    }

    @Test
    fun invalid_focal_falls_back_to_estimate() {
        val a = PinholeProjector.create(800, 600, 0f)
        val b = PinholeProjector.create(800, 600, Float.NaN)
        val c = PinholeProjector.create(800, 600, 1.5f)
        val expected = 800 * ProjectionConstants.ESTIMATED_FOCAL_RATIO
        assertEquals(expected, a.focalPx, 1e-3f)
        assertEquals(expected, b.focalPx, 1e-3f)
        assertEquals("过小焦距也应回退", expected, c.focalPx, 1e-3f)
    }

    @Test
    fun world_spacing_scales_with_depth() {
        val p = projector()
        val near = p.worldSpacing(1f, 1f)
        val far = p.worldSpacing(0f, 1f)
        assertTrue("远处点间距应更大", far > near)
    }

    @Test
    fun no_nan_for_extreme_inputs() {
        val p = projector()
        val cases = listOf(
            0f to 0f,
            518f to 518f,
            -1000f to 5000f,
            1e6f to -1e6f,
        )
        for ((x, y) in cases) {
            for (d in listOf(0f, 0.5f, 1f, -1f, 2f)) {
                val v = p.project(x, y, d)
                assertTrue("不得含 NaN（x=$x y=$y d=$d）", v.none { it.isNaN() })
                assertTrue("不得含 Inf（x=$x y=$y d=$d）", v.none { it.isInfinite() })
            }
        }
    }
}
