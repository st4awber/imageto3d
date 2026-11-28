package com.zhongguan.imageto3d.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 首次启动引导。必须说清四件事（对应 PLAN.md 的 G3/G4 与验收标准）：
 * 体积、需联网、仅 arm64、速度受设备影响。
 */
@Composable
fun OnboardingScreen(
    modelSizeText: String,
    onStartDownload: () -> Unit,
    onSkip: () -> Unit,
) {
    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.padding(top = 16.dp))
            Text("欢迎使用 图片转 3D", style = MaterialTheme.typography.headlineSmall)
            Text(
                "在本机把一张照片变成可旋转、可导出的 3D 浮雕模型。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    BulletItem(
                        "需要下载模型",
                        "首次启动需联网下载约 $modelSizeText 的深度模型。模型不打包在应用里。",
                    )
                    BulletItem(
                        "之后完全离线",
                        "模型下载完成后，开启飞行模式也能完成生成。",
                    )
                    BulletItem(
                        "原图不出设备",
                        "整个生成过程在本机完成，图片不会上传到任何服务器。",
                    )
                    BulletItem(
                        "仅支持 arm64 设备",
                        "应用只提供 arm64-v8a 版本，老旧 32 位设备无法安装。",
                    )
                    BulletItem(
                        "速度取决于设备",
                        "生成耗时与芯片、内存和发热状态有关，低端机可能需要数十秒。",
                    )
                }
            }

            Text(
                "模型为 Depth Anything V2 Small，许可是 Apache-2.0，来源与许可证可在设置页查看。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onStartDownload, modifier = Modifier.weight(1f)) {
                    Text("去下载模型")
                }
                TextButton(onClick = onSkip, modifier = Modifier.weight(1f)) {
                    Text("稍后再说")
                }
            }
        }
    }
}

@Composable
private fun BulletItem(title: String, desc: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", style = MaterialTheme.typography.bodyMedium)
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
