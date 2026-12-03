package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.local.BackupHistoryEntry
import com.example.data.local.BackupType
import com.example.data.local.BackupValidationStatus
import com.example.data.local.JsonImportStrategy
import com.example.ui.AccountingUiState
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.BackupRestoreViewModel
import com.example.ui.PermissionAction
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusBadge
import com.example.ui.hasPermission
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.WarmGold

@Composable
fun BackupRestoreScreen(
    state: AccountingUiState,
    accountingViewModel: AccountingViewModel
) {
    val backupVm: BackupRestoreViewModel = viewModel(
        factory = BackupRestoreViewModel.factory(
            repo = accountingViewModel.repository.backupRestoreRepository,
            onDatabaseChanged = { accountingViewModel.refreshAll() }
        )
    )
    val uiState by backupVm.uiState.collectAsStateWithLifecycle()
    val history by backupVm.history.collectAsStateWithLifecycle()
    val apiMode by accountingViewModel.apiMode.collectAsStateWithLifecycle()
    val isExternalMode = apiMode == "external"

    LaunchedEffect(Unit) {
        backupVm.refreshDatabaseInfo()
    }

    val canModify = !isExternalMode && (
        (state.currentUser?.hasPermission(AppSection.SETTINGS_BACKUP, PermissionAction.EDIT) ?: true) ||
            (state.currentUser?.hasPermission(AppSection.SETTINGS_BACKUP, PermissionAction.ADD) ?: true)
        )

    val createSqliteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) backupVm.createFullSqliteBackup(uri)
    }

    val restoreSqliteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) backupVm.inspectSqliteForRestore(uri)
    }

    var showJsonExportOptionsDialog by remember { mutableStateOf(false) }
    var pendingExportPassphrase by remember { mutableStateOf<String?>(null) }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val pass = pendingExportPassphrase
        pendingExportPassphrase = null
        if (uri != null) backupVm.exportJsonBackup(uri, encryptionPassphrase = pass)
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) backupVm.inspectJsonForRestore(uri)
    }

    if (showJsonExportOptionsDialog) {
        var useEncryption by remember { mutableStateOf(false) }
        var passphrase by remember { mutableStateOf("") }
        val passphraseValid = !useEncryption || passphrase.trim().length >= 6
        AlertDialog(
            onDismissRequest = { showJsonExportOptionsDialog = false },
            icon = {
                Icon(Icons.Filled.EnhancedEncryption, contentDescription = "خيارات تصدير JSON", tint = MaterialTheme.colorScheme.primary)
            },
            title = { Text("تصدير نسخة JSON الآمنة", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "يتم تجريد كلمات المرور تلقائياً من ملف JSON. يمكنك اختيار تشفير الملف بالكامل بكلمة مرور (AES-256-GCM).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { useEncryption = !useEncryption }
                    ) {
                        Checkbox(checked = useEncryption, onCheckedChange = { useEncryption = it })
                        Text("تشفير النسخة الاحتياطية بكلمة مرور", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    }
                    if (useEncryption) {
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text("كلمة مرور التشفير (6 أحرف فأكثر)") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("json_export_passphrase_input")
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = passphraseValid,
                    onClick = {
                        pendingExportPassphrase = if (useEncryption) passphrase.trim() else null
                        showJsonExportOptionsDialog = false
                        exportJsonLauncher.launch(backupVm.suggestedJsonFileName())
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(if (useEncryption) "تشفير وتصدير" else "تصدير")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showJsonExportOptionsDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    uiState.pendingEncryptedJsonUri?.let {
        var decryptPassphrase by remember(it) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { backupVm.cancelEncryptedJsonPassphrase() },
            icon = {
                Icon(Icons.Filled.Lock, contentDescription = "فك تشفير النسخة الاحتياطية", tint = MaterialTheme.colorScheme.primary)
            },
            title = { Text("نسخة احتياطية مشفرة", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "هذا الملف مشفر بخوارزمية AES-256-GCM. أدخل كلمة مرور فك التشفير للمتابعة:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = decryptPassphrase,
                        onValueChange = { decryptPassphrase = it },
                        label = { Text("كلمة مرور فك التشفير") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("json_decrypt_passphrase_input")
                    )
                    uiState.pendingDecryptionError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = decryptPassphrase.isNotBlank(),
                    onClick = { backupVm.submitEncryptedJsonPassphrase(decryptPassphrase) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("فك التشفير وفحص")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { backupVm.cancelEncryptedJsonPassphrase() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Confirmation Dialog for SQLite Restore
    uiState.pendingSqliteInspection?.let { inspection ->
        AlertDialog(
            onDismissRequest = { backupVm.cancelPendingSqliteRestore() },
            icon = {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = "تحذير استعادة قاعدة البيانات",
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text("تأكيد استعادة نسخة SQLite", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "تحذير: ستقوم هذه العملية باستبدال قاعدة البيانات المحلية الحالية بالكامل ببيانات النسخة المحددة. سيتم إنشاء نسخة أمان تلقائية للبيانات الحالية قبل التنفيذ.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            InfoLine("الملف", inspection.displayName)
                            InfoLine("الحجم", BackupRestoreViewModel.formatBytes(inspection.fileSizeBytes))
                            InfoLine("إصدار القاعدة", inspection.databaseVersion.toString())
                            InfoLine("عدد الجداول", inspection.tableCount.toString())
                            InfoLine("سلامة الملف", if (inspection.integrityOk) "سليم (OK)" else "غير سليم")
                            InfoLine("SHA-256", inspection.sha256.take(16) + "...")
                            if (inspection.requiresMigration) {
                                Text(
                                    "ملاحظة: سيتم ترقية النسخة تلقائياً من الإصدار ${inspection.databaseVersion} إلى الإصدار الحالي.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = WarmGold
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { backupVm.confirmSqliteRestore() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("confirm_sqlite_restore_button")
                ) {
                    Text("تأكيد الاستعادة الآن")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { backupVm.cancelPendingSqliteRestore() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Confirmation Dialog for JSON Restore / Merge
    uiState.pendingJsonInspection?.let { inspection ->
        var selectedStrategy by remember(inspection) { mutableStateOf(JsonImportStrategy.FULL_RESTORE) }
        AlertDialog(
            onDismissRequest = { backupVm.cancelPendingJsonRestore() },
            icon = {
                Icon(
                    imageVector = Icons.Filled.DataObject,
                    contentDescription = "استيراد نسخة JSON",
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text("تأكيد استيراد نسخة JSON", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            InfoLine("الملف", inspection.displayName)
                            InfoLine("تاريخ النسخة", inspection.createdAt)
                            InfoLine("الحجم", BackupRestoreViewModel.formatBytes(inspection.fileSizeBytes))
                            InfoLine("إجمالي السجلات", inspection.totalRecords.toString())
                            InfoLine("الصيغة", if (inspection.isLegacyFormat) "توافقية سابقة" else "v${inspection.backupFormatVersion} القياسية")
                        }
                    }

                    Text(
                        "اختر طريقة الاستيراد:",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )

                    JsonImportStrategy.entries.forEach { strategy ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selectedStrategy == strategy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                            ),
                            color = if (selectedStrategy == strategy) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { selectedStrategy = strategy }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                RadioButton(
                                    selected = selectedStrategy == strategy,
                                    onClick = { selectedStrategy = strategy }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(strategy.labelAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                    Text(
                                        text = if (strategy == JsonImportStrategy.FULL_RESTORE) {
                                            "يستبدل جميع البيانات الحالية بالنسخة المستوردة بعد إنشاء نسخة أمان تلقائية."
                                        } else {
                                            "يدرج السجلات غير الموجودة فقط ويتجنب أي تعارضات مالية أو محاسبية دون استبدالها."
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { backupVm.confirmJsonRestore(selectedStrategy) },
                    colors = if (selectedStrategy == JsonImportStrategy.FULL_RESTORE) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("confirm_json_restore_button")
                ) {
                    Text(if (selectedStrategy == JsonImportStrategy.FULL_RESTORE) "استعادة كاملة الآن" else "تنفيذ الدمج الآمن")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { backupVm.cancelPendingJsonRestore() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    // History Inspection Dialog
    uiState.inspectedHistoryEntry?.let { entry ->
        val typeLabel = runCatching { BackupType.valueOf(entry.backupType).labelAr }.getOrDefault(entry.backupType)
        val validLabel = runCatching { BackupValidationStatus.valueOf(entry.validationStatus).labelAr }.getOrDefault(entry.validationStatus)
        AlertDialog(
            onDismissRequest = { backupVm.selectHistoryEntry(null) },
            title = { Text("تفاصيل النسخة الاحتياطية", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    InfoLine("اسم الملف", entry.fileName)
                    InfoLine("النوع", typeLabel)
                    InfoLine("التاريخ", entry.createdAt)
                    InfoLine("الحجم", BackupRestoreViewModel.formatBytes(entry.fileSizeBytes))
                    InfoLine("حالة التحقق", validLabel)
                    if (entry.sha256.isNotBlank()) {
                        InfoLine("SHA-256", entry.sha256.take(24) + "...")
                    }
                    if (entry.notes.isNotBlank()) {
                        InfoLine("ملاحظات", entry.notes)
                    }
                }
            },
            confirmButton = {
                if (canModify && (!entry.localPath.isNullOrBlank() || !entry.uriString.isNullOrBlank())) {
                    Button(
                        onClick = { backupVm.restoreFromHistoryEntry(entry) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("استعادة من هذه النسخة")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { backupVm.selectHistoryEntry(null) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("إغلاق")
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
                .widthIn(max = 900.dp)
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Screen Title Banner
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Storage,
                            contentDescription = "النسخ الاحتياطي واستعادة البيانات",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                        Column {
                            Text(
                                text = "النسخ الاحتياطي واستعادة البيانات",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "حماية متكاملة لقاعدة بيانات SQLite المحلية وتصدير واستيراد JSON مع التحقق التلقائي من السلامة",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = { backupVm.refreshDatabaseInfo() },
                        enabled = !uiState.isBusy,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "تحديث معلومات قاعدة البيانات")
                    }
                }
            }

            if (isExternalMode) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth().testTag("external_mode_backup_notice")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudSync,
                            contentDescription = "عزل الوضع الخارجي",
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "وضع الخادم الخارجي (PostgreSQL) مفعّل حالياً",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "النسخ الاحتياطي والاستعادة المحلية (SQLite / JSON) معطّلة هنا لضمان عدم الخلط بين بيانات الخادم الخارجي وقاعدة SQLite المحلية. تتم إدارة نسخ PostgreSQL الاحتياطية على الخادم مباشرة.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // G. Progress & Results
            AnimatedVisibility(visible = uiState.isBusy) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                text = uiState.currentOperation.ifBlank { "جارٍ تنفيذ العملية..." },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            uiState.errorMessage?.let { err ->
                ResultBannerCard(
                    title = "تعذر إتمام العملية",
                    message = err,
                    isError = true,
                    onDismiss = { backupVm.clearMessages() }
                )
            }

            uiState.successMessage?.let { ok ->
                ResultBannerCard(
                    title = uiState.lastResultTitle ?: "اكتملت العملية بنجاح",
                    message = ok,
                    isError = false,
                    details = uiState.lastResultDetails,
                    warnings = uiState.lastConflictWarnings,
                    onDismiss = { backupVm.clearMessages() }
                )
            }

            // A. Database Information
            SectionHeader("معلومات قاعدة البيانات")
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
                        Text("الحالة العامة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        StatusBadge(uiState.dbInfo.statusLabel, uiState.dbInfo.isHealthy)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    InfoLine("اسم قاعدة البيانات", uiState.dbInfo.databaseName)
                    InfoLine("حجم قاعدة البيانات", BackupRestoreViewModel.formatBytes(uiState.dbInfo.sizeBytes))
                    InfoLine("عدد الجداول", "${uiState.dbInfo.tableCount} جدولاً (${uiState.dbInfo.totalRecordsCount} سجل)")
                    InfoLine("إصدار قاعدة البيانات", "v${uiState.dbInfo.databaseVersion} (${uiState.dbInfo.journalMode})")
                    InfoLine(
                        "تاريخ آخر نسخة ناجحة",
                        uiState.dbInfo.lastBackupAt.ifBlank { "لم يتم إنشاء نسخة احتياطية بعد" }
                    )
                }
            }

            // B. Full SQLite Backup & C. SQLite Restore
            SectionHeader("النسخ الاحتياطي والاستعادة بصيغة SQLite")
            ResponsiveActionPair(
                first = { mod ->
                    BackupActionCard(
                        title = "النسخ الاحتياطي الكامل",
                        description = "إنشاء نسخة كاملة من قاعدة البيانات المحلية مع جميع الجداول والسجلات.",
                        buttonLabel = "إنشاء نسخة احتياطية كاملة",
                        icon = Icons.Filled.Backup,
                        enabled = canModify && !uiState.isBusy,
                        isPrimary = true,
                        testTag = "sqlite_full_backup_button",
                        onClick = { createSqliteLauncher.launch(backupVm.suggestedSqliteFileName()) },
                        modifier = mod
                    )
                },
                second = { mod ->
                    BackupActionCard(
                        title = "استعادة SQLite",
                        description = "استعادة قاعدة البيانات من نسخة احتياطية سابقة.",
                        buttonLabel = "استعادة نسخة SQLite",
                        icon = Icons.Filled.Restore,
                        enabled = canModify && !uiState.isBusy,
                        isPrimary = false,
                        testTag = "sqlite_restore_button",
                        onClick = { restoreSqliteLauncher.launch(arrayOf("*/*")) },
                        modifier = mod
                    )
                }
            )

            // D. JSON Backup & E. JSON Restore
            SectionHeader("النسخ الاحتياطي والاستيراد بصيغة JSON")
            ResponsiveActionPair(
                first = { mod ->
                    BackupActionCard(
                        title = "تصدير JSON",
                        description = "تصدير جميع بيانات النظام بصيغة JSON.",
                        buttonLabel = "تصدير نسخة JSON",
                        icon = Icons.Filled.FileUpload,
                        enabled = canModify && !uiState.isBusy,
                        isPrimary = true,
                        testTag = "json_export_button",
                        onClick = { showJsonExportOptionsDialog = true },
                        modifier = mod
                    )
                },
                second = { mod ->
                    BackupActionCard(
                        title = "استيراد JSON",
                        description = "استيراد واستعادة بيانات النظام من ملف JSON.",
                        buttonLabel = "استيراد نسخة JSON",
                        icon = Icons.Filled.FileDownload,
                        enabled = canModify && !uiState.isBusy,
                        isPrimary = false,
                        testTag = "json_import_button",
                        onClick = { importJsonLauncher.launch(arrayOf("application/json", "*/*")) },
                        modifier = mod
                    )
                }
            )

            // F. Backup History
            SectionHeader("سجل النسخ الاحتياطية (${history.size})")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (history.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            "لا توجد نسخ احتياطية مسجلة في السجل حتى الآن.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        history.forEach { entry ->
                            HistoryItemCard(
                                entry = entry,
                                onClick = { backupVm.selectHistoryEntry(entry) }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun ResponsiveActionPair(
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth >= 560.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                first(Modifier.weight(1f))
                second(Modifier.weight(1f))
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BackupActionCard(
    title: String,
    description: String,
    buttonLabel: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    isPrimary: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                minLines = 2
            )
            if (isPrimary) {
                Button(
                    onClick = onClick,
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(testTag)
                ) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(buttonLabel, style = MaterialTheme.typography.labelMedium)
                }
            } else {
                OutlinedButton(
                    onClick = onClick,
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(testTag)
                ) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(buttonLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun HistoryItemCard(
    entry: BackupHistoryEntry,
    onClick: () -> Unit
) {
    val typeLabel = runCatching { BackupType.valueOf(entry.backupType).labelAr }.getOrDefault(entry.backupType)
    val isValid = entry.validationStatus == BackupValidationStatus.VALID.name
    val validLabel = runCatching { BackupValidationStatus.valueOf(entry.validationStatus).labelAr }.getOrDefault(entry.validationStatus)

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = entry.fileName,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$typeLabel • ${entry.createdAt} • ${BackupRestoreViewModel.formatBytes(entry.fileSizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (entry.notes.isNotBlank()) {
                    Text(
                        text = entry.notes,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            StatusBadge(validLabel, isValid)
        }
    }
}

@Composable
private fun ResultBannerCard(
    title: String,
    message: String,
    isError: Boolean,
    details: List<Pair<String, String>> = emptyList(),
    warnings: List<String> = emptyList(),
    onDismiss: () -> Unit
) {
    val accent = if (isError) DebitCrimson else CreditGreen
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = if (isError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = accent
                    )
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = accent)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "إغلاق الرسالة", tint = accent, modifier = Modifier.size(18.dp))
                }
            }
            Text(message, style = MaterialTheme.typography.bodySmall)
            if (details.isNotEmpty()) {
                HorizontalDivider(color = accent.copy(alpha = 0.25f))
                details.forEach { (k, v) -> InfoLine(k, v) }
            }
            if (warnings.isNotEmpty()) {
                HorizontalDivider(color = WarmGold.copy(alpha = 0.4f))
                Text(
                    "السجلات المالية المتعارضة التي تم تخطيها دون استبدال:",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFB45309)
                )
                warnings.take(6).forEach { w ->
                    Text("• $w", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
