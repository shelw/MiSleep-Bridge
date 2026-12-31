package com.misleep.bridge.xiaomilogin

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.gson.Gson
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secure storage for an independently authorized Xiaomi cookie session.
 *
 * Design constraints:
 *  - only AES-256-GCM ciphertext is written to app-private preferences;
 *  - the key lives in Android Keystore and is never exportable;
 *  - there is no plaintext fallback when Keystore is unavailable;
 *  - values are never logged;
 *  - clearing removes both ciphertext and the Keystore key.
 */
class CookieSessionManager(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    fun load(): XiaomiCookieSession? {
        val blob = prefs.getString(KEY_BLOB, null) ?: return null
        return runCatching {
            val parts = blob.split('.', limit = 2)
            if (parts.size != 2) return@runCatching null
            val iv = Base64.getDecoder().decode(parts[0])
            val ciphertext = Base64.getDecoder().decode(parts[1])
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext)
            gson.fromJson(String(plaintext, Charsets.UTF_8), XiaomiCookieSession::class.java)
        }.getOrNull()
    }

    fun saveLogin(userId: String, passToken: String): Boolean {
        val now = System.currentTimeMillis() / 1000L
        return save(
            XiaomiCookieSession(
                userId = userId,
                passToken = passToken,
                createdAtEpochSec = now
            )
        )
    }

    fun updateAfterValidation(
        current: XiaomiCookieSession,
        userId: String,
        passToken: String,
        cookieHeader: String
    ): Boolean {
        val now = System.currentTimeMillis() / 1000L
        return save(
            current.copy(
                userId = userId,
                passToken = passToken,
                cookieHeader = cookieHeader,
                lastValidatedEpochSec = now,
                expiresAtEpochSec = now + VALIDATION_VALID_SECONDS,
                expired = false
            )
        )
    }

    fun markExpired(current: XiaomiCookieSession): Boolean =
        save(current.copy(expired = true, expiresAtEpochSec = 0L))

    fun save(session: XiaomiCookieSession): Boolean {
        return runCatching {
            val json = gson.toJson(session)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val ciphertext = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
            val blob = Base64.getEncoder().encodeToString(cipher.iv) + "." +
                Base64.getEncoder().encodeToString(ciphertext)
            prefs.edit().putString(KEY_BLOB, blob).commit()
        }.getOrDefault(false)
    }

    /**
     * Removes the local ciphertext and Keystore key. This is a local logout;
     * Xiaomi's server-side session must be revoked separately in account
     * security settings if the user wants server-side revocation too.
     */
    fun clear(): Boolean {
        var ok = false
        runCatching {
            ok = prefs.edit().remove(KEY_BLOB).commit()
        }
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        }
        return ok
    }

    /**
     * Local staleness/expiry check. The server can reject the cookie earlier;
     * a 401/403 from the interface is also recorded through [markExpired].
     */
    fun isExpired(session: XiaomiCookieSession, nowEpochSec: Long = now()) : Boolean =
        session.expired ||
            (session.expiresAtEpochSec != null &&
                session.lastValidatedEpochSec != null &&
                nowEpochSec >= session.expiresAtEpochSec)

    fun isUnvalidated(session: XiaomiCookieSession): Boolean =
        session.lastValidatedEpochSec == null

    private fun now(): Long = System.currentTimeMillis() / 1000L

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "xiaomi_cookie_session_secure"
        private const val KEY_BLOB = "cookie_session_blob_v1"
        private const val KEY_ALIAS = "misleep_xiaomi_cookie_session_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        val VALIDATION_VALID_SECONDS: Long = 30L * 24L * 3600L
    }
}
