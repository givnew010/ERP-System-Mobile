package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.network.UserDto
import com.example.ui.AccountingUiState
import com.example.ui.AppSection
import com.example.ui.canView
import com.example.ui.components.fmtMoney
import com.example.ui.theme.*
import kotlin.math.max

@Composable
fun DashboardScreen(
    state: AccountingUiState,
    onNavigate: (AppSection) -> Unit,
    onRefresh: () -> Unit
) {
    val summary = state.summary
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
                        Text(
                            text = "ملخص الأداء المحاسبي والمخزني الفوري",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.8f)
                        )
                    }
                    FilledTonalIconButton(
                        onClick = onRefresh,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = WarmGoldBright,
                            contentColor = EmeraldPrimary
                        ),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "تحديث البيانات")
                    }
                }
            }
        }

        // KPI Grid
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val cols = if (maxWidth >= 700.dp) 4 else 2
            val kpis = listOf(
                KpiData("إجمالي المبيعات", "${fmtMoney(summary?.totalSales ?: 0.0)} ر.س", "${summary?.postedSalesCount ?: 0} فاتورة مرحلة", Icons.Filled.TrendingUp, CreditGreen),
                KpiData("إجمالي المشتريات", "${fmtMoney(summary?.totalPurchases ?: 0.0)} ر.س", "${summary?.postedPurchasesCount ?: 0} فاتورة مرحلة", Icons.Filled.ShoppingBag, InfoBlue),
                KpiData("رصيد الصندوق", "${fmtMoney(summary?.cashBalance ?: 0.0)} ر.س", "السيولة النقدية الحالية", Icons.Filled.AccountBalanceWallet, WarmGold),
                KpiData("قيمة المخزون", "${fmtMoney(summary?.inventoryValue ?: 0.0)} ر.س", "${summary?.productsCount ?: 0} صنف مسجل", Icons.Filled.Inventory2, EmeraldPrimary)
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                kpis.chunked(cols).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        rowItems.forEach { kpi ->
                            KpiCard(kpi, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // Inventory Control Alerts (Phase 3)
        val expiryAlerts = state.expiryAlerts
        val recon = state.inventoryReconciliation
        val hasExpiryAlert = (expiryAlerts?.expiredCount ?: 0) > 0 || (expiryAlerts?.expiringSoonCount ?: 0) > 0
        val hasReconAlert = (recon?.negativeStockCount ?: 0) > 0 || (recon != null && !recon.isGlReconciled)
        if (hasExpiryAlert || hasReconAlert) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if ((expiryAlerts?.expiredCount ?: 0) > 0 || (recon?.isGlReconciled == false)) DebitCrimsonBg.copy(alpha = 0.7f) else DraftAmberBg.copy(alpha = 0.7f),
                border = BorderStroke(
                    1.dp,
                    if ((expiryAlerts?.expiredCount ?: 0) > 0 || (recon?.isGlReconciled == false)) DebitCrimson.copy(alpha = 0.45f) else DraftAmber.copy(alpha = 0.45f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = "تنبيهات الرقابة المخزنية",
                            tint = if ((expiryAlerts?.expiredCount ?: 0) > 0 || (recon?.isGlReconciled == false)) DebitCrimson else DraftAmber
                        )
                        Text("تنبيهات الرقابة المخزنية", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                    }
                    if (hasExpiryAlert && expiryAlerts != null) {
                        Text(
                            "دفعات الصلاحية: ${expiryAlerts.expiredCount} منتهي الصلاحية • ${expiryAlerts.expiringSoonCount} قريب الانتهاء",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (recon != null && recon.negativeStockCount > 0) {
                        Text("تنبيه: يوجد ${recon.negativeStockCount} صنف برصيد مخزني سالب", style = MaterialTheme.typography.bodySmall, color = DebitCrimson)
                    }
                    if (recon != null && !recon.isGlReconciled) {
                        Text("فارق مطابقة المخزون مع حساب 1104: ${fmtMoney(recon.glValuationVariance)} ر.س", style = MaterialTheme.typography.bodySmall, color = DebitCrimson)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasExpiryAlert && (state.currentUser?.canView(AppSection.PRODUCT_BATCHES) != false)) {
                            TextButton(onClick = { onNavigate(AppSection.PRODUCT_BATCHES) }) { Text("عرض الدفعات") }
                        }
                        if (hasReconAlert && (state.currentUser?.canView(AppSection.INVENTORY_VALUATION) != false)) {
                            TextButton(onClick = { onNavigate(AppSection.INVENTORY_VALUATION) }) { Text("تقرير المطابقة") }
                        }
                    }
                }
            }
        }

        // Financial Visual Bar Chart + Quick Actions
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWide = maxWidth >= 700.dp
            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FinancialOverviewChart(
                        sales = summary?.totalSales ?: 0.0,
                        purchases = summary?.totalPurchases ?: 0.0,
                        cash = summary?.cashBalance ?: 0.0,
                        inventory = summary?.inventoryValue ?: 0.0,
                        modifier = Modifier.weight(1.3f)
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
                        sales = summary?.totalSales ?: 0.0,
                        purchases = summary?.totalPurchases ?: 0.0,
                        cash = summary?.cashBalance ?: 0.0,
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
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = data.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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
        Triple("الصندوق", cash, WarmGold),
        Triple("المخزون", inventory, EmeraldPrimary)
    )
    val maxVal = max(1.0, entries.maxOf { it.second })

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("المؤشرات المالية الرئيسية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Canvas(modifier = Modifier.fillMaxWidth().height(150.dp)) {
                val barCount = entries.size
                val slotWidth = size.width / barCount
                val barWidth = slotWidth * 0.48f
                entries.forEachIndexed { idx, (_, value, color) ->
                    val ratio = (value / maxVal).toFloat().coerceIn(0.05f, 1f)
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
        Triple("إضافة منتج", Icons.Filled.Inventory2, AppSection.PRODUCTS),
        Triple("تحويل مخزني", Icons.Filled.SwapHoriz, AppSection.WAREHOUSE_TRANSFERS),
        Triple("الجرد والتسويات", Icons.Filled.FactCheck, AppSection.INVENTORY_COUNT),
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
            Text("وصول سريع للعمليات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
