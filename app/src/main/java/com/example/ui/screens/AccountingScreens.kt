package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.AccountingUiState
import com.example.ui.components.CompactTextField
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusBadge
import com.example.ui.components.fmtMoney
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun ChartOfAccountsScreen(state: AccountingUiState) {
    var search by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf("الكل") }
    val types = listOf("الكل", "ASSET", "LIABILITY", "REVENUE", "EXPENSE", "EQUITY")

    val filtered = remember(state.accounts, search, selectedType) {
        state.accounts.filter { a ->
            val matchText = search.isBlank() || a.name.contains(search, true) || a.code.contains(search)
            val matchType = selectedType == "الكل" || a.type == selectedType
            matchText && matchType
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("الشجرة المحاسبية (دليل الحسابات)")
        CompactTextField(
            value = search,
            onValueChange = { search = it },
            label = "بحث برمز الحساب أو اسمه...",
            modifier = Modifier.fillMaxWidth()
        )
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
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
            items(filtered) { acc ->
                val isParent = !acc.isLeaf
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isParent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = if (isParent) 12.dp else 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(acc.code, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                            Column {
                                Text(acc.name, fontWeight = if (isParent) FontWeight.Bold else FontWeight.SemiBold)
                                Text(
                                    "${accountTypeAr(acc.type)} • ${if (acc.normalBalance == "DEBIT") "طبيعة مدينة" else "طبيعة دائنة"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (acc.isLeaf) {
                            Column(horizontalAlignment = Alignment.End) {
                                Text("${fmtMoney(acc.balance)} ر.س", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold)
                                Text("مدين ${fmtMoney(acc.debitTotal)} | دائن ${fmtMoney(acc.creditTotal)}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun JournalEntriesScreen(state: AccountingUiState) {
    var tab by remember { mutableIntStateOf(0) }
    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("قيود اليومية (${state.journalEntries.size})") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("حركة المخزون (${state.stockMovements.size})") })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("سجل المراجعة (${state.auditLogs.size})") })
        }

        when (tab) {
            0 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                items(state.journalEntries) { je ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("قيد #${je.id}: ${je.description}", fontWeight = FontWeight.Bold)
                                    Text("${je.date} • المصدر: ${je.sourceType}", style = MaterialTheme.typography.bodySmall)
                                }
                                StatusBadge("مرحل", true)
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

fun accountTypeAr(type: String): String = when (type) {
    "ASSET" -> "الأصول"
    "LIABILITY" -> "الخصوم"
    "REVENUE" -> "الإيرادات"
    "EXPENSE" -> "المصاريف"
    "EQUITY" -> "حقوق الملكية"
    else -> "الكل"
}
