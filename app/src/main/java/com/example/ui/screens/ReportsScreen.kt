package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.network.ReportFilterRequest
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.PermissionAction
import com.example.ui.components.AppDropdown
import com.example.ui.components.CompactDateTimeField
import com.example.ui.components.CompactTextField
import com.example.ui.components.EmptySelectionHint
import com.example.ui.components.StatusBadge
import com.example.ui.components.fmtMoney
import com.example.ui.hasPermission
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.PrintHelper
import com.example.util.ReportExportTable

@Composable
fun ReportsScreen(state: AccountingUiState, vm: AccountingViewModel, activeSection: AppSection) {
    val context = LocalContext.current
    val canPrint = state.currentUser?.hasPermission(activeSection, PermissionAction.PRINT) ?: true

    var pendingExportTable by remember { mutableStateOf<ReportExportTable?>(null) }

    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val table = pendingExportTable
        if (uri != null && table != null) vm.exportReportCsv(uri, table)
    }
    val excelLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.ms-excel")) { uri ->
        val table = pendingExportTable
        if (uri != null && table != null) vm.exportReportExcel(uri, table)
    }
    val pdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val table = pendingExportTable
        if (uri != null && table != null) vm.exportReportPdf(uri, table)
    }

    val startCsv: (ReportExportTable) -> Unit = { t ->
        pendingExportTable = t
        csvLauncher.launch("${t.title.replace(' ', '_')}.csv")
    }
    val startExcel: (ReportExportTable) -> Unit = { t ->
        pendingExportTable = t
        excelLauncher.launch("${t.title.replace(' ', '_')}.xls")
    }
    val startPdf: (ReportExportTable) -> Unit = { t ->
        pendingExportTable = t
        pdfLauncher.launch("${t.title.replace(' ', '_')}.pdf")
    }
    val startPrint: (ReportExportTable) -> Unit = { t ->
        vm.printReportTable(context, t)
    }

    var filter by remember(state.reportFilter) { mutableStateOf(state.reportFilter) }

    fun applyFilterAndReload(next: ReportFilterRequest) {
        filter = next
        vm.updateReportFilter(next)
        when (activeSection) {
            AppSection.REPORTS_FINANCIAL -> {
                vm.loadTrialBalance(next)
                vm.loadProfitAndLoss(next)
                vm.loadBalanceSheet(next)
                vm.loadCashFlow(next)
            }
            AppSection.REPORTS_SALES -> vm.loadSalesReport(next)
            AppSection.REPORTS_PURCHASES -> vm.loadPurchaseReport(next)
            AppSection.REPORTS_EXPENSES -> vm.loadExpenseReport(next)
            AppSection.REPORTS_PRODUCTS -> vm.loadInventoryReport(next)
            AppSection.REPORTS_TAX -> {
                vm.loadTaxReport(next)
                vm.loadTaxReconciliation(next)
            }
            AppSection.REPORTS_CUSTOMERS -> next.customerId?.let { vm.loadPartnerStatement("customer", it, next) }
            AppSection.REPORTS_SUPPLIERS -> next.supplierId?.let { vm.loadPartnerStatement("supplier", it, next) }
            else -> Unit
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (activeSection != AppSection.REPORTS_AGING) {
            ReportSharedFilterBar(
                state = state,
                filter = filter,
                showWarehouse = activeSection == AppSection.REPORTS_PRODUCTS || activeSection == AppSection.REPORTS_SALES || activeSection == AppSection.REPORTS_PURCHASES,
                showSearch = activeSection != AppSection.REPORTS_TAX,
                onApply = { applyFilterAndReload(it) }
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeSection) {
                AppSection.REPORTS_FINANCIAL -> FinancialReportsTab(
                    state = state, vm = vm, filter = filter,
                    onFilterChange = { filter = it },
                    canPrint = canPrint,
                    onExportCsv = startCsv, onExportExcel = startExcel, onExportPdf = startPdf, onPrint = startPrint
                )
                AppSection.REPORTS_SALES -> SalesReportTab(
                    state = state, vm = vm, filter = filter,
                    onFilterChange = { filter = it },
                    canPrint = canPrint,
                    onExportCsv = startCsv, onExportExcel = startExcel, onExportPdf = startPdf, onPrint = startPrint
                )
                AppSection.REPORTS_PURCHASES -> PurchaseReportTab(
                    state = state, vm = vm, filter = filter,
                    onFilterChange = { filter = it },
                    canPrint = canPrint,
                    onExportCsv = startCsv, onExportExcel = startExcel, onExportPdf = startPdf, onPrint = startPrint
                )
                AppSection.REPORTS_CUSTOMERS -> PartnerStatementTab(
                    partnerType = "customer", state = state, vm = vm, filter = filter,
                    canPrint = canPrint,
                    onExportCsv = startCsv, onExportExcel = startExcel, onExportPdf = startPdf, onPrint = startPrint
                )
                AppSection.REPORTS_SUPPLIERS -> PartnerStatementTab(
                    partnerType = "supplier", state = state, vm = vm, filter = filter,
                    canPrint = canPrint,
                    onExportCsv = startCsv, onExportExcel = startExcel, onExportPdf = startPdf, onPrint = startPrint
                )
                AppSection.REPORTS_EXPENSES -> ExpenseReportTab(
                    state = state, vm = vm, filter = filter,
                    onFilterChange = { filter = it },
                    canPrint = canPrint,
                    onExportCsv = startCsv, onExportExcel = startExcel, onExportPdf = startPdf, onPrint = startPrint
                )
                AppSection.REPORTS_PRODUCTS -> InventoryReportTab(
                    state = state, vm = vm, filter = filter,
                    canPrint = canPrint,
                    onExportCsv = startCsv, onExportExcel = startExcel, onExportPdf = startPdf, onPrint = startPrint
                )
                AppSection.REPORTS_TAX -> TaxReportsTab(
                    state = state, vm = vm, filter = filter,
                    canPrint = canPrint,
                    onExportCsv = startCsv, onExportExcel = startExcel, onExportPdf = startPdf, onPrint = startPrint
                )
                AppSection.REPORTS_AGING -> AgingAndCashBankPane(state, vm, canPrint)
                else -> EmptySelectionHint("اختر تقريراً من القائمة الجانبية.")
            }
        }
    }
}

@Composable
private fun ReportSharedFilterBar(
    state: AccountingUiState,
    filter: ReportFilterRequest,
    showWarehouse: Boolean,
    showSearch: Boolean,
    onApply: (ReportFilterRequest) -> Unit
) {
    var fromDate by remember(filter.fromDate) { mutableStateOf(filter.fromDate ?: "") }
    var toDate by remember(filter.toDate) { mutableStateOf(filter.toDate ?: "") }
    var search by remember(filter.search) { mutableStateOf(filter.search ?: "") }
    var periodId by remember(filter.periodId) { mutableStateOf(filter.periodId) }
    var branchId by remember(filter.branchId) { mutableStateOf(filter.branchId) }
    var warehouseId by remember(filter.warehouseId) { mutableStateOf(filter.warehouseId) }

    val canFilterBranch = state.currentUser?.branchId == null && state.branches.size > 1
    val periods = remember(state.fiscalYears) { state.fiscalYears.flatMap { it.periods } }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                CompactDateTimeField(
                    value = fromDate,
                    onValueChange = { fromDate = it },
                    label = "من تاريخ",
                    includeTime = false,
                    allowClear = true,
                    modifier = Modifier.weight(1f)
                )
                CompactDateTimeField(
                    value = toDate,
                    onValueChange = { toDate = it },
                    label = "إلى تاريخ",
                    includeTime = false,
                    allowClear = true,
                    modifier = Modifier.weight(1f)
                )
                if (periods.isNotEmpty()) {
                    AppDropdown(
                        label = "الفترة",
                        selectedText = periods.firstOrNull { it.id == periodId }?.name ?: "مخصص",
                        options = listOf<Int?>(null) + periods.map { it.id },
                        optionLabel = { pid ->
                            if (pid == null) "مخصص"
                            else periods.firstOrNull { it.id == pid }?.name ?: ""
                        },
                        onSelect = { pid ->
                            periodId = pid
                            periods.firstOrNull { it.id == pid }?.let { p ->
                                fromDate = p.startDate
                                toDate = p.endDate
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (canFilterBranch || showWarehouse || showSearch) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                    if (canFilterBranch) {
                        AppDropdown(
                            label = "الفرع",
                            selectedText = state.branches.firstOrNull { it.id == branchId }?.name ?: "كل الفروع",
                            options = listOf<Int?>(null) + state.branches.map { it.id },
                            optionLabel = { id -> if (id == null) "كل الفروع" else state.branches.firstOrNull { it.id == id }?.name ?: "" },
                            onSelect = { branchId = it },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (showWarehouse) {
                        AppDropdown(
                            label = "المستودع",
                            selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "الكل",
                            options = listOf<Int?>(null) + state.warehouses.map { it.id },
                            optionLabel = { id -> if (id == null) "الكل" else state.warehouses.firstOrNull { it.id == id }?.name ?: "" },
                            onSelect = { warehouseId = it },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (showSearch) {
                        CompactTextField(
                            value = search,
                            onValueChange = { search = it },
                            label = "بحث",
                            modifier = Modifier.weight(1.2f)
                        )
                    }
                    Button(
                        onClick = {
                            onApply(
                                filter.copy(
                                    fromDate = fromDate.ifBlank { null },
                                    toDate = toDate.ifBlank { null },
                                    periodId = periodId,
                                    branchId = branchId,
                                    warehouseId = warehouseId,
                                    search = search.trim().ifBlank { null },
                                    page = 1
                                )
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("report_apply_filters_button")
                    ) { Text("عرض") }
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(
                        onClick = {
                            onApply(
                                filter.copy(
                                    fromDate = fromDate.ifBlank { null },
                                    toDate = toDate.ifBlank { null },
                                    periodId = periodId,
                                    page = 1
                                )
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("report_apply_filters_button")
                    ) { Text("عرض التقرير") }
                }
            }
        }
    }
}

@Composable
fun ReportExportActionRow(
    title: String,
    canPrint: Boolean,
    exportTable: ReportExportTable?,
    onRefresh: () -> Unit,
    onExportCsv: (ReportExportTable) -> Unit,
    onExportExcel: (ReportExportTable) -> Unit,
    onExportPdf: (ReportExportTable) -> Unit,
    onPrint: (ReportExportTable) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = onRefresh, modifier = Modifier.size(48.dp).testTag("report_refresh_button")) {
                Icon(Icons.Filled.Refresh, contentDescription = "تحديث التقرير")
            }
        }
        if (canPrint && exportTable != null) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { onExportPdf(exportTable) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("report_export_pdf")
                ) {
                    Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("PDF")
                }
                OutlinedButton(
                    onClick = { onExportExcel(exportTable) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("report_export_excel")
                ) {
                    Icon(Icons.Filled.TableChart, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Excel")
                }
                OutlinedButton(
                    onClick = { onExportCsv(exportTable) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("report_export_csv")
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("CSV")
                }
                FilledTonalButton(
                    onClick = { onPrint(exportTable) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("report_print_button")
                ) {
                    Icon(Icons.Filled.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("طباعة")
                }
            }
        }
    }
}

@Composable
fun ReportStatusBanner(isLoading: Boolean, error: String?, onRetry: () -> Unit) {
    if (isLoading) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    if (!error.isNullOrBlank()) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(error, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onRetry, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                    Text("إعادة المحاولة")
                }
            }
        }
    }
}

@Composable
fun PaginationBar(page: Int, pageSize: Int, totalRows: Int, onPageChange: (Int) -> Unit) {
    val totalPages = ((totalRows + pageSize - 1) / pageSize).coerceAtLeast(1)
    if (totalPages <= 1) return
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedButton(
            onClick = { onPageChange((page - 1).coerceAtLeast(1)) },
            enabled = page > 1,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) { Text("السابق") }
        Text("صفحة $page من $totalPages ($totalRows)", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily)
        OutlinedButton(
            onClick = { onPageChange((page + 1).coerceAtMost(totalPages)) },
            enabled = page < totalPages,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) { Text("التالي") }
    }
}

@Composable
private fun AgingAndCashBankPane(state: AccountingUiState, vm: AccountingViewModel, canPrint: Boolean) {
    val context = LocalContext.current
    var agingTab by remember { mutableIntStateOf(0) }
    var asOfDate by remember { mutableStateOf("") }
    var cbFromDate by remember { mutableStateOf("") }
    var cbToDate by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TabRow(selectedTabIndex = agingTab) {
            Tab(selected = agingTab == 0, onClick = { agingTab = 0 }, text = { Text("أعمار ديون العملاء") })
            Tab(selected = agingTab == 1, onClick = { agingTab = 1 }, text = { Text("أعمار ذمم الموردين") })
            Tab(selected = agingTab == 2, onClick = { agingTab = 2 }, text = { Text("ملخص النقدية والبنوك") })
        }

        val defaultCurCode = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault }?.code.orEmpty() }
        when (agingTab) {
            0, 1 -> {
                val isSupplier = agingTab == 1
                val report = if (isSupplier) state.agingSupplierReport else state.agingCustomerReport
                val baseCur = report?.baseCurrencyCode?.takeIf { it.isNotBlank() } ?: defaultCurCode
                val curSuffix = if (baseCur.isNotBlank()) " $baseCur" else ""
                ReportHeaderBar(
                    title = buildString {
                        append(if (isSupplier) "تقرير أعمار ذمم الموردين" else "تقرير أعمار ديون العملاء")
                        if (baseCur.isNotBlank()) append(" ($baseCur)")
                    },
                    onPrint = if (canPrint && report != null) {
                        {
                            val hasCredit = report.totalCreditBalance > 0.0
                            val headers = if (hasCredit) {
                                listOf("الاسم", "0-30 يوم", "31-60 يوم", "61-90 يوم", "+90 يوم", "الإجمالي", "رصيد دائن")
                            } else {
                                listOf("الاسم", "0-30 يوم", "31-60 يوم", "61-90 يوم", "+90 يوم", "الإجمالي")
                            }
                            val html = PrintHelper.buildReportHtml(
                                title = if (isSupplier) "أعمار ذمم الموردين (${report.asOfDate})" else "أعمار ديون العملاء (${report.asOfDate})",
                                headers = headers,
                                rows = report.rows.map {
                                    val baseRow = listOf(it.entityName, fmtMoney(it.current0To30), fmtMoney(it.days31To60), fmtMoney(it.days61To90), fmtMoney(it.over90Days), fmtMoney(it.totalOutstanding))
                                    if (hasCredit) baseRow + fmtMoney(it.creditBalance) else baseRow
                                },
                                summaryPairs = buildList {
                                    add("0-30 يوم" to fmtMoney(report.total0To30))
                                    add("31-60 يوم" to fmtMoney(report.total31To60))
                                    add("61-90 يوم" to fmtMoney(report.total61To90))
                                    add("+90 يوم" to fmtMoney(report.totalOver90))
                                    add("الإجمالي" to "${fmtMoney(report.grandTotal)}$curSuffix")
                                    if (hasCredit) {
                                        add("أرصدة دائنة منفصلة" to "${fmtMoney(report.totalCreditBalance)}$curSuffix")
                                    }
                                }
                            )
                            PrintHelper.printHtml(context, if (isSupplier) "أعمار_الموردين" else "أعمار_العملاء", html)
                        }
                    } else null
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                    CompactDateTimeField(asOfDate, { asOfDate = it }, "كما في تاريخ", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                    Button(
                        onClick = { vm.loadAgingReport(if (isSupplier) "supplier" else "customer", asOfDate) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("تحديث") }
                }
                if (report == null) {
                    EmptySelectionHint("اضغط تحديث لعرض تقرير أعمار الديون.")
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SummaryStatPill("0-30", fmtMoney(report.total0To30), CreditGreen, Modifier.weight(1f))
                        SummaryStatPill("31-60", fmtMoney(report.total31To60), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                        SummaryStatPill("61-90", fmtMoney(report.total61To90), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                        SummaryStatPill("+90", fmtMoney(report.totalOver90), DebitCrimson, Modifier.weight(1f))
                    }
                    if (report.totalCreditBalance > 0.0) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SummaryStatPill(
                                "إجمالي المستحق",
                                "${fmtMoney(report.grandTotal)}$curSuffix",
                                MaterialTheme.colorScheme.primary,
                                Modifier.weight(1f)
                            )
                            SummaryStatPill(
                                "أرصدة دائنة منفصلة",
                                "${fmtMoney(report.totalCreditBalance)}$curSuffix",
                                CreditGreen,
                                Modifier.weight(1f).testTag("aging_total_credit_balance")
                            )
                        }
                    }
                    if (report.rows.isEmpty()) {
                        EmptySelectionHint("لا توجد ذمم مفتوحة حتى تاريخ ${report.asOfDate}.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                            items(report.rows, key = { it.entityId }) { row ->
                                val creditSuffix = if (row.creditBalance > 0.0) " • رصيد دائن: ${fmtMoney(row.creditBalance)}$curSuffix" else ""
                                val badgeText = when {
                                    row.over90Days > 0 -> "متأخر +90"
                                    row.totalOutstanding <= 0.0 && row.creditBalance > 0.0 -> "رصيد دائن"
                                    else -> "قائم"
                                }
                                ReportRowCard(
                                    title = row.entityName,
                                    subtitle = "0-30: ${fmtMoney(row.current0To30)} • 31-60: ${fmtMoney(row.days31To60)} • 61-90: ${fmtMoney(row.days61To90)} • +90: ${fmtMoney(row.over90Days)}$creditSuffix",
                                    amount = "${fmtMoney(row.totalOutstanding)}$curSuffix",
                                    badge = badgeText,
                                    positive = row.over90Days <= 0.0
                                )
                            }
                        }
                    }
                }
            }
            else -> {
                val cb = state.cashBankSummary
                val curSuffix = if (defaultCurCode.isNotBlank()) " $defaultCurCode" else ""
                ReportHeaderBar(
                    title = "ملخص حركة الصناديق والبنوك",
                    onPrint = if (canPrint && cb != null) {
                        {
                            val html = PrintHelper.buildReportHtml(
                                title = "تقرير حركة النقدية والبنوك",
                                headers = listOf("الرمز", "الحساب", "الوارد", "المنصرف", "الرصيد الصافي"),
                                rows = cb.accounts.map {
                                    listOf(it.accountCode, it.accountName, fmtMoney(it.inflowTotal), fmtMoney(it.outflowTotal), fmtMoney(it.netBalance))
                                },
                                summaryPairs = listOf(
                                    "إجمالي الوارد" to fmtMoney(cb.totalInflow),
                                    "إجمالي المنصرف" to fmtMoney(cb.totalOutflow),
                                    "صافي السيولة" to "${fmtMoney(cb.totalNetBalance)}$curSuffix"
                                )
                            )
                            PrintHelper.printHtml(context, "حركة_النقدية_والبنوك", html)
                        }
                    } else null
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                    CompactDateTimeField(cbFromDate, { cbFromDate = it }, "من تاريخ", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                    CompactDateTimeField(cbToDate, { cbToDate = it }, "إلى تاريخ", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                    Button(
                        onClick = { vm.loadCashBankSummary(cbFromDate, cbToDate) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("تحديث") }
                }
                if (cb == null) {
                    EmptySelectionHint("اضغط تحديث لعرض حركة النقدية والبنوك.")
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("إجمالي الوارد", fmtMoney(cb.totalInflow), CreditGreen, Modifier.weight(1f))
                        SummaryStatPill("إجمالي المنصرف", fmtMoney(cb.totalOutflow), DebitCrimson, Modifier.weight(1f))
                        SummaryStatPill("صافي السيولة", fmtMoney(cb.totalNetBalance), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                    }
                    if (cb.accounts.isEmpty()) {
                        EmptySelectionHint("لا توجد حسابات نقدية أو بنكية مسجلة.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                            items(cb.accounts, key = { it.accountId }) { acc ->
                                ReportRowCard(
                                    title = "${acc.accountCode} - ${acc.accountName}",
                                    subtitle = "وارد: ${fmtMoney(acc.inflowTotal)} • منصرف: ${fmtMoney(acc.outflowTotal)}",
                                    amount = "${fmtMoney(acc.netBalance)}$curSuffix",
                                    badge = if (acc.netBalance >= 0) "موجب" else "مكشوف",
                                    positive = acc.netBalance >= 0
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ReportHeaderBar(title: String, onPrint: (() -> Unit)?) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (onPrint != null) {
            Button(onClick = onPrint, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                Icon(Icons.Filled.Print, contentDescription = "طباعة", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("طباعة PDF")
            }
        }
    }
}

@Composable
fun ReportRowCard(title: String, subtitle: String, amount: String, badge: String, positive: Boolean) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(amount, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                StatusBadge(badge, positive)
            }
        }
    }
}

@Composable
fun SummaryStatPill(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            Text(value, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = color, maxLines = 1)
        }
    }
}
