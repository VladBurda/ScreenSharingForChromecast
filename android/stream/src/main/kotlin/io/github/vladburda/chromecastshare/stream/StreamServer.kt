package io.github.vladburda.chromecastshare.stream

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * A small HTTP server that hands the stream to the TV box.
 *
 * The screen is visible to whoever can read the stream, so the URL contains a secret that is
 * new for every session and only goes to the chosen box.
 */
class StreamServer(private val bind: InetAddress, private val file: (String) -> ByteArray?) {
    private val token = ByteArray(16).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }
    private val listener = ServerSocket(0, 50, bind)
    private val connections: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())

    fun url(name: String) = "http://${hostInUrl(bind)}:${listener.localPort}/$token/$name"

    fun start() {
        thread(name = "hls-server", isDaemon = true) {
            while (!listener.isClosed) {
                val socket = try {
                    listener.accept()
                } catch (_: IOException) {
                    continue
                }
                if (connections.size >= MAX_CONNECTIONS) {
                    socket.close()
                    continue
                }
                connections += socket
                thread(name = "hls-connection", isDaemon = true) { serve(socket) }
            }
        }
    }

    fun stop() {
        listener.close()
        connections.forEach(Socket::close)
    }

    private fun serve(socket: Socket) {
        try {
            socket.use {
                if (listener.isClosed) return
                it.soTimeout = 30_000
                it.tcpNoDelay = true
                val input = it.getInputStream().buffered()
                val output = BufferedOutputStream(it.getOutputStream(), 64 * 1024)
                while (true) {
                    val request = readLine(input) ?: return
                    var close = false
                    var headers = 0
                    while (true) {
                        val header = readLine(input) ?: return
                        if (header.isEmpty()) break
                        if (++headers > MAX_HEADERS) return
                        if (header.replace(" ", "").equals("connection:close", ignoreCase = true)) {
                            close = true
                        }
                    }
                    output.write(respond(request))
                    output.flush()
                    if (close) return
                }
            }
        } catch (_: IOException) {
            // The box drops connections all the time; nothing to report.
        } finally {
            connections -= socket
        }
    }

    private fun respond(request: String): ByteArray {
        val method = request.substringBefore(' ')
        if (method == "OPTIONS") {
            return head(
                "204 No Content",
                "Access-Control-Allow-Methods: GET, HEAD, OPTIONS",
                "Access-Control-Allow-Headers: *",
            )
        }
        if (method != "GET" && method != "HEAD") {
            return head("405 Method Not Allowed", "Content-Length: 0")
        }
        val path = request.substringAfter(' ').substringBefore(' ').substringBefore('?')
        val name = path.removePrefix("/$token/")
        val body = if (name != path) file(name) else null
        if (body == null) return head("404 Not Found", "Content-Length: 0")
        val head = head(
            "200 OK",
            "Content-Type: ${CONTENT_TYPES[name.substringAfterLast('.')]}",
            "Content-Length: ${body.size}",
            "Cache-Control: no-store",
        )
        return if (method == "HEAD") head else head + body
    }

    /** The Cast receiver is a web page and may read the stream only with the CORS header. */
    private fun head(status: String, vararg headers: String): ByteArray =
        (listOf("HTTP/1.1 $status", "Access-Control-Allow-Origin: *") + headers)
            .joinToString("\r\n", postfix = "\r\n\r\n")
            .toByteArray(Charsets.ISO_8859_1)

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            when {
                c < 0 -> return null
                c == '\n'.code -> return line.toString().trimEnd('\r')
                line.length >= MAX_LINE -> return null
                else -> line.append(c.toChar())
            }
        }
    }

    internal companion object {
        /** An IPv6 address needs brackets, and its zone means nothing to the TV box. */
        fun hostInUrl(address: InetAddress): String {
            val text = checkNotNull(address.hostAddress).substringBefore('%')
            return if (address is Inet6Address) "[$text]" else text
        }

        private const val MAX_CONNECTIONS = 32
        private const val MAX_HEADERS = 100
        private const val MAX_LINE = 8192
        private val CONTENT_TYPES = mapOf(
            "m3u8" to "application/x-mpegURL",
            "mp4" to "video/mp4",
            "m4s" to "video/iso.segment",
        )
    }
}
