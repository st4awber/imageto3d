package com.zhongguan.imageto3d.inference

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * FAST-9 角点检测 + 图像金字塔。
 *
 * 为什么用 FAST 而不是 Harris：
 *  FAST 只需比较圆周上的像素亮度，没有梯度计算和矩阵运算，
 *  在手机上快一个数量级。代价是没有旋转不变性 —— 由 BRIEF 的方向补偿解决。
 *
 * 为什么需要金字塔：
 *  两张图拍摄距离不同时，同一特征在两图上的尺度不同。
 *  单尺度检测会让“近处的大窗户”和“远处的小窗户”匹配不上。
 *
 * 全部输入是**灰度图**（IntArray 或 ByteArray），不依赖 Android。
 */
object FastDetector {

    /** 圆周 16 个点的偏移（相对中心）。FAST-9 用 9 个连续点判据。 */
    private val CIRCLE = intArrayOf(
        0, -3,  1, -3,  2, -2,  3, -1,  3, 0,  3, 1,  2, 2,  1, 3,
        0, 3,  -1, 3, -2, 2, -3, 1, -3, 0, -3, -1, -2, -2, -1, -3,
    )

    /** 检测到的角点。 */
    data class Corner(
        val x: Int,
        val y: Int,
        /** 响应强度（越大越强）。 */
        val score: Int,
        /** 所在金字塔层（0 = 原图）。 */
        val level: Int,
    )

    /**
     * 在单张灰度图上检测角点。
     *
     * @param gray   灰度，行主序
     * @param w/h    尺寸
     * @param threshold FAST 亮度差阈值。图像对比度差异大时需自适应。
     * @param level  金字塔层号，仅用于标记
     */
    fun detect(
        gray: ByteArray,
        w: Int,
        h: Int,
        threshold: Int = 20,
        level: Int = 0,
    ): List<Corner> {
        if (w < 7 || h < 7) return emptyList()
        val out = ArrayList<Corner>(w * h / 100)

        // 边界留 3 像素（圆周半径）
        for (y in 3 until h - 3) {
            for (x in 3 until w - 3) {
                val c = gray[y * w + x].toInt() and 0xFF
                val hi = c + threshold
                val lo = c - threshold

                // 先快速排除：检查圆周上 1,9,5,13 四个点（间隔 90°）
                var brighter = 0
                var darker = 0
                var k = 0
                while (k < 16) {
                    val idx = (y + CIRCLE[k * 2 + 1]) * w + (x + CIRCLE[k * 2])
                    val v = gray[idx].toInt() and 0xFF
                    if (v > hi) brighter++ else if (v < lo) darker++
                    k += 4
                }
                if (brighter < 3 && darker < 3) continue

                // 完整判据：圆周上是否有 9 个连续点同时更亮或更暗
                val circle = IntArray(16)
                for (i in 0 until 16) {
                    val idx = (y + CIRCLE[i * 2 + 1]) * w + (x + CIRCLE[i * 2])
                    circle[i] = gray[idx].toInt() and 0xFF
                }
                if (hasRun(circle, hi, true) || hasRun(circle, lo, false)) {
                    // 响应强度：与中心的绝对差之和的近似（用圆周采样）
                    var score = 0
                    for (i in 0 until 16) score += abs(circle[i] - c)
                    out.add(Corner(x, y, score, level))
                }
            }
        }
        return out
    }

    /** 圆周上是否存在 9 个连续点都 > hi（或都 < lo）。 */
    private fun hasRun(circle: IntArray, limit: Int, brighter: Boolean): Boolean {
        var run = 0
        for (i in 0 until 32) {   // 绕两圈以处理跨越起点的情况
            val v = circle[i % 16]
            val ok = if (brighter) v > limit else v < limit
            if (ok) {
                run++
                if (run >= 9) return true
            } else {
                run = 0
            }
        }
        return false
    }

    /**
     * 按网格做非极大值抑制：每个 cell 只保留最强的一个角点。
     *
     * 为什么不用真正的 NMS：全邻域比较在手机上很慢，而特征匹配只需要
     * 「分布均匀的强角点」，网格筛选足够，还能避免特征集中在纹理密集处。
     */
    fun selectByGrid(corners: List<Corner>, w: Int, h: Int, cellSize: Int, maxCount: Int): List<Corner> {
        if (corners.isEmpty()) return emptyList()
        val cols = max(1, w / cellSize)
        val rows = max(1, h / cellSize)
        val best = arrayOfNulls<Corner>(cols * rows)
        for (c in corners) {
            val gx = (c.x / cellSize).coerceIn(0, cols - 1)
            val gy = (c.y / cellSize).coerceIn(0, rows - 1)
            val i = gy * cols + gx
            val cur = best[i]
            if (cur == null || c.score > cur.score) best[i] = c
        }
        val kept = best.filterNotNull().sortedByDescending { it.score }
        return if (kept.size <= maxCount) kept else kept.subList(0, maxCount)
    }

    /**
     * 构建半分辨率金字塔。
     *
     * @return 每层的灰度、宽度、高度
     */
    fun buildPyramid(gray: ByteArray, w: Int, h: Int, levels: Int): List<GrayLevel> {
        val out = ArrayList<GrayLevel>(levels)
        out.add(GrayLevel(gray, w, h, 0))
        var cw = w
        var ch = h
        var cur = gray
        for (l in 1 until levels) {
            val nw = cw / 2
            val nh = ch / 2
            if (nw < 8 || nh < 8) break
            val next = ByteArray(nw * nh)
            for (y in 0 until nh) {
                for (x in 0 until nw) {
                    // 2x2 平均，降采样同时轻微去噪
                    val x0 = x * 2
                    val y0 = y * 2
                    val a = cur[y0 * cw + x0].toInt() and 0xFF
                    val b = cur[y0 * cw + min(x0 + 1, cw - 1)].toInt() and 0xFF
                    val c = cur[min(y0 + 1, ch - 1) * cw + x0].toInt() and 0xFF
                    val d = cur[min(y0 + 1, ch - 1) * cw + min(x0 + 1, cw - 1)].toInt() and 0xFF
                    next[y * nw + x] = ((a + b + c + d) / 4).toByte()
                }
            }
            out.add(GrayLevel(next, nw, nh, l))
            cur = next; cw = nw; ch = nh
        }
        return out
    }

    data class GrayLevel(val gray: ByteArray, val w: Int, val h: Int, val level: Int)

    /**
     * 自适应阈值：用图像梯度的中位数估计。
     *
     * 固定阈值在暗光下检不出角点，在强对比下检出过多。
     */
    fun adaptiveThreshold(gray: ByteArray, w: Int, h: Int): Int {
        // 用亮度标准差衡量整体对比度。
        //
        // 之前用「相邻像素差的中位数」，在棋盘格这类高频图上会被大量
        // 内部平坦区域拉低（实测 low=8 high=8，两图相同，说明该指标失效）。
        // 标准差反映的是整体动态范围，对高低频都稳定。
        val n = w * h
        if (n == 0) return 20
        val step = max(1, n / 20000)
        var sum = 0.0
        var sumSq = 0.0
        var cnt = 0
        var i = 0
        while (i < n) {
            val v = gray[i].toInt() and 0xFF
            sum += v
            sumSq += v.toDouble() * v
            cnt++
            i += step
        }
        if (cnt == 0) return 20
        val mean = sum / cnt
        val variance = (sumSq / cnt) - mean * mean
        val std = Math.sqrt(maxOf(0.0, variance))
        // 阈值为标准差的 25%，钳制到 [8, 60]
        return (std * 0.25).toInt().coerceIn(8, 60)
    }
}
