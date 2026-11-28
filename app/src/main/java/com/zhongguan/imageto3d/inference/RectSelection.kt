package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap

/**
 * 手动矩形框选。
 *
 * 零模型成本、100% 准确，是第一版的正确选择。
 * 未提供 hint 时回退到画面中央 60% 区域。
 */
class RectSelection : SubjectSelector {

    override val id = "rect-manual"
    override val displayName = "手动框选"
    override val requiresUserInput = true

    override suspend fun select(
        depth: DepthMap,
        @Suppress("UNUSED_PARAMETER") source: Bitmap?,
        hint: SelectionHint?,
    ): SelectionMask? {
        val h = (hint ?: defaultHint(depth.width, depth.height)).clampTo(depth.width, depth.height)
        if (h.isEmpty) return null
        return SelectionMask.fromRect(h, depth.width, depth.height)
    }

    companion object {
        /** 默认框：画面中央 60%。 */
        fun defaultHint(width: Int, height: Int): SelectionHint {
            val insetX = (width * 0.2f).toInt()
            val insetY = (height * 0.2f).toInt()
            return SelectionHint(insetX, insetY, width - insetX, height - insetY)
        }
    }
}
