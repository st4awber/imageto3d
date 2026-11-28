# PLAN.md — 路线1：完全端侧 图片→3D 场景预览与保存（MVP 计划书）

> 状态：阶段 0（选型 + 计划）。**本阶段不含业务代码**。
> 包名：`com.zhongguan.imageto3d`｜栈：Kotlin + Jetpack Compose + Gradle KTS｜ABI：arm64-v8a｜minSdk 26 / targetSdk 35
> 文档版本：v0.1（2026-11-26）｜作者：阶段 0 产出

---

## 1. 阶段 0 结论（一句话版）

**主线选 A**：单目深度（Depth-Anything-V2-Small）→ 深度图 → **深度浮雕网格（textured relief mesh）** → 导出 **GLB**，预览用**自写 OpenGL ES 3.0 渲染器**（同时兼容 SceneView/Filament 作为 GLB 兜底查看器）。
**把 B（Idol / 3DGS）挡在第一版之外**，只留 `ImageTo3DEngine` 接口 + 文档位。
**关键发现（必须前置告知）**：ZETIC Melange 的运行时按设计需要 **Personal Key + 模型 Key** 才能拉取模型。为保证「模型自托管下载 + SHA256 校验 + 飞行模式离线」三条硬约束不被第三方密钥绑架，阶段 0 决定在**同一接口下并列提供 A-CPU 兜底引擎**（自托管 ONNX 权重 + ONNX Runtime Mobile），详见 `DECISIONS.md` 的 D-02。

---

## 2. 目标与非目标

### 2.1 目标（MVP 必须达成）
| # | 目标 | 验收方式 |
|---|---|---|
| G1 | 拍照 / 相册选图 → 端侧生成 3D → 可旋转缩放预览 | 真机手动走通 |
| G2 | 原图零上传 | 代码审计 + 飞行模式端到端跑通 |
| G3 | 权重不进 APK，首启下载、SHA256 校验、断点续传、可取消 | 设置页可见 + 断网/断电续传测试 |
| G4 | 导出 GLB/PLY 到系统 Downloads，文件名带时间戳 | 桌面 MeshLab / 在线 viewport 打开 |
| G5 | 进度五阶段（下载/预处理/推理/后处理/预览）+ 取消 + 错误 + 存储不足 + 低内存/热节流提示 | 状态机单测 + 真机异常注入 |

### 2.2 非目标（本版明确不做）
- 多视角重建 / NeRF / 训练（单图只做**前向单目深度**，故 3D 是"浮雕"，不是 360° 物体）。
- 云端增强、账号体系、分享社区、埋点上报（**一律不引入网络写操作**）。
- B 分支（Idol）的实际集成、8.5GB 权重分发、GPU delegate 调优。
- 模型量化训练、自研网络结构。

---

## 3. 硬约束 → 实现手段 映射表

| 约束 | 实现手段 | 落点阶段 |
|---|---|---|
| Kotlin + Compose，KTS | `build.gradle.kts` + `libs.versions.toml`，Compose BOM + Material3 | 1 |
| 仅 arm64-v8a | `abiFilters += "arm64-v8a"`；native 依赖 `pickFirst` 收敛 libc++_shared | 1 |
| minSdk 26 / targetSdk 35 | `defaultConfig` 固定；API 26 兼容兜底（Photo Picker 走 `PickVisualMedia` 的兼容实现） | 1 |
| APK < 100MB | 权重外置；压缩 `android:extractNativeLibs=false`；release 开 R8；实测 `assembleRelease` 体积 | 1/6 |
| 权重下载到 app-specific external files | `context.getExternalFilesDir("models")`，逐文件 `.part` → 校验 → atomic rename | 2 |
| SHA256 校验 + 断点 + 重试 + 取消 | `HttpURLConnection` + `Range` 头；`Flow<DownloadState>`；`.part` 保留续传 | 2 |
| 图片不出设备 | 无任何上传代码路径；`INTERNET` 只用于权重 CDN；建议 release 用 networkSecurityConfig 白名单域名 | 2/6 |
| 飞行模式可生成 | 生成链路不触碰网络；模型就绪判定走本地清单校验 | 3/6 |
| CameraX + Photo Picker | `CameraX 1.4.x` ImageCapture → FileProvider；`PickVisualMedia` | 1 |
| 权限最小化 | Photo Picker 零权限；`READ_MEDIA_IMAGES`(33+) 与 `READ_EXTERNAL_STORAGE`(≤32) **仅兜底路径按需申请** | 1 |
| 预览 | GLB：SceneView/Filament 可选；**主路径：自写 GLES 3.0**（旋转/双指缩放/重置） | 4 |
| 导出 | `MediaStore.Downloads` + `RELATIVE_PATH=Download/ImageTo3D` + `IS_PENDING` | 5 |
| 状态/取消/错误/存储/热 | `GenerationState` 密封类 + `StorageGuard` + `ThermalMonitor`(`PowerManager`) + `ActivityManager.memoryClass` | 2–5 |
| 许可证记录 | `THIRD_PARTY_LICENSES.md` + 设置页可查 | 6 |

---

## 4. 架构（分层 + 数据流）

```
┌─────────────────────────── ui/ (Compose) ───────────────────────────┐
│ HomeScreen  OnboardingScreen  GeneratingScreen  PreviewScreen        │
│ SettingsScreen  RecentExportList        (StateFlow + ViewModel)      │
└───────────────▲──────────────────────────────────────▲──────────────┘
                │ UI State / Events                    │ RenderSurface
┌───────────────┴──────────────┐        ┌──────────────┴──────────────┐
│  data/  Repository  Room/DataStore │  │  render/  ReliefGlRenderer   │
│  (最近导出记录、设置、任务状态)      │  │  GestureController, Camera   │
└───────────────▲──────────────┘        └──────────────▲──────────────┘
                │                                       │ MeshData / GLB
┌───────────────┴───────────────────────────────────────┴──────────────┐
│  inference/  ImageTo3DEngine (接口)                                  │
│    ├── DepthEstimator (接口)                                         │
│    │     ├── MelangeDepthEstimator   (A  : ZETIC Melange SDK)        │
│    │     └── OrtDepthEstimator       (A′: ONNX Runtime Mobile)       │
│    ├── ReliefMeshBuilder  (depth → 顶点/法线/UV/索引)                 │
│    └── PostProcessor      (平滑/降噪/边缘剔除/包围盒归一化)           │
└───────────────▲──────────────────────────────────────────────────────┘
                │ 权重文件
┌───────────────┴──────────┐   ┌──────────────────────────────────────┐
│ modeldownload/           │   │ export/  GlbWriter  PlyWriter        │
│ Manifest, Downloader,    │   │ MediaStoreExporter (Downloads)       │
│ Sha256, StorageGuard     │   └──────────────────────────────────────┘
└──────────────────────────┘
        ▲
   camera/ (CameraX 拍照, FileProvider)
```

### 数据流（一次生成）
```
Bitmap(原图, EXIF 已校正)
  → 预处理: letterbox 到 518×518 / RGB float32[0,1]（ImageNet 归一化在图内）
  → 推理: 1×3×518×518 → 1×518×518 relative inverse depth (larger = closer)
  → 后处理: 2/98 分位鲁棒归一化 → 可选双边滤波 → 转视差
  → 建网: 平面参考 z=2.0、RELIEF_DEPTH=0.4×width、FOV_Y=60°、边缘阈值剔除破面
  → 产物: MeshData(positions/normals/uv/indices) + 共享纹理(原图, ≤2048)
  → 预览: GLES 3.0 直传 VBO/IBO（零中转）
  → 导出: GLB（glTF 2.0 binary，含 PNG 纹理）｜点云模式导出 PLY 1.4 binary_little_endian
```

---

## 5. 目录结构

```
3D/
├─ settings.gradle.kts
├─ build.gradle.kts
├─ gradle.properties
├─ gradle/libs.versions.toml
├─ gradle/wrapper/...
├─ gradlew / gradlew.bat
├─ PLAN.md                       ← 本文件
├─ DECISIONS.md                  ← ADR 决策记录
├─ README.md                     ← 阶段 6 产出
├─ THIRD_PARTY_LICENSES.md       ← 阶段 6 产出
├─ docs/
│  ├─ INTERFACES.md              ← 阶段 0 关键接口定义
│  ├─ RESEARCH_NOTES.md          ← 阶段 0 事实核查与来源
│  ├─ VALIDATION.md              ← 阶段 6 实测/未验证矩阵
│  └─ CREATION_PROCESS.md        ← 阶段 7 创作过程说明
└─ app/
   ├─ build.gradle.kts
   ├─ proguard-rules.pro
   └─ src/main/
      ├─ AndroidManifest.xml
      ├─ assets/
      │  ├─ model_config.json     ← 下载清单（URL/SHA256/大小/版本）
      │  ├─ models/               ← 调试用：adb push 的本地权重（.gitignore）
      │  └─ notices/              ← 许可证原文
      ├─ res/ (xml/file_paths.xml, values/strings.xml, mipmap, ...)
      └─ java/com/zhongguan/imageto3d/
         ├─ App.kt  MainActivity.kt
         ├─ ui/
         │  ├─ theme/
         │  ├─ nav/AppNavGraph.kt
         │  ├─ home/HomeScreen.kt  HomeViewModel.kt
         │  ├─ onboarding/OnboardingScreen.kt
         │  ├─ generating/GeneratingScreen.kt  GeneratingViewModel.kt
         │  ├─ preview/PreviewScreen.kt  PreviewViewModel.kt
         │  ├─ settings/SettingsScreen.kt  SettingsViewModel.kt
         │  └─ components/ (StageProgress, LogSummary, ErrorBanner, ThermalHint)
         ├─ camera/
         │  ├─ CameraCaptureScreen.kt  CameraController.kt
         │  └─ PhotoPicker.kt          ← PickVisualMedia 封装
         ├─ inference/
         │  ├─ ImageTo3DEngine.kt      ← 统一接口（A / A′ / B 共用）
         │  ├─ EngineRegistry.kt       ← 能力探测与选择
         │  ├─ GenerationModels.kt     ← Stage/Progress/Result/Error
         │  ├─ depth/
         │  │  ├─ DepthEstimator.kt
         │  │  ├─ MelangeDepthEstimator.kt      (A)
         │  │  └─ OrtDepthEstimator.kt          (A′ 兜底)
         │  ├─ ReliefMeshBuilder.kt
         │  ├─ PreProcessor.kt
         │  ├─ PostProcessor.kt
         │  └─ idol/IdolEngineStub.kt  ← TODO 占位，不实现
         ├─ render/
         │  ├─ ReliefGlRenderer.kt  GlPrograms.kt  MeshBuffers.kt
         │  ├─ OrbitCamera.kt  GestureController.kt
         │  └─ GlbSceneView.kt (SceneView/Filament 可选路径)
         ├─ export/
         │  ├─ SceneExporter.kt  GlbWriter.kt  PlyWriter.kt
         │  └─ MediaStoreExporter.kt
         ├─ modeldownload/
         │  ├─ ModelManifest.kt (model_config.json 解析)
         │  ├─ ResumableDownloader.kt
         │  ├─ Sha256Verifier.kt
         │  ├─ ModelInstaller.kt
         │  └─ StorageGuard.kt
         └─ data/
            ├─ db/ (Room: ExportRecord)
            ├─ prefs/ (DataStore: onboarding 完成、离线模式、引擎偏好)
            └─ repo/ExportRepository.kt  ModelRepository.kt
```

---

## 6. 分阶段计划（每阶段独立可验收）

| 阶段 | 交付物 | 验收 | 预估耗时 |
|---|---|---|---|
| 0 ✅ | PLAN / DECISIONS / INTERFACES / RESEARCH_NOTES | 你确认 | 已完成 |
| 1 | 可编译骨架：Gradle KTS + Compose 导航 + CameraX + Photo Picker + 权限 + 首页/设置占位 | `./gradlew assembleDebug` 通过；真机能进首页、能拍能选 | 0.5–1 天 |
| 2 | `modeldownload/`：清单解析、Range 续传、SHA256、存储检查、首启引导、取消/重试 | 断网续传、错 SHA256 拒绝、剩余空间不足拦截 | 1 天 |
| 3 | `inference/` A(+A′) 接入：图片→深度→网格，落盘中间文件（`depth.png`/`mesh.json` 便于排障） | 真机出网格；日志含耗时/顶点数 | 1.5–2 天 |
| 4 | `render/` GLES 3.0 预览 + 手势 + 进度/取消接线 | 旋转/缩放/复位流畅；取消立即生效 | 1–1.5 天 |
| 5 | `export/` GLB/PLY → MediaStore Downloads + 最近记录 + 错误处理 | 文件能在 MeshLab/在线 viewer 打开 | 1 天 |
| 6 | 端到端测试、README、VALIDATION、许可证清单 | 验收标准逐条打勾表 | 1 天 |
| 7 | 创作过程说明（AI 使用、端侧 vs 云端、边界、未验证项） | 文档评审 | 0.5 天 |

**节奏约定**：每阶段结束只交付「改动文件清单 + 编译命令 + 已知问题 + 下一步」，不倾倒大段代码。

---

## 7. 风险登记表

| ID | 风险 | 概率 | 影响 | 缓解 |
|---|---|---|---|---|
| R1 | Melange 需 Personal Key，且模型由其 CDN 下发 → 与「自托管 + SHA256」冲突 | 高 | 高 | D-02：接口并列 A′（ORT 自托管权重），密钥仅从 `local.properties` 注入，不入库 |
| R2 | Melange SDK minSdk 需 31（官方样例即 31） | 高 | 中 | D-02 双引擎：API 26–30 走 A′，31+ 可走 A |
| R3 | 单图深度只能做"浮雕"，用户预期是 360° 物体 | 中 | 中 | 首启引导 + README 明确写清能力边界；B 分支文档说明高保真路径 |
| R4 | 518×518 全网格 ≈ 26.8 万顶点，低端机内存/发热 | 中 | 中 | stride 可调（1→2）、索引用 UInt32、纹理上限 2048、热节流降级 |
| R5 | GLB 自写导出易错（bufferView 对齐、UV 翻转、索引类型） | 中 | 高 | 先落最小合规 GLB，用 `gltf-validator` + MeshLab 双验；PLY 作为兜底 |
| R6 | Photo Picker 在 API 26–29 走兼容实现（Play services 后端） | 低 | 低 | 兜底 `ACTION_OPEN_DOCUMENT`（零权限） |
| R7 | 在线/桌面查看器对 GLB 纹理压缩格式挑剔 | 低 | 低 | 只输出 PNG 纹理（不用 KTX2/BasisU） |
| R8 | 真机 ABI/内存差异导致推理失败 | 中 | 中 | 失败降级：输入尺寸 518→392；仍失败给明确错误码 |

---

## 8. 已实测 vs 未验证（阶段 0 结束时）

**已核实（有来源，见 RESEARCH_NOTES.md）**
- DA-V2 模型许可证 Apache-2.0（`depth-anything/Depth-Anything-V2-Small`、`onnx-community/depth-anything-v2-small` 均标 apache-2.0）。
- DA-V2-S 输入 `(1,3,518,518)` float32 [0,1]，输出 `(1,518,518)` relative inverse depth。
- Melange Android 依赖 `com.zeticai.mlange:mlange`（Maven Central 有 1.8.1/1.9.0/1.10.0；官方样例用 1.8.1、compileSdk 35、minSdk 31、JDK 17、Compose BOM 2024.12.01）。
- Idol：`litert-community/Idol` apache-2.0，默认形态 65,536 Gaussians / 20 graphs，安装需 ≈8.5GB；DINOv3 单独仓库 **gated(auto) 且许可为 other**。
- ONNX 权重体积：`model.onnx` 94.5MB、`model_fp16` 47.3MB、`model_int8` 26.0MB、`model_q4f16` 18.2MB。
- `onnxruntime-android` 最新 1.32.0；`io.github.sceneview:sceneview` 最新 4.74.0。

**未验证（不得写成已跑通）**
- 本机无 Android SDK/Gradle/真机 → **阶段 0 未做任何编译与运行**。
- Melange 在无密钥情况下能否命中本地缓存离线推理（官方只描述「首启下载并缓存，之后本地推理」，未提供 local-path API）。
- ORT Mobile 在 arm64 中端机上 518×518 ViT-S 的实测延迟（预期 1–3s，**必须真机实测**）。
- Photo Picker 在 API 26–28 的具体行为。
- 系统 Downloads 在国产 ROM 上的可见性。

---

## 9. 验收对照（阶段 6 时逐条打勾）
`./gradlew assembleDebug` 干净环境通过 ｜ 首启下载 + SHA256 ｜ 存储不足提示 ｜ 拍照/选图能生成且不 ANR ｜ 预览可旋转缩放 ｜ 导出可被外部查看器打开 ｜ 飞行模式可生成 ｜ 无隐藏上传 ｜ README 标注实测/未验证。
