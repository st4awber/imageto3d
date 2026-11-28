package com.zhongguan.imageto3d.inference

/**
 * 背面封口的纯几何部分（不依赖 Bitmap，可 JVM 单测）。
 *
 * 从 ModelMeshBuilder 抽出来的原因：封口是模型模式最容易出错的一环，
 * 索引混乱会产生破面，但只有导出到 Blender 才能发现。
 * 拆成纯函数后可以在单测里直接验证三角形数量与索引合法性。
 */
object MeshSealer {

    data class SealResult(
        /** 新增的顶点位置（xyz）。 */
        val backPositions: FloatArray,
        /** 侧壁三角形索引（引用"正面顶点 + 背面顶点"的全局索引）。 */
        val indices: IntArray,
        /** 参与封口的网格格数。 */
        val boundaryCount: Int,
    )

    /**
     * 生成侧壁。
     *
     * 对每个边界格，向右/向下邻接若也是边界，就连一个四边形（2 三角形）。
     * 背面顶点 = 正面顶点的 xy，z 固定为 zBack。
     *
     * @param positions 正面顶点（xyz 平铺）
     * @param indexGrid 每格的顶点索引，-1 表示无顶点
     * @param zBack 背面平面 z
     */
    fun seal(
        positions: FloatArray,
        indexGrid: IntArray,
        cols: Int,
        rows: Int,
        zBack: Float,
    ): SealResult {
        val frontCount = positions.size / 3

        // 1) 标记边界格
        fun gridAt(r: Int, c: Int): Int =
            if (r < 0 || c < 0 || r >= rows || c >= cols) -1 else indexGrid[r * cols + c]

        val isBoundary = BooleanArray(cols * rows)
        var boundaryCount = 0
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val idx = gridAt(r, c)
                if (idx < 0) continue
                val b = gridAt(r - 1, c) < 0 || gridAt(r + 1, c) < 0 ||
                    gridAt(r, c - 1) < 0 || gridAt(r, c + 1) < 0
                if (b) {
                    isBoundary[r * cols + c] = true
                    boundaryCount++
                }
            }
        }

        if (boundaryCount == 0) {
            return SealResult(FloatArray(0), IntArray(0), 0)
        }

        // 2) 为边界格生成背面顶点
        val backGrid = IntArray(cols * rows) { -1 }
        val bp = FloatArray(boundaryCount * 3)
        var bi = 0
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (!isBoundary[r * cols + c]) continue
                val fi = indexGrid[r * cols + c]
                backGrid[r * cols + c] = frontCount + bi
                bp[bi * 3] = positions[fi * 3]
                bp[bi * 3 + 1] = positions[fi * 3 + 1]
                bp[bi * 3 + 2] = zBack
                bi++
            }
        }

        // 3) 连侧壁
        val idx = ArrayList<Int>(boundaryCount * 12)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (!isBoundary[r * cols + c]) continue
                val f0 = indexGrid[r * cols + c]
                val b0 = backGrid[r * cols + c]

                // 右邻
                if (c + 1 < cols && isBoundary[r * cols + c + 1]) {
                    val f1 = indexGrid[r * cols + c + 1]
                    val b1 = backGrid[r * cols + c + 1]
                    idx.add(f0); idx.add(b0); idx.add(f1)
                    idx.add(f1); idx.add(b0); idx.add(b1)
                }
                // 下邻
                if (r + 1 < rows && isBoundary[(r + 1) * cols + c]) {
                    val f1 = indexGrid[(r + 1) * cols + c]
                    val b1 = backGrid[(r + 1) * cols + c]
                    idx.add(f0); idx.add(f1); idx.add(b0)
                    idx.add(f1); idx.add(b1); idx.add(b0)
                }
            }
        }

        return SealResult(bp, idx.toIntArray(), boundaryCount)
    }
}
