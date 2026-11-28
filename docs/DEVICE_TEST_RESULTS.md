# DEVICE_TEST_RESULTS.md — 真机实测记录

> 设备：**realme RMX5200**，Android 17（SDK 37），骁龙 SM8850，15GB RAM，arm64-v8a
> 日期：2026-11-26　｜　APK：debug，`0.1.0-stage1`

---

## 总览

| 项 | 结果 |
|---|---|
| 安装 / 冷启动 | ✅ **388 ms**，无崩溃 |
| 首次引导页 | ✅ 模型体积正确显示 94.5 MB |
| **模型下载** | ✅ 设备端 SHA256 **完全匹配** |
| **断点续传** | ✅ 强杀后 `.part` 保留，续传后 SHA256 匹配 |
| **取消下载** | ✅ UI 显示「已取消」，`.part` 保留 |
| 存储显示 | ✅ 258.32 GB，与 `df` 一致 |
| 跨页状态同步 | ✅ 设置页→首页正确刷新 |
| Photo Picker | ✅ 弹出，**零权限** |
| 图片解码（相册） | ✅ 720×1568 |
| **相机拍照** | ✅ 权限弹窗→预览→拍照→解码 1024×768/EXIF 6 |
| 16 KB 对齐 | 🔴 失败 → ✅ 已修复 |

---

## 1. 模型下载 / 断点续传（核心验收）

### 1.1 完整下载

```
路径: /sdcard/Android/data/com.zhongguan.imageto3d/files/models/
      depth-anything-v2-small/v1.0.0/model.onnx
大小: 99,060,839 字节  (= 清单声明)
SHA256 实测: afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c
SHA256 声明: afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c
→ 完全匹配
```

### 1.2 断点续传（实测过程）

| 步骤 | 观察 |
|---|---|
| 下载中强杀进程（3 秒时） | 目录只剩 `model.onnx.part` = **237,834 字节**，无 `model.onnx` |
| 重新进入点下载 | `.part` 从 237,834 继续增长（3 秒时 3,554,738） |
| 完成后 | `model.onnx` = 99,060,839，`.part` 消失 |
| SHA256 | **匹配** |

**证明**：`.part` + Range 续传 + 原子改名 + SHA256 校验的完整链路在真机成立。

### 1.3 取消

| 项 | 实测 |
|---|---|
| UI 文案 | **「已取消」**（不是「失败」，验证了 `FileResult.Cancelled` 分离有效） |
| 按钮恢复 | 「下载模型」可点 |
| 模型占用 | 0 B |
| `.part` 保留 | ✅ 775,712 字节，可后续续传 |

> 注：首次尝试取消失败，因下载速度 7.8 MB/s、94 MB 仅需约 12 秒，点击太慢已完成。
> 第二次在 0.8 秒内点击才测到。**这是测试方法问题，非产品缺陷。**

### 1.4 存储显示

| 来源 | 值 |
|---|---|
| `adb shell df -h /sdcard` | 258G 可用 |
| App 设置页 | **258.32 GB** |

两者一致。

---

## 2. 相机拍照

| 检查项 | 实测 |
|---|---|
| 首次点「拍照」 | ✅ 弹系统相机权限框 |
| 允许后 | ✅ 进入相机页，显示「对准主体，保持画面稳定」 |
| 拍照按钮 | ✅ 可用 |
| 拍照后跳转 | ✅ 进入预览页 |
| 照片文件 | ✅ `IMG_20261126_181029.jpg`，1,144,026 字节，头 `FF D8 FF E1` |
| 解码结果 | ✅ `decoded 1024x768 orientation=6`（EXIF 旋转 90°） |

### 关于「预览黑屏」的澄清

测试时预览区全黑，一度被误判为 PreviewView 渲染故障。实际测量照片像素分布后确认：

```
图像 4096x3072
像素 min/max/mean = 0.0 / 9.0 / 3.281
max channel > 10 的像素: 0.000%
```

**结论**：环境极暗（手机平放对着桌面），进光量极低，成像最大像素值仅 9/255。
这是**正常成像结果，不是渲染 bug**。1.14 MB 的体积来自传感器噪声。

按此误判曾把 `PreviewView.ImplementationMode` 从 `COMPATIBLE` 改为 `PERFORMANCE`，**已回退**。

---

## 3. 真机暴露的 5 个真实 Bug（全部已修复）

| # | Bug | 根因 | 修复 |
|---|---|---|---|
| 1 | 选图后无限转圈 | Photo Picker 授予**非持久**读权限，URI 经导航传递后失效 | 回调里同步拷贝到私有目录 |
| 2 | 拷贝成功仍读不到 | `Uri.fromFile()` 不可被 contentResolver 读 | 改传绝对路径 String |
| 3 | 文件正常仍报错 | `inJustDecodeBounds=true` 时 `decodeStream` 正常返回 null，被 `?:` 判成失败 | 先判流，再判 bounds |
| 4 | 16 KB 对齐失败 | ORT 1.20.0 的 `libonnxruntime4j_jni.so` PT_LOAD=4096 | 升级到 1.23.0 |
| 5 | **拍照后崩溃** | CameraX 回调在**后台线程**，直接调 `navController.popBackStack()` | `mainHandler.post{}` 切回主线程 |

### Bug 5 崩溃堆栈（最有价值的一条）

```
FATAL EXCEPTION: pool-4-thread-1
java.lang.IllegalStateException: Method setCurrentState must be called on the main thread
  at NavController.popBackStack(NavController.kt:516)
  at AppNavGraph.kt:95
  at CameraCaptureScreen.kt:161        <- onImageSaved 回调
  at TakePictureRequest.lambda$onResult$1(TakePictureRequest.java:190)
  at ThreadPoolExecutor.runWorker(ThreadPoolExecutor.java:1100)
```

**根因**：给 `takePicture(options, executor, callback)` 传了后台线程池，
回调就在该线程执行，而 Compose 状态更新与 Navigation 都要求主线程。
**修复**：回调内统一 `mainHandler.post { ... }`。

---

## 4. 依赖变更

| 依赖 | 原 | 新 | 原因 |
|---|---|---|---|
| `onnxruntime-android` | 1.20.0 | **1.23.0** | 16 KB 对齐 |

| APK | 原 | 新 |
|---|---|---|
| debug | 36.8 MB | 55.2 MB |
| release | 19.4 MB | **20.3 MB** |

release 仍在 100 MB 内，余量约 80 MB。

---

## 5. 本次新增的自动化

| 项 | 说明 |
|---|---|
| `tools/check_elf_align.ps1` | 检查 APK 内所有 `.so` 的 PT_LOAD 对齐，可作为 CI 门禁 |
| `StorageGuardTest`（5 项） | 存储不足分支，用注入 probe 模拟，不破坏设备 |

单元测试合计 **24 项，0 失败**。

---

## 6. 尚未验证

| 项 | 原因 |
|---|---|
| 拒绝相机权限后的提示文案 | 点击坐标落到桌面，未复现 |
| 后台下载（WorkManager，按 Home 键继续） | 未测 |
| 飞行模式「离线生成」 | **阶段 3 未实现推理**，只能验证「无网络请求」 |
| 真实光照下拍照 | 需手持手机拍摄 |

---

## 7. 复现命令

```powershell
. .\.toolchain\env.ps1

# 干净安装
adb uninstall com.zhongguan.imageto3d
.\gradlew.bat :app:installDebug

# 冷启动
adb shell am start -W -n com.zhongguan.imageto3d/.MainActivity

# 模型完整性
adb shell "sha256sum /sdcard/Android/data/com.zhongguan.imageto3d/files/models/depth-anything-v2-small/v1.0.0/model.onnx"

# 16 KB 对齐门禁
.\tools\check_elf_align.ps1 -Apk app\build\outputs\apk\debug\app-debug.apk
```
