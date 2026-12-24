package com.example.data.server

import com.example.data.network.*
import com.example.ui.AppSection
import com.example.ui.PermissionAction
import com.example.util.MoneyMath
import java.math.BigDecimal
import java.net.URLDecoder

internal suspend fun LocalAccountingApiServer.dispatchPhase3InventoryRoutes(
    auth: LocalAccountingApiServer.AuthenticatedContext,
    method: String,
    path: String,
    queryParams: Map<String, String>,
    body: String
): Pair<Int, String>? = when {
    // Inventory Policy
    method == "GET" && path == "/inventory/policy" -> {
        auth.requireAnyView(
            AppSection.SETTINGS_GENERAL,
            AppSection.INVENTORY_COUNT,
            AppSection.WAREHOUSE_TRANSFERS,
            AppSection.PRODUCT_BATCHES,
            AppSection.SALES_INVOICE,
            AppSection.PURCHASE_INVOICE
        )
        200 to toJsonStr(engine.inventory.getPolicyDto())
    }
    method == "PUT" && path == "/inventory/policy" -> {
        auth.requireAction(AppSection.SETTINGS_GENERAL, PermissionAction.EDIT)
        val dto = parseJsonBody<InventoryPolicyDto>(body)
        200 to toJsonStr(engine.inventory.updatePolicy(dto, auth.entity.username))
    }

    // Warehouses & Details
    method == "GET" && path == "/warehouses" -> {
        auth.requireAnyView(
            AppSection.SETTINGS_WAREHOUSES,
            AppSection.SALES_INVOICE,
            AppSection.PURCHASE_INVOICE,
            AppSection.PRODUCTS,
            AppSection.INVENTORY_COUNT,
            AppSection.WAREHOUSE_TRANSFERS,
            AppSection.STOCK_MOVEMENTS,
            AppSection.PRODUCT_BATCHES,
            AppSection.INVENTORY_VALUATION,
            AppSection.SETTINGS_GENERAL
        )
        val list = engine.inventory.getWarehousesDto()
            .filter { auth.filterBranchMatch(it.branchId) }
        200 to listToJsonStr(list)
    }
    method == "GET" && path.startsWith("/warehouses/") && path.endsWith("/details") -> {
        auth.requireAnyView(AppSection.SETTINGS_WAREHOUSES, AppSection.INVENTORY_VALUATION, AppSection.PRODUCTS)
        val id = parseIdSegment(path.removePrefix("/warehouses/").removeSuffix("/details"))
        val details = engine.inventory.getWarehouseDetails(id)
        auth.requireBranchMatch(details.warehouse.branchId)
        200 to toJsonStr(details)
    }
    method == "POST" && path == "/warehouses" -> {
        auth.requireAction(AppSection.SETTINGS_WAREHOUSES, PermissionAction.ADD)
        val dto = parseJsonBody<WarehouseDto>(body)
        val effectiveBranchId = if (auth.canAccessAllBranches) dto.branchId else auth.entity.branchId
        auth.requireBranchMatch(effectiveBranchId)
        201 to toJsonStr(engine.inventory.saveWarehouse(dto.copy(id = 0, branchId = effectiveBranchId), auth.entity.username))
    }
    method == "PUT" && path.startsWith("/warehouses/") -> {
        auth.requireAction(AppSection.SETTINGS_WAREHOUSES, PermissionAction.EDIT)
        val id = parseIdSegment(path.substringAfterLast("/"))
        val dto = parseJsonBody<WarehouseDto>(body)
        val existing = dao.getWarehouseById(id) ?: throw HttpNotFoundException("المستودع غير موجود")
        auth.requireBranchMatch(existing.branchId)
        val effectiveBranchId = if (auth.canAccessAllBranches) (dto.branchId ?: existing.branchId) else existing.branchId
        200 to toJsonStr(engine.inventory.saveWarehouse(dto.copy(id = id, branchId = effectiveBranchId), auth.entity.username))
    }
    method == "DELETE" && path.startsWith("/warehouses/") -> {
        auth.requireAction(AppSection.SETTINGS_WAREHOUSES, PermissionAction.DELETE)
        val id = parseIdSegment(path.substringAfterLast("/"))
        val existing = dao.getWarehouseById(id) ?: throw HttpNotFoundException("المستودع غير موجود")
        auth.requireBranchMatch(existing.branchId)
        engine.inventory.deleteWarehouse(id, auth.entity.username)
        200 to toJsonStr(ApiStatusResponse(true, "تم حذف المستودع بنجاح"))
    }

    // Barcode Lookup & Product Stock Details
    method == "GET" && path.startsWith("/products/barcode/") -> {
        auth.requireAnyView(
            AppSection.PRODUCTS,
            AppSection.SALES_INVOICE,
            AppSection.PURCHASE_INVOICE,
            AppSection.INVENTORY_COUNT,
            AppSection.WAREHOUSE_TRANSFERS
        )
        val raw = path.removePrefix("/products/barcode/")
        val code = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val res = engine.inventory.lookupByBarcode(code)
        res.product?.let { auth.requireBranchMatch(resolveWhBranchId(it.warehouseId)) }
        200 to toJsonStr(res)
    }
    method == "GET" && path.startsWith("/products/") && path.endsWith("/stock-details") -> {
        auth.requireAnyView(AppSection.PRODUCTS, AppSection.REPORTS_PRODUCTS, AppSection.INVENTORY_VALUATION)
        val id = parseIdSegment(path.removePrefix("/products/").removeSuffix("/stock-details"))
        val details = engine.inventory.getProductStockDetails(id)
        200 to toJsonStr(details)
    }

    // Warehouse Transfers
    method == "GET" && path == "/warehouse-transfers" -> {
        auth.requireAnyView(AppSection.WAREHOUSE_TRANSFERS, AppSection.INVENTORY_COUNT, AppSection.REPORTS_PRODUCTS)
        val list = engine.inventoryControl.getTransfersDto()
            .filter { auth.filterBranchMatch(it.branchId) }
        200 to listToJsonStr(list)
    }
    method == "POST" && path == "/warehouse-transfers" -> {
        auth.requireAction(AppSection.WAREHOUSE_TRANSFERS, PermissionAction.ADD)
        val dto = parseJsonBody<WarehouseTransferDto>(body)
        auth.requireBranchMatch(resolveWhBranchId(dto.fromWarehouseId))
        val saved = engine.inventoryControl.saveTransfer(dto.copy(id = 0), auth.entity.username)
        val finalDto = if (dto.status == "posted") {
            auth.requireAction(AppSection.WAREHOUSE_TRANSFERS, PermissionAction.POST)
            engine.inventoryControl.postTransfer(saved.id, auth.entity.username)
        } else saved
        201 to toJsonStr(finalDto)
    }
    method == "PUT" && path.startsWith("/warehouse-transfers/") -> {
        auth.requireAction(AppSection.WAREHOUSE_TRANSFERS, PermissionAction.EDIT)
        val id = parseIdSegment(path.substringAfterLast("/"))
        val existing = dao.getWarehouseTransferById(id) ?: throw HttpNotFoundException("التحويل المخزني غير موجود")
        auth.requireBranchMatch(existing.branchId)
        val dto = parseJsonBody<WarehouseTransferDto>(body)
        200 to toJsonStr(engine.inventoryControl.saveTransfer(dto.copy(id = id), auth.entity.username))
    }
    method == "POST" && path.startsWith("/warehouse-transfers/") && path.endsWith("/post") -> {
        auth.requireAction(AppSection.WAREHOUSE_TRANSFERS, PermissionAction.POST)
        val id = parseIdSegment(path.removePrefix("/warehouse-transfers/").removeSuffix("/post"))
        val existing = dao.getWarehouseTransferById(id) ?: throw HttpNotFoundException("التحويل المخزني غير موجود")
        auth.requireBranchMatch(existing.branchId)
        200 to toJsonStr(engine.inventoryControl.postTransfer(id, auth.entity.username))
    }
    method == "POST" && path.startsWith("/warehouse-transfers/") && path.endsWith("/reverse") -> {
        auth.requireAction(AppSection.WAREHOUSE_TRANSFERS, PermissionAction.POST)
        val id = parseIdSegment(path.removePrefix("/warehouse-transfers/").removeSuffix("/reverse"))
        val existing = dao.getWarehouseTransferById(id) ?: throw HttpNotFoundException("التحويل المخزني غير موجود")
        auth.requireBranchMatch(existing.branchId)
        200 to toJsonStr(engine.inventoryControl.reverseTransfer(id, auth.entity.username))
    }
    method == "DELETE" && path.startsWith("/warehouse-transfers/") -> {
        auth.requireAction(AppSection.WAREHOUSE_TRANSFERS, PermissionAction.DELETE)
        val id = parseIdSegment(path.substringAfterLast("/"))
        val existing = dao.getWarehouseTransferById(id) ?: throw HttpNotFoundException("التحويل المخزني غير موجود")
        auth.requireBranchMatch(existing.branchId)
        engine.inventoryControl.deleteDraftTransfer(id, auth.entity.username)
        200 to toJsonStr(ApiStatusResponse(true, "تم حذف مسودة التحويل المخزني"))
    }

    // Stock Movements Filtered Ledger
    method == "GET" && path == "/stock-movements" -> {
        auth.requireAnyView(AppSection.STOCK_MOVEMENTS, AppSection.INVENTORY_COUNT, AppSection.PRODUCTS, AppSection.REPORTS_PRODUCTS)
        val whs = dao.getWarehouses().associateBy { it.id }
        val pid = queryParams["productId"]?.toIntOrNull()
        val wid = queryParams["warehouseId"]?.toIntOrNull()
        val list = engine.inventory.getStockMovementsFiltered(
            productId = pid,
            warehouseId = wid,
            movementType = queryParams["movementType"],
            fromDate = queryParams["from"],
            toDate = queryParams["to"]
        ).filter { auth.filterBranchMatch(whs[it.warehouseId]?.branchId) }
        200 to listToJsonStr(list)
    }

    // Product Batches & Expiry Alerts
    method == "GET" && path == "/batches" -> {
        auth.requireAnyView(
            AppSection.PRODUCT_BATCHES,
            AppSection.PRODUCTS,
            AppSection.SALES_INVOICE,
            AppSection.PURCHASE_INVOICE,
            AppSection.WAREHOUSE_TRANSFERS,
            AppSection.INVENTORY_COUNT
        )
        val whs = dao.getWarehouses().associateBy { it.id }
        val list = engine.inventory.getBatchesDto(
            productId = queryParams["productId"]?.toIntOrNull(),
            warehouseId = queryParams["warehouseId"]?.toIntOrNull(),
            status = queryParams["status"]
        ).filter { auth.filterBranchMatch(whs[it.warehouseId]?.branchId) }
        200 to listToJsonStr(list)
    }
    method == "GET" && path == "/batches/alerts" -> {
        auth.requireAnyView(AppSection.PRODUCT_BATCHES, AppSection.PRODUCTS, AppSection.DASHBOARD, AppSection.REPORTS_PRODUCTS)
        200 to toJsonStr(engine.inventory.getExpiryAlertsDto())
    }
    method == "POST" && path == "/batches" -> {
        auth.requireAction(AppSection.PRODUCT_BATCHES, PermissionAction.ADD)
        val dto = parseJsonBody<ProductBatchDto>(body)
        auth.requireBranchMatch(resolveWhBranchId(dto.warehouseId))
        201 to toJsonStr(engine.inventory.saveBatchMetadata(dto, auth.entity.username))
    }

    // Controlled Stock Adjustments
    method == "GET" && path == "/inventory-adjustments" -> {
        auth.requireAnyView(AppSection.INVENTORY_COUNT, AppSection.REPORTS_PRODUCTS)
        val whs = dao.getWarehouses().associateBy { it.id }
        val list = engine.inventoryControl.getAdjustmentsDto()
            .filter { auth.filterBranchMatch(whs[it.warehouseId]?.branchId) }
        200 to listToJsonStr(list)
    }
    method == "POST" && path == "/inventory-adjustments" -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.ADD)
        val dto = parseJsonBody<InventoryAdjustmentDto>(body)
        if (dto.items.isEmpty() || dto.items.any {
                (MoneyMath.bdOrNull(it.actualQtyDecimal) ?: MoneyMath.bdExact(it.actualQty)) < BigDecimal.ZERO
            }
        ) {
            throw HttpValidationException("بنود التسوية المخزنية غير صالحة")
        }
        auth.requireBranchMatch(resolveWhBranchId(dto.warehouseId))
        val saved = engine.inventoryControl.saveAdjustmentDraft(dto.copy(id = 0), auth.entity.username)
        val shouldPost = queryParams["post"] == "true" || dto.status == "posted"
        val res = if (shouldPost) {
            engine.inventoryControl.postAdjustment(saved.id, auth.entity.username)
        } else saved
        201 to toJsonStr(res)
    }
    method == "PUT" && path.startsWith("/inventory-adjustments/") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.EDIT)
        val id = parseIdSegment(path.substringAfterLast("/"))
        val existing = dao.getInventoryAdjustmentById(id) ?: throw HttpNotFoundException("التسوية المخزنية غير موجودة")
        auth.requireBranchMatch(resolveWhBranchId(existing.warehouseId))
        val dto = parseJsonBody<InventoryAdjustmentDto>(body)
        auth.requireBranchMatch(resolveWhBranchId(dto.warehouseId))
        200 to toJsonStr(engine.inventoryControl.saveAdjustmentDraft(dto.copy(id = id), auth.entity.username))
    }
    method == "POST" && path.startsWith("/inventory-adjustments/") && path.endsWith("/post") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.POST)
        val id = parseIdSegment(path.removePrefix("/inventory-adjustments/").removeSuffix("/post"))
        val existing = dao.getInventoryAdjustmentById(id) ?: throw HttpNotFoundException("التسوية المخزنية غير موجودة")
        auth.requireBranchMatch(resolveWhBranchId(existing.warehouseId))
        200 to toJsonStr(engine.inventoryControl.postAdjustment(id, auth.entity.username))
    }
    method == "POST" && path.startsWith("/inventory-adjustments/") && path.endsWith("/reverse") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.POST)
        val id = parseIdSegment(path.removePrefix("/inventory-adjustments/").removeSuffix("/reverse"))
        val existing = dao.getInventoryAdjustmentById(id) ?: throw HttpNotFoundException("التسوية المخزنية غير موجودة")
        auth.requireBranchMatch(resolveWhBranchId(existing.warehouseId))
        200 to toJsonStr(engine.inventoryControl.reverseAdjustment(id, auth.entity.username))
    }
    method == "DELETE" && path.startsWith("/inventory-adjustments/") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.DELETE)
        val id = parseIdSegment(path.substringAfterLast("/"))
        val existing = dao.getInventoryAdjustmentById(id) ?: throw HttpNotFoundException("التسوية المخزنية غير موجودة")
        auth.requireBranchMatch(resolveWhBranchId(existing.warehouseId))
        engine.inventoryControl.deleteDraftAdjustment(id, auth.entity.username)
        200 to toJsonStr(ApiStatusResponse(true, "تم حذف مسودة التسوية المخزنية"))
    }

    // Physical Stock Count Sessions
    method == "GET" && path == "/stock-counts" -> {
        auth.requireAnyView(AppSection.INVENTORY_COUNT, AppSection.REPORTS_PRODUCTS)
        val list = engine.inventoryControl.getCountSessionsDto()
            .filter { auth.filterBranchMatch(it.branchId) }
        200 to listToJsonStr(list)
    }
    method == "POST" && path == "/stock-counts" -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.ADD)
        val dto = parseJsonBody<StockCountSessionDto>(body)
        auth.requireBranchMatch(resolveWhBranchId(dto.warehouseId))
        201 to toJsonStr(engine.inventoryControl.createCountSession(dto.warehouseId, dto.date, dto.note, auth.entity.username))
    }
    method == "PUT" && path.startsWith("/stock-counts/") && path.endsWith("/items") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.EDIT)
        val id = parseIdSegment(path.removePrefix("/stock-counts/").removeSuffix("/items"))
        val existing = dao.getStockCountSessionById(id) ?: throw HttpNotFoundException("جلسة الجرد غير موجودة")
        auth.requireBranchMatch(existing.branchId)
        val req = parseJsonBody<StockCountSessionDto>(body)
        200 to toJsonStr(engine.inventoryControl.updateCountSessionItems(id, req.items, auth.entity.username))
    }
    method == "POST" && path.startsWith("/stock-counts/") && path.endsWith("/scan") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.EDIT)
        val id = parseIdSegment(path.removePrefix("/stock-counts/").removeSuffix("/scan"))
        val existing = dao.getStockCountSessionById(id) ?: throw HttpNotFoundException("جلسة الجرد غير موجودة")
        auth.requireBranchMatch(existing.branchId)
        val req = parseJsonBody<StockCountScanRequest>(body)
        200 to toJsonStr(engine.inventoryControl.scanBarcodeInCountSession(id, req, auth.entity.username))
    }
    method == "POST" && path.startsWith("/stock-counts/") && path.endsWith("/refresh-snapshot") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.EDIT)
        val id = parseIdSegment(path.removePrefix("/stock-counts/").removeSuffix("/refresh-snapshot"))
        val existing = dao.getStockCountSessionById(id) ?: throw HttpNotFoundException("جلسة الجرد غير موجودة")
        auth.requireBranchMatch(existing.branchId)
        200 to toJsonStr(engine.inventoryControl.refreshCountSnapshot(id, auth.entity.username))
    }
    method == "POST" && path.startsWith("/stock-counts/") && path.endsWith("/post") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.POST)
        val id = parseIdSegment(path.removePrefix("/stock-counts/").removeSuffix("/post"))
        val existing = dao.getStockCountSessionById(id) ?: throw HttpNotFoundException("جلسة الجرد غير موجودة")
        auth.requireBranchMatch(existing.branchId)
        val allowConflicts = queryParams["allowConflicts"] == "true"
        200 to toJsonStr(engine.inventoryControl.postCountSession(id, allowConflicts, auth.entity.username))
    }
    method == "POST" && path.startsWith("/stock-counts/") && path.endsWith("/cancel") -> {
        auth.requireAction(AppSection.INVENTORY_COUNT, PermissionAction.DELETE)
        val id = parseIdSegment(path.removePrefix("/stock-counts/").removeSuffix("/cancel"))
        val existing = dao.getStockCountSessionById(id) ?: throw HttpNotFoundException("جلسة الجرد غير موجودة")
        auth.requireBranchMatch(existing.branchId)
        200 to toJsonStr(engine.inventoryControl.cancelCountSession(id, auth.entity.username))
    }

    // Inventory Valuation & GL Reconciliation
    method == "GET" && (path == "/inventory/reconciliation" || path == "/inventory/valuation") -> {
        auth.requireAnyView(AppSection.INVENTORY_VALUATION, AppSection.REPORTS_PRODUCTS, AppSection.REPORTS_FINANCIAL)
        200 to toJsonStr(engine.inventoryControl.getInventoryReconciliationReport())
    }
    else -> null
}
