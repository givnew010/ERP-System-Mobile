package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.network.InventoryAdjustmentDto
import com.example.data.network.InventoryAdjustmentItemDto
import com.example.data.network.InvoiceItemDto
import com.example.data.network.ProductBatchDto
import com.example.data.network.ProductDto
import com.example.data.network.ProductUnitDto
import com.example.data.network.PurchaseInvoiceDto
import com.example.data.network.PurchaseReturnDto
import com.example.data.network.SalesInvoiceDto
import com.example.data.network.SalesReturnDto
import com.example.data.network.StockCountScanRequest
import com.example.data.network.WarehouseDto
import com.example.data.network.WarehouseTransferDto
import com.example.data.network.WarehouseTransferItemDto
import com.example.data.server.AccountingEngine
import com.example.util.MoneyMath
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InventoryPhase3RobolectricTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var engine: AccountingEngine
    private lateinit var today: String

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        AppDatabase.closeInstance()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        engine = AccountingEngine(db)
        engine.ensureSeeded()
        today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    @After
    fun tearDown() {
        db.close()
        AppDatabase.closeInstance()
    }

    private fun expectFailure(block: suspend () -> Unit): Throwable {
        var caught: Throwable? = null
        try {
            runBlocking { block() }
        } catch (t: Throwable) {
            caught = t
        }
        assertNotNull("Expected validation/domain error", caught)
        return caught!!
    }

    private suspend fun assertTrialBalanceAndGlReconciled() {
        val report = engine.getFinancialReport()
        val sumD = MoneyMath.sum(report.trialBalance.map { it.debitTotal })
        val sumC = MoneyMath.sum(report.trialBalance.map { it.creditTotal })
        assertTrue("Trial balance mismatch D=$sumD C=$sumC", MoneyMath.areBalanced(sumD, sumC))
        val invReport = engine.inventoryControl.getInventoryReconciliationReport()
        assertTrue(
            "GL 1104 (${invReport.inventoryGlBalance}) vs Physical WAC (${invReport.totalPhysicalValuation}) mismatch=${invReport.glValuationVariance}",
            invReport.isGlReconciled
        )
    }

    @Test
    fun subphase1_warehouseValidationInactiveAndDeleteProtection() = runBlocking<Unit> {
        val whNew = engine.inventory.saveWarehouse(
            WarehouseDto(code = "WH-099", name = "مستودع الدمام", branchId = 1, isActive = true),
            actor = "admin"
        )
        assertEquals("WH-099", whNew.code)

        // Duplicate code rejected (case-insensitive)
        expectFailure {
            engine.inventory.saveWarehouse(
                WarehouseDto(code = "wh-099", name = "مستودع مكرر", branchId = 1),
                actor = "admin"
            )
        }

        // Unreferenced warehouse deletes cleanly
        engine.inventory.deleteWarehouse(whNew.id, actor = "admin")
        assertFalse(engine.inventory.getWarehousesDto().any { it.id == whNew.id })

        // Main warehouse (id = 1) has stocks & invoices -> delete blocked
        expectFailure { engine.inventory.deleteWarehouse(1, actor = "admin") }

        // Deactivate warehouse 2 -> posting sales/transfer targeting inactive warehouse fails
        val wh2 = engine.inventory.getWarehousesDto().first { it.id == 2 }
        engine.inventory.saveWarehouse(wh2.copy(isActive = false), actor = "admin")
        expectFailure {
            engine.inventoryControl.saveTransfer(
                WarehouseTransferDto(
                    date = today,
                    fromWarehouseId = 1,
                    toWarehouseId = 2,
                    items = listOf(WarehouseTransferItemDto(productId = 1, quantity = 1.0))
                )
            )
        }
    }

    @Test
    fun subphase2_warehouseTransferDraftPostReverseAndZeroGlImpact() = runBlocking<Unit> {
        val productsBefore = engine.getProductsDto()
        val p1 = productsBefore.first { it.id == 1 }
        val wh1Before = p1.warehouseStocks.first { it.warehouseId == 1 }.quantity
        val totalBefore = p1.totalQuantityAllWarehouses
        val jeCountBefore = db.dao().getJournalEntries().size

        // Same-warehouse transfer rejected
        expectFailure {
            engine.inventoryControl.saveTransfer(
                WarehouseTransferDto(
                    date = today,
                    fromWarehouseId = 1,
                    toWarehouseId = 1,
                    items = listOf(WarehouseTransferItemDto(productId = p1.id, quantity = 2.0))
                )
            )
        }

        // Valid draft -> save -> post
        val draft = engine.inventoryControl.saveTransfer(
            WarehouseTransferDto(
                date = today,
                fromWarehouseId = 1,
                toWarehouseId = 2,
                note = "تغذية المعرض",
                items = listOf(
                    WarehouseTransferItemDto(
                        productId = p1.id,
                        productName = p1.name,
                        unitName = "حبة",
                        factor = 1.0,
                        quantity = 5.0
                    )
                )
            ),
            actor = "admin"
        )
        assertEquals("draft", draft.status)

        val posted = engine.inventoryControl.postTransfer(draft.id, actor = "admin")
        assertEquals("posted", posted.status)

        // Duplicate post rejected
        expectFailure { engine.inventoryControl.postTransfer(draft.id, actor = "admin") }

        val p1AfterPost = engine.getProductsDto().first { it.id == p1.id }
        assertEquals(wh1Before - 5.0, p1AfterPost.warehouseStocks.first { it.warehouseId == 1 }.quantity, 0.0001)
        assertEquals(5.0, p1AfterPost.warehouseStocks.first { it.warehouseId == 2 }.quantity, 0.0001)
        assertEquals(totalBefore, p1AfterPost.totalQuantityAllWarehouses, 0.0001)

        // No GL entry created & reconciliation intact
        assertEquals(jeCountBefore, db.dao().getJournalEntries().size)
        assertTrialBalanceAndGlReconciled()

        // Reverse transfer restores source and destination balances cleanly
        val reversed = engine.inventoryControl.reverseTransfer(posted.id, actor = "admin")
        assertEquals("reversed", reversed.status)

        val p1AfterRev = engine.getProductsDto().first { it.id == p1.id }
        assertEquals(wh1Before, p1AfterRev.warehouseStocks.first { it.warehouseId == 1 }.quantity, 0.0001)
        assertEquals(0.0, p1AfterRev.warehouseStocks.first { it.warehouseId == 2 }.quantity, 0.0001)
        assertTrialBalanceAndGlReconciled()
    }

    @Test
    fun subphase3_and_5_negativeStockPolicyAndBarcodeEnforcement() = runBlocking<Unit> {
        // Default policy disallows negative stock
        val p1 = engine.getProductsDto().first { it.id == 1 }
        val wh1Qty = p1.warehouseStocks.first { it.warehouseId == 1 }.quantity

        val overSale = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = today,
                customerId = 1,
                warehouseId = 1,
                paymentType = "cash",
                items = listOf(
                    InvoiceItemDto(
                        productId = p1.id,
                        productName = p1.name,
                        unitName = "حبة",
                        factor = 1.0,
                        quantity = wh1Qty + 50.0,
                        price = 680.0
                    )
                )
            )
        )
        expectFailure { engine.postSalesInvoice(overSale.id) }

        // Duplicate barcode rejected; valid lookup works; unknown returns found=false
        expectFailure {
            engine.saveProduct(
                ProductDto(
                    name = "منتج باركود مكرر",
                    barcode = p1.barcode,
                    categoryId = 1,
                    warehouseId = 1,
                    currentQuantity = 0.0,
                    units = listOf(ProductUnitDto(unitId = 1, isBaseUnit = true, factor = 1.0, salePrice = 100.0, purchasePrice = 60.0))
                )
            )
        }
        val found = engine.inventory.lookupByBarcode(p1.barcode!!)
        assertTrue(found.found)
        assertEquals(p1.id, found.product?.id)
        val unknown = engine.inventory.lookupByBarcode("999999999999")
        assertFalse(unknown.found)
        assertNull(unknown.product)

        // Blank barcodes allowed for multiple products without collision
        val b1 = engine.saveProduct(
            ProductDto(
                name = "خدمة بدون باركود 1",
                barcode = "",
                categoryId = 1,
                warehouseId = 1,
                currentQuantity = 0.0,
                units = listOf(ProductUnitDto(unitId = 1, isBaseUnit = true, factor = 1.0, salePrice = 50.0, purchasePrice = 20.0))
            )
        )
        val b2 = engine.saveProduct(
            ProductDto(
                name = "خدمة بدون باركود 2",
                barcode = null,
                categoryId = 1,
                warehouseId = 1,
                currentQuantity = 0.0,
                units = listOf(ProductUnitDto(unitId = 1, isBaseUnit = true, factor = 1.0, salePrice = 60.0, purchasePrice = 25.0))
            )
        )
        assertNull(b1.barcode)
        assertNull(b2.barcode)
    }

    @Test
    fun subphase6_batchAndExpiryTrackingFefoAndNonTrackedCompatibility() = runBlocking<Unit> {
        // Non-tracked product sells cleanly without batch or expiry
        val plain = engine.getProductsDto().first { !it.trackBatch && !it.trackExpiry }
        val plainSale = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = today,
                customerId = 1,
                warehouseId = 1,
                paymentType = "cash",
                items = listOf(InvoiceItemDto(productId = plain.id, unitName = "حبة", factor = 1.0, quantity = 1.0, price = 680.0))
            )
        )
        assertEquals("posted", engine.postSalesInvoice(plainSale.id).status)

        // Create a batch+expiry tracked product
        val pharma = engine.saveProduct(
            ProductDto(
                name = "محلول طبي معقم",
                barcode = "6289900112233",
                categoryId = 1,
                warehouseId = 1,
                currentQuantity = 0.0,
                unitPrecision = 0,
                trackBatch = true,
                trackExpiry = true,
                minStockLevel = 5.0,
                units = listOf(ProductUnitDto(unitId = 1, isBaseUnit = true, factor = 1.0, salePrice = 100.0, purchasePrice = 50.0, costPrice = 50.0))
            )
        )

        // Purchase missing batch rejected because enforceBatchOnTracked=true
        val missingBatchPurch = engine.savePurchaseInvoice(
            PurchaseInvoiceDto(
                date = today,
                supplierId = 1,
                warehouseId = 1,
                paymentType = "cash",
                items = listOf(InvoiceItemDto(productId = pharma.id, unitName = "حبة", factor = 1.0, quantity = 5.0, price = 50.0))
            )
        )
        expectFailure { engine.postPurchaseInvoice(missingBatchPurch.id) }

        // Receive 2 valid batches with different expiries
        val pExpSoon = engine.savePurchaseInvoice(
            PurchaseInvoiceDto(
                date = today,
                supplierId = 1,
                warehouseId = 1,
                paymentType = "credit",
                items = listOf(
                    InvoiceItemDto(productId = pharma.id, unitName = "حبة", factor = 1.0, quantity = 4.0, price = 50.0, batchNo = "LOT-EARLY", expiryDate = "2028-02-01"),
                    InvoiceItemDto(productId = pharma.id, unitName = "حبة", factor = 1.0, quantity = 6.0, price = 60.0, batchNo = "LOT-LATE", expiryDate = "2029-05-01")
                )
            )
        )
        engine.postPurchaseInvoice(pExpSoon.id)

        // Also seed an expired batch directly via adjustment/purchase to verify expiry blocking & alerts
        val expiredPurch = engine.savePurchaseInvoice(
            PurchaseInvoiceDto(
                date = today,
                supplierId = 1,
                warehouseId = 1,
                paymentType = "cash",
                items = listOf(
                    InvoiceItemDto(productId = pharma.id, unitName = "حبة", factor = 1.0, quantity = 3.0, price = 40.0, batchNo = "LOT-OLD", expiryDate = "2020-01-01")
                )
            )
        )
        engine.postPurchaseInvoice(expiredPurch.id)

        val alerts = engine.inventory.getExpiryAlertsDto()
        assertTrue(alerts.expiredCount >= 1)
        assertTrue(alerts.expiredBatches.any { it.batchNo == "LOT-OLD" })

        // Explicit sale from expired batch is blocked
        val oldBatch = engine.inventory.getBatchesDto(productId = pharma.id).first { it.batchNo == "LOT-OLD" }
        val expiredSale = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = today,
                customerId = 1,
                warehouseId = 1,
                paymentType = "cash",
                items = listOf(InvoiceItemDto(productId = pharma.id, unitName = "حبة", factor = 1.0, quantity = 1.0, price = 100.0, batchId = oldBatch.id, batchNo = oldBatch.batchNo))
            )
        )
        expectFailure { engine.postSalesInvoice(expiredSale.id) }

        // FEFO sale of 5 units skips LOT-OLD (expired), takes 4 from LOT-EARLY + 1 from LOT-LATE
        val validSale = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = today,
                customerId = 1,
                warehouseId = 1,
                paymentType = "cash",
                items = listOf(InvoiceItemDto(productId = pharma.id, unitName = "حبة", factor = 1.0, quantity = 5.0, price = 100.0))
            )
        )
        engine.postSalesInvoice(validSale.id)

        val batchesAfter = engine.inventory.getBatchesDto(productId = pharma.id).associateBy { it.batchNo }
        assertEquals(0.0, batchesAfter["LOT-EARLY"]!!.remainingQtyBase, 0.0001)
        assertEquals("DEPLETED", batchesAfter["LOT-EARLY"]!!.status)
        assertEquals(5.0, batchesAfter["LOT-LATE"]!!.remainingQtyBase, 0.0001)
        assertEquals(3.0, batchesAfter["LOT-OLD"]!!.remainingQtyBase, 0.0001)

        // Manual batch metadata edit / block works cleanly
        val updatedBatch = engine.inventory.saveBatchMetadata(
            ProductBatchDto(
                id = batchesAfter["LOT-LATE"]!!.id,
                productId = pharma.id,
                warehouseId = 1,
                batchNo = "LOT-LATE",
                expiryDate = "2029-05-01",
                status = "BLOCKED"
            ),
            actor = "admin"
        )
        assertEquals("BLOCKED", updatedBatch.status)
    }

    @Test
    fun subphase7_and_10_wacPurchaseReturnAndSalesReturnGlReconciliation() = runBlocking<Unit> {
        // Fresh untracked product starting at 0 qty
        val prod = engine.saveProduct(
            ProductDto(
                name = "جهاز نقاط بيع Pro",
                barcode = "6287700112233",
                categoryId = 1,
                warehouseId = 1,
                currentQuantity = 0.0,
                units = listOf(ProductUnitDto(unitId = 1, isBaseUnit = true, factor = 1.0, salePrice = 300.0, purchasePrice = 100.0, costPrice = 100.0))
            )
        )

        // Receipt 1: 10 @ 100, Receipt 2: 10 @ 140 -> WAC = 120.0, stock = 20 (val = 2400)
        val p1 = engine.savePurchaseInvoice(
            PurchaseInvoiceDto(
                date = today, supplierId = 1, warehouseId = 1, paymentType = "credit",
                items = listOf(InvoiceItemDto(productId = prod.id, unitName = "حبة", factor = 1.0, quantity = 10.0, price = 100.0))
            )
        )
        engine.postPurchaseInvoice(p1.id)

        val p2 = engine.savePurchaseInvoice(
            PurchaseInvoiceDto(
                date = today, supplierId = 1, warehouseId = 1, paymentType = "credit",
                items = listOf(InvoiceItemDto(productId = prod.id, unitName = "حبة", factor = 1.0, quantity = 10.0, price = 140.0))
            )
        )
        engine.postPurchaseInvoice(p2.id)

        val afterP2 = engine.getProductsDto().first { it.id == prod.id }
        assertEquals(20.0, afterP2.currentQuantity, 0.0001)
        assertEquals(120.0, afterP2.avgCostBase, 0.0001)

        // Sell 5 @ 300 -> COGS = 600, remaining = 15 @ 120 (1800)
        val s1 = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = today, customerId = 1, warehouseId = 1, paymentType = "credit",
                items = listOf(InvoiceItemDto(productId = prod.id, unitName = "حبة", factor = 1.0, quantity = 5.0, price = 300.0))
            )
        )
        engine.postSalesInvoice(s1.id)

        // Sales Return 2 -> restores 2 @ 120 (240) to Inventory 1104 vs COGS 4104
        val sr1 = engine.saveSalesReturn(
            SalesReturnDto(
                date = today, saleId = s1.id, customerId = 1, warehouseId = 1, paymentType = "credit",
                items = listOf(InvoiceItemDto(productId = prod.id, unitName = "حبة", factor = 1.0, quantity = 2.0, price = 300.0))
            )
        )
        engine.postSalesReturn(sr1.id)

        // Purchase Return 3 from p2 (price 140 while WAC is 120 -> credits 1104 by 360 and variance 60 to 4102)
        val pr1 = engine.savePurchaseReturn(
            PurchaseReturnDto(
                date = today, purchaseId = p2.id, supplierId = 1, warehouseId = 1, paymentType = "credit",
                items = listOf(InvoiceItemDto(productId = prod.id, unitName = "حبة", factor = 1.0, quantity = 3.0, price = 140.0))
            )
        )
        engine.postPurchaseReturn(pr1.id)

        val finalProd = engine.getProductsDto().first { it.id == prod.id }
        assertEquals(14.0, finalProd.currentQuantity, 0.0001)
        assertTrialBalanceAndGlReconciled()
    }

    @Test
    fun subphase8_and_9_controlledAdjustmentsAndPhysicalCountSessionWorkflow() = runBlocking<Unit> {
        val p1 = engine.getProductsDto().first { it.id == 1 }
        val startQty = p1.warehouseStocks.first { it.warehouseId == 1 }.quantity

        // Controlled adjustment draft requires reason
        expectFailure {
            engine.inventoryControl.saveAdjustmentDraft(
                InventoryAdjustmentDto(
                    date = today,
                    warehouseId = 1,
                    note = "",
                    items = listOf(InventoryAdjustmentItemDto(productId = p1.id, actualQty = startQty + 2.0, reason = ""))
                )
            )
        }

        // Valid adjustment draft -> post (+2) -> duplicate post rejected -> reverse (restores startQty)
        val adjDraft = engine.inventoryControl.saveAdjustmentDraft(
            InventoryAdjustmentDto(
                date = today,
                warehouseId = 1,
                note = "جرد أسبوعي",
                items = listOf(InventoryAdjustmentItemDto(productId = p1.id, actualQty = startQty + 2.0, reason = "زيادة غير مسجلة"))
            ),
            actor = "admin"
        )
        val adjPosted = engine.inventoryControl.postAdjustment(adjDraft.id, actor = "admin")
        assertEquals("posted", adjPosted.status)
        assertNotNull(adjPosted.journalEntryId)
        expectFailure { engine.inventoryControl.postAdjustment(adjPosted.id, actor = "admin") }
        assertTrialBalanceAndGlReconciled()

        val adjRev = engine.inventoryControl.reverseAdjustment(adjPosted.id, actor = "admin")
        assertEquals("reversed", adjRev.status)
        assertEquals(startQty, engine.getProductsDto().first { it.id == 1 }.currentQuantity, 0.0001)
        assertTrialBalanceAndGlReconciled()

        // Physical stock count session: create snapshot -> barcode scan -> concurrent sale triggers conflict -> refresh -> post
        val session = engine.inventoryControl.createCountSession(1, today, "جرد نهاية الشهر", actor = "admin")
        assertEquals("in_progress", session.status)

        // Concurrent sale after snapshot creates movement conflict
        val concurrentSale = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = today, customerId = 1, warehouseId = 1, paymentType = "cash",
                items = listOf(InvoiceItemDto(productId = p1.id, unitName = "حبة", factor = 1.0, quantity = 1.0, price = 680.0))
            )
        )
        engine.postSalesInvoice(concurrentSale.id)

        // Scan barcode twice to set physical count to currentQty - 2 (shortage of 2)
        val currentAfterSale = startQty - 1.0
        val afterScan = engine.inventoryControl.scanBarcodeInCountSession(
            session.id,
            StockCountScanRequest(barcode = p1.barcode!!, setExactQty = currentAfterSale - 2.0),
            actor = "admin"
        )
        assertTrue(afterScan.hasPostSnapshotMovements)

        // Posting without allowWithConflicts fails cleanly
        expectFailure { engine.inventoryControl.postCountSession(session.id, allowWithConflicts = false, actor = "admin") }

        // Refresh snapshot clears conflict and updates systemQty to post-sale quantity
        val refreshed = engine.inventoryControl.refreshCountSnapshot(session.id, actor = "admin")
        assertFalse(refreshed.hasPostSnapshotMovements)

        val postedCount = engine.inventoryControl.postCountSession(refreshed.id, allowWithConflicts = false, actor = "admin")
        assertEquals("posted", postedCount.status)
        assertNotNull(postedCount.adjustmentId)
        assertEquals(currentAfterSale - 2.0, engine.getProductsDto().first { it.id == 1 }.currentQuantity, 0.0001)
        assertTrialBalanceAndGlReconciled()
    }

    @Test
    fun subphase13_migration4To5PreservesV4DataAndInitializesPhase3Schema() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null) // in-memory SQLite instance
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `warehouses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `no` INTEGER NOT NULL, `name` TEXT NOT NULL, `address` TEXT, `phone` TEXT, `branchId` INTEGER)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `products` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `no` INTEGER NOT NULL, `name` TEXT NOT NULL, `barcode` TEXT, `categoryId` INTEGER NOT NULL, `isStopped` INTEGER NOT NULL, `expiryDate` TEXT, `notes` TEXT)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `product_stock` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `productId` INTEGER NOT NULL, `warehouseId` INTEGER NOT NULL, `quantity` REAL NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `product_units` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `productStockId` INTEGER NOT NULL, `unitId` INTEGER NOT NULL, `isBaseUnit` INTEGER NOT NULL, `factor` REAL NOT NULL, `salePrice` REAL NOT NULL, `purchasePrice` REAL NOT NULL, `costPrice` REAL NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `invoice_sales_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `invoiceId` INTEGER NOT NULL, `productStockId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productName` TEXT NOT NULL, `unitName` TEXT NOT NULL, `factor` REAL NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `discount` REAL NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `sales_return_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `salesReturnId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productStockId` INTEGER NOT NULL, `productName` TEXT NOT NULL, `unitName` TEXT NOT NULL, `factor` REAL NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `total` REAL NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `invoice_purchase_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `invoiceId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productUnitId` INTEGER, `productName` TEXT NOT NULL, `unitName` TEXT NOT NULL, `factor` REAL NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `discount` REAL NOT NULL, `total` REAL NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `purchase_return_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `purchaseReturnId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productUnitId` INTEGER, `productName` TEXT NOT NULL, `unitName` TEXT NOT NULL, `factor` REAL NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `total` REAL NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `stock_movements` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `productId` INTEGER NOT NULL, `warehouseId` INTEGER NOT NULL, `date` TEXT NOT NULL, `movementType` TEXT NOT NULL, `referenceType` TEXT NOT NULL, `referenceId` INTEGER NOT NULL, `quantityBaseIn` REAL NOT NULL, `quantityBaseOut` REAL NOT NULL, `beforeQtyBase` REAL NOT NULL, `afterQtyBase` REAL NOT NULL, `unitCostBase` REAL NOT NULL, `totalCost` REAL NOT NULL, `note` TEXT)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `inventory_adjustments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `no` INTEGER NOT NULL, `date` TEXT NOT NULL, `warehouseId` INTEGER NOT NULL, `status` TEXT NOT NULL, `note` TEXT)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `inventory_adjustment_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `adjustmentId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productName` TEXT NOT NULL, `systemQty` REAL NOT NULL, `actualQty` REAL NOT NULL, `quantityDifference` REAL NOT NULL, `unitCost` REAL NOT NULL, `reason` TEXT)")

                        // Seed sample v4 data that must survive MIGRATION_4_5 intact
                        db.execSQL("INSERT INTO warehouses (id, no, name, branchId) VALUES (1, 1, 'المستودع القديم', 1)")
                        db.execSQL("INSERT INTO products (id, no, name, barcode, categoryId, isStopped) VALUES (10, 1001, 'صنف قديم', '62800001', 1, 0)")
                        db.execSQL("INSERT INTO product_stock (id, productId, warehouseId, quantity) VALUES (1, 10, 1, 15.0)")
                        db.execSQL("INSERT INTO product_units (id, productStockId, unitId, isBaseUnit, factor, salePrice, purchasePrice, costPrice) VALUES (1, 1, 1, 1, 1.0, 90.0, 60.0, 60.0)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        val sqlDb = helper.writableDatabase
        AppDatabase.MIGRATION_4_5.migrate(sqlDb)

        // Warehouse code backfilled & row preserved
        sqlDb.query("SELECT code, name, isActive FROM warehouses WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("WH-001", c.getString(0))
            assertEquals("المستودع القديم", c.getString(1))
            assertEquals(1, c.getInt(2))
        }

        // Product stock avgCostBase backfilled from v4 base unit costPrice without losing quantity
        sqlDb.query("SELECT quantity, avgCostBase FROM product_stock WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(15.0, c.getDouble(0), 0.0001)
            assertEquals(60.0, c.getDouble(1), 0.0001)
        }

        // Default inventory_policies row created
        sqlDb.query("SELECT costingMethod, allowNegativeStock, allocationPolicy FROM inventory_policies WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("WAC", c.getString(0))
            assertEquals(0, c.getInt(1))
            assertEquals("FEFO", c.getString(2))
        }

        sqlDb.close()
        helper.close()
    }
}
