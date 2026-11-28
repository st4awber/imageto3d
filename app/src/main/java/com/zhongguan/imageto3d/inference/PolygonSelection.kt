package com.zhongguan.imageto3d.inference

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 任意多边形选区：把用户勾勒的轮廓栅格化成 [SelectionMask]。
 *
 * 为什么需要它：
 *  矩形框只能选方正物体。鞋子、植物、乐器、人体这类形状，用矩形框会把
 *  大量背景包进来 —— 背景在模型模式里也会被三角化成网格，结果是一块
 *  「带着一圈杂物的板子」，而不是干净的物体。
 *
 * 算法：扫描线填充（scanline fill）
 *  对每一行像素，求出它与多边形各条边的交点，排序后按「奇偶规则」成对填充。
 *  这是最经典也最稳的实心多边形栅格化方法，不需要三角剖分。
 *
 * 坐标系：顶点为**归一化 [0,1]**（UI 层不知道深度图分辨率），
 * 栅格化时再按目标尺寸换算。
 */
object PolygonSelection {

    /** 一个顶点（归一化坐标）。 */
    data class Point(val x: Float, val y: Float)

    /** 少于 3 个点无法构成多边形。 */
    const val MIN_POINTS = 3

    /**
     * 把多边形栅格化成掩码。
     *
     * @param points 归一化顶点，按勾画顺序排列（不要求凸）
     * @param width  目标掩码宽
     * @param height 目标掩码高
     * @return 掩码；点数不足或面积为 0 时返回 null
     */
    fun rasterize(
        points: List<Point>,
        width: Int,
        height: Int,
    ): SelectionMask? {
        if (width <= 0 || height <= 0) return null
        if (points.size < MIN_POINTS) return null

        // 换算到像素坐标；钳制到画面内（用户可能划出边界）
        val pts = points.map {
            FloatArray2(
                (it.x.coerceIn(0f, 1f) * (width - 1)),
                (it.y.coerceIn(0f, 1f) * (height - 1)),
            )
        }

        val data = ByteArray(width * height)

        // 逐行扫描
        for (y in 0 until height) {
            val py = y + 0.5f   // 取像素中心，避免边界归属抖动
            val xs = ArrayList<Float>(8)

            for (i in pts.indices) {
                val a = pts[i]
                val b = pts[(i + 1) % pts.size]
                val ay = a.y
                val by = b.y

                // 半开区间 [min, max)：保证顶点处只计一次，避免重复填充
                if ((ay <= py && py < by) || (by <= py && py < ay)) {
                    val t = (py - ay) / (by - ay)
                    xs.add(a.x + t * (b.x - a.x))
                }
            }
            if (xs.size < 2) continue
            xs.sort()

            // 奇偶规则：第 0-1 个交点之间填、2-3 之间填……
            var k = 0
            while (k + 1 < xs.size) {
                val x0 = floor(xs[k] + 0.5f).toInt()
                val x1 = floor(xs[k + 1] + 0.5f).toInt()
                val from = max(0, min(x0, x1))
                val to = min(width - 1, max(x0, x1))
                val row = y * width
                var x = from
                while (x <= to) {
                    data[row + x] = 1
                    x++
                }
                k += 2
            }
        }

        // 全部落空说明多边形退化（共线或全部在画面外）
        var any = false
        for (b in data) if (b.toInt() != 0) { any = true; break }
        if (!any) return null

        return SelectionMask(data, width, height)
    }

    /**
     * 由归一化坐标数组（x0,y0,x1,y1,...）构造。
     * 方便 UI 层直接把一串 float 传过来。
     */
    fun rasterizeFlat(
        xy: FloatArray,
        width: Int,
        height: Int,
    ): SelectionMask? {
        if (xy.size < MIN_POINTS * 2) return null
        val pts = ArrayList<Point>(xy.size / 2)
        var i = 0
        while (i + 1 < xy.size) {
            pts.add(Point(xy[i], xy[i + 1]))
            i += 2
        }
        return rasterize(pts, width, height)
    }

    /**
     * 多边形是否近似为矩形（用于判断要不要退回矩形快速路径）。
     * 容差按归一化尺度给，默认 2%。
     */
    fun isRectangle(points: List<Point>, tolerance: Float = 0.02f): Boolean {
        if (points.size != 4) return false
        val xs = points.map { it.x }
        val ys = points.map { it.y }
        val minX = xs.min(); val maxX = xs.max()
        val minY = ys.min(); val maxY = ys.max()
        // 四个顶点是否都贴着包围盒的角
        return points.all {
            (kotlin.math.abs(it.x - minX) < tolerance || kotlin.math.abs(it.x - maxX) < tolerance) &&
                (kotlin.math.abs(it.y - minY) < tolerance || kotlin.math.abs(it.y - maxY) < tolerance)
        }
    }

    private data class FloatArray2(val x: Float, val y: Float)
}
