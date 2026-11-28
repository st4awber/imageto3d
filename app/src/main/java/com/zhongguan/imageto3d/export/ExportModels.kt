package com.zhongguan.imageto3d.export

import android.net.Uri

/** 导出格式。 */
enum class ExportFormat(val extension: String, val mimeType: String) {
    /** 场景模式：点云。 */
    PLY("ply", "application/octet-stream"),

    /** 模型模式：带纹理网格。 */
    GLB("glb", "model/gltf-binary"),
}

/** 导出结果。 */
sealed interface ExportOutcome {
    data class Saved(
        val uri: Uri,
        /** 给用户看的可读路径，如 "Download/ImageTo3D/xxx.ply"。 */
        val displayPath: String,
        val bytes: Long,
        val format: ExportFormat,
    ) : ExportOutcome

    data class Failure(val reason: String, val cause: Throwable? = null) : ExportOutcome
}
