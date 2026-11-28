package com.zhongguan.imageto3d.modeldownload

import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 极简 HTTP/1.1 服务器，仅供单元测试使用。
 *
 * 不依赖 com.sun.net.httpserver（Android 单测编译单元不可见），
 * 只实现测试需要的：GET、Range、Content-Length、Connection: close。
 */
class MiniHttpServer(
    private val payload: ByteArray,
    private val path: String = "/model.onnx",
) {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)

    val port: Int get() = socket.localPort
    val rangeRequestCount = AtomicInteger(0)

    @Volatile
    var ignoreRange: Boolean = false

    @Volatile
    var failWithStatus: Int? = null

    fun url(): String = "http://127.0.0.1:" + port + path

    fun start() {
        thread(isDaemon = true, name = "mini-http") {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    break
                }
                thread(isDaemon = true) { serve(client) }
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { socket.close() }
    }

    private fun serve(client: Socket) {
        client.use { c ->
            val reader = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = reader.readLine() ?: return
            var rangeHeader: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(":").trim()
                }
            }

            val out = BufferedOutputStream(c.getOutputStream())
            val forced = failWithStatus
            if (forced != null) {
                writeHead(out, forced, 0, null, null)
                out.flush()
                return
            }

            if (!requestLine.contains(path)) {
                writeHead(out, 404, 0, null, null)
                out.flush()
                return
            }

            if (rangeHeader != null && !ignoreRange) {
                rangeRequestCount.incrementAndGet()
                val start = rangeHeader.substringAfter("bytes=").substringBefore("-").toIntOrNull() ?: 0
                val from = start.coerceIn(0, payload.size)
                val body = payload.copyOfRange(from, payload.size)
                val contentRange = "Content-Range: bytes " + from + "-" + (payload.size - 1) + "/" + payload.size
                writeHead(out, 206, body.size, contentRange, "Accept-Ranges: bytes")
                out.write(body)
            } else {
                writeHead(out, 200, payload.size, "Accept-Ranges: bytes", null)
                out.write(payload)
            }
            out.flush()
        }
    }

    private fun writeHead(
        out: BufferedOutputStream,
        code: Int,
        length: Int,
        extra1: String?,
        extra2: String?,
    ) {
        val reason = when (code) {
            200 -> "OK"
            206 -> "Partial Content"
            404 -> "Not Found"
            503 -> "Service Unavailable"
            else -> "Status"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        sb.append("Content-Length: ").append(length).append("\r\n")
        if (extra1 != null) sb.append(extra1).append("\r\n")
        if (extra2 != null) sb.append(extra2).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }
}
