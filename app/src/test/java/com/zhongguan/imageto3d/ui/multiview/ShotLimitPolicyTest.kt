package com.zhongguan.imageto3d.ui.multiview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 张数上限策略：设备分级、耗时估算。 */
class ShotLimitPolicyTest {

    @Test
    fun low_ram_device_gets_tight_limit() {
        val l = ShotLimitPolicy.forDevice(memoryClassMb = 512, isLowRamDevice = true)
        assertEquals("低内存设备建议 3 张", 3, l.suggested)
        assertEquals("低内存设备上限 3 张", 3, l.max)
        assertEquals(ShotLimitPolicy.Tier.LOW, l.tier)
    }

    @Test
    fun small_heap_gets_tight_limit() {
        val l = ShotLimitPolicy.forDevice(memoryClassMb = 128, isLowRamDevice = false)
        assertEquals(ShotLimitPolicy.Tier.LOW, l.tier)
        assertTrue("上限不应超过 3", l.max <= 3)
    }

    @Test
    fun mid_heap_gets_moderate_limit() {
        val l = ShotLimitPolicy.forDevice(memoryClassMb = 256, isLowRamDevice = false)
        assertEquals(ShotLimitPolicy.Tier.NORMAL, l.tier)
        assertEquals(4, l.suggested)
        assertEquals(5, l.max)
    }

    @Test
    fun large_heap_gets_full_limit() {
        val l = ShotLimitPolicy.forDevice(memoryClassMb = 512, isLowRamDevice = false)
        assertEquals(ShotLimitPolicy.Tier.HIGH, l.tier)
        assertEquals(5, l.suggested)
        assertEquals(8, l.max)
    }

    @Test
    fun min_is_always_two() {
        // 1 张等于现有单图模式，多视角没有意义
        for (tier in ShotLimitPolicy.Tier.entries) {
            val l = when (tier) {
                ShotLimitPolicy.Tier.LOW -> ShotLimitPolicy.forDevice(128, true)
                ShotLimitPolicy.Tier.NORMAL -> ShotLimitPolicy.forDevice(256, false)
                ShotLimitPolicy.Tier.HIGH -> ShotLimitPolicy.forDevice(512, false)
            }
            assertEquals("min 应为 2", 2, l.min)
        }
    }

    @Test
    fun suggested_never_exceeds_max() {
        val cases = listOf(
            ShotLimitPolicy.forDevice(128, true),
            ShotLimitPolicy.forDevice(192, false),
            ShotLimitPolicy.forDevice(256, false),
            ShotLimitPolicy.forDevice(384, false),
            ShotLimitPolicy.forDevice(1024, false),
        )
        for (l in cases) {
            assertTrue("suggested 不应超过 max", l.suggested <= l.max)
            assertTrue("max 不应小于 min", l.max >= l.min)
        }
    }

    @Test
    fun estimate_grows_with_shots() {
        val a = ShotLimitPolicy.estimateMillis(2)
        val b = ShotLimitPolicy.estimateMillis(5)
        assertTrue("张数越多耗时越长", b > a)
        assertEquals("0 张应为 0", 0, ShotLimitPolicy.estimateMillis(0))
    }

    @Test
    fun estimate_is_plausible() {
        // 单张实测约 1.5s 推理 + 0.4s 建几何
        val five = ShotLimitPolicy.estimateMillis(5)
        assertTrue("5 张应落在 8~14 秒，实际 " + five + "ms", five in 8000..14000)
    }

    @Test
    fun clamp_respects_limit() {
        val high = ShotLimitPolicy.forDevice(1024, false)
        assertEquals("超过上限应夹到 max", high.max, ShotLimitPolicy.clamp(99, high))
        assertEquals("范围内保持不变", 4, ShotLimitPolicy.clamp(4, high))
        assertEquals("负数夹到 0", 0, ShotLimitPolicy.clamp(-3, high))
    }
}
