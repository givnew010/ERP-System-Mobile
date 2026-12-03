package com.example.data.server

import androidx.room.withTransaction
import com.example.data.local.*
import com.example.data.network.*
import com.example.util.BatchAllocationCandidate
import com.example.util.BatchAllocationResult
import com.example.util.InventoryMath
import com.example.util.MoneyMath
import kotlin.math.abs

class InventoryEngine(internal val engine: AccountingEngine) {
    internal val db: AppDatabase get() = engine.db
    internal val dao: AccountingDao get() = engine.dao

    // ==================== POLICY ====================

    suspend fun ensurePolicy(): InventoryPolicyEntity {
        val existing = dao.getInventoryPolicy()
        if (existing != null) return existing
        val def = InventoryPolicyEntity(
            id = 1,
            allowNegativeStock = false,
            costingMethod = "WAC",
            expiryWarningDays = 30,
            blockExpiredIssue = true,
            allocationPolicy = "FEFO",
            enforceBatchOnTracked = true,
            updatedBy = "النظام",
            updatedAt = engine.nowTimestamp()
        )
        dao.saveInventoryPolicy(def)
        return def
    }

    suspend fun getPolicyDto(): InventoryPolicyDto {
        val p = ensurePolicy()
        return InventoryPolicyDto(
            id = p.id,
            allowNegativeStock = p.allowNegativeStock,
            costingMethod = p.costingMethod,
            expiryWarningDays = p.expiryWarningDays,
            blockExpiredIssue = p.blockExpiredIssue,
            allocationPolicy = p.allocationPolicy,
            enforceBatchOnTracked = p.enforceBatchOnTracked,
            updatedBy = p.updatedBy,
            updatedAt = p.updatedAt
        )
    }

    suspend fun updatePolicy(dto: InventoryPolicyDto, actor: String = "النظام"): InventoryPolicyDto {
        val method = dto.costingMethod.uppercase().ifBlank { "WAC" }
        if (method != "WAC") {
            throw IllegalStateException("طريقة التقييم المعتمدة حالياً هي المتوسط المرجح (WAC) فقط")
        }
        val alloc = dto.allocationPolicy.uppercase().ifBlank { "FEFO" }
        if (alloc !in listOf("FEFO", "FIFO")) {
            throw IllegalStateException("سياسة الصرف يجب أن تكون FEFO أو FIFO")
        }
        if (dto.expiryWarningDays < 0 || dto.expiryWarningDays > 3650) {
            throw IllegalStateException("أيام التنبيه قبل الانتهاء يجب أن تكون بين 0 و 3650 يوماً")
        }
        val updated = InventoryPolicyEntity(
            id = 1,
            allowNegativeStock = dto.allowNegativeStock,
            costingMethod = method,
            expiryWarningDays = dto.expiryWarningDays,
            blockExpiredIssue = dto.blockExpiredIssue,
            allocationPolicy = alloc,
            enforceBatchOnTracked = dto.enforceBatchOnTracked,
            updatedBy = actor,
            updatedAt = engine.nowTimestamp()
        )
        dao.saveInventoryPolicy(updated)
        engine.audit("InventoryPolicy", "UPDATE", "تحديث سياسة المخزون (السالب=${updated.allowNegativeStock}, الصرف=${updated.allocationPolicy})", actor)
        return getPolicyDto()
    }

    // ==================== WAREHOUSES ====================

    suspend fun requireActiveWarehouse(warehouseId: Int): WarehouseEntity {
        val wh = dao.getWarehouseById(warehouseId)
            ?: throw IllegalStateException("المستودع غير موجود")
        if (!wh.isActive) {
            throw IllegalStateException("المستودع (${wh.name}) معطّل؛ لا يمكن الترحيل عليه")
        }
        return wh
    }

    suspend fun getWarehousesDto(): List<WarehouseDto> {
        val branches = dao.getBranches().associateBy { it.id }
        val stocks = dao.getAllProductStocks()
        val pUnits = dao.getAllProductUnits()
        return dao.getWarehouses().map { w ->
            val whStocks = stocks.filter { it.warehouseId == w.id }
            val totalQty = MoneyMath.sum(whStocks.map { it.quantity }, 4)
            val totalVal = MoneyMath.sum(whStocks.map { st ->
                val avg = effectiveAvgCost(st, pUnits.filter { it.productStockId == st.id })
                InventoryMath.computeLineValue(st.quantity, avg)
            }, 2)
            WarehouseDto(
                id = w.id,
                no = w.no,
                code = w.code.ifBlank { "WH-${w.no.toString().padStart(3, '0')}" },
                name = w.name,
                address = w.address,
                phone = w.phone,
                description = w.description,
                isActive = w.isActive,
                branchId = w.branchId,
                branchName = w.branchId?.let { branches[it]?.name },
                totalProducts = whStocks.count { abs(it.quantity) > 0.0001 },
                totalQuantity = totalQty,
                totalValuation = totalVal
            )
        }
    }

    suspend fun saveWarehouse(dto: WarehouseDto, actor: String = "النظام"): WarehouseDto {
        val cleanName = dto.name.trim()
        if (cleanName.isBlank()) throw IllegalStateException("اسم المستودع مطلوب")
        if (dto.branchId != null && dto.branchId > 0) {
            dao.getBranches().firstOrNull { it.id == dto.branchId }
                ?: throw IllegalStateException("الفرع المحدد للمستودع غير موجود")
        }

        val existing = if (dto.id > 0) dao.getWarehouseById(dto.id) else null
        val no = existing?.no ?: if (dto.no > 0) dto.no else engine.nextSeq("warehouse")
        val normalizedCode = dto.code.trim().ifBlank { "WH-${no.toString().padStart(3, '0')}" }.uppercase()

        val dupCode = dao.getWarehouses().firstOrNull {
            it.id != dto.id && it.code.trim().equals(normalizedCode, ignoreCase = true)
        }
        if (dupCode != null) {
            throw IllegalStateException("كود المستودع ($normalizedCode) مستخدم مسبقاً لمستودع آخر (${dupCode.name})")
        }

        val savedId = if (dto.id > 0) {
            val entity = WarehouseEntity(
                id = dto.id,
                no = no,
                code = normalizedCode,
                name = cleanName,
                address = dto.address?.trim()?.takeIf { it.isNotEmpty() },
                phone = dto.phone?.trim()?.takeIf { it.isNotEmpty() },
                description = dto.description?.trim()?.takeIf { it.isNotEmpty() },
                isActive = dto.isActive,
                branchId = dto.branchId
            )
            dao.updateWarehouse(entity)
            dto.id
        } else {
            dao.insertWarehouse(
                WarehouseEntity(
                    no = no,
                    code = normalizedCode,
                    name = cleanName,
                    address = dto.address?.trim()?.takeIf { it.isNotEmpty() },
                    phone = dto.phone?.trim()?.takeIf { it.isNotEmpty() },
                    description = dto.description?.trim()?.takeIf { it.isNotEmpty() },
                    isActive = dto.isActive,
                    branchId = dto.branchId ?: 1
                )
            ).toInt()
        }
        engine.audit("Warehouse", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ المستودع $normalizedCode - $cleanName", actor)
        return getWarehousesDto().first { it.id == savedId }
    }

    suspend fun deleteWarehouse(id: Int, actor: String = "النظام") {
        val wh = dao.getWarehouseById(id) ?: throw IllegalStateException("المستودع غير موجود")
        if (dao.getWarehouses().size <= 1) {
            throw IllegalStateException("لا يمكن حذف المستودع الوحيد في النظام")
        }
        val refs = dao.countProductStocksByWarehouse(id) +
            dao.countMovementsByWarehouse(id) +
            dao.countSalesByWarehouse(id) +
            dao.countPurchasesByWarehouse(id) +
            dao.countTransfersByWarehouse(id) +
            dao.countAdjustmentsByWarehouse(id) +
            dao.countStockCountsByWarehouse(id)
        if (refs > 0) {
            throw IllegalStateException("لا يمكن حذف المستودع (${wh.name}) لوجود أرصدة أو حركات أو فواتير مرتبطة به؛ يمكنك تعطيله بدلاً من حذف السجل")
        }
        dao.deleteWarehouse(id)
        engine.audit("Warehouse", "DELETE", "حذف المستودع ${wh.code} - ${wh.name}", actor)
    }

    suspend fun getWarehouseDetails(warehouseId: Int): WarehouseDetailsDto {
        val wh = getWarehousesDto().firstOrNull { it.id == warehouseId }
            ?: throw IllegalStateException("المستودع غير موجود")
        val products = dao.getProducts().associateBy { it.id }
        val pUnits = dao.getAllProductUnits()
        val stocks = dao.getStocksByWarehouse(warehouseId).mapNotNull { st ->
            val p = products[st.productId] ?: return@mapNotNull null
            val avg = effectiveAvgCost(st, pUnits.filter { it.productStockId == st.id })
            WarehouseStockItemDto(
                productId = p.id,
                productNo = p.no,
                productName = p.name,
                barcode = p.barcode,
                quantity = MoneyMath.round(st.quantity, 4),
                avgCostBase = MoneyMath.round(avg, 6),
                totalValue = InventoryMath.computeLineValue(st.quantity, avg),
                minStockLevel = p.minStockLevel,
                trackBatch = p.trackBatch,
                trackExpiry = p.trackExpiry
            )
        }.sortedBy { it.productNo }

        val recentMoves = getStockMovementsFiltered(warehouseId = warehouseId).take(100)
        return WarehouseDetailsDto(
            warehouse = wh,
            stockItems = stocks,
            recentMovements = recentMoves
        )
    }

    // ==================== BARCODE & PRODUCT HELPERS ====================

    suspend fun validateUniqueBarcode(barcode: String?, excludeProductId: Int = 0): String? {
        val clean = barcode?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val clash = dao.getProducts().firstOrNull {
            it.id != excludeProductId && it.barcode?.trim()?.equals(clean, ignoreCase = false) == true
        }
        if (clash != null) {
            throw IllegalStateException("الباركود ($clean) مسجل مسبقاً للصنف (${clash.name})")
        }
        return clean
    }

    suspend fun lookupByBarcode(rawCode: String): BarcodeLookupResponseDto {
        val clean = rawCode.trim()
        if (clean.isEmpty()) {
            return BarcodeLookupResponseDto(found = false, barcode = "", product = null)
        }
        val prod = dao.getProductByBarcode(clean)
            ?: dao.getProducts().firstOrNull { it.barcode?.trim() == clean }
        val dto = prod?.let { entity -> engine.getProductsDto().firstOrNull { it.id == entity.id } }
        return BarcodeLookupResponseDto(found = dto != null, barcode = clean, product = dto)
    }

    suspend fun ensureStockWithUnits(productId: Int, warehouseId: Int): ProductStockEntity {
        val existing = dao.getStock(productId, warehouseId)
        if (existing != null) {
            copyUnitsIfMissing(productId, existing.id)
            return dao.getProductStockById(existing.id) ?: existing
        }
        val otherStock = dao.getAllProductStocks().firstOrNull { it.productId == productId }
        val otherUnits = otherStock?.let { dao.getProductUnitsByStock(it.id) }.orEmpty()
        val initialCost = otherStock?.let { effectiveAvgCost(it, otherUnits) } ?: 0.0
        val sid = dao.insertProductStock(
            ProductStockEntity(
                productId = productId,
                warehouseId = warehouseId,
                quantity = 0.0,
                avgCostBase = initialCost,
                updatedAt = engine.nowTimestamp()
            )
        ).toInt()
        copyUnitsIfMissing(productId, sid)
        return dao.getProductStockById(sid)!!
    }

    private suspend fun copyUnitsIfMissing(productId: Int, targetStockId: Int) {
        if (dao.getProductUnitsByStock(targetStockId).isNotEmpty()) return
        val sourceStock = dao.getAllProductStocks()
            .firstOrNull { it.productId == productId && it.id != targetStockId } ?: return
        val sourceUnits = dao.getProductUnitsByStock(sourceStock.id)
        for (u in sourceUnits) {
            dao.insertProductUnit(
                ProductUnitEntity(
                    productStockId = targetStockId,
                    unitId = u.unitId,
                    isBaseUnit = u.isBaseUnit,
                    factor = u.factor,
                    salePrice = u.salePrice,
                    purchasePrice = u.purchasePrice,
                    costPrice = u.costPrice
                )
            )
        }
    }

    fun effectiveAvgCost(stock: ProductStockEntity, units: List<ProductUnitEntity>): Double {
        if (stock.avgCostBase > 0.000001) return stock.avgCostBase
        val baseUnit = units.firstOrNull { it.isBaseUnit } ?: units.firstOrNull()
        return baseUnit?.costPrice?.takeIf { it > 0.000001 }
            ?: baseUnit?.purchasePrice?.takeIf { it > 0.000001 }
            ?: 0.0
    }

    suspend fun syncBaseCostToUnits(stockId: Int, newAvgCostBase: Double) {
        val units = dao.getProductUnitsByStock(stockId)
        for (u in units) {
            val unitCost = MoneyMath.multiply(newAvgCostBase, if (u.factor > 0) u.factor else 1.0, 4)
            dao.updateProductUnit(u.copy(costPrice = unitCost))
        }
    }

    // ==================== STOCK MOVEMENTS FILTERED ====================

    suspend fun getStockMovementsFiltered(
        productId: Int? = null,
        warehouseId: Int? = null,
        movementType: String? = null,
        fromDate: String? = null,
        toDate: String? = null
    ): List<StockMovementDto> {
        val products = dao.getProducts().associateBy { it.id }
        val warehouses = dao.getWarehouses().associateBy { it.id }
        val cleanType = movementType?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val from = fromDate?.trim()?.take(10)?.takeIf { it.isNotEmpty() }
        val to = toDate?.trim()?.take(10)?.takeIf { it.isNotEmpty() }

        return dao.getStockMovements()
            .filter { m ->
                (productId == null || productId <= 0 || m.productId == productId) &&
                    (warehouseId == null || warehouseId <= 0 || m.warehouseId == warehouseId) &&
                    (cleanType == null || m.movementType.equals(cleanType, ignoreCase = true)) &&
                    (from == null || m.date >= from) &&
                    (to == null || m.date <= to)
            }
            .map { m ->
                StockMovementDto(
                    id = m.id,
                    productId = m.productId,
                    productName = products[m.productId]?.name ?: "",
                    warehouseId = m.warehouseId,
                    warehouseName = warehouses[m.warehouseId]?.name ?: "",
                    date = m.date,
                    movementType = m.movementType,
                    referenceType = m.referenceType,
                    referenceId = m.referenceId,
                    quantityBaseIn = m.quantityBaseIn,
                    quantityBaseOut = m.quantityBaseOut,
                    beforeQtyBase = m.beforeQtyBase,
                    afterQtyBase = m.afterQtyBase,
                    unitCostBase = m.unitCostBase,
                    totalCost = m.totalCost,
                    unitName = m.unitName,
                    factor = m.factor,
                    batchId = m.batchId,
                    batchNo = m.batchNo,
                    createdBy = m.createdBy,
                    createdAt = m.createdAt,
                    isReversal = m.isReversal,
                    reversalOfId = m.reversalOfId,
                    note = m.note
                )
            }
    }

    // ==================== BATCH & EXPIRY TRACKING ====================

    suspend fun getBatchesDto(
        productId: Int? = null,
        warehouseId: Int? = null,
        status: String? = null
    ): List<ProductBatchDto> {
        val policy = ensurePolicy()
        val products = dao.getProducts().associateBy { it.id }
        val warehouses = dao.getWarehouses().associateBy { it.id }
        val todayStr = engine.today()
        return dao.getProductBatches()
            .filter { b ->
                (productId == null || productId <= 0 || b.productId == productId) &&
                    (warehouseId == null || warehouseId <= 0 || b.warehouseId == warehouseId) &&
                    (status.isNullOrBlank() || status == "ALL" || b.status.equals(status, ignoreCase = true))
            }
            .map { b -> toBatchDto(b, products[b.productId]?.name ?: "", warehouses[b.warehouseId]?.name ?: "", todayStr, policy.expiryWarningDays) }
    }

    private fun toBatchDto(
        b: ProductBatchEntity,
        productName: String,
        warehouseName: String,
        todayStr: String,
        warningDays: Int
    ): ProductBatchDto {
        val (level, days) = InventoryMath.classifyExpiry(b.expiryDate, todayStr, warningDays)
        val computedStatus = when {
            b.status == "BLOCKED" -> "BLOCKED"
            b.remainingQtyBase <= 0.000001 -> "DEPLETED"
            level == "EXPIRED" -> "EXPIRED"
            else -> "ACTIVE"
        }
        return ProductBatchDto(
            id = b.id,
            productId = b.productId,
            productName = productName,
            warehouseId = b.warehouseId,
            warehouseName = warehouseName,
            batchNo = b.batchNo,
            manufacturingDate = b.manufacturingDate,
            expiryDate = b.expiryDate,
            receivedQtyBase = MoneyMath.round(b.receivedQtyBase, 4),
            remainingQtyBase = MoneyMath.round(b.remainingQtyBase, 4),
            unitCostBase = MoneyMath.round(b.unitCostBase, 6),
            sourceType = b.sourceType,
            sourceId = b.sourceId,
            status = computedStatus,
            expiryAlertLevel = level,
            daysToExpiry = days,
            createdAt = b.createdAt
        )
    }

    suspend fun getExpiryAlertsDto(): ExpiryAlertsSummaryDto {
        val policy = ensurePolicy()
        val activeWithQty = getBatchesDto().filter { it.remainingQtyBase > 0.0001 && it.status != "BLOCKED" }
        val expired = activeWithQty.filter { it.expiryAlertLevel == "EXPIRED" }
        val soon = activeWithQty.filter { it.expiryAlertLevel == "EXPIRING_SOON" }
        return ExpiryAlertsSummaryDto(
            warningDays = policy.expiryWarningDays,
            expiredCount = expired.size,
            expiringSoonCount = soon.size,
            expiredBatches = expired,
            expiringSoonBatches = soon
        )
    }

    suspend fun saveBatchMetadata(dto: ProductBatchDto, actor: String = "النظام"): ProductBatchDto {
        val prod = dao.getProductById(dto.productId) ?: throw IllegalStateException("الصنف غير موجود")
        val wh = dao.getWarehouseById(dto.warehouseId) ?: throw IllegalStateException("المستودع غير موجود")
        val cleanBatchNo = dto.batchNo.trim()
        if (cleanBatchNo.isEmpty()) throw IllegalStateException("رقم الدفعة مطلوب")
        if (prod.trackExpiry && dto.expiryDate.isNullOrBlank()) {
            throw IllegalStateException("الصنف (${prod.name}) يتتبع الصلاحية؛ يرجى إدخال تاريخ انتهاء الصلاحية")
        }
        val safeStatus = dto.status.uppercase().takeIf { it in listOf("ACTIVE", "BLOCKED", "EXPIRED", "DEPLETED") } ?: "ACTIVE"
        val existing = if (dto.id > 0) dao.getProductBatchById(dto.id) else dao.getProductBatchByNo(prod.id, wh.id, cleanBatchNo)
        val savedId = if (existing != null) {
            dao.updateProductBatch(
                existing.copy(
                    batchNo = cleanBatchNo,
                    manufacturingDate = dto.manufacturingDate?.trim()?.takeIf { it.isNotEmpty() },
                    expiryDate = dto.expiryDate?.trim()?.takeIf { it.isNotEmpty() },
                    status = safeStatus
                )
            )
            existing.id
        } else {
            dao.insertProductBatch(
                ProductBatchEntity(
                    productId = prod.id,
                    warehouseId = wh.id,
                    batchNo = cleanBatchNo,
                    manufacturingDate = dto.manufacturingDate?.trim()?.takeIf { it.isNotEmpty() },
                    expiryDate = dto.expiryDate?.trim()?.takeIf { it.isNotEmpty() },
                    receivedQtyBase = 0.0,
                    remainingQtyBase = 0.0,
                    unitCostBase = dto.unitCostBase.coerceAtLeast(0.0),
                    sourceType = "MANUAL",
                    status = safeStatus,
                    createdAt = engine.nowTimestamp()
                )
            ).toInt()
        }
        engine.audit("ProductBatch", if (existing != null) "UPDATE" else "CREATE", "تحديث دفعة $cleanBatchNo للصنف ${prod.name}", actor)
        return getBatchesDto(productId = prod.id, warehouseId = wh.id).first { it.id == savedId }
    }

    suspend fun receiveIntoBatch(
        product: ProductEntity,
        warehouseId: Int,
        batchNoRaw: String?,
        mfgDate: String?,
        expiryDate: String?,
        qtyBase: Double,
        unitCostBase: Double,
        sourceType: String,
        sourceId: Int?
    ): Pair<Int?, String?> {
        val policy = ensurePolicy()
        val cleanExp = expiryDate?.trim()?.takeIf { it.isNotEmpty() }
        val cleanMfg = mfgDate?.trim()?.takeIf { it.isNotEmpty() }
        var cleanBatch = batchNoRaw?.trim()?.takeIf { it.isNotEmpty() }

        val shouldTrack = product.trackBatch || product.trackExpiry || cleanBatch != null || cleanExp != null
        if (!shouldTrack) return null to null

        if (product.trackBatch && policy.enforceBatchOnTracked && cleanBatch == null) {
            throw IllegalStateException("الصنف (${product.name}) مفعّل عليه تتبع التشغيلات/الدفعات؛ يرجى إدخال رقم الدفعة")
        }
        if (product.trackExpiry && policy.enforceBatchOnTracked && cleanExp == null) {
            throw IllegalStateException("الصنف (${product.name}) مفعّل عليه تتبع الصلاحية؛ يرجى إدخال تاريخ انتهاء الصلاحية")
        }
        if (cleanBatch == null) {
            cleanBatch = if (cleanExp != null) "EXP-$cleanExp" else "B-${engine.today()}-${sourceId ?: 0}"
        }

        val existing = dao.getProductBatchByNo(product.id, warehouseId, cleanBatch)
        val batchId = if (existing != null) {
            val newRec = MoneyMath.add(existing.receivedQtyBase, qtyBase, 6)
            val newRem = MoneyMath.add(existing.remainingQtyBase, qtyBase, 6)
            val newCost = InventoryMath.computeWac(existing.remainingQtyBase, existing.unitCostBase, qtyBase, unitCostBase)
            dao.updateProductBatch(
                existing.copy(
                    manufacturingDate = cleanMfg ?: existing.manufacturingDate,
                    expiryDate = cleanExp ?: existing.expiryDate,
                    receivedQtyBase = newRec,
                    remainingQtyBase = newRem,
                    unitCostBase = newCost,
                    status = if (newRem > 0.0001) "ACTIVE" else existing.status
                )
            )
            existing.id
        } else {
            dao.insertProductBatch(
                ProductBatchEntity(
                    productId = product.id,
                    warehouseId = warehouseId,
                    batchNo = cleanBatch,
                    manufacturingDate = cleanMfg,
                    expiryDate = cleanExp,
                    receivedQtyBase = MoneyMath.round(qtyBase, 6),
                    remainingQtyBase = MoneyMath.round(qtyBase, 6),
                    unitCostBase = MoneyMath.round(unitCostBase, 6),
                    sourceType = sourceType,
                    sourceId = sourceId,
                    status = "ACTIVE",
                    createdAt = engine.nowTimestamp()
                )
            ).toInt()
        }
        return batchId to cleanBatch
    }

    suspend fun consumeFromBatches(
        product: ProductEntity,
        warehouseId: Int,
        qtyBase: Double,
        preferredBatchId: Int? = null,
        preferredBatchNo: String? = null
    ): List<BatchAllocationResult> {
        val policy = ensurePolicy()
        val batches = dao.getProductBatchesForStock(product.id, warehouseId)
        val resolvedPreferredId = preferredBatchId ?: preferredBatchNo?.trim()?.takeIf { it.isNotEmpty() }?.let { bNo ->
            batches.firstOrNull { it.batchNo == bNo }?.id
                ?: throw IllegalStateException("الدفعة ($bNo) غير موجودة للصنف (${product.name}) في المستودع المحدد")
        }

        val mustUseBatches = product.trackBatch || product.trackExpiry || resolvedPreferredId != null
        if (!mustUseBatches || batches.isEmpty()) {
            if ((product.trackBatch || product.trackExpiry) && policy.enforceBatchOnTracked && batches.isEmpty()) {
                throw IllegalStateException("لا توجد دفعات مسجلة متاحة للصنف (${product.name}) في المستودع المحدد")
            }
            return emptyList()
        }

        val candidates = batches.map {
            BatchAllocationCandidate(
                batchId = it.id,
                batchNo = it.batchNo,
                expiryDate = it.expiryDate,
                remainingQtyBase = it.remainingQtyBase,
                unitCostBase = it.unitCostBase,
                status = it.status
            )
        }
        val allocations = InventoryMath.allocateBatches(
            candidates = candidates,
            requiredQtyBase = qtyBase,
            todayDate = engine.today(),
            blockExpired = policy.blockExpiredIssue,
            allocationPolicy = policy.allocationPolicy,
            preferredBatchId = resolvedPreferredId
        )
        for (alloc in allocations) {
            val batch = dao.getProductBatchById(alloc.batchId) ?: continue
            val nextRem = MoneyMath.subtract(batch.remainingQtyBase, alloc.allocatedQtyBase, 6).coerceAtLeast(0.0)
            val nextStatus = if (nextRem <= 0.000001) "DEPLETED" else batch.status
            dao.updateProductBatch(batch.copy(remainingQtyBase = nextRem, status = nextStatus))
        }
        return allocations
    }

    suspend fun restoreToBatch(batchId: Int?, qtyBase: Double) {
        if (batchId == null || qtyBase <= 0.000001) return
        val batch = dao.getProductBatchById(batchId) ?: return
        val nextRem = MoneyMath.add(batch.remainingQtyBase, qtyBase, 6)
        dao.updateProductBatch(batch.copy(remainingQtyBase = nextRem, status = "ACTIVE"))
    }

    suspend fun getProductStockDetails(productId: Int): ProductStockDetailsDto {
        val product = engine.getProductsDto().firstOrNull { it.id == productId }
            ?: throw IllegalStateException("الصنف غير موجود")
        val batches = getBatchesDto(productId = productId)
        val movements = getStockMovementsFiltered(productId = productId).take(150)
        return ProductStockDetailsDto(
            product = product,
            warehouseStocks = product.warehouseStocks,
            batches = batches,
            movements = movements
        )
    }
}
