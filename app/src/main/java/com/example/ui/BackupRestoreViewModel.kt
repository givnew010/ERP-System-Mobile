package com.example.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.BackupHistoryEntry
import com.example.data.local.BackupRestoreRepository
import com.example.data.local.DatabaseInfoSnapshot
import com.example.data.local.JsonBackupInspection
import com.example.data.local.JsonImportStrategy
import com.example.data.local.SqliteBackupInspection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class BackupRestoreUiState(
    val dbInfo: DatabaseInfoSnapshot = DatabaseInfoSnapshot(),
    val isBusy: Boolean = false,
    val currentOperation: String = "",
    val successMessage: String? = null,
    val errorMessage: String? = null,
    val lastResultTitle: String? = null,
    val lastResultDetails: List<Pair<String, String>> = emptyList(),
    val lastConflictWarnings: List<String> = emptyList(),
    val pendingSqliteInspection: SqliteBackupInspection? = null,
    val pendingJsonInspection: JsonBackupInspection? = null,
    val pendingEncryptedJsonUri: Uri? = null,
    val pendingDecryptionError: String? = null,
    val inspectedHistoryEntry: BackupHistoryEntry? = null
)

class BackupRestoreViewModel(
    private val repo: BackupRestoreRepository,
    private val onDatabaseChanged: () -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(BackupRestoreUiState())
    val uiState: StateFlow<BackupRestoreUiState> = _uiState.asStateFlow()

    val history: StateFlow<List<BackupHistoryEntry>> = repo.backupHistoryFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    init {
        refreshDatabaseInfo()
    }

    fun clearMessages() {
        _uiState.update { it.copy(successMessage = null, errorMessage = null) }
    }

    fun suggestedSqliteFileName(): String = repo.generateSqliteBackupFileName()
    fun suggestedJsonFileName(): String = repo.generateJsonBackupFileName()

    fun refreshDatabaseInfo() {
        viewModelScope.launch {
            runCatching { repo.getDatabaseInfo() }
                .onSuccess { info -> _uiState.update { it.copy(dbInfo = info) } }
                .onFailure { t -> _uiState.update { it.copy(errorMessage = t.message ?: "تعذر قراءة معلومات قاعدة البيانات") } }
        }
    }

    fun createFullSqliteBackup(uri: Uri) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    currentOperation = "جارٍ تجهيز النسخة الاحتياطية الكاملة لقاعدة البيانات...",
                    successMessage = null,
                    errorMessage = null,
                    lastConflictWarnings = emptyList()
                )
            }
            runCatching {
                repo.createFullSqliteBackup(uri) { step ->
                    _uiState.update { it.copy(currentOperation = step) }
                }
            }.onSuccess { result ->
                val info = runCatching { repo.getDatabaseInfo() }.getOrDefault(_uiState.value.dbInfo)
                _uiState.update {
                    it.copy(
                        dbInfo = info,
                        isBusy = false,
                        currentOperation = "",
                        successMessage = "تم إنشاء النسخة الاحتياطية الكاملة والتحقق من سلامتها بنجاح",
                        lastResultTitle = "نتيجة النسخ الاحتياطي الكامل (SQLite)",
                        lastResultDetails = listOf(
                            "اسم الملف" to result.fileName,
                            "تاريخ الإنشاء" to result.createdAt,
                            "الحجم" to formatBytes(result.fileSizeBytes),
                            "عدد الجداول" to result.tableCount.toString(),
                            "إصدار القاعدة" to result.databaseVersion.toString(),
                            "فحص السلامة" to result.integrityMessage.uppercase(),
                            "SHA-256" to result.sha256.take(16) + "..."
                        )
                    )
                }
            }.onFailure { t ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        currentOperation = "",
                        errorMessage = t.message ?: "فشل إنشاء النسخة الاحتياطية الكاملة"
                    )
                }
            }
        }
    }

    fun inspectSqliteForRestore(uri: Uri) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    currentOperation = "جارٍ فحص سلامة وتوافق ملف SQLite المحدد...",
                    successMessage = null,
                    errorMessage = null
                )
            }
            val inspection = repo.inspectSqliteBackup(uri)
            if (!inspection.integrityOk || !inspection.isCompatible) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        currentOperation = "",
                        pendingSqliteInspection = null,
                        errorMessage = inspection.errorMessage ?: "ملف النسخة الاحتياطية غير صالح أو تالف"
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        currentOperation = "",
                        pendingSqliteInspection = inspection
                    )
                }
            }
        }
    }

    fun inspectLocalSqliteForRestore(file: File) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    currentOperation = "جارٍ فحص سلامة النسخة المحلية...",
                    successMessage = null,
                    errorMessage = null
                )
            }
            val inspection = repo.inspectLocalSqliteFile(file)
            if (!inspection.integrityOk || !inspection.isCompatible) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        currentOperation = "",
                        pendingSqliteInspection = null,
                        errorMessage = inspection.errorMessage ?: "ملف النسخة غير صالح"
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        currentOperation = "",
                        pendingSqliteInspection = inspection
                    )
                }
            }
        }
    }

    fun cancelPendingSqliteRestore() {
        val pending = _uiState.value.pendingSqliteInspection
        if (pending != null && pending.stagingFile.parentFile?.name == "sqlite_backup_staging") {
            runCatching { pending.stagingFile.delete() }
        }
        _uiState.update { it.copy(pendingSqliteInspection = null) }
    }

    fun confirmSqliteRestore() {
        val inspection = _uiState.value.pendingSqliteInspection ?: return
        _uiState.update {
            it.copy(
                pendingSqliteInspection = null,
                isBusy = true,
                currentOperation = "جارٍ بدء استعادة قاعدة البيانات بأمان...",
                successMessage = null,
                errorMessage = null,
                lastConflictWarnings = emptyList()
            )
        }
        viewModelScope.launch {
            runCatching {
                repo.restoreSqliteBackup(inspection) { step ->
                    _uiState.update { it.copy(currentOperation = step) }
                }
            }.onSuccess { result ->
                val info = runCatching { repo.getDatabaseInfo() }.getOrDefault(_uiState.value.dbInfo)
                onDatabaseChanged()
                _uiState.update {
                    it.copy(
                        dbInfo = info,
                        isBusy = false,
                        currentOperation = "",
                        successMessage = "تمت استعادة قاعدة البيانات بنجاح وإعادة تشغيل الخادم المحلي",
                        lastResultTitle = "نتيجة استعادة قاعدة البيانات (SQLite)",
                        lastResultDetails = listOf(
                            "المصدر" to result.restoredFromName,
                            "تاريخ الاستعادة" to result.restoredAt,
                            "فحص السلامة" to if (result.integrityOk) "OK" else "فشل",
                            "الجداول المستعادة" to result.tableCount.toString(),
                            "حالة الخادم المحلي" to if (result.serverRestarted) "متصل ويعمل" else "متوقف",
                            "SHA-256" to result.sha256.take(16) + "...",
                            "نسخة الأمان" to File(result.safetyBackupPath).name
                        )
                    )
                }
            }.onFailure { t ->
                val info = runCatching { repo.getDatabaseInfo() }.getOrDefault(_uiState.value.dbInfo)
                _uiState.update {
                    it.copy(
                        dbInfo = info,
                        isBusy = false,
                        currentOperation = "",
                        errorMessage = t.message ?: "فشلت الاستعادة وتم إرجاع قاعدة البيانات السابقة"
                    )
                }
            }
        }
    }

    fun exportJsonBackup(uri: Uri, encryptionPassphrase: String? = null) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    currentOperation = "جارٍ تصدير جميع الجداول إلى صيغة JSON...",
                    successMessage = null,
                    errorMessage = null,
                    lastConflictWarnings = emptyList()
                )
            }
            runCatching {
                repo.exportJsonBackup(uri, encryptionPassphrase = encryptionPassphrase) { step ->
                    _uiState.update { it.copy(currentOperation = step) }
                }
            }.onSuccess { result ->
                val info = runCatching { repo.getDatabaseInfo() }.getOrDefault(_uiState.value.dbInfo)
                _uiState.update {
                    it.copy(
                        dbInfo = info,
                        isBusy = false,
                        currentOperation = "",
                        successMessage = if (!encryptionPassphrase.isNullOrBlank()) {
                            "تم تصدير وتشفير بيانات النظام (AES-256-GCM) بنجاح"
                        } else {
                            "تم تصدير جميع بيانات النظام بصيغة JSON بنجاح"
                        },
                        lastResultTitle = "نتيجة تصدير نسخة JSON",
                        lastResultDetails = listOf(
                            "اسم الملف" to result.fileName,
                            "تاريخ التصدير" to result.createdAt,
                            "الحجم" to formatBytes(result.fileSizeBytes),
                            "عدد الجداول" to result.tableCount.toString(),
                            "إجمالي السجلات" to result.totalRecords.toString(),
                            "SHA-256" to result.sha256.take(16) + "..."
                        )
                    )
                }
            }.onFailure { t ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        currentOperation = "",
                        errorMessage = t.message ?: "فشل تصدير ملف JSON"
                    )
                }
            }
        }
    }

    fun inspectJsonForRestore(uri: Uri, decryptionPassphrase: String? = null) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    currentOperation = "جارٍ التحقق من بنية وصحة ملف JSON...",
                    successMessage = null,
                    errorMessage = null,
                    pendingDecryptionError = null
                )
            }
            val inspection = repo.inspectJsonBackup(uri, decryptionPassphrase)
            when {
                inspection.requiresPassphrase -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            currentOperation = "",
                            pendingEncryptedJsonUri = uri,
                            pendingDecryptionError = null,
                            pendingJsonInspection = null
                        )
                    }
                }
                !inspection.isValid && decryptionPassphrase != null -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            currentOperation = "",
                            pendingEncryptedJsonUri = uri,
                            pendingDecryptionError = inspection.errorMessage ?: "كلمة مرور فك التشفير غير صحيحة",
                            pendingJsonInspection = null
                        )
                    }
                }
                !inspection.isValid -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            currentOperation = "",
                            pendingEncryptedJsonUri = null,
                            pendingDecryptionError = null,
                            pendingJsonInspection = null,
                            errorMessage = inspection.errorMessage ?: "ملف JSON غير صالح أو تالف"
                        )
                    }
                }
                else -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            currentOperation = "",
                            pendingEncryptedJsonUri = null,
                            pendingDecryptionError = null,
                            pendingJsonInspection = inspection
                        )
                    }
                }
            }
        }
    }

    fun submitEncryptedJsonPassphrase(passphrase: String) {
        val uri = _uiState.value.pendingEncryptedJsonUri ?: return
        inspectJsonForRestore(uri, passphrase)
    }

    fun cancelEncryptedJsonPassphrase() {
        _uiState.update { it.copy(pendingEncryptedJsonUri = null, pendingDecryptionError = null) }
    }

    fun cancelPendingJsonRestore() {
        _uiState.update { it.copy(pendingJsonInspection = null) }
    }

    fun confirmJsonRestore(strategy: JsonImportStrategy) {
        val inspection = _uiState.value.pendingJsonInspection ?: return
        _uiState.update {
            it.copy(
                pendingJsonInspection = null,
                isBusy = true,
                currentOperation = "جارٍ استيراد بيانات JSON...",
                successMessage = null,
                errorMessage = null,
                lastConflictWarnings = emptyList()
            )
        }
        viewModelScope.launch {
            runCatching {
                repo.importJsonBackup(inspection, strategy) { step ->
                    _uiState.update { it.copy(currentOperation = step) }
                }
            }.onSuccess { result ->
                val info = runCatching { repo.getDatabaseInfo() }.getOrDefault(_uiState.value.dbInfo)
                onDatabaseChanged()
                _uiState.update {
                    it.copy(
                        dbInfo = info,
                        isBusy = false,
                        currentOperation = "",
                        successMessage = if (result.financialConflicts.isEmpty()) {
                            "تم استيراد بيانات JSON بنجاح"
                        } else {
                            "اكتمل الاستيراد بالدمج مع تجنّب ${result.financialConflicts.size} تعارضاً مالياً دون استبدالها"
                        },
                        lastResultTitle = "نتيجة استيراد JSON",
                        lastResultDetails = listOf(
                            "الاستراتيجية" to result.strategy.labelAr,
                            "السجلات المدرجة" to result.insertedCount.toString(),
                            "السجلات المتخطاة (موجودة)" to result.skippedExistingCount.toString(),
                            "تعارضات مالية متجنبة" to result.financialConflicts.size.toString(),
                            "الجداول المعالجة" to result.totalTablesProcessed.toString(),
                            "نسخة الأمان" to File(result.safetyBackupPath).name
                        ),
                        lastConflictWarnings = result.financialConflicts
                    )
                }
            }.onFailure { t ->
                val info = runCatching { repo.getDatabaseInfo() }.getOrDefault(_uiState.value.dbInfo)
                _uiState.update {
                    it.copy(
                        dbInfo = info,
                        isBusy = false,
                        currentOperation = "",
                        errorMessage = t.message ?: "فشل استيراد ملف JSON"
                    )
                }
            }
        }
    }

    fun selectHistoryEntry(entry: BackupHistoryEntry?) {
        _uiState.update { it.copy(inspectedHistoryEntry = entry) }
    }

    fun restoreFromHistoryEntry(entry: BackupHistoryEntry) {
        _uiState.update { it.copy(inspectedHistoryEntry = null) }
        val localPath = entry.localPath
        if (!localPath.isNullOrBlank()) {
            val file = File(localPath)
            if (file.exists()) {
                inspectLocalSqliteForRestore(file)
            } else {
                _uiState.update { it.copy(errorMessage = "ملف النسخة الاحتياطية غير موجود على المسار المحلي") }
            }
            return
        }
        val uriStr = entry.uriString
        if (!uriStr.isNullOrBlank()) {
            val uri = Uri.parse(uriStr)
            if (entry.backupType == com.example.data.local.BackupType.JSON_FULL.name) {
                inspectJsonForRestore(uri)
            } else {
                inspectSqliteForRestore(uri)
            }
        }
    }

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes بايت"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f كيلوبايت", kb)
            val mb = kb / 1024.0
            return String.format(java.util.Locale.US, "%.2f ميجابايت", mb)
        }

        fun factory(
            repo: BackupRestoreRepository,
            onDatabaseChanged: () -> Unit
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BackupRestoreViewModel(repo, onDatabaseChanged) as T
            }
        }
    }
}
