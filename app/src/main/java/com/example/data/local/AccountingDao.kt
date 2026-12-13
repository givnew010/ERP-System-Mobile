package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface AccountingDao {
    // Sequences
    @Query("SELECT * FROM sequences WHERE name = :name")
    suspend fun getSequence(name: String): SequenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSequence(seq: SequenceEntity)

    // Branches
    @Query("SELECT * FROM branches ORDER BY id DESC")
    suspend fun getBranches(): List<BranchEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBranch(item: BranchEntity): Long

    @Update
    suspend fun updateBranch(item: BranchEntity)

    @Query("DELETE FROM branches WHERE id = :id")
    suspend fun deleteBranch(id: Int)

    // Warehouses
    @Query("SELECT * FROM warehouses ORDER BY id DESC")
    suspend fun getWarehouses(): List<WarehouseEntity>

    @Query("SELECT * FROM warehouses WHERE id = :id LIMIT 1")
    suspend fun getWarehouseById(id: Int): WarehouseEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWarehouse(item: WarehouseEntity): Long

    @Update
    suspend fun updateWarehouse(item: WarehouseEntity)

    @Query("DELETE FROM warehouses WHERE id = :id")
    suspend fun deleteWarehouse(id: Int)

    @Query("SELECT COUNT(*) FROM product_stock WHERE warehouseId = :warehouseId")
    suspend fun countProductStocksByWarehouse(warehouseId: Int): Int

    @Query("SELECT COUNT(*) FROM stock_movements WHERE warehouseId = :warehouseId")
    suspend fun countMovementsByWarehouse(warehouseId: Int): Int

    @Query("SELECT COUNT(*) FROM invoice_sales WHERE warehouseId = :warehouseId")
    suspend fun countSalesByWarehouse(warehouseId: Int): Int

    @Query("SELECT COUNT(*) FROM invoice_purchases WHERE warehouseId = :warehouseId")
    suspend fun countPurchasesByWarehouse(warehouseId: Int): Int

    @Query("SELECT COUNT(*) FROM warehouse_transfers WHERE fromWarehouseId = :warehouseId OR toWarehouseId = :warehouseId")
    suspend fun countTransfersByWarehouse(warehouseId: Int): Int

    @Query("SELECT COUNT(*) FROM inventory_adjustments WHERE warehouseId = :warehouseId")
    suspend fun countAdjustmentsByWarehouse(warehouseId: Int): Int

    @Query("SELECT COUNT(*) FROM stock_count_sessions WHERE warehouseId = :warehouseId")
    suspend fun countStockCountsByWarehouse(warehouseId: Int): Int

    // Categories
    @Query("SELECT * FROM categories ORDER BY id DESC")
    suspend fun getCategories(): List<CategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategory(item: CategoryEntity): Long

    @Update
    suspend fun updateCategory(item: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteCategory(id: Int)

    @Query("SELECT COUNT(*) FROM products WHERE categoryId = :categoryId")
    suspend fun countProductsByCategory(categoryId: Int): Int

    // Units
    @Query("SELECT * FROM units ORDER BY id DESC")
    suspend fun getUnits(): List<UnitEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUnit(item: UnitEntity): Long

    @Update
    suspend fun updateUnit(item: UnitEntity)

    @Query("DELETE FROM units WHERE id = :id")
    suspend fun deleteUnit(id: Int)

    @Query("SELECT COUNT(*) FROM product_units WHERE unitId = :unitId")
    suspend fun countProductUnitsByUnit(unitId: Int): Int

    // Currencies
    @Query("SELECT * FROM currencies ORDER BY id DESC")
    suspend fun getCurrencies(): List<CurrencyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCurrency(item: CurrencyEntity): Long

    @Update
    suspend fun updateCurrency(item: CurrencyEntity)

    @Query("DELETE FROM currencies WHERE id = :id")
    suspend fun deleteCurrency(id: Int)

    // Users
    @Query("SELECT * FROM users ORDER BY id DESC")
    suspend fun getUsers(): List<UserEntity>

    @Query("SELECT * FROM users WHERE id = :id LIMIT 1")
    suspend fun getUserById(id: Int): UserEntity?

    @Query("SELECT * FROM users WHERE username = :username LIMIT 1")
    suspend fun getUserByUsername(username: String): UserEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUser(item: UserEntity): Long

    @Update
    suspend fun updateUser(item: UserEntity)

    @Query("DELETE FROM users WHERE id = :id")
    suspend fun deleteUser(id: Int)

    // Products & Stock & ProductUnits
    @Query("SELECT * FROM products ORDER BY id DESC")
    suspend fun getProducts(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE id = :id")
    suspend fun getProductById(id: Int): ProductEntity?

    @Query("SELECT * FROM products WHERE TRIM(LOWER(barcode)) = TRIM(LOWER(:barcode)) LIMIT 1")
    suspend fun getProductByBarcode(barcode: String): ProductEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProduct(item: ProductEntity): Long

    @Update
    suspend fun updateProduct(item: ProductEntity)

    @Query("DELETE FROM products WHERE id = :id")
    suspend fun deleteProduct(id: Int)

    @Query("SELECT * FROM product_stock")
    suspend fun getAllProductStocks(): List<ProductStockEntity>

    @Query("SELECT * FROM product_stock WHERE productId = :productId")
    suspend fun getStocksByProduct(productId: Int): List<ProductStockEntity>

    @Query("SELECT * FROM product_stock WHERE warehouseId = :warehouseId")
    suspend fun getStocksByWarehouse(warehouseId: Int): List<ProductStockEntity>

    @Query("SELECT * FROM product_stock WHERE id = :id")
    suspend fun getProductStockById(id: Int): ProductStockEntity?

    @Query("SELECT * FROM product_stock WHERE productId = :productId AND warehouseId = :warehouseId LIMIT 1")
    suspend fun getStock(productId: Int, warehouseId: Int): ProductStockEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProductStock(item: ProductStockEntity): Long

    @Update
    suspend fun updateProductStock(item: ProductStockEntity)

    @Query("DELETE FROM product_stock WHERE productId = :productId")
    suspend fun deleteProductStockByProduct(productId: Int)

    @Query("SELECT * FROM product_units")
    suspend fun getAllProductUnits(): List<ProductUnitEntity>

    @Query("SELECT * FROM product_units WHERE productStockId = :stockId")
    suspend fun getProductUnitsByStock(stockId: Int): List<ProductUnitEntity>

    @Query("SELECT * FROM product_units WHERE id = :id")
    suspend fun getProductUnitById(id: Int): ProductUnitEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProductUnit(item: ProductUnitEntity): Long

    @Update
    suspend fun updateProductUnit(item: ProductUnitEntity)

    @Query("DELETE FROM product_units WHERE productStockId = :stockId")
    suspend fun deleteProductUnitsByStock(stockId: Int)

    @Query("SELECT COUNT(*) FROM stock_movements WHERE productId = :productId")
    suspend fun countMovementsByProduct(productId: Int): Int

    // Customers
    @Query("SELECT * FROM customers ORDER BY id DESC")
    suspend fun getCustomers(): List<CustomerEntity>

    @Query("SELECT * FROM customers WHERE id = :id")
    suspend fun getCustomerById(id: Int): CustomerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomer(item: CustomerEntity): Long

    @Update
    suspend fun updateCustomer(item: CustomerEntity)

    @Query("DELETE FROM customers WHERE id = :id")
    suspend fun deleteCustomer(id: Int)

    @Query("SELECT COUNT(*) FROM invoice_sales WHERE customerId = :customerId")
    suspend fun countSalesByCustomer(customerId: Int): Int

    // Suppliers
    @Query("SELECT * FROM suppliers ORDER BY id DESC")
    suspend fun getSuppliers(): List<SupplierEntity>

    @Query("SELECT * FROM suppliers WHERE id = :id")
    suspend fun getSupplierById(id: Int): SupplierEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSupplier(item: SupplierEntity): Long

    @Update
    suspend fun updateSupplier(item: SupplierEntity)

    @Query("DELETE FROM suppliers WHERE id = :id")
    suspend fun deleteSupplier(id: Int)

    @Query("SELECT COUNT(*) FROM invoice_purchases WHERE supplierId = :supplierId")
    suspend fun countPurchasesBySupplier(supplierId: Int): Int

    // Sales Invoices
    @Query("SELECT * FROM invoice_sales ORDER BY id DESC")
    suspend fun getSalesInvoices(): List<InvoiceSalesEntity>

    @Query("SELECT * FROM invoice_sales WHERE id = :id")
    suspend fun getSalesInvoiceById(id: Int): InvoiceSalesEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSalesInvoice(item: InvoiceSalesEntity): Long

    @Update
    suspend fun updateSalesInvoice(item: InvoiceSalesEntity)

    @Query("DELETE FROM invoice_sales WHERE id = :id")
    suspend fun deleteSalesInvoice(id: Int)

    @Query("SELECT * FROM invoice_sales_items WHERE invoiceId = :invoiceId")
    suspend fun getSalesInvoiceItems(invoiceId: Int): List<InvoiceSalesItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSalesInvoiceItem(item: InvoiceSalesItemEntity): Long

    @Query("DELETE FROM invoice_sales_items WHERE invoiceId = :invoiceId")
    suspend fun deleteSalesInvoiceItems(invoiceId: Int)

    // Sales Returns
    @Query("SELECT * FROM sales_returns ORDER BY id DESC")
    suspend fun getSalesReturns(): List<SalesReturnEntity>

    @Query("SELECT * FROM sales_returns WHERE id = :id")
    suspend fun getSalesReturnById(id: Int): SalesReturnEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSalesReturn(item: SalesReturnEntity): Long

    @Update
    suspend fun updateSalesReturn(item: SalesReturnEntity)

    @Query("DELETE FROM sales_returns WHERE id = :id")
    suspend fun deleteSalesReturn(id: Int)

    @Query("SELECT * FROM sales_return_items WHERE salesReturnId = :returnId")
    suspend fun getSalesReturnItems(returnId: Int): List<SalesReturnItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSalesReturnItem(item: SalesReturnItemEntity): Long

    @Query("DELETE FROM sales_return_items WHERE salesReturnId = :returnId")
    suspend fun deleteSalesReturnItems(returnId: Int)

    // Purchase Invoices
    @Query("SELECT * FROM invoice_purchases ORDER BY id DESC")
    suspend fun getPurchaseInvoices(): List<InvoicePurchaseEntity>

    @Query("SELECT * FROM invoice_purchases WHERE id = :id")
    suspend fun getPurchaseInvoiceById(id: Int): InvoicePurchaseEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseInvoice(item: InvoicePurchaseEntity): Long

    @Update
    suspend fun updatePurchaseInvoice(item: InvoicePurchaseEntity)

    @Query("DELETE FROM invoice_purchases WHERE id = :id")
    suspend fun deletePurchaseInvoice(id: Int)

    @Query("SELECT * FROM invoice_purchase_items WHERE invoiceId = :invoiceId")
    suspend fun getPurchaseInvoiceItems(invoiceId: Int): List<InvoicePurchaseItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseInvoiceItem(item: InvoicePurchaseItemEntity): Long

    @Query("DELETE FROM invoice_purchase_items WHERE invoiceId = :invoiceId")
    suspend fun deletePurchaseInvoiceItems(invoiceId: Int)

    // Purchase Returns
    @Query("SELECT * FROM purchase_returns ORDER BY id DESC")
    suspend fun getPurchaseReturns(): List<PurchaseReturnEntity>

    @Query("SELECT * FROM purchase_returns WHERE id = :id")
    suspend fun getPurchaseReturnById(id: Int): PurchaseReturnEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseReturn(item: PurchaseReturnEntity): Long

    @Update
    suspend fun updatePurchaseReturn(item: PurchaseReturnEntity)

    @Query("DELETE FROM purchase_returns WHERE id = :id")
    suspend fun deletePurchaseReturn(id: Int)

    @Query("SELECT * FROM purchase_return_items WHERE purchaseReturnId = :returnId")
    suspend fun getPurchaseReturnItems(returnId: Int): List<PurchaseReturnItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPurchaseReturnItem(item: PurchaseReturnItemEntity): Long

    @Query("DELETE FROM purchase_return_items WHERE purchaseReturnId = :returnId")
    suspend fun deletePurchaseReturnItems(returnId: Int)

    // Stock Movements & Inventory Adjustments
    @Query("SELECT * FROM stock_movements ORDER BY id DESC")
    suspend fun getStockMovements(): List<StockMovementEntity>

    @Query("SELECT * FROM stock_movements WHERE referenceType = :refType AND referenceId = :refId ORDER BY id ASC")
    suspend fun getStockMovementsByReference(refType: String, refId: Int): List<StockMovementEntity>

    @Query("SELECT * FROM stock_movements WHERE warehouseId = :warehouseId AND id > :afterId ORDER BY id ASC")
    suspend fun getStockMovementsAfterIdForWarehouse(warehouseId: Int, afterId: Int): List<StockMovementEntity>

    @Query("SELECT COALESCE(MAX(id), 0) FROM stock_movements")
    suspend fun getMaxStockMovementId(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStockMovement(item: StockMovementEntity): Long

    @Query("SELECT * FROM inventory_adjustments ORDER BY id DESC")
    suspend fun getInventoryAdjustments(): List<InventoryAdjustmentEntity>

    @Query("SELECT * FROM inventory_adjustments WHERE id = :id")
    suspend fun getInventoryAdjustmentById(id: Int): InventoryAdjustmentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertInventoryAdjustment(item: InventoryAdjustmentEntity): Long

    @Update
    suspend fun updateInventoryAdjustment(item: InventoryAdjustmentEntity)

    @Query("DELETE FROM inventory_adjustments WHERE id = :id")
    suspend fun deleteInventoryAdjustment(id: Int)

    @Query("SELECT * FROM inventory_adjustment_items WHERE adjustmentId = :adjId")
    suspend fun getInventoryAdjustmentItems(adjId: Int): List<InventoryAdjustmentItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertInventoryAdjustmentItem(item: InventoryAdjustmentItemEntity): Long

    @Update
    suspend fun updateInventoryAdjustmentItem(item: InventoryAdjustmentItemEntity)

    @Query("DELETE FROM inventory_adjustment_items WHERE adjustmentId = :adjId")
    suspend fun deleteInventoryAdjustmentItems(adjId: Int)

    // Phase 3 Inventory Policies, Transfers, Batches & Physical Count Sessions
    @Query("SELECT * FROM inventory_policies WHERE id = 1 LIMIT 1")
    suspend fun getInventoryPolicy(): InventoryPolicyEntity?

    @Query("SELECT * FROM inventory_policies")
    suspend fun getAllInventoryPolicies(): List<InventoryPolicyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveInventoryPolicy(item: InventoryPolicyEntity)

    @Query("SELECT * FROM warehouse_transfers ORDER BY id DESC")
    suspend fun getWarehouseTransfers(): List<WarehouseTransferEntity>

    @Query("SELECT * FROM warehouse_transfers WHERE id = :id LIMIT 1")
    suspend fun getWarehouseTransferById(id: Int): WarehouseTransferEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWarehouseTransfer(item: WarehouseTransferEntity): Long

    @Update
    suspend fun updateWarehouseTransfer(item: WarehouseTransferEntity)

    @Query("DELETE FROM warehouse_transfers WHERE id = :id")
    suspend fun deleteWarehouseTransfer(id: Int)

    @Query("SELECT * FROM warehouse_transfer_items")
    suspend fun getAllWarehouseTransferItems(): List<WarehouseTransferItemEntity>

    @Query("SELECT * FROM warehouse_transfer_items WHERE transferId = :transferId")
    suspend fun getWarehouseTransferItems(transferId: Int): List<WarehouseTransferItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWarehouseTransferItem(item: WarehouseTransferItemEntity): Long

    @Update
    suspend fun updateWarehouseTransferItem(item: WarehouseTransferItemEntity)

    @Query("DELETE FROM warehouse_transfer_items WHERE transferId = :transferId")
    suspend fun deleteWarehouseTransferItems(transferId: Int)

    @Query("SELECT * FROM product_batches ORDER BY CASE WHEN expiryDate IS NULL THEN 1 ELSE 0 END ASC, expiryDate ASC, id ASC")
    suspend fun getProductBatches(): List<ProductBatchEntity>

    @Query("SELECT * FROM product_batches WHERE id = :id LIMIT 1")
    suspend fun getProductBatchById(id: Int): ProductBatchEntity?

    @Query("SELECT * FROM product_batches WHERE productId = :productId AND warehouseId = :warehouseId ORDER BY CASE WHEN expiryDate IS NULL THEN 1 ELSE 0 END ASC, expiryDate ASC, id ASC")
    suspend fun getProductBatchesForStock(productId: Int, warehouseId: Int): List<ProductBatchEntity>

    @Query("SELECT * FROM product_batches WHERE productId = :productId AND warehouseId = :warehouseId AND TRIM(LOWER(batchNo)) = TRIM(LOWER(:batchNo)) LIMIT 1")
    suspend fun getProductBatchByNo(productId: Int, warehouseId: Int, batchNo: String): ProductBatchEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProductBatch(item: ProductBatchEntity): Long

    @Update
    suspend fun updateProductBatch(item: ProductBatchEntity)

    @Query("SELECT * FROM stock_count_sessions ORDER BY id DESC")
    suspend fun getStockCountSessions(): List<StockCountSessionEntity>

    @Query("SELECT * FROM stock_count_sessions WHERE id = :id LIMIT 1")
    suspend fun getStockCountSessionById(id: Int): StockCountSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStockCountSession(item: StockCountSessionEntity): Long

    @Update
    suspend fun updateStockCountSession(item: StockCountSessionEntity)

    @Query("DELETE FROM stock_count_sessions WHERE id = :id")
    suspend fun deleteStockCountSession(id: Int)

    @Query("SELECT * FROM stock_count_items")
    suspend fun getAllStockCountItems(): List<StockCountItemEntity>

    @Query("SELECT * FROM stock_count_items WHERE sessionId = :sessionId ORDER BY id ASC")
    suspend fun getStockCountItems(sessionId: Int): List<StockCountItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStockCountItem(item: StockCountItemEntity): Long

    @Update
    suspend fun updateStockCountItem(item: StockCountItemEntity)

    @Query("DELETE FROM stock_count_items WHERE sessionId = :sessionId")
    suspend fun deleteStockCountItems(sessionId: Int)

    @Query("SELECT COUNT(*) FROM sales_returns WHERE customerId = :customerId")
    suspend fun countSalesReturnsByCustomer(customerId: Int): Int

    @Query("SELECT * FROM invoice_sales WHERE customerId = :customerId ORDER BY id DESC")
    suspend fun getSalesInvoicesByCustomer(customerId: Int): List<InvoiceSalesEntity>

    @Query("SELECT * FROM invoice_purchases WHERE supplierId = :supplierId ORDER BY id DESC")
    suspend fun getPurchaseInvoicesBySupplier(supplierId: Int): List<InvoicePurchaseEntity>

    // Accounts, Journal Entries, Audit Logs
    @Query("SELECT * FROM accounts ORDER BY code ASC")
    suspend fun getAccounts(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id LIMIT 1")
    suspend fun getAccountById(id: Int): AccountEntity?

    @Query("SELECT * FROM accounts WHERE code = :code LIMIT 1")
    suspend fun getAccountByCode(code: String): AccountEntity?

    @Query("SELECT * FROM accounts WHERE systemKey = :key LIMIT 1")
    suspend fun getAccountBySystemKey(key: String): AccountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAccount(item: AccountEntity): Long

    @Update
    suspend fun updateAccount(item: AccountEntity)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun deleteAccount(id: Int)

    @Query("SELECT COUNT(*) FROM journal_lines WHERE accountId = :accountId")
    suspend fun countJournalLinesByAccount(accountId: Int): Int

    @Query("SELECT COUNT(*) FROM accounts WHERE parentId = :parentId")
    suspend fun countChildAccounts(parentId: Int): Int

    @Query("SELECT * FROM journal_entries ORDER BY id DESC")
    suspend fun getJournalEntries(): List<JournalEntryEntity>

    @Query("SELECT * FROM journal_entries WHERE id = :id LIMIT 1")
    suspend fun getJournalEntryById(id: Int): JournalEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertJournalEntry(item: JournalEntryEntity): Long

    @Update
    suspend fun updateJournalEntry(item: JournalEntryEntity)

    @Query("DELETE FROM journal_entries WHERE id = :id")
    suspend fun deleteJournalEntry(id: Int)

    @Query("SELECT * FROM journal_lines")
    suspend fun getAllJournalLines(): List<JournalLineEntity>

    @Query("SELECT * FROM journal_lines WHERE journalEntryId = :entryId")
    suspend fun getJournalLinesByEntry(entryId: Int): List<JournalLineEntity>

    @Query("DELETE FROM journal_lines WHERE journalEntryId = :entryId")
    suspend fun deleteJournalLinesByEntry(entryId: Int)

    @Query("SELECT * FROM journal_lines WHERE accountId = :accountId ORDER BY id ASC")
    suspend fun getJournalLinesByAccount(accountId: Int): List<JournalLineEntity>

    @Query("SELECT * FROM journal_lines WHERE customerId = :customerId ORDER BY id DESC")
    suspend fun getJournalLinesByCustomer(customerId: Int): List<JournalLineEntity>

    @Query("SELECT * FROM journal_lines WHERE supplierId = :supplierId ORDER BY id DESC")
    suspend fun getJournalLinesBySupplier(supplierId: Int): List<JournalLineEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertJournalLine(item: JournalLineEntity): Long

    // Fiscal Years & Financial Periods
    @Query("SELECT * FROM fiscal_years ORDER BY startDate DESC, id DESC")
    suspend fun getFiscalYears(): List<FiscalYearEntity>

    @Query("SELECT * FROM fiscal_years WHERE id = :id LIMIT 1")
    suspend fun getFiscalYearById(id: Int): FiscalYearEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFiscalYear(item: FiscalYearEntity): Long

    @Update
    suspend fun updateFiscalYear(item: FiscalYearEntity)

    @Query("SELECT * FROM financial_periods ORDER BY startDate ASC, periodNumber ASC")
    suspend fun getFinancialPeriods(): List<FinancialPeriodEntity>

    @Query("SELECT * FROM financial_periods WHERE fiscalYearId = :fiscalYearId ORDER BY periodNumber ASC, startDate ASC")
    suspend fun getFinancialPeriodsByYear(fiscalYearId: Int): List<FinancialPeriodEntity>

    @Query("SELECT * FROM financial_periods WHERE id = :id LIMIT 1")
    suspend fun getFinancialPeriodById(id: Int): FinancialPeriodEntity?

    @Query("SELECT * FROM financial_periods WHERE startDate <= :date AND endDate >= :date ORDER BY id ASC LIMIT 1")
    suspend fun findFinancialPeriodForDate(date: String): FinancialPeriodEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFinancialPeriod(item: FinancialPeriodEntity): Long

    @Update
    suspend fun updateFinancialPeriod(item: FinancialPeriodEntity)

    // Receipt Vouchers
    @Query("SELECT * FROM receipt_vouchers ORDER BY id DESC")
    suspend fun getReceiptVouchers(): List<ReceiptVoucherEntity>

    @Query("SELECT * FROM receipt_vouchers WHERE id = :id LIMIT 1")
    suspend fun getReceiptVoucherById(id: Int): ReceiptVoucherEntity?

    @Query("SELECT * FROM receipt_vouchers WHERE customerId = :customerId ORDER BY id DESC")
    suspend fun getReceiptVouchersByCustomer(customerId: Int): List<ReceiptVoucherEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReceiptVoucher(item: ReceiptVoucherEntity): Long

    @Update
    suspend fun updateReceiptVoucher(item: ReceiptVoucherEntity)

    @Query("DELETE FROM receipt_vouchers WHERE id = :id")
    suspend fun deleteReceiptVoucher(id: Int)

    @Query("SELECT * FROM receipt_voucher_allocations")
    suspend fun getAllReceiptVoucherAllocations(): List<ReceiptVoucherAllocationEntity>

    @Query("SELECT * FROM receipt_voucher_allocations WHERE voucherId = :voucherId")
    suspend fun getReceiptVoucherAllocations(voucherId: Int): List<ReceiptVoucherAllocationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReceiptVoucherAllocation(item: ReceiptVoucherAllocationEntity): Long

    @Query("DELETE FROM receipt_voucher_allocations WHERE voucherId = :voucherId")
    suspend fun deleteReceiptVoucherAllocations(voucherId: Int)

    // Payment Vouchers
    @Query("SELECT * FROM payment_vouchers ORDER BY id DESC")
    suspend fun getPaymentVouchers(): List<PaymentVoucherEntity>

    @Query("SELECT * FROM payment_vouchers WHERE id = :id LIMIT 1")
    suspend fun getPaymentVoucherById(id: Int): PaymentVoucherEntity?

    @Query("SELECT * FROM payment_vouchers WHERE supplierId = :supplierId ORDER BY id DESC")
    suspend fun getPaymentVouchersBySupplier(supplierId: Int): List<PaymentVoucherEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPaymentVoucher(item: PaymentVoucherEntity): Long

    @Update
    suspend fun updatePaymentVoucher(item: PaymentVoucherEntity)

    @Query("DELETE FROM payment_vouchers WHERE id = :id")
    suspend fun deletePaymentVoucher(id: Int)

    @Query("SELECT * FROM payment_voucher_allocations")
    suspend fun getAllPaymentVoucherAllocations(): List<PaymentVoucherAllocationEntity>

    @Query("SELECT * FROM payment_voucher_allocations WHERE voucherId = :voucherId")
    suspend fun getPaymentVoucherAllocations(voucherId: Int): List<PaymentVoucherAllocationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPaymentVoucherAllocation(item: PaymentVoucherAllocationEntity): Long

    @Query("DELETE FROM payment_voucher_allocations WHERE voucherId = :voucherId")
    suspend fun deletePaymentVoucherAllocations(voucherId: Int)

    // Expenses
    @Query("SELECT * FROM expenses ORDER BY id DESC")
    suspend fun getExpenses(): List<ExpenseEntity>

    @Query("SELECT * FROM expenses WHERE id = :id LIMIT 1")
    suspend fun getExpenseById(id: Int): ExpenseEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpense(item: ExpenseEntity): Long

    @Update
    suspend fun updateExpense(item: ExpenseEntity)

    @Query("DELETE FROM expenses WHERE id = :id")
    suspend fun deleteExpense(id: Int)

    // Phase 4 Tax Configurations
    @Query("SELECT * FROM tax_configs ORDER BY isDefault DESC, isActive DESC, id ASC")
    suspend fun getTaxConfigs(): List<TaxConfigEntity>

    @Query("SELECT * FROM tax_configs WHERE id = :id LIMIT 1")
    suspend fun getTaxConfigById(id: Int): TaxConfigEntity?

    @Query("SELECT * FROM tax_configs WHERE TRIM(UPPER(code)) = TRIM(UPPER(:code)) LIMIT 1")
    suspend fun getTaxConfigByCode(code: String): TaxConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTaxConfig(item: TaxConfigEntity): Long

    @Update
    suspend fun updateTaxConfig(item: TaxConfigEntity)

    @Query("DELETE FROM tax_configs WHERE id = :id")
    suspend fun deleteTaxConfig(id: Int)

    @Query("SELECT COUNT(*) FROM products WHERE taxConfigId = :taxConfigId")
    suspend fun countProductsByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM invoice_sales WHERE taxConfigId = :taxConfigId")
    suspend fun countSalesByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM invoice_sales_items WHERE taxConfigId = :taxConfigId")
    suspend fun countSalesItemsByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM sales_returns WHERE taxConfigId = :taxConfigId")
    suspend fun countSalesReturnsByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM sales_return_items WHERE taxConfigId = :taxConfigId")
    suspend fun countSalesReturnItemsByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM invoice_purchases WHERE taxConfigId = :taxConfigId")
    suspend fun countPurchasesByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM invoice_purchase_items WHERE taxConfigId = :taxConfigId")
    suspend fun countPurchaseItemsByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM purchase_returns WHERE taxConfigId = :taxConfigId")
    suspend fun countPurchaseReturnsByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM purchase_return_items WHERE taxConfigId = :taxConfigId")
    suspend fun countPurchaseReturnItemsByTaxConfig(taxConfigId: Int): Int

    @Query("SELECT COUNT(*) FROM expenses WHERE taxConfigId = :taxConfigId")
    suspend fun countExpensesByTaxConfig(taxConfigId: Int): Int

    // Opening Balance Batches
    @Query("SELECT * FROM opening_balance_batches ORDER BY id DESC")
    suspend fun getOpeningBalanceBatches(): List<OpeningBalanceBatchEntity>

    @Query("SELECT * FROM opening_balance_batches WHERE id = :id LIMIT 1")
    suspend fun getOpeningBalanceBatchById(id: Int): OpeningBalanceBatchEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOpeningBalanceBatch(item: OpeningBalanceBatchEntity): Long

    @Update
    suspend fun updateOpeningBalanceBatch(item: OpeningBalanceBatchEntity)

    @Query("DELETE FROM opening_balance_batches WHERE id = :id")
    suspend fun deleteOpeningBalanceBatch(id: Int)

    @Query("SELECT * FROM opening_balance_lines")
    suspend fun getAllOpeningBalanceLines(): List<OpeningBalanceLineEntity>

    @Query("SELECT * FROM opening_balance_lines WHERE batchId = :batchId")
    suspend fun getOpeningBalanceLines(batchId: Int): List<OpeningBalanceLineEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOpeningBalanceLine(item: OpeningBalanceLineEntity): Long

    @Query("DELETE FROM opening_balance_lines WHERE batchId = :batchId")
    suspend fun deleteOpeningBalanceLines(batchId: Int)

    @Query("SELECT * FROM audit_logs ORDER BY id DESC LIMIT 100")
    suspend fun getAuditLogs(): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAuditLog(item: AuditLogEntity): Long

    // JWT Revocation
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRevokedToken(item: RevokedTokenEntity): Long

    @Query("SELECT COUNT(*) FROM revoked_tokens WHERE jti = :jti")
    suspend fun countRevokedTokenByJti(jti: String): Int

    @Query("DELETE FROM revoked_tokens WHERE expiresAtEpochSec < :nowEpochSec")
    suspend fun purgeExpiredRevokedTokens(nowEpochSec: Long)

    // Backup & Restore helpers
    @Query("SELECT * FROM sequences")
    suspend fun getAllSequences(): List<SequenceEntity>

    @Query("SELECT * FROM invoice_sales_items")
    suspend fun getAllSalesInvoiceItems(): List<InvoiceSalesItemEntity>

    @Query("SELECT * FROM sales_return_items")
    suspend fun getAllSalesReturnItems(): List<SalesReturnItemEntity>

    @Query("SELECT * FROM invoice_purchase_items")
    suspend fun getAllPurchaseInvoiceItems(): List<InvoicePurchaseItemEntity>

    @Query("SELECT * FROM purchase_return_items")
    suspend fun getAllPurchaseReturnItems(): List<PurchaseReturnItemEntity>

    @Query("SELECT * FROM inventory_adjustment_items")
    suspend fun getAllInventoryAdjustmentItems(): List<InventoryAdjustmentItemEntity>

    @Query("SELECT * FROM audit_logs ORDER BY id DESC")
    suspend fun getAllAuditLogs(): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllBranches(items: List<BranchEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllWarehouses(items: List<WarehouseEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllCategories(items: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllUnits(items: List<UnitEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllCurrencies(items: List<CurrencyEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllUsers(items: List<UserEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllProducts(items: List<ProductEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllProductStocks(items: List<ProductStockEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllProductUnits(items: List<ProductUnitEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllCustomers(items: List<CustomerEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllSuppliers(items: List<SupplierEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllSalesInvoices(items: List<InvoiceSalesEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllSalesInvoiceItems(items: List<InvoiceSalesItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllSalesReturns(items: List<SalesReturnEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllSalesReturnItems(items: List<SalesReturnItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllPurchaseInvoices(items: List<InvoicePurchaseEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllPurchaseInvoiceItems(items: List<InvoicePurchaseItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllPurchaseReturns(items: List<PurchaseReturnEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllPurchaseReturnItems(items: List<PurchaseReturnItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllStockMovements(items: List<StockMovementEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllInventoryAdjustments(items: List<InventoryAdjustmentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllInventoryAdjustmentItems(items: List<InventoryAdjustmentItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllAccounts(items: List<AccountEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllJournalEntries(items: List<JournalEntryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllJournalLines(items: List<JournalLineEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllFiscalYears(items: List<FiscalYearEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllFinancialPeriods(items: List<FinancialPeriodEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllReceiptVouchers(items: List<ReceiptVoucherEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllReceiptVoucherAllocations(items: List<ReceiptVoucherAllocationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllPaymentVouchers(items: List<PaymentVoucherEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllPaymentVoucherAllocations(items: List<PaymentVoucherAllocationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllExpenses(items: List<ExpenseEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllOpeningBalanceBatches(items: List<OpeningBalanceBatchEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllOpeningBalanceLines(items: List<OpeningBalanceLineEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllAuditLogs(items: List<AuditLogEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllSequences(items: List<SequenceEntity>)

    // Safe non-overwriting inserts for JSON Merge Import
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreBranch(item: BranchEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreWarehouse(item: WarehouseEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreCategory(item: CategoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreUnit(item: UnitEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreCurrency(item: CurrencyEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreUser(item: UserEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreProduct(item: ProductEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreProductStock(item: ProductStockEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreProductUnit(item: ProductUnitEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreCustomer(item: CustomerEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreSupplier(item: SupplierEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreSalesInvoice(item: InvoiceSalesEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreSalesInvoiceItem(item: InvoiceSalesItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreSalesReturn(item: SalesReturnEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreSalesReturnItem(item: SalesReturnItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnorePurchaseInvoice(item: InvoicePurchaseEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnorePurchaseInvoiceItem(item: InvoicePurchaseItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnorePurchaseReturn(item: PurchaseReturnEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnorePurchaseReturnItem(item: PurchaseReturnItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreStockMovement(item: StockMovementEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreInventoryAdjustment(item: InventoryAdjustmentEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreInventoryAdjustmentItem(item: InventoryAdjustmentItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreAccount(item: AccountEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreJournalEntry(item: JournalEntryEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreJournalLine(item: JournalLineEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreFiscalYear(item: FiscalYearEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreFinancialPeriod(item: FinancialPeriodEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreReceiptVoucher(item: ReceiptVoucherEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreReceiptVoucherAllocation(item: ReceiptVoucherAllocationEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnorePaymentVoucher(item: PaymentVoucherEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnorePaymentVoucherAllocation(item: PaymentVoucherAllocationEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreExpense(item: ExpenseEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreOpeningBalanceBatch(item: OpeningBalanceBatchEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreOpeningBalanceLine(item: OpeningBalanceLineEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreAuditLog(item: AuditLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreSequence(item: SequenceEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllInventoryPolicies(items: List<InventoryPolicyEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllWarehouseTransfers(items: List<WarehouseTransferEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllWarehouseTransferItems(items: List<WarehouseTransferItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllProductBatches(items: List<ProductBatchEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllStockCountSessions(items: List<StockCountSessionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllStockCountItems(items: List<StockCountItemEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreInventoryPolicy(item: InventoryPolicyEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreWarehouseTransfer(item: WarehouseTransferEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreWarehouseTransferItem(item: WarehouseTransferItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreProductBatch(item: ProductBatchEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreStockCountSession(item: StockCountSessionEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreStockCountItem(item: StockCountItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllTaxConfigs(items: List<TaxConfigEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreTaxConfig(item: TaxConfigEntity): Long
}
