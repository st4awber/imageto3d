package com.zhongguan.imageto3d.camera

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext

/**
 * 用项目自身的 ImageLoader 解码图片，供 Compose 显示。
 *
 * 刻意不引入第三方图片加载库：coil 会传递依赖 okhttp3，使 APK 内出现 HTTP 客户端，
 * 与"零上传、可审计"的隐私约束冲突（见 DECISIONS.md D-10）。
 */
@Composable
fun rememberImageBitmap(
    filePath: String?,
    maxEdge: Int = 1024,
): State<ImageBitmap?> {
    val context: Context = LocalContext.current
    val state = remember(filePath, maxEdge) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(filePath, maxEdge) {
        state.value = null
        if (filePath == null) return@LaunchedEffect
        state.value = try {
            ImageLoader.decode(context, filePath, maxEdge).asImageBitmap()
        } catch (e: Throwable) {
            Log.e("ImageTo3D", "decode failed path=$filePath", e)
            null
        }
    }
    return state
}

/** 解码为 Bitmap，保留原始引用供后续推理复用。 */
@Composable
fun rememberBitmap(filePath: String?, maxEdge: Int = 2048): State<Bitmap?> {
    val context: Context = LocalContext.current
    val state = remember(filePath, maxEdge) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(filePath, maxEdge) {
        state.value = null
        if (filePath == null) return@LaunchedEffect
        state.value = try {
            ImageLoader.decode(context, filePath, maxEdge)
        } catch (e: Throwable) {
            Log.e("ImageTo3D", "decode failed path=$filePath", e)
            null
        }
    }
    return state
}
