package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.AppGeneralSettings
import com.example.data.local.BackupRestoreRepository
import com.example.data.local.BigDecimalJsonAdapter
import com.example.data.local.CurrencyEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.InsufficientStorageException
import com.example.data.local.JsonImportStrategy
import com.example.data.network.InvoiceItemDto
import com.example.data.network.SalesInvoiceDto
import com.example.data.server.AccountingEngine
import com.example.data.server.LocalAccountingApiServer
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupRestoreTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private var activeServer: LocalAccountingApiServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "backup_restore_tests_${System.nanoTime()}").apply { mkdirs() }
        resetDatabaseAndSafetyDir()
    }

    @After
    fun tearDown() {
        runCatching {
            runBlocking { activeServer?.stopAndAwait() }
        }
        activeServer = null
        resetDatabaseAndSafetyDir()
        tempDir.deleteRecursively()
    }

    private fun resetDatabaseAndSafetyDir() {
        AppDatabase.closeInstance()
        val dbFile = AppDatabase.getDatabaseFile(context)
        AppDatabase.removeWalSidecarFiles(dbFile)
        if (dbFile.exists()) dbFile.delete()
        File(context.filesDir, "safety_backups").deleteRecursively()
        File(context.cacheDir, "sqlite_backup_staging").deleteRecursively()
    }

    private fun createTestHarness(
        availableSpaceProvider: (File) -> Long = { dir ->
            val target = if (dir.exists()) dir else (dir.parentFile ?: context.filesDir)
            target.usableSpace
        }
    ): Pair<LocalAccountingApiServer, BackupRestoreRepository> {
        val server = LocalAccountingApiServer(dbProvider = { AppDatabase.getInstance(context) })
        activeServer = server
        val settingsState = MutableStateFlow(AppGeneralSettings(companyName = "شركة اختبار النسخ الاحتياطي"))
        val historyState = MutableStateFlow("")
        val repo = BackupRestoreRepository(
            context = context,
            localServer = server,
            readGeneralSettings = { settingsState.value },
            saveGeneralSettings = { settingsState.value = it },
            updateLastBackupAt = { ts -> settingsState.value = settingsState.value.copy(lastBackupAt = ts) },
            readHistoryJson = { historyState.value },
            saveHistoryJson = { historyState.value = it },
            historyJsonFlow = historyState,
            availableSpaceProvider = availableSpaceProvider
        )
        return server to repo
    }

    private suspend fun seedBaseData(): AppDatabase {
        val db = AppDatabase.getInstance(context)
        AccountingEngine(db).ensureSeeded()
        return db
    }

    private fun httpGet(urlString: String, bearerToken: String? = null): Pair<Int, String> {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 5000
            if (!bearerToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    private fun httpLogin(
        baseUrl: String,
        username: String = "admin",
        password: String = "admin123"
    ): String {
        val conn = (URL("${baseUrl}auth/login").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 5000
            readTimeout = 5000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        val payload = JSONObject()
            .put("username", username)
            .put("password", password)
            .toString()
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        conn.disconnect()
        assertEquals("Expected login HTTP 200", 200, code)
        return JSONObject(body).getString("token")
    }

    private suspend fun insertTestCustomer(
        db: AppDatabase,
        name: String,
        phone: String = "0500001111"
    ): Int {
        val engine = AccountingEngine(db)
        val no = engine.nextSeq("customer")
        return db.dao().insertCustomer(CustomerEntity(no = no, name = name, phone = phone)).toInt()
    }

    @Test
    fun test01_createFullSqliteBackup_handlesWalAndValidatesIntegrityAndSha256() = runBlocking {
        val (_, repo) = createTestHarness()
        val db = seedBaseData()

        // Create active WAL writes just before backup
        val walCustId = insertTestCustomer(db, "عميل اختبار WAL", "0500001111")
        assertTrue(walCustId > 0)

        val destFile = File(tempDir, repo.generateSqliteBackupFileName())
        val result = repo.createFullSqliteBackup(Uri.fromFile(destFile))

        assertTrue(destFile.exists())
        assertTrue(destFile.length() > 4096L)
        assertEquals("ok", result.integrityMessage.lowercase())
        assertEquals(AppDatabase.DATABASE_VERSION, result.databaseVersion)
        assertEquals(AppDatabase.ALL_TABLE_NAMES.size, result.tableCount)
        assertEquals(repo.sqliteBackupManager.computeSha256(destFile), result.sha256)

        // Inspect backed up SQLite directly to verify WAL write survived checkpoint into main DB file
        val inspection = repo.inspectSqliteBackup(Uri.fromFile(destFile))
        assertTrue(inspection.integrityOk)
        assertTrue(inspection.isCompatible)
        SQLiteDatabase.openDatabase(destFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { sq ->
            sq.rawQuery("SELECT COUNT(*) FROM customers WHERE name = ?", arrayOf("عميل اختبار WAL")).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
        }
    }

    @Test
    fun test02_restoreSqliteBackup_replacesDataAndCreatesSafetyBackup() = runBlocking {
        val (_, repo) = createTestHarness()
        val db = seedBaseData()
        insertTestCustomer(db, "عميل النسخة الأصلية", "0551112222")

        val backupFile = File(tempDir, "baseline.db")
        repo.createFullSqliteBackup(Uri.fromFile(backupFile))

        // Mutate database after backup
        insertTestCustomer(AppDatabase.getInstance(context), "عميل مضاف بعد النسخ", "0553334444")
        assertTrue(AppDatabase.getInstance(context).dao().getCustomers().any { it.name == "عميل مضاف بعد النسخ" })

        val inspection = repo.inspectSqliteBackup(Uri.fromFile(backupFile))
        assertTrue(inspection.isCompatible && inspection.integrityOk)

        val restoreResult = repo.restoreSqliteBackup(inspection)
        assertTrue(restoreResult.integrityOk)
        assertTrue(File(restoreResult.safetyBackupPath).exists())

        val restoredNames = AppDatabase.getInstance(context).dao().getCustomers().map { it.name }
        assertTrue("Original customer must exist", "عميل النسخة الأصلية" in restoredNames)
        assertFalse("Post-backup mutation must be replaced", "عميل مضاف بعد النسخ" in restoredNames)
        assertTrue(repo.backupHistoryFlow.first().any { it.backupType == "SAFETY_SQLITE" })
    }

    @Test
    fun test03_exportJsonBackup_containsAll27TablesAndValidMetadataAndChecksum() = runBlocking {
        val (_, repo) = createTestHarness()
        val db = seedBaseData()
        val engine = AccountingEngine(db)
        val prod = engine.getProductsDto().first()
        val inv = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-12-01",
                paymentType = "cash",
                customerId = 1,
                warehouseId = 1,
                currencyId = 1,
                items = listOf(InvoiceItemDto(productId = prod.id, productName = prod.name, quantity = 1.0, price = 150.0))
            )
        )
        engine.postSalesInvoice(inv.id)

        val jsonFile = File(tempDir, repo.generateJsonBackupFileName())
        val exportResult = repo.exportJsonBackup(Uri.fromFile(jsonFile))

        assertTrue(jsonFile.exists())
        assertEquals(AppDatabase.ALL_TABLE_NAMES.size, exportResult.tableCount)
        assertTrue(exportResult.totalRecords > 25)

        val root = JSONObject(jsonFile.readText(Charsets.UTF_8))
        assertEquals(1, root.getInt("backupFormatVersion"))
        assertEquals("ERP-System-Mobile", root.getString("application"))
        assertEquals(AppDatabase.DATABASE_LOGICAL_NAME, root.getString("database"))
        assertEquals(AppDatabase.DATABASE_VERSION, root.getInt("databaseVersion"))
        assertTrue(root.getString("createdAt").isNotBlank())
        assertTrue(root.getString("checksumSha256").length == 64)

        val tablesObj = root.getJSONObject("tables")
        AppDatabase.ALL_TABLE_NAMES.forEach { tableName ->
            assertTrue("Missing table $tableName in JSON export", tablesObj.has(tableName))
        }
    }

    @Test
    fun test04_importJson_fullRestoreAndSafeMergeConflictHandling() = runBlocking {
        val (_, repo) = createTestHarness()
        val db = seedBaseData()
        val engine = AccountingEngine(db)
        val prod = engine.getProductsDto().first()

        // Create invoice #101 and customer A
        insertTestCustomer(db, "عميل للدمج غير متعارض")
        val inv = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-12-01",
                paymentType = "cash",
                customerId = 1,
                warehouseId = 1,
                currencyId = 1,
                items = listOf(InvoiceItemDto(productId = prod.id, productName = prod.name, quantity = 1.0, price = 200.0))
            )
        )

        val snapshotJson = File(tempDir, "snapshot.json")
        repo.exportJsonBackup(Uri.fromFile(snapshotJson))

        // Wipe/mutate live DB and add a different customer + modified conflicting invoice no/id
        val freshCustName = "عميل حالي فقط"
        insertTestCustomer(db, freshCustName)

        // Test FULL_RESTORE restores exact snapshot
        val fullInspection = repo.inspectJsonBackup(Uri.fromFile(snapshotJson))
        assertTrue(fullInspection.isValid)
        val fullRes = repo.importJsonBackup(fullInspection, JsonImportStrategy.FULL_RESTORE)
        assertEquals(AppDatabase.ALL_TABLE_NAMES.size, fullRes.totalTablesProcessed)
        val namesAfterFull = AppDatabase.getInstance(context).dao().getCustomers().map { it.name }
        assertTrue("عميل للدمج غير متعارض" in namesAfterFull)
        assertFalse(freshCustName in namesAfterFull)

        // Now prepare a modified snapshot payload for MERGE_IMPORT conflict detection:
        // Keep a conflicting invoice with same ID/no but modified totalAmount, PLUS a brand new customer id=999
        val originalEnvelope = fullInspection.envelope!!
        val conflictingInv = originalEnvelope.tables.invoice_sales.first { it.id == inv.id }.copy(
            totalAmount = BigDecimal("9999.0"),
            netAmount = BigDecimal("9999.0")
        )
        val nonConflictingCustomer = com.example.data.local.CustomerEntity(
            id = 999,
            no = 999,
            name = "عميل مدموج آمن",
            phone = "0599999999"
        )
        val mergeTables = originalEnvelope.tables.copy(
            customers = originalEnvelope.tables.customers + nonConflictingCustomer,
            invoice_sales = originalEnvelope.tables.invoice_sales.map {
                if (it.id == inv.id) conflictingInv else it
            }
        )
        val canonicalTablesJson = com.squareup.moshi.Moshi.Builder()
            .add(BigDecimalJsonAdapter())
            .addLast(com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory())
            .build()
            .adapter(com.example.data.local.JsonBackupTables::class.java)
            .toJson(mergeTables)
        val checksum = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonicalTablesJson.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val mergeEnvelope = originalEnvelope.copy(
            checksumSha256 = checksum,
            tables = mergeTables
        )
        val mergeJsonFile = File(tempDir, "merge_payload.json")
        val fullJsonText = com.squareup.moshi.Moshi.Builder()
            .add(BigDecimalJsonAdapter())
            .addLast(com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory())
            .build()
            .adapter(com.example.data.local.JsonBackupEnvelope::class.java)
            .toJson(mergeEnvelope)
        mergeJsonFile.writeText(fullJsonText, Charsets.UTF_8)

        val mergeInspection = repo.inspectJsonBackup(Uri.fromFile(mergeJsonFile))
        assertTrue(mergeInspection.errorMessage ?: "", mergeInspection.isValid)
        val mergeResult = repo.importJsonBackup(mergeInspection, JsonImportStrategy.MERGE_IMPORT)

        // Non-conflicting customer was inserted; conflicting invoice was NOT overwritten & conflict was reported!
        val daoAfterMerge = AppDatabase.getInstance(context).dao()
        assertTrue(daoAfterMerge.getCustomers().any { it.name == "عميل مدموج آمن" })
        val liveInvAfterMerge = daoAfterMerge.getSalesInvoiceById(inv.id)!!
        assertEquals(inv.netAmount, liveInvAfterMerge.netAmount.toDouble(), 0.01)
        assertTrue("Financial conflict must be reported explicitly", mergeResult.financialConflicts.isNotEmpty())
    }

    @Test
    fun test05_rejectsInvalidOrCorruptedSqliteFilesWithoutTouchingLiveDb() = runBlocking {
        val (_, repo) = createTestHarness()
        val db = seedBaseData()
        val initialCustomerCount = db.dao().getCustomers().size

        // 1. Random non-SQLite text file
        val randomFile = File(tempDir, "not_a_db.db").apply { writeText("Hello not a sqlite file!") }
        val randomInspection = repo.inspectSqliteBackup(Uri.fromFile(randomFile))
        assertFalse(randomInspection.integrityOk)
        assertFalse(randomInspection.isCompatible)

        // 2. Corrupted/truncated SQLite file (valid header bytes but corrupted payload)
        val validSnapshot = File(tempDir, "valid_src.db")
        repo.createFullSqliteBackup(Uri.fromFile(validSnapshot))
        val corruptedFile = File(tempDir, "corrupted.db")
        val bytes = validSnapshot.readBytes()
        for (i in 1024 until minOf(bytes.size, 8192)) {
            bytes[i] = 0x55
        }
        corruptedFile.writeBytes(bytes)
        val corruptInspection = repo.inspectSqliteBackup(Uri.fromFile(corruptedFile))
        assertFalse(corruptInspection.isCompatible && corruptInspection.integrityOk)

        // 3. Valid SQLite database from an unrelated app schema
        val foreignDbFile = File(tempDir, "foreign.db")
        SQLiteDatabase.openOrCreateDatabase(foreignDbFile, null).use { sq ->
            sq.execSQL("CREATE TABLE random_notes (id INTEGER PRIMARY KEY, text TEXT)")
            sq.execSQL("INSERT INTO random_notes VALUES (1, 'hello')")
            sq.version = 2
        }
        val foreignInspection = repo.inspectSqliteBackup(Uri.fromFile(foreignDbFile))
        assertFalse(foreignInspection.isCompatible)
        assertTrue(foreignInspection.errorMessage?.contains("جداول مفقودة") == true)

        assertEquals(initialCustomerCount, AppDatabase.getInstance(context).dao().getCustomers().size)
    }

    @Test
    fun test06_rejectsMalformedInvalidApplicationOrBrokenFkJson() = runBlocking {
        val (_, repo) = createTestHarness()
        val db = seedBaseData()
        val initialCustomerCount = db.dao().getCustomers().size

        // 1. Broken syntax
        val brokenFile = File(tempDir, "broken.json").apply { writeText("{ invalid json :::") }
        assertFalse(repo.inspectJsonBackup(Uri.fromFile(brokenFile)).isValid)

        // Export valid JSON to tamper with
        val validFile = File(tempDir, "valid.json")
        repo.exportJsonBackup(Uri.fromFile(validFile))
        val validJsonText = validFile.readText(Charsets.UTF_8)

        // 2. Wrong application & bad checksum
        val wrongAppJson = JSONObject(validJsonText).apply {
            put("application", "SomeOtherApp")
        }
        val wrongAppFile = File(tempDir, "wrong_app.json").apply { writeText(wrongAppJson.toString()) }
        assertFalse(repo.inspectJsonBackup(Uri.fromFile(wrongAppFile)).isValid)

        // 3. Tampered checksum
        val tamperedJson = JSONObject(validJsonText).apply {
            put("checksumSha256", "0".repeat(64))
        }
        val tamperedFile = File(tempDir, "tampered.json").apply { writeText(tamperedJson.toString()) }
        val tamperedInspect = repo.inspectJsonBackup(Uri.fromFile(tamperedFile))
        assertFalse(tamperedInspect.isValid)

        // 4. Broken FK reference (sales item pointing to nonexistent invoiceId=99999)
        val fkBrokenFile = File(tempDir, "fk_broken.json")
        val moshi = com.squareup.moshi.Moshi.Builder()
            .add(BigDecimalJsonAdapter())
            .addLast(com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory())
            .build()
        val env = repo.inspectJsonBackup(Uri.fromFile(validFile)).envelope!!
        val badTables = env.tables.copy(
            invoice_sales_items = listOf(
                com.example.data.local.InvoiceSalesItemEntity(
                    id = 500,
                    invoiceId = 99999,
                    productStockId = 1,
                    productId = 1,
                    productName = "صنف يتيم",
                    unitName = "حبة",
                    factor = BigDecimal.ONE,
                    quantity = BigDecimal.ONE,
                    price = BigDecimal("10"),
                    discount = BigDecimal.ZERO
                )
            )
        )
        val badEnv = env.copy(checksumSha256 = "", tables = badTables)
        fkBrokenFile.writeText(moshi.adapter(com.example.data.local.JsonBackupEnvelope::class.java).toJson(badEnv))
        val fkInspect = repo.inspectJsonBackup(Uri.fromFile(fkBrokenFile))
        assertFalse(fkInspect.isValid)

        assertEquals(initialCustomerCount, AppDatabase.getInstance(context).dao().getCustomers().size)
    }

    @Test
    fun test07_rejectsIncompatibleDatabaseVersionAndSupportsV1Migration() = runBlocking {
        val (_, repo) = createTestHarness()
        seedBaseData()

        val validSnapshot = File(tempDir, "v2_snapshot.db")
        repo.createFullSqliteBackup(Uri.fromFile(validSnapshot))

        // Version 99 (incompatible future version)
        val futureDb = File(tempDir, "future_v99.db")
        validSnapshot.copyTo(futureDb, overwrite = true)
        SQLiteDatabase.openDatabase(futureDb.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { sq ->
            sq.version = 99
        }
        val futureInspect = repo.inspectSqliteBackup(Uri.fromFile(futureDb))
        assertFalse(futureInspect.isCompatible)
        assertTrue(futureInspect.errorMessage?.contains("غير متوافق") == true)

        // Version 0 (uninitialized schema)
        val zeroDb = File(tempDir, "zero_v0.db")
        validSnapshot.copyTo(zeroDb, overwrite = true)
        SQLiteDatabase.openDatabase(zeroDb.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { sq ->
            sq.version = 0
        }
        val zeroInspect = repo.inspectSqliteBackup(Uri.fromFile(zeroDb))
        assertFalse(zeroInspect.isCompatible)

        // Compatible Version 1 (before permissionsJson in v2 and tokenVersion/revoked_tokens in v3) -> should validate & migrate to v3 on restore
        val v1Db = File(tempDir, "legacy_v1.db")
        validSnapshot.copyTo(v1Db, overwrite = true)
        SQLiteDatabase.openDatabase(v1Db.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { sq ->
            sq.execSQL(
                "CREATE TABLE users_v1 (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, username TEXT NOT NULL, name TEXT NOT NULL, email TEXT NOT NULL, password TEXT NOT NULL, roleName TEXT NOT NULL, isActive INTEGER NOT NULL, branchId INTEGER)"
            )
            sq.execSQL(
                "INSERT INTO users_v1 (id, no, username, name, email, password, roleName, isActive, branchId) SELECT id, no, username, name, email, password, roleName, isActive, branchId FROM users"
            )
            sq.execSQL("DROP TABLE users")
            sq.execSQL("ALTER TABLE users_v1 RENAME TO users")
            sq.execSQL("DROP TABLE IF EXISTS revoked_tokens")
            sq.version = 1
        }
        val v1Inspect = repo.inspectSqliteBackup(Uri.fromFile(v1Db))
        assertTrue(v1Inspect.errorMessage ?: "", v1Inspect.integrityOk && v1Inspect.isCompatible)
        assertTrue(v1Inspect.requiresMigration)

        val restoreV1 = repo.restoreSqliteBackup(v1Inspect)
        assertEquals(1, restoreV1.previousVersion)
        assertEquals(AppDatabase.DATABASE_VERSION, restoreV1.restoredVersion)
        assertTrue(AppDatabase.getInstance(context).dao().getUsers().isNotEmpty())
    }

    @Test
    fun test08_restoreWhileLocalApiServerRunning_stopsAndRestartsServerCleanly() = runBlocking {
        val (server, repo) = createTestHarness()
        assertTrue("Local server must start", server.startAndAwait())
        insertTestCustomer(AppDatabase.getInstance(context), "عميل API قبل الاستعادة")

        val backupFile = File(tempDir, "api_running_backup.db")
        repo.createFullSqliteBackup(Uri.fromFile(backupFile))

        // Server should automatically come back after backup and serve mutated customer
        assertTrue(server.isRunning.value)
        insertTestCustomer(AppDatabase.getInstance(context), "عميل API مؤقت")
        val tokenBefore = httpLogin(server.baseUrl)
        val (codeBefore, bodyBefore) = httpGet("${server.baseUrl}customers", tokenBefore)
        assertEquals(200, codeBefore)
        assertTrue(bodyBefore.contains("عميل API مؤقت"))

        // Restore while server is live
        val inspection = repo.inspectSqliteBackup(Uri.fromFile(backupFile))
        val restoreResult = repo.restoreSqliteBackup(inspection)

        assertTrue(restoreResult.serverRestarted)
        assertTrue(server.isRunning.value)
        val tokenAfter = httpLogin(server.baseUrl)
        val (codeAfter, bodyAfter) = httpGet("${server.baseUrl}customers", tokenAfter)
        assertEquals(200, codeAfter)
        assertTrue(bodyAfter.contains("عميل API قبل الاستعادة"))
        assertFalse(bodyAfter.contains("عميل API مؤقت"))
    }

    @Test
    fun test09_handlesInsufficientStorageGracefullyDuringBackupAndRestore() = runBlocking {
        val (_, normalRepo) = createTestHarness()
        val db = seedBaseData()
        val initialCount = db.dao().getCustomers().size

        val validBackup = File(tempDir, "for_low_space.db")
        normalRepo.createFullSqliteBackup(Uri.fromFile(validBackup))

        // Harness simulating almost full disk (128 bytes usable)
        val (_, lowSpaceRepo) = createTestHarness(availableSpaceProvider = { 128L })

        val lowDest = File(tempDir, "should_fail_space.db")
        try {
            lowSpaceRepo.createFullSqliteBackup(Uri.fromFile(lowDest))
            fail("Expected InsufficientStorageException during backup")
        } catch (_: InsufficientStorageException) {
            // Expected
        }
        assertFalse(lowDest.exists())

        val inspection = lowSpaceRepo.inspectSqliteBackup(Uri.fromFile(validBackup))
        try {
            lowSpaceRepo.restoreSqliteBackup(inspection)
            fail("Expected InsufficientStorageException during restore")
        } catch (_: InsufficientStorageException) {
            // Expected
        }
        assertEquals(initialCount, AppDatabase.getInstance(context).dao().getCustomers().size)
    }

    @Test
    fun test10_handlesInterruptedBackupAndRollsBackInterruptedRestore() = runBlocking {
        val (server, repo) = createTestHarness()
        server.startAndAwait()
        val db = seedBaseData()
        insertTestCustomer(db, "عميل خط الأساس للرجوع")

        val backupFile = File(tempDir, "good_backup.db")
        repo.createFullSqliteBackup(Uri.fromFile(backupFile))

        // Mutate live DB to distinct state that MUST survive failed/interrupted restore
        insertTestCustomer(AppDatabase.getInstance(context), "عميل حالي قبل الفشل")

        // 1. Interrupted backup after SAF write -> must throw & never claim success
        val failedDest = File(tempDir, "interrupted_backup.db")
        try {
            repo.createFullSqliteBackup(
                destinationUri = Uri.fromFile(failedDest),
                faultHook = { stage -> if (stage == "after_saf_write") error("Simulated USB/SAF disconnect") }
            )
            fail("Interrupted backup must fail")
        } catch (_: IllegalStateException) {
            // Expected
        }

        // 2. Interrupted restore right after atomic DB file swap -> must auto-rollback from safety backup
        val inspection = repo.inspectSqliteBackup(Uri.fromFile(backupFile))
        try {
            repo.restoreSqliteBackup(
                inspection = inspection,
                faultHook = { stage -> if (stage == "after_atomic_replace") error("Simulated crash during Room reopen") }
            )
            fail("Interrupted restore must throw and trigger rollback")
        } catch (t: IllegalStateException) {
            assertTrue(t.message?.contains("استرجاع الحالة السابقة") == true)
        }

        // Verify live DB still contains pre-failure mutation AND server is back up
        assertTrue(server.isRunning.value)
        val liveCustomers = AppDatabase.getInstance(context).dao().getCustomers().map { it.name }
        assertTrue("Rollback must preserve pre-restore DB state", "عميل حالي قبل الفشل" in liveCustomers)
    }

    @Test
    fun test11_preservesFinancialRecordsAndRelationshipsAfterSqliteAndJsonRestore() = runBlocking {
        val (_, repo) = createTestHarness()
        val db = seedBaseData()
        val engine = AccountingEngine(db)

        val prod = engine.getProductsDto().first()
        val custBefore = db.dao().getCustomerById(1)!!
        val inv = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-12-01",
                paymentType = "credit",
                customerId = 1,
                warehouseId = 1,
                currencyId = 1,
                items = listOf(InvoiceItemDto(productId = prod.id, productName = prod.name, quantity = 2.0, price = 500.0))
            )
        )
        val postedInv = engine.postSalesInvoice(inv.id)
        val expectedBalanceAfterPost = AppDatabase.getInstance(context).dao().getCustomerById(1)!!.currentBalance
        assertTrue(expectedBalanceAfterPost > custBefore.currentBalance)
        val expectedJournalLinesCount = AppDatabase.getInstance(context).dao().getAllJournalLines().size
        val expectedSalesItemsCount = AppDatabase.getInstance(context).dao().getSalesInvoiceItems(postedInv.id).size

        // Export both SQLite and JSON
        val sqliteBackup = File(tempDir, "fin_sqlite.db")
        val jsonBackup = File(tempDir, "fin_json.json")
        repo.createFullSqliteBackup(Uri.fromFile(sqliteBackup))
        repo.exportJsonBackup(Uri.fromFile(jsonBackup))

        // Corrupt/wipe database content intentionally
        withContext(Dispatchers.IO) {
            AppDatabase.getInstance(context).clearAllTables()
            AccountingEngine(AppDatabase.getInstance(context)).ensureSeeded()
        }
        assertTrue(AppDatabase.getInstance(context).dao().getCustomers().none { it.currentBalance == expectedBalanceAfterPost })

        // Verify SQLite restore
        repo.restoreSqliteBackup(repo.inspectSqliteBackup(Uri.fromFile(sqliteBackup)))
        val daoSqlite = AppDatabase.getInstance(context).dao()
        assertEquals(expectedBalanceAfterPost.toDouble(), daoSqlite.getCustomerById(1)!!.currentBalance.toDouble(), 0.01)
        assertEquals(expectedJournalLinesCount, daoSqlite.getAllJournalLines().size)
        assertEquals(expectedSalesItemsCount, daoSqlite.getSalesInvoiceItems(postedInv.id).size)
        val sqliteDebits = daoSqlite.getAllJournalLines().fold(BigDecimal.ZERO) { a, l -> a.add(l.debit) }
        val sqliteCredits = daoSqlite.getAllJournalLines().fold(BigDecimal.ZERO) { a, l -> a.add(l.credit) }
        assertTrue("Trial balance must remain balanced after SQLite restore", sqliteDebits.subtract(sqliteCredits).abs() < BigDecimal("0.01"))

        // Clear and verify JSON FULL_RESTORE
        withContext(Dispatchers.IO) {
            AppDatabase.getInstance(context).clearAllTables()
            AccountingEngine(AppDatabase.getInstance(context)).ensureSeeded()
        }
        repo.importJsonBackup(repo.inspectJsonBackup(Uri.fromFile(jsonBackup)), JsonImportStrategy.FULL_RESTORE)
        val daoJson = AppDatabase.getInstance(context).dao()
        assertEquals(expectedBalanceAfterPost.toDouble(), daoJson.getCustomerById(1)!!.currentBalance.toDouble(), 0.01)
        assertEquals(expectedJournalLinesCount, daoJson.getAllJournalLines().size)
        assertEquals(expectedSalesItemsCount, daoJson.getSalesInvoiceItems(postedInv.id).size)
        val jsonDebits = daoJson.getAllJournalLines().fold(BigDecimal.ZERO) { a, l -> a.add(l.debit) }
        val jsonCredits = daoJson.getAllJournalLines().fold(BigDecimal.ZERO) { a, l -> a.add(l.credit) }
        assertTrue("Trial balance must remain balanced after JSON restore", jsonDebits.subtract(jsonCredits).abs() < BigDecimal("0.01"))
    }

    @Test
    fun test12_applicationContinuesNormalOperationsAfterRestore() = runBlocking {
        val (server, repo) = createTestHarness()
        assertTrue(server.startAndAwait())

        val backupFile = File(tempDir, "post_restore_ops.db")
        repo.createFullSqliteBackup(Uri.fromFile(backupFile))

        repo.restoreSqliteBackup(repo.inspectSqliteBackup(Uri.fromFile(backupFile)))

        // Perform live operations using reopened Room + AccountingEngine + HTTP server
        val engine = AccountingEngine(AppDatabase.getInstance(context))
        val prod = engine.getProductsDto().first()
        val beforeCount = AppDatabase.getInstance(context).dao().getSalesInvoices().count { it.status == "posted" }

        val newInv = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-12-01",
                paymentType = "cash",
                customerId = 1,
                warehouseId = 1,
                currencyId = 1,
                items = listOf(InvoiceItemDto(productId = prod.id, productName = prod.name, quantity = 1.0, price = 100.0))
            )
        )
        engine.postSalesInvoice(newInv.id)

        val token = httpLogin(server.baseUrl)
        val (statusCode, summaryBody) = httpGet("${server.baseUrl}dashboard/summary", token)
        assertEquals(200, statusCode)
        val summaryJson = JSONObject(summaryBody)
        assertEquals(beforeCount + 1, summaryJson.getInt("postedSalesCount"))
    }

    @Test
    fun test13_jsonAndSqliteBackupPreservesArbitraryDecimalPrecisionAndLegacyNumericJson() = runBlocking {
        val (_, repo) = createTestHarness()
        val db = seedBaseData()
        val highPrecision = BigDecimal("123.45678901")
        db.dao().insertCurrency(
            CurrencyEntity(
                no = 99,
                code = "XPREC",
                name = "عملة اختبار دقيقة",
                symbol = "XP",
                decimalPlaces = 6,
                exchangeRate = highPrecision,
                isDefault = false
            )
        )

        val sqliteFile = File(tempDir, "prec.db")
        val jsonFile = File(tempDir, "prec.json")
        repo.createFullSqliteBackup(Uri.fromFile(sqliteFile))
        repo.exportJsonBackup(Uri.fromFile(jsonFile))

        val exportedText = jsonFile.readText(Charsets.UTF_8)
        assertTrue("JSON export must encode exact BigDecimal string", exportedText.contains("\"123.45678901\""))

        // Wipe and restore from JSON -> exact 8-decimal BigDecimal preserved
        withContext(Dispatchers.IO) {
            AppDatabase.getInstance(context).clearAllTables()
            AccountingEngine(AppDatabase.getInstance(context)).ensureSeeded()
        }
        repo.importJsonBackup(repo.inspectJsonBackup(Uri.fromFile(jsonFile)), JsonImportStrategy.FULL_RESTORE)
        val restoredCurr = AppDatabase.getInstance(context).dao().getCurrencies().first { it.code == "XPREC" }
        assertEquals(0, highPrecision.compareTo(restoredCurr.exchangeRate))
        assertEquals(6, restoredCurr.decimalPlaces)

        // Wipe and restore from SQLite -> exact 8-decimal BigDecimal preserved
        withContext(Dispatchers.IO) {
            AppDatabase.getInstance(context).clearAllTables()
            AccountingEngine(AppDatabase.getInstance(context)).ensureSeeded()
        }
        repo.restoreSqliteBackup(repo.inspectSqliteBackup(Uri.fromFile(sqliteFile)))
        val sqliteCurr = AppDatabase.getInstance(context).dao().getCurrencies().first { it.code == "XPREC" }
        assertEquals(0, highPrecision.compareTo(sqliteCurr.exchangeRate))

        // Legacy numeric JSON backup (unquoted JSON numbers for exchangeRate) must deserialize & restore cleanly
        val rootObj = JSONObject(exportedText)
        val tablesObj = rootObj.getJSONObject("tables")
        val currArr = tablesObj.getJSONArray("currencies")
        for (i in 0 until currArr.length()) {
            val cObj = currArr.getJSONObject(i)
            if (cObj.getString("code") == "XPREC") {
                cObj.put("exchangeRate", 3.75) // unquoted JSON number!
            }
        }
        val envObj = JsonBackupCanonicalTestHelper.recomputeChecksum(rootObj)
        val legacyJsonFile = File(tempDir, "legacy_num.json").apply { writeText(envObj.toString(), Charsets.UTF_8) }
        val legacyInspect = repo.inspectJsonBackup(Uri.fromFile(legacyJsonFile))
        assertTrue(legacyInspect.errorMessage ?: "", legacyInspect.isValid)
        repo.importJsonBackup(legacyInspect, JsonImportStrategy.FULL_RESTORE)
        val legacyCurr = AppDatabase.getInstance(context).dao().getCurrencies().first { it.code == "XPREC" }
        assertEquals(0, BigDecimal("3.75").compareTo(legacyCurr.exchangeRate))
    }
}

private object JsonBackupCanonicalTestHelper {
    fun recomputeChecksum(root: JSONObject): JSONObject {
        val moshi = com.squareup.moshi.Moshi.Builder()
            .add(BigDecimalJsonAdapter())
            .addLast(com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory())
            .build()
        val tables = moshi.adapter(com.example.data.local.JsonBackupTables::class.java)
            .fromJson(root.getJSONObject("tables").toString())!!
        val canonical = moshi.adapter(com.example.data.local.JsonBackupTables::class.java).toJson(tables)
        val sha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        root.put("checksumSha256", sha)
        return root
    }
}
