package com.zhongguan.imageto3d.export

import com.zhongguan.imageto3d.inference.MeshData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * GLB 结构合规性。
 *
 * 这些断言对应 glTF 2.0 规范的硬性要求，
 * 任何一条不满足都会让 Khronos 校验器报 error。
 *
 * 注意：MeshData 的 texture 字段在 JVM 单测里无法构造（Bitmap 未实现），
 * 因此统一通过 pngBytesOverride 注入假 PNG 字节，
 * 这样容器结构与 JSON 契约仍能被完整验证。
 */
class GlbWriterTest {

    private val fakePng = ByteArray(64) { (it * 3).toByte() }

    private fun cubeMesh(): MeshData {
        val pos = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f)
        val nrm = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f)
        val uv = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)
        val idx = intArrayOf(0, 1, 2)
        return MeshData(pos, nrm, uv, idx, null)
    }

    private fun bigMesh(vertexCount: Int): MeshData {
        val pos = FloatArray(vertexCount * 3)
        val nrm = FloatArray(vertexCount * 3) { if (it % 3 == 2) 1f else 0f }
        val uv = FloatArray(vertexCount * 2)
        val idx = IntArray((vertexCount / 3) * 3) { it }
        return MeshData(pos, nrm, uv, idx, null)
    }

    private fun build(mesh: MeshData) = GlbWriter.build(mesh, pngBytesOverride = fakePng)

    // ---- 容器结构 ----

    @Test
    fun magic_and_version_are_correct() {
        val glb = build(cubeMesh())
        val bb = ByteBuffer.wrap(glb.bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("magic 必须是 0x46546C67 (glTF)", 0x46546C67, bb.getInt(0))
        assertEquals("version 必须是 2", 2, bb.getInt(4))
    }

    @Test
    fun total_length_field_matches_actual() {
        val glb = build(cubeMesh())
        val bb = ByteBuffer.wrap(glb.bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("header.length 必须等于文件实际大小", glb.bytes.size, bb.getInt(8))
    }

    @Test
    fun json_chunk_length_is_multiple_of_four() {
        val glb = build(cubeMesh())
        val bb = ByteBuffer.wrap(glb.bytes).order(ByteOrder.LITTLE_ENDIAN)
        val jsonLen = bb.getInt(12)
        assertEquals("JSON chunk 长度必须是 4 的倍数", 0, jsonLen % 4)
    }

    @Test
    fun json_chunk_type_is_JSON() {
        val glb = build(cubeMesh())
        val bb = ByteBuffer.wrap(glb.bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("chunk type 必须是 JSON (0x4E4F534A)", 0x4E4F534A, bb.getInt(16))
    }

    @Test
    fun bin_chunk_is_present_and_aligned() {
        val glb = build(cubeMesh())
        val bb = ByteBuffer.wrap(glb.bytes).order(ByteOrder.LITTLE_ENDIAN)
        val jsonLen = bb.getInt(12)
        val binHeaderPos = 12 + 8 + jsonLen
        val binLen = bb.getInt(binHeaderPos)
        val binType = bb.getInt(binHeaderPos + 4)
        assertEquals("BIN chunk 长度必须是 4 的倍数", 0, binLen % 4)
        assertEquals("chunk type 必须是 BIN (0x004E4942)", 0x004E4942, binType)
        assertEquals(glb.bytes.size, 12 + 8 + jsonLen + 8 + binLen)
    }

    @Test
    fun json_chunk_padded_with_spaces_not_nulls() {
        val glb = build(cubeMesh())
        val bb = ByteBuffer.wrap(glb.bytes).order(ByteOrder.LITTLE_ENDIAN)
        val jsonLen = bb.getInt(12)
        val jsonStart = 20
        val lastByte = glb.bytes[jsonStart + jsonLen - 1].toInt() and 0xFF
        assertTrue(
            "JSON 补齐必须用空格 0x20，实际 0x" + Integer.toHexString(lastByte),
            lastByte == 0x20 || lastByte == 0x7D,
        )
    }

    // ---- JSON 契约 ----

    @Test
    fun json_declares_gltf_2_0() {
        assertTrue("必须声明 version 2.0", build(cubeMesh()).jsonText.contains("\"version\":\"2.0\""))
    }

    @Test
    fun position_accessor_has_min_and_max() {
        val j = build(cubeMesh()).jsonText
        assertTrue("POSITION accessor 必须有 min", j.contains("\"min\":"))
        assertTrue("POSITION accessor 必须有 max", j.contains("\"max\":"))
    }

    @Test
    fun buffer_view_offsets_are_four_byte_aligned() {
        val j = build(cubeMesh()).jsonText
        val offsets = Regex("\"byteOffset\":(\\d+)").findAll(j)
            .map { it.groupValues[1].toInt() }.toList()
        assertTrue("应至少有 4 个偏移", offsets.size >= 4)
        for (o in offsets) {
            assertEquals("byteOffset 必须是 4 的倍数，实际 $o", 0, o % 4)
        }
    }

    @Test
    fun small_mesh_uses_unsigned_short_indices() {
        val glb = build(cubeMesh())
        assertEquals("小网格应用 UNSIGNED_SHORT", 5123, glb.indexComponentType)
        assertTrue(glb.jsonText.contains("\"componentType\":5123"))
    }

    @Test
    fun large_mesh_uses_unsigned_int_indices() {
        val glb = build(bigMesh(70000))
        assertEquals("大网格必须用 UNSIGNED_INT", 5125, glb.indexComponentType)
        assertTrue(glb.jsonText.contains("\"componentType\":5125"))
    }

    @Test
    fun boundary_65536_uses_unsigned_int() {
        assertEquals(5125, build(bigMesh(65538)).indexComponentType)
    }

    @Test
    fun mesh_primitive_mode_is_triangles() {
        assertTrue("mode 4 = TRIANGLES", build(cubeMesh()).jsonText.contains("\"mode\":4"))
    }

    @Test
    fun json_is_balanced() {
        val j = build(cubeMesh()).jsonText
        assertTrue("应以 { 开头", j.startsWith("{"))
        assertTrue("应以 } 结尾", j.endsWith("}"))
        assertEquals("花括号配平", j.count { it == '{' }, j.count { it == '}' })
        assertEquals("方括号配平", j.count { it == '[' }, j.count { it == ']' })
    }

    @Test
    fun buffer_byte_length_covers_whole_bin_chunk() {
        val glb = build(cubeMesh())
        val m = Regex("\"buffers\":\\[\\{\"byteLength\":(\\d+)").find(glb.jsonText)
        assertTrue("应能解析 buffer byteLength", m != null)
        assertEquals(
            "buffers[0].byteLength 必须等于 BIN chunk 长度（含纹理）",
            glb.binLength,
            m!!.groupValues[1].toInt(),
        )
    }

    @Test
    fun texture_is_embedded_as_png() {
        val j = build(cubeMesh()).jsonText
        assertTrue("应声明 images", j.contains("\"images\":"))
        assertTrue("mimeType 应为 image/png", j.contains("\"mimeType\":\"image/png\""))
        assertTrue("sampler 应用 CLAMP_TO_EDGE", j.contains("\"wrapS\":33071"))
    }
}
