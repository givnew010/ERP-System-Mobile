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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class AccountingEngine(internal val db: AppDatabase) {
    internal val dao = db.dao()
    val inventory = InventoryEngine(this)
    val inventoryControl = InventoryControlEngine(this, inventory)
    val taxEngine = TaxEngine(db)
    val phase2: AccountingPhase2Engine by lazy { AccountingPhase2Engine(this) }
    val reporting: ReportingEngine by lazy { ReportingEngine(this) }
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val permListType = Types.newParameterizedType(List::class.java, SectionPermissionDto::class.java)
    private val permAdapter = moshi.adapter<List<SectionPermissionDto>>(permListType)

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

    suspend fun resolveCurrencyAndRate(currencyId: Int, requestedRate: Double?): Pair<CurrencyEntity, Double> {
        val currencies = dao.getCurrencies()
        val curr = currencies.firstOrNull { it.id == currencyId }
            ?: currencies.firstOrNull { it.isDefault }
            ?: CurrencyEntity(id = 1, no = 1, code = "SAR", name = "ريال سعودي", symbol = "ر.س", decimalPlaces = 2, exchangeRate = 1.0, isDefault = true)
        val rate = when {
            requestedRate != null && requestedRate > 0.0 -> MoneyMath.roundFx(requestedRate)
            requestedRate != null && requestedRate <= 0.0 -> throw IllegalStateException("سعر الصرف يجب أن يكون أكبر من صفر")
            curr.isDefault -> 1.0
            else -> MoneyMath.roundFx(if (curr.exchangeRate > 0.0) curr.exchangeRate else 1.0)
        }
        if (curr.isDefault && abs(rate - 1.0) > 0.0001) {
            throw IllegalStateException("سعر صرف العملة الأساسية يجب أن يساوي 1.0")
        }
        return curr to rate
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
        dao.insertCurrency(CurrencyEntity(no = 1, code = "SAR", name = "ريال سعودي", symbol = "ر.س", decimalPlaces = 2, exchangeRate = 1.0, isDefault = true))
        dao.insertCurrency(CurrencyEntity(no = 2, code = "USD", name = "دولار أمريكي", symbol = "$", decimalPlaces = 2, exchangeRate = 3.75, isDefault = false))
        dao.insertCurrency(CurrencyEntity(no = 3, code = "EUR", name = "يورو", symbol = "€", decimalPlaces = 2, exchangeRate = 4.05, isDefault = false))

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
                openingBalance = 5000.0,
                balanceType = "debit",
                currentBalance = 5000.0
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
                openingBalance = 0.0,
                balanceType = "debit",
                currentBalance = 0.0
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
                openingBalance = 2500.0,
                balanceType = "credit",
                currentBalance = 2500.0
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
                openingBalance = 0.0,
                balanceType = "credit",
                currentBalance = 0.0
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
            val sid = dao.insertProductStock(
                ProductStockEntity(productId = pid, warehouseId = whMainId, quantity = qty, avgCostBase = purchP, updatedAt = nowTimestamp())
            ).toInt()
            dao.insertProductUnit(
                ProductUnitEntity(productStockId = sid, unitId = uPiece, isBaseUnit = true, factor = 1.0, salePrice = saleP, purchasePrice = purchP, costPrice = purchP)
            )
            dao.insertProductUnit(
                ProductUnitEntity(productStockId = sid, unitId = uBox, isBaseUnit = false, factor = boxFactor, salePrice = boxSaleP, purchasePrice = boxPurchP, costPrice = boxPurchP)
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
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = 50000.0, credit = 0.0, branchId = 1, note = "رصيد افتتاحي للصندوق"))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = 24480.0, credit = 0.0, branchId = 1, note = "قيمة المخزون الافتتاحي"))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = capAcc.id, accountCode = capAcc.code, accountName = capAcc.name, debit = 0.0, credit = 74480.0, branchId = 1, note = "رأس مال التأسيس"))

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
                        factor = pu.factor,
                        salePrice = pu.salePrice,
                        purchasePrice = pu.purchasePrice,
                        costPrice = pu.costPrice
                    )
                }
            } else emptyList()

            val whStockDtos = prodStocks.mapNotNull { st ->
                val w = warehouses[st.warehouseId] ?: return@mapNotNull null
                val avg = inventory.effectiveAvgCost(st, pUnits.filter { it.productStockId == st.id })
                val activeBatchCnt = batches.count { it.productId == p.id && it.warehouseId == st.warehouseId && it.remainingQtyBase > 0.0001 && it.status != "BLOCKED" }
                ProductWarehouseStockDto(
                    productStockId = st.id,
                    warehouseId = st.warehouseId,
                    warehouseCode = w.code.ifBlank { "WH-${w.no.toString().padStart(3, '0')}" },
                    warehouseName = w.name,
                    isWarehouseActive = w.isActive,
                    quantity = MoneyMath.round(st.quantity, 4),
                    avgCostBase = MoneyMath.round(avg, 6),
                    valuation = InventoryMath.computeLineValue(st.quantity, avg),
                    activeBatchesCount = activeBatchCnt
                )
            }
            val totalQtyAll = MoneyMath.sum(whStockDtos.map { it.quantity }, 4)
            val primaryAvg = primaryStock?.let { inventory.effectiveAvgCost(it, pUnits.filter { u -> u.productStockId == it.id }) }
                ?: whStockDtos.firstOrNull()?.avgCostBase ?: 0.0
            val activeBatches = batches.filter { it.productId == p.id && it.remainingQtyBase > 0.0001 && it.status != "BLOCKED" }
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
                currentQuantity = MoneyMath.round(primaryStock?.quantity ?: 0.0, 4),
                totalQuantityAllWarehouses = totalQtyAll,
                avgCostBase = MoneyMath.round(primaryAvg, 6),
                unitPrecision = p.unitPrecision,
                trackBatch = p.trackBatch,
                trackExpiry = p.trackExpiry,
                allowNegativeStock = p.allowNegativeStock,
                minStockLevel = p.minStockLevel,
                isStopped = p.isStopped,
                expiryDate = p.expiryDate,
                notes = p.notes,
                taxConfigId = p.taxConfigId,
                isTaxExempt = p.isTaxExempt,
                units = unitDtos,
                warehouseStocks = whStockDtos,
                activeBatchesCount = activeBatches.size,
                earliestExpiryDate = earliestExp
            )
        }
    }

    suspend fun saveProduct(dto: ProductDto): ProductDto {
        val cleanName = dto.name.trim()
        if (cleanName.isBlank()) throw IllegalStateException("اسم الصنف مطلوب")
        val cleanBarcode = inventory.validateUniqueBarcode(dto.barcode, dto.id)
        val safePrecision = dto.unitPrecision.coerceIn(0, 6)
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
                    minStockLevel = dto.minStockLevel.coerceAtLeast(0.0),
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
                    minStockLevel = dto.minStockLevel.coerceAtLeast(0.0),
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
        val initialBaseCost = when {
            baseUnitDto.costPrice > 0.0 -> MoneyMath.divide(baseUnitDto.costPrice, if (baseUnitDto.factor > 0) baseUnitDto.factor else 1.0, 6)
            baseUnitDto.purchasePrice > 0.0 -> MoneyMath.divide(baseUnitDto.purchasePrice, if (baseUnitDto.factor > 0) baseUnitDto.factor else 1.0, 6)
            dto.avgCostBase > 0.0 -> dto.avgCostBase
            else -> 0.0
        }

        val stock = dao.getStock(pid, whId)
        val stockId = if (stock == null) {
            dao.insertProductStock(
                ProductStockEntity(
                    productId = pid,
                    warehouseId = whId,
                    quantity = dto.currentQuantity,
                    avgCostBase = initialBaseCost,
                    updatedAt = nowTimestamp()
                )
            ).toInt()
        } else {
            if (dto.id == 0 || stock.avgCostBase <= 0.000001) {
                dao.updateProductStock(
                    stock.copy(
                        quantity = if (dto.id == 0) dto.currentQuantity else stock.quantity,
                        avgCostBase = if (stock.avgCostBase <= 0.000001) initialBaseCost else stock.avgCostBase,
                        updatedAt = nowTimestamp()
                    )
                )
            }
            stock.id
        }

        dao.deleteProductUnitsByStock(stockId)
        for (u in unitsToSave) {
            dao.insertProductUnit(
                ProductUnitEntity(
                    productStockId = stockId,
                    unitId = u.unitId,
                    isBaseUnit = u.isBaseUnit,
                    factor = if (u.factor > 0) u.factor else 1.0,
                    salePrice = u.salePrice,
                    purchasePrice = u.purchasePrice,
                    costPrice = if (u.costPrice > 0) u.costPrice else u.purchasePrice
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
        val (curr, fxRate) = resolveCurrencyAndRate(dto.currencyId, dto.exchangeRate)
        val dec = curr.decimalPlaces.coerceIn(0, 4)
        val no = if (dto.id > 0) {
            dao.getSalesInvoiceById(dto.id)?.no ?: if (dto.no > 0) dto.no else nextSeq("sales_invoice", 101)
        } else {
            if (dto.no > 0) dto.no else nextSeq("sales_invoice", 101)
        }
        val customer = dto.customerId?.let { dao.getCustomerById(it) }
        val partnerExempt = customer?.isTaxExempt == true
        val headerProfile = taxEngine.resolveHeaderProfile(
            documentDate = dateStr,
            requestedTaxConfigId = dto.taxConfigId,
            requestedTaxCode = dto.taxCode,
            requestedRate = dto.taxRate,
            requestedInclusive = dto.isTaxInclusive,
            requestedExempt = dto.isTaxExempt,
            partnerIsTaxExempt = partnerExempt
        )
        val (taxAggRaw, lineProfiles) = taxEngine.computeInvoiceLinesTax(
            documentDate = dateStr,
            headerProfile = headerProfile,
            partnerIsTaxExempt = partnerExempt,
            items = dto.items
        )
        val taxAgg = if (dec == 2) taxAggRaw else TaxMath.aggregateDocumentLines(
            dto.items.mapIndexed { idx, item ->
                val lp = lineProfiles[idx]
                LineTaxInput(
                    quantity = item.quantity,
                    price = item.price,
                    discount = item.discount,
                    taxRate = lp.rate,
                    isInclusive = lp.isInclusive,
                    isExempt = lp.isExempt,
                    taxType = lp.taxType,
                    taxConfigId = lp.taxConfigId,
                    taxCode = lp.code,
                    taxName = lp.name
                )
            },
            decimals = dec
        )
        val baseNet = MoneyMath.toBase(taxAgg.netAmount, fxRate)
        val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
        val whBranchId = wh.branchId ?: dto.branchId ?: 1

        val invId = db.withTransaction {
            val entity = InvoiceSalesEntity(
                id = dto.id,
                no = no,
                date = dateStr,
                paymentType = dto.paymentType,
                status = "draft",
                customerId = dto.customerId,
                warehouseId = dto.warehouseId,
                currencyId = curr.id,
                exchangeRate = fxRate,
                branchId = whBranchId,
                totalAmount = taxAgg.totalAmount,
                discountTotal = taxAgg.discountTotal,
                taxConfigId = headerProfile.taxConfigId,
                taxCode = headerProfile.code,
                taxName = headerProfile.name,
                taxRate = headerProfile.rate,
                taxType = headerProfile.taxType,
                taxCalculationMode = headerProfile.calculationMode,
                isTaxInclusive = headerProfile.isInclusive,
                isTaxExempt = headerProfile.isExempt,
                taxableAmount = taxAgg.taxableAmount,
                taxAmount = taxAgg.taxAmount,
                netAmount = taxAgg.netAmount,
                baseNetAmount = baseNet,
                paidAmount = 0.0,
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
                val validatedQty = InventoryMath.requirePositivePrecision(item.quantity, prod.unitPrecision, "كمية البيع (${prod.name})")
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
                        factor = if (item.factor > 0) item.factor else 1.0,
                        quantity = validatedQty,
                        price = item.price,
                        discount = item.discount,
                        taxConfigId = lp.taxConfigId,
                        taxCode = lp.code,
                        taxRate = lineRes.effectiveRate,
                        taxType = lineRes.taxType,
                        isTaxInclusive = lineRes.isInclusive,
                        isTaxExempt = lineRes.isExempt,
                        taxableAmount = lineRes.taxableAmount,
                        taxAmount = lineRes.taxAmount,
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
        val items = dao.getSalesInvoiceItems(inv.id).map {
            InvoiceItemDto(
                id = it.id,
                productStockId = it.productStockId,
                productId = it.productId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor,
                quantity = it.quantity,
                price = it.price,
                discount = it.discount,
                taxConfigId = it.taxConfigId,
                taxCode = it.taxCode,
                taxRate = it.taxRate,
                taxType = it.taxType,
                isTaxInclusive = it.isTaxInclusive,
                isTaxExempt = it.isTaxExempt,
                taxableAmount = it.taxableAmount,
                taxAmount = it.taxAmount,
                batchId = it.batchId,
                batchNo = it.batchNo,
                expiryDate = it.expiryDate
            )
        }
        val baseNet = if (inv.baseNetAmount > 0.0) inv.baseNetAmount else MoneyMath.toBase(inv.netAmount, inv.exchangeRate)
        val remaining = if (inv.paymentType == "credit" && inv.status == "posted") {
            MoneyMath.subtract(inv.netAmount, inv.paidAmount).coerceAtLeast(0.0)
        } else 0.0
        val effectiveTaxable = if (inv.taxableAmount > 0.0) inv.taxableAmount else MoneyMath.subtract(inv.netAmount, inv.taxAmount).coerceAtLeast(0.0)
        return SalesInvoiceDto(
            id = inv.id,
            no = inv.no,
            date = inv.date,
            paymentType = inv.paymentType,
            status = inv.status,
            customerId = inv.customerId,
            customerName = cust?.name ?: "عميل نقدي",
            warehouseId = inv.warehouseId,
            currencyId = inv.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = inv.exchangeRate,
            totalAmount = inv.totalAmount,
            discountTotal = inv.discountTotal,
            taxConfigId = inv.taxConfigId,
            taxCode = inv.taxCode,
            taxName = inv.taxName,
            taxRate = inv.taxRate,
            taxType = inv.taxType,
            taxCalculationMode = inv.taxCalculationMode,
            isTaxInclusive = inv.isTaxInclusive,
            isTaxExempt = inv.isTaxExempt,
            taxableAmount = effectiveTaxable,
            taxAmount = inv.taxAmount,
            netAmount = inv.netAmount,
            baseNetAmount = baseNet,
            paidAmount = inv.paidAmount,
            remainingAmount = remaining,
            financialPeriodId = inv.financialPeriodId,
            note = inv.note,
            items = items,
            branchId = inv.branchId
        )
    }

    suspend fun postSalesInvoice(invoiceId: Int): SalesInvoiceDto {
        val policy = inventory.ensurePolicy()
        db.withTransaction {
            val inv = dao.getSalesInvoiceById(invoiceId) ?: throw IllegalStateException("فاتورة المبيعات غير موجودة")
            if (inv.status == "posted") throw IllegalStateException("الفاتورة مرحلة مسبقاً")
            val wh = inventory.requireActiveWarehouse(inv.warehouseId)
            val items = dao.getSalesInvoiceItems(inv.id)
            if (items.isEmpty()) throw IllegalStateException("لا يمكن ترحيل فاتورة بدون أصناف")
            val period = requireOpenPeriod(inv.date)
            val (curr, fxRate) = resolveCurrencyAndRate(inv.currencyId, inv.exchangeRate)
            val isForeign = !curr.isDefault

            var totalCostBd = BigDecimal.ZERO
            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف (${item.productName}) غير موجود")
                val validatedQty = InventoryMath.requirePositivePrecision(item.quantity, prod.unitPrecision, "كمية البيع (${prod.name})")
                val baseQty = MoneyMath.multiply(validatedQty, item.factor, 6)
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
                val afterQty = MoneyMath.subtract(beforeQty, baseQty, 6)
                val stockUnitCost = inventory.effectiveAvgCost(stock, units)
                dao.updateProductStock(stock.copy(quantity = afterQty, avgCostBase = stockUnitCost, updatedAt = nowTimestamp()))

                if (allocations.isNotEmpty()) {
                    var runningQty = beforeQty
                    for (alloc in allocations) {
                        val unitCost = if (alloc.unitCostBase > 0.000001) alloc.unitCostBase else stockUnitCost
                        val allocCost = InventoryMath.computeLineValue(alloc.allocatedQtyBase, unitCost)
                        totalCostBd = totalCostBd.add(MoneyMath.bdExact(allocCost))
                        val stepAfter = MoneyMath.subtract(runningQty, alloc.allocatedQtyBase, 6)
                        dao.insertStockMovement(
                            StockMovementEntity(
                                productId = stock.productId,
                                warehouseId = stock.warehouseId,
                                date = inv.date,
                                movementType = "SALE_OUT",
                                referenceType = "INVOICE_SALES",
                                referenceId = inv.id,
                                quantityBaseOut = alloc.allocatedQtyBase,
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
                    totalCostBd = totalCostBd.add(MoneyMath.bdExact(lineCost))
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
            val totalCost = MoneyMath.round2Double(totalCostBd)

            val subtotalForeign = if (inv.taxableAmount > 0.0 || inv.isTaxInclusive) {
                inv.taxableAmount.coerceAtLeast(0.0)
            } else {
                MoneyMath.subtract(inv.totalAmount, inv.discountTotal).coerceAtLeast(0.0)
            }
            val baseNet = MoneyMath.toBase(inv.netAmount, fxRate)
            val baseTax = MoneyMath.toBase(inv.taxAmount, fxRate)
            var baseRev = MoneyMath.toBase(subtotalForeign, fxRate)
            val diff = MoneyMath.subtract(baseNet, MoneyMath.add(baseRev, baseTax))
            if (!MoneyMath.isZero(diff)) {
                baseRev = MoneyMath.add(baseRev, diff)
            }

            if (inv.paymentType == "credit" && inv.customerId != null) {
                val cust = dao.getCustomerById(inv.customerId)
                if (cust != null) {
                    dao.updateCustomer(cust.copy(currentBalance = MoneyMath.add(cust.currentBalance, baseNet)))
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
                    exchangeRate = fxRate,
                    branchId = inv.branchId,
                    createdBy = "النظام",
                    postedAt = nowTimestamp()
                )
            ).toInt()

            val effBranchId = inv.branchId ?: wh.branchId
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = debitAcc.id, accountCode = debitAcc.code, accountName = debitAcc.name,
                    debit = baseNet, credit = 0.0,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = if (isForeign) inv.netAmount else 0.0, foreignCredit = 0.0,
                    customerId = inv.customerId, invoiceNo = inv.no, branchId = effBranchId, note = "فاتورة مبيعات #${inv.no}"
                )
            )
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = revAcc.id, accountCode = revAcc.code, accountName = revAcc.name,
                    debit = 0.0, credit = baseRev,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = 0.0, foreignCredit = if (isForeign) subtotalForeign else 0.0,
                    invoiceNo = inv.no, branchId = effBranchId, note = "إيراد مبيعات #${inv.no}"
                )
            )
            if (MoneyMath.isPositive(baseTax)) {
                val itemTaxByAccBd = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                val hasLineTax = items.any { it.taxAmount > 0.0 }
                if (hasLineTax) {
                    val fxBd = MoneyMath.bdExact(fxRate)
                    for (it in items) {
                        if (!MoneyMath.isPositive(it.taxAmount)) continue
                        val accId = taxEngine.resolveTaxAccountId(it.taxConfigId ?: inv.taxConfigId, true) ?: fallbackTaxOutAcc.id
                        val cur = itemTaxByAccBd[accId] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
                        val tForeignBd = MoneyMath.bdExact(it.taxAmount)
                        itemTaxByAccBd[accId] = cur.first.add(tForeignBd.multiply(fxBd)) to cur.second.add(tForeignBd)
                    }
                }
                val itemTaxByAcc = linkedMapOf<Int, Pair<Double, Double>>()
                if (itemTaxByAccBd.isEmpty()) {
                    val accId = taxEngine.resolveTaxAccountId(inv.taxConfigId, true) ?: fallbackTaxOutAcc.id
                    itemTaxByAcc[accId] = baseTax to inv.taxAmount
                } else {
                    var groupedSumBd = BigDecimal.ZERO
                    for ((accId, raw) in itemTaxByAccBd) {
                        val b = MoneyMath.round2(raw.first)
                        groupedSumBd = groupedSumBd.add(b)
                        itemTaxByAcc[accId] = b.toDouble() to MoneyMath.round2Double(raw.second)
                    }
                    val taxDiff = MoneyMath.subtract(baseTax, MoneyMath.round2Double(groupedSumBd))
                    if (!MoneyMath.isZero(taxDiff)) {
                        val firstKey = itemTaxByAcc.keys.first()
                        val firstVal = itemTaxByAcc[firstKey]!!
                        itemTaxByAcc[firstKey] = MoneyMath.add(firstVal.first, taxDiff) to firstVal.second
                    }
                }
                for ((accId, amounts) in itemTaxByAcc) {
                    if (!MoneyMath.isPositive(amounts.first)) continue
                    val acc = accountsById[accId] ?: fallbackTaxOutAcc
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = 0.0, credit = amounts.first,
                            currencyId = curr.id, exchangeRate = fxRate,
                            foreignDebit = 0.0, foreignCredit = if (isForeign) amounts.second else 0.0,
                            invoiceNo = inv.no, branchId = effBranchId, note = "${inv.taxName.ifBlank { "ضريبة مخرجات" }} #${inv.no}"
                        )
                    )
                }
            }
            if (MoneyMath.isPositive(totalCost)) {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = cogsAcc.id, accountCode = cogsAcc.code, accountName = cogsAcc.name,
                        debit = totalCost, credit = 0.0, invoiceNo = inv.no, branchId = effBranchId, note = "تكلفة المبيعات"
                    )
                )
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name,
                        debit = 0.0, credit = totalCost, invoiceNo = inv.no, branchId = effBranchId, note = "صرف مخزون"
                    )
                )
            }

            val paidAmt = if (inv.paymentType == "credit") 0.0 else inv.netAmount
            dao.updateSalesInvoice(
                inv.copy(
                    status = "posted",
                    currencyId = curr.id,
                    exchangeRate = fxRate,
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
            if (existing?.status == "posted" || existing?.status == "reversed") {
                throw IllegalStateException("لا يمكن تعديل مردود مبيعات مرحل")
            }
        }
        val dateStr = dto.date.ifBlank { today() }
        val (curr, fxRate) = resolveCurrencyAndRate(dto.currencyId, dto.exchangeRate)
        val no = if (dto.id > 0) {
            dao.getSalesReturnById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("sales_return", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("sales_return", 101)
        }
        val decimals = curr.decimalPlaces.coerceIn(0, 4)
        val cust = dao.getCustomerById(dto.customerId)
        val partnerIsExempt = cust?.isTaxExempt == true
        val refSale = if (dto.saleId > 0) dao.getSalesInvoiceById(dto.saleId) else null
        val origItems = if (refSale != null) dao.getSalesInvoiceItems(refSale.id) else emptyList()

        val hasExplicitHeaderTax = dto.taxConfigId != null || !dto.taxCode.isNullOrBlank() ||
            dto.taxRate != null || dto.isTaxInclusive != null || dto.isTaxExempt != null
        val headerProfile = if (hasExplicitHeaderTax || refSale == null || partnerIsExempt) {
            taxEngine.resolveHeaderProfile(
                documentDate = dateStr,
                requestedTaxConfigId = dto.taxConfigId ?: refSale?.taxConfigId,
                requestedTaxCode = dto.taxCode ?: refSale?.taxCode,
                requestedRate = dto.taxRate ?: refSale?.taxRate,
                requestedInclusive = dto.isTaxInclusive ?: refSale?.isTaxInclusive,
                requestedExempt = dto.isTaxExempt ?: refSale?.isTaxExempt,
                partnerIsTaxExempt = partnerIsExempt
            )
        } else {
            ResolvedTaxProfile(
                taxConfigId = refSale.taxConfigId,
                code = refSale.taxCode,
                name = refSale.taxName,
                rate = refSale.taxRate,
                taxType = refSale.taxType,
                calculationMode = refSale.taxCalculationMode,
                isInclusive = refSale.isTaxInclusive,
                isExempt = refSale.isTaxExempt,
                salesAccountId = taxEngine.resolveTaxAccountId(refSale.taxConfigId, true),
                purchaseAccountId = taxEngine.resolveTaxAccountId(refSale.taxConfigId, false)
            )
        }

        val computedLines = mutableListOf<Triple<InvoiceItemDto, com.example.util.LineTaxResult, ResolvedTaxProfile>>()
        var sumTaxableBd = BigDecimal.ZERO
        var sumTaxBd = BigDecimal.ZERO
        var sumNetBd = BigDecimal.ZERO

        for (it in dto.items) {
            val prod = dao.getProductById(it.productId) ?: throw IllegalStateException("الصنف غير موجود")
            val validatedQty = InventoryMath.requirePositivePrecision(it.quantity, prod.unitPrecision, "كمية المرتجع (${prod.name})")
            val origItem = origItems.firstOrNull { o ->
                o.productId == it.productId && (it.productStockId == 0 || o.productStockId == it.productStockId)
            } ?: origItems.firstOrNull { o -> o.productId == it.productId }

            val useProportionalFromOrig = !partnerIsExempt && !headerProfile.isExempt && !prod.isTaxExempt &&
                it.isTaxExempt != true && it.taxConfigId == null && it.taxRate == null && it.isTaxInclusive == null &&
                origItem != null

            val (lineRes, lp) = if (useProportionalFromOrig && origItem != null) {
                val origTaxable = if (origItem.taxableAmount > 0.0 || origItem.isTaxInclusive) {
                    origItem.taxableAmount
                } else {
                    MoneyMath.subtract(MoneyMath.multiply(origItem.quantity, origItem.price), origItem.discount)
                }
                val res = com.example.util.TaxMath.computeProportionalReturnLine(
                    returnQuantity = validatedQty,
                    returnUnitPrice = it.price,
                    originalQuantity = origItem.quantity,
                    originalTaxableAmount = origTaxable,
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
                    purchaseAccountId = taxEngine.resolveTaxAccountId(origItem.taxConfigId, false)
                )
                res to prof
            } else {
                val (agg, profs) = taxEngine.computeInvoiceLinesTax(
                    documentDate = dateStr,
                    headerProfile = headerProfile,
                    partnerIsTaxExempt = partnerIsExempt,
                    items = listOf(it.copy(quantity = validatedQty, discount = 0.0))
                )
                agg.lines.first() to profs.first()
            }

            sumTaxableBd = sumTaxableBd.add(MoneyMath.bdExact(lineRes.taxableAmount))
            sumTaxBd = sumTaxBd.add(MoneyMath.bdExact(lineRes.taxAmount))
            sumNetBd = sumNetBd.add(MoneyMath.bdExact(lineRes.netAmount))
            computedLines.add(Triple(it.copy(quantity = validatedQty), lineRes, lp))
        }

        val sumTaxable = MoneyMath.round(sumTaxableBd.toDouble(), decimals)
        val sumTax = MoneyMath.round(sumTaxBd.toDouble(), decimals)
        val sumNet = MoneyMath.round(sumNetBd.toDouble(), decimals)
        val baseNet = MoneyMath.toBase(sumNet, fxRate)
        val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
        val whBranchId = dto.branchId
            ?: dao.getWarehouses().firstOrNull { it.id == dto.warehouseId }?.branchId
            ?: refSale?.branchId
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
                exchangeRate = fxRate,
                paymentType = dto.paymentType,
                status = "draft",
                totalAmount = sumTaxable,
                taxConfigId = headerProfile.taxConfigId,
                taxCode = headerProfile.code,
                taxName = headerProfile.name,
                taxRate = headerProfile.rate,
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
                dao.insertSalesReturnItem(
                    SalesReturnItemEntity(
                        salesReturnId = savedId,
                        productId = it.productId,
                        productStockId = it.productStockId,
                        productName = it.productName.ifBlank { prod.name },
                        unitName = it.unitName.ifBlank { "حبة" },
                        factor = if (it.factor > 0) it.factor else 1.0,
                        quantity = it.quantity,
                        price = it.price,
                        total = lineRes.taxableAmount,
                        taxConfigId = lp.taxConfigId,
                        taxCode = lp.code,
                        taxRate = lineRes.effectiveRate,
                        taxType = lineRes.taxType,
                        isTaxInclusive = lineRes.isInclusive,
                        isTaxExempt = lineRes.isExempt,
                        taxableAmount = lineRes.taxableAmount,
                        taxAmount = lineRes.taxAmount,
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
        val items = dao.getSalesReturnItems(sr.id).map {
            InvoiceItemDto(
                id = it.id,
                productStockId = it.productStockId,
                productId = it.productId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor,
                quantity = it.quantity,
                price = it.price,
                taxConfigId = it.taxConfigId,
                taxCode = it.taxCode,
                taxRate = it.taxRate,
                taxType = it.taxType,
                isTaxInclusive = it.isTaxInclusive,
                isTaxExempt = it.isTaxExempt,
                taxableAmount = it.taxableAmount,
                taxAmount = it.taxAmount,
                batchId = it.batchId,
                batchNo = it.batchNo,
                expiryDate = it.expiryDate
            )
        }
        val baseNet = if (sr.baseNetAmount > 0.0) sr.baseNetAmount else MoneyMath.toBase(sr.netAmount, sr.exchangeRate)
        val effectiveTaxable = if (sr.taxableAmount > 0.0) sr.taxableAmount else sr.totalAmount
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
            exchangeRate = sr.exchangeRate,
            paymentType = sr.paymentType,
            status = sr.status,
            totalAmount = sr.totalAmount,
            taxConfigId = sr.taxConfigId,
            taxCode = sr.taxCode,
            taxName = sr.taxName,
            taxRate = sr.taxRate,
            taxType = sr.taxType,
            taxCalculationMode = sr.taxCalculationMode,
            isTaxInclusive = sr.isTaxInclusive,
            isTaxExempt = sr.isTaxExempt,
            taxableAmount = effectiveTaxable,
            taxAmount = sr.taxAmount,
            netAmount = sr.netAmount,
            baseNetAmount = baseNet,
            financialPeriodId = sr.financialPeriodId,
            note = sr.note,
            items = items,
            branchId = sr.branchId
        )
    }

    suspend fun postSalesReturn(id: Int): SalesReturnDto {
        db.withTransaction {
            val sr = dao.getSalesReturnById(id) ?: throw IllegalStateException("مردود المبيعات غير موجود")
            if (sr.status == "posted") throw IllegalStateException("المردود مرحل مسبقاً")
            val wh = inventory.requireActiveWarehouse(sr.warehouseId)
            val effBranchId = sr.branchId ?: wh.branchId
            val period = requireOpenPeriod(sr.date)
            val (curr, fxRate) = resolveCurrencyAndRate(sr.currencyId, sr.exchangeRate)
            val isForeign = !curr.isDefault

            val origSaleMovements = dao.getStockMovementsByReference("INVOICE_SALES", sr.saleId)
                .filter { it.movementType == "SALE_OUT" }

            val items = dao.getSalesReturnItems(sr.id)
            var totalReturnedCostBd = BigDecimal.ZERO
            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val baseQty = MoneyMath.multiply(item.quantity, item.factor, 6)
                val stock = inventory.ensureStockWithUnits(item.productId, sr.warehouseId)
                val units = dao.getProductUnitsByStock(stock.id)

                val origMove = origSaleMovements.firstOrNull { it.productId == item.productId && (item.batchId == null || it.batchId == item.batchId) }
                    ?: origSaleMovements.firstOrNull { it.productId == item.productId }
                val currentWac = inventory.effectiveAvgCost(stock, units)
                val returnUnitCost = origMove?.unitCostBase?.takeIf { it > 0.000001 } ?: currentWac
                val lineCost = InventoryMath.computeLineValue(baseQty, returnUnitCost)
                totalReturnedCostBd = totalReturnedCostBd.add(MoneyMath.bdExact(lineCost))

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
                val afterQty = MoneyMath.add(beforeQty, baseQty, 6)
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
            val taxableForeign = if (sr.taxableAmount > 0.0 || sr.isTaxInclusive) {
                sr.taxableAmount.coerceAtLeast(0.0)
            } else {
                sr.totalAmount.coerceAtLeast(0.0)
            }
            val baseNet = MoneyMath.toBase(sr.netAmount, fxRate)
            val baseTax = MoneyMath.toBase(sr.taxAmount, fxRate)
            var baseTotal = MoneyMath.toBase(taxableForeign, fxRate)
            val diff = MoneyMath.subtract(baseNet, MoneyMath.add(baseTotal, baseTax))
            if (!MoneyMath.isZero(diff)) {
                baseTotal = MoneyMath.add(baseTotal, diff)
            }

            if (sr.paymentType == "credit") {
                dao.getCustomerById(sr.customerId)?.let { c ->
                    dao.updateCustomer(c.copy(currentBalance = MoneyMath.subtract(c.currentBalance, baseNet)))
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

            val totalReturnedCost = MoneyMath.round2Double(totalReturnedCostBd)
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
                    exchangeRate = fxRate,
                    branchId = effBranchId,
                    createdBy = "النظام",
                    postedAt = nowTimestamp()
                )
            ).toInt()
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = srAcc.id, accountCode = srAcc.code, accountName = srAcc.name,
                    debit = baseTotal, credit = 0.0,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = if (isForeign) taxableForeign else 0.0, foreignCredit = 0.0,
                    invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "مردود مبيعات"
                )
            )
            if (MoneyMath.isPositive(baseTax)) {
                val itemTaxByAccBd = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (items.any { it.taxAmount > 0.0 }) {
                    val fxBd = MoneyMath.bdExact(fxRate)
                    for (it in items) {
                        if (!MoneyMath.isPositive(it.taxAmount)) continue
                        val accId = taxEngine.resolveTaxAccountId(it.taxConfigId ?: sr.taxConfigId, true) ?: fallbackTaxOutAcc.id
                        val cur = itemTaxByAccBd[accId] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
                        val tForeignBd = MoneyMath.bdExact(it.taxAmount)
                        itemTaxByAccBd[accId] = cur.first.add(tForeignBd.multiply(fxBd)) to cur.second.add(tForeignBd)
                    }
                }
                val itemTaxByAcc = linkedMapOf<Int, Pair<Double, Double>>()
                if (itemTaxByAccBd.isEmpty()) {
                    val accId = taxEngine.resolveTaxAccountId(sr.taxConfigId, true) ?: fallbackTaxOutAcc.id
                    itemTaxByAcc[accId] = baseTax to sr.taxAmount
                } else {
                    var groupedSumBd = BigDecimal.ZERO
                    for ((accId, raw) in itemTaxByAccBd) {
                        val b = MoneyMath.round2(raw.first)
                        groupedSumBd = groupedSumBd.add(b)
                        itemTaxByAcc[accId] = b.toDouble() to MoneyMath.round2Double(raw.second)
                    }
                    val taxDiff = MoneyMath.subtract(baseTax, MoneyMath.round2Double(groupedSumBd))
                    if (!MoneyMath.isZero(taxDiff)) {
                        val firstKey = itemTaxByAcc.keys.first()
                        val firstVal = itemTaxByAcc[firstKey]!!
                        itemTaxByAcc[firstKey] = MoneyMath.add(firstVal.first, taxDiff) to firstVal.second
                    }
                }
                for ((accId, amounts) in itemTaxByAcc) {
                    if (!MoneyMath.isPositive(amounts.first)) continue
                    val acc = accountsById[accId] ?: fallbackTaxOutAcc
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = amounts.first, credit = 0.0,
                            currencyId = curr.id, exchangeRate = fxRate,
                            foreignDebit = if (isForeign) amounts.second else 0.0, foreignCredit = 0.0,
                            invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "عكس ضريبة المخرجات (${sr.taxName.ifBlank { acc.name }})"
                        )
                    )
                }
            }
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = creditAcc.id, accountCode = creditAcc.code, accountName = creditAcc.name,
                    debit = 0.0, credit = baseNet,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = 0.0, foreignCredit = if (isForeign) sr.netAmount else 0.0,
                    customerId = sr.customerId, invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "تسوية مردود مبيعات"
                )
            )
            if (MoneyMath.isPositive(totalReturnedCost)) {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name,
                        debit = totalReturnedCost, credit = 0.0, invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "إرجاع بضاعة للمخزون (مردود مبيعات #${sr.invoiceNo})"
                    )
                )
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = cogsAcc.id, accountCode = cogsAcc.code, accountName = cogsAcc.name,
                        debit = 0.0, credit = totalReturnedCost, invoiceNo = sr.invoiceNo, branchId = effBranchId, note = "عكس تكلفة البضاعة المباعة"
                    )
                )
            }

            dao.updateSalesReturn(sr.copy(status = "posted", branchId = effBranchId, currencyId = curr.id, exchangeRate = fxRate, baseNetAmount = baseNet, financialPeriodId = period.id))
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
        val (curr, fxRate) = resolveCurrencyAndRate(dto.currencyId, dto.exchangeRate)
        val no = if (dto.id > 0) {
            dao.getPurchaseInvoiceById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_invoice", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_invoice", 101)
        }
        val sup = dao.getSupplierById(dto.supplierId)
        val partnerIsExempt = sup?.isTaxExempt == true
        val headerProfile = taxEngine.resolveHeaderProfile(
            documentDate = dateStr,
            requestedTaxConfigId = dto.taxConfigId,
            requestedTaxCode = dto.taxCode,
            requestedRate = dto.taxRate,
            requestedInclusive = dto.isTaxInclusive,
            requestedExempt = dto.isTaxExempt,
            partnerIsTaxExempt = partnerIsExempt
        )
        val decimals = curr.decimalPlaces.coerceIn(0, 4)
        val validatedItems = dto.items.map { item ->
            val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
            val validatedQty = InventoryMath.requirePositivePrecision(item.quantity, prod.unitPrecision, "كمية الشراء (${prod.name})")
            item.copy(quantity = validatedQty)
        }
        val (rawTaxAgg, lineProfiles) = taxEngine.computeInvoiceLinesTax(
            documentDate = dateStr,
            headerProfile = headerProfile,
            partnerIsTaxExempt = partnerIsExempt,
            items = validatedItems
        )
        val taxAgg = com.example.util.TaxMath.aggregateDocumentLines(
            validatedItems.mapIndexed { idx, it ->
                val lp = lineProfiles[idx]
                com.example.util.LineTaxInput(
                    quantity = it.quantity,
                    price = it.price,
                    discount = it.discount,
                    taxRate = lp.rate,
                    isInclusive = lp.isInclusive,
                    isExempt = lp.isExempt,
                    taxType = lp.taxType,
                    taxConfigId = lp.taxConfigId,
                    taxCode = lp.code,
                    taxName = lp.name
                )
            },
            decimals = decimals
        )
        val baseNet = MoneyMath.toBase(taxAgg.netAmount, fxRate)
        val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
        val whBranchId = dao.getWarehouses().firstOrNull { it.id == dto.warehouseId }?.branchId ?: dto.branchId ?: 1

        val id = db.withTransaction {
            val entity = InvoicePurchaseEntity(
                id = dto.id,
                invoiceNo = no,
                date = dateStr,
                supplierId = dto.supplierId,
                warehouseId = dto.warehouseId,
                currencyId = curr.id,
                exchangeRate = fxRate,
                branchId = whBranchId,
                paymentType = dto.paymentType,
                status = "draft",
                totalAmount = taxAgg.totalAmount,
                discountTotal = taxAgg.discountTotal,
                taxConfigId = headerProfile.taxConfigId,
                taxCode = headerProfile.code,
                taxName = headerProfile.name,
                taxRate = headerProfile.rate,
                taxType = headerProfile.taxType,
                taxCalculationMode = headerProfile.calculationMode,
                isTaxInclusive = headerProfile.isInclusive,
                isTaxExempt = headerProfile.isExempt,
                taxableAmount = taxAgg.taxableAmount,
                taxAmount = taxAgg.taxAmount,
                netAmount = taxAgg.netAmount,
                baseNetAmount = baseNet,
                paidAmount = 0.0,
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
                val lineRes = taxAgg.lines[idx]
                val lp = lineProfiles[idx]
                dao.insertPurchaseInvoiceItem(
                    InvoicePurchaseItemEntity(
                        invoiceId = savedId,
                        productId = it.productId,
                        productUnitId = it.productUnitId,
                        productName = it.productName.ifBlank { prod.name },
                        unitName = it.unitName.ifBlank { "حبة" },
                        factor = if (it.factor > 0) it.factor else 1.0,
                        quantity = it.quantity,
                        price = it.price,
                        discount = it.discount,
                        total = lineRes.taxableAmount,
                        taxConfigId = lp.taxConfigId,
                        taxCode = lp.code,
                        taxRate = lineRes.effectiveRate,
                        taxType = lineRes.taxType,
                        isTaxInclusive = lineRes.isInclusive,
                        isTaxExempt = lineRes.isExempt,
                        taxableAmount = lineRes.taxableAmount,
                        taxAmount = lineRes.taxAmount,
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
        val items = dao.getPurchaseInvoiceItems(inv.id).map {
            InvoiceItemDto(
                id = it.id,
                productId = it.productId,
                productUnitId = it.productUnitId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor,
                quantity = it.quantity,
                price = it.price,
                discount = it.discount,
                taxConfigId = it.taxConfigId,
                taxCode = it.taxCode,
                taxRate = it.taxRate,
                taxType = it.taxType,
                isTaxInclusive = it.isTaxInclusive,
                isTaxExempt = it.isTaxExempt,
                taxableAmount = it.taxableAmount,
                taxAmount = it.taxAmount,
                batchNo = it.batchNo,
                manufacturingDate = it.manufacturingDate,
                expiryDate = it.expiryDate
            )
        }
        val baseNet = if (inv.baseNetAmount > 0.0) inv.baseNetAmount else MoneyMath.toBase(inv.netAmount, inv.exchangeRate)
        val remaining = if (inv.paymentType == "credit" && inv.status == "posted") {
            MoneyMath.subtract(inv.netAmount, inv.paidAmount).coerceAtLeast(0.0)
        } else 0.0
        val effectiveTaxable = if (inv.taxableAmount > 0.0) inv.taxableAmount else MoneyMath.subtract(inv.netAmount, inv.taxAmount).coerceAtLeast(0.0)
        return PurchaseInvoiceDto(
            id = inv.id,
            invoiceNo = inv.invoiceNo,
            date = inv.date,
            supplierId = inv.supplierId,
            supplierName = sup?.name ?: "",
            warehouseId = inv.warehouseId,
            currencyId = inv.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = inv.exchangeRate,
            paymentType = inv.paymentType,
            status = inv.status,
            totalAmount = inv.totalAmount,
            discountTotal = inv.discountTotal,
            taxConfigId = inv.taxConfigId,
            taxCode = inv.taxCode,
            taxName = inv.taxName,
            taxRate = inv.taxRate,
            taxType = inv.taxType,
            taxCalculationMode = inv.taxCalculationMode,
            isTaxInclusive = inv.isTaxInclusive,
            isTaxExempt = inv.isTaxExempt,
            taxableAmount = effectiveTaxable,
            taxAmount = inv.taxAmount,
            netAmount = inv.netAmount,
            baseNetAmount = baseNet,
            paidAmount = inv.paidAmount,
            remainingAmount = remaining,
            financialPeriodId = inv.financialPeriodId,
            note = inv.note,
            items = items,
            branchId = inv.branchId
        )
    }

    suspend fun postPurchaseInvoice(invoiceId: Int): PurchaseInvoiceDto {
        db.withTransaction {
            val inv = dao.getPurchaseInvoiceById(invoiceId) ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
            if (inv.status == "posted") throw IllegalStateException("الفاتورة مرحلة مسبقاً")
            val wh = inventory.requireActiveWarehouse(inv.warehouseId)
            val items = dao.getPurchaseInvoiceItems(inv.id)
            if (items.isEmpty()) throw IllegalStateException("لا يمكن ترحيل فاتورة بدون أصناف")
            val period = requireOpenPeriod(inv.date)
            val (curr, fxRate) = resolveCurrencyAndRate(inv.currencyId, inv.exchangeRate)
            val isForeign = !curr.isDefault

            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val validatedQty = InventoryMath.requirePositivePrecision(item.quantity, prod.unitPrecision, "كمية الشراء (${prod.name})")
                val baseQty = MoneyMath.multiply(validatedQty, item.factor, 6)
                val stock = inventory.ensureStockWithUnits(item.productId, inv.warehouseId)
                val units = dao.getProductUnitsByStock(stock.id)

                val beforeQty = stock.quantity
                val currentWac = inventory.effectiveAvgCost(stock, units)
                val lineCostForeign = if (item.taxableAmount > 0.0 || item.isTaxInclusive) item.taxableAmount else item.total
                val lineNetBase = MoneyMath.toBase(lineCostForeign, fxRate)
                val incomingUnitCostBase = MoneyMath.divide(lineNetBase, baseQty, 6)
                val newWac = InventoryMath.computeWac(beforeQty, currentWac, baseQty, incomingUnitCostBase)
                val afterQty = MoneyMath.add(beforeQty, baseQty, 6)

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

            val subtotalForeign = if (inv.taxableAmount > 0.0 || inv.isTaxInclusive) {
                inv.taxableAmount.coerceAtLeast(0.0)
            } else {
                MoneyMath.subtract(inv.totalAmount, inv.discountTotal).coerceAtLeast(0.0)
            }
            val baseNet = MoneyMath.toBase(inv.netAmount, fxRate)
            val baseTax = MoneyMath.toBase(inv.taxAmount, fxRate)
            var baseInv = MoneyMath.toBase(subtotalForeign, fxRate)
            val diff = MoneyMath.subtract(baseNet, MoneyMath.add(baseInv, baseTax))
            if (!MoneyMath.isZero(diff)) {
                baseInv = MoneyMath.add(baseInv, diff)
            }

            if (inv.paymentType == "credit") {
                dao.getSupplierById(inv.supplierId)?.let { s ->
                    dao.updateSupplier(s.copy(currentBalance = MoneyMath.add(s.currentBalance, baseNet)))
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
                    exchangeRate = fxRate,
                    branchId = inv.branchId,
                    createdBy = "النظام",
                    postedAt = nowTimestamp()
                )
            ).toInt()
            val effBranchId = inv.branchId ?: wh.branchId
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name,
                    debit = baseInv, credit = 0.0,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = if (isForeign) subtotalForeign else 0.0, foreignCredit = 0.0,
                    invoiceNo = inv.invoiceNo, branchId = effBranchId, note = "توريد مخزون #${inv.invoiceNo}"
                )
            )
            if (MoneyMath.isPositive(baseTax)) {
                val itemTaxByAccBd = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (items.any { it.taxAmount > 0.0 }) {
                    val fxBd = MoneyMath.bdExact(fxRate)
                    for (it in items) {
                        if (!MoneyMath.isPositive(it.taxAmount)) continue
                        val accId = taxEngine.resolveTaxAccountId(it.taxConfigId ?: inv.taxConfigId, false) ?: fallbackTaxInAcc.id
                        val cur = itemTaxByAccBd[accId] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
                        val tForeignBd = MoneyMath.bdExact(it.taxAmount)
                        itemTaxByAccBd[accId] = cur.first.add(tForeignBd.multiply(fxBd)) to cur.second.add(tForeignBd)
                    }
                }
                val itemTaxByAcc = linkedMapOf<Int, Pair<Double, Double>>()
                if (itemTaxByAccBd.isEmpty()) {
                    val accId = taxEngine.resolveTaxAccountId(inv.taxConfigId, false) ?: fallbackTaxInAcc.id
                    itemTaxByAcc[accId] = baseTax to inv.taxAmount
                } else {
                    var groupedSumBd = BigDecimal.ZERO
                    for ((accId, raw) in itemTaxByAccBd) {
                        val b = MoneyMath.round2(raw.first)
                        groupedSumBd = groupedSumBd.add(b)
                        itemTaxByAcc[accId] = b.toDouble() to MoneyMath.round2Double(raw.second)
                    }
                    val taxDiff = MoneyMath.subtract(baseTax, MoneyMath.round2Double(groupedSumBd))
                    if (!MoneyMath.isZero(taxDiff)) {
                        val firstKey = itemTaxByAcc.keys.first()
                        val firstVal = itemTaxByAcc[firstKey]!!
                        itemTaxByAcc[firstKey] = MoneyMath.add(firstVal.first, taxDiff) to firstVal.second
                    }
                }
                for ((accId, amounts) in itemTaxByAcc) {
                    if (!MoneyMath.isPositive(amounts.first)) continue
                    val acc = accountsById[accId] ?: fallbackTaxInAcc
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = amounts.first, credit = 0.0,
                            currencyId = curr.id, exchangeRate = fxRate,
                            foreignDebit = if (isForeign) amounts.second else 0.0, foreignCredit = 0.0,
                            invoiceNo = inv.invoiceNo, branchId = effBranchId, note = "${inv.taxName.ifBlank { "ضريبة مدخلات" }} #${inv.invoiceNo}"
                        )
                    )
                }
            }
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = creditAcc.id, accountCode = creditAcc.code, accountName = creditAcc.name,
                    debit = 0.0, credit = baseNet,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = 0.0, foreignCredit = if (isForeign) inv.netAmount else 0.0,
                    supplierId = inv.supplierId, invoiceNo = inv.invoiceNo, branchId = effBranchId, note = "مستحق فاتورة مشتريات #${inv.invoiceNo}"
                )
            )

            val paidAmt = if (inv.paymentType == "credit") 0.0 else inv.netAmount
            dao.updatePurchaseInvoice(
                inv.copy(
                    status = "posted",
                    currencyId = curr.id,
                    exchangeRate = fxRate,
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
            if (existing?.status == "posted" || existing?.status == "reversed") {
                throw IllegalStateException("لا يمكن تعديل مردود مشتريات مرحل")
            }
        }
        val dateStr = dto.date.ifBlank { today() }
        val (curr, fxRate) = resolveCurrencyAndRate(dto.currencyId, dto.exchangeRate)
        val no = if (dto.id > 0) {
            dao.getPurchaseReturnById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_return", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_return", 101)
        }
        val decimals = curr.decimalPlaces.coerceIn(0, 4)
        val sup = dao.getSupplierById(dto.supplierId)
        val partnerIsExempt = sup?.isTaxExempt == true
        val refPurchase = if (dto.purchaseId > 0) dao.getPurchaseInvoiceById(dto.purchaseId) else null
        val origItems = if (refPurchase != null) dao.getPurchaseInvoiceItems(refPurchase.id) else emptyList()

        val hasExplicitHeaderTax = dto.taxConfigId != null || !dto.taxCode.isNullOrBlank() ||
            dto.taxRate != null || dto.isTaxInclusive != null || dto.isTaxExempt != null
        val headerProfile = if (hasExplicitHeaderTax || refPurchase == null || partnerIsExempt) {
            taxEngine.resolveHeaderProfile(
                documentDate = dateStr,
                requestedTaxConfigId = dto.taxConfigId ?: refPurchase?.taxConfigId,
                requestedTaxCode = dto.taxCode ?: refPurchase?.taxCode,
                requestedRate = dto.taxRate ?: refPurchase?.taxRate,
                requestedInclusive = dto.isTaxInclusive ?: refPurchase?.isTaxInclusive,
                requestedExempt = dto.isTaxExempt ?: refPurchase?.isTaxExempt,
                partnerIsTaxExempt = partnerIsExempt
            )
        } else {
            ResolvedTaxProfile(
                taxConfigId = refPurchase.taxConfigId,
                code = refPurchase.taxCode,
                name = refPurchase.taxName,
                rate = refPurchase.taxRate,
                taxType = refPurchase.taxType,
                calculationMode = refPurchase.taxCalculationMode,
                isInclusive = refPurchase.isTaxInclusive,
                isExempt = refPurchase.isTaxExempt,
                salesAccountId = taxEngine.resolveTaxAccountId(refPurchase.taxConfigId, true),
                purchaseAccountId = taxEngine.resolveTaxAccountId(refPurchase.taxConfigId, false)
            )
        }

        val computedLines = mutableListOf<Triple<InvoiceItemDto, com.example.util.LineTaxResult, ResolvedTaxProfile>>()
        var sumTaxableBd = BigDecimal.ZERO
        var sumTaxBd = BigDecimal.ZERO
        var sumNetBd = BigDecimal.ZERO

        for (it in dto.items) {
            val prod = dao.getProductById(it.productId) ?: throw IllegalStateException("الصنف غير موجود")
            val validatedQty = InventoryMath.requirePositivePrecision(it.quantity, prod.unitPrecision, "كمية مردود الشراء (${prod.name})")
            val origItem = origItems.firstOrNull { o -> o.productId == it.productId }

            val useProportionalFromOrig = !partnerIsExempt && !headerProfile.isExempt && !prod.isTaxExempt &&
                it.isTaxExempt != true && it.taxConfigId == null && it.taxRate == null && it.isTaxInclusive == null &&
                origItem != null

            val (lineRes, lp) = if (useProportionalFromOrig && origItem != null) {
                val origTaxable = if (origItem.taxableAmount > 0.0 || origItem.isTaxInclusive) {
                    origItem.taxableAmount
                } else {
                    MoneyMath.subtract(MoneyMath.multiply(origItem.quantity, origItem.price), origItem.discount)
                }
                val res = com.example.util.TaxMath.computeProportionalReturnLine(
                    returnQuantity = validatedQty,
                    returnUnitPrice = it.price,
                    originalQuantity = origItem.quantity,
                    originalTaxableAmount = origTaxable,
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
                    purchaseAccountId = taxEngine.resolveTaxAccountId(origItem.taxConfigId, false)
                )
                res to prof
            } else {
                val (agg, profs) = taxEngine.computeInvoiceLinesTax(
                    documentDate = dateStr,
                    headerProfile = headerProfile,
                    partnerIsTaxExempt = partnerIsExempt,
                    items = listOf(it.copy(quantity = validatedQty, discount = 0.0))
                )
                agg.lines.first() to profs.first()
            }

            sumTaxableBd = sumTaxableBd.add(MoneyMath.bdExact(lineRes.taxableAmount))
            sumTaxBd = sumTaxBd.add(MoneyMath.bdExact(lineRes.taxAmount))
            sumNetBd = sumNetBd.add(MoneyMath.bdExact(lineRes.netAmount))
            computedLines.add(Triple(it.copy(quantity = validatedQty), lineRes, lp))
        }

        val sumTaxable = MoneyMath.round(sumTaxableBd.toDouble(), decimals)
        val sumTax = MoneyMath.round(sumTaxBd.toDouble(), decimals)
        val sumNet = MoneyMath.round(sumNetBd.toDouble(), decimals)
        val baseNet = MoneyMath.toBase(sumNet, fxRate)
        val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
        val whBranchId = dto.branchId
            ?: dao.getWarehouses().firstOrNull { it.id == dto.warehouseId }?.branchId
            ?: refPurchase?.branchId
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
                exchangeRate = fxRate,
                paymentType = dto.paymentType,
                status = "draft",
                totalAmount = sumTaxable,
                taxConfigId = headerProfile.taxConfigId,
                taxCode = headerProfile.code,
                taxName = headerProfile.name,
                taxRate = headerProfile.rate,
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
                dao.insertPurchaseReturnItem(
                    PurchaseReturnItemEntity(
                        purchaseReturnId = savedId,
                        productId = it.productId,
                        productUnitId = it.productUnitId,
                        productName = it.productName.ifBlank { prod.name },
                        unitName = it.unitName.ifBlank { "حبة" },
                        factor = if (it.factor > 0) it.factor else 1.0,
                        quantity = it.quantity,
                        price = it.price,
                        total = lineRes.taxableAmount,
                        taxConfigId = lp.taxConfigId,
                        taxCode = lp.code,
                        taxRate = lineRes.effectiveRate,
                        taxType = lineRes.taxType,
                        isTaxInclusive = lineRes.isInclusive,
                        isTaxExempt = lineRes.isExempt,
                        taxableAmount = lineRes.taxableAmount,
                        taxAmount = lineRes.taxAmount,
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
        val items = dao.getPurchaseReturnItems(pr.id).map {
            InvoiceItemDto(
                id = it.id,
                productId = it.productId,
                productUnitId = it.productUnitId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor,
                quantity = it.quantity,
                price = it.price,
                taxConfigId = it.taxConfigId,
                taxCode = it.taxCode,
                taxRate = it.taxRate,
                taxType = it.taxType,
                isTaxInclusive = it.isTaxInclusive,
                isTaxExempt = it.isTaxExempt,
                taxableAmount = it.taxableAmount,
                taxAmount = it.taxAmount,
                batchId = it.batchId,
                batchNo = it.batchNo,
                expiryDate = it.expiryDate
            )
        }
        val baseNet = if (pr.baseNetAmount > 0.0) pr.baseNetAmount else MoneyMath.toBase(pr.netAmount, pr.exchangeRate)
        val effectiveTaxable = if (pr.taxableAmount > 0.0) pr.taxableAmount else pr.totalAmount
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
            exchangeRate = pr.exchangeRate,
            paymentType = pr.paymentType,
            status = pr.status,
            totalAmount = pr.totalAmount,
            taxConfigId = pr.taxConfigId,
            taxCode = pr.taxCode,
            taxName = pr.taxName,
            taxRate = pr.taxRate,
            taxType = pr.taxType,
            taxCalculationMode = pr.taxCalculationMode,
            isTaxInclusive = pr.isTaxInclusive,
            isTaxExempt = pr.isTaxExempt,
            taxableAmount = effectiveTaxable,
            taxAmount = pr.taxAmount,
            netAmount = pr.netAmount,
            baseNetAmount = baseNet,
            financialPeriodId = pr.financialPeriodId,
            note = pr.note,
            items = items,
            branchId = pr.branchId
        )
    }

    suspend fun postPurchaseReturn(id: Int): PurchaseReturnDto {
        val policy = inventory.ensurePolicy()
        db.withTransaction {
            val pr = dao.getPurchaseReturnById(id) ?: throw IllegalStateException("مردود المشتريات غير موجود")
            if (pr.status == "posted") throw IllegalStateException("المردود مرحل مسبقاً")
            val wh = inventory.requireActiveWarehouse(pr.warehouseId)
            val effBranchId = pr.branchId ?: wh.branchId
            val period = requireOpenPeriod(pr.date)
            val (curr, fxRate) = resolveCurrencyAndRate(pr.currencyId, pr.exchangeRate)
            val isForeign = !curr.isDefault

            val items = dao.getPurchaseReturnItems(pr.id)
            var totalRemovedInventoryCostBd = BigDecimal.ZERO
            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val baseQty = MoneyMath.multiply(item.quantity, item.factor, 6)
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
                val afterQty = MoneyMath.subtract(beforeQty, baseQty, 6)
                val wac = inventory.effectiveAvgCost(stock, units)
                dao.updateProductStock(stock.copy(quantity = afterQty, avgCostBase = wac, updatedAt = nowTimestamp()))

                if (allocations.isNotEmpty()) {
                    var running = beforeQty
                    for (alloc in allocations) {
                        val uCost = if (alloc.unitCostBase > 0.000001) alloc.unitCostBase else wac
                        val lineCost = InventoryMath.computeLineValue(alloc.allocatedQtyBase, uCost)
                        totalRemovedInventoryCostBd = totalRemovedInventoryCostBd.add(MoneyMath.bdExact(lineCost))
                        val stepAfter = MoneyMath.subtract(running, alloc.allocatedQtyBase, 6)
                        dao.insertStockMovement(
                            StockMovementEntity(
                                productId = item.productId,
                                warehouseId = pr.warehouseId,
                                date = pr.date,
                                movementType = "PURCHASE_RETURN_OUT",
                                referenceType = "PURCHASE_RETURN",
                                referenceId = pr.id,
                                quantityBaseOut = alloc.allocatedQtyBase,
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
                    totalRemovedInventoryCostBd = totalRemovedInventoryCostBd.add(MoneyMath.bdExact(lineCost))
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
            val totalRemovedInventoryCost = MoneyMath.round2Double(totalRemovedInventoryCostBd)
            val taxableForeign = if (pr.taxableAmount > 0.0 || pr.isTaxInclusive) {
                pr.taxableAmount.coerceAtLeast(0.0)
            } else {
                pr.totalAmount.coerceAtLeast(0.0)
            }
            val baseNet = MoneyMath.toBase(pr.netAmount, fxRate)
            val baseTax = MoneyMath.toBase(pr.taxAmount, fxRate)
            var baseTotal = MoneyMath.toBase(taxableForeign, fxRate)
            val diff = MoneyMath.subtract(baseNet, MoneyMath.add(baseTotal, baseTax))
            if (!MoneyMath.isZero(diff)) {
                baseTotal = MoneyMath.add(baseTotal, diff)
            }

            if (pr.paymentType == "credit") {
                dao.getSupplierById(pr.supplierId)?.let { s ->
                    dao.updateSupplier(s.copy(currentBalance = MoneyMath.subtract(s.currentBalance, baseNet)))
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
                    exchangeRate = fxRate,
                    branchId = effBranchId,
                    createdBy = "النظام",
                    postedAt = nowTimestamp()
                )
            ).toInt()
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = debitAcc.id, accountCode = debitAcc.code, accountName = debitAcc.name,
                    debit = baseNet, credit = 0.0,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = if (isForeign) pr.netAmount else 0.0, foreignCredit = 0.0,
                    supplierId = pr.supplierId, invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "تسوية مردود مشتريات"
                )
            )
            if (MoneyMath.isPositive(totalRemovedInventoryCost)) {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name,
                        debit = 0.0, credit = totalRemovedInventoryCost,
                        invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "صرف مخزون بمردود المشتريات #${pr.invoiceNo}"
                    )
                )
                val priceVariance = MoneyMath.subtract(baseTotal, totalRemovedInventoryCost)
                if (priceVariance > 0.005) {
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = prAcc.id, accountCode = prAcc.code, accountName = prAcc.name,
                            debit = 0.0, credit = priceVariance,
                            invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "فارق سعر مردود مشتريات"
                        )
                    )
                } else if (priceVariance < -0.005) {
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = prAcc.id, accountCode = prAcc.code, accountName = prAcc.name,
                            debit = abs(priceVariance), credit = 0.0,
                            invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "فارق تكلفة مردود مشتريات"
                        )
                    )
                }
            } else {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = prAcc.id, accountCode = prAcc.code, accountName = prAcc.name,
                        debit = 0.0, credit = baseTotal,
                        currencyId = curr.id, exchangeRate = fxRate,
                        foreignDebit = 0.0, foreignCredit = if (isForeign) taxableForeign else 0.0,
                        invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "مردود مشتريات"
                    )
                )
            }
            if (MoneyMath.isPositive(baseTax)) {
                val itemTaxByAccBd = linkedMapOf<Int, Pair<BigDecimal, BigDecimal>>()
                if (items.any { it.taxAmount > 0.0 }) {
                    val fxBd = MoneyMath.bdExact(fxRate)
                    for (it in items) {
                        if (!MoneyMath.isPositive(it.taxAmount)) continue
                        val accId = taxEngine.resolveTaxAccountId(it.taxConfigId ?: pr.taxConfigId, false) ?: fallbackTaxInAcc.id
                        val cur = itemTaxByAccBd[accId] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
                        val tForeignBd = MoneyMath.bdExact(it.taxAmount)
                        itemTaxByAccBd[accId] = cur.first.add(tForeignBd.multiply(fxBd)) to cur.second.add(tForeignBd)
                    }
                }
                val itemTaxByAcc = linkedMapOf<Int, Pair<Double, Double>>()
                if (itemTaxByAccBd.isEmpty()) {
                    val accId = taxEngine.resolveTaxAccountId(pr.taxConfigId, false) ?: fallbackTaxInAcc.id
                    itemTaxByAcc[accId] = baseTax to pr.taxAmount
                } else {
                    var groupedSumBd = BigDecimal.ZERO
                    for ((accId, raw) in itemTaxByAccBd) {
                        val b = MoneyMath.round2(raw.first)
                        groupedSumBd = groupedSumBd.add(b)
                        itemTaxByAcc[accId] = b.toDouble() to MoneyMath.round2Double(raw.second)
                    }
                    val taxDiff = MoneyMath.subtract(baseTax, MoneyMath.round2Double(groupedSumBd))
                    if (!MoneyMath.isZero(taxDiff)) {
                        val firstKey = itemTaxByAcc.keys.first()
                        val firstVal = itemTaxByAcc[firstKey]!!
                        itemTaxByAcc[firstKey] = MoneyMath.add(firstVal.first, taxDiff) to firstVal.second
                    }
                }
                for ((accId, amounts) in itemTaxByAcc) {
                    if (!MoneyMath.isPositive(amounts.first)) continue
                    val acc = accountsById[accId] ?: fallbackTaxInAcc
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = 0.0, credit = amounts.first,
                            currencyId = curr.id, exchangeRate = fxRate,
                            foreignDebit = 0.0, foreignCredit = if (isForeign) amounts.second else 0.0,
                            invoiceNo = pr.invoiceNo, branchId = effBranchId, note = "عكس ضريبة المدخلات (${pr.taxName.ifBlank { acc.name }})"
                        )
                    )
                }
            }

            dao.updatePurchaseReturn(pr.copy(status = "posted", branchId = effBranchId, currencyId = curr.id, exchangeRate = fxRate, baseNetAmount = baseNet, financialPeriodId = period.id))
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
