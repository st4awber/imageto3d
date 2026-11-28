package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 深度图鲁棒归一化的边界行为。 */
class DepthMapTest {

    private fun linear(count: Int, from: Float, to: Float) =
        FloatArray(count) { i -> from + (to - from) * i / (count - 1).coerceAtLeast(1) }

    @Test
    fun robust_range_ignores_extremes() {
        // 100 个正常值 + 各 1 个极端值；2/98 分位应排除极端值
        val values = FloatArray(102) { i ->
            when (i) {
                0 -> -1000f
                101 -> 1000f
                else -> i.toFloat()
            }
        }
        val d = DepthMap(values, 102, 1)
        assertTrue("low 不应被极端值拉低：${d.robustLo}", d.robustLo > -100f)
        assertTrue("high 不应被极端值拉高：${d.robustHi}", d.robustHi < 1000f)
    }

    @Test
    fun normalized_is_clamped_to_unit_range() {
        val d = DepthMap(linear(1000, 0f, 10f), 100, 10)
        for (i in 0 until 1000) {
            val v = d.normalized(i)
            assertTrue("normalized 越界: $v", v in 0f..1f)
        }
    }

    @Test
    fun normalized_preserves_order() {
        val values = linear(500, 1f, 5f)
        val d = DepthMap(values, 50, 10)
        var prev = -1f
        for (i in 0 until 500) {
            val v = d.normalized(i)
            assertTrue("单调性被破坏 at $i", v >= prev - 1e-6f)
            prev = v
        }
    }

    @Test
    fun constant_depth_does_not_divide_by_zero() {
        val d = DepthMap(FloatArray(100) { 3f }, 10, 10)
        val v = d.normalized(0)
        assertTrue("常量深度不应产生 NaN：$v", !v.isNaN())
        assertTrue(v in 0f..1f)
    }

    @Test
    fun robust_hi_always_greater_than_lo() {
        val d = DepthMap(FloatArray(10) { 1f }, 10, 1)
        assertTrue(d.robustHi > d.robustLo)
        assertTrue(abs(d.robustHi - d.robustLo) > 0f)
    }

    @Test
    fun larger_value_means_closer() {
        // 契约：larger = closer（inverse depth）
        val d = DepthMap(floatArrayOf(0f, 0.5f, 1f), 3, 1)
        assertTrue("大值应归一化到接近 1", d.normalized(2) > d.normalized(0))
    }
}
