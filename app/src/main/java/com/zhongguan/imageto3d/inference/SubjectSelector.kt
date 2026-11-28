package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap

/**
 * 用户选区（像素坐标，右/下为开区间）。
 *
 * 两种形态：
 *  - **矩形**：只用 left/top/right/bottom。这是默认与快速路径。
 *  - **多边形**：额外携带 [polygon]（归一化 x,y 交替）。用于不规则物体，
 *    例如鞋子、植物、人体 —— 矩形框会把大量背景包进来，
 *    背景在模型模式里同样会被三角化，结果是一块带杂物的板子。
 *
 * 为什么用「可选字段」而不是拆成两个类型：
 *  SelectionHint 有 20 处引用，拆分会波及引擎接口、ViewModel、导航。
 *  加字段后矩形路径一字不改，多边形只是多一条分支。
 */
data class SelectionHint(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    /**
     * 多边形顶点（归一化 [0,1]，x,y 交替）。null 表示用矩形。
     * 至少 3 个点（6 个 float）才生效。
     */
    val polygon: FloatArray? = null,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    /**
     * 转为掩码。有多边形就栅格化多边形，否则走矩形。
     *
     * 这是引擎侧的唯一入口 —— 调用方不需要判断用哪种形态。
     */
    fun toMask(width: Int, height: Int): SelectionMask? {
        val poly = polygon
        if (poly != null && poly.size >= 6) {
            PolygonSelection.rasterizeFlat(poly, width, height)?.let { return it }
            // 多边形退化时退回矩形，避免用户完全选不中
        }
        val rect = clampTo(width, height)
        return if (rect.isEmpty) null else SelectionMask.fromRect(rect, width, height)
    }

    /** 是否使用多边形选区。 */
    val isPolygon: Boolean get() = polygon != null && polygon.size >= 6

    /** 把框裁剪到给定范围内，并保证非空。 */
    fun clampTo(w: Int, h: Int): SelectionHint {
        val l = left.coerceIn(0, w)
        val t = top.coerceIn(0, h)
        val r = right.coerceIn(l, w)
        val b = bottom.coerceIn(t, h)
        return SelectionHint(l, t, r, b, polygon)
    }

    // data class 默认对 FloatArray 用引用比较，会让两次相同选区被当成不同。
    // 这里显式按内容比较，避免 Compose 重组判断出错。
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SelectionHint) return false
        if (left != other.left || top != other.top || right != other.right || bottom != other.bottom) return false
        val a = polygon
        val b = other.polygon
        if (a == null && b == null) return true
        if (a == null || b == null) return false
        return a.contentEquals(b)
    }

    override fun hashCode(): Int {
        var r = ((left * 31 + top) * 31 + right) * 31 + bottom
        r = r * 31 + (polygon?.contentHashCode() ?: 0)
        return r
    }

    companion object {
        /**
         * 由归一化坐标 [0,1] 构造。
         *
         * UI 层只能拿到相对屏幕的比例（不知道深度图分辨率），
         * 因此统一用归一化传递，到引擎层再按 depth 尺寸换算。
         */
        fun fromNormalized(
            leftFrac: Float,
            topFrac: Float,
            rightFrac: Float,
            bottomFrac: Float,
            width: Int,
            height: Int,
        ): SelectionHint {
            val l = (leftFrac.coerceIn(0f, 1f) * width).toInt()
            val t = (topFrac.coerceIn(0f, 1f) * height).toInt()
            val rr = (rightFrac.coerceIn(0f, 1f) * width).toInt()
            val b = (bottomFrac.coerceIn(0f, 1f) * height).toInt()
            // 保证至少 1 像素，避免全零选区
            val right = if (rr > l) rr else (l + 1).coerceAtMost(width)
            val bottom = if (b > t) b else (t + 1).coerceAtMost(height)
            return SelectionHint(l, t, right, bottom)
        }

        /** 默认框：画面中央 60%。 */
        fun defaultNormalized() = floatArrayOf(0.2f, 0.2f, 0.8f, 0.8f)
    }
}

/** 主体掩码，1 = 主体，0 = 背景。 */
class SelectionMask(
    val data: ByteArray,
    val width: Int,
    val height: Int,
) {
    init {
        require(width > 0 && height > 0) { "掩码尺寸必须为正" }
        require(data.size == width * height) { "掩码数据长度不符" }
    }

    fun isSelected(x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x >= width || y >= height) return false
        return data[y * width + x].toInt() != 0
    }

    /** 被选中的像素占比 [0,1]。 */
    val selectedRatio: Float
        get() {
            if (data.isEmpty()) return 0f
            var n = 0
            for (b in data) if (b.toInt() != 0) n++
            return n.toFloat() / data.size
        }

    companion object {
        /** 由矩形框生成掩码。 */
        fun fromRect(hint: SelectionHint, width: Int, height: Int): SelectionMask {
            val data = ByteArray(width * height)
            val h = hint.clampTo(width, height)
            if (!h.isEmpty) {
                for (y in h.top until h.bottom) {
                    val row = y * width
                    for (x in h.left until h.right) {
                        data[row + x] = 1
                    }
                }
            }
            return SelectionMask(data, width, height)
        }
    }
}

/**
 * 主体选择策略。第一版实现手动框选，后续可换自动分割而不改调用方。
 *
 * 为什么第一版不做自动分割：
 * 本项目已用真实照片实测过 Otsu 阈值 + 中心连通区域：
 * 深度直方图有 4 个峰（非干净双峰），分割结果选中了前景白衣服
 * 而非语义主体。边界像素 0.26%、形心偏移 0.18，数值看似合理但语义是错的。
 * 结论：深度阈值无法替代语义分割。
 */
interface SubjectSelector {
    val id: String
    val displayName: String

    /** 是否需要用户交互。 */
    val requiresUserInput: Boolean

    /**
     * @param depth 归一化深度图
     * @param source 原图。允许为 null —— 纯几何的选择器（如矩形框选）用不到它，
     *               而需要语义的选择器（如自动分割）会自行要求非空。
     * @param hint 用户框选区域（requiresUserInput=false 时可为 null）
     * @return 掩码；取消返回 null
     */
    suspend fun select(depth: DepthMap, source: Bitmap?, hint: SelectionHint?): SelectionMask?
}
