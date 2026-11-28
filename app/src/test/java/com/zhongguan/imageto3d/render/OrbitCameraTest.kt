package com.zhongguan.imageto3d.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 轨道相机的行为契约。
 *
 * 这些逻辑不依赖 GL 上下文，可在 JVM 单测中直接验证，
 * 避免"只能在真机上试"的黑盒调试。
 */
class OrbitCameraTest {

    @Test
    fun rotate_updates_yaw_and_pitch() {
        val c = OrbitCamera()
        c.rotate(100f, 50f, viewportHeight = 1000)
        assertTrue("yaw 应变化", abs(c.yawDeg) > 0f)
        assertTrue("pitch 应变化", abs(c.pitchDeg) > 0f)
    }

    @Test
    fun pitch_is_clamped_to_avoid_gimbal_flip() {
        val c = OrbitCamera()
        // 拖到远超 90°
        c.rotate(0f, 100_000f, viewportHeight = 1000)
        assertTrue("pitch 上界应被钳制，实际 ${c.pitchDeg}", c.pitchDeg <= 89f)

        c.reset()
        c.rotate(0f, -100_000f, viewportHeight = 1000)
        assertTrue("pitch 下界应被钳制，实际 ${c.pitchDeg}", c.pitchDeg >= -89f)
    }

    @Test
    fun yaw_wraps_modulo_360() {
        val c = OrbitCamera()
        repeat(20) { c.rotate(10_000f, 0f, viewportHeight = 1000) }
        assertTrue("yaw 应保持在 [-360, 360]，实际 ${c.yawDeg}", abs(c.yawDeg) <= 360f)
    }

    @Test
    fun zoom_is_clamped() {
        val c = OrbitCamera(minDistance = 1.2f, maxDistance = 12f)
        repeat(50) { c.zoom(2f) }
        assertTrue("不应小于 minDistance，实际 ${c.distance}", c.distance >= 1.2f)

        repeat(100) { c.zoom(0.5f) }
        assertTrue("不应大于 maxDistance，实际 ${c.distance}", c.distance <= 12f)
    }

    @Test
    fun zoom_ignores_invalid_scale() {
        val c = OrbitCamera()
        val before = c.distance
        c.zoom(0f)
        c.zoom(-1f)
        assertEquals("非法缩放不应改变距离", before, c.distance, 1e-6f)
    }

    @Test
    fun frame_sets_distance_from_radius() {
        val c = OrbitCamera(maxDistance = 12f)
        c.frame(1.1547f)
        // 1.1547 * 1.9 ≈ 2.19
        val expected = 1.1547f * OrbitCamera.FRAME_DISTANCE_FACTOR
        assertEquals("距离应等于 半径 × FRAME_DISTANCE_FACTOR", expected, c.distance, 0.01f)
    }

    @Test
    fun frame_distance_scales_linearly_with_radius() {
        val c = OrbitCamera(maxDistance = 100f)
        c.frame(1f)
        val d1 = c.distance
        c.frame(2f)
        val d2 = c.distance
        assertEquals("距离应与半径成正比", d1 * 2f, d2, 1e-3f)
    }

    @Test
    fun frame_keeps_model_inside_frustum() {
        // 60° 垂直 FOV：半角 30°，距离 d 处的半高 = d·tan(30°)
        // 要让半径 r 的球完整可见，需 d·tan(30°) >= r → d >= r/tan(30°) ≈ 1.732r
        val r = 3f
        val c = OrbitCamera(maxDistance = 100f)
        c.frame(r)
        val halfHeightAtDistance = c.distance * kotlin.math.tan(Math.toRadians(30.0)).toFloat()
        assertTrue(
            "半高 ($halfHeightAtDistance) 应不小于半径 ($r)，否则模型会被裁切",
            halfHeightAtDistance >= r,
        )
    }

    @Test
    fun frame_factor_exceeds_geometric_minimum() {
        // 1/tan(30°) = 1.7321 是数学下限，低于它必然裁切
        val minFactor = 1f / kotlin.math.tan(Math.toRadians(30.0)).toFloat()
        assertTrue(
            "FRAME_DISTANCE_FACTOR (" + OrbitCamera.FRAME_DISTANCE_FACTOR +
                ") 必须 >= 几何下限 " + minFactor,
            OrbitCamera.FRAME_DISTANCE_FACTOR >= minFactor,
        )
    }

    @Test
    fun reset_restores_initial_view() {
        val c = OrbitCamera()
        c.frame(1.1547f)
        val d0 = c.distance
        c.rotate(500f, 300f, 1000)
        c.zoom(2f)
        assertTrue("状态应已改变", abs(c.yawDeg) > 0f)

        c.reset()
        assertEquals("yaw 应复位", 0f, c.yawDeg, 1e-6f)
        assertEquals("pitch 应复位", 0f, c.pitchDeg, 1e-6f)
        assertEquals("距离应复位", d0, c.distance, 1e-6f)
    }

    @Test
    fun viewProjection_has_no_nan() {
        val c = OrbitCamera()
        c.frame(1.15f)
        val vp = c.viewProjection(0.5f)
        assertEquals("矩阵应有 16 个元素", 16, vp.size)
        assertTrue("VP 矩阵不得含 NaN", vp.none { it.isNaN() })
        assertTrue("VP 矩阵不得含 Inf", vp.none { it.isInfinite() })
    }

    @Test
    fun viewProjection_handles_extreme_aspect() {
        val c = OrbitCamera()
        // 宽高比接近 0 时不应崩或产生 NaN
        val vp = c.viewProjection(0.001f)
        assertTrue("极端宽高比下不得 NaN", vp.none { it.isNaN() })
    }

    @Test
    fun eye_position_matches_distance() {
        val c = OrbitCamera()
        c.frame(1.15f)
        c.reset()
        val eye = c.eyePosition()
        val len = kotlin.math.sqrt(eye[0] * eye[0] + eye[1] * eye[1] + eye[2] * eye[2])
        assertEquals("相机到原点距离应等于 distance", c.distance, len, 1e-4f)
    }

    @Test
    fun zero_viewport_height_is_safe() {
        val c = OrbitCamera()
        val before = c.yawDeg
        c.rotate(100f, 100f, viewportHeight = 0)
        assertEquals("视口高度为 0 时应忽略", before, c.yawDeg, 1e-6f)
    }
}
