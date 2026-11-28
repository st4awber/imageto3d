package com.zhongguan.imageto3d.modeldownload

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** 流式计算，避免把大文件读进内存。 */
object Sha256 {

    private const val BUFFER = 64 * 1024

    fun ofFile(file: File): String = file.inputStream().use { ofStream(it) }

    fun ofStream(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
