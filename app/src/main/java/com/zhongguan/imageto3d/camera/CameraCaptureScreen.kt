package com.zhongguan.imageto3d.camera

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * CameraX 拍照页。
 *
 * 输出走 FileProvider（见 PhotoFileStore），不申请任何存储权限。
 * 拍照在 IO 线程执行，Compose 状态只在主线程更新，UI 不阻塞。
 */
@Composable
fun CameraCaptureScreen(
    onCaptured: (String) -> Unit,
    onCancel: () -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnCaptured by rememberUpdatedState(onCaptured)
    val latestOnError by rememberUpdatedState(onError)

    var isCapturing by remember { mutableStateOf(false) }
    var cameraBound by remember { mutableStateOf(false) }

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
            // COMPATIBLE(TextureView) 兼容性最好；预览黑屏常是环境过暗所致，
            // 实测极暗场景下成像最大像素值仅 9/255，属正常成像而非渲染故障。
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    DisposableEffect(Unit) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                )
                cameraBound = true
            }.onFailure {
                latestOnError("相机不可用：${it.message ?: "未知错误"}")
            }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
            executor.shutdown()
        }
    }

    // 无相机硬件时给出明确提示，而不是黑屏
    val hasCamera = remember { context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY) }
    LaunchedEffect(hasCamera) {
        if (!hasCamera) latestOnError("本机没有可用相机，请改用相册选图")
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (hasCamera) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )
        }

        IconButton(
            onClick = onCancel,
            modifier = Modifier.align(Alignment.TopStart).padding(16.dp),
        ) {
            Icon(Icons.Filled.Close, contentDescription = "取消", tint = Color.White)
        }

        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (cameraBound) "对准主体，保持画面稳定" else "正在启动相机…",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White
            )
            Box(
                modifier = Modifier
                    .size(74.dp)
                    .background(
                        color = if (isCapturing) Color.Gray else Color.White,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isCapturing) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), color = Color.Black)
                } else {
                    IconButton(
                        enabled = cameraBound,
                        onClick = {
                            isCapturing = true
                            val target = PhotoFileStore.createCaptureTarget(context)
                            val options = ImageCapture.OutputFileOptions.Builder(target.file).build()
                            imageCapture.takePicture(
                                options,
                                executor,
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                        // CameraX 在传入的 executor 上回调。这里传入的是后台线程池，
                                        // 而 Compose 状态更新与 Navigation 都要求主线程，
                                        // 因此必须显式切回主线程再回调出去。
                                        mainHandler.post {
                                            PhotoFileStore.pruneOldCaptures(context)
                                            isCapturing = false
                                            latestOnCaptured(target.file.absolutePath)
                                        }
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        mainHandler.post {
                                            isCapturing = false
                                            latestOnError("拍照失败：${exception.message ?: "未知错误"}")
                                        }
                                    }
                                },
                            )
                        },
                    ) {
                        Icon(Icons.Filled.CameraAlt, contentDescription = "拍照", tint = Color.Black)
                    }
                }
            }
        }
    }
}
