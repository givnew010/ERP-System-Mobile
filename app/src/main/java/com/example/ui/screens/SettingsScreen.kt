package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.example.ui.PermissionAction
import com.example.ui.components.*
import com.example.ui.defaultAllPermissions
import com.example.ui.defaultNonePermissions
import com.example.ui.hasPermission
import com.example.ui.permissionFor
import com.example.ui.supportedActions
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun SettingsScreen(state: AccountingUiState, vm: AccountingViewModel, activeSection: AppSection) {
    when (activeSection) {
        AppSection.SETTINGS_USERS -> UsersSettingsPane(state, vm)
        AppSection.SETTINGS_CURRENCIES -> CurrenciesSettingsPane(state, vm)
        AppSection.SETTINGS_BRANCHES -> BranchesSettingsPane(state, vm)
        AppSection.SETTINGS_WAREHOUSES -> WarehousesSettingsPane(state, vm)
        AppSection.SETTINGS_BACKUP -> BackupRestoreScreen(state, vm)
        else -> GeneralSettingsPane(state, vm)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsersSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    var search by remember { mutableStateOf("") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    val filtered = state.users.filter {
        search.isBlank() ||
            it.name.contains(search, true) ||
            it.username.contains(search, true) ||
            it.role.contains(search, true)
    }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var username by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("") }
    var isActive by remember { mutableStateOf(true) }
    var permissionsMap by remember {
        mutableStateOf(defaultNonePermissions().associateBy { it.sectionRoute })
    }

    fun applyPermissionPreset(list: List<SectionPermissionDto>) {
        val base = list.associateBy { it.sectionRoute }.toMutableMap()
        if (editingId == 1) {
            base[AppSection.SETTINGS_USERS.route] = SectionPermissionDto(
                sectionRoute = AppSection.SETTINGS_USERS.route,
                canView = true,
                canAdd = true,
                canEdit = true,
                canDelete = true,
                canPost = true,
                canPrint = true
            )
        }
        permissionsMap = base
    }

    fun populateUserForm(u: UserDto?) {
        if (u == null) {
            editingId = 0
            username = ""
            name = ""
            email = ""
            password = ""
            role = ""
            isActive = true
            permissionsMap = defaultNonePermissions().associateBy { it.sectionRoute }
        } else {
            editingId = u.id
            username = u.username
            name = u.name
            email = u.email
            password = ""
            role = u.role
            isActive = u.isActive
            permissionsMap = AppSection.entries.associate { sec ->
                sec.route to u.permissionFor(sec)
            }
        }
    }

    HandleSelectionDirective(
        section = AppSection.SETTINGS_USERS,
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
            onNew = {
                vm.refreshNextNumbers()
                populateUserForm(null)
                mode = ScreenMode.NEW
            },
            onEdit = if (selected != null) ({
                populateUserForm(selected)
                mode = ScreenMode.EDIT
            }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                val canSave = username.isNotBlank() && name.isNotBlank() && (editingId > 0 || password.isNotBlank())
                if (canSave) {
                    val orderedPerms = AppSection.entries.map { sec ->
                        val p = permissionsMap[sec.route] ?: SectionPermissionDto(sectionRoute = sec.route)
                        if (editingId == 1 && sec == AppSection.SETTINGS_USERS) {
                            p.copy(canView = true, canEdit = true)
                        } else {
                            p
                        }
                    }
                    vm.saveUser(
                        editingId = editingId,
                        req = UserCreateRequest(
                            username = username.trim(),
                            name = name.trim(),
                            email = email.trim().ifBlank { "${username.trim()}@albasit.sa" },
                            password = password,
                            role = role.trim(),
                            isActive = if (editingId == 1) true else isActive,
                            permissions = orderedPerms
                        )
                    )
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null && selected.id > 1) ({ vm.deleteUser(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { u, _ ->
            val viewCount = AppSection.entries.count { u.permissionFor(it).canView }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(u.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    val roleText = if (u.role.isNotBlank()) " • ${u.role}" else ""
                    Text("@${u.username}$roleText • $viewCount واجهة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                        "الدور الوظيفي" to selected.role.ifBlank { "غير محدد" },
                        "الحالة" to if (selected.isActive) "نشط" else "موقوف"
                    )
                )
                SectionHeader("الصلاحيات الممنوحة")
                val grantedSections = AppSection.entries.filter { selected.permissionFor(it).canView }
                if (grantedSections.isEmpty()) {
                    EmptySelectionHint("لا توجد صلاحيات عرض ممنوحة لهذا المستخدم.")
                } else {
                    val permPairs = grantedSections.map { sec ->
                        val p = selected.permissionFor(sec)
                        val ops = sec.supportedActions().filter { act ->
                            when (act) {
                                PermissionAction.VIEW -> p.canView
                                PermissionAction.ADD -> p.canAdd
                                PermissionAction.EDIT -> p.canEdit
                                PermissionAction.DELETE -> p.canDelete
                                PermissionAction.POST -> p.canPost
                                PermissionAction.PRINT -> p.canPrint
                            }
                        }.joinToString("، ") { it.labelAr }
                        sec.titleAr to ops
                    }
                    DetailInfoCard(permPairs)
                }
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة مستخدم جديد" else "تعديل بيانات المستخدم")
            CompactTextField(
                value = if (mode == ScreenMode.NEW) state.nextNumbers.user.toString() else (selected?.no?.toString() ?: state.nextNumbers.user.toString()),
                onValueChange = {},
                readOnly = true,
                enabled = false,
                label = "رقم المستخدم"
            )
            CompactTextField(
                value = name,
                onValueChange = { name = it },
                label = "الاسم الكامل *",
                modifier = Modifier.testTag("user_name_input")
            )
            CompactTextField(
                value = username,
                onValueChange = { username = it },
                label = "اسم المستخدم *",
                modifier = Modifier.testTag("user_username_input")
            )
            CompactTextField(
                value = email,
                onValueChange = { email = it },
                label = "البريد الإلكتروني",
                keyboardType = KeyboardType.Email
            )
            CompactTextField(
                value = password,
                onValueChange = { password = it },
                label = if (mode == ScreenMode.NEW) "كلمة المرور *" else "كلمة المرور (اتركه فارغاً للإبقاء على الحالية)",
                keyboardType = KeyboardType.Password,
                modifier = Modifier.testTag("user_password_input")
            )
            CompactTextField(
                value = role,
                onValueChange = { role = it },
                label = "الدور الوظيفي (اختياري)",
                modifier = Modifier.testTag("user_role_input")
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (editingId == 1) "حالة الحساب (المدير الرئيسي نشط دائماً)" else "تفعيل الحساب",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Switch(
                    checked = if (editingId == 1) true else isActive,
                    onCheckedChange = { if (editingId != 1) isActive = it },
                    enabled = editingId != 1
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

            SectionHeader("صلاحيات الواجهات والعمليات")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { applyPermissionPreset(defaultAllPermissions()) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("perm_select_all"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("تحديد الكل", style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = {
                        applyPermissionPreset(
                            AppSection.entries.map {
                                SectionPermissionDto(sectionRoute = it.route, canView = true)
                            }
                        )
                    },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("perm_view_only"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("عرض فقط", style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { applyPermissionPreset(defaultNonePermissions()) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("perm_clear_all"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("إلغاء الكل", style = MaterialTheme.typography.labelMedium)
                }
            }

            val groupedSections = remember { AppSection.entries.groupBy { it.groupAr } }
            groupedSections.forEach { (groupTitle, sections) ->
                Text(
                    text = groupTitle,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 6.dp)
                )
                sections.forEach { sec ->
                    val perm = permissionsMap[sec.route] ?: SectionPermissionDto(sectionRoute = sec.route)
                    val isAdminUsersLocked = editingId == 1 && sec == AppSection.SETTINGS_USERS
                    val supported = sec.supportedActions()

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                        border = BorderStroke(
                            1.dp,
                            if (perm.canView) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !isAdminUsersLocked) {
                                        val nextView = !perm.canView
                                        val updated = if (nextView) {
                                            perm.copy(canView = true)
                                        } else {
                                            SectionPermissionDto(sectionRoute = sec.route)
                                        }
                                        permissionsMap = permissionsMap + (sec.route to updated)
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Checkbox(
                                        checked = perm.canView,
                                        onCheckedChange = if (isAdminUsersLocked) null else { checked ->
                                            val updated = if (checked) {
                                                perm.copy(canView = true)
                                            } else {
                                                SectionPermissionDto(sectionRoute = sec.route)
                                            }
                                            permissionsMap = permissionsMap + (sec.route to updated)
                                        },
                                        enabled = !isAdminUsersLocked
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = sec.titleAr,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Text(
                                    text = if (perm.canView) "عرض مفعّل" else "مخفي",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (perm.canView) CreditGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            val extraActions = supported.filter { it != PermissionAction.VIEW }
                            if (extraActions.isNotEmpty()) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    extraActions.forEach { action ->
                                        val isChecked = when (action) {
                                            PermissionAction.ADD -> perm.canAdd
                                            PermissionAction.EDIT -> perm.canEdit
                                            PermissionAction.DELETE -> perm.canDelete
                                            PermissionAction.POST -> perm.canPost
                                            PermissionAction.PRINT -> perm.canPrint
                                            PermissionAction.VIEW -> perm.canView
                                        }
                                        val lockedEdit = isAdminUsersLocked && action == PermissionAction.EDIT
                                        val toggleAction: (Boolean) -> Unit = { checked ->
                                            val updated = when (action) {
                                                PermissionAction.ADD -> perm.copy(canAdd = checked, canView = perm.canView || checked)
                                                PermissionAction.EDIT -> perm.copy(canEdit = checked, canView = perm.canView || checked)
                                                PermissionAction.DELETE -> perm.copy(canDelete = checked, canView = perm.canView || checked)
                                                PermissionAction.POST -> perm.copy(canPost = checked, canView = perm.canView || checked)
                                                PermissionAction.PRINT -> perm.copy(canPrint = checked, canView = perm.canView || checked)
                                                PermissionAction.VIEW -> perm.copy(canView = checked)
                                            }
                                            permissionsMap = permissionsMap + (sec.route to updated)
                                        }
                                        Row(
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable(enabled = !lockedEdit) { toggleAction(!isChecked) }
                                                .padding(end = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = isChecked,
                                                onCheckedChange = if (lockedEdit) null else toggleAction,
                                                enabled = !lockedEdit
                                            )
                                            Text(
                                                text = action.labelAr,
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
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
    var decimalPlaces by remember { mutableIntStateOf(2) }
    var rate by remember { mutableStateOf("1.0") }

    fun populate(c: CurrencyDto?) {
        editingId = c?.id ?: 0
        no = c?.no ?: 0
        code = c?.code ?: ""
        name = c?.name ?: ""
        symbol = c?.symbol ?: ""
        decimalPlaces = (c?.decimalPlaces ?: 2).coerceIn(0, 6)
        rate = c?.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: c?.exchangeRate?.toString() ?: "1.0"
    }

    HandleSelectionDirective(
        section = AppSection.SETTINGS_CURRENCIES,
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
            onNew = { vm.refreshNextNumbers(); populate(null); mode = ScreenMode.NEW },
            onEdit = if (selected != null) ({ populate(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (code.isNotBlank() && name.isNotBlank()) {
                    val cleanRate = com.example.util.MoneyMath.bdOrNull(rate.trim())
                        ?.takeIf { it > java.math.BigDecimal.ZERO }
                        ?: java.math.BigDecimal.ONE
                    vm.saveCurrency(
                        CurrencyDto(
                            id = editingId,
                            no = if (editingId > 0) no else 0,
                            code = code.trim().uppercase(),
                            name = name.trim(),
                            symbol = symbol.ifBlank { code },
                            decimalPlaces = decimalPlaces.coerceIn(0, 6),
                            exchangeRate = cleanRate.toDouble(),
                            isDefault = selected?.isDefault ?: false,
                            exchangeRateDecimal = cleanRate.stripTrailingZeros().toPlainString()
                        )
                    )
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null && selected.id > 1) ({ vm.deleteCurrency(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { c, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("${c.name} (${c.code})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("الرمز: ${c.symbol} • الخانات: ${c.decimalPlaces} • الصرف: ${c.exchangeRateDecimal ?: c.exchangeRate}", style = MaterialTheme.typography.bodySmall)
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
                        "رقم العملة" to selected.no.toString(),
                        "اسم العملة" to selected.name,
                        "الكود" to selected.code,
                        "الرمز" to selected.symbol,
                        "الخانات العشرية" to selected.decimalPlaces.toString(),
                        "سعر التحويل" to (selected.exchangeRateDecimal ?: selected.exchangeRate.toString()),
                        "افتراضية" to if (selected.isDefault) "نعم" else "لا"
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة عملة جديدة" else "تعديل بيانات العملة")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && no > 0) no.toString() else state.nextNumbers.currency.toString(),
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
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = rate, onValueChange = { rate = it }, label = "سعر التحويل", keyboardType = KeyboardType.Decimal, modifier = Modifier.weight(1.4f))
                AppDropdown(
                    label = "الخانات العشرية (0-6)",
                    selectedText = decimalPlaces.toString(),
                    options = listOf(0, 1, 2, 3, 4, 5, 6),
                    optionLabel = { "$it خانات" },
                    onSelect = { decimalPlaces = it },
                    modifier = Modifier.weight(1f)
                )
            }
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

    HandleSelectionDirective(
        section = AppSection.SETTINGS_BRANCHES,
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
            onNew = { vm.refreshNextNumbers(); populate(null); mode = ScreenMode.NEW },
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
                    value = if (editingId > 0 && no.isNotBlank()) no else state.nextNumbers.branch.toString(),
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
    val filtered = state.warehouses.filter {
        search.isBlank() || it.name.contains(search, true) || it.code.contains(search, true)
    }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var no by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var isActive by remember { mutableStateOf(true) }
    var branchId by remember { mutableIntStateOf(state.branches.firstOrNull()?.id ?: 1) }

    fun populate(w: WarehouseDto?) {
        editingId = w?.id ?: 0
        no = w?.no?.toString() ?: ""
        code = w?.code ?: ""
        name = w?.name ?: ""
        address = w?.address ?: ""
        description = w?.description ?: ""
        isActive = w?.isActive ?: true
        branchId = w?.branchId ?: (state.branches.firstOrNull()?.id ?: 1)
    }

    if (state.selectedWarehouseDetails != null) {
        val details = state.selectedWarehouseDetails!!
        BackHandler { vm.dismissWarehouseDetails() }
        Dialog(
            onDismissRequest = { vm.dismissWarehouseDetails() },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.94f).widthIn(max = 680.dp).heightIn(max = 620.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("أرصدة وحركات: ${details.warehouse.name}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("الرمز: ${details.warehouse.code.ifBlank { details.warehouse.no.toString() }} • القيمة: ${fmtMoney(details.warehouse.totalValuation)} ر.س", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { vm.dismissWarehouseDetails() }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                        }
                    }
                    SectionHeader("أرصدة الأصناف (${details.stockItems.size})")
                    if (details.stockItems.isEmpty()) {
                        Text("لا توجد أرصدة مسجلة في هذا المستودع.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        SubTableContainer(headers = listOf("الصنف" to 1.6f, "الكمية" to 0.8f, "التكلفة" to 0.8f, "القيمة" to 0.9f)) {
                            details.stockItems.take(20).forEach { item ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(item.productName, modifier = Modifier.weight(1.6f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                    Text(fmtMoney(item.quantity), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                    Text(fmtMoney(item.avgCostBase), modifier = Modifier.weight(0.8f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                    Text(fmtMoney(item.totalValue), modifier = Modifier.weight(0.9f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    SectionHeader("أحدث الحركات (${details.recentMovements.size})")
                    if (details.recentMovements.isEmpty()) {
                        Text("لا توجد حركات مسجلة.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        SubTableContainer(headers = listOf("التاريخ" to 1f, "الصنف" to 1.3f, "النوع" to 1f, "وارد/صادر" to 0.9f)) {
                            details.recentMovements.take(15).forEach { m ->
                                val delta = if (m.quantityBaseIn > 0) "+${fmtMoney(m.quantityBaseIn)}" else "-${fmtMoney(m.quantityBaseOut)}"
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(m.date, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                                    Text(m.productName, modifier = Modifier.weight(1.3f), style = MaterialTheme.typography.bodySmall)
                                    Text(m.movementType, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                                    Text(delta, modifier = Modifier.weight(0.9f), fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    HandleSelectionDirective(
        section = AppSection.SETTINGS_WAREHOUSES,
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
            onNew = { vm.refreshNextNumbers(); populate(null); mode = ScreenMode.NEW },
            onEdit = if (selected != null) ({ populate(selected); mode = ScreenMode.EDIT }) else null,
            onCancel = { mode = ScreenMode.VIEW },
            onSave = {
                if (name.isNotBlank()) {
                    vm.saveWarehouse(
                        WarehouseDto(
                            id = editingId,
                            no = if (editingId > 0) (no.toIntOrNull() ?: 0) else 0,
                            code = code.trim(),
                            name = name.trim(),
                            address = address.ifBlank { null },
                            description = description.ifBlank { null },
                            isActive = isActive,
                            branchId = branchId
                        )
                    )
                    mode = ScreenMode.VIEW
                }
            },
            onDelete = if (selected != null && selected.id > 1) ({ vm.deleteWarehouse(selected.id); mode = ScreenMode.VIEW }) else null
        ),
        itemCard = { w, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("${w.no} - ${w.name} (${w.code.ifBlank { "WH-${w.no}" }})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("الفرع: ${w.branchName ?: "الرئيسي"} • ${w.totalProducts} صنف • قيمة: ${fmtMoney(w.totalValuation)}", style = MaterialTheme.typography.bodySmall)
                }
                StatusBadge(if (w.isActive) "نشط" else "موقوف", w.isActive)
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر مستودعاً لعرض تفاصيله.")
            else {
                SectionHeader("تفاصيل المستودع") {
                    FilledTonalButton(
                        onClick = { vm.loadWarehouseDetails(selected.id) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("view_warehouse_details_button")
                    ) {
                        Icon(Icons.Filled.Inventory2, contentDescription = "أرصدة المستودع", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("أرصدة وحركات المستودع")
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم المستودع" to selected.no.toString(),
                        "رمز المستودع" to selected.code.ifBlank { "WH-${selected.no}" },
                        "اسم المستودع" to selected.name,
                        "الحالة" to if (selected.isActive) "نشط" else "موقوف",
                        "الفرع المرتبط" to (selected.branchName ?: "الرئيسي"),
                        "الموقع" to (selected.address ?: "-"),
                        "الوصف" to (selected.description ?: "-"),
                        "الأصناف / الكمية" to "${selected.totalProducts} صنف • ${fmtMoney(selected.totalQuantity)}",
                        "إجمالي التقييم المخزني" to "${fmtMoney(selected.totalValuation)} ر.س"
                    )
                )
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "إضافة مستودع جديد" else "تعديل بيانات المستودع")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(
                    value = if (editingId > 0 && no.isNotBlank()) no else state.nextNumbers.warehouse.toString(),
                    onValueChange = {},
                    readOnly = true,
                    enabled = false,
                    label = "رقم المستودع",
                    modifier = Modifier.weight(0.75f)
                )
                CompactTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = "الرمز (مثال WH-02)",
                    modifier = Modifier.weight(1f)
                )
                CompactTextField(value = name, onValueChange = { name = it }, label = "اسم المستودع *", modifier = Modifier.weight(1.6f))
            }
            AppDropdown(
                label = "الفرع المرتبط",
                selectedText = state.branches.firstOrNull { it.id == branchId }?.name ?: "الفرع الرئيسي",
                options = state.branches,
                optionLabel = { it.name },
                onSelect = { branchId = it.id }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CompactTextField(value = address, onValueChange = { address = it }, label = "الموقع / العنوان", modifier = Modifier.weight(1.4f))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(0.8f).padding(top = 14.dp)) {
                    Switch(checked = isActive, onCheckedChange = { isActive = it })
                    Spacer(Modifier.width(6.dp))
                    Text(if (isActive) "نشط" else "موقوف", style = MaterialTheme.typography.bodyMedium)
                }
            }
            CompactTextField(value = description, onValueChange = { description = it }, label = "الوصف والملاحظات", minLines = 2)
        }
    }
}
