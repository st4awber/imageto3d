package com.zhongguan.imageto3d.inference

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 焦距解析：把「相机内参 / EXIF / 估算」统一换算成**像素焦距**。
 *
 * 关键约束：focalPx 必须与**图片实际解码分辨率**同一坐标系。
 * 相机内参是相对传感器 active array 的，需要按解码尺寸等比缩放。
 *
 * 纯数学部分（[fromExif35mm] / [scaleIntrinsics] / [estimate]）不依赖 Android，
 * 可在 JVM 单测中直接验证；只有 [resolve] 需要 Context。
 */
object FocalLengthResolver {

    /**
     * 第 2 级：由 EXIF 的 35mm 等效焦距换算。
     *
     * 全画幅感光面宽度为 36mm，对应整个画面宽度：
     *   focalPx = focalLength35mm / 36 * imageWidth
     *
     * 只接受合理区间（35mm 等效 8–300mm），否则返回 null 进入下一级。
     */
    fun fromExif35mm(focalLength35mm: Float?, imageWidth: Int): Float? {
        val f35 = focalLength35mm ?: return null
        if (!f35.isFinite() || f35 < 8f || f35 > 300f) return null
        if (imageWidth <= 0) return null
        val px = f35 / ProjectionConstants.FULL_FRAME_WIDTH_MM * imageWidth
        return px.takeIf { it.isFinite() && it > 0f }
    }

    /**
     * 第 1 级：相机内参缩放。
     *
     * LENS_INTRINSIC_CALIBRATION 给出 [fx, fy, cx, cy, skew]，
     * 坐标系是 SENSOR_INFO_ACTIVE_ARRAY_SIZE（传感器像素）。
     * 解码尺寸可能远小于传感器分辨率，必须等比缩放。
     *
     * @param activeArrayWidth 传感器有效区域宽度（像素）
     * @param imageWidth 实际解码宽度（像素）
     */
    fun scaleIntrinsics(
        calibration: FloatArray?,
        activeArrayWidth: Int,
        imageWidth: Int,
    ): Float? {
        if (calibration == null || calibration.size < 2) return null
        if (activeArrayWidth <= 0 || imageWidth <= 0) return null
        val fx = calibration[0]
        if (!fx.isFinite() || fx <= 0f) return null
        val scale = imageWidth.toFloat() / activeArrayWidth.toFloat()
        val px = fx * scale
        return px.takeIf { it.isFinite() && it > 0f }
    }

    /** 第 3 级：估算。竖向/横向取长边乘系数。 */
    fun estimate(imageWidth: Int, imageHeight: Int): Float {
        val longEdge = maxOf(imageWidth, imageHeight).coerceAtLeast(1)
        return longEdge * ProjectionConstants.ESTIMATED_FOCAL_RATIO
    }

    /**
     * 完整解析链：相机内参 → EXIF 35mm → 估算。
     * 任何一级拿到合理值就返回，并记录来源便于排障。
     */
    data class Result(val focalPx: Float, val source: String)

    suspend fun resolve(
        context: Context,
        uri: Uri,
        imageWidth: Int,
        imageHeight: Int,
        cameraId: String? = null,
    ): Result = withContext(Dispatchers.IO) {
        // 1) 相机内参
        val fromCamera = runCatching {
            readCameraIntrinsics(context, cameraId, imageWidth)
        }.getOrNull()
        if (fromCamera != null) return@withContext Result(fromCamera, "camera-intrinsics")

        // 2) EXIF 35mm 等效
        val fromExif = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                // 该属性以有理数存储，getAttributeDouble 是唯一可靠读法；
                // 缺失时返回 NaN。
                val f35 = exif.getAttributeDouble(
                    ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                    Double.NaN,
                )
                if (f35.isNaN()) null else fromExif35mm(f35.toFloat(), imageWidth)
            }
        }.getOrNull()
        if (fromExif != null) return@withContext Result(fromExif, "exif-35mm")

        // 3) 估算
        Result(estimate(imageWidth, imageHeight), "estimated")
    }

    private fun readCameraIntrinsics(
        context: Context,
        cameraId: String?,
        imageWidth: Int,
    ): Float? {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        val ids = cameraId?.let { arrayOf(it) } ?: manager.cameraIdList
        for (id in ids) {
            val chars = manager.getCameraCharacteristics(id)
            // 只取后置主摄（LENS_FACING_BACK）
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

            val calib = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
            val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val activeW = active?.width() ?: 0
            val scaled = scaleIntrinsics(calib, activeW, imageWidth)
            if (scaled != null) return scaled
        }
        return null
    }
}
