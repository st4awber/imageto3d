package com.zhongguan.imageto3d.camera

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 拍照输出落盘。
 *
 * 目标目录：getExternalFilesDir("camera/")，与 res/xml/file_paths.xml 的
 * <external-files-path name="camera" path="camera/" /> 对应。
 * 走 FileProvider 授予 CameraX 一次性写权限，不申请存储权限。
 */
object PhotoFileStore {

    private const val DIR = "camera"
    private const val AUTHORITY_SUFFIX = ".fileprovider"

    fun createCaptureTarget(context: Context): CaptureTarget {
        val dir = File(context.getExternalFilesDir(null), DIR).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "IMG_${stamp}.jpg")
        val uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
        return CaptureTarget(uri = uri, file = file)
    }

    /** 清理过期照片，避免 external files 无界增长。 */
    fun pruneOldCaptures(context: Context, keep: Int = 20) {
        val dir = File(context.getExternalFilesDir(null), DIR)
        val files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(keep).forEach { runCatching { it.delete() } }
    }

    fun deleteQuietly(uri: Uri, context: Context) {
        runCatching {
            val file = File(uri.path ?: return)
            if (file.exists()) file.delete()
        }
    }
}

data class CaptureTarget(val uri: Uri, val file: File)
