package com.ahcrazy.video2.data.cast

import java.io.File
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * A tiny web server that offers ONE file to a Chromecast on the same Wi-Fi (with Range support so the TV can seek).
 * It serves only the exact path of that file under an unguessable token, and only while a cast is active.
 */
internal class LocalFileServer(private val file: File, private val contentType: String = "video/mp4") {
    private val token = java.util.UUID.randomUUID().toString().replace("-", "")
    private var server: ServerSocket? = null
    @Volatile private var running = false

    /** The address the TV should open, or null when the phone has no Wi-Fi/LAN address. */
    fun start(): String? {
        val host = lanAddress() ?: return null
        val socket = ServerSocket(0)
        server = socket
        running = true
        Thread({
            while (running) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                Thread({ handle(client) }, "cast-file-client").start()
            }
        }, "cast-file-server").start()
        return "http://$host:${socket.localPort}/$token/video.mp4"
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
    }

    private fun handle(client: Socket) {
        client.use { socket ->
            runCatching {
                socket.soTimeout = 30_000
                val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val request = reader.readLine() ?: return
                val parts = request.split(' ')
                val method = parts.getOrNull(0).orEmpty()
                val path = parts.getOrNull(1).orEmpty()
                var range: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
                }
                val out = socket.getOutputStream()
                if (!path.startsWith("/$token/") || (method != "GET" && method != "HEAD")) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return
                }
                val length = file.length()
                val bounds = parseRange(range, length)
                if (bounds == null && range != null) {
                    out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$length\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return
                }
                val from = bounds?.first ?: 0L
                val to = bounds?.second ?: (length - 1)
                val count = to - from + 1
                val head = StringBuilder()
                head.append(if (bounds != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                head.append("Content-Type: $contentType\r\nAccept-Ranges: bytes\r\nContent-Length: $count\r\n")
                if (bounds != null) head.append("Content-Range: bytes $from-$to/$length\r\n")
                head.append("Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n")
                out.write(head.toString().toByteArray())
                if (method == "HEAD") { out.flush(); return }
                RandomAccessFile(file, "r").use { input ->
                    input.seek(from)
                    val buffer = ByteArray(64 * 1024)
                    var left = count
                    while (left > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        left -= read
                    }
                }
                out.flush()
            }
        }
    }

    internal companion object {
        /** "bytes=100-199", "bytes=100-" or "bytes=-500"; null if there is no usable range. */
        fun parseRange(header: String?, length: Long): Pair<Long, Long>? {
            val spec = header?.trim()?.removePrefix("bytes=")?.takeIf { header.trim().startsWith("bytes=") } ?: return null
            val bits = spec.split('-')
            if (bits.size != 2 || length <= 0) return null
            val a = bits[0].trim().toLongOrNull()
            val b = bits[1].trim().toLongOrNull()
            return when {
                a == null && b != null -> if (b <= 0) null else (maxOf(0L, length - b) to length - 1)
                a != null && a < length -> {
                    val end = b?.coerceAtMost(length - 1) ?: (length - 1)
                    if (end >= a) a to end else null
                }
                else -> null
            }
        }

        private fun lanAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()
    }
}
