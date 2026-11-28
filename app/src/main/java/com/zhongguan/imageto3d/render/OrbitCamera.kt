package com.zhongguan.imageto3d.render

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * 轨道相机：绕原点旋转 + 距离缩放。
 *
 * 手势 → 相机参数的唯一入口，便于单测（不依赖 GL 上下文）。
 * 角度单位为度，距离为世界单位（模型包围盒半径约 1.2）。
 */
class OrbitCamera(
    private val fovYDeg: Float = 60f,
    private val minDistance: Float = 1.2f,
    private val maxDistance: Float = 12f,
) {
    var yawDeg: Float = 0f
        private set
    var pitchDeg: Float = 0f
        private set
    var distance: Float = 3.2f
        private set

    private var homeYaw = 0f
    private var homePitch = 0f
    private var homeDistance = 3.2f

    private val view = FloatArray(16)
    private val proj = FloatArray(16)
    private val vp = FloatArray(16)

    /** 单指拖动：dx/dy 为像素位移，按视口高度归一化。 */
    fun rotate(dxPx: Float, dyPx: Float, viewportHeight: Int) {
        if (viewportHeight <= 0) return
        val sensitivity = 180f / viewportHeight   // 拖过整屏 ≈ 180°
        yawDeg = (yawDeg + dxPx * sensitivity) % 360f
        pitchDeg = (pitchDeg + dyPx * sensitivity).coerceIn(-89f, 89f)
    }

    /** 双指捏合：scaleFactor > 1 表示放大（靠近）。 */
    fun zoom(scaleFactor: Float) {
        if (scaleFactor <= 0f) return
        distance = (distance / scaleFactor).coerceIn(minDistance, maxDistance)
    }

    fun reset() {
        yawDeg = homeYaw
        pitchDeg = homePitch
        distance = homeDistance
    }

    /** 以当前模型尺寸设置初始视角，并记录为复位目标。 */
    fun frame(radius: Float) {
        // 60° 垂直 FOV：距离 d 处视锥半高 = d·tan(30°) = 0.5774d。
        // 要完整包住半径 r 的球需 d ≥ r/tan(30°) ≈ 1.732r —— 这是数学下限。
        // 取 1.9 倍留约 10% 余量；再远模型就显小了。
        homeDistance = (radius * FRAME_DISTANCE_FACTOR).coerceIn(minDistance, maxDistance)
        distance = homeDistance
        homeYaw = 0f
        homePitch = 0f
        yawDeg = 0f
        pitchDeg = 0f
    }

    /** 返回 view×projection 矩阵（列主序）。 */
    fun viewProjection(aspect: Float): FloatArray {
        val eyeX = distance * cos(Math.toRadians(pitchDeg.toDouble())) * sin(Math.toRadians(yawDeg.toDouble()))
        val eyeY = distance * sin(Math.toRadians(pitchDeg.toDouble()))
        val eyeZ = distance * cos(Math.toRadians(pitchDeg.toDouble())) * cos(Math.toRadians(yawDeg.toDouble()))

        MatrixMath.lookAt(
            view,
            eyeX.toFloat(), eyeY.toFloat(), eyeZ.toFloat(),
            0f, 0f, 0f,
            0f, 1f, 0f,
        )
        val near = 0.05f
        val far = 100f
        MatrixMath.perspective(proj, fovYDeg, aspect.coerceAtLeast(0.01f), near, far)
        MatrixMath.multiply(vp, proj, view)
        return vp
    }

    /** 供光照使用的相机位置。 */
    fun eyePosition(): FloatArray {
        val eyeX = distance * cos(Math.toRadians(pitchDeg.toDouble())) * sin(Math.toRadians(yawDeg.toDouble()))
        val eyeY = distance * sin(Math.toRadians(pitchDeg.toDouble()))
        val eyeZ = distance * cos(Math.toRadians(pitchDeg.toDouble())) * cos(Math.toRadians(yawDeg.toDouble()))
        return floatArrayOf(eyeX.toFloat(), eyeY.toFloat(), eyeZ.toFloat())
    }

    companion object {
        /**
         * 相机距离 = 半径 × 该系数。
         * 1.732 是 60° FOV 下包住球体的数学下限，1.9 留 10% 余量。
         */
        const val FRAME_DISTANCE_FACTOR = 1.9f

        /** 根据模型包围盒半径推算合适距离，避免一开始就贴脸或太远。 */
        fun suggestedRadius(maxAbsCoord: Float): Float = maxAbsCoord.coerceAtLeast(0.1f)

        @Suppress("unused")
        fun halfHeightAt(distance: Float, fovYDeg: Float): Float =
            distance * tan(Math.toRadians(fovYDeg / 2.0)).toFloat()
    }
}
