package com.zhongguan.imageto3d.modeldownload

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** 取消语义：外部信号（WorkManager isStopped）与内部信号都应尽快退出并保留 .part。 */
class CancelTest {

    private lateinit var payload: ByteArray
    private lateinit var server: MiniHttpServer
    private lateinit var dir: File

    @Before
    fun setUp() {
        payload = ByteArray(512 * 1024) { (it % 251).toByte() }
        server = MiniHttpServer(payload).also { it.start() }
        dir = File(System.getProperty("java.io.tmpdir"), "cancel-test-" + System.nanoTime()).apply { mkdirs() }
    }

    @After
    fun tearDown() {
        server.stop()
        dir.deleteRecursively()
    }

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun manifest() = ModelManifest(
        id = "m", version = "v1", displayName = "M", license = "Apache-2.0",
        licenseUrl = "", sourceRepo = "", engine = EngineKind.ORT, inputSize = 518,
        normalize = "imagenet", outputKind = "INVERSE_DEPTH",
        totalBytes = payload.size.toLong(),
        files = listOf(ModelFileEntry("model.onnx", server.url(), sha(payload), payload.size.toLong())),
    )

    @Test
    fun external_cancel_short_circuits_before_transfer() = runTest {
        val states = ResumableDownloader(
            freeSpaceProbe = StorageGuard.jvmProbe,
            externalCancel = { true },
        ).download(manifest(), dir).toList()

        assertTrue("expected Cancelled but got " + states.last(), states.last() is DownloadState.Cancelled)
        assertTrue("must not download anything", !File(dir, "model.onnx").exists())
    }

    @Test
    fun mid_transfer_cancel_keeps_part_file() = runTest {
        // 计数式外部信号：放过前 2 次检查，之后取消 —— 模拟传输途中被取消。
        // 直接调 cancel() 不行：download() 入口会重置内部标志（新一次下载应重新开始）。
        var checks = 0
        val d = ResumableDownloader(
            freeSpaceProbe = StorageGuard.jvmProbe,
            externalCancel = { checks++ > 2 },
        )
        val states = d.download(manifest(), dir).toList()

        assertTrue("expected Cancelled but got " + states.last(), states.last() is DownloadState.Cancelled)
        assertTrue("part file must survive cancel", File(dir, "model.onnx.part").exists())
        assertTrue("final file must not exist", !File(dir, "model.onnx").exists())
    }

    @Test
    fun cancel_flag_reset_on_new_download() = runTest {
        // 上一次的 cancel() 不应毒化下一次下载（每次 download 都是新会话）
        val d = ResumableDownloader(freeSpaceProbe = StorageGuard.jvmProbe)
        d.cancel()
        val states = d.download(manifest(), dir).toList()
        assertTrue("expected Installed but got " + states.last(), states.last() is DownloadState.Installed)
    }
}
