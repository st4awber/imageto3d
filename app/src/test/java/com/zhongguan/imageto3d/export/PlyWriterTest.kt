package com.zhongguan.imageto3d.export

import com.zhongguan.imageto3d.inference.PointCloudData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PLY 头部格式、字节序、点数一致性。 */
class PlyWriterTest {

    private fun sampleCloud(n: Int): PointCloudData {
        val pos = FloatArray(n * 3) { i -> i.toFloat() }
        val col = ByteArray(n * 3) { i -> (i % 256).toByte() }
        return PointCloudData(pos, col)
    }

    @Test
    fun header_declares_binary_little_endian() {
        val h = PlyWriter.headerFor(1000)
        assertTrue("必须声明 binary_little_endian，实际:\n" + h,
            h.contains("format binary_little_endian 1.0"))
        assertTrue("ASCII 会写出 10MB，禁止使用", !h.contains("format ascii"))
    }

    @Test
    fun header_lists_all_six_properties() {
        val h = PlyWriter.headerFor(5)
        listOf(
            "property float x", "property float y", "property float z",
            "property uchar red", "property uchar green", "property uchar blue",
        ).forEach { assertTrue("缺少属性: $it", h.contains(it)) }
    }

    @Test
    fun header_has_no_normals_by_default() {
        // 颜色已烘焙光照，法线语义重复（见 PlyWriter 注释）
        val h = PlyWriter.headerFor(5)
        assertTrue("默认不应带法线", !h.contains("property float nx"))
    }

    @Test
    fun header_element_count_matches() {
        val h = PlyWriter.headerFor(246741)
        assertTrue("element vertex 数应匹配", h.contains("element vertex 246741"))
    }

    @Test
    fun header_ends_with_end_header_newline() {
        val h = PlyWriter.headerFor(1)
        assertTrue("头部必须以 end_header\\n 结尾", h.endsWith("end_header\n"))
    }

    @Test
    fun body_size_matches_computed_bytes() {
        val n = 500
        val cloud = sampleCloud(n)
        val bos = ByteArrayOutputStream()
        PlyWriter.writeBody(bos, cloud)
        assertEquals(
            "二进制体大小应为 n × 15 字节",
            n * PlyWriter.BYTES_PER_POINT,
            bos.size(),
        )
    }

    @Test
    fun body_is_little_endian() {
        // 第 0 点的 x = 1.0f → 小端字节 00 00 80 3F
        val cloud = PointCloudData(floatArrayOf(1f, 2f, 3f), ByteArray(3))
        val bos = ByteArrayOutputStream()
        PlyWriter.writeBody(bos, cloud)
        val b = bos.toByteArray()
        assertEquals(0x00, b[0].toInt() and 0xFF)
        assertEquals(0x00, b[1].toInt() and 0xFF)
        assertEquals(0x80, b[2].toInt() and 0xFF)
        assertEquals(0x3F, b[3].toInt() and 0xFF)
    }

    @Test
    fun body_colors_are_unsigned_bytes() {
        val cloud = PointCloudData(floatArrayOf(0f, 0f, 0f), byteArrayOf(255.toByte(), 128.toByte(), 1))
        val bos = ByteArrayOutputStream()
        PlyWriter.writeBody(bos, cloud)
        val b = bos.toByteArray()
        // 前 12 字节是 3 个 float，之后 3 字节是颜色
        assertEquals(255, b[12].toInt() and 0xFF)
        assertEquals(128, b[13].toInt() and 0xFF)
        assertEquals(1, b[14].toInt() and 0xFF)
    }

    @Test
    fun full_write_header_then_body_is_consistent() {
        val n = 10
        val cloud = sampleCloud(n)
        val bos = ByteArrayOutputStream()
        PlyWriter.write(bos, cloud)
        val all = bos.toByteArray()
        // 头部长度不固定（element 数位数不同），先整体转字符串再定位
        val headerText = String(all, Charsets.US_ASCII)
        val endIdx = headerText.indexOf("end_header\n")
        assertTrue("应能找到 end_header", endIdx > 0)
        val headerLen = endIdx + "end_header\n".length
        assertEquals("头 + 体 = 10 × 15", headerLen + n * PlyWriter.BYTES_PER_POINT, all.size)
    }

    @Test
    fun empty_cloud_writes_header_only() {
        val cloud = PointCloudData(FloatArray(0), ByteArray(0))
        val bos = ByteArrayOutputStream()
        PlyWriter.write(bos, cloud)
        val s = bos.toString("US-ASCII")
        assertTrue(s.contains("element vertex 0"))
        assertTrue(s.endsWith("end_header\n"))
    }
}
