package com.zhongguan.imageto3d.inference

/**
 * 深度图双线性采样。
 *
 * 建点云时按「目标分辨率」重采样，直接取最近邻会出现块状阶梯，
 * 双线性能让曲面过渡平滑，尤其在低梯度区域（墙面、天空）。
 *
 * 所有方法对越界坐标做钳制，不抛异常——深度边界处的采样必须能工作。
 */
object DepthSampler {

    /**
     * 双线性采样归一化深度。
     *
     * @param x 列坐标（像素空间，可为小数）
     * @param y 行坐标（像素空间，可为小数）
     * @return 归一化深度 [0,1]，1 = 近
     */
    fun sampleBilinear(depth: DepthMap, x: Float, y: Float): Float {
        if (depth.width <= 0 || depth.height <= 0) return 0f

        val maxX = depth.width - 1
        val maxY = depth.height - 1
        val cx = x.coerceIn(0f, maxX.toFloat())
        val cy = y.coerceIn(0f, maxY.toFloat())

        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = (x0 + 1).coerceAtMost(maxX)
        val y1 = (y0 + 1).coerceAtMost(maxY)

        // 边界处 t 自然为 0，退化为最近邻，无需特判
        val tx = cx - x0
        val ty = cy - y0

        val d00 = depth.normalized(y0 * depth.width + x0)
        val d10 = depth.normalized(y0 * depth.width + x1)
        val d01 = depth.normalized(y1 * depth.width + x0)
        val d11 = depth.normalized(y1 * depth.width + x1)

        val top = d00 + (d10 - d00) * tx
        val bottom = d01 + (d11 - d01) * tx
        return (top + (bottom - top) * ty).coerceIn(0f, 1f)
    }

    /** 采样原始（未归一化）深度值，用于计算局部梯度。 */
    fun sampleRaw(depth: DepthMap, x: Float, y: Float): Float {
        if (depth.width <= 0 || depth.height <= 0) return 0f
        val xi = x.toInt().coerceIn(0, depth.width - 1)
        val yi = y.toInt().coerceIn(0, depth.height - 1)
        return depth.values[yi * depth.width + xi]
    }

    /**
     * 预先算好的归一化查找表。
     *
     * 热路径（每个点 4 次双线性 = 16 次 normalized）每次都做减法和 coerceIn，
     * 25 万点就是 400 万次。预计算一次线性表后降为纯数组查表。
     */
    fun buildNormalizedLut(depth: DepthMap): FloatArray {
        val out = FloatArray(depth.values.size)
        val lo = depth.robustLo
        val inv = 1f / (depth.robustHi - lo)
        val flip = depth.direction == DepthDirection.DIRECT
        for (i in depth.values.indices) {
            var v = (depth.values[i] - lo) * inv
            if (v < 0f) v = 0f else if (v > 1f) v = 1f
            // 必须与 DepthMap.normalized() 完全一致：
            // DA3 是 DIRECT（大 = 远），要翻转成「1 = 近」。
            // 漏了这行会让 LUT 路径与 normalized() 产生方向相反的结果，
            // 表现为 nearXSpan/farXSpan 完全颠倒（实测 widthRatio 0.505 vs 36.9）。
            out[i] = if (flip) 1f - v else v
        }
        return out
    }

    /** 用 LUT 的双线性采样（热路径专用）。 */
    fun sampleBilinearLut(
        lut: FloatArray,
        width: Int,
        height: Int,
        x: Float,
        y: Float,
    ): Float {
        if (width <= 0 || height <= 0) return 0f
        val maxX = width - 1
        val maxY = height - 1
        val cx = if (x < 0f) 0f else if (x > maxX) maxX.toFloat() else x
        val cy = if (y < 0f) 0f else if (y > maxY) maxY.toFloat() else y
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = if (x0 + 1 > maxX) maxX else x0 + 1
        val y1 = if (y0 + 1 > maxY) maxY else y0 + 1
        val tx = cx - x0
        val ty = cy - y0

        val r0 = y0 * width
        val r1 = y1 * width
        val d00 = lut[r0 + x0]
        val d10 = lut[r0 + x1]
        val d01 = lut[r1 + x0]
        val d11 = lut[r1 + x1]
        val top = d00 + (d10 - d00) * tx
        val bottom = d01 + (d11 - d01) * tx
        return top + (bottom - top) * ty
    }

    /**
     * 局部梯度幅值（归一化后），用于边缘剔除与遮挡边界判定。
     * 取 4 邻域最大差值，代价低且对阶梯边界敏感。
     */
    fun localGradient(depth: DepthMap, x: Int, y: Int): Float {
        val c = depth.normalized(y * depth.width + x)
        var maxDelta = 0f
        if (x > 0) {
            val d = kotlin.math.abs(c - depth.normalized(y * depth.width + x - 1))
            if (d > maxDelta) maxDelta = d
        }
        if (x < depth.width - 1) {
            val d = kotlin.math.abs(c - depth.normalized(y * depth.width + x + 1))
            if (d > maxDelta) maxDelta = d
        }
        if (y > 0) {
            val d = kotlin.math.abs(c - depth.normalized((y - 1) * depth.width + x))
            if (d > maxDelta) maxDelta = d
        }
        if (y < depth.height - 1) {
            val d = kotlin.math.abs(c - depth.normalized((y + 1) * depth.width + x))
            if (d > maxDelta) maxDelta = d
        }
        return maxDelta
    }
}
