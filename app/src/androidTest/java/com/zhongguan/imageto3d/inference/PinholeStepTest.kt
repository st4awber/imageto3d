package com.zhongguan.imageto3d.inference

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 逐步隔离，定位针孔路径的崩溃点。 */
@RunWith(AndroidJUnit4::class)
class PinholeStepTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    private fun stageImage(): File {
        val target = File(ctx.filesDir, "step_test.jpg")
        testCtx.assets.open("real_test.jpg").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    @Test
    fun step1_focal_resolution() = runBlocking {
        val file = stageImage()
        val bmp = BitmapFactory.decodeFile(file.absolutePath)!!
        println("STEP1 bitmap=" + bmp.width + "x" + bmp.height)
        val r = FocalLengthResolver.resolve(ctx, Uri.fromFile(file), bmp.width, bmp.height)
        println("STEP1 focal=" + r.focalPx + " source=" + r.source)
    }

    @Test
    fun step2_geometry_only() {
        // 不碰 Bitmap、不碰相机，纯几何
        val size = 64
        val v = FloatArray(size * size) { i ->
            val x = (i % size).toFloat() / size
            val y = (i / size).toFloat() / size
            (1f - kotlin.math.sqrt((x - 0.5f) * (x - 0.5f) + (y - 0.5f) * (y - 0.5f)) * 2f)
        }
        val depth = DepthMap(v, size, size)
        val proj = PinholeProjector.create(size, size, null)
        val g = PointCloudCore.buildGeometry(depth, proj)
        println("STEP2 points=" + g.count + " zSpan=" + g.stats.zSpan)
    }

    @Test
    fun step3_scene_builder_with_bitmap() {
        val file = stageImage()
        val bmp = BitmapFactory.decodeFile(file.absolutePath)!!
        val size = 64
        val v = FloatArray(size * size) { i ->
            val x = (i % size).toFloat() / size
            val y = (i / size).toFloat() / size
            (1f - kotlin.math.sqrt((x - 0.5f) * (x - 0.5f) + (y - 0.5f) * (y - 0.5f)) * 2f)
        }
        val depth = DepthMap(v, size, size)
        val proj = PinholeProjector.create(size, size, null)
        val (cloud, stats) = SceneBuilder.buildPointCloud(depth, bmp, proj)
        println("STEP3 points=" + cloud.pointCount + " zSpan=" + stats.zSpan)
    }
}
