package com.example.data.network

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class LoginRequest(val username: String, val password: String)

@JsonClass(generateAdapter = true)
data class SectionPermissionDto(
    val sectionRoute: String,
    val canView: Boolean = true,
    val canAdd: Boolean = true,
    val canEdit: Boolean = true,
    val canDelete: Boolean = true,
    val canPost: Boolean = true,
    val canPrint: Boolean = true
)

@JsonClass(generateAdapter = true)
data class UserDto(
    val id: Int,
    val no: Int,
    val username: String,
    val name: String,
    val email: String,
    val role: String = "",
    val isActive: Boolean,
    val branchId: Int? = null,
    val permissions: List<SectionPermissionDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class LoginResponse(
    val token: String,
    val user: UserDto,
    val expiresAt: Long? = null
)

@JsonClass(generateAdapter = true)
data class UserCreateRequest(
    val username: String,
    val name: String,
    val email: String,
    val password: String = "",
    val role: String = "",
    val isActive: Boolean = true,
    val branchId: Int? = 1,
    val permissions: List<SectionPermissionDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class DashboardSummaryDto(
    val totalSales: Double,
    val postedSalesCount: Int,
    val totalPurchases: Double,
    val postedPurchasesCount: Int,
    val totalSalesReturns: Double,
    val totalPurchaseReturns: Double,
    val inventoryValue: Double,
    val cashBalance: Double,
    val productsCount: Int,
    val customersCount: Int,
    val suppliersCount: Int,
    val lowStockCount: Int
)

@JsonClass(generateAdapter = true)
data class BranchDto(
    val id: Int = 0,
    val no: Int = 0,
    val name: String,
    val address: String? = null,
    val phone: String? = null,
    val managerName: String? = null
)

@JsonClass(generateAdapter = true)
data class WarehouseDto(
    val id: Int = 0,
    val no: Int = 0,
    val code: String = "",
    val name: String,
    val address: String? = null,
    val phone: String? = null,
    val description: String? = null,
    val isActive: Boolean = true,
    val branchId: Int? = null,
    val branchName: String? = null,
    val totalProducts: Int = 0,
    val totalQuantity: Double = 0.0,
    val totalValuation: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class CategoryDto(
    val id: Int = 0,
    val no: Int = 0,
    val name: String,
    val description: String? = null,
    val parentId: Int? = null
)

@JsonClass(generateAdapter = true)
data class UnitDto(
    val id: Int = 0,
    val no: Int = 0,
    val name: String,
    val description: String? = null
)

@JsonClass(generateAdapter = true)
data class CurrencyDto(
    val id: Int = 0,
    val no: Int = 0,
    val code: String,
    val name: String,
    val symbol: String,
    val decimalPlaces: Int = 2,
    val exchangeRate: Double = 1.0,
    val isDefault: Boolean = false
)

@JsonClass(generateAdapter = true)
data class ProductUnitDto(
    val id: Int = 0,
    val productStockId: Int = 0,
    val unitId: Int,
    val unitName: String = "",
    val isBaseUnit: Boolean = false,
    val factor: Double = 1.0,
    val salePrice: Double = 0.0,
    val purchasePrice: Double = 0.0,
    val costPrice: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class ProductWarehouseStockDto(
    val productStockId: Int = 0,
    val warehouseId: Int,
    val warehouseCode: String = "",
    val warehouseName: String,
    val isWarehouseActive: Boolean = true,
    val quantity: Double = 0.0,
    val avgCostBase: Double = 0.0,
    val valuation: Double = 0.0,
    val activeBatchesCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class ProductDto(
    val id: Int = 0,
    val no: Int = 0,
    val name: String,
    val barcode: String? = null,
    val categoryId: Int,
    val categoryName: String = "",
    val warehouseId: Int = 1,
    val warehouseName: String = "",
    val productStockId: Int = 0,
    val currentQuantity: Double = 0.0,
    val totalQuantityAllWarehouses: Double = 0.0,
    val avgCostBase: Double = 0.0,
    val unitPrecision: Int = 2,
    val trackBatch: Boolean = false,
    val trackExpiry: Boolean = false,
    val allowNegativeStock: Boolean? = null,
    val minStockLevel: Double = 5.0,
    val isStopped: Boolean = false,
    val expiryDate: String? = null,
    val notes: String? = null,
    val units: List<ProductUnitDto> = emptyList(),
    val warehouseStocks: List<ProductWarehouseStockDto> = emptyList(),
    val activeBatchesCount: Int = 0,
    val earliestExpiryDate: String? = null
)

@JsonClass(generateAdapter = true)
data class CustomerDto(
    val id: Int = 0,
    val no: Int = 0,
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
    val currentBalance: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class SupplierDto(
    val id: Int = 0,
    val no: Int = 0,
    val name: String,
    val email: String? = null,
    val phone: String? = null,
    val address: String? = null,
    val commercialReg: String? = null,
    val supplierType: String? = null,
    val isActive: Boolean = true,
    val openingBalance: Double = 0.0,
    val balanceType: String = "credit",
    val currentBalance: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class InvoiceItemDto(
    val id: Int = 0,
    val productStockId: Int = 0,
    val productId: Int,
    val productUnitId: Int? = null,
    val productName: String = "",
    val unitName: String = "",
    val factor: Double = 1.0,
    val quantity: Double = 1.0,
    val price: Double = 0.0,
    val discount: Double = 0.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val manufacturingDate: String? = null,
    val expiryDate: String? = null
)

@JsonClass(generateAdapter = true)
data class SalesInvoiceDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val paymentType: String = "cash",
    val status: String = "draft",
    val customerId: Int? = null,
    val customerName: String = "",
    val warehouseId: Int = 1,
    val currencyId: Int = 1,
    val currencyCode: String = "SAR",
    val exchangeRate: Double = 1.0,
    val totalAmount: Double = 0.0,
    val discountTotal: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val remainingAmount: Double = 0.0,
    val financialPeriodId: Int? = null,
    val note: String? = null,
    val items: List<InvoiceItemDto> = emptyList(),
    val branchId: Int? = null
)

@JsonClass(generateAdapter = true)
data class SalesReturnDto(
    val id: Int = 0,
    val invoiceNo: Int = 0,
    val date: String,
    val saleId: Int,
    val referenceInvoiceNo: Int = 0,
    val customerId: Int,
    val customerName: String = "",
    val warehouseId: Int = 1,
    val currencyId: Int = 1,
    val currencyCode: String = "SAR",
    val exchangeRate: Double = 1.0,
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val financialPeriodId: Int? = null,
    val note: String? = null,
    val items: List<InvoiceItemDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class PurchaseInvoiceDto(
    val id: Int = 0,
    val invoiceNo: Int = 0,
    val date: String,
    val supplierId: Int,
    val supplierName: String = "",
    val warehouseId: Int = 1,
    val currencyId: Int = 1,
    val currencyCode: String = "SAR",
    val exchangeRate: Double = 1.0,
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val discountTotal: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val remainingAmount: Double = 0.0,
    val financialPeriodId: Int? = null,
    val note: String? = null,
    val items: List<InvoiceItemDto> = emptyList(),
    val branchId: Int? = null
)

@JsonClass(generateAdapter = true)
data class PurchaseReturnDto(
    val id: Int = 0,
    val invoiceNo: Int = 0,
    val date: String,
    val purchaseId: Int,
    val referenceInvoiceNo: Int = 0,
    val supplierId: Int,
    val supplierName: String = "",
    val warehouseId: Int = 1,
    val currencyId: Int = 1,
    val currencyCode: String = "SAR",
    val exchangeRate: Double = 1.0,
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val financialPeriodId: Int? = null,
    val note: String? = null,
    val items: List<InvoiceItemDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class InventoryAdjustmentItemDto(
    val id: Int = 0,
    val productId: Int,
    val productName: String = "",
    val unitName: String = "حبة",
    val factor: Double = 1.0,
    val systemQty: Double = 0.0,
    val actualQty: Double = 0.0,
    val quantityDifference: Double = 0.0,
    val unitCost: Double = 0.0,
    val totalCost: Double = 0.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val expiryDate: String? = null,
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class InventoryAdjustmentDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val warehouseId: Int,
    val warehouseName: String = "",
    val status: String = "draft", // draft | posted | reversed
    val adjustmentType: String = "MANUAL", // MANUAL | PHYSICAL_COUNT
    val countSessionId: Int? = null,
    val journalEntryId: Int? = null,
    val reversalOfId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val reversedAt: String? = null,
    val note: String? = null,
    val items: List<InventoryAdjustmentItemDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class StockMovementDto(
    val id: Int,
    val productId: Int,
    val productName: String,
    val warehouseId: Int = 1,
    val warehouseName: String,
    val date: String,
    val movementType: String,
    val referenceType: String,
    val referenceId: Int,
    val quantityBaseIn: Double,
    val quantityBaseOut: Double,
    val beforeQtyBase: Double,
    val afterQtyBase: Double,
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

@JsonClass(generateAdapter = true)
data class InventoryPolicyDto(
    val id: Int = 1,
    val allowNegativeStock: Boolean = false,
    val costingMethod: String = "WAC",
    val expiryWarningDays: Int = 30,
    val blockExpiredIssue: Boolean = true,
    val allocationPolicy: String = "FEFO",
    val enforceBatchOnTracked: Boolean = true,
    val updatedBy: String? = null,
    val updatedAt: String? = null
)

@JsonClass(generateAdapter = true)
data class WarehouseStockItemDto(
    val productId: Int,
    val productNo: Int = 0,
    val productName: String,
    val barcode: String? = null,
    val quantity: Double = 0.0,
    val avgCostBase: Double = 0.0,
    val totalValue: Double = 0.0,
    val minStockLevel: Double = 5.0,
    val trackBatch: Boolean = false,
    val trackExpiry: Boolean = false
)

@JsonClass(generateAdapter = true)
data class WarehouseDetailsDto(
    val warehouse: WarehouseDto,
    val stockItems: List<WarehouseStockItemDto> = emptyList(),
    val recentMovements: List<StockMovementDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class WarehouseTransferItemDto(
    val id: Int = 0,
    val productId: Int,
    val productName: String = "",
    val unitName: String = "حبة",
    val factor: Double = 1.0,
    val quantity: Double = 1.0,
    val baseQuantity: Double = 1.0,
    val unitCostBase: Double = 0.0,
    val totalCost: Double = 0.0,
    val batchId: Int? = null,
    val batchNo: String? = null,
    val expiryDate: String? = null,
    val note: String? = null
)

@JsonClass(generateAdapter = true)
data class WarehouseTransferDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val fromWarehouseId: Int,
    val fromWarehouseName: String = "",
    val toWarehouseId: Int,
    val toWarehouseName: String = "",
    val branchId: Int? = 1,
    val status: String = "draft", // draft | posted | reversed
    val note: String? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val reversedAt: String? = null,
    val reversalOfId: Int? = null,
    val totalCost: Double = 0.0,
    val items: List<WarehouseTransferItemDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ProductBatchDto(
    val id: Int = 0,
    val productId: Int,
    val productName: String = "",
    val warehouseId: Int,
    val warehouseName: String = "",
    val batchNo: String,
    val manufacturingDate: String? = null,
    val expiryDate: String? = null,
    val receivedQtyBase: Double = 0.0,
    val remainingQtyBase: Double = 0.0,
    val unitCostBase: Double = 0.0,
    val sourceType: String = "MANUAL",
    val sourceId: Int? = null,
    val status: String = "ACTIVE", // ACTIVE | DEPLETED | EXPIRED | BLOCKED
    val expiryAlertLevel: String = "VALID", // VALID | EXPIRING_SOON | EXPIRED | NONE
    val daysToExpiry: Int? = null,
    val createdAt: String = ""
)

@JsonClass(generateAdapter = true)
data class ExpiryAlertsSummaryDto(
    val warningDays: Int = 30,
    val expiredCount: Int = 0,
    val expiringSoonCount: Int = 0,
    val expiredBatches: List<ProductBatchDto> = emptyList(),
    val expiringSoonBatches: List<ProductBatchDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class StockCountItemDto(
    val id: Int = 0,
    val productId: Int,
    val productName: String = "",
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

@JsonClass(generateAdapter = true)
data class StockCountSessionDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val warehouseId: Int,
    val warehouseName: String = "",
    val branchId: Int? = 1,
    val status: String = "draft", // draft | in_progress | posted | cancelled
    val snapshotAt: String = "",
    val lastMovementIdAtSnapshot: Int = 0,
    val adjustmentId: Int? = null,
    val note: String? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val hasPostSnapshotMovements: Boolean = false,
    val postSnapshotMovementCount: Int = 0,
    val items: List<StockCountItemDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class StockCountScanRequest(
    val barcode: String,
    val incrementBy: Double = 1.0,
    val setExactQty: Double? = null
)

@JsonClass(generateAdapter = true)
data class InventoryValuationRowDto(
    val productId: Int,
    val productNo: Int = 0,
    val productName: String,
    val warehouseId: Int,
    val warehouseName: String,
    val quantityBase: Double = 0.0,
    val avgCostBase: Double = 0.0,
    val totalValue: Double = 0.0,
    val movementNetQty: Double = 0.0,
    val qtyDiscrepancy: Double = 0.0,
    val isNegative: Boolean = false,
    val isZeroCostWithQty: Boolean = false
)

@JsonClass(generateAdapter = true)
data class InventoryReconciliationReportDto(
    val costingMethod: String = "WAC",
    val totalPhysicalQuantity: Double = 0.0,
    val totalPhysicalValuation: Double = 0.0,
    val inventoryGlAccountCode: String = "1104",
    val inventoryGlBalance: Double = 0.0,
    val glValuationVariance: Double = 0.0,
    val isGlReconciled: Boolean = true,
    val negativeStockCount: Int = 0,
    val movementDiscrepancyCount: Int = 0,
    val zeroCostIssueCount: Int = 0,
    val expiredActiveBatchCount: Int = 0,
    val rows: List<InventoryValuationRowDto> = emptyList(),
    val alerts: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ProductStockDetailsDto(
    val product: ProductDto,
    val warehouseStocks: List<ProductWarehouseStockDto> = emptyList(),
    val batches: List<ProductBatchDto> = emptyList(),
    val movements: List<StockMovementDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class BarcodeLookupResponseDto(
    val found: Boolean,
    val barcode: String,
    val product: ProductDto? = null
)

@JsonClass(generateAdapter = true)
data class AccountDto(
    val id: Int = 0,
    val code: String,
    val name: String,
    val type: String,
    val normalBalance: String,
    val systemKey: String? = null,
    val parentId: Int? = null,
    val parentName: String? = null,
    val isSystem: Boolean = false,
    val isLeaf: Boolean = true,
    val isActive: Boolean = true,
    val level: Int = 0,
    val debitTotal: Double = 0.0,
    val creditTotal: Double = 0.0,
    val balance: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class AccountSaveRequest(
    val id: Int = 0,
    val code: String,
    val name: String,
    val type: String,
    val normalBalance: String,
    val parentId: Int? = null,
    val isLeaf: Boolean = true,
    val isActive: Boolean = true
)

@JsonClass(generateAdapter = true)
data class AccountLedgerLineDto(
    val lineId: Int,
    val journalEntryId: Int,
    val entryNo: Int,
    val date: String,
    val description: String,
    val sourceType: String,
    val status: String,
    val debit: Double,
    val credit: Double,
    val runningBalance: Double,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val foreignDebit: Double = 0.0,
    val foreignCredit: Double = 0.0,
    val note: String? = null
)

@JsonClass(generateAdapter = true)
data class AccountLedgerDto(
    val account: AccountDto,
    val openingBalance: Double,
    val totalDebit: Double,
    val totalCredit: Double,
    val closingBalance: Double,
    val lines: List<AccountLedgerLineDto>
)

@JsonClass(generateAdapter = true)
data class JournalLineDto(
    val id: Int = 0,
    val accountId: Int,
    val accountCode: String = "",
    val accountName: String = "",
    val debit: Double = 0.0,
    val credit: Double = 0.0,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val foreignDebit: Double = 0.0,
    val foreignCredit: Double = 0.0,
    val customerId: Int? = null,
    val supplierId: Int? = null,
    val invoiceNo: Int? = null,
    val note: String? = null
)

@JsonClass(generateAdapter = true)
data class JournalEntryDto(
    val id: Int = 0,
    val entryNo: Int = 0,
    val date: String,
    val description: String,
    val referenceNo: String? = null,
    val sourceType: String = "MANUAL",
    val sourceId: Int = 0,
    val status: String = "draft",
    val financialPeriodId: Int? = null,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val createdBy: String? = null,
    val branchId: Int? = null,
    val reversalOfId: Int? = null,
    val reversedById: Int? = null,
    val postedAt: String? = null,
    val totalDebit: Double = 0.0,
    val totalCredit: Double = 0.0,
    val lines: List<JournalLineDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class JournalEntrySaveRequest(
    val id: Int = 0,
    val date: String,
    val description: String,
    val referenceNo: String? = null,
    val currencyId: Int = 1,
    val exchangeRate: Double = 1.0,
    val branchId: Int? = null,
    val lines: List<JournalLineDto>
)

@JsonClass(generateAdapter = true)
data class ReversalRequest(
    val date: String? = null,
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class VoucherAllocationDto(
    val invoiceId: Int,
    val invoiceNo: Int = 0,
    val invoiceDate: String = "",
    val invoiceNetAmount: Double = 0.0,
    val invoicePaidAmount: Double = 0.0,
    val invoiceRemainingAmount: Double = 0.0,
    val allocatedAmount: Double = 0.0,
    val allocatedBaseAmount: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class ReceiptVoucherDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val customerId: Int,
    val customerName: String = "",
    val cashAccountId: Int,
    val cashAccountName: String = "",
    val paymentMethod: String = "cash",
    val currencyId: Int = 1,
    val currencyCode: String = "SAR",
    val exchangeRate: Double = 1.0,
    val amount: Double = 0.0,
    val baseAmount: Double = 0.0,
    val isAdvance: Boolean = false,
    val referenceNo: String? = null,
    val note: String? = null,
    val status: String = "draft",
    val branchId: Int? = 1,
    val financialPeriodId: Int? = null,
    val journalEntryId: Int? = null,
    val reversalJournalEntryId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val allocations: List<VoucherAllocationDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class PaymentVoucherDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val voucherType: String = "SUPPLIER", // SUPPLIER | EXPENSE | OTHER
    val supplierId: Int? = null,
    val supplierName: String = "",
    val payeeName: String? = null,
    val cashAccountId: Int,
    val cashAccountName: String = "",
    val targetAccountId: Int? = null,
    val targetAccountName: String = "",
    val expenseId: Int? = null,
    val paymentMethod: String = "cash",
    val currencyId: Int = 1,
    val currencyCode: String = "SAR",
    val exchangeRate: Double = 1.0,
    val amount: Double = 0.0,
    val baseAmount: Double = 0.0,
    val isAdvance: Boolean = false,
    val referenceNo: String? = null,
    val note: String? = null,
    val status: String = "draft",
    val branchId: Int? = 1,
    val financialPeriodId: Int? = null,
    val journalEntryId: Int? = null,
    val reversalJournalEntryId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val allocations: List<VoucherAllocationDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ExpenseDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val expenseAccountId: Int,
    val expenseAccountName: String = "",
    val categoryName: String = "",
    val payeeName: String? = null,
    val paymentMode: String = "PAID", // PAID | UNPAID
    val cashAccountId: Int? = null,
    val cashAccountName: String = "",
    val currencyId: Int = 1,
    val currencyCode: String = "SAR",
    val exchangeRate: Double = 1.0,
    val amount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val baseNetAmount: Double = 0.0,
    val referenceNo: String? = null,
    val note: String? = null,
    val status: String = "draft",
    val branchId: Int? = 1,
    val financialPeriodId: Int? = null,
    val journalEntryId: Int? = null,
    val reversalJournalEntryId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null
)

@JsonClass(generateAdapter = true)
data class OpeningBalanceLineDto(
    val id: Int = 0,
    val targetType: String = "ACCOUNT", // ACCOUNT | CUSTOMER | SUPPLIER | CASH_BANK
    val accountId: Int,
    val accountCode: String = "",
    val accountName: String = "",
    val customerId: Int? = null,
    val customerName: String? = null,
    val supplierId: Int? = null,
    val supplierName: String? = null,
    val currencyId: Int = 1,
    val currencyCode: String = "SAR",
    val exchangeRate: Double = 1.0,
    val debitForeign: Double = 0.0,
    val creditForeign: Double = 0.0,
    val debitBase: Double = 0.0,
    val creditBase: Double = 0.0,
    val note: String? = null
)

@JsonClass(generateAdapter = true)
data class OpeningBalanceBatchDto(
    val id: Int = 0,
    val no: Int = 0,
    val effectiveDate: String,
    val fiscalYearId: Int? = null,
    val financialPeriodId: Int? = null,
    val autoOffsetEquity: Boolean = true,
    val note: String? = null,
    val status: String = "draft",
    val journalEntryId: Int? = null,
    val reversalJournalEntryId: Int? = null,
    val createdBy: String? = null,
    val postedAt: String? = null,
    val totalDebitBase: Double = 0.0,
    val totalCreditBase: Double = 0.0,
    val lines: List<OpeningBalanceLineDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class FinancialPeriodDto(
    val id: Int = 0,
    val fiscalYearId: Int,
    val periodNumber: Int,
    val name: String,
    val periodType: String = "MONTHLY",
    val startDate: String,
    val endDate: String,
    val status: String = "open",
    val closedAt: String? = null,
    val closedBy: String? = null,
    val reopenedAt: String? = null,
    val reopenedBy: String? = null,
    val reopenReason: String? = null
)

@JsonClass(generateAdapter = true)
data class FiscalYearDto(
    val id: Int = 0,
    val code: String,
    val name: String,
    val startDate: String,
    val endDate: String,
    val status: String = "open",
    val isDefault: Boolean = false,
    val closedAt: String? = null,
    val closedBy: String? = null,
    val closingJournalEntryId: Int? = null,
    val periods: List<FinancialPeriodDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class FiscalYearCreateRequest(
    val code: String,
    val name: String,
    val startDate: String,
    val endDate: String,
    val periodType: String = "MONTHLY", // MONTHLY | QUARTERLY | NONE
    val isDefault: Boolean = false
)

@JsonClass(generateAdapter = true)
data class PeriodClosePreviewDto(
    val periodId: Int,
    val periodName: String,
    val canClose: Boolean,
    val isTrialBalanceBalanced: Boolean,
    val trialBalanceDifference: Double,
    val unbalancedJournalEntryIds: List<Int> = emptyList(),
    val pendingDraftSalesCount: Int = 0,
    val pendingDraftPurchasesCount: Int = 0,
    val pendingDraftJournalsCount: Int = 0,
    val pendingDraftReceiptsCount: Int = 0,
    val pendingDraftPaymentsCount: Int = 0,
    val pendingDraftExpensesCount: Int = 0,
    val pendingDraftOpeningCount: Int = 0,
    val blockingReasons: List<String> = emptyList(),
    val warnings: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ReopenPeriodRequest(
    val reason: String
)

@JsonClass(generateAdapter = true)
data class AgingEntityRowDto(
    val entityId: Int,
    val entityName: String,
    val current0To30: Double = 0.0,
    val days31To60: Double = 0.0,
    val days61To90: Double = 0.0,
    val over90Days: Double = 0.0,
    val totalOutstanding: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class AgingReportDto(
    val type: String, // customer | supplier
    val asOfDate: String,
    val rows: List<AgingEntityRowDto> = emptyList(),
    val total0To30: Double = 0.0,
    val total31To60: Double = 0.0,
    val total61To90: Double = 0.0,
    val totalOver90: Double = 0.0,
    val grandTotal: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class CashBankAccountSummaryDto(
    val accountId: Int,
    val accountCode: String,
    val accountName: String,
    val inflowTotal: Double = 0.0,
    val outflowTotal: Double = 0.0,
    val netBalance: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class CashBankSummaryDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val accounts: List<CashBankAccountSummaryDto> = emptyList(),
    val totalInflow: Double = 0.0,
    val totalOutflow: Double = 0.0,
    val totalNetBalance: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class AuditLogDto(
    val id: Int,
    val tableName: String,
    val action: String,
    val userName: String,
    val summary: String,
    val createdAt: String
)

@JsonClass(generateAdapter = true)
data class FinancialReportDto(
    val trialBalance: List<AccountDto>,
    val totalRevenue: Double,
    val totalExpense: Double,
    val netProfit: Double,
    val totalAssets: Double,
    val totalLiabilities: Double,
    val totalEquity: Double
)

@JsonClass(generateAdapter = true)
data class ImportCustomersRequest(val rows: List<CustomerDto>)

@JsonClass(generateAdapter = true)
data class ImportSuppliersRequest(val rows: List<SupplierDto>)

@JsonClass(generateAdapter = true)
data class ImportProductsRequest(val rows: List<ProductDto>)

@JsonClass(generateAdapter = true)
data class ImportResponse(val importedCount: Int, val message: String)

@JsonClass(generateAdapter = true)
data class ApiStatusResponse(val ok: Boolean, val message: String = "")

@JsonClass(generateAdapter = true)
data class NextNumbersDto(
    val branch: Int = 1,
    val warehouse: Int = 1,
    val category: Int = 1,
    val unit: Int = 1,
    val currency: Int = 1,
    val user: Int = 1,
    val customer: Int = 1,
    val supplier: Int = 1,
    val product: Int = 1001,
    val salesInvoice: Int = 101,
    val salesReturn: Int = 101,
    val purchaseInvoice: Int = 101,
    val purchaseReturn: Int = 101,
    val adjustment: Int = 101,
    val journalEntry: Int = 1,
    val receiptVoucher: Int = 1,
    val paymentVoucher: Int = 1,
    val expense: Int = 1,
    val openingBatch: Int = 1,
    val warehouseTransfer: Int = 1,
    val stockCount: Int = 1
)
