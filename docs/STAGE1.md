# STAGE1.md — 阶段 1 完成报告

> 日期：2026-11-26　｜　版本：0.1.0-stage1
> 状态：**编译已实测通过；运行未验证（无真机）**

---

## 1. 本阶段交付

可编译的 Android 工程骨架 + Compose 导航 + 拍照/选图 + 权限 + 首页/设置页 + 选图预览占位。

### 1.1 已实现的用户可见能力
| 能力 | 实现 | 状态 |
|---|---|---|
| 首页 | Compose + Material3，拍照/选图双入口 | 已实现，**未真机验证** |
| 拍照 | CameraX 1.4.1 + PreviewView + ImageCapture | 已实现，**未真机验证** |
| 选图 | ActivityResultContracts.PickVisualMedia（零权限） | 已实现，**未真机验证** |
| 权限 | 仅 CAMERA 按需申请；拒绝后不阻塞选图 | 已实现，**未真机验证** |
| 设置页 | 模型/存储/离线说明占位 | 已实现，**未真机验证** |
| 选图预览 | 本地解码 + EXIF 方向校正 + 显示 | 已实现，**未真机验证** |
| 导航 | Navigation Compose：home / camera / preview / settings | 已实现，**未真机验证** |

### 1.2 刻意做到的事
- **零权限选图**：Photo Picker 三条回退路径都不需要 READ_MEDIA_IMAGES。
- **拍照不申请存储权限**：输出走 FileProvider + getExternalFilesDir("camera/")。
- **APK 内无任何 HTTP 客户端**：见 §4 隐私扫描。
- **图片处理全在 IO 线程**：解码/EXIF 在 Dispatchers.IO，Compose 只读状态。

---

## 2. 构建实测

```
gradlew clean :app:assembleDebug :app:lintDebug :app:assembleRelease
BUILD SUCCESSFUL in 1m 31s
98 actionable tasks: 72 executed, 24 from cache, 2 up-to-date
```

| 指标 | 值 |
|---|---|
| Debug APK | 36.32 MB |
| Release APK（R8） | **19.19 MB**（目标 <100MB ✅） |
| Lint | **0 errors, 1 warning** |
| ABI | 仅 arm64-v8a ✅ |
| minSdk / targetSdk | 26 / 35 ✅ |

### 2.1 剩余 1 条 lint 警告（已判定为误报并抑制）
ObsoleteSdkInt：建议把 mipmap-anydpi-v26 合并进 mipmap-anydpi。
**实测该建议会导致构建失败**：
```
AAPT: error: resource mipmap/ic_launcher not found
```
aapt2 无法从无密度、无 API 限定符的 mipmap-anydpi 解析应用图标，因此保留 anydpi-v26 并在 lint.xml 中抑制该条，附注释说明原因。

---

## 3. 编译期发现并修复的问题（真实踩坑记录）

| # | 问题 | 现象 | 处理 |
|---|---|---|---|
| 1 | 显式导入 foundation.layout.weight | Cannot access 'RowColumnParentData?.weight': it is internal | 删除该导入（RowScope 扩展隐式可用） |
| 2 | 模板里换行符被当作真实换行 | Kotlin 字符串跨行 → Syntax error 连锁 11 条 | 改写为单行字符串 |
| 3 | coil 传递依赖 okhttp3 | release dex 出现 okhttp3/okio | **移除 coil**，改用自有 ImageLoader |
| 4 | mipmap-anydpi 无限定符 | AAPT resource linking failed | 保留 mipmap-anydpi-v26 |
| 5 | allowBackup 废弃 | lint DataExtractionRules | 补 dataExtractionRules + fullBackupContent=false |
| 6 | Android 14 部分照片访问 | lint SelectedPhotoAccess | 补 READ_MEDIA_VISUAL_USER_SELECTED |
| 7 | LocalLifecycleOwner 来源 | compose.ui 版本已废弃 | 改用 androidx.lifecycle.compose.LocalLifecycleOwner |

---

## 4. 隐私可审计性（实测）

对 **release APK** 的 classes*.dex 做字节串扫描：
```
okhttp3 / okio / HttpURLConnection / ktor / retrofit
→ PRIVACY SCAN: CLEAN - no HTTP client classes
```
[已实测] 当前 APK 内不存在任何 HTTP 客户端实现。

> 说明：INTERNET 权限仍在清单中，供阶段 2 的模型下载使用。阶段 2 会把下载器限制在独立包 modeldownload/ 内，并继续用本扫描作为回归检查。

---

## 5. 权限清单（实测）

| 权限 | 用途 | 申请时机 |
|---|---|---|
| INTERNET | 仅下载模型权重 | 阶段 2 实现前**不触发** |
| CAMERA | CameraX 拍照 | 点击"拍照"且未授权时 |
| READ_MEDIA_IMAGES | 直接读相册（兜底路径，当前未使用） | 未使用 |
| READ_MEDIA_VISUAL_USER_SELECTED | Android 14+ 部分照片授权 | 未使用 |
| READ_EXTERNAL_STORAGE (maxSdk 32) | ≤32 的相册兜底 | 未使用 |

---

## 6. 真机验证清单（全部 **未验证**）

开发机无 Android 设备，以下一条都没跑过：

```powershell
# 安装
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 冷启动耗时
adb shell am start -W -n com.zhongguan.imageto3d/.MainActivity

# 崩溃日志
adb logcat -s AndroidRuntime:E

# 相机相关
adb logcat -s CameraX:V ImageCapture:V
```

| 验证项 | 预期 | 实测 |
|---|---|---|
| 冷启动进入首页 | 看到"拍照/选图" | 未验证 |
| 点"选图" | 弹出系统 Photo Picker | 未验证 |
| 选图后进入预览 | 图片方向正确 | 未验证 |
| 点"拍照"（首次） | 弹相机权限框 | 未验证 |
| 拒绝权限 | 显示提示、不崩溃、选图仍可用 | 未验证 |
| 拍照后进入预览 | 照片方向正确（EXIF） | 未验证 |
| 无相机设备 | 提示改用相册 | 未验证 |
| 设置页导航返回 | 正常 | 未验证 |
| 深色模式 | 配色正确 | 未验证 |

---

## 7. 已知问题

1. **无真机**，所有运行期行为未验证（上表）。
2. **预览页是占位的 2D 图片页**，3D 预览在阶段 4。
3. **Release 未签名**（app-release-unsigned.apk），阶段 6 配 keystore。
4. PhotoFileStore.deleteQuietly 的 Uri→File 还原方式不可靠（Uri.path 语义在 FileProvider 下不保证），目前未被调用，阶段 5 若需清理应改为直接传 File。
5. 首页"最近导出"是静态占位卡片，阶段 5 接 Room。
6. READ_MEDIA_IMAGES 等权限已声明但当前无使用点，阶段 2/5 若仍不用应移除，避免"声明过度权限"。

---

## 8. 下一步（阶段 2）

模型下载器：
- assets/model_config.json 清单 + ManifestValidator（拒绝占位 URL/SHA256）
- ResumableDownloader：Range 断点续传 + 重试 + 取消
- Sha256Verifier + .part → 原子改名
- StorageGuard：可用空间 ≥ 总大小 ×1.2 + 200MB
- 首次启动引导页
- 设置页接真实下载状态

**前置待定**：模型权重的实际托管 URL 与 SHA256 需要实测下载后回填；在此之前下载器应拒绝占位值并报 E_MANIFEST_PLACEHOLDER。
