package com.zhongguan.imageto3d.inference

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 相似变换（缩放 + 旋转 + 平移）求解：Umeyama 算法。
 *
 * 解决的问题：
 *  两组 3D 点已知一一对应，求把 source 变换到 target 的 s/R/t。
 *  与 ICP 不同，这里**对应关系已知**，所以有闭式解，不需要迭代。
 *
 * 为什么用相似变换而不是刚体变换：
 *  单目深度是相对量，两组点云的整体尺度未知，必须一起解出来。
 *
 * 算法（Umeyama 1991）：
 *  1. 去质心
 *  2. 协方差矩阵 Sigma = (1/n) * sum (target_i - mu_t)(source_i - mu_s)^T
 *  3. SVD: Sigma = U D V^T
 *  4. S = diag(1,1,det(U V^T))  ← 防止解出镜像
 *  5. R = U S V^T
 *  6. s = trace(D S) / var_source
 *  7. t = mu_t - s R mu_s
 *
 * 注意第 4 步：不加 S 会允许反射（det = -1），
 * 实际物理场景不会镜像，所以必须显式排除。
 */
object SimilaritySolver {

    /** 求解结果。 */
    data class Transform(
        val scale: Float,
        /** 3x3 旋转，行主序 9 个数。 */
        val rotation: FloatArray,
        /** 平移，3 个数。 */
        val translation: FloatArray,
        /** 残差 RMS（变换后 source 与 target 的距离）。 */
        val rms: Float,
    ) {
        fun apply(x: Float, y: Float, z: Float, out: FloatArray) {
            val r = rotation
            out[0] = scale * (r[0] * x + r[1] * y + r[2] * z) + translation[0]
            out[1] = scale * (r[3] * x + r[4] * y + r[5] * z) + translation[1]
            out[2] = scale * (r[6] * x + r[7] * y + r[8] * z) + translation[2]
        }

        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    /**
     * 求解相似变换。
     *
     * @param src 源点，xyz 平铺
     * @param dst 目标点，xyz 平铺，与 src 一一对应
     * @param n   点数
     * @return null 表示退化（点数不足、共线、方差为 0）
     */
    fun solve(src: FloatArray, dst: FloatArray, n: Int): Transform? {
        if (n < 3) return null
        if (src.size < n * 3 || dst.size < n * 3) return null

        // 1) 质心
        var msx = 0f; var msy = 0f; var msz = 0f
        var mtx = 0f; var mty = 0f; var mtz = 0f
        for (i in 0 until n) {
            msx += src[i * 3]; msy += src[i * 3 + 1]; msz += src[i * 3 + 2]
            mtx += dst[i * 3]; mty += dst[i * 3 + 1]; mtz += dst[i * 3 + 2]
        }
        val inv = 1f / n
        msx *= inv; msy *= inv; msz *= inv
        mtx *= inv; mty *= inv; mtz *= inv

        // 2) 协方差 Sigma = (1/n) sum (dst-mt)(src-ms)^T
        var s00 = 0f; var s01 = 0f; var s02 = 0f
        var s10 = 0f; var s11 = 0f; var s12 = 0f
        var s20 = 0f; var s21 = 0f; var s22 = 0f
        var varSrc = 0f
        for (i in 0 until n) {
            val sx = src[i * 3] - msx
            val sy = src[i * 3 + 1] - msy
            val sz = src[i * 3 + 2] - msz
            val tx = dst[i * 3] - mtx
            val ty = dst[i * 3 + 1] - mty
            val tz = dst[i * 3 + 2] - mtz

            s00 += tx * sx; s01 += tx * sy; s02 += tx * sz
            s10 += ty * sx; s11 += ty * sy; s12 += ty * sz
            s20 += tz * sx; s21 += tz * sy; s22 += tz * sz
            varSrc += sx * sx + sy * sy + sz * sz
        }
        s00 *= inv; s01 *= inv; s02 *= inv
        s10 *= inv; s11 *= inv; s12 *= inv
        s20 *= inv; s21 *= inv; s22 *= inv
        varSrc *= inv

        // 源点全重合 → 尺度不可解
        if (varSrc <= 1e-12f) return null

        // 3) SVD of 3x3
        val svd = svd3x3(
            floatArrayOf(s00, s01, s02),
            floatArrayOf(s10, s11, s12),
            floatArrayOf(s20, s21, s22),
        ) ?: return null

        val u = svd.u
        val v = svd.v
        val d = svd.s

        // 4) S = diag(1, 1, det(U V^T))
        val detUv = det3(
            u[0] * v[0] + u[1] * v[1] + u[2] * v[2],
            u[0] * v[3] + u[1] * v[4] + u[2] * v[5],
            u[0] * v[6] + u[1] * v[7] + u[2] * v[8],

            u[3] * v[0] + u[4] * v[1] + u[5] * v[2],
            u[3] * v[3] + u[4] * v[4] + u[5] * v[5],
            u[3] * v[6] + u[4] * v[7] + u[5] * v[8],

            u[6] * v[0] + u[7] * v[1] + u[8] * v[2],
            u[6] * v[3] + u[7] * v[4] + u[8] * v[5],
            u[6] * v[6] + u[7] * v[7] + u[8] * v[8],
        )
        val sign = if (detUv < 0f) -1f else 1f

        // 5) R = U S V^T
        val rot = FloatArray(9)
        val sv = floatArrayOf(1f, 1f, sign)
        // V^T 的第 k 列 = V 的第 k 行
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                var sum = 0f
                for (k in 0 until 3) {
                    // U[r][k] * S[k] * (V^T)[k][c] = U[r][k] * S[k] * V[c][k]
                    sum += u[r * 3 + k] * sv[k] * v[c * 3 + k]
                }
                rot[r * 3 + c] = sum
            }
        }

        // 6) s = trace(D S) / varSrc
        val traceDs = d[0] * sv[0] + d[1] * sv[1] + d[2] * sv[2]
        val scale = traceDs / varSrc
        if (!scale.isFinite() || scale <= 0f) return null

        // 7) t = mu_t - s R mu_s
        val tr = FloatArray(3)
        for (r in 0 until 3) {
            val rm = rot[r * 3] * msx + rot[r * 3 + 1] * msy + rot[r * 3 + 2] * msz
            val mt = when (r) { 0 -> mtx; 1 -> mty; else -> mtz }
            tr[r] = mt - scale * rm
        }

        // 残差
        val out = FloatArray(3)
        var sumSq = 0.0
        val t0 = Transform(scale, rot, tr, 0f)
        for (i in 0 until n) {
            t0.apply(src[i * 3], src[i * 3 + 1], src[i * 3 + 2], out)
            val dx = out[0] - dst[i * 3]
            val dy = out[1] - dst[i * 3 + 1]
            val dz = out[2] - dst[i * 3 + 2]
            sumSq += (dx * dx + dy * dy + dz * dz).toDouble()
        }
        val rms = sqrt(sumSq / n).toFloat()
        return Transform(scale, rot, tr, rms)
    }

    // ---- 3x3 SVD（通过 A^T A 的特征分解）----

    private data class Svd(val u: FloatArray, val s: FloatArray, val v: FloatArray)

    /**
     * 3x3 SVD。返回 U(9, 行主序)、奇异值(3，降序)、V(9, 行主序)。
     * A = U diag(s) V^T
     */
    private fun svd3x3(r0: FloatArray, r1: FloatArray, r2: FloatArray): Svd? {
        // 同时对 A^T A 和 A A^T 做特征分解：
        //   A^T A = V D^2 V^T   → V 与奇异值
        //   A A^T = U D^2 U^T   → U
        // 两条路径都用同一个稳定的 Jacobi，避免「U = A V S^-1」在接近奇异时的数值不稳。
        val ata = FloatArray(9)
        for (i in 0 until 3) {
            for (j in 0 until 3) {
                ata[i * 3 + j] = r0[i] * r0[j] + r1[i] * r1[j] + r2[i] * r2[j]
            }
        }
        val aat = FloatArray(9)
        val rows = arrayOf(r0, r1, r2)
        for (i in 0 until 3) {
            for (j in 0 until 3) {
                aat[i * 3 + j] = rows[i][0] * rows[j][0] + rows[i][1] * rows[j][1] + rows[i][2] * rows[j][2]
            }
        }

        val eigV = jacobiEigen(ata) ?: return null
        val eigU = jacobiEigen(aat) ?: return null

        // V：按特征值降序排列的列向量
        val orderV = (0 until 3).sortedByDescending { eigV.values[it] }
        val sv = FloatArray(3) { sqrt(maxOf(0f, eigV.values[orderV[it]])) }
        val V = FloatArray(9)
        for (c in 0 until 3) {
            for (r in 0 until 3) {
                V[r * 3 + c] = eigV.vectors[r * 3 + orderV[c]]
            }
        }

        // U：同样降序
        val orderU = (0 until 3).sortedByDescending { eigU.values[it] }
        val U = FloatArray(9)
        for (c in 0 until 3) {
            for (r in 0 until 3) {
                U[r * 3 + c] = eigU.vectors[r * 3 + orderU[c]]
            }
        }

        // 符号一致性：SVD 要求 A = U S V^T，但特征分解给出 ±1 的不定性。
        // 用「U 的第 c 列 与 A·(V 的第 c 列) 同向」来定符号。
        for (c in 0 until 3) {
            if (sv[c] < 1e-9f) continue
            // av = A * V[:, c]
            val vx = V[0 * 3 + c]; val vy = V[1 * 3 + c]; val vz = V[2 * 3 + c]
            val av0 = r0[0] * vx + r0[1] * vy + r0[2] * vz
            val av1 = r1[0] * vx + r1[1] * vy + r1[2] * vz
            val av2 = r2[0] * vx + r2[1] * vy + r2[2] * vz
            val ux = U[0 * 3 + c]; val uy = U[1 * 3 + c]; val uz = U[2 * 3 + c]
            if (ux * av0 + uy * av1 + uz * av2 < 0f) {
                U[0 * 3 + c] = -ux; U[1 * 3 + c] = -uy; U[2 * 3 + c] = -uz
            }
        }

        return Svd(U, sv, V)
    }

    private data class Eigen(val values: FloatArray, val vectors: FloatArray)

    /** 对称 3x3 的 Jacobi 特征分解。vectors 按列存。 */
    private fun jacobiEigen(input: FloatArray): Eigen? {
        val a = input.copyOf()
        val v = floatArrayOf(1f,0f,0f, 0f,1f,0f, 0f,0f,1f)

        for (sweep in 0 until 24) {
            var off = 0f
            for (p in 0 until 3) for (q in p + 1 until 3) off += a[p * 3 + q] * a[p * 3 + q]
            if (off < 1e-14f) break

            for (p in 0 until 3) {
                for (q in p + 1 until 3) {
                    val apq = a[p * 3 + q]
                    if (abs(apq) < 1e-18f) continue
                    val app = a[p * 3 + p]
                    val aqq = a[q * 3 + q]
                    val theta = 0.5f * (aqq - app) / apq
                    val t = (if (theta >= 0f) 1f else -1f) /
                        (abs(theta) + sqrt(theta * theta + 1f))
                    val c = 1f / sqrt(t * t + 1f)
                    val s = t * c

                    // A = J^T A J
                    for (k in 0 until 3) {
                        val akp = a[k * 3 + p]
                        val akq = a[k * 3 + q]
                        a[k * 3 + p] = c * akp - s * akq
                        a[k * 3 + q] = s * akp + c * akq
                    }
                    for (k in 0 until 3) {
                        val apk = a[p * 3 + k]
                        val aqk = a[q * 3 + k]
                        a[p * 3 + k] = c * apk - s * aqk
                        a[q * 3 + k] = s * apk + c * aqk
                    }
                    // V = V J
                    for (k in 0 until 3) {
                        val vkp = v[k * 3 + p]
                        val vkq = v[k * 3 + q]
                        v[k * 3 + p] = c * vkp - s * vkq
                        v[k * 3 + q] = s * vkp + c * vkq
                    }
                }
            }
        }

        return Eigen(floatArrayOf(a[0], a[4], a[8]), v)
    }

    private fun det3(
        m00: Float, m01: Float, m02: Float,
        m10: Float, m11: Float, m12: Float,
        m20: Float, m21: Float, m22: Float,
    ): Float = m00 * (m11 * m22 - m12 * m21) -
        m01 * (m10 * m22 - m12 * m20) +
        m02 * (m10 * m21 - m11 * m20)
}