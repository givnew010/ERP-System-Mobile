package com.example.data.network

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.local.AppDatabase
import com.example.data.server.ApiRequestLog
import com.example.data.server.LocalAccountingApiServer
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

private val Context.dataStore by preferencesDataStore(name = "almizan_settings")

class AccountingRepository(private val context: Context) {
    private val db = AppDatabase.getInstance(context)
    val localServer = LocalAccountingApiServer(db)

    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC })
        .build()

    private val customUrlKey = stringPreferencesKey("external_api_url")
    private val modeKey = stringPreferencesKey("api_mode") // "local" | "external"

    val apiModeFlow: Flow<String> = context.dataStore.data.map { it[modeKey] ?: "local" }
    val customUrlFlow: Flow<String> = context.dataStore.data.map { it[customUrlKey] ?: "http://10.0.2.2:3000/api/v1/" }
    val serverRunningFlow: StateFlow<Boolean> = localServer.isRunning
    val apiLogsFlow: StateFlow<List<ApiRequestLog>> = localServer.logs

    @Volatile
    private var cachedUrl: String? = null
    @Volatile
    private var cachedService: AccountingApiService? = null

    init {
        localServer.start()
    }

    suspend fun setApiConfig(mode: String, customUrl: String) {
        val normalized = if (customUrl.endsWith("/")) customUrl else "$customUrl/"
        context.dataStore.edit {
            it[modeKey] = mode
            it[customUrlKey] = normalized
        }
        cachedUrl = null
        cachedService = null
    }

    suspend fun activeBaseUrl(): String {
        val mode = apiModeFlow.first()
        return if (mode == "external") {
            customUrlFlow.first()
        } else {
            var retries = 0
            while (!localServer.isRunning.value && retries < 30) {
                delay(50)
                retries++
            }
            localServer.baseUrl
        }
    }

    suspend fun api(): AccountingApiService {
        val base = activeBaseUrl()
        val existing = cachedService
        if (existing != null && cachedUrl == base) return existing
        val service = Retrofit.Builder()
            .baseUrl(base)
            .client(okHttp)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(AccountingApiService::class.java)
        cachedUrl = base
        cachedService = service
        return service
    }

    fun parseError(t: Throwable): String {
        if (t is HttpException) {
            val body = t.response()?.errorBody()?.string()
            if (!body.isNullOrBlank()) {
                runCatching {
                    moshi.adapter(ApiStatusResponse::class.java).fromJson(body)?.message
                }.getOrNull()?.let { if (it.isNotBlank()) return it }
            }
            return "خطأ من الخادم (${t.code()})"
        }
        return t.message ?: "حدث خطأ غير متوقع"
    }
}
