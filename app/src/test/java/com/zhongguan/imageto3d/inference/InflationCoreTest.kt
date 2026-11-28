package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 立体补全：距离变换正确性、厚度分布、边界归零。 */
class InflationCoreTest {

    @Test
    fun distance_is_one_on_edge() {
        val w = 5; val h = 5
        val solid = BooleanArray(w * h) { true }
        val dt = InflationCore.distanceFromEdge(solid, w, h)
        // 距离变换的语义：到最近「非前景」像素的距离。
        // 图像边界外视为非前景，所以边界像素距离 = 1，不是 0。
        // （inflate 里会做 (d-1)/(maxDt-1) 归一化，保证边缘厚度真正为 0）
        assertEquals("左上角距图像外一格", 1f, dt[0], 1e-4f)
        assertEquals("右下角距图像外一格", 1f, dt[w * h - 1], 1e-4f)
        assertTrue("中心应比边界远", dt[2 * w + 2] > dt[0])
    }

    @Test
    fun distance_peaks_at_center() {
        val w = 21; val h = 21
        val solid = BooleanArray(w * h) { true }
        val dt = InflationCore.distanceFromEdge(solid, w, h)
        val c = (h / 2) * w + (w / 2)
        var maxV = 0f; var argmax = -1
        for (i in dt.indices) if (dt[i] > maxV) { maxV = dt[i]; argmax = i }
        assertEquals("最大值应在中心", c, argmax)
        assertTrue("中心距离应约 10 像素，实际 $maxV", maxV in 9.5f..11.5f)
    }

    @Test
    fun distance_respects_hole() {
        val w = 11; val h = 11
        val solid = BooleanArray(w * h) { true }
        // 中间挖一个洞
        solid[5 * w + 5] = false
        val dt = InflationCore.distanceFromEdge(solid, w, h)
        assertEquals("洞本身距离为 0", 0f, dt[5 * w + 5], 1e-4f)
        assertTrue("紧邻洞的像素距离应很小", dt[5 * w + 4] < 1.5f)
    }

    @Test
    fun all_false_gives_zero() {
        val w = 4; val h = 4
        val dt = InflationCore.distanceFromEdge(BooleanArray(w * h) { false }, w, h)
        assertTrue("全非前景时应全为 0", dt.all { it == 0f })
    }

    // ---- inflate ----

    /** 造一个 z = -2 的平面点阵。 */
    private fun flatCloud(n: Int): Triple<FloatArray, ByteArray, Pair<FloatArray, FloatArray>> {
        val pos = FloatArray(n * 3)
        val col = ByteArray(n * 3) { 200.toByte() }
        val sx = FloatArray(n)
        val sy = FloatArray(n)
        val side = kotlin.math.sqrt(n.toDouble()).toInt().coerceAtLeast(2)
        for (i in 0 until n) {
            val gx = i % side
            val gy = i / side
            sx[i] = gx.toFloat() / side * 100f
            sy[i] = gy.toFloat() / side * 100f
            pos[i * 3] = (gx - side / 2f) * 0.05f
            pos[i * 3 + 1] = (gy - side / 2f) * 0.05f
            pos[i * 3 + 2] = -2f
        }
        return Triple(pos, col, sx to sy)
    }

    @Test
    fun inflate_adds_back_points() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val r = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null)
        assertTrue("应新增背面点，实际 ${r.addedPoints}", r.addedPoints > 0)
        assertEquals("总点数 = 前壳 + 背面", n + r.addedPoints, r.positions.size / 3)
    }

    @Test
    fun edge_points_have_no_back() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val r = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null)
        // 贴边的点厚度≈0，不生成；中心点每点生成 layers(2) 个。
        // 上限是 2n，实际应明显低于它（边缘一圈被裁掉）。
        val upper = n * 2
        assertTrue("新增 " + r.addedPoints + " 应少于上限 " + upper, r.addedPoints < upper)
        assertTrue("中心点应该生成", r.addedPoints > n / 2)
    }

    @Test
    fun back_points_are_behind_front() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val r = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null)
        // 相机朝 -Z，所以背面点的 z 应更负
        val nFront = n
        var checked = 0
        for (i in nFront until (nFront + r.addedPoints)) {
            val zFront = -2f
            val zBack = r.positions[i * 3 + 2]
            assertTrue("背面 z ($zBack) 应比正面 ($zFront) 更负", zBack <= zFront + 1e-4f)
            checked++
        }
        assertTrue("应检查到背面点", checked > 0)
    }

    @Test
    fun thickness_is_positive_and_bounded() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val r = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, strength = 0.35f)
        assertTrue("最厚处应 > 0", r.maxThickness > 0f)
        // 厚度 ≈ strength × len = 0.35 × 2 = 0.7
        assertTrue("厚度应在合理范围，实际 ${r.maxThickness}", r.maxThickness in 0.5f..0.8f)
    }

    @Test
    fun back_is_darker_than_front() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        // 用显式 darken，避免依赖默认值（默认值已从 0.55 调到 0.82）
        val dk = 0.55f
        val layers = 2
        val r = InflationCore.inflate(
            pos, col, xy.first, xy.second, 100, 100, null,
            darken = dk, layers = layers,
        )
        if (r.addedPoints == 0) return
        val frontB = col[0].toInt() and 0xFF
        // 每个点会生成 layers 个点，最暗的是最后一层
        val lastLayerIdx = n + (layers - 1)
        val backB = r.colors[lastLayerIdx * 3].toInt() and 0xFF
        assertTrue("最远层应比正面暗: front=" + frontB + " back=" + backB, backB < frontB)
        assertEquals("最远层暗化比例应为 " + dk, frontB * dk, backB.toFloat(), 3f)
    }

    @Test
    fun zero_strength_produces_no_back() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val r = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, strength = 0f)
        assertEquals("强度 0 不应生成背面", 0, r.addedPoints)
    }

    @Test
    fun empty_input_is_safe() {
        val r = InflationCore.inflate(FloatArray(0), ByteArray(0), FloatArray(0), FloatArray(0), 10, 10, null)
        assertEquals(0, r.addedPoints)
        assertEquals(0, r.positions.size)
    }

    @Test
    fun mask_restricts_inflation() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        // 只在左半区放 mask
        val mask = BooleanArray(100 * 100) { i -> (i % 100) < 50 }
        val r = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, mask)
        val rAll = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null)
        assertTrue("受限 mask 生成的点应更少", r.addedPoints <= rAll.addedPoints)
    }

    // ---- C1 / C2 ----

    @Test
    fun default_strength_is_conservative() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val r = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null)
        assertTrue("默认厚度应 < 0.6，实际 " + r.maxThickness, r.maxThickness < 0.6f)
    }

    @Test
    fun same_params_are_reproducible() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val a = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, curvatureMix = 0f)
        val b = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, curvatureMix = 0f)
        assertEquals("同样参数应可复现", a.addedPoints, b.addedPoints)
    }

    @Test
    fun flat_plane_gets_thinner_with_curvature_mix() {
        val n = 900
        val (pos, col, xy) = flatCloud(n)
        val flat = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, curvatureMix = 0.75f)
        val pure = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, curvatureMix = 0f)
        assertTrue(
            "平坦面开启曲率调制后应更薄: " + flat.maxThickness + " vs " + pure.maxThickness,
            flat.maxThickness <= pure.maxThickness + 1e-4f,
        )
    }

    @Test
    fun fewer_layers_fewer_points() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val two = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, layers = 2)
        val three = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, layers = 3)
        assertTrue(
            "2 层应比 3 层少: " + two.addedPoints + " vs " + three.addedPoints,
            two.addedPoints < three.addedPoints,
        )
    }

    @Test
    fun layers_clamped_to_valid_range() {
        val n = 400
        val (pos, col, xy) = flatCloud(n)
        val r0 = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, layers = 0)
        val r1 = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, layers = 1)
        assertEquals("layers=0 应被夹到 1", r1.addedPoints, r0.addedPoints)
        val r9 = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, layers = 9)
        val r3 = InflationCore.inflate(pos, col, xy.first, xy.second, 100, 100, null, layers = 3)
        assertEquals("layers=9 应被夹到 3", r3.addedPoints, r9.addedPoints)
    }

}