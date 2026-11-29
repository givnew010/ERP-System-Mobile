package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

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
        SequenceEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AccountingDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "almizan_erp.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
