package com.example.data.local

import android.content.Context
import android.net.Uri
import com.example.data.server.LocalAccountingApiServer
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

class BackupRestoreRepository(
    private val context: Context,
    private val localServer: LocalAccountingApiServer,
    private val readGeneralSettings: suspend () -> AppGeneralSettings,
    private val saveGeneralSettings: suspend (AppGeneralSettings) -> Unit,
    private val updateLastBackupAt: suspend (String) -> Unit,
    private val readHistoryJson: suspend () -> String,
    private val saveHistoryJson: suspend (String) -> Unit,
    private val historyJsonFlow: Flow<String>,
    private val onDatabaseReinitialized: () -> Unit = {},
    availableSpaceProvider: (File) -> Long = { dir ->
        val target = if (dir.exists()) dir else (dir.parentFile ?: context.filesDir)
        target.usableSpace
    }
) {
    val sqliteBackupManager = SqliteBackupManager(context, availableSpaceProvider)
    val jsonBackupManager = JsonBackupManager(context, sqliteBackupManager)

    private val maintenanceMutex = Mutex()
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val historyListType = Types.newParameterizedType(List::class.java, BackupHistoryEntry::class.java)
    private val historyAdapter = moshi.adapter<List<BackupHistoryEntry>>(historyListType)

    private val safetyRefreshTick = MutableStateFlow(0L)

    val backupHistoryFlow: Flow<List<BackupHistoryEntry>> = combine(
        historyJsonFlow,
        safetyRefreshTick
    ) { json, _ ->
        val persisted = decodeHistory(json)
        val safety = sqliteBackupManager.listSafetyBackups()
        (persisted + safety).distinctBy { it.id }.sortedByDescending { it.createdAt }
    }

    fun generateSqliteBackupFileName(): String = sqliteBackupManager.generateBackupFileName()
    fun generateJsonBackupFileName(): String = jsonBackupManager.generateBackupFileName()

    suspend fun getDatabaseInfo(): DatabaseInfoSnapshot {
        val lastAt = readGeneralSettings().lastBackupAt
        return sqliteBackupManager.getDatabaseInfo(lastAt)
    }

    suspend fun createFullSqliteBackup(
        destinationUri: Uri,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): SqliteBackupResult = maintenanceMutex.withLock {
        val wasRunning = localServer.isRunning.value
        val suggestedName = sqliteBackupManager.generateBackupFileName()
        if (wasRunning) {
            onProgress("جارٍ إيقاف العمليات النشطة مؤقتاً لتجهيز لقطة متسقة...")
            localServer.stopAndAwait()
        }
        return@withLock try {
            val result = sqliteBackupManager.createFullBackupToUri(
                destinationUri = destinationUri,
                suggestedFileName = suggestedName,
                onProgress = onProgress,
                faultHook = faultHook
            )
            updateLastBackupAt(result.createdAt)
            tryPersistUriPermission(destinationUri)
            appendHistoryEntry(
                BackupHistoryEntry(
                    id = UUID.randomUUID().toString(),
                    fileName = result.fileName,
                    backupType = BackupType.SQLITE_FULL.name,
                    createdAt = result.createdAt,
                    fileSizeBytes = result.fileSizeBytes,
                    sha256 = result.sha256,
                    validationStatus = BackupValidationStatus.VALID.name,
                    uriString = result.uriString,
                    notes = "نسخة SQLite كاملة (إصدار ${result.databaseVersion} • ${result.tableCount} جدولاً)"
                )
            )
            result
        } finally {
            if (wasRunning) {
                localServer.startAndAwait()
            }
            onDatabaseReinitialized()
        }
    }

    suspend fun inspectSqliteBackup(uri: Uri): SqliteBackupInspection {
        tryPersistUriPermission(uri)
        return sqliteBackupManager.inspectBackupUri(uri)
    }

    suspend fun inspectLocalSqliteFile(file: File): SqliteBackupInspection {
        return sqliteBackupManager.inspectSqliteFile(file, file.name)
    }

    suspend fun restoreSqliteBackup(
        inspection: SqliteBackupInspection,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): SqliteRestoreResult = maintenanceMutex.withLock {
        val wasRunning = localServer.isRunning.value
        try {
            val result = sqliteBackupManager.restoreFromValidatedFile(
                backupFile = inspection.stagingFile,
                displayName = inspection.displayName,
                stopServer = { localServer.stopAndAwait() },
                startServer = {
                    if (wasRunning) localServer.startAndAwait() else true
                },
                onProgress = onProgress,
                faultHook = faultHook
            )
            onDatabaseReinitialized()
            safetyRefreshTick.value = System.nanoTime()
            result
        } finally {
            if (inspection.stagingFile.parentFile?.name == "sqlite_backup_staging" && inspection.stagingFile.exists()) {
                inspection.stagingFile.delete()
            }
        }
    }

    suspend fun exportJsonBackup(
        destinationUri: Uri,
        encryptionPassphrase: String? = null,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): JsonBackupResult = maintenanceMutex.withLock {
        val currentSettings = readGeneralSettings()
        val suggestedName = jsonBackupManager.generateBackupFileName()
        val result = jsonBackupManager.exportToUri(
            destinationUri = destinationUri,
            currentSettings = currentSettings,
            suggestedFileName = suggestedName,
            encryptionPassphrase = encryptionPassphrase,
            onProgress = onProgress,
            faultHook = faultHook
        )
        updateLastBackupAt(result.createdAt)
        tryPersistUriPermission(destinationUri)
        appendHistoryEntry(
            BackupHistoryEntry(
                id = UUID.randomUUID().toString(),
                fileName = result.fileName,
                backupType = BackupType.JSON_FULL.name,
                createdAt = result.createdAt,
                fileSizeBytes = result.fileSizeBytes,
                sha256 = result.sha256,
                validationStatus = BackupValidationStatus.VALID.name,
                uriString = result.uriString,
                notes = if (!encryptionPassphrase.isNullOrBlank()) {
                    "نسخة JSON مشفرة AES-256 (${result.tableCount} جدولاً • ${result.totalRecords} سجل)"
                } else {
                    "نسخة JSON (${result.tableCount} جدولاً • ${result.totalRecords} سجل)"
                }
            )
        )
        result
    }

    suspend fun inspectJsonBackup(uri: Uri, decryptionPassphrase: String? = null): JsonBackupInspection {
        tryPersistUriPermission(uri)
        return jsonBackupManager.inspectJsonUri(uri, decryptionPassphrase)
    }

    suspend fun importJsonBackup(
        inspection: JsonBackupInspection,
        strategy: JsonImportStrategy,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): JsonImportResult = maintenanceMutex.withLock {
        val envelope = inspection.envelope
            ?: throw IllegalArgumentException(inspection.errorMessage ?: "ملف JSON غير صالح")
        val wasRunning = localServer.isRunning.value
        val result = jsonBackupManager.importEnvelope(
            envelope = envelope,
            strategy = strategy,
            stopServer = { localServer.stopAndAwait() },
            startServer = {
                if (wasRunning) localServer.startAndAwait() else true
            },
            onProgress = onProgress,
            faultHook = faultHook
        )
        if (strategy == JsonImportStrategy.FULL_RESTORE && envelope.settings != null) {
            saveGeneralSettings(envelope.settings)
        }
        onDatabaseReinitialized()
        safetyRefreshTick.value = System.nanoTime()
        result
    }

    suspend fun removeHistoryMetadata(id: String) {
        val list = decodeHistory(readHistoryJson()).filterNot { it.id == id }
        saveHistoryJson(historyAdapter.toJson(list))
        safetyRefreshTick.value = System.nanoTime()
    }

    private fun tryPersistUriPermission(uri: Uri) {
        runCatching {
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }.onFailure {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    private suspend fun appendHistoryEntry(entry: BackupHistoryEntry) {
        val current = decodeHistory(readHistoryJson())
        val updated = (listOf(entry) + current).take(30)
        saveHistoryJson(historyAdapter.toJson(updated))
        safetyRefreshTick.value = System.nanoTime()
    }

    private fun decodeHistory(json: String): List<BackupHistoryEntry> {
        if (json.isBlank()) return emptyList()
        return runCatching { historyAdapter.fromJson(json) }.getOrNull().orEmpty()
    }
}
