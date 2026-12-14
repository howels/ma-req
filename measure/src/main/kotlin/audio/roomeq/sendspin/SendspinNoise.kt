// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val PROTOCOL_NAME = "Noise_KKpsk2_25519_ChaChaPoly_SHA256"
private const val PSK_ID_LABEL = "sendspin-psk-id-v1"
private const val SENTINEL_LABEL = "sendspin-sentinel-psk-v1"

/** SHA-256("sendspin-sentinel-psk-v1"). Public; used when no pairing record exists. */
val SENTINEL_PSK: ByteArray = sha256(SENTINEL_LABEL.toByteArray(Charsets.UTF_8))

/** base64url(SHA-256("sendspin-psk-id-v1" ‖ Sentinel PSK)). */
val SENTINEL_PSK_ID: String = pskId(SENTINEL_PSK)

data class SendspinIdentity(
    val privateKey: ByteArray,
    val publicKey: ByteArray,
) {
    val clientId: String get() = encodeKey(publicKey)

    fun encodePrivate(): String = encodeKey(privateKey)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SendspinIdentity) return false
        return privateKey.contentEquals(other.privateKey) && publicKey.contentEquals(other.publicKey)
    }

    override fun hashCode(): Int = 31 * privateKey.contentHashCode() + publicKey.contentHashCode()
}

fun generateSendspinIdentity(random: SecureRandom = SecureRandom()): SendspinIdentity {
    // Match Glassworks / BouncyCastle generatePrivateKey + generatePublicKey so the
    // clamped scalar and public point agree with aiosendspin’s cryptography X25519.
    val privateKey = ByteArray(X25519.SCALAR_SIZE)
    X25519.generatePrivateKey(random, privateKey)
    val publicKey = ByteArray(X25519.POINT_SIZE)
    X25519.generatePublicKey(privateKey, 0, publicKey, 0)
    require(privateKey.size == 32 && publicKey.size == 32)
    return SendspinIdentity(privateKey, publicKey)
}

fun sendspinIdentityFromPrivate(privateKeyB64: String): SendspinIdentity {
    val privateKey = decodeKey(privateKeyB64)
    val publicKey = x25519PublicFromPrivate(privateKey)
    return SendspinIdentity(privateKey, publicKey)
}

fun pskId(psk: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(PSK_ID_LABEL.toByteArray(Charsets.UTF_8))
    digest.update(psk)
    return encodeKey(digest.digest())
}

fun encodeKey(raw: ByteArray): String {
    require(raw.size == 32) { "Sendspin key material must be 32 bytes" }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
}

fun decodeKey(value: String): ByteArray {
    require(isSendspinClientId(value)) { "Sendspin key id must be 43 base64url characters" }
    val padded = value + "=".repeat((4 - value.length % 4) % 4)
    val raw = Base64.getUrlDecoder().decode(padded)
    require(raw.size == 32) { "Sendspin key material must decode to 32 bytes" }
    return raw
}

/**
 * Noise_KKpsk2 responder (client). The server is the initiator.
 *
 * For the first handshake [prologue] is the exact `client/init` text bytes
 * concatenated with the exact `server/init` text bytes. For a re-handshake
 * [prologue] is the previous handshake hash `h`.
 */
class SendspinNoiseHandshake(
    private val identity: SendspinIdentity,
    private val serverId: String,
    prologue: ByteArray,
    private val credentials: SendspinCredentials,
    private val allowSentinelFallback: Boolean = true,
    private val ephemeralPrivate: ByteArray? = null,
    private val random: SecureRandom = SecureRandom(),
) {
    private val serverStatic = decodeKey(serverId)
    private var ck: ByteArray
    private var h: ByteArray
    private var k: ByteArray = ByteArray(0)
    private var n: Long = 0
    private var completed = false

    init {
        val nameHash = sha256(PROTOCOL_NAME.toByteArray(Charsets.UTF_8))
        ck = nameHash.copyOf()
        h = nameHash.copyOf()
        mixHash(prologue)
        mixHash(serverStatic)
        mixHash(identity.publicKey)
    }

    /**
     * Decrypt Noise message 1, select the PSK, and build message 2.
     * Returns the cleartext `noise/handshake` JSON (initial handshake) or the
     * same JSON to encrypt under the old transport keys (re-handshake).
     */
    fun respond(message1: ByteArray): NoiseHandshakeResult {
        require(!completed) { "Noise handshake already finished" }
        require(message1.size >= 48) { "Sendspin Noise message 1 is too short" }
        val re = message1.copyOfRange(0, 32)
        mixHash(re)
        mixKey(re)
        mixKey(x25519(identity.privateKey, re))
        mixKey(x25519(identity.privateKey, serverStatic))
        val cipher1 = message1.copyOfRange(32, message1.size)
        val payload1 = decryptAndHash(cipher1)
        val selected = selectPsk(payload1, credentials, serverId, allowSentinelFallback)
        val ephPriv = ephemeralPrivate?.copyOf() ?: randomKey(random)
        val ephPub = x25519PublicFromPrivate(ephPriv)
        val out = ByteArray(32 + 2 + 16)
        System.arraycopy(ephPub, 0, out, 0, 32)
        mixHash(ephPub)
        mixKey(ephPub)
        mixKey(x25519(ephPriv, re))
        mixKey(x25519(ephPriv, serverStatic))
        val derived = hkdf3(ck, selected.psk)
        ck = derived.first
        h = sha256(concat(h, derived.second))
        k = derived.third
        n = 0
        val cipher2 = encryptAndHash("{}".toByteArray(Charsets.UTF_8))
        require(cipher2.size == 18)
        System.arraycopy(cipher2, 0, out, 32, cipher2.size)
        val keys = hkdf2(ck, ByteArray(0))
        completed = true
        return NoiseHandshakeResult(
            message2 = out,
            handshakeHash = h.copyOf(),
            matchedCategory = selected.category,
            transport = SendspinNoiseTransport(
                decryptKey = keys.first,
                encryptKey = keys.second,
            ),
        )
    }

    private fun mixHash(data: ByteArray) {
        h = sha256(concat(h, data))
    }

    private fun mixKey(ikm: ByteArray) {
        val next = hkdf2(ck, ikm)
        ck = next.first
        k = next.second
        n = 0
    }

    private fun decryptAndHash(ciphertext: ByteArray): ByteArray {
        val plaintext = aeadDecrypt(k, n, h, ciphertext)
        n += 1
        mixHash(ciphertext)
        return plaintext
    }

    private fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val ciphertext = aeadEncrypt(k, n, h, plaintext)
        n += 1
        mixHash(ciphertext)
        return ciphertext
    }
}

data class NoiseHandshakeResult(
    val message2: ByteArray,
    val handshakeHash: ByteArray,
    val matchedCategory: PskCategory,
    val transport: SendspinNoiseTransport,
) {
    fun handshakeJson(): String {
        return JSONObject()
            .put("type", "noise/handshake")
            .put("payload", JSONObject().put("data", encodeBytes(message2)))
            .toString()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NoiseHandshakeResult) return false
        return message2.contentEquals(other.message2) &&
            handshakeHash.contentEquals(other.handshakeHash) &&
            matchedCategory == other.matchedCategory
    }

    override fun hashCode(): Int {
        var result = 31 * message2.contentHashCode() + handshakeHash.contentHashCode()
        result = 31 * result + matchedCategory.hashCode()
        return result
    }
}

class SendspinNoiseTransport(
    private val decryptKey: ByteArray,
    private val encryptKey: ByteArray,
) {
    private var decryptNonce: Long = 0
    private var encryptNonce: Long = 0

    fun encrypt(plaintext: ByteArray): ByteArray {
        require(plaintext.isNotEmpty()) { "Sendspin Noise transport plaintext must be non-empty" }
        val out = aeadEncrypt(encryptKey, encryptNonce, ByteArray(0), plaintext)
        encryptNonce += 1
        return out
    }

    fun decrypt(ciphertext: ByteArray): ByteArray {
        val out = aeadDecrypt(decryptKey, decryptNonce, ByteArray(0), ciphertext)
        decryptNonce += 1
        return out
    }
}

fun encodeBytes(raw: ByteArray): String {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
}

fun decodeBytes(value: String): ByteArray {
    val padded = value + "=".repeat((4 - value.length % 4) % 4)
    return Base64.getUrlDecoder().decode(padded)
}

private fun selectPsk(
    payload: ByteArray,
    credentials: SendspinCredentials,
    serverId: String,
    allowSentinelFallback: Boolean,
): SelectedPsk {
    val json = try {
        JSONObject(payload.toString(Charsets.UTF_8))
    } catch (_: Exception) {
        throw SendspinException("Sendspin Noise handshake payload was not valid JSON.")
    }
    val id = json.optString("psk_id")
    if (id.isEmpty()) throw SendspinException("Sendspin Noise handshake has no psk_id.")
    return credentials.selectPsk(
        pskId = id,
        categoryWire = json.optString("psk_category"),
        serverId = serverId,
        allowSentinelFallback = allowSentinelFallback,
    )
}

private fun hkdf2(ck: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
    val temp = hmac(ck, ikm)
    val o1 = hmac(temp, byteArrayOf(0x01))
    val o2 = hmac(temp, concat(o1, byteArrayOf(0x02)))
    return o1 to o2
}

private fun hkdf3(ck: ByteArray, ikm: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
    val temp = hmac(ck, ikm)
    val o1 = hmac(temp, byteArrayOf(0x01))
    val o2 = hmac(temp, concat(o1, byteArrayOf(0x02)))
    val o3 = hmac(temp, concat(o2, byteArrayOf(0x03)))
    return Triple(o1, o2, o3)
}

private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
}

internal fun sha256(data: ByteArray): ByteArray {
    return MessageDigest.getInstance("SHA-256").digest(data)
}

private fun concat(a: ByteArray, b: ByteArray): ByteArray {
    val out = ByteArray(a.size + b.size)
    System.arraycopy(a, 0, out, 0, a.size)
    System.arraycopy(b, 0, out, a.size, b.size)
    return out
}

private fun aeadEncrypt(key: ByteArray, nonce: Long, ad: ByteArray, plaintext: ByteArray): ByteArray {
    val cipher = ChaCha20Poly1305()
    cipher.init(true, AEADParameters(KeyParameter(key), 128, noiseNonce(nonce), ad))
    val out = ByteArray(cipher.getOutputSize(plaintext.size))
    var len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
    len += cipher.doFinal(out, len)
    return if (len == out.size) out else out.copyOf(len)
}

private fun aeadDecrypt(key: ByteArray, nonce: Long, ad: ByteArray, ciphertext: ByteArray): ByteArray {
    try {
        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(key), 128, noiseNonce(nonce), ad))
        val out = ByteArray(cipher.getOutputSize(ciphertext.size))
        var len = cipher.processBytes(ciphertext, 0, ciphertext.size, out, 0)
        len += cipher.doFinal(out, len)
        return if (len == out.size) out else out.copyOf(len)
    } catch (_: Exception) {
        throw SendspinException("Sendspin Noise ciphertext failed to decrypt.")
    }
}

/** 12-byte Noise nonce: four zero bytes then the 64-bit counter little-endian. */
private fun noiseNonce(counter: Long): ByteArray {
    val out = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
    out.putInt(0)
    out.putLong(counter)
    return out.array()
}

private fun randomKey(random: SecureRandom): ByteArray {
    val key = ByteArray(32)
    random.nextBytes(key)
    return key
}

/**
 * X25519 Diffie–Hellman via BouncyCastle’s low-level API (same approach as SendspinDroid).
 * Does not register a JCA provider — Android’s repackaged BouncyCastle collides if you do.
 */
internal fun x25519(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
    require(privateKey.size == 32 && publicKey.size == 32)
    val out = ByteArray(32)
    X25519.scalarMult(privateKey, 0, publicKey, 0, out, 0)
    return out
}

internal fun x25519PublicFromPrivate(privateKey: ByteArray): ByteArray {
    require(privateKey.size == 32)
    val out = ByteArray(32)
    // Clamps the scalar (RFC 7748). Safe for generatePrivateKey output and for
    // legacy unclamped keys restored from storage; Noise appendix vectors use this.
    X25519.scalarMultBase(privateKey, 0, out, 0)
    return out
}
