package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 低内存路径与几何配置。
 *
 * 真机 `isLowRamDevice = false`，无法直接跑 350 宽分支，
 * 因此把「设备判定」与「宽度选择」解耦，让后者可被单测覆盖。
 */
class GeometryConfigTest {

    @Test
    fun default_width_matches_constant() {
        assertEquals(
            ProjectionConstants.DEFAULT_POINTCLOUD_WIDTH,
            GeometryConfig.targetWidth(isLowRam = false),
        )
    }

    @Test
    fun low_ram_reduces_width() {
        val normal = GeometryConfig.targetWidth(isLowRam = false)
        val low = GeometryConfig.targetWidth(isLowRam = true)
        assertTrue("低内存模式应更小，实际 normal=$normal low=$low", low < normal)
        assertEquals(ProjectionConstants.LOW_RAM_POINTCLOUD_WIDTH, low)
    }

    @Test
    fun low_ram_width_within_projection_limit() {
        val low = GeometryConfig.targetWidth(isLowRam = true)
        assertTrue("不应超过上限", low <= ProjectionConstants.MAX_POINTCLOUD_WIDTH)
        assertTrue("不应过小", low >= 100)
    }

    @Test
    fun point_count_estimate_for_low_ram() {
        // 350 宽 × (518/518 高) ≈ 122,500 点
        val w = GeometryConfig.targetWidth(isLowRam = true)
        val points = w * w
        println("LOW_RAM_POINTS≈" + points)
        assertTrue("低内存点数应显著低于默认", points < 200_000)
        assertTrue("但仍应可用", points > 50_000)
    }

    @Test
    fun memory_estimate_for_default_width() {
        // 500 宽 = 250,000 点
        val w = GeometryConfig.targetWidth(isLowRam = false)
        val n = w * w
        // positions(12B) + colors(3B) = 15B/点
        val bytes = n * 15L
        println("DEFAULT_POINTS=" + n + " BYTES=" + bytes + " (%.1f MB)".format(bytes / 1e6))
        assertTrue("单份点云不应超过 10 MB", bytes < 10L * 1024 * 1024)
    }

    @Test
    fun backend_default_is_pinhole() {
        // 生产必须是针孔；RELIEF 仅用于 A/B 回滚
        assertEquals(GeometryBackend.PINHOLE, GeometryConfig.active)
    }

    @Test
    fun backend_is_switchable() {
        val original = GeometryConfig.active
        try {
            GeometryConfig.active = GeometryBackend.RELIEF
            assertEquals(GeometryBackend.RELIEF, GeometryConfig.active)
            assertNotEquals(GeometryBackend.PINHOLE, GeometryConfig.active)
        } finally {
            GeometryConfig.active = original
        }
    }
}
