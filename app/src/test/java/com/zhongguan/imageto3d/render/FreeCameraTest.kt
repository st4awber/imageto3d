package com.zhongguan.imageto3d.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 自由相机：上下方向、跟手性、平移、缩放、取景。
 *
 * 重点锁住**纵向旋转方向**：这是实际使用中最容易搞反、也最容易回归的地方。
 */
class FreeCameraTest {

    private val h = 2000   // 视口高度

    /**
     * 断言依据（数值推导，不是直觉）：
     *
     * 用本项目实际的 lookAt + perspective 投影表面特征点 (0.4, 0.3, 0.8)：
     *   yaw +2°   → 屏幕 ΔX = -18.1 px（内容向左）
     *   pitch +2° → 屏幕 ΔY = +18.7 px（内容向下，屏幕 y 向下为正）
     *
     * 跟手 = 内容跟着手指走：
     *   手指上拖(dy<0) → 内容要上移 → pitch 必须**减少**
     *   手指右拖(dx>0) → 内容要右移 → yaw 必须**减少**
     */

    @Test
    fun drag_up_moves_content_up() {
        val c = FreeCamera()
        c.rotate(0f, -200f, h)   // 手指上拖 dy<0
        // pitch 减少 → 由数值结论，内容上移 → 跟手
        assertTrue("上拖应让 pitch 减少（内容跟随上移），实际 pitch=" + c.pitchDeg, c.pitchDeg < 0f)
    }

    @Test
    fun drag_down_moves_content_down() {
        val c = FreeCamera()
        c.rotate(0f, 200f, h)
        assertTrue("下拖应让 pitch 增加（内容跟随下移），实际 pitch=" + c.pitchDeg, c.pitchDeg > 0f)
    }

    @Test
    fun vertical_drag_is_symmetric() {
        val up = FreeCamera().also { it.rotate(0f, -100f, h) }
        val down = FreeCamera().also { it.rotate(0f, 100f, h) }
        assertTrue("上拖与下拖的 pitch 必须异号", up.pitchDeg * down.pitchDeg < 0f)
        assertEquals("对称拖动应得到对称角度", up.pitchDeg, -down.pitchDeg, 0.01f)
    }

    @Test
    fun drag_right_moves_content_right() {
        val c = FreeCamera()
        c.rotate(300f, 0f, h)   // 手指右拖 dx>0
        // yaw 减少 → 由数值结论，内容右移 → 跟手
        assertTrue("右拖应让 yaw 减少（内容跟随右移），实际 " + c.yawDeg, c.yawDeg < 0f)
    }

    @Test
    fun pitch_is_clamped() {
        val c = FreeCamera()
        c.rotate(0f, -100000f, h)
        assertTrue("pitch 上限应约 89°", c.pitchDeg <= 89.01f)
        c.rotate(0f, 200000f, h)
        assertTrue("pitch 下限应约 -89°", c.pitchDeg >= -89.01f)
    }

    @Test
    fun zoom_in_reduces_distance() {
        val c = FreeCamera()
        val d0 = c.distance
        c.zoom(2f)
        assertTrue("放大应拉近距离", c.distance < d0)
    }

    @Test
    fun zoom_is_clamped() {
        val c = FreeCamera()
        repeat(50) { c.zoom(10f) }
        assertTrue("距离不应小于下限", c.distance > 0f)
        repeat(50) { c.zoom(0.01f) }
        assertTrue("距离不应超过上限", c.distance <= 50.01f)
    }

    @Test
    fun frame_bounds_centers_on_bbox() {
        val c = FreeCamera()
        // 包围盒中心在 (5, 3, -2)
        c.frameBounds(4f, 2f, -3f, 6f, 4f, -1f)
        val t = c.targetPosition()
        assertEquals("观察点 x 应为包围盒中心", 5f, t[0], 0.01f)
        assertEquals("观察点 y", 3f, t[1], 0.01f)
        assertEquals("观察点 z", -2f, t[2], 0.01f)
        assertEquals("应回到正视角", 0f, c.pitchDeg, 0.01f)
    }

    @Test
    fun frame_bounds_distance_covers_radius() {
        val c = FreeCamera()
        // 半径 1 的立方体：对角线/2 ≈ 0.866
        c.frameBounds(-1f, -1f, -1f, 1f, 1f, 1f)
        // 60° FOV 下限 = r/tan(30°) ≈ 1.732r
        assertTrue("距离应足以包含包围球，实际 " + c.distance, c.distance > 1.5f)
    }

    @Test
    fun reset_restores_home_view() {
        val c = FreeCamera()
        c.frameBounds(-1f, -1f, -1f, 1f, 1f, 1f)
        val yaw0 = c.yawDeg
        val pitch0 = c.pitchDeg
        val d0 = c.distance
        val t0 = c.targetPosition()

        c.rotate(400f, -300f, h)
        c.zoom(3f)
        c.pan(100f, 50f, h)

        c.reset()
        assertEquals(yaw0, c.yawDeg, 0.01f)
        assertEquals(pitch0, c.pitchDeg, 0.01f)
        assertEquals(d0, c.distance, 0.01f)
        val t1 = c.targetPosition()
        assertEquals("观察点也应复位", t0[0], t1[0], 0.01f)
        assertEquals(t0[1], t1[1], 0.01f)
        assertEquals(t0[2], t1[2], 0.01f)
    }

    @Test
    fun pan_moves_target() {
        val c = FreeCamera()
        c.frameBounds(-1f, -1f, -1f, 1f, 1f, 1f)
        val before = c.targetPosition()
        c.pan(100f, 0f, h)
        val after = c.targetPosition()
        val moved = abs(after[0] - before[0]) + abs(after[1] - before[1]) + abs(after[2] - before[2])
        assertTrue("平移应改变观察点，实际位移 " + moved, moved > 1e-4f)
    }

    @Test
    fun pan_direction_follows_finger() {
        val c = FreeCamera()
        c.frameBounds(-1f, -1f, -1f, 1f, 1f, 1f)
        // 初始朝向 -Z 看向原点，右向量 = +X
        // 屏幕右拖 → 内容跟手 → 观察点应向左（-X）
        val before = c.targetPosition()
        c.pan(100f, 0f, h)
        val after = c.targetPosition()
        assertTrue(
            "右拖应让观察点沿 -X 移动（内容跟手），实际 dx=" + (after[0] - before[0]),
            after[0] - before[0] < 0f,
        )
    }

    @Test
    fun view_projection_is_finite() {
        val c = FreeCamera()
        c.frameBounds(-1f, -1f, -1f, 1f, 1f, 1f)
        c.rotate(137f, -53f, h)
        val vp = c.viewProjection(1.5f)
        assertEquals("应有 16 个元素", 16, vp.size)
        for (v in vp) assertTrue("矩阵不应出现 NaN/Inf", v.isFinite())
    }

    @Test
    fun eye_position_is_beyond_target() {
        val c = FreeCamera()
        c.frameBounds(0f, 0f, 0f, 2f, 2f, 2f)
        val eye = c.eyePosition()
        val t = c.targetPosition()
        val d = kotlin.math.sqrt(
            ((eye[0] - t[0]) * (eye[0] - t[0]) +
                (eye[1] - t[1]) * (eye[1] - t[1]) +
                (eye[2] - t[2]) * (eye[2] - t[2])).toDouble(),
        ).toFloat()
        assertEquals("相机到观察点的距离应等于 distance", c.distance, d, 0.01f)
    }
}
