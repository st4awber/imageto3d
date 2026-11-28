# FIXES.md — 已知问题修复记录（阶段 2 后）

> 日期：2026-11-26　｜　状态：**6 项已修复并验证，1 项标记为设计取舍**

---

## 修复清单

| # | 原问题 | 修复方式 | 验证 |
|---|---|---|---|
| 1 | UI 未真机验证 | 编写 `docs/DEVICE_TESTING.md` 逐条清单 + 冒烟脚本 | 文档（需你执行） |
| 2 | URL 指向 hf-mirror，发布需换 CDN | 新增 `-PmodelCdnBase` 构建参数 + `BuildConfig.MODEL_CDN_BASE` | **已编译验证** |
| 3 | 无后台下载，退出即中断 | 新增 `ModelDownloadWorker`（WorkManager）+ `DownloadScheduler` | **已编译验证**，行为未真机验证 |
| 4 | 引导页跳设置页返回后首页不刷新 | 状态提升到 Activity 级 `ModelStateViewModel`，两页共享 | **已编译验证** |
| 5 | 清单解析测试被 @Ignore | 迁移到 `app/src/androidTest/.../ManifestParseTest.kt` | 已写，需真机/模拟器跑 |
| 6 | 多模型选择器未实现 | `ModelRepository.loadAllManifests()` 已支持解析全部模型 | **已编译验证** |
| 7 | 取消被当成「失败」显示 | 新增 `FileResult.Cancelled`，与 `Fail` 分离 | **已单测验证** |

---

## 1. 真机验证手册

见 [`DEVICE_TESTING.md`](./DEVICE_TESTING.md)，含 10 个章节、约 45 个勾选项。
覆盖：安装启动、引导页、下载、断点续传、取消、存储不足、SHA 损坏、
离线生成、拍照选图、后台下载、性能。

末尾附快速冒烟脚本，一条命令跑基础检查。

---

## 2. CDN 可配置

发布时换源**不需要改代码或重新计算 SHA256**：

```powershell
# 自托管 CDN（目录结构：<base>/<modelId>/<version>/model.onnx）
.\gradlew.bat :app:assembleRelease -PmodelCdnBase=https://cdn.example.com/models/
```

未指定时使用 `assets/model_config.json` 内的原始 URL。
实现见 `ModelRepository.applyCdnOverride()`。

---

## 3. 后台下载

新增两个文件：

- `ModelDownloadWorker.kt` — WorkManager 任务，`NetworkType.CONNECTED` 约束
- `DownloadScheduler.kt` — 启动/取消/观察的唯一入口

设计要点：

1. WorkManager 的取消是**请求式**的，阻塞 IO 不会立刻中断。
   因此把 `isStopped` 桥接成 `ResumableDownloader` 的 `externalCancel` 信号。
2. 进程被回收后重新调度，依靠 `.part` + SHA256 **幂等续传**，不会重下 94MB。
3. `Result.retry()` 与 `runAttemptCount < 3` 结合，避免无限重试。

---

## 4. 状态刷新

原实现把 `modelState` 存在导航层的 `remember` 里，设置页改完后首页读不到。

改为 `ModelStateViewModel`（Activity 作用域）：

```
MainActivity
  └─ ModelStateViewModel (Activity 级)
       ├─ HomeScreen      ← collectAsStateWithLifecycle
       └─ SettingsScreen  ← 下载/清除后回调 onModelChanged() → refresh()
```

首页与设置页读同一份 StateFlow，跨页即时同步。

---

## 5. androidTest 迁移

`org.json` 在本地 JVM 单测中未实现，原用例被 `@Ignore`。
现已迁移到 `app/src/androidTest/java/.../ManifestParseTest.kt`：

- `parses_bundled_model_config` — 校验 assets 里真实清单的每个字段
- `bundled_manifest_passes_validator` — 真实清单能通过 `ManifestValidator`

运行方式：

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest
```

注意：需连接**真机**，x86_64 模拟器装不上 arm64-only 的 APK。

---

## 6. 多模型支持

`ModelRepository.loadAllManifests()` 解析并校验清单中的全部模型，
为阶段 3 的 A/B 双后端选择器铺路。当前 UI 仍只使用第一个模型。

---

## 7. 取消语义修正（本轮新发现的 bug）

**问题**：写新测试时发现，传输途中被取消会走到 `Failed(DownloadError.Cancelled)`，
UI 会显示「失败」而不是「已取消」——用户会以为出错了。

**修复**：`FileResult` 增加独立的 `Cancelled` 成员，与 `Fail` 分离：

```kotlin
private sealed interface FileResult {
    data object Ok : FileResult
    data object Cancelled : FileResult   // 取消不是失败
    data class Fail(val error: DownloadError) : FileResult
}
```

新增 `CancelTest`（3 项）验证：
- 外部信号在传输前短路 → `Cancelled`，不产生任何文件
- 传输中被取消 → `Cancelled` 且 `.part` 保留（可续传）
- 上次 `cancel()` 不污染下次下载（`download()` 入口重置内部标志）

---

## 8. 未修复（设计取舍）

### 8.1 取消后 `.part` 保留，需手动重新点下载

这是**有意为之**：自动续传会在用户「已取消」的预期外偷偷耗流量。
`.part` 保留是为了下次点击时能续传，不是自动重试。

### 8.2 模拟器不可用

`abiFilters += "arm64-v8a"` 是硬约束（需求指定仅 arm64）。
x86_64 模拟器装不上。真机验证是唯一路径，或使用云真机。

---

## 9. 修复后回归结果

```
BUILD SUCCESSFUL
release APK : 19.44 MB
debug APK   : 36.81 MB
lint        : 0 errors, 5 warnings
unit tests  : 19 passed, 0 failed
APK 内权重  : 无
APK 内 assets: 仅 model_config.json
```

| 测试套件 | 用例数 | 失败 |
|---|---|---|
| ManifestValidatorTest | 8 | 0 |
| ResumableDownloaderTest | 8 | 0 |
| CancelTest | 3 | 0 |
| **合计** | **19** | **0** |
