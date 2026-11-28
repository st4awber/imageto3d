package com.zhongguan.imageto3d.modeldownload

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * org.json 在本地 JVM 单测中未实现，因此清单解析必须在这里验证。
 * 运行：gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class ManifestParseTest {

    @Test
    fun parses_bundled_model_config() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val json = ctx.assets.open("model_config.json").bufferedReader().use { it.readText() }

        val manifests = ModelManifest.parse(json)
        assertEquals(1, manifests.size)

        val m = manifests.first()
        assertEquals("depth-anything-v2-small", m.id)
        assertEquals(EngineKind.ORT, m.engine)
        assertEquals(518, m.inputSize)
        assertEquals("imagenet", m.normalize)
        assertEquals("INVERSE_DEPTH", m.outputKind)

        val f = m.files.first()
        assertEquals("model.onnx", f.name)
        assertEquals(99_060_839L, f.sizeBytes)
        assertEquals(64, f.sha256.length)
        assertTrue("sha256 must be lowercase hex", f.sha256.all { it in "0123456789abcdef" })
        assertEquals(m.totalBytes, m.files.sumOf { it.sizeBytes })
    }

    @Test
    fun bundled_manifest_passes_validator() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val json = ctx.assets.open("model_config.json").bufferedReader().use { it.readText() }
        ModelManifest.parse(json).forEach(ManifestValidator::validate)
    }
}
