package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Umeyama 相似变换：已知地面真值的合成测试。 */
class SimilaritySolverTest {

    /** 造一组 3D 点（带旋转的结构，避免共线退化）。 */
    private fun points(n: Int, seed: Int = 42): FloatArray {
        var s = seed.toLong()
        fun next(): Float {
            // 简单 LCG，保证可复现
            s = (s * 6364136223846793005L + 1442695040888963407L)
            return ((s ushr 33).toInt() and 0xFFFF).toFloat() / 0xFFFF
        }
        val out = FloatArray(n * 3)
        for (i in 0 until n) {
            out[i * 3] = (next() - 0.5f) * 4f
            out[i * 3 + 1] = (next() - 0.5f) * 4f
            out[i * 3 + 2] = (next() - 0.5f) * 4f
        }
        return out
    }

    /** 手工构造已知 transform 应用到点上。 */
    private fun applyKnown(
        src: FloatArray, n: Int,
        scale: Float, rot: FloatArray, tr: FloatArray,
    ): FloatArray {
        val out = FloatArray(n * 3)
        val tmp = FloatArray(3)
        val t = SimilaritySolver.Transform(scale, rot, tr, 0f)
        for (i in 0 until n) {
            t.apply(src[i * 3], src[i * 3 + 1], src[i * 3 + 2], tmp)
            out[i * 3] = tmp[0]; out[i * 3 + 1] = tmp[1]; out[i * 3 + 2] = tmp[2]
        }
        return out
    }

    private fun rotZ(deg: Float): FloatArray {
        val r = Math.toRadians(deg.toDouble()).toFloat()
        val c = kotlin.math.cos(r); val s = kotlin.math.sin(r)
        return floatArrayOf(c, -s, 0f, s, c, 0f, 0f, 0f, 1f)
    }

    @Test
    fun recovers_pure_scale() {
        val n = 64
        val src = points(n)
        val dst = applyKnown(src, n, 2.5f, floatArrayOf(1f,0f,0f, 0f,1f,0f, 0f,0f,1f), floatArrayOf(0f,0f,0f))
        val r = SimilaritySolver.solve(src, dst, n)
        assertNotNull("应求解成功", r)
        assertEquals("尺度应精确恢复", 2.5f, r!!.scale, 0.02f)
        assertEquals("残差应接近 0", 0f, r.rms, 1e-3f)
    }

    @Test
    fun recovers_pure_translation() {
        val n = 64
        val src = points(n)
        val dst = applyKnown(src, n, 1f, floatArrayOf(1f,0f,0f, 0f,1f,0f, 0f,0f,1f), floatArrayOf(1.5f, -2f, 3f))
        val r = SimilaritySolver.solve(src, dst, n)
        assertNotNull(r)
        assertEquals(1f, r!!.scale, 0.02f)
        assertEquals("tx", 1.5f, r.translation[0], 0.02f)
        assertEquals("ty", -2f, r.translation[1], 0.02f)
        assertEquals("tz", 3f, r.translation[2], 0.02f)
        assertEquals("残差应接近 0", 0f, r.rms, 1e-3f)
    }

    @Test
    fun recovers_rotation() {
        val n = 64
        val src = points(n)
        val dst = applyKnown(src, n, 1f, rotZ(30f), floatArrayOf(0f,0f,0f))
        val r = SimilaritySolver.solve(src, dst, n)
        assertNotNull(r)
        assertEquals(1f, r!!.scale, 0.02f)
        assertEquals("残差应接近 0（旋转正确）", 0f, r.rms, 1e-3f)
    }

    @Test
    fun recovers_combined_transform() {
        val n = 128
        val src = points(n, seed = 7)
        val k = 1.8f
        val rot = rotZ(45f)
        val tr = floatArrayOf(0.5f, 1.2f, -0.8f)
        val dst = applyKnown(src, n, k, rot, tr)
        val r = SimilaritySolver.solve(src, dst, n)
        assertNotNull(r)
        assertEquals("组合变换的尺度", k, r!!.scale, 0.02f)
        assertEquals("组合变换的残差", 0f, r.rms, 2e-3f)
    }

    @Test
    fun no_reflection_allowed() {
        // 镜像点集：不加 det 修正的话会解出 det=-1 的「反射」
        val n = 32
        val src = points(n)
        val dst = FloatArray(n * 3)
        for (i in 0 until n) {
            dst[i * 3] = -src[i * 3]      // 只翻转 x → 镜像
            dst[i * 3 + 1] = src[i * 3 + 1]
            dst[i * 3 + 2] = src[i * 3 + 2]
        }
        val r = SimilaritySolver.solve(src, dst, n)
        assertNotNull(r)
        // 旋转矩阵行列式必须是 +1
        val m = r!!.rotation
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
            m[1] * (m[3] * m[8] - m[5] * m[6]) +
            m[2] * (m[3] * m[7] - m[4] * m[6])
        assertTrue("旋转矩阵行列式必须为 +1，实际 " + det, abs(det - 1f) < 0.02f)
    }

    @Test
    fun fails_on_too_few_points() {
        assertNull(SimilaritySolver.solve(FloatArray(6), FloatArray(6), 2))
    }

    @Test
    fun fails_on_degenerate_source() {
        // 所有点重合 → 方差为 0，尺度不可解
        val n = 16
        val src = FloatArray(n * 3) { 1f }
        val dst = FloatArray(n * 3) { 2f }
        assertNull("退化输入应返回 null", SimilaritySolver.solve(src, dst, n))
    }

    @Test
    fun identically_mapped_points_give_identity() {
        val n = 16
        val src = points(n)
        val r = SimilaritySolver.solve(src, src, n)
        assertNotNull(r)
        assertEquals(1f, r!!.scale, 1e-3f)
        assertEquals(0f, r.rms, 1e-4f)
    }
}
