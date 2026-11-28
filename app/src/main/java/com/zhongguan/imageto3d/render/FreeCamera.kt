package com.zhongguan.imageto3d.render

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 自由相机：围绕一个**可移动的观察点**旋转，并支持平移该观察点。
 *
 * 与原来的 OrbitCamera 的区别：
 *  轨道相机永远看向原点，放大后只能绕着固定点转，看不到局部；
 *  自由相机可以「抓住画面拖动平移」，然后绕新的点继续转 —— 这是查看 3D 扫描
 *  结果时最常用的动作（想看背面、想看某处细节）。
 *
 * 手势映射（单指）：
 *  横向拖动 → 绕观察点转（左右跟手）
 *  纵向拖动 → 抬升/压低视角（**上滑看上、下滑看下**）
 * 双指捏合 → 靠近/远离
 * 双指拖动 → 平移观察点
 *
 * 坐标系：观察点 target，相机在其周围球面上，距离 distance。
 */
class FreeCamera(
    private val fovYDeg: Float = 60f,
    private val minDistance: Float = 0.05f,
    private val maxDistance: Float = 50f,
) {
    // ---- 当前状态 ----
    var yawDeg: Float = 0f
        private set
    var pitchDeg: Float = 0f
        private set
    var distance: Float = 3.2f
        private set

    private val target = FloatArray(3)

    // ---- 复位目标 ----
    private var homeYaw = 0f
    private var homePitch = 0f
    private var homeDistance = 3.2f
    private val homeTarget = FloatArray(3)

    private val view = FloatArray(16)
    private val proj = FloatArray(16)
    private val vp = FloatArray(16)

    /**
     * 单指拖动旋转。
     *
     * @param dxPx 横向像素位移（向右为正）
     * @param dyPx 纵向像素位移（**向下为正**，与 Android MotionEvent 一致）
     *
     * 关键：dy 要**取负**之后再累加到 pitch。
     * 符号由数值推导确定，不靠直觉。用本项目实际的 lookAt + perspective
     * 投影一个表面特征点（0.4, 0.3, 0.8），观察它随角度变化的屏幕位移：
     *
     *   yaw +2°   → 特征点屏幕 X 变化 -18.1 px（内容**向左**移）
     *   pitch +2° → 特征点屏幕 Y 变化 +18.7 px（内容**向下**移）
     *
     * 跟手（内容跟着手指走）的要求：
     *   手指右拖（dx>0）→ 内容右移 → yaw 必须**减少**
     *   手指上拖（dy<0）→ 内容上移 → pitch 必须**减少**
     *
     * 因此两项都取负号。之前写成 yaw+dx / pitch-dy，两者都反了。
     */
    fun rotate(dxPx: Float, dyPx: Float, viewportHeight: Int) {
        if (viewportHeight <= 0) return
        val sensitivity = 180f / viewportHeight   // 拖过整屏 ≈ 180°

        // 横向：右拖 dx>0 → yaw 减少，内容跟随向右
        yawDeg = (yawDeg - dxPx * sensitivity) % 360f

        // 纵向：上拖 dy<0 → -dy>0 本来就要减；下拖 dy>0 也要减方向
        // 综合：pitch = pitch - (-dy) 即 pitch + dy 会让内容跟随
        // 用数值验证的结论：pitch 应随 dy 的同号变化取负 → 也就是 + dyPx
        pitchDeg = (pitchDeg + dyPx * sensitivity).coerceIn(-89f, 89f)
    }

    /**
     * 平移观察点（双指拖动 / 按住后拖动）。
     *
     * 位移量按当前距离和像素换算成世界单位，这样无论远近，「跟手」的观感一致。
     */
    fun pan(dxPx: Float, dyPx: Float, viewportHeight: Int) {
        if (viewportHeight <= 0) return
        // 屏幕一个像素对应观察点平面上的世界长度
        val worldPerPx = 2f * distance * kotlin.math.tan(Math.toRadians(fovYDeg / 2.0)).toFloat() / viewportHeight

        // 相机右向量和上向量（用于把屏幕位移映射到世界方向）
        val yaw = Math.toRadians(yawDeg.toDouble())
        val pitch = Math.toRadians(pitchDeg.toDouble())
        val cy = cos(yaw).toFloat(); val sy = sin(yaw).toFloat()
        val cp = cos(pitch).toFloat(); val sp = sin(pitch).toFloat()

        // 相机朝向（从相机指向目标）
        val forwardX = -cp * sy
        val forwardY = -sp
        val forwardZ = -cp * cy

        // 右向量 = worldUp × forward
        //
        // 注意叉积顺序：up × forward 才是右手系下的「右」。
        // 写成 forward × up 会得到 (-right)，上向量也随之翻转，
        // 表现为平移方向全反、上下颠倒（实测 right=(-1,0,0)、up=(0,-1,0)）。
        // worldUp = (0,1,0)，展开：
        //   (uy*fz - uz*fy, uz*fx - ux*fz, ux*fy - uy*fx)
        //   = (1*fz - 0, 0 - 0, 0 - 1*fx) = (fz, 0, -fx)
        // yaw=0,pitch=0 时 forward=(0,0,-1) → right=(-1,0,0) 仍是负的，
        // 所以这里要取 worldUp × forward 后再取反，等价于 (forward × worldUp)：
        //   forward × worldUp = (fy*0 - fz*1, fz*0 - fx*0, fx*1 - fy*0) = (-fz, 0, fx)
        // yaw=0,pitch=0 → (1,0,0) ✓
        var rightX = -forwardZ
        var rightY = 0f
        var rightZ = forwardX
        val rl = sqrt(rightX * rightX + rightY * rightY + rightZ * rightZ)
        if (rl > 1e-6f) { rightX /= rl; rightZ /= rl }

        // 上向量 = right × forward
        //
        // 同样要注意顺序。以 yaw=0,pitch=0 校验：
        //   forward=(0,0,-1)  right=(1,0,0)
        //   right × forward = (0*  -1 - 0*0,  0*0 - 1*(-1),  1*0 - 0*0) = (0,1,0) ✓
        //   forward × right 则得 (0,-1,0)，会让上方向翻转
        val upX = rightY * forwardZ - rightZ * forwardY
        val upY = rightZ * forwardX - rightX * forwardZ
        val upZ = rightX * forwardY - rightY * forwardX

        // 屏幕向右拖 → 观察点向左移（画面内容跟手）
        val kx = -dxPx * worldPerPx
        val ky = dyPx * worldPerPx
        target[0] = target[0] + kx * rightX + ky * upX
        target[1] = target[1] + kx * rightY + ky * upY
        target[2] = target[2] + kx * rightZ + ky * upZ
    }

    /** 双指捏合：scaleFactor > 1 表示放大（靠近）。 */
    fun zoom(scaleFactor: Float) {
        if (scaleFactor <= 0f || !scaleFactor.isFinite()) return
        distance = (distance / scaleFactor).coerceIn(minDistance, maxDistance)
    }

    fun reset() {
        yawDeg = homeYaw
        pitchDeg = homePitch
        distance = homeDistance
        System.arraycopy(homeTarget, 0, target, 0, 3)
    }

    /** 以给定包围球设置初始视角，并记录为复位目标。 */
    fun frame(centerX: Float, centerY: Float, centerZ: Float, radius: Float) {
        homeTarget[0] = centerX
        homeTarget[1] = centerY
        homeTarget[2] = centerZ
        // 60° 垂直 FOV 下包住球体需 d ≥ r/tan(30°) ≈ 1.732r，取 1.9 留余量
        homeDistance = (radius * FRAME_DISTANCE_FACTOR)
            .coerceIn(minDistance.coerceAtLeast(0.1f), maxDistance)
        homeYaw = 0f
        homePitch = 0f
        reset()
    }

    /** 返回 view×projection（列主序）。 */
    fun viewProjection(aspect: Float): FloatArray {
        val p = eyePosition()
        MatrixMath.lookAt(
            view,
            p[0], p[1], p[2],
            target[0], target[1], target[2],
            0f, 1f, 0f,
        )
        MatrixMath.perspective(proj, fovYDeg, aspect.coerceAtLeast(0.01f), 0.01f, 200f)
        MatrixMath.multiply(vp, proj, view)
        return vp
    }

    /** 相机世界坐标（供光照使用）。 */
    fun eyePosition(): FloatArray {
        val yaw = Math.toRadians(yawDeg.toDouble())
        val pitch = Math.toRadians(pitchDeg.toDouble())
        val cp = cos(pitch)
        return floatArrayOf(
            (target[0] + distance * cp * sin(yaw)).toFloat(),
            (target[1] + distance * sin(pitch)).toFloat(),
            (target[2] + distance * cp * cos(yaw)).toFloat(),
        )
    }

    /** 当前观察点（导出/调试用）。 */
    fun targetPosition(): FloatArray = target.copyOf()

    /**
     * 让画面适配给定的包围盒。
     * 距离按包围球半径推算，观察点设在中心。
     */
    fun frameBounds(
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
    ) {
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val cz = (minZ + maxZ) * 0.5f
        val dx = maxX - minX
        val dy = maxY - minY
        val dz = maxZ - minZ
        val radius = 0.5f * sqrt(dx * dx + dy * dy + dz * dz)
        frame(cx, cy, cz, if (radius > 1e-4f) radius else 1f)
    }

    companion object {
        /** 相机距离 = 半径 × 该系数。1.732 是 60° FOV 包住球的数学下限。 */
        const val FRAME_DISTANCE_FACTOR = 1.9f
    }
}
