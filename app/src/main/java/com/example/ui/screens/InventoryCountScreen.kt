package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.network.*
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
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InventoryCountScreen(state: AccountingUiState, vm: AccountingViewModel) {
    var activeTab by remember { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = activeTab) {
            Tab(
                selected = activeTab == 0,
                onClick = { activeTab = 0 },
                text = { Text("جلسات الجرد الفعلي (${state.stockCountSessions.size})") },
                modifier = Modifier.testTag("tab_stock_count_sessions")
            )
            Tab(
                selected = activeTab == 1,
                onClick = { activeTab = 1 },
                text = { Text("التسويات المخزنية (${state.adjustments.size})") },
                modifier = Modifier.testTag("tab_inventory_adjustments")
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (activeTab == 0) {
                PhysicalStockCountTab(state, vm)
            } else {
                ControlledAdjustmentsTab(state, vm)
            }
        }
    }
}

@Composable
private fun PhysicalStockCountTab(state: AccountingUiState, vm: AccountingViewModel) {
    val canAdd = state.currentUser?.hasPermission(AppSection.INVENTORY_COUNT, PermissionAction.ADD) ?: true
    val canEdit = state.currentUser?.hasPermission(AppSection.INVENTORY_COUNT, PermissionAction.EDIT) ?: true
    val canPost = state.currentUser?.hasPermission(AppSection.INVENTORY_COUNT, PermissionAction.POST) ?: true
    val canDelete = state.currentUser?.hasPermission(AppSection.INVENTORY_COUNT, PermissionAction.DELETE) ?: true

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }

    var showCreateDialog by remember { mutableStateOf(false) }
    var showBarcodeScanner by remember { mutableStateOf(false) }
    var showConflictPostDialog by remember { mutableStateOf(false) }
    var manualBarcode by remember { mutableStateOf("") }

    val filtered = remember(state.stockCountSessions, search, filter) {
        state.stockCountSessions.filter { s ->
            val matchText = search.isBlank() ||
                s.no.toString().contains(search) ||
                s.warehouseName.contains(search, true) ||
                (s.note ?: "").contains(search, true)
            val matchFilter = when (filter) {
                "مفتوحة" -> s.status == "draft" || s.status == "in_progress"
                "معتمدة" -> s.status == "posted"
                "ملغاة" -> s.status == "cancelled"
                else -> true
            }
            matchText && matchFilter
        }
    }
    val selected = filtered.getOrNull(selectedIdx)

    var countedInputs by remember(selected?.id, selected?.items) {
        mutableStateOf(
            selected?.items?.associate { it.id to (it.countedQtyBaseDecimal?.takeIf { s -> s.isNotBlank() } ?: it.countedQtyBase?.toString() ?: "") } ?: emptyMap()
        )
    }

    if (showCreateDialog) {
        var whId by remember { mutableIntStateOf(state.warehouses.firstOrNull { it.isActive }?.id ?: 1) }
        var date by remember { mutableStateOf(currentDateTimeString(includeTime = true)) }
        var note by remember { mutableStateOf("جلسة جرد فعلي دوري") }
        BackHandler { showCreateDialog = false }
        Dialog(
            onDismissRequest = { showCreateDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.92f).widthIn(max = 480.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("إنشاء جلسة جرد فعلي (التقاط أرصدة المستودع)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    AppDropdown(
                        label = "المستودع *",
                        selectedText = state.warehouses.firstOrNull { it.id == whId }?.name ?: "المستودع الرئيسي",
                        options = state.warehouses.filter { it.isActive }.ifEmpty { state.warehouses },
                        optionLabel = { it.name },
                        onSelect = { whId = it.id }
                    )
                    CompactDateTimeField(value = date, onValueChange = { date = it }, label = "تاريخ الجلسة", includeTime = true)
                    CompactTextField(value = note, onValueChange = { note = it }, label = "ملاحظات", minLines = 2)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { showCreateDialog = false }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("إلغاء") }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                showCreateDialog = false
                                vm.createStockCountSession(whId, date, note.ifBlank { null })
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("confirm_create_count_session_button")
                        ) { Text("بدء الجلسة") }
                    }
                }
            }
        }
    }

    if (showBarcodeScanner && selected != null) {
        BarcodeScannerDialog(
            title = "جرد بالباركود - جلسة #${selected.no}",
            subtitle = "امسح باركود الصنف لزيادة الكمية الفعلية بمقدار 1",
            allowContinuousMode = true,
            onDismiss = { showBarcodeScanner = false },
            onBarcodeScanned = { scannedCode ->
                val result = runBlocking {
                    vm.scanBarcodeInCountSessionDirect(
                        selected.id,
                        StockCountScanRequest(barcode = scannedCode.trim(), incrementBy = 1.0, incrementByDecimal = "1")
                    )
                }
                result.fold(
                    onSuccess = {
                        BarcodeScanFeedback(true, "تم جرد الباركود: ${scannedCode.trim()}")
                    },
                    onFailure = { err ->
                        BarcodeScanFeedback(false, err.message ?: "الباركود غير موجود بالجلسة")
                    }
                )
            }
        )
    }

    if (showConflictPostDialog && selected != null) {
        AlertDialog(
            onDismissRequest = { showConflictPostDialog = false },
            title = { Text("تنبيه تعارض حركات بعد اللقطة", fontWeight = FontWeight.Bold) },
            text = {
                Text("حدثت ${selected.postSnapshotMovementCount} حركة مخزنية في المستودع بعد التقاط أرصدة جلسة الجرد. يُنصح بتحديث اللقطة أولاً أو تأكيد الاعتماد على اللقطة الحالية.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConflictPostDialog = false
                        vm.postStockCountSession(selected.id, allowConflicts = true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DraftAmber),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("اعتماد رغم التعارض") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            showConflictPostDialog = false
                            vm.refreshStockCountSnapshot(selected.id)
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("تحديث اللقطة") }
                    TextButton(
                        onClick = { showConflictPostDialog = false },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("إلغاء") }
                }
            }
        )
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty() && selectedIdx > filtered.lastIndex) selectedIdx = filtered.lastIndex
    }

    MasterDetailScreen(
        title = "جلسات الجرد الفعلي",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "مفتوحة", "معتمدة", "ملغاة"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            mode = ScreenMode.VIEW,
            hasSelection = selected != null,
            isPosted = selected?.status == "posted" || selected?.status == "cancelled",
            onNew = if (canAdd) ({ showCreateDialog = true }) else null
        ),
        itemCard = { s, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("جلسة جرد #${s.no} • ${s.warehouseName}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${s.date} • ${s.items.size} صنف", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val (lbl, pos) = when (s.status) {
                    "posted" -> "معتمدة" to true
                    "cancelled" -> "ملغاة" to false
                    "in_progress" -> "قيد العد" to false
                    else -> "مسودة" to false
                }
                StatusBadge(lbl, pos)
            }
        }
    ) {
        if (selected == null) {
            EmptySelectionHint("لا توجد جلسات جرد فعلي. اضغط جديد لالتقاط أرصدة المستودع والبدء بالعد.")
        } else {
            val isEditable = selected.status == "draft" || selected.status == "in_progress"
            SectionHeader("تفاصيل جلسة الجرد #${selected.no}")
            DetailInfoCard(
                listOf(
                    "المستودع" to selected.warehouseName,
                    "تاريخ الجلسة" to selected.date,
                    "وقت اللقطة" to selected.snapshotAt,
                    "الحالة" to selected.status,
                    "رقم التسوية الناتجة" to (selected.adjustmentId?.toString() ?: "-"),
                    "ملاحظات" to (selected.note ?: "-")
                )
            )

            if (isEditable && selected.hasPostSnapshotMovements) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = DraftAmberBg,
                    border = BorderStroke(1.dp, DraftAmber.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "تنبيه: تمت ${selected.postSnapshotMovementCount} حركة مخزنية بعد التقاط اللقطة.",
                            style = MaterialTheme.typography.bodySmall,
                            color = DraftAmber,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        if (canEdit) {
                            TextButton(
                                onClick = { vm.refreshStockCountSnapshot(selected.id) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("تحديث اللقطة") }
                        }
                    }
                }
            }

            if (isEditable && canEdit) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    CompactTextField(
                        value = manualBarcode,
                        onValueChange = { manualBarcode = it },
                        label = "مسح / إدخال باركود للجرد (+1)",
                        modifier = Modifier.weight(1.3f).testTag("count_session_barcode_input")
                    )
                    FilledTonalButton(
                        onClick = {
                            val code = manualBarcode.trim()
                            if (code.isNotBlank()) {
                                vm.scanBarcodeInCountSession(selected.id, StockCountScanRequest(barcode = code, incrementBy = 1.0, incrementByDecimal = "1"))
                                manualBarcode = ""
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("إضافة") }
                    FilledTonalIconButton(
                        onClick = { showBarcodeScanner = true },
                        modifier = Modifier.size(48.dp).testTag("scan_barcode_count_session_button")
                    ) {
                        Icon(Icons.Filled.QrCodeScanner, contentDescription = "مسح بالكاميرا")
                    }
                }
            }

            SectionHeader("أصناف الجلسة (${selected.items.size})")
            selected.items.forEach { item ->
                val valStr = countedInputs[item.id] ?: (item.countedQtyBaseDecimal?.takeIf { it.isNotBlank() } ?: item.countedQtyBase?.toString() ?: "")
                val countedBd = MoneyMath.bdOrNull(valStr)
                val snapBd = MoneyMath.resolveDtoDecimal(item.snapshotQtyBase, item.snapshotQtyBaseDecimal)
                val diff = if (countedBd != null) countedBd.subtract(snapBd).toDouble() else item.varianceQtyBase
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1.4f)) {
                            Text(item.productName, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                            Text(
                                "لقطة النظام: ${fmtMoney(item.snapshotQtyBase)} • الفارق: ${if (diff > 0) "+" else ""}${fmtMoney(diff)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (diff < 0) DebitCrimson else CreditGreen
                            )
                        }
                        if (isEditable && canEdit) {
                            CompactTextField(
                                value = valStr,
                                onValueChange = { v -> countedInputs = countedInputs + (item.id to v) },
                                label = "الفعلي",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(0.9f)
                            )
                        } else {
                            Text(
                                "الفعلي: ${fmtMoney(item.countedQtyBase ?: item.snapshotQtyBase)}",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            if (isEditable) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (canEdit) {
                        OutlinedButton(
                            onClick = {
                                val updatedItems = selected.items.map { item ->
                                    val cBd = MoneyMath.bdOrNull(countedInputs[item.id]?.trim())
                                    item.copy(
                                        countedQtyBase = cBd?.toDouble(),
                                        countedQtyBaseDecimal = cBd?.stripTrailingZeros()?.toPlainString()
                                    )
                                }
                                vm.updateStockCountItems(selected.id, updatedItems)
                            },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("save_count_items_button")
                        ) { Text("حفظ العد") }
                    }
                    if (canPost) {
                        Button(
                            onClick = {
                                if (selected.hasPostSnapshotMovements) {
                                    showConflictPostDialog = true
                                } else {
                                    vm.postStockCountSession(selected.id, allowConflicts = false)
                                }
                            },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("post_count_session_button")
                        ) { Text("اعتماد الجرد") }
                    }
                    if (canDelete) {
                        IconButton(
                            onClick = { vm.cancelStockCountSession(selected.id) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Filled.Cancel, contentDescription = "إلغاء الجلسة", tint = DebitCrimson)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlledAdjustmentsTab(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    val canPost = state.currentUser?.hasPermission(AppSection.INVENTORY_COUNT, PermissionAction.POST) ?: true

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

    var editingId by remember { mutableIntStateOf(0) }
    var adjNo by remember { mutableIntStateOf(0) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    var date by remember { mutableStateOf(currentDateTimeString(includeTime = true)) }
    var note by remember { mutableStateOf("تسوية مخزنية") }
    var actualCounts by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var lineReasons by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var showReverseConfirm by remember { mutableStateOf(false) }

    val filtered = remember(state.adjustments, search, filter) {
        state.adjustments.filter { adj ->
            val matchText = search.isBlank() ||
                adj.no.toString().contains(search) ||
                adj.warehouseName.contains(search, true) ||
                (adj.note ?: "").contains(search, true)
            val matchFilter = when (filter) {
                "مسودة" -> adj.status == "draft"
                "مرحل" -> adj.status == "posted"
                "معكوس" -> adj.status == "reversed"
                else -> true
            }
            matchText && matchFilter
        }
    }
    val selected = filtered.getOrNull(selectedIdx)

    fun qtyInWh(p: ProductDto, wId: Int): Double =
        p.warehouseStocks.firstOrNull { it.warehouseId == wId }?.quantity
            ?: if (p.warehouseId == wId) p.currentQuantity else 0.0

    fun qtyInWhBd(p: ProductDto, wId: Int): BigDecimal =
        p.warehouseStocks.firstOrNull { it.warehouseId == wId }?.let { MoneyMath.resolveDtoDecimal(it.quantity, it.quantityDecimal) }
            ?: if (p.warehouseId == wId) MoneyMath.resolveDtoDecimal(p.currentQuantity, p.currentQuantityDecimal) else BigDecimal.ZERO

    fun populateForm(adj: InventoryAdjustmentDto?) {
        editingId = adj?.id ?: 0
        adjNo = adj?.no ?: 0
        warehouseId = adj?.warehouseId ?: (state.warehouses.firstOrNull()?.id ?: 1)
        date = adj?.date ?: currentDateTimeString(includeTime = true)
        note = adj?.note ?: "تسوية مخزنية"
        actualCounts = state.products.associate { p ->
            val existing = adj?.items?.firstOrNull { it.productId == p.id }
            val existingStr = existing?.actualQtyDecimal?.takeIf { it.isNotBlank() }
                ?: existing?.actualQty?.toString()
                ?: qtyInWhBd(p, warehouseId).stripTrailingZeros().toPlainString()
            p.id to existingStr
        }
        lineReasons = state.products.associate { p ->
            val existing = adj?.items?.firstOrNull { it.productId == p.id }
            p.id to (existing?.reason ?: "")
        }
    }

    if (showReverseConfirm && selected != null) {
        AlertDialog(
            onDismissRequest = { showReverseConfirm = false },
            title = { Text("تأكيد عكس التسوية #${selected.no}", fontWeight = FontWeight.Bold) },
            text = { Text("سيتم إنشاء تسوية عكسية وقيد محاسبي عكسي يعيد الأرصدة لما قبل الترحيل.") },
            confirmButton = {
                Button(
                    onClick = {
                        showReverseConfirm = false
                        vm.reverseInventoryAdjustment(selected.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DebitCrimson),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("عكس التسوية") }
            },
            dismissButton = {
                TextButton(onClick = { showReverseConfirm = false }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("إلغاء") }
            }
        )
    }

    HandleSelectionDirective(
        section = AppSection.INVENTORY_COUNT,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank() || filter != "الكل",
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = ""; filter = "الكل" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    MasterDetailScreen(
        title = "التسويات المخزنية",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "مسودة", "مرحل", "معكوس"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            isPosted = mode == ScreenMode.VIEW && selected != null && selected.status != "draft",
            onNew = { vm.refreshNextNumbers(); populateForm(null); mode = ScreenMode.NEW },
            onEdit = if (selected != null && selected.status == "draft") ({ populateForm(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = if (mode != ScreenMode.VIEW) ({
                val items = state.products.mapNotNull { p ->
                    val sysBd = qtyInWhBd(p, warehouseId)
                    val actualBd = MoneyMath.bdOrNull(actualCounts[p.id]) ?: sysBd
                    val diffBd = actualBd.subtract(sysBd)
                    val costBd = MoneyMath.resolveDtoDecimal(p.avgCostBase, p.avgCostBaseDecimal)
                    val totalCostBd = diffBd.abs().multiply(costBd)
                    if (diffBd.abs().compareTo(BigDecimal("0.000001")) < 0 && editingId == 0) null
                    else InventoryAdjustmentItemDto(
                        productId = p.id,
                        productName = p.name,
                        systemQty = sysBd.toDouble(),
                        actualQty = actualBd.toDouble(),
                        quantityDifference = diffBd.toDouble(),
                        unitCost = costBd.toDouble(),
                        totalCost = totalCostBd.toDouble(),
                        factorDecimal = "1",
                        systemQtyDecimal = sysBd.stripTrailingZeros().toPlainString(),
                        actualQtyDecimal = actualBd.stripTrailingZeros().toPlainString(),
                        quantityDifferenceDecimal = diffBd.stripTrailingZeros().toPlainString(),
                        unitCostDecimal = costBd.stripTrailingZeros().toPlainString(),
                        totalCostDecimal = totalCostBd.stripTrailingZeros().toPlainString(),
                        reason = lineReasons[p.id]?.ifBlank { note } ?: note
                    )
                }
                if (items.isEmpty()) {
                    vm.notifyError("لا توجد فروقات مسجلة لحفظ التسوية.")
                } else {
                    vm.saveInventoryAdjustmentDraft(
                        InventoryAdjustmentDto(
                            id = editingId,
                            no = if (editingId > 0) adjNo else 0,
                            date = date,
                            warehouseId = warehouseId,
                            note = note,
                            items = items
                        )
                    )
                    mode = ScreenMode.VIEW
                }
            }) else null,
            onPost = if (selected != null && selected.status == "draft") ({ vm.postInventoryAdjustmentById(selected.id) }) else null,
            onDelete = if (selected != null && selected.status == "draft") ({ vm.deleteInventoryAdjustment(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildReportHtml(
                    "محضر تسوية مخزنية #${selected.no}",
                    listOf("الصنف", "النظام", "الفعلي", "الفرق", "التكلفة", "السبب"),
                    selected.items.map {
                        listOf(it.productName, fmtMoney(it.systemQty), fmtMoney(it.actualQty), fmtMoney(it.quantityDifference), fmtMoney(it.totalCost), it.reason ?: "-")
                    }
                )
                PrintHelper.printHtml(context, "تسوية_مخزنية_${selected.no}", html)
            }) else null
        ),
        itemCard = { adj, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("تسوية #${adj.no} (${adj.adjustmentType})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${adj.date} • ${adj.warehouseName}", style = MaterialTheme.typography.bodySmall)
                }
                val (lbl, pos) = when (adj.status) {
                    "posted" -> "مرحل" to true
                    "reversed" -> "معكوس" to false
                    else -> "مسودة" to false
                }
                StatusBadge(lbl, pos)
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) {
                EmptySelectionHint("لا توجد تسويات مخزنية. اضغط جديد لإنشاء مسودة تسوية.")
            } else {
                SectionHeader("تفاصيل التسوية المخزنية #${selected.no}") {
                    if (selected.status == "posted" && canPost) {
                        OutlinedButton(
                            onClick = { showReverseConfirm = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = DebitCrimson),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("reverse_adjustment_button")
                        ) {
                            Icon(Icons.Filled.Undo, contentDescription = "عكس التسوية", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("عكس التسوية")
                        }
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم التسوية" to "#${selected.no}",
                        "النوع" to selected.adjustmentType,
                        "التاريخ" to selected.date,
                        "المستودع" to selected.warehouseName,
                        "الحالة" to selected.status,
                        "رقم القيد المحاسبي" to (selected.journalEntryId?.toString() ?: "-"),
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                SubTableContainer(headers = listOf("المنتج" to 1.6f, "النظام" to 0.8f, "الفعلي" to 0.8f, "الفرق" to 0.8f, "الأثر" to 0.9f)) {
                    selected.items.forEach { it ->
                        Column {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(it.productName, modifier = Modifier.weight(1.6f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                Text(fmtMoney(it.systemQty), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                Text(fmtMoney(it.actualQty), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                Text(fmtMoney(it.quantityDifference), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, color = if (it.quantityDifference >= 0) CreditGreen else DebitCrimson)
                                Text(fmtMoney(it.totalCost), modifier = Modifier.weight(0.9f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            }
                            if (!it.reason.isNullOrBlank()) {
                                Text("السبب: ${it.reason}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إنشاء مسودة تسوية مخزنية" else "تعديل مسودة التسوية #$adjNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && adjNo > 0) adjNo.toString() else state.nextNumbers.adjustment.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم التسوية",
                    modifier = Modifier.weight(0.8f)
                )
                CompactDateTimeField(value = date, onValueChange = { date = it }, label = "التاريخ والوقت", includeTime = true, modifier = Modifier.weight(1.4f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppDropdown(
                    label = "المستودع",
                    selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "المستودع الرئيسي",
                    options = state.warehouses,
                    optionLabel = { it.name },
                    onSelect = { wh ->
                        warehouseId = wh.id
                        actualCounts = state.products.associate { p -> p.id to qtyInWhBd(p, wh.id).stripTrailingZeros().toPlainString() }
                    },
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(value = note, onValueChange = { note = it }, label = "سبب التسوية العام *", modifier = Modifier.weight(1f))
            }
            state.products.forEach { p ->
                val sysBd = qtyInWhBd(p, warehouseId)
                val sysQty = sysBd.toDouble()
                val actualStr = actualCounts[p.id] ?: sysBd.stripTrailingZeros().toPlainString()
                val actualBd = MoneyMath.bdOrNull(actualStr) ?: sysBd
                val diff = actualBd.subtract(sysBd).toDouble()
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1.4f)) {
                                Text(p.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                Text("بالنظام: ${fmtMoney(sysQty)} | الفرق: ${if (diff > 0) "+" else ""}${fmtMoney(diff)}", style = MaterialTheme.typography.labelSmall, color = if (diff >= 0) CreditGreen else DebitCrimson)
                            }
                            CompactTextField(
                                value = actualStr,
                                onValueChange = { v -> actualCounts = actualCounts + (p.id to v) },
                                label = "الفعلي",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(0.9f)
                            )
                        }
                        if (kotlin.math.abs(diff) > 0.0001) {
                            CompactTextField(
                                value = lineReasons[p.id] ?: "",
                                onValueChange = { r -> lineReasons = lineReasons + (p.id to r) },
                                label = "سبب الفارق (اختياري، الافتراضي: السبب العام)"
                            )
                        }
                    }
                }
            }
        }
    }
}
