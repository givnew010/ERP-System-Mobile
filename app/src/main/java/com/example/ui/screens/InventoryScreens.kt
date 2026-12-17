package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.QrCodeScanner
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
import com.example.ui.components.*
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.CsvHelper
import com.example.util.MoneyMath
import com.example.util.PrintHelper
import java.math.BigDecimal

@Composable
fun ProductsScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

    val filtered = remember(state.products, search, filter) {
        state.products.filter { p ->
            val matchText = search.isBlank() || p.name.contains(search, true) || (p.barcode ?: "").contains(search) || p.no.toString().contains(search)
            val matchFilter = when (filter) {
                "نشط" -> !p.isStopped
                "موقوف" -> p.isStopped
                else -> true
            }
            matchText && matchFilter
        }
    }

    val selectedProduct = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var barcode by remember { mutableStateOf("") }
    var categoryId by remember { mutableIntStateOf(state.categories.firstOrNull()?.id ?: 1) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    var currentQty by remember { mutableStateOf("0") }
    var unitPrecision by remember { mutableStateOf("2") }
    var minStockLevel by remember { mutableStateOf("5") }
    var trackBatch by remember { mutableStateOf(false) }
    var trackExpiry by remember { mutableStateOf(false) }
    var allowNegativeOverride by remember { mutableStateOf<Boolean?>(null) }
    var isStopped by remember { mutableStateOf(false) }
    var expiryDate by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var productTaxConfigId by remember { mutableStateOf<Int?>(null) }
    var productIsTaxExempt by remember { mutableStateOf(false) }
    var productUnits by remember { mutableStateOf<List<ProductUnitDto>>(emptyList()) }
    var showProductBarcodeScanner by remember { mutableStateOf(false) }

    if (showProductBarcodeScanner) {
        BarcodeScannerDialog(
            title = "مسح باركود المنتج",
            subtitle = "وجّه الكاميرا لقراءة باركود الصنف وتعبئة الحقل تلقائياً",
            allowContinuousMode = false,
            onDismiss = { showProductBarcodeScanner = false },
            onBarcodeScanned = { scannedCode ->
                barcode = scannedCode.trim()
                BarcodeScanFeedback(success = true, message = "تم التقاط الباركود: ${scannedCode.trim()}")
            }
        )
    }

    if (state.selectedProductStockDetails != null) {
        val details = state.selectedProductStockDetails!!
        BackHandler { vm.dismissProductStockDetails() }
        Dialog(
            onDismissRequest = { vm.dismissProductStockDetails() },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.94f).widthIn(max = 700.dp).heightIn(max = 640.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("تفاصيل مخزون: ${details.product.name}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("متوسط التكلفة (WAC): ${fmtMoney(details.product.avgCostBase)} ر.س • إجمالي الكمية: ${fmtMoney(details.product.totalQuantityAllWarehouses)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { vm.dismissProductStockDetails() }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                        }
                    }
                    SectionHeader("الأرصدة حسب المستودع (${details.warehouseStocks.size})")
                    if (details.warehouseStocks.isEmpty()) {
                        Text("لا توجد أرصدة موزعة على المستودعات.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        SubTableContainer(headers = listOf("المستودع" to 1.4f, "الكمية" to 0.8f, "WAC" to 0.8f, "القيمة" to 0.9f)) {
                            details.warehouseStocks.forEach { ws ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(ws.warehouseName, modifier = Modifier.weight(1.4f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                    Text(fmtMoney(ws.quantity), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                    Text(fmtMoney(ws.avgCostBase), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                    Text(fmtMoney(ws.valuation), modifier = Modifier.weight(0.9f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    if (details.batches.isNotEmpty()) {
                        SectionHeader("التشغيلات (${details.batches.size})")
                        SubTableContainer(headers = listOf("التشغيلة" to 1.1f, "المستودع" to 1.1f, "المتبقي" to 0.8f, "الانتهاء" to 1f)) {
                            details.batches.forEach { b ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(b.batchNo, modifier = Modifier.weight(1.1f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                    Text(b.warehouseName, modifier = Modifier.weight(1.1f), style = MaterialTheme.typography.bodySmall)
                                    Text(fmtMoney(b.remainingQtyBase), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                    Text(b.expiryDate ?: "-", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    SectionHeader("أحدث الحركات (${details.movements.size})")
                    if (details.movements.isEmpty()) {
                        Text("لا توجد حركات مسجلة لهذا المنتج.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        SubTableContainer(headers = listOf("التاريخ" to 1f, "المستودع" to 1f, "النوع" to 1f, "وارد/صادر" to 0.8f)) {
                            details.movements.take(15).forEach { m ->
                                val delta = if (m.quantityBaseIn > 0) "+${fmtMoney(m.quantityBaseIn)}" else "-${fmtMoney(m.quantityBaseOut)}"
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(m.date, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                                    Text(m.warehouseName, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    Text(m.movementType, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                                    Text(delta, modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun populateForm(p: ProductDto?) {
        editingId = p?.id ?: 0
        no = p?.no?.toString() ?: ""
        name = p?.name ?: ""
        barcode = p?.barcode ?: ""
        categoryId = p?.categoryId ?: (state.categories.firstOrNull()?.id ?: 1)
        warehouseId = p?.warehouseId ?: (state.warehouses.firstOrNull()?.id ?: 1)
        currentQty = p?.currentQuantityDecimal?.takeIf { it.isNotBlank() } ?: p?.currentQuantity?.toString() ?: "0"
        unitPrecision = (p?.unitPrecision ?: 2).toString()
        minStockLevel = p?.minStockLevelDecimal?.takeIf { it.isNotBlank() } ?: (p?.minStockLevel ?: 5.0).toString()
        trackBatch = p?.trackBatch ?: false
        trackExpiry = p?.trackExpiry ?: false
        allowNegativeOverride = p?.allowNegativeStock
        isStopped = p?.isStopped ?: false
        expiryDate = p?.expiryDate ?: ""
        notes = p?.notes ?: ""
        productTaxConfigId = p?.taxConfigId
        productIsTaxExempt = p?.isTaxExempt ?: false
        productUnits = if (p != null && p.units.isNotEmpty()) p.units else listOf(
            ProductUnitDto(
                unitId = state.units.firstOrNull()?.id ?: 1,
                unitName = state.units.firstOrNull()?.name ?: "حبة",
                isBaseUnit = true,
                factor = 1.0,
                salePrice = 100.0,
                purchasePrice = 70.0,
                costPrice = 70.0,
                factorDecimal = "1",
                salePriceDecimal = "100",
                purchasePriceDecimal = "70",
                costPriceDecimal = "70"
            )
        )
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty() && selectedIdx > filtered.lastIndex) selectedIdx = filtered.lastIndex
    }

    HandleSelectionDirective(
        section = AppSection.PRODUCTS,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank() || filter != "الكل",
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = ""; filter = "الكل" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val defaultCat = state.categories.firstOrNull()?.id ?: 1
            val defaultUnit = state.units.firstOrNull()?.id ?: 1
            val rows = CsvHelper.parseProducts(CsvHelper.readLines(context, uri), defaultCat, defaultUnit)
            if (rows.isNotEmpty()) vm.importProducts(rows)
        }
    }

    MasterDetailScreen(
        title = "المنتجات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "نشط", "موقوف"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selectedProduct != null,
            onNew = { vm.refreshNextNumbers(); populateForm(null); mode = ScreenMode.NEW },
            onEdit = if (selectedProduct != null) ({ populateForm(selectedProduct); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (name.isNotBlank()) {
                    val qtyBd = MoneyMath.bdOrNull(currentQty) ?: BigDecimal.ZERO
                    val minBd = MoneyMath.bdOrNull(minStockLevel) ?: BigDecimal("5")
                    vm.saveProduct(
                        ProductDto(
                            id = editingId,
                            no = if (editingId > 0) (no.toIntOrNull() ?: 0) else 0,
                            name = name.trim(),
                            barcode = barcode.trim().ifBlank { null },
                            categoryId = categoryId,
                            warehouseId = warehouseId,
                            currentQuantity = qtyBd.toDouble(),
                            unitPrecision = (unitPrecision.toIntOrNull() ?: 2).coerceIn(0, 6),
                            trackBatch = trackBatch,
                            trackExpiry = trackExpiry,
                            allowNegativeStock = allowNegativeOverride,
                            minStockLevel = minBd.toDouble(),
                            isStopped = isStopped,
                            expiryDate = expiryDate.ifBlank { null },
                            notes = notes.ifBlank { null },
                            units = productUnits,
                            taxConfigId = productTaxConfigId,
                            isTaxExempt = productIsTaxExempt,
                            currentQuantityDecimal = qtyBd.stripTrailingZeros().toPlainString(),
                            minStockLevelDecimal = minBd.stripTrailingZeros().toPlainString()
                        )
                    )
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selectedProduct != null) ({ vm.deleteProduct(selectedProduct.id); mode = ScreenMode.VIEW }) else null,
            onPrint = {
                val html = PrintHelper.buildReportHtml(
                    "قائمة المنتجات والأسعار والمخزون",
                    listOf("الرقم", "المنتج", "التصنيف", "الكمية", "سعر البيع", "سعر الشراء"),
                    filtered.map { p ->
                        val base = p.units.firstOrNull { it.isBaseUnit } ?: p.units.firstOrNull()
                        listOf(p.no.toString(), p.name, p.categoryName, fmtMoney(p.currentQuantity), fmtMoney(base?.salePrice ?: 0.0), fmtMoney(base?.purchasePrice ?: 0.0))
                    }
                )
                PrintHelper.printHtml(context, "تقرير_المنتجات", html)
            },
            onImport = { csvLauncher.launch(arrayOf("text/*", "application/vnd.ms-excel")) }
        ),
        itemCard = { p, _ ->
            val base = p.units.firstOrNull { it.isBaseUnit } ?: p.units.firstOrNull()
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(p.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("رقم: ${p.no} • ${p.categoryName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("الكمية: ${fmtMoney(p.currentQuantity)}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text("بيع: ${fmtMoney(base?.salePrice ?: 0.0)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selectedProduct == null) {
                EmptySelectionHint("اختر منتجاً من القائمة لعرض تفاصيله أو اضغط جديد لإضافة منتج.")
            } else {
                SectionHeader("تفاصيل المنتج") {
                    FilledTonalButton(
                        onClick = { vm.loadProductStockDetails(selectedProduct.id) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("product_stock_details_button")
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = "تفاصيل المخزون", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("التفاصيل والدفعات والحركات")
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم المنتج" to selectedProduct.no.toString(),
                        "اسم المنتج" to selectedProduct.name,
                        "الباركود" to (selectedProduct.barcode ?: "-"),
                        "التصنيف" to selectedProduct.categoryName,
                        "المستودع الافتراضي" to selectedProduct.warehouseName,
                        "الكمية الإجمالية بكل المستودعات" to fmtMoney(selectedProduct.totalQuantityAllWarehouses.takeIf { it != 0.0 } ?: selectedProduct.currentQuantity),
                        "متوسط التكلفة المرجح (WAC)" to "${fmtMoney(selectedProduct.avgCostBase)} ر.س",
                        "الدقة العشرية / حد التنبيه" to "${selectedProduct.unitPrecision} خانات • حد أدنى: ${fmtMoney(selectedProduct.minStockLevel)}",
                        "التتبع والرقابة" to "الدفعات: ${if (selectedProduct.trackBatch) "مفعل" else "معطل"} • الصلاحية: ${if (selectedProduct.trackExpiry) "مفعل" else "معطل"}",
                        "سياسة الرصيد السالب" to when (selectedProduct.allowNegativeStock) {
                            true -> "سماح (تخصيص للصنف)"
                            false -> "منع (تخصيص للصنف)"
                            null -> "تتبع السياسة العامة"
                        },
                        "تاريخ الانتهاء" to (selectedProduct.expiryDate ?: selectedProduct.earliestExpiryDate ?: "-"),
                        "النظام الضريبي للصنف" to when {
                            selectedProduct.isTaxExempt -> "معفى من الضريبة (0%)"
                            selectedProduct.taxConfigId != null -> state.taxConfigs.firstOrNull { it.id == selectedProduct.taxConfigId }?.let { "${it.name} (${(it.rate * 100).toInt()}%)" } ?: "فئة مخصصة #${selectedProduct.taxConfigId}"
                            else -> "يتبع ضريبة الفاتورة الافتراضية"
                        },
                        "الحالة" to if (!selectedProduct.isStopped) "نشط" else "موقوف",
                        "ملاحظات" to (selectedProduct.notes ?: "-")
                    )
                )
                if (selectedProduct.warehouseStocks.isNotEmpty()) {
                    SectionHeader("توزيع الأرصدة حسب المستودع")
                    SubTableContainer(headers = listOf("المستودع" to 1.4f, "الكمية" to 0.8f, "WAC" to 0.8f, "القيمة" to 0.9f)) {
                        selectedProduct.warehouseStocks.forEach { ws ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(ws.warehouseName, modifier = Modifier.weight(1.4f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                Text(fmtMoney(ws.quantity), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                Text(fmtMoney(ws.avgCostBase), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                Text(fmtMoney(ws.valuation), modifier = Modifier.weight(0.9f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                SectionHeader("وحدات المنتج والأسعار")
                SubTableContainer(headers = listOf("الوحدة" to 1.2f, "المكافئ" to 0.8f, "البيع" to 1f, "الشراء" to 1f)) {
                    selectedProduct.units.forEach { u ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(u.unitName + if (u.isBaseUnit) " (أساسية)" else "", modifier = Modifier.weight(1.2f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            Text(u.factor.toString(), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                            Text(fmtMoney(u.salePrice), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                            Text(fmtMoney(u.purchasePrice), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة منتج جديد" else "تعديل بيانات المنتج")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && no.isNotBlank()) no else state.nextNumbers.product.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم المنتج",
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(value = name, onValueChange = { name = it }, label = "اسم المنتج *", modifier = Modifier.weight(2f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                CompactTextField(
                    value = barcode,
                    onValueChange = { barcode = it },
                    label = "الباركود",
                    modifier = Modifier.weight(0.85f)
                )
                FilledTonalIconButton(
                    onClick = { showProductBarcodeScanner = true },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("scan_barcode_product_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.QrCodeScanner,
                        contentDescription = "مسح الباركود بالكاميرا",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                AppDropdown(
                    label = "التصنيف",
                    selectedText = state.categories.firstOrNull { it.id == categoryId }?.name ?: "اختر التصنيف",
                    options = state.categories,
                    optionLabel = { it.name },
                    onSelect = { categoryId = it.id },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppDropdown(
                    label = "المخزن",
                    selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "المستودع الرئيسي",
                    options = state.warehouses,
                    optionLabel = { it.name },
                    onSelect = { warehouseId = it.id },
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(
                    value = currentQty,
                    onValueChange = { currentQty = it },
                    label = "الكمية الحالية",
                    enabled = editingId == 0,
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = unitPrecision,
                    onValueChange = { unitPrecision = it },
                    label = "الدقة العشرية للكمية (0-6)",
                    keyboardType = KeyboardType.Number,
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(
                    value = minStockLevel,
                    onValueChange = { minStockLevel = it },
                    label = "الحد الأدنى للمخزون",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Switch(checked = trackBatch, onCheckedChange = { trackBatch = it })
                    Spacer(Modifier.width(6.dp))
                    Text("تتبع التشغيلات (Batch)", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Switch(checked = trackExpiry, onCheckedChange = { trackExpiry = it })
                    Spacer(Modifier.width(6.dp))
                    Text("تتبع الصلاحية (Expiry)", style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("سياسة الرصيد السالب للصنف", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(null to "افتراضي السياسة", true to "سماح", false to "منع").forEach { (opt, lbl) ->
                    FilterChip(
                        selected = allowNegativeOverride == opt,
                        onClick = { allowNegativeOverride = opt },
                        label = { Text(lbl, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactDateTimeField(
                    value = expiryDate,
                    onValueChange = { expiryDate = it },
                    label = "تاريخ الانتهاء",
                    includeTime = false,
                    allowClear = true,
                    placeholder = "بدون تاريخ انتهاء",
                    modifier = Modifier.weight(1.3f)
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(0.9f).padding(top = 14.dp)) {
                    Switch(checked = !isStopped, onCheckedChange = { isStopped = !it })
                    Spacer(Modifier.width(6.dp))
                    Text(if (!isStopped) "نشط" else "موقوف", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val activeTaxes = remember(state.taxConfigs) { state.taxConfigs.filter { it.isActive } }
                AppDropdown(
                    label = "ضريبة الصنف (اختياري)",
                    selectedText = activeTaxes.firstOrNull { it.id == productTaxConfigId }?.let { "${it.code} - ${it.name}" } ?: "تتبع ضريبة الفاتورة",
                    options = listOf<Int?>(null) + activeTaxes.map { it.id },
                    optionLabel = { tid ->
                        if (tid == null) "تتبع ضريبة الفاتورة"
                        else activeTaxes.firstOrNull { it.id == tid }?.let { "${it.code} - ${it.name} (${(it.rate * 100).toInt()}%)" } ?: ""
                    },
                    onSelect = { productTaxConfigId = it },
                    modifier = Modifier.weight(1.3f)
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(0.9f).padding(top = 14.dp)) {
                    Switch(checked = productIsTaxExempt, onCheckedChange = { productIsTaxExempt = it })
                    Spacer(Modifier.width(6.dp))
                    Text("صنف معفى", style = MaterialTheme.typography.bodySmall)
                }
            }
            CompactTextField(value = notes, onValueChange = { notes = it }, label = "ملاحظات", minLines = 2)

            SectionHeader("جدول الوحدات والأسعار") {
                OutlinedButton(
                    onClick = {
                        val nextUnit = state.units.firstOrNull { u -> productUnits.none { it.unitId == u.id } } ?: state.units.firstOrNull()
                        if (nextUnit != null) {
                            productUnits = productUnits + ProductUnitDto(
                                unitId = nextUnit.id,
                                unitName = nextUnit.name,
                                isBaseUnit = false,
                                factor = 1.0,
                                salePrice = 0.0,
                                purchasePrice = 0.0,
                                costPrice = 0.0,
                                factorDecimal = "1",
                                salePriceDecimal = "0",
                                purchasePriceDecimal = "0",
                                costPriceDecimal = "0"
                            )
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("إضافة وحدة", style = MaterialTheme.typography.labelMedium)
                }
            }

            productUnits.forEachIndexed { idx, pu ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            AppDropdown(
                                label = if (pu.isBaseUnit) "الوحدة (أساسية)" else "الوحدة (فرعية)",
                                selectedText = state.units.firstOrNull { it.id == pu.unitId }?.name ?: pu.unitName,
                                options = state.units,
                                optionLabel = { it.name },
                                onSelect = { u -> productUnits = productUnits.toMutableList().also { it[idx] = pu.copy(unitId = u.id, unitName = u.name) } },
                                modifier = Modifier.weight(1.5f)
                            )
                            CompactTextField(
                                value = pu.factorDecimal?.takeIf { it.isNotBlank() } ?: pu.factor.toString(),
                                onValueChange = { v ->
                                    val clean = v.trim()
                                    val bd = MoneyMath.bdOrNull(clean)
                                    productUnits = productUnits.toMutableList().also {
                                        it[idx] = pu.copy(factor = bd?.toDouble() ?: 1.0, factorDecimal = clean)
                                    }
                                },
                                label = "المكافئ",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f)
                            )
                            if (productUnits.size > 1) {
                                IconButton(
                                    onClick = { productUnits = productUnits.filterIndexed { i, _ -> i != idx } },
                                    modifier = Modifier.size(48.dp).padding(top = 10.dp)
                                ) {
                                    Icon(Icons.Filled.Delete, contentDescription = "حذف وحدة", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CompactTextField(
                                value = pu.salePriceDecimal?.takeIf { it.isNotBlank() } ?: pu.salePrice.toString(),
                                onValueChange = { v ->
                                    val clean = v.trim()
                                    val bd = MoneyMath.bdOrNull(clean)
                                    productUnits = productUnits.toMutableList().also {
                                        it[idx] = pu.copy(salePrice = bd?.toDouble() ?: 0.0, salePriceDecimal = clean)
                                    }
                                },
                                label = "سعر البيع",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f)
                            )
                            CompactTextField(
                                value = pu.purchasePriceDecimal?.takeIf { it.isNotBlank() } ?: pu.purchasePrice.toString(),
                                onValueChange = { v ->
                                    val clean = v.trim()
                                    val bd = MoneyMath.bdOrNull(clean)
                                    val p = bd?.toDouble() ?: 0.0
                                    productUnits = productUnits.toMutableList().also {
                                        it[idx] = pu.copy(
                                            purchasePrice = p,
                                            costPrice = p,
                                            purchasePriceDecimal = clean,
                                            costPriceDecimal = clean
                                        )
                                    }
                                },
                                label = "سعر الشراء",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CategoriesScreen(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    val filtered = state.categories.filter { search.isBlank() || it.name.contains(search, true) }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    fun populate(c: CategoryDto?) {
        editingId = c?.id ?: 0; no = c?.no?.toString() ?: ""; name = c?.name ?: ""; description = c?.description ?: ""
    }

    HandleSelectionDirective(
        section = AppSection.CATEGORIES,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank(),
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = "" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    MasterDetailScreen(
        title = "التصنيفات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل"),
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            onNew = { vm.refreshNextNumbers(); populate(null); mode = ScreenMode.NEW },
            onEdit = if (selected != null) ({ populate(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (name.isNotBlank()) {
                    vm.saveCategory(CategoryDto(editingId, if (editingId > 0) (no.toIntOrNull() ?: 0) else 0, name.trim(), description.ifBlank { null }))
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null) ({ vm.deleteCategory(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { c, _ ->
            Column {
                Text("${c.no} - ${c.name}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Text(c.description ?: "بدون وصف", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر تصنيفاً من القائمة.")
            else {
                SectionHeader("تفاصيل التصنيف")
                DetailInfoCard(listOf("الرقم" to selected.no.toString(), "اسم التصنيف" to selected.name, "الوصف" to (selected.description ?: "-")))
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة تصنيف" else "تعديل التصنيف")
            CompactTextField(
                value = if (editingId > 0 && no.isNotBlank()) no else state.nextNumbers.category.toString(),
                onValueChange = {},
                readOnly = true,
                enabled = false,
                label = "رقم التصنيف"
            )
            CompactTextField(value = name, onValueChange = { name = it }, label = "اسم التصنيف *")
            CompactTextField(value = description, onValueChange = { description = it }, label = "الوصف", minLines = 3)
        }
    }
}

@Composable
fun UnitsScreen(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    val filtered = state.units.filter { search.isBlank() || it.name.contains(search, true) }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    fun populate(u: UnitDto?) {
        editingId = u?.id ?: 0; no = u?.no?.toString() ?: ""; name = u?.name ?: ""; description = u?.description ?: ""
    }

    HandleSelectionDirective(
        section = AppSection.UNITS,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank(),
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = "" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    MasterDetailScreen(
        title = "الوحدات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل"),
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            onNew = { vm.refreshNextNumbers(); populate(null); mode = ScreenMode.NEW },
            onEdit = if (selected != null) ({ populate(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (name.isNotBlank()) {
                    vm.saveUnit(UnitDto(editingId, if (editingId > 0) (no.toIntOrNull() ?: 0) else 0, name.trim(), description.ifBlank { null }))
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null) ({ vm.deleteUnit(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { u, _ ->
            Column {
                Text("${u.no} - ${u.name}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Text(u.description ?: "بدون وصف", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر وحدة من القائمة.")
            else {
                SectionHeader("تفاصيل الوحدة")
                DetailInfoCard(listOf("الرقم" to selected.no.toString(), "اسم الوحدة" to selected.name, "الوصف" to (selected.description ?: "-")))
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة وحدة" else "تعديل الوحدة")
            CompactTextField(
                value = if (editingId > 0 && no.isNotBlank()) no else state.nextNumbers.unit.toString(),
                onValueChange = {},
                readOnly = true,
                enabled = false,
                label = "رقم الوحدة"
            )
            CompactTextField(value = name, onValueChange = { name = it }, label = "اسم الوحدة *")
            CompactTextField(value = description, onValueChange = { description = it }, label = "الوصف", minLines = 3)
        }
    }
}
