package com.zhongguan.imageto3d.camera

import android.content.Context
import android.net.Uri
import android.util.Log
import com.zhongguan.imageto3d.BuildConfig
import java.io.File
import java.io.FileOutputStream

/**
 * 把 Photo Picker / 相册返回的临时授权 URI 立即**拷贝**到应用私有目录。
 *
 * 为什么必须拷贝而不是记住 URI：
 * Photo Picker 授予的是**进程级、非持久**的读权限，且 release 后可能被回收。
 * 实测在 realme/Android 17 上，把 URI 存成 String 经导航传递后再打开会抛
 * "无法打开图片流"。直接拷贝是唯一不依赖授权生命周期时序的做法，
 * 也符合"原图不出设备"的约束（只写到 app-private，不外传）。
 */
object PickedMediaStore {

    private const val DIR = "picked"
    private const val TAG = "ImageTo3D"

    class CopyException(message: String) : Exception(message)

    /** 返回 app 私有目录中的稳定文件绝对路径。 */
    fun importToPrivate(context: Context, source: Uri): String {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        pruneOld(dir, keep = 10)

        val target = File(dir, "picked_${System.currentTimeMillis()}.img")
        try {
            context.contentResolver.openInputStream(source)?.use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output, 64 * 1024) }
            } ?: throw CopyException("无法打开图片流：$source")
        } catch (e: SecurityException) {
            target.delete()
            throw CopyException("没有读取该图片的权限：${e.message}")
        } catch (e: Exception) {
            target.delete()
            throw CopyException("图片拷贝失败：${e.message}")
        }

        if (target.length() == 0L) {
            target.delete()
            throw CopyException("图片内容为空")
        }
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "imported picked image -> ${target.name} (${target.length()} B)")
        }
        // 返回绝对路径而非 Uri：
        // 经 Uri 中转时 scheme 判断在多处引入歧义（content:// 需授权、file:// 易被误判），
        // 直接用 File 路径最可靠，且该路径只在进程内消费、不外传。
        return target.absolutePath
    }

    private fun pruneOld(dir: File, keep: Int) {
        dir.listFiles()
            ?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(keep)
            ?.forEach { runCatching { it.delete() } }
    }

    /** 清理所有临时导入（退出/清缓存时调用）。 */
    fun clear(context: Context) {
        runCatching { File(context.filesDir, DIR).deleteRecursively() }
    }
}
