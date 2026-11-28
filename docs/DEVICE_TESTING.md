# DEVICE_TESTING.md — 真机验证手册

> 开发机无 Android 设备，本文所有步骤**均未执行**。
> 按此手册逐条勾选即可把 `[未验证]` 变成 `[已实测]`。

---

## 0. 前置：环境准备

```powershell
# 激活工具链（设置 JAVA_HOME / ANDROID_HOME）
. .\.toolchain\env.ps1

# 确认设备已连接（需开启 USB 调试）
adb devices -l

# 确认 ABI 是 arm64（本项目只出 arm64-v8a）
adb shell getprop ro.product.cpu.abi

# 确认系统版本 >= 26
adb shell getprop ro.build.version.sdk
```

**若 `adb devices` 显示 `unauthorized`**：在手机上点「允许 USB 调试」。  
**若显示空列表**：换数据线（很多线只供电）、检查驱动、或 `adb kill-server && adb start-server`。

---

## 1. 安装与启动

```powershell
.\gradlew.bat :app:installDebug

# 启动并测冷启动耗时
adb shell am start -W -n com.zhongguan.imageto3d/.MainActivity

# 盯崩溃
adb logcat -c ; adb logcat -s AndroidRuntime:E
```

| 检查项 | 期望 | 结果 |
|---|---|---|
| 应用出现在桌面 | 图标「图片转 3D」 | ☐ |
| 首次启动 | 出现引导页 | ☐ |
| 冷启动耗时 | < 2s | ☐ |
| 无崩溃 | logcat 无 FATAL | ☐ |

---

## 2. 首次启动引导

| 检查项 | 期望 | 结果 |
|---|---|---|
| 显示模型体积 | 约 94.5 MB | ☐ |
| 说明需联网 | 文案含「首次启动需联网下载」 | ☐ |
| 说明仅 arm64 | 文案含「仅支持 arm64」 | ☐ |
| 说明速度差异 | 文案含「速度取决于设备」 | ☐ |
| 点「去下载模型」 | 跳到设置页 | ☐ |
| 点「稍后再说」 | 进首页，不再显示引导 | ☐ |
| 杀掉进程重开 | 不再显示引导 | ☐ |

---

## 3. 模型下载（核心）

### 3.1 正常下载

```powershell
adb shell run-as com.zhongguan.imageto3d ls -l /sdcard/Android/data/com.zhongguan.imageto3d/files/models/depth-anything-v2-small/v1.0.0/
```

| 检查项 | 期望 | 结果 |
|---|---|---|
| 进度条前进 | 百分比持续增长 | ☐ |
| 显示速率 | 如 3.2 MB/s | ☐ |
| 完成后状态 | 「已就绪（离线可用）」 | ☐ |
| 文件大小 | model.onnx = 99,060,839 字节 | ☐ |
| 无 .part 残留 | 只有 model.onnx | ☐ |

### 3.2 断点续传（关键）

```powershell
# 下载到一半时强杀进程
adb shell am force-stop com.zhongguan.imageto3d

# 确认 .part 还在
adb shell run-as com.zhongguan.imageto3d ls -l /sdcard/Android/data/com.zhongguan.imageto3d/files/models/depth-anything-v2-small/v1.0.0/

# 重新打开 App → 设置页 → 点下载，观察是否从断点继续
```

| 检查项 | 期望 | 结果 |
|---|---|---|
| 强杀后 .part 保留 | 存在，大小 = 已下载量 | ☐ |
| 重下从断点继续 | UI 显示「（断点续传）」 | ☐ |
| 最终 SHA256 正确 | 完成后状态为「已就绪」 | ☐ |

### 3.3 取消

| 检查项 | 期望 | 结果 |
|---|---|---|
| 下载中点「取消」 | 按钮立即恢复 | ☐ |
| 状态显示 | 「已取消」，不是「失败」 | ☐ |
| .part 保留 | 可下次续传 | ☐ |

### 3.4 存储不足

| 检查项 | 期望 | 结果 |
|---|---|---|
| 可用 < 需要量时 | 提示「存储不足：需要 X，可用 Y」 | ☐ |
| 提示中的数字 | 与实际 df 接近 | ☐ |

### 3.5 SHA256 校验失败

```powershell
# 手动损坏已下载的文件
adb shell run-as com.zhongguan.imageto3d sh -c "echo X >> /sdcard/Android/data/com.zhongguan.imageto3d/files/models/depth-anything-v2-small/v1.0.0/model.onnx"
# 回设置页点「重新校验」→ 应显示未就绪
```

---

## 4. 离线生成（核心验收项）

```powershell
# 模型下载完成后开飞行模式
adb shell cmd connectivity airplane-mode enable

# 确认真的断网
adb shell ping -c 1 8.8.8.8

# 拍照/选图并完成生成（阶段 3-4 完成后）

adb shell cmd connectivity airplane-mode disable
```

| 检查项 | 期望 | 结果 |
|---|---|---|
| 飞行模式下能完成生成 | 成功出结果 | ☐ |
| 全流程无网络请求 | 抓包无出站流量 | ☐ |

抓包验证零上传（任选其一）：

```powershell
# 方式 A：看应用的网络用量增量
adb shell dumpsys netstats detail | Select-String com.zhongguan.imageto3d

# 方式 B：直接在设置里限制后台流量后仍能生成
adb shell cmd netpolicy add restrict-background-whitelist com.zhongguan.imageto3d
```

---

## 5. 拍照与选图

| 检查项 | 期望 | 结果 |
|---|---|---|
| 点「选图」 | 弹系统 Photo Picker，不弹权限框 | ☐ |
| 选图后 | 进预览页，方向正确 | ☐ |
| 点「拍照」首次 | 弹相机权限框 | ☐ |
| 允许后 | 进相机预览 | ☐ |
| 拍照后 | 照片方向正确（EXIF 已校正） | ☐ |
| 拒绝相机权限 | 显示「相机权限被拒绝，仍可从相册选图」 | ☐ |
| 拒绝后点「选图」 | 仍能正常选图 | ☐ |

方向校正重点验证：用手机横竖两个方向各拍一张，确认预览中不是横躺的。

---

## 6. 后台下载

| 检查项 | 期望 | 结果 |
|---|---|---|
| 下载中按 Home 键 | 下载继续 | ☐ |
| 锁屏后 | 下载继续 | ☐ |
| 切回前台 | 进度已推进 | ☐ |

---

## 7. 性能与稳定性

```powershell
# 生成时观察内存（阶段 3 后）
adb shell dumpsys meminfo com.zhongguan.imageto3d | Select-String TOTAL

# 观察发热状态
adb shell dumpsys thermalservice

# 帧率（预览页滑动时）
adb shell dumpsys gfxinfo com.zhongguan.imageto3d
```

| 检查项 | 期望 | 结果 |
|---|---|---|
| 生成时 UI 不卡死 | 可滚动、可点取消 | ☐ |
| 峰值内存 | < 512 MB | ☐ |
| 预览帧率 | > 50 fps | ☐ |

---

## 8. 记录实测数据（回填 VALIDATION.md）

| 项 | 你的实测值 |
|---|---|
| 设备型号 | |
| Android 版本 | |
| 芯片 | |
| 内存 | |
| 冷启动耗时 | |
| 模型下载耗时 / 速度 | |
| 深度推理耗时 | |
| 建网耗时 | |
| 总生成耗时 | |
| 峰值内存 | |

---

## 9. 无真机时的替代验证

| 手段 | 能验证 | 不能验证 |
|---|---|---|
| 单元测试（已做，19 项） | 下载器/校验器/取消逻辑 | UI、渲染、推理 |
| androidTest（已写，未跑） | 清单解析、assets 正确性 | 同上 |
| 模拟器 x86_64 | **不可用**，本项目只出 arm64-v8a | — |
| 云真机（Firebase Test Lab 等） | 安装、启动、UI 流程 | 需上传 APK |

模拟器不可用是硬限制：`abiFilters = arm64-v8a` 导致 x86_64 模拟器装不上。
若必须用模拟器，需临时加 x86_64 ABI，但 ONNX Runtime 性能不代表真机。
