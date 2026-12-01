package com.example.data.network

import retrofit2.http.*

interface AccountingApiService {
    @POST("auth/login")
    suspend fun login(@Body req: LoginRequest): LoginResponse

    @POST("auth/logout")
    suspend fun logout(): ApiStatusResponse

    @GET("auth/me")
    suspend fun getMe(): UserDto

    @GET("dashboard/summary")
    suspend fun getDashboardSummary(): DashboardSummaryDto

    @GET("branches")
    suspend fun getBranches(): List<BranchDto>
    @POST("branches")
    suspend fun createBranch(@Body dto: BranchDto): BranchDto
    @PUT("branches/{id}")
    suspend fun updateBranch(@Path("id") id: Int, @Body dto: BranchDto): BranchDto
    @DELETE("branches/{id}")
    suspend fun deleteBranch(@Path("id") id: Int): ApiStatusResponse

    @GET("warehouses")
    suspend fun getWarehouses(): List<WarehouseDto>
    @POST("warehouses")
    suspend fun createWarehouse(@Body dto: WarehouseDto): WarehouseDto
    @PUT("warehouses/{id}")
    suspend fun updateWarehouse(@Path("id") id: Int, @Body dto: WarehouseDto): WarehouseDto
    @DELETE("warehouses/{id}")
    suspend fun deleteWarehouse(@Path("id") id: Int): ApiStatusResponse

    @GET("categories")
    suspend fun getCategories(): List<CategoryDto>
    @POST("categories")
    suspend fun createCategory(@Body dto: CategoryDto): CategoryDto
    @PUT("categories/{id}")
    suspend fun updateCategory(@Path("id") id: Int, @Body dto: CategoryDto): CategoryDto
    @DELETE("categories/{id}")
    suspend fun deleteCategory(@Path("id") id: Int): ApiStatusResponse

    @GET("units")
    suspend fun getUnits(): List<UnitDto>
    @POST("units")
    suspend fun createUnit(@Body dto: UnitDto): UnitDto
    @PUT("units/{id}")
    suspend fun updateUnit(@Path("id") id: Int, @Body dto: UnitDto): UnitDto
    @DELETE("units/{id}")
    suspend fun deleteUnit(@Path("id") id: Int): ApiStatusResponse

    @GET("currencies")
    suspend fun getCurrencies(): List<CurrencyDto>
    @POST("currencies")
    suspend fun createCurrency(@Body dto: CurrencyDto): CurrencyDto
    @PUT("currencies/{id}")
    suspend fun updateCurrency(@Path("id") id: Int, @Body dto: CurrencyDto): CurrencyDto
    @DELETE("currencies/{id}")
    suspend fun deleteCurrency(@Path("id") id: Int): ApiStatusResponse

    @GET("users")
    suspend fun getUsers(): List<UserDto>
    @POST("users")
    suspend fun createUser(@Body req: UserCreateRequest): UserDto
    @PUT("users/{id}")
    suspend fun updateUser(@Path("id") id: Int, @Body req: UserCreateRequest): UserDto
    @DELETE("users/{id}")
    suspend fun deleteUser(@Path("id") id: Int): ApiStatusResponse

    @GET("customers")
    suspend fun getCustomers(): List<CustomerDto>
    @POST("customers")
    suspend fun createCustomer(@Body dto: CustomerDto): CustomerDto
    @POST("customers/import")
    suspend fun importCustomers(@Body req: ImportCustomersRequest): ImportResponse
    @PUT("customers/{id}")
    suspend fun updateCustomer(@Path("id") id: Int, @Body dto: CustomerDto): CustomerDto
    @DELETE("customers/{id}")
    suspend fun deleteCustomer(@Path("id") id: Int): ApiStatusResponse
    @GET("customers/{id}/statement")
    suspend fun getCustomerStatement(@Path("id") id: Int): List<JournalLineDto>

    @GET("suppliers")
    suspend fun getSuppliers(): List<SupplierDto>
    @POST("suppliers")
    suspend fun createSupplier(@Body dto: SupplierDto): SupplierDto
    @POST("suppliers/import")
    suspend fun importSuppliers(@Body req: ImportSuppliersRequest): ImportResponse
    @PUT("suppliers/{id}")
    suspend fun updateSupplier(@Path("id") id: Int, @Body dto: SupplierDto): SupplierDto
    @DELETE("suppliers/{id}")
    suspend fun deleteSupplier(@Path("id") id: Int): ApiStatusResponse
    @GET("suppliers/{id}/statement")
    suspend fun getSupplierStatement(@Path("id") id: Int): List<JournalLineDto>

    @GET("products")
    suspend fun getProducts(): List<ProductDto>
    @POST("products")
    suspend fun createProduct(@Body dto: ProductDto): ProductDto
    @POST("products/import")
    suspend fun importProducts(@Body req: ImportProductsRequest): ImportResponse
    @PUT("products/{id}")
    suspend fun updateProduct(@Path("id") id: Int, @Body dto: ProductDto): ProductDto
    @DELETE("products/{id}")
    suspend fun deleteProduct(@Path("id") id: Int): ApiStatusResponse

    @GET("sales-invoices")
    suspend fun getSalesInvoices(): List<SalesInvoiceDto>
    @POST("sales-invoices")
    suspend fun createSalesInvoice(@Body dto: SalesInvoiceDto): SalesInvoiceDto
    @PUT("sales-invoices/{id}")
    suspend fun updateSalesInvoice(@Path("id") id: Int, @Body dto: SalesInvoiceDto): SalesInvoiceDto
    @POST("sales-invoices/{id}/post")
    suspend fun postSalesInvoice(@Path("id") id: Int): SalesInvoiceDto
    @DELETE("sales-invoices/{id}")
    suspend fun deleteSalesInvoice(@Path("id") id: Int): ApiStatusResponse

    @GET("sales-returns")
    suspend fun getSalesReturns(): List<SalesReturnDto>
    @POST("sales-returns")
    suspend fun createSalesReturn(@Body dto: SalesReturnDto): SalesReturnDto
    @POST("sales-returns/{id}/post")
    suspend fun postSalesReturn(@Path("id") id: Int): SalesReturnDto
    @DELETE("sales-returns/{id}")
    suspend fun deleteSalesReturn(@Path("id") id: Int): ApiStatusResponse

    @GET("purchase-invoices")
    suspend fun getPurchaseInvoices(): List<PurchaseInvoiceDto>
    @POST("purchase-invoices")
    suspend fun createPurchaseInvoice(@Body dto: PurchaseInvoiceDto): PurchaseInvoiceDto
    @PUT("purchase-invoices/{id}")
    suspend fun updatePurchaseInvoice(@Path("id") id: Int, @Body dto: PurchaseInvoiceDto): PurchaseInvoiceDto
    @POST("purchase-invoices/{id}/post")
    suspend fun postPurchaseInvoice(@Path("id") id: Int): PurchaseInvoiceDto
    @DELETE("purchase-invoices/{id}")
    suspend fun deletePurchaseInvoice(@Path("id") id: Int): ApiStatusResponse

    @GET("purchase-returns")
    suspend fun getPurchaseReturns(): List<PurchaseReturnDto>
    @POST("purchase-returns")
    suspend fun createPurchaseReturn(@Body dto: PurchaseReturnDto): PurchaseReturnDto
    @POST("purchase-returns/{id}/post")
    suspend fun postPurchaseReturn(@Path("id") id: Int): PurchaseReturnDto
    @DELETE("purchase-returns/{id}")
    suspend fun deletePurchaseReturn(@Path("id") id: Int): ApiStatusResponse

    @GET("inventory-adjustments")
    suspend fun getInventoryAdjustments(): List<InventoryAdjustmentDto>
    @POST("inventory-adjustments")
    suspend fun createInventoryAdjustment(@Body dto: InventoryAdjustmentDto): InventoryAdjustmentDto

    @GET("stock-movements")
    suspend fun getStockMovements(): List<StockMovementDto>

    @GET("accounts")
    suspend fun getAccounts(): List<AccountDto>
    @GET("journal-entries")
    suspend fun getJournalEntries(): List<JournalEntryDto>
    @GET("reports/financial")
    suspend fun getFinancialReport(): FinancialReportDto
    @GET("audit-logs")
    suspend fun getAuditLogs(): List<AuditLogDto>

    @GET("sequences/next")
    suspend fun getNextNumbers(): NextNumbersDto
}
