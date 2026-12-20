package com.example.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppGeneralSettings
import com.example.data.network.*
import com.example.util.ExportManager
import com.example.util.PrintHelper
import com.example.util.ReportExportTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SelectionDirective(
    val section: AppSection,
    val targetId: Int? = null,
    val selectFirst: Boolean = false,
    val isDelete: Boolean = false,
    val eventId: Long = System.nanoTime()
)

data class AccountingUiState(
    val currentUser: UserDto? = null,
    val activeSection: AppSection = AppSection.DASHBOARD,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val summary: DashboardSummaryDto? = null,
    val nextNumbers: NextNumbersDto = NextNumbersDto(),
    val selectionDirective: SelectionDirective? = null,
    val branches: List<BranchDto> = emptyList(),
    val warehouses: List<WarehouseDto> = emptyList(),
    val categories: List<CategoryDto> = emptyList(),
    val units: List<UnitDto> = emptyList(),
    val currencies: List<CurrencyDto> = emptyList(),
    val users: List<UserDto> = emptyList(),
    val products: List<ProductDto> = emptyList(),
    val customers: List<CustomerDto> = emptyList(),
    val suppliers: List<SupplierDto> = emptyList(),
    val salesInvoices: List<SalesInvoiceDto> = emptyList(),
    val salesReturns: List<SalesReturnDto> = emptyList(),
    val purchaseInvoices: List<PurchaseInvoiceDto> = emptyList(),
    val purchaseReturns: List<PurchaseReturnDto> = emptyList(),
    val adjustments: List<InventoryAdjustmentDto> = emptyList(),
    val stockMovements: List<StockMovementDto> = emptyList(),
    val accounts: List<AccountDto> = emptyList(),
    val journalEntries: List<JournalEntryDto> = emptyList(),
    val receiptVouchers: List<ReceiptVoucherDto> = emptyList(),
    val paymentVouchers: List<PaymentVoucherDto> = emptyList(),
    val expenses: List<ExpenseDto> = emptyList(),
    val openingBalances: List<OpeningBalanceBatchDto> = emptyList(),
    val fiscalYears: List<FiscalYearDto> = emptyList(),
    val financialReport: FinancialReportDto? = null,
    val accountLedger: AccountLedgerDto? = null,
    val periodClosePreview: PeriodClosePreviewDto? = null,
    val agingCustomerReport: AgingReportDto? = null,
    val agingSupplierReport: AgingReportDto? = null,
    val cashBankSummary: CashBankSummaryDto? = null,
    val auditLogs: List<AuditLogDto> = emptyList(),
    val statementLines: List<JournalLineDto> = emptyList(),
    val statementTitle: String? = null,
    // Phase 3: Inventory Management & Stock Control
    val inventoryPolicy: InventoryPolicyDto = InventoryPolicyDto(),
    val warehouseTransfers: List<WarehouseTransferDto> = emptyList(),
    val batches: List<ProductBatchDto> = emptyList(),
    val expiryAlerts: ExpiryAlertsSummaryDto? = null,
    val stockCountSessions: List<StockCountSessionDto> = emptyList(),
    val inventoryReconciliation: InventoryReconciliationReportDto? = null,
    val selectedWarehouseDetails: WarehouseDetailsDto? = null,
    val selectedProductStockDetails: ProductStockDetailsDto? = null,
    val filteredStockMovements: List<StockMovementDto>? = null,
    // Phase 4: Tax Management & Advanced Reporting
    val taxConfigs: List<TaxConfigDto> = emptyList(),
    val dashboardFromDate: String? = null,
    val dashboardToDate: String? = null,
    val dashboardBranchId: Int? = null,
    val reportFilter: ReportFilterRequest = ReportFilterRequest(),
    val isReportLoading: Boolean = false,
    val reportError: String? = null,
    val trialBalanceReport: TrialBalanceReportDto? = null,
    val generalLedgerReport: GeneralLedgerReportDto? = null,
    val profitAndLossReport: ProfitAndLossReportDto? = null,
    val balanceSheetReport: BalanceSheetReportDto? = null,
    val cashFlowReport: CashFlowReportDto? = null,
    val salesReport: SalesReportDto? = null,
    val purchaseReport: PurchaseReportDto? = null,
    val partnerStatementReport: PartnerStatementReportDto? = null,
    val expenseReport: ExpenseReportDto? = null,
    val inventoryReport: InventoryReportDto? = null,
    val taxReport: TaxReportDto? = null,
    val taxReconciliationReport: TaxReconciliationReportDto? = null,
    // Phase 5: External Backend Integration
    val isTestingConnection: Boolean = false,
    val connectionTestResult: ConnectionCheckResult? = null
)

class AccountingViewModel(application: Application) : AndroidViewModel(application) {
    val repository = AccountingRepository(application)

    private val _uiState = MutableStateFlow(AccountingUiState())
    val uiState: StateFlow<AccountingUiState> = _uiState.asStateFlow()

    val apiMode: StateFlow<String> = repository.apiModeFlow.stateIn(
        viewModelScope, SharingStarted.Eagerly, "local"
    )
    val customUrl: StateFlow<String> = repository.customUrlFlow.stateIn(
        viewModelScope, SharingStarted.Eagerly, AccountingRepository.DEFAULT_EXTERNAL_API_URL
    )
    val generalSettings: StateFlow<AppGeneralSettings> = repository.generalSettingsFlow.stateIn(
        viewModelScope, SharingStarted.Eagerly, AppGeneralSettings()
    )
    val serverRunning: StateFlow<Boolean> = repository.serverRunningFlow
    val localServerUrl: String get() = repository.localServer.baseUrl

    init {
        viewModelScope.launch {
            repository.generalSettingsFlow.collect { settings ->
                PrintHelper.updateCompanyProfile(settings)
            }
        }
        viewModelScope.launch {
            repository.sessionExpiredFlow.collect { msg ->
                _uiState.update { AccountingUiState(currentUser = null, error = msg) }
            }
        }
        viewModelScope.launch {
            repository.forbiddenFlow.collect { msg ->
                _uiState.update { it.copy(isLoading = false, isRefreshing = false, error = msg, message = null) }
            }
        }
        viewModelScope.launch {
            val saved = repository.restoreSessionIfValid()
            if (saved != null) {
                val activeUser = runCatching { repository.api().getMe() }.getOrElse { null } ?: saved.user
                if (repository.currentAuthToken() != null) {
                    val initialSection = if (activeUser.canView(AppSection.DASHBOARD)) {
                        AppSection.DASHBOARD
                    } else {
                        AppSection.entries.firstOrNull { activeUser.canView(it) } ?: AppSection.DASHBOARD
                    }
                    _uiState.update {
                        it.copy(
                            currentUser = activeUser,
                            activeSection = initialSection
                        )
                    }
                    runCatching { fetchAndPublishAll() }
                }
            }
        }
    }

    fun clearBanner() {
        _uiState.update { it.copy(message = null, error = null) }
    }

    fun notifyMessage(msg: String) {
        _uiState.update { it.copy(message = msg, error = null) }
    }

    fun notifyError(err: String) {
        _uiState.update { it.copy(error = err, message = null) }
    }

    fun consumeSelectionDirective() {
        _uiState.update { it.copy(selectionDirective = null) }
    }

    fun selectSection(section: AppSection) {
        _uiState.update { it.copy(activeSection = section, message = null, error = null) }
    }

    fun login(username: String, password: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                val resp = repository.api().login(LoginRequest(username.trim(), password))
                repository.persistSession(resp.token, resp.user, resp.expiresAt)
                val initialSection = if (resp.user.canView(AppSection.DASHBOARD)) {
                    AppSection.DASHBOARD
                } else {
                    AppSection.entries.firstOrNull { resp.user.canView(it) } ?: AppSection.DASHBOARD
                }
                _uiState.update {
                    it.copy(
                        currentUser = resp.user,
                        activeSection = initialSection,
                        isLoading = false,
                        message = "مرحباً ${resp.user.name}"
                    )
                }
                fetchAndPublishAll()
            }.onFailure { t ->
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.logoutCurrentSession()
            _uiState.update { AccountingUiState(currentUser = null) }
        }
    }

    fun refreshNextNumbers() {
        if (repository.currentAuthToken() == null) return
        viewModelScope.launch {
            runCatching { repository.api().getNextNumbers() }
                .onSuccess { next -> _uiState.update { it.copy(nextNumbers = next) } }
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            runCatching {
                fetchAndPublishAll()
            }.onFailure { t ->
                handleApiFailure(t, refreshing = true)
            }
        }
    }

    private fun UserDto?.canViewAny(vararg sections: AppSection): Boolean {
        val user = this ?: return false
        return sections.any { user.canView(it) }
    }

    private suspend fun <T> safeFetch(allowed: Boolean, fallback: T, call: suspend () -> T): T {
        if (!allowed) return fallback
        return try {
            call()
        } catch (e: retrofit2.HttpException) {
            if (e.code() == 403) fallback else throw e
        }
    }

    private fun handleApiFailure(t: Throwable, refreshing: Boolean = false) {
        val isUnauthorized = t is retrofit2.HttpException && t.code() == 401
        val errMsg = repository.parseError(t)
        _uiState.update { cur ->
            if (isUnauthorized) {
                AccountingUiState(currentUser = null, error = errMsg)
            } else {
                cur.copy(
                    isLoading = false,
                    isRefreshing = if (refreshing) false else cur.isRefreshing,
                    error = errMsg
                )
            }
        }
    }

    private suspend fun fetchAndPublishAll(
        successMsg: String? = null,
        directive: SelectionDirective? = null
    ) {
        val api = repository.api()
        val user = _uiState.value.currentUser
        val nextNumbers = api.getNextNumbers()
        val dashFrom = _uiState.value.dashboardFromDate?.takeIf { it.isNotBlank() }
        val dashTo = _uiState.value.dashboardToDate?.takeIf { it.isNotBlank() }
        val dashBranch = _uiState.value.dashboardBranchId
        val summary = safeFetch(user.canViewAny(AppSection.DASHBOARD), null) {
            api.getDashboardSummary(fromDate = dashFrom, toDate = dashTo, branchId = dashBranch)
        }
        val branches = safeFetch(
            user.canViewAny(
                AppSection.SETTINGS_BRANCHES,
                AppSection.SETTINGS_WAREHOUSES,
                AppSection.SETTINGS_GENERAL,
                AppSection.SETTINGS_USERS
            ),
            emptyList()
        ) { api.getBranches() }
        val warehouses = safeFetch(
            user.canViewAny(
                AppSection.SETTINGS_WAREHOUSES,
                AppSection.SALES_INVOICE,
                AppSection.PURCHASE_INVOICE,
                AppSection.PRODUCTS,
                AppSection.INVENTORY_COUNT,
                AppSection.WAREHOUSE_TRANSFERS,
                AppSection.STOCK_MOVEMENTS,
                AppSection.PRODUCT_BATCHES,
                AppSection.INVENTORY_VALUATION,
                AppSection.SETTINGS_GENERAL
            ),
            emptyList()
        ) { api.getWarehouses() }
        val categories = safeFetch(
            user.canViewAny(AppSection.CATEGORIES, AppSection.PRODUCTS, AppSection.REPORTS_PRODUCTS),
            emptyList()
        ) { api.getCategories() }
        val units = safeFetch(
            user.canViewAny(AppSection.UNITS, AppSection.PRODUCTS),
            emptyList()
        ) { api.getUnits() }
        val currencies = safeFetch(
            user.canViewAny(
                AppSection.SETTINGS_CURRENCIES,
                AppSection.SALES_INVOICE,
                AppSection.PURCHASE_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.PURCHASE_RETURN,
                AppSection.RECEIPT_VOUCHERS,
                AppSection.PAYMENT_VOUCHERS,
                AppSection.EXPENSES,
                AppSection.JOURNAL_ENTRIES,
                AppSection.OPENING_BALANCES,
                AppSection.SETTINGS_GENERAL
            ),
            emptyList()
        ) { api.getCurrencies() }
        val users = safeFetch(user.canViewAny(AppSection.SETTINGS_USERS), emptyList()) { api.getUsers() }
        val products = safeFetch(
            user.canViewAny(
                AppSection.PRODUCTS,
                AppSection.SALES_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.PURCHASE_INVOICE,
                AppSection.PURCHASE_RETURN,
                AppSection.INVENTORY_COUNT,
                AppSection.WAREHOUSE_TRANSFERS,
                AppSection.PRODUCT_BATCHES,
                AppSection.STOCK_MOVEMENTS,
                AppSection.INVENTORY_VALUATION,
                AppSection.REPORTS_PRODUCTS
            ),
            emptyList()
        ) { api.getProducts() }
        val customers = safeFetch(
            user.canViewAny(
                AppSection.CUSTOMERS,
                AppSection.SALES_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.RECEIPT_VOUCHERS,
                AppSection.OPENING_BALANCES,
                AppSection.REPORTS_CUSTOMERS,
                AppSection.REPORTS_SALES,
                AppSection.REPORTS_AGING
            ),
            emptyList()
        ) { api.getCustomers() }
        val suppliers = safeFetch(
            user.canViewAny(
                AppSection.SUPPLIERS,
                AppSection.PURCHASE_INVOICE,
                AppSection.PURCHASE_RETURN,
                AppSection.PAYMENT_VOUCHERS,
                AppSection.OPENING_BALANCES,
                AppSection.REPORTS_SUPPLIERS,
                AppSection.REPORTS_AGING
            ),
            emptyList()
        ) { api.getSuppliers() }
        val sales = safeFetch(
            user.canViewAny(
                AppSection.SALES_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.RECEIPT_VOUCHERS,
                AppSection.REPORTS_SALES,
                AppSection.REPORTS_AGING
            ),
            emptyList()
        ) { api.getSalesInvoices() }
        val salesRet = safeFetch(
            user.canViewAny(AppSection.SALES_RETURN, AppSection.REPORTS_SALES),
            emptyList()
        ) { api.getSalesReturns() }
        val purchases = safeFetch(
            user.canViewAny(
                AppSection.PURCHASE_INVOICE,
                AppSection.PURCHASE_RETURN,
                AppSection.PAYMENT_VOUCHERS,
                AppSection.REPORTS_AGING
            ),
            emptyList()
        ) { api.getPurchaseInvoices() }
        val purchaseRet = safeFetch(
            user.canViewAny(AppSection.PURCHASE_RETURN),
            emptyList()
        ) { api.getPurchaseReturns() }
        val adjustments = safeFetch(
            user.canViewAny(AppSection.INVENTORY_COUNT, AppSection.REPORTS_PRODUCTS),
            emptyList()
        ) { api.getInventoryAdjustments() }
        val movements = safeFetch(
            user.canViewAny(AppSection.STOCK_MOVEMENTS, AppSection.INVENTORY_COUNT, AppSection.PRODUCTS, AppSection.REPORTS_PRODUCTS),
            emptyList()
        ) { api.getStockMovements() }
        val inventoryPolicy = safeFetch(
            user.canViewAny(
                AppSection.SETTINGS_GENERAL,
                AppSection.INVENTORY_COUNT,
                AppSection.WAREHOUSE_TRANSFERS,
                AppSection.PRODUCT_BATCHES,
                AppSection.SALES_INVOICE,
                AppSection.PURCHASE_INVOICE
            ),
            InventoryPolicyDto()
        ) { api.getInventoryPolicy() }
        val warehouseTransfers = safeFetch(
            user.canViewAny(AppSection.WAREHOUSE_TRANSFERS, AppSection.INVENTORY_COUNT, AppSection.REPORTS_PRODUCTS),
            emptyList()
        ) { api.getWarehouseTransfers() }
        val batches = safeFetch(
            user.canViewAny(
                AppSection.PRODUCT_BATCHES,
                AppSection.PRODUCTS,
                AppSection.SALES_INVOICE,
                AppSection.PURCHASE_INVOICE,
                AppSection.WAREHOUSE_TRANSFERS,
                AppSection.INVENTORY_COUNT
            ),
            emptyList()
        ) { api.getBatches() }
        val expiryAlerts = safeFetch(
            user.canViewAny(AppSection.PRODUCT_BATCHES, AppSection.PRODUCTS, AppSection.DASHBOARD, AppSection.REPORTS_PRODUCTS),
            null
        ) { api.getExpiryAlerts() }
        val stockCountSessions = safeFetch(
            user.canViewAny(AppSection.INVENTORY_COUNT, AppSection.REPORTS_PRODUCTS),
            emptyList()
        ) { api.getStockCountSessions() }
        val inventoryReconciliation = safeFetch(
            user.canViewAny(AppSection.INVENTORY_VALUATION, AppSection.REPORTS_PRODUCTS, AppSection.REPORTS_FINANCIAL, AppSection.DASHBOARD),
            null
        ) { api.getInventoryReconciliation() }
        val taxConfigs = safeFetch(
            user.canViewAny(
                AppSection.TAX_MANAGEMENT,
                AppSection.SETTINGS_GENERAL,
                AppSection.SALES_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.PURCHASE_INVOICE,
                AppSection.PURCHASE_RETURN,
                AppSection.EXPENSES,
                AppSection.PRODUCTS,
                AppSection.REPORTS_TAX,
                AppSection.REPORTS_SALES,
                AppSection.REPORTS_PURCHASES
            ),
            emptyList()
        ) { api.getTaxConfigs() }

        val canFullReport = user.canViewAny(
            AppSection.REPORTS_FINANCIAL,
            AppSection.REPORTS_SALES,
            AppSection.REPORTS_PURCHASES,
            AppSection.REPORTS_CUSTOMERS,
            AppSection.REPORTS_SUPPLIERS,
            AppSection.REPORTS_PRODUCTS,
            AppSection.REPORTS_EXPENSES,
            AppSection.REPORTS_TAX,
            AppSection.REPORTS_AGING
        )
        val financial = safeFetch(canFullReport, null) { api.getFinancialReport() }
        val chartAccounts = safeFetch(
            user.canViewAny(
                AppSection.CHART_OF_ACCOUNTS,
                AppSection.JOURNAL_ENTRIES,
                AppSection.RECEIPT_VOUCHERS,
                AppSection.PAYMENT_VOUCHERS,
                AppSection.EXPENSES,
                AppSection.OPENING_BALANCES,
                AppSection.REPORTS_FINANCIAL,
                AppSection.REPORTS_AGING
            ),
            financial?.trialBalance ?: emptyList()
        ) { api.getAccounts() }
        val journals = safeFetch(
            user.canViewAny(AppSection.JOURNAL_ENTRIES, AppSection.REPORTS_FINANCIAL, AppSection.FISCAL_PERIODS),
            emptyList()
        ) { api.getJournalEntries() }
        val receiptVouchers = safeFetch(
            user.canViewAny(AppSection.RECEIPT_VOUCHERS, AppSection.CUSTOMERS, AppSection.REPORTS_CUSTOMERS),
            emptyList()
        ) { api.getReceiptVouchers() }
        val paymentVouchers = safeFetch(
            user.canViewAny(AppSection.PAYMENT_VOUCHERS, AppSection.SUPPLIERS, AppSection.REPORTS_SUPPLIERS),
            emptyList()
        ) { api.getPaymentVouchers() }
        val expenses = safeFetch(
            user.canViewAny(AppSection.EXPENSES, AppSection.PAYMENT_VOUCHERS, AppSection.REPORTS_FINANCIAL),
            emptyList()
        ) { api.getExpenses() }
        val openingBalances = safeFetch(
            user.canViewAny(AppSection.OPENING_BALANCES),
            emptyList()
        ) { api.getOpeningBalances() }
        val fiscalYears = safeFetch(
            user.canViewAny(AppSection.FISCAL_PERIODS, AppSection.OPENING_BALANCES, AppSection.JOURNAL_ENTRIES),
            emptyList()
        ) { api.getFiscalYears() }
        val agingCustomers = safeFetch(
            user.canViewAny(AppSection.REPORTS_AGING, AppSection.REPORTS_CUSTOMERS),
            null
        ) { api.getAgingReport("customer", null) }
        val agingSuppliers = safeFetch(
            user.canViewAny(AppSection.REPORTS_AGING, AppSection.REPORTS_SUPPLIERS),
            null
        ) { api.getAgingReport("supplier", null) }
        val cashBankSummary = safeFetch(
            user.canViewAny(AppSection.REPORTS_AGING, AppSection.REPORTS_FINANCIAL),
            null
        ) { api.getCashBankSummary(null, null) }
        val audits = safeFetch(
            user.canViewAny(AppSection.SETTINGS_USERS, AppSection.SETTINGS_GENERAL),
            emptyList()
        ) { api.getAuditLogs() }

        _uiState.update { cur ->
            val refreshedUser = cur.currentUser?.let { active ->
                users.firstOrNull { u -> u.id == active.id } ?: active
            }
            cur.copy(
                currentUser = refreshedUser,
                isLoading = false,
                isRefreshing = false,
                message = successMsg ?: cur.message,
                selectionDirective = directive ?: cur.selectionDirective,
                summary = summary,
                nextNumbers = nextNumbers,
                branches = branches,
                warehouses = warehouses,
                categories = categories,
                units = units,
                currencies = currencies,
                users = users,
                products = products,
                customers = customers,
                suppliers = suppliers,
                salesInvoices = sales,
                salesReturns = salesRet,
                purchaseInvoices = purchases,
                purchaseReturns = purchaseRet,
                adjustments = adjustments,
                stockMovements = movements,
                inventoryPolicy = inventoryPolicy,
                warehouseTransfers = warehouseTransfers,
                batches = batches,
                expiryAlerts = expiryAlerts,
                stockCountSessions = stockCountSessions,
                inventoryReconciliation = inventoryReconciliation,
                accounts = chartAccounts,
                financialReport = financial,
                journalEntries = journals,
                receiptVouchers = receiptVouchers,
                paymentVouchers = paymentVouchers,
                expenses = expenses,
                openingBalances = openingBalances,
                fiscalYears = fiscalYears,
                agingCustomerReport = agingCustomers,
                agingSupplierReport = agingSuppliers,
                cashBankSummary = cashBankSummary,
                taxConfigs = taxConfigs,
                auditLogs = audits
            )
        }
    }

    private fun execWithSelection(
        successMsg: String,
        block: suspend (AccountingApiService) -> SelectionDirective
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, message = null) }
            runCatching {
                val directive = block(repository.api())
                fetchAndPublishAll(successMsg = successMsg, directive = directive)
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    // Customers
    fun saveCustomer(dto: CustomerDto) = execWithSelection("تم حفظ بيانات العميل بنجاح") { api ->
        val saved = if (dto.id > 0) api.updateCustomer(dto.id, dto) else api.createCustomer(dto)
        SelectionDirective(AppSection.CUSTOMERS, targetId = saved.id)
    }
    fun deleteCustomer(id: Int) = execWithSelection("تم حذف العميل") { api ->
        api.deleteCustomer(id)
        SelectionDirective(AppSection.CUSTOMERS, isDelete = true)
    }
    fun importCustomers(rows: List<CustomerDto>) = execWithSelection("تم استيراد ${rows.size} عميل") { api ->
        api.importCustomers(ImportCustomersRequest(rows))
        SelectionDirective(AppSection.CUSTOMERS, selectFirst = true)
    }
    fun loadCustomerStatement(customer: CustomerDto) {
        viewModelScope.launch {
            runCatching {
                val lines = repository.api().getCustomerStatement(customer.id)
                _uiState.update { it.copy(statementLines = lines, statementTitle = "كشف حساب العميل: ${customer.name}") }
            }.onFailure { t ->
                _uiState.update { it.copy(error = repository.parseError(t)) }
            }
        }
    }

    // Suppliers
    fun saveSupplier(dto: SupplierDto) = execWithSelection("تم حفظ بيانات المورد بنجاح") { api ->
        val saved = if (dto.id > 0) api.updateSupplier(dto.id, dto) else api.createSupplier(dto)
        SelectionDirective(AppSection.SUPPLIERS, targetId = saved.id)
    }
    fun deleteSupplier(id: Int) = execWithSelection("تم حذف المورد") { api ->
        api.deleteSupplier(id)
        SelectionDirective(AppSection.SUPPLIERS, isDelete = true)
    }
    fun importSuppliers(rows: List<SupplierDto>) = execWithSelection("تم استيراد ${rows.size} مورد") { api ->
        api.importSuppliers(ImportSuppliersRequest(rows))
        SelectionDirective(AppSection.SUPPLIERS, selectFirst = true)
    }
    fun loadSupplierStatement(supplier: SupplierDto) {
        viewModelScope.launch {
            runCatching {
                val lines = repository.api().getSupplierStatement(supplier.id)
                _uiState.update { it.copy(statementLines = lines, statementTitle = "كشف حساب المورد: ${supplier.name}") }
            }.onFailure { t ->
                _uiState.update { it.copy(error = repository.parseError(t)) }
            }
        }
    }
    fun dismissStatement() = _uiState.update { it.copy(statementTitle = null, statementLines = emptyList()) }

    // Categories & Units
    fun saveCategory(dto: CategoryDto) = execWithSelection("تم حفظ التصنيف") { api ->
        val saved = if (dto.id > 0) api.updateCategory(dto.id, dto) else api.createCategory(dto)
        SelectionDirective(AppSection.CATEGORIES, targetId = saved.id)
    }
    fun deleteCategory(id: Int) = execWithSelection("تم حذف التصنيف") { api ->
        api.deleteCategory(id)
        SelectionDirective(AppSection.CATEGORIES, isDelete = true)
    }

    fun saveUnit(dto: UnitDto) = execWithSelection("تم حفظ الوحدة") { api ->
        val saved = if (dto.id > 0) api.updateUnit(dto.id, dto) else api.createUnit(dto)
        SelectionDirective(AppSection.UNITS, targetId = saved.id)
    }
    fun deleteUnit(id: Int) = execWithSelection("تم حذف الوحدة") { api ->
        api.deleteUnit(id)
        SelectionDirective(AppSection.UNITS, isDelete = true)
    }

    // Products
    fun saveProduct(dto: ProductDto) = execWithSelection("تم حفظ المنتج ووحداته بنجاح") { api ->
        val saved = if (dto.id > 0) api.updateProduct(dto.id, dto) else api.createProduct(dto)
        SelectionDirective(AppSection.PRODUCTS, targetId = saved.id)
    }
    fun deleteProduct(id: Int) = execWithSelection("تم حذف المنتج") { api ->
        api.deleteProduct(id)
        SelectionDirective(AppSection.PRODUCTS, isDelete = true)
    }
    fun importProducts(rows: List<ProductDto>) = execWithSelection("تم استيراد ${rows.size} منتج") { api ->
        api.importProducts(ImportProductsRequest(rows))
        SelectionDirective(AppSection.PRODUCTS, selectFirst = true)
    }

    // Sales Invoices & Returns
    fun saveSalesInvoice(dto: SalesInvoiceDto) = execWithSelection("تم حفظ فاتورة المبيعات كمسودة") { api ->
        val saved = if (dto.id > 0) api.updateSalesInvoice(dto.id, dto) else api.createSalesInvoice(dto)
        SelectionDirective(AppSection.SALES_INVOICE, targetId = saved.id)
    }
    fun postSalesInvoice(id: Int) = execWithSelection("تم ترحيل فاتورة المبيعات وتحديث المخزون والقيود") { api ->
        val posted = api.postSalesInvoice(id)
        SelectionDirective(AppSection.SALES_INVOICE, targetId = posted.id)
    }
    fun deleteSalesInvoice(id: Int) = execWithSelection("تم حذف فاتورة المبيعات") { api ->
        api.deleteSalesInvoice(id)
        SelectionDirective(AppSection.SALES_INVOICE, isDelete = true)
    }

    fun saveSalesReturn(dto: SalesReturnDto) = execWithSelection("تم حفظ مردود المبيعات") { api ->
        val saved = api.createSalesReturn(dto)
        SelectionDirective(AppSection.SALES_RETURN, targetId = saved.id)
    }
    fun postSalesReturn(id: Int) = execWithSelection("تم ترحيل مردود المبيعات") { api ->
        val posted = api.postSalesReturn(id)
        SelectionDirective(AppSection.SALES_RETURN, targetId = posted.id)
    }
    fun deleteSalesReturn(id: Int) = execWithSelection("تم حذف مردود المبيعات") { api ->
        api.deleteSalesReturn(id)
        SelectionDirective(AppSection.SALES_RETURN, isDelete = true)
    }

    // Purchase Invoices & Returns
    fun savePurchaseInvoice(dto: PurchaseInvoiceDto) = execWithSelection("تم حفظ فاتورة المشتريات كمسودة") { api ->
        val saved = if (dto.id > 0) api.updatePurchaseInvoice(dto.id, dto) else api.createPurchaseInvoice(dto)
        SelectionDirective(AppSection.PURCHASE_INVOICE, targetId = saved.id)
    }
    fun postPurchaseInvoice(id: Int) = execWithSelection("تم ترحيل فاتورة المشتريات وتحديث المخزون والقيود") { api ->
        val posted = api.postPurchaseInvoice(id)
        SelectionDirective(AppSection.PURCHASE_INVOICE, targetId = posted.id)
    }
    fun deletePurchaseInvoice(id: Int) = execWithSelection("تم حذف فاتورة المشتريات") { api ->
        api.deletePurchaseInvoice(id)
        SelectionDirective(AppSection.PURCHASE_INVOICE, isDelete = true)
    }

    fun savePurchaseReturn(dto: PurchaseReturnDto) = execWithSelection("تم حفظ مردود المشتريات") { api ->
        val saved = api.createPurchaseReturn(dto)
        SelectionDirective(AppSection.PURCHASE_RETURN, targetId = saved.id)
    }
    fun postPurchaseReturn(id: Int) = execWithSelection("تم ترحيل مردود المشتريات") { api ->
        val posted = api.postPurchaseReturn(id)
        SelectionDirective(AppSection.PURCHASE_RETURN, targetId = posted.id)
    }
    fun deletePurchaseReturn(id: Int) = execWithSelection("تم حذف مردود المشتريات") { api ->
        api.deletePurchaseReturn(id)
        SelectionDirective(AppSection.PURCHASE_RETURN, isDelete = true)
    }

    // Inventory Count, Adjustments & Phase 3 Control Actions
    fun postInventoryAdjustment(dto: InventoryAdjustmentDto) = execWithSelection("تم اعتماد التسوية المخزنية وإصدار القيد المحاسبي") { api ->
        val saved = api.createInventoryAdjustment(dto, post = true)
        SelectionDirective(AppSection.INVENTORY_COUNT, targetId = saved.id)
    }

    fun saveInventoryAdjustmentDraft(dto: InventoryAdjustmentDto) = execWithSelection(
        if (dto.id > 0) "تم تحديث مسودة التسوية المخزنية" else "تم حفظ التسوية المخزنية كمسودة"
    ) { api ->
        val saved = if (dto.id > 0) {
            api.updateInventoryAdjustment(dto.id, dto)
        } else {
            api.createInventoryAdjustment(dto.copy(status = "draft"), post = false)
        }
        SelectionDirective(AppSection.INVENTORY_COUNT, targetId = saved.id)
    }

    fun postInventoryAdjustmentById(id: Int) = execWithSelection("تم ترحيل التسوية المخزنية وتحديث المخزون والقيود") { api ->
        val posted = api.postInventoryAdjustment(id)
        SelectionDirective(AppSection.INVENTORY_COUNT, targetId = posted.id)
    }

    fun reverseInventoryAdjustment(id: Int) = execWithSelection("تم عكس التسوية المخزنية وإصدار تسوية وقيد عكسيين") { api ->
        val reversed = api.reverseInventoryAdjustment(id)
        SelectionDirective(AppSection.INVENTORY_COUNT, targetId = reversed.id)
    }

    fun deleteInventoryAdjustment(id: Int) = execWithSelection("تم حذف مسودة التسوية المخزنية") { api ->
        api.deleteInventoryAdjustment(id)
        SelectionDirective(AppSection.INVENTORY_COUNT, isDelete = true)
    }

    fun createStockCountSession(warehouseId: Int, date: String, note: String?) =
        execWithSelection("تم إنشاء جلسة الجرد الفعلي والتقاط أرصدة المستودع") { api ->
            val created = api.createStockCountSession(
                StockCountSessionDto(date = date, warehouseId = warehouseId, note = note)
            )
            SelectionDirective(AppSection.INVENTORY_COUNT, targetId = created.id)
        }

    fun updateStockCountItems(sessionId: Int, items: List<StockCountItemDto>, note: String? = null) =
        execWithSelection("تم حفظ نتائج الجرد الفعلي") { api ->
            val existing = _uiState.value.stockCountSessions.firstOrNull { it.id == sessionId }
            val updated = api.updateStockCountItems(
                sessionId,
                StockCountSessionDto(
                    id = sessionId,
                    date = existing?.date ?: "",
                    warehouseId = existing?.warehouseId ?: 1,
                    note = note ?: existing?.note,
                    items = items
                )
            )
            SelectionDirective(AppSection.INVENTORY_COUNT, targetId = updated.id)
        }

    fun scanBarcodeInCountSession(sessionId: Int, req: StockCountScanRequest) =
        execWithSelection("تم تسجيل مسح الباركود في جلسة الجرد") { api ->
            val updated = api.scanBarcodeInCountSession(sessionId, req)
            SelectionDirective(AppSection.INVENTORY_COUNT, targetId = updated.id)
        }

    suspend fun scanBarcodeInCountSessionDirect(sessionId: Int, req: StockCountScanRequest): Result<StockCountSessionDto> {
        return runCatching {
            val updated = repository.api().scanBarcodeInCountSession(sessionId, req)
            _uiState.update { cur ->
                cur.copy(
                    stockCountSessions = cur.stockCountSessions.map { s -> if (s.id == updated.id) updated else s }
                )
            }
            updated
        }
    }

    fun refreshStockCountSnapshot(sessionId: Int) =
        execWithSelection("تم تحديث لقطة النظام لآخر حركات المستودع") { api ->
            val updated = api.refreshStockCountSnapshot(sessionId)
            SelectionDirective(AppSection.INVENTORY_COUNT, targetId = updated.id)
        }

    fun postStockCountSession(sessionId: Int, allowConflicts: Boolean = false) =
        execWithSelection("تم اعتماد جلسة الجرد الفعلي وإصدار التسوية والقيد المحاسبي") { api ->
            val posted = api.postStockCountSession(sessionId, allowConflicts = if (allowConflicts) true else null)
            SelectionDirective(AppSection.INVENTORY_COUNT, targetId = posted.id)
        }

    fun cancelStockCountSession(sessionId: Int) =
        execWithSelection("تم إلغاء جلسة الجرد الفعلي") { api ->
            val cancelled = api.cancelStockCountSession(sessionId)
            SelectionDirective(AppSection.INVENTORY_COUNT, targetId = cancelled.id)
        }

    fun saveWarehouseTransfer(dto: WarehouseTransferDto) = execWithSelection(
        if (dto.id > 0) "تم تحديث مسودة التحويل المخزني" else "تم حفظ التحويل المخزني كمسودة"
    ) { api ->
        val saved = if (dto.id > 0) api.updateWarehouseTransfer(dto.id, dto) else api.createWarehouseTransfer(dto)
        SelectionDirective(AppSection.WAREHOUSE_TRANSFERS, targetId = saved.id)
    }

    fun postWarehouseTransfer(id: Int) = execWithSelection("تم ترحيل التحويل المخزني بين المستودعات") { api ->
        val posted = api.postWarehouseTransfer(id)
        SelectionDirective(AppSection.WAREHOUSE_TRANSFERS, targetId = posted.id)
    }

    fun reverseWarehouseTransfer(id: Int) = execWithSelection("تم عكس التحويل المخزني واستعادة الأرصدة") { api ->
        val reversed = api.reverseWarehouseTransfer(id)
        SelectionDirective(AppSection.WAREHOUSE_TRANSFERS, targetId = reversed.id)
    }

    fun deleteWarehouseTransfer(id: Int) = execWithSelection("تم حذف مسودة التحويل المخزني") { api ->
        api.deleteWarehouseTransfer(id)
        SelectionDirective(AppSection.WAREHOUSE_TRANSFERS, isDelete = true)
    }

    fun saveBatchMetadata(dto: ProductBatchDto) = execWithSelection("تم حفظ بيانات التشغيلة/الصلاحية") { api ->
        val saved = api.saveBatchMetadata(dto)
        SelectionDirective(AppSection.PRODUCT_BATCHES, targetId = saved.id)
    }

    fun saveInventoryPolicy(dto: InventoryPolicyDto) = execWithSelection("تم حفظ سياسات الرقابة والتقييم المخزني") { api ->
        api.updateInventoryPolicy(dto)
        SelectionDirective(AppSection.SETTINGS_GENERAL)
    }

    fun loadWarehouseDetails(warehouseId: Int) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                repository.api().getWarehouseDetails(warehouseId)
            }.onSuccess { details ->
                _uiState.update { it.copy(isLoading = false, selectedWarehouseDetails = details) }
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    fun dismissWarehouseDetails() = _uiState.update { it.copy(selectedWarehouseDetails = null) }

    fun loadProductStockDetails(productId: Int) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                repository.api().getProductStockDetails(productId)
            }.onSuccess { details ->
                _uiState.update { it.copy(isLoading = false, selectedProductStockDetails = details) }
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    fun dismissProductStockDetails() = _uiState.update { it.copy(selectedProductStockDetails = null) }

    suspend fun lookupBarcodeOnline(code: String): BarcodeLookupResponseDto =
        repository.api().lookupProductByBarcode(code.trim())

    fun filterStockMovements(
        productId: Int?,
        warehouseId: Int?,
        movementType: String?,
        fromDate: String?,
        toDate: String?
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                repository.api().getStockMovements(
                    productId = productId,
                    warehouseId = warehouseId,
                    movementType = movementType?.takeIf { it.isNotBlank() && it != "ALL" },
                    from = fromDate?.takeIf { it.isNotBlank() },
                    to = toDate?.takeIf { it.isNotBlank() }
                )
            }.onSuccess { list ->
                _uiState.update { it.copy(isLoading = false, filteredStockMovements = list) }
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    fun clearFilteredStockMovements() = _uiState.update { it.copy(filteredStockMovements = null) }

    fun loadInventoryReconciliation() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                repository.api().getInventoryReconciliation()
            }.onSuccess { report ->
                _uiState.update { it.copy(isLoading = false, inventoryReconciliation = report) }
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    // Settings
    fun saveBranch(dto: BranchDto) = execWithSelection("تم حفظ الفرع") { api ->
        val saved = if (dto.id > 0) api.updateBranch(dto.id, dto) else api.createBranch(dto)
        SelectionDirective(AppSection.SETTINGS_BRANCHES, targetId = saved.id)
    }
    fun deleteBranch(id: Int) = execWithSelection("تم حذف الفرع") { api ->
        api.deleteBranch(id)
        SelectionDirective(AppSection.SETTINGS_BRANCHES, isDelete = true)
    }

    fun saveWarehouse(dto: WarehouseDto) = execWithSelection("تم حفظ المستودع") { api ->
        val saved = if (dto.id > 0) api.updateWarehouse(dto.id, dto) else api.createWarehouse(dto)
        SelectionDirective(AppSection.SETTINGS_WAREHOUSES, targetId = saved.id)
    }
    fun deleteWarehouse(id: Int) = execWithSelection("تم حذف المستودع") { api ->
        api.deleteWarehouse(id)
        SelectionDirective(AppSection.SETTINGS_WAREHOUSES, isDelete = true)
    }

    fun saveCurrency(dto: CurrencyDto) = execWithSelection("تم حفظ العملة") { api ->
        val saved = if (dto.id > 0) api.updateCurrency(dto.id, dto) else api.createCurrency(dto)
        SelectionDirective(AppSection.SETTINGS_CURRENCIES, targetId = saved.id)
    }
    fun deleteCurrency(id: Int) = execWithSelection("تم حذف العملة") { api ->
        api.deleteCurrency(id)
        SelectionDirective(AppSection.SETTINGS_CURRENCIES, isDelete = true)
    }

    fun saveUser(editingId: Int, req: UserCreateRequest) = execWithSelection(
        if (editingId > 0) "تم تحديث بيانات وصلاحيات المستخدم بنجاح" else "تم إضافة المستخدم بنجاح"
    ) { api ->
        val saved = if (editingId > 0) api.updateUser(editingId, req) else api.createUser(req)
        if (_uiState.value.currentUser?.id == saved.id) {
            _uiState.update { it.copy(currentUser = saved) }
        }
        SelectionDirective(AppSection.SETTINGS_USERS, targetId = saved.id)
    }
    fun deleteUser(id: Int) = execWithSelection("تم حذف المستخدم") { api ->
        api.deleteUser(id)
        SelectionDirective(AppSection.SETTINGS_USERS, isDelete = true)
    }

    fun clearConnectionTestResult() {
        _uiState.update { it.copy(connectionTestResult = null) }
    }

    fun testExternalConnection(url: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingConnection = true, connectionTestResult = null, error = null) }
            val result = repository.testExternalConnection(url)
            _uiState.update { it.copy(isTestingConnection = false, connectionTestResult = result) }
        }
    }

    fun changePassword(currentPassword: String, newPassword: String, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, message = null) }
            runCatching {
                val resp = repository.api().changePassword(
                    ChangePasswordRequest(currentPassword = currentPassword, newPassword = newPassword)
                )
                repository.persistSession(resp.token, resp.user, resp.expiresAt)
                resp
            }.onSuccess { resp ->
                _uiState.update {
                    it.copy(
                        currentUser = resp.user,
                        isLoading = false,
                        message = "تم تغيير كلمة المرور وتحديث جلسة الأمان بنجاح"
                    )
                }
                onSuccess()
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    fun updateApiConfig(mode: String, url: String) {
        viewModelScope.launch {
            runCatching {
                val actor = _uiState.value.currentUser?.username ?: "system"
                repository.setApiConfig(mode, url, actor)
            }.onSuccess {
                if (repository.currentAuthToken() == null) {
                    _uiState.update {
                        AccountingUiState(
                            currentUser = null,
                            message = "تم تحديث إعدادات الاتصال بالخادم، يرجى تسجيل الدخول"
                        )
                    }
                } else {
                    _uiState.update { it.copy(message = "تم تحديث إعدادات الاتصال بالخادم", connectionTestResult = null) }
                    refreshAll()
                }
            }.onFailure { t ->
                _uiState.update { it.copy(error = repository.parseError(t)) }
            }
        }
    }

    fun saveGeneralSettings(settings: AppGeneralSettings) {
        viewModelScope.launch {
            runCatching {
                repository.saveGeneralSettings(settings)
                PrintHelper.updateCompanyProfile(settings)
            }.onSuccess {
                _uiState.update { it.copy(message = "تم حفظ الإعدادات العامة بنجاح") }
            }.onFailure { t ->
                _uiState.update { it.copy(error = repository.parseError(t)) }
            }
        }
    }

    fun exportBackup(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, message = null) }
            runCatching {
                repository.exportBackup(uri)
            }.onSuccess { ts ->
                _uiState.update { it.copy(isLoading = false, message = "تم إنشاء النسخة الاحتياطية بنجاح ($ts)") }
            }.onFailure { t ->
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
            }
        }
    }

    fun restoreBackup(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, message = null) }
            runCatching {
                val payload = repository.restoreBackup(uri)
                PrintHelper.updateCompanyProfile(payload.settings)
                fetchAndPublishAll(successMsg = "تمت استعادة النسخة الاحتياطية بنجاح")
            }.onFailure { t ->
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
            }
        }
    }

    // Chart of Accounts & Account Ledger
    fun saveAccount(req: AccountSaveRequest) = execWithSelection(
        if (req.id > 0) "تم تحديث الحساب بنجاح" else "تم إنشاء الحساب بنجاح"
    ) { api ->
        val saved = if (req.id > 0) api.updateAccount(req.id, req) else api.createAccount(req)
        SelectionDirective(AppSection.CHART_OF_ACCOUNTS, targetId = saved.id)
    }

    fun toggleAccountActive(id: Int) = execWithSelection("تم تحديث حالة الحساب") { api ->
        val updated = api.toggleAccountActive(id)
        SelectionDirective(AppSection.CHART_OF_ACCOUNTS, targetId = updated.id)
    }

    fun deleteAccount(id: Int) = execWithSelection("تم حذف الحساب") { api ->
        api.deleteAccount(id)
        SelectionDirective(AppSection.CHART_OF_ACCOUNTS, isDelete = true)
    }

    fun loadAccountLedger(accountId: Int, fromDate: String? = null, toDate: String? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                repository.api().getAccountLedger(
                    id = accountId,
                    fromDate = fromDate?.takeIf { it.isNotBlank() },
                    toDate = toDate?.takeIf { it.isNotBlank() }
                )
            }.onSuccess { ledger ->
                _uiState.update { it.copy(isLoading = false, accountLedger = ledger) }
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    fun dismissAccountLedger() = _uiState.update { it.copy(accountLedger = null) }

    // Manual Journal Entries
    fun saveJournalEntry(req: JournalEntrySaveRequest) = execWithSelection(
        if (req.id > 0) "تم تحديث مسودة القيد" else "تم حفظ القيد كمسودة"
    ) { api ->
        val saved = if (req.id > 0) api.updateJournalEntry(req.id, req) else api.createJournalEntry(req)
        SelectionDirective(AppSection.JOURNAL_ENTRIES, targetId = saved.id)
    }

    fun postJournalEntry(id: Int) = execWithSelection("تم ترحيل قيد اليومية وتحديث الأرصدة") { api ->
        val posted = api.postJournalEntry(id)
        SelectionDirective(AppSection.JOURNAL_ENTRIES, targetId = posted.id)
    }

    fun reverseJournalEntry(id: Int, req: ReversalRequest = ReversalRequest()) =
        execWithSelection("تم عكس القيد وإصدار قيد عكسي مرحّل") { api ->
            val reversed = api.reverseJournalEntry(id, req)
            SelectionDirective(AppSection.JOURNAL_ENTRIES, targetId = reversed.id)
        }

    fun deleteJournalEntry(id: Int) = execWithSelection("تم حذف مسودة القيد") { api ->
        api.deleteJournalEntry(id)
        SelectionDirective(AppSection.JOURNAL_ENTRIES, isDelete = true)
    }

    // Customer Receipt Vouchers
    fun saveReceiptVoucher(dto: ReceiptVoucherDto) = execWithSelection(
        if (dto.id > 0) "تم تحديث سند القبض" else "تم حفظ سند القبض كمسودة"
    ) { api ->
        val saved = if (dto.id > 0) api.updateReceiptVoucher(dto.id, dto) else api.createReceiptVoucher(dto)
        SelectionDirective(AppSection.RECEIPT_VOUCHERS, targetId = saved.id)
    }

    fun postReceiptVoucher(id: Int) = execWithSelection("تم ترحيل سند القبض وتحديث حساب العميل والصندوق") { api ->
        val posted = api.postReceiptVoucher(id)
        SelectionDirective(AppSection.RECEIPT_VOUCHERS, targetId = posted.id)
    }

    fun reverseReceiptVoucher(id: Int, req: ReversalRequest = ReversalRequest()) =
        execWithSelection("تم عكس سند القبض وتحديث الأرصدة") { api ->
            val reversed = api.reverseReceiptVoucher(id, req)
            SelectionDirective(AppSection.RECEIPT_VOUCHERS, targetId = reversed.id)
        }

    fun deleteReceiptVoucher(id: Int) = execWithSelection("تم حذف سند القبض") { api ->
        api.deleteReceiptVoucher(id)
        SelectionDirective(AppSection.RECEIPT_VOUCHERS, isDelete = true)
    }

    // Supplier & General Payment Vouchers
    fun savePaymentVoucher(dto: PaymentVoucherDto) = execWithSelection(
        if (dto.id > 0) "تم تحديث سند الصرف" else "تم حفظ سند الصرف كمسودة"
    ) { api ->
        val saved = if (dto.id > 0) api.updatePaymentVoucher(dto.id, dto) else api.createPaymentVoucher(dto)
        SelectionDirective(AppSection.PAYMENT_VOUCHERS, targetId = saved.id)
    }

    fun postPaymentVoucher(id: Int) = execWithSelection("تم ترحيل سند الصرف وتحديث الأرصدة") { api ->
        val posted = api.postPaymentVoucher(id)
        SelectionDirective(AppSection.PAYMENT_VOUCHERS, targetId = posted.id)
    }

    fun reversePaymentVoucher(id: Int, req: ReversalRequest = ReversalRequest()) =
        execWithSelection("تم عكس سند الصرف وتحديث الأرصدة") { api ->
            val reversed = api.reversePaymentVoucher(id, req)
            SelectionDirective(AppSection.PAYMENT_VOUCHERS, targetId = reversed.id)
        }

    fun deletePaymentVoucher(id: Int) = execWithSelection("تم حذف سند الصرف") { api ->
        api.deletePaymentVoucher(id)
        SelectionDirective(AppSection.PAYMENT_VOUCHERS, isDelete = true)
    }

    // Expenses
    fun saveExpense(dto: ExpenseDto) = execWithSelection(
        if (dto.id > 0) "تم تحديث المصروف" else "تم حفظ المصروف كمسودة"
    ) { api ->
        val saved = if (dto.id > 0) api.updateExpense(dto.id, dto) else api.createExpense(dto)
        SelectionDirective(AppSection.EXPENSES, targetId = saved.id)
    }

    fun postExpense(id: Int) = execWithSelection("تم ترحيل المصروف وإصدار القيد المحاسبي") { api ->
        val posted = api.postExpense(id)
        SelectionDirective(AppSection.EXPENSES, targetId = posted.id)
    }

    fun reverseExpense(id: Int, req: ReversalRequest = ReversalRequest()) =
        execWithSelection("تم عكس المصروف وإصدار القيد العكسي") { api ->
            val reversed = api.reverseExpense(id, req)
            SelectionDirective(AppSection.EXPENSES, targetId = reversed.id)
        }

    fun deleteExpense(id: Int) = execWithSelection("تم حذف المصروف") { api ->
        api.deleteExpense(id)
        SelectionDirective(AppSection.EXPENSES, isDelete = true)
    }

    // Opening Balances
    fun saveOpeningBalance(dto: OpeningBalanceBatchDto) = execWithSelection(
        if (dto.id > 0) "تم تحديث دفعة الأرصدة الافتتاحية" else "تم حفظ دفعة الأرصدة الافتتاحية كمسودة"
    ) { api ->
        val saved = if (dto.id > 0) api.updateOpeningBalance(dto.id, dto) else api.createOpeningBalance(dto)
        SelectionDirective(AppSection.OPENING_BALANCES, targetId = saved.id)
    }

    fun postOpeningBalance(id: Int) = execWithSelection("تم ترحيل الأرصدة الافتتاحية وتحديث الحسابات") { api ->
        val posted = api.postOpeningBalance(id)
        SelectionDirective(AppSection.OPENING_BALANCES, targetId = posted.id)
    }

    fun reverseOpeningBalance(id: Int, req: ReversalRequest = ReversalRequest()) =
        execWithSelection("تم عكس دفعة الأرصدة الافتتاحية") { api ->
            val reversed = api.reverseOpeningBalance(id, req)
            SelectionDirective(AppSection.OPENING_BALANCES, targetId = reversed.id)
        }

    fun deleteOpeningBalance(id: Int) = execWithSelection("تم حذف دفعة الأرصدة الافتتاحية") { api ->
        api.deleteOpeningBalance(id)
        SelectionDirective(AppSection.OPENING_BALANCES, isDelete = true)
    }

    // Fiscal Years & Financial Periods
    fun createFiscalYear(req: FiscalYearCreateRequest) = execWithSelection("تم إنشاء السنة المالية وفتراتها بنجاح") { api ->
        val created = api.createFiscalYear(req)
        SelectionDirective(AppSection.FISCAL_PERIODS, targetId = created.id)
    }

    fun loadPeriodClosePreview(periodId: Int) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                repository.api().getPeriodClosePreview(periodId)
            }.onSuccess { preview ->
                _uiState.update { it.copy(isLoading = false, periodClosePreview = preview) }
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    fun dismissPeriodClosePreview() = _uiState.update { it.copy(periodClosePreview = null) }

    fun closePeriod(periodId: Int) = execWithSelection("تم إغلاق الفترة المالية بنجاح") { api ->
        api.closeFinancialPeriod(periodId)
        _uiState.update { it.copy(periodClosePreview = null) }
        SelectionDirective(AppSection.FISCAL_PERIODS)
    }

    fun reopenPeriod(periodId: Int, reason: String) = execWithSelection("تم إعادة فتح الفترة المالية وتسجيل السبب") { api ->
        api.reopenFinancialPeriod(periodId, ReopenPeriodRequest(reason))
        SelectionDirective(AppSection.FISCAL_PERIODS)
    }

    fun closeFiscalYear(fiscalYearId: Int) = execWithSelection("تم إقفال السنة المالية وترحيل صافي الربح للأرباح المبقاة") { api ->
        val closed = api.closeFiscalYear(fiscalYearId)
        SelectionDirective(AppSection.FISCAL_PERIODS, targetId = closed.id)
    }

    // Aging & Cash/Bank Reports
    fun loadAgingReport(type: String, asOfDate: String? = null, branchId: Int? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                repository.api().getAgingReport(type, asOfDate?.takeIf { it.isNotBlank() }, branchId)
            }.onSuccess { report ->
                _uiState.update {
                    if (type.equals("supplier", true)) {
                        it.copy(isLoading = false, agingSupplierReport = report)
                    } else {
                        it.copy(isLoading = false, agingCustomerReport = report)
                    }
                }
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    fun loadCashBankSummary(fromDate: String? = null, toDate: String? = null, branchId: Int? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                repository.api().getCashBankSummary(
                    fromDate?.takeIf { it.isNotBlank() },
                    toDate?.takeIf { it.isNotBlank() },
                    branchId
                )
            }.onSuccess { summary ->
                _uiState.update { it.copy(isLoading = false, cashBankSummary = summary) }
            }.onFailure { t ->
                handleApiFailure(t)
            }
        }
    }

    // ==================== PHASE 4: DASHBOARD ANALYTICS, TAX CONFIG & REPORTS ====================

    fun loadDashboardSummary(fromDate: String?, toDate: String?, branchId: Int?) {
        val cleanFrom = fromDate?.takeIf { it.isNotBlank() }
        val cleanTo = toDate?.takeIf { it.isNotBlank() }
        _uiState.update {
            it.copy(dashboardFromDate = cleanFrom, dashboardToDate = cleanTo, dashboardBranchId = branchId, isRefreshing = true, error = null)
        }
        viewModelScope.launch {
            runCatching {
                repository.api().getDashboardSummary(fromDate = cleanFrom, toDate = cleanTo, branchId = branchId)
            }.onSuccess { summary ->
                _uiState.update { it.copy(isRefreshing = false, summary = summary) }
            }.onFailure { t ->
                handleApiFailure(t, refreshing = true)
            }
        }
    }

    fun saveTaxConfig(req: TaxConfigSaveRequest) = execWithSelection(
        if (req.id > 0) "تم تحديث إعداد الضريبة بنجاح" else "تم إضافة إعداد الضريبة بنجاح"
    ) { api ->
        val saved = if (req.id > 0) api.updateTaxConfig(req.id, req) else api.createTaxConfig(req)
        SelectionDirective(AppSection.TAX_MANAGEMENT, targetId = saved.id)
    }

    fun toggleTaxConfigActive(id: Int) = execWithSelection("تم تحديث حالة تفعيل الضريبة") { api ->
        val updated = api.toggleTaxConfigActive(id)
        SelectionDirective(AppSection.TAX_MANAGEMENT, targetId = updated.id)
    }

    fun deleteTaxConfig(id: Int) = execWithSelection("تم حذف إعداد الضريبة") { api ->
        api.deleteTaxConfig(id)
        SelectionDirective(AppSection.TAX_MANAGEMENT, isDelete = true)
    }

    fun updateReportFilter(filter: ReportFilterRequest) {
        _uiState.update { it.copy(reportFilter = filter, reportError = null) }
    }

    fun clearReportError() {
        _uiState.update { it.copy(reportError = null) }
    }

    private fun runReportFetch(block: suspend (AccountingApiService) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isReportLoading = true, reportError = null) }
            runCatching {
                block(repository.api())
            }.onSuccess {
                _uiState.update { it.copy(isReportLoading = false) }
            }.onFailure { t ->
                if (t is retrofit2.HttpException && t.code() == 401) {
                    handleApiFailure(t)
                } else {
                    _uiState.update { it.copy(isReportLoading = false, reportError = repository.parseError(t)) }
                }
            }
        }
    }

    fun loadTrialBalance(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getTrialBalanceReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId,
                accountId = filter.accountId,
                includeZeroBalances = filter.includeZeroBalances
            )
            _uiState.update { it.copy(trialBalanceReport = r) }
        }
    }

    fun loadGeneralLedger(accountId: Int, filter: ReportFilterRequest = _uiState.value.reportFilter) {
        val next = filter.copy(accountId = accountId)
        _uiState.update { it.copy(reportFilter = next) }
        runReportFetch { api ->
            val r = api.getGeneralLedgerReport(
                accountId = accountId,
                fromDate = next.fromDate?.takeIf { it.isNotBlank() },
                toDate = next.toDate?.takeIf { it.isNotBlank() },
                periodId = next.periodId,
                branchId = next.branchId,
                search = next.search?.takeIf { it.isNotBlank() },
                page = next.page,
                pageSize = next.pageSize
            )
            _uiState.update { it.copy(generalLedgerReport = r) }
        }
    }

    fun loadProfitAndLoss(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getProfitAndLossReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                compareFromDate = filter.compareFromDate?.takeIf { it.isNotBlank() },
                compareToDate = filter.compareToDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId,
                includeZeroBalances = filter.includeZeroBalances
            )
            _uiState.update { it.copy(profitAndLossReport = r) }
        }
    }

    fun loadBalanceSheet(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getBalanceSheetReport(
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId,
                includeZeroBalances = filter.includeZeroBalances
            )
            _uiState.update { it.copy(balanceSheetReport = r) }
        }
    }

    fun loadCashFlow(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getCashFlowReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId
            )
            _uiState.update { it.copy(cashFlowReport = r) }
        }
    }

    fun loadSalesReport(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getSalesReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId,
                warehouseId = filter.warehouseId,
                customerId = filter.customerId,
                productId = filter.productId,
                paymentMethod = filter.paymentMethod?.takeIf { it.isNotBlank() },
                taxConfigId = filter.taxConfigId,
                search = filter.search?.takeIf { it.isNotBlank() },
                page = filter.page,
                pageSize = filter.pageSize
            )
            _uiState.update { it.copy(salesReport = r) }
        }
    }

    fun loadPurchaseReport(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getPurchaseReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId,
                warehouseId = filter.warehouseId,
                supplierId = filter.supplierId,
                productId = filter.productId,
                paymentMethod = filter.paymentMethod?.takeIf { it.isNotBlank() },
                taxConfigId = filter.taxConfigId,
                search = filter.search?.takeIf { it.isNotBlank() },
                page = filter.page,
                pageSize = filter.pageSize
            )
            _uiState.update { it.copy(purchaseReport = r) }
        }
    }

    fun loadPartnerStatement(partnerType: String, partnerId: Int, filter: ReportFilterRequest = _uiState.value.reportFilter) {
        val next = if (partnerType == "supplier") filter.copy(supplierId = partnerId) else filter.copy(customerId = partnerId)
        _uiState.update { it.copy(reportFilter = next) }
        runReportFetch { api ->
            val r = api.getPartnerStatementReport(
                partnerType = partnerType,
                partnerId = partnerId,
                fromDate = next.fromDate?.takeIf { it.isNotBlank() },
                toDate = next.toDate?.takeIf { it.isNotBlank() },
                branchId = next.branchId
            )
            _uiState.update { it.copy(partnerStatementReport = r) }
        }
    }

    fun loadExpenseReport(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getExpenseReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                compareFromDate = filter.compareFromDate?.takeIf { it.isNotBlank() },
                compareToDate = filter.compareToDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId,
                accountId = filter.accountId,
                paymentMethod = filter.paymentMethod?.takeIf { it.isNotBlank() },
                taxConfigId = filter.taxConfigId,
                search = filter.search?.takeIf { it.isNotBlank() },
                page = filter.page,
                pageSize = filter.pageSize
            )
            _uiState.update { it.copy(expenseReport = r) }
        }
    }

    fun loadInventoryReport(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getInventoryReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                branchId = filter.branchId,
                warehouseId = filter.warehouseId,
                productId = filter.productId,
                search = filter.search?.takeIf { it.isNotBlank() }
            )
            _uiState.update { it.copy(inventoryReport = r) }
        }
    }

    fun loadTaxReport(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getTaxReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId,
                taxConfigId = filter.taxConfigId,
                currencyId = filter.currencyId,
                page = filter.page,
                pageSize = filter.pageSize
            )
            _uiState.update { it.copy(taxReport = r) }
        }
    }

    fun loadTaxReconciliation(filter: ReportFilterRequest = _uiState.value.reportFilter) {
        _uiState.update { it.copy(reportFilter = filter) }
        runReportFetch { api ->
            val r = api.getTaxReconciliationReport(
                fromDate = filter.fromDate?.takeIf { it.isNotBlank() },
                toDate = filter.toDate?.takeIf { it.isNotBlank() },
                periodId = filter.periodId,
                branchId = filter.branchId,
                currencyId = filter.currencyId
            )
            _uiState.update { it.copy(taxReconciliationReport = r) }
        }
    }

    fun exportReportCsv(uri: Uri, table: ReportExportTable) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                withContext(Dispatchers.IO) {
                    ExportManager.exportCsvToUri(getApplication(), uri, table)
                }
            }.onSuccess {
                _uiState.update { it.copy(isLoading = false, message = "تم تصدير التقرير بصيغة CSV بنجاح") }
            }.onFailure { t ->
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
            }
        }
    }

    fun exportReportExcel(uri: Uri, table: ReportExportTable) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                withContext(Dispatchers.IO) {
                    ExportManager.exportExcelToUri(getApplication(), uri, table)
                }
            }.onSuccess {
                _uiState.update { it.copy(isLoading = false, message = "تم تصدير التقرير إلى Excel بنجاح") }
            }.onFailure { t ->
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
            }
        }
    }

    fun exportReportPdf(uri: Uri, table: ReportExportTable) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                val company = generalSettings.value
                withContext(Dispatchers.IO) {
                    ExportManager.exportPdfToUri(getApplication(), uri, table, company)
                }
            }.onSuccess {
                _uiState.update { it.copy(isLoading = false, message = "تم تصدير التقرير بصيغة PDF بنجاح") }
            }.onFailure { t ->
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
            }
        }
    }

    fun printReportTable(context: Context, table: ReportExportTable) {
        runCatching {
            ExportManager.printReport(context, table, generalSettings.value)
        }.onFailure { t ->
            _uiState.update { it.copy(error = repository.parseError(t)) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        repository.localServer.stop()
    }
}
