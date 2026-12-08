package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.network.*
import com.example.data.server.*
import com.example.security.EncryptedSessionStore
import com.example.util.ExportManager
import com.example.util.MoneyMath
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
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

    @Test
    fun phase1_emptyPeriodInactiveHistoricalConfigAndZeroNetUnlinkedAccount() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()
        val phase2 = AccountingPhase2Engine(engine)
        val reporting = ReportingEngine(engine)
        val year = currentYearPrefix()

        // 1. Empty period returns exact "0.00" decimals and clean reconciliation (use 2024 since ensureSeeded seeds today() = 2026-12)
        val emptyRep = reporting.getTaxReport(ReportFilterRequest(fromDate = "2024-12-01", toDate = "2024-12-31"))
        val emptyRecon = reporting.getTaxReconciliationReport(ReportFilterRequest(fromDate = "2024-12-01", toDate = "2024-12-31"))
        assertEquals("0.00", emptyRep.netOutputTaxDecimal)
        assertEquals("0.00", emptyRep.netRecoverableInputTaxDecimal)
        assertEquals("0.00", emptyRep.netTaxPayableDecimal)
        assertTrue(emptyRecon.isFullyReconciled)
        assertTrue(emptyRecon.discrepancies.isEmpty())
        assertEquals("0.00", emptyRecon.netGlPayableDecimal)

        // 2. Post on custom account 6103 with VAT5, then deactivate BOTH VAT5 config and account 6103
        val taxParent = dao.getAccounts().first { it.code == "6000" }
        val histOutAccId = dao.insertAccount(
            AccountEntity(
                code = "6105",
                name = "ضريبة مخرجات تاريخية",
                type = "LIABILITY",
                normalBalance = "CREDIT",
                parentId = taxParent.id,
                isSystem = false,
                isLeaf = true,
                isActive = true
            )
        ).toInt()
        val vatHist = taxEngine.saveTaxConfig(
            TaxConfigSaveRequest(
                code = "VATHIST",
                name = "ضريبة تاريخية",
                rate = 0.05,
                taxType = "VAT",
                calculationMode = "EXCLUSIVE",
                salesAccountId = histOutAccId
            ),
            actorName = "admin"
        )
        val cust = dao.getCustomers().first()
        val sup = dao.getSuppliers().first()
        val prod = engine.getProductsDto().first()
        val vat15 = taxEngine.getTaxConfigs().first { it.code == "VAT15" }

        engine.postPurchaseInvoice(
            engine.savePurchaseInvoice(
                PurchaseInvoiceDto(
                    date = "$year-04-01",
                    supplierId = sup.id,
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
                            quantity = 5.0,
                            price = 100.0,
                            taxConfigId = vat15.id
                        )
                    )
                )
            ).id
        )
        engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = "$year-04-05",
                    customerId = cust.id,
                    warehouseId = 1,
                    paymentType = "cash",
                    taxConfigId = vatHist.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 1.0,
                            price = 500.0,
                            taxConfigId = vatHist.id
                        )
                    )
                )
            ).id
        )

        // Deactivate TaxConfig AND Account 6105 after posting -> historical reconciliation MUST stay intact!
        taxEngine.toggleTaxConfigActive(vatHist.id, "admin")
        dao.updateAccount(dao.getAccountById(histOutAccId)!!.copy(isActive = false))

        val aprilRecon = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-04-01", toDate = "$year-04-30")
        )
        assertTrue("Inactive historical tax config & account must remain reconciled: ${aprilRecon.discrepancies}", aprilRecon.isFullyReconciled)
        val histCheck = aprilRecon.accountChecks.first { it.accountCode == "6105" }
        assertEquals("25.00", histCheck.invoiceSnapshotTotalDecimal)
        assertEquals("25.00", histCheck.glLedgerBalanceDecimal)
        assertEquals("25.00", histCheck.reportTaxTotalDecimal)

        // 3. Unlinked tax account 6199 under 6000 with zero-net debit == credit (10.00 debit, 10.00 credit)
        val unlinkedAccId = dao.insertAccount(
            AccountEntity(
                code = "6199",
                name = "حساب ضريبي غير مربوط",
                type = "LIABILITY",
                normalBalance = "CREDIT",
                parentId = taxParent.id,
                isSystem = false,
                isLeaf = true,
                isActive = true
            )
        ).toInt()
        val jeZeroNet = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "$year-04-12",
                description = "حركة متقابلة صفرية على حساب غير مربوط",
                lines = listOf(
                    JournalLineDto(accountId = unlinkedAccId, debit = 10.0, credit = 0.0),
                    JournalLineDto(accountId = unlinkedAccId, debit = 0.0, credit = 10.0)
                )
            ),
            actor = "admin"
        )
        phase2.postJournalEntry(jeZeroNet.id, "admin")

        val aprilWithUnlinked = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-04-01", toDate = "$year-04-30")
        )
        assertTrue(
            "Zero-net gross movement on unlinked tax account MUST trigger TAX_ACCOUNT_UNLINKED warning",
            aprilWithUnlinked.discrepancies.any { it.sourceType == "TAX_ACCOUNT_UNLINKED" && it.severity == "WARNING" && it.sourceId == unlinkedAccId }
        )
    }

    @Test
    fun phase1_subCentDecimalPrecisionTrialBalanceGlLedgerAndExport() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val phase2 = AccountingPhase2Engine(engine)
        val reporting = ReportingEngine(engine)
        val year = currentYearPrefix()

        val cashAcc = dao.getAccounts().first { it.systemKey == "CASH" }
        val revAcc = dao.getAccounts().first { it.isLeaf && it.type == "REVENUE" }
        val taxOutAcc = dao.getAccounts().first { it.code == "6101" }

        // Post exact sub-cent FX manual entries: 10 * 0.004 = 0.04 and 0.005 HALF_UP check
        val fxJeId = dao.insertJournalEntry(
            JournalEntryEntity(
                entryNo = 9001,
                date = "$year-05-10",
                description = "قيد فروق كسور عشرية دقيقة",
                sourceType = "MANUAL",
                sourceId = 0,
                status = "posted",
                branchId = 1,
                currencyId = 1,
                exchangeRate = 0.004
            )
        ).toInt()
        // 10 lines x 0.004 debit cash + 10 lines x 0.004 credit revenue => exact 0.04
        for (i in 1..10) {
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = fxJeId,
                    accountId = cashAcc.id,
                    accountCode = cashAcc.code,
                    accountName = cashAcc.name,
                    debit = 0.004,
                    credit = 0.0,
                    currencyId = 1,
                    exchangeRate = 0.004,
                    foreignDebit = 1.0,
                    foreignCredit = 0.0
                )
            )
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = fxJeId,
                    accountId = revAcc.id,
                    accountCode = revAcc.code,
                    accountName = revAcc.name,
                    debit = 0.0,
                    credit = 0.004,
                    currencyId = 1,
                    exchangeRate = 0.004,
                    foreignDebit = 0.0,
                    foreignCredit = 1.0
                )
            )
        }
        // Boundary 0.005 HALF_UP on tax account in a second balanced entry
        val halfUpJeId = dao.insertJournalEntry(
            JournalEntryEntity(
                entryNo = 9002,
                date = "$year-05-11",
                description = "اختبار تقريب نصف للأعلى 0.005",
                sourceType = "MANUAL",
                sourceId = 0,
                status = "posted",
                branchId = 1
            )
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = halfUpJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = 0.005, credit = 0.0))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = halfUpJeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = 0.0, credit = 0.005))

        val mayFilter = ReportFilterRequest(fromDate = "$year-05-01", toDate = "$year-05-31", branchId = 1)
        val tb = reporting.getTrialBalanceReport(mayFilter)
        assertTrue(tb.isBalanced)
        assertEquals("0.00", tb.differenceDecimal)
        val cashRow = tb.rows.first { it.accountId == cashAcc.id }
        // 10 * 0.004 + 0.005 = 0.045 exact!
        assertEquals("0.045", cashRow.periodDebitDecimal)

        val gl = reporting.getGeneralLedgerReport(mayFilter.copy(accountId = cashAcc.id))
        assertEquals("0.045", gl.totalDebitDecimal)
        assertEquals("0.045", gl.closingBalanceDecimal)
        assertEquals("0.004", gl.rows.first().debitDecimal)

        val accLedger = phase2.getAccountLedger(cashAcc.id, "$year-05-01", "$year-05-31", branchId = 1)
        assertEquals("0.045", accLedger.totalDebitDecimal)
        assertEquals("0.045", accLedger.closingBalanceDecimal)

        val tbCsv = ExportManager.buildCsvString(ExportManager.fromTrialBalance(tb))
        assertTrue("CSV must preserve sub-cent exact string 0.045", tbCsv.contains("0.045"))
        val tbExcel = ExportManager.buildExcelSpreadsheetMl(ExportManager.fromTrialBalance(tb))
        assertTrue("Excel SpreadsheetML must emit 0.045 without scientific notation", tbExcel.contains(">0.045<"))

        val recon = reporting.getTaxReconciliationReport(mayFilter)
        assertEquals("0.005", recon.outputTaxGlBalanceDecimal)
        assertEquals(0.01, recon.outputTaxGlBalance, 0.0001) // HALF_UP(0.005) == 0.01
    }

    @Test
    fun phase1_unresolvableBranchHeaderConflictRecursiveReversalAndLeg4Failure() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()
        val reporting = ReportingEngine(engine)
        val year = currentYearPrefix()

        val taxOutAcc = dao.getAccounts().first { it.code == "6101" }
        val cashAcc = dao.getAccounts().first { it.systemKey == "CASH" }
        val cust = dao.getCustomers().first()
        val sup = dao.getSuppliers().first()
        val prod = engine.getProductsDto().first()
        val vat15 = taxEngine.getTaxConfigs().first { it.code == "VAT15" }

        val b2Id = dao.insertBranch(BranchEntity(no = 2, name = "الفرع الثاني")).toInt()
        val wh2Id = dao.insertWarehouse(WarehouseEntity(no = 2, code = "WH2", name = "مخزن 2", branchId = b2Id)).toInt()

        // Manual JE with branchId = null -> MUST NOT silently default to branch 1!
        val unresJeId = dao.insertJournalEntry(
            JournalEntryEntity(
                entryNo = 9101,
                date = "$year-09-05",
                description = "قيد ضريبي بدون فرع",
                sourceType = "MANUAL",
                sourceId = 0,
                status = "posted",
                branchId = null
            )
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = unresJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = 20.0, credit = 0.0))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = unresJeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = 0.0, credit = 20.0))

        // Unfiltered flags UNRESOLVABLE_BRANCH WARNING; filtered branchId = 1 excludes it cleanly!
        val unfilteredSep = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-09-01", toDate = "$year-09-30")
        )
        assertTrue(unfilteredSep.discrepancies.any { it.sourceType == "UNRESOLVABLE_BRANCH" && it.severity == "WARNING" })
        val b1Sep = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-09-01", toDate = "$year-09-30", branchId = 1)
        )
        assertEquals("0.00", b1Sep.outputTaxGlBalanceDecimal)
        assertFalse(b1Sep.discrepancies.any { it.sourceType == "UNRESOLVABLE_BRANCH" })

        // Recursive REVERSAL chain (depth 2) with branchId = null inheriting Branch 2 from original posted purchase/sale
        engine.postPurchaseInvoice(
            engine.savePurchaseInvoice(
                PurchaseInvoiceDto(
                    date = "$year-09-06",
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
                            quantity = 2.0,
                            price = 100.0,
                            taxConfigId = vat15.id
                        )
                    )
                )
            ).id
        )
        val saleB2 = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = "$year-09-08",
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
                            quantity = 1.0,
                            price = 200.0,
                            taxConfigId = vat15.id
                        )
                    )
                )
            ).id
        )
        val origJe = dao.getJournalEntries().first { it.sourceType == "INVOICE_SALES" && it.sourceId == saleB2.id }
        val rev1Id = dao.insertJournalEntry(
            JournalEntryEntity(
                entryNo = 9102,
                date = "$year-09-09",
                description = "عكس مرحلة 1",
                sourceType = "REVERSAL",
                sourceId = origJe.id,
                reversalOfId = origJe.id,
                branchId = null,
                status = "posted"
            )
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = rev1Id, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = 30.0, credit = 0.0))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = rev1Id, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = 0.0, credit = 30.0))
        val rev2Id = dao.insertJournalEntry(
            JournalEntryEntity(
                entryNo = 9103,
                date = "$year-09-10",
                description = "عكس مرحلة 2",
                sourceType = "REVERSAL",
                sourceId = rev1Id,
                reversalOfId = rev1Id,
                branchId = null,
                status = "posted"
            )
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = rev2Id, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = 30.0, credit = 0.0))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = rev2Id, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = 0.0, credit = 30.0))

        // REVERSAL chain rev1 (-30) + rev2 (+30) both resolve to Branch 2 (so Branch 1 sees none, Branch 2 stays 30!)
        val b2RevCheck = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-09-01", toDate = "$year-09-30", branchId = b2Id)
        )
        assertEquals("30.00", b2RevCheck.outputTaxGlBalanceDecimal)
        assertTrue(b2RevCheck.isFullyReconciled)

        // Header-vs-Doc Branch Conflict: switch origJe header branchId to 1 while doc is branch 2 -> ERROR unfiltered & filtered!
        dao.updateJournalEntry(origJe.copy(branchId = 1))
        val conflictUnfiltered = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-09-01", toDate = "$year-09-30")
        )
        assertFalse(conflictUnfiltered.isFullyReconciled)
        assertTrue(conflictUnfiltered.discrepancies.any { it.severity == "ERROR" && it.sourceType == "SALES_INVOICE" })

        // Independent Leg 4 (orphan posted JE referencing missing INVOICE_SALES -> glLedgerBalance != reportTaxTotal)
        dao.updateJournalEntry(origJe.copy(branchId = b2Id))
        val orphanJeId = dao.insertJournalEntry(
            JournalEntryEntity(
                entryNo = 9104,
                date = "$year-09-15",
                description = "قيد ضريبي يتيم بلا فاتورة",
                sourceType = "INVOICE_SALES",
                sourceId = 999999,
                branchId = 1,
                status = "posted"
            )
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = orphanJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = 15.0, credit = 0.0))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = orphanJeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = 0.0, credit = 15.0))
        val leg4Fail = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-09-01", toDate = "$year-09-30", branchId = 1)
        )
        assertFalse(leg4Fail.isFullyReconciled)
        assertEquals("15.00", leg4Fail.outputTaxGlBalanceDecimal)
        assertEquals("0.00", leg4Fail.outputTaxReportTotalDecimal)
        val out6101 = leg4Fail.accountChecks.first { it.accountCode == "6101" }
        assertEquals("15.00", out6101.glVsReportDiffDecimal)
    }

    @Test
    fun phase1_localParityContractGoldenScenarioViaHttp() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()
        val voucherEngine = AccountingVoucherExpenseEngine(engine)

        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val srv = LocalAccountingApiServer(dbProvider = { db }, jwtSecretProvider = { secret })
        assertTrue(srv.startAndAwait())
        try {
            val taxParent = dao.getAccounts().first { it.code == "6000" }
            val vat5OutId = dao.insertAccount(
                AccountEntity(code = "6103", name = "ضريبة 5% مخرجات", type = "LIABILITY", normalBalance = "CREDIT", parentId = taxParent.id, isLeaf = true, isActive = true)
            ).toInt()
            val vat5InId = dao.insertAccount(
                AccountEntity(code = "6104", name = "ضريبة 5% مدخلات", type = "ASSET", normalBalance = "DEBIT", parentId = taxParent.id, isLeaf = true, isActive = true)
            ).toInt()
            val vat5 = taxEngine.saveTaxConfig(
                TaxConfigSaveRequest(code = "VAT5", name = "ضريبة 5%", rate = 0.05, taxType = "VAT", calculationMode = "EXCLUSIVE", salesAccountId = vat5OutId, purchaseAccountId = vat5InId),
                actorName = "admin"
            )
            val vat15 = taxEngine.getTaxConfigs().first { it.code == "VAT15" }
            val cust = dao.getCustomers().first()
            val sup = dao.getSuppliers().first()
            val prod = engine.getProductsDto().first()
            val expAcc = dao.getAccounts().first { it.isLeaf && it.type == "EXPENSE" }
            val cashAcc = dao.getAccounts().first { it.systemKey == "CASH" }

            // Golden Inputs:
            // Feb 2026: Purchase 2000 @ 5% => 100.00 input (6104); Sale 1000 @ 15% => 150.00 output (6101)
            engine.postPurchaseInvoice(
                engine.savePurchaseInvoice(
                    PurchaseInvoiceDto(
                        date = "2026-02-05", supplierId = sup.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = vat5.id,
                        items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 20.0, price = 100.0, taxConfigId = vat5.id))
                    )
                ).id
            )
            engine.postSalesInvoice(
                engine.saveSalesInvoice(
                    SalesInvoiceDto(
                        date = "2026-02-10", customerId = cust.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = vat15.id,
                        items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 10.0, price = 100.0, taxConfigId = vat15.id))
                    )
                ).id
            )
            // June 2026: Purchase 400 @ 5% => 20.00, Sale 600 @ 15% => 90.00, Expense 200 @ 5% => 10.00
            engine.postPurchaseInvoice(
                engine.savePurchaseInvoice(
                    PurchaseInvoiceDto(
                        date = "2026-06-05", supplierId = sup.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = vat5.id,
                        items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 4.0, price = 100.0, taxConfigId = vat5.id))
                    )
                ).id
            )
            engine.postSalesInvoice(
                engine.saveSalesInvoice(
                    SalesInvoiceDto(
                        date = "2026-06-10", customerId = cust.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = vat15.id,
                        items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 6.0, price = 100.0, taxConfigId = vat15.id))
                    )
                ).id
            )
            voucherEngine.postExpense(
                voucherEngine.saveExpense(
                    ExpenseDto(date = "2026-06-15", expenseAccountId = expAcc.id, paymentMode = "PAID", cashAccountId = cashAcc.id, branchId = 1, amount = 200.0, taxConfigId = vat5.id),
                    actor = "admin"
                ).id,
                actor = "admin"
            )

            // Login & call HTTP endpoints
            val loginConn = (URL("${srv.baseUrl}auth/login").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write("""{"username":"admin","password":"admin123"}""".toByteArray()) }
            }
            assertEquals(200, loginConn.responseCode)
            val token = JSONObject(loginConn.inputStream.bufferedReader().readText()).getString("token")
            loginConn.disconnect()

            fun getJson(pathAndQuery: String): String {
                val c = (URL("${srv.baseUrl}$pathAndQuery").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Authorization", "Bearer $token")
                }
                assertEquals(200, c.responseCode)
                return c.inputStream.bufferedReader().readText().also { c.disconnect() }
            }

            val taxJson = JSONObject(getJson("reports/tax?fromDate=2026-06-01&toDate=2026-06-30&branchId=1"))
            assertEquals("90.00", taxJson.getString("netOutputTaxDecimal"))
            assertEquals("30.00", taxJson.getString("netRecoverableInputTaxDecimal"))
            assertEquals("60.00", taxJson.getString("netTaxPayableDecimal"))

            val reconJson = JSONObject(getJson("reports/tax-reconciliation?fromDate=2026-06-01&toDate=2026-06-30&branchId=1"))
            assertTrue(reconJson.getBoolean("isFullyReconciled"))
            assertEquals("90.00", reconJson.getString("outputTaxGlBalanceDecimal"))
            assertEquals("30.00", reconJson.getString("inputTaxGlBalanceDecimal"))
            assertEquals("60.00", reconJson.getString("netGlPayableDecimal"))
            assertEquals("50.00", reconJson.getString("glOpeningNetPayableDecimal")) // 150 - 100
            assertEquals("110.00", reconJson.getString("glClosingNetPayableDecimal")) // 50 + 60

            val tbJson = JSONObject(getJson("reports/trial-balance?fromDate=2026-06-01&toDate=2026-06-30&branchId=1"))
            assertTrue(tbJson.getBoolean("isBalanced"))
            assertEquals("0.00", tbJson.getString("differenceDecimal"))

            val glJson = JSONObject(getJson("reports/general-ledger?accountId=$vat5InId&fromDate=2026-06-01&toDate=2026-06-30&branchId=1"))
            assertEquals("100.00", glJson.getString("openingBalanceDecimal"))
            assertEquals("30.00", glJson.getString("totalDebitDecimal"))
            assertEquals("130.00", glJson.getString("closingBalanceDecimal"))

            val accLedgerJson = JSONObject(getJson("accounts/$vat5InId/ledger?fromDate=2026-06-01&toDate=2026-06-30&branchId=1"))
            assertEquals("100.00", accLedgerJson.getString("openingBalanceDecimal"))
            assertEquals("130.00", accLedgerJson.getString("closingBalanceDecimal"))

            val accountsArr = org.json.JSONArray(getJson("accounts?branchId=1"))
            val vat5InTree = (0 until accountsArr.length()).map { accountsArr.getJSONObject(it) }.first { it.getString("code") == "6104" }
            assertEquals("130.00", vat5InTree.getString("balanceDecimal"))
        } finally {
            srv.stopAndAwait()
        }
    }
}
