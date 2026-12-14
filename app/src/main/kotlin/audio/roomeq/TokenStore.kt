// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets encrypted with an AES key that stays in the Android Keystore.
 *
 * The Music Assistant token and Sendspin identity / PSK material live here.
 * A plaintext copy in the legacy [LEGACY_PREFS] file is removed on the first
 * successful load or save for that key.
 */
class TokenStore(context: Context) {
    private val appContext = context.applicationContext
    private val secretPrefs = appContext.getSharedPreferences(SECRET_PREFS, Context.MODE_PRIVATE)
    private val legacyPrefs = appContext.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)

    fun load(): String = loadSecret(TOKEN_KEY).orEmpty()

    fun save(token: String) {
        saveSecret(TOKEN_KEY, token.trim().ifEmpty { null })
    }

    /**
     * Load an encrypted secret. Migrates a legacy plaintext value from
     * [LEGACY_PREFS] into [SECRET_PREFS] when present.
     */
    fun loadSecret(key: String): String? {
        val stored = secretPrefs.getString(key, null)
        val decoded = stored?.let { decrypt(it) }
        if (!decoded.isNullOrEmpty()) {
            legacyPrefs.edit().remove(key).apply()
            return decoded
        }
        val legacy = legacyPrefs.getString(key, null)
        if (legacy.isNullOrEmpty()) return null
        saveSecret(key, legacy)
        return legacy
    }

    /** Persist [value] encrypted, or remove both secret and legacy entries when null/blank. */
    fun saveSecret(key: String, value: String?) {
        if (value.isNullOrEmpty()) {
            secretPrefs.edit().remove(key).apply()
            legacyPrefs.edit().remove(key).apply()
            return
        }
        secretPrefs.edit().putString(key, encrypt(value)).apply()
        legacyPrefs.edit().remove(key).apply()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(body)
    }

    private fun decrypt(stored: String): String? {
        val parts = stored.split(':', limit = 2)
        if (parts.size != 2) return null
        return try {
            val iv = Base64.getDecoder().decode(parts[0])
            val body = Base64.getDecoder().decode(parts[1])
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = store.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "roomeq.token"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val SECRET_PREFS = "roomeq_secret"
        private const val LEGACY_PREFS = "roomeq"
        private const val TOKEN_KEY = "token"

        const val SENDSPIN_PRIVATE_KEY = "sendspin_private_key"
        const val SENDSPIN_CLIENT_ID = "sendspin_client_id"
        const val SENDSPIN_PAIRING_PSK = "sendspin_pairing_psk"
        const val SENDSPIN_PAIRING_RECORDS = "sendspin_pairing_records"
    }
}
