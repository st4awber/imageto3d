# STAGE4.md — 阶段 4 报告：OpenGL ES 预览

> 设备：realme RMX5200，Android 17，骁龙 SM8850
> 状态：**已真机验证**（渲染、旋转手势、统计信息）

---

## 1. 真机实测

```
GL 版本   : OpenGL ES 3.2 V@0842.53 (Adreno)
mesh 上传 : vertices=268324  indices=1525674  texture=518x518  radius=1.697
三角形    : 516924
生成耗时  : 2238 ms   推理耗时: 1510 ms
```

| 验证项 | 结果 |
|---|---|
| GLES 3.0 上下文创建 | ✅ |
| 着色器编译链接 | ✅ 无报错 |
| 268,324 顶点 + UNSIGNED_INT 索引 | ✅ 正常渲染 |
| 纹理上传（518×518） | ✅ |
| 光照（方向光 + 半球环境光） | ✅ 立体明暗可见 |
| 单指旋转手势 | ✅ 验证通过 |
| 统计面板 | ✅ 顶点/三角形/耗时正确显示 |

---

## 2. 真机暴露并修复的 2 个渲染 bug

### Bug 1：纹理竖向条带撕裂 🔴

**现象**：首轮渲染模型被切成多条竖带，纹理严重错位拉伸。

**根因**：纹理用原图（`768×1024`，3:4），网格却按 letterbox 正方形（`518×518`）建立。
UV 把原图 [0,1] 映射到正方形几何上 → 宽高比不一致 → 撕裂。

**修复**：新增 `buildLetterboxTexture()`，让纹理走与深度图**完全相同**的 letterbox；
并用断言锁定契约（见 `TextureGeometryTest`）：

```
SOURCE      = 768x1024      ← 原图非正方形
TEXTURE     = 518x518       ← letterbox 后正方形
UV          = u:0..1  v:0..1
GEO_ASPECT  = 1.0
TEX_ASPECT  = 1.0           ← 一致
```

### Bug 2：画面上下颠倒 🔴

**根因**：`GLUtils.texImage2D` 上传 Bitmap 时，行 0（图像顶部）落在 `t=0`，
而我在 UV 里写了 `1f - v` 做"V 翻转"，导致顶部采样到底部。

**修复**：去掉翻转，直接用 `v`。注释里写明原因，避免后人再改回去。

---

## 3. 架构

```
ScenePreviewScreen (Compose)
  └─ AndroidView → ReliefGlSurfaceView
       ├─ OrbitCamera          手势 → yaw/pitch/distance
       ├─ ReliefGlRenderer     VBO/IBO/VAO + 着色器
       └─ 手势监听             单指旋转 / 双指缩放 / 双击复位

SceneHolder (ViewModel)  ← 生成结果跨页传递（不走 Bundle）
```

### 为什么场景不走导航参数

26.8 万顶点的 `MeshData` 约 **14.7 MB**，序列化进 Bundle 会触发
`TransactionTooLargeException`（阈值约 1 MB）。用 Activity 级 ViewModel 传引用。

### 为什么索引必须 UNSIGNED_INT

顶点数 268,324 > 65,535，`UNSIGNED_SHORT` 会溢出。GLES 3.0 支持 `GL_UNSIGNED_INT`
（这也是 `setEGLContextClientVersion(3)` 的原因，GLES 2.0 不支持）。

---

## 4. 测试

| 套件 | 数量 | 内容 |
|---|---|---|
| `OrbitCameraTest` | 11 | 旋转/俯仰钳制/yaw 环绕/缩放边界/复位/矩阵无 NaN |
| `MatrixMathTest` | 8 | 透视公式/lookAt 正交性/单位阵/退化输入 |
| 已有套件 | 40 | 下载/校验/存储/深度/几何 |
| **合计** | **59** | **全部通过** |

### 一个设计缺陷的修正

`OrbitCamera` 原本用 `android.opengl.Matrix`，导致 JVM 单测报：

```
java.lang.RuntimeException: Method setLookAtM in android.opengl.Matrix not mocked
```

**这不是测试环境问题，是设计缺陷**——相机数学与 GL 绑定过紧，无法被验证。
抽出自实现的 `MatrixMath`（纯 Kotlin 4×4 矩阵）后，投影/视图矩阵的正确性
可以被单元测试覆盖：

```kotlin
// 透视矩阵符合理论公式
assertEquals(f / aspect, m[0], 1e-5f)
// lookAt 把 eye 变换到原点
assertEquals(0f, x, 1e-4f)
// 旋转基正交
assertEquals(0f, dot(r0, r1), 1e-4f)
```

---

## 5. 构建

```
BUILD SUCCESSFUL
debug   : 36.77 MB
release : 19.33 MB
lint    : 0 errors
JVM 测试 : 59 passed
```

---

## 6. 已知限制

| 项 | 说明 |
|---|---|
| 双指缩放未真机验证 | 自动化难以模拟多指手势，需手动测试 |
| 双击复位未真机验证 | 同上 |
| 侧视角可见 letterbox 灰边 | 竖图 letterbox 是设计选择；旋转到侧面会看到灰色边缘 |
| 无背面几何 | 单图浮雕的固有限制，转到背面看到的是薄片 |
| 每帧重算矩阵 | 未做缓存，但 268K 顶点下帧率仍充足 |

---

## 7. 下一步（阶段 5）

导出到 Downloads：
- `GlbWriter`：glTF 2.0 binary（含 PNG 纹理）
- `PlyWriter`：点云 binary_little_endian
- `MediaStoreExporter`：写 Downloads/ImageTo3D，文件名带时间戳
- 最近导出记录（Room）
- 用 `gltf-validator` 验证 GLB 合规性
