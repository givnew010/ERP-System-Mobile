package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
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
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.MoneyMath
import com.example.util.PrintHelper
import com.example.util.TaxMath
import java.math.BigDecimal
import java.util.Locale

@Composable
fun ReceiptVouchersScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    val canPost = state.currentUser?.hasPermission(AppSection.RECEIPT_VOUCHERS, PermissionAction.POST) ?: true

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    var reversingTarget by remember { mutableStateOf<ReceiptVoucherDto?>(null) }

    val cashAccounts = remember(state.accounts) {
        state.accounts.filter { it.isLeaf && it.isActive && it.type == "ASSET" }
    }

    val filtered = remember(state.receiptVouchers, search, filter) {
        state.receiptVouchers.filter { v ->
            val matchText = search.isBlank() || v.no.toString().contains(search) || v.customerName.contains(search, true)
            val matchFilter = when (filter) {
                "مسودة" -> v.status == "draft"
                "مرحل" -> v.status == "posted"
                "معكوس" -> v.status == "reversed"
                else -> true
            }
            matchText && matchFilter
        }
    }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var voucherNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(currentDateTimeString(includeTime = false)) }
    var customerId by remember { mutableIntStateOf(state.customers.firstOrNull()?.id ?: 0) }
    var cashAccountId by remember { mutableIntStateOf(cashAccounts.firstOrNull { it.code.startsWith("1101") }?.id ?: cashAccounts.firstOrNull()?.id ?: 0) }
    var paymentMethod by remember { mutableStateOf("cash") }
    val defCurr = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull() }
    var currencyId by remember { mutableIntStateOf(defCurr?.id ?: 1) }
    var exchangeRateStr by remember { mutableStateOf("1.0") }
    var amountStr by remember { mutableStateOf("") }
    var isAdvance by remember { mutableStateOf(false) }
    var referenceNo by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var allocations by remember { mutableStateOf<List<VoucherAllocationDto>>(emptyList()) }

    fun prepareNew() {
        editingId = 0; voucherNo = 0; date = currentDateTimeString(includeTime = false)
        customerId = state.customers.firstOrNull()?.id ?: 0
        cashAccountId = cashAccounts.firstOrNull { it.code.startsWith("1101") }?.id ?: cashAccounts.firstOrNull()?.id ?: 0
        paymentMethod = "cash"
        val dc = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
        currencyId = dc?.id ?: 1
        exchangeRateStr = if (dc?.isDefault != false) "1" else (dc.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: dc.exchangeRate.toString())
        amountStr = ""; isAdvance = false; referenceNo = ""; note = ""; allocations = emptyList()
    }

    fun populateForm(v: ReceiptVoucherDto) {
        editingId = v.id; voucherNo = v.no; date = v.date; customerId = v.customerId
        cashAccountId = v.cashAccountId; paymentMethod = v.paymentMethod; currencyId = v.currencyId
        exchangeRateStr = v.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: v.exchangeRate.toString()
        amountStr = v.amountDecimal?.takeIf { it.isNotBlank() } ?: v.amount.toString()
        isAdvance = v.isAdvance; referenceNo = v.referenceNo ?: ""; note = v.note ?: ""
        allocations = v.allocations
    }

    HandleSelectionDirective(
        section = AppSection.RECEIPT_VOUCHERS,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank() || filter != "الكل",
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = ""; filter = "الكل" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    reversingTarget?.let { target ->
        ReversalConfirmDialog(
            title = "عكس سند القبض #${target.no}",
            onDismiss = { reversingTarget = null },
            onConfirm = { d, r ->
                vm.reverseReceiptVoucher(target.id, ReversalRequest(d, r))
                reversingTarget = null
            }
        )
    }

    val openInvoices = remember(state.salesInvoices, customerId) {
        state.salesInvoices.filter { it.status == "posted" && it.customerId == customerId && it.remainingAmount > 0.005 }
    }
    val selCurrency = state.currencies.firstOrNull { it.id == currencyId }
    val allocSumBd = MoneyMath.sumBd(allocations.map { MoneyMath.resolveDtoDecimal(it.allocatedAmount, it.allocatedAmountDecimal) })
    val parsedAmtBd = MoneyMath.bdOrNull(amountStr) ?: allocSumBd
    val parsedRateBd = MoneyMath.bdOrNull(exchangeRateStr)?.takeIf { it > BigDecimal.ZERO } ?: BigDecimal.ONE
    val parsedAmt = parsedAmtBd.toDouble()
    val parsedRate = parsedRateBd.toDouble()
    val basePreview = MoneyMath.toBase(parsedAmtBd, parsedRateBd).toDouble()

    MasterDetailScreen(
        title = "سندات القبض",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; mode = ScreenMode.VIEW },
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
            onSave = if (customerId > 0 && cashAccountId > 0 && parsedAmtBd > BigDecimal.ZERO) ({
                vm.saveReceiptVoucher(
                    ReceiptVoucherDto(
                        id = editingId,
                        no = if (editingId > 0) voucherNo else 0,
                        date = date,
                        customerId = customerId,
                        cashAccountId = cashAccountId,
                        paymentMethod = paymentMethod,
                        currencyId = currencyId,
                        exchangeRate = parsedRate,
                        amount = parsedAmt,
                        isAdvance = isAdvance,
                        referenceNo = referenceNo.trim().ifBlank { null },
                        note = note.trim().ifBlank { null },
                        allocations = allocations.filter { MoneyMath.resolveDtoDecimal(it.allocatedAmount, it.allocatedAmountDecimal) > BigDecimal.ZERO },
                        exchangeRateDecimal = parsedRateBd.stripTrailingZeros().toPlainString(),
                        amountDecimal = parsedAmtBd.stripTrailingZeros().toPlainString()
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status == "draft") ({ vm.postReceiptVoucher(selected.id) }) else null,
            onDelete = if (selected != null && selected.status == "draft") ({ vm.deleteReceiptVoucher(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val html = PrintHelper.buildVoucherHtml(
                    "سند قبض عميل", selected.no, selected.date, "العميل", selected.customerName,
                    selected.cashAccountName, selected.paymentMethod, selected.currencyCode,
                    selected.exchangeRate, selected.amount, selected.baseAmount,
                    selected.status, selected.referenceNo, selected.note, selected.allocations,
                    exchangeRateDecimal = selected.exchangeRateDecimal,
                    amountDecimal = selected.amountDecimal,
                    baseAmountDecimal = selected.baseAmountDecimal
                )
                PrintHelper.printHtml(context, "سند_قبض_${selected.no}", html)
            }) else null
        ),
        itemCard = { v, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("سند قبض #${v.no} - ${v.customerName}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${v.date} • ${v.cashAccountName}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(v.amount)} ${v.currencyCode}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    StatusBadge(voucherStatusAr(v.status), v.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) {
                EmptySelectionHint("اختر سند قبض لعرض التفاصيل أو اضغط جديد.")
            } else {
                SectionHeader("تفاصيل سند القبض #${selected.no}") {
                    if (selected.status == "posted" && canPost) {
                        OutlinedButton(
                            onClick = { reversingTarget = selected },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("عكس السند", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم السند" to "#${selected.no}",
                        "التاريخ" to selected.date,
                        "العميل" to selected.customerName,
                        "الصندوق / البنك" to selected.cashAccountName,
                        "طريقة الدفع" to paymentMethodAr(selected.paymentMethod),
                        "العملة وسعر الصرف" to "${selected.currencyCode} (×${fmtMoney(selected.exchangeRate)})",
                        "المبلغ المستلم" to "${fmtMoney(selected.amount)} ${selected.currencyCode}",
                        "المقابل بالأساسية" to "${fmtMoney(selected.baseAmount)} ر.س",
                        "نوع القبض" to if (selected.isAdvance) "دفعة مقدمة" else "سداد ذمم / فواتير",
                        "الحالة" to voucherStatusAr(selected.status),
                        "المرجع / البيان" to listOfNotNull(selected.referenceNo, selected.note).joinToString(" • ").ifBlank { "-" }
                    )
                )
                if (selected.allocations.isNotEmpty()) {
                    SectionHeader("توزيع السداد على الفواتير (${selected.allocations.size})")
                    SubTableContainer(headers = listOf("الفاتورة" to 1f, "صافي الفاتورة" to 1f, "المخصص" to 1f)) {
                        selected.allocations.forEach { a ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text("#${a.invoiceNo}", modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily)
                                Text(fmtMoney(a.invoiceNetAmount), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily)
                                Text(fmtMoney(a.allocatedAmount), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إنشاء سند قبض جديد" else "تعديل سند القبض #$voucherNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && voucherNo > 0) voucherNo.toString() else state.nextNumbers.receiptVoucher.toString(),
                    onValueChange = {}, readOnly = true, enabled = false, label = "رقم السند", modifier = Modifier.weight(0.8f)
                )
                CompactDateTimeField(date, { date = it }, "تاريخ السند", includeTime = false, modifier = Modifier.weight(1.2f))
            }
            SearchableDropdown(
                label = "العميل *",
                selectedText = state.customers.firstOrNull { it.id == customerId }?.let { "${it.name} (رصيد: ${fmtMoney(it.currentBalance)})" } ?: "اختر العميل",
                options = state.customers,
                optionLabel = { it.name },
                optionSubLabel = { "رقم ${it.no} • رصيد: ${fmtMoney(it.currentBalance)} ر.س" },
                onSelect = { c ->
                    customerId = c.id
                    allocations = emptyList()
                }
            )
            SearchableDropdown(
                label = "حساب الصندوق / البنك المستلم *",
                selectedText = cashAccounts.firstOrNull { it.id == cashAccountId }?.let { "${it.code} - ${it.name}" } ?: "اختر الصندوق/البنك",
                options = cashAccounts,
                optionLabel = { "${it.code} - ${it.name}" },
                optionSubLabel = { "الرصيد: ${fmtMoney(it.balance)} ر.س" },
                onSelect = { cashAccountId = it.id }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppDropdown(
                    label = "طريقة الدفع",
                    selectedText = paymentMethodAr(paymentMethod),
                    options = listOf("cash", "transfer", "check"),
                    optionLabel = { paymentMethodAr(it) },
                    onSelect = { paymentMethod = it },
                    modifier = Modifier.weight(1f)
                )
                AppDropdown(
                    label = "العملة",
                    selectedText = selCurrency?.code ?: "SAR",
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
                    enabled = selCurrency?.isDefault != true,
                    readOnly = selCurrency?.isDefault == true,
                    label = "سعر الصرف",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(0.75f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactTextField(
                    value = amountStr,
                    onValueChange = { amountStr = it },
                    label = "المبلغ المستلم *",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(1f).testTag("receipt_amount_input")
                )
                Column(modifier = Modifier.weight(0.9f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("دفعة مقدمة", style = MaterialTheme.typography.labelSmall)
                    Switch(checked = isAdvance, onCheckedChange = { isAdvance = it })
                }
            }
            Text("المقابل بالعملة الأساسية: ${fmtMoney(basePreview)} ر.س", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily)

            if (openInvoices.isNotEmpty() && !isAdvance) {
                InvoiceAllocationsEditor(
                    title = "الفواتير المستحقة للعميل (${openInvoices.size})",
                    openInvoices = openInvoices.map {
                        AllocCandidate(
                            it.id, it.no, it.date, it.netAmount, it.paidAmount, it.remainingAmount, it.currencyCode,
                            it.netAmountDecimal, it.paidAmountDecimal, it.remainingAmountDecimal
                        )
                    },
                    allocations = allocations,
                    onChange = { updated ->
                        allocations = updated
                        val sumBd = MoneyMath.sumBd(updated.map { MoneyMath.resolveDtoDecimal(it.allocatedAmount, it.allocatedAmountDecimal) })
                        if (sumBd > BigDecimal.ZERO) amountStr = sumBd.stripTrailingZeros().toPlainString()
                    }
                )
            }

            CompactTextField(referenceNo, { referenceNo = it }, "رقم المرجع / الشيك")
            CompactTextField(note, { note = it }, "البيان / الملاحظات", minLines = 2)
        }
    }
}

@Composable
fun PaymentVouchersScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    val canPost = state.currentUser?.hasPermission(AppSection.PAYMENT_VOUCHERS, PermissionAction.POST) ?: true

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    var reversingTarget by remember { mutableStateOf<PaymentVoucherDto?>(null) }

    val cashAccounts = remember(state.accounts) {
        state.accounts.filter { it.isLeaf && it.isActive && it.type == "ASSET" }
    }
    val expenseAccounts = remember(state.accounts) {
        state.accounts.filter { it.isLeaf && it.isActive && it.type == "EXPENSE" }
    }
    val allLeafAccounts = remember(state.accounts) {
        state.accounts.filter { it.isLeaf && it.isActive }
    }

    val filtered = remember(state.paymentVouchers, search, filter) {
        state.paymentVouchers.filter { v ->
            val label = v.supplierName.ifBlank { v.payeeName ?: "" }
            val matchText = search.isBlank() || v.no.toString().contains(search) || label.contains(search, true)
            val matchFilter = when (filter) {
                "مسودة" -> v.status == "draft"
                "مرحل" -> v.status == "posted"
                "معكوس" -> v.status == "reversed"
                else -> true
            }
            matchText && matchFilter
        }
    }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var voucherNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(currentDateTimeString(includeTime = false)) }
    var voucherType by remember { mutableStateOf("SUPPLIER") }
    var supplierId by remember { mutableStateOf(state.suppliers.firstOrNull()?.id) }
    var payeeName by remember { mutableStateOf("") }
    var cashAccountId by remember { mutableIntStateOf(cashAccounts.firstOrNull { it.code.startsWith("1101") }?.id ?: cashAccounts.firstOrNull()?.id ?: 0) }
    var targetAccountId by remember { mutableStateOf(expenseAccounts.firstOrNull()?.id) }
    var expenseId by remember { mutableStateOf<Int?>(null) }
    var paymentMethod by remember { mutableStateOf("cash") }
    val defCurr = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull() }
    var currencyId by remember { mutableIntStateOf(defCurr?.id ?: 1) }
    var exchangeRateStr by remember { mutableStateOf("1.0") }
    var amountStr by remember { mutableStateOf("") }
    var isAdvance by remember { mutableStateOf(false) }
    var referenceNo by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var allocations by remember { mutableStateOf<List<VoucherAllocationDto>>(emptyList()) }

    fun prepareNew() {
        editingId = 0; voucherNo = 0; date = currentDateTimeString(includeTime = false)
        voucherType = "SUPPLIER"; supplierId = state.suppliers.firstOrNull()?.id; payeeName = ""
        cashAccountId = cashAccounts.firstOrNull { it.code.startsWith("1101") }?.id ?: cashAccounts.firstOrNull()?.id ?: 0
        targetAccountId = expenseAccounts.firstOrNull()?.id; expenseId = null; paymentMethod = "cash"
        val dc = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
        currencyId = dc?.id ?: 1
        exchangeRateStr = if (dc?.isDefault != false) "1" else (dc.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: dc.exchangeRate.toString())
        amountStr = ""; isAdvance = false; referenceNo = ""; note = ""; allocations = emptyList()
    }

    fun populateForm(v: PaymentVoucherDto) {
        editingId = v.id; voucherNo = v.no; date = v.date; voucherType = v.voucherType
        supplierId = v.supplierId; payeeName = v.payeeName ?: ""; cashAccountId = v.cashAccountId
        targetAccountId = v.targetAccountId; expenseId = v.expenseId; paymentMethod = v.paymentMethod
        currencyId = v.currencyId
        exchangeRateStr = v.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: v.exchangeRate.toString()
        amountStr = v.amountDecimal?.takeIf { it.isNotBlank() } ?: v.amount.toString()
        isAdvance = v.isAdvance
        referenceNo = v.referenceNo ?: ""; note = v.note ?: ""; allocations = v.allocations
    }

    HandleSelectionDirective(
        section = AppSection.PAYMENT_VOUCHERS,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank() || filter != "الكل",
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = ""; filter = "الكل" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    reversingTarget?.let { target ->
        ReversalConfirmDialog(
            title = "عكس سند الصرف #${target.no}",
            onDismiss = { reversingTarget = null },
            onConfirm = { d, r ->
                vm.reversePaymentVoucher(target.id, ReversalRequest(d, r))
                reversingTarget = null
            }
        )
    }

    val openSupplierInvoices = remember(state.purchaseInvoices, supplierId) {
        state.purchaseInvoices.filter { it.status == "posted" && it.supplierId == supplierId && it.remainingAmount > 0.005 }
    }
    val unpaidPostedExpenses = remember(state.expenses) {
        state.expenses.filter { it.status == "posted" && it.paymentMode == "UNPAID" }
    }
    val selCurrency = state.currencies.firstOrNull { it.id == currencyId }
    val allocSumBd = MoneyMath.sumBd(allocations.map { MoneyMath.resolveDtoDecimal(it.allocatedAmount, it.allocatedAmountDecimal) })
    val parsedAmtBd = MoneyMath.bdOrNull(amountStr) ?: allocSumBd
    val parsedRateBd = MoneyMath.bdOrNull(exchangeRateStr)?.takeIf { it > BigDecimal.ZERO } ?: BigDecimal.ONE
    val parsedAmt = parsedAmtBd.toDouble()
    val parsedRate = parsedRateBd.toDouble()
    val basePreview = MoneyMath.toBase(parsedAmtBd, parsedRateBd).toDouble()

    MasterDetailScreen(
        title = "سندات الصرف",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; mode = ScreenMode.VIEW },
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
            onSave = if (cashAccountId > 0 && parsedAmtBd > BigDecimal.ZERO) ({
                vm.savePaymentVoucher(
                    PaymentVoucherDto(
                        id = editingId,
                        no = if (editingId > 0) voucherNo else 0,
                        date = date,
                        voucherType = voucherType,
                        supplierId = if (voucherType == "SUPPLIER") supplierId else null,
                        payeeName = payeeName.trim().ifBlank { null },
                        cashAccountId = cashAccountId,
                        targetAccountId = if (voucherType != "SUPPLIER") targetAccountId else null,
                        expenseId = if (voucherType == "EXPENSE") expenseId else null,
                        paymentMethod = paymentMethod,
                        currencyId = currencyId,
                        exchangeRate = parsedRate,
                        amount = parsedAmt,
                        isAdvance = isAdvance,
                        referenceNo = referenceNo.trim().ifBlank { null },
                        note = note.trim().ifBlank { null },
                        allocations = if (voucherType == "SUPPLIER") allocations.filter { MoneyMath.resolveDtoDecimal(it.allocatedAmount, it.allocatedAmountDecimal) > BigDecimal.ZERO } else emptyList(),
                        exchangeRateDecimal = parsedRateBd.stripTrailingZeros().toPlainString(),
                        amountDecimal = parsedAmtBd.stripTrailingZeros().toPlainString()
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status == "draft") ({ vm.postPaymentVoucher(selected.id) }) else null,
            onDelete = if (selected != null && selected.status == "draft") ({ vm.deletePaymentVoucher(selected.id) }) else null,
            onPrint = if (selected != null) ({
                val party = selected.supplierName.ifBlank { selected.payeeName ?: selected.targetAccountName }
                val html = PrintHelper.buildVoucherHtml(
                    "سند صرف", selected.no, selected.date, "المستفيد / المورد", party,
                    selected.cashAccountName, selected.paymentMethod, selected.currencyCode,
                    selected.exchangeRate, selected.amount, selected.baseAmount,
                    selected.status, selected.referenceNo, selected.note, selected.allocations,
                    exchangeRateDecimal = selected.exchangeRateDecimal,
                    amountDecimal = selected.amountDecimal,
                    baseAmountDecimal = selected.baseAmountDecimal
                )
                PrintHelper.printHtml(context, "سند_صرف_${selected.no}", html)
            }) else null
        ),
        itemCard = { v, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    val party = v.supplierName.ifBlank { v.payeeName ?: v.targetAccountName }
                    Text("سند صرف #${v.no} - $party", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${v.date} • ${paymentTypeAr(v.voucherType)}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(v.amount)} ${v.currencyCode}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    StatusBadge(voucherStatusAr(v.status), v.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) {
                EmptySelectionHint("اختر سند صرف لعرض تفاصيله أو اضغط جديد.")
            } else {
                SectionHeader("تفاصيل سند الصرف #${selected.no}") {
                    if (selected.status == "posted" && canPost) {
                        OutlinedButton(
                            onClick = { reversingTarget = selected },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("عكس السند", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم السند" to "#${selected.no}",
                        "التاريخ" to selected.date,
                        "النوع" to paymentTypeAr(selected.voucherType),
                        "المورد / المستفيد" to selected.supplierName.ifBlank { selected.payeeName ?: "-" },
                        "الحساب المقابل" to selected.targetAccountName.ifBlank { "ذمم الموردين" },
                        "مصدر الدفع" to selected.cashAccountName,
                        "العملة وسعر الصرف" to "${selected.currencyCode} (×${fmtMoney(selected.exchangeRate)})",
                        "المبلغ" to "${fmtMoney(selected.amount)} ${selected.currencyCode} (${fmtMoney(selected.baseAmount)} ر.س)",
                        "الحالة" to voucherStatusAr(selected.status),
                        "المرجع / البيان" to listOfNotNull(selected.referenceNo, selected.note).joinToString(" • ").ifBlank { "-" }
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إنشاء سند صرف جديد" else "تعديل سند الصرف #$voucherNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && voucherNo > 0) voucherNo.toString() else state.nextNumbers.paymentVoucher.toString(),
                    onValueChange = {}, readOnly = true, enabled = false, label = "رقم السند", modifier = Modifier.weight(0.8f)
                )
                CompactDateTimeField(date, { date = it }, "تاريخ السند", includeTime = false, modifier = Modifier.weight(1.2f))
            }
            AppDropdown(
                label = "نوع سند الصرف",
                selectedText = paymentTypeAr(voucherType),
                options = listOf("SUPPLIER", "EXPENSE", "OTHER"),
                optionLabel = { paymentTypeAr(it) },
                onSelect = {
                    voucherType = it
                    expenseId = null
                    allocations = emptyList()
                    if (it == "EXPENSE") targetAccountId = expenseAccounts.firstOrNull()?.id
                }
            )

            when (voucherType) {
                "SUPPLIER" -> {
                    SearchableDropdown(
                        label = "المورد *",
                        selectedText = state.suppliers.firstOrNull { it.id == supplierId }?.let { "${it.name} (مستحق: ${fmtMoney(it.currentBalance)})" } ?: "اختر المورد",
                        options = state.suppliers,
                        optionLabel = { it.name },
                        optionSubLabel = { "رقم ${it.no} • مستحق: ${fmtMoney(it.currentBalance)} ر.س" },
                        onSelect = { s ->
                            supplierId = s.id
                            allocations = emptyList()
                        }
                    )
                }
                "EXPENSE" -> {
                    if (unpaidPostedExpenses.isNotEmpty()) {
                        AppDropdown(
                            label = "سداد مصروف مستحق مسجل مسبقاً (اختياري)",
                            selectedText = unpaidPostedExpenses.firstOrNull { it.id == expenseId }?.let { "مصروف #${it.no} (${fmtMoney(it.netAmount)})" } ?: "صرف مصروف مباشر",
                            options = listOf<Int?>(null) + unpaidPostedExpenses.map { it.id },
                            optionLabel = { eid ->
                                if (eid == null) "صرف مصروف مباشر لحساب مصروف"
                                else unpaidPostedExpenses.firstOrNull { it.id == eid }?.let { "#${it.no} • ${it.expenseAccountName} • ${fmtMoney(it.netAmount)} ${it.currencyCode}" } ?: ""
                            },
                            onSelect = { eid ->
                                expenseId = eid
                                unpaidPostedExpenses.firstOrNull { it.id == eid }?.let { exp ->
                                    targetAccountId = exp.expenseAccountId
                                    amountStr = exp.netAmountDecimal?.takeIf { it.isNotBlank() } ?: exp.netAmount.toString()
                                    currencyId = exp.currencyId
                                    exchangeRateStr = exp.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: exp.exchangeRate.toString()
                                    payeeName = exp.payeeName ?: ""
                                }
                            }
                        )
                    }
                    if (expenseId == null) {
                        SearchableDropdown(
                            label = "حساب المصروف *",
                            selectedText = expenseAccounts.firstOrNull { it.id == targetAccountId }?.let { "${it.code} - ${it.name}" } ?: "اختر حساب المصروف",
                            options = expenseAccounts,
                            optionLabel = { "${it.code} - ${it.name}" },
                            onSelect = { targetAccountId = it.id }
                        )
                    }
                    CompactTextField(payeeName, { payeeName = it }, "اسم المستفيد")
                }
                else -> {
                    SearchableDropdown(
                        label = "الحساب المقابل *",
                        selectedText = allLeafAccounts.firstOrNull { it.id == targetAccountId }?.let { "${it.code} - ${it.name}" } ?: "اختر الحساب",
                        options = allLeafAccounts,
                        optionLabel = { "${it.code} - ${it.name}" },
                        onSelect = { targetAccountId = it.id }
                    )
                    CompactTextField(payeeName, { payeeName = it }, "اسم المستفيد")
                }
            }

            SearchableDropdown(
                label = "حساب الصندوق / البنك الدافع *",
                selectedText = cashAccounts.firstOrNull { it.id == cashAccountId }?.let { "${it.code} - ${it.name}" } ?: "اختر الصندوق/البنك",
                options = cashAccounts,
                optionLabel = { "${it.code} - ${it.name}" },
                optionSubLabel = { "الرصيد: ${fmtMoney(it.balance)} ر.س" },
                onSelect = { cashAccountId = it.id }
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppDropdown(
                    label = "طريقة الدفع",
                    selectedText = paymentMethodAr(paymentMethod),
                    options = listOf("cash", "transfer", "check"),
                    optionLabel = { paymentMethodAr(it) },
                    onSelect = { paymentMethod = it },
                    modifier = Modifier.weight(1f)
                )
                AppDropdown(
                    label = "العملة",
                    selectedText = selCurrency?.code ?: "SAR",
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
                    enabled = selCurrency?.isDefault != true,
                    readOnly = selCurrency?.isDefault == true,
                    label = "سعر الصرف",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(0.75f)
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactTextField(
                    value = amountStr,
                    onValueChange = { amountStr = it },
                    label = "المبلغ *",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(1f)
                )
                if (voucherType == "SUPPLIER") {
                    Column(modifier = Modifier.weight(0.9f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("دفعة مقدمة", style = MaterialTheme.typography.labelSmall)
                        Switch(checked = isAdvance, onCheckedChange = { isAdvance = it })
                    }
                }
            }
            Text("المقابل بالعملة الأساسية: ${fmtMoney(basePreview)} ر.س", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily)

            if (voucherType == "SUPPLIER" && openSupplierInvoices.isNotEmpty() && !isAdvance) {
                InvoiceAllocationsEditor(
                    title = "فواتير المورد المستحقة (${openSupplierInvoices.size})",
                    openInvoices = openSupplierInvoices.map {
                        AllocCandidate(
                            it.id, it.invoiceNo, it.date, it.netAmount, it.paidAmount, it.remainingAmount, it.currencyCode,
                            it.netAmountDecimal, it.paidAmountDecimal, it.remainingAmountDecimal
                        )
                    },
                    allocations = allocations,
                    onChange = { updated ->
                        allocations = updated
                        val sumBd = MoneyMath.sumBd(updated.map { MoneyMath.resolveDtoDecimal(it.allocatedAmount, it.allocatedAmountDecimal) })
                        if (sumBd > BigDecimal.ZERO) amountStr = sumBd.stripTrailingZeros().toPlainString()
                    }
                )
            }

            CompactTextField(referenceNo, { referenceNo = it }, "رقم المرجع / الشيك")
            CompactTextField(note, { note = it }, "البيان / الملاحظات", minLines = 2)
        }
    }
}

@Composable
fun ExpensesScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    val canPost = state.currentUser?.hasPermission(AppSection.EXPENSES, PermissionAction.POST) ?: true

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    var reversingTarget by remember { mutableStateOf<ExpenseDto?>(null) }

    val expenseAccounts = remember(state.accounts) {
        state.accounts.filter { it.isLeaf && it.isActive && it.type == "EXPENSE" }
    }
    val cashAccounts = remember(state.accounts) {
        state.accounts.filter { it.isLeaf && it.isActive && it.type == "ASSET" }
    }

    val filtered = remember(state.expenses, search, filter) {
        state.expenses.filter { e ->
            val matchText = search.isBlank() || e.no.toString().contains(search) || e.expenseAccountName.contains(search, true) || (e.payeeName ?: "").contains(search, true)
            val matchFilter = when (filter) {
                "مسودة" -> e.status == "draft"
                "مرحل" -> e.status == "posted"
                "معكوس" -> e.status == "reversed"
                else -> true
            }
            matchText && matchFilter
        }
    }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var expenseNo by remember { mutableIntStateOf(0) }
    var date by remember { mutableStateOf(currentDateTimeString(includeTime = false)) }
    var expenseAccountId by remember { mutableIntStateOf(expenseAccounts.firstOrNull()?.id ?: 0) }
    var payeeName by remember { mutableStateOf("") }
    var paymentMode by remember { mutableStateOf("PAID") }
    var cashAccountId by remember { mutableStateOf(cashAccounts.firstOrNull { it.code.startsWith("1101") }?.id ?: cashAccounts.firstOrNull()?.id) }
    val defCurr = remember(state.currencies) { state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull() }
    var currencyId by remember { mutableIntStateOf(defCurr?.id ?: 1) }
    var exchangeRateStr by remember { mutableStateOf("1.0") }
    var amountStr by remember { mutableStateOf("") }
    var taxStr by remember { mutableStateOf("0.0") }
    val activeTaxConfigs = remember(state.taxConfigs) { state.taxConfigs.filter { it.isActive } }
    val defaultTaxCfg = remember(activeTaxConfigs) { activeTaxConfigs.firstOrNull { it.isDefault } ?: activeTaxConfigs.firstOrNull() }
    var selectedTaxConfigId by remember { mutableStateOf<Int?>(defaultTaxCfg?.id) }
    var isTaxInclusive by remember { mutableStateOf(defaultTaxCfg?.calculationMode == "INCLUSIVE") }
    var referenceNo by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }

    fun prepareNew() {
        editingId = 0; expenseNo = 0; date = currentDateTimeString(includeTime = false)
        expenseAccountId = expenseAccounts.firstOrNull()?.id ?: 0; payeeName = ""; paymentMode = "PAID"
        cashAccountId = cashAccounts.firstOrNull { it.code.startsWith("1101") }?.id ?: cashAccounts.firstOrNull()?.id
        val dc = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
        currencyId = dc?.id ?: 1
        exchangeRateStr = if (dc?.isDefault != false) "1" else (dc.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: dc.exchangeRate.toString())
        val defTc = state.taxConfigs.filter { it.isActive }.let { list -> list.firstOrNull { it.isDefault } ?: list.firstOrNull() }
        selectedTaxConfigId = defTc?.id
        isTaxInclusive = defTc?.calculationMode == "INCLUSIVE"
        amountStr = ""; taxStr = "0"; referenceNo = ""; note = ""
    }

    fun populateForm(e: ExpenseDto) {
        editingId = e.id; expenseNo = e.no; date = e.date; expenseAccountId = e.expenseAccountId
        payeeName = e.payeeName ?: ""; paymentMode = e.paymentMode; cashAccountId = e.cashAccountId
        currencyId = e.currencyId
        exchangeRateStr = e.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: e.exchangeRate.toString()
        selectedTaxConfigId = e.taxConfigId
        isTaxInclusive = e.isTaxInclusive == true
        amountStr = e.amountDecimal?.takeIf { it.isNotBlank() } ?: e.amount.toString()
        taxStr = e.taxAmountDecimal?.takeIf { it.isNotBlank() } ?: e.taxAmount.toString()
        referenceNo = e.referenceNo ?: ""; note = e.note ?: ""
    }

    HandleSelectionDirective(
        section = AppSection.EXPENSES,
        directive = state.selectionDirective,
        filteredItems = filtered,
        itemId = { it.id },
        selectedIdx = selectedIdx,
        hasActiveFilter = search.isNotBlank() || filter != "الكل",
        onUpdateSelectedIdx = { selectedIdx = it },
        onResetFilters = { search = ""; filter = "الكل" },
        onConsume = { vm.consumeSelectionDirective() }
    )

    reversingTarget?.let { target ->
        ReversalConfirmDialog(
            title = "عكس المصروف #${target.no}",
            onDismiss = { reversingTarget = null },
            onConfirm = { d, r ->
                vm.reverseExpense(target.id, ReversalRequest(d, r))
                reversingTarget = null
            }
        )
    }

    val selCurrency = state.currencies.firstOrNull { it.id == currencyId }
    val selTaxCfg = state.taxConfigs.firstOrNull { it.id == selectedTaxConfigId }
    val amtBd = MoneyMath.bdOrNull(amountStr) ?: BigDecimal.ZERO
    val manualTaxBd = MoneyMath.bdOrNull(taxStr) ?: BigDecimal.ZERO
    val (taxableAmtBd, taxBd, netBd) = if (selTaxCfg != null) {
        TaxMath.computeAmountTaxBd(
            amount = amtBd,
            taxRate = MoneyMath.resolveDtoDecimal(selTaxCfg.rate, selTaxCfg.rateDecimal),
            isInclusive = isTaxInclusive,
            isExempt = selTaxCfg.taxType.equals("EXEMPT", ignoreCase = true),
            taxType = selTaxCfg.taxType,
            decimals = selCurrency?.decimalPlaces ?: 2
        )
    } else {
        Triple(amtBd, manualTaxBd, amtBd.add(manualTaxBd))
    }
    val rateBd = MoneyMath.bdOrNull(exchangeRateStr)?.takeIf { it > BigDecimal.ZERO } ?: BigDecimal.ONE
    val amt = amtBd.toDouble()
    val taxableAmt = taxableAmtBd.toDouble()
    val tax = taxBd.toDouble()
    val net = netBd.toDouble()
    val rate = rateBd.toDouble()
    val baseNet = MoneyMath.toBase(netBd, rateBd).toDouble()

    MasterDetailScreen(
        title = "المصاريف والتكاليف",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { idx -> selectedIdx = idx; mode = ScreenMode.VIEW },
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
            onSave = if (expenseAccountId > 0 && amtBd > BigDecimal.ZERO && (paymentMode == "UNPAID" || cashAccountId != null)) ({
                vm.saveExpense(
                    ExpenseDto(
                        id = editingId,
                        no = if (editingId > 0) expenseNo else 0,
                        date = date,
                        expenseAccountId = expenseAccountId,
                        payeeName = payeeName.trim().ifBlank { null },
                        paymentMode = paymentMode,
                        cashAccountId = if (paymentMode == "PAID") cashAccountId else null,
                        currencyId = currencyId,
                        exchangeRate = rate,
                        amount = amt,
                        taxAmount = tax,
                        taxableAmount = taxableAmt,
                        netAmount = net,
                        taxConfigId = selTaxCfg?.id,
                        taxCode = selTaxCfg?.code,
                        taxName = selTaxCfg?.name,
                        taxRate = selTaxCfg?.rate,
                        taxType = selTaxCfg?.taxType,
                        taxCalculationMode = if (selTaxCfg != null) (if (isTaxInclusive) "INCLUSIVE" else "EXCLUSIVE") else null,
                        isTaxInclusive = if (selTaxCfg != null) isTaxInclusive else null,
                        isTaxExempt = selTaxCfg?.taxType?.equals("EXEMPT", ignoreCase = true),
                        referenceNo = referenceNo.trim().ifBlank { null },
                        note = note.trim().ifBlank { null },
                        exchangeRateDecimal = rateBd.stripTrailingZeros().toPlainString(),
                        amountDecimal = amtBd.stripTrailingZeros().toPlainString(),
                        taxAmountDecimal = taxBd.stripTrailingZeros().toPlainString(),
                        netAmountDecimal = netBd.stripTrailingZeros().toPlainString(),
                        taxRateDecimal = selTaxCfg?.let { it.rateDecimal ?: it.rate.toString() },
                        taxableAmountDecimal = taxableAmtBd.stripTrailingZeros().toPlainString()
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status == "draft") ({ vm.postExpense(selected.id) }) else null,
            onDelete = if (selected != null && selected.status == "draft") ({ vm.deleteExpense(selected.id) }) else null,
            onPrint = if (selected != null) ({
                PrintHelper.printHtml(context, "مصروف_${selected.no}", PrintHelper.buildExpenseHtml(selected))
            }) else null
        ),
        itemCard = { e, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("مصروف #${e.no} - ${e.expenseAccountName}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${e.date} • ${if (e.paymentMode == "UNPAID") "آجل" else e.cashAccountName}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(e.netAmount)} ${e.currencyCode}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    StatusBadge(voucherStatusAr(e.status), e.status == "posted")
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر مصروفاً لعرض التفاصيل أو اضغط جديد.")
            else {
                SectionHeader("تفاصيل المصروف #${selected.no}") {
                    if (selected.status == "posted" && canPost) {
                        OutlinedButton(onClick = { reversingTarget = selected }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("عكس المصروف", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                val viewTaxLabel = when {
                    selected.isTaxExempt == true -> "معفى من الضريبة"
                    !selected.taxName.isNullOrBlank() && selected.taxRate != null -> {
                        val pct = String.format(Locale.US, "%.2f", selected.taxRate * 100.0).trimEnd('0').trimEnd('.')
                        "${selected.taxName} ($pct%)"
                    }
                    else -> "الضريبة"
                }
                val viewPreTax = if (selected.taxableAmount > 0.0) selected.taxableAmount else selected.amount
                DetailInfoCard(
                    listOf(
                        "رقم المصروف" to "#${selected.no}",
                        "التاريخ" to selected.date,
                        "حساب المصروف" to selected.expenseAccountName,
                        "طريقة الإثبات" to if (selected.paymentMode == "UNPAID") "آجل (مصروفات مستحقة 2102)" else "مدفوع مباشرة",
                        "حساب الدفع" to selected.cashAccountName.ifBlank { "-" },
                        "المستفيد" to (selected.payeeName ?: "-"),
                        "النظام الضريبي" to "$viewTaxLabel${if (selected.isTaxInclusive == true) " • شامل الضريبة" else ""}",
                        "المبلغ والضريبة" to "${fmtMoney(viewPreTax)} + ${fmtMoney(selected.taxAmount)} = ${fmtMoney(selected.netAmount)} ${selected.currencyCode}",
                        "المقابل بالأساسية" to "${fmtMoney(selected.baseNetAmount)} ر.س (صرف ${fmtMoney(selected.exchangeRate)})",
                        "الحالة" to voucherStatusAr(selected.status),
                        "المرجع / البيان" to listOfNotNull(selected.referenceNo, selected.note).joinToString(" • ").ifBlank { "-" }
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "تسجيل مصروف جديد" else "تعديل المصروف #$expenseNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && expenseNo > 0) expenseNo.toString() else state.nextNumbers.expense.toString(),
                    onValueChange = {}, readOnly = true, enabled = false, label = "رقم المصروف", modifier = Modifier.weight(0.8f)
                )
                CompactDateTimeField(date, { date = it }, "التاريخ", includeTime = false, modifier = Modifier.weight(1.2f))
            }
            SearchableDropdown(
                label = "حساب المصروف *",
                selectedText = expenseAccounts.firstOrNull { it.id == expenseAccountId }?.let { "${it.code} - ${it.name}" } ?: "اختر حساب المصروف",
                options = expenseAccounts,
                optionLabel = { "${it.code} - ${it.name}" },
                onSelect = { expenseAccountId = it.id }
            )
            AppDropdown(
                label = "طريقة الإثبات",
                selectedText = if (paymentMode == "UNPAID") "مصروف آجل (مستحق الدفع لاحقاً)" else "مدفوع مباشرة من صندوق/بنك",
                options = listOf("PAID", "UNPAID"),
                optionLabel = { if (it == "UNPAID") "مصروف آجل (مستحق الدفع)" else "مدفوع مباشرة" },
                onSelect = { paymentMode = it }
            )
            if (paymentMode == "PAID") {
                SearchableDropdown(
                    label = "حساب الصندوق / البنك الدافع *",
                    selectedText = cashAccounts.firstOrNull { it.id == cashAccountId }?.let { "${it.code} - ${it.name}" } ?: "اختر الصندوق/البنك",
                    options = cashAccounts,
                    optionLabel = { "${it.code} - ${it.name}" },
                    onSelect = { cashAccountId = it.id }
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppDropdown(
                    label = "العملة",
                    selectedText = selCurrency?.code ?: "SAR",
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
                    enabled = selCurrency?.isDefault != true,
                    readOnly = selCurrency?.isDefault == true,
                    label = "سعر الصرف",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(0.75f)
                )
            }
            AppDropdown(
                label = "النظام الضريبي للمصروف",
                selectedText = selTaxCfg?.let {
                    val pct = String.format(Locale.US, "%.2f", it.rate * 100.0).trimEnd('0').trimEnd('.')
                    "${it.name} ($pct%)"
                } ?: "إدخال يدوي للضريبة",
                options = listOf<TaxConfigDto?>(null) + activeTaxConfigs,
                optionLabel = { tc ->
                    if (tc == null) "إدخال يدوي للضريبة"
                    else {
                        val pct = String.format(Locale.US, "%.2f", tc.rate * 100.0).trimEnd('0').trimEnd('.')
                        "${tc.code} - ${tc.name} ($pct%)"
                    }
                },
                onSelect = { tc ->
                    selectedTaxConfigId = tc?.id
                    if (tc != null) {
                        isTaxInclusive = tc.calculationMode == "INCLUSIVE"
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("expense_tax_config_dropdown")
            )
            if (selTaxCfg != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("المبلغ المدخل شامل الضريبة", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = isTaxInclusive,
                        onCheckedChange = { isTaxInclusive = it },
                        modifier = Modifier.testTag("expense_tax_inclusive_switch")
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                CompactTextField(
                    value = amountStr,
                    onValueChange = { amountStr = it },
                    label = if (selTaxCfg != null && isTaxInclusive) "المبلغ الإجمالي (شامل الضريبة) *" else "المبلغ قبل الضريبة *",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(1f)
                )
                if (selTaxCfg == null) {
                    CompactTextField(
                        value = taxStr,
                        onValueChange = { taxStr = it },
                        label = "مبلغ الضريبة اليدوي",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(0.9f)
                    )
                } else {
                    CompactTextField(
                        value = fmtMoney(tax),
                        onValueChange = {},
                        readOnly = true,
                        enabled = false,
                        label = "الضريبة المحسوبة",
                        modifier = Modifier.weight(0.9f)
                    )
                }
            }
            DetailInfoCard(
                listOf(
                    "الوعاء الخاضع للضريبة" to "${fmtMoney(taxableAmt)} ${selCurrency?.code ?: "SAR"}",
                    "الضريبة" to "${fmtMoney(tax)} ${selCurrency?.code ?: "SAR"}",
                    "الصافي بالعملة" to "${fmtMoney(net)} ${selCurrency?.code ?: "SAR"}",
                    "المقابل بالأساسية" to "${fmtMoney(baseNet)} ر.س"
                )
            )
            CompactTextField(payeeName, { payeeName = it }, "المستفيد / المورد")
            CompactTextField(referenceNo, { referenceNo = it }, "رقم الفاتورة / المرجع")
            CompactTextField(note, { note = it }, "البيان / الملاحظات", minLines = 2)
        }
    }
}

private data class AllocCandidate(
    val id: Int,
    val no: Int,
    val date: String,
    val netAmount: Double,
    val paidAmount: Double,
    val remainingAmount: Double,
    val currencyCode: String,
    val netAmountDecimal: String? = null,
    val paidAmountDecimal: String? = null,
    val remainingAmountDecimal: String? = null
)

@Composable
private fun InvoiceAllocationsEditor(
    title: String,
    openInvoices: List<AllocCandidate>,
    allocations: List<VoucherAllocationDto>,
    onChange: (List<VoucherAllocationDto>) -> Unit
) {
    SectionHeader(title)
    openInvoices.forEach { inv ->
        val existing = allocations.firstOrNull { it.invoiceId == inv.id }
        val remBd = MoneyMath.resolveDtoDecimal(inv.remainingAmount, inv.remainingAmountDecimal)
        val existingAmtBd = existing?.let { MoneyMath.resolveDtoDecimal(it.allocatedAmount, it.allocatedAmountDecimal) } ?: BigDecimal.ZERO
        val fieldValue = when {
            existing == null -> ""
            !existing.allocatedAmountDecimal.isNullOrBlank() -> existing.allocatedAmountDecimal
            existingAmtBd > BigDecimal.ZERO -> existingAmtBd.stripTrailingZeros().toPlainString()
            else -> ""
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1.2f)) {
                    Text("فاتورة #${inv.no}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    Text("متبقي: ${fmtMoney(inv.remainingAmount)} ${inv.currencyCode}", style = MaterialTheme.typography.labelSmall)
                }
                CompactTextField(
                    value = fieldValue,
                    onValueChange = { v ->
                        val clean = v.trim()
                        val rawBd = MoneyMath.bdOrNull(clean) ?: BigDecimal.ZERO
                        val amtBd = rawBd.coerceAtMost(remBd).max(BigDecimal.ZERO)
                        val clampedStr = if (amtBd < rawBd) remBd.stripTrailingZeros().toPlainString() else clean
                        val others = allocations.filterNot { it.invoiceId == inv.id }
                        onChange(
                            if (amtBd > BigDecimal.ZERO) others + VoucherAllocationDto(
                                invoiceId = inv.id,
                                invoiceNo = inv.no,
                                invoiceDate = inv.date,
                                invoiceNetAmount = inv.netAmount,
                                invoicePaidAmount = inv.paidAmount,
                                invoiceRemainingAmount = inv.remainingAmount,
                                allocatedAmount = amtBd.toDouble(),
                                invoiceNetAmountDecimal = inv.netAmountDecimal ?: inv.netAmount.toString(),
                                invoicePaidAmountDecimal = inv.paidAmountDecimal ?: inv.paidAmount.toString(),
                                invoiceRemainingAmountDecimal = inv.remainingAmountDecimal ?: remBd.stripTrailingZeros().toPlainString(),
                                allocatedAmountDecimal = clampedStr
                            ) else others
                        )
                    },
                    label = "المبلغ المخصص",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        val others = allocations.filterNot { it.invoiceId == inv.id }
                        onChange(
                            others + VoucherAllocationDto(
                                invoiceId = inv.id,
                                invoiceNo = inv.no,
                                invoiceDate = inv.date,
                                invoiceNetAmount = inv.netAmount,
                                invoicePaidAmount = inv.paidAmount,
                                invoiceRemainingAmount = inv.remainingAmount,
                                allocatedAmount = remBd.toDouble(),
                                invoiceNetAmountDecimal = inv.netAmountDecimal ?: inv.netAmount.toString(),
                                invoicePaidAmountDecimal = inv.paidAmountDecimal ?: inv.paidAmount.toString(),
                                invoiceRemainingAmountDecimal = inv.remainingAmountDecimal ?: remBd.stripTrailingZeros().toPlainString(),
                                allocatedAmountDecimal = inv.remainingAmountDecimal?.takeIf { it.isNotBlank() } ?: remBd.stripTrailingZeros().toPlainString()
                            )
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("كامل") }
            }
        }
    }
}

private fun voucherStatusAr(status: String): String = when (status) {
    "posted" -> "مرحّل"
    "reversed" -> "معكوس"
    else -> "مسودة"
}

private fun paymentMethodAr(method: String): String = when (method) {
    "cash" -> "نقداً"
    "transfer" -> "تحويل بنكي"
    "check" -> "شيك"
    else -> method
}

private fun paymentTypeAr(type: String): String = when (type) {
    "SUPPLIER" -> "سداد مورد"
    "EXPENSE" -> "سداد مصروف"
    "OTHER" -> "صرف آخر"
    else -> type
}
