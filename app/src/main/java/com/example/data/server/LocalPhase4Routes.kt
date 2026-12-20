package com.example.data.server

import com.example.data.network.*
import com.example.ui.AppSection
import com.example.ui.PermissionAction

internal suspend fun LocalAccountingApiServer.dispatchPhase4Routes(
    auth: LocalAccountingApiServer.AuthenticatedContext,
    method: String,
    path: String,
    queryParams: Map<String, String>,
    body: String
): Pair<Int, String>? {
    suspend fun buildReportFilter(): ReportFilterRequest {
        val reqBranch = parseStrictOptionalPositiveId(queryParams["branchId"], "الفرع")
        if (reqBranch != null) {
            auth.requireBranchMatch(reqBranch)
        }
        val effectiveBranch = if (auth.canAccessAllBranches) reqBranch else auth.entity.branchId

        val reqWh = parseStrictOptionalPositiveId(queryParams["warehouseId"], "المستودع")
        if (reqWh != null) {
            val whBranch = resolveWhBranchId(reqWh)
            auth.requireBranchMatch(whBranch)
        }

        val page = queryParams["page"]?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val pageSize = queryParams["pageSize"]?.trim()?.toIntOrNull()?.coerceIn(1, 500) ?: 50
        return ReportFilterRequest(
            fromDate = queryParams["fromDate"]?.trim()?.takeIf { it.isNotEmpty() } ?: queryParams["from"]?.trim()?.takeIf { it.isNotEmpty() },
            toDate = queryParams["toDate"]?.trim()?.takeIf { it.isNotEmpty() } ?: queryParams["to"]?.trim()?.takeIf { it.isNotEmpty() },
            compareFromDate = queryParams["compareFromDate"]?.trim()?.takeIf { it.isNotEmpty() },
            compareToDate = queryParams["compareToDate"]?.trim()?.takeIf { it.isNotEmpty() },
            periodId = parseStrictOptionalPositiveId(queryParams["periodId"], "الفترة المالية"),
            branchId = effectiveBranch,
            warehouseId = reqWh,
            customerId = parseStrictOptionalPositiveId(queryParams["customerId"], "العميل"),
            supplierId = parseStrictOptionalPositiveId(queryParams["supplierId"], "المورد"),
            accountId = parseStrictOptionalPositiveId(queryParams["accountId"], "الحساب"),
            productId = parseStrictOptionalPositiveId(queryParams["productId"], "المنتج"),
            paymentMethod = queryParams["paymentMethod"]?.trim()?.takeIf { it.isNotEmpty() },
            status = queryParams["status"]?.trim()?.takeIf { it.isNotEmpty() },
            taxConfigId = parseStrictOptionalPositiveId(queryParams["taxConfigId"], "إعداد الضريبة"),
            currencyId = parseStrictOptionalPositiveId(queryParams["currencyId"], "العملة"),
            includeZeroBalances = queryParams["includeZeroBalances"]?.trim()?.equals("true", ignoreCase = true) == true,
            search = queryParams["search"]?.trim()?.takeIf { it.isNotEmpty() },
            sortBy = queryParams["sortBy"]?.trim()?.takeIf { it.isNotEmpty() },
            sortDir = queryParams["sortDir"]?.trim()?.takeIf { it.isNotEmpty() } ?: "DESC",
            page = page,
            pageSize = pageSize
        )
    }

    return when {
        // ==================== TAX CONFIG CRUD ====================
        method == "GET" && path == "/tax-configs" -> {
            auth.requireAnyView(
                AppSection.TAX_MANAGEMENT,
                AppSection.SETTINGS_GENERAL,
                AppSection.SALES_INVOICE,
                AppSection.SALES_RETURN,
                AppSection.PURCHASE_INVOICE,
                AppSection.PURCHASE_RETURN,
                AppSection.EXPENSES,
                AppSection.PRODUCTS,
                AppSection.REPORTS_TAX,
                AppSection.REPORTS_SALES,
                AppSection.REPORTS_PURCHASES
            )
            val list = engine.taxEngine.getTaxConfigs()
            val activeOnly = queryParams["activeOnly"]?.equals("true", ignoreCase = true) == true
            200 to listToJsonStr(if (activeOnly) list.filter { it.isActive } else list)
        }
        method == "POST" && path == "/tax-configs" -> {
            auth.requireAction(AppSection.TAX_MANAGEMENT, PermissionAction.ADD)
            val req = parseJsonBody<TaxConfigSaveRequest>(body)
            val created = engine.taxEngine.saveTaxConfig(req.copy(id = 0), auth.entity.username)
            201 to toJsonStr(created)
        }
        method == "PUT" && path.startsWith("/tax-configs/") -> {
            auth.requireAction(AppSection.TAX_MANAGEMENT, PermissionAction.EDIT)
            val id = parseIdSegment(path.substringAfterLast("/"))
            dao.getTaxConfigById(id) ?: throw HttpNotFoundException("إعداد الضريبة غير موجود")
            val req = parseJsonBody<TaxConfigSaveRequest>(body)
            val updated = engine.taxEngine.saveTaxConfig(req.copy(id = id), auth.entity.username)
            200 to toJsonStr(updated)
        }
        method == "POST" && path.startsWith("/tax-configs/") && path.endsWith("/toggle-active") -> {
            auth.requireAction(AppSection.TAX_MANAGEMENT, PermissionAction.EDIT)
            val id = parseIdSegment(path.removePrefix("/tax-configs/").removeSuffix("/toggle-active"))
            dao.getTaxConfigById(id) ?: throw HttpNotFoundException("إعداد الضريبة غير موجود")
            200 to toJsonStr(engine.taxEngine.toggleTaxConfigActive(id, auth.entity.username))
        }
        method == "DELETE" && path.startsWith("/tax-configs/") -> {
            auth.requireAction(AppSection.TAX_MANAGEMENT, PermissionAction.DELETE)
            val id = parseIdSegment(path.substringAfterLast("/"))
            dao.getTaxConfigById(id) ?: throw HttpNotFoundException("إعداد الضريبة غير موجود")
            engine.taxEngine.deleteTaxConfig(id, auth.entity.username)
            200 to toJsonStr(ApiStatusResponse(true, "تم حذف إعداد الضريبة"))
        }

        // ==================== PHASE 4 REPORTS ====================
        method == "GET" && path == "/reports/trial-balance" -> {
            auth.requireAnyView(AppSection.REPORTS_FINANCIAL, AppSection.CHART_OF_ACCOUNTS)
            200 to toJsonStr(engine.reporting.getTrialBalanceReport(buildReportFilter()))
        }
        method == "GET" && path == "/reports/general-ledger" -> {
            auth.requireAnyView(AppSection.REPORTS_FINANCIAL, AppSection.CHART_OF_ACCOUNTS)
            val filter = buildReportFilter()
            val accId = filter.accountId ?: throw HttpValidationException("معرف الحساب (accountId) مطلوب")
            dao.getAccountById(accId) ?: throw HttpNotFoundException("الحساب غير موجود")
            200 to toJsonStr(engine.reporting.getGeneralLedgerReport(filter))
        }
        method == "GET" && path == "/reports/profit-loss" -> {
            auth.requireAnyView(AppSection.REPORTS_FINANCIAL, AppSection.DASHBOARD)
            200 to toJsonStr(engine.reporting.getProfitAndLossReport(buildReportFilter()))
        }
        method == "GET" && path == "/reports/balance-sheet" -> {
            auth.requireView(AppSection.REPORTS_FINANCIAL)
            val rawAsOf = queryParams["asOf"]?.takeIf { it.isNotBlank() }
                ?: queryParams["toDate"]?.takeIf { it.isNotBlank() }
            val filter = buildReportFilter().copy(toDate = rawAsOf ?: buildReportFilter().toDate)
            200 to toJsonStr(engine.reporting.getBalanceSheetReport(filter))
        }
        method == "GET" && path == "/reports/cash-flow" -> {
            auth.requireAnyView(AppSection.REPORTS_FINANCIAL, AppSection.REPORTS_AGING)
            200 to toJsonStr(engine.reporting.getCashFlowReport(buildReportFilter()))
        }
        method == "GET" && path == "/reports/sales" -> {
            auth.requireAnyView(AppSection.REPORTS_SALES, AppSection.REPORTS_CUSTOMERS, AppSection.SALES_INVOICE)
            200 to toJsonStr(engine.reporting.getSalesReport(buildReportFilter()))
        }
        method == "GET" && path == "/reports/purchases" -> {
            auth.requireAnyView(AppSection.REPORTS_PURCHASES, AppSection.REPORTS_SUPPLIERS, AppSection.PURCHASE_INVOICE)
            200 to toJsonStr(engine.reporting.getPurchaseReport(buildReportFilter()))
        }
        method == "GET" && path == "/reports/partner-statement" -> {
            val type = (queryParams["partnerType"] ?: queryParams["type"] ?: "").lowercase()
            if (type == "supplier") {
                auth.requireAnyView(AppSection.REPORTS_SUPPLIERS, AppSection.REPORTS_PURCHASES, AppSection.SUPPLIERS, AppSection.REPORTS_AGING)
            } else if (type == "customer") {
                auth.requireAnyView(AppSection.REPORTS_CUSTOMERS, AppSection.REPORTS_SALES, AppSection.CUSTOMERS, AppSection.REPORTS_AGING)
            } else {
                throw HttpValidationException("نوع الطرف غير صالح (customer أو supplier)")
            }
            val filter = buildReportFilter()
            val partnerIdParam = parseStrictOptionalPositiveId(queryParams["partnerId"], "الطرف")
            val pid = if (type == "supplier") (filter.supplierId ?: partnerIdParam)
            else (filter.customerId ?: partnerIdParam)
            if (pid == null || pid <= 0) throw HttpValidationException("معرف العميل أو المورد مطلوب")
            val adjusted = if (type == "supplier") filter.copy(supplierId = pid, search = type)
            else filter.copy(customerId = pid, search = type)
            if (type == "supplier") {
                dao.getSupplierById(pid) ?: throw HttpNotFoundException("المورد غير موجود")
            } else {
                dao.getCustomerById(pid) ?: throw HttpNotFoundException("العميل غير موجود")
            }
            200 to toJsonStr(engine.reporting.getPartnerStatementReport(type, pid, adjusted))
        }
        method == "GET" && path == "/reports/expenses" -> {
            auth.requireAnyView(AppSection.REPORTS_EXPENSES, AppSection.REPORTS_FINANCIAL, AppSection.EXPENSES)
            200 to toJsonStr(engine.reporting.getExpenseReport(buildReportFilter()))
        }
        method == "GET" && path == "/reports/inventory" -> {
            auth.requireAnyView(AppSection.REPORTS_PRODUCTS, AppSection.INVENTORY_VALUATION, AppSection.PRODUCTS)
            200 to toJsonStr(engine.reporting.getInventoryReport(buildReportFilter()))
        }
        method == "GET" && path == "/reports/tax" -> {
            auth.requireAnyView(AppSection.REPORTS_TAX, AppSection.REPORTS_FINANCIAL)
            200 to toJsonStr(engine.reporting.getTaxReport(buildReportFilter()))
        }
        method == "GET" && path == "/reports/tax-reconciliation" -> {
            auth.requireAnyView(AppSection.REPORTS_TAX, AppSection.REPORTS_FINANCIAL)
            200 to toJsonStr(engine.reporting.getTaxReconciliationReport(buildReportFilter()))
        }
        else -> null
    }
}
