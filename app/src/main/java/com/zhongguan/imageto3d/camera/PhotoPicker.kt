package com.zhongguan.imageto3d.camera

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * 系统照片选择器（Photo Picker）。
 *
 * 零权限通道：
 *  - API 33+ 走系统 Photo Picker
 *  - API 30–32 有 Play services 时走其后端实现
 *  - 其余情况 ActivityResultContracts 自动回退 ACTION_OPEN_DOCUMENT
 *
 * 关键：Photo Picker 授予的是**非持久**读权限，异步解码时可能已失效，
 * 因此回调里立刻把内容拷贝到 app 私有目录，下游只消费本地文件路径。
 */
@Composable
fun rememberPhotoPicker(
    onPicked: (String) -> Unit,
    onError: (String) -> Unit = {},
): () -> Unit {
    val context: Context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            onPicked(PickedMediaStore.importToPrivate(context, uri))
        } catch (e: Throwable) {
            Log.e("ImageTo3D", "import failed", e)
            onError(e.message ?: "图片读取失败")
        }
    }
    return {
        launcher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }
}
