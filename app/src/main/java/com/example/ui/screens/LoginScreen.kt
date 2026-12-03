package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.data.network.ConnectionCheckResult
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.WarmGoldBright

@Composable
fun LoginScreen(
    isLoading: Boolean,
    error: String?,
    serverOnline: Boolean,
    serverUrl: String,
    onLogin: (String, String) -> Unit,
    apiMode: String = "local",
    externalUrl: String = "",
    isTestingConnection: Boolean = false,
    connectionTestResult: ConnectionCheckResult? = null,
    onSaveApiConfig: (String, String) -> Unit = { _, _ -> },
    onTestConnection: (String) -> Unit = {},
    onClearConnectionTest: () -> Unit = {}
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var showServerDialog by remember { mutableStateOf(false) }

    val isExternal = apiMode == "external"
    val activeEndpointLabel = if (isExternal) externalUrl else serverUrl
    val pillPositive = if (isExternal) true else serverOnline

    if (showServerDialog) {
        var draftMode by remember(apiMode) { mutableStateOf(apiMode) }
        var draftUrl by remember(externalUrl) { mutableStateOf(externalUrl) }
        AlertDialog(
            onDismissRequest = {
                showServerDialog = false
                onClearConnectionTest()
            },
            icon = {
                Icon(
                    imageVector = Icons.Filled.Dns,
                    contentDescription = "إعدادات الخادم",
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text("إعدادات الاتصال بالخادم", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "اختر وضع التشغيل: محلي (SQLite مدمج على الجهاز) أو خارجي (خادم PostgreSQL عبر REST API).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = draftMode == "local",
                            onClick = {
                                draftMode = "local"
                                onClearConnectionTest()
                            },
                            label = { Text("محلي", style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.testTag("login_mode_local_chip")
                        )
                        FilterChip(
                            selected = draftMode == "external",
                            onClick = {
                                draftMode = "external"
                                onClearConnectionTest()
                            },
                            label = { Text("خادم خارجي", style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.testTag("login_mode_external_chip")
                        )
                    }

                    if (draftMode == "external") {
                        OutlinedTextField(
                            value = draftUrl,
                            onValueChange = { draftUrl = it },
                            label = { Text("رابط الخادم الخارجي (API Base URL)") },
                            placeholder = { Text("https://erp.example.com/api/v1/") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("login_external_url_input"),
                            shape = RoundedCornerShape(10.dp)
                        )
                        Text(
                            text = if (BuildConfig.DEBUG) {
                                "في الإنتاج يلزم HTTPS. في وضع التطوير (Debug) يمكن استخدام http://10.0.2.2:3000/api/v1/ لمحاكي أندرويد."
                            } else {
                                "يتطلب الاتصال الخارجي بروتوكول HTTPS موثوقاً (مثال: https://erp.example.com/api/v1/)."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (BuildConfig.DEBUG) {
                            AssistChip(
                                onClick = { draftUrl = "http://10.0.2.2:3000/api/v1/" },
                                label = {
                                    Text(
                                        "استخدام رابط المحاكي (10.0.2.2:3000)",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            )
                        }
                        OutlinedButton(
                            onClick = { onTestConnection(draftUrl) },
                            enabled = !isTestingConnection && draftUrl.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("login_test_connection_button")
                        ) {
                            if (isTestingConnection) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("جارٍ اختبار الاتصال...")
                            } else {
                                Icon(Icons.Filled.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("اختبار الاتصال بالخادم")
                            }
                        }
                        connectionTestResult?.let { res ->
                            val accent = if (res.ok) CreditGreen else DebitCrimson
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = accent.copy(alpha = 0.1f),
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth().testTag("login_connection_test_result")
                            ) {
                                Text(
                                    text = res.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = accent,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "سيتم الاتصال بالخادم المحلي المدمج مع قاعدة بيانات SQLite الخاصة بالجهاز ($serverUrl).",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSaveApiConfig(draftMode, draftUrl)
                        showServerDialog = false
                    },
                    enabled = draftMode == "local" || draftUrl.isNotBlank(),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("login_save_connection_button")
                ) {
                    Text("حفظ وتطبيق")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showServerDialog = false
                        onClearConnectionTest()
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("إلغاء")
                }
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF0A2B2C), Color(0xFF0F3D3E), Color(0xFF155354))
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp)
        ) {
            Column(
                modifier = Modifier.padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF0F3D3E)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.AccountBalance,
                        contentDescription = "شعار نظام البسيط المحاسبي والمخزني",
                        tint = WarmGoldBright,
                        modifier = Modifier.size(34.dp)
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "نظام البسيط المحاسبي والمخزني",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "النظام المتكامل للمحاسبة وإدارة المخزون",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Server Status Pill
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (pillPositive) CreditGreen.copy(alpha = 0.12f) else MaterialTheme.colorScheme.errorContainer
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (isExternal) Icons.Filled.CloudSync else if (serverOnline) Icons.Filled.CloudDone else Icons.Filled.CloudQueue,
                            contentDescription = "حالة الخادم",
                            tint = if (pillPositive) CreditGreen else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = when {
                                isExternal -> "وضع الخادم الخارجي ($activeEndpointLabel)"
                                serverOnline -> "الخادم المحلي متصل ($activeEndpointLabel)"
                                else -> "جاري تشغيل خادم الـ API..."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = if (isExternal) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                            color = if (pillPositive) CreditGreen else MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                TextButton(
                    onClick = { showServerDialog = true },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("login_server_settings_button")
                ) {
                    Icon(Icons.Filled.SettingsEthernet, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isExternal) "تغيير الخادم الخارجي / التبديل للمحلي" else "الربط بخادم خارجي (PostgreSQL API)")
                }

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("اسم المستخدم") },
                    leadingIcon = { Icon(Icons.Filled.Person, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("username_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("كلمة المرور") },
                    leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = "إظهار كلمة المرور"
                            )
                        }
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("password_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                if (!error.isNullOrBlank()) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                Button(
                    onClick = { onLogin(username, password) },
                    enabled = !isLoading && username.isNotBlank() && password.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("login_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Login, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("تسجيل الدخول للنظام", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
