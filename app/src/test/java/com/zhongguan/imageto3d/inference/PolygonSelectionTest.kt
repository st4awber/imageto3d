package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 多边形栅格化：矩形、三角形、凹多边形、退化输入。 */
class PolygonSelectionTest {

    private fun P(x: Float, y: Float) = PolygonSelection.Point(x, y)

    @Test
    fun rectangle_fills_expected_area() {
        // 中间一半的区域：(0.25,0.25) - (0.75,0.75)，面积应为 1/4
        val m = PolygonSelection.rasterize(
            listOf(P(0.25f, 0.25f), P(0.75f, 0.25f), P(0.75f, 0.75f), P(0.25f, 0.75f)),
            width = 100, height = 100,
        )
        assertNotNull(m)
        // 容差放宽：边界像素归属会有 1-2% 的偏差
        assertEquals("矩形应覆盖约 25%", 0.25f, m!!.selectedRatio, 0.03f)
    }

    @Test
    fun triangle_covers_half_of_rectangle() {
        // 直角三角形：占据其包围矩形的一半
        val m = PolygonSelection.rasterize(
            listOf(P(0f, 0f), P(1f, 0f), P(0f, 1f)),
            width = 100, height = 100,
        )
        assertNotNull(m)
        assertEquals("三角形应覆盖约 50%", 0.5f, m!!.selectedRatio, 0.03f)
    }

    @Test
    fun concave_shape_is_filled_correctly() {
        // L 形（凹多边形）：用矩形减去右上角
        // 顶点顺序：(0,0) (0.5,0) (0.5,0.5) (1,0.5) (1,1) (0,1)
        val m = PolygonSelection.rasterize(
            listOf(
                P(0f, 0f), P(0.5f, 0f), P(0.5f, 0.5f),
                P(1f, 0.5f), P(1f, 1f), P(0f, 1f),
            ),
            width = 100, height = 100,
        )
        assertNotNull(m)
        // L 形面积 = 1 - 0.25 = 0.75
        assertEquals("L 形应覆盖约 75%", 0.75f, m!!.selectedRatio, 0.04f)
        // 右上角应未被选中
        assertTrue("右上角应为空", !m.isSelected(90, 10))
        // 左下角应被选中
        assertTrue("左下角应选中", m.isSelected(10, 90))
    }

    @Test
    fun hexagon_is_centered_and_bounded() {
        // 正六边形，外接圆半径 0.4，中心 (0.5,0.5)
        val pts = ArrayList<PolygonSelection.Point>()
        for (i in 0 until 6) {
            val a = Math.toRadians(60.0 * i)
            pts.add(P((0.5 + 0.4 * kotlin.math.cos(a)).toFloat(), (0.5 + 0.4 * kotlin.math.sin(a)).toFloat()))
        }
        val m = PolygonSelection.rasterize(pts, 100, 100)
        assertNotNull(m)
        // 六边形面积 = 2.598 * r² ≈ 0.4156
        assertTrue("面积应接近理论值，实际 " + m!!.selectedRatio, m.selectedRatio in 0.38f..0.45f)
        // 四角在六边形外，不应被选中
        assertTrue("左上角应在形状外", !m.isSelected(2, 2))
        assertTrue("右下角应在形状外", !m.isSelected(97, 97))
        // 中心必须选中
        assertTrue("中心必须选中", m.isSelected(50, 50))
    }

    @Test
    fun points_outside_image_are_clamped() {
        // 顶点划到画面外，应被钳制而不是崩溃
        val m = PolygonSelection.rasterize(
            listOf(P(-0.5f, -0.5f), P(1.5f, -0.5f), P(1.5f, 1.5f), P(-0.5f, 1.5f)),
            width = 64, height = 64,
        )
        assertNotNull(m)
        assertEquals("超界矩形应铺满", 1f, m!!.selectedRatio, 0.02f)
    }

    @Test
    fun too_few_points_returns_null() {
        assertNull(PolygonSelection.rasterize(listOf(P(0f, 0f), P(1f, 1f)), 64, 64))
        assertNull(PolygonSelection.rasterize(emptyList(), 64, 64))
    }

    @Test
    fun degenerate_polygon_returns_null() {
        // 共线三点，面积为 0
        val m = PolygonSelection.rasterize(
            listOf(P(0f, 0.5f), P(0.5f, 0.5f), P(1f, 0.5f)),
            64, 64,
        )
        assertNull("共线多边形应返回 null", m)
    }

    @Test
    fun flat_array_variant_works() {
        val m = PolygonSelection.rasterizeFlat(
            floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
            80, 80,
        )
        assertNotNull(m)
        assertEquals("整幅矩形应铺满", 1f, m!!.selectedRatio, 0.02f)
    }

    @Test
    fun flat_array_with_odd_length_is_safe() {
        // 奇数长度：最后一个坐标应被忽略，不越界
        val m = PolygonSelection.rasterizeFlat(
            floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f, 0.5f),
            64, 64,
        )
        assertNotNull(m)
    }

    @Test
    fun is_rectangle_detects_axis_aligned() {
        val rect = listOf(P(0.1f, 0.1f), P(0.9f, 0.1f), P(0.9f, 0.9f), P(0.1f, 0.9f))
        assertTrue("应识别为矩形", PolygonSelection.isRectangle(rect))

        val tri = listOf(P(0f, 0f), P(1f, 0f), P(0f, 1f))
        assertTrue("三角形不是矩形", !PolygonSelection.isRectangle(tri))

        // 平行四边形（顶点不贴包围盒角）
        val para = listOf(P(0.2f, 0.1f), P(0.9f, 0.1f), P(0.8f, 0.9f), P(0.1f, 0.9f))
        assertTrue("平行四边形不是矩形", !PolygonSelection.isRectangle(para))
    }

    @Test
    fun empty_and_zero_size_input() {
        assertNull(PolygonSelection.rasterize(listOf(P(0f, 0f), P(1f, 0f), P(0f, 1f)), 0, 100))
        assertNull(PolygonSelection.rasterize(listOf(P(0f, 0f), P(1f, 0f), P(0f, 1f)), 100, 0))
    }
}
