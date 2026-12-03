package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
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
import com.example.data.network.*
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.components.*
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.DebitCrimsonBg
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.PrintHelper
import java.util.Locale

private fun todayDate(): String = currentDateTimeString(includeTime = true)

@Composable
fun SalesInvoiceScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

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

    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var invoiceNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(todayDate()) }
    var customerId by remember { mutableStateOf(state.customers.firstOrNull()?.id) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    val defaultCurr = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull() }
    var currencyId by remember { mutableIntStateOf(defaultCurr?.id ?: 1) }
    var exchangeRateStr by remember { mutableStateOf(if (defaultCurr?.isDefault != false) "1.0" else defaultCurr.exchangeRate.toString()) }
    var paymentType by remember { mutableStateOf("cash") }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun prepareNew() {
        editingId = 0; invoiceNo = 0; date = todayDate()
        customerId = state.customers.firstOrNull()?.id
        warehouseId = state.warehouses.firstOrNull()?.id ?: 1
        val dc = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
        currencyId = dc?.id ?: 1
        exchangeRateStr = if (dc?.isDefault != false) "1.0" else dc.exchangeRate.toString()
        paymentType = "cash"; note = ""
        val firstProd = state.products.firstOrNull()
        val firstUnit = firstProd?.units?.firstOrNull()
        items = if (firstProd != null) listOf(
            InvoiceItemDto(
                productStockId = firstProd.productStockId, productId = firstProd.id, productName = firstProd.name,
                unitName = firstUnit?.unitName ?: "حبة", factor = firstUnit?.factor ?: 1.0,
                quantity = 1.0, price = firstUnit?.salePrice ?: 0.0, discount = 0.0
            )
        ) else emptyList()
    }

    fun populateForm(inv: SalesInvoiceDto) {
        editingId = inv.id; invoiceNo = inv.no; date = inv.date; customerId = inv.customerId
        warehouseId = inv.warehouseId; currencyId = inv.currencyId
        exchangeRateStr = inv.exchangeRate.toString()
        paymentType = inv.paymentType
        note = inv.note ?: ""; items = inv.items
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty() && selectedIdx > filtered.lastIndex) selectedIdx = filtered.lastIndex
    }

    HandleSelectionDirective(
        section = AppSection.SALES_INVOICE,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank() || filter != "الكل",
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = ""; filter = "الكل" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    val activeItems = if (mode == ScreenMode.VIEW) (selected?.items ?: emptyList()) else items
    val computedTotals = com.example.util.MoneyMath.computeInvoiceTotals(
        activeItems.map { Triple(it.quantity, it.price, it.discount) }
    )
    val totalAmount = computedTotals.totalAmount.toDouble()
    val discountTotal = computedTotals.discountTotal.toDouble()
    val taxAmount = computedTotals.taxAmount.toDouble()
    val netAmount = computedTotals.netAmount.toDouble()

    MasterDetailScreen(
        title = "فاتورة المبيعات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "مسودة", "مرحل"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            isPosted = selected?.status == "posted" && mode == ScreenMode.VIEW,
            onNew = { vm.refreshNextNumbers(); prepareNew(); mode = ScreenMode.NEW },
            onEdit = if (selected != null && selected.status != "posted") ({ populateForm(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = if (items.isNotEmpty()) ({
                vm.saveSalesInvoice(
                    SalesInvoiceDto(
                        id = editingId, no = if (editingId > 0) invoiceNo else 0, date = date, paymentType = paymentType,
                        customerId = customerId, warehouseId = warehouseId, currencyId = currencyId,
                        exchangeRate = exchangeRateStr.toDoubleOrNull() ?: 1.0,
                        note = note.ifBlank { null }, items = items
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status != "posted") ({ vm.postSalesInvoice(selected.id) }) else null,
            onDelete = if (selected != null && selected.status != "posted") ({ vm.deleteSalesInvoice(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildInvoiceHtml(
                    "فاتورة مبيعات ضريبية", selected.no, selected.date, "العميل", selected.customerName,
                    selected.paymentType, selected.status, selected.items,
                    selected.totalAmount, selected.discountTotal, selected.taxAmount, selected.netAmount, selected.note
                )
                PrintHelper.printHtml(context, "فاتورة_مبيعات_${selected.no}", html)
            }) else null
        ),
        itemCard = { inv, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("فاتورة #${inv.no} - ${inv.customerName}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${inv.date} • ${paymentLabel(inv.paymentType)} • ${inv.currencyCode}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(inv.netAmount)} ${inv.currencyCode}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    if (inv.status == "posted" && inv.remainingAmount > 0.0) {
                        Text("متبقي: ${fmtMoney(inv.remainingAmount)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                    StatusBadge(if (inv.status == "posted") "مرحل" else "مسودة", inv.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر فاتورة من القائمة لعرض تفاصيلها أو اضغط جديد.")
            else {
                SectionHeader("تفاصيل فاتورة المبيعات #${selected.no}")
                DetailInfoCard(
                    listOf(
                        "رقم الفاتورة" to "#${selected.no}",
                        "التاريخ" to selected.date,
                        "العميل" to selected.customerName,
                        "طريقة الدفع" to paymentLabel(selected.paymentType),
                        "العملة وسعر الصرف" to "${selected.currencyCode} (×${fmtMoney(selected.exchangeRate)})",
                        "المقابل بالأساسية" to "${fmtMoney(selected.baseNetAmount)} ر.س",
                        "المدفوع / المتبقي" to "${fmtMoney(selected.paidAmount)} / ${fmtMoney(selected.remainingAmount)}",
                        "الحالة" to if (selected.status == "posted") "مرحّلة" else "مسودة",
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                ReadOnlyInvoiceItemsTable(selected.items)
                InvoiceTotalsCard(selected.totalAmount, selected.discountTotal, selected.taxAmount, selected.netAmount, selected.currencyCode)
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إنشاء فاتورة مبيعات" else "تعديل فاتورة المبيعات #$invoiceNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && invoiceNo > 0) invoiceNo.toString() else state.nextNumbers.salesInvoice.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم الفاتورة",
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
                SearchableDropdown(
                    label = "العميل",
                    selectedText = state.customers.firstOrNull { it.id == customerId }?.name ?: "عميل نقدي",
                    options = state.customers,
                    optionLabel = { it.name },
                    optionSubLabel = { "رقم ${it.no} • ${it.phone ?: "بدون هاتف"} • رصيد: ${fmtMoney(it.currentBalance)}" },
                    searchMatcher = { c, q -> c.name.contains(q, true) || c.no.toString().contains(q) || (c.phone ?: "").contains(q) },
                    onSelect = { customerId = it.id },
                    dialogTitle = "اختيار العميل",
                    searchPlaceholder = "ابحث باسم العميل أو رقمه أو هاتفه...",
                    modifier = Modifier.weight(1.4f)
                )
                AppDropdown(
                    label = "طريقة الدفع",
                    selectedText = paymentLabel(paymentType),
                    options = listOf("cash", "credit", "transfer"),
                    optionLabel = { paymentLabel(it) },
                    onSelect = { paymentType = it },
                    modifier = Modifier.weight(1f)
                )
            }
            val selectedCurrency = state.currencies.firstOrNull { it.id == currencyId }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppDropdown(
                    label = "المستودع",
                    selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "المستودع الرئيسي",
                    options = state.warehouses,
                    optionLabel = { it.name },
                    onSelect = { warehouseId = it.id },
                    modifier = Modifier.weight(1f)
                )
                AppDropdown(
                    label = "العملة",
                    selectedText = selectedCurrency?.let { "${it.code} (${it.symbol})" } ?: "SAR",
                    options = state.currencies,
                    optionLabel = { "${it.name} (${it.code})" },
                    onSelect = {
                        currencyId = it.id
                        exchangeRateStr = if (it.isDefault) "1.0" else it.exchangeRate.toString()
                    },
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(
                    value = exchangeRateStr,
                    onValueChange = { exchangeRateStr = it },
                    enabled = selectedCurrency?.isDefault != true,
                    readOnly = selectedCurrency?.isDefault == true,
                    label = "سعر الصرف",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(0.75f)
                )
            }
            val selectedWh = state.warehouses.firstOrNull { it.id == warehouseId }
            if (selectedWh != null && !selectedWh.isActive) {
                Surface(shape = RoundedCornerShape(8.dp), color = DebitCrimsonBg, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "تنبيه: المستودع المحدد «${selectedWh.name}» موقوف حالياً ولا يسمح بالترحيل منه.",
                        color = DebitCrimson,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
            InvoiceItemsEditor(
                items = items,
                products = state.products,
                warehouseId = warehouseId,
                batches = state.batches,
                isPurchase = false,
                onChange = { items = it },
                onNotifyMessage = { vm.notifyMessage(it) }
            )
            CompactTextField(value = note, onValueChange = { note = it }, label = "ملاحظات الفاتورة", minLines = 2)
            InvoiceTotalsCard(totalAmount, discountTotal, taxAmount, netAmount, selectedCurrency?.code ?: "SAR")
        }
    }
}

@Composable
fun SalesReturnScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

    val filtered = state.salesReturns.filter { search.isBlank() || it.invoiceNo.toString().contains(search) || it.customerName.contains(search, true) }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var invoiceNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(todayDate()) }
    var refSaleId by remember { mutableIntStateOf(state.salesInvoices.firstOrNull()?.id ?: 0) }
    var customerId by remember { mutableIntStateOf(state.customers.firstOrNull()?.id ?: 1) }
    var currencyId by remember { mutableIntStateOf(1) }
    var exchangeRate by remember { mutableDoubleStateOf(1.0) }
    var paymentType by remember { mutableStateOf("cash") }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun loadFromRef(inv: SalesInvoiceDto) {
        refSaleId = inv.id; customerId = inv.customerId ?: (state.customers.firstOrNull()?.id ?: 1)
        currencyId = inv.currencyId; exchangeRate = inv.exchangeRate
        paymentType = inv.paymentType; items = inv.items
    }
    fun prepareNew() {
        editingId = 0; invoiceNo = 0; date = todayDate(); note = ""
        state.salesInvoices.firstOrNull()?.let(::loadFromRef)
    }

    HandleSelectionDirective(
        section = AppSection.SALES_RETURN,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank(),
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = "" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    val retTotals = com.example.util.MoneyMath.computeInvoiceTotals(
        items.map { Triple(it.quantity, it.price, it.discount) }
    )
    val totalAmount = retTotals.totalAmount.toDouble()
    val discountTotal = retTotals.discountTotal.toDouble()
    val taxAmount = retTotals.taxAmount.toDouble()
    val netAmount = retTotals.netAmount.toDouble()

    MasterDetailScreen(
        title = "مردود المبيعات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل"),
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            isPosted = selected?.status == "posted" && mode == ScreenMode.VIEW,
            onNew = { vm.refreshNextNumbers(); prepareNew(); mode = ScreenMode.NEW },
            onEdit = if (selected != null && selected.status != "posted") ({
                editingId = selected.id; invoiceNo = selected.invoiceNo; date = selected.date
                refSaleId = selected.saleId; customerId = selected.customerId
                currencyId = selected.currencyId; exchangeRate = selected.exchangeRate
                paymentType = selected.paymentType
                note = selected.note ?: ""; items = selected.items
                mode = ScreenMode.EDIT
            }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = if (items.isNotEmpty() && refSaleId > 0) ({
                vm.saveSalesReturn(SalesReturnDto(id = editingId, invoiceNo = if (editingId > 0) invoiceNo else 0, date = date, saleId = refSaleId, customerId = customerId, currencyId = currencyId, exchangeRate = exchangeRate, paymentType = paymentType, note = note.ifBlank { null }, items = items))
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status != "posted") ({ vm.postSalesReturn(selected.id) }) else null,
            onDelete = if (selected != null && selected.status != "posted") ({ vm.deleteSalesReturn(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildInvoiceHtml("إشعار دائن - مردود مبيعات", selected.invoiceNo, selected.date, "العميل", selected.customerName, selected.paymentType, selected.status, selected.items, selected.totalAmount, 0.0, selected.taxAmount, selected.netAmount, selected.note)
                PrintHelper.printHtml(context, "مردود_مبيعات_${selected.invoiceNo}", html)
            }) else null
        ),
        itemCard = { sr, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("مردود #${sr.invoiceNo} (مرجع #${sr.referenceInvoiceNo})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${sr.date} • ${sr.customerName}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(sr.netAmount)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    StatusBadge(if (sr.status == "posted") "مرحل" else "مسودة", sr.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("لا توجد مرتجعات مبيعات، اضغط جديد لإضافة مردود.")
            else {
                SectionHeader("تفاصيل مردود المبيعات #${selected.invoiceNo}")
                DetailInfoCard(
                    listOf(
                        "رقم المردود" to "#${selected.invoiceNo}",
                        "الفاتورة المرجعية" to "#${selected.referenceInvoiceNo}",
                        "التاريخ" to selected.date,
                        "العميل" to selected.customerName,
                        "التسوية" to paymentLabel(selected.paymentType),
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                ReadOnlyInvoiceItemsTable(selected.items)
                InvoiceTotalsCard(selected.totalAmount, 0.0, selected.taxAmount, selected.netAmount)
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "بيانات مردود المبيعات" else "تعديل مردود المبيعات #$invoiceNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && invoiceNo > 0) invoiceNo.toString() else state.nextNumbers.salesReturn.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم المردود",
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
            SearchableDropdown(
                label = "الفاتورة المرجعية",
                selectedText = state.salesInvoices.firstOrNull { it.id == refSaleId }?.let { "فاتورة #${it.no} - ${it.customerName}" } ?: "اختر الفاتورة المرجعية",
                options = state.salesInvoices,
                optionLabel = { "فاتورة #${it.no} - ${it.customerName}" },
                optionSubLabel = { "${it.date} • الصافي: ${fmtMoney(it.netAmount)} ر.س" },
                searchMatcher = { inv, q -> inv.no.toString().contains(q) || inv.customerName.contains(q, true) },
                onSelect = { loadFromRef(it) },
                dialogTitle = "اختيار فاتورة المبيعات المرجعية",
                searchPlaceholder = "ابحث برقم الفاتورة أو اسم العميل..."
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchableDropdown(
                    label = "العميل",
                    selectedText = state.customers.firstOrNull { it.id == customerId }?.name ?: "اختر العميل",
                    options = state.customers,
                    optionLabel = { it.name },
                    optionSubLabel = { "رقم ${it.no} • ${it.phone ?: "بدون هاتف"}" },
                    searchMatcher = { c, q -> c.name.contains(q, true) || c.no.toString().contains(q) || (c.phone ?: "").contains(q) },
                    onSelect = { customerId = it.id },
                    dialogTitle = "اختيار العميل",
                    searchPlaceholder = "ابحث باسم العميل أو رقمه...",
                    modifier = Modifier.weight(1.3f)
                )
                AppDropdown(
                    label = "طريقة التسوية",
                    selectedText = paymentLabel(paymentType),
                    options = listOf("cash", "credit", "transfer"),
                    optionLabel = { paymentLabel(it) },
                    onSelect = { paymentType = it },
                    modifier = Modifier.weight(1f)
                )
            }
            InvoiceItemsEditor(
                items = items,
                products = state.products,
                warehouseId = state.salesInvoices.firstOrNull { it.id == refSaleId }?.warehouseId ?: 1,
                batches = state.batches,
                isPurchase = false,
                onChange = { items = it },
                onNotifyMessage = { vm.notifyMessage(it) }
            )
            CompactTextField(value = note, onValueChange = { note = it }, label = "سبب الإرجاع / ملاحظات", minLines = 2)
            InvoiceTotalsCard(totalAmount, discountTotal, taxAmount, netAmount)
        }
    }
}

@Composable
fun PurchaseInvoiceScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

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

    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var invoiceNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(todayDate()) }
    var supplierId by remember { mutableIntStateOf(state.suppliers.firstOrNull()?.id ?: 1) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    val defaultPurchaseCurr = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull() }
    var currencyId by remember { mutableIntStateOf(defaultPurchaseCurr?.id ?: 1) }
    var exchangeRateStr by remember { mutableStateOf(if (defaultPurchaseCurr?.isDefault != false) "1.0" else defaultPurchaseCurr.exchangeRate.toString()) }
    var paymentType by remember { mutableStateOf("cash") }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun prepareNew() {
        editingId = 0; invoiceNo = 0; date = todayDate()
        supplierId = state.suppliers.firstOrNull()?.id ?: 1
        warehouseId = state.warehouses.firstOrNull()?.id ?: 1
        val dc = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
        currencyId = dc?.id ?: 1
        exchangeRateStr = if (dc?.isDefault != false) "1.0" else dc.exchangeRate.toString()
        paymentType = "cash"; note = ""
        val firstProd = state.products.firstOrNull()
        val firstUnit = firstProd?.units?.firstOrNull()
        items = if (firstProd != null) listOf(
            InvoiceItemDto(
                productId = firstProd.id, productUnitId = firstUnit?.id, productName = firstProd.name,
                unitName = firstUnit?.unitName ?: "حبة", factor = firstUnit?.factor ?: 1.0,
                quantity = 1.0, price = firstUnit?.purchasePrice ?: 0.0
            )
        ) else emptyList()
    }

    fun populateForm(inv: PurchaseInvoiceDto) {
        editingId = inv.id; invoiceNo = inv.invoiceNo; date = inv.date; supplierId = inv.supplierId
        warehouseId = inv.warehouseId; currencyId = inv.currencyId
        exchangeRateStr = inv.exchangeRate.toString()
        paymentType = inv.paymentType
        note = inv.note ?: ""; items = inv.items
    }

    HandleSelectionDirective(
        section = AppSection.PURCHASE_INVOICE,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank() || filter != "الكل",
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = ""; filter = "الكل" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    val purchaseTotals = com.example.util.MoneyMath.computeInvoiceTotals(
        items.map { Triple(it.quantity, it.price, it.discount) }
    )
    val totalAmount = purchaseTotals.totalAmount.toDouble()
    val discountTotal = purchaseTotals.discountTotal.toDouble()
    val taxAmount = purchaseTotals.taxAmount.toDouble()
    val netAmount = purchaseTotals.netAmount.toDouble()

    MasterDetailScreen(
        title = "فاتورة المشتريات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "مسودة", "مرحل"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            isPosted = selected?.status == "posted" && mode == ScreenMode.VIEW,
            onNew = { vm.refreshNextNumbers(); prepareNew(); mode = ScreenMode.NEW },
            onEdit = if (selected != null && selected.status != "posted") ({ populateForm(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = if (items.isNotEmpty()) ({
                vm.savePurchaseInvoice(
                    PurchaseInvoiceDto(
                        id = editingId,
                        invoiceNo = if (editingId > 0) invoiceNo else 0,
                        date = date,
                        supplierId = supplierId,
                        warehouseId = warehouseId,
                        currencyId = currencyId,
                        exchangeRate = exchangeRateStr.toDoubleOrNull() ?: 1.0,
                        paymentType = paymentType,
                        note = note.ifBlank { null },
                        items = items
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status != "posted") ({ vm.postPurchaseInvoice(selected.id) }) else null,
            onDelete = if (selected != null && selected.status != "posted") ({ vm.deletePurchaseInvoice(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildInvoiceHtml("فاتورة مشتريات", selected.invoiceNo, selected.date, "المورد", selected.supplierName, selected.paymentType, selected.status, selected.items, selected.totalAmount, selected.discountTotal, selected.taxAmount, selected.netAmount, selected.note)
                PrintHelper.printHtml(context, "فاتورة_مشتريات_${selected.invoiceNo}", html)
            }) else null
        ),
        itemCard = { inv, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("فاتورة #${inv.invoiceNo} - ${inv.supplierName}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${inv.date} • ${paymentLabel(inv.paymentType)} • ${inv.currencyCode}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(inv.netAmount)} ${inv.currencyCode}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    if (inv.status == "posted" && inv.remainingAmount > 0.0) {
                        Text("متبقي: ${fmtMoney(inv.remainingAmount)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                    StatusBadge(if (inv.status == "posted") "مرحل" else "مسودة", inv.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر فاتورة مشتريات لعرض تفاصيلها أو اضغط جديد.")
            else {
                SectionHeader("تفاصيل فاتورة المشتريات #${selected.invoiceNo}")
                DetailInfoCard(
                    listOf(
                        "رقم الفاتورة" to "#${selected.invoiceNo}",
                        "التاريخ" to selected.date,
                        "المورد" to selected.supplierName,
                        "طريقة الدفع" to paymentLabel(selected.paymentType),
                        "العملة وسعر الصرف" to "${selected.currencyCode} (×${fmtMoney(selected.exchangeRate)})",
                        "المقابل بالأساسية" to "${fmtMoney(selected.baseNetAmount)} ر.س",
                        "المدفوع / المتبقي" to "${fmtMoney(selected.paidAmount)} / ${fmtMoney(selected.remainingAmount)}",
                        "الحالة" to if (selected.status == "posted") "مرحّلة" else "مسودة",
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                ReadOnlyInvoiceItemsTable(selected.items)
                InvoiceTotalsCard(selected.totalAmount, selected.discountTotal, selected.taxAmount, selected.netAmount, selected.currencyCode)
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إنشاء فاتورة مشتريات" else "تعديل فاتورة المشتريات #$invoiceNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && invoiceNo > 0) invoiceNo.toString() else state.nextNumbers.purchaseInvoice.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم الفاتورة",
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
                SearchableDropdown(
                    label = "المورد",
                    selectedText = state.suppliers.firstOrNull { it.id == supplierId }?.name ?: "اختر المورد",
                    options = state.suppliers,
                    optionLabel = { it.name },
                    optionSubLabel = { "رقم ${it.no} • ${it.phone ?: "بدون هاتف"} • مستحق: ${fmtMoney(it.currentBalance)}" },
                    searchMatcher = { s, q -> s.name.contains(q, true) || s.no.toString().contains(q) || (s.phone ?: "").contains(q) },
                    onSelect = { supplierId = it.id },
                    dialogTitle = "اختيار المورد",
                    searchPlaceholder = "ابحث باسم المورد أو رقمه أو هاتفه...",
                    modifier = Modifier.weight(1.4f)
                )
                AppDropdown(
                    label = "طريقة الدفع",
                    selectedText = paymentLabel(paymentType),
                    options = listOf("cash", "credit", "transfer"),
                    optionLabel = { paymentLabel(it) },
                    onSelect = { paymentType = it },
                    modifier = Modifier.weight(1f)
                )
            }
            val selectedPurCurrency = state.currencies.firstOrNull { it.id == currencyId }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppDropdown(
                    label = "المستودع",
                    selectedText = state.warehouses.firstOrNull { it.id == warehouseId }?.name ?: "المستودع الرئيسي",
                    options = state.warehouses,
                    optionLabel = { it.name },
                    onSelect = { warehouseId = it.id },
                    modifier = Modifier.weight(1f)
                )
                AppDropdown(
                    label = "العملة",
                    selectedText = selectedPurCurrency?.let { "${it.code} (${it.symbol})" } ?: "SAR",
                    options = state.currencies,
                    optionLabel = { "${it.name} (${it.code})" },
                    onSelect = {
                        currencyId = it.id
                        exchangeRateStr = if (it.isDefault) "1.0" else it.exchangeRate.toString()
                    },
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(
                    value = exchangeRateStr,
                    onValueChange = { exchangeRateStr = it },
                    enabled = selectedPurCurrency?.isDefault != true,
                    readOnly = selectedPurCurrency?.isDefault == true,
                    label = "سعر الصرف",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(0.75f)
                )
            }
            val selectedPurWh = state.warehouses.firstOrNull { it.id == warehouseId }
            if (selectedPurWh != null && !selectedPurWh.isActive) {
                Surface(shape = RoundedCornerShape(8.dp), color = DebitCrimsonBg, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "تنبيه: المستودع المحدد «${selectedPurWh.name}» موقوف حالياً.",
                        color = DebitCrimson,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
            InvoiceItemsEditor(
                items = items,
                products = state.products,
                warehouseId = warehouseId,
                batches = state.batches,
                isPurchase = true,
                onChange = { items = it },
                onNotifyMessage = { vm.notifyMessage(it) }
            )
            CompactTextField(value = note, onValueChange = { note = it }, label = "ملاحظات", minLines = 2)
            InvoiceTotalsCard(totalAmount, discountTotal, taxAmount, netAmount, selectedPurCurrency?.code ?: "SAR")
        }
    }
}

@Composable
fun PurchaseReturnScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

    val filtered = state.purchaseReturns.filter { search.isBlank() || it.invoiceNo.toString().contains(search) || it.supplierName.contains(search, true) }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var invoiceNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(todayDate()) }
    var refPurchaseId by remember { mutableIntStateOf(state.purchaseInvoices.firstOrNull()?.id ?: 0) }
    var supplierId by remember { mutableIntStateOf(state.suppliers.firstOrNull()?.id ?: 1) }
    var currencyId by remember { mutableIntStateOf(1) }
    var exchangeRate by remember { mutableDoubleStateOf(1.0) }
    var paymentType by remember { mutableStateOf("cash") }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun loadFromRef(inv: PurchaseInvoiceDto) {
        refPurchaseId = inv.id; supplierId = inv.supplierId
        currencyId = inv.currencyId; exchangeRate = inv.exchangeRate
        paymentType = inv.paymentType; items = inv.items
    }
    fun prepareNew() {
        editingId = 0; invoiceNo = 0; date = todayDate(); note = ""
        state.purchaseInvoices.firstOrNull()?.let(::loadFromRef)
    }

    HandleSelectionDirective(
        section = AppSection.PURCHASE_RETURN,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank(),
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = "" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    val prTotals = com.example.util.MoneyMath.computeInvoiceTotals(
        items.map { Triple(it.quantity, it.price, it.discount) }
    )
    val totalAmount = prTotals.totalAmount.toDouble()
    val discountTotal = prTotals.discountTotal.toDouble()
    val taxAmount = prTotals.taxAmount.toDouble()
    val netAmount = prTotals.netAmount.toDouble()

    MasterDetailScreen(
        title = "مردود المشتريات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل"),
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            isPosted = selected?.status == "posted" && mode == ScreenMode.VIEW,
            onNew = { vm.refreshNextNumbers(); prepareNew(); mode = ScreenMode.NEW },
            onEdit = if (selected != null && selected.status != "posted") ({
                editingId = selected.id; invoiceNo = selected.invoiceNo; date = selected.date
                refPurchaseId = selected.purchaseId; supplierId = selected.supplierId
                currencyId = selected.currencyId; exchangeRate = selected.exchangeRate
                paymentType = selected.paymentType
                note = selected.note ?: ""; items = selected.items
                mode = ScreenMode.EDIT
            }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = if (items.isNotEmpty() && refPurchaseId > 0) ({
                vm.savePurchaseReturn(PurchaseReturnDto(id = editingId, invoiceNo = if (editingId > 0) invoiceNo else 0, date = date, purchaseId = refPurchaseId, supplierId = supplierId, currencyId = currencyId, exchangeRate = exchangeRate, paymentType = paymentType, note = note.ifBlank { null }, items = items))
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status != "posted") ({ vm.postPurchaseReturn(selected.id) }) else null,
            onDelete = if (selected != null && selected.status != "posted") ({ vm.deletePurchaseReturn(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildInvoiceHtml("إشعار مدين - مردود مشتريات", selected.invoiceNo, selected.date, "المورد", selected.supplierName, selected.paymentType, selected.status, selected.items, selected.totalAmount, 0.0, selected.taxAmount, selected.netAmount, selected.note)
                PrintHelper.printHtml(context, "مردود_مشتريات_${selected.invoiceNo}", html)
            }) else null
        ),
        itemCard = { pr, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("مردود #${pr.invoiceNo} (مرجع #${pr.referenceInvoiceNo})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${pr.date} • ${pr.supplierName}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(pr.netAmount)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    StatusBadge(if (pr.status == "posted") "مرحل" else "مسودة", pr.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("لا توجد مرتجعات مشتريات، اضغط جديد لإضافة مردود.")
            else {
                SectionHeader("تفاصيل مردود المشتريات #${selected.invoiceNo}")
                DetailInfoCard(
                    listOf(
                        "رقم المردود" to "#${selected.invoiceNo}",
                        "الفاتورة المرجعية" to "#${selected.referenceInvoiceNo}",
                        "التاريخ" to selected.date,
                        "المورد" to selected.supplierName,
                        "التسوية" to paymentLabel(selected.paymentType),
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                ReadOnlyInvoiceItemsTable(selected.items)
                InvoiceTotalsCard(selected.totalAmount, 0.0, selected.taxAmount, selected.netAmount)
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "بيانات مردود المشتريات" else "تعديل مردود المشتريات #$invoiceNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && invoiceNo > 0) invoiceNo.toString() else state.nextNumbers.purchaseReturn.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم المردود",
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
            SearchableDropdown(
                label = "فاتورة المشتريات المرجعية",
                selectedText = state.purchaseInvoices.firstOrNull { it.id == refPurchaseId }?.let { "فاتورة #${it.invoiceNo} - ${it.supplierName}" } ?: "اختر الفاتورة المرجعية",
                options = state.purchaseInvoices,
                optionLabel = { "فاتورة #${it.invoiceNo} - ${it.supplierName}" },
                optionSubLabel = { "${it.date} • الصافي: ${fmtMoney(it.netAmount)} ر.س" },
                searchMatcher = { inv, q -> inv.invoiceNo.toString().contains(q) || inv.supplierName.contains(q, true) },
                onSelect = { loadFromRef(it) },
                dialogTitle = "اختيار فاتورة المشتريات المرجعية",
                searchPlaceholder = "ابحث برقم الفاتورة أو اسم المورد..."
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchableDropdown(
                    label = "المورد",
                    selectedText = state.suppliers.firstOrNull { it.id == supplierId }?.name ?: "اختر المورد",
                    options = state.suppliers,
                    optionLabel = { it.name },
                    optionSubLabel = { "رقم ${it.no} • ${it.phone ?: "بدون هاتف"}" },
                    searchMatcher = { s, q -> s.name.contains(q, true) || s.no.toString().contains(q) || (s.phone ?: "").contains(q) },
                    onSelect = { supplierId = it.id },
                    dialogTitle = "اختيار المورد",
                    searchPlaceholder = "ابحث باسم المورد أو رقمه...",
                    modifier = Modifier.weight(1.3f)
                )
                AppDropdown(
                    label = "طريقة التسوية",
                    selectedText = paymentLabel(paymentType),
                    options = listOf("cash", "credit", "transfer"),
                    optionLabel = { paymentLabel(it) },
                    onSelect = { paymentType = it },
                    modifier = Modifier.weight(1f)
                )
            }
            InvoiceItemsEditor(
                items = items,
                products = state.products,
                warehouseId = state.purchaseInvoices.firstOrNull { it.id == refPurchaseId }?.warehouseId ?: 1,
                batches = state.batches,
                isPurchase = true,
                onChange = { items = it },
                onNotifyMessage = { vm.notifyMessage(it) }
            )
            CompactTextField(value = note, onValueChange = { note = it }, label = "ملاحظات", minLines = 2)
            InvoiceTotalsCard(totalAmount, discountTotal, taxAmount, netAmount)
        }
    }
}

@Composable
private fun ReadOnlyInvoiceItemsTable(items: List<InvoiceItemDto>) {
    SectionHeader("الأصناف (${items.size})")
    SubTableContainer(headers = listOf("المنتج" to 1.8f, "الوحدة" to 0.8f, "الكمية" to 0.7f, "السعر" to 0.9f, "الإجمالي" to 1f)) {
        items.forEach { it ->
            val lineNet = (it.quantity * it.price) - it.discount
            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it.productName, modifier = Modifier.weight(1.8f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Text(it.unitName, modifier = Modifier.weight(0.8f), style = MaterialTheme.typography.bodySmall)
                    Text(fmtMoney(it.quantity), modifier = Modifier.weight(0.7f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    Text(fmtMoney(it.price), modifier = Modifier.weight(0.9f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    Text(fmtMoney(lineNet), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                }
                if (!it.batchNo.isNullOrBlank() || !it.expiryDate.isNullOrBlank()) {
                    Text(
                        "تشغيلة: ${it.batchNo ?: "-"} • صلاحية: ${it.expiryDate ?: "-"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun InvoiceItemsEditor(
    items: List<InvoiceItemDto>,
    products: List<ProductDto>,
    warehouseId: Int,
    batches: List<ProductBatchDto>,
    isPurchase: Boolean,
    onChange: (List<InvoiceItemDto>) -> Unit,
    onNotifyMessage: ((String) -> Unit)? = null
) {
    var showBarcodeScanner by remember { mutableStateOf(false) }
    val latestItems by rememberUpdatedState(items)
    val latestProducts by rememberUpdatedState(products)

    fun availableInWarehouse(p: ProductDto): Double =
        p.warehouseStocks.firstOrNull { it.warehouseId == warehouseId }?.quantity
            ?: if (p.warehouseId == warehouseId) p.currentQuantity else 0.0

    if (showBarcodeScanner) {
        BarcodeScannerDialog(
            title = "مسح باركود المنتج",
            subtitle = "امسح الباركود لإضافة المنتج للفاتورة أو زيادة كميته",
            allowContinuousMode = true,
            onDismiss = { showBarcodeScanner = false },
            onBarcodeScanned = { scannedCode ->
                val code = scannedCode.trim()
                val matched = latestProducts.firstOrNull {
                    it.barcode?.trim()?.equals(code, ignoreCase = true) == true
                } ?: latestProducts.firstOrNull { it.no.toString() == code }

                if (matched == null) {
                    BarcodeScanFeedback(
                        success = false,
                        message = "لا يوجد منتج مسجل بالباركود: $code"
                    )
                } else if (matched.isStopped) {
                    BarcodeScanFeedback(
                        success = false,
                        message = "المنتج «${matched.name}» موقوف حالياً"
                    )
                } else {
                    val currentList = latestItems.toMutableList()
                    val existingIdx = currentList.indexOfFirst { it.productId == matched.id }
                    val feedbackMsg = if (existingIdx >= 0) {
                        val existing = currentList[existingIdx]
                        val newQty = existing.quantity + 1.0
                        currentList[existingIdx] = existing.copy(quantity = newQty)
                        "تم زيادة كمية «${matched.name}» إلى ${fmtMoney(newQty)}"
                    } else {
                        val u = matched.units.firstOrNull { it.isBaseUnit } ?: matched.units.firstOrNull()
                        currentList.add(
                            InvoiceItemDto(
                                productStockId = matched.productStockId,
                                productId = matched.id,
                                productUnitId = u?.id,
                                productName = matched.name,
                                unitName = u?.unitName ?: "حبة",
                                factor = u?.factor ?: 1.0,
                                quantity = 1.0,
                                price = if (isPurchase) (u?.purchasePrice ?: 0.0) else (u?.salePrice ?: 0.0)
                            )
                        )
                        "تمت إضافة «${matched.name}» إلى الفاتورة"
                    }
                    onChange(currentList)
                    onNotifyMessage?.invoke(feedbackMsg)
                    BarcodeScanFeedback(success = true, message = feedbackMsg)
                }
            }
        )
    }

    SectionHeader("تفاصيل الأصناف (${items.size})") {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = { showBarcodeScanner = true },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("scan_barcode_invoice_button")
            ) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = "مسح باركود المنتج", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("مسح باركود", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = {
                    val p = products.firstOrNull() ?: return@OutlinedButton
                    val u = p.units.firstOrNull()
                    onChange(
                        items + InvoiceItemDto(
                            productStockId = p.productStockId, productId = p.id, productUnitId = u?.id,
                            productName = p.name, unitName = u?.unitName ?: "حبة", factor = u?.factor ?: 1.0,
                            quantity = 1.0, price = if (isPurchase) (u?.purchasePrice ?: 0.0) else (u?.salePrice ?: 0.0)
                        )
                    )
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("add_invoice_item_button")
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("إضافة صف", style = MaterialTheme.typography.labelMedium)
            }
        }
    }

    items.forEachIndexed { idx, row ->
        val selectedProd = products.firstOrNull { it.id == row.productId }
        val whAvail = selectedProd?.let { availableInWarehouse(it) } ?: 0.0
        val lineNet = (row.quantity * row.price) - row.discount
        val isTracked = selectedProd != null && (selectedProd.trackBatch || selectedProd.trackExpiry)
        val prodBatches = if (isTracked && !isPurchase) {
            batches.filter { it.productId == row.productId && it.warehouseId == warehouseId && it.remainingQtyBase > 0 }
        } else emptyList()

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SearchableDropdown(
                        label = "المنتج #${idx + 1}",
                        selectedText = row.productName.ifBlank { selectedProd?.name ?: "اختر منتج" },
                        options = products,
                        optionLabel = { it.name },
                        optionSubLabel = { p ->
                            val u = p.units.firstOrNull { it.isBaseUnit } ?: p.units.firstOrNull()
                            val price = if (isPurchase) (u?.purchasePrice ?: 0.0) else (u?.salePrice ?: 0.0)
                            val barcodePart = if (!p.barcode.isNullOrBlank()) " • باركود ${p.barcode}" else ""
                            "رقم ${p.no}$barcodePart • بالمستودع: ${fmtMoney(availableInWarehouse(p))} • السعر: ${fmtMoney(price)}"
                        },
                        searchMatcher = { p, q ->
                            p.name.contains(q, true) || p.no.toString().contains(q) || (p.barcode ?: "").contains(q, true)
                        },
                        onSelect = { p ->
                            val u = p.units.firstOrNull()
                            onChange(items.toMutableList().also {
                                it[idx] = row.copy(
                                    productStockId = p.productStockId, productId = p.id, productUnitId = u?.id,
                                    productName = p.name, unitName = u?.unitName ?: "حبة", factor = u?.factor ?: 1.0,
                                    price = if (isPurchase) (u?.purchasePrice ?: 0.0) else (u?.salePrice ?: 0.0),
                                    batchId = null, batchNo = null, expiryDate = null
                                )
                            })
                        },
                        dialogTitle = "اختيار المنتج",
                        searchPlaceholder = "ابحث باسم المنتج أو رقمه أو الباركود...",
                        modifier = Modifier.weight(1f)
                    )
                    if (items.size > 1) {
                        IconButton(
                            onClick = { onChange(items.filterIndexed { i, _ -> i != idx }) },
                            modifier = Modifier.size(48.dp).padding(top = 10.dp)
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = "حذف صف", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                if (selectedProd != null) {
                    Text(
                        "المتوفر بالمستودع المحدد: ${fmtMoney(whAvail)} (بالأساسية)",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!isPurchase && (row.quantity * row.factor) > whAvail) DebitCrimson else CreditGreen
                    )
                }

                if (selectedProd != null && selectedProd.units.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        selectedProd.units.forEach { u ->
                            FilterChip(
                                selected = row.unitName == u.unitName,
                                onClick = {
                                    onChange(items.toMutableList().also {
                                        it[idx] = row.copy(
                                            productUnitId = u.id, unitName = u.unitName, factor = u.factor,
                                            price = if (isPurchase) u.purchasePrice else u.salePrice
                                        )
                                    })
                                },
                                label = { Text("${u.unitName} (×${u.factor.toInt()})", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                    CompactTextField(
                        value = row.quantity.toString(),
                        onValueChange = { v -> onChange(items.toMutableList().also { it[idx] = row.copy(quantity = v.toDoubleOrNull() ?: 0.0) }) },
                        label = "الكمية",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                    CompactTextField(
                        value = row.price.toString(),
                        onValueChange = { v -> onChange(items.toMutableList().also { it[idx] = row.copy(price = v.toDoubleOrNull() ?: 0.0) }) },
                        label = "السعر",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                    CompactTextField(
                        value = row.discount.toString(),
                        onValueChange = { v -> onChange(items.toMutableList().also { it[idx] = row.copy(discount = v.toDoubleOrNull() ?: 0.0) }) },
                        label = "الخصم",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                    Column(modifier = Modifier.weight(1f).padding(bottom = 8.dp), horizontalAlignment = Alignment.End) {
                        Text("الإجمالي", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtMoney(lineNet), fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    }
                }

                // Conditional batch/expiry inputs ONLY when product tracks batch or expiry
                if (isTracked) {
                    if (isPurchase) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompactTextField(
                                value = row.batchNo ?: "",
                                onValueChange = { v -> onChange(items.toMutableList().also { it[idx] = row.copy(batchNo = v.ifBlank { null }) }) },
                                label = "رقم التشغيلة",
                                modifier = Modifier.weight(1f)
                            )
                            if (selectedProd!!.trackExpiry) {
                                CompactDateTimeField(
                                    value = row.expiryDate ?: "",
                                    onValueChange = { v -> onChange(items.toMutableList().also { it[idx] = row.copy(expiryDate = v.ifBlank { null }) }) },
                                    label = "تاريخ الصلاحية",
                                    includeTime = false,
                                    allowClear = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    } else if (prodBatches.isNotEmpty()) {
                        AppDropdown(
                            label = "التشغيلة (اختياري أو صرف FEFO/FIFO تلقائي)",
                            selectedText = row.batchNo ?: "تخصيص تلقائي",
                            options = listOf<ProductBatchDto?>(null) + prodBatches,
                            optionLabel = { b ->
                                if (b == null) "تخصيص تلقائي"
                                else "${b.batchNo} • متبقي ${fmtMoney(b.remainingQtyBase)} • انتهاء ${b.expiryDate ?: "-"}"
                            },
                            onSelect = { b ->
                                onChange(items.toMutableList().also {
                                    it[idx] = row.copy(batchId = b?.id, batchNo = b?.batchNo, expiryDate = b?.expiryDate)
                                })
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InvoiceTotalsCard(total: Double, discount: Double, tax: Double, net: Double, currencyCode: String = "SAR") {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("الإجمالي قبل الخصم:", style = MaterialTheme.typography.bodySmall)
                Text("${fmtMoney(total)} $currencyCode", fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("الخصم:", style = MaterialTheme.typography.bodySmall)
                Text("${fmtMoney(discount)} $currencyCode", fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("ضريبة القيمة المضافة (15%):", style = MaterialTheme.typography.bodySmall)
                Text("${fmtMoney(tax)} $currencyCode", fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("الصافي النهائي:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Text("${fmtMoney(net)} $currencyCode", fontWeight = FontWeight.Bold, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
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

