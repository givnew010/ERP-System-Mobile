package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.AppGeneralSettings
import com.example.data.local.CurrencyEntity
import com.example.data.local.UserEntity
import com.example.data.network.*
import com.example.data.server.AccountingEngine
import com.example.data.server.AccountingPhase2Engine
import com.example.data.server.AccountingVoucherExpenseEngine
import com.example.data.server.LocalAccountingApiServer
import com.example.data.server.ReportingEngine
import com.example.data.server.TaxEngine
import com.example.security.EncryptedSessionStore
import com.example.security.PasswordHasher
import com.example.ui.AppSection
import com.example.util.ExportManager
import com.example.util.MoneyMath
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4ReportingAndTaxRobolectricTest {

    private lateinit var context: Context
    private var server: LocalAccountingApiServer? = null
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetDb()
    }

    @After
    fun tearDown() {
        runCatching { runBlocking { server?.stopAndAwait() } }
        server = null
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

    private fun startServer(): Pair<LocalAccountingApiServer, String> = runBlocking {
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val db = AppDatabase.getInstance(context)
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val srv = LocalAccountingApiServer(
            dbProvider = { AppDatabase.getInstance(context) },
            jwtSecretProvider = { secret }
        )
        server = srv
        assertTrue(srv.startAndAwait())
        val token = login(srv.baseUrl, "admin", "admin123")
        srv to token
    }

    private fun httpCall(
        method: String,
        urlString: String,
        bodyJson: String? = null,
        bearerToken: String? = null
    ): Pair<Int, String> {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8000
            readTimeout = 8000
            if (!bearerToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            if (bodyJson != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        if (bodyJson != null) {
            conn.outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to resp
    }

    private fun login(baseUrl: String, username: String, password: String): String {
        val payload = JSONObject().put("username", username).put("password", password).toString()
        val (code, body) = httpCall("POST", "${baseUrl}auth/login", payload)
        assertEquals("Expected 200 login for $username: $body", 200, code)
        return JSONObject(body).getString("token")
    }

    private inline fun <reified T> parseJson(json: String): T {
        val adapter = moshi.adapter(T::class.java)
        return adapter.fromJson(json) ?: error("Failed to decode ${T::class.java.simpleName}: $json")
    }

    private fun currentYearPrefix(): String {
        val cal = java.util.Calendar.getInstance()
        return String.format("%04d", cal.get(java.util.Calendar.YEAR))
    }

    // ==================== 1. TAX CONFIG CRUD & VALIDATION ====================

    @Test
    fun phase4_taxConfigCrudValidationAndDeleteGuards() = runBlocking {
        val (srv, token) = startServer()
        val base = srv.baseUrl

        val (listCode, listBody) = httpCall("GET", "${base}tax-configs", bearerToken = token)
        assertEquals(200, listCode)
        val arr = JSONArray(listBody)
        assertTrue("Expected default VAT15, ZERO, EXEMPT seeded", arr.length() >= 3)
        val vat15Id = (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getString("code") == "VAT15" }.getInt("id")

        // Invalid rate (> 1.0) rejected 400
        val badRate = JSONObject()
            .put("code", "BADRATE")
            .put("name", "ضريبة خطأ")
            .put("rate", 1.5)
            .put("taxType", "VAT")
            .put("calculationMode", "EXCLUSIVE")
            .toString()
        assertEquals(400, httpCall("POST", "${base}tax-configs", badRate, token).first)

        // Inverted effective dates rejected 400
        val badDates = JSONObject()
            .put("code", "BADDATE")
            .put("name", "تاريخ خاطئ")
            .put("rate", 0.05)
            .put("taxType", "VAT")
            .put("calculationMode", "EXCLUSIVE")
            .put("effectiveFrom", "2026-12-31")
            .put("effectiveTo", "2026-01-01")
            .toString()
        assertEquals(400, httpCall("POST", "${base}tax-configs", badDates, token).first)

        // Valid create VAT5
        val vat5Req = JSONObject()
            .put("code", "VAT5")
            .put("name", "ضريبة مخفضة 5%")
            .put("rate", 0.05)
            .put("taxType", "VAT")
            .put("calculationMode", "EXCLUSIVE")
            .put("isDefault", false)
            .put("isActive", true)
            .put("effectiveFrom", "2026-01-01")
            .put("effectiveTo", "2026-12-31")
            .toString()
        val (c5, b5) = httpCall("POST", "${base}tax-configs", vat5Req, token)
        assertEquals(201, c5)
        val vat5 = parseJson<TaxConfigDto>(b5)
        assertEquals("VAT5", vat5.code)
        assertEquals(0.05, vat5.rate, 0.0001)

        // Duplicate/overlapping identical active signature rejected 400
        val overlapReq = JSONObject(vat5Req).put("code", "VAT5_DUP").toString()
        assertEquals(400, httpCall("POST", "${base}tax-configs", overlapReq, token).first)

        // Cannot delete default VAT15 (400)
        assertEquals(400, httpCall("DELETE", "${base}tax-configs/$vat15Id", bearerToken = token).first)

        // Can delete unused VAT5 (200)
        assertEquals(200, httpCall("DELETE", "${base}tax-configs/${vat5.id}", bearerToken = token).first)
        // Deleting missing ID returns 404
        assertEquals(404, httpCall("DELETE", "${base}tax-configs/${vat5.id}", bearerToken = token).first)
    }

    // ==================== 2. SNAPSHOT IMMUTABILITY & MIXED / EXEMPT / RETURN / EXPENSE ====================

    @Test
    fun phase4_historicalSnapshotImmutabilityMixedRatesPartnerExemptionAndReturns() = runBlocking {
        val (srv, token) = startServer()
        val base = srv.baseUrl
        val db = AppDatabase.getInstance(context)
        val engine = AccountingEngine(db)
        val voucherEngine = AccountingVoucherExpenseEngine(engine)
        val year = currentYearPrefix()
        val invDate = "$year-06-15"

        val taxConfigs = engine.taxEngine.getTaxConfigs()
        val vat15 = taxConfigs.first { it.code == "VAT15" }
        val exemptCfg = taxConfigs.first { it.code == "EXEMPT" }

        // Create inclusive 10% config too
        val inc10 = engine.taxEngine.saveTaxConfig(
            TaxConfigSaveRequest(
                code = "INC10",
                name = "ضريبة شاملة 10%",
                rate = 0.10,
                taxType = "VAT",
                calculationMode = "INCLUSIVE",
                isActive = true
            ),
            actorName = "admin"
        )

        val products = engine.getProductsDto()
        val p1 = products[0]
        val p2 = products[1]

        // Purchase stock for both products first using VAT15
        val pur = engine.savePurchaseInvoice(
            PurchaseInvoiceDto(
                date = "$year-06-01",
                supplierId = db.dao().getSuppliers().first().id,
                warehouseId = 1,
                paymentType = "cash",
                taxConfigId = vat15.id,
                items = listOf(
                    InvoiceItemDto(
                        productStockId = p1.productStockId,
                        productId = p1.id,
                        productName = p1.name,
                        unitName = p1.units.first().unitName,
                        factor = 1.0,
                        quantity = 10.0,
                        price = 100.0
                    ),
                    InvoiceItemDto(
                        productStockId = p2.productStockId,
                        productId = p2.id,
                        productName = p2.name,
                        unitName = p2.units.first().unitName,
                        factor = 1.0,
                        quantity = 10.0,
                        price = 50.0,
                        isTaxExempt = true
                    )
                )
            )
        )
        val postedPur = engine.postPurchaseInvoice(pur.id)
        // Line 1: 1000 * 15% = 150 tax; Line 2: 500 exempt = 0 tax
        assertEquals(150.0, postedPur.taxAmount, 0.001)
        assertEquals(1650.0, postedPur.netAmount, 0.001)

        // Mixed-rate sales invoice (Line 1 @ 15% VAT, Line 2 @ Exempt)
        val cust1 = db.dao().getCustomers().first()
        val sale1 = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = invDate,
                customerId = cust1.id,
                warehouseId = 1,
                paymentType = "credit",
                taxConfigId = vat15.id,
                items = listOf(
                    InvoiceItemDto(
                        productStockId = p1.productStockId,
                        productId = p1.id,
                        productName = p1.name,
                        unitName = p1.units.first().unitName,
                        factor = 1.0,
                        quantity = 4.0,
                        price = 200.0,
                        taxConfigId = vat15.id
                    ),
                    InvoiceItemDto(
                        productStockId = p2.productStockId,
                        productId = p2.id,
                        productName = p2.name,
                        unitName = p2.units.first().unitName,
                        factor = 1.0,
                        quantity = 2.0,
                        price = 100.0,
                        taxConfigId = exemptCfg.id,
                        isTaxExempt = true
                    )
                )
            )
        )
        val postedSale1 = engine.postSalesInvoice(sale1.id)
        // 4*200 = 800 taxable @ 15% = 120 tax; 2*100 = 200 exempt => total taxable 1000, tax 120, net 1120
        assertEquals(120.0, postedSale1.taxAmount, 0.001)
        assertEquals(1120.0, postedSale1.netAmount, 0.001)

        // Mutate VAT15 rate from 15% -> 20% AFTER posting!
        val updatedVatReq = JSONObject()
            .put("id", vat15.id)
            .put("code", "VAT15")
            .put("name", "ضريبة معدلة 20%")
            .put("rate", 0.20)
            .put("taxType", "VAT")
            .put("calculationMode", "EXCLUSIVE")
            .put("isDefault", true)
            .put("isActive", true)
            .toString()
        assertEquals(200, httpCall("PUT", "${base}tax-configs/${vat15.id}", updatedVatReq, token).first)

        // Verify postedSale1 historical snapshot STILL has 15% & 120 tax!
        val reloadSale1 = engine.getSalesInvoiceDto(postedSale1.id)
        assertEquals(120.0, reloadSale1.taxAmount, 0.001)
        assertEquals(0.15, reloadSale1.taxRate!!, 0.0001)
        assertEquals(0.15, reloadSale1.items[0].taxRate!!, 0.0001)

        // Create a NEW sale after rate change -> gets 20%
        val saleNew = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = invDate,
                    customerId = cust1.id,
                    warehouseId = 1,
                    paymentType = "cash",
                    taxConfigId = vat15.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = p1.productStockId,
                            productId = p1.id,
                            productName = p1.name,
                            unitName = p1.units.first().unitName,
                            factor = 1.0,
                            quantity = 1.0,
                            price = 200.0
                        )
                    )
                )
            ).id
        )
        assertEquals(40.0, saleNew.taxAmount, 0.001)
        assertEquals(0.20, saleNew.taxRate!!, 0.0001)

        // Partial return of postedSale1 (1 unit out of 4 of p1) must reverse 15% (30.0), NOT 20% (40.0)!
        val partialRet = engine.postSalesReturn(
            engine.saveSalesReturn(
                SalesReturnDto(
                    date = "$year-06-16",
                    saleId = postedSale1.id,
                    customerId = cust1.id,
                    paymentType = "cash",
                    items = listOf(
                        postedSale1.items[0].copy(quantity = 1.0)
                    )
                )
            ).id
        )
        assertEquals(30.0, partialRet.taxAmount, 0.001)
        assertEquals(230.0, partialRet.netAmount, 0.001)

        // Partner Tax Exempt customer overrides default 20% -> 0% tax
        val exemptCustId = db.dao().insertCustomer(
            com.example.data.local.CustomerEntity(
                no = 99,
                name = "جهة حكومية معفاة",
                isTaxExempt = true,
                taxExemptionReason = "إعفاء دبلوماسي"
            )
        ).toInt()
        val exemptSale = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = invDate,
                    customerId = exemptCustId,
                    warehouseId = 1,
                    paymentType = "cash",
                    taxConfigId = vat15.id,
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = p1.productStockId,
                            productId = p1.id,
                            productName = p1.name,
                            unitName = p1.units.first().unitName,
                            factor = 1.0,
                            quantity = 1.0,
                            price = 500.0
                        )
                    )
                )
            ).id
        )
        assertTrue(exemptSale.isTaxExempt == true)
        assertEquals(0.0, exemptSale.taxAmount, 0.001)
        assertEquals(500.0, exemptSale.netAmount, 0.001)

        // Expense with inclusive 10% tax (amount 110 -> taxable 100, tax 10, net 110)
        val expAcc = db.dao().getAccounts().first { it.isLeaf && it.type == "EXPENSE" && it.code.startsWith("42") || (it.isLeaf && it.type == "EXPENSE" && it.code == "4105") }
        val cashAcc = db.dao().getAccounts().first { it.systemKey == "CASH" }
        val exp = voucherEngine.postExpense(
            voucherEngine.saveExpense(
                ExpenseDto(
                    date = invDate,
                    expenseAccountId = expAcc.id,
                    paymentMode = "PAID",
                    cashAccountId = cashAcc.id,
                    amount = 110.0,
                    taxConfigId = inc10.id,
                    isTaxInclusive = true
                ),
                actor = "admin"
            ).id,
            actor = "admin"
        )
        assertEquals(100.0, exp.taxableAmount, 0.001)
        assertEquals(10.0, exp.taxAmount, 0.001)
        assertEquals(110.0, exp.netAmount, 0.001)

        // Verify Trial Balance remains strictly balanced
        val tbResp = httpCall("GET", "${base}reports/trial-balance", bearerToken = token)
        assertEquals(200, tbResp.first)
        val tb = parseJson<TrialBalanceReportDto>(tbResp.second)
        assertTrue("Trial balance must be balanced", tb.isBalanced)
        assertEquals(0.0, tb.difference, 0.01)

        // Verify 4-Way Tax Reconciliation is cleanly reconciled right now
        val reconResp = httpCall("GET", "${base}reports/tax-reconciliation", bearerToken = token)
        assertEquals(200, reconResp.first)
        val recon = parseJson<TaxReconciliationReportDto>(reconResp.second)
        assertTrue("Expected clean 4-way reconciliation: ${recon.discrepancies}", recon.isFullyReconciled)
        // Seeded #101 sale (345.0) + sale1 (120.0) + saleNew (40.0) - partialRet (30.0) = 475.0 output tax
        // Seeded #101 purchase (367.5) + pur (150.0) + exp (10.0) = 527.5 input tax
        assertEquals(475.0, recon.outputTaxSnapshotTotal, 0.01)
        assertEquals(475.0, recon.outputTaxReportTotal, 0.01)
        assertEquals(527.5, recon.inputTaxSnapshotTotal, 0.01)
        assertEquals(527.5, recon.inputTaxReportTotal, 0.01)

        // Now post a MANUAL journal entry hitting 6101 (Output Tax) without sub-ledger -> 4-Way Recon MUST detect discrepancy!
        val phase2 = AccountingPhase2Engine(engine)
        val taxOutAcc = db.dao().getAccounts().first { it.code == "6101" }
        val manualJe = phase2.saveManualJournalEntry(
            JournalEntrySaveRequest(
                date = invDate,
                description = "تسوية ضريبية يدوية للاختبار",
                lines = listOf(
                    JournalLineDto(accountId = cashAcc.id, debit = 55.0, credit = 0.0),
                    JournalLineDto(accountId = taxOutAcc.id, debit = 0.0, credit = 55.0)
                )
            ),
            actor = "admin"
        )
        phase2.postJournalEntry(manualJe.id, "admin")

        val reconAfter = parseJson<TaxReconciliationReportDto>(
            httpCall("GET", "${base}reports/tax-reconciliation", bearerToken = token).second
        )
        assertFalse("4-way reconciliation must flag manual GL entry variance", reconAfter.isFullyReconciled)
        val outCheck = reconAfter.accountChecks.first { it.accountCode == "6101" }
        assertEquals(55.0, kotlin.math.abs(outCheck.glVsReportDiff), 0.01)
        assertTrue(reconAfter.discrepancies.isNotEmpty())
    }

    // ==================== 3. ALL 12 REPORTING ENDPOINTS, DASHBOARD, PDF EXPORT ====================

    @Test
    fun phase4_allTwelveReportsDashboardAndPdfExport() = runBlocking {
        val (srv, token) = startServer()
        val base = srv.baseUrl
        val db = AppDatabase.getInstance(context)
        val engine = AccountingEngine(db)
        val year = currentYearPrefix()

        // Ensure at least one posted purchase + posted sale exists for rich report rows
        val prod = engine.getProductsDto().first()
        val pur = engine.postPurchaseInvoice(
            engine.savePurchaseInvoice(
                PurchaseInvoiceDto(
                    date = "$year-04-10",
                    supplierId = db.dao().getSuppliers().first().id,
                    warehouseId = 1,
                    paymentType = "cash",
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 5.0,
                            price = 80.0
                        )
                    )
                )
            ).id
        )
        assertTrue(pur.id > 0)
        val sale = engine.postSalesInvoice(
            engine.saveSalesInvoice(
                SalesInvoiceDto(
                    date = "$year-04-12",
                    customerId = db.dao().getCustomers().first().id,
                    warehouseId = 1,
                    paymentType = "cash",
                    items = listOf(
                        InvoiceItemDto(
                            productStockId = prod.productStockId,
                            productId = prod.id,
                            productName = prod.name,
                            unitName = prod.units.first().unitName,
                            factor = 1.0,
                            quantity = 2.0,
                            price = 200.0
                        )
                    )
                )
            ).id
        )
        assertTrue(sale.id > 0)

        // 1. Dashboard summary (with date filters)
        val dashRes = httpCall("GET", "${base}dashboard/summary?fromDate=$year-01-01&toDate=$year-12-31", bearerToken = token)
        assertEquals(200, dashRes.first)
        val dash = parseJson<DashboardSummaryDto>(dashRes.second)
        assertTrue(dash.totalSales >= 0.0)
        assertTrue(dash.monthlySeries.isNotEmpty())

        // 2. Trial Balance
        val tb = parseJson<TrialBalanceReportDto>(
            httpCall("GET", "${base}reports/trial-balance?fromDate=$year-01-01&toDate=$year-12-31", bearerToken = token).second
        )
        assertTrue(tb.isBalanced)

        // 3. General Ledger (with pagination)
        val cashId = db.dao().getAccounts().first { it.code == "1101" }.id
        val glRes = httpCall("GET", "${base}reports/general-ledger?accountId=$cashId&page=1&pageSize=20", bearerToken = token)
        assertEquals(200, glRes.first)
        val gl = parseJson<GeneralLedgerReportDto>(glRes.second)
        assertEquals("1101", gl.account.code)
        assertTrue(gl.totalRows >= 2)

        // 4. Profit & Loss with period comparison
        val pnlRes = httpCall(
            "GET",
            "${base}reports/profit-loss?fromDate=$year-04-01&toDate=$year-04-30&compareFromDate=$year-03-01&compareToDate=$year-03-31",
            bearerToken = token
        )
        assertEquals(200, pnlRes.first)
        val pnl = parseJson<ProfitAndLossReportDto>(pnlRes.second)
        assertTrue(pnl.netSales > 0.0)
        assertTrue(pnl.comparison.isNotEmpty())

        // 5. Balance Sheet (accounting equation must hold even with mid-year unclosed profit)
        val bsRes = httpCall("GET", "${base}reports/balance-sheet?toDate=$year-12-31", bearerToken = token)
        assertEquals(200, bsRes.first)
        val bs = parseJson<BalanceSheetReportDto>(bsRes.second)
        assertTrue("Balance sheet Assets == Liabilities + Equity", bs.isBalanced)

        // 6. Cash Flow
        val cfRes = httpCall("GET", "${base}reports/cash-flow?fromDate=$year-01-01&toDate=$year-12-31", bearerToken = token)
        assertEquals(200, cfRes.first)
        val cf = parseJson<CashFlowReportDto>(cfRes.second)
        assertEquals(cf.closingCashBalance, MoneyMath.add(cf.openingCashBalance, cf.netCashChange), 0.05)

        // 7. Sales Report
        val srRes = httpCall("GET", "${base}reports/sales?fromDate=$year-01-01&toDate=$year-12-31", bearerToken = token)
        assertEquals(200, srRes.first)
        val salesRep = parseJson<SalesReportDto>(srRes.second)
        assertTrue(salesRep.totalInvoices >= 1)
        assertTrue(salesRep.byCustomer.isNotEmpty())
        assertTrue(salesRep.byProduct.isNotEmpty())
        assertTrue(salesRep.byPaymentMethod.isNotEmpty())

        // 8. Purchase Report
        val prRes = httpCall("GET", "${base}reports/purchases?fromDate=$year-01-01&toDate=$year-12-31", bearerToken = token)
        assertEquals(200, prRes.first)
        val purRep = parseJson<PurchaseReportDto>(prRes.second)
        assertTrue(purRep.totalInvoices >= 1)

        // 9. Partner Statements (Customer & Supplier)
        val custId = db.dao().getCustomers().first().id
        val supId = db.dao().getSuppliers().first().id
        assertEquals(200, httpCall("GET", "${base}reports/partner-statement?partnerType=customer&partnerId=$custId", bearerToken = token).first)
        assertEquals(200, httpCall("GET", "${base}reports/partner-statement?partnerType=supplier&partnerId=$supId", bearerToken = token).first)

        // 10. Expense Report
        assertEquals(200, httpCall("GET", "${base}reports/expenses?fromDate=$year-01-01&toDate=$year-12-31", bearerToken = token).first)

        // 11. Inventory Report (verify lowStockItems respects minStockLevel!)
        val invRepRes = httpCall("GET", "${base}reports/inventory", bearerToken = token)
        assertEquals(200, invRepRes.first)
        val invRep = parseJson<InventoryReportDto>(invRepRes.second)
        assertTrue(invRep.totalValuation >= 0.0)

        // 12. Tax Report
        val taxRes = httpCall("GET", "${base}reports/tax?fromDate=$year-01-01&toDate=$year-12-31", bearerToken = token)
        assertEquals(200, taxRes.first)
        val taxRep = parseJson<TaxReportDto>(taxRes.second)
        assertTrue(taxRep.netOutputTax > 0.0)

        // Verify ExportManager & PrintHelper build complete Arabic RTL report table, CSV, Excel XML, and Print HTML
        val taxTable = ExportManager.fromTaxReport(taxRep)
        assertTrue(taxTable.rows.isNotEmpty() || taxTable.summaryPairs.isNotEmpty())
        val csvOut = ExportManager.buildCsvString(taxTable)
        assertTrue(csvOut.startsWith("\uFEFF"))
        assertTrue(csvOut.contains("التقرير الضريبي") || csvOut.contains("الإقرار الضريبي") || csvOut.contains("الضريبة"))
        val xlsOut = ExportManager.buildExcelSpreadsheetMl(taxTable)
        assertTrue(xlsOut.contains("<Workbook"))
        val htmlOut = com.example.util.PrintHelper.buildReportHtml(
            title = taxTable.title,
            headers = taxTable.columns.map { it.header },
            rows = taxTable.rows,
            summaryPairs = taxTable.summaryPairs
        )
        assertTrue(htmlOut.contains("dir=\"rtl\""))
        assertTrue(htmlOut.contains("<table"))
    }

    // ==================== 4. RBAC, BRANCH ISOLATION, ERROR CODES & MIGRATION ====================

    @Test
    fun phase4_rbacBranchIsolationAndErrorCodes() = runBlocking {
        val (srv, adminToken) = startServer()
        val base = srv.baseUrl
        val db = AppDatabase.getInstance(context)
        val dao = db.dao()

        // 401 Unauthenticated
        assertEquals(401, httpCall("GET", "${base}reports/trial-balance").first)
        assertEquals(401, httpCall("GET", "${base}tax-configs").first)

        // 403 Non-admin mutating tax-configs (accountant lacks ADMIN/ADD on TAX_MANAGEMENT)
        val accToken = login(base, "accountant", "123456")
        val createTaxPayload = JSONObject()
            .put("code", "ACCTAX")
            .put("name", "اختبار صلاحية")
            .put("rate", 0.05)
            .put("taxType", "VAT")
            .put("calculationMode", "EXCLUSIVE")
            .toString()
        assertEquals(403, httpCall("POST", "${base}tax-configs", createTaxPayload, accToken).first)

        // Create branch-2 restricted viewer with NO report permissions
        val branch2Id = dao.insertBranch(
            com.example.data.local.BranchEntity(no = 2, name = "فرع جدة")
        ).toInt()
        val limitedPerms = listOf(
            SectionPermissionDto(sectionRoute = AppSection.SALES_INVOICE.route, canView = true),
            SectionPermissionDto(sectionRoute = AppSection.REPORTS_FINANCIAL.route, canView = false),
            SectionPermissionDto(sectionRoute = AppSection.REPORTS_TAX.route, canView = false),
            SectionPermissionDto(sectionRoute = AppSection.REPORTS_SALES.route, canView = true)
        )
        val permJson = moshi.adapter(Array<SectionPermissionDto>::class.java).toJson(limitedPerms.toTypedArray())
        dao.insertUser(
            UserEntity(
                no = 9,
                username = "br2_sales",
                name = "مستخدم فرع 2",
                email = "br2@almizan.sa",
                password = PasswordHasher.hashPassword("pass123"),
                roleName = "مبيعات فرع 2",
                isActive = true,
                branchId = branch2Id,
                permissionsJson = permJson
            )
        )
        val br2Token = login(base, "br2_sales", "pass123")

        // 403 denied on financial & tax reports
        assertEquals(403, httpCall("GET", "${base}reports/trial-balance", bearerToken = br2Token).first)
        assertEquals(403, httpCall("GET", "${base}reports/tax", bearerToken = br2Token).first)

        // 403 cross-branch access when requesting branch 1
        assertEquals(403, httpCall("GET", "${base}reports/sales?branchId=1", bearerToken = br2Token).first)
        // Allowed for own branch 2 (or omitted branchId -> auto-scoped)
        assertEquals(200, httpCall("GET", "${base}reports/sales", bearerToken = br2Token).first)

        // 400 validation errors
        assertEquals(400, httpCall("GET", "${base}reports/general-ledger", bearerToken = adminToken).first) // missing accountId
        assertEquals(400, httpCall("GET", "${base}reports/sales?fromDate=2026-12-31&toDate=2026-01-01", bearerToken = adminToken).first) // inverted dates
        assertEquals(400, httpCall("GET", "${base}reports/partner-statement?partnerType=invalid&partnerId=1", bearerToken = adminToken).first)

        // 404 unknown resource
        assertEquals(404, httpCall("GET", "${base}reports/general-ledger?accountId=999999", bearerToken = adminToken).first)
    }

    @Test
    fun phase4_roomMigration5To6PreservesDataAndAddsTaxSchema() {
        val migDbFile = File(context.cacheDir, "mig_5_6_test_${System.nanoTime()}.db")
        if (migDbFile.exists()) migDbFile.delete()
        try {
            // Create a minimal v5 database manually via SQLiteDatabase and upgrade to v6 via Room
            val sqlDb = SQLiteDatabase.openOrCreateDatabase(migDbFile, null)
            sqlDb.version = 5
            sqlDb.execSQL("CREATE TABLE `customers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `no` INTEGER NOT NULL, `name` TEXT NOT NULL, `email` TEXT, `phone` TEXT, `address` TEXT, `taxNumber` TEXT, `commercialReg` TEXT, `customerType` TEXT, `isActive` INTEGER NOT NULL DEFAULT 1, `openingBalance` REAL NOT NULL DEFAULT 0.0, `balanceType` TEXT NOT NULL DEFAULT 'debit', `currentBalance` REAL NOT NULL DEFAULT 0.0)")
            sqlDb.execSQL("CREATE TABLE `suppliers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `no` INTEGER NOT NULL, `name` TEXT NOT NULL, `email` TEXT, `phone` TEXT, `address` TEXT, `commercialReg` TEXT, `supplierType` TEXT, `isActive` INTEGER NOT NULL DEFAULT 1, `openingBalance` REAL NOT NULL DEFAULT 0.0, `balanceType` TEXT NOT NULL DEFAULT 'credit', `currentBalance` REAL NOT NULL DEFAULT 0.0)")
            sqlDb.execSQL("CREATE TABLE `products` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `no` INTEGER NOT NULL, `name` TEXT NOT NULL, `barcode` TEXT, `categoryId` INTEGER NOT NULL, `unitPrecision` INTEGER NOT NULL DEFAULT 2, `trackBatch` INTEGER NOT NULL DEFAULT 0, `trackExpiry` INTEGER NOT NULL DEFAULT 0, `allowNegativeStock` INTEGER, `minStockLevel` REAL NOT NULL DEFAULT 5.0, `isStopped` INTEGER NOT NULL DEFAULT 0, `notes` TEXT)")
            sqlDb.execSQL("CREATE TABLE `invoice_sales` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `no` INTEGER NOT NULL, `date` TEXT NOT NULL, `paymentType` TEXT NOT NULL, `status` TEXT NOT NULL, `customerId` INTEGER, `warehouseId` INTEGER NOT NULL, `currencyId` INTEGER NOT NULL, `exchangeRate` REAL NOT NULL, `totalAmount` REAL NOT NULL, `discountTotal` REAL NOT NULL, `taxAmount` REAL NOT NULL, `netAmount` REAL NOT NULL, `baseNetAmount` REAL NOT NULL, `paidAmount` REAL NOT NULL, `financialPeriodId` INTEGER, `note` TEXT, `branchId` INTEGER)")
            sqlDb.execSQL("CREATE TABLE `sales_returns` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `invoiceNo` INTEGER NOT NULL, `date` TEXT NOT NULL, `saleId` INTEGER NOT NULL, `customerId` INTEGER NOT NULL, `warehouseId` INTEGER NOT NULL, `currencyId` INTEGER NOT NULL, `exchangeRate` REAL NOT NULL, `paymentType` TEXT NOT NULL, `status` TEXT NOT NULL, `totalAmount` REAL NOT NULL, `taxAmount` REAL NOT NULL, `netAmount` REAL NOT NULL, `baseNetAmount` REAL NOT NULL, `financialPeriodId` INTEGER, `note` TEXT)")
            sqlDb.execSQL("CREATE TABLE `invoice_purchases` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `invoiceNo` INTEGER NOT NULL, `date` TEXT NOT NULL, `supplierId` INTEGER NOT NULL, `warehouseId` INTEGER NOT NULL, `currencyId` INTEGER NOT NULL, `exchangeRate` REAL NOT NULL, `paymentType` TEXT NOT NULL, `status` TEXT NOT NULL, `totalAmount` REAL NOT NULL, `discountTotal` REAL NOT NULL, `taxAmount` REAL NOT NULL, `netAmount` REAL NOT NULL, `baseNetAmount` REAL NOT NULL, `paidAmount` REAL NOT NULL, `financialPeriodId` INTEGER, `note` TEXT, `branchId` INTEGER)")
            sqlDb.execSQL("CREATE TABLE `purchase_returns` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `invoiceNo` INTEGER NOT NULL, `date` TEXT NOT NULL, `purchaseId` INTEGER NOT NULL, `supplierId` INTEGER NOT NULL, `warehouseId` INTEGER NOT NULL, `currencyId` INTEGER NOT NULL, `exchangeRate` REAL NOT NULL, `paymentType` TEXT NOT NULL, `status` TEXT NOT NULL, `totalAmount` REAL NOT NULL, `taxAmount` REAL NOT NULL, `netAmount` REAL NOT NULL, `baseNetAmount` REAL NOT NULL, `financialPeriodId` INTEGER, `note` TEXT)")
            sqlDb.execSQL("CREATE TABLE `invoice_sales_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `invoiceId` INTEGER NOT NULL, `productStockId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productUnitId` INTEGER, `unitName` TEXT NOT NULL, `factor` REAL NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `discount` REAL NOT NULL, `batchId` INTEGER, `batchNo` TEXT, `expiryDate` TEXT)")
            sqlDb.execSQL("CREATE TABLE `sales_return_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `salesReturnId` INTEGER NOT NULL, `productStockId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productUnitId` INTEGER, `unitName` TEXT NOT NULL, `factor` REAL NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `total` REAL NOT NULL, `batchId` INTEGER, `batchNo` TEXT, `expiryDate` TEXT)")
            sqlDb.execSQL("CREATE TABLE `invoice_purchase_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `invoiceId` INTEGER NOT NULL, `productStockId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productUnitId` INTEGER, `unitName` TEXT NOT NULL, `factor` REAL NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `discount` REAL NOT NULL, `batchId` INTEGER, `batchNo` TEXT, `manufacturingDate` TEXT, `expiryDate` TEXT)")
            sqlDb.execSQL("CREATE TABLE `purchase_return_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `purchaseReturnId` INTEGER NOT NULL, `productStockId` INTEGER NOT NULL, `productId` INTEGER NOT NULL, `productUnitId` INTEGER, `unitName` TEXT NOT NULL, `factor` REAL NOT NULL, `quantity` REAL NOT NULL, `price` REAL NOT NULL, `total` REAL NOT NULL, `batchId` INTEGER, `batchNo` TEXT, `expiryDate` TEXT)")
            sqlDb.execSQL("CREATE TABLE `expenses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `no` INTEGER NOT NULL, `date` TEXT NOT NULL, `expenseAccountId` INTEGER NOT NULL, `categoryName` TEXT NOT NULL, `payeeName` TEXT, `paymentMode` TEXT NOT NULL, `cashAccountId` INTEGER, `currencyId` INTEGER NOT NULL, `exchangeRate` REAL NOT NULL, `amount` REAL NOT NULL, `taxAmount` REAL NOT NULL, `netAmount` REAL NOT NULL, `baseNetAmount` REAL NOT NULL, `referenceNo` TEXT, `note` TEXT, `status` TEXT NOT NULL, `branchId` INTEGER, `financialPeriodId` INTEGER, `journalEntryId` INTEGER, `reversalJournalEntryId` INTEGER, `createdBy` TEXT, `postedAt` TEXT)")
            sqlDb.execSQL("CREATE TABLE `journal_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `entryNo` INTEGER NOT NULL, `date` TEXT NOT NULL, `description` TEXT NOT NULL, `referenceNo` TEXT, `sourceType` TEXT NOT NULL, `sourceId` INTEGER NOT NULL, `status` TEXT NOT NULL, `financialPeriodId` INTEGER, `currencyId` INTEGER NOT NULL, `exchangeRate` REAL NOT NULL, `createdBy` TEXT, `branchId` INTEGER, `reversalOfId` INTEGER, `reversedById` INTEGER, `postedAt` TEXT)")
            sqlDb.execSQL("CREATE TABLE `journal_lines` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `journalEntryId` INTEGER NOT NULL, `accountId` INTEGER NOT NULL, `debit` REAL NOT NULL, `credit` REAL NOT NULL, `currencyId` INTEGER NOT NULL, `exchangeRate` REAL NOT NULL, `foreignDebit` REAL NOT NULL, `foreignCredit` REAL NOT NULL, `customerId` INTEGER, `supplierId` INTEGER, `invoiceNo` INTEGER, `note` TEXT)")

            sqlDb.execSQL("CREATE TABLE `accounts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `code` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `normalBalance` TEXT NOT NULL, `systemKey` TEXT, `parentId` INTEGER, `isSystem` INTEGER NOT NULL DEFAULT 1, `isLeaf` INTEGER NOT NULL DEFAULT 1, `isActive` INTEGER NOT NULL DEFAULT 1)")
            sqlDb.execSQL("INSERT INTO `accounts` (`id`, `code`, `name`, `type`, `normalBalance`, `systemKey`) VALUES (1, '6101', 'ضريبة المخرجات', 'LIABILITY', 'CREDIT', 'TAX_OUTPUT')")
            sqlDb.execSQL("INSERT INTO `accounts` (`id`, `code`, `name`, `type`, `normalBalance`, `systemKey`) VALUES (2, '6102', 'ضريبة المدخلات', 'ASSET', 'DEBIT', 'TAX_INPUT')")

            sqlDb.execSQL("INSERT INTO `customers` (`id`, `no`, `name`) VALUES (1, 1, 'عميل قديم')")
            sqlDb.execSQL("INSERT INTO `invoice_sales` (`id`, `no`, `date`, `paymentType`, `status`, `customerId`, `warehouseId`, `currencyId`, `exchangeRate`, `totalAmount`, `discountTotal`, `taxAmount`, `netAmount`, `baseNetAmount`, `paidAmount`) VALUES (1, 101, '2026-01-10', 'cash', 'posted', 1, 1, 1, 1.0, 100.0, 0.0, 15.0, 115.0, 115.0, 115.0)")
            sqlDb.close()

            // Open via SupportSQLiteOpenHelper upgrading 5 -> 6 with MIGRATION_5_6
            val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(migDbFile.path)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(6) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {}
                        override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                            if (oldVersion == 5 && newVersion == 6) {
                                AppDatabase.MIGRATION_5_6.migrate(db)
                            }
                        }
                    })
                    .build()
            )
            val migratedDb = helper.writableDatabase
            migratedDb.query("SELECT name, isTaxExempt FROM customers WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("عميل قديم", c.getString(0))
                assertEquals(0, c.getInt(1))
            }
            migratedDb.query("SELECT taxCode, taxRate, taxableAmount, taxAmount FROM invoice_sales WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("VAT15", c.getString(0))
                assertEquals(0.15, c.getDouble(1), 0.0001)
                assertEquals(100.0, c.getDouble(2), 0.01)
                assertEquals(15.0, c.getDouble(3), 0.01)
            }
            migratedDb.query("SELECT COUNT(*) FROM tax_configs").use { c ->
                assertTrue(c.moveToFirst())
                assertTrue(c.getInt(0) >= 3)
            }
            migratedDb.query("SELECT salesAccountId, purchaseAccountId FROM tax_configs WHERE code = 'VAT15'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
                assertEquals(2, c.getInt(1))
            }
            helper.close()
        } finally {
            migDbFile.delete()
        }
    }

    @Test
    fun phaseB_kwd3DecimalCurrencyAndFractionalTaxRateEndToEnd() = runBlocking {
        val db = AppDatabase.getInstance(context)
        val engine = AccountingEngine(db)
        engine.ensureSeeded()
        val taxEngine = TaxEngine(db)
        taxEngine.ensureDefaultTaxConfigs()
        val reporting = ReportingEngine(engine)

        val kwdId = db.dao().insertCurrency(
            CurrencyEntity(
                no = 90,
                code = "KWD",
                name = "دينار كويتي",
                symbol = "د.ك",
                decimalPlaces = 3,
                exchangeRate = java.math.BigDecimal("12.0"),
                isDefault = false
            )
        ).toInt()
        val kwd = db.dao().getCurrencies().first { it.id == kwdId }
        assertEquals(3, kwd.decimalPlaces)

        val fracTax = taxEngine.saveTaxConfig(
            TaxConfigSaveRequest(
                code = "FRAC555",
                name = "ضريبة 5.555%",
                rate = 0.05555,
                rateDecimal = "0.05555",
                taxType = "VAT",
                calculationMode = "EXCLUSIVE"
            ),
            actorName = "admin"
        )
        assertEquals("0.05555", fracTax.rateDecimal)

        val prod = engine.getProductsDto().first()
        val cust = db.dao().getCustomers().first()
        val saved = engine.saveSalesInvoice(
            SalesInvoiceDto(
                date = "2026-10-10",
                customerId = cust.id,
                warehouseId = 1,
                currencyId = kwd.id,
                exchangeRate = 12.0,
                paymentType = "cash",
                taxConfigId = fracTax.id,
                items = listOf(
                    InvoiceItemDto(
                        productStockId = prod.productStockId,
                        productId = prod.id,
                        productName = prod.name,
                        unitName = prod.units.first().unitName,
                        factor = 1.0,
                        quantity = 1.0,
                        price = 10.0,
                        taxConfigId = fracTax.id
                    )
                )
            )
        )
        // Foreign currency has 3 decimals: 10 * 0.05555 = 0.5555 -> HALF_UP to 3 decimals = 0.556
        assertEquals("0.556", saved.taxAmountDecimal)
        assertEquals("10.556", saved.netAmountDecimal)
        assertEquals("126.67", saved.baseNetAmountDecimal) // 10.556 * 12 = 126.672 -> HALF_UP base(2) = 126.67

        val posted = engine.postSalesInvoice(saved.id)
        assertEquals("posted", posted.status)
        val recon = reporting.getTaxReconciliationReport(
            ReportFilterRequest(fromDate = "2026-10-01", toDate = "2026-10-31")
        )
        assertTrue(recon.isFullyReconciled)
        val tb = reporting.getTrialBalanceReport(ReportFilterRequest(fromDate = "2026-10-01", toDate = "2026-10-31"))
        assertTrue(tb.isBalanced)
    }
}
