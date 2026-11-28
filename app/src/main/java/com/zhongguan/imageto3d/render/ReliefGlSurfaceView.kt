package com.zhongguan.imageto3d.render

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import com.zhongguan.imageto3d.inference.Scene3D
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * GLSurfaceView 封装：把渲染器与手势绑定在一起。
 *
 * 手势：
 *  - 单指拖动 → 旋转
 *  - 双指捏合 → 缩放
 *  - 双击     → 复位视角
 *
 * 所有手势在主线程处理，仅向渲染器投递「待上传场景」与相机参数；
 * GL 资源创建/上传全在 GL 线程，避免跨线程竞争。
 */
class ReliefGlSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {

    val camera = FreeCamera()
    private val renderer = ReliefGlRenderer(camera)

    /** 双指平移：记录上一帧的焦点位置，算增量后交给相机。 */
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var multiTouch = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                lastFocusX = detector.focusX
                lastFocusY = detector.focusY
                multiTouch = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                camera.zoom(detector.scaleFactor)

                // 双指整体移动 → 平移观察点。
                // 为什么放在这里而不是 onScroll：onScroll 在双指时不会被调用
                // （GestureDetector 只处理单指滚动），焦点位移只有这里能拿到。
                val dx = detector.focusX - lastFocusX
                val dy = detector.focusY - lastFocusY
                if (dx != 0f || dy != 0f) {
                    camera.pan(dx, dy, height)
                    lastFocusX = detector.focusX
                    lastFocusY = detector.focusY
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                multiTouch = false
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                // 双指期间不平移旋转（由 scaleDetector 负责平移）
                if (multiTouch) return true
                // distanceX/Y 是「上一次到当前」的位移（向右拖为负）。
                // 取反得到手指实际位移方向：dx 向右为正，dy 向下为正。
                // 纵向的上/下映射由 FreeCamera.rotate 内部处理。
                camera.rotate(-distanceX, -distanceY, height)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                camera.reset()
                return true
            }
        },
    )

    init {
        setEGLContextClientVersion(3)   // GLES 3.0：UNSIGNED_INT 索引必需
        preserveEGLContextOnPause = true
        setRenderer(object : Renderer {
            override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                renderer.onSurfaceCreated()
            }

            override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
                renderer.onSurfaceChanged(width, height)
            }

            override fun onDrawFrame(gl: GL10?) {
                renderer.onDrawFrame(width, height)
            }
        })
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    /** 由 UI 线程调用。 */
    fun setScene(scene: Scene3D) {
        renderer.setScene(scene)
        requestRender()
    }

    fun resetView() {
        camera.reset()
        requestRender()
    }

    /** 调整点云的点大小倍率（1.0 为默认）。 */
    fun setPointSizeScale(scale: Float) {
        queueEvent { renderer.setPointSizeScale(scale) }
        requestRender()
    }

    fun stats(): ReliefGlRenderer.RenderStats = renderer.stats()
    fun lastError(): String? = renderer.lastError

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        // 捏合期间不旋转，避免两根手指同时触发旋转抖动
        if (!scaleDetector.isInProgress) {
            gestureDetector.onTouchEvent(event)
        }
        return true
    }

    fun release() {
        queueEvent { renderer.release() }
    }
}
