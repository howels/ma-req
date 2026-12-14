// SPDX-License-Identifier: GPL-3.0-or-later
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
 * WebSocket client for the Music Assistant Sendspin route on the API host.
 *
 * After the proxy `auth` message, the phone sends `client/init` and completes
 * the Noise_KKpsk2 handshake. Application JSON and source audio then travel as
 * Noise transport ciphertexts. A post-pairing re-handshake swaps keys in band
 * without closing the WebSocket.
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
        credentials: SendspinCredentials,
        clientName: String,
        sourceName: String,
        sampleRate: Int,
        liveInputUri: String,
        deviceInfo: SendspinDeviceInfo? = null,
        onPaired: (SendspinCredentials) -> Unit,
    ): SendspinLink {
        require(token.isNotBlank()) { "Connect to Music Assistant before using the Sendspin source." }
        requireSendspinSampleRate(sampleRate)
        val holder = CredentialHolder(credentials, onPaired)
        val socket = SocketTransport(http, holder)
        transport = socket
        try {
            socket.connect(endpoint, token)
        } catch (e: Exception) {
            close()
            throw e
        }
        val nowUs = { System.nanoTime() / 1_000 }
        val session = SendspinSourceSession(
            clientId = credentials.identity.clientId,
            clientName = clientName,
            sourceName = sourceName,
            sampleRate = sampleRate,
            deviceInfo = deviceInfo,
            nowUs = nowUs,
        )
        session.pairingListener = SendspinPairingListener { serverId, longTermPsk ->
            holder.persistPairing(serverId, longTermPsk)
        }
        socket.onMatchedCategory = { session.onTransportHandshake(it) }
        return SendspinLink(socket, session, liveInputUri, nowUs)
    }

    fun close() {
        transport?.close()
        transport = null
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }
}

internal class CredentialHolder(
    initial: SendspinCredentials,
    private val onPaired: (SendspinCredentials) -> Unit,
) {
    @Volatile
    var credentials: SendspinCredentials = initial
        private set

    fun persistPairing(serverId: String, longTermPsk: ByteArray) {
        credentials = credentials.withPairingRecord(serverId, longTermPsk)
        onPaired(credentials)
    }
}

private class SocketTransport(
    private val http: OkHttpClient,
    private val holder: CredentialHolder,
) : SendspinTransport {
    private val incoming = LinkedBlockingDeque<Wire>()
    private val pending = ArrayDeque<SendspinInbound>()
    private val closed = AtomicBoolean(false)
    private var socket: WebSocket? = null
    private var noise: SendspinNoiseTransport? = null
    private var handshakeHash: ByteArray? = null
    private var serverId: String? = null
    private var initSent = false
    var onMatchedCategory: ((PskCategory) -> Unit)? = null

    suspend fun connect(endpoint: ServerEndpoint, token: String) {
        val routes = preferredSendspinRoutes(endpoint.secure)
        var lastError: Exception? = null
        for (route in routes) {
            try {
                connectRoute(endpoint, token, route)
                return
            } catch (e: Exception) {
                lastError = e
                closeQuietly()
            }
        }
        throw lastError ?: SendspinException("Could not open a Sendspin connection.")
    }

    private suspend fun connectRoute(
        endpoint: ServerEndpoint,
        token: String,
        route: SendspinRoute,
    ) {
        val opened = CompletableDeferred<Unit>()
        val request = Request.Builder()
            .url(sendspinWebSocketUrl(endpoint.host, endpoint.port, endpoint.secure, route))
            .build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!opened.isCompleted) opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                incoming.offer(Wire.Text(text))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                incoming.offer(Wire.Bytes(bytes.toByteArray()))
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
        if (route == SendspinRoute.WebserverProxy) {
            require(token.isNotBlank()) { "Connect to Music Assistant before using the Sendspin source." }
            val auth = JSONObject().put("type", "auth").put("token", token).toString()
            val sent = withContext(Dispatchers.IO) { webSocket.send(auth) }
            if (!sent) throw SendspinException("Could not send the Sendspin session token.")
            authorise()
        }
        // Native port: Sendspin begins with client/init; no MA auth frame.
    }

    private fun closeQuietly() {
        socket?.cancel()
        socket = null
        incoming.clear()
        pending.clear()
        noise = null
        handshakeHash = null
        serverId = null
        initSent = false
        closed.set(false)
    }

    override suspend fun send(outgoing: SendspinOutgoing) {
        val webSocket = socket ?: throw SendspinException("Sendspin connection closed.")
        when (outgoing) {
            is SendspinOutgoing.Text -> {
                val type = JSONObject(outgoing.json).optString("type")
                if (type == "client/init" && !initSent) {
                    completeNoise(webSocket, outgoing.json)
                    return
                }
                val transport = noise
                    ?: throw SendspinException("Sendspin Noise handshake is not finished.")
                val frame = transport.encrypt(binaryJsonFrame(outgoing.json))
                val sent = withContext(Dispatchers.IO) { webSocket.send(ByteString.of(*frame)) }
                if (!sent) throw SendspinException("Could not send the Sendspin message.")
            }
            is SendspinOutgoing.Binary -> {
                val transport = noise
                    ?: throw SendspinException("Sendspin Noise handshake is not finished.")
                val frame = transport.encrypt(outgoing.frame)
                val sent = withContext(Dispatchers.IO) { webSocket.send(ByteString.of(*frame)) }
                if (!sent) throw SendspinException("Could not send Sendspin audio.")
            }
        }
    }

    override suspend fun receive(timeoutMs: Long): SendspinInbound {
        if (pending.isNotEmpty()) return pending.removeFirst()
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val leftMs = (deadline - System.nanoTime()) / 1_000_000L
            if (leftMs <= 0) throw SendspinException("Sendspin server did not answer in time.")
            val message = when (val wire = poll(leftMs)) {
                is Wire.Text -> {
                    if (noise != null) {
                        throw SendspinException("Sendspin sent a cleartext frame after the Noise handshake.")
                    }
                    parseSendspinMessage(wire.text)
                }
                is Wire.Bytes -> decryptInbound(wire.bytes)
                is Wire.Failed -> throw SendspinException(wire.error.message ?: "Sendspin connection failed.")
            }
            if (message is NoiseHandshake) {
                completeRehandshake(message)
                continue
            }
            return message
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        socket?.cancel()
        socket = null
        incoming.offer(Wire.Failed(IOException("Sendspin connection closed.")))
    }

    private suspend fun completeNoise(webSocket: WebSocket, clientInitJson: String) {
        val clientInitBytes = clientInitJson.toByteArray(Charsets.UTF_8)
        val sentInit = withContext(Dispatchers.IO) { webSocket.send(clientInitJson) }
        if (!sentInit) throw SendspinException("Could not send client/init.")
        initSent = true
        val deadline = System.nanoTime() + 30_000L * 1_000_000L
        var serverInitText: String? = null
        var handshakeData: String? = null
        while (serverInitText == null || handshakeData == null) {
            val leftMs = (deadline - System.nanoTime()) / 1_000_000L
            if (leftMs <= 0) throw SendspinException("Sendspin Noise handshake did not finish.")
            when (val wire = poll(leftMs)) {
                is Wire.Failed -> throw SendspinException(wire.error.message ?: "Sendspin connection failed.")
                is Wire.Bytes -> throw SendspinException("Sendspin sent a binary frame during the Noise handshake.")
                is Wire.Text -> when (val message = parseSendspinMessage(wire.text)) {
                    is ServerInit -> {
                        if (serverInitText != null) {
                            throw SendspinException("Sendspin sent a second server/init.")
                        }
                        serverInitText = wire.text
                        serverId = message.serverId
                        pending.addLast(message)
                    }
                    is NoiseHandshake -> {
                        if (handshakeData != null) {
                            throw SendspinException("Sendspin sent a second Noise handshake message.")
                        }
                        handshakeData = message.data
                    }
                    is ServerError -> {
                        val reason = message.reason.ifBlank { "unknown" }
                        throw SendspinException("Sendspin refused the connection ($reason).")
                    }
                    else -> throw SendspinException("Unexpected Sendspin message during the Noise handshake.")
                }
            }
        }
        val serverInit = parseSendspinMessage(serverInitText) as ServerInit
        if (serverInit.version != 1) {
            throw SendspinException(
                "Sendspin server speaks message format ${serverInit.version}. This client speaks version 1.",
            )
        }
        val prologue = clientInitBytes + serverInitText.toByteArray(Charsets.UTF_8)
        val result = SendspinNoiseHandshake(
            identity = holder.credentials.identity,
            serverId = serverInit.serverId,
            prologue = prologue,
            credentials = holder.credentials,
            allowSentinelFallback = true,
        ).respond(decodeBytes(handshakeData))
        val reply = result.handshakeJson()
        val sentReply = withContext(Dispatchers.IO) { webSocket.send(reply) }
        if (!sentReply) throw SendspinException("Could not send the Noise handshake reply.")
        applyHandshake(result)
    }

    private suspend fun completeRehandshake(message: NoiseHandshake) {
        val webSocket = socket ?: throw SendspinException("Sendspin connection closed.")
        val current = noise ?: throw SendspinException("Sendspin Noise handshake is not finished.")
        val previousHash = handshakeHash
            ?: throw SendspinException("Sendspin re-handshake has no prior handshake hash.")
        val sid = serverId
            ?: throw SendspinException("Sendspin re-handshake has no server_id.")
        val result = SendspinNoiseHandshake(
            identity = holder.credentials.identity,
            serverId = sid,
            prologue = previousHash,
            credentials = holder.credentials,
            allowSentinelFallback = false,
        ).respond(decodeBytes(message.data))
        val frame = current.encrypt(binaryJsonFrame(result.handshakeJson()))
        val sent = withContext(Dispatchers.IO) { webSocket.send(ByteString.of(*frame)) }
        if (!sent) throw SendspinException("Could not send the Sendspin re-handshake reply.")
        applyHandshake(result)
    }

    private fun applyHandshake(result: NoiseHandshakeResult) {
        noise = result.transport
        handshakeHash = result.handshakeHash
        onMatchedCategory?.invoke(result.matchedCategory)
    }

    private fun decryptInbound(ciphertext: ByteArray): SendspinInbound {
        val transport = noise
            ?: throw SendspinException("Sendspin Noise handshake is not finished.")
        val plaintext = transport.decrypt(ciphertext)
        if (plaintext.isEmpty()) {
            throw SendspinException("Sendspin Noise transport plaintext was empty.")
        }
        val type = plaintext[0].toInt() and 0xff
        val body = plaintext.copyOfRange(1, plaintext.size)
        return when (type) {
            JSON_BINARY_TYPE -> parseSendspinMessage(body.toString(Charsets.UTF_8))
            else -> Ignored("binary/$type")
        }
    }

    private suspend fun authorise() {
        val deadline = System.nanoTime() + 10_000L * 1_000_000L
        while (true) {
            val leftMs = (deadline - System.nanoTime()) / 1_000_000L
            if (leftMs <= 0) throw SendspinException("Sendspin server did not answer the session token.")
            when (val wire = poll(leftMs)) {
                is Wire.Bytes -> throw SendspinException("Sendspin sent binary before the session token was accepted.")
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
                    is NoiseHandshake -> {
                        incoming.addFirst(wire)
                        return
                    }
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
    data class Bytes(val bytes: ByteArray) : Wire() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Bytes) return false
            return bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = bytes.contentHashCode()
    }
    data class Failed(val error: Throwable) : Wire()
}
