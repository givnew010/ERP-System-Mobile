package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import com.example.ui.components.*
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.CsvHelper
import com.example.util.PrintHelper

@Composable
fun CustomersScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }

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

    fun loadCustomer(c: CustomerDto?) {
        editingId = c?.id ?: 0
        no = c?.no?.toString() ?: ""
        name = c?.name ?: ""
        phone = c?.phone ?: ""
        email = c?.email ?: ""
        address = c?.address ?: ""
        taxNumber = c?.taxNumber ?: ""
        openingBalance = c?.openingBalance?.toString() ?: "0"
        balanceType = c?.balanceType ?: "debit"
        isActive = c?.isActive ?: true
        currentBalance = c?.currentBalance ?: 0.0
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty()) {
            val safeIdx = selectedIdx.coerceIn(0, filtered.lastIndex)
            if (safeIdx != selectedIdx) selectedIdx = safeIdx
            if (editingId == 0 && name.isBlank()) loadCustomer(filtered[safeIdx])
        }
    }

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
            loadCustomer(filtered.getOrNull(it))
        },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "نشط", "موقوف"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            onNew = { loadCustomer(null) },
            onSave = {
                if (name.isNotBlank()) {
                    vm.saveCustomer(
                        CustomerDto(
                            id = editingId,
                            no = no.toIntOrNull() ?: 0,
                            name = name.trim(),
                            phone = phone.ifBlank { null },
                            email = email.ifBlank { null },
                            address = address.ifBlank { null },
                            taxNumber = taxNumber.ifBlank { null },
                            isActive = isActive,
                            openingBalance = openingBalance.toDoubleOrNull() ?: 0.0,
                            balanceType = balanceType,
                            currentBalance = if (editingId == 0) (openingBalance.toDoubleOrNull() ?: 0.0) else currentBalance
                        )
                    )
                }
            },
            onDelete = if (editingId > 0) ({ vm.deleteCustomer(editingId); loadCustomer(null) }) else null,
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
                    Text(c.name, fontWeight = FontWeight.Bold)
                    Text("رقم: ${c.no} • ${c.phone ?: "بدون هاتف"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(c.currentBalance)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    StatusBadge(if (c.isActive) "نشط" else "موقوف", c.isActive)
                }
            }
        }
    ) {
        SectionHeader("بيانات العميل") {
            if (editingId > 0) {
                OutlinedButton(onClick = { filtered.firstOrNull { it.id == editingId }?.let { vm.loadCustomerStatement(it) } }) {
                    Icon(Icons.Filled.ReceiptLong, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("كشف حساب")
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = no,
                onValueChange = { no = it },
                label = { Text("رقم العميل (تلقائي)") },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("اسم العميل *") },
                modifier = Modifier.weight(2f),
                shape = RoundedCornerShape(10.dp)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = phone,
                onValueChange = { phone = it },
                label = { Text("رقم الهاتف") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("البريد الإلكتروني") },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text("العنوان") },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
            OutlinedTextField(
                value = taxNumber,
                onValueChange = { taxNumber = it },
                label = { Text("الرقم الضريبي") },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = openingBalance,
                onValueChange = { openingBalance = it },
                label = { Text("الرصيد الافتتاحي") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            )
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
            Text(if (isActive) "الحالة: نشط" else "الحالة: موقوف")
            Spacer(Modifier.weight(1f))
            Text("الرصيد الحالي: ${fmtMoney(currentBalance)} ر.س", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun SuppliersScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }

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

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var openingBalance by remember { mutableStateOf("0") }
    var balanceType by remember { mutableStateOf("credit") }
    var isActive by remember { mutableStateOf(true) }
    var currentBalance by remember { mutableDoubleStateOf(0.0) }

    fun loadSupplier(s: SupplierDto?) {
        editingId = s?.id ?: 0
        no = s?.no?.toString() ?: ""
        name = s?.name ?: ""
        phone = s?.phone ?: ""
        address = s?.address ?: ""
        openingBalance = s?.openingBalance?.toString() ?: "0"
        balanceType = s?.balanceType ?: "credit"
        isActive = s?.isActive ?: true
        currentBalance = s?.currentBalance ?: 0.0
    }

    LaunchedEffect(filtered.size, selectedIdx) {
        if (filtered.isNotEmpty()) {
            val safeIdx = selectedIdx.coerceIn(0, filtered.lastIndex)
            if (safeIdx != selectedIdx) selectedIdx = safeIdx
            if (editingId == 0 && name.isBlank()) loadSupplier(filtered[safeIdx])
        }
    }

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
            loadSupplier(filtered.getOrNull(it))
        },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل", "نشط", "موقوف"),
        selectedFilter = filter,
        onFilterChange = { filter = it },
        toolbar = ActionToolbarConfig(
            onNew = { loadSupplier(null) },
            onSave = {
                if (name.isNotBlank()) {
                    vm.saveSupplier(
                        SupplierDto(
                            id = editingId,
                            no = no.toIntOrNull() ?: 0,
                            name = name.trim(),
                            phone = phone.ifBlank { null },
                            address = address.ifBlank { null },
                            isActive = isActive,
                            openingBalance = openingBalance.toDoubleOrNull() ?: 0.0,
                            balanceType = balanceType,
                            currentBalance = if (editingId == 0) (openingBalance.toDoubleOrNull() ?: 0.0) else currentBalance
                        )
                    )
                }
            },
            onDelete = if (editingId > 0) ({ vm.deleteSupplier(editingId); loadSupplier(null) }) else null,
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
                    Text(s.name, fontWeight = FontWeight.Bold)
                    Text("رقم: ${s.no} • ${s.phone ?: "بدون هاتف"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtMoney(s.currentBalance)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    StatusBadge(if (s.isActive) "نشط" else "موقوف", s.isActive)
                }
            }
        }
    ) {
        SectionHeader("بيانات المورد") {
            if (editingId > 0) {
                OutlinedButton(onClick = { filtered.firstOrNull { it.id == editingId }?.let { vm.loadSupplierStatement(it) } }) {
                    Icon(Icons.Filled.ReceiptLong, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("كشف حساب")
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = no, onValueChange = { no = it }, label = { Text("رقم المورد") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم المورد *") }, modifier = Modifier.weight(2f), shape = RoundedCornerShape(10.dp))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("الهاتف") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            OutlinedTextField(value = address, onValueChange = { address = it }, label = { Text("العنوان") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = openingBalance, onValueChange = { openingBalance = it }, label = { Text("الرصيد الافتتاحي") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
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
            Text(if (isActive) "الحالة: نشط" else "الحالة: موقوف")
            Spacer(Modifier.weight(1f))
            Text("الرصيد الحالي: ${fmtMoney(currentBalance)} ر.س", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}
