继续这个项目，执行**阶段 8：导出**。

先读 `PROJECT_STATUS.md` 了解现状（阶段 0–7 已完成并真机验证，112 项单测全过，release 19.38 MB）。

## 本次目标

把 `Scene3D` 导出到系统 Downloads：场景模式出 PLY，模型模式出 GLB。
这是**唯一未完成的核心功能**，做完整个 MVP 闭环。

## 现状（不要重复做）

```
inference/GenerationModels.kt 已有：
  MeshData(positions, normals, uvs, indices, texture: Bitmap)
  PointCloudData(positions: FloatArray, colors: ByteArray)  // RGB 各字节，非 float
  Scene3D.Mesh / Scene3D.Points

export/ 目录【不存在】，需要新建。
```

实测数据（供你估算文件大小）：

```
场景模式：246,741 点             → PLY 约 3.7 MB（binary, xyz+rgb）
模型模式：102,392 顶点 / 202,390 三角形 + 纹理 → GLB 约 1-3 MB
```

## 要新建的文件

```
export/SceneExporter.kt      统一入口接口
export/PlyWriter.kt          点云 → PLY
export/GlbWriter.kt          网格 → GLB (glTF 2.0 binary)
export/MediaStoreExporter.kt 写入 Downloads
```

## 关键规格（这些参数错了文件就打不开，必须严格按此实现）

### PLY（场景模式）

```
ply
format binary_little_endian 1.0
element vertex N
property float x
property float y
property float z
property uchar red
property uchar green
property uchar blue
end_header
<< N × 15 字节二进制 >>
```

- **不要用 ASCII**：25 万点会写出约 10MB 文本，且精度丢失
- `PointCloudData.colors` 是 `ByteArray`，直接写，**不要转 float**
- 头部用 `\n` 结尾（不是 `\r\n`），头部与数据之间无空行
- 点数 N 必须与实际写出的一致

### GLB（模型模式）

```
头部 12 字节 : magic=0x46546C67("glTF") | version=2 | totalLength
Chunk 0      : length | type=0x4E4F534A("JSON") | JSON 数据
Chunk 1      : length | type=0x004E4942("BIN")  | 二进制数据
```

**易错的六个点**：

1. **JSON chunk 用 `0x20`（空格）补齐到 4 字节**，BIN chunk 用 `0x00` 补齐
2. **索引类型**：顶点数 102,392 > 65535 → 必须用 `UNSIGNED_INT`，componentType = **5125**
3. **POSITION accessor 必须写 `min` / `max`**（3 元素数组），否则校验器直接报错
4. **UV 的 V 轴不要翻转** —— 本项目已实测确认 `GLUtils.texImage2D` 的行 0 就是 t=0
5. **accessor 的 byteOffset 必须满足 `offset % componentSize == 0`**
6. **纹理用 PNG**（`image/png`），sampler 用 `CLAMP_TO_EDGE`，不要 KTX2/BasisU

`MeshData` 的字段映射：

```
positions → POSITION, VEC3, FLOAT(5126)
normals   → NORMAL,   VEC3, FLOAT
uvs       → TEXCOORD_0, VEC2, FLOAT
indices   → indices, SCALAR, UNSIGNED_INT(5125)
texture   → PNG 编码后放 BIN chunk，用 bufferView + image
            （PNG 不参与 accessor，直接作为 image 的 bufferView）
```

### MediaStore

```kotlin
val values = ContentValues().apply {
    put(MediaStore.Downloads.DISPLAY_NAME, "imageto3d_yyyyMMdd_HHmmss.ply")
    put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")  // GLB 用 "model/gltf-binary"
    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ImageTo3D")
    put(MediaStore.Downloads.IS_PENDING, 1)
}
// 写完必须 IS_PENDING = 0，否则文件在文件管理器里不可见
```

- **API 29+** 用 `MediaStore.Downloads`
- **API 26–28** 无 `RELATIVE_PATH`，降级为 `WRITE_EXTERNAL_STORAGE` + 直写公共 Downloads
- 文件名带时间戳：`imageto3d_20261127_174500.ply`
- 重名不能覆盖，自动加 `(1)` 后缀

## UI 接线

预览页加「导出」按钮：

- 场景模式 → 导出 PLY
- 模型模式 → 导出 GLB
- 导出中显示进度/禁用按钮
- 成功后显示**可点击的路径**（点击用 `Intent.ACTION_VIEW` 打开）
- 失败要给出具体原因（存储不足 / IO 错误 / 编码失败）

首页「最近导出」占位卡片改为显示最近 5 条。**不要引入 Room**（当前没有该依赖），
用 DataStore 存一个简单的 JSON 列表即可。

## 测试要求

**现有 112 项单测必须保持全绿**。新增：

| 套件 | 必测内容 |
|---|---|
| `PlyWriterTest` | 头部格式正确、字节序、点数一致、空点云不崩 |
| `GlbWriterTest` | magic/version/length 正确、两个 chunk 都 4 字节对齐、accessor min/max 存在、索引 componentType=5125 |
| `ExportNamingTest` | 时间戳格式、重名加后缀 |

`GlbWriterTest` 建议**真的解析回读**：把写出的字节按 GLB 规范解析一遍，
校验 chunk 长度、JSON 可解析、accessor 引用的 bufferView 在范围内。
只断言「文件非空」没有意义。

## 验收（必须真实执行，不许写「应该可以」）

1. **`gltf-validator` 零 error** —— 本机已确认可用：
   ```powershell
   npm install -g gltf-validator   # 或 npx
   ```
   导出 GLB 后拉到本机，跑校验，把完整输出贴出来。

2. **PLY 结构自检** —— 用 Python 解析头部 + 抽样读取顶点，确认
   点数与头部一致、坐标在合理范围、颜色非全零。

3. **真机导出** —— 设备已连接（realme RMX5200 / Android 17）。
   `adb shell ls -la /sdcard/Download/ImageTo3D/` 确认文件存在且大小合理，
   再 `adb pull` 出来做上述校验。

**MeshLab 打开验证需要我手动做**，你只需在报告里标注「未验证：MeshLab 打开」。

## 已知陷阱（本项目已踩过，不要重犯）

1. **不要用 `android.opengl.Matrix`** —— JVM 单测报 not mocked。项目已有 `render/MatrixMath.kt`。
2. **纯逻辑层不要调 `android.util.Log`** —— 曾导致 8 项测试全灭。要日志就注入回调。
3. **不要引入新依赖**除非必要（尤其不要加 Room）。
4. **`OrtSession.run()` 阻塞**，导出不要放在推理线程。
5. **`getExternalFilesDir` 与 Downloads 是两回事** —— 导出必须走 MediaStore，不能写 app 私有目录。

## 输出要求

按阶段交付，每次只做一步，做完报告：

1. `PlyWriter` + `PlyWriterTest` → 编译通过 + 测试绿 + 本机 Python 校验通过
2. `GlbWriter` + `GlbWriterTest` → 编译通过 + 测试绿 + **gltf-validator 零 error**
3. `MediaStoreExporter` + UI 接线 → 真机导出成功 + `adb ls` 确认
4. 更新 `PROJECT_STATUS.md` 和 `docs/STAGE8.md`

**先做第 1 步**，做完停下等我确认，不要一口气写完四个文件。
