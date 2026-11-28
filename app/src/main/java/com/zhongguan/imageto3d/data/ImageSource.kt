package com.zhongguan.imageto3d.data

import android.net.Uri

/** 图片来源，用于日志与后续统计；不影响生成链路。 */
enum class ImageSource { CAMERA, PICKER, GALLERY }

/** 用户选定的一张待生成图片。uri 仅在本机流转，永不离开进程。 */
data class SelectedImage(
    val uri: Uri,
    val source: ImageSource,
)
