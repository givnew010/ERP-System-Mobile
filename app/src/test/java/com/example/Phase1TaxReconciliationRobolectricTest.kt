package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.network.*
import com.example.data.server.*
import com.example.security.EncryptedSessionStore
import com.example.util.ExportManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1TaxReconciliationRobolectricTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetDb()
    }

    @After
    fun tearDown() {
        resetDb()
    }

    private fun resetDb() {
        AppDatabase.closeInstance()
        val dbFile = AppDatabase.getDatabaseFile(context)
        AppDatabase.removeWalSidecarFiles(dbFile)
        if (dbFile.exists()) dbFile.delete()
        context.getSharedPreferences(EncryptedSessionStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun currentYearPrefix(): String {
        val cal = Calendar.getInstance()
        return String.format("%04d", cal.get(Calendar.YEAR))
    }

    @Test
    fun phase1_customTaxAccountsOpeningClosingAndManualAdjustmentReconciliation() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()
        val voucherEngine = AccountingVoucherExpenseEngine(engine)
        val phase2 = AccountingPhase2Engine(engine)
        val reporting = ReportingEngine(engine)
        val year = currentYearPrefix()

        // Create custom output & input leaf tax accounts under 6000
        val taxParent = dao.getAccounts().first { it.code == "6000" }
        val customOutAccId = dao.insertAccount(
            AccountEntity(
                code = "6103",
                name = "ضريبة مخرجات مخفضة 5%",
                type = "LIABILITY",
                normalBalance = "CREDIT",
                parentId = taxParent.id,
                isSystem = false,
                isLeaf = true,
                isActive = true
            )
        ).toInt()
        val customInAccId = dao.insertAccount(
            AccountEntity(
                code = "6104",
                name = "ضريبة مدخلات مخفضة 5%",
                type = "ASSET",
                normalBalance = "DEBIT",
                parentId = taxParent.id,
                isSystem = false,
                isLeaf = true,
                isActive = true
            )
        ).toInt()
        val vat5 = taxEngine.saveTaxConfig(
            TaxConfigSaveRequest(
                code = "VAT5",
                name = "ضريبة مخفضة 5%",
                rate = 0.05,
                taxType = "VAT",
                calculationMode = "EXCLUSIVE",
                salesAccountId = customOutAccId,
                purchaseAccountId = customInAccId
            ),
            actorName = "admin"
        )
        val vat15 = taxEngine.getTaxConfigs().first { it.code == "VAT15" }

        val cust = dao.getCustomers().first()
        val sup = dao.getSuppliers().first()
        val prod = engine.getProductsDto().first()
        val expAcc = dao.getAccounts().first { it.isLeaf && it.type == "EXPENSE" }
        val cashAcc = dao.getAccounts().first { it.systemKey == "CASH" }

        // Ensure enough stock for sales across February and June
        val prePur = engine.postPurchaseInvoice(
            engine.savePurchaseInvoice(
                PurchaseInvoiceDto(
                    date = "$year-02-05",
                    supplierId = sup.id,
                    warehouseId = 1,
                    paymentType = "cash",
                    taxConfigId = vat5.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 20.0,
                            price = 100.0,
                            taxConfigId = vat5.id
                        )
                    )
                )
            ).id
        )
        assertEquals(100.0, prePur.taxAmount, 0.01) // 2000 * 0.05 = 100.0

        val preSale = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = "$year-02-10",
                    customerId = cust.id,
                    warehouseId = 1,
                    paymentType = "cash",
                    taxConfigId = vat5.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 10.0,
                            price = 300.0,
                            taxConfigId = vat5.id
                        )
                    )
                )
            ).id
        )
        assertEquals(150.0, preSale.taxAmount, 0.01) // 3000 * 0.05 = 150.0

        // Period documents in June (VAT5 on custom 6103/6104 + VAT15 on 6101/6102)
        val junePur5 = engine.postPurchaseInvoice(
            engine.savePurchaseInvoice(
                PurchaseInvoiceDto(
                    date = "$year-06-10",
                    supplierId = sup.id,
                    warehouseId = 1,
                    paymentType = "cash",
                    taxConfigId = vat5.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 4.0,
                            price = 100.0,
                            taxConfigId = vat5.id
                        )
                    )
                )
            ).id
        )
        assertEquals(20.0, junePur5.taxAmount, 0.01)

        val juneSale5 = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = "$year-06-12",
                    customerId = cust.id,
                    warehouseId = 1,
                    paymentType = "cash",
                    taxConfigId = vat5.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 2.0,
                            price = 400.0,
                            taxConfigId = vat5.id
                        )
                    )
                )
            ).id
        )
        assertEquals(40.0, juneSale5.taxAmount, 0.01)

        val juneSale15 = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = "$year-06-15",
                    customerId = cust.id,
                    warehouseId = 1,
                    paymentType = "cash",
                    taxConfigId = vat15.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 1.0,
                            price = 200.0,
                            taxConfigId = vat15.id
                        )
                    )
                )
            ).id
        )
        assertEquals(30.0, juneSale15.taxAmount, 0.01)

        val juneExp5 = voucherEngine.postExpense(
            voucherEngine.saveExpense(
                ExpenseDto(
                    date = "$year-06-18",
                    expenseAccountId = expAcc.id,
                    paymentMode = "PAID",
                    cashAccountId = cashAcc.id,
                    amount = 200.0,
                    taxConfigId = vat5.id
                ),
                actor = "admin"
            ).id,
            actor = "admin"
        )
        assertEquals(10.0, juneExp5.taxAmount, 0.01)

        // Draft invoice and draft manual JE in June MUST be completely excluded from all 4 legs
        engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "$year-06-20",
                customerId = cust.id,
                warehouseId = 1,
                paymentType = "cash",
                taxConfigId = vat5.id,
                items = listOf(
                    InvoiceItemDto(
                        productStockId = prod.productStockId,
                        productId = prod.id,
                        productName = prod.name,
                        unitName = prod.units.first().unitName,
                        factor = 1.0,
                        quantity = 1.0,
                        price = 1000.0,
                        taxConfigId = vat5.id
                    )
                )
            )
        )
        phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "$year-06-21",
                description = "قيد مسودة مستبعد",
                lines = listOf(
                    JournalLineDto(accountId = cashAcc.id, debit = 99.0, credit = 0.0),
                    JournalLineDto(accountId = customOutAccId, debit = 0.0, credit = 99.0)
                )
            ),
            actor = "admin"
        )

        val juneFilter = ReportFilterRequest(fromDate = "$year-06-01", toDate = "$year-06-30")
        val taxRep = reporting.getTaxReport(juneFilter)
        val recon = reporting.getTaxReconciliationReport(juneFilter)

        assertTrue("Expected clean multi-account June reconciliation: ${recon.discrepancies}", recon.isFullyReconciled)
        assertEquals(70.0, recon.outputTaxSnapshotTotal, 0.01) // juneSale5 (40) + juneSale15 (30)
        assertEquals(70.0, recon.outputTaxJournalTotal, 0.01)
        assertEquals(70.0, recon.outputTaxGlBalance, 0.01)
        assertEquals(70.0, recon.outputTaxReportTotal, 0.01)
        assertEquals(30.0, recon.inputTaxSnapshotTotal, 0.01) // junePur5 (20) + juneExp5 (10)
        assertEquals(30.0, recon.inputTaxGlBalance, 0.01)
        assertEquals(30.0, recon.inputTaxReportTotal, 0.01)

        // Custom accounts 6103 & 6104 must have opening balance from February + exact June movement & closing
        val check6103 = recon.accountChecks.first { it.accountCode == "6103" }
        assertTrue(check6103.isReconciled)
        assertEquals(150.0, check6103.glOpeningBalance, 0.01)
        assertEquals(40.0, check6103.glLedgerBalance, 0.01)
        assertEquals(40.0, check6103.reportTaxTotal, 0.01)
        assertEquals(190.0, check6103.glClosingBalance, 0.01)

        val check6104 = recon.accountChecks.first { it.accountCode == "6104" }
        assertTrue(check6104.isReconciled)
        assertEquals(100.0, check6104.glOpeningBalance, 0.01)
        assertEquals(30.0, check6104.glLedgerBalance, 0.01)
        assertEquals(30.0, check6104.reportTaxTotal, 0.01)
        assertEquals(130.0, check6104.glClosingBalance, 0.01)

        // Verify per-account breakdown in TaxReportDto matches
        val rep6103 = taxRep.byAccount.first { it.accountCode == "6103" }
        assertEquals(40.0, rep6103.netSubledgerTax, 0.01)

        // Post manual JE hitting custom account 6103 -> flagged cleanly per-account & in net report
        val manJe = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "$year-06-25",
                description = "تسوية يدوية على ضريبة 5%",
                lines = listOf(
                    JournalLineDto(accountId = cashAcc.id, debit = 45.0, credit = 0.0),
                    JournalLineDto(accountId = customOutAccId, debit = 0.0, credit = 45.0)
                )
            ),
            actor = "admin"
        )
        phase2.postJournalEntry(manJe.id, "admin")

        val reconAfter = reporting.getTaxReconciliationReport(juneFilter)
        assertFalse(reconAfter.isFullyReconciled)
        assertEquals(45.0, reconAfter.manualTaxAdjustments, 0.01)
        val check6103After = reconAfter.accountChecks.first { it.accountCode == "6103" }
        assertFalse(check6103After.isReconciled)
        assertEquals(45.0, check6103After.manualAdjustmentsTotal, 0.01)
        assertEquals(85.0, check6103After.glLedgerBalance, 0.01)
        assertEquals(40.0, check6103After.reportTaxTotal, 0.01)
        assertEquals(45.0, check6103After.glVsReportDiff, 0.01)

        // Verify ExportManager handles the updated report schema cleanly
        val exportTable = ExportManager.fromTaxReconciliation(reconAfter)
        assertTrue(exportTable.columns.any { it.header == "افتتاحي الأستاذ" })
        assertTrue(exportTable.columns.any { it.header == "ختامي الأستاذ" })
    }

    @Test
    fun phase1_oppositeSignCancellationFailsPerAccountReconciliation() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val phase2 = AccountingPhase2Engine(engine)
        val reporting = ReportingEngine(engine)
        val year = currentYearPrefix()

        val taxOutAcc = dao.getAccounts().first { it.code == "6101" }
        val taxInAcc = dao.getAccounts().first { it.code == "6102" }
        val cashAcc = dao.getAccounts().first { it.systemKey == "CASH" }

        // Manual +50 credit on Output Tax (6101) AND Manual +50 debit on Input Tax (6102)
        // Net Payable variance cancels to 0 (+50 - 50 = 0), but BOTH accounts must fail per-account reconciliation!
        val je1 = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "$year-07-05",
                description = "تسوية يدوية مخرجات",
                lines = listOf(
                    JournalLineDto(accountId = cashAcc.id, debit = 50.0, credit = 0.0),
                    JournalLineDto(accountId = taxOutAcc.id, debit = 0.0, credit = 50.0)
                )
            ),
            actor = "admin"
        )
        phase2.postJournalEntry(je1.id, "admin")

        val je2 = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "$year-07-06",
                description = "تسوية يدوية مدخلات",
                lines = listOf(
                    JournalLineDto(accountId = taxInAcc.id, debit = 50.0, credit = 0.0),
                    JournalLineDto(accountId = cashAcc.id, debit = 0.0, credit = 50.0)
                )
            ),
            actor = "admin"
        )
        phase2.postJournalEntry(je2.id, "admin")

        val recon = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-07-01", toDate = "$year-07-31")
        )
        assertEquals(0.0, recon.manualTaxAdjustments, 0.01) // +50 - 50 cancels out
        assertFalse(
            "Opposite-sign errors canceling in net payable MUST still fail isFullyReconciled",
            recon.isFullyReconciled
        )
        assertFalse(recon.accountChecks.first { it.accountCode == "6101" }.isReconciled)
        assertFalse(recon.accountChecks.first { it.accountCode == "6102" }.isReconciled)
    }

    @Test
    fun phase1_crossPeriodReversalBranchIsolationAndSnapshotCorruptDetection() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val voucherEngine = AccountingVoucherExpenseEngine(engine)
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()
        val reporting = ReportingEngine(engine)
        val year = currentYearPrefix()

        val vat15 = taxEngine.getTaxConfigs().first { it.code == "VAT15" }
        val expAcc = dao.getAccounts().first { it.isLeaf && it.type == "EXPENSE" }
        val cashAcc = dao.getAccounts().first { it.systemKey == "CASH" }
        val cust = dao.getCustomers().first()
        val sup = dao.getSuppliers().first()
        val prod = engine.getProductsDto().first()

        // Create Branch 2 + Warehouse 2
        val b2Id = dao.insertBranch(BranchEntity(no = 2, name = "الفرع الثاني")).toInt()
        val wh2Id = dao.insertWarehouse(WarehouseEntity(no = 2, code = "WH2", name = "مخزن الفرع الثاني", branchId = b2Id)).toInt()

        // Post Branch 2 Purchase & Sales in August
        val b2Pur = engine.postPurchaseInvoice(
            engine.savePurchaseInvoice(
                PurchaseInvoiceDto(
                    date = "$year-08-05",
                    supplierId = sup.id,
                    warehouseId = wh2Id,
                    branchId = b2Id,
                    paymentType = "cash",
                    taxConfigId = vat15.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 10.0,
                            price = 100.0,
                            taxConfigId = vat15.id
                        )
                    )
                )
            ).id
        )
        assertEquals(150.0, b2Pur.taxAmount, 0.01)

        val b2Sale = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = "$year-08-08",
                    customerId = cust.id,
                    warehouseId = wh2Id,
                    branchId = b2Id,
                    paymentType = "cash",
                    taxConfigId = vat15.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 5.0,
                            price = 200.0,
                            taxConfigId = vat15.id
                        )
                    )
                )
            ).id
        )
        assertEquals(150.0, b2Sale.taxAmount, 0.01)

        // Branch 1 Expense in March reversed in August (cross-period reversal)
        val marchExp = voucherEngine.postExpense(
            voucherEngine.saveExpense(
                ExpenseDto(
                    date = "$year-03-10",
                    expenseAccountId = expAcc.id,
                    paymentMode = "PAID",
                    cashAccountId = cashAcc.id,
                    amount = 100.0,
                    taxConfigId = vat15.id,
                    branchId = 1
                ),
                actor = "admin"
            ).id,
            actor = "admin"
        )
        voucherEngine.reverseExpense(
            marchExp.id,
            ReversalRequest(date = "$year-08-12", reason = "عكس مصروف فترة سابقة"),
            actor = "admin"
        )

        // Same-period reversed expense in Branch 2 -> must net to zero & remain cleanly reconciled!
        val b2Exp = voucherEngine.postExpense(
            voucherEngine.saveExpense(
                ExpenseDto(
                    date = "$year-08-14",
                    expenseAccountId = expAcc.id,
                    paymentMode = "PAID",
                    cashAccountId = cashAcc.id,
                    amount = 200.0,
                    taxConfigId = vat15.id,
                    branchId = b2Id
                ),
                actor = "admin"
            ).id,
            actor = "admin"
        )
        voucherEngine.reverseExpense(
            b2Exp.id,
            ReversalRequest(date = "$year-08-15", reason = "عكس مصروف نفس الفترة"),
            actor = "admin"
        )

        // Verify Branch 2 isolation in August -> cleanly reconciled with only Branch 2 numbers
        val reconB2 = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-08-01", toDate = "$year-08-31", branchId = b2Id)
        )
        assertTrue("Branch 2 reconciliation must succeed: ${reconB2.discrepancies}", reconB2.isFullyReconciled)
        assertEquals(150.0, reconB2.outputTaxSnapshotTotal, 0.01)
        assertEquals(150.0, reconB2.inputTaxSnapshotTotal, 0.01)

        // Verify Branch 1 in August detects the cross-period reversal cleanly without polluting manualTaxAdjustments
        val reconB1 = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-08-01", toDate = "$year-08-31", branchId = 1)
        )
        assertEquals(0.0, reconB1.manualTaxAdjustments, 0.01)
        assertTrue(reconB1.discrepancies.any { it.sourceType == "REVERSAL_CROSS_PERIOD" && it.severity == "WARNING" })
        assertFalse(reconB1.isFullyReconciled)

        // Corrupt b2Sale snapshot directly in DB and confirm Branch 2 reconciliation flags ERROR + diff
        val rawInv = dao.getSalesInvoiceById(b2Sale.id)!!
        dao.updateSalesInvoice(rawInv.copy(taxAmount = rawInv.taxAmount + 25.0))
        val reconB2Corrupt = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-08-01", toDate = "$year-08-31", branchId = b2Id)
        )
        assertFalse(reconB2Corrupt.isFullyReconciled)
        assertTrue(reconB2Corrupt.discrepancies.any { it.severity == "ERROR" && it.sourceType == "SALES_INVOICE" })
        val outCheck6101 = reconB2Corrupt.accountChecks.first { it.accountCode == "6101" }
        assertEquals(25.0, outCheck6101.invoiceVsJournalDiff, 0.01)
    }
}
