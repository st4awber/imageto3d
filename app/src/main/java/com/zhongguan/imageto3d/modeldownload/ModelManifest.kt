package com.zhongguan.imageto3d.modeldownload

import org.json.JSONObject

/** 单个权重文件条目。sha256 为小写十六进制。 */
data class ModelFileEntry(
    val name: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    /**
     * 是否为「主文件」（交给推理引擎加载的那个）。
     *
     * 有些模型是多文件：例如 DA3 是 .onnx（图结构，2 MB）
     * + .data（权重，142 MB）。引擎要加载的是 .onnx，
     * 靠 files.first() 取会有歧义（顺序依赖 JSON 写法），
     * 所以显式标出来。
     *
     * 缺省为 false；若整个清单一个都没标，取第一个（兼容旧清单）。
     */
    val primary: Boolean = false,
)

/** 推理引擎类型，决定阶段 3 使用哪个后端。 */
enum class EngineKind { ORT, MELANGE }

/** 模型清单。对应 assets/model_config.json。 */
data class ModelManifest(
    val id: String,
    val version: String,
    val displayName: String,
    val license: String,
    val licenseUrl: String,
    val sourceRepo: String,
    val engine: EngineKind,
    val inputSize: Int,
    val normalize: String,
    val outputKind: String,
    val totalBytes: Long,
    val files: List<ModelFileEntry>,
) {
    /** 版本化的落盘子目录，便于升级时并存与回滚。 */
    val relativeDir: String get() = "$id/$version"

    /** 交给推理引擎加载的主文件。优先用 primary 标记，没有则退回第一个。 */
    val primaryFile: ModelFileEntry
        get() = files.firstOrNull { it.primary } ?: files.first()

    companion object {
        fun parse(json: String): List<ModelManifest> {
            val root = JSONObject(json)
            val arr = root.getJSONArray("models")
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val filesArr = o.getJSONArray("files")
                val files = (0 until filesArr.length()).map { j ->
                    val f = filesArr.getJSONObject(j)
                    ModelFileEntry(
                        name = f.getString("name"),
                        url = f.getString("url"),
                        sha256 = f.getString("sha256").lowercase(),
                        sizeBytes = f.getLong("sizeBytes"),
                        primary = f.optBoolean("primary", false),
                    )
                }
                ModelManifest(
                    id = o.getString("id"),
                    version = o.getString("version"),
                    displayName = o.optString("displayName", o.getString("id")),
                    license = o.optString("license", "UNKNOWN"),
                    licenseUrl = o.optString("licenseUrl", ""),
                    sourceRepo = o.optString("sourceRepo", ""),
                    engine = EngineKind.valueOf(o.optString("engine", "ORT")),
                    inputSize = o.optInt("inputSize", 518),
                    normalize = o.optString("normalize", "imagenet"),
                    outputKind = o.optString("outputKind", "INVERSE_DEPTH"),
                    totalBytes = o.optLong("totalBytes", files.sumOf { it.sizeBytes }),
                    files = files,
                )
            }
        }
    }
}
