package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

/**
 * 黄金快照：锁定 inflate 的输出，确保性能优化不改变结果。
 *
 * 这里记录的是「优化前」的实测指纹。任何优化都必须让这些值逐位一致，
 * 否则说明算法被改动了 —— 那就不是优化，是改需求。
 */
class InflationGoldenTest {

    /** 造一个带起伏的合成点云，模拟真实深度图（有曲率也有平坦区）。 */
    private fun synthCloud(side: Int): Triple<FloatArray, ByteArray, Pair<FloatArray, FloatArray>> {
        val n = side * side
        val pos = FloatArray(n * 3)
        val col = ByteArray(n * 3)
        val sx = FloatArray(n)
        val sy = FloatArray(n)
        for (i in 0 until n) {
            val gx = i % side
            val gy = i / side
            val u = gx.toFloat() / (side - 1)
            val v = gy.toFloat() / (side - 1)
            sx[i] = u * (side - 1)
            sy[i] = v * (side - 1)
            // 中间鼓包 + 平坦底面：既有曲率又有平面
            val bump = 0.8f * kotlin.math.exp(-((u - 0.5) * (u - 0.5) + (v - 0.5) * (v - 0.5)) * 12.0).toFloat()
            val z = -(2.0f + bump)
            pos[i * 3] = (u - 0.5f) * 2f
            pos[i * 3 + 1] = (v - 0.5f) * 2f
            pos[i * 3 + 2] = z
            col[i * 3] = (u * 220).toInt().toByte()
            col[i * 3 + 1] = (v * 220).toInt().toByte()
            col[i * 3 + 2] = 180.toByte()
        }
        return Triple(pos, col, sx to sy)
    }

    /** 输出指纹：点数 + 位置/颜色校验和，用于逐位比对。 */
    private fun fingerprint(r: InflationCore.Result): String {
        var posSum = 0.0
        for (v in r.positions) posSum += v.toDouble()
        var colSum = 0L
        for (b in r.colors) colSum += (b.toInt() and 0xFF)
        return "n=" + (r.positions.size / 3) +
            " added=" + r.addedPoints +
            " maxT=" + String.format("%.6f", r.maxThickness) +
            " posSum=" + String.format("%.4f", posSum) +
            " colSum=" + colSum
    }

    private fun run(mix: Float, layers: Int): InflationCore.Result {
        val side = 32
        val (pos, col, xy) = synthCloud(side)
        return InflationCore.inflate(
            pos, col, xy.first, xy.second, side, side, null,
            strength = 0.20f, darken = 0.82f,
            curvatureMix = mix, layers = layers,
        )
    }

    @Test
    fun golden_default_params() {
        val fp = fingerprint(run(mix = 0.75f, layers = 2))
        println("GOLDEN default  " + fp)
        // 快照值（优化前实测）—— 优化后必须完全一致
        assertEquals("默认参数输出被改变", GOLDEN_DEFAULT, fp)
    }

    @Test
    fun golden_no_curvature() {
        val fp = fingerprint(run(mix = 0f, layers = 2))
        println("GOLDEN noCurv   " + fp)
        assertEquals("关闭曲率后输出被改变", GOLDEN_NOCURV, fp)
    }

    @Test
    fun golden_three_layers() {
        val fp = fingerprint(run(mix = 0.75f, layers = 3))
        println("GOLDEN 3layers  " + fp)
        assertEquals("3 层输出被改变", GOLDEN_3LAYER, fp)
    }

    /** 距离变换本身也锁一遍。 */
    @Test
    fun golden_distance_transform() {
        val side = 24
        val solid = BooleanArray(side * side) { i ->
            val x = i % side
            val y = i / side
            // 一个带缺口的方块
            x in 3..20 && y in 3..20 && !(x in 10..12 && y in 8..15)
        }
        val dt = InflationCore.distanceFromEdge(solid, side, side)
        var sum = 0.0
        for (v in dt) sum += if (v >= 1e5f) 0.0 else v.toDouble()
        val fp = String.format("sum=%.6f", sum)
        println("GOLDEN dt       " + fp)
        assertEquals("距离变换输出被改变", GOLDEN_DT, fp)
    }

    private companion object {
        // 优化前实测指纹。任何性能改动都必须让这四项逐位一致，
        // 否则说明算法被改动了 —— 那是改需求，不是优化。
        const val GOLDEN_DEFAULT =
            "n=2824 added=1800 maxT=0.559079 posSum=-6427.9771 colSum=1026640"
        const val GOLDEN_NOCURV =
            "n=2824 added=1800 maxT=0.559079 posSum=-6527.9891 colSum=1026640"
        const val GOLDEN_3LAYER =
            "n=3724 added=2700 maxT=0.559079 posSum=-8487.1393 colSum=1352800"
        const val GOLDEN_DT = "sum=668.083262"
    }
}
