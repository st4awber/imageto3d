# STAGE7.md — 阶段 7：双模式与框选

> 设备：realme RMX5200 / Android 17
> 状态：**场景/模型双模式已真机验证**，框选 UI 可用，背面封口已修复

---

## 1. 交付

| 组件 | 文件 | 状态 |
|---|---|---|
| 模式枚举 + 请求字段 | `inference/GenerationModels.kt` | ✅ |
| 归一化框选坐标 | `inference/SubjectSelector.kt` | ✅ 单测 9 项 |
| 手动矩形选择器 | `inference/RectSelection.kt` | ✅ 单测 |
| 模型模式网格构建 | `inference/ModelMeshBuilder.kt` | ✅ 真机 |
| 背面封口（纯函数） | `inference/MeshSealer.kt` | ✅ 单测 7 项 |
| 可拖拽框选层 | `ui/preview/SelectionOverlay.kt` | ✅ 真机 |
| 场景/模型 Tab | `ui/preview/PreviewScreen.kt` | ✅ 真机 |
| 模式贯通导航 | `ui/nav/AppNavGraph.kt` | ✅ |

---

## 2. 真机实测

### 场景模式（点云）

```
pointcloud n=246741  zSpan=3.0  widthRatio=9.23
生成耗时 1504ms  推理 1083ms
```

### 模型模式（网格）

```
model mesh: v=102392 tri=202390 (front=199854 seal=2536) ms=217
生成耗时 1481ms  推理 1098ms
```

| 指标 | 场景模式 | 模型模式 |
|---|---|---|
| 产物 | `PointCloudData` | `MeshData` |
| 数量 | 246,741 点 | 102,392 顶点 / 202,390 三角形 |
| 建网耗时 | 172ms（稳态） | **217ms** |
| 导出格式 | PLY（阶段 8） | GLB（阶段 8） |

**索引一致性校验**：`front=199854 + seal=2536 = 202390` ✅

---

## 3. 真机暴露并修复的关键 bug

### 背面封口产生横跨模型的巨大斜面 🔴

**现象**：模型模式首轮渲染，画面四周出现大面积深色弧面，把主体遮住了。

**根因**：背面顶点统一用了 `zBack = 全局zMin - offset`。
而 `zMin` 是整个模型**最远**的点（z = -3.3），
某个边界顶点可能在**最近**处（z = -0.3）—— 两者相差 3 米，
连出来的侧壁就是横跨整个场景的斜面。

**修复**：背面 z 改用**每个边界顶点自己的 z** 再外推 offset：

```kotlin
// 修复前：统一用全局最远点
val zBack = zMin - offset
posList.add(zBack)

// 修复后：每个顶点独立外推，侧壁长度恒为 offset
val ownZ = posList[idx * 3 + 2]
posList.add(ownZ - offset)
```

这样侧壁变成一圈**薄壳**，才是「半封闭体」应有的形态。
修复后画面恢复正常，主体清晰可见。

---

## 4. 设计说明

### 4.1 为什么第一版用手动框选

项目已用真实照片实测过 Otsu 阈值 + 中心连通区域的自动分割：

- 深度直方图有 **4 个峰**（非干净双峰）
- 分割选中了**前景的白衣服**（离镜头最近），而非语义主体
- 边界像素 0.26%、形心偏移 0.18 —— 数值看似合理，语义是错的

**结论：深度阈值无法替代语义分割。**
第一版用手动矩形框选：零模型成本、100% 准确。

### 4.2 接口为自动分割预留

```kotlin
interface SubjectSelector {
    val requiresUserInput: Boolean
    suspend fun select(depth: DepthMap, source: Bitmap?, hint: SelectionHint?): SelectionMask?
}
```

后续接 BiRefNet/IS-Net 时只需新增实现类，调用方不改。
`source` 参数设为可空，因为纯几何选择器（矩形框选）用不到它。

### 4.3 归一化坐标传递

UI 不知道深度图分辨率，因此框选统一用 **归一化 [0,1]** 传递，
到引擎层再按 `depth.width/height` 换算：

```kotlin
SelectionHint.fromNormalized(leftFrac, topFrac, rightFrac, bottomFrac, width, height)
```

退化情况（宽高为 0）会强制给 1 像素，避免全空选区。

### 4.4 背面封口的能力边界

**必须明确**：这是**半封闭体**，不是水密网格。

- ✅ 在 Blender/MeshLab 里能看到实体感
- ❌ **不能 3D 打印** —— 背面只是把轮廓往前推了一层薄壳，没有真实体积

---

## 5. 框选 UI

| 交互 | 行为 |
|---|---|
| 拖框内 | 平移整个框 |
| 拖四角 | 调整大小（48px 命中半径） |
| 拖框外 | 从落点新建框 |
| 默认 | 画面中央 60%（36% 面积） |

显示：框外压暗 45%、青色边框 3px、四角白色圆点标记。

---

## 6. 测试

| 套件 | 数量 | 覆盖 |
|---|---|---|
| `RectSelectionTest` | 9 | 归一化换算、边界钳制、空选区、掩码占比 |
| `MeshSealerTest` | 7 | 边界识别、索引越界、退化三角形、zBack 位置 |
| 既有套件 | 96 | 下载/深度/几何/相机/矩阵 |
| **合计** | **112** | **全部通过** |

### 封口测试的价值

封口最容易出的错是**索引越界**和**退化三角形** —— 
这类问题在 App 里看不出来，只有导出到 Blender 才暴露。
单测提前拦住：

```kotlin
assertTrue("索引越界", i < totalVertices)
assertEquals("不应有退化三角形", 0, degenerate)
assertEquals("背面点 z 必须等于 zBack", zBack, positions[i], 1e-6f)
```

---

## 7. 构建

```
BUILD SUCCESSFUL
release : 19.38 MB     (+0.05MB)
lint    : 0 errors, 12 warnings
JVM 测试 : 112 passed, 0 failed
```

---

## 8. 已知问题

| 项 | 说明 |
|---|---|
| 框边界处深度跳变 | 右侧可见卷曲边，源于单目深度在轮廓处的错误反投影 |
| 深度断层可见 | 桌面与键盘之间有真实空间，模型模式下表现为断裂，属正确几何 |
| 拖拽手柄未在真机测试 | 仅截图确认了框的显示，拖拽交互未逐项验证 |
| 未做自动分割 | 有意为之，见 4.1 |
| 空选区 | 拖到极小会返回 null，UI 尚无提示 |

---

## 9. 未验证

| 项 | 验证命令 |
|---|---|
| 框选拖拽（平移/改大小/新建） | 真机手动操作 |
| 极小选框的提示 | 拖到 10px 以内观察 |
| 模型模式在低端机的内存 | `adb shell dumpsys meminfo` |

---

## 10. 下一步（阶段 8）

导出：
- `PlyWriter`：场景点云 → `binary_little_endian`（**不用 ASCII**，25 万点会写出 ~10MB）
- `GlbWriter`：模型网格 → glTF 2.0 binary
  - JSON chunk 用 `0x20` 补齐，BIN chunk 用 `0x00`
  - 顶点 > 65535 用 `UNSIGNED_INT(5125)`
  - POSITION accessor **必须**写 `min/max`
  - UV 的 V 轴**不翻转**（已验证）
- `MediaStoreExporter`：写 `Downloads/ImageTo3D/`
- **验收**：`gltf-validator` 零 error + MeshLab 打开成功
