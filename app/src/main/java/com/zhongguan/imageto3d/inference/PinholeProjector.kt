package com.zhongguan.imageto3d.inference

/**
 * 针孔透视反投影：把「像素 + 归一化深度」还原为相机空间坐标。
 *
 * 相机空间约定（与 OpenGL 一致）：
 *  - 相机在原点，朝 -z 方向看
 *  - x 向右，y 向上
 *
 * 反投影公式（标准针孔）：
 *   z      = (1 - d) * DEPTH_SCALE + DEPTH_BIAS     // d: 1=近
 *   worldX =  (px - cx) * z / focalPx
 *   worldY = -(py - cy) * z / focalPx               // 图像 y 向下，世界 y 向上
 *   worldZ = -z                                     // 相机朝 -z
 *
 * 为什么用 (1-d) 而不是 d：
 * DepthMap.normalized() 输出的是 inverse depth（1 = 近）。
 * 若直接 z = d*SCALE+BIAS，近处会得到大 z（更远），形成反透视：
 * 实测 far/near = 0.23（应大于 1）。必须 (1-d) 才能让近处 z 小。
 * 该方向由 PinholeProjectorTest.near_points_are_closer_than_far_points 锁定。
 */
class PinholeProjector(
    val focalPx: Float,
    val width: Int,
    val height: Int,
    private val depthScale: Float = ProjectionConstants.DEPTH_SCALE,
    private val depthBias: Float = ProjectionConstants.DEPTH_BIAS,
) {

    val cx: Float = (width - 1) * 0.5f
    val cy: Float = (height - 1) * 0.5f

    init {
        require(width > 0 && height > 0) { "尺寸必须为正" }
        require(focalPx > 1e-3f) { "焦距必须为正" }
    }

    /** 归一化深度 to 相机空间 z（正数，表示到相机平面的距离）。 */
    fun depthToZ(normalizedDepth: Float): Float =
        (1f - normalizedDepth.coerceIn(0f, 1f)) * depthScale + depthBias

    /**
     * 反投影单点。
     * px 像素列（0..width-1）
     * py 像素行（0..height-1）
     * normalizedDepth 归一化深度，1 = 近
     */
    fun project(px: Float, py: Float, normalizedDepth: Float, out: FloatArray) {
        val z = depthToZ(normalizedDepth)
        out[0] = (px - cx) * z / focalPx
        out[1] = -(py - cy) * z / focalPx
        out[2] = -z
    }

    /** 便捷重载；热路径请复用 out。 */
    fun project(px: Float, py: Float, normalizedDepth: Float): FloatArray {
        val out = FloatArray(3)
        project(px, py, normalizedDepth, out)
        return out
    }

    /** 该像素在世界空间中的相邻点间距估计：z * step / focalPx。 */
    fun worldSpacing(normalizedDepth: Float, stepPx: Float): Float =
        depthToZ(normalizedDepth) * stepPx / focalPx

    companion object {
        /**
         * 由图片宽高与可选焦距推算投影器。
         * 焦距回退：调用方给的真实焦距，否则 max(w,h) * ESTIMATED_FOCAL_RATIO。
         */
        fun create(width: Int, height: Int, focalPx: Float?): PinholeProjector {
            // 焦距下限：短边的 10%。低于此值意味着垂直 FOV > 157°，
            // 现实镜头不可能（手机最广约 120°）。用它挡掉 0、负数、
            // 以及"看起来是正数但物理无意义"的脏数据（如 1.5）。
            val minValidFocal = minOf(width, height) * MIN_FOCAL_RATIO
            val f = focalPx?.takeIf { it.isFinite() && it >= minValidFocal }
                ?: (maxOf(width, height) * ProjectionConstants.ESTIMATED_FOCAL_RATIO)
            return PinholeProjector(f, width, height)
        }

        /** 有效焦距下限（相对短边）。 */
        const val MIN_FOCAL_RATIO = 0.1f
    }
}
