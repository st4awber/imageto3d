package com.zhongguan.imageto3d.ui.preview

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 可拖拽的矩形框选层。
 *
 * 交互：
 *  - 拖框内 → 平移整个框
 *  - 拖四角 → 调整大小
 *  - 拖框外 → 新建框（从落点拉到抬起点）
 *
 * 坐标以**归一化 [0,1]** 对外暴露，因为调用方不知道深度图分辨率。
 */
@Composable
fun SelectionOverlay(
    leftFrac: Float,
    topFrac: Float,
    rightFrac: Float,
    bottomFrac: Float,
    onChange: (Float, Float, Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 是否处于多边形模式。
     *
     * 必须用独立标志，不能靠 polygon != null 判断：
     * 用户刚切到多边形模式时 polygon 还是 null（一个点都没点），
     * 那样会被误判成「非多边形模式」，点按完全没反应。
     */
    polygonEnabled: Boolean = false,
    /** 多边形顶点（归一化 x,y 交替）。可以为 null（尚未开始画）。 */
    polygon: FloatArray? = null,
    /** 多边形顶点变化。 */
    onPolygonChange: (FloatArray?) -> Unit = {},
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    // 拖拽中的临时状态
    var dragMode by remember { mutableStateOf(DragMode.NONE) }
    var dragStart by remember { mutableStateOf(Offset.Zero) }
    var startRect by remember { mutableStateOf(Rect.Zero) }

    // 用 rememberUpdatedState 让 pointerInput 闭包读到最新的归一化框，
    // 这样就不必把 frac 放进 pointerInput 的 key（那会导致每次拖动都重建手势）。
    // 多边形顶点也要用 rememberUpdatedState。
    //
    // pointerInput 的闭包只在 key 变化时重建，而 polygonEnabled 不变时
    // 闭包一直持有**第一次创建时**的 polygon（通常是 null）。
    // 表现为：点一个点后计数停在 1，之后每次点都从空列表重来。
    val curPolygon by rememberUpdatedState(polygon)

    val curLeft by rememberUpdatedState(leftFrac)
    val curTop by rememberUpdatedState(topFrac)
    val curRight by rememberUpdatedState(rightFrac)
    val curBottom by rememberUpdatedState(bottomFrac)
    val latestRect: () -> Rect = {
        Rect(curLeft, curTop, curRight, curBottom)
    }

    val handleTouchPx = 48f   // 角的命中半径（像素）

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            // 关键：pointerInput 的 key 只放 size。
            //
            // 之前把 leftFrac/topFrac/rightFrac/bottomFrac 也当 key，
            // 而 onChange 会更新这些 state → pointerInput 每次拖拽都被重建 →
            // 手势检测器被销毁，表现为「拖一下就停」；
            // 重建时 startRect 被重新初始化，又表现为「框突然缩小」。
            //
            // 用 rememberUpdatedState 拿到最新的框，避免把可变值放进 key。
            // 多边形模式：点击逐点添加顶点
            // key 必须带唯一标签：两个 pointerInput 若用相同 key，
            // 后注册的节点会与前者冲突，导致点击被吞（实测点按完全无响应）。
            .pointerInput(size, polygonEnabled, "polygonTap") {
                if (size.width == 0 || size.height == 0) return@pointerInput
                if (!polygonEnabled) return@pointerInput
                // 只注册 onTap，**不要加 onLongPress**。
                //
                // 实测：同时提供 onLongPress 时，detectTapGestures 会等长按超时
                // （约 500ms）才派发 onTap。连续点按间隔小于该超时时，
                // 后几次点击会被吞掉 —— 表现为「点三个点只记录一个」。
                // 删除改为「点击已有顶点」+ 外部「撤销」按钮，都不需要长按。
                detectTapGestures(
                    onTap = { tap ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val nx = (tap.x / w).coerceIn(0f, 1f)
                        val ny = (tap.y / h).coerceIn(0f, 1f)

                        // 从最新的 polygon 读，而不是闭包捕获的旧值
                        val cur = (curPolygon?.toList() ?: emptyList()).toMutableList()
                        val n = cur.size / 2

                        // ① 点中已有顶点（非起点）→ 删除该顶点。
                        //    这是最直观的「撤销单个点」方式：想删哪个就点哪个。
                        if (n > 0) {
                            val near = nearestVertex(cur, n, tap.x, tap.y, w, h)
                            val vx = cur[near * 2] * w
                            val vy = cur[near * 2 + 1] * h
                            val d = kotlin.math.hypot((tap.x - vx).toDouble(), (tap.y - vy).toDouble())
                            android.util.Log.d(
                                "ImageTo3D",
                                "poly tap=(" + tap.x + "," + tap.y + ") viewport=(" + w + "x" + h +
                                    ") nearest=#" + near + " at (" + vx + "," + vy + ") dist=" + d,
                            )
                            // 排除起点：起点用于闭合，不能当删除目标
                            if (d < 60.0 && near != 0) {
                                cur.removeAt(near * 2 + 1)
                                cur.removeAt(near * 2)
                                onPolygonChange(if (cur.isEmpty()) null else cur.toFloatArray())
                                return@detectTapGestures
                            }
                        }

                        // ② 点数够 3 且点在起点附近 → 闭合
                        if (n >= 3) {
                            val sx = cur[0] * w
                            val sy = cur[1] * h
                            val dist = kotlin.math.hypot((tap.x - sx).toDouble(), (tap.y - sy).toDouble())
                            if (dist < 60.0) {
                                onPolygonChange(cur.toFloatArray())
                                return@detectTapGestures
                            }
                        }

                        // ③ 否则追加新顶点
                        cur.add(nx)
                        cur.add(ny)
                        onPolygonChange(cur.toFloatArray())
                    },
                )
            }
            .pointerInput(size, polygonEnabled, "rectDrag") {
                if (size.width == 0 || size.height == 0) return@pointerInput
                if (polygonEnabled) return@pointerInput   // 多边形模式不拖矩形
                detectDragGestures(
                    onDragStart = { start ->
                        dragStart = start
                        // 从最新 state 读，而不是闭包捕获的旧值
                        startRect = Rect(
                            latestRect().left * size.width,
                            latestRect().top * size.height,
                            latestRect().right * size.width,
                            latestRect().bottom * size.height,
                        )
                        dragMode = hitTest(startRect, start, handleTouchPx)
                    },
                    onDragEnd = { dragMode = DragMode.NONE },
                    onDragCancel = { dragMode = DragMode.NONE },
                    onDrag = { change, _ ->
                        change.consume()
                        val cur = change.position
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        // 最小框边长取视口的 8%，比固定像素更能适应不同屏幕宽度
                        val minSize = min(w, h) * 0.08f

                        // coerceIn(0f, w) 在区间非法时会抛 IllegalArgumentException，
                        // 所以统一用 clamp(v, lo, hi) 先保证 lo <= hi。
                        fun clamp(v: Float, lo: Float, hi: Float): Float =
                            if (hi < lo) lo else v.coerceIn(lo, hi)

                        val nr: Rect = when (dragMode) {
                            DragMode.MOVE -> {
                                val dx = cur.x - dragStart.x
                                val dy = cur.y - dragStart.y
                                val width = startRect.width
                                val height = startRect.height
                                val nl = clamp(startRect.left + dx, 0f, w - width)
                                val nt = clamp(startRect.top + dy, 0f, h - height)
                                Rect(nl, nt, nl + width, nt + height)
                            }
                            DragMode.TOP_LEFT -> Rect(
                                clamp(cur.x, 0f, startRect.right - minSize),
                                clamp(cur.y, 0f, startRect.bottom - minSize),
                                startRect.right, startRect.bottom,
                            )
                            DragMode.TOP_RIGHT -> Rect(
                                startRect.left,
                                clamp(cur.y, 0f, startRect.bottom - minSize),
                                clamp(cur.x, startRect.left + minSize, w),
                                startRect.bottom,
                            )
                            DragMode.BOTTOM_LEFT -> Rect(
                                clamp(cur.x, 0f, startRect.right - minSize),
                                startRect.top,
                                startRect.right,
                                clamp(cur.y, startRect.top + minSize, h),
                            )
                            DragMode.BOTTOM_RIGHT -> Rect(
                                startRect.left,
                                startRect.top,
                                clamp(cur.x, startRect.left + minSize, w),
                                clamp(cur.y, startRect.top + minSize, h),
                            )
                            DragMode.NEW -> {
                                val l = clamp(min(dragStart.x, cur.x), 0f, w)
                                val t = clamp(min(dragStart.y, cur.y), 0f, h)
                                val rr = clamp(max(dragStart.x, cur.x), 0f, w)
                                val bb = clamp(max(dragStart.y, cur.y), 0f, h)
                                Rect(l, t, max(rr, l + minSize), max(bb, t + minSize))
                            }
                            DragMode.NONE -> startRect
                        }
                        if (nr.width > 8f && nr.height > 8f) {
                            onChange(
                                (nr.left / w).coerceIn(0f, 1f),
                                (nr.top / h).coerceIn(0f, 1f),
                                (nr.right / w).coerceIn(0f, 1f),
                                (nr.bottom / h).coerceIn(0f, 1f),
                            )
                        }
                    },
                )
            },
    ) {
        if (size.width == 0) return@Box
        Canvas(Modifier.fillMaxSize()) {
            // ---- 多边形模式：画折线 + 顶点圆点 ----
            //
            // 多边形模式下**完全不画矩形框**，哪怕一个点都还没点。
            // 否则用户会以为还在矩形选区，不知道要点屏幕。
            if (polygonEnabled) {
                val poly = polygon
                val n = if (poly == null) 0 else poly.size / 2

                if (n == 0) {
                    // 还没有顶点：只给一层轻压暗 + 提示
                    drawRect(Color.Black.copy(alpha = 0.25f))
                    return@Canvas
                }

                val w0 = size.width.toFloat()
                val h0 = size.height.toFloat()
                drawRect(Color.Black.copy(alpha = 0.25f))
                val pts0 = Array(n) { i -> Offset(poly!![i * 2] * w0, poly!![i * 2 + 1] * h0) }
                val lc = Color(0xFF7FD4C9)
                for (i in 0 until n - 1) drawLine(lc, pts0[i], pts0[i + 1], 3f)
                if (n >= 3) drawLine(lc.copy(alpha = 0.45f), pts0[n - 1], pts0[0], 2f)
                pts0.forEachIndexed { i, pt ->
                    drawCircle(
                        if (i == 0) Color(0xFFFFD33D) else Color.White,
                        radius = if (i == 0) 11f else 6f,
                        center = pt,
                    )
                }
                return@Canvas
            }


            val r = Rect(
                leftFrac * size.width,
                topFrac * size.height,
                rightFrac * size.width,
                bottomFrac * size.height,
            )
            // 框外压暗
            drawRect(
                Color.Black.copy(alpha = 0.45f),
                topLeft = Offset.Zero,
                size = Size(size.width.toFloat(), r.top),
            )
            drawRect(
                Color.Black.copy(alpha = 0.45f),
                topLeft = Offset(0f, r.bottom),
                size = Size(size.width.toFloat(), size.height - r.bottom),
            )
            drawRect(
                Color.Black.copy(alpha = 0.45f),
                topLeft = Offset(0f, r.top),
                size = Size(r.left, r.height),
            )
            drawRect(
                Color.Black.copy(alpha = 0.45f),
                topLeft = Offset(r.right, r.top),
                size = Size(size.width - r.right, r.height),
            )
            // 边框：四条独立线段，而不是一个闭合矩形。
            //
            // 用 drawRect(Stroke) 画出来是「一个正方形轮廓」的观感；
            // 逐条画线则更像「四根线把角连起来」，边界感更轻，
            // 也更接近专业截图/扫描工具的样式。
            val border = Color(0xFF7FD4C9)
            val bw = 3f
            drawLine(border, Offset(r.left, r.top), Offset(r.right, r.top), bw)
            drawLine(border, Offset(r.right, r.top), Offset(r.right, r.bottom), bw)
            drawLine(border, Offset(r.right, r.bottom), Offset(r.left, r.bottom), bw)
            drawLine(border, Offset(r.left, r.bottom), Offset(r.left, r.top), bw)

            // 四角：L 形折线（短线相连），替代原来的实心圆点。
            // 折线比圆点更能指示「从哪个角拖动」，也不遮挡画面内容。
            val arm = 26f          // 臂长
            val armW = 5f          // 臂宽
            val c = Color.White
            // 左上
            drawLine(c, Offset(r.left, r.top), Offset(r.left + arm, r.top), armW)
            drawLine(c, Offset(r.left, r.top), Offset(r.left, r.top + arm), armW)
            // 右上
            drawLine(c, Offset(r.right, r.top), Offset(r.right - arm, r.top), armW)
            drawLine(c, Offset(r.right, r.top), Offset(r.right, r.top + arm), armW)
            // 左下
            drawLine(c, Offset(r.left, r.bottom), Offset(r.left + arm, r.bottom), armW)
            drawLine(c, Offset(r.left, r.bottom), Offset(r.left, r.bottom - arm), armW)
            // 右下
            drawLine(c, Offset(r.right, r.bottom), Offset(r.right - arm, r.bottom), armW)
            drawLine(c, Offset(r.right, r.bottom), Offset(r.right, r.bottom - arm), armW)
        }
    }
}

/**
 * 找离点击位置最近的顶点索引。
 *
 * 用于「点中已有点即删除」和「长按删除最近点」。
 * 坐标是归一化的，这里换算成像素再比距离，阈值才有直观含义。
 */
private fun nearestVertex(
    flat: List<Float>,
    count: Int,
    tapX: Float,
    tapY: Float,
    w: Float,
    h: Float,
): Int {
    var best = 0
    var bestD = Double.MAX_VALUE
    for (i in 0 until count) {
        val vx = flat[i * 2] * w
        val vy = flat[i * 2 + 1] * h
        val d = kotlin.math.hypot((tapX - vx).toDouble(), (tapY - vy).toDouble())
        if (d < bestD) { bestD = d; best = i }
    }
    return best
}

private enum class DragMode { NONE, MOVE, NEW, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

private fun hitTest(rect: Rect, p: Offset, touch: Float): DragMode {
    val corners = listOf(
        DragMode.TOP_LEFT to Offset(rect.left, rect.top),
        DragMode.TOP_RIGHT to Offset(rect.right, rect.top),
        DragMode.BOTTOM_LEFT to Offset(rect.left, rect.bottom),
        DragMode.BOTTOM_RIGHT to Offset(rect.right, rect.bottom),
    )
    for ((mode, c) in corners) {
        if (abs(p.x - c.x) < touch && abs(p.y - c.y) < touch) return mode
    }
    return if (p.x in rect.left..rect.right && p.y in rect.top..rect.bottom) {
        DragMode.MOVE
    } else {
        DragMode.NEW
    }
}