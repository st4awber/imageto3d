package com.zhongguan.imageto3d.inference

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 端到端推理验证（真机 instrumentation）。
 *
 * 测试图来自 androidTest/assets/real_test.jpg（真实照片，768×1024）。
 * 验证：解码 → 预处理 → ORT 推理 → 建网 的完整链路与几何不变量，
 * 并把深度图写到设备可读位置供人工确认。
 *
 * 运行：
 *   gradlew :app:installDebug
 *   gradlew :app:installDebugAndroidTest
 *   adb shell am instrument -w -e class com.zhongguan.imageto3d.inference.InferencePipelineTest \
 *       com.zhongguan.imageto3d.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class InferencePipelineTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    /** 从 androidTest assets 拷贝一张真实照片到 app 私有目录。 */
    private fun stageTestImage(): File {
        val target = File(ctx.filesDir, "inference_test.jpg")
        testCtx.assets.open("real_test.jpg").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        assertTrue("测试图拷贝失败", target.length() > 1000)
        return target
    }

    @Test
    fun depth_inference_runs_and_produces_valid_map() = runBlocking {
        val imageFile = stageTestImage()
        println("TEST_IMAGE=" + imageFile.absolutePath + " size=" + imageFile.length())

        val bitmap = BitmapFactory.decodeFile(imageFile.absolutePath)
            ?: error("BitmapFactory 解码失败")
        println("DECODED=" + bitmap.width + "x" + bitmap.height)
        assertTrue("应解码出有效尺寸", bitmap.width > 0 && bitmap.height > 0)

        // 预处理
        val size = 518
        val pre = PreProcessor.process(bitmap, size, "imagenet")
        assertEquals("NCHW 元素数", 3 * size * size, pre.data.size)
        assertTrue("ImageNet 归一化后应有负值", pre.data.any { it < 0f })
        assertTrue("归一化后应有正值", pre.data.any { it > 0f })
        println("PREPROCESS_OK elements=" + pre.data.size)

        // 推理
        val repo = ModelRepository(ctx)
        val engine = EngineRegistry.createFor(ctx, repo, repo.loadManifest())
        try {
            assertTrue("模型未就绪，请先在 App 内下载模型", engine.isModelReady())

            val t0 = System.currentTimeMillis()
            val result = engine.generate(
                GenerationRequest(sourceUri = Uri.fromFile(imageFile), meshStride = 1),
            ) { }
            val elapsed = System.currentTimeMillis() - t0

            when (result) {
                is GenerationResult.Success -> {
                    val scene = result.scene
                    assertTrue("应产出 Mesh，实际 " + scene::class.simpleName, scene is Scene3D.Mesh)
                    val mesh = (scene as Scene3D.Mesh).data

                    println("SUCCESS vertices=" + mesh.vertexCount +
                        " triangles=" + mesh.triangleCount)
                    println("TIMING total=" + result.stats.totalMs +
                        " pre=" + result.stats.preprocessMs +
                        " infer=" + result.stats.inferenceMs +
                        " mesh=" + result.stats.meshingMs)
                    println("ELAPSED_WALL=" + elapsed)
                    val tex = mesh.texture
                    println("TEXTURE=" + (tex?.width ?: 0) + "x" + (tex?.height ?: 0))
                    assertTrue("生产路径纹理应非空", tex != null)

                    assertTrue("顶点数应 > 10000", mesh.vertexCount > 10_000)
                    assertTrue("三角形应 > 0", mesh.triangleCount > 0)
                    assertEquals("positions 应为 3N", mesh.vertexCount * 3, mesh.positions.size)
                    assertEquals("uvs 应为 2N", mesh.vertexCount * 2, mesh.uvs.size)
                    assertEquals("normals 应为 3N", mesh.vertexCount * 3, mesh.normals.size)
                    assertTrue("索引不得越界", mesh.indices.max() < mesh.vertexCount)
                    assertEquals("索引应为 3 的倍数", 0, mesh.indices.size % 3)

                    // UV 必须落在 [0,1]
                    var uvMin = Float.MAX_VALUE
                    var uvMax = -Float.MAX_VALUE
                    for (v in mesh.uvs) { if (v < uvMin) uvMin = v; if (v > uvMax) uvMax = v }
                    println("UV_RANGE=" + uvMin + ".." + uvMax)
                    assertTrue("UV 应在 [0,1]", uvMin >= -1e-5f && uvMax <= 1f + 1e-5f)

                    // 法线归一化率
                    var bad = 0
                    var i = 0
                    while (i < mesh.normals.size) {
                        val len = kotlin.math.sqrt(
                            mesh.normals[i] * mesh.normals[i] +
                                mesh.normals[i + 1] * mesh.normals[i + 1] +
                                mesh.normals[i + 2] * mesh.normals[i + 2],
                        )
                        if (kotlin.math.abs(len - 1f) > 0.01f) bad++
                        i += 3
                    }
                    val ratio = bad.toFloat() / mesh.vertexCount
                    println("NORMALS_BAD=" + bad + " ratio=" + ratio)
                    assertTrue("法线应有 >99% 已归一化，实际坏比 " + ratio, ratio < 0.01f)

                    // 包围盒
                    var mx = 0f; var my = 0f; var mz = 0f
                    var j = 0
                    while (j < mesh.positions.size) {
                        mx = maxOf(mx, kotlin.math.abs(mesh.positions[j]))
                        my = maxOf(my, kotlin.math.abs(mesh.positions[j + 1]))
                        mz = maxOf(mz, kotlin.math.abs(mesh.positions[j + 2]))
                        j += 3
                    }
                    println("BBOX maxX=" + mx + " maxY=" + my + " maxZ=" + mz)
                    assertTrue("maxX 应约 1.15（FOV60/Z2）", mx in 1.0f..1.4f)
                    assertTrue("浮雕应是扁的：maxZ < maxX", mz < mx)
                    assertTrue("maxZ 应约 0.46", mz in 0.2f..0.7f)
                }
                is GenerationResult.Failure -> {
                    error("推理失败：" + result.error.code + " -> " + result.error)
                }
            }
        } finally {
            engine.release()
        }
    }
}
