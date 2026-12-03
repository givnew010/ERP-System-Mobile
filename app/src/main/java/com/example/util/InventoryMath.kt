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
    val status: String
)

data class BatchAllocationResult(
    val batchId: Int,
    val batchNo: String,
    val allocatedQtyBase: Double,
    val unitCostBase: Double,
    val expiryDate: String?
)

data class StockValuationSnapshot(
    val productId: Int,
    val warehouseId: Int,
    val quantityBase: Double,
    val avgCostBase: Double
)

data class ValuationReconciliationSummary(
    val totalPhysicalQty: Double,
    val totalPhysicalValue: Double,
    val glBalance: Double,
    val variance: Double,
    val isReconciled: Boolean,
    val negativeCount: Int
)

object InventoryMath {
    private val ZERO = BigDecimal.ZERO

    fun validateQuantityPrecision(quantity: Double, unitPrecision: Int, fieldLabel: String = "الكمية"): Double {
        if (quantity.isNaN() || quantity.isInfinite() || quantity < 0.0) {
            throw IllegalArgumentException("$fieldLabel غير صالحة: يجب أن تكون قيمة غير سالبة")
        }
        val scale = unitPrecision.coerceIn(0, 6)
        val raw = MoneyMath.bd(quantity)
        val rounded = raw.setScale(scale, RoundingMode.HALF_UP)
        val diff = raw.subtract(rounded).abs()
        if (diff.compareTo(BigDecimal("0.000001")) > 0) {
            throw IllegalArgumentException("$fieldLabel ($quantity) تتجاوز الدقة العشرية المحددة للصنف ($scale خانات)")
        }
        return rounded.toDouble()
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
    ): Double {
        if (incomingQty <= 0.0000001) {
            return MoneyMath.round(currentAvgCost.coerceAtLeast(0.0), 6)
        }
        val safeInCost = incomingUnitCost.coerceAtLeast(0.0)
        if (currentQty <= 0.0000001) {
            return MoneyMath.round(safeInCost, 6)
        }
        val safeCurCost = currentAvgCost.coerceAtLeast(0.0)
        val curQtyBd = MoneyMath.bd(currentQty)
        val curCostBd = MoneyMath.bd(safeCurCost)
        val inQtyBd = MoneyMath.bd(incomingQty)
        val inCostBd = MoneyMath.bd(safeInCost)
        val totalQtyBd = curQtyBd.add(inQtyBd)
        if (totalQtyBd.compareTo(ZERO) <= 0) {
            return MoneyMath.round(safeInCost, 6)
        }
        val totalValBd = curQtyBd.multiply(curCostBd).add(inQtyBd.multiply(inCostBd))
        return totalValBd.divide(totalQtyBd, 6, RoundingMode.HALF_UP).toDouble()
    }

    fun computeLineValue(qtyBase: Double, unitCostBase: Double): Double =
        MoneyMath.multiply(qtyBase, unitCostBase, 2)

    fun resolveAllowNegative(productOverride: Boolean?, policyAllowNegative: Boolean): Boolean =
        productOverride ?: policyAllowNegative

    fun assertStockAvailable(
        productName: String,
        warehouseName: String,
        availableQty: Double,
        requestedQty: Double,
        allowNegative: Boolean
    ) {
        if (!allowNegative && MoneyMath.subtract(availableQty, requestedQty, 6) < -0.000001) {
            throw IllegalStateException(
                "الرصيد غير كافٍ للصنف ($productName) في ($warehouseName): المتاح ${MoneyMath.round(availableQty, 4)} والمطلوب ${MoneyMath.round(requestedQty, 4)} ولا يُسمح بالسحب بالسالب"
            )
        }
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
    ): List<BatchAllocationResult> {
        if (requiredQtyBase <= 0.000001) return emptyList()
        val usable = candidates.filter { it.remainingQtyBase > 0.000001 && !it.status.equals("BLOCKED", ignoreCase = true) }

        if (preferredBatchId != null) {
            val selected = usable.firstOrNull { it.batchId == preferredBatchId }
                ?: throw IllegalStateException("الدفعة المحددة غير متوفرة أو نفد رصيدها")
            val (level, _) = classifyExpiry(selected.expiryDate, todayDate, 30)
            if (blockExpired && (level == "EXPIRED" || selected.status.equals("EXPIRED", ignoreCase = true))) {
                throw IllegalStateException("لا يمكن الصرف من الدفعة (${selected.batchNo}) لأنها منتهية الصلاحية (${selected.expiryDate ?: ""})")
            }
            if (selected.remainingQtyBase + 0.000001 < requiredQtyBase) {
                throw IllegalStateException(
                    "الرصيد المتاح في الدفعة (${selected.batchNo}) هو ${MoneyMath.round(selected.remainingQtyBase, 4)} فقط والمطلوب ${MoneyMath.round(requiredQtyBase, 4)}"
                )
            }
            return listOf(
                BatchAllocationResult(
                    batchId = selected.batchId,
                    batchNo = selected.batchNo,
                    allocatedQtyBase = MoneyMath.round(requiredQtyBase, 6),
                    unitCostBase = selected.unitCostBase,
                    expiryDate = selected.expiryDate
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

        var remainingNeed = requiredQtyBase
        val result = mutableListOf<BatchAllocationResult>()
        for (batch in sorted) {
            if (remainingNeed <= 0.000001) break
            val take = minOf(remainingNeed, batch.remainingQtyBase)
            if (take > 0.000001) {
                result += BatchAllocationResult(
                    batchId = batch.batchId,
                    batchNo = batch.batchNo,
                    allocatedQtyBase = MoneyMath.round(take, 6),
                    unitCostBase = batch.unitCostBase,
                    expiryDate = batch.expiryDate
                )
                remainingNeed = MoneyMath.subtract(remainingNeed, take, 6)
            }
        }

        if (remainingNeed > 0.0001) {
            val available = eligible.sumOf { it.remainingQtyBase }
            throw IllegalStateException(
                "رصيد الدفعات الصالحة للصرف غير كافٍ: المتاح ${MoneyMath.round(available, 4)} والمطلوب ${MoneyMath.round(requiredQtyBase, 4)}"
            )
        }
        return result
    }

    fun summarizeValuation(
        stocks: List<StockValuationSnapshot>,
        glInventoryBalance: Double
    ): ValuationReconciliationSummary {
        val totalQty = MoneyMath.sum(stocks.map { it.quantityBase }, 4)
        val totalVal = MoneyMath.sum(stocks.map { computeLineValue(it.quantityBase, it.avgCostBase) }, 2)
        val variance = MoneyMath.subtract(totalVal, glInventoryBalance, 2)
        val negCount = stocks.count { it.quantityBase < -0.000001 }
        return ValuationReconciliationSummary(
            totalPhysicalQty = totalQty,
            totalPhysicalValue = totalVal,
            glBalance = MoneyMath.round(glInventoryBalance, 2),
            variance = variance,
            isReconciled = abs(variance) <= 0.05,
            negativeCount = negCount
        )
    }
}
