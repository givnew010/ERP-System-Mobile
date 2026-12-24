package com.example.data.server

import com.example.data.local.*
import com.example.data.network.*
import com.example.security.JwtValidationResult
import com.example.security.LocalJwtService
import com.example.security.PasswordHasher
import com.example.ui.AppSection
import com.example.ui.PermissionAction
import com.example.ui.canView
import com.example.ui.hasPermission
import com.example.util.MoneyMath
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.*
import java.math.BigDecimal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ApiRequestLog(
    val method: String,
    val path: String,
    val statusCode: Int,
    val durationMs: Long,
    val timestamp: String
)

internal class HttpUnauthorizedException(message: String) : RuntimeException(message)
internal class HttpForbiddenException(message: String) : RuntimeException(message)
internal class HttpValidationException(message: String) : RuntimeException(message)
internal class HttpNotFoundException(message: String) : RuntimeException(message)

class LocalAccountingApiServer(
    private val dbProvider: () -> AppDatabase,
    jwtSecretProvider: (() -> ByteArray)? = null
) {
    constructor(db: AppDatabase) : this({ db }, null)

    internal val dao: AccountingDao get() = dbProvider().dao()
    internal val engine: AccountingEngine get() = AccountingEngine(dbProvider())
    private val phase2: AccountingPhase2Engine get() = AccountingPhase2Engine(engine)
    private val voucherEngine: AccountingVoucherExpenseEngine get() = AccountingVoucherExpenseEngine(engine)
    internal val moshi: Moshi = Moshi.Builder()
        .add(BigDecimalJsonAdapter())
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val fallbackEphemeralSecret: ByteArray by lazy {
        ByteArray(32).also { SecureRandom().nextBytes(it) }
    }

    internal val jwtService = LocalJwtService(
        secretProvider = jwtSecretProvider ?: { fallbackEphemeralSecret }
    )

    private val lifecycleLock = Any()
    @Volatile
    private var scope: CoroutineScope? = null
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var actualPort: Int = 18080
    @Volatile
    private var acceptingRequests: Boolean = false
    private val activeRequests = java.util.concurrent.atomic.AtomicInteger(0)

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _logs = MutableStateFlow<List<ApiRequestLog>>(emptyList())
    val logs: StateFlow<List<ApiRequestLog>> = _logs.asStateFlow()

    val baseUrl: String get() = "http://127.0.0.1:$actualPort/api/v1/"

    companion object {
        private const val MAX_HEADER_BYTES = 32 * 1024
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024
        internal const val DUPLICATE_QUERY_SENTINEL = "\u0000__DUPLICATE__"
        private val STRICT_POSITIVE_INT_REGEX = Regex("^[1-9]\\d*$")
        private val VALID_PAYMENT_TYPES = setOf("cash", "credit", "transfer")
    }

    fun start() {
        synchronized(lifecycleLock) {
            if (_isRunning.value && serverSocket?.isClosed == false) return
            val existingScope = scope
            val activeScope = if (existingScope != null && existingScope.isActive) {
                existingScope
            } else {
                CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
            }
            acceptingRequests = true
            activeScope.launch {
                try {
                    engine.ensureSeeded()
                    val socket = try {
                        ServerSocket(18080, 50, InetAddress.getByName("127.0.0.1"))
                    } catch (_: Exception) {
                        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
                    }
                    actualPort = socket.localPort
                    serverSocket = socket
                    _isRunning.value = true
                    while (isActive && !socket.isClosed && acceptingRequests) {
                        try {
                            val client = socket.accept()
                            if (!acceptingRequests) {
                                runCatching { client.close() }
                                break
                            }
                            launch { handleClient(client) }
                        } catch (_: Exception) {
                            if (socket.isClosed || !acceptingRequests) break
                        }
                    }
                } finally {
                    _isRunning.value = false
                }
            }
        }
    }

    suspend fun startAndAwait(timeoutMs: Long = 5000L): Boolean {
        start()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!_isRunning.value && System.currentTimeMillis() < deadline) {
            delay(25)
        }
        return _isRunning.value
    }

    fun stop() {
        synchronized(lifecycleLock) {
            acceptingRequests = false
            _isRunning.value = false
            runCatching { serverSocket?.close() }
            serverSocket = null
            scope?.cancel()
            scope = null
        }
    }

    suspend fun stopAndAwait(timeoutMs: Long = 3000L) {
        synchronized(lifecycleLock) {
            acceptingRequests = false
            _isRunning.value = false
            runCatching { serverSocket?.close() }
            serverSocket = null
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (activeRequests.get() > 0 && System.currentTimeMillis() < deadline) {
            delay(20)
        }
        synchronized(lifecycleLock) {
            scope?.cancel()
            scope = null
        }
    }

    private suspend fun handleClient(socket: Socket) {
        if (!acceptingRequests) {
            runCatching { socket.close() }
            return
        }
        activeRequests.incrementAndGet()
        val start = System.currentTimeMillis()
        var method = "GET"
        var path = "/"
        var status = 200
        try {
            socket.soTimeout = 10000
            val input = BufferedInputStream(socket.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var matched = 0
            while (headerBytes.size() < MAX_HEADER_BYTES) {
                val b = input.read()
                if (b == -1) break
                headerBytes.write(b)
                if ((matched == 0 && b == '\r'.code) ||
                    (matched == 1 && b == '\n'.code) ||
                    (matched == 2 && b == '\r'.code) ||
                    (matched == 3 && b == '\n'.code)
                ) {
                    matched++
                    if (matched == 4) break
                } else {
                    matched = if (b == '\r'.code) 1 else 0
                }
            }

            if (headerBytes.size() >= MAX_HEADER_BYTES) {
                writeHttpResponse(socket, 413, toJson(ApiStatusResponse(false, "حجم الترويسات كبير جداً")))
                status = 413
                return
            }

            val headerStr = headerBytes.toString("UTF-8")
            val lines = headerStr.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty().split(" ")
            var rawQuery = ""
            if (requestLine.size >= 2) {
                method = requestLine[0].uppercase(Locale.US)
                path = requestLine[1].substringBefore("?")
                rawQuery = requestLine[1].substringAfter("?", "")
            }

            var contentLength = 0
            var invalidContentLength = false
            var authHeader: String? = null
            for (line in lines.drop(1)) {
                val colonIdx = line.indexOf(':')
                if (colonIdx <= 0) continue
                val key = line.substring(0, colonIdx).trim().lowercase(Locale.US)
                val value = line.substring(colonIdx + 1).trim()
                when (key) {
                    "content-length" -> {
                        val parsed = value.toIntOrNull()
                        if (parsed == null || parsed < 0) {
                            invalidContentLength = true
                        } else {
                            contentLength = parsed
                        }
                    }
                    "authorization" -> authHeader = value
                }
            }

            val (code, jsonResponse) = when {
                invalidContentLength -> 400 to toJson(ApiStatusResponse(false, "قيمة Content-Length غير صالحة"))
                contentLength > MAX_BODY_BYTES -> 413 to toJson(ApiStatusResponse(false, "حجم البيانات المرسلة يتجاوز الحد المسموح به"))
                !acceptingRequests -> 503 to toJson(ApiStatusResponse(false, "الخادم متوقف مؤقتاً للصيانة والاستعادة"))
                else -> {
                    val bodyBytes = ByteArray(contentLength)
                    var readTotal = 0
                    while (readTotal < contentLength) {
                        val r = input.read(bodyBytes, readTotal, contentLength - readTotal)
                        if (r == -1) break
                        readTotal += r
                    }
                    val body = String(bodyBytes, 0, readTotal, Charsets.UTF_8)
                    val bearerToken = authHeader
                        ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
                        ?.substring(7)
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                    route(method, path, parseQueryParams(rawQuery), body, bearerToken)
                }
            }
            status = code
            writeHttpResponse(socket, code, jsonResponse)
        } catch (_: Exception) {
            status = 500
            runCatching {
                val err = toJson(ApiStatusResponse(false, "حدث خطأ داخلي أثناء معالجة الطلب"))
                writeHttpResponse(socket, 500, err)
            }
        } finally {
            activeRequests.decrementAndGet()
            runCatching { socket.close() }
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val entry = ApiRequestLog(method, path, status, System.currentTimeMillis() - start, ts)
            _logs.value = (listOf(entry) + _logs.value).take(40)
        }
    }

    private fun writeHttpResponse(socket: Socket, code: Int, jsonBody: String) {
        val respBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val statusText = when (code) {
            200 -> "OK"
            201 -> "Created"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            503 -> "Service Unavailable"
            else -> "Internal Server Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${respBytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(respBytes)
        out.flush()
    }

    internal inline fun <reified T> fromJson(json: String): T {
        if (json.isBlank()) throw HttpValidationException("محتوى الطلب (JSON) مطلوب")
        return runCatching { moshi.adapter(T::class.java).fromJson(json) }.getOrNull()
            ?: throw HttpValidationException("تنسيق بيانات JSON غير صالح أو حقول إلزامية مفقودة")
    }

    internal inline fun <reified T> toJson(value: T): String =
        moshi.adapter(T::class.java).toJson(value)

    internal inline fun <reified T> listToJson(list: List<T>): String {
        val type = Types.newParameterizedType(List::class.java, T::class.java)
        return moshi.adapter<List<T>>(type).toJson(list)
    }

    internal inline fun <reified T> parseJsonBody(json: String): T = fromJson(json)

    internal inline fun <reified T> toJsonStr(value: T): String = toJson(value)

    internal inline fun <reified T> listToJsonStr(list: List<T>): String = listToJson(list)

    internal fun parseIdSegment(segment: String): Int = parsePositiveId(segment)

    internal suspend fun resolveWhBranchId(warehouseId: Int): Int? = resolveWarehouseBranchId(warehouseId)

    private fun parsePositiveId(segment: String): Int {
        val id = segment.trim().toIntOrNull()
        if (id == null || id <= 0) throw HttpValidationException("معرف السجل غير صالح")
        return id
    }

    internal fun parseStrictOptionalPositiveId(raw: String?, label: String = "المعرف"): Int? {
        if (raw == null || raw.isEmpty()) return null
        if (raw == DUPLICATE_QUERY_SENTINEL) {
            throw HttpValidationException("تكرار معامل $label غير مسموح به")
        }
        if (!STRICT_POSITIVE_INT_REGEX.matches(raw)) {
            throw HttpValidationException("قيمة $label غير صالحة")
        }
        val n = raw.toLongOrNull() ?: throw HttpValidationException("قيمة $label غير صالحة")
        if (n <= 0L || n > Int.MAX_VALUE.toLong()) {
            throw HttpValidationException("قيمة $label غير صالحة")
        }
        return n.toInt()
    }

    private fun UserEntity.toDto(): UserDto = UserDto(
        id = id,
        no = no,
        username = username,
        name = name,
        email = email,
        role = roleName,
        isActive = isActive,
        branchId = branchId,
        permissions = engine.decodePermissions(permissionsJson)
    )

    internal data class AuthenticatedContext(
        val entity: UserEntity,
        val dto: UserDto,
        val jti: String,
        val expEpochSec: Long
    ) {
        val canManageAllBranches: Boolean
            get() = dto.hasPermission(AppSection.SETTINGS_BRANCHES, PermissionAction.EDIT) ||
                dto.hasPermission(AppSection.SETTINGS_BRANCHES, PermissionAction.ADD)

        val canAccessAllBranches: Boolean
            get() = entity.branchId == null || canManageAllBranches

        fun requireView(section: AppSection) {
            if (!dto.canView(section)) {
                throw HttpForbiddenException("ليس لديك صلاحية عرض لقسم ${section.titleAr}")
            }
        }

        fun requireAnyView(vararg sections: AppSection) {
            if (sections.none { dto.canView(it) }) {
                throw HttpForbiddenException("ليس لديك صلاحية الوصول إلى هذه البيانات")
            }
        }

        fun requireAction(section: AppSection, action: PermissionAction) {
            if (!dto.hasPermission(section, action)) {
                throw HttpForbiddenException("ليس لديك صلاحية ${action.labelAr} في ${section.titleAr}")
            }
        }

        fun requireBranchMatch(targetBranchId: Int?) {
            if (canAccessAllBranches) return
            val assigned = entity.branchId
                ?: throw HttpForbiddenException("غير مصرح لك بالوصول إلى سجلات فرع آخر")
            if (targetBranchId == null || targetBranchId != assigned) {
                throw HttpForbiddenException("غير مصرح لك بالوصول إلى سجلات فرع آخر")
            }
        }

        fun filterBranchMatch(targetBranchId: Int?): Boolean {
            if (canAccessAllBranches) return true
            val assigned = entity.branchId ?: return false
            return targetBranchId != null && targetBranchId == assigned
        }
    }

    private suspend fun authenticate(bearerToken: String?): AuthenticatedContext {
        val token = bearerToken ?: throw HttpUnauthorizedException("يرجى تسجيل الدخول للمتابعة")
        val verified = when (val res = jwtService.verifyToken(token)) {
            is JwtValidationResult.Valid -> res.claims
            is JwtValidationResult.Invalid -> throw HttpUnauthorizedException(res.reason)
        }
        if (dao.countRevokedTokenByJti(verified.jti) > 0) {
            throw HttpUnauthorizedException("تم إبطال جلسة الدخول، يرجى تسجيل الدخول مجدداً")
        }
        val userId = verified.userId ?: throw HttpUnauthorizedException("بيانات الجلسة غير صالحة")
        val liveUser = dao.getUserById(userId)
            ?: throw HttpUnauthorizedException("المستخدم لم يعد موجوداً")
        if (!liveUser.isActive) {
            throw HttpUnauthorizedException("تم إيقاف هذا الحساب من قبل المدير")
        }
        if (liveUser.tokenVersion != verified.ver) {
            throw HttpUnauthorizedException("انتهت صلاحية الجلسة بعد تحديث الأمان، يرجى تسجيل الدخول")
        }
        return AuthenticatedContext(
            entity = liveUser,
            dto = liveUser.toDto(),
            jti = verified.jti,
            expEpochSec = verified.exp
        )
    }

    private suspend fun resolveWarehouseBranchId(warehouseId: Int): Int? =
        dao.getWarehouses().firstOrNull { it.id == warehouseId }?.branchId

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (pair in rawQuery.split("&")) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            val k = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val v = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val dk = runCatching { URLDecoder.decode(k, "UTF-8") }.getOrDefault(k).trim()
            val dv = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            if (dk.isNotBlank()) {
                result[dk] = if (result.containsKey(dk)) DUPLICATE_QUERY_SENTINEL else dv
            }
        }
        return result
    }

    private suspend fun route(
        method: String,
        rawPath: String,
        queryParams: Map<String, String>,
        body: String,
        bearerToken: String?
    ): Pair<Int, String> {
        val path = rawPath.removePrefix("/api/v1")
        var currentActor = "مجهول"
        return try {
            if (method == "GET" && (path == "/health" || path.isEmpty())) {
                return 200 to toJson(
                    ApiHealthResponse(
                        ok = true,
                        status = "ok",
                        service = "AlMizan Local API",
                        version = "1.5.0",
                        database = "sqlite",
                        message = "ready"
                    )
                )
            }

            if (method == "POST" && path == "/auth/login") {
                val req = fromJson<LoginRequest>(body)
                val username = req.username.trim()
                if (username.isBlank() || req.password.isBlank()) {
                    throw HttpValidationException("اسم المستخدم وكلمة المرور مطلوبان")
                }
                val user = dao.getUserByUsername(username)
                val verify = if (user != null) {
                    PasswordHasher.verify(req.password, user.password)
                } else {
                    PasswordHasher.verify(req.password, PasswordHasher.lockedMarker())
                }
                if (user == null || !verify.matched) {
                    engine.audit("Auth", "AUTH_LOGIN_FAILED", "محاولة دخول فاشلة للمستخدم $username", username)
                    return 401 to toJson(ApiStatusResponse(false, "اسم المستخدم أو كلمة المرور غير صحيحة"))
                }
                if (!user.isActive) {
                    engine.audit("Auth", "AUTH_LOGIN_FAILED", "محاولة دخول لحساب موقوف: $username", username)
                    return 401 to toJson(ApiStatusResponse(false, "الحساب موقوف، يرجى التواصل مع مدير النظام"))
                }
                val activeUser = if (verify.needsRehash) {
                    val upgraded = user.copy(password = PasswordHasher.hashPassword(req.password))
                    dao.updateUser(upgraded)
                    engine.audit("User", "LEGACY_PASSWORD_MIGRATED", "ترقية تشفير كلمة مرور المستخدم $username", username)
                    upgraded
                } else {
                    user
                }
                dao.purgeExpiredRevokedTokens(System.currentTimeMillis() / 1000L)
                val (token, claims) = jwtService.issueToken(activeUser)
                engine.audit("Auth", "AUTH_LOGIN_SUCCESS", "تسجيل دخول ناجح للمستخدم $username", username)
                return 200 to toJson(
                    LoginResponse(
                        token = token,
                        user = activeUser.toDto(),
                        expiresAt = claims.exp
                    )
                )
            }

            val auth = authenticate(bearerToken)
            currentActor = auth.entity.username

            val response = when {
                method == "POST" && path == "/auth/logout" -> {
                    val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                    dao.insertRevokedToken(
                        RevokedTokenEntity(
                            jti = auth.jti,
                            userId = auth.entity.id,
                            expiresAtEpochSec = auth.expEpochSec,
                            revokedAt = ts
                        )
                    )
                    dao.purgeExpiredRevokedTokens(System.currentTimeMillis() / 1000L)
                    engine.audit("Auth", "AUTH_LOGOUT", "تسجيل خروج وإبطال التوكن", auth.entity.username)
                    200 to toJson(ApiStatusResponse(true, "تم تسجيل الخروج بنجاح"))
                }
                method == "POST" && path == "/auth/refresh" -> {
                    val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                    dao.insertRevokedToken(
                        RevokedTokenEntity(
                            jti = auth.jti,
                            userId = auth.entity.id,
                            expiresAtEpochSec = auth.expEpochSec,
                            revokedAt = ts
                        )
                    )
                    dao.purgeExpiredRevokedTokens(System.currentTimeMillis() / 1000L)
                    val (token, claims) = jwtService.issueToken(auth.entity)
                    200 to toJson(
                        LoginResponse(
                            token = token,
                            user = auth.dto,
                            expiresAt = claims.exp
                        )
                    )
                }
                method == "POST" && path == "/auth/change-password" -> {
                    val req = fromJson<ChangePasswordRequest>(body)
                    if (req.currentPassword.isBlank()) {
                        throw HttpValidationException("كلمة المرور الحالية مطلوبة")
                    }
                    val verify = PasswordHasher.verify(req.currentPassword, auth.entity.password)
                    if (!verify.matched) {
                        throw HttpValidationException("كلمة المرور الحالية غير صحيحة")
                    }
                    val strengthErr = PasswordHasher.validateNewPassword(req.newPassword)
                    if (strengthErr != null) {
                        throw HttpValidationException(strengthErr)
                    }
                    val newHash = PasswordHasher.hashPassword(req.newPassword)
                    val updated = auth.entity.copy(
                        password = newHash,
                        tokenVersion = auth.entity.tokenVersion + 1
                    )
                    dao.updateUser(updated)
                    val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                    dao.insertRevokedToken(
                        RevokedTokenEntity(
                            jti = auth.jti,
                            userId = auth.entity.id,
                            expiresAtEpochSec = auth.expEpochSec,
                            revokedAt = ts
                        )
                    )
                    dao.purgeExpiredRevokedTokens(System.currentTimeMillis() / 1000L)
                    engine.audit("User", "PASSWORD_CHANGE", "تغيير كلمة المرور للمستخدم ${updated.username}", updated.username)
                    val (token, claims) = jwtService.issueToken(updated)
                    200 to toJson(
                        LoginResponse(
                            token = token,
                            user = updated.toDto(),
                            expiresAt = claims.exp
                        )
                    )
                }
                method == "GET" && path == "/auth/me" -> 200 to toJson(auth.dto)
                method == "GET" && path == "/dashboard/summary" -> {
                    auth.requireView(AppSection.DASHBOARD)
                    val reqBranch = parseStrictOptionalPositiveId(queryParams["branchId"], "الفرع")
                    if (reqBranch != null) auth.requireBranchMatch(reqBranch)
                    val effBranch = if (auth.canAccessAllBranches) reqBranch else auth.entity.branchId
                    val reqWh = parseStrictOptionalPositiveId(queryParams["warehouseId"], "المستودع")
                    if (reqWh != null) auth.requireBranchMatch(resolveWarehouseBranchId(reqWh))
                    val fromDate = queryParams["fromDate"]?.trim()?.takeIf { it.isNotEmpty() }
                    val toDate = queryParams["toDate"]?.trim()?.takeIf { it.isNotEmpty() }
                    200 to toJson(engine.getDashboardSummary(fromDate, toDate, effBranch, reqWh))
                }
                method == "GET" && path == "/sequences/next" -> 200 to toJson(engine.getNextNumbers())
                else -> dispatchPhase4Routes(auth, method, path, queryParams, body)
                    ?: dispatchPhase3InventoryRoutes(auth, method, path, queryParams, body)
                    ?: dispatchSettingsAndMasterRoutes(auth, method, path, body)
                    ?: dispatchPartnerAndInventoryRoutes(auth, method, path, body)
                    ?: dispatchInvoiceRoutes(auth, method, path, body)
                    ?: dispatchPhase2AccountingRoutes(auth, method, path, queryParams, body)
                    ?: (404 to toJson(ApiStatusResponse(false, "المسار المطلوب غير موجود")))
            }
            response
        } catch (e: HttpUnauthorizedException) {
            401 to toJson(ApiStatusResponse(false, e.message ?: "غير مصرح"))
        } catch (e: HttpForbiddenException) {
            runCatching {
                engine.audit("Auth", "AUTH_FORBIDDEN", "رفض صلاحية على $method $path", currentActor)
            }
            403 to toJson(ApiStatusResponse(false, e.message ?: "ليس لديك صلاحية تنفيذ هذا الإجراء"))
        } catch (e: HttpNotFoundException) {
            404 to toJson(ApiStatusResponse(false, e.message ?: "السجل غير موجود"))
        } catch (e: HttpValidationException) {
            400 to toJson(ApiStatusResponse(false, e.message ?: "بيانات الطلب غير صالحة"))
        } catch (e: IllegalArgumentException) {
            400 to toJson(ApiStatusResponse(false, e.message ?: "بيانات الطلب غير صالحة"))
        } catch (e: IllegalStateException) {
            400 to toJson(ApiStatusResponse(false, e.message ?: "تعذر تنفيذ العملية"))
        } catch (_: Exception) {
            500 to toJson(ApiStatusResponse(false, "حدث خطأ داخلي أثناء معالجة الطلب"))
        }
    }

    private suspend fun dispatchSettingsAndMasterRoutes(
        auth: AuthenticatedContext,
        method: String,
        path: String,
        body: String
    ): Pair<Int, String>? = when {
        // Branches
        method == "GET" && path == "/branches" -> {
            auth.requireAnyView(
                AppSection.SETTINGS_BRANCHES,
                AppSection.SETTINGS_WAREHOUSES,
                AppSection.SETTINGS_GENERAL,
                AppSection.SETTINGS_USERS
            )
            val list = dao.getBranches()
                .filter { auth.canAccessAllBranches || it.id == auth.entity.branchId }
                .map { BranchDto(it.id, it.no, it.name, it.address, it.phone, it.managerName) }
            200 to listToJson(list)
        }
        method == "POST" && path == "/branches" -> {
            auth.requireAction(AppSection.SETTINGS_BRANCHES, PermissionAction.ADD)
            val dto = fromJson<BranchDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم الفرع مطلوب")
            val no = engine.nextSeq("branch")
            val id = dao.insertBranch(
                BranchEntity(
                    no = no,
                    name = dto.name.trim(),
                    address = dto.address?.trim(),
                    phone = dto.phone?.trim(),
                    managerName = dto.managerName?.trim()
                )
            ).toInt()
            engine.audit("Branch", "CREATE", "إضافة فرع ${dto.name.trim()}", auth.entity.username)
            201 to toJson(dto.copy(id = id, no = no, name = dto.name.trim()))
        }
        method == "PUT" && path.startsWith("/branches/") -> {
            auth.requireAction(AppSection.SETTINGS_BRANCHES, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val dto = fromJson<BranchDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم الفرع مطلوب")
            val existing = dao.getBranches().firstOrNull { it.id == id }
                ?: throw HttpNotFoundException("الفرع غير موجود")
            dao.updateBranch(
                BranchEntity(
                    id = id,
                    no = existing.no,
                    name = dto.name.trim(),
                    address = dto.address?.trim(),
                    phone = dto.phone?.trim(),
                    managerName = dto.managerName?.trim()
                )
            )
            engine.audit("Branch", "UPDATE", "تحديث فرع ${dto.name.trim()}", auth.entity.username)
            200 to toJson(dto.copy(id = id, no = existing.no, name = dto.name.trim()))
        }
        method == "DELETE" && path.startsWith("/branches/") -> {
            auth.requireAction(AppSection.SETTINGS_BRANCHES, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            dao.getBranches().firstOrNull { it.id == id } ?: throw HttpNotFoundException("الفرع غير موجود")
            dao.deleteBranch(id)
            engine.audit("Branch", "DELETE", "حذف فرع #$id", auth.entity.username)
            200 to toJson(ApiStatusResponse(true, "تم الحذف"))
        }

        // Categories
        method == "GET" && path == "/categories" -> {
            auth.requireAnyView(AppSection.CATEGORIES, AppSection.PRODUCTS, AppSection.REPORTS_PRODUCTS)
            200 to listToJson(dao.getCategories().map { CategoryDto(it.id, it.no, it.name, it.description, it.parentId) })
        }
        method == "POST" && path == "/categories" -> {
            auth.requireAction(AppSection.CATEGORIES, PermissionAction.ADD)
            val dto = fromJson<CategoryDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم التصنيف مطلوب")
            val no = engine.nextSeq("category")
            val id = dao.insertCategory(CategoryEntity(no = no, name = dto.name.trim(), description = dto.description?.trim(), parentId = dto.parentId)).toInt()
            engine.audit("Category", "CREATE", "إضافة تصنيف ${dto.name.trim()}", auth.entity.username)
            201 to toJson(dto.copy(id = id, no = no, name = dto.name.trim()))
        }
        method == "PUT" && path.startsWith("/categories/") -> {
            auth.requireAction(AppSection.CATEGORIES, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val dto = fromJson<CategoryDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم التصنيف مطلوب")
            val existing = dao.getCategories().firstOrNull { it.id == id }
                ?: throw HttpNotFoundException("التصنيف غير موجود")
            dao.updateCategory(CategoryEntity(id = id, no = existing.no, name = dto.name.trim(), description = dto.description?.trim(), parentId = dto.parentId))
            200 to toJson(dto.copy(id = id, no = existing.no, name = dto.name.trim()))
        }
        method == "DELETE" && path.startsWith("/categories/") -> {
            auth.requireAction(AppSection.CATEGORIES, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            if (dao.countProductsByCategory(id) > 0) {
                400 to toJson(ApiStatusResponse(false, "لا يمكن حذف تصنيف مرتبط بمنتجات"))
            } else {
                dao.deleteCategory(id)
                200 to toJson(ApiStatusResponse(true, "تم حذف التصنيف"))
            }
        }

        // Units
        method == "GET" && path == "/units" -> {
            auth.requireAnyView(AppSection.UNITS, AppSection.PRODUCTS)
            200 to listToJson(dao.getUnits().map { UnitDto(it.id, it.no, it.name, it.description) })
        }
        method == "POST" && path == "/units" -> {
            auth.requireAction(AppSection.UNITS, PermissionAction.ADD)
            val dto = fromJson<UnitDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم الوحدة مطلوب")
            val no = engine.nextSeq("unit")
            val id = dao.insertUnit(UnitEntity(no = no, name = dto.name.trim(), description = dto.description?.trim())).toInt()
            201 to toJson(dto.copy(id = id, no = no, name = dto.name.trim()))
        }
        method == "PUT" && path.startsWith("/units/") -> {
            auth.requireAction(AppSection.UNITS, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val dto = fromJson<UnitDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم الوحدة مطلوب")
            val existing = dao.getUnits().firstOrNull { it.id == id }
                ?: throw HttpNotFoundException("الوحدة غير موجودة")
            dao.updateUnit(UnitEntity(id = id, no = existing.no, name = dto.name.trim(), description = dto.description?.trim()))
            200 to toJson(dto.copy(id = id, no = existing.no, name = dto.name.trim()))
        }
        method == "DELETE" && path.startsWith("/units/") -> {
            auth.requireAction(AppSection.UNITS, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            if (dao.countProductUnitsByUnit(id) > 0) {
                400 to toJson(ApiStatusResponse(false, "لا يمكن حذف وحدة مستخدمة في المنتجات"))
            } else {
                dao.deleteUnit(id)
                200 to toJson(ApiStatusResponse(true, "تم حذف الوحدة"))
            }
        }

        // Currencies
        method == "GET" && path == "/currencies" -> {
            auth.requireAnyView(
                AppSection.SETTINGS_CURRENCIES,
                AppSection.SALES_INVOICE,
                AppSection.PURCHASE_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.PURCHASE_RETURN,
                AppSection.RECEIPT_VOUCHERS,
                AppSection.PAYMENT_VOUCHERS,
                AppSection.EXPENSES,
                AppSection.JOURNAL_ENTRIES,
                AppSection.OPENING_BALANCES,
                AppSection.SETTINGS_GENERAL
            )
            200 to listToJson(dao.getCurrencies().map {
                CurrencyDto(
                    id = it.id,
                    no = it.no,
                    code = it.code,
                    name = it.name,
                    symbol = it.symbol,
                    decimalPlaces = it.decimalPlaces,
                    exchangeRate = it.exchangeRate.toDouble(),
                    isDefault = it.isDefault,
                    exchangeRateDecimal = MoneyMath.formatDecimal(it.exchangeRate, 0),
                    decimal = it.decimalPlaces
                )
            })
        }
        method == "POST" && path == "/currencies" -> {
            auth.requireAction(AppSection.SETTINGS_CURRENCIES, PermissionAction.ADD)
            val dto = fromJson<CurrencyDto>(body)
            val rateBd = MoneyMath.roundFx(MoneyMath.bdOrNull(dto.exchangeRateDecimal) ?: MoneyMath.bdExact(dto.exchangeRate))
            if (dto.name.isBlank() || dto.code.isBlank() || rateBd <= BigDecimal.ZERO) {
                throw HttpValidationException("بيانات العملة وسعر الصرف غير صالحة")
            }
            val decPlaces = (dto.decimal ?: dto.decimalPlaces).coerceIn(0, 6)
            val no = engine.nextSeq("currency")
            val id = dao.insertCurrency(
                CurrencyEntity(
                    no = no,
                    code = dto.code.trim().uppercase(Locale.US),
                    name = dto.name.trim(),
                    symbol = dto.symbol.trim(),
                    decimalPlaces = decPlaces,
                    exchangeRate = rateBd,
                    isDefault = dto.isDefault
                )
            ).toInt()
            201 to toJson(
                dto.copy(
                    id = id,
                    no = no,
                    code = dto.code.trim().uppercase(Locale.US),
                    name = dto.name.trim(),
                    symbol = dto.symbol.trim(),
                    decimalPlaces = decPlaces,
                    exchangeRate = rateBd.toDouble(),
                    exchangeRateDecimal = MoneyMath.formatDecimal(rateBd, 0),
                    decimal = decPlaces
                )
            )
        }
        method == "PUT" && path.startsWith("/currencies/") -> {
            auth.requireAction(AppSection.SETTINGS_CURRENCIES, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val dto = fromJson<CurrencyDto>(body)
            val rateBd = MoneyMath.roundFx(MoneyMath.bdOrNull(dto.exchangeRateDecimal) ?: MoneyMath.bdExact(dto.exchangeRate))
            if (dto.name.isBlank() || dto.code.isBlank() || rateBd <= BigDecimal.ZERO) {
                throw HttpValidationException("بيانات العملة وسعر الصرف غير صالحة")
            }
            val existing = dao.getCurrencies().firstOrNull { it.id == id }
                ?: throw HttpNotFoundException("العملة غير موجودة")
            val decPlaces = (dto.decimal ?: dto.decimalPlaces).coerceIn(0, 6)
            dao.updateCurrency(
                CurrencyEntity(
                    id = id,
                    no = existing.no,
                    code = dto.code.trim().uppercase(Locale.US),
                    name = dto.name.trim(),
                    symbol = dto.symbol.trim(),
                    decimalPlaces = decPlaces,
                    exchangeRate = rateBd,
                    isDefault = dto.isDefault
                )
            )
            200 to toJson(
                dto.copy(
                    id = id,
                    no = existing.no,
                    code = dto.code.trim().uppercase(Locale.US),
                    name = dto.name.trim(),
                    symbol = dto.symbol.trim(),
                    decimalPlaces = decPlaces,
                    exchangeRate = rateBd.toDouble(),
                    exchangeRateDecimal = MoneyMath.formatDecimal(rateBd, 0),
                    decimal = decPlaces
                )
            )
        }
        method == "DELETE" && path.startsWith("/currencies/") -> {
            auth.requireAction(AppSection.SETTINGS_CURRENCIES, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            dao.deleteCurrency(id)
            200 to toJson(ApiStatusResponse(true, "تم حذف العملة"))
        }

        // Users
        method == "GET" && path == "/users" -> {
            auth.requireAction(AppSection.SETTINGS_USERS, PermissionAction.VIEW)
            200 to listToJson(dao.getUsers().map { it.toDto() })
        }
        method == "POST" && path == "/users" -> {
            auth.requireAction(AppSection.SETTINGS_USERS, PermissionAction.ADD)
            val req = fromJson<UserCreateRequest>(body)
            val rawJsonMap = runCatching {
                val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
                moshi.adapter<Map<String, Any?>>(mapType).fromJson(body)
            }.getOrNull() ?: throw HttpValidationException("صيغة بيانات المستخدم غير صالحة")
            val hasBranchIdField = rawJsonMap.containsKey("branchId")
            val effectiveBranchId: Int? = if (!hasBranchIdField) {
                auth.entity.branchId
                    ?: throw HttpValidationException("يجب تحديد الفرع صراحةً عند إنشاء مستخدم جديد")
            } else {
                val rawBranch = rawJsonMap["branchId"]
                if (rawBranch == null) {
                    if (!auth.canManageAllBranches) {
                        throw HttpForbiddenException("يتطلب إنشاء مستخدم شامل الفروع صلاحية إدارة الفروع")
                    }
                    null
                } else {
                    val parsedBranch = when (rawBranch) {
                        is Number -> {
                            val d = rawBranch.toDouble()
                            if (!d.isFinite() || d % 1.0 != 0.0 || d <= 0.0 || d > Int.MAX_VALUE) {
                                throw HttpValidationException("معرف الفرع غير صالح")
                            }
                            d.toInt()
                        }
                        else -> throw HttpValidationException("معرف الفرع غير صالح")
                    }
                    if (!auth.canAccessAllBranches) {
                        auth.requireBranchMatch(parsedBranch)
                    }
                    parsedBranch
                }
            }
            val username = req.username.trim()
            if (username.length < 3 || req.name.isBlank() || req.email.isBlank()) {
                throw HttpValidationException("اسم المستخدم والاسم الكامل والبريد مطلوبة")
            }
            if (dao.getUserByUsername(username) != null) {
                throw HttpValidationException("اسم المستخدم مسجل مسبقاً")
            }
            val strengthError = PasswordHasher.validateNewPassword(req.password)
            if (strengthError != null) throw HttpValidationException(strengthError)

            val hashedPassword = PasswordHasher.hashPassword(req.password)
            val no = engine.nextSeq("user")
            val permJson = engine.encodePermissions(req.permissions)
            val decoded = engine.decodePermissions(permJson)
            val id = dao.insertUser(
                UserEntity(
                    no = no,
                    username = username,
                    name = req.name.trim(),
                    email = req.email.trim(),
                    password = hashedPassword,
                    roleName = req.role.trim(),
                    isActive = req.isActive,
                    branchId = effectiveBranchId,
                    permissionsJson = permJson,
                    tokenVersion = 1
                )
            ).toInt()
            engine.audit("User", "CREATE", "إضافة المستخدم ${req.name.trim()}", auth.entity.username)
            engine.audit("User", "PERMISSION_CHANGE", "تعيين صلاحيات المستخدم $username", auth.entity.username)
            201 to toJson(UserDto(id, no, username, req.name.trim(), req.email.trim(), req.role.trim(), req.isActive, effectiveBranchId, decoded))
        }
        method == "PUT" && path.startsWith("/users/") -> {
            auth.requireAction(AppSection.SETTINGS_USERS, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val req = fromJson<UserCreateRequest>(body)
            val existing = dao.getUserById(id) ?: throw HttpNotFoundException("المستخدم غير موجود")
            val username = req.username.trim()
            if (username.length < 3 || req.name.isBlank() || req.email.isBlank()) {
                throw HttpValidationException("بيانات المستخدم غير مكتملة")
            }
            val conflict = dao.getUserByUsername(username)
            if (conflict != null && conflict.id != id) {
                throw HttpValidationException("اسم المستخدم مستخدم لحساب آخر")
            }

            val passwordChanged = req.password.isNotBlank()
            val newPasswordHash = if (passwordChanged) {
                val strengthError = PasswordHasher.validateNewPassword(req.password)
                if (strengthError != null) throw HttpValidationException(strengthError)
                PasswordHasher.hashPassword(req.password)
            } else {
                existing.password
            }

            val permJson = if (req.permissions.isEmpty()) existing.permissionsJson else engine.encodePermissions(req.permissions)
            val decoded = engine.decodePermissions(permJson)
            val permissionsChanged = req.permissions.isNotEmpty() && permJson != existing.permissionsJson
            val effectiveActive = if (id == 1) true else req.isActive
            val deactivated = existing.isActive && !effectiveActive
            val bumpVersion = passwordChanged || deactivated || (permissionsChanged && id != auth.entity.id)

            val updated = existing.copy(
                username = username,
                name = req.name.trim(),
                email = req.email.trim(),
                password = newPasswordHash,
                roleName = req.role.trim(),
                isActive = effectiveActive,
                branchId = req.branchId ?: existing.branchId,
                permissionsJson = permJson,
                tokenVersion = if (bumpVersion) existing.tokenVersion + 1 else existing.tokenVersion
            )
            dao.updateUser(updated)
            engine.audit("User", "UPDATE", "تحديث بيانات المستخدم $username", auth.entity.username)
            if (passwordChanged) {
                engine.audit("User", "PASSWORD_CHANGE", "تغيير كلمة مرور المستخدم $username", auth.entity.username)
            }
            if (permissionsChanged) {
                engine.audit("User", "PERMISSION_CHANGE", "تعديل صلاحيات المستخدم $username", auth.entity.username)
            }
            if (deactivated) {
                engine.audit("User", "ACCOUNT_DEACTIVATED", "تعطيل حساب المستخدم $username", auth.entity.username)
            }
            200 to toJson(updated.copy(permissionsJson = permJson).toDto().copy(permissions = decoded))
        }
        method == "DELETE" && path.startsWith("/users/") -> {
            auth.requireAction(AppSection.SETTINGS_USERS, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            if (id == 1 || id == auth.entity.id) {
                400 to toJson(ApiStatusResponse(false, "لا يمكن حذف مدير النظام الرئيسي أو الحساب النشط حالياً"))
            } else {
                dao.deleteUser(id)
                engine.audit("User", "DELETE", "حذف المستخدم #$id", auth.entity.username)
                200 to toJson(ApiStatusResponse(true, "تم حذف المستخدم"))
            }
        }
        else -> null
    }

    private suspend fun dispatchPartnerAndInventoryRoutes(
        auth: AuthenticatedContext,
        method: String,
        path: String,
        body: String
    ): Pair<Int, String>? = when {
        // Customers
        method == "GET" && path == "/customers" -> {
            auth.requireAnyView(
                AppSection.CUSTOMERS,
                AppSection.SALES_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.RECEIPT_VOUCHERS,
                AppSection.OPENING_BALANCES,
                AppSection.REPORTS_CUSTOMERS,
                AppSection.REPORTS_AGING,
                AppSection.REPORTS_SALES
            )
            200 to listToJson(dao.getCustomers().map {
                CustomerDto(
                    id = it.id, no = it.no, name = it.name, email = it.email, phone = it.phone,
                    address = it.address, taxNumber = it.taxNumber, commercialReg = it.commercialReg,
                    customerType = it.customerType, isActive = it.isActive, openingBalance = it.openingBalance.toDouble(),
                    balanceType = it.balanceType, currentBalance = it.currentBalance.toDouble(),
                    isTaxExempt = it.isTaxExempt, taxExemptionReason = it.taxExemptionReason,
                    openingBalanceDecimal = MoneyMath.formatDecimal(it.openingBalance),
                    currentBalanceDecimal = MoneyMath.formatDecimal(it.currentBalance)
                )
            })
        }
        method == "POST" && path == "/customers" -> {
            auth.requireAction(AppSection.CUSTOMERS, PermissionAction.ADD)
            val dto = fromJson<CustomerDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم العميل مطلوب")
            val no = engine.nextSeq("customer")
            val openBd = MoneyMath.round2(MoneyMath.bdOrNull(dto.openingBalanceDecimal) ?: MoneyMath.bdExact(dto.openingBalance))
            val id = dao.insertCustomer(
                CustomerEntity(
                    no = no,
                    name = dto.name.trim(),
                    email = dto.email?.trim(),
                    phone = dto.phone?.trim(),
                    address = dto.address?.trim(),
                    taxNumber = dto.taxNumber?.trim(),
                    commercialReg = dto.commercialReg?.trim(),
                    customerType = dto.customerType?.trim(),
                    isActive = dto.isActive,
                    openingBalance = openBd,
                    balanceType = if (dto.balanceType == "credit") "credit" else "debit",
                    currentBalance = openBd,
                    isTaxExempt = dto.isTaxExempt,
                    taxExemptionReason = dto.taxExemptionReason?.trim()?.takeIf { it.isNotEmpty() }
                )
            ).toInt()
            engine.audit("Customer", "CREATE", "إضافة عميل ${dto.name.trim()}", auth.entity.username)
            201 to toJson(
                dto.copy(
                    id = id,
                    no = no,
                    name = dto.name.trim(),
                    openingBalance = openBd.toDouble(),
                    currentBalance = openBd.toDouble(),
                    openingBalanceDecimal = MoneyMath.formatDecimal(openBd),
                    currentBalanceDecimal = MoneyMath.formatDecimal(openBd)
                )
            )
        }
        method == "POST" && path == "/customers/import" -> {
            auth.requireAction(AppSection.CUSTOMERS, PermissionAction.ADD)
            val req = fromJson<ImportCustomersRequest>(body)
            if (req.rows.isEmpty()) throw HttpValidationException("قائمة الاستيراد فارغة")
            var count = 0
            for (c in req.rows) {
                if (c.name.isBlank()) continue
                val no = engine.nextSeq("customer")
                val openBd = MoneyMath.round2(MoneyMath.bdOrNull(c.openingBalanceDecimal) ?: MoneyMath.bdExact(c.openingBalance))
                dao.insertCustomer(CustomerEntity(no = no, name = c.name.trim(), phone = c.phone?.trim(), address = c.address?.trim(), openingBalance = openBd, balanceType = c.balanceType, currentBalance = openBd, isActive = true))
                count++
            }
            engine.audit("Customer", "IMPORT", "استيراد $count عملاء", auth.entity.username)
            201 to toJson(ImportResponse(count, "تم استيراد $count عميل بنجاح"))
        }
        method == "PUT" && path.startsWith("/customers/") -> {
            auth.requireAction(AppSection.CUSTOMERS, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val dto = fromJson<CustomerDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم العميل مطلوب")
            val existing = dao.getCustomerById(id) ?: throw HttpNotFoundException("العميل غير موجود")
            val openBd = MoneyMath.round2(MoneyMath.bdOrNull(dto.openingBalanceDecimal) ?: MoneyMath.bdExact(dto.openingBalance))
            dao.updateCustomer(
                CustomerEntity(
                    id = id,
                    no = existing.no,
                    name = dto.name.trim(),
                    email = dto.email?.trim(),
                    phone = dto.phone?.trim(),
                    address = dto.address?.trim(),
                    taxNumber = dto.taxNumber?.trim(),
                    commercialReg = dto.commercialReg?.trim(),
                    customerType = dto.customerType?.trim(),
                    isActive = dto.isActive,
                    openingBalance = openBd,
                    balanceType = if (dto.balanceType == "credit") "credit" else "debit",
                    currentBalance = existing.currentBalance,
                    isTaxExempt = dto.isTaxExempt,
                    taxExemptionReason = dto.taxExemptionReason?.trim()?.takeIf { it.isNotEmpty() }
                )
            )
            200 to toJson(
                dto.copy(
                    id = id,
                    no = existing.no,
                    name = dto.name.trim(),
                    openingBalance = openBd.toDouble(),
                    currentBalance = existing.currentBalance.toDouble(),
                    openingBalanceDecimal = MoneyMath.formatDecimal(openBd),
                    currentBalanceDecimal = MoneyMath.formatDecimal(existing.currentBalance)
                )
            )
        }
        method == "DELETE" && path.startsWith("/customers/") -> {
            auth.requireAction(AppSection.CUSTOMERS, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            if (dao.countSalesByCustomer(id) > 0) {
                400 to toJson(ApiStatusResponse(false, "لا يمكن حذف عميل مرتبط بفواتير مبيعات"))
            } else {
                dao.deleteCustomer(id)
                200 to toJson(ApiStatusResponse(true, "تم حذف العميل"))
            }
        }
        method == "GET" && path.endsWith("/statement") && path.startsWith("/customers/") -> {
            auth.requireAnyView(AppSection.CUSTOMERS, AppSection.REPORTS_CUSTOMERS, AppSection.RECEIPT_VOUCHERS)
            val id = parsePositiveId(path.removePrefix("/customers/").removeSuffix("/statement"))
            val postedIds = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }.map { it.id }.toSet()
            val lines = dao.getJournalLinesByCustomer(id)
                .filter { it.journalEntryId in postedIds }
                .map {
                    JournalLineDto(
                        id = it.id, accountId = it.accountId, accountCode = it.accountCode, accountName = it.accountName,
                        debit = it.debit.toDouble(), credit = it.credit.toDouble(), currencyId = it.currencyId, exchangeRate = it.exchangeRate.toDouble(),
                        foreignDebit = it.foreignDebit.toDouble(), foreignCredit = it.foreignCredit.toDouble(), customerId = it.customerId,
                        supplierId = it.supplierId, invoiceNo = it.invoiceNo, note = it.note,
                        debitDecimal = MoneyMath.formatDecimal(it.debit),
                        creditDecimal = MoneyMath.formatDecimal(it.credit),
                        exchangeRateDecimal = MoneyMath.formatDecimal(it.exchangeRate, 0),
                        foreignDebitDecimal = MoneyMath.formatDecimal(it.foreignDebit),
                        foreignCreditDecimal = MoneyMath.formatDecimal(it.foreignCredit)
                    )
                }
            200 to listToJson(lines)
        }

        // Suppliers
        method == "GET" && path == "/suppliers" -> {
            auth.requireAnyView(
                AppSection.SUPPLIERS,
                AppSection.PURCHASE_INVOICE,
                AppSection.PURCHASE_RETURN,
                AppSection.PAYMENT_VOUCHERS,
                AppSection.OPENING_BALANCES,
                AppSection.REPORTS_AGING,
                AppSection.REPORTS_SUPPLIERS
            )
            200 to listToJson(dao.getSuppliers().map {
                SupplierDto(
                    id = it.id, no = it.no, name = it.name, email = it.email, phone = it.phone,
                    address = it.address, commercialReg = it.commercialReg, supplierType = it.supplierType,
                    isActive = it.isActive, openingBalance = it.openingBalance.toDouble(), balanceType = it.balanceType,
                    currentBalance = it.currentBalance.toDouble(), isTaxExempt = it.isTaxExempt,
                    taxExemptionReason = it.taxExemptionReason,
                    openingBalanceDecimal = MoneyMath.formatDecimal(it.openingBalance),
                    currentBalanceDecimal = MoneyMath.formatDecimal(it.currentBalance)
                )
            })
        }
        method == "POST" && path == "/suppliers" -> {
            auth.requireAction(AppSection.SUPPLIERS, PermissionAction.ADD)
            val dto = fromJson<SupplierDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم المورد مطلوب")
            val no = engine.nextSeq("supplier")
            val openBd = MoneyMath.round2(MoneyMath.bdOrNull(dto.openingBalanceDecimal) ?: MoneyMath.bdExact(dto.openingBalance))
            val id = dao.insertSupplier(
                SupplierEntity(
                    no = no,
                    name = dto.name.trim(),
                    email = dto.email?.trim(),
                    phone = dto.phone?.trim(),
                    address = dto.address?.trim(),
                    commercialReg = dto.commercialReg?.trim(),
                    supplierType = dto.supplierType?.trim(),
                    isActive = dto.isActive,
                    openingBalance = openBd,
                    balanceType = if (dto.balanceType == "debit") "debit" else "credit",
                    currentBalance = openBd,
                    isTaxExempt = dto.isTaxExempt,
                    taxExemptionReason = dto.taxExemptionReason?.trim()?.takeIf { it.isNotEmpty() }
                )
            ).toInt()
            engine.audit("Supplier", "CREATE", "إضافة مورد ${dto.name.trim()}", auth.entity.username)
            201 to toJson(
                dto.copy(
                    id = id,
                    no = no,
                    name = dto.name.trim(),
                    openingBalance = openBd.toDouble(),
                    currentBalance = openBd.toDouble(),
                    openingBalanceDecimal = MoneyMath.formatDecimal(openBd),
                    currentBalanceDecimal = MoneyMath.formatDecimal(openBd)
                )
            )
        }
        method == "POST" && path == "/suppliers/import" -> {
            auth.requireAction(AppSection.SUPPLIERS, PermissionAction.ADD)
            val req = fromJson<ImportSuppliersRequest>(body)
            if (req.rows.isEmpty()) throw HttpValidationException("قائمة الاستيراد فارغة")
            var count = 0
            for (s in req.rows) {
                if (s.name.isBlank()) continue
                val no = engine.nextSeq("supplier")
                val openBd = MoneyMath.round2(MoneyMath.bdOrNull(s.openingBalanceDecimal) ?: MoneyMath.bdExact(s.openingBalance))
                dao.insertSupplier(SupplierEntity(no = no, name = s.name.trim(), phone = s.phone?.trim(), address = s.address?.trim(), openingBalance = openBd, balanceType = s.balanceType, currentBalance = openBd, isActive = true))
                count++
            }
            engine.audit("Supplier", "IMPORT", "استيراد $count موردين", auth.entity.username)
            201 to toJson(ImportResponse(count, "تم استيراد $count مورد بنجاح"))
        }
        method == "PUT" && path.startsWith("/suppliers/") -> {
            auth.requireAction(AppSection.SUPPLIERS, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val dto = fromJson<SupplierDto>(body)
            if (dto.name.isBlank()) throw HttpValidationException("اسم المورد مطلوب")
            val existing = dao.getSupplierById(id) ?: throw HttpNotFoundException("المورد غير موجود")
            val openBd = MoneyMath.round2(MoneyMath.bdOrNull(dto.openingBalanceDecimal) ?: MoneyMath.bdExact(dto.openingBalance))
            dao.updateSupplier(
                SupplierEntity(
                    id = id,
                    no = existing.no,
                    name = dto.name.trim(),
                    email = dto.email?.trim(),
                    phone = dto.phone?.trim(),
                    address = dto.address?.trim(),
                    commercialReg = dto.commercialReg?.trim(),
                    supplierType = dto.supplierType?.trim(),
                    isActive = dto.isActive,
                    openingBalance = openBd,
                    balanceType = if (dto.balanceType == "debit") "debit" else "credit",
                    currentBalance = existing.currentBalance,
                    isTaxExempt = dto.isTaxExempt,
                    taxExemptionReason = dto.taxExemptionReason?.trim()?.takeIf { it.isNotEmpty() }
                )
            )
            200 to toJson(
                dto.copy(
                    id = id,
                    no = existing.no,
                    name = dto.name.trim(),
                    openingBalance = openBd.toDouble(),
                    currentBalance = existing.currentBalance.toDouble(),
                    openingBalanceDecimal = MoneyMath.formatDecimal(openBd),
                    currentBalanceDecimal = MoneyMath.formatDecimal(existing.currentBalance)
                )
            )
        }
        method == "DELETE" && path.startsWith("/suppliers/") -> {
            auth.requireAction(AppSection.SUPPLIERS, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            if (dao.countPurchasesBySupplier(id) > 0) {
                400 to toJson(ApiStatusResponse(false, "لا يمكن حذف مورد مرتبط بفواتير مشتريات"))
            } else {
                dao.deleteSupplier(id)
                200 to toJson(ApiStatusResponse(true, "تم حذف المورد"))
            }
        }
        method == "GET" && path.endsWith("/statement") && path.startsWith("/suppliers/") -> {
            auth.requireAnyView(AppSection.SUPPLIERS, AppSection.REPORTS_SUPPLIERS, AppSection.PAYMENT_VOUCHERS)
            val id = parsePositiveId(path.removePrefix("/suppliers/").removeSuffix("/statement"))
            val postedIds = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }.map { it.id }.toSet()
            val lines = dao.getJournalLinesBySupplier(id)
                .filter { it.journalEntryId in postedIds }
                .map {
                    JournalLineDto(
                        id = it.id, accountId = it.accountId, accountCode = it.accountCode, accountName = it.accountName,
                        debit = it.debit.toDouble(), credit = it.credit.toDouble(), currencyId = it.currencyId, exchangeRate = it.exchangeRate.toDouble(),
                        foreignDebit = it.foreignDebit.toDouble(), foreignCredit = it.foreignCredit.toDouble(), customerId = it.customerId,
                        supplierId = it.supplierId, invoiceNo = it.invoiceNo, note = it.note,
                        debitDecimal = MoneyMath.formatDecimal(it.debit),
                        creditDecimal = MoneyMath.formatDecimal(it.credit),
                        exchangeRateDecimal = MoneyMath.formatDecimal(it.exchangeRate, 0),
                        foreignDebitDecimal = MoneyMath.formatDecimal(it.foreignDebit),
                        foreignCreditDecimal = MoneyMath.formatDecimal(it.foreignCredit)
                    )
                }
            200 to listToJson(lines)
        }

        // Products
        method == "GET" && path == "/products" -> {
            auth.requireAnyView(
                AppSection.PRODUCTS,
                AppSection.SALES_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.PURCHASE_INVOICE,
                AppSection.PURCHASE_RETURN,
                AppSection.INVENTORY_COUNT,
                AppSection.WAREHOUSE_TRANSFERS,
                AppSection.STOCK_MOVEMENTS,
                AppSection.PRODUCT_BATCHES,
                AppSection.INVENTORY_VALUATION,
                AppSection.REPORTS_PRODUCTS
            )
            val list = engine.getProductsDto().filter {
                auth.filterBranchMatch(resolveWarehouseBranchId(it.warehouseId))
            }
            200 to listToJson(list)
        }
        method == "POST" && path == "/products" -> {
            auth.requireAction(AppSection.PRODUCTS, PermissionAction.ADD)
            val dto = fromJson<ProductDto>(body)
            validateProductDto(dto)
            auth.requireBranchMatch(resolveWarehouseBranchId(dto.warehouseId))
            201 to toJson(engine.saveProduct(dto.copy(id = 0, name = dto.name.trim())))
        }
        method == "POST" && path == "/products/import" -> {
            auth.requireAction(AppSection.PRODUCTS, PermissionAction.ADD)
            val req = fromJson<ImportProductsRequest>(body)
            if (req.rows.isEmpty()) throw HttpValidationException("قائمة المنتجات للاستيراد فارغة")
            var count = 0
            for (p in req.rows) {
                if (p.name.isBlank()) continue
                auth.requireBranchMatch(resolveWarehouseBranchId(p.warehouseId))
                engine.saveProduct(p.copy(id = 0, name = p.name.trim()))
                count++
            }
            201 to toJson(ImportResponse(count, "تم استيراد $count منتج بنجاح"))
        }
        method == "PUT" && path.startsWith("/products/") -> {
            auth.requireAction(AppSection.PRODUCTS, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val dto = fromJson<ProductDto>(body)
            validateProductDto(dto)
            auth.requireBranchMatch(resolveWarehouseBranchId(dto.warehouseId))
            200 to toJson(engine.saveProduct(dto.copy(id = id, name = dto.name.trim())))
        }
        method == "DELETE" && path.startsWith("/products/") -> {
            auth.requireAction(AppSection.PRODUCTS, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            if (dao.countMovementsByProduct(id) > 0) {
                400 to toJson(ApiStatusResponse(false, "لا يمكن حذف منتج له حركات مخزنية"))
            } else {
                dao.getStocksByProduct(id).forEach { dao.deleteProductUnitsByStock(it.id) }
                dao.deleteProductStockByProduct(id)
                dao.deleteProduct(id)
                200 to toJson(ApiStatusResponse(true, "تم حذف المنتج"))
            }
        }
        else -> null
    }

    private suspend fun dispatchInvoiceRoutes(
        auth: AuthenticatedContext,
        method: String,
        path: String,
        body: String
    ): Pair<Int, String>? = when {
        // Sales Invoices
        method == "GET" && path == "/sales-invoices" -> {
            auth.requireAnyView(AppSection.SALES_INVOICE, AppSection.SALES_RETURN, AppSection.REPORTS_SALES)
            val branchResolver = BranchResolver.load(dao)
            val list = dao.getSalesInvoices()
                .filter { auth.filterBranchMatch(branchResolver.getSalesBranch(it.id)) }
                .map { engine.getSalesInvoiceDto(it.id) }
            200 to listToJson(list)
        }
        method == "POST" && path == "/sales-invoices" -> {
            auth.requireAction(AppSection.SALES_INVOICE, PermissionAction.ADD)
            val dto = fromJson<SalesInvoiceDto>(body)
            validateInvoicePayload(dto.paymentType, dto.items)
            val whBranch = resolveWarehouseBranchId(dto.warehouseId)
            auth.requireBranchMatch(whBranch)
            val effectiveBranch = if (auth.canAccessAllBranches) whBranch else auth.entity.branchId
            201 to toJson(engine.saveSalesInvoice(dto.copy(id = 0, branchId = effectiveBranch)))
        }
        method == "PUT" && path.startsWith("/sales-invoices/") -> {
            auth.requireAction(AppSection.SALES_INVOICE, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getSalesInvoiceById(id) ?: throw HttpNotFoundException("فاتورة المبيعات غير موجودة")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getSalesBranch(id))
            val dto = fromJson<SalesInvoiceDto>(body)
            validateInvoicePayload(dto.paymentType, dto.items)
            val whBranch = resolveWarehouseBranchId(dto.warehouseId)
            auth.requireBranchMatch(whBranch)
            200 to toJson(engine.saveSalesInvoice(dto.copy(id = id, branchId = existing.branchId ?: whBranch)))
        }
        method == "POST" && path.startsWith("/sales-invoices/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.SALES_INVOICE, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/sales-invoices/").removeSuffix("/post"))
            dao.getSalesInvoiceById(id) ?: throw HttpNotFoundException("فاتورة المبيعات غير موجودة")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getSalesBranch(id))
            200 to toJson(engine.postSalesInvoice(id))
        }
        method == "DELETE" && path.startsWith("/sales-invoices/") -> {
            auth.requireAction(AppSection.SALES_INVOICE, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val inv = dao.getSalesInvoiceById(id) ?: throw HttpNotFoundException("فاتورة المبيعات غير موجودة")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getSalesBranch(id))
            if (inv.status == "posted") {
                400 to toJson(ApiStatusResponse(false, "لا يمكن حذف فاتورة مرحلة"))
            } else {
                dao.deleteSalesInvoiceItems(id)
                dao.deleteSalesInvoice(id)
                200 to toJson(ApiStatusResponse(true, "تم حذف الفاتورة"))
            }
        }

        // Sales Returns
        method == "GET" && path == "/sales-returns" -> {
            auth.requireAnyView(AppSection.SALES_RETURN, AppSection.REPORTS_SALES)
            val branchResolver = BranchResolver.load(dao)
            val list = dao.getSalesReturns()
                .filter { auth.filterBranchMatch(branchResolver.getSalesReturnBranch(it.id)) }
                .map { engine.getSalesReturnDto(it.id) }
            200 to listToJson(list)
        }
        method == "POST" && path == "/sales-returns" -> {
            auth.requireAction(AppSection.SALES_RETURN, PermissionAction.ADD)
            val dto = fromJson<SalesReturnDto>(body)
            validateInvoicePayload(dto.paymentType, dto.items)
            val retWhBranch = resolveWarehouseBranchId(dto.warehouseId)
            auth.requireBranchMatch(retWhBranch)
            val refSale = dao.getSalesInvoiceById(dto.saleId)
                ?: throw HttpNotFoundException("فاتورة المبيعات المرجعية غير موجودة")
            val saleWhBranch = resolveWarehouseBranchId(refSale.warehouseId)
            auth.requireBranchMatch(BranchResolver.resolveConsistentOptionalBranchId(refSale.branchId, saleWhBranch))
            val resolvedBranchId = try {
                BranchResolver.resolveRequiredBranchId(dto.branchId, retWhBranch, refSale.branchId, saleWhBranch)
            } catch (e: IllegalStateException) {
                return 400 to toJson(ApiStatusResponse(false, e.message ?: "تعذر تحديد الفرع المرتبط بالمستند"))
            }
            201 to toJson(engine.saveSalesReturn(dto.copy(id = 0, branchId = resolvedBranchId)))
        }
        method == "POST" && path.startsWith("/sales-returns/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.SALES_RETURN, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/sales-returns/").removeSuffix("/post"))
            dao.getSalesReturnById(id) ?: throw HttpNotFoundException("مردود المبيعات غير موجود")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getSalesReturnBranch(id))
            200 to toJson(engine.postSalesReturn(id))
        }
        method == "DELETE" && path.startsWith("/sales-returns/") -> {
            auth.requireAction(AppSection.SALES_RETURN, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val sr = dao.getSalesReturnById(id) ?: throw HttpNotFoundException("مردود المبيعات غير موجود")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getSalesReturnBranch(id))
            if (sr.status != "draft") {
                val msg = if (sr.status == "posted") "لا يمكن حذف مردود مرحل" else "لا يمكن حذف مردود مبيعات إلا في حالة المسودة (الحالة الحالية: ${sr.status})"
                400 to toJson(ApiStatusResponse(false, msg))
            } else {
                dao.deleteSalesReturnItems(id)
                dao.deleteSalesReturn(id)
                200 to toJson(ApiStatusResponse(true, "تم الحذف"))
            }
        }

        // Purchase Invoices
        method == "GET" && path == "/purchase-invoices" -> {
            auth.requireAnyView(AppSection.PURCHASE_INVOICE, AppSection.PURCHASE_RETURN)
            val branchResolver = BranchResolver.load(dao)
            val list = dao.getPurchaseInvoices()
                .filter { auth.filterBranchMatch(branchResolver.getPurchaseBranch(it.id)) }
                .map { engine.getPurchaseInvoiceDto(it.id) }
            200 to listToJson(list)
        }
        method == "POST" && path == "/purchase-invoices" -> {
            auth.requireAction(AppSection.PURCHASE_INVOICE, PermissionAction.ADD)
            val dto = fromJson<PurchaseInvoiceDto>(body)
            validateInvoicePayload(dto.paymentType, dto.items)
            val whBranch = resolveWarehouseBranchId(dto.warehouseId)
            auth.requireBranchMatch(whBranch)
            val effectiveBranch = if (auth.canAccessAllBranches) whBranch else auth.entity.branchId
            201 to toJson(engine.savePurchaseInvoice(dto.copy(id = 0, branchId = effectiveBranch)))
        }
        method == "PUT" && path.startsWith("/purchase-invoices/") -> {
            auth.requireAction(AppSection.PURCHASE_INVOICE, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getPurchaseInvoiceById(id) ?: throw HttpNotFoundException("فاتورة المشتريات غير موجودة")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getPurchaseBranch(id))
            val dto = fromJson<PurchaseInvoiceDto>(body)
            validateInvoicePayload(dto.paymentType, dto.items)
            val whBranch = resolveWarehouseBranchId(dto.warehouseId)
            auth.requireBranchMatch(whBranch)
            200 to toJson(engine.savePurchaseInvoice(dto.copy(id = id, branchId = existing.branchId ?: whBranch)))
        }
        method == "POST" && path.startsWith("/purchase-invoices/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.PURCHASE_INVOICE, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/purchase-invoices/").removeSuffix("/post"))
            dao.getPurchaseInvoiceById(id) ?: throw HttpNotFoundException("فاتورة المشتريات غير موجودة")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getPurchaseBranch(id))
            200 to toJson(engine.postPurchaseInvoice(id))
        }
        method == "DELETE" && path.startsWith("/purchase-invoices/") -> {
            auth.requireAction(AppSection.PURCHASE_INVOICE, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val inv = dao.getPurchaseInvoiceById(id) ?: throw HttpNotFoundException("فاتورة المشتريات غير موجودة")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getPurchaseBranch(id))
            if (inv.status == "posted") 400 to toJson(ApiStatusResponse(false, "لا يمكن حذف فاتورة مرحلة"))
            else {
                dao.deletePurchaseInvoiceItems(id)
                dao.deletePurchaseInvoice(id)
                200 to toJson(ApiStatusResponse(true, "تم الحذف"))
            }
        }

        // Purchase Returns
        method == "GET" && path == "/purchase-returns" -> {
            auth.requireView(AppSection.PURCHASE_RETURN)
            val branchResolver = BranchResolver.load(dao)
            val list = dao.getPurchaseReturns()
                .filter { auth.filterBranchMatch(branchResolver.getPurchaseReturnBranch(it.id)) }
                .map { engine.getPurchaseReturnDto(it.id) }
            200 to listToJson(list)
        }
        method == "POST" && path == "/purchase-returns" -> {
            auth.requireAction(AppSection.PURCHASE_RETURN, PermissionAction.ADD)
            val dto = fromJson<PurchaseReturnDto>(body)
            validateInvoicePayload(dto.paymentType, dto.items)
            val retWhBranch = resolveWarehouseBranchId(dto.warehouseId)
            auth.requireBranchMatch(retWhBranch)
            val refPurchase = dao.getPurchaseInvoiceById(dto.purchaseId)
                ?: throw HttpNotFoundException("فاتورة المشتريات المرجعية غير موجودة")
            val purchaseWhBranch = resolveWarehouseBranchId(refPurchase.warehouseId)
            auth.requireBranchMatch(BranchResolver.resolveConsistentOptionalBranchId(refPurchase.branchId, purchaseWhBranch))
            val resolvedBranchId = try {
                BranchResolver.resolveRequiredBranchId(dto.branchId, retWhBranch, refPurchase.branchId, purchaseWhBranch)
            } catch (e: IllegalStateException) {
                return 400 to toJson(ApiStatusResponse(false, e.message ?: "تعذر تحديد الفرع المرتبط بالمستند"))
            }
            201 to toJson(engine.savePurchaseReturn(dto.copy(id = 0, branchId = resolvedBranchId)))
        }
        method == "POST" && path.startsWith("/purchase-returns/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.PURCHASE_RETURN, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/purchase-returns/").removeSuffix("/post"))
            dao.getPurchaseReturnById(id) ?: throw HttpNotFoundException("مردود المشتريات غير موجود")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getPurchaseReturnBranch(id))
            200 to toJson(engine.postPurchaseReturn(id))
        }
        method == "DELETE" && path.startsWith("/purchase-returns/") -> {
            auth.requireAction(AppSection.PURCHASE_RETURN, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val pr = dao.getPurchaseReturnById(id) ?: throw HttpNotFoundException("مردود المشتريات غير موجود")
            val branchResolver = BranchResolver.load(dao)
            auth.requireBranchMatch(branchResolver.getPurchaseReturnBranch(id))
            if (pr.status != "draft") {
                val msg = if (pr.status == "posted") "لا يمكن حذف مردود مرحل" else "لا يمكن حذف مردود مشتريات إلا في حالة المسودة (الحالة الحالية: ${pr.status})"
                400 to toJson(ApiStatusResponse(false, msg))
            } else {
                dao.deletePurchaseReturnItems(id)
                dao.deletePurchaseReturn(id)
                200 to toJson(ApiStatusResponse(true, "تم الحذف"))
            }
        }
        else -> null
    }

    private suspend fun dispatchPhase2AccountingRoutes(
        auth: AuthenticatedContext,
        method: String,
        path: String,
        queryParams: Map<String, String>,
        body: String
    ): Pair<Int, String>? = when {
        // Chart of Accounts & Account Ledger
        method == "GET" && path == "/accounts" -> {
            auth.requireAnyView(
                AppSection.CHART_OF_ACCOUNTS,
                AppSection.JOURNAL_ENTRIES,
                AppSection.RECEIPT_VOUCHERS,
                AppSection.PAYMENT_VOUCHERS,
                AppSection.EXPENSES,
                AppSection.OPENING_BALANCES,
                AppSection.REPORTS_FINANCIAL,
                AppSection.REPORTS_AGING
            )
            val qBranch = parseStrictOptionalPositiveId(queryParams["branchId"], "الفرع")
            if (qBranch != null) auth.requireBranchMatch(qBranch)
            val effectiveBranch = if (auth.canAccessAllBranches) qBranch else auth.entity.branchId
            200 to listToJson(phase2.getAccounts(effectiveBranch))
        }
        method == "POST" && path == "/accounts" -> {
            auth.requireAction(AppSection.CHART_OF_ACCOUNTS, PermissionAction.ADD)
            val req = fromJson<AccountSaveRequest>(body)
            201 to toJson(phase2.saveAccount(req.copy(id = 0), auth.entity.username))
        }
        method == "GET" && path.startsWith("/accounts/") && path.endsWith("/ledger") -> {
            auth.requireAnyView(AppSection.CHART_OF_ACCOUNTS, AppSection.REPORTS_FINANCIAL)
            val id = parsePositiveId(path.removePrefix("/accounts/").removeSuffix("/ledger"))
            val qBranch = parseStrictOptionalPositiveId(queryParams["branchId"], "الفرع")
            if (qBranch != null) auth.requireBranchMatch(qBranch)
            val effectiveBranch = if (auth.canAccessAllBranches) qBranch else auth.entity.branchId
            val fromParam = queryParams["from"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: queryParams["fromDate"]?.trim()?.takeIf { it.isNotEmpty() }
            val toParam = queryParams["to"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: queryParams["toDate"]?.trim()?.takeIf { it.isNotEmpty() }
            200 to toJson(phase2.getAccountLedger(id, fromParam, toParam, effectiveBranch))
        }
        method == "POST" && path.startsWith("/accounts/") && path.endsWith("/toggle-active") -> {
            auth.requireAction(AppSection.CHART_OF_ACCOUNTS, PermissionAction.EDIT)
            val id = parsePositiveId(path.removePrefix("/accounts/").removeSuffix("/toggle-active"))
            200 to toJson(phase2.toggleAccountActive(id, auth.entity.username))
        }
        method == "PUT" && path.startsWith("/accounts/") -> {
            auth.requireAction(AppSection.CHART_OF_ACCOUNTS, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val req = fromJson<AccountSaveRequest>(body)
            200 to toJson(phase2.saveAccount(req.copy(id = id), auth.entity.username))
        }
        method == "DELETE" && path.startsWith("/accounts/") -> {
            auth.requireAction(AppSection.CHART_OF_ACCOUNTS, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            phase2.deleteAccount(id, auth.entity.username)
            200 to toJson(ApiStatusResponse(true, "تم حذف الحساب بنجاح"))
        }

        // Journal Entries (Manual Draft, Post, Reverse)
        method == "GET" && path == "/journal-entries" -> {
            auth.requireAnyView(AppSection.JOURNAL_ENTRIES, AppSection.REPORTS_FINANCIAL, AppSection.FISCAL_PERIODS)
            val assigned = auth.entity.branchId
            val list = phase2.getJournalEntries().filter { je ->
                if (auth.canAccessAllBranches || assigned == null) true
                else je.branchId == assigned ||
                    je.lines.any { l -> l.branchId == assigned } ||
                    (je.branchId == null && je.lines.all { l -> l.branchId == null })
            }
            200 to listToJson(list)
        }
        method == "POST" && path == "/journal-entries" -> {
            auth.requireAction(AppSection.JOURNAL_ENTRIES, PermissionAction.ADD)
            val req = fromJson<JournalEntrySaveRequest>(body)
            val lineBranches = req.lines.mapNotNull { it.branchId }.distinct()
            lineBranches.forEach { auth.requireBranchMatch(it) }
            val effBranch = if (auth.canAccessAllBranches) {
                if (lineBranches.size > 1) null else BranchResolver.resolveRequiredBranchId(req.branchId, *lineBranches.toTypedArray())
            } else {
                auth.entity.branchId
            }
            auth.requireBranchMatch(effBranch)
            201 to toJson(phase2.saveManualJournalEntry(req.copy(id = 0, branchId = effBranch), auth.entity.username))
        }
        method == "POST" && path.startsWith("/journal-entries/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.JOURNAL_ENTRIES, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/journal-entries/").removeSuffix("/post"))
            val existing = dao.getJournalEntryById(id) ?: throw HttpNotFoundException("القيد غير موجود")
            auth.requireBranchMatch(existing.branchId)
            dao.getJournalLinesByEntry(id).mapNotNull { it.branchId }.distinct().forEach { auth.requireBranchMatch(it) }
            200 to toJson(phase2.postJournalEntry(id, auth.entity.username))
        }
        method == "POST" && path.startsWith("/journal-entries/") && path.endsWith("/reverse") -> {
            auth.requireAction(AppSection.JOURNAL_ENTRIES, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/journal-entries/").removeSuffix("/reverse"))
            val existing = dao.getJournalEntryById(id) ?: throw HttpNotFoundException("القيد غير موجود")
            auth.requireBranchMatch(existing.branchId)
            dao.getJournalLinesByEntry(id).mapNotNull { it.branchId }.distinct().forEach { auth.requireBranchMatch(it) }
            val req = if (body.isBlank()) ReversalRequest() else fromJson<ReversalRequest>(body)
            200 to toJson(phase2.reverseJournalEntry(id, req, auth.entity.username))
        }
        method == "PUT" && path.startsWith("/journal-entries/") -> {
            auth.requireAction(AppSection.JOURNAL_ENTRIES, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getJournalEntryById(id) ?: throw HttpNotFoundException("القيد غير موجود")
            auth.requireBranchMatch(existing.branchId)
            dao.getJournalLinesByEntry(id).mapNotNull { it.branchId }.distinct().forEach { auth.requireBranchMatch(it) }
            val req = fromJson<JournalEntrySaveRequest>(body)
            val lineBranches = req.lines.mapNotNull { it.branchId }.distinct()
            lineBranches.forEach { auth.requireBranchMatch(it) }
            val effBranch = if (auth.canAccessAllBranches) {
                if (lineBranches.size > 1) null else (req.branchId ?: existing.branchId)
            } else {
                existing.branchId ?: auth.entity.branchId
            }
            auth.requireBranchMatch(effBranch)
            200 to toJson(phase2.saveManualJournalEntry(req.copy(id = id, branchId = effBranch), auth.entity.username))
        }
        method == "DELETE" && path.startsWith("/journal-entries/") -> {
            auth.requireAction(AppSection.JOURNAL_ENTRIES, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getJournalEntryById(id) ?: throw HttpNotFoundException("القيد غير موجود")
            auth.requireBranchMatch(existing.branchId)
            dao.getJournalLinesByEntry(id).mapNotNull { it.branchId }.distinct().forEach { auth.requireBranchMatch(it) }
            phase2.deleteDraftJournalEntry(id, auth.entity.username)
            200 to toJson(ApiStatusResponse(true, "تم حذف مسودة القيد"))
        }

        // Customer Receipt Vouchers
        method == "GET" && path == "/receipt-vouchers" -> {
            auth.requireAnyView(AppSection.RECEIPT_VOUCHERS, AppSection.CUSTOMERS, AppSection.REPORTS_CUSTOMERS)
            val list = voucherEngine.getReceiptVouchers().filter { auth.filterBranchMatch(it.branchId) }
            200 to listToJson(list)
        }
        method == "POST" && path == "/receipt-vouchers" -> {
            auth.requireAction(AppSection.RECEIPT_VOUCHERS, PermissionAction.ADD)
            val dto = fromJson<ReceiptVoucherDto>(body)
            val effBranch = if (auth.canAccessAllBranches) BranchResolver.resolveRequiredBranchId(dto.branchId) else auth.entity.branchId
            auth.requireBranchMatch(effBranch)
            201 to toJson(voucherEngine.saveReceiptVoucher(dto.copy(id = 0, branchId = effBranch), auth.entity.username))
        }
        method == "POST" && path.startsWith("/receipt-vouchers/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.RECEIPT_VOUCHERS, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/receipt-vouchers/").removeSuffix("/post"))
            val existing = dao.getReceiptVoucherById(id) ?: throw HttpNotFoundException("سند القبض غير موجود")
            auth.requireBranchMatch(existing.branchId)
            200 to toJson(voucherEngine.postReceiptVoucher(id, auth.entity.username))
        }
        method == "POST" && path.startsWith("/receipt-vouchers/") && path.endsWith("/reverse") -> {
            auth.requireAction(AppSection.RECEIPT_VOUCHERS, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/receipt-vouchers/").removeSuffix("/reverse"))
            val existing = dao.getReceiptVoucherById(id) ?: throw HttpNotFoundException("سند القبض غير موجود")
            auth.requireBranchMatch(existing.branchId)
            val req = if (body.isBlank()) ReversalRequest() else fromJson<ReversalRequest>(body)
            200 to toJson(voucherEngine.reverseReceiptVoucher(id, req, auth.entity.username))
        }
        method == "PUT" && path.startsWith("/receipt-vouchers/") -> {
            auth.requireAction(AppSection.RECEIPT_VOUCHERS, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getReceiptVoucherById(id) ?: throw HttpNotFoundException("سند القبض غير موجود")
            auth.requireBranchMatch(existing.branchId)
            val dto = fromJson<ReceiptVoucherDto>(body)
            200 to toJson(voucherEngine.saveReceiptVoucher(dto.copy(id = id, branchId = existing.branchId), auth.entity.username))
        }
        method == "DELETE" && path.startsWith("/receipt-vouchers/") -> {
            auth.requireAction(AppSection.RECEIPT_VOUCHERS, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getReceiptVoucherById(id) ?: throw HttpNotFoundException("سند القبض غير موجود")
            auth.requireBranchMatch(existing.branchId)
            voucherEngine.deleteReceiptVoucher(id, auth.entity.username)
            200 to toJson(ApiStatusResponse(true, "تم حذف سند القبض"))
        }

        // Supplier & General Payment Vouchers
        method == "GET" && path == "/payment-vouchers" -> {
            auth.requireAnyView(AppSection.PAYMENT_VOUCHERS, AppSection.SUPPLIERS, AppSection.REPORTS_SUPPLIERS)
            val list = voucherEngine.getPaymentVouchers().filter { auth.filterBranchMatch(it.branchId) }
            200 to listToJson(list)
        }
        method == "POST" && path == "/payment-vouchers" -> {
            auth.requireAction(AppSection.PAYMENT_VOUCHERS, PermissionAction.ADD)
            val dto = fromJson<PaymentVoucherDto>(body)
            val effBranch = if (auth.canAccessAllBranches) BranchResolver.resolveRequiredBranchId(dto.branchId) else auth.entity.branchId
            auth.requireBranchMatch(effBranch)
            201 to toJson(voucherEngine.savePaymentVoucher(dto.copy(id = 0, branchId = effBranch), auth.entity.username))
        }
        method == "POST" && path.startsWith("/payment-vouchers/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.PAYMENT_VOUCHERS, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/payment-vouchers/").removeSuffix("/post"))
            val existing = dao.getPaymentVoucherById(id) ?: throw HttpNotFoundException("سند الصرف غير موجود")
            auth.requireBranchMatch(existing.branchId)
            200 to toJson(voucherEngine.postPaymentVoucher(id, auth.entity.username))
        }
        method == "POST" && path.startsWith("/payment-vouchers/") && path.endsWith("/reverse") -> {
            auth.requireAction(AppSection.PAYMENT_VOUCHERS, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/payment-vouchers/").removeSuffix("/reverse"))
            val existing = dao.getPaymentVoucherById(id) ?: throw HttpNotFoundException("سند الصرف غير موجود")
            auth.requireBranchMatch(existing.branchId)
            val req = if (body.isBlank()) ReversalRequest() else fromJson<ReversalRequest>(body)
            200 to toJson(voucherEngine.reversePaymentVoucher(id, req, auth.entity.username))
        }
        method == "PUT" && path.startsWith("/payment-vouchers/") -> {
            auth.requireAction(AppSection.PAYMENT_VOUCHERS, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getPaymentVoucherById(id) ?: throw HttpNotFoundException("سند الصرف غير موجود")
            auth.requireBranchMatch(existing.branchId)
            val dto = fromJson<PaymentVoucherDto>(body)
            200 to toJson(voucherEngine.savePaymentVoucher(dto.copy(id = id, branchId = existing.branchId), auth.entity.username))
        }
        method == "DELETE" && path.startsWith("/payment-vouchers/") -> {
            auth.requireAction(AppSection.PAYMENT_VOUCHERS, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getPaymentVoucherById(id) ?: throw HttpNotFoundException("سند الصرف غير موجود")
            auth.requireBranchMatch(existing.branchId)
            voucherEngine.deletePaymentVoucher(id, auth.entity.username)
            200 to toJson(ApiStatusResponse(true, "تم حذف سند الصرف"))
        }

        // Expenses
        method == "GET" && path == "/expenses" -> {
            auth.requireAnyView(AppSection.EXPENSES, AppSection.PAYMENT_VOUCHERS, AppSection.REPORTS_FINANCIAL)
            val list = voucherEngine.getExpenses().filter { auth.filterBranchMatch(it.branchId) }
            200 to listToJson(list)
        }
        method == "POST" && path == "/expenses" -> {
            auth.requireAction(AppSection.EXPENSES, PermissionAction.ADD)
            val dto = fromJson<ExpenseDto>(body)
            val effBranch = if (auth.canAccessAllBranches) BranchResolver.resolveRequiredBranchId(dto.branchId) else auth.entity.branchId
            auth.requireBranchMatch(effBranch)
            201 to toJson(voucherEngine.saveExpense(dto.copy(id = 0, branchId = effBranch), auth.entity.username))
        }
        method == "POST" && path.startsWith("/expenses/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.EXPENSES, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/expenses/").removeSuffix("/post"))
            val existing = dao.getExpenseById(id) ?: throw HttpNotFoundException("المصروف غير موجود")
            auth.requireBranchMatch(existing.branchId)
            200 to toJson(voucherEngine.postExpense(id, auth.entity.username))
        }
        method == "POST" && path.startsWith("/expenses/") && path.endsWith("/reverse") -> {
            auth.requireAction(AppSection.EXPENSES, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/expenses/").removeSuffix("/reverse"))
            val existing = dao.getExpenseById(id) ?: throw HttpNotFoundException("المصروف غير موجود")
            auth.requireBranchMatch(existing.branchId)
            val req = if (body.isBlank()) ReversalRequest() else fromJson<ReversalRequest>(body)
            200 to toJson(voucherEngine.reverseExpense(id, req, auth.entity.username))
        }
        method == "PUT" && path.startsWith("/expenses/") -> {
            auth.requireAction(AppSection.EXPENSES, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getExpenseById(id) ?: throw HttpNotFoundException("المصروف غير موجود")
            auth.requireBranchMatch(existing.branchId)
            val dto = fromJson<ExpenseDto>(body)
            200 to toJson(voucherEngine.saveExpense(dto.copy(id = id, branchId = existing.branchId), auth.entity.username))
        }
        method == "DELETE" && path.startsWith("/expenses/") -> {
            auth.requireAction(AppSection.EXPENSES, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val existing = dao.getExpenseById(id) ?: throw HttpNotFoundException("المصروف غير موجود")
            auth.requireBranchMatch(existing.branchId)
            voucherEngine.deleteExpense(id, auth.entity.username)
            200 to toJson(ApiStatusResponse(true, "تم حذف المصروف"))
        }

        // Opening Balances
        method == "GET" && path == "/opening-balances" -> {
            auth.requireView(AppSection.OPENING_BALANCES)
            200 to listToJson(phase2.getOpeningBalances())
        }
        method == "POST" && path == "/opening-balances" -> {
            auth.requireAction(AppSection.OPENING_BALANCES, PermissionAction.ADD)
            val dto = fromJson<OpeningBalanceBatchDto>(body)
            201 to toJson(phase2.saveOpeningBalance(dto.copy(id = 0), auth.entity.username))
        }
        method == "POST" && path.startsWith("/opening-balances/") && path.endsWith("/post") -> {
            auth.requireAction(AppSection.OPENING_BALANCES, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/opening-balances/").removeSuffix("/post"))
            200 to toJson(phase2.postOpeningBalance(id, auth.entity.username))
        }
        method == "POST" && path.startsWith("/opening-balances/") && path.endsWith("/reverse") -> {
            auth.requireAction(AppSection.OPENING_BALANCES, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/opening-balances/").removeSuffix("/reverse"))
            val req = if (body.isBlank()) ReversalRequest() else fromJson<ReversalRequest>(body)
            200 to toJson(phase2.reverseOpeningBalance(id, req, auth.entity.username))
        }
        method == "PUT" && path.startsWith("/opening-balances/") -> {
            auth.requireAction(AppSection.OPENING_BALANCES, PermissionAction.EDIT)
            val id = parsePositiveId(path.substringAfterLast("/"))
            val dto = fromJson<OpeningBalanceBatchDto>(body)
            200 to toJson(phase2.saveOpeningBalance(dto.copy(id = id), auth.entity.username))
        }
        method == "DELETE" && path.startsWith("/opening-balances/") -> {
            auth.requireAction(AppSection.OPENING_BALANCES, PermissionAction.DELETE)
            val id = parsePositiveId(path.substringAfterLast("/"))
            phase2.deleteOpeningBalance(id, auth.entity.username)
            200 to toJson(ApiStatusResponse(true, "تم حذف دفعة الأرصدة الافتتاحية"))
        }

        // Fiscal Years & Financial Periods
        method == "GET" && path == "/fiscal-years" -> {
            auth.requireAnyView(AppSection.FISCAL_PERIODS, AppSection.OPENING_BALANCES, AppSection.JOURNAL_ENTRIES)
            200 to listToJson(phase2.getFiscalYears())
        }
        method == "POST" && path == "/fiscal-years" -> {
            auth.requireAction(AppSection.FISCAL_PERIODS, PermissionAction.ADD)
            val req = fromJson<FiscalYearCreateRequest>(body)
            201 to toJson(phase2.createFiscalYear(req, auth.entity.username))
        }
        method == "POST" && path.startsWith("/fiscal-years/") && path.endsWith("/close") -> {
            auth.requireAction(AppSection.FISCAL_PERIODS, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/fiscal-years/").removeSuffix("/close"))
            200 to toJson(phase2.closeFiscalYear(id, auth.entity.username))
        }
        method == "GET" && path.startsWith("/financial-periods/") && path.endsWith("/close-preview") -> {
            auth.requireView(AppSection.FISCAL_PERIODS)
            val id = parsePositiveId(path.removePrefix("/financial-periods/").removeSuffix("/close-preview"))
            200 to toJson(phase2.previewClosePeriod(id))
        }
        method == "POST" && path.startsWith("/financial-periods/") && path.endsWith("/close") -> {
            auth.requireAction(AppSection.FISCAL_PERIODS, PermissionAction.POST)
            val id = parsePositiveId(path.removePrefix("/financial-periods/").removeSuffix("/close"))
            200 to toJson(phase2.closePeriod(id, auth.entity.username))
        }
        method == "POST" && path.startsWith("/financial-periods/") && path.endsWith("/reopen") -> {
            auth.requireAction(AppSection.FISCAL_PERIODS, PermissionAction.EDIT)
            val id = parsePositiveId(path.removePrefix("/financial-periods/").removeSuffix("/reopen"))
            val req = fromJson<ReopenPeriodRequest>(body)
            200 to toJson(phase2.reopenPeriod(id, req.reason, auth.entity.username))
        }

        // Reports & Audit
        method == "GET" && path == "/reports/financial" -> {
            auth.requireAnyView(
                AppSection.REPORTS_FINANCIAL,
                AppSection.REPORTS_SALES,
                AppSection.REPORTS_CUSTOMERS,
                AppSection.REPORTS_SUPPLIERS,
                AppSection.REPORTS_PRODUCTS,
                AppSection.REPORTS_AGING
            )
            val qBranch = parseStrictOptionalPositiveId(queryParams["branchId"], "الفرع")
            if (qBranch != null) auth.requireBranchMatch(qBranch)
            200 to toJson(engine.getFinancialReport())
        }
        method == "GET" && path == "/reports/aging" -> {
            auth.requireAnyView(AppSection.REPORTS_AGING, AppSection.REPORTS_CUSTOMERS, AppSection.REPORTS_SUPPLIERS, AppSection.REPORTS_FINANCIAL)
            val qBranch = parseStrictOptionalPositiveId(queryParams["branchId"], "الفرع")
            if (qBranch != null) auth.requireBranchMatch(qBranch)
            val effectiveBranch = if (auth.canAccessAllBranches) qBranch else auth.entity.branchId
            val type = queryParams["type"]?.trim()?.takeIf { it.isNotEmpty() } ?: "customer"
            val asOf = queryParams["asOf"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: queryParams["asOfDate"]?.trim()?.takeIf { it.isNotEmpty() }
            200 to toJson(phase2.getAgingReport(type, asOf, effectiveBranch))
        }
        method == "GET" && path == "/reports/cash-bank" -> {
            auth.requireAnyView(AppSection.REPORTS_AGING, AppSection.REPORTS_FINANCIAL, AppSection.RECEIPT_VOUCHERS, AppSection.PAYMENT_VOUCHERS)
            val qBranch = parseStrictOptionalPositiveId(queryParams["branchId"], "الفرع")
            if (qBranch != null) auth.requireBranchMatch(qBranch)
            val effectiveBranch = if (auth.canAccessAllBranches) qBranch else auth.entity.branchId
            val fromDate = queryParams["from"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: queryParams["fromDate"]?.trim()?.takeIf { it.isNotEmpty() }
            val toDate = queryParams["to"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: queryParams["toDate"]?.trim()?.takeIf { it.isNotEmpty() }
            200 to toJson(phase2.getCashBankSummary(fromDate, toDate, effectiveBranch))
        }
        method == "GET" && path == "/audit-logs" -> {
            auth.requireAnyView(AppSection.SETTINGS_USERS, AppSection.SETTINGS_GENERAL)
            val list = dao.getAuditLogs().map { AuditLogDto(it.id, it.tableName, it.action, it.userName, it.summary, it.createdAt) }
            200 to listToJson(list)
        }
        else -> null
    }

    private fun validateProductDto(dto: ProductDto) {
        if (dto.name.isBlank()) throw HttpValidationException("اسم المنتج مطلوب")
        if (dto.categoryId <= 0) throw HttpValidationException("التصنيف غير صالح")
        if (dto.warehouseId <= 0) throw HttpValidationException("المستودع غير صالح")
        val qtyBd = MoneyMath.bdOrNull(dto.currentQuantityDecimal) ?: MoneyMath.bdExact(dto.currentQuantity)
        if (qtyBd < BigDecimal.ZERO) throw HttpValidationException("الكمية لا يمكن أن تكون سالبة")
        if (dto.unitPrecision !in 0..6) throw HttpValidationException("دقة الوحدات العشرية يجب أن تكون بين 0 و 6")
        val minBd = MoneyMath.bdOrNull(dto.minStockLevelDecimal) ?: MoneyMath.bdExact(dto.minStockLevel)
        if (minBd < BigDecimal.ZERO) throw HttpValidationException("الحد الأدنى للمخزون لا يمكن أن يكون سالباً")
        if (dto.units.any {
                val fBd = MoneyMath.bdOrNull(it.factorDecimal) ?: MoneyMath.bdExact(it.factor)
                val sBd = MoneyMath.bdOrNull(it.salePriceDecimal) ?: MoneyMath.bdExact(it.salePrice)
                val pBd = MoneyMath.bdOrNull(it.purchasePriceDecimal) ?: MoneyMath.bdExact(it.purchasePrice)
                fBd <= BigDecimal.ZERO || sBd < BigDecimal.ZERO || pBd < BigDecimal.ZERO
            }
        ) {
            throw HttpValidationException("أسعار أو معاملات تحويل الوحدات غير صالحة")
        }
    }

    private fun validateInvoicePayload(paymentType: String, items: List<InvoiceItemDto>) {
        if (paymentType !in VALID_PAYMENT_TYPES) {
            throw HttpValidationException("طريقة الدفع غير صالحة")
        }
        if (items.isEmpty()) {
            throw HttpValidationException("يجب إضافة صنف واحد على الأقل")
        }
        if (items.any {
                val qBd = MoneyMath.bdOrNull(it.quantityDecimal) ?: MoneyMath.bdExact(it.quantity)
                val pBd = MoneyMath.bdOrNull(it.priceDecimal) ?: MoneyMath.bdExact(it.price)
                val dBd = MoneyMath.bdOrNull(it.discountDecimal) ?: MoneyMath.bdExact(it.discount)
                val fBd = MoneyMath.bdOrNull(it.factorDecimal) ?: MoneyMath.bdExact(it.factor)
                it.productId <= 0 || qBd <= BigDecimal.ZERO || pBd < BigDecimal.ZERO || dBd < BigDecimal.ZERO || fBd <= BigDecimal.ZERO
            }
        ) {
            throw HttpValidationException("قيم الكمية أو السعر أو الخصم غير صالحة")
        }
    }
}
