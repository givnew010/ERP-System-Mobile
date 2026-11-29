package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.network.*
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.components.*
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.CsvHelper
import com.example.util.PrintHelper

@Composable
fun ProductsScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }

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

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var barcode by remember { mutableStateOf("") }
    var categoryId by remember { mutableIntStateOf(state.categories.firstOrNull()?.id ?: 1) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    var currentQty by remember { mutableStateOf("0") }
    var isStopped by remember { mutableStateOf(false) }
    var expiryDate by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var productUnits by remember {
        mutableStateOf(
            listOf(ProductUnitDto(unitId = state.units.firstOrNull()?.id ?: 1, unitName = state.units.firstOrNull()?.name ?: "حبة", isBaseUnit = true, factor = 1.0, salePrice = 100.0, purchasePrice = 70.0, costPrice = 70.0))
        )
    }

    fun loadProduct(p: ProductDto?) {
        editingId = p?.id ?: 0
        no = p?.no?.toString() ?: ""
        name = p?.name ?: ""
        barcode = p?.barcode ?: ""
        categoryId = p?.categoryId ?: (state.categories.firstOrNull()?.id ?: 1)
        warehouseId = p?.warehouseId ?: (state.warehouses.firstOrNull()?.id ?: 1)
        currentQty = p?.currentQuantity?.toString() ?: "0"
        isStopped = p?.isStopped ?: false
        expiryDate = p?.expiryDate ?: ""
        notes = p?.notes ?: ""
        productUnits = if (p != null && p.units.isNotEmpty()) p.units else listOf(
            ProductUnitDto(unitId = state.units.firstOrNull()?.id ?: 1, unitName = state.units.firstOrNull()?.name ?: "حبة", isBaseUnit = true, factor = 1.0, salePrice = 100.0, purchasePrice = 70.0, costPrice = 70.0)
        )
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty()) {
            val safeIdx = selectedIdx.coerceIn(0, filtered.lastIndex)
            if (safeIdx != selectedIdx) selectedIdx = safeIdx
            if (editingId == 0 && name.isBlank()) loadProduct(filtered[safeIdx])
        }
    }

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
        onSelectIndex = {
            selectedIdx = it
            loadProduct(filtered.getOrNull(it))
        },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "نشط", "موقوف"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            onNew = { loadProduct(null) },
            onSave = {
                if (name.isNotBlank()) {
                    vm.saveProduct(
                        ProductDto(
                            id = editingId,
                            no = no.toIntOrNull() ?: 0,
                            name = name.trim(),
                            barcode = barcode.ifBlank { null },
                            categoryId = categoryId,
                            warehouseId = warehouseId,
                            currentQuantity = currentQty.toDoubleOrNull() ?: 0.0,
                            isStopped = isStopped,
                            expiryDate = expiryDate.ifBlank { null },
                            notes = notes.ifBlank { null },
                            units = productUnits
                        )
                    )
                }
            },
            onDelete = if (editingId > 0) ({ vm.deleteProduct(editingId); loadProduct(null) }) else null,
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
                    Text(p.name, fontWeight = FontWeight.Bold)
                    Text("رقم: ${p.no} • ${p.categoryName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("الكمية: ${fmtMoney(p.currentQuantity)}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("بيع: ${fmtMoney(base?.salePrice ?: 0.0)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    ) {
        SectionHeader("بيانات المنتج الأساسية")
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = no, onValueChange = { no = it }, label = { Text("رقم المنتج") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم المنتج *") }, modifier = Modifier.weight(2f), shape = RoundedCornerShape(10.dp))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = barcode, onValueChange = { barcode = it }, label = { Text("الباركود") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            AppDropdown(
                label = "التصنيف",
                selectedText = state.categories.firstOrNull { it.id == categoryId }?.name ?: "اختر التصنيف",
                options = state.categories,
                optionLabel = { it.name },
                onSelect = { categoryId = it.id },
                modifier = Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppDropdown(
                label = "المخزن / المستودع",
                selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "المستودع الرئيسي",
                options = state.warehouses,
                optionLabel = { it.name },
                onSelect = { warehouseId = it.id },
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = currentQty,
                onValueChange = { currentQty = it },
                label = { Text("الكمية الحالية") },
                enabled = editingId == 0,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = expiryDate, onValueChange = { expiryDate = it }, label = { Text("تاريخ الانتهاء (YYYY-MM-DD)") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Switch(checked = !isStopped, onCheckedChange = { isStopped = !it })
                Spacer(Modifier.width(6.dp))
                Text(if (!isStopped) "الحالة: نشط" else "الحالة: موقوف")
            }
        }
        OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("ملاحظات") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))

        SectionHeader("جدول الوحدات والأسعار (Product Units)") {
            OutlinedButton(onClick = {
                val nextUnit = state.units.firstOrNull { u -> productUnits.none { it.unitId == u.id } } ?: state.units.firstOrNull()
                if (nextUnit != null) {
                    productUnits = productUnits + ProductUnitDto(unitId = nextUnit.id, unitName = nextUnit.name, isBaseUnit = false, factor = 1.0, salePrice = 0.0, purchasePrice = 0.0, costPrice = 0.0)
                }
            }) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("إضافة وحدة")
            }
        }

        SubTableContainer(
            headers = listOf("الوحدة" to 1.4f, "المكافئ" to 0.9f, "البيع" to 1f, "الشراء" to 1f, "حذف" to 0.5f)
        ) {
            productUnits.forEachIndexed { idx, pu ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppDropdown(
                        label = if (pu.isBaseUnit) "أساسية" else "فرعية",
                        selectedText = state.units.firstOrNull { it.id == pu.unitId }?.name ?: pu.unitName,
                        options = state.units,
                        optionLabel = { it.name },
                        onSelect = { u ->
                            productUnits = productUnits.toMutableList().also {
                                it[idx] = pu.copy(unitId = u.id, unitName = u.name)
                            }
                        },
                        modifier = Modifier.weight(1.4f)
                    )
                    OutlinedTextField(
                        value = pu.factor.toString(),
                        onValueChange = { v ->
                            productUnits = productUnits.toMutableList().also {
                                it[idx] = pu.copy(factor = v.toDoubleOrNull() ?: 1.0)
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(0.9f)
                    )
                    OutlinedTextField(
                        value = pu.salePrice.toString(),
                        onValueChange = { v ->
                            productUnits = productUnits.toMutableList().also {
                                it[idx] = pu.copy(salePrice = v.toDoubleOrNull() ?: 0.0)
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = pu.purchasePrice.toString(),
                        onValueChange = { v ->
                            val p = v.toDoubleOrNull() ?: 0.0
                            productUnits = productUnits.toMutableList().also {
                                it[idx] = pu.copy(purchasePrice = p, costPrice = p)
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { if (productUnits.size > 1) productUnits = productUnits.filterIndexed { i, _ -> i != idx } },
                        modifier = Modifier.weight(0.5f).size(48.dp)
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = "حذف وحدة", tint = MaterialTheme.colorScheme.error)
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
    val filtered = state.categories.filter { search.isBlank() || it.name.contains(search, true) }

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    fun load(c: CategoryDto?) {
        editingId = c?.id ?: 0
        no = c?.no?.toString() ?: ""
        name = c?.name ?: ""
        description = c?.description ?: ""
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty() && editingId == 0 && name.isBlank()) load(filtered.first())
    }

    MasterDetailScreen(
        title = "التصنيفات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; load(filtered.getOrNull(it)) },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            onNew = { load(null) },
            onSave = { if (name.isNotBlank()) vm.saveCategory(CategoryDto(editingId, no.toIntOrNull() ?: 0, name.trim(), description.ifBlank { null })) },
            onDelete = if (editingId > 0) ({ vm.deleteCategory(editingId); load(null) }) else null
        ),
        itemCard = { c, _ ->
            Column {
                Text("${c.no} - ${c.name}", fontWeight = FontWeight.Bold)
                Text(c.description ?: "بدون وصف", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) {
        SectionHeader("بيانات التصنيف")
        OutlinedTextField(value = no, onValueChange = { no = it }, label = { Text("رقم التصنيف") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم التصنيف *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("الوصف") }, modifier = Modifier.fillMaxWidth(), minLines = 3, shape = RoundedCornerShape(10.dp))
    }
}

@Composable
fun UnitsScreen(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    val filtered = state.units.filter { search.isBlank() || it.name.contains(search, true) }

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    fun load(u: UnitDto?) {
        editingId = u?.id ?: 0
        no = u?.no?.toString() ?: ""
        name = u?.name ?: ""
        description = u?.description ?: ""
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty() && editingId == 0 && name.isBlank()) load(filtered.first())
    }

    MasterDetailScreen(
        title = "الوحدات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; load(filtered.getOrNull(it)) },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            onNew = { load(null) },
            onSave = { if (name.isNotBlank()) vm.saveUnit(UnitDto(editingId, no.toIntOrNull() ?: 0, name.trim(), description.ifBlank { null })) },
            onDelete = if (editingId > 0) ({ vm.deleteUnit(editingId); load(null) }) else null
        ),
        itemCard = { u, _ ->
            Column {
                Text("${u.no} - ${u.name}", fontWeight = FontWeight.Bold)
                Text(u.description ?: "بدون وصف", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    ) {
        SectionHeader("بيانات الوحدة")
        OutlinedTextField(value = no, onValueChange = { no = it }, label = { Text("رقم الوحدة") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم الوحدة *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("الوصف") }, modifier = Modifier.fillMaxWidth(), minLines = 3, shape = RoundedCornerShape(10.dp))
    }
}

@Composable
fun InventoryCountScreen(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    var note by remember { mutableStateOf("جرد مخزني دوري") }
    var actualCounts by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var isNewMode by remember { mutableStateOf(true) }

    LaunchedEffect(state.products, warehouseId) {
        actualCounts = state.products.associate { it.id to it.currentQuantity.toString() }
    }

    val filtered = state.adjustments.filter { search.isBlank() || it.no.toString().contains(search) || (it.note ?: "").contains(search, true) }

    MasterDetailScreen(
        title = "الجرد المخزني",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; isNewMode = false },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            onNew = {
                isNewMode = true
                actualCounts = state.products.associate { it.id to it.currentQuantity.toString() }
            },
            onPost = if (isNewMode) ({
                val items = state.products.map { p ->
                    val actual = actualCounts[p.id]?.toDoubleOrNull() ?: p.currentQuantity
                    val baseCost = p.units.firstOrNull { it.isBaseUnit }?.costPrice ?: 0.0
                    InventoryAdjustmentItemDto(
                        productId = p.id,
                        productName = p.name,
                        systemQty = p.currentQuantity,
                        actualQty = actual,
                        quantityDifference = actual - p.currentQuantity,
                        unitCost = baseCost,
                        reason = note
                    )
                }
                vm.postInventoryAdjustment(
                    InventoryAdjustmentDto(
                        date = "",
                        warehouseId = warehouseId,
                        note = note,
                        items = items
                    )
                )
            }) else null,
            isPosted = !isNewMode
        ),
        itemCard = { adj, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("محضر جرد #${adj.no}", fontWeight = FontWeight.Bold)
                    Text("${adj.date} • ${adj.warehouseName}", style = MaterialTheme.typography.bodySmall)
                }
                StatusBadge("مرحل", true)
            }
        }
    ) {
        if (isNewMode) {
            SectionHeader("جلسة جرد مخزني جديدة")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AppDropdown(
                    label = "المستودع",
                    selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "المستودع الرئيسي",
                    options = state.warehouses,
                    optionLabel = { it.name },
                    onSelect = { warehouseId = it.id },
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("ملاحظات الجرد") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            }
            SubTableContainer(headers = listOf("المنتج" to 2f, "النظام" to 0.9f, "الفعلي" to 1.1f, "الفرق" to 0.9f)) {
                state.products.forEach { p ->
                    val actualStr = actualCounts[p.id] ?: p.currentQuantity.toString()
                    val actual = actualStr.toDoubleOrNull() ?: p.currentQuantity
                    val diff = actual - p.currentQuantity
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, modifier = Modifier.weight(2f), style = MaterialTheme.typography.bodyMedium)
                        Text(fmtMoney(p.currentQuantity), modifier = Modifier.weight(0.9f), fontFamily = JetBrainsMonoFontFamily)
                        OutlinedTextField(
                            value = actualStr,
                            onValueChange = { v -> actualCounts = actualCounts + (p.id to v) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1.1f)
                        )
                        Text(
                            text = (if (diff > 0) "+" else "") + fmtMoney(diff),
                            modifier = Modifier.weight(0.9f),
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            color = if (diff >= 0) CreditGreen else DebitCrimson
                        )
                    }
                }
            }
        } else {
            val selected = filtered.getOrNull(selectedIdx)
            if (selected != null) {
                SectionHeader("تفاصيل محضر الجرد #${selected.no}")
                Text("التاريخ: ${selected.date} | المستودع: ${selected.warehouseName}")
                SubTableContainer(headers = listOf("المنتج" to 2f, "بالنظام" to 1f, "الفعلي" to 1f, "الفرق" to 1f)) {
                    selected.items.forEach { it ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(it.productName, modifier = Modifier.weight(2f))
                            Text(fmtMoney(it.systemQty), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily)
                            Text(fmtMoney(it.actualQty), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily)
                            Text(fmtMoney(it.quantityDifference), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily)
                        }
                    }
                }
            }
        }
    }
}
