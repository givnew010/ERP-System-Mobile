package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.network.DashboardChartPointDto
import com.example.data.network.DashboardMonthlyPointDto
import com.example.data.network.UserDto
import com.example.ui.AccountingUiState
import com.example.ui.AppSection
import com.example.ui.canView
import com.example.ui.components.AppDropdown
import com.example.ui.components.CompactDateTimeField
import com.example.ui.components.fmtMoney
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.max

@Composable
fun DashboardScreen(
    state: AccountingUiState,
    onNavigate: (AppSection) -> Unit,
    onRefresh: () -> Unit,
    onApplyFilter: (fromDate: String?, toDate: String?, branchId: Int?) -> Unit = { _, _, _ -> }
) {
    val summary = state.summary
    var selectedPreset by remember { mutableStateOf("الكل") }
    var fromDate by remember(state.dashboardFromDate) { mutableStateOf(state.dashboardFromDate ?: "") }
    var toDate by remember(state.dashboardToDate) { mutableStateOf(state.dashboardToDate ?: "") }
    var selectedBranchId by remember(state.dashboardBranchId) { mutableStateOf(state.dashboardBranchId) }
    val canFilterBranch = state.currentUser?.branchId == null && state.branches.size > 1

    fun applyPreset(preset: String) {
        selectedPreset = preset
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        val today = fmt.format(cal.time)
        when (preset) {
            "اليوم" -> {
                fromDate = today
                toDate = today
            }
            "هذا الأسبوع" -> {
                cal.add(Calendar.DAY_OF_YEAR, -6)
                fromDate = fmt.format(cal.time)
                toDate = today
            }
            "هذا الشهر" -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                fromDate = fmt.format(cal.time)
                toDate = today
            }
            "هذا العام" -> {
                cal.set(Calendar.DAY_OF_YEAR, 1)
                fromDate = fmt.format(cal.time)
                toDate = today
            }
            else -> {
                fromDate = ""
                toDate = ""
            }
        }
        onApplyFilter(fromDate.ifBlank { null }, toDate.ifBlank { null }, selectedBranchId)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Executive Hero Header
        Surface(
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth(),
            color = Color.Transparent
        ) {
            Box(
                modifier = Modifier
                    .background(Brush.linearGradient(listOf(EmeraldPrimary, EmeraldPrimaryLight)))
                    .padding(20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "مرحباً، ${state.currentUser?.name ?: "مدير النظام"}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(Modifier.height(4.dp))
                        val rangeText = if (fromDate.isNotBlank() || toDate.isNotBlank()) {
                            "النطاق: ${fromDate.ifBlank { "البداية" }} ← ${toDate.ifBlank { "الآن" }}"
                        } else {
                            "ملخص الأداء المحاسبي والمخزني والضريبي الفوري"
                        }
                        Text(
                            text = rangeText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                    }
                    FilledTonalIconButton(
                        onClick = onRefresh,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = WarmGoldBright,
                            contentColor = EmeraldPrimary
                        ),
                        modifier = Modifier.size(48.dp).testTag("dashboard_refresh_button")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "تحديث البيانات")
                    }
                }
            }
        }

        // Period & Branch Analytics Filter Bar
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("الكل", "اليوم", "هذا الأسبوع", "هذا الشهر", "هذا العام").forEach { preset ->
                        FilterChip(
                            selected = selectedPreset == preset,
                            onClick = { applyPreset(preset) },
                            label = { Text(preset, style = MaterialTheme.typography.labelMedium) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    CompactDateTimeField(
                        value = fromDate,
                        onValueChange = { fromDate = it; selectedPreset = "مخصص" },
                        label = "من تاريخ",
                        includeTime = false,
                        allowClear = true,
                        modifier = Modifier.weight(1f)
                    )
                    CompactDateTimeField(
                        value = toDate,
                        onValueChange = { toDate = it; selectedPreset = "مخصص" },
                        label = "إلى تاريخ",
                        includeTime = false,
                        allowClear = true,
                        modifier = Modifier.weight(1f)
                    )
                    if (canFilterBranch) {
                        AppDropdown(
                            label = "الفرع",
                            selectedText = state.branches.firstOrNull { it.id == selectedBranchId }?.name ?: "كل الفروع",
                            options = listOf<Int?>(null) + state.branches.map { it.id },
                            optionLabel = { id ->
                                if (id == null) "كل الفروع"
                                else state.branches.firstOrNull { it.id == id }?.name ?: ""
                            },
                            onSelect = { selectedBranchId = it },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Button(
                        onClick = { onApplyFilter(fromDate.ifBlank { null }, toDate.ifBlank { null }, selectedBranchId) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("dashboard_apply_filter_button")
                    ) {
                        Text("تطبيق")
                    }
                }
            }
        }

        // Phase 4 Executive KPI Grid
        val cashTotal = summary?.let { s ->
            if (s.cashAndBankBalance != 0.0 || s.bankBalance != 0.0) s.cashAndBankBalance else s.cashBalance
        } ?: 0.0
        val netSalesVal = summary?.let { if (it.netSales != 0.0 || it.totalSalesReturns > 0.0) it.netSales else it.totalSales } ?: 0.0
        val netPurchVal = summary?.let { if (it.netPurchases != 0.0 || it.totalPurchaseReturns > 0.0) it.netPurchases else it.totalPurchases } ?: 0.0

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val cols = if (maxWidth >= 700.dp) 4 else 2
            val kpis = listOf(
                KpiData(
                    title = "صافي المبيعات",
                    value = "${fmtMoney(netSalesVal)} ر.س",
                    subtitle = "${summary?.postedSalesCount ?: 0} فاتورة • مرتجعات: ${fmtMoney(summary?.totalSalesReturns ?: 0.0)}",
                    icon = Icons.Filled.TrendingUp,
                    color = CreditGreen
                ),
                KpiData(
                    title = "صافي الربح",
                    value = "${fmtMoney(summary?.netProfit ?: 0.0)} ر.س",
                    subtitle = "مجمل الربح: ${fmtMoney(summary?.grossProfit ?: 0.0)}",
                    icon = Icons.Filled.Insights,
                    color = if ((summary?.netProfit ?: 0.0) >= 0.0) EmeraldPrimary else DebitCrimson
                ),
                KpiData(
                    title = "النقدية والبنوك",
                    value = "${fmtMoney(cashTotal)} ر.س",
                    subtitle = "صندوق: ${fmtMoney(summary?.cashBalance ?: 0.0)} • بنك: ${fmtMoney(summary?.bankBalance ?: 0.0)}",
                    icon = Icons.Filled.AccountBalanceWallet,
                    color = WarmGold
                ),
                KpiData(
                    title = "المصروفات والمشتريات",
                    value = "${fmtMoney(summary?.totalExpenses ?: 0.0)} ر.س",
                    subtitle = "صافي المشتريات: ${fmtMoney(netPurchVal)}",
                    icon = Icons.Filled.ShoppingBag,
                    color = InfoBlue
                ),
                KpiData(
                    title = "ذمم العملاء",
                    value = "${fmtMoney(summary?.customerReceivables ?: 0.0)} ر.س",
                    subtitle = "${summary?.customersCount ?: 0} عميل مسجل",
                    icon = Icons.Filled.People,
                    color = EmeraldPrimaryLight
                ),
                KpiData(
                    title = "ذمم الموردين",
                    value = "${fmtMoney(summary?.supplierPayables ?: 0.0)} ر.س",
                    subtitle = "${summary?.suppliersCount ?: 0} مورد مسجل",
                    icon = Icons.Filled.LocalShipping,
                    color = SlateSecondary
                ),
                KpiData(
                    title = "قيمة المخزون",
                    value = "${fmtMoney(summary?.inventoryValue ?: 0.0)} ر.س",
                    subtitle = "${summary?.productsCount ?: 0} صنف • نواقص: ${summary?.lowStockCount ?: 0}",
                    icon = Icons.Filled.Inventory2,
                    color = EmeraldPrimary
                ),
                KpiData(
                    title = "صافي الضريبة المستحقة",
                    value = "${fmtMoney(summary?.netTaxPayable ?: 0.0)} ر.س",
                    subtitle = "مخرجات: ${fmtMoney(summary?.outputTaxTotal ?: 0.0)} • مدخلات: ${fmtMoney(summary?.inputTaxTotal ?: 0.0)}",
                    icon = Icons.Filled.ReceiptLong,
                    color = if ((summary?.netTaxPayable ?: 0.0) >= 0.0) DraftAmber else CreditGreen
                )
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                kpis.chunked(cols).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowItems.forEach { kpi ->
                            KpiCard(kpi, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // Actionable Alerts Banner (Phase 3 + Phase 4)
        val expiryAlerts = state.expiryAlerts
        val recon = state.inventoryReconciliation
        val summaryAlerts = summary?.alerts.orEmpty()
        val hasExpiryAlert = (expiryAlerts?.expiredCount ?: 0) > 0 || (expiryAlerts?.expiringSoonCount ?: 0) > 0 ||
            (summary?.expiredBatchesCount ?: 0) > 0 || (summary?.expiringSoonBatchesCount ?: 0) > 0
        val hasReconAlert = (recon?.negativeStockCount ?: 0) > 0 || (recon != null && !recon.isGlReconciled)
        if (hasExpiryAlert || hasReconAlert || summaryAlerts.isNotEmpty()) {
            val isCritical = (expiryAlerts?.expiredCount ?: 0) > 0 ||
                (summary?.expiredBatchesCount ?: 0) > 0 ||
                (recon?.isGlReconciled == false)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isCritical) DebitCrimsonBg.copy(alpha = 0.7f) else DraftAmberBg.copy(alpha = 0.7f),
                border = BorderStroke(1.dp, if (isCritical) DebitCrimson.copy(alpha = 0.45f) else DraftAmber.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = "تنبيهات الرقابة المالية والمخزنية",
                            tint = if (isCritical) DebitCrimson else DraftAmber
                        )
                        Text("تنبيهات الرقابة المالية والمخزنية", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                    }
                    summaryAlerts.distinct().forEach { alertText ->
                        Text("• $alertText", style = MaterialTheme.typography.bodySmall)
                    }
                    if (hasExpiryAlert && expiryAlerts != null) {
                        Text(
                            "• دفعات الصلاحية: ${expiryAlerts.expiredCount} منتهي الصلاحية • ${expiryAlerts.expiringSoonCount} قريب الانتهاء",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (recon != null && recon.negativeStockCount > 0) {
                        Text("• يوجد ${recon.negativeStockCount} صنف برصيد مخزني سالب", style = MaterialTheme.typography.bodySmall, color = DebitCrimson)
                    }
                    if (recon != null && !recon.isGlReconciled) {
                        Text("• فارق مطابقة المخزون مع حساب 1104: ${fmtMoney(recon.glValuationVariance)} ر.س", style = MaterialTheme.typography.bodySmall, color = DebitCrimson)
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (hasExpiryAlert && (state.currentUser?.canView(AppSection.PRODUCT_BATCHES) != false)) {
                            TextButton(
                                onClick = { onNavigate(AppSection.PRODUCT_BATCHES) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("عرض الدفعات") }
                        }
                        if (hasReconAlert && (state.currentUser?.canView(AppSection.INVENTORY_VALUATION) != false)) {
                            TextButton(
                                onClick = { onNavigate(AppSection.INVENTORY_VALUATION) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("تقرير المطابقة") }
                        }
                        if ((summary?.netTaxPayable ?: 0.0) != 0.0 && (state.currentUser?.canView(AppSection.REPORTS_TAX) != false)) {
                            TextButton(
                                onClick = { onNavigate(AppSection.REPORTS_TAX) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("الإقرار الضريبي") }
                        }
                    }
                }
            }
        }

        // Analytics Charts Row (Daily Sales Trend + Monthly Comparison)
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWide = maxWidth >= 700.dp
            if (isWide) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DailySalesTrendChart(
                        points = summary?.dailySalesChart.orEmpty(),
                        modifier = Modifier.weight(1f)
                    )
                    MonthlyComparisonChart(
                        series = summary?.monthlySeries.orEmpty(),
                        modifier = Modifier.weight(1.2f)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DailySalesTrendChart(points = summary?.dailySalesChart.orEmpty(), modifier = Modifier.fillMaxWidth())
                    MonthlyComparisonChart(series = summary?.monthlySeries.orEmpty(), modifier = Modifier.fillMaxWidth())
                }
            }
        }

        // Top 5 Products + Top 5 Customers
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWide = maxWidth >= 700.dp
            if (isWide) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TopProductsCard(state, onNavigate, Modifier.weight(1f))
                    TopCustomersCard(state, onNavigate, Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TopProductsCard(state, onNavigate, Modifier.fillMaxWidth())
                    TopCustomersCard(state, onNavigate, Modifier.fillMaxWidth())
                }
            }
        }

        // Financial Bar Overview + Quick Actions
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWide = maxWidth >= 700.dp
            if (isWide) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FinancialOverviewChart(
                        sales = netSalesVal,
                        purchases = netPurchVal,
                        cash = cashTotal,
                        inventory = summary?.inventoryValue ?: 0.0,
                        modifier = Modifier.weight(1.2f)
                    )
                    QuickActionsCard(
                        currentUser = state.currentUser,
                        onNavigate = onNavigate,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FinancialOverviewChart(
                        sales = netSalesVal,
                        purchases = netPurchVal,
                        cash = cashTotal,
                        inventory = summary?.inventoryValue ?: 0.0,
                        modifier = Modifier.fillMaxWidth()
                    )
                    QuickActionsCard(
                        currentUser = state.currentUser,
                        onNavigate = onNavigate,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Recent Audit / Operations Feed
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "أحدث العمليات المسجلة (سجل المراجعة)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (state.auditLogs.isEmpty()) {
                    Text(
                        "لا توجد عمليات مسجلة بعد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.auditLogs.take(6).forEach { log ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(log.summary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    "${log.tableName} • ${log.userName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                log.action,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class KpiData(
    val title: String,
    val value: String,
    val subtitle: String,
    val icon: ImageVector,
    val color: Color
)

@Composable
private fun KpiCard(data: KpiData, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = data.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(data.color.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(data.icon, contentDescription = data.title, tint = data.color, modifier = Modifier.size(18.dp))
                }
            }
            Text(
                text = data.value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                fontFamily = JetBrainsMonoFontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = data.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DailySalesTrendChart(
    points: List<DashboardChartPointDto>,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("اتجاه المبيعات اليومية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("${points.size} يوم", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (points.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "لا توجد مبيعات مرحلة في النطاق المحدد لعرض الرسم البياني.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val maxVal = max(1.0, points.maxOf { max(it.value, it.secondaryValue) })
                val barColor = EmeraldPrimary.copy(alpha = 0.28f)
                val lineColor = CreditGreen
                val gridColor = OutlineLight.copy(alpha = 0.45f)
                Canvas(modifier = Modifier.fillMaxWidth().height(160.dp)) {
                    // Horizontal guidelines
                    for (i in 1..3) {
                        val gy = size.height * (i / 4f)
                        drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1.5f)
                    }
                    val count = points.size
                    val slotW = size.width / count.coerceAtLeast(1)
                    val barW = (slotW * 0.52f).coerceAtMost(36.dp.toPx())
                    val linePath = Path()
                    points.forEachIndexed { idx, pt ->
                        val ratio = (pt.value / maxVal).toFloat().coerceIn(0.03f, 1f)
                        val h = size.height * ratio
                        val cx = idx * slotW + slotW / 2f
                        val top = size.height - h
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(cx - barW / 2f, top),
                            size = Size(barW, h),
                            cornerRadius = CornerRadius(10f, 10f)
                        )
                        if (idx == 0) linePath.moveTo(cx, top) else linePath.lineTo(cx, top)
                        drawCircle(color = lineColor, radius = 4.dp.toPx(), center = Offset(cx, top))
                    }
                    if (points.size > 1) {
                        drawPath(linePath, color = lineColor, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val sample = if (points.size <= 5) points else listOf(points.first(), points[points.size / 2], points.last())
                    sample.forEach { p ->
                        Text(
                            "${p.label}: ${fmtMoney(p.value)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthlyComparisonChart(
    series: List<DashboardMonthlyPointDto>,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("المقارنة الشهرية (مبيعات / مشتريات / مصاريف / ربح)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            if (series.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "لا توجد بيانات شهرية كافية بعد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val display = series.takeLast(6)
                val maxVal = max(
                    1.0,
                    display.maxOf { max(max(it.sales, it.purchases), max(it.expenses, kotlin.math.abs(it.netProfit))) }
                )
                Canvas(modifier = Modifier.fillMaxWidth().height(160.dp)) {
                    val slotW = size.width / display.size.coerceAtLeast(1)
                    val groupW = slotW * 0.78f
                    val barW = (groupW / 4f - 2.dp.toPx()).coerceAtLeast(4.dp.toPx())
                    display.forEachIndexed { idx, m ->
                        val startX = idx * slotW + (slotW - groupW) / 2f
                        val vals = listOf(
                            m.sales to CreditGreen,
                            m.purchases to InfoBlue,
                            m.expenses to WarmGold,
                            kotlin.math.max(0.0, m.netProfit) to EmeraldPrimary
                        )
                        vals.forEachIndexed { j, (v, col) ->
                            val r = (v / maxVal).toFloat().coerceIn(0.02f, 1f)
                            val bh = size.height * r
                            val bx = startX + j * (barW + 2.dp.toPx())
                            drawRoundRect(
                                color = col,
                                topLeft = Offset(bx, size.height - bh),
                                size = Size(barW, bh),
                                cornerRadius = CornerRadius(6f, 6f)
                            )
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                    display.forEach { m ->
                        Text(m.month, style = MaterialTheme.typography.labelSmall, fontFamily = JetBrainsMonoFontFamily)
                    }
                }
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LegendDot("المبيعات", CreditGreen)
                    LegendDot("المشتريات", InfoBlue)
                    LegendDot("المصاريف", WarmGold)
                    LegendDot("صافي الربح", EmeraldPrimary)
                }
            }
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(color))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun TopProductsCard(
    state: AccountingUiState,
    onNavigate: (AppSection) -> Unit,
    modifier: Modifier = Modifier
) {
    val top = state.summary?.topProducts.orEmpty()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("أعلى 5 أصناف مبيعاً", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (state.currentUser?.canView(AppSection.REPORTS_PRODUCTS) != false) {
                    TextButton(onClick = { onNavigate(AppSection.REPORTS_PRODUCTS) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                        Text("التقرير")
                    }
                }
            }
            if (top.isEmpty()) {
                Text("لا توجد مبيعات أصناف مسجلة في النطاق المحدد.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                top.take(5).forEachIndexed { idx, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${idx + 1}. ${item.productName}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            Text("الكمية المباعة: ${fmtMoney(item.quantitySold)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("${fmtMoney(item.salesTotal)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = CreditGreen)
                    }
                }
            }
        }
    }
}

@Composable
private fun TopCustomersCard(
    state: AccountingUiState,
    onNavigate: (AppSection) -> Unit,
    modifier: Modifier = Modifier
) {
    val top = state.summary?.topCustomers.orEmpty()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("أعلى 5 عملاء تعاملاً", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (state.currentUser?.canView(AppSection.REPORTS_CUSTOMERS) != false) {
                    TextButton(onClick = { onNavigate(AppSection.REPORTS_CUSTOMERS) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                        Text("كشوفات")
                    }
                }
            }
            if (top.isEmpty()) {
                Text("لا توجد فواتير عملاء في النطاق المحدد.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                top.take(5).forEachIndexed { idx, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${idx + 1}. ${item.partnerName}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            Text("${item.invoiceCount} فاتورة • رصيد قائم: ${fmtMoney(item.outstandingBalance)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("${fmtMoney(item.netTotal)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = EmeraldPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun FinancialOverviewChart(
    sales: Double,
    purchases: Double,
    cash: Double,
    inventory: Double,
    modifier: Modifier = Modifier
) {
    val entries = listOf(
        Triple("المبيعات", sales, CreditGreen),
        Triple("المشتريات", purchases, InfoBlue),
        Triple("السيولة", cash, WarmGold),
        Triple("المخزون", inventory, EmeraldPrimary)
    )
    val maxVal = max(1.0, entries.maxOf { kotlin.math.abs(it.second) })

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("مقارنة الأرصدة الرئيسية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Canvas(modifier = Modifier.fillMaxWidth().height(140.dp)) {
                val barCount = entries.size
                val slotWidth = size.width / barCount
                val barWidth = slotWidth * 0.48f
                entries.forEachIndexed { idx, (_, value, color) ->
                    val ratio = (kotlin.math.max(0.0, value) / maxVal).toFloat().coerceIn(0.05f, 1f)
                    val barHeight = size.height * ratio
                    val x = idx * slotWidth + (slotWidth - barWidth) / 2f
                    val y = size.height - barHeight
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x, y),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(14f, 14f)
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                entries.forEach { (label, value, color) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(modifier = Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(color))
                            Text(label, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(fmtMoney(value), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActionsCard(
    currentUser: UserDto?,
    onNavigate: (AppSection) -> Unit,
    modifier: Modifier = Modifier
) {
    val allActions = listOf(
        Triple("فاتورة مبيعات", Icons.Filled.PointOfSale, AppSection.SALES_INVOICE),
        Triple("فاتورة مشتريات", Icons.Filled.ShoppingCart, AppSection.PURCHASE_INVOICE),
        Triple("التقارير المالية", Icons.Filled.AccountBalance, AppSection.REPORTS_FINANCIAL),
        Triple("التقارير الضريبية", Icons.Filled.Receipt, AppSection.REPORTS_TAX),
        Triple("المصاريف والتكاليف", Icons.Filled.MoneyOff, AppSection.EXPENSES),
        Triple("تقييم المخزون", Icons.Filled.Assessment, AppSection.INVENTORY_VALUATION)
    )
    val actions = allActions.filter { (_, _, target) -> currentUser?.canView(target) ?: true }
    if (actions.isEmpty()) return

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("وصول سريع للعمليات والتقارير", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            actions.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { (label, icon, target) ->
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onNavigate(target) },
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
