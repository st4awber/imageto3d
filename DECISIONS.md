# DECISIONS.md — 架构决策记录（ADR）

> 阶段 0 产出。每条决策：背景 → 选项 → 结论 → 理由 → 代价 → 复核点。
> 事实依据见 `docs/RESEARCH_NOTES.md`（含来源链接与抓取日期）。

---

## D-01　主线选 A（单目深度 → 浮雕网格），B（Idol/3DGS）只留接口

**背景**：需要在手机端把单图变成可旋转预览的 3D，并在第一版交付可编译可运行的 MVP。

**选项对比**

| 维度 | A. ZETIC Melange + Depth-Anything-V2-Small | B. litert-community/Idol（LiteRT 单图 3DGS） |
|---|---|---|
| 输出 | 相对深度 → **浮雕网格 / 彩色点云** | **3D 高斯泼溅**（.ply，能从背面补全被遮挡区域） |
| 权重体积 | 数十 MB 量级（ViT-S 深度网络） | 默认形态 **≈8.5GB 安装占用**（299 文件 / 7.2GB 下载；262k 形态 8.2GB） |
| 依赖 | Melange SDK（Maven 已有）+ Personal Key | LiteRT `CompiledModel` + GPU(ML Drift/OpenCL) + 多仓库权重（Idol + DINOv3 + 可选 DIS） |
| 许可 | Apache-2.0（DA-V2-S 与 Melange 样例仓库） | Idol 本身 Apache-2.0，但 **DINOv3 仓库 gated(auto) 且 license=other**，需在 Hub 接受 DINOv3 License |
| 设备门槛 | 中低端可跑 | 目标机型写死 Galaxy S26(12GB) / Pixel 11 Pro；**单图耗时可达数分钟** |
| 工程复杂度 | 中（深度→建网是纯算法） | 高（20–46 张图调度、权重侧载、背景分割、FP16 GPU 精度、内存峰值管理） |
| 失败模式 | 几何是"浮雕"，物体侧面/背面缺失 | 内存不足、首次编译图耗时长、权重分发体积巨大 |
| 首版风险 | 低 | 高 |

**结论**：第一版实现 A；B 只实现 `IdolEngineStub`（抛 `NotImplementedError` + 文档写明前置条件）。

**理由**：B 的 8.5GB 权重与"APK<100MB + 首启下载 + 断点续传"约束叠加后，下载时长/失败率/存储门槛远超 MVP 可接受范围；且 B 依赖 gated 的第三方许可，无法在无人工介入时完成自动下载。A 的产物虽为浮雕，但**完全满足"旋转缩放预览 + 导出 GLB + 全本地"**三条验收项。

**代价**：MVP 的 3D 是 2.5D 浮雕，不能绕到物体背面。→ 在引导页与 README 明示，并把"背面补全"列为 B 分支价值点。

**复核点**：若产品需求变为"必须能从背面看物体"，则升级到 B，届时需重做下载器（多文件、7.2GB）、存储阈值、GPU delegate 适配。

---

## D-02　在 A 之下并列两条**可替换**的深度后端：Melange（A）与 ONNX Runtime（A′）

**背景（关键约束冲突）**：ZETIC Melange 的用法是 `ZeticMLangeModel(context, PERSONAL_KEY, MODEL_NAME, ...)`，即**运行时凭个人密钥向其 CDN 拉取并缓存模型**。这与硬约束 3「模型下载到 app-specific external files、**我方**校验 SHA256、支持断点续传、不打包进 APK」有三处张力：

1. **密钥**：Personal Key 是外部账号凭据，不应硬编码进仓库；
2. **SHA256 自校验**：Melange 的 `verifying` 状态由 SDK 内部完成，我方拿不到"逐文件 SHA256 与清单比对"的控制权；
3. **下载源不自主**：SDK 提供 `downloadInBackground / getBackgroundDownloadStatus / stopBackgroundDownload / removeDownloadedModel`（状态 queued→resolving→downloading→verifying→installed），能力够用，但**下载源与清单不在我方掌控**。

同时官方样例把 **minSdk 设为 31**（build.gradle.kts 注释：`// com.zeticai.mlange:runtimes floor`），与需求 minSdk 26 冲突。

**结论**：`ImageTo3DEngine` 之下抽象 `DepthEstimator`，提供两个实现：

- **A（MelangeBackend）**：SDK 原生路径，最省事；仅当 `Build.VERSION.SDK_INT >= 31` **且** `local.properties` 注入了 `mlange.personalKey`/`mlange.modelName` 时启用。
- **A′（OrtBackend，默认兜底）**：`onnxruntime-android` + **自托管** `depth-anything-v2-small` ONNX 权重（Apache-2.0），走我们自己的 `ResumableDownloader`（Range 断点 + SHA256 + 取消），**完全满足硬约束 3**，且 minSdk 26 可用。

**理由**：把「模型从哪来」与「怎么算深度」解耦后，硬约束与第三方密钥不再互相绑架；两后端输出同构（`(1,518,518)` 相对逆深度），下游建网/预览/导出代码**零改动**。

**代价**：多维护一套 ORT 推理（会话创建、NNAPI/XNNPACK EP 选择、张量搬运）。518×518 ViT-S 的开销可接受。

**默认值**：`EngineRegistry` 优先级 = Melange（若可用）> ORT。设置页可手动切换并显示"当前引擎"。

**复核点**：阶段 3 真机实测两后端延迟与内存；若 ORT >8s，再评估 `model_q4f16.onnx`（18.2MB）或把输入降到 392。

**许可补充**：`onnxruntime-android` 为 MIT（Microsoft）；DA-V2-S 权重 Apache-2.0；均需记入 `THIRD_PARTY_LICENSES.md`。

---

## D-03　输出格式：主 GLB（glTF 2.0 binary），点云模式 PLY

**结论**
- **默认导出 GLB**：单文件自带 PNG 纹理，桌面/在线查看器通吃（gltf-viewer、Windows 3D 查看器、MeshLab、Blender）。
- **点云模式导出 PLY**（`binary_little_endian 1.0`，含 `x y z nx ny nz red green blue`），与 B 分支（3DGS .ply）对齐。
- **不支持**：`.obj`（多文件、纹理路径易丢）、`.gltf`（外部 .bin 在 Downloads 中易失联）。

**实现要点**（阶段 5）
- GLB 头：`magic=0x46546C67`、`version=2`；JSON chunk 用 `0x20` 补齐到 4 字节，BIN chunk 用 `0x00` 补齐。
- 索引：顶点 > 65535 用 `UNSIGNED_INT(5125)`，否则 `UNSIGNED_SHORT(5123)`。
- 法线 float32（`normalized=false`）；UV float32 且 **V 轴翻转**（图像原点左上，glTF 原点左下）。
- POSITION accessor **必须**写 `min/max`，否则校验器报错。
- 纹理：PNG，`sampler` 用 `LINEAR` + `CLAMP_TO_EDGE`。

**复核点**：`gltf-validator`（Khronos 官方 CLI）零错误 + MeshLab 打开成功，才算验收。

---

## D-04　预览渲染：自写 OpenGL ES 3.0 为主，SceneView/Filament 为可选

**背景**：需求写"优先 SceneView/Filament 加载 glTF/GLB；若输出 PLY/点云用自定义 GLES"。

**结论**：主路径用**自写 GLES 3.0 渲染器**直接绘制内存中的 `MeshData`（顶点/索引 + 原图纹理）；SceneView 只作为"打开已保存 GLB"的可选查看器。

**理由**
1. 生成结果是内存里的 `MeshData`，若走 "Mesh → 序列化 GLB → Filament 反序列化" 会多一次全量 IO 与解析，首帧延迟与内存双高；
2. 自写渲染器让**预览与导出共享同一份几何**，顶点数/包围盒统计天然一致；
3. 避免 Filament 的 so 体积（服务于 APK<100MB）；
4. 手势（单指旋转 / 双指缩放 / 双指复位）自写更可控，不会与 SceneView 的 AR 手势冲突。

**代价**：需自写 shader、纹理上传、深度测试、光照（单方向光 + 半球环境光）。**已排入阶段 4**。

**复核点**：若后续要做 PBR/IBL/阴影，再切 SceneView 4.74.0。

---

## D-05　模型分发：`assets/model_config.json` + `getExternalFilesDir("models")`

**结论**
- 清单随 APK（`assets/model_config.json`），**权重不进 APK**；
- 目标目录 `context.getExternalFilesDir("models")/<modelId>/<version>/`（app-specific external；卸载自动清理；无需存储权限；Android 11+ 可能被用户/系统清理 → 设置页做完整性复检）；
- 每文件先写 `<name>.part`，校验通过后原子改名；
- 调试旁路：`adb push` 到 `/sdcard/Android/data/com.zhongguan.imageto3d/files/models/...`，重进设置页触发校验（**无需网络**）。

**理由**：同时满足"可断点 / 可校验 / 可清除 / 可脱网"，且 adb 可写，调试友好。

**代价**：用户清理应用存储会删掉模型 → SHA256 复检 + 明确重下提示兜底。

---

## D-06　导出路径：`MediaStore.Downloads`（不走 SAF）

**结论**：用 `MediaStore.Downloads.EXTERNAL_CONTENT_URI`，`RELATIVE_PATH = Download/ImageTo3D`，写前 `IS_PENDING=1`，写完置 0；API 26–28 无 `RELATIVE_PATH`，降级为 `WRITE_EXTERNAL_STORAGE`（maxSdkVersion=28）+ 直写公共 Downloads 目录。

**理由**：一次点击即保存，文件在系统"下载"可见，满足"桌面查看器可打开"。

**代价**：国产 ROM 可能有二次确认；重名需自动加 `(1)` 后缀。

---

## D-07　权限最小化策略

| 场景 | API 33+ | API 26–32 |
|---|---|---|
| 相册选图（默认） | `PickVisualMedia`（零权限） | `PickVisualMedia` 兼容实现；失败退 `ACTION_OPEN_DOCUMENT`（零权限） |
| 兜底直读相册 | `READ_MEDIA_IMAGES`（仅当用户主动点"浏览全部照片"） | `READ_EXTERNAL_STORAGE`（同上） |
| 拍照 | `CAMERA`（CameraX 必需） | `CAMERA` |
| 保存 | 零权限（MediaStore） | `WRITE_EXTERNAL_STORAGE`（maxSdkVersion=28） |

**理由**：满足"避免过度权限"。Photo Picker 是系统级零权限通道，优先使用。

---

## D-08　状态机与取消语义

**结论**：单一密封类 `GenerationState` 贯穿 UI：

```
Idle → Preparing → EstimatingDepth → BuildingMesh → Finalizing → Ready(mesh)
                                  ↘ Cancelling → Cancelled
                                  ↘ Failed(code, message)
```

- 取消：`Job.cancel()` + `ensureActive()` 检查点（每阶段边界 + 建网内层循环每 16 行）；
- 推理不可中断时只置位标记，**在阶段结束点**立即退出，不阻塞 UI；
- 所有产物写临时目录，取消即删。

**理由**：需求要求"进度 + 取消"且"UI 不 ANR"——计算全在 `Dispatchers.Default`，Compose 只消费 `StateFlow`。

---

## D-09　资源守卫：存储 / 内存 / 热

- **存储**：下载前要求 `可用 ≥ 总大小 × 1.2 + 200MB`；导出前要求 `可用 ≥ 估计大小 × 3`；
- **内存**：`ActivityManager.isLowRamDevice` + `memoryClass`；低端机自动 `MESH_STRIDE=2`（26.8 万 → 6.7 万顶点）；
- **热**：`PowerManager.currentThermalStatus`（API 29+）≥ MODERATE 提示"设备发热，生成可能变慢"；≥ SEVERE 建议冷却后再试（不强行中断）。

---

## D-10　隐私与"零上传"的可验证性

**结论（工程手段，而非口头承诺）**
1. 代码层：`inference/`、`render/`、`export/` 包**禁止**引用 HTTP 客户端（CI grep 规则校验）；
2. `INTERNET` 权限仅被 `modeldownload/` 使用，manifest 注明用途；
3. release 挂 `network_security_config`：仅放行权重 CDN 域名 + `cleartextTrafficPermitted=false`；
4. 飞行模式验收：下载完成后开飞行模式，全流程必须成功（阶段 6 实测）；
5. README 提供可复现的验证命令（`adb shell dumpsys netstats` / 抓包说明）。

---

## D-11　"未验证"标注纪律

统一三档标记：
- `[已实测]`：真机跑通，附设备型号/系统版本/耗时；
- `[已核实]`：有官方文档或仓库来源，未在本机运行；
- `[未验证]`：设计推断，**必须**给出本地验证命令。

阶段 0 的全部结论仅处于 `[已核实]` 或 `[未验证]`——本机无 Android SDK，未做任何编译。

---

## 附：决策速查表

| ID | 一句话 |
|---|---|
| D-01 | 主线 A（深度浮雕），B 只留接口 |
| D-02 | A 之下双后端：Melange / ONNX Runtime，后者默认兜底 |
| D-03 | 导出 GLB 优先，点云 PLY |
| D-04 | 自写 GLES 3.0 预览，SceneView 可选 |
| D-05 | 清单在 assets，权重在 getExternalFilesDir，.part + SHA256 + 原子改名 |
| D-06 | MediaStore Downloads 导出 |
| D-07 | Photo Picker 零权限优先 |
| D-08 | 密封类状态机 + 阶段边界取消 |
| D-09 | 存储/内存/热三守卫 |
| D-10 | 零上传的工程化校验 |
| D-11 | 三档验证标记纪律 |
