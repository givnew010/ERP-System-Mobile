package com.example

import com.example.data.network.InventoryPolicyDto
import com.example.data.network.InventoryReconciliationReportDto
import com.example.data.network.InventoryValuationRowDto
import com.example.data.network.ProductBatchDto
import com.example.data.network.StockCountItemDto
import com.example.data.network.StockCountSessionDto
import com.example.data.network.WarehouseTransferDto
import com.example.data.network.WarehouseTransferItemDto
import com.example.util.BatchAllocationCandidate
import com.example.util.InventoryMath
import com.example.util.StockValuationSnapshot
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InventoryPhase3UnitTest {

    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    private fun expectThrows(block: () -> Unit): Throwable {
        var caught: Throwable? = null
        try {
            block()
        } catch (t: Throwable) {
            caught = t
        }
        assertTrue("Expected exception to be thrown", caught != null)
        return caught!!
    }

    @Test
    fun wacCalculationAndEdgeCases() {
        // Initial empty stock takes incoming cost
        assertEquals(42.5, InventoryMath.computeWac(0.0, 0.0, 10.0, 42.5), 0.000001)

        // (10 * 50 + 10 * 80) / 20 = 65.0
        assertEquals(65.0, InventoryMath.computeWac(10.0, 50.0, 10.0, 80.0), 0.000001)

        // Weighted rounding to 6 decimals: (3 * 10 + 2 * 13) / 5 = 11.2
        assertEquals(11.2, InventoryMath.computeWac(3.0, 10.0, 2.0, 13.0), 0.000001)

        // Negative existing balance recovers cleanly to incoming unit cost
        assertEquals(99.0, InventoryMath.computeWac(-4.0, 20.0, 6.0, 99.0), 0.000001)

        // Zero incoming quantity preserves current WAC
        assertEquals(55.25, InventoryMath.computeWac(10.0, 55.25, 0.0, 100.0), 0.000001)

        // Monetary line valuation rounds cleanly to 2 decimals via BigDecimal
        assertEquals(33.33, InventoryMath.computeLineValue(3.0, 11.111), 0.001)
    }

    @Test
    fun unitPrecisionValidation() {
        assertEquals(5.0, InventoryMath.requirePositivePrecision(5.0, 0), 0.000001)
        assertEquals(2.75, InventoryMath.validateQuantityPrecision(2.75, 2), 0.000001)
        assertEquals(0.0, InventoryMath.validateQuantityPrecision(0.0, 2), 0.000001)

        expectThrows { InventoryMath.requirePositivePrecision(0.0, 2) }
        expectThrows { InventoryMath.validateQuantityPrecision(-1.0, 2) }
        expectThrows { InventoryMath.requirePositivePrecision(1.5, 0) }
        expectThrows { InventoryMath.validateQuantityPrecision(1.234, 2) }
    }

    @Test
    fun negativeStockResolutionAndGuard() {
        assertFalse(InventoryMath.resolveAllowNegative(null, false))
        assertTrue(InventoryMath.resolveAllowNegative(null, true))
        assertTrue(InventoryMath.resolveAllowNegative(true, false))
        assertFalse(InventoryMath.resolveAllowNegative(false, true))

        // Allowed when sufficient stock
        InventoryMath.assertStockAvailable("صنف أ", "رئيسي", 10.0, 10.0, allowNegative = false)

        // Rejected when insufficient and allowNegative = false
        expectThrows {
            InventoryMath.assertStockAvailable("صنف أ", "رئيسي", 5.0, 5.5, allowNegative = false)
        }

        // Allowed when allowNegative = true
        InventoryMath.assertStockAvailable("صنف أ", "رئيسي", 2.0, 5.0, allowNegative = true)
    }

    @Test
    fun expiryClassificationAndBatchAllocationFefoAndFifo() {
        val today = "2026-12-01"

        val (expiredLvl, expiredDays) = InventoryMath.classifyExpiry("2026-11-28", today, warningDays = 30)
        assertEquals("EXPIRED", expiredLvl)
        assertEquals(-3, expiredDays)

        val (soonLvl, soonDays) = InventoryMath.classifyExpiry("2026-12-20", today, warningDays = 30)
        assertEquals("EXPIRING_SOON", soonLvl)
        assertEquals(19, soonDays)

        val (validLvl, validDays) = InventoryMath.classifyExpiry("2027-06-01", today, warningDays = 30)
        assertEquals("VALID", validLvl)
        assertTrue((validDays ?: 0) > 30)

        val (noneLvl, noneDays) = InventoryMath.classifyExpiry(null, today, warningDays = 30)
        assertEquals("NONE", noneLvl)
        assertNull(noneDays)

        val candidates = listOf(
            BatchAllocationCandidate(1, "B-EXP", "2026-11-01", 10.0, 40.0, "ACTIVE"),
            BatchAllocationCandidate(2, "B-BLK", "2027-01-01", 10.0, 41.0, "BLOCKED"),
            BatchAllocationCandidate(3, "B-LATER", "2027-08-01", 6.0, 45.0, "ACTIVE"),
            BatchAllocationCandidate(4, "B-SOONER", "2027-02-01", 4.0, 42.0, "ACTIVE")
        )

        // FEFO skips expired & blocked, allocates earliest expiry (B-SOONER=4) then B-LATER=3
        val fefoAlloc = InventoryMath.allocateBatches(
            candidates = candidates,
            requiredQtyBase = 7.0,
            todayDate = today,
            blockExpired = true,
            allocationPolicy = "FEFO"
        )
        assertEquals(2, fefoAlloc.size)
        assertEquals("B-SOONER", fefoAlloc[0].batchNo)
        assertEquals(4.0, fefoAlloc[0].allocatedQtyBase, 0.0001)
        assertEquals("B-LATER", fefoAlloc[1].batchNo)
        assertEquals(3.0, fefoAlloc[1].allocatedQtyBase, 0.0001)

        // FIFO skips expired & blocked, allocates lowest batchId (id=3 B-LATER) first
        val fifoAlloc = InventoryMath.allocateBatches(
            candidates = candidates,
            requiredQtyBase = 5.0,
            todayDate = today,
            blockExpired = true,
            allocationPolicy = "FIFO"
        )
        assertEquals(1, fifoAlloc.size)
        assertEquals("B-LATER", fifoAlloc[0].batchNo)
        assertEquals(5.0, fifoAlloc[0].allocatedQtyBase, 0.0001)

        // Selecting expired preferred batch while blockExpired=true throws
        expectThrows {
            InventoryMath.allocateBatches(
                candidates = candidates,
                requiredQtyBase = 2.0,
                todayDate = today,
                blockExpired = true,
                allocationPolicy = "FEFO",
                preferredBatchId = 1
            )
        }
    }

    @Test
    fun valuationSummaryDetectsReconciliationAndNegatives() {
        val balanced = InventoryMath.summarizeValuation(
            stocks = listOf(
                StockValuationSnapshot(1, 1, 10.0, 50.0),
                StockValuationSnapshot(2, 1, 4.0, 25.0)
            ),
            glInventoryBalance = 600.0
        )
        assertTrue(balanced.isReconciled)
        assertEquals(14.0, balanced.totalPhysicalQty, 0.0001)
        assertEquals(600.0, balanced.totalPhysicalValue, 0.001)
        assertEquals(0, balanced.negativeCount)

        val mismatched = InventoryMath.summarizeValuation(
            stocks = listOf(
                StockValuationSnapshot(1, 1, -2.0, 50.0),
                StockValuationSnapshot(2, 1, 10.0, 30.0)
            ),
            glInventoryBalance = 250.0
        )
        assertFalse(mismatched.isReconciled)
        assertEquals(-50.0, mismatched.variance, 0.001)
        assertEquals(1, mismatched.negativeCount)
    }

    @Test
    fun phase3DtosSerializeAndDeserializeViaMoshi() {
        val policy = InventoryPolicyDto(
            allowNegativeStock = false,
            costingMethod = "WAC",
            expiryWarningDays = 45,
            blockExpiredIssue = true,
            allocationPolicy = "FEFO",
            enforceBatchOnTracked = true
        )
        val policyJson = moshi.adapter(InventoryPolicyDto::class.java).toJson(policy)
        assertEquals(policy, moshi.adapter(InventoryPolicyDto::class.java).fromJson(policyJson))

        val transfer = WarehouseTransferDto(
            id = 5,
            no = 12,
            date = "2026-12-01",
            fromWarehouseId = 1,
            fromWarehouseName = "الرئيسي",
            toWarehouseId = 2,
            toWarehouseName = "المعرض",
            status = "posted",
            totalCost = 980.0,
            items = listOf(
                WarehouseTransferItemDto(
                    productId = 1,
                    productName = "طابعة",
                    unitName = "حبة",
                    factor = 1.0,
                    quantity = 2.0,
                    baseQuantity = 2.0,
                    unitCostBase = 490.0,
                    totalCost = 980.0,
                    batchNo = "LOT-01"
                )
            )
        )
        val trJson = moshi.adapter(WarehouseTransferDto::class.java).toJson(transfer)
        assertEquals(transfer, moshi.adapter(WarehouseTransferDto::class.java).fromJson(trJson))

        val count = StockCountSessionDto(
            id = 2,
            no = 1,
            date = "2026-12-01",
            warehouseId = 1,
            status = "in_progress",
            snapshotAt = "2026-12-01 10:00:00",
            lastMovementIdAtSnapshot = 44,
            hasPostSnapshotMovements = true,
            postSnapshotMovementCount = 1,
            items = listOf(
                StockCountItemDto(
                    productId = 1,
                    productName = "طابعة",
                    barcode = "6281001001",
                    snapshotQtyBase = 24.0,
                    countedQtyBase = 23.0,
                    varianceQtyBase = -1.0,
                    unitCostBase = 490.0,
                    varianceValue = -490.0,
                    hasMovementConflict = true
                )
            )
        )
        val cntJson = moshi.adapter(StockCountSessionDto::class.java).toJson(count)
        assertEquals(count, moshi.adapter(StockCountSessionDto::class.java).fromJson(cntJson))

        val batch = ProductBatchDto(
            id = 7,
            productId = 1,
            warehouseId = 1,
            batchNo = "B-2026",
            expiryDate = "2027-01-15",
            receivedQtyBase = 10.0,
            remainingQtyBase = 6.0,
            unitCostBase = 25.0,
            status = "ACTIVE",
            expiryAlertLevel = "VALID",
            daysToExpiry = 45
        )
        val batchJson = moshi.adapter(ProductBatchDto::class.java).toJson(batch)
        assertEquals(batch, moshi.adapter(ProductBatchDto::class.java).fromJson(batchJson))

        val rec = InventoryReconciliationReportDto(
            costingMethod = "WAC",
            totalPhysicalQuantity = 100.0,
            totalPhysicalValuation = 5000.0,
            inventoryGlBalance = 5000.0,
            glValuationVariance = 0.0,
            isGlReconciled = true,
            rows = listOf(
                InventoryValuationRowDto(
                    productId = 1,
                    productNo = 1001,
                    productName = "طابعة",
                    warehouseId = 1,
                    warehouseName = "الرئيسي",
                    quantityBase = 100.0,
                    avgCostBase = 50.0,
                    totalValue = 5000.0,
                    movementNetQty = 100.0
                )
            )
        )
        val recJson = moshi.adapter(InventoryReconciliationReportDto::class.java).toJson(rec)
        assertEquals(rec, moshi.adapter(InventoryReconciliationReportDto::class.java).fromJson(recJson))
    }
}
