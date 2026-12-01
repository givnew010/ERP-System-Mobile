package com.example.security

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class PasswordVerifyResult(
    val matched: Boolean,
    val needsRehash: Boolean
)

object PasswordHasher {
    const val PREFIX = "\$pbkdf2-sha256\$"
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    const val DEFAULT_ITERATIONS = 100_000
    private const val SALT_BYTES = 16
    private const val KEY_LENGTH_BITS = 256
    private const val LOCKED_MARKER = "!LOCKED!"

    private val secureRandom = SecureRandom()

    fun hashPassword(rawPassword: String, iterations: Int = DEFAULT_ITERATIONS): String {
        require(rawPassword.isNotBlank()) { "كلمة المرور لا يمكن أن تكون فارغة" }
        val salt = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(salt)
        val derived = deriveKey(rawPassword.toCharArray(), salt, iterations)
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hashB64 = Base64.encodeToString(derived, Base64.NO_WRAP)
        return "\$pbkdf2-sha256\$i=$iterations\$$saltB64\$$hashB64"
    }

    fun isHashed(stored: String): Boolean {
        if (!stored.startsWith(PREFIX)) return false
        val parts = stored.split("$")
        // ["", "pbkdf2-sha256", "i=100000", "<salt>", "<hash>"]
        return parts.size == 5 &&
            parts[1] == "pbkdf2-sha256" &&
            parts[2].startsWith("i=") &&
            parts[3].isNotBlank() &&
            parts[4].isNotBlank()
    }

    fun isLocked(stored: String): Boolean =
        stored.isBlank() || stored == LOCKED_MARKER

    fun lockedMarker(): String = LOCKED_MARKER

    fun verify(candidate: String, stored: String): PasswordVerifyResult {
        if (candidate.isEmpty() || isLocked(stored)) {
            return PasswordVerifyResult(matched = false, needsRehash = false)
        }
        if (isHashed(stored)) {
            val parts = stored.split("$")
            val iterations = parts[2].removePrefix("i=").toIntOrNull()
                ?: return PasswordVerifyResult(matched = false, needsRehash = false)
            if (iterations < 10_000) {
                return PasswordVerifyResult(matched = false, needsRehash = false)
            }
            val salt = runCatching { Base64.decode(parts[3], Base64.NO_WRAP) }.getOrNull()
                ?: return PasswordVerifyResult(matched = false, needsRehash = false)
            val expected = runCatching { Base64.decode(parts[4], Base64.NO_WRAP) }.getOrNull()
                ?: return PasswordVerifyResult(matched = false, needsRehash = false)
            val actual = deriveKey(candidate.toCharArray(), salt, iterations)
            val equal = MessageDigest.isEqual(actual, expected)
            return PasswordVerifyResult(
                matched = equal,
                needsRehash = equal && iterations < DEFAULT_ITERATIONS
            )
        }

        // Legacy plaintext credential verification path (only for non-hashed legacy records)
        val candidateBytes = candidate.toByteArray(StandardCharsets.UTF_8)
        val storedBytes = stored.toByteArray(StandardCharsets.UTF_8)
        val legacyMatched = MessageDigest.isEqual(candidateBytes, storedBytes)
        return PasswordVerifyResult(
            matched = legacyMatched,
            needsRehash = legacyMatched
        )
    }

    fun validateNewPassword(password: String): String? = when {
        password.isBlank() -> "كلمة المرور مطلوبة"
        password.length < 6 -> "يجب أن تكون كلمة المرور 6 أحرف على الأقل"
        password.length > 128 -> "كلمة المرور طويلة جداً"
        else -> null
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
