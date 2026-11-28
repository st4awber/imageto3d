package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 焦距三级回退的纯数学部分（不依赖 Android）。 */
class FocalLengthResolverTest {

    @Test
    fun exif35mm_converts_by_full_frame_width() {
        // 26mm 等效 @ 4032 宽 → 26/36*4032 = 2912
        val f = FocalLengthResolver.fromExif35mm(26f, 4032)
        assertEquals(2912f, f!!, 1f)
    }

    @Test
    fun exif35mm_rejects_out_of_range() {
        assertNull("过小（鱼眼）应拒绝", FocalLengthResolver.fromExif35mm(2f, 1000))
        assertNull("过大应拒绝", FocalLengthResolver.fromExif35mm(1000f, 1000))
        assertNull("null 应返回 null", FocalLengthResolver.fromExif35mm(null, 1000))
        assertNull("非法宽度应返回 null", FocalLengthResolver.fromExif35mm(26f, 0))
    }

    @Test
    fun camera_intrinsics_are_scaled_to_image_width() {
        // 传感器 4000 宽、fx=3000；解码 1000 宽 → 缩放 0.25 → fx=750
        val calib = floatArrayOf(3000f, 3000f, 2000f, 1500f, 0f)
        val f = FocalLengthResolver.scaleIntrinsics(calib, 4000, 1000)
        assertEquals(750f, f!!, 0.01f)
    }

    @Test
    fun camera_intrinsics_rejects_invalid() {
        assertNull(FocalLengthResolver.scaleIntrinsics(null, 4000, 1000))
        assertNull(FocalLengthResolver.scaleIntrinsics(floatArrayOf(0f, 0f), 4000, 1000))
        assertNull(FocalLengthResolver.scaleIntrinsics(floatArrayOf(3000f), 0, 1000))
        assertNull(FocalLengthResolver.scaleIntrinsics(floatArrayOf(3000f, 3000f), 4000, 0))
    }

    @Test
    fun estimate_uses_long_edge() {
        // 768x1024 → 长边 1024 * 1.1 = 1126.4
        val f = FocalLengthResolver.estimate(768, 1024)
        assertEquals(1024 * ProjectionConstants.ESTIMATED_FOCAL_RATIO, f, 0.01f)
    }
}
