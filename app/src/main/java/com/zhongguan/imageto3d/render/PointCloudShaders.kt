package com.zhongguan.imageto3d.render

/**
 * 点云着色器：逐点表面足迹 + 平滑圆点。
 *
 * 点大小的计算方式移植自 Gaussian-3D-Scanner（Apache-2.0）：
 * 把该点的两个表面切向量投影到屏幕，取投影后的包围盒。
 *
 * 与「统一像素尺寸」的区别：
 *  倾斜表面上，同样的世界网格在屏幕上会被拉成椭圆。
 *  用固定尺寸画会一半重叠、一半留缝。按切向量投影算则始终贴合。
 */
object PointCloudShaders {

    const val VERTEX = """
        #version 300 es
        precision highp float;

        layout(location = 0) in vec3 aPosition;
        layout(location = 1) in vec3 aColor;
        layout(location = 2) in vec2 aSlope;      // 两方向深度斜率，归一化 [-1,1]

        uniform mat4 uViewProjection;
        uniform mat4 uModel;
        uniform vec3 uCenter;        // 几何中心（平移用）
        uniform vec2 uViewport;      // 视口像素尺寸
        uniform float uSizeScale;    // 用户调节倍率
        uniform float uMinSize;
        uniform float uMaxSize;
        uniform float uManualSize;   // 关闭自动时使用
        uniform int uAutoSize;
        uniform float uStepOverFocal; // 网格步长 / 焦距

        out vec3 vColor;
        out float vViewDepth;

        const float SLOPE_RANGE = 4.0;
        const float COVERAGE = 1.12;

        // 把切向量投影到屏幕空间：d(clip.xy/clip.w)/d(t) * viewport/2
        vec2 projectTangent(vec3 tangent, vec4 clip) {
            vec4 v = uViewProjection * uModel * vec4(tangent, 0.0);
            return (v.xy * clip.w - clip.xy * v.w) / (clip.w * clip.w) * uViewport * 0.5;
        }

        void main() {
            vec3 local = aPosition - uCenter;
            vec4 clip = uViewProjection * uModel * vec4(local, 1.0);
            gl_Position = clip;
            vColor = aColor;
            vViewDepth = clip.w;

            float size = uManualSize;
            if (uAutoSize == 1 && clip.w > 0.1) {
                // 相机朝 -Z：aPosition.z < 0 表示在相机前方
                if (uStepOverFocal > 0.0 && local.z < 0.0) {
                    float z = -local.z;
                    // 该点对应的世界间距（随深度线性增长）
                    float spacing = z * uStepOverFocal;
                    // 深度沿两个方向的斜率，换算成世界位移
                    vec2 dz = aSlope * SLOPE_RANGE * spacing;

                    // 表面切向量（透视正确的形式）：
                    //   沿 x 方向走一格，世界位置变化 (spacing, 0, dz.x)，
                    //   同时为了保持在同一射线上，需要补偿 x/z、y/z 的透视缩放。
                    // 关键：切线必须用与 clip 相同的坐标系（local = aPosition - uCenter），
                    // 否则 x/z 的透视补偿与 clip 不匹配，会把点拉成横跨屏幕的条纹。
                    float lx = local.x;
                    float ly = local.y;
                    vec3 tx = vec3(spacing + lx / z * dz.x,
                                   ly / z * dz.x,
                                   -dz.x);
                    vec3 ty = vec3(lx / z * dz.y,
                                   spacing + ly / z * dz.y,
                                   -dz.y);

                    vec2 extent = abs(projectTangent(tx, clip)) + abs(projectTangent(ty, clip));
                    size = max(extent.x, extent.y) * COVERAGE;
                } else {
                    size = 2.0;
                }
            }

            gl_PointSize = clamp(size * uSizeScale, uMinSize, uMaxSize);
        }
    """

    const val FRAGMENT = """
        #version 300 es
        precision highp float;

        in vec3 vColor;
        in float vViewDepth;
        out vec4 fragColor;

        void main() {
            // 圆形点精灵，边缘用高斯衰减 —— 不用硬 discard，避免「一簇硬圆点」的观感
            vec2 d = gl_PointCoord - vec2(0.5);
            float r2 = dot(d, d);
            if (r2 > 0.25) discard;

            float sigma = 0.42;
            float a = exp(-r2 / (2.0 * sigma * sigma));
            if (a < 0.05) discard;

            // 空气透视：远处轻微降亮，增强纵深
            float depthFade = 1.0 - clamp((vViewDepth - 2.0) / 40.0, 0.0, 0.30);
            fragColor = vec4(vColor * depthFade, a);
        }
    """
}
