package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "branches")
data class BranchEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val name: String,
    val address: String? = null,
    val phone: String? = null,
    val managerName: String? = null
)

@Entity(tableName = "warehouses")
data class WarehouseEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val code: String = "",
    val name: String,
    val address: String? = null,
    val phone: String? = null,
    val description: String? = null,
    val isActive: Boolean = true,
    val branchId: Int? = null
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val name: String,
    val description: String? = null,
    val parentId: Int? = null
)

@Entity(tableName = "units")
data class UnitEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val name: String,
    val description: String? = null
)

@Entity(tableName = "currencies")
data class CurrencyEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val code: String,
    val name: String,
    val symbol: String,
    val decimalPlaces: Int = 2,
    val exchangeRate: Double = 1.0,
    val isDefault: Boolean = false
)

@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val username: String,
    val name: String,
    val email: String,
    val password: String,
    val roleName: String = "",
    val isActive: Boolean = true,
    val branchId: Int? = null,
    val permissionsJson: String = "",
    val tokenVersion: Int = 1
)

@Entity(tableName = "products")
data class ProductEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val name: String,
    val barcode: String? = null,
    val categoryId: Int,
    val isStopped: Boolean = false,
    val expiryDate: String? = null,
    val notes: String? = null,
    val unitPrecision: Int = 2,
    val trackBatch: Boolean = false,
    val trackExpiry: Boolean = false,
    val allowNegativeStock: Boolean? = null,
    val minStockLevel: Double = 5.0,
    val taxConfigId: Int? = null,
    val isTaxExempt: Boolean = false
)

@Entity(
    tableName = "product_stock",
    indices = [Index(value = ["productId", "warehouseId"], unique = true)]
)
data class ProductStockEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val productId: Int,
    val warehouseId: Int,
    val quantity: Double = 0.0,
    val avgCostBase: Double = 0.0,
    val updatedAt: String? = null
)

@Entity(
    tableName = "product_units",
    indices = [Index(value = ["productStockId", "unitId"], unique = true)]
)
data class ProductUnitEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val productStockId: Int,
    val unitId: Int,
    val isBaseUnit: Boolean = false,
    val factor: Double = 1.0,
    val salePrice: Double = 0.0,
    val purchasePrice: Double = 0.0,
    val costPrice: Double = 0.0
)

@Entity(tableName = "customers")
data class CustomerEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val name: String,
    val email: String? = null,
    val phone: String? = null,
    val address: String? = null,
    val taxNumber: String? = null,
    val commercialReg: String? = null,
    val customerType: String? = null,
    val isActive: Boolean = true,
    val openingBalance: Double = 0.0,
    val balanceType: String = "debit",
    val currentBalance: Double = 0.0,
    val isTaxExempt: Boolean = false,
    val taxExemptionReason: String? = null
)

@Entity(tableName = "suppliers")
data class SupplierEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val name: String,
    val email: String? = null,
    val phone: String? = null,
    val address: String? = null,
    val commercialReg: String? = null,
    val supplierType: String? = null,
    val isActive: Boolean = true,
    val openingBalance: Double = 0.0,
    val balanceType: String = "credit",
    val currentBalance: Double = 0.0,
    val isTaxExempt: Boolean = false,
    val taxExemptionReason: String? = null
)

@Entity(
    tableName = "tax_configs",
    indices = [Index(value = ["code"], unique = true)]
)
data class TaxConfigEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val code: String,
    val name: String,
    val rate: Double = 0.15,
    val taxType: String = "VAT", // VAT | SALES | WITHHOLDING | ZERO_RATED | EXEMPT
    val calculationMode: String = "EXCLUSIVE", // EXCLUSIVE | INCLUSIVE
    val isDefault: Boolean = false,
    val isActive: Boolean = true,
    val effectiveFrom: String? = null,
    val effectiveTo: String? = null,
    val salesAccountId: Int? = null,
    val purchaseAccountId: Int? = null,
    val description: String? = null,
    val createdAt: String = "",
    val updatedAt: String? = null
)

@Entity(
    tableName = "invoice_sales",
    indices = [Index(value = ["status", "date", "branchId"], name = "idx_sales_status_date_branch")]
)
data class InvoiceSalesEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val date: String,
    val paymentType: String = "cash", // cash | credit | transfer
    val status: String = "draft", // draft | posted
    val customerId: Int? = null,
    val warehouseId: Int = 1,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val branchId: Int? = 1,
    val totalAmount: Double = 0.0,
    val discountTotal: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val financialPeriodId: Int? = null,
    val note: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxName: String = "ضريبة القيمة المضافة",
    val taxRate: Double = 0.15,
    val taxType: String = "VAT",
    val taxCalculationMode: String = "EXCLUSIVE",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0
)

@Entity(tableName = "invoice_sales_items")
data class InvoiceSalesItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val invoiceId: Int,
    val productStockId: Int,
    val productId: Int,
    val productName: String,
    val unitName: String,
    val factor: Double = 1.0,
    val quantity: Double = 0.0,
    val price: Double = 0.0,
    val discount: Double = 0.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val expiryDate: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxRate: Double = 0.15,
    val taxType: String = "VAT",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0
)

@Entity(tableName = "sales_returns")
data class SalesReturnEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val invoiceNo: Int,
    val date: String,
    val saleId: Int,
    val customerId: Int,
    val warehouseId: Int = 1,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val financialPeriodId: Int? = null,
    val note: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxName: String = "ضريبة القيمة المضافة",
    val taxRate: Double = 0.15,
    val taxType: String = "VAT",
    val taxCalculationMode: String = "EXCLUSIVE",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0,
    val branchId: Int? = null
)

@Entity(tableName = "sales_return_items")
data class SalesReturnItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val salesReturnId: Int,
    val productId: Int,
    val productStockId: Int,
    val productName: String,
    val unitName: String,
    val factor: Double = 1.0,
    val quantity: Double = 0.0,
    val price: Double = 0.0,
    val total: Double = 0.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val expiryDate: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxRate: Double = 0.15,
    val taxType: String = "VAT",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0
)

@Entity(
    tableName = "invoice_purchases",
    indices = [Index(value = ["status", "date", "branchId"], name = "idx_purch_status_date_branch")]
)
data class InvoicePurchaseEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val invoiceNo: Int,
    val date: String,
    val supplierId: Int,
    val warehouseId: Int = 1,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val branchId: Int? = 1,
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val discountTotal: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val financialPeriodId: Int? = null,
    val note: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxName: String = "ضريبة القيمة المضافة",
    val taxRate: Double = 0.15,
    val taxType: String = "VAT",
    val taxCalculationMode: String = "EXCLUSIVE",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0
)

@Entity(tableName = "invoice_purchase_items")
data class InvoicePurchaseItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val invoiceId: Int,
    val productId: Int,
    val productUnitId: Int? = null,
    val productName: String,
    val unitName: String,
    val factor: Double = 1.0,
    val quantity: Double = 0.0,
    val price: Double = 0.0,
    val discount: Double = 0.0,
    val total: Double = 0.0,
    val batchNo: String? = null,
    val manufacturingDate: String? = null,
    val expiryDate: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxRate: Double = 0.15,
    val taxType: String = "VAT",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0
)

@Entity(tableName = "purchase_returns")
data class PurchaseReturnEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val invoiceNo: Int,
    val date: String,
    val purchaseId: Int,
    val supplierId: Int,
    val warehouseId: Int = 1,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val financialPeriodId: Int? = null,
    val note: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxName: String = "ضريبة القيمة المضافة",
    val taxRate: Double = 0.15,
    val taxType: String = "VAT",
    val taxCalculationMode: String = "EXCLUSIVE",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0,
    val branchId: Int? = null
)

@Entity(tableName = "purchase_return_items")
data class PurchaseReturnItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val purchaseReturnId: Int,
    val productId: Int,
    val productUnitId: Int? = null,
    val productName: String,
    val unitName: String,
    val factor: Double = 1.0,
    val quantity: Double = 0.0,
    val price: Double = 0.0,
    val total: Double = 0.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val expiryDate: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxRate: Double = 0.15,
    val taxType: String = "VAT",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0
)

@Entity(tableName = "stock_movements")
data class StockMovementEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val productId: Int,
    val warehouseId: Int,
    val date: String,
    val movementType: String,
    val referenceType: String,
    val referenceId: Int,
    val quantityBaseIn: Double = 0.0,
    val quantityBaseOut: Double = 0.0,
    val beforeQtyBase: Double = 0.0,
    val afterQtyBase: Double = 0.0,
    val unitCostBase: Double = 0.0,
    val totalCost: Double = 0.0,
    val unitName: String? = null,
    val factor: Double = 1.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val createdBy: String? = null,
    val createdAt: String? = null,
    val isReversal: Boolean = false,
    val reversalOfId: Int? = null,
    val note: String? = null
)

@Entity(tableName = "inventory_adjustments")
data class InventoryAdjustmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val date: String,
    val warehouseId: Int,
    val status: String = "draft", // draft | posted | reversed
    val adjustmentType: String = "MANUAL", // MANUAL | PHYSICAL_COUNT
    val countSessionId: Int? = null,
    val journalEntryId: Int? = null,
    val reversalOfId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val reversedAt: String? = null,
    val note: String? = null
)

@Entity(tableName = "inventory_adjustment_items")
data class InventoryAdjustmentItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val adjustmentId: Int,
    val productId: Int,
    val productName: String,
    val unitName: String = "حبة",
    val factor: Double = 1.0,
    val systemQty: Double,
    val actualQty: Double,
    val quantityDifference: Double,
    val unitCost: Double,
    val totalCost: Double = 0.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val expiryDate: String? = null,
    val reason: String? = null
)

@Entity(tableName = "inventory_policies")
data class InventoryPolicyEntity(
    @PrimaryKey val id: Int = 1,
    val allowNegativeStock: Boolean = false,
    val costingMethod: String = "WAC",
    val expiryWarningDays: Int = 30,
    val blockExpiredIssue: Boolean = true,
    val allocationPolicy: String = "FEFO",
    val enforceBatchOnTracked: Boolean = true,
    val updatedBy: String? = null,
    val updatedAt: String? = null
)

@Entity(tableName = "warehouse_transfers")
data class WarehouseTransferEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val date: String,
    val fromWarehouseId: Int,
    val toWarehouseId: Int,
    val branchId: Int? = 1,
    val status: String = "draft", // draft | posted | reversed
    val note: String? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val reversedAt: String? = null,
    val reversalOfId: Int? = null
)

@Entity(tableName = "warehouse_transfer_items")
data class WarehouseTransferItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val transferId: Int,
    val productId: Int,
    val productName: String,
    val unitName: String = "حبة",
    val factor: Double = 1.0,
    val quantity: Double = 0.0,
    val baseQuantity: Double = 0.0,
    val unitCostBase: Double = 0.0,
    val totalCost: Double = 0.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val expiryDate: String? = null,
    val note: String? = null
)

@Entity(
    tableName = "product_batches",
    indices = [
        Index(value = ["productId", "warehouseId", "batchNo"], unique = true),
        Index(value = ["expiryDate"])
    ]
)
data class ProductBatchEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val productId: Int,
    val warehouseId: Int,
    val batchNo: String,
    val manufacturingDate: String? = null,
    val expiryDate: String? = null,
    val receivedQtyBase: Double = 0.0,
    val remainingQtyBase: Double = 0.0,
    val unitCostBase: Double = 0.0,
    val sourceType: String = "MANUAL",
    val sourceId: Int? = null,
    val status: String = "ACTIVE", // ACTIVE | DEPLETED | EXPIRED | BLOCKED
    val createdAt: String = ""
)

@Entity(tableName = "stock_count_sessions")
data class StockCountSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val date: String,
    val warehouseId: Int,
    val branchId: Int? = 1,
    val status: String = "draft", // draft | in_progress | posted | cancelled
    val snapshotAt: String = "",
    val lastMovementIdAtSnapshot: Int = 0,
    val adjustmentId: Int? = null,
    val note: String? = null,
    val createdBy: String? = null,
    val postedAt: String? = null
)

@Entity(tableName = "stock_count_items")
data class StockCountItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val sessionId: Int,
    val productId: Int,
    val productName: String,
    val barcode: String? = null,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val snapshotQtyBase: Double = 0.0,
    val countedQtyBase: Double? = null,
    val varianceQtyBase: Double = 0.0,
    val unitCostBase: Double = 0.0,
    val varianceValue: Double = 0.0,
    val reason: String? = null,
    val hasMovementConflict: Boolean = false
)

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val code: String,
    val name: String,
    val type: String, // ASSET, LIABILITY, EQUITY, REVENUE, EXPENSE
    val normalBalance: String, // DEBIT, CREDIT
    val systemKey: String? = null,
    val parentId: Int? = null,
    val isSystem: Boolean = true,
    val isLeaf: Boolean = true,
    val isActive: Boolean = true,
    val systemTag: String? = null
)

@Entity(
    tableName = "journal_entries",
    indices = [Index(value = ["status", "date", "branchId"], name = "idx_je_status_date_branch")]
)
data class JournalEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val entryNo: Int = 0,
    val date: String,
    val description: String,
    val referenceNo: String? = null,
    val sourceType: String,
    val sourceId: Int,
    val status: String = "posted", // draft | posted | reversed
    val financialPeriodId: Int? = null,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val createdBy: String? = null,
    val branchId: Int? = null,
    val reversalOfId: Int? = null,
    val reversedById: Int? = null,
    val postedAt: String? = null
)

@Entity(
    tableName = "journal_lines",
    indices = [Index(value = ["journalEntryId", "accountId"], name = "idx_jl_entry_account")]
)
data class JournalLineEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val journalEntryId: Int,
    val accountId: Int,
    val accountCode: String,
    val accountName: String,
    val debit: Double = 0.0,
    val credit: Double = 0.0,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val foreignDebit: Double = 0.0,
    val foreignCredit: Double = 0.0,
    val customerId: Int? = null,
    val supplierId: Int? = null,
    val invoiceNo: Int? = null,
    val note: String? = null,
    val branchId: Int? = null
)

@Entity(tableName = "fiscal_years")
data class FiscalYearEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val code: String,
    val name: String,
    val startDate: String,
    val endDate: String,
    val status: String = "open", // open | closed
    val isDefault: Boolean = false,
    val closedAt: String? = null,
    val closedBy: String? = null,
    val closingJournalEntryId: Int? = null
)

@Entity(tableName = "financial_periods")
data class FinancialPeriodEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val fiscalYearId: Int,
    val periodNumber: Int,
    val name: String,
    val periodType: String = "MONTHLY", // MONTHLY | QUARTERLY | CUSTOM
    val startDate: String,
    val endDate: String,
    val status: String = "open", // open | closed
    val closedAt: String? = null,
    val closedBy: String? = null,
    val reopenedAt: String? = null,
    val reopenedBy: String? = null,
    val reopenReason: String? = null
)

@Entity(tableName = "receipt_vouchers")
data class ReceiptVoucherEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val date: String,
    val customerId: Int,
    val cashAccountId: Int,
    val paymentMethod: String = "cash", // cash | transfer | cheque
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val amount: Double = 0.0,
    val baseAmount: Double = 0.0,
    val isAdvance: Boolean = false,
    val referenceNo: String? = null,
    val note: String? = null,
    val status: String = "draft", // draft | posted | reversed
    val branchId: Int? = 1,
    val financialPeriodId: Int? = null,
    val journalEntryId: Int? = null,
    val reversalJournalEntryId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null
)

@Entity(tableName = "receipt_voucher_allocations")
data class ReceiptVoucherAllocationEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val voucherId: Int,
    val salesInvoiceId: Int,
    val allocatedAmount: Double = 0.0,
    val allocatedBaseAmount: Double = 0.0
)

@Entity(tableName = "payment_vouchers")
data class PaymentVoucherEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val date: String,
    val voucherType: String = "SUPPLIER", // SUPPLIER | EXPENSE | OTHER
    val supplierId: Int? = null,
    val payeeName: String? = null,
    val cashAccountId: Int,
    val targetAccountId: Int? = null,
    val expenseId: Int? = null,
    val paymentMethod: String = "cash", // cash | transfer | cheque
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val amount: Double = 0.0,
    val baseAmount: Double = 0.0,
    val isAdvance: Boolean = false,
    val referenceNo: String? = null,
    val note: String? = null,
    val status: String = "draft", // draft | posted | reversed
    val branchId: Int? = 1,
    val financialPeriodId: Int? = null,
    val journalEntryId: Int? = null,
    val reversalJournalEntryId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null
)

@Entity(tableName = "payment_voucher_allocations")
data class PaymentVoucherAllocationEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val voucherId: Int,
    val purchaseInvoiceId: Int,
    val allocatedAmount: Double = 0.0,
    val allocatedBaseAmount: Double = 0.0
)

@Entity(
    tableName = "expenses",
    indices = [Index(value = ["status", "date", "branchId"], name = "idx_exp_status_date_branch")]
)
data class ExpenseEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val date: String,
    val expenseAccountId: Int,
    val categoryName: String = "",
    val payeeName: String? = null,
    val paymentMode: String = "PAID", // PAID | UNPAID
    val cashAccountId: Int? = null,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val amount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val referenceNo: String? = null,
    val note: String? = null,
    val status: String = "draft", // draft | posted | reversed
    val branchId: Int? = 1,
    val financialPeriodId: Int? = null,
    val journalEntryId: Int? = null,
    val reversalJournalEntryId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String = "ZERO",
    val taxName: String = "بدون ضريبة",
    val taxRate: Double = 0.0,
    val taxType: String = "ZERO_RATED",
    val taxCalculationMode: String = "EXCLUSIVE",
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0
)

@Entity(tableName = "opening_balance_batches")
data class OpeningBalanceBatchEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val no: Int,
    val effectiveDate: String,
    val fiscalYearId: Int? = null,
    val financialPeriodId: Int? = null,
    val autoOffsetEquity: Boolean = true,
    val note: String? = null,
    val status: String = "draft", // draft | posted | reversed
    val journalEntryId: Int? = null,
    val reversalJournalEntryId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null
)

@Entity(tableName = "opening_balance_lines")
data class OpeningBalanceLineEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val batchId: Int,
    val targetType: String = "ACCOUNT", // ACCOUNT | CUSTOMER | SUPPLIER | CASH_BANK
    val accountId: Int,
    val customerId: Int? = null,
    val supplierId: Int? = null,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val debitForeign: Double = 0.0,
    val creditForeign: Double = 0.0,
    val debitBase: Double = 0.0,
    val creditBase: Double = 0.0,
    val note: String? = null
)

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val tableName: String,
    val action: String,
    val userName: String,
    val summary: String,
    val createdAt: String
)

@Entity(tableName = "sequences")
data class SequenceEntity(
    @PrimaryKey val name: String,
    val currentNo: Int
)

@Entity(
    tableName = "revoked_tokens",
    indices = [Index(value = ["jti"], unique = true)]
)
data class RevokedTokenEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val jti: String,
    val userId: Int,
    val expiresAtEpochSec: Long,
    val revokedAt: String
)
