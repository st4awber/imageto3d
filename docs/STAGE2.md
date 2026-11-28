# STAGE2.md — 阶段 2 完成报告：模型下载器

> 日期：2026-11-26　｜　状态：**核心逻辑已真实单元测试通过（17 项，0 失败）；UI 未真机验证**

---

## 1. 本阶段交付

| 组件 | 文件 | 状态 |
|---|---|---|
| 清单解析 | `ModelManifest.kt` | 已实现 |
| 清单校验（拒绝占位） | `ManifestValidator.kt` | **已单测** |
| SHA256 流式计算 | `Sha256.kt` | **已单测** |
| 存储守卫 | `StorageGuard.kt` | **已单测（可注入探测）** |
| 断点续传下载器 | `ResumableDownloader.kt` | **已单测（8 项）** |
| 状态与错误模型 | `DownloadState.kt` | 已实现 |
| 仓库门面 | `ModelRepository.kt` | 已实现 |
| 设置页（真实状态） | `SettingsScreen/ViewModel.kt` | 已实现，UI 未验证 |
| 首次启动引导 | `OnboardingScreen.kt` | 已实现，UI 未验证 |
| 首页模型状态条 | `HomeScreen.kt` | 已实现，UI 未验证 |
| 配置清单 | `assets/model_config.json` | **已回填真实值** |

---

## 2. 关键实测数据（模型契约）

### 2.1 权重文件

| 项 | 实测值 |
|---|---|
| 文件 | `onnx/model.onnx`（fp32） |
| 大小 | **99,060,839 字节**（94.47 MB） |
| SHA256 | `afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c` |
| 许可证 | Apache-2.0（`onnx-community/depth-anything-v2-small`） |
| IR / opset | ir_version 9 / opset 14 |
| producer | pytorch 2.3.0 |

清单中的 sizeBytes/sha256/totalBytes 已用 Python 独立复算，**三项全部 MATCH**。

### 2.2 输入输出契约（阶段 0 的未验证项，现已闭合）

```
INPUT  pixel_values  float32  [batch_size, 3, height, width]   ← 动态 shape
OUTPUT predicted_depth float32 [floor(1*batch), 14*floor(H/14), 14*floor(W/14)]
节点数 823；Conv 31 个，MatMul 72 个（ViT-S 主干）
```

**三个关键结论（实测得出）**：

1. **输入不是固定 518×518**，而是动态 `height/width`。但输出尺寸会被截断到 14 的倍数（patch 14），因此 518×518 正好是 14 的倍数，仍是安全选择。
2. **图内没有内置归一化**。首节点直接是 `Conv(pixel_values, ...)`，未出现 Sub/Div 归一化链；3 元素常量搜索结果为 0。
3. **输入范围是 0..1**。三种预处理实测对比：

| 预处理 | 深度图与灰度的相关性 | 判断 |
|---|---|---|
| raw 0..1 | +0.455 | ✅ 合理 |
| ImageNet 归一化 | +0.458 | ✅ 几乎等价 |
| raw 0..255 | **+0.072** | ❌ 输入饱和，输出 min 归零 |

用真实照片（ZETIC 官方 sample.jpg，两只猫）验证：0..1 与 ImageNet 归一化产生**视觉上不可区分的深度图**，且几何正确（猫比沙发亮 → 更近）。

**输出方向确认为 relative inverse depth（大 = 近）**，与 Melange 官方 README 描述一致。

**本机 CPU 推理延迟：约 443 ms**（518×518，4 线程）。这是 PC 数据，**不可外推到手机**。

---

## 3. 单元测试实测

```
suite=ManifestValidatorTest    tests=9  failures=0  skipped=1
suite=ResumableDownloaderTest  tests=8  failures=0  skipped=0
总共 17 项，0 失败
```

### 3.1 覆盖的场景

| 测试 | 验证什么 |
|---|---|
| `downloads_and_verifies` | 首次下载 + SHA256 + 无 `.part` 残留 |
| `is_idempotent_when_file_intact` | 已就绪时不发 Range 请求 |
| `resumes_from_partial_file` | 预置半截 `.part` → 发 Range → 206 → 续传成功 |
| `rejects_wrong_sha256` | SHA 不匹配时**删除坏文件** |
| `falls_back_when_server_ignores_range` | 服务器返回 200 时自动从头重下 |
| `maps_http_error_to_network_error` | 503 → `Network(503)` |
| `verifyAll_reports_missing` | 完整性复检 |
| `sha256_matches_known_vector` | 空字节 SHA256 = 标准值 |
| 校验器 5 项 | http 拒绝、占位符拒绝、非法 SHA、0 字节、大小不符、空 id、路径分隔符 |

### 3.2 测试基础设施

因 Android 单测编译单元不含 `com.sun.net.httpserver`，自写 `MiniHttpServer`（纯 `ServerSocket`）：
- 支持 GET / Range / 206 Content-Range / Connection: close
- 可切换 `ignoreRange`（模拟不支持续传的服务器）
- 可强制 `failWithStatus`（模拟 503）

---

## 4. 编译/测试过程中发现并修复的真实问题

| # | 问题 | 现象 | 修复 |
|---|---|---|---|
| 1 | `com.sun.net.httpserver` 在 Android 单测不可用 | Unresolved reference 'sun' | 自写 `MiniHttpServer` |
| 2 | `StorageGuard` 直接用 Android `StatFs` | 单测全部报 `StorageInsufficient` | 抽象 `FreeSpaceProbe`，生产用 StatFs / 测试用 JVM |
| 3 | `org.json` 在本地 JVM 未实现 | `Method getJSONArray not mocked` | 该用例 `@Ignore`，迁移到 androidTest |
| 4 | PowerShell `Set-Content` 破坏 UTF-8 | 断言文案变乱码，字符串语法错误 | 断言改英文，用 write 工具重写 |
| 5 | `produceState` 内赋值 lint 无法识别 | `ProduceStateDoesNotAssignValue` **Error** | 改用 `mutableStateOf` + `LaunchedEffect` |
| 6 | `foundation.layout.weight` 显式导入 | 内部符号不可访问 | 删除导入（第二次踩，已记录） |

其中 #2 和 #5 是**真 bug 暴露**：#2 说明守卫逻辑原本无法被测，#5 是 lint 的真实规则违例。

---

## 5. 隐私可审计性（更新）

对 release APK 的 dex 扫描：

```
okio            ← 来自 androidx.datastore（纯 IO 库，无 HTTP 能力）
HttpURLConnection ← 本项目自己的模型下载器（modeldownload/ResumableDownloader.kt）
okhttp3/ktor/retrofit → 不存在
```

**结论**：APK 内唯一的网络能力是 `HttpURLConnection`，且仅出现在 `modeldownload/` 包中。阶段 6 会用 grep 规则固化该约束。

---

## 6. 产物

| 项 | 值 |
|---|---|
| Release APK | 19.33 MB |
| Debug APK | 36.42 MB |
| APK 内 assets | 仅 `model_config.json`（857 B） |
| APK 内权重 | **无** |
| Lint | **0 errors, 5 warnings** |

---

## 7. 已知问题

1. **UI 全部未真机验证**（下载进度、引导页、设置页交互）。
2. `model_config.json` 的 URL 指向 `hf-mirror.com`（国内可用的 HF 镜像）。**生产发布前应换成自托管 CDN**，届时只需改 URL，SHA256 不变。
3. 下载器未实现「暂停后跨进程恢复」：取消后 `.part` 保留，但需用户重新点击下载才会续传（符合设计，非缺陷）。
4. 未做后台下载（`WorkManager`）；目前退出应用会中断。阶段 6 视需要补充。
5. `ManifestValidator` 的 JSON 解析路径仅覆盖单模型；多模型（A/B 双后端）的 UI 选择器未实现。
6. 引导页的「去下载模型」跳转设置页后，若用户直接返回，首页状态条不会立即刷新（仅在从设置页返回时刷新）。

---

## 8. 下一步（阶段 3）

接入 ORT 端侧推理：
- `ImageTo3DEngine` 接口 + `OrtDepthEstimator` 实现
- 图片 → letterbox 518×518 → RGB float32 [0,1] → NCHW
- 深度 → 2/98 分位鲁棒归一化 → 浮雕网格（FOV 60°, PLANE_Z 2.0, RELIEF_DEPTH 0.4×W, EDGE_THRESHOLD 0.07）
- 中间产物落盘（`depth.png` / `mesh.json`）便于排障
- 五阶段进度 + 取消

**阶段 2 已确认可直接复用**：`manifest.normalize`/`inputSize`/`outputKind` 字段已写入清单，阶段 3 按清单驱动预处理，无需硬编码。
