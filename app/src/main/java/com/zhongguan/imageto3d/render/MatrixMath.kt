package com.zhongguan.imageto3d.render

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * 纯 Kotlin 的 4×4 矩阵运算（列主序，与 OpenGL 一致）。
 *
 * 刻意不依赖 android.opengl.Matrix：
 *  - 该类在 JVM 单测中未实现（"Method not mocked"），会让相机逻辑无法测试
 *  - 自己实现后，投影/视图矩阵的正确性可以被单元测试覆盖
 */
object MatrixMath {

    fun identity(out: FloatArray = FloatArray(16)): FloatArray {
        out.fill(0f)
        out[0] = 1f; out[5] = 1f; out[10] = 1f; out[15] = 1f
        return out
    }

    /** 透视投影。fovYDeg 为垂直视场角。 */
    fun perspective(
        out: FloatArray,
        fovYDeg: Float,
        aspect: Float,
        near: Float,
        far: Float,
    ): FloatArray {
        val f = 1f / tan(Math.toRadians(fovYDeg / 2.0)).toFloat()
        out.fill(0f)
        out[0] = f / aspect
        out[5] = f
        out[10] = (far + near) / (near - far)
        out[11] = -1f
        out[14] = (2f * far * near) / (near - far)
        return out
    }

    /** 视图矩阵（右手系 lookAt）。 */
    fun lookAt(
        out: FloatArray,
        eyeX: Float, eyeY: Float, eyeZ: Float,
        centerX: Float, centerY: Float, centerZ: Float,
        upX: Float, upY: Float, upZ: Float,
    ): FloatArray {
        // 前向量 = normalize(center - eye)
        var fx = centerX - eyeX
        var fy = centerY - eyeY
        var fz = centerZ - eyeZ
        var len = kotlin.math.sqrt(fx * fx + fy * fy + fz * fz)
        if (len < 1e-8f) { fx = 0f; fy = 0f; fz = -1f } else { fx /= len; fy /= len; fz /= len }

        // 右向量 = normalize(f × up)
        var sx = fy * upZ - fz * upY
        var sy = fz * upX - fx * upZ
        var sz = fx * upY - fy * upX
        len = kotlin.math.sqrt(sx * sx + sy * sy + sz * sz)
        if (len < 1e-8f) { sx = 1f; sy = 0f; sz = 0f } else { sx /= len; sy /= len; sz /= len }

        // 上向量 = s × f
        val ux = sy * fz - sz * fy
        val uy = sz * fx - sx * fz
        val uz = sx * fy - sy * fx

        out[0] = sx; out[4] = sy; out[8] = sz; out[12] = -(sx * eyeX + sy * eyeY + sz * eyeZ)
        out[1] = ux; out[5] = uy; out[9] = uz; out[13] = -(ux * eyeX + uy * eyeY + uz * eyeZ)
        out[2] = -fx; out[6] = -fy; out[10] = -fz; out[14] = (fx * eyeX + fy * eyeY + fz * eyeZ)
        out[3] = 0f; out[7] = 0f; out[11] = 0f; out[15] = 1f
        return out
    }

    /** out = a × b（列主序）。 */
    fun multiply(out: FloatArray, a: FloatArray, b: FloatArray): FloatArray {
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) {
                    sum += a[k * 4 + row] * b[col * 4 + k]
                }
                out[col * 4 + row] = sum
            }
        }
        return out
    }
}
