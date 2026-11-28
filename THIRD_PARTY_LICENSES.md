# THIRD_PARTY_LICENSES.md — 第三方组件与许可证

> 本项目为端侧应用，**模型权重不打包进 APK**。
> 权重在首次启动时联网下载到 app 私有目录，下载前需用户确认。

---

## 1. 模型权重（外置，不随 APK 分发）

| 项目 | 值 |
|---|---|
| 模型 | Depth Anything V2 Small |
| 权重文件 | `onnx/model.onnx`（fp32，94.5 MB） |
| SHA256 | `afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c` |
| 来源仓库 | [onnx-community/depth-anything-v2-small](https://huggingface.co/onnx-community/depth-anything-v2-small) |
| 原始仓库 | [depth-anything/Depth-Anything-V2-Small](https://huggingface.co/depth-anything/Depth-Anything-V2-Small) |
| **许可证** | **Apache-2.0** |
| 商用 | 允许（需保留版权与许可声明） |

**分发要求**：Apache-2.0 要求分发时附带许可证副本与修改说明。
本项目未修改权重，仅原样下载使用。

**当前下载地址**：`https://hf-mirror.com/onnx-community/depth-anything-v2-small/resolve/main/onnx/model.onnx`

> 生产发布前建议改为自托管 CDN，通过 `-PmodelCdnBase=` 构建参数切换，SHA256 不变。

---

## 2. 运行时依赖

| 组件 | 版本 | 许可证 | 用途 |
|---|---|---|---|
| ONNX Runtime Android | **1.22.0** | MIT | 端侧推理 |
| AndroidX Core KTX | 1.15.0 | Apache-2.0 | Android 基础 |
| AndroidX Lifecycle | 2.8.7 | Apache-2.0 | ViewModel / 生命周期 |
| AndroidX Activity Compose | 1.9.3 | Apache-2.0 | Compose 宿主 |
| AndroidX Navigation Compose | 2.8.5 | Apache-2.0 | 页面导航 |
| AndroidX DataStore | 1.1.1 | Apache-2.0 | 偏好存储 |
| AndroidX ExifInterface | 1.3.7 | Apache-2.0 | EXIF 方向读取 |
| AndroidX WorkManager | 2.10.0 | Apache-2.0 | 后台下载 |
| Jetpack Compose BOM | 2024.12.01 | Apache-2.0 | UI 框架 |
| CameraX | 1.4.1 | Apache-2.0 | 相机 |
| Kotlin / kotlinx-coroutines | 2.0.21 / 1.9.0 | Apache-2.0 | 语言与协程 |
| Okio（DataStore 传递依赖） | 3.4.0 | Apache-2.0 | IO（无网络能力） |

### 唯一被移除的依赖

**Coil（图片加载库）** —— 因其传递依赖 `okhttp3`，会使 APK 内出现 HTTP 客户端，
与「零上传可审计」的约束冲突。已改用项目自有的 `ImageLoader`（`BitmapFactory` + EXIF）。

验证命令：

```powershell
# APK 的 dex 中不应出现任何 HTTP 客户端
# 解压 classes*.dex 后做字节串搜索：okhttp3 / okio / ktor / retrofit
```

---

## 3. 测试期依赖（不进入 APK）

| 组件 | 版本 | 许可证 |
|---|---|---|
| JUnit 4 | 4.13.2 | EPL-1.0 |
| kotlinx-coroutines-test | 1.9.0 | Apache-2.0 |
| AndroidX Test Ext JUnit | 1.2.1 | Apache-2.0 |
| AndroidX Test Runner | 1.6.2 | Apache-2.0 |

### 校验工具（仅开发机使用）

| 工具 | 版本 | 许可证 |
|---|---|---|
| gltf-validator | 2.0.0-dev.3.10 | Apache-2.0（Khronos Group） |
| MeshLab | — | GPL-3.0（仅用于人工验收，不参与分发） |

---

## 4. 构建工具链

| 工具 | 版本 |
|---|---|
| Android Gradle Plugin | 8.7.3 |
| Gradle | 8.11.1 |
| Temurin JDK | 17.0.21.1 |
| Android SDK Platform | 35 |
| Android Build Tools | 35.0.0 |

---

## 5. 未采用的备选方案

| 方案 | 未采用原因 |
|---|---|
| ZETIC Melange（A） | 运行时需 Personal Key 向第三方 CDN 拉模型，与自托管 + SHA256 自校验约束冲突；官方样例 minSdk=31 |
| litert-community/Idol（B） | 权重约 8.5 GB；依赖 `DINOv3-ViT-H16plus-Idol-LiteRT` 为 **gated(auto) + license=other**，无法自动下载 |

详见 [DECISIONS.md](./DECISIONS.md) 的 D-01 / D-02。

---

## 6. 合规检查清单

- [x] 所有权重外置，APK 内 0 字节
- [x] 每个依赖的许可证已记录
- [x] Apache-2.0 权重未修改，仅原样使用
- [x] 无 GPL 系依赖进入 APK（MeshLab 仅人工验收用）
- [x] 无第三方 HTTP 客户端（已验证 dex 扫描干净）
- [ ] **发布前需补**：在 App 内「设置 → 关于」加入许可证原文入口
