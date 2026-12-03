package com.example.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class InsufficientStorageException(message: String) : IllegalStateException(message)

class SqliteBackupManager(
    private val context: Context,
    private val availableSpaceProvider: (File) -> Long = { dir ->
        val target = if (dir.exists()) dir else (dir.parentFile ?: context.filesDir)
        target.usableSpace
    }
) {
    private val stagingDir: File
        get() = File(context.cacheDir, "sqlite_backup_staging").apply { mkdirs() }

    private val safetyDir: File
        get() = File(context.filesDir, "safety_backups").apply { mkdirs() }

    companion object {
        private val SQLITE_MAGIC_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        private const val MIN_VALID_SQLITE_BYTES = 4096L
        private const val SAFETY_MARGIN_BYTES = 512L * 1024L
        private const val MAX_SAFETY_BACKUPS_TO_KEEP = 5
    }

    fun generateBackupFileName(now: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(now)
        return "almizan_full_backup_$stamp.db"
    }

    private fun nowDisplayString(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    fun sanitizeFileName(raw: String, fallbackPrefix: String = "almizan_backup"): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace("..", "_")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
        return if (base.isBlank()) "${fallbackPrefix}_${System.currentTimeMillis()}.db" else base
    }

    fun resolveConfinedFile(baseDir: File, fileName: String): File {
        baseDir.mkdirs()
        val safeName = sanitizeFileName(fileName)
        val candidate = File(baseDir, safeName)
        val baseCanonical = baseDir.canonicalPath
        val candCanonical = candidate.canonicalPath
        require(candCanonical.startsWith(baseCanonical + File.separator)) {
            "مسار ملف غير مسموح به"
        }
        return candidate
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeSha256(inputStream: InputStream): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buf = ByteArray(16 * 1024)
        while (true) {
            val read = inputStream.read(buf)
            if (read <= 0) break
            digest.update(buf, 0, read)
            total += read
        }
        return total to digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun resolveUriDisplayName(uri: Uri, fallback: String = "almizan_backup.db"): String {
        val rawName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        }.getOrNull() ?: uri.lastPathSegment ?: fallback
        return sanitizeFileName(rawName, "almizan_restore")
    }

    suspend fun getDatabaseInfo(lastBackupAt: String): DatabaseInfoSnapshot = withContext(Dispatchers.IO) {
        val db = AppDatabase.getInstance(context)
        val dbFile = AppDatabase.getDatabaseFile(context)
        val walFile = File("${dbFile.path}-wal")
        val shmFile = File("${dbFile.path}-shm")

        var tableCount = 0
        var version = AppDatabase.DATABASE_VERSION
        var journalMode = "WAL"
        var integrityOk = false
        var totalRecords = 0

        runCatching {
            val sqlite = db.openHelper.readableDatabase
            sqlite.query("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT IN ('android_metadata','sqlite_sequence','room_master_table','revoked_tokens')").use { c ->
                if (c.moveToFirst()) tableCount = c.getInt(0)
            }
            sqlite.query("PRAGMA user_version").use { c ->
                if (c.moveToFirst()) version = c.getInt(0)
            }
            sqlite.query("PRAGMA journal_mode").use { c ->
                if (c.moveToFirst()) journalMode = c.getString(0)?.uppercase(Locale.US) ?: "WAL"
            }
            sqlite.query("PRAGMA quick_check").use { c ->
                if (c.moveToFirst()) integrityOk = c.getString(0).equals("ok", ignoreCase = true)
            }
            val dao = db.dao()
            totalRecords = dao.getBranches().size +
                dao.getWarehouses().size +
                dao.getCategories().size +
                dao.getUnits().size +
                dao.getCurrencies().size +
                dao.getUsers().size +
                dao.getProducts().size +
                dao.getAllProductStocks().size +
                dao.getAllProductUnits().size +
                dao.getCustomers().size +
                dao.getSuppliers().size +
                dao.getSalesInvoices().size +
                dao.getAllSalesInvoiceItems().size +
                dao.getSalesReturns().size +
                dao.getAllSalesReturnItems().size +
                dao.getPurchaseInvoices().size +
                dao.getAllPurchaseInvoiceItems().size +
                dao.getPurchaseReturns().size +
                dao.getAllPurchaseReturnItems().size +
                dao.getStockMovements().size +
                dao.getInventoryAdjustments().size +
                dao.getAllInventoryAdjustmentItems().size +
                dao.getAccounts().size +
                dao.getJournalEntries().size +
                dao.getAllJournalLines().size +
                dao.getFiscalYears().size +
                dao.getFinancialPeriods().size +
                dao.getReceiptVouchers().size +
                dao.getAllReceiptVoucherAllocations().size +
                dao.getPaymentVouchers().size +
                dao.getAllPaymentVoucherAllocations().size +
                dao.getExpenses().size +
                dao.getOpeningBalanceBatches().size +
                dao.getAllOpeningBalanceLines().size +
                dao.getAllInventoryPolicies().size +
                dao.getWarehouseTransfers().size +
                dao.getAllWarehouseTransferItems().size +
                dao.getProductBatches().size +
                dao.getStockCountSessions().size +
                dao.getAllStockCountItems().size +
                dao.getTaxConfigs().size +
                dao.getAllAuditLogs().size +
                dao.getAllSequences().size
        }

        val totalSize = (if (dbFile.exists()) dbFile.length() else 0L) +
            (if (walFile.exists()) walFile.length() else 0L) +
            (if (shmFile.exists()) shmFile.length() else 0L)

        DatabaseInfoSnapshot(
            databaseName = AppDatabase.DATABASE_NAME,
            databasePath = dbFile.absolutePath,
            sizeBytes = totalSize,
            walSizeBytes = if (walFile.exists()) walFile.length() else 0L,
            tableCount = tableCount,
            databaseVersion = version,
            journalMode = journalMode,
            lastBackupAt = lastBackupAt,
            statusLabel = if (integrityOk) "متصل وسليم ($journalMode)" else "تحتاج فحص سلامة",
            isHealthy = integrityOk,
            totalRecordsCount = totalRecords
        )
    }

    private fun checkAvailableSpace(dir: File, requiredBytes: Long) {
        val usable = availableSpaceProvider(dir)
        if (usable < requiredBytes + SAFETY_MARGIN_BYTES) {
            throw InsufficientStorageException(
                "مساحة التخزين غير كافية لإتمام العملية بأمان (المتاح ${(usable / 1024)} كيلوبايت، المطلوب على الأقل ${((requiredBytes + SAFETY_MARGIN_BYTES) / 1024)} كيلوبايت)"
            )
        }
    }

    private fun validateSqliteHeader(file: File) {
        if (!file.exists() || file.length() < MIN_VALID_SQLITE_BYTES) {
            throw IllegalArgumentException("ملف قاعدة البيانات فارغ أو تالف أو غير مكتمل")
        }
        val header = ByteArray(SQLITE_MAGIC_HEADER.size)
        FileInputStream(file).use { input ->
            val read = input.read(header)
            if (read != SQLITE_MAGIC_HEADER.size || !header.contentEquals(SQLITE_MAGIC_HEADER)) {
                throw IllegalArgumentException("الملف المحدد ليس ملف SQLite صالحاً")
            }
        }
    }

    fun inspectSqliteFile(file: File, displayName: String): SqliteBackupInspection {
        return try {
            validateSqliteHeader(file)
            val sha256 = computeSha256(file)
            var integrityOk = false
            var integrityMessage = ""
            var version = 0
            val foundTables = mutableSetOf<String>()
            var usersColumns = emptySet<String>()
            var accountsColumns = emptySet<String>()
            var hasRevokedTokensTable = false

            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { sqlite ->
                sqlite.rawQuery("PRAGMA integrity_check", null).use { c ->
                    val lines = mutableListOf<String>()
                    while (c.moveToNext()) {
                        lines += c.getString(0).orEmpty()
                    }
                    integrityMessage = lines.joinToString("\n").ifBlank { "unknown" }
                    integrityOk = lines.size == 1 && lines.first().equals("ok", ignoreCase = true)
                }
                if (!integrityOk) {
                    return SqliteBackupInspection(
                        stagingFile = file,
                        displayName = displayName,
                        fileSizeBytes = file.length(),
                        sha256 = sha256,
                        databaseVersion = 0,
                        tableCount = 0,
                        integrityOk = false,
                        integrityMessage = integrityMessage,
                        isCompatible = false,
                        requiresMigration = false,
                        errorMessage = "فشل فحص سلامة SQLite (integrity_check): $integrityMessage"
                    )
                }

                sqlite.rawQuery("PRAGMA user_version", null).use { c ->
                    if (c.moveToFirst()) version = c.getInt(0)
                }

                sqlite.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name NOT IN ('android_metadata','sqlite_sequence','room_master_table','revoked_tokens')",
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        foundTables += c.getString(0).orEmpty()
                    }
                }
                sqlite.rawQuery(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='revoked_tokens'",
                    null
                ).use { c ->
                    if (c.moveToFirst()) hasRevokedTokensTable = c.getInt(0) > 0
                }

                if ("users" in foundTables) {
                    val cols = mutableSetOf<String>()
                    sqlite.rawQuery("PRAGMA table_info(users)", null).use { c ->
                        val nameIdx = c.getColumnIndex("name")
                        while (c.moveToNext()) {
                            if (nameIdx >= 0) cols += c.getString(nameIdx).orEmpty()
                        }
                    }
                    usersColumns = cols
                }
                if ("accounts" in foundTables) {
                    val cols = mutableSetOf<String>()
                    sqlite.rawQuery("PRAGMA table_info(accounts)", null).use { c ->
                        val nameIdx = c.getColumnIndex("name")
                        while (c.moveToNext()) {
                            if (nameIdx >= 0) cols += c.getString(nameIdx).orEmpty()
                        }
                    }
                    accountsColumns = cols
                }
            }

            if (version < 1 || version > AppDatabase.DATABASE_VERSION) {
                return SqliteBackupInspection(
                    stagingFile = file,
                    displayName = displayName,
                    fileSizeBytes = file.length(),
                    sha256 = sha256,
                    databaseVersion = version,
                    tableCount = foundTables.size,
                    integrityOk = true,
                    integrityMessage = integrityMessage,
                    isCompatible = false,
                    requiresMigration = false,
                    errorMessage = "إصدار قاعدة البيانات في النسخة ($version) غير متوافق مع إصدار التطبيق الحالي (${AppDatabase.DATABASE_VERSION})"
                )
            }

            val requiredTables = when {
                version >= 6 -> AppDatabase.ALL_TABLE_NAMES
                version == 5 -> AppDatabase.CORE_V1_TABLE_NAMES + AppDatabase.PHASE2_TABLE_NAMES + AppDatabase.PHASE3_TABLE_NAMES
                version == 4 -> AppDatabase.CORE_V1_TABLE_NAMES + AppDatabase.PHASE2_TABLE_NAMES
                else -> AppDatabase.CORE_V1_TABLE_NAMES
            }
            val missingTables = requiredTables.filter { it !in foundTables }
            if (missingTables.isNotEmpty()) {
                return SqliteBackupInspection(
                    stagingFile = file,
                    displayName = displayName,
                    fileSizeBytes = file.length(),
                    sha256 = sha256,
                    databaseVersion = version,
                    tableCount = foundTables.size,
                    integrityOk = true,
                    integrityMessage = integrityMessage,
                    isCompatible = false,
                    requiresMigration = false,
                    errorMessage = "النسخة لا تنتمي لبنية نظام البسيط المحاسبي (جداول مفقودة: ${missingTables.take(4).joinToString(", ")})"
                )
            }

            val hasRequiredColumns = "username" in usersColumns &&
                "password" in usersColumns &&
                "code" in accountsColumns &&
                "systemKey" in accountsColumns &&
                (version == 1 || "permissionsJson" in usersColumns) &&
                (version < 3 || ("tokenVersion" in usersColumns && hasRevokedTokensTable))

            if (!hasRequiredColumns) {
                return SqliteBackupInspection(
                    stagingFile = file,
                    displayName = displayName,
                    fileSizeBytes = file.length(),
                    sha256 = sha256,
                    databaseVersion = version,
                    tableCount = foundTables.size,
                    integrityOk = true,
                    integrityMessage = integrityMessage,
                    isCompatible = false,
                    requiresMigration = false,
                    errorMessage = "أعمدة الجداول الأساسية غير متطابقة مع مخطط التطبيق"
                )
            }

            SqliteBackupInspection(
                stagingFile = file,
                displayName = displayName,
                fileSizeBytes = file.length(),
                sha256 = sha256,
                databaseVersion = version,
                tableCount = foundTables.size,
                integrityOk = true,
                integrityMessage = integrityMessage,
                isCompatible = true,
                requiresMigration = version < AppDatabase.DATABASE_VERSION,
                errorMessage = null
            )
        } catch (t: Throwable) {
            SqliteBackupInspection(
                stagingFile = file,
                displayName = displayName,
                fileSizeBytes = if (file.exists()) file.length() else 0L,
                sha256 = "",
                databaseVersion = 0,
                tableCount = 0,
                integrityOk = false,
                integrityMessage = t.message ?: "error",
                isCompatible = false,
                requiresMigration = false,
                errorMessage = t.message ?: "ملف قاعدة البيانات غير صالح أو تالف"
            )
        }
    }

    suspend fun inspectBackupUri(uri: Uri): SqliteBackupInspection = withContext(Dispatchers.IO) {
        val displayName = resolveUriDisplayName(uri, "restore_candidate.db")
        val stagedFile = resolveConfinedFile(stagingDir, "inspect_${System.currentTimeMillis()}_$displayName")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر فتح ملف النسخة المختار للقراءة")
            input.use { src ->
                FileOutputStream(stagedFile).use { dst ->
                    src.copyTo(dst)
                    dst.fd.sync()
                }
            }
            val inspection = inspectSqliteFile(stagedFile, displayName)
            if (!inspection.isCompatible || !inspection.integrityOk) {
                stagedFile.delete()
            }
            inspection
        } catch (t: Throwable) {
            stagedFile.delete()
            SqliteBackupInspection(
                stagingFile = stagedFile,
                displayName = displayName,
                fileSizeBytes = 0L,
                sha256 = "",
                databaseVersion = 0,
                tableCount = 0,
                integrityOk = false,
                integrityMessage = t.message ?: "error",
                isCompatible = false,
                requiresMigration = false,
                errorMessage = t.message ?: "تعذر قراءة ملف النسخة الاحتياطية"
            )
        }
    }

    /**
     * Safely snapshots the live Room SQLite database (flushing WAL + temporarily closing Room)
     * into a confined local staging file, validates it, and returns the staging File + inspection.
     */
    suspend fun createValidatedLocalSnapshot(
        targetFile: File,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): SqliteBackupInspection = withContext(Dispatchers.IO) {
        val dbFile = AppDatabase.getDatabaseFile(context)
        val walFile = File("${dbFile.path}-wal")
        val estimatedSize = (if (dbFile.exists()) dbFile.length() else 65536L) +
            (if (walFile.exists()) walFile.length() else 0L)
        checkAvailableSpace(targetFile.parentFile ?: context.filesDir, estimatedSize)

        onProgress("جارٍ تفريغ سجل التعديلات (WAL Checkpoint) وإغلاق الاتصال مؤقتاً...")
        val db = AppDatabase.getInstance(context)
        try {
            AppDatabase.checkpointWal(db)
            faultHook("after_checkpoint")
            AppDatabase.closeInstance()

            onProgress("جارٍ نسخ لقطة قاعدة البيانات بأمان...")
            val tmpTarget = resolveConfinedFile(
                targetFile.parentFile ?: stagingDir,
                "${targetFile.name}.tmp"
            )
            try {
                FileInputStream(dbFile).use { input ->
                    FileOutputStream(tmpTarget).use { out ->
                        input.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                }
                faultHook("after_snapshot_copy")
                moveAtomically(tmpTarget, targetFile)
            } finally {
                if (tmpTarget.exists()) tmpTarget.delete()
            }
        } finally {
            // Always bring Room back immediately
            AppDatabase.getInstance(context)
        }

        onProgress("جارٍ فحص سلامة النسخة (PRAGMA integrity_check) وحساب SHA-256...")
        val inspection = inspectSqliteFile(targetFile, targetFile.name)
        if (!inspection.integrityOk || !inspection.isCompatible) {
            targetFile.delete()
            throw IllegalStateException(inspection.errorMessage ?: "فشل التحقق من سلامة لقطة قاعدة البيانات")
        }
        inspection
    }

    suspend fun createFullBackupToUri(
        destinationUri: Uri,
        suggestedFileName: String,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): SqliteBackupResult = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(suggestedFileName)
        val stagedSnapshot = resolveConfinedFile(stagingDir, "export_${System.currentTimeMillis()}_$safeName")
        try {
            val inspection = createValidatedLocalSnapshot(
                targetFile = stagedSnapshot,
                onProgress = onProgress,
                faultHook = faultHook
            )

            onProgress("جارٍ حفظ ملف النسخة الاحتياطية في الوجهة المختارة...")
            val outStream = context.contentResolver.openOutputStream(destinationUri)
                ?: throw IllegalStateException("تعذر فتح مسار الحفظ المحدد عبر SAF")
            outStream.use { out ->
                FileInputStream(stagedSnapshot).use { input ->
                    input.copyTo(out)
                }
                out.flush()
            }
            faultHook("after_saf_write")

            onProgress("جارٍ التحقق النهائي من اكتمال الملف ومطابقة البصمة SHA-256...")
            val verifyStream = context.contentResolver.openInputStream(destinationUri)
                ?: throw IllegalStateException("تعذر إعادة فتح الملف المحفوظ للتحقق من اكتماله")
            val (writtenBytes, writtenSha256) = verifyStream.use { computeSha256(it) }
            if (writtenBytes <= 0L || writtenBytes != inspection.fileSizeBytes || writtenSha256 != inspection.sha256) {
                throw IllegalStateException("تعذر التحقق من اكتمال كتابة ملف النسخة الاحتياطية في الوجهة المحددة")
            }

            val createdTs = nowDisplayString()
            runCatching {
                AppDatabase.getInstance(context).dao().insertAuditLog(
                    AuditLogEntity(
                        tableName = "backup_sqlite",
                        action = "BACKUP_CREATE",
                        userName = "النظام",
                        summary = com.example.security.AuditSanitizer.sanitize(
                            "إنشاء نسخة SQLite كاملة ($safeName • ${inspection.tableCount} جدول)"
                        ),
                        createdAt = createdTs
                    )
                )
            }

            SqliteBackupResult(
                fileName = resolveUriDisplayName(destinationUri, safeName),
                uriString = destinationUri.toString(),
                fileSizeBytes = writtenBytes,
                sha256 = writtenSha256,
                databaseVersion = inspection.databaseVersion,
                tableCount = inspection.tableCount,
                integrityMessage = inspection.integrityMessage,
                createdAt = createdTs
            )
        } finally {
            if (stagedSnapshot.exists()) {
                stagedSnapshot.delete()
            }
        }
    }

    suspend fun createSafetyBackup(onProgress: (String) -> Unit = {}): File = withContext(Dispatchers.IO) {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
        val safetyFile = resolveConfinedFile(safetyDir, "almizan_safety_$stamp.db")
        createValidatedLocalSnapshot(
            targetFile = safetyFile,
            onProgress = onProgress
        )
        pruneOldSafetyBackups()
        safetyFile
    }

    fun listSafetyBackups(): List<BackupHistoryEntry> {
        val files = safetyDir.listFiles { f -> f.isFile && f.name.endsWith(".db") }?.sortedByDescending { it.lastModified() }
            ?: return emptyList()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return files.map { file ->
            val sha = runCatching { computeSha256(file) }.getOrDefault("")
            BackupHistoryEntry(
                id = "safety_${file.name}",
                fileName = file.name,
                backupType = BackupType.SAFETY_SQLITE.name,
                createdAt = fmt.format(Date(file.lastModified())),
                fileSizeBytes = file.length(),
                sha256 = sha,
                validationStatus = if (sha.isNotBlank()) BackupValidationStatus.VALID.name else BackupValidationStatus.UNVERIFIED.name,
                localPath = file.absolutePath,
                notes = "نسخة أمان تلقائية داخلية قبل الاستعادة"
            )
        }
    }

    private fun pruneOldSafetyBackups() {
        val files = safetyDir.listFiles { f -> f.isFile && f.name.endsWith(".db") }
            ?.sortedByDescending { it.lastModified() } ?: return
        files.drop(MAX_SAFETY_BACKUPS_TO_KEEP).forEach { it.delete() }
    }

    /**
     * Restores a pre-validated SQLite backup file atomically after creating a safety backup,
     * handling WAL/SHM cleanup, Room reinitialization, verification, and automatic rollback on error.
     */
    suspend fun restoreFromValidatedFile(
        backupFile: File,
        displayName: String,
        stopServer: suspend () -> Unit,
        startServer: suspend () -> Boolean,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): SqliteRestoreResult = withContext(Dispatchers.IO) {
        onProgress("جارٍ إعادة فحص سلامة وتوافق ملف النسخة الاحتياطية...")
        val inspection = inspectSqliteFile(backupFile, displayName)
        if (!inspection.integrityOk || !inspection.isCompatible) {
            throw IllegalArgumentException(inspection.errorMessage ?: "ملف النسخة الاحتياطية غير صالح أو غير متوافق")
        }

        val liveDbFile = AppDatabase.getDatabaseFile(context)
        val dbDir = liveDbFile.parentFile ?: context.filesDir
        dbDir.mkdirs()
        checkAvailableSpace(dbDir, inspection.fileSizeBytes * 2)

        val previousVersion = inspection.databaseVersion

        onProgress("جارٍ إنشاء نسخة أمان تلقائية لقاعدة البيانات الحالية...")
        stopServer()
        val safetyFile = try {
            createSafetyBackup(onProgress)
        } catch (t: Throwable) {
            startServer()
            throw IllegalStateException("فشل إنشاء نسخة الأمان قبل الاستعادة؛ لم يتم تعديل قاعدة البيانات: ${t.message}", t)
        }

        // Keep server stopped and Room closed while replacing database file
        stopServer()
        AppDatabase.closeInstance()
        val tempTarget = resolveConfinedFile(dbDir, "${AppDatabase.DATABASE_NAME}.restore_tmp")

        try {
            onProgress("جارٍ استبدال قاعدة البيانات وتنظيف ملفات WAL/SHM...")
            FileInputStream(backupFile).use { input ->
                FileOutputStream(tempTarget).use { out ->
                    input.copyTo(out)
                    out.flush()
                    out.fd.sync()
                }
            }
            faultHook("before_atomic_replace")

            AppDatabase.removeWalSidecarFiles(liveDbFile)
            moveAtomically(tempTarget, liveDbFile)
            faultHook("after_atomic_replace")

            onProgress("جارٍ إعادة تهيئة Room والتحقق من البيانات المالية...")
            val reopened = AppDatabase.getInstance(context)
            var postIntegrityOk = false
            var postVersion = AppDatabase.DATABASE_VERSION
            var postTableCount = 0
            reopened.openHelper.writableDatabase.let { sq ->
                sq.query("PRAGMA integrity_check").use { c ->
                    if (c.moveToFirst()) postIntegrityOk = c.getString(0).equals("ok", ignoreCase = true)
                }
                sq.query("PRAGMA user_version").use { c ->
                    if (c.moveToFirst()) postVersion = c.getInt(0)
                }
                sq.query("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT IN ('android_metadata','sqlite_sequence','room_master_table','revoked_tokens')").use { c ->
                    if (c.moveToFirst()) postTableCount = c.getInt(0)
                }
            }
            if (!postIntegrityOk) {
                throw IllegalStateException("فشل فحص السلامة بعد استعادة قاعدة البيانات")
            }
            // Smoke test core ERP tables via DAO
            val dao = reopened.dao()
            val accounts = dao.getAccounts()
            val users = dao.getUsers()
            require(accounts.isNotEmpty() && users.isNotEmpty()) {
                "قاعدة البيانات المستعادة لا تحتوي على الحسابات أو المستخدمين الأساسيين"
            }
            val restoredTs = nowDisplayString()
            runCatching {
                dao.insertAuditLog(
                    AuditLogEntity(
                        tableName = "backup_sqlite",
                        action = "BACKUP_RESTORE",
                        userName = "النظام",
                        summary = com.example.security.AuditSanitizer.sanitize(
                            "استعادة نسخة SQLite كاملة ($displayName • v$postVersion)"
                        ),
                        createdAt = restoredTs
                    )
                )
            }
            faultHook("after_room_reopen")

            onProgress("جارٍ إعادة تشغيل خادم الـ API المحلي...")
            val restarted = startServer()

            SqliteRestoreResult(
                restoredFromName = displayName,
                safetyBackupPath = safetyFile.absolutePath,
                previousVersion = previousVersion,
                restoredVersion = postVersion,
                tableCount = postTableCount,
                integrityOk = postIntegrityOk,
                serverRestarted = restarted,
                sha256 = inspection.sha256,
                restoredAt = nowDisplayString()
            )
        } catch (t: Throwable) {
            onProgress("فشلت الاستعادة؛ جارٍ الرجوع التلقائي لنسخة الأمان...")
            runCatching {
                if (tempTarget.exists()) tempTarget.delete()
                AppDatabase.closeInstance()
                AppDatabase.removeWalSidecarFiles(liveDbFile)
                val rollbackTmp = resolveConfinedFile(dbDir, "${AppDatabase.DATABASE_NAME}.rollback_tmp")
                FileInputStream(safetyFile).use { input ->
                    FileOutputStream(rollbackTmp).use { out ->
                        input.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                }
                moveAtomically(rollbackTmp, liveDbFile)
                AppDatabase.getInstance(context).openHelper.writableDatabase
                startServer()
            }
            throw IllegalStateException("فشلت استعادة قاعدة البيانات وتم استرجاع الحالة السابقة تلقائياً: ${t.message}", t)
        } finally {
            if (tempTarget.exists()) tempTarget.delete()
        }
    }

    private fun moveAtomically(source: File, destination: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            }.getOrElse {
                Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } else {
            if (destination.exists()) destination.delete()
            if (!source.renameTo(destination)) {
                FileInputStream(source).use { input ->
                    FileOutputStream(destination).use { out ->
                        input.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                }
                source.delete()
            }
        }
    }
}
