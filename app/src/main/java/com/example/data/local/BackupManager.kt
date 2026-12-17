package com.example.data.local

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AppGeneralSettings(
    val companyName: String = "نظام البسيط المحاسبي والمخزني",
    val taxNumber: String = "",
    val companyPhone: String = "",
    val companyAddress: String = "",
    val themeMode: String = "system", // "system" | "light" | "dark"
    val defaultBranchId: Int = 1,
    val defaultWarehouseId: Int = 1,
    val defaultCurrencyId: Int = 1,
    val lastBackupAt: String = ""
)

data class FullBackupPayload(
    val format: String = "albasit_backup_v1",
    val version: Int = 1,
    val createdAt: String,
    val appName: String = "نظام البسيط المحاسبي والمخزني",
    val settings: AppGeneralSettings = AppGeneralSettings(),
    val branches: List<BranchEntity> = emptyList(),
    val warehouses: List<WarehouseEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val units: List<UnitEntity> = emptyList(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val users: List<UserEntity> = emptyList(),
    val products: List<ProductEntity> = emptyList(),
    val productStocks: List<ProductStockEntity> = emptyList(),
    val productUnits: List<ProductUnitEntity> = emptyList(),
    val customers: List<CustomerEntity> = emptyList(),
    val suppliers: List<SupplierEntity> = emptyList(),
    val salesInvoices: List<InvoiceSalesEntity> = emptyList(),
    val salesInvoiceItems: List<InvoiceSalesItemEntity> = emptyList(),
    val salesReturns: List<SalesReturnEntity> = emptyList(),
    val salesReturnItems: List<SalesReturnItemEntity> = emptyList(),
    val purchaseInvoices: List<InvoicePurchaseEntity> = emptyList(),
    val purchaseInvoiceItems: List<InvoicePurchaseItemEntity> = emptyList(),
    val purchaseReturns: List<PurchaseReturnEntity> = emptyList(),
    val purchaseReturnItems: List<PurchaseReturnItemEntity> = emptyList(),
    val stockMovements: List<StockMovementEntity> = emptyList(),
    val inventoryAdjustments: List<InventoryAdjustmentEntity> = emptyList(),
    val inventoryAdjustmentItems: List<InventoryAdjustmentItemEntity> = emptyList(),
    val accounts: List<AccountEntity> = emptyList(),
    val journalEntries: List<JournalEntryEntity> = emptyList(),
    val journalLines: List<JournalLineEntity> = emptyList(),
    val fiscalYears: List<FiscalYearEntity> = emptyList(),
    val financialPeriods: List<FinancialPeriodEntity> = emptyList(),
    val receiptVouchers: List<ReceiptVoucherEntity> = emptyList(),
    val receiptVoucherAllocations: List<ReceiptVoucherAllocationEntity> = emptyList(),
    val paymentVouchers: List<PaymentVoucherEntity> = emptyList(),
    val paymentVoucherAllocations: List<PaymentVoucherAllocationEntity> = emptyList(),
    val expenses: List<ExpenseEntity> = emptyList(),
    val openingBalanceBatches: List<OpeningBalanceBatchEntity> = emptyList(),
    val openingBalanceLines: List<OpeningBalanceLineEntity> = emptyList(),
    val taxConfigs: List<TaxConfigEntity> = emptyList(),
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val sequences: List<SequenceEntity> = emptyList()
)

class BackupManager(
    private val context: Context
) {
    private val db: AppDatabase get() = AppDatabase.getInstance(context)
    private val moshi: Moshi = Moshi.Builder()
        .add(BigDecimalJsonAdapter())
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val adapter = moshi.adapter(FullBackupPayload::class.java).indent("  ")

    private fun nowString(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    suspend fun exportToUri(
        uri: Uri,
        currentSettings: AppGeneralSettings,
        encryptionPassphrase: String? = null
    ): String = withContext(Dispatchers.IO) {
        val timestamp = nowString()
        val currentDb = db
        val dao = currentDb.dao()
        val payload = currentDb.withTransaction {
            FullBackupPayload(
                createdAt = timestamp,
                settings = currentSettings.copy(lastBackupAt = timestamp),
                branches = dao.getBranches(),
                warehouses = dao.getWarehouses(),
                categories = dao.getCategories(),
                units = dao.getUnits(),
                currencies = dao.getCurrencies(),
                users = dao.getUsers().map { it.copy(password = "") },
                products = dao.getProducts(),
                productStocks = dao.getAllProductStocks(),
                productUnits = dao.getAllProductUnits(),
                customers = dao.getCustomers(),
                suppliers = dao.getSuppliers(),
                salesInvoices = dao.getSalesInvoices(),
                salesInvoiceItems = dao.getAllSalesInvoiceItems(),
                salesReturns = dao.getSalesReturns(),
                salesReturnItems = dao.getAllSalesReturnItems(),
                purchaseInvoices = dao.getPurchaseInvoices(),
                purchaseInvoiceItems = dao.getAllPurchaseInvoiceItems(),
                purchaseReturns = dao.getPurchaseReturns(),
                purchaseReturnItems = dao.getAllPurchaseReturnItems(),
                stockMovements = dao.getStockMovements(),
                inventoryAdjustments = dao.getInventoryAdjustments(),
                inventoryAdjustmentItems = dao.getAllInventoryAdjustmentItems(),
                accounts = dao.getAccounts(),
                journalEntries = dao.getJournalEntries(),
                journalLines = dao.getAllJournalLines(),
                fiscalYears = dao.getFiscalYears(),
                financialPeriods = dao.getFinancialPeriods(),
                receiptVouchers = dao.getReceiptVouchers(),
                receiptVoucherAllocations = dao.getAllReceiptVoucherAllocations(),
                paymentVouchers = dao.getPaymentVouchers(),
                paymentVoucherAllocations = dao.getAllPaymentVoucherAllocations(),
                expenses = dao.getExpenses(),
                openingBalanceBatches = dao.getOpeningBalanceBatches(),
                openingBalanceLines = dao.getAllOpeningBalanceLines(),
                taxConfigs = dao.getTaxConfigs(),
                auditLogs = dao.getAllAuditLogs(),
                sequences = dao.getAllSequences()
            )
        }
        val plainBytes = adapter.toJson(payload).toByteArray(Charsets.UTF_8)
        val bytesToWrite = if (!encryptionPassphrase.isNullOrBlank()) {
            BackupEncryptionHelper.encrypt(plainBytes, encryptionPassphrase)
        } else {
            plainBytes
        }
        val stream = context.contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("تعذر فتح ملف النسخة الاحتياطية للحفظ")
        stream.use { out ->
            out.write(bytesToWrite)
            out.flush()
        }
        dao.insertAuditLog(
            AuditLogEntity(
                tableName = "backup",
                action = "BACKUP_CREATE",
                userName = "النظام",
                summary = com.example.security.AuditSanitizer.sanitize("تم إنشاء نسخة احتياطية JSON ($timestamp)"),
                createdAt = timestamp
            )
        )
        timestamp
    }

    suspend fun restoreFromUri(uri: Uri, decryptionPassphrase: String? = null): FullBackupPayload =
        withContext(Dispatchers.IO) {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر قراءة ملف النسخة الاحتياطية")
            val rawBytes = stream.use { it.readBytes() }
            val plainBytes = if (BackupEncryptionHelper.isEncryptedPayload(rawBytes)) {
                BackupEncryptionHelper.decrypt(rawBytes, decryptionPassphrase.orEmpty())
            } else {
                rawBytes
            }
            val json = plainBytes.toString(Charsets.UTF_8)
            val payload = runCatching { adapter.fromJson(json) }.getOrNull()
                ?: throw IllegalArgumentException("ملف النسخة الاحتياطية غير صالح أو تالف")

            require(payload.format == "albasit_backup_v1") {
                "صيغة النسخة الاحتياطية غير مدعومة"
            }
            require(payload.users.isNotEmpty() && payload.accounts.isNotEmpty()) {
                "ملف النسخة الاحتياطية لا يحتوي على بيانات نظام أساسية صالحة"
            }

            val currentDb = db
            val dao = currentDb.dao()
            currentDb.withTransaction {
                val existingHashes = dao.getUsers().associate {
                    it.username.lowercase(Locale.US) to it.password
                }
                val safeUsers = payload.users.map { imported ->
                    val resolved = when {
                        imported.password.isBlank() -> {
                            existingHashes[imported.username.lowercase(Locale.US)]
                                ?: com.example.security.PasswordHasher.lockedMarker()
                        }
                        com.example.security.PasswordHasher.isHashed(imported.password) ||
                            com.example.security.PasswordHasher.isLocked(imported.password) -> imported.password
                        else -> com.example.security.PasswordHasher.hashPassword(imported.password)
                    }
                    imported.copy(password = resolved)
                }

                currentDb.clearAllTables()
                if (payload.branches.isNotEmpty()) dao.insertAllBranches(payload.branches)
                if (payload.warehouses.isNotEmpty()) dao.insertAllWarehouses(payload.warehouses)
                if (payload.categories.isNotEmpty()) dao.insertAllCategories(payload.categories)
                if (payload.units.isNotEmpty()) dao.insertAllUnits(payload.units)
                if (payload.currencies.isNotEmpty()) dao.insertAllCurrencies(payload.currencies)
                if (safeUsers.isNotEmpty()) dao.insertAllUsers(safeUsers)
                if (payload.products.isNotEmpty()) dao.insertAllProducts(payload.products)
                if (payload.productStocks.isNotEmpty()) dao.insertAllProductStocks(payload.productStocks)
                if (payload.productUnits.isNotEmpty()) dao.insertAllProductUnits(payload.productUnits)
                if (payload.customers.isNotEmpty()) dao.insertAllCustomers(payload.customers)
                if (payload.suppliers.isNotEmpty()) dao.insertAllSuppliers(payload.suppliers)
                if (payload.salesInvoices.isNotEmpty()) dao.insertAllSalesInvoices(payload.salesInvoices)
                if (payload.salesInvoiceItems.isNotEmpty()) dao.insertAllSalesInvoiceItems(payload.salesInvoiceItems)
                if (payload.salesReturns.isNotEmpty()) dao.insertAllSalesReturns(payload.salesReturns)
                if (payload.salesReturnItems.isNotEmpty()) dao.insertAllSalesReturnItems(payload.salesReturnItems)
                if (payload.purchaseInvoices.isNotEmpty()) dao.insertAllPurchaseInvoices(payload.purchaseInvoices)
                if (payload.purchaseInvoiceItems.isNotEmpty()) dao.insertAllPurchaseInvoiceItems(payload.purchaseInvoiceItems)
                if (payload.purchaseReturns.isNotEmpty()) dao.insertAllPurchaseReturns(payload.purchaseReturns)
                if (payload.purchaseReturnItems.isNotEmpty()) dao.insertAllPurchaseReturnItems(payload.purchaseReturnItems)
                if (payload.stockMovements.isNotEmpty()) dao.insertAllStockMovements(payload.stockMovements)
                if (payload.inventoryAdjustments.isNotEmpty()) dao.insertAllInventoryAdjustments(payload.inventoryAdjustments)
                if (payload.inventoryAdjustmentItems.isNotEmpty()) dao.insertAllInventoryAdjustmentItems(payload.inventoryAdjustmentItems)
                if (payload.accounts.isNotEmpty()) dao.insertAllAccounts(payload.accounts)
                if (payload.journalEntries.isNotEmpty()) dao.insertAllJournalEntries(payload.journalEntries)
                if (payload.journalLines.isNotEmpty()) dao.insertAllJournalLines(payload.journalLines)
                if (payload.fiscalYears.isNotEmpty()) dao.insertAllFiscalYears(payload.fiscalYears)
                if (payload.financialPeriods.isNotEmpty()) dao.insertAllFinancialPeriods(payload.financialPeriods)
                if (payload.receiptVouchers.isNotEmpty()) dao.insertAllReceiptVouchers(payload.receiptVouchers)
                if (payload.receiptVoucherAllocations.isNotEmpty()) dao.insertAllReceiptVoucherAllocations(payload.receiptVoucherAllocations)
                if (payload.paymentVouchers.isNotEmpty()) dao.insertAllPaymentVouchers(payload.paymentVouchers)
                if (payload.paymentVoucherAllocations.isNotEmpty()) dao.insertAllPaymentVoucherAllocations(payload.paymentVoucherAllocations)
                if (payload.expenses.isNotEmpty()) dao.insertAllExpenses(payload.expenses)
                if (payload.openingBalanceBatches.isNotEmpty()) dao.insertAllOpeningBalanceBatches(payload.openingBalanceBatches)
                if (payload.openingBalanceLines.isNotEmpty()) dao.insertAllOpeningBalanceLines(payload.openingBalanceLines)
                if (payload.taxConfigs.isNotEmpty()) dao.insertAllTaxConfigs(payload.taxConfigs)
                if (payload.auditLogs.isNotEmpty()) dao.insertAllAuditLogs(payload.auditLogs)
                if (payload.sequences.isNotEmpty()) dao.insertAllSequences(payload.sequences)
                dao.insertAuditLog(
                    AuditLogEntity(
                        tableName = "backup",
                        action = "BACKUP_RESTORE",
                        userName = "النظام",
                        summary = com.example.security.AuditSanitizer.sanitize(
                            "تمت استعادة نسخة احتياطية بتاريخ ${payload.createdAt}"
                        ),
                        createdAt = nowString()
                    )
                )
            }
            payload
        }
}
