package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 点云融合：去重、下采样、颜色平均。 */
class PointCloudFuserTest {

    /** 造一片平面上的规则网格点云。 */
    private fun grid(
        n: Int,
        z: Float = -2f,
        color: Byte = 100,
        offset: Float = 0f,
    ): Pair<FloatArray, ByteArray> {
        val pos = FloatArray(n * 3)
        val col = ByteArray(n * 3) { color }
        val side = kotlin.math.sqrt(n.toDouble()).toInt().coerceAtLeast(1)
        var i = 0
        for (y in 0 until side) {
            for (x in 0 until side) {
                if (i >= n) break
                pos[i * 3] = x * 0.01f + offset
                pos[i * 3 + 1] = y * 0.01f
                pos[i * 3 + 2] = z
                i++
            }
        }
        return pos to col
    }

    @Test
    fun empty_input_gives_empty_output() {
        val r = PointCloudFuser.fuse(emptyList())
        assertEquals(0, r.outputPoints)
        assertEquals(0, r.inputPoints)
    }

    @Test
    fun identical_clouds_are_deduplicated() {
        // 完全相同的两片 → 体素下采样后点数应等于单片
        val a = grid(400)
        val b = grid(400)
        val r = PointCloudFuser.fuse(listOf(a, b), voxelSize = 0.005f)
        println("dedup: input=" + r.inputPoints + " output=" + r.outputPoints + " voxel=" + r.voxelSize)
        assertEquals("输入应为两片之和", 800, r.inputPoints)
        assertTrue("输出应明显少于输入，实际 " + r.outputPoints, r.outputPoints < 700)
    }

    @Test
    fun disjoint_clouds_are_kept_separate() {
        // 两片相距很远 → 不应被合并
        val a = grid(100, offset = 0f)
        val b = grid(100, offset = 100f)
        val r = PointCloudFuser.fuse(listOf(a, b), voxelSize = 0.005f)
        assertEquals("远的点不应合并", 200, r.outputPoints)
    }

    @Test
    fun colors_are_averaged() {
        // 同一位置两片不同颜色 → 平均
        val pos = floatArrayOf(0f, 0f, -2f)
        val a = pos to byteArrayOf(0, 0, 0)
        val b = pos to byteArrayOf(100, 100, 100)
        val r = PointCloudFuser.fuse(listOf(a, b), voxelSize = 0.01f)
        assertEquals("同格应合并成 1 点", 1, r.outputPoints)
        val v = r.colors[0].toInt() and 0xFF
        assertEquals("颜色应取平均 50", 50, v)
    }

    @Test
    fun large_input_triggers_downsampling() {
        // 超过 40 万点应自动下采样到接近目标
        val big = grid(700 * 700)
        val r = PointCloudFuser.fuse(listOf(big), voxelSize = 0f)
        println("downsample: input=" + r.inputPoints + " output=" + r.outputPoints + " voxel=" + r.voxelSize)
        assertTrue("应被下采样", r.outputPoints < r.inputPoints)
        assertTrue("输出应为正数", r.outputPoints > 0)
    }

    @Test
    fun output_positions_are_finite() {
        val a = grid(400)
        val b = grid(400, offset = 0.5f)
        val r = PointCloudFuser.fuse(listOf(a, b))
        for (i in r.positions.indices) {
            assertTrue("位置不应出现 NaN/Inf，索引 " + i, r.positions[i].isFinite())
        }
    }

    @Test
    fun voxel_size_is_reported() {
        val a = grid(100)
        val r = PointCloudFuser.fuse(listOf(a), voxelSize = 0.02f)
        assertEquals("应回报使用的体素边长", 0.02f, r.voxelSize, 1e-6f)
    }

    @Test
    fun skips_non_finite_points() {
        val pos = floatArrayOf(
            0f, 0f, -2f,
            Float.NaN, 0f, -2f,
            0f, Float.POSITIVE_INFINITY, -2f,
        )
        val col = ByteArray(9) { 128.toByte() }
        val r = PointCloudFuser.fuse(listOf(pos to col), voxelSize = 0.01f)
        assertEquals("非有限点应被跳过", 1, r.outputPoints)
        assertEquals(3, r.inputPoints)
    }
}
