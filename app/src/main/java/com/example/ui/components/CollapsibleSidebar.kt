package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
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
import com.example.data.network.UserDto
import com.example.ui.AppSection
import com.example.ui.canView
import com.example.ui.theme.WarmGoldBright

@Composable
fun CollapsibleSidebar(
    user: UserDto,
    activeSection: AppSection,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onSelectSection: (AppSection) -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier
) {
    val groups = remember(user.permissions) {
        AppSection.entries.filter { user.canView(it) }.groupBy { it.groupAr }
    }
    var expandedGroups by remember {
        mutableStateOf(setOf("الرئيسية", "المبيعات", "المشتريات", "إدارة المنتجات", "المحاسبة", "التقارير", "الإعدادات"))
    }

    Surface(
        modifier = modifier
            .fillMaxHeight()
            .width(if (isExpanded) 256.dp else 72.dp)
            .animateContentSize(),
        color = MaterialTheme.colorScheme.primary,
        contentColor = Color.White,
        tonalElevation = 4.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 8.dp, horizontal = 8.dp)
        ) {
            // Header + Collapse/Expand Toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (isExpanded) Arrangement.SpaceBetween else Arrangement.Center
            ) {
                if (isExpanded) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(WarmGoldBright),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AccountBalance,
                                contentDescription = "شعار نظام البسيط المحاسبي والمخزني",
                                tint = Color(0xFF0F3D3E),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "نظام البسيط المحاسبي والمخزني",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "إدارة الحسابات والمخزون",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("sidebar_toggle_button")
                ) {
                    Icon(
                        imageVector = if (isExpanded) Icons.Filled.MenuOpen else Icons.Filled.Menu,
                        contentDescription = if (isExpanded) "طي القائمة الجانبية" else "فتح القائمة الجانبية",
                        tint = Color.White
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.14f), modifier = Modifier.padding(vertical = 4.dp))

            // Scrollable Navigation Sections
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                groups.forEach { (groupName, items) ->
                    if (isExpanded && items.size > 1) {
                        val isGroupOpen = expandedGroups.contains(groupName)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    expandedGroups = if (isGroupOpen) expandedGroups - groupName else expandedGroups + groupName
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = groupName,
                                style = MaterialTheme.typography.labelMedium,
                                color = WarmGoldBright,
                                fontWeight = FontWeight.Bold
                            )
                            Icon(
                                imageVector = if (isGroupOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = groupName,
                                tint = WarmGoldBright,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = isGroupOpen) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                items.forEach { section ->
                                    SidebarNavItem(
                                        section = section,
                                        selected = activeSection == section,
                                        isExpanded = true,
                                        onClick = { onSelectSection(section) }
                                    )
                                }
                            }
                        }
                    } else {
                        items.forEach { section ->
                            SidebarNavItem(
                                section = section,
                                selected = activeSection == section,
                                isExpanded = isExpanded,
                                onClick = { onSelectSection(section) }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.14f), modifier = Modifier.padding(vertical = 6.dp))

            // User Profile + Logout
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (isExpanded) Arrangement.SpaceBetween else Arrangement.Center
            ) {
                if (isExpanded) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(WarmGoldBright),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = user.name.take(1),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF0F3D3E)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = user.name,
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = user.role.ifBlank { "بدون دور وظيفي" },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onLogout,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("logout_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = "تسجيل الخروج",
                        tint = Color(0xFFFCA5A5)
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarNavItem(
    section: AppSection,
    selected: Boolean,
    isExpanded: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent
    val tint = if (selected) WarmGoldBright else Color.White.copy(alpha = 0.88f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = if (isExpanded) 12.dp else 0.dp, vertical = 10.dp)
            .testTag("nav_${section.route}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (isExpanded) Arrangement.Start else Arrangement.Center
    ) {
        Icon(
            imageVector = section.icon,
            contentDescription = section.titleAr,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        if (isExpanded) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = section.titleAr,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) Color.White else Color.White.copy(alpha = 0.88f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
