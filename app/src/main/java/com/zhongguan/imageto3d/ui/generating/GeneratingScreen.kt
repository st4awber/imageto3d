package com.zhongguan.imageto3d.ui.generating

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zhongguan.imageto3d.camera.rememberImageBitmap
import com.zhongguan.imageto3d.inference.GenerationMode
import com.zhongguan.imageto3d.inference.GenerationStats
import com.zhongguan.imageto3d.inference.SelectionHint
import com.zhongguan.imageto3d.inference.Scene3D
import com.zhongguan.imageto3d.inference.Stage

/**
 * 生成页：原图缩略图 + 五阶段进度 + 日志摘要 + 取消。
 * 生成完成后自动回调 onReady 进入预览页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeneratingScreen(
    sourcePath: String,
    onBack: () -> Unit,
    onResult: (Scene3D, GenerationStats, String) -> Unit,
    onRetry: () -> Unit,
    mode: GenerationMode = GenerationMode.SCENE,
    selection: SelectionHint? = null,
    vm: GeneratingViewModel = viewModel(),
) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val thumb by rememberImageBitmap(sourcePath, maxEdge = 512)

    LaunchedEffect(sourcePath, mode, selection) {
        if (vm.state.value is GeneratingUiState.Idle) {
            vm.start(sourcePath, mode = mode, selection = selection)
        }
    }

    LaunchedEffect(ui) {
        val ready = ui
        if (ready is GeneratingUiState.Ready) {
            onResult(ready.scene, ready.stats, ready.sourcePath)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("生成中") },
                navigationIcon = {
                    IconButton(onClick = {
                        vm.cancel()
                        onBack()
                    }) {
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 原图缩略图
            Card(Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 10f)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    val img = thumb
                    if (img != null) {
                        androidx.compose.foundation.Image(
                            bitmap = img,
                            contentDescription = "原图",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        CircularProgressIndicator()
                    }
                }
            }

            when (val s = ui) {
                is GeneratingUiState.Idle -> Text("准备中…")
                is GeneratingUiState.Running -> RunningBlock(s)
                is GeneratingUiState.Cancelled -> {
                    Text("已取消", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                        Text("重新生成")
                    }
                }
                is GeneratingUiState.Error -> {
                    Text(
                        vm.errorText(s.error),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "错误码：" + s.error.code,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                        Text("重试")
                    }
                }
                is GeneratingUiState.Ready -> {
                    Text("完成，正在打开预览…")
                    StatsBlock(s.stats)
                }
            }
        }
    }
}

@Composable
private fun RunningBlock(s: GeneratingUiState.Running) {
    val stageIndex = Stage.entries.indexOf(s.stage)
    val overall = (stageIndex + s.fraction) / Stage.entries.size

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(s.stage.label, style = MaterialTheme.typography.titleMedium)
            Text(
                "%d ms".format(s.elapsedMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(progress = { overall }, modifier = Modifier.fillMaxWidth())
        Text(
            "%d%%  %s".format((overall * 100).toInt(), s.note ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 阶段清单
        Stage.entries.forEachIndexed { i, st ->
            val done = i < stageIndex
            val current = i == stageIndex
            Text(
                text = (if (done) "✓ " else if (current) "▶ " else "· ") + st.label,
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    done -> MaterialTheme.colorScheme.primary
                    current -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }

        if (s.log.isNotEmpty()) {
            HorizontalDivider()
            Text("日志", style = MaterialTheme.typography.titleSmall)
            Column(
                modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
            ) {
                s.log.takeLast(20).forEach {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun StatsBlock(stats: GenerationStats) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("生成统计", style = MaterialTheme.typography.titleSmall)
            HorizontalDivider()
            StatRow("顶点数", stats.vertexCount.toString())
            StatRow("三角形", stats.triangleCount.toString())
            StatRow("总耗时", stats.totalMs.toString() + " ms")
            StatRow("推理耗时", stats.inferenceMs.toString() + " ms")
            StatRow("建网耗时", stats.meshingMs.toString() + " ms")
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}
