# STAGE9.md — 阶段 9：端到端测试与文档

> 设备：realme RMX5200 / Android 17 / 骁龙 SM8850
> 状态：**全部验收项完成**

---

## 1. 飞行模式离线生成（核心验收）

### 断网证据

```
airplane_mode_on = 1
mDataRegState = POWER_OFF
mDataConnectionState = 0
Wi-Fi is disabled
HTTP 探测 https://hf-mirror.com → code=000（完全失败）
```

> 注意：`ping 8.8.8.8` 会返回成功，那是 Clash 的 tun0 虚拟网卡在回包（fake-IP 段 198.18.0.0/15），
> **不是真实出网**。用 HTTP 状态码判定才可靠。

### 离线下的生成 + 导出

```
OK (2 tests)
  scene_mode_exports_ply   ✓
  model_mode_exports_glb   ✓
```

**结论：模型下载完成后，断网可完整走完 生成 → 导出 全流程。**

---

## 2. 零上传验证

用代码审计而非抓包（抓包受 VPN 干扰且难以穷尽）：

```powershell
Get-ChildItem app/src/main/java -Recurse -Filter *.kt | `
  Select-String "HttpURLConnection|openConnection|Socket|okhttp|retrofit|ktor"
```

**结果**：

```
modeldownload/ResumableDownloader.kt:15   import java.net.HttpURLConnection
modeldownload/ResumableDownloader.kt:172  URL(entry.url).openConnection()
modeldownload/ResumableDownloader.kt:183  HttpURLConnection.HTTP_OK
modeldownload/ResumableDownloader.kt:186  HttpURLConnection.HTTP_PARTIAL
```

**整个源码树只有 `modeldownload/` 一处网络调用，仅用于下载权重。**
`inference/`、`render/`、`export/`、`camera/` 中零网络 API。

---

## 3. 干净环境构建证明

首次 `clean` 构建只用了 17 秒，疑似缓存假象。关掉缓存重跑：

```powershell
.\gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest `
    --no-build-cache --rerun-tasks
```

```
FROM-CACHE: 0
BUILD SUCCESSFUL in 41s
JVM tests=140 failures=0
```

`--rerun-tasks` 强制所有任务重跑，`FROM-CACHE: 0` 确认无缓存命中。

---

## 4. 导出产物验证

### PLY（场景模式）

Python 独立解析（不依赖项目代码）：

```
format binary_little_endian 1.0
element vertex 244420
property float x / y / z
property uchar red / green / blue

body 大小 = 3,666,300 = 244420 × 15   精确匹配
z 跨度 = 3.000
```

### GLB（模型模式）

Khronos 官方 `gltf-validator` v2.0.0-dev.3.10：

```
issues.numErrors  : 0
issues.numWarnings: 0
issues.numInfos   : 1   (IMAGE_NPOT_DIMENSIONS 518x518)
```

> NPOT（非 2 的幂）纹理在 glTF 2.0 中是合法且被推荐的，
> 且本项目 sampler 用 `CLAMP_TO_EDGE`，不影响兼容性。

结构独立解析：

```
magic=0x46546c67  version=2  total=5,925,516 = 实际大小
JSON chunk len=1240   aligned
BIN  chunk len=5,924,248  aligned
POSITION count=102392  min/max 存在且与 BIN 一致
indices type=5125 (UNSIGNED_INT)  count=605430
```

**MeshLab 打开成功（用户确认）。**

---

## 5. 交付文档

| 文件 | 内容 |
|---|---|
| `README.md` | 快速开始、功能表、架构、实测数据、隐私说明、已知限制 |
| `THIRD_PARTY_LICENSES.md` | 权重许可（Apache-2.0）、运行时依赖、测试依赖、构建工具链 |
| `docs/VALIDATION.md` | 验收矩阵（全部已实测） |
| `PROJECT_STATUS.md` | 项目汇总（已更新至阶段 9） |
| `docs/DEVICE_TESTING.md` | 真机验证手册（10 章 45+ 勾选项） |
| `tools/check_elf_align.ps1` | 16 KB 对齐门禁 |
| `.toolchain/validate_glb.js` | GLB 合规校验脚本 |
| `.toolchain/verify_exports.py` | PLY/GLB 独立结构解析 |

---

## 6. 最终状态

```
BUILD SUCCESSFUL          （--rerun-tasks，FROM-CACHE: 0）
release APK : 19.39 MB
debug APK   : 36.83 MB
lint        : 0 errors, 14 warnings
JVM 单测    : 140 passed, 0 failed
仪器测试     : 6 个套件
16 KB 对齐  : PASSED
APK 内权重  : 0 字节
```

---

## 7. 手动验证项（后续已全部通过）

阶段 9 结束时以下项待人工验证，**后续已在真机逐项通过**：

| 项 | 结果 |
|---|---|
| 双指缩放 / 双击复位 | ✅ |
| 框选拖拽（平移/改大小/框外新建） | ✅ |
| 存储不足真机提示 | ✅ |
| 低内存设备路径（targetWidth=350） | ✅ |
| 广角照片边缘畸变 | ✅ 未见异常 |
| 拒绝相机权限的降级提示 | ✅ |
| 后台下载（WorkManager 切后台） | ✅ |
| API 26–28 的 MediaStore 降级 | ✅ |
| release 签名包 | ✅ 已验证 |

详见 [ACCEPTANCE.md](./ACCEPTANCE.md)。

---

## 8. MVP 完成度

| 目标 | 状态 |
|---|---|
| 拍照/选图 → 端侧生成 → 3D 预览 → 导出 | ✅ 全链路真机验证 |
| 原图不出设备 | ✅ 源码审计 + dex 扫描 |
| 模型外置下载 + SHA256 + 断点续传 | ✅ 真机实测 |
| 飞行模式可生成 | ✅ 真机实测 |
| APK < 100 MB | ✅ 19.39 MB |
| 导出文件可被外部查看器打开 | ✅ validator 0 error + MeshLab |

**MVP 闭环完成。**
