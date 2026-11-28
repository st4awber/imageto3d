package com.zhongguan.imageto3d.export

import android.graphics.Bitmap
import com.zhongguan.imageto3d.inference.MeshData
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * GLB 写入器（模型网格，glTF 2.0 binary）。
 *
 * glTF 2.0 的硬性要求（每条都是校验器会报错的点）：
 *  1. magic = 0x46546C67 ("glTF")，version = 2
 *  2. JSON chunk 用 **0x20（空格）** 补齐到 4 字节
 *  3. BIN chunk 用 **0x00** 补齐到 4 字节
 *  4. 每个 bufferView 的 byteOffset 必须是 4 的倍数
 *  5. POSITION accessor **必须**写 min/max
 *  6. 顶点数 > 65535 用 UNSIGNED_INT(5125)，否则 UNSIGNED_SHORT(5123)
 *  7. UV 的 V 轴**不翻转** —— 项目的纹理上传路径已验证 t=0 对应图像顶行
 */
object GlbWriter {

    private const val MAGIC = 0x46546C67
    private const val VERSION = 2
    private const val CHUNK_JSON = 0x4E4F534A   // "JSON"
    private const val CHUNK_BIN = 0x004E4942    // "BIN\0"

    /** 构造结果：GLB 字节 + 元信息，便于单测断言。 */
    data class Glb(
        val bytes: ByteArray,
        val jsonText: String,
        val binLength: Int,
        val indexComponentType: Int,
        val vertexCount: Int,
        val triangleCount: Int,
    )

    /**
     * 生成 GLB。
     *
     * @param texture 网格纹理（原图 letterbox 后的正方形），会编码成 PNG 内嵌
     */
    /**
     * 纹理编码器。默认为 Android Bitmap → PNG；
     * 单测可注入固定字节，避免依赖 android.graphics.Bitmap（JVM 未实现）。
     */
    fun interface PngEncoder {
        fun encode(bitmap: Bitmap): ByteArray
    }

    val defaultPngEncoder = PngEncoder { bmp ->
        ByteArrayOutputStream().use { bos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 90, bos)
            bos.toByteArray()
        }
    }

    fun build(
        mesh: MeshData,
        texture: Bitmap? = null,
        encoder: PngEncoder = defaultPngEncoder,
        /** 直接提供 PNG 字节（优先级高于 texture，便于单测）。 */
        pngBytesOverride: ByteArray? = null,
    ): Glb {
        val vertexCount = mesh.vertexCount
        val indexCount = mesh.indices.size

        // ---- BIN 数据布局 ----
        // [POSITION: N*12][NORMAL: N*12][TEXCOORD: N*8][INDICES: M*4|M*2]
        val posBytes = vertexCount * 3 * 4
        val normBytes = vertexCount * 3 * 4
        val uvBytes = vertexCount * 2 * 4

        // 索引类型：顶点超过 65535 必须用 UNSIGNED_INT
        val useIntIndices = vertexCount > 65535
        val indexComponentType = if (useIntIndices) 5125 else 5123
        val indexStride = if (useIntIndices) 4 else 2
        val idxBytesRaw = indexCount * indexStride

        // 每段按 4 字节对齐
        val posOffset = 0
        val normOffset = align4(posOffset + posBytes)
        val uvOffset = align4(normOffset + normBytes)
        val idxOffset = align4(uvOffset + uvBytes)
        var binLength = idxOffset + idxBytesRaw
        binLength = align4(binLength)

        val bin = ByteBuffer.allocate(binLength).order(ByteOrder.LITTLE_ENDIAN)

        // POSITION + min/max
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        bin.position(posOffset)
        for (i in 0 until vertexCount) {
            val x = mesh.positions[i * 3]
            val y = mesh.positions[i * 3 + 1]
            val z = mesh.positions[i * 3 + 2]
            bin.putFloat(x); bin.putFloat(y); bin.putFloat(z)
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }

        // NORMAL
        bin.position(normOffset)
        for (i in 0 until vertexCount * 3) bin.putFloat(mesh.normals[i])

        // TEXCOORD_0（V 不翻转）
        bin.position(uvOffset)
        for (i in 0 until vertexCount * 2) bin.putFloat(mesh.uvs[i])

        // INDICES
        bin.position(idxOffset)
        if (useIntIndices) {
            for (i in 0 until indexCount) bin.putInt(mesh.indices[i])
        } else {
            for (i in 0 until indexCount) bin.putShort(mesh.indices[i].toShort())
        }

        val binArray = bin.array()

        // ---- 纹理 ----
        val pngBytes: ByteArray? = pngBytesOverride
            ?: texture?.let { encoder.encode(it) }

        var binWithImage = binArray
        var imageOffset = 0
        var imageLength = 0
        if (pngBytes != null) {
            imageOffset = align4(binArray.size)
            imageLength = pngBytes.size
            val total = align4(imageOffset + imageLength)
            binWithImage = ByteArray(total)
            System.arraycopy(binArray, 0, binWithImage, 0, binArray.size)
            System.arraycopy(pngBytes, 0, binWithImage, imageOffset, pngBytes.size)
        }

        // ---- JSON ----
        val json = buildJson(
            vertexCount = vertexCount,
            indexCount = indexCount,
            indexComponentType = indexComponentType,
            posOffset = posOffset, posBytes = posBytes,
            normOffset = normOffset, normBytes = normBytes,
            uvOffset = uvOffset, uvBytes = uvBytes,
            idxOffset = idxOffset, idxBytes = idxBytesRaw,
            minX = minX, minY = minY, minZ = minZ,
            maxX = maxX, maxY = maxY, maxZ = maxZ,
            hasTexture = pngBytes != null,
            imageOffset = imageOffset,
            imageLength = imageLength,
        )

        val jsonBytesRaw = json.toByteArray(Charsets.UTF_8)
        val jsonPadded = padJson(jsonBytesRaw)
        val binPadded = padBin(binWithImage)

        // ---- 组装 GLB ----
        val total = 12 + 8 + jsonPadded.size + 8 + binPadded.size
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(MAGIC)
        out.putInt(VERSION)
        out.putInt(total)
        out.putInt(jsonPadded.size)
        out.putInt(CHUNK_JSON)
        out.put(jsonPadded)
        out.putInt(binPadded.size)
        out.putInt(CHUNK_BIN)
        out.put(binPadded)

        return Glb(
            bytes = out.array(),
            jsonText = json,
            binLength = binPadded.size,
            indexComponentType = indexComponentType,
            vertexCount = vertexCount,
            triangleCount = indexCount / 3,
        )
    }

    fun write(out: OutputStream, mesh: MeshData, texture: Bitmap? = null) {
        out.write(build(mesh, texture).bytes)
    }

    private fun align4(v: Int): Int = (v + 3) and 3.inv()

    /** JSON chunk 必须用空格补齐（0x20）。 */
    private fun padJson(src: ByteArray): ByteArray {
        val pad = (4 - src.size % 4) % 4
        if (pad == 0) return src
        val out = ByteArray(src.size + pad) { if (it < src.size) src[it] else 0x20 }
        return out
    }

    /** BIN chunk 必须用 0x00 补齐。 */
    private fun padBin(src: ByteArray): ByteArray {
        val pad = (4 - src.size % 4) % 4
        if (pad == 0) return src
        return src.copyOf(src.size + pad)
    }

    private fun floats(vararg v: Float): String =
        v.joinToString(separator = ",", prefix = "[", postfix = "]") { fmt(it) }

    /**
     * min/max 必须与 BIN 里的 float32 **逐位一致**。
     *
     * 之前用 "%.6f" 格式化，导致 6 位小数往返后精度丢失，
     * gltf-validator 报 4 个 error：
     *   ACCESSOR_MIN_MISMATCH: declared -1.7995150089263916 vs actual -1.7995154857635498
     *
     * Float.toString() 输出的是「可精确往返该 float32 的最短十进制」，
     * 解析回来仍是同一个 float，因此校验器会通过。
     */
    private fun fmt(f: Float): String {
        if (!f.isFinite()) return "0"
        return f.toString()
    }

    private fun buildJson(
        vertexCount: Int,
        indexCount: Int,
        indexComponentType: Int,
        posOffset: Int, posBytes: Int,
        normOffset: Int, normBytes: Int,
        uvOffset: Int, uvBytes: Int,
        idxOffset: Int, idxBytes: Int,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        hasTexture: Boolean,
        imageOffset: Int,
        imageLength: Int,
    ): String {
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"asset\":{\"version\":\"2.0\",\"generator\":\"ImageTo3D\"},")

        // buffers
        // byteLength 必须覆盖整个 BIN chunk（含纹理），否则校验器报
        // "buffer byteLength exceeds the file size" 或纹理读取失败。
        val totalBin = if (hasTexture) align4(imageOffset + imageLength) else idxOffset + idxBytes
        sb.append("\"buffers\":[{\"byteLength\":").append(totalBin).append("}],")

        // bufferViews
        sb.append("\"bufferViews\":[")
        sb.append("{\"buffer\":0,\"byteOffset\":").append(posOffset)
        sb.append(",\"byteLength\":").append(posBytes)
        sb.append(",\"target\":34962},")
        sb.append("{\"buffer\":0,\"byteOffset\":").append(normOffset)
        sb.append(",\"byteLength\":").append(normBytes)
        sb.append(",\"target\":34962},")
        sb.append("{\"buffer\":0,\"byteOffset\":").append(uvOffset)
        sb.append(",\"byteLength\":").append(uvBytes)
        sb.append(",\"target\":34962},")
        sb.append("{\"buffer\":0,\"byteOffset\":").append(idxOffset)
        sb.append(",\"byteLength\":").append(idxBytes)
        sb.append(",\"target\":34963}")
        if (hasTexture) {
            sb.append(",{\"buffer\":0,\"byteOffset\":").append(imageOffset)
            sb.append(",\"byteLength\":").append(imageLength).append("}")
        }
        sb.append("],")

        // accessors
        sb.append("\"accessors\":[")
        // 0: POSITION（必须有 min/max）
        sb.append("{\"bufferView\":0,\"componentType\":5126,\"count\":").append(vertexCount)
        sb.append(",\"type\":\"VEC3\",\"min\":").append(floats(minX, minY, minZ))
        sb.append(",\"max\":").append(floats(maxX, maxY, maxZ)).append("},")
        // 1: NORMAL
        sb.append("{\"bufferView\":1,\"componentType\":5126,\"count\":").append(vertexCount)
        sb.append(",\"type\":\"VEC3\"},")
        // 2: TEXCOORD_0
        sb.append("{\"bufferView\":2,\"componentType\":5126,\"count\":").append(vertexCount)
        sb.append(",\"type\":\"VEC2\"},")
        // 3: indices
        sb.append("{\"bufferView\":3,\"componentType\":").append(indexComponentType)
        sb.append(",\"count\":").append(indexCount).append(",\"type\":\"SCALAR\"}")
        sb.append("],")

        // materials
        sb.append("\"materials\":[{\"pbrMetallicRoughness\":{")
        if (hasTexture) {
            sb.append("\"baseColorTexture\":{\"index\":0},")
        }
        sb.append("\"metallicFactor\":0,\"roughnessFactor\":0.9}}],")

        // meshes
        sb.append("\"meshes\":[{\"primitives\":[{")
        sb.append("\"attributes\":{\"POSITION\":0,\"NORMAL\":1,\"TEXCOORD_0\":2},")
        sb.append("\"indices\":3,\"material\":0,\"mode\":4}]}],")

        // nodes + scene
        sb.append("\"nodes\":[{\"mesh\":0}],")
        sb.append("\"scenes\":[{\"nodes\":[0]}],")
        sb.append("\"scene\":0")

        if (hasTexture) {
            sb.append(",\"textures\":[{\"sampler\":0,\"source\":0}],")
            sb.append("\"samplers\":[{\"magFilter\":9729,\"minFilter\":9729,")
            sb.append("\"wrapS\":33071,\"wrapT\":33071}],")
            sb.append("\"images\":[{\"bufferView\":4,\"mimeType\":\"image/png\"}]")
        }

        sb.append("}")
        return sb.toString()
    }
}
