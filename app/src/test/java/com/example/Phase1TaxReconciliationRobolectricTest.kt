package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.network.*
import com.example.data.server.*
import com.example.security.EncryptedSessionStore
import com.example.util.ExportManager
import com.example.util.LineTaxInput
import com.example.util.MoneyMath
import com.example.util.TaxMath
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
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
        dao.updateSalesInvoice(rawInv.copy(taxAmount = rawInv.taxAmount + BigDecimal("25.0")))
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
                exchangeRate = BigDecimal("0.004")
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
                    debit = BigDecimal("0.004"),
                    credit = BigDecimal.ZERO,
                    currencyId = 1,
                    exchangeRate = BigDecimal("0.004"),
                    foreignDebit = BigDecimal.ONE,
                    foreignCredit = BigDecimal.ZERO
                )
            )
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = fxJeId,
                    accountId = revAcc.id,
                    accountCode = revAcc.code,
                    accountName = revAcc.name,
                    debit = BigDecimal.ZERO,
                    credit = BigDecimal("0.004"),
                    currencyId = 1,
                    exchangeRate = BigDecimal("0.004"),
                    foreignDebit = BigDecimal.ZERO,
                    foreignCredit = BigDecimal.ONE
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
        dao.insertJournalLine(JournalLineEntity(journalEntryId = halfUpJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("0.005"), credit = BigDecimal.ZERO))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = halfUpJeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = BigDecimal.ZERO, credit = BigDecimal("0.005")))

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

        // Manual JE in JULY with branchId = null -> MUST NOT silently default to branch 1 and MUST emit non-silent filtered diagnostics!
        val unresJeId = dao.insertJournalEntry(
            JournalEntryEntity(
                entryNo = 9101,
                date = "$year-07-05",
                description = "قيد ضريبي بدون فرع",
                sourceType = "MANUAL",
                sourceId = 0,
                status = "posted",
                branchId = null
            )
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = unresJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("20.0"), credit = BigDecimal.ZERO))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = unresJeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = BigDecimal.ZERO, credit = BigDecimal("20.0")))

        // Unfiltered flags UNRESOLVABLE_BRANCH WARNING; filtered branchId = 1 excludes its 20.00 from Branch 1 totals AND emits safe aggregate ERROR!
        val unfilteredJul = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-07-01", toDate = "$year-07-31")
        )
        assertTrue(unfilteredJul.hasBranchResolutionIssues)
        assertEquals(1, unfilteredJul.unresolvableBranchCount)
        assertEquals("20.00", unfilteredJul.unresolvableTaxTotalDecimal)
        assertTrue(unfilteredJul.discrepancies.any { it.sourceType == BranchIssueCode.UNRESOLVABLE_BRANCH && it.severity == "WARNING" })

        val b1Jul = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-07-01", toDate = "$year-07-31", branchId = 1)
        )
        assertEquals("0.00", b1Jul.outputTaxGlBalanceDecimal)
        assertTrue(b1Jul.hasBranchResolutionIssues)
        assertEquals(1, b1Jul.unresolvableBranchCount)
        assertEquals("20.00", b1Jul.unresolvableTaxTotalDecimal)
        assertFalse(b1Jul.isFullyReconciled)
        assertTrue(
            "Filtered mode must emit safe aggregate ERROR UNRESOLVABLE_BRANCH without leaking sourceId/documentNo",
            b1Jul.discrepancies.any {
                it.sourceType == BranchIssueCode.UNRESOLVABLE_BRANCH &&
                    it.severity == "ERROR" &&
                    it.sourceId == 0 &&
                    it.documentNo == null
            }
        )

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
        dao.insertJournalLine(JournalLineEntity(journalEntryId = rev1Id, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = BigDecimal("30.0"), credit = BigDecimal.ZERO))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = rev1Id, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal.ZERO, credit = BigDecimal("30.0")))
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
        dao.insertJournalLine(JournalLineEntity(journalEntryId = rev2Id, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("30.0"), credit = BigDecimal.ZERO))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = rev2Id, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = BigDecimal.ZERO, credit = BigDecimal("30.0")))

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
        assertTrue(conflictUnfiltered.hasBranchResolutionIssues)
        assertTrue(conflictUnfiltered.branchConflictCount >= 1)
        assertTrue(conflictUnfiltered.discrepancies.any { it.severity == "ERROR" && (it.sourceType == BranchIssueCode.BRANCH_CONFLICT || it.sourceType == "SALES_INVOICE") })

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
        dao.insertJournalLine(JournalLineEntity(journalEntryId = orphanJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("15.0"), credit = BigDecimal.ZERO))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = orphanJeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = BigDecimal.ZERO, credit = BigDecimal("15.0")))
        val leg4Fail = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "$year-09-01", toDate = "$year-09-30", branchId = 1)
        )
        assertFalse(leg4Fail.isFullyReconciled)
        assertEquals("15.00", leg4Fail.outputTaxGlBalanceDecimal)
        assertEquals("0.00", leg4Fail.outputTaxReportTotalDecimal)
        val out6101 = leg4Fail.accountChecks.first { it.accountCode == "6101" }
        assertEquals("15.00", out6101.glVsReportDiffDecimal)
    }

    private fun loadSharedParityFixtures(): JSONObject {
        val f = listOf(
            File("../fixtures/phase1_parity_fixtures.json"),
            File("fixtures/phase1_parity_fixtures.json"),
            File("/app/applet/fixtures/phase1_parity_fixtures.json")
        ).firstOrNull { it.exists() }
            ?: error("Shared parity fixture /fixtures/phase1_parity_fixtures.json not found from ${System.getProperty("user.dir")}")
        return JSONObject(f.readText())
    }

    @Test
    fun phase1_localParityContractGoldenScenarioViaHttp(): Unit = runBlocking {
        val fixtures = loadSharedParityFixtures()
        val gp = fixtures.getJSONObject("goldenPeriod")
        val np = gp.getJSONObject("nonPrefixAccounts")
        val exp = gp.getJSONObject("expected")
        val fromDate = gp.getString("fromDate")
        val toDate = gp.getString("toDate")
        val branchId = gp.getInt("branchId")

        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()
        val voucherEngine = AccountingVoucherExpenseEngine(engine)
        val phase2 = AccountingPhase2Engine(engine)

        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val srv = LocalAccountingApiServer(dbProvider = { db }, jwtSecretProvider = { secret })
        assertTrue(srv.startAndAwait())
        try {
            val taxParent = dao.getAccounts().first { it.code == "6000" }
            val expParent = dao.getAccounts().firstOrNull { it.code == "5000" }

            // Non-61* custom tax accounts driven by systemTag & TaxConfig + decoy account containing "ضريبة"
            val taggedOutCfg = np.getJSONObject("taggedOutput")
            val taggedInCfg = np.getJSONObject("taggedInput")
            val cfgOutCfg = np.getJSONObject("configOutput")
            val cfgInCfg = np.getJSONObject("configInput")
            val decoyCfg = np.getJSONObject("unrelatedDecoyWithTaxWordInName")

            val taggedOutId = dao.insertAccount(
                AccountEntity(
                    code = taggedOutCfg.getString("code"),
                    name = taggedOutCfg.getString("name"),
                    type = taggedOutCfg.getString("type"),
                    normalBalance = taggedOutCfg.getString("normalBalance"),
                    parentId = taxParent.id,
                    isLeaf = true,
                    isActive = true,
                    systemTag = taggedOutCfg.getString("systemTag")
                )
            ).toInt()
            val taggedInId = dao.insertAccount(
                AccountEntity(
                    code = taggedInCfg.getString("code"),
                    name = taggedInCfg.getString("name"),
                    type = taggedInCfg.getString("type"),
                    normalBalance = taggedInCfg.getString("normalBalance"),
                    parentId = taxParent.id,
                    isLeaf = true,
                    isActive = true,
                    systemTag = taggedInCfg.getString("systemTag")
                )
            ).toInt()
            val vat5OutId = dao.insertAccount(
                AccountEntity(
                    code = cfgOutCfg.getString("code"),
                    name = cfgOutCfg.getString("name"),
                    type = cfgOutCfg.getString("type"),
                    normalBalance = cfgOutCfg.getString("normalBalance"),
                    parentId = taxParent.id,
                    isLeaf = true,
                    isActive = true
                )
            ).toInt()
            val vat5InId = dao.insertAccount(
                AccountEntity(
                    code = cfgInCfg.getString("code"),
                    name = cfgInCfg.getString("name"),
                    type = cfgInCfg.getString("type"),
                    normalBalance = cfgInCfg.getString("normalBalance"),
                    parentId = taxParent.id,
                    isLeaf = true,
                    isActive = true
                )
            ).toInt()
            val decoyAccId = dao.insertAccount(
                AccountEntity(
                    code = decoyCfg.getString("code"),
                    name = decoyCfg.getString("name"),
                    type = decoyCfg.getString("type"),
                    normalBalance = decoyCfg.getString("normalBalance"),
                    parentId = expParent?.id,
                    isLeaf = true,
                    isActive = true
                )
            ).toInt()

            val custom15 = taxEngine.saveTaxConfig(
                TaxConfigSaveRequest(
                    code = "CUST15",
                    name = "ضريبة 15% مخصصة",
                    rate = 0.15,
                    taxType = "VAT",
                    calculationMode = "EXCLUSIVE",
                    isDefault = false,
                    salesAccountId = taggedOutId,
                    purchaseAccountId = taggedInId
                ),
                actorName = "admin"
            )
            val vat5 = taxEngine.saveTaxConfig(
                TaxConfigSaveRequest(
                    code = "VAT5",
                    name = "ضريبة 5%",
                    rate = 0.05,
                    taxType = "VAT",
                    calculationMode = "EXCLUSIVE",
                    salesAccountId = vat5OutId,
                    purchaseAccountId = vat5InId
                ),
                actorName = "admin"
            )

            val cust = dao.getCustomers().first()
            val sup = dao.getSuppliers().first()
            val prod = engine.getProductsDto().first()
            val expAcc = dao.getAccounts().first { it.isLeaf && it.type == "EXPENSE" && it.id != decoyAccId }
            val cashAcc = dao.getAccounts().first { it.systemKey == "CASH" }

            // Golden Inputs:
            // Feb 2026: Purchase 2000 @ 5% => 100.00 input (1492); Sale 1000 @ 15% => 150.00 output (2391)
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
                        date = "2026-02-10", customerId = cust.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = custom15.id,
                        items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 10.0, price = 100.0, taxConfigId = custom15.id))
                    )
                ).id
            )
            // June 2026: Purchase 400 @ 5% => 20.00, Sale 600 @ 15% => 90.00, Expense 200 @ 5% => 10.00, Sales Return 100 @ 15% => 15.00
            engine.postPurchaseInvoice(
                engine.savePurchaseInvoice(
                    PurchaseInvoiceDto(
                        date = "2026-06-05", supplierId = sup.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = vat5.id,
                        items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 4.0, price = 100.0, taxConfigId = vat5.id))
                    )
                ).id
            )
            val juneSale = engine.postSalesInvoice(
                engine.saveSalesInvoice(
                    SalesInvoiceDto(
                        date = "2026-06-10", customerId = cust.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = custom15.id,
                        items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 6.0, price = 100.0, taxConfigId = custom15.id))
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
            val savedRet = engine.saveSalesReturn(
                SalesReturnDto(
                    date = "2026-06-20", saleId = juneSale.id, customerId = cust.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = custom15.id,
                    items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 1.0, price = 100.0, taxConfigId = custom15.id))
                )
            )
            val postedRet = engine.postSalesReturn(savedRet.id)
            // Verify parent invoice branch fallback when SalesReturn.branchId and warehouseId are nulled out
            dao.updateSalesReturn(dao.getSalesReturnById(postedRet.id)!!.copy(branchId = null, warehouseId = 0))
            val retJe = dao.getJournalEntries().first { it.sourceType == "SALES_RETURN" && it.sourceId == postedRet.id }
            dao.updateJournalEntry(retJe.copy(branchId = null))
            val retJeLines = dao.getJournalLinesByEntry(retJe.id)
            dao.deleteJournalLinesByEntry(retJe.id)
            dao.insertAllJournalLines(retJeLines.map { it.copy(branchId = null) })

            // Decoy expense on 5299 containing word "ضريبة" -> MUST NOT be picked up as a tax account!
            val decoyJe = phase2.saveManualJournalEntry(
                JournalEntrySaveRequest(
                    date = "2026-06-22",
                    description = "رسوم بلدية",
                    branchId = 1,
                    lines = listOf(
                        JournalLineDto(accountId = decoyAccId, debit = 50.0, credit = 0.0),
                        JournalLineDto(accountId = cashAcc.id, debit = 0.0, credit = 50.0)
                    )
                ),
                actor = "admin"
            )
            phase2.postJournalEntry(decoyJe.id, "admin")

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

            fun getWithStatus(pathAndQuery: String): Pair<Int, String> {
                val c = (URL("${srv.baseUrl}$pathAndQuery").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Authorization", "Bearer $token")
                }
                val code = c.responseCode
                val body = (if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream))
                    .bufferedReader().readText()
                c.disconnect()
                return code to body
            }

            fun getJson(pathAndQuery: String): String {
                val (code, body) = getWithStatus(pathAndQuery)
                assertEquals("Expected 200 for $pathAndQuery but got $code: $body", 200, code)
                return body
            }

            val qs = "fromDate=$fromDate&toDate=$toDate&branchId=$branchId"

            val expTax = exp.getJSONObject("taxReport")
            val taxJson = JSONObject(getJson("reports/tax?$qs"))
            assertEquals(expTax.getString("netOutputTaxDecimal"), taxJson.getString("netOutputTaxDecimal"))
            assertEquals(expTax.getString("netRecoverableInputTaxDecimal"), taxJson.getString("netRecoverableInputTaxDecimal"))
            assertEquals(expTax.getString("netTaxPayableDecimal"), taxJson.getString("netTaxPayableDecimal"))
            val byAccArr = taxJson.getJSONArray("byAccount")
            val excludedCodes = expTax.getJSONArray("excludedAccountCodes")
            for (i in 0 until excludedCodes.length()) {
                val code = excludedCodes.getString(i)
                assertFalse((0 until byAccArr.length()).any { byAccArr.getJSONObject(it).getString("accountCode") == code })
            }

            val expRecon = exp.getJSONObject("taxReconciliation")
            val reconJson = JSONObject(getJson("reports/tax-reconciliation?$qs"))
            assertEquals(expRecon.getBoolean("isFullyReconciled"), reconJson.getBoolean("isFullyReconciled"))
            assertEquals(expRecon.getString("outputTaxGlBalanceDecimal"), reconJson.getString("outputTaxGlBalanceDecimal"))
            assertEquals(expRecon.getString("inputTaxGlBalanceDecimal"), reconJson.getString("inputTaxGlBalanceDecimal"))
            assertEquals(expRecon.getString("netGlPayableDecimal"), reconJson.getString("netGlPayableDecimal"))
            assertEquals(expRecon.getString("glOpeningNetPayableDecimal"), reconJson.getString("glOpeningNetPayableDecimal"))
            assertEquals(expRecon.getString("glClosingNetPayableDecimal"), reconJson.getString("glClosingNetPayableDecimal"))
            assertEquals(expRecon.getBoolean("hasBranchResolutionIssues"), reconJson.getBoolean("hasBranchResolutionIssues"))
            assertFalse(reconJson.getBoolean("glBalanceCheckSupported"))
            assertFalse(reconJson.getBoolean("glBalanceCheckApplied"))
            assertEquals("UNSUPPORTED_LOCAL_MODE", reconJson.getString("glBalanceCheckStatus"))
            assertFalse(reconJson.optString("glBalanceSkippedReason", "").isBlank())

            val expTb = exp.getJSONObject("trialBalance")
            val tbJson = JSONObject(getJson("reports/trial-balance?$qs"))
            assertEquals(expTb.getBoolean("isBalanced"), tbJson.getBoolean("isBalanced"))
            assertEquals(expTb.getString("differenceDecimal"), tbJson.getString("differenceDecimal"))

            val expVat5In = exp.getJSONObject("vat5InputLedger")
            val glJson = JSONObject(getJson("reports/general-ledger?accountId=$vat5InId&$qs"))
            assertEquals(expVat5In.getString("openingBalanceDecimal"), glJson.getString("openingBalanceDecimal"))
            assertEquals(expVat5In.getString("totalDebitDecimal"), glJson.getString("totalDebitDecimal"))
            assertEquals(expVat5In.getString("closingBalanceDecimal"), glJson.getString("closingBalanceDecimal"))

            val accLedgerJson = JSONObject(getJson("accounts/$vat5InId/ledger?$qs"))
            assertEquals(expVat5In.getString("openingBalanceDecimal"), accLedgerJson.getString("openingBalanceDecimal"))
            assertEquals(expVat5In.getString("closingBalanceDecimal"), accLedgerJson.getString("closingBalanceDecimal"))

            val accountsArr = JSONArray(getJson("accounts?branchId=$branchId"))
            val vat5InTree = (0 until accountsArr.length()).map { accountsArr.getJSONObject(it) }
                .first { it.getString("code") == cfgInCfg.getString("code") }
            assertEquals(expVat5In.getString("closingBalanceDecimal"), vat5InTree.getString("balanceDecimal"))

            // Aging, Cash-Bank, Financial & Dashboard Summary branchId + *Decimal parity
            val expAging = exp.getJSONObject("agingReport")
            val agingJson = JSONObject(getJson("reports/aging?branchId=$branchId"))
            assertEquals(expAging.getInt("branchId"), agingJson.getInt("branchId"))
            assertEquals(expAging.getString("grandTotalDecimal"), agingJson.getString("grandTotalDecimal"))

            val cashBankJson = JSONObject(getJson("reports/cash-bank?branchId=$branchId"))
            assertEquals(exp.getJSONObject("cashBankSummary").getInt("branchId"), cashBankJson.getInt("branchId"))
            assertTrue(cashBankJson.has("totalNetBalanceDecimal"))

            val finJson = JSONObject(getJson("reports/financial?branchId=$branchId"))
            assertTrue(finJson.has("totalRevenueDecimal"))
            assertTrue(finJson.has("totalAssetsDecimal"))

            val dashJson = JSONObject(getJson("dashboard/summary?branchId=$branchId&fromDate=$fromDate&toDate=$toDate"))
            assertTrue(dashJson.has("totalSalesDecimal"))

            // Strict REST branchId HTTP 400 validation & empty-to-null parity across all endpoints
            val strictValidation = fixtures.getJSONObject("strictBranchValidation")
            val invalidIds = strictValidation.getJSONArray("invalidBranchIds")
            val dupQuery = strictValidation.getString("duplicateBranchQuery")
            val emptyQuery = strictValidation.getString("emptyBranchQuery")
            val strictEndpoints = listOf(
                "accounts",
                "accounts/$vat5InId/ledger",
                "reports/tax-reconciliation",
                "reports/tax",
                "reports/trial-balance",
                "reports/aging",
                "reports/cash-bank",
                "reports/financial",
                "dashboard/summary"
            )
            for (ep in strictEndpoints) {
                val (emptyCode, emptyBody) = getWithStatus("$ep?$emptyQuery")
                assertEquals("$ep?$emptyQuery must return HTTP 200: $emptyBody", 200, emptyCode)

                val (dupCode, _) = getWithStatus("$ep?$dupQuery")
                assertEquals("$ep duplicate branchId must return HTTP 400", 400, dupCode)

                for (i in 0 until invalidIds.length()) {
                    val bad = invalidIds.getString(i)
                    val enc = URLEncoder.encode(bad, "UTF-8").replace("+", "%20")
                    val (badCode, _) = getWithStatus("$ep?branchId=$enc")
                    assertEquals("$ep?branchId='$bad' must return HTTP 400", 400, badCode)
                }
            }
        } finally {
            srv.stopAndAwait()
        }
    }

    @Test
    fun phase1_all10ReversalChainCasesStructuralDiscoveryAndLineLevelBranchSplit(): Unit = runBlocking {
        val fixtures = loadSharedParityFixtures()
        val expectedChains = fixtures.getJSONArray("reversalChainCases")

        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val reporting = ReportingEngine(engine)

        // 1. Verify all 10 Reversal Chain cases via BranchResolver
        val resolver = BranchResolver(
            warehouses = mapOf(1 to WarehouseEntity(id = 1, no = 1, code = "W1", name = "م1", branchId = 1), 2 to WarehouseEntity(id = 2, no = 2, code = "W2", name = "م2", branchId = 2)),
            salesBranches = mapOf(500 to 2),
            purchaseBranches = emptyMap(),
            salesReturnBranches = emptyMap(),
            purchaseReturnBranches = emptyMap(),
            receiptBranches = emptyMap(),
            paymentBranches = emptyMap(),
            expenseBranches = emptyMap(),
            adjustmentBranches = emptyMap(),
            transferBranches = emptyMap(),
            journalEntries = listOf(
                JournalEntryEntity(id = 1000, entryNo = 1000, date = "2026-01-01", description = "NONE", sourceType = "INVOICE_SALES", sourceId = 500, branchId = 2, reversalOfId = null, status = "posted"),
                JournalEntryEntity(id = 1001, entryNo = 1001, date = "2026-01-02", description = "LEVEL_1", sourceType = "REVERSAL", sourceId = 1000, branchId = null, reversalOfId = 1000, status = "posted"),
                JournalEntryEntity(id = 1002, entryNo = 1002, date = "2026-01-03", description = "LEVEL_2", sourceType = "REVERSAL", sourceId = 1001, branchId = null, reversalOfId = 1001, status = "posted"),
                JournalEntryEntity(id = 1003, entryNo = 1003, date = "2026-01-04", description = "L3", sourceType = "REVERSAL", sourceId = 1002, branchId = null, reversalOfId = 1002, status = "posted"),
                JournalEntryEntity(id = 1004, entryNo = 1004, date = "2026-01-05", description = "L4", sourceType = "REVERSAL", sourceId = 1003, branchId = null, reversalOfId = 1003, status = "posted"),
                JournalEntryEntity(id = 1005, entryNo = 1005, date = "2026-01-06", description = "DEPTH_5", sourceType = "REVERSAL", sourceId = 1004, branchId = null, reversalOfId = 1004, status = "posted"),
                JournalEntryEntity(id = 1006, entryNo = 1006, date = "2026-01-07", description = "DEPTH_EXCEEDED", sourceType = "REVERSAL", sourceId = 1005, branchId = null, reversalOfId = 1005, status = "posted"),
                JournalEntryEntity(id = 1007, entryNo = 1007, date = "2026-01-08", description = "DIRECT_CYCLE", sourceType = "REVERSAL", sourceId = 1007, branchId = null, reversalOfId = 1007, status = "posted"),
                JournalEntryEntity(id = 1008, entryNo = 1008, date = "2026-01-09", description = "INDIRECT_CYCLE", sourceType = "REVERSAL", sourceId = 1009, branchId = null, reversalOfId = 1009, status = "posted"),
                JournalEntryEntity(id = 1009, entryNo = 1009, date = "2026-01-09", description = "INDIRECT_CYCLE_2", sourceType = "REVERSAL", sourceId = 1008, branchId = null, reversalOfId = 1008, status = "posted"),
                JournalEntryEntity(id = 1010, entryNo = 1010, date = "2026-01-10", description = "DANGLING_TARGET", sourceType = "REVERSAL", sourceId = 999999, branchId = null, reversalOfId = 999999, status = "posted"),
                JournalEntryEntity(id = 1011, entryNo = 1011, date = "2026-01-11", description = "BRANCH_CONFLICT", sourceType = "REVERSAL", sourceId = 1000, branchId = 1, reversalOfId = 1000, status = "posted"),
                JournalEntryEntity(id = 1012, entryNo = 1012, date = "2026-01-12", description = "DRAFT_ROOT", sourceType = "MANUAL", sourceId = 0, branchId = 2, reversalOfId = null, status = "draft"),
                JournalEntryEntity(id = 1013, entryNo = 1013, date = "2026-01-12", description = "DRAFT_IN_CHAIN", sourceType = "REVERSAL", sourceId = 1012, branchId = null, reversalOfId = 1012, status = "posted")
            )
        )
        val jeIdByCase = mapOf(
            "NONE" to 1000,
            "LEVEL_1" to 1001,
            "LEVEL_2" to 1002,
            "DEPTH_5" to 1005,
            "DEPTH_EXCEEDED" to 1006,
            "DIRECT_CYCLE" to 1007,
            "INDIRECT_CYCLE" to 1008,
            "DANGLING_TARGET" to 1010,
            "BRANCH_CONFLICT" to 1011,
            "DRAFT_IN_CHAIN" to 1013
        )
        for (i in 0 until expectedChains.length()) {
            val item = expectedChains.getJSONObject(i)
            val name = item.getString("name")
            val jeId = jeIdByCase.getValue(name)
            val jeEntity = resolver.resolveJournalEntries(listOf(JournalEntryEntity(id = jeId, entryNo = jeId, date = "2026-01-01", description = name, sourceType = if (name == "NONE") "INVOICE_SALES" else "REVERSAL", sourceId = if (name == "NONE") 500 else jeId, branchId = if (name == "NONE") 2 else if (name == "BRANCH_CONFLICT") 1 else null, reversalOfId = when (name) { "NONE" -> null; "LEVEL_1" -> 1000; "LEVEL_2" -> 1001; "DEPTH_5" -> 1004; "DEPTH_EXCEEDED" -> 1005; "DIRECT_CYCLE" -> 1007; "INDIRECT_CYCLE" -> 1009; "DANGLING_TARGET" -> 999999; "BRANCH_CONFLICT" -> 1000; else -> 1012 }, status = "posted")))[jeId]!!
            val expBranch = if (item.isNull("expectedBranchId")) null else item.getInt("expectedBranchId")
            val expIssue = if (item.isNull("expectedIssueCode")) null else item.getString("expectedIssueCode")
            assertEquals("Case $name effectiveBranchId", expBranch, jeEntity.effectiveBranchId)
            assertEquals("Case $name issueCode", expIssue, jeEntity.issueCode)
        }

        // 2. Explicit unlinked tax account 2888 (systemTag = TAX_OUTPUT) + line-level branch split on a single JE,
        //    PLUS negative test ensuring an unrelated LIABILITY account (2999) matching a tax amount is NEVER discovered!
        val unlinkedTaggedTaxAccId = dao.insertAccount(
            AccountEntity(code = "2888", name = "ضريبة غير مربوطة موسومة", type = "LIABILITY", normalBalance = "CREDIT", parentId = null, isLeaf = true, isActive = true, systemTag = "TAX_OUTPUT")
        ).toInt()
        val unrelatedLiabilityAccId = dao.insertAccount(
            AccountEntity(code = "2999", name = "ذمم تنظيمية أخرى", type = "LIABILITY", normalBalance = "CREDIT", parentId = null, isLeaf = true, isActive = true, systemTag = null)
        ).toInt()
        val cashAcc = dao.getAccounts().first { it.systemKey == "CASH" }
        val cust = dao.getCustomers().first()
        dao.insertBranch(BranchEntity(no = 2, name = "الفرع الثاني"))

        val saleId = dao.insertSalesInvoice(
            InvoiceSalesEntity(
                no = 8801, date = "2026-03-05", customerId = cust.id, warehouseId = 1, branchId = 1,
                totalAmount = BigDecimal("200.0"), taxableAmount = BigDecimal("200.0"), taxAmount = BigDecimal("10.0"), netAmount = BigDecimal("210.0"), baseNetAmount = BigDecimal("210.0"),
                status = "posted", taxCode = "LEGACY", taxRate = BigDecimal("0.05"), taxType = "VAT"
            )
        ).toInt()
        val jeStructId = dao.insertJournalEntry(
            JournalEntryEntity(entryNo = 8801, date = "2026-03-05", description = "فاتورة ضريبية على حساب موسوم غير مربوط 2888", sourceType = "INVOICE_SALES", sourceId = saleId, branchId = 1, status = "posted")
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeStructId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("210.0"), credit = BigDecimal.ZERO, branchId = 1))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = jeStructId, accountId = unlinkedTaggedTaxAccId, accountCode = "2888", accountName = "ضريبة غير مربوطة موسومة", debit = BigDecimal.ZERO, credit = BigDecimal("10.0"), branchId = 1))

        // Negative heuristic check: posted invoice with taxAmount = 10.00 AND a journal line on unrelated LIABILITY 2999 for 10.00
        val decoySaleId = dao.insertSalesInvoice(
            InvoiceSalesEntity(
                no = 8809, date = "2026-03-06", customerId = cust.id, warehouseId = 1, branchId = 1,
                totalAmount = BigDecimal("200.0"), taxableAmount = BigDecimal("200.0"), taxAmount = BigDecimal("10.0"), netAmount = BigDecimal("210.0"), baseNetAmount = BigDecimal("210.0"),
                status = "posted", taxCode = "VAT5", taxRate = BigDecimal("0.05"), taxType = "VAT"
            )
        ).toInt()
        val decoyJeId = dao.insertJournalEntry(
            JournalEntryEntity(entryNo = 8809, date = "2026-03-06", description = "قيد مصاحب بذات مبلغ الضريبة على حساب غير ضريبي", sourceType = "INVOICE_SALES", sourceId = decoySaleId, branchId = 1, status = "posted")
        ).toInt()
        dao.insertJournalLine(JournalLineEntity(journalEntryId = decoyJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("10.0"), credit = BigDecimal.ZERO, branchId = 1))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = decoyJeId, accountId = unrelatedLiabilityAccId, accountCode = "2999", accountName = "ذمم تنظيمية أخرى", debit = BigDecimal.ZERO, credit = BigDecimal("10.0"), branchId = 1))

        // Line-level split across Branch 1 (10.00) and Branch 2 (20.00) on one MANUAL JE with header branchId = null
        val splitJeId = dao.insertJournalEntry(
            JournalEntryEntity(entryNo = 8802, date = "2026-03-10", description = "توزيع فروع بالأسطر", sourceType = "MANUAL", sourceId = 0, branchId = null, status = "posted")
        ).toInt()
        val taxOutAcc = dao.getAccounts().first { it.code == "6101" }
        dao.insertJournalLine(JournalLineEntity(journalEntryId = splitJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("10.0"), credit = BigDecimal.ZERO, branchId = 1))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = splitJeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = BigDecimal.ZERO, credit = BigDecimal("10.0"), branchId = 1))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = splitJeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name, debit = BigDecimal("20.0"), credit = BigDecimal.ZERO, branchId = 2))
        dao.insertJournalLine(JournalLineEntity(journalEntryId = splitJeId, accountId = taxOutAcc.id, accountCode = taxOutAcc.code, accountName = taxOutAcc.name, debit = BigDecimal.ZERO, credit = BigDecimal("20.0"), branchId = 2))

        val reconB1 = reporting.getTaxReconciliationReport(ReportFilterRequest(fromDate = "2026-03-01", toDate = "2026-03-31", branchId = 1))
        assertTrue("Tagged unlinked account 2888 must be discovered", reconB1.accountChecks.any { it.accountCode == "2888" })
        assertTrue("Tagged unlinked account 2888 must emit TAX_ACCOUNT_UNLINKED warning", reconB1.discrepancies.any { it.sourceType == "TAX_ACCOUNT_UNLINKED" && it.severity == "WARNING" && it.sourceId == unlinkedTaggedTaxAccId })
        assertFalse("Unrelated LIABILITY account 2999 matching taxAmount MUST NEVER be classified as tax account", reconB1.accountChecks.any { it.accountCode == "2999" })
        assertEquals("20.00", reconB1.outputTaxGlBalanceDecimal) // 10 (2888) + 10 (line split B1 on 6101), NOT 2999!

        val reconB2 = reporting.getTaxReconciliationReport(ReportFilterRequest(fromDate = "2026-03-01", toDate = "2026-03-31", branchId = 2))
        assertEquals("20.00", reconB2.outputTaxGlBalanceDecimal) // 20 (line split B2 on 6101)
    }

    @Test
    fun phase1_roomMigration6To7PreservesDataAndAddsNewColumns() = runBlocking {
        val dbName = "migration_test_v6_v7.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create a real SQLite v6 schema database file (prior to MIGRATION_6_7) with legacy data
        val sqlite = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        sqlite.execSQL("CREATE TABLE accounts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, code TEXT NOT NULL, name TEXT NOT NULL)")
        sqlite.execSQL("CREATE TABLE journal_lines (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, journalEntryId INTEGER NOT NULL, accountId INTEGER NOT NULL, debit REAL NOT NULL, credit REAL NOT NULL)")
        sqlite.execSQL("CREATE TABLE sales_returns (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceNo INTEGER NOT NULL, saleId INTEGER NOT NULL)")
        sqlite.execSQL("CREATE TABLE purchase_returns (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, invoiceNo INTEGER NOT NULL, purchaseId INTEGER NOT NULL)")
        sqlite.execSQL("INSERT INTO accounts (id, code, name) VALUES (1, '1101', 'الصندوق')")
        sqlite.execSQL("INSERT INTO journal_lines (id, journalEntryId, accountId, debit, credit) VALUES (1, 10, 1, 100.0, 0.0)")
        sqlite.execSQL("INSERT INTO sales_returns (id, invoiceNo, saleId) VALUES (1, 501, 12)")
        sqlite.execSQL("INSERT INTO purchase_returns (id, invoiceNo, purchaseId) VALUES (1, 601, 22)")
        sqlite.close()

        val reopened = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {}
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val writable = reopened.writableDatabase
        AppDatabase.MIGRATION_6_7.migrate(writable)
        // Idempotent re-run must also succeed cleanly
        AppDatabase.MIGRATION_6_7.migrate(writable)

        fun tableCols(table: String): Set<String> {
            val cols = hashSetOf<String>()
            writable.query("PRAGMA table_info(`$table`)").use { c ->
                val idx = c.getColumnIndex("name")
                while (c.moveToNext()) cols.add(c.getString(idx))
            }
            return cols
        }

        assertTrue("branchId" in tableCols("journal_lines"))
        assertTrue("branchId" in tableCols("sales_returns"))
        assertTrue("branchId" in tableCols("purchase_returns"))
        assertTrue("systemTag" in tableCols("accounts"))

        writable.query("SELECT code FROM accounts WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("1101", c.getString(0))
        }
        reopened.close()
        context.deleteDatabase(dbName)
        Unit
    }

    @Test
    fun phase1_taxConfigDelete10TableReferenceGuardBlocksLinkedDeletion(): Unit = runBlocking {
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()

        val vat5 = taxEngine.saveTaxConfig(
            TaxConfigSaveRequest(code = "GUARD5", name = "حرس الحذف", rate = 0.05, taxType = "VAT", calculationMode = "EXCLUSIVE"),
            actorName = "admin"
        )
        val sup = dao.getSuppliers().first()
        dao.insertPurchaseReturn(
            PurchaseReturnEntity(
                invoiceNo = 777,
                date = "2026-06-01",
                purchaseId = 0,
                supplierId = sup.id,
                taxConfigId = vat5.id,
                taxRate = BigDecimal("0.05"),
                taxAmount = BigDecimal("5.0"),
                netAmount = BigDecimal("105.0"),
                status = "draft"
            )
        )
        var blocked = false
        try {
            taxEngine.deleteTaxConfig(vat5.id, "admin")
        } catch (ex: IllegalArgumentException) {
            blocked = true
        }
        assertTrue("deleteTaxConfig must block deletion when referenced by purchase_returns", blocked)
    }

    @Test
    fun phase1_parityContractAll15ScenariosKwdAndNoPhase2PaidAmountMutation(): Unit = runBlocking {
        val fixtures = loadSharedParityFixtures()
        val scenarios = fixtures.getJSONArray("scenarios")
        assertEquals(15, scenarios.length())

        // Scenario 03: KWD 3-decimal currency, 0.05555 fractional tax rate, 6-decimal FX rate exact parity
        val kwd = fixtures.getJSONObject("kwdPrecision")
        val lineRes = TaxMath.computeLineTax(
            LineTaxInput(
                quantity = kwd.getString("quantityDecimal").toDouble(),
                price = kwd.getString("priceDecimal").toDouble(),
                discount = kwd.getString("discountDecimal").toDouble(),
                taxRate = kwd.getString("taxRateDecimal").toDouble(),
                isInclusive = false,
                isExempt = false,
                quantityBd = BigDecimal(kwd.getString("quantityDecimal")),
                priceBd = BigDecimal(kwd.getString("priceDecimal")),
                discountBd = BigDecimal(kwd.getString("discountDecimal")),
                taxRateBd = BigDecimal(kwd.getString("taxRateDecimal"))
            ),
            decimals = kwd.getInt("decimalPlaces")
        )
        assertEquals(kwd.getString("expectedEffectiveRateDecimal"), lineRes.effectiveRateBd.stripTrailingZeros().toPlainString())
        assertEquals(kwd.getString("expectedTaxableAmountDecimal"), lineRes.taxableAmountBd.toPlainString())
        assertEquals(kwd.getString("expectedTaxAmountDecimal"), lineRes.taxAmountBd.toPlainString())
        assertEquals(kwd.getString("expectedNetAmountDecimal"), lineRes.netAmountBd.toPlainString())
        val baseNet = MoneyMath.toBase(lineRes.netAmountBd, BigDecimal(kwd.getString("exchangeRateDecimal")), 2)
        assertEquals(kwd.getString("expectedBaseNetAmountDecimal"), baseNet.toPlainString())

        // Scenario 13: Sales Return parent fallback + Phase 2 invariant (original invoice paidAmount MUST remain untouched!)
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()
        val reporting = ReportingEngine(engine)
        val vat15 = taxEngine.getTaxConfigs().first { it.code == "VAT15" }
        val cust = dao.getCustomers().first()
        val sup = dao.getSuppliers().first()
        val prod = engine.getProductsDto().first()

        // Ensure stock
        engine.postPurchaseInvoice(
            engine.savePurchaseInvoice(
                PurchaseInvoiceDto(
                    date = "2026-06-02", supplierId = sup.id, warehouseId = 1, branchId = 1, paymentType = "cash", taxConfigId = vat15.id,
                    items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 10.0, price = 50.0, taxConfigId = vat15.id))
                )
            ).id
        )
        val creditSale = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = "2026-06-04", customerId = cust.id, warehouseId = 1, branchId = 1, paymentType = "credit", taxConfigId = vat15.id,
                    items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 2.0, price = 100.0, taxConfigId = vat15.id))
                )
            ).id
        )
        // Simulate partial payment of 50.00 on the original credit invoice
        val rawCredit = dao.getSalesInvoiceById(creditSale.id)!!
        dao.updateSalesInvoice(rawCredit.copy(paidAmount = BigDecimal("50.00")))

        val postedRet = engine.postSalesReturn(
            engine.saveSalesReturn(
                SalesReturnDto(
                    date = "2026-06-08", saleId = creditSale.id, customerId = cust.id, warehouseId = 1, branchId = 1, paymentType = "credit", taxConfigId = vat15.id,
                    items = listOf(InvoiceItemDto(productStockId = prod.productStockId, productId = prod.id, productName = prod.name, unitName = prod.units.first().unitName, factor = 1.0, quantity = 1.0, price = 100.0, taxConfigId = vat15.id))
                )
            ).id
        )
        assertEquals("posted", postedRet.status)
        val afterRetInv = dao.getSalesInvoiceById(creditSale.id)!!
        assertEquals("Phase 1 MUST NOT mutate original invoice paidAmount on return", 0, afterRetInv.paidAmount.compareTo(BigDecimal("50.00")))

        // Scenario 14: glBalanceCheckStatus in Local Mode
        val recon = reporting.getTaxReconciliationReport(ReportFilterRequest(fromDate = "2026-06-01", toDate = "2026-06-30"))
        assertEquals("UNSUPPORTED_LOCAL_MODE", recon.glBalanceCheckStatus)
        assertFalse(recon.glBalanceSkippedReason.isNullOrBlank())
    }
}
