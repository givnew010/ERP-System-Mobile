package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.network.AccountDto
import com.example.data.network.TaxConfigDto
import com.example.data.network.TaxConfigSaveRequest
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.PermissionAction
import com.example.ui.components.*
import com.example.ui.hasPermission
import com.example.ui.theme.*
import com.example.util.MoneyMath
import java.math.BigDecimal
import java.util.Locale

private fun formatTaxPct(rateDecimal: String?, fallbackRate: Double): String {
    val bd = (MoneyMath.bdOrNull(rateDecimal) ?: MoneyMath.bd(fallbackRate))
        .multiply(BigDecimal(100))
        .stripTrailingZeros()
    return if (bd.compareTo(BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
}

@Composable
fun TaxManagementScreen(state: AccountingUiState, vm: AccountingViewModel) {
    val user = state.currentUser
    val canAdd = user?.hasPermission(AppSection.TAX_MANAGEMENT, PermissionAction.ADD) ?: true
    val canEdit = user?.hasPermission(AppSection.TAX_MANAGEMENT, PermissionAction.EDIT) ?: true
    val canDelete = user?.hasPermission(AppSection.TAX_MANAGEMENT, PermissionAction.DELETE) ?: true

    var search by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf("الكل") }
    var editingRequest by remember { mutableStateOf<TaxConfigSaveRequest?>(null) }

    val filtered = remember(state.taxConfigs, search, activeFilter) {
        state.taxConfigs.filter { tc ->
            val matchText = search.isBlank() ||
                tc.code.contains(search, true) ||
                tc.name.contains(search, true) ||
                taxTypeAr(tc.taxType).contains(search, true)
            val matchStatus = when (activeFilter) {
                "مفعل" -> tc.isActive
                "معطل" -> !tc.isActive
                else -> true
            }
            matchText && matchStatus
        }
    }

    if (editingRequest != null) {
        TaxConfigEditorDialog(
            initial = editingRequest!!,
            accounts = state.accounts.filter { it.isLeaf && it.isActive },
            onDismiss = { editingRequest = null },
            onSave = { req ->
                vm.saveTaxConfig(req)
                editingRequest = null
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("إدارة الضرائب والأنظمة الضريبية (${filtered.size})") {
            if (canAdd) {
                Button(
                    onClick = {
                        val defaultSalesAcc = state.accounts.firstOrNull { it.systemKey == "TAX_OUTPUT" || it.code == "6101" }?.id
                        val defaultPurchAcc = state.accounts.firstOrNull { it.systemKey == "TAX_INPUT" || it.code == "6102" }?.id
                        editingRequest = TaxConfigSaveRequest(
                            code = "",
                            name = "",
                            rate = 0.15,
                            taxType = "VAT",
                            calculationMode = "EXCLUSIVE",
                            isDefault = false,
                            isActive = true,
                            salesAccountId = defaultSalesAcc,
                            purchaseAccountId = defaultPurchAcc
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("tax_add_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "إضافة ضريبة", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("إضافة ضريبة")
                }
            }
        }

        // Non-destructive historical snapshot compliance disclaimer
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = InfoBlueBg.copy(alpha = 0.65f),
            border = BorderStroke(1.dp, InfoBlue.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Info, contentDescription = "ملاحظة تاريخية", tint = InfoBlue)
                Text(
                    "تعديل نسب أو إعدادات الضرائب يسري على المعاملات الجديدة فقط؛ تحتفظ الفواتير والمصاريف المرحّلة سابقاً بلقطاتها التاريخية دون تغيير.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextPrimaryLight
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            CompactTextField(
                value = search,
                onValueChange = { search = it },
                label = "بحث بالرمز أو اسم الضريبة...",
                modifier = Modifier.weight(1.4f).testTag("tax_search_input")
            )
            AppDropdown(
                label = "الحالة",
                selectedText = activeFilter,
                options = listOf("الكل", "مفعل", "معطل"),
                optionLabel = { it },
                onSelect = { activeFilter = it },
                modifier = Modifier.weight(0.75f)
            )
        }

        if (filtered.isEmpty()) {
            EmptySelectionHint("لا توجد إعدادات ضرائب مطابقة للبحث الحالي.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(filtered, key = { it.id }) { tc ->
                    TaxConfigCard(
                        tc = tc,
                        canEdit = canEdit,
                        canDelete = canDelete,
                        onToggleActive = { vm.toggleTaxConfigActive(tc.id) },
                        onEdit = {
                            editingRequest = TaxConfigSaveRequest(
                                id = tc.id,
                                code = tc.code,
                                name = tc.name,
                                rate = tc.rate,
                                taxType = tc.taxType,
                                calculationMode = tc.calculationMode,
                                isDefault = tc.isDefault,
                                isActive = tc.isActive,
                                effectiveFrom = tc.effectiveFrom,
                                effectiveTo = tc.effectiveTo,
                                salesAccountId = tc.salesAccountId,
                                purchaseAccountId = tc.purchaseAccountId,
                                description = tc.description,
                                rateDecimal = tc.rateDecimal
                            )
                        },
                        onDelete = { vm.deleteTaxConfig(tc.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TaxConfigCard(
    tc: TaxConfigDto,
    canEdit: Boolean,
    canDelete: Boolean,
    onToggleActive: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val pctStr = formatTaxPct(tc.rateDecimal, tc.rate)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (tc.isDefault) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
        ),
        modifier = Modifier.fillMaxWidth().testTag("tax_config_card_${tc.code}")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(tc.code, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(tc.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        if (tc.isDefault) StatusBadge("افتراضية", true)
                    }
                    Text(
                        "${taxTypeAr(tc.taxType)} • ${calcModeAr(tc.calculationMode)} • النسبة: $pctStr%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusBadge(if (tc.isActive) "مفعل" else "معطل", tc.isActive)
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "حساب المخرجات: ${tc.salesAccountCode ?: "-"} ${tc.salesAccountName ?: ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "حساب المدخلات: ${tc.purchaseAccountCode ?: "-"} ${tc.purchaseAccountName ?: ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!tc.effectiveFrom.isNullOrBlank() || !tc.effectiveTo.isNullOrBlank()) {
                    Text(
                        "السريان: ${tc.effectiveFrom ?: "مفتوح"} ← ${tc.effectiveTo ?: "مفتوح"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text("الاستخدام: ${tc.usageCount} سجل", style = MaterialTheme.typography.labelSmall)
            }

            tc.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (canEdit || canDelete) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (canEdit) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Switch(
                                checked = tc.isActive,
                                onCheckedChange = { onToggleActive() },
                                modifier = Modifier.testTag("tax_toggle_${tc.code}")
                            )
                            Text(if (tc.isActive) "نشط" else "موقوف", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (canEdit) {
                            TextButton(
                                onClick = onEdit,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("tax_edit_${tc.code}")
                            ) {
                                Icon(Icons.Filled.Edit, contentDescription = "تعديل الضريبة", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("تعديل")
                            }
                        }
                        if (canDelete && !tc.isDefault && tc.usageCount == 0) {
                            IconButton(
                                onClick = onDelete,
                                modifier = Modifier.size(48.dp).testTag("tax_delete_${tc.code}")
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = "حذف الضريبة", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaxConfigEditorDialog(
    initial: TaxConfigSaveRequest,
    accounts: List<AccountDto>,
    onDismiss: () -> Unit,
    onSave: (TaxConfigSaveRequest) -> Unit
) {
    var code by remember { mutableStateOf(initial.code) }
    var name by remember { mutableStateOf(initial.name) }
    var ratePctStr by remember {
        mutableStateOf(formatTaxPct(initial.rateDecimal, initial.rate))
    }
    var taxType by remember { mutableStateOf(initial.taxType) }
    var calcMode by remember { mutableStateOf(initial.calculationMode) }
    var effectiveFrom by remember { mutableStateOf(initial.effectiveFrom ?: "") }
    var effectiveTo by remember { mutableStateOf(initial.effectiveTo ?: "") }
    var salesAccountId by remember { mutableStateOf(initial.salesAccountId) }
    var purchaseAccountId by remember { mutableStateOf(initial.purchaseAccountId) }
    var isDefault by remember { mutableStateOf(initial.isDefault) }
    var isActive by remember { mutableStateOf(initial.isActive) }
    var description by remember { mutableStateOf(initial.description ?: "") }
    var localError by remember { mutableStateOf<String?>(null) }

    val isZeroType = taxType == "EXEMPT" || taxType == "ZERO_RATED"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id > 0) "تعديل إعداد الضريبة ${initial.code}" else "إضافة إعداد ضريبي جديد", fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactTextField(
                        value = code,
                        onValueChange = { code = it.uppercase(Locale.US) },
                        label = "الرمز (مثال VAT15) *",
                        modifier = Modifier.weight(1f).testTag("tax_code_input")
                    )
                    CompactTextField(
                        value = if (isZeroType) "0" else ratePctStr,
                        onValueChange = { ratePctStr = it },
                        enabled = !isZeroType,
                        label = "النسبة % *",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(0.8f).testTag("tax_rate_input")
                    )
                }
                CompactTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "اسم الضريبة *",
                    modifier = Modifier.testTag("tax_name_input")
                )
                AppDropdown(
                    label = "نوع الضريبة",
                    selectedText = taxTypeAr(taxType),
                    options = listOf("VAT", "SALES", "WITHHOLDING", "ZERO_RATED", "EXEMPT"),
                    optionLabel = { taxTypeAr(it) },
                    onSelect = {
                        taxType = it
                        if (it == "EXEMPT" || it == "ZERO_RATED") ratePctStr = "0"
                    }
                )
                AppDropdown(
                    label = "طريقة الاحتساب",
                    selectedText = calcModeAr(calcMode),
                    options = listOf("EXCLUSIVE", "INCLUSIVE"),
                    optionLabel = { calcModeAr(it) },
                    onSelect = { calcMode = it }
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactDateTimeField(
                        value = effectiveFrom,
                        onValueChange = { effectiveFrom = it },
                        label = "تاريخ البداية",
                        includeTime = false,
                        allowClear = true,
                        modifier = Modifier.weight(1f)
                    )
                    CompactDateTimeField(
                        value = effectiveTo,
                        onValueChange = { effectiveTo = it },
                        label = "تاريخ النهاية",
                        includeTime = false,
                        allowClear = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                SearchableDropdown(
                    label = "حساب ضريبة المخرجات (المبيعات)",
                    selectedText = accounts.firstOrNull { it.id == salesAccountId }?.let { "${it.code} - ${it.name}" } ?: "حساب النظام الافتراضي (6101)",
                    options = listOf<AccountDto?>(null) + accounts,
                    optionLabel = { a -> a?.let { "${it.code} - ${it.name}" } ?: "حساب النظام الافتراضي (6101)" },
                    searchMatcher = { a, q -> a == null || a.code.contains(q, true) || a.name.contains(q, true) },
                    onSelect = { salesAccountId = it?.id }
                )
                SearchableDropdown(
                    label = "حساب ضريبة المدخلات (المشتريات/المصاريف)",
                    selectedText = accounts.firstOrNull { it.id == purchaseAccountId }?.let { "${it.code} - ${it.name}" } ?: "حساب النظام الافتراضي (6102)",
                    options = listOf<AccountDto?>(null) + accounts,
                    optionLabel = { a -> a?.let { "${it.code} - ${it.name}" } ?: "حساب النظام الافتراضي (6102)" },
                    searchMatcher = { a, q -> a == null || a.code.contains(q, true) || a.name.contains(q, true) },
                    onSelect = { purchaseAccountId = it?.id }
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("الضريبة الافتراضية للنظام")
                    Switch(checked = isDefault, onCheckedChange = { isDefault = it; if (it) isActive = true })
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("مفعّلة")
                    Switch(checked = isActive, onCheckedChange = { isActive = it; if (!it) isDefault = false })
                }
                CompactTextField(value = description, onValueChange = { description = it }, label = "الوصف / الملاحظات", minLines = 2)
                localError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanCode = code.trim().uppercase(Locale.US)
                    val pctBd = if (isZeroType) BigDecimal.ZERO else MoneyMath.bdOrNull(ratePctStr.trim())
                    when {
                        !cleanCode.matches(Regex("^[A-Z0-9_-]{2,24}$")) ->
                            localError = "الرمز يجب أن يتكون من 2-24 حرفاً إنجليزياً أو رقماً"
                        name.isBlank() ->
                            localError = "اسم الضريبة مطلوب"
                        pctBd == null || pctBd < BigDecimal.ZERO || pctBd > BigDecimal(100) ->
                            localError = "النسبة يجب أن تكون بين 0 و 100"
                        effectiveFrom.isNotBlank() && effectiveTo.isNotBlank() && effectiveFrom > effectiveTo ->
                            localError = "تاريخ البداية يجب أن يسبق تاريخ النهاية"
                        else -> {
                            val rateBd = pctBd.divide(BigDecimal(100), 6, java.math.RoundingMode.HALF_UP).stripTrailingZeros()
                            onSave(
                                initial.copy(
                                    code = cleanCode,
                                    name = name.trim(),
                                    rate = rateBd.toDouble(),
                                    taxType = taxType,
                                    calculationMode = calcMode,
                                    isDefault = isDefault,
                                    isActive = isActive,
                                    effectiveFrom = effectiveFrom.ifBlank { null },
                                    effectiveTo = effectiveTo.ifBlank { null },
                                    salesAccountId = salesAccountId,
                                    purchaseAccountId = purchaseAccountId,
                                    description = description.trim().ifBlank { null },
                                    rateDecimal = if (rateBd.compareTo(BigDecimal.ZERO) == 0) "0" else rateBd.toPlainString()
                                )
                            )
                        }
                    }
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("tax_save_button")
            ) { Text("حفظ") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("إلغاء") }
        }
    )
}

fun taxTypeAr(type: String): String = when (type.uppercase(Locale.US)) {
    "VAT" -> "ضريبة القيمة المضافة (VAT)"
    "SALES" -> "ضريبة مبيعات"
    "WITHHOLDING" -> "ضريبة استقطاع"
    "ZERO_RATED" -> "خاضع بنسبة صفرية (0%)"
    "EXEMPT" -> "معفى من الضريبة"
    else -> type
}

fun calcModeAr(mode: String): String = when (mode.uppercase(Locale.US)) {
    "INCLUSIVE" -> "شاملة للضريبة"
    else -> "غير شاملة للضريبة"
}
