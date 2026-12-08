package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.network.ReportFilterRequest
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.components.DetailInfoCard
import com.example.ui.components.EmptySelectionHint
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusBadge
import com.example.ui.components.fmtMoney
import com.example.ui.theme.*
import com.example.util.ExportManager
import com.example.util.ReportExportTable
import java.util.Locale

@Composable
fun TaxReportsTab(
    state: AccountingUiState,
    vm: AccountingViewModel,
    filter: ReportFilterRequest,
    canPrint: Boolean,
    onExportCsv: (ReportExportTable) -> Unit,
    onExportExcel: (ReportExportTable) -> Unit,
    onExportPdf: (ReportExportTable) -> Unit,
    onPrint: (ReportExportTable) -> Unit
) {
    var taxTab by remember { mutableIntStateOf(0) } // 0 = Tax Return Report, 1 = 4-Way Reconciliation

    LaunchedEffect(taxTab) {
        if (taxTab == 0 && state.taxReport == null) vm.loadTaxReport(filter)
        if (taxTab == 1 && state.taxReconciliationReport == null) vm.loadTaxReconciliation(filter)
    }

    val taxReport = state.taxReport
    val reconReport = state.taxReconciliationReport
    val exportTable = when (taxTab) {
        0 -> taxReport?.let { ExportManager.fromTaxReport(it) }
        else -> reconReport?.let { ExportManager.fromTaxReconciliation(it) }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TabRow(selectedTabIndex = taxTab) {
            Tab(selected = taxTab == 0, onClick = { taxTab = 0 }, text = { Text("الإقرار الضريبي") }, modifier = Modifier.testTag("tax_report_summary_tab"))
            Tab(selected = taxTab == 1, onClick = { taxTab = 1 }, text = { Text("مطابقة الضريبة الرباعية") }, modifier = Modifier.testTag("tax_report_reconciliation_tab"))
        }

        ReportExportActionRow(
            title = if (taxTab == 0) "تقرير الإقرار الضريبي التفصيلي" else "مطابقة الضريبة (فواتير / قيود / أستاذ / تقرير)",
            canPrint = canPrint,
            exportTable = exportTable,
            onRefresh = {
                if (taxTab == 0) vm.loadTaxReport(filter) else vm.loadTaxReconciliation(filter)
            },
            onExportCsv = onExportCsv,
            onExportExcel = onExportExcel,
            onExportPdf = onExportPdf,
            onPrint = onPrint
        )

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = InfoBlueBg.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, InfoBlue.copy(alpha = 0.3f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(modifier = Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Info, contentDescription = null, tint = InfoBlue, modifier = Modifier.size(18.dp))
                Text(
                    "يحتسب التقرير الأرقام من اللقطات الضريبية المرحّلة وقت كل مستند؛ يرجى مراجعة الإقرار قبل الاعتماد الرسمي وفق متطلبات الهيئة الضريبية المختصة.",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        ReportStatusBanner(state.isReportLoading, state.reportError) {
            if (taxTab == 0) vm.loadTaxReport(filter) else vm.loadTaxReconciliation(filter)
        }

        if (taxTab == 0) {
            if (taxReport == null) {
                EmptySelectionHint("اضغط تحديث لعرض الإقرار الضريبي.")
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SummaryStatPill("ضريبة المخرجات", fmtMoney(taxReport.netOutputTax), DebitCrimson, Modifier.weight(1f))
                    SummaryStatPill("ضريبة المدخلات", fmtMoney(taxReport.netRecoverableInputTax), CreditGreen, Modifier.weight(1f))
                    SummaryStatPill(
                        "صافي المستحق",
                        fmtMoney(taxReport.netTaxPayable),
                        if (taxReport.netTaxPayable >= 0.0) DraftAmber else CreditGreen,
                        Modifier.weight(1f)
                    )
                }

                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    item {
                        DetailInfoCard(
                            listOf(
                                "المبيعات الخاضعة (الإجمالي)" to "${fmtMoney(taxReport.salesTaxableAmount)} ر.س",
                                "تخفيض مرتجعات المبيعات (الضريبة)" to "${fmtMoney(taxReport.salesReturnTaxReduction)} ر.س",
                                "صافي ضريبة المخرجات" to "${fmtMoney(taxReport.netOutputTax)} ر.س",
                                "ضريبة مدخلات المشتريات" to "${fmtMoney(taxReport.purchaseInputTaxGross)} ر.س",
                                "ضريبة مدخلات المصروفات" to "${fmtMoney(taxReport.expenseInputTax)} ر.س",
                                "تخفيض مرتجعات المشتريات" to "${fmtMoney(taxReport.purchaseReturnTaxReduction)} ر.س",
                                "صافي ضريبة المدخلات المستردة" to "${fmtMoney(taxReport.netRecoverableInputTax)} ر.س",
                                "المبيعات المعفاة / الصفرية" to "${fmtMoney(taxReport.exemptSalesTotal)} / ${fmtMoney(taxReport.zeroRatedSalesTotal)}",
                                "المشتريات المعفاة / الصفرية" to "${fmtMoney(taxReport.exemptPurchasesTotal)} / ${fmtMoney(taxReport.zeroRatedPurchasesTotal)}",
                                "صافي الضريبة المستحقة" to "${fmtMoney(taxReport.netTaxPayable)} ر.س"
                            )
                        )
                    }
                    if (taxReport.byRate.isNotEmpty()) {
                        item { SectionHeader("التوزيع حسب الفئة الضريبية") }
                        items(taxReport.byRate) { r ->
                            val pct = String.format(Locale.US, "%.2f", r.taxRate * 100.0).trimEnd('0').trimEnd('.')
                            ReportRowCard(
                                title = "${r.taxCode} - ${r.taxName} ($pct%)",
                                subtitle = "مخرجات: ${fmtMoney(r.outputTaxAmount)} • مدخلات: ${fmtMoney(r.inputTaxAmount)} • مستندات: ${r.documentCount}",
                                amount = "${fmtMoney(r.netTaxAmount)} ر.س",
                                badge = taxTypeAr(r.taxType),
                                positive = r.netTaxAmount >= 0
                            )
                        }
                    }
                    if (taxReport.byPeriod.isNotEmpty()) {
                        item { SectionHeader("التوزيع حسب الشهر/الفترة") }
                        items(taxReport.byPeriod) { p ->
                            ReportRowCard(
                                title = p.periodLabel,
                                subtitle = "مخرجات: ${fmtMoney(p.outputTax)} • مدخلات: ${fmtMoney(p.inputTax)}",
                                amount = "${fmtMoney(p.netTaxPayable)} ر.س",
                                badge = if (p.netTaxPayable >= 0) "مستحق للدفع" else "رصيد دائن",
                                positive = p.netTaxPayable < 0
                            )
                        }
                    }
                    item { SectionHeader("سجل المستندات الضريبية (${taxReport.totalRows})") }
                    if (taxReport.documents.isEmpty()) {
                        item { EmptySelectionHint("لا توجد مستندات ضريبية في النطاق المحدد.") }
                    } else {
                        items(taxReport.documents) { d ->
                            val pct = String.format(Locale.US, "%.2f", d.taxRate * 100.0).trimEnd('0').trimEnd('.')
                            ReportRowCard(
                                title = "${docTypeAr(d.sourceType)} #${d.documentNo} - ${d.partnerOrPayee}",
                                subtitle = "${d.date} • ${d.taxCode} ($pct%) • خاضع: ${fmtMoney(d.taxableAmount)}",
                                amount = "${fmtMoney(d.taxAmount)} ر.س",
                                badge = if (d.taxDirection == "OUTPUT") "مخرجات" else if (d.taxDirection == "INPUT") "مدخلات" else "معفى/صفري",
                                positive = d.taxDirection == "INPUT"
                            )
                        }
                    }
                }
                if (taxReport.totalRows > 0) {
                    PaginationBar(taxReport.page, taxReport.pageSize, taxReport.totalRows) { p ->
                        vm.loadTaxReport(filter.copy(page = p))
                    }
                }
            }
        } else {
            if (reconReport == null) {
                EmptySelectionHint("اضغط تحديث لإجراء مطابقة الضريبة الرباعية.")
            } else {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (reconReport.isFullyReconciled) CreditGreenBg.copy(alpha = 0.6f) else DebitCrimsonBg.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, if (reconReport.isFullyReconciled) CreditGreen.copy(alpha = 0.45f) else DebitCrimson.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth().testTag("tax_reconciliation_status_banner")
                ) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            if (reconReport.isFullyReconciled) Icons.Filled.CheckCircle else Icons.Filled.Error,
                            contentDescription = null,
                            tint = if (reconReport.isFullyReconciled) CreditGreen else DebitCrimson
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (reconReport.isFullyReconciled) "المطابقة الضريبية الرباعية مكتملة ومتطابقة 100%"
                                else "تم رصد ${reconReport.discrepancies.size} فروقات في مطابقة الضريبة",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                "صافي المستحق: لقطات ${fmtMoney(reconReport.netSnapshotPayable)} • قيود ${fmtMoney(reconReport.netJournalPayable)} • أستاذ ${fmtMoney(reconReport.netGlPayable)} • تقرير ${fmtMoney(reconReport.netReportPayable)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily
                            )
                            if (reconReport.glOpeningNetPayable != 0.0 || reconReport.glClosingNetPayable != reconReport.netGlPayable || reconReport.manualTaxAdjustments != 0.0) {
                                Text(
                                    "الأستاذ (افتتاحي ${fmtMoney(reconReport.glOpeningNetPayable)} • ختامي ${fmtMoney(reconReport.glClosingNetPayable)}) • تسويات يدوية ${fmtMoney(reconReport.manualTaxAdjustments)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            }
                        }
                    }
                }

                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    item { SectionHeader("فحص الحسابات الضريبية الأربعة (${reconReport.accountChecks.size})") }
                    items(reconReport.accountChecks, key = { it.accountId }) { chk ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("${chk.accountCode} - ${chk.accountName}", fontWeight = FontWeight.Bold)
                                    StatusBadge(if (chk.isReconciled) "متطابق" else "يوجد فرق", chk.isReconciled)
                                }
                                Text(
                                    "لقطات الفواتير: ${fmtMoney(chk.invoiceSnapshotTotal)} • قيود اليومية: ${fmtMoney(chk.journalTaxLinesTotal)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                                Text(
                                    "الأستاذ العام (حركة الفترة): ${fmtMoney(chk.glLedgerBalance)} • التقرير الضريبي: ${fmtMoney(chk.reportTaxTotal)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                                Text(
                                    "الأستاذ (افتتاحي ${fmtMoney(chk.glOpeningBalance)} • ختامي ${fmtMoney(chk.glClosingBalance)})" +
                                        if (chk.manualAdjustmentsTotal != 0.0) " • يدوي ${fmtMoney(chk.manualAdjustmentsTotal)}" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            }
                        }
                    }
                    if (reconReport.discrepancies.isNotEmpty()) {
                        item { SectionHeader("الفروقات المكتشفة (${reconReport.discrepancies.size})") }
                        items(reconReport.discrepancies) { d ->
                            val isError = d.severity == "ERROR"
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = (if (isError) DebitCrimsonBg else DraftAmberBg).copy(alpha = 0.45f),
                                border = BorderStroke(1.dp, (if (isError) DebitCrimson else DraftAmber).copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(
                                            "${d.sourceType} ${d.documentNo?.let { "#$it" } ?: ""}",
                                            fontWeight = FontWeight.Bold,
                                            color = if (isError) DebitCrimson else DraftAmber
                                        )
                                        Text(
                                            "فرق: ${fmtMoney(d.difference)}",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isError) DebitCrimson else DraftAmber
                                        )
                                    }
                                    Text(d.description, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        "المتوقع: ${fmtMoney(d.expectedAmount)} • المسجل: ${fmtMoney(d.recordedAmount)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun docTypeAr(src: String): String = when (src) {
    "SALES_INVOICE" -> "فاتورة مبيعات"
    "SALES_RETURN" -> "مردود مبيعات"
    "PURCHASE_INVOICE" -> "فاتورة مشتريات"
    "PURCHASE_RETURN" -> "مردود مشتريات"
    "EXPENSE" -> "مصروف"
    else -> src
}
