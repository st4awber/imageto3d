package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 双线性采样：边界、越界钳制、插值连续性。 */
class DepthSamplerTest {

    /** 构造一个横向线性递增的深度图，便于精确验算。 */
    private fun linearDepth(w: Int, h: Int): DepthMap {
        // 原始值 0..(w-1)，归一化后约等于线性
        val values = FloatArray(w * h) { i -> (i % w).toFloat() }
        return DepthMap(values, w, h)
    }

    @Test
    fun integer_coordinates_match_exact_values() {
        val d = linearDepth(10, 10)
        for (x in 0 until 10) {
            val expected = d.normalized(0 * 10 + x)
            assertEquals("x=$x", expected, DepthSampler.sampleBilinear(d, x.toFloat(), 0f), 1e-4f)
        }
    }

    @Test
    fun midpoint_is_average_of_neighbours() {
        val d = linearDepth(10, 10)
        val left = d.normalized(3)
        val right = d.normalized(4)
        val mid = DepthSampler.sampleBilinear(d, 3.5f, 0f)
        assertEquals((left + right) / 2f, mid, 1e-4f)
    }

    @Test
    fun out_of_bounds_is_clamped() {
        val d = linearDepth(10, 10)
        val leftEdge = DepthSampler.sampleBilinear(d, -1000f, -1000f)
        val rightEdge = DepthSampler.sampleBilinear(d, 9999f, 9999f)
        assertEquals("越界左应钳到 (0,0)", d.normalized(0), leftEdge, 1e-4f)
        assertEquals("越界右应钳到最后一点", d.normalized(9 * 10 + 9), rightEdge, 1e-4f)
    }

    @Test
    fun result_always_in_unit_range() {
        val d = linearDepth(7, 5)
        var y = -2f
        while (y < 8f) {
            var x = -2f
            while (x < 10f) {
                val v = DepthSampler.sampleBilinear(d, x, y)
                assertTrue("越界采样应仍在 [0,1]：x=$x y=$y v=$v", v in 0f..1f)
                x += 0.37f
            }
            y += 0.41f
        }
    }

    @Test
    fun single_pixel_image_is_safe() {
        val d = DepthMap(floatArrayOf(5f), 1, 1)
        val v = DepthSampler.sampleBilinear(d, 0f, 0f)
        assertTrue("单像素不应 NaN", !v.isNaN())
    }

    @Test
    fun gradient_is_zero_on_flat_region() {
        val values = FloatArray(100) { 3f }
        val d = DepthMap(values, 10, 10)
        assertEquals(0f, DepthSampler.localGradient(d, 5, 5), 1e-5f)
    }

    @Test
    fun gradient_detects_step() {
        // 左右两半深度突变
        val w = 10; val h = 10
        val values = FloatArray(w * h) { i -> if (i % w < 5) 0f else 100f }
        val d = DepthMap(values, w, h)
        val g = DepthSampler.localGradient(d, 5, 5)
        assertTrue("应检测到台阶，实际 $g", g > 0.5f)
    }

    @Test
    fun gradient_handles_corners() {
        val d = linearDepth(10, 10)
        // 四个角不应越界崩溃
        DepthSampler.localGradient(d, 0, 0)
        DepthSampler.localGradient(d, 9, 0)
        DepthSampler.localGradient(d, 0, 9)
        DepthSampler.localGradient(d, 9, 9)
    }
}
