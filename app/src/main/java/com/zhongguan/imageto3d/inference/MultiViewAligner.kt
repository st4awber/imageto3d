package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max

/**
 * 多视角配准管线：两张图 → 相似变换（尺度 + 旋转 + 平移）。
 *
 * 完整流程：
 *  1. 灰度化 + 金字塔
 *  2. FAST 检测 + 网格筛选
 *  3. rBRIEF 描述子
 *  4. 双向一致性匹配
 *  5. 匹配点经深度图反投影成 3D
 *  6. RANSAC + Umeyama 求相似变换
 *
 * 为什么反投影成 3D 再解而不是直接 2D-2D：
 *  2D-2D 只能解出本质矩阵，尺度不可观（单目）；
 *  有了深度图，每个匹配点直接变成 3D 点，尺度就是可观测量。
 */
object MultiViewAligner {

    /** 配准参数。 */
    data class Options(
        val pyramidLevels: Int = 3,
        /** 每层最多保留多少特征点。 */
        val maxFeaturesPerLevel: Int = 300,
        /** 网格筛选的 cell 边长（像素）。 */
        val cellSize: Int = 24,
        /** 汉明距离上限（256 位）。 */
        val maxHamming: Int = 64,
        /** RANSAC 内点阈值（世界单位）。 */
        val ransacThreshold: Float = 0.08f,
        val ransacIterations: Int = 300,
        /** 至少多少个匹配才尝试求解。 */
        val minMatches: Int = 12,
    )

    /** 配准结果。 */
    data class Result(
        val transform: SimilaritySolver.Transform,
        val matchCount: Int,
        val inlierCount: Int,
        val inlierRatio: Float,
        val ok: Boolean,
        val reason: String = "",
    )

    /** 一个特征点及其世界坐标。 */
    private class Feature(
        val x: Int,
        val y: Int,
        val level: Int,
        val desc: ByteArray,
        /** 反投影得到的世界坐标。 */
        val world: FloatArray,
    )

    /**
     * 配准两张图。
     *
     * @param bitmapA / depthA  参考视角
     * @param bitmapB / depthB  待配准视角
     * @param projectorA/B      各自的投影器（焦距/尺寸可不同）
     */
    fun align(
        bitmapA: Bitmap,
        depthA: DepthMap,
        projectorA: PinholeProjector,
        bitmapB: Bitmap,
        depthB: DepthMap,
        projectorB: PinholeProjector,
        options: Options = Options(),
    ): Result {
        val fa = extractFeatures(bitmapA, depthA, projectorA, options)
        val fb = extractFeatures(bitmapB, depthB, projectorB, options)

        if (fa.size < options.minMatches || fb.size < options.minMatches) {
            return fail("特征点太少：A=" + fa.size + " B=" + fb.size)
        }

        // 打包描述子
        val descA = ByteArray(fa.size * BriefDescriptor.BYTES)
        fa.forEachIndexed { i, f -> System.arraycopy(f.desc, 0, descA, i * BriefDescriptor.BYTES, BriefDescriptor.BYTES) }
        val descB = ByteArray(fb.size * BriefDescriptor.BYTES)
        fb.forEachIndexed { i, f -> System.arraycopy(f.desc, 0, descB, i * BriefDescriptor.BYTES, BriefDescriptor.BYTES) }

        val matches = FeatureMatcher.matchMutual(descA, fa.size, descB, fb.size, options.maxHamming)
        if (matches.size < options.minMatches) {
            return fail("匹配太少：" + matches.size + "（阈值 " + options.minMatches + "）")
        }

        // 匹配点 → 3D 对应
        val n = matches.size
        val src = FloatArray(n * 3)
        val dst = FloatArray(n * 3)
        for (k in 0 until n) {
            val m = matches[k]
            val wa = fa[m.queryIdx].world
            val wb = fb[m.trainIdx].world
            src[k * 3] = wa[0]; src[k * 3 + 1] = wa[1]; src[k * 3 + 2] = wa[2]
            dst[k * 3] = wb[0]; dst[k * 3 + 1] = wb[1]; dst[k * 3 + 2] = wb[2]
        }

        val ransac = FeatureMatcher.ransacSimilarity(
            src, dst, n,
            iterations = options.ransacIterations,
            threshold = options.ransacThreshold,
        ) ?: return fail("RANSAC 未能拟合出模型（匹配点可能全是外点）")

        val ratio = ransac.inlierRatio
        val ok = ransac.inlierCount >= options.minMatches && ratio >= 0.3f
        return Result(
            transform = ransac.transform,
            matchCount = n,
            inlierCount = ransac.inlierCount,
            inlierRatio = ratio,
            ok = ok,
            reason = when {
                ok -> ""
                ransac.inlierCount < options.minMatches -> "内点太少：" + ransac.inlierCount
                else -> "内点比例过低：" + ratio
            },
        )
    }

    private fun fail(reason: String) = Result(
        transform = SimilaritySolver.Transform(1f, IdentityRotation, FloatArray(3), 0f),
        matchCount = 0, inlierCount = 0, inlierRatio = 0f, ok = false, reason = reason,
    )

    /** 灰度化 + 检测 + 描述 + 反投影。 */
    private fun extractFeatures(
        bitmap: Bitmap,
        depth: DepthMap,
        projector: PinholeProjector,
        options: Options,
    ): List<Feature> {
        val w = bitmap.width
        val h = bitmap.height
        val gray = toGray(bitmap)
        val levels = FastDetector.buildPyramid(gray, w, h, options.pyramidLevels)
        val out = ArrayList<Feature>()

        for (lv in levels) {
            val th = FastDetector.adaptiveThreshold(lv.gray, lv.w, lv.h)
            val raw = FastDetector.detect(lv.gray, lv.w, lv.h, th, lv.level)
            val kept = FastDetector.selectByGrid(raw, lv.w, lv.h, options.cellSize, options.maxFeaturesPerLevel)
            val scale = 1 shl lv.level

            for (c in kept) {
                // 要求四周留够描述子半径（含旋转余量）
                val margin = 20
                if (c.x < margin || c.y < margin || c.x >= lv.w - margin || c.y >= lv.h - margin) continue

                val desc = ByteArray(BriefDescriptor.BYTES)
                if (!BriefDescriptor.compute(lv.gray, lv.w, lv.h, c.x, c.y, desc)) continue

                // 映射回原图坐标
                val ox = c.x * scale
                val oy = c.y * scale

                // 该点是否有有效深度
                val dz = depthToNormalized(depth, ox.toFloat() / w * depth.width, oy.toFloat() / h * depth.height)
                if (dz <= 0.02f) continue

                // 反投影到 3D（深度图与投影器同尺寸时才能直接用）
                val dpx = ox.toFloat() / w * projector.width
                val dpy = oy.toFloat() / h * projector.height
                val world = projector.project(dpx, dpy, dz)

                out.add(Feature(c.x, c.y, lv.level, desc, world))
            }
        }
        return out
    }

    private fun depthToNormalized(depth: DepthMap, fx: Float, fy: Float): Float {
        val x = fx.toInt().coerceIn(0, depth.width - 1)
        val y = fy.toInt().coerceIn(0, depth.height - 1)
        return depth.normalized(y * depth.width + x)
    }

    /** Bitmap → 灰度 ByteArray。 */
    fun toGray(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            // 标准亮度加权
            out[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
        }
        return out
    }

    private val IdentityRotation = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
}
