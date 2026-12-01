package com.example.data.network

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.local.AppDatabase
import com.example.data.local.AppGeneralSettings
import com.example.data.local.BackupManager
import com.example.data.local.BackupRestoreRepository
import com.example.data.local.FullBackupPayload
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
    val localServer = LocalAccountingApiServer { AppDatabase.getInstance(context) }
    val backupManager = BackupManager(context)

    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC })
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
    val customUrlFlow: Flow<String> = context.dataStore.data.map { it[customUrlKey] ?: "http://10.0.2.2:3000/api/v1/" }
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

    @Volatile
    private var cachedUrl: String? = null
    @Volatile
    private var cachedService: AccountingApiService? = null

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

    suspend fun setApiConfig(mode: String, customUrl: String) {
        val normalized = if (customUrl.endsWith("/")) customUrl else "$customUrl/"
        context.dataStore.edit {
            it[modeKey] = mode
            it[customUrlKey] = normalized
        }
        cachedUrl = null
        cachedService = null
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
        val current = generalSettingsFlow.first()
        val timestamp = backupManager.exportToUri(uri, current)
        context.dataStore.edit { it[lastBackupAtKey] = timestamp }
        return timestamp
    }

    suspend fun restoreBackup(uri: Uri): FullBackupPayload {
        val payload = backupManager.restoreFromUri(uri)
        saveGeneralSettings(payload.settings)
        return payload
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
