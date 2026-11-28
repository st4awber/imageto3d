package com.zhongguan.imageto3d.inference

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 与 Python 交叉验证的数值出口。
 *
 * 打印固定精度的指标，便于与 tools/s2_crosscheck.py 的 JSON 逐项比对，
 * 差异 > 5% 视为失败（见 docs/STAGE5.md）。
 */
class GeometryCrossCheckTest {

    private fun radialDepth(size: Int = 64): DepthMap {
        val v = FloatArray(size * size)
        val c = (size - 1) / 2f
        for (y in 0 until size) {
            for (x in 0 until size) {
                val dx = (x - c) / c
                val dy = (y - c) / c
                val r = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtMost(1f)
                v[y * size + x] = (1f - r) * 100f
            }
        }
        return DepthMap(v, size, size)
    }

    @Test
    fun emit_metrics_for_python_comparison() {
        val depth = radialDepth(64)
        val projector = PinholeProjector.create(64, 64, null)
        val g = PointCloudCore.buildGeometry(
            depth,
            projector,
            PointCloudCore.Options(targetWidth = 64, bakeLighting = false, edgeCullThreshold = 0f),
        )
        val s = g.stats
        // 机器可读格式，供脚本解析
        println("CROSSCHECK points=" + s.pointCount)
        println("CROSSCHECK z_span=" + s.zSpan)
        println("CROSSCHECK z_min=" + s.zMin)
        println("CROSSCHECK z_max=" + s.zMax)
        println("CROSSCHECK near_x=" + s.nearXSpan)
        println("CROSSCHECK far_x=" + s.farXSpan)
        println("CROSSCHECK width_ratio=" + s.widthRatio)

        assertTrue("点数应为 4096", s.pointCount == 4096)
        assertTrue("z 跨度应为 3.0", kotlin.math.abs(s.zSpan - 3f) < 0.01f)
    }
}
