package com.zhongguan.imageto3d.ui.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zhongguan.imageto3d.inference.Scene3D
import com.zhongguan.imageto3d.render.ReliefGlSurfaceView
import com.zhongguan.imageto3d.ui.SceneHolder

/**
 * 3D 预览页：GLES 渲染 + 手势 + 统计信息。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScenePreviewScreen(
    onBack: () -> Unit,
    holder: SceneHolder = viewModel(),
) {
    val result by holder.result.collectAsStateWithLifecycle()
    val exportState by holder.exportState.collectAsStateWithLifecycle()
    var glView by remember { mutableStateOf<ReliefGlSurfaceView?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var pointScale by remember { mutableStateOf(1f) }

    val lifecycleOwner = LocalLifecycleOwner.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("3D 预览") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { glView?.resetView() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "复位视角")
                    }
                    // 导出：按场景类型自动选 PLY / GLB
                    IconButton(
                        enabled = result != null && exportState !is SceneHolder.ExportState.Exporting,
                        onClick = { holder.export() },
                    ) {
                        if (exportState is SceneHolder.ExportState.Exporting) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Download, contentDescription = "导出")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(Modifier.fillMaxWidth().weight(1f)) {
                Box(Modifier.fillMaxSize()) {
                    val current = result
                    if (current == null) {
                        Text(
                            "没有可预览的场景",
                            modifier = Modifier.align(Alignment.Center),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                ReliefGlSurfaceView(ctx).also { view ->
                                    glView = view
                                    view.setScene(current.scene)
                                }
                            },
                            update = { view ->
                                view.setScene(current.scene)
                            },
                        )
                    }

                    errorText?.let {
                        Text(
                            it,
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            Text(
                "单指拖动旋转 · 双指缩放 · 双击复位",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            // 点大小调节：调试期用于找到最合适的填充度
            if (result?.scene is Scene3D.Points) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("点大小", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = pointScale,
                        onValueChange = {
                            pointScale = it
                            glView?.setPointSizeScale(it)
                        },
                        valueRange = 0.3f..3f,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        String.format("%.1f×", pointScale),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            when (val es = exportState) {
                is SceneHolder.ExportState.Done -> ExportResultCard(
                    path = es.outcome.displayPath,
                    bytes = es.outcome.bytes,
                    format = es.outcome.format.extension.uppercase(),
                )
                is SceneHolder.ExportState.Failed -> Card(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                ) {
                    Text(
                        "导出失败：" + es.reason,
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                else -> Unit
            }

            result?.let { StatsPanel(it.scene, it.stats) }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> glView?.onResume()
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> glView?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glView?.release()
        }
    }

    LaunchedEffect(glView, result) {
        // 渲染器异步初始化，稍后读一次错误
        kotlinx.coroutines.delay(600)
        errorText = glView?.lastError()
    }
}

@Composable
private fun ExportResultCard(path: String, bytes: Long, format: String) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "已导出 " + format,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                path,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                formatBytes(bytes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

private fun formatBytes(b: Long): String = when {
    b >= 1L shl 20 -> String.format("%.2f MB", b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> String.format("%.1f KB", b / (1L shl 10).toDouble())
    else -> "$b B"
}

@Composable
private fun StatsPanel(scene: Scene3D, stats: com.zhongguan.imageto3d.inference.GenerationStats) {
    val vertexCount = when (scene) {
        is Scene3D.Mesh -> scene.data.vertexCount
        is Scene3D.Points -> scene.data.pointCount
    }
    val triangleCount = when (scene) {
        is Scene3D.Mesh -> scene.data.triangleCount
        is Scene3D.Points -> 0
    }

    Card(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("模型信息", style = MaterialTheme.typography.titleSmall)
            HorizontalDivider()
            InfoRow("类型", if (scene is Scene3D.Mesh) "浮雕网格" else "点云")
            InfoRow("顶点/点", vertexCount.toString())
            if (triangleCount > 0) InfoRow("三角形", triangleCount.toString())
            InfoRow("生成耗时", stats.totalMs.toString() + " ms")
            InfoRow("推理耗时", stats.inferenceMs.toString() + " ms")
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}
