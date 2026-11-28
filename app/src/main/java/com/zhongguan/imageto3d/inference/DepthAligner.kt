package com.zhongguan.imageto3d.inference

import kotlin.math.abs
import kotlin.math.max

/**
 * 多视角尺度对齐。
 *
 * 要解决的问题：
 *  单目深度输出的是**相对**深度，不是米。同一物体从两个距离拍，
 *  深度图里呈现两套不同的数值范围。直接把两片点云拼起来，
 *  会得到一大一小穿在一起的物体。
 *
 * 做法（重叠区中位数比）：
 *  1. 在两图的重叠条带里分别取深度中位数
 *  2. 两者之比即尺度因子
 *  3. 用中位数而非均值：对遮挡边界、外点不敏感
 *
 * 局限（必须说清）：
 *  - 假设重叠区看到的是同一块表面。若重叠区里是不同物体，对齐会错。
 *  - 只能对齐尺度，不能对齐旋转/平移。
 */
object DepthAligner {

    @Suppress("unused")
    private const val DEPRECATED_NOTE =
        "已由 MultiViewAligner（ORB + Umeyama）取代。" +
            "本类保留仅用于「无特征、只有深度图」的降级路径。"


    /** 可注入日志（不能直接用 android.util.Log，JVM 单测里是空壳）。 */
    @Volatile
    var logger: ((String) -> Unit)? = null

    /** 对齐结果。 */
    data class Result(
        /** 要把 target 乘上的尺度因子。 */
        val scale: Float,
        /** 参与统计的像素对数。 */
        val sampleCount: Int,
        /** 两侧分布形状的差异，越小越可信。 */
        val disagreement: Float,
        /** 是否通过可信度检查。 */
        val accepted: Boolean,
        /** 不可信时的原因，便于 UI 提示。 */
        val reason: String = "",
    )

    /** 至少要这么多有效像素才认为重叠可信。 */
    const val MIN_SAMPLES = 256

    /** 分布形状差异上限。 */
    const val MAX_DISAGREEMENT = 0.35f

    /**
     * 纵向轮廓相关系数下限。
     *
     * 实测：同场景不同距离 corr ≈ 1.00，不同场景 corr ≈ 0.75。
     * 取 0.85 留出噪声余量，同时能挡住明显的错配。
     */
    const val MIN_CORRELATION = 0.85f

    /**
     * 用两张深度图的重叠条带估计尺度。
     *
     * @param reference 已对齐到世界坐标的参考深度图
     * @param target    待对齐的深度图
     * @param refSide   参考图的重叠条带位于哪一侧
     * @param tgtSide   目标图的重叠条带位于哪一侧
     * @param bandFrac  条带宽度占图宽（或高）的比例
     */
    fun align(
        reference: DepthMap,
        target: DepthMap,
        refSide: Side = Side.RIGHT,
        tgtSide: Side = Side.LEFT,
        bandFrac: Float = 0.15f,
    ): Result {
        val refVals = bandValues(reference, refSide, bandFrac)
        val tgtVals = bandValues(target, tgtSide, bandFrac)

        if (refVals.size < MIN_SAMPLES || tgtVals.size < MIN_SAMPLES) {
            return Result(
                scale = 1f,
                sampleCount = minOf(refVals.size, tgtVals.size),
                disagreement = 1f,
                accepted = false,
                reason = "重叠区像素太少（" + refVals.size + "/" + tgtVals.size + "）",
            )
        }

        val refMed = median(refVals)
        val tgtMed = median(tgtVals)
        if (refMed <= 1e-6f || tgtMed <= 1e-6f) {
            return Result(1f, refVals.size, 1f, false, "中位深度接近 0，无法算比值")
        }

        val scale = refMed / tgtMed

        // 一致性 1：分布形状（四分位间距 / 中位数）
        val refSpread = (quantile(refVals, 0.75f) - quantile(refVals, 0.25f)) / max(refMed, 1e-6f)
        val tgtSpread = (quantile(tgtVals, 0.75f) - quantile(tgtVals, 0.25f)) / max(tgtMed, 1e-6f)
        val spreadDiff = abs(refSpread - tgtSpread)

        // 一致性 2：逐行轮廓相关性。
        // 只比分布形状是不够的 —— 两个完全不同的场景只要统计量接近就会被误判可信。
        // 真正的重叠区在同一个 y 上应该有相似的深度起伏，所以按行取均值序列算相关。
        val corr = correlation(
            profileOf(reference, refSide, bandFrac),
            profileOf(target, tgtSide, bandFrac),
        )

        // 两个判据各管一件事，不合并：
        //  spreadDiff —— 两边深度分布形状是否接近
        //  corr       —— 两侧是否真的在看同一块表面（纵向轮廓相关）
        //
        // 实测（64x64 合成场景）：
        //   同场景不同距离 → corr = 1.0000
        //   不同场景       → corr = 0.7469
        // 所以 corr 单独就能区分，混进 disagreement 反而会被 spreadDiff 掩盖。
        val disagreement = spreadDiff

        val scaleOk = scale.isFinite() && scale > 0.05f && scale < 20f

        // 相关性门槛随「scale 偏离 1 的程度」收紧：
        //
        // 直觉：如果两张图看的是同一块表面，scale 无论多大都合理（拍摄距离不同）；
        // 但若 scale 明显偏离 1 而轮廓相关又不高，就说明是在拿两个不同的东西比。
        //
        // 实测（64x64 非对称纹路）：
        //   同场景 × 2      → scale=0.50  corr≈1.00  ✓
        //   同图右对左（错配）→ scale=2.14  corr≈0.9x  ✗
        // 单看 corr 区分不开（都是同一张图），加上 scale 偏离就能。
        val deviation = abs(kotlin.math.ln(scale))          // ln(2.14)=0.76, ln(0.5)=0.69
        val requiredCorr = (MIN_CORRELATION - 0.10f * deviation).coerceAtLeast(0.55f)
        val corrOk = corr >= requiredCorr
        val accepted = scaleOk && corrOk && spreadDiff <= MAX_DISAGREEMENT
        logger?.invoke(
            "align scale=" + scale + " corr=" + corr + " req=" + requiredCorr +
                " spread=" + spreadDiff + " dev=" + deviation + " acc=" + accepted,
        )

        return Result(
            scale = if (accepted) scale else 1f,
            sampleCount = minOf(refVals.size, tgtVals.size),
            disagreement = disagreement,
            accepted = accepted,
            reason = when {
                !scaleOk -> "尺度因子异常：" + scale
                !corrOk -> "两侧轮廓相关性不足（corr=" + corr +
                    "，要求 " + requiredCorr + "），可能不是同一场景"
                !accepted -> "两侧分布差异过大：" + disagreement
                else -> ""
            },
        )
    }

    /**
     * 条带的「二维轮廓特征」：行均值序列 + 列均值序列拼接。
     *
     * 只用行均值不够：球面/渐变场景里，左右两侧在同一 y 上的深度接近，
     * 行轮廓几乎相同，错配检测不出来。
     * 加上列均值后，左右条带各自的列向分布（近到远 vs 远到近）必然不同。
     */
    private fun profileOf(depth: DepthMap, side: Side, bandFrac: Float): FloatArray {
        val rows = rowProfile(depth, side, bandFrac)
        val cols = colProfile(depth, side, bandFrac)
        return rows + cols
    }

    /** 条带内每一列的平均深度。 */
    private fun colProfile(depth: DepthMap, side: Side, bandFrac: Float): FloatArray {
        val w = depth.width
        val h = depth.height
        val f = bandFrac.coerceIn(0.02f, 0.5f)
        val bandW = max(1, (w * f).toInt())
        val bandH = max(1, (h * f).toInt())
        val x0 = when (side) {
            Side.LEFT -> 0
            Side.RIGHT -> w - bandW
            else -> 0
        }
        val x1 = when (side) {
            Side.LEFT -> bandW
            Side.RIGHT -> w
            else -> w
        }
        val y0 = if (side == Side.TOP) 0 else 0
        val y1 = if (side == Side.BOTTOM) h else h
        val out = FloatArray(max(1, x1 - x0))
        for (x in x0 until x1) {
            var sum = 0f
            var cnt = 0
            for (y in y0 until y1) { sum += rawOf(depth, y * w + x); cnt++ }
            out[x - x0] = if (cnt > 0) sum / cnt else -1f
        }
        if (bandH <= 0) return out
        return out
    }

    /**
     * 每一行的条带均值，作为「纵向轮廓」。
     * 重叠区在同一个 y 上应该看到同一段表面，轮廓相关。
     */
    private fun rowProfile(depth: DepthMap, side: Side, bandFrac: Float): FloatArray {
        val w = depth.width
        val h = depth.height
        val f = bandFrac.coerceIn(0.02f, 0.5f)
        val bandW = max(1, (w * f).toInt())
        val bandH = max(1, (h * f).toInt())
        val out = FloatArray(h) { -1f }

        for (y in 0 until h) {
            var sum = 0f
            var cnt = 0
            when (side) {
                Side.LEFT -> for (x in 0 until bandW) { sum += rawOf(depth, y * w + x); cnt++ }
                Side.RIGHT -> for (x in w - bandW until w) { sum += rawOf(depth, y * w + x); cnt++ }
                Side.TOP, Side.BOTTOM -> {
                    // 上下条带时，改用列轮廓
                    continue
                }
            }
            if (cnt > 0) out[y] = sum / cnt
        }
        // 上下条带：用列轮廓
        if (side == Side.TOP || side == Side.BOTTOM) {
            val prof = FloatArray(w) { -1f }
            val range = if (side == Side.TOP) 0 until bandH else h - bandH until h
            for (x in 0 until w) {
                var sum = 0f
                var cnt = 0
                for (y in range) { sum += rawOf(depth, y * w + x); cnt++ }
                if (cnt > 0) prof[x] = sum / cnt
            }
            return prof
        }
        return out
    }

    /** 皮尔逊相关系数；有效样本太少或方差为 0 时返回 0（判为不相关）。 */
    private fun correlation(a: FloatArray, b: FloatArray): Float {
        val n = minOf(a.size, b.size)
        var cnt = 0
        var sa = 0f
        var sb = 0f
        for (i in 0 until n) {
            if (a[i] >= 0f && b[i] >= 0f) { sa += a[i]; sb += b[i]; cnt++ }
        }
        if (cnt < 8) return 0f
        val ma = sa / cnt
        val mb = sb / cnt
        var num = 0f
        var da = 0f
        var db = 0f
        for (i in 0 until n) {
            if (a[i] < 0f || b[i] < 0f) continue
            val x = a[i] - ma
            val y = b[i] - mb
            num += x * y
            da += x * x
            db += y * y
        }
        if (da <= 1e-9f || db <= 1e-9f) return 0f
        return (num / kotlin.math.sqrt(da * db)).coerceIn(-1f, 1f)
    }

    /** 从深度图的一侧取条带内的值，跳过接近 0 的无效像素。 */
    private fun bandValues(depth: DepthMap, side: Side, bandFrac: Float): FloatArray {
        val w = depth.width
        val h = depth.height
        val out = ArrayList<Float>(w * h / 8)
        val f = bandFrac.coerceIn(0.02f, 0.5f)
        val bandW = max(1, (w * f).toInt())
        val bandH = max(1, (h * f).toInt())
        when (side) {
            Side.LEFT -> for (y in 0 until h) for (x in 0 until bandW) addOne(out, depth, x, y)
            Side.RIGHT -> for (y in 0 until h) for (x in w - bandW until w) addOne(out, depth, x, y)
            Side.TOP -> for (y in 0 until bandH) for (x in 0 until w) addOne(out, depth, x, y)
            Side.BOTTOM -> for (y in h - bandH until h) for (x in 0 until w) addOne(out, depth, x, y)
        }
        return out.toFloatArray()
    }

    /**
     * 取一个像素用于对齐。
     *
     * 必须用原始值 depth.values，不能用 normalized()。
     *
     * normalized() 做的是 2/98 分位自适应归一化：无论输入整体多大，
     * 都被拉满到 [0,1]。两张拍摄距离不同的图归一化后完全相同，
     * 尺度信息被彻底抹掉 —— 实测中位数比恒为 1.0000，对齐完全失效。
     *
     * 模型的原始输出（如 DA3 的 [0.22, 5.66]）是绝对量纲，才有尺度可比性。
     */
    private fun addOne(out: ArrayList<Float>, depth: DepthMap, x: Int, y: Int) {
        if (x < 0 || y < 0 || x >= depth.width || y >= depth.height) return
        val v = rawOf(depth, y * depth.width + x)
        if (v > 1e-6f) out.add(v)
    }

    /** 原始深度；DIRECT（大=远）时取倒数，统一成「大=近」。 */
    private fun rawOf(depth: DepthMap, index: Int): Float {
        val raw = depth.values[index]
        if (!raw.isFinite() || raw <= 1e-6f) return 0f
        return if (depth.direction == DepthDirection.DIRECT) 1f / raw else raw
    }

    /** 中位数（复制并排序，调用频率低可接受）。 */
    fun median(values: FloatArray): Float {
        if (values.isEmpty()) return 0f
        val s = values.copyOf().also { it.sort() }
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) * 0.5f
    }

    private fun quantile(values: FloatArray, q: Float): Float {
        if (values.isEmpty()) return 0f
        val s = values.copyOf().also { it.sort() }
        val idx = ((s.size - 1) * q).toInt().coerceIn(0, s.size - 1)
        return s[idx]
    }

    /** 重叠条带位于深度图的哪一侧。 */
    enum class Side { LEFT, RIGHT, TOP, BOTTOM }
}
