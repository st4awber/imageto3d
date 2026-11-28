# PROJECT_STATUS.md — 项目汇总与后续任务

> 生成时间：2026-11-27　｜　分支汇总
> 目标：完全端侧的「图片 → 3D 场景预览与保存」Android MVP
> 包名 `com.zhongguan.imageto3d`　｜　arm64-v8a　｜　minSdk 26 / targetSdk 35

---

## 一、当前状态总览

| 项 | 值 |
|---|---|
| 完成阶段 | **0 – 9 + 多视角** |
| JVM 测试 | **242 项，0 失败** |
| 仪器测试 | 6 个套件（真机跑过） |
| Release APK | **19.48 MB**（约束 <100 MB ✅） |
| Lint | 0 errors, 32 warnings |
| 权重 | 外置，APK 内 0 字节 ✅ |
| 深度模型 | **Depth Anything V3**（144.5 MB，DIRECT 方向） |
| 真机验证 | realme RMX5200 / Android 17 / 骁龙 SM8850 |

```
BUILD SUCCESSFUL
release : 19.48 MB
tests   : 242 passed, 0 failed
```

### 多视角重建（新增）

| 项 | 值 |
|---|---|
| 配准算法 | ICP（体素哈希 + 多尺度） |
| 配准耗时 | **1.34 秒 / 对**（优化前 11.9 秒） |
| 真机对应率 | 62.7% |
| 融合 | 142.7 万 → 38.8 万点 |
| 适用范围 | **独立物体**，不适合街景/风景 |

详见 [docs/MULTIVIEW.md](./docs/MULTIVIEW.md)。

---

## 二、已完成的工作（按阶段）

### 阶段 0：选型与规划

产出 `PLAN.md` / `DECISIONS.md` / `docs/INTERFACES.md` / `docs/RESEARCH_NOTES.md`。

**核心决策**：选 A（单目深度 → 3D）而非 B（Idol 3DGS）。
但核查时发现硬冲突 —— **ZETIC Melange 运行时需 Personal Key 向 CDN 拉模型**，
与「自托管 + SHA256 自校验」约束冲突，且官方样例 minSdk=31。
因此确定 **D-02 双后端**：Melange（A）+ ONNX Runtime（A′，默认兜底）。

**关键事实核查**（不编造 API，均附来源）：

| 项 | 结论 |
|---|---|
| Depth-Anything-V2-Small 输入 | `(1,3,518,518)` float32 `[0,1]` |
| 输出 | `(1,518,518)` relative inverse depth（**大 = 近**） |
| 图内归一化 | **无**，需在预处理阶段做 |
| 许可证 | Apache-2.0 |
| Idol（B） | ≈8.5GB，DINOv3 gated(auto) 且 license=other |

### 阶段 1：工程骨架

Gradle KTS + Compose 导航 + CameraX 拍照 + Photo Picker + 权限 + 首页/设置页。

**环境从零搭建**（本机原本无 Android SDK，且系统 JDK 25 与 AGP 8.x 不兼容）：

| 组件 | 版本 |
|---|---|
| JDK | Temurin **17.0.21.1**（独立于系统 JDK 25） |
| Android SDK | platform 35 + build-tools 35.0.0 |
| Gradle | 8.11.1 wrapper |
| AGP / Kotlin | 8.7.3 / 2.0.21 |

### 阶段 2：模型下载

`ResumableDownloader`（Range 断点续传）+ SHA256 + 原子改名 + 存储守卫 + WorkManager 后台下载。

**真实权重已回填**：

```
文件     onnx/model.onnx (fp32)
大小     99,060,839 字节
SHA256   afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c
```

真机实测：下载 → 强杀进程 → `.part` 保留 237,834 字节 → 续传 → **SHA256 完全匹配**。

### 阶段 3：端侧推理

`OrtDepthEngine` + 五阶段进度 + 取消 + `DebugArtifacts`（`depth.png` / `mesh.json` 落盘）。

**真机实测**：

```
output shape = 1x518x518   floats = 268324
inferenceMs  = 1094 – 1523
```

### 阶段 4：OpenGL ES 预览

自写 GLES 3.0 渲染器 + `OrbitCamera` + 手势（单指旋转已验证）。

真机：`GL initialized, GLES=OpenGL ES 3.2`，268,324 顶点 + `UNSIGNED_INT` 索引正常渲染。

### 阶段 5：几何重构（平面浮雕 → 针孔透视）

**这是最关键的一次重构**。旧实现的 x/y 固定，只有 z 摆动，本质是位移贴图：

| 指标 | 旧浮雕 | 新针孔 | 要求 |
|---|---|---|---|
| Z 跨度 | 0.924 | **3.0** | > 2.0 |
| 远近展宽比 | 1.0（无锥） | **9.23** | > 2.0 |
| 建网耗时 | — | **172ms**（稳态） | < 400ms |
| 推理延迟 | 1.2–1.5s | 1.49s | 不变 |

**焦距走的是真实相机内参**：`focal=241.71 src=camera-intrinsics`。

Python 交叉验证：`MAX_DIFF = 4.79%`（阈值 5%）。

### 阶段 6：点云渲染

`PointCloudRenderer` 独立着色器 + 每点大小（按 z 预计算）+ 圆形点精灵。

真机验证：旋转后显示器屏幕**明显向后倾斜**，左右边框形成空间包裹 —— 已非纸片。

### 阶段 7：双模式与框选

场景（点云 → PLY）/ 模型（框选 → 三角化 + 背面封口 → GLB）双模式。

| 模式 | 产物 | 数量 | 建网 |
|---|---|---|---|
| 场景 | 点云 | 246,741 点 | 172ms |
| 模型 | 网格 | 102,392 顶点 / 202,390 三角形 | 217ms |

---

## 三、真机暴露并修复的 Bug 清单

**这些全部是编译期发现不了、只有真机才会暴露的问题。**

| # | 问题 | 根因 | 阶段 |
|---|---|---|---|
| 1 | 选图后无限转圈 | Photo Picker 授权**非持久**，URI 传递后失效 | 1 |
| 2 | 拷贝成功仍读不到 | `Uri.fromFile()` 不可被 `contentResolver` 读 | 1 |
| 3 | 文件正常仍报错 | `inJustDecodeBounds=true` 时 `decodeStream` 正常返回 null，被 `?:` 判成失败 | 1 |
| 4 | **16 KB 对齐失败** | ORT 1.20.0 的 `libonnxruntime4j_jni.so` PT_LOAD=4096 | 2 |
| 5 | **拍照后崩溃** | CameraX 回调在后台线程，直接调 `navController.popBackStack()` | 1 |
| 6 | 预览黑屏 | **误判** —— 实测是环境太暗（像素最大值 9/255） | 4 |
| 7 | 纹理竖向撕裂 | 纹理用原图宽高比，网格按 letterbox 正方形建 | 4 |
| 8 | 画面上下颠倒 | `GLUtils.texImage2D` 行 0 已是 t=0，却又做了 `1-v` | 4 |
| 9 | ORT 张量 4 倍膨胀 | 传 `ByteBuffer` 而非 `FloatBuffer` | 3 |
| 10 | **ORT 1.23.0 SIGILL** | 预编译 `.so` 用了 SoC 不支持的指令 | 3 |
| 11 | 8 项测试全灭 | 纯几何层直接调 `android.util.Log`（JVM 未实现） | 5 |
| 12 | 近远展宽比 0.113 | 按**有符号** z 排序，近远颠倒 | 5 |
| 13 | min/max 被离群点主导 | 应改用 2/98 分位 | 5 |
| 14 | 修复不生效 | `SceneBuilder` 与 `PointCloudCore` **两份重复实现** | 5 |
| 15 | 建网 20058ms | JIT 冷启动，非算法问题 | 5 |
| 16 | 模型离屏幕太远 | 半径用「到原点距离」而非包围盒 | 6 |
| 17 | 取景系数裁切 | 用 1.55× 但几何下限是 1.732× | 6 |
| 18 | **背面封口巨大斜面** | 背面 z 用全局 `zMin`（最远点），跨越 3 米 | 7 |

### 两个值得记住的教训

**ORT 版本矩阵**（两个互相牵制的约束）：

| 版本 | 16KB 对齐 | 能否运行 |
|---|---|---|
| 1.20.0 | ❌ | — |
| 1.21.0 | ❌ | — |
| **1.22.0** | ✅ | ✅ **采用** |
| 1.23.0 | ✅ | ❌ SIGILL |

只测对齐会选 1.23，只测运行会选 1.20，两边都不满足。

**重复实现让修复白费**：阶段 5 改完 `PointCloudCore` 后测试数值一字未变，
因为 `SceneBuilder` 里还有一份几乎相同的 `computeStats`。已删除重复实现，
现在 `SceneBuilder` 只负责取色，几何与统计全部委托 `PointCloudCore`。

---

## 四、架构现状

```
modeldownload/  ModelManifest, ResumableDownloader, Sha256, StorageGuard,
                ModelDownloadWorker, DownloadScheduler
inference/      ImageTo3DEngine (接口)
                  └─ OrtDepthEngine
                ProjectionConstants  常量唯一真相源
                PinholeProjector     针孔反投影 + 焦距回退
                DepthSampler         双线性 + LUT + 局部梯度
                PointCloudCore       纯几何核心（无 Android 依赖）
                SceneBuilder         取色 + 委托
                ModelMeshBuilder     三角化 + 背面封口
                MeshSealer           封口纯函数
                SubjectSelector / RectSelection
                GeometryConfig       回滚开关
                DebugArtifacts       depth.png / mesh.json
render/         ReliefGlRenderer, PointCloudRenderer,
                OrbitCamera, MatrixMath (纯 Kotlin), GlShaders
camera/         CameraCaptureScreen, ImageLoader, PhotoPicker,
                PickedMediaStore, PhotoFileStore
ui/             home / preview / generating / settings / onboarding
data/           Prefs (DataStore)
```

### 三条设计约束（已固化）

1. **纯逻辑不依赖 Android** —— `PointCloudCore` / `MatrixMath` / `PinholeProjector`
   全部可在 JVM 单测直接跑。曾因 `android.util.Log` 与 `android.opengl.Matrix`
   导致测试无法执行，已分别改为可注入回调与自实现矩阵。
2. **单一真相源** —— 投影常量在 `ProjectionConstants`，几何与统计在 `PointCloudCore`。
   禁止第二份实现。
3. **回滚开关** —— `GeometryConfig.active = RELIEF` 可切回旧浮雕做 A/B 对比。

---

## 五、测试体系

**JVM 单测 112 项**：

| 套件 | 数量 | 覆盖 |
|---|---|---|
| OrbitCameraTest | 14 | 旋转/钳制/缩放/取景/矩阵无 NaN |
| PinholeProjectorTest | 11 | **透视方向锁定**、展宽、焦距回退 |
| RectSelectionTest | 10 | 归一化换算、边界钳制、掩码占比 |
| DepthSamplerTest | 8 | 双线性、越界、梯度 |
| MatrixMathTest | 8 | 透视公式、lookAt 正交性 |
| ManifestValidatorTest | 8 | 占位拒绝、大小校验 |
| ResumableDownloaderTest | 8 | 下载/续传/SHA/HTTP 错误 |
| SceneBuilderTest | 8 | **Z 跨度、展宽比**、掩码、光照 |
| MeshSealerTest | 7 | 索引越界、退化三角形 |
| ReliefGeometryTest | 7 | 旧几何常量（保留） |
| DepthMapTest | 6 | 鲁棒归一化、除零 |
| FocalLengthResolverTest | 5 | 三级回退 |
| StorageGuardTest | 5 | 存储不足分支 |
| CancelTest | 3 | 取消语义 |
| PreProcessorTest | 3 | ImageNet 常量、NCHW |
| GeometryCrossCheckTest | 1 | Python 交叉验证数值出口 |

**仪器测试 4 个**：`InferencePipelineTest` / `TextureGeometryTest` /
`PinholeGeometryDeviceTest` / `PerspectiveDiagnosticTest`。

运行方式（比 `connectedAndroidTest` 可靠，后者装 APK 阶段会超时）：

```powershell
gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e class <类名> \
    com.zhongguan.imageto3d.test/androidx.test.runner.AndroidJUnitRunner
```

---

## 六、环境说明

```
D:\AI-Workplace\3D\
  .toolchain/                  JDK17 + Android SDK + Gradle（已 gitignore）
    env.ps1                    激活脚本
  tools/check_elf_align.ps1    16KB 对齐门禁
```

**每个新会话必须做**：

```powershell
. .\.toolchain\env.ps1
.\gradlew.bat :app:testDebugUnitTest
```

---

## 七、待做的事（按优先级）

### ~~P0 — 阶段 8：导出~~ ✅ **已完成**

**两项验收全部通过**：

| 验收项 | 结果 |
|---|---|
| `gltf-validator` 零 error | ✅ **0 error / 0 warning**（真机导出的 GLB） |
| MeshLab 打开成功 | ✅ 用户确认可打开 |

真机实测：

```
PLY  3,666,523 B   244,420 点   z 跨度 3.0
GLB  5,925,516 B   102,392 顶点 / 201,810 三角形，内嵌 PNG
路径 Download/ImageTo3D/imageto3d_yyyyMMdd_HHmmss.{ply,glb}
```

### 原计划（留档）

| 任务 | 要点 |
|---|---|
| `export/PlyWriter.kt` | `binary_little_endian 1.0`，**不用 ASCII**（25 万点会写出 ~10MB） |
| `export/GlbWriter.kt` | magic `0x46546C67`；JSON chunk 用 `0x20` 补齐，BIN 用 `0x00` |
| GLB 索引类型 | 顶点 > 65535 用 `UNSIGNED_INT(5125)` |
| GLB POSITION accessor | **必须**写 `min/max`，否则校验器报错 |
| GLB UV | V 轴**不翻转**（已验证 `texImage2D` 行 0 即 t=0） |
| `export/MediaStoreExporter.kt` | `Downloads/ImageTo3D/`，`IS_PENDING=1` → 写完置 0 |
| 文件名 | `imageto3d_yyyyMMdd_HHmmss.ply` 或 `.glb` |

**验收（两项都必须真实执行）**：

1. `gltf-validator` 零 error —— **我可以跑**（Python CLI）
2. MeshLab 打开成功 —— **需要你来做**（Windows 图形应用，我无法运行）

### P1 — 阶段 9：端到端测试与报告

- 飞行模式端到端跑通（下载完成后断网生成）
- 抓包验证零上传
- `README.md` 标注「已实测」
- `THIRD_PARTY_LICENSES.md`
- 真机导出 PLY/GLB 并核对

### P2 — 已知缺陷修补

| 项 | 说明 |
|---|---|
| 取消不能中断推理 | `OrtSession.run()` 阻塞，只能等阶段边界（ORT 固有限制） |
| ~~双指缩放 / 双击复位未验证~~ | ✅ 已真机验证通过 |
| 框选拖拽未逐项验证 | 仅截图确认了框的显示 |
| ~~低内存路径未验证~~ | ✅ 已真机验证 + 7 项单测 |
| `nearXSpan` 偏高 21% | 遮挡边界的错误反投影，属单目深度噪声 |
| 框边界深度跳变 | 右侧可见卷曲边，同上 |
| 背面封口非水密 | **不能 3D 打印**，只有实体观感 |

### P3 — 未实现（原计划内但延后）

| 项 | 说明 |
|---|---|
| `IdolEngineStub`（B 分支） | 只留接口，8.5GB 权重与 GPU delegate 未接 |
| `AutoSegmentationSelector` | 只有骨架，需接 BiRefNet/IS-Net |
| Room 最近导出记录 | `build.gradle.kts` 里没有 room 依赖 |
| Melange 后端（A） | 需 Personal Key，且 minSdk 31 |

---

## 八、文档索引

| 文件 | 内容 |
|---|---|
| `PLAN.md` | 总体计划、架构、分阶段验收 |
| `DECISIONS.md` | 11 条 ADR（选型、双后端、格式、渲染…） |
| `docs/RESEARCH_NOTES.md` | 事实核查与来源链接 |
| `docs/INTERFACES.md` | 关键接口签名 |
| `docs/STAGE1..7.md` | 各阶段报告（含实测数据） |
| `docs/DEVICE_TEST_RESULTS.md` | 真机实测记录 |
| `docs/DEVICE_TESTING.md` | 真机验证手册（10 章 45+ 勾选项） |
| `docs/VALIDATION.md` | 验收矩阵（全部已实测） |
| `docs/ACCEPTANCE.md` | **最终验收报告** |
| `SIGNING.md` | 签名密钥生成与保管 |
| `docs/FIXES.md` | 已知问题修复记录 |

---

## 九、一句话总结

**阶段 0–9 全部完成，MVP 闭环打通。**

「选图 → 端侧推理 → 3D 预览 → 导出 Downloads」全链路真机验证通过，
几何从错误的平面浮雕重构为正确的针孔透视（Z 跨度 0.924 → 3.0），
双模式（点云 PLY / 网格 GLB）可用，**飞行模式可完整生成**，
GLB 通过 Khronos 官方校验器零 error 且 MeshLab 可打开，
140 项单测全过，release **19.39 MB**。

### 阶段 8/9 的关键成果

| 项 | 结果 |
|---|---|
| PLY（场景模式） | 3.67 MB，244,420 点，Python 独立解析结构正确 |
| GLB（模型模式） | 5.93 MB，`gltf-validator` **0 error**，MeshLab 打开成功 |
| 离线生成 | 飞行模式下 PLY + GLB 导出全部成功 |
| 零上传审计 | 源码树仅 `modeldownload/` 一处网络调用 |
| 无缓存全量构建 | `--rerun-tasks` 41s，`FROM-CACHE: 0` |

### 阶段 8 修掉的 3 个 bug

1. **GLB min/max 精度丢失** —— `"%.6f"` 格式化 float 导致往返失真，
   校验器报 4 个 `ACCESSOR_MIN_MISMATCH`。改用 `Float.toString()` 后归零。
   **只有跑官方校验器才能发现。**
2. **`MeshData.texture` 硬绑 Bitmap** —— 15 项 GLB 测试在 JVM 全灭。
   改为可空 + `pngBytesOverride` 注入，测试得以真实执行。
3. **`MediaStore.Downloads` 的 API 级别** —— lint 报 `NewApi`，
   加 `@RequiresApi(Q)` 显式标注。
