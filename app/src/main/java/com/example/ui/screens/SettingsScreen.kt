package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.network.*
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.components.*
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun SettingsScreen(state: AccountingUiState, vm: AccountingViewModel, activeSection: AppSection) {
    when (activeSection) {
        AppSection.SETTINGS_USERS -> UsersSettingsPane(state, vm)
        AppSection.SETTINGS_CURRENCIES -> CurrenciesSettingsPane(state, vm)
        AppSection.SETTINGS_BRANCHES -> BranchesSettingsPane(state, vm)
        AppSection.SETTINGS_WAREHOUSES -> WarehousesSettingsPane(state, vm)
        else -> ServerSettingsPane(vm)
    }
}

@Composable
private fun UsersSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    val filtered = state.users.filter { search.isBlank() || it.name.contains(search, true) || it.username.contains(search, true) }

    var username by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("محاسب") }
    var selectedId by remember { mutableIntStateOf(0) }

    MasterDetailScreen(
        title = "المستخدمين",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = {
            selectedIdx = it
            filtered.getOrNull(it)?.let { u ->
                selectedId = u.id; username = u.username; name = u.name; email = u.email; role = u.role; password = ""
            }
        },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            onNew = { selectedId = 0; username = ""; name = ""; email = ""; password = ""; role = "محاسب" },
            onSave = {
                if (username.isNotBlank() && name.isNotBlank() && password.isNotBlank()) {
                    vm.createUser(UserCreateRequest(username.trim(), name.trim(), email.ifBlank { "${username.trim()}@almizan.sa" }, password, role))
                }
            },
            onDelete = if (selectedId > 1) ({ vm.deleteUser(selectedId); selectedId = 0 }) else null
        ),
        itemCard = { u, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(u.name, fontWeight = FontWeight.Bold)
                    Text("@${u.username} • ${u.role}", style = MaterialTheme.typography.bodySmall)
                }
                StatusBadge(if (u.isActive) "نشط" else "موقوف", u.isActive)
            }
        }
    ) {
        SectionHeader("بيانات المستخدم والصلاحية")
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("الاسم الكامل *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("اسم المستخدم *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = email, onValueChange = { email = it }, label = { Text("البريد الإلكتروني") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("كلمة المرور *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        AppDropdown(
            label = "الدور الوظيفي",
            selectedText = role,
            options = listOf("مدير النظام", "محاسب أول", "محاسب", "أمين مستودع", "بائع"),
            optionLabel = { it },
            onSelect = { role = it }
        )
    }
}

@Composable
private fun CurrenciesSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    val filtered = state.currencies.filter { search.isBlank() || it.name.contains(search, true) || it.code.contains(search, true) }

    var editingId by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var symbol by remember { mutableStateOf("") }
    var rate by remember { mutableStateOf("1.0") }

    fun load(c: CurrencyDto?) {
        editingId = c?.id ?: 0; code = c?.code ?: ""; name = c?.name ?: ""; symbol = c?.symbol ?: ""; rate = c?.exchangeRate?.toString() ?: "1.0"
    }
    LaunchedEffect(filtered.size) { if (filtered.isNotEmpty() && editingId == 0 && name.isBlank()) load(filtered.first()) }

    MasterDetailScreen(
        title = "العملات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; load(filtered.getOrNull(it)) },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            onNew = { load(null) },
            onSave = {
                if (code.isNotBlank() && name.isNotBlank()) {
                    vm.saveCurrency(CurrencyDto(editingId, 0, code.trim().uppercase(), name.trim(), symbol.ifBlank { code }, 2, rate.toDoubleOrNull() ?: 1.0, false))
                }
            },
            onDelete = if (editingId > 1) ({ vm.deleteCurrency(editingId); load(null) }) else null
        ),
        itemCard = { c, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("${c.name} (${c.code})", fontWeight = FontWeight.Bold)
                    Text("الرمز: ${c.symbol} • سعر التحويل: ${c.exchangeRate}", style = MaterialTheme.typography.bodySmall)
                }
                if (c.isDefault) StatusBadge("افتراضية", true)
            }
        }
    ) {
        SectionHeader("بيانات العملة")
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم العملة *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = code, onValueChange = { code = it }, label = { Text("الكود (SAR, USD)") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
            OutlinedTextField(value = symbol, onValueChange = { symbol = it }, label = { Text("الرمز") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp))
        }
        OutlinedTextField(value = rate, onValueChange = { rate = it }, label = { Text("سعر التحويل") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
    }
}

@Composable
private fun BranchesSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    val filtered = state.branches.filter { search.isBlank() || it.name.contains(search, true) }

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var manager by remember { mutableStateOf("") }

    fun load(b: BranchDto?) {
        editingId = b?.id ?: 0; no = b?.no?.toString() ?: ""; name = b?.name ?: ""; address = b?.address ?: ""; phone = b?.phone ?: ""; manager = b?.managerName ?: ""
    }
    LaunchedEffect(filtered.size) { if (filtered.isNotEmpty() && editingId == 0 && name.isBlank()) load(filtered.first()) }

    MasterDetailScreen(
        title = "الفروع",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; load(filtered.getOrNull(it)) },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            onNew = { load(null) },
            onSave = { if (name.isNotBlank()) vm.saveBranch(BranchDto(editingId, no.toIntOrNull() ?: 0, name.trim(), address.ifBlank { null }, phone.ifBlank { null }, manager.ifBlank { null })) },
            onDelete = if (editingId > 1) ({ vm.deleteBranch(editingId); load(null) }) else null
        ),
        itemCard = { b, _ ->
            Column {
                Text("${b.no} - ${b.name}", fontWeight = FontWeight.Bold)
                Text("${b.address ?: "-"} • ${b.managerName ?: "-"}", style = MaterialTheme.typography.bodySmall)
            }
        }
    ) {
        SectionHeader("بيانات الفرع")
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم الفرع *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = address, onValueChange = { address = it }, label = { Text("العنوان") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("الهاتف") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        OutlinedTextField(value = manager, onValueChange = { manager = it }, label = { Text("مدير الفرع") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
    }
}

@Composable
private fun WarehousesSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    val filtered = state.warehouses.filter { search.isBlank() || it.name.contains(search, true) }

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var branchId by remember { mutableIntStateOf(state.branches.firstOrNull()?.id ?: 1) }

    fun load(w: WarehouseDto?) {
        editingId = w?.id ?: 0; no = w?.no?.toString() ?: ""; name = w?.name ?: ""; address = w?.address ?: ""; branchId = w?.branchId ?: (state.branches.firstOrNull()?.id ?: 1)
    }
    LaunchedEffect(filtered.size) { if (filtered.isNotEmpty() && editingId == 0 && name.isBlank()) load(filtered.first()) }

    MasterDetailScreen(
        title = "المستودعات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; load(filtered.getOrNull(it)) },
        searchQuery = search,
        onSearchChange = { search = it },
        toolbar = ActionToolbarConfig(
            onNew = { load(null) },
            onSave = { if (name.isNotBlank()) vm.saveWarehouse(WarehouseDto(editingId, no.toIntOrNull() ?: 0, name.trim(), address.ifBlank { null }, null, branchId)) },
            onDelete = if (editingId > 1) ({ vm.deleteWarehouse(editingId); load(null) }) else null
        ),
        itemCard = { w, _ ->
            Column {
                Text("${w.no} - ${w.name}", fontWeight = FontWeight.Bold)
                Text("الفرع: ${w.branchName ?: "الرئيسي"}", style = MaterialTheme.typography.bodySmall)
            }
        }
    ) {
        SectionHeader("بيانات المستودع")
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم المستودع *") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
        AppDropdown(
            label = "الفرع المرتبط",
            selectedText = state.branches.firstOrNull { it.id == branchId }?.name ?: "الفرع الرئيسي",
            options = state.branches,
            optionLabel = { it.name },
            onSelect = { branchId = it.id }
        )
        OutlinedTextField(value = address, onValueChange = { address = it }, label = { Text("الموقع / العنوان") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp))
    }
}

@Composable
private fun ServerSettingsPane(vm: AccountingViewModel) {
    val apiMode by vm.apiMode.collectAsState()
    val customUrl by vm.customUrl.collectAsState()
    val serverRunning by vm.serverRunning.collectAsState()
    val logs by vm.apiLogs.collectAsState()

    var selectedMode by remember(apiMode) { mutableStateOf(apiMode) }
    var urlInput by remember(customUrl) { mutableStateOf(customUrl) }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("إعدادات خادم الـ Backend API")
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("خادم الـ REST API المدمج", fontWeight = FontWeight.Bold)
                    StatusBadge(if (serverRunning) "يعمل (${vm.localServerUrl})" else "متوقف", serverRunning)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedMode == "local",
                        onClick = { selectedMode = "local" },
                        label = { Text("الخادم المحلي المدمج (SQLite)") }
                    )
                    FilterChip(
                        selected = selectedMode == "external",
                        onClick = { selectedMode = "external" },
                        label = { Text("خادم خارجي (Node/Prisma)") }
                    )
                }
                if (selectedMode == "external") {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("رابط الـ Backend API") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Button(onClick = { vm.updateApiConfig(selectedMode, urlInput) }) {
                    Text("حفظ وتطبيق الاتصال")
                }
            }
        }

        SectionHeader("سجل طلبات الـ API الحية (${logs.size})")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
            items(logs) { log ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${log.method} ${log.path}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                            Text("${log.timestamp} • ${log.durationMs}ms", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            log.statusCode.toString(),
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            color = if (log.statusCode < 400) CreditGreen else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}
