package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
import com.example.ui.LocalActiveSection
import com.example.ui.LocalCurrentUser
import com.example.ui.canView
import com.example.ui.components.AccountStatementDialog
import com.example.ui.components.CollapsibleSidebar
import com.example.ui.screens.*
import com.example.ui.theme.AlMizanTheme
import com.example.ui.theme.CreditGreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: AccountingViewModel = viewModel()
            val generalSettings by vm.generalSettings.collectAsStateWithLifecycle()
            val isDark = when (generalSettings.themeMode) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                AlMizanTheme(darkTheme = isDark) {
                    AccountingApp(vm)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountingApp(vm: AccountingViewModel = viewModel()) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val serverRunning by vm.serverRunning.collectAsStateWithLifecycle()
    val apiMode by vm.apiMode.collectAsStateWithLifecycle()
    val customUrl by vm.customUrl.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.message, state.error) {
        val msg = state.error ?: state.message
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
        }
    }

    val user = state.currentUser
    if (user == null) {
        LoginScreen(
            isLoading = state.isLoading,
            error = state.error,
            serverOnline = serverRunning,
            serverUrl = vm.localServerUrl,
            onLogin = { u, p -> vm.login(u, p) },
            apiMode = apiMode,
            externalUrl = customUrl,
            isTestingConnection = state.isTestingConnection,
            connectionTestResult = state.connectionTestResult,
            onSaveApiConfig = { mode, url -> vm.updateApiConfig(mode, url) },
            onTestConnection = { url -> vm.testExternalConnection(url) },
            onClearConnectionTest = { vm.clearConnectionTestResult() }
        )
        return
    }

    if (state.statementTitle != null) {
        AccountStatementDialog(
            title = state.statementTitle!!,
            lines = state.statementLines,
            onDismiss = { vm.dismissStatement() }
        )
    }

    val firstAllowedSection = remember(user.permissions) {
        AppSection.entries.firstOrNull { user.canView(it) }
    }
    LaunchedEffect(user, state.activeSection, firstAllowedSection) {
        if (!user.canView(state.activeSection) && firstAllowedSection != null) {
            vm.selectSection(firstAllowedSection)
        }
    }

    CompositionLocalProvider(
        LocalCurrentUser provides user,
        LocalActiveSection provides state.activeSection
    ) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 700.dp
        var sidebarExpanded by remember(isWide) { mutableStateOf(isWide) }

        if (!isWide && sidebarExpanded) {
            BackHandler { sidebarExpanded = false }
        } else if (state.activeSection != AppSection.DASHBOARD && user.canView(AppSection.DASHBOARD)) {
            BackHandler { vm.selectSection(AppSection.DASHBOARD) }
        }

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets.safeDrawing
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (isWide) {
                        CollapsibleSidebar(
                            user = user,
                            activeSection = state.activeSection,
                            isExpanded = sidebarExpanded,
                            onToggleExpand = { sidebarExpanded = !sidebarExpanded },
                            onSelectSection = { vm.selectSection(it) },
                            onLogout = { vm.logout() }
                        )
                    }

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        // Top App Bar
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (!isWide) {
                                        IconButton(
                                            onClick = { sidebarExpanded = !sidebarExpanded },
                                            modifier = Modifier.size(48.dp).testTag("navbar_menu_button")
                                        ) {
                                            Icon(Icons.Filled.Menu, contentDescription = "القائمة الجانبية")
                                        }
                                    }
                                    Column {
                                        Text(
                                            text = state.activeSection.titleAr,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        val connectionLabel = if (apiMode == "external") {
                                            "${state.activeSection.groupAr} • خادم خارجي"
                                        } else {
                                            "${state.activeSection.groupAr} • الخادم المحلي ${if (serverRunning) "متصل" else "..."}"
                                        }
                                        val connectionActive = apiMode == "external" || serverRunning
                                        Text(
                                            text = connectionLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (connectionActive) CreditGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (state.isLoading || state.isRefreshing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    IconButton(
                                        onClick = { vm.refreshAll() },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(Icons.Filled.Refresh, contentDescription = "مزامنة البيانات")
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                        // Active Section Content
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            if (!user.canView(state.activeSection)) {
                                Box(
                                    modifier = Modifier.fillMaxSize().padding(24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.Lock,
                                            contentDescription = "لا توجد صلاحية عرض",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(48.dp)
                                        )
                                        Text(
                                            "لا توجد لديك صلاحية عرض للواجهات الحالية",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            textAlign = TextAlign.Center
                                        )
                                        Text(
                                            "يرجى التواصل مع مسؤول النظام لتفعيل الصلاحيات المطلوبة لحسابك.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center
                                        )
                                        Button(
                                            onClick = { vm.logout() },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                        ) {
                                            Text("تسجيل الخروج")
                                        }
                                    }
                                }
                            } else {
                                when (state.activeSection) {
                                    AppSection.DASHBOARD -> DashboardScreen(
                                        state = state,
                                        onNavigate = { vm.selectSection(it) },
                                        onRefresh = { vm.refreshAll() },
                                        onApplyFilter = { f, t, b -> vm.loadDashboardSummary(f, t, b) }
                                    )
                                    AppSection.CUSTOMERS -> CustomersScreen(state, vm)
                                    AppSection.SALES_INVOICE -> SalesInvoiceScreen(state, vm)
                                    AppSection.SALES_RETURN -> SalesReturnScreen(state, vm)
                                    AppSection.SUPPLIERS -> SuppliersScreen(state, vm)
                                    AppSection.PURCHASE_INVOICE -> PurchaseInvoiceScreen(state, vm)
                                    AppSection.PURCHASE_RETURN -> PurchaseReturnScreen(state, vm)
                                    AppSection.CATEGORIES -> CategoriesScreen(state, vm)
                                    AppSection.UNITS -> UnitsScreen(state, vm)
                                    AppSection.PRODUCTS -> ProductsScreen(state, vm)
                                    AppSection.PRODUCT_BATCHES -> ProductBatchesScreen(state, vm)
                                    AppSection.WAREHOUSE_TRANSFERS -> WarehouseTransfersScreen(state, vm)
                                    AppSection.INVENTORY_COUNT -> InventoryCountScreen(state, vm)
                                    AppSection.STOCK_MOVEMENTS -> StockMovementsScreen(state, vm)
                                    AppSection.INVENTORY_VALUATION -> InventoryValuationScreen(state, vm)
                                    AppSection.CHART_OF_ACCOUNTS -> ChartOfAccountsScreen(state, vm)
                                    AppSection.JOURNAL_ENTRIES -> JournalEntriesScreen(state, vm)
                                    AppSection.RECEIPT_VOUCHERS -> ReceiptVouchersScreen(state, vm)
                                    AppSection.PAYMENT_VOUCHERS -> PaymentVouchersScreen(state, vm)
                                    AppSection.EXPENSES -> ExpensesScreen(state, vm)
                                    AppSection.OPENING_BALANCES -> OpeningBalancesScreen(state, vm)
                                    AppSection.FISCAL_PERIODS -> FiscalPeriodsScreen(state, vm)
                                    AppSection.TAX_MANAGEMENT -> TaxManagementScreen(state, vm)
                                    AppSection.REPORTS_SALES,
                                    AppSection.REPORTS_PURCHASES,
                                    AppSection.REPORTS_PRODUCTS,
                                    AppSection.REPORTS_SUPPLIERS,
                                    AppSection.REPORTS_CUSTOMERS,
                                    AppSection.REPORTS_EXPENSES,
                                    AppSection.REPORTS_FINANCIAL,
                                    AppSection.REPORTS_TAX,
                                    AppSection.REPORTS_AGING -> ReportsScreen(state, vm, state.activeSection)
                                    AppSection.SETTINGS_USERS,
                                    AppSection.SETTINGS_CURRENCIES,
                                    AppSection.SETTINGS_BRANCHES,
                                    AppSection.SETTINGS_WAREHOUSES,
                                    AppSection.SETTINGS_GENERAL,
                                    AppSection.SETTINGS_BACKUP -> SettingsScreen(state, vm, state.activeSection)
                                }
                            }
                        }
                    }
                }

                // Overlay Expanded Sidebar on Compact Phones (completely hidden when closed)
                AnimatedVisibility(
                    visible = !isWide && sidebarExpanded,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.45f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { sidebarExpanded = false }
                    )
                }
                AnimatedVisibility(
                    visible = !isWide && sidebarExpanded,
                    enter = slideInHorizontally(initialOffsetX = { it }),
                    exit = slideOutHorizontally(targetOffsetX = { it })
                ) {
                    CollapsibleSidebar(
                        user = user,
                        activeSection = state.activeSection,
                        isExpanded = true,
                        onToggleExpand = { sidebarExpanded = false },
                        onSelectSection = {
                            vm.selectSection(it)
                            sidebarExpanded = false
                        },
                        onLogout = { vm.logout() }
                    )
                }
            }
        }
    }
    }
}
