package com.zhongguan.imageto3d.export

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zhongguan.imageto3d.inference.GenerationMode
import com.zhongguan.imageto3d.inference.GenerationRequest
import com.zhongguan.imageto3d.inference.GenerationResult
import com.zhongguan.imageto3d.inference.Scene3D
import com.zhongguan.imageto3d.inference.SceneBuilder
import com.zhongguan.imageto3d.inference.SelectionHint
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import com.zhongguan.imageto3d.inference.OrtDepthEngine
import com.zhongguan.imageto3d.inference.EngineRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 真机端到端导出：生成 → 写 Downloads → 校验文件。
 *
 * 场景模式导出 PLY，模型模式导出 GLB，两条路径都验证。
 */
@RunWith(AndroidJUnit4::class)
class ExportDeviceTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    private fun stageImage(): File {
        val f = File(ctx.filesDir, "export_test.jpg")
        testCtx.assets.open("real_test.jpg").use { i ->
            f.outputStream().use { o -> i.copyTo(o) }
        }
        return f
    }

    @Test
    fun scene_mode_exports_ply() = runBlocking {
        val file = stageImage()
        val repo = ModelRepository(ctx)
        val engine = EngineRegistry.createFor(ctx, repo, repo.loadManifest()) as OrtDepthEngine
        try {
            val result = engine.generate(
                GenerationRequest(sourceUri = Uri.fromFile(file), mode = GenerationMode.SCENE),
            ) { }
            assertTrue("生成应成功", result is GenerationResult.Success)
            val scene = (result as GenerationResult.Success).scene
            assertTrue("场景模式应为点云", scene is Scene3D.Points)

            val exporter = SceneExporter(ctx)
            val outcome = exporter.export(scene)
            assertTrue("导出应成功，实际 " + outcome, outcome is ExportOutcome.Saved)
            val saved = outcome as ExportOutcome.Saved
            println("PLY_PATH=" + saved.displayPath)
            println("PLY_BYTES=" + saved.bytes)
            assertTrue("应导出为 PLY", saved.format == ExportFormat.PLY)
            assertTrue("文件名应含时间戳", saved.displayPath.contains("imageto3d_"))
            assertTrue("应有实际大小", saved.bytes > 100_000)
        } finally {
            engine.release()
        }
    }

    @Test
    fun model_mode_exports_glb() = runBlocking {
        val file = stageImage()
        val repo = ModelRepository(ctx)
        val engine = EngineRegistry.createFor(ctx, repo, repo.loadManifest()) as OrtDepthEngine
        try {
            val result = engine.generate(
                GenerationRequest(
                    sourceUri = Uri.fromFile(file),
                    mode = GenerationMode.MODEL,
                    selection = SelectionHint.fromNormalized(0.2f, 0.2f, 0.8f, 0.8f, 1000, 1000),
                ),
            ) { }
            assertTrue("生成应成功", result is GenerationResult.Success)
            val scene = (result as GenerationResult.Success).scene
            assertTrue("模型模式应为网格", scene is Scene3D.Mesh)
            val mesh = (scene as Scene3D.Mesh).data
            println("MESH_V=" + mesh.vertexCount + " TRI=" + mesh.triangleCount)
            assertTrue("纹理应非空（生产路径）", mesh.texture != null)

            val exporter = SceneExporter(ctx)
            val outcome = exporter.export(scene)
            assertTrue("导出应成功，实际 " + outcome, outcome is ExportOutcome.Saved)
            val saved = outcome as ExportOutcome.Saved
            println("GLB_PATH=" + saved.displayPath)
            println("GLB_BYTES=" + saved.bytes)
            assertTrue("应导出为 GLB", saved.format == ExportFormat.GLB)
            assertTrue("应有实际大小", saved.bytes > 100_000)

            // 校验 GLB 头部（读回文件）
            val bytes = readBack(saved.uri)
            assertTrue("应能读回文件", bytes.size > 20)
            val magic = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0)
            println("GLB_MAGIC=0x" + Integer.toHexString(magic))
            assertTrue("magic 必须是 glTF", magic == 0x46546C67)
        } finally {
            engine.release()
        }
    }

    private fun readBack(uri: Uri): ByteArray {
        return ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
    }
}
