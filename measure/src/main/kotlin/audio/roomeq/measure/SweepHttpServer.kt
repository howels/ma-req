// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Serves one FLAC body at [path], including HTTP Range requests.
 * Music Assistant probes the file with several connections at once, so each
 * accepted socket is handled on its own thread. Bind to every interface. The
 * path should be unguessable, because the socket has no further authentication.
 *
 * A Music Assistant-hosted file is played by URI and does not construct this
 * server. A Sendspin 1.0 source client, which sends the sweep to Music
 * Assistant instead of serving it here, lives in `audio.roomeq.sendspin`. That
 * path does not open this server.
 */
class SweepHttpServer(
    private val flac: ByteArray,
    requestedPort: Int = 0,
    bindAddress: InetAddress = InetAddress.getByName("0.0.0.0"),
    private val path: String = "/sweep.flac",
) {
    init {
        require(path.startsWith("/") && ".." !in path && path.length <= 128) {
            "Sweep path is not valid"
        }
        require(isFlac(flac)) {
            "Sweep HTTP body must be a FLAC stream (fLaC marker)"
        }
    }

    private val socket = ServerSocket(requestedPort, 50, bindAddress)

    val port: Int get() = socket.localPort

    @Volatile
    private var running = true
    private val ready = CountDownLatch(1)
    private val workers = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "sweep-http").apply { isDaemon = true }
    }
    private val thread = Thread(::serve, "sweep-http-accept").apply { isDaemon = true }

    fun start() {
        thread.start()
        if (!ready.await(2, TimeUnit.SECONDS)) {
            stop()
            throw IllegalStateException("Sweep HTTP server did not start")
        }
    }

    fun stop() {
        running = false
        ready.countDown()
        try {
            socket.close()
        } catch (_: Exception) {
        }
        workers.shutdownNow()
        thread.join(2_000)
    }

    private fun serve() {
        ready.countDown()
        while (running) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                if (!running || socket.isClosed) break
                continue
            }
            workers.execute {
                try {
                    client.soTimeout = 15_000
                    handle(client)
                } catch (_: Exception) {
                } finally {
                    try {
                        client.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun handle(client: Socket) {
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
        val request = try {
            readLimitedLine(reader)
        } catch (_: SocketTimeoutException) {
            return
        } ?: return
        val parts = request.split(" ")
        if (parts.size < 2) {
            writeStatus(client, 400, "Bad Request", ByteArray(0), emptyMap())
            return
        }
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        var range: String? = null
        var headerCount = 0
        var finishedHeaders = false
        while (headerCount < 40) {
            val line = readLimitedLine(reader) ?: break
            headerCount++
            if (line.isEmpty()) {
                finishedHeaders = true
                break
            }
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("Range", ignoreCase = true)) {
                range = line.substring(colon + 1).trim()
            }
        }
        if (!finishedHeaders) {
            writeStatus(client, 400, "Bad Request", ByteArray(0), emptyMap())
            return
        }
        if (path != this.path) {
            writeStatus(client, 404, "Not Found", ByteArray(0), emptyMap())
            return
        }
        if (method != "GET" && method != "HEAD") {
            writeStatus(client, 405, "Method Not Allowed", ByteArray(0), mapOf("Allow" to "GET, HEAD"))
            return
        }
        val span = parseRange(range, flac.size)
        if (range != null && span == null) {
            writeStatus(
                client,
                416,
                "Range Not Satisfiable",
                ByteArray(0),
                mapOf("Content-Range" to "bytes */${flac.size}"),
            )
            return
        }
        val start = span?.first ?: 0
        val end = span?.last ?: (flac.size - 1)
        val body = if (method == "HEAD") ByteArray(0) else flac.copyOfRange(start, end + 1)
        val headers = linkedMapOf(
            "Content-Type" to "audio/flac",
            "Accept-Ranges" to "bytes",
            "Content-Length" to (end - start + 1).toString(),
            "Connection" to "close",
            "Cache-Control" to "no-store",
        )
        if (span != null) {
            headers["Content-Range"] = "bytes $start-$end/${flac.size}"
            writeStatus(client, 206, "Partial Content", body, headers)
        } else {
            writeStatus(client, 200, "OK", body, headers)
        }
    }

    private fun writeStatus(
        client: Socket,
        code: Int,
        reason: String,
        body: ByteArray,
        headers: Map<String, String>,
    ) {
        val out = BufferedOutputStream(client.getOutputStream())
        val head = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            for ((name, value) in headers) {
                append(name)
                append(": ")
                append(value)
                append("\r\n")
            }
            if ("Content-Length" !in headers) {
                append("Content-Length: ${body.size}\r\n")
            }
            if (headers.keys.none { it.equals("Connection", ignoreCase = true) }) {
                append("Connection: close\r\n")
            }
            append("\r\n")
        }
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun readLimitedLine(reader: BufferedReader): String? {
        val line = reader.readLine() ?: return null
        if (line.length > 8_192) throw java.io.IOException("HTTP line is too long")
        return line
    }

    private fun parseRange(header: String?, length: Int): IntRange? {
        if (header == null) return null
        val spec = header.removePrefix("bytes=").trim()
        val dash = spec.indexOf('-')
        if (dash <= 0) return null
        val start = spec.substring(0, dash).toIntOrNull() ?: return null
        val endText = spec.substring(dash + 1).substringBefore(',')
        val end = if (endText.isEmpty()) length - 1 else endText.toIntOrNull() ?: return null
        if (start < 0 || start >= length || end < start) return null
        return start..minOf(end, length - 1)
    }
}
