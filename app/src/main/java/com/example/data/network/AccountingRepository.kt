package com.example.data.network

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.example.data.local.AppDatabase
import com.example.data.local.AppGeneralSettings
import com.example.data.local.BackupManager
import com.example.data.local.BackupRestoreRepository
import com.example.data.local.BigDecimalJsonAdapter
import com.example.data.local.FullBackupPayload
import com.example.data.server.AccountingEngine
import com.example.data.server.LocalAccountingApiServer
import com.example.security.AuthInterceptor
import com.example.security.EncryptedSessionStore
import com.example.security.LocalJwtService
import com.example.security.PersistedAuthSession
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONObject
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.Locale
import java.util.concurrent.TimeUnit

import javax.crypto.SecretKey

private val Context.dataStore by preferencesDataStore(name = "almizan_settings")

class AccountingRepository internal constructor(
    private val context: Context,
    overrideSessionKey: SecretKey?
) {
    constructor(context: Context) : this(context, null)

    val sessionStore = EncryptedSessionStore(context, overrideSessionKey)
    val localServer = LocalAccountingApiServer(
        dbProvider = { AppDatabase.getInstance(context) },
        jwtSecretProvider = { sessionStore.getOrCreateJwtSigningKey() }
    )
    val backupManager = BackupManager(context)

    @Volatile
    private var currentToken: String? = null

    val sessionExpiredFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val forbiddenFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)

    @Volatile
    private var cachedUrl: String? = null
    @Volatile
    private var cachedService: AccountingApiService? = null

    private val moshi: Moshi = Moshi.Builder()
        .add(BigDecimalJsonAdapter())
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val authInterceptor = AuthInterceptor(
        tokenProvider = { currentToken },
        trustedBaseUrlProvider = { cachedUrl },
        onAuthError = { code, message ->
            if (code == 401) {
                currentToken = null
                sessionStore.clearSession()
                sessionExpiredFlow.tryEmit(message)
            } else if (code == 403) {
                forbiddenFlow.tryEmit(message)
            }
        }
    )

    private val loggingInterceptor = HttpLoggingInterceptor().apply {
        redactHeader("Authorization")
        redactHeader("Cookie")
        redactHeader("Set-Cookie")
        level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
    }

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .addInterceptor(authInterceptor)
        .addInterceptor(loggingInterceptor)
        .build()

    private val customUrlKey = stringPreferencesKey("external_api_url")
    private val modeKey = stringPreferencesKey("api_mode") // "local" | "external"
    private val companyNameKey = stringPreferencesKey("company_name")
    private val taxNumberKey = stringPreferencesKey("company_tax_number")
    private val companyPhoneKey = stringPreferencesKey("company_phone")
    private val companyAddressKey = stringPreferencesKey("company_address")
    private val themeModeKey = stringPreferencesKey("theme_mode")
    private val defaultBranchIdKey = intPreferencesKey("default_branch_id")
    private val defaultWarehouseIdKey = intPreferencesKey("default_warehouse_id")
    private val defaultCurrencyIdKey = intPreferencesKey("default_currency_id")
    private val lastBackupAtKey = stringPreferencesKey("last_backup_at")
    private val backupHistoryJsonKey = stringPreferencesKey("backup_history_json")

    val apiModeFlow: Flow<String> = context.dataStore.data.map { it[modeKey] ?: "local" }
    val customUrlFlow: Flow<String> = context.dataStore.data.map {
        it[customUrlKey] ?: DEFAULT_EXTERNAL_API_URL
    }
    val serverRunningFlow: StateFlow<Boolean> = localServer.isRunning

    val generalSettingsFlow: Flow<AppGeneralSettings> = context.dataStore.data.map { prefs ->
        AppGeneralSettings(
            companyName = prefs[companyNameKey] ?: "نظام البسيط المحاسبي والمخزني",
            taxNumber = prefs[taxNumberKey] ?: "",
            companyPhone = prefs[companyPhoneKey] ?: "",
            companyAddress = prefs[companyAddressKey] ?: "",
            themeMode = prefs[themeModeKey] ?: "system",
            defaultBranchId = prefs[defaultBranchIdKey] ?: 1,
            defaultWarehouseId = prefs[defaultWarehouseIdKey] ?: 1,
            defaultCurrencyId = prefs[defaultCurrencyIdKey] ?: 1,
            lastBackupAt = prefs[lastBackupAtKey] ?: ""
        )
    }

    val backupRestoreRepository: BackupRestoreRepository = BackupRestoreRepository(
        context = context,
        localServer = localServer,
        readGeneralSettings = { generalSettingsFlow.first() },
        saveGeneralSettings = { saveGeneralSettings(it) },
        updateLastBackupAt = { ts -> context.dataStore.edit { it[lastBackupAtKey] = ts } },
        readHistoryJson = { context.dataStore.data.map { it[backupHistoryJsonKey] ?: "" }.first() },
        saveHistoryJson = { json -> context.dataStore.edit { it[backupHistoryJsonKey] = json } },
        historyJsonFlow = context.dataStore.data.map { it[backupHistoryJsonKey] ?: "" },
        onDatabaseReinitialized = {
            cachedUrl = null
            cachedService = null
        }
    )

    init {
        localServer.start()
    }

    fun setAuthToken(token: String?) {
        currentToken = token?.trim()?.takeIf { it.isNotBlank() }
    }

    fun currentAuthToken(): String? = currentToken

    suspend fun persistSession(token: String, user: UserDto, expiresAtEpochSec: Long?) {
        val cleanToken = token.trim()
        val mode = apiModeFlow.first()
        val resolvedExp = expiresAtEpochSec
            ?: localServer.jwtService.peekClaimsUnsafeForClientExpiry(cleanToken)?.exp
            ?: ((System.currentTimeMillis() / 1000L) + LocalJwtService.DEFAULT_TTL_SECONDS)
        setAuthToken(cleanToken)
        sessionStore.saveSession(
            PersistedAuthSession(
                token = cleanToken,
                user = user,
                expiresAtEpochSec = resolvedExp,
                apiMode = mode
            )
        )
    }

    suspend fun restoreSessionIfValid(): PersistedAuthSession? {
        val saved = sessionStore.loadValidSession() ?: return null
        val currentMode = apiModeFlow.first()
        if (saved.apiMode != currentMode) {
            sessionStore.clearSession()
            setAuthToken(null)
            return null
        }
        setAuthToken(saved.token)
        return saved
    }

    suspend fun logoutCurrentSession() {
        val activeToken = currentToken
        if (!activeToken.isNullOrBlank()) {
            runCatching { api().logout() }
        }
        currentToken = null
        sessionStore.clearSession()
    }

    suspend fun isExternalMode(): Boolean = apiModeFlow.first() == "external"

    fun validateAndNormalizeExternalUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val parsed = trimmed.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("رابط الخادم الخارجي غير صالح")
        val scheme = parsed.scheme.lowercase(Locale.US)
        val host = parsed.host.lowercase(Locale.US)
        val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
        val isDebugEmulatorHost = BuildConfig.DEBUG && host == "10.0.2.2"
        if (scheme != "https" && !(scheme == "http" && (isLoopback || isDebugEmulatorHost))) {
            throw IllegalArgumentException("يجب استخدام بروتوكول HTTPS للاتصال بالخوادم الخارجية")
        }
        return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
    }

    suspend fun testExternalConnection(rawUrl: String): ConnectionCheckResult {
        val normalized = runCatching { validateAndNormalizeExternalUrl(rawUrl) }
            .getOrElse { err ->
                return ConnectionCheckResult(
                    ok = false,
                    message = err.message ?: "رابط الخادم الخارجي غير صالح"
                )
            }

        return withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            try {
                val probeClient = OkHttpClient.Builder()
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
                val probeApi = Retrofit.Builder()
                    .baseUrl(normalized)
                    .client(probeClient)
                    .addConverterFactory(MoshiConverterFactory.create(moshi))
                    .build()
                    .create(AccountingApiService::class.java)
                val health = probeApi.checkHealth()
                val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                if (health.ok || health.status.equals("ok", ignoreCase = true)) {
                    val dbInfo = health.database.takeIf { it.isNotBlank() } ?: "connected"
                    val svcInfo = health.service.takeIf { it.isNotBlank() } ?: "AlMizan API"
                    ConnectionCheckResult(
                        ok = true,
                        message = "الاتصال بالخادم ناجح ($svcInfo • قاعدة البيانات: $dbInfo • ${elapsed}ms)",
                        service = health.service,
                        version = health.version,
                        database = health.database,
                        latencyMs = elapsed
                    )
                } else {
                    ConnectionCheckResult(
                        ok = false,
                        message = "استجاب الخادم ولكن الخدمة غير جاهزة (${health.status} / ${health.database})",
                        service = health.service,
                        version = health.version,
                        database = health.database,
                        latencyMs = elapsed
                    )
                }
            } catch (t: Throwable) {
                val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                ConnectionCheckResult(
                    ok = false,
                    message = "فشل الاتصال بالخادم الخارجي: ${parseError(t)}",
                    latencyMs = elapsed
                )
            }
        }
    }

    suspend fun setApiConfig(mode: String, customUrl: String, actorUsername: String = "system") {
        val cleanMode = if (mode == "external") "external" else "local"
        val prevMode = apiModeFlow.first()
        val prevUrl = customUrlFlow.first()
        val normalized = if (cleanMode == "external") {
            validateAndNormalizeExternalUrl(customUrl)
        } else {
            val trimmed = customUrl.trim().ifBlank { DEFAULT_EXTERNAL_API_URL }
            if (trimmed.endsWith("/")) trimmed else "$trimmed/"
        }

        context.dataStore.edit {
            it[modeKey] = cleanMode
            it[customUrlKey] = normalized
        }
        if (prevMode != cleanMode || (cleanMode == "external" && prevUrl != normalized)) {
            currentToken = null
            sessionStore.clearSession()
        }
        cachedUrl = null
        cachedService = null

        runCatching {
            AccountingEngine(AppDatabase.getInstance(context)).audit(
                table = "SecurityConfig",
                action = "SECURITY_CONFIG_CHANGE",
                summary = "تحديث إعدادات الاتصال بالخادم إلى وضع $cleanMode",
                userName = actorUsername
            )
        }
    }

    suspend fun saveGeneralSettings(settings: AppGeneralSettings) {
        context.dataStore.edit { prefs ->
            prefs[companyNameKey] = settings.companyName.trim().ifBlank { "نظام البسيط المحاسبي والمخزني" }
            prefs[taxNumberKey] = settings.taxNumber.trim()
            prefs[companyPhoneKey] = settings.companyPhone.trim()
            prefs[companyAddressKey] = settings.companyAddress.trim()
            prefs[themeModeKey] = settings.themeMode
            prefs[defaultBranchIdKey] = settings.defaultBranchId
            prefs[defaultWarehouseIdKey] = settings.defaultWarehouseId
            prefs[defaultCurrencyIdKey] = settings.defaultCurrencyId
            if (settings.lastBackupAt.isNotBlank()) {
                prefs[lastBackupAtKey] = settings.lastBackupAt
            }
        }
    }

    suspend fun exportBackup(uri: Uri): String {
        check(!isExternalMode()) {
            "النسخ الاحتياطي المحلي متاح في الوضع المحلي فقط. في وضع الخادم الخارجي تُدار النسخ الاحتياطية على الخادم."
        }
        val current = generalSettingsFlow.first()
        val timestamp = backupManager.exportToUri(uri, current)
        context.dataStore.edit { it[lastBackupAtKey] = timestamp }
        return timestamp
    }

    suspend fun restoreBackup(uri: Uri): FullBackupPayload {
        check(!isExternalMode()) {
            "استعادة النسخ الاحتياطية المحلية متاحة في الوضع المحلي فقط ولا تنطبق على الخادم الخارجي."
        }
        val payload = backupManager.restoreFromUri(uri)
        saveGeneralSettings(payload.settings)
        return payload
    }

    suspend fun activeBaseUrl(): String {
        val mode = apiModeFlow.first()
        return if (mode == "external") {
            validateAndNormalizeExternalUrl(customUrlFlow.first())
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
        cachedUrl = base
        val service = Retrofit.Builder()
            .baseUrl(base)
            .client(okHttp)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(AccountingApiService::class.java)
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
                runCatching {
                    JSONObject(body).optString("error")
                }.getOrNull()?.let { if (it.isNotBlank()) return it }
            }
            return "خطأ من الخادم (${t.code()})"
        }
        return t.message ?: "حدث خطأ غير متوقع"
    }

    companion object {
        const val DEFAULT_EXTERNAL_API_URL = "https://10.0.2.2:3443/api/v1/"
    }
}
