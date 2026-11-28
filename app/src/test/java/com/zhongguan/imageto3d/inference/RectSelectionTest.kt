package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 框选：归一化换算、边界钳制、空选区、掩码统计。 */
class RectSelectionTest {

    @Test
    fun normalized_maps_to_pixel_bounds() {
        val h = SelectionHint.fromNormalized(0.25f, 0.25f, 0.75f, 0.75f, 400, 200)
        assertEquals(100, h.left)
        assertEquals(50, h.top)
        assertEquals(300, h.right)
        assertEquals(150, h.bottom)
    }

    @Test
    fun normalized_is_clamped_to_unit_range() {
        val h = SelectionHint.fromNormalized(-0.5f, -1f, 2f, 3f, 100, 100)
        assertEquals(0, h.left)
        assertEquals(0, h.top)
        assertEquals(100, h.right)
        assertEquals(100, h.bottom)
    }

    @Test
    fun degenerate_normalized_produces_non_empty_hint() {
        // 宽高都退化为 0 时，应至少是 1 像素，避免全空
        val h = SelectionHint.fromNormalized(0.5f, 0.5f, 0.5f, 0.5f, 100, 100)
        assertFalse("不应为空选区", h.isEmpty)
        assertTrue(h.width >= 1)
        assertTrue(h.height >= 1)
    }

    @Test
    fun clampTo_image_bounds() {
        val h = SelectionHint(-50, -50, 500, 500).clampTo(200, 150)
        assertEquals(0, h.left)
        assertEquals(0, h.top)
        assertEquals(200, h.right)
        assertEquals(150, h.bottom)
    }

    @Test
    fun mask_from_rect_selects_expected_ratio() {
        val h = SelectionHint(25, 25, 75, 75)
        val mask = SelectionMask.fromRect(h, 100, 100)
        // 50x50 / 100x100 = 25%
        assertTrue("选区占比应约 0.25，实际 " + mask.selectedRatio, abs(mask.selectedRatio - 0.25f) < 0.01f)
        assertTrue(mask.isSelected(50, 50))
        assertFalse(mask.isSelected(10, 10))
    }

    @Test
    fun mask_out_of_bounds_returns_false() {
        val mask = SelectionMask.fromRect(SelectionHint(10, 10, 20, 20), 30, 30)
        assertFalse(mask.isSelected(-1, 5))
        assertFalse(mask.isSelected(5, -1))
        assertFalse(mask.isSelected(100, 100))
    }

    @Test
    fun empty_rect_gives_zero_ratio() {
        val mask = SelectionMask.fromRect(SelectionHint(50, 50, 50, 50), 100, 100)
        assertEquals(0f, mask.selectedRatio, 1e-6f)
    }

    @Test
    fun rect_selection_uses_default_when_hint_null() {
        val sel = RectSelection()
        val mask = kotlinx.coroutines.runBlocking {
            sel.select(DepthMap(FloatArray(100) { 1f }, 10, 10), null as android.graphics.Bitmap?, null)
        }
        assertTrue("默认应选中中央区域", mask != null && mask.selectedRatio > 0.1f)
    }

    @Test
    fun default_hint_is_center_60_percent() {
        val h = RectSelection.defaultHint(1000, 500)
        assertEquals(200, h.left)
        assertEquals(100, h.top)
        assertEquals(800, h.right)
        assertEquals(400, h.bottom)
        // 60% x 60% = 36%
        val mask = SelectionMask.fromRect(h, 1000, 500)
        assertTrue("默认选区应约 36%，实际 " + mask.selectedRatio, abs(mask.selectedRatio - 0.36f) < 0.01f)
    }

    @Test
    fun selection_hint_reports_empty_for_zero_size() {
        assertTrue(SelectionHint(10, 10, 10, 10).isEmpty)
        assertTrue(SelectionHint(20, 10, 10, 30).isEmpty)
        assertFalse(SelectionHint(10, 10, 20, 30).isEmpty)
    }
}
