# RESEARCH_NOTES.md — 阶段 0 事实核查（不编造 API）

> 抓取日期：**2026-11-26**（Asia/Shanghai）。
> 说明：`huggingface.co` 主站在本机网络下 `fetch failed`，模型元数据改由 **hf-mirror.com** 镜像 API 读取；仓库源码走 `raw.githubusercontent.com` 与 GitHub API，均 200。
> 标记：`[已核实]` = 有官方来源；`[未验证]` = 推断，需真机/编译验证。

---

## 1. ZETIC Melange Image-to-3D 官方样例

来源：`https://github.com/zetic-ai/ZETIC_Melange_apps/tree/main/apps/Image-to-3D`
`[已核实]`

README 原文要点：
- "Image to 3D runs a single-photo depth pipeline locally with Melange."
- 模型：`realtonypark/Depth-Anything-V2-Small`（Melange dashboard 上的编译产物）
- **Input `(1, 3, 518, 518)` float32 RGB in `[0, 1]`；Output `(1, 518, 518)` float32 relative inverse depth**
- Android 侧：Jetpack Compose + **OpenGL ES relief viewer**；iOS 侧 SwiftUI + SceneKit
- "A physical device is required for the Melange runtime. **The first launch downloads and caches the model; after that, inference runs locally.**"
- 使用前提：需要在 `mlange.zetic.ai` 注册拿 **Melange API key**

Android 工程实测配置（`Android/app/build.gradle.kts`，原样）：
- `namespace = "ai.zetic.demo.imageto3d"`，`compileSdk = 35`，**`minSdk = 31`**（注释：`// com.zeticai.mlange:runtimes floor`），`targetSdk = 35`
- JDK 17；Compose BOM `2024.12.01`；`composeOptions.kotlinCompilerExtensionVersion = "1.5.10"`
- 依赖 `implementation("com.zeticai.mlange:mlange:1.8.1")`（注释说明 1.8.x 才有 manifest 的 target 名如 `EXECUTORCH_FP32`）
- `packaging.jniLibs.useLegacyPackaging = true` + `pickFirsts` 收敛各 ABI 的 `libc++_shared.so`
- AndroidManifest 仅声明 `INTERNET`、`CAMERA`，**无存储权限**（用 FileProvider 分享临时文件）

SDK 调用形状（`DepthModel.kt`，原样签名）：
```kotlin
ZeticMLangeModel(
    context,
    AppConfig.PERSONAL_KEY,      // "YOUR_MLANGE_KEY"
    AppConfig.MODEL_NAME,        // "realtonypark/Depth-Anything-V2-Small"
    null,                        // version: latest
    ModelMode.RUN_AUTO,
    QuantType.FP32,
    { p: Float -> onProgress(p) },
)
```
张量：`Tensor(directByteBuffer, DataType.Float32, intArrayOf(1, 3, 518, 518))` → `model.run(arrayOf(input))` → 取 `outputs.first().data`。

几何参数（`AppConfig.kt`）：`FOV_Y_DEGREES=60f`、`PLANE_Z=2.0f`、`RELIEF_DEPTH=0.4f`（z 位移占宽度比例）、`MESH_STRIDE=1`、`EDGE_THRESHOLD=0.07f`（原始视差差超过则丢四边形）。

**SDK 缓存/下载 API**（`https://docs.zetic.ai/llms-full.txt`，Cache Management 页）`[已核实]`：
- `downloadInBackground(...)` → `BackgroundDownloadHandle`；`getBackgroundDownloadStatus(...)`；`stopBackgroundDownload(...)`；`removeDownloadedModel(...) → ModelRemovalResult`
- 状态枚举：`queued / resolving / downloading / verifying / installed / failed / stopped`（Android 为大写枚举）
- 停止返回 `STOPPED / ALREADY_FINISHED / NOT_FOUND`
- `cacheHandlingPolicy`：后台下载默认 `KEEP_EXISTING`，构造器默认 `REMOVE_OVERLAPPING`
- **文档中未提供"指定本地权重目录"或"离线导入"的 API** → 这是 D-02 的直接动因。

---

## 2. litert-community/Idol（B 分支）

来源：`https://github.com/john-rocky/litert-models/blob/main/idol/README.md`（镜像自 litert-community/Idol）+ `hf-mirror.com/api/models/litert-community/Idol`
`[已核实]`

- 流水线：`speridlabs/idol` + turbo LoRA（5 步），LiteRT `CompiledModel` 执行
- 两种形态：
  - **默认形态**（仓库根）：**65,536 Gaussians / 20 graphs**（denoiser 22 个中间 block 共享 1 张图、Gaussian decoder 6 个中间图共享 1 张），FP16
  - `262k/` 形态：**262,144 Gaussians / 46 graphs**（每 block 一张图），FP16 + fp32 累加
- 背景移除 BiRefNet 走 CPU，其余走 GPU（ML Drift / OpenCL）
- **目标机型：Galaxy S26 (12GB)、Pixel 11 Pro；仅 arm64；手机需 ≈8.5GB 空闲空间**（262k 形态 8.2GB）
- 文件清单：29 个文件 / **7.2GB**（默认形态）；带 262k 共 53 个文件 / 7.2GB
- 权重来自三个仓库：`litert-community/Idol`、`litert-community/DINOv3-ViT-H16plus-Idol-LiteRT`（**gated，需先在 Hub 接受 DINOv3 License**）、`litert-community/DIS-ISNet-LiteRT`（可选，仅 262k 的 GPU 抠图）
- 输出：标准 3DGS `.ply`；结果轮播 12s/圈；拖动旋转、双指缩放；保留最近 5 次结果
- 错误文案示例："Model files are missing. Run scripts/install_to_device.sh"、"Not enough memory for <graph> ..."

许可证（HF 元数据）`[已核实]`：
- `litert-community/Idol`：**apache-2.0**，gated=false，125 个文件，lastModified 2026-11-15
- `litert-community/DINOv3-ViT-H16plus-Idol-LiteRT`：**license: other**，**gated: auto**（10 个文件）
- `speridlabs/idol`（原论文实现）：apache-2.0

---

## 3. Depth-Anything-V2-Small 权重

| 仓库 | 许可证 | 文件 |
|---|---|---|
| `depth-anything/Depth-Anything-V2-Small` | **apache-2.0**，gated=false | `depth_anything_v2_vits.pth`（PyTorch 原始） |
| `onnx-community/depth-anything-v2-small` | **apache-2.0**，gated=false | `onnx/model.onnx`(94.5MB)、`model_fp16`(47.3MB)、`model_int8`(26.0MB)、**`model_q4f16`(18.2MB)**、`model_q4`(26.1MB)、`model_bnb4`(24.9MB)、`model_uint8`(26.0MB)、`model_quantized`(26.0MB) |

`[已核实]`（hf-mirror API，`?blobs=true` 取尺寸）

> 注：ONNX 版本由社区导出，**其导出脚本与算子兼容性未在本机验证**；是否含 ImageNet 归一化、输入是否被固定为 518×518，需在阶段 3 用 `netron` / `onnx.checker` 实际读取 graph 输入输出后确认（做好 letterbox 与归一化在图外的兜底）。

---

## 4. 依赖可用性（Maven）

| 依赖 | 最新可见版本 | 状态 |
|---|---|---|
| `com.zeticai.mlange:mlange` | 1.10.0（稳定）/ 1.11.0-alpha.3 | `[已核实]` Maven Central 有 |
| `onnxruntime-android`（`com.microsoft.onnxruntime`） | 1.32.0 | `[已核实]` |
| `io.github.sceneview:sceneview` | 4.74.0 | `[已核实]` |
| `androidx.camera:camera-camera2` | 1.7.0 | `[已核实]` |
| `tensorflow-lite`（旧包名） | 2.17.0 | `[已核实]`（本方案不用） |
| `com.google.ai.edge.litert:litert` | 2.4.0 | `[已核实]`（B 分支才会用） |

> 版本在阶段 1 落地时会锁进 `gradle/libs.versions.toml`；上表只证明"能拉到"，**不代表已编译通过**。

---

## 5. 明确未验证项（阶段 0 结束时）

1. ~~本机无 Android SDK / Gradle / 真机~~ → **已补齐 JDK 17 + Android SDK + Gradle，阶段 1 编译已实测通过**，见 `VALIDATION.md`。仍**无真机**，运行期结论依旧未验证。
2. Melange 无密钥时能否命中本地缓存离线推理（官方只说"首启下载并缓存，之后本地推理"）。
3. ORT 在 arm64 中端机 518×518 ViT-S 的实测延迟与内存峰值。
4. `onnx-community` 导出的 ONNX 输入契约（是否固定 518、是否内置归一化）。
5. Photo Picker 在 API 26–28 的实际交互。
6. 国产 ROM 上 MediaStore Downloads 的可见性与二次确认行为。
7. `gltf-validator` 对我们自写 GLB 的校验结果（阶段 5）。

---

## 6. 本地复现验证命令（占位待阶段 1 填实）

```powershell
# 1) 编译
./gradlew :app:assembleDebug --stacktrace

# 2) 检查 APK 体积与 ABI
Get-Item app/build/outputs/apk/debug/app-debug.apk | Select-Object Length
& "$env:ANDROID_HOME\build-tools\35.0.0\aapt2.exe" dump badging app/build/outputs/apk/debug/app-debug.apk

# 3) 确认 APK 内无权重
& "$env:ANDROID_HOME\build-tools\35.0.0\aapt2.exe" list app/build/outputs/apk/debug/app-debug.apk | Select-String -Pattern "onnx|tflite|pth"

# 4) 离线验证：下载完成后开飞行模式，观察 logcat 是否有网络调用
adb shell cmd connectivity airplane-mode enable
adb logcat -s ImageTo3D:* | Select-String "E_NET"
```
