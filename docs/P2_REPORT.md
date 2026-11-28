# P2 完成报告 — 已知缺陷修补

> 阶段 0–9 完成后，按 `PROJECT_STATUS.md` 的 P2 清单逐项处理。

---

## 1. 已完成

### 1.1 release 签名（发布阻塞项）✅

**问题**：之前产出的是 `app-release-unsigned.apk`，无法分发或安装。

**方案**：签名配置从 `local.properties` 或环境变量读取，
**绝不硬编码进仓库**；缺失时降级为 unsigned 并在构建日志警告（不中断 CI）。

```kotlin
val releaseStoreFile = signingValue("RELEASE_STORE_FILE", "RELEASE_STORE_FILE")
val hasReleaseSigning = listOf(...).all { it != null }

if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
else logger.warn("[ImageTo3D] 未配置发布签名，将产出 unsigned APK。...")
```

**实测**：

```
产物  app-release.apk   19.44 MB（不再是 -unsigned）
证书  CN=Test, OU=Dev, O=ImageTo3D, L=Local, ST=Local, C=CN
安装  adb install → Success
运行  versionName=1.0.0
```

> 用的是一次性测试密钥（`.toolchain/test-release.jks`，已 gitignore）。
> **正式发布前必须换成自己的密钥并妥善保管**，否则无法覆盖升级。

### 1.2 v1/v2/v3 签名全开 ✅

```kotlin
enableV1Signing = true   // Android 6 及以下
enableV2Signing = true   // Android 7+ 强制要求
enableV3Signing = true   // 密钥轮换支持
```

minSdk 26 只需要 v2，但全开不影响且便于将来降 minSdk。

### 1.3 版本号 ✅

`versionName` 从 `0.1.0-stage1` 更新为 **`1.0.0`**。

### 1.4 低内存路径测试覆盖 ✅

真机 `isLowRamDevice = false`，无法直接跑 350 宽分支。
把「设备判定」与「宽度选择」解耦后，后者可被完整单测：

```kotlin
assertEquals(500, GeometryConfig.targetWidth(isLowRam = false))
assertEquals(350, GeometryConfig.targetWidth(isLowRam = true))
// 内存估算：350² × 15 B ≈ 1.84 MB
assertTrue(bytes < 10L * 1024 * 1024)
```

新增 `GeometryConfigTest`（7 项）+ `ExportConventionTest`（4 项）。

---

## 2. 尝试过但放弃的验证方式

### 双指缩放的自动化验证（3 次尝试均失败）

目标：用 instrumentation 验证 `ScaleGestureDetector → OrbitCamera.zoom()` 调用链。

| 尝试 | 方法 | 结果 |
|---|---|---|
| 1 | 直接 `view.onTouchEvent(合成 MotionEvent)` | `scaleCalls=0`，detector 不认 |
| 2 | `UiAutomation.injectInputEvent` | detector 构造时 `Handler` 需要 Looper，测试线程没有 |
| 3 | 主线程构造 detector + 注入 | 仍然 `before=2.85 after=2.85` |

**结论**：`ScaleGestureDetector` 依赖 `ViewConfiguration` 的 `spanSlop`，
在无 View 附着的测试环境中行为与真机触摸差异过大。
这不是产品缺陷，是测试手段的局限。

**已有覆盖**：`OrbitCamera.zoom()` 的钳制、缩放方向、非法输入在
`OrbitCameraTest` 里有 4 项单测（JVM，真实执行）。
剩下的「detector 能否触发」只能真机手动验证。

**已删除**：3 个尝试性的手势测试文件（保留它们会让测试套件误导人）。

---

## 3. 仍需人工验证（P2 剩余）

| 项 | 为什么不能自动化 | 验证步骤 |
|---|---|---|
| **双指缩放** | 见 §2 | 真机：双指捏合，观察模型放大/缩小 |
| **双击复位** | 同上（GestureDetector 同类问题） | 真机：快速双击，视角回正 |
| **框选拖拽** | 需要连续的 touch 流与视觉反馈 | 真机：拖四角 / 拖框内 / 框外新建 |
| **存储不足提示** | 需要写满分区（会破坏设备数据） | 单测已覆盖 `StorageGuard`；真机需谨慎 |
| **拒绝相机权限提示** | 需要真实点击权限对话框 | 手动拒绝后看首页 `permissionMessage` |
| **后台下载** | 需要按 Home 键 + 等待 | 下载中按 Home，切回看进度推进 |
| **API 26–28 降级** | 只有 Android 17 设备 | 需 Android 8/9 设备 |
| **广角照片畸变** | 需要超广角镜头 | 超广角拍一张，看边缘是否拉伸 |

---

## 4. 最终状态

```
BUILD SUCCESSFUL
release : app-release.apk       19.44 MB  （已签名）
debug   : app-debug.apk         36.83 MB
lint    : 0 errors, 14 warnings
JVM 测试 : 151 passed, 0 failed   （原 140）
```

---

## 5. 改动文件

**修改**
```
app/build.gradle.kts   签名配置 + versionName 1.0.0
local.properties       测试密钥配置（已 gitignore）
```

**新增**
```
test/.../GeometryConfigTest.kt      7 项（低内存路径、内存估算、后端开关）
test/.../ExportConventionTest.kt    4 项（格式与 MIME 约定）
.toolchain/test-release.jks         一次性测试密钥（已 gitignore）
```

**删除**
```
androidTest/.../GestureDeviceTest.kt      合成事件方案不可行
androidTest/.../PinchInjectionTest.kt     注入方案不可行
androidTest/.../PinchDiagnosticTest.kt    诊断用，已完成使命
```
