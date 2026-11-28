package com.zhongguan.imageto3d.modeldownload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestValidatorTest {

    private fun manifest(
        url: String = "https://example.org/m.onnx",
        sha256: String = "a".repeat(64),
        sizeBytes: Long = 100L,
        totalBytes: Long = 100L,
    ) = ModelManifest(
        id = "test-model",
        version = "v1",
        displayName = "Test",
        license = "Apache-2.0",
        licenseUrl = "https://example.org",
        sourceRepo = "test/repo",
        engine = EngineKind.ORT,
        inputSize = 518,
        normalize = "imagenet",
        outputKind = "INVERSE_DEPTH",
        totalBytes = totalBytes,
        files = listOf(ModelFileEntry("m.onnx", url, sha256, sizeBytes)),
    )

    @Test
    fun valid_manifest_passes() {
        ManifestValidator.validate(manifest("https://cdn.example.org/m.onnx"))
    }

    @Test
    fun rejects_http_url() {
        val e = runCatching { ManifestValidator.validate(manifest(url = "http://cdn.example.org/m.onnx")) }
            .exceptionOrNull()
        assertTrue(e is IllegalArgumentException || e is ManifestValidator.InvalidManifest)
    }

    @Test
    fun rejects_placeholder_token() {
        val e = runCatching {
            ManifestValidator.validate(
                manifest(url = "https://MODEL_HOST/TODO_FILL_AFTER_UPLOAD/model.onnx"),
            )
        }.exceptionOrNull()
        assertTrue(e?.message?.contains("E_MANIFEST_PLACEHOLDER") == true)
    }

    @Test
    fun rejects_malformed_sha256() {
        val e = runCatching {
            ManifestValidator.validate(manifest(sha256 = "TODO_FILL"))
        }.exceptionOrNull()
        assertTrue(e?.message?.contains("E_MANIFEST_PLACEHOLDER") == true)
    }

    @Test
    fun rejects_zero_size() {
        val e = runCatching {
            ManifestValidator.validate(manifest(sizeBytes = 0L, totalBytes = 0L))
        }.exceptionOrNull()
        assertTrue(e?.message?.contains("E_MANIFEST_PLACEHOLDER") == true)
    }

    @Test
    fun rejects_total_size_mismatch() {
        val e = runCatching {
            ManifestValidator.validate(manifest(sizeBytes = 100L, totalBytes = 999L))
        }.exceptionOrNull()
        assertTrue(e?.message?.contains("E_MANIFEST_SIZE_MISMATCH") == true)
    }

    @Test
    fun rejects_blank_id() {
        val e = runCatching {
            ManifestValidator.validate(manifest().copy(id = ""))
        }.exceptionOrNull()
        assertTrue(e != null)
    }

    @Test
    fun rejects_name_with_path_separator() {
        val e = runCatching {
            ManifestValidator.validate(
                manifest().copy(
                    files = listOf(
                        ModelFileEntry("../evil.onnx", "https://x/e.onnx", "a".repeat(64), 10L),
                    ),
                    totalBytes = 10L,
                ),
            )
        }.exceptionOrNull()
        assertTrue(e?.message?.contains("路径分隔符") == true)
    }
}
