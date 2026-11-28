package com.zhongguan.imageto3d.inference

import kotlin.math.abs
import kotlin.random.Random

/**
 * 特征匹配 + RANSAC 剔外点。
 *
 * 匹配策略：暴力搜索 + 双向一致性检查。
 *
 * 为什么不用 kd 树 / LSH：特征数通常几百到几千，O(n·m) 在这个规模下只需几毫秒，
 * 而建树的开销和复杂度不值得。
 *
 * 为什么要双向检查：
 *  单向最近邻会把「A 里的孤立点」匹配到「B 里某个恰好相似的无关点」。
 *  要求 A→B 和 B→A 互为最近邻，能滤掉大量这类误配。
 */
object FeatureMatcher {

    /** 一对匹配。 */
    data class Match(
        val queryIdx: Int,
        val trainIdx: Int,
        /** 汉明距离，越小越可信。 */
        val distance: Int,
    )

    /**
     * 双向一致性匹配。
     *
     * @param descA/descB 描述子，每个 BYTES 字节连续存放
     * @param maxDistance 汉明距离上限（256 位中允许错多少位）。超过则丢弃。
     * @return 互为最近邻且距离达标的对
     */
    fun matchMutual(
        descA: ByteArray, countA: Int,
        descB: ByteArray, countB: Int,
        maxDistance: Int = 64,
    ): List<Match> {
        if (countA == 0 || countB == 0) return emptyList()

        val toB = bestIndex(descA, countA, descB, countB, maxDistance)
        val toA = bestIndex(descB, countB, descA, countA, maxDistance)

        val out = ArrayList<Match>()
        for (i in 0 until countA) {
            val j = toB[i]
            if (j < 0) continue
            // 双向一致性：B 的第 j 个也必须指向 A 的第 i 个
            if (toA[j] == i) {
                val d = BriefDescriptor.hamming(descA, descB, i * BriefDescriptor.BYTES, j * BriefDescriptor.BYTES)
                out.add(Match(i, j, d))
            }
        }
        out.sortBy { it.distance }
        return out
    }

    /** 对 A 的每个描述子，在 B 中找最近邻。返回 -1 表示超阈值。 */
    private fun bestIndex(
        descA: ByteArray, countA: Int,
        descB: ByteArray, countB: Int,
        maxDistance: Int,
    ): IntArray {
        val out = IntArray(countA) { -1 }
        val stride = BriefDescriptor.BYTES
        for (i in 0 until countA) {
            var best = Int.MAX_VALUE
            var bestJ = -1
            for (j in 0 until countB) {
                val d = BriefDescriptor.hamming(descA, descB, i * stride, j * stride)
                if (d < best) { best = d; bestJ = j }
            }
            if (bestJ >= 0 && best <= maxDistance) out[i] = bestJ
        }
        return out
    }

    /**
     * 只做单向匹配（用于对比/调试）。
     */
    fun matchOneWay(
        descA: ByteArray, countA: Int,
        descB: ByteArray, countB: Int,
        maxDistance: Int = 64,
    ): List<Match> {
        val idx = bestIndex(descA, countA, descB, countB, maxDistance)
        val stride = BriefDescriptor.BYTES
        val out = ArrayList<Match>()
        for (i in 0 until countA) {
            val j = idx[i]
            if (j < 0) continue
            out.add(Match(i, j, BriefDescriptor.hamming(descA, descB, i * stride, j * stride)))
        }
        return out
    }

    /**
     * RANSAC：用最少的随机样本拟合模型，统计内点，迭代取内点最多的那组。
     *
     * 这里的模型是「3D 相似变换」，最少 3 个点。
     * 判据是内点的**残差**（变换后与目标点的距离）小于阈值。
     *
     * @param src/dst 对应点，xyz 平铺
     * @param sampleSize 每次抽几个点（相似变换需 3）
     * @param iterations 迭代次数
     * @param threshold 内点残差阈值
     */
    fun ransacSimilarity(
        src: FloatArray,
        dst: FloatArray,
        n: Int,
        sampleSize: Int = 3,
        iterations: Int = 200,
        threshold: Float = 0.05f,
        seed: Long = 12345L,
    ): RansacResult? {
        if (n < sampleSize) return null
        val rnd = Random(seed)
        var bestInliers: BooleanArray? = null
        var bestCount = -1
        var bestModel: SimilaritySolver.Transform? = null

        val sampleSrc = FloatArray(sampleSize * 3)
        val sampleDst = FloatArray(sampleSize * 3)
        val picked = IntArray(sampleSize)
        val out = FloatArray(3)

        for (it in 0 until iterations) {
            // 无重复抽样
            var ok = true
            var tries = 0
            var got = 0
            while (got < sampleSize && tries < sampleSize * 20) {
                val idx = rnd.nextInt(n)
                var dup = false
                for (k in 0 until got) if (picked[k] == idx) { dup = true; break }
                if (dup) { tries++; continue }
                picked[got++] = idx
                tries++
            }
            if (got < sampleSize) { ok = false }
            if (!ok) continue

            for (k in 0 until sampleSize) {
                val idx = picked[k]
                sampleSrc[k * 3] = src[idx * 3]
                sampleSrc[k * 3 + 1] = src[idx * 3 + 1]
                sampleSrc[k * 3 + 2] = src[idx * 3 + 2]
                sampleDst[k * 3] = dst[idx * 3]
                sampleDst[k * 3 + 1] = dst[idx * 3 + 1]
                sampleDst[k * 3 + 2] = dst[idx * 3 + 2]
            }

            val model = SimilaritySolver.solve(sampleSrc, sampleDst, sampleSize) ?: continue

            // 统计内点
            var count = 0
            for (i in 0 until n) {
                model.apply(src[i * 3], src[i * 3 + 1], src[i * 3 + 2], out)
                val dx = out[0] - dst[i * 3]
                val dy = out[1] - dst[i * 3 + 1]
                val dz = out[2] - dst[i * 3 + 2]
                if (dx * dx + dy * dy + dz * dz <= threshold * threshold) count++
            }
            if (count > bestCount) {
                bestCount = count
                bestModel = model
                val mask = BooleanArray(n)
                for (i in 0 until n) {
                    model.apply(src[i * 3], src[i * 3 + 1], src[i * 3 + 2], out)
                    val dx = out[0] - dst[i * 3]
                    val dy = out[1] - dst[i * 3 + 1]
                    val dz = out[2] - dst[i * 3 + 2]
                    mask[i] = dx * dx + dy * dy + dz * dz <= threshold * threshold
                }
                bestInliers = mask
            }
        }

        val mask = bestInliers ?: return null
        val model = bestModel ?: return null
        if (bestCount < sampleSize) return null

        // 用全部内点重新拟合，提高精度
        val inSrc = FloatArray(bestCount * 3)
        val inDst = FloatArray(bestCount * 3)
        var w = 0
        for (i in 0 until n) {
            if (!mask[i]) continue
            inSrc[w * 3] = src[i * 3]
            inSrc[w * 3 + 1] = src[i * 3 + 1]
            inSrc[w * 3 + 2] = src[i * 3 + 2]
            inDst[w * 3] = dst[i * 3]
            inDst[w * 3 + 1] = dst[i * 3 + 1]
            inDst[w * 3 + 2] = dst[i * 3 + 2]
            w++
        }
        val refined = SimilaritySolver.solve(inSrc, inDst, bestCount) ?: model

        return RansacResult(refined, mask, bestCount, n)
    }

    /** RANSAC 输出。 */
    data class RansacResult(
        val transform: SimilaritySolver.Transform,
        val inliers: BooleanArray,
        val inlierCount: Int,
        val totalCount: Int,
    ) {
        val inlierRatio: Float get() = if (totalCount == 0) 0f else inlierCount.toFloat() / totalCount
    }
}
