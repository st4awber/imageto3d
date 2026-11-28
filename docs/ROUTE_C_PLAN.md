# ROUTE_C_PLAN.md — 路线 C 方案与提示词：3D Gaussian Splatting

> 2026-11-27　｜　本文件只产出方案与提示词，不改代码
> 技术事实均经一手来源核实：ML-Sharp-QNN 官方 README + 你的设备实测

---

## 一、先回答你的两个问题

### Q1：手机上能做「人读图 → 填 JSON → 模板渲染」吗？

**技术上能，但对你的目标没有意义。**

| 环节 | 手机上 | 说明 |
|---|---|---|
| 人读图 → 填 JSON | 勉强 | 一张户型图几十上百条墙/门洞/家具数据，手机上手工录入不现实 |
| JSON → three.js 渲染 | 可以 | WebView 跑 three.js 完全可行 |
| 第一人称走进去 | 可以 | three.js + 碰撞检测能跑 |

**但它解决的不是你的问题**：

- zep 的输入是**建筑平面图**（带尺寸的图纸），不是照片
- 几何是**人手工定义的墙和家具**，不是从像素重建
- 它自己的 SKILL.md 写明「模板仅演示单层、直角墙与基本陈设」

**zep 是「拿图纸搭场景」，你要的是「拿照片重建场景」。** 手机上做那套，
等于让人在手机上手工建模，比用 Blender 还慢。

可借鉴的只有工程学：`check_rooms.js` 的连通性验证、「先交付最小可用版本」的节奏、离线打包验收清单。

### Q2：MLSharp-3D-Maker 那个 HuggingFace 仓库

核实结果：

```
GemosDodo/MLSharp-3D-Maker-by-GemosDodo
  license: apache-2.0   gated: false   文件数: 3
  内容: MLSharp-3D-Maker-by-GemosDodo.zip + README.md
```

它是**别人打包的整合包**，不是原始工程。原始是 Apple `apple/ml-sharp`（Python/PyTorch），本身没有 Android 端。

**真正关键的是我找到的这个**：

```
kjckangshifu/ML-Sharp-QNN
  "Port Apple's SHARP to on-device Android via Qualcomm QNN HTP"
  Kotlin+Compose / C++ / QNN   38 stars   GPL-3.0   更新 2026-11-10
```

它已经把整条链路做完：单图 → 35 个 patch 推理 → 3D Gaussian → 导出 `.ply`，
全程离线跑在骁龙 HTP 上。**这才是路线 C 的真参照。**

---

## 二、你的设备够不够（已实测）

```
你的设备        : SM8850 (canoe) / Android 17 (API 37) / arm64-v8a
ML-Sharp-QNN 要求: 骁龙 8 Gen 2+ (HTP v73+) / Android 12+ (API 31+) / arm64
官方测试机      : HTP v79 (Snapdragon 8 Elite)
```

**结论：硬件完全够，达到官方测试级别。**

---

## 三、路线 C 的真实成本

| 项 | 数值 | 影响 |
|---|---|---|
| 模型体积 | **~650 MB**（5 个 DLC，W8A16） | 是现在 94.5MB 的 **6.9 倍** |
| 可选焦距模型 | +639 MB（AnyCalib FP16） | 无 EXIF 时才需要 |
| 运行时 | **Qualcomm QNN SDK 2.48.0**（专有） | 需下载 + `copyQnnLibs` 步骤 |
| 构建工具 | NDK 29 + CMake 3.22 + C++ | 现有工程纯 Kotlin，要加 native 层 |
| 推理切块 | **35 个 patch** | 单图多次推理，耗时可观 |
| 输出 | 3DGS `.ply`（非网格） | 不能直接 3D 打印 |
| **许可证** | **GPL-3.0** | 见下 |

### 许可证必须先想清楚

ML-Sharp-QNN 是 **GPL-3.0**，有传染性：链接它的代码，你的 APK 也必须 GPL 开源。

| 方案 | 做法 | 后果 |
|---|---|---|
| **C1 直接用** | 集成 ML-Sharp-QNN | App 必须 GPL 开源。个人/学习用途没问题 |
| **C2 只抄思路** | 自实现 + Apache 的 GaussForge + 自己写 QNN 绑定 | 工作量大，不被传染 |
| **C3 上游直采** | Apple SHARP（AML-R）+ 自己做 ONNX→DLC 转换 | 最难，但许可最干净 |

**建议：先按 C1 做通验证效果。** 效果好且要商用，再考虑 C2 重写。

---

## 四、你现在的东西怎么办

**不要删。** 现有 0–8 阶段是一套完整可用的 MVP，价值在于：

| 保留项 | 理由 |
|---|---|
| 下载器（SHA256 + 断点续传） | 650MB 模型更需要它，直接复用 |
| 存储守卫 / 低内存降级 | 650MB 场景下更重要 |
| 相机 + Photo Picker + EXIF | 焦距读取是关键输入，直接复用 |
| 权限 / 引导页 / 设置页 | 复用 |
| 导出（MediaStore） | 复用，PLY 通道已经写好 |
| `PointCloudRenderer` | 3DGS 需要新的 splat 渲染器，但可作降级方案 |

**建议架构：双引擎并存**

```
ImageTo3DEngine (现有接口)
  ├─ OrtDepthEngine        现有：深度 → 点云/网格（保留，作为轻量兜底）
  └─ SharpGaussianEngine   新增：SHARP → 3DGS .ply（高保真）
```

用户可在设置页选「快速模式 / 高保真模式」。

---

## 五、分阶段计划

| 阶段 | 内容 | 产出 | 预估 |
|---|---|---|---|
| **9A** | 可行性验证 | 跑通 ML-Sharp-QNN 官方 APK，用你自己的照片试 | 0.5 天 |
| **9B** | 环境搭建 | QNN SDK 2.48.0 + NDK 29 + CMake，构建通过 | 1 天 |
| **9C** | 引擎接入 | `SharpGaussianEngine` 实现 `ImageTo3DEngine` | 3–5 天 |
| **9D** | 模型下载 | 650MB 多文件下载 + 校验（复用现有下载器） | 1–2 天 |
| **9E** | 3DGS 渲染 | splat 渲染器（或外包给 SceneView/Filament） | 3–5 天 |
| **9F** | 双引擎与设置 | 模式切换 + UI | 1–2 天 |
| **9G** | 测试与报告 | 真机验证 + 文档 | 1–2 天 |

**合计 11–18 天。** 比路线 A（3 天）重，但这是唯一能达到"立体、能转"的方案。

---

## 六、三个必须先验证的风险点

### 风险 1：QNN SDK 获取

ML-Sharp-QNN 要求 QNN SDK **2.48.0**，需从高通下载（无需登录，但要浏览器 UA）。
**先验证能不能下到**，下不到整条路线就断了。

### 风险 2：3DGS 渲染

3D Gaussian Splatting 的渲染需要专用的 splat 光栅化器（不是普通点云渲染）。
现有 `PointCloudRenderer` 不能直接用。选项：

| 选项 | 说明 |
|---|---|
| 抄 ML-Sharp-QNN 的渲染器 | 最省事，但受 GPL 传染 |
| 用 SceneView/Filament | 需确认是否支持 3DGS |
| 自己写 splat 光栅化 | 工作量大，需理解协方差投影 |

### 风险 3：35 个 patch 的耗时

35 次推理在手机上的实际耗时未知。官方说"1 秒"是**GPU/桌面**数据。
手机上可能是几十秒。**必须实测**。
---

## 七、提示词（可直接粘贴到主对话）

### 阶段 9A：可行性验证（先做这个，做完停下）

```
继续这个项目。这次要换技术路线：从「单目深度 → 点云/网格」升级到
「**3D Gaussian Splatting**」，目标是真正能转着看、有立体感的 3D。

## 背景

当前阶段 0–8 已完成（112 项单测全绿，release 19.38MB）。但效果 diagnosing 后
确认有物理上限：单目深度只有正面 2.5D，转过去是空的，而且深度被 min-max
归一化压成了两极（实测：点云分成极近和极远两坨，中间空）。

已经核实了技术路径（不要再重复调研）：

```
kjckangshifu/ML-Sharp-QNN  —  Port Apple SHARP to Android via QNN HTP
  Kotlin + Compose / C++ / Qualcomm QNN SDK 2.48.0
  单图 → 35 patch 推理 → 3D Gaussian → 导出 .ply，全程离线跑在 HTP 上
  License: GPL-3.0（注意传染性）
  要求: 骁龙 8 Gen2+ (HTP v73+) / Android 12+ / arm64-v8a

设备实测: SM8850 (canoe) / Android 17 (API 37) / arm64-v8a
  → 硬件完全够（官方测试机是 HTP v79 / 8 Elite）
```

## 本阶段只做一件事：可行性验证

**不要写任何代码，不要改现有工程。** 只做验证，产出结论。

## 任务

### 1. 获取并构建 ML-Sharp-QNN

```powershell
$ref = "D:\AI-Workplace\3D\.toolchain\ref\ml-sharp-qnn"
git clone https://github.com/kjckangshifu/ML-Sharp-QNN.git $ref
```

先读它的 README 和 `local.properties` 要求，列出**缺什么**：

- QNN SDK 2.48.0 是否已下载（下载地址在 README 里）
- NDK 29.0.14206865 是否已装
- CMake 3.22.1 是否已装

现有环境已有：JDK 17（`.toolchain/jdk17`）、Android SDK 35、Gradle 8.11.1。
**不要动现有的 `.toolchain` 结构**，新依赖放同级目录。

### 2. 模型文件

```
HuggingFace: kjcpc/ML-Sharp-QNN
  路径: dlc/w8a16/
  5 个 DLC，约 650 MB
国内镜像: hf-mirror.com
```

先**只下载 1 个最小的 DLC** 验证下载链路通不通，不要一开始拉全部 650MB。

### 3. 构建并安装官方 APK

```powershell
# 按 README: 先 copyQnnLibs / copyQnnSkel，再 assembleRelease
& $ref\gradlew.bat :app:assembleDebug
adb install -r $ref\app\build\outputs\apk\debug\app-debug.apk
```

### 4. 真机实测（核心）

设备已连接（RMX5200 / SM8850 / Android 17）。用**你自己的照片**跑一次：

```
adb shell am start -n <ML-Sharp-QNN 的包名>/.MainActivity
# 截图记录每一步
adb exec-out screencap -p > step1.png
```

**必须实测并记录**：

| 指标 | 怎么测 |
|---|---|
| 单图推理耗时 | 看 App 内计时或 adb logcat 时间戳 |
| 峰值内存 | `adb shell dumpsys meminfo <包名>` |
| 导出 PLY 大小 | `adb shell ls -la /sdcard/Download/` |
| 旋转观看效果 | 截图（转到侧面、背面）|
| 是否真的比现有好 | 与现有 `imageto3d_*.ply` 对比截图 |

### 5. 对比分析

把 ML-Sharp-QNN 导出的 PLY 拉到本机，与现有的做对比：

```python
# 点数、包围盒、高斯数量、文件结构（3DGS PLY 有 f_dc_0..2 / opacity / scale_0..2 / rot_0..3 属性）
```

## 输出要求

写 `docs/STAGE9A_FEASIBILITY.md`，包含：

1. **环境清单**：缺什么、装了什么、各自版本
2. **实测数据**：推理耗时、内存、PLY 大小（真机数字，不要估算）
3. **截图对比**：现有 vs ML-Sharp-QNN，正/侧/背三个角度
4. **结论**：值不值得迁移。如果效果好，进入 9B；如果不行，说明具体卡在哪
5. **风险清单**：QNN SDK 获取、GPL 传染、渲染器缺失、35 patch 耗时

## 明确不做的

- 不改现有工程的任何代码
- 不下载 650MB 全量模型（除非最小文件验证通过）
- 不做 3DGS 渲染器（那是 9E 的事）

**做完停下等我确认，不要自动进入下一阶段。**
```

---

### 阶段 9B–9G 要点（等 9A 结论后再展开）

| 阶段 | 关键决策点 |
|---|---|
| **9B 环境** | QNN SDK 能否拿到；native 构建链是否稳定 |
| **9C 引擎** | `SharpGaussianEngine` 实现 `ImageTo3DEngine`；35 patch 如何调度 |
| **9D 下载** | 650MB 多文件：复用 `ResumableDownloader`，但需要支持多文件清单 |
| **9E 渲染** | 三条路选一：抄 ML-Sharp-QNN 的（GPL）/ SceneView / 自写 splat 光栅化 |
| **9F 双引擎** | 设置页加「快速 / 高保真」切换，现有引擎保留 |
| **9G 收尾** | GPL 合规（若选 C1 则整个 App 要开源）、文档、许可证清单 |

---

## 八、一句话总结

**你的硬件够、路径通、参照实现现成。**唯一的代价是：650MB 模型、GPL 传染、
以及要加一层 C++/QNN。但这是目前**唯一能让「转着看」真正成立**的方案。

先做 9A，花半天验证。如果 ML-Sharp-QNN 的实测效果好，再投入 11–18 天迁移；
如果不好，就回头做路线 A（修深度归一化，3 天），至少把现有的做扎实。
