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

enum class ScreenMode {
    VIEW,
    EDIT,
    NEW
}

data class ActionToolbarConfig(
    val mode: ScreenMode = ScreenMode.VIEW,
    val onNew: (() -> Unit)? = null,
    val onSave: (() -> Unit)? = null,
    val onEdit: (() -> Unit)? = null,
    val onCancel: (() -> Unit)? = null,
    val onDelete: (() -> Unit)? = null,
    val onPost: (() -> Unit)? = null,
    val onPrint: (() -> Unit)? = null,
    val onImport: (() -> Unit)? = null,
    val isPosted: Boolean = false,
    val hasSelection: Boolean = true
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

    LaunchedEffect(toolbar.mode) {
        if (toolbar.mode == ScreenMode.NEW || toolbar.mode == ScreenMode.EDIT) {
            showDetailOnCompact = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 680.dp

        if (!isWide && showDetailOnCompact) {
            BackHandler {
                if (toolbar.mode != ScreenMode.VIEW && toolbar.onCancel != null) {
                    toolbar.onCancel.invoke()
                } else {
                    showDetailOnCompact = false
                }
            }
        }

        if (isWide) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                        .width(280.dp)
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
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(8.dp)
            ) {
                if (!showDetailOnCompact) {
                    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Top Quick Actions Bar on Mobile List View (New + Import + Print)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                toolbar.onImport?.let {
                                    FilledTonalIconButton(
                                        onClick = it,
                                        modifier = Modifier.size(48.dp).testTag("compact_import_button")
                                    ) {
                                        Icon(Icons.Filled.UploadFile, contentDescription = "استيراد CSV")
                                    }
                                }
                                toolbar.onNew?.let {
                                    Button(
                                        onClick = {
                                            it.invoke()
                                            showDetailOnCompact = true
                                        },
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("compact_new_button")
                                    ) {
                                        Icon(Icons.Filled.Add, contentDescription = "جديد", modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("جديد", style = MaterialTheme.typography.labelMedium)
                                    }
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
                        onBack = {
                            if (toolbar.mode != ScreenMode.VIEW && toolbar.onCancel != null) {
                                toolbar.onCancel.invoke()
                                if (toolbar.mode == ScreenMode.NEW) showDetailOnCompact = false
                            } else {
                                showDetailOnCompact = false
                            }
                        },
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
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "قائمة $title (${items.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(
                        onClick = { if (selectedIndex > 0) onSelectIndex(selectedIndex - 1) },
                        enabled = items.isNotEmpty() && selectedIndex > 0,
                        modifier = Modifier.size(48.dp).testTag("list_prev_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "السابق", modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = { if (selectedIndex < items.lastIndex) onSelectIndex(selectedIndex + 1) },
                        enabled = items.isNotEmpty() && selectedIndex < items.lastIndex,
                        modifier = Modifier.size(48.dp).testTag("list_next_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "التالي", modifier = Modifier.size(18.dp))
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompactTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    label = "بحث بالاسم أو الرقم...",
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "بحث", modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1.35f).testTag("list_search_input")
                )

                if (filterOptions.size > 1) {
                    ExposedDropdownMenuBox(
                        expanded = filterExpanded,
                        onExpandedChange = { filterExpanded = !filterExpanded },
                        modifier = Modifier.weight(1f)
                    ) {
                        CompactTextField(
                            value = selectedFilter,
                            onValueChange = {},
                            readOnly = true,
                            label = "",
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.FilterList,
                                    contentDescription = "تصفية",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.ArrowDropDown,
                                    contentDescription = "تصفية",
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            modifier = Modifier.menuAnchor().fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = filterExpanded,
                            onDismissRequest = { filterExpanded = false }
                        ) {
                            filterOptions.forEach { opt ->
                                DropdownMenuItem(
                                    text = { Text(opt, style = MaterialTheme.typography.bodyMedium) },
                                    onClick = {
                                        onFilterChange(opt)
                                        filterExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            if (items.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Filled.Inbox,
                            contentDescription = "لا توجد سجلات",
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("لا توجد سجلات مطابقة", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(items) { index, item ->
                        val selected = index == selectedIndex
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelectIndex(index) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            border = if (selected) BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary)
                            else BorderStroke(1.dp, Color.Transparent)
                        ) {
                            Box(modifier = Modifier.padding(10.dp)) {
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
    val modeLabel = when (toolbar.mode) {
        ScreenMode.VIEW -> "عرض التفاصيل"
        ScreenMode.EDIT -> "تعديل السجل"
        ScreenMode.NEW -> "إضافة جديد"
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            if (showBackButton) {
                                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "العودة للقائمة")
                                }
                            }
                            Column {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = modeLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        if (toolbar.isPosted) {
                            StatusBadge(text = "مرحّل", isPositive = true)
                        } else if (toolbar.onPost != null && toolbar.hasSelection && toolbar.mode == ScreenMode.VIEW) {
                            StatusBadge(text = "مسودة", isPositive = false)
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        when (toolbar.mode) {
                            ScreenMode.VIEW -> {
                                toolbar.onNew?.let {
                                    ActionChipButton("جديد", Icons.Filled.Add, MaterialTheme.colorScheme.primary, it, "action_new")
                                }
                                if (toolbar.hasSelection && !toolbar.isPosted) {
                                    toolbar.onEdit?.let {
                                        ActionChipButton("تعديل", Icons.Filled.Edit, Color(0xFF0369A1), it, "action_edit")
                                    }
                                    toolbar.onPost?.let {
                                        ActionChipButton("ترحيل", Icons.Filled.CheckCircle, CreditGreen, it, "action_post")
                                    }
                                }
                                if (toolbar.hasSelection) {
                                    toolbar.onPrint?.let {
                                        ActionChipButton("طباعة", Icons.Filled.Print, Color(0xFF7C3AED), it, "action_print")
                                    }
                                }
                                toolbar.onImport?.let {
                                    ActionChipButton("استيراد CSV", Icons.Filled.UploadFile, Color(0xFF0D9488), it, "action_import")
                                }
                                if (toolbar.hasSelection && !toolbar.isPosted) {
                                    toolbar.onDelete?.let {
                                        ActionChipButton("حذف", Icons.Filled.Delete, MaterialTheme.colorScheme.error, it, "action_delete")
                                    }
                                }
                            }
                            ScreenMode.EDIT, ScreenMode.NEW -> {
                                toolbar.onSave?.let {
                                    ActionChipButton("حفظ", Icons.Filled.Save, CreditGreen, it, "action_save")
                                }
                                toolbar.onCancel?.let {
                                    ActionChipButton("إلغاء", Icons.Filled.Close, Color(0xFF475569), it, "action_cancel")
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag(tag),
        shape = RoundedCornerShape(10.dp)
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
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
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = fg
        )
    }
}
