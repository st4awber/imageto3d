package com.zhongguan.imageto3d.render

import android.opengl.GLES30
import android.util.Log
import com.zhongguan.imageto3d.inference.PointCloudData
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 点云渲染器：逐点表面足迹，在 GPU 里按当前视角实时计算点大小。
 *
 * 数据布局（每个点 8 个 float = 32 字节）：
 *   position(3) + color(3) + slope(2)
 *
 * 为什么把斜率也传上去：
 *  点大小取决于「该点的表面在屏幕上覆盖多大」，而这跟相机朝向有关。
 *  如果在 CPU 上算好固定像素值，一旋转就失配。
 *  把斜率（两方向深度变化率）传上去，让顶点着色器用当前 MVP 现算，
 *  旋转、缩放、透视变化都能正确响应。
 */
class PointCloudRenderer {

    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var slopeVbo = 0
    private var pointCount = 0
    private var initialized = false

    private var uViewProjection = -1
    private var uModel = -1
    private var uSizeScale = -1
    private var uViewport = -1
    private var uCenter = -1
    private var uMinSize = -1
    private var uMaxSize = -1
    private var uManualSize = -1
    private var uAutoSize = -1
    private var uStepOverFocal = -1

    private var viewportW = 1080f
    private var viewportH = 1920f

    /** 网格步长 / 焦距，决定世界间距随深度的增长速率。 */
    private var stepOverFocal = 0f

    /** 几何中心，交给着色器做平移（避免 CPU 改顶点）。 */
    private val centerArr = FloatArray(3)

    /** 设备支持的最大点尺寸。 */
    private var maxPointSize = 64f

    /** 是否启用自动点大小。关闭时用固定尺寸。 */
    var autoSize = true

    var sizeScale = 1f
        set(value) {
            field = value.coerceIn(0.2f, 4f)
        }

    var lastError: String? = null
        private set

    fun init() {
        if (initialized) return
        try {
            program = GlShaders.buildProgram(PointCloudShaders.VERTEX, PointCloudShaders.FRAGMENT)
            uViewProjection = GLES30.glGetUniformLocation(program, "uViewProjection")
            uModel = GLES30.glGetUniformLocation(program, "uModel")
            uSizeScale = GLES30.glGetUniformLocation(program, "uSizeScale")
            uViewport = GLES30.glGetUniformLocation(program, "uViewport")
            uCenter = GLES30.glGetUniformLocation(program, "uCenter")
            uMinSize = GLES30.glGetUniformLocation(program, "uMinSize")
            uMaxSize = GLES30.glGetUniformLocation(program, "uMaxSize")
            uManualSize = GLES30.glGetUniformLocation(program, "uManualSize")
            uAutoSize = GLES30.glGetUniformLocation(program, "uAutoSize")
            uStepOverFocal = GLES30.glGetUniformLocation(program, "uStepOverFocal")

            // 查询设备支持的点尺寸上限
            val range = FloatArray(2)
            GLES30.glGetFloatv(GLES30.GL_ALIASED_POINT_SIZE_RANGE, range, 0)
            maxPointSize = if (range[1] > 1f) range[1] else 64f

            initialized = true
            Log.i(TAG, "point renderer initialized, maxPointSize=" + maxPointSize)
        } catch (e: Throwable) {
            lastError = e.message
            Log.e(TAG, "point renderer init failed", e)
        }
    }

    fun setViewport(w: Int, h: Int) {
        if (w > 0) viewportW = w.toFloat()
        if (h > 0) viewportH = h.toFloat()
    }

    /** 上传点云。斜率和位置一起上传，点大小在 GPU 侧计算。 */
    fun upload(points: PointCloudData) {
        if (!initialized) init()
        if (!initialized) return

        release()

        val n = points.pointCount
        if (n == 0) {
            pointCount = 0
            return
        }

        // stepOverFocal = 网格步长 / 焦距
        // PointCloudData 记录了 gridStep（深度像素/点）和 depthSize，
        // 焦距由投影器决定，这里用 depthSize / FOV 反算不合适，
        // 改由调用方通过 setStepOverFocal 显式传入。

        // 8 float / 点：pos(3) + color(3) + slope(2)
        val strideBytes = 8 * 4
        val buf = ByteBuffer.allocateDirect(n * strideBytes).order(ByteOrder.nativeOrder())
        val fb = buf.asFloatBuffer()

        // 计算几何中心
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE

        for (i in 0 until n) {
            val x = points.positions[i * 3]
            val y = points.positions[i * 3 + 1]
            val z = points.positions[i * 3 + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }
        centerArr[0] = (minX + maxX) * 0.5f
        centerArr[1] = (minY + maxY) * 0.5f
        centerArr[2] = (minZ + maxZ) * 0.5f

        val hasSlope = points.slopes != null

        for (i in 0 until n) {
            fb.put(points.positions[i * 3])
            fb.put(points.positions[i * 3 + 1])
            fb.put(points.positions[i * 3 + 2])
            fb.put((points.colors[i * 3].toInt() and 0xFF) / 255f)
            fb.put((points.colors[i * 3 + 1].toInt() and 0xFF) / 255f)
            fb.put((points.colors[i * 3 + 2].toInt() and 0xFF) / 255f)
            if (hasSlope) {
                fb.put(points.slopes!![i * 2] / 32767f)
                fb.put(points.slopes!![i * 2 + 1] / 32767f)
            } else {
                fb.put(0f); fb.put(0f)
            }
        }
        fb.position(0)

        val buffers = IntArray(1)
        GLES30.glGenBuffers(1, buffers, 0)
        vbo = buffers[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, n * strideBytes, fb, GLES30.GL_STATIC_DRAW)

        val vaos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        vao = vaos[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, strideBytes, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, strideBytes, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, strideBytes, 6 * 4)
        GLES30.glBindVertexArray(0)

        pointCount = n
        Log.i(TAG, "pointcloud uploaded n=" + n + " hasSlope=" + hasSlope + " stride=" + strideBytes)
    }

    /** 设置 stepOverFocal（网格步长 / 焦距）。必须在 upload 之后、draw 之前调用。 */
    fun setStepOverFocal(v: Float) {
        stepOverFocal = v
    }

    fun draw(vp: FloatArray, model: FloatArray) {
        if (!initialized || pointCount == 0) return
        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uViewProjection, 1, false, vp, 0)
        GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
        GLES30.glUniform1f(uSizeScale, sizeScale)
        GLES30.glUniform2f(uViewport, viewportW, viewportH)
        GLES30.glUniform3f(uCenter, centerArr[0], centerArr[1], centerArr[2])
        GLES30.glUniform1f(uMinSize, 1f)
        GLES30.glUniform1f(uMaxSize, maxPointSize)
        GLES30.glUniform1f(uManualSize, 3f)
        GLES30.glUniform1i(uAutoSize, if (autoSize) 1 else 0)
        GLES30.glUniform1f(uStepOverFocal, stepOverFocal)

        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, pointCount)
        GLES30.glBindVertexArray(0)
    }

    val count: Int get() = pointCount

    fun release() {
        if (vao != 0) { GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0); vao = 0 }
        if (vbo != 0) { GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0); vbo = 0 }
        pointCount = 0
    }

    fun destroy() {
        release()
        if (program != 0) { GLES30.glDeleteProgram(program); program = 0 }
        initialized = false
    }

    private companion object {
        const val TAG = "ImageTo3D"
    }
}
