package com.example.data.local

import com.squareup.moshi.Json
import java.io.File

enum class BackupType(val labelAr: String) {
    SQLITE_FULL("SQLite كامل"),
    JSON_FULL("JSON كامل"),
    SAFETY_SQLITE("نسخة أمان تلقائية")
}

enum class BackupValidationStatus(val labelAr: String) {
    VALID("صالح ومُتحقق منه"),
    INVALID("تالف أو غير متوافق"),
    UNVERIFIED("غير متحقق")
}

enum class JsonImportStrategy(val labelAr: String) {
    FULL_RESTORE("استعادة كاملة (استبدال البيانات الحالية)"),
    MERGE_IMPORT("دمج السجلات الجديدة فقط")
}

data class DatabaseInfoSnapshot(
    val databaseName: String = AppDatabase.DATABASE_NAME,
    val databasePath: String = "",
    val sizeBytes: Long = 0L,
    val walSizeBytes: Long = 0L,
    val tableCount: Int = AppDatabase.ALL_TABLE_NAMES.size,
    val databaseVersion: Int = AppDatabase.DATABASE_VERSION,
    val journalMode: String = "WAL",
    val lastBackupAt: String = "",
    val statusLabel: String = "سليم ومتصل",
    val isHealthy: Boolean = true,
    val totalRecordsCount: Int = 0
)

data class SqliteBackupInspection(
    val stagingFile: File,
    val displayName: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val databaseVersion: Int,
    val tableCount: Int,
    val integrityOk: Boolean,
    val integrityMessage: String,
    val isCompatible: Boolean,
    val requiresMigration: Boolean,
    val errorMessage: String? = null
)

data class SqliteBackupResult(
    val fileName: String,
    val uriString: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val databaseVersion: Int,
    val tableCount: Int,
    val integrityMessage: String,
    val createdAt: String
)

data class SqliteRestoreResult(
    val restoredFromName: String,
    val safetyBackupPath: String,
    val previousVersion: Int,
    val restoredVersion: Int,
    val tableCount: Int,
    val integrityOk: Boolean,
    val serverRestarted: Boolean,
    val sha256: String,
    val restoredAt: String
)

data class JsonBackupTables(
    @Json(name = "branches") val branches: List<BranchEntity> = emptyList(),
    @Json(name = "warehouses") val warehouses: List<WarehouseEntity> = emptyList(),
    @Json(name = "categories") val categories: List<CategoryEntity> = emptyList(),
    @Json(name = "units") val units: List<UnitEntity> = emptyList(),
    @Json(name = "currencies") val currencies: List<CurrencyEntity> = emptyList(),
    @Json(name = "users") val users: List<UserEntity> = emptyList(),
    @Json(name = "products") val products: List<ProductEntity> = emptyList(),
    @Json(name = "product_stock") val product_stock: List<ProductStockEntity> = emptyList(),
    @Json(name = "product_units") val product_units: List<ProductUnitEntity> = emptyList(),
    @Json(name = "customers") val customers: List<CustomerEntity> = emptyList(),
    @Json(name = "suppliers") val suppliers: List<SupplierEntity> = emptyList(),
    @Json(name = "invoice_sales") val invoice_sales: List<InvoiceSalesEntity> = emptyList(),
    @Json(name = "invoice_sales_items") val invoice_sales_items: List<InvoiceSalesItemEntity> = emptyList(),
    @Json(name = "sales_returns") val sales_returns: List<SalesReturnEntity> = emptyList(),
    @Json(name = "sales_return_items") val sales_return_items: List<SalesReturnItemEntity> = emptyList(),
    @Json(name = "invoice_purchases") val invoice_purchases: List<InvoicePurchaseEntity> = emptyList(),
    @Json(name = "invoice_purchase_items") val invoice_purchase_items: List<InvoicePurchaseItemEntity> = emptyList(),
    @Json(name = "purchase_returns") val purchase_returns: List<PurchaseReturnEntity> = emptyList(),
    @Json(name = "purchase_return_items") val purchase_return_items: List<PurchaseReturnItemEntity> = emptyList(),
    @Json(name = "stock_movements") val stock_movements: List<StockMovementEntity> = emptyList(),
    @Json(name = "inventory_adjustments") val inventory_adjustments: List<InventoryAdjustmentEntity> = emptyList(),
    @Json(name = "inventory_adjustment_items") val inventory_adjustment_items: List<InventoryAdjustmentItemEntity> = emptyList(),
    @Json(name = "accounts") val accounts: List<AccountEntity> = emptyList(),
    @Json(name = "journal_entries") val journal_entries: List<JournalEntryEntity> = emptyList(),
    @Json(name = "journal_lines") val journal_lines: List<JournalLineEntity> = emptyList(),
    @Json(name = "fiscal_years") val fiscal_years: List<FiscalYearEntity> = emptyList(),
    @Json(name = "financial_periods") val financial_periods: List<FinancialPeriodEntity> = emptyList(),
    @Json(name = "receipt_vouchers") val receipt_vouchers: List<ReceiptVoucherEntity> = emptyList(),
    @Json(name = "receipt_voucher_allocations") val receipt_voucher_allocations: List<ReceiptVoucherAllocationEntity> = emptyList(),
    @Json(name = "payment_vouchers") val payment_vouchers: List<PaymentVoucherEntity> = emptyList(),
    @Json(name = "payment_voucher_allocations") val payment_voucher_allocations: List<PaymentVoucherAllocationEntity> = emptyList(),
    @Json(name = "expenses") val expenses: List<ExpenseEntity> = emptyList(),
    @Json(name = "opening_balance_batches") val opening_balance_batches: List<OpeningBalanceBatchEntity> = emptyList(),
    @Json(name = "opening_balance_lines") val opening_balance_lines: List<OpeningBalanceLineEntity> = emptyList(),
    @Json(name = "inventory_policies") val inventory_policies: List<InventoryPolicyEntity> = emptyList(),
    @Json(name = "warehouse_transfers") val warehouse_transfers: List<WarehouseTransferEntity> = emptyList(),
    @Json(name = "warehouse_transfer_items") val warehouse_transfer_items: List<WarehouseTransferItemEntity> = emptyList(),
    @Json(name = "product_batches") val product_batches: List<ProductBatchEntity> = emptyList(),
    @Json(name = "stock_count_sessions") val stock_count_sessions: List<StockCountSessionEntity> = emptyList(),
    @Json(name = "stock_count_items") val stock_count_items: List<StockCountItemEntity> = emptyList(),
    @Json(name = "tax_configs") val tax_configs: List<TaxConfigEntity> = emptyList(),
    @Json(name = "audit_logs") val audit_logs: List<AuditLogEntity> = emptyList(),
    @Json(name = "sequences") val sequences: List<SequenceEntity> = emptyList()
) {
    fun tableCountsMap(): Map<String, Int> = linkedMapOf(
        "branches" to branches.size,
        "warehouses" to warehouses.size,
        "categories" to categories.size,
        "units" to units.size,
        "currencies" to currencies.size,
        "users" to users.size,
        "products" to products.size,
        "product_stock" to product_stock.size,
        "product_units" to product_units.size,
        "customers" to customers.size,
        "suppliers" to suppliers.size,
        "invoice_sales" to invoice_sales.size,
        "invoice_sales_items" to invoice_sales_items.size,
        "sales_returns" to sales_returns.size,
        "sales_return_items" to sales_return_items.size,
        "invoice_purchases" to invoice_purchases.size,
        "invoice_purchase_items" to invoice_purchase_items.size,
        "purchase_returns" to purchase_returns.size,
        "purchase_return_items" to purchase_return_items.size,
        "stock_movements" to stock_movements.size,
        "inventory_adjustments" to inventory_adjustments.size,
        "inventory_adjustment_items" to inventory_adjustment_items.size,
        "accounts" to accounts.size,
        "journal_entries" to journal_entries.size,
        "journal_lines" to journal_lines.size,
        "fiscal_years" to fiscal_years.size,
        "financial_periods" to financial_periods.size,
        "receipt_vouchers" to receipt_vouchers.size,
        "receipt_voucher_allocations" to receipt_voucher_allocations.size,
        "payment_vouchers" to payment_vouchers.size,
        "payment_voucher_allocations" to payment_voucher_allocations.size,
        "expenses" to expenses.size,
        "opening_balance_batches" to opening_balance_batches.size,
        "opening_balance_lines" to opening_balance_lines.size,
        "inventory_policies" to inventory_policies.size,
        "warehouse_transfers" to warehouse_transfers.size,
        "warehouse_transfer_items" to warehouse_transfer_items.size,
        "product_batches" to product_batches.size,
        "stock_count_sessions" to stock_count_sessions.size,
        "stock_count_items" to stock_count_items.size,
        "tax_configs" to tax_configs.size,
        "audit_logs" to audit_logs.size,
        "sequences" to sequences.size
    )

    fun totalRecordCount(): Int = tableCountsMap().values.sum()
}

data class JsonBackupEnvelope(
    val backupFormatVersion: Int = 1,
    val application: String = "ERP-System-Mobile",
    val applicationVersion: String = "1.0",
    val database: String = AppDatabase.DATABASE_LOGICAL_NAME,
    val databaseVersion: Int = AppDatabase.DATABASE_VERSION,
    val createdAt: String,
    val checksumSha256: String = "",
    val settings: AppGeneralSettings? = null,
    val tables: JsonBackupTables = JsonBackupTables()
)

data class JsonBackupResult(
    val fileName: String,
    val uriString: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val tableCount: Int,
    val totalRecords: Int,
    val createdAt: String
)

data class JsonBackupInspection(
    val displayName: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val backupFormatVersion: Int,
    val application: String,
    val database: String,
    val databaseVersion: Int,
    val createdAt: String,
    val totalRecords: Int,
    val tableCounts: Map<String, Int>,
    val isLegacyFormat: Boolean,
    val isValid: Boolean,
    val requiresPassphrase: Boolean = false,
    val errorMessage: String? = null,
    val envelope: JsonBackupEnvelope? = null
)

data class JsonImportResult(
    val strategy: JsonImportStrategy,
    val safetyBackupPath: String,
    val insertedCount: Int,
    val skippedExistingCount: Int,
    val financialConflicts: List<String>,
    val totalTablesProcessed: Int,
    val importedAt: String
)

data class BackupHistoryEntry(
    val id: String,
    val fileName: String,
    val backupType: String, // BackupType.name
    val createdAt: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val validationStatus: String, // BackupValidationStatus.name
    val uriString: String? = null,
    val localPath: String? = null,
    val notes: String = ""
)
