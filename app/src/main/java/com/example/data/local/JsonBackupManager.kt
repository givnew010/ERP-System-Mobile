package com.example.data.local

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.BuildConfig
import com.example.security.AuditSanitizer
import com.example.security.PasswordHasher
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class JsonBackupManager(
    private val context: Context,
    private val sqliteBackupManager: SqliteBackupManager
) {
    private val moshi: Moshi = Moshi.Builder()
        .add(BigDecimalJsonAdapter())
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val envelopeAdapter = moshi.adapter(JsonBackupEnvelope::class.java).indent("  ")
    private val tablesAdapter = moshi.adapter(JsonBackupTables::class.java)
    private val legacyAdapter = moshi.adapter(FullBackupPayload::class.java)

    companion object {
        private const val MAX_JSON_FILE_BYTES = 64L * 1024L * 1024L
        const val SUPPORTED_FORMAT_VERSION = 1
        const val EXPECTED_APPLICATION = "ERP-System-Mobile"
    }

    fun generateBackupFileName(now: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(now)
        return "almizan_json_backup_$stamp.json"
    }

    private fun nowIsoUtcString(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    private fun nowDisplayString(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    private fun sha256OfString(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(text.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    suspend fun exportToUri(
        destinationUri: Uri,
        currentSettings: AppGeneralSettings,
        suggestedFileName: String = generateBackupFileName(),
        encryptionPassphrase: String? = null,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): JsonBackupResult = withContext(Dispatchers.IO) {
        onProgress("جارٍ قراءة جميع الجداول (${AppDatabase.ALL_TABLE_NAMES.size} جدولاً) من قاعدة البيانات مع تجريد كلمات المرور...")
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val displayCreatedAt = nowDisplayString()
        val isoCreatedAt = nowIsoUtcString()

        val tables = db.withTransaction {
            JsonBackupTables(
                branches = dao.getBranches(),
                warehouses = dao.getWarehouses(),
                categories = dao.getCategories(),
                units = dao.getUnits(),
                currencies = dao.getCurrencies(),
                // Never export password hashes or plaintext secrets to JSON backups
                users = dao.getUsers().map { it.copy(password = "") },
                products = dao.getProducts(),
                product_stock = dao.getAllProductStocks(),
                product_units = dao.getAllProductUnits(),
                customers = dao.getCustomers(),
                suppliers = dao.getSuppliers(),
                invoice_sales = dao.getSalesInvoices(),
                invoice_sales_items = dao.getAllSalesInvoiceItems(),
                sales_returns = dao.getSalesReturns(),
                sales_return_items = dao.getAllSalesReturnItems(),
                invoice_purchases = dao.getPurchaseInvoices(),
                invoice_purchase_items = dao.getAllPurchaseInvoiceItems(),
                purchase_returns = dao.getPurchaseReturns(),
                purchase_return_items = dao.getAllPurchaseReturnItems(),
                stock_movements = dao.getStockMovements(),
                inventory_adjustments = dao.getInventoryAdjustments(),
                inventory_adjustment_items = dao.getAllInventoryAdjustmentItems(),
                accounts = dao.getAccounts(),
                journal_entries = dao.getJournalEntries(),
                journal_lines = dao.getAllJournalLines(),
                fiscal_years = dao.getFiscalYears(),
                financial_periods = dao.getFinancialPeriods(),
                receipt_vouchers = dao.getReceiptVouchers(),
                receipt_voucher_allocations = dao.getAllReceiptVoucherAllocations(),
                payment_vouchers = dao.getPaymentVouchers(),
                payment_voucher_allocations = dao.getAllPaymentVoucherAllocations(),
                expenses = dao.getExpenses(),
                opening_balance_batches = dao.getOpeningBalanceBatches(),
                opening_balance_lines = dao.getAllOpeningBalanceLines(),
                inventory_policies = dao.getAllInventoryPolicies(),
                warehouse_transfers = dao.getWarehouseTransfers(),
                warehouse_transfer_items = dao.getAllWarehouseTransferItems(),
                product_batches = dao.getProductBatches(),
                stock_count_sessions = dao.getStockCountSessions(),
                stock_count_items = dao.getAllStockCountItems(),
                tax_configs = dao.getTaxConfigs(),
                audit_logs = dao.getAllAuditLogs(),
                sequences = dao.getAllSequences()
            )
        }

        onProgress("جارٍ بناء وتوثيق بصمة ملف JSON...")
        val canonicalTablesJson = tablesAdapter.toJson(tables)
        val tablesChecksum = sha256OfString(canonicalTablesJson)

        val envelope = JsonBackupEnvelope(
            backupFormatVersion = SUPPORTED_FORMAT_VERSION,
            application = EXPECTED_APPLICATION,
            applicationVersion = BuildConfig.VERSION_NAME,
            database = AppDatabase.DATABASE_LOGICAL_NAME,
            databaseVersion = AppDatabase.DATABASE_VERSION,
            createdAt = isoCreatedAt,
            checksumSha256 = tablesChecksum,
            settings = currentSettings.copy(lastBackupAt = displayCreatedAt),
            tables = tables
        )

        val jsonText = envelopeAdapter.toJson(envelope)
        val plainBytes = jsonText.toByteArray(StandardCharsets.UTF_8)
        val outputBytes = if (!encryptionPassphrase.isNullOrBlank()) {
            onProgress("جارٍ تشفير النسخة الاحتياطية بخوارزمية AES-256-GCM...")
            BackupEncryptionHelper.encrypt(plainBytes, encryptionPassphrase)
        } else {
            plainBytes
        }
        faultHook("after_json_serialize")

        onProgress("جارٍ حفظ ملف JSON في الوجهة المختارة...")
        val outStream = context.contentResolver.openOutputStream(destinationUri)
            ?: throw IllegalStateException("تعذر فتح مسار حفظ ملف JSON")
        outStream.use { out ->
            out.write(outputBytes)
            out.flush()
        }
        faultHook("after_json_write")

        onProgress("جارٍ التحقق النهائي من اكتمال ملف JSON...")
        val verifyStream = context.contentResolver.openInputStream(destinationUri)
            ?: throw IllegalStateException("تعذر إعادة قراءة ملف JSON للتحقق من حفظه")
        val (writtenBytes, writtenSha) = verifyStream.use { sqliteBackupManager.computeSha256(it) }
        if (writtenBytes <= 0L || writtenBytes != outputBytes.size.toLong()) {
            throw IllegalStateException("فشل التحقق من اكتمال كتابة ملف JSON")
        }

        dao.insertAuditLog(
            AuditLogEntity(
                tableName = "backup_json",
                action = "BACKUP_CREATE",
                userName = "النظام",
                summary = AuditSanitizer.sanitize(
                    "تصدير نسخة JSON${if (!encryptionPassphrase.isNullOrBlank()) " مشفرة" else ""} (${tables.totalRecordCount()} سجل)"
                ),
                createdAt = displayCreatedAt
            )
        )

        JsonBackupResult(
            fileName = sqliteBackupManager.resolveUriDisplayName(destinationUri, suggestedFileName),
            uriString = destinationUri.toString(),
            fileSizeBytes = writtenBytes,
            sha256 = writtenSha,
            tableCount = AppDatabase.ALL_TABLE_NAMES.size,
            totalRecords = tables.totalRecordCount(),
            createdAt = displayCreatedAt
        )
    }

    suspend fun inspectJsonUri(uri: Uri, decryptionPassphrase: String? = null): JsonBackupInspection = withContext(Dispatchers.IO) {
        val displayName = sqliteBackupManager.resolveUriDisplayName(uri, "backup.json")
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر فتح ملف JSON المختار للقراءة")
            val rawBytes = stream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    total += r
                    if (total > MAX_JSON_FILE_BYTES) {
                        throw IllegalArgumentException("حجم ملف JSON يتجاوز الحد المسموح به (64 ميجابايت)")
                    }
                    out.write(buf, 0, r)
                }
                out.toByteArray()
            }
            if (rawBytes.isEmpty()) {
                throw IllegalArgumentException("ملف JSON فارغ")
            }
            val plainBytes = if (BackupEncryptionHelper.isEncryptedPayload(rawBytes)) {
                if (decryptionPassphrase.isNullOrBlank()) {
                    return@withContext JsonBackupInspection(
                        displayName = displayName,
                        fileSizeBytes = rawBytes.size.toLong(),
                        sha256 = "",
                        backupFormatVersion = 0,
                        application = EXPECTED_APPLICATION,
                        database = AppDatabase.DATABASE_LOGICAL_NAME,
                        databaseVersion = AppDatabase.DATABASE_VERSION,
                        createdAt = "",
                        totalRecords = 0,
                        tableCounts = emptyMap(),
                        isLegacyFormat = false,
                        isValid = false,
                        requiresPassphrase = true,
                        errorMessage = "هذه النسخة الاحتياطية مشفرة؛ يرجى إدخال كلمة مرور فك التشفير",
                        envelope = null
                    )
                }
                BackupEncryptionHelper.decrypt(rawBytes, decryptionPassphrase)
            } else {
                rawBytes
            }
            val plainText = String(plainBytes, StandardCharsets.UTF_8)
            val sha256 = sha256OfString(plainText)
            inspectJsonString(plainText, displayName, plainBytes.size.toLong(), sha256)
        } catch (t: Throwable) {
            JsonBackupInspection(
                displayName = displayName,
                fileSizeBytes = 0L,
                sha256 = "",
                backupFormatVersion = 0,
                application = "",
                database = "",
                databaseVersion = 0,
                createdAt = "",
                totalRecords = 0,
                tableCounts = emptyMap(),
                isLegacyFormat = false,
                isValid = false,
                requiresPassphrase = false,
                errorMessage = t.message ?: "ملف JSON غير صالح أو تالف",
                envelope = null
            )
        }
    }

    fun inspectJsonString(
        json: String,
        displayName: String = "backup.json",
        fileSizeBytes: Long = json.toByteArray(StandardCharsets.UTF_8).size.toLong(),
        sha256: String = sha256OfString(json)
    ): JsonBackupInspection {
        return try {
            val trimmed = json.trim()
            require(trimmed.startsWith("{") && trimmed.endsWith("}")) {
                "صيغة JSON غير صالحة أو تالفة"
            }

            // Detect new format vs legacy albasit_backup_v1
            val parsedEnvelope = runCatching { envelopeAdapter.fromJson(trimmed) }.getOrNull()
            val isLegacy: Boolean
            val envelope: JsonBackupEnvelope

            if (parsedEnvelope != null && parsedEnvelope.createdAt.isNotBlank() &&
                (parsedEnvelope.tables.accounts.isNotEmpty() || parsedEnvelope.tables.users.isNotEmpty() || parsedEnvelope.application == EXPECTED_APPLICATION)
            ) {
                isLegacy = false
                envelope = parsedEnvelope
            } else {
                val legacy = runCatching { legacyAdapter.fromJson(trimmed) }.getOrNull()
                if (legacy != null && legacy.format == "albasit_backup_v1") {
                    isLegacy = true
                    envelope = JsonBackupEnvelope(
                        backupFormatVersion = legacy.version,
                        application = EXPECTED_APPLICATION,
                        applicationVersion = "1.0",
                        database = AppDatabase.DATABASE_LOGICAL_NAME,
                        databaseVersion = AppDatabase.DATABASE_VERSION,
                        createdAt = legacy.createdAt,
                        checksumSha256 = "",
                        settings = legacy.settings,
                        tables = JsonBackupTables(
                            branches = legacy.branches,
                            warehouses = legacy.warehouses,
                            categories = legacy.categories,
                            units = legacy.units,
                            currencies = legacy.currencies,
                            users = legacy.users,
                            products = legacy.products,
                            product_stock = legacy.productStocks,
                            product_units = legacy.productUnits,
                            customers = legacy.customers,
                            suppliers = legacy.suppliers,
                            invoice_sales = legacy.salesInvoices,
                            invoice_sales_items = legacy.salesInvoiceItems,
                            sales_returns = legacy.salesReturns,
                            sales_return_items = legacy.salesReturnItems,
                            invoice_purchases = legacy.purchaseInvoices,
                            invoice_purchase_items = legacy.purchaseInvoiceItems,
                            purchase_returns = legacy.purchaseReturns,
                            purchase_return_items = legacy.purchaseReturnItems,
                            stock_movements = legacy.stockMovements,
                            inventory_adjustments = legacy.inventoryAdjustments,
                            inventory_adjustment_items = legacy.inventoryAdjustmentItems,
                            accounts = legacy.accounts,
                            journal_entries = legacy.journalEntries,
                            journal_lines = legacy.journalLines,
                            audit_logs = legacy.auditLogs,
                            sequences = legacy.sequences
                        )
                    )
                } else {
                    throw IllegalArgumentException("بنية ملف JSON غير متوافقة مع نظام البسيط المحاسبي")
                }
            }

            validateEnvelope(envelope)

            val counts = envelope.tables.tableCountsMap()
            JsonBackupInspection(
                displayName = displayName,
                fileSizeBytes = fileSizeBytes,
                sha256 = sha256,
                backupFormatVersion = envelope.backupFormatVersion,
                application = envelope.application,
                database = envelope.database,
                databaseVersion = envelope.databaseVersion,
                createdAt = envelope.createdAt,
                totalRecords = envelope.tables.totalRecordCount(),
                tableCounts = counts,
                isLegacyFormat = isLegacy,
                isValid = true,
                errorMessage = null,
                envelope = envelope
            )
        } catch (t: Throwable) {
            JsonBackupInspection(
                displayName = displayName,
                fileSizeBytes = fileSizeBytes,
                sha256 = sha256,
                backupFormatVersion = 0,
                application = "",
                database = "",
                databaseVersion = 0,
                createdAt = "",
                totalRecords = 0,
                tableCounts = emptyMap(),
                isLegacyFormat = false,
                isValid = false,
                errorMessage = t.message ?: "فشل التحقق من ملف JSON",
                envelope = null
            )
        }
    }

    private fun validateEnvelope(envelope: JsonBackupEnvelope) {
        require(envelope.backupFormatVersion == SUPPORTED_FORMAT_VERSION) {
            "إصدار صيغة النسخة JSON (${envelope.backupFormatVersion}) غير مدعوم"
        }
        require(envelope.application == EXPECTED_APPLICATION) {
            "ملف النسخة لا ينتمي لهذا التطبيق (${envelope.application})"
        }
        require(envelope.database == AppDatabase.DATABASE_LOGICAL_NAME) {
            "اسم قاعدة البيانات في النسخة (${envelope.database}) غير متطابق"
        }
        require(envelope.databaseVersion in 1..AppDatabase.DATABASE_VERSION) {
            "إصدار مخطط قاعدة البيانات (${envelope.databaseVersion}) غير متوافق مع التطبيق"
        }
        require(envelope.createdAt.isNotBlank()) {
            "تاريخ إنشاء النسخة مفقود"
        }

        if (envelope.checksumSha256.isNotBlank()) {
            val recomputed = sha256OfString(tablesAdapter.toJson(envelope.tables))
            require(recomputed.equals(envelope.checksumSha256, ignoreCase = true)) {
                "فشل التحقق من بصمة البيانات (Checksum)؛ قد يكون ملف JSON معدلاً أو تالفاً"
            }
        }

        val t = envelope.tables
        require(t.users.isNotEmpty() && t.accounts.isNotEmpty()) {
            "ملف JSON لا يحتوي على المستخدمين وشجرة الحسابات الأساسية"
        }

        // Duplicate primary keys validation within imported file
        requireUniqueIds("branches", t.branches.map { it.id })
        requireUniqueIds("warehouses", t.warehouses.map { it.id })
        requireUniqueIds("categories", t.categories.map { it.id })
        requireUniqueIds("units", t.units.map { it.id })
        requireUniqueIds("currencies", t.currencies.map { it.id })
        requireUniqueIds("users", t.users.map { it.id })
        requireUniqueIds("products", t.products.map { it.id })
        requireUniqueIds("product_stock", t.product_stock.map { it.id })
        requireUniqueIds("product_units", t.product_units.map { it.id })
        requireUniqueIds("customers", t.customers.map { it.id })
        requireUniqueIds("suppliers", t.suppliers.map { it.id })
        requireUniqueIds("invoice_sales", t.invoice_sales.map { it.id })
        requireUniqueIds("invoice_sales_items", t.invoice_sales_items.map { it.id })
        requireUniqueIds("sales_returns", t.sales_returns.map { it.id })
        requireUniqueIds("sales_return_items", t.sales_return_items.map { it.id })
        requireUniqueIds("invoice_purchases", t.invoice_purchases.map { it.id })
        requireUniqueIds("invoice_purchase_items", t.invoice_purchase_items.map { it.id })
        requireUniqueIds("purchase_returns", t.purchase_returns.map { it.id })
        requireUniqueIds("purchase_return_items", t.purchase_return_items.map { it.id })
        requireUniqueIds("stock_movements", t.stock_movements.map { it.id })
        requireUniqueIds("inventory_adjustments", t.inventory_adjustments.map { it.id })
        requireUniqueIds("inventory_adjustment_items", t.inventory_adjustment_items.map { it.id })
        requireUniqueIds("accounts", t.accounts.map { it.id })
        requireUniqueIds("journal_entries", t.journal_entries.map { it.id })
        requireUniqueIds("journal_lines", t.journal_lines.map { it.id })
        requireUniqueIds("fiscal_years", t.fiscal_years.map { it.id })
        requireUniqueIds("financial_periods", t.financial_periods.map { it.id })
        requireUniqueIds("receipt_vouchers", t.receipt_vouchers.map { it.id })
        requireUniqueIds("receipt_voucher_allocations", t.receipt_voucher_allocations.map { it.id })
        requireUniqueIds("payment_vouchers", t.payment_vouchers.map { it.id })
        requireUniqueIds("payment_voucher_allocations", t.payment_voucher_allocations.map { it.id })
        requireUniqueIds("expenses", t.expenses.map { it.id })
        requireUniqueIds("opening_balance_batches", t.opening_balance_batches.map { it.id })
        requireUniqueIds("opening_balance_lines", t.opening_balance_lines.map { it.id })
        requireUniqueIds("warehouse_transfers", t.warehouse_transfers.map { it.id })
        requireUniqueIds("warehouse_transfer_items", t.warehouse_transfer_items.map { it.id })
        requireUniqueIds("product_batches", t.product_batches.map { it.id })
        requireUniqueIds("stock_count_sessions", t.stock_count_sessions.map { it.id })
        requireUniqueIds("stock_count_items", t.stock_count_items.map { it.id })
        requireUniqueIds("tax_configs", t.tax_configs.map { it.id })
        requireUniqueIds("audit_logs", t.audit_logs.map { it.id })

        // Validate mandatory business field types/values
        require(t.users.all { it.username.isNotBlank() && it.name.isNotBlank() }) {
            "بيانات بعض المستخدمين غير مكتملة"
        }
        require(t.accounts.all { it.code.isNotBlank() && it.name.isNotBlank() }) {
            "بيانات بعض الحسابات المحاسبية غير مكتملة"
        }
        require(t.products.all { it.name.isNotBlank() }) {
            "توجد منتجات بدون اسم في الملف"
        }
        require(t.currencies.all { it.exchangeRate.compareTo(java.math.BigDecimal.ZERO) > 0 }) {
            "سعر صرف إحدى العملات غير صالح"
        }
        require(t.journal_lines.all {
            it.debit.compareTo(java.math.BigDecimal.ZERO) >= 0 &&
                it.credit.compareTo(java.math.BigDecimal.ZERO) >= 0
        }) {
            "توجد سطور قيود محاسبية بقيم سالبة غير صالحة"
        }

        // Referential integrity checks within payload
        val productIds = t.products.map { it.id }.toSet()
        val stockIds = t.product_stock.map { it.id }.toSet()
        val salesIds = t.invoice_sales.map { it.id }.toSet()
        val salesRetIds = t.sales_returns.map { it.id }.toSet()
        val purchaseIds = t.invoice_purchases.map { it.id }.toSet()
        val purchaseRetIds = t.purchase_returns.map { it.id }.toSet()
        val adjIds = t.inventory_adjustments.map { it.id }.toSet()
        val journalIds = t.journal_entries.map { it.id }.toSet()
        val accountIds = t.accounts.map { it.id }.toSet()

        require(t.product_stock.all { it.productId in productIds }) {
            "تعارض مرجعي في أرصدة المخزون (product_stock -> products)"
        }
        require(t.product_units.all { it.productStockId in stockIds }) {
            "تعارض مرجعي في وحدات المنتجات (product_units -> product_stock)"
        }
        require(t.invoice_sales_items.all { it.invoiceId in salesIds }) {
            "تعارض مرجعي في بنود فواتير المبيعات"
        }
        require(t.sales_return_items.all { it.salesReturnId in salesRetIds }) {
            "تعارض مرجعي في بنود مردودات المبيعات"
        }
        require(t.invoice_purchase_items.all { it.invoiceId in purchaseIds }) {
            "تعارض مرجعي في بنود فواتير المشتريات"
        }
        require(t.purchase_return_items.all { it.purchaseReturnId in purchaseRetIds }) {
            "تعارض مرجعي في بنود مردودات المشتريات"
        }
        require(t.inventory_adjustment_items.all { it.adjustmentId in adjIds }) {
            "تعارض مرجعي في بنود محاضر الجرد"
        }
        require(t.journal_lines.all { it.journalEntryId in journalIds && it.accountId in accountIds }) {
            "تعارض مرجعي في سطور القيود المحاسبية"
        }
    }

    private fun requireUniqueIds(tableName: String, ids: List<Int>) {
        if (ids.any { it <= 0 } || ids.distinct().size != ids.size) {
            throw IllegalArgumentException("معرفات مكررة أو غير صالحة في جدول $tableName")
        }
    }

    suspend fun importEnvelope(
        envelope: JsonBackupEnvelope,
        strategy: JsonImportStrategy,
        stopServer: suspend () -> Unit,
        startServer: suspend () -> Boolean,
        onProgress: (String) -> Unit = {},
        faultHook: (String) -> Unit = {}
    ): JsonImportResult = withContext(Dispatchers.IO) {
        onProgress("جارٍ التحقق النهائي من صحة بيانات JSON...")
        validateEnvelope(envelope)

        onProgress("جارٍ إنشاء نسخة أمان SQLite قبل الاستيراد...")
        stopServer()
        val safetyFile = try {
            sqliteBackupManager.createSafetyBackup(onProgress)
        } catch (t: Throwable) {
            startServer()
            throw IllegalStateException("تعذر إنشاء نسخة الأمان قبل استيراد JSON: ${t.message}", t)
        }

        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val t = envelope.tables

        return@withContext try {
            val result = db.withTransaction {
                if (strategy == JsonImportStrategy.FULL_RESTORE) {
                    onProgress("جارٍ استبدال قاعدة البيانات بالبيانات المستوردة ضمن معاملة واحدة...")
                    // Preserve existing local credential hashes keyed by username for stripped backups
                    val existingHashesByUsername = dao.getUsers().associate {
                        it.username.lowercase(Locale.US) to it.password
                    }
                    val normalizedUsers = t.users.map { imported ->
                        val resolvedPassword = when {
                            imported.password.isBlank() -> {
                                existingHashesByUsername[imported.username.lowercase(Locale.US)]
                                    ?: PasswordHasher.lockedMarker()
                            }
                            PasswordHasher.isHashed(imported.password) || PasswordHasher.isLocked(imported.password) -> {
                                imported.password
                            }
                            else -> PasswordHasher.hashPassword(imported.password)
                        }
                        imported.copy(password = resolvedPassword)
                    }

                    db.clearAllTables()
                    if (t.branches.isNotEmpty()) dao.insertAllBranches(t.branches)
                    if (t.warehouses.isNotEmpty()) dao.insertAllWarehouses(t.warehouses)
                    if (t.categories.isNotEmpty()) dao.insertAllCategories(t.categories)
                    if (t.units.isNotEmpty()) dao.insertAllUnits(t.units)
                    if (t.currencies.isNotEmpty()) dao.insertAllCurrencies(t.currencies)
                    if (t.accounts.isNotEmpty()) dao.insertAllAccounts(t.accounts)
                    if (t.sequences.isNotEmpty()) dao.insertAllSequences(t.sequences)
                    if (normalizedUsers.isNotEmpty()) dao.insertAllUsers(normalizedUsers)
                    if (t.products.isNotEmpty()) dao.insertAllProducts(t.products)
                    if (t.product_stock.isNotEmpty()) dao.insertAllProductStocks(t.product_stock)
                    if (t.product_units.isNotEmpty()) dao.insertAllProductUnits(t.product_units)
                    if (t.customers.isNotEmpty()) dao.insertAllCustomers(t.customers)
                    if (t.suppliers.isNotEmpty()) dao.insertAllSuppliers(t.suppliers)
                    if (t.invoice_sales.isNotEmpty()) dao.insertAllSalesInvoices(t.invoice_sales)
                    if (t.invoice_sales_items.isNotEmpty()) dao.insertAllSalesInvoiceItems(t.invoice_sales_items)
                    if (t.sales_returns.isNotEmpty()) dao.insertAllSalesReturns(t.sales_returns)
                    if (t.sales_return_items.isNotEmpty()) dao.insertAllSalesReturnItems(t.sales_return_items)
                    if (t.invoice_purchases.isNotEmpty()) dao.insertAllPurchaseInvoices(t.invoice_purchases)
                    if (t.invoice_purchase_items.isNotEmpty()) dao.insertAllPurchaseInvoiceItems(t.invoice_purchase_items)
                    if (t.purchase_returns.isNotEmpty()) dao.insertAllPurchaseReturns(t.purchase_returns)
                    if (t.purchase_return_items.isNotEmpty()) dao.insertAllPurchaseReturnItems(t.purchase_return_items)
                    if (t.inventory_adjustments.isNotEmpty()) dao.insertAllInventoryAdjustments(t.inventory_adjustments)
                    if (t.inventory_adjustment_items.isNotEmpty()) dao.insertAllInventoryAdjustmentItems(t.inventory_adjustment_items)
                    if (t.stock_movements.isNotEmpty()) dao.insertAllStockMovements(t.stock_movements)
                    if (t.journal_entries.isNotEmpty()) dao.insertAllJournalEntries(t.journal_entries)
                    if (t.journal_lines.isNotEmpty()) dao.insertAllJournalLines(t.journal_lines)
                    if (t.fiscal_years.isNotEmpty()) dao.insertAllFiscalYears(t.fiscal_years)
                    if (t.financial_periods.isNotEmpty()) dao.insertAllFinancialPeriods(t.financial_periods)
                    if (t.receipt_vouchers.isNotEmpty()) dao.insertAllReceiptVouchers(t.receipt_vouchers)
                    if (t.receipt_voucher_allocations.isNotEmpty()) dao.insertAllReceiptVoucherAllocations(t.receipt_voucher_allocations)
                    if (t.payment_vouchers.isNotEmpty()) dao.insertAllPaymentVouchers(t.payment_vouchers)
                    if (t.payment_voucher_allocations.isNotEmpty()) dao.insertAllPaymentVoucherAllocations(t.payment_voucher_allocations)
                    if (t.expenses.isNotEmpty()) dao.insertAllExpenses(t.expenses)
                    if (t.opening_balance_batches.isNotEmpty()) dao.insertAllOpeningBalanceBatches(t.opening_balance_batches)
                    if (t.opening_balance_lines.isNotEmpty()) dao.insertAllOpeningBalanceLines(t.opening_balance_lines)
                    if (t.inventory_policies.isNotEmpty()) dao.insertAllInventoryPolicies(t.inventory_policies)
                    if (t.warehouse_transfers.isNotEmpty()) dao.insertAllWarehouseTransfers(t.warehouse_transfers)
                    if (t.warehouse_transfer_items.isNotEmpty()) dao.insertAllWarehouseTransferItems(t.warehouse_transfer_items)
                    if (t.product_batches.isNotEmpty()) dao.insertAllProductBatches(t.product_batches)
                    if (t.stock_count_sessions.isNotEmpty()) dao.insertAllStockCountSessions(t.stock_count_sessions)
                    if (t.stock_count_items.isNotEmpty()) dao.insertAllStockCountItems(t.stock_count_items)
                    if (t.tax_configs.isNotEmpty()) dao.insertAllTaxConfigs(t.tax_configs)
                    if (t.audit_logs.isNotEmpty()) dao.insertAllAuditLogs(t.audit_logs)

                    faultHook("inside_json_full_restore_tx")

                    dao.insertAuditLog(
                        AuditLogEntity(
                            tableName = "backup_json",
                            action = "BACKUP_RESTORE",
                            userName = "النظام",
                            summary = AuditSanitizer.sanitize(
                                "استعادة كاملة من JSON بتاريخ ${envelope.createdAt} (${t.totalRecordCount()} سجل)"
                            ),
                            createdAt = nowDisplayString()
                        )
                    )
                    JsonImportResult(
                        strategy = strategy,
                        safetyBackupPath = safetyFile.absolutePath,
                        insertedCount = t.totalRecordCount(),
                        skippedExistingCount = 0,
                        financialConflicts = emptyList(),
                        totalTablesProcessed = AppDatabase.ALL_TABLE_NAMES.size,
                        importedAt = nowDisplayString()
                    )
                } else {
                    onProgress("جارٍ دمج السجلات المتوافقة دون المساس بالسجلات الموجودة أو المالية المتعارضة...")
                    executeSafeMergeImport(dao, t, envelope.createdAt, faultHook)
                        .copy(safetyBackupPath = safetyFile.absolutePath)
                }
            }
            AppDatabase.checkpointWal(db)
            startServer()
            result
        } catch (t: Throwable) {
            startServer()
            throw IllegalStateException("تم التراجع عن استيراد JSON ولم تتأثر البيانات الحالية: ${t.message}", t)
        }
    }

    private data class MergeAccumulator(
        var inserted: Int = 0,
        var skipped: Int = 0,
        val conflicts: MutableList<String> = mutableListOf()
    )

    private suspend fun executeSafeMergeImport(
        dao: AccountingDao,
        t: JsonBackupTables,
        createdAt: String,
        faultHook: (String) -> Unit
    ): JsonImportResult {
        val acc = MergeAccumulator()
        val existingAccIds = mergeMasterEntities(dao, t, acc)
        mergeInvoicesAndInventory(dao, t, acc)
        mergeAccountingAndVouchers(dao, t, existingAccIds, acc)
        mergePhase3ControlAndLogs(dao, t, acc)

        faultHook("inside_json_merge_tx")

        dao.insertAuditLog(
            AuditLogEntity(
                tableName = "backup_json",
                action = "JSON_MERGE_IMPORT",
                userName = "النظام",
                summary = "استيراد دمج من JSON ($createdAt): أضيف ${acc.inserted}، تخطي ${acc.skipped}، تعارضات مالية ${acc.conflicts.size}",
                createdAt = nowDisplayString()
            )
        )

        return JsonImportResult(
            strategy = JsonImportStrategy.MERGE_IMPORT,
            safetyBackupPath = "",
            insertedCount = acc.inserted,
            skippedExistingCount = acc.skipped,
            financialConflicts = acc.conflicts,
            totalTablesProcessed = AppDatabase.ALL_TABLE_NAMES.size,
            importedAt = nowDisplayString()
        )
    }

    private suspend fun mergeMasterEntities(
        dao: AccountingDao,
        t: JsonBackupTables,
        acc: MergeAccumulator
    ): Set<Int> {
        val existingBranchIds = dao.getBranches().map { it.id }.toMutableSet()
        t.branches.forEach { item ->
            if (item.id in existingBranchIds) acc.skipped++
            else if (dao.insertIgnoreBranch(item) > 0) { existingBranchIds += item.id; acc.inserted++ } else acc.skipped++
        }

        val existingWhIds = dao.getWarehouses().map { it.id }.toMutableSet()
        t.warehouses.forEach { item ->
            if (item.id in existingWhIds) acc.skipped++
            else if (dao.insertIgnoreWarehouse(item) > 0) { existingWhIds += item.id; acc.inserted++ } else acc.skipped++
        }

        val existingCatIds = dao.getCategories().map { it.id }.toMutableSet()
        t.categories.forEach { item ->
            if (item.id in existingCatIds) acc.skipped++
            else if (dao.insertIgnoreCategory(item) > 0) { existingCatIds += item.id; acc.inserted++ } else acc.skipped++
        }

        val existingUnitIds = dao.getUnits().map { it.id }.toMutableSet()
        t.units.forEach { item ->
            if (item.id in existingUnitIds) acc.skipped++
            else if (dao.insertIgnoreUnit(item) > 0) { existingUnitIds += item.id; acc.inserted++ } else acc.skipped++
        }

        val existingCurrIds = dao.getCurrencies().map { it.id }.toMutableSet()
        t.currencies.forEach { item ->
            if (item.id in existingCurrIds) acc.skipped++
            else if (dao.insertIgnoreCurrency(item) > 0) { existingCurrIds += item.id; acc.inserted++ } else acc.skipped++
        }

        val existingAccounts = dao.getAccounts()
        val existingAccIds = existingAccounts.map { it.id }.toMutableSet()
        val existingAccCodes = existingAccounts.map { it.code }.toMutableSet()
        t.accounts.forEach { item ->
            if (item.id in existingAccIds || item.code in existingAccCodes) {
                if (item.id in existingAccIds) acc.skipped++ else acc.conflicts += "حساب محاسبي ${item.code} (${item.name}): متعارض مع حساب حالي"
            } else if (dao.insertIgnoreAccount(item) > 0) {
                existingAccIds += item.id; existingAccCodes += item.code; acc.inserted++
            } else acc.skipped++
        }

        val existingUsers = dao.getUsers()
        val existingUserIds = existingUsers.map { it.id }.toMutableSet()
        val existingUsernames = existingUsers.map { it.username.lowercase(Locale.US) }.toMutableSet()
        t.users.forEach { item ->
            val uname = item.username.lowercase(Locale.US)
            if (item.id in existingUserIds || uname in existingUsernames) {
                acc.skipped++
            } else {
                val safePwd = when {
                    item.password.isBlank() -> PasswordHasher.lockedMarker()
                    PasswordHasher.isHashed(item.password) || PasswordHasher.isLocked(item.password) -> item.password
                    else -> PasswordHasher.hashPassword(item.password)
                }
                val safeUser = item.copy(password = safePwd)
                if (dao.insertIgnoreUser(safeUser) > 0) {
                    existingUserIds += item.id
                    existingUsernames += uname
                    acc.inserted++
                } else acc.skipped++
            }
        }

        val existingProdIds = dao.getProducts().map { it.id }.toMutableSet()
        t.products.forEach { item ->
            if (item.id in existingProdIds) acc.skipped++
            else if (dao.insertIgnoreProduct(item) > 0) { existingProdIds += item.id; acc.inserted++ } else acc.skipped++
        }

        val existingStocks = dao.getAllProductStocks()
        val existingStockIds = existingStocks.map { it.id }.toMutableSet()
        val existingStockPairs = existingStocks.map { it.productId to it.warehouseId }.toMutableSet()
        t.product_stock.forEach { item ->
            val pair = item.productId to item.warehouseId
            if (item.id in existingStockIds || pair in existingStockPairs || item.productId !in existingProdIds) {
                acc.skipped++
            } else if (dao.insertIgnoreProductStock(item) > 0) {
                existingStockIds += item.id; existingStockPairs += pair; acc.inserted++
            } else acc.skipped++
        }

        val existingProductUnits = dao.getAllProductUnits()
        val existingPuIds = existingProductUnits.map { it.id }.toMutableSet()
        val existingPuPairs = existingProductUnits.map { it.productStockId to it.unitId }.toMutableSet()
        t.product_units.forEach { item ->
            val pair = item.productStockId to item.unitId
            if (item.id in existingPuIds || pair in existingPuPairs || item.productStockId !in existingStockIds) {
                acc.skipped++
            } else if (dao.insertIgnoreProductUnit(item) > 0) {
                existingPuIds += item.id; existingPuPairs += pair; acc.inserted++
            } else acc.skipped++
        }

        val existingCustIds = dao.getCustomers().map { it.id }.toMutableSet()
        t.customers.forEach { item ->
            if (item.id in existingCustIds) acc.skipped++
            else if (dao.insertIgnoreCustomer(item) > 0) { existingCustIds += item.id; acc.inserted++ } else acc.skipped++
        }

        val existingSuppIds = dao.getSuppliers().map { it.id }.toMutableSet()
        t.suppliers.forEach { item ->
            if (item.id in existingSuppIds) acc.skipped++
            else if (dao.insertIgnoreSupplier(item) > 0) { existingSuppIds += item.id; acc.inserted++ } else acc.skipped++
        }
        return existingAccIds
    }

    private suspend fun mergeInvoicesAndInventory(
        dao: AccountingDao,
        t: JsonBackupTables,
        acc: MergeAccumulator
    ) {
        val existingSales = dao.getSalesInvoices().associateBy { it.id }
        val existingSalesNos = existingSales.values.map { it.no }.toMutableSet()
        val acceptedSalesIds = mutableSetOf<Int>()
        t.invoice_sales.forEach { inv ->
            val current = existingSales[inv.id]
            when {
                current != null && current == inv -> acc.skipped++
                current != null || inv.no in existingSalesNos -> {
                    acc.conflicts += "فاتورة مبيعات #${inv.no} (ID=${inv.id}): متعارضة مع فاتورة حالية ولم تُدمج"
                }
                dao.insertIgnoreSalesInvoice(inv) > 0 -> {
                    acceptedSalesIds += inv.id; existingSalesNos += inv.no; acc.inserted++
                }
                else -> acc.skipped++
            }
        }
        t.invoice_sales_items.forEach { item ->
            if (item.invoiceId in acceptedSalesIds) {
                if (dao.insertIgnoreSalesInvoiceItem(item) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingSalesRet = dao.getSalesReturns().associateBy { it.id }
        val existingSalesRetNos = existingSalesRet.values.map { it.invoiceNo }.toMutableSet()
        val acceptedSalesRetIds = mutableSetOf<Int>()
        t.sales_returns.forEach { ret ->
            val current = existingSalesRet[ret.id]
            when {
                current != null && current == ret -> acc.skipped++
                current != null || ret.invoiceNo in existingSalesRetNos -> {
                    acc.conflicts += "مردود مبيعات #${ret.invoiceNo} (ID=${ret.id}): متعارض مع سجل حالي ولم يُدمج"
                }
                dao.insertIgnoreSalesReturn(ret) > 0 -> {
                    acceptedSalesRetIds += ret.id; existingSalesRetNos += ret.invoiceNo; acc.inserted++
                }
                else -> acc.skipped++
            }
        }
        t.sales_return_items.forEach { item ->
            if (item.salesReturnId in acceptedSalesRetIds) {
                if (dao.insertIgnoreSalesReturnItem(item) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingPurch = dao.getPurchaseInvoices().associateBy { it.id }
        val existingPurchNos = existingPurch.values.map { it.invoiceNo }.toMutableSet()
        val acceptedPurchIds = mutableSetOf<Int>()
        t.invoice_purchases.forEach { inv ->
            val current = existingPurch[inv.id]
            when {
                current != null && current == inv -> acc.skipped++
                current != null || inv.invoiceNo in existingPurchNos -> {
                    acc.conflicts += "فاتورة مشتريات #${inv.invoiceNo} (ID=${inv.id}): متعارضة مع فاتورة حالية ولم تُدمج"
                }
                dao.insertIgnorePurchaseInvoice(inv) > 0 -> {
                    acceptedPurchIds += inv.id; existingPurchNos += inv.invoiceNo; acc.inserted++
                }
                else -> acc.skipped++
            }
        }
        t.invoice_purchase_items.forEach { item ->
            if (item.invoiceId in acceptedPurchIds) {
                if (dao.insertIgnorePurchaseInvoiceItem(item) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingPurchRet = dao.getPurchaseReturns().associateBy { it.id }
        val existingPurchRetNos = existingPurchRet.values.map { it.invoiceNo }.toMutableSet()
        val acceptedPurchRetIds = mutableSetOf<Int>()
        t.purchase_returns.forEach { ret ->
            val current = existingPurchRet[ret.id]
            when {
                current != null && current == ret -> acc.skipped++
                current != null || ret.invoiceNo in existingPurchRetNos -> {
                    acc.conflicts += "مردود مشتريات #${ret.invoiceNo} (ID=${ret.id}): متعارض مع سجل حالي ولم يُدمج"
                }
                dao.insertIgnorePurchaseReturn(ret) > 0 -> {
                    acceptedPurchRetIds += ret.id; existingPurchRetNos += ret.invoiceNo; acc.inserted++
                }
                else -> acc.skipped++
            }
        }
        t.purchase_return_items.forEach { item ->
            if (item.purchaseReturnId in acceptedPurchRetIds) {
                if (dao.insertIgnorePurchaseReturnItem(item) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingAdj = dao.getInventoryAdjustments().associateBy { it.id }
        val existingAdjNos = existingAdj.values.map { it.no }.toMutableSet()
        val acceptedAdjIds = mutableSetOf<Int>()
        t.inventory_adjustments.forEach { adj ->
            val current = existingAdj[adj.id]
            when {
                current != null && current == adj -> acc.skipped++
                current != null || adj.no in existingAdjNos -> {
                    acc.conflicts += "محضر جرد #${adj.no} (ID=${adj.id}): متعارض مع سجل حالي ولم يُدمج"
                }
                dao.insertIgnoreInventoryAdjustment(adj) > 0 -> {
                    acceptedAdjIds += adj.id; existingAdjNos += adj.no; acc.inserted++
                }
                else -> acc.skipped++
            }
        }
        t.inventory_adjustment_items.forEach { item ->
            if (item.adjustmentId in acceptedAdjIds) {
                if (dao.insertIgnoreInventoryAdjustmentItem(item) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingMovements = dao.getStockMovements().associateBy { it.id }
        t.stock_movements.forEach { mov ->
            val current = existingMovements[mov.id]
            when {
                current != null && current == mov -> acc.skipped++
                current != null -> acc.conflicts += "حركة مخزنية (ID=${mov.id}): متعارضة مع حركة حالية ولم تُدمج"
                dao.insertIgnoreStockMovement(mov) > 0 -> acc.inserted++
                else -> acc.skipped++
            }
        }
    }

    private suspend fun mergeAccountingAndVouchers(
        dao: AccountingDao,
        t: JsonBackupTables,
        existingAccIds: Set<Int>,
        acc: MergeAccumulator
    ) {
        val existingJournal = dao.getJournalEntries().associateBy { it.id }
        val acceptedJournalIds = mutableSetOf<Int>()
        t.journal_entries.forEach { je ->
            val current = existingJournal[je.id]
            when {
                current != null && current == je -> acc.skipped++
                current != null -> {
                    acc.conflicts += "قيد يومية #${je.id} (${je.description}): متعارض مع قيد حالي ولم يُدمج"
                }
                dao.insertIgnoreJournalEntry(je) > 0 -> {
                    acceptedJournalIds += je.id; acc.inserted++
                }
                else -> acc.skipped++
            }
        }
        t.journal_lines.forEach { line ->
            if (line.journalEntryId in acceptedJournalIds && line.accountId in existingAccIds) {
                if (dao.insertIgnoreJournalLine(line) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingFiscalYearIds = dao.getFiscalYears().map { it.id }.toMutableSet()
        t.fiscal_years.forEach { fy ->
            if (fy.id in existingFiscalYearIds) acc.skipped++
            else if (dao.insertIgnoreFiscalYear(fy) > 0) { existingFiscalYearIds += fy.id; acc.inserted++ } else acc.skipped++
        }
        val existingPeriodIds = dao.getFinancialPeriods().map { it.id }.toMutableSet()
        t.financial_periods.forEach { fp ->
            if (fp.id in existingPeriodIds) acc.skipped++
            else if (dao.insertIgnoreFinancialPeriod(fp) > 0) { existingPeriodIds += fp.id; acc.inserted++ } else acc.skipped++
        }

        val existingRec = dao.getReceiptVouchers().associateBy { it.id }
        val existingRecNos = existingRec.values.map { it.no }.toMutableSet()
        val acceptedRecIds = mutableSetOf<Int>()
        t.receipt_vouchers.forEach { v ->
            val current = existingRec[v.id]
            when {
                current != null && current == v -> acc.skipped++
                current != null || v.no in existingRecNos -> acc.conflicts += "سند قبض #${v.no} (ID=${v.id}): متعارض مع سجل حالي"
                dao.insertIgnoreReceiptVoucher(v) > 0 -> { acceptedRecIds += v.id; existingRecNos += v.no; acc.inserted++ }
                else -> acc.skipped++
            }
        }
        t.receipt_voucher_allocations.forEach { alloc ->
            if (alloc.voucherId in acceptedRecIds) {
                if (dao.insertIgnoreReceiptVoucherAllocation(alloc) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingPay = dao.getPaymentVouchers().associateBy { it.id }
        val existingPayNos = existingPay.values.map { it.no }.toMutableSet()
        val acceptedPayIds = mutableSetOf<Int>()
        t.payment_vouchers.forEach { v ->
            val current = existingPay[v.id]
            when {
                current != null && current == v -> acc.skipped++
                current != null || v.no in existingPayNos -> acc.conflicts += "سند صرف #${v.no} (ID=${v.id}): متعارض مع سجل حالي"
                dao.insertIgnorePaymentVoucher(v) > 0 -> { acceptedPayIds += v.id; existingPayNos += v.no; acc.inserted++ }
                else -> acc.skipped++
            }
        }
        t.payment_voucher_allocations.forEach { alloc ->
            if (alloc.voucherId in acceptedPayIds) {
                if (dao.insertIgnorePaymentVoucherAllocation(alloc) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingExpenses = dao.getExpenses().associateBy { it.id }
        val existingExpenseNos = existingExpenses.values.map { it.no }.toMutableSet()
        t.expenses.forEach { exp ->
            val current = existingExpenses[exp.id]
            when {
                current != null && current == exp -> acc.skipped++
                current != null || exp.no in existingExpenseNos -> acc.conflicts += "مصروف #${exp.no} (ID=${exp.id}): متعارض مع سجل حالي"
                dao.insertIgnoreExpense(exp) > 0 -> { existingExpenseNos += exp.no; acc.inserted++ }
                else -> acc.skipped++
            }
        }

        val existingBatches = dao.getOpeningBalanceBatches().associateBy { it.id }
        val existingBatchNos = existingBatches.values.map { it.no }.toMutableSet()
        val acceptedBatchIds = mutableSetOf<Int>()
        t.opening_balance_batches.forEach { b ->
            val current = existingBatches[b.id]
            when {
                current != null && current == b -> acc.skipped++
                current != null || b.no in existingBatchNos -> acc.conflicts += "دفعة أرصدة افتتاحية #${b.no} (ID=${b.id}): متعارضة مع سجل حالي"
                dao.insertIgnoreOpeningBalanceBatch(b) > 0 -> { acceptedBatchIds += b.id; existingBatchNos += b.no; acc.inserted++ }
                else -> acc.skipped++
            }
        }
        t.opening_balance_lines.forEach { l ->
            if (l.batchId in acceptedBatchIds) {
                if (dao.insertIgnoreOpeningBalanceLine(l) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }
    }

    private suspend fun mergePhase3ControlAndLogs(
        dao: AccountingDao,
        t: JsonBackupTables,
        acc: MergeAccumulator
    ) {
        t.inventory_policies.forEach { pol ->
            if (dao.getInventoryPolicy() == null && dao.insertIgnoreInventoryPolicy(pol) > 0) acc.inserted++ else acc.skipped++
        }

        val existingProductBatches = dao.getProductBatches().associateBy { it.id }
        val existingBatchKeys = existingProductBatches.values.map { Triple(it.productId, it.warehouseId, it.batchNo.lowercase(Locale.US)) }.toMutableSet()
        t.product_batches.forEach { b ->
            val key = Triple(b.productId, b.warehouseId, b.batchNo.lowercase(Locale.US))
            if (b.id in existingProductBatches || key in existingBatchKeys) {
                acc.skipped++
            } else if (dao.insertIgnoreProductBatch(b) > 0) {
                existingBatchKeys += key; acc.inserted++
            } else acc.skipped++
        }

        val existingTransfers = dao.getWarehouseTransfers().associateBy { it.id }
        val existingTransferNos = existingTransfers.values.map { it.no }.toMutableSet()
        val acceptedTransferIds = mutableSetOf<Int>()
        t.warehouse_transfers.forEach { tr ->
            val current = existingTransfers[tr.id]
            when {
                current != null && current == tr -> acc.skipped++
                current != null || tr.no in existingTransferNos -> acc.conflicts += "تحويل مخزني #${tr.no} (ID=${tr.id}): متعارض مع سجل حالي"
                dao.insertIgnoreWarehouseTransfer(tr) > 0 -> { acceptedTransferIds += tr.id; existingTransferNos += tr.no; acc.inserted++ }
                else -> acc.skipped++
            }
        }
        t.warehouse_transfer_items.forEach { it ->
            if (it.transferId in acceptedTransferIds) {
                if (dao.insertIgnoreWarehouseTransferItem(it) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingCounts = dao.getStockCountSessions().associateBy { it.id }
        val existingCountNos = existingCounts.values.map { it.no }.toMutableSet()
        val acceptedCountIds = mutableSetOf<Int>()
        t.stock_count_sessions.forEach { sc ->
            val current = existingCounts[sc.id]
            when {
                current != null && current == sc -> acc.skipped++
                current != null || sc.no in existingCountNos -> acc.conflicts += "جلسة جرد #${sc.no} (ID=${sc.id}): متعارضة مع سجل حالي"
                dao.insertIgnoreStockCountSession(sc) > 0 -> { acceptedCountIds += sc.id; existingCountNos += sc.no; acc.inserted++ }
                else -> acc.skipped++
            }
        }
        t.stock_count_items.forEach { item ->
            if (item.sessionId in acceptedCountIds) {
                if (dao.insertIgnoreStockCountItem(item) > 0) acc.inserted++ else acc.skipped++
            } else acc.skipped++
        }

        val existingTaxConfigs = dao.getTaxConfigs().associateBy { it.id }
        val existingTaxCodes = existingTaxConfigs.values.map { it.code.uppercase(Locale.US) }.toMutableSet()
        t.tax_configs.forEach { tc ->
            val current = existingTaxConfigs[tc.id]
            val codeKey = tc.code.uppercase(Locale.US)
            if (current != null || codeKey in existingTaxCodes) {
                acc.skipped++
            } else if (dao.insertIgnoreTaxConfig(tc) > 0) {
                existingTaxCodes += codeKey
                acc.inserted++
            } else acc.skipped++
        }

        val existingAuditIds = dao.getAllAuditLogs().map { it.id }.toSet()
        t.audit_logs.forEach { log ->
            if (log.id in existingAuditIds) acc.skipped++
            else if (dao.insertIgnoreAuditLog(log) > 0) acc.inserted++ else acc.skipped++
        }

        val existingSeqs = dao.getAllSequences().associateBy { it.name }
        t.sequences.forEach { seq ->
            val current = existingSeqs[seq.name]
            if (current == null) {
                if (dao.insertIgnoreSequence(seq) > 0) acc.inserted++ else acc.skipped++
            } else {
                acc.skipped++
            }
        }
    }
}
