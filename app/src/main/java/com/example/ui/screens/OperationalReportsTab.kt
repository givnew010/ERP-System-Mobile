package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.network.GroupSummaryRowDto
import com.example.data.network.ReportFilterRequest
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.util.ExportManager
import com.example.util.ReportExportTable
import java.util.Locale

@Composable
fun SalesReportTab(
    state: AccountingUiState,
    vm: AccountingViewModel,
    filter: ReportFilterRequest,
    onFilterChange: (ReportFilterRequest) -> Unit,
    canPrint: Boolean,
    onExportCsv: (ReportExportTable) -> Unit,
    onExportExcel: (ReportExportTable) -> Unit,
    onExportPdf: (ReportExportTable) -> Unit,
    onPrint: (ReportExportTable) -> Unit
) {
    var groupMode by remember { mutableStateOf("invoices") } // invoices | byDate | byCustomer | byProduct | byBranch | byPaymentMethod
    var customerId by remember { mutableStateOf(filter.customerId) }
    var paymentMethod by remember { mutableStateOf(filter.paymentMethod) }

    LaunchedEffect(Unit) {
        if (state.salesReport == null) vm.loadSalesReport(filter)
    }

    val report = state.salesReport
    val defaultCurCode = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault }?.code.orEmpty() }
    val baseCur = report?.baseCurrencyCode?.takeIf { it.isNotBlank() } ?: defaultCurCode
    val curSuffix = if (baseCur.isNotBlank()) " $baseCur" else ""
    val exportTable = remember(report) { report?.let { ExportManager.fromSalesReport(it) } }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportExportActionRow(
            title = buildString {
                append("تقرير المبيعات التحليلي (${report?.totalInvoices ?: 0} فاتورة)")
                if (baseCur.isNotBlank()) append(" • $baseCur")
            },
            canPrint = canPrint,
            exportTable = exportTable,
            onRefresh = {
                val next = filter.copy(customerId = customerId, paymentMethod = paymentMethod, page = 1)
                onFilterChange(next)
                vm.loadSalesReport(next)
            },
            onExportCsv = onExportCsv,
            onExportExcel = onExportExcel,
            onExportPdf = onExportPdf,
            onPrint = onPrint
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            SearchableDropdown(
                label = "العميل",
                selectedText = state.customers.firstOrNull { it.id == customerId }?.name ?: "جميع العملاء",
                options = listOf<Int?>(null) + state.customers.map { it.id },
                optionLabel = { id -> if (id == null) "جميع العملاء" else state.customers.firstOrNull { it.id == id }?.name ?: "" },
                onSelect = { id ->
                    customerId = id
                    val next = filter.copy(customerId = id, paymentMethod = paymentMethod, page = 1)
                    onFilterChange(next)
                    vm.loadSalesReport(next)
                },
                modifier = Modifier.weight(1.2f)
            )
            AppDropdown(
                label = "طريقة الدفع",
                selectedText = paymentMethod?.let(::paymentFilterLabel) ?: "الكل",
                options = listOf<String?>(null, "cash", "credit", "transfer"),
                optionLabel = { it?.let(::paymentFilterLabel) ?: "الكل" },
                onSelect = { pm ->
                    paymentMethod = pm
                    val next = filter.copy(customerId = customerId, paymentMethod = pm, page = 1)
                    onFilterChange(next)
                    vm.loadSalesReport(next)
                },
                modifier = Modifier.weight(0.9f)
            )
        }

        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "invoices" to "الفواتير",
                "byDate" to "حسب التاريخ",
                "byCustomer" to "حسب العميل",
                "byProduct" to "حسب الصنف",
                "byBranch" to "حسب الفرع",
                "byPaymentMethod" to "حسب الدفع"
            ).forEach { (key, label) ->
                FilterChip(selected = groupMode == key, onClick = { groupMode = key }, label = { Text(label) })
            }
        }

        ReportStatusBanner(state.isReportLoading, state.reportError, onRetry = { vm.loadSalesReport(filter) })

        if (report == null) {
            EmptySelectionHint("اضغط تحديث لعرض تقرير المبيعات.")
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SummaryStatPill("إجمالي المبيعات", fmtMoney(report.grossSales), InfoBlue, Modifier.weight(1f))
                SummaryStatPill("المرتجعات", fmtMoney(report.totalReturns), DraftAmber, Modifier.weight(1f))
                SummaryStatPill("الضريبة", fmtMoney(report.totalTax), EmeraldPrimary, Modifier.weight(1f))
                SummaryStatPill("صافي المبيعات", fmtMoney(report.netSales), CreditGreen, Modifier.weight(1f))
            }

            when (groupMode) {
                "invoices" -> {
                    if (report.rows.isEmpty()) {
                        EmptySelectionHint("لا توجد فواتير مبيعات مطابقة للفلاتر.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(report.rows, key = { it.id }) { r ->
                                val creditNote = if (r.creditBalance > 0.0) " • رصيد دائن: ${fmtMoney(r.creditBalance)}$curSuffix" else ""
                                val badgeText = when {
                                    r.outstandingAmount > 0.0 -> "متبقي ${fmtMoney(r.outstandingAmount)}"
                                    r.creditBalance > 0.0 -> "دائن ${fmtMoney(r.creditBalance)}"
                                    else -> "مسددة"
                                }
                                ReportRowCard(
                                    title = "فاتورة #${r.invoiceNo} - ${r.customerName}",
                                    subtitle = "${r.date} • ${paymentFilterLabel(r.paymentType)} • خاضع: ${fmtMoney(r.taxableAmount)} • ضريبة: ${fmtMoney(r.taxAmount)}$creditNote",
                                    amount = "${fmtMoney(r.netAmount)}$curSuffix",
                                    badge = badgeText,
                                    positive = r.outstandingAmount <= 0.0
                                )
                            }
                        }
                        PaginationBar(report.page, report.pageSize, report.totalRows) { p ->
                            vm.loadSalesReport(filter.copy(page = p))
                        }
                    }
                }
                else -> {
                    val grouped = when (groupMode) {
                        "byDate" -> report.byDate
                        "byCustomer" -> report.byCustomer
                        "byProduct" -> report.byProduct
                        "byBranch" -> report.byBranch
                        else -> report.byPaymentMethod
                    }
                    GroupBreakdownList(grouped, Modifier.weight(1f), curSuffix)
                }
            }
        }
    }
}

@Composable
fun PurchaseReportTab(
    state: AccountingUiState,
    vm: AccountingViewModel,
    filter: ReportFilterRequest,
    onFilterChange: (ReportFilterRequest) -> Unit,
    canPrint: Boolean,
    onExportCsv: (ReportExportTable) -> Unit,
    onExportExcel: (ReportExportTable) -> Unit,
    onExportPdf: (ReportExportTable) -> Unit,
    onPrint: (ReportExportTable) -> Unit
) {
    var groupMode by remember { mutableStateOf("invoices") }
    var supplierId by remember { mutableStateOf(filter.supplierId) }
    var paymentMethod by remember { mutableStateOf(filter.paymentMethod) }

    LaunchedEffect(Unit) {
        if (state.purchaseReport == null) vm.loadPurchaseReport(filter)
    }

    val report = state.purchaseReport
    val defaultCurCode = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault }?.code.orEmpty() }
    val baseCur = report?.baseCurrencyCode?.takeIf { it.isNotBlank() } ?: defaultCurCode
    val curSuffix = if (baseCur.isNotBlank()) " $baseCur" else ""
    val exportTable = remember(report) { report?.let { ExportManager.fromPurchaseReport(it) } }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportExportActionRow(
            title = buildString {
                append("تقرير المشتريات التحليلي (${report?.totalInvoices ?: 0} فاتورة)")
                if (baseCur.isNotBlank()) append(" • $baseCur")
            },
            canPrint = canPrint,
            exportTable = exportTable,
            onRefresh = {
                val next = filter.copy(supplierId = supplierId, paymentMethod = paymentMethod, page = 1)
                onFilterChange(next)
                vm.loadPurchaseReport(next)
            },
            onExportCsv = onExportCsv,
            onExportExcel = onExportExcel,
            onExportPdf = onExportPdf,
            onPrint = onPrint
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            SearchableDropdown(
                label = "المورد",
                selectedText = state.suppliers.firstOrNull { it.id == supplierId }?.name ?: "جميع الموردين",
                options = listOf<Int?>(null) + state.suppliers.map { it.id },
                optionLabel = { id -> if (id == null) "جميع الموردين" else state.suppliers.firstOrNull { it.id == id }?.name ?: "" },
                onSelect = { id ->
                    supplierId = id
                    val next = filter.copy(supplierId = id, paymentMethod = paymentMethod, page = 1)
                    onFilterChange(next)
                    vm.loadPurchaseReport(next)
                },
                modifier = Modifier.weight(1.2f)
            )
            AppDropdown(
                label = "طريقة الدفع",
                selectedText = paymentMethod?.let(::paymentFilterLabel) ?: "الكل",
                options = listOf<String?>(null, "cash", "credit", "transfer"),
                optionLabel = { it?.let(::paymentFilterLabel) ?: "الكل" },
                onSelect = { pm ->
                    paymentMethod = pm
                    val next = filter.copy(supplierId = supplierId, paymentMethod = pm, page = 1)
                    onFilterChange(next)
                    vm.loadPurchaseReport(next)
                },
                modifier = Modifier.weight(0.9f)
            )
        }

        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "invoices" to "الفواتير",
                "byDate" to "حسب التاريخ",
                "bySupplier" to "حسب المورد",
                "byProduct" to "حسب الصنف",
                "byPaymentMethod" to "حسب الدفع"
            ).forEach { (key, label) ->
                FilterChip(selected = groupMode == key, onClick = { groupMode = key }, label = { Text(label) })
            }
        }

        ReportStatusBanner(state.isReportLoading, state.reportError, onRetry = { vm.loadPurchaseReport(filter) })

        if (report == null) {
            EmptySelectionHint("اضغط تحديث لعرض تقرير المشتريات.")
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SummaryStatPill("إجمالي المشتريات", fmtMoney(report.grossPurchases), InfoBlue, Modifier.weight(1f))
                SummaryStatPill("المرتجعات", fmtMoney(report.totalReturns), DraftAmber, Modifier.weight(1f))
                SummaryStatPill("ضريبة المدخلات", fmtMoney(report.totalTax), CreditGreen, Modifier.weight(1f))
                SummaryStatPill("صافي المشتريات", fmtMoney(report.netPurchases), EmeraldPrimary, Modifier.weight(1f))
            }
            when (groupMode) {
                "invoices" -> {
                    if (report.rows.isEmpty()) {
                        EmptySelectionHint("لا توجد فواتير مشتريات مطابقة للفلاتر.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(report.rows, key = { it.id }) { r ->
                                val creditNote = if (r.creditBalance > 0.0) " • رصيد دائن: ${fmtMoney(r.creditBalance)}$curSuffix" else ""
                                val badgeText = when {
                                    r.outstandingAmount > 0.0 -> "مستحق ${fmtMoney(r.outstandingAmount)}"
                                    r.creditBalance > 0.0 -> "دائن ${fmtMoney(r.creditBalance)}"
                                    else -> "مسددة"
                                }
                                ReportRowCard(
                                    title = "فاتورة شراء #${r.invoiceNo} - ${r.supplierName}",
                                    subtitle = "${r.date} • ${paymentFilterLabel(r.paymentType)} • ضريبة: ${fmtMoney(r.taxAmount)}$creditNote",
                                    amount = "${fmtMoney(r.netAmount)}$curSuffix",
                                    badge = badgeText,
                                    positive = r.outstandingAmount <= 0.0
                                )
                            }
                        }
                        PaginationBar(report.page, report.pageSize, report.totalRows) { p ->
                            vm.loadPurchaseReport(filter.copy(page = p))
                        }
                    }
                }
                else -> {
                    val grouped = when (groupMode) {
                        "byDate" -> report.byDate
                        "bySupplier" -> report.bySupplier
                        "byProduct" -> report.byProduct
                        else -> report.byPaymentMethod
                    }
                    GroupBreakdownList(grouped, Modifier.weight(1f), curSuffix)
                }
            }
        }
    }
}

@Composable
fun PartnerStatementTab(
    partnerType: String, // customer | supplier
    state: AccountingUiState,
    vm: AccountingViewModel,
    filter: ReportFilterRequest,
    canPrint: Boolean,
    onExportCsv: (ReportExportTable) -> Unit,
    onExportExcel: (ReportExportTable) -> Unit,
    onExportPdf: (ReportExportTable) -> Unit,
    onPrint: (ReportExportTable) -> Unit
) {
    val isCustomer = partnerType == "customer"
    var partnerId by remember(partnerType) {
        mutableIntStateOf(
            if (isCustomer) (state.customers.firstOrNull()?.id ?: 0)
            else (state.suppliers.firstOrNull()?.id ?: 0)
        )
    }
    var viewTab by remember(partnerType) { mutableIntStateOf(0) } // 0 = statement, 1 = balances summary

    LaunchedEffect(partnerType, partnerId) {
        if (partnerId > 0 && viewTab == 0) {
            vm.loadPartnerStatement(partnerType, partnerId, filter)
        }
    }

    val statement = state.partnerStatementReport?.takeIf { it.partnerType == partnerType }
    val defaultCurCode = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault }?.code.orEmpty() }
    val baseCur = statement?.baseCurrencyCode?.takeIf { it.isNotBlank() } ?: defaultCurCode
    val curSuffix = if (baseCur.isNotBlank()) " $baseCur" else ""
    val defaultCurSuffix = if (defaultCurCode.isNotBlank()) " $defaultCurCode" else ""
    val exportTable = remember(statement) { statement?.let { ExportManager.fromPartnerStatement(it) } }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TabRow(selectedTabIndex = viewTab) {
            Tab(selected = viewTab == 0, onClick = { viewTab = 0 }, text = { Text(if (isCustomer) "كشف حساب عميل" else "كشف حساب مورد") })
            Tab(selected = viewTab == 1, onClick = { viewTab = 1 }, text = { Text(if (isCustomer) "ملخص أرصدة العملاء" else "ملخص أرصدة الموردين") })
        }

        if (viewTab == 0) {
            ReportExportActionRow(
                title = statement?.let {
                    buildString {
                        append("${if (isCustomer) "كشف العميل" else "كشف المورد"}: ${it.partnerName}")
                        if (baseCur.isNotBlank()) append(" ($baseCur)")
                    }
                } ?: "كشف الحساب التفصيلي",
                canPrint = canPrint,
                exportTable = exportTable,
                onRefresh = { if (partnerId > 0) vm.loadPartnerStatement(partnerType, partnerId, filter) },
                onExportCsv = onExportCsv,
                onExportExcel = onExportExcel,
                onExportPdf = onExportPdf,
                onPrint = onPrint
            )

            if (isCustomer) {
                SearchableDropdown(
                    label = "اختر العميل",
                    selectedText = state.customers.firstOrNull { it.id == partnerId }?.name ?: "اختر عميلاً",
                    options = state.customers,
                    optionLabel = { "${it.no} - ${it.name}" },
                    optionSubLabel = { "الرصيد: ${fmtMoney(it.currentBalance)}$defaultCurSuffix" },
                    onSelect = { c -> partnerId = c.id; vm.loadPartnerStatement("customer", c.id, filter) }
                )
            } else {
                SearchableDropdown(
                    label = "اختر المورد",
                    selectedText = state.suppliers.firstOrNull { it.id == partnerId }?.name ?: "اختر مورداً",
                    options = state.suppliers,
                    optionLabel = { "${it.no} - ${it.name}" },
                    optionSubLabel = { "المستحق: ${fmtMoney(it.currentBalance)}$defaultCurSuffix" },
                    onSelect = { s -> partnerId = s.id; vm.loadPartnerStatement("supplier", s.id, filter) }
                )
            }

            ReportStatusBanner(state.isReportLoading, state.reportError) {
                if (partnerId > 0) vm.loadPartnerStatement(partnerType, partnerId, filter)
            }

            if (statement == null) {
                EmptySelectionHint("اختر ${if (isCustomer) "عميلاً" else "مورداً"} لعرض كشف الحساب التفصيلي.")
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SummaryStatPill("افتتاحي", fmtMoney(statement.openingBalance), InfoBlue, Modifier.weight(1f))
                    SummaryStatPill("فواتير", fmtMoney(statement.totalInvoices), DebitCrimson, Modifier.weight(1f))
                    SummaryStatPill("سندات", fmtMoney(statement.totalReceiptsOrPayments), CreditGreen, Modifier.weight(1f))
                    SummaryStatPill("ختامي", fmtMoney(statement.closingBalance), EmeraldPrimary, Modifier.weight(1f))
                }
                if (statement.lines.isEmpty()) {
                    EmptySelectionHint("لا توجد حركات مسجلة في النطاق المحدد.")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                        items(statement.lines) { l ->
                            ReportRowCard(
                                title = "${l.sourceType} ${l.documentNo?.let { "#$it" } ?: ""}: ${l.description}",
                                subtitle = "${l.date} • مدين: ${fmtMoney(l.debit)} • دائن: ${fmtMoney(l.credit)}",
                                amount = "رصيد ${fmtMoney(l.runningBalance)}$curSuffix",
                                badge = if (l.debit > l.credit) "مدين" else "دائن",
                                positive = l.credit >= l.debit
                            )
                        }
                    }
                }
            }
        } else {
            if (isCustomer) {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(state.customers, key = { it.id }) { c ->
                        ReportRowCard(
                            title = c.name,
                            subtitle = "رقم ${c.no} • ${c.phone ?: "-"}${if (c.isTaxExempt) " • معفى ضريبياً" else ""}",
                            amount = "${fmtMoney(c.currentBalance)}$defaultCurSuffix",
                            badge = if (c.isActive) "نشط" else "موقوف",
                            positive = c.isActive
                        )
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(state.suppliers, key = { it.id }) { s ->
                        ReportRowCard(
                            title = s.name,
                            subtitle = "رقم ${s.no} • ${s.phone ?: "-"}${if (s.isTaxExempt) " • معفى ضريبياً" else ""}",
                            amount = "${fmtMoney(s.currentBalance)}$defaultCurSuffix",
                            badge = if (s.isActive) "نشط" else "موقوف",
                            positive = s.isActive
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ExpenseReportTab(
    state: AccountingUiState,
    vm: AccountingViewModel,
    filter: ReportFilterRequest,
    onFilterChange: (ReportFilterRequest) -> Unit,
    canPrint: Boolean,
    onExportCsv: (ReportExportTable) -> Unit,
    onExportExcel: (ReportExportTable) -> Unit,
    onExportPdf: (ReportExportTable) -> Unit,
    onPrint: (ReportExportTable) -> Unit
) {
    var groupMode by remember { mutableStateOf("list") } // list | byCategory | byAccount | byDate | byPaymentMode
    var compareEnabled by remember { mutableStateOf(false) }
    var compareFromDate by remember { mutableStateOf(filter.compareFromDate ?: "") }
    var compareToDate by remember { mutableStateOf(filter.compareToDate ?: "") }

    LaunchedEffect(Unit) {
        if (state.expenseReport == null) vm.loadExpenseReport(filter)
    }

    val report = state.expenseReport
    val exportTable = remember(report) { report?.let { ExportManager.fromExpenseReport(it) } }

    fun reload(page: Int = 1) {
        val next = filter.copy(
            compareFromDate = if (compareEnabled) compareFromDate.ifBlank { null } else null,
            compareToDate = if (compareEnabled) compareToDate.ifBlank { null } else null,
            page = page
        )
        onFilterChange(next)
        vm.loadExpenseReport(next)
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportExportActionRow(
            title = "تقرير المصروفات التفصيلي (${report?.totalCount ?: 0})",
            canPrint = canPrint,
            exportTable = exportTable,
            onRefresh = { reload() },
            onExportCsv = onExportCsv,
            onExportExcel = onExportExcel,
            onExportPdf = onExportPdf,
            onPrint = onPrint
        )

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = compareEnabled, onCheckedChange = { compareEnabled = it })
            Text("مقارنة مع فترة سابقة", style = MaterialTheme.typography.bodySmall)
        }
        if (compareEnabled) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                CompactDateTimeField(compareFromDate, { compareFromDate = it }, "مقارنة من", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                CompactDateTimeField(compareToDate, { compareToDate = it }, "مقارنة إلى", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                Button(onClick = { reload() }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("مقارنة") }
            }
        }

        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "list" to "السندات",
                "byCategory" to "حسب التصنيف",
                "byAccount" to "حسب الحساب",
                "byDate" to "حسب التاريخ",
                "byPaymentMode" to "حسب الدفع"
            ).forEach { (k, lbl) ->
                FilterChip(selected = groupMode == k, onClick = { groupMode = k }, label = { Text(lbl) })
            }
        }

        ReportStatusBanner(state.isReportLoading, state.reportError, onRetry = { reload() })

        if (report == null) {
            EmptySelectionHint("اضغط تحديث لعرض تقرير المصروفات.")
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SummaryStatPill("قبل الضريبة", fmtMoney(report.totalAmountBeforeTax), InfoBlue, Modifier.weight(1f))
                SummaryStatPill("الضريبة", fmtMoney(report.totalTax), CreditGreen, Modifier.weight(1f))
                SummaryStatPill("الإجمالي", fmtMoney(report.totalExpenses), DebitCrimson, Modifier.weight(1f))
            }
            if (report.comparisonTotalExpenses != null) {
                val pct = report.comparisonPercentChange?.let { String.format(Locale.US, "%+.1f%%", it) } ?: "-"
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "المقارنة: الفترة السابقة ${fmtMoney(report.comparisonTotalExpenses)} • الفرق ${fmtMoney(report.comparisonDifference ?: 0.0)} ($pct)",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
            when (groupMode) {
                "list" -> {
                    if (report.rows.isEmpty()) {
                        EmptySelectionHint("لا توجد مصروفات مرحلة مطابقة.")
                    } else {
                        val expCurSuffix = state.currencies.firstOrNull { it.isDefault }?.code?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(report.rows, key = { it.id }) { e ->
                                ReportRowCard(
                                    title = "مصروف #${e.no} - ${e.expenseAccountName}",
                                    subtitle = "${e.date} • ${e.payeeName ?: "-"} • ضريبة: ${fmtMoney(e.taxAmount)}",
                                    amount = "${fmtMoney(e.netAmount)}$expCurSuffix",
                                    badge = if (e.paymentMode == "UNPAID") "آجل" else "مدفوع",
                                    positive = e.paymentMode != "UNPAID"
                                )
                            }
                        }
                        PaginationBar(report.page, report.pageSize, report.totalRows) { p -> reload(p) }
                    }
                }
                else -> {
                    val expCurSuffix = state.currencies.firstOrNull { it.isDefault }?.code?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                    val grouped = when (groupMode) {
                        "byCategory" -> report.byCategory
                        "byAccount" -> report.byAccount
                        "byDate" -> report.byDate
                        else -> report.byPaymentMode
                    }
                    GroupBreakdownList(grouped, Modifier.weight(1f), expCurSuffix)
                }
            }
        }
    }
}

@Composable
fun InventoryReportTab(
    state: AccountingUiState,
    vm: AccountingViewModel,
    filter: ReportFilterRequest,
    canPrint: Boolean,
    onExportCsv: (ReportExportTable) -> Unit,
    onExportExcel: (ReportExportTable) -> Unit,
    onExportPdf: (ReportExportTable) -> Unit,
    onPrint: (ReportExportTable) -> Unit
) {
    var invSubTab by remember { mutableIntStateOf(0) } // 0 = valuation, 1 = low stock, 2 = batches, 3 = movements/transfers/counts

    LaunchedEffect(Unit) {
        if (state.inventoryReport == null) vm.loadInventoryReport(filter)
    }

    val report = state.inventoryReport
    val exportTable = remember(report) { report?.let { ExportManager.fromInventoryReport(it) } }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ReportExportActionRow(
            title = "تقرير المخزون والتقييم والرقابة",
            canPrint = canPrint,
            exportTable = exportTable,
            onRefresh = { vm.loadInventoryReport(filter) },
            onExportCsv = onExportCsv,
            onExportExcel = onExportExcel,
            onExportPdf = onExportPdf,
            onPrint = onPrint
        )

        ScrollableTabRow(selectedTabIndex = invSubTab, edgePadding = 4.dp) {
            Tab(selected = invSubTab == 0, onClick = { invSubTab = 0 }, text = { Text("الأرصدة والتقييم") })
            Tab(selected = invSubTab == 1, onClick = { invSubTab = 1 }, text = { Text("نواقص المخزون (${report?.lowStockCount ?: 0})") })
            Tab(selected = invSubTab == 2, onClick = { invSubTab = 2 }, text = { Text("الصلاحية (${(report?.expiredBatchesCount ?: 0) + (report?.expiringSoonBatchesCount ?: 0)})") })
            Tab(selected = invSubTab == 3, onClick = { invSubTab = 3 }, text = { Text("الحركات والجرد") })
        }

        ReportStatusBanner(state.isReportLoading, state.reportError, onRetry = { vm.loadInventoryReport(filter) })

        if (report == null) {
            EmptySelectionHint("اضغط تحديث لعرض تقرير المخزون الشامل.")
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SummaryStatPill("التقييم (WAC)", fmtMoney(report.totalValuation), EmeraldPrimary, Modifier.weight(1f))
                SummaryStatPill("رصيد الأستاذ 1104", fmtMoney(report.inventoryGlBalance), InfoBlue, Modifier.weight(1f))
                SummaryStatPill(
                    if (report.isGlReconciled) "مطابق" else "فرق ${fmtMoney(report.glVariance)}",
                    "نواقص: ${report.lowStockCount}",
                    if (report.isGlReconciled) CreditGreen else DebitCrimson,
                    Modifier.weight(1f)
                )
            }

            when (invSubTab) {
                0 -> {
                    if (report.stockBalances.isEmpty()) {
                        EmptySelectionHint("لا توجد أرصدة مخزنية مسجلة.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(report.stockBalances) { r ->
                                ReportRowCard(
                                    title = "${r.productNo} - ${r.productName}",
                                    subtitle = "${r.warehouseName} • الكمية: ${fmtMoney(r.quantityBase)} • WAC: ${fmtMoney(r.avgCostBase)}",
                                    amount = "${fmtMoney(r.totalValue)} ر.س",
                                    badge = when {
                                        r.isNegative -> "سالب"
                                        r.qtyDiscrepancy != 0.0 -> "فرق حركة"
                                        else -> "سليم"
                                    },
                                    positive = !r.isNegative && r.qtyDiscrepancy == 0.0
                                )
                            }
                        }
                    }
                }
                1 -> {
                    if (report.lowStockItems.isEmpty()) {
                        EmptySelectionHint("لا توجد أصناف تحت الحد الأدنى للمخزون.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(report.lowStockItems) { l ->
                                ReportRowCard(
                                    title = "${l.productNo} - ${l.productName}",
                                    subtitle = "${l.warehouseName} • الحد الأدنى: ${fmtMoney(l.minStockLevel)} • عجز: ${fmtMoney(l.deficitQty)}",
                                    amount = "المتوفر: ${fmtMoney(l.currentQty)}",
                                    badge = "منخفض",
                                    positive = false
                                )
                            }
                        }
                    }
                }
                2 -> {
                    val allBatches = report.expiredBatches + report.expiringSoonBatches
                    if (allBatches.isEmpty()) {
                        EmptySelectionHint("لا توجد تشغيلات منتهية أو قريبة الانتهاء.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(allBatches, key = { it.id }) { b ->
                                val isExpired = report.expiredBatches.any { it.id == b.id }
                                ReportRowCard(
                                    title = "${b.productName} • تشغيلة ${b.batchNo}",
                                    subtitle = "${b.warehouseName} • الانتهاء: ${b.expiryDate ?: "-"}",
                                    amount = "متبقي ${fmtMoney(b.remainingQtyBase)}",
                                    badge = if (isExpired) "منتهي" else "قريب الانتهاء",
                                    positive = !isExpired
                                )
                            }
                        }
                    }
                }
                else -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                        item {
                            DetailInfoCard(
                                listOf(
                                    "التسويات المخزنية" to "${report.adjustmentsCount}",
                                    "جلسات الجرد الفعلي" to "${report.stockCountsCount}",
                                    "التحويلات بين المستودعات" to "${report.transfersCount}"
                                )
                            )
                        }
                        items(report.recentMovements.take(30)) { m ->
                            val delta = if (m.quantityBaseIn > 0) "+${fmtMoney(m.quantityBaseIn)}" else "-${fmtMoney(m.quantityBaseOut)}"
                            ReportRowCard(
                                title = "${m.productName} (${m.warehouseName})",
                                subtitle = "${m.date} • ${m.movementType}",
                                amount = delta,
                                badge = "رصيد ${fmtMoney(m.afterQtyBase)}",
                                positive = m.quantityBaseIn > 0
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupBreakdownList(rows: List<GroupSummaryRowDto>, modifier: Modifier = Modifier, curSuffix: String = "") {
    if (rows.isEmpty()) {
        Box(modifier = modifier.fillMaxWidth()) {
            EmptySelectionHint("لا توجد بيانات تجميعية في النطاق المحدد.")
        }
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
            items(rows) { g ->
                ReportRowCard(
                    title = "${g.label} (${g.count})",
                    subtitle = "إجمالي: ${fmtMoney(g.grossAmount)} • ضريبة: ${fmtMoney(g.taxAmount)} • مرتجع: ${fmtMoney(g.returnsAmount)}",
                    amount = "${fmtMoney(g.netAmount)}$curSuffix",
                    badge = if (g.outstandingAmount > 0.0) "متبقي ${fmtMoney(g.outstandingAmount)}" else "مكتمل",
                    positive = g.outstandingAmount <= 0.0
                )
            }
        }
    }
}

private fun paymentFilterLabel(type: String): String = when (type.lowercase(Locale.US)) {
    "cash" -> "نقداً"
    "credit" -> "آجل"
    "transfer" -> "تحويل بنكي"
    else -> type
}
