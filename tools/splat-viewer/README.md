# 3DGS 查看器

打开 SHARP 导出的 3D Gaussian Splatting PLY。

## 快速开始

双击 **`启动查看器.bat`**，浏览器会自动打开。

或者手动起服务：

```powershell
cd tools\splat-viewer
python -m http.server 8791
# 然后打开 http://localhost:8791
```

## 操作

| 操作 | 效果 |
|---|---|
| 左键拖动 | 旋转视角 |
| 右键拖动 | 平移 |
| 滚轮 | 缩放（调焦距） |
| 透明度压缩 | 开关。过曝时打开 |
| 深度排序 | 开关。关闭可提速 |
| 复位视角 | 回到正面 |

## 模型文件

| 文件 | 高斯数 | 大小 | 用途 |
|---|---|---|---|
| `sharp_clean_36k.ply` | 36,864 | 2.0 MB | 快速验证 |
| `sharp_clean_149k.ply` | 147,456 | 7.9 MB | **推荐** |
| `sharp_clean.ply` | 589,824 | 31.5 MB | 最高质量 |

## 为什么 Windows 3D 查看器打不开

**Windows 自带 3D 查看器只认网格**（OBJ / STL / GLB / 3MF）——
它期待的是「三角形面片 + 顶点」。

3DGS 的 PLY 里每个元素是**一个高斯**：

```
x y z          位置
f_dc_0..2      SH0 颜色系数
opacity        不透明度（logit 编码）
scale_0..2     协方差轴长（log 编码）
rot_0..3       朝向四元数
```

没有三角形，所以 3D 查看器一个面都画不出来。
**这不是文件损坏，是格式不兼容。**

必须用专门的 splat 渲染器：本目录这个，或在线版
（<https://superspl.at/editor>、<https://antimatter15.com/splat/>）。

## 实现要点

### 坐标系

SHARP 的 `extrinsic` 是**单位矩阵** —— 相机就在原点，朝 +Z 看。
高斯分布在 z = 2.38 ~ 223.7 之间。

所以相机要放在原点，不是包围盒外面。
把相机推到包围盒外 183 单位处，会让所有高斯缩成亚像素，画面全黑。

### 焦距

```
原图内参  fx = fy = 2840.0649   分辨率 3072 × 4096
查看器    focalPx = 2840.0649 × 0.55
```

× 0.55 是因为屏幕比原图小得多。
直接用原焦距会让单个高斯铺满大片屏幕，叠加后严重过曝。
滚轮可以实时调整。

### 混合模式（踩过的坑）

3DGS 论文用 front-to-back：

```glsl
gl.blendFuncSeparate(ONE_MINUS_DST_ALPHA, ONE, ONE_MINUS_DST_ALPHA, ONE);
```

但实测在 ANGLE/D3D11 后端上 **画面全黑**：
`filled=0.0%` —— 目标 alpha 没有按预期累积。

改用 back-to-front 标准预乘混合后正常：

```glsl
gl.blendFuncSeparate(ONE, ONE_MINUS_SRC_ALPHA, ONE, ONE_MINUS_SRC_ALPHA);
// 片元着色器输出 vec4(rgb * a, a)
```

### 排序

每帧在 CPU 上按深度排序全部高斯。
149k 高斯时约 3–4 FPS（无头 SwiftShader 软件渲染）。
真实 GPU 上会快很多。

## 性能参考

```
36k   → 4 FPS    149k → 3 FPS   （软件渲染，无头模式）
```

瓶颈在 CPU 排序 + 每帧重建顶点缓冲。
真机 GPU 上预计 30–60 FPS。

## 限制

| 项 | 说明 |
|---|---|
| 只支持 PLY | 不含 .splat / .ksplat 格式 |
| 不支持球谐高阶 | 只用 SH0（漫反射色），不处理视角相关高光 |
| 无 LOD | 全量高斯每帧排序，大模型会卡 |
| 软件渲染慢 | 无头环境用 SwiftShader |
