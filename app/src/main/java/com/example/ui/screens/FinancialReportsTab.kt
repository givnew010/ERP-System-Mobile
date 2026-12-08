package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.network.ReportFilterRequest
import com.example.data.network.StatementLineItemDto
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.util.ExportManager
import com.example.util.ReportExportTable
import java.math.BigDecimal
import java.util.Locale

@Composable
fun FinancialReportsTab(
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
    var finTab by remember { mutableIntStateOf(0) }
    var selectedAccountId by remember {
        mutableIntStateOf(
            filter.accountId ?: state.accounts.firstOrNull { it.isLeaf }?.id ?: 0
        )
    }
    var compareEnabled by remember { mutableStateOf(false) }
    var compareFromDate by remember { mutableStateOf(filter.compareFromDate ?: "") }
    var compareToDate by remember { mutableStateOf(filter.compareToDate ?: "") }
    var includeZero by remember { mutableStateOf(filter.includeZeroBalances) }

    LaunchedEffect(finTab, selectedAccountId) {
        when (finTab) {
            0 -> if (state.trialBalanceReport == null) vm.loadTrialBalance(filter)
            1 -> if (selectedAccountId > 0 && (state.generalLedgerReport == null || state.generalLedgerReport.account.id != selectedAccountId)) {
                vm.loadGeneralLedger(selectedAccountId, filter)
            }
            2 -> if (state.profitAndLossReport == null) vm.loadProfitAndLoss(filter)
            3 -> if (state.balanceSheetReport == null) vm.loadBalanceSheet(filter)
            4 -> if (state.cashFlowReport == null) vm.loadCashFlow(filter)
        }
    }

    fun refreshCurrent(nextFilter: ReportFilterRequest = filter) {
        val effective = nextFilter.copy(
            includeZeroBalances = includeZero,
            compareFromDate = if (compareEnabled) compareFromDate.ifBlank { null } else null,
            compareToDate = if (compareEnabled) compareToDate.ifBlank { null } else null
        )
        onFilterChange(effective)
        when (finTab) {
            0 -> vm.loadTrialBalance(effective)
            1 -> if (selectedAccountId > 0) vm.loadGeneralLedger(selectedAccountId, effective)
            2 -> vm.loadProfitAndLoss(effective)
            3 -> vm.loadBalanceSheet(effective)
            else -> vm.loadCashFlow(effective)
        }
    }

    val activeExportTable: ReportExportTable? = when (finTab) {
        0 -> state.trialBalanceReport?.let { ExportManager.fromTrialBalance(it) }
        1 -> state.generalLedgerReport?.let { ExportManager.fromGeneralLedger(it) }
        2 -> state.profitAndLossReport?.let { ExportManager.fromProfitAndLoss(it) }
        3 -> state.balanceSheetReport?.let { ExportManager.fromBalanceSheet(it) }
        else -> state.cashFlowReport?.let { ExportManager.fromCashFlow(it) }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScrollableTabRow(selectedTabIndex = finTab, edgePadding = 4.dp) {
            Tab(selected = finTab == 0, onClick = { finTab = 0 }, text = { Text("ميزان المراجعة") }, modifier = Modifier.testTag("fin_tab_trial_balance"))
            Tab(selected = finTab == 1, onClick = { finTab = 1 }, text = { Text("دفتر الأستاذ العام") }, modifier = Modifier.testTag("fin_tab_general_ledger"))
            Tab(selected = finTab == 2, onClick = { finTab = 2 }, text = { Text("الأرباح والخسائر") }, modifier = Modifier.testTag("fin_tab_pnl"))
            Tab(selected = finTab == 3, onClick = { finTab = 3 }, text = { Text("الميزانية العمومية") }, modifier = Modifier.testTag("fin_tab_balance_sheet"))
            Tab(selected = finTab == 4, onClick = { finTab = 4 }, text = { Text("التدفقات النقدية") }, modifier = Modifier.testTag("fin_tab_cash_flow"))
        }

        ReportExportActionRow(
            title = when (finTab) {
                0 -> "ميزان المراجعة التحليلي"
                1 -> "دفتر الأستاذ العام"
                2 -> "قائمة الأرباح والخسائر"
                3 -> "قائمة المركز المالي (الميزانية)"
                else -> "قائمة التدفقات النقدية"
            },
            canPrint = canPrint,
            exportTable = activeExportTable,
            onRefresh = { refreshCurrent() },
            onExportCsv = onExportCsv,
            onExportExcel = onExportExcel,
            onExportPdf = onExportPdf,
            onPrint = onPrint
        )

        // Sub-options per financial report tab
        if (finTab == 1) {
            val leafAccounts = remember(state.accounts) { state.accounts.filter { it.isLeaf } }
            SearchableDropdown(
                label = "اختر الحساب",
                selectedText = leafAccounts.firstOrNull { it.id == selectedAccountId }?.let { "${it.code} - ${it.name}" } ?: "اختر حساباً",
                options = leafAccounts,
                optionLabel = { "${it.code} - ${it.name}" },
                optionSubLabel = { "${accountTypeAr(it.type)} • رصيد: ${fmtDecimal(it.balanceDecimal, it.balance)}" },
                searchMatcher = { a, q -> a.code.contains(q, true) || a.name.contains(q, true) },
                onSelect = { acc ->
                    selectedAccountId = acc.id
                    vm.loadGeneralLedger(acc.id, filter.copy(page = 1))
                },
                dialogTitle = "اختيار حساب لدفتر الأستاذ"
            )
        } else if (finTab == 2) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Switch(checked = compareEnabled, onCheckedChange = { compareEnabled = it })
                    Text("مقارنة مع فترة سابقة", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Switch(checked = includeZero, onCheckedChange = { includeZero = it })
                    Text("إظهار الأرصدة الصفرية", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (compareEnabled) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                    CompactDateTimeField(compareFromDate, { compareFromDate = it }, "مقارنة من", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                    CompactDateTimeField(compareToDate, { compareToDate = it }, "مقارنة إلى", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                    Button(onClick = { refreshCurrent() }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("مقارنة") }
                }
            }
        } else if (finTab == 0 || finTab == 3) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Switch(checked = includeZero, onCheckedChange = { includeZero = it; refreshCurrent() })
                Text("إظهار الحسابات ذات الرصيد الصفري", style = MaterialTheme.typography.bodySmall)
            }
        }

        ReportStatusBanner(isLoading = state.isReportLoading, error = state.reportError, onRetry = { refreshCurrent() })

        when (finTab) {
            0 -> {
                val tb = state.trialBalanceReport
                if (tb == null) {
                    EmptySelectionHint("اضغط تحديث لعرض ميزان المراجعة.")
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("حركة مدين", fmtDecimal(tb.totalPeriodDebitDecimal, tb.totalPeriodDebit), DebitCrimson, Modifier.weight(1f))
                        SummaryStatPill("حركة دائن", fmtDecimal(tb.totalPeriodCreditDecimal, tb.totalPeriodCredit), CreditGreen, Modifier.weight(1f))
                        SummaryStatPill(
                            if (tb.isBalanced) "متوازن" else "فرق ${fmtDecimal(tb.differenceDecimal, tb.difference)}",
                            "${fmtDecimal(tb.totalClosingDebitDecimal, tb.totalClosingDebit)} / ${fmtDecimal(tb.totalClosingCreditDecimal, tb.totalClosingCredit)}",
                            if (tb.isBalanced) CreditGreen else DebitCrimson,
                            Modifier.weight(1.1f)
                        )
                    }
                    if (tb.rows.isEmpty()) {
                        EmptySelectionHint("لا توجد حركات محاسبية في النطاق المحدد. (اضغط على أي حساب عند توفر الحركات لعرض دفتر الأستاذ).")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(tb.rows, key = { it.accountId }) { row ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        selectedAccountId = row.accountId
                                        finTab = 1
                                        vm.loadGeneralLedger(row.accountId, filter.copy(page = 1))
                                    }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("${row.code} - ${row.name}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                            Text("اضغط للأستاذ ◀", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("افتتاحي: م ${fmtDecimal(row.openingDebitDecimal, row.openingDebit)} / د ${fmtDecimal(row.openingCreditDecimal, row.openingCredit)}", style = MaterialTheme.typography.labelSmall, fontFamily = JetBrainsMonoFontFamily)
                                            Text("حركة: م ${fmtDecimal(row.periodDebitDecimal, row.periodDebit)} / د ${fmtDecimal(row.periodCreditDecimal, row.periodCredit)}", style = MaterialTheme.typography.labelSmall, fontFamily = JetBrainsMonoFontFamily)
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("ختامي مدين: ${fmtDecimal(row.closingDebitDecimal, row.closingDebit)}", color = DebitCrimson, style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                                            Text("ختامي دائن: ${fmtDecimal(row.closingCreditDecimal, row.closingCredit)}", color = CreditGreen, style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                val gl = state.generalLedgerReport
                if (gl == null) {
                    EmptySelectionHint("اختر حساباً لعرض دفتر الأستاذ العام.")
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("الافتتاحي", fmtDecimal(gl.openingBalanceDecimal, gl.openingBalance), InfoBlue, Modifier.weight(1f))
                        SummaryStatPill("مدين", fmtDecimal(gl.totalDebitDecimal, gl.totalDebit), DebitCrimson, Modifier.weight(1f))
                        SummaryStatPill("دائن", fmtDecimal(gl.totalCreditDecimal, gl.totalCredit), CreditGreen, Modifier.weight(1f))
                        SummaryStatPill("الختامي", fmtDecimal(gl.closingBalanceDecimal, gl.closingBalance), EmeraldPrimary, Modifier.weight(1f))
                    }
                    if (gl.rows.isEmpty()) {
                        EmptySelectionHint("لا توجد قيود مرحلة لهذا الحساب في النطاق المحدد.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(gl.rows, key = { it.lineId }) { r ->
                                val rowDebitBd = bdOrZero(r.debitDecimal, r.debit)
                                val rowCreditBd = bdOrZero(r.creditDecimal, r.credit)
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("قيد #${r.entryNo}: ${r.description}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                "${r.date} • ${r.sourceType}${r.invoiceNo?.let { " • مستند #$it" } ?: ""}${r.note?.let { " • $it" } ?: ""}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            if (rowDebitBd > BigDecimal.ZERO) Text("+مدين ${fmtDecimal(r.debitDecimal, r.debit)}", color = DebitCrimson, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                            if (rowCreditBd > BigDecimal.ZERO) Text("-دائن ${fmtDecimal(r.creditDecimal, r.credit)}", color = CreditGreen, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                            Text("رصيد: ${fmtDecimal(r.runningBalanceDecimal, r.runningBalance)}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                        PaginationBar(
                            page = gl.page,
                            pageSize = gl.pageSize,
                            totalRows = gl.totalRows,
                            onPageChange = { nextPage -> vm.loadGeneralLedger(selectedAccountId, filter.copy(page = nextPage)) }
                        )
                    }
                }
            }

            2 -> {
                val pnl = state.profitAndLossReport
                if (pnl == null) {
                    EmptySelectionHint("اضغط تحديث لعرض قائمة الأرباح والخسائر.")
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("صافي المبيعات", fmtMoney(pnl.netSales), InfoBlue, Modifier.weight(1f))
                        SummaryStatPill("مجمل الربح", fmtMoney(pnl.grossProfit), EmeraldPrimary, Modifier.weight(1f))
                        SummaryStatPill(
                            "صافي الربح",
                            fmtMoney(pnl.netProfit),
                            if (pnl.netProfit >= 0) CreditGreen else DebitCrimson,
                            Modifier.weight(1f)
                        )
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        item {
                            DetailInfoCard(
                                listOf(
                                    "إجمالي المبيعات (قبل المرتجع/الخصم)" to "${fmtMoney(pnl.grossRevenue)} ر.س",
                                    "مرتجعات المبيعات" to "${fmtMoney(pnl.salesReturns)} ر.س",
                                    "صافي الإيرادات التشغيلية" to "${fmtMoney(pnl.netSales)} ر.س",
                                    "تكلفة البضاعة المباعة (COGS)" to "${fmtMoney(pnl.cogs)} ر.س",
                                    "مجمل الربح" to "${fmtMoney(pnl.grossProfit)} ر.س",
                                    "المصاريف التشغيلية" to "${fmtMoney(pnl.operatingExpenses)} ر.س",
                                    "إيرادات أخرى / مصاريف أخرى" to "${fmtMoney(pnl.otherIncome)} / ${fmtMoney(pnl.otherExpenses)}",
                                    "صافي الربح / الخسارة" to "${fmtMoney(pnl.netProfit)} ر.س"
                                )
                            )
                        }
                        if (pnl.comparison.isNotEmpty()) {
                            item {
                                SectionHeader("مقارنة الفترات")
                                SubTableContainer(headers = listOf("البند" to 1.5f, "الحالية" to 1f, "السابقة" to 1f, "التغير %" to 0.8f)) {
                                    pnl.comparison.forEach { m ->
                                        val pctText = m.percentChange?.let { String.format(Locale.US, "%+.1f%%", it) } ?: "-"
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(m.label, modifier = Modifier.weight(1.5f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                            Text(fmtMoney(m.currentAmount), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                            Text(fmtMoney(m.previousAmount), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                            Text(pctText, modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, color = if (m.difference >= 0) CreditGreen else DebitCrimson)
                                        }
                                    }
                                }
                            }
                        }
                        item { StatementSectionCard("بنود الإيرادات", pnl.revenueLines, CreditGreen) }
                        item { StatementSectionCard("تكلفة المبيعات", pnl.cogsLines, DraftAmber) }
                        item { StatementSectionCard("المصاريف التشغيلية", pnl.operatingExpenseLines, DebitCrimson) }
                        if (pnl.otherIncomeLines.isNotEmpty()) item { StatementSectionCard("إيرادات أخرى", pnl.otherIncomeLines, CreditGreen) }
                        if (pnl.otherExpenseLines.isNotEmpty()) item { StatementSectionCard("مصاريف أخرى", pnl.otherExpenseLines, DebitCrimson) }
                    }
                }
            }

            3 -> {
                val bs = state.balanceSheetReport
                if (bs == null) {
                    EmptySelectionHint("اضغط تحديث لعرض الميزانية العمومية.")
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (bs.isBalanced) CreditGreenBg.copy(alpha = 0.55f) else DebitCrimsonBg.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, if (bs.isBalanced) CreditGreen.copy(alpha = 0.4f) else DebitCrimson.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(if (bs.isBalanced) Icons.Filled.CheckCircle else Icons.Filled.Error, contentDescription = null, tint = if (bs.isBalanced) CreditGreen else DebitCrimson)
                            Text(
                                if (bs.isBalanced) "معادلة الميزانية متوازنة (الأصول = الالتزامات + حقوق الملكية) كما في ${bs.asOfDate}"
                                else "فرق معادلة الميزانية: ${fmtMoney(bs.equationDifference)} ر.س",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("إجمالي الأصول", fmtMoney(bs.totalAssets), EmeraldPrimary, Modifier.weight(1f))
                        SummaryStatPill("إجمالي الالتزامات", fmtMoney(bs.totalLiabilities), DebitCrimson, Modifier.weight(1f))
                        SummaryStatPill("حقوق الملكية", fmtMoney(bs.totalEquity), CreditGreen, Modifier.weight(1f))
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        item { StatementSectionCard("الأصول المتداولة (${fmtMoney(bs.totalCurrentAssets)})", bs.currentAssets, EmeraldPrimary) }
                        if (bs.nonCurrentAssets.isNotEmpty()) item { StatementSectionCard("الأصول غير المتداولة (${fmtMoney(bs.totalNonCurrentAssets)})", bs.nonCurrentAssets, EmeraldPrimaryLight) }
                        item { StatementSectionCard("الالتزامات المتداولة (${fmtMoney(bs.totalCurrentLiabilities)})", bs.currentLiabilities, DebitCrimson) }
                        if (bs.nonCurrentLiabilities.isNotEmpty()) item { StatementSectionCard("الالتزامات غير المتداولة (${fmtMoney(bs.totalNonCurrentLiabilities)})", bs.nonCurrentLiabilities, DraftAmber) }
                        item {
                            val equityWithProfit = bs.equityLines + StatementLineItemDto(
                                code = "3999",
                                label = "أرباح/خسائر الفترة غير المقفلة",
                                amount = bs.unclosedNetProfit
                            )
                            StatementSectionCard("حقوق الملكية (${fmtMoney(bs.totalEquity)})", equityWithProfit, CreditGreen)
                        }
                    }
                }
            }

            else -> {
                val cf = state.cashFlowReport
                if (cf == null) {
                    EmptySelectionHint("اضغط تحديث لعرض قائمة التدفقات النقدية.")
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("رصيد افتتاحي", fmtMoney(cf.openingCashBalance), InfoBlue, Modifier.weight(1f))
                        SummaryStatPill("صافي التغير", fmtMoney(cf.netCashChange), if (cf.netCashChange >= 0) CreditGreen else DebitCrimson, Modifier.weight(1f))
                        SummaryStatPill("رصيد ختامي", fmtMoney(cf.closingCashBalance), EmeraldPrimary, Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("تشغيلي", fmtMoney(cf.operatingNet), CreditGreen, Modifier.weight(1f))
                        SummaryStatPill("استثماري", fmtMoney(cf.investingNet), WarmGold, Modifier.weight(1f))
                        SummaryStatPill("تمويلي", fmtMoney(cf.financingNet), InfoBlue, Modifier.weight(1f))
                    }
                    cf.accountingNote?.takeIf { it.isNotBlank() }?.let { note ->
                        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (cf.rows.isEmpty()) {
                        EmptySelectionHint("لا توجد حركات نقدية/بنكية مسجلة في الفترة المحددة.")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                            items(cf.rows) { r ->
                                ReportRowCard(
                                    title = "${cashActivityAr(r.activityType)}: ${r.label}",
                                    subtitle = "تدفق داخل: ${fmtMoney(r.inflow)} • تدفق خارج: ${fmtMoney(r.outflow)}",
                                    amount = "${fmtMoney(r.netCash)} ر.س",
                                    badge = if (r.netCash >= 0) "موجب" else "سالب",
                                    positive = r.netCash >= 0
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
private fun StatementSectionCard(title: String, lines: List<StatementLineItemDto>, accentColor: androidx.compose.ui.graphics.Color) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall, color = accentColor)
            if (lines.isEmpty()) {
                Text("لا توجد بنود في هذا القسم.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                lines.forEach { item ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (item.code.isNotBlank()) "${item.code} - ${item.label}" else item.label,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "${fmtMoney(item.amount)} ر.س",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

private fun cashActivityAr(t: String): String = when (t.uppercase(Locale.US)) {
    "OPERATING" -> "نشاط تشغيلي"
    "INVESTING" -> "نشاط استثماري"
    "FINANCING" -> "نشاط تمويلي"
    else -> t
}
