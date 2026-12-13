package com.example.data.server

import androidx.room.withTransaction
import com.example.data.local.*
import com.example.data.network.*
import com.example.util.InventoryMath
import com.example.util.MoneyMath
import com.example.util.StockValuationSnapshot
import kotlin.math.abs

class InventoryControlEngine(
    private val engine: AccountingEngine,
    private val inv: InventoryEngine
) {
    private val db: AppDatabase get() = engine.db
    private val dao: AccountingDao get() = engine.dao

    // ==================== WAREHOUSE TRANSFERS ====================

    suspend fun getTransfersDto(): List<WarehouseTransferDto> {
        val warehouses = dao.getWarehouses().associateBy { it.id }
        return dao.getWarehouseTransfers().map { tr ->
            val items = dao.getWarehouseTransferItems(tr.id).map { it ->
                WarehouseTransferItemDto(
                    id = it.id,
                    productId = it.productId,
                    productName = it.productName,
                    unitName = it.unitName,
                    factor = it.factor,
                    quantity = it.quantity,
                    baseQuantity = it.baseQuantity,
                    unitCostBase = it.unitCostBase,
                    totalCost = it.totalCost,
                    batchId = it.batchId,
                    batchNo = it.batchNo,
                    expiryDate = it.expiryDate,
                    note = it.note
                )
            }
            WarehouseTransferDto(
                id = tr.id,
                no = tr.no,
                date = tr.date,
                fromWarehouseId = tr.fromWarehouseId,
                fromWarehouseName = warehouses[tr.fromWarehouseId]?.name ?: "",
                toWarehouseId = tr.toWarehouseId,
                toWarehouseName = warehouses[tr.toWarehouseId]?.name ?: "",
                branchId = tr.branchId,
                status = tr.status,
                note = tr.note,
                createdBy = tr.createdBy,
                postedAt = tr.postedAt,
                reversedAt = tr.reversedAt,
                reversalOfId = tr.reversalOfId,
                totalCost = MoneyMath.sum(items.map { it.totalCost }),
                items = items
            )
        }
    }

    suspend fun getTransferDto(id: Int): WarehouseTransferDto =
        getTransfersDto().firstOrNull { it.id == id } ?: throw IllegalStateException("سند التحويل المخزني غير موجود")

    suspend fun saveTransfer(dto: WarehouseTransferDto, actor: String = "النظام"): WarehouseTransferDto {
        if (dto.fromWarehouseId == dto.toWarehouseId) {
            throw IllegalStateException("لا يمكن التحويل من المستودع إلى نفسه")
        }
        if (dto.items.isEmpty()) {
            throw IllegalStateException("يجب إضافة صنف واحد على الأقل في التحويل المخزني")
        }
        inv.requireActiveWarehouse(dto.fromWarehouseId)
        inv.requireActiveWarehouse(dto.toWarehouseId)

        if (dto.id > 0) {
            val existing = dao.getWarehouseTransferById(dto.id) ?: throw IllegalStateException("التحويل غير موجود")
            if (existing.status != "draft") {
                throw IllegalStateException("لا يمكن تعديل تحويل مخزني مرحل أو معكوس")
            }
        }
        val dateStr = dto.date.ifBlank { engine.today() }
        val no = if (dto.id > 0) {
            dao.getWarehouseTransferById(dto.id)?.no ?: if (dto.no > 0) dto.no else engine.nextSeq("warehouse_transfer", 1)
        } else {
            if (dto.no > 0) dto.no else engine.nextSeq("warehouse_transfer", 1)
        }

        val savedId = db.withTransaction {
            val fromWh = dao.getWarehouseById(dto.fromWarehouseId)!!
            val entity = WarehouseTransferEntity(
                id = dto.id,
                no = no,
                date = dateStr,
                fromWarehouseId = dto.fromWarehouseId,
                toWarehouseId = dto.toWarehouseId,
                branchId = fromWh.branchId ?: dto.branchId ?: 1,
                status = "draft",
                note = dto.note,
                createdBy = actor
            )
            val tid = if (dto.id > 0) {
                dao.updateWarehouseTransfer(entity)
                dao.deleteWarehouseTransferItems(dto.id)
                dto.id
            } else {
                dao.insertWarehouseTransfer(entity).toInt()
            }

            for (item in dto.items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val qtyValidated = InventoryMath.requirePositivePrecision(item.quantity, prod.unitPrecision, "كمية التحويل (${prod.name})")
                val factor = if (item.factor > 0) item.factor else 1.0
                val baseQty = MoneyMath.multiply(qtyValidated, factor, 6)
                val srcStock = dao.getStock(prod.id, dto.fromWarehouseId)
                val srcUnits = srcStock?.let { dao.getProductUnitsByStock(it.id) }.orEmpty()
                val estCost = srcStock?.let { inv.effectiveAvgCost(it, srcUnits) } ?: item.unitCostBase
                dao.insertWarehouseTransferItem(
                    WarehouseTransferItemEntity(
                        transferId = tid,
                        productId = prod.id,
                        productName = prod.name,
                        unitName = item.unitName.ifBlank { "حبة" },
                        factor = factor,
                        quantity = qtyValidated,
                        baseQuantity = baseQty,
                        unitCostBase = estCost,
                        totalCost = InventoryMath.computeLineValue(baseQty, estCost),
                        batchId = item.batchId,
                        batchNo = item.batchNo,
                        expiryDate = item.expiryDate,
                        note = item.note
                    )
                )
            }
            engine.audit("WarehouseTransfer", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ تحويل مخزني مسودة #$no", actor)
            tid
        }
        return getTransferDto(savedId)
    }

    suspend fun postTransfer(transferId: Int, actor: String = "النظام"): WarehouseTransferDto {
        val policy = inv.ensurePolicy()
        db.withTransaction {
            val tr = dao.getWarehouseTransferById(transferId) ?: throw IllegalStateException("التحويل المخزني غير موجود")
            if (tr.status == "posted") throw IllegalStateException("التحويل مرحل مسبقاً")
            if (tr.status == "reversed") throw IllegalStateException("لا يمكن ترحيل تحويل معكوس")
            if (tr.fromWarehouseId == tr.toWarehouseId) throw IllegalStateException("لا يمكن التحويل من المستودع إلى نفسه")

            val fromWh = inv.requireActiveWarehouse(tr.fromWarehouseId)
            inv.requireActiveWarehouse(tr.toWarehouseId)
            val items = dao.getWarehouseTransferItems(tr.id)
            if (items.isEmpty()) throw IllegalStateException("لا يمكن ترحيل تحويل بدون أصناف")

            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val factor = if (item.factor > 0) item.factor else 1.0
                val baseQty = MoneyMath.multiply(item.quantity, factor, 6)
                val srcStock = inv.ensureStockWithUnits(prod.id, tr.fromWarehouseId)
                val srcUnits = dao.getProductUnitsByStock(srcStock.id)
                val allowNeg = InventoryMath.resolveAllowNegative(prod.allowNegativeStock, policy.allowNegativeStock)
                InventoryMath.assertStockAvailable(prod.name, fromWh.name, srcStock.quantity, baseQty, allowNeg)

                val unitCostBase = inv.effectiveAvgCost(srcStock, srcUnits)
                val allocations = inv.consumeFromBatches(
                    product = prod,
                    warehouseId = tr.fromWarehouseId,
                    qtyBase = baseQty,
                    preferredBatchId = item.batchId,
                    preferredBatchNo = item.batchNo
                )

                val srcBefore = srcStock.quantity
                val srcAfter = MoneyMath.subtract(srcBefore, baseQty, 6)
                dao.updateProductStock(srcStock.copy(quantity = srcAfter, avgCostBase = unitCostBase, updatedAt = engine.nowTimestamp()))

                val destStock = inv.ensureStockWithUnits(prod.id, tr.toWarehouseId)
                val destUnits = dao.getProductUnitsByStock(destStock.id)
                val destBefore = destStock.quantity
                val destOldCost = inv.effectiveAvgCost(destStock, destUnits)
                val newDestWac = InventoryMath.computeWac(destBefore, destOldCost, baseQty, unitCostBase)
                val destAfter = MoneyMath.add(destBefore, baseQty, 6)
                dao.updateProductStock(destStock.copy(quantity = destAfter, avgCostBase = newDestWac, updatedAt = engine.nowTimestamp()))
                inv.syncBaseCostToUnits(destStock.id, newDestWac)

                val lineTotalCost = InventoryMath.computeLineValue(baseQty, unitCostBase)
                val primaryAlloc = allocations.firstOrNull()
                dao.updateWarehouseTransferItem(
                    item.copy(
                        baseQuantity = baseQty,
                        unitCostBase = unitCostBase,
                        totalCost = lineTotalCost,
                        batchId = primaryAlloc?.batchId ?: item.batchId,
                        batchNo = primaryAlloc?.batchNo ?: item.batchNo,
                        expiryDate = primaryAlloc?.expiryDate ?: item.expiryDate
                    )
                )

                if (allocations.isNotEmpty()) {
                    var runningSrc = srcBefore
                    var runningDest = destBefore
                    for (alloc in allocations) {
                        val allocCost = if (alloc.unitCostBase > 0) alloc.unitCostBase else unitCostBase
                        val allocTotal = InventoryMath.computeLineValue(alloc.allocatedQtyBase, allocCost)
                        val srcStepAfter = MoneyMath.subtract(runningSrc, alloc.allocatedQtyBase, 6)
                        dao.insertStockMovement(
                            StockMovementEntity(
                                productId = prod.id,
                                warehouseId = tr.fromWarehouseId,
                                date = tr.date,
                                movementType = "TRANSFER_OUT",
                                referenceType = "WAREHOUSE_TRANSFER",
                                referenceId = tr.id,
                                quantityBaseOut = alloc.allocatedQtyBase,
                                beforeQtyBase = runningSrc,
                                afterQtyBase = srcStepAfter,
                                unitCostBase = allocCost,
                                totalCost = allocTotal,
                                unitName = item.unitName,
                                factor = factor,
                                batchId = alloc.batchId,
                                batchNo = alloc.batchNo,
                                createdBy = actor,
                                createdAt = engine.nowTimestamp(),
                                note = "تحويل صادر إلى مستودع #${tr.toWarehouseId} - سند #${tr.no}"
                            )
                        )
                        runningSrc = srcStepAfter

                        val srcBatch = dao.getProductBatchById(alloc.batchId)
                        val (destBatchId, destBatchNo) = inv.receiveIntoBatch(
                            product = prod,
                            warehouseId = tr.toWarehouseId,
                            batchNoRaw = alloc.batchNo,
                            mfgDate = srcBatch?.manufacturingDate,
                            expiryDate = alloc.expiryDate,
                            qtyBase = alloc.allocatedQtyBase,
                            unitCostBase = allocCost,
                            sourceType = "WAREHOUSE_TRANSFER",
                            sourceId = tr.id
                        )
                        val destStepAfter = MoneyMath.add(runningDest, alloc.allocatedQtyBase, 6)
                        dao.insertStockMovement(
                            StockMovementEntity(
                                productId = prod.id,
                                warehouseId = tr.toWarehouseId,
                                date = tr.date,
                                movementType = "TRANSFER_IN",
                                referenceType = "WAREHOUSE_TRANSFER",
                                referenceId = tr.id,
                                quantityBaseIn = alloc.allocatedQtyBase,
                                beforeQtyBase = runningDest,
                                afterQtyBase = destStepAfter,
                                unitCostBase = allocCost,
                                totalCost = allocTotal,
                                unitName = item.unitName,
                                factor = factor,
                                batchId = destBatchId,
                                batchNo = destBatchNo,
                                createdBy = actor,
                                createdAt = engine.nowTimestamp(),
                                note = "تحويل وارد من ${fromWh.name} - سند #${tr.no}"
                            )
                        )
                        runningDest = destStepAfter
                    }
                } else {
                    dao.insertStockMovement(
                        StockMovementEntity(
                            productId = prod.id,
                            warehouseId = tr.fromWarehouseId,
                            date = tr.date,
                            movementType = "TRANSFER_OUT",
                            referenceType = "WAREHOUSE_TRANSFER",
                            referenceId = tr.id,
                            quantityBaseOut = baseQty,
                            beforeQtyBase = srcBefore,
                            afterQtyBase = srcAfter,
                            unitCostBase = unitCostBase,
                            totalCost = lineTotalCost,
                            unitName = item.unitName,
                            factor = factor,
                            createdBy = actor,
                            createdAt = engine.nowTimestamp(),
                            note = "تحويل صادر - سند #${tr.no}"
                        )
                    )
                    dao.insertStockMovement(
                        StockMovementEntity(
                            productId = prod.id,
                            warehouseId = tr.toWarehouseId,
                            date = tr.date,
                            movementType = "TRANSFER_IN",
                            referenceType = "WAREHOUSE_TRANSFER",
                            referenceId = tr.id,
                            quantityBaseIn = baseQty,
                            beforeQtyBase = destBefore,
                            afterQtyBase = destAfter,
                            unitCostBase = unitCostBase,
                            totalCost = lineTotalCost,
                            unitName = item.unitName,
                            factor = factor,
                            createdBy = actor,
                            createdAt = engine.nowTimestamp(),
                            note = "تحويل وارد من ${fromWh.name} - سند #${tr.no}"
                        )
                    )
                }
            }

            dao.updateWarehouseTransfer(
                tr.copy(
                    status = "posted",
                    postedAt = engine.nowTimestamp()
                )
            )
            engine.audit("WarehouseTransfer", "POST", "ترحيل تحويل مخزني #${tr.no}", actor)
        }
        return getTransferDto(transferId)
    }

    suspend fun reverseTransfer(transferId: Int, actor: String = "النظام"): WarehouseTransferDto {
        val policy = inv.ensurePolicy()
        db.withTransaction {
            val tr = dao.getWarehouseTransferById(transferId) ?: throw IllegalStateException("التحويل المخزني غير موجود")
            if (tr.status != "posted") throw IllegalStateException("يمكن عكس التحويلات المرحلة فقط")
            val toWh = inv.requireActiveWarehouse(tr.toWarehouseId)
            inv.requireActiveWarehouse(tr.fromWarehouseId)

            val origMovements = dao.getStockMovementsByReference("WAREHOUSE_TRANSFER", tr.id)
                .filter { !it.isReversal }
            val inMovements = origMovements.filter { it.movementType == "TRANSFER_IN" }
            val outMovements = origMovements.filter { it.movementType == "TRANSFER_OUT" }

            for (m in inMovements) {
                val prod = dao.getProductById(m.productId) ?: continue
                val destStock = inv.ensureStockWithUnits(prod.id, m.warehouseId)
                val allowNeg = InventoryMath.resolveAllowNegative(prod.allowNegativeStock, policy.allowNegativeStock)
                InventoryMath.assertStockAvailable(prod.name, toWh.name, destStock.quantity, m.quantityBaseIn, allowNeg)
                if (m.batchId != null) {
                    inv.consumeFromBatches(prod, m.warehouseId, m.quantityBaseIn, preferredBatchId = m.batchId)
                }
                val destBefore = destStock.quantity
                val destAfter = MoneyMath.subtract(destBefore, m.quantityBaseIn, 6)
                dao.updateProductStock(destStock.copy(quantity = destAfter, updatedAt = engine.nowTimestamp()))
                dao.insertStockMovement(
                    StockMovementEntity(
                        productId = m.productId,
                        warehouseId = m.warehouseId,
                        date = engine.today(),
                        movementType = "TRANSFER_REVERSAL_OUT",
                        referenceType = "WAREHOUSE_TRANSFER",
                        referenceId = tr.id,
                        quantityBaseOut = m.quantityBaseIn,
                        beforeQtyBase = destBefore,
                        afterQtyBase = destAfter,
                        unitCostBase = m.unitCostBase,
                        totalCost = m.totalCost,
                        unitName = m.unitName,
                        factor = m.factor,
                        batchId = m.batchId,
                        batchNo = m.batchNo,
                        createdBy = actor,
                        createdAt = engine.nowTimestamp(),
                        isReversal = true,
                        reversalOfId = m.id,
                        note = "عكس تحويل وارد - سند #${tr.no}"
                    )
                )
            }

            for (m in outMovements) {
                val srcStock = inv.ensureStockWithUnits(m.productId, m.warehouseId)
                if (m.batchId != null) {
                    inv.restoreToBatch(m.batchId, m.quantityBaseOut)
                }
                val srcBefore = srcStock.quantity
                val srcAfter = MoneyMath.add(srcBefore, m.quantityBaseOut, 6)
                dao.updateProductStock(srcStock.copy(quantity = srcAfter, updatedAt = engine.nowTimestamp()))
                dao.insertStockMovement(
                    StockMovementEntity(
                        productId = m.productId,
                        warehouseId = m.warehouseId,
                        date = engine.today(),
                        movementType = "TRANSFER_REVERSAL_IN",
                        referenceType = "WAREHOUSE_TRANSFER",
                        referenceId = tr.id,
                        quantityBaseIn = m.quantityBaseOut,
                        beforeQtyBase = srcBefore,
                        afterQtyBase = srcAfter,
                        unitCostBase = m.unitCostBase,
                        totalCost = m.totalCost,
                        unitName = m.unitName,
                        factor = m.factor,
                        batchId = m.batchId,
                        batchNo = m.batchNo,
                        createdBy = actor,
                        createdAt = engine.nowTimestamp(),
                        isReversal = true,
                        reversalOfId = m.id,
                        note = "عكس تحويل صادر - سند #${tr.no}"
                    )
                )
            }

            dao.updateWarehouseTransfer(
                tr.copy(
                    status = "reversed",
                    reversedAt = engine.nowTimestamp()
                )
            )
            engine.audit("WarehouseTransfer", "REVERSE", "عكس تحويل مخزني #${tr.no}", actor)
        }
        return getTransferDto(transferId)
    }

    suspend fun deleteDraftTransfer(transferId: Int, actor: String = "النظام") {
        val tr = dao.getWarehouseTransferById(transferId) ?: throw IllegalStateException("التحويل غير موجود")
        if (tr.status != "draft") throw IllegalStateException("لا يمكن حذف تحويل مرحل أو معكوس")
        dao.deleteWarehouseTransfer(transferId)
        engine.audit("WarehouseTransfer", "DELETE", "حذف مسودة تحويل مخزني #${tr.no}", actor)
    }

    // ==================== STOCK ADJUSTMENTS (CONTROLLED) ====================

    suspend fun getAdjustmentsDto(): List<InventoryAdjustmentDto> {
        val warehouses = dao.getWarehouses().associateBy { it.id }
        return dao.getInventoryAdjustments().map { adj ->
            val items = dao.getInventoryAdjustmentItems(adj.id).map {
                InventoryAdjustmentItemDto(
                    id = it.id,
                    productId = it.productId,
                    productName = it.productName,
                    unitName = it.unitName,
                    factor = it.factor,
                    systemQty = it.systemQty,
                    actualQty = it.actualQty,
                    quantityDifference = it.quantityDifference,
                    unitCost = it.unitCost,
                    totalCost = it.totalCost,
                    batchId = it.batchId,
                    batchNo = it.batchNo,
                    expiryDate = it.expiryDate,
                    reason = it.reason
                )
            }
            InventoryAdjustmentDto(
                id = adj.id,
                no = adj.no,
                date = adj.date,
                warehouseId = adj.warehouseId,
                warehouseName = warehouses[adj.warehouseId]?.name ?: "",
                status = adj.status,
                adjustmentType = adj.adjustmentType,
                countSessionId = adj.countSessionId,
                journalEntryId = adj.journalEntryId,
                reversalOfId = adj.reversalOfId,
                createdBy = adj.createdBy,
                postedAt = adj.postedAt,
                reversedAt = adj.reversedAt,
                note = adj.note,
                items = items
            )
        }
    }

    suspend fun getAdjustmentDto(id: Int): InventoryAdjustmentDto =
        getAdjustmentsDto().firstOrNull { it.id == id } ?: throw IllegalStateException("التسوية المخزنية غير موجودة")

    suspend fun saveAdjustmentDraft(dto: InventoryAdjustmentDto, actor: String = "النظام"): InventoryAdjustmentDto {
        if (dto.items.isEmpty()) throw IllegalStateException("يجب إضافة صنف واحد على الأقل للتسوية")
        inv.requireActiveWarehouse(dto.warehouseId)
        if (dto.id > 0) {
            val existing = dao.getInventoryAdjustmentById(dto.id) ?: throw IllegalStateException("التسوية غير موجودة")
            if (existing.status != "draft") throw IllegalStateException("لا يمكن تعديل تسوية مخزنية مرحلة أو معكوسة")
        }
        val dateStr = dto.date.ifBlank { engine.today() }
        val no = if (dto.id > 0) {
            dao.getInventoryAdjustmentById(dto.id)?.no ?: if (dto.no > 0) dto.no else engine.nextSeq("adjustment", 101)
        } else {
            if (dto.no > 0) dto.no else engine.nextSeq("adjustment", 101)
        }

        val savedId = db.withTransaction {
            val entity = InventoryAdjustmentEntity(
                id = dto.id,
                no = no,
                date = dateStr,
                warehouseId = dto.warehouseId,
                status = "draft",
                adjustmentType = dto.adjustmentType.ifBlank { "MANUAL" },
                countSessionId = dto.countSessionId,
                createdBy = actor,
                note = dto.note
            )
            val adjId = if (dto.id > 0) {
                dao.updateInventoryAdjustment(entity)
                dao.deleteInventoryAdjustmentItems(dto.id)
                dto.id
            } else {
                dao.insertInventoryAdjustment(entity).toInt()
            }

            for (item in dto.items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val reason = item.reason?.trim()?.takeIf { it.isNotEmpty() } ?: dto.note?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalStateException("يرجى إدخال سبب التسوية للصنف (${prod.name}) أو في ملاحظة السند")
                val actualValidated = InventoryMath.validateQuantityPrecision(item.actualQty, prod.unitPrecision, "الكمية الفعلية (${prod.name})")
                val stock = dao.getStock(prod.id, dto.warehouseId)
                val units = stock?.let { dao.getProductUnitsByStock(it.id) }.orEmpty()
                val sysQty = stock?.quantity ?: item.systemQty
                val diff = MoneyMath.subtract(actualValidated, sysQty, 6)
                val unitCost = if (item.unitCost > 0) item.unitCost else {
                    stock?.let { inv.effectiveAvgCost(it, units) } ?: 0.0
                }
                val totalCost = InventoryMath.computeLineValue(abs(diff), unitCost) * (if (diff < 0) -1.0 else 1.0)
                dao.insertInventoryAdjustmentItem(
                    InventoryAdjustmentItemEntity(
                        adjustmentId = adjId,
                        productId = prod.id,
                        productName = prod.name,
                        unitName = item.unitName.ifBlank { "حبة" },
                        factor = if (item.factor > 0) item.factor else 1.0,
                        systemQty = sysQty,
                        actualQty = actualValidated,
                        quantityDifference = diff,
                        unitCost = unitCost,
                        totalCost = totalCost,
                        batchId = item.batchId,
                        batchNo = item.batchNo,
                        expiryDate = item.expiryDate,
                        reason = reason
                    )
                )
            }
            engine.audit("InventoryAdjustment", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ مسودة تسوية مخزنية #$no", actor)
            adjId
        }
        return getAdjustmentDto(savedId)
    }

    suspend fun postAdjustment(adjustmentId: Int, actor: String = "النظام"): InventoryAdjustmentDto {
        val policy = inv.ensurePolicy()
        db.withTransaction {
            val adj = dao.getInventoryAdjustmentById(adjustmentId) ?: throw IllegalStateException("التسوية المخزنية غير موجودة")
            if (adj.status == "posted") throw IllegalStateException("التسوية مرحلة مسبقاً")
            if (adj.status == "reversed") throw IllegalStateException("التسوية معكوسة ولا يمكن إعادة ترحيلها")

            val wh = inv.requireActiveWarehouse(adj.warehouseId)
            val period = engine.requireOpenPeriod(adj.date)
            val items = dao.getInventoryAdjustmentItems(adj.id)
            if (items.isEmpty()) throw IllegalStateException("لا توجد أصناف في التسوية")

            var totalVarianceValue = 0.0
            for (item in items) {
                val prod = dao.getProductById(item.productId) ?: throw IllegalStateException("الصنف غير موجود")
                val stock = inv.ensureStockWithUnits(prod.id, adj.warehouseId)
                val units = dao.getProductUnitsByStock(stock.id)
                val beforeQty = stock.quantity
                val actualQty = item.actualQty
                val diff = MoneyMath.subtract(actualQty, beforeQty, 6)

                val allowNeg = InventoryMath.resolveAllowNegative(prod.allowNegativeStock, policy.allowNegativeStock)
                if (diff < -0.000001) {
                    InventoryMath.assertStockAvailable(prod.name, wh.name, beforeQty, abs(diff), allowNeg)
                }

                val currentWac = inv.effectiveAvgCost(stock, units)
                val effectiveCost = if (diff > 0 && item.unitCost > 0) item.unitCost else currentWac
                val lineVariance = InventoryMath.computeLineValue(diff, effectiveCost)

                var batchId = item.batchId
                var batchNo = item.batchNo
                if (diff < -0.000001) {
                    val allocs = inv.consumeFromBatches(prod, adj.warehouseId, abs(diff), item.batchId, item.batchNo)
                    if (allocs.isNotEmpty()) {
                        batchId = allocs.first().batchId
                        batchNo = allocs.first().batchNo
                    }
                } else if (diff > 0.000001 && (prod.trackBatch || prod.trackExpiry || !item.batchNo.isNullOrBlank())) {
                    val (bId, bNo) = inv.receiveIntoBatch(
                        product = prod,
                        warehouseId = adj.warehouseId,
                        batchNoRaw = item.batchNo ?: "ADJ-${adj.no}",
                        mfgDate = null,
                        expiryDate = item.expiryDate,
                        qtyBase = diff,
                        unitCostBase = effectiveCost,
                        sourceType = "ADJUSTMENT",
                        sourceId = adj.id
                    )
                    batchId = bId
                    batchNo = bNo
                }

                val nextWac = if (diff > 0.000001) {
                    InventoryMath.computeWac(beforeQty, currentWac, diff, effectiveCost)
                } else currentWac

                dao.updateProductStock(
                    stock.copy(
                        quantity = actualQty,
                        avgCostBase = nextWac,
                        updatedAt = engine.nowTimestamp()
                    )
                )
                if (diff > 0.000001) {
                    inv.syncBaseCostToUnits(stock.id, nextWac)
                }

                dao.updateInventoryAdjustmentItem(
                    item.copy(
                        systemQty = beforeQty,
                        quantityDifference = diff,
                        unitCost = effectiveCost,
                        totalCost = lineVariance,
                        batchId = batchId,
                        batchNo = batchNo
                    )
                )

                if (abs(diff) > 0.000001) {
                    val mType = when {
                        adj.adjustmentType == "PHYSICAL_COUNT" -> "INVENTORY_COUNT"
                        diff > 0 -> "ADJUSTMENT_IN"
                        else -> "ADJUSTMENT_OUT"
                    }
                    dao.insertStockMovement(
                        StockMovementEntity(
                            productId = prod.id,
                            warehouseId = adj.warehouseId,
                            date = adj.date,
                            movementType = mType,
                            referenceType = "ADJUSTMENT",
                            referenceId = adj.id,
                            quantityBaseIn = if (diff > 0) diff else 0.0,
                            quantityBaseOut = if (diff < 0) abs(diff) else 0.0,
                            beforeQtyBase = beforeQty,
                            afterQtyBase = actualQty,
                            unitCostBase = effectiveCost,
                            totalCost = abs(lineVariance),
                            unitName = item.unitName,
                            factor = item.factor,
                            batchId = batchId,
                            batchNo = batchNo,
                            createdBy = actor,
                            createdAt = engine.nowTimestamp(),
                            note = item.reason ?: adj.note ?: "تسوية مخزنية #${adj.no}"
                        )
                    )
                    totalVarianceValue = MoneyMath.add(totalVarianceValue, lineVariance)
                }
            }

            var jeId: Int? = null
            if (!MoneyMath.isZero(totalVarianceValue)) {
                val invAcc = dao.getAccountBySystemKey("INVENTORY")!!
                val adjAcc = dao.getAccountBySystemKey("ADJUSTMENT")!!
                jeId = dao.insertJournalEntry(
                    JournalEntryEntity(
                        entryNo = engine.nextSeq("journal_entry"),
                        date = adj.date,
                        description = "قيد تسوية مخزنية #${adj.no}",
                        sourceType = "ADJUSTMENT",
                        sourceId = adj.id,
                        status = "posted",
                        financialPeriodId = period.id,
                        branchId = wh.branchId,
                        createdBy = actor,
                        postedAt = engine.nowTimestamp()
                    )
                ).toInt()
                val v = MoneyMath.round(abs(totalVarianceValue))
                if (totalVarianceValue > 0) {
                    dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = v, credit = 0.0, invoiceNo = adj.no, branchId = wh.branchId, note = "زيادة مخزنية بالتسوية #${adj.no}"))
                    dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = adjAcc.id, accountCode = adjAcc.code, accountName = adjAcc.name, debit = 0.0, credit = v, invoiceNo = adj.no, branchId = wh.branchId, note = "أرباح تسوية مخزنية #${adj.no}"))
                } else {
                    dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = adjAcc.id, accountCode = adjAcc.code, accountName = adjAcc.name, debit = v, credit = 0.0, invoiceNo = adj.no, branchId = wh.branchId, note = "عجز/تالف تسوية مخزنية #${adj.no}"))
                    dao.insertJournalLine(JournalLineEntity(journalEntryId = jeId, accountId = invAcc.id, accountCode = invAcc.code, accountName = invAcc.name, debit = 0.0, credit = v, invoiceNo = adj.no, branchId = wh.branchId, note = "تخفيض مخزون بالتسوية #${adj.no}"))
                }
            }

            dao.updateInventoryAdjustment(
                adj.copy(
                    status = "posted",
                    journalEntryId = jeId,
                    postedAt = engine.nowTimestamp()
                )
            )
            engine.audit("InventoryAdjustment", "POST", "اعتماد وترحيل تسوية مخزنية #${adj.no}", actor)
        }
        return getAdjustmentDto(adjustmentId)
    }

    suspend fun reverseAdjustment(adjustmentId: Int, actor: String = "النظام"): InventoryAdjustmentDto {
        val policy = inv.ensurePolicy()
        db.withTransaction {
            val adj = dao.getInventoryAdjustmentById(adjustmentId) ?: throw IllegalStateException("التسوية غير موجودة")
            if (adj.status != "posted") throw IllegalStateException("يمكن عكس التسويات المرحلة فقط")
            val wh = inv.requireActiveWarehouse(adj.warehouseId)
            val revDate = engine.today()
            val period = engine.requireOpenPeriod(revDate)

            val origMoves = dao.getStockMovementsByReference("ADJUSTMENT", adj.id).filter { !it.isReversal }
            for (m in origMoves) {
                val prod = dao.getProductById(m.productId) ?: continue
                val stock = inv.ensureStockWithUnits(prod.id, m.warehouseId)
                val before = stock.quantity
                val netOrig = MoneyMath.subtract(m.quantityBaseIn, m.quantityBaseOut, 6)
                val after = MoneyMath.subtract(before, netOrig, 6)
                if (netOrig > 0.000001) {
                    val allowNeg = InventoryMath.resolveAllowNegative(prod.allowNegativeStock, policy.allowNegativeStock)
                    InventoryMath.assertStockAvailable(prod.name, wh.name, before, netOrig, allowNeg)
                    if (m.batchId != null) inv.consumeFromBatches(prod, m.warehouseId, netOrig, preferredBatchId = m.batchId)
                } else if (netOrig < -0.000001 && m.batchId != null) {
                    inv.restoreToBatch(m.batchId, abs(netOrig))
                }
                dao.updateProductStock(stock.copy(quantity = after, updatedAt = engine.nowTimestamp()))
                dao.insertStockMovement(
                    StockMovementEntity(
                        productId = m.productId,
                        warehouseId = m.warehouseId,
                        date = revDate,
                        movementType = "ADJUSTMENT_REVERSAL",
                        referenceType = "ADJUSTMENT",
                        referenceId = adj.id,
                        quantityBaseIn = m.quantityBaseOut,
                        quantityBaseOut = m.quantityBaseIn,
                        beforeQtyBase = before,
                        afterQtyBase = after,
                        unitCostBase = m.unitCostBase,
                        totalCost = m.totalCost,
                        unitName = m.unitName,
                        factor = m.factor,
                        batchId = m.batchId,
                        batchNo = m.batchNo,
                        createdBy = actor,
                        createdAt = engine.nowTimestamp(),
                        isReversal = true,
                        reversalOfId = m.id,
                        note = "عكس تسوية مخزنية #${adj.no}"
                    )
                )
            }

            if (adj.journalEntryId != null) {
                val origJe = dao.getJournalEntryById(adj.journalEntryId)
                val origLines = dao.getJournalLinesByEntry(adj.journalEntryId)
                if (origJe != null && origJe.status == "posted") {
                    val revJeId = dao.insertJournalEntry(
                        JournalEntryEntity(
                            entryNo = engine.nextSeq("journal_entry"),
                            date = revDate,
                            description = "قيد عكسي لتسوية مخزنية #${adj.no}",
                            sourceType = "ADJUSTMENT_REVERSAL",
                            sourceId = adj.id,
                            status = "posted",
                            financialPeriodId = period.id,
                            branchId = origJe.branchId,
                            reversalOfId = origJe.id,
                            createdBy = actor,
                            postedAt = engine.nowTimestamp()
                        )
                    ).toInt()
                    for (line in origLines) {
                        dao.insertJournalLine(
                            JournalLineEntity(
                                journalEntryId = revJeId,
                                accountId = line.accountId,
                                accountCode = line.accountCode,
                                accountName = line.accountName,
                                debit = line.credit,
                                credit = line.debit,
                                invoiceNo = adj.no,
                                branchId = line.branchId ?: origJe.branchId,
                                note = "عكس: ${line.note ?: ""}"
                            )
                        )
                    }
                    dao.updateJournalEntry(origJe.copy(status = "reversed", reversedById = revJeId))
                }
            }

            dao.updateInventoryAdjustment(adj.copy(status = "reversed", reversedAt = engine.nowTimestamp()))
            engine.audit("InventoryAdjustment", "REVERSE", "عكس تسوية مخزنية #${adj.no}", actor)
        }
        return getAdjustmentDto(adjustmentId)
    }

    suspend fun deleteDraftAdjustment(adjustmentId: Int, actor: String = "النظام") {
        val adj = dao.getInventoryAdjustmentById(adjustmentId) ?: throw IllegalStateException("التسوية غير موجودة")
        if (adj.status != "draft") throw IllegalStateException("لا يمكن حذف تسوية مخزنية مرحلة أو معكوسة")
        dao.deleteInventoryAdjustment(adjustmentId)
        engine.audit("InventoryAdjustment", "DELETE", "حذف مسودة تسوية مخزنية #${adj.no}", actor)
    }

    // ==================== PHYSICAL COUNT SESSIONS ====================

    suspend fun getCountSessionsDto(): List<StockCountSessionDto> {
        val warehouses = dao.getWarehouses().associateBy { it.id }
        return dao.getStockCountSessions().map { s ->
            val postMovements = if (s.status == "draft" || s.status == "in_progress") {
                dao.getStockMovementsAfterIdForWarehouse(s.warehouseId, s.lastMovementIdAtSnapshot)
            } else emptyList()
            val affectedProductIds = postMovements.map { it.productId }.toSet()
            val items = dao.getStockCountItems(s.id).map { it ->
                StockCountItemDto(
                    id = it.id,
                    productId = it.productId,
                    productName = it.productName,
                    barcode = it.barcode,
                    batchId = it.batchId,
                    batchNo = it.batchNo,
                    snapshotQtyBase = it.snapshotQtyBase,
                    countedQtyBase = it.countedQtyBase,
                    varianceQtyBase = it.varianceQtyBase,
                    unitCostBase = it.unitCostBase,
                    varianceValue = it.varianceValue,
                    reason = it.reason,
                    hasMovementConflict = it.hasMovementConflict || (it.productId in affectedProductIds)
                )
            }
            StockCountSessionDto(
                id = s.id,
                no = s.no,
                date = s.date,
                warehouseId = s.warehouseId,
                warehouseName = warehouses[s.warehouseId]?.name ?: "",
                branchId = s.branchId,
                status = s.status,
                snapshotAt = s.snapshotAt,
                lastMovementIdAtSnapshot = s.lastMovementIdAtSnapshot,
                adjustmentId = s.adjustmentId,
                note = s.note,
                createdBy = s.createdBy,
                postedAt = s.postedAt,
                hasPostSnapshotMovements = postMovements.isNotEmpty(),
                postSnapshotMovementCount = postMovements.size,
                items = items
            )
        }
    }

    suspend fun getCountSessionDto(id: Int): StockCountSessionDto =
        getCountSessionsDto().firstOrNull { it.id == id } ?: throw IllegalStateException("جلسة الجرد غير موجودة")

    suspend fun createCountSession(warehouseId: Int, date: String?, note: String?, actor: String = "النظام"): StockCountSessionDto {
        val wh = inv.requireActiveWarehouse(warehouseId)
        val dateStr = date?.takeIf { it.isNotBlank() } ?: engine.today()
        val sid = db.withTransaction {
            val no = engine.nextSeq("stock_count", 1)
            val maxMoveId = dao.getMaxStockMovementId() ?: 0
            val snapAt = engine.nowTimestamp()
            val id = dao.insertStockCountSession(
                StockCountSessionEntity(
                    no = no,
                    date = dateStr,
                    warehouseId = wh.id,
                    branchId = wh.branchId ?: 1,
                    status = "in_progress",
                    snapshotAt = snapAt,
                    lastMovementIdAtSnapshot = maxMoveId,
                    note = note,
                    createdBy = actor
                )
            ).toInt()

            val products = dao.getProducts().associateBy { it.id }
            val stocks = dao.getStocksByWarehouse(wh.id)
            val pUnits = dao.getAllProductUnits()
            for (st in stocks) {
                val prod = products[st.productId] ?: continue
                val avgCost = inv.effectiveAvgCost(st, pUnits.filter { it.productStockId == st.id })
                dao.insertStockCountItem(
                    StockCountItemEntity(
                        sessionId = id,
                        productId = prod.id,
                        productName = prod.name,
                        barcode = prod.barcode,
                        snapshotQtyBase = st.quantity,
                        countedQtyBase = null,
                        varianceQtyBase = 0.0,
                        unitCostBase = avgCost,
                        varianceValue = 0.0
                    )
                )
            }
            engine.audit("StockCountSession", "CREATE", "بدء جلسة جرد فعلي #$no للمستودع ${wh.name}", actor)
            id
        }
        return getCountSessionDto(sid)
    }

    suspend fun updateCountSessionItems(sessionId: Int, items: List<StockCountItemDto>, actor: String = "النظام"): StockCountSessionDto {
        db.withTransaction {
            val s = dao.getStockCountSessionById(sessionId) ?: throw IllegalStateException("جلسة الجرد غير موجودة")
            if (s.status == "posted" || s.status == "cancelled") {
                throw IllegalStateException("لا يمكن تعديل جلسة جرد مرحلة أو ملغاة")
            }
            val products = dao.getProducts().associateBy { it.id }
            val existing = dao.getStockCountItems(s.id).associateBy { it.productId }
            for (dto in items) {
                val prod = products[dto.productId] ?: continue
                val cur = existing[dto.productId]
                val counted = dto.countedQtyBase?.let {
                    InventoryMath.validateQuantityPrecision(it, prod.unitPrecision, "الكمية المعدودة (${prod.name})")
                }
                val snap = cur?.snapshotQtyBase ?: dto.snapshotQtyBase
                val cost = cur?.unitCostBase ?: dto.unitCostBase
                val variance = if (counted != null) MoneyMath.subtract(counted, snap, 6) else 0.0
                val varVal = InventoryMath.computeLineValue(variance, cost)
                if (cur != null) {
                    dao.updateStockCountItem(
                        cur.copy(
                            countedQtyBase = counted,
                            varianceQtyBase = variance,
                            varianceValue = varVal,
                            reason = dto.reason?.trim()?.takeIf { it.isNotEmpty() }
                        )
                    )
                } else {
                    dao.insertStockCountItem(
                        StockCountItemEntity(
                            sessionId = s.id,
                            productId = prod.id,
                            productName = prod.name,
                            barcode = prod.barcode,
                            snapshotQtyBase = snap,
                            countedQtyBase = counted,
                            varianceQtyBase = variance,
                            unitCostBase = cost,
                            varianceValue = varVal,
                            reason = dto.reason?.trim()?.takeIf { it.isNotEmpty() }
                        )
                    )
                }
            }
            engine.audit("StockCountSession", "UPDATE", "تحديث نتائج عد جلسة الجرد #${s.no}", actor)
        }
        return getCountSessionDto(sessionId)
    }

    suspend fun scanBarcodeInCountSession(sessionId: Int, req: StockCountScanRequest, actor: String = "النظام"): StockCountSessionDto {
        val lookup = inv.lookupByBarcode(req.barcode)
        val prod = lookup.product ?: throw IllegalStateException("لم يتم العثور على صنف بالباركود (${req.barcode})")
        db.withTransaction {
            val s = dao.getStockCountSessionById(sessionId) ?: throw IllegalStateException("جلسة الجرد غير موجودة")
            if (s.status == "posted" || s.status == "cancelled") {
                throw IllegalStateException("جلسة الجرد منتهية ولا تقبل مسحاً جديداً")
            }
            val cur = dao.getStockCountItems(s.id).firstOrNull { it.productId == prod.id }
            val nextQty = req.setExactQty ?: MoneyMath.add(cur?.countedQtyBase ?: 0.0, req.incrementBy, 6)
            val validated = InventoryMath.validateQuantityPrecision(nextQty, prod.unitPrecision, "الكمية المعدودة (${prod.name})")
            if (cur != null) {
                val variance = MoneyMath.subtract(validated, cur.snapshotQtyBase, 6)
                dao.updateStockCountItem(
                    cur.copy(
                        countedQtyBase = validated,
                        varianceQtyBase = variance,
                        varianceValue = InventoryMath.computeLineValue(variance, cur.unitCostBase)
                    )
                )
            } else {
                val stock = dao.getStock(prod.id, s.warehouseId)
                val units = stock?.let { dao.getProductUnitsByStock(it.id) }.orEmpty()
                val snapQty = stock?.quantity ?: 0.0
                val cost = stock?.let { inv.effectiveAvgCost(it, units) } ?: prod.avgCostBase
                val variance = MoneyMath.subtract(validated, snapQty, 6)
                dao.insertStockCountItem(
                    StockCountItemEntity(
                        sessionId = s.id,
                        productId = prod.id,
                        productName = prod.name,
                        barcode = prod.barcode,
                        snapshotQtyBase = snapQty,
                        countedQtyBase = validated,
                        varianceQtyBase = variance,
                        unitCostBase = cost,
                        varianceValue = InventoryMath.computeLineValue(variance, cost)
                    )
                )
            }
            engine.audit("StockCountSession", "SCAN", "مسح باركود ${prod.barcode} في جلسة الجرد #${s.no}", actor)
        }
        return getCountSessionDto(sessionId)
    }

    suspend fun refreshCountSnapshot(sessionId: Int, actor: String = "النظام"): StockCountSessionDto {
        db.withTransaction {
            val s = dao.getStockCountSessionById(sessionId) ?: throw IllegalStateException("جلسة الجرد غير موجودة")
            if (s.status == "posted" || s.status == "cancelled") {
                throw IllegalStateException("لا يمكن تحديث لقطة جلسة منتهية")
            }
            val maxMoveId = dao.getMaxStockMovementId() ?: 0
            val pUnits = dao.getAllProductUnits()
            for (it in dao.getStockCountItems(s.id)) {
                val st = dao.getStock(it.productId, s.warehouseId)
                val snap = st?.quantity ?: 0.0
                val cost = st?.let { stock -> inv.effectiveAvgCost(stock, pUnits.filter { pu -> pu.productStockId == stock.id }) } ?: it.unitCostBase
                val variance = it.countedQtyBase?.let { c -> MoneyMath.subtract(c, snap, 6) } ?: 0.0
                dao.updateStockCountItem(
                    it.copy(
                        snapshotQtyBase = snap,
                        unitCostBase = cost,
                        varianceQtyBase = variance,
                        varianceValue = InventoryMath.computeLineValue(variance, cost),
                        hasMovementConflict = false
                    )
                )
            }
            dao.updateStockCountSession(s.copy(snapshotAt = engine.nowTimestamp(), lastMovementIdAtSnapshot = maxMoveId))
            engine.audit("StockCountSession", "REFRESH", "تحديث لقطة الأرصدة لجلسة الجرد #${s.no}", actor)
        }
        return getCountSessionDto(sessionId)
    }

    suspend fun postCountSession(sessionId: Int, allowWithConflicts: Boolean = false, actor: String = "النظام"): StockCountSessionDto {
        val s = dao.getStockCountSessionById(sessionId) ?: throw IllegalStateException("جلسة الجرد غير موجودة")
        if (s.status == "posted") throw IllegalStateException("تم ترحيل جلسة الجرد مسبقاً")
        if (s.status == "cancelled") throw IllegalStateException("جلسة الجرد ملغاة")
        inv.requireActiveWarehouse(s.warehouseId)
        engine.requireOpenPeriod(s.date)

        val postMoves = dao.getStockMovementsAfterIdForWarehouse(s.warehouseId, s.lastMovementIdAtSnapshot)
        if (postMoves.isNotEmpty() && !allowWithConflicts) {
            throw IllegalStateException("تنبيه: تمت ${postMoves.size} حركة مخزنية بعد لقطة الجرد؛ يرجى تحديث اللقطة قبل الترحيل أو اختيار الاعتماد بعد المراجعة")
        }

        val items = dao.getStockCountItems(s.id)
        val changed = items.filter { it.countedQtyBase != null && abs(MoneyMath.subtract(it.countedQtyBase, it.snapshotQtyBase, 6)) > 0.0001 }

        var adjustmentId: Int? = null
        if (changed.isNotEmpty()) {
            val adjDraft = saveAdjustmentDraft(
                InventoryAdjustmentDto(
                    date = s.date,
                    warehouseId = s.warehouseId,
                    adjustmentType = "PHYSICAL_COUNT",
                    countSessionId = s.id,
                    note = "تسوية آلية من جلسة الجرد الفعلي #${s.no}${if (!s.note.isNullOrBlank()) " - ${s.note}" else ""}",
                    items = changed.map { it ->
                        InventoryAdjustmentItemDto(
                            productId = it.productId,
                            productName = it.productName,
                            systemQty = it.snapshotQtyBase,
                            actualQty = it.countedQtyBase!!,
                            unitCost = it.unitCostBase,
                            reason = it.reason ?: "فرق جرد فعلي - جلسة #${s.no}"
                        )
                    }
                ),
                actor = actor
            )
            val postedAdj = postAdjustment(adjDraft.id, actor = actor)
            adjustmentId = postedAdj.id
        }

        dao.updateStockCountSession(
            s.copy(
                status = "posted",
                adjustmentId = adjustmentId,
                postedAt = engine.nowTimestamp()
            )
        )
        engine.audit("StockCountSession", "POST", "اعتماد وترحيل جلسة الجرد #${s.no}", actor)
        return getCountSessionDto(sessionId)
    }

    suspend fun cancelCountSession(sessionId: Int, actor: String = "النظام"): StockCountSessionDto {
        val s = dao.getStockCountSessionById(sessionId) ?: throw IllegalStateException("جلسة الجرد غير موجودة")
        if (s.status == "posted") throw IllegalStateException("لا يمكن إلغاء جلسة جرد مرحلة")
        dao.updateStockCountSession(s.copy(status = "cancelled"))
        engine.audit("StockCountSession", "CANCEL", "إلغاء جلسة الجرد #${s.no}", actor)
        return getCountSessionDto(sessionId)
    }

    // ==================== VALUATION & GL RECONCILIATION ====================

    suspend fun getInventoryReconciliationReport(): InventoryReconciliationReportDto {
        val policy = inv.ensurePolicy()
        val products = dao.getProducts().associateBy { it.id }
        val warehouses = dao.getWarehouses().associateBy { it.id }
        val stocks = dao.getAllProductStocks()
        val pUnits = dao.getAllProductUnits()
        val movements = dao.getStockMovements()

        val movementNetMap = mutableMapOf<Pair<Int, Int>, Double>()
        var zeroCostIssueCount = 0
        for (m in movements) {
            val key = m.productId to m.warehouseId
            val delta = MoneyMath.subtract(m.quantityBaseIn, m.quantityBaseOut, 6)
            movementNetMap[key] = MoneyMath.add(movementNetMap[key] ?: 0.0, delta, 6)
            if (m.quantityBaseOut > 0.0001 && m.unitCostBase <= 0.000001) {
                zeroCostIssueCount++
            }
        }

        val rows = mutableListOf<InventoryValuationRowDto>()
        val snapshots = mutableListOf<StockValuationSnapshot>()
        var discrepancyCount = 0
        val alerts = mutableListOf<String>()

        for (st in stocks) {
            val prod = products[st.productId] ?: continue
            val wh = warehouses[st.warehouseId] ?: continue
            val avg = inv.effectiveAvgCost(st, pUnits.filter { it.productStockId == st.id })
            val totalVal = InventoryMath.computeLineValue(st.quantity, avg)
            val movNet = MoneyMath.round(movementNetMap[st.productId to st.warehouseId] ?: 0.0, 4)
            val disc = MoneyMath.subtract(st.quantity, movNet, 4)
            val isNeg = st.quantity < -0.0001
            val isZeroCost = st.quantity > 0.0001 && avg <= 0.000001

            if (abs(disc) > 0.001) discrepancyCount++
            snapshots += StockValuationSnapshot(st.productId, st.warehouseId, st.quantity, avg)
            rows += InventoryValuationRowDto(
                productId = prod.id,
                productNo = prod.no,
                productName = prod.name,
                warehouseId = wh.id,
                warehouseName = wh.name,
                quantityBase = MoneyMath.round(st.quantity, 4),
                avgCostBase = MoneyMath.round(avg, 6),
                totalValue = totalVal,
                movementNetQty = movNet,
                qtyDiscrepancy = disc,
                isNegative = isNeg,
                isZeroCostWithQty = isZeroCost
            )
        }

        val invAcc = dao.getAccountBySystemKey("INVENTORY")
        val postedJeIds = dao.getJournalEntries()
            .filter { it.status == "posted" || it.status == "reversed" }
            .map { it.id }
            .toSet()
        val glBal = if (invAcc != null) {
            val lines = dao.getAllJournalLines().filter { it.accountId == invAcc.id && it.journalEntryId in postedJeIds }
            MoneyMath.subtract(MoneyMath.sum(lines.map { it.debit }), MoneyMath.sum(lines.map { it.credit }))
        } else 0.0

        val summary = InventoryMath.summarizeValuation(snapshots, glBal)
        val expiryAlerts = inv.getExpiryAlertsDto()

        if (!summary.isReconciled) {
            alerts += "يوجد فرق بين تقييم المخزون الفعلي (${summary.totalPhysicalValue}) ورصيد حساب المخزون بدفتر الأستاذ 1104 (${summary.glBalance}) بمقدار ${summary.variance}"
        }
        if (summary.negativeCount > 0) {
            alerts += "تم رصد ${summary.negativeCount} سجل مخزون برصيد سالب تاريخي يجب معالجته عبر التسوية"
        }
        if (zeroCostIssueCount > 0) {
            alerts += "تم رصد $zeroCostIssueCount حركة صرف سابقة بتكلفة صفرية قد تحتاج لمراجعة التكلفة"
        }
        if (expiryAlerts.expiredCount > 0) {
            alerts += "يوجد ${expiryAlerts.expiredCount} دفعة منتهية الصلاحية ما زال بها رصيد متبقٍ"
        }

        return InventoryReconciliationReportDto(
            costingMethod = policy.costingMethod,
            totalPhysicalQuantity = summary.totalPhysicalQty,
            totalPhysicalValuation = summary.totalPhysicalValue,
            inventoryGlAccountCode = invAcc?.code ?: "1104",
            inventoryGlBalance = summary.glBalance,
            glValuationVariance = summary.variance,
            isGlReconciled = summary.isReconciled,
            negativeStockCount = summary.negativeCount,
            movementDiscrepancyCount = discrepancyCount,
            zeroCostIssueCount = zeroCostIssueCount,
            expiredActiveBatchCount = expiryAlerts.expiredCount,
            rows = rows.sortedWith(compareBy({ it.warehouseName }, { it.productNo })),
            alerts = alerts
        )
    }
}
