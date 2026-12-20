package com.example.data.network

import retrofit2.http.*

interface AccountingApiService {
    @GET("health")
    suspend fun checkHealth(): ApiHealthResponse

    @POST("auth/login")
    suspend fun login(@Body req: LoginRequest): LoginResponse

    @POST("auth/logout")
    suspend fun logout(): ApiStatusResponse

    @POST("auth/refresh")
    suspend fun refreshSession(): LoginResponse

    @POST("auth/change-password")
    suspend fun changePassword(@Body req: ChangePasswordRequest): LoginResponse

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
    @GET("warehouses/{id}/details")
    suspend fun getWarehouseDetails(@Path("id") id: Int): WarehouseDetailsDto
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
    @GET("products/barcode/{code}")
    suspend fun lookupProductByBarcode(@Path("code", encoded = false) code: String): BarcodeLookupResponseDto
    @GET("products/{id}/stock-details")
    suspend fun getProductStockDetails(@Path("id") id: Int): ProductStockDetailsDto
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

    // Phase 3 Inventory Policy, Transfers, Batches, Controlled Adjustments, Stock Counts & Valuation
    @GET("inventory/policy")
    suspend fun getInventoryPolicy(): InventoryPolicyDto
    @PUT("inventory/policy")
    suspend fun updateInventoryPolicy(@Body dto: InventoryPolicyDto): InventoryPolicyDto

    @GET("warehouse-transfers")
    suspend fun getWarehouseTransfers(): List<WarehouseTransferDto>
    @POST("warehouse-transfers")
    suspend fun createWarehouseTransfer(@Body dto: WarehouseTransferDto): WarehouseTransferDto
    @PUT("warehouse-transfers/{id}")
    suspend fun updateWarehouseTransfer(@Path("id") id: Int, @Body dto: WarehouseTransferDto): WarehouseTransferDto
    @POST("warehouse-transfers/{id}/post")
    suspend fun postWarehouseTransfer(@Path("id") id: Int): WarehouseTransferDto
    @POST("warehouse-transfers/{id}/reverse")
    suspend fun reverseWarehouseTransfer(@Path("id") id: Int): WarehouseTransferDto
    @DELETE("warehouse-transfers/{id}")
    suspend fun deleteWarehouseTransfer(@Path("id") id: Int): ApiStatusResponse

    @GET("batches")
    suspend fun getBatches(
        @Query("productId") productId: Int? = null,
        @Query("warehouseId") warehouseId: Int? = null,
        @Query("status") status: String? = null
    ): List<ProductBatchDto>
    @GET("batches/alerts")
    suspend fun getExpiryAlerts(): ExpiryAlertsSummaryDto
    @POST("batches")
    suspend fun saveBatchMetadata(@Body dto: ProductBatchDto): ProductBatchDto

    @GET("inventory-adjustments")
    suspend fun getInventoryAdjustments(): List<InventoryAdjustmentDto>
    @POST("inventory-adjustments")
    suspend fun createInventoryAdjustment(
        @Body dto: InventoryAdjustmentDto,
        @Query("post") post: Boolean? = null
    ): InventoryAdjustmentDto
    @PUT("inventory-adjustments/{id}")
    suspend fun updateInventoryAdjustment(@Path("id") id: Int, @Body dto: InventoryAdjustmentDto): InventoryAdjustmentDto
    @POST("inventory-adjustments/{id}/post")
    suspend fun postInventoryAdjustment(@Path("id") id: Int): InventoryAdjustmentDto
    @POST("inventory-adjustments/{id}/reverse")
    suspend fun reverseInventoryAdjustment(@Path("id") id: Int): InventoryAdjustmentDto
    @DELETE("inventory-adjustments/{id}")
    suspend fun deleteInventoryAdjustment(@Path("id") id: Int): ApiStatusResponse

    @GET("stock-counts")
    suspend fun getStockCountSessions(): List<StockCountSessionDto>
    @POST("stock-counts")
    suspend fun createStockCountSession(@Body dto: StockCountSessionDto): StockCountSessionDto
    @PUT("stock-counts/{id}/items")
    suspend fun updateStockCountItems(@Path("id") id: Int, @Body dto: StockCountSessionDto): StockCountSessionDto
    @POST("stock-counts/{id}/scan")
    suspend fun scanBarcodeInCountSession(@Path("id") id: Int, @Body req: StockCountScanRequest): StockCountSessionDto
    @POST("stock-counts/{id}/refresh-snapshot")
    suspend fun refreshStockCountSnapshot(@Path("id") id: Int): StockCountSessionDto
    @POST("stock-counts/{id}/post")
    suspend fun postStockCountSession(
        @Path("id") id: Int,
        @Query("allowConflicts") allowConflicts: Boolean? = null
    ): StockCountSessionDto
    @POST("stock-counts/{id}/cancel")
    suspend fun cancelStockCountSession(@Path("id") id: Int): StockCountSessionDto

    @GET("inventory/reconciliation")
    suspend fun getInventoryReconciliation(): InventoryReconciliationReportDto

    @GET("stock-movements")
    suspend fun getStockMovements(
        @Query("productId") productId: Int? = null,
        @Query("warehouseId") warehouseId: Int? = null,
        @Query("movementType") movementType: String? = null,
        @Query("from") from: String? = null,
        @Query("to") to: String? = null
    ): List<StockMovementDto>

    @GET("accounts")
    suspend fun getAccounts(): List<AccountDto>
    @POST("accounts")
    suspend fun createAccount(@Body req: AccountSaveRequest): AccountDto
    @PUT("accounts/{id}")
    suspend fun updateAccount(@Path("id") id: Int, @Body req: AccountSaveRequest): AccountDto
    @POST("accounts/{id}/toggle-active")
    suspend fun toggleAccountActive(@Path("id") id: Int): AccountDto
    @DELETE("accounts/{id}")
    suspend fun deleteAccount(@Path("id") id: Int): ApiStatusResponse
    @GET("accounts/{id}/ledger")
    suspend fun getAccountLedger(
        @Path("id") id: Int,
        @Query("from") fromDate: String? = null,
        @Query("to") toDate: String? = null
    ): AccountLedgerDto

    @GET("journal-entries")
    suspend fun getJournalEntries(): List<JournalEntryDto>
    @POST("journal-entries")
    suspend fun createJournalEntry(@Body req: JournalEntrySaveRequest): JournalEntryDto
    @PUT("journal-entries/{id}")
    suspend fun updateJournalEntry(@Path("id") id: Int, @Body req: JournalEntrySaveRequest): JournalEntryDto
    @DELETE("journal-entries/{id}")
    suspend fun deleteJournalEntry(@Path("id") id: Int): ApiStatusResponse
    @POST("journal-entries/{id}/post")
    suspend fun postJournalEntry(@Path("id") id: Int): JournalEntryDto
    @POST("journal-entries/{id}/reverse")
    suspend fun reverseJournalEntry(@Path("id") id: Int, @Body req: ReversalRequest = ReversalRequest()): JournalEntryDto

    // Receipt Vouchers
    @GET("receipt-vouchers")
    suspend fun getReceiptVouchers(): List<ReceiptVoucherDto>
    @POST("receipt-vouchers")
    suspend fun createReceiptVoucher(@Body dto: ReceiptVoucherDto): ReceiptVoucherDto
    @PUT("receipt-vouchers/{id}")
    suspend fun updateReceiptVoucher(@Path("id") id: Int, @Body dto: ReceiptVoucherDto): ReceiptVoucherDto
    @DELETE("receipt-vouchers/{id}")
    suspend fun deleteReceiptVoucher(@Path("id") id: Int): ApiStatusResponse
    @POST("receipt-vouchers/{id}/post")
    suspend fun postReceiptVoucher(@Path("id") id: Int): ReceiptVoucherDto
    @POST("receipt-vouchers/{id}/reverse")
    suspend fun reverseReceiptVoucher(@Path("id") id: Int, @Body req: ReversalRequest = ReversalRequest()): ReceiptVoucherDto

    // Payment Vouchers
    @GET("payment-vouchers")
    suspend fun getPaymentVouchers(): List<PaymentVoucherDto>
    @POST("payment-vouchers")
    suspend fun createPaymentVoucher(@Body dto: PaymentVoucherDto): PaymentVoucherDto
    @PUT("payment-vouchers/{id}")
    suspend fun updatePaymentVoucher(@Path("id") id: Int, @Body dto: PaymentVoucherDto): PaymentVoucherDto
    @DELETE("payment-vouchers/{id}")
    suspend fun deletePaymentVoucher(@Path("id") id: Int): ApiStatusResponse
    @POST("payment-vouchers/{id}/post")
    suspend fun postPaymentVoucher(@Path("id") id: Int): PaymentVoucherDto
    @POST("payment-vouchers/{id}/reverse")
    suspend fun reversePaymentVoucher(@Path("id") id: Int, @Body req: ReversalRequest = ReversalRequest()): PaymentVoucherDto

    // Expenses
    @GET("expenses")
    suspend fun getExpenses(): List<ExpenseDto>
    @POST("expenses")
    suspend fun createExpense(@Body dto: ExpenseDto): ExpenseDto
    @PUT("expenses/{id}")
    suspend fun updateExpense(@Path("id") id: Int, @Body dto: ExpenseDto): ExpenseDto
    @DELETE("expenses/{id}")
    suspend fun deleteExpense(@Path("id") id: Int): ApiStatusResponse
    @POST("expenses/{id}/post")
    suspend fun postExpense(@Path("id") id: Int): ExpenseDto
    @POST("expenses/{id}/reverse")
    suspend fun reverseExpense(@Path("id") id: Int, @Body req: ReversalRequest = ReversalRequest()): ExpenseDto

    // Opening Balances
    @GET("opening-balances")
    suspend fun getOpeningBalances(): List<OpeningBalanceBatchDto>
    @POST("opening-balances")
    suspend fun createOpeningBalance(@Body dto: OpeningBalanceBatchDto): OpeningBalanceBatchDto
    @PUT("opening-balances/{id}")
    suspend fun updateOpeningBalance(@Path("id") id: Int, @Body dto: OpeningBalanceBatchDto): OpeningBalanceBatchDto
    @DELETE("opening-balances/{id}")
    suspend fun deleteOpeningBalance(@Path("id") id: Int): ApiStatusResponse
    @POST("opening-balances/{id}/post")
    suspend fun postOpeningBalance(@Path("id") id: Int): OpeningBalanceBatchDto
    @POST("opening-balances/{id}/reverse")
    suspend fun reverseOpeningBalance(@Path("id") id: Int, @Body req: ReversalRequest = ReversalRequest()): OpeningBalanceBatchDto

    // Fiscal Years & Financial Periods
    @GET("fiscal-years")
    suspend fun getFiscalYears(): List<FiscalYearDto>
    @POST("fiscal-years")
    suspend fun createFiscalYear(@Body req: FiscalYearCreateRequest): FiscalYearDto
    @POST("fiscal-years/{id}/close")
    suspend fun closeFiscalYear(@Path("id") id: Int): FiscalYearDto
    @GET("financial-periods/{id}/close-preview")
    suspend fun getPeriodClosePreview(@Path("id") id: Int): PeriodClosePreviewDto
    @POST("financial-periods/{id}/close")
    suspend fun closeFinancialPeriod(@Path("id") id: Int): FinancialPeriodDto
    @POST("financial-periods/{id}/reopen")
    suspend fun reopenFinancialPeriod(@Path("id") id: Int, @Body req: ReopenPeriodRequest): FinancialPeriodDto

    // Reports & Dashboard (Phase 4)
    @GET("dashboard/summary")
    suspend fun getDashboardSummary(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("warehouseId") warehouseId: Int? = null
    ): DashboardSummaryDto

    @GET("tax-configs")
    suspend fun getTaxConfigs(@Query("activeOnly") activeOnly: Boolean? = null): List<TaxConfigDto>
    @POST("tax-configs")
    suspend fun createTaxConfig(@Body req: TaxConfigSaveRequest): TaxConfigDto
    @PUT("tax-configs/{id}")
    suspend fun updateTaxConfig(@Path("id") id: Int, @Body req: TaxConfigSaveRequest): TaxConfigDto
    @POST("tax-configs/{id}/toggle-active")
    suspend fun toggleTaxConfigActive(@Path("id") id: Int): TaxConfigDto
    @DELETE("tax-configs/{id}")
    suspend fun deleteTaxConfig(@Path("id") id: Int): ApiStatusResponse

    @GET("reports/financial")
    suspend fun getFinancialReport(): FinancialReportDto
    @GET("reports/aging")
    suspend fun getAgingReport(
        @Query("type") type: String = "customer",
        @Query("asOf") asOfDate: String? = null,
        @Query("branchId") branchId: Int? = null
    ): AgingReportDto
    @GET("reports/cash-bank")
    suspend fun getCashBankSummary(
        @Query("from") fromDate: String? = null,
        @Query("to") toDate: String? = null,
        @Query("branchId") branchId: Int? = null
    ): CashBankSummaryDto

    @GET("reports/trial-balance")
    suspend fun getTrialBalanceReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("accountId") accountId: Int? = null,
        @Query("includeZeroBalances") includeZeroBalances: Boolean? = null
    ): TrialBalanceReportDto

    @GET("reports/general-ledger")
    suspend fun getGeneralLedgerReport(
        @Query("accountId") accountId: Int,
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("search") search: String? = null,
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 50
    ): GeneralLedgerReportDto

    @GET("reports/profit-loss")
    suspend fun getProfitAndLossReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("compareFromDate") compareFromDate: String? = null,
        @Query("compareToDate") compareToDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("includeZeroBalances") includeZeroBalances: Boolean? = null
    ): ProfitAndLossReportDto

    @GET("reports/balance-sheet")
    suspend fun getBalanceSheetReport(
        @Query("toDate") toDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("includeZeroBalances") includeZeroBalances: Boolean? = null
    ): BalanceSheetReportDto

    @GET("reports/cash-flow")
    suspend fun getCashFlowReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null
    ): CashFlowReportDto

    @GET("reports/sales")
    suspend fun getSalesReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("warehouseId") warehouseId: Int? = null,
        @Query("customerId") customerId: Int? = null,
        @Query("productId") productId: Int? = null,
        @Query("paymentMethod") paymentMethod: String? = null,
        @Query("taxConfigId") taxConfigId: Int? = null,
        @Query("search") search: String? = null,
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 50
    ): SalesReportDto

    @GET("reports/purchases")
    suspend fun getPurchaseReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("warehouseId") warehouseId: Int? = null,
        @Query("supplierId") supplierId: Int? = null,
        @Query("productId") productId: Int? = null,
        @Query("paymentMethod") paymentMethod: String? = null,
        @Query("taxConfigId") taxConfigId: Int? = null,
        @Query("search") search: String? = null,
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 50
    ): PurchaseReportDto

    @GET("reports/partner-statement")
    suspend fun getPartnerStatementReport(
        @Query("partnerType") partnerType: String,
        @Query("partnerId") partnerId: Int,
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("branchId") branchId: Int? = null
    ): PartnerStatementReportDto

    @GET("reports/expenses")
    suspend fun getExpenseReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("compareFromDate") compareFromDate: String? = null,
        @Query("compareToDate") compareToDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("accountId") accountId: Int? = null,
        @Query("paymentMethod") paymentMethod: String? = null,
        @Query("taxConfigId") taxConfigId: Int? = null,
        @Query("search") search: String? = null,
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 50
    ): ExpenseReportDto

    @GET("reports/inventory")
    suspend fun getInventoryReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("warehouseId") warehouseId: Int? = null,
        @Query("productId") productId: Int? = null,
        @Query("search") search: String? = null
    ): InventoryReportDto

    @GET("reports/tax")
    suspend fun getTaxReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("taxConfigId") taxConfigId: Int? = null,
        @Query("currencyId") currencyId: Int? = null,
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 100
    ): TaxReportDto

    @GET("reports/tax-reconciliation")
    suspend fun getTaxReconciliationReport(
        @Query("fromDate") fromDate: String? = null,
        @Query("toDate") toDate: String? = null,
        @Query("periodId") periodId: Int? = null,
        @Query("branchId") branchId: Int? = null,
        @Query("currencyId") currencyId: Int? = null
    ): TaxReconciliationReportDto

    @GET("audit-logs")
    suspend fun getAuditLogs(): List<AuditLogDto>

    @GET("sequences/next")
    suspend fun getNextNumbers(): NextNumbersDto
}
