package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        BranchEntity::class,
        WarehouseEntity::class,
        CategoryEntity::class,
        UnitEntity::class,
        CurrencyEntity::class,
        UserEntity::class,
        ProductEntity::class,
        ProductStockEntity::class,
        ProductUnitEntity::class,
        CustomerEntity::class,
        SupplierEntity::class,
        InvoiceSalesEntity::class,
        InvoiceSalesItemEntity::class,
        SalesReturnEntity::class,
        SalesReturnItemEntity::class,
        InvoicePurchaseEntity::class,
        InvoicePurchaseItemEntity::class,
        PurchaseReturnEntity::class,
        PurchaseReturnItemEntity::class,
        StockMovementEntity::class,
        InventoryAdjustmentEntity::class,
        InventoryAdjustmentItemEntity::class,
        AccountEntity::class,
        JournalEntryEntity::class,
        JournalLineEntity::class,
        AuditLogEntity::class,
        SequenceEntity::class,
        RevokedTokenEntity::class,
        FiscalYearEntity::class,
        FinancialPeriodEntity::class,
        ReceiptVoucherEntity::class,
        ReceiptVoucherAllocationEntity::class,
        PaymentVoucherEntity::class,
        PaymentVoucherAllocationEntity::class,
        ExpenseEntity::class,
        OpeningBalanceBatchEntity::class,
        OpeningBalanceLineEntity::class,
        InventoryPolicyEntity::class,
        WarehouseTransferEntity::class,
        WarehouseTransferItemEntity::class,
        ProductBatchEntity::class,
        StockCountSessionEntity::class,
        StockCountItemEntity::class,
        TaxConfigEntity::class
    ],
    version = 9,
    exportSchema = false
)
@TypeConverters(DecimalConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AccountingDao

    companion object {
        const val DATABASE_NAME = "almizan_erp.db"
        const val DATABASE_LOGICAL_NAME = "almizan_erp"
        const val DATABASE_VERSION = 9

        val CORE_V1_TABLE_NAMES = listOf(
            "branches",
            "warehouses",
            "categories",
            "units",
            "currencies",
            "users",
            "products",
            "product_stock",
            "product_units",
            "customers",
            "suppliers",
            "invoice_sales",
            "invoice_sales_items",
            "sales_returns",
            "sales_return_items",
            "invoice_purchases",
            "invoice_purchase_items",
            "purchase_returns",
            "purchase_return_items",
            "stock_movements",
            "inventory_adjustments",
            "inventory_adjustment_items",
            "accounts",
            "journal_entries",
            "journal_lines",
            "audit_logs",
            "sequences"
        )

        val PHASE2_TABLE_NAMES = listOf(
            "fiscal_years",
            "financial_periods",
            "receipt_vouchers",
            "receipt_voucher_allocations",
            "payment_vouchers",
            "payment_voucher_allocations",
            "expenses",
            "opening_balance_batches",
            "opening_balance_lines"
        )

        val PHASE3_TABLE_NAMES = listOf(
            "inventory_policies",
            "warehouse_transfers",
            "warehouse_transfer_items",
            "product_batches",
            "stock_count_sessions",
            "stock_count_items"
        )

        val PHASE4_TABLE_NAMES = listOf(
            "tax_configs"
        )

        val ALL_TABLE_NAMES = CORE_V1_TABLE_NAMES + PHASE2_TABLE_NAMES + PHASE3_TABLE_NAMES + PHASE4_TABLE_NAMES

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE users ADD COLUMN permissionsJson TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE users ADD COLUMN tokenVersion INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `revoked_tokens` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `jti` TEXT NOT NULL,
                        `userId` INTEGER NOT NULL,
                        `expiresAtEpochSec` INTEGER NOT NULL,
                        `revokedAt` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_revoked_tokens_jti` ON `revoked_tokens` (`jti`)"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            private fun addColumnIfMissing(
                db: SupportSQLiteDatabase,
                table: String,
                column: String,
                definition: String
            ) {
                val cols = hashSetOf<String>()
                db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIdx >= 0) cols.add(cursor.getString(nameIdx))
                    }
                }
                if (column !in cols) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
                }
            }

            override fun migrate(db: SupportSQLiteDatabase) {
                // Phase 2 invoice, return & journal columns
                addColumnIfMissing(db, "invoice_sales", "exchangeRate", "REAL NOT NULL DEFAULT 1.0")
                addColumnIfMissing(db, "invoice_sales", "baseNetAmount", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "invoice_sales", "paidAmount", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "invoice_sales", "financialPeriodId", "INTEGER")
                db.execSQL("UPDATE invoice_sales SET baseNetAmount = netAmount WHERE baseNetAmount = 0.0 AND netAmount != 0.0")
                db.execSQL("UPDATE invoice_sales SET paidAmount = netAmount WHERE status = 'posted' AND paymentType IN ('cash', 'transfer') AND paidAmount = 0.0")

                addColumnIfMissing(db, "sales_returns", "exchangeRate", "REAL NOT NULL DEFAULT 1.0")
                addColumnIfMissing(db, "sales_returns", "baseNetAmount", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "sales_returns", "financialPeriodId", "INTEGER")
                db.execSQL("UPDATE sales_returns SET baseNetAmount = netAmount WHERE baseNetAmount = 0.0 AND netAmount != 0.0")

                addColumnIfMissing(db, "invoice_purchases", "exchangeRate", "REAL NOT NULL DEFAULT 1.0")
                addColumnIfMissing(db, "invoice_purchases", "baseNetAmount", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "invoice_purchases", "paidAmount", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "invoice_purchases", "financialPeriodId", "INTEGER")
                db.execSQL("UPDATE invoice_purchases SET baseNetAmount = netAmount WHERE baseNetAmount = 0.0 AND netAmount != 0.0")
                db.execSQL("UPDATE invoice_purchases SET paidAmount = netAmount WHERE status = 'posted' AND paymentType IN ('cash', 'transfer') AND paidAmount = 0.0")

                addColumnIfMissing(db, "purchase_returns", "exchangeRate", "REAL NOT NULL DEFAULT 1.0")
                addColumnIfMissing(db, "purchase_returns", "baseNetAmount", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "purchase_returns", "financialPeriodId", "INTEGER")
                db.execSQL("UPDATE purchase_returns SET baseNetAmount = netAmount WHERE baseNetAmount = 0.0 AND netAmount != 0.0")

                addColumnIfMissing(db, "journal_entries", "entryNo", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "journal_entries", "referenceNo", "TEXT")
                addColumnIfMissing(db, "journal_entries", "financialPeriodId", "INTEGER")
                addColumnIfMissing(db, "journal_entries", "currencyId", "INTEGER NOT NULL DEFAULT 1")
                addColumnIfMissing(db, "journal_entries", "exchangeRate", "REAL NOT NULL DEFAULT 1.0")
                addColumnIfMissing(db, "journal_entries", "createdBy", "TEXT")
                addColumnIfMissing(db, "journal_entries", "branchId", "INTEGER")
                addColumnIfMissing(db, "journal_entries", "reversalOfId", "INTEGER")
                addColumnIfMissing(db, "journal_entries", "reversedById", "INTEGER")
                addColumnIfMissing(db, "journal_entries", "postedAt", "TEXT")
                db.execSQL("UPDATE journal_entries SET entryNo = id WHERE entryNo = 0")

                addColumnIfMissing(db, "journal_lines", "currencyId", "INTEGER NOT NULL DEFAULT 1")
                addColumnIfMissing(db, "journal_lines", "exchangeRate", "REAL NOT NULL DEFAULT 1.0")
                addColumnIfMissing(db, "journal_lines", "foreignDebit", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "journal_lines", "foreignCredit", "REAL NOT NULL DEFAULT 0.0")

                // 9 new Phase 2 tables
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `fiscal_years` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `code` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `startDate` TEXT NOT NULL,
                        `endDate` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `isDefault` INTEGER NOT NULL,
                        `closedAt` TEXT,
                        `closedBy` TEXT,
                        `closingJournalEntryId` INTEGER
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `financial_periods` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `fiscalYearId` INTEGER NOT NULL,
                        `periodNumber` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `periodType` TEXT NOT NULL,
                        `startDate` TEXT NOT NULL,
                        `endDate` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `closedAt` TEXT,
                        `closedBy` TEXT,
                        `reopenedAt` TEXT,
                        `reopenedBy` TEXT,
                        `reopenReason` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `receipt_vouchers` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `customerId` INTEGER NOT NULL,
                        `cashAccountId` INTEGER NOT NULL,
                        `paymentMethod` TEXT NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` REAL NOT NULL,
                        `amount` REAL NOT NULL,
                        `baseAmount` REAL NOT NULL,
                        `isAdvance` INTEGER NOT NULL,
                        `referenceNo` TEXT,
                        `note` TEXT,
                        `status` TEXT NOT NULL,
                        `branchId` INTEGER,
                        `financialPeriodId` INTEGER,
                        `journalEntryId` INTEGER,
                        `reversalJournalEntryId` INTEGER,
                        `createdBy` TEXT,
                        `postedAt` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `receipt_voucher_allocations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `voucherId` INTEGER NOT NULL,
                        `salesInvoiceId` INTEGER NOT NULL,
                        `allocatedAmount` REAL NOT NULL,
                        `allocatedBaseAmount` REAL NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `payment_vouchers` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `voucherType` TEXT NOT NULL,
                        `supplierId` INTEGER,
                        `payeeName` TEXT,
                        `cashAccountId` INTEGER NOT NULL,
                        `targetAccountId` INTEGER,
                        `expenseId` INTEGER,
                        `paymentMethod` TEXT NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` REAL NOT NULL,
                        `amount` REAL NOT NULL,
                        `baseAmount` REAL NOT NULL,
                        `isAdvance` INTEGER NOT NULL,
                        `referenceNo` TEXT,
                        `note` TEXT,
                        `status` TEXT NOT NULL,
                        `branchId` INTEGER,
                        `financialPeriodId` INTEGER,
                        `journalEntryId` INTEGER,
                        `reversalJournalEntryId` INTEGER,
                        `createdBy` TEXT,
                        `postedAt` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `payment_voucher_allocations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `voucherId` INTEGER NOT NULL,
                        `purchaseInvoiceId` INTEGER NOT NULL,
                        `allocatedAmount` REAL NOT NULL,
                        `allocatedBaseAmount` REAL NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `expenses` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `expenseAccountId` INTEGER NOT NULL,
                        `categoryName` TEXT NOT NULL,
                        `payeeName` TEXT,
                        `paymentMode` TEXT NOT NULL,
                        `cashAccountId` INTEGER,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` REAL NOT NULL,
                        `amount` REAL NOT NULL,
                        `taxAmount` REAL NOT NULL,
                        `netAmount` REAL NOT NULL,
                        `baseNetAmount` REAL NOT NULL,
                        `referenceNo` TEXT,
                        `note` TEXT,
                        `status` TEXT NOT NULL,
                        `branchId` INTEGER,
                        `financialPeriodId` INTEGER,
                        `journalEntryId` INTEGER,
                        `reversalJournalEntryId` INTEGER,
                        `createdBy` TEXT,
                        `postedAt` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `opening_balance_batches` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `effectiveDate` TEXT NOT NULL,
                        `fiscalYearId` INTEGER,
                        `financialPeriodId` INTEGER,
                        `autoOffsetEquity` INTEGER NOT NULL,
                        `note` TEXT,
                        `status` TEXT NOT NULL,
                        `journalEntryId` INTEGER,
                        `reversalJournalEntryId` INTEGER,
                        `createdBy` TEXT,
                        `postedAt` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `opening_balance_lines` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `batchId` INTEGER NOT NULL,
                        `targetType` TEXT NOT NULL,
                        `accountId` INTEGER NOT NULL,
                        `customerId` INTEGER,
                        `supplierId` INTEGER,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` REAL NOT NULL,
                        `debitForeign` REAL NOT NULL,
                        `creditForeign` REAL NOT NULL,
                        `debitBase` REAL NOT NULL,
                        `creditBase` REAL NOT NULL,
                        `note` TEXT
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            private fun addColumnIfMissing(
                db: SupportSQLiteDatabase,
                table: String,
                column: String,
                definition: String
            ) {
                val cols = hashSetOf<String>()
                db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIdx >= 0) cols.add(cursor.getString(nameIdx))
                    }
                }
                if (column !in cols) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
                }
            }

            override fun migrate(db: SupportSQLiteDatabase) {
                // Warehouses
                addColumnIfMissing(db, "warehouses", "code", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "warehouses", "description", "TEXT")
                addColumnIfMissing(db, "warehouses", "isActive", "INTEGER NOT NULL DEFAULT 1")
                db.execSQL("UPDATE warehouses SET code = 'WH-' || printf('%03d', no) WHERE code = ''")

                // Products & Stock
                addColumnIfMissing(db, "products", "unitPrecision", "INTEGER NOT NULL DEFAULT 2")
                addColumnIfMissing(db, "products", "trackBatch", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "products", "trackExpiry", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "products", "allowNegativeStock", "INTEGER")
                addColumnIfMissing(db, "products", "minStockLevel", "REAL NOT NULL DEFAULT 5.0")

                addColumnIfMissing(db, "product_stock", "avgCostBase", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "product_stock", "updatedAt", "TEXT")
                db.execSQL(
                    """
                    UPDATE product_stock SET avgCostBase = COALESCE(
                        (SELECT pu.costPrice FROM product_units pu WHERE pu.productStockId = product_stock.id AND pu.isBaseUnit = 1 LIMIT 1),
                        (SELECT pu.costPrice / CASE WHEN pu.factor > 0 THEN pu.factor ELSE 1.0 END FROM product_units pu WHERE pu.productStockId = product_stock.id LIMIT 1),
                        0.0
                    ) WHERE avgCostBase = 0.0
                    """.trimIndent()
                )

                // Invoice & Return lines batch support
                addColumnIfMissing(db, "invoice_sales_items", "batchId", "INTEGER")
                addColumnIfMissing(db, "invoice_sales_items", "batchNo", "TEXT")
                addColumnIfMissing(db, "invoice_sales_items", "expiryDate", "TEXT")

                addColumnIfMissing(db, "sales_return_items", "batchId", "INTEGER")
                addColumnIfMissing(db, "sales_return_items", "batchNo", "TEXT")
                addColumnIfMissing(db, "sales_return_items", "expiryDate", "TEXT")

                addColumnIfMissing(db, "invoice_purchase_items", "batchNo", "TEXT")
                addColumnIfMissing(db, "invoice_purchase_items", "manufacturingDate", "TEXT")
                addColumnIfMissing(db, "invoice_purchase_items", "expiryDate", "TEXT")

                addColumnIfMissing(db, "purchase_return_items", "batchId", "INTEGER")
                addColumnIfMissing(db, "purchase_return_items", "batchNo", "TEXT")
                addColumnIfMissing(db, "purchase_return_items", "expiryDate", "TEXT")

                // Stock movements enhancements
                addColumnIfMissing(db, "stock_movements", "unitName", "TEXT")
                addColumnIfMissing(db, "stock_movements", "factor", "REAL NOT NULL DEFAULT 1.0")
                addColumnIfMissing(db, "stock_movements", "batchId", "INTEGER")
                addColumnIfMissing(db, "stock_movements", "batchNo", "TEXT")
                addColumnIfMissing(db, "stock_movements", "createdBy", "TEXT")
                addColumnIfMissing(db, "stock_movements", "createdAt", "TEXT")
                addColumnIfMissing(db, "stock_movements", "isReversal", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "stock_movements", "reversalOfId", "INTEGER")

                // Inventory adjustments enhancements
                addColumnIfMissing(db, "inventory_adjustments", "adjustmentType", "TEXT NOT NULL DEFAULT 'MANUAL'")
                addColumnIfMissing(db, "inventory_adjustments", "countSessionId", "INTEGER")
                addColumnIfMissing(db, "inventory_adjustments", "journalEntryId", "INTEGER")
                addColumnIfMissing(db, "inventory_adjustments", "reversalOfId", "INTEGER")
                addColumnIfMissing(db, "inventory_adjustments", "createdBy", "TEXT")
                addColumnIfMissing(db, "inventory_adjustments", "postedAt", "TEXT")
                addColumnIfMissing(db, "inventory_adjustments", "reversedAt", "TEXT")

                addColumnIfMissing(db, "inventory_adjustment_items", "unitName", "TEXT NOT NULL DEFAULT 'حبة'")
                addColumnIfMissing(db, "inventory_adjustment_items", "factor", "REAL NOT NULL DEFAULT 1.0")
                addColumnIfMissing(db, "inventory_adjustment_items", "totalCost", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "inventory_adjustment_items", "batchId", "INTEGER")
                addColumnIfMissing(db, "inventory_adjustment_items", "batchNo", "TEXT")
                addColumnIfMissing(db, "inventory_adjustment_items", "expiryDate", "TEXT")
                db.execSQL("UPDATE inventory_adjustment_items SET totalCost = ROUND(quantityDifference * unitCost, 2) WHERE totalCost = 0.0 AND quantityDifference != 0.0")

                // New Phase 3 tables
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `inventory_policies` (
                        `id` INTEGER NOT NULL PRIMARY KEY,
                        `allowNegativeStock` INTEGER NOT NULL,
                        `costingMethod` TEXT NOT NULL,
                        `expiryWarningDays` INTEGER NOT NULL,
                        `blockExpiredIssue` INTEGER NOT NULL,
                        `allocationPolicy` TEXT NOT NULL,
                        `enforceBatchOnTracked` INTEGER NOT NULL,
                        `updatedBy` TEXT,
                        `updatedAt` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `inventory_policies`
                    (`id`, `allowNegativeStock`, `costingMethod`, `expiryWarningDays`, `blockExpiredIssue`, `allocationPolicy`, `enforceBatchOnTracked`, `updatedBy`, `updatedAt`)
                    VALUES (1, 0, 'WAC', 30, 1, 'FEFO', 1, 'system', NULL)
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `warehouse_transfers` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `fromWarehouseId` INTEGER NOT NULL,
                        `toWarehouseId` INTEGER NOT NULL,
                        `branchId` INTEGER,
                        `status` TEXT NOT NULL,
                        `note` TEXT,
                        `createdBy` TEXT,
                        `postedAt` TEXT,
                        `reversedAt` TEXT,
                        `reversalOfId` INTEGER
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `warehouse_transfer_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `transferId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productName` TEXT NOT NULL,
                        `unitName` TEXT NOT NULL,
                        `factor` REAL NOT NULL,
                        `quantity` REAL NOT NULL,
                        `baseQuantity` REAL NOT NULL,
                        `unitCostBase` REAL NOT NULL,
                        `totalCost` REAL NOT NULL,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `expiryDate` TEXT,
                        `note` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `product_batches` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `warehouseId` INTEGER NOT NULL,
                        `batchNo` TEXT NOT NULL,
                        `manufacturingDate` TEXT,
                        `expiryDate` TEXT,
                        `receivedQtyBase` REAL NOT NULL,
                        `remainingQtyBase` REAL NOT NULL,
                        `unitCostBase` REAL NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `sourceId` INTEGER,
                        `status` TEXT NOT NULL,
                        `createdAt` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_product_batches_productId_warehouseId_batchNo` ON `product_batches` (`productId`, `warehouseId`, `batchNo`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_expiryDate` ON `product_batches` (`expiryDate`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stock_count_sessions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `warehouseId` INTEGER NOT NULL,
                        `branchId` INTEGER,
                        `status` TEXT NOT NULL,
                        `snapshotAt` TEXT NOT NULL,
                        `lastMovementIdAtSnapshot` INTEGER NOT NULL,
                        `adjustmentId` INTEGER,
                        `note` TEXT,
                        `createdBy` TEXT,
                        `postedAt` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stock_count_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productName` TEXT NOT NULL,
                        `barcode` TEXT,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `snapshotQtyBase` REAL NOT NULL,
                        `countedQtyBase` REAL,
                        `varianceQtyBase` REAL NOT NULL,
                        `unitCostBase` REAL NOT NULL,
                        `varianceValue` REAL NOT NULL,
                        `reason` TEXT,
                        `hasMovementConflict` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            private fun addColumnIfMissing(
                db: SupportSQLiteDatabase,
                table: String,
                column: String,
                definition: String
            ) {
                val cols = hashSetOf<String>()
                db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIdx >= 0) cols.add(cursor.getString(nameIdx))
                    }
                }
                if (column !in cols) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
                }
            }

            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `tax_configs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `code` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `rate` REAL NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `calculationMode` TEXT NOT NULL,
                        `isDefault` INTEGER NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `effectiveFrom` TEXT,
                        `effectiveTo` TEXT,
                        `salesAccountId` INTEGER,
                        `purchaseAccountId` INTEGER,
                        `description` TEXT,
                        `createdAt` TEXT NOT NULL,
                        `updatedAt` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tax_configs_code` ON `tax_configs` (`code`)")

                // Seed default VAT15, ZERO, and EXEMPT preserving existing account mappings 6101/6102
                var hasAccountsTable = false
                db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='accounts' LIMIT 1").use { c ->
                    hasAccountsTable = c.moveToFirst()
                }
                val salesAccExpr = if (hasAccountsTable) {
                    "(SELECT id FROM accounts WHERE systemKey = 'TAX_OUTPUT' OR code = '6101' LIMIT 1)"
                } else "NULL"
                val purchAccExpr = if (hasAccountsTable) {
                    "(SELECT id FROM accounts WHERE systemKey = 'TAX_INPUT' OR code = '6102' LIMIT 1)"
                } else "NULL"
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `tax_configs`
                    (`code`, `name`, `rate`, `taxType`, `calculationMode`, `isDefault`, `isActive`, `effectiveFrom`, `effectiveTo`, `salesAccountId`, `purchaseAccountId`, `description`, `createdAt`, `updatedAt`)
                    VALUES
                    ('VAT15', 'ضريبة القيمة المضافة', 0.15, 'VAT', 'EXCLUSIVE', 1, 1, NULL, NULL,
                     $salesAccExpr,
                     $purchAccExpr,
                     'الضريبة القياسية الافتراضية 15% (غير شاملة للضريبة)', '2026-01-01 00:00:00', NULL),
                    ('ZERO', 'خاضع بنسبة صفرية (0%)', 0.0, 'ZERO_RATED', 'EXCLUSIVE', 0, 1, NULL, NULL,
                     $salesAccExpr,
                     $purchAccExpr,
                     'معاملات خاضعة للضريبة بنسبة 0%', '2026-01-01 00:00:00', NULL),
                    ('EXEMPT', 'معفى من الضريبة', 0.0, 'EXEMPT', 'EXCLUSIVE', 0, 1, NULL, NULL,
                     $salesAccExpr,
                     $purchAccExpr,
                     'معاملات وأصناف معفاة من الضريبة', '2026-01-01 00:00:00', NULL)
                    """.trimIndent()
                )

                // Master entity tax settings
                addColumnIfMissing(db, "products", "taxConfigId", "INTEGER")
                addColumnIfMissing(db, "products", "isTaxExempt", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "customers", "isTaxExempt", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "customers", "taxExemptionReason", "TEXT")
                addColumnIfMissing(db, "suppliers", "isTaxExempt", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "suppliers", "taxExemptionReason", "TEXT")

                // Header tax snapshots
                listOf("invoice_sales", "sales_returns", "invoice_purchases", "purchase_returns").forEach { tbl ->
                    addColumnIfMissing(db, tbl, "taxConfigId", "INTEGER")
                    addColumnIfMissing(db, tbl, "taxCode", "TEXT NOT NULL DEFAULT 'VAT15'")
                    addColumnIfMissing(db, tbl, "taxName", "TEXT NOT NULL DEFAULT 'ضريبة القيمة المضافة'")
                    addColumnIfMissing(db, tbl, "taxRate", "REAL NOT NULL DEFAULT 0.15")
                    addColumnIfMissing(db, tbl, "taxType", "TEXT NOT NULL DEFAULT 'VAT'")
                    addColumnIfMissing(db, tbl, "taxCalculationMode", "TEXT NOT NULL DEFAULT 'EXCLUSIVE'")
                    addColumnIfMissing(db, tbl, "isTaxInclusive", "INTEGER NOT NULL DEFAULT 0")
                    addColumnIfMissing(db, tbl, "isTaxExempt", "INTEGER NOT NULL DEFAULT 0")
                    addColumnIfMissing(db, tbl, "taxableAmount", "REAL NOT NULL DEFAULT 0.0")
                }

                // Backfill historical taxableAmount safely without altering netAmount or taxAmount
                db.execSQL(
                    """
                    UPDATE invoice_sales SET
                        taxableAmount = ROUND(MAX(0.0, totalAmount - discountTotal), 2),
                        taxConfigId = COALESCE(taxConfigId, (SELECT id FROM tax_configs WHERE code = 'VAT15' LIMIT 1)),
                        taxRate = CASE WHEN taxAmount = 0.0 AND (totalAmount - discountTotal) > 0.0 THEN 0.0 ELSE taxRate END,
                        taxCode = CASE WHEN taxAmount = 0.0 AND (totalAmount - discountTotal) > 0.0 THEN 'EXEMPT' ELSE taxCode END,
                        taxType = CASE WHEN taxAmount = 0.0 AND (totalAmount - discountTotal) > 0.0 THEN 'EXEMPT' ELSE taxType END,
                        isTaxExempt = CASE WHEN taxAmount = 0.0 AND (totalAmount - discountTotal) > 0.0 THEN 1 ELSE 0 END
                    WHERE taxableAmount = 0.0
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE invoice_purchases SET
                        taxableAmount = ROUND(MAX(0.0, totalAmount - discountTotal), 2),
                        taxConfigId = COALESCE(taxConfigId, (SELECT id FROM tax_configs WHERE code = 'VAT15' LIMIT 1)),
                        taxRate = CASE WHEN taxAmount = 0.0 AND (totalAmount - discountTotal) > 0.0 THEN 0.0 ELSE taxRate END,
                        taxCode = CASE WHEN taxAmount = 0.0 AND (totalAmount - discountTotal) > 0.0 THEN 'EXEMPT' ELSE taxCode END,
                        taxType = CASE WHEN taxAmount = 0.0 AND (totalAmount - discountTotal) > 0.0 THEN 'EXEMPT' ELSE taxType END,
                        isTaxExempt = CASE WHEN taxAmount = 0.0 AND (totalAmount - discountTotal) > 0.0 THEN 1 ELSE 0 END
                    WHERE taxableAmount = 0.0
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE sales_returns SET
                        taxableAmount = ROUND(MAX(0.0, totalAmount), 2),
                        taxConfigId = COALESCE(taxConfigId, (SELECT id FROM tax_configs WHERE code = 'VAT15' LIMIT 1)),
                        taxRate = CASE WHEN taxAmount = 0.0 AND totalAmount > 0.0 THEN 0.0 ELSE taxRate END
                    WHERE taxableAmount = 0.0
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE purchase_returns SET
                        taxableAmount = ROUND(MAX(0.0, totalAmount), 2),
                        taxConfigId = COALESCE(taxConfigId, (SELECT id FROM tax_configs WHERE code = 'VAT15' LIMIT 1)),
                        taxRate = CASE WHEN taxAmount = 0.0 AND totalAmount > 0.0 THEN 0.0 ELSE taxRate END
                    WHERE taxableAmount = 0.0
                    """.trimIndent()
                )

                // Line tax snapshots
                listOf(
                    "invoice_sales_items",
                    "sales_return_items",
                    "invoice_purchase_items",
                    "purchase_return_items"
                ).forEach { tbl ->
                    addColumnIfMissing(db, tbl, "taxConfigId", "INTEGER")
                    addColumnIfMissing(db, tbl, "taxCode", "TEXT NOT NULL DEFAULT 'VAT15'")
                    addColumnIfMissing(db, tbl, "taxRate", "REAL NOT NULL DEFAULT 0.15")
                    addColumnIfMissing(db, tbl, "taxType", "TEXT NOT NULL DEFAULT 'VAT'")
                    addColumnIfMissing(db, tbl, "isTaxInclusive", "INTEGER NOT NULL DEFAULT 0")
                    addColumnIfMissing(db, tbl, "isTaxExempt", "INTEGER NOT NULL DEFAULT 0")
                    addColumnIfMissing(db, tbl, "taxableAmount", "REAL NOT NULL DEFAULT 0.0")
                    addColumnIfMissing(db, tbl, "taxAmount", "REAL NOT NULL DEFAULT 0.0")
                }
                db.execSQL(
                    """
                    UPDATE invoice_sales_items SET
                        taxableAmount = ROUND(MAX(0.0, (quantity * price) - discount), 2),
                        taxAmount = ROUND(MAX(0.0, (quantity * price) - discount) * taxRate, 2)
                    WHERE taxableAmount = 0.0 AND quantity > 0.0
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE invoice_purchase_items SET
                        taxableAmount = ROUND(MAX(0.0, (quantity * price) - discount), 2),
                        taxAmount = ROUND(MAX(0.0, (quantity * price) - discount) * taxRate, 2)
                    WHERE taxableAmount = 0.0 AND quantity > 0.0
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE sales_return_items SET
                        taxableAmount = ROUND(MAX(0.0, total), 2),
                        taxAmount = ROUND(MAX(0.0, total) * taxRate, 2)
                    WHERE taxableAmount = 0.0 AND quantity > 0.0
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE purchase_return_items SET
                        taxableAmount = ROUND(MAX(0.0, total), 2),
                        taxAmount = ROUND(MAX(0.0, total) * taxRate, 2)
                    WHERE taxableAmount = 0.0 AND quantity > 0.0
                    """.trimIndent()
                )

                // Expense tax snapshot columns
                addColumnIfMissing(db, "expenses", "taxConfigId", "INTEGER")
                addColumnIfMissing(db, "expenses", "taxCode", "TEXT NOT NULL DEFAULT 'ZERO'")
                addColumnIfMissing(db, "expenses", "taxName", "TEXT NOT NULL DEFAULT 'بدون ضريبة'")
                addColumnIfMissing(db, "expenses", "taxRate", "REAL NOT NULL DEFAULT 0.0")
                addColumnIfMissing(db, "expenses", "taxType", "TEXT NOT NULL DEFAULT 'ZERO_RATED'")
                addColumnIfMissing(db, "expenses", "taxCalculationMode", "TEXT NOT NULL DEFAULT 'EXCLUSIVE'")
                addColumnIfMissing(db, "expenses", "isTaxInclusive", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "expenses", "isTaxExempt", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "expenses", "taxableAmount", "REAL NOT NULL DEFAULT 0.0")
                db.execSQL(
                    """
                    UPDATE expenses SET
                        taxableAmount = ROUND(amount, 2),
                        taxRate = CASE WHEN amount > 0.0 AND taxAmount > 0.0 THEN ROUND(taxAmount / amount, 4) ELSE 0.0 END,
                        taxCode = CASE WHEN taxAmount > 0.0 THEN 'VAT15' ELSE 'ZERO' END,
                        taxType = CASE WHEN taxAmount > 0.0 THEN 'VAT' ELSE 'ZERO_RATED' END,
                        taxName = CASE WHEN taxAmount > 0.0 THEN 'ضريبة القيمة المضافة' ELSE 'بدون ضريبة' END
                    WHERE taxableAmount = 0.0 AND amount > 0.0
                    """.trimIndent()
                )

                // Query performance indexes for Phase 4 reporting
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_je_status_date_branch` ON `journal_entries` (`status`, `date`, `branchId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_jl_entry_account` ON `journal_lines` (`journalEntryId`, `accountId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_sales_status_date_branch` ON `invoice_sales` (`status`, `date`, `branchId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_purch_status_date_branch` ON `invoice_purchases` (`status`, `date`, `branchId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_exp_status_date_branch` ON `expenses` (`status`, `date`, `branchId`)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            private fun addColumnIfMissing(
                db: SupportSQLiteDatabase,
                table: String,
                column: String,
                definition: String
            ) {
                val cols = hashSetOf<String>()
                db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIdx >= 0) cols.add(cursor.getString(nameIdx))
                    }
                }
                if (column !in cols) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
                }
            }

            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "journal_lines", "branchId", "INTEGER DEFAULT NULL")
                addColumnIfMissing(db, "sales_returns", "branchId", "INTEGER DEFAULT NULL")
                addColumnIfMissing(db, "purchase_returns", "branchId", "INTEGER DEFAULT NULL")
                addColumnIfMissing(db, "accounts", "systemTag", "TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            private fun rebuildTable(
                db: SupportSQLiteDatabase,
                tableName: String,
                createNewSql: String,
                selectColumnsExpr: String,
                insertColumns: String,
                indexStatements: List<String> = emptyList()
            ) {
                val tmp = "${tableName}_v8_tmp"
                db.execSQL("DROP TABLE IF EXISTS `$tmp`")
                db.execSQL(createNewSql.replace("`$tableName`", "`$tmp`", ignoreCase = false))
                db.execSQL("INSERT INTO `$tmp` ($insertColumns) SELECT $selectColumnsExpr FROM `$tableName`")
                db.execSQL("DROP TABLE `$tableName`")
                db.execSQL("ALTER TABLE `$tmp` RENAME TO `$tableName`")
                indexStatements.forEach { db.execSQL(it) }
            }

            override fun migrate(db: SupportSQLiteDatabase) {
                rebuildTable(
                    db,
                    "currencies",
                    """
                    CREATE TABLE `currencies` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `code` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `symbol` TEXT NOT NULL,
                        `decimalPlaces` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `isDefault` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                    "id, no, code, name, symbol, decimalPlaces, COALESCE(CAST(exchangeRate AS TEXT), '1'), isDefault",
                    "id, no, code, name, symbol, decimalPlaces, exchangeRate, isDefault"
                )

                rebuildTable(
                    db,
                    "products",
                    """
                    CREATE TABLE `products` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `barcode` TEXT,
                        `categoryId` INTEGER NOT NULL,
                        `isStopped` INTEGER NOT NULL,
                        `expiryDate` TEXT,
                        `notes` TEXT,
                        `unitPrecision` INTEGER NOT NULL,
                        `trackBatch` INTEGER NOT NULL,
                        `trackExpiry` INTEGER NOT NULL,
                        `allowNegativeStock` INTEGER,
                        `minStockLevel` TEXT NOT NULL,
                        `taxConfigId` INTEGER,
                        `isTaxExempt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                    "id, no, name, barcode, categoryId, isStopped, expiryDate, notes, unitPrecision, trackBatch, trackExpiry, allowNegativeStock, COALESCE(CAST(minStockLevel AS TEXT), '5'), taxConfigId, isTaxExempt",
                    "id, no, name, barcode, categoryId, isStopped, expiryDate, notes, unitPrecision, trackBatch, trackExpiry, allowNegativeStock, minStockLevel, taxConfigId, isTaxExempt"
                )

                rebuildTable(
                    db,
                    "product_stock",
                    """
                    CREATE TABLE `product_stock` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `warehouseId` INTEGER NOT NULL,
                        `quantity` TEXT NOT NULL,
                        `avgCostBase` TEXT NOT NULL,
                        `updatedAt` TEXT
                    )
                    """.trimIndent(),
                    "id, productId, warehouseId, COALESCE(CAST(quantity AS TEXT), '0'), COALESCE(CAST(avgCostBase AS TEXT), '0'), updatedAt",
                    "id, productId, warehouseId, quantity, avgCostBase, updatedAt",
                    listOf("CREATE UNIQUE INDEX IF NOT EXISTS `index_product_stock_productId_warehouseId` ON `product_stock` (`productId`, `warehouseId`)")
                )

                rebuildTable(
                    db,
                    "product_units",
                    """
                    CREATE TABLE `product_units` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `productStockId` INTEGER NOT NULL,
                        `unitId` INTEGER NOT NULL,
                        `isBaseUnit` INTEGER NOT NULL,
                        `factor` TEXT NOT NULL,
                        `salePrice` TEXT NOT NULL,
                        `purchasePrice` TEXT NOT NULL,
                        `costPrice` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, productStockId, unitId, isBaseUnit, COALESCE(CAST(factor AS TEXT), '1'), COALESCE(CAST(salePrice AS TEXT), '0'), COALESCE(CAST(purchasePrice AS TEXT), '0'), COALESCE(CAST(costPrice AS TEXT), '0')",
                    "id, productStockId, unitId, isBaseUnit, factor, salePrice, purchasePrice, costPrice",
                    listOf("CREATE UNIQUE INDEX IF NOT EXISTS `index_product_units_productStockId_unitId` ON `product_units` (`productStockId`, `unitId`)")
                )

                rebuildTable(
                    db,
                    "customers",
                    """
                    CREATE TABLE `customers` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `email` TEXT,
                        `phone` TEXT,
                        `address` TEXT,
                        `taxNumber` TEXT,
                        `commercialReg` TEXT,
                        `customerType` TEXT,
                        `isActive` INTEGER NOT NULL,
                        `openingBalance` TEXT NOT NULL,
                        `balanceType` TEXT NOT NULL,
                        `currentBalance` TEXT NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxExemptionReason` TEXT
                    )
                    """.trimIndent(),
                    "id, no, name, email, phone, address, taxNumber, commercialReg, customerType, isActive, COALESCE(CAST(openingBalance AS TEXT), '0'), balanceType, COALESCE(CAST(currentBalance AS TEXT), '0'), isTaxExempt, taxExemptionReason",
                    "id, no, name, email, phone, address, taxNumber, commercialReg, customerType, isActive, openingBalance, balanceType, currentBalance, isTaxExempt, taxExemptionReason"
                )

                rebuildTable(
                    db,
                    "suppliers",
                    """
                    CREATE TABLE `suppliers` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `email` TEXT,
                        `phone` TEXT,
                        `address` TEXT,
                        `commercialReg` TEXT,
                        `supplierType` TEXT,
                        `isActive` INTEGER NOT NULL,
                        `openingBalance` TEXT NOT NULL,
                        `balanceType` TEXT NOT NULL,
                        `currentBalance` TEXT NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxExemptionReason` TEXT
                    )
                    """.trimIndent(),
                    "id, no, name, email, phone, address, commercialReg, supplierType, isActive, COALESCE(CAST(openingBalance AS TEXT), '0'), balanceType, COALESCE(CAST(currentBalance AS TEXT), '0'), isTaxExempt, taxExemptionReason",
                    "id, no, name, email, phone, address, commercialReg, supplierType, isActive, openingBalance, balanceType, currentBalance, isTaxExempt, taxExemptionReason"
                )

                rebuildTable(
                    db,
                    "tax_configs",
                    """
                    CREATE TABLE `tax_configs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `code` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `rate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `calculationMode` TEXT NOT NULL,
                        `isDefault` INTEGER NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `effectiveFrom` TEXT,
                        `effectiveTo` TEXT,
                        `salesAccountId` INTEGER,
                        `purchaseAccountId` INTEGER,
                        `description` TEXT,
                        `createdAt` TEXT NOT NULL,
                        `updatedAt` TEXT
                    )
                    """.trimIndent(),
                    "id, code, name, COALESCE(CAST(rate AS TEXT), '0.15'), taxType, calculationMode, isDefault, isActive, effectiveFrom, effectiveTo, salesAccountId, purchaseAccountId, description, createdAt, updatedAt",
                    "id, code, name, rate, taxType, calculationMode, isDefault, isActive, effectiveFrom, effectiveTo, salesAccountId, purchaseAccountId, description, createdAt, updatedAt",
                    listOf("CREATE UNIQUE INDEX IF NOT EXISTS `index_tax_configs_code` ON `tax_configs` (`code`)")
                )

                rebuildTable(
                    db,
                    "invoice_sales",
                    """
                    CREATE TABLE `invoice_sales` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `paymentType` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `customerId` INTEGER,
                        `warehouseId` INTEGER NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `branchId` INTEGER,
                        `totalAmount` TEXT NOT NULL,
                        `discountTotal` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL,
                        `netAmount` TEXT NOT NULL,
                        `baseNetAmount` TEXT NOT NULL,
                        `paidAmount` TEXT NOT NULL,
                        `financialPeriodId` INTEGER,
                        `note` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxName` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `taxCalculationMode` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, no, date, paymentType, status, customerId, warehouseId, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), branchId, COALESCE(CAST(totalAmount AS TEXT), '0'), COALESCE(CAST(discountTotal AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0'), COALESCE(CAST(netAmount AS TEXT), '0'), COALESCE(CAST(baseNetAmount AS TEXT), '0'), COALESCE(CAST(paidAmount AS TEXT), '0'), financialPeriodId, note, taxConfigId, taxCode, taxName, COALESCE(CAST(taxRate AS TEXT), '0.15'), taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0')",
                    "id, no, date, paymentType, status, customerId, warehouseId, currencyId, exchangeRate, branchId, totalAmount, discountTotal, taxAmount, netAmount, baseNetAmount, paidAmount, financialPeriodId, note, taxConfigId, taxCode, taxName, taxRate, taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, taxableAmount",
                    listOf("CREATE INDEX IF NOT EXISTS `idx_sales_status_date_branch` ON `invoice_sales` (`status`, `date`, `branchId`)")
                )

                rebuildTable(
                    db,
                    "invoice_sales_items",
                    """
                    CREATE TABLE `invoice_sales_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `invoiceId` INTEGER NOT NULL,
                        `productStockId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productName` TEXT NOT NULL,
                        `unitName` TEXT NOT NULL,
                        `factor` TEXT NOT NULL,
                        `quantity` TEXT NOT NULL,
                        `price` TEXT NOT NULL,
                        `discount` TEXT NOT NULL,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `expiryDate` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, invoiceId, productStockId, productId, productName, unitName, COALESCE(CAST(factor AS TEXT), '1'), COALESCE(CAST(quantity AS TEXT), '0'), COALESCE(CAST(price AS TEXT), '0'), COALESCE(CAST(discount AS TEXT), '0'), batchId, batchNo, expiryDate, taxConfigId, taxCode, COALESCE(CAST(taxRate AS TEXT), '0.15'), taxType, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0')",
                    "id, invoiceId, productStockId, productId, productName, unitName, factor, quantity, price, discount, batchId, batchNo, expiryDate, taxConfigId, taxCode, taxRate, taxType, isTaxInclusive, isTaxExempt, taxableAmount, taxAmount"
                )

                rebuildTable(
                    db,
                    "sales_returns",
                    """
                    CREATE TABLE `sales_returns` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `invoiceNo` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `saleId` INTEGER NOT NULL,
                        `customerId` INTEGER NOT NULL,
                        `warehouseId` INTEGER NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `paymentType` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `totalAmount` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL,
                        `netAmount` TEXT NOT NULL,
                        `baseNetAmount` TEXT NOT NULL,
                        `financialPeriodId` INTEGER,
                        `note` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxName` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `taxCalculationMode` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL,
                        `branchId` INTEGER
                    )
                    """.trimIndent(),
                    "id, invoiceNo, date, saleId, customerId, warehouseId, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), paymentType, status, COALESCE(CAST(totalAmount AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0'), COALESCE(CAST(netAmount AS TEXT), '0'), COALESCE(CAST(baseNetAmount AS TEXT), '0'), financialPeriodId, note, taxConfigId, taxCode, taxName, COALESCE(CAST(taxRate AS TEXT), '0.15'), taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0'), branchId",
                    "id, invoiceNo, date, saleId, customerId, warehouseId, currencyId, exchangeRate, paymentType, status, totalAmount, taxAmount, netAmount, baseNetAmount, financialPeriodId, note, taxConfigId, taxCode, taxName, taxRate, taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, taxableAmount, branchId"
                )

                rebuildTable(
                    db,
                    "sales_return_items",
                    """
                    CREATE TABLE `sales_return_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `salesReturnId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productStockId` INTEGER NOT NULL,
                        `productName` TEXT NOT NULL,
                        `unitName` TEXT NOT NULL,
                        `factor` TEXT NOT NULL,
                        `quantity` TEXT NOT NULL,
                        `price` TEXT NOT NULL,
                        `total` TEXT NOT NULL,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `expiryDate` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, salesReturnId, productId, productStockId, productName, unitName, COALESCE(CAST(factor AS TEXT), '1'), COALESCE(CAST(quantity AS TEXT), '0'), COALESCE(CAST(price AS TEXT), '0'), COALESCE(CAST(total AS TEXT), '0'), batchId, batchNo, expiryDate, taxConfigId, taxCode, COALESCE(CAST(taxRate AS TEXT), '0.15'), taxType, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0')",
                    "id, salesReturnId, productId, productStockId, productName, unitName, factor, quantity, price, total, batchId, batchNo, expiryDate, taxConfigId, taxCode, taxRate, taxType, isTaxInclusive, isTaxExempt, taxableAmount, taxAmount"
                )

                rebuildTable(
                    db,
                    "invoice_purchases",
                    """
                    CREATE TABLE `invoice_purchases` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `invoiceNo` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `supplierId` INTEGER NOT NULL,
                        `warehouseId` INTEGER NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `branchId` INTEGER,
                        `paymentType` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `totalAmount` TEXT NOT NULL,
                        `discountTotal` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL,
                        `netAmount` TEXT NOT NULL,
                        `baseNetAmount` TEXT NOT NULL,
                        `paidAmount` TEXT NOT NULL,
                        `financialPeriodId` INTEGER,
                        `note` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxName` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `taxCalculationMode` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, invoiceNo, date, supplierId, warehouseId, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), branchId, paymentType, status, COALESCE(CAST(totalAmount AS TEXT), '0'), COALESCE(CAST(discountTotal AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0'), COALESCE(CAST(netAmount AS TEXT), '0'), COALESCE(CAST(baseNetAmount AS TEXT), '0'), COALESCE(CAST(paidAmount AS TEXT), '0'), financialPeriodId, note, taxConfigId, taxCode, taxName, COALESCE(CAST(taxRate AS TEXT), '0.15'), taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0')",
                    "id, invoiceNo, date, supplierId, warehouseId, currencyId, exchangeRate, branchId, paymentType, status, totalAmount, discountTotal, taxAmount, netAmount, baseNetAmount, paidAmount, financialPeriodId, note, taxConfigId, taxCode, taxName, taxRate, taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, taxableAmount",
                    listOf("CREATE INDEX IF NOT EXISTS `idx_purch_status_date_branch` ON `invoice_purchases` (`status`, `date`, `branchId`)")
                )

                rebuildTable(
                    db,
                    "invoice_purchase_items",
                    """
                    CREATE TABLE `invoice_purchase_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `invoiceId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productUnitId` INTEGER,
                        `productName` TEXT NOT NULL,
                        `unitName` TEXT NOT NULL,
                        `factor` TEXT NOT NULL,
                        `quantity` TEXT NOT NULL,
                        `price` TEXT NOT NULL,
                        `discount` TEXT NOT NULL,
                        `total` TEXT NOT NULL,
                        `batchNo` TEXT,
                        `manufacturingDate` TEXT,
                        `expiryDate` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, invoiceId, productId, productUnitId, productName, unitName, COALESCE(CAST(factor AS TEXT), '1'), COALESCE(CAST(quantity AS TEXT), '0'), COALESCE(CAST(price AS TEXT), '0'), COALESCE(CAST(discount AS TEXT), '0'), COALESCE(CAST(total AS TEXT), '0'), batchNo, manufacturingDate, expiryDate, taxConfigId, taxCode, COALESCE(CAST(taxRate AS TEXT), '0.15'), taxType, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0')",
                    "id, invoiceId, productId, productUnitId, productName, unitName, factor, quantity, price, discount, total, batchNo, manufacturingDate, expiryDate, taxConfigId, taxCode, taxRate, taxType, isTaxInclusive, isTaxExempt, taxableAmount, taxAmount"
                )

                rebuildTable(
                    db,
                    "purchase_returns",
                    """
                    CREATE TABLE `purchase_returns` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `invoiceNo` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `purchaseId` INTEGER NOT NULL,
                        `supplierId` INTEGER NOT NULL,
                        `warehouseId` INTEGER NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `paymentType` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `totalAmount` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL,
                        `netAmount` TEXT NOT NULL,
                        `baseNetAmount` TEXT NOT NULL,
                        `financialPeriodId` INTEGER,
                        `note` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxName` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `taxCalculationMode` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL,
                        `branchId` INTEGER
                    )
                    """.trimIndent(),
                    "id, invoiceNo, date, purchaseId, supplierId, warehouseId, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), paymentType, status, COALESCE(CAST(totalAmount AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0'), COALESCE(CAST(netAmount AS TEXT), '0'), COALESCE(CAST(baseNetAmount AS TEXT), '0'), financialPeriodId, note, taxConfigId, taxCode, taxName, COALESCE(CAST(taxRate AS TEXT), '0.15'), taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0'), branchId",
                    "id, invoiceNo, date, purchaseId, supplierId, warehouseId, currencyId, exchangeRate, paymentType, status, totalAmount, taxAmount, netAmount, baseNetAmount, financialPeriodId, note, taxConfigId, taxCode, taxName, taxRate, taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, taxableAmount, branchId"
                )

                rebuildTable(
                    db,
                    "purchase_return_items",
                    """
                    CREATE TABLE `purchase_return_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `purchaseReturnId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productUnitId` INTEGER,
                        `productName` TEXT NOT NULL,
                        `unitName` TEXT NOT NULL,
                        `factor` TEXT NOT NULL,
                        `quantity` TEXT NOT NULL,
                        `price` TEXT NOT NULL,
                        `total` TEXT NOT NULL,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `expiryDate` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, purchaseReturnId, productId, productUnitId, productName, unitName, COALESCE(CAST(factor AS TEXT), '1'), COALESCE(CAST(quantity AS TEXT), '0'), COALESCE(CAST(price AS TEXT), '0'), COALESCE(CAST(total AS TEXT), '0'), batchId, batchNo, expiryDate, taxConfigId, taxCode, COALESCE(CAST(taxRate AS TEXT), '0.15'), taxType, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0')",
                    "id, purchaseReturnId, productId, productUnitId, productName, unitName, factor, quantity, price, total, batchId, batchNo, expiryDate, taxConfigId, taxCode, taxRate, taxType, isTaxInclusive, isTaxExempt, taxableAmount, taxAmount"
                )

                rebuildTable(
                    db,
                    "stock_movements",
                    """
                    CREATE TABLE `stock_movements` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `warehouseId` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `movementType` TEXT NOT NULL,
                        `referenceType` TEXT NOT NULL,
                        `referenceId` INTEGER NOT NULL,
                        `quantityBaseIn` TEXT NOT NULL,
                        `quantityBaseOut` TEXT NOT NULL,
                        `beforeQtyBase` TEXT NOT NULL,
                        `afterQtyBase` TEXT NOT NULL,
                        `unitCostBase` TEXT NOT NULL,
                        `totalCost` TEXT NOT NULL,
                        `unitName` TEXT,
                        `factor` TEXT NOT NULL,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `createdBy` TEXT,
                        `createdAt` TEXT,
                        `isReversal` INTEGER NOT NULL,
                        `reversalOfId` INTEGER,
                        `note` TEXT
                    )
                    """.trimIndent(),
                    "id, productId, warehouseId, date, movementType, referenceType, referenceId, COALESCE(CAST(quantityBaseIn AS TEXT), '0'), COALESCE(CAST(quantityBaseOut AS TEXT), '0'), COALESCE(CAST(beforeQtyBase AS TEXT), '0'), COALESCE(CAST(afterQtyBase AS TEXT), '0'), COALESCE(CAST(unitCostBase AS TEXT), '0'), COALESCE(CAST(totalCost AS TEXT), '0'), unitName, COALESCE(CAST(factor AS TEXT), '1'), batchId, batchNo, createdBy, createdAt, isReversal, reversalOfId, note",
                    "id, productId, warehouseId, date, movementType, referenceType, referenceId, quantityBaseIn, quantityBaseOut, beforeQtyBase, afterQtyBase, unitCostBase, totalCost, unitName, factor, batchId, batchNo, createdBy, createdAt, isReversal, reversalOfId, note"
                )

                rebuildTable(
                    db,
                    "inventory_adjustment_items",
                    """
                    CREATE TABLE `inventory_adjustment_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `adjustmentId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productName` TEXT NOT NULL,
                        `unitName` TEXT NOT NULL,
                        `factor` TEXT NOT NULL,
                        `systemQty` TEXT NOT NULL,
                        `actualQty` TEXT NOT NULL,
                        `quantityDifference` TEXT NOT NULL,
                        `unitCost` TEXT NOT NULL,
                        `totalCost` TEXT NOT NULL,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `expiryDate` TEXT,
                        `reason` TEXT
                    )
                    """.trimIndent(),
                    "id, adjustmentId, productId, productName, unitName, COALESCE(CAST(factor AS TEXT), '1'), COALESCE(CAST(systemQty AS TEXT), '0'), COALESCE(CAST(actualQty AS TEXT), '0'), COALESCE(CAST(quantityDifference AS TEXT), '0'), COALESCE(CAST(unitCost AS TEXT), '0'), COALESCE(CAST(totalCost AS TEXT), '0'), batchId, batchNo, expiryDate, reason",
                    "id, adjustmentId, productId, productName, unitName, factor, systemQty, actualQty, quantityDifference, unitCost, totalCost, batchId, batchNo, expiryDate, reason"
                )

                rebuildTable(
                    db,
                    "warehouse_transfer_items",
                    """
                    CREATE TABLE `warehouse_transfer_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `transferId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productName` TEXT NOT NULL,
                        `unitName` TEXT NOT NULL,
                        `factor` TEXT NOT NULL,
                        `quantity` TEXT NOT NULL,
                        `baseQuantity` TEXT NOT NULL,
                        `unitCostBase` TEXT NOT NULL,
                        `totalCost` TEXT NOT NULL,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `expiryDate` TEXT,
                        `note` TEXT
                    )
                    """.trimIndent(),
                    "id, transferId, productId, productName, unitName, COALESCE(CAST(factor AS TEXT), '1'), COALESCE(CAST(quantity AS TEXT), '0'), COALESCE(CAST(baseQuantity AS TEXT), '0'), COALESCE(CAST(unitCostBase AS TEXT), '0'), COALESCE(CAST(totalCost AS TEXT), '0'), batchId, batchNo, expiryDate, note",
                    "id, transferId, productId, productName, unitName, factor, quantity, baseQuantity, unitCostBase, totalCost, batchId, batchNo, expiryDate, note"
                )

                rebuildTable(
                    db,
                    "product_batches",
                    """
                    CREATE TABLE `product_batches` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `warehouseId` INTEGER NOT NULL,
                        `batchNo` TEXT NOT NULL,
                        `manufacturingDate` TEXT,
                        `expiryDate` TEXT,
                        `receivedQtyBase` TEXT NOT NULL,
                        `remainingQtyBase` TEXT NOT NULL,
                        `unitCostBase` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `sourceId` INTEGER,
                        `status` TEXT NOT NULL,
                        `createdAt` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, productId, warehouseId, batchNo, manufacturingDate, expiryDate, COALESCE(CAST(receivedQtyBase AS TEXT), '0'), COALESCE(CAST(remainingQtyBase AS TEXT), '0'), COALESCE(CAST(unitCostBase AS TEXT), '0'), sourceType, sourceId, status, createdAt",
                    "id, productId, warehouseId, batchNo, manufacturingDate, expiryDate, receivedQtyBase, remainingQtyBase, unitCostBase, sourceType, sourceId, status, createdAt",
                    listOf(
                        "CREATE UNIQUE INDEX IF NOT EXISTS `index_product_batches_productId_warehouseId_batchNo` ON `product_batches` (`productId`, `warehouseId`, `batchNo`)",
                        "CREATE INDEX IF NOT EXISTS `index_product_batches_expiryDate` ON `product_batches` (`expiryDate`)"
                    )
                )

                rebuildTable(
                    db,
                    "stock_count_items",
                    """
                    CREATE TABLE `stock_count_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` INTEGER NOT NULL,
                        `productId` INTEGER NOT NULL,
                        `productName` TEXT NOT NULL,
                        `barcode` TEXT,
                        `batchId` INTEGER,
                        `batchNo` TEXT,
                        `snapshotQtyBase` TEXT NOT NULL,
                        `countedQtyBase` TEXT,
                        `varianceQtyBase` TEXT NOT NULL,
                        `unitCostBase` TEXT NOT NULL,
                        `varianceValue` TEXT NOT NULL,
                        `reason` TEXT,
                        `hasMovementConflict` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                    "id, sessionId, productId, productName, barcode, batchId, batchNo, COALESCE(CAST(snapshotQtyBase AS TEXT), '0'), CASE WHEN countedQtyBase IS NULL THEN NULL ELSE CAST(countedQtyBase AS TEXT) END, COALESCE(CAST(varianceQtyBase AS TEXT), '0'), COALESCE(CAST(unitCostBase AS TEXT), '0'), COALESCE(CAST(varianceValue AS TEXT), '0'), reason, hasMovementConflict",
                    "id, sessionId, productId, productName, barcode, batchId, batchNo, snapshotQtyBase, countedQtyBase, varianceQtyBase, unitCostBase, varianceValue, reason, hasMovementConflict"
                )

                rebuildTable(
                    db,
                    "journal_entries",
                    """
                    CREATE TABLE `journal_entries` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `entryNo` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `referenceNo` TEXT,
                        `sourceType` TEXT NOT NULL,
                        `sourceId` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `financialPeriodId` INTEGER,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `createdBy` TEXT,
                        `branchId` INTEGER,
                        `reversalOfId` INTEGER,
                        `reversedById` INTEGER,
                        `postedAt` TEXT
                    )
                    """.trimIndent(),
                    "id, entryNo, date, description, referenceNo, sourceType, sourceId, status, financialPeriodId, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), createdBy, branchId, reversalOfId, reversedById, postedAt",
                    "id, entryNo, date, description, referenceNo, sourceType, sourceId, status, financialPeriodId, currencyId, exchangeRate, createdBy, branchId, reversalOfId, reversedById, postedAt",
                    listOf("CREATE INDEX IF NOT EXISTS `idx_je_status_date_branch` ON `journal_entries` (`status`, `date`, `branchId`)")
                )

                rebuildTable(
                    db,
                    "journal_lines",
                    """
                    CREATE TABLE `journal_lines` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `journalEntryId` INTEGER NOT NULL,
                        `accountId` INTEGER NOT NULL,
                        `accountCode` TEXT NOT NULL,
                        `accountName` TEXT NOT NULL,
                        `debit` TEXT NOT NULL,
                        `credit` TEXT NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `foreignDebit` TEXT NOT NULL,
                        `foreignCredit` TEXT NOT NULL,
                        `customerId` INTEGER,
                        `supplierId` INTEGER,
                        `invoiceNo` INTEGER,
                        `note` TEXT,
                        `branchId` INTEGER
                    )
                    """.trimIndent(),
                    "id, journalEntryId, accountId, accountCode, accountName, COALESCE(CAST(debit AS TEXT), '0'), COALESCE(CAST(credit AS TEXT), '0'), currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), COALESCE(CAST(foreignDebit AS TEXT), '0'), COALESCE(CAST(foreignCredit AS TEXT), '0'), customerId, supplierId, invoiceNo, note, branchId",
                    "id, journalEntryId, accountId, accountCode, accountName, debit, credit, currencyId, exchangeRate, foreignDebit, foreignCredit, customerId, supplierId, invoiceNo, note, branchId",
                    listOf("CREATE INDEX IF NOT EXISTS `idx_jl_entry_account` ON `journal_lines` (`journalEntryId`, `accountId`)")
                )

                rebuildTable(
                    db,
                    "receipt_vouchers",
                    """
                    CREATE TABLE `receipt_vouchers` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `customerId` INTEGER NOT NULL,
                        `cashAccountId` INTEGER NOT NULL,
                        `paymentMethod` TEXT NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `amount` TEXT NOT NULL,
                        `baseAmount` TEXT NOT NULL,
                        `isAdvance` INTEGER NOT NULL,
                        `referenceNo` TEXT,
                        `note` TEXT,
                        `status` TEXT NOT NULL,
                        `branchId` INTEGER,
                        `financialPeriodId` INTEGER,
                        `journalEntryId` INTEGER,
                        `reversalJournalEntryId` INTEGER,
                        `createdBy` TEXT,
                        `postedAt` TEXT
                    )
                    """.trimIndent(),
                    "id, no, date, customerId, cashAccountId, paymentMethod, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), COALESCE(CAST(amount AS TEXT), '0'), COALESCE(CAST(baseAmount AS TEXT), '0'), isAdvance, referenceNo, note, status, branchId, financialPeriodId, journalEntryId, reversalJournalEntryId, createdBy, postedAt",
                    "id, no, date, customerId, cashAccountId, paymentMethod, currencyId, exchangeRate, amount, baseAmount, isAdvance, referenceNo, note, status, branchId, financialPeriodId, journalEntryId, reversalJournalEntryId, createdBy, postedAt"
                )

                rebuildTable(
                    db,
                    "receipt_voucher_allocations",
                    """
                    CREATE TABLE `receipt_voucher_allocations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `voucherId` INTEGER NOT NULL,
                        `salesInvoiceId` INTEGER NOT NULL,
                        `allocatedAmount` TEXT NOT NULL,
                        `allocatedBaseAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, voucherId, salesInvoiceId, COALESCE(CAST(allocatedAmount AS TEXT), '0'), COALESCE(CAST(allocatedBaseAmount AS TEXT), '0')",
                    "id, voucherId, salesInvoiceId, allocatedAmount, allocatedBaseAmount"
                )

                rebuildTable(
                    db,
                    "payment_vouchers",
                    """
                    CREATE TABLE `payment_vouchers` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `voucherType` TEXT NOT NULL,
                        `supplierId` INTEGER,
                        `payeeName` TEXT,
                        `cashAccountId` INTEGER NOT NULL,
                        `targetAccountId` INTEGER,
                        `expenseId` INTEGER,
                        `paymentMethod` TEXT NOT NULL,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `amount` TEXT NOT NULL,
                        `baseAmount` TEXT NOT NULL,
                        `isAdvance` INTEGER NOT NULL,
                        `referenceNo` TEXT,
                        `note` TEXT,
                        `status` TEXT NOT NULL,
                        `branchId` INTEGER,
                        `financialPeriodId` INTEGER,
                        `journalEntryId` INTEGER,
                        `reversalJournalEntryId` INTEGER,
                        `createdBy` TEXT,
                        `postedAt` TEXT
                    )
                    """.trimIndent(),
                    "id, no, date, voucherType, supplierId, payeeName, cashAccountId, targetAccountId, expenseId, paymentMethod, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), COALESCE(CAST(amount AS TEXT), '0'), COALESCE(CAST(baseAmount AS TEXT), '0'), isAdvance, referenceNo, note, status, branchId, financialPeriodId, journalEntryId, reversalJournalEntryId, createdBy, postedAt",
                    "id, no, date, voucherType, supplierId, payeeName, cashAccountId, targetAccountId, expenseId, paymentMethod, currencyId, exchangeRate, amount, baseAmount, isAdvance, referenceNo, note, status, branchId, financialPeriodId, journalEntryId, reversalJournalEntryId, createdBy, postedAt"
                )

                rebuildTable(
                    db,
                    "payment_voucher_allocations",
                    """
                    CREATE TABLE `payment_voucher_allocations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `voucherId` INTEGER NOT NULL,
                        `purchaseInvoiceId` INTEGER NOT NULL,
                        `allocatedAmount` TEXT NOT NULL,
                        `allocatedBaseAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, voucherId, purchaseInvoiceId, COALESCE(CAST(allocatedAmount AS TEXT), '0'), COALESCE(CAST(allocatedBaseAmount AS TEXT), '0')",
                    "id, voucherId, purchaseInvoiceId, allocatedAmount, allocatedBaseAmount"
                )

                rebuildTable(
                    db,
                    "expenses",
                    """
                    CREATE TABLE `expenses` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `no` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `expenseAccountId` INTEGER NOT NULL,
                        `categoryName` TEXT NOT NULL,
                        `payeeName` TEXT,
                        `paymentMode` TEXT NOT NULL,
                        `cashAccountId` INTEGER,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `amount` TEXT NOT NULL,
                        `taxAmount` TEXT NOT NULL,
                        `netAmount` TEXT NOT NULL,
                        `baseNetAmount` TEXT NOT NULL,
                        `referenceNo` TEXT,
                        `note` TEXT,
                        `status` TEXT NOT NULL,
                        `branchId` INTEGER,
                        `financialPeriodId` INTEGER,
                        `journalEntryId` INTEGER,
                        `reversalJournalEntryId` INTEGER,
                        `createdBy` TEXT,
                        `postedAt` TEXT,
                        `taxConfigId` INTEGER,
                        `taxCode` TEXT NOT NULL,
                        `taxName` TEXT NOT NULL,
                        `taxRate` TEXT NOT NULL,
                        `taxType` TEXT NOT NULL,
                        `taxCalculationMode` TEXT NOT NULL,
                        `isTaxInclusive` INTEGER NOT NULL,
                        `isTaxExempt` INTEGER NOT NULL,
                        `taxableAmount` TEXT NOT NULL
                    )
                    """.trimIndent(),
                    "id, no, date, expenseAccountId, categoryName, payeeName, paymentMode, cashAccountId, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), COALESCE(CAST(amount AS TEXT), '0'), COALESCE(CAST(taxAmount AS TEXT), '0'), COALESCE(CAST(netAmount AS TEXT), '0'), COALESCE(CAST(baseNetAmount AS TEXT), '0'), referenceNo, note, status, branchId, financialPeriodId, journalEntryId, reversalJournalEntryId, createdBy, postedAt, taxConfigId, taxCode, taxName, COALESCE(CAST(taxRate AS TEXT), '0'), taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, COALESCE(CAST(taxableAmount AS TEXT), '0')",
                    "id, no, date, expenseAccountId, categoryName, payeeName, paymentMode, cashAccountId, currencyId, exchangeRate, amount, taxAmount, netAmount, baseNetAmount, referenceNo, note, status, branchId, financialPeriodId, journalEntryId, reversalJournalEntryId, createdBy, postedAt, taxConfigId, taxCode, taxName, taxRate, taxType, taxCalculationMode, isTaxInclusive, isTaxExempt, taxableAmount",
                    listOf("CREATE INDEX IF NOT EXISTS `idx_exp_status_date_branch` ON `expenses` (`status`, `date`, `branchId`)")
                )

                rebuildTable(
                    db,
                    "opening_balance_lines",
                    """
                    CREATE TABLE `opening_balance_lines` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `batchId` INTEGER NOT NULL,
                        `targetType` TEXT NOT NULL,
                        `accountId` INTEGER NOT NULL,
                        `customerId` INTEGER,
                        `supplierId` INTEGER,
                        `currencyId` INTEGER NOT NULL,
                        `exchangeRate` TEXT NOT NULL,
                        `debitForeign` TEXT NOT NULL,
                        `creditForeign` TEXT NOT NULL,
                        `debitBase` TEXT NOT NULL,
                        `creditBase` TEXT NOT NULL,
                        `note` TEXT
                    )
                    """.trimIndent(),
                    "id, batchId, targetType, accountId, customerId, supplierId, currencyId, COALESCE(CAST(exchangeRate AS TEXT), '1'), COALESCE(CAST(debitForeign AS TEXT), '0'), COALESCE(CAST(creditForeign AS TEXT), '0'), COALESCE(CAST(debitBase AS TEXT), '0'), COALESCE(CAST(creditBase AS TEXT), '0'), note",
                    "id, batchId, targetType, accountId, customerId, supplierId, currencyId, exchangeRate, debitForeign, creditForeign, debitBase, creditBase, note"
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            private fun addColumnIfMissing(
                db: SupportSQLiteDatabase,
                table: String,
                column: String,
                definition: String
            ) {
                val columns = hashSetOf<String>()
                db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) columns.add(cursor.getString(nameIndex))
                    }
                }
                if (column !in columns) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
                }
            }

            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "invoice_sales", "dueDate", "TEXT DEFAULT NULL")
                addColumnIfMissing(db, "invoice_purchases", "dueDate", "TEXT DEFAULT NULL")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabaseFile(context: Context): java.io.File =
            context.applicationContext.getDatabasePath(DATABASE_NAME)

        fun getInstance(context: Context): AppDatabase {
            val current = INSTANCE
            if (current != null && current.isOpen) return current
            return synchronized(this) {
                val existing = INSTANCE
                if (existing != null && existing.isOpen) {
                    existing
                } else {
                    Room.databaseBuilder(
                        context.applicationContext,
                        AppDatabase::class.java,
                        DATABASE_NAME
                    ).addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9
                    )
                        .build()
                        .also { INSTANCE = it }
                }
            }
        }

        fun closeInstance() {
            synchronized(this) {
                runCatching {
                    INSTANCE?.let { db ->
                        if (db.isOpen) {
                            checkpointWal(db)
                            db.close()
                        }
                    }
                }
                INSTANCE = null
            }
        }

        fun checkpointWal(db: AppDatabase): Triple<Int, Int, Int> {
            val writable = db.openHelper.writableDatabase
            writable.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                return if (cursor.moveToFirst() && cursor.columnCount >= 3) {
                    Triple(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2))
                } else {
                    Triple(0, 0, 0)
                }
            }
        }

        fun removeWalSidecarFiles(dbFile: java.io.File) {
            listOf("-wal", "-shm", "-journal").forEach { suffix ->
                val sidecar = java.io.File("${dbFile.path}$suffix")
                if (sidecar.exists()) {
                    sidecar.delete()
                }
            }
        }
    }
}
