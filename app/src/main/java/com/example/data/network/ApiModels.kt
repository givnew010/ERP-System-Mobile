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
data class ChangePasswordRequest(
    val currentPassword: String,
    val newPassword: String
)

@JsonClass(generateAdapter = true)
data class ApiHealthResponse(
    val ok: Boolean = false,
    val status: String = "unknown",
    val service: String = "",
    val version: String = "",
    val database: String = "",
    val timestamp: String = "",
    val message: String = ""
)

data class ConnectionCheckResult(
    val ok: Boolean,
    val message: String,
    val service: String? = null,
    val version: String? = null,
    val database: String? = null,
    val latencyMs: Long = 0L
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
    val lowStockCount: Int,
    // Phase 4 Analytics extensions (all defaulted for backward compatibility)
    val netSales: Double = 0.0,
    val netPurchases: Double = 0.0,
    val grossProfit: Double = 0.0,
    val netProfit: Double = 0.0,
    val totalExpenses: Double = 0.0,
    val customerReceivables: Double = 0.0,
    val supplierPayables: Double = 0.0,
    val bankBalance: Double = 0.0,
    val cashAndBankBalance: Double = 0.0,
    val outputTaxTotal: Double = 0.0,
    val inputTaxTotal: Double = 0.0,
    val netTaxPayable: Double = 0.0,
    val expiredBatchesCount: Int = 0,
    val expiringSoonBatchesCount: Int = 0,
    val dailySalesChart: List<DashboardChartPointDto> = emptyList(),
    val monthlySeries: List<DashboardMonthlyPointDto> = emptyList(),
    val topProducts: List<TopProductAnalyticsDto> = emptyList(),
    val topCustomers: List<TopPartnerAnalyticsDto> = emptyList(),
    val alerts: List<String> = emptyList(),
    val fromDate: String? = null,
    val toDate: String? = null,
    val totalSalesDecimal: String? = null,
    val totalPurchasesDecimal: String? = null,
    val totalSalesReturnsDecimal: String? = null,
    val totalPurchaseReturnsDecimal: String? = null,
    val inventoryValueDecimal: String? = null,
    val cashBalanceDecimal: String? = null,
    val netSalesDecimal: String? = null,
    val netPurchasesDecimal: String? = null,
    val grossProfitDecimal: String? = null,
    val netProfitDecimal: String? = null,
    val totalExpensesDecimal: String? = null,
    val customerReceivablesDecimal: String? = null,
    val supplierPayablesDecimal: String? = null,
    val bankBalanceDecimal: String? = null,
    val cashAndBankBalanceDecimal: String? = null,
    val outputTaxTotalDecimal: String? = null,
    val inputTaxTotalDecimal: String? = null,
    val netTaxPayableDecimal: String? = null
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
    val totalValuation: Double = 0.0,
    val totalQuantityDecimal: String? = null,
    val totalValuationDecimal: String? = null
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
    val isDefault: Boolean = false,
    val exchangeRateDecimal: String? = null,
    val decimal: Int? = null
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
    val costPrice: Double = 0.0,
    val factorDecimal: String? = null,
    val salePriceDecimal: String? = null,
    val purchasePriceDecimal: String? = null,
    val costPriceDecimal: String? = null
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
    val activeBatchesCount: Int = 0,
    val quantityDecimal: String? = null,
    val avgCostBaseDecimal: String? = null,
    val valuationDecimal: String? = null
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
    val earliestExpiryDate: String? = null,
    val taxConfigId: Int? = null,
    val isTaxExempt: Boolean = false,
    val currentQuantityDecimal: String? = null,
    val totalQuantityAllWarehousesDecimal: String? = null,
    val avgCostBaseDecimal: String? = null,
    val minStockLevelDecimal: String? = null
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
    val currentBalance: Double = 0.0,
    val isTaxExempt: Boolean = false,
    val taxExemptionReason: String? = null,
    val openingBalanceDecimal: String? = null,
    val currentBalanceDecimal: String? = null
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
    val currentBalance: Double = 0.0,
    val isTaxExempt: Boolean = false,
    val taxExemptionReason: String? = null,
    val openingBalanceDecimal: String? = null,
    val currentBalanceDecimal: String? = null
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
    val expiryDate: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String? = null,
    val taxRate: Double? = null,
    val taxType: String? = null,
    val isTaxInclusive: Boolean? = null,
    val isTaxExempt: Boolean? = null,
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val factorDecimal: String? = null,
    val quantityDecimal: String? = null,
    val priceDecimal: String? = null,
    val discountDecimal: String? = null,
    val taxRateDecimal: String? = null,
    val taxableAmountDecimal: String? = null,
    val taxAmountDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class SalesInvoiceDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val dueDate: String? = null,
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
    val branchId: Int? = null,
    val taxConfigId: Int? = null,
    val taxCode: String? = null,
    val taxName: String? = null,
    val taxRate: Double? = null,
    val taxType: String? = null,
    val taxCalculationMode: String? = null,
    val isTaxInclusive: Boolean? = null,
    val isTaxExempt: Boolean? = null,
    val taxableAmount: Double = 0.0,
    val exchangeRateDecimal: String? = null,
    val totalAmountDecimal: String? = null,
    val discountTotalDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val baseNetAmountDecimal: String? = null,
    val paidAmountDecimal: String? = null,
    val remainingAmountDecimal: String? = null,
    val creditBalance: Double = 0.0,
    val creditBalanceDecimal: String? = null,
    val taxRateDecimal: String? = null,
    val taxableAmountDecimal: String? = null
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
    val items: List<InvoiceItemDto> = emptyList(),
    val taxConfigId: Int? = null,
    val taxCode: String? = null,
    val taxName: String? = null,
    val taxRate: Double? = null,
    val taxType: String? = null,
    val taxCalculationMode: String? = null,
    val isTaxInclusive: Boolean? = null,
    val isTaxExempt: Boolean? = null,
    val taxableAmount: Double = 0.0,
    val branchId: Int? = null,
    val exchangeRateDecimal: String? = null,
    val totalAmountDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val baseNetAmountDecimal: String? = null,
    val taxRateDecimal: String? = null,
    val taxableAmountDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class PurchaseInvoiceDto(
    val id: Int = 0,
    val invoiceNo: Int = 0,
    val date: String,
    val dueDate: String? = null,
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
    val branchId: Int? = null,
    val taxConfigId: Int? = null,
    val taxCode: String? = null,
    val taxName: String? = null,
    val taxRate: Double? = null,
    val taxType: String? = null,
    val taxCalculationMode: String? = null,
    val isTaxInclusive: Boolean? = null,
    val isTaxExempt: Boolean? = null,
    val taxableAmount: Double = 0.0,
    val exchangeRateDecimal: String? = null,
    val totalAmountDecimal: String? = null,
    val discountTotalDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val baseNetAmountDecimal: String? = null,
    val paidAmountDecimal: String? = null,
    val remainingAmountDecimal: String? = null,
    val creditBalance: Double = 0.0,
    val creditBalanceDecimal: String? = null,
    val taxRateDecimal: String? = null,
    val taxableAmountDecimal: String? = null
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
    val items: List<InvoiceItemDto> = emptyList(),
    val taxConfigId: Int? = null,
    val taxCode: String? = null,
    val taxName: String? = null,
    val taxRate: Double? = null,
    val taxType: String? = null,
    val taxCalculationMode: String? = null,
    val isTaxInclusive: Boolean? = null,
    val isTaxExempt: Boolean? = null,
    val taxableAmount: Double = 0.0,
    val branchId: Int? = null,
    val exchangeRateDecimal: String? = null,
    val totalAmountDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val baseNetAmountDecimal: String? = null,
    val taxRateDecimal: String? = null,
    val taxableAmountDecimal: String? = null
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
    val reason: String? = null,
    val factorDecimal: String? = null,
    val systemQtyDecimal: String? = null,
    val actualQtyDecimal: String? = null,
    val quantityDifferenceDecimal: String? = null,
    val unitCostDecimal: String? = null,
    val totalCostDecimal: String? = null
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
    val note: String? = null,
    val quantityBaseInDecimal: String? = null,
    val quantityBaseOutDecimal: String? = null,
    val beforeQtyBaseDecimal: String? = null,
    val afterQtyBaseDecimal: String? = null,
    val unitCostBaseDecimal: String? = null,
    val totalCostDecimal: String? = null,
    val factorDecimal: String? = null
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
    val trackExpiry: Boolean = false,
    val quantityDecimal: String? = null,
    val avgCostBaseDecimal: String? = null,
    val totalValueDecimal: String? = null,
    val minStockLevelDecimal: String? = null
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
    val note: String? = null,
    val factorDecimal: String? = null,
    val quantityDecimal: String? = null,
    val baseQuantityDecimal: String? = null,
    val unitCostBaseDecimal: String? = null,
    val totalCostDecimal: String? = null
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
    val items: List<WarehouseTransferItemDto> = emptyList(),
    val totalCostDecimal: String? = null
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
    val createdAt: String = "",
    val receivedQtyBaseDecimal: String? = null,
    val remainingQtyBaseDecimal: String? = null,
    val unitCostBaseDecimal: String? = null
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
    val hasMovementConflict: Boolean = false,
    val snapshotQtyBaseDecimal: String? = null,
    val countedQtyBaseDecimal: String? = null,
    val varianceQtyBaseDecimal: String? = null,
    val unitCostBaseDecimal: String? = null,
    val varianceValueDecimal: String? = null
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
    val setExactQty: Double? = null,
    val incrementByDecimal: String? = null,
    val setExactQtyDecimal: String? = null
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
    val isZeroCostWithQty: Boolean = false,
    val quantityBaseDecimal: String? = null,
    val avgCostBaseDecimal: String? = null,
    val totalValueDecimal: String? = null,
    val movementNetQtyDecimal: String? = null,
    val qtyDiscrepancyDecimal: String? = null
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
    val alerts: List<String> = emptyList(),
    val totalPhysicalQuantityDecimal: String? = null,
    val totalPhysicalValuationDecimal: String? = null,
    val inventoryGlBalanceDecimal: String? = null,
    val glValuationVarianceDecimal: String? = null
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
    val balance: Double = 0.0,
    val debitTotalDecimal: String? = null,
    val creditTotalDecimal: String? = null,
    val balanceDecimal: String? = null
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
    val note: String? = null,
    val debitDecimal: String? = null,
    val creditDecimal: String? = null,
    val runningBalanceDecimal: String? = null,
    val exchangeRateDecimal: String? = null,
    val foreignDebitDecimal: String? = null,
    val foreignCreditDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class AccountLedgerDto(
    val account: AccountDto,
    val openingBalance: Double,
    val totalDebit: Double,
    val totalCredit: Double,
    val closingBalance: Double,
    val lines: List<AccountLedgerLineDto>,
    val openingBalanceDecimal: String? = null,
    val totalDebitDecimal: String? = null,
    val totalCreditDecimal: String? = null,
    val closingBalanceDecimal: String? = null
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
    val branchId: Int? = null,
    val note: String? = null,
    val debitDecimal: String? = null,
    val creditDecimal: String? = null,
    val exchangeRateDecimal: String? = null,
    val foreignDebitDecimal: String? = null,
    val foreignCreditDecimal: String? = null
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
    val lines: List<JournalLineDto> = emptyList(),
    val exchangeRateDecimal: String? = null,
    val totalDebitDecimal: String? = null,
    val totalCreditDecimal: String? = null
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
    val lines: List<JournalLineDto>,
    val exchangeRateDecimal: String? = null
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
    val allocatedBaseAmount: Double = 0.0,
    val invoiceNetAmountDecimal: String? = null,
    val invoicePaidAmountDecimal: String? = null,
    val invoiceRemainingAmountDecimal: String? = null,
    val allocatedAmountDecimal: String? = null,
    val allocatedBaseAmountDecimal: String? = null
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
    val allocations: List<VoucherAllocationDto> = emptyList(),
    val exchangeRateDecimal: String? = null,
    val amountDecimal: String? = null,
    val baseAmountDecimal: String? = null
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
    val allocations: List<VoucherAllocationDto> = emptyList(),
    val exchangeRateDecimal: String? = null,
    val amountDecimal: String? = null,
    val baseAmountDecimal: String? = null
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
    val postedAt: String? = null,
    val taxConfigId: Int? = null,
    val taxCode: String? = null,
    val taxName: String? = null,
    val taxRate: Double? = null,
    val taxType: String? = null,
    val taxCalculationMode: String? = null,
    val isTaxInclusive: Boolean? = null,
    val isTaxExempt: Boolean? = null,
    val taxableAmount: Double = 0.0,
    val exchangeRateDecimal: String? = null,
    val amountDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val baseNetAmountDecimal: String? = null,
    val taxRateDecimal: String? = null,
    val taxableAmountDecimal: String? = null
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
    val note: String? = null,
    val exchangeRateDecimal: String? = null,
    val debitForeignDecimal: String? = null,
    val creditForeignDecimal: String? = null,
    val debitBaseDecimal: String? = null,
    val creditBaseDecimal: String? = null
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
    val lines: List<OpeningBalanceLineDto> = emptyList(),
    val totalDebitBaseDecimal: String? = null,
    val totalCreditBaseDecimal: String? = null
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
    val warnings: List<String> = emptyList(),
    val trialBalanceDifferenceDecimal: String? = null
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
    val totalOutstanding: Double = 0.0,
    val current0To30Decimal: String? = null,
    val days31To60Decimal: String? = null,
    val days61To90Decimal: String? = null,
    val over90DaysDecimal: String? = null,
    val totalOutstandingDecimal: String? = null,
    val creditBalance: Double = 0.0,
    val creditBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class AgingReportDto(
    val type: String, // customer | supplier
    val asOfDate: String,
    val branchId: Int? = null,
    val baseCurrencyCode: String? = null,
    val rows: List<AgingEntityRowDto> = emptyList(),
    val total0To30: Double = 0.0,
    val total31To60: Double = 0.0,
    val total61To90: Double = 0.0,
    val totalOver90: Double = 0.0,
    val grandTotal: Double = 0.0,
    val totalCreditBalance: Double = 0.0,
    val total0To30Decimal: String? = null,
    val total31To60Decimal: String? = null,
    val total61To90Decimal: String? = null,
    val totalOver90Decimal: String? = null,
    val grandTotalDecimal: String? = null,
    val totalCreditBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class CashBankAccountSummaryDto(
    val accountId: Int,
    val accountCode: String,
    val accountName: String,
    val inflowTotal: Double = 0.0,
    val outflowTotal: Double = 0.0,
    val netBalance: Double = 0.0,
    val inflowTotalDecimal: String? = null,
    val outflowTotalDecimal: String? = null,
    val netBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class CashBankSummaryDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val branchId: Int? = null,
    val accounts: List<CashBankAccountSummaryDto> = emptyList(),
    val totalInflow: Double = 0.0,
    val totalOutflow: Double = 0.0,
    val totalNetBalance: Double = 0.0,
    val totalInflowDecimal: String? = null,
    val totalOutflowDecimal: String? = null,
    val totalNetBalanceDecimal: String? = null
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
    val totalEquity: Double,
    val totalRevenueDecimal: String? = null,
    val totalExpenseDecimal: String? = null,
    val netProfitDecimal: String? = null,
    val totalAssetsDecimal: String? = null,
    val totalLiabilitiesDecimal: String? = null,
    val totalEquityDecimal: String? = null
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

// ==================== PHASE 4: TAX MANAGEMENT & ADVANCED REPORTING DTOs ====================

@JsonClass(generateAdapter = true)
data class TaxConfigDto(
    val id: Int = 0,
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
    val salesAccountCode: String? = null,
    val salesAccountName: String? = null,
    val purchaseAccountId: Int? = null,
    val purchaseAccountCode: String? = null,
    val purchaseAccountName: String? = null,
    val description: String? = null,
    val usageCount: Int = 0,
    val createdAt: String = "",
    val updatedAt: String? = null,
    val rateDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxConfigSaveRequest(
    val id: Int = 0,
    val code: String,
    val name: String,
    val rate: Double = 0.15,
    val taxType: String = "VAT",
    val calculationMode: String = "EXCLUSIVE",
    val isDefault: Boolean = false,
    val isActive: Boolean = true,
    val effectiveFrom: String? = null,
    val effectiveTo: String? = null,
    val salesAccountId: Int? = null,
    val purchaseAccountId: Int? = null,
    val description: String? = null,
    val rateDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class DashboardChartPointDto(
    val label: String,
    val date: String,
    val value: Double = 0.0,
    val secondaryValue: Double = 0.0,
    val valueDecimal: String? = null,
    val secondaryValueDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class DashboardMonthlyPointDto(
    val month: String,
    val sales: Double = 0.0,
    val purchases: Double = 0.0,
    val expenses: Double = 0.0,
    val netProfit: Double = 0.0,
    val salesDecimal: String? = null,
    val purchasesDecimal: String? = null,
    val expensesDecimal: String? = null,
    val netProfitDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TopProductAnalyticsDto(
    val productId: Int,
    val productNo: Int = 0,
    val productName: String,
    val quantitySold: Double = 0.0,
    val salesTotal: Double = 0.0,
    val quantitySoldDecimal: String? = null,
    val salesTotalDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TopPartnerAnalyticsDto(
    val partnerId: Int,
    val partnerNo: Int = 0,
    val partnerName: String,
    val invoiceCount: Int = 0,
    val netTotal: Double = 0.0,
    val outstandingBalance: Double = 0.0,
    val netTotalDecimal: String? = null,
    val outstandingBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class ReportFilterRequest(
    val fromDate: String? = null,
    val toDate: String? = null,
    val compareFromDate: String? = null,
    val compareToDate: String? = null,
    val periodId: Int? = null,
    val branchId: Int? = null,
    val warehouseId: Int? = null,
    val customerId: Int? = null,
    val supplierId: Int? = null,
    val accountId: Int? = null,
    val productId: Int? = null,
    val paymentMethod: String? = null,
    val status: String? = null,
    val taxConfigId: Int? = null,
    val currencyId: Int? = null,
    val includeZeroBalances: Boolean = false,
    val search: String? = null,
    val sortBy: String? = null,
    val sortDir: String = "DESC",
    val page: Int = 1,
    val pageSize: Int = 50
)

@JsonClass(generateAdapter = true)
data class PeriodComparisonMetricDto(
    val key: String,
    val label: String,
    val currentAmount: Double = 0.0,
    val previousAmount: Double = 0.0,
    val difference: Double = 0.0,
    val percentChange: Double? = null,
    val currentAmountDecimal: String? = null,
    val previousAmountDecimal: String? = null,
    val differenceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TrialBalanceRowDto(
    val accountId: Int,
    val code: String,
    val name: String,
    val type: String,
    val normalBalance: String,
    val openingDebit: Double = 0.0,
    val openingCredit: Double = 0.0,
    val periodDebit: Double = 0.0,
    val periodCredit: Double = 0.0,
    val closingDebit: Double = 0.0,
    val closingCredit: Double = 0.0,
    val openingDebitDecimal: String? = null,
    val openingCreditDecimal: String? = null,
    val periodDebitDecimal: String? = null,
    val periodCreditDecimal: String? = null,
    val closingDebitDecimal: String? = null,
    val closingCreditDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TrialBalanceReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val branchId: Int? = null,
    val accountId: Int? = null,
    val rows: List<TrialBalanceRowDto> = emptyList(),
    val totalOpeningDebit: Double = 0.0,
    val totalOpeningCredit: Double = 0.0,
    val totalPeriodDebit: Double = 0.0,
    val totalPeriodCredit: Double = 0.0,
    val totalClosingDebit: Double = 0.0,
    val totalClosingCredit: Double = 0.0,
    val difference: Double = 0.0,
    val isBalanced: Boolean = true,
    val totalOpeningDebitDecimal: String? = null,
    val totalOpeningCreditDecimal: String? = null,
    val totalPeriodDebitDecimal: String? = null,
    val totalPeriodCreditDecimal: String? = null,
    val totalClosingDebitDecimal: String? = null,
    val totalClosingCreditDecimal: String? = null,
    val differenceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class GeneralLedgerRowDto(
    val lineId: Int,
    val journalEntryId: Int,
    val entryNo: Int,
    val date: String,
    val description: String,
    val referenceNo: String? = null,
    val sourceType: String,
    val sourceId: Int = 0,
    val invoiceNo: Int? = null,
    val branchId: Int? = null,
    val debit: Double = 0.0,
    val credit: Double = 0.0,
    val runningBalance: Double = 0.0,
    val createdBy: String? = null,
    val note: String? = null,
    val debitDecimal: String? = null,
    val creditDecimal: String? = null,
    val runningBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class GeneralLedgerReportDto(
    val account: AccountDto,
    val fromDate: String? = null,
    val toDate: String? = null,
    val openingBalance: Double = 0.0,
    val totalDebit: Double = 0.0,
    val totalCredit: Double = 0.0,
    val closingBalance: Double = 0.0,
    val totalRows: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 50,
    val rows: List<GeneralLedgerRowDto> = emptyList(),
    val openingBalanceDecimal: String? = null,
    val totalDebitDecimal: String? = null,
    val totalCreditDecimal: String? = null,
    val closingBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class StatementLineItemDto(
    val code: String = "",
    val label: String,
    val amount: Double = 0.0,
    val comparisonAmount: Double? = null,
    val difference: Double? = null,
    val percentChange: Double? = null,
    val section: String = "",
    val amountDecimal: String? = null,
    val comparisonAmountDecimal: String? = null,
    val differenceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class ProfitAndLossReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val compareFromDate: String? = null,
    val compareToDate: String? = null,
    val branchId: Int? = null,
    val grossRevenue: Double = 0.0,
    val salesReturns: Double = 0.0,
    val salesDiscounts: Double = 0.0,
    val netSales: Double = 0.0,
    val cogs: Double = 0.0,
    val grossProfit: Double = 0.0,
    val operatingExpenses: Double = 0.0,
    val otherIncome: Double = 0.0,
    val otherExpenses: Double = 0.0,
    val netProfit: Double = 0.0,
    val revenueLines: List<StatementLineItemDto> = emptyList(),
    val cogsLines: List<StatementLineItemDto> = emptyList(),
    val operatingExpenseLines: List<StatementLineItemDto> = emptyList(),
    val otherIncomeLines: List<StatementLineItemDto> = emptyList(),
    val otherExpenseLines: List<StatementLineItemDto> = emptyList(),
    val comparison: List<PeriodComparisonMetricDto> = emptyList(),
    val grossRevenueDecimal: String? = null,
    val salesReturnsDecimal: String? = null,
    val salesDiscountsDecimal: String? = null,
    val netSalesDecimal: String? = null,
    val cogsDecimal: String? = null,
    val grossProfitDecimal: String? = null,
    val operatingExpensesDecimal: String? = null,
    val otherIncomeDecimal: String? = null,
    val otherExpensesDecimal: String? = null,
    val netProfitDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class BalanceSheetReportDto(
    val asOfDate: String,
    val branchId: Int? = null,
    val currentAssets: List<StatementLineItemDto> = emptyList(),
    val nonCurrentAssets: List<StatementLineItemDto> = emptyList(),
    val totalCurrentAssets: Double = 0.0,
    val totalNonCurrentAssets: Double = 0.0,
    val totalAssets: Double = 0.0,
    val currentLiabilities: List<StatementLineItemDto> = emptyList(),
    val nonCurrentLiabilities: List<StatementLineItemDto> = emptyList(),
    val totalCurrentLiabilities: Double = 0.0,
    val totalNonCurrentLiabilities: Double = 0.0,
    val totalLiabilities: Double = 0.0,
    val equityLines: List<StatementLineItemDto> = emptyList(),
    val retainedEarnings: Double = 0.0,
    val unclosedNetProfit: Double = 0.0,
    val totalEquity: Double = 0.0,
    val totalLiabilitiesAndEquity: Double = 0.0,
    val equationDifference: Double = 0.0,
    val isBalanced: Boolean = true,
    val totalCurrentAssetsDecimal: String? = null,
    val totalNonCurrentAssetsDecimal: String? = null,
    val totalAssetsDecimal: String? = null,
    val totalCurrentLiabilitiesDecimal: String? = null,
    val totalNonCurrentLiabilitiesDecimal: String? = null,
    val totalLiabilitiesDecimal: String? = null,
    val retainedEarningsDecimal: String? = null,
    val unclosedNetProfitDecimal: String? = null,
    val totalEquityDecimal: String? = null,
    val totalLiabilitiesAndEquityDecimal: String? = null,
    val equationDifferenceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class CashFlowActivityRowDto(
    val activityType: String, // OPERATING | INVESTING | FINANCING
    val label: String,
    val inflow: Double = 0.0,
    val outflow: Double = 0.0,
    val netCash: Double = 0.0,
    val inflowDecimal: String? = null,
    val outflowDecimal: String? = null,
    val netCashDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class CashFlowReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val branchId: Int? = null,
    val openingCashBalance: Double = 0.0,
    val totalInflows: Double = 0.0,
    val totalOutflows: Double = 0.0,
    val operatingNet: Double = 0.0,
    val investingNet: Double = 0.0,
    val financingNet: Double = 0.0,
    val netCashChange: Double = 0.0,
    val closingCashBalance: Double = 0.0,
    val isReconciled: Boolean = true,
    val accountingNote: String? = null,
    val rows: List<CashFlowActivityRowDto> = emptyList(),
    val openingCashBalanceDecimal: String? = null,
    val totalInflowsDecimal: String? = null,
    val totalOutflowsDecimal: String? = null,
    val operatingNetDecimal: String? = null,
    val investingNetDecimal: String? = null,
    val financingNetDecimal: String? = null,
    val netCashChangeDecimal: String? = null,
    val closingCashBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class GroupSummaryRowDto(
    val key: String,
    val label: String,
    val count: Int = 0,
    val quantity: Double = 0.0,
    val grossAmount: Double = 0.0,
    val discountAmount: Double = 0.0,
    val returnsAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val outstandingAmount: Double = 0.0,
    val quantityDecimal: String? = null,
    val grossAmountDecimal: String? = null,
    val discountAmountDecimal: String? = null,
    val returnsAmountDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val paidAmountDecimal: String? = null,
    val outstandingAmountDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class SalesReportRowDto(
    val id: Int,
    val invoiceNo: Int,
    val date: String,
    val customerId: Int? = null,
    val customerName: String = "",
    val branchId: Int? = null,
    val branchName: String = "",
    val paymentType: String = "cash",
    val status: String = "posted",
    val grossAmount: Double = 0.0,
    val discountTotal: Double = 0.0,
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val returnsAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val outstandingAmount: Double = 0.0,
    val grossAmountDecimal: String? = null,
    val discountTotalDecimal: String? = null,
    val taxableAmountDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val returnsAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val paidAmountDecimal: String? = null,
    val outstandingAmountDecimal: String? = null,
    val creditBalance: Double = 0.0,
    val creditBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class SalesReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val baseCurrencyCode: String? = null,
    val totalInvoices: Int = 0,
    val grossSales: Double = 0.0,
    val totalDiscounts: Double = 0.0,
    val totalReturns: Double = 0.0,
    val totalTax: Double = 0.0,
    val netSales: Double = 0.0,
    val totalPaid: Double = 0.0,
    val outstandingReceivables: Double = 0.0,
    val byDate: List<GroupSummaryRowDto> = emptyList(),
    val byCustomer: List<GroupSummaryRowDto> = emptyList(),
    val byProduct: List<GroupSummaryRowDto> = emptyList(),
    val byBranch: List<GroupSummaryRowDto> = emptyList(),
    val byPaymentMethod: List<GroupSummaryRowDto> = emptyList(),
    val totalRows: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 50,
    val rows: List<SalesReportRowDto> = emptyList(),
    val grossSalesDecimal: String? = null,
    val totalDiscountsDecimal: String? = null,
    val totalReturnsDecimal: String? = null,
    val totalTaxDecimal: String? = null,
    val netSalesDecimal: String? = null,
    val totalPaidDecimal: String? = null,
    val outstandingReceivablesDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class PurchaseReportRowDto(
    val id: Int,
    val invoiceNo: Int,
    val date: String,
    val supplierId: Int,
    val supplierName: String = "",
    val branchId: Int? = null,
    val branchName: String = "",
    val paymentType: String = "cash",
    val status: String = "posted",
    val grossAmount: Double = 0.0,
    val discountTotal: Double = 0.0,
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val returnsAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val outstandingAmount: Double = 0.0,
    val grossAmountDecimal: String? = null,
    val discountTotalDecimal: String? = null,
    val taxableAmountDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val returnsAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val paidAmountDecimal: String? = null,
    val outstandingAmountDecimal: String? = null,
    val creditBalance: Double = 0.0,
    val creditBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class PurchaseReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val baseCurrencyCode: String? = null,
    val totalInvoices: Int = 0,
    val grossPurchases: Double = 0.0,
    val totalDiscounts: Double = 0.0,
    val totalReturns: Double = 0.0,
    val totalTax: Double = 0.0,
    val netPurchases: Double = 0.0,
    val totalPaid: Double = 0.0,
    val outstandingPayables: Double = 0.0,
    val byDate: List<GroupSummaryRowDto> = emptyList(),
    val bySupplier: List<GroupSummaryRowDto> = emptyList(),
    val byProduct: List<GroupSummaryRowDto> = emptyList(),
    val byPaymentMethod: List<GroupSummaryRowDto> = emptyList(),
    val totalRows: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 50,
    val rows: List<PurchaseReportRowDto> = emptyList(),
    val grossPurchasesDecimal: String? = null,
    val totalDiscountsDecimal: String? = null,
    val totalReturnsDecimal: String? = null,
    val totalTaxDecimal: String? = null,
    val netPurchasesDecimal: String? = null,
    val totalPaidDecimal: String? = null,
    val outstandingPayablesDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class PartnerStatementLineDto(
    val date: String,
    val sourceType: String,
    val sourceId: Int = 0,
    val documentNo: Int? = null,
    val referenceNo: String? = null,
    val description: String,
    val debit: Double = 0.0,
    val credit: Double = 0.0,
    val runningBalance: Double = 0.0,
    val debitDecimal: String? = null,
    val creditDecimal: String? = null,
    val runningBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class PartnerStatementReportDto(
    val partnerType: String, // customer | supplier
    val partnerId: Int,
    val partnerNo: Int = 0,
    val partnerName: String,
    val isTaxExempt: Boolean = false,
    val fromDate: String? = null,
    val toDate: String? = null,
    val baseCurrencyCode: String? = null,
    val openingBalance: Double = 0.0,
    val totalInvoices: Double = 0.0,
    val totalReceiptsOrPayments: Double = 0.0,
    val totalReturns: Double = 0.0,
    val totalAdjustments: Double = 0.0,
    val totalDebit: Double = 0.0,
    val totalCredit: Double = 0.0,
    val closingBalance: Double = 0.0,
    val lines: List<PartnerStatementLineDto> = emptyList(),
    val openingBalanceDecimal: String? = null,
    val totalInvoicesDecimal: String? = null,
    val totalReceiptsOrPaymentsDecimal: String? = null,
    val totalReturnsDecimal: String? = null,
    val totalAdjustmentsDecimal: String? = null,
    val totalDebitDecimal: String? = null,
    val totalCreditDecimal: String? = null,
    val closingBalanceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class ExpenseReportRowDto(
    val id: Int,
    val no: Int,
    val date: String,
    val expenseAccountId: Int,
    val expenseAccountName: String = "",
    val categoryName: String = "",
    val payeeName: String? = null,
    val paymentMode: String = "PAID",
    val branchId: Int? = null,
    val status: String = "posted",
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val note: String? = null,
    val taxableAmountDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val netAmountDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class ExpenseReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val compareFromDate: String? = null,
    val compareToDate: String? = null,
    val totalCount: Int = 0,
    val totalAmountBeforeTax: Double = 0.0,
    val totalTax: Double = 0.0,
    val totalExpenses: Double = 0.0,
    val comparisonTotalExpenses: Double? = null,
    val comparisonDifference: Double? = null,
    val comparisonPercentChange: Double? = null,
    val byCategory: List<GroupSummaryRowDto> = emptyList(),
    val byAccount: List<GroupSummaryRowDto> = emptyList(),
    val byDate: List<GroupSummaryRowDto> = emptyList(),
    val byPaymentMode: List<GroupSummaryRowDto> = emptyList(),
    val totalRows: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 50,
    val rows: List<ExpenseReportRowDto> = emptyList(),
    val totalAmountBeforeTaxDecimal: String? = null,
    val totalTaxDecimal: String? = null,
    val totalExpensesDecimal: String? = null,
    val comparisonTotalExpensesDecimal: String? = null,
    val comparisonDifferenceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class LowStockItemDto(
    val productId: Int,
    val productNo: Int = 0,
    val productName: String,
    val warehouseId: Int,
    val warehouseName: String,
    val currentQty: Double = 0.0,
    val minStockLevel: Double = 5.0,
    val deficitQty: Double = 0.0,
    val avgCostBase: Double = 0.0,
    val currentQtyDecimal: String? = null,
    val minStockLevelDecimal: String? = null,
    val deficitQtyDecimal: String? = null,
    val avgCostBaseDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class InventoryReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val warehouseId: Int? = null,
    val totalValuation: Double = 0.0,
    val totalQuantityBase: Double = 0.0,
    val inventoryGlBalance: Double = 0.0,
    val isGlReconciled: Boolean = true,
    val glVariance: Double = 0.0,
    val lowStockCount: Int = 0,
    val expiredBatchesCount: Int = 0,
    val expiringSoonBatchesCount: Int = 0,
    val adjustmentsCount: Int = 0,
    val stockCountsCount: Int = 0,
    val transfersCount: Int = 0,
    val stockBalances: List<InventoryValuationRowDto> = emptyList(),
    val lowStockItems: List<LowStockItemDto> = emptyList(),
    val expiredBatches: List<ProductBatchDto> = emptyList(),
    val expiringSoonBatches: List<ProductBatchDto> = emptyList(),
    val recentMovements: List<StockMovementDto> = emptyList(),
    val adjustments: List<InventoryAdjustmentDto> = emptyList(),
    val countSessions: List<StockCountSessionDto> = emptyList(),
    val transfers: List<WarehouseTransferDto> = emptyList(),
    val totalValuationDecimal: String? = null,
    val totalQuantityBaseDecimal: String? = null,
    val inventoryGlBalanceDecimal: String? = null,
    val glVarianceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxRateBreakdownDto(
    val taxCode: String,
    val taxName: String,
    val taxType: String,
    val taxRate: Double = 0.0,
    val documentCount: Int = 0,
    val salesTaxableAmount: Double = 0.0,
    val outputTaxAmount: Double = 0.0,
    val purchaseTaxableAmount: Double = 0.0,
    val inputTaxAmount: Double = 0.0,
    val netTaxAmount: Double = 0.0,
    val salesTaxableAmountDecimal: String? = null,
    val outputTaxAmountDecimal: String? = null,
    val purchaseTaxableAmountDecimal: String? = null,
    val inputTaxAmountDecimal: String? = null,
    val netTaxAmountDecimal: String? = null,
    val taxRateDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxPeriodBreakdownDto(
    val periodLabel: String,
    val salesTaxable: Double = 0.0,
    val outputTax: Double = 0.0,
    val purchaseTaxable: Double = 0.0,
    val inputTax: Double = 0.0,
    val netTaxPayable: Double = 0.0,
    val salesTaxableDecimal: String? = null,
    val outputTaxDecimal: String? = null,
    val purchaseTaxableDecimal: String? = null,
    val inputTaxDecimal: String? = null,
    val netTaxPayableDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxDocumentLineDto(
    val sourceType: String, // SALES_INVOICE | SALES_RETURN | PURCHASE_INVOICE | PURCHASE_RETURN | EXPENSE
    val sourceId: Int,
    val documentNo: Int,
    val date: String,
    val partnerOrPayee: String = "",
    val taxCode: String = "",
    val taxType: String = "",
    val taxRate: Double = 0.0,
    val isTaxInclusive: Boolean = false,
    val isTaxExempt: Boolean = false,
    val taxableAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val taxDirection: String = "OUTPUT", // OUTPUT | INPUT | EXEMPT | ZERO
    val taxableAmountDecimal: String? = null,
    val taxAmountDecimal: String? = null,
    val netAmountDecimal: String? = null,
    val taxRateDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxAccountBreakdownDto(
    val accountId: Int,
    val accountCode: String = "",
    val accountName: String = "",
    val isOutputSide: Boolean = true,
    val grossTaxAmount: Double = 0.0,
    val returnTaxReduction: Double = 0.0,
    val netSubledgerTax: Double = 0.0,
    val manualAdjustments: Double = 0.0,
    val netAccountTax: Double = 0.0,
    val grossTaxAmountDecimal: String? = null,
    val returnTaxReductionDecimal: String? = null,
    val netSubledgerTaxDecimal: String? = null,
    val manualAdjustmentsDecimal: String? = null,
    val netAccountTaxDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val branchId: Int? = null,
    val salesTaxableAmount: Double = 0.0,
    val salesReturnsTaxableAmount: Double = 0.0,
    val netSalesTaxableAmount: Double = 0.0,
    val taxCollectedGross: Double = 0.0,
    val salesReturnTaxReduction: Double = 0.0,
    val netOutputTax: Double = 0.0,
    val purchaseTaxableAmount: Double = 0.0,
    val purchaseReturnsTaxableAmount: Double = 0.0,
    val expenseTaxableAmount: Double = 0.0,
    val netInputTaxableAmount: Double = 0.0,
    val purchaseInputTaxGross: Double = 0.0,
    val purchaseReturnTaxReduction: Double = 0.0,
    val expenseInputTax: Double = 0.0,
    val netRecoverableInputTax: Double = 0.0,
    val netTaxPayable: Double = 0.0,
    val exemptSalesTotal: Double = 0.0,
    val zeroRatedSalesTotal: Double = 0.0,
    val exemptPurchasesTotal: Double = 0.0,
    val zeroRatedPurchasesTotal: Double = 0.0,
    val manualTaxAdjustments: Double = 0.0,
    val byRate: List<TaxRateBreakdownDto> = emptyList(),
    val byPeriod: List<TaxPeriodBreakdownDto> = emptyList(),
    val byAccount: List<TaxAccountBreakdownDto> = emptyList(),
    val totalRows: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 50,
    val documents: List<TaxDocumentLineDto> = emptyList(),
    val salesTaxableAmountDecimal: String? = null,
    val salesReturnsTaxableAmountDecimal: String? = null,
    val netSalesTaxableAmountDecimal: String? = null,
    val taxCollectedGrossDecimal: String? = null,
    val salesReturnTaxReductionDecimal: String? = null,
    val netOutputTaxDecimal: String? = null,
    val purchaseTaxableAmountDecimal: String? = null,
    val purchaseReturnsTaxableAmountDecimal: String? = null,
    val expenseTaxableAmountDecimal: String? = null,
    val netInputTaxableAmountDecimal: String? = null,
    val purchaseInputTaxGrossDecimal: String? = null,
    val purchaseReturnTaxReductionDecimal: String? = null,
    val expenseInputTaxDecimal: String? = null,
    val netRecoverableInputTaxDecimal: String? = null,
    val netTaxPayableDecimal: String? = null,
    val exemptSalesTotalDecimal: String? = null,
    val zeroRatedSalesTotalDecimal: String? = null,
    val exemptPurchasesTotalDecimal: String? = null,
    val zeroRatedPurchasesTotalDecimal: String? = null,
    val manualTaxAdjustmentsDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxReconciliationAccountCheckDto(
    val accountId: Int,
    val accountCode: String,
    val accountName: String,
    val normalBalance: String,
    val invoiceSnapshotTotal: Double = 0.0,
    val journalTaxLinesTotal: Double = 0.0,
    val glLedgerBalance: Double = 0.0,
    val reportTaxTotal: Double = 0.0,
    val invoiceVsJournalDiff: Double = 0.0,
    val journalVsGlDiff: Double = 0.0,
    val glVsReportDiff: Double = 0.0,
    val isReconciled: Boolean = true,
    val isOutputSide: Boolean = true,
    val glOpeningBalance: Double = 0.0,
    val glClosingBalance: Double = 0.0,
    val manualAdjustmentsTotal: Double = 0.0,
    val glBalanceTableAmount: Double? = null,
    val invoiceSnapshotTotalDecimal: String? = null,
    val journalTaxLinesTotalDecimal: String? = null,
    val glLedgerBalanceDecimal: String? = null,
    val reportTaxTotalDecimal: String? = null,
    val invoiceVsJournalDiffDecimal: String? = null,
    val journalVsGlDiffDecimal: String? = null,
    val glVsReportDiffDecimal: String? = null,
    val glOpeningBalanceDecimal: String? = null,
    val glClosingBalanceDecimal: String? = null,
    val manualAdjustmentsTotalDecimal: String? = null,
    val glBalanceTableAmountDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxReconciliationDiscrepancyDto(
    val severity: String, // ERROR | WARNING
    val sourceType: String,
    val sourceId: Int = 0,
    val documentNo: Int? = null,
    val date: String = "",
    val description: String,
    val expectedAmount: Double = 0.0,
    val recordedAmount: Double = 0.0,
    val difference: Double = 0.0,
    val expectedAmountDecimal: String? = null,
    val recordedAmountDecimal: String? = null,
    val differenceDecimal: String? = null
)

@JsonClass(generateAdapter = true)
data class TaxReconciliationReportDto(
    val fromDate: String? = null,
    val toDate: String? = null,
    val branchId: Int? = null,
    val outputTaxSnapshotTotal: Double = 0.0,
    val outputTaxJournalTotal: Double = 0.0,
    val outputTaxGlBalance: Double = 0.0,
    val outputTaxReportTotal: Double = 0.0,
    val inputTaxSnapshotTotal: Double = 0.0,
    val inputTaxJournalTotal: Double = 0.0,
    val inputTaxGlBalance: Double = 0.0,
    val inputTaxReportTotal: Double = 0.0,
    val netSnapshotPayable: Double = 0.0,
    val netJournalPayable: Double = 0.0,
    val netGlPayable: Double = 0.0,
    val netReportPayable: Double = 0.0,
    val isFullyReconciled: Boolean = true,
    val accountChecks: List<TaxReconciliationAccountCheckDto> = emptyList(),
    val discrepancies: List<TaxReconciliationDiscrepancyDto> = emptyList(),
    val manualTaxAdjustments: Double = 0.0,
    val glOpeningNetPayable: Double = 0.0,
    val glClosingNetPayable: Double = 0.0,
    val outputTaxSnapshotTotalDecimal: String? = null,
    val outputTaxJournalTotalDecimal: String? = null,
    val outputTaxGlBalanceDecimal: String? = null,
    val outputTaxReportTotalDecimal: String? = null,
    val inputTaxSnapshotTotalDecimal: String? = null,
    val inputTaxJournalTotalDecimal: String? = null,
    val inputTaxGlBalanceDecimal: String? = null,
    val inputTaxReportTotalDecimal: String? = null,
    val netSnapshotPayableDecimal: String? = null,
    val netJournalPayableDecimal: String? = null,
    val netGlPayableDecimal: String? = null,
    val netReportPayableDecimal: String? = null,
    val manualTaxAdjustmentsDecimal: String? = null,
    val glOpeningNetPayableDecimal: String? = null,
    val glClosingNetPayableDecimal: String? = null,
    val glBalanceCheckSupported: Boolean = false,
    val glBalanceCheckApplied: Boolean = false,
    val glBalanceCheckStatus: String = "UNSUPPORTED_LOCAL_MODE",
    val glBalanceSkippedReason: String? = null,
    val hasBranchResolutionIssues: Boolean = false,
    val unresolvableBranchCount: Int = 0,
    val branchConflictCount: Int = 0,
    val brokenReversalCount: Int = 0,
    val unresolvableTaxTotal: Double = 0.0,
    val unresolvableTaxTotalDecimal: String? = null,
    val branchConflictTaxTotal: Double = 0.0,
    val branchConflictTaxTotalDecimal: String? = null,
    val brokenReversalTaxTotal: Double = 0.0,
    val brokenReversalTaxTotalDecimal: String? = null
)
