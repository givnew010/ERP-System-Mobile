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
    val name: String,
    val address: String? = null,
    val phone: String? = null,
    val branchId: Int? = null,
    val branchName: String? = null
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
    val isStopped: Boolean = false,
    val expiryDate: String? = null,
    val notes: String? = null,
    val units: List<ProductUnitDto> = emptyList()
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
    val discount: Double = 0.0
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
    val totalAmount: Double = 0.0,
    val discountTotal: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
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
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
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
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val discountTotal: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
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
    val paymentType: String = "cash",
    val status: String = "draft",
    val totalAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val netAmount: Double = 0.0,
    val note: String? = null,
    val items: List<InvoiceItemDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class InventoryAdjustmentItemDto(
    val id: Int = 0,
    val productId: Int,
    val productName: String = "",
    val systemQty: Double = 0.0,
    val actualQty: Double = 0.0,
    val quantityDifference: Double = 0.0,
    val unitCost: Double = 0.0,
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class InventoryAdjustmentDto(
    val id: Int = 0,
    val no: Int = 0,
    val date: String,
    val warehouseId: Int,
    val warehouseName: String = "",
    val status: String = "draft",
    val note: String? = null,
    val items: List<InventoryAdjustmentItemDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class StockMovementDto(
    val id: Int,
    val productId: Int,
    val productName: String,
    val warehouseName: String,
    val date: String,
    val movementType: String,
    val referenceType: String,
    val referenceId: Int,
    val quantityBaseIn: Double,
    val quantityBaseOut: Double,
    val beforeQtyBase: Double,
    val afterQtyBase: Double,
    val note: String? = null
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
    val isSystem: Boolean = false,
    val isLeaf: Boolean = true,
    val debitTotal: Double = 0.0,
    val creditTotal: Double = 0.0,
    val balance: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class JournalLineDto(
    val id: Int = 0,
    val accountId: Int,
    val accountCode: String,
    val accountName: String,
    val debit: Double,
    val credit: Double,
    val invoiceNo: Int? = null,
    val note: String? = null
)

@JsonClass(generateAdapter = true)
data class JournalEntryDto(
    val id: Int,
    val date: String,
    val description: String,
    val sourceType: String,
    val sourceId: Int,
    val status: String,
    val lines: List<JournalLineDto>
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
    val adjustment: Int = 101
)
