package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.network.*
import com.example.data.server.AccountingEngine
import com.example.data.server.AccountingPhase2Engine
import com.example.data.server.AccountingVoucherExpenseEngine
import com.example.util.MoneyMath
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AccountingPhase2Test {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var engine: AccountingEngine
    private lateinit var phase2: AccountingPhase2Engine
    private lateinit var voucherEngine: AccountingVoucherExpenseEngine

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        AppDatabase.closeInstance()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        engine = AccountingEngine(db)
        engine.ensureSeeded()
        phase2 = AccountingPhase2Engine(engine)
        voucherEngine = AccountingVoucherExpenseEngine(engine)
    }

    @After
    fun tearDown() {
        db.close()
        AppDatabase.closeInstance()
    }

    private suspend fun assertTrialBalanceBalanced() {
        val report = engine.getFinancialReport()
        val sumD = MoneyMath.sum(report.trialBalance.map { it.debitTotal })
        val sumC = MoneyMath.sum(report.trialBalance.map { it.creditTotal })
        assertTrue("Trial balance mismatch: D=$sumD, C=$sumC", MoneyMath.areBalanced(sumD, sumC))
    }

    private fun expectFailure(block: suspend () -> Unit): Throwable {
        var caught: Throwable? = null
        try {
            runBlocking { block() }
        } catch (t: Throwable) {
            caught = t
        }
        assertNotNull("Expected operation to fail with validation/domain error", caught)
        return caught!!
    }

    // ==================== 0. MONEY MATH PRECISION ====================

    @Test
    fun subphase0_moneyMathBigDecimalPrecision() {
        assertEquals(0.30, MoneyMath.add(0.1, 0.2), 0.0001)
        assertEquals(1.01, MoneyMath.round(1.005, 2), 0.0001)
        assertEquals(375.0, MoneyMath.toBase(100.0, 3.75), 0.0001)
        val totals = MoneyMath.computeInvoiceTotals(
            listOf(Triple(3.0, 19.99, 0.97)),
            taxRate = 0.15,
            decimals = 2
        )
        assertEquals(59.97, totals.totalAmount, 0.0001)
        assertEquals(0.97, totals.discountTotal, 0.0001)
        assertEquals(59.00, totals.taxableAmount, 0.0001)
        assertEquals(8.85, totals.taxAmount, 0.0001)
        assertEquals(67.85, totals.netAmount, 0.0001)
        assertTrue(MoneyMath.areBalanced(123.45, 123.4500001))
        assertFalse(MoneyMath.areBalanced(123.45, 123.47))
    }

    // ==================== 1. CHART OF ACCOUNTS & LEDGER ====================

    @Test
    fun subphase1_chartOfAccountsCrudGuardsAndLedger() = runBlocking {
        val accounts = phase2.getAccounts()
        val assetsRoot = accounts.first { it.code == "1000" }
        val cashAcc = accounts.first { it.code == "1101" }
        val expenseGroup = accounts.first { it.code == "4300" }

        // Create new parent + child under it -> parent automatically becomes non-leaf
        val newGroup = phase2.saveAccount(
            AccountSaveRequest(
                code = "4400",
                name = "مصاريف تقنية",
                type = "EXPENSE",
                normalBalance = "DEBIT",
                parentId = accounts.first { it.code == "4000" }.id,
                isLeaf = true
            ),
            actor = "admin"
        )
        assertTrue(newGroup.isLeaf)

        val child = phase2.saveAccount(
            AccountSaveRequest(
                code = "4401",
                name = "اشتراكات سحابية",
                type = "EXPENSE",
                normalBalance = "DEBIT",
                parentId = newGroup.id,
                isLeaf = true
            ),
            actor = "admin"
        )
        val refreshedGroup = phase2.getAccounts().first { it.id == newGroup.id }
        assertFalse("Parent account should auto-switch to non-leaf", refreshedGroup.isLeaf)
        assertTrue(child.level > refreshedGroup.level)

        // Duplicate code rejected
        expectFailure {
            phase2.saveAccount(
                AccountSaveRequest(code = "4401", name = "مكرر", type = "EXPENSE", normalBalance = "DEBIT"),
                actor = "admin"
            )
        }

        // Self-parent and circular hierarchy rejected
        expectFailure {
            phase2.saveAccount(
                AccountSaveRequest(
                    id = child.id, code = child.code, name = child.name,
                    type = child.type, normalBalance = child.normalBalance,
                    parentId = child.id
                ),
                actor = "admin"
            )
        }
        expectFailure {
            phase2.saveAccount(
                AccountSaveRequest(
                    id = refreshedGroup.id, code = refreshedGroup.code, name = refreshedGroup.name,
                    type = refreshedGroup.type, normalBalance = refreshedGroup.normalBalance,
                    parentId = child.id
                ),
                actor = "admin"
            )
        }

        // Deleting system account or parent with children rejected
        expectFailure { phase2.deleteAccount(cashAcc.id, "admin") }
        expectFailure { phase2.deleteAccount(refreshedGroup.id, "admin") }
        expectFailure { phase2.deleteAccount(assetsRoot.id, "admin") }

        // Converting parent with children to leaf rejected
        expectFailure {
            phase2.saveAccount(
                AccountSaveRequest(
                    id = refreshedGroup.id, code = refreshedGroup.code, name = refreshedGroup.name,
                    type = refreshedGroup.type, normalBalance = refreshedGroup.normalBalance,
                    parentId = refreshedGroup.parentId, isLeaf = true
                ),
                actor = "admin"
            )
        }

        // Post an entry using child account -> protects against delete, non-leaf conversion, and becoming a parent
        val je = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "2026-03-10",
                description = "سداد اشتراك سحابي",
                lines = listOf(
                    JournalLineDto(accountId = child.id, debit = 500.0),
                    JournalLineDto(accountId = cashAcc.id, credit = 500.0)
                )
            ),
            actor = "admin"
        )
        phase2.postJournalEntry(je.id, "admin")

        expectFailure { phase2.deleteAccount(child.id, "admin") }
        expectFailure {
            phase2.saveAccount(
                AccountSaveRequest(
                    id = child.id, code = child.code, name = child.name,
                    type = child.type, normalBalance = child.normalBalance,
                    parentId = refreshedGroup.id, isLeaf = false
                ),
                actor = "admin"
            )
        }

        // Account ledger shows opening, debit, closing
        val ledger = phase2.getAccountLedger(child.id, "2026-03-01", "2026-03-31")
        assertEquals(0.0, ledger.openingBalance, 0.001)
        assertEquals(500.0, ledger.totalDebit, 0.001)
        assertEquals(0.0, ledger.totalCredit, 0.001)
        assertEquals(500.0, ledger.closingBalance, 0.001)
        assertEquals(1, ledger.lines.size)

        // Toggle active off blocks manual JE posting/saving, toggling back on restores
        val unused = phase2.saveAccount(
            AccountSaveRequest(
                code = "4399", name = "مصاريف مؤقتة", type = "EXPENSE",
                normalBalance = "DEBIT", parentId = expenseGroup.id, isLeaf = true
            ),
            actor = "admin"
        )
        val deactivated = phase2.toggleAccountActive(unused.id, "admin")
        assertFalse(deactivated.isActive)
        expectFailure {
            phase2.saveManualJournalEntry(
                JournalEntrySaveRequest(
                    date = "2026-03-15",
                    description = "قيد على حساب معطل",
                    lines = listOf(
                        JournalLineDto(accountId = unused.id, debit = 100.0),
                        JournalLineDto(accountId = cashAcc.id, credit = 100.0)
                    )
                ),
                actor = "admin"
            )
        }
        phase2.deleteAccount(unused.id, "admin")
        assertTrialBalanceBalanced()
    }

    // ==================== 2. CUSTOMER RECEIPT VOUCHERS ====================

    @Test
    fun subphase2_receiptVoucherAllocationOverpayAndReversal() = runBlocking {
        val dao = db.dao()
        val custBefore = dao.getCustomerById(1)!!
        val cashAcc = dao.getAccountBySystemKey("CASH")!!

        // Create & post two credit sales invoices for Customer 1
        val inv1 = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-03-05",
                paymentType = "credit",
                customerId = 1,
                warehouseId = 1,
                currencyId = 1,
                items = listOf(InvoiceItemDto(productId = 1, productName = "طابعة", quantity = 1.0, price = 1000.0))
            )
        ).let { engine.postSalesInvoice(it.id) } // netAmount = 1150.0
        val inv2 = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-03-06",
                paymentType = "credit",
                customerId = 1,
                warehouseId = 1,
                currencyId = 1,
                items = listOf(InvoiceItemDto(productId = 2, productName = "قارئ", quantity = 2.0, price = 500.0))
            )
        ).let { engine.postSalesInvoice(it.id) } // netAmount = 1150.0

        val custAfterInvoices = dao.getCustomerById(1)!!
        assertEquals(MoneyMath.add(custBefore.currentBalance.toDouble(), 2300.0), custAfterInvoices.currentBalance.toDouble(), 0.01)

        // Over-allocation should fail
        expectFailure {
            voucherEngine.saveReceiptVoucher(
                ReceiptVoucherDto(
                    date = "2026-03-10",
                    customerId = 1,
                    cashAccountId = cashAcc.id,
                    paymentMethod = "cash",
                    amount = 1000.0,
                    allocations = listOf(
                        VoucherAllocationDto(invoiceId = inv1.id, allocatedAmount = 600.0),
                        VoucherAllocationDto(invoiceId = inv2.id, allocatedAmount = 500.0)
                    )
                ),
                actor = "admin"
            )
        }

        // Valid multi-invoice receipt (1500 = 1150 full inv1 + 350 partial inv2)
        val draft = voucherEngine.saveReceiptVoucher(
            ReceiptVoucherDto(
                date = "2026-03-10",
                customerId = 1,
                cashAccountId = cashAcc.id,
                paymentMethod = "transfer",
                amount = 1500.0,
                allocations = listOf(
                    VoucherAllocationDto(invoiceId = inv1.id, allocatedAmount = 1150.0),
                    VoucherAllocationDto(invoiceId = inv2.id, allocatedAmount = 350.0)
                )
            ),
            actor = "admin"
        )
        val posted = voucherEngine.postReceiptVoucher(draft.id, "admin")
        assertEquals("posted", posted.status)
        assertNotNull(posted.journalEntryId)

        val inv1After = engine.getSalesInvoiceDto(inv1.id)
        val inv2After = engine.getSalesInvoiceDto(inv2.id)
        assertEquals(1150.0, inv1After.paidAmount, 0.01)
        assertEquals(0.0, inv1After.remainingAmount, 0.01)
        assertEquals(350.0, inv2After.paidAmount, 0.01)
        assertEquals(800.0, inv2After.remainingAmount, 0.01)

        val custAfterReceipt = dao.getCustomerById(1)!!
        assertEquals(MoneyMath.subtract(custAfterInvoices.currentBalance.toDouble(), 1500.0), custAfterReceipt.currentBalance.toDouble(), 0.01)

        // Direct reversal of RECEIPT_VOUCHER JE from Journal Entries screen must be blocked
        expectFailure {
            phase2.reverseJournalEntry(posted.journalEntryId!!, ReversalRequest(reason = "test"), "admin")
        }

        // Reverse via ReceiptVoucher engine -> restores customer balance & invoice paid amounts
        val reversed = voucherEngine.reverseReceiptVoucher(posted.id, ReversalRequest(date = "2026-03-12", reason = "شيك مرتجع"), "admin")
        assertEquals("reversed", reversed.status)
        assertNotNull(reversed.reversalJournalEntryId)
        assertEquals(0.0, engine.getSalesInvoiceDto(inv1.id).paidAmount, 0.01)
        assertEquals(0.0, engine.getSalesInvoiceDto(inv2.id).paidAmount, 0.01)
        assertEquals(custAfterInvoices.currentBalance.toDouble(), dao.getCustomerById(1)!!.currentBalance.toDouble(), 0.01)

        // Advance receipt without invoice allocation
        val adv = voucherEngine.saveReceiptVoucher(
            ReceiptVoucherDto(
                date = "2026-03-15",
                customerId = 1,
                cashAccountId = cashAcc.id,
                paymentMethod = "cash",
                amount = 400.0,
                isAdvance = true
            ),
            actor = "admin"
        ).let { voucherEngine.postReceiptVoucher(it.id, "admin") }
        assertTrue(adv.isAdvance)
        assertEquals(MoneyMath.subtract(custAfterInvoices.currentBalance.toDouble(), 400.0), dao.getCustomerById(1)!!.currentBalance.toDouble(), 0.01)

        assertTrialBalanceBalanced()
    }

    // ==================== 3 & 7. PAYMENT VOUCHERS & EXPENSES ====================

    @Test
    fun subphase3And7_paymentVouchersAndExpensesLifecycle() = runBlocking {
        val dao = db.dao()
        val cashAcc = dao.getAccountBySystemKey("CASH")!!
        val bankAcc = dao.getAccountBySystemKey("BANK")!!
        val expAcc = dao.getAccounts().first { it.code == "4302" }
        val supBefore = dao.getSupplierById(1)!!

        // 1. Purchase credit invoice (seeded #101 is credit for supplier 1, or create new one)
        val pInv = engine.savePurchaseInvoice(
            PurchaseInvoiceDto(
                date = "2026-03-04",
                supplierId = 1,
                warehouseId = 1,
                currencyId = 1,
                paymentType = "credit",
                items = listOf(InvoiceItemDto(productId = 2, productName = "قارئ", quantity = 2.0, price = 200.0))
            )
        ).let { engine.postPurchaseInvoice(it.id) } // netAmount = 460.0
        val supAfterInv = dao.getSupplierById(1)!!
        assertEquals(MoneyMath.add(supBefore.currentBalance.toDouble(), 460.0), supAfterInv.currentBalance.toDouble(), 0.01)

        // Pay supplier partially (300) then reverse
        val pDraft = voucherEngine.savePaymentVoucher(
            PaymentVoucherDto(
                date = "2026-03-08",
                voucherType = "SUPPLIER",
                supplierId = 1,
                cashAccountId = bankAcc.id,
                paymentMethod = "transfer",
                amount = 300.0,
                allocations = listOf(VoucherAllocationDto(invoiceId = pInv.id, allocatedAmount = 300.0))
            ),
            actor = "admin"
        )
        val pPosted = voucherEngine.postPaymentVoucher(pDraft.id, "admin")
        assertEquals("posted", pPosted.status)
        assertEquals(300.0, engine.getPurchaseInvoiceDto(pInv.id).paidAmount, 0.01)
        assertEquals(MoneyMath.subtract(supAfterInv.currentBalance.toDouble(), 300.0), dao.getSupplierById(1)!!.currentBalance.toDouble(), 0.01)

        val pReversed = voucherEngine.reversePaymentVoucher(pPosted.id, ReversalRequest(date = "2026-03-09", reason = "تصحيح"), "admin")
        assertEquals("reversed", pReversed.status)
        assertEquals(0.0, engine.getPurchaseInvoiceDto(pInv.id).paidAmount, 0.01)
        assertEquals(supAfterInv.currentBalance.toDouble(), dao.getSupplierById(1)!!.currentBalance.toDouble(), 0.01)

        // 2. PAID Expense with input tax
        val paidExpDraft = voucherEngine.saveExpense(
            ExpenseDto(
                date = "2026-03-11",
                expenseAccountId = expAcc.id,
                paymentMode = "PAID",
                cashAccountId = cashAcc.id,
                amount = 1000.0,
                taxAmount = 150.0,
                payeeName = "شركة العقار"
            ),
            actor = "admin"
        )
        val paidExpPosted = voucherEngine.postExpense(paidExpDraft.id, "admin")
        assertEquals(1150.0, paidExpPosted.netAmount, 0.01)
        assertNotNull(paidExpPosted.journalEntryId)
        // Duplicate posting blocked
        expectFailure { voucherEngine.postExpense(paidExpPosted.id, "admin") }

        // 3. UNPAID Expense settled via PaymentVoucher (ACCRUED_EXPENSES 2102, prevents double counting & blocks expense reversal until voucher reversed)
        val unpaidExp = voucherEngine.saveExpense(
            ExpenseDto(
                date = "2026-03-12",
                expenseAccountId = expAcc.id,
                paymentMode = "UNPAID",
                amount = 500.0,
                taxAmount = 0.0,
                payeeName = "مزود صيانة"
            ),
            actor = "admin"
        ).let { voucherEngine.postExpense(it.id, "admin") }

        val accruedBefore = phase2.getAccounts().first { it.systemKey == "ACCRUED_EXPENSES" }.balance
        assertEquals(500.0, accruedBefore, 0.01)

        val settleVoucher = voucherEngine.savePaymentVoucher(
            PaymentVoucherDto(
                date = "2026-03-14",
                voucherType = "EXPENSE",
                expenseId = unpaidExp.id,
                cashAccountId = cashAcc.id,
                paymentMethod = "cash",
                amount = 500.0,
                payeeName = "مزود صيانة"
            ),
            actor = "admin"
        ).let { voucherEngine.postPaymentVoucher(it.id, "admin") }

        // Accrued expenses should now be zeroed out
        val accruedAfter = phase2.getAccounts().first { it.systemKey == "ACCRUED_EXPENSES" }.balance
        assertEquals(0.0, accruedAfter, 0.01)

        // Double payment for the same UNPAID expense must be blocked
        expectFailure {
            voucherEngine.savePaymentVoucher(
                PaymentVoucherDto(
                    date = "2026-03-15",
                    voucherType = "EXPENSE",
                    expenseId = unpaidExp.id,
                    cashAccountId = cashAcc.id,
                    paymentMethod = "cash",
                    amount = 500.0
                ),
                actor = "admin"
            )
        }

        // Reversing UNPAID expense while settled by posted voucher must be blocked
        expectFailure { voucherEngine.reverseExpense(unpaidExp.id, null, "admin") }

        // Reverse settlement voucher first -> then reversing the expense succeeds
        voucherEngine.reversePaymentVoucher(settleVoucher.id, ReversalRequest(date = "2026-03-16", reason = "إلغاء سداد"), "admin")
        val reversedExp = voucherEngine.reverseExpense(unpaidExp.id, ReversalRequest(date = "2026-03-16", reason = "إلغاء مصروف"), "admin")
        assertEquals("reversed", reversedExp.status)

        assertTrialBalanceBalanced()
    }

    // ==================== 4. MANUAL JOURNAL ENTRIES ====================

    @Test
    fun subphase4_manualJournalEntryValidationPostAndReverse() = runBlocking {
        val accounts = phase2.getAccounts()
        val cashAcc = accounts.first { it.code == "1101" }
        val bankAcc = accounts.first { it.code == "1102" }
        val nonLeaf = accounts.first { it.code == "1000" }

        // Reject non-leaf account
        expectFailure {
            phase2.saveManualJournalEntry(
                JournalEntrySaveRequest(
                    date = "2026-03-20",
                    description = "قيد غير صالح",
                    lines = listOf(
                        JournalLineDto(accountId = nonLeaf.id, debit = 100.0),
                        JournalLineDto(accountId = cashAcc.id, credit = 100.0)
                    )
                ),
                actor = "admin"
            )
        }

        // Reject both debit & credit on same line
        expectFailure {
            phase2.saveManualJournalEntry(
                JournalEntrySaveRequest(
                    date = "2026-03-20",
                    description = "سطر مزدوج",
                    lines = listOf(
                        JournalLineDto(accountId = bankAcc.id, debit = 100.0, credit = 50.0),
                        JournalLineDto(accountId = cashAcc.id, credit = 50.0)
                    )
                ),
                actor = "admin"
            )
        }

        // Unbalanced draft can be saved, must fail on post
        val unbalanced = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "2026-03-20",
                description = "قيد غير متوازن",
                lines = listOf(
                    JournalLineDto(accountId = bankAcc.id, debit = 300.0),
                    JournalLineDto(accountId = cashAcc.id, credit = 200.0)
                )
            ),
            actor = "admin"
        )
        expectFailure { phase2.postJournalEntry(unbalanced.id, "admin") }

        // Edit draft to balance -> post -> reject edit/delete -> reverse
        val balanced = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                id = unbalanced.id,
                date = "2026-03-20",
                description = "تحويل بنكي متوازن",
                lines = listOf(
                    JournalLineDto(accountId = bankAcc.id, debit = 300.0),
                    JournalLineDto(accountId = cashAcc.id, credit = 300.0)
                )
            ),
            actor = "admin"
        )
        val posted = phase2.postJournalEntry(balanced.id, "admin")
        assertEquals("posted", posted.status)
        assertEquals(300.0, posted.totalDebit, 0.001)
        assertEquals(300.0, posted.totalCredit, 0.001)

        // Posted JE cannot be edited or deleted
        expectFailure { phase2.deleteDraftJournalEntry(posted.id, "admin") }
        expectFailure {
            phase2.saveManualJournalEntry(
                JournalEntrySaveRequest(
                    id = posted.id,
                    date = "2026-03-20",
                    description = "تعديل ممنوع",
                    lines = posted.lines
                ),
                actor = "admin"
            )
        }

        // Reverse posted JE
        val reversal = phase2.reverseJournalEntry(posted.id, ReversalRequest(date = "2026-03-21", reason = "قيد مكرر"), "admin")
        assertEquals("REVERSAL", reversal.sourceType)
        assertEquals(posted.id, reversal.reversalOfId)
        assertEquals("reversed", phase2.getJournalEntryDto(posted.id).status)

        assertTrialBalanceBalanced()
    }

    // ==================== 5. OPENING BALANCES ====================

    @Test
    fun subphase5_openingBalancesAutoEquityDuplicateGuardAndReversal() = runBlocking {
        val dao = db.dao()
        val accounts = phase2.getAccounts()
        val bankAcc = accounts.first { it.code == "1102" }
        val cust2Before = dao.getCustomerById(2)!!
        val sup2Before = dao.getSupplierById(2)!!
        val fy2026 = phase2.getFiscalYears().first { it.startDate.startsWith("2026-") }

        val batch = phase2.saveOpeningBalance(
            OpeningBalanceBatchDto(
                effectiveDate = "2026-01-01",
                fiscalYearId = fy2026.id,
                autoOffsetEquity = true,
                note = "أرصدة بداية 2026",
                lines = listOf(
                    OpeningBalanceLineDto(targetType = "CASH_BANK", accountId = bankAcc.id, currencyId = 1, debitForeign = 20000.0),
                    OpeningBalanceLineDto(targetType = "CUSTOMER", accountId = 0, customerId = 2, currencyId = 1, debitForeign = 3000.0),
                    OpeningBalanceLineDto(targetType = "SUPPLIER", accountId = 0, supplierId = 2, currencyId = 2, exchangeRate = 3.75, creditForeign = 1000.0) // 3750 SAR
                )
            ),
            actor = "admin"
        )
        val posted = phase2.postOpeningBalance(batch.id, "admin")
        assertEquals("posted", posted.status)
        assertNotNull(posted.journalEntryId)

        // Check partner balances updated
        assertEquals(MoneyMath.add(cust2Before.currentBalance.toDouble(), 3000.0), dao.getCustomerById(2)!!.currentBalance.toDouble(), 0.01)
        assertEquals(MoneyMath.add(sup2Before.currentBalance.toDouble(), 3750.0), dao.getSupplierById(2)!!.currentBalance.toDouble(), 0.01)

        // Check OPENING_EQUITY (5103) balanced the difference: (20000 + 3000) - 3750 = 19250 credit
        val eqAcc = phase2.getAccounts().first { it.code == "5103" }
        assertEquals(19250.0, eqAcc.balance, 0.01)

        // Duplicate opening balance for same customer in same fiscal year must be rejected
        val dupDraft = phase2.saveOpeningBalance(
            OpeningBalanceBatchDto(
                effectiveDate = "2026-01-02",
                fiscalYearId = fy2026.id,
                autoOffsetEquity = true,
                lines = listOf(
                    OpeningBalanceLineDto(targetType = "CUSTOMER", accountId = 0, customerId = 2, currencyId = 1, debitForeign = 500.0)
                )
            ),
            actor = "admin"
        )
        expectFailure { phase2.postOpeningBalance(dupDraft.id, "admin") }
        phase2.deleteOpeningBalance(dupDraft.id, "admin")

        // Reverse posted batch -> restores customer, supplier & equity balances
        val reversed = phase2.reverseOpeningBalance(posted.id, ReversalRequest(date = "2026-01-03", reason = "إعادة إدخال"), "admin")
        assertEquals("reversed", reversed.status)
        assertEquals(cust2Before.currentBalance.toDouble(), dao.getCustomerById(2)!!.currentBalance.toDouble(), 0.01)
        assertEquals(sup2Before.currentBalance.toDouble(), dao.getSupplierById(2)!!.currentBalance.toDouble(), 0.01)
        assertEquals(0.0, phase2.getAccounts().first { it.code == "5103" }.balance, 0.01)

        assertTrialBalanceBalanced()
    }

    // ==================== 6. MULTI-CURRENCY & FX GAIN/LOSS ====================

    @Test
    fun subphase6_multiCurrencyHistoricalRateAndRealizedFxGainLoss() = runBlocking {
        val dao = db.dao()
        val cashAcc = dao.getAccountBySystemKey("CASH")!!

        // Invalid FX rate checks
        expectFailure { engine.resolveCurrencyAndRate(2, 0.0) }
        expectFailure { engine.resolveCurrencyAndRate(1, 2.0) } // SAR is default -> must be 1.0

        // Create USD credit sales invoice at historical rate 3.75 (net = 115 USD = 431.25 SAR)
        val invGain = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-04-01",
                paymentType = "credit",
                customerId = 2,
                warehouseId = 1,
                currencyId = 2,
                exchangeRate = 3.75,
                items = listOf(InvoiceItemDto(productId = 1, productName = "طابعة", quantity = 1.0, price = 100.0))
            )
        ).let { engine.postSalesInvoice(it.id) }
        assertEquals(115.0, invGain.netAmount, 0.01)
        assertEquals(431.25, invGain.baseNetAmount, 0.01)

        // Update USD rate to 4.00 -> posted invoice must retain historical rate 3.75 & 431.25 base
        val usd = dao.getCurrencies().first { it.id == 2 }
        dao.updateCurrency(usd.copy(exchangeRate = BigDecimal("4.00")))
        val fetchedHistorical = engine.getSalesInvoiceDto(invGain.id)
        assertEquals(3.75, fetchedHistorical.exchangeRate, 0.0001)
        assertEquals(431.25, fetchedHistorical.baseNetAmount, 0.01)

        // Collect 115 USD at 3.95 -> Cash = 454.25 SAR, AR cleared = 431.25 SAR -> FX Gain = 23.00 SAR
        val rcptGain = voucherEngine.saveReceiptVoucher(
            ReceiptVoucherDto(
                date = "2026-04-05",
                customerId = 2,
                cashAccountId = cashAcc.id,
                paymentMethod = "cash",
                currencyId = 2,
                exchangeRate = 3.95,
                amount = 115.0,
                allocations = listOf(VoucherAllocationDto(invoiceId = invGain.id, allocatedAmount = 115.0))
            ),
            actor = "admin"
        ).let { voucherEngine.postReceiptVoucher(it.id, "admin") }

        val jeGain = phase2.getJournalEntryDto(rcptGain.journalEntryId!!)
        val gainLine = jeGain.lines.firstOrNull { it.accountCode == "3201" }
        assertNotNull("Expected FX_GAIN line", gainLine)
        assertEquals(23.00, gainLine!!.credit, 0.01)

        // Now create another USD credit invoice at 4.00 (115 USD = 460.00 SAR) and settle at 3.60 (414.00 SAR) -> FX Loss = 46.00 SAR
        val invLoss = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-04-06",
                paymentType = "credit",
                customerId = 2,
                warehouseId = 1,
                currencyId = 2,
                exchangeRate = 4.00,
                items = listOf(InvoiceItemDto(productId = 1, productName = "طابعة", quantity = 1.0, price = 100.0))
            )
        ).let { engine.postSalesInvoice(it.id) }

        val rcptLoss = voucherEngine.saveReceiptVoucher(
            ReceiptVoucherDto(
                date = "2026-04-10",
                customerId = 2,
                cashAccountId = cashAcc.id,
                paymentMethod = "cash",
                currencyId = 2,
                exchangeRate = 3.60,
                amount = 115.0,
                allocations = listOf(VoucherAllocationDto(invoiceId = invLoss.id, allocatedAmount = 115.0))
            ),
            actor = "admin"
        ).let { voucherEngine.postReceiptVoucher(it.id, "admin") }

        val jeLoss = phase2.getJournalEntryDto(rcptLoss.journalEntryId!!)
        val lossLine = jeLoss.lines.firstOrNull { it.accountCode == "4201" }
        assertNotNull("Expected FX_LOSS line", lossLine)
        assertEquals(46.00, lossLine!!.debit, 0.01)

        assertTrialBalanceBalanced()
    }

    // ==================== 8. PERIODS, YEAR CLOSING & REPORTS ====================

    @Test
    fun subphase8_periodsClosingReopenYearClosingAndReports() = runBlocking {
        val accounts = phase2.getAccounts()
        val cashAcc = accounts.first { it.code == "1101" }
        val revAcc = accounts.first { it.code == "3101" }
        val expAcc = accounts.first { it.code == "4301" }

        // Create a dedicated Fiscal Year 2025 with quarterly periods
        val fy2025 = phase2.createFiscalYear(
            FiscalYearCreateRequest(
                code = "FY-2025",
                name = "السنة المالية 2025",
                startDate = "2025-01-01",
                endDate = "2025-12-31",
                periodType = "QUARTERLY"
            ),
            actor = "admin"
        )
        assertEquals(4, fy2025.periods.size)

        // Overlapping fiscal year rejected
        expectFailure {
            phase2.createFiscalYear(
                FiscalYearCreateRequest(
                    code = "FY-2025-DUP",
                    name = "متداخلة",
                    startDate = "2025-06-01",
                    endDate = "2026-02-01"
                ),
                actor = "admin"
            )
        }

        val q1 = fy2025.periods.first { it.periodNumber == 1 }

        // Post revenue (1000) and expense (350) in 2025-Q1 + leave 1 draft JE
        val jeRev = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "2025-02-10",
                description = "إيراد خدمات 2025",
                lines = listOf(
                    JournalLineDto(accountId = cashAcc.id, debit = 1000.0),
                    JournalLineDto(accountId = revAcc.id, credit = 1000.0)
                )
            ),
            actor = "admin"
        ).let { phase2.postJournalEntry(it.id, "admin") }

        phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "2025-02-15",
                description = "مصروف رواتب 2025",
                lines = listOf(
                    JournalLineDto(accountId = expAcc.id, debit = 350.0),
                    JournalLineDto(accountId = cashAcc.id, credit = 350.0)
                )
            ),
            actor = "admin"
        ).let { phase2.postJournalEntry(it.id, "admin") }

        val draftInQ1 = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = "2025-02-20",
                description = "مسودة معلقة",
                lines = listOf(
                    JournalLineDto(accountId = expAcc.id, debit = 50.0),
                    JournalLineDto(accountId = cashAcc.id, credit = 50.0)
                )
            ),
            actor = "admin"
        )

        val preview = phase2.previewClosePeriod(q1.id)
        assertTrue(preview.canClose)
        assertTrue(preview.isTrialBalanceBalanced)
        assertEquals(1, preview.pendingDraftJournalsCount)
        assertTrue(preview.warnings.isNotEmpty())

        // Close Q1 -> posting new transaction inside Q1 must fail
        val closedQ1 = phase2.closePeriod(q1.id, "admin")
        assertEquals("closed", closedQ1.status)
        expectFailure { phase2.postJournalEntry(draftInQ1.id, "admin") }
        expectFailure { phase2.reverseJournalEntry(jeRev.id, ReversalRequest(date = "2025-02-28"), "admin") }

        // Reopen Q1 requires a meaningful reason
        expectFailure { phase2.reopenPeriod(q1.id, "no", "admin") }
        val reopenedQ1 = phase2.reopenPeriod(q1.id, "مراجعة تسوية ضريبية معتمدة", "admin")
        assertEquals("open", reopenedQ1.status)
        assertEquals("مراجعة تسوية ضريبية معتمدة", reopenedQ1.reopenReason)

        // Delete pending draft and close Fiscal Year 2025
        phase2.deleteDraftJournalEntry(draftInQ1.id, "admin")
        val closedFy = phase2.closeFiscalYear(fy2025.id, "admin")
        assertEquals("closed", closedFy.status)
        assertNotNull(closedFy.closingJournalEntryId)
        assertTrue(closedFy.periods.all { it.status == "closed" })

        // Reopening a period in a closed Fiscal Year must fail
        expectFailure { phase2.reopenPeriod(q1.id, "محاولة غير مصرح بها", "admin") }

        // Aging & Cash/Bank reports (use open FY-2026 dates: 45 days between 2026-06-15 and 2026-07-30)
        engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-06-15",
                paymentType = "credit",
                customerId = 1,
                warehouseId = 1,
                currencyId = 1,
                items = listOf(InvoiceItemDto(productId = 1, productName = "طابعة", quantity = 1.0, price = 200.0))
            )
        ).let { engine.postSalesInvoice(it.id) } // 230.0 SAR

        val aging = phase2.getAgingReport("customer", "2026-07-30")
        val cust1Row = aging.rows.firstOrNull { it.entityId == 1 }
        assertNotNull(cust1Row)
        assertTrue(cust1Row!!.days31To60 >= 230.0 - 0.01)

        val cashBank = phase2.getCashBankSummary(null, null)
        assertTrue(cashBank.accounts.any { it.accountCode == "1101" })
        assertEquals(
            MoneyMath.subtract(cashBank.totalInflow, cashBank.totalOutflow),
            cashBank.totalNetBalance,
            0.01
        )

        assertTrialBalanceBalanced()
    }
}
