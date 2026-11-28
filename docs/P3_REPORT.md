# P3 报告 — 导出历史与后续规划

> P3 原清单 4 项。本次完成 1 项（导出历史），其余 3 项说明不做的理由。

---

## 1. 已完成：导出历史

### 1.1 为什么用 DataStore 而不是 Room

P3 原计划写的是「Room 最近导出记录」。实际不需要：

| 需求 | Room | DataStore + JSON |
|---|---|---|
| 存最近 20 条 | Entity + DAO + Database | 一个字符串 key |
| 查询/排序/关联 | 强项 | **不需要** |
| 迁移 | 需要 Migration | 解析失败退回空列表 |
| 构建成本 | 引入 KSP 注解处理器 | 零 |

记录量级是「几条到几十条」，Room 是杀鸡用牛刀。
DataStore 已在依赖里（设置页在用），零新增依赖。

### 1.2 又一个 JVM 单测陷阱：org.json

首版用 `org.json.JSONObject`，**6 项测试全灭**：

```
java.lang.RuntimeException: Method put in org.json.JSONObject not mocked.
```

与 `android.util.Log` 同类问题——`org.json` 在 JVM 单测里是空壳。

**这不是测试环境问题，是设计缺陷**：序列化不该依赖 Android 框架类。
改为手写极简 JSON（字段全是数字/字符串，无嵌套），零依赖、可单测。

### 1.3 实现要点

```kotlin
// 编码：手工拼字符串，转义 " \ \n \r \t 与控制字符
fun encode(list: List<ExportRecord>): String

// 解码：扫描 { } 配对（跳过字符串内的括号），任何异常退回空列表
fun decode(raw: String): List<ExportRecord>
```

**健壮性设计**：

| 输入 | 行为 |
|---|---|
| 空字符串 / 空白 | 空列表 |
| 非 JSON（`{not json`） | 空列表，不抛异常 |
| 截断的半截数据 | 能解析的条目保留 |
| 缺 `path` 字段 | 该条跳过 |
| 缺可选字段 | 用默认值（`0` / `?`） |

### 1.4 真机验证

```
导出：exported ply 3701338B -> Download/ImageTo3D/imageto3d_20261127_191132.ply

首页显示：
  [最近导出]
  [PLY  ·  场景]
  [imageto3d_20261127_191132.ply]
```

### 1.5 发现的遗留问题

首页的「最近导出」区块**原本是写死的占位 UI**，从未连接真实数据：

```kotlin
// 之前：永远是这一句
Text("暂无导出记录")
```

已改为读取真实历史（首页显示最近 3 条，完整列表在设置页）。

---

## 2. 未做的 3 项及理由

### 2.1 B 分支：Idol 3DGS 引擎

| 障碍 | 具体情况 |
|---|---|
| 权重体积 | 约 **8.5 GB**，与「APK < 100 MB + 首次下载」的定位冲突 |
| 许可 | `DINOv3-ViT-H16plus-Idol-LiteRT` 为 **gated(auto) + license=other**，无法自动下载 |
| 硬件 | 需 GPU delegate，中低端机跑不动 |
| 收益 | 3DGS 适合新视角合成，不适合「导出可编辑网格」这个主场景 |

**保留的接口**：`Scene3D` 的 sealed 结构 + 引擎接口已抽象，
接入时只需新增实现类，UI 与导出层无需改动。

### 2.2 自动语义分割

项目已用真实照片实测过深度阈值分割，结论明确：

```
深度直方图：4 个峰（非干净双峰）
Otsu + 中心连通区域 → 选中了前景白衣服（离镜头最近），不是语义主体
边界像素比 0.26%、形心偏移 0.18 —— 数值看似合理，语义是错的
```

**深度阈值无法替代语义分割。** 要做就得引入分割模型（BiRefNet / IS-Net），
与「不增加模型体积」的硬约束冲突。手动框选是当前最优解：零成本、100% 准确。

### 2.3 Melange 后端（A 方案）

运行时需要 Personal Key 向第三方 CDN 拉模型，
与「自托管 + SHA256 自校验」的核心约束冲突；官方样例 minSdk=31。

详见 [DECISIONS.md](./DECISIONS.md) 的 D-01 / D-02。

---

## 3. 最终状态

```
BUILD SUCCESSFUL
release : app-release.apk    19.44 MB（已签名）
lint    : 0 errors, 16 warnings
JVM 测试 : 164 passed, 0 failed   （P2 结束时 151）
```

---

## 4. 改动文件

**新增**
```
export/ExportHistory.kt                    DataStore + 手写 JSON
test/.../ExportHistoryCodecTest.kt         13 项（含脏数据、截断、转义）
```

**修改**
```
export/SceneExporter.kt        导出成功后写历史
ui/SceneHolder.kt              暴露 exportHistory + clearHistory
ui/home/HomeScreen.kt          接真实数据（原来写死「暂无记录」）
ui/settings/SettingsScreen.kt  新增导出历史卡片（含清空）
ui/nav/AppNavGraph.kt          传入历史
```
