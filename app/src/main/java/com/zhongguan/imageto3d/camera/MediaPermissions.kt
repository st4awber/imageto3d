package com.zhongguan.imageto3d.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * 权限策略（对应 DECISIONS.md D-07）：
 *  - 拍照：CAMERA（CameraX 必需）
 *  - 选图：Photo Picker，零权限
 *  - 直接读相册（"最近照片"条）：33+ 用 READ_MEDIA_IMAGES，26–32 用 READ_EXTERNAL_STORAGE
 */
object MediaPermissions {

    val CAMERA: String = Manifest.permission.CAMERA

    /** 直接查询 MediaStore 所需的读权限；33+ 使用细分媒体权限，避免申请全盘存储权限。 */
    fun readImagesPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun hasReadImages(context: Context): Boolean = has(context, readImagesPermission())
}
