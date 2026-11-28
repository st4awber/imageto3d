package com.zhongguan.imageto3d.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导出历史的 JSON 编解码。
 *
 * DataStore 里存的是字符串，历史数据可能在版本升级后变得不兼容，
 * 因此解析必须能扛住脏数据而不是崩溃。
 *
 * 注意：实现刻意不依赖 org.json —— 它在 JVM 单测里是 stub（not mocked）。
 */
class ExportHistoryCodecTest {

    private fun sample(n: Int) = (1..n).map {
        ExportRecord(
            displayPath = "Download/ImageTo3D/imageto3d_00$it.ply",
            bytes = 1000L * it,
            format = "PLY",
            timestamp = 1700000000000L + it,
            mode = "场景",
        )
    }

    @Test
    fun roundtrip_preserves_all_fields() {
        val list = sample(3)
        val back = ExportHistory.decode(ExportHistory.encode(list))
        assertEquals("条数应一致", list.size, back.size)
        assertEquals(list[0].displayPath, back[0].displayPath)
        assertEquals(list[0].bytes, back[0].bytes)
        assertEquals(list[0].format, back[0].format)
        assertEquals(list[0].timestamp, back[0].timestamp)
        assertEquals(list[0].mode, back[0].mode)
    }

    @Test
    fun order_is_preserved() {
        val back = ExportHistory.decode(ExportHistory.encode(sample(3)))
        assertEquals("imageto3d_001.ply", back[0].displayPath.substringAfterLast('/'))
        assertEquals("imageto3d_002.ply", back[1].displayPath.substringAfterLast('/'))
        assertEquals("imageto3d_003.ply", back[2].displayPath.substringAfterLast('/'))
    }

    @Test
    fun empty_list_roundtrips() {
        assertEquals(0, ExportHistory.decode(ExportHistory.encode(emptyList())).size)
    }

    @Test
    fun blank_input_returns_empty() {
        assertEquals(0, ExportHistory.decode("").size)
        assertEquals(0, ExportHistory.decode("   ").size)
    }

    @Test
    fun malformed_json_returns_empty_not_crash() {
        assertEquals(0, ExportHistory.decode("{not json").size)
        assertEquals(0, ExportHistory.decode("[{\"path\":").size)
        assertEquals(0, ExportHistory.decode("{\"a\":1}").size)
    }

    @Test
    fun records_without_path_are_skipped() {
        val json = "[{\"bytes\":100,\"format\":\"PLY\"},{\"path\":\"a.ply\",\"bytes\":5}]"
        val list = ExportHistory.decode(json)
        assertEquals("缺 path 的应被跳过", 1, list.size)
        assertEquals("a.ply", list[0].displayPath)
    }

    @Test
    fun missing_optional_fields_use_defaults() {
        val r = ExportHistory.decode("[{\"path\":\"a.ply\"}]")[0]
        assertEquals(0L, r.bytes)
        assertEquals("?", r.format)
        assertEquals(0L, r.timestamp)
        assertEquals("?", r.mode)
    }

    @Test
    fun unicode_in_path_survives() {
        val list = listOf(
            ExportRecord("Download/ImageTo3D/中文 文件名.ply", 1, "PLY", 1, "场景"),
        )
        val back = ExportHistory.decode(ExportHistory.encode(list))
        assertTrue("中文应完整保留", back[0].displayPath.contains("中文"))
    }

    @Test
    fun quotes_and_backslashes_are_escaped() {
        val tricky = "path\"with\\quotes\"and\\backslashes"
        val list = listOf(ExportRecord(tricky, 1, "PLY", 1, "场景"))
        val back = ExportHistory.decode(ExportHistory.encode(list))
        assertEquals("特殊字符应往返一致", tricky, back[0].displayPath)
    }

    @Test
    fun newline_in_string_is_escaped() {
        val list = listOf(ExportRecord("a\nb.ply", 1, "PLY", 1, "场景"))
        val back = ExportHistory.decode(ExportHistory.encode(list))
        assertEquals("a\nb.ply", back[0].displayPath)
    }

    @Test
    fun large_values_survive() {
        val list = listOf(
            ExportRecord("a.glb", Long.MAX_VALUE, "GLB", Long.MAX_VALUE, "模型"),
        )
        val back = ExportHistory.decode(ExportHistory.encode(list))
        assertEquals(Long.MAX_VALUE, back[0].bytes)
        assertEquals(Long.MAX_VALUE, back[0].timestamp)
    }

    @Test
    fun corrupted_tail_is_tolerated() {
        // 模拟写入过程被中断：前半段完整，后半段截断
        val good = ExportHistory.encode(sample(2))
        val broken = good.substring(0, good.length - 20)
        val list = ExportHistory.decode(broken)
        assertTrue("完整的那条应能解析出来", list.isNotEmpty())
        assertEquals("imageto3d_001.ply", list[0].displayPath.substringAfterLast('/'))
    }

    @Test
    fun encode_produces_canonical_shape() {
        val s = ExportHistory.encode(sample(1))
        assertTrue("应以 [ 开头", s.startsWith("["))
        assertTrue("应以 ] 结尾", s.endsWith("]"))
        assertTrue("应含 path 字段", s.contains("\"path\":"))
        assertTrue("应含 bytes 字段", s.contains("\"bytes\":"))
    }
}
