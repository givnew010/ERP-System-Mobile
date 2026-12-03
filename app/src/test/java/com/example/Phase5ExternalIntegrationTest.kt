package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.network.AccountingRepository
import com.example.data.network.ChangePasswordRequest
import com.example.data.network.LoginRequest
import com.example.security.EncryptedSessionStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase5ExternalIntegrationTest {

    private lateinit var context: Context
    private lateinit var repository: AccountingRepository
    private var mockServer: HttpServer? = null
    private var mockBaseUrl: String = ""

    private val recordedRequests = CopyOnWriteArrayList<Pair<String, String?>>()

    @Volatile
    private var healthStatusCode: Int = 200

    @Volatile
    private var protectedResponseCode: Int? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppDatabase.closeInstance()
        val dbFile = AppDatabase.getDatabaseFile(context)
        AppDatabase.removeWalSidecarFiles(dbFile)
        if (dbFile.exists()) dbFile.delete()
        context.getSharedPreferences(EncryptedSessionStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()

        startMockExternalServer()
        val testKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        repository = AccountingRepository(context, testKey)
    }

    @After
    fun tearDown() {
        runCatching { runBlocking { repository.localServer.stopAndAwait() } }
        runCatching { mockServer?.stop(0) }
        mockServer = null
        AppDatabase.closeInstance()
    }

    private fun startMockExternalServer() {
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/api/v1") { exchange ->
            val path = exchange.requestURI.path
            val authHeader = exchange.requestHeaders.getFirst("Authorization")
            recordedRequests.add(path to authHeader)

            val reqBody = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }

            val (status, json) = when {
                path == "/api/v1/health" -> {
                    if (healthStatusCode == 200) {
                        200 to """{"ok":true,"status":"ok","service":"AlMizan Accounting API","version":"1.5.0","database":"connected","timestamp":"2026-12-03T12:00:00Z"}"""
                    } else {
                        healthStatusCode to """{"ok":false,"status":"degraded","service":"AlMizan Accounting API","version":"1.5.0","database":"disconnected"}"""
                    }
                }
                path == "/api/v1/auth/login" -> {
                    200 to """{
                        "token":"ext.jwt.token.v1",
                        "expiresAt":4102444800,
                        "user":{"id":1,"no":1,"username":"admin","name":"مدير النظام","email":"admin@almizan.local","role":"مدير النظام","isActive":true,"branchId":1,"permissions":[]}
                    }"""
                }
                path == "/api/v1/auth/change-password" -> {
                    assertTrue(reqBody.contains("newPass123"))
                    200 to """{
                        "token":"ext.jwt.token.v2",
                        "expiresAt":4102444800,
                        "user":{"id":1,"no":1,"username":"admin","name":"مدير النظام","email":"admin@almizan.local","role":"مدير النظام","isActive":true,"branchId":1,"permissions":[]}
                    }"""
                }
                path == "/api/v1/auth/logout" -> 200 to """{"ok":true,"message":"تم تسجيل الخروج"}"""
                protectedResponseCode != null -> {
                    val code = protectedResponseCode!!
                    code to """{"error":"error $code"}"""
                }
                path == "/api/v1/customers" -> {
                    200 to """[{"id":11,"no":101,"name":"عميل خارجي","phone":"0551234567","isActive":true,"openingBalance":150.0,"balanceType":"debit","currentBalance":275.5,"isTaxExempt":false}]"""
                }
                path == "/api/v1/currencies" -> {
                    200 to """[{"id":1,"no":1,"code":"SAR","name":"ريال","symbol":"ر.س","decimalPlaces":2,"exchangeRate":1.0,"isDefault":true}]"""
                }
                path == "/api/v1/audit-logs" -> {
                    200 to """[{"id":5,"tableName":"Customer","action":"CREATE","userName":"admin","summary":"إنشاء عميل خارجي","createdAt":"2026-12-03T12:00:00Z"}]"""
                }
                else -> 404 to """{"error":"not found"}"""
            }

            val bytes = json.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        srv.start()
        mockServer = srv
        mockBaseUrl = "http://127.0.0.1:${srv.address.port}/api/v1/"
    }

    @Test
    fun externalUrlValidationEnforcesHttpsOutsideLoopbackAndDebugEmulator() {
        val httpsUrl = repository.validateAndNormalizeExternalUrl("https://erp.company.com/api/v1")
        assertEquals("https://erp.company.com/api/v1/", httpsUrl)

        val loopbackUrl = repository.validateAndNormalizeExternalUrl("http://127.0.0.1:3000/api/v1")
        assertEquals("http://127.0.0.1:3000/api/v1/", loopbackUrl)

        if (BuildConfig.DEBUG) {
            val emuUrl = repository.validateAndNormalizeExternalUrl("http://10.0.2.2:3000/api/v1")
            assertEquals("http://10.0.2.2:3000/api/v1/", emuUrl)
        }

        try {
            repository.validateAndNormalizeExternalUrl("http://192.168.1.50:3000/api/v1/")
            fail("Expected plain HTTP remote host to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("HTTPS"))
        }

        try {
            repository.validateAndNormalizeExternalUrl("not-a-valid-url")
            fail("Expected malformed URL to fail")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun testExternalConnectionProbesHealthEndpointWithoutAuthHeader() = runBlocking {
        repository.setAuthToken("secret.should.not.leak")

        healthStatusCode = 200
        val okRes = repository.testExternalConnection(mockBaseUrl)
        assertTrue(okRes.ok)
        assertEquals("AlMizan Accounting API", okRes.service)
        assertEquals("connected", okRes.database)

        val healthReq = recordedRequests.last { it.first == "/api/v1/health" }
        assertNull("Health probe must not send Authorization header", healthReq.second)

        healthStatusCode = 503
        val failRes = repository.testExternalConnection(mockBaseUrl)
        assertFalse(failRes.ok)
    }

    @Test
    fun externalModeLoginParsesDtosAndRotatesTokenOnChangePassword() = runBlocking {
        repository.setApiConfig("external", mockBaseUrl, "tester")
        assertTrue(repository.isExternalMode())

        val loginResp = repository.api().login(LoginRequest("admin", "admin123"))
        assertEquals("ext.jwt.token.v1", loginResp.token)
        repository.persistSession(loginResp.token, loginResp.user, loginResp.expiresAt)

        val customers = repository.api().getCustomers()
        assertEquals(1, customers.size)
        assertEquals("عميل خارجي", customers.first().name)
        assertEquals(275.5, customers.first().currentBalance, 0.001)

        val currencies = repository.api().getCurrencies()
        assertEquals(2, currencies.first().decimalPlaces)

        val audits = repository.api().getAuditLogs()
        assertEquals("admin", audits.first().userName)
        assertTrue(audits.first().summary.contains("عميل خارجي"))

        val custReq = recordedRequests.last { it.first == "/api/v1/customers" }
        assertEquals("Bearer ext.jwt.token.v1", custReq.second)

        val changed = repository.api().changePassword(ChangePasswordRequest("admin123", "newPass123"))
        assertEquals("ext.jwt.token.v2", changed.token)
        repository.persistSession(changed.token, changed.user, changed.expiresAt)

        repository.api().getCustomers()
        val afterRotateReq = recordedRequests.last { it.first == "/api/v1/customers" }
        assertEquals("Bearer ext.jwt.token.v2", afterRotateReq.second)
    }

    @Test
    fun authInterceptorHandles401SessionExpiryAnd403ForbiddenProperly() = runBlocking {
        repository.setApiConfig("external", mockBaseUrl, "tester")
        val loginResp = repository.api().login(LoginRequest("admin", "admin123"))
        repository.persistSession(loginResp.token, loginResp.user, loginResp.expiresAt)

        // 403 should emit forbiddenFlow WITHOUT clearing active token/session
        protectedResponseCode = 403
        val forbiddenDeferred = async { repository.forbiddenFlow.first() }
        try {
            repository.api().getCustomers()
            fail("Expected 403 HttpException")
        } catch (e: retrofit2.HttpException) {
            assertEquals(403, e.code())
        }
        assertTrue(forbiddenDeferred.await().isNotBlank())
        assertEquals("ext.jwt.token.v1", repository.currentAuthToken())

        // 401 should emit sessionExpiredFlow AND clear active token/session
        protectedResponseCode = 401
        val expiredDeferred = async { repository.sessionExpiredFlow.first() }
        try {
            repository.api().getCustomers()
            fail("Expected 401 HttpException")
        } catch (e: retrofit2.HttpException) {
            assertEquals(401, e.code())
        }
        assertTrue(expiredDeferred.await().isNotBlank())
        assertNull(repository.currentAuthToken())
        assertNull(repository.restoreSessionIfValid())
    }

    @Test
    fun switchingModesEnforcesStrictSessionIsolationAndBlocksLocalBackupInExternalMode() = runBlocking {
        // Persist a session in local mode first
        repository.setApiConfig("local", mockBaseUrl, "tester")
        assertTrue(repository.localServer.startAndAwait())
        val localLogin = repository.api().login(LoginRequest("admin", "admin123"))
        repository.persistSession(localLogin.token, localLogin.user, localLogin.expiresAt)
        assertNotNull(repository.restoreSessionIfValid())

        // Switching to external mode immediately clears local token/session so there is zero cross-mode reuse
        repository.setApiConfig("external", mockBaseUrl, "tester")
        assertNull(repository.currentAuthToken())
        assertNull(repository.restoreSessionIfValid())

        // Local backup export/restore must be blocked in External Mode
        val dummyUri = Uri.fromFile(File(context.cacheDir, "blocked_external_backup.json"))
        try {
            repository.exportBackup(dummyUri)
            fail("Expected exportBackup to be blocked in external mode")
        } catch (_: IllegalStateException) {
        }
        try {
            repository.restoreBackup(dummyUri)
            fail("Expected restoreBackup to be blocked in external mode")
        } catch (_: IllegalStateException) {
        }
    }
}
