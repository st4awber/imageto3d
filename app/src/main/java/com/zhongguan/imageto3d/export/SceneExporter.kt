package com.zhongguan.imageto3d.export

import android.content.Context
import android.util.Log
import com.zhongguan.imageto3d.inference.Scene3D
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 导出唯一入口：根据场景类型自动选格式。
 *
 *  - `Scene3D.Points` → PLY（场景模式）
 *  - `Scene3D.Mesh`   → GLB（模型模式，内嵌 PNG 纹理）
 *
 * 文件名带时间戳，避免覆盖。
 */
class SceneExporter(private val context: Context) {

    private val mediaStore = MediaStoreExporter(context)
    private val history = ExportHistory(context)

    /** 该场景将导出的格式。 */
    fun formatFor(scene: Scene3D): ExportFormat = when (scene) {
        is Scene3D.Mesh -> ExportFormat.GLB
        is Scene3D.Points -> ExportFormat.PLY
    }

    suspend fun export(scene: Scene3D): ExportOutcome = withContext(Dispatchers.IO) {
        val format = formatFor(scene)
        val fileName = mediaStore.buildFileName(format)

        val outcome = mediaStore.save(format, fileName) { os ->
            when (scene) {
                is Scene3D.Points -> PlyWriter.write(os, scene.data)
                is Scene3D.Mesh -> GlbWriter.write(os, scene.data, scene.data.texture)
            }
        }

        if (outcome is ExportOutcome.Saved) {
            Log.i(
                TAG,
                "exported " + format.extension + " " + outcome.bytes + "B -> " + outcome.displayPath,
            )
            // 记录历史；写失败不影响导出结果本身
            runCatching {
                history.add(
                    ExportRecord(
                        displayPath = outcome.displayPath,
                        bytes = outcome.bytes,
                        format = format.extension.uppercase(),
                        timestamp = System.currentTimeMillis(),
                        mode = when (scene) {
                            is Scene3D.Mesh -> "模型"
                            is Scene3D.Points -> "场景"
                        },
                    ),
                )
            }
        }
        outcome
    }

    private companion object {
        const val TAG = "ImageTo3D"
    }
}
