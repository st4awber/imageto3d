package com.zhongguan.imageto3d.ui.multiview

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.zhongguan.imageto3d.camera.PhotoFileStore
import java.util.concurrent.Executors

/**
 * 多视角拍摄页。
 *
 * 引导用户绕物体转一圈拍摄，每拍一张显示进度圆点。
 * 最少 [MultiViewViewModel.MIN_SHOTS] 张，建议 [MultiViewViewModel.SUGGESTED_SHOTS] 张。
 */
@Composable
fun MultiViewCaptureScreen(
    onCancel: () -> Unit,
    /** 处理完成后回调，把结果交给预览页。参数为 Scene3D 与统计。 */
    onCompleted: (com.zhongguan.imageto3d.inference.Scene3D) -> Unit = {},
    vm: MultiViewViewModel = viewModel(),
) {
    val phase by vm.phase.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var isCapturing by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val executor = remember { Executors.newSingleThreadExecutor() }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    DisposableEffect(Unit) {
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            runCatching {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                p.unbindAll()
                p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            }.onFailure { errorText = "相机启动失败：" + it.message }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            runCatching { provider?.unbindAll() }
            executor.shutdown()
        }
    }

    fun capture() {
        if (isCapturing) return
        val cur = phase
        if (cur is MultiViewViewModel.Phase.Capturing && !cur.canAdd) {
            errorText = "已达到 " + cur.limit.max + " 张上限"
            return
        }
        isCapturing = true
        errorText = null
        val target = runCatching { PhotoFileStore.createCaptureTarget(context) }.getOrNull()
        if (target == null) {
            isCapturing = false
            errorText = "无法创建输出文件"
            return
        }
        val opts = ImageCapture.OutputFileOptions.Builder(target.file).build()
        imageCapture.takePicture(
            opts,
            executor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    // CameraX 在后台 executor 回调，Compose 状态必须切回主线程
                    mainHandler.post {
                        isCapturing = false
                        val ok = vm.addShot(target.file.absolutePath)
                        if (!ok) errorText = "添加失败"
                    }
                }

                override fun onError(exc: ImageCaptureException) {
                    mainHandler.post {
                        isCapturing = false
                        errorText = "拍照失败：" + exc.message
                    }
                }
            },
        )
    }

    when (val p = phase) {
        is MultiViewViewModel.Phase.Capturing -> CapturingUi(
            shots = p.shots.size,
            suggested = p.suggested,
            minShots = p.limit.min,
            progress = p.progress,
            canFinish = p.canFinish,
            canUndo = p.shots.isNotEmpty(),
            estimatedMs = p.estimatedMs,
            isCapturing = isCapturing,
            errorText = errorText,
            onCapture = { capture() },
            onUndo = { vm.removeLast() },
            onFinish = { vm.startProcessing() },
            onCancel = onCancel,
            previewContent = {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize(),
                )
            },
        )

        is MultiViewViewModel.Phase.Processing -> ProcessingUi(p)

        is MultiViewViewModel.Phase.Done -> {
            // 一完成就交给外部（预览页），避免用户还要多点一次
            LaunchedEffect(p) { onCompleted(p.scene) }
            DoneUi(p, onCancel)
        }

        is MultiViewViewModel.Phase.Failed -> FailedUi(p.reason, onCancel, vm::reset)
    }
}

@Composable
private fun CapturingUi(
    shots: Int,
    suggested: Int,
    minShots: Int,
    progress: Float,
    canFinish: Boolean,
    canUndo: Boolean,
    estimatedMs: Int,
    isCapturing: Boolean,
    errorText: String?,
    onCapture: () -> Unit,
    onUndo: () -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    previewContent: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        previewContent()

        // 顶部：关闭 + 进度
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCancel) {
                    Icon(Icons.Filled.Close, contentDescription = "取消", tint = Color.White)
                }
                Text(
                    "多角度扫描",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    shots.toString() + "/" + suggested,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFF58A6FF),
                trackColor = Color.White.copy(alpha = 0.25f),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(suggested) { i ->
                    Box(
                        Modifier
                            .size(if (i < shots) 12.dp else 10.dp)
                            .background(
                                if (i < shots) Color(0xFF58A6FF) else Color.White.copy(alpha = 0.35f),
                                CircleShape,
                            )
                            .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape),
                    )
                }
            }
        }

        // 适用范围提示：这条限制很重要，不写清楚会让用户拿街景去拍然后失望
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 100.dp),
        ) {
            if (shots == 0) {
                Text(
                    "适合独立物体（杯子、鞋、摆件等）\n绕它转着拍；街景/风景不适合",
                    color = Color.White.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        // 引导文案
        Box(
            Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = when {
                    shots == 0 -> "对准**一个物体**，拍第一张"
                    shots < minShots -> "绕物体移动 30-45°，保持它在画面中央"
                    shots < suggested -> "继续绕物体转，拍摄更多角度" +
                        if (estimatedMs > 0) "（预计 " + (estimatedMs / 1000) + " 秒）" else ""
                    else -> "已可开始生成，或继续补拍"
                },
                color = Color.White,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }

        // 底部：快门 + 完成
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            errorText?.let {
                Text(
                    it,
                    color = Color(0xFFFF7B72),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onUndo, enabled = canUndo) {
                    Icon(
                        Icons.Filled.Undo,
                        contentDescription = "撤销上一张",
                        tint = if (canUndo) Color.White else Color.White.copy(alpha = 0.3f),
                    )
                }

                // 快门
                Box(
                    Modifier
                        .size(76.dp)
                        .background(Color.White.copy(alpha = 0.25f), CircleShape)
                        .border(3.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(
                        onClick = onCapture,
                        enabled = !isCapturing,
                        modifier = Modifier.size(60.dp).background(Color.White, CircleShape),
                    ) {
                        if (isCapturing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp,
                                color = Color.Black,
                            )
                        }
                    }
                }

                // 占位，保持快门居中
                Spacer(Modifier.width(48.dp))
            }

            if (canFinish) {
                Button(onClick = onFinish) {
                    Text("生成 3D（" + shots + " 张）")
                }
            } else {
                Text(
                    "至少需要 " + minShots + " 张",
                    color = Color.White.copy(alpha = 0.5f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun ProcessingUi(p: MultiViewViewModel.Phase.Processing) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text(p.message)
            Spacer(Modifier.height(8.dp))
            Text(
                p.done.toString() + " / " + p.total,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun DoneUi(p: MultiViewViewModel.Phase.Done, onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("完成：" + p.shotCount + " 张")
            Spacer(Modifier.height(16.dp))
            Button(onClick = onCancel) { Text("返回") }
        }
    }
}

@Composable
private fun FailedUi(reason: String, onCancel: () -> Unit, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp),
        ) {
            Text("处理失败", color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
            Text(reason, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onCancel) { Text("退出") }
                Button(onClick = onRetry) { Text("重新拍摄") }
            }
        }
    }
}
