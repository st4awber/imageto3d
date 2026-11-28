package com.zhongguan.imageto3d.modeldownload

/**
 * 清单校验：拒绝占位值与非法字段。
 *
 * 设计意图（DECISIONS.md D-05）：占位清单必须显式失败，
 * 绝不能因为"看起来像配置"就静默跑通或静默跳过校验。
 */
object ManifestValidator {

    class InvalidManifest(message: String) : Exception(message)

    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    /** 占位标记：出现即判定为未回填的模板。 */
    private val PLACEHOLDERS = listOf("TODO", "PLACEHOLDER", "EXAMPLE.COM", "REPLACE_ME", "YOUR_")

    fun validate(manifest: ModelManifest) {
        require(manifest.id.isNotBlank()) { "模型 id 为空" }
        require(manifest.version.isNotBlank()) { "模型 version 为空" }
        require(manifest.files.isNotEmpty()) { "模型 ${manifest.id} 没有文件条目" }

        for (f in manifest.files) {
            require(f.name.isNotBlank()) { "${manifest.id}: 文件名为空" }
            require(!f.name.contains("/")) { "${manifest.id}: 文件名不能含路径分隔符: ${f.name}" }

            // 生产要求 https（防中间人替换权重）。
            // 唯一例外：本机回环 —— 用于开发期 adb reverse + 本地 HTTP 服务器验证模型，
            // 不经过网络，没有中间人风险。
            val isLoopback = f.url.startsWith("http://127.0.0.1:") ||
                f.url.startsWith("http://localhost:")
            require(f.url.startsWith("https://") || isLoopback) {
                "${manifest.id}/${f.name}: URL 必须为 https（仅允许 127.0.0.1/localhost 走 http），" +
                    "实际: ${f.url}"
            }
            val upperUrl = f.url.uppercase()
            PLACEHOLDERS.firstOrNull { upperUrl.contains(it) }?.let {
                throw InvalidManifest("E_MANIFEST_PLACEHOLDER: ${manifest.id}/${f.name} 的 URL 含占位标记 '$it'")
            }

            if (!SHA256_REGEX.matches(f.sha256)) {
                throw InvalidManifest(
                    "E_MANIFEST_PLACEHOLDER: ${manifest.id}/${f.name} 的 sha256 非合法值: ${f.sha256}",
                )
            }

            if (f.sizeBytes <= 0L) {
                throw InvalidManifest("E_MANIFEST_PLACEHOLDER: ${manifest.id}/${f.name} 的 sizeBytes 未回填")
            }
        }

        // 声明的总大小必须与文件之和一致，避免显示与校验对不上
        val sum = manifest.files.sumOf { it.sizeBytes }
        if (manifest.totalBytes != sum) {
            throw InvalidManifest(
                "E_MANIFEST_SIZE_MISMATCH: totalBytes=${manifest.totalBytes} 但文件之和=$sum",
            )
        }
    }
}
