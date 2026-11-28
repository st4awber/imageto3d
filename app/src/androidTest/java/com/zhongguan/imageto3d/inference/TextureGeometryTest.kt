package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap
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
import kotlin.math.abs

/**
 * 纹理与网格几何的一致性验证。
 *
 * 背景：真机首轮渲染出现竖向条带撕裂，根因是「纹理用了原图宽高比，
 * 而网格按 letterbox 正方形建立」。本测试锁定该契约：
 * 纹理必须是正方形且与深度图同构，UV 才能正确采样。
 */
@RunWith(AndroidJUnit4::class)
class TextureGeometryTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    private fun stageImage(): File {
        val target = File(ctx.filesDir, "tex_test.jpg")
        testCtx.assets.open("real_test.jpg").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    @Test
    fun texture_is_square_and_matches_mesh() = runBlocking {
        val file = stageImage()
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            ?: error("解码失败")
        println("SOURCE=" + bitmap.width + "x" + bitmap.height)
        assertTrue("源图应为非正方形（验证 letterbox 生效）", bitmap.width != bitmap.height)

        val repo = ModelRepository(ctx)
        val engine = EngineRegistry.createFor(ctx, repo, repo.loadManifest())
        try {
            val result = engine.generate(GenerationRequest(sourceUri = Uri.fromFile(file))) { }
            assertTrue("应成功", result is GenerationResult.Success)
            val mesh = ((result as GenerationResult.Success).scene as Scene3D.Mesh).data

            println("MESH_VERTICES=" + mesh.vertexCount)
            val tex = mesh.texture ?: error("生产路径纹理不应为空")
            println("TEXTURE=" + tex.width + "x" + tex.height)

            assertEquals(
                "纹理必须是正方形（与深度图同构）",
                tex.width,
                tex.height,
            )

            // UV 必须覆盖 [0,1] 全区间，否则纹理会被裁切
            var uMin = 2f; var uMax = -1f; var vMin = 2f; var vMax = -1f
            var i = 0
            while (i < mesh.uvs.size) {
                val u = mesh.uvs[i]
                val v = mesh.uvs[i + 1]
                if (u < uMin) uMin = u
                if (u > uMax) uMax = u
                if (v < vMin) vMin = v
                if (v > vMax) vMax = v
                i += 2
            }
            println("UV u=$uMin..$uMax  v=$vMin..$vMax")
            assertTrue("U 应铺满 [0,1]", abs(uMin) < 1e-4f && abs(uMax - 1f) < 1e-4f)
            assertTrue("V 应铺满 [0,1]", abs(vMin) < 1e-4f && abs(vMax - 1f) < 1e-4f)

            // 几何宽高比必须与纹理一致（都是正方形）
            var maxX = 0f; var maxY = 0f
            var j = 0
            while (j < mesh.positions.size) {
                maxX = maxOf(maxX, abs(mesh.positions[j]))
                maxY = maxOf(maxY, abs(mesh.positions[j + 1]))
                j += 3
            }
            val geoAspect = maxX / maxY
            val texAspect = tex.width.toFloat() / tex.height
            println("GEO_ASPECT=$geoAspect  TEX_ASPECT=$texAspect")
            assertEquals("几何宽高比应与纹理一致", texAspect, geoAspect, 0.01f)
        } finally {
            engine.release()
        }
    }
}
