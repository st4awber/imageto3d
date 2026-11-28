package com.zhongguan.imageto3d.modeldownload

import android.os.StatFs
import java.io.File

/**
 * 存储守卫（DECISIONS.md D-09）。
 *
 * 可用空间探测通过 [FreeSpaceProbe] 注入：
 *  - 生产：Android StatFs
 *  - 单测：java.io.File.usableSpace（本地 JVM 可运行）
 * 这样守卫逻辑本身可被真实测试，而不是被 Android 框架桩挡住。
 */
object StorageGuard {

    private const val DOWNLOAD_HEADROOM = 1.2
    private const val DOWNLOAD_MIN_EXTRA = 200L * 1024 * 1024

    data class Check(val ok: Boolean, val needBytes: Long, val freeBytes: Long)

    /** 可用空间探测器。 */
    fun interface FreeSpaceProbe {
        fun freeBytes(dir: File): Long
    }

    /** 生产实现：StatFs 反映真实分区可用空间。 */
    val androidProbe = FreeSpaceProbe { dir ->
        val target = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() } ?: dir
        runCatching { StatFs(target.absolutePath).availableBytes }.getOrDefault(0L)
    }

    /** 本机 JVM 实现，供单元测试。 */
    val jvmProbe = FreeSpaceProbe { dir ->
        val target = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() } ?: dir
        target.usableSpace
    }

    fun freeBytes(dir: File, probe: FreeSpaceProbe = androidProbe): Long = probe.freeBytes(dir)

    fun requireForDownload(
        needBytes: Long,
        dir: File,
        probe: FreeSpaceProbe = androidProbe,
    ): Check {
        val required = (needBytes * DOWNLOAD_HEADROOM).toLong() + DOWNLOAD_MIN_EXTRA
        val free = probe.freeBytes(dir)
        return Check(ok = free >= required, needBytes = required, freeBytes = free)
    }

    fun requireForFile(fileBytes: Long, dir: File, probe: FreeSpaceProbe = androidProbe): Check {
        val required = fileBytes * 2
        val free = probe.freeBytes(dir)
        return Check(ok = free >= required, needBytes = required, freeBytes = free)
    }
}
