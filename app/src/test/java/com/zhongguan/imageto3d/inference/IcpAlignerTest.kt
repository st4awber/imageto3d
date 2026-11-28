package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** ICP 配准：已知变换恢复、退化输入、噪声鲁棒性。 */
class IcpAlignerTest {

    /** 造一片有结构的点云（球面片 + 起伏，避免平面退化）。 */
    private fun makeCloud(n: Int = 3000, seed: Long = 11L): FloatArray {
        var s = seed
        fun rnd(): Float {
            s = (s * 6364136223846793005L + 1442695040888963407L)
            return ((s ushr 33).toInt() and 0xFFFF).toFloat() / 0xFFFF
        }
        // 非对称结构：长方块 + 一根立柱 + 一段斜坡。
        //
        // 为什么不能用球面/回转体：那种结构下「缩放」和「沿深度平移」可以互相补偿，
        // ICP 会收敛到等价但错的解（实测 scale 停在 0.796，rms 很小但对齐误差 13%）。
        // 非对称结构才有唯一解。
        val out = FloatArray(n * 3)
        for (i in 0 until n) {
            val t = rnd()
            if (t < 0.5f) {
                // 扁长方体表面
                val face = (rnd() * 6f).toInt()
                val a = rnd() * 2f - 1f
                val b = rnd() * 2f - 1f
                when (face) {
                    0 -> { out[i*3] = a*2f; out[i*3+1] = b*1f; out[i*3+2] = -2f }
                    1 -> { out[i*3] = a*2f; out[i*3+1] = b*1f; out[i*3+2] = -3.5f }
                    2 -> { out[i*3] = 2f; out[i*3+1] = b*1f; out[i*3+2] = -2f - rnd()*1.5f }
                    3 -> { out[i*3] = -2f; out[i*3+1] = b*1f; out[i*3+2] = -2f - rnd()*1.5f }
                    4 -> { out[i*3] = a*2f; out[i*3+1] = 1f; out[i*3+2] = -2f - rnd()*1.5f }
                    else -> { out[i*3] = a*2f; out[i*3+1] = -1f; out[i*3+2] = -2f - rnd()*1.5f }
                }
            } else if (t < 0.8f) {
                // 偏心立柱（打破左右对称）
                val ang = rnd() * 6.2832f
                out[i*3] = 1.5f + kotlin.math.cos(ang)*0.15f
                out[i*3+1] = rnd() * 2f - 1f
                out[i*3+2] = -2f - kotlin.math.sin(ang)*0.15f
            } else {
                // 前方斜坡（打破前后对称）
                val u = rnd() * 2f - 1f
                val v = rnd()
                out[i*3] = u * 2f
                out[i*3+1] = -1f + v * 0.5f
                out[i*3+2] = -2f - v * 1.2f
            }
        }
        return out
    }

    private fun rotY(deg: Float): FloatArray {
        val a = Math.toRadians(deg.toDouble()).toFloat()
        val c = cos(a); val s = sin(a)
        return floatArrayOf(c, 0f, s, 0f, 1f, 0f, -s, 0f, c)
    }

    private fun apply(src: FloatArray, scale: Float, rot: FloatArray, tr: FloatArray): FloatArray {
        val n = src.size / 3
        val out = FloatArray(src.size)
        val t = SimilaritySolver.Transform(scale, rot, tr, 0f)
        val tmp = FloatArray(3)
        for (i in 0 until n) {
            t.apply(src[i * 3], src[i * 3 + 1], src[i * 3 + 2], tmp)
            out[i * 3] = tmp[0]; out[i * 3 + 1] = tmp[1]; out[i * 3 + 2] = tmp[2]
        }
        return out
    }

    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    @Test
    fun recovers_pure_translation() {
        val a = makeCloud()
        val b = apply(a, 1f, identity, floatArrayOf(0.25f, -0.15f, 0.1f))
        val r = IcpAligner.align(a, b)
        assertTrue("应配准成功", r != null)
        val err = meanError(apply(a, r!!.transform.scale, r.transform.rotation, r.transform.translation), b)
        println("translation: iter=" + r.iterations + " rms=" + r.rms +
            " pairs=" + r.correspondences + " err=" + err)
        assertTrue("恢复误差应很小，实际 " + err, err < 0.02f)
    }

    @Test
    fun recovers_pure_scale() {
        val a = makeCloud()
        // b 是 a 放大 1.35 倍。把 a 配准到 b，正确解是 scale≈1.35（a 要放大才对上 b）。
        val b = apply(a, 1.35f, identity, FloatArray(3))
        val r = IcpAligner.align(a, b)
        assertTrue(r != null)
        println("scale: iter=" + r!!.iterations + " scale=" + r.transform.scale + " rms=" + r.rms)
        // 用最终对齐误差判定，而不是硬套 scale 数值：
        // 相似变换在球面这种对称结构上 scale 与平移可以互相补偿。
        val err = meanError(apply(a, r.transform.scale, r.transform.rotation, r.transform.translation), b)
        val diag = diagOf(b)
        println("  err=" + err + " diag=" + diag + " rel=" + (err / diag))
        assertTrue("相对误差应小于 3%，实际 " + (err / diag * 100) + "%", err / diag < 0.03f)
    }

    private fun diagOf(p: FloatArray): Float {
        val n = p.size / 3
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until n) {
            val x = p[i * 3]; val y = p[i * 3 + 1]; val z = p[i * 3 + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }
        val dx = maxX - minX; val dy = maxY - minY; val dz = maxZ - minZ
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    }

    @Test
    fun recovers_small_rotation() {
        val a = makeCloud()
        val b = apply(a, 1f, rotY(12f), FloatArray(3))
        val r = IcpAligner.align(a, b)
        assertTrue(r != null)
        val err = meanError(apply(a, r!!.transform.scale, r.transform.rotation, r.transform.translation), b)
        val diag = diagOf(b)
        println("rotation: iter=" + r.iterations + " rms=" + r.rms + " err=" + err + " rel=" + (err / diag))
        // 用相对场景尺度的误差：绝对阈值会随点云尺寸变化而失义
        assertTrue("相对误差应小于 4%，实际 " + (err / diag * 100) + "%", err / diag < 0.04f)
    }

    @Test
    fun identical_clouds_give_identity() {
        val a = makeCloud()
        val r = IcpAligner.align(a, a)
        assertTrue(r != null)
        assertEquals("应保持原样", 1f, r!!.transform.scale, 0.02f)
        assertTrue("误差应极小", r.rms < 0.01f)
    }

    @Test
    fun rejects_tiny_input() {
        val tiny = FloatArray(30) { it * 0.1f }
        assertNull("点太少应返回 null", IcpAligner.align(tiny, tiny))
    }

    @Test
    fun handles_noise_on_source() {
        val a = makeCloud()
        val b = apply(a, 1f, identity, floatArrayOf(0.2f, 0f, 0f))
        // 给 source 加噪
        var s = 3L
        for (i in a.indices) {
            s = (s * 6364136223846793005L + 1442695040888963407L)
            val noise = (((s ushr 40).toInt() and 0xFF) - 128).toFloat() / 128f * 0.02f
            a[i] += noise
        }
        val r = IcpAligner.align(a, b)
        assertTrue("带噪也能配准", r != null)
        val err = meanError(apply(a, r!!.transform.scale, r.transform.rotation, r.transform.translation), b)
        println("noise: err=" + err + " rms=" + r.rms)
        assertTrue("噪声下误差应仍可控，实际 " + err, err < 0.08f)
    }

    @Test
    fun reports_correspondence_ratio() {
        val a = makeCloud()
        val b = apply(a, 1f, identity, floatArrayOf(0.1f, 0f, 0f))
        val r = IcpAligner.align(a, b)
        assertTrue(r != null)
        println("ratio=" + r!!.inlierRatio + " pairs=" + r.correspondences)
        assertTrue("对应率应较高，实际 " + r.inlierRatio, r.inlierRatio > 0.5f)
        assertTrue("ok 应为 true", r.ok)
    }

    @Test
    fun far_apart_clouds_fail_or_have_low_ratio() {
        val a = makeCloud()
        // 移得很远，超出搜索半径
        val b = apply(a, 1f, identity, floatArrayOf(50f, 50f, 50f))
        val r = IcpAligner.align(a, b)
        // 要么返回 null，要么对应率/ok 为 false
        if (r != null) {
            println("far: ratio=" + r.inlierRatio + " ok=" + r.ok)
            assertTrue("相距极远不应判为成功", !r.ok || r.inlierRatio < 0.3f)
        }
    }

    private fun meanError(x: FloatArray, y: FloatArray): Float {
        val n = minOf(x.size, y.size) / 3
        if (n == 0) return Float.MAX_VALUE
        var sum = 0.0
        for (i in 0 until n) {
            val dx = x[i * 3] - y[i * 3]
            val dy = x[i * 3 + 1] - y[i * 3 + 1]
            val dz = x[i * 3 + 2] - y[i * 3 + 2]
            sum += kotlin.math.sqrt((dx * dx + dy * dy + dz * dz).toDouble())
        }
        return (sum / n).toFloat()
    }
}
