package com.vidwall.app.immich

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Tiny HTTP relay on 127.0.0.1 so the video preview can stream from Immich without downloading:
 * it adds the API key (so the key never appears in a URL) and handles self-signed certificates.
 * Each URL carries a random token, so other apps on the phone can't use it to reach the server.
 */
object StreamRelay {
    private const val TAG = "StreamRelay"
    private var server: ServerSocket? = null
    private val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private lateinit var app: Context

    @Synchronized
    fun url(ctx: Context, assetId: String): String {
        app = ctx.applicationContext
        val s = server ?: ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).also {
            server = it
            thread(name = "StreamRelay", isDaemon = true) { accept(it) }
        }
        return "http://127.0.0.1:${s.localPort}/$token/$assetId"
    }

    private fun accept(ss: ServerSocket) {
        while (!ss.isClosed) {
            val sock = runCatching { ss.accept() }.getOrNull() ?: continue
            thread(isDaemon = true) { runCatching { serve(sock) }.onFailure { Log.d(TAG, "relay: ${it.message}") }; runCatching { sock.close() } }
        }
    }

    private fun readLine(input: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
        }
        return sb.toString()
    }

    private fun serve(sock: Socket) {
        val input = BufferedInputStream(sock.getInputStream())
        val request = readLine(input)
        var range: String? = null
        while (true) {
            val h = readLine(input)
            if (h.isEmpty()) break
            if (h.startsWith("range:", ignoreCase = true)) range = h.substringAfter(':').trim()
        }
        val parts = request.split(' ')
        val path = parts.getOrNull(1).orEmpty().trim('/').split('/')
        val out = sock.getOutputStream()
        if (parts.firstOrNull() !in setOf("GET", "HEAD") || path.size != 2 || path[0] != token) {
            out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val api = ImmichApi(ImmichConfig.load(app))
        val c = try {
            api.open("GET", "/assets/${path[1]}/video/playback", headers = if (range != null) mapOf("Range" to range) else emptyMap(), readTimeoutMs = 60_000)
        } catch (e: ImmichError) {
            out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        try {
            val head = StringBuilder("HTTP/1.1 ${c.responseCode} ${c.responseMessage ?: "OK"}\r\n")
            for (k in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")) {
                c.getHeaderField(k)?.let { head.append("$k: $it\r\n") }
            }
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray())
            if (parts[0] == "GET") c.inputStream.use { it.copyTo(out, 64 * 1024) }
            out.flush()
        } finally { c.disconnect() }
    }
}
