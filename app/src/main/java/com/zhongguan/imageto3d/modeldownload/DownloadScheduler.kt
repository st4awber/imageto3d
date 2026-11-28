package com.zhongguan.imageto3d.modeldownload

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 后台下载调度门面。
 *
 * 与 [ModelRepository.download]（前台 Flow）并存：
 *  - 前台：用户在设置页盯着进度时用，取消即时；
 *  - 后台：WorkManager，切后台/锁屏仍继续。
 */
class DownloadScheduler(private val context: Context) {

    private val wm: WorkManager get() = WorkManager.getInstance(context)

    fun start() {
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()

        wm.enqueueUniqueWork(
            ModelDownloadWorker.UNIQUE_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    fun cancel() {
        wm.cancelUniqueWork(ModelDownloadWorker.UNIQUE_NAME)
    }

    /** 观察后台任务状态；无任务时返回 null。 */
    fun observe(): Flow<WorkInfo?> =
        wm.getWorkInfosForUniqueWorkFlow(ModelDownloadWorker.UNIQUE_NAME)
            .map { infos -> infos.firstOrNull() }

    fun isRunning(info: WorkInfo?): Boolean =
        info?.state == WorkInfo.State.RUNNING || info?.state == WorkInfo.State.ENQUEUED
}
