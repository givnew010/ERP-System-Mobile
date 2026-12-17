package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.launch

@Composable
fun WarehouseTransfersScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canPost = state.currentUser?.hasPermission(AppSection.WAREHOUSE_TRANSFERS, PermissionAction.POST) ?: true

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

    val filtered = remember(state.warehouseTransfers, search, filter) {
        state.warehouseTransfers.filter { tr ->
            val matchText = search.isBlank() ||
                tr.no.toString().contains(search) ||
                tr.fromWarehouseName.contains(search, true) ||
                tr.toWarehouseName.contains(search, true) ||
                (tr.note ?: "").contains(search, true)
            val matchFilter = when (filter) {
                "مسودة" -> tr.status == "draft"
                "مرحل" -> tr.status == "posted"
                "معكوس" -> tr.status == "reversed"
                else -> true
            }
            matchText && matchFilter
        }
    }
    val selected = filtered.getOrNull(selectedIdx)

    val activeWarehouses = remember(state.warehouses) {
        state.warehouses.filter { it.isActive }.ifEmpty { state.warehouses }
    }

    var editingId by remember { mutableIntStateOf(0) }
    var transferNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(currentDateTimeString(includeTime = true)) }
    var fromWarehouseId by remember { mutableIntStateOf(activeWarehouses.firstOrNull()?.id ?: 1) }
    var toWarehouseId by remember { mutableIntStateOf(activeWarehouses.getOrNull(1)?.id ?: activeWarehouses.firstOrNull()?.id ?: 1) }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<WarehouseTransferItemDto>>(emptyList()) }

    var showReverseConfirm by remember { mutableStateOf(false) }
    var showBarcodeScanner by remember { mutableStateOf(false) }
    var manualBarcode by remember { mutableStateOf("") }

    fun productQtyInWarehouse(p: ProductDto, wId: Int): Double {
        return p.warehouseStocks.firstOrNull { it.warehouseId == wId }?.quantity
            ?: if (p.warehouseId == wId) p.currentQuantity else 0.0
    }

    fun prepareNew() {
        editingId = 0
        transferNo = 0
        date = currentDateTimeString(includeTime = true)
        fromWarehouseId = activeWarehouses.firstOrNull()?.id ?: 1
        toWarehouseId = activeWarehouses.firstOrNull { it.id != fromWarehouseId }?.id ?: fromWarehouseId
        note = ""
        val firstProd = state.products.firstOrNull()
        val firstUnit = firstProd?.units?.firstOrNull { it.isBaseUnit } ?: firstProd?.units?.firstOrNull()
        items = if (firstProd != null) {
            val factorBd = MoneyMath.resolveOptionalDtoDecimal(firstUnit?.factor, firstUnit?.factorDecimal) ?: BigDecimal.ONE
            val costBd = MoneyMath.resolveDtoDecimal(firstProd.avgCostBase, firstProd.avgCostBaseDecimal)
            val factorStr = factorBd.stripTrailingZeros().toPlainString()
            listOf(
                WarehouseTransferItemDto(
                    productId = firstProd.id,
                    productName = firstProd.name,
                    unitName = firstUnit?.unitName ?: "حبة",
                    factor = factorBd.toDouble(),
                    quantity = 1.0,
                    baseQuantity = factorBd.toDouble(),
                    unitCostBase = costBd.toDouble(),
                    factorDecimal = factorStr,
                    quantityDecimal = "1",
                    baseQuantityDecimal = factorStr,
                    unitCostBaseDecimal = costBd.stripTrailingZeros().toPlainString()
                )
            )
        } else emptyList()
    }

    fun populateForm(tr: WarehouseTransferDto) {
        editingId = tr.id
        transferNo = tr.no
        date = tr.date
        fromWarehouseId = tr.fromWarehouseId
        toWarehouseId = tr.toWarehouseId
        note = tr.note ?: ""
        items = tr.items
    }

    fun addOrIncrementByProduct(prod: ProductDto) {
        val u = prod.units.firstOrNull { it.isBaseUnit } ?: prod.units.firstOrNull()
        val factorBd = MoneyMath.resolveOptionalDtoDecimal(u?.factor, u?.factorDecimal) ?: BigDecimal.ONE
        val costBd = MoneyMath.resolveDtoDecimal(prod.avgCostBase, prod.avgCostBaseDecimal)
        val mutable = items.toMutableList()
        val existingIdx = mutable.indexOfFirst { it.productId == prod.id && it.unitName == (u?.unitName ?: "حبة") }
        if (existingIdx >= 0) {
            val cur = mutable[existingIdx]
            val curFactorBd = MoneyMath.resolveDtoDecimal(cur.factor, cur.factorDecimal)
            val newQtyBd = MoneyMath.resolveDtoDecimal(cur.quantity, cur.quantityDecimal).add(BigDecimal.ONE)
            val newBaseBd = newQtyBd.multiply(curFactorBd)
            mutable[existingIdx] = cur.copy(
                quantity = newQtyBd.toDouble(),
                baseQuantity = newBaseBd.toDouble(),
                quantityDecimal = newQtyBd.stripTrailingZeros().toPlainString(),
                baseQuantityDecimal = newBaseBd.stripTrailingZeros().toPlainString()
            )
        } else {
            val factorStr = factorBd.stripTrailingZeros().toPlainString()
            mutable.add(
                WarehouseTransferItemDto(
                    productId = prod.id,
                    productName = prod.name,
                    unitName = u?.unitName ?: "حبة",
                    factor = factorBd.toDouble(),
                    quantity = 1.0,
                    baseQuantity = factorBd.toDouble(),
                    unitCostBase = costBd.toDouble(),
                    factorDecimal = factorStr,
                    quantityDecimal = "1",
                    baseQuantityDecimal = factorStr,
                    unitCostBaseDecimal = costBd.stripTrailingZeros().toPlainString()
                )
            )
        }
        items = mutable
    }

    if (showReverseConfirm && selected != null) {
        AlertDialog(
            onDismissRequest = { showReverseConfirm = false },
            title = { Text("تأكيد عكس التحويل المخزني #${selected.no}", fontWeight = FontWeight.Bold) },
            text = {
                Text("سيتم إنشاء تحويل عكسي يعيد الكميات من «${selected.toWarehouseName}» إلى «${selected.fromWarehouseName}» مع حفظ أثر الحركات المخزنية بالكامل.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showReverseConfirm = false
                        vm.reverseWarehouseTransfer(selected.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("confirm_reverse_transfer_button")
                ) { Text("عكس التحويل") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showReverseConfirm = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("إلغاء") }
            }
        )
    }

    if (showBarcodeScanner) {
        BarcodeScannerDialog(
            title = "مسح باركود للتحويل المخزني",
            subtitle = "امسح باركود الصنف لإضافته إلى بنود التحويل",
            allowContinuousMode = true,
            onDismiss = { showBarcodeScanner = false },
            onBarcodeScanned = { scanned ->
                val code = scanned.trim()
                val localMatch = state.products.firstOrNull {
                    it.barcode?.trim()?.equals(code, ignoreCase = true) == true || it.no.toString() == code
                }
                if (localMatch != null) {
                    addOrIncrementByProduct(localMatch)
                    BarcodeScanFeedback(true, "تمت إضافة «${localMatch.name}»")
                } else {
                    BarcodeScanFeedback(false, "لا يوجد صنف بالباركود: $code")
                }
            }
        )
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty() && selectedIdx > filtered.lastIndex) selectedIdx = filtered.lastIndex
    }

    HandleSelectionDirective(
        section = AppSection.WAREHOUSE_TRANSFERS,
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
        title = "التحويلات المخزنية",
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
            isPosted = selected != null && selected.status != "draft" && mode == ScreenMode.VIEW,
            onNew = { vm.refreshNextNumbers(); prepareNew(); mode = ScreenMode.NEW },
            onEdit = if (selected != null && selected.status == "draft") ({ populateForm(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = if (items.isNotEmpty() && fromWarehouseId != toWarehouseId) ({
                vm.saveWarehouseTransfer(
                    WarehouseTransferDto(
                        id = editingId,
                        no = if (editingId > 0) transferNo else 0,
                        date = date,
                        fromWarehouseId = fromWarehouseId,
                        toWarehouseId = toWarehouseId,
                        note = note.ifBlank { null },
                        items = items
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status == "draft") ({ vm.postWarehouseTransfer(selected.id) }) else null,
            onDelete = if (selected != null && selected.status == "draft") ({ vm.deleteWarehouseTransfer(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildReportHtml(
                    "سند تحويل مخزني #${selected.no} (${selected.fromWarehouseName} -> ${selected.toWarehouseName})",
                    listOf("الصنف", "الوحدة", "الكمية", "بالأساسية", "التشغيلة", "التكلفة"),
                    selected.items.map {
                        listOf(
                            it.productName,
                            it.unitName,
                            fmtMoney(it.quantity),
                            fmtMoney(it.baseQuantity),
                            it.batchNo ?: "-",
                            fmtMoney(it.totalCost)
                        )
                    }
                )
                PrintHelper.printHtml(context, "تحويل_مخزني_${selected.no}", html)
            }) else null
        ),
        itemCard = { tr, _ ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "تحويل #${tr.no}: ${tr.fromWarehouseName} ⬅ ${tr.toWarehouseName}",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text("${tr.date} • ${tr.items.size} صنف", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(fmtMoney(tr.totalCost), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    val (label, positive) = when (tr.status) {
                        "posted" -> "مرحل" to true
                        "reversed" -> "معكوس" to false
                        else -> "مسودة" to false
                    }
                    StatusBadge(label, positive)
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) {
                EmptySelectionHint("لا توجد تحويلات مخزنية. اضغط جديد لإنشاء تحويل بين المستودعات.")
            } else {
                SectionHeader("تفاصيل التحويل المخزني #${selected.no}") {
                    if (selected.status == "posted" && canPost) {
                        OutlinedButton(
                            onClick = { showReverseConfirm = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = DebitCrimson),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("reverse_transfer_button")
                        ) {
                            Icon(Icons.Filled.Undo, contentDescription = "عكس التحويل", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("عكس التحويل")
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = InfoBlueBg.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, InfoBlue.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = null, tint = InfoBlue, modifier = Modifier.size(18.dp))
                        Text(
                            "التحويل ينقل الكمية ومتوسط التكلفة والدفعات دون أي أثر على الأرباح والخسائر أو رصيد حساب المخزون (1104).",
                            style = MaterialTheme.typography.bodySmall,
                            color = InfoBlue
                        )
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم التحويل" to "#${selected.no}",
                        "التاريخ" to selected.date,
                        "من مستودع" to selected.fromWarehouseName,
                        "إلى مستودع" to selected.toWarehouseName,
                        "الحالة" to when (selected.status) {
                            "posted" -> "مرحل"
                            "reversed" -> "معكوس"
                            else -> "مسودة"
                        },
                        "إجمالي التكلفة المنقولة" to "${fmtMoney(selected.totalCost)} ر.س",
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                SectionHeader("الأصناف المحولة (${selected.items.size})")
                SubTableContainer(headers = listOf("الصنف" to 1.6f, "الوحدة" to 0.8f, "الكمية" to 0.7f, "الدفعة" to 0.8f, "التكلفة" to 0.9f)) {
                    selected.items.forEach { row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(row.productName, modifier = Modifier.weight(1.6f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            Text(row.unitName, modifier = Modifier.weight(0.8f), style = MaterialTheme.typography.bodySmall)
                            Text(fmtMoney(row.quantity), modifier = Modifier.weight(0.7f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                            Text(row.batchNo ?: "-", modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                            Text(fmtMoney(row.totalCost), modifier = Modifier.weight(0.9f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إنشاء تحويل مخزني جديد" else "تعديل مسودة التحويل #$transferNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && transferNo > 0) transferNo.toString() else state.nextNumbers.warehouseTransfer.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم التحويل",
                    modifier = Modifier.weight(0.8f)
                )
                CompactDateTimeField(
                    value = date,
                    onValueChange = { date = it },
                    label = "التاريخ والوقت",
                    includeTime = true,
                    modifier = Modifier.weight(1.4f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppDropdown(
                    label = "من مستودع *",
                    selectedText = state.warehouses.firstOrNull { it.id == fromWarehouseId }?.name ?: "اختر المستودع",
                    options = activeWarehouses,
                    optionLabel = { "${it.name} (${it.code.ifBlank { it.no.toString() }})" },
                    onSelect = { fromWarehouseId = it.id },
                    modifier = Modifier.weight(1f)
                )
                AppDropdown(
                    label = "إلى مستودع *",
                    selectedText = state.warehouses.firstOrNull { it.id == toWarehouseId }?.name ?: "اختر المستودع",
                    options = activeWarehouses,
                    optionLabel = { "${it.name} (${it.code.ifBlank { it.no.toString() }})" },
                    onSelect = { toWarehouseId = it.id },
                    modifier = Modifier.weight(1f)
                )
            }
            if (fromWarehouseId == toWarehouseId) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = DebitCrimsonBg,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "يجب اختيار مستودع وجهة مختلف عن مستودع المصدر.",
                        color = DebitCrimson,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Quick barcode lookup row + CameraX button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                CompactTextField(
                    value = manualBarcode,
                    onValueChange = { manualBarcode = it },
                    label = "إضافة سريعة بالباركود",
                    modifier = Modifier.weight(1.3f).testTag("transfer_barcode_input")
                )
                FilledTonalButton(
                    onClick = {
                        val code = manualBarcode.trim()
                        if (code.isNotBlank()) {
                            scope.launch {
                                val res = runCatching { vm.lookupBarcodeOnline(code) }.getOrNull()
                                val prod = res?.product ?: state.products.firstOrNull { it.barcode?.trim()?.equals(code, true) == true }
                                if (prod != null) {
                                    addOrIncrementByProduct(prod)
                                    manualBarcode = ""
                                    vm.notifyMessage("تمت إضافة «${prod.name}»")
                                } else {
                                    vm.notifyError("لا يوجد منتج مسجل بالباركود: $code")
                                }
                            }
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("بحث")
                }
                FilledTonalIconButton(
                    onClick = { showBarcodeScanner = true },
                    modifier = Modifier.size(48.dp).testTag("scan_barcode_transfer_button")
                ) {
                    Icon(Icons.Filled.QrCodeScanner, contentDescription = "مسح الباركود بالكاميرا")
                }
            }

            SectionHeader("الأصناف المحولة (${items.size})") {
                OutlinedButton(
                    onClick = {
                        val p = state.products.firstOrNull() ?: return@OutlinedButton
                        val u = p.units.firstOrNull { it.isBaseUnit } ?: p.units.firstOrNull()
                        val factorBd = MoneyMath.resolveOptionalDtoDecimal(u?.factor, u?.factorDecimal) ?: BigDecimal.ONE
                        val costBd = MoneyMath.resolveDtoDecimal(p.avgCostBase, p.avgCostBaseDecimal)
                        val factorStr = factorBd.stripTrailingZeros().toPlainString()
                        items = items + WarehouseTransferItemDto(
                            productId = p.id,
                            productName = p.name,
                            unitName = u?.unitName ?: "حبة",
                            factor = factorBd.toDouble(),
                            quantity = 1.0,
                            baseQuantity = factorBd.toDouble(),
                            unitCostBase = costBd.toDouble(),
                            factorDecimal = factorStr,
                            quantityDecimal = "1",
                            baseQuantityDecimal = factorStr,
                            unitCostBaseDecimal = costBd.stripTrailingZeros().toPlainString()
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("إضافة صنف")
                }
            }

            items.forEachIndexed { idx, row ->
                val prod = state.products.firstOrNull { it.id == row.productId }
                val sourceAvail = prod?.let { productQtyInWarehouse(it, fromWarehouseId) } ?: 0.0
                val prodBatches = remember(state.batches, row.productId, fromWarehouseId) {
                    state.batches.filter { it.productId == row.productId && it.warehouseId == fromWarehouseId && it.remainingQtyBase > 0 }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            SearchableDropdown(
                                label = "الصنف #${idx + 1}",
                                selectedText = row.productName.ifBlank { prod?.name ?: "اختر الصنف" },
                                options = state.products,
                                optionLabel = { it.name },
                                optionSubLabel = { p ->
                                    "متوفر بالمصدر: ${fmtMoney(productQtyInWarehouse(p, fromWarehouseId))} • باركود: ${p.barcode ?: "-"}"
                                },
                                searchMatcher = { p, q -> p.name.contains(q, true) || p.no.toString().contains(q) || (p.barcode ?: "").contains(q, true) },
                                onSelect = { p ->
                                    val u = p.units.firstOrNull { it.isBaseUnit } ?: p.units.firstOrNull()
                                    val factorBd = MoneyMath.resolveOptionalDtoDecimal(u?.factor, u?.factorDecimal) ?: BigDecimal.ONE
                                    val qtyBd = MoneyMath.resolveDtoDecimal(row.quantity, row.quantityDecimal)
                                    val baseBd = qtyBd.multiply(factorBd)
                                    val costBd = MoneyMath.resolveDtoDecimal(p.avgCostBase, p.avgCostBaseDecimal)
                                    items = items.toMutableList().also {
                                        it[idx] = row.copy(
                                            productId = p.id,
                                            productName = p.name,
                                            unitName = u?.unitName ?: "حبة",
                                            factor = factorBd.toDouble(),
                                            baseQuantity = baseBd.toDouble(),
                                            unitCostBase = costBd.toDouble(),
                                            factorDecimal = factorBd.stripTrailingZeros().toPlainString(),
                                            baseQuantityDecimal = baseBd.stripTrailingZeros().toPlainString(),
                                            unitCostBaseDecimal = costBd.stripTrailingZeros().toPlainString(),
                                            batchNo = null,
                                            expiryDate = null
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            if (items.size > 1) {
                                IconButton(
                                    onClick = { items = items.filterIndexed { i, _ -> i != idx } },
                                    modifier = Modifier.size(48.dp).padding(top = 10.dp)
                                ) {
                                    Icon(Icons.Filled.Delete, contentDescription = "حذف الصف", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }

                        Text(
                            "المتوفر في مستودع المصدر: ${fmtMoney(sourceAvail)} (بالوحدة الأساسية)",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (row.baseQuantity > sourceAvail) DebitCrimson else CreditGreen
                        )

                        if (prod != null && prod.units.size > 1) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                prod.units.forEach { u ->
                                    FilterChip(
                                        selected = row.unitName == u.unitName,
                                        onClick = {
                                            val factorBd = MoneyMath.resolveDtoDecimal(u.factor, u.factorDecimal)
                                            val qtyBd = MoneyMath.resolveDtoDecimal(row.quantity, row.quantityDecimal)
                                            val baseBd = qtyBd.multiply(factorBd)
                                            items = items.toMutableList().also {
                                                it[idx] = row.copy(
                                                    unitName = u.unitName,
                                                    factor = factorBd.toDouble(),
                                                    baseQuantity = baseBd.toDouble(),
                                                    factorDecimal = factorBd.stripTrailingZeros().toPlainString(),
                                                    baseQuantityDecimal = baseBd.stripTrailingZeros().toPlainString()
                                                )
                                            }
                                        },
                                        label = { Text("${u.unitName} (×${u.factor})", style = MaterialTheme.typography.labelSmall) }
                                    )
                                }
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                            CompactTextField(
                                value = row.quantityDecimal?.takeIf { it.isNotBlank() } ?: row.quantity.toString(),
                                onValueChange = { v ->
                                    val clean = v.trim()
                                    val qBd = MoneyMath.bdOrNull(clean) ?: BigDecimal.ZERO
                                    val factorBd = MoneyMath.resolveDtoDecimal(row.factor, row.factorDecimal)
                                    val baseBd = qBd.multiply(factorBd)
                                    items = items.toMutableList().also {
                                        it[idx] = row.copy(
                                            quantity = qBd.toDouble(),
                                            baseQuantity = baseBd.toDouble(),
                                            quantityDecimal = clean,
                                            baseQuantityDecimal = baseBd.stripTrailingZeros().toPlainString()
                                        )
                                    }
                                },
                                label = "الكمية (${row.unitName})",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f)
                            )
                            CompactTextField(
                                value = fmtMoney(row.baseQuantity),
                                onValueChange = {},
                                readOnly = true,
                                enabled = false,
                                label = "الكمية الأساسية",
                                modifier = Modifier.weight(1f)
                            )
                        }

                        if (prod != null && (prod.trackBatch || prod.trackExpiry)) {
                            if (prodBatches.isNotEmpty()) {
                                AppDropdown(
                                    label = "تشغيلة / دفعة المصدر (اختياري أو FEFO/FIFO تلقائي)",
                                    selectedText = row.batchNo ?: "تخصيص تلقائي (${state.inventoryPolicy.allocationPolicy})",
                                    options = listOf<ProductBatchDto?>(null) + prodBatches,
                                    optionLabel = { b ->
                                        if (b == null) "تخصيص تلقائي (${state.inventoryPolicy.allocationPolicy})"
                                        else "${b.batchNo} • متبقي ${fmtMoney(b.remainingQtyBase)} • انتهاء ${b.expiryDate ?: "-"}"
                                    },
                                    onSelect = { b ->
                                        items = items.toMutableList().also {
                                            it[idx] = row.copy(
                                                batchId = b?.id,
                                                batchNo = b?.batchNo,
                                                expiryDate = b?.expiryDate
                                            )
                                        }
                                    }
                                )
                            } else {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CompactTextField(
                                        value = row.batchNo ?: "",
                                        onValueChange = { v -> items = items.toMutableList().also { it[idx] = row.copy(batchNo = v.ifBlank { null }) } },
                                        label = "رقم التشغيلة",
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (prod.trackExpiry) {
                                        CompactDateTimeField(
                                            value = row.expiryDate ?: "",
                                            onValueChange = { v -> items = items.toMutableList().also { it[idx] = row.copy(expiryDate = v.ifBlank { null }) } },
                                            label = "تاريخ الصلاحية",
                                            includeTime = false,
                                            allowClear = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            CompactTextField(value = note, onValueChange = { note = it }, label = "ملاحظات التحويل", minLines = 2)
        }
    }
}
