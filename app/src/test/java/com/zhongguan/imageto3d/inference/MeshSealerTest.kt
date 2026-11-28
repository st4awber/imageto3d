package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 背面封口：三角形数量、索引合法性、边界识别。
 *
 * 封口最容易出的错是索引越界或三角形退化 —— 这类问题在 App 里看不出来，
 * 只有导出到 Blender/MeshLab 才会暴露。这里提前拦住。
 */
class MeshSealerTest {

    /** 构造一个 rows×cols 的全网格，顶点位置按格子平铺。 */
    private fun fullGrid(cols: Int, rows: Int): Triple<FloatArray, IntArray, Int> {
        val positions = FloatArray(cols * rows * 3)
        val indexGrid = IntArray(cols * rows)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val i = r * cols + c
                indexGrid[i] = i
                positions[i * 3] = c.toFloat()
                positions[i * 3 + 1] = r.toFloat()
                positions[i * 3 + 2] = -2f
            }
        }
        return Triple(positions, indexGrid, cols * rows)
    }

    @Test
    fun full_grid_boundary_is_the_outer_ring() {
        val (pos, grid, n) = fullGrid(5, 5)
        val seal = MeshSealer.seal(pos, grid, 5, 5, -3f)
        // 5x5 的外圈 = 5*4 - 4 = 16
        assertEquals(16, seal.boundaryCount)
        assertEquals(16 * 3, seal.backPositions.size)
    }

    @Test
    fun seal_indices_are_within_bounds() {
        val (pos, grid, n) = fullGrid(6, 4)
        val seal = MeshSealer.seal(pos, grid, 6, 4, -3f)
        val totalVertices = n + seal.boundaryCount
        assertTrue("应有侧壁三角形", seal.indices.isNotEmpty())
        assertEquals("索引应为 3 的倍数", 0, seal.indices.size % 3)
        for (i in seal.indices) {
            assertTrue("索引越界: $i >= $totalVertices", i < totalVertices)
            assertTrue("索引为负: $i", i >= 0)
        }
    }

    @Test
    fun back_vertices_sit_on_zBack() {
        val (pos, grid, n) = fullGrid(4, 4)
        val zBack = -7.5f
        val seal = MeshSealer.seal(pos, grid, 4, 4, zBack)
        var i = 2
        while (i < seal.backPositions.size) {
            assertEquals("背面点 z 必须等于 zBack", zBack, seal.backPositions[i], 1e-6f)
            i += 3
        }
    }

    @Test
    fun back_vertices_keep_xy_of_front() {
        val (pos, grid, n) = fullGrid(4, 4)
        val seal = MeshSealer.seal(pos, grid, 4, 4, -9f)
        // 第一个背面点应是左上角 (0,0)
        assertEquals(0f, seal.backPositions[0], 1e-6f)
        assertEquals(0f, seal.backPositions[1], 1e-6f)
    }

    @Test
    fun empty_grid_produces_no_seal() {
        val pos = FloatArray(0)
        val grid = IntArray(16) { -1 }
        val seal = MeshSealer.seal(pos, grid, 4, 4, -3f)
        assertEquals(0, seal.boundaryCount)
        assertEquals(0, seal.indices.size)
        assertEquals(0, seal.backPositions.size)
    }

    @Test
    fun single_cell_is_all_boundary() {
        val pos = floatArrayOf(0f, 0f, -2f)
        val grid = intArrayOf(0)
        val seal = MeshSealer.seal(pos, grid, 1, 1, -3f)
        assertEquals(1, seal.boundaryCount)
        // 单格没有相邻边界，生成不了侧壁（这是预期行为，不是缺陷）
        assertEquals(0, seal.indices.size)
    }

    @Test
    fun no_duplicate_triangle_winding_issue() {
        // 检查没有退化的全同索引三角形
        val (pos, grid, n) = fullGrid(5, 5)
        val seal = MeshSealer.seal(pos, grid, 5, 5, -3f)
        var i = 0
        var degenerate = 0
        while (i + 2 < seal.indices.size) {
            val a = seal.indices[i]
            val b = seal.indices[i + 1]
            val c = seal.indices[i + 2]
            if (a == b || b == c || a == c) degenerate++
            i += 3
        }
        assertEquals("不应有退化三角形", 0, degenerate)
    }
}
