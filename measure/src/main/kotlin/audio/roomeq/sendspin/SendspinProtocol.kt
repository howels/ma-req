package audio.roomeq.sendspin

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64

/**
 * Sendspin 1.0 messages for a client that implements only `source@v1`.
 *
 * The phone sends audio to Music Assistant. It does not advertise `player@v1`
 * and it does not accept a server-to-client audio stream.
 *
 * Cleartext handshake messages are WebSocket text frames. After the Noise
 * handshake, the same JSON travels as binary message type 0 inside the Noise
 * transport, and source audio travels as binary message type 12. This build
 * builds those payloads and does not encrypt them.
 */
class SendspinException(message: String) : Exception(message)

object SendspinStatus {
    const val INACTIVE =
        "Sendspin source is inactive until Music Assistant pairs this phone and allows its audio input."
    const val NOISE =
        "Sendspin source is inactive. Music Assistant requires the Noise handshake before it will allow the audio input, and this build stops before that handshake."
    const val WAITING =
        "Sendspin source is waiting for Music Assistant to start the live input."
    const val NO_PLAYBACK =
        "Sendspin source is paired, but playback is not active on this connection."
    const val STREAMING = "Streaming the sweep to Music Assistant."
    const val NO_PROVIDER =
        "Music Assistant has no Sendspin provider, so the live input cannot be selected."
    const val NOT_STARTED =
        "Music Assistant did not start the Sendspin live input. Pair this phone and allow its audio input, then measure again."
    const val FILE_UNAVAILABLE =
        "A Music Assistant-hosted sweep file is not available in this build."
}

/** Rates a Sendspin server must accept for PCM. */
val SENDSPIN_SAMPLE_RATES = setOf(16_000, 44_100, 48_000)

private val CLIENT_ID = Regex("[A-Za-z0-9_-]{43}")

fun requireSendspinSampleRate(sampleRate: Int) {
    require(sampleRate in SENDSPIN_SAMPLE_RATES) {
        "Sendspin accepts 16000, 44100, or 48000 Hz. This microphone is $sampleRate Hz."
    }
}

/**
 * 43-character base64url encoding of 32 random bytes, the shape of a Sendspin
 * static public key. It is not a Curve25519 public key. The Noise handshake
 * that would bind the id to a key pair is not implemented.
 */
fun newSendspinClientId(random: SecureRandom = SecureRandom()): String {
    val seed = ByteArray(32)
    random.nextBytes(seed)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(seed)
}

fun isSendspinClientId(value: String): Boolean = CLIENT_ID.matches(value)

/**
 * Music Assistant webserver route. The native Sendspin port is not used.
 * The first WebSocket text frame on this route is the proxy `auth` message,
 * then the Sendspin handshake.
 */
fun sendspinWebSocketUrl(host: String, port: Int, secure: Boolean): String {
    val scheme = if (secure) "wss" else "ws"
    return "$scheme://$host:$port/sendspin"
}

/**
 * URI `play_media` passes to `players.select_source`.
 * Music Assistant builds it with `create_uri(AUDIO_SOURCE, instance_id, client_id)`,
 * and `MediaType.AUDIO_SOURCE` serialises as `audio_source`.
 */
fun liveInputUri(instanceId: String, clientId: String): String {
    require(instanceId.isNotBlank() && "://" !in instanceId && '/' !in instanceId) {
        "Sendspin provider instance id is not valid"
    }
    require(isSendspinClientId(clientId)) { "Sendspin client id must be 43 base64url characters" }
    return "$instanceId://audio_source/$clientId"
}

/**
 * `config/providers` result: a list of provider objects, or a map keyed by
 * instance id. Prefer the instance whose id is `sendspin` when several match.
 */
fun parseSendspinInstanceId(result: Any?): String? {
    val items = providerObjects(result)
    val matches = items.filter { item ->
        item.optString("domain") == "sendspin" && item.optBoolean("enabled", true)
    }
    val chosen = matches.firstOrNull { it.optString("instance_id") == "sendspin" } ?: matches.firstOrNull()
    return chosen?.optString("instance_id")?.takeIf { it.isNotBlank() }
}

fun clientInit(clientId: String): JSONObject {
    require(isSendspinClientId(clientId)) { "Sendspin client id must be 43 base64url characters" }
    return envelope(
        "client/init",
        JSONObject()
            .put("client_id", clientId)
            .put("version", 1)
            .put("suite", "25519_ChaChaPoly_SHA256"),
    )
}

/** Source role only. Unpaired access stays off, so the server must pair the phone. */
fun clientHello(name: String): JSONObject {
    val payload = JSONObject()
        .put("name", limitUtf8(name, 64))
        .put("supported_roles", JSONArray().put("source@v1"))
        .put(
            "supported_pair_methods",
            JSONObject().put(
                "pairing_psk",
                JSONObject().put("locations", JSONArray().put("operator")),
            ),
        )
        .put("unpaired_access", JSONObject().put("enabled", false))
    return envelope("client/hello", payload)
}

/** Fixed input name from Setup. `set_name` is not offered. */
fun clientState(sourceName: String): JSONObject {
    val source = JSONObject()
        .put("signal", "present")
        .put("name", limitUtf8(sourceName, 64))
    return envelope(
        "client/state",
        JSONObject().put("available", true).put("source", source),
    )
}

fun clientTime(clientTransmittedUs: Long): JSONObject {
    return envelope("client/time", JSONObject().put("client_transmitted", clientTransmittedUs))
}

/** PCM, no `codec_header`. Samples are little-endian signed integers. */
fun clientStreamStart(sampleRate: Int, channels: Int = 2, bitDepth: Int = 16): JSONObject {
    requireSendspinSampleRate(sampleRate)
    require(channels == 2 && bitDepth == 16)
    val source = JSONObject()
        .put("codec", "pcm")
        .put("channels", channels)
        .put("sample_rate", sampleRate)
        .put("bit_depth", bitDepth)
    return envelope("client-stream/start", JSONObject().put("source", source))
}

fun clientStreamEnd(): JSONObject {
    return envelope("client-stream/end", JSONObject().put("roles", JSONArray().put("source")))
}

fun parseSendspinMessage(text: String): SendspinInbound {
    val obj = try {
        JSONObject(text)
    } catch (_: Exception) {
        throw SendspinException("Sendspin message was not valid JSON.")
    }
    val type = obj.optString("type")
    if (type.isEmpty()) throw SendspinException("Sendspin message has no type.")
    if (type == "auth_ok") return AuthOk
    if (type.startsWith("auth")) {
        val detail = obj.optString("message").ifBlank {
            obj.optJSONObject("payload")?.optString("message").orEmpty()
        }
        return AuthRejected(detail)
    }
    val payload = obj.opt("payload")
    if (payload !is JSONObject) return Ignored(type)
    return try {
        when (type) {
            "server/init" -> ServerInit(payload.optString("server_id"), payload.optInt("version", -1))
            "server/error" -> ServerError(payload.optString("reason"))
            "server/hello" -> parseHello(payload)
            "server/activate" -> parseActivate(payload)
            "server/time" -> ServerTime(
                clientTransmitted = payload.getLong("client_transmitted"),
                serverReceived = payload.getLong("server_received"),
                serverTransmitted = payload.getLong("server_transmitted"),
            )
            "server/command" -> parseCommand(payload)
            "noise/handshake" -> NoiseHandshake(payload.optString("data"))
            else -> Ignored(type)
        }
    } catch (e: SendspinException) {
        throw e
    } catch (_: Exception) {
        throw SendspinException("Sendspin $type message was not valid.")
    }
}

sealed class SendspinInbound

data object AuthOk : SendspinInbound()
data class AuthRejected(val detail: String) : SendspinInbound()
data class ServerInit(val serverId: String, val version: Int) : SendspinInbound()
data class ServerError(val reason: String) : SendspinInbound()
data class ServerHello(val supportsSource: Boolean, val codecs: List<String>) : SendspinInbound()

/** [activeRoles] is null when the field was omitted. The first activation treats that as empty. */
data class ServerActivate(
    val activities: List<String>,
    val activeRoles: List<String>?,
) : SendspinInbound()

data class ServerTime(
    val clientTransmitted: Long,
    val serverReceived: Long,
    val serverTransmitted: Long,
) : SendspinInbound()

data class SourceCommand(val command: String, val unsupportedFormat: Boolean) : SendspinInbound()
data class NoiseHandshake(val data: String) : SendspinInbound()

/** WebSocket binary frame. After the cleartext handshake those frames are Noise ciphertext. */
data object EncryptedFrame : SendspinInbound()
data class Ignored(val type: String) : SendspinInbound()

sealed class SendspinOutgoing {
    data class Text(val json: String) : SendspinOutgoing()
    class Binary(val frame: ByteArray) : SendspinOutgoing()
}

interface SendspinTransport {
    suspend fun send(outgoing: SendspinOutgoing)
    suspend fun receive(timeoutMs: Long): SendspinInbound
    fun close()
}

private fun envelope(type: String, payload: JSONObject): JSONObject {
    return JSONObject().put("type", type).put("payload", payload)
}

private fun parseHello(payload: JSONObject): ServerHello {
    val support = payload.optJSONObject("source@v1_support")
        ?: return ServerHello(supportsSource = false, codecs = emptyList())
    return ServerHello(supportsSource = true, codecs = jsonStrings(support.optJSONArray("supported_codecs")))
}

private fun parseActivate(payload: JSONObject): ServerActivate {
    val activities = payload.optJSONArray("activities")
        ?: throw SendspinException("Sendspin server/activate has no activities.")
    val roles = if (payload.has("active_roles") && !payload.isNull("active_roles")) {
        jsonStrings(payload.optJSONArray("active_roles"))
    } else {
        null
    }
    return ServerActivate(jsonStrings(activities), roles)
}

private fun parseCommand(payload: JSONObject): SendspinInbound {
    val source = payload.optJSONObject("source") ?: return Ignored("server/command")
    val command = source.optString("command")
    if (command.isEmpty()) return Ignored("server/command")
    return SourceCommand(command, source.optBoolean("unsupported_format", false))
}

private fun providerObjects(result: Any?): List<JSONObject> {
    return when (result) {
        is JSONArray -> jsonObjects(result)
        is JSONObject -> {
            val nested = result.optJSONArray("providers")
            if (nested != null) {
                jsonObjects(nested)
            } else {
                val keys = result.keys()
                val items = ArrayList<JSONObject>()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val item = result.optJSONObject(key) ?: continue
                    if (!item.has("instance_id")) item.put("instance_id", key)
                    items += item
                }
                items
            }
        }
        else -> emptyList()
    }
}

private fun jsonObjects(array: JSONArray): List<JSONObject> {
    val items = ArrayList<JSONObject>(array.length())
    for (i in 0 until array.length()) {
        array.optJSONObject(i)?.let { items += it }
    }
    return items
}

private fun jsonStrings(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    val items = ArrayList<String>(array.length())
    for (i in 0 until array.length()) {
        val value = array.optString(i)
        if (value.isNotEmpty()) items += value
    }
    return items
}

fun limitUtf8(value: String, maxBytes: Int): String {
    val trimmed = value.trim()
    if (trimmed.toByteArray(Charsets.UTF_8).size <= maxBytes) return trimmed
    var end = trimmed.length
    while (end > 0 && trimmed.substring(0, end).toByteArray(Charsets.UTF_8).size > maxBytes) {
        end--
    }
    return trimmed.substring(0, end).trimEnd()
}
