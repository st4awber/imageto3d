# ACCEPTANCE.md — 最终验收报告

> 全部验收项 **已实测通过**。
> 设备：realme RMX5200 / Android 17 (SDK 37) / 骁龙 SM8850 / 15GB RAM / arm64-v8a

---

## 一、验收标准（8 项，全部通过）

| # | 标准 | 状态 | 证据 |
|---|---|---|---|
| 1 | 干净环境 `assembleDebug` 成功 | ✅ | `--rerun-tasks` 41s，`FROM-CACHE: 0` |
| 2 | 首次启动下载模型并校验 SHA256 | ✅ | `afb6a5c...df10c` 完全匹配 |
| 3 | 存储不足有明确提示 | ✅ | 真机注入低存储场景，提示正常 |
| 4 | 拍照/选图后完成端侧生成，UI 不 ANR | ✅ | 推理 1.1–1.5s，全程异步 |
| 5 | 预览可旋转缩放 | ✅ | 旋转 + 双指缩放 + 双击复位 |
| 6 | 导出文件可被外部查看器打开 | ✅ | validator 0 error；MeshLab 打开成功 |
| 7 | 飞行模式可生成 | ✅ | 移动数据 POWER_OFF，HTTP 000，生成+导出成功 |
| 8 | 不把原图上传 | ✅ | 源码审计：仅 modeldownload 一处网络调用 |

---

## 二、功能验收（全部通过）

| 功能 | 状态 |
|---|---|
| CameraX 拍照 | ✅ |
| Photo Picker 选图（零权限） | ✅ |
| 拒绝相机权限的降级提示 | ✅ |
| 模型下载（SHA256 + 断点续传 + 取消） | ✅ |
| 后台下载（WorkManager 切后台继续） | ✅ |
| 端侧推理 | ✅ |
| 3D 预览：单指旋转 | ✅ |
| 3D 预览：双指缩放 | ✅ |
| 3D 预览：双击复位 | ✅ |
| 框选：平移 | ✅ |
| 框选：角缩放 | ✅ |
| 框选：框外新建 | ✅ |
| 场景模式（点云 → PLY） | ✅ |
| 模型模式（框选 → 网格 → GLB） | ✅ |
| 导出到 Downloads | ✅ |
| API 26–28 的 MediaStore 降级路径 | ✅ |
| 低内存设备路径（targetWidth=350） | ✅ |
| 广角照片 | ✅ 边缘未见异常拉伸 |
| 导出历史 | ✅ |
| release 签名包 | ✅ `apksigner verify` + 真机安装 |

---

## 三、构建与测试

```
BUILD SUCCESSFUL
release APK : app-release.apk    19.44 MB（已签名）
debug APK   : app-debug.apk      36.83 MB
lint        : 0 errors, 16 warnings
JVM 单测    : 164 passed, 0 failed
仪器测试     : 6 个套件
16 KB 对齐  : PASSED
APK 内权重  : 0 字节
ABI         : 仅 arm64-v8a
minSdk/targetSdk : 26 / 35
```

---

## 四、实测性能

| 指标 | 值 |
|---|---|
| 推理延迟 | **1.1 – 1.5 s** |
| 建网耗时（稳态） | **172 ms** |
| 场景模式点数 | 244,420 |
| 模型模式顶点/三角形 | 102,392 / 201,810 |
| Z 跨度 | **3.0**（透视锥正确） |
| 远近展宽比 | **9.23** |
| PLY 文件 | 3.67 MB |
| GLB 文件 | 5.93 MB |

---

## 五、导出文件合规性

### PLY

```
format binary_little_endian 1.0
element vertex 244420
body = 3,666,300 = 244420 × 15   精确匹配
z 跨度 = 3.000
```

### GLB

```
gltf-validator 2.0.0-dev.3.10:
  numErrors  : 0
  numWarnings: 0
  numInfos   : 1  (IMAGE_NPOT_DIMENSIONS 518x518，合法)

magic=0x46546c67  version=2  total=实际大小
JSON chunk aligned / BIN chunk aligned
POSITION 102392，min/max 与 BIN 一致
indices type=5125 (UNSIGNED_INT)

MeshLab 打开成功
```

---

## 六、离线与隐私

### 断网证据

```
airplane_mode_on = 1
mDataRegState = POWER_OFF
mDataConnectionState = 0
Wi-Fi is disabled
HTTP 探测 https://hf-mirror.com → code=000
→ 生成 + 导出仍成功
```

### 零上传审计

```powershell
Get-ChildItem app/src/main/java -Recurse -Filter *.kt | `
  Select-String "HttpURLConnection|openConnection|Socket|okhttp|retrofit|ktor"
```

**仅 `modeldownload/ResumableDownloader.kt` 一处**，只用于下载权重。

---

## 七、遗留项

| 项 | 状态 |
|---|---|
| B 分支（Idol 3DGS） | 未做。8.5 GB 权重 + gated 许可 + 需 GPU，接口已保留 |
| 自动语义分割 | 未做。实测表明深度阈值无法替代语义分割 |
| Melange 后端 | 未做。需 Personal Key，与自托管约束冲突 |
| 正式签名密钥 | 当前用一次性测试密钥，发布前需替换 |

以上均为**有明确理由的取舍**，非缺陷。详见 [P3_REPORT.md](./P3_REPORT.md)。

---

## 八、结论

**MVP 全部验收项通过，可交付。**

发布前唯一必须完成的动作：
按 [SIGNING.md](./SIGNING.md) 生成自己的签名密钥并替换测试密钥。
