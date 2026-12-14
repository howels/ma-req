// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Sendspin 1.0 messages for a client that implements only `source@v1`.
 *
 * The phone sends audio to Music Assistant. It does not advertise `player@v1`
 * and it does not accept a server-to-client audio stream.
 *
 * Cleartext handshake messages are WebSocket text frames. After the Noise
 * handshake, the same JSON travels as binary message type 0 inside the Noise
 * transport, and source audio travels as binary message type 12.
 */
class SendspinException(message: String) : Exception(message)

object SendspinStatus {
    const val INACTIVE =
        "Sendspin source is inactive until Music Assistant pairs this phone or allows its audio input."
    const val AWAITING_ALLOW =
        "Waiting for Music Assistant to activate this phone’s Sendspin source after pairing."
    const val PAIRING =
        "Exchanging the Sendspin pairing secret with Music Assistant…"
    const val AUTO_PAIRING =
        "Pairing with Music Assistant using this app’s login. Keep Setup open until it finishes."
    const val PRESENCE_CONNECTING =
        "Connecting Sendspin so Music Assistant can see this phone under Players…"
    const val PRESENCE_FAILED =
        "Sendspin presence failed. Check the Music Assistant connection, then select Sendspin again."
    const val PRESENCE_READY =
        "Sendspin source is ready. Measure will start this phone’s live input on the selected player."
    const val WAITING =
        "Sendspin source is waiting for Music Assistant to pull audio from this phone."
    const val NO_PLAYBACK =
        "Sendspin source is allowed. Measure will start playback on the selected player."
    const val STREAMING = "Streaming the sweep to Music Assistant."
    const val NO_PROVIDER =
        "Music Assistant has no Sendspin Source plugin, so the live input cannot be selected."
    const val NOT_STARTED =
        "Music Assistant did not start this phone’s live input on the selected player. Pair again, then measure."
    const val FILE_UNAVAILABLE =
        "A Music Assistant-hosted sweep file is not available in this build."
    const val AUTO_PAIR_FAILED =
        "Automatic pairing failed. The Music Assistant login needs permission to configure players, or pair manually with the token below."

    /** True when [status] is a known Sendspin failure, not a progress or ready line. */
    fun isFailure(status: String): Boolean {
        val trimmed = status.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed == PRESENCE_FAILED || trimmed == AUTO_PAIR_FAILED ||
            trimmed == NOT_STARTED || trimmed == NO_PROVIDER
        ) {
            return true
        }
        // Music Assistant API errors: "22: …", "9: …", "11: …"
        if (trimmed.length >= 2 && trimmed[0].isDigit() && trimmed.contains(':')) {
            val code = trimmed.substringBefore(':').trim()
            if (code.toIntOrNull() != null) return true
        }
        return trimmed.startsWith("Sendspin presence failed", ignoreCase = true) ||
            trimmed.startsWith("Automatic pairing failed", ignoreCase = true)
    }
}

/** Rates a Sendspin server must accept for PCM. */
val SENDSPIN_SAMPLE_RATES = setOf(16_000, 44_100, 48_000)

private val CLIENT_ID = Regex("[A-Za-z0-9_-]{43}")

fun requireSendspinSampleRate(sampleRate: Int) {
    require(sampleRate in SENDSPIN_SAMPLE_RATES) {
        "Sendspin accepts 16000, 44100, or 48000 Hz. This microphone is $sampleRate Hz."
    }
}

/** Fresh X25519 identity; [SendspinIdentity.clientId] is the public key. */
fun newSendspinIdentity(random: SecureRandom = SecureRandom()): SendspinIdentity {
    return generateSendspinIdentity(random)
}

fun isSendspinClientId(value: String): Boolean = CLIENT_ID.matches(value)

/** Default native Sendspin listen port on Music Assistant (not the web UI port). */
const val SENDSPIN_NATIVE_PORT: Int = 8927

/**
 * How the phone reaches Music Assistant’s Sendspin server.
 *
 * [Native] dials the Sendspin port directly. No session token. The client is a
 * normal LAN peer and appears under Players for every Music Assistant UI.
 *
 * [WebserverProxy] dials `/sendspin` on the API port with a first-frame auth
 * token. Music Assistant binds that client to API sessions that use the same
 * token, so the browser UI (a different session) does not list it. Use this
 * only when the native port is unreachable (TLS / remote).
 */
enum class SendspinRoute {
    Native,
    WebserverProxy,
}

fun sendspinWebSocketUrl(
    host: String,
    apiPort: Int,
    secure: Boolean,
    route: SendspinRoute,
): String {
    val scheme = if (secure) "wss" else "ws"
    return when (route) {
        SendspinRoute.Native -> "$scheme://$host:$SENDSPIN_NATIVE_PORT/sendspin"
        SendspinRoute.WebserverProxy -> "$scheme://$host:$apiPort/sendspin"
    }
}

/** Prefer the native port on a cleartext LAN; fall back to the authenticated API proxy. */
fun preferredSendspinRoutes(secure: Boolean): List<SendspinRoute> {
    return if (secure) {
        listOf(SendspinRoute.WebserverProxy)
    } else {
        listOf(SendspinRoute.Native, SendspinRoute.WebserverProxy)
    }
}

/**
 * URI `play_media` / `select_source` uses for a live Sendspin input.
 *
 * Music Assistant builds it with `create_uri(AUDIO_SOURCE, instance_id, client_id)`.
 * On MA 2.10.x the owning plugin is `sendspin_source` (not the `sendspin`
 * player provider). `MediaType.AUDIO_SOURCE` serialises as `audio_source`.
 */
fun liveInputUri(instanceId: String, clientId: String): String {
    require(instanceId.isNotBlank() && "://" !in instanceId && '/' !in instanceId) {
        "Sendspin source provider instance id is not valid"
    }
    require(isSendspinClientId(clientId)) { "Sendspin client id must be 43 base64url characters" }
    return "$instanceId://audio_source/$clientId"
}

/**
 * `config/providers` result: a list of provider objects, or a map keyed by
 * instance id. Prefer the live-input plugin (`sendspin_source`). Fall back to
 * the player provider domain only when that plugin is absent (older MA).
 */
fun parseSendspinInstanceId(result: Any?): String? {
    val items = providerObjects(result)
    fun pick(domain: String, preferredId: String): String? {
        val matches = items.filter { item ->
            item.optString("domain") == domain && item.optBoolean("enabled", true)
        }
        val chosen = matches.firstOrNull { it.optString("instance_id") == preferredId }
            ?: matches.firstOrNull()
        return chosen?.optString("instance_id")?.takeIf { it.isNotBlank() }
    }
    return pick("sendspin_source", "sendspin_source") ?: pick("sendspin", "sendspin")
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

/**
 * Device fields for `client/hello` `device_info`. Music Assistant maps
 * [productName] to model and [manufacturer] to manufacturer on the player card.
 */
data class SendspinDeviceInfo(
    val manufacturer: String,
    val productName: String,
    val softwareVersion: String = "",
) {
    fun toJson(): JSONObject {
        val info = JSONObject()
            .put("manufacturer", limitUtf8(manufacturer, 64))
            .put("product_name", limitUtf8(productName, 64))
        if (softwareVersion.isNotBlank()) {
            info.put("software_version", limitUtf8(softwareVersion, 64))
        }
        return info
    }
}

/**
 * Source role only. Unpaired access stays off so Music Assistant holds the
 * device until the Pairing PSK flow finishes (Glassworks / aiosendspin pair
 * path). The pair method is `pairing_psk`; Setup shows the version-0 token.
 */
fun clientHello(name: String, deviceInfo: SendspinDeviceInfo? = null): JSONObject {
    val payload = JSONObject()
        .put("name", limitUtf8(name, 64))
        .put("supported_roles", JSONArray().put("source@v1"))
        .put(
            "supported_pair_methods",
            // Empty descriptor matches Glassworks: locations are optional hints only.
            JSONObject().put("pairing_psk", JSONObject()),
        )
        .put("unpaired_access", JSONObject().put("enabled", false))
    if (deviceInfo != null) {
        payload.put("device_info", deviceInfo.toJson())
    }
    return envelope("client/hello", payload)
}

/** Starts a pairing_psk attempt. [pairingIndex] counts pairing activates since the last Noise handshake. */
fun clientPairInit(pairingIndex: Int): JSONObject {
    require(pairingIndex >= 1) { "pairing_index starts at 1" }
    return envelope("client/pair-init", JSONObject().put("pairing_index", pairingIndex))
}

/** Delivers the new long-term PSK in the pairing_psk flow (not wrapped). */
fun clientPairFinalize(longTermPsk: ByteArray): JSONObject {
    require(longTermPsk.size == 32) { "Long-term PSK must be 32 bytes" }
    return envelope(
        "client/pair-finalize",
        JSONObject().put("long_term_psk", encodeKey(longTermPsk)),
    )
}

fun pairAbort(reason: String): JSONObject {
    require(reason.isNotBlank())
    return envelope("pair/abort", JSONObject().put("reason", reason))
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
            "server/pair-finalize" -> ServerPairFinalize
            "pair/abort" -> PairAbort(payload.optString("reason"))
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

/**
 * [activeRoles] is null when the field was omitted. The first activation treats that as empty.
 * [pairingMethod] is set when `activities` includes `pairing`.
 */
data class ServerActivate(
    val activities: List<String>,
    val activeRoles: List<String>?,
    val pairingMethod: String? = null,
) : SendspinInbound()

data class ServerTime(
    val clientTransmitted: Long,
    val serverReceived: Long,
    val serverTransmitted: Long,
) : SendspinInbound()

data class SourceCommand(val command: String, val unsupportedFormat: Boolean) : SendspinInbound()
data object ServerPairFinalize : SendspinInbound()
data class PairAbort(val reason: String) : SendspinInbound()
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
    val pairing = payload.optJSONObject("pairing")
    val method = pairing?.optString("method")?.takeIf { it.isNotBlank() }
    return ServerActivate(jsonStrings(activities), roles, method)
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
