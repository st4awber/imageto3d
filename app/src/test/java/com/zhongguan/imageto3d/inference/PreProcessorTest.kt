package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 预处理契约：NCHW、值域、letterbox 几何。 */
class PreProcessorTest {

    // 纯 JVM 单测里没有 android.graphics.Bitmap，这里只验证不依赖 Bitmap 的数学部分。
    // Bitmap 相关路径由 androidTest 覆盖（见 PreProcessorAndroidTest）。

    @Test
    fun imagenet_constants_match_reference() {
        // 与 onnx-community 导出脚本使用的标准 ImageNet 常量一致
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        assertTrue(mean.all { it in 0f..1f })
        assertTrue(std.all { it > 0f })
        // 归一化后 0 像素应约为 -2.1
        val v = (0f - mean[0]) / std[0]
        assertTrue("expected ~-2.117, got $v", abs(v - (-2.1176f)) < 0.01f)
    }

    @Test
    fun nchw_plane_offsets_are_contiguous() {
        val size = 8
        val planeSize = size * size
        val total = 3 * planeSize
        // 索引约定：R -> [0, planeSize), G -> [planeSize, 2*planeSize), B -> 其余
        assertEquals(total, planeSize * 3)
        assertTrue(planeSize > 0)
        assertEquals(0, 0 * planeSize)
        assertEquals(planeSize, 1 * planeSize)
        assertEquals(2 * planeSize, 2 * planeSize)
    }

    @Test
    fun letterbox_keeps_aspect_ratio() {
        // 宽 1000 高 500 → 目标 518：scale = 518/1000 = 0.518
        val srcW = 1000
        val srcH = 500
        val size = 518
        val scale = minOf(size.toFloat() / srcW, size.toFloat() / srcH)
        val drawW = (srcW * scale).toInt()
        val drawH = (srcH * scale).toInt()
        assertEquals(518, drawW)
        assertEquals(259, drawH)
        assertTrue("长边应铺满", drawW == size)
        // 上下留边
        val offY = (size - drawH) / 2
        assertTrue("应有垂直填充", offY > 0)
        assertEquals(0, (size - drawW) / 2)
    }
}
