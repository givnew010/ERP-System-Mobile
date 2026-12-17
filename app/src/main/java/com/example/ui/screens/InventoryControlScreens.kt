package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.network.ProductBatchDto
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.PermissionAction
import com.example.ui.components.*
import com.example.ui.hasPermission
import com.example.ui.theme.*
import com.example.util.MoneyMath
import com.example.util.PrintHelper
import java.math.BigDecimal

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProductBatchesScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val canAddOrEdit = state.currentUser?.let {
        it.hasPermission(AppSection.PRODUCT_BATCHES, PermissionAction.ADD) ||
            it.hasPermission(AppSection.PRODUCT_BATCHES, PermissionAction.EDIT)
    } ?: true

    var search by remember { mutableStateOf("") }
    var selectedTab by remember { mutableStateOf("الكل") }
    var editingBatch by remember { mutableStateOf<ProductBatchDto?>(null) }

    val filtered = remember(state.batches, search, selectedTab) {
        state.batches.filter { b ->
            val matchText = search.isBlank() ||
                b.productName.contains(search, true) ||
                b.batchNo.contains(search, true) ||
                b.warehouseName.contains(search, true)
            val matchTab = when (selectedTab) {
                "قريب الانتهاء" -> b.expiryAlertLevel == "EXPIRING_SOON"
                "منتهي الصلاحية" -> b.status == "EXPIRED" || b.expiryAlertLevel == "EXPIRED"
                "موقوف" -> b.status == "BLOCKED"
                else -> true
            }
            matchText && matchTab
        }
    }

    if (editingBatch != null) {
        val initial = editingBatch!!
        var productId by remember(initial) { mutableIntStateOf(initial.productId) }
        var warehouseId by remember(initial) { mutableIntStateOf(initial.warehouseId) }
        var batchNo by remember(initial) { mutableStateOf(initial.batchNo) }
        var mfgDate by remember(initial) { mutableStateOf(initial.manufacturingDate ?: "") }
        var expiryDate by remember(initial) { mutableStateOf(initial.expiryDate ?: "") }
        var qtyStr by remember(initial) { mutableStateOf(initial.remainingQtyBaseDecimal?.takeIf { it.isNotBlank() } ?: initial.remainingQtyBase.toString()) }
        var status by remember(initial) { mutableStateOf(if (initial.status == "BLOCKED") "BLOCKED" else "ACTIVE") }

        BackHandler { editingBatch = null }
        Dialog(
            onDismissRequest = { editingBatch = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.92f).widthIn(max = 520.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (initial.id > 0) "تعديل بيانات التشغيلة" else "إضافة تشغيلة / صلاحية",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(onClick = { editingBatch = null }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                        }
                    }

                    if (initial.id == 0) {
                        SearchableDropdown(
                            label = "المنتج *",
                            selectedText = state.products.firstOrNull { it.id == productId }?.name ?: "اختر المنتج",
                            options = state.products,
                            optionLabel = { it.name },
                            optionSubLabel = { "رقم ${it.no} • باركود: ${it.barcode ?: "-"}" },
                            onSelect = { productId = it.id }
                        )
                        AppDropdown(
                            label = "المستودع *",
                            selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "المستودع الرئيسي",
                            options = state.warehouses,
                            optionLabel = { it.name },
                            onSelect = { warehouseId = it.id }
                        )
                    } else {
                        DetailInfoCard(
                            listOf(
                                "المنتج" to initial.productName,
                                "المستودع" to initial.warehouseName,
                                "الكمية المتبقية" to fmtMoney(initial.remainingQtyBase)
                            )
                        )
                    }

                    CompactTextField(
                        value = batchNo,
                        onValueChange = { batchNo = it },
                        readOnly = initial.id > 0,
                        enabled = initial.id == 0,
                        label = "رقم التشغيلة (Batch No) *"
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactDateTimeField(
                            value = mfgDate,
                            onValueChange = { mfgDate = it },
                            label = "تاريخ الإنتاج",
                            includeTime = false,
                            allowClear = true,
                            modifier = Modifier.weight(1f)
                        )
                        CompactDateTimeField(
                            value = expiryDate,
                            onValueChange = { expiryDate = it },
                            label = "تاريخ الانتهاء",
                            includeTime = false,
                            allowClear = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (initial.id == 0) {
                        CompactTextField(
                            value = qtyStr,
                            onValueChange = { qtyStr = it },
                            label = "الكمية (ملاحظة: تسجيل تشغيلة لا يعدّل الرصيد الإجمالي إلا عبر الفواتير/التسويات)",
                            keyboardType = KeyboardType.Decimal
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("ACTIVE" to "نشطة", "BLOCKED" to "موقوفة للصرف").forEach { (code, lbl) ->
                            FilterChip(
                                selected = status == code,
                                onClick = { status = code },
                                label = { Text(lbl) }
                            )
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { editingBatch = null }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                            Text("إلغاء")
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                if (batchNo.isNotBlank()) {
                                    val qtyBd = MoneyMath.bdOrNull(qtyStr) ?: MoneyMath.resolveDtoDecimal(initial.remainingQtyBase, initial.remainingQtyBaseDecimal)
                                    val qtyDecimal = qtyBd.stripTrailingZeros().toPlainString()
                                    val unitCostBd = MoneyMath.resolveDtoDecimal(initial.unitCostBase, initial.unitCostBaseDecimal)
                                    val unitCostDecimal = initial.unitCostBaseDecimal?.takeIf { it.isNotBlank() }
                                        ?: unitCostBd.stripTrailingZeros().toPlainString()
                                    vm.saveBatchMetadata(
                                        initial.copy(
                                            productId = productId,
                                            warehouseId = warehouseId,
                                            batchNo = batchNo.trim(),
                                            manufacturingDate = mfgDate.ifBlank { null },
                                            expiryDate = expiryDate.ifBlank { null },
                                            receivedQtyBase = if (initial.id == 0) qtyBd.toDouble() else initial.receivedQtyBase,
                                            remainingQtyBase = if (initial.id == 0) qtyBd.toDouble() else initial.remainingQtyBase,
                                            receivedQtyBaseDecimal = if (initial.id == 0) qtyDecimal else initial.receivedQtyBaseDecimal,
                                            remainingQtyBaseDecimal = if (initial.id == 0) qtyDecimal else initial.remainingQtyBaseDecimal,
                                            unitCostBaseDecimal = unitCostDecimal,
                                            status = status
                                        )
                                    )
                                    editingBatch = null
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("save_batch_button")
                        ) { Text("حفظ") }
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 960.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("الدفعات وتواريخ الصلاحية (${filtered.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (canAddOrEdit) {
                    Button(
                        onClick = {
                            editingBatch = ProductBatchDto(
                                productId = state.products.firstOrNull()?.id ?: 1,
                                warehouseId = state.warehouses.firstOrNull()?.id ?: 1,
                                batchNo = ""
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("new_batch_button")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "إضافة تشغيلة", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("إضافة تشغيلة")
                    }
                }
            }

            state.expiryAlerts?.let { alerts ->
                if (alerts.expiredCount > 0 || alerts.expiringSoonCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (alerts.expiredCount > 0) DebitCrimsonBg else DraftAmberBg,
                        border = BorderStroke(1.dp, (if (alerts.expiredCount > 0) DebitCrimson else DraftAmber).copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Filled.Warning,
                                contentDescription = "تنبيه صلاحية",
                                tint = if (alerts.expiredCount > 0) DebitCrimson else DraftAmber
                            )
                            Text(
                                "تنبيه الصلاحية (${alerts.warningDays} يوم): منتهي (${alerts.expiredCount}) • قريب الانتهاء (${alerts.expiringSoonCount})",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = if (alerts.expiredCount > 0) DebitCrimson else DraftAmber
                            )
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = "ابحث باسم المنتج أو رقم التشغيلة أو المستودع...",
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "بحث", modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1f)
                )
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("الكل", "قريب الانتهاء", "منتهي الصلاحية", "موقوف").forEach { tab ->
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        label = { Text(tab) }
                    )
                }
            }

            if (filtered.isEmpty()) {
                EmptySelectionHint("لا توجد تشغيلات مطابقة للفلتر الحالي.")
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                    items(filtered, key = { it.id }) { batch ->
                        val alertColor = when {
                            batch.status == "BLOCKED" -> DebitCrimson
                            batch.status == "EXPIRED" || batch.expiryAlertLevel == "EXPIRED" -> DebitCrimson
                            batch.expiryAlertLevel == "EXPIRING_SOON" -> DraftAmber
                            else -> CreditGreen
                        }
                        val statusText = when {
                            batch.status == "BLOCKED" -> "موقوف"
                            batch.status == "EXPIRED" || batch.expiryAlertLevel == "EXPIRED" -> "منتهي"
                            batch.status == "DEPLETED" -> "منفد"
                            batch.expiryAlertLevel == "EXPIRING_SOON" -> "قريب الانتهاء"
                            else -> "ساري"
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("${batch.productName} • تشغيلة: ${batch.batchNo}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                    Text("${batch.warehouseName} • الانتهاء: ${batch.expiryDate ?: "بدون"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        "المتبقي: ${fmtMoney(batch.remainingQtyBase)} / المستلم: ${fmtMoney(batch.receivedQtyBase)}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    StatusBadge(statusText, alertColor == CreditGreen)
                                    if (canAddOrEdit) {
                                        TextButton(
                                            onClick = { editingBatch = batch },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                        ) { Text("تعديل / حالة") }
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
fun StockMovementsScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var selectedProductId by remember { mutableStateOf<Int?>(null) }
    var selectedWarehouseId by remember { mutableStateOf<Int?>(null) }
    var movementType by remember { mutableStateOf("ALL") }
    var fromDate by remember { mutableStateOf("") }
    var toDate by remember { mutableStateOf("") }

    val movements = state.filteredStockMovements ?: state.stockMovements

    val movementTypes = listOf(
        "ALL" to "جميع الحركات",
        "PURCHASE_IN" to "شراء وارد",
        "SALE_OUT" to "بيع صادر",
        "SALE_RETURN" to "مردود مبيعات",
        "PURCHASE_RETURN" to "مردود مشتريات",
        "TRANSFER_IN" to "تحويل وارد",
        "TRANSFER_OUT" to "تحويل صادر",
        "ADJUSTMENT_IN" to "تسوية زيادة",
        "ADJUSTMENT_OUT" to "تسوية عجز",
        "INVENTORY_COUNT" to "جرد فعلي"
    )

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 1000.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("دفتر حركة المخزون (${movements.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                FilledTonalButton(
                    onClick = {
                        val html = PrintHelper.buildReportHtml(
                            "سجل حركات المخزون التفصيلي",
                            listOf("التاريخ", "الصنف", "المستودع", "النوع", "وارد", "صادر", "قبل -> بعد", "التشغيلة"),
                            movements.map { m ->
                                listOf(
                                    m.date,
                                    m.productName,
                                    m.warehouseName,
                                    m.movementType,
                                    fmtMoney(m.quantityBaseIn),
                                    fmtMoney(m.quantityBaseOut),
                                    "${fmtMoney(m.beforeQtyBase)} -> ${fmtMoney(m.afterQtyBase)}",
                                    m.batchNo ?: "-"
                                )
                            }
                        )
                        PrintHelper.printHtml(context, "حركة_المخزون", html)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Filled.Print, contentDescription = "طباعة", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("طباعة")
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchableDropdown(
                            label = "المنتج",
                            selectedText = state.products.firstOrNull { it.id == selectedProductId }?.name ?: "جميع المنتجات",
                            options = listOf<com.example.data.network.ProductDto?>(null) + state.products,
                            optionLabel = { it?.name ?: "جميع المنتجات" },
                            onSelect = { selectedProductId = it?.id },
                            modifier = Modifier.weight(1f)
                        )
                        AppDropdown(
                            label = "المستودع",
                            selectedText = state.warehouses.firstOrNull { it.id == selectedWarehouseId }?.name ?: "جميع المستودعات",
                            options = listOf<com.example.data.network.WarehouseDto?>(null) + state.warehouses,
                            optionLabel = { it?.name ?: "جميع المستودعات" },
                            onSelect = { selectedWarehouseId = it?.id },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppDropdown(
                            label = "نوع الحركة",
                            selectedText = movementTypes.firstOrNull { it.first == movementType }?.second ?: "جميع الحركات",
                            options = movementTypes,
                            optionLabel = { it.second },
                            onSelect = { movementType = it.first },
                            modifier = Modifier.weight(1f)
                        )
                        CompactDateTimeField(
                            value = fromDate,
                            onValueChange = { fromDate = it },
                            label = "من تاريخ",
                            includeTime = false,
                            allowClear = true,
                            modifier = Modifier.weight(0.9f)
                        )
                        CompactDateTimeField(
                            value = toDate,
                            onValueChange = { toDate = it },
                            label = "إلى تاريخ",
                            includeTime = false,
                            allowClear = true,
                            modifier = Modifier.weight(0.9f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                vm.filterStockMovements(selectedProductId, selectedWarehouseId, movementType, fromDate, toDate)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("apply_movements_filter_button")
                        ) {
                            Icon(Icons.Filled.FilterList, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("تطبيق الفلترة")
                        }
                        OutlinedButton(
                            onClick = {
                                selectedProductId = null
                                selectedWarehouseId = null
                                movementType = "ALL"
                                fromDate = ""
                                toDate = ""
                                vm.clearFilteredStockMovements()
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("إعادة ضبط") }
                    }
                }
            }

            if (movements.isEmpty()) {
                EmptySelectionHint("لا توجد حركات مخزنية مطابقة.")
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                    items(movements, key = { it.id }) { m ->
                        val isInbound = m.quantityBaseIn > 0.0
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1.4f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(m.productName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                        if (m.isReversal) {
                                            StatusBadge("عكسية", false)
                                        }
                                    }
                                    Text("${m.warehouseName} • ${m.date}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        "${m.movementType} (${m.referenceType} #${m.referenceId})" + (m.batchNo?.let { " • تشغيلة: $it" } ?: ""),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    if (!m.note.isNullOrBlank()) {
                                        Text(m.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        text = if (isInbound) "+${fmtMoney(m.quantityBaseIn)}" else "-${fmtMoney(m.quantityBaseOut)}",
                                        color = if (isInbound) CreditGreen else DebitCrimson,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        "${fmtMoney(m.beforeQtyBase)} ⬅ ${fmtMoney(m.afterQtyBase)}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    Text(
                                        "تكلفة: ${fmtMoney(m.totalCost)}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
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

@Composable
fun InventoryValuationScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    val report = state.inventoryReconciliation

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 1000.dp)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("تقييم ومطابقة المخزون مع الأستاذ (1104)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { vm.loadInventoryReconciliation() },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "تحديث", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تحديث")
                    }
                    if (report != null) {
                        FilledTonalButton(
                            onClick = {
                                val html = PrintHelper.buildReportHtml(
                                    "تقرير تقييم ومطابقة المخزون (${report.costingMethod})",
                                    listOf("الصنف", "المستودع", "الكمية", "متوسط التكلفة", "القيمة", "فارق الحركات"),
                                    report.rows.map { r ->
                                        listOf(
                                            r.productName,
                                            r.warehouseName,
                                            fmtMoney(r.quantityBase),
                                            fmtMoney(r.avgCostBase),
                                            fmtMoney(r.totalValue),
                                            fmtMoney(r.qtyDiscrepancy)
                                        )
                                    }
                                )
                                PrintHelper.printHtml(context, "تقييم_المخزون", html)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Filled.Print, contentDescription = "طباعة", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("طباعة")
                        }
                    }
                }
            }

            if (report == null) {
                EmptySelectionHint("جاري تحميل تقرير تقييم المخزون أو لا تتوفر صلاحية عرض.")
            } else {
                // GL Reconciliation Banner
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (report.isGlReconciled) CreditGreenBg.copy(alpha = 0.65f) else DebitCrimsonBg.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, (if (report.isGlReconciled) CreditGreen else DebitCrimson).copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                if (report.isGlReconciled) Icons.Filled.CheckCircle else Icons.Filled.Error,
                                contentDescription = null,
                                tint = if (report.isGlReconciled) CreditGreen else DebitCrimson
                            )
                            Text(
                                if (report.isGlReconciled)
                                    "التقييم المخزني متطابق تماماً مع حساب المخزون العام (${report.inventoryGlAccountCode})"
                                else
                                    "يوجد فرق بين التقييم المخزني الفعلي ورصيد حساب المخزون العام (${report.inventoryGlAccountCode})",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (report.isGlReconciled) CreditGreen else DebitCrimson
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("التقييم الفعلي (${report.costingMethod})", style = MaterialTheme.typography.labelSmall)
                                Text("${fmtMoney(report.totalPhysicalValuation)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                            }
                            Column {
                                Text("رصيد حساب ${report.inventoryGlAccountCode}", style = MaterialTheme.typography.labelSmall)
                                Text("${fmtMoney(report.inventoryGlBalance)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("الفرق", style = MaterialTheme.typography.labelSmall)
                                Text(
                                    "${fmtMoney(report.glValuationVariance)} ر.س",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    color = if (report.isGlReconciled) CreditGreen else DebitCrimson
                                )
                            }
                        }
                    }
                }

                // Anomaly Counters
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AnomalyMiniCard("أرصدة سالبة", report.negativeStockCount, DebitCrimson, Modifier.weight(1f))
                    AnomalyMiniCard("فروقات حركات", report.movementDiscrepancyCount, DraftAmber, Modifier.weight(1f))
                    AnomalyMiniCard("صفر تكلفة", report.zeroCostIssueCount, DraftAmber, Modifier.weight(1f))
                    AnomalyMiniCard("دفعات منتهية", report.expiredActiveBatchCount, DebitCrimson, Modifier.weight(1f))
                }

                if (report.alerts.isNotEmpty()) {
                    SectionHeader("تنبيهات الرقابة والمطابقة (${report.alerts.size})")
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = DraftAmberBg.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, DraftAmber.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            report.alerts.forEach { alert ->
                                Text("• $alert", style = MaterialTheme.typography.bodySmall, color = DraftAmber, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }

                SectionHeader("تفاصيل تقييم الأصناف بالمستودعات (${report.rows.size})")
                SubTableContainer(headers = listOf("الصنف" to 1.6f, "المستودع" to 1.1f, "الكمية" to 0.8f, "التكلفة" to 0.8f, "الإجمالي" to 1f)) {
                    report.rows.forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1.6f)) {
                                Text(row.productName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                if (row.isNegative || row.isZeroCostWithQty || kotlin.math.abs(row.qtyDiscrepancy) > 0.001) {
                                    Text(
                                        listOfNotNull(
                                            if (row.isNegative) "سالب" else null,
                                            if (row.isZeroCostWithQty) "بدون تكلفة" else null,
                                            if (kotlin.math.abs(row.qtyDiscrepancy) > 0.001) "فارق حركة ${fmtMoney(row.qtyDiscrepancy)}" else null
                                        ).joinToString(" • "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = DebitCrimson
                                    )
                                }
                            }
                            Text(row.warehouseName, modifier = Modifier.weight(1.1f), style = MaterialTheme.typography.bodySmall)
                            Text(fmtMoney(row.quantityBase), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, color = if (row.isNegative) DebitCrimson else MaterialTheme.colorScheme.onSurface)
                            Text(fmtMoney(row.avgCostBase), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                            Text(fmtMoney(row.totalValue), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnomalyMiniCard(title: String, count: Int, alertColor: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    val active = count > 0
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = if (active) alertColor.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (active) alertColor.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(count.toString(), fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, color = if (active) alertColor else CreditGreen)
            Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
