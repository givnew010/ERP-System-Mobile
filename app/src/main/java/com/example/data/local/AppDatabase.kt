package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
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
        OpeningBalanceLineEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AccountingDao

    companion object {
        const val DATABASE_NAME = "almizan_erp.db"
        const val DATABASE_LOGICAL_NAME = "almizan_erp"
        const val DATABASE_VERSION = 4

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

        val ALL_TABLE_NAMES = CORE_V1_TABLE_NAMES + PHASE2_TABLE_NAMES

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
                    ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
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
