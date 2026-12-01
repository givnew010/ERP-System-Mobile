package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.PermissionAction
import com.example.ui.hasPermission
import com.example.ui.components.AppDropdown
import com.example.ui.components.CompactDateTimeField
import com.example.ui.components.CompactTextField
import com.example.ui.components.EmptySelectionHint
import com.example.ui.components.SearchableDropdown
import com.example.ui.components.StatusBadge
import com.example.ui.components.fmtMoney
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.PrintHelper

@Composable
fun ReportsScreen(state: AccountingUiState, vm: AccountingViewModel, activeSection: AppSection) {
    val context = LocalContext.current
    val canPrint = state.currentUser?.hasPermission(activeSection, PermissionAction.PRINT) ?: true
    var search by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("الكل") }
    var selectedCustomerId by remember { mutableStateOf<Int?>(null) }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (activeSection) {
            AppSection.REPORTS_SALES -> {
                val filtered = state.salesInvoices.filter { inv ->
                    (selectedCustomerId == null || inv.customerId == selectedCustomerId) &&
                        (search.isBlank() || inv.no.toString().contains(search) || inv.customerName.contains(search, true))
                }
                ReportHeaderBar(
                    title = "تقرير المبيعات (${filtered.size} فاتورة • الإجمالي ${fmtMoney(filtered.sumOf { it.netAmount })} ر.س)",
                    onPrint = if (canPrint) {
                        {
                            val html = PrintHelper.buildReportHtml(
                                "تقرير المبيعات التفصيلي",
                                listOf("رقم الفاتورة", "التاريخ", "العميل", "الدفع", "الحالة", "الصافي"),
                                filtered.map { listOf("#${it.no}", it.date, it.customerName, it.paymentType, it.status, fmtMoney(it.netAmount)) }
                            )
                            PrintHelper.printHtml(context, "تقرير_المبيعات", html)
                        }
                    } else null
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    CompactTextField(
                        value = search,
                        onValueChange = { search = it },
                        label = "بحث برقم الفاتورة أو العميل",
                        modifier = Modifier.weight(1f)
                    )
                    SearchableDropdown(
                        label = "تصفية بالعميل",
                        selectedText = state.customers.firstOrNull { it.id == selectedCustomerId }?.name ?: "جميع العملاء",
                        options = listOf<Int?>(null) + state.customers.map { it.id },
                        optionLabel = { id -> if (id == null) "جميع العملاء" else state.customers.firstOrNull { it.id == id }?.name ?: "" },
                        onSelect = { selectedCustomerId = it },
                        dialogTitle = "تصفية بالعميل",
                        searchPlaceholder = "ابحث باسم العميل...",
                        modifier = Modifier.weight(1f)
                    )
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered) { inv ->
                        ReportRowCard(
                            title = "فاتورة مبيعات #${inv.no} - ${inv.customerName}",
                            subtitle = "${inv.date} • ضريبة: ${fmtMoney(inv.taxAmount)}",
                            amount = "${fmtMoney(inv.netAmount)} ر.س",
                            badge = if (inv.status == "posted") "مرحل" else "مسودة",
                            positive = inv.status == "posted"
                        )
                    }
                }
            }

            AppSection.REPORTS_PRODUCTS -> {
                val filtered = state.products.filter { p ->
                    (selectedCategory == "الكل" || p.categoryName == selectedCategory) &&
                        (search.isBlank() || p.name.contains(search, true))
                }
                ReportHeaderBar(
                    title = "تقرير المنتجات والمخزون (${filtered.size} صنف)",
                    onPrint = if (canPrint) {
                        {
                            val html = PrintHelper.buildReportHtml(
                                "تقرير المنتجات والكميات والأسعار",
                                listOf("الرقم", "المنتج", "التصنيف", "المستودع", "الكمية", "سعر البيع"),
                                filtered.map { p ->
                                    val base = p.units.firstOrNull { it.isBaseUnit } ?: p.units.firstOrNull()
                                    listOf(p.no.toString(), p.name, p.categoryName, p.warehouseName, fmtMoney(p.currentQuantity), fmtMoney(base?.salePrice ?: 0.0))
                                }
                            )
                            PrintHelper.printHtml(context, "تقرير_المنتجات", html)
                        }
                    } else null
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    CompactTextField(
                        value = search,
                        onValueChange = { search = it },
                        label = "بحث باسم المنتج",
                        modifier = Modifier.weight(1f)
                    )
                    AppDropdown(
                        label = "التصنيف",
                        selectedText = selectedCategory,
                        options = listOf("الكل") + state.categories.map { it.name },
                        optionLabel = { it },
                        onSelect = { selectedCategory = it },
                        modifier = Modifier.weight(1f)
                    )
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered) { p ->
                        val base = p.units.firstOrNull { it.isBaseUnit } ?: p.units.firstOrNull()
                        ReportRowCard(
                            title = "${p.no} - ${p.name}",
                            subtitle = "${p.categoryName} • ${p.warehouseName} • تكلفة: ${fmtMoney(base?.costPrice ?: 0.0)}",
                            amount = "الكمية: ${fmtMoney(p.currentQuantity)}",
                            badge = if (p.currentQuantity <= 5) "منخفض" else "متوفر",
                            positive = p.currentQuantity > 5
                        )
                    }
                }
            }

            AppSection.REPORTS_SUPPLIERS -> {
                ReportHeaderBar(
                    title = "تقرير الموردين (${state.suppliers.size})",
                    onPrint = if (canPrint) {
                        {
                            val html = PrintHelper.buildReportHtml(
                                "تقرير أرصدة الموردين",
                                listOf("الرقم", "المورد", "الهاتف", "الرصيد الافتتاحي", "الرصيد الحالي"),
                                state.suppliers.map { listOf(it.no.toString(), it.name, it.phone ?: "-", fmtMoney(it.openingBalance), fmtMoney(it.currentBalance)) }
                            )
                            PrintHelper.printHtml(context, "تقرير_الموردين", html)
                        }
                    } else null
                )
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.suppliers) { s ->
                        ReportRowCard(
                            title = s.name,
                            subtitle = "رقم ${s.no} • ${s.phone ?: "-"}",
                            amount = "${fmtMoney(s.currentBalance)} ر.س",
                            badge = if (s.isActive) "نشط" else "موقوف",
                            positive = s.isActive
                        )
                    }
                }
            }

            AppSection.REPORTS_CUSTOMERS -> {
                ReportHeaderBar(
                    title = "تقرير العملاء (${state.customers.size})",
                    onPrint = if (canPrint) {
                        {
                            val html = PrintHelper.buildReportHtml(
                                "تقرير أرصدة العملاء",
                                listOf("الرقم", "العميل", "الهاتف", "الرصيد الافتتاحي", "الرصيد الحالي"),
                                state.customers.map { listOf(it.no.toString(), it.name, it.phone ?: "-", fmtMoney(it.openingBalance), fmtMoney(it.currentBalance)) }
                            )
                            PrintHelper.printHtml(context, "تقرير_العملاء", html)
                        }
                    } else null
                )
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.customers) { c ->
                        ReportRowCard(
                            title = c.name,
                            subtitle = "رقم ${c.no} • ${c.phone ?: "-"}",
                            amount = "${fmtMoney(c.currentBalance)} ر.س",
                            badge = if (c.isActive) "نشط" else "موقوف",
                            positive = c.isActive
                        )
                    }
                }
            }

            AppSection.REPORTS_AGING -> {
                var agingTab by remember { mutableIntStateOf(0) }
                var asOfDate by remember { mutableStateOf("") }
                var cbFromDate by remember { mutableStateOf("") }
                var cbToDate by remember { mutableStateOf("") }

                TabRow(selectedTabIndex = agingTab) {
                    Tab(selected = agingTab == 0, onClick = { agingTab = 0 }, text = { Text("أعمار ديون العملاء") })
                    Tab(selected = agingTab == 1, onClick = { agingTab = 1 }, text = { Text("أعمار ذمم الموردين") })
                    Tab(selected = agingTab == 2, onClick = { agingTab = 2 }, text = { Text("ملخص النقدية والبنوك") })
                }

                when (agingTab) {
                    0, 1 -> {
                        val isSupplier = agingTab == 1
                        val report = if (isSupplier) state.agingSupplierReport else state.agingCustomerReport
                        ReportHeaderBar(
                            title = if (isSupplier) "تقرير أعمار ذمم الموردين" else "تقرير أعمار ديون العملاء",
                            onPrint = if (canPrint && report != null) {
                                {
                                    val html = PrintHelper.buildReportHtml(
                                        title = if (isSupplier) "أعمار ذمم الموردين (${report.asOfDate})" else "أعمار ديون العملاء (${report.asOfDate})",
                                        headers = listOf("الاسم", "0-30 يوم", "31-60 يوم", "61-90 يوم", "+90 يوم", "الإجمالي"),
                                        rows = report.rows.map {
                                            listOf(
                                                it.entityName,
                                                fmtMoney(it.current0To30),
                                                fmtMoney(it.days31To60),
                                                fmtMoney(it.days61To90),
                                                fmtMoney(it.over90Days),
                                                fmtMoney(it.totalOutstanding)
                                            )
                                        },
                                        summaryPairs = listOf(
                                            "0-30 يوم" to fmtMoney(report.total0To30),
                                            "31-60 يوم" to fmtMoney(report.total31To60),
                                            "61-90 يوم" to fmtMoney(report.total61To90),
                                            "+90 يوم" to fmtMoney(report.totalOver90),
                                            "الإجمالي" to "${fmtMoney(report.grandTotal)} ر.س"
                                        )
                                    )
                                    PrintHelper.printHtml(context, if (isSupplier) "أعمار_الموردين" else "أعمار_العملاء", html)
                                }
                            } else null
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                            CompactDateTimeField(
                                value = asOfDate,
                                onValueChange = { asOfDate = it },
                                label = "كما في تاريخ",
                                includeTime = false,
                                allowClear = true,
                                modifier = Modifier.weight(1f)
                            )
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
                            if (report.rows.isEmpty()) {
                                EmptySelectionHint("لا توجد ذمم مفتوحة حتى تاريخ ${report.asOfDate}.")
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(report.rows, key = { it.entityId }) { row ->
                                        ReportRowCard(
                                            title = row.entityName,
                                            subtitle = "0-30: ${fmtMoney(row.current0To30)} • 31-60: ${fmtMoney(row.days31To60)} • 61-90: ${fmtMoney(row.days61To90)} • +90: ${fmtMoney(row.over90Days)}",
                                            amount = "${fmtMoney(row.totalOutstanding)} ر.س",
                                            badge = if (row.over90Days > 0) "متأخر +90" else "قائم",
                                            positive = row.over90Days <= 0.0
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        val cb = state.cashBankSummary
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
                                            "صافي السيولة" to "${fmtMoney(cb.totalNetBalance)} ر.س"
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
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(cb.accounts, key = { it.accountId }) { acc ->
                                        ReportRowCard(
                                            title = "${acc.accountCode} - ${acc.accountName}",
                                            subtitle = "وارد: ${fmtMoney(acc.inflowTotal)} • منصرف: ${fmtMoney(acc.outflowTotal)}",
                                            amount = "${fmtMoney(acc.netBalance)} ر.س",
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

            else -> {
                // Financial Reports: Trial Balance + Income Statement + Balance Sheet
                val fin = state.financialReport
                ReportHeaderBar(
                    title = "التقارير المالية (ميزان المراجعة وقائمة الدخل)",
                    onPrint = if (canPrint) {
                        {
                            val rows = (fin?.trialBalance ?: emptyList()).filter { it.isLeaf }.map {
                                listOf(it.code, it.name, fmtMoney(it.debitTotal), fmtMoney(it.creditTotal), fmtMoney(it.balance))
                            }
                            val html = PrintHelper.buildReportHtml(
                                "ميزان المراجعة وقائمة الدخل",
                                listOf("الرمز", "اسم الحساب", "مدين", "دائن", "الرصيد"),
                                rows
                            )
                            PrintHelper.printHtml(context, "التقرير_المالي", html)
                        }
                    } else null
                )
                if (fin != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("إجمالي الإيرادات", fmtMoney(fin.totalRevenue), CreditGreen, Modifier.weight(1f))
                        SummaryStatPill("إجمالي المصاريف", fmtMoney(fin.totalExpense), DebitCrimson, Modifier.weight(1f))
                        SummaryStatPill("صافي الربح", fmtMoney(fin.netProfit), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryStatPill("إجمالي الأصول", fmtMoney(fin.totalAssets), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                        SummaryStatPill("إجمالي الخصوم", fmtMoney(fin.totalLiabilities), DebitCrimson, Modifier.weight(1f))
                        SummaryStatPill("حقوق الملكية", fmtMoney(fin.totalEquity), CreditGreen, Modifier.weight(1f))
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(fin.trialBalance.filter { it.isLeaf }) { acc ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("${acc.code} - ${acc.name}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                        Text(
                                            "رصيد: ${fmtMoney(acc.balance)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text("مدين: ${fmtMoney(acc.debitTotal)}", style = MaterialTheme.typography.bodySmall, color = DebitCrimson, fontFamily = JetBrainsMonoFontFamily)
                                        Text("دائن: ${fmtMoney(acc.creditTotal)}", style = MaterialTheme.typography.bodySmall, color = CreditGreen, fontFamily = JetBrainsMonoFontFamily)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportHeaderBar(title: String, onPrint: (() -> Unit)?) {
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
private fun ReportRowCard(title: String, subtitle: String, amount: String, badge: String, positive: Boolean) {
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
private fun SummaryStatPill(label: String, value: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(value, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = color)
        }
    }
}
