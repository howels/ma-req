// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/** Category declared in Noise message 1 `psk_category`, or inferred for Sentinel. */
enum class PskCategory {
    Sentinel,
    Pairing,
    LongTerm,
    ;

    val wire: String
        get() = when (this) {
            Sentinel -> "sn"
            Pairing -> "pr"
            LongTerm -> "lt"
        }

    companion object {
        fun fromWire(value: String): PskCategory? = when (value) {
            "sn" -> Sentinel
            "pr" -> Pairing
            "lt" -> LongTerm
            else -> null
        }
    }
}

/** Long-term PSK persisted with the server's `server_id` after a successful pairing. */
data class PairingRecord(
    val serverId: String,
    val longTermPsk: ByteArray,
) {
    init {
        require(isSendspinClientId(serverId)) { "Sendspin server_id must be 43 base64url characters" }
        require(longTermPsk.size == 32) { "Long-term PSK must be 32 bytes" }
    }

    val pskId: String get() = pskId(longTermPsk)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PairingRecord) return false
        return serverId == other.serverId && longTermPsk.contentEquals(other.longTermPsk)
    }

    override fun hashCode(): Int = 31 * serverId.hashCode() + longTermPsk.contentHashCode()
}

data class SelectedPsk(
    val psk: ByteArray,
    val category: PskCategory,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SelectedPsk) return false
        return category == other.category && psk.contentEquals(other.psk)
    }

    override fun hashCode(): Int = 31 * category.hashCode() + psk.contentHashCode()
}

/**
 * Identity, pairing PSK, and long-term records for Noise and the pairing_psk flow.
 *
 * The pairing PSK is drawn once per device and kept forever. Pairing produces a
 * separate long-term PSK stored per `server_id`. At least five records are kept;
 * a new pairing evicts another record when at capacity.
 */
data class SendspinCredentials(
    val identity: SendspinIdentity,
    val pairingPsk: ByteArray,
    val records: List<PairingRecord> = emptyList(),
) {
    init {
        require(pairingPsk.size == 32) { "Pairing PSK must be 32 bytes" }
    }

    val pairingPskId: String get() = pskId(pairingPsk)

    /** Version-0 pairing token: `SP:0` + base32(client_pub ‖ pairing_psk) with `2`→`9`. */
    fun pairingToken(): String = encodePairingToken(identity.publicKey, pairingPsk)

    fun recordFor(serverId: String): PairingRecord? = records.firstOrNull { it.serverId == serverId }

    /**
     * Select the PSK named in Noise message 1. On an initial handshake a miss
     * accepts the sentinel id when the server names it. A miss during
     * re-handshake must not invent a different PSK.
     */
    fun selectPsk(
        pskId: String,
        categoryWire: String,
        serverId: String,
        @Suppress("UNUSED_PARAMETER") allowSentinelFallback: Boolean,
    ): SelectedPsk {
        // Older servers omit psk_category. Match by psk_id across categories.
        if (categoryWire.isEmpty()) {
            records.firstOrNull { it.pskId == pskId }?.let { record ->
                if (record.serverId != serverId) {
                    throw SendspinException("Sendspin long-term PSK does not match this server_id.")
                }
                return SelectedPsk(record.longTermPsk.copyOf(), PskCategory.LongTerm)
            }
            if (pskId == pairingPskId) {
                return SelectedPsk(pairingPsk.copyOf(), PskCategory.Pairing)
            }
            // Sentinel only when the server named the sentinel id. A fallback flag
            // must not invent a match for an unknown psk_id.
            if (pskId == SENTINEL_PSK_ID) {
                return SelectedPsk(SENTINEL_PSK.copyOf(), PskCategory.Sentinel)
            }
            throw SendspinException("Sendspin Noise handshake referenced an unknown PSK.")
        }
        val category = PskCategory.fromWire(categoryWire)
            ?: throw SendspinException("Sendspin Noise handshake has an unknown psk_category.")
        val match = when (category) {
            PskCategory.Sentinel -> {
                if (pskId == SENTINEL_PSK_ID) {
                    SelectedPsk(SENTINEL_PSK.copyOf(), PskCategory.Sentinel)
                } else {
                    null
                }
            }
            PskCategory.Pairing -> {
                if (pskId == pairingPskId) {
                    SelectedPsk(pairingPsk.copyOf(), PskCategory.Pairing)
                } else {
                    null
                }
            }
            PskCategory.LongTerm -> {
                val record = records.firstOrNull { it.pskId == pskId }
                when {
                    record == null -> null
                    record.serverId != serverId -> {
                        throw SendspinException(
                            "Sendspin long-term PSK does not match this server_id.",
                        )
                    }
                    else -> SelectedPsk(record.longTermPsk.copyOf(), PskCategory.LongTerm)
                }
            }
        }
        if (match != null) return match
        throw SendspinException("Sendspin Noise handshake referenced an unknown PSK.")
    }

    /** Persist a new long-term record for [serverId], replacing any older one. */
    fun withPairingRecord(serverId: String, longTermPsk: ByteArray, capacity: Int = 8): SendspinCredentials {
        require(capacity >= 5)
        val next = PairingRecord(serverId, longTermPsk.copyOf())
        val kept = records.filterNot { it.serverId == serverId }.toMutableList()
        while (kept.size >= capacity) {
            kept.removeAt(0)
        }
        kept += next
        return copy(records = kept)
    }

    fun encodePrivate(): String = identity.encodePrivate()

    fun encodePairingPsk(): String = encodeKey(pairingPsk)

    fun encodeRecords(): String {
        val array = JSONArray()
        for (record in records) {
            array.put(
                JSONObject()
                    .put("server_id", record.serverId)
                    .put("psk", encodeKey(record.longTermPsk)),
            )
        }
        return array.toString()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SendspinCredentials) return false
        return identity == other.identity &&
            pairingPsk.contentEquals(other.pairingPsk) &&
            records == other.records
    }

    override fun hashCode(): Int {
        var result = identity.hashCode()
        result = 31 * result + pairingPsk.contentHashCode()
        result = 31 * result + records.hashCode()
        return result
    }
}

fun newSendspinCredentials(random: SecureRandom = SecureRandom()): SendspinCredentials {
    return SendspinCredentials(
        identity = generateSendspinIdentity(random),
        pairingPsk = randomBytes(32, random),
    )
}

fun sendspinCredentialsFromStored(
    privateKeyB64: String,
    pairingPskB64: String?,
    recordsJson: String?,
    random: SecureRandom = SecureRandom(),
): SendspinCredentials {
    // Identity is derived only from the stored private key. Never invent a new
    // X25519 key while a private key is present — that changes client_id and
    // invalidates every pairing token Music Assistant already holds.
    val identity = sendspinIdentityFromPrivate(privateKeyB64)
    val pairingPsk = if (pairingPskB64.isNullOrBlank()) {
        // First launch after an identity-only install: mint the pairing PSK once.
        // Callers must persist it immediately so the SP:0 token stays stable.
        randomBytes(32, random)
    } else {
        decodeKey(pairingPskB64)
    }
    val records = parsePairingRecords(recordsJson)
    return SendspinCredentials(identity, pairingPsk, records)
}

/**
 * Version-0 pairing token per the Sendspin spec and music-assistant/sendspin-kmp
 * `PairingToken.mint`: `SP:0` + base32(client_pub ‖ pairing_psk), `=` stripped, `2`→`9`.
 */
fun encodePairingToken(clientPublicKey: ByteArray, pairingPsk: ByteArray): String {
    require(clientPublicKey.size == 32 && pairingPsk.size == 32)
    val payload = ByteArray(64)
    System.arraycopy(clientPublicKey, 0, payload, 0, 32)
    System.arraycopy(pairingPsk, 0, payload, 32, 32)
    val body = encodeRfc4648Base32(payload).replace("2", "9")
    return "SP:0$body"
}

fun parsePairingRecords(json: String?): List<PairingRecord> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        val array = JSONArray(json)
        val items = ArrayList<PairingRecord>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val serverId = obj.optString("server_id")
            val psk = obj.optString("psk")
            if (!isSendspinClientId(serverId) || psk.isBlank()) continue
            runCatching { items += PairingRecord(serverId, decodeKey(psk)) }
        }
        items
    } catch (_: Exception) {
        emptyList()
    }
}

/** RFC 4648 Base32 without padding. Alphabet A–Z and 2–7. */
fun encodeRfc4648Base32(data: ByteArray): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    if (data.isEmpty()) return ""
    val out = StringBuilder((data.size * 8 + 4) / 5)
    var buffer = 0
    var bits = 0
    for (byte in data) {
        buffer = (buffer shl 8) or (byte.toInt() and 0xff)
        bits += 8
        while (bits >= 5) {
            bits -= 5
            out.append(alphabet[(buffer shr bits) and 0x1f])
        }
    }
    if (bits > 0) {
        out.append(alphabet[(buffer shl (5 - bits)) and 0x1f])
    }
    return out.toString()
}

internal fun randomBytes(size: Int, random: SecureRandom = SecureRandom()): ByteArray {
    val out = ByteArray(size)
    random.nextBytes(out)
    return out
}
