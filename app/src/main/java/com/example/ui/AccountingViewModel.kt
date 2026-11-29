package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppGeneralSettings
import com.example.data.network.*
import com.example.util.PrintHelper
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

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
        _uiState.update { AccountingUiState(currentUser = null) }
    }

    fun refreshNextNumbers() {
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
                _uiState.update { it.copy(isRefreshing = false, error = repository.parseError(t)) }
            }
        }
    }

    private suspend fun fetchAndPublishAll(
        successMsg: String? = null,
        directive: SelectionDirective? = null
    ) {
        val api = repository.api()
        val summary = api.getDashboardSummary()
        val nextNumbers = api.getNextNumbers()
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
                accounts = financial.trialBalance,
                financialReport = financial,
                journalEntries = journals,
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
                _uiState.update { it.copy(isLoading = false, error = repository.parseError(t)) }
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

    // Inventory Count
    fun postInventoryAdjustment(dto: InventoryAdjustmentDto) = execWithSelection("تم اعتماد الجرد المخزني وإصدار قيد التسوية") { api ->
        val saved = api.createInventoryAdjustment(dto)
        SelectionDirective(AppSection.INVENTORY_COUNT, targetId = saved.id)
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

    fun updateApiConfig(mode: String, url: String) {
        viewModelScope.launch {
            repository.setApiConfig(mode, url)
            _uiState.update { it.copy(message = "تم تحديث إعدادات الاتصال بالخادم") }
            refreshAll()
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

    override fun onCleared() {
        super.onCleared()
        repository.localServer.stop()
    }
}
