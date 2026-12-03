package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.data.network.InventoryPolicyDto
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.PermissionAction
import com.example.ui.components.AppDropdown
import com.example.ui.components.CompactTextField
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusBadge
import com.example.ui.canView
import com.example.ui.hasPermission
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeneralSettingsPane(state: AccountingUiState, vm: AccountingViewModel) {
    val canEdit = state.currentUser?.hasPermission(AppSection.SETTINGS_GENERAL, PermissionAction.EDIT) ?: true
    val savedGeneral by vm.generalSettings.collectAsState()
    val apiMode by vm.apiMode.collectAsState()
    val customUrl by vm.customUrl.collectAsState()
    val serverRunning by vm.serverRunning.collectAsState()

    var companyName by remember(savedGeneral) { mutableStateOf(savedGeneral.companyName) }
    var taxNumber by remember(savedGeneral) { mutableStateOf(savedGeneral.taxNumber) }
    var companyPhone by remember(savedGeneral) { mutableStateOf(savedGeneral.companyPhone) }
    var companyAddress by remember(savedGeneral) { mutableStateOf(savedGeneral.companyAddress) }
    var themeMode by remember(savedGeneral) { mutableStateOf(savedGeneral.themeMode) }
    var defaultBranchId by remember(savedGeneral) { mutableIntStateOf(savedGeneral.defaultBranchId) }
    var defaultWarehouseId by remember(savedGeneral) { mutableIntStateOf(savedGeneral.defaultWarehouseId) }
    var defaultCurrencyId by remember(savedGeneral) { mutableIntStateOf(savedGeneral.defaultCurrencyId) }

    var selectedMode by remember(apiMode) { mutableStateOf(apiMode) }
    var urlInput by remember(customUrl) { mutableStateOf(customUrl) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    val isExternalModeActive = apiMode == "external"

    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordFormError by remember { mutableStateOf<String?>(null) }

    val policy = state.inventoryPolicy
    var allowNegativeStock by remember(policy) { mutableStateOf(policy.allowNegativeStock) }
    var allocationPolicy by remember(policy) { mutableStateOf(policy.allocationPolicy) }
    var expiryWarningDays by remember(policy) { mutableStateOf(policy.expiryWarningDays.toString()) }
    var blockExpiredIssue by remember(policy) { mutableStateOf(policy.blockExpiredIssue) }
    var enforceBatchOnTracked by remember(policy) { mutableStateOf(policy.enforceBatchOnTracked) }

    val createBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            vm.exportBackup(uri)
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingRestoreUri = uri
        }
    }

    if (pendingRestoreUri != null) {
        val targetUri = pendingRestoreUri!!
        AlertDialog(
            onDismissRequest = { pendingRestoreUri = null },
            title = { Text("تأكيد استعادة النسخة الاحتياطية", fontWeight = FontWeight.Bold) },
            text = {
                Text("سيتم استبدال جميع البيانات الحالية (الفواتير، المنتجات، العملاء، الموردين، القيود، المستخدمين، والإعدادات) ببيانات النسخة الاحتياطية المحددة. هل تريد المتابعة؟")
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRestoreUri = null
                        vm.restoreBackup(targetUri)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("استعادة الآن")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRestoreUri = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 860.dp)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. System & Application Settings
            SectionHeader("إعدادات النظام والتطبيق")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "إعدادات النظام والتطبيق",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "بيانات المنشأة وتفضيلات التشغيل",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    CompactTextField(
                        value = companyName,
                        onValueChange = { companyName = it },
                        enabled = canEdit,
                        label = "اسم المنشأة / الشركة (يظهر في الطباعة)",
                        modifier = Modifier.testTag("general_company_name_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompactTextField(
                            value = taxNumber,
                            onValueChange = { taxNumber = it },
                            enabled = canEdit,
                            label = "الرقم الضريبي",
                            keyboardType = KeyboardType.Number,
                            modifier = Modifier.weight(1f)
                        )
                        CompactTextField(
                            value = companyPhone,
                            onValueChange = { companyPhone = it },
                            enabled = canEdit,
                            label = "هاتف المنشأة",
                            keyboardType = KeyboardType.Phone,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    CompactTextField(
                        value = companyAddress,
                        onValueChange = { companyAddress = it },
                        enabled = canEdit,
                        label = "عنوان المنشأة"
                    )

                    Text(
                        text = "مظهر التطبيق",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            "system" to "تلقائي (النظام)",
                            "light" to "الوضع الفاتح",
                            "dark" to "الوضع الداكن"
                        ).forEach { (key, label) ->
                            FilterChip(
                                selected = themeMode == key,
                                onClick = { if (canEdit) themeMode = key },
                                enabled = canEdit,
                                label = { Text(label, style = MaterialTheme.typography.labelMedium) }
                            )
                        }
                    }

                    if (state.branches.isNotEmpty() || state.warehouses.isNotEmpty() || state.currencies.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (state.branches.isNotEmpty()) {
                                AppDropdown(
                                    label = "الفرع الافتراضي",
                                    selectedText = state.branches.firstOrNull { it.id == defaultBranchId }?.name
                                        ?: state.branches.first().name,
                                    options = state.branches,
                                    optionLabel = { it.name },
                                    onSelect = { if (canEdit) defaultBranchId = it.id },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (state.warehouses.isNotEmpty()) {
                                AppDropdown(
                                    label = "المستودع الافتراضي",
                                    selectedText = state.warehouses.firstOrNull { it.id == defaultWarehouseId }?.name
                                        ?: state.warehouses.first().name,
                                    options = state.warehouses,
                                    optionLabel = { it.name },
                                    onSelect = { if (canEdit) defaultWarehouseId = it.id },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        if (state.currencies.isNotEmpty()) {
                            AppDropdown(
                                label = "العملة الافتراضية",
                                selectedText = state.currencies.firstOrNull { it.id == defaultCurrencyId }?.let { "${it.name} (${it.code})" }
                                    ?: state.currencies.first().let { "${it.name} (${it.code})" },
                                options = state.currencies,
                                optionLabel = { "${it.name} (${it.code})" },
                                onSelect = { if (canEdit) defaultCurrencyId = it.id }
                            )
                        }
                    }

                    if (canEdit) {
                        Button(
                            onClick = {
                                vm.saveGeneralSettings(
                                    savedGeneral.copy(
                                        companyName = companyName,
                                        taxNumber = taxNumber,
                                        companyPhone = companyPhone,
                                        companyAddress = companyAddress,
                                        themeMode = themeMode,
                                        defaultBranchId = defaultBranchId,
                                        defaultWarehouseId = defaultWarehouseId,
                                        defaultCurrencyId = defaultCurrencyId
                                    )
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("save_general_settings_button")
                        ) {
                            Icon(Icons.Filled.Save, contentDescription = "حفظ", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("حفظ إعدادات النظام")
                        }
                    }
                }
            }

            // 2. Backup & Restore
            SectionHeader("النسخ الاحتياطي والاستعادة")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "حفظ نسخة احتياطية كاملة لقاعدة البيانات والإعدادات في ملف JSON أو استعادة نسخة سابقة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "آخر نسخة احتياطية: ${savedGeneral.lastBackupAt.ifBlank { "لم يتم إنشاء نسخة بعد" }}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "البيانات الحالية: ${state.products.size} منتج • ${state.customers.size} عميل • ${state.suppliers.size} مورد • ${state.salesInvoices.size + state.purchaseInvoices.size} فاتورة • ${state.journalEntries.size} قيد",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (isExternalModeActive) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "وضع الخادم الخارجي مفعّل حالياً: النسخ الاحتياطي المحلي (SQLite/JSON) متاح فقط في الوضع المحلي ولا يمس قاعدة بيانات PostgreSQL الخارجية.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    if (canEdit) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                                    createBackupLauncher.launch("albasit_backup_$stamp.json")
                                },
                                enabled = !isExternalModeActive,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("create_backup_button")
                            ) {
                                Icon(Icons.Filled.Backup, contentDescription = "إنشاء نسخة احتياطية", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("إنشاء نسخة احتياطية")
                            }
                            OutlinedButton(
                                onClick = {
                                    restoreBackupLauncher.launch(arrayOf("application/json", "*/*"))
                                },
                                enabled = !isExternalModeActive,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("restore_backup_button")
                            ) {
                                Icon(Icons.Filled.Restore, contentDescription = "استعادة نسخة احتياطية", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("استعادة نسخة")
                            }
                        }
                    }

                    if (state.currentUser?.canView(AppSection.SETTINGS_BACKUP) != false) {
                        FilledTonalButton(
                            onClick = { vm.selectSection(AppSection.SETTINGS_BACKUP) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("open_advanced_backup_center_button")
                        ) {
                            Icon(Icons.Filled.Storage, contentDescription = "مركز النسخ الاحتياطي", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("فتح مركز النسخ الاحتياطي واستعادة البيانات (SQLite / JSON)")
                        }
                    }
                }
            }

            // 3. Backend API Server Settings (Local vs External PostgreSQL REST API)
            SectionHeader("إعدادات خادم الـ Backend API")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                imageVector = Icons.Filled.Dns,
                                contentDescription = "إعدادات خادم الـ REST API",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = if (isExternalModeActive) "الاتصال بالخادم الخارجي (PostgreSQL)" else "خادم الـ REST API المدمج",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        if (isExternalModeActive) {
                            StatusBadge("خادم خارجي", true)
                        } else {
                            StatusBadge(if (serverRunning) "متصل" else "متوقف", serverRunning)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = selectedMode == "local",
                            onClick = {
                                if (canEdit) {
                                    selectedMode = "local"
                                    vm.clearConnectionTestResult()
                                }
                            },
                            enabled = canEdit,
                            label = { Text("الخادم المحلي", style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.testTag("mode_local_chip")
                        )
                        FilterChip(
                            selected = selectedMode == "external",
                            onClick = {
                                if (canEdit) {
                                    selectedMode = "external"
                                    vm.clearConnectionTestResult()
                                }
                            },
                            enabled = canEdit,
                            label = { Text("خادم خارجي", style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.testTag("mode_external_chip")
                        )
                    }
                    if (selectedMode == "external") {
                        CompactTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            enabled = canEdit,
                            label = "رابط الـ Backend API (مثال: https://api.example.com/api/v1/)",
                            modifier = Modifier.testTag("external_api_url_input")
                        )
                        Text(
                            text = if (BuildConfig.DEBUG) {
                                "في الإنتاج يلزم HTTPS. في وضع Debug يمكن استخدام http://10.0.2.2:3000/api/v1/ لمحاكي أندرويد."
                            } else {
                                "يتطلب الخادم الخارجي بروتوكول HTTPS موثوقاً."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    state.connectionTestResult?.let { res ->
                        val accent = if (res.ok) CreditGreen else DebitCrimson
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = accent.copy(alpha = 0.1f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth().testTag("settings_connection_test_result")
                        ) {
                            Text(
                                text = res.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = accent,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                    if (canEdit) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (selectedMode == "external") {
                                OutlinedButton(
                                    onClick = { vm.testExternalConnection(urlInput) },
                                    enabled = !state.isTestingConnection && urlInput.isNotBlank(),
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("test_external_connection_button")
                                ) {
                                    if (state.isTestingConnection) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                        Text("جارٍ الاختبار...")
                                    } else {
                                        Icon(Icons.Filled.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("اختبار الاتصال")
                                    }
                                }
                            }
                            Button(
                                onClick = { vm.updateApiConfig(selectedMode, urlInput) },
                                enabled = selectedMode == "local" || urlInput.isNotBlank(),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("save_api_config_button")
                            ) {
                                Text("حفظ وتطبيق الاتصال")
                            }
                        }
                    }
                }
            }

            // 3.5 Self-Service Account Security (Change Password)
            if (state.currentUser != null) {
                SectionHeader("أمان الحساب النشط")
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                imageVector = Icons.Filled.LockReset,
                                contentDescription = "تغيير كلمة المرور",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text("تغيير كلمة المرور (${state.currentUser.username})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        }
                        OutlinedTextField(
                            value = currentPassword,
                            onValueChange = { currentPassword = it; passwordFormError = null },
                            label = { Text("كلمة المرور الحالية") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("current_password_input")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = newPassword,
                                onValueChange = { newPassword = it; passwordFormError = null },
                                label = { Text("كلمة المرور الجديدة (6+ أحرف)") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("new_password_input")
                            )
                            OutlinedTextField(
                                value = confirmPassword,
                                onValueChange = { confirmPassword = it; passwordFormError = null },
                                label = { Text("تأكيد كلمة المرور") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("confirm_password_input")
                            )
                        }
                        passwordFormError?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Button(
                            onClick = {
                                when {
                                    currentPassword.isBlank() -> passwordFormError = "يرجى إدخال كلمة المرور الحالية"
                                    newPassword.length < 6 -> passwordFormError = "كلمة المرور الجديدة يجب أن تكون 6 أحرف على الأقل"
                                    newPassword != confirmPassword -> passwordFormError = "كلمة المرور الجديدة وتأكيدها غير متطابقين"
                                    else -> {
                                        passwordFormError = null
                                        vm.changePassword(currentPassword, newPassword) {
                                            currentPassword = ""
                                            newPassword = ""
                                            confirmPassword = ""
                                        }
                                    }
                                }
                            },
                            enabled = !state.isLoading && currentPassword.isNotBlank() && newPassword.isNotBlank() && confirmPassword.isNotBlank(),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("change_password_button")
                        ) {
                            Icon(Icons.Filled.LockReset, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("تحديث كلمة المرور")
                        }
                    }
                }
            }

            // 4. Inventory Control & Valuation Policy (Phase 3)
            SectionHeader("سياسات الرقابة والتقييم المخزني")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "طريقة تقييم المخزون المعتمدة",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold
                        )
                        StatusBadge("المتوسط المرجح (${policy.costingMethod})", true)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("السماح بالرصيد السالب افتراضياً", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("عند التعطيل يُمنع البيع أو الصرف إذا لم يكف الرصيد المتاح بالمستودع", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = allowNegativeStock,
                            onCheckedChange = { if (canEdit) allowNegativeStock = it },
                            enabled = canEdit,
                            modifier = Modifier.testTag("policy_allow_negative_switch")
                        )
                    }

                    Text("سياسة صرف التشغيلات والصلاحية", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("FEFO" to "الأقرب انتهاءً أولاً (FEFO)", "FIFO" to "الوارد أولاً يصرف أولاً (FIFO)").forEach { (key, label) ->
                            FilterChip(
                                selected = allocationPolicy == key,
                                onClick = { if (canEdit) allocationPolicy = key },
                                enabled = canEdit,
                                label = { Text(label, style = MaterialTheme.typography.labelMedium) }
                            )
                        }
                    }

                    CompactTextField(
                        value = expiryWarningDays,
                        onValueChange = { expiryWarningDays = it },
                        enabled = canEdit,
                        label = "عدد أيام التنبيه قبل انتهاء الصلاحية",
                        keyboardType = KeyboardType.Number
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("منع صرف التشغيلات منتهية الصلاحية", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("يرفض النظام ترحيل المبيعات أو التحويلات من دفعات انتهت صلاحيتها", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = blockExpiredIssue,
                            onCheckedChange = { if (canEdit) blockExpiredIssue = it },
                            enabled = canEdit
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("إلزام إدخال رقم التشغيلة/الصلاحية للأصناف المتتبعة", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("يطبق فقط على المنتجات المفعّل فيها تتبع الدفعة أو الصلاحية", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = enforceBatchOnTracked,
                            onCheckedChange = { if (canEdit) enforceBatchOnTracked = it },
                            enabled = canEdit
                        )
                    }

                    if (canEdit) {
                        Button(
                            onClick = {
                                vm.saveInventoryPolicy(
                                    InventoryPolicyDto(
                                        id = policy.id,
                                        allowNegativeStock = allowNegativeStock,
                                        costingMethod = policy.costingMethod.ifBlank { "WAC" },
                                        expiryWarningDays = (expiryWarningDays.toIntOrNull() ?: 30).coerceIn(1, 3650),
                                        blockExpiredIssue = blockExpiredIssue,
                                        allocationPolicy = allocationPolicy,
                                        enforceBatchOnTracked = enforceBatchOnTracked
                                    )
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("save_inventory_policy_button")
                        ) {
                            Icon(Icons.Filled.Save, contentDescription = "حفظ سياسات المخزون", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("حفظ سياسات الرقابة المخزنية")
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
