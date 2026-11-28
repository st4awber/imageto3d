package com.zhongguan.imageto3d.inference

import kotlin.math.sqrt

/**
 * 立体补全（方案 C）：用「距离变换 + 沿光线外推」造出背面。
 *
 * 解决什么问题：
 *  单目深度只有正面一层，转到侧后方是空的。这里人为造一个背面，
 *  让它至少是个闭合的「枕形」实体，而不是一张纸。
 *
 * 关键设计：厚度在轮廓边缘衰减到 0。
 *  如果不是这样，侧壁会是一条硬边平板，转过去看到「切面」—— 比空好不了多少。
 *  边缘归零后，前后壳在轮廓处自然闭合，形成饱满的体积。
 *
 * 注意这不是真实几何：
 *  背面是「前壳沿光线推出去」的复制，形状由距离变换决定，与真实物体背面无关。
 *  它只保证「转过去不是空的」，不保证背面长得对。
 */
object InflationCore {

    /**
     * 可注入的日志回调。
     *
     * 不能直接用 android.util.Log —— 它在 JVM 单测里是空壳（"not mocked"），
     * 会让纯算法测试直接失败。项目里 PointCloudCore 也用了同样的做法。
     */
    @Volatile
    var logger: ((String) -> Unit)? = null

    /** 倒角距离的斜向权重（√2 的整数近似）。 */
    private const val DIAG = 1.4142135f

    data class Result(
        /** 前壳 + 后壳，点数为原来的两倍减。 */
        val positions: FloatArray,
        val colors: ByteArray,
        /** 新增的背面点数。 */
        val addedPoints: Int,
        /** 最厚处的世界单位厚度，用于日志与断言。 */
        val maxThickness: Float,
    )

    /**
     * 两遍倒角距离变换。
     *
     * @param solid true 表示该像素属于前景
     * @return 每像素到最近「非前景」像素的近似欧氏距离（像素单位）
     */
    fun distanceFromEdge(solid: BooleanArray, w: Int, h: Int): FloatArray {
        require(solid.size == w * h) { "solid 尺寸与 w*h 不符" }
        val n = w * h
        val INF = 1e6f
        val dt = FloatArray(n) { if (solid[it]) INF else 0f }
        val wm1 = w - 1
        val hm1 = h - 1

        // 正向扫描
        var y = 0
        while (y < h) {
            val row = y * w
            val hasUp = y > 0
            var x = 0
            while (x < w) {
                val i = row + x
                if (dt[i] != 0f) {
                    var v = dt[i]
                    // 左
                    if (x == 0) { if (v > 1f) v = 1f } else { val t = dt[i - 1] + 1f; if (t < v) v = t }
                    // 上
                    if (!hasUp) {
                        if (v > 1f) v = 1f
                    } else {
                        var t = dt[i - w] + 1f
                        if (t < v) v = t
                        // 左上
                        if (x == 0) { if (v > DIAG) v = DIAG } else { t = dt[i - w - 1] + DIAG; if (t < v) v = t }
                        // 右上
                        if (x == wm1) { if (v > DIAG) v = DIAG } else { t = dt[i - w + 1] + DIAG; if (t < v) v = t }
                    }
                    dt[i] = v
                }
                x++
            }
            y++
        }

        // 反向扫描
        y = hm1
        while (y >= 0) {
            val row = y * w
            val hasDown = y < hm1
            var x = wm1
            while (x >= 0) {
                val i = row + x
                if (dt[i] != 0f) {
                    var v = dt[i]
                    // 右
                    if (x == wm1) { if (v > 1f) v = 1f } else { val t = dt[i + 1] + 1f; if (t < v) v = t }
                    // 下
                    if (!hasDown) {
                        if (v > 1f) v = 1f
                    } else {
                        var t = dt[i + w] + 1f
                        if (t < v) v = t
                        if (x == wm1) { if (v > DIAG) v = DIAG } else { t = dt[i + w + 1] + DIAG; if (t < v) v = t }
                        if (x == 0) { if (v > DIAG) v = DIAG } else { t = dt[i + w - 1] + DIAG; if (t < v) v = t }
                    }
                    dt[i] = v
                }
                x--
            }
            y--
        }

        return dt
    }

    /**
     * 局部曲率图（C2 用）。
     *
     * 用**逆深度**的二阶差分近似曲率：
     *  - 平坦面（显示器屏幕、墙面）二阶差分 ≈ 0 → 曲率低
     *  - 曲面/边缘（人、物体轮廓）二阶差分大 → 曲率高
     *
     * 为什么要用逆深度而不是 z：透视投影下，等宽的物体会因为距离不同而
     * 在深度图上呈现不同斜率。逆深度（≈视差）与距离近似线性，二阶差分更纯粹。
     *
     * @return 0..1 的归一化曲率，0 = 极平坦，1 = 极弯曲
     */
    private fun buildCurvatureMap(
        positions: FloatArray,
        srcX: FloatArray,
        srcY: FloatArray,
        w: Int,
        h: Int,
    ): FloatArray {
        val n = positions.size / 3
        val inv = FloatArray(w * h)
        val cnt = IntArray(w * h)

        // 1) 逆深度累加（一次遍历）
        for (i in 0 until n) {
            val x = srcX[i].toInt()
            val y = srcY[i].toInt()
            if (x < 0 || y < 0 || x >= w || y >= h) continue
            val z = positions[i * 3 + 2]
            if (z > -1e-4f) continue
            val idx = y * w + x
            inv[idx] += 1f / (-z)
            cnt[idx]++
        }

        // 2) 求均值，同时标记空洞为 NaN
        for (i in inv.indices) {
            inv[i] = if (cnt[i] > 0) inv[i] / cnt[i] else Float.NaN
        }

        // 3) 拉普拉斯 + 边算边求最大值（合并遍历）
        // 试过行缓冲（arraycopy 轮转 / 指针轮转），实测都更慢：
        // 每像素只有 4 次邻域读，跨行访问不是瓶颈，缓冲反而增加拷贝与边界检查。
        val lap = FloatArray(w * h)
        var maxLap = 0f
        for (y in 1 until h - 1) {
            var i = y * w + 1
            val end = y * w + w - 1
            while (i < end) {
                val c = inv[i]
                if (!c.isNaN()) {
                    val l = inv[i - 1]
                    val r2 = inv[i + 1]
                    val u = inv[i - w]
                    val d = inv[i + w]
                    if (!l.isNaN() && !r2.isNaN() && !u.isNaN() && !d.isNaN()) {
                        val v = kotlin.math.abs(l + r2 + u + d - 4f * c)
                        lap[i] = v
                        if (v > maxLap) maxLap = v
                    }
                }
                i++
            }
        }

        if (maxLap <= 1e-9f) return FloatArray(w * h) { 1f }

        // 4) 归一化 + 开方（一次遍历）
        val invMax = 1f / maxLap
        for (i in lap.indices) {
            val v = (lap[i] * invMax).coerceIn(0f, 1f)
            lap[i] = Math.sqrt(v.toDouble()).toFloat()
        }
        return lap
    }

    /**
     * 生成背面并合并。
     *
     * @param positions 前壳世界坐标（相机在原点，朝 -Z）
     * @param colors    前壳 RGB（每点 3 字节）
     * @param srcX/srcY 每点在深度图中的坐标
     * @param solid     前景掩码；null 表示全幅（用图像边界当轮廓）
     * @param strength  最厚处相对深度的比例（0.35 ≈ 枕形）
     * @param darken    背面亮度系数（背面背光，应更暗）
     */
    fun inflate(
        positions: FloatArray,
        colors: ByteArray,
        srcX: FloatArray,
        srcY: FloatArray,
        depthWidth: Int,
        depthHeight: Int,
        solid: BooleanArray?,
        /** C1：最厚处相对深度的比例。0.20 比 0.35 收敛很多，形状更接近原物体。 */
        strength: Float = 0.20f,
        darken: Float = 0.82f,
        /**
         * C2：局部曲率调制强度。
         *
         * 距离变换只看轮廓，会让「显示器屏幕」这种大平面和「人」这种曲面
         * 得到同样厚的吹胀 —— 结果就是个气球。
         *
         * 这里额外算局部深度二阶差分（曲率）：平坦区厚度打折，弯曲区保持。
         * 0 = 关闭（退化成纯距离变换），1 = 完全按曲率调制。
         */
        curvatureMix: Float = 0.75f,
        /** 生成几层过渡点（1..3）。2 层足够填缝，且点数比 3 层少 25%。 */
        layers: Int = 2,
    ): Result {
        val n = positions.size / 3
        if (n == 0) return Result(positions, colors, 0, 0f)

        val t0 = System.currentTimeMillis()
        val mask = solid ?: BooleanArray(depthWidth * depthHeight) { true }
        val dt = distanceFromEdge(mask, depthWidth, depthHeight)
        val tDT = System.currentTimeMillis()

        var maxDt = 0f
        for (i in 0 until mask.size) {
            if (mask[i] && dt[i] < 1e5f && dt[i] > maxDt) maxDt = dt[i]
        }
        if (maxDt <= 0f) maxDt = 1f

        // ---- C2：局部曲率图 ----
        // 用逆深度（1/z）的二阶差分近似曲率：平坦面二阶差分≈0，曲面较大。
        val curv = if (curvatureMix > 0f) {
            buildCurvatureMap(positions, srcX, srcY, depthWidth, depthHeight)
        } else null
        val tCurv = System.currentTimeMillis()

        val layerCount = layers.coerceIn(1, 3)
        val maxOut = n * (1 + layerCount)
        val outPos = FloatArray(maxOut * 3)
        val outCol = ByteArray(maxOut * 3)
        System.arraycopy(positions, 0, outPos, 0, n * 3)
        System.arraycopy(colors, 0, outCol, 0, n * 3)

        var maxThick = 0f
        var w = n

        // 注意：这里**不能**用查表近似 pow。
        // 试过 1/1024 精度的 LUT，posSum 偏差 0.166 —— 虽然肉眼不可见，
        // 但「效果得不变」意味着必须逐位一致，所以保留精确的 Math.pow。
        val dtMaxInv = 1f / (maxDt - 1f).coerceAtLeast(1f)

        for (i in 0 until n) {
            val ix = srcX[i].toInt().coerceIn(0, depthWidth - 1)
            val iy = srcY[i].toInt().coerceIn(0, depthHeight - 1)
            val d = dt[iy * depthWidth + ix]
            if (d >= 1e5f) continue

            // 边缘厚度严格为 0：d 在边界处是 1，先减 1 再归一化
            val dNorm = ((d - 1f) * dtMaxInv).coerceIn(0f, 1f)
            val tEdge = Math.pow(dNorm.toDouble(), 0.7).toFloat()
            if (tEdge < 0.02f) continue

            // C2：曲率调制
            val t = if (curv != null) {
                val c = curv[iy * depthWidth + ix]
                val flatScale = 1f - curvatureMix * (1f - c)
                tEdge * flatScale
            } else {
                tEdge
            }
            if (t < 0.02f) continue

            val b3 = i * 3
            val X = positions[b3]
            val Y = positions[b3 + 1]
            val Z = positions[b3 + 2]
            val len = sqrt(X * X + Y * Y + Z * Z)
            if (len < 1e-6f) continue

            val thickness = strength * t * len
            if (thickness < 1e-4f) continue
            if (thickness > maxThick) maxThick = thickness

            val baseR = colors[b3].toInt() and 0xFF
            val baseG = colors[b3 + 1].toInt() and 0xFF
            val baseB = colors[b3 + 2].toInt() and 0xFF

            var layer = 1
            while (layer <= layerCount) {
                val frac = layer.toFloat() / layerCount
                val k = thickness * frac / len

                val w3 = w * 3
                outPos[w3] = X + X * k
                outPos[w3 + 1] = Y + Y * k
                outPos[w3 + 2] = Z + Z * k

                val shade = 1f - (1f - darken) * frac
                outCol[w3] = (baseR * shade).toInt().toByte()
                outCol[w3 + 1] = (baseG * shade).toInt().toByte()
                outCol[w3 + 2] = (baseB * shade).toInt().toByte()
                w++
                layer++
            }
        }

        val tMain = System.currentTimeMillis()
        logger?.invoke(
            "inflate prof: dt=" + (tDT - t0) + "ms curv=" + (tCurv - tDT) +
                "ms main=" + (tMain - tCurv) + "ms total=" + (tMain - t0) + "ms",
        )

        val added = w - n
        return Result(
            positions = if (added == 0) positions else outPos.copyOf(w * 3),
            colors = if (added == 0) colors else outCol.copyOf(w * 3),
            addedPoints = added,
            maxThickness = maxThick,
        )
    }
}