package com.zhongguan.imageto3d.render

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import com.zhongguan.imageto3d.inference.MeshData
import com.zhongguan.imageto3d.inference.PointCloudData
import com.zhongguan.imageto3d.inference.Scene3D
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 浮雕网格 / 点云的 OpenGL ES 3.0 渲染器。
 *
 * 关键点：
 *  1. 顶点数 268,324 远超 65535 → 索引必须用 **UNSIGNED_INT**（GLES 3.0 支持）。
 *  2. 几何直接来自内存中的 MeshData，与导出共享同一份数据，不做中间序列化。
 *  3. 所有 GL 调用必须在 GL 线程执行（由 GLSurfaceView 保证）。
 */
class ReliefGlRenderer(private val camera: FreeCamera) {

    private var meshProgram = 0
    private var initialized = false

    // 网格缓冲
    private var vbo = 0
    private var ibo = 0
    private var vao = 0
    private var indexCount = 0
    private var textureId = 0
    private var vertexCount = 0

    // 点云专用渲染器（独立着色器 + 每点大小）
    private val pointRenderer = PointCloudRenderer()

    private var sceneKind = Kind.NONE
    private var modelRadius = 1.2f

    private enum class Kind { NONE, MESH, POINTS }

    // uniform 位置缓存
    private var uViewProjection = -1
    private var uModel = -1
    private var uNormalMatrix = -1
    private var uTexture = -1
    private var uCameraPos = -1
    private var uUseTexture = -1
    private var uBaseColor = -1


    private val model = FloatArray(16)
    private val normalMat = FloatArray(9)

    private var pendingScene: Scene3D? = null

    var lastError: String? = null
        private set

    /** 由 UI 线程调用，标记待上传场景；实际上传发生在下一帧 onDrawFrame。 */
    fun setScene(scene: Scene3D) {
        pendingScene = scene
    }

    fun onSurfaceCreated() {
        GLES30.glClearColor(0.10f, 0.10f, 0.11f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        // 浮雕是单面网格，关闭剔除避免从背面看时消失
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        try {
            meshProgram = GlShaders.buildProgram(GlShaders.MESH_VERTEX, GlShaders.MESH_FRAGMENT)
            pointRenderer.init()

            uViewProjection = GLES30.glGetUniformLocation(meshProgram, "uViewProjection")
            uModel = GLES30.glGetUniformLocation(meshProgram, "uModel")
            uNormalMatrix = GLES30.glGetUniformLocation(meshProgram, "uNormalMatrix")
            uTexture = GLES30.glGetUniformLocation(meshProgram, "uTexture")
            uCameraPos = GLES30.glGetUniformLocation(meshProgram, "uCameraPos")
            uUseTexture = GLES30.glGetUniformLocation(meshProgram, "uUseTexture")
            uBaseColor = GLES30.glGetUniformLocation(meshProgram, "uBaseColor")


            initialized = true
            lastError = null
            Log.i(TAG, "GL initialized, GLES=" + GLES30.glGetString(GLES30.GL_VERSION))
        } catch (e: Throwable) {
            lastError = e.message
            Log.e(TAG, "GL init failed", e)
        }
    }

    fun onSurfaceChanged(width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        pointRenderer.setViewport(width, height)
    }

    fun onDrawFrame(width: Int, height: Int) {
        if (!initialized) {
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
            return
        }

        pendingScene?.let {
            upload(it)
            pendingScene = null
        }

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        MatrixMath.identity(model)
        val vp = camera.viewProjection(width.toFloat() / height.coerceAtLeast(1))
        val eye = camera.eyePosition()

        when (sceneKind) {
            Kind.MESH -> drawMesh(vp, eye)
            Kind.POINTS -> drawPoints(vp)
            Kind.NONE -> Unit
        }
    }

    private fun upload(scene: Scene3D) {
        releaseBuffers()
        when (scene) {
            is Scene3D.Mesh -> uploadMesh(scene.data)
            is Scene3D.Points -> uploadPoints(scene.data)
        }
    }

    private fun uploadMesh(mesh: MeshData) {
        // 交错布局：position(3) + normal(3) + uv(2) = 8 floats / 顶点
        val stride = 8
        val vCount = mesh.vertexCount
        val interleaved = FloatArray(vCount * stride)
        for (i in 0 until vCount) {
            val o = i * stride
            interleaved[o] = mesh.positions[i * 3]
            interleaved[o + 1] = mesh.positions[i * 3 + 1]
            interleaved[o + 2] = mesh.positions[i * 3 + 2]
            interleaved[o + 3] = mesh.normals[i * 3]
            interleaved[o + 4] = mesh.normals[i * 3 + 1]
            interleaved[o + 5] = mesh.normals[i * 3 + 2]
            interleaved[o + 6] = mesh.uvs[i * 2]
            interleaved[o + 7] = mesh.uvs[i * 2 + 1]
        }

        val vb = ByteBuffer.allocateDirect(interleaved.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        vb.put(interleaved).position(0)

        val ib = ByteBuffer.allocateDirect(mesh.indices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer()
        ib.put(mesh.indices).position(0)

        val buffers = IntArray(2)
        GLES30.glGenBuffers(2, buffers, 0)
        vbo = buffers[0]
        ibo = buffers[1]

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, interleaved.size * 4, vb, GLES30.GL_STATIC_DRAW)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, ib, GLES30.GL_STATIC_DRAW)

        val vaos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        vao = vaos[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)

        val strideBytes = stride * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, strideBytes, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, strideBytes, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, strideBytes, 6 * 4)
        GLES30.glBindVertexArray(0)

        textureId = mesh.texture?.let { uploadTexture(it) } ?: 0
        indexCount = mesh.indices.size
        vertexCount = vCount
        sceneKind = Kind.MESH
        modelRadius = computeRadius(mesh.positions)
        frameCamera(mesh.positions)

        Log.i(TAG, "mesh uploaded: vertices=$vertexCount indices=$indexCount " +
            "texture=${mesh.texture?.width ?: 0}x${mesh.texture?.height ?: 0} radius=$modelRadius")
    }

    private fun uploadPoints(points: PointCloudData) {
        // 注意：不再在 CPU 上居中 —— 着色器用 uCenter 做平移，
        // 这样斜率与位置的相对关系保持原样（居中会破坏 z 的透视关系）。
        pointRenderer.upload(points)
        pointRenderer.setStepOverFocal(points.stepOverFocal)
        sceneKind = Kind.POINTS
        modelRadius = computeRadius(points.positions)
        frameCamera(points.positions)
        Log.i(TAG, "points uploaded: count=" + pointRenderer.count + " radius=" + modelRadius)
    }

    /**
     * 按点集包围盒取景。
     *
     * 多视角融合后的点云**不一定以原点为中心**（各片叠加后质心会偏移），
     * 所以必须用实际包围盒中心当观察点，否则会看到一片空白。
     */
    private fun frameCamera(positions: FloatArray) {
        val n = positions.size / 3
        if (n == 0) {
            camera.frame(0f, 0f, 0f, 1f)
            return
        }
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until n) {
            val x = positions[i * 3]
            val y = positions[i * 3 + 1]
            val z = positions[i * 3 + 2]
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) continue
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }
        camera.frameBounds(minX, minY, minZ, maxX, maxY, maxZ)
    }

    private fun drawMesh(vp: FloatArray, eye: FloatArray) {
        GLES30.glUseProgram(meshProgram)
        GLES30.glUniformMatrix4fv(uViewProjection, 1, false, vp, 0)
        GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)

        // model 为单位阵，法线矩阵即单位阵（无缩放/旋转）
        normalMat[0] = 1f; normalMat[1] = 0f; normalMat[2] = 0f
        normalMat[3] = 0f; normalMat[4] = 1f; normalMat[5] = 0f
        normalMat[6] = 0f; normalMat[7] = 0f; normalMat[8] = 1f
        GLES30.glUniformMatrix3fv(uNormalMatrix, 1, false, normalMat, 0)

        GLES30.glUniform3f(uCameraPos, eye[0], eye[1], eye[2])
        GLES30.glUniform1f(uUseTexture, if (textureId != 0) 1f else 0f)
        GLES30.glUniform3f(uBaseColor, 0.8f, 0.8f, 0.8f)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glUniform1i(uTexture, 0)

        GLES30.glBindVertexArray(vao)
        GLES30.glDrawElements(
            GLES30.GL_TRIANGLES,
            indexCount,
            GLES30.GL_UNSIGNED_INT,   // 顶点数 > 65535，必须用 UNSIGNED_INT
            0,
        )
        GLES30.glBindVertexArray(0)
    }

    private fun drawPoints(vp: FloatArray) {
        // 点精灵边缘用 alpha 渐隐，必须开启混合，否则边缘会变成硬边方块
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        // 点云按深度排序后绘制，不需要深度写入（否则后面的点会被前面挡住）
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        pointRenderer.draw(vp, model)

        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** 调整点大小（UI 可调）。 */
    fun setPointSizeScale(scale: Float) {
        pointRenderer.sizeScale = scale
    }

    private fun uploadTexture(bitmap: Bitmap): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    /**
     * 用包围盒计算半径（而不是「到原点的最大距离」）。
     *
     * 原因：针孔反投影的点云几何中心在 z ≈ -1.8，不是原点。
     * 用「到原点距离」会把半径虚高（实测 6.22 而实际跨度约 4），
     * 导致相机被推得太远、模型只占屏幕一小块。
     */
    private fun computeRadius(positions: FloatArray): Float {
        if (positions.isEmpty()) return 0.1f
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        var i = 0
        while (i < positions.size) {
            val x = positions[i]
            val y = positions[i + 1]
            val z = positions[i + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            i += 3
        }
        val dx = maxX - minX
        val dy = maxY - minY
        val dz = maxZ - minZ
        // 取三个半轴的最大值作为球形半径。
        // 之前用「对角线的一半」过于保守：点云的 Z 跨度 3.0 而 X/Y 因透视展开更宽，
        // 对角线会明显大于视觉上的"主体尺寸"，导致相机被推太远。
        val halfMax = maxOf(dx, dy, dz) * 0.5f
        return halfMax.coerceAtLeast(0.1f)
    }

    /**
     * 把几何中心平移到原点。
     *
     * 针孔点云的中心天然在 z ≈ -1.8（相机朝 -z，深度范围 [0.3, 3.3]），
     * 不平移的话相机绕原点旋转时模型会大幅摆动，观感很差。
     */
    private fun centerPositions(positions: FloatArray) {
        if (positions.isEmpty()) return
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        var i = 0
        while (i < positions.size) {
            val x = positions[i]; val y = positions[i + 1]; val z = positions[i + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            i += 3
        }
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val cz = (minZ + maxZ) * 0.5f
        i = 0
        while (i < positions.size) {
            positions[i] -= cx
            positions[i + 1] -= cy
            positions[i + 2] -= cz
            i += 3
        }
    }

    private fun releaseBuffers() {
        if (vao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
            vao = 0
        }
        if (vbo != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(vbo, ibo), 0)
            vbo = 0
            ibo = 0
        }
        if (textureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
        pointRenderer.release()
        indexCount = 0
        vertexCount = 0
        sceneKind = Kind.NONE
    }

    fun release() {
        releaseBuffers()
        if (meshProgram != 0) {
            GLES30.glDeleteProgram(meshProgram)
            meshProgram = 0
        }
        pointRenderer.destroy()
        initialized = false
    }

    fun stats(): RenderStats = RenderStats(
        vertexCount = vertexCount,
        indexCount = indexCount,
        pointCount = pointRenderer.count,
        radius = modelRadius,
    )

    data class RenderStats(
        val vertexCount: Int,
        val indexCount: Int,
        val pointCount: Int,
        val radius: Float,
    )

    private companion object {
        const val TAG = "ImageTo3D"
    }
}
