package com.zhongguan.imageto3d.modeldownload

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * 存储守卫的边界行为。
 * 用注入的 FreeSpaceProbe 模拟低存储，避免真的把设备写满。
 */
class StorageGuardTest {

    private lateinit var payload: ByteArray
    private lateinit var server: MiniHttpServer
    private lateinit var dir: File

    @Before
    fun setUp() {
        payload = ByteArray(1024 * 1024) { (it % 251).toByte() }
        server = MiniHttpServer(payload).also { it.start() }
        dir = File(System.getProperty("java.io.tmpdir"), "sg-" + System.nanoTime()).apply { mkdirs() }
    }

    @After
    fun tearDown() {
        server.stop()
        dir.deleteRecursively()
    }

    private fun manifest() = ModelManifest(
        id = "m", version = "v1", displayName = "M", license = "Apache-2.0",
        licenseUrl = "", sourceRepo = "", engine = EngineKind.ORT, inputSize = 518,
        normalize = "imagenet", outputKind = "INVERSE_DEPTH",
        totalBytes = payload.size.toLong(),
        files = listOf(
            ModelFileEntry(
                name = "model.onnx",
                url = server.url(),
                sha256 = "0".repeat(64),
                sizeBytes = payload.size.toLong(),
            ),
        ),
    )

    @Test
    fun requireForDownload_adds_headroom_and_floor() {
        val need = 100L * 1024 * 1024          // 100 MB
        val check = StorageGuard.requireForDownload(
            need,
            dir,
            StorageGuard.FreeSpaceProbe { Long.MAX_VALUE },
        )
        // 100MB * 1.2 + 200MB = 320MB
        assertEquals(320L * 1024 * 1024, check.needBytes)
        assertTrue(check.ok)
    }

    @Test
    fun requireForDownload_fails_when_tight() {
        val need = 100L * 1024 * 1024
        val free = 250L * 1024 * 1024          // 需要 320MB，只有 250MB
        val check = StorageGuard.requireForDownload(need, dir, StorageGuard.FreeSpaceProbe { free })
        assertTrue("should fail", !check.ok)
        assertEquals(free, check.freeBytes)
        assertEquals(320L * 1024 * 1024, check.needBytes)
    }

    @Test
    fun requireForFile_needs_double() {
        val check = StorageGuard.requireForFile(
            50L * 1024 * 1024,
            dir,
            StorageGuard.FreeSpaceProbe { Long.MAX_VALUE },
        )
        assertEquals(100L * 1024 * 1024, check.needBytes)
    }

    @Test
    fun download_emits_StorageInsufficient_before_any_transfer() = runTest {
        var requests = 0
        val dl = ResumableDownloader(
            freeSpaceProbe = StorageGuard.FreeSpaceProbe {
                requests++
                1L   // 几乎没空间
            },
        )
        val states = dl.download(manifest(), dir).toList()

        val failed = states.last()
        assertTrue("expected Failed but got " + failed, failed is DownloadState.Failed)
        val err = (failed as DownloadState.Failed).error
        assertTrue("expected StorageInsufficient but got " + err, err is DownloadError.StorageInsufficient)
        assertTrue("must not create any file", !File(dir, "model.onnx").exists())
        assertTrue("must not create .part", !File(dir, "model.onnx.part").exists())

        val e = err as DownloadError.StorageInsufficient
        assertTrue("error must carry needBytes", e.needBytes > 0)
        assertEquals(1L, e.freeBytes)
        assertTrue("storage error is not retryable", !e.retryable)
    }

    @Test
    fun jvmProbe_returns_positive() {
        assertTrue(StorageGuard.freeBytes(dir, StorageGuard.jvmProbe) > 0)
    }
}
