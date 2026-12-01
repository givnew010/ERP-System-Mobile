package com.example.data.server

import com.example.data.local.*
import com.example.data.network.*
import com.example.security.AuditSanitizer
import com.example.security.PasswordHasher
import com.example.ui.defaultAccountantPermissions
import com.example.ui.defaultAllPermissions
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class AccountingEngine(private val db: AppDatabase) {
    private val dao = db.dao()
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

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun nowTimestamp(): String =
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
        else -> dao.getSequence(name)?.currentNo
    }

    private fun defaultStartNo(name: String): Int = when (name) {
        "product" -> 1001
        "sales_invoice", "sales_return", "purchase_invoice", "purchase_return", "adjustment" -> 101
        else -> 1
    }

    suspend fun peekNextNo(name: String, startAt: Int = defaultStartNo(name)): Int {
        val lastSaved = currentMaxNo(name)
        return if (lastSaved != null) lastSaved + 1 else startAt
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
        adjustment = peekNextNo("adjustment")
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

    suspend fun ensureSeeded() {
        if (dao.getAccounts().isNotEmpty()) return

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
                name = "المستودع الرئيسي",
                address = "الحي الصناعي الثاني - الرياض",
                phone = "0118765432",
                branchId = branchId
            )
        ).toInt()
        dao.insertWarehouse(
            WarehouseEntity(
                no = 2,
                name = "مستودع المعرض",
                address = "طريق الملك فهد",
                phone = "0112349900",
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
                ProductStockEntity(productId = pid, warehouseId = whMainId, quantity = qty)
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

        // Opening Capital Entry
        val cashAcc = dao.getAccountBySystemKey("CASH")!!
        val capAcc = dao.getAccounts().first { it.code == "5101" }
        val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
        val jeInit = dao.insertJournalEntry(
            JournalEntryEntity(
                date = today(),
                description = "قيد الأرصدة الافتتاحية ورأس المال",
                sourceType = "OPENING",
                sourceId = 1
            )
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = 50000.0, credit = 0.0, note = "رصيد افتتاحي للصندوق"))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = 24480.0, credit = 0.0, note = "قيمة المخزون الافتتاحي"))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeInit, accountId = capAcc.id, accountCode = capAcc.code, accountName = capAcc.name, debit = 0.0, credit = 74480.0, note = "رأس مال التأسيس"))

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

        audit("System", "SEED", "تم تهيئة قاعدة البيانات والشجرة المحاسبية بنجاح")
    }

    suspend fun getDashboardSummary(): DashboardSummaryDto {
        val sales = dao.getSalesInvoices().filter { it.status == "posted" }
        val purchases = dao.getPurchaseInvoices().filter { it.status == "posted" }
        val sReturns = dao.getSalesReturns().filter { it.status == "posted" }
        val pReturns = dao.getPurchaseReturns().filter { it.status == "posted" }
        val stocks = dao.getAllProductStocks()
        val pUnits = dao.getAllProductUnits()

        val inventoryVal = stocks.sumOf { st ->
            val u = pUnits.firstOrNull { it.productStockId == st.id && it.isBaseUnit }
                ?: pUnits.firstOrNull { it.productStockId == st.id }
            st.quantity * (u?.costPrice ?: 0.0)
        }
        val cashAcc = dao.getAccountBySystemKey("CASH")
        val cashBal = if (cashAcc != null) {
            val lines = dao.getAllJournalLines().filter { it.accountId == cashAcc.id }
            lines.sumOf { it.debit - it.credit }
        } else 0.0

        return DashboardSummaryDto(
            totalSales = sales.sumOf { it.netAmount },
            postedSalesCount = sales.size,
            totalPurchases = purchases.sumOf { it.netAmount },
            postedPurchasesCount = purchases.size,
            totalSalesReturns = sReturns.sumOf { it.netAmount },
            totalPurchaseReturns = pReturns.sumOf { it.netAmount },
            inventoryValue = inventoryVal,
            cashBalance = cashBal,
            productsCount = dao.getProducts().size,
            customersCount = dao.getCustomers().size,
            suppliersCount = dao.getSuppliers().size,
            lowStockCount = stocks.count { it.quantity <= 5.0 }
        )
    }

    suspend fun getProductsDto(): List<ProductDto> {
        val products = dao.getProducts()
        val categories = dao.getCategories().associateBy { it.id }
        val warehouses = dao.getWarehouses().associateBy { it.id }
        val units = dao.getUnits().associateBy { it.id }
        val stocks = dao.getAllProductStocks()
        val pUnits = dao.getAllProductUnits()

        return products.map { p ->
            val stock = stocks.firstOrNull { it.productId == p.id }
            val wh = stock?.let { warehouses[it.warehouseId] }
            val unitDtos = if (stock != null) {
                pUnits.filter { it.productStockId == stock.id }.map { pu ->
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

            ProductDto(
                id = p.id,
                no = p.no,
                name = p.name,
                barcode = p.barcode,
                categoryId = p.categoryId,
                categoryName = categories[p.categoryId]?.name ?: "",
                warehouseId = stock?.warehouseId ?: 1,
                warehouseName = wh?.name ?: "المستودع الرئيسي",
                productStockId = stock?.id ?: 0,
                currentQuantity = stock?.quantity ?: 0.0,
                isStopped = p.isStopped,
                expiryDate = p.expiryDate,
                notes = p.notes,
                units = unitDtos
            )
        }
    }

    suspend fun saveProduct(dto: ProductDto): ProductDto {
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
                    name = dto.name,
                    barcode = dto.barcode,
                    categoryId = dto.categoryId,
                    isStopped = dto.isStopped,
                    expiryDate = dto.expiryDate,
                    notes = dto.notes
                )
            )
            dto.id
        } else {
            dao.insertProduct(
                ProductEntity(
                    no = no,
                    name = dto.name,
                    barcode = dto.barcode,
                    categoryId = dto.categoryId,
                    isStopped = dto.isStopped,
                    expiryDate = dto.expiryDate,
                    notes = dto.notes
                )
            ).toInt()
        }

        val whId = if (dto.warehouseId > 0) dto.warehouseId else 1
        var stock = dao.getStock(pid, whId)
        val stockId = if (stock == null) {
            dao.insertProductStock(ProductStockEntity(productId = pid, warehouseId = whId, quantity = dto.currentQuantity)).toInt()
        } else {
            if (dto.id == 0) {
                dao.updateProductStock(stock.copy(quantity = dto.currentQuantity))
            }
            stock.id
        }

        dao.deleteProductUnitsByStock(stockId)
        val unitsToSave = if (dto.units.isNotEmpty()) dto.units else listOf(
            ProductUnitDto(unitId = 1, isBaseUnit = true, factor = 1.0, salePrice = 100.0, purchasePrice = 70.0, costPrice = 70.0)
        )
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
        audit("Product", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ المنتج: ${dto.name}")
        return getProductsDto().first { it.id == pid }
    }

    suspend fun saveSalesInvoice(dto: SalesInvoiceDto): SalesInvoiceDto {
        if (dto.id > 0) {
            val existing = dao.getSalesInvoiceById(dto.id)
            if (existing?.status == "posted") throw IllegalStateException("لا يمكن تعديل فاتورة مبيعات مرحلة")
        }
        val no = if (dto.id > 0) {
            dao.getSalesInvoiceById(dto.id)?.no ?: if (dto.no > 0) dto.no else nextSeq("sales_invoice", 101)
        } else {
            if (dto.no > 0) dto.no else nextSeq("sales_invoice", 101)
        }
        val totalAmount = dto.items.sumOf { it.quantity * it.price }
        val discountTotal = dto.items.sumOf { it.discount }
        val taxable = (totalAmount - discountTotal).coerceAtLeast(0.0)
        val taxAmount = ((taxable * 0.15) * 100).toLong() / 100.0
        val netAmount = ((taxable + taxAmount) * 100).toLong() / 100.0

        val whBranchId = dao.getWarehouses().firstOrNull { it.id == dto.warehouseId }?.branchId ?: dto.branchId ?: 1
        val entity = InvoiceSalesEntity(
            id = dto.id,
            no = no,
            date = dto.date.ifBlank { today() },
            paymentType = dto.paymentType,
            status = "draft",
            customerId = dto.customerId,
            warehouseId = dto.warehouseId,
            currencyId = dto.currencyId,
            branchId = whBranchId,
            totalAmount = totalAmount,
            discountTotal = discountTotal,
            taxAmount = taxAmount,
            netAmount = netAmount,
            note = dto.note
        )
        val invId = if (dto.id > 0) {
            dao.updateSalesInvoice(entity)
            dao.deleteSalesInvoiceItems(dto.id)
            dto.id
        } else {
            dao.insertSalesInvoice(entity).toInt()
        }

        for (item in dto.items) {
            val stockId = if (item.productStockId > 0) item.productStockId else {
                dao.getStock(item.productId, dto.warehouseId)?.id
                    ?: dao.insertProductStock(ProductStockEntity(productId = item.productId, warehouseId = dto.warehouseId, quantity = 0.0)).toInt()
            }
            dao.insertSalesInvoiceItem(
                InvoiceSalesItemEntity(
                    invoiceId = invId,
                    productStockId = stockId,
                    productId = item.productId,
                    productName = item.productName,
                    unitName = item.unitName.ifBlank { "حبة" },
                    factor = if (item.factor > 0) item.factor else 1.0,
                    quantity = item.quantity,
                    price = item.price,
                    discount = item.discount
                )
            )
        }
        audit("InvoiceSales", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ فاتورة مبيعات رقم $no")
        return getSalesInvoiceDto(invId)
    }

    suspend fun getSalesInvoiceDto(id: Int): SalesInvoiceDto {
        val inv = dao.getSalesInvoiceById(id) ?: throw IllegalStateException("الفاتورة غير موجودة")
        val cust = inv.customerId?.let { dao.getCustomerById(it) }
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
                discount = it.discount
            )
        }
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
            totalAmount = inv.totalAmount,
            discountTotal = inv.discountTotal,
            taxAmount = inv.taxAmount,
            netAmount = inv.netAmount,
            note = inv.note,
            items = items,
            branchId = inv.branchId
        )
    }

    suspend fun postSalesInvoice(invoiceId: Int): SalesInvoiceDto {
        val inv = dao.getSalesInvoiceById(invoiceId) ?: throw IllegalStateException("فاتورة المبيعات غير موجودة")
        if (inv.status == "posted") throw IllegalStateException("الفاتورة مرحلة مسبقاً")
        val items = dao.getSalesInvoiceItems(inv.id)
        if (items.isEmpty()) throw IllegalStateException("لا يمكن ترحيل فاتورة بدون أصناف")

        var totalCost = 0.0
        for (item in items) {
            val baseQty = item.quantity * item.factor
            val stock = dao.getProductStockById(item.productStockId)
                ?: dao.getStock(item.productId, inv.warehouseId)
                ?: continue
            val beforeQty = stock.quantity
            val afterQty = beforeQty - baseQty
            dao.updateProductStock(stock.copy(quantity = afterQty))

            val baseUnit = dao.getProductUnitsByStock(stock.id).firstOrNull { it.isBaseUnit }
            val unitCost = baseUnit?.costPrice ?: 0.0
            val lineCost = unitCost * baseQty
            totalCost += lineCost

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
                    unitCostBase = unitCost,
                    totalCost = lineCost,
                    note = "ترحيل فاتورة مبيعات #${inv.no}"
                )
            )
        }

        if (inv.paymentType == "credit" && inv.customerId != null) {
            val cust = dao.getCustomerById(inv.customerId)
            if (cust != null) {
                dao.updateCustomer(cust.copy(currentBalance = cust.currentBalance + inv.netAmount))
            }
        }

        val debitKey = when (inv.paymentType) {
            "cash" -> "CASH"
            "transfer" -> "BANK"
            else -> "AR"
        }
        val debitAcc = dao.getAccountBySystemKey(debitKey)!!
        val revAcc = dao.getAccountBySystemKey("REVENUE")!!
        val taxOutAcc = dao.getAccountBySystemKey("TAX_OUTPUT")!!
        val cogsAcc = dao.getAccountBySystemKey("COGS")!!
        val invAcc = dao.getAccountBySystemKey("INVENTORY")!!

        val jeId = dao.insertJournalEntry(
            JournalEntryEntity(
                date = inv.date,
                description = "قيد ترحيل فاتورة مبيعات رقم ${inv.no}",
                sourceType = "INVOICE_SALES",
                sourceId = inv.id
            )
        ).toInt()

        val subtotal = (inv.totalAmount - inv.discountTotal).coerceAtLeast(0.0)
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = debitAcc.id, accountCode = debitAcc.code, accountName = debitAcc.name, debit = inv.netAmount, credit = 0.0, customerId = inv.customerId, invoiceNo = inv.no, note = "فاتورة مبيعات #${inv.no}"))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = revAcc.id, accountCode = revAcc.code, accountName = revAcc.name, debit = 0.0, credit = subtotal, invoiceNo = inv.no, note = "إيراد مبيعات #${inv.no}"))
        if (inv.taxAmount > 0) {
            dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = 0.0, credit = inv.taxAmount, invoiceNo = inv.no, note = "ضريبة قيمة مضافة"))
        }
        if (totalCost > 0) {
            dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = cogsAcc.id, accountCode = cogsAcc.code, accountName = cogsAcc.name, debit = totalCost, credit = 0.0, invoiceNo = inv.no, note = "تكلفة المبيعات"))
            dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = 0.0, credit = totalCost, invoiceNo = inv.no, note = "صرف مخزون"))
        }

        dao.updateSalesInvoice(inv.copy(status = "posted"))
        audit("InvoiceSales", "POST", "ترحيل فاتورة مبيعات رقم ${inv.no} بقيمة ${inv.netAmount}")
        return getSalesInvoiceDto(inv.id)
    }

    suspend fun saveSalesReturn(dto: SalesReturnDto): SalesReturnDto {
        val no = if (dto.id > 0) {
            dao.getSalesReturnById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("sales_return", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("sales_return", 101)
        }
        val totalAmount = dto.items.sumOf { (it.quantity * it.price) - it.discount }
        val taxAmount = ((totalAmount * 0.15) * 100).toLong() / 100.0
        val netAmount = ((totalAmount + taxAmount) * 100).toLong() / 100.0
        val entity = SalesReturnEntity(
            id = dto.id,
            invoiceNo = no,
            date = dto.date.ifBlank { today() },
            saleId = dto.saleId,
            customerId = dto.customerId,
            warehouseId = dto.warehouseId,
            currencyId = dto.currencyId,
            paymentType = dto.paymentType,
            status = "draft",
            totalAmount = totalAmount,
            taxAmount = taxAmount,
            netAmount = netAmount,
            note = dto.note
        )
        val id = if (dto.id > 0) {
            dao.updateSalesReturn(entity)
            dao.deleteSalesReturnItems(dto.id)
            dto.id
        } else {
            dao.insertSalesReturn(entity).toInt()
        }
        for (it in dto.items) {
            dao.insertSalesReturnItem(
                SalesReturnItemEntity(
                    salesReturnId = id,
                    productId = it.productId,
                    productStockId = it.productStockId,
                    productName = it.productName,
                    unitName = it.unitName.ifBlank { "حبة" },
                    factor = if (it.factor > 0) it.factor else 1.0,
                    quantity = it.quantity,
                    price = it.price,
                    total = it.quantity * it.price
                )
            )
        }
        audit("SalesReturn", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ مردود مبيعات رقم $no")
        return getSalesReturnDto(id)
    }

    suspend fun getSalesReturnDto(id: Int): SalesReturnDto {
        val sr = dao.getSalesReturnById(id) ?: throw IllegalStateException("مردود المبيعات غير موجود")
        val cust = dao.getCustomerById(sr.customerId)
        val refInv = dao.getSalesInvoiceById(sr.saleId)
        val items = dao.getSalesReturnItems(sr.id).map {
            InvoiceItemDto(
                id = it.id,
                productStockId = it.productStockId,
                productId = it.productId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor,
                quantity = it.quantity,
                price = it.price
            )
        }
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
            paymentType = sr.paymentType,
            status = sr.status,
            totalAmount = sr.totalAmount,
            taxAmount = sr.taxAmount,
            netAmount = sr.netAmount,
            note = sr.note,
            items = items
        )
    }

    suspend fun postSalesReturn(id: Int): SalesReturnDto {
        val sr = dao.getSalesReturnById(id) ?: throw IllegalStateException("مردود المبيعات غير موجود")
        if (sr.status == "posted") throw IllegalStateException("المردود مرحل مسبقاً")
        val items = dao.getSalesReturnItems(sr.id)
        for (item in items) {
            val baseQty = item.quantity * item.factor
            val stock = dao.getStock(item.productId, sr.warehouseId)
                ?: dao.insertProductStock(ProductStockEntity(productId = item.productId, warehouseId = sr.warehouseId, quantity = 0.0)).let {
                    dao.getProductStockById(it.toInt())!!
                }
            val beforeQty = stock.quantity
            val afterQty = beforeQty + baseQty
            dao.updateProductStock(stock.copy(quantity = afterQty))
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
                    note = "ترحيل مردود مبيعات #${sr.invoiceNo}"
                )
            )
        }
        if (sr.paymentType == "credit") {
            dao.getCustomerById(sr.customerId)?.let { c ->
                dao.updateCustomer(c.copy(currentBalance = c.currentBalance - sr.netAmount))
            }
        }
        val creditKey = when (sr.paymentType) {
            "cash" -> "CASH"
            "transfer" -> "BANK"
            else -> "AR"
        }
        val creditAcc = dao.getAccountBySystemKey(creditKey)!!
        val srAcc = dao.getAccountBySystemKey("SALES_RETURN")!!
        val taxOutAcc = dao.getAccountBySystemKey("TAX_OUTPUT")!!

        val jeId = dao.insertJournalEntry(
            JournalEntryEntity(date = sr.date, description = "ترحيل مردود مبيعات #${sr.invoiceNo}", sourceType = "SALES_RETURN", sourceId = sr.id)
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = srAcc.id, accountCode = srAcc.code, accountName = srAcc.name, debit = sr.totalAmount, credit = 0.0, invoiceNo = sr.invoiceNo, note = "مردود مبيعات"))
        if (sr.taxAmount > 0) {
            dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = sr.taxAmount, credit = 0.0, invoiceNo = sr.invoiceNo, note = "عكس ضريبة المخرجات"))
        }
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = creditAcc.id, accountCode = creditAcc.code, accountName = creditAcc.name, debit = 0.0, credit = sr.netAmount, customerId = sr.customerId, invoiceNo = sr.invoiceNo, note = "تسوية مردود مبيعات"))

        dao.updateSalesReturn(sr.copy(status = "posted"))
        audit("SalesReturn", "POST", "ترحيل مردود مبيعات #${sr.invoiceNo}")
        return getSalesReturnDto(sr.id)
    }

    suspend fun savePurchaseInvoice(dto: PurchaseInvoiceDto): PurchaseInvoiceDto {
        if (dto.id > 0) {
            val existing = dao.getPurchaseInvoiceById(dto.id)
            if (existing?.status == "posted") throw IllegalStateException("لا يمكن تعديل فاتورة مشتريات مرحلة")
        }
        val no = if (dto.id > 0) {
            dao.getPurchaseInvoiceById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_invoice", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_invoice", 101)
        }
        val totalAmount = dto.items.sumOf { it.quantity * it.price }
        val discountTotal = dto.items.sumOf { it.discount }
        val taxable = (totalAmount - discountTotal).coerceAtLeast(0.0)
        val taxAmount = ((taxable * 0.15) * 100).toLong() / 100.0
        val netAmount = ((taxable + taxAmount) * 100).toLong() / 100.0

        val whBranchId = dao.getWarehouses().firstOrNull { it.id == dto.warehouseId }?.branchId ?: dto.branchId ?: 1
        val entity = InvoicePurchaseEntity(
            id = dto.id,
            invoiceNo = no,
            date = dto.date.ifBlank { today() },
            supplierId = dto.supplierId,
            warehouseId = dto.warehouseId,
            currencyId = dto.currencyId,
            branchId = whBranchId,
            paymentType = dto.paymentType,
            status = "draft",
            totalAmount = totalAmount,
            discountTotal = discountTotal,
            taxAmount = taxAmount,
            netAmount = netAmount,
            note = dto.note
        )
        val id = if (dto.id > 0) {
            dao.updatePurchaseInvoice(entity)
            dao.deletePurchaseInvoiceItems(dto.id)
            dto.id
        } else {
            dao.insertPurchaseInvoice(entity).toInt()
        }
        for (it in dto.items) {
            dao.insertPurchaseInvoiceItem(
                InvoicePurchaseItemEntity(
                    invoiceId = id,
                    productId = it.productId,
                    productUnitId = it.productUnitId,
                    productName = it.productName,
                    unitName = it.unitName.ifBlank { "حبة" },
                    factor = if (it.factor > 0) it.factor else 1.0,
                    quantity = it.quantity,
                    price = it.price,
                    discount = it.discount,
                    total = it.quantity * it.price - it.discount
                )
            )
        }
        audit("InvoicePurchase", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ فاتورة مشتريات #$no")
        return getPurchaseInvoiceDto(id)
    }

    suspend fun getPurchaseInvoiceDto(id: Int): PurchaseInvoiceDto {
        val inv = dao.getPurchaseInvoiceById(id) ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
        val sup = dao.getSupplierById(inv.supplierId)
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
                discount = it.discount
            )
        }
        return PurchaseInvoiceDto(
            id = inv.id,
            invoiceNo = inv.invoiceNo,
            date = inv.date,
            supplierId = inv.supplierId,
            supplierName = sup?.name ?: "",
            warehouseId = inv.warehouseId,
            currencyId = inv.currencyId,
            paymentType = inv.paymentType,
            status = inv.status,
            totalAmount = inv.totalAmount,
            discountTotal = inv.discountTotal,
            taxAmount = inv.taxAmount,
            netAmount = inv.netAmount,
            note = inv.note,
            items = items,
            branchId = inv.branchId
        )
    }

    suspend fun postPurchaseInvoice(invoiceId: Int): PurchaseInvoiceDto {
        val inv = dao.getPurchaseInvoiceById(invoiceId) ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
        if (inv.status == "posted") throw IllegalStateException("الفاتورة مرحلة مسبقاً")
        val items = dao.getPurchaseInvoiceItems(inv.id)
        if (items.isEmpty()) throw IllegalStateException("لا يمكن ترحيل فاتورة بدون أصناف")

        for (item in items) {
            val baseQty = item.quantity * item.factor
            val existingStock = dao.getStock(item.productId, inv.warehouseId)
            val stock = if (existingStock != null) existingStock else {
                val sid = dao.insertProductStock(ProductStockEntity(productId = item.productId, warehouseId = inv.warehouseId, quantity = 0.0)).toInt()
                dao.getProductStockById(sid)!!
            }
            val beforeQty = stock.quantity
            val afterQty = beforeQty + baseQty
            dao.updateProductStock(stock.copy(quantity = afterQty))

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
                    unitCostBase = item.price / item.factor,
                    totalCost = item.total,
                    note = "ترحيل فاتورة مشتريات #${inv.invoiceNo}"
                )
            )
        }

        if (inv.paymentType == "credit") {
            dao.getSupplierById(inv.supplierId)?.let { s ->
                dao.updateSupplier(s.copy(currentBalance = s.currentBalance + inv.netAmount))
            }
        }

        val creditKey = when (inv.paymentType) {
            "cash" -> "CASH"
            "transfer" -> "BANK"
            else -> "AP"
        }
        val creditAcc = dao.getAccountBySystemKey(creditKey)!!
        val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
        val taxInAcc = dao.getAccountBySystemKey("TAX_INPUT")!!

        val jeId = dao.insertJournalEntry(
            JournalEntryEntity(date = inv.date, description = "قيد ترحيل فاتورة مشتريات #${inv.invoiceNo}", sourceType = "INVOICE_PURCHASE", sourceId = inv.id)
        ).toInt()
        val subtotal = (inv.totalAmount - inv.discountTotal).coerceAtLeast(0.0)
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = subtotal, credit = 0.0, invoiceNo = inv.invoiceNo, note = "توريد مخزون #${inv.invoiceNo}"))
        if (inv.taxAmount > 0) {
            dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = taxInAcc.id, accountCode = taxInAcc.code, accountName = taxInAcc.name, debit = inv.taxAmount, credit = 0.0, invoiceNo = inv.invoiceNo, note = "ضريبة مدخلات"))
        }
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = creditAcc.id, accountCode = creditAcc.code, accountName = creditAcc.name, debit = 0.0, credit = inv.netAmount, supplierId = inv.supplierId, invoiceNo = inv.invoiceNo, note = "مستحق فاتورة مشتريات #${inv.invoiceNo}"))

        dao.updatePurchaseInvoice(inv.copy(status = "posted"))
        audit("InvoicePurchase", "POST", "ترحيل فاتورة مشتريات #${inv.invoiceNo}")
        return getPurchaseInvoiceDto(inv.id)
    }

    suspend fun savePurchaseReturn(dto: PurchaseReturnDto): PurchaseReturnDto {
        val no = if (dto.id > 0) {
            dao.getPurchaseReturnById(dto.id)?.invoiceNo ?: if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_return", 101)
        } else {
            if (dto.invoiceNo > 0) dto.invoiceNo else nextSeq("purchase_return", 101)
        }
        val totalAmount = dto.items.sumOf { (it.quantity * it.price) - it.discount }
        val taxAmount = ((totalAmount * 0.15) * 100).toLong() / 100.0
        val netAmount = ((totalAmount + taxAmount) * 100).toLong() / 100.0
        val entity = PurchaseReturnEntity(
            id = dto.id,
            invoiceNo = no,
            date = dto.date.ifBlank { today() },
            purchaseId = dto.purchaseId,
            supplierId = dto.supplierId,
            warehouseId = dto.warehouseId,
            currencyId = dto.currencyId,
            paymentType = dto.paymentType,
            status = "draft",
            totalAmount = totalAmount,
            taxAmount = taxAmount,
            netAmount = netAmount,
            note = dto.note
        )
        val id = if (dto.id > 0) {
            dao.updatePurchaseReturn(entity)
            dao.deletePurchaseReturnItems(dto.id)
            dto.id
        } else {
            dao.insertPurchaseReturn(entity).toInt()
        }
        for (it in dto.items) {
            dao.insertPurchaseReturnItem(
                PurchaseReturnItemEntity(
                    purchaseReturnId = id,
                    productId = it.productId,
                    productUnitId = it.productUnitId,
                    productName = it.productName,
                    unitName = it.unitName.ifBlank { "حبة" },
                    factor = if (it.factor > 0) it.factor else 1.0,
                    quantity = it.quantity,
                    price = it.price,
                    total = it.quantity * it.price
                )
            )
        }
        audit("PurchaseReturn", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ مردود مشتريات #$no")
        return getPurchaseReturnDto(id)
    }

    suspend fun getPurchaseReturnDto(id: Int): PurchaseReturnDto {
        val pr = dao.getPurchaseReturnById(id) ?: throw IllegalStateException("مردود المشتريات غير موجود")
        val sup = dao.getSupplierById(pr.supplierId)
        val ref = dao.getPurchaseInvoiceById(pr.purchaseId)
        val items = dao.getPurchaseReturnItems(pr.id).map {
            InvoiceItemDto(
                id = it.id,
                productId = it.productId,
                productUnitId = it.productUnitId,
                productName = it.productName,
                unitName = it.unitName,
                factor = it.factor,
                quantity = it.quantity,
                price = it.price
            )
        }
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
            paymentType = pr.paymentType,
            status = pr.status,
            totalAmount = pr.totalAmount,
            taxAmount = pr.taxAmount,
            netAmount = pr.netAmount,
            note = pr.note,
            items = items
        )
    }

    suspend fun postPurchaseReturn(id: Int): PurchaseReturnDto {
        val pr = dao.getPurchaseReturnById(id) ?: throw IllegalStateException("مردود المشتريات غير موجود")
        if (pr.status == "posted") throw IllegalStateException("المردود مرحل مسبقاً")
        val items = dao.getPurchaseReturnItems(pr.id)
        for (item in items) {
            val baseQty = item.quantity * item.factor
            val stock = dao.getStock(item.productId, pr.warehouseId) ?: continue
            val beforeQty = stock.quantity
            val afterQty = beforeQty - baseQty
            dao.updateProductStock(stock.copy(quantity = afterQty))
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
                    note = "ترحيل مردود مشتريات #${pr.invoiceNo}"
                )
            )
        }
        if (pr.paymentType == "credit") {
            dao.getSupplierById(pr.supplierId)?.let { s ->
                dao.updateSupplier(s.copy(currentBalance = s.currentBalance - pr.netAmount))
            }
        }
        val debitKey = when (pr.paymentType) {
            "cash" -> "CASH"
            "transfer" -> "BANK"
            else -> "AP"
        }
        val debitAcc = dao.getAccountBySystemKey(debitKey)!!
        val prAcc = dao.getAccountBySystemKey("PURCHASE_RETURN")!!
        val taxInAcc = dao.getAccountBySystemKey("TAX_INPUT")!!

        val jeId = dao.insertJournalEntry(
            JournalEntryEntity(date = pr.date, description = "ترحيل مردود مشتريات #${pr.invoiceNo}", sourceType = "PURCHASE_RETURN", sourceId = pr.id)
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = debitAcc.id, accountCode = debitAcc.code, accountName = debitAcc.name, debit = pr.netAmount, credit = 0.0, supplierId = pr.supplierId, invoiceNo = pr.invoiceNo, note = "تسوية مردود مشتريات"))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = prAcc.id, accountCode = prAcc.code, accountName = prAcc.name, debit = 0.0, credit = pr.totalAmount, invoiceNo = pr.invoiceNo, note = "مردود مشتريات"))
        if (pr.taxAmount > 0) {
            dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = taxInAcc.id, accountCode = taxInAcc.code, accountName = taxInAcc.name, debit = 0.0, credit = pr.taxAmount, invoiceNo = pr.invoiceNo, note = "عكس ضريبة المدخلات"))
        }

        dao.updatePurchaseReturn(pr.copy(status = "posted"))
        audit("PurchaseReturn", "POST", "ترحيل مردود مشتريات #${pr.invoiceNo}")
        return getPurchaseReturnDto(pr.id)
    }

    suspend fun createAndPostInventoryAdjustment(dto: InventoryAdjustmentDto): InventoryAdjustmentDto {
        val no = if (dto.no > 0) dto.no else nextSeq("adjustment", 101)
        val adjId = dao.insertInventoryAdjustment(
            InventoryAdjustmentEntity(no = no, date = dto.date.ifBlank { today() }, warehouseId = dto.warehouseId, status = "posted", note = dto.note)
        ).toInt()

        var totalVarianceValue = 0.0
        for (item in dto.items) {
            val stock = dao.getStock(item.productId, dto.warehouseId)
            val systemQty = stock?.quantity ?: 0.0
            val diff = item.actualQty - systemQty
            val unitCost = if (item.unitCost > 0) item.unitCost else {
                stock?.let { s -> dao.getProductUnitsByStock(s.id).firstOrNull { it.isBaseUnit }?.costPrice } ?: 0.0
            }
            dao.insertInventoryAdjustmentItem(
                InventoryAdjustmentItemEntity(
                    adjustmentId = adjId,
                    productId = item.productId,
                    productName = item.productName,
                    systemQty = systemQty,
                    actualQty = item.actualQty,
                    quantityDifference = diff,
                    unitCost = unitCost,
                    reason = item.reason
                )
            )
            if (stock != null && abs(diff) > 0.0001) {
                dao.updateProductStock(stock.copy(quantity = item.actualQty))
                dao.insertStockMovement(
                    StockMovementEntity(
                        productId = item.productId,
                        warehouseId = dto.warehouseId,
                        date = dto.date.ifBlank { today() },
                        movementType = "INVENTORY_COUNT",
                        referenceType = "ADJUSTMENT",
                        referenceId = adjId,
                        quantityBaseIn = if (diff > 0) diff else 0.0,
                        quantityBaseOut = if (diff < 0) abs(diff) else 0.0,
                        beforeQtyBase = systemQty,
                        afterQtyBase = item.actualQty,
                        unitCostBase = unitCost,
                        totalCost = diff * unitCost,
                        note = "جرد مخزني #$no"
                    )
                )
                totalVarianceValue += diff * unitCost
            }
        }

        if (abs(totalVarianceValue) > 0.01) {
            val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
            val adjAcc = dao.getAccountBySystemKey("ADJUSTMENT")!!
            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(date = dto.date.ifBlank { today() }, description = "قيد تسوية جرد مخزني #$no", sourceType = "ADJUSTMENT", sourceId = adjId)
            ).toInt()
            val v = abs(totalVarianceValue)
            if (totalVarianceValue > 0) {
                dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = v, credit = 0.0, note = "فائض جرد مخزني"))
                dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = adjAcc.id, accountCode = adjAcc.code, accountName = adjAcc.name, debit = 0.0, credit = v, note = "أرباح فروقات جرد"))
            } else {
                dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = adjAcc.id, accountCode = adjAcc.code, accountName = adjAcc.name, debit = v, credit = 0.0, note = "خسائر عجز جرد"))
                dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = 0.0, credit = v, note = "تخفيض مخزون بالعجز"))
            }
        }
        audit("InventoryAdjustment", "POST", "اعتماد وترحيل جرد مخزني #$no")
        val wh = dao.getWarehouses().firstOrNull { it.id == dto.warehouseId }
        val savedItems = dao.getInventoryAdjustmentItems(adjId).map {
            InventoryAdjustmentItemDto(it.id, it.productId, it.productName, it.systemQty, it.actualQty, it.quantityDifference, it.unitCost, it.reason)
        }
        return InventoryAdjustmentDto(adjId, no, dto.date.ifBlank { today() }, dto.warehouseId, wh?.name ?: "", "posted", dto.note, savedItems)
    }

    suspend fun getFinancialReport(): FinancialReportDto {
        val accounts = dao.getAccounts()
        val lines = dao.getAllJournalLines()
        val trial = accounts.map { acc ->
            val accLines = lines.filter { it.accountId == acc.id }
            val debit = accLines.sumOf { it.debit }
            val credit = accLines.sumOf { it.credit }
            val bal = if (acc.normalBalance == "DEBIT") debit - credit else credit - debit
            AccountDto(
                id = acc.id,
                code = acc.code,
                name = acc.name,
                type = acc.type,
                normalBalance = acc.normalBalance,
                systemKey = acc.systemKey,
                parentId = acc.parentId,
                isSystem = acc.isSystem,
                isLeaf = acc.isLeaf,
                debitTotal = debit,
                creditTotal = credit,
                balance = bal
            )
        }
        val totalRev = trial.filter { it.type == "REVENUE" && it.isLeaf }.sumOf { it.creditTotal - it.debitTotal }
        val totalExp = trial.filter { it.type == "EXPENSE" && it.isLeaf }.sumOf { it.debitTotal - it.creditTotal }
        val totalAssets = trial.filter { it.type == "ASSET" && it.isLeaf }.sumOf { it.debitTotal - it.creditTotal }
        val totalLiab = trial.filter { it.type == "LIABILITY" && it.isLeaf }.sumOf { it.creditTotal - it.debitTotal }
        val totalEq = trial.filter { it.type == "EQUITY" && it.isLeaf }.sumOf { it.creditTotal - it.debitTotal }
        return FinancialReportDto(
            trialBalance = trial,
            totalRevenue = totalRev,
            totalExpense = totalExp,
            netProfit = totalRev - totalExp,
            totalAssets = totalAssets,
            totalLiabilities = totalLiab,
            totalEquity = totalEq
        )
    }
}
