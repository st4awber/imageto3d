package com.zhongguan.imageto3d.render

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 逐点表面足迹（point footprint）—— 决定每个点在屏幕上应该多大。
 *
 * 移植自 Gaussian-3D-Scanner 的做法（starf233-2/Gaussian-3D-Scanner，Apache-2.0）。
 *
 * 为什么需要它：
 *  之前的实现假设「所有点的屏幕尺寸相同」（gridStep × 视口高 / 深度图高）。
 *  那个推导只在**垂直于视线**的平面上成立。一旦表面倾斜（地面、桌面、墙），
 *  同样的网格步长在屏幕上会拉开成椭圆，用固定尺寸就会出现「条纹」或「空洞」。
 *
 * 正确做法：把每个点的两个表面切向量投影到屏幕，取投影后的包围盒。
 *  切向量 = (世界间距, 该方向上的深度斜率)
 *
 * 斜率编码为归一化 Short（±SLOPE_RANGE 个「间距」），和位置一起上传到 GPU，
 * 由顶点着色器按当前 MVP 计算 —— 所以旋转、缩放、透视变化都能正确响应。
 */
object PointFootprint {

    /** 斜率的最大范围（以「间距」为单位）。超过这个值视为遮挡边界，钳制掉。 */
    const val SLOPE_RANGE = 4f

    /** 点尺寸的覆盖余量，填补相邻点的缝隙。 */
    const val COVERAGE = 1.12f

    /**
     * 计算一个方向的深度斜率并编码为 Short。
     *
     * 关键：**不能跨越前后景跳变**。
     *  轮廓处（比如人挡住背景）左右深度差可能极大，
     *  如果直接取平均，会得到一个巨大的斜率，导致该点被拉伸成一个
     *  横跨整个场景的巨型方块 —— 这是最典型的渲染瑕疵。
     *
     * 所以先判断邻点是否「可信」：偏离超过 limit 就丢弃该侧。
     * 两侧都不可信时返回 0（退化成各向同性）。
     *
     * @param z       本点深度（正数）
     * @param before  前一个邻点深度
     * @param after   后一个邻点深度
     * @param spacing 本点对应的世界间距
     */
    fun slope(z: Float, before: Float, after: Float, spacing: Float): Short {
        if (spacing <= 0f || !spacing.isFinite()) return 0
        val limit = maxOf(spacing * SLOPE_RANGE, z * 0.03f)
        val left = z - before
        val right = after - z
        val goodLeft = before.isFinite() && abs(left) <= limit
        val goodRight = after.isFinite() && abs(right) <= limit
        val delta = when {
            goodLeft && goodRight -> (left + right) * 0.5f
            goodLeft -> left
            goodRight -> right
            else -> 0f
        }
        return (delta / spacing / SLOPE_RANGE).coerceIn(-1f, 1f).times(32767f).roundToInt().toShort()
    }

    /**
     * 把斜率 Short 还原成「间距的倍数」，供 CPU 侧校验用。
     * 等于着色器里的 aSlope * SLOPE_RANGE。
     */
    fun decodeSlope(encoded: Short): Float = encoded / 32767f * SLOPE_RANGE
}
