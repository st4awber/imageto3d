package com.zhongguan.imageto3d.inference

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.zhongguan.imageto3d.BuildConfig
import java.io.File
import java.io.FileOutputStream

/**
 * 中间产物落盘，便于真机排障。
 *
 * 只写 app 私有缓存目录，遵循"原图不出设备"；
 * 深度图可视化后可 adb pull 出来肉眼确认几何是否合理，
 * 这是无网络、无可视化工具时最有效的验证手段。
 */
object DebugArtifacts {

    private const val TAG = "ImageTo3D"
    private const val DIR = "debug_artifacts"

    fun dir(context: Context): File =
        File(context.cacheDir, DIR).apply { mkdirs() }

    /** 把深度图渲染成灰度 PNG（1 = 近 = 白）。 */
    fun saveDepth(context: Context, depth: DepthMap, name: String = "depth.png"): File? {
        if (!BuildConfig.DEBUG) return null
        return runCatching {
            val out = IntArray(depth.width * depth.height)
            for (i in out.indices) {
                val v = (depth.normalized(i) * 255f).toInt().coerceIn(0, 255)
                out[i] = android.graphics.Color.rgb(v, v, v)
            }
            val bmp = Bitmap.createBitmap(depth.width, depth.height, Bitmap.Config.ARGB_8888)
            bmp.setPixels(out, 0, depth.width, 0, 0, depth.width, depth.height)
            val f = File(dir(context), name)
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            Log.d(TAG, "depth artifact -> ${f.absolutePath}")
            f
        }.getOrNull()
    }

    /** 网格统计落盘（JSON），便于对比不同参数的效果。 */
    fun saveMeshStats(
        context: Context,
        mesh: MeshData,
        stats: GenerationStats,
        name: String = "mesh.json",
    ): File? {
        if (!BuildConfig.DEBUG) return null
        return runCatching {
            val json = """
            {
              "vertexCount": ${mesh.vertexCount},
              "triangleCount": ${mesh.triangleCount},
              "estimatedBytes": ${mesh.estimatedBytes()},
              "textureWidth": ${mesh.texture?.width ?: 0},
              "textureHeight": ${mesh.texture?.height ?: 0},
              "totalMs": ${stats.totalMs},
              "preprocessMs": ${stats.preprocessMs},
              "inferenceMs": ${stats.inferenceMs},
              "postprocessMs": ${stats.postprocessMs},
              "meshingMs": ${stats.meshingMs}
            }
            """.trimIndent()
            val f = File(dir(context), name)
            f.writeText(json)
            Log.d(TAG, "mesh stats -> ${f.absolutePath}")
            f
        }.getOrNull()
    }

    fun clear(context: Context) {
        runCatching { dir(context).deleteRecursively() }
    }
}
