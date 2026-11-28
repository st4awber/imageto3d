package com.zhongguan.imageto3d.ui.multiview

import kotlin.math.min

/**
 * 多视角张数上限策略。
 *
 * 为什么要按设备分级：
 *  每多一张要额外付出「一张原图 + 一张深度图 + 一份点云 + 一次 ORT 推理」，
 *  低内存设备上 8 张会直接 OOM。
 *
 * 实测参考（RMX5200, 15GB, lowRamDevice=false）：
 *  单张推理 1.5s，点云约 246k 点（3.7MB），峰值内存约 200MB。
 *  5 张合计约 7.5s、约 1.2M 点。
 *
 * 这里只做**保守上限**，不做动态探测：
 *  动态探测（试跑一张看内存）会让首屏等待变长，且失败后回退体验更差。
 */
object ShotLimitPolicy {

    /** 设备分级。 */
    enum class Tier {
        /** 低内存设备：保守。 */
        LOW,

        /** 常规设备。 */
        NORMAL,

        /** 高内存设备。 */
        HIGH,
    }

    data class Limit(
        val tier: Tier,
        /** 建议张数（进度条的满格）。 */
        val suggested: Int,
        /** 硬上限。 */
        val max: Int,
    ) {
        /** 最少张数：低于此值没有多视角意义。 */
        val min: Int get() = 2
    }

    /**
     * 按可用堆大小决定上限。
     *
     * @param memoryClassMb  ActivityManager.getMemoryClass()，单位 MB
     * @param isLowRamDevice ActivityManager.isLowRamDevice()
     */
    fun forDevice(memoryClassMb: Int, isLowRamDevice: Boolean): Limit = when {
        isLowRamDevice || memoryClassMb < 192 -> Limit(Tier.LOW, suggested = 3, max = 3)
        memoryClassMb < 384 -> Limit(Tier.NORMAL, suggested = 4, max = 5)
        else -> Limit(Tier.HIGH, suggested = 5, max = 8)
    }

    /**
     * 按张数估算处理耗时（毫秒）。
     *
     * 用途：UI 上显示预计等待时间。系数来自实测（单张约 1500ms 推理 + 约 400ms 建几何），
     * 配准/融合按每对约 300ms 估。
     */
    fun estimateMillis(shots: Int, perShotMs: Int = 1900): Int {
        if (shots <= 0) return 0
        val pairwise = if (shots > 1) (shots - 1) * 300 else 0
        return shots * perShotMs + pairwise
    }

    /**
     * 把请求张数夹到合法范围。
     */
    fun clamp(shots: Int, limit: Limit): Int = min(shots, limit.max).coerceAtLeast(0)
}
