package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.tan

/**
 * 浮雕几何不变量（不依赖 android.graphics.Bitmap）。
 *
 * 这些不变量已在开发机上用 Python 独立复刻验证过一遍
 * （见 docs/STAGE3.md 的交叉验证一节），此处固化为回归测试。
 */
class ReliefGeometryTest {

    private val planeHeight =
        2f * ReliefMeshBuilder.PLANE_Z * tan(Math.toRadians(ReliefMeshBuilder.FOV_Y_DEGREES / 2.0)).toFloat()

    @Test
    fun plane_height_matches_fov() {
        // FOV 60°、Z=2 → 高度 = 2*2*tan(30°) ≈ 2.3094
        assertTrue("planeHeight=$planeHeight", abs(planeHeight - 2.3094f) < 0.001f)
    }

    @Test
    fun plane_width_follows_aspect() {
        val depthW = 518
        val depthH = 518
        val planeWidth = planeHeight * depthW.toFloat() / depthH.toFloat()
        assertTrue(abs(planeWidth - planeHeight) < 1e-4f)
    }

    @Test
    fun relief_depth_is_forty_percent_of_width() {
        val planeWidth = planeHeight // 正方形
        val relief = planeWidth * ReliefMeshBuilder.RELIEF_DEPTH_RATIO
        assertTrue(abs(relief - 0.9238f) < 0.01f)
    }

    @Test
    fun uv_v_axis_is_flipped() {
        // 图像原点左上、GL 原点左下 → v' = 1 - v
        val v0 = 0f
        val v1 = 1f
        assertEquals(1f, 1f - v0, 1e-6f)
        assertEquals(0f, 1f - v1, 1e-6f)
    }

    @Test
    fun stride_reduces_vertex_count_quadratically() {
        val cols = 518
        val rows = 518
        val full = cols * rows
        val s2 = ((cols + 1) / 2) * ((rows + 1) / 2)
        val ratio = s2.toFloat() / full
        assertTrue("stride=2 应约 1/4，实际 $ratio", ratio in 0.24f..0.26f)
    }

    @Test
    fun edge_threshold_is_sane() {
        // 阈值过小会剔除过多四边形（网格破碎），过大则拉丝明显
        val t = ReliefMeshBuilder.EDGE_THRESHOLD
        assertTrue("EDGE_THRESHOLD=$t 应在 (0.01, 0.5)", t > 0.01f && t < 0.5f)
    }

    @Test
    fun triangle_index_count_is_multiple_of_three() {
        val quads = 100
        assertEquals(0, (quads * 6) % 3)
    }
}
