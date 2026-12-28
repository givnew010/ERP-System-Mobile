package com.example.data.server

import androidx.room.withTransaction
import com.example.data.local.*
import com.example.data.network.*
import com.example.security.AuditSanitizer
import com.example.security.PasswordHasher
import com.example.ui.defaultAccountantPermissions
import com.example.ui.defaultAllPermissions
import com.example.util.InventoryMath
import com.example.util.LineTaxInput
import com.example.util.MoneyMath
import com.example.util.TaxMath
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class AccountingEngine(internal val db: AppDatabase) {
    internal val dao = db.dao()
    val inventory = InventoryEngine(this)
    val inventoryControl = InventoryControlEngine(this, inventory)
    val taxEngine = TaxEngine(db)
    val phase2: AccountingPhase2Engine by lazy { AccountingPhase2Engine(this) }
    val reporting: ReportingEngine by lazy { ReportingEngine(this) }
    private val moshi: Moshi = Moshi.Builder().add(BigDecimalJsonAdapter()).addLast(KotlinJsonAdapterFactory()).build()
    private val permListType = Types.newParameterizedType(List::class.java, SectionPermissionDto::class.java)
    private val permAdapter = moshi.adapter<List<SectionPermissionDto>>(permListType)

    private fun fmtDec(v: BigDecimal, minScale: Int = 2): String = MoneyMath.formatDecimal(v, minScale)

    fun encodePermissions(list: List<SectionPermissionDto>): String {
        val normalized = if (list.isEmpty()) defaultAllPermissions() else list
        return permAdapter.toJson(normalized)
    }

    fun decodePermissions(json: String): List<SectionPermissionDto> {
        if (json.isBlank()) return defaultAllPermissions()
        return runCatching { permAdapter.fromJson(json) }.getOrNull().orEmpty().ifEmpty { defaultAllPermissions() }
    }

    internal fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    internal fun nowTimestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    private suspend fun currentMaxNo(name: String): Int? = when (name) {
        "branch" -> dao.getBranches().maxOfOrNull { it.no }
        "warehouse" -> dao.getWarehouses().maxOfOrNull { it.no }
        "category" -> dao.getCategories().maxOfOrNull { it.no }
        "unit" -> dao.getUnits().maxOfOrNull { it.no }
        "currency" -> dao.getCurrencies().maxOfOrNull { it.no }
        "user" -> dao.getUsers().maxOfOrNull { it.no }
        "customer" -> dao.getCustomers().maxOfOrNull { it.no }
        "supplier" -> dao.getSuppliers().maxOfOrNull { it.no }
        "product" -> dao.getProducts().maxOfOrNull { it.no }
        "sales_invoice" -> dao.getSalesInvoices().maxOfOrNull { it.no }
        "sales_return" -> dao.getSalesReturns().maxOfOrNull { it.invoiceNo }
        "purchase_invoice" -> dao.getPurchaseInvoices().maxOfOrNull { it.invoiceNo }
        "purchase_return" -> dao.getPurchaseReturns().maxOfOrNull { it.invoiceNo }
        "adjustment" -> dao.getInventoryAdjustments().maxOfOrNull { it.no }
        "journal_entry" -> dao.getJournalEntries().maxOfOrNull { maxOf(it.entryNo, it.id) }
        "receipt_voucher" -> dao.getReceiptVouchers().maxOfOrNull { it.no }
        "payment_voucher" -> dao.getPaymentVouchers().maxOfOrNull { it.no }
        "expense" -> dao.getExpenses().maxOfOrNull { it.no }
        "opening_batch" -> dao.getOpeningBalanceBatches().maxOfOrNull { it.no }
        "warehouse_transfer" -> dao.getWarehouseTransfers().maxOfOrNull { it.no }
        "stock_count" -> dao.getStockCountSessions().maxOfOrNull { it.no }
        else -> dao.getSequence(name)?.currentNo
    }

    private fun defaultStartNo(name: String): Int = when (name) {
        "product" -> 1001
        "sales_invoice", "sales_return", "purchase_invoice", "purchase_return", "adjustment" -> 101
        else -> 1
    }

    suspend fun peekNextNo(name: String, startAt: Int = defaultStartNo(name)): Int {
        val seqSaved = dao.getSequence(name)?.currentNo
        val maxExisting = currentMaxNo(name)
        val best = listOfNotNull(seqSaved, maxExisting).maxOrNull()
        return if (best != null) best + 1 else startAt
    }

    suspend fun nextSeq(name: String, startAt: Int = defaultStartNo(name)): Int {
        val next = peekNextNo(name, startAt)
        dao.saveSequence(SequenceEntity(name, next))
        return next
    }

    suspend fun getNextNumbers(): NextNumbersDto = NextNumbersDto(
        branch = peekNextNo("branch"),
        warehouse = peekNextNo("warehouse"),
        category = peekNextNo("category"),
        unit = peekNextNo("unit"),
        currency = peekNextNo("currency"),
        user = peekNextNo("user"),
        customer = peekNextNo("customer"),
        supplier = peekNextNo("supplier"),
        product = peekNextNo("product"),
        salesInvoice = peekNextNo("sales_invoice"),
        salesReturn = peekNextNo("sales_return"),
        purchaseInvoice = peekNextNo("purchase_invoice"),
        purchaseReturn = peekNextNo("purchase_return"),
        adjustment = peekNextNo("adjustment"),
        journalEntry = peekNextNo("journal_entry"),
        receiptVoucher = peekNextNo("receipt_voucher"),
        paymentVoucher = peekNextNo("payment_voucher"),
        expense = peekNextNo("expense"),
        openingBatch = peekNextNo("opening_batch"),
        warehouseTransfer = peekNextNo("warehouse_transfer"),
        stockCount = peekNextNo("stock_count")
    )

    suspend fun audit(table: String, action: String, summary: String, userName: String = "النظام") {
        dao.insertAuditLog(
            AuditLogEntity(
                tableName = AuditSanitizer.sanitize(table, 64),
                action = AuditSanitizer.sanitize(action, 48),
                userName = AuditSanitizer.sanitize(userName, 80).ifBlank { "النظام" },
                summary = AuditSanitizer.sanitize(summary, 280),
                createdAt = nowTimestamp()
            )
        )
    }

    suspend fun requireOpenPeriod(date: String): FinancialPeriodEntity {
        val normalizedDate = date.trim().take(10)
        if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(normalizedDate)) {
            throw IllegalStateException("صيغة التاريخ غير صالحة (المطلوب YYYY-MM-DD)")
        }
        val period = dao.findFinancialPeriodForDate(normalizedDate)
            ?: throw IllegalStateException("لا توجد فترة مالية تغطي التاريخ $normalizedDate؛ يرجى إنشاء سنة/فترة مالية مفتوحة أولاً")
        if (period.status != "open") {
            throw IllegalStateException("الفترة المالية (${period.name}) مغلقة؛ لا يمكن ترحيل أو تعديل قيود في هذا التاريخ")
        }
        val fy = dao.getFiscalYearById(period.fiscalYearId)
        if (fy != null && fy.status != "open") {
            throw IllegalStateException("السنة المالية (${fy.name}) مقفلة؛ لا يمكن تنفيذ قيود فيها")
        }
        return period
    }

    suspend fun resolveCurrencyAndRateBd(currencyId: Int, requestedRate: BigDecimal?): Pair<CurrencyEntity, BigDecimal> {
        val currencies = dao.getCurrencies()
        val curr = currencies.firstOrNull { it.id == currencyId }
            ?: currencies.firstOrNull { it.isDefault }
            ?: CurrencyEntity(id = 1, no = 1, code = "SAR", name = "ريال سعودي", symbol = "ر.س", decimalPlaces = 2, exchangeRate = BigDecimal.ONE, isDefault = true)
        val rate = when {
            requestedRate != null && requestedRate > BigDecimal.ZERO -> MoneyMath.roundFx(requestedRate)
            requestedRate != null && requestedRate <= BigDecimal.ZERO -> throw IllegalStateException("سعر الصرف يجب أن يكون أكبر من صفر")
            curr.isDefault -> BigDecimal.ONE
            else -> MoneyMath.roundFx(if (curr.exchangeRate > BigDecimal.ZERO) curr.exchangeRate else BigDecimal.ONE)
        }
        if (curr.isDefault && rate.subtract(BigDecimal.ONE).abs() > BigDecimal("0.0001")) {
            throw IllegalStateException("سعر صرف العملة الأساسية يجب أن يساوي 1.0")
        }
        return curr to rate
    }

    suspend fun resolveCurrencyAndRate(currencyId: Int, requestedRate: Double?): Pair<CurrencyEntity, Double> {
        val (curr, rateBd) = resolveCurrencyAndRateBd(currencyId, requestedRate?.let { MoneyMath.bdExact(it) })
        return curr to rateBd.toDouble()
    }

    suspend fun ensurePhase2Defaults() {
        val accounts = dao.getAccounts()
        if (accounts.isEmpty()) return

        val byCode = accounts.associateBy { it.code }
        val a2000 = byCode["2000"]?.id
        val a3000 = byCode["3000"]?.id
        val a4000 = byCode["4000"]?.id
        val a5000 = byCode["5000"]?.id

        suspend fun ensureAcc(
            code: String,
            name: String,
            type: String,
            normalBalance: String,
            systemKey: String? = null,
            parentId: Int? = null,
            isSystem: Boolean = true,
            isLeaf: Boolean = true
        ): AccountEntity {
            val existing = dao.getAccountByCode(code) ?: systemKey?.let { dao.getAccountBySystemKey(it) }
            if (existing != null) return existing
            val id = dao.insertAccount(
                AccountEntity(
                    code = code,
                    name = name,
                    type = type,
                    normalBalance = normalBalance,
                    systemKey = systemKey,
                    parentId = parentId,
                    isSystem = isSystem,
                    isLeaf = isLeaf,
                    isActive = true
                )
            ).toInt()
            return dao.getAccountById(id)!!
        }

        ensureAcc("2102", "مصاريف مستحقة الدفع", "LIABILITY", "CREDIT", "ACCRUED_EXPENSES", a2000, isSystem = true, isLeaf = true)
        ensureAcc("3201", "أرباح فروقات العملة", "REVENUE", "CREDIT", "FX_GAIN", a3000, isSystem = true, isLeaf = true)
        ensureAcc("4201", "خسائر فروقات العملة", "EXPENSE", "DEBIT", "FX_LOSS", a4000, isSystem = true, isLeaf = true)
        ensureAcc("5103", "تسوية الأرصدة الافتتاحية", "EQUITY", "CREDIT", "OPENING_EQUITY", a5000, isSystem = true, isLeaf = true)
        val a4300 = ensureAcc("4300", "المصاريف التشغيلية والعمومية", "EXPENSE", "DEBIT", null, a4000, isSystem = true, isLeaf = false)
        ensureAcc("4301", "رواتب وأجور", "EXPENSE", "DEBIT", null, a4300.id, isSystem = false, isLeaf = true)
        ensureAcc("4302", "إيجار ومرافق", "EXPENSE", "DEBIT", null, a4300.id, isSystem = false, isLeaf = true)
        ensureAcc("4303", "كهرباء واتصالات", "EXPENSE", "DEBIT", null, a4300.id, isSystem = false, isLeaf = true)
        ensureAcc("4304", "تسويق وضيافة", "EXPENSE", "DEBIT", null, a4300.id, isSystem = false, isLeaf = true)
        ensureAcc("4305", "مصاريف عمومية أخرى", "EXPENSE", "DEBIT", null, a4300.id, isSystem = false, isLeaf = true)

        // Ensure open fiscal year & monthly periods exist for current calendar year (and 2026 for test fixtures)
        val years = dao.getFiscalYears()
        val currentYearInt = Calendar.getInstance().get(Calendar.YEAR)
        val targetYears = linkedSetOf(2026, currentYearInt)
        for (yr in targetYears) {
            if (years.none { it.startDate.startsWith("$yr-") }) {
                val fyId = dao.insertFiscalYear(
                    FiscalYearEntity(
                        code = "FY-$yr",
                        name = "السنة المالية $yr",
                        startDate = "$yr-01-01",
                        endDate = "$yr-12-31",
                        status = "open",
                        isDefault = (yr == currentYearInt)
                    )
                ).toInt()
                createMonthlyPeriodsInternal(fyId, yr)
            }
        }
        inventory.ensurePolicy()
        taxEngine.ensureDefaultTaxConfigs()
    }

    private suspend fun createMonthlyPeriodsInternal(fiscalYearId: Int, year: Int) {
        val monthNames = listOf(
            "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
            "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"
        )
        val cal = Calendar.getInstance()
        for (m in 1..12) {
            cal.set(year, m - 1, 1)
            val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
            val mm = m.toString().padStart(2, '0')
            val ddEnd = maxDay.toString().padStart(2, '0')
            dao.insertFinancialPeriod(
                FinancialPeriodEntity(
                    fiscalYearId = fiscalYearId,
                    periodNumber = m,
                    name = "${monthNames[m - 1]} $year",
                    periodType = "MONTHLY",
                    startDate = "$year-$mm-01",
                    endDate = "$year-$mm-$ddEnd",
                    status = "open"
                )
            )
        }
    }

    suspend fun ensureSeeded() {
        if (dao.getAccounts().isNotEmpty()) {
            ensurePhase2Defaults()
            return
        }

        // Branches & Warehouses
        val branchId = dao.insertBranch(
            BranchEntity(
                no = 1,
                name = "الفرع الرئيسي - الرياض",
                address = "طريق الملك فهد، حي العليا",
                phone = "0112345678",
                managerName = "أحمد العتيبي"
            )
        ).toInt()
        dao.insertBranch(
            BranchEntity(
                no = 2,
                name = "فرع جدة التجاري",
                address = "شارع التحلية، جدة",
                phone = "0126543210",
                managerName = "سعد الحربي"
            )
        )
        val whMainId = dao.insertWarehouse(
            WarehouseEntity(
                no = 1,
                code = "WH-001",
                name = "المستودع الرئيسي",
                address = "الحي الصناعي الثاني - الرياض",
                phone = "0118765432",
                description = "المستودع المركزي للتوريد والتوزيع",
                isActive = true,
                branchId = branchId
            )
        ).toInt()
        dao.insertWarehouse(
            WarehouseEntity(
                no = 2,
                code = "WH-002",
                name = "مستودع المعرض",
                address = "طريق الملك فهد",
                phone = "0112349900",
                description = "مستودع صالة البيع المباشر",
                isActive = true,
                branchId = branchId
            )
        )

        // Currencies
        dao.insertCurrency(CurrencyEntity(no = 1, code = "SAR", name = "ريال سعودي", symbol = "ر.س", decimalPlaces = 2, exchangeRate = BigDecimal.ONE, isDefault = true))
        dao.insertCurrency(CurrencyEntity(no = 2, code = "USD", name = "دولار أمريكي", symbol = "$", decimalPlaces = 2, exchangeRate = BigDecimal("3.75"), isDefault = false))
        dao.insertCurrency(CurrencyEntity(no = 3, code = "EUR", name = "يورو", symbol = "€", decimalPlaces = 2, exchangeRate = BigDecimal("4.05"), isDefault = false))

        // Users (hashed via PBKDF2-SHA256 with unique random salts)
        dao.insertUser(
            UserEntity(
                no = 1,
                username = "admin",
                name = "خالد المنصور",
                email = "admin@almizan.sa",
                password = PasswordHasher.hashPassword("admin123"),
                roleName = "مدير النظام",
                isActive = true,
                branchId = branchId,
                permissionsJson = encodePermissions(defaultAllPermissions())
            )
        )
        dao.insertUser(
            UserEntity(
                no = 2,
                username = "accountant",
                name = "سارة القحطاني",
                email = "sara@almizan.sa",
                password = PasswordHasher.hashPassword("123456"),
                roleName = "محاسب أول",
                isActive = true,
                branchId = branchId,
                permissionsJson = encodePermissions(defaultAccountantPermissions())
            )
        )

        // Chart of Accounts (Section 4 of sys_anlsis)
        val a1000 = dao.insertAccount(AccountEntity(code = "1000", name = "الأصول", type = "ASSET", normalBalance = "DEBIT", isSystem = true, isLeaf = false)).toInt()
        val a2000 = dao.insertAccount(AccountEntity(code = "2000", name = "الخصوم", type = "LIABILITY", normalBalance = "CREDIT", isSystem = true, isLeaf = false)).toInt()
        val a3000 = dao.insertAccount(AccountEntity(code = "3000", name = "الإيرادات", type = "REVENUE", normalBalance = "CREDIT", isSystem = true, isLeaf = false)).toInt()
        val a4000 = dao.insertAccount(AccountEntity(code = "4000", name = "المصاريف", type = "EXPENSE", normalBalance = "DEBIT", isSystem = true, isLeaf = false)).toInt()
        val a5000 = dao.insertAccount(AccountEntity(code = "5000", name = "حقوق الملكية", type = "EQUITY", normalBalance = "CREDIT", isSystem = true, isLeaf = false)).toInt()
        val a6000 = dao.insertAccount(AccountEntity(code = "6000", name = "الضرائب", type = "LIABILITY", normalBalance = "CREDIT", isSystem = true, isLeaf = false)).toInt()

        dao.insertAccount(AccountEntity(code = "1101", name = "الصندوق", type = "ASSET", normalBalance = "DEBIT", systemKey = "CASH", parentId = a1000))
        dao.insertAccount(AccountEntity(code = "1102", name = "البنك", type = "ASSET", normalBalance = "DEBIT", systemKey = "BANK", parentId = a1000))
        dao.insertAccount(AccountEntity(code = "1103", name = "العملاء", type = "ASSET", normalBalance = "DEBIT", systemKey = "AR", parentId = a1000))
        dao.insertAccount(AccountEntity(code = "1104", name = "المخزون", type = "ASSET", normalBalance = "DEBIT", systemKey = "INVENTORY", parentId = a1000))
        dao.insertAccount(AccountEntity(code = "1201", name = "الأصول الثابتة", type = "ASSET", normalBalance = "DEBIT", parentId = a1000))

        dao.insertAccount(AccountEntity(code = "2101", name = "الموردين", type = "LIABILITY", normalBalance = "CREDIT", systemKey = "AP", parentId = a2000))
        dao.insertAccount(AccountEntity(code = "2201", name = "القروض", type = "LIABILITY", normalBalance = "CREDIT", parentId = a2000))

        dao.insertAccount(AccountEntity(code = "3101", name = "المبيعات", type = "REVENUE", normalBalance = "CREDIT", systemKey = "REVENUE", parentId = a3000))
        dao.insertAccount(AccountEntity(code = "3102", name = "مردود المبيعات", type = "REVENUE", normalBalance = "DEBIT", systemKey = "SALES_RETURN", parentId = a3000))
        dao.insertAccount(AccountEntity(code = "3103", name = "خصومات ممنوحة", type = "REVENUE", normalBalance = "DEBIT", parentId = a3000))

        dao.insertAccount(AccountEntity(code = "4101", name = "المشتريات", type = "EXPENSE", normalBalance = "DEBIT", systemKey = "PURCHASES", parentId = a4000))
        dao.insertAccount(AccountEntity(code = "4102", name = "مردود المشتريات", type = "EXPENSE", normalBalance = "CREDIT", systemKey = "PURCHASE_RETURN", parentId = a4000))
        dao.insertAccount(AccountEntity(code = "4103", name = "خصومات مكتسبة", type = "EXPENSE", normalBalance = "CREDIT", parentId = a4000))
        dao.insertAccount(AccountEntity(code = "4104", name = "تكلفة البضاعة المباعة", type = "EXPENSE", normalBalance = "DEBIT", systemKey = "COGS", parentId = a4000))
        dao.insertAccount(AccountEntity(code = "4105", name = "فروقات الجرد المخزني", type = "EXPENSE", normalBalance = "DEBIT", systemKey = "ADJUSTMENT", parentId = a4000))

        dao.insertAccount(AccountEntity(code = "5101", name = "رأس المال", type = "EQUITY", normalBalance = "CREDIT", parentId = a5000))
        dao.insertAccount(AccountEntity(code = "5102", name = "الأرباح والخسائر", type = "EQUITY", normalBalance = "CREDIT", parentId = a5000))

        dao.insertAccount(AccountEntity(code = "6101", name = "ضريبة المخرجات", type = "LIABILITY", normalBalance = "CREDIT", systemKey = "TAX_OUTPUT", parentId = a6000))
        dao.insertAccount(AccountEntity(code = "6102", name = "ضريبة المدخلات", type = "ASSET", normalBalance = "DEBIT", systemKey = "TAX_INPUT", parentId = a6000))

        // Categories & Units
        val cat1 = dao.insertCategory(CategoryEntity(no = 1, name = "الأجهزة الإلكترونية", description = "نقاط البيع والطابعات والماسحات")).toInt()
        val cat2 = dao.insertCategory(CategoryEntity(no = 2, name = "مستلزمات مكتبية", description = "ورق حراري وأحبار ومكتبية")).toInt()

        val uPiece = dao.insertUnit(UnitEntity(no = 1, name = "حبة", description = "الوحدة الأساسية المفردة")).toInt()
        val uBox = dao.insertUnit(UnitEntity(no = 2, name = "كرتون", description = "عبوة مجمعة 5 أو 10 قطع")).toInt()

        // Customers & Suppliers
        val cust1 = dao.insertCustomer(
            CustomerEntity(
                no = 1,
                name = "شركة الأفق للتجارة",
                phone = "0501234567",
                email = "info@alofoq.sa",
                address = "الرياض - حي الملز",
                taxNumber = "300112233445503",
                customerType = "شركات",
                openingBalance = BigDecimal("5000.00"),
                balanceType = "debit",
                currentBalance = BigDecimal("5000.00")
            )
        ).toInt()
        dao.insertCustomer(
            CustomerEntity(
                no = 2,
                name = "مؤسسة النخبة الرقمية",
                phone = "0559876543",
                email = "sales@alnokhba.sa",
                address = "جدة - طريق المدينة",
                customerType = "مؤسسات",
                openingBalance = BigDecimal.ZERO,
                balanceType = "debit",
                currentBalance = BigDecimal.ZERO
            )
        )

        val sup1 = dao.insertSupplier(
            SupplierEntity(
                no = 1,
                name = "مجموعة التقنية الحديثة",
                phone = "0541112233",
                email = "supply@moderntech.sa",
                address = "الرياض - العليا",
                supplierType = "مورد جملة",
                openingBalance = BigDecimal("2500.00"),
                balanceType = "credit",
                currentBalance = BigDecimal("2500.00")
            )
        ).toInt()
        dao.insertSupplier(
            SupplierEntity(
                no = 2,
                name = "الشركة العربية للتوريدات",
                phone = "0564445566",
                email = "orders@arabiasupply.sa",
                address = "الدمام - المنطقة الصناعية",
                supplierType = "مصنع",
                openingBalance = BigDecimal.ZERO,
                balanceType = "credit",
                currentBalance = BigDecimal.ZERO
            )
        )

        // Products with ProductStock & ProductUnits
        suspend fun seedProduct(
            no: Int,
            name: String,
            barcode: String,
            catId: Int,
            qty: Double,
            saleP: Double,
            purchP: Double,
            boxFactor: Double,
            boxSaleP: Double,
            boxPurchP: Double
        ): Pair<Int, Int> {
            val pid = dao.insertProduct(
                ProductEntity(no = no, name = name, barcode = barcode, categoryId = catId, isStopped = false, notes = "منتج معتمد")
            ).toInt()
            val purchBd = MoneyMath.bd(purchP)
            val saleBd = MoneyMath.bd(saleP)
            val boxSaleBd = MoneyMath.bd(boxSaleP)
            val boxPurchBd = MoneyMath.bd(boxPurchP)
            val sid = dao.insertProductStock(
                ProductStockEntity(productId = pid, warehouseId = whMainId, quantity = MoneyMath.bd(qty), avgCostBase = purchBd, updatedAt = nowTimestamp())
            ).toInt()
            dao.insertProductUnit(
                ProductUnitEntity(productStockId = sid, unitId = uPiece, isBaseUnit = true, factor = BigDecimal.ONE, salePrice = saleBd, purchasePrice = purchBd, costPrice = purchBd)
            )
            dao.insertProductUnit(
                ProductUnitEntity(productStockId = sid, unitId = uBox, isBaseUnit = false, factor = MoneyMath.bd(boxFactor), salePrice = boxSaleBd, purchasePrice = boxPurchBd, costPrice = boxPurchBd)
            )
            return pid to sid
        }

        val (p1Id, s1Id) = seedProduct(1001, "طابعة فواتير حرارية Epson TM", "6281001001", cat1, 24.0, 680.0, 490.0, 5.0, 3250.0, 2400.0)
        val (p2Id, s2Id) = seedProduct(1002, "قارئ باركود لاسلكي 2D", "6281001002", cat1, 40.0, 320.0, 210.0, 10.0, 3000.0, 2000.0)
        seedProduct(1003, "رول ورق حراري 80مم (شدة 10)", "6281001003", cat2, 120.0, 55.0, 36.0, 10.0, 520.0, 340.0)

        // Ensure Phase 2 system accounts & open fiscal periods exist BEFORE seeding initial posted invoices
        ensurePhase2Defaults()

        // Opening Capital Entry
        val cashAcc = dao.getAccountBySystemKey("CASH")!!
        val capAcc = dao.getAccounts().first { it.code == "5101" }
        val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
        val openingPeriod = dao.findFinancialPeriodForDate(today())
        val jeInit = dao.insertJournalEntry(
            JournalEntryEntity(
                entryNo = nextSeq("journal_entry"),
                date = today(),
                description = "قيد الأرصدة الافتتاحية ورأس المال",
                sourceType = "OPENING",
                sourceId = 1,
                status = "posted",
                financialPeriodId = openingPeriod?.id,
                branchId = 1,
                createdBy = "النظام",
                postedAt = nowTimestamp()
            )
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("50000.00"), credit = BigDecimal.ZERO, branchId = 1, note = "رصيد افتتاحي للصندوق"))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = BigDecimal("24480.00"), credit = BigDecimal.ZERO, branchId = 1, note = "قيمة المخزون الافتتاحي"))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = capAcc.id, accountCode = capAcc.code, accountName = capAcc.name, debit = BigDecimal.ZERO, credit = BigDecimal("74480.00"), branchId = 1, note = "رأس مال التأسيس"))

        // Initial posted Sales Invoice & Purchase Invoice so reports are rich immediately
        val pInvId = savePurchaseInvoice(
            PurchaseInvoiceDto(
                invoiceNo = 101,
                date = today(),
                supplierId = sup1,
                warehouseId = whMainId,
                currencyId = 1,
                paymentType = "credit",
                note = "توريد أجهزة نقاط البيع",
                items = listOf(
                    InvoiceItemDto(productId = p1Id, productName = "طابعة فواتير حرارية Epson TM", unitName = "حبة", factor = 1.0, quantity = 5.0, price = 490.0, discount = 0.0)
                )
            )
        ).id
        postPurchaseInvoice(pInvId)

        val sInvId = saveSalesInvoice(
            SalesInvoiceDto(
                no = 101,
                date = today(),
                customerId = cust1,
                warehouseId = whMainId,
                currencyId = 1,
                paymentType = "cash",
                note = "مبيعات نقدية أولى",
                items = listOf(
                    InvoiceItemDto(productStockId = s1Id, productId = p1Id, productName = "طابعة فواتير حرارية Epson TM", unitName = "حبة", factor = 1.0, quantity = 2.0, price = 680.0, discount = 0.0),
                    InvoiceItemDto(productStockId = s2Id, productId = p2Id, productName = "قارئ باركود لاسلكي 2D", unitName = "حبة", factor = 1.0, quantity = 3.0, price = 320.0, discount = 20.0)
                )
            )
        ).id
        postSalesInvoice(sInvId)

        dao.saveSequence(SequenceEntity("branch", 2))
        dao.saveSequence(SequenceEntity("warehouse", 2))
        dao.saveSequence(SequenceEntity("category", 2))
        dao.saveSequence(SequenceEntity("unit", 2))
        dao.saveSequence(SequenceEntity("currency", 3))
        dao.saveSequence(SequenceEntity("user", 2))
        dao.saveSequence(SequenceEntity("product", 1003))
        dao.saveSequence(SequenceEntity("customer", 2))
        dao.saveSequence(SequenceEntity("supplier", 2))
        dao.saveSequence(SequenceEntity("sales_invoice", 101))
        dao.saveSequence(SequenceEntity("purchase_invoice", 101))
        dao.saveSequence(SequenceEntity("sales_return", 100))
        dao.saveSequence(SequenceEntity("purchase_return", 100))
        dao.saveSequence(SequenceEntity("adjustment", 100))
        dao.saveSequence(SequenceEntity("warehouse_transfer", 0))
        dao.saveSequence(SequenceEntity("stock_count", 0))

        audit("System", "SEED", "تم تهيئة قاعدة البيانات والشجرة المحاسبية بنجاح")
    }

    suspend fun getDashboardSummary(
        fromDate: String? = null,
        toDate: String? = null,
        branchId: Int? = null,
        warehouseId: Int? = null
    ): DashboardSummaryDto = reporting.getDashboardSummary(fromDate, toDate, branchId, warehouseId)

    suspend fun getProductsDto(): List<ProductDto> {
        val products = dao.getProducts()
        val categories = dao.getCategories().associateBy { it.id }
        val warehouses = dao.getWarehouses().associateBy { it.id }
        val units = dao.getUnits().associateBy { it.id }
        val stocks = dao.getAllProductStocks()
        val pUnits = dao.getAllProductUnits()
        val batches = dao.getProductBatches()

        return products.map { p ->
            val prodStocks = stocks.filter { it.productId == p.id }
            val primaryStock = prodStocks.firstOrNull { it.warehouseId == 1 } ?: prodStocks.firstOrNull()
            val wh = primaryStock?.let { warehouses[it.warehouseId] }
            val unitDtos = if (primaryStock != null) {
                pUnits.filter { it.productStockId == primaryStock.id }.map { pu ->
                    ProductUnitDto(
                        id = pu.id,
                        productStockId = pu.productStockId,
                        unitId = pu.unitId,
                        unitName = units[pu.unitId]?.name ?: "",
                        isBaseUnit = pu.isBaseUnit,
                        factor = pu.factor.toDouble(),
                        salePrice = pu.salePrice.toDouble(),
                        purchasePrice = pu.purchasePrice.toDouble(),
                        costPrice = pu.costPrice.toDouble(),
                        factorDecimal = fmtDec(pu.factor, 0),
                        salePriceDecimal = fmtDec(pu.salePrice, 2),
                        purchasePriceDecimal = fmtDec(pu.purchasePrice, 2),
                        costPriceDecimal = fmtDec(pu.costPrice, 2)
                    )
                }
            } else emptyList()

            val whStockDtos = prodStocks.mapNotNull { st ->
                val w = warehouses[st.warehouseId] ?: return@mapNotNull null
                val avgBd = inventory.effectiveAvgCostBd(st, pUnits.filter { it.productStockId == st.id })
                val activeBatchCnt = batches.count { it.productId == p.id && it.warehouseId == st.warehouseId && it.remainingQtyBase > BigDecimal("0.0001") && it.status != "BLOCKED" }
                val qtyScaled = MoneyMath.round(st.quantity, 4)
                val avgScaled = MoneyMath.round(avgBd, 6)
                val valScaled = InventoryMath.computeLineValue(st.quantity, avgBd)
                ProductWarehouseStockDto(
                    productStockId = st.id,
                    warehouseId = st.warehouseId,
                    warehouseCode = w.code.ifBlank { "WH-${w.no.toString().padStart(3, '0')}" },
                    warehouseName = w.name,
                    isWarehouseActive = w.isActive,
                    quantity = qtyScaled.toDouble(),
                    avgCostBase = avgScaled.toDouble(),
                    valuation = valScaled.toDouble(),
                    activeBatchesCount = activeBatchCnt,
                    quantityDecimal = fmtDec(qtyScaled, 2),
                    avgCostBaseDecimal = fmtDec(avgScaled, 2),
                    valuationDecimal = fmtDec(valScaled, 2)
                )
            }
            val totalQtyAllBd = MoneyMath.sumBd(
                prodStocks.filter { warehouses[it.warehouseId] != null }.map { MoneyMath.round(it.quantity, 4) },
                4
            )
            val primaryQtyBd = MoneyMath.round(primaryStock?.quantity ?: BigDecimal.ZERO, 4)
            val primaryAvgBd = primaryStock?.let { inventory.effectiveAvgCostBd(it, pUnits.filter { u -> u.productStockId == it.id }) }
                ?: whStockDtos.firstOrNull()?.let { MoneyMath.bdOrNull(it.avgCostBaseDecimal) ?: MoneyMath.bdExact(it.avgCostBase) }
                ?: BigDecimal.ZERO
            val primaryAvgScaled = MoneyMath.round(primaryAvgBd, 6)
            val activeBatches = batches.filter { it.productId == p.id && it.remainingQtyBase > BigDecimal("0.0001") && it.status != "BLOCKED" }
            val earliestExp = activeBatches.mapNotNull { it.expiryDate?.takeIf { d -> d.isNotBlank() } }.minOrNull() ?: p.expiryDate

            ProductDto(
                id = p.id,
                no = p.no,
                name = p.name,
                barcode = p.barcode,
                categoryId = p.categoryId,
                categoryName = categories[p.categoryId]?.name ?: "",
                warehouseId = primaryStock?.warehouseId ?: 1,
                warehouseName = wh?.name ?: "المستودع الرئيسي",
                productStockId = primaryStock?.id ?: 0,
                currentQuantity = primaryQtyBd.toDouble(),
                totalQuantityAllWarehouses = totalQtyAllBd.toDouble(),
                avgCostBase = primaryAvgScaled.toDouble(),
                unitPrecision = p.unitPrecision,
                trackBatch = p.trackBatch,
                trackExpiry = p.trackExpiry,
                allowNegativeStock = p.allowNegativeStock,
                minStockLevel = p.minStockLevel.toDouble(),
                isStopped = p.isStopped,
                expiryDate = p.expiryDate,
                notes = p.notes,
                taxConfigId = p.taxConfigId,
                isTaxExempt = p.isTaxExempt,
                units = unitDtos,
                warehouseStocks = whStockDtos,
                activeBatchesCount = activeBatches.size,
                earliestExpiryDate = earliestExp,
                currentQuantityDecimal = fmtDec(primaryQtyBd, 2),
                totalQuantityAllWarehousesDecimal = fmtDec(totalQtyAllBd, 2),
                avgCostBaseDecimal = fmtDec(primaryAvgScaled, 2),
                minStockLevelDecimal = fmtDec(p.minStockLevel, 2)
            )
        }
    }

    suspend fun saveProduct(dto: ProductDto): ProductDto {
        val cleanName = dto.name.trim()
        if (cleanName.isBlank()) throw IllegalStateException("اسم الصنف مطلوب")
        val cleanBarcode = inventory.validateUniqueBarcode(dto.barcode, dto.id)
        val safePrecision = dto.unitPrecision.coerceIn(0, 6)
        val minStockBd = (MoneyMath.bdOrNull(dto.minStockLevelDecimal) ?: MoneyMath.bdExact(dto.minStockLevel)).max(BigDecimal.ZERO)
        val currentQtyBd = MoneyMath.bdOrNull(dto.currentQuantityDecimal) ?: MoneyMath.bdExact(dto.currentQuantity)
        val avgCostBd = MoneyMath.bdOrNull(dto.avgCostBaseDecimal) ?: MoneyMath.bdExact(dto.avgCostBase)
        val no = if (dto.id > 0) {
            dao.getProductById(dto.id)?.no ?: if (dto.no > 0) dto.no else nextSeq("product", 1001)
        } else {
            if (dto.no > 0) dto.no else nextSeq("product", 1001)
        }
        val pid = if (dto.id > 0) {
            dao.updateProduct(
                ProductEntity(
                    id = dto.id,
                    no = no,
                    name = cleanName,
                    barcode = cleanBarcode,
                    categoryId = dto.categoryId,
                    isStopped = dto.isStopped,
                    expiryDate = dto.expiryDate?.trim()?.takeIf { it.isNotEmpty() },
                    notes = dto.notes,
                    unitPrecision = safePrecision,
                    trackBatch = dto.trackBatch,
                    trackExpiry = dto.trackExpiry,
                    allowNegativeStock = dto.allowNegativeStock,
                    minStockLevel = minStockBd,
                    taxConfigId = dto.taxConfigId,
                    isTaxExempt = dto.isTaxExempt
                )
            )
            dto.id
        } else {
            dao.insertProduct(
                ProductEntity(
                    no = no,
                    name = cleanName,
                    barcode = cleanBarcode,
                    categoryId = dto.categoryId,
                    isStopped = dto.isStopped,
                    expiryDate = dto.expiryDate?.trim()?.takeIf { it.isNotEmpty() },
                    notes = dto.notes,
                    unitPrecision = safePrecision,
                    trackBatch = dto.trackBatch,
                    trackExpiry = dto.trackExpiry,
                    allowNegativeStock = dto.allowNegativeStock,
                    minStockLevel = minStockBd,
                    taxConfigId = dto.taxConfigId,
                    isTaxExempt = dto.isTaxExempt
                )
            ).toInt()
        }

        val whId = if (dto.warehouseId > 0) dto.warehouseId else 1
        val unitsToSave = if (dto.units.isNotEmpty()) dto.units else listOf(
            ProductUnitDto(unitId = 1, isBaseUnit = true, factor = 1.0, salePrice = 100.0, purchasePrice = 70.0, costPrice = 70.0)
        )
        val baseUnitDto = unitsToSave.firstOrNull { it.isBaseUnit } ?: unitsToSave.first()
        val baseCostPriceBd = MoneyMath.bdOrNull(baseUnitDto.costPriceDecimal) ?: MoneyMath.bdExact(baseUnitDto.costPrice)
        val basePurchPriceBd = MoneyMath.bdOrNull(baseUnitDto.purchasePriceDecimal) ?: MoneyMath.bdExact(baseUnitDto.purchasePrice)
        val rawBaseFactorBd = MoneyMath.bdOrNull(baseUnitDto.factorDecimal) ?: MoneyMath.bdExact(baseUnitDto.factor)
        val baseFactorBd = if (rawBaseFactorBd > BigDecimal.ZERO) rawBaseFactorBd else BigDecimal.ONE
        val initialBaseCostBd = when {
            baseCostPriceBd > BigDecimal.ZERO -> baseCostPriceBd.divide(baseFactorBd, 6, RoundingMode.HALF_UP)
            basePurchPriceBd > BigDecimal.ZERO -> basePurchPriceBd.divide(baseFactorBd, 6, RoundingMode.HALF_UP)
            avgCostBd > BigDecimal.ZERO -> avgCostBd
            else -> BigDecimal.ZERO
        }

        val stock = dao.getStock(pid, whId)
        val eps = BigDecimal("0.000001")
        val stockId = if (stock == null) {
            dao.insertProductStock(
                ProductStockEntity(
                    productId = pid,
                    warehouseId = whId,
                    quantity = currentQtyBd,
                    avgCostBase = initialBaseCostBd,
                    updatedAt = nowTimestamp()
                )
            ).toInt()
        } else {
            if (dto.id == 0 || stock.avgCostBase <= eps) {
                dao.updateProductStock(
                    stock.copy(
                        quantity = if (dto.id == 0) currentQtyBd else stock.quantity,
                        avgCostBase = if (stock.avgCostBase <= eps) initialBaseCostBd else stock.avgCostBase,
                        updatedAt = nowTimestamp()
                    )
                )
            }
            stock.id
        }

        dao.deleteProductUnitsByStock(stockId)
        for (u in unitsToSave) {
            val fRaw = MoneyMath.bdOrNull(u.factorDecimal) ?: MoneyMath.bdExact(u.factor)
            val fBd = if (fRaw > BigDecimal.ZERO) fRaw else BigDecimal.ONE
            val saleBd = MoneyMath.bdOrNull(u.salePriceDecimal) ?: MoneyMath.bdExact(u.salePrice)
            val purchBd = MoneyMath.bdOrNull(u.purchasePriceDecimal) ?: MoneyMath.bdExact(u.purchasePrice)
            val costRaw = MoneyMath.bdOrNull(u.costPriceDecimal) ?: MoneyMath.bdExact(u.costPrice)
            val costBd = if (costRaw > BigDecimal.ZERO) costRaw else purchBd
            dao.insertProductUnit(
                ProductUnitEntity(
                    productStockId = stockId,
                    unitId = u.unitId,
                    isBaseUnit = u.isBaseUnit,
                    factor = fBd,
                    salePrice = saleBd,
                    purchasePrice = purchBd,
                    costPrice = costBd
                )
            )
        }
        audit("Product", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ المنتج: $cleanName")
        return getProductsDto().first { it.id == pid }
    }

    suspend fun saveSalesInvoice(dto: SalesInvoiceDto): SalesInvoiceDto {
        if (dto.id > 0) {
            val existing = dao.getSalesInvoiceById(dto.id)
            if (existing?.status == "posted" || existing?.status == "reversed") {
                throw IllegalStateException("لا يمكن تعديل فاتورة مبيعات مرحلة")
            }
        }
        val wh = inventory.requireActiveWarehouse(dto.warehouseId)
        val dateStr = dto.date.ifBlank { today() }
        val reqFxBd = MoneyMath.resolveExchangeRateDecimal(dto.exchangeRate, dto.exchangeRateDecimal)
        val (curr, fxRateBd) = resolveCurrencyAndRateBd(dto.currencyId, reqFxBd)
        val dec = curr.decimalPlaces.coerceIn(0, 6)
        val no = if (dto.id > 0) {
            dao.getSalesInvoiceById(dto.id)?.no ?: if (dto.no > 0) dto.no else nextSeq("sales_invoice", 101)
        } else {
            if (dto.no > 0) dto.no else nextSeq("sales_invoice", 101)
        }
        val customer = dto.customerId?.let { dao.getCustomerById(it) }
        val partnerExempt = customer?.isTaxExempt == true
        val reqRateBd = MoneyMath.resolveOptionalDtoDecimal(dto.taxRate, dto.taxRateDecimal)
        val headerProfile = taxEngine.resolveHeaderProfile(
            documentDate = dateStr,
            requestedTaxConfigId = dto.taxConfigId,
            requestedTaxCode = dto.taxCode,
            requestedRate = reqRateBd?.toDouble(),
            requestedRateBd = reqRateBd,
            requestedInclusive = dto.isTaxInclusive,
            requestedExempt = dto.isTaxExempt,
            partnerIsTaxExempt = partnerExempt
        )
        val (taxAgg, lineProfiles) = taxEngine.computeInvoiceLinesTax(
            documentDate = dateStr,
            headerProfile = headerProfile,
            partnerIsTaxExempt = partnerExempt,
            items = dto.items,
            decimals = dec
        )
        val baseNetBd = MoneyMath.toBase(taxAgg.netAmountBd, fxRateBd)
        val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
        val whBranchId = BranchResolver.resolveRequiredBranchId(wh.branchId, dto.branchId)

        val existingDraftSales = if (dto.id > 0) dao.getSalesInvoiceById(dto.id) else null
        val requestedPaidSales = MoneyMath.bdOrNull(dto.paidAmountDecimal)
            ?: if (dto.paidAmount > 0.0) MoneyMath.bdExact(dto.paidAmount) else (existingDraftSales?.paidAmount ?: BigDecimal.ZERO)
        val preservedPaidSales = MoneyMath.round(
            requestedPaidSales.max(BigDecimal.ZERO).min(taxAgg.netAmountBd),
            dec
        )

        val invId = db.withTransaction {
            val entity = InvoiceSalesEntity(
                id = dto.id,
                no = no,
                date = dateStr,
                dueDate = if (dto.paymentType.equals("credit", ignoreCase = true)) {
                    dto.dueDate?.trim()?.takeIf { it.isNotEmpty() } ?: dateStr
                } else {
                    null
                },
                paymentType = dto.paymentType,
                status = "draft",
                customerId = dto.customerId,
                warehouseId = dto.warehouseId,
                currencyId = curr.id,
                exchangeRate = fxRateBd,
                branchId = whBranchId,
                totalAmount = taxAgg.totalAmountBd,
                discountTotal = taxAgg.discountTotalBd,
                taxConfigId = headerProfile.taxConfigId,
                taxCode = headerProfile.code,
                taxName = headerProfile.name,
                taxRate = headerProfile.rateBd,
                taxType = headerProfile.taxType,
                taxCalculationMode = headerProfile.calculationMode,
                isTaxInclusive = headerProfile.isInclusive,
                isTaxExempt = headerProfile.isExempt,
                taxableAmount = taxAgg.taxableAmountBd,
                taxAmount = taxAgg.taxAmountBd,
                netAmount = taxAgg.netAmountBd,
                baseNetAmount = baseNetBd,
                paidAmount = preservedPaidSales,
                financialPeriodId = periodId,
                note = dto.note
            )
            val id = if (dto.id > 0) {
                dao.updateSalesInvoice(entity)
                dao.deleteSalesInvoiceItems(dto.id)
                dto.id
            } else {
                dao.insertSalesInvoice(entity).toInt()
            }

            dto.items.forEachIndexed { idx, item ->
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val rawQtyBd = MoneyMath.resolveDtoDecimal(item.quantity, item.quantityDecimal)
                val validatedQtyBd = InventoryMath.requirePositivePrecision(rawQtyBd, prod.unitPrecision, "كمية البيع (${prod.name})")
                val rawFactorBd = MoneyMath.resolveDtoDecimal(item.factor, item.factorDecimal)
                val factorBd = if (rawFactorBd > BigDecimal.ZERO) rawFactorBd else BigDecimal.ONE
                val priceBd = MoneyMath.resolveDtoDecimal(item.price, item.priceDecimal)
                val discBd = MoneyMath.resolveDtoDecimal(item.discount, item.discountDecimal)
                val stock = inventory.ensureStockWithUnits(item.productId, dto.warehouseId)
                val lineRes = taxAgg.lines[idx]
                val lp = lineProfiles[idx]
                dao.insertSalesInvoiceItem(
                    InvoiceSalesItemEntity(
                        invoiceId = id,
                        productStockId = stock.id,
                        productId = item.productId,
                        productName = item.productName.ifBlank { prod.name },
                        unitName = item.unitName.ifBlank { "حبة" },
                        factor = factorBd,
                        quantity = validatedQtyBd,
                        price = priceBd,
                        discount = discBd,
                        taxConfigId = lp.taxConfigId,
                        taxCode = lp.code,
                        taxRate = lineRes.effectiveRateBd,
                        taxType = lineRes.taxType,
                        isTaxInclusive = lineRes.isInclusive,
                        isTaxExempt = lineRes.isExempt,
                        taxableAmount = lineRes.taxableAmountBd,
                        taxAmount = lineRes.taxAmountBd,
                        batchId = item.batchId,
                        batchNo = item.batchNo,
                        expiryDate = item.expiryDate
                    )
                )
            }
            audit("InvoiceSales", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ فاتورة مبيعات رقم $no")
            id
        }
        return getSalesInvoiceDto(invId)
    }

    suspend fun getSalesInvoiceDto(id: Int): SalesInvoiceDto {
        val inv = dao.getSalesInvoiceById(id) ?: throw IllegalStateException("الفاتورة غير موجودة")
        val cust = inv.customerId?.let { dao.getCustomerById(it) }
        val curr = dao.getCurrencies().firstOrNull { it.id == inv.currencyId }
        val dec = (curr?.decimalPlaces ?: 2).coerceIn(0, 6)
        val items = dao.getSalesInvoiceItems(inv.id).map {
            InvoiceItemDto(
                id = it.id,
                productStockId = it.productStockId,
                productId = it.productId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor.toDouble(),
                quantity = it.quantity.toDouble(),
                price = it.price.toDouble(),
                discount = it.discount.toDouble(),
                taxConfigId = it.taxConfigId,
                taxCode = it.taxCode,
                taxRate = it.taxRate.toDouble(),
                taxType = it.taxType,
                isTaxInclusive = it.isTaxInclusive,
                isTaxExempt = it.isTaxExempt,
                taxableAmount = it.taxableAmount.toDouble(),
                taxAmount = it.taxAmount.toDouble(),
                batchId = it.batchId,
                batchNo = it.batchNo,
                expiryDate = it.expiryDate,
                factorDecimal = fmtDec(it.factor, 0),
                quantityDecimal = fmtDec(it.quantity, 0),
                priceDecimal = fmtDec(it.price, dec),
                discountDecimal = fmtDec(it.discount, dec),
                taxRateDecimal = fmtDec(it.taxRate, 0),
                taxableAmountDecimal = fmtDec(it.taxableAmount, dec),
                taxAmountDecimal = fmtDec(it.taxAmount, dec)
            )
        }
        val baseNetBd = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount else MoneyMath.toBase(inv.netAmount, inv.exchangeRate)
        val retCreditBd = InvoiceBalanceHelper.postedSalesReturnCreditForInvoice(inv, dao)
        val bal = InvoiceBalanceHelper.computeInvoiceBalance(
            status = inv.status,
            paymentType = inv.paymentType,
            netAmount = inv.netAmount,
            paidAmount = inv.paidAmount,
            postedReturnCredit = retCreditBd,
            scale = dec
        )
        val remainingBd = bal.outstanding
        val creditBalanceBd = bal.creditBalance
        val effectiveTaxableBd = if (inv.taxableAmount > BigDecimal.ZERO) inv.taxableAmount else inv.netAmount.subtract(inv.taxAmount).max(BigDecimal.ZERO)
        return SalesInvoiceDto(
            id = inv.id,
            no = inv.no,
            date = inv.date,
            dueDate = if (inv.paymentType.equals("credit", ignoreCase = true)) {
                inv.dueDate ?: inv.date
            } else {
                inv.date
            },
            paymentType = inv.paymentType,
            status = inv.status,
            customerId = inv.customerId,
            customerName = cust?.name ?: "عميل نقدي",
            warehouseId = inv.warehouseId,
            currencyId = inv.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = inv.exchangeRate.toDouble(),
            totalAmount = inv.totalAmount.toDouble(),
            discountTotal = inv.discountTotal.toDouble(),
            taxConfigId = inv.taxConfigId,
            taxCode = inv.taxCode,
            taxName = inv.taxName,
            taxRate = inv.taxRate.toDouble(),
            taxType = inv.taxType,
            taxCalculationMode = inv.taxCalculationMode,
            isTaxInclusive = inv.isTaxInclusive,
            isTaxExempt = inv.isTaxExempt,
            taxableAmount = effectiveTaxableBd.toDouble(),
            taxAmount = inv.taxAmount.toDouble(),
            netAmount = inv.netAmount.toDouble(),
            baseNetAmount = baseNetBd.toDouble(),
            paidAmount = inv.paidAmount.toDouble(),
            remainingAmount = remainingBd.toDouble(),
            financialPeriodId = inv.financialPeriodId,
            note = inv.note,
            items = items,
            branchId = inv.branchId,
            exchangeRateDecimal = fmtDec(inv.exchangeRate, 0),
            totalAmountDecimal = fmtDec(inv.totalAmount, dec),
            discountTotalDecimal = fmtDec(inv.discountTotal, dec),
            taxAmountDecimal = fmtDec(inv.taxAmount, dec),
            netAmountDecimal = fmtDec(inv.netAmount, dec),
            baseNetAmountDecimal = fmtDec(baseNetBd, 2),
            paidAmountDecimal = fmtDec(inv.paidAmount, dec),
            remainingAmountDecimal = fmtDec(remainingBd, dec),
            creditBalance = creditBalanceBd.toDouble(),
            creditBalanceDecimal = fmtDec(creditBalanceBd, dec),
            taxRateDecimal = fmtDec(inv.taxRate, 0),
            taxableAmountDecimal = fmtDec(effectiveTaxableBd, dec)
        )
    }

    suspend fun postSalesInvoice(invoiceId: Int): SalesInvoiceDto {
        val policy = inventory.ensurePolicy()
        db.withTransaction {
            val inv = dao.getSalesInvoiceById(invoiceId) ?: throw IllegalStateException("فاتورة المبيعات غير موجودة")
            if (inv.status == "posted") throw IllegalStateException("الفاتورة مرحلة مسبقاً")
            val wh = inventory.requireActiveWarehouse(inv.warehouseId)
            val effBranchId = BranchResolver.resolveRequiredBranchId(inv.branchId, wh.branchId)
            val items = dao.getSalesInvoiceItems(inv.id)
            if (items.isEmpty()) throw IllegalStateException("لا يمكن ترحيل فاتورة بدون أصناف")
            val period = requireOpenPeriod(inv.date)
            val (curr, fxRateBd) = resolveCurrencyAndRateBd(inv.currencyId, inv.exchangeRate)
            val isForeign = !curr.isDefault

            var totalCostBd = BigDecimal.ZERO
            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف (${item.productName}) غير موجود")
                val validatedQtyBd = InventoryMath.requirePositivePrecision(item.quantity, prod.unitPrecision, "كمية البيع (${prod.name})")
                val baseQty = MoneyMath.round(validatedQtyBd.multiply(item.factor), 6)
                val stock = inventory.ensureStockWithUnits(prod.id, inv.warehouseId)
                val units = dao.getProductUnitsByStock(stock.id)

                val allowNeg = InventoryMath.resolveAllowNegative(prod.allowNegativeStock, policy.allowNegativeStock)
                InventoryMath.assertStockAvailable(prod.name, wh.name, stock.quantity, baseQty, allowNeg)

                val allocations = inventory.consumeFromBatches(
                    product = prod,
                    warehouseId = inv.warehouseId,
                    qtyBase = baseQty,
                    preferredBatchId = item.batchId,
                    preferredBatchNo = item.batchNo
                )

                val beforeQty = stock.quantity
                val afterQty = MoneyMath.round(beforeQty.subtract(baseQty), 6)
                val stockUnitCost = inventory.effectiveAvgCostBd(stock, units)
                dao.updateProductStock(stock.copy(quantity = afterQty, avgCostBase = stockUnitCost, updatedAt = nowTimestamp()))

                if (allocations.isNotEmpty()) {
                    var runningQty = beforeQty
                    for (alloc in allocations) {
                        val unitCost = if (alloc.unitCostBaseBd > BigDecimal("0.000001")) alloc.unitCostBaseBd else stockUnitCost
                        val allocCost = InventoryMath.computeLineValue(alloc.allocatedQtyBaseBd, unitCost)
                        totalCostBd = totalCostBd.add(allocCost)
                        val stepAfter = MoneyMath.round(runningQty.subtract(alloc.allocatedQtyBaseBd), 6)
                        dao.insertStockMovement(
                            StockMovementEntity(
                                productId = stock.productId,
                                warehouseId = stock.warehouseId,
                                date = inv.date,
                                movementType = "SALE_OUT",
                                referenceType = "INVOICE_SALES",
                                referenceId = inv.id,
                                quantityBaseOut = alloc.allocatedQtyBaseBd,
                                beforeQtyBase = runningQty,
                                afterQtyBase = stepAfter,
                                unitCostBase = unitCost,
                                totalCost = allocCost,
                                unitName = item.unitName,
                                factor = item.factor,
                                batchId = alloc.batchId,
                                batchNo = alloc.batchNo,
                                createdBy = "النظام",
                                createdAt = nowTimestamp(),
                                note = "ترحيل فاتورة مبيعات #${inv.no}"
                            )
                        )
                        runningQty = stepAfter
                    }
                } else {
                    val lineCost = InventoryMath.computeLineValue(baseQty, stockUnitCost)
                    totalCostBd = totalCostBd.add(lineCost)
                    dao.insertStockMovement(
                        StockMovementEntity(
                            productId = stock.productId,
                            warehouseId = stock.warehouseId,
                            date = inv.date,
                            movementType = "SALE_OUT",
                            referenceType = "INVOICE_SALES",
                            referenceId = inv.id,
                            quantityBaseOut = baseQty,
                            beforeQtyBase = beforeQty,
                            afterQtyBase = afterQty,
                            unitCostBase = stockUnitCost,
                            totalCost = lineCost,
                            unitName = item.unitName,
                            factor = item.factor,
                            createdBy = "النظام",
                            createdAt = nowTimestamp(),
                            note = "ترحيل فاتورة مبيعات #${inv.no}"
                        )
                    )
                }
            }
            val totalCost = MoneyMath.round2(totalCostBd)

            val subtotalForeign = if (inv.taxableAmount > BigDecimal.ZERO || inv.isTaxInclusive) {
                inv.taxableAmount.max(BigDecimal.ZERO)
            } else {
                inv.totalAmount.subtract(inv.discountTotal).max(BigDecimal.ZERO)
            }
            val baseNet = MoneyMath.toBase(inv.netAmount, fxRateBd)
            val baseTax = MoneyMath.toBase(inv.taxAmount, fxRateBd)
            var baseRev = MoneyMath.toBase(subtotalForeign, fxRateBd)
            val diff = baseNet.subtract(baseRev.add(baseTax))
            if (!MoneyMath.isZero2(diff)) {
                baseRev = MoneyMath.round2(baseRev.add(diff))
            }

            if (inv.paymentType == "credit" && inv.customerId != null) {
                val cust = dao.getCustomerById(inv.customerId)
                if (cust != null) {
                    dao.updateCustomer(cust.copy(currentBalance = MoneyMath.round2(cust.currentBalance.add(baseNet))))
                }
            }

            val debitKey = when (inv.paymentType) {
                "cash" -> "CASH"
                "transfer" -> "BANK"
                else -> "AR"
            }
            val debitAcc = dao.getAccountBySystemKey(debitKey)!!
            val revAcc = dao.getAccountBySystemKey("REVENUE")!!
            val fallbackTaxOutAcc = dao.getAccountBySystemKey("TAX_OUTPUT")!!
            val cogsAcc = dao.getAccountBySystemKey("COGS")!!
            val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
            val accountsById = dao.getAccounts().associateBy { it.id }

            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = nextSeq("journal_entry"),
                    date = inv.date,
                    description = "قيد ترحيل فاتورة مبيعات رقم ${inv.no}",
                    sourceType = "INVOICE_SALES",
                    sourceId = inv.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = curr.id,
                    exchangeRate = fxRateBd,
                    branchId = effBranchId,
                    createdBy = "النظام",
                    postedAt = nowTimestamp()
                )
            ).toInt()

            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = debitAcc.id, accountCode = debitAcc.code, accountName = debitAcc.name,
                    debit = baseNet, credit = BigDecimal.ZERO,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = if (isForeign) inv.netAmount else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                    customerId = inv.customerId, invoiceNo = inv.no, branchId = effBranchId, note = "فاتورة مبيعات #${inv.no}"
                )
            )
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = revAcc.id, accountCode = revAcc.code, accountName = revAcc.name,
                    debit = BigDecimal.ZERO, credit = baseRev,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) subtotalForeign else BigDecimal.ZERO,
                    invoiceNo = inv.no, branchId = effBranchId, note = "إيراد مبيعات #${inv.no}"
                )
            )
            if (MoneyMath.isPositive(baseTax)) {
                val itemTaxByAccBd = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                val hasLineTax = items.any { it.taxAmount > BigDecimal.ZERO }
                if (hasLineTax) {
                    for (it in items) {
                        if (!MoneyMath.isPositive(it.taxAmount, 6)) continue
                        val accId = taxEngine.resolveTaxAccountId(it.taxConfigId ?: inv.taxConfigId, true) ?: fallbackTaxOutAcc.id
                        val cur = itemTaxByAccBd[accId] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
                        itemTaxByAccBd[accId] = cur.first.add(it.taxAmount.multiply(fxRateBd)) to cur.second.add(it.taxAmount)
                    }
                }
                val itemTaxByAcc = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (itemTaxByAccBd.isEmpty()) {
                    val accId = taxEngine.resolveTaxAccountId(inv.taxConfigId, true) ?: fallbackTaxOutAcc.id
                    itemTaxByAcc[accId] = baseTax to inv.taxAmount
                } else {
                    var groupedSumBd = BigDecimal.ZERO
                    for ((accId, raw) in itemTaxByAccBd) {
                        val b = MoneyMath.round2(raw.first)
                        groupedSumBd = groupedSumBd.add(b)
                        itemTaxByAcc[accId] = b to MoneyMath.round(raw.second, curr.decimalPlaces.coerceIn(0, 6))
                    }
                    val taxDiff = baseTax.subtract(groupedSumBd)
                    if (!MoneyMath.isZero2(taxDiff)) {
                        val firstKey = itemTaxByAcc.keys.first()
                        val firstVal = itemTaxByAcc[firstKey]!!
                        itemTaxByAcc[firstKey] = MoneyMath.round2(firstVal.first.add(taxDiff)) to firstVal.second
                    }
                }
                for ((accId, amounts) in itemTaxByAcc) {
                    if (!MoneyMath.isPositive(amounts.first)) continue
                    val acc = accountsById[accId] ?: fallbackTaxOutAcc
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = BigDecimal.ZERO, credit = amounts.first,
                            currencyId = curr.id, exchangeRate = fxRateBd,
                            foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) amounts.second else BigDecimal.ZERO,
                            invoiceNo = inv.no, branchId = effBranchId, note = "${inv.taxName.ifBlank { "ضريبة مخرجات" }} #${inv.no}"
                        )
                    )
                }
            }
            if (MoneyMath.isPositive(totalCost)) {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = cogsAcc.id, accountCode = cogsAcc.code, accountName = cogsAcc.name,
                        debit = totalCost, credit = BigDecimal.ZERO, invoiceNo = inv.no, branchId = effBranchId, note = "تكلفة المبيعات"
                    )
                )
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name,
                        debit = BigDecimal.ZERO, credit = totalCost, invoiceNo = inv.no, branchId = effBranchId, note = "صرف مخزون"
                    )
                )
            }

            val existingPaid = MoneyMath.round(
                inv.paidAmount.max(BigDecimal.ZERO).min(inv.netAmount),
                curr.decimalPlaces.coerceIn(0, 6)
            )
            val paidAmt = if (inv.paymentType == "credit") existingPaid else inv.netAmount
            dao.updateSalesInvoice(
                inv.copy(
                    status = "posted",
                    currencyId = curr.id,
                    exchangeRate = fxRateBd,
                    baseNetAmount = baseNet,
                    paidAmount = paidAmt,
                    financialPeriodId = period.id
                )
            )
            audit("InvoiceSales", "POST", "ترحيل فاتورة مبيعات رقم ${inv.no} بقيمة $baseNet")
        }
        return getSalesInvoiceDto(invoiceId)
    }

    suspend fun saveSalesReturn(dto: SalesReturnDto): SalesReturnDto {
        if (dto.id > 0) {
            val existing = dao.getSalesReturnById(dto.id)
            if (existing != null && existing.status != "draft") {
                if (existing.status == "posted") {
                    throw IllegalStateException("لا يمكن تعديل مردود مبيعات مرحل")
                }
                throw IllegalStateException("لا يمكن تعديل مردود مبيعات إلا في حالة المسودة (الحالة الحالية: ${existing.status})")
            }
        }
        val dateStr = dto.date.ifBlank { today() }
        val reqFxBd = MoneyMath.resolveExchangeRateDecimal(dto.exchangeRate, dto.exchangeRateDecimal)
        val (curr, fxRateBd) = resolveCurrencyAndRateBd(dto.currencyId, reqFxBd)
        val no = if (dto.id > 0) {
            dao.getSalesReturnById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("sales_return", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("sales_return", 101)
        }
        val dec = curr.decimalPlaces.coerceIn(0, 6)
        val cust = dao.getCustomerById(dto.customerId)
        val partnerIsExempt = cust?.isTaxExempt == true
        val refSale = if (dto.saleId > 0) dao.getSalesInvoiceById(dto.saleId) else null
        val origItems = if (refSale != null) dao.getSalesInvoiceItems(refSale.id) else emptyList()

        val reqRateBd = MoneyMath.resolveOptionalDtoDecimal(dto.taxRate, dto.taxRateDecimal)
        val hasExplicitHeaderTax = dto.taxConfigId != null || !dto.taxCode.isNullOrBlank() ||
            reqRateBd != null || dto.isTaxInclusive != null || dto.isTaxExempt != null
        val headerProfile = if (hasExplicitHeaderTax || refSale == null || partnerIsExempt) {
            taxEngine.resolveHeaderProfile(
                documentDate = dateStr,
                requestedTaxConfigId = dto.taxConfigId ?: refSale?.taxConfigId,
                requestedTaxCode = dto.taxCode ?: refSale?.taxCode,
                requestedRate = (reqRateBd ?: refSale?.taxRate)?.toDouble(),
                requestedRateBd = reqRateBd ?: refSale?.taxRate,
                requestedInclusive = dto.isTaxInclusive ?: refSale?.isTaxInclusive,
                requestedExempt = dto.isTaxExempt ?: refSale?.isTaxExempt,
                partnerIsTaxExempt = partnerIsExempt
            )
        } else {
            ResolvedTaxProfile(
                taxConfigId = refSale.taxConfigId,
                code = refSale.taxCode,
                name = refSale.taxName,
                rate = refSale.taxRate.toDouble(),
                taxType = refSale.taxType,
                calculationMode = refSale.taxCalculationMode,
                isInclusive = refSale.isTaxInclusive,
                isExempt = refSale.isTaxExempt,
                salesAccountId = taxEngine.resolveTaxAccountId(refSale.taxConfigId, true),
                purchaseAccountId = taxEngine.resolveTaxAccountId(refSale.taxConfigId, false),
                rateBd = refSale.taxRate
            )
        }

        val computedLines = mutableListOf<Triple<InvoiceItemDto, com.example.util.LineTaxResult, ResolvedTaxProfile>>()
        var sumTaxableBd = BigDecimal.ZERO
        var sumTaxBd = BigDecimal.ZERO
        var sumNetBd = BigDecimal.ZERO

        for (it in dto.items) {
            val prod = dao.getProductById(it.productId) ?: throw IllegalStateException("الصنف غير موجود")
            val rawQtyBd = MoneyMath.resolveDtoDecimal(it.quantity, it.quantityDecimal)
            val validatedQtyBd = InventoryMath.requirePositivePrecision(rawQtyBd, prod.unitPrecision, "كمية المرتجع (${prod.name})")
            val priceBd = MoneyMath.resolveDtoDecimal(it.price, it.priceDecimal)
            val origItem = origItems.firstOrNull { o ->
                o.productId == it.productId && (it.productStockId == 0 || o.productStockId == it.productStockId)
            } ?: origItems.firstOrNull { o -> o.productId == it.productId }

            val itemRateBd = MoneyMath.resolveOptionalDtoDecimal(it.taxRate, it.taxRateDecimal)
            val useProportionalFromOrig = !partnerIsExempt && !headerProfile.isExempt && !prod.isTaxExempt &&
                it.isTaxExempt != true && it.taxConfigId == null && itemRateBd == null && it.isTaxInclusive == null &&
                origItem != null

            val (lineRes, lp) = if (useProportionalFromOrig && origItem != null) {
                val origTaxableBd = if (origItem.taxableAmount > BigDecimal.ZERO || origItem.isTaxInclusive) {
                    origItem.taxableAmount
                } else {
                    origItem.quantity.multiply(origItem.price).subtract(origItem.discount)
                }
                val res = TaxMath.computeProportionalReturnLine(
                    returnQuantity = validatedQtyBd,
                    returnUnitPrice = priceBd,
                    originalQuantity = origItem.quantity,
                    originalTaxableAmount = origTaxableBd,
                    originalTaxAmount = origItem.taxAmount,
                    originalTaxRate = origItem.taxRate,
                    isInclusive = origItem.isTaxInclusive,
                    isExempt = origItem.isTaxExempt,
                    taxType = origItem.taxType,
                    decimals = dec
                ).copy(
                    taxConfigId = origItem.taxConfigId,
                    taxCode = origItem.taxCode,
                    taxName = headerProfile.name
                )
                val prof = ResolvedTaxProfile(
                    taxConfigId = origItem.taxConfigId,
                    code = origItem.taxCode,
                    name = headerProfile.name,
                    rate = res.effectiveRate,
                    taxType = origItem.taxType,
                    calculationMode = if (origItem.isTaxInclusive) "INCLUSIVE" else "EXCLUSIVE",
                    isInclusive = origItem.isTaxInclusive,
                    isExempt = origItem.isTaxExempt,
                    salesAccountId = taxEngine.resolveTaxAccountId(origItem.taxConfigId, true),
                    purchaseAccountId = taxEngine.resolveTaxAccountId(origItem.taxConfigId, false),
                    rateBd = res.effectiveRateBd
                )
                res to prof
            } else {
                val (agg, profs) = taxEngine.computeInvoiceLinesTax(
                    documentDate = dateStr,
                    headerProfile = headerProfile,
                    partnerIsTaxExempt = partnerIsExempt,
                    items = listOf(it.copy(quantity = validatedQtyBd.toDouble(), quantityDecimal = fmtDec(validatedQtyBd, 0), discount = 0.0, discountDecimal = "0")),
                    decimals = dec
                )
                agg.lines.first() to profs.first()
            }

            sumTaxableBd = sumTaxableBd.add(lineRes.taxableAmountBd)
            sumTaxBd = sumTaxBd.add(lineRes.taxAmountBd)
            sumNetBd = sumNetBd.add(lineRes.netAmountBd)
            computedLines.add(Triple(it.copy(quantity = validatedQtyBd.toDouble(), quantityDecimal = fmtDec(validatedQtyBd, 0)), lineRes, lp))
        }

        val sumTaxable = MoneyMath.round(sumTaxableBd, dec)
        val sumTax = MoneyMath.round(sumTaxBd, dec)
        val sumNet = MoneyMath.round(sumNetBd, dec)
        val baseNet = MoneyMath.toBase(sumNet, fxRateBd)
        val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
        val whBranchById = dao.getWarehouses().associate { it.id to it.branchId }
        val refSaleNotNull = refSale ?: throw IllegalStateException("فاتورة المبيعات المرجعية غير موجودة")
        val saleWhBranchId = whBranchById[refSaleNotNull.warehouseId]
        val whBranchId = BranchResolver.resolveRequiredBranchId(
            dto.branchId,
            whBranchById[dto.warehouseId],
            refSaleNotNull.branchId,
            saleWhBranchId
        )
        val id = db.withTransaction {
            val entity = SalesReturnEntity(
                id = dto.id,
                invoiceNo = no,
                date = dateStr,
                saleId = dto.saleId,
                customerId = dto.customerId,
                warehouseId = dto.warehouseId,
                branchId = whBranchId,
                currencyId = curr.id,
                exchangeRate = fxRateBd,
                paymentType = dto.paymentType,
                status = "draft",
                totalAmount = sumTaxable,
                taxConfigId = headerProfile.taxConfigId,
                taxCode = headerProfile.code,
                taxName = headerProfile.name,
                taxRate = headerProfile.rateBd,
                taxType = headerProfile.taxType,
                taxCalculationMode = headerProfile.calculationMode,
                isTaxInclusive = headerProfile.isInclusive,
                isTaxExempt = headerProfile.isExempt,
                taxableAmount = sumTaxable,
                taxAmount = sumTax,
                netAmount = sumNet,
                baseNetAmount = baseNet,
                financialPeriodId = periodId,
                note = dto.note
            )
            val savedId = if (dto.id > 0) {
                dao.updateSalesReturn(entity)
                dao.deleteSalesReturnItems(dto.id)
                dto.id
            } else {
                dao.insertSalesReturn(entity).toInt()
            }
            for ((it, lineRes, lp) in computedLines) {
                val prod = dao.getProductById(it.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val qtyBd = MoneyMath.resolveDtoDecimal(it.quantity, it.quantityDecimal)
                val factorRaw = MoneyMath.resolveDtoDecimal(it.factor, it.factorDecimal)
                val factorBd = if (factorRaw > BigDecimal.ZERO) factorRaw else BigDecimal.ONE
                val priceBd = MoneyMath.resolveDtoDecimal(it.price, it.priceDecimal)
                dao.insertSalesReturnItem(
                    SalesReturnItemEntity(
                        salesReturnId = savedId,
                        productId = it.productId,
                        productStockId = it.productStockId,
                        productName = it.productName.ifBlank { prod.name },
                        unitName = it.unitName.ifBlank { "حبة" },
                        factor = factorBd,
                        quantity = qtyBd,
                        price = priceBd,
                        total = lineRes.taxableAmountBd,
                        taxConfigId = lp.taxConfigId,
                        taxCode = lp.code,
                        taxRate = lineRes.effectiveRateBd,
                        taxType = lineRes.taxType,
                        isTaxInclusive = lineRes.isInclusive,
                        isTaxExempt = lineRes.isExempt,
                        taxableAmount = lineRes.taxableAmountBd,
                        taxAmount = lineRes.taxAmountBd,
                        batchId = it.batchId,
                        batchNo = it.batchNo,
                        expiryDate = it.expiryDate
                    )
                )
            }
            audit("SalesReturn", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ مردود مبيعات رقم $no")
            savedId
        }
        return getSalesReturnDto(id)
    }

    suspend fun getSalesReturnDto(id: Int): SalesReturnDto {
        val sr = dao.getSalesReturnById(id) ?: throw IllegalStateException("مردود المبيعات غير موجود")
        val cust = dao.getCustomerById(sr.customerId)
        val refInv = dao.getSalesInvoiceById(sr.saleId)
        val curr = dao.getCurrencies().firstOrNull { it.id == sr.currencyId }
        val dec = (curr?.decimalPlaces ?: 2).coerceIn(0, 6)
        val items = dao.getSalesReturnItems(sr.id).map {
            InvoiceItemDto(
                id = it.id,
                productStockId = it.productStockId,
                productId = it.productId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor.toDouble(),
                quantity = it.quantity.toDouble(),
                price = it.price.toDouble(),
                taxConfigId = it.taxConfigId,
                taxCode = it.taxCode,
                taxRate = it.taxRate.toDouble(),
                taxType = it.taxType,
                isTaxInclusive = it.isTaxInclusive,
                isTaxExempt = it.isTaxExempt,
                taxableAmount = it.taxableAmount.toDouble(),
                taxAmount = it.taxAmount.toDouble(),
                batchId = it.batchId,
                batchNo = it.batchNo,
                expiryDate = it.expiryDate,
                factorDecimal = fmtDec(it.factor, 0),
                quantityDecimal = fmtDec(it.quantity, 0),
                priceDecimal = fmtDec(it.price, dec),
                taxRateDecimal = fmtDec(it.taxRate, 0),
                taxableAmountDecimal = fmtDec(it.taxableAmount, dec),
                taxAmountDecimal = fmtDec(it.taxAmount, dec)
            )
        }
        val baseNet = if (sr.baseNetAmount > BigDecimal.ZERO) sr.baseNetAmount else MoneyMath.toBase(sr.netAmount, sr.exchangeRate)
        val effectiveTaxable = if (sr.taxableAmount > BigDecimal.ZERO) sr.taxableAmount else sr.totalAmount
        return SalesReturnDto(
            id = sr.id,
            invoiceNo = sr.invoiceNo,
            date = sr.date,
            saleId = sr.saleId,
            referenceInvoiceNo = refInv?.no ?: 0,
            customerId = sr.customerId,
            customerName = cust?.name ?: "",
            warehouseId = sr.warehouseId,
            currencyId = sr.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = sr.exchangeRate.toDouble(),
            paymentType = sr.paymentType,
            status = sr.status,
            totalAmount = sr.totalAmount.toDouble(),
            taxConfigId = sr.taxConfigId,
            taxCode = sr.taxCode,
            taxName = sr.taxName,
            taxRate = sr.taxRate.toDouble(),
            taxType = sr.taxType,
            taxCalculationMode = sr.taxCalculationMode,
            isTaxInclusive = sr.isTaxInclusive,
            isTaxExempt = sr.isTaxExempt,
            taxableAmount = effectiveTaxable.toDouble(),
            taxAmount = sr.taxAmount.toDouble(),
            netAmount = sr.netAmount.toDouble(),
            baseNetAmount = baseNet.toDouble(),
            financialPeriodId = sr.financialPeriodId,
            note = sr.note,
            items = items,
            branchId = sr.branchId,
            exchangeRateDecimal = fmtDec(sr.exchangeRate, 0),
            totalAmountDecimal = fmtDec(sr.totalAmount, dec),
            taxAmountDecimal = fmtDec(sr.taxAmount, dec),
            netAmountDecimal = fmtDec(sr.netAmount, dec),
            baseNetAmountDecimal = fmtDec(baseNet, 2),
            taxRateDecimal = fmtDec(sr.taxRate, 0),
            taxableAmountDecimal = fmtDec(effectiveTaxable, dec)
        )
    }

    suspend fun postSalesReturn(id: Int): SalesReturnDto {
        db.withTransaction {
            val sr = dao.getSalesReturnById(id) ?: throw IllegalStateException("مردود المبيعات غير موجود")
            if (sr.status != "draft") {
                if (sr.status == "posted") throw IllegalStateException("المردود مرحل مسبقاً")
                throw IllegalStateException("لا يمكن ترحيل مردود المبيعات إلا من حالة المسودة (الحالة الحالية: ${sr.status})")
            }
            val wh = inventory.requireActiveWarehouse(sr.warehouseId)
            val refSale = dao.getSalesInvoiceById(sr.saleId)
                ?: throw IllegalStateException("فاتورة المبيعات المرجعية غير موجودة")
            val saleWhBranchId = dao.getWarehouses().firstOrNull { it.id == refSale.warehouseId }?.branchId
            val effBranchId = BranchResolver.resolveRequiredBranchId(
                sr.branchId,
                wh.branchId,
                refSale.branchId,
                saleWhBranchId
            )
            val period = requireOpenPeriod(sr.date)
            val (curr, fxRateBd) = resolveCurrencyAndRateBd(sr.currencyId, sr.exchangeRate)
            val isForeign = !curr.isDefault

            val origSaleMovements = dao.getStockMovementsByReference("INVOICE_SALES", sr.saleId)
                .filter { it.movementType == "SALE_OUT" }

            val items = dao.getSalesReturnItems(sr.id)
            var totalReturnedCostBd = BigDecimal.ZERO
            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val baseQty = MoneyMath.round(item.quantity.multiply(item.factor), 6)
                val stock = inventory.ensureStockWithUnits(item.productId, sr.warehouseId)
                val units = dao.getProductUnitsByStock(stock.id)

                val origMove = origSaleMovements.firstOrNull { it.productId == item.productId && (item.batchId == null || it.batchId == item.batchId) }
                    ?: origSaleMovements.firstOrNull { it.productId == item.productId }
                val currentWac = inventory.effectiveAvgCostBd(stock, units)
                val returnUnitCost = origMove?.unitCostBase?.takeIf { it > BigDecimal("0.000001") } ?: currentWac
                val lineCost = InventoryMath.computeLineValue(baseQty, returnUnitCost)
                totalReturnedCostBd = totalReturnedCostBd.add(lineCost)

                var batchId = item.batchId ?: origMove?.batchId
                var batchNo = item.batchNo ?: origMove?.batchNo
                if (batchId != null) {
                    inventory.restoreToBatch(batchId, baseQty)
                } else if (prod.trackBatch || prod.trackExpiry || !batchNo.isNullOrBlank() || !item.expiryDate.isNullOrBlank()) {
                    val (bId, bNo) = inventory.receiveIntoBatch(
                        product = prod,
                        warehouseId = sr.warehouseId,
                        batchNoRaw = batchNo ?: "SR-${sr.invoiceNo}",
                        mfgDate = null,
                        expiryDate = item.expiryDate,
                        qtyBase = baseQty,
                        unitCostBase = returnUnitCost,
                        sourceType = "SALES_RETURN",
                        sourceId = sr.id
                    )
                    batchId = bId
                    batchNo = bNo
                }

                val beforeQty = stock.quantity
                val afterQty = MoneyMath.round(beforeQty.add(baseQty), 6)
                val newWac = InventoryMath.computeWac(beforeQty, currentWac, baseQty, returnUnitCost)
                dao.updateProductStock(stock.copy(quantity = afterQty, avgCostBase = newWac, updatedAt = nowTimestamp()))
                inventory.syncBaseCostToUnits(stock.id, newWac)

                dao.insertStockMovement(
                    StockMovementEntity(
                        productId = item.productId,
                        warehouseId = sr.warehouseId,
                        date = sr.date,
                        movementType = "SALES_RETURN_IN",
                        referenceType = "SALES_RETURN",
                        referenceId = sr.id,
                        quantityBaseIn = baseQty,
                        beforeQtyBase = beforeQty,
                        afterQtyBase = afterQty,
                        unitCostBase = returnUnitCost,
                        totalCost = lineCost,
                        unitName = item.unitName,
                        factor = item.factor,
                        batchId = batchId,
                        batchNo = batchNo,
                        createdBy = "النظام",
                        createdAt = nowTimestamp(),
                        note = "ترحيل مردود مبيعات #${sr.invoiceNo}"
                    )
                )
            }
            val taxableForeign = if (sr.taxableAmount > BigDecimal.ZERO || sr.isTaxInclusive) {
                sr.taxableAmount.max(BigDecimal.ZERO)
            } else {
                sr.totalAmount.max(BigDecimal.ZERO)
            }
            val baseNet = MoneyMath.toBase(sr.netAmount, fxRateBd)
            val baseTax = MoneyMath.toBase(sr.taxAmount, fxRateBd)
            var baseTotal = MoneyMath.toBase(taxableForeign, fxRateBd)
            val diff = baseNet.subtract(baseTotal.add(baseTax))
            if (!MoneyMath.isZero2(diff)) {
                baseTotal = MoneyMath.round2(baseTotal.add(diff))
            }

            if (sr.paymentType == "credit") {
                dao.getCustomerById(sr.customerId)?.let { c ->
                    dao.updateCustomer(c.copy(currentBalance = MoneyMath.round2(c.currentBalance.subtract(baseNet))))
                }
            }
            val creditKey = when (sr.paymentType) {
                "cash" -> "CASH"
                "transfer" -> "BANK"
                else -> "AR"
            }
            val creditAcc = dao.getAccountBySystemKey(creditKey)!!
            val srAcc = dao.getAccountBySystemKey("SALES_RETURN")!!
            val fallbackTaxOutAcc = dao.getAccountBySystemKey("TAX_OUTPUT")!!
            val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
            val cogsAcc = dao.getAccountBySystemKey("COGS")!!
            val accountsById = dao.getAccounts().associateBy { it.id }

            val totalReturnedCost = MoneyMath.round2(totalReturnedCostBd)
            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = nextSeq("journal_entry"),
                    date = sr.date,
                    description = "ترحيل مردود مبيعات #${sr.invoiceNo}",
                    sourceType = "SALES_RETURN",
                    sourceId = sr.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = curr.id,
                    exchangeRate = fxRateBd,
                    branchId = effBranchId,
                    createdBy = "النظام",
                    postedAt = nowTimestamp()
                )
            ).toInt()
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = srAcc.id, accountCode = srAcc.code, accountName = srAcc.name,
                    debit = baseTotal, credit = BigDecimal.ZERO,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = if (isForeign) taxableForeign else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                    invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "مردود مبيعات"
                )
            )
            if (MoneyMath.isPositive(baseTax)) {
                val itemTaxByAccBd = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (items.any { it.taxAmount > BigDecimal.ZERO }) {
                    for (it in items) {
                        if (!MoneyMath.isPositive(it.taxAmount, 6)) continue
                        val accId = taxEngine.resolveTaxAccountId(it.taxConfigId ?: sr.taxConfigId, true) ?: fallbackTaxOutAcc.id
                        val cur = itemTaxByAccBd[accId] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
                        itemTaxByAccBd[accId] = cur.first.add(it.taxAmount.multiply(fxRateBd)) to cur.second.add(it.taxAmount)
                    }
                }
                val itemTaxByAcc = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (itemTaxByAccBd.isEmpty()) {
                    val accId = taxEngine.resolveTaxAccountId(sr.taxConfigId, true) ?: fallbackTaxOutAcc.id
                    itemTaxByAcc[accId] = baseTax to sr.taxAmount
                } else {
                    var groupedSumBd = BigDecimal.ZERO
                    for ((accId, raw) in itemTaxByAccBd) {
                        val b = MoneyMath.round2(raw.first)
                        groupedSumBd = groupedSumBd.add(b)
                        itemTaxByAcc[accId] = b to MoneyMath.round(raw.second, curr.decimalPlaces.coerceIn(0, 6))
                    }
                    val taxDiff = baseTax.subtract(groupedSumBd)
                    if (!MoneyMath.isZero2(taxDiff)) {
                        val firstKey = itemTaxByAcc.keys.first()
                        val firstVal = itemTaxByAcc[firstKey]!!
                        itemTaxByAcc[firstKey] = MoneyMath.round2(firstVal.first.add(taxDiff)) to firstVal.second
                    }
                }
                for ((accId, amounts) in itemTaxByAcc) {
                    if (!MoneyMath.isPositive(amounts.first)) continue
                    val acc = accountsById[accId] ?: fallbackTaxOutAcc
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = amounts.first, credit = BigDecimal.ZERO,
                            currencyId = curr.id, exchangeRate = fxRateBd,
                            foreignDebit = if (isForeign) amounts.second else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                            invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "عكس ضريبة المخرجات (${sr.taxName.ifBlank { acc.name }})"
                        )
                    )
                }
            }
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = creditAcc.id, accountCode = creditAcc.code, accountName = creditAcc.name,
                    debit = BigDecimal.ZERO, credit = baseNet,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) sr.netAmount else BigDecimal.ZERO,
                    customerId = sr.customerId, invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "تسوية مردود مبيعات"
                )
            )
            if (MoneyMath.isPositive(totalReturnedCost)) {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name,
                        debit = totalReturnedCost, credit = BigDecimal.ZERO, invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "إرجاع بضاعة للمخزون (مردود مبيعات #${sr.invoiceNo})"
                    )
                )
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = cogsAcc.id, accountCode = cogsAcc.code, accountName = cogsAcc.name,
                        debit = BigDecimal.ZERO, credit = totalReturnedCost, invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "عكس تكلفة البضاعة المباعة"
                    )
                )
            }

            dao.updateSalesReturn(sr.copy(status = "posted", branchId = effBranchId, currencyId = curr.id, exchangeRate = fxRateBd, baseNetAmount = baseNet, financialPeriodId = period.id))
            audit("SalesReturn", "POST", "ترحيل مردود مبيعات #${sr.invoiceNo}")
        }
        return getSalesReturnDto(id)
    }

    suspend fun savePurchaseInvoice(dto: PurchaseInvoiceDto): PurchaseInvoiceDto {
        if (dto.id > 0) {
            val existing = dao.getPurchaseInvoiceById(dto.id)
            if (existing?.status == "posted" || existing?.status == "reversed") {
                throw IllegalStateException("لا يمكن تعديل فاتورة مشتريات مرحلة")
            }
        }
        val dateStr = dto.date.ifBlank { today() }
        val reqFxBd = MoneyMath.resolveExchangeRateDecimal(dto.exchangeRate, dto.exchangeRateDecimal)
        val (curr, fxRateBd) = resolveCurrencyAndRateBd(dto.currencyId, reqFxBd)
        val no = if (dto.id > 0) {
            dao.getPurchaseInvoiceById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_invoice", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_invoice", 101)
        }
        val sup = dao.getSupplierById(dto.supplierId)
        val partnerIsExempt = sup?.isTaxExempt == true
        val reqRateBd = MoneyMath.resolveOptionalDtoDecimal(dto.taxRate, dto.taxRateDecimal)
        val headerProfile = taxEngine.resolveHeaderProfile(
            documentDate = dateStr,
            requestedTaxConfigId = dto.taxConfigId,
            requestedTaxCode = dto.taxCode,
            requestedRate = reqRateBd?.toDouble(),
            requestedRateBd = reqRateBd,
            requestedInclusive = dto.isTaxInclusive,
            requestedExempt = dto.isTaxExempt,
            partnerIsTaxExempt = partnerIsExempt
        )
        val decimals = curr.decimalPlaces.coerceIn(0, 6)
        val validatedItems = dto.items.map { item ->
            val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
            val rawQtyBd = MoneyMath.resolveDtoDecimal(item.quantity, item.quantityDecimal)
            val validatedQtyBd = InventoryMath.requirePositivePrecision(rawQtyBd, prod.unitPrecision, "كمية الشراء (${prod.name})")
            item.copy(quantity = validatedQtyBd.toDouble(), quantityDecimal = fmtDec(validatedQtyBd, 0))
        }
        val (taxAgg, lineProfiles) = taxEngine.computeInvoiceLinesTax(
            documentDate = dateStr,
            headerProfile = headerProfile,
            partnerIsTaxExempt = partnerIsExempt,
            items = validatedItems,
            decimals = decimals
        )
        val baseNet = MoneyMath.toBase(taxAgg.netAmountBd, fxRateBd)
        val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
        val whBranchId = BranchResolver.resolveRequiredBranchId(
            dao.getWarehouses().firstOrNull { it.id == dto.warehouseId }?.branchId,
            dto.branchId
        )

        val existingDraftPurch = if (dto.id > 0) dao.getPurchaseInvoiceById(dto.id) else null
        val requestedPaidPurch = MoneyMath.bdOrNull(dto.paidAmountDecimal)
            ?: if (dto.paidAmount > 0.0) MoneyMath.bdExact(dto.paidAmount) else (existingDraftPurch?.paidAmount ?: BigDecimal.ZERO)
        val preservedPaidPurch = MoneyMath.round(
            requestedPaidPurch.max(BigDecimal.ZERO).min(taxAgg.netAmountBd),
            decimals
        )

        val id = db.withTransaction {
            val entity = InvoicePurchaseEntity(
                id = dto.id,
                invoiceNo = no,
                date = dateStr,
                dueDate = if (dto.paymentType.equals("credit", ignoreCase = true)) {
                    dto.dueDate?.trim()?.takeIf { it.isNotEmpty() } ?: dateStr
                } else {
                    null
                },
                supplierId = dto.supplierId,
                warehouseId = dto.warehouseId,
                currencyId = curr.id,
                exchangeRate = fxRateBd,
                branchId = whBranchId,
                paymentType = dto.paymentType,
                status = "draft",
                totalAmount = taxAgg.totalAmountBd,
                discountTotal = taxAgg.discountTotalBd,
                taxConfigId = headerProfile.taxConfigId,
                taxCode = headerProfile.code,
                taxName = headerProfile.name,
                taxRate = headerProfile.rateBd,
                taxType = headerProfile.taxType,
                taxCalculationMode = headerProfile.calculationMode,
                isTaxInclusive = headerProfile.isInclusive,
                isTaxExempt = headerProfile.isExempt,
                taxableAmount = taxAgg.taxableAmountBd,
                taxAmount = taxAgg.taxAmountBd,
                netAmount = taxAgg.netAmountBd,
                baseNetAmount = baseNet,
                paidAmount = preservedPaidPurch,
                financialPeriodId = periodId,
                note = dto.note
            )
            val savedId = if (dto.id > 0) {
                dao.updatePurchaseInvoice(entity)
                dao.deletePurchaseInvoiceItems(dto.id)
                dto.id
            } else {
                dao.insertPurchaseInvoice(entity).toInt()
            }
            validatedItems.forEachIndexed { idx, it ->
                val prod = dao.getProductById(it.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val qtyBd = MoneyMath.resolveDtoDecimal(it.quantity, it.quantityDecimal)
                val rawFactorBd = MoneyMath.resolveDtoDecimal(it.factor, it.factorDecimal)
                val factorBd = if (rawFactorBd > BigDecimal.ZERO) rawFactorBd else BigDecimal.ONE
                val priceBd = MoneyMath.resolveDtoDecimal(it.price, it.priceDecimal)
                val discBd = MoneyMath.resolveDtoDecimal(it.discount, it.discountDecimal)
                val lineRes = taxAgg.lines[idx]
                val lp = lineProfiles[idx]
                dao.insertPurchaseInvoiceItem(
                    InvoicePurchaseItemEntity(
                        invoiceId = savedId,
                        productId = it.productId,
                        productUnitId = it.productUnitId,
                        productName = it.productName.ifBlank { prod.name },
                        unitName = it.unitName.ifBlank { "حبة" },
                        factor = factorBd,
                        quantity = qtyBd,
                        price = priceBd,
                        discount = discBd,
                        total = lineRes.taxableAmountBd,
                        taxConfigId = lp.taxConfigId,
                        taxCode = lp.code,
                        taxRate = lineRes.effectiveRateBd,
                        taxType = lineRes.taxType,
                        isTaxInclusive = lineRes.isInclusive,
                        isTaxExempt = lineRes.isExempt,
                        taxableAmount = lineRes.taxableAmountBd,
                        taxAmount = lineRes.taxAmountBd,
                        batchNo = it.batchNo,
                        manufacturingDate = it.manufacturingDate,
                        expiryDate = it.expiryDate
                    )
                )
            }
            audit("InvoicePurchase", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ فاتورة مشتريات #$no")
            savedId
        }
        return getPurchaseInvoiceDto(id)
    }

    suspend fun getPurchaseInvoiceDto(id: Int): PurchaseInvoiceDto {
        val inv = dao.getPurchaseInvoiceById(id) ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
        val sup = dao.getSupplierById(inv.supplierId)
        val curr = dao.getCurrencies().firstOrNull { it.id == inv.currencyId }
        val dec = (curr?.decimalPlaces ?: 2).coerceIn(0, 6)
        val items = dao.getPurchaseInvoiceItems(inv.id).map {
            InvoiceItemDto(
                id = it.id,
                productId = it.productId,
                productUnitId = it.productUnitId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor.toDouble(),
                quantity = it.quantity.toDouble(),
                price = it.price.toDouble(),
                discount = it.discount.toDouble(),
                taxConfigId = it.taxConfigId,
                taxCode = it.taxCode,
                taxRate = it.taxRate.toDouble(),
                taxType = it.taxType,
                isTaxInclusive = it.isTaxInclusive,
                isTaxExempt = it.isTaxExempt,
                taxableAmount = it.taxableAmount.toDouble(),
                taxAmount = it.taxAmount.toDouble(),
                batchNo = it.batchNo,
                manufacturingDate = it.manufacturingDate,
                expiryDate = it.expiryDate,
                factorDecimal = fmtDec(it.factor, 0),
                quantityDecimal = fmtDec(it.quantity, 0),
                priceDecimal = fmtDec(it.price, dec),
                discountDecimal = fmtDec(it.discount, dec),
                taxRateDecimal = fmtDec(it.taxRate, 0),
                taxableAmountDecimal = fmtDec(it.taxableAmount, dec),
                taxAmountDecimal = fmtDec(it.taxAmount, dec)
            )
        }
        val baseNet = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount else MoneyMath.toBase(inv.netAmount, inv.exchangeRate)
        val retCreditBd = InvoiceBalanceHelper.postedPurchaseReturnCreditForInvoice(inv, dao)
        val bal = InvoiceBalanceHelper.computeInvoiceBalance(
            status = inv.status,
            paymentType = inv.paymentType,
            netAmount = inv.netAmount,
            paidAmount = inv.paidAmount,
            postedReturnCredit = retCreditBd,
            scale = dec
        )
        val remaining = bal.outstanding
        val creditBalanceBd = bal.creditBalance
        val effectiveTaxable = if (inv.taxableAmount > BigDecimal.ZERO) inv.taxableAmount else inv.netAmount.subtract(inv.taxAmount).max(BigDecimal.ZERO)
        return PurchaseInvoiceDto(
            id = inv.id,
            invoiceNo = inv.invoiceNo,
            date = inv.date,
            dueDate = if (inv.paymentType.equals("credit", ignoreCase = true)) {
                inv.dueDate ?: inv.date
            } else {
                inv.date
            },
            supplierId = inv.supplierId,
            supplierName = sup?.name ?: "",
            warehouseId = inv.warehouseId,
            currencyId = inv.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = inv.exchangeRate.toDouble(),
            paymentType = inv.paymentType,
            status = inv.status,
            totalAmount = inv.totalAmount.toDouble(),
            discountTotal = inv.discountTotal.toDouble(),
            taxConfigId = inv.taxConfigId,
            taxCode = inv.taxCode,
            taxName = inv.taxName,
            taxRate = inv.taxRate.toDouble(),
            taxType = inv.taxType,
            taxCalculationMode = inv.taxCalculationMode,
            isTaxInclusive = inv.isTaxInclusive,
            isTaxExempt = inv.isTaxExempt,
            taxableAmount = effectiveTaxable.toDouble(),
            taxAmount = inv.taxAmount.toDouble(),
            netAmount = inv.netAmount.toDouble(),
            baseNetAmount = baseNet.toDouble(),
            paidAmount = inv.paidAmount.toDouble(),
            remainingAmount = remaining.toDouble(),
            financialPeriodId = inv.financialPeriodId,
            note = inv.note,
            items = items,
            branchId = inv.branchId,
            exchangeRateDecimal = fmtDec(inv.exchangeRate, 0),
            totalAmountDecimal = fmtDec(inv.totalAmount, dec),
            discountTotalDecimal = fmtDec(inv.discountTotal, dec),
            taxAmountDecimal = fmtDec(inv.taxAmount, dec),
            netAmountDecimal = fmtDec(inv.netAmount, dec),
            baseNetAmountDecimal = fmtDec(baseNet, 2),
            paidAmountDecimal = fmtDec(inv.paidAmount, dec),
            remainingAmountDecimal = fmtDec(remaining, dec),
            creditBalance = creditBalanceBd.toDouble(),
            creditBalanceDecimal = fmtDec(creditBalanceBd, dec),
            taxRateDecimal = fmtDec(inv.taxRate, 0),
            taxableAmountDecimal = fmtDec(effectiveTaxable, dec)
        )
    }

    suspend fun postPurchaseInvoice(invoiceId: Int): PurchaseInvoiceDto {
        db.withTransaction {
            val inv = dao.getPurchaseInvoiceById(invoiceId) ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
            if (inv.status == "posted") throw IllegalStateException("الفاتورة مرحلة مسبقاً")
            val wh = inventory.requireActiveWarehouse(inv.warehouseId)
            val effBranchId = BranchResolver.resolveRequiredBranchId(inv.branchId, wh.branchId)
            val items = dao.getPurchaseInvoiceItems(inv.id)
            if (items.isEmpty()) throw IllegalStateException("لا يمكن ترحيل فاتورة بدون أصناف")
            val period = requireOpenPeriod(inv.date)
            val (curr, fxRateBd) = resolveCurrencyAndRateBd(inv.currencyId, inv.exchangeRate)
            val isForeign = !curr.isDefault

            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val validatedQtyBd = InventoryMath.requirePositivePrecision(item.quantity, prod.unitPrecision, "كمية الشراء (${prod.name})")
                val baseQty = MoneyMath.round(validatedQtyBd.multiply(item.factor), 6)
                val stock = inventory.ensureStockWithUnits(item.productId, inv.warehouseId)
                val units = dao.getProductUnitsByStock(stock.id)

                val beforeQty = stock.quantity
                val currentWac = inventory.effectiveAvgCostBd(stock, units)
                val lineCostForeign = if (item.taxableAmount > BigDecimal.ZERO || item.isTaxInclusive) item.taxableAmount else item.total
                val lineNetBase = MoneyMath.toBase(lineCostForeign, fxRateBd)
                val incomingUnitCostBase = if (baseQty > BigDecimal.ZERO) lineNetBase.divide(baseQty, 6, RoundingMode.HALF_UP) else BigDecimal.ZERO
                val newWac = InventoryMath.computeWac(beforeQty, currentWac, baseQty, incomingUnitCostBase)
                val afterQty = MoneyMath.round(beforeQty.add(baseQty), 6)

                dao.updateProductStock(
                    stock.copy(
                        quantity = afterQty,
                        avgCostBase = newWac,
                        updatedAt = nowTimestamp()
                    )
                )
                inventory.syncBaseCostToUnits(stock.id, newWac)

                val (batchId, batchNo) = inventory.receiveIntoBatch(
                    product = prod,
                    warehouseId = inv.warehouseId,
                    batchNoRaw = item.batchNo,
                    mfgDate = item.manufacturingDate,
                    expiryDate = item.expiryDate,
                    qtyBase = baseQty,
                    unitCostBase = incomingUnitCostBase,
                    sourceType = "INVOICE_PURCHASE",
                    sourceId = inv.id
                )

                dao.insertStockMovement(
                    StockMovementEntity(
                        productId = item.productId,
                        warehouseId = inv.warehouseId,
                        date = inv.date,
                        movementType = "PURCHASE_IN",
                        referenceType = "INVOICE_PURCHASE",
                        referenceId = inv.id,
                        quantityBaseIn = baseQty,
                        beforeQtyBase = beforeQty,
                        afterQtyBase = afterQty,
                        unitCostBase = incomingUnitCostBase,
                        totalCost = lineNetBase,
                        unitName = item.unitName,
                        factor = item.factor,
                        batchId = batchId,
                        batchNo = batchNo,
                        createdBy = "النظام",
                        createdAt = nowTimestamp(),
                        note = "ترحيل فاتورة مشتريات #${inv.invoiceNo}"
                    )
                )
            }

            val subtotalForeign = if (inv.taxableAmount > BigDecimal.ZERO || inv.isTaxInclusive) {
                inv.taxableAmount.max(BigDecimal.ZERO)
            } else {
                inv.totalAmount.subtract(inv.discountTotal).max(BigDecimal.ZERO)
            }
            val baseNet = MoneyMath.toBase(inv.netAmount, fxRateBd)
            val baseTax = MoneyMath.toBase(inv.taxAmount, fxRateBd)
            var baseInv = MoneyMath.toBase(subtotalForeign, fxRateBd)
            val diff = baseNet.subtract(baseInv.add(baseTax))
            if (!MoneyMath.isZero2(diff)) {
                baseInv = MoneyMath.round2(baseInv.add(diff))
            }

            if (inv.paymentType == "credit") {
                dao.getSupplierById(inv.supplierId)?.let { s ->
                    dao.updateSupplier(s.copy(currentBalance = MoneyMath.round2(s.currentBalance.add(baseNet))))
                }
            }

            val creditKey = when (inv.paymentType) {
                "cash" -> "CASH"
                "transfer" -> "BANK"
                else -> "AP"
            }
            val creditAcc = dao.getAccountBySystemKey(creditKey)!!
            val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
            val fallbackTaxInAcc = dao.getAccountBySystemKey("TAX_INPUT")!!
            val accountsById = dao.getAccounts().associateBy { it.id }

            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = nextSeq("journal_entry"),
                    date = inv.date,
                    description = "قيد ترحيل فاتورة مشتريات #${inv.invoiceNo}",
                    sourceType = "INVOICE_PURCHASE",
                    sourceId = inv.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = curr.id,
                    exchangeRate = fxRateBd,
                    branchId = effBranchId,
                    createdBy = "النظام",
                    postedAt = nowTimestamp()
                )
            ).toInt()
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name,
                    debit = baseInv, credit = BigDecimal.ZERO,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = if (isForeign) subtotalForeign else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                    invoiceNo = inv.invoiceNo, branchId = effBranchId, note = "توريد مخزون #${inv.invoiceNo}"
                )
            )
            if (MoneyMath.isPositive(baseTax)) {
                val itemTaxByAccBd = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (items.any { it.taxAmount > BigDecimal.ZERO }) {
                    for (it in items) {
                        if (!MoneyMath.isPositive(it.taxAmount, 6)) continue
                        val accId = taxEngine.resolveTaxAccountId(it.taxConfigId ?: inv.taxConfigId, false) ?: fallbackTaxInAcc.id
                        val cur = itemTaxByAccBd[accId] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
                        itemTaxByAccBd[accId] = cur.first.add(it.taxAmount.multiply(fxRateBd)) to cur.second.add(it.taxAmount)
                    }
                }
                val itemTaxByAcc = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (itemTaxByAccBd.isEmpty()) {
                    val accId = taxEngine.resolveTaxAccountId(inv.taxConfigId, false) ?: fallbackTaxInAcc.id
                    itemTaxByAcc[accId] = baseTax to inv.taxAmount
                } else {
                    var groupedSumBd = BigDecimal.ZERO
                    for ((accId, raw) in itemTaxByAccBd) {
                        val b = MoneyMath.round2(raw.first)
                        groupedSumBd = groupedSumBd.add(b)
                        itemTaxByAcc[accId] = b to MoneyMath.round(raw.second, curr.decimalPlaces.coerceIn(0, 6))
                    }
                    val taxDiff = baseTax.subtract(groupedSumBd)
                    if (!MoneyMath.isZero2(taxDiff)) {
                        val firstKey = itemTaxByAcc.keys.first()
                        val firstVal = itemTaxByAcc[firstKey]!!
                        itemTaxByAcc[firstKey] = MoneyMath.round2(firstVal.first.add(taxDiff)) to firstVal.second
                    }
                }
                for ((accId, amounts) in itemTaxByAcc) {
                    if (!MoneyMath.isPositive(amounts.first)) continue
                    val acc = accountsById[accId] ?: fallbackTaxInAcc
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = amounts.first, credit = BigDecimal.ZERO,
                            currencyId = curr.id, exchangeRate = fxRateBd,
                            foreignDebit = if (isForeign) amounts.second else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                            invoiceNo = inv.invoiceNo, branchId = effBranchId, note = "${inv.taxName.ifBlank { "ضريبة مدخلات" }} #${inv.invoiceNo}"
                        )
                    )
                }
            }
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = creditAcc.id, accountCode = creditAcc.code, accountName = creditAcc.name,
                    debit = BigDecimal.ZERO, credit = baseNet,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) inv.netAmount else BigDecimal.ZERO,
                    supplierId = inv.supplierId, invoiceNo = inv.invoiceNo, branchId = effBranchId, note = "مستحق فاتورة مشتريات #${inv.invoiceNo}"
                )
            )

            val existingPaid = MoneyMath.round(
                inv.paidAmount.max(BigDecimal.ZERO).min(inv.netAmount),
                curr.decimalPlaces.coerceIn(0, 6)
            )
            val paidAmt = if (inv.paymentType == "credit") existingPaid else inv.netAmount
            dao.updatePurchaseInvoice(
                inv.copy(
                    status = "posted",
                    currencyId = curr.id,
                    exchangeRate = fxRateBd,
                    baseNetAmount = baseNet,
                    paidAmount = paidAmt,
                    financialPeriodId = period.id
                )
            )
            audit("InvoicePurchase", "POST", "ترحيل فاتورة مشتريات #${inv.invoiceNo}")
        }
        return getPurchaseInvoiceDto(invoiceId)
    }

    suspend fun savePurchaseReturn(dto: PurchaseReturnDto): PurchaseReturnDto {
        if (dto.id > 0) {
            val existing = dao.getPurchaseReturnById(dto.id)
            if (existing != null && existing.status != "draft") {
                if (existing.status == "posted") {
                    throw IllegalStateException("لا يمكن تعديل مردود مشتريات مرحل")
                }
                throw IllegalStateException("لا يمكن تعديل مردود مشتريات إلا في حالة المسودة (الحالة الحالية: ${existing.status})")
            }
        }
        val dateStr = dto.date.ifBlank { today() }
        val reqFxBd = MoneyMath.resolveExchangeRateDecimal(dto.exchangeRate, dto.exchangeRateDecimal)
        val (curr, fxRateBd) = resolveCurrencyAndRateBd(dto.currencyId, reqFxBd)
        val no = if (dto.id > 0) {
            dao.getPurchaseReturnById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_return", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_return", 101)
        }
        val decimals = curr.decimalPlaces.coerceIn(0, 6)
        val sup = dao.getSupplierById(dto.supplierId)
        val partnerIsExempt = sup?.isTaxExempt == true
        val refPurchase = if (dto.purchaseId > 0) dao.getPurchaseInvoiceById(dto.purchaseId) else null
        val origItems = if (refPurchase != null) dao.getPurchaseInvoiceItems(refPurchase.id) else emptyList()

        val reqRateBd = MoneyMath.resolveOptionalDtoDecimal(dto.taxRate, dto.taxRateDecimal)
        val hasExplicitHeaderTax = dto.taxConfigId != null || !dto.taxCode.isNullOrBlank() ||
            reqRateBd != null || dto.isTaxInclusive != null || dto.isTaxExempt != null
        val headerProfile = if (hasExplicitHeaderTax || refPurchase == null || partnerIsExempt) {
            taxEngine.resolveHeaderProfile(
                documentDate = dateStr,
                requestedTaxConfigId = dto.taxConfigId ?: refPurchase?.taxConfigId,
                requestedTaxCode = dto.taxCode ?: refPurchase?.taxCode,
                requestedRate = (reqRateBd ?: refPurchase?.taxRate)?.toDouble(),
                requestedRateBd = reqRateBd ?: refPurchase?.taxRate,
                requestedInclusive = dto.isTaxInclusive ?: refPurchase?.isTaxInclusive,
                requestedExempt = dto.isTaxExempt ?: refPurchase?.isTaxExempt,
                partnerIsTaxExempt = partnerIsExempt
            )
        } else {
            ResolvedTaxProfile(
                taxConfigId = refPurchase.taxConfigId,
                code = refPurchase.taxCode,
                name = refPurchase.taxName,
                rate = refPurchase.taxRate.toDouble(),
                taxType = refPurchase.taxType,
                calculationMode = refPurchase.taxCalculationMode,
                isInclusive = refPurchase.isTaxInclusive,
                isExempt = refPurchase.isTaxExempt,
                salesAccountId = taxEngine.resolveTaxAccountId(refPurchase.taxConfigId, true),
                purchaseAccountId = taxEngine.resolveTaxAccountId(refPurchase.taxConfigId, false),
                rateBd = refPurchase.taxRate
            )
        }

        val computedLines = mutableListOf<Triple<InvoiceItemDto, com.example.util.LineTaxResult, ResolvedTaxProfile>>()
        var sumTaxableBd = BigDecimal.ZERO
        var sumTaxBd = BigDecimal.ZERO
        var sumNetBd = BigDecimal.ZERO

        for (it in dto.items) {
            val prod = dao.getProductById(it.productId) ?: throw IllegalStateException("الصنف غير موجود")
            val rawQtyBd = MoneyMath.resolveDtoDecimal(it.quantity, it.quantityDecimal)
            val validatedQtyBd = InventoryMath.requirePositivePrecision(rawQtyBd, prod.unitPrecision, "كمية مردود الشراء (${prod.name})")
            val priceBd = MoneyMath.resolveDtoDecimal(it.price, it.priceDecimal)
            val origItem = origItems.firstOrNull { o -> o.productId == it.productId }

            val itemRateBd = MoneyMath.resolveOptionalDtoDecimal(it.taxRate, it.taxRateDecimal)
            val useProportionalFromOrig = !partnerIsExempt && !headerProfile.isExempt && !prod.isTaxExempt &&
                it.isTaxExempt != true && it.taxConfigId == null && itemRateBd == null && it.isTaxInclusive == null &&
                origItem != null

            val (lineRes, lp) = if (useProportionalFromOrig && origItem != null) {
                val origTaxableBd = if (origItem.taxableAmount > BigDecimal.ZERO || origItem.isTaxInclusive) {
                    origItem.taxableAmount
                } else {
                    origItem.quantity.multiply(origItem.price).subtract(origItem.discount)
                }
                val res = TaxMath.computeProportionalReturnLine(
                    returnQuantity = validatedQtyBd,
                    returnUnitPrice = priceBd,
                    originalQuantity = origItem.quantity,
                    originalTaxableAmount = origTaxableBd,
                    originalTaxAmount = origItem.taxAmount,
                    originalTaxRate = origItem.taxRate,
                    isInclusive = origItem.isTaxInclusive,
                    isExempt = origItem.isTaxExempt,
                    taxType = origItem.taxType,
                    decimals = decimals
                ).copy(
                    taxConfigId = origItem.taxConfigId,
                    taxCode = origItem.taxCode,
                    taxName = headerProfile.name
                )
                val prof = ResolvedTaxProfile(
                    taxConfigId = origItem.taxConfigId,
                    code = origItem.taxCode,
                    name = headerProfile.name,
                    rate = res.effectiveRate,
                    taxType = origItem.taxType,
                    calculationMode = if (origItem.isTaxInclusive) "INCLUSIVE" else "EXCLUSIVE",
                    isInclusive = origItem.isTaxInclusive,
                    isExempt = origItem.isTaxExempt,
                    salesAccountId = taxEngine.resolveTaxAccountId(origItem.taxConfigId, true),
                    purchaseAccountId = taxEngine.resolveTaxAccountId(origItem.taxConfigId, false),
                    rateBd = res.effectiveRateBd
                )
                res to prof
            } else {
                val (agg, profs) = taxEngine.computeInvoiceLinesTax(
                    documentDate = dateStr,
                    headerProfile = headerProfile,
                    partnerIsTaxExempt = partnerIsExempt,
                    items = listOf(it.copy(quantity = validatedQtyBd.toDouble(), quantityDecimal = fmtDec(validatedQtyBd, 0), discount = 0.0, discountDecimal = "0")),
                    decimals = decimals
                )
                agg.lines.first() to profs.first()
            }

            sumTaxableBd = sumTaxableBd.add(lineRes.taxableAmountBd)
            sumTaxBd = sumTaxBd.add(lineRes.taxAmountBd)
            sumNetBd = sumNetBd.add(lineRes.netAmountBd)
            computedLines.add(Triple(it.copy(quantity = validatedQtyBd.toDouble(), quantityDecimal = fmtDec(validatedQtyBd, 0)), lineRes, lp))
        }

        val sumTaxable = MoneyMath.round(sumTaxableBd, decimals)
        val sumTax = MoneyMath.round(sumTaxBd, decimals)
        val sumNet = MoneyMath.round(sumNetBd, decimals)
        val baseNet = MoneyMath.toBase(sumNet, fxRateBd)
        val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
        val whBranchById = dao.getWarehouses().associate { it.id to it.branchId }
        val refPurchaseNotNull = refPurchase ?: throw IllegalStateException("فاتورة المشتريات المرجعية غير موجودة")
        val purchaseWhBranchId = whBranchById[refPurchaseNotNull.warehouseId]
        val whBranchId = BranchResolver.resolveRequiredBranchId(
            dto.branchId,
            whBranchById[dto.warehouseId],
            refPurchaseNotNull.branchId,
            purchaseWhBranchId
        )
        val id = db.withTransaction {
            val entity = PurchaseReturnEntity(
                id = dto.id,
                invoiceNo = no,
                date = dateStr,
                purchaseId = dto.purchaseId,
                supplierId = dto.supplierId,
                warehouseId = dto.warehouseId,
                branchId = whBranchId,
                currencyId = curr.id,
                exchangeRate = fxRateBd,
                paymentType = dto.paymentType,
                status = "draft",
                totalAmount = sumTaxable,
                taxConfigId = headerProfile.taxConfigId,
                taxCode = headerProfile.code,
                taxName = headerProfile.name,
                taxRate = headerProfile.rateBd,
                taxType = headerProfile.taxType,
                taxCalculationMode = headerProfile.calculationMode,
                isTaxInclusive = headerProfile.isInclusive,
                isTaxExempt = headerProfile.isExempt,
                taxableAmount = sumTaxable,
                taxAmount = sumTax,
                netAmount = sumNet,
                baseNetAmount = baseNet,
                financialPeriodId = periodId,
                note = dto.note
            )
            val savedId = if (dto.id > 0) {
                dao.updatePurchaseReturn(entity)
                dao.deletePurchaseReturnItems(dto.id)
                dto.id
            } else {
                dao.insertPurchaseReturn(entity).toInt()
            }
            for ((it, lineRes, lp) in computedLines) {
                val prod = dao.getProductById(it.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val qtyBd = MoneyMath.resolveDtoDecimal(it.quantity, it.quantityDecimal)
                val factorRaw = MoneyMath.resolveDtoDecimal(it.factor, it.factorDecimal)
                val factorBd = if (factorRaw > BigDecimal.ZERO) factorRaw else BigDecimal.ONE
                val priceBd = MoneyMath.resolveDtoDecimal(it.price, it.priceDecimal)
                dao.insertPurchaseReturnItem(
                    PurchaseReturnItemEntity(
                        purchaseReturnId = savedId,
                        productId = it.productId,
                        productUnitId = it.productUnitId,
                        productName = it.productName.ifBlank { prod.name },
                        unitName = it.unitName.ifBlank { "حبة" },
                        factor = factorBd,
                        quantity = qtyBd,
                        price = priceBd,
                        total = lineRes.taxableAmountBd,
                        taxConfigId = lp.taxConfigId,
                        taxCode = lp.code,
                        taxRate = lineRes.effectiveRateBd,
                        taxType = lineRes.taxType,
                        isTaxInclusive = lineRes.isInclusive,
                        isTaxExempt = lineRes.isExempt,
                        taxableAmount = lineRes.taxableAmountBd,
                        taxAmount = lineRes.taxAmountBd,
                        batchId = it.batchId,
                        batchNo = it.batchNo,
                        expiryDate = it.expiryDate
                    )
                )
            }
            audit("PurchaseReturn", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ مردود مشتريات #$no")
            savedId
        }
        return getPurchaseReturnDto(id)
    }

    suspend fun getPurchaseReturnDto(id: Int): PurchaseReturnDto {
        val pr = dao.getPurchaseReturnById(id) ?: throw IllegalStateException("مردود المشتريات غير موجود")
        val sup = dao.getSupplierById(pr.supplierId)
        val ref = dao.getPurchaseInvoiceById(pr.purchaseId)
        val curr = dao.getCurrencies().firstOrNull { it.id == pr.currencyId }
        val dec = (curr?.decimalPlaces ?: 2).coerceIn(0, 6)
        val items = dao.getPurchaseReturnItems(pr.id).map {
            InvoiceItemDto(
                id = it.id,
                productId = it.productId,
                productUnitId = it.productUnitId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor.toDouble(),
                quantity = it.quantity.toDouble(),
                price = it.price.toDouble(),
                taxConfigId = it.taxConfigId,
                taxCode = it.taxCode,
                taxRate = it.taxRate.toDouble(),
                taxType = it.taxType,
                isTaxInclusive = it.isTaxInclusive,
                isTaxExempt = it.isTaxExempt,
                taxableAmount = it.taxableAmount.toDouble(),
                taxAmount = it.taxAmount.toDouble(),
                batchId = it.batchId,
                batchNo = it.batchNo,
                expiryDate = it.expiryDate,
                factorDecimal = fmtDec(it.factor, 0),
                quantityDecimal = fmtDec(it.quantity, 0),
                priceDecimal = fmtDec(it.price, dec),
                taxRateDecimal = fmtDec(it.taxRate, 0),
                taxableAmountDecimal = fmtDec(it.taxableAmount, dec),
                taxAmountDecimal = fmtDec(it.taxAmount, dec)
            )
        }
        val baseNet = if (pr.baseNetAmount > BigDecimal.ZERO) pr.baseNetAmount else MoneyMath.toBase(pr.netAmount, pr.exchangeRate)
        val effectiveTaxable = if (pr.taxableAmount > BigDecimal.ZERO) pr.taxableAmount else pr.totalAmount
        return PurchaseReturnDto(
            id = pr.id,
            invoiceNo = pr.invoiceNo,
            date = pr.date,
            purchaseId = pr.purchaseId,
            referenceInvoiceNo = ref?.invoiceNo ?: 0,
            supplierId = pr.supplierId,
            supplierName = sup?.name ?: "",
            warehouseId = pr.warehouseId,
            currencyId = pr.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = pr.exchangeRate.toDouble(),
            paymentType = pr.paymentType,
            status = pr.status,
            totalAmount = pr.totalAmount.toDouble(),
            taxConfigId = pr.taxConfigId,
            taxCode = pr.taxCode,
            taxName = pr.taxName,
            taxRate = pr.taxRate.toDouble(),
            taxType = pr.taxType,
            taxCalculationMode = pr.taxCalculationMode,
            isTaxInclusive = pr.isTaxInclusive,
            isTaxExempt = pr.isTaxExempt,
            taxableAmount = effectiveTaxable.toDouble(),
            taxAmount = pr.taxAmount.toDouble(),
            netAmount = pr.netAmount.toDouble(),
            baseNetAmount = baseNet.toDouble(),
            financialPeriodId = pr.financialPeriodId,
            note = pr.note,
            items = items,
            branchId = pr.branchId,
            exchangeRateDecimal = fmtDec(pr.exchangeRate, 0),
            totalAmountDecimal = fmtDec(pr.totalAmount, dec),
            taxAmountDecimal = fmtDec(pr.taxAmount, dec),
            netAmountDecimal = fmtDec(pr.netAmount, dec),
            baseNetAmountDecimal = fmtDec(baseNet, 2),
            taxRateDecimal = fmtDec(pr.taxRate, 0),
            taxableAmountDecimal = fmtDec(effectiveTaxable, dec)
        )
    }

    suspend fun postPurchaseReturn(id: Int): PurchaseReturnDto {
        val policy = inventory.ensurePolicy()
        db.withTransaction {
            val pr = dao.getPurchaseReturnById(id) ?: throw IllegalStateException("مردود المشتريات غير موجود")
            if (pr.status != "draft") {
                if (pr.status == "posted") throw IllegalStateException("المردود مرحل مسبقاً")
                throw IllegalStateException("لا يمكن ترحيل مردود المشتريات إلا من حالة المسودة (الحالة الحالية: ${pr.status})")
            }
            val wh = inventory.requireActiveWarehouse(pr.warehouseId)
            val refPurchase = dao.getPurchaseInvoiceById(pr.purchaseId)
                ?: throw IllegalStateException("فاتورة المشتريات المرجعية غير موجودة")
            val purchaseWhBranchId = dao.getWarehouses().firstOrNull { it.id == refPurchase.warehouseId }?.branchId
            val effBranchId = BranchResolver.resolveRequiredBranchId(
                pr.branchId,
                wh.branchId,
                refPurchase.branchId,
                purchaseWhBranchId
            )
            val period = requireOpenPeriod(pr.date)
            val (curr, fxRateBd) = resolveCurrencyAndRateBd(pr.currencyId, pr.exchangeRate)
            val isForeign = !curr.isDefault

            val items = dao.getPurchaseReturnItems(pr.id)
            var totalRemovedInventoryCostBd = BigDecimal.ZERO
            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val baseQty = MoneyMath.round(item.quantity.multiply(item.factor), 6)
                val stock = inventory.ensureStockWithUnits(item.productId, pr.warehouseId)
                val units = dao.getProductUnitsByStock(stock.id)

                val allowNeg = InventoryMath.resolveAllowNegative(prod.allowNegativeStock, policy.allowNegativeStock)
                InventoryMath.assertStockAvailable(prod.name, wh.name, stock.quantity, baseQty, allowNeg)

                val allocations = inventory.consumeFromBatches(
                    product = prod,
                    warehouseId = pr.warehouseId,
                    qtyBase = baseQty,
                    preferredBatchId = item.batchId,
                    preferredBatchNo = item.batchNo
                )

                val beforeQty = stock.quantity
                val afterQty = MoneyMath.round(beforeQty.subtract(baseQty), 6)
                val wac = inventory.effectiveAvgCostBd(stock, units)
                dao.updateProductStock(stock.copy(quantity = afterQty, avgCostBase = wac, updatedAt = nowTimestamp()))

                if (allocations.isNotEmpty()) {
                    var running = beforeQty
                    for (alloc in allocations) {
                        val uCost = if (alloc.unitCostBaseBd > BigDecimal("0.000001")) alloc.unitCostBaseBd else wac
                        val lineCost = InventoryMath.computeLineValue(alloc.allocatedQtyBaseBd, uCost)
                        totalRemovedInventoryCostBd = totalRemovedInventoryCostBd.add(lineCost)
                        val stepAfter = MoneyMath.round(running.subtract(alloc.allocatedQtyBaseBd), 6)
                        dao.insertStockMovement(
                            StockMovementEntity(
                                productId = item.productId,
                                warehouseId = pr.warehouseId,
                                date = pr.date,
                                movementType = "PURCHASE_RETURN_OUT",
                                referenceType = "PURCHASE_RETURN",
                                referenceId = pr.id,
                                quantityBaseOut = alloc.allocatedQtyBaseBd,
                                beforeQtyBase = running,
                                afterQtyBase = stepAfter,
                                unitCostBase = uCost,
                                totalCost = lineCost,
                                unitName = item.unitName,
                                factor = item.factor,
                                batchId = alloc.batchId,
                                batchNo = alloc.batchNo,
                                createdBy = "النظام",
                                createdAt = nowTimestamp(),
                                note = "ترحيل مردود مشتريات #${pr.invoiceNo}"
                            )
                        )
                        running = stepAfter
                    }
                } else {
                    val lineCost = InventoryMath.computeLineValue(baseQty, wac)
                    totalRemovedInventoryCostBd = totalRemovedInventoryCostBd.add(lineCost)
                    dao.insertStockMovement(
                        StockMovementEntity(
                            productId = item.productId,
                            warehouseId = pr.warehouseId,
                            date = pr.date,
                            movementType = "PURCHASE_RETURN_OUT",
                            referenceType = "PURCHASE_RETURN",
                            referenceId = pr.id,
                            quantityBaseOut = baseQty,
                            beforeQtyBase = beforeQty,
                            afterQtyBase = afterQty,
                            unitCostBase = wac,
                            totalCost = lineCost,
                            unitName = item.unitName,
                            factor = item.factor,
                            createdBy = "النظام",
                            createdAt = nowTimestamp(),
                            note = "ترحيل مردود مشتريات #${pr.invoiceNo}"
                        )
                    )
                }
            }
            val totalRemovedInventoryCost = MoneyMath.round2(totalRemovedInventoryCostBd)
            val taxableForeign = if (pr.taxableAmount > BigDecimal.ZERO || pr.isTaxInclusive) {
                pr.taxableAmount.max(BigDecimal.ZERO)
            } else {
                pr.totalAmount.max(BigDecimal.ZERO)
            }
            val baseNet = MoneyMath.toBase(pr.netAmount, fxRateBd)
            val baseTax = MoneyMath.toBase(pr.taxAmount, fxRateBd)
            var baseTotal = MoneyMath.toBase(taxableForeign, fxRateBd)
            val diff = baseNet.subtract(baseTotal.add(baseTax))
            if (!MoneyMath.isZero2(diff)) {
                baseTotal = MoneyMath.round2(baseTotal.add(diff))
            }

            if (pr.paymentType == "credit") {
                dao.getSupplierById(pr.supplierId)?.let { s ->
                    dao.updateSupplier(s.copy(currentBalance = MoneyMath.round2(s.currentBalance.subtract(baseNet))))
                }
            }
            val debitKey = when (pr.paymentType) {
                "cash" -> "CASH"
                "transfer" -> "BANK"
                else -> "AP"
            }
            val debitAcc = dao.getAccountBySystemKey(debitKey)!!
            val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
            val prAcc = dao.getAccountBySystemKey("PURCHASE_RETURN")!!
            val fallbackTaxInAcc = dao.getAccountBySystemKey("TAX_INPUT")!!
            val accountsById = dao.getAccounts().associateBy { it.id }

            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = nextSeq("journal_entry"),
                    date = pr.date,
                    description = "ترحيل مردود مشتريات #${pr.invoiceNo}",
                    sourceType = "PURCHASE_RETURN",
                    sourceId = pr.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = curr.id,
                    exchangeRate = fxRateBd,
                    branchId = effBranchId,
                    createdBy = "النظام",
                    postedAt = nowTimestamp()
                )
            ).toInt()
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = debitAcc.id, accountCode = debitAcc.code, accountName = debitAcc.name,
                    debit = baseNet, credit = BigDecimal.ZERO,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = if (isForeign) pr.netAmount else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                    supplierId = pr.supplierId, invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "تسوية مردود مشتريات"
                )
            )
            if (MoneyMath.isPositive(totalRemovedInventoryCost)) {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name,
                        debit = BigDecimal.ZERO, credit = totalRemovedInventoryCost,
                        invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "صرف مخزون بمردود المشتريات #${pr.invoiceNo}"
                    )
                )
                val priceVariance = baseTotal.subtract(totalRemovedInventoryCost)
                if (priceVariance > BigDecimal("0.005")) {
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = prAcc.id, accountCode = prAcc.code, accountName = prAcc.name,
                            debit = BigDecimal.ZERO, credit = priceVariance,
                            invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "فارق سعر مردود مشتريات"
                        )
                    )
                } else if (priceVariance < BigDecimal("-0.005")) {
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = prAcc.id, accountCode = prAcc.code, accountName = prAcc.name,
                            debit = priceVariance.abs(), credit = BigDecimal.ZERO,
                            invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "فارق تكلفة مردود مشتريات"
                        )
                    )
                }
            } else {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = prAcc.id, accountCode = prAcc.code, accountName = prAcc.name,
                        debit = BigDecimal.ZERO, credit = baseTotal,
                        currencyId = curr.id, exchangeRate = fxRateBd,
                        foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) taxableForeign else BigDecimal.ZERO,
                        invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "مردود مشتريات"
                    )
                )
            }
            if (MoneyMath.isPositive(baseTax)) {
                val itemTaxByAccBd = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (items.any { it.taxAmount > BigDecimal.ZERO }) {
                    for (it in items) {
                        if (!MoneyMath.isPositive(it.taxAmount, 6)) continue
                        val accId = taxEngine.resolveTaxAccountId(it.taxConfigId ?: pr.taxConfigId, false) ?: fallbackTaxInAcc.id
                        val cur = itemTaxByAccBd[accId] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
                        itemTaxByAccBd[accId] = cur.first.add(it.taxAmount.multiply(fxRateBd)) to cur.second.add(it.taxAmount)
                    }
                }
                val itemTaxByAcc = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (itemTaxByAccBd.isEmpty()) {
                    val accId = taxEngine.resolveTaxAccountId(pr.taxConfigId, false) ?: fallbackTaxInAcc.id
                    itemTaxByAcc[accId] = baseTax to pr.taxAmount
                } else {
                    var groupedSumBd = BigDecimal.ZERO
                    for ((accId, raw) in itemTaxByAccBd) {
                        val b = MoneyMath.round2(raw.first)
                        groupedSumBd = groupedSumBd.add(b)
                        itemTaxByAcc[accId] = b to MoneyMath.round(raw.second, curr.decimalPlaces.coerceIn(0, 6))
                    }
                    val taxDiff = baseTax.subtract(groupedSumBd)
                    if (!MoneyMath.isZero2(taxDiff)) {
                        val firstKey = itemTaxByAcc.keys.first()
                        val firstVal = itemTaxByAcc[firstKey]!!
                        itemTaxByAcc[firstKey] = MoneyMath.round2(firstVal.first.add(taxDiff)) to firstVal.second
                    }
                }
                for ((accId, amounts) in itemTaxByAcc) {
                    if (!MoneyMath.isPositive(amounts.first)) continue
                    val acc = accountsById[accId] ?: fallbackTaxInAcc
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = BigDecimal.ZERO, credit = amounts.first,
                            currencyId = curr.id, exchangeRate = fxRateBd,
                            foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) amounts.second else BigDecimal.ZERO,
                            invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "عكس ضريبة المدخلات (${pr.taxName.ifBlank { acc.name }})"
                        )
                    )
                }
            }

            dao.updatePurchaseReturn(pr.copy(status = "posted", branchId = effBranchId, currencyId = curr.id, exchangeRate = fxRateBd, baseNetAmount = baseNet, financialPeriodId = period.id))
            audit("PurchaseReturn", "POST", "ترحيل مردود مشتريات #${pr.invoiceNo}")
        }
        return getPurchaseReturnDto(id)
    }

    suspend fun createAndPostInventoryAdjustment(dto: InventoryAdjustmentDto): InventoryAdjustmentDto {
        val draft = inventoryControl.saveAdjustmentDraft(
            dto.copy(
                items = dto.items.map { it.copy(reason = it.reason?.takeIf { r -> r.isNotBlank() } ?: dto.note?.takeIf { n -> n.isNotBlank() } ?: "جرد مخزني") }
            )
        )
        return inventoryControl.postAdjustment(draft.id)
    }

    suspend fun getFinancialReport(): FinancialReportDto {
        val accounts = dao.getAccounts()
        val byId = accounts.associateBy { it.id }
        val postedJeIds = dao.getJournalEntries()
            .filter { it.status == "posted" || it.status == "reversed" }
            .map { it.id }
            .toSet()
        val lines = dao.getAllJournalLines().filter { it.journalEntryId in postedJeIds }
        fun depthOf(acc: AccountEntity): Int {
            var depth = 0
            var curParentId = acc.parentId
            val visited = hashSetOf(acc.id)
            while (curParentId != null && curParentId !in visited && depth < 10) {
                visited.add(curParentId)
                depth++
                curParentId = byId[curParentId]?.parentId
            }
            return depth
        }
        val debitMap = HashMap<Int, BigDecimal>()
        val creditMap = HashMap<Int, BigDecimal>()
        for (l in lines) {
            debitMap[l.accountId] = (debitMap[l.accountId] ?: BigDecimal.ZERO).add(MoneyMath.bdExact(l.debit))
            creditMap[l.accountId] = (creditMap[l.accountId] ?: BigDecimal.ZERO).add(MoneyMath.bdExact(l.credit))
        }
        var totalRevBd = BigDecimal.ZERO
        var totalExpBd = BigDecimal.ZERO
        var totalAssetsBd = BigDecimal.ZERO
        var totalLiabBd = BigDecimal.ZERO
        var totalEqBd = BigDecimal.ZERO
        val trial = accounts.map { acc ->
            val debitBd = debitMap[acc.id] ?: BigDecimal.ZERO
            val creditBd = creditMap[acc.id] ?: BigDecimal.ZERO
            val balBd = if (acc.normalBalance == "DEBIT") debitBd.subtract(creditBd) else creditBd.subtract(debitBd)
            if (acc.isLeaf) {
                when (acc.type) {
                    "REVENUE" -> totalRevBd = totalRevBd.add(creditBd.subtract(debitBd))
                    "EXPENSE" -> totalExpBd = totalExpBd.add(debitBd.subtract(creditBd))
                    "ASSET" -> totalAssetsBd = totalAssetsBd.add(debitBd.subtract(creditBd))
                    "LIABILITY" -> totalLiabBd = totalLiabBd.add(creditBd.subtract(debitBd))
                    "EQUITY" -> totalEqBd = totalEqBd.add(creditBd.subtract(debitBd))
                }
            }
            AccountDto(
                id = acc.id,
                code = acc.code,
                name = acc.name,
                type = acc.type,
                normalBalance = acc.normalBalance,
                systemKey = acc.systemKey,
                parentId = acc.parentId,
                parentName = acc.parentId?.let { byId[it]?.name },
                isSystem = acc.isSystem,
                isLeaf = acc.isLeaf,
                isActive = acc.isActive,
                level = depthOf(acc),
                debitTotal = MoneyMath.round2Double(debitBd),
                creditTotal = MoneyMath.round2Double(creditBd),
                balance = MoneyMath.round2Double(balBd),
                debitTotalDecimal = MoneyMath.formatDecimal(debitBd),
                creditTotalDecimal = MoneyMath.formatDecimal(creditBd),
                balanceDecimal = MoneyMath.formatDecimal(balBd)
            )
        }
        val netProfitBd = totalRevBd.subtract(totalExpBd)
        return FinancialReportDto(
            trialBalance = trial,
            totalRevenue = MoneyMath.round2Double(totalRevBd),
            totalExpense = MoneyMath.round2Double(totalExpBd),
            netProfit = MoneyMath.round2Double(netProfitBd),
            totalAssets = MoneyMath.round2Double(totalAssetsBd),
            totalLiabilities = MoneyMath.round2Double(totalLiabBd),
            totalEquity = MoneyMath.round2Double(totalEqBd),
            totalRevenueDecimal = MoneyMath.formatDecimal(totalRevBd),
            totalExpenseDecimal = MoneyMath.formatDecimal(totalExpBd),
            netProfitDecimal = MoneyMath.formatDecimal(netProfitBd),
            totalAssetsDecimal = MoneyMath.formatDecimal(totalAssetsBd),
            totalLiabilitiesDecimal = MoneyMath.formatDecimal(totalLiabBd),
            totalEquityDecimal = MoneyMath.formatDecimal(totalEqBd)
        )
    }
}
