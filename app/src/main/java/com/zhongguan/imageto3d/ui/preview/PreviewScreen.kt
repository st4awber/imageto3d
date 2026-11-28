package com.zhongguan.imageto3d.ui.preview

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.zhongguan.imageto3d.camera.rememberImageBitmap
import com.zhongguan.imageto3d.inference.GenerationMode
import com.zhongguan.imageto3d.inference.SelectionHint

/**
 * 阶段 1 占位预览页：确认图片能正确解码、EXIF 方向校正并显示。
 * 阶段 3–4 接入推理与 GLES 渲染后替换为 3D 预览。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewScreen(
    imagePath: String?,
    onBack: () -> Unit,
    onGenerate: (String, GenerationMode, SelectionHint?) -> Unit = { _, _, _ -> },
    modelReady: Boolean = false,
) {
    val bitmap by rememberImageBitmap(imagePath)

    var mode by remember { mutableStateOf(GenerationMode.SCENE) }
    // 归一化框选（默认中央 60%）
    // 归一化框（0..1）。切到模型模式时若发现框退化成一条线，自动重置为中央 60%，
    // 避免上一次拖拽的坏状态被带进来。
    var selL by rememberSaveable { mutableFloatStateOf(0.2f) }
    var selT by rememberSaveable { mutableFloatStateOf(0.2f) }
    var selR by rememberSaveable { mutableFloatStateOf(0.8f) }
    var selB by rememberSaveable { mutableFloatStateOf(0.8f) }

    // 选区形态：矩形（默认）或多边形（适合不规则物体）
    var polygonMode by rememberSaveable { mutableStateOf(false) }
    // 多边形顶点（归一化 x,y 交替）。null = 尚未开始画
    var polyPoints by remember { mutableStateOf<FloatArray?>(null) }

    LaunchedEffect(mode) {
        if (mode == GenerationMode.MODEL && (selR - selL < 0.05f || selB - selT < 0.05f)) {
            selL = 0.2f; selT = 0.2f; selR = 0.8f; selB = 0.8f
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("已选图片") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(20.dp)
                // 必须可滚动：图片卡片是 1:1 正方形（约 1280px），
                // 加上分段控件、多边形操作行、说明文字、按钮后总高度超过屏幕，
                // 不加滚动时「生成 3D」会被挤出屏幕（实测 bounds 落在 3136 之外）。
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 场景 / 模型 双模式
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                GenerationMode.entries.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = mode == m,
                        onClick = { mode = m },
                        shape = SegmentedButtonDefaults.itemShape(i, GenerationMode.entries.size),
                    ) {
                        Text(if (m == GenerationMode.SCENE) "场景" else "模型")
                    }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    val image = bitmap
                    when {
                        imagePath == null -> Text(
                            "未选择图片",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        image == null -> CircularProgressIndicator()
                        else -> {
                            Image(
                                bitmap = image,
                                contentDescription = "选中的图片",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                            // 模型模式才显示框选层
                            if (mode == GenerationMode.MODEL) {
                                SelectionOverlay(
                                    leftFrac = selL,
                                    topFrac = selT,
                                    rightFrac = selR,
                                    bottomFrac = selB,
                                    onChange = { l, t, r, b ->
                                        selL = l; selT = t; selR = r; selB = b
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                    polygonEnabled = polygonMode,
                                    polygon = polyPoints,
                                    onPolygonChange = { polyPoints = it },
                                )
                            }
                        }
                    }
                }
            }

            // 选区形态切换（仅模型模式）
            //
            // 分成两行：形态选择一行、操作按钮一行。
            // 挤在一行时「多边形（不规则物体）」占 565px，把撤销/重画挤出屏幕
            //（实测控件树里根本没有这两个按钮）。
            if (mode == GenerationMode.MODEL) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = !polygonMode,
                        onClick = { polygonMode = false; polyPoints = null },
                        label = { Text("矩形") },
                    )
                    FilterChip(
                        selected = polygonMode,
                        onClick = { polygonMode = true },
                        label = { Text("多边形") },
                    )
                }
                if (polygonMode) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val cnt = (polyPoints?.size ?: 0) / 2
                        Text(
                            if (cnt < 3) "点按添加顶点（$cnt）" else "已选 $cnt 点",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // 撤销上一个点。
                        //
                        // 为什么需要它：点已有顶点能删除，但**起点被排除**
                        //（起点承担「点回起点闭合」的功能）。
                        // 所以第一个点画错了无法用点击删除，只能整片重画 —— 体验太差。
                        TextButton(
                            onClick = {
                                val cur = polyPoints ?: return@TextButton
                                if (cur.size <= 2) {
                                    polyPoints = null
                                } else {
                                    polyPoints = cur.copyOf(cur.size - 2)
                                }
                            },
                            enabled = cnt > 0,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) { Text("撤销", style = MaterialTheme.typography.labelMedium) }
                        TextButton(
                            onClick = { polyPoints = null },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) { Text("重画", style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }

            Text(
                text = if (mode == GenerationMode.SCENE) {
                    "场景模式：全幅点云，适合查看整体空间关系，导出 PLY。"
                } else if (polygonMode) {
                    "多边形模式：沿物体边缘逐点点击，点回起点闭合。点已有点或长按可删除。"
                } else {
                    "模型模式：拖动四条边线围出主体范围，生成带背面封口的网格，导出 GLB。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                onClick = {
                    val path = imagePath ?: return@Button
                    val hint = if (mode == GenerationMode.MODEL) {
                        // 归一化 → 引擎会按 depth 尺寸换算。
                        // 多边形模式下把顶点一起带上，引擎侧 toMask 会自动栅格化。
                        val poly = if (polygonMode) {
                            polyPoints?.takeIf { it.size >= 6 }
                        } else null
                        SelectionHint.fromNormalized(selL, selT, selR, selB, 1000, 1000)
                            .copy(polygon = poly)
                    } else {
                        null
                    }
                    onGenerate(path, mode, hint)
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = imagePath != null && modelReady,
            ) {
                Text(if (modelReady) "生成 3D" else "需先下载模型")
            }

            TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text("重新选择")
            }
        }
    }
}
