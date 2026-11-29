package com.example.ui.screens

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
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.PrintHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun todayDate(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

@Composable
fun SalesInvoiceScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }

    val filtered = remember(state.salesInvoices, search, filter) {
        state.salesInvoices.filter { inv ->
            val matchText = search.isBlank() || inv.no.toString().contains(search) || inv.customerName.contains(search, true)
            val matchFilter = when (filter) {
                "مرحل" -> inv.status == "posted"
                "مسودة" -> inv.status != "posted"
                else -> true
            }
            matchText && matchFilter
        }
    }

    var editingId by remember { mutableIntStateOf(0) }
    var invoiceNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(todayDate()) }
    var customerId by remember { mutableStateOf(state.customers.firstOrNull()?.id) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    var currencyId by remember { mutableIntStateOf(state.currencies.firstOrNull()?.id ?: 1) }
    var paymentType by remember { mutableStateOf("cash") }
    var status by remember { mutableStateOf("draft") }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun newInvoice() {
        editingId = 0
        invoiceNo = 0
        date = todayDate()
        customerId = state.customers.firstOrNull()?.id
        warehouseId = state.warehouses.firstOrNull()?.id ?: 1
        currencyId = state.currencies.firstOrNull()?.id ?: 1
        paymentType = "cash"
        status = "draft"
        note = ""
        val firstProd = state.products.firstOrNull()
        val firstUnit = firstProd?.units?.firstOrNull()
        items = if (firstProd != null) {
            listOf(
                InvoiceItemDto(
                    productStockId = firstProd.productStockId,
                    productId = firstProd.id,
                    productName = firstProd.name,
                    unitName = firstUnit?.unitName ?: "حبة",
                    factor = firstUnit?.factor ?: 1.0,
                    quantity = 1.0,
                    price = firstUnit?.salePrice ?: 0.0,
                    discount = 0.0
                )
            )
        } else emptyList()
    }

    fun loadInvoice(inv: SalesInvoiceDto) {
        editingId = inv.id
        invoiceNo = inv.no
        date = inv.date
        customerId = inv.customerId
        warehouseId = inv.warehouseId
        currencyId = inv.currencyId
        paymentType = inv.paymentType
        status = inv.status
        note = inv.note ?: ""
        items = inv.items
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty() && editingId == 0 && items.isEmpty()) loadInvoice(filtered.first())
    }

    val isPosted = status == "posted"
    val totalAmount = items.sumOf { it.quantity * it.price }
    val discountTotal = items.sumOf { it.discount }
    val taxable = (totalAmount - discountTotal).coerceAtLeast(0.0)
    val taxAmount = ((taxable * 0.15) * 100).toLong() / 100.0
    val netAmount = ((taxable + taxAmount) * 100).toLong() / 100.0

    MasterDetailScreen(
        title = "فاتورة المبيعات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; filtered.getOrNull(idx)?.let(::loadInvoice) },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "مسودة", "مرحل"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            isPosted = isPosted,
            onNew = { newInvoice() },
            onSave = if (!isPosted && items.isNotEmpty()) ({
                vm.saveSalesInvoice(
                    SalesInvoiceDto(
                        id = editingId,
                        no = invoiceNo,
                        date = date,
                        paymentType = paymentType,
                        customerId = customerId,
                        warehouseId = warehouseId,
                        currencyId = currencyId,
                        note = note.ifBlank { null },
                        items = items
                    )
                )
            }) else null,
            onPost = if (editingId > 0 && !isPosted) ({ vm.postSalesInvoice(editingId) }) else null,
            onDelete = if (editingId > 0 && !isPosted) ({ vm.deleteSalesInvoice(editingId); newInvoice() }) else null,
            onPrint = if (items.isNotEmpty()) ({
                val custName = state.customers.firstOrNull { it.id == customerId }?.name ?: "عميل نقدي"
                val html = PrintHelper.buildInvoiceHtml(
                    "فاتورة مبيعات ضريبية", invoiceNo, date, "العميل", custName, paymentType, status,
                    items, totalAmount, discountTotal, taxAmount, netAmount, note
                )
                PrintHelper.printHtml(context, "فاتورة_مبيعات_$invoiceNo", html)
            }) else null
        ),
        itemCard = { inv, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("فاتورة #${inv.no} - ${inv.customerName}", fontWeight = FontWeight.Bold)
                    Text("${inv.date} • ${paymentLabel(inv.paymentType)}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(inv.netAmount)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                    StatusBadge(if (inv.status == "posted") "مرحل" else "مسودة", inv.status == "posted")
                }
            }
        }
    ) {
        SectionHeader("رأس فاتورة المبيعات")
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = if (invoiceNo > 0) invoiceNo.toString() else "تلقائي",
                onValueChange = {},
                readOnly = true,
                label = { Text("رقم الفاتورة") },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
            OutlinedTextField(
                value = date,
                onValueChange = { if (!isPosted) date = it },
                enabled = !isPosted,
                label = { Text("التاريخ") },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppDropdown(
                label = "العميل",
                selectedText = state.customers.firstOrNull { it.id == customerId }?.name ?: "عميل نقدي",
                options = state.customers,
                optionLabel = { it.name },
                onSelect = { customerId = it.id },
                enabled = !isPosted,
                modifier = Modifier.weight(1.4f)
            )
            AppDropdown(
                label = "طريقة الدفع",
                selectedText = paymentLabel(paymentType),
                options = listOf("cash", "credit", "transfer"),
                optionLabel = { paymentLabel(it) },
                onSelect = { paymentType = it },
                enabled = !isPosted,
                modifier = Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppDropdown(
                label = "المستودع",
                selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "المستودع الرئيسي",
                options = state.warehouses,
                optionLabel = { it.name },
                onSelect = { warehouseId = it.id },
                enabled = !isPosted,
                modifier = Modifier.weight(1f)
            )
            AppDropdown(
                label = "العملة",
                selectedText = state.currencies.firstOrNull { it.id == currencyId }?.name ?: "ريال سعودي",
                options = state.currencies,
                optionLabel = { "${it.name} (${it.symbol})" },
                onSelect = { currencyId = it.id },
                enabled = !isPosted,
                modifier = Modifier.weight(1f)
            )
        }

        InvoiceItemsEditor(
            items = items,
            products = state.products,
            isPurchase = false,
            readOnly = isPosted,
            onChange = { items = it }
        )

        OutlinedTextField(
            value = note,
            onValueChange = { if (!isPosted) note = it },
            enabled = !isPosted,
            label = { Text("ملاحظات الفاتورة") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp)
        )

        InvoiceTotalsCard(totalAmount, discountTotal, taxAmount, netAmount)
    }
}

@Composable
fun SalesReturnScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }

    val filtered = state.salesReturns.filter { search.isBlank() || it.invoiceNo.toString().contains(search) || it.customerName.contains(search, true) }

    var editingId by remember { mutableIntStateOf(0) }
    var invoiceNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(todayDate()) }
    var refSaleId by remember { mutableIntStateOf(state.salesInvoices.firstOrNull()?.id ?: 0) }
    var customerId by remember { mutableIntStateOf(state.customers.firstOrNull()?.id ?: 1) }
    var paymentType by remember { mutableStateOf("cash") }
    var status by remember { mutableStateOf("draft") }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun loadFromRef(inv: SalesInvoiceDto) {
        refSaleId = inv.id
        customerId = inv.customerId ?: (state.customers.firstOrNull()?.id ?: 1)
        paymentType = inv.paymentType
        items = inv.items
    }

    fun newReturn() {
        editingId = 0
        invoiceNo = 0
        date = todayDate()
        status = "draft"
        note = ""
        state.salesInvoices.firstOrNull()?.let(::loadFromRef)
    }

    fun loadReturn(sr: SalesReturnDto) {
        editingId = sr.id
        invoiceNo = sr.invoiceNo
        date = sr.date
        refSaleId = sr.saleId
        customerId = sr.customerId
        paymentType = sr.paymentType
        status = sr.status
        note = sr.note ?: ""
        items = sr.items
    }

    LaunchedEffect(filtered.size, state.salesInvoices.size) {
        if (filtered.isNotEmpty() && editingId == 0) loadReturn(filtered.first())
        else if (editingId == 0 && items.isEmpty()) state.salesInvoices.firstOrNull()?.let(::loadFromRef)
    }

    val isPosted = status == "posted"
    val totalAmount = items.sumOf { it.quantity * it.price }
    val discountTotal = items.sumOf { it.discount }
    val taxable = (totalAmount - discountTotal).coerceAtLeast(0.0)
    val taxAmount = ((taxable * 0.15) * 100).toLong() / 100.0
    val netAmount = ((taxable + taxAmount) * 100).toLong() / 100.0

    MasterDetailScreen(
        title = "مردود المبيعات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; filtered.getOrNull(idx)?.let(::loadReturn) },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            isPosted = isPosted,
            onNew = { newReturn() },
            onSave = if (!isPosted && items.isNotEmpty() && refSaleId > 0) ({
                vm.saveSalesReturn(
                    SalesReturnDto(
                        id = editingId,
                        invoiceNo = invoiceNo,
                        date = date,
                        saleId = refSaleId,
                        customerId = customerId,
                        paymentType = paymentType,
                        note = note.ifBlank { null },
                        items = items
                    )
                )
            }) else null,
            onPost = if (editingId > 0 && !isPosted) ({ vm.postSalesReturn(editingId) }) else null,
            onDelete = if (editingId > 0 && !isPosted) ({ vm.deleteSalesReturn(editingId); newReturn() }) else null,
            onPrint = if (items.isNotEmpty()) ({
                val custName = state.customers.firstOrNull { it.id == customerId }?.name ?: ""
                val html = PrintHelper.buildInvoiceHtml("إشعار دائن - مردود مبيعات", invoiceNo, date, "العميل", custName, paymentType, status, items, totalAmount, discountTotal, taxAmount, netAmount, note)
                PrintHelper.printHtml(context, "مردود_مبيعات_$invoiceNo", html)
            }) else null
        ),
        itemCard = { sr, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("مردود #${sr.invoiceNo} (مرجع #${sr.referenceInvoiceNo})", fontWeight = FontWeight.Bold)
                    Text("${sr.date} • ${sr.customerName}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(sr.netAmount)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                    StatusBadge(if (sr.status == "posted") "مرحل" else "مسودة", sr.status == "posted")
                }
            }
        }
    ) {
        SectionHeader("بيانات مردود المبيعات")
        AppDropdown(
            label = "الفاتورة المرجعية",
            selectedText = state.salesInvoices.firstOrNull { it.id == refSaleId }?.let { "فاتورة #${it.no} - ${it.customerName}" } ?: "اختر الفاتورة المرجعية",
            options = state.salesInvoices,
            optionLabel = { "فاتورة #${it.no} - ${it.customerName} (${fmtMoney(it.netAmount)})" },
            onSelect = { loadFromRef(it) },
            enabled = !isPosted
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = date, onValueChange = { date = it }, enabled = !isPosted, label = { Text("التاريخ") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            AppDropdown(
                label = "طريقة التسوية",
                selectedText = paymentLabel(paymentType),
                options = listOf("cash", "credit", "transfer"),
                optionLabel = { paymentLabel(it) },
                onSelect = { paymentType = it },
                enabled = !isPosted,
                modifier = Modifier.weight(1f)
            )
        }
        InvoiceItemsEditor(items = items, products = state.products, isPurchase = false, readOnly = isPosted, onChange = { items = it })
        OutlinedTextField(value = note, onValueChange = { note = it }, enabled = !isPosted, label = { Text("سبب الإرجاع / ملاحظات") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        InvoiceTotalsCard(totalAmount, discountTotal, taxAmount, netAmount)
    }
}

@Composable
fun PurchaseInvoiceScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }

    val filtered = remember(state.purchaseInvoices, search, filter) {
        state.purchaseInvoices.filter { inv ->
            val matchText = search.isBlank() || inv.invoiceNo.toString().contains(search) || inv.supplierName.contains(search, true)
            val matchFilter = when (filter) {
                "مرحل" -> inv.status == "posted"
                "مسودة" -> inv.status != "posted"
                else -> true
            }
            matchText && matchFilter
        }
    }

    var editingId by remember { mutableIntStateOf(0) }
    var invoiceNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(todayDate()) }
    var supplierId by remember { mutableIntStateOf(state.suppliers.firstOrNull()?.id ?: 1) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    var currencyId by remember { mutableIntStateOf(state.currencies.firstOrNull()?.id ?: 1) }
    var paymentType by remember { mutableStateOf("cash") }
    var status by remember { mutableStateOf("draft") }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun newInvoice() {
        editingId = 0
        invoiceNo = 0
        date = todayDate()
        supplierId = state.suppliers.firstOrNull()?.id ?: 1
        warehouseId = state.warehouses.firstOrNull()?.id ?: 1
        paymentType = "cash"
        status = "draft"
        note = ""
        val firstProd = state.products.firstOrNull()
        val firstUnit = firstProd?.units?.firstOrNull()
        items = if (firstProd != null) {
            listOf(
                InvoiceItemDto(
                    productId = firstProd.id,
                    productUnitId = firstUnit?.id,
                    productName = firstProd.name,
                    unitName = firstUnit?.unitName ?: "حبة",
                    factor = firstUnit?.factor ?: 1.0,
                    quantity = 1.0,
                    price = firstUnit?.purchasePrice ?: 0.0
                )
            )
        } else emptyList()
    }

    fun loadInvoice(inv: PurchaseInvoiceDto) {
        editingId = inv.id
        invoiceNo = inv.invoiceNo
        date = inv.date
        supplierId = inv.supplierId
        warehouseId = inv.warehouseId
        currencyId = inv.currencyId
        paymentType = inv.paymentType
        status = inv.status
        note = inv.note ?: ""
        items = inv.items
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty() && editingId == 0 && items.isEmpty()) loadInvoice(filtered.first())
    }

    val isPosted = status == "posted"
    val totalAmount = items.sumOf { it.quantity * it.price }
    val discountTotal = items.sumOf { it.discount }
    val taxable = (totalAmount - discountTotal).coerceAtLeast(0.0)
    val taxAmount = ((taxable * 0.15) * 100).toLong() / 100.0
    val netAmount = ((taxable + taxAmount) * 100).toLong() / 100.0

    MasterDetailScreen(
        title = "فاتورة المشتريات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; filtered.getOrNull(idx)?.let(::loadInvoice) },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "مسودة", "مرحل"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            isPosted = isPosted,
            onNew = { newInvoice() },
            onSave = if (!isPosted && items.isNotEmpty()) ({
                vm.savePurchaseInvoice(
                    PurchaseInvoiceDto(
                        id = editingId,
                        invoiceNo = invoiceNo,
                        date = date,
                        supplierId = supplierId,
                        warehouseId = warehouseId,
                        currencyId = currencyId,
                        paymentType = paymentType,
                        note = note.ifBlank { null },
                        items = items
                    )
                )
            }) else null,
            onPost = if (editingId > 0 && !isPosted) ({ vm.postPurchaseInvoice(editingId) }) else null,
            onDelete = if (editingId > 0 && !isPosted) ({ vm.deletePurchaseInvoice(editingId); newInvoice() }) else null,
            onPrint = if (items.isNotEmpty()) ({
                val supName = state.suppliers.firstOrNull { it.id == supplierId }?.name ?: ""
                val html = PrintHelper.buildInvoiceHtml("فاتورة مشتريات", invoiceNo, date, "المورد", supName, paymentType, status, items, totalAmount, discountTotal, taxAmount, netAmount, note)
                PrintHelper.printHtml(context, "فاتورة_مشتريات_$invoiceNo", html)
            }) else null
        ),
        itemCard = { inv, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("فاتورة #${inv.invoiceNo} - ${inv.supplierName}", fontWeight = FontWeight.Bold)
                    Text("${inv.date} • ${paymentLabel(inv.paymentType)}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(inv.netAmount)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                    StatusBadge(if (inv.status == "posted") "مرحل" else "مسودة", inv.status == "posted")
                }
            }
        }
    ) {
        SectionHeader("رأس فاتورة المشتريات")
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = if (invoiceNo > 0) invoiceNo.toString() else "تلقائي", onValueChange = {}, readOnly = true, label = { Text("رقم الفاتورة") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            OutlinedTextField(value = date, onValueChange = { if (!isPosted) date = it }, enabled = !isPosted, label = { Text("التاريخ") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppDropdown(
                label = "المورد",
                selectedText = state.suppliers.firstOrNull { it.id == supplierId }?.name ?: "اختر المورد",
                options = state.suppliers,
                optionLabel = { it.name },
                onSelect = { supplierId = it.id },
                enabled = !isPosted,
                modifier = Modifier.weight(1.4f)
            )
            AppDropdown(
                label = "طريقة الدفع",
                selectedText = paymentLabel(paymentType),
                options = listOf("cash", "credit", "transfer"),
                optionLabel = { paymentLabel(it) },
                onSelect = { paymentType = it },
                enabled = !isPosted,
                modifier = Modifier.weight(1f)
            )
        }
        InvoiceItemsEditor(items = items, products = state.products, isPurchase = true, readOnly = isPosted, onChange = { items = it })
        OutlinedTextField(value = note, onValueChange = { note = it }, enabled = !isPosted, label = { Text("ملاحظات") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        InvoiceTotalsCard(totalAmount, discountTotal, taxAmount, netAmount)
    }
}

@Composable
fun PurchaseReturnScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    val filtered = state.purchaseReturns.filter { search.isBlank() || it.invoiceNo.toString().contains(search) || it.supplierName.contains(search, true) }

    var editingId by remember { mutableIntStateOf(0) }
    var invoiceNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(todayDate()) }
    var refPurchaseId by remember { mutableIntStateOf(state.purchaseInvoices.firstOrNull()?.id ?: 0) }
    var supplierId by remember { mutableIntStateOf(state.suppliers.firstOrNull()?.id ?: 1) }
    var paymentType by remember { mutableStateOf("cash") }
    var status by remember { mutableStateOf("draft") }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun loadFromRef(inv: PurchaseInvoiceDto) {
        refPurchaseId = inv.id
        supplierId = inv.supplierId
        paymentType = inv.paymentType
        items = inv.items
    }

    fun newReturn() {
        editingId = 0
        invoiceNo = 0
        date = todayDate()
        status = "draft"
        note = ""
        state.purchaseInvoices.firstOrNull()?.let(::loadFromRef)
    }

    fun loadReturn(pr: PurchaseReturnDto) {
        editingId = pr.id
        invoiceNo = pr.invoiceNo
        date = pr.date
        refPurchaseId = pr.purchaseId
        supplierId = pr.supplierId
        paymentType = pr.paymentType
        status = pr.status
        note = pr.note ?: ""
        items = pr.items
    }

    LaunchedEffect(filtered.size, state.purchaseInvoices.size) {
        if (filtered.isNotEmpty() && editingId == 0) loadReturn(filtered.first())
        else if (editingId == 0 && items.isEmpty()) state.purchaseInvoices.firstOrNull()?.let(::loadFromRef)
    }

    val isPosted = status == "posted"
    val totalAmount = items.sumOf { it.quantity * it.price }
    val discountTotal = items.sumOf { it.discount }
    val taxable = (totalAmount - discountTotal).coerceAtLeast(0.0)
    val taxAmount = ((taxable * 0.15) * 100).toLong() / 100.0
    val netAmount = ((taxable + taxAmount) * 100).toLong() / 100.0

    MasterDetailScreen(
        title = "مردود المشتريات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; filtered.getOrNull(idx)?.let(::loadReturn) },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            isPosted = isPosted,
            onNew = { newReturn() },
            onSave = if (!isPosted && items.isNotEmpty() && refPurchaseId > 0) ({
                vm.savePurchaseReturn(
                    PurchaseReturnDto(id = editingId, invoiceNo = invoiceNo, date = date, purchaseId = refPurchaseId, supplierId = supplierId, paymentType = paymentType, note = note.ifBlank { null }, items = items)
                )
            }) else null,
            onPost = if (editingId > 0 && !isPosted) ({ vm.postPurchaseReturn(editingId) }) else null,
            onDelete = if (editingId > 0 && !isPosted) ({ vm.deletePurchaseReturn(editingId); newReturn() }) else null,
            onPrint = if (items.isNotEmpty()) ({
                val supName = state.suppliers.firstOrNull { it.id == supplierId }?.name ?: ""
                val html = PrintHelper.buildInvoiceHtml("إشعار مدين - مردود مشتريات", invoiceNo, date, "المورد", supName, paymentType, status, items, totalAmount, discountTotal, taxAmount, netAmount, note)
                PrintHelper.printHtml(context, "مردود_مشتريات_$invoiceNo", html)
            }) else null
        ),
        itemCard = { pr, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("مردود #${pr.invoiceNo} (مرجع #${pr.referenceInvoiceNo})", fontWeight = FontWeight.Bold)
                    Text("${pr.date} • ${pr.supplierName}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(pr.netAmount)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                    StatusBadge(if (pr.status == "posted") "مرحل" else "مسودة", pr.status == "posted")
                }
            }
        }
    ) {
        SectionHeader("بيانات مردود المشتريات")
        AppDropdown(
            label = "فاتورة المشتريات المرجعية",
            selectedText = state.purchaseInvoices.firstOrNull { it.id == refPurchaseId }?.let { "فاتورة #${it.invoiceNo} - ${it.supplierName}" } ?: "اختر الفاتورة المرجعية",
            options = state.purchaseInvoices,
            optionLabel = { "فاتورة #${it.invoiceNo} - ${it.supplierName} (${fmtMoney(it.netAmount)})" },
            onSelect = { loadFromRef(it) },
            enabled = !isPosted
        )
        InvoiceItemsEditor(items = items, products = state.products, isPurchase = true, readOnly = isPosted, onChange = { items = it })
        OutlinedTextField(value = note, onValueChange = { note = it }, enabled = !isPosted, label = { Text("ملاحظات") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        InvoiceTotalsCard(totalAmount, discountTotal, taxAmount, netAmount)
    }
}

@Composable
private fun InvoiceItemsEditor(
    items: List<InvoiceItemDto>,
    products: List<ProductDto>,
    isPurchase: Boolean,
    readOnly: Boolean,
    onChange: (List<InvoiceItemDto>) -> Unit
) {
    SectionHeader("جدول تفاصيل الأصناف") {
        if (!readOnly) {
            OutlinedButton(onClick = {
                val p = products.firstOrNull() ?: return@OutlinedButton
                val u = p.units.firstOrNull()
                onChange(
                    items + InvoiceItemDto(
                        productStockId = p.productStockId,
                        productId = p.id,
                        productUnitId = u?.id,
                        productName = p.name,
                        unitName = u?.unitName ?: "حبة",
                        factor = u?.factor ?: 1.0,
                        quantity = 1.0,
                        price = if (isPurchase) (u?.purchasePrice ?: 0.0) else (u?.salePrice ?: 0.0)
                    )
                )
            }) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("إضافة صف")
            }
        }
    }

    SubTableContainer(headers = listOf("المنتج والوحدة" to 2f, "الكمية" to 0.8f, "السعر" to 0.9f, "الخصم" to 0.8f, "الإجمالي" to 0.9f)) {
        items.forEachIndexed { idx, row ->
            val selectedProd = products.firstOrNull { it.id == row.productId }
            val lineNet = (row.quantity * row.price) - row.discount
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppDropdown(
                        label = "المنتج",
                        selectedText = row.productName.ifBlank { selectedProd?.name ?: "اختر منتج" },
                        options = products,
                        optionLabel = { "${it.name} (${fmtMoney(it.currentQuantity)})" },
                        onSelect = { p ->
                            val u = p.units.firstOrNull()
                            onChange(items.toMutableList().also {
                                it[idx] = row.copy(
                                    productStockId = p.productStockId,
                                    productId = p.id,
                                    productUnitId = u?.id,
                                    productName = p.name,
                                    unitName = u?.unitName ?: "حبة",
                                    factor = u?.factor ?: 1.0,
                                    price = if (isPurchase) (u?.purchasePrice ?: 0.0) else (u?.salePrice ?: 0.0)
                                )
                            })
                        },
                        enabled = !readOnly,
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = row.quantity.toString(),
                        onValueChange = { v ->
                            onChange(items.toMutableList().also { it[idx] = row.copy(quantity = v.toDoubleOrNull() ?: 0.0) })
                        },
                        enabled = !readOnly,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(0.8f)
                    )
                    OutlinedTextField(
                        value = row.price.toString(),
                        onValueChange = { v ->
                            onChange(items.toMutableList().also { it[idx] = row.copy(price = v.toDoubleOrNull() ?: 0.0) })
                        },
                        enabled = !readOnly,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(0.9f)
                    )
                    OutlinedTextField(
                        value = row.discount.toString(),
                        onValueChange = { v ->
                            onChange(items.toMutableList().also { it[idx] = row.copy(discount = v.toDoubleOrNull() ?: 0.0) })
                        },
                        enabled = !readOnly,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(0.8f)
                    )
                    Column(modifier = Modifier.weight(0.9f), horizontalAlignment = Alignment.End) {
                        Text(fmtMoney(lineNet), fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                        if (!readOnly && items.size > 1) {
                            IconButton(onClick = { onChange(items.filterIndexed { i, _ -> i != idx }) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Filled.Delete, contentDescription = "حذف صف", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
                if (selectedProd != null && selectedProd.units.size > 1 && !readOnly) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        selectedProd.units.forEach { u ->
                            FilterChip(
                                selected = row.unitName == u.unitName,
                                onClick = {
                                    onChange(items.toMutableList().also {
                                        it[idx] = row.copy(
                                            productUnitId = u.id,
                                            unitName = u.unitName,
                                            factor = u.factor,
                                            price = if (isPurchase) u.purchasePrice else u.salePrice
                                        )
                                    })
                                },
                                label = { Text("${u.unitName} (×${u.factor.toInt()})") }
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
            }
        }
    }
}

@Composable
private fun InvoiceTotalsCard(total: Double, discount: Double, tax: Double, net: Double) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("الإجمالي قبل الخصم:")
                Text("${fmtMoney(total)} ر.س", fontFamily = JetBrainsMonoFontFamily)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("الخصم:")
                Text("${fmtMoney(discount)} ر.س", fontFamily = JetBrainsMonoFontFamily)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("ضريبة القيمة المضافة (15%):")
                Text("${fmtMoney(tax)} ر.س", fontFamily = JetBrainsMonoFontFamily)
            }
            HorizontalDivider()
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("الصافي النهائي:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text("${fmtMoney(net)} ر.س", fontWeight = FontWeight.Bold, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private fun paymentLabel(type: String): String = when (type) {
    "cash" -> "نقداً"
    "credit" -> "آجل"
    "transfer" -> "تحويل بنكي"
    else -> type
}
