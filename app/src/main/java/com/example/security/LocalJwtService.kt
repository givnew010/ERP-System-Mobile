package com.example.security

import android.util.Base64
import com.example.data.local.UserEntity
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@JsonClass(generateAdapter = true)
data class JwtHeader(
    val alg: String,
    val typ: String
)

@JsonClass(generateAdapter = true)
data class JwtClaims(
    val iss: String,
    val aud: String,
    val sub: String,
    val username: String,
    val role: String,
    val branchId: Int? = null,
    val ver: Int = 1,
    val jti: String,
    val iat: Long,
    val nbf: Long,
    val exp: Long
) {
    val userId: Int? get() = sub.toIntOrNull()
}

sealed class JwtValidationResult {
    data class Valid(val claims: JwtClaims) : JwtValidationResult()
    data class Invalid(val reason: String) : JwtValidationResult()
}

class LocalJwtService(
    private val secretProvider: () -> ByteArray = {
        ByteArray(32).also { SecureRandom().nextBytes(it) }
    },
    private val clockEpochSec: () -> Long = { System.currentTimeMillis() / 1000L }
) {
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val headerAdapter = moshi.adapter(JwtHeader::class.java)
    private val claimsAdapter = moshi.adapter(JwtClaims::class.java)

    @Volatile
    private var cachedSecret: ByteArray? = null

    private fun signingKey(): ByteArray {
        cachedSecret?.let { if (it.size >= 32) return it }
        val resolved = secretProvider()
        require(resolved.size >= 32) { "JWT signing key must be at least 256 bits" }
        cachedSecret = resolved
        return resolved
    }

    fun issueToken(
        user: UserEntity,
        ttlSeconds: Long = DEFAULT_TTL_SECONDS,
        notBeforeOffsetSec: Long = 0L
    ): Pair<String, JwtClaims> {
        val now = clockEpochSec()
        val claims = JwtClaims(
            iss = ISSUER,
            aud = AUDIENCE,
            sub = user.id.toString(),
            username = user.username,
            role = user.roleName,
            branchId = user.branchId,
            ver = user.tokenVersion,
            jti = UUID.randomUUID().toString(),
            iat = now,
            nbf = now + notBeforeOffsetSec,
            exp = now + ttlSeconds
        )
        val headerB64 = b64UrlEncode(headerAdapter.toJson(JwtHeader(alg = "HS256", typ = "JWT")).toByteArray(StandardCharsets.UTF_8))
        val payloadB64 = b64UrlEncode(claimsAdapter.toJson(claims).toByteArray(StandardCharsets.UTF_8))
        val signingInput = "$headerB64.$payloadB64"
        val sig = signHmacSha256(signingInput.toByteArray(StandardCharsets.US_ASCII))
        val token = "$signingInput.${b64UrlEncode(sig)}"
        return token to claims
    }

    fun verifyToken(token: String, clockSkewSec: Long = 30L): JwtValidationResult {
        if (token.isBlank()) return JwtValidationResult.Invalid("رمز المصادقة مفقود")
        val parts = token.trim().split(".")
        if (parts.size != 3 || parts.any { it.isBlank() }) {
            return JwtValidationResult.Invalid("صيغة رمز المصادقة غير صالحة")
        }

        val header = runCatching {
            val bytes = b64UrlDecode(parts[0])
            headerAdapter.fromJson(String(bytes, StandardCharsets.UTF_8))
        }.getOrNull() ?: return JwtValidationResult.Invalid("ترويسة الرمز غير صالحة")

        if (header.alg != "HS256" || !header.typ.equals("JWT", ignoreCase = true)) {
            return JwtValidationResult.Invalid("خوارزمية التوقيع غير معتمدة")
        }

        val signingInput = "${parts[0]}.${parts[1]}"
        val actualSig = signHmacSha256(signingInput.toByteArray(StandardCharsets.US_ASCII))
        val candidateSig = runCatching { b64UrlDecode(parts[2]) }.getOrNull()
            ?: return JwtValidationResult.Invalid("توقيع الرمز تالف")

        if (!MessageDigest.isEqual(actualSig, candidateSig)) {
            return JwtValidationResult.Invalid("توقيع رمز المصادقة غير صحيح")
        }

        val claims = runCatching {
            val bytes = b64UrlDecode(parts[1])
            claimsAdapter.fromJson(String(bytes, StandardCharsets.UTF_8))
        }.getOrNull() ?: return JwtValidationResult.Invalid("محتوى الرمز غير صالح")

        if (claims.iss != ISSUER || claims.aud != AUDIENCE) {
            return JwtValidationResult.Invalid("جهة إصدار الرمز غير موثوقة")
        }
        if (claims.userId == null || claims.userId!! <= 0 || claims.jti.isBlank()) {
            return JwtValidationResult.Invalid("بيانات المستخدم في الرمز غير مكتملة")
        }

        val now = clockEpochSec()
        if (now + clockSkewSec < claims.nbf) {
            return JwtValidationResult.Invalid("الرمز غير ساري المفعول بعد")
        }
        if (now - clockSkewSec >= claims.exp) {
            return JwtValidationResult.Invalid("انتهت صلاحية جلسة الدخول")
        }

        return JwtValidationResult.Valid(claims)
    }

    fun peekClaimsUnsafeForClientExpiry(token: String): JwtClaims? {
        val parts = token.trim().split(".")
        if (parts.size != 3) return null
        return runCatching {
            val bytes = b64UrlDecode(parts[1])
            claimsAdapter.fromJson(String(bytes, StandardCharsets.UTF_8))
        }.getOrNull()
    }

    private fun signHmacSha256(data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(signingKey(), "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun b64UrlEncode(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun b64UrlDecode(text: String): ByteArray =
        Base64.decode(text, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    companion object {
        const val ISSUER = "almizan-erp-local"
        const val AUDIENCE = "almizan-erp-mobile"
        const val DEFAULT_TTL_SECONDS = 12L * 3600L // 12 hours
    }
}
