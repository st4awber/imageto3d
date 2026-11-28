# STAGE3.md — 阶段 3 报告：端侧推理（已真机验证）

> 设备：**realme RMX5200**，Android 17，骁龙 SM8850，15GB RAM，arm64-v8a
> 状态：**代码完成 + 40 项单测 + 真机端到端验证通过**

---

## 1. 真机实测数据（核心）

```
TEST_IMAGE  = /data/user/0/com.zhongguan.imageto3d/files/inference_test.jpg  (82732 B)
DECODED     = 768x1024
PREPROCESS  elements = 804972  (3 × 518 × 518)
SUCCESS     vertices = 268324   triangles = 514388
TIMING      total = 1560 ms   pre = 9 ms   infer = 1194 ms   mesh = 285 ms
TEXTURE     = 768 x 1024
UV_RANGE    = 0.0 .. 1.0
NORMALS_BAD = 0  (ratio 0.0)
BBOX        maxX = 1.1547005  maxY = 1.1547005  maxZ = 0.4618802
```

### 逐项核验

| 指标 | 实测 | 期望 | 结论 |
|---|---|---|---|
| 推理延迟 | **1194 ms** | 手机端 1–3s | ✅ |
| 总耗时 | **1560 ms** | — | ✅ 可接受 |
| 顶点数 | 268,324 | 518×518 | ✅ 全网格 |
| 三角形 | 514,388 | < 529,098（有剔除） | ✅ 边缘剔除生效 |
| UV 范围 | 0.0–1.0 | [0,1] | ✅ |
| 法线归一化 | 0 个坏点 | 100% | ✅ |
| bbox maxX | 1.1547005 | 2·2·tan(30°)/2 = 1.1547 | ✅ **精确匹配** |
| bbox maxZ | 0.4618802 | 1.1547×0.4/... = 0.4619 | ✅ **精确匹配** |
| 浮雕扁平度 | maxZ < maxX | 应成立 | ✅ |

**bbox 数值是几何正确性的最强证据**：

```
plane_w = 2 × PLANE_Z × tan(FOV/2) = 2 × 2 × tan(30°) = 2.30940
maxX    = plane_w / 2              = 1.15470   ← 实测 1.1547005
maxZ    = plane_w × 0.4 / 2        = 0.46188   ← 实测 0.4618802
```

理论值与实测值到小数点后 6 位一致。

### 深度图正确性（人工确认）

拉取设备端生成的 `depth.png`（518×518 灰度），用真实照片（768×1024 人像）验证：

- 画面**右侧前景人物明亮**（近）
- 画面**左侧背景人物偏暗**（远）
- 人物轮廓、手臂姿态清晰可辨
- 左右两侧竖条为 letterbox 填充区（灰度 127 → 归一化接近 0 → 表现为远景）

方向符合 `larger = closer` 契约。**几何正确。**

---

## 2. 真机暴露并修复的 3 个 bug

### Bug A：ORT 张量 4 倍膨胀 🔴

```
Shape [1, 3, 518, 518], requires 804972 elements
but the buffer has 3219888 elements
```

`3219888 / 804972 = 4.0`。根因：给 `OnnxTensor.createTensor` 传了 **ByteBuffer**，
ORT 的 Java API 在只给 ByteBuffer 时把 `remaining()` 当**元素数**解释，
而每个 float 占 4 字节 → 恰好 4 倍。

修复：改传 `FloatBuffer`。

### Bug B：ORT 1.23.0 触发 SIGILL 崩溃 🔴🔴

```
signal 4 (SIGILL), code 1 (ILL_ILLOPC)
#00..#20  libonnxruntime.so
#20       Java_ai_onnxruntime_OrtSession_run+552
#39       OrtDepthEngine$runInference$2.invokeSuspend+0
```

ORT 1.23.0 的预编译 `.so` 使用了本机 SoC 不支持的 CPU 指令，
**在 `OrtSession.run()` 内部直接 native crash**（Java 层 try/catch 抓不到）。

**版本矩阵实测**（两个约束：16KB 对齐 + 不 SIGILL）：

| 版本 | 16KB 对齐 | 运行 | 结论 |
|---|---|---|---|
| 1.20.0 | ❌ `libonnxruntime4j_jni.so` PT_LOAD=4096 | — | 不可用 |
| 1.21.0 | ❌ 同上 | — | 不可用 |
| 1.22.0 | ✅ 全部 16384 | ✅ | **采用** |
| 1.23.0 | ✅ 全部 16384 | ❌ SIGILL | 不可用 |

最终锁定 **1.22.0**。这个矩阵是把「编译期约束」和「运行期约束」分开验证才得出的。

### Bug C：测试素材选错（非代码问题）

首次验证时深度图中央是白色矩形，一度怀疑预处理错误。
拉取原图后发现：**选中的是我自己的应用截图**（里面还有 16KB 弹窗），
截图中央的弹窗本来就是“近处”的，深度图完全正确。

改用设备上真实照片后一次通过。**教训：验证素材要可控。**

---

## 3. 交付内容

| 文件 | 职责 |
|---|---|
| `inference/GenerationModels.kt` | 五阶段、`DepthMap`、`MeshData`、封闭错误集 |
| `inference/ImageTo3DEngine.kt` | 统一引擎接口 |
| `inference/PreProcessor.kt` | letterbox + NCHW + ImageNet 归一化 |
| `inference/ReliefMeshBuilder.kt` | 深度 → 浮雕网格 / 点云 |
| `inference/OrtDepthEngine.kt` | ONNX Runtime 推理 |
| `inference/EngineRegistry.kt` | 后端选择 |
| `inference/DebugArtifacts.kt` | `depth.png` / `mesh.json` 落盘 |
| `ui/generating/*` | 生成页 UI |
| `androidTest/.../InferencePipelineTest.kt` | **端到端仪器测试** |

---

## 4. 测试体系

| 层级 | 数量 | 内容 |
|---|---|---|
| JVM 单测 | **40** | 下载器/校验器/存储/取消/深度归一化/几何不变量 |
| 仪器测试 | **1** | 端到端：解码→预处理→推理→建网 + 9 项几何断言 |

仪器测试的 9 项断言：

```kotlin
assertEquals("NCHW 元素数", 3 * 518 * 518, pre.data.size)
assertTrue("归一化后应有负值", pre.data.any { it < 0f })
assertTrue("顶点数应 > 10000", mesh.vertexCount > 10_000)
assertEquals("positions 应为 3N", mesh.vertexCount * 3, mesh.positions.size)
assertTrue("索引不得越界", mesh.indices.max() < mesh.vertexCount)
assertTrue("UV 应在 [0,1]", uvMin >= -1e-5f && uvMax <= 1f + 1e-5f)
assertTrue("法线应有 >99% 已归一化", ratio < 0.01f)
assertTrue("maxX 应约 1.15（FOV60/Z2）", mx in 1.0f..1.4f)
assertTrue("浮雕应是扁的：maxZ < maxX", mz < mx)
```

运行方式（比 `connectedAndroidTest` 可靠，后者曾在安装阶段超时）：

```powershell
gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e class com.zhongguan.imageto3d.inference.InferencePipelineTest \
    com.zhongguan.imageto3d.test/androidx.test.runner.AndroidJUnitRunner
```

---

## 5. 技术决策

**不用 NNAPI**：`SessionOptions` 只设 CPU + XNNPACK。NNAPI 在部分 SoC 上静默回退或崩溃，
阶段 3 先保证正确。实测 1194 ms 已可接受。

**平面浮雕而非球面反投影**：单图无法恢复真实相机内参，平面参考让纹理与几何严格对齐。

**低内存自动降采样**：`isLowRamDevice` 或顶点 > 30 万 → `stride = 2`。

**`OrtEnvironment` 不 close**：它是进程级单例，close 会让同进程后续会话不可用。

---

## 6. 构建结果

```
BUILD SUCCESSFUL
release : 20.30 MB
lint    : 0 errors
JVM 测试   : 40 passed
仪器测试   : 1 passed
```

---

## 7. 已知限制

| 项 | 说明 |
|---|---|
| **取消不能中断推理** | `OrtSession.run()` 是阻塞 native 调用，不响应协程取消。点取消要等 ~1.2s 推理跑完 |
| 首次会话创建慢 | 首帧 `createSession` 需约 1–2s（后续复用） |
| 内存峰值 | 26.8 万顶点 ≈ 14.7 MB 几何 + 模型 94 MB |
| 深度是相对的 | 单目相对深度，不是米制绝对距离 |

---

## 8. 下一步（阶段 4）

OpenGL ES 3.0 预览：
- `ReliefGlRenderer`：VBO/IBO 直传 `MeshData`
- `OrbitCamera`：单指旋转 / 双指缩放 / 双击复位
- 顶点 268,324 > 65535 → 必须用 `UNSIGNED_INT` 索引
- 光照：单方向光 + 半球环境光
