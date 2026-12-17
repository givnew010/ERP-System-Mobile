package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.MoneyMath

@Composable
fun OpeningBalancesScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val canPost = state.currentUser?.hasPermission(AppSection.OPENING_BALANCES, PermissionAction.POST) ?: true
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("الكل") }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ScreenMode.VIEW) }
    var reversingTarget by remember { mutableStateOf<OpeningBalanceBatchDto?>(null) }

    val leafAccounts = remember(state.accounts) { state.accounts.filter { it.isLeaf && it.isActive } }
    val cashAccounts = remember(leafAccounts) { leafAccounts.filter { it.type == "ASSET" } }
    val filtered = remember(state.openingBalances, search, filter) {
        state.openingBalances.filter { b ->
            val matchText = search.isBlank() || b.no.toString().contains(search) || b.effectiveDate.contains(search)
            val matchFilter = when (filter) {
                "مسودة" -> b.status == "draft"
                "مرحل" -> b.status == "posted"
                "معكوس" -> b.status == "reversed"
                else -> true
            }
            matchText && matchFilter
        }
    }
    val selected = filtered.getOrNull(selectedIdx)

    var editingId by remember { mutableIntStateOf(0) }
    var batchNo by remember { mutableIntStateOf(0) }
    var effectiveDate by remember { mutableStateOf(currentDateTimeString(includeTime = false)) }
    var fiscalYearId by remember { mutableStateOf(state.fiscalYears.firstOrNull { it.status == "open" }?.id) }
    var autoOffsetEquity by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf("") }
    var lines by remember { mutableStateOf<List<OpeningBalanceLineDto>>(emptyList()) }

    fun prepareNew() {
        editingId = 0; batchNo = 0; effectiveDate = currentDateTimeString(includeTime = false)
        fiscalYearId = state.fiscalYears.firstOrNull { it.status == "open" }?.id
        autoOffsetEquity = true; note = ""
        val defCurr = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
        val firstAcc = leafAccounts.firstOrNull()
        lines = if (firstAcc != null) listOf(
            OpeningBalanceLineDto(
                targetType = "ACCOUNT",
                accountId = firstAcc.id,
                accountCode = firstAcc.code,
                accountName = firstAcc.name,
                currencyId = defCurr?.id ?: 1,
                currencyCode = defCurr?.code ?: "SAR",
                exchangeRate = 1.0
            )
        ) else emptyList()
    }

    fun populateForm(b: OpeningBalanceBatchDto) {
        editingId = b.id; batchNo = b.no; effectiveDate = b.effectiveDate
        fiscalYearId = b.fiscalYearId; autoOffsetEquity = b.autoOffsetEquity
        note = b.note ?: ""; lines = b.lines
    }

    HandleSelectionDirective(
        section = AppSection.OPENING_BALANCES,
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
            title = "عكس دفعة الأرصدة الافتتاحية #${target.no}",
            onDismiss = { reversingTarget = null },
            onConfirm = { d, r ->
                vm.reverseOpeningBalance(target.id, ReversalRequest(d, r))
                reversingTarget = null
            }
        )
    }

    val totalDebitBase = MoneyMath.sumBd(
        lines.map {
            MoneyMath.toBase(
                MoneyMath.resolveDtoDecimal(it.debitForeign, it.debitForeignDecimal),
                MoneyMath.resolveExchangeRateDecimal(it.exchangeRate, it.exchangeRateDecimal)
            )
        },
        2
    ).toDouble()
    val totalCreditBase = MoneyMath.sumBd(
        lines.map {
            MoneyMath.toBase(
                MoneyMath.resolveDtoDecimal(it.creditForeign, it.creditForeignDecimal),
                MoneyMath.resolveExchangeRateDecimal(it.exchangeRate, it.exchangeRateDecimal)
            )
        },
        2
    ).toDouble()

    MasterDetailScreen(
        title = "الأرصدة الافتتاحية",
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
            onSave = if (lines.isNotEmpty()) ({
                vm.saveOpeningBalance(
                    OpeningBalanceBatchDto(
                        id = editingId,
                        no = if (editingId > 0) batchNo else 0,
                        effectiveDate = effectiveDate,
                        fiscalYearId = fiscalYearId,
                        autoOffsetEquity = autoOffsetEquity,
                        note = note.trim().ifBlank { null },
                        lines = lines
                    )
                )
                mode = ScreenMode.VIEW
            }) else null,
            onPost = if (selected != null && selected.status == "draft") ({ vm.postOpeningBalance(selected.id) }) else null,
            onDelete = if (selected != null && selected.status == "draft") ({ vm.deleteOpeningBalance(selected.id) }) else null
        ),
        itemCard = { b, _ ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("دفعة افتتاحية #${b.no}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    Text("${b.effectiveDate} • ${b.lines.size} سطور", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("مدين: ${fmtMoney(b.totalDebitBase)}", fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.labelSmall)
                    StatusBadge(
                        when (b.status) { "posted" -> "مرحّل"; "reversed" -> "معكوس"; else -> "مسودة" },
                        b.status == "posted"
                    )
                }
            }
        }
    ) {
        if (mode == ScreenMode.VIEW) {
            if (selected == null) EmptySelectionHint("اختر دفعة أرصدة افتتاحية أو اضغط جديد.")
            else {
                SectionHeader("تفاصيل الدفعة الافتتاحية #${selected.no}") {
                    if (selected.status == "posted" && canPost) {
                        OutlinedButton(onClick = { reversingTarget = selected }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("عكس الدفعة", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                DetailInfoCard(
                    listOf(
                        "رقم الدفعة" to "#${selected.no}",
                        "تاريخ السريان" to selected.effectiveDate,
                        "موازنة تلقائية (5103)" to if (selected.autoOffsetEquity) "نعم" else "لا (متوازن يدوياً)",
                        "إجمالي المدين / الدائن (أساس)" to "${fmtMoney(selected.totalDebitBase)} / ${fmtMoney(selected.totalCreditBase)}",
                        "ملاحظات" to (selected.note ?: "-")
                    )
                )
                SubTableContainer(headers = listOf("البند" to 1.6f, "المدين (أساس)" to 1f, "الدائن (أساس)" to 1f)) {
                    selected.lines.forEach { l ->
                        val title = l.customerName ?: l.supplierName ?: "${l.accountCode} - ${l.accountName}"
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(title, modifier = Modifier.weight(1.6f), style = MaterialTheme.typography.bodySmall)
                            Text(fmtMoney(l.debitBase), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, color = DebitCrimson, style = MaterialTheme.typography.bodySmall)
                            Text(fmtMoney(l.creditBase), modifier = Modifier.weight(1f), fontFamily = JetBrainsMonoFontFamily, color = CreditGreen, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        } else {
            SectionHeader(if (mode == ScreenMode.NEW) "دفعة أرصدة افتتاحية جديدة" else "تعديل الدفعة #$batchNo")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactDateTimeField(effectiveDate, { effectiveDate = it }, "تاريخ السريان", includeTime = false, modifier = Modifier.weight(1f))
                AppDropdown(
                    label = "السنة المالية",
                    selectedText = state.fiscalYears.firstOrNull { it.id == fiscalYearId }?.name ?: "تلقائي",
                    options = listOf<Int?>(null) + state.fiscalYears.map { it.id },
                    optionLabel = { fid ->
                        if (fid == null) "تحديد تلقائي حسب التاريخ"
                        else state.fiscalYears.firstOrNull { it.id == fid }?.name ?: ""
                    },
                    onSelect = { fiscalYearId = it },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("موازنة الفارق تلقائياً بحساب الأرصدة الافتتاحية (5103)")
                Switch(checked = autoOffsetEquity, onCheckedChange = { autoOffsetEquity = it })
            }
            SectionHeader("السطور (${lines.size})") {
                OutlinedButton(
                    onClick = {
                        val defCurr = state.currencies.firstOrNull { it.isDefault } ?: state.currencies.firstOrNull()
                        val acc = leafAccounts.firstOrNull() ?: return@OutlinedButton
                        lines = lines + OpeningBalanceLineDto(
                            targetType = "ACCOUNT",
                            accountId = acc.id,
                            accountCode = acc.code,
                            accountName = acc.name,
                            currencyId = defCurr?.id ?: 1,
                            currencyCode = defCurr?.code ?: "SAR",
                            exchangeRate = 1.0
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("+ بند") }
            }

            lines.forEachIndexed { idx, row ->
                val selCurr = state.currencies.firstOrNull { it.id == row.currencyId }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            AppDropdown(
                                label = "نوع البند #${idx + 1}",
                                selectedText = targetTypeAr(row.targetType),
                                options = listOf("ACCOUNT", "CUSTOMER", "SUPPLIER", "CASH_BANK"),
                                optionLabel = { targetTypeAr(it) },
                                onSelect = { t ->
                                    val defAcc = if (t == "CASH_BANK") cashAccounts.firstOrNull() else leafAccounts.firstOrNull()
                                    lines = lines.toMutableList().also {
                                        it[idx] = row.copy(
                                            targetType = t,
                                            accountId = defAcc?.id ?: row.accountId,
                                            accountCode = defAcc?.code ?: "",
                                            accountName = defAcc?.name ?: "",
                                            customerId = if (t == "CUSTOMER") state.customers.firstOrNull()?.id else null,
                                            supplierId = if (t == "SUPPLIER") state.suppliers.firstOrNull()?.id else null
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            if (lines.size > 1) {
                                IconButton(onClick = { lines = lines.filterIndexed { i, _ -> i != idx } }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Filled.Delete, contentDescription = "حذف", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }

                        when (row.targetType) {
                            "CUSTOMER" -> SearchableDropdown(
                                label = "العميل",
                                selectedText = state.customers.firstOrNull { it.id == row.customerId }?.name ?: "اختر العميل",
                                options = state.customers,
                                optionLabel = { it.name },
                                onSelect = { c ->
                                    val arAcc = leafAccounts.firstOrNull { it.systemKey == "AR" } ?: leafAccounts.firstOrNull()
                                    lines = lines.toMutableList().also {
                                        it[idx] = row.copy(customerId = c.id, customerName = c.name, accountId = arAcc?.id ?: row.accountId)
                                    }
                                }
                            )
                            "SUPPLIER" -> SearchableDropdown(
                                label = "المورد",
                                selectedText = state.suppliers.firstOrNull { it.id == row.supplierId }?.name ?: "اختر المورد",
                                options = state.suppliers,
                                optionLabel = { it.name },
                                onSelect = { s ->
                                    val apAcc = leafAccounts.firstOrNull { it.systemKey == "AP" } ?: leafAccounts.firstOrNull()
                                    lines = lines.toMutableList().also {
                                        it[idx] = row.copy(supplierId = s.id, supplierName = s.name, accountId = apAcc?.id ?: row.accountId)
                                    }
                                }
                            )
                            else -> {
                                val pool = if (row.targetType == "CASH_BANK") cashAccounts else leafAccounts
                                SearchableDropdown(
                                    label = if (row.targetType == "CASH_BANK") "حساب الصندوق / البنك" else "الحساب",
                                    selectedText = pool.firstOrNull { it.id == row.accountId }?.let { "${it.code} - ${it.name}" } ?: "اختر الحساب",
                                    options = pool,
                                    optionLabel = { "${it.code} - ${it.name}" },
                                    onSelect = { a ->
                                        lines = lines.toMutableList().also {
                                            it[idx] = row.copy(accountId = a.id, accountCode = a.code, accountName = a.name)
                                        }
                                    }
                                )
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AppDropdown(
                                label = "العملة",
                                selectedText = selCurr?.code ?: "SAR",
                                options = state.currencies,
                                optionLabel = { it.code },
                                onSelect = { c ->
                                    val rateStr = if (c.isDefault) "1" else (c.exchangeRateDecimal?.takeIf { s -> s.isNotBlank() } ?: c.exchangeRate.toString())
                                    val rateBd = MoneyMath.bdOrNull(rateStr) ?: java.math.BigDecimal.ONE
                                    lines = lines.toMutableList().also {
                                        it[idx] = row.copy(
                                            currencyId = c.id,
                                            currencyCode = c.code,
                                            exchangeRate = rateBd.toDouble(),
                                            exchangeRateDecimal = rateStr,
                                            debitBaseDecimal = null,
                                            creditBaseDecimal = null
                                        )
                                    }
                                },
                                modifier = Modifier.weight(0.9f)
                            )
                            val curRateBd = MoneyMath.resolveExchangeRateDecimal(row.exchangeRate, row.exchangeRateDecimal)
                            val curDebBd = MoneyMath.resolveDtoDecimal(row.debitForeign, row.debitForeignDecimal)
                            val curCredBd = MoneyMath.resolveDtoDecimal(row.creditForeign, row.creditForeignDecimal)
                            CompactTextField(
                                value = row.exchangeRateDecimal?.takeIf { it.isNotBlank() } ?: curRateBd.stripTrailingZeros().toPlainString(),
                                onValueChange = { v ->
                                    val clean = v.trim()
                                    val bd = MoneyMath.bdOrNull(clean)
                                    lines = lines.toMutableList().also {
                                        it[idx] = row.copy(
                                            exchangeRate = bd?.toDouble() ?: 1.0,
                                            exchangeRateDecimal = clean.ifBlank { "1" },
                                            debitBaseDecimal = null,
                                            creditBaseDecimal = null
                                        )
                                    }
                                },
                                enabled = selCurr?.isDefault != true,
                                readOnly = selCurr?.isDefault == true,
                                label = "الصرف",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(0.75f)
                            )
                            CompactTextField(
                                value = row.debitForeignDecimal?.takeIf {
                                    it.isNotBlank() && it != "0" && it != "0.0" && it != "0.00"
                                } ?: if (curDebBd.compareTo(java.math.BigDecimal.ZERO) == 0) "" else curDebBd.stripTrailingZeros().toPlainString(),
                                onValueChange = { v ->
                                    val clean = v.trim()
                                    val bd = MoneyMath.bdOrNull(clean)
                                    val num = bd?.toDouble() ?: 0.0
                                    val hasPos = bd != null && bd.compareTo(java.math.BigDecimal.ZERO) > 0
                                    lines = lines.toMutableList().also {
                                        it[idx] = row.copy(
                                            debitForeign = num,
                                            debitForeignDecimal = clean.ifBlank { "0" },
                                            creditForeign = if (hasPos) 0.0 else row.creditForeign,
                                            creditForeignDecimal = if (hasPos) "0" else row.creditForeignDecimal,
                                            debitBaseDecimal = null,
                                            creditBaseDecimal = null
                                        )
                                    }
                                },
                                label = "مدين",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f)
                            )
                            CompactTextField(
                                value = row.creditForeignDecimal?.takeIf {
                                    it.isNotBlank() && it != "0" && it != "0.0" && it != "0.00"
                                } ?: if (curCredBd.compareTo(java.math.BigDecimal.ZERO) == 0) "" else curCredBd.stripTrailingZeros().toPlainString(),
                                onValueChange = { v ->
                                    val clean = v.trim()
                                    val bd = MoneyMath.bdOrNull(clean)
                                    val num = bd?.toDouble() ?: 0.0
                                    val hasPos = bd != null && bd.compareTo(java.math.BigDecimal.ZERO) > 0
                                    lines = lines.toMutableList().also {
                                        it[idx] = row.copy(
                                            creditForeign = num,
                                            creditForeignDecimal = clean.ifBlank { "0" },
                                            debitForeign = if (hasPos) 0.0 else row.debitForeign,
                                            debitForeignDecimal = if (hasPos) "0" else row.debitForeignDecimal,
                                            debitBaseDecimal = null,
                                            creditBaseDecimal = null
                                        )
                                    }
                                },
                                label = "دائن",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
            DetailInfoCard(
                listOf(
                    "إجمالي المدين (أساس)" to fmtMoney(totalDebitBase),
                    "إجمالي الدائن (أساس)" to fmtMoney(totalCreditBase)
                )
            )
            CompactTextField(note, { note = it }, "ملاحظات", minLines = 2)
        }
    }
}

@Composable
fun FiscalPeriodsScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val user = state.currentUser
    val canAdd = user?.hasPermission(AppSection.FISCAL_PERIODS, PermissionAction.ADD) ?: true
    val canEdit = user?.hasPermission(AppSection.FISCAL_PERIODS, PermissionAction.EDIT) ?: true
    val canPost = user?.hasPermission(AppSection.FISCAL_PERIODS, PermissionAction.POST) ?: true

    var showCreateYear by remember { mutableStateOf(false) }
    var reopenPeriodTarget by remember { mutableStateOf<FinancialPeriodDto?>(null) }
    var closeYearTarget by remember { mutableStateOf<FiscalYearDto?>(null) }

    if (showCreateYear) {
        CreateFiscalYearDialog(
            onDismiss = { showCreateYear = false },
            onCreate = { req ->
                vm.createFiscalYear(req)
                showCreateYear = false
            }
        )
    }

    state.periodClosePreview?.let { preview ->
        AlertDialog(
            onDismissRequest = { vm.dismissPeriodClosePreview() },
            title = { Text("معاينة إغلاق الفترة: ${preview.periodName}", fontWeight = FontWeight.Bold) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DetailInfoCard(
                        listOf(
                            "توازن ميزان المراجعة" to if (preview.isTrialBalanceBalanced) "متوازن" else "غير متوازن (فرق ${fmtMoney(preview.trialBalanceDifference)})",
                            "فواتير مبيعات مسودة" to preview.pendingDraftSalesCount.toString(),
                            "فواتير مشتريات مسودة" to preview.pendingDraftPurchasesCount.toString(),
                            "قيود يومية مسودة" to preview.pendingDraftJournalsCount.toString(),
                            "سندات قبض/صرف مسودة" to "${preview.pendingDraftReceiptsCount} / ${preview.pendingDraftPaymentsCount}",
                            "مصاريف / افتتاحي مسودة" to "${preview.pendingDraftExpensesCount} / ${preview.pendingDraftOpeningCount}"
                        )
                    )
                    if (preview.blockingReasons.isNotEmpty()) {
                        Text("أسباب تمنع الإغلاق:", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        preview.blockingReasons.forEach { Text("• $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                    if (preview.warnings.isNotEmpty()) {
                        Text("تنبيهات قبل الإغلاق:", fontWeight = FontWeight.Bold)
                        preview.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            },
            confirmButton = {
                if (preview.canClose && canPost) {
                    Button(onClick = { vm.closePeriod(preview.periodId) }) { Text("تأكيد إغلاق الفترة") }
                }
            },
            dismissButton = { TextButton(onClick = { vm.dismissPeriodClosePreview() }) { Text("إغلاق") } }
        )
    }

    reopenPeriodTarget?.let { p ->
        var reason by remember { mutableStateOf("") }
        var localErr by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { reopenPeriodTarget = null },
            title = { Text("إعادة فتح الفترة: ${p.name}", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("يتطلب إعادة فتح الفترة المغلقة إدخال سبب واضح للتوثيق في سجل المراجعة.", style = MaterialTheme.typography.bodySmall)
                    CompactTextField(reason, { reason = it }, "سبب إعادة الفتح *", minLines = 2)
                    localErr?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (reason.isBlank()) localErr = "السبب مطلوب"
                    else {
                        vm.reopenPeriod(p.id, reason.trim())
                        reopenPeriodTarget = null
                    }
                }) { Text("إعادة فتح") }
            },
            dismissButton = { TextButton(onClick = { reopenPeriodTarget = null }) { Text("إلغاء") } }
        )
    }

    closeYearTarget?.let { fy ->
        AlertDialog(
            onDismissRequest = { closeYearTarget = null },
            title = { Text("إقفال السنة المالية: ${fy.name}", fontWeight = FontWeight.Bold) },
            text = {
                Text("سيتم تصفير كافة حسابات الإيرادات والمصاريف وترحيل صافي الربح/الخسارة إلى حساب الأرباح المبقاة (5102)، وإغلاق السنة المالية.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.closeFiscalYear(fy.id)
                        closeYearTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("تنفيذ الإقفال السنوي") }
            },
            dismissButton = { TextButton(onClick = { closeYearTarget = null }) { Text("إلغاء") } }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("السنوات والفترات المالية (${state.fiscalYears.size})") {
            if (canAdd) {
                Button(
                    onClick = { showCreateYear = true },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("create_fiscal_year_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("سنة مالية جديدة")
                }
            }
        }

        if (state.fiscalYears.isEmpty()) {
            EmptySelectionHint("لا توجد سنوات مالية مسجلة.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
                items(state.fiscalYears, key = { it.id }) { fy ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${fy.code} - ${fy.name}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                    Text("${fy.startDate} ← ${fy.endDate}", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    StatusBadge(if (fy.status == "open") "مفتوحة" else "مقفلة", fy.status == "open")
                                    if (fy.status == "open" && canPost) {
                                        OutlinedButton(
                                            onClick = { closeYearTarget = fy },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                        ) { Text("إقفال السنة") }
                                    }
                                }
                            }
                            HorizontalDivider()
                            fy.periods.forEach { p ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("${p.periodNumber}. ${p.name}", fontWeight = FontWeight.SemiBold)
                                            Text("${p.startDate} ← ${p.endDate}", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily)
                                            p.reopenReason?.takeIf { it.isNotBlank() }?.let {
                                                Text("سبب إعادة الفتح: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                            StatusBadge(if (p.status == "open") "مفتوحة" else "مغلقة", p.status == "open")
                                            if (fy.status == "open") {
                                                if (p.status == "open") {
                                                    TextButton(
                                                        onClick = { vm.loadPeriodClosePreview(p.id) },
                                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                                    ) { Text("فحص وإغلاق") }
                                                } else if (canEdit) {
                                                    TextButton(
                                                        onClick = { reopenPeriodTarget = p },
                                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                                    ) { Text("إعادة فتح") }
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
    }
}

@Composable
private fun CreateFiscalYearDialog(
    onDismiss: () -> Unit,
    onCreate: (FiscalYearCreateRequest) -> Unit
) {
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var startDate by remember { mutableStateOf("") }
    var endDate by remember { mutableStateOf("") }
    var periodType by remember { mutableStateOf("MONTHLY") }
    var isDefault by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إنشاء سنة مالية جديدة", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactTextField(code, { code = it }, "رمز السنة (مثال FY2027) *")
                CompactTextField(name, { name = it }, "اسم السنة المالية *")
                CompactDateTimeField(startDate, { startDate = it }, "تاريخ البداية *", includeTime = false)
                CompactDateTimeField(endDate, { endDate = it }, "تاريخ النهاية *", includeTime = false)
                AppDropdown(
                    label = "تقسيم الفترات",
                    selectedText = when (periodType) { "QUARTERLY" -> "ربع سنوية"; "NONE" -> "فترة واحدة"; else -> "شهرية" },
                    options = listOf("MONTHLY", "QUARTERLY", "NONE"),
                    optionLabel = { when (it) { "QUARTERLY" -> "ربع سنوية"; "NONE" -> "فترة واحدة"; else -> "شهرية" } },
                    onSelect = { periodType = it }
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("تعيين كسنة افتراضية")
                    Switch(checked = isDefault, onCheckedChange = { isDefault = it })
                }
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (code.isBlank() || name.isBlank() || startDate.isBlank() || endDate.isBlank()) {
                    err = "جميع الحقول المطلوبة يجب تعبئتها"
                } else {
                    onCreate(FiscalYearCreateRequest(code.trim(), name.trim(), startDate, endDate, periodType, isDefault))
                }
            }) { Text("إنشاء") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}

private fun targetTypeAr(t: String): String = when (t) {
    "CUSTOMER" -> "عميل"
    "SUPPLIER" -> "مورد"
    "CASH_BANK" -> "صندوق / بنك"
    else -> "حساب عام"
}
