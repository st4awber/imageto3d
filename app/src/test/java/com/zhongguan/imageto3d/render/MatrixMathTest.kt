package com.zhongguan.imageto3d.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.tan

/**
 * 矩阵数学正确性。
 *
 * 因为是自己实现的（不用 android.opengl.Matrix），必须验证：
 *  - 透视投影的 fov 缩放关系符合理论
 *  - lookAt 生成的视图矩阵正交且把 eye 变换到原点
 *  - 矩阵乘法结合顺序正确
 */
class MatrixMathTest {

    @Test
    fun identity_is_identity() {
        val m = MatrixMath.identity()
        assertEquals(1f, m[0], 1e-6f)
        assertEquals(1f, m[5], 1e-6f)
        assertEquals(1f, m[10], 1e-6f)
        assertEquals(1f, m[15], 1e-6f)
        assertEquals(0f, m[1], 1e-6f)
        assertEquals(0f, m[4], 1e-6f)
    }

    @Test
    fun perspective_matches_theory() {
        val fov = 60f
        val aspect = 0.5f
        val near = 0.05f
        val far = 100f
        val m = FloatArray(16)
        MatrixMath.perspective(m, fov, aspect, near, far)

        val f = 1f / tan(Math.toRadians(fov / 2.0)).toFloat()
        assertEquals("m[0] = f/aspect", f / aspect, m[0], 1e-5f)
        assertEquals("m[5] = f", f, m[5], 1e-5f)
        assertEquals("m[11] 应为 -1（右手投影）", -1f, m[11], 1e-6f)
        assertEquals("m[10] = (far+near)/(near-far)", (far + near) / (near - far), m[10], 1e-5f)
        assertEquals("m[14] = 2fn/(near-far)", 2f * far * near / (near - far), m[14], 1e-5f)
    }

    @Test
    fun perspective_fov_shrinks_with_narrower_angle() {
        val wide = FloatArray(16)
        val narrow = FloatArray(16)
        MatrixMath.perspective(wide, 90f, 1f, 0.1f, 100f)
        MatrixMath.perspective(narrow, 30f, 1f, 0.1f, 100f)
        // 视角越窄，f 越大（放大倍数越高）
        assertTrue("窄视场应有更大 m[5]", narrow[5] > wide[5])
    }

    @Test
    fun lookAt_puts_eye_at_origin() {
        val eye = floatArrayOf(3f, 2f, 5f)
        val m = FloatArray(16)
        MatrixMath.lookAt(m, eye[0], eye[1], eye[2], 0f, 0f, 0f, 0f, 1f, 0f)

        // 变换 eye 应得到 (0,0,0)
        val x = m[0] * eye[0] + m[4] * eye[1] + m[8] * eye[2] + m[12]
        val y = m[1] * eye[0] + m[5] * eye[1] + m[9] * eye[2] + m[13]
        val z = m[2] * eye[0] + m[6] * eye[1] + m[10] * eye[2] + m[14]
        assertEquals("eye 应变换到原点 x", 0f, x, 1e-4f)
        assertEquals("eye 应变换到原点 y", 0f, y, 1e-4f)
        assertEquals("eye 应变换到原点 z", 0f, z, 1e-4f)
    }

    @Test
    fun lookAt_basis_is_orthonormal() {
        val m = FloatArray(16)
        MatrixMath.lookAt(m, 2f, 3f, 4f, 0f, 0f, 0f, 0f, 1f, 0f)

        // 旋转部分（3x3）行向量应正交且单位长
        fun row(i: Int) = floatArrayOf(m[i], m[4 + i], m[8 + i])
        val r0 = row(0)
        val r1 = row(1)
        val r2 = row(2)
        fun len(v: FloatArray) = kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

        assertEquals(1f, len(r0), 1e-4f)
        assertEquals(1f, len(r1), 1e-4f)
        assertEquals(1f, len(r2), 1e-4f)
        assertEquals("r0·r1 应为 0", 0f, dot(r0, r1), 1e-4f)
        assertEquals("r0·r2 应为 0", 0f, dot(r0, r2), 1e-4f)
        assertEquals("r1·r2 应为 0", 0f, dot(r1, r2), 1e-4f)
    }

    @Test
    fun multiply_identity_is_noop() {
        val a = FloatArray(16)
        MatrixMath.perspective(a, 60f, 1f, 0.1f, 100f)
        val i = MatrixMath.identity()
        val out = FloatArray(16)
        MatrixMath.multiply(out, a, i)
        for (k in 0 until 16) assertEquals("A×I 应等于 A", a[k], out[k], 1e-5f)

        MatrixMath.multiply(out, i, a)
        for (k in 0 until 16) assertEquals("I×A 应等于 A", a[k], out[k], 1e-5f)
    }

    @Test
    fun combined_viewProjection_has_no_nan() {
        val v = FloatArray(16)
        val p = FloatArray(16)
        val vp = FloatArray(16)
        MatrixMath.lookAt(v, 0f, 0f, 3f, 0f, 0f, 0f, 0f, 1f, 0f)
        MatrixMath.perspective(p, 60f, 0.5f, 0.05f, 100f)
        MatrixMath.multiply(vp, p, v)
        assertTrue("VP 不得含 NaN", vp.none { it.isNaN() })
        assertTrue("VP 不得含 Inf", vp.none { it.isInfinite() })
    }

    @Test
    fun lookAt_degenerate_direction_is_safe() {
        // eye 与 center 重合时不应产生 NaN
        val m = FloatArray(16)
        MatrixMath.lookAt(m, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
        assertTrue("退化方向不得产生 NaN", m.none { it.isNaN() })
    }
}
