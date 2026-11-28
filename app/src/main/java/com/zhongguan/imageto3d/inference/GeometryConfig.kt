package com.zhongguan.imageto3d.inference

/**
 * 几何后端开关（回滚用）。
 *
 * 保留平面浮雕的唯一目的是 A/B 对比截图与紧急回滚。
 * 生产默认 [PINHOLE]；需要对比时把 [active] 改为 [RELIEF]。
 *
 * 注意：ReliefMeshBuilder.build() 已抛 NotImplementedError，
 * 因此切回 RELIEF 时由 [OrtDepthEngine] 走内置的旧算法分支，
 * 不调用已废弃的方法。
 */
enum class GeometryBackend {
    /** 针孔透视反投影（生产）。 */
    PINHOLE,

    /** 平面浮雕（仅用于 A/B 对比）。 */
    RELIEF,
}

object GeometryConfig {
    /** 运行时可切换，便于真机上直接对比。 */
    @Volatile
    var active: GeometryBackend = GeometryBackend.PINHOLE

    /** 低内存设备的目标点云宽度。 */
    fun targetWidth(isLowRam: Boolean): Int =
        if (isLowRam) ProjectionConstants.LOW_RAM_POINTCLOUD_WIDTH
        else ProjectionConstants.DEFAULT_POINTCLOUD_WIDTH
}
