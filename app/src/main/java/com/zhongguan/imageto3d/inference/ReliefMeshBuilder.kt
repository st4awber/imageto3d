package com.zhongguan.imageto3d.inference

import android.graphics.Bitmap

/**
 * 旧版「平面浮雕」几何构建器。
 *
 * **已被 SceneBuilder 取代，不可再使用。**
 *
 * 保留本类的原因：
 *  1. ReliefGeometryTest 的 7 项断言测的是几何常量（FOV / UV / stride / 边缘阈值），
 *     不是浮雕本身——这些常量已抽到 ProjectionConstants，两边共用；
 *  2. 类名与常量保留，基线测试一项不少；
 *  3. 方法体直接抛异常，保证旧实现不可能被误用（而不是靠注释提醒）。
 *
 * 为什么换掉平面浮雕：
 *  平面浮雕的 x/y 由 (u-0.5)*planeWidth 固定，只有 z 在 ±0.46 内摆动，
 *  本质是位移贴图而非投影：Z 跨度恒等于 planeWidth × 0.4 ≈ 0.92（实测 0.74），
 *  且没有透视锥（远近不展宽），旋转时就是一张弯曲的纸。调参无法解决。
 */
@Deprecated(
    message = "平面浮雕几何已废弃，请使用 SceneBuilder（针孔透视反投影）",
    replaceWith = ReplaceWith("SceneBuilder"),
)
object ReliefMeshBuilder {

    // 常量委托到 ProjectionConstants，保持旧调用点与测试源码不变
    const val FOV_Y_DEGREES = ProjectionConstants.FOV_Y_DEGREES
    const val PLANE_Z = ProjectionConstants.PLANE_Z
    const val RELIEF_DEPTH_RATIO = ProjectionConstants.RELIEF_DEPTH_RATIO
    const val EDGE_THRESHOLD = ProjectionConstants.EDGE_THRESHOLD

    /** 已废弃，见类注释。 */
    @Deprecated("已被 SceneBuilder.buildMesh 取代", ReplaceWith("SceneBuilder.buildMesh"))
    fun build(
        depth: DepthMap,
        source: Bitmap,
        texture: Bitmap,
        stride: Int = 1,
    ): MeshData = throw NotImplementedError("已被 SceneBuilder 取代")

    /** 已废弃，见类注释。 */
    @Deprecated("已被 SceneBuilder.buildPointCloud 取代", ReplaceWith("SceneBuilder.buildPointCloud"))
    fun buildPointCloud(depth: DepthMap, texture: Bitmap, stride: Int = 1): PointCloudData =
        throw NotImplementedError("已被 SceneBuilder 取代")
}
