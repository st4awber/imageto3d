# PROMPT_STAGE5.md — 可直接粘贴到原对话的任务提示词

> 生成日期：2026-11-27
> 依据：本地分析 `Gaussian-3D-Scanner` 源码（Apache-2.0）实际验证的方案
> 用法：整段复制下方「提示词正文」到原对话即可

---

## 提示词正文（从这里开始复制）

---

继续这个项目。当前已完成阶段 0–4：Gradle 骨架、模型下载（SHA256+断点续传）、
ORT 端侧推理（Depth-Anything-V2-Small，518×518，实测 1.2–1.5s）、OpenGL ES 3.0 预览
（单指旋转已验证）。构建状态：release 19.33 MB，59 项 JVM 测试全过，lint 0 error。

**问题**：当前 3D 效果是「平面浮雕」（PLANE_Z=2.0、FOV=60°、RELIEF_DEPTH=0.4×宽度），
实测 Z 跨度仅 0.74，厚度/宽度比 0.32，旋转时看起来像一张弯曲的纸。
**根因是几何模型选错了**，不是调参能解决的。

## 本阶段目标

把几何从「平面浮雕」换成「针孔透视反投影点云」，并同时支持两种产物模式：

- **场景模式**：全幅点云 → 预览 + 导出 PLY
- **模型模式**：手动矩形框选 → 裁剪 → 三角化 + 背面封口 → 导出 GLB

一次重建，两种视图。几何只算一次，性能和内存不翻倍。

## 硬性要求

1. 保持现有架构：Kotlin + Compose、Gradle KTS、arm64-v8a、minSdk 26 / targetSdk 35。
2. **不增加模型体积**：不引入分割模型、不换深度模型。APK 仍 <100MB，权重仍外置下载。
3. 保持「原图不出设备」，不引入任何网络调用（除既有模型下载）。
4. 每个阶段结束只输出：改动文件清单 + 编译命令 + 已知问题 + 下一步。不要一次倾倒大量代码。
5. 不确定的地方标 `[未验证]` 并给出验证命令，不要编造运行结果。

## 阶段 5：几何重构（核心，必须先做）

### 5.1 新建 `inference/PinholeProjector.kt`

用针孔模型替代平面浮雕。参考实现（已实测有效）：

```kotlin
// z 来自深度：远处 z 大、近处 z 小
val z = normalizedDepth * DEPTH_SCALE + DEPTH_BIAS   // 建议 3.0 / 0.3
val worldX = (px - cx) * z / focalPx
val worldY = (cy - py) * z / focalPx     // 注意 y 反向
val worldZ = -z                          // 相机朝 -z
```

**焦距获取**（按优先级回退，每级都要能工作）：

```kotlin
// 1. 相机拍摄：读真实内参
val chars = cameraManager.getCameraCharacteristics(cameraId)
val calib = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
// calib[0] = fx, calib[1] = fy, calib[2] = cx, calib[3] = cy
// 需配合 SENSOR_INFO_ACTIVE_ARRAY_SIZE 做分辨率缩放

// 2. 相册图片：EXIF FocalLength（35mm 等效焦距）
//    focalPx = focalLength35mm / 36.0 * imageWidth

// 3. 都拿不到：估算 focalPx = max(w, h) * 1.1
```

**注意**：`focalPx` 必须与**图片原始分辨率**同一坐标系。相机内参是传感器分辨率，
要按实际解码尺寸等比缩放。

### 5.2 新建 `inference/DepthSampler.kt`

双线性深度采样（避免块状）：

```kotlin
fun sampleBilinear(depth: DepthMap, x: Float, y: Float): Float
```

### 5.3 重写 `inference/SceneBuilder.kt`（替代 ReliefMeshBuilder 的几何部分）

输出统一为 `PointCloudData`（交错 xyz + rgb）和 `MeshData`（用于模型模式）。

**点云构建要点**（这些都是实测有效的细节）：

1. **目标宽度可配**：默认 500（移动端平衡画质与性能），上限 1036。
2. **颜色增强**（可选开关，默认开）：
```kotlin
val luma = 0.299f*r + 0.587f*g + 0.114f*b
r = (luma + (r-luma)*1.18f - 0.5f) * 1.06f + 0.5f  // 饱和度+对比度
```
3. **逐点 Lambert 光照烘入颜色**（关键，大幅提升体积感）：
```kotlin
// 从邻域深度算表面法线，与固定光向点乘
// 遮挡边界保护：邻域深度差 > 0.3 时退回中性光照 1.0f，避免尖刺
val shade = 0.62f + 0.38f * max(dot(n, lightDir), 0f)
```
4. **边缘剔除**（可选，默认轻微）：丢弃深度梯度 > 阈值 5% 的点，减少拉丝。

### 5.4 验收标准

```
Z 跨度      : 应 > 2.0（当前平面浮雕仅 0.74）
远近展宽比  : 近处点 X 跨度应明显小于远处（透视锥，参考比 2.8×）
顶点/点数   : 场景模式约 25 万点（500×宽）；模型模式按框选比例
推理延迟    : 不变（1.2–1.5s）
建网耗时    : < 400ms
```

## 阶段 6：渲染适配点云

### 6.1 点云渲染器

新增 `render/PointCloudRenderer.kt`（或在现有 `ReliefGlRenderer` 加分支）：

- 使用 `glDrawArrays(GL_POINTS, ...)` + 点精灵圆形裁剪（`gl_PointCoord`）
- **自动点大小**（这是效果好坏的关键）：
```kotlin
// 每点世界间距 = 深度 × 网格步长 / 焦距
val worldSpacing = z * step / focalPx
// 顶点着色器按 MVP 投影空间间距到屏幕，换算像素大小
// 限制 [1, 64] 像素，留 12% 覆盖余量避免点间空隙
```

简化方案（第一版可接受）：CPU 端按 `z` 算点大小，近大远小，
存到第七个顶点属性传给着色器。**不做**复杂的投影空间计算也能明显改善。

### 6.2 着色器

点云用独立的 vertex/fragment 着色器，不要复用网格的。
保持现有光照风格（方向光 + 半球环境光），但点云颜色已烘焙光照，
着色器里只需 `gl_FragColor = vec4(vColor, 1.0)`。

### 6.3 手势

沿用现有 `OrbitCamera`（已验证）。**补测**双指缩放和双击复位。

## 阶段 7：双模式与框选

### 7.0 为什么第一版用手动框选

本项目已用真实照片实测过「Otsu 阈值 + 中心连通区域」的自动主体分割：

- 深度直方图有 **4 个峰**（不是干净双峰），场景里存在多个深度层
- 分割结果选中了**前景的白衣服**（离镜头最近），而不是语义主体
- 边界像素占比 0.26%、形心偏移 +0.18，**数值看起来"合理"但语义是错的**

结论：**深度阈值无法替代语义分割**。第一版用手动矩形框选（零模型成本、100% 准确），
把自动分割留作接口，等真正接入分割模型时再实现。

---

### 7.1 抽象接口（为后续升级预留）

**这是本阶段最重要的设计**，后续加自动分割不用改调用方：

```kotlin
package com.zhongguan.imageto3d.inference

/** 主体选择策略。第一版实现手动框选，后续可换自动分割而不改调用方。 */
interface SubjectSelector {
    val id: String
    val displayName: String
    /** 是否需要用户交互 */
    val requiresUserInput: Boolean

    /**
     * @param depth 归一化深度图
     * @param hint  用户框选区域（requiresUserInput=false 时为 null）
     * @return 掩码，尺寸与 depth 相同，1=主体 0=背景；取消返回 null
     */
    suspend fun select(
        depth: DepthMap,
        source: Bitmap,
        hint: SelectionHint?,
    ): SelectionMask?
}

data class SelectionHint(val left: Int, val top: Int, val right: Int, val bottom: Int)

class SelectionMask(val data: ByteArray, val width: Int, val height: Int) {
    fun isSelected(x: Int, y: Int): Boolean
    val selectedRatio: Float
}
```

实现：

```kotlin
// 第一版：矩形框选
class RectSelection : SubjectSelector { /* ... */ }

// 预留：自动分割（后续接 BiRefNet/IS-Net，本阶段只留骨架）
class AutoSegmentationSelector(
    private val segmenter: SubjectSegmenter,
) : SubjectSelector {
    override val requiresUserInput = false
    override suspend fun select(...) = segmenter.segment(source)
}

// 预留：点选 + 深度连通
// 注意：本项目已用真实照片实测过，深度阈值 + 连通区域【不可靠】——
// 它选中的是"最近的连续区域"，而非语义主体（实测选中了前景的白衣服）。
// 保留此接口是为了将来接真正的分割模型，不要用深度直方图阈值当自动分割。
class DepthFloodSelector : SubjectSelector {
    override val requiresUserInput = true
}
```

### 7.2 框选 UI

在预览页加一层可拖拽的矩形选择框（Compose `Canvas` + `pointerInput`）：

- 默认自动框住画面中央 60% 区域，用户可拖动四角调整
- 顶部切换「场景 / 模型」两个 Tab
- 模型模式下才显示框选层
- 底部显示选中区域的点数占比

### 7.3 网格生成（模型模式）

裁剪后的深度区域三角化：

1. 只对 `mask=1` 的像素建网格
2. 四边形是否保留：4 个角都在 mask 内，且深度差 < 阈值
3. **背面封口**：把边界顶点投影到 `z = maxZ + 0.05` 的平面，反向绕序成三角形，
   形成半封闭体（可在 Blender 中看到实体感，但**不是水密**，不能 3D 打印）
4. 法线：面积加权，边界封口部分单独算法线

## 阶段 8：导出

### 8.1 PLY（场景模式）

```
ply
format binary_little_endian 1.0
element vertex N
property float x
property float y
property float z
property uchar red
property uchar green
property uchar blue
end_header
```

### 8.2 GLB（模型模式）

手写 glTF 2.0 binary。**必须注意**：

- `magic = 0x46546C67`，JSON chunk 用 `0x20` 补齐到 4 字节，BIN chunk 用 `0x00` 补齐
- 顶点 > 65535 用 `UNSIGNED_INT(5125)` 索引
- POSITION accessor **必须**写 `min/max`，否则校验器报错
- 纹理用 PNG，`sampler` 用 `CLAMP_TO_EDGE`
- UV 的 V 轴**不要翻转**（`GLUtils.texImage2D` 的行 0 已是 t=0，项目里已验证过）

**验收**：用 Khronos `gltf-validator` 跑零 error，并在 MeshLab 中打开确认。

### 8.3 MediaStore

写 `Downloads/ImageTo3D/`，文件名 `imageto3d_yyyyMMdd_HHmmss.ply|glb`，
`IS_PENDING=1` → 写完置 0。

## 阶段 9：测试与报告

### 9.1 单元测试（必须真跑，不能只写）

现有 59 项保持不变，新增：

| 套件 | 覆盖 |
|---|---|
| `PinholeProjectorTest` | 透视锥比例、焦距缩放、退化输入不产生 NaN |
| `DepthSamplerTest` | 双线性插值边界、越界钳制 |
| `SceneBuilderTest` | Z 跨度 > 2.0、远近展宽比 > 2.0、颜色在 [0,1] |
| `RectSelectionTest` | 矩形裁剪、边界钳制、空选区处理 |
| `PlyWriterTest` | 头部格式、字节序、点数一致 |
| `GlbWriterTest` | chunk 对齐、accessor min/max、索引类型 |

### 9.2 真机验证

设备已连接（realme RMX5200 / Android 17 / 骁龙 SM8850）。必须实测：

1. 同一张图分别用场景/模型模式生成，截图对比
2. 旋转到侧面，确认能看到纵深而不是纸片
3. 导出文件拉到电脑，用 MeshLab 打开截图
4. `adb shell am instrument` 跑端到端测试（项目里已有 `InferencePipelineTest` 的写法）

### 9.3 报告

写 `docs/STAGE5.md`，包含：改动清单、实测数据（Z 跨度/展宽比/延迟/文件大小）、
已知问题、未验证项。**不要写「已通过」除非真的跑过。**

## 关键技术约束（都是本项目已踩过的坑）

1. **不要用 `com.sun.net.httpserver`**：Android 单测编译单元里没有。
2. **不要直接依赖 `android.opengl.Matrix`**：JVM 单测会报 not mocked，
   项目里已有自实现的 `render/MatrixMath.kt`，继续用它。
3. **`OrtSession.run()` 是阻塞的**：协程取消不能中断，取消只能在阶段边界生效。
4. **ORT 版本必须是 1.22.0**：1.23.0 在这台设备上 SIGILL 崩溃（已验证），
   1.20/1.21 的 native 库 16KB 未对齐。
5. **不要 import `androidx.compose.foundation.layout.weight`**：
   会命中 internal 符号编译失败，RowScope/ColumnScope 的扩展隐式可用。
6. **纹理必须与深度图同构**：都走 letterbox 到正方形，否则写 UV 会撕裂。
7. **`GLUtils.texImage2D` 后不要翻转 V**：行 0 已经是 t=0。

## 开工前请先确认

1. 读一遍现有 `inference/ReliefMeshBuilder.kt`、`render/ReliefGlRenderer.kt`，
   理解当前几何与渲染的数据流。
2. 列出本阶段要改/新增的文件清单，以及会影响的现有文件。
3. 说明你打算怎么分步验证（每步的验收标准）。
4. **等我确认后再开始写代码。**

---

## 提示词正文结束
