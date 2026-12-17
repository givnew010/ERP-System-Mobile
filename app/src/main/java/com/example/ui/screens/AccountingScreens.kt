package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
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
import com.example.ui.hasPermission
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.MoneyMath
import com.example.util.PrintHelper

@Composable
fun ChartOfAccountsScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    val user = state.currentUser
    val canAdd = user?.hasPermission(AppSection.CHART_OF_ACCOUNTS, PermissionAction.ADD) ?: true
    val canEdit = user?.hasPermission(AppSection.CHART_OF_ACCOUNTS, PermissionAction.EDIT) ?: true
    val canDelete = user?.hasPermission(AppSection.CHART_OF_ACCOUNTS, PermissionAction.DELETE) ?: true
    val canPrint = user?.hasPermission(AppSection.CHART_OF_ACCOUNTS, PermissionAction.PRINT) ?: true

    var search by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf("الكل") }
    var activeFilter by remember { mutableStateOf("الكل") }
    val types = listOf("الكل", "ASSET", "LIABILITY", "REVENUE", "EXPENSE", "EQUITY")

    var editingAccount by remember { mutableStateOf<AccountSaveRequest?>(null) }
    var ledgerAccountId by remember { mutableStateOf<Int?>(null) }

    val filtered = remember(state.accounts, search, selectedType, activeFilter) {
        state.accounts.filter { a ->
            val matchText = search.isBlank() || a.name.contains(search, true) || a.code.contains(search, true)
            val matchType = selectedType == "الكل" || a.type == selectedType
            val matchActive = when (activeFilter) {
                "نشط" -> a.isActive
                "موقوف" -> !a.isActive
                else -> true
            }
            matchText && matchType && matchActive
        }
    }

    if (editingAccount != null) {
        AccountEditorDialog(
            initial = editingAccount!!,
            allAccounts = state.accounts,
            onDismiss = { editingAccount = null },
            onSave = { req ->
                vm.saveAccount(req)
                editingAccount = null
            }
        )
    }

    state.accountLedger?.let { ledger ->
        AccountLedgerDialog(
            ledger = ledger,
            canPrint = canPrint,
            onFilterDates = { from, to ->
                ledgerAccountId?.let { vm.loadAccountLedger(it, from, to) }
            },
            onPrint = {
                PrintHelper.printHtml(context, "كشف_حساب_${ledger.account.code}", PrintHelper.buildAccountLedgerHtml(ledger))
            },
            onDismiss = {
                ledgerAccountId = null
                vm.dismissAccountLedger()
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("الشجرة المحاسبية (${filtered.size})") {
            if (canAdd) {
                Button(
                    onClick = {
                        editingAccount = AccountSaveRequest(
                            code = "",
                            name = "",
                            type = "ASSET",
                            normalBalance = "DEBIT",
                            parentId = state.accounts.firstOrNull { !it.isLeaf }?.id,
                            isLeaf = true,
                            isActive = true
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("coa_add_account_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("حساب جديد")
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            CompactTextField(
                value = search,
                onValueChange = { search = it },
                label = "بحث برمز الحساب أو اسمه...",
                modifier = Modifier.weight(1.4f).testTag("coa_search_input")
            )
            AppDropdown(
                label = "الحالة",
                selectedText = activeFilter,
                options = listOf("الكل", "نشط", "موقوف"),
                optionLabel = { it },
                onSelect = { activeFilter = it },
                modifier = Modifier.weight(0.7f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            types.forEach { t ->
                FilterChip(
                    selected = selectedType == t,
                    onClick = { selectedType = t },
                    label = { Text(accountTypeAr(t)) }
                )
            }
        }

        if (filtered.isEmpty()) {
            EmptySelectionHint("لا توجد حسابات مطابقة للبحث أو التصفية الحالية.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(filtered, key = { it.id }) { acc ->
                    val isParent = !acc.isLeaf
                    val indent = (acc.level.coerceIn(0, 4) * 14).dp
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isParent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                        else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth().padding(start = indent)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(acc.code, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(acc.name, fontWeight = if (isParent) FontWeight.Bold else FontWeight.SemiBold)
                                            if (acc.isSystem) {
                                                Icon(Icons.Filled.Lock, contentDescription = "حساب نظام", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                        Text(
                                            "${accountTypeAr(acc.type)} • ${if (isParent) "حساب رئيسي تجميعي" else "حساب فرعي"}${acc.parentName?.let { " • يتبع: $it" } ?: ""}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text("${fmtMoney(acc.balance)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                                    StatusBadge(if (acc.isActive) "نشط" else "موقوف", acc.isActive)
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "مدين ${fmtMoney(acc.debitTotal)} | دائن ${fmtMoney(acc.creditTotal)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (acc.isLeaf) {
                                        TextButton(
                                            onClick = {
                                                ledgerAccountId = acc.id
                                                vm.loadAccountLedger(acc.id)
                                            },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                        ) {
                                            Icon(Icons.Filled.Visibility, contentDescription = "الأستاذ", modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("الأستاذ")
                                        }
                                    }
                                    if (canEdit) {
                                        IconButton(
                                            onClick = {
                                                editingAccount = AccountSaveRequest(
                                                    id = acc.id,
                                                    code = acc.code,
                                                    name = acc.name,
                                                    type = acc.type,
                                                    normalBalance = acc.normalBalance,
                                                    parentId = acc.parentId,
                                                    isLeaf = acc.isLeaf,
                                                    isActive = acc.isActive
                                                )
                                            },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(Icons.Filled.Edit, contentDescription = "تعديل الحساب", tint = MaterialTheme.colorScheme.primary)
                                        }
                                        if (!acc.isSystem) {
                                            IconButton(
                                                onClick = { vm.toggleAccountActive(acc.id) },
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    if (acc.isActive) Icons.Filled.Block else Icons.Filled.CheckCircle,
                                                    contentDescription = "تبديل الحالة",
                                                    tint = if (acc.isActive) MaterialTheme.colorScheme.error else CreditGreen
                                                )
                                            }
                                        }
                                    }
                                    if (canDelete && !acc.isSystem && acc.isLeaf) {
                                        IconButton(
                                            onClick = { vm.deleteAccount(acc.id) },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(Icons.Filled.Delete, contentDescription = "حذف الحساب", tint = MaterialTheme.colorScheme.error)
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
private fun AccountEditorDialog(
    initial: AccountSaveRequest,
    allAccounts: List<AccountDto>,
    onDismiss: () -> Unit,
    onSave: (AccountSaveRequest) -> Unit
) {
    var code by remember { mutableStateOf(initial.code) }
    var name by remember { mutableStateOf(initial.name) }
    var type by remember { mutableStateOf(initial.type) }
    var normalBalance by remember { mutableStateOf(initial.normalBalance) }
    var parentId by remember { mutableStateOf(initial.parentId) }
    var isLeaf by remember { mutableStateOf(initial.isLeaf) }
    var isActive by remember { mutableStateOf(initial.isActive) }
    var localError by remember { mutableStateOf<String?>(null) }

    val parentCandidates = remember(allAccounts, initial.id) {
        allAccounts.filter { !it.isLeaf && it.id != initial.id }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id > 0) "تعديل حساب #${initial.code}" else "إنشاء حساب جديد", fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(value = code, onValueChange = { code = it }, label = "رمز الحساب *")
                CompactTextField(value = name, onValueChange = { name = it }, label = "اسم الحساب *")
                AppDropdown(
                    label = "نوع الحساب",
                    selectedText = accountTypeAr(type),
                    options = listOf("ASSET", "LIABILITY", "EQUITY", "REVENUE", "EXPENSE"),
                    optionLabel = { accountTypeAr(it) },
                    onSelect = {
                        type = it
                        normalBalance = if (it == "ASSET" || it == "EXPENSE") "DEBIT" else "CREDIT"
                    }
                )
                AppDropdown(
                    label = "الحساب الأب (اختياري)",
                    selectedText = parentCandidates.firstOrNull { it.id == parentId }?.let { "${it.code} - ${it.name}" } ?: "بدون أب (جذر)",
                    options = listOf<Int?>(null) + parentCandidates.map { it.id },
                    optionLabel = { pid ->
                        if (pid == null) "بدون أب (جذر)"
                        else parentCandidates.firstOrNull { it.id == pid }?.let { "${it.code} - ${it.name}" } ?: ""
                    },
                    onSelect = { pid ->
                        parentId = pid
                        parentCandidates.firstOrNull { it.id == pid }?.let {
                            type = it.type
                            normalBalance = it.normalBalance
                        }
                    }
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("حساب فرعي (يقبل الترحيل)")
                    Switch(checked = isLeaf, onCheckedChange = { isLeaf = it })
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("الحساب نشط")
                    Switch(checked = isActive, onCheckedChange = { isActive = it })
                }
                localError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (code.isBlank() || name.isBlank()) {
                    localError = "يرجى إدخال رمز الحساب واسمه"
                } else {
                    onSave(
                        initial.copy(
                            code = code.trim(),
                            name = name.trim(),
                            type = type,
                            normalBalance = normalBalance,
                            parentId = parentId,
                            isLeaf = isLeaf,
                            isActive = isActive
                        )
                    )
                }
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

@Composable
private fun AccountLedgerDialog(
    ledger: AccountLedgerDto,
    canPrint: Boolean,
    onFilterDates: (String, String) -> Unit,
    onPrint: () -> Unit,
    onDismiss: () -> Unit
) {
    var fromDate by remember { mutableStateOf("") }
    var toDate by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.88f),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "دفتر الأستاذ: ${ledger.account.code} - ${ledger.account.name}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (canPrint) {
                        IconButton(onClick = onPrint, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Filled.Print, contentDescription = "طباعة كشف الحساب")
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                    CompactDateTimeField(fromDate, { fromDate = it }, "من تاريخ", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                    CompactDateTimeField(toDate, { toDate = it }, "إلى تاريخ", includeTime = false, allowClear = true, modifier = Modifier.weight(1f))
                    Button(
                        onClick = { onFilterDates(fromDate, toDate) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("تطبيق") }
                }

                DetailInfoCard(
                    listOf(
                        "الرصيد السابق" to "${fmtMoney(ledger.openingBalance)} ر.س",
                        "مدين / دائن الفترة" to "${fmtMoney(ledger.totalDebit)} / ${fmtMoney(ledger.totalCredit)}",
                        "الرصيد الختامي" to "${fmtMoney(ledger.closingBalance)} ر.س"
                    )
                )

                if (ledger.lines.isEmpty()) {
                    EmptySelectionHint("لا توجد حركات مرحلة في النطاق المحدد.")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                        items(ledger.lines, key = { it.lineId }) { l ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("قيد #${l.entryNo}: ${l.description}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                        Text("${l.date} • ${l.sourceType}${l.note?.let { " • $it" } ?: ""}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        if (l.debit > 0) Text("+مدين ${fmtMoney(l.debit)}", color = DebitCrimson, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                        if (l.credit > 0) Text("-دائن ${fmtMoney(l.credit)}", color = CreditGreen, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                        Text("رصيد: ${fmtMoney(l.runningBalance)}", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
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
fun JournalEntriesScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val context = LocalContext.current
    val user = state.currentUser
    val canAdd = user?.hasPermission(AppSection.JOURNAL_ENTRIES, PermissionAction.ADD) ?: true
    val canEdit = user?.hasPermission(AppSection.JOURNAL_ENTRIES, PermissionAction.EDIT) ?: true
    val canDelete = user?.hasPermission(AppSection.JOURNAL_ENTRIES, PermissionAction.DELETE) ?: true
    val canPost = user?.hasPermission(AppSection.JOURNAL_ENTRIES, PermissionAction.POST) ?: true
    val canPrint = user?.hasPermission(AppSection.JOURNAL_ENTRIES, PermissionAction.PRINT) ?: true

    var tab by remember { mutableIntStateOf(0) }
    var statusFilter by remember { mutableStateOf("الكل") }
    var editingJe by remember { mutableStateOf<JournalEntrySaveRequest?>(null) }
    var reversingJe by remember { mutableStateOf<JournalEntryDto?>(null) }

    if (editingJe != null) {
        ManualJournalEntryDialog(
            initial = editingJe!!,
            accounts = state.accounts.filter { it.isLeaf && it.isActive },
            currencies = state.currencies,
            onDismiss = { editingJe = null },
            onSave = { req ->
                vm.saveJournalEntry(req)
                editingJe = null
            }
        )
    }

    reversingJe?.let { target ->
        ReversalConfirmDialog(
            title = "عكس قيد اليومية #${if (target.entryNo > 0) target.entryNo else target.id}",
            onDismiss = { reversingJe = null },
            onConfirm = { date, reason ->
                vm.reverseJournalEntry(target.id, ReversalRequest(date = date, reason = reason))
                reversingJe = null
            }
        )
    }

    val filteredEntries = remember(state.journalEntries, statusFilter) {
        state.journalEntries.filter { je ->
            when (statusFilter) {
                "مسودة" -> je.status == "draft"
                "مرحل" -> je.status == "posted"
                "معكوس" -> je.status == "reversed" || je.reversedById != null
                else -> true
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("قيود اليومية (${state.journalEntries.size})") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("حركة المخزون (${state.stockMovements.size})") })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("سجل المراجعة (${state.auditLogs.size})") })
        }

        when (tab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("الكل", "مسودة", "مرحل", "معكوس").forEach { s ->
                            FilterChip(selected = statusFilter == s, onClick = { statusFilter = s }, label = { Text(s) })
                        }
                    }
                    if (canAdd) {
                        Button(
                            onClick = {
                                val defCurr = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
                                val leaf = state.accounts.filter { it.isLeaf && it.isActive }
                                val firstId = leaf.firstOrNull()?.id ?: 0
                                val secondId = leaf.drop(1).firstOrNull()?.id ?: firstId
                                editingJe = JournalEntrySaveRequest(
                                    date = currentDateTimeString(includeTime = false),
                                    description = "",
                                    currencyId = defCurr?.id ?: 1,
                                    exchangeRate = 1.0,
                                    lines = listOf(
                                        JournalLineDto(accountId = firstId, debit = 0.0, credit = 0.0),
                                        JournalLineDto(accountId = secondId, debit = 0.0, credit = 0.0)
                                    )
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("je_new_manual_button")
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("قيد يدوي")
                        }
                    }
                }

                if (filteredEntries.isEmpty()) {
                    EmptySelectionHint("لا توجد قيود يومية مطابقة.")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                        items(filteredEntries, key = { it.id }) { je ->
                            val statusText = when {
                                je.status == "reversed" || je.reversedById != null -> "معكوس"
                                je.status == "posted" -> "مرحل"
                                else -> "مسودة"
                            }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "قيد #${if (je.entryNo > 0) je.entryNo else je.id}: ${je.description}",
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                "${je.date} • المصدر: ${je.sourceType}${je.referenceNo?.let { " • مرجع: $it" } ?: ""}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                        StatusBadge(statusText, je.status == "posted" && je.reversedById == null)
                                    }
                                    HorizontalDivider()
                                    je.lines.forEach { line ->
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("${line.accountCode} - ${line.accountName}", modifier = Modifier.weight(1.5f), style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                if (line.debit > 0) "مدين ${fmtMoney(line.debit)}" else "",
                                                color = DebitCrimson,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                if (line.credit > 0) "دائن ${fmtMoney(line.credit)}" else "",
                                                color = CreditGreen,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        if (canPrint) {
                                            IconButton(
                                                onClick = {
                                                    PrintHelper.printHtml(context, "قيد_${je.id}", PrintHelper.buildJournalEntryHtml(je))
                                                },
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(Icons.Filled.Print, contentDescription = "طباعة القيد")
                                            }
                                        }
                                        if (je.status == "draft" && je.sourceType == "MANUAL") {
                                            if (canEdit) {
                                                TextButton(
                                                    onClick = {
                                                        editingJe = JournalEntrySaveRequest(
                                                            id = je.id,
                                                            date = je.date,
                                                            description = je.description,
                                                            referenceNo = je.referenceNo,
                                                            currencyId = je.currencyId,
                                                            exchangeRate = je.exchangeRate,
                                                            branchId = je.branchId,
                                                            lines = je.lines,
                                                            exchangeRateDecimal = je.exchangeRateDecimal
                                                        )
                                                    },
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                                ) { Text("تعديل") }
                                            }
                                            if (canPost) {
                                                TextButton(
                                                    onClick = { vm.postJournalEntry(je.id) },
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                                ) { Text("ترحيل", color = CreditGreen, fontWeight = FontWeight.Bold) }
                                            }
                                            if (canDelete) {
                                                IconButton(
                                                    onClick = { vm.deleteJournalEntry(je.id) },
                                                    modifier = Modifier.size(48.dp)
                                                ) {
                                                    Icon(Icons.Filled.Delete, contentDescription = "حذف المسودة", tint = MaterialTheme.colorScheme.error)
                                                }
                                            }
                                        } else if (je.status == "posted" && je.reversedById == null && je.sourceType != "REVERSAL" && canPost) {
                                            TextButton(
                                                onClick = { reversingJe = je },
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                            ) {
                                                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("عكس القيد", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            1 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(state.stockMovements) { sm ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sm.productName, fontWeight = FontWeight.Bold)
                                Text("${sm.date} • ${sm.warehouseName} • ${sm.note ?: sm.movementType}", style = MaterialTheme.typography.bodySmall)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                if (sm.quantityBaseIn > 0) Text("+${fmtMoney(sm.quantityBaseIn)} وارد", color = CreditGreen, fontWeight = FontWeight.Bold, fontFamily = JetBrainsMonoFontFamily)
                                if (sm.quantityBaseOut > 0) Text("-${fmtMoney(sm.quantityBaseOut)} صادر", color = DebitCrimson, fontWeight = FontWeight.Bold, fontFamily = JetBrainsMonoFontFamily)
                                Text("الرصيد بعد: ${fmtMoney(sm.afterQtyBase)}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(state.auditLogs) { log ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(log.summary, fontWeight = FontWeight.SemiBold)
                                Text("${log.tableName} • ${log.userName} • ${log.createdAt}", style = MaterialTheme.typography.bodySmall)
                            }
                            StatusBadge(log.action, log.action == "POST" || log.action == "CREATE")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ManualJournalEntryDialog(
    initial: JournalEntrySaveRequest,
    accounts: List<AccountDto>,
    currencies: List<CurrencyDto>,
    onDismiss: () -> Unit,
    onSave: (JournalEntrySaveRequest) -> Unit
) {
    var date by remember { mutableStateOf(initial.date) }
    var description by remember { mutableStateOf(initial.description) }
    var referenceNo by remember { mutableStateOf(initial.referenceNo ?: "") }
    var currencyId by remember { mutableIntStateOf(initial.currencyId) }
    var exchangeRateStr by remember { mutableStateOf(initial.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: initial.exchangeRate.toString()) }
    var lines by remember { mutableStateOf(initial.lines) }
    var localError by remember { mutableStateOf<String?>(null) }

    val totalDebitBd = MoneyMath.sumBd(lines.map { MoneyMath.resolveDtoDecimal(it.debit, it.debitDecimal) }, 2)
    val totalCreditBd = MoneyMath.sumBd(lines.map { MoneyMath.resolveDtoDecimal(it.credit, it.creditDecimal) }, 2)
    val totalDebit = totalDebitBd.toDouble()
    val totalCredit = totalCreditBd.toDouble()
    val balanced = MoneyMath.areBalanced(totalDebitBd, totalCreditBd) && MoneyMath.isPositive(totalDebitBd)
    val selCurrency = currencies.firstOrNull { it.id == currencyId }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.9f),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(if (initial.id > 0) "تعديل مسودة قيد يومية" else "قيد يومية يدوي جديد", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "إغلاق") }
                }

                Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactDateTimeField(date, { date = it }, "التاريخ", includeTime = false, modifier = Modifier.weight(1f))
                        CompactTextField(referenceNo, { referenceNo = it }, "المرجع (اختياري)", modifier = Modifier.weight(1f))
                    }
                    CompactTextField(description, { description = it }, "البيان / الوصف *")
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppDropdown(
                            label = "العملة",
                            selectedText = selCurrency?.code ?: "SAR",
                            options = currencies,
                            optionLabel = { "${it.name} (${it.code})" },
                            onSelect = {
                                currencyId = it.id
                                exchangeRateStr = if (it.isDefault) "1.0" else (it.exchangeRateDecimal?.takeIf { s -> s.isNotBlank() } ?: it.exchangeRate.toString())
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
                            modifier = Modifier.weight(0.8f)
                        )
                    }

                    SectionHeader("سطور القيد (${lines.size})") {
                        OutlinedButton(
                            onClick = {
                                val nextAcc = accounts.firstOrNull()?.id ?: 0
                                lines = lines + JournalLineDto(accountId = nextAcc, debit = 0.0, credit = 0.0)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("+ سطر") }
                    }

                    lines.forEachIndexed { idx, row ->
                        val accObj = accounts.firstOrNull { it.id == row.accountId }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    SearchableDropdown(
                                        label = "الحساب #${idx + 1}",
                                        selectedText = accObj?.let { "${it.code} - ${it.name}" } ?: "اختر الحساب",
                                        options = accounts,
                                        optionLabel = { "${it.code} - ${it.name}" },
                                        optionSubLabel = { accountTypeAr(it.type) },
                                        searchMatcher = { a, q -> a.code.contains(q, true) || a.name.contains(q, true) },
                                        onSelect = { a ->
                                            lines = lines.toMutableList().also { it[idx] = row.copy(accountId = a.id, accountCode = a.code, accountName = a.name) }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (lines.size > 2) {
                                        IconButton(onClick = { lines = lines.filterIndexed { i, _ -> i != idx } }, modifier = Modifier.size(48.dp)) {
                                            Icon(Icons.Filled.Delete, contentDescription = "حذف السطر", tint = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val curDebitBd = MoneyMath.resolveDtoDecimal(row.debit, row.debitDecimal)
                                    val curCreditBd = MoneyMath.resolveDtoDecimal(row.credit, row.creditDecimal)
                                    CompactTextField(
                                        value = row.debitDecimal?.takeIf {
                                            it.isNotBlank() && it != "0" && it != "0.0" && it != "0.00"
                                        } ?: if (curDebitBd.compareTo(java.math.BigDecimal.ZERO) == 0) "" else curDebitBd.stripTrailingZeros().toPlainString(),
                                        onValueChange = { v ->
                                            val clean = v.trim()
                                            val bd = MoneyMath.bdOrNull(clean)
                                            val num = bd?.toDouble() ?: 0.0
                                            val hasPos = bd != null && bd.compareTo(java.math.BigDecimal.ZERO) > 0
                                            lines = lines.toMutableList().also {
                                                it[idx] = row.copy(
                                                    debit = num,
                                                    debitDecimal = clean.ifBlank { "0" },
                                                    credit = if (hasPos) 0.0 else row.credit,
                                                    creditDecimal = if (hasPos) "0" else row.creditDecimal
                                                )
                                            }
                                        },
                                        label = "مدين",
                                        keyboardType = KeyboardType.Decimal,
                                        modifier = Modifier.weight(1f)
                                    )
                                    CompactTextField(
                                        value = row.creditDecimal?.takeIf {
                                            it.isNotBlank() && it != "0" && it != "0.0" && it != "0.00"
                                        } ?: if (curCreditBd.compareTo(java.math.BigDecimal.ZERO) == 0) "" else curCreditBd.stripTrailingZeros().toPlainString(),
                                        onValueChange = { v ->
                                            val clean = v.trim()
                                            val bd = MoneyMath.bdOrNull(clean)
                                            val num = bd?.toDouble() ?: 0.0
                                            val hasPos = bd != null && bd.compareTo(java.math.BigDecimal.ZERO) > 0
                                            lines = lines.toMutableList().also {
                                                it[idx] = row.copy(
                                                    credit = num,
                                                    creditDecimal = clean.ifBlank { "0" },
                                                    debit = if (hasPos) 0.0 else row.debit,
                                                    debitDecimal = if (hasPos) "0" else row.debitDecimal
                                                )
                                            }
                                        },
                                        label = "دائن",
                                        keyboardType = KeyboardType.Decimal,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                CompactTextField(
                                    value = row.note ?: "",
                                    onValueChange = { v -> lines = lines.toMutableList().also { it[idx] = row.copy(note = v.ifBlank { null }) } },
                                    label = "بيان السطر"
                                )
                            }
                        }
                    }

                    DetailInfoCard(
                        listOf(
                            "إجمالي المدين" to fmtMoney(totalDebit),
                            "إجمالي الدائن" to fmtMoney(totalCredit),
                            "حالة التوازن" to if (balanced) "متوازن وجاهز للترحيل" else "غير متوازن"
                        )
                    )
                    localError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onDismiss, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (description.isBlank()) {
                                localError = "وصف القيد مطلوب"
                            } else if (lines.size < 2 || lines.any { it.accountId <= 0 }) {
                                localError = "يجب تحديد حسابين صحيحين على الأقل"
                            } else {
                                val fxBd = MoneyMath.bdOrNull(exchangeRateStr) ?: java.math.BigDecimal.ONE
                                onSave(
                                    initial.copy(
                                        date = date,
                                        description = description.trim(),
                                        referenceNo = referenceNo.trim().ifBlank { null },
                                        currencyId = currencyId,
                                        exchangeRate = fxBd.toDouble(),
                                        exchangeRateDecimal = exchangeRateStr.trim().ifBlank { null },
                                        lines = lines
                                    )
                                )
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("حفظ المسودة") }
                }
            }
        }
    }
}

@Composable
fun ReversalConfirmDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (date: String?, reason: String?) -> Unit
) {
    var date by remember { mutableStateOf(currentDateTimeString(includeTime = false)) }
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("سيتم إنشاء قيد عكسي مرحّل بتاريخ العكس مع الحفاظ على السجل التاريخي الأصلي.", style = MaterialTheme.typography.bodySmall)
                CompactDateTimeField(date, { date = it }, "تاريخ العكس", includeTime = false)
                CompactTextField(reason, { reason = it }, "سبب العكس *", minLines = 2)
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(date.ifBlank { null }, reason.trim().ifBlank { "عكس تشغيلي" }) },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) { Text("تأكيد العكس") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

fun accountTypeAr(type: String): String = when (type) {
    "ASSET" -> "الأصول"
    "LIABILITY" -> "الخصوم"
    "REVENUE" -> "الإيرادات"
    "EXPENSE" -> "المصاريف"
    "EQUITY" -> "حقوق الملكية"
    else -> "الكل"
}

