package com.zhongguan.imageto3d.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

/** 导出格式与文件名约定。 */
class ExportConventionTest {

    @Test
    fun ply_is_for_point_cloud() {
        assertEquals("ply", ExportFormat.PLY.extension)
        assertEquals("application/octet-stream", ExportFormat.PLY.mimeType)
    }

    @Test
    fun glb_is_for_mesh() {
        assertEquals("glb", ExportFormat.GLB.extension)
        // glTF binary 的标准 MIME 类型
        assertEquals("model/gltf-binary", ExportFormat.GLB.mimeType)
    }

    @Test
    fun extensions_are_distinct() {
        assertTrue(ExportFormat.PLY.extension != ExportFormat.GLB.extension)
    }

    @Test
    fun mime_types_are_distinct() {
        assertTrue(ExportFormat.PLY.mimeType != ExportFormat.GLB.mimeType)
    }
}
