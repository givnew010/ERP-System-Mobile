package com.example.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.data.network.UserDto
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@JsonClass(generateAdapter = true)
data class PersistedAuthSession(
    val token: String,
    val user: UserDto,
    val expiresAtEpochSec: Long,
    val apiMode: String
)

class EncryptedSessionStore internal constructor(
    context: Context,
    private val overrideKey: SecretKey?
) {
    constructor(context: Context) : this(context, null)

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val sessionAdapter = moshi.adapter(PersistedAuthSession::class.java)
    private val secureRandom = SecureRandom()

    @Volatile
    private var ephemeralJvmSigningKey: ByteArray? = null

    private fun resolveAesKey(): SecretKey {
        overrideKey?.let { return it }
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(spec)
        return generator.generateKey()
    }

    internal fun encryptBytes(plain: ByteArray): String {
        val key = resolveAesKey()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
        if (overrideKey != null) {
            val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            val encrypted = cipher.doFinal(plain)
            return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plain)
            return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
        }
    }

    internal fun decryptBytes(encoded: String): ByteArray? {
        val parts = encoded.split(":")
        if (parts.size != 2) return null
        val iv = runCatching { Base64.decode(parts[0], Base64.NO_WRAP) }.getOrNull() ?: return null
        val cipherBytes = runCatching { Base64.decode(parts[1], Base64.NO_WRAP) }.getOrNull() ?: return null
        return runCatching {
            val key = resolveAesKey()
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(cipherBytes)
        }.getOrNull()
    }

    fun saveSession(session: PersistedAuthSession): Boolean {
        if (session.token.isBlank()) return false
        val json = sessionAdapter.toJson(session)
        return runCatching {
            val encrypted = encryptBytes(json.toByteArray(StandardCharsets.UTF_8))
            prefs.edit().putString(KEY_SESSION_BLOB, encrypted).apply()
            true
        }.getOrDefault(false)
    }

    fun loadValidSession(nowEpochSec: Long = System.currentTimeMillis() / 1000L): PersistedAuthSession? {
        val raw = prefs.getString(KEY_SESSION_BLOB, null) ?: return null
        val decrypted = decryptBytes(raw)
        if (decrypted == null) {
            clearSession()
            return null
        }
        val parsed = runCatching {
            sessionAdapter.fromJson(String(decrypted, StandardCharsets.UTF_8))
        }.getOrNull()
        if (parsed == null || parsed.token.isBlank() || parsed.expiresAtEpochSec <= nowEpochSec) {
            clearSession()
            return null
        }
        return parsed
    }

    fun clearSession() {
        prefs.edit().remove(KEY_SESSION_BLOB).apply()
    }

    fun getOrCreateJwtSigningKey(): ByteArray {
        return runCatching {
            val existingBlob = prefs.getString(KEY_JWT_SECRET_BLOB, null)
            if (!existingBlob.isNullOrBlank()) {
                val decoded = decryptBytes(existingBlob)
                if (decoded != null && decoded.size >= 32) {
                    return decoded
                }
            }
            val fresh = ByteArray(32).also { secureRandom.nextBytes(it) }
            val encrypted = encryptBytes(fresh)
            prefs.edit().putString(KEY_JWT_SECRET_BLOB, encrypted).apply()
            fresh
        }.getOrElse {
            // Only reachable when AndroidKeyStore provider itself is absent (e.g., host JVM unit test):
            // keep ephemeral random key in memory only — never store plaintext secrets on disk.
            synchronized(this) {
                ephemeralJvmSigningKey ?: ByteArray(32).also {
                    secureRandom.nextBytes(it)
                    ephemeralJvmSigningKey = it
                }
            }
        }
    }

    companion object {
        const val PREFS_NAME = "almizan_secure_session"
        private const val KEY_ALIAS = "albasit_session_master_key_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORM = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val KEY_SESSION_BLOB = "enc_session_blob_v1"
        private const val KEY_JWT_SECRET_BLOB = "enc_jwt_secret_v1"
    }
}
