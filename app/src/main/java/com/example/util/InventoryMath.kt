package com.example.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs

data class BatchAllocationCandidate(
    val batchId: Int,
    val batchNo: String,
    val expiryDate: String?,
    val remainingQtyBase: Double,
    val unitCostBase: Double,
    val status: String,
    val remainingQtyBaseBd: BigDecimal = MoneyMath.bdExact(remainingQtyBase),
    val unitCostBaseBd: BigDecimal = MoneyMath.bdExact(unitCostBase)
)

data class BatchAllocationResult(
    val batchId: Int,
    val batchNo: String,
    val allocatedQtyBase: Double,
    val unitCostBase: Double,
    val expiryDate: String?,
    val allocatedQtyBaseBd: BigDecimal = MoneyMath.bdExact(allocatedQtyBase),
    val unitCostBaseBd: BigDecimal = MoneyMath.bdExact(unitCostBase)
)

data class StockValuationSnapshot(
    val productId: Int,
    val warehouseId: Int,
    val quantityBase: Double,
    val avgCostBase: Double,
    val quantityBaseBd: BigDecimal = MoneyMath.bdExact(quantityBase),
    val avgCostBaseBd: BigDecimal = MoneyMath.bdExact(avgCostBase)
)

data class ValuationReconciliationSummary(
    val totalPhysicalQty: Double,
    val totalPhysicalValue: Double,
    val glBalance: Double,
    val variance: Double,
    val isReconciled: Boolean,
    val negativeCount: Int,
    val totalPhysicalQtyBd: BigDecimal = MoneyMath.bdExact(totalPhysicalQty),
    val totalPhysicalValueBd: BigDecimal = MoneyMath.bdExact(totalPhysicalValue),
    val glBalanceBd: BigDecimal = MoneyMath.bdExact(glBalance),
    val varianceBd: BigDecimal = MoneyMath.bdExact(variance)
)

object InventoryMath {
    private val ZERO = BigDecimal.ZERO

    fun validateQuantityPrecision(quantity: BigDecimal, unitPrecision: Int, fieldLabel: String = "الكمية"): BigDecimal {
        if (quantity.compareTo(ZERO) < 0) {
            throw IllegalArgumentException("$fieldLabel غير صالحة: يجب أن تكون قيمة غير سالبة")
        }
        val scale = unitPrecision.coerceIn(0, 6)
        val rounded = quantity.setScale(scale, RoundingMode.HALF_UP)
        val diff = quantity.subtract(rounded).abs()
        if (diff.compareTo(BigDecimal("0.000001")) > 0) {
            throw IllegalArgumentException("$fieldLabel (${MoneyMath.formatDecimal(quantity, 0)}) تتجاوز الدقة العشرية المحددة للصنف ($scale خانات)")
        }
        return rounded
    }

    fun requirePositivePrecision(quantity: BigDecimal, unitPrecision: Int, fieldLabel: String = "الكمية"): BigDecimal {
        val validated = validateQuantityPrecision(quantity, unitPrecision, fieldLabel)
        if (validated.compareTo(BigDecimal("0.0000001")) <= 0) {
            throw IllegalArgumentException("$fieldLabel يجب أن تكون أكبر من صفر")
        }
        return validated
    }

    fun validateQuantityPrecision(quantity: Double, unitPrecision: Int, fieldLabel: String = "الكمية"): Double {
        if (quantity.isNaN() || quantity.isInfinite() || quantity < 0.0) {
            throw IllegalArgumentException("$fieldLabel غير صالحة: يجب أن تكون قيمة غير سالبة")
        }
        return validateQuantityPrecision(MoneyMath.bd(quantity), unitPrecision, fieldLabel).toDouble()
    }

    fun requirePositivePrecision(quantity: Double, unitPrecision: Int, fieldLabel: String = "الكمية"): Double {
        val validated = validateQuantityPrecision(quantity, unitPrecision, fieldLabel)
        if (validated <= 0.0000001) {
            throw IllegalArgumentException("$fieldLabel يجب أن تكون أكبر من صفر")
        }
        return validated
    }

    fun computeWac(
        currentQty: Double,
        currentAvgCost: Double,
        incomingQty: Double,
        incomingUnitCost: Double
    ): Double = computeWac(
        MoneyMath.bdExact(currentQty),
        MoneyMath.bdExact(currentAvgCost),
        MoneyMath.bdExact(incomingQty),
        MoneyMath.bdExact(incomingUnitCost)
    ).toDouble()

    fun computeWac(
        currentQty: BigDecimal,
        currentAvgCost: BigDecimal,
        incomingQty: BigDecimal,
        incomingUnitCost: BigDecimal
    ): BigDecimal {
        if (incomingQty.compareTo(ZERO) <= 0) {
            return currentAvgCost.max(ZERO).setScale(6, RoundingMode.HALF_UP)
        }
        val safeInCost = incomingUnitCost.max(ZERO)
        if (currentQty.compareTo(ZERO) <= 0) {
            return safeInCost.setScale(6, RoundingMode.HALF_UP)
        }
        val safeCurCost = currentAvgCost.max(ZERO)
        val totalQtyBd = currentQty.add(incomingQty)
        if (totalQtyBd.compareTo(ZERO) <= 0) {
            return safeInCost.setScale(6, RoundingMode.HALF_UP)
        }
        val totalValBd = currentQty.multiply(safeCurCost).add(incomingQty.multiply(safeInCost))
        return totalValBd.divide(totalQtyBd, 6, RoundingMode.HALF_UP)
    }

    fun computeLineValue(qtyBase: BigDecimal, unitCostBase: BigDecimal): BigDecimal =
        qtyBase.multiply(unitCostBase).setScale(2, RoundingMode.HALF_UP)

    fun computeLineValue(qtyBase: Double, unitCostBase: Double): Double =
        MoneyMath.multiply(qtyBase, unitCostBase, 2)

    fun resolveAllowNegative(productOverride: Boolean?, policyAllowNegative: Boolean): Boolean =
        productOverride ?: policyAllowNegative

    fun assertStockAvailable(
        productName: String,
        warehouseName: String,
        availableQty: BigDecimal,
        requestedQty: BigDecimal,
        allowNegative: Boolean
    ) {
        if (!allowNegative && availableQty.subtract(requestedQty).compareTo(ZERO) < 0) {
            throw IllegalStateException(
                "الرصيد غير كافٍ للصنف ($productName) في ($warehouseName): المتاح ${MoneyMath.formatDecimal(availableQty, 4)} والمطلوب ${MoneyMath.formatDecimal(requestedQty, 4)} ولا يُسمح بالسحب بالسالب"
            )
        }
    }

    fun assertStockAvailable(
        productName: String,
        warehouseName: String,
        availableQty: Double,
        requestedQty: Double,
        allowNegative: Boolean
    ) {
        assertStockAvailable(
            productName,
            warehouseName,
            MoneyMath.bdExact(availableQty),
            MoneyMath.bdExact(requestedQty),
            allowNegative
        )
    }

    fun classifyExpiry(expiryDate: String?, todayDate: String, warningDays: Int = 30): Pair<String, Int?> {
        val exp = expiryDate?.trim()?.take(10)
        if (exp.isNullOrBlank()) return "NONE" to null
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        val expMs = runCatching { fmt.parse(exp)?.time }.getOrNull() ?: return "NONE" to null
        val todayClean = todayDate.trim().take(10)
        val todayMs = runCatching { fmt.parse(todayClean)?.time }.getOrNull() ?: return "NONE" to null
        val diffDays = ((expMs - todayMs) / (24L * 60L * 60L * 1000L)).toInt()
        val level = when {
            diffDays < 0 -> "EXPIRED"
            diffDays <= warningDays.coerceAtLeast(0) -> "EXPIRING_SOON"
            else -> "VALID"
        }
        return level to diffDays
    }

    fun allocateBatches(
        candidates: List<BatchAllocationCandidate>,
        requiredQtyBase: Double,
        todayDate: String,
        blockExpired: Boolean,
        allocationPolicy: String = "FEFO",
        preferredBatchId: Int? = null
    ): List<BatchAllocationResult> = allocateBatches(
        candidates = candidates,
        requiredQtyBase = MoneyMath.bdExact(requiredQtyBase),
        todayDate = todayDate,
        blockExpired = blockExpired,
        allocationPolicy = allocationPolicy,
        preferredBatchId = preferredBatchId
    )

    fun allocateBatches(
        candidates: List<BatchAllocationCandidate>,
        requiredQtyBase: BigDecimal,
        todayDate: String,
        blockExpired: Boolean,
        allocationPolicy: String = "FEFO",
        preferredBatchId: Int? = null
    ): List<BatchAllocationResult> {
        val reqBd = requiredQtyBase
        if (reqBd.compareTo(ZERO) <= 0) return emptyList()
        val usable = candidates.filter {
            it.remainingQtyBaseBd.compareTo(ZERO) > 0 &&
                !it.status.equals("BLOCKED", ignoreCase = true)
        }

        if (preferredBatchId != null) {
            val selected = usable.firstOrNull { it.batchId == preferredBatchId }
                ?: throw IllegalStateException("الدفعة المحددة غير متوفرة أو نفد رصيدها")
            val (level, _) = classifyExpiry(selected.expiryDate, todayDate, 30)
            if (blockExpired && (level == "EXPIRED" || selected.status.equals("EXPIRED", ignoreCase = true))) {
                throw IllegalStateException("لا يمكن الصرف من الدفعة (${selected.batchNo}) لأنها منتهية الصلاحية (${selected.expiryDate ?: ""})")
            }
            val selRemBd = selected.remainingQtyBaseBd
            if (selRemBd.compareTo(reqBd) < 0) {
                throw IllegalStateException(
                    "الرصيد المتاح في الدفعة (${selected.batchNo}) هو ${MoneyMath.formatDecimal(selRemBd, 4)} فقط والمطلوب ${MoneyMath.formatDecimal(reqBd, 4)}"
                )
            }
            val allocBd = reqBd.setScale(6, RoundingMode.HALF_UP)
            return listOf(
                BatchAllocationResult(
                    batchId = selected.batchId,
                    batchNo = selected.batchNo,
                    allocatedQtyBase = allocBd.toDouble(),
                    unitCostBase = selected.unitCostBaseBd.toDouble(),
                    expiryDate = selected.expiryDate,
                    allocatedQtyBaseBd = allocBd,
                    unitCostBaseBd = selected.unitCostBaseBd
                )
            )
        }

        val eligible = if (blockExpired) {
            usable.filter {
                val (level, _) = classifyExpiry(it.expiryDate, todayDate, 30)
                level != "EXPIRED" && !it.status.equals("EXPIRED", ignoreCase = true)
            }
        } else usable

        if (eligible.isEmpty() && usable.isNotEmpty() && blockExpired) {
            throw IllegalStateException("جميع الدفعات المتاحة للصنف منتهية الصلاحية ولا يمكن صرفها حسب سياسة المخزون")
        }

        val sorted = if (allocationPolicy.equals("FIFO", ignoreCase = true)) {
            eligible.sortedBy { it.batchId }
        } else {
            eligible.sortedWith(compareBy<BatchAllocationCandidate>(
                { it.expiryDate.isNullOrBlank() },
                { it.expiryDate ?: "9999-12-31" },
                { it.batchId }
            ))
        }

        var remainingNeed = reqBd
        val result = mutableListOf<BatchAllocationResult>()
        for (batch in sorted) {
            if (remainingNeed.compareTo(ZERO) <= 0) break
            val remBd = batch.remainingQtyBaseBd
            val take = if (remainingNeed.compareTo(remBd) <= 0) remainingNeed else remBd
            if (take.compareTo(ZERO) > 0) {
                val takeScaled = take.setScale(6, RoundingMode.HALF_UP)
                result += BatchAllocationResult(
                    batchId = batch.batchId,
                    batchNo = batch.batchNo,
                    allocatedQtyBase = takeScaled.toDouble(),
                    unitCostBase = batch.unitCostBaseBd.toDouble(),
                    expiryDate = batch.expiryDate,
                    allocatedQtyBaseBd = takeScaled,
                    unitCostBaseBd = batch.unitCostBaseBd
                )
                remainingNeed = remainingNeed.subtract(take).max(ZERO).setScale(6, RoundingMode.HALF_UP)
            }
        }

        if (remainingNeed.compareTo(BigDecimal("0.0001")) > 0) {
            val available = eligible.fold(ZERO) { a, b -> a.add(b.remainingQtyBaseBd) }
            throw IllegalStateException(
                "رصيد الدفعات الصالحة للصرف غير كافٍ: المتاح ${MoneyMath.formatDecimal(available, 4)} والمطلوب ${MoneyMath.formatDecimal(reqBd, 4)}"
            )
        }
        return result
    }

    fun summarizeValuation(
        stocks: List<StockValuationSnapshot>,
        glInventoryBalance: Double
    ): ValuationReconciliationSummary = summarizeValuation(stocks, MoneyMath.bdExact(glInventoryBalance))

    fun summarizeValuation(
        stocks: List<StockValuationSnapshot>,
        glInventoryBalance: BigDecimal
    ): ValuationReconciliationSummary {
        val totalQty = stocks.fold(ZERO) { a, s -> a.add(s.quantityBaseBd) }
            .setScale(4, RoundingMode.HALF_UP)
        val totalVal = stocks.fold(ZERO) { a, s ->
            a.add(computeLineValue(s.quantityBaseBd, s.avgCostBaseBd))
        }.setScale(2, RoundingMode.HALF_UP)
        val glBd = glInventoryBalance.setScale(2, RoundingMode.HALF_UP)
        val variance = totalVal.subtract(glBd).setScale(2, RoundingMode.HALF_UP)
        val negCount = stocks.count { it.quantityBaseBd.compareTo(ZERO) < 0 }
        return ValuationReconciliationSummary(
            totalPhysicalQty = totalQty.toDouble(),
            totalPhysicalValue = totalVal.toDouble(),
            glBalance = glBd.toDouble(),
            variance = variance.toDouble(),
            isReconciled = variance.abs().compareTo(BigDecimal("0.05")) <= 0,
            negativeCount = negCount,
            totalPhysicalQtyBd = totalQty,
            totalPhysicalValueBd = totalVal,
            glBalanceBd = glBd,
            varianceBd = variance
        )
    }
}
