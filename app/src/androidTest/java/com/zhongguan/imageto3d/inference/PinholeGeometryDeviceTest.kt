package com.zhongguan.imageto3d.inference

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 针孔几何的真机端到端验证（S2 验收）。
 *
 * 用真实照片跑完整链路，打印 Z 跨度与透视展宽比，
 * 并同时验证浮雕回滚路径仍可工作。
 */
@RunWith(AndroidJUnit4::class)
class PinholeGeometryDeviceTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    private fun stageImage(): File {
        val target = File(ctx.filesDir, "pinhole_test.jpg")
        testCtx.assets.open("real_test.jpg").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    @Test
    fun pinhole_geometry_meets_acceptance() = runBlocking {
        val file = stageImage()
        val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: error("解码失败")
        println("SOURCE=" + bitmap.width + "x" + bitmap.height)

        val repo = ModelRepository(ctx)
        val engine = EngineRegistry.createFor(ctx, repo, repo.loadManifest()) as OrtDepthEngine
        try {
            GeometryConfig.active = GeometryBackend.PINHOLE
            val t0 = System.currentTimeMillis()
            val result = engine.generate(
                GenerationRequest(sourceUri = Uri.fromFile(file), mode = GenerationMode.SCENE),
            ) { }
            val wall = System.currentTimeMillis() - t0

            assertTrue("生成应成功，实际 " + result, result is GenerationResult.Success)
            val scene = (result as GenerationResult.Success).scene
            assertTrue("场景模式应产出点云，实际 " + scene::class.simpleName, scene is Scene3D.Points)
            val cloud = (scene as Scene3D.Points).data
            val st = engine.lastBuildStats ?: error("缺少几何统计")

            println("PINHOLE points=" + cloud.pointCount)
            println("PINHOLE zSpan=" + st.zSpan)
            println("PINHOLE zMin=" + st.zMin + " zMax=" + st.zMax)
            println("PINHOLE widthRatio=" + st.widthRatio)
            println("PINHOLE nearX=" + st.nearXSpan + " farX=" + st.farXSpan)
            println("PINHOLE buildMs_cold=" + st.elapsedMs + " wallMs=" + wall)
            println("PINHOLE inferMs=" + result.stats.inferenceMs)

            // 建网耗时：首次含类加载/JIT，测稳态（再跑一次）
            val warm = engine.generate(
                GenerationRequest(sourceUri = Uri.fromFile(file), mode = GenerationMode.SCENE),
            ) { }
            val stWarm = engine.lastBuildStats!!
            println("PINHOLE buildMs_warm=" + stWarm.elapsedMs)

            assertTrue("Z 跨度应 > 2.0，实际 " + st.zSpan, st.zSpan > 2.0f)
            assertTrue("展宽比应 > 2.0，实际 " + st.widthRatio, st.widthRatio > 2.0f)
            // 用稳态值判定：冷启动含类加载，不代表生产路径
            assertTrue("稳态建网耗时应 < 400ms，实际 " + stWarm.elapsedMs, stWarm.elapsedMs < 400)
            assertTrue("点数应 > 10 万，实际 " + cloud.pointCount, cloud.pointCount > 100_000)
        } finally {
            engine.release()
        }
    }

    @Test
    fun relief_rollback_still_works() = runBlocking {
        val file = stageImage()
        val repo = ModelRepository(ctx)
        val engine = EngineRegistry.createFor(ctx, repo, repo.loadManifest()) as OrtDepthEngine
        try {
            GeometryConfig.active = GeometryBackend.RELIEF
            val result = engine.generate(
                GenerationRequest(sourceUri = Uri.fromFile(file), outputTarget = OutputTarget.MESH),
            ) { }
            assertTrue("浮雕回滚路径应成功，实际 " + result, result is GenerationResult.Success)
            val mesh = ((result as GenerationResult.Success).scene as Scene3D.Mesh).data
            println("RELIEF vertices=" + mesh.vertexCount + " triangles=" + mesh.triangleCount)
            assertTrue("浮雕应有顶点", mesh.vertexCount > 10_000)

            // 对比：浮雕的 z 跨度应远小于针孔
            var zMin = Float.MAX_VALUE
            var zMax = -Float.MAX_VALUE
            var i = 2
            while (i < mesh.positions.size) {
                val z = mesh.positions[i]
                if (z < zMin) zMin = z
                if (z > zMax) zMax = z
                i += 3
            }
            println("RELIEF zSpan=" + (zMax - zMin))
            assertTrue("浮雕 z 跨度应明显小于 2.0", (zMax - zMin) < 2.0f)
        } finally {
            GeometryConfig.active = GeometryBackend.PINHOLE
            engine.release()
        }
    }
}
