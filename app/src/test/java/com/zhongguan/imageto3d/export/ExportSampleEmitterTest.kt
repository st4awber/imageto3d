package com.zhongguan.imageto3d.export

import com.zhongguan.imageto3d.inference.MeshData
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 把 GLB 与 PLY 样本写到 build/ 目录，供外部工具（gltf-validator / MeshLab）校验。
 *
 * 这是「导出能被第三方查看器打开」这条验收的唯一可自动化部分：
 * 单测只能验证结构契约，真正的合规性要靠 Khronos 官方校验器。
 */
class ExportSampleEmitterTest {

    private val outDir = File("build/export-samples")

    /** 构造一个带起伏的网格，避免全零数据让校验器通过但实际不可用。 */
    private fun reliefMesh(n: Int = 40): MeshData {
        val vertexCount = n * n
        val pos = FloatArray(vertexCount * 3)
        val nrm = FloatArray(vertexCount * 3)
        val uv = FloatArray(vertexCount * 2)
        for (r in 0 until n) {
            for (c in 0 until n) {
                val i = r * n + c
                val u = c.toFloat() / (n - 1)
                val v = r.toFloat() / (n - 1)
                pos[i * 3] = (u - 0.5f) * 2f
                pos[i * 3 + 1] = (v - 0.5f) * 2f
                pos[i * 3 + 2] = -1.5f + 0.3f * kotlin.math.sin(u * 6f) * kotlin.math.cos(v * 6f)
                nrm[i * 3 + 2] = 1f
                uv[i * 2] = u
                uv[i * 2 + 1] = v
            }
        }
        val idx = ArrayList<Int>((n - 1) * (n - 1) * 6)
        for (r in 0 until n - 1) {
            for (c in 0 until n - 1) {
                val i00 = r * n + c
                val i10 = r * n + c + 1
                val i01 = (r + 1) * n + c
                val i11 = (r + 1) * n + c + 1
                idx.add(i00); idx.add(i01); idx.add(i10)
                idx.add(i10); idx.add(i01); idx.add(i11)
            }
        }
        return MeshData(pos, nrm, uv, idx.toIntArray(), null)
    }

    /** 最小合法 PNG（1×1 红色），避免依赖 Bitmap。 */
    private fun tinyPng(): ByteArray {
        // 手工构造 1x1 PNG：签名 + IHDR + IDAT + IEND
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        fun chunk(type: String, data: ByteArray): ByteArray {
            val len = java.nio.ByteBuffer.allocate(4).putInt(data.size).array()
            val t = type.toByteArray(Charsets.US_ASCII)
            val crcInput = ByteArray(t.size + data.size)
            System.arraycopy(t, 0, crcInput, 0, t.size)
            System.arraycopy(data, 0, crcInput, t.size, data.size)
            val crc = java.util.zip.CRC32().apply { update(crcInput) }.value
            val crcBytes = java.nio.ByteBuffer.allocate(4).putInt(crc.toInt()).array()
            return len + t + data + crcBytes
        }
        val ihdrData = java.nio.ByteBuffer.allocate(13)
            .putInt(1).putInt(1)   // 1x1
            .put(8)                // bit depth
            .put(2)                // color type RGB
            .put(0).put(0).put(0)
            .array()
        val ihdr = chunk("IHDR", ihdrData)
        // zlib 压缩的 "RGB红色" 原始数据：filter(0) + R G B
        val raw = byteArrayOf(0, (255).toByte(), 0, 0)
        val deflater = java.util.zip.Deflater()
        deflater.setInput(raw); deflater.finish()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        deflater.end()
        val idat = chunk("IDAT", out.toByteArray())
        val iend = chunk("IEND", ByteArray(0))
        return sig + ihdr + idat + iend
    }

    @Test
    fun emit_glb_sample_for_validator() {
        outDir.mkdirs()
        val mesh = reliefMesh()
        val glb = GlbWriter.build(mesh, pngBytesOverride = tinyPng())
        val f = File(outDir, "sample.glb")
        f.writeBytes(glb.bytes)
        println("GLB_SAMPLE=" + f.absolutePath + " bytes=" + glb.bytes.size)
        assertTrue("GLB 应有内容", glb.bytes.size > 100)
    }

    @Test
    fun emit_ply_sample_for_meshlab() {
        outDir.mkdirs()
        val n = 40
        val pos = FloatArray(n * n * 3)
        val col = ByteArray(n * n * 3)
        for (r in 0 until n) {
            for (c in 0 until n) {
                val i = r * n + c
                val u = c.toFloat() / (n - 1)
                val v = r.toFloat() / (n - 1)
                pos[i * 3] = (u - 0.5f) * 2f
                pos[i * 3 + 1] = (v - 0.5f) * 2f
                pos[i * 3 + 2] = -1.5f + 0.3f * kotlin.math.sin(u * 6f)
                col[i * 3] = (u * 255).toInt().toByte()
                col[i * 3 + 1] = (v * 255).toInt().toByte()
                col[i * 3 + 2] = 160.toByte()
            }
        }
        val cloud = com.zhongguan.imageto3d.inference.PointCloudData(pos, col)
        val f = File(outDir, "sample.ply")
        f.outputStream().use { PlyWriter.write(it, cloud) }
        println("PLY_SAMPLE=" + f.absolutePath + " bytes=" + f.length())
        assertTrue("PLY 应有内容", f.length() > 100)
    }
}
