package com.zhongguan.imageto3d.inference

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zhongguan.imageto3d.modeldownload.ModelRepository
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** 诊断透视展宽：打印近/远各 10% 点的实际像素分布。 */
@RunWith(AndroidJUnit4::class)
class PerspectiveDiagnosticTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun dump_perspective_distribution() = runBlocking {
        val file = File(ctx.filesDir, "diag.jpg")
        testCtx.assets.open("real_test.jpg").use { i ->
            file.outputStream().use { o -> i.copyTo(o) }
        }
        val bmp = BitmapFactory.decodeFile(file.absolutePath)!!
        val repo = ModelRepository(ctx)
        val engine = EngineRegistry.createFor(ctx, repo, repo.loadManifest()) as OrtDepthEngine

        val result = engine.generate(
            GenerationRequest(sourceUri = Uri.fromFile(file), mode = GenerationMode.SCENE),
        ) { }
        val cloud = ((result as GenerationResult.Success).scene as Scene3D.Points).data
        val st = engine.lastBuildStats!!
        println("DIAG points=" + cloud.pointCount)
        println("DIAG zSpan=" + st.zSpan + " widthRatio=" + st.widthRatio)
        println("DIAG nearXSpan=" + st.nearXSpan + " farXSpan=" + st.farXSpan)

        // 统计 |z| 分布
        val n = cloud.pointCount
        val absZ = FloatArray(n) { abs(cloud.positions[it * 3 + 2]) }
        val sorted = absZ.copyOf().also { it.sort() }
        println("DIAG z@0%=" + sorted[0] + " z@10%=" + sorted[(n * 0.1f).toInt()]
            + " z@50%=" + sorted[n / 2]
            + " z@90%=" + sorted[(n * 0.9f).toInt()] + " z@100%=" + sorted[n - 1])

        // 近 10% 与远 10% 的 X 绝对值均值（更直观）
        val nearCut = sorted[(n * 0.10f).toInt()]
        val farCut = sorted[(n * 0.90f).toInt()]
        var nearAbsX = 0.0; var nearN = 0
        var farAbsX = 0.0; var farN = 0
        for (i in 0 until n) {
            val z = absZ[i]
            val ax = abs(cloud.positions[i * 3])
            if (z <= nearCut) { nearAbsX += ax; nearN++ }
            if (z >= farCut) { farAbsX += ax; farN++ }
        }
        println("DIAG near count=" + nearN + " meanAbsX=" + (nearAbsX / nearN))
        println("DIAG far  count=" + farN + " meanAbsX=" + (farAbsX / farN))

        // 理论值（focal 来自内参）
        val focal = 241.71289f
        println("DIAG theoretical nearX at d=1: " + ((518f - 258.5f) * 0.3f / focal))
        println("DIAG theoretical farX  at d=0: " + ((518f - 258.5f) * 3.3f / focal))
    }
}
