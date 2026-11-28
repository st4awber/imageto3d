# 图片转 3D — 完全端侧的单图 3D 重建 Android MVP

> 拍照或选图 → 设备本地推理 → 3D 预览 → 导出 PLY / GLB 到系统 Downloads。
> **原图不出设备，模型下载完成后可全程离线。**

---

## 快速开始

### 环境要求

| 项 | 版本 |
|---|---|
| JDK | **17**（AGP 8.x 要求，JDK 21/25 不兼容） |
| Android SDK | platform 35 + build-tools 35.0.0 |
| Gradle | 8.11.1（wrapper 自带） |
| 设备 | arm64-v8a，Android 8.0（API 26）以上 |

### 构建

```powershell
# 1) 配置 SDK 路径
#    local.properties 中写：sdk.dir=<你的 Android SDK 路径>

# 2) 设置 JDK 17
$env:JAVA_HOME = "<JDK17 路径>"

# 3) 编译
.\gradlew.bat :app:assembleDebug

# 4) 安装到设备
.\gradlew.bat :app:installDebug
```

### 发布构建

```powershell
# 默认下载源
.\gradlew.bat :app:assembleRelease

# 换自托管 CDN（不需改代码，SHA256 不变）
.\gradlew.bat :app:assembleRelease -PmodelCdnBase=https://your-cdn/models/
```

---

## 发布签名

**密钥丢失 = 永远无法升级已发布的应用。** 完整流程见 [SIGNING.md](./SIGNING.md)。

### 生成密钥

```powershell
& "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -v `
    -keystore imageto3d-release.jks `
    -alias imageto3d `
    -keyalg RSA -keysize 4096 -validity 10000 `
    -dname "CN=Your Name, OU=Your Unit, O=Your Org, L=City, ST=Province, C=CN"
```

| 参数 | 建议 | 理由 |
|---|---|---|
| `-keysize` | 4096 | 2048 够用，4096 余量更大 |
| `-validity` | 10000 天 | Google Play 要求有效至 2033-10-22 之后 |
| `-dname` | **真实信息** | 会写进证书，在系统「应用信息」里对用户可见 |

### 配置（二选一）

**local.properties**（本地开发，已被 gitignore）：

```properties
RELEASE_STORE_FILE=D:\\keys\\imageto3d-release.jks
RELEASE_STORE_PASSWORD=你的强密码
RELEASE_KEY_ALIAS=imageto3d
RELEASE_KEY_PASSWORD=你的强密码
```

**环境变量**（CI，密码存为 Secret）：

```powershell
$env:RELEASE_STORE_FILE = "D:\keys\imageto3d-release.jks"
$env:RELEASE_STORE_PASSWORD = "你的强密码"
$env:RELEASE_KEY_ALIAS = "imageto3d"
$env:RELEASE_KEY_PASSWORD = "你的强密码"
```

四项齐全 → 产出 `app-release.apk`（已签名）；缺任意一项 → 产出
`app-release-unsigned.apk` 并警告，**不中断构建**。

### 验证

```powershell
& "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat" verify --print-certs `
    app\build\outputs\apk\release\app-release.apk
```

应看到自己的 `certificate DN` 与 `SHA-256 digest`（与 `keytool -list -v` 一致）。

### 保管

| 项 | 要求 |
|---|---|
| 备份 | **三份**：本地加密文件、云盘（仅存加密件）、离线 U 盘 |
| 密码 | 存进密码管理器，**绝不与 .jks 同放** |
| 禁止 | 提交 `.jks` 到 Git、密码写进 gradle 文件、用 debug 密钥发布 |
| 检查 | `git check-ignore -v local.properties *.jks` 必须有输出 |

> 仓库里现有的 `.toolchain/test-release.jks`（密码 `testpass123`）
> **只是一次性测试密钥**，仅用于验证签名链路，**正式发布前必须替换并删除**。

---

## 功能

| 功能 | 状态 |
|---|---|
| CameraX 拍照 | ✅ 已实测 |
| Photo Picker 选图（零权限） | ✅ 已实测 |
| 模型下载（SHA256 + 断点续传 + 取消） | ✅ 已实测 |
| 端侧推理（Depth-Anything-V2-Small） | ✅ 已实测 |
| 3D 预览（GLES 3.0，旋转/缩放/复位） | ✅ 已实测 |
| 框选：平移 / 角缩放 / 框外新建 | ✅ 已实测 |
| 场景模式（点云 → PLY） | ✅ 已实测 |
| 模型模式（框选 → 网格 → GLB） | ✅ 已实测 |
| 导出到 Downloads | ✅ 已实测，MeshLab 可打开 |
| 导出历史 | ✅ 已实测 |
| 离线生成 | ✅ 已实测（飞行模式） |
| 低内存设备路径 | ✅ 已实测 |
| API 26–28 降级 | ✅ 已实测 |
| release 签名包 | ✅ 已验证安装运行 |

---

## 架构

```
camera/        拍照、选图、解码、EXIF 校正
modeldownload/ 清单、Range 续传、SHA256、WorkManager 后台
inference/     引擎接口 + ONNX Runtime + 针孔反投影 + 建网
render/        GLES 3.0 网格/点云渲染 + 轨道相机 + 手势
export/        PLY / GLB writer + MediaStore 写入
ui/            Compose 导航、首页、预览、生成、设置
```

### 数据流

```
原图
  → ImageLoader（EXIF 方向校正，最长边 2048）
  → PreProcessor（letterbox 518×518，NCHW float32）
  → OrtDepthEngine（约 1.1–1.5s）
  → DepthMap（1×518×518，relative inverse depth）
  → PinholeProjector（真实相机内参焦距）
  → PointCloudCore（透视反投影 + Lambert 烘色）
  → 场景：点云 → PLY ｜ 模型：三角化 + 背面封口 → GLB
```

---

## 实测数据

设备：**realme RMX5200 / Android 17 / 骁龙 SM8850 / 15GB RAM**

| 指标 | 实测值 |
|---|---|
| 推理延迟 | **1.1 – 1.5 s** |
| 建网耗时（稳态） | **172 ms** |
| 场景模式点数 | 244,420 |
| 模型模式顶点/三角形 | 102,392 / 201,810 |
| Z 跨度 | **3.0**（透视锥正确） |
| 远近展宽比 | **9.23** |
| PLY 文件 | 3.67 MB（244,420 点） |
| GLB 文件 | 5.93 MB（含内嵌 PNG 纹理） |
| Release APK | **19.4 MB** |

---

## 隐私与离线

**代码层审计**（可复现）：

```powershell
Get-ChildItem app/src/main/java -Recurse -Filter *.kt | Select-String "HttpURLConnection|openConnection|Socket"
```

结果：**整个源码树只有 `modeldownload/ResumableDownloader.kt` 一处网络调用**，
仅用于下载模型权重。`inference/`、`render/`、`export/`、`camera/` 无任何网络 API。

**飞行模式验证**：

```
移动数据: POWER_OFF
Wi-Fi   : disabled
HTTP 探测: 000（完全失败）
→ 生成 + 导出仍成功（PLY + GLB）
```

---

## 已知限制

### 能力边界

- **单目深度的固有限制**：几何来自单张图的相对深度，遮挡区域无法恢复真实形状
- **浮雕 vs 立体**：模型模式是「半封闭体」，背面是轮廓外推的薄壳，**不能 3D 打印**
- **透视正确性依赖焦距**：相机内参优先；相册图片走 EXIF 35mm 等效；都拿不到则估算

### 已验证项

以下原先需要人工确认的项，**均已在真机上逐项验证通过**：

| 项 | 结果 |
|---|---|
| 双指缩放 / 双击复位 | ✅ |
| 框选拖拽（平移 / 改大小 / 框外新建） | ✅ |
| 低内存设备路径（targetWidth=350） | ✅ |
| 广角照片边缘畸变 | ✅ 未见异常 |
| 拒绝相机权限的降级提示 | ✅ |
| 存储不足提示 | ✅ |
| 后台下载（WorkManager 切后台） | ✅ |
| API 26–28 的 MediaStore 降级 | ✅ |
| release 签名包 | ✅ 安装运行正常 |

详见 [docs/VALIDATION.md](./docs/VALIDATION.md)。

---

## 第三方组件与许可证

见 [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md)。

模型权重 **不打包进 APK**，首次启动联网下载到 app 私有目录。

---

## 文档索引

| 文件 | 内容 |
|---|---|
| `PROJECT_STATUS.md` | 项目汇总与后续任务 |
| `PLAN.md` | 总体计划与分阶段验收 |
| `DECISIONS.md` | 11 条架构决策记录 |
| `docs/STAGE1..8.md` | 各阶段报告（含实测数据） |
| `docs/VALIDATION.md` | 验收矩阵（全部已实测） |
| `docs/ACCEPTANCE.md` | **最终验收报告** |
| `docs/DEVICE_TESTING.md` | 真机验证手册 |
| `docs/DEVICE_TEST_RESULTS.md` | 真机实测记录 |
| `docs/MULTIVIEW.md` | **多视角重建：实现、实测与适用范围** |
| `docs/STAGE9A_FEASIBILITY.md` | 3DGS 迁移可行性（已否决） |
| `tools/check_elf_align.ps1` | 16 KB 对齐门禁 |
