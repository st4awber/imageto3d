package com.zhongguan.imageto3d.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zhongguan.imageto3d.modeldownload.DownloadState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onModelChanged: () -> Unit = {},
    vm: SettingsViewModel = viewModel(),
    holder: com.zhongguan.imageto3d.ui.SceneHolder = viewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val history by holder.exportHistory.collectAsStateWithLifecycle()

    // 下载完成/清除缓存后通知上级刷新模型状态
    androidx.compose.runtime.LaunchedEffect(ui.download, ui.cachedBytes) {
        if (ui.download is DownloadState.Installed) onModelChanged()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ModelCard(ui, vm)
            StorageCard(ui)
            ExportHistoryCard(history, holder::clearHistory)
            PrivacyCard()
        }
    }
}

@Composable
private fun ModelCard(ui: SettingsUiState, vm: SettingsViewModel) {
    val m = ui.manifest
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("模型", style = MaterialTheme.typography.titleSmall)
            HorizontalDivider()

            if (ui.manifestError != null) {
                Text("清单无效：${ui.manifestError}", color = MaterialTheme.colorScheme.error)
                return@Column
            }
            if (m == null) {
                Text("读取中…")
                return@Column
            }

            Text(m.displayName, style = MaterialTheme.typography.bodyMedium)
            Text(
                "版本 ${m.version}｜许可 ${m.license}｜${SettingsViewModel.formatBytes(m.totalBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            when (val s = ui.download) {
                is DownloadState.Idle -> Text("未下载", style = MaterialTheme.typography.bodyMedium)
                is DownloadState.Installed -> Text(
                    "已就绪（离线可用）",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                is DownloadState.Checking -> Text("校验本地文件 ${s.fileIndex + 1}/${s.fileCount}…")
                is DownloadState.Verifying -> Text("校验 SHA256：${s.fileName}…")
                is DownloadState.Downloading -> {
                    Text("${s.fileName}  ${SettingsViewModel.formatBytes(s.bytesDone)} / ${SettingsViewModel.formatBytes(s.bytesTotal)}")
                    LinearProgressIndicator(
                        progress = { s.overallFraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "${SettingsViewModel.formatBytes(s.bytesPerSec)}/s" +
                            if (s.resumed) "（断点续传）" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is DownloadState.Failed -> Text(
                    vm.errorText(s.error),
                    color = MaterialTheme.colorScheme.error,
                )
                is DownloadState.Cancelled -> Text("已取消")
            }

            val busy = ui.download is DownloadState.Downloading ||
                ui.download is DownloadState.Checking ||
                ui.download is DownloadState.Verifying

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) {
                    OutlinedButton(onClick = vm::cancelDownload, modifier = Modifier.weight(1f)) {
                        Text("取消")
                    }
                } else {
                    Button(
                        onClick = vm::startDownload,
                        modifier = Modifier.weight(1f),
                        enabled = ui.download !is DownloadState.Installed,
                    ) {
                        Text(if (ui.download is DownloadState.Installed) "已就绪" else "下载模型")
                    }
                }
                OutlinedButton(
                    onClick = vm::refresh,
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                ) {
                    Text("重新校验")
                }
            }
        }
    }
}

@Composable
private fun StorageCard(ui: SettingsUiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("存储", style = MaterialTheme.typography.titleSmall)
            HorizontalDivider()
            Text("模型占用：${SettingsViewModel.formatBytes(ui.cachedBytes)}")
            Text(
                "可用空间：${SettingsViewModel.formatBytes(ui.storageFreeBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 导出历史。
 *
 * 只记录路径与大小，不记录原图 —— 原图本就不出设备，
 * 历史里也没有任何可回溯到原图的内容。
 */
@Composable
private fun ExportHistoryCard(
    history: List<com.zhongguan.imageto3d.export.ExportRecord>,
    onClear: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("导出历史", style = MaterialTheme.typography.titleSmall)
                if (history.isNotEmpty()) {
                    Text(
                        "清空",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClick = onClear),
                    )
                }
            }
            HorizontalDivider()

            if (history.isEmpty()) {
                Text(
                    "还没有导出记录。在 3D 预览页点右上角下载图标即可导出。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                history.forEach { r ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                r.format + "  ·  " + r.mode,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                SettingsViewModel.formatBytes(r.bytes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            r.displayPath.substringAfterLast('/'),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        )
                        Text(
                            formatTimestamp(r.timestamp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0) return ""
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
    return fmt.format(java.util.Date(ms))
}

@Composable
private fun PrivacyCard() {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("离线与隐私", style = MaterialTheme.typography.titleSmall)
            HorizontalDivider()
            Text(
                "模型下载完成后无需联网即可生成。生成链路不发起任何网络请求，原图始终留在本机。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
