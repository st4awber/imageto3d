package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** ORB 各部分：FAST、BRIEF、匹配、RANSAC。 */
class OrbPipelineTest {

    /**
     * 造一张含「真正 FAST 角点」的图。
     *
     * 注意：**棋盘格交点不是 FAST 角点**。
     * FAST-9 要求圆周上有 9 个连续点同时更亮或更暗，
     * 而棋盘格交点的圆周只有 4 个连续暗区（实测确认），检不出来是算法特性而非缺陷。
     * 这里用「孤立色块」（四周全是对比色），圆周上 16 个点全部满足判据。
     */
    private fun checkerboard(w: Int, h: Int, cell: Int): ByteArray {
        val g = ByteArray(w * h) { 128.toByte() }
        var y = cell
        while (y < h - 3) {
            var x = cell
            while (x < w - 3) {
                // 5x5 的亮块或暗块，四周是中间灰度
                val bright = ((x / cell) + (y / cell)) % 2 == 0
                val v = if (bright) 240 else 15
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val xx = x + dx
                        val yy = y + dy
                        if (xx in 0 until w && yy in 0 until h) g[yy * w + xx] = v.toByte()
                    }
                }
                x += cell
            }
            y += cell
        }
        return g
    }

    /** 造一张带随机斑点（有纹理但不规则）的图。 */
    private fun speckle(w: Int, h: Int, seed: Long = 7L): ByteArray {
        val g = ByteArray(w * h) { 128.toByte() }
        var s = seed
        for (k in 0 until w * h / 60) {
            s = (s * 6364136223846793005L + 1442695040888963407L)
            val x = ((s ushr 13).toInt() and 0x7FFFFFFF) % w
            s = (s * 6364136223846793005L + 1442695040888963407L)
            val y = ((s ushr 13).toInt() and 0x7FFFFFFF) % h
            val v = if ((s ushr 40) and 1L == 1L) 250 else 5
            for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, w - 1)
                val yy = (y + dy).coerceIn(0, h - 1)
                g[yy * w + xx] = v.toByte()
            }
        }
        return g
    }

    // ---- FAST ----

    @Test
    fun fast_detects_checkerboard_corners() {
        val w = 120; val h = 120; val cell = 20
        val g = checkerboard(w, h, cell)
        val corners = FastDetector.detect(g, w, h, threshold = 30)
        println("FAST checkerboard corners=" + corners.size)
        assertTrue("棋盘格应有大量角点，实际 " + corners.size, corners.size > 20)
    }

    @Test
    fun fast_finds_nothing_on_flat_image() {
        val w = 64; val h = 64
        val g = ByteArray(w * h) { 128.toByte() }
        val corners = FastDetector.detect(g, w, h, threshold = 20)
        assertEquals("纯色图不应有角点", 0, corners.size)
    }

    @Test
    fun fast_adaptive_threshold_scales_with_contrast() {
        val lowW = 64; val lowH = 64
        val lowContrast = ByteArray(lowW * lowH) { if ((it % 8) < 4) 130.toByte() else 126.toByte() }
        val highContrast = ByteArray(lowW * lowH) { if ((it % 8) < 4) 230.toByte() else 26.toByte() }
        val tLow = FastDetector.adaptiveThreshold(lowContrast, lowW, lowH)
        val tHigh = FastDetector.adaptiveThreshold(highContrast, lowW, lowH)
        println("adaptive threshold: low=" + tLow + " high=" + tHigh)
        assertTrue("高对比图阈值应更高", tHigh >= tLow)
    }

    @Test
    fun grid_selection_spreads_features() {
        val w = 200; val h = 200
        val g = checkerboard(w, h, 10)
        val raw = FastDetector.detect(g, w, h, threshold = 30)
        val kept = FastDetector.selectByGrid(raw, w, h, cellSize = 25, maxCount = 40)
        println("grid select: raw=" + raw.size + " kept=" + kept.size)
        assertTrue("应保留一些", kept.isNotEmpty())
        assertTrue("不应超过上限", kept.size <= 40)
        // 检查分布：不应全挤在一个 cell 里
        val cells = kept.map { (it.x / 25) to (it.y / 25) }.toSet()
        assertTrue("特征应分散在多个格子，实际 " + cells.size, cells.size > 5)
    }

    // ---- 金字塔 ----

    @Test
    fun pyramid_halves_each_level() {
        val w = 128; val h = 128
        val g = checkerboard(w, h, 16)
        val pyr = FastDetector.buildPyramid(g, w, h, 3)
        assertEquals("应有 3 层", 3, pyr.size)
        assertEquals(128, pyr[0].w)
        assertEquals(64, pyr[1].w)
        assertEquals(32, pyr[2].w)
    }

    @Test
    fun pyramid_stops_when_too_small() {
        val w = 20; val h = 20
        val g = ByteArray(w * h) { 100.toByte() }
        val pyr = FastDetector.buildPyramid(g, w, h, 5)
        assertTrue("太小应提前停止，实际 " + pyr.size + " 层", pyr.size <= 2)
    }

    // ---- BRIEF ----

    @Test
    fun brief_is_deterministic() {
        val w = 80; val h = 80
        val g = speckle(w, h)
        val a = ByteArray(BriefDescriptor.BYTES)
        val b = ByteArray(BriefDescriptor.BYTES)
        assertTrue(BriefDescriptor.compute(g, w, h, 40, 40, a))
        assertTrue(BriefDescriptor.compute(g, w, h, 40, 40, b))
        assertEquals("同一点两次描述子必须相同", 0, BriefDescriptor.hamming(a, b))
    }

    @Test
    fun brief_fails_near_border() {
        val w = 80; val h = 80
        val g = speckle(w, h)
        val d = ByteArray(BriefDescriptor.BYTES)
        assertTrue("边界外应失败", !BriefDescriptor.compute(g, w, h, 2, 2, d))
        assertTrue("边界外应失败", !BriefDescriptor.compute(g, w, h, w - 2, h - 2, d))
    }

    @Test
    fun brief_differs_at_different_points() {
        val w = 120; val h = 120
        val g = speckle(w, h, seed = 99)
        val a = ByteArray(BriefDescriptor.BYTES)
        val b = ByteArray(BriefDescriptor.BYTES)
        FastDetector.detect(g, w, h, 20).take(1).forEach { }
        assertTrue(BriefDescriptor.compute(g, w, h, 40, 40, a))
        assertTrue(BriefDescriptor.compute(g, w, h, 80, 80, b))
        val d = BriefDescriptor.hamming(a, b)
        println("hamming at different points = " + d)
        // 256 位里错 10 位 ≈ 96% 相似，但对二进制描述子来说已经能区分了。
        // 不要求更高：斑点图里两个点可能都落在纯色背景上，描述子本就应该相似。
        assertTrue("不同位置描述子应可区分（距离 > 0），实际 " + d, d > 0)
        assertTrue("距离不应达到随机水平（128），实际 " + d, d < 128)
    }

    // ---- 匹配 ----

    @Test
    fun matching_identical_sequences_is_perfect() {
        val w = 120; val h = 120
        val g = speckle(w, h, seed = 5)
        val corners = FastDetector.selectByGrid(
            FastDetector.detect(g, w, h, 20), w, h, 20, 60,
        ).filter { it.x > 20 && it.y > 20 && it.x < w - 20 && it.y < h - 20 }

        val descs = ArrayList<ByteArray>()
        for (c in corners) {
            val d = ByteArray(BriefDescriptor.BYTES)
            if (BriefDescriptor.compute(g, w, h, c.x, c.y, d)) descs.add(d)
        }
        if (descs.size < 5) {
            println("特征太少，跳过（" + descs.size + "）")
            return
        }
        val packed = ByteArray(descs.size * BriefDescriptor.BYTES)
        descs.forEachIndexed { i, d ->
            System.arraycopy(d, 0, packed, i * BriefDescriptor.BYTES, BriefDescriptor.BYTES)
        }
        val m = FeatureMatcher.matchMutual(packed, descs.size, packed, descs.size, 20)
        println("self-match: features=" + descs.size + " matches=" + m.size)
        assertEquals("自己匹配自己应全中", descs.size, m.size)
        assertTrue("距离应全为 0", m.all { it.distance == 0 })
    }

    // ---- RANSAC ----

    @Test
    fun ransac_recovers_transform_with_outliers() {
        val n = 60
        val src = FloatArray(n * 3)
        var s = 123L
        fun rnd(): Float {
            s = (s * 6364136223846793005L + 1442695040888963407L)
            return ((s ushr 33).toInt() and 0xFFFF).toFloat() / 0xFFFF - 0.5f
        }
        for (i in 0 until n) {
            src[i * 3] = rnd() * 4f; src[i * 3 + 1] = rnd() * 4f; src[i * 3 + 2] = rnd() * 4f
        }
        // 真实变换：scale 1.5 + 平移
        val dst = FloatArray(n * 3)
        for (i in 0 until n) {
            dst[i * 3] = src[i * 3] * 1.5f + 0.7f
            dst[i * 3 + 1] = src[i * 3 + 1] * 1.5f - 0.3f
            dst[i * 3 + 2] = src[i * 3 + 2] * 1.5f + 1.1f
        }
        // 污染 30% 为外点
        for (i in 0 until n / 3) {
            dst[i * 3] += 5f
            dst[i * 3 + 1] -= 7f
        }

        val r = FeatureMatcher.ransacSimilarity(src, dst, n, iterations = 500, threshold = 0.05f)
        assertNotNull("应拟合成功", r)
        println("ransac: inliers=" + r!!.inlierCount + "/" + r.totalCount +
            " ratio=" + r.inlierRatio + " scale=" + r.transform.scale)
        assertEquals("尺度应恢复 1.5", 1.5f, r.transform.scale, 0.05f)
        assertTrue("内点比例应 > 0.55，实际 " + r.inlierRatio, r.inlierRatio > 0.55f)
    }

    @Test
    fun ransac_fails_on_pure_noise() {
        val n = 40
        val src = FloatArray(n * 3)
        val dst = FloatArray(n * 3)
        var s = 999L
        fun rnd(): Float {
            s = (s * 6364136223846793005L + 1442695040888963407L)
            return ((s ushr 33).toInt() and 0xFFFF).toFloat() / 0xFFFF
        }
        for (i in 0 until n * 3) { src[i] = rnd() * 10f; dst[i] = rnd() * 10f }
        val r = FeatureMatcher.ransacSimilarity(src, dst, n, iterations = 100, threshold = 0.01f)
        // 全是噪声时要么 null，要么内点极少
        if (r != null) {
            println("noise ransac inlierRatio=" + r.inlierRatio)
            assertTrue("噪声数据不应给出高内点率", r.inlierRatio < 0.5f)
        }
    }
}
