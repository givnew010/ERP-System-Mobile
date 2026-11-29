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
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.AccountingViewModel
import com.example.ui.AppSection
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
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                AlMizanTheme {
                    AccountingApp()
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
            onLogin = { u, p -> vm.login(u, p) }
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

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 700.dp
        var sidebarExpanded by remember(isWide) { mutableStateOf(isWide) }

        if (!isWide && sidebarExpanded) {
            BackHandler { sidebarExpanded = false }
        } else if (state.activeSection != AppSection.DASHBOARD) {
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
                                        Text(
                                            text = "${state.activeSection.groupAr} • API ${if (serverRunning) "متصل" else "..."}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (serverRunning) CreditGreen else MaterialTheme.colorScheme.onSurfaceVariant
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
                            when (state.activeSection) {
                                AppSection.DASHBOARD -> DashboardScreen(
                                    state = state,
                                    onNavigate = { vm.selectSection(it) },
                                    onRefresh = { vm.refreshAll() }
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
                                AppSection.INVENTORY_COUNT -> InventoryCountScreen(state, vm)
                                AppSection.CHART_OF_ACCOUNTS -> ChartOfAccountsScreen(state)
                                AppSection.JOURNAL_ENTRIES -> JournalEntriesScreen(state)
                                AppSection.REPORTS_SALES,
                                AppSection.REPORTS_PRODUCTS,
                                AppSection.REPORTS_SUPPLIERS,
                                AppSection.REPORTS_CUSTOMERS,
                                AppSection.REPORTS_FINANCIAL -> ReportsScreen(state, state.activeSection)
                                AppSection.SETTINGS_USERS,
                                AppSection.SETTINGS_CURRENCIES,
                                AppSection.SETTINGS_BRANCHES,
                                AppSection.SETTINGS_WAREHOUSES,
                                AppSection.SETTINGS_SERVER -> SettingsScreen(state, vm, state.activeSection)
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
