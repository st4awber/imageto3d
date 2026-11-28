package com.zhongguan.imageto3d.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.zhongguan.imageto3d.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * 图片解码 + EXIF 方向校正 + 下采样。
 *
 * 全本地解码，不做任何网络访问。默认最大边 2048，兼顾后续推理与纹理上传。
 * 统一接受 [ImageSourceRef]：本地文件路径或 content:// URI。
 */
object ImageLoader {

    private const val DEFAULT_MAX_EDGE = 2048
    private const val TAG = "ImageTo3D"

    class DecodeException(message: String, cause: Throwable? = null) : IOException(message, cause)

    suspend fun decode(
        context: Context,
        path: String,
        maxEdge: Int = DEFAULT_MAX_EDGE,
    ): Bitmap = withContext(Dispatchers.IO) {
        val file = File(path)
        if (!file.exists()) throw DecodeException("文件不存在：$path")
        if (file.length() == 0L) throw DecodeException("文件为空：$path")
        decodeInternal({ file.inputStream() }, file.absolutePath, maxEdge)
    }

    suspend fun decode(
        context: Context,
        uri: Uri,
        maxEdge: Int = DEFAULT_MAX_EDGE,
    ): Bitmap = withContext(Dispatchers.IO) {
        decodeInternal({ context.contentResolver.openInputStream(uri) }, uri.toString(), maxEdge)
    }

    private fun decodeInternal(
        open: () -> InputStream?,
        label: String,
        maxEdge: Int,
    ): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // 注意：inJustDecodeBounds=true 时 decodeStream 正常返回 null（只填 bounds），
        // 不能把 null 当成"打开失败"。真正的失败判据是 bounds 未被填充。
        val opened = open()
        if (opened == null) throw DecodeException("无法打开图片流：$label")
        opened.use { BitmapFactory.decodeStream(it, null, bounds) }

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw DecodeException("图片尺寸无效：${bounds.outWidth}x${bounds.outHeight}")
        }

        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val decoded = open()?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw DecodeException("图片解码失败：$label")

        val orientation = runCatching {
            open()?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "decoded ${decoded.width}x${decoded.height} orientation=$orientation")
        }
        return applyExifOrientation(decoded, orientation)
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
        var sample = 1
        var longest = maxOf(width, height)
        while (longest / 2 >= maxEdge) {
            longest /= 2
            sample *= 2
        }
        return sample
    }

    private fun applyExifOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return source
        }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (rotated !== source) source.recycle()
        return rotated
    }
}
