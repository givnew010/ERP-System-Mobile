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
import com.example.util.DocumentTaxAggregate
import com.example.util.LineTaxInput
import com.example.util.MoneyMath
import com.example.util.PrintHelper
import com.example.util.TaxMath
import java.math.BigDecimal
import java.util.Locale

private fun todayDate(): String = currentDateTimeString(includeTime = true)

private fun formatTaxRatePct(rate: Double): String {
    val bd = java.math.BigDecimal.valueOf(rate).multiply(java.math.BigDecimal(100)).stripTrailingZeros()
    return if (bd.compareTo(java.math.BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
}

private fun resolveTaxDisplayLabel(
    taxName: String?,
    taxRate: Double?,
    isTaxExempt: Boolean?,
    taxConfigs: List<TaxConfigDto>,
    selectedHeaderTaxId: Int?,
    items: List<InvoiceItemDto> = emptyList()
): String {
    if (isTaxExempt == true) return "الضريبة (معفى 0%)"
    if (!taxName.isNullOrBlank() && taxRate != null) {
        return "$taxName (${formatTaxRatePct(taxRate)}%)"
    }
    if (taxRate != null) {
        return "الضريبة (${formatTaxRatePct(taxRate)}%)"
    }
    val distinctRates = items.mapNotNull { it.taxRate }.distinct()
    if (distinctRates.size > 1) return "الضريبة (نسب متعددة)"
    val headerTc = taxConfigs.firstOrNull { it.id == selectedHeaderTaxId }
        ?: taxConfigs.firstOrNull { it.isDefault && it.isActive }
    return if (headerTc != null) {
        "${headerTc.name} (${formatTaxRatePct(headerTc.rate)}%)"
    } else "الضريبة"
}

private fun previewDocumentTax(
    items: List<InvoiceItemDto>,
    products: List<ProductDto>,
    taxConfigs: List<TaxConfigDto>,
    headerTaxConfigId: Int?,
    partnerIsExempt: Boolean,
    decimals: Int = 2,
    preferItemSnapshot: Boolean = false
): DocumentTaxAggregate {
    val defaultCfg = taxConfigs.firstOrNull { it.isActive && it.isDefault }
        ?: taxConfigs.firstOrNull { it.isActive }
    val headerCfg = headerTaxConfigId?.let { id -> taxConfigs.firstOrNull { it.id == id } } ?: defaultCfg
    val lineInputs = items.map { item ->
        val prod = products.firstOrNull { it.id == item.productId }
        val lineCfg = item.taxConfigId?.let { id -> taxConfigs.firstOrNull { it.id == id } }
        val prodCfg = prod?.taxConfigId?.let { id -> taxConfigs.firstOrNull { it.id == id } }
        val effectiveCfg = lineCfg ?: prodCfg ?: headerCfg
        val isExempt = partnerIsExempt || (item.isTaxExempt == true) || (prod?.isTaxExempt == true && !preferItemSnapshot) ||
            (!preferItemSnapshot && effectiveCfg?.taxType?.equals("EXEMPT", ignoreCase = true) == true)
        val useSnapshot = preferItemSnapshot && (item.taxRate != null || !item.taxRateDecimal.isNullOrBlank())
        val rateBd = when {
            isExempt -> BigDecimal.ZERO
            useSnapshot -> MoneyMath.resolveOptionalDtoDecimal(item.taxRate, item.taxRateDecimal) ?: BigDecimal.ZERO
            effectiveCfg != null -> MoneyMath.resolveDtoDecimal(effectiveCfg.rate, effectiveCfg.rateDecimal)
            item.taxRate != null || !item.taxRateDecimal.isNullOrBlank() -> MoneyMath.resolveOptionalDtoDecimal(item.taxRate, item.taxRateDecimal) ?: BigDecimal("0.15")
            else -> BigDecimal("0.15")
        }
        val taxType = when {
            isExempt -> "EXEMPT"
            useSnapshot && !item.taxType.isNullOrBlank() -> item.taxType
            effectiveCfg != null -> effectiveCfg.taxType
            !item.taxType.isNullOrBlank() -> item.taxType
            else -> "VAT"
        }
        val isInclusive = when {
            useSnapshot && item.isTaxInclusive != null -> item.isTaxInclusive
            effectiveCfg != null -> effectiveCfg.calculationMode == "INCLUSIVE"
            item.isTaxInclusive != null -> item.isTaxInclusive
            else -> false
        }
        val qtyBd = MoneyMath.resolveDtoDecimal(item.quantity, item.quantityDecimal)
        val priceBd = MoneyMath.resolveDtoDecimal(item.price, item.priceDecimal)
        val discBd = MoneyMath.resolveDtoDecimal(item.discount, item.discountDecimal)
        LineTaxInput(
            quantity = qtyBd.toDouble(),
            price = priceBd.toDouble(),
            discount = discBd.toDouble(),
            taxRate = rateBd.toDouble(),
            isInclusive = isInclusive,
            isExempt = isExempt,
            taxType = taxType,
            taxConfigId = effectiveCfg?.id ?: item.taxConfigId,
            taxCode = effectiveCfg?.code ?: item.taxCode.orEmpty(),
            taxName = effectiveCfg?.name ?: "ضريبة",
            quantityBd = qtyBd,
            priceBd = priceBd,
            discountBd = discBd,
            taxRateBd = rateBd
        )
    }
    return TaxMath.aggregateDocumentLines(lineInputs, decimals)
}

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
    var dueDate by remember { mutableStateOf("") }
    var customerId by remember { mutableStateOf(state.customers.firstOrNull()?.id) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    val defaultCurr = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull() }
    val baseCurSuffix = remember(state.currencies) {
        state.currencies.firstOrNull { it.isDefault }?.code?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
    }
    var currencyId by remember { mutableIntStateOf(defaultCurr?.id ?: 1) }
    var exchangeRateStr by remember { mutableStateOf(if (defaultCurr?.isDefault != false) "1" else (defaultCurr.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: defaultCurr.exchangeRate.toString())) }
    var paymentType by remember { mutableStateOf("cash") }
    val activeTaxConfigs = remember(state.taxConfigs) { state.taxConfigs.filter { it.isActive } }
    val defaultTaxConfig = remember(activeTaxConfigs) { activeTaxConfigs.firstOrNull { it.isDefault } ?: activeTaxConfigs.firstOrNull() }
    var taxConfigId by remember { mutableStateOf<Int?>(defaultTaxConfig?.id) }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun prepareNew() {
        editingId = 0; invoiceNo = 0; date = todayDate(); dueDate = ""
        customerId = state.customers.firstOrNull()?.id
        warehouseId = state.warehouses.firstOrNull()?.id ?: 1
        val dc = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
        currencyId = dc?.id ?: 1
        exchangeRateStr = if (dc?.isDefault != false) "1" else (dc.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: dc.exchangeRate.toString())
        paymentType = "cash"
        val defTc = state.taxConfigs.filter { it.isActive }.let { list -> list.firstOrNull { it.isDefault } ?: list.firstOrNull() }
        taxConfigId = defTc?.id
        note = ""
        val firstProd = state.products.firstOrNull()
        val firstUnit = firstProd?.units?.firstOrNull()
        val factorBd = MoneyMath.resolveOptionalDtoDecimal(firstUnit?.factor, firstUnit?.factorDecimal) ?: BigDecimal.ONE
        val priceBd = MoneyMath.resolveOptionalDtoDecimal(firstUnit?.salePrice, firstUnit?.salePriceDecimal) ?: BigDecimal.ZERO
        items = if (firstProd != null) listOf(
            InvoiceItemDto(
                productStockId = firstProd.productStockId, productId = firstProd.id, productName = firstProd.name,
                unitName = firstUnit?.unitName ?: "حبة", factor = factorBd.toDouble(),
                quantity = 1.0, price = priceBd.toDouble(), discount = 0.0,
                factorDecimal = factorBd.stripTrailingZeros().toPlainString(),
                quantityDecimal = "1",
                priceDecimal = priceBd.stripTrailingZeros().toPlainString(),
                discountDecimal = "0"
            )
        ) else emptyList()
    }

    fun populateForm(inv: SalesInvoiceDto) {
        editingId = inv.id; invoiceNo = inv.no; date = inv.date
        dueDate = if (inv.paymentType.equals("credit", ignoreCase = true)) inv.dueDate?.take(10).orEmpty() else ""
        customerId = inv.customerId
        warehouseId = inv.warehouseId; currencyId = inv.currencyId
        exchangeRateStr = inv.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: inv.exchangeRate.toString()
        paymentType = inv.paymentType
        taxConfigId = inv.taxConfigId ?: defaultTaxConfig?.id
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

    val selectedCustomer = state.customers.firstOrNull { it.id == customerId }
    val selectedCurrency = state.currencies.firstOrNull { it.id == currencyId }
    val selectedHeaderTax = state.taxConfigs.firstOrNull { it.id == taxConfigId }
    val activeItems = if (mode == ScreenMode.VIEW) (selected?.items ?: emptyList()) else items
    val computedTotals = remember(activeItems, state.products, state.taxConfigs, taxConfigId, selectedCustomer, selectedCurrency) {
        previewDocumentTax(
            items = activeItems,
            products = state.products,
            taxConfigs = state.taxConfigs,
            headerTaxConfigId = taxConfigId,
            partnerIsExempt = selectedCustomer?.isTaxExempt == true,
            decimals = selectedCurrency?.decimalPlaces ?: 2
        )
    }
    val totalAmount = computedTotals.totalAmount
    val discountTotal = computedTotals.discountTotal
    val taxableAmount = computedTotals.taxableAmount
    val taxAmount = computedTotals.taxAmount
    val netAmount = computedTotals.netAmount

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
                val rateBd = MoneyMath.bdOrNull(exchangeRateStr)?.takeIf { it > BigDecimal.ZERO } ?: BigDecimal.ONE
                vm.saveSalesInvoice(
                    SalesInvoiceDto(
                        id = editingId, no = if (editingId > 0) invoiceNo else 0, date = date,
                        dueDate = if (paymentType.equals("credit", ignoreCase = true)) dueDate.trim().take(10).takeIf { it.isNotEmpty() } else null,
                        paymentType = paymentType,
                        customerId = customerId, warehouseId = warehouseId, currencyId = currencyId,
                        exchangeRate = rateBd.toDouble(),
                        taxConfigId = taxConfigId,
                        isTaxExempt = selectedCustomer?.isTaxExempt,
                        note = note.ifBlank { null }, items = items,
                        exchangeRateDecimal = rateBd.stripTrailingZeros().toPlainString()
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
                    selected.totalAmount, selected.discountTotal, selected.taxAmount, selected.netAmount, selected.note,
                    taxName = selected.taxName, taxRate = selected.taxRate, isTaxExempt = selected.isTaxExempt == true,
                    totalAmountDecimal = selected.totalAmountDecimal, discountTotalDecimal = selected.discountTotalDecimal,
                    taxAmountDecimal = selected.taxAmountDecimal, netAmountDecimal = selected.netAmountDecimal,
                    taxRateDecimal = selected.taxRateDecimal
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
                val viewTaxLabel = resolveTaxDisplayLabel(
                    selected.taxName, selected.taxRate, selected.isTaxExempt,
                    state.taxConfigs, selected.taxConfigId, selected.items
                )
                SectionHeader("تفاصيل فاتورة المبيعات #${selected.no}")
                DetailInfoCard(
                    buildList {
                        add("رقم الفاتورة" to "#${selected.no}")
                        add("التاريخ" to selected.date)
                        if (selected.paymentType.equals("credit", ignoreCase = true)) {
                            val effectiveDue = selected.dueDate?.take(10)?.takeIf { it.isNotBlank() } ?: selected.date.take(10)
                            add("تاريخ الاستحقاق" to effectiveDue)
                        }
                        add("العميل" to selected.customerName)
                        add("طريقة الدفع" to paymentLabel(selected.paymentType))
                        add("النظام الضريبي" to "$viewTaxLabel${if (selected.isTaxInclusive == true) " • شامل" else ""}")
                        add("العملة وسعر الصرف" to "${selected.currencyCode} (×${fmtMoney(selected.exchangeRate)})")
                        add("المقابل بالأساسية" to "${fmtMoney(selected.baseNetAmount)}$baseCurSuffix")
                        add("المدفوع / المتبقي" to "${fmtMoney(selected.paidAmount)} / ${fmtMoney(selected.remainingAmount)}")
                        add("الحالة" to if (selected.status == "posted") "مرحّلة" else "مسودة")
                        add("ملاحظات" to (selected.note ?: "-"))
                    }
                )
                ReadOnlyInvoiceItemsTable(selected.items)
                InvoiceTotalsCard(
                    total = selected.totalAmount,
                    discount = selected.discountTotal,
                    tax = selected.taxAmount,
                    net = selected.netAmount,
                    currencyCode = selected.currencyCode,
                    taxLabel = viewTaxLabel,
                    taxableAmount = selected.taxableAmount.takeIf { it > 0.0 }
                )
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
                    onSelect = {
                        paymentType = it
                        if (!it.equals("credit", ignoreCase = true)) dueDate = ""
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            if (paymentType.equals("credit", ignoreCase = true)) {
                CompactDateTimeField(
                    value = dueDate,
                    onValueChange = { dueDate = it.take(10) },
                    label = "تاريخ الاستحقاق (اختياري - الافتراضي تاريخ الفاتورة)",
                    includeTime = false,
                    allowClear = true,
                    modifier = Modifier.fillMaxWidth().testTag("sales_invoice_due_date_field")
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
                        exchangeRateStr = if (it.isDefault) "1" else (it.exchangeRateDecimal?.takeIf { s -> s.isNotBlank() } ?: it.exchangeRate.toString())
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
            AppDropdown(
                label = "النظام الضريبي للفاتورة",
                selectedText = selectedHeaderTax?.let { "${it.name} (${formatTaxRatePct(it.rate)}%)" } ?: "الضريبة الافتراضية",
                options = activeTaxConfigs,
                optionLabel = { "${it.code} - ${it.name} (${formatTaxRatePct(it.rate)}% • ${if (it.calculationMode == "INCLUSIVE") "شامل" else "غير شامل"})" },
                onSelect = { taxConfigId = it.id },
                modifier = Modifier.fillMaxWidth().testTag("sales_invoice_tax_dropdown")
            )
            if (selectedCustomer?.isTaxExempt == true) {
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "تنبيه ضريبي: العميل المحدد «${selectedCustomer.name}» معفى من الضريبة (${selectedCustomer.taxExemptionReason ?: "إعفاء عميل"}) — سيتم تطبيق 0%.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(8.dp)
                    )
                }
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
                taxConfigs = activeTaxConfigs,
                headerTaxConfig = selectedHeaderTax,
                partnerTaxExempt = selectedCustomer?.isTaxExempt == true,
                onChange = { items = it },
                onNotifyMessage = { vm.notifyMessage(it) }
            )
            CompactTextField(value = note, onValueChange = { note = it }, label = "ملاحظات الفاتورة", minLines = 2)
            InvoiceTotalsCard(
                total = totalAmount,
                discount = discountTotal,
                tax = taxAmount,
                net = netAmount,
                currencyCode = selectedCurrency?.code ?: "SAR",
                taxLabel = resolveTaxDisplayLabel(
                    selectedHeaderTax?.name, selectedHeaderTax?.rate, selectedCustomer?.isTaxExempt == true,
                    state.taxConfigs, taxConfigId, items
                ),
                taxableAmount = taxableAmount.takeIf { it > 0.0 }
            )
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
    var exchangeRateDecimal by remember { mutableStateOf<String?>(null) }
    var paymentType by remember { mutableStateOf("cash") }
    val activeTaxConfigs = remember(state.taxConfigs) { state.taxConfigs.filter { it.isActive } }
    var taxConfigId by remember { mutableStateOf<Int?>(null) }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun loadFromRef(inv: SalesInvoiceDto) {
        refSaleId = inv.id; customerId = inv.customerId ?: (state.customers.firstOrNull()?.id ?: 1)
        currencyId = inv.currencyId; exchangeRate = inv.exchangeRate; exchangeRateDecimal = inv.exchangeRateDecimal
        paymentType = inv.paymentType; taxConfigId = inv.taxConfigId; items = inv.items
    }
    fun prepareNew() {
        editingId = 0; invoiceNo = 0; date = todayDate(); note = ""; taxConfigId = null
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

    val refSale = state.salesInvoices.firstOrNull { it.id == refSaleId }
    val retCustomer = state.customers.firstOrNull { it.id == customerId }
    val retTotals = remember(items, state.products, state.taxConfigs, taxConfigId, retCustomer, refSale) {
        previewDocumentTax(
            items = items,
            products = state.products,
            taxConfigs = state.taxConfigs,
            headerTaxConfigId = taxConfigId ?: refSale?.taxConfigId,
            partnerIsExempt = (refSale?.isTaxExempt == true) || (retCustomer?.isTaxExempt == true),
            preferItemSnapshot = true
        )
    }
    val totalAmount = retTotals.totalAmount
    val discountTotal = retTotals.discountTotal
    val taxableAmount = retTotals.taxableAmount
    val taxAmount = retTotals.taxAmount
    val netAmount = retTotals.netAmount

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
                currencyId = selected.currencyId; exchangeRate = selected.exchangeRate; exchangeRateDecimal = selected.exchangeRateDecimal
                paymentType = selected.paymentType
                taxConfigId = selected.taxConfigId
                note = selected.note ?: ""; items = selected.items
                mode = ScreenMode.EDIT
            }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = if (items.isNotEmpty() && refSaleId > 0) ({
                vm.saveSalesReturn(
                    SalesReturnDto(
                        id = editingId, invoiceNo = if (editingId > 0) invoiceNo else 0, date = date,
                        saleId = refSaleId, customerId = customerId, currencyId = currencyId,
                        exchangeRate = exchangeRate, paymentType = paymentType,
                        taxConfigId = taxConfigId ?: refSale?.taxConfigId,
                        isTaxExempt = refSale?.isTaxExempt ?: retCustomer?.isTaxExempt,
                        note = note.ifBlank { null }, items = items,
                        exchangeRateDecimal = exchangeRateDecimal ?: exchangeRate.toString()
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status != "posted") ({ vm.postSalesReturn(selected.id) }) else null,
            onDelete = if (selected != null && selected.status != "posted") ({ vm.deleteSalesReturn(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildInvoiceHtml(
                    "إشعار دائن - مردود مبيعات", selected.invoiceNo, selected.date, "العميل", selected.customerName,
                    selected.paymentType, selected.status, selected.items, selected.totalAmount, 0.0,
                    selected.taxAmount, selected.netAmount, selected.note,
                    taxName = selected.taxName, taxRate = selected.taxRate, isTaxExempt = selected.isTaxExempt == true,
                    totalAmountDecimal = selected.totalAmountDecimal, discountTotalDecimal = "0",
                    taxAmountDecimal = selected.taxAmountDecimal, netAmountDecimal = selected.netAmountDecimal,
                    taxRateDecimal = selected.taxRateDecimal
                )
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
                    Text("${fmtMoney(sr.netAmount)} ${sr.currencyCode}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    StatusBadge(if (sr.status == "posted") "مرحل" else "مسودة", sr.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("لا توجد مرتجعات مبيعات، اضغط جديد لإضافة مردود.")
            else {
                val srTaxLabel = resolveTaxDisplayLabel(
                    selected.taxName, selected.taxRate, selected.isTaxExempt,
                    state.taxConfigs, selected.taxConfigId, selected.items
                )
                SectionHeader("تفاصيل مردود المبيعات #${selected.invoiceNo}")
                DetailInfoCard(
                    listOf(
                        "رقم المردود" to "#${selected.invoiceNo}",
                        "الفاتورة المرجعية" to "#${selected.referenceInvoiceNo}",
                        "التاريخ" to selected.date,
                        "العميل" to selected.customerName,
                        "التسوية" to paymentLabel(selected.paymentType),
                        "النظام الضريبي" to srTaxLabel,
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                ReadOnlyInvoiceItemsTable(selected.items)
                InvoiceTotalsCard(
                    total = selected.totalAmount,
                    discount = 0.0,
                    tax = selected.taxAmount,
                    net = selected.netAmount,
                    currencyCode = selected.currencyCode,
                    taxLabel = srTaxLabel,
                    taxableAmount = selected.taxableAmount.takeIf { it > 0.0 }
                )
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
            val srHeaderCfg = state.taxConfigs.firstOrNull { it.id == (taxConfigId ?: refSale?.taxConfigId) }
            InvoiceItemsEditor(
                items = items,
                products = state.products,
                warehouseId = refSale?.warehouseId ?: 1,
                batches = state.batches,
                isPurchase = false,
                taxConfigs = activeTaxConfigs,
                headerTaxConfig = srHeaderCfg,
                partnerTaxExempt = (refSale?.isTaxExempt == true) || (retCustomer?.isTaxExempt == true),
                onChange = { items = it },
                onNotifyMessage = { vm.notifyMessage(it) }
            )
            CompactTextField(value = note, onValueChange = { note = it }, label = "سبب الإرجاع / ملاحظات", minLines = 2)
            InvoiceTotalsCard(
                total = totalAmount,
                discount = discountTotal,
                tax = taxAmount,
                net = netAmount,
                currencyCode = refSale?.currencyCode ?: "SAR",
                taxLabel = resolveTaxDisplayLabel(
                    refSale?.taxName, refSale?.taxRate, (refSale?.isTaxExempt == true) || (retCustomer?.isTaxExempt == true),
                    state.taxConfigs, taxConfigId ?: refSale?.taxConfigId, items
                ),
                taxableAmount = taxableAmount.takeIf { it > 0.0 }
            )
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
    var dueDate by remember { mutableStateOf("") }
    var supplierId by remember { mutableIntStateOf(state.suppliers.firstOrNull()?.id ?: 1) }
    var warehouseId by remember { mutableIntStateOf(state.warehouses.firstOrNull()?.id ?: 1) }
    val defaultPurchaseCurr = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull() }
    val baseCurSuffix = remember(state.currencies) {
        state.currencies.firstOrNull { it.isDefault }?.code?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
    }
    var currencyId by remember { mutableIntStateOf(defaultPurchaseCurr?.id ?: 1) }
    var exchangeRateStr by remember { mutableStateOf(if (defaultPurchaseCurr?.isDefault != false) "1" else (defaultPurchaseCurr.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: defaultPurchaseCurr.exchangeRate.toString())) }
    var paymentType by remember { mutableStateOf("cash") }
    val activeTaxConfigs = remember(state.taxConfigs) { state.taxConfigs.filter { it.isActive } }
    val defaultTaxConfig = remember(activeTaxConfigs) { activeTaxConfigs.firstOrNull { it.isDefault } ?: activeTaxConfigs.firstOrNull() }
    var taxConfigId by remember { mutableStateOf<Int?>(defaultTaxConfig?.id) }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun prepareNew() {
        editingId = 0; invoiceNo = 0; date = todayDate(); dueDate = ""
        supplierId = state.suppliers.firstOrNull()?.id ?: 1
        warehouseId = state.warehouses.firstOrNull()?.id ?: 1
        val dc = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
        currencyId = dc?.id ?: 1
        exchangeRateStr = if (dc?.isDefault != false) "1" else (dc.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: dc.exchangeRate.toString())
        paymentType = "cash"
        val defTc = state.taxConfigs.filter { it.isActive }.let { list -> list.firstOrNull { it.isDefault } ?: list.firstOrNull() }
        taxConfigId = defTc?.id
        note = ""
        val firstProd = state.products.firstOrNull()
        val firstUnit = firstProd?.units?.firstOrNull()
        val factorBd = MoneyMath.resolveOptionalDtoDecimal(firstUnit?.factor, firstUnit?.factorDecimal) ?: BigDecimal.ONE
        val priceBd = MoneyMath.resolveOptionalDtoDecimal(firstUnit?.purchasePrice, firstUnit?.purchasePriceDecimal) ?: BigDecimal.ZERO
        items = if (firstProd != null) listOf(
            InvoiceItemDto(
                productId = firstProd.id, productUnitId = firstUnit?.id, productName = firstProd.name,
                unitName = firstUnit?.unitName ?: "حبة", factor = factorBd.toDouble(),
                quantity = 1.0, price = priceBd.toDouble(),
                factorDecimal = factorBd.stripTrailingZeros().toPlainString(),
                quantityDecimal = "1",
                priceDecimal = priceBd.stripTrailingZeros().toPlainString(),
                discountDecimal = "0"
            )
        ) else emptyList()
    }

    fun populateForm(inv: PurchaseInvoiceDto) {
        editingId = inv.id; invoiceNo = inv.invoiceNo; date = inv.date
        dueDate = if (inv.paymentType.equals("credit", ignoreCase = true)) inv.dueDate?.take(10).orEmpty() else ""
        supplierId = inv.supplierId
        warehouseId = inv.warehouseId; currencyId = inv.currencyId
        exchangeRateStr = inv.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: inv.exchangeRate.toString()
        paymentType = inv.paymentType
        taxConfigId = inv.taxConfigId ?: defaultTaxConfig?.id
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

    val selectedSupplier = state.suppliers.firstOrNull { it.id == supplierId }
    val selectedPurCurrency = state.currencies.firstOrNull { it.id == currencyId }
    val selectedPurHeaderTax = state.taxConfigs.firstOrNull { it.id == taxConfigId }
    val activePurItems = if (mode == ScreenMode.VIEW) (selected?.items ?: emptyList()) else items
    val purchaseTotals = remember(activePurItems, state.products, state.taxConfigs, taxConfigId, selectedSupplier, selectedPurCurrency) {
        previewDocumentTax(
            items = activePurItems,
            products = state.products,
            taxConfigs = state.taxConfigs,
            headerTaxConfigId = taxConfigId,
            partnerIsExempt = selectedSupplier?.isTaxExempt == true,
            decimals = selectedPurCurrency?.decimalPlaces ?: 2
        )
    }
    val totalAmount = purchaseTotals.totalAmount
    val discountTotal = purchaseTotals.discountTotal
    val taxableAmount = purchaseTotals.taxableAmount
    val taxAmount = purchaseTotals.taxAmount
    val netAmount = purchaseTotals.netAmount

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
                val rateBd = MoneyMath.bdOrNull(exchangeRateStr)?.takeIf { it > BigDecimal.ZERO } ?: BigDecimal.ONE
                vm.savePurchaseInvoice(
                    PurchaseInvoiceDto(
                        id = editingId,
                        invoiceNo = if (editingId > 0) invoiceNo else 0,
                        date = date,
                        dueDate = if (paymentType.equals("credit", ignoreCase = true)) dueDate.trim().take(10).takeIf { it.isNotEmpty() } else null,
                        supplierId = supplierId,
                        warehouseId = warehouseId,
                        currencyId = currencyId,
                        exchangeRate = rateBd.toDouble(),
                        paymentType = paymentType,
                        taxConfigId = taxConfigId,
                        isTaxExempt = selectedSupplier?.isTaxExempt,
                        note = note.ifBlank { null },
                        items = items,
                        exchangeRateDecimal = rateBd.stripTrailingZeros().toPlainString()
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status != "posted") ({ vm.postPurchaseInvoice(selected.id) }) else null,
            onDelete = if (selected != null && selected.status != "posted") ({ vm.deletePurchaseInvoice(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildInvoiceHtml(
                    "فاتورة مشتريات", selected.invoiceNo, selected.date, "المورد", selected.supplierName,
                    selected.paymentType, selected.status, selected.items, selected.totalAmount, selected.discountTotal,
                    selected.taxAmount, selected.netAmount, selected.note,
                    taxName = selected.taxName, taxRate = selected.taxRate, isTaxExempt = selected.isTaxExempt == true,
                    totalAmountDecimal = selected.totalAmountDecimal, discountTotalDecimal = selected.discountTotalDecimal,
                    taxAmountDecimal = selected.taxAmountDecimal, netAmountDecimal = selected.netAmountDecimal,
                    taxRateDecimal = selected.taxRateDecimal
                )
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
                val purViewTaxLabel = resolveTaxDisplayLabel(
                    selected.taxName, selected.taxRate, selected.isTaxExempt,
                    state.taxConfigs, selected.taxConfigId, selected.items
                )
                SectionHeader("تفاصيل فاتورة المشتريات #${selected.invoiceNo}")
                DetailInfoCard(
                    buildList {
                        add("رقم الفاتورة" to "#${selected.invoiceNo}")
                        add("التاريخ" to selected.date)
                        if (selected.paymentType.equals("credit", ignoreCase = true)) {
                            val effectiveDue = selected.dueDate?.take(10)?.takeIf { it.isNotBlank() } ?: selected.date.take(10)
                            add("تاريخ الاستحقاق" to effectiveDue)
                        }
                        add("المورد" to selected.supplierName)
                        add("طريقة الدفع" to paymentLabel(selected.paymentType))
                        add("النظام الضريبي" to "$purViewTaxLabel${if (selected.isTaxInclusive == true) " • شامل" else ""}")
                        add("العملة وسعر الصرف" to "${selected.currencyCode} (×${fmtMoney(selected.exchangeRate)})")
                        add("المقابل بالأساسية" to "${fmtMoney(selected.baseNetAmount)}$baseCurSuffix")
                        add("المدفوع / المتبقي" to "${fmtMoney(selected.paidAmount)} / ${fmtMoney(selected.remainingAmount)}")
                        add("الحالة" to if (selected.status == "posted") "مرحّلة" else "مسودة")
                        add("ملاحظات" to (selected.note ?: "-"))
                    }
                )
                ReadOnlyInvoiceItemsTable(selected.items)
                InvoiceTotalsCard(
                    total = selected.totalAmount,
                    discount = selected.discountTotal,
                    tax = selected.taxAmount,
                    net = selected.netAmount,
                    currencyCode = selected.currencyCode,
                    taxLabel = purViewTaxLabel,
                    taxableAmount = selected.taxableAmount.takeIf { it > 0.0 }
                )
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
                    onSelect = {
                        paymentType = it
                        if (!it.equals("credit", ignoreCase = true)) dueDate = ""
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            if (paymentType.equals("credit", ignoreCase = true)) {
                CompactDateTimeField(
                    value = dueDate,
                    onValueChange = { dueDate = it.take(10) },
                    label = "تاريخ الاستحقاق (اختياري - الافتراضي تاريخ الفاتورة)",
                    includeTime = false,
                    allowClear = true,
                    modifier = Modifier.fillMaxWidth().testTag("purchase_invoice_due_date_field")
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
                        exchangeRateStr = if (it.isDefault) "1" else (it.exchangeRateDecimal?.takeIf { s -> s.isNotBlank() } ?: it.exchangeRate.toString())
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
            AppDropdown(
                label = "النظام الضريبي للفاتورة",
                selectedText = selectedPurHeaderTax?.let { "${it.name} (${formatTaxRatePct(it.rate)}%)" } ?: "الضريبة الافتراضية",
                options = activeTaxConfigs,
                optionLabel = { "${it.code} - ${it.name} (${formatTaxRatePct(it.rate)}% • ${if (it.calculationMode == "INCLUSIVE") "شامل" else "غير شامل"})" },
                onSelect = { taxConfigId = it.id },
                modifier = Modifier.fillMaxWidth().testTag("purchase_invoice_tax_dropdown")
            )
            if (selectedSupplier?.isTaxExempt == true) {
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "تنبيه ضريبي: المورد المحدد «${selectedSupplier.name}» معفى من الضريبة (${selectedSupplier.taxExemptionReason ?: "إعفاء مورد"}) — سيتم تطبيق 0%.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(8.dp)
                    )
                }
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
                taxConfigs = activeTaxConfigs,
                headerTaxConfig = selectedPurHeaderTax,
                partnerTaxExempt = selectedSupplier?.isTaxExempt == true,
                onChange = { items = it },
                onNotifyMessage = { vm.notifyMessage(it) }
            )
            CompactTextField(value = note, onValueChange = { note = it }, label = "ملاحظات", minLines = 2)
            InvoiceTotalsCard(
                total = totalAmount,
                discount = discountTotal,
                tax = taxAmount,
                net = netAmount,
                currencyCode = selectedPurCurrency?.code ?: "SAR",
                taxLabel = resolveTaxDisplayLabel(
                    selectedPurHeaderTax?.name, selectedPurHeaderTax?.rate, selectedSupplier?.isTaxExempt == true,
                    state.taxConfigs, taxConfigId, items
                ),
                taxableAmount = taxableAmount.takeIf { it > 0.0 }
            )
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
    var exchangeRateDecimal by remember { mutableStateOf<String?>(null) }
    var paymentType by remember { mutableStateOf("cash") }
    val activeTaxConfigs = remember(state.taxConfigs) { state.taxConfigs.filter { it.isActive } }
    var taxConfigId by remember { mutableStateOf<Int?>(null) }
    var note by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<InvoiceItemDto>>(emptyList()) }

    fun loadFromRef(inv: PurchaseInvoiceDto) {
        refPurchaseId = inv.id; supplierId = inv.supplierId
        currencyId = inv.currencyId; exchangeRate = inv.exchangeRate; exchangeRateDecimal = inv.exchangeRateDecimal
        paymentType = inv.paymentType; taxConfigId = inv.taxConfigId; items = inv.items
    }
    fun prepareNew() {
        editingId = 0; invoiceNo = 0; date = todayDate(); note = ""; taxConfigId = null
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

    val refPurchase = state.purchaseInvoices.firstOrNull { it.id == refPurchaseId }
    val retSupplier = state.suppliers.firstOrNull { it.id == supplierId }
    val prTotals = remember(items, state.products, state.taxConfigs, taxConfigId, retSupplier, refPurchase) {
        previewDocumentTax(
            items = items,
            products = state.products,
            taxConfigs = state.taxConfigs,
            headerTaxConfigId = taxConfigId ?: refPurchase?.taxConfigId,
            partnerIsExempt = (refPurchase?.isTaxExempt == true) || (retSupplier?.isTaxExempt == true),
            preferItemSnapshot = true
        )
    }
    val totalAmount = prTotals.totalAmount
    val discountTotal = prTotals.discountTotal
    val taxableAmount = prTotals.taxableAmount
    val taxAmount = prTotals.taxAmount
    val netAmount = prTotals.netAmount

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
                currencyId = selected.currencyId; exchangeRate = selected.exchangeRate; exchangeRateDecimal = selected.exchangeRateDecimal
                paymentType = selected.paymentType
                taxConfigId = selected.taxConfigId
                note = selected.note ?: ""; items = selected.items
                mode = ScreenMode.EDIT
            }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = if (items.isNotEmpty() && refPurchaseId > 0) ({
                vm.savePurchaseReturn(
                    PurchaseReturnDto(
                        id = editingId, invoiceNo = if (editingId > 0) invoiceNo else 0, date = date,
                        purchaseId = refPurchaseId, supplierId = supplierId, currencyId = currencyId,
                        exchangeRate = exchangeRate, paymentType = paymentType,
                        taxConfigId = taxConfigId ?: refPurchase?.taxConfigId,
                        isTaxExempt = refPurchase?.isTaxExempt ?: retSupplier?.isTaxExempt,
                        note = note.ifBlank { null }, items = items,
                        exchangeRateDecimal = exchangeRateDecimal ?: exchangeRate.toString()
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status != "posted") ({ vm.postPurchaseReturn(selected.id) }) else null,
            onDelete = if (selected != null && selected.status != "posted") ({ vm.deletePurchaseReturn(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildInvoiceHtml(
                    "إشعار مدين - مردود مشتريات", selected.invoiceNo, selected.date, "المورد", selected.supplierName,
                    selected.paymentType, selected.status, selected.items, selected.totalAmount, 0.0,
                    selected.taxAmount, selected.netAmount, selected.note,
                    taxName = selected.taxName, taxRate = selected.taxRate, isTaxExempt = selected.isTaxExempt == true,
                    totalAmountDecimal = selected.totalAmountDecimal, discountTotalDecimal = "0",
                    taxAmountDecimal = selected.taxAmountDecimal, netAmountDecimal = selected.netAmountDecimal,
                    taxRateDecimal = selected.taxRateDecimal
                )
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
                    Text("${fmtMoney(pr.netAmount)} ${pr.currencyCode}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    StatusBadge(if (pr.status == "posted") "مرحل" else "مسودة", pr.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("لا توجد مرتجعات مشتريات، اضغط جديد لإضافة مردود.")
            else {
                val prTaxLabel = resolveTaxDisplayLabel(
                    selected.taxName, selected.taxRate, selected.isTaxExempt,
                    state.taxConfigs, selected.taxConfigId, selected.items
                )
                SectionHeader("تفاصيل مردود المشتريات #${selected.invoiceNo}")
                DetailInfoCard(
                    listOf(
                        "رقم المردود" to "#${selected.invoiceNo}",
                        "الفاتورة المرجعية" to "#${selected.referenceInvoiceNo}",
                        "التاريخ" to selected.date,
                        "المورد" to selected.supplierName,
                        "التسوية" to paymentLabel(selected.paymentType),
                        "النظام الضريبي" to prTaxLabel,
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                ReadOnlyInvoiceItemsTable(selected.items)
                InvoiceTotalsCard(
                    total = selected.totalAmount,
                    discount = 0.0,
                    tax = selected.taxAmount,
                    net = selected.netAmount,
                    currencyCode = selected.currencyCode,
                    taxLabel = prTaxLabel,
                    taxableAmount = selected.taxableAmount.takeIf { it > 0.0 }
                )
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
            val prHeaderCfg = state.taxConfigs.firstOrNull { it.id == (taxConfigId ?: refPurchase?.taxConfigId) }
            InvoiceItemsEditor(
                items = items,
                products = state.products,
                warehouseId = refPurchase?.warehouseId ?: 1,
                batches = state.batches,
                isPurchase = true,
                taxConfigs = activeTaxConfigs,
                headerTaxConfig = prHeaderCfg,
                partnerTaxExempt = (refPurchase?.isTaxExempt == true) || (retSupplier?.isTaxExempt == true),
                onChange = { items = it },
                onNotifyMessage = { vm.notifyMessage(it) }
            )
            CompactTextField(value = note, onValueChange = { note = it }, label = "ملاحظات", minLines = 2)
            InvoiceTotalsCard(
                total = totalAmount,
                discount = discountTotal,
                tax = taxAmount,
                net = netAmount,
                currencyCode = refPurchase?.currencyCode ?: "SAR",
                taxLabel = resolveTaxDisplayLabel(
                    refPurchase?.taxName, refPurchase?.taxRate, (refPurchase?.isTaxExempt == true) || (retSupplier?.isTaxExempt == true),
                    state.taxConfigs, taxConfigId ?: refPurchase?.taxConfigId, items
                ),
                taxableAmount = taxableAmount.takeIf { it > 0.0 }
            )
        }
    }
}

@Composable
private fun ReadOnlyInvoiceItemsTable(items: List<InvoiceItemDto>) {
    SectionHeader("الأصناف (${items.size})")
    SubTableContainer(headers = listOf("المنتج" to 1.7f, "الوحدة" to 0.7f, "الكمية" to 0.65f, "السعر" to 0.85f, "الضريبة" to 0.75f, "الصافي" to 0.95f)) {
        items.forEach { it ->
            val taxableBd = MoneyMath.resolveDtoDecimal(it.taxableAmount, it.taxableAmountDecimal)
            val taxBd = MoneyMath.resolveDtoDecimal(it.taxAmount, it.taxAmountDecimal)
            val snapshotNet = taxableBd.add(taxBd)
            val lineNet = if (snapshotNet > BigDecimal.ZERO) snapshotNet.toDouble() else {
                val qtyBd = MoneyMath.resolveDtoDecimal(it.quantity, it.quantityDecimal)
                val priceBd = MoneyMath.resolveDtoDecimal(it.price, it.priceDecimal)
                val discBd = MoneyMath.resolveDtoDecimal(it.discount, it.discountDecimal)
                qtyBd.multiply(priceBd).subtract(discBd).toDouble()
            }
            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it.productName, modifier = Modifier.weight(1.7f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Text(it.unitName, modifier = Modifier.weight(0.7f), style = MaterialTheme.typography.bodySmall)
                    Text(fmtMoney(it.quantity), modifier = Modifier.weight(0.65f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    Text(fmtMoney(it.price), modifier = Modifier.weight(0.85f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    Text(
                        when {
                            it.isTaxExempt == true -> "معفى"
                            it.taxRate != null -> "${formatTaxRatePct(it.taxRate)}%"
                            else -> fmtMoney(it.taxAmount)
                        },
                        modifier = Modifier.weight(0.75f),
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(fmtMoney(lineNet), modifier = Modifier.weight(0.95f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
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
    taxConfigs: List<TaxConfigDto> = emptyList(),
    headerTaxConfig: TaxConfigDto? = null,
    partnerTaxExempt: Boolean = false,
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
                        val newQtyBd = MoneyMath.resolveDtoDecimal(existing.quantity, existing.quantityDecimal).add(BigDecimal.ONE)
                        currentList[existingIdx] = existing.copy(
                            quantity = newQtyBd.toDouble(),
                            quantityDecimal = newQtyBd.stripTrailingZeros().toPlainString(),
                            taxableAmountDecimal = null,
                            taxAmountDecimal = null
                        )
                        "تم زيادة كمية «${matched.name}» إلى ${fmtMoney(newQtyBd.toDouble())}"
                    } else {
                        val u = matched.units.firstOrNull { it.isBaseUnit } ?: matched.units.firstOrNull()
                        val factorBd = MoneyMath.resolveOptionalDtoDecimal(u?.factor, u?.factorDecimal) ?: BigDecimal.ONE
                        val priceBd = if (isPurchase) {
                            MoneyMath.resolveOptionalDtoDecimal(u?.purchasePrice, u?.purchasePriceDecimal) ?: BigDecimal.ZERO
                        } else {
                            MoneyMath.resolveOptionalDtoDecimal(u?.salePrice, u?.salePriceDecimal) ?: BigDecimal.ZERO
                        }
                        currentList.add(
                            InvoiceItemDto(
                                productStockId = matched.productStockId,
                                productId = matched.id,
                                productUnitId = u?.id,
                                productName = matched.name,
                                unitName = u?.unitName ?: "حبة",
                                factor = factorBd.toDouble(),
                                quantity = 1.0,
                                price = priceBd.toDouble(),
                                factorDecimal = factorBd.stripTrailingZeros().toPlainString(),
                                quantityDecimal = "1",
                                priceDecimal = priceBd.stripTrailingZeros().toPlainString(),
                                discountDecimal = "0"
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
                    val factorBd = MoneyMath.resolveOptionalDtoDecimal(u?.factor, u?.factorDecimal) ?: BigDecimal.ONE
                    val priceBd = if (isPurchase) {
                        MoneyMath.resolveOptionalDtoDecimal(u?.purchasePrice, u?.purchasePriceDecimal) ?: BigDecimal.ZERO
                    } else {
                        MoneyMath.resolveOptionalDtoDecimal(u?.salePrice, u?.salePriceDecimal) ?: BigDecimal.ZERO
                    }
                    onChange(
                        items + InvoiceItemDto(
                            productStockId = p.productStockId, productId = p.id, productUnitId = u?.id,
                            productName = p.name, unitName = u?.unitName ?: "حبة", factor = factorBd.toDouble(),
                            quantity = 1.0, price = priceBd.toDouble(),
                            factorDecimal = factorBd.stripTrailingZeros().toPlainString(),
                            quantityDecimal = "1",
                            priceDecimal = priceBd.stripTrailingZeros().toPlainString(),
                            discountDecimal = "0"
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
        val lineCfg = row.taxConfigId?.let { id -> taxConfigs.firstOrNull { it.id == id } }
        val prodCfg = selectedProd?.taxConfigId?.let { id -> taxConfigs.firstOrNull { it.id == id } }
        val effectiveCfg = lineCfg ?: prodCfg ?: headerTaxConfig
        val effectiveExempt = partnerTaxExempt || (row.isTaxExempt == true) || (selectedProd?.isTaxExempt == true) ||
            (effectiveCfg?.taxType?.equals("EXEMPT", ignoreCase = true) == true)
        val rowQtyBd = MoneyMath.resolveDtoDecimal(row.quantity, row.quantityDecimal)
        val rowPriceBd = MoneyMath.resolveDtoDecimal(row.price, row.priceDecimal)
        val rowDiscBd = MoneyMath.resolveDtoDecimal(row.discount, row.discountDecimal)
        val rowRateBd = if (effectiveExempt) BigDecimal.ZERO else when {
            effectiveCfg != null -> MoneyMath.resolveDtoDecimal(effectiveCfg.rate, effectiveCfg.rateDecimal)
            row.taxRate != null || !row.taxRateDecimal.isNullOrBlank() -> MoneyMath.resolveOptionalDtoDecimal(row.taxRate, row.taxRateDecimal) ?: BigDecimal("0.15")
            else -> BigDecimal("0.15")
        }
        val lineCalc = TaxMath.computeLineTax(
            LineTaxInput(
                quantity = rowQtyBd.toDouble(),
                price = rowPriceBd.toDouble(),
                discount = rowDiscBd.toDouble(),
                taxRate = rowRateBd.toDouble(),
                isInclusive = effectiveCfg?.let { it.calculationMode == "INCLUSIVE" } ?: (row.isTaxInclusive == true),
                isExempt = effectiveExempt,
                taxType = if (effectiveExempt) "EXEMPT" else (effectiveCfg?.taxType ?: row.taxType ?: "VAT"),
                quantityBd = rowQtyBd,
                priceBd = rowPriceBd,
                discountBd = rowDiscBd,
                taxRateBd = rowRateBd
            )
        )
        val lineNet = lineCalc.netAmount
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
                            val factorBd = MoneyMath.resolveOptionalDtoDecimal(u?.factor, u?.factorDecimal) ?: BigDecimal.ONE
                            val priceBd = if (isPurchase) {
                                MoneyMath.resolveOptionalDtoDecimal(u?.purchasePrice, u?.purchasePriceDecimal) ?: BigDecimal.ZERO
                            } else {
                                MoneyMath.resolveOptionalDtoDecimal(u?.salePrice, u?.salePriceDecimal) ?: BigDecimal.ZERO
                            }
                            onChange(items.toMutableList().also {
                                it[idx] = row.copy(
                                    productStockId = p.productStockId, productId = p.id, productUnitId = u?.id,
                                    productName = p.name, unitName = u?.unitName ?: "حبة", factor = factorBd.toDouble(),
                                    price = priceBd.toDouble(),
                                    factorDecimal = factorBd.stripTrailingZeros().toPlainString(),
                                    priceDecimal = priceBd.stripTrailingZeros().toPlainString(),
                                    taxableAmountDecimal = null,
                                    taxAmountDecimal = null,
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
                                    val factorBd = MoneyMath.resolveDtoDecimal(u.factor, u.factorDecimal)
                                    val priceBd = if (isPurchase) {
                                        MoneyMath.resolveDtoDecimal(u.purchasePrice, u.purchasePriceDecimal)
                                    } else {
                                        MoneyMath.resolveDtoDecimal(u.salePrice, u.salePriceDecimal)
                                    }
                                    onChange(items.toMutableList().also {
                                        it[idx] = row.copy(
                                            productUnitId = u.id, unitName = u.unitName, factor = factorBd.toDouble(),
                                            price = priceBd.toDouble(),
                                            factorDecimal = factorBd.stripTrailingZeros().toPlainString(),
                                            priceDecimal = priceBd.stripTrailingZeros().toPlainString(),
                                            taxableAmountDecimal = null,
                                            taxAmountDecimal = null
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
                        value = row.quantityDecimal?.takeIf { it.isNotBlank() } ?: row.quantity.toString(),
                        onValueChange = { v ->
                            val clean = v.trim()
                            val bd = MoneyMath.bdOrNull(clean)
                            onChange(items.toMutableList().also {
                                it[idx] = row.copy(
                                    quantity = bd?.toDouble() ?: 0.0,
                                    quantityDecimal = clean,
                                    taxableAmountDecimal = null,
                                    taxAmountDecimal = null
                                )
                            })
                        },
                        label = "الكمية",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                    CompactTextField(
                        value = row.priceDecimal?.takeIf { it.isNotBlank() } ?: row.price.toString(),
                        onValueChange = { v ->
                            val clean = v.trim()
                            val bd = MoneyMath.bdOrNull(clean)
                            onChange(items.toMutableList().also {
                                it[idx] = row.copy(
                                    price = bd?.toDouble() ?: 0.0,
                                    priceDecimal = clean,
                                    taxableAmountDecimal = null,
                                    taxAmountDecimal = null
                                )
                            })
                        },
                        label = "السعر",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                    CompactTextField(
                        value = row.discountDecimal?.takeIf { it.isNotBlank() } ?: row.discount.toString(),
                        onValueChange = { v ->
                            val clean = v.trim()
                            val bd = MoneyMath.bdOrNull(clean)
                            onChange(items.toMutableList().also {
                                it[idx] = row.copy(
                                    discount = bd?.toDouble() ?: 0.0,
                                    discountDecimal = clean,
                                    taxableAmountDecimal = null,
                                    taxAmountDecimal = null
                                )
                            })
                        },
                        label = "الخصم",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                    Column(modifier = Modifier.weight(1f).padding(bottom = 8.dp), horizontalAlignment = Alignment.End) {
                        Text("الصافي (${fmtMoney(lineCalc.taxAmount)} ض)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtMoney(lineNet), fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (taxConfigs.isNotEmpty() && !partnerTaxExempt) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppDropdown(
                            label = "ضريبة الصنف",
                            selectedText = when {
                                row.isTaxExempt == true -> "معفى من الضريبة"
                                lineCfg != null -> "${lineCfg.name} (${formatTaxRatePct(lineCfg.rate)}%)"
                                prodCfg != null -> "حسب المنتج (${formatTaxRatePct(prodCfg.rate)}%)"
                                else -> "حسب الفاتورة"
                            },
                            options = listOf<TaxConfigDto?>(null) + taxConfigs,
                            optionLabel = { tc ->
                                if (tc == null) "حسب المنتج / الفاتورة"
                                else "${tc.code} - ${tc.name} (${formatTaxRatePct(tc.rate)}%)"
                            },
                            onSelect = { tc ->
                                onChange(items.toMutableList().also {
                                    it[idx] = row.copy(
                                        taxConfigId = tc?.id,
                                        taxRate = tc?.rate,
                                        taxRateDecimal = tc?.let { cfg -> cfg.rateDecimal ?: cfg.rate.toString() },
                                        taxType = tc?.taxType,
                                        isTaxInclusive = tc?.let { cfg -> cfg.calculationMode == "INCLUSIVE" },
                                        isTaxExempt = if (tc?.taxType?.equals("EXEMPT", true) == true) true else null,
                                        taxableAmountDecimal = null,
                                        taxAmountDecimal = null
                                    )
                                })
                            },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = row.isTaxExempt == true,
                            onClick = {
                                val nextExempt = !(row.isTaxExempt == true)
                                onChange(items.toMutableList().also {
                                    it[idx] = row.copy(
                                        isTaxExempt = if (nextExempt) true else null,
                                        taxableAmountDecimal = null,
                                        taxAmountDecimal = null
                                    )
                                })
                            },
                            label = { Text("معفى", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.padding(top = 14.dp)
                        )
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
private fun InvoiceTotalsCard(
    total: Double,
    discount: Double,
    tax: Double,
    net: Double,
    currencyCode: String = "SAR",
    taxLabel: String = "الضريبة",
    taxableAmount: Double? = null
) {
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
            if (taxableAmount != null) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("الوعاء الخاضع للضريبة:", style = MaterialTheme.typography.bodySmall)
                    Text("${fmtMoney(taxableAmount)} $currencyCode", fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("$taxLabel:", style = MaterialTheme.typography.bodySmall)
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

