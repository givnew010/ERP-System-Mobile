package com.example.data.local

import android.util.Base64
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@JsonClass(generateAdapter = true)
data class EncryptedBackupEnvelope(
    val format: String = FORMAT_ID,
    val version: Int = 1,
    val kdf: String = KDF_ALGO,
    val iterations: Int = PBKDF2_ITERATIONS,
    val cipher: String = CIPHER_ALGO,
    val saltB64: String,
    val ivB64: String,
    val ciphertextB64: String
) {
    companion object {
        const val FORMAT_ID = "almizan_encrypted_backup_v1"
        const val KDF_ALGO = "PBKDF2WithHmacSHA256"
        const val CIPHER_ALGO = "AES/GCM/NoPadding"
        const val PBKDF2_ITERATIONS = 100_000
    }
}

object BackupEncryptionHelper {
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(EncryptedBackupEnvelope::class.java).indent("  ")
    private val random = SecureRandom()

    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    fun isEncryptedPayload(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val previewLen = minOf(bytes.size, 512)
        val preview = String(bytes, 0, previewLen, StandardCharsets.UTF_8).trimStart()
        if (!preview.startsWith("{") || !preview.contains(EncryptedBackupEnvelope.FORMAT_ID)) {
            return false
        }
        val parsed = runCatching {
            adapter.fromJson(String(bytes, StandardCharsets.UTF_8))
        }.getOrNull() ?: return false
        return parsed.format == EncryptedBackupEnvelope.FORMAT_ID &&
            parsed.ciphertextB64.isNotBlank() &&
            parsed.saltB64.isNotBlank() &&
            parsed.ivB64.isNotBlank()
    }

    fun encrypt(plainBytes: ByteArray, passphrase: String): ByteArray {
        val trimmed = passphrase.trim()
        require(trimmed.length >= 6) {
            "يجب أن تكون كلمة مرور تشفير النسخة الاحتياطية 6 أحرف على الأقل"
        }
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val key = deriveKey(trimmed, salt, EncryptedBackupEnvelope.PBKDF2_ITERATIONS)

        val cipher = Cipher.getInstance(EncryptedBackupEnvelope.CIPHER_ALGO)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherBytes = cipher.doFinal(plainBytes)

        val envelope = EncryptedBackupEnvelope(
            saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP),
            ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP),
            ciphertextB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        )
        return adapter.toJson(envelope).toByteArray(StandardCharsets.UTF_8)
    }

    fun decrypt(encryptedBytes: ByteArray, passphrase: String): ByteArray {
        require(passphrase.isNotBlank()) { "يرجى إدخال كلمة مرور فك التشفير" }
        val envelope = runCatching {
            adapter.fromJson(String(encryptedBytes, StandardCharsets.UTF_8))
        }.getOrNull() ?: throw IllegalArgumentException("ملف النسخة المشفر تالف أو غير صالح")

        require(envelope.format == EncryptedBackupEnvelope.FORMAT_ID) {
            "صيغة التشفير غير مدعومة"
        }
        require(envelope.kdf == EncryptedBackupEnvelope.KDF_ALGO && envelope.iterations in 10_000..1_000_000) {
            "معاملات اشتقاق المفتاح غير صالحة"
        }
        require(envelope.cipher == EncryptedBackupEnvelope.CIPHER_ALGO) {
            "خوارزمية التشفير غير مدعومة"
        }

        val salt = runCatching { Base64.decode(envelope.saltB64, Base64.NO_WRAP) }.getOrNull()
            ?: throw IllegalArgumentException("معاملات التشفير تالفة")
        val iv = runCatching { Base64.decode(envelope.ivB64, Base64.NO_WRAP) }.getOrNull()
            ?: throw IllegalArgumentException("معاملات التشفير تالفة")
        val cipherBytes = runCatching { Base64.decode(envelope.ciphertextB64, Base64.NO_WRAP) }.getOrNull()
            ?: throw IllegalArgumentException("محتوى التشفير تالف")

        val key = deriveKey(passphrase.trim(), salt, envelope.iterations)
        return try {
            val cipher = Cipher.getInstance(EncryptedBackupEnvelope.CIPHER_ALGO)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(cipherBytes)
        } catch (_: AEADBadTagException) {
            throw IllegalArgumentException("كلمة مرور فك التشفير غير صحيحة أو تم التلاعب بالملف")
        }
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance(EncryptedBackupEnvelope.KDF_ALGO)
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
