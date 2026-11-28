package com.zhongguan.imageto3d.inference

/**
 * 投影几何常量（唯一真相源）。
 *
 * 由 ReliefMeshBuilder 与 SceneBuilder 共用，避免两套几何实现各写一份常量后漂移。
 * ReliefGeometryTest 的 7 项断言测的就是这些常量，抽出来后可同时覆盖新旧实现。
 */
object ProjectionConstants {

    // ---- 旧：平面浮雕（仅用于 A/B 回滚对比）----
    const val FOV_Y_DEGREES = 60f
    const val PLANE_Z = 2.0f
    const val RELIEF_DEPTH_RATIO = 0.4f
    const val EDGE_THRESHOLD = 0.07f

    // ---- 新：针孔透视反投影 ----
    /**
     * 深度 → 相机空间 z 的线性映射：
     *   z = (1 - d) * DEPTH_SCALE + DEPTH_BIAS
     *
     * 其中 d 是 DepthMap.normalized() 的输出，**1 = 近**（inverse depth）。
     * 因此 (1-d) 让近处得到小 z、远处得到大 z，才是正确的透视方向。
     *
     * 注意：参考实现里写成 d*SCALE+BIAS 会得到反透视（far/near = 0.23），
     * 已实测确认必须用 (1-d)。PinholeProjectorTest.near_points_are_closer_than_far_points
     * 锁死该方向，防止被改回去。
     */
    const val DEPTH_SCALE = 3.0f
    const val DEPTH_BIAS = 0.3f

    /** z 的理论跨度：BIAS+SCALE - BIAS。验收要求 > 2.0。 */
    const val Z_SPAN = DEPTH_SCALE

    /** 无 EXIF/内参时的焦距估算系数：focalPx = max(w,h) * ESTIMATED_FOCAL_RATIO。 */
    const val ESTIMATED_FOCAL_RATIO = 1.1f

    /** 35mm 等效焦距换算用的全画幅宽度（mm）。 */
    const val FULL_FRAME_WIDTH_MM = 36f

    /** 场景模式点云目标宽度上限（移动端平衡画质与内存）。 */
    const val MAX_POINTCLOUD_WIDTH = 1036
    const val DEFAULT_POINTCLOUD_WIDTH = 500
    const val LOW_RAM_POINTCLOUD_WIDTH = 350
}
