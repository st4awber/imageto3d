package com.zhongguan.imageto3d.inference

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * 点云配准：体素哈希最近邻 + ICP 迭代 + Umeyama 求解。
 *
 * 为什么不用 ORB 特征配准：
 *  实测（真实照片 1024×768 + DA3 深度）特征匹配失败 ——
 *  双向匹配只有 28 对、汉明距离中位 61/256（接近随机）、
 *  RANSAC 内点率 14.3%、尺度算出 0.24（应接近 1）。
 *
 *  根本原因是**特征与深度不同源**：特征点在照片上检测（1024×768），
 *  深度值却在深度图上采样（518×518），映射误差被反投影放大；
 *  而且 BRIEF 比较的是照片亮度，与决定 3D 位置的深度无关。
 *
 *  ICP 直接在点云上工作，输入数据一致，绕开了这个矛盾。
 *
 * 算法：
 *  1. 对 target 建体素哈希索引
 *  2. 对每个 source 点找最近邻
 *  3. 用最近邻对求相似变换（Umeyama）
 *  4. 应用变换，重复直到收敛
 *
 * 为什么要解相似变换而不是刚体：
 *  单目深度是相对量，两片点云的整体尺度未知，必须一起解。
 */
object IcpAligner {

    /** 配准结果。 */
    data class Result(
        val transform: SimilaritySolver.Transform,
        val iterations: Int,
        /** 最终 RMS 误差。 */
        val rms: Float,
        /** 收敛时有效对应点对数。 */
        val correspondences: Int,
        /** 对应点占 source 的比例。 */
        val inlierRatio: Float,
        val converged: Boolean,
    ) {
        val ok: Boolean get() = converged && correspondences >= MIN_CORRESPONDENCES

        companion object {
            const val MIN_CORRESPONDENCES = 200
        }
    }

    /** 参数。 */
    data class Options(
        /** 最大迭代次数。 */
        val maxIterations: Int = 40,
        /** 收敛判据：两次迭代的 RMS 变化小于它即停。 */
        val tolerance: Float = 1e-4f,
        /** 最近邻搜索半径（以体素为单位）。超出则认为无对应。 */
        val searchVoxels: Int = 1,
        /** 建索引时的体素边长。越小越精确但越慢。 */
        val voxelSize: Float = 0f,
        /** source 点抽样上限：全量跑太慢。 */
        val maxSourceSamples: Int = 8000,
        /** target 建索引前的抽样上限。ICP 只关心整体形状，不需要全量。 */
        val maxTargetSamples: Int = 50000,
        /** 有效对应点占比下限，低于则认为配准失败。 */
        val minInlierRatio: Float = 0.15f,
    )

    /**
     * 把 source 配准到 target。
     *
     * @param source 待移动的点云（xyz 平铺）
     * @param target 参考点云
     */
    fun align(
        source: FloatArray,
        target: FloatArray,
        options: Options = Options(),
    ): Result? {
        val sn = source.size / 3
        val tn = target.size / 3
        if (sn < 100 || tn < 100) return null

        // 1) 建 target 索引
        val bbox = bboxOf(target, tn)
        val diag = sqrt(
            (bbox.maxX - bbox.minX) * (bbox.maxX - bbox.minX) +
                (bbox.maxY - bbox.minY) * (bbox.maxY - bbox.minY) +
                (bbox.maxZ - bbox.minZ) * (bbox.maxZ - bbox.minZ),
        )
        if (diag <= 1e-6f) return null

        val voxel = if (options.voxelSize > 0f) options.voxelSize else diag / 128f

        // target 先下采样再建索引。
        //
        // 建索引是 O(n) 且每个点要算哈希，71 万点实测耗掉大部分时间。
        // ICP 只关心整体形状，5 万点的索引精度完全够用。
        val targetSamples = minOf(tn, options.maxTargetSamples)
        val tStride = if (tn <= targetSamples) 1 else tn / targetSamples
        val tCount = if (tStride == 1) tn else (tn + tStride - 1) / tStride
        val tPts: FloatArray
        if (tStride == 1) {
            tPts = target
        } else {
            tPts = FloatArray(tCount * 3)
            var k = 0
            var i = 0
            while (i < tn && k < tCount) {
                tPts[k * 3] = target[i * 3]
                tPts[k * 3 + 1] = target[i * 3 + 1]
                tPts[k * 3 + 2] = target[i * 3 + 2]
                k++
                i += tStride
            }
        }
        val index = VoxelIndex(tPts, if (tStride == 1) tn else tCount, voxel)

        // 2) source 抽样
        val sampleCount = minOf(sn, options.maxSourceSamples)
        val stride = if (sn <= sampleCount) 1.0f else sn.toFloat() / sampleCount
        val sampled = FloatArray(sampleCount * 3)
        val sampledIdx = IntArray(sampleCount)
        var w = 0
        var acc = 0f
        while (w < sampleCount && acc < sn) {
            val i = acc.toInt().coerceIn(0, sn - 1)
            sampledIdx[w] = i
            sampled[w * 3] = source[i * 3]
            sampled[w * 3 + 1] = source[i * 3 + 1]
            sampled[w * 3 + 2] = source[i * 3 + 2]
            w++
            acc += stride
        }
        val m = w
        if (m < 100) return null

        // 3) 多尺度迭代（coarse → fine）
        //
        // 为什么必须多尺度：
        //   单尺度下初始位移必须小于搜索半径，否则最近邻全部失配、
        //   迭代停在局部极小。实测 0.25 的平移（约 7.5 个体素）就无法恢复，
        //   误差停在 0.25 —— 等于完全没动。
        //
        //   由粗到细：先用大体素（半径大）把大致位置拉过来，
        //   再逐步细化体素，让精度收敛。
        // 当前累积位置（从抽样点开始）
        val cur = FloatArray(m * 3)
        System.arraycopy(sampled, 0, cur, 0, m * 3)
        val corrSrc = FloatArray(m * 3)
        val corrDst = FloatArray(m * 3)

        // 三层足够：16 太粗（收敛慢且容易过冲），128 已经接近 voxel 精度上限。
        val levels = intArrayOf(24, 64, 128)   // diag / levels[i]
        var accumulated: SimilaritySolver.Transform? = null
        var lastRms = Float.MAX_VALUE
        var lastPairs = 0
        var totalIter = 0
        var converged = false

        for (lv in levels) {
            val v = diag / lv.toFloat()
            val idx = VoxelIndex(target, tn, v)
            // 粗层用更大搜索半径，细层收紧
            val radius = when {
                lv <= 24 -> 3
                lv <= 64 -> 2
                else -> 1
            }
            val iters = if (lv <= 64) 18 else 12

            var iter = 0
            var prev = Float.MAX_VALUE
            while (iter < iters) {
                iter++
                totalIter++

                var pairs = 0
                val cp = FloatArray(3)
                for (i in 0 until m) {
                    val slot = idx.nearest(cur[i * 3], cur[i * 3 + 1], cur[i * 3 + 2], radius)
                    if (slot < 0) continue
                    idx.cellPoint(slot, cp)
                    corrSrc[pairs * 3] = cur[i * 3]
                    corrSrc[pairs * 3 + 1] = cur[i * 3 + 1]
                    corrSrc[pairs * 3 + 2] = cur[i * 3 + 2]
                    corrDst[pairs * 3] = cp[0]
                    corrDst[pairs * 3 + 1] = cp[1]
                    corrDst[pairs * 3 + 2] = cp[2]
                    pairs++
                }
                if (pairs < 20) continue

                val t = SimilaritySolver.solve(corrSrc, corrDst, pairs) ?: continue

                val tmp = FloatArray(3)
                val next = FloatArray(m * 3)
                for (i in 0 until m) {
                    t.apply(cur[i * 3], cur[i * 3 + 1], cur[i * 3 + 2], tmp)
                    next[i * 3] = tmp[0]
                    next[i * 3 + 1] = tmp[1]
                    next[i * 3 + 2] = tmp[2]
                }
                System.arraycopy(next, 0, cur, 0, m * 3)

                lastRms = t.rms
                lastPairs = pairs
                if (abs(prev - lastRms) < options.tolerance) break
                prev = lastRms
            }
        }

        // 收敛判定：细层仍保持较高对应率
        converged = lastPairs.toFloat() / m >= options.minInlierRatio && lastRms < diag * 0.1f

        val ratio = if (m > 0) lastPairs.toFloat() / m else 0f

        // 总变换：直接从「原始采样点 → 当前位置」一次性求解。
        //
        // 不要逐层累乘 compose：每次迭代都有微小误差，几十次迭代后累积起来
        // 会让总变换与实际的 cur 偏离（实测 rms=0.063 很小，但对齐误差 err=1.06）。
        // 从端点重解是无累积误差的等价做法。
        val tf = SimilaritySolver.solve(sampled, cur, m) ?: accumulated ?: return null
        return Result(
            transform = tf,
            iterations = totalIter,
            rms = lastRms,
            correspondences = lastPairs,
            inlierRatio = ratio,
            converged = converged,
        )
    }

    /** 把新变换 b 作用在旧变换 a 之后：先 a 再 b。 */
    private fun compose(
        b: SimilaritySolver.Transform,
        a: SimilaritySolver.Transform,
    ): SimilaritySolver.Transform {
        val scale = b.scale * a.scale
        val rot = mul3(b.rotation, a.rotation)
        // t = b.scale * b.R * a.t + b.t
        val at = FloatArray(3)
        for (r in 0 until 3) {
            at[r] = b.rotation[r * 3] * a.translation[0] +
                b.rotation[r * 3 + 1] * a.translation[1] +
                b.rotation[r * 3 + 2] * a.translation[2]
        }
        val trans = floatArrayOf(
            b.scale * at[0] + b.translation[0],
            b.scale * at[1] + b.translation[1],
            b.scale * at[2] + b.translation[2],
        )
        return SimilaritySolver.Transform(scale, rot, trans, b.rms)
    }

    // ---- 体素哈希索引 ----

    /**
     * 体素最近邻索引。
     *
     * 用**开放寻址哈希表 + 扁平数组**，不用 HashMap<Long,Int>。
     *
     * 为什么换掉 HashMap：
     *  50 万点建索引时，HashMap 每个 entry 要装箱 Long/Int 对象，
     *  产生大量临时对象和 GC 压力。实测真机建索引占了 12 秒里的绝大部分。
     *  扁平数组是纯连续内存访问，没有装箱。
     */
    private class VoxelIndex(
        points: FloatArray,
        n: Int,
        private val voxel: Float,
    ) {
        private val inv = 1f / voxel

        // 开放寻址表：容量取 2 的幂，装载因子 < 0.5
        private val capBits: Int
        private val cap: Int
        private val keys: LongArray
        private val slotX: FloatArray
        private val slotY: FloatArray
        private val slotZ: FloatArray
        private val slotN: IntArray
        private val used: BooleanArray

        private var count = 0

        init {
            // 不同体素总数最多等于点数
            var bits = 10
            while ((1 shl bits) < n * 2) bits++
            capBits = bits
            cap = 1 shl bits
            keys = LongArray(cap)
            slotX = FloatArray(cap)
            slotY = FloatArray(cap)
            slotZ = FloatArray(cap)
            slotN = IntArray(cap)
            used = BooleanArray(cap)

            for (i in 0 until n) {
                val x = points[i * 3]
                val y = points[i * 3 + 1]
                val z = points[i * 3 + 2]
                if (!x.isFinite() || !y.isFinite() || !z.isFinite()) continue

                val key = pack(
                    floor(x * inv).toInt(),
                    floor(y * inv).toInt(),
                    floor(z * inv).toInt(),
                )
                var idx = hash(key) and (cap - 1)
                while (true) {
                    if (!used[idx]) {
                        used[idx] = true
                        keys[idx] = key
                        slotX[idx] = x
                        slotY[idx] = y
                        slotZ[idx] = z
                        slotN[idx] = 1
                        count++
                        break
                    }
                    if (keys[idx] == key) {
                        slotX[idx] += x
                        slotY[idx] += y
                        slotZ[idx] += z
                        slotN[idx]++
                        break
                    }
                    idx = (idx + 1) and (cap - 1)
                }
            }
        }

        private fun hash(k: Long): Int {
            var h = k
            h = h xor (h ushr 33)
            h *= -0xae502812aa7333L
            h = h xor (h ushr 29)
            return h.toInt()
        }

        /**
         * 在 (2r+1)³ 邻域内找最近格。返回槽位索引，-1 表示无。
         *
         * 先查同格（多数情况命中）。
         */
        fun nearest(x: Float, y: Float, z: Float, r: Int): Int {
            val bx = floor(x * inv).toInt()
            val by = floor(y * inv).toInt()
            val bz = floor(z * inv).toInt()

            val sameKey = pack(bx, by, bz)
            val same = find(sameKey)
            if (same >= 0) return same

            var best = -1
            var bestDist = Float.MAX_VALUE
            for (dx in -r..r) {
                for (dy in -r..r) {
                    for (dz in -r..r) {
                        if (dx == 0 && dy == 0 && dz == 0) continue
                        val slot = find(pack(bx + dx, by + dy, bz + dz))
                        if (slot < 0) continue
                        val c = slotN[slot]
                        val px = slotX[slot] / c
                        val py = slotY[slot] / c
                        val pz = slotZ[slot] / c
                        val d = (px - x) * (px - x) + (py - y) * (py - y) + (pz - z) * (pz - z)
                        if (d < bestDist) { bestDist = d; best = slot }
                    }
                }
            }
            return best
        }

        private fun find(key: Long): Int {
            var idx = hash(key) and (cap - 1)
            var probes = 0
            while (probes < 64) {
                if (!used[idx]) return -1
                if (keys[idx] == key) return idx
                idx = (idx + 1) and (cap - 1)
                probes++
            }
            return -1
        }

        /** 取某槽位的代表点坐标（均值）。 */
        fun cellPoint(slot: Int, out: FloatArray) {
            val c = slotN[slot]
            out[0] = slotX[slot] / c
            out[1] = slotY[slot] / c
            out[2] = slotZ[slot] / c
        }

        fun size(): Int = count
    }

    private fun pack(ix: Int, iy: Int, iz: Int): Long {
        val x = (ix.toLong() and 0x1FFFFF)
        val y = (iy.toLong() and 0x1FFFFF)
        val z = (iz.toLong() and 0x1FFFFF)
        return x or (y shl 21) or (z shl 42)
    }

    private fun mul3(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                var s = 0f
                for (k in 0 until 3) s += a[r * 3 + k] * b[k * 3 + c]
                out[r * 3 + c] = s
            }
        }
        return out
    }

    private data class Bbox(
        val minX: Float, val minY: Float, val minZ: Float,
        val maxX: Float, val maxY: Float, val maxZ: Float,
    )

    private fun bboxOf(p: FloatArray, n: Int): Bbox {
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until n) {
            val x = p[i * 3]; val y = p[i * 3 + 1]; val z = p[i * 3 + 2]
            if (!x.isFinite()) continue
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }
        return Bbox(minX, minY, minZ, maxX, maxY, maxZ)
    }
}