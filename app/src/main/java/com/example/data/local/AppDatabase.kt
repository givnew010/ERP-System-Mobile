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
        RevokedTokenEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AccountingDao

    companion object {
        const val DATABASE_NAME = "almizan_erp.db"
        const val DATABASE_LOGICAL_NAME = "almizan_erp"
        const val DATABASE_VERSION = 3

        val ALL_TABLE_NAMES = listOf(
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
                    ).addMigrations(MIGRATION_1_2, MIGRATION_2_3)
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
