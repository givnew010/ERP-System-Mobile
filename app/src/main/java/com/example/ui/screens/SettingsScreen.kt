package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    val filtered = state.users.filter { search.isBlank() || it.name.contains(search, true) || it.username.contains(search, true) }
    val selected = filtered.getOrNull(selectedIdx)

    var username by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("محاسب") }

    MasterDetailScreen(
        title = "المستخدمين",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل"),
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            onNew = { username = ""; name = ""; email = ""; password = ""; role = "محاسب"; mode = ScreenMode.NEW },
            onEdit = if (selected != null) ({
                username = selected.username; name = selected.name; email = selected.email; role = selected.role; password = ""
                mode = ScreenMode.EDIT
            }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (username.isNotBlank() && name.isNotBlank() && password.isNotBlank()) {
                    vm.createUser(UserCreateRequest(username.trim(), name.trim(), email.ifBlank { "${username.trim()}@almizan.sa" }, password, role))
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null && selected.id > 1) ({ vm.deleteUser(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { u, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(u.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("@${u.username} • ${u.role}", style = MaterialTheme.typography.bodySmall)
                }
                StatusBadge(if (u.isActive) "نشط" else "موقوف", u.isActive)
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر مستخدماً لعرض بياناته.")
            else {
                SectionHeader("تفاصيل المستخدم")
                DetailInfoCard(
                    listOf(
                        "الرقم" to selected.no.toString(),
                        "الاسم الكامل" to selected.name,
                        "اسم المستخدم" to selected.username,
                        "البريد الإلكتروني" to selected.email,
                        "الدور الوظيفي" to selected.role,
                        "الحالة" to if (selected.isActive) "نشط" else "موقوف"
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة مستخدم جديد" else "تعديل بيانات المستخدم")
            CompactTextField(
                value = if (mode == ScreenMode.NEW) "تلقائي" else (selected?.no?.toString() ?: "تلقائي"),
                onValueChange = {},
                readOnly = true,
                enabled = false,
                label = "رقم المستخدم"
            )
            CompactTextField(value = name, onValueChange = { name = it }, label = "الاسم الكامل *")
            CompactTextField(value = username, onValueChange = { username = it }, label = "اسم المستخدم *")
            CompactTextField(value = email, onValueChange = { email = it }, label = "البريد الإلكتروني", keyboardType = KeyboardType.Email)
            CompactTextField(value = password, onValueChange = { password = it }, label = "كلمة المرور *", keyboardType = KeyboardType.Password)
            AppDropdown(
                label = "الدور الوظيفي",
                selectedText = role,
                options = listOf("مدير النظام", "محاسب أول", "محاسب", "أمين مستودع", "بائع"),
                optionLabel = { it },
                onSelect = { role = it }
            )
        }
    }
}

@Composable
private fun CurrenciesSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    val filtered = state.currencies.filter { search.isBlank() || it.name.contains(search, true) || it.code.contains(search, true) }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var symbol by remember { mutableStateOf("") }
    var rate by remember { mutableStateOf("1.0") }

    fun populate(c: CurrencyDto?) {
        editingId = c?.id ?: 0; no = c?.no ?: 0; code = c?.code ?: ""; name = c?.name ?: ""; symbol = c?.symbol ?: ""; rate = c?.exchangeRate?.toString() ?: "1.0"
    }

    MasterDetailScreen(
        title = "العملات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل"),
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            onNew = { populate(null); mode = ScreenMode.NEW },
            onEdit = if (selected != null) ({ populate(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (code.isNotBlank() && name.isNotBlank()) {
                    vm.saveCurrency(CurrencyDto(editingId, if (editingId > 0) no else 0, code.trim().uppercase(), name.trim(), symbol.ifBlank { code }, 2, rate.toDoubleOrNull() ?: 1.0, false))
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null && selected.id > 1) ({ vm.deleteCurrency(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { c, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("${c.name} (${c.code})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("الرمز: ${c.symbol} • سعر التحويل: ${c.exchangeRate}", style = MaterialTheme.typography.bodySmall)
                }
                if (c.isDefault) StatusBadge("افتراضية", true)
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر عملة لعرض تفاصيلها.")
            else {
                SectionHeader("تفاصيل العملة")
                DetailInfoCard(
                    listOf(
                        "اسم العملة" to selected.name,
                        "الكود" to selected.code,
                        "الرمز" to selected.symbol,
                        "سعر التحويل" to selected.exchangeRate.toString(),
                        "افتراضية" to if (selected.isDefault) "نعم" else "لا"
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة عملة جديدة" else "تعديل بيانات العملة")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && no > 0) no.toString() else "تلقائي",
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم العملة",
                    modifier = Modifier.weight(0.9f)
                )
                CompactTextField(value = name, onValueChange = { name = it }, label = "اسم العملة *", modifier = Modifier.weight(2f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = code, onValueChange = { code = it }, label = "الكود (SAR, USD)", modifier = Modifier.weight(1f))
                CompactTextField(value = symbol, onValueChange = { symbol = it }, label = "الرمز", modifier = Modifier.weight(1f))
            }
            CompactTextField(value = rate, onValueChange = { rate = it }, label = "سعر التحويل", keyboardType = KeyboardType.Decimal)
        }
    }
}

@Composable
private fun BranchesSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    val filtered = state.branches.filter { search.isBlank() || it.name.contains(search, true) }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var manager by remember { mutableStateOf("") }

    fun populate(b: BranchDto?) {
        editingId = b?.id ?: 0; no = b?.no?.toString() ?: ""; name = b?.name ?: ""; address = b?.address ?: ""; phone = b?.phone ?: ""; manager = b?.managerName ?: ""
    }

    MasterDetailScreen(
        title = "الفروع",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل"),
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            onNew = { populate(null); mode = ScreenMode.NEW },
            onEdit = if (selected != null) ({ populate(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (name.isNotBlank()) {
                    vm.saveBranch(BranchDto(editingId, if (editingId > 0) (no.toIntOrNull() ?: 0) else 0, name.trim(), address.ifBlank { null }, phone.ifBlank { null }, manager.ifBlank { null }))
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null && selected.id > 1) ({ vm.deleteBranch(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { b, _ ->
            Column {
                Text("${b.no} - ${b.name}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Text("${b.address ?: "-"} • ${b.managerName ?: "-"}", style = MaterialTheme.typography.bodySmall)
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر فرعاً لعرض تفاصيله.")
            else {
                SectionHeader("تفاصيل الفرع")
                DetailInfoCard(
                    listOf(
                        "رقم الفرع" to selected.no.toString(),
                        "اسم الفرع" to selected.name,
                        "العنوان" to (selected.address ?: "-"),
                        "الهاتف" to (selected.phone ?: "-"),
                        "مدير الفرع" to (selected.managerName ?: "-")
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة فرع جديد" else "تعديل بيانات الفرع")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && no.isNotBlank()) no else "تلقائي",
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم الفرع",
                    modifier = Modifier.weight(0.9f)
                )
                CompactTextField(value = name, onValueChange = { name = it }, label = "اسم الفرع *", modifier = Modifier.weight(2f))
            }
            CompactTextField(value = address, onValueChange = { address = it }, label = "العنوان")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = phone, onValueChange = { phone = it }, label = "الهاتف", keyboardType = KeyboardType.Phone, modifier = Modifier.weight(1f))
                CompactTextField(value = manager, onValueChange = { manager = it }, label = "مدير الفرع", modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun WarehousesSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    val filtered = state.warehouses.filter { search.isBlank() || it.name.contains(search, true) }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var branchId by remember { mutableIntStateOf(state.branches.firstOrNull()?.id ?: 1) }

    fun populate(w: WarehouseDto?) {
        editingId = w?.id ?: 0; no = w?.no?.toString() ?: ""; name = w?.name ?: ""; address = w?.address ?: ""; branchId = w?.branchId ?: (state.branches.firstOrNull()?.id ?: 1)
    }

    MasterDetailScreen(
        title = "المستودعات",
        items = filtered,
        selectedIndex = selectedIdx,
        onSelectIndex = { selectedIdx = it; mode = ScreenMode.VIEW },
        searchQuery = search,
        onSearchChange = { search = it },
        filterOptions = listOf("الكل"),
        toolbar = ActionToolbarConfig(
            mode = mode,
            hasSelection = selected != null,
            onNew = { populate(null); mode = ScreenMode.NEW },
            onEdit = if (selected != null) ({ populate(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (name.isNotBlank()) {
                    vm.saveWarehouse(WarehouseDto(editingId, if (editingId > 0) (no.toIntOrNull() ?: 0) else 0, name.trim(), address.ifBlank { null }, null, branchId))
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null && selected.id > 1) ({ vm.deleteWarehouse(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { w, _ ->
            Column {
                Text("${w.no} - ${w.name}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Text("الفرع: ${w.branchName ?: "الرئيسي"}", style = MaterialTheme.typography.bodySmall)
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر مستودعاً لعرض تفاصيله.")
            else {
                SectionHeader("تفاصيل المستودع")
                DetailInfoCard(
                    listOf(
                        "رقم المستودع" to selected.no.toString(),
                        "اسم المستودع" to selected.name,
                        "الفرع المرتبط" to (selected.branchName ?: "الرئيسي"),
                        "الموقع" to (selected.address ?: "-")
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة مستودع جديد" else "تعديل بيانات المستودع")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && no.isNotBlank()) no else "تلقائي",
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم المستودع",
                    modifier = Modifier.weight(0.9f)
                )
                CompactTextField(value = name, onValueChange = { name = it }, label = "اسم المستودع *", modifier = Modifier.weight(2f))
            }
            AppDropdown(
                label = "الفرع المرتبط",
                selectedText = state.branches.firstOrNull { it.id == branchId }?.name ?: "الفرع الرئيسي",
                options = state.branches,
                optionLabel = { it.name },
                onSelect = { branchId = it.id }
            )
            CompactTextField(value = address, onValueChange = { address = it }, label = "الموقع / العنوان")
        }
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

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("إعدادات خادم الـ Backend API")
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("خادم الـ REST API المدمج", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    StatusBadge(if (serverRunning) "متصل" else "متوقف", serverRunning)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedMode == "local",
                        onClick = { selectedMode = "local" },
                        label = { Text("الخادم المحلي", style = MaterialTheme.typography.labelMedium) }
                    )
                    FilterChip(
                        selected = selectedMode == "external",
                        onClick = { selectedMode = "external" },
                        label = { Text("خادم خارجي", style = MaterialTheme.typography.labelMedium) }
                    )
                }
                if (selectedMode == "external") {
                    CompactTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = "رابط الـ Backend API"
                    )
                }
                Button(onClick = { vm.updateApiConfig(selectedMode, urlInput) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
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
                            Text("${log.method} ${log.path}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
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
