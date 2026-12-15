// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.mass

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import audio.roomeq.measure.ServerEndpoint
import audio.roomeq.sendspin.SendspinStatus
import audio.roomeq.sendspin.parseSendspinInstanceId
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class MusicAssistantException(message: String) : Exception(message)

/**
 * Either a long-lived or session [token], or a Music Assistant account
 * [username] and [password]. The client prefers a non-blank token.
 */
data class MassCredentials(
    val token: String = "",
    val username: String = "",
    val password: String = "",
    val deviceName: String = "MA-REQ",
) {
    init {
        require(token.isNotEmpty() || (username.isNotEmpty() && password.isNotEmpty())) {
            "Enter a Music Assistant token, or a username and password"
        }
    }
}

data class PlayerSummary(
    val id: String,
    val name: String,
    val available: Boolean,
    val volume: Int?,
    val state: String,
)

/** One entry from `config/dsp_irs/list` / upload. */
data class DspIrSummary(
    val irId: String,
    val name: String,
    val sampleRate: Int,
    val channels: Int,
)

/** WebSocket client for the Music Assistant command API on port 8095. */
class MusicAssistantClient {
    private val http = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .followSslRedirects(false)
        .build()

    private val ids = AtomicInteger()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val partials = ConcurrentHashMap<String, JSONArray>()
    private val socketRef = AtomicReference<WebSocket?>(null)
    private val sessionMutex = Mutex()
    private val connectionGeneration = AtomicInteger()
    private var info = CompletableDeferred<JSONObject>()
    private var endpoint: ServerEndpoint? = null
    private var credentials: MassCredentials? = null
    private var sessionToken: String = ""
    @Volatile private var userClosed = true

    var serverVersion: String = ""
        private set

    /** Called on a background thread when a dropped socket is being opened again. */
    var onReconnect: (() -> Unit)? = null

    /**
     * Open the WebSocket and authenticate.
     * A non-blank [MassCredentials.token] uses `auth` directly.
     * Otherwise [MassCredentials.username] and [MassCredentials.password] call
     * `auth/login`, then `auth` with the returned session token.
     * Returns the token that authenticated the session (for encrypted storage).
     */
    suspend fun connect(endpoint: ServerEndpoint, credentials: MassCredentials): String {
        userClosed = false
        this.endpoint = endpoint
        this.credentials = credentials
        try {
            return openSession()
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException || !shouldReconnect(e)) throw e
        } catch (e: Exception) {
            if (!shouldReconnect(e)) throw e
        }
        onReconnect?.invoke()
        return openSession()
    }

    /**
     * Drop the socket after the phone changes network. The next command opens
     * it again and authenticates. In-flight commands fail and are retried.
     */
    fun dropConnection() {
        if (userClosed) return
        connectionGeneration.incrementAndGet()
        socketRef.getAndSet(null)?.cancel()
        failAll(IOException("Network changed"))
    }

    private suspend fun login(username: String, password: String, deviceName: String): String {
        val response = commandOnce(
            "auth/login",
            JSONObject()
                .put("username", username)
                .put("password", password)
                .put("device_name", deviceName)
                .put("provider_id", "builtin"),
        )
        val result = response.opt("result")
        if (result is JSONObject) {
            if (result.optBoolean("success", true).not() || result.has("error")) {
                val detail = result.optString("error")
                    .ifBlank { result.optString("message") }
                    .ifBlank { "Invalid username or password" }
                throw MusicAssistantException(detail)
            }
            val token = result.optString("access_token")
                .ifBlank { result.optString("token") }
            if (token.isNotBlank()) return token
        }
        if (result is String && result.isNotBlank()) return result
        throw MusicAssistantException("Music Assistant did not return a session token")
    }

    suspend fun players(): List<PlayerSummary> {
        val result = command("players/all").optJSONArray("result") ?: JSONArray()
        val players = ArrayList<PlayerSummary>()
        for (i in 0 until result.length()) {
            val item = result.optJSONObject(i) ?: continue
            if (item.optBoolean("private") || item.optBoolean("hide_in_ui")) continue
            val volume = if (item.isNull("volume_level")) null else item.optInt("volume_level")
            players += PlayerSummary(
                id = item.getString("player_id"),
                name = item.optString("name", item.getString("player_id")),
                available = item.optBoolean("available"),
                volume = volume,
                state = item.optString("playback_state"),
            )
        }
        return players.sortedWith(
            compareByDescending<PlayerSummary> { it.available }.thenBy { it.name.lowercase() },
        )
    }

    /**
     * Raw player object for [playerId], including private / hidden Sendspin
     * clients that [players] omits from the playback picker.
     */
    suspend fun findPlayer(playerId: String): JSONObject? {
        val result = command("players/all").optJSONArray("result") ?: JSONArray()
        return findPlayerObject(result, playerId)
    }

    suspend fun setVolume(playerId: String, level: Int) {
        command(
            "players/cmd/volume_set",
            JSONObject().put("player_id", playerId).put("volume_level", level),
        )
    }

    suspend fun powerOn(playerId: String) {
        command(
            "players/cmd/power",
            JSONObject().put("player_id", playerId).put("powered", true),
        )
    }

    suspend fun stop(playerId: String) {
        command("players/cmd/stop", JSONObject().put("player_id", playerId))
    }

    suspend fun playUrl(playerId: String, url: String) {
        command(
            "player_queues/play_media",
            JSONObject()
                .put("queue_id", playerId)
                .put("media", url)
                .put("option", "replace"),
        )
    }

    /**
     * Instance id of the Sendspin Source plugin (`sendspin_source` on MA 2.10.x).
     * A live input URI is `<instance-id>://audio_source/<client-id>`.
     * `play_media` selects that URI on the player instead of enqueueing it.
     */
    suspend fun sendspinInstanceId(): String {
        val id = parseSendspinInstanceId(command("config/providers").opt("result"))
        return id ?: throw MusicAssistantException(SendspinStatus.NO_PROVIDER)
    }

    /**
     * Wait until Music Assistant lists the Sendspin client [playerId]
     * (the phone's `client_id`). Returns the player object from `players/all`.
     */
    suspend fun awaitPlayer(playerId: String, timeoutMs: Long = 60_000): JSONObject {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val result = command("players/all").optJSONArray("result") ?: JSONArray()
            findPlayerObject(result, playerId)?.let { return it }
            if (System.nanoTime() >= deadline) {
                throw MusicAssistantException(
                    "Music Assistant did not list this phone as a Sendspin player in time.",
                )
            }
            delay(1_000)
        }
    }

    /**
     * Drive `config/players/setup` for a Sendspin source using the app's
     * pairing token. Uses the same authenticated API session as the rest of
     * the app, so the operator does not leave MA-REQ to paste the token.
     *
     * Requires a Music Assistant credential with player-config write scope
     * (a normal long-lived Profile token has it).
     */
    suspend fun pairSendspinSource(
        playerId: String,
        pairingToken: String,
        timeoutMs: Long = 90_000,
    ) {
        require(pairingToken.isNotBlank()) { "Pairing token is empty." }
        var step = command(
            "config/players/setup",
            JSONObject().put("player_id", playerId),
            timeoutMs = SETUP_COMMAND_TIMEOUT_MS,
        ).optJSONObject("result")
            ?: throw MusicAssistantException("Music Assistant returned no setup step.")
        setupFlowAbortReason(step)?.let { reason ->
            if (setupFlowAbortIsSettled(reason)) return
            throw MusicAssistantException("Sendspin setup aborted ($reason).")
        }
        if (setupFlowFinished(step)) return
        var flowId = step.optString("flow_id")
        if (flowId.isBlank()) {
            throw MusicAssistantException("Music Assistant setup step had no flow_id.")
        }
        // Progress waits on Noise pairing and can last many seconds; bound by
        // wall clock, not a small form-step count. Submit itself blocks until
        // pair_with_token finishes (MA NEXT_STEP_TIMEOUT is 120 s).
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        var formSteps = 0
        while (true) {
            if (System.nanoTime() >= deadline) {
                throw MusicAssistantException("Sendspin setup did not finish.")
            }
            when (step.optString("type")) {
                "finish", "create_entry" -> return
                "abort" -> {
                    val reason = setupFlowAbortReason(step) ?: "aborted"
                    if (setupFlowAbortIsSettled(reason)) return
                    throw MusicAssistantException("Sendspin setup aborted ($reason).")
                }
                "progress" -> {
                    delay(500)
                    step = command(
                        "config/flows/get",
                        JSONObject().put("flow_id", flowId),
                        timeoutMs = SETUP_COMMAND_TIMEOUT_MS,
                    ).optJSONObject("result")
                        ?: throw MusicAssistantException("Music Assistant setup progress was empty.")
                }
                "form" -> {
                    if (++formSteps > 20) {
                        throw MusicAssistantException("Sendspin setup did not finish.")
                    }
                    val values = valuesForSendspinSetupStep(step, pairingToken)
                    step = command(
                        "config/flows/submit",
                        JSONObject().put("flow_id", flowId).put("values", values),
                        timeoutMs = SETUP_COMMAND_TIMEOUT_MS,
                    ).optJSONObject("result")
                        ?: throw MusicAssistantException("Music Assistant setup submit returned no step.")
                    val nextFlow = step.optString("flow_id")
                    if (nextFlow.isNotBlank()) flowId = nextFlow
                    setupFlowAbortReason(step)?.let { reason ->
                        if (setupFlowAbortIsSettled(reason)) return
                        throw MusicAssistantException("Sendspin setup aborted ($reason).")
                    }
                    if (setupFlowFinished(step)) return
                    val errors = step.optJSONObject("errors")
                    if (errors != null && errors.length() > 0) {
                        val base = errors.optString("base").ifBlank {
                            errors.optString("pairing_token")
                        }.trim()
                        val detail = when {
                            base.isBlank() -> "check the pairing token and try again"
                            base.length > 120 || base.contains("SP:", ignoreCase = false) ->
                                "check the pairing token and try again"
                            else -> base
                        }
                        throw MusicAssistantException("Sendspin pairing failed ($detail).")
                    }
                }
                else -> throw MusicAssistantException(
                    "Unexpected Sendspin setup step (${step.optString("type")}).",
                )
            }
        }
    }

    suspend fun dspConfig(playerId: String): JSONObject {
        val result = command(
            "config/players/dsp/get",
            JSONObject().put("player_id", playerId),
        ).opt("result")
        if (result is JSONObject) return result
        throw MusicAssistantException("DSP config was not returned")
    }

    suspend fun saveDsp(playerId: String, config: JSONObject) {
        command(
            "config/players/dsp/save",
            JSONObject().put("player_id", playerId).put("config", config),
        )
    }

    /** Metadata for one impulse response in the server-wide DSP IR library. */
    suspend fun listDspIrs(): List<DspIrSummary> {
        val result = command("config/dsp_irs/list").opt("result")
        val array = result as? JSONArray ?: return emptyList()
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            DspIrSummary(
                irId = item.getString("ir_id"),
                name = item.optString("name"),
                sampleRate = item.optInt("sample_rate"),
                channels = item.optInt("channels"),
            )
        }
    }

    /**
     * Upload a WAV/FLAC impulse response. [dataBase64] is the raw file bytes.
     * Returns the stored metadata, including [DspIrSummary.irId] for DSP save.
     */
    suspend fun uploadDspIr(name: String, dataBase64: String): DspIrSummary {
        val result = command(
            "config/dsp_irs/upload",
            JSONObject().put("name", name).put("data", dataBase64),
        ).opt("result")
        if (result !is JSONObject) {
            throw MusicAssistantException("Impulse response upload returned no metadata")
        }
        return DspIrSummary(
            irId = result.getString("ir_id"),
            name = result.optString("name", name),
            sampleRate = result.optInt("sample_rate"),
            channels = result.optInt("channels"),
        )
    }

    suspend fun removeDspIr(irId: String) {
        command("config/dsp_irs/remove", JSONObject().put("ir_id", irId))
    }

    /**
     * True when the authenticated account may call `config/players/dsp/save`
     * (`config.players.write` or `*`). Uses `auth/me` and `auth/roles`.
     */
    suspend fun canWritePlayerConfig(): Boolean {
        val user = command("auth/me").optJSONObject("result")
        val roles = try {
            command("auth/roles").optJSONArray("result")
        } catch (_: Exception) {
            null
        }
        return canWritePlayerConfig(user, roles)
    }

    fun close() {
        userClosed = true
        endpoint = null
        credentials = null
        sessionToken = ""
        connectionGeneration.incrementAndGet()
        socketRef.getAndSet(null)?.close(1000, "closed")
        failAll(IOException("Connection closed"))
    }

    private suspend fun openSession(): String = sessionMutex.withLock {
        val live = socketRef.get()
        if (live != null) return@withLock sessionToken
        val target = endpoint ?: throw MusicAssistantException("Not connected")
        val auth = credentials ?: throw MusicAssistantException("Not connected")
        val generation = connectionGeneration.incrementAndGet()
        info = CompletableDeferred()
        val opened = CompletableDeferred<Unit>()
        val scheme = if (target.secure) "wss" else "ws"
        val request = Request.Builder().url("$scheme://${target.host}:${target.port}/ws").build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (connectionGeneration.get() != generation) return
                if (!opened.isCompleted) opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (connectionGeneration.get() != generation) return
                if (socketRef.get() !== webSocket) return
                onText(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (connectionGeneration.get() != generation) return
                socketRef.compareAndSet(webSocket, null)
                if (!opened.isCompleted) opened.completeExceptionally(t)
                failAll(t)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (connectionGeneration.get() != generation) return
                socketRef.compareAndSet(webSocket, null)
                failAll(IOException("Music Assistant connection closed ($code)"))
            }
        }
        val socket = http.newWebSocket(request, listener)
        socketRef.set(socket)
        try {
            withTimeout(10_000) { opened.await() }
            val greeting = withTimeout(10_000) { info.await() }
            serverVersion = greeting.optString("server_version")
            val token = when {
                auth.token.isNotEmpty() -> auth.token
                sessionToken.isNotEmpty() -> sessionToken
                else -> login(auth.username, auth.password, auth.deviceName)
            }
            commandOnce(
                "auth",
                JSONObject()
                    .put("token", token)
                    .put("device_name", auth.deviceName),
            )
            sessionToken = token
            token
        } catch (e: Exception) {
            connectionGeneration.incrementAndGet()
            socketRef.compareAndSet(socket, null)
            socket.cancel()
            throw e
        }
    }

    private suspend fun command(
        name: String,
        args: JSONObject = JSONObject(),
        timeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
    ): JSONObject {
        try {
            return commandOnce(name, args, timeoutMs)
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            if (!shouldReconnect(e)) throw e
        } catch (e: Exception) {
            if (!shouldReconnect(e)) throw e
        }
        onReconnect?.invoke()
        connectionGeneration.incrementAndGet()
        socketRef.getAndSet(null)?.cancel()
        return try {
            openSession()
            commandOnce(name, args, timeoutMs)
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            throw MusicAssistantException(reconnectFailed())
        } catch (e: Exception) {
            if (e is MusicAssistantException && !shouldReconnect(e)) throw e
            throw MusicAssistantException(reconnectFailed())
        }
    }

    private suspend fun commandOnce(
        name: String,
        args: JSONObject = JSONObject(),
        timeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
    ): JSONObject {
        if (socketRef.get() == null) {
            if (userClosed || endpoint == null) throw MusicAssistantException("Not connected")
            openSession()
        }
        val id = ids.incrementAndGet().toString()
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        val payload = JSONObject()
            .put("message_id", id)
            .put("command", name)
            .put("args", args)
        val socket = socketRef.get() ?: throw MusicAssistantException("Not connected")
        val sent = withContext(Dispatchers.IO) { socket.send(payload.toString()) }
        if (!sent) {
            pending.remove(id)
            throw MusicAssistantException("Could not send $name")
        }
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            throw e
        }
    }

    private fun shouldReconnect(error: Exception): Boolean {
        if (userClosed || endpoint == null || credentials == null) return false
        if (error is MusicAssistantException) {
            val message = error.message.orEmpty()
            return message == "Not connected" || message.startsWith("Could not send")
        }
        val message = error.message.orEmpty()
        return error is IOException ||
            error is TimeoutCancellationException ||
            message.contains("Software caused connection abort", ignoreCase = true) ||
            message.contains("Connection reset", ignoreCase = true) ||
            message.contains("Broken pipe", ignoreCase = true) ||
            message.contains("Network changed", ignoreCase = true) ||
            message.contains("Connection closed", ignoreCase = true)
    }

    private fun reconnectFailed(): String {
        return "The Music Assistant connection dropped when the phone changed Wi-Fi. The app tried to reconnect. Stay on Wi-Fi and measure again."
    }

    private fun onText(text: String) {
        val obj = try {
            JSONObject(text)
        } catch (_: Exception) {
            return
        }
        val id = if (obj.has("message_id") && !obj.isNull("message_id")) {
            obj.get("message_id").toString()
        } else {
            null
        }
        if (!info.isCompleted && (id == null || obj.has("schema_version") || obj.has("server_version"))) {
            info.complete(obj)
            if (id == null) return
        }
        if (id == null) return
        if (obj.has("error_code")) {
            partials.remove(id)
            pending.remove(id)?.completeExceptionally(MusicAssistantException(errorText(obj)))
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

    private fun errorText(obj: JSONObject): String {
        val code = obj.opt("error_code")?.toString().orEmpty()
        val detail = listOf("details", "message", "error_message")
            .firstNotNullOfOrNull { key -> obj.optString(key).takeIf { it.isNotBlank() } }
            .orEmpty()
        return listOf(code, detail).filter { it.isNotBlank() }.joinToString(": ")
            .ifBlank { "Music Assistant rejected the command" }
    }

    private fun failAll(error: Throwable) {
        if (!info.isCompleted) info.completeExceptionally(error)
        val waiting = pending.keys.toList()
        for (id in waiting) {
            pending.remove(id)?.completeExceptionally(error)
        }
    }

    private companion object {
        const val DEFAULT_COMMAND_TIMEOUT_MS = 30_000L
        /** Matches Music Assistant `NEXT_STEP_TIMEOUT` while pairing blocks on Noise. */
        const val SETUP_COMMAND_TIMEOUT_MS = 120_000L
    }
}
