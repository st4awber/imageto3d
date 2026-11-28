package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 图像预处理：letterbox 到网络输入尺寸，输出 NCHW float32。
 *
 * 契约来自阶段 2 的实测（见 docs/RESEARCH_NOTES.md 与 STAGE2.md）：
 *  - 输入 (1,3,S,S) float32，范围 [0,1]
 *  - 图内无归一化，但 ImageNet 归一化实测效果几乎相同（相关性 0.458 vs 0.455）
 * 因此按 manifest.normalize 驱动，可切换。
 */
object PreProcessor {

    class Result(
        val data: FloatArray,
        val size: Int,
        /** letterbox 后的缩放比例与偏移，用于反算纹理坐标。 */
        val scale: Float,
        val offsetX: Int,
        val offsetY: Int,
        val sourceWidth: Int,
        val sourceHeight: Int,
    )

    private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * @param normalize "imagenet" 或 "none"
     */
    fun process(source: Bitmap, size: Int, normalize: String = "imagenet"): Result {
        val scale = minOf(size.toFloat() / source.width, size.toFloat() / source.height)
        val drawW = (source.width * scale).toInt().coerceAtLeast(1)
        val drawH = (source.height * scale).toInt().coerceAtLeast(1)
        val offX = (size - drawW) / 2
        val offY = (size - drawH) / 2

        val scaled = Bitmap.createScaledBitmap(source, drawW, drawH, true)
        val canvas = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(canvas).apply {
            // letterbox 边缘补中性灰（0.5），避免纯黑边影响深度估计
            drawColor(android.graphics.Color.rgb(127, 127, 127))
            drawBitmap(scaled, offX.toFloat(), offY.toFloat(), null)
        }
        if (scaled !== source) scaled.recycle()

        val pixels = IntArray(size * size)
        canvas.getPixels(pixels, 0, size, 0, 0, size, size)
        canvas.recycle()

        val planeSize = size * size
        val out = FloatArray(3 * planeSize)
        val useNorm = normalize.equals("imagenet", ignoreCase = true)
        val reciprocal = 1f / 255f

        for (i in pixels.indices) {
            val p = pixels[i]
            var r = ((p shr 16) and 0xFF) * reciprocal
            var g = ((p shr 8) and 0xFF) * reciprocal
            var b = (p and 0xFF) * reciprocal
            if (useNorm) {
                r = (r - IMAGENET_MEAN[0]) / IMAGENET_STD[0]
                g = (g - IMAGENET_MEAN[1]) / IMAGENET_STD[1]
                b = (b - IMAGENET_MEAN[2]) / IMAGENET_STD[2]
            }
            out[i] = r
            out[planeSize + i] = g
            out[2 * planeSize + i] = b
        }

        return Result(
            data = out,
            size = size,
            scale = scale,
            offsetX = offX,
            offsetY = offY,
            sourceWidth = source.width,
            sourceHeight = source.height,
        )
    }
}
