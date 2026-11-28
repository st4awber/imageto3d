package com.zhongguan.imageto3d.inference

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * rBRIEF 描述子（ORB 的 B 部分）。
 *
 * 原理：在特征点周围随机取 N 对像素，比较每对的大小，
 * 得到一个 N 位的二进制串。比较对大小（而非具体值）天然抗光照变化。
 *
 * 旋转不变性来自「steered BRIEF」：
 *  先算特征点的主方向（灰度质心法），再把所有采样对按该方向旋转。
 *  这是 ORB 相对原始 BRIEF 的核心改进。
 *
 * 采样点用**确定性的伪随机序列**生成（固定种子），
 * 这样两张图上的采样模式完全一致，否则描述子无法比较。
 */
object BriefDescriptor {

    /** 描述子位数。ORB 论文用 256。 */
    const val BITS = 256

    /** 每位的字节数。 */
    const val BYTES = BITS / 8

    /** 采样窗口半径（相对特征点）。ORB 用 31 的一半 ≈ 15。 */
    private const val PATCH_RADIUS = 15

    /** 方向计算用的圆半径。 */
    private const val ORIENT_RADIUS = 12

    /**
     * 采样对。用固定种子的 LCG 生成，保证跨图一致。
     * 每两项是一对：(x1,y1,x2,y2)，坐标相对中心。
     */
    private val PATTERN: IntArray by lazy {
        val n = BITS * 4
        val arr = IntArray(n)
        var seed = 0x9E3779B9L
        val gauss = ArrayList<Int>(n)
        // 用高斯近似：多个均匀数求和。中心附近采样更密，符合 ORB 的做法。
        while (gauss.size < n) {
            var v = 0
            for (k in 0 until 4) {
                seed = (seed * 6364136223846793005L + 1442695040888963407L) and 0xFFFFFFFFFFFFL
                v += ((seed ushr 20).toInt() and 0xFF) - 128
            }
            // v 落在约 [-512, 512]，缩到 [-PATCH_RADIUS, PATCH_RADIUS]
            val scaled = (v * PATCH_RADIUS / 512).coerceIn(-PATCH_RADIUS, PATCH_RADIUS)
            gauss.add(scaled)
        }
        for (i in 0 until n) arr[i] = gauss[i]
        arr
    }

    /**
     * 计算一个特征点的描述子。
     *
     * @param gray   灰度图
     * @param w/h    尺寸
     * @param x,y    特征点位置（需保证边缘留够 PATCH_RADIUS）
     * @param out    输出缓冲，长度 ≥ BYTES
     * @return 是否成功（越界则失败）
     */
    fun compute(
        gray: ByteArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        out: ByteArray,
    ): Boolean {
        if (x - PATCH_RADIUS < 0 || y - PATCH_RADIUS < 0) return false
        if (x + PATCH_RADIUS >= w || y + PATCH_RADIUS >= h) return false

        // 1) 主方向：灰度质心法
        var m01 = 0
        var m10 = 0
        for (dy in -ORIENT_RADIUS..ORIENT_RADIUS) {
            val yy = y + dy
            for (dx in -ORIENT_RADIUS..ORIENT_RADIUS) {
                val r2 = dx * dx + dy * dy
                if (r2 > ORIENT_RADIUS * ORIENT_RADIUS) continue
                val v = gray[yy * w + x + dx].toInt() and 0xFF
                m10 += dx * v
                m01 += dy * v
            }
        }
        // 注意：图像 y 轴向下，atan2 的符号要与 BRIEF 的旋转约定一致
        val angle = atan2(m01.toDouble(), m10.toDouble())
        val ca = cos(angle).toFloat()
        val sa = sin(angle).toFloat()

        // 2) 按主方向旋转采样对并做亮度比较
        var bit = 0
        var byteIdx = 0
        var acc = 0
        var p = 0
        while (bit < BITS) {
            val x1 = PATTERN[p]
            val y1 = PATTERN[p + 1]
            val x2 = PATTERN[p + 2]
            val y2 = PATTERN[p + 3]
            p += 4

            val rx1 = (ca * x1 - sa * y1).toInt()
            val ry1 = (sa * x1 + ca * y1).toInt()
            val rx2 = (ca * x2 - sa * y2).toInt()
            val ry2 = (sa * x2 + ca * y2).toInt()

            val ax = x + rx1
            val ay = y + ry1
            val bx = x + rx2
            val by = y + ry2

            // 二次越界检查（旋转后可能超出）
            if (ax < 0 || ay < 0 || ax >= w || ay >= h) return false
            if (bx < 0 || by < 0 || bx >= w || by >= h) return false

            val va = gray[ay * w + ax].toInt() and 0xFF
            val vb = gray[by * w + bx].toInt() and 0xFF
            if (va < vb) acc = acc or (1 shl bit)

            bit++
            if (bit % 8 == 0) {
                out[byteIdx] = acc.toByte()
                byteIdx++
                acc = 0
            }
        }
        return true
    }

    /**
     * 两个描述子的汉明距离。
     * 用 Integer.bitCount 逐字节算，比逐位快 8 倍。
     */
    fun hamming(a: ByteArray, b: ByteArray, offsetA: Int = 0, offsetB: Int = 0): Int {
        var d = 0
        for (i in 0 until BYTES) {
            val x = (a[offsetA + i].toInt() xor b[offsetB + i].toInt()) and 0xFF
            d += Integer.bitCount(x)
        }
        return d
    }
}
