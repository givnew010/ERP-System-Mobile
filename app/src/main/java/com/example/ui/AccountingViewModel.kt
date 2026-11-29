package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.network.*
import com.example.data.server.ApiRequestLog
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class AccountingUiState(
    val currentUser: UserDto? = null,
    val activeSection: AppSection = AppSection.DASHBOARD,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val summary: DashboardSummaryDto? = null,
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
    val financialReport: FinancialReportDto? = null,
    val auditLogs: List<AuditLogDto> = emptyList(),
    val statementLines: List<JournalLineDto> = emptyList(),
    val statementTitle: String? = null
)

class AccountingViewModel(application: Application) : AndroidViewModel(application) {
    val repository = AccountingRepository(application)

    private val _uiState = MutableStateFlow(AccountingUiState())
    val uiState: StateFlow<AccountingUiState> = _uiState.asStateFlow()

    val apiMode: StateFlow<String> = repository.apiModeFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), "local"
    )
    val customUrl: StateFlow<String> = repository.customUrlFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), "http://10.0.2.2:3000/api/v1/"
    )
    val serverRunning: StateFlow<Boolean> = repository.serverRunningFlow
    val apiLogs: StateFlow<List<ApiRequestLog>> = repository.apiLogsFlow
    val localServerUrl: String get() = repository.localServer.baseUrl

    fun clearBanner() {
        _uiState.update { it.copy(message = null, error = null) }
    }

    fun selectSection(section: AppSection) {
        _uiState.update { it.copy(activeSection = section, message = null, error = null) }
    }

    fun login(username: String, password: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                val resp = repository.api().login(LoginRequest(username.trim(), password))
                _uiState.update { it.copy(currentUser = resp.user, isLoading = false, message = "مرحباً ${resp.user.name}") }
                refreshAll()
            }.onFailure { t ->
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
            }
        }
    }

    fun logout() {
        _uiState.update { AccountingUiState(currentUser = null) }
    }

    fun refreshAll() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            runCatching {
                val api = repository.api()
                val summary = api.getDashboardSummary()
                val branches = api.getBranches()
                val warehouses = api.getWarehouses()
                val categories = api.getCategories()
                val units = api.getUnits()
                val currencies = api.getCurrencies()
                val users = api.getUsers()
                val products = api.getProducts()
                val customers = api.getCustomers()
                val suppliers = api.getSuppliers()
                val sales = api.getSalesInvoices()
                val salesRet = api.getSalesReturns()
                val purchases = api.getPurchaseInvoices()
                val purchaseRet = api.getPurchaseReturns()
                val adjustments = api.getInventoryAdjustments()
                val movements = api.getStockMovements()
                val financial = api.getFinancialReport()
                val journals = api.getJournalEntries()
                val audits = api.getAuditLogs()

                _uiState.update {
                    it.copy(
                        isRefreshing = false,
                        summary = summary,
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
                        accounts = financial.trialBalance,
                        financialReport = financial,
                        journalEntries = journals,
                        auditLogs = audits
                    )
                }
            }.onFailure { t ->
                _uiState.update { it.copy(isRefreshing = false, error = repository.parseError(t)) }
            }
        }
    }

    private fun exec(successMsg: String, block: suspend (AccountingApiService) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, message = null) }
            runCatching {
                block(repository.api())
            }.onSuccess {
                _uiState.update { it.copy(isLoading = false, message = successMsg) }
                refreshAll()
            }.onFailure { t ->
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
            }
        }
    }

    // Customers
    fun saveCustomer(dto: CustomerDto) = exec("تم حفظ بيانات العميل بنجاح") { api ->
        if (dto.id > 0) api.updateCustomer(dto.id, dto) else api.createCustomer(dto)
    }
    fun deleteCustomer(id: Int) = exec("تم حذف العميل") { it.deleteCustomer(id) }
    fun importCustomers(rows: List<CustomerDto>) = exec("تم استيراد ${rows.size} عميل") {
        it.importCustomers(ImportCustomersRequest(rows))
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
    fun saveSupplier(dto: SupplierDto) = exec("تم حفظ بيانات المورد بنجاح") { api ->
        if (dto.id > 0) api.updateSupplier(dto.id, dto) else api.createSupplier(dto)
    }
    fun deleteSupplier(id: Int) = exec("تم حذف المورد") { it.deleteSupplier(id) }
    fun importSuppliers(rows: List<SupplierDto>) = exec("تم استيراد ${rows.size} مورد") {
        it.importSuppliers(ImportSuppliersRequest(rows))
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
    fun saveCategory(dto: CategoryDto) = exec("تم حفظ التصنيف") { api ->
        if (dto.id > 0) api.updateCategory(dto.id, dto) else api.createCategory(dto)
    }
    fun deleteCategory(id: Int) = exec("تم حذف التصنيف") { it.deleteCategory(id) }

    fun saveUnit(dto: UnitDto) = exec("تم حفظ الوحدة") { api ->
        if (dto.id > 0) api.updateUnit(dto.id, dto) else api.createUnit(dto)
    }
    fun deleteUnit(id: Int) = exec("تم حذف الوحدة") { it.deleteUnit(id) }

    // Products
    fun saveProduct(dto: ProductDto) = exec("تم حفظ المنتج ووحداته بنجاح") { api ->
        if (dto.id > 0) api.updateProduct(dto.id, dto) else api.createProduct(dto)
    }
    fun deleteProduct(id: Int) = exec("تم حذف المنتج") { it.deleteProduct(id) }
    fun importProducts(rows: List<ProductDto>) = exec("تم استيراد ${rows.size} منتج") {
        it.importProducts(ImportProductsRequest(rows))
    }

    // Sales Invoices & Returns
    fun saveSalesInvoice(dto: SalesInvoiceDto) = exec("تم حفظ فاتورة المبيعات كمسودة") { api ->
        if (dto.id > 0) api.updateSalesInvoice(dto.id, dto) else api.createSalesInvoice(dto)
    }
    fun postSalesInvoice(id: Int) = exec("تم ترحيل فاتورة المبيعات وتحديث المخزون والقيود") {
        it.postSalesInvoice(id)
    }
    fun deleteSalesInvoice(id: Int) = exec("تم حذف فاتورة المبيعات") { it.deleteSalesInvoice(id) }

    fun saveSalesReturn(dto: SalesReturnDto) = exec("تم حفظ مردود المبيعات") { it.createSalesReturn(dto) }
    fun postSalesReturn(id: Int) = exec("تم ترحيل مردود المبيعات") { it.postSalesReturn(id) }
    fun deleteSalesReturn(id: Int) = exec("تم حذف مردود المبيعات") { it.deleteSalesReturn(id) }

    // Purchase Invoices & Returns
    fun savePurchaseInvoice(dto: PurchaseInvoiceDto) = exec("تم حفظ فاتورة المشتريات كمسودة") { api ->
        if (dto.id > 0) api.updatePurchaseInvoice(dto.id, dto) else api.createPurchaseInvoice(dto)
    }
    fun postPurchaseInvoice(id: Int) = exec("تم ترحيل فاتورة المشتريات وتحديث المخزون والقيود") {
        it.postPurchaseInvoice(id)
    }
    fun deletePurchaseInvoice(id: Int) = exec("تم حذف فاتورة المشتريات") { it.deletePurchaseInvoice(id) }

    fun savePurchaseReturn(dto: PurchaseReturnDto) = exec("تم حفظ مردود المشتريات") { it.createPurchaseReturn(dto) }
    fun postPurchaseReturn(id: Int) = exec("تم ترحيل مردود المشتريات") { it.postPurchaseReturn(id) }
    fun deletePurchaseReturn(id: Int) = exec("تم حذف مردود المشتريات") { it.deletePurchaseReturn(id) }

    // Inventory Count
    fun postInventoryAdjustment(dto: InventoryAdjustmentDto) = exec("تم اعتماد الجرد المخزني وإصدار قيد التسوية") {
        it.createInventoryAdjustment(dto)
    }

    // Settings
    fun saveBranch(dto: BranchDto) = exec("تم حفظ الفرع") { api ->
        if (dto.id > 0) api.updateBranch(dto.id, dto) else api.createBranch(dto)
    }
    fun deleteBranch(id: Int) = exec("تم حذف الفرع") { it.deleteBranch(id) }

    fun saveWarehouse(dto: WarehouseDto) = exec("تم حفظ المستودع") { api ->
        if (dto.id > 0) api.updateWarehouse(dto.id, dto) else api.createWarehouse(dto)
    }
    fun deleteWarehouse(id: Int) = exec("تم حذف المستودع") { it.deleteWarehouse(id) }

    fun saveCurrency(dto: CurrencyDto) = exec("تم حفظ العملة") { api ->
        if (dto.id > 0) api.updateCurrency(dto.id, dto) else api.createCurrency(dto)
    }
    fun deleteCurrency(id: Int) = exec("تم حذف العملة") { it.deleteCurrency(id) }

    fun createUser(req: UserCreateRequest) = exec("تم إضافة المستخدم بنجاح") { it.createUser(req) }
    fun deleteUser(id: Int) = exec("تم حذف المستخدم") { it.deleteUser(id) }

    fun updateApiConfig(mode: String, url: String) {
        viewModelScope.launch {
            repository.setApiConfig(mode, url)
            _uiState.update { it.copy(message = "تم تحديث إعدادات الاتصال بالخادم") }
            refreshAll()
        }
    }

    override fun onCleared() {
        super.onCleared()
        repository.localServer.stop()
    }
}
