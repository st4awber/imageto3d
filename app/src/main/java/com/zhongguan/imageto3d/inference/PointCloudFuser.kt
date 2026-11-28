package com.zhongguan.imageto3d.inference

import kotlin.math.floor

/**
 * 多片点云融合。
 *
 * 两个问题要解决：
 *  1. **重复**：相邻视角的重叠区会得到同一表面的两份点，直接叠加会让该区域异常亮/厚。
 *  2. **规模**：5 张 × 246k 点 = 1.2M 点，手机上渲染会掉帧。
 *
 * 解法是体素下采样（voxel grid）：
 *  把空间切成边长为 voxel 的格子，每个格子只保留一个代表点（取该格内点的平均色）。
 *  这同时解决重复和规模问题，且不会像随机抽样那样留下空洞。
 *
 * 为什么不用「按距离阈值合并」：
 *  那需要 O(n²) 的两两比较，1.2M 点完全不可行。
 *  体素用哈希表，O(n)。
 */
object PointCloudFuser {

    /** 融合结果。 */
    data class Result(
        val positions: FloatArray,
        val colors: ByteArray,
        /** 输入总点数。 */
        val inputPoints: Int,
        /** 输出点数。 */
        val outputPoints: Int,
        /** 实际使用的体素边长。 */
        val voxelSize: Float,
    )

    /**
     * 合并并下采样。
     *
     * @param clouds 各片点云（已变换到同一坐标系）
     * @param voxelSize 体素边长（世界单位）。<= 0 时自动推断。
     */
    fun fuse(
        clouds: List<Pair<FloatArray, ByteArray>>,
        voxelSize: Float = 0f,
    ): Result {
        val total = clouds.sumOf { it.first.size / 3 }
        if (total == 0) {
            return Result(FloatArray(0), ByteArray(0), 0, 0, 0f)
        }

        val voxel = if (voxelSize > 0f) voxelSize else autoVoxel(clouds, total)

        // 哈希表：格子坐标 → 累积槽位
        val inv = 1f / voxel
        val capacity = (total / 4).coerceAtLeast(64)
        val table = HashMap<Long, Int>(capacity)
        val sumX = ArrayList<Float>(capacity)
        val sumY = ArrayList<Float>(capacity)
        val sumZ = ArrayList<Float>(capacity)
        val sumR = ArrayList<Int>(capacity)
        val sumG = ArrayList<Int>(capacity)
        val sumB = ArrayList<Int>(capacity)
        val count = ArrayList<Int>(capacity)

        for ((pos, col) in clouds) {
            val n = minOf(pos.size / 3, col.size / 3)
            for (i in 0 until n) {
                val x = pos[i * 3]
                val y = pos[i * 3 + 1]
                val z = pos[i * 3 + 2]
                if (!x.isFinite() || !y.isFinite() || !z.isFinite()) continue

                val ix = floor(x * inv).toInt()
                val iy = floor(y * inv).toInt()
                val iz = floor(z * inv).toInt()
                // 21 位每轴：±1,048,576 格，配合默认体素远超任何实际场景
                val key = packKey(ix, iy, iz)

                val slot = table[key]
                if (slot == null) {
                    table[key] = sumX.size
                    sumX.add(x); sumY.add(y); sumZ.add(z)
                    sumR.add(col[i * 3].toInt() and 0xFF)
                    sumG.add(col[i * 3 + 1].toInt() and 0xFF)
                    sumB.add(col[i * 3 + 2].toInt() and 0xFF)
                    count.add(1)
                } else {
                    sumX[slot] = sumX[slot] + x
                    sumY[slot] = sumY[slot] + y
                    sumZ[slot] = sumZ[slot] + z
                    sumR[slot] = sumR[slot] + (col[i * 3].toInt() and 0xFF)
                    sumG[slot] = sumG[slot] + (col[i * 3 + 1].toInt() and 0xFF)
                    sumB[slot] = sumB[slot] + (col[i * 3 + 2].toInt() and 0xFF)
                    count[slot] = count[slot] + 1
                }
            }
        }

        val m = sumX.size
        val outPos = FloatArray(m * 3)
        val outCol = ByteArray(m * 3)
        for (i in 0 until m) {
            val c = count[i]
            val invC = 1f / c
            outPos[i * 3] = sumX[i] * invC
            outPos[i * 3 + 1] = sumY[i] * invC
            outPos[i * 3 + 2] = sumZ[i] * invC
            // 颜色用平均值：重叠区多次采样同一表面，平均可减少噪声
            outCol[i * 3] = (sumR[i] * invC).toInt().toByte()
            outCol[i * 3 + 1] = (sumG[i] * invC).toInt().toByte()
            outCol[i * 3 + 2] = (sumB[i] * invC).toInt().toByte()
        }

        return Result(outPos, outCol, total, m, voxel)
    }

    /** 把三个格坐标压成一个 Long。每轴 21 位有符号。 */
    private fun packKey(ix: Int, iy: Int, iz: Int): Long {
        val x = (ix.toLong() and 0x1FFFFF)
        val y = (iy.toLong() and 0x1FFFFF)
        val z = (iz.toLong() and 0x1FFFFF)
        return x or (y shl 21) or (z shl 42)
    }

    /**
     * 自动推断体素边长。
     *
     * 目标：让输出点数落在 40 万以内（渲染流畅的上限），
     * 同时体素不小于「相邻点平均间距」的 1.5 倍 —— 否则下采样没意义。
     */
    private fun autoVoxel(clouds: List<Pair<FloatArray, ByteArray>>, total: Int): Float {
        val targetPoints = 400_000f

        // 1) 包围盒（只用于最后兜底，不用它算体积）
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for ((pos, _) in clouds) {
            val n = pos.size / 3
            for (i in 0 until n) {
                val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            }
        }
        val dx = (maxX - minX).coerceAtLeast(1e-4f)
        val dy = (maxY - minY).coerceAtLeast(1e-4f)
        val dz = (maxZ - minZ).coerceAtLeast(1e-4f)

        if (total <= targetPoints) {
            // 点不多，用很细的体素（只做去重，不牺牲细节）
            return (minOf(dx, dy, dz) / 512f).coerceAtLeast(1e-5f)
        }

        // 2) 按「包围盒表面积」估点密度，而不是体积。
        //
        // 为什么不用体积：单目点云本质是**一张曲面**（每个像素一个点），
        // z 方向的厚度极小。用体积除以点数会算出远小于实际点间距的体素，
        // 导致下采样完全失效（实测：490k 点输入 → 490k 输出）。
        //
        // 曲面场景下，点间距 ≈ sqrt(面积 / 点数)。取包围盒的表面积作为面积上界，
        // 得到的是较保守（偏大）的间距，再按目标点数反推体素。
        val area = 2f * (dx * dy + dy * dz + dz * dx)
        val spacing = Math.sqrt((area / total).toDouble()).toFloat().coerceAtLeast(1e-5f)

        // 3) 要让点数从 total 降到 target，每个格子需容纳 ratio 个点，
        //    边长按 sqrt 放大（曲面是二维的，点数与边长平方成反比）。
        val ratio = (total / targetPoints).coerceAtLeast(1f)
        val side = spacing * Math.sqrt(ratio.toDouble()).toFloat()
        return side.coerceAtLeast(1e-5f)
    }
}
