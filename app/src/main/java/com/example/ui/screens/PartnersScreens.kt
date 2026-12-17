package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.network.CustomerDto
import com.example.data.network.SupplierDto
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.components.*
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.CsvHelper
import com.example.util.MoneyMath
import com.example.util.PrintHelper
import java.math.BigDecimal

@Composable
fun CustomersScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

    val filtered = remember(state.customers, search, filter) {
        state.customers.filter { c ->
            val matchText = search.isBlank() || c.name.contains(search, true) || (c.phone ?: "").contains(search) || c.no.toString().contains(search)
            val matchFilter = when (filter) {
                "نشط" -> c.isActive
                "موقوف" -> !c.isActive
                else -> true
            }
            matchText && matchFilter
        }
    }

    val selectedCustomer = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var taxNumber by remember { mutableStateOf("") }
    var openingBalance by remember { mutableStateOf("0") }
    var balanceType by remember { mutableStateOf("debit") }
    var isActive by remember { mutableStateOf(true) }
    var currentBalance by remember { mutableDoubleStateOf(0.0) }
    var currentBalanceDecimal by remember { mutableStateOf("0") }
    var isTaxExempt by remember { mutableStateOf(false) }
    var taxExemptionReason by remember { mutableStateOf("") }

    fun populateForm(c: CustomerDto?) {
        editingId = c?.id ?: 0
        no = c?.no?.toString() ?: ""
        name = c?.name ?: ""
        phone = c?.phone ?: ""
        email = c?.email ?: ""
        address = c?.address ?: ""
        taxNumber = c?.taxNumber ?: ""
        openingBalance = c?.openingBalanceDecimal?.takeIf { it.isNotBlank() } ?: c?.openingBalance?.toString() ?: "0"
        balanceType = c?.balanceType ?: "debit"
        isActive = c?.isActive ?: true
        currentBalance = c?.currentBalance ?: 0.0
        currentBalanceDecimal = c?.currentBalanceDecimal?.takeIf { it.isNotBlank() } ?: (c?.currentBalance?.toString() ?: "0")
        isTaxExempt = c?.isTaxExempt ?: false
        taxExemptionReason = c?.taxExemptionReason ?: ""
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty() && selectedIdx > filtered.lastIndex) {
            selectedIdx = filtered.lastIndex
        }
    }

    HandleSelectionDirective(
        section = AppSection.CUSTOMERS,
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
            val rows = CsvHelper.parseCustomers(CsvHelper.readLines(context, uri))
            if (rows.isNotEmpty()) vm.importCustomers(rows)
        }
    }

    MasterDetailScreen(
        title = "العملاء",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = {
            selectedIdx = it
            mode = ScreenMode.VIEW
        },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "نشط", "موقوف"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selectedCustomer != null,
            onNew = {
                vm.refreshNextNumbers()
                populateForm(null)
                mode = ScreenMode.NEW
            },
            onEdit = if (selectedCustomer != null) ({
                populateForm(selectedCustomer)
                mode = ScreenMode.EDIT
            }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (name.isNotBlank()) {
                    val openBd = MoneyMath.bdOrNull(openingBalance) ?: BigDecimal.ZERO
                    val openStr = openingBalance.trim().ifBlank { "0" }
                    vm.saveCustomer(
                        CustomerDto(
                            id = editingId,
                            no = if (editingId > 0) (no.toIntOrNull() ?: 0) else 0,
                            name = name.trim(),
                            phone = phone.ifBlank { null },
                            email = email.ifBlank { null },
                            address = address.ifBlank { null },
                            taxNumber = taxNumber.ifBlank { null },
                            isActive = isActive,
                            openingBalance = openBd.toDouble(),
                            balanceType = balanceType,
                            currentBalance = if (editingId == 0) openBd.toDouble() else currentBalance,
                            isTaxExempt = isTaxExempt,
                            taxExemptionReason = if (isTaxExempt) taxExemptionReason.trim().ifBlank { null } else null,
                            openingBalanceDecimal = openStr,
                            currentBalanceDecimal = if (editingId == 0) openStr else currentBalanceDecimal
                        )
                    )
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selectedCustomer != null) ({
                vm.deleteCustomer(selectedCustomer.id)
                mode = ScreenMode.VIEW
            }) else null,
            onPrint = {
                val html = PrintHelper.buildReportHtml(
                    "قائمة العملاء وأرصدتهم",
                    listOf("الرقم", "اسم العميل", "الهاتف", "الرصيد الحالي", "الحالة"),
                    filtered.map { listOf(it.no.toString(), it.name, it.phone ?: "-", fmtMoney(it.currentBalance), if (it.isActive) "نشط" else "موقوف") }
                )
                PrintHelper.printHtml(context, "تقرير_العملاء", html)
            },
            onImport = { csvLauncher.launch(arrayOf("text/*", "application/vnd.ms-excel")) }
        ),
        itemCard = { c, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(c.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("رقم: ${c.no} • ${c.phone ?: "بدون هاتف"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(c.currentBalance)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    StatusBadge(if (c.isActive) "نشط" else "موقوف", c.isActive)
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selectedCustomer == null) {
                EmptySelectionHint("اختر عميلاً من القائمة لعرض تفاصيله أو اضغط جديد لإضافة عميل.")
            } else {
                SectionHeader("تفاصيل العميل") {
                    OutlinedButton(
                        onClick = { vm.loadCustomerStatement(selectedCustomer) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Filled.ReceiptLong, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("كشف حساب", style = MaterialTheme.typography.labelMedium)
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم العميل" to selectedCustomer.no.toString(),
                        "اسم العميل" to selectedCustomer.name,
                        "رقم الهاتف" to (selectedCustomer.phone ?: "-"),
                        "البريد الإلكتروني" to (selectedCustomer.email ?: "-"),
                        "العنوان" to (selectedCustomer.address ?: "-"),
                        "الرقم الضريبي" to (selectedCustomer.taxNumber ?: "-"),
                        "الرصيد الافتتاحي" to "${fmtMoney(selectedCustomer.openingBalance)} ر.س",
                        "نوع الرصيد" to if (selectedCustomer.balanceType == "debit") "مدين (عليه)" else "دائن (له)",
                        "الرصيد الحالي" to "${fmtMoney(selectedCustomer.currentBalance)} ر.س",
                        "الإعفاء الضريبي" to if (selectedCustomer.isTaxExempt) "معفى من الضريبة (${selectedCustomer.taxExemptionReason ?: "بدون سبب مسجل"})" else "خاضع للضريبة",
                        "الحالة" to if (selectedCustomer.isActive) "نشط" else "موقوف"
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة عميل جديد" else "تعديل بيانات العميل")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && no.isNotBlank()) no else state.nextNumbers.customer.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم العميل",
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(value = name, onValueChange = { name = it }, label = "اسم العميل *", modifier = Modifier.weight(2f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = phone, onValueChange = { phone = it }, label = "رقم الهاتف", keyboardType = KeyboardType.Phone, modifier = Modifier.weight(1f))
                CompactTextField(value = email, onValueChange = { email = it }, label = "البريد الإلكتروني", keyboardType = KeyboardType.Email, modifier = Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = address, onValueChange = { address = it }, label = "العنوان", modifier = Modifier.weight(1f))
                CompactTextField(value = taxNumber, onValueChange = { taxNumber = it }, label = "الرقم الضريبي", modifier = Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = openingBalance, onValueChange = { openingBalance = it }, label = "الرصيد الافتتاحي", keyboardType = KeyboardType.Decimal, modifier = Modifier.weight(1f))
                AppDropdown(
                    label = "نوع الرصيد",
                    selectedText = if (balanceType == "debit") "مدين (عليه)" else "دائن (له)",
                    options = listOf("debit", "credit"),
                    optionLabel = { if (it == "debit") "مدين (عليه)" else "دائن (له)" },
                    onSelect = { balanceType = it },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = isActive, onCheckedChange = { isActive = it })
                Text(if (isActive) "الحالة: نشط" else "الحالة: موقوف", style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = isTaxExempt, onCheckedChange = { isTaxExempt = it })
                Text("العميل معفى من الضريبة (0%)", style = MaterialTheme.typography.bodyMedium)
            }
            if (isTaxExempt) {
                CompactTextField(
                    value = taxExemptionReason,
                    onValueChange = { taxExemptionReason = it },
                    label = "سبب / مرجع الإعفاء الضريبي"
                )
            }
        }
    }
}

@Composable
fun SuppliersScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }

    val filtered = remember(state.suppliers, search, filter) {
        state.suppliers.filter { s ->
            val matchText = search.isBlank() || s.name.contains(search, true) || (s.phone ?: "").contains(search)
            val matchFilter = when (filter) {
                "نشط" -> s.isActive
                "موقوف" -> !s.isActive
                else -> true
            }
            matchText && matchFilter
        }
    }

    val selectedSupplier = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var openingBalance by remember { mutableStateOf("0") }
    var balanceType by remember { mutableStateOf("credit") }
    var isActive by remember { mutableStateOf(true) }
    var currentBalance by remember { mutableDoubleStateOf(0.0) }
    var currentBalanceDecimal by remember { mutableStateOf("0") }
    var isTaxExempt by remember { mutableStateOf(false) }
    var taxExemptionReason by remember { mutableStateOf("") }

    fun populateForm(s: SupplierDto?) {
        editingId = s?.id ?: 0
        no = s?.no?.toString() ?: ""
        name = s?.name ?: ""
        phone = s?.phone ?: ""
        address = s?.address ?: ""
        openingBalance = s?.openingBalanceDecimal?.takeIf { it.isNotBlank() } ?: s?.openingBalance?.toString() ?: "0"
        balanceType = s?.balanceType ?: "credit"
        isActive = s?.isActive ?: true
        currentBalance = s?.currentBalance ?: 0.0
        currentBalanceDecimal = s?.currentBalanceDecimal?.takeIf { it.isNotBlank() } ?: (s?.currentBalance?.toString() ?: "0")
        isTaxExempt = s?.isTaxExempt ?: false
        taxExemptionReason = s?.taxExemptionReason ?: ""
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty() && selectedIdx > filtered.lastIndex) {
            selectedIdx = filtered.lastIndex
        }
    }

    HandleSelectionDirective(
        section = AppSection.SUPPLIERS,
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
            val rows = CsvHelper.parseSuppliers(CsvHelper.readLines(context, uri))
            if (rows.isNotEmpty()) vm.importSuppliers(rows)
        }
    }

    MasterDetailScreen(
        title = "الموردين",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = {
            selectedIdx = it
            mode = ScreenMode.VIEW
        },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "نشط", "موقوف"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selectedSupplier != null,
            onNew = { vm.refreshNextNumbers(); populateForm(null); mode = ScreenMode.NEW },
            onEdit = if (selectedSupplier != null) ({ populateForm(selectedSupplier); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (name.isNotBlank()) {
                    val openBd = MoneyMath.bdOrNull(openingBalance) ?: BigDecimal.ZERO
                    val openStr = openingBalance.trim().ifBlank { "0" }
                    vm.saveSupplier(
                        SupplierDto(
                            id = editingId,
                            no = if (editingId > 0) (no.toIntOrNull() ?: 0) else 0,
                            name = name.trim(),
                            phone = phone.ifBlank { null },
                            address = address.ifBlank { null },
                            isActive = isActive,
                            openingBalance = openBd.toDouble(),
                            balanceType = balanceType,
                            currentBalance = if (editingId == 0) openBd.toDouble() else currentBalance,
                            isTaxExempt = isTaxExempt,
                            taxExemptionReason = if (isTaxExempt) taxExemptionReason.trim().ifBlank { null } else null,
                            openingBalanceDecimal = openStr,
                            currentBalanceDecimal = if (editingId == 0) openStr else currentBalanceDecimal
                        )
                    )
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selectedSupplier != null) ({ vm.deleteSupplier(selectedSupplier.id); mode = ScreenMode.VIEW }) else null,
            onPrint = {
                val html = PrintHelper.buildReportHtml(
                    "قائمة الموردين وأرصدتهم",
                    listOf("الرقم", "اسم المورد", "الهاتف", "الرصيد المستحق", "الحالة"),
                    filtered.map { listOf(it.no.toString(), it.name, it.phone ?: "-", fmtMoney(it.currentBalance), if (it.isActive) "نشط" else "موقوف") }
                )
                PrintHelper.printHtml(context, "تقرير_الموردين", html)
            },
            onImport = { csvLauncher.launch(arrayOf("text/*", "application/vnd.ms-excel")) }
        ),
        itemCard = { s, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(s.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("رقم: ${s.no} • ${s.phone ?: "بدون هاتف"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(s.currentBalance)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    StatusBadge(if (s.isActive) "نشط" else "موقوف", s.isActive)
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selectedSupplier == null) {
                EmptySelectionHint("اختر مورداً من القائمة لعرض تفاصيله أو اضغط جديد لإضافة مورد.")
            } else {
                SectionHeader("تفاصيل المورد") {
                    OutlinedButton(
                        onClick = { vm.loadSupplierStatement(selectedSupplier) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Filled.ReceiptLong, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("كشف حساب", style = MaterialTheme.typography.labelMedium)
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم المورد" to selectedSupplier.no.toString(),
                        "اسم المورد" to selectedSupplier.name,
                        "الهاتف" to (selectedSupplier.phone ?: "-"),
                        "العنوان" to (selectedSupplier.address ?: "-"),
                        "الرصيد الافتتاحي" to "${fmtMoney(selectedSupplier.openingBalance)} ر.س",
                        "نوع الرصيد" to if (selectedSupplier.balanceType == "credit") "دائن (له)" else "مدين (عليه)",
                        "الرصيد الحالي" to "${fmtMoney(selectedSupplier.currentBalance)} ر.س",
                        "الإعفاء الضريبي" to if (selectedSupplier.isTaxExempt) "معفى من الضريبة (${selectedSupplier.taxExemptionReason ?: "بدون سبب مسجل"})" else "خاضع للضريبة",
                        "الحالة" to if (selectedSupplier.isActive) "نشط" else "موقوف"
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة مورد جديد" else "تعديل بيانات المورد")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && no.isNotBlank()) no else state.nextNumbers.supplier.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم المورد",
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(value = name, onValueChange = { name = it }, label = "اسم المورد *", modifier = Modifier.weight(2f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = phone, onValueChange = { phone = it }, label = "الهاتف", keyboardType = KeyboardType.Phone, modifier = Modifier.weight(1f))
                CompactTextField(value = address, onValueChange = { address = it }, label = "العنوان", modifier = Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = openingBalance, onValueChange = { openingBalance = it }, label = "الرصيد الافتتاحي", keyboardType = KeyboardType.Decimal, modifier = Modifier.weight(1f))
                AppDropdown(
                    label = "نوع الرصيد",
                    selectedText = if (balanceType == "credit") "دائن (له)" else "مدين (عليه)",
                    options = listOf("credit", "debit"),
                    optionLabel = { if (it == "credit") "دائن (له)" else "مدين (عليه)" },
                    onSelect = { balanceType = it },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = isActive, onCheckedChange = { isActive = it })
                Text(if (isActive) "الحالة: نشط" else "الحالة: موقوف", style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = isTaxExempt, onCheckedChange = { isTaxExempt = it })
                Text("المورد معفى من الضريبة (0%)", style = MaterialTheme.typography.bodyMedium)
            }
            if (isTaxExempt) {
                CompactTextField(
                    value = taxExemptionReason,
                    onValueChange = { taxExemptionReason = it },
                    label = "سبب / مرجع الإعفاء الضريبي"
                )
            }
        }
    }
}
