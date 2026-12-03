package com.example.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AssignmentReturn
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.data.network.SectionPermissionDto
import com.example.data.network.UserDto

enum class PermissionAction(val labelAr: String) {
    VIEW("عرض"),
    ADD("إضافة"),
    EDIT("تعديل"),
    DELETE("حذف"),
    POST("ترحيل"),
    PRINT("طباعة")
}

enum class AppSection(
    val route: String,
    val titleAr: String,
    val groupAr: String,
    val icon: ImageVector
) {
    DASHBOARD("dashboard", "الرئيسية", "الرئيسية", Icons.Filled.Dashboard),
    CUSTOMERS("customers", "العملاء", "المبيعات", Icons.Filled.People),
    SALES_INVOICE("sales_invoice", "فاتورة المبيعات", "المبيعات", Icons.Filled.PointOfSale),
    SALES_RETURN("sales_return", "مردود المبيعات", "المبيعات", Icons.AutoMirrored.Filled.AssignmentReturn),
    RECEIPT_VOUCHERS("receipt_vouchers", "سندات القبض", "المبيعات", Icons.Filled.Payments),
    SUPPLIERS("suppliers", "الموردين", "المشتريات", Icons.Filled.LocalShipping),
    PURCHASE_INVOICE("purchase_invoice", "فاتورة المشتريات", "المشتريات", Icons.Filled.ShoppingCart),
    PURCHASE_RETURN("purchase_return", "مردود المشتريات", "المشتريات", Icons.Filled.Replay),
    PAYMENT_VOUCHERS("payment_vouchers", "سندات الصرف", "المشتريات", Icons.Filled.RequestQuote),
    CATEGORIES("categories", "التصنيفات", "إدارة المنتجات", Icons.Filled.Category),
    UNITS("units", "الوحدات", "إدارة المنتجات", Icons.Filled.Straighten),
    PRODUCTS("products", "المنتجات", "إدارة المنتجات", Icons.Filled.Inventory2),
    PRODUCT_BATCHES("product_batches", "الدفعات والصلاحية", "إدارة المنتجات", Icons.Filled.EventNote),
    WAREHOUSE_TRANSFERS("warehouse_transfers", "التحويلات المخزنية", "إدارة المنتجات", Icons.Filled.SwapHoriz),
    INVENTORY_COUNT("inventory_count", "الجرد والتسويات", "إدارة المنتجات", Icons.Filled.FactCheck),
    STOCK_MOVEMENTS("stock_movements", "دفتر حركة المخزون", "إدارة المنتجات", Icons.Filled.History),
    CHART_OF_ACCOUNTS("chart_of_accounts", "الشجرة المحاسبية", "المحاسبة", Icons.Filled.AccountTree),
    JOURNAL_ENTRIES("journal_entries", "دفتر اليومية", "المحاسبة", Icons.AutoMirrored.Filled.ReceiptLong),
    EXPENSES("expenses", "المصاريف", "المحاسبة", Icons.Filled.Receipt),
    OPENING_BALANCES("opening_balances", "الأرصدة الافتتاحية", "المحاسبة", Icons.Filled.LibraryAddCheck),
    FISCAL_PERIODS("fiscal_periods", "الفترات والإقفال", "المحاسبة", Icons.Filled.DateRange),
    REPORTS_SALES("reports_sales", "تقارير المبيعات", "التقارير", Icons.Filled.BarChart),
    REPORTS_PURCHASES("reports_purchases", "تقارير المشتريات", "التقارير", Icons.Filled.ShoppingBag),
    REPORTS_PRODUCTS("reports_products", "تقارير المنتجات", "التقارير", Icons.Filled.Inventory),
    INVENTORY_VALUATION("inventory_valuation", "تقييم ومطابقة المخزون", "التقارير", Icons.Filled.Assessment),
    REPORTS_SUPPLIERS("reports_suppliers", "تقارير الموردين", "التقارير", Icons.Filled.Assessment),
    REPORTS_CUSTOMERS("reports_customers", "تقارير العملاء", "التقارير", Icons.AutoMirrored.Filled.ListAlt),
    REPORTS_EXPENSES("reports_expenses", "تقارير المصروفات", "التقارير", Icons.Filled.Paid),
    REPORTS_FINANCIAL("reports_financial", "التقارير المالية", "التقارير", Icons.Filled.AccountBalance),
    REPORTS_TAX("reports_tax", "التقارير الضريبية والمطابقة", "التقارير", Icons.Filled.Percent),
    REPORTS_AGING("reports_aging", "أعمار الديون والنقدية", "التقارير", Icons.Filled.QueryStats),
    SETTINGS_USERS("settings_users", "المستخدمين", "الإعدادات", Icons.Filled.ManageAccounts),
    SETTINGS_CURRENCIES("settings_currencies", "العملات", "الإعدادات", Icons.Filled.CurrencyExchange),
    SETTINGS_BRANCHES("settings_branches", "الفروع", "الإعدادات", Icons.Filled.Store),
    SETTINGS_WAREHOUSES("settings_warehouses", "المستودعات", "الإعدادات", Icons.Filled.Warehouse),
    TAX_MANAGEMENT("tax_management", "إدارة الضرائب", "الإعدادات", Icons.Filled.Percent),
    SETTINGS_GENERAL("settings_general", "الإعدادات العامة", "الإعدادات", Icons.Filled.Settings),
    SETTINGS_BACKUP("settings_backup", "النسخ الاحتياطي واستعادة البيانات", "الإعدادات", Icons.Filled.Backup)
}

fun AppSection.supportedActions(): List<PermissionAction> = when (this) {
    AppSection.DASHBOARD -> listOf(PermissionAction.VIEW)
    AppSection.CHART_OF_ACCOUNTS -> listOf(PermissionAction.VIEW, PermissionAction.ADD, PermissionAction.EDIT, PermissionAction.DELETE, PermissionAction.PRINT)
    AppSection.JOURNAL_ENTRIES,
    AppSection.RECEIPT_VOUCHERS,
    AppSection.PAYMENT_VOUCHERS,
    AppSection.EXPENSES,
    AppSection.OPENING_BALANCES -> listOf(PermissionAction.VIEW, PermissionAction.ADD, PermissionAction.EDIT, PermissionAction.DELETE, PermissionAction.POST, PermissionAction.PRINT)
    AppSection.FISCAL_PERIODS -> listOf(PermissionAction.VIEW, PermissionAction.ADD, PermissionAction.EDIT, PermissionAction.POST)
    AppSection.CUSTOMERS,
    AppSection.SUPPLIERS,
    AppSection.PRODUCTS -> listOf(PermissionAction.VIEW, PermissionAction.ADD, PermissionAction.EDIT, PermissionAction.DELETE, PermissionAction.PRINT)
    AppSection.SALES_INVOICE,
    AppSection.SALES_RETURN,
    AppSection.PURCHASE_INVOICE,
    AppSection.PURCHASE_RETURN -> listOf(PermissionAction.VIEW, PermissionAction.ADD, PermissionAction.EDIT, PermissionAction.DELETE, PermissionAction.POST, PermissionAction.PRINT)
    AppSection.CATEGORIES,
    AppSection.UNITS,
    AppSection.SETTINGS_USERS,
    AppSection.SETTINGS_CURRENCIES,
    AppSection.SETTINGS_BRANCHES,
    AppSection.SETTINGS_WAREHOUSES,
    AppSection.TAX_MANAGEMENT -> listOf(PermissionAction.VIEW, PermissionAction.ADD, PermissionAction.EDIT, PermissionAction.DELETE)
    AppSection.INVENTORY_COUNT,
    AppSection.WAREHOUSE_TRANSFERS -> listOf(PermissionAction.VIEW, PermissionAction.ADD, PermissionAction.EDIT, PermissionAction.DELETE, PermissionAction.POST, PermissionAction.PRINT)
    AppSection.PRODUCT_BATCHES -> listOf(PermissionAction.VIEW, PermissionAction.ADD, PermissionAction.EDIT)
    AppSection.STOCK_MOVEMENTS,
    AppSection.INVENTORY_VALUATION,
    AppSection.REPORTS_SALES,
    AppSection.REPORTS_PURCHASES,
    AppSection.REPORTS_PRODUCTS,
    AppSection.REPORTS_SUPPLIERS,
    AppSection.REPORTS_CUSTOMERS,
    AppSection.REPORTS_EXPENSES,
    AppSection.REPORTS_FINANCIAL,
    AppSection.REPORTS_TAX,
    AppSection.REPORTS_AGING -> listOf(PermissionAction.VIEW, PermissionAction.PRINT)
    AppSection.SETTINGS_GENERAL,
    AppSection.SETTINGS_BACKUP -> listOf(PermissionAction.VIEW, PermissionAction.EDIT)
}

fun defaultAllPermissions(): List<SectionPermissionDto> = AppSection.entries.map {
    SectionPermissionDto(
        sectionRoute = it.route,
        canView = true,
        canAdd = true,
        canEdit = true,
        canDelete = true,
        canPost = true,
        canPrint = true
    )
}

fun defaultNonePermissions(): List<SectionPermissionDto> = AppSection.entries.map {
    SectionPermissionDto(
        sectionRoute = it.route,
        canView = false,
        canAdd = false,
        canEdit = false,
        canDelete = false,
        canPost = false,
        canPrint = false
    )
}

fun defaultAccountantPermissions(): List<SectionPermissionDto> = AppSection.entries.map { sec ->
    val restricted = sec == AppSection.SETTINGS_USERS ||
        sec == AppSection.SETTINGS_GENERAL ||
        sec == AppSection.SETTINGS_BACKUP ||
        sec == AppSection.TAX_MANAGEMENT
    SectionPermissionDto(
        sectionRoute = sec.route,
        canView = !restricted,
        canAdd = !restricted,
        canEdit = !restricted,
        canDelete = !restricted,
        canPost = !restricted,
        canPrint = !restricted
    )
}

fun UserDto.permissionFor(section: AppSection): SectionPermissionDto {
    if (permissions.isEmpty()) {
        return SectionPermissionDto(
            sectionRoute = section.route,
            canView = true,
            canAdd = true,
            canEdit = true,
            canDelete = true,
            canPost = true,
            canPrint = true
        )
    }
    val exact = permissions.firstOrNull { it.sectionRoute == section.route }
    if (exact != null) return exact
    val fallbackParentRoute = when (section) {
        AppSection.SETTINGS_BACKUP -> AppSection.SETTINGS_GENERAL.route
        AppSection.TAX_MANAGEMENT -> AppSection.SETTINGS_GENERAL.route
        AppSection.RECEIPT_VOUCHERS -> AppSection.SALES_INVOICE.route
        AppSection.PAYMENT_VOUCHERS -> AppSection.PURCHASE_INVOICE.route
        AppSection.EXPENSES,
        AppSection.OPENING_BALANCES,
        AppSection.FISCAL_PERIODS -> AppSection.JOURNAL_ENTRIES.route
        AppSection.REPORTS_AGING,
        AppSection.REPORTS_EXPENSES,
        AppSection.REPORTS_TAX -> AppSection.REPORTS_FINANCIAL.route
        AppSection.REPORTS_PURCHASES -> AppSection.REPORTS_SUPPLIERS.route
        AppSection.WAREHOUSE_TRANSFERS -> AppSection.INVENTORY_COUNT.route
        AppSection.STOCK_MOVEMENTS,
        AppSection.PRODUCT_BATCHES -> AppSection.PRODUCTS.route
        AppSection.INVENTORY_VALUATION -> AppSection.REPORTS_PRODUCTS.route
        else -> null
    }
    if (fallbackParentRoute != null) {
        val parent = permissions.firstOrNull { it.sectionRoute == fallbackParentRoute }
        if (parent != null) return parent.copy(sectionRoute = section.route)
    }
    return SectionPermissionDto(
        sectionRoute = section.route,
        canView = false,
        canAdd = false,
        canEdit = false,
        canDelete = false,
        canPost = false,
        canPrint = false
    )
}

fun UserDto.hasPermission(section: AppSection, action: PermissionAction): Boolean {
    val perm = permissionFor(section)
    if (!perm.canView) return false
    return when (action) {
        PermissionAction.VIEW -> perm.canView
        PermissionAction.ADD -> perm.canAdd
        PermissionAction.EDIT -> perm.canEdit
        PermissionAction.DELETE -> perm.canDelete
        PermissionAction.POST -> perm.canPost
        PermissionAction.PRINT -> perm.canPrint
    }
}

fun UserDto.canView(section: AppSection): Boolean = permissionFor(section).canView

val LocalCurrentUser = compositionLocalOf<UserDto?> { null }
val LocalActiveSection = staticCompositionLocalOf { AppSection.DASHBOARD }
