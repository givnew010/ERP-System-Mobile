package com.example.security

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

class AuthInterceptor(
    private val tokenProvider: () -> String?,
    private val trustedBaseUrlProvider: () -> String?,
    private val onAuthError: (statusCode: Int, message: String) -> Unit
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val encodedPath = original.url.encodedPath
        val isPublicEndpoint = encodedPath.endsWith("/auth/login") ||
            encodedPath.endsWith("/health") ||
            encodedPath == "/health"

        val token = tokenProvider()?.trim().orEmpty()
        val trustedBase = trustedBaseUrlProvider()?.toHttpUrlOrNull()

        val sameOriginAsTrusted = trustedBase != null &&
            original.url.scheme == trustedBase.scheme &&
            original.url.host == trustedBase.host &&
            original.url.port == trustedBase.port

        val request = if (!isPublicEndpoint && token.isNotBlank() && sameOriginAsTrusted) {
            original.newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
        } else {
            original
        }

        val response = chain.proceed(request)

        if (!isPublicEndpoint) {
            when (response.code) {
                401 -> if (token.isNotBlank()) {
                    onAuthError(401, "انتهت صلاحية الجلسة أو تم إلغاء التوكن، يرجى تسجيل الدخول مجدداً")
                }
                403 -> onAuthError(403, "ليس لديك صلاحية تنفيذ هذا الإجراء من الخادم")
            }
        }
        return response
    }
}
