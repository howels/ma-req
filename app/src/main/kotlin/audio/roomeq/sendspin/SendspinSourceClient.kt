package audio.roomeq.sendspin

import audio.roomeq.measure.ServerEndpoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * WebSocket client for the Music Assistant Sendspin route
 * `ws(s)://<host>:<api-port>/sendspin`.
 *
 * The phone is a source client. It sends the session token, then `client/init`.
 * The next server message is the Noise handshake. This build does not complete
 * that handshake, so [SendspinTransport.send] refuses every later frame instead
 * of writing cleartext application messages or unencrypted audio.
 */
class SendspinSourceClient {
    private val http = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private var transport: SocketTransport? = null

    suspend fun open(
        endpoint: ServerEndpoint,
        token: String,
        clientId: String,
        clientName: String,
        sourceName: String,
        sampleRate: Int,
        liveInputUri: String,
    ): SendspinLink {
        require(token.isNotBlank()) { "Connect to Music Assistant before using the Sendspin source." }
        requireSendspinSampleRate(sampleRate)
        val socket = SocketTransport(http)
        transport = socket
        try {
            socket.connect(endpoint, token)
        } catch (e: Exception) {
            close()
            throw e
        }
        val nowUs = { System.nanoTime() / 1_000 }
        val session = SendspinSourceSession(
            clientId = clientId,
            clientName = clientName,
            sourceName = sourceName,
            sampleRate = sampleRate,
            nowUs = nowUs,
        )
        return SendspinLink(socket, session, liveInputUri, nowUs)
    }

    fun close() {
        transport?.close()
        transport = null
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }
}

private class SocketTransport(
    private val http: OkHttpClient,
) : SendspinTransport {
    private val incoming = LinkedBlockingDeque<Wire>()
    private val closed = AtomicBoolean(false)
    private var socket: WebSocket? = null
    private var initSent = false

    suspend fun connect(endpoint: ServerEndpoint, token: String) {
        val opened = CompletableDeferred<Unit>()
        val request = Request.Builder()
            .url(sendspinWebSocketUrl(endpoint.host, endpoint.port, endpoint.secure))
            .build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!opened.isCompleted) opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                incoming.offer(Wire.Text(text))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                incoming.offer(Wire.Bytes)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!opened.isCompleted) opened.completeExceptionally(t)
                incoming.offer(Wire.Failed(t))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                incoming.offer(Wire.Failed(IOException("Sendspin connection closed ($code)")))
            }
        }
        val webSocket = http.newWebSocket(request, listener)
        socket = webSocket
        withTimeout(10_000) { opened.await() }
        val auth = JSONObject().put("type", "auth").put("token", token).toString()
        val sent = withContext(Dispatchers.IO) { webSocket.send(auth) }
        if (!sent) throw SendspinException("Could not send the Sendspin session token.")
        authorise()
    }

    override suspend fun send(outgoing: SendspinOutgoing) {
        val webSocket = socket ?: throw SendspinException("Sendspin connection closed.")
        when (outgoing) {
            is SendspinOutgoing.Text -> {
                val type = JSONObject(outgoing.json).optString("type")
                if (type == "client/init" && !initSent) {
                    initSent = true
                    val sent = withContext(Dispatchers.IO) { webSocket.send(outgoing.json) }
                    if (!sent) throw SendspinException("Could not send client/init.")
                    return
                }
                throw SendspinException(SendspinStatus.NOISE)
            }
            is SendspinOutgoing.Binary -> throw SendspinException(SendspinStatus.NOISE)
        }
    }

    override suspend fun receive(timeoutMs: Long): SendspinInbound {
        return when (val wire = poll(timeoutMs)) {
            is Wire.Text -> parseSendspinMessage(wire.text)
            is Wire.Bytes -> EncryptedFrame
            is Wire.Failed -> throw SendspinException(wire.error.message ?: "Sendspin connection failed.")
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        socket?.cancel()
        socket = null
        incoming.offer(Wire.Failed(IOException("Sendspin connection closed.")))
    }

    private suspend fun authorise() {
        val deadline = System.nanoTime() + 10_000L * 1_000_000L
        while (true) {
            val leftMs = (deadline - System.nanoTime()) / 1_000_000L
            if (leftMs <= 0) throw SendspinException("Sendspin server did not answer the session token.")
            when (val wire = poll(leftMs)) {
                is Wire.Bytes -> throw SendspinException(SendspinStatus.NOISE)
                is Wire.Failed -> throw SendspinException(wire.error.message ?: "Sendspin connection failed.")
                is Wire.Text -> when (val message = parseSendspinMessage(wire.text)) {
                    is AuthOk -> return
                    is AuthRejected -> {
                        throw SendspinException(
                            message.detail.ifBlank { "Music Assistant rejected the Sendspin connection token." },
                        )
                    }
                    is ServerError -> {
                        val reason = message.reason.ifBlank { "unknown" }
                        throw SendspinException("Sendspin refused the connection ($reason).")
                    }
                    is ServerInit -> {
                        incoming.addFirst(wire)
                        return
                    }
                    is NoiseHandshake -> throw SendspinException(SendspinStatus.NOISE)
                    else -> throw SendspinException("Sendspin proxy rejected the session token.")
                }
            }
        }
    }

    private suspend fun poll(timeoutMs: Long): Wire {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            coroutineContext.ensureActive()
            if (closed.get()) throw SendspinException("Sendspin connection closed.")
            val leftMs = (deadline - System.nanoTime()) / 1_000_000L
            if (leftMs <= 0) throw SendspinException("Sendspin server did not answer in time.")
            val wire = withContext(Dispatchers.IO) {
                incoming.poll(minOf(leftMs, 200), TimeUnit.MILLISECONDS)
            }
            if (wire != null) return wire
        }
    }
}

private sealed class Wire {
    data class Text(val text: String) : Wire()
    data object Bytes : Wire()
    data class Failed(val error: Throwable) : Wire()
}
