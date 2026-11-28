package com.zhongguan.imageto3d.modeldownload

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Real verification of the downloader against a local MiniHttpServer.
 *
 * Covers: fresh download + SHA256, idempotency, Range resume, SHA mismatch
 * rejection, server ignoring Range, and HTTP error mapping.
 */
class ResumableDownloaderTest {

    private lateinit var payload: ByteArray
    private lateinit var server: MiniHttpServer
    private lateinit var dir: File

    @Before
    fun setUp() {
        payload = ByteArray(256 * 1024) { (it * 31 % 251).toByte() }
        server = MiniHttpServer(payload).also { it.start() }
        dir = File(System.getProperty("java.io.tmpdir"), "dl-test-" + System.nanoTime()).apply { mkdirs() }
    }

    @After
    fun tearDown() {
        server.stop()
        dir.deleteRecursively()
    }

    private fun downloader(maxRetries: Int = 3) = ResumableDownloader(
        maxRetries = maxRetries,
        freeSpaceProbe = StorageGuard.jvmProbe,
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun manifest(sha: String = sha256(payload)) = ModelManifest(
        id = "m",
        version = "v1",
        displayName = "M",
        license = "Apache-2.0",
        licenseUrl = "",
        sourceRepo = "",
        engine = EngineKind.ORT,
        inputSize = 518,
        normalize = "imagenet",
        outputKind = "INVERSE_DEPTH",
        totalBytes = payload.size.toLong(),
        files = listOf(
            ModelFileEntry(
                name = "model.onnx",
                url = server.url(),
                sha256 = sha,
                sizeBytes = payload.size.toLong(),
            ),
        ),
    )

    @Test
    fun downloads_and_verifies() = runTest {
        val states = downloader().download(manifest(), dir).toList()

        assertTrue("expected Installed but got " + states.last(), states.last() is DownloadState.Installed)
        val f = File(dir, "model.onnx")
        assertTrue("final file must exist", f.exists())
        assertEquals(payload.size.toLong(), f.length())
        assertEquals(sha256(payload), Sha256.ofFile(f))
        assertTrue("no .part may remain", !File(dir, "model.onnx.part").exists())
    }

    @Test
    fun is_idempotent_when_file_intact() = runTest {
        File(dir, "model.onnx").writeBytes(payload)

        val states = downloader().download(manifest(), dir).toList()
        assertTrue(states.last() is DownloadState.Installed)
        assertEquals("no Range request expected when intact", 0, server.rangeRequestCount.get())
    }

    @Test
    fun resumes_from_partial_file() = runTest {
        val half = payload.size / 2
        File(dir, "model.onnx.part").writeBytes(payload.copyOfRange(0, half))

        val states = downloader().download(manifest(), dir).toList()
        assertTrue("expected Installed but got " + states.last(), states.last() is DownloadState.Installed)
        assertTrue("expected a Range request", server.rangeRequestCount.get() >= 1)

        val downloading = states.filterIsInstance<DownloadState.Downloading>()
        assertTrue("expected at least one resumed progress event", downloading.any { it.resumed })
        assertEquals(sha256(payload), Sha256.ofFile(File(dir, "model.onnx")))
    }

    @Test
    fun rejects_wrong_sha256() = runTest {
        val states = downloader(0).download(manifest(sha = "c".repeat(64)), dir).toList()

        val failed = states.last()
        assertTrue("expected failure but got " + failed, failed is DownloadState.Failed)
        val err = (failed as DownloadState.Failed).error
        assertTrue("expected Sha256Mismatch but got " + err, err is DownloadError.Sha256Mismatch)
        assertTrue("corrupt file must be removed", !File(dir, "model.onnx").exists())
    }

    @Test
    fun falls_back_when_server_ignores_range() = runTest {
        server.ignoreRange = true
        File(dir, "model.onnx.part").writeBytes(payload.copyOfRange(0, 1024))

        val states = downloader().download(manifest(), dir).toList()
        assertTrue("expected Installed but got " + states.last(), states.last() is DownloadState.Installed)
        assertEquals(sha256(payload), Sha256.ofFile(File(dir, "model.onnx")))
    }

    @Test
    fun maps_http_error_to_network_error() = runTest {
        server.failWithStatus = 503
        val states = downloader(0).download(manifest(), dir).toList()

        val failed = states.last()
        assertTrue("expected failure but got " + failed, failed is DownloadState.Failed)
        val err = (failed as DownloadState.Failed).error
        assertTrue("expected Network error but got " + err, err is DownloadError.Network)
        assertEquals(503, (err as DownloadError.Network).httpCode)
    }

    @Test
    fun verifyAll_reports_missing() = runTest {
        assertEquals(listOf("model.onnx"), downloader().verifyAll(manifest(), dir))
    }

    @Test
    fun sha256_matches_known_vector() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            sha256(ByteArray(0)),
        )
    }
}
