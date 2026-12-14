// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import audio.roomeq.measure.ServerEndpoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Minimal Music Assistant command WebSocket for headless Sendspin lab use. */
class MassApiClient {
    private val http = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val ids = AtomicInteger()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val partials = ConcurrentHashMap<String, JSONArray>()
    private val socketRef = AtomicReference<WebSocket?>(null)

    suspend fun connect(endpoint: ServerEndpoint, token: String) {
        close()
        val opened = CompletableDeferred<Unit>()
        val scheme = if (endpoint.secure) "wss" else "ws"
        val request = Request.Builder()
            .url("$scheme://${endpoint.host}:${endpoint.port}/ws")
            .build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!opened.isCompleted) opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                onText(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!opened.isCompleted) opened.completeExceptionally(t)
                failAll(t)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                failAll(IllegalStateException("Music Assistant closed ($code)"))
            }
        }
        val socket = http.newWebSocket(request, listener)
        socketRef.set(socket)
        withTimeout(15_000) { opened.await() }
        withTimeout(15_000) {
            // Server info arrives before auth; drain until auth succeeds.
            command("auth", JSONObject().put("token", token), timeoutMs = 30_000)
        }
    }

    suspend fun me(): JSONObject {
        val result = command("auth/me").opt("result")
        return result as? JSONObject ?: JSONObject()
    }

    suspend fun sendspinInstanceId(): String {
        val id = parseSendspinInstanceId(command("config/providers").opt("result"))
        return id ?: throw IllegalStateException(SendspinStatus.NO_PROVIDER)
    }

    suspend fun playersRaw(): JSONArray {
        val result = command("players/all").opt("result")
        return when (result) {
            is JSONArray -> result
            else -> JSONArray()
        }
    }

    suspend fun findPlayer(playerId: String): JSONObject? {
        val players = playersRaw()
        for (i in 0 until players.length()) {
            val item = players.optJSONObject(i) ?: continue
            if (item.optString("player_id") == playerId) return item
        }
        return null
    }

    suspend fun awaitPlayer(playerId: String, timeoutMs: Long = 60_000): JSONObject {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            findPlayer(playerId)?.let { return it }
            if (System.nanoTime() >= deadline) {
                throw IllegalStateException(
                    "Music Assistant did not list Sendspin client $playerId in time.",
                )
            }
            kotlinx.coroutines.delay(1_000)
        }
    }

    suspend fun pairSendspinSource(playerId: String, pairingToken: String, timeoutMs: Long = 120_000) {
        require(pairingToken.isNotBlank())
        var step = command(
            "config/players/setup",
            JSONObject().put("player_id", playerId),
            timeoutMs = timeoutMs,
        ).optJSONObject("result") ?: throw IllegalStateException("No setup step")
        if (setupDone(step)) return
        var flowId = step.optString("flow_id")
        if (flowId.isBlank()) throw IllegalStateException("Setup step had no flow_id")
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        var forms = 0
        while (true) {
            if (System.nanoTime() >= deadline) throw IllegalStateException("Setup timed out")
            when (step.optString("type")) {
                "finish", "create_entry" -> return
                "abort" -> {
                    val reason = step.optString("reason")
                    if (reason == "already_paired" || reason == "already_configured") return
                    throw IllegalStateException("Setup aborted ($reason)")
                }
                "progress" -> {
                    kotlinx.coroutines.delay(500)
                    step = command(
                        "config/flows/get",
                        JSONObject().put("flow_id", flowId),
                        timeoutMs = timeoutMs,
                    ).optJSONObject("result") ?: throw IllegalStateException("Empty progress")
                }
                "form" -> {
                    if (++forms > 20) throw IllegalStateException("Too many setup forms")
                    val values = JSONObject()
                    val schema = step.optJSONArray("data_schema") ?: JSONArray()
                    for (i in 0 until schema.length()) {
                        val entry = schema.optJSONObject(i) ?: continue
                        when (entry.optString("key")) {
                            "connect_method" -> values.put("connect_method", "pair")
                            "source_input_action" -> values.put("source_input_action", "pair")
                            "pairing_token" -> values.put("pairing_token", pairingToken.trim())
                        }
                    }
                    if (!values.has("pairing_token")) {
                        values.put("pairing_token", pairingToken.trim())
                    }
                    step = command(
                        "config/flows/submit",
                        JSONObject().put("flow_id", flowId).put("values", values),
                        timeoutMs = timeoutMs,
                    ).optJSONObject("result") ?: throw IllegalStateException("Empty submit")
                    val next = step.optString("flow_id")
                    if (next.isNotBlank()) flowId = next
                    if (setupDone(step)) return
                    val errors = step.optJSONObject("errors")
                    if (errors != null && errors.length() > 0) {
                        throw IllegalStateException("Pairing failed ($errors)")
                    }
                }
                else -> throw IllegalStateException("Unexpected setup step ${step.optString("type")}")
            }
        }
    }

    suspend fun playMedia(queueId: String, mediaUri: String) {
        command(
            "player_queues/play_media",
            JSONObject()
                .put("queue_id", queueId)
                .put("media", mediaUri)
                .put("option", "replace"),
            timeoutMs = 30_000,
        )
    }

    suspend fun selectSource(playerId: String, source: String) {
        command(
            "players/cmd/select_source",
            JSONObject().put("player_id", playerId).put("source", source),
            timeoutMs = 30_000,
        )
    }

    suspend fun stop(playerId: String) {
        runCatching {
            command("players/cmd/stop", JSONObject().put("player_id", playerId))
        }
    }

    fun close() {
        socketRef.getAndSet(null)?.cancel()
        failAll(IllegalStateException("closed"))
        pending.clear()
        partials.clear()
    }

    private fun setupDone(step: JSONObject): Boolean {
        val type = step.optString("type")
        if (type == "finish" || type == "create_entry") return true
        val reason = step.optString("reason")
        return type == "abort" && (reason == "already_paired" || reason == "already_configured")
    }

    private suspend fun command(
        name: String,
        args: JSONObject? = null,
        timeoutMs: Long = 30_000,
    ): JSONObject {
        val socket = socketRef.get() ?: throw IllegalStateException("Not connected")
        val id = ids.incrementAndGet().toString()
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        val body = JSONObject().put("message_id", id).put("command", name)
        if (args != null) body.put("args", args)
        val sent = withContext(Dispatchers.IO) { socket.send(body.toString()) }
        if (!sent) {
            pending.remove(id)
            throw IllegalStateException("Could not send $name")
        }
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: Exception) {
            pending.remove(id)
            partials.remove(id)
            throw e
        }
    }

    private fun onText(text: String) {
        val obj = JSONObject(text)
        val id = if (obj.has("message_id") && !obj.isNull("message_id")) {
            obj.get("message_id").toString()
        } else {
            null
        }
        if (id == null) return
        if (obj.has("error_code")) {
            partials.remove(id)
            val code = obj.opt("error_code")?.toString().orEmpty()
            val detail = listOf("details", "message", "error_message", "error")
                .firstNotNullOfOrNull { key -> obj.optString(key).takeIf { it.isNotBlank() } }
                .orEmpty()
            val key = obj.optString("translation_key").takeIf { it.isNotBlank() }.orEmpty()
            val message = buildString {
                append(listOf(code, detail, key).filter { it.isNotBlank() }.joinToString(": "))
                if (isEmpty()) append("Music Assistant rejected the command")
                append(" | raw=").append(obj.toString())
            }
            pending.remove(id)?.completeExceptionally(IllegalStateException(message))
            return
        }
        val result = obj.opt("result")
        if (obj.optBoolean("partial") && result is JSONArray) {
            val accumulated = partials.getOrPut(id) { JSONArray() }
            for (i in 0 until result.length()) accumulated.put(result.get(i))
            return
        }
        val earlier = partials.remove(id)
        if (earlier != null && result is JSONArray) {
            for (i in 0 until result.length()) earlier.put(result.get(i))
            obj.put("result", earlier)
        }
        pending.remove(id)?.complete(obj)
    }

    private fun failAll(error: Throwable) {
        val waiting = pending.keys.toList()
        for (id in waiting) {
            pending.remove(id)?.completeExceptionally(error)
        }
    }
}
