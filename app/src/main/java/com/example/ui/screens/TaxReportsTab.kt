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
import androidx.compose.material.icons.filled.Warning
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
import com.example.ui.components.bdOrZero
import com.example.ui.components.fmtDecimal
import com.example.ui.theme.*
import com.example.util.ExportManager
import com.example.util.ReportExportTable
import java.math.BigDecimal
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
                val netPayableBd = bdOrZero(taxReport.netTaxPayableDecimal, taxReport.netTaxPayable)
                val manualAdjBd = bdOrZero(taxReport.manualTaxAdjustmentsDecimal, taxReport.manualTaxAdjustments)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SummaryStatPill("ضريبة المخرجات", fmtDecimal(taxReport.netOutputTaxDecimal, taxReport.netOutputTax), DebitCrimson, Modifier.weight(1f))
                    SummaryStatPill("ضريبة المدخلات", fmtDecimal(taxReport.netRecoverableInputTaxDecimal, taxReport.netRecoverableInputTax), CreditGreen, Modifier.weight(1f))
                    SummaryStatPill(
                        "صافي المستحق",
                        fmtDecimal(taxReport.netTaxPayableDecimal, taxReport.netTaxPayable),
                        if (netPayableBd >= BigDecimal.ZERO) DraftAmber else CreditGreen,
                        Modifier.weight(1f)
                    )
                }

                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    item {
                        val summaryRows = mutableListOf(
                            "المبيعات الخاضعة (الإجمالي)" to "${fmtDecimal(taxReport.salesTaxableAmountDecimal, taxReport.salesTaxableAmount)} ر.س",
                            "تخفيض مرتجعات المبيعات (الضريبة)" to "${fmtDecimal(taxReport.salesReturnTaxReductionDecimal, taxReport.salesReturnTaxReduction)} ر.س",
                            "صافي ضريبة المخرجات" to "${fmtDecimal(taxReport.netOutputTaxDecimal, taxReport.netOutputTax)} ر.س",
                            "ضريبة مدخلات المشتريات" to "${fmtDecimal(taxReport.purchaseInputTaxGrossDecimal, taxReport.purchaseInputTaxGross)} ر.س",
                            "ضريبة مدخلات المصروفات" to "${fmtDecimal(taxReport.expenseInputTaxDecimal, taxReport.expenseInputTax)} ر.س",
                            "تخفيض مرتجعات المشتريات" to "${fmtDecimal(taxReport.purchaseReturnTaxReductionDecimal, taxReport.purchaseReturnTaxReduction)} ر.س",
                            "صافي ضريبة المدخلات المستردة" to "${fmtDecimal(taxReport.netRecoverableInputTaxDecimal, taxReport.netRecoverableInputTax)} ر.س",
                            "المبيعات المعفاة / الصفرية" to "${fmtDecimal(taxReport.exemptSalesTotalDecimal, taxReport.exemptSalesTotal)} / ${fmtDecimal(taxReport.zeroRatedSalesTotalDecimal, taxReport.zeroRatedSalesTotal)}",
                            "المشتريات المعفاة / الصفرية" to "${fmtDecimal(taxReport.exemptPurchasesTotalDecimal, taxReport.exemptPurchasesTotal)} / ${fmtDecimal(taxReport.zeroRatedPurchasesTotalDecimal, taxReport.zeroRatedPurchasesTotal)}"
                        )
                        if (manualAdjBd.compareTo(BigDecimal.ZERO) != 0) {
                            summaryRows += "تسويات ضريبية يدوية" to "${fmtDecimal(taxReport.manualTaxAdjustmentsDecimal, taxReport.manualTaxAdjustments)} ر.س"
                        }
                        summaryRows += "صافي الضريبة المستحقة" to "${fmtDecimal(taxReport.netTaxPayableDecimal, taxReport.netTaxPayable)} ر.س"
                        DetailInfoCard(summaryRows)
                    }
                    if (taxReport.byRate.isNotEmpty()) {
                        item { SectionHeader("التوزيع حسب الفئة الضريبية") }
                        items(taxReport.byRate) { r ->
                            val pctBd = bdOrZero(r.taxRateDecimal, r.taxRate).multiply(BigDecimal(100)).stripTrailingZeros()
                            val pct = if (pctBd.compareTo(BigDecimal.ZERO) == 0) "0" else pctBd.toPlainString()
                            val netRateBd = bdOrZero(r.netTaxAmountDecimal, r.netTaxAmount)
                            ReportRowCard(
                                title = "${r.taxCode} - ${r.taxName} ($pct%)",
                                subtitle = "مخرجات: ${fmtDecimal(r.outputTaxAmountDecimal, r.outputTaxAmount)} • مدخلات: ${fmtDecimal(r.inputTaxAmountDecimal, r.inputTaxAmount)} • مستندات: ${r.documentCount}",
                                amount = "${fmtDecimal(r.netTaxAmountDecimal, r.netTaxAmount)} ر.س",
                                badge = taxTypeAr(r.taxType),
                                positive = netRateBd >= BigDecimal.ZERO
                            )
                        }
                    }
                    if (taxReport.byPeriod.isNotEmpty()) {
                        item { SectionHeader("التوزيع حسب الشهر/الفترة") }
                        items(taxReport.byPeriod) { p ->
                            val periodNetBd = bdOrZero(p.netTaxPayableDecimal, p.netTaxPayable)
                            ReportRowCard(
                                title = p.periodLabel,
                                subtitle = "مخرجات: ${fmtDecimal(p.outputTaxDecimal, p.outputTax)} • مدخلات: ${fmtDecimal(p.inputTaxDecimal, p.inputTax)}",
                                amount = "${fmtDecimal(p.netTaxPayableDecimal, p.netTaxPayable)} ر.س",
                                badge = if (periodNetBd >= BigDecimal.ZERO) "مستحق للدفع" else "رصيد دائن",
                                positive = periodNetBd < BigDecimal.ZERO
                            )
                        }
                    }
                    if (taxReport.byAccount.isNotEmpty()) {
                        item { SectionHeader("التوزيع حسب الحساب الضريبي (${taxReport.byAccount.size})") }
                        items(taxReport.byAccount, key = { it.accountId }) { acc ->
                            val sideLabel = if (acc.isOutputSide) "مخرجات" else "مدخلات"
                            val manualText = if (bdOrZero(acc.manualAdjustmentsDecimal, acc.manualAdjustments).compareTo(BigDecimal.ZERO) != 0) {
                                " • تسويات: ${fmtDecimal(acc.manualAdjustmentsDecimal, acc.manualAdjustments)}"
                            } else ""
                            ReportRowCard(
                                title = "${acc.accountCode} - ${acc.accountName}",
                                subtitle = "إجمالي: ${fmtDecimal(acc.grossTaxAmountDecimal, acc.grossTaxAmount)} • مرتجعات: ${fmtDecimal(acc.returnTaxReductionDecimal, acc.returnTaxReduction)}$manualText",
                                amount = "${fmtDecimal(acc.netAccountTaxDecimal, acc.netAccountTax)} ر.س",
                                badge = sideLabel,
                                positive = !acc.isOutputSide
                            )
                        }
                    }
                    item { SectionHeader("سجل المستندات الضريبية (${taxReport.totalRows})") }
                    if (taxReport.documents.isEmpty()) {
                        item { EmptySelectionHint("لا توجد مستندات ضريبية في النطاق المحدد.") }
                    } else {
                        items(taxReport.documents) { d ->
                            val pctBd = bdOrZero(d.taxRateDecimal, d.taxRate).multiply(BigDecimal(100)).stripTrailingZeros()
                            val pct = if (pctBd.compareTo(BigDecimal.ZERO) == 0) "0" else pctBd.toPlainString()
                            ReportRowCard(
                                title = "${docTypeAr(d.sourceType)} #${d.documentNo} - ${d.partnerOrPayee}",
                                subtitle = "${d.date} • ${d.taxCode} ($pct%) • خاضع: ${fmtDecimal(d.taxableAmountDecimal, d.taxableAmount)}",
                                amount = "${fmtDecimal(d.taxAmountDecimal, d.taxAmount)} ر.س",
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
                val glOpeningNetBd = bdOrZero(reconReport.glOpeningNetPayableDecimal, reconReport.glOpeningNetPayable)
                val glClosingNetBd = bdOrZero(reconReport.glClosingNetPayableDecimal, reconReport.glClosingNetPayable)
                val netGlBd = bdOrZero(reconReport.netGlPayableDecimal, reconReport.netGlPayable)
                val manualReconBd = bdOrZero(reconReport.manualTaxAdjustmentsDecimal, reconReport.manualTaxAdjustments)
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
                                "صافي المستحق: لقطات ${fmtDecimal(reconReport.netSnapshotPayableDecimal, reconReport.netSnapshotPayable)} • قيود ${fmtDecimal(reconReport.netJournalPayableDecimal, reconReport.netJournalPayable)} • أستاذ ${fmtDecimal(reconReport.netGlPayableDecimal, reconReport.netGlPayable)} • تقرير ${fmtDecimal(reconReport.netReportPayableDecimal, reconReport.netReportPayable)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily
                            )
                            if (glOpeningNetBd.compareTo(BigDecimal.ZERO) != 0 || glClosingNetBd.compareTo(netGlBd) != 0 || manualReconBd.compareTo(BigDecimal.ZERO) != 0) {
                                Text(
                                    "الأستاذ (افتتاحي ${fmtDecimal(reconReport.glOpeningNetPayableDecimal, reconReport.glOpeningNetPayable)} • ختامي ${fmtDecimal(reconReport.glClosingNetPayableDecimal, reconReport.glClosingNetPayable)}) • تسويات يدوية ${fmtDecimal(reconReport.manualTaxAdjustmentsDecimal, reconReport.manualTaxAdjustments)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            }
                            val glScopeLabel = when (reconReport.glBalanceCheckStatus) {
                                "APPLIED" -> "فحص رصيد الأستاذ المحفوظ: مفعّل ومنطبق"
                                "SKIPPED_PARTIAL_OR_BRANCH_FILTER" -> "فحص رصيد الأستاذ المحفوظ: متخطى (${reconReport.glBalanceSkippedReason ?: "نطاق التصفية الجزئي أو الفرعي"})"
                                else -> "فحص رصيد الأستاذ المحفوظ: غير متاح في الوضع المحلي (${reconReport.glBalanceSkippedReason ?: "UNSUPPORTED_LOCAL_MODE"})"
                            }
                            Text(
                                glScopeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("tax_recon_gl_balance_status")
                            )
                        }
                    }
                }

                if (reconReport.hasBranchResolutionIssues) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = DraftAmberBg.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, DraftAmber.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth().testTag("tax_recon_branch_diagnostics_card")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = DraftAmber)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "تشخيص دقة الفروع وسلاسل القيود العكسية",
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DraftAmber
                                )
                                Text(
                                    "غير محدد الفرع: ${reconReport.unresolvableBranchCount} (${fmtDecimal(reconReport.unresolvableTaxTotalDecimal, reconReport.unresolvableTaxTotal)}) • تضارب فرع: ${reconReport.branchConflictCount} (${fmtDecimal(reconReport.branchConflictTaxTotalDecimal, reconReport.branchConflictTaxTotal)}) • سلاسل عكسية تالفة: ${reconReport.brokenReversalCount} (${fmtDecimal(reconReport.brokenReversalTaxTotalDecimal, reconReport.brokenReversalTaxTotal)})",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            }
                        }
                    }
                }

                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    item { SectionHeader("فحص الحسابات الضريبية (${reconReport.accountChecks.size})") }
                    items(reconReport.accountChecks, key = { it.accountId }) { chk ->
                        val chkManualBd = bdOrZero(chk.manualAdjustmentsTotalDecimal, chk.manualAdjustmentsTotal)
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
                                    "لقطات الفواتير: ${fmtDecimal(chk.invoiceSnapshotTotalDecimal, chk.invoiceSnapshotTotal)} • قيود اليومية: ${fmtDecimal(chk.journalTaxLinesTotalDecimal, chk.journalTaxLinesTotal)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                                Text(
                                    "الأستاذ العام (حركة الفترة): ${fmtDecimal(chk.glLedgerBalanceDecimal, chk.glLedgerBalance)} • التقرير الضريبي: ${fmtDecimal(chk.reportTaxTotalDecimal, chk.reportTaxTotal)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                                val glTableSuffix = if (chk.glBalanceTableAmount != null || chk.glBalanceTableAmountDecimal != null) {
                                    " • جدول الأرصدة ${fmtDecimal(chk.glBalanceTableAmountDecimal, chk.glBalanceTableAmount ?: 0.0)}"
                                } else ""
                                Text(
                                    "الأستاذ (افتتاحي ${fmtDecimal(chk.glOpeningBalanceDecimal, chk.glOpeningBalance)} • ختامي ${fmtDecimal(chk.glClosingBalanceDecimal, chk.glClosingBalance)})" +
                                        (if (chkManualBd.compareTo(BigDecimal.ZERO) != 0) " • يدوي ${fmtDecimal(chk.manualAdjustmentsTotalDecimal, chk.manualAdjustmentsTotal)}" else "") +
                                        glTableSuffix,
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
                                            "${docTypeAr(d.sourceType)} ${d.documentNo?.let { "#$it" } ?: ""}",
                                            fontWeight = FontWeight.Bold,
                                            color = if (isError) DebitCrimson else DraftAmber
                                        )
                                        Text(
                                            "فرق: ${fmtDecimal(d.differenceDecimal, d.difference)}",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isError) DebitCrimson else DraftAmber
                                        )
                                    }
                                    Text(d.description, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        "المتوقع: ${fmtDecimal(d.expectedAmountDecimal, d.expectedAmount)} • المسجل: ${fmtDecimal(d.recordedAmountDecimal, d.recordedAmount)}",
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
    "MANUAL" -> "قيد يدوي"
    "BRANCH_CONFLICT" -> "تضارب فرع"
    "UNRESOLVABLE_BRANCH" -> "فرع غير محدد"
    "TAX_ACCOUNT_UNLINKED" -> "حساب ضريبي غير مربوط"
    "GL_BALANCE_DRIFT" -> "انحراف رصيد الأستاذ المحفوظ"
    "REVERSAL_CROSS_PERIOD" -> "قيد عكسي عبر فترتين"
    "TAX_ACCOUNT_DUAL" -> "حساب ضريبي مزدوج الاتجاه"
    "TAX_CONFIG" -> "إعداد ضريبة"
    else -> src
}
