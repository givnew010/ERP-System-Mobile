package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.CreditGreenBg
import com.example.ui.theme.DraftAmber
import com.example.ui.theme.DraftAmberBg

data class ActionToolbarConfig(
    val onNew: (() -> Unit)? = null,
    val onSave: (() -> Unit)? = null,
    val onEdit: (() -> Unit)? = null,
    val onDelete: (() -> Unit)? = null,
    val onPost: (() -> Unit)? = null,
    val onPrint: (() -> Unit)? = null,
    val onImport: (() -> Unit)? = null,
    val isPosted: Boolean = false
)

@Composable
fun <T> MasterDetailScreen(
    title: String,
    items: List<T>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    filterOptions: List<String> = listOf("الكل", "نشط", "موقوف"),
    selectedFilter: String = filterOptions.first(),
    onFilterChange: (String) -> Unit = {},
    toolbar: ActionToolbarConfig,
    itemCard: @Composable (item: T, isSelected: Boolean) -> Unit,
    contentBody: @Composable ColumnScope.() -> Unit
) {
    var showDetailOnCompact by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 680.dp

        if (!isWide && showDetailOnCompact) {
            BackHandler { showDetailOnCompact = false }
        }

        if (isWide) {
            // RTL: List section appears on the right (start), Content section on the left (end)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ListSectionPane(
                    title = title,
                    items = items,
                    selectedIndex = selectedIndex,
                    onSelectIndex = { onSelectIndex(it) },
                    searchQuery = searchQuery,
                    onSearchChange = onSearchChange,
                    filterOptions = filterOptions,
                    selectedFilter = selectedFilter,
                    onFilterChange = onFilterChange,
                    itemCard = itemCard,
                    modifier = Modifier
                        .width(300.dp)
                        .fillMaxHeight()
                )
                ContentSectionPane(
                    title = title,
                    toolbar = toolbar,
                    showBackButton = false,
                    onBack = {},
                    contentBody = contentBody,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        } else {
            // Compact Screen: Toggle cleanly between List and Content
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp)
            ) {
                if (!showDetailOnCompact) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (toolbar.onNew != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                Button(
                                    onClick = {
                                        toolbar.onNew.invoke()
                                        showDetailOnCompact = true
                                    },
                                    modifier = Modifier.testTag("compact_new_button")
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = "جديد", modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("جديد")
                                }
                            }
                        }
                        ListSectionPane(
                            title = title,
                            items = items,
                            selectedIndex = selectedIndex,
                            onSelectIndex = {
                                onSelectIndex(it)
                                showDetailOnCompact = true
                            },
                            searchQuery = searchQuery,
                            onSearchChange = onSearchChange,
                            filterOptions = filterOptions,
                            selectedFilter = selectedFilter,
                            onFilterChange = onFilterChange,
                            itemCard = itemCard,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    ContentSectionPane(
                        title = title,
                        toolbar = toolbar,
                        showBackButton = true,
                        onBack = { showDetailOnCompact = false },
                        contentBody = contentBody,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ListSectionPane(
    title: String,
    items: List<T>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    filterOptions: List<String>,
    selectedFilter: String,
    onFilterChange: (String) -> Unit,
    itemCard: @Composable (item: T, isSelected: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var filterExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "قائمة $title (${items.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("بحث بالاسم أو الرقم...") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "بحث") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("list_search_input"),
                shape = RoundedCornerShape(10.dp)
            )

            Spacer(Modifier.height(8.dp))

            // Filter Dropdown + Next/Prev Navigation
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ExposedDropdownMenuBox(
                    expanded = filterExpanded,
                    onExpandedChange = { filterExpanded = !filterExpanded },
                    modifier = Modifier.weight(1f)
                ) {
                    OutlinedTextField(
                        value = selectedFilter,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("تصفية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = filterExpanded) },
                        modifier = Modifier.menuAnchor().fillMaxWidth(),
                        singleLine = true
                    )
                    ExposedDropdownMenu(
                        expanded = filterExpanded,
                        onDismissRequest = { filterExpanded = false }
                    ) {
                        filterOptions.forEach { opt ->
                            DropdownMenuItem(
                                text = { Text(opt) },
                                onClick = {
                                    onFilterChange(opt)
                                    filterExpanded = false
                                }
                            )
                        }
                    }
                }

                // Prev / Next buttons
                FilledTonalIconButton(
                    onClick = { if (selectedIndex > 0) onSelectIndex(selectedIndex - 1) },
                    enabled = items.isNotEmpty() && selectedIndex > 0,
                    modifier = Modifier.size(48.dp).testTag("list_prev_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "السابق")
                }
                FilledTonalIconButton(
                    onClick = { if (selectedIndex < items.lastIndex) onSelectIndex(selectedIndex + 1) },
                    enabled = items.isNotEmpty() && selectedIndex < items.lastIndex,
                    modifier = Modifier.size(48.dp).testTag("list_next_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "التالي")
                }
            }

            Spacer(Modifier.height(10.dp))

            if (items.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Filled.Inbox,
                            contentDescription = "لا توجد سجلات",
                            modifier = Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("لا توجد سجلات مطابقة", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(items) { index, item ->
                        val selected = index == selectedIndex
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectIndex(index) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                            else BorderStroke(1.dp, Color.Transparent)
                        ) {
                            Box(modifier = Modifier.padding(12.dp)) {
                                itemCard(item, selected)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContentSectionPane(
    title: String,
    toolbar: ActionToolbarConfig,
    showBackButton: Boolean,
    onBack: () -> Unit,
    contentBody: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Action Buttons Toolbar
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (showBackButton) {
                                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "العودة للقائمة")
                                }
                            }
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (toolbar.isPosted) {
                            StatusBadge(text = "مرحّل", isPositive = true)
                        } else if (toolbar.onPost != null) {
                            StatusBadge(text = "مسودة", isPositive = false)
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        toolbar.onNew?.let {
                            ActionChipButton("جديد", Icons.Filled.Add, MaterialTheme.colorScheme.primary, it, "action_new")
                        }
                        toolbar.onSave?.let {
                            ActionChipButton("حفظ", Icons.Filled.Save, Color(0xFF0369A1), it, "action_save")
                        }
                        toolbar.onEdit?.let {
                            ActionChipButton("تعديل", Icons.Filled.Edit, Color(0xFF475569), it, "action_edit")
                        }
                        toolbar.onPost?.let {
                            if (!toolbar.isPosted) {
                                ActionChipButton("ترحيل", Icons.Filled.CheckCircle, CreditGreen, it, "action_post")
                            }
                        }
                        toolbar.onPrint?.let {
                            ActionChipButton("طباعة", Icons.Filled.Print, Color(0xFF7C3AED), it, "action_print")
                        }
                        toolbar.onImport?.let {
                            ActionChipButton("استيراد CSV", Icons.Filled.UploadFile, Color(0xFF0D9488), it, "action_import")
                        }
                        toolbar.onDelete?.let {
                            if (!toolbar.isPosted) {
                                ActionChipButton("حذف", Icons.Filled.Delete, MaterialTheme.colorScheme.error, it, "action_delete")
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = contentBody
            )
        }
    }
}

@Composable
private fun ActionChipButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color,
    onClick: () -> Unit,
    tag: String
) {
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = color.copy(alpha = 0.12f),
            contentColor = color
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag(tag)
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun StatusBadge(text: String, isPositive: Boolean) {
    val bg = if (isPositive) CreditGreenBg else DraftAmberBg
    val fg = if (isPositive) CreditGreen else DraftAmber
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = fg
        )
    }
}
