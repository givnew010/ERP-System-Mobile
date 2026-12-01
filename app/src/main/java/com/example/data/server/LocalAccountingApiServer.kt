package com.example.data.server

import com.example.data.local.*
import com.example.data.network.*
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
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

class LocalAccountingApiServer(private val dbProvider: () -> AppDatabase) {
    constructor(db: AppDatabase) : this({ db })

    private val dao: AccountingDao get() = dbProvider().dao()
    private val engine: AccountingEngine get() = AccountingEngine(dbProvider())
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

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
            while (true) {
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
            val headerStr = headerBytes.toString("UTF-8")
            val lines = headerStr.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty().split(" ")
            if (requestLine.size >= 2) {
                method = requestLine[0].uppercase(Locale.US)
                path = requestLine[1].substringBefore("?")
            }
            var contentLength = 0
            for (line in lines.drop(1)) {
                if (line.lowercase(Locale.US).startsWith("content-length:")) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val r = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (r == -1) break
                readTotal += r
            }
            val body = String(bodyBytes, 0, readTotal, Charsets.UTF_8)

            val (code, jsonResponse) = if (!acceptingRequests) {
                503 to toJson(ApiStatusResponse(false, "الخادم متوقف مؤقتاً للصيانة والاستعادة"))
            } else {
                route(method, path, body)
            }
            status = code
            val respBytes = jsonResponse.toByteArray(Charsets.UTF_8)
            val statusText = when (code) {
                200 -> "OK"
                201 -> "Created"
                400 -> "Bad Request"
                401 -> "Unauthorized"
                404 -> "Not Found"
                503 -> "Service Unavailable"
                else -> "Internal Server Error"
            }
            val headers = buildString {
                append("HTTP/1.1 $code $statusText\r\n")
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ${respBytes.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            val out = socket.getOutputStream()
            out.write(headers.toByteArray(Charsets.UTF_8))
            out.write(respBytes)
            out.flush()
        } catch (e: Exception) {
            status = 500
            runCatching {
                val err = toJson(ApiStatusResponse(false, e.message ?: "Server Error"))
                val resp = "HTTP/1.1 500 Error\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n$err"
                socket.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
            }
        } finally {
            activeRequests.decrementAndGet()
            runCatching { socket.close() }
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val entry = ApiRequestLog(method, path, status, System.currentTimeMillis() - start, ts)
            _logs.value = (listOf(entry) + _logs.value).take(40)
        }
    }

    private inline fun <reified T> fromJson(json: String): T =
        moshi.adapter(T::class.java).fromJson(json)!!

    private inline fun <reified T> toJson(value: T): String =
        moshi.adapter(T::class.java).toJson(value)

    private inline fun <reified T> listToJson(list: List<T>): String {
        val type = Types.newParameterizedType(List::class.java, T::class.java)
        return moshi.adapter<List<T>>(type).toJson(list)
    }

    private suspend fun route(method: String, rawPath: String, body: String): Pair<Int, String> {
        val path = rawPath.removePrefix("/api/v1")
        return try {
            when {
                method == "POST" && path == "/auth/login" -> {
                    val req = fromJson<LoginRequest>(body)
                    val user = dao.getUserByUsername(req.username)
                    if (user == null || !user.isActive || user.password != req.password) {
                        401 to toJson(ApiStatusResponse(false, "اسم المستخدم أو كلمة المرور غير صحيحة"))
                    } else {
                        200 to toJson(
                            LoginResponse(
                                token = "almizan-jwt-${user.id}-${System.currentTimeMillis()}",
                                user = UserDto(
                                    id = user.id,
                                    no = user.no,
                                    username = user.username,
                                    name = user.name,
                                    email = user.email,
                                    role = user.roleName,
                                    isActive = user.isActive,
                                    branchId = user.branchId,
                                    permissions = engine.decodePermissions(user.permissionsJson)
                                )
                            )
                        )
                    }
                }

                method == "GET" && path == "/dashboard/summary" -> {
                    200 to toJson(engine.getDashboardSummary())
                }

                method == "GET" && path == "/sequences/next" -> {
                    200 to toJson(engine.getNextNumbers())
                }

                // Branches
                method == "GET" && path == "/branches" -> {
                    val list = dao.getBranches().map { BranchDto(it.id, it.no, it.name, it.address, it.phone, it.managerName) }
                    200 to listToJson(list)
                }
                method == "POST" && path == "/branches" -> {
                    val dto = fromJson<BranchDto>(body)
                    val no = if (dto.no > 0) dto.no else engine.nextSeq("branch")
                    val id = dao.insertBranch(BranchEntity(no = no, name = dto.name, address = dto.address, phone = dto.phone, managerName = dto.managerName)).toInt()
                    engine.audit("Branch", "CREATE", "إضافة فرع ${dto.name}")
                    201 to toJson(dto.copy(id = id, no = no))
                }
                method == "PUT" && path.startsWith("/branches/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<BranchDto>(body)
                    val fixedNo = dao.getBranches().firstOrNull { it.id == id }?.no ?: dto.no
                    dao.updateBranch(BranchEntity(id = id, no = fixedNo, name = dto.name, address = dto.address, phone = dto.phone, managerName = dto.managerName))
                    200 to toJson(dto.copy(id = id, no = fixedNo))
                }
                method == "DELETE" && path.startsWith("/branches/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    dao.deleteBranch(id)
                    200 to toJson(ApiStatusResponse(true, "تم الحذف"))
                }

                // Warehouses
                method == "GET" && path == "/warehouses" -> {
                    val branches = dao.getBranches().associateBy { it.id }
                    val list = dao.getWarehouses().map { WarehouseDto(it.id, it.no, it.name, it.address, it.phone, it.branchId, branches[it.branchId]?.name) }
                    200 to listToJson(list)
                }
                method == "POST" && path == "/warehouses" -> {
                    val dto = fromJson<WarehouseDto>(body)
                    val no = if (dto.no > 0) dto.no else engine.nextSeq("warehouse")
                    val id = dao.insertWarehouse(WarehouseEntity(no = no, name = dto.name, address = dto.address, phone = dto.phone, branchId = dto.branchId)).toInt()
                    201 to toJson(dto.copy(id = id, no = no))
                }
                method == "PUT" && path.startsWith("/warehouses/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<WarehouseDto>(body)
                    val fixedNo = dao.getWarehouses().firstOrNull { it.id == id }?.no ?: dto.no
                    dao.updateWarehouse(WarehouseEntity(id = id, no = fixedNo, name = dto.name, address = dto.address, phone = dto.phone, branchId = dto.branchId))
                    200 to toJson(dto.copy(id = id, no = fixedNo))
                }
                method == "DELETE" && path.startsWith("/warehouses/") -> {
                    dao.deleteWarehouse(path.substringAfterLast("/").toInt())
                    200 to toJson(ApiStatusResponse(true, "تم الحذف"))
                }

                // Categories
                method == "GET" && path == "/categories" -> {
                    200 to listToJson(dao.getCategories().map { CategoryDto(it.id, it.no, it.name, it.description, it.parentId) })
                }
                method == "POST" && path == "/categories" -> {
                    val dto = fromJson<CategoryDto>(body)
                    val no = if (dto.no > 0) dto.no else engine.nextSeq("category")
                    val id = dao.insertCategory(CategoryEntity(no = no, name = dto.name, description = dto.description, parentId = dto.parentId)).toInt()
                    201 to toJson(dto.copy(id = id, no = no))
                }
                method == "PUT" && path.startsWith("/categories/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<CategoryDto>(body)
                    val fixedNo = dao.getCategories().firstOrNull { it.id == id }?.no ?: dto.no
                    dao.updateCategory(CategoryEntity(id = id, no = fixedNo, name = dto.name, description = dto.description, parentId = dto.parentId))
                    200 to toJson(dto.copy(id = id, no = fixedNo))
                }
                method == "DELETE" && path.startsWith("/categories/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    if (dao.countProductsByCategory(id) > 0) {
                        400 to toJson(ApiStatusResponse(false, "لا يمكن حذف تصنيف مرتبط بمنتجات"))
                    } else {
                        dao.deleteCategory(id)
                        200 to toJson(ApiStatusResponse(true, "تم حذف التصنيف"))
                    }
                }

                // Units
                method == "GET" && path == "/units" -> {
                    200 to listToJson(dao.getUnits().map { UnitDto(it.id, it.no, it.name, it.description) })
                }
                method == "POST" && path == "/units" -> {
                    val dto = fromJson<UnitDto>(body)
                    val no = if (dto.no > 0) dto.no else engine.nextSeq("unit")
                    val id = dao.insertUnit(UnitEntity(no = no, name = dto.name, description = dto.description)).toInt()
                    201 to toJson(dto.copy(id = id, no = no))
                }
                method == "PUT" && path.startsWith("/units/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<UnitDto>(body)
                    val fixedNo = dao.getUnits().firstOrNull { it.id == id }?.no ?: dto.no
                    dao.updateUnit(UnitEntity(id = id, no = fixedNo, name = dto.name, description = dto.description))
                    200 to toJson(dto.copy(id = id, no = fixedNo))
                }
                method == "DELETE" && path.startsWith("/units/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    if (dao.countProductUnitsByUnit(id) > 0) {
                        400 to toJson(ApiStatusResponse(false, "لا يمكن حذف وحدة مستخدمة في المنتجات"))
                    } else {
                        dao.deleteUnit(id)
                        200 to toJson(ApiStatusResponse(true, "تم حذف الوحدة"))
                    }
                }

                // Currencies
                method == "GET" && path == "/currencies" -> {
                    200 to listToJson(dao.getCurrencies().map { CurrencyDto(it.id, it.no, it.code, it.name, it.symbol, it.decimalPlaces, it.exchangeRate, it.isDefault) })
                }
                method == "POST" && path == "/currencies" -> {
                    val dto = fromJson<CurrencyDto>(body)
                    val no = if (dto.no > 0) dto.no else engine.nextSeq("currency")
                    val id = dao.insertCurrency(CurrencyEntity(no = no, code = dto.code, name = dto.name, symbol = dto.symbol, decimalPlaces = dto.decimalPlaces, exchangeRate = dto.exchangeRate, isDefault = dto.isDefault)).toInt()
                    201 to toJson(dto.copy(id = id, no = no))
                }
                method == "PUT" && path.startsWith("/currencies/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<CurrencyDto>(body)
                    val fixedNo = dao.getCurrencies().firstOrNull { it.id == id }?.no ?: dto.no
                    dao.updateCurrency(CurrencyEntity(id = id, no = fixedNo, code = dto.code, name = dto.name, symbol = dto.symbol, decimalPlaces = dto.decimalPlaces, exchangeRate = dto.exchangeRate, isDefault = dto.isDefault))
                    200 to toJson(dto.copy(id = id, no = fixedNo))
                }
                method == "DELETE" && path.startsWith("/currencies/") -> {
                    dao.deleteCurrency(path.substringAfterLast("/").toInt())
                    200 to toJson(ApiStatusResponse(true, "تم حذف العملة"))
                }

                // Users
                method == "GET" && path == "/users" -> {
                    200 to listToJson(dao.getUsers().map {
                        UserDto(
                            id = it.id,
                            no = it.no,
                            username = it.username,
                            name = it.name,
                            email = it.email,
                            role = it.roleName,
                            isActive = it.isActive,
                            branchId = it.branchId,
                            permissions = engine.decodePermissions(it.permissionsJson)
                        )
                    })
                }
                method == "POST" && path == "/users" -> {
                    val req = fromJson<UserCreateRequest>(body)
                    val no = engine.nextSeq("user")
                    val permJson = engine.encodePermissions(req.permissions)
                    val decoded = engine.decodePermissions(permJson)
                    val id = dao.insertUser(
                        UserEntity(
                            no = no,
                            username = req.username,
                            name = req.name,
                            email = req.email,
                            password = req.password,
                            roleName = req.role,
                            isActive = req.isActive,
                            branchId = req.branchId,
                            permissionsJson = permJson
                        )
                    ).toInt()
                    engine.audit("User", "CREATE", "إضافة المستخدم ${req.name}")
                    201 to toJson(UserDto(id, no, req.username, req.name, req.email, req.role, req.isActive, req.branchId, decoded))
                }
                method == "PUT" && path.startsWith("/users/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val req = fromJson<UserCreateRequest>(body)
                    val existing = dao.getUsers().firstOrNull { it.id == id }
                        ?: throw IllegalStateException("المستخدم غير موجود")
                    val permJson = if (req.permissions.isEmpty()) existing.permissionsJson else engine.encodePermissions(req.permissions)
                    val decoded = engine.decodePermissions(permJson)
                    val updated = existing.copy(
                        username = req.username,
                        name = req.name,
                        email = req.email,
                        password = if (req.password.isNotBlank()) req.password else existing.password,
                        roleName = req.role,
                        isActive = if (id == 1) true else req.isActive,
                        branchId = req.branchId ?: existing.branchId,
                        permissionsJson = permJson
                    )
                    dao.updateUser(updated)
                    engine.audit("User", "UPDATE", "تحديث بيانات وصلاحيات المستخدم ${req.name}")
                    200 to toJson(UserDto(updated.id, updated.no, updated.username, updated.name, updated.email, updated.roleName, updated.isActive, updated.branchId, decoded))
                }
                method == "DELETE" && path.startsWith("/users/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    if (id == 1) 400 to toJson(ApiStatusResponse(false, "لا يمكن حذف مدير النظام الرئيسي"))
                    else {
                        dao.deleteUser(id)
                        200 to toJson(ApiStatusResponse(true, "تم حذف المستخدم"))
                    }
                }

                // Customers
                method == "GET" && path == "/customers" -> {
                    200 to listToJson(dao.getCustomers().map {
                        CustomerDto(it.id, it.no, it.name, it.email, it.phone, it.address, it.taxNumber, it.commercialReg, it.customerType, it.isActive, it.openingBalance, it.balanceType, it.currentBalance)
                    })
                }
                method == "POST" && path == "/customers" -> {
                    val dto = fromJson<CustomerDto>(body)
                    val no = if (dto.no > 0) dto.no else engine.nextSeq("customer")
                    val id = dao.insertCustomer(CustomerEntity(no = no, name = dto.name, email = dto.email, phone = dto.phone, address = dto.address, taxNumber = dto.taxNumber, commercialReg = dto.commercialReg, customerType = dto.customerType, isActive = dto.isActive, openingBalance = dto.openingBalance, balanceType = dto.balanceType, currentBalance = dto.openingBalance)).toInt()
                    engine.audit("Customer", "CREATE", "إضافة عميل ${dto.name}")
                    201 to toJson(dto.copy(id = id, no = no, currentBalance = dto.openingBalance))
                }
                method == "POST" && path == "/customers/import" -> {
                    val req = fromJson<ImportCustomersRequest>(body)
                    var count = 0
                    for (c in req.rows) {
                        val no = engine.nextSeq("customer")
                        dao.insertCustomer(CustomerEntity(no = no, name = c.name, phone = c.phone, address = c.address, openingBalance = c.openingBalance, balanceType = c.balanceType, currentBalance = c.openingBalance, isActive = true))
                        count++
                    }
                    engine.audit("Customer", "IMPORT", "استيراد $count عملاء")
                    201 to toJson(ImportResponse(count, "تم استيراد $count عميل بنجاح"))
                }
                method == "PUT" && path.startsWith("/customers/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<CustomerDto>(body)
                    val fixedNo = dao.getCustomerById(id)?.no ?: dto.no
                    dao.updateCustomer(CustomerEntity(id = id, no = fixedNo, name = dto.name, email = dto.email, phone = dto.phone, address = dto.address, taxNumber = dto.taxNumber, commercialReg = dto.commercialReg, customerType = dto.customerType, isActive = dto.isActive, openingBalance = dto.openingBalance, balanceType = dto.balanceType, currentBalance = dto.currentBalance))
                    200 to toJson(dto.copy(id = id, no = fixedNo))
                }
                method == "DELETE" && path.startsWith("/customers/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    if (dao.countSalesByCustomer(id) > 0) {
                        400 to toJson(ApiStatusResponse(false, "لا يمكن حذف عميل مرتبط بفواتير مبيعات"))
                    } else {
                        dao.deleteCustomer(id)
                        200 to toJson(ApiStatusResponse(true, "تم حذف العميل"))
                    }
                }
                method == "GET" && path.endsWith("/statement") && path.startsWith("/customers/") -> {
                    val id = path.removePrefix("/customers/").removeSuffix("/statement").toInt()
                    val lines = dao.getJournalLinesByCustomer(id).map {
                        JournalLineDto(it.id, it.accountId, it.accountCode, it.accountName, it.debit, it.credit, it.invoiceNo, it.note)
                    }
                    200 to listToJson(lines)
                }

                // Suppliers
                method == "GET" && path == "/suppliers" -> {
                    200 to listToJson(dao.getSuppliers().map {
                        SupplierDto(it.id, it.no, it.name, it.email, it.phone, it.address, it.commercialReg, it.supplierType, it.isActive, it.openingBalance, it.balanceType, it.currentBalance)
                    })
                }
                method == "POST" && path == "/suppliers" -> {
                    val dto = fromJson<SupplierDto>(body)
                    val no = if (dto.no > 0) dto.no else engine.nextSeq("supplier")
                    val id = dao.insertSupplier(SupplierEntity(no = no, name = dto.name, email = dto.email, phone = dto.phone, address = dto.address, commercialReg = dto.commercialReg, supplierType = dto.supplierType, isActive = dto.isActive, openingBalance = dto.openingBalance, balanceType = dto.balanceType, currentBalance = dto.openingBalance)).toInt()
                    engine.audit("Supplier", "CREATE", "إضافة مورد ${dto.name}")
                    201 to toJson(dto.copy(id = id, no = no, currentBalance = dto.openingBalance))
                }
                method == "POST" && path == "/suppliers/import" -> {
                    val req = fromJson<ImportSuppliersRequest>(body)
                    var count = 0
                    for (s in req.rows) {
                        val no = engine.nextSeq("supplier")
                        dao.insertSupplier(SupplierEntity(no = no, name = s.name, phone = s.phone, address = s.address, openingBalance = s.openingBalance, balanceType = s.balanceType, currentBalance = s.openingBalance, isActive = true))
                        count++
                    }
                    engine.audit("Supplier", "IMPORT", "استيراد $count موردين")
                    201 to toJson(ImportResponse(count, "تم استيراد $count مورد بنجاح"))
                }
                method == "PUT" && path.startsWith("/suppliers/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<SupplierDto>(body)
                    val fixedNo = dao.getSupplierById(id)?.no ?: dto.no
                    dao.updateSupplier(SupplierEntity(id = id, no = fixedNo, name = dto.name, email = dto.email, phone = dto.phone, address = dto.address, commercialReg = dto.commercialReg, supplierType = dto.supplierType, isActive = dto.isActive, openingBalance = dto.openingBalance, balanceType = dto.balanceType, currentBalance = dto.currentBalance))
                    200 to toJson(dto.copy(id = id, no = fixedNo))
                }
                method == "DELETE" && path.startsWith("/suppliers/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    if (dao.countPurchasesBySupplier(id) > 0) {
                        400 to toJson(ApiStatusResponse(false, "لا يمكن حذف مورد مرتبط بفواتير مشتريات"))
                    } else {
                        dao.deleteSupplier(id)
                        200 to toJson(ApiStatusResponse(true, "تم حذف المورد"))
                    }
                }
                method == "GET" && path.endsWith("/statement") && path.startsWith("/suppliers/") -> {
                    val id = path.removePrefix("/suppliers/").removeSuffix("/statement").toInt()
                    val lines = dao.getJournalLinesBySupplier(id).map {
                        JournalLineDto(it.id, it.accountId, it.accountCode, it.accountName, it.debit, it.credit, it.invoiceNo, it.note)
                    }
                    200 to listToJson(lines)
                }

                // Products
                method == "GET" && path == "/products" -> {
                    200 to listToJson(engine.getProductsDto())
                }
                method == "POST" && path == "/products" -> {
                    val dto = fromJson<ProductDto>(body)
                    201 to toJson(engine.saveProduct(dto))
                }
                method == "POST" && path == "/products/import" -> {
                    val req = fromJson<ImportProductsRequest>(body)
                    var count = 0
                    for (p in req.rows) {
                        engine.saveProduct(p)
                        count++
                    }
                    201 to toJson(ImportResponse(count, "تم استيراد $count منتج بنجاح"))
                }
                method == "PUT" && path.startsWith("/products/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<ProductDto>(body)
                    200 to toJson(engine.saveProduct(dto.copy(id = id)))
                }
                method == "DELETE" && path.startsWith("/products/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    if (dao.countMovementsByProduct(id) > 0) {
                        400 to toJson(ApiStatusResponse(false, "لا يمكن حذف منتج له حركات مخزنية"))
                    } else {
                        dao.getStocksByProduct(id).forEach { dao.deleteProductUnitsByStock(it.id) }
                        dao.deleteProductStockByProduct(id)
                        dao.deleteProduct(id)
                        200 to toJson(ApiStatusResponse(true, "تم حذف المنتج"))
                    }
                }

                // Sales Invoices
                method == "GET" && path == "/sales-invoices" -> {
                    val list = dao.getSalesInvoices().map { engine.getSalesInvoiceDto(it.id) }
                    200 to listToJson(list)
                }
                method == "POST" && path == "/sales-invoices" -> {
                    val dto = fromJson<SalesInvoiceDto>(body)
                    201 to toJson(engine.saveSalesInvoice(dto))
                }
                method == "PUT" && path.startsWith("/sales-invoices/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<SalesInvoiceDto>(body)
                    200 to toJson(engine.saveSalesInvoice(dto.copy(id = id)))
                }
                method == "POST" && path.startsWith("/sales-invoices/") && path.endsWith("/post") -> {
                    val id = path.removePrefix("/sales-invoices/").removeSuffix("/post").toInt()
                    200 to toJson(engine.postSalesInvoice(id))
                }
                method == "DELETE" && path.startsWith("/sales-invoices/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val inv = dao.getSalesInvoiceById(id)
                    if (inv?.status == "posted") {
                        400 to toJson(ApiStatusResponse(false, "لا يمكن حذف فاتورة مرحلة"))
                    } else {
                        dao.deleteSalesInvoiceItems(id)
                        dao.deleteSalesInvoice(id)
                        200 to toJson(ApiStatusResponse(true, "تم حذف الفاتورة"))
                    }
                }

                // Sales Returns
                method == "GET" && path == "/sales-returns" -> {
                    val list = dao.getSalesReturns().map { engine.getSalesReturnDto(it.id) }
                    200 to listToJson(list)
                }
                method == "POST" && path == "/sales-returns" -> {
                    201 to toJson(engine.saveSalesReturn(fromJson(body)))
                }
                method == "POST" && path.startsWith("/sales-returns/") && path.endsWith("/post") -> {
                    val id = path.removePrefix("/sales-returns/").removeSuffix("/post").toInt()
                    200 to toJson(engine.postSalesReturn(id))
                }
                method == "DELETE" && path.startsWith("/sales-returns/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val sr = dao.getSalesReturnById(id)
                    if (sr?.status == "posted") 400 to toJson(ApiStatusResponse(false, "لا يمكن حذف مردود مرحل"))
                    else {
                        dao.deleteSalesReturnItems(id)
                        dao.deleteSalesReturn(id)
                        200 to toJson(ApiStatusResponse(true, "تم الحذف"))
                    }
                }

                // Purchase Invoices
                method == "GET" && path == "/purchase-invoices" -> {
                    val list = dao.getPurchaseInvoices().map { engine.getPurchaseInvoiceDto(it.id) }
                    200 to listToJson(list)
                }
                method == "POST" && path == "/purchase-invoices" -> {
                    201 to toJson(engine.savePurchaseInvoice(fromJson(body)))
                }
                method == "PUT" && path.startsWith("/purchase-invoices/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val dto = fromJson<PurchaseInvoiceDto>(body)
                    200 to toJson(engine.savePurchaseInvoice(dto.copy(id = id)))
                }
                method == "POST" && path.startsWith("/purchase-invoices/") && path.endsWith("/post") -> {
                    val id = path.removePrefix("/purchase-invoices/").removeSuffix("/post").toInt()
                    200 to toJson(engine.postPurchaseInvoice(id))
                }
                method == "DELETE" && path.startsWith("/purchase-invoices/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val inv = dao.getPurchaseInvoiceById(id)
                    if (inv?.status == "posted") 400 to toJson(ApiStatusResponse(false, "لا يمكن حذف فاتورة مرحلة"))
                    else {
                        dao.deletePurchaseInvoiceItems(id)
                        dao.deletePurchaseInvoice(id)
                        200 to toJson(ApiStatusResponse(true, "تم الحذف"))
                    }
                }

                // Purchase Returns
                method == "GET" && path == "/purchase-returns" -> {
                    val list = dao.getPurchaseReturns().map { engine.getPurchaseReturnDto(it.id) }
                    200 to listToJson(list)
                }
                method == "POST" && path == "/purchase-returns" -> {
                    201 to toJson(engine.savePurchaseReturn(fromJson(body)))
                }
                method == "POST" && path.startsWith("/purchase-returns/") && path.endsWith("/post") -> {
                    val id = path.removePrefix("/purchase-returns/").removeSuffix("/post").toInt()
                    200 to toJson(engine.postPurchaseReturn(id))
                }
                method == "DELETE" && path.startsWith("/purchase-returns/") -> {
                    val id = path.substringAfterLast("/").toInt()
                    val pr = dao.getPurchaseReturnById(id)
                    if (pr?.status == "posted") 400 to toJson(ApiStatusResponse(false, "لا يمكن حذف مردود مرحل"))
                    else {
                        dao.deletePurchaseReturnItems(id)
                        dao.deletePurchaseReturn(id)
                        200 to toJson(ApiStatusResponse(true, "تم الحذف"))
                    }
                }

                // Inventory Adjustments & Stock Movements
                method == "GET" && path == "/inventory-adjustments" -> {
                    val whs = dao.getWarehouses().associateBy { it.id }
                    val list = dao.getInventoryAdjustments().map { adj ->
                        val items = dao.getInventoryAdjustmentItems(adj.id).map {
                            InventoryAdjustmentItemDto(it.id, it.productId, it.productName, it.systemQty, it.actualQty, it.quantityDifference, it.unitCost, it.reason)
                        }
                        InventoryAdjustmentDto(adj.id, adj.no, adj.date, adj.warehouseId, whs[adj.warehouseId]?.name ?: "", adj.status, adj.note, items)
                    }
                    200 to listToJson(list)
                }
                method == "POST" && path == "/inventory-adjustments" -> {
                    201 to toJson(engine.createAndPostInventoryAdjustment(fromJson(body)))
                }
                method == "GET" && path == "/stock-movements" -> {
                    val products = dao.getProducts().associateBy { it.id }
                    val whs = dao.getWarehouses().associateBy { it.id }
                    val list = dao.getStockMovements().map {
                        StockMovementDto(
                            id = it.id,
                            productId = it.productId,
                            productName = products[it.productId]?.name ?: "",
                            warehouseName = whs[it.warehouseId]?.name ?: "",
                            date = it.date,
                            movementType = it.movementType,
                            referenceType = it.referenceType,
                            referenceId = it.referenceId,
                            quantityBaseIn = it.quantityBaseIn,
                            quantityBaseOut = it.quantityBaseOut,
                            beforeQtyBase = it.beforeQtyBase,
                            afterQtyBase = it.afterQtyBase,
                            note = it.note
                        )
                    }
                    200 to listToJson(list)
                }

                // Accounts, Journal Entries, Financial Report, Audit Logs
                method == "GET" && path == "/accounts" -> {
                    200 to listToJson(engine.getFinancialReport().trialBalance)
                }
                method == "GET" && path == "/journal-entries" -> {
                    val entries = dao.getJournalEntries().map { je ->
                        val lines = dao.getJournalLinesByEntry(je.id).map {
                            JournalLineDto(it.id, it.accountId, it.accountCode, it.accountName, it.debit, it.credit, it.invoiceNo, it.note)
                        }
                        JournalEntryDto(je.id, je.date, je.description, je.sourceType, je.sourceId, je.status, lines)
                    }
                    200 to listToJson(entries)
                }
                method == "GET" && path == "/reports/financial" -> {
                    200 to toJson(engine.getFinancialReport())
                }
                method == "GET" && path == "/audit-logs" -> {
                    val list = dao.getAuditLogs().map { AuditLogDto(it.id, it.tableName, it.action, it.userName, it.summary, it.createdAt) }
                    200 to listToJson(list)
                }

                else -> 404 to toJson(ApiStatusResponse(false, "Endpoint not found: $method $path"))
            }
        } catch (e: Exception) {
            400 to toJson(ApiStatusResponse(false, e.message ?: "خطأ في معالجة الطلب"))
        }
    }
}
