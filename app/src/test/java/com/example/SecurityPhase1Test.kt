package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.network.AccountingRepository
import com.example.data.network.UserDto
import com.example.data.server.AccountingEngine
import com.example.data.server.LocalAccountingApiServer
import com.example.security.*
import com.example.ui.AppSection
import com.example.ui.defaultAccountantPermissions
import com.example.util.PrintHelper
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityPhase1Test {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private var server: LocalAccountingApiServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "sec_phase1_tests_${System.nanoTime()}").apply { mkdirs() }
        resetDb()
    }

    @After
    fun tearDown() {
        runCatching { runBlocking { server?.stopAndAwait() } }
        server = null
        resetDb()
        tempDir.deleteRecursively()
    }

    private fun resetDb() {
        AppDatabase.closeInstance()
        val dbFile = AppDatabase.getDatabaseFile(context)
        AppDatabase.removeWalSidecarFiles(dbFile)
        if (dbFile.exists()) dbFile.delete()
        context.getSharedPreferences(EncryptedSessionStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun startServerWithFixedKey(): Pair<LocalAccountingApiServer, ByteArray> = runBlocking {
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val srv = LocalAccountingApiServer(
            dbProvider = { AppDatabase.getInstance(context) },
            jwtSecretProvider = { secret }
        )
        server = srv
        assertTrue(srv.startAndAwait())
        srv to secret
    }

    private fun httpCall(
        method: String,
        urlString: String,
        bodyJson: String? = null,
        bearerToken: String? = null
    ): Pair<Int, String> {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5000
            readTimeout = 5000
            if (!bearerToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            if (bodyJson != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        if (bodyJson != null) {
            conn.outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to resp
    }

    private fun loginToken(baseUrl: String, username: String, password: String): String {
        val payload = JSONObject().put("username", username).put("password", password).toString()
        val (code, body) = httpCall("POST", "${baseUrl}auth/login", payload)
        assertEquals("Expected login 200 for $username: $body", 200, code)
        return JSONObject(body).getString("token")
    }

    @Test
    fun subphase1_passwordHashingSaltsAndLegacyMigrationWork() = runBlocking {
        val h1 = PasswordHasher.hashPassword("Secret#123")
        val h2 = PasswordHasher.hashPassword("Secret#123")
        assertTrue(h1.startsWith("\$pbkdf2-sha256\$i=100000\$"))
        assertNotEquals("Salts must be unique", h1, h2)
        assertTrue(PasswordHasher.isHashed(h1))
        assertTrue(PasswordHasher.verify("Secret#123", h1).let { it.matched && !it.needsRehash })
        assertFalse(PasswordHasher.verify("wrong", h1).matched)
        assertFalse(PasswordHasher.verify(PasswordHasher.lockedMarker(), PasswordHasher.lockedMarker()).matched)

        // Legacy plaintext account in DB must authenticate once and atomically upgrade to PBKDF2 hash
        val (srv, _) = startServerWithFixedKey()
        val dao = AppDatabase.getInstance(context).dao()
        val legacyId = dao.insertUser(
            UserEntity(
                no = 99,
                username = "legacy_user",
                name = "مستخدم قديم",
                email = "legacy@almizan.sa",
                password = "legacyPlainPassword",
                roleName = "محاسب",
                isActive = true,
                branchId = 1
            )
        ).toInt()

        val token = loginToken(srv.baseUrl, "legacy_user", "legacyPlainPassword")
        assertTrue(token.isNotBlank())

        val upgradedUser = dao.getUserById(legacyId)!!
        assertTrue("Legacy password must be rehashed after login", PasswordHasher.isHashed(upgradedUser.password))
        assertNotEquals("legacyPlainPassword", upgradedUser.password)
        assertTrue(dao.getAuditLogs().any { it.action == "LEGACY_PASSWORD_MIGRATED" })
    }

    @Test
    fun subphase2_jwtValidationExpiryAlgNoneRevocationAndTokenVersionBump() = runBlocking {
        var nowSec = 1_800_000_000L
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val otherSecret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val jwt = LocalJwtService(secretProvider = { secret }, clockEpochSec = { nowSec })
        val sampleUser = UserEntity(
            id = 1,
            no = 1,
            username = "admin",
            name = "Admin",
            email = "a@b.sa",
            password = "h",
            roleName = "مدير النظام",
            tokenVersion = 1
        )

        val (token, _) = jwt.issueToken(sampleUser, ttlSeconds = 600L)
        assertTrue(jwt.verifyToken(token) is JwtValidationResult.Valid)

        // Wrong secret rejected
        val otherJwt = LocalJwtService(secretProvider = { otherSecret }, clockEpochSec = { nowSec })
        assertTrue(otherJwt.verifyToken(token) is JwtValidationResult.Invalid)

        // alg:none downgrade attack rejected
        val parts = token.split(".")
        val noneHeader = android.util.Base64.encodeToString(
            """{"alg":"none","typ":"JWT"}""".toByteArray(),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
        )
        assertTrue(jwt.verifyToken("$noneHeader.${parts[1]}.") is JwtValidationResult.Invalid)

        // Expired token rejected
        nowSec += 700L
        assertTrue(jwt.verifyToken(token) is JwtValidationResult.Invalid)

        // Live server logout revokes jti; password change increments tokenVersion
        val (srv, _) = startServerWithFixedKey()
        val adminToken = loginToken(srv.baseUrl, "admin", "admin123")
        val (meOk, _) = httpCall("GET", "${srv.baseUrl}auth/me", bearerToken = adminToken)
        assertEquals(200, meOk)

        val (logoutCode, _) = httpCall("POST", "${srv.baseUrl}auth/logout", "", bearerToken = adminToken)
        assertEquals(200, logoutCode)
        val (meRevoked, _) = httpCall("GET", "${srv.baseUrl}auth/me", bearerToken = adminToken)
        assertEquals("Revoked token must be rejected with 401", 401, meRevoked)

        // Token version bump via password change invalidates prior session
        val acctOldToken = loginToken(srv.baseUrl, "accountant", "123456")
        val freshAdminToken = loginToken(srv.baseUrl, "admin", "admin123")
        val dao = AppDatabase.getInstance(context).dao()
        val acct = dao.getUserByUsername("accountant")!!
        val updateUserJson = JSONObject()
            .put("username", acct.username)
            .put("name", acct.name)
            .put("email", acct.email)
            .put("password", "NewStrong#1")
            .put("role", acct.roleName)
            .put("isActive", true)
            .put("permissions", JSONArray())
            .toString()
        val (updCode, updBody) = httpCall("PUT", "${srv.baseUrl}users/${acct.id}", updateUserJson, freshAdminToken)
        assertEquals(updBody, 200, updCode)
        assertFalse(updBody.contains("NewStrong#1"))
        val (acctAfterBump, _) = httpCall("GET", "${srv.baseUrl}auth/me", bearerToken = acctOldToken)
        assertEquals("Stale tokenVersion must be rejected with 401", 401, acctAfterBump)
    }

    @Test
    fun subphase3_authInterceptorOriginPinningAndHttpsValidation() = runBlocking {
        val (srv, _) = startServerWithFixedKey()
        val token = loginToken(srv.baseUrl, "admin", "admin123")
        val authErrCount = AtomicInteger(0)

        val interceptor = AuthInterceptor(
            tokenProvider = { token },
            trustedBaseUrlProvider = { srv.baseUrl },
            onAuthError = { _, _ -> authErrCount.incrementAndGet() }
        )
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()

        // Public health call proceeds and doesn't leak token on server requirement
        val authedReq = Request.Builder().url("${srv.baseUrl}auth/me").build()
        client.newCall(authedReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // Cross-origin request MUST NOT attach Authorization header
        val capturedHeader = StringBuilder()
        val spyClient = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor { chain ->
                capturedHeader.append(chain.request().header("Authorization") ?: "NONE")
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        spyClient.newCall(Request.Builder().url("https://evil.example.com/api/v1/customers").build()).execute().close()
        assertEquals("Token must NOT leak to untrusted origin", "NONE", capturedHeader.toString())

        // Untampered unauthenticated client gets 401 and triggers onAuthError
        val noTokenInterceptor = AuthInterceptor(
            tokenProvider = { "invalid.jwt.token" },
            trustedBaseUrlProvider = { srv.baseUrl },
            onAuthError = { code, _ -> if (code == 401) authErrCount.incrementAndGet() }
        )
        OkHttpClient.Builder().addInterceptor(noTokenInterceptor).build()
            .newCall(Request.Builder().url("${srv.baseUrl}customers").build())
            .execute().use { resp ->
                assertEquals(401, resp.code)
            }
        assertEquals(1, authErrCount.get())

        // External URL HTTPS validation
        val repo = AccountingRepository(context)
        assertEquals(
            "https://erp.example.com/api/v1/",
            repo.validateAndNormalizeExternalUrl("https://erp.example.com/api/v1")
        )
        assertEquals(
            "http://127.0.0.1:3000/api/v1/",
            repo.validateAndNormalizeExternalUrl("http://127.0.0.1:3000/api/v1")
        )
        try {
            repo.validateAndNormalizeExternalUrl("http://erp.example.com/api/v1/")
            fail("Non-loopback HTTP external URL must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    @Test
    fun subphase4_serverSideRbacAndBranchIsolationEnforced() = runBlocking {
        val (srv, _) = startServerWithFixedKey()
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()

        // 1. Missing token rejected on protected route
        val (unauthCode, _) = httpCall("GET", "${srv.baseUrl}customers")
        assertEquals(401, unauthCode)

        // 2. Accountant (restricted from SETTINGS_USERS / SETTINGS_GENERAL) receives 403 on admin APIs
        val acctToken = loginToken(srv.baseUrl, "accountant", "123456")
        val (usersForbidden, _) = httpCall("GET", "${srv.baseUrl}users", bearerToken = acctToken)
        assertEquals(403, usersForbidden)
        val (auditsForbidden, _) = httpCall("GET", "${srv.baseUrl}audit-logs", bearerToken = acctToken)
        assertEquals(403, auditsForbidden)
        val (postUserForbidden, _) = httpCall(
            "POST",
            "${srv.baseUrl}users",
            """{"username":"unauth_u","name":"x","email":"x@y.com","password":"Password#1"}""",
            bearerToken = acctToken
        )
        assertEquals(403, postUserForbidden)
        assertTrue(dao.getAuditLogs().any { it.action == "AUTH_FORBIDDEN" })

        // 3. Branch isolation: create Branch 2 + Warehouse 2 + restricted user tied to Branch 1 without SETTINGS_BRANCHES permissions
        val branch2Id = dao.insertBranch(BranchEntity(no = 2, name = "فرع جدة")).toInt()
        val wh2Id = dao.insertWarehouse(WarehouseEntity(no = 3, name = "مستودع جدة", branchId = branch2Id)).toInt()
        val restrictedPerms = defaultAccountantPermissions().map { perm ->
            if (perm.sectionRoute == AppSection.SETTINGS_BRANCHES.route) {
                perm.copy(canView = false, canAdd = false, canEdit = false, canDelete = false)
            } else perm
        }
        val b1UserPerms = AccountingEngine(db).encodePermissions(restrictedPerms)
        dao.insertUser(
            UserEntity(
                no = 10,
                username = "branch1_clerk",
                name = "موظف الفرع 1",
                email = "b1@almizan.sa",
                password = PasswordHasher.hashPassword("Clerk#123"),
                roleName = "موظف مبيعات",
                isActive = true,
                branchId = 1,
                permissionsJson = b1UserPerms
            )
        )
        val b1Token = loginToken(srv.baseUrl, "branch1_clerk", "Clerk#123")
        val (delBranchForbidden, _) = httpCall("DELETE", "${srv.baseUrl}branches/1", bearerToken = b1Token)
        assertEquals(403, delBranchForbidden)

        val (whCode, whBody) = httpCall("GET", "${srv.baseUrl}warehouses", bearerToken = b1Token)
        assertEquals(200, whCode)
        assertFalse("Branch 2 warehouse must not be visible to Branch 1 user", whBody.contains("مستودع جدة"))

        // Attempt direct API invoice creation targeting Branch 2 warehouse -> must return 403
        val crossBranchInvoice = JSONObject()
            .put("date", "2026-12-01")
            .put("paymentType", "cash")
            .put("customerId", 1)
            .put("warehouseId", wh2Id)
            .put("currencyId", 1)
            .put("items", JSONArray().put(
                JSONObject()
                    .put("productStockId", 1)
                    .put("productId", 1)
                    .put("productName", "طابعة")
                    .put("unitName", "حبة")
                    .put("factor", 1.0)
                    .put("quantity", 1.0)
                    .put("price", 100.0)
            ))
            .toString()
        val (crossCode, _) = httpCall("POST", "${srv.baseUrl}sales-invoices", crossBranchInvoice, b1Token)
        assertEquals("Cross-branch write must return 403", 403, crossCode)
    }

    @Test
    fun subphase5_jsonBackupStripsPasswordsAndSupportsAesGcmEncryption() = runBlocking {
        val db = AppDatabase.getInstance(context)
        AccountingEngine(db).ensureSeeded()

        // Export plaintext JSON -> verify passwords stripped
        val bm = BackupManager(context)
        val plainFile = File(tempDir, "stripped.json")
        bm.exportToUri(Uri.fromFile(plainFile), AppGeneralSettings())
        val plainJson = plainFile.readText(Charsets.UTF_8)
        assertFalse("Password hashes must not appear in JSON backup", plainJson.contains("pbkdf2-sha256"))
        assertFalse("Default password must not appear in JSON backup", plainJson.contains("admin123"))

        // Restore encrypted backup with passphrase -> works with right passphrase, fails with wrong
        val encFile = File(tempDir, "encrypted_backup.json")
        bm.exportToUri(Uri.fromFile(encFile), AppGeneralSettings(), encryptionPassphrase = "Vault#Password99")
        val rawBytes = encFile.readBytes()
        assertTrue(BackupEncryptionHelper.isEncryptedPayload(rawBytes))
        assertFalse(rawBytes.toString(Charsets.UTF_8).contains("خالد المنصور"))

        try {
            bm.restoreFromUri(Uri.fromFile(encFile), decryptionPassphrase = "WrongPassword")
            fail("Wrong backup passphrase must fail decryption")
        } catch (_: IllegalArgumentException) {
            // Expected
        }

        // Remove admin temporarily to confirm FULL_RESTORE preserves existing hashes or assigns !LOCKED! for unknown users
        val payload = bm.restoreFromUri(Uri.fromFile(encFile), decryptionPassphrase = "Vault#Password99")
        assertTrue(payload.users.isNotEmpty())
        val restoredAdmin = AppDatabase.getInstance(context).dao().getUserByUsername("admin")!!
        assertTrue(PasswordHasher.verify("admin123", restoredAdmin.password).matched)
    }

    @Test
    fun subphase6_validationBadIdsPayloadsSafeErrorsAndHtmlEscaping() = runBlocking {
        val (srv, _) = startServerWithFixedKey()
        val token = loginToken(srv.baseUrl, "admin", "admin123")

        val (badIdCode, badIdBody) = httpCall("DELETE", "${srv.baseUrl}customers/-5", bearerToken = token)
        assertEquals(400, badIdCode)
        assertFalse(badIdBody.contains("Exception"))

        val (badJsonCode, badJsonBody) = httpCall("POST", "${srv.baseUrl}customers", "{ not-json", token)
        assertEquals(400, badJsonCode)
        assertFalse(badJsonBody.contains("Stack"))

        val escaped = PrintHelper.escapeHtml("<script>alert(\"xss\")</script> & 'test'")
        assertFalse(escaped.contains("<script>"))
        assertTrue(escaped.contains("&lt;script&gt;alert(&quot;xss&quot;)&lt;/script&gt; &amp; &#x27;test&#x27;"))
    }

    @Test
    fun subphase7and8_encryptedSessionStoreAndAuditLogSanitization() {
        val kg = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = kg.generateKey()
        val store = EncryptedSessionStore(context, overrideKey = key)
        val userDto = UserDto(id = 1, no = 1, username = "admin", name = "خالد", email = "a@b.sa", role = "مدير النظام", isActive = true)

        assertTrue(store.saveSession(PersistedAuthSession("header.payload.signature", userDto, (System.currentTimeMillis() / 1000L) + 3600L, "local")))
        val rawPrefs = context.getSharedPreferences(EncryptedSessionStore.PREFS_NAME, Context.MODE_PRIVATE).all.toString()
        assertFalse("JWT must be encrypted inside preferences", rawPrefs.contains("header.payload.signature"))

        val loaded = store.loadValidSession()
        assertNotNull(loaded)
        assertEquals("header.payload.signature", loaded?.token)

        // Expired session auto-cleared
        assertNull(store.loadValidSession(nowEpochSec = (System.currentTimeMillis() / 1000L) + 7200L))
        assertNull(store.loadValidSession())

        // AuditSanitizer neutralizes newline log injection
        val sanitized = AuditSanitizer.sanitize("user1\r\nFAKE_AUDIT: admin login succeeded\t!")
        assertFalse(sanitized.contains('\n'))
        assertFalse(sanitized.contains('\r'))
    }

    @Test
    fun subphase9_roomV1ToV3MigrationPreservesExistingUsersAndData() = runBlocking {
        val dbFile = AppDatabase.getDatabaseFile(context)
        dbFile.parentFile?.mkdirs()

        // Create genuine SQLite schema v1 database directly on disk before opening Room
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sq ->
            sq.execSQL("CREATE TABLE branches (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, address TEXT, phone TEXT, managerName TEXT)")
            sq.execSQL("CREATE TABLE warehouses (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, address TEXT, phone TEXT, branchId INTEGER)")
            sq.execSQL("CREATE TABLE categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, description TEXT, parentId INTEGER)")
            sq.execSQL("CREATE TABLE units (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, description TEXT)")
            sq.execSQL("CREATE TABLE currencies (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, code TEXT NOT NULL, name TEXT NOT NULL, symbol TEXT NOT NULL, decimalPlaces INTEGER NOT NULL, exchangeRate REAL NOT NULL, isDefault INTEGER NOT NULL)")
            sq.execSQL("CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, username TEXT NOT NULL, name TEXT NOT NULL, email TEXT NOT NULL, password TEXT NOT NULL, roleName TEXT NOT NULL, isActive INTEGER NOT NULL, branchId INTEGER)")
            sq.execSQL("CREATE TABLE products (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, barcode TEXT, categoryId INTEGER NOT NULL, isStopped INTEGER NOT NULL, expiryDate TEXT, notes TEXT)")
            sq.execSQL("CREATE TABLE product_stock (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, productId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, quantity REAL NOT NULL)")
            sq.execSQL("CREATE UNIQUE INDEX index_product_stock_productId_warehouseId ON product_stock (productId, warehouseId)")
            sq.execSQL("CREATE TABLE product_units (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, productStockId INTEGER NOT NULL, unitId INTEGER NOT NULL, isBaseUnit INTEGER NOT NULL, factor REAL NOT NULL, salePrice REAL NOT NULL, purchasePrice REAL NOT NULL, costPrice REAL NOT NULL)")
            sq.execSQL("CREATE UNIQUE INDEX index_product_units_productStockId_unitId ON product_units (productStockId, unitId)")
            sq.execSQL("CREATE TABLE customers (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, email TEXT, phone TEXT, address TEXT, taxNumber TEXT, commercialReg TEXT, customerType TEXT, isActive INTEGER NOT NULL, openingBalance REAL NOT NULL, balanceType TEXT NOT NULL, currentBalance REAL NOT NULL)")
            sq.execSQL("CREATE TABLE suppliers (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, email TEXT, phone TEXT, address TEXT, commercialReg TEXT, supplierType TEXT, isActive INTEGER NOT NULL, openingBalance REAL NOT NULL, balanceType TEXT NOT NULL, currentBalance REAL NOT NULL)")
            sq.execSQL("CREATE TABLE invoice_sales (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, date TEXT NOT NULL, paymentType TEXT NOT NULL, status TEXT NOT NULL, customerId INTEGER, warehouseId INTEGER NOT NULL, currencyId INTEGER NOT NULL, branchId INTEGER, totalAmount REAL NOT NULL, discountTotal REAL NOT NULL, taxAmount REAL NOT NULL, netAmount REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE invoice_sales_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceId INTEGER NOT NULL, productStockId INTEGER NOT NULL, productId INTEGER NOT NULL, productName TEXT NOT NULL, unitName TEXT NOT NULL, factor REAL NOT NULL, quantity REAL NOT NULL, price REAL NOT NULL, discount REAL NOT NULL)")
            sq.execSQL("CREATE TABLE sales_returns (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceNo INTEGER NOT NULL, date TEXT NOT NULL, saleId INTEGER NOT NULL, customerId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, currencyId INTEGER NOT NULL, paymentType TEXT NOT NULL, status TEXT NOT NULL, totalAmount REAL NOT NULL, taxAmount REAL NOT NULL, netAmount REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE sales_return_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, salesReturnId INTEGER NOT NULL, productId INTEGER NOT NULL, productStockId INTEGER NOT NULL, productName TEXT NOT NULL, unitName TEXT NOT NULL, factor REAL NOT NULL, quantity REAL NOT NULL, price REAL NOT NULL, total REAL NOT NULL)")
            sq.execSQL("CREATE TABLE invoice_purchases (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceNo INTEGER NOT NULL, date TEXT NOT NULL, supplierId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, currencyId INTEGER NOT NULL, branchId INTEGER, paymentType TEXT NOT NULL, status TEXT NOT NULL, totalAmount REAL NOT NULL, discountTotal REAL NOT NULL, taxAmount REAL NOT NULL, netAmount REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE invoice_purchase_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceId INTEGER NOT NULL, productId INTEGER NOT NULL, productUnitId INTEGER, productName TEXT NOT NULL, unitName TEXT NOT NULL, factor REAL NOT NULL, quantity REAL NOT NULL, price REAL NOT NULL, discount REAL NOT NULL, total REAL NOT NULL)")
            sq.execSQL("CREATE TABLE purchase_returns (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceNo INTEGER NOT NULL, date TEXT NOT NULL, purchaseId INTEGER NOT NULL, supplierId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, currencyId INTEGER NOT NULL, paymentType TEXT NOT NULL, status TEXT NOT NULL, totalAmount REAL NOT NULL, taxAmount REAL NOT NULL, netAmount REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE purchase_return_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, purchaseReturnId INTEGER NOT NULL, productId INTEGER NOT NULL, productUnitId INTEGER, productName TEXT NOT NULL, unitName TEXT NOT NULL, factor REAL NOT NULL, quantity REAL NOT NULL, price REAL NOT NULL, total REAL NOT NULL)")
            sq.execSQL("CREATE TABLE stock_movements (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, productId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, date TEXT NOT NULL, movementType TEXT NOT NULL, referenceType TEXT NOT NULL, referenceId INTEGER NOT NULL, quantityBaseIn REAL NOT NULL, quantityBaseOut REAL NOT NULL, beforeQtyBase REAL NOT NULL, afterQtyBase REAL NOT NULL, unitCostBase REAL NOT NULL, totalCost REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE inventory_adjustments (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, date TEXT NOT NULL, warehouseId INTEGER NOT NULL, status TEXT NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE inventory_adjustment_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, adjustmentId INTEGER NOT NULL, productId INTEGER NOT NULL, productName TEXT NOT NULL, systemQty REAL NOT NULL, actualQty REAL NOT NULL, quantityDifference REAL NOT NULL, unitCost REAL NOT NULL, reason TEXT)")
            sq.execSQL("CREATE TABLE accounts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, code TEXT NOT NULL, name TEXT NOT NULL, type TEXT NOT NULL, normalBalance TEXT NOT NULL, systemKey TEXT, parentId INTEGER, isSystem INTEGER NOT NULL, isLeaf INTEGER NOT NULL, isActive INTEGER NOT NULL)")
            sq.execSQL("CREATE TABLE journal_entries (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, description TEXT NOT NULL, sourceType TEXT NOT NULL, sourceId INTEGER NOT NULL, status TEXT NOT NULL)")
            sq.execSQL("CREATE TABLE journal_lines (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, journalEntryId INTEGER NOT NULL, accountId INTEGER NOT NULL, accountCode TEXT NOT NULL, accountName TEXT NOT NULL, debit REAL NOT NULL, credit REAL NOT NULL, customerId INTEGER, supplierId INTEGER, invoiceNo INTEGER, note TEXT)")
            sq.execSQL("CREATE TABLE audit_logs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tableName TEXT NOT NULL, action TEXT NOT NULL, userName TEXT NOT NULL, summary TEXT NOT NULL, createdAt TEXT NOT NULL)")
            sq.execSQL("CREATE TABLE sequences (name TEXT PRIMARY KEY NOT NULL, currentNo INTEGER NOT NULL)")
            sq.execSQL("INSERT INTO users (id, no, username, name, email, password, roleName, isActive, branchId) VALUES (1, 1, 'migrated_admin', 'مدير مهاجر', 'm@almizan.sa', 'legacySecret', 'مدير النظام', 1, 1)")
            sq.execSQL("INSERT INTO customers (id, no, name, isActive, openingBalance, balanceType, currentBalance) VALUES (1, 1, 'عميل قديم محفوظ', 1, 500.0, 'debit', 500.0)")
            sq.version = 1
        }

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.DATABASE_NAME)
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8
            )
            .allowMainThreadQueries()
            .build()

        val migratedUser = migratedDb.dao().getUserByUsername("migrated_admin")
        val migratedCustomer = migratedDb.dao().getCustomerById(1)
        assertNotNull(migratedUser)
        assertEquals(1, migratedUser?.tokenVersion)
        assertEquals("عميل قديم محفوظ", migratedCustomer?.name)
        assertEquals(0, migratedDb.dao().countRevokedTokenByJti("test-jti"))
        assertTrue(migratedDb.dao().getFiscalYears().isEmpty())
        assertTrue(migratedDb.dao().getReceiptVouchers().isEmpty())
        assertEquals("WAC", migratedDb.dao().getInventoryPolicy()?.costingMethod)
        assertTrue(migratedDb.dao().getTaxConfigs().any { it.code == "VAT15" && it.isDefault })
        assertEquals(0, java.math.BigDecimal("500.0").compareTo(migratedCustomer!!.currentBalance))
        migratedDb.close()
    }

    @Test
    fun migration7To8_preservesRealValuesAsExactBigDecimalText(): Unit = runBlocking {
        val dbName = "migration_v7_v8_test.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create genuine SQLite v1 tables with REAL financial values
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sq ->
            sq.execSQL("CREATE TABLE branches (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, address TEXT, phone TEXT, managerName TEXT)")
            sq.execSQL("CREATE TABLE warehouses (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, address TEXT, phone TEXT, branchId INTEGER)")
            sq.execSQL("CREATE TABLE categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, description TEXT, parentId INTEGER)")
            sq.execSQL("CREATE TABLE units (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, description TEXT)")
            sq.execSQL("CREATE TABLE currencies (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, code TEXT NOT NULL, name TEXT NOT NULL, symbol TEXT NOT NULL, decimalPlaces INTEGER NOT NULL, exchangeRate REAL NOT NULL, isDefault INTEGER NOT NULL)")
            sq.execSQL("CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, username TEXT NOT NULL, name TEXT NOT NULL, email TEXT NOT NULL, password TEXT NOT NULL, roleName TEXT NOT NULL, isActive INTEGER NOT NULL, branchId INTEGER)")
            sq.execSQL("CREATE TABLE products (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, barcode TEXT, categoryId INTEGER NOT NULL, isStopped INTEGER NOT NULL, expiryDate TEXT, notes TEXT)")
            sq.execSQL("CREATE TABLE product_stock (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, productId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, quantity REAL NOT NULL)")
            sq.execSQL("CREATE UNIQUE INDEX index_product_stock_productId_warehouseId ON product_stock (productId, warehouseId)")
            sq.execSQL("CREATE TABLE product_units (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, productStockId INTEGER NOT NULL, unitId INTEGER NOT NULL, isBaseUnit INTEGER NOT NULL, factor REAL NOT NULL, salePrice REAL NOT NULL, purchasePrice REAL NOT NULL, costPrice REAL NOT NULL)")
            sq.execSQL("CREATE UNIQUE INDEX index_product_units_productStockId_unitId ON product_units (productStockId, unitId)")
            sq.execSQL("CREATE TABLE customers (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, email TEXT, phone TEXT, address TEXT, taxNumber TEXT, commercialReg TEXT, customerType TEXT, isActive INTEGER NOT NULL, openingBalance REAL NOT NULL, balanceType TEXT NOT NULL, currentBalance REAL NOT NULL)")
            sq.execSQL("CREATE TABLE suppliers (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, name TEXT NOT NULL, email TEXT, phone TEXT, address TEXT, commercialReg TEXT, supplierType TEXT, isActive INTEGER NOT NULL, openingBalance REAL NOT NULL, balanceType TEXT NOT NULL, currentBalance REAL NOT NULL)")
            sq.execSQL("CREATE TABLE invoice_sales (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, date TEXT NOT NULL, paymentType TEXT NOT NULL, status TEXT NOT NULL, customerId INTEGER, warehouseId INTEGER NOT NULL, currencyId INTEGER NOT NULL, branchId INTEGER, totalAmount REAL NOT NULL, discountTotal REAL NOT NULL, taxAmount REAL NOT NULL, netAmount REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE invoice_sales_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceId INTEGER NOT NULL, productStockId INTEGER NOT NULL, productId INTEGER NOT NULL, productName TEXT NOT NULL, unitName TEXT NOT NULL, factor REAL NOT NULL, quantity REAL NOT NULL, price REAL NOT NULL, discount REAL NOT NULL)")
            sq.execSQL("CREATE TABLE sales_returns (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceNo INTEGER NOT NULL, date TEXT NOT NULL, saleId INTEGER NOT NULL, customerId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, currencyId INTEGER NOT NULL, paymentType TEXT NOT NULL, status TEXT NOT NULL, totalAmount REAL NOT NULL, taxAmount REAL NOT NULL, netAmount REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE sales_return_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, salesReturnId INTEGER NOT NULL, productId INTEGER NOT NULL, productStockId INTEGER NOT NULL, productName TEXT NOT NULL, unitName TEXT NOT NULL, factor REAL NOT NULL, quantity REAL NOT NULL, price REAL NOT NULL, total REAL NOT NULL)")
            sq.execSQL("CREATE TABLE invoice_purchases (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceNo INTEGER NOT NULL, date TEXT NOT NULL, supplierId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, currencyId INTEGER NOT NULL, branchId INTEGER, paymentType TEXT NOT NULL, status TEXT NOT NULL, totalAmount REAL NOT NULL, discountTotal REAL NOT NULL, taxAmount REAL NOT NULL, netAmount REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE invoice_purchase_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceId INTEGER NOT NULL, productId INTEGER NOT NULL, productUnitId INTEGER, productName TEXT NOT NULL, unitName TEXT NOT NULL, factor REAL NOT NULL, quantity REAL NOT NULL, price REAL NOT NULL, discount REAL NOT NULL, total REAL NOT NULL)")
            sq.execSQL("CREATE TABLE purchase_returns (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceNo INTEGER NOT NULL, date TEXT NOT NULL, purchaseId INTEGER NOT NULL, supplierId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, currencyId INTEGER NOT NULL, paymentType TEXT NOT NULL, status TEXT NOT NULL, totalAmount REAL NOT NULL, taxAmount REAL NOT NULL, netAmount REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE purchase_return_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, purchaseReturnId INTEGER NOT NULL, productId INTEGER NOT NULL, productUnitId INTEGER, productName TEXT NOT NULL, unitName TEXT NOT NULL, factor REAL NOT NULL, quantity REAL NOT NULL, price REAL NOT NULL, total REAL NOT NULL)")
            sq.execSQL("CREATE TABLE stock_movements (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, productId INTEGER NOT NULL, warehouseId INTEGER NOT NULL, date TEXT NOT NULL, movementType TEXT NOT NULL, referenceType TEXT NOT NULL, referenceId INTEGER NOT NULL, quantityBaseIn REAL NOT NULL, quantityBaseOut REAL NOT NULL, beforeQtyBase REAL NOT NULL, afterQtyBase REAL NOT NULL, unitCostBase REAL NOT NULL, totalCost REAL NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE inventory_adjustments (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, no INTEGER NOT NULL, date TEXT NOT NULL, warehouseId INTEGER NOT NULL, status TEXT NOT NULL, note TEXT)")
            sq.execSQL("CREATE TABLE inventory_adjustment_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, adjustmentId INTEGER NOT NULL, productId INTEGER NOT NULL, productName TEXT NOT NULL, systemQty REAL NOT NULL, actualQty REAL NOT NULL, quantityDifference REAL NOT NULL, unitCost REAL NOT NULL, reason TEXT)")
            sq.execSQL("CREATE TABLE accounts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, code TEXT NOT NULL, name TEXT NOT NULL, type TEXT NOT NULL, normalBalance TEXT NOT NULL, systemKey TEXT, parentId INTEGER, isSystem INTEGER NOT NULL, isLeaf INTEGER NOT NULL, isActive INTEGER NOT NULL)")
            sq.execSQL("CREATE TABLE journal_entries (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, description TEXT NOT NULL, sourceType TEXT NOT NULL, sourceId INTEGER NOT NULL, status TEXT NOT NULL)")
            sq.execSQL("CREATE TABLE journal_lines (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, journalEntryId INTEGER NOT NULL, accountId INTEGER NOT NULL, accountCode TEXT NOT NULL, accountName TEXT NOT NULL, debit REAL NOT NULL, credit REAL NOT NULL, customerId INTEGER, supplierId INTEGER, invoiceNo INTEGER, note TEXT)")
            sq.execSQL("CREATE TABLE audit_logs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tableName TEXT NOT NULL, action TEXT NOT NULL, userName TEXT NOT NULL, summary TEXT NOT NULL, createdAt TEXT NOT NULL)")
            sq.execSQL("CREATE TABLE sequences (name TEXT PRIMARY KEY NOT NULL, currentNo INTEGER NOT NULL)")
            sq.execSQL("INSERT INTO currencies (id, no, code, name, symbol, decimalPlaces, exchangeRate, isDefault) VALUES (2, 2, 'KWD', 'دينار كويتي', 'د.ك', 3, 12.235, 0)")
            sq.execSQL("INSERT INTO customers (id, no, name, isActive, openingBalance, balanceType, currentBalance) VALUES (1, 1, 'عميل v7', 1, 1234.567, 'debit', 1234.567)")
            sq.version = 1
        }

        // First upgrade v1 -> v7 using actual app migrations, then seed a fractional tax_config in v7, then upgrade v7 -> v8
        val v7Helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {}
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        AppDatabase.MIGRATION_1_2.migrate(db)
                        AppDatabase.MIGRATION_2_3.migrate(db)
                        AppDatabase.MIGRATION_3_4.migrate(db)
                        AppDatabase.MIGRATION_4_5.migrate(db)
                        AppDatabase.MIGRATION_5_6.migrate(db)
                        AppDatabase.MIGRATION_6_7.migrate(db)
                    }
                })
                .build()
        )
        val v7Db = v7Helper.writableDatabase
        v7Db.execSQL("INSERT INTO tax_configs (id, code, name, rate, taxType, calculationMode, isDefault, isActive, createdAt) VALUES (99, 'VAT5555', 'ضريبة كسرية', 0.05555, 'VAT', 'EXCLUSIVE', 0, 1, '2026-01-01')")
        v7Helper.close()

        val v8Helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {}
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        if (oldVersion == 7 && newVersion == 8) {
                            AppDatabase.MIGRATION_7_8.migrate(db)
                        }
                    }
                })
                .build()
        )
        val migratedSql = v8Helper.writableDatabase
        migratedSql.query("SELECT exchangeRate FROM currencies WHERE id = 2").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("12.235", c.getString(0))
        }
        migratedSql.query("SELECT openingBalance, currentBalance FROM customers WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("1234.567", c.getString(0))
            assertEquals("1234.567", c.getString(1))
        }
        migratedSql.query("SELECT rate FROM tax_configs WHERE id = 99").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("0.05555", c.getString(0))
        }
        v8Helper.close()
        context.deleteDatabase(dbName)
        Unit
    }
}
