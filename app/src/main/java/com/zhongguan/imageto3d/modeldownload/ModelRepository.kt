package com.zhongguan.imageto3d.modeldownload

import android.content.Context
import com.zhongguan.imageto3d.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 模型资产的唯一入口：读取清单、定位目录、发起下载、清除缓存。
 *
 * 权重目录：context.getExternalFilesDir("models") —— app-specific external，
 * 卸载即清理，无需存储权限，adb 可直接 push 用于离线调试（DECISIONS.md D-05）。
 */
class ModelRepository(private val context: Context) {

    private val downloader = ResumableDownloader()
    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    /**
     * 解析并校验清单。
     *
     * 若构建时通过 -PmodelCdnBase 指定了 CDN，则把清单里的原始 URL
     * 替换为「CDN 基址 + 文件名」——这样发布换源只改构建参数，SHA256 不变。
     */
    suspend fun loadManifest(): ModelManifest = withContext(Dispatchers.IO) {
        val json = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
        val manifests = ModelManifest.parse(json)
        require(manifests.isNotEmpty()) { "model_config.json 中没有模型" }
        val m = manifests.first().let(::applyCdnOverride)
        ManifestValidator.validate(m)
        m
    }

    /** 列出全部模型（为 A/B 双后端预留）。 */
    suspend fun loadAllManifests(): List<ModelManifest> = withContext(Dispatchers.IO) {
        val json = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
        ModelManifest.parse(json).map(::applyCdnOverride).onEach(ManifestValidator::validate)
    }

    private fun applyCdnOverride(m: ModelManifest): ModelManifest {
        val base = BuildConfig.MODEL_CDN_BASE
        if (base.isBlank()) return m
        val normalized = if (base.endsWith("/")) base else "$base/"
        return m.copy(
            files = m.files.map { f ->
                f.copy(url = normalized + m.id + "/" + m.version + "/" + f.name)
            },
        )
    }

    fun modelsRoot(): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "models")

    fun modelDir(manifest: ModelManifest): File = File(modelsRoot(), manifest.relativeDir)

    /** 已落盘并校验通过的文件路径；调用前应确保已 Installed。 */
    fun fileFor(manifest: ModelManifest, name: String): File = File(modelDir(manifest), name)

    fun download(manifest: ModelManifest): Flow<DownloadState> = flow {
        val dir = modelDir(manifest)
        dir.mkdirs()
        downloader.download(manifest, dir).collect { s ->
            _state.value = s
            emit(s)
        }
    }.flowOn(Dispatchers.IO)

    fun cancel() = downloader.cancel()

    /** 复检：返回缺失或损坏的文件名。 */
    suspend fun verify(manifest: ModelManifest): List<String> =
        if (!modelDir(manifest).exists()) manifest.files.map { it.name }
        else downloader.verifyAll(manifest, modelDir(manifest))

    /** 当前占用字节数。 */
    suspend fun cachedBytes(): Long = withContext(Dispatchers.IO) {
        modelsRoot().walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun clearCache(): Boolean = withContext(Dispatchers.IO) {
        modelsRoot().deleteRecursively().also { _state.value = DownloadState.Idle }
    }

    private companion object {
        const val ASSET_NAME = "model_config.json"
    }
}
