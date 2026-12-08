package com.example.data.server

import com.example.data.local.*
import com.example.data.network.*
import com.example.util.InventoryMath
import com.example.util.MoneyMath
import com.example.util.TaxMath
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/**
 * Unified Phase 4 Reporting & Analytics Engine for Local Mode (Room).
 * Single source of truth for Financial Statements, Operational Reports, Tax Reports,
 * 4-Way Tax Reconciliation, and Dashboard Analytics using BigDecimal precision.
 */
class ReportingEngine(private val engine: AccountingEngine) {
    private val dao: AccountingDao get() = engine.dao

    private val isoDateRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    private fun validateDateStr(value: String?, fieldLabel: String): String? {
        val clean = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!isoDateRegex.matches(clean)) {
            throw IllegalArgumentException("صيغة $fieldLabel غير صالحة (المطلوب YYYY-MM-DD)")
        }
        return clean
    }

    private suspend fun normalizeFilter(raw: ReportFilterRequest): ReportFilterRequest {
        var from = validateDateStr(raw.fromDate, "تاريخ البداية")
        var to = validateDateStr(raw.toDate, "تاريخ النهاية")
        val cFrom = validateDateStr(raw.compareFromDate, "تاريخ بداية المقارنة")
        val cTo = validateDateStr(raw.compareToDate, "تاريخ نهاية المقارنة")

        if (raw.periodId != null && (from == null || to == null)) {
            val period = dao.getFinancialPeriodById(raw.periodId)
                ?: throw IllegalArgumentException("الفترة المالية المحددة غير موجودة")
            if (from == null) from = period.startDate
            if (to == null) to = period.endDate
        }
        if (from != null && to != null && from > to) {
            throw IllegalArgumentException("تاريخ البداية يجب أن يكون قبل أو مساوياً لتاريخ النهاية")
        }
        if (cFrom != null && cTo != null && cFrom > cTo) {
            throw IllegalArgumentException("تاريخ بداية المقارنة يجب أن يكون قبل أو مساوياً لتاريخ نهايتها")
        }

        val page = raw.page.coerceAtLeast(1)
        val pageSize = raw.pageSize.coerceIn(1, 500)
        return raw.copy(
            fromDate = from,
            toDate = to,
            compareFromDate = cFrom,
            compareToDate = cTo,
            page = page,
            pageSize = pageSize,
            search = raw.search?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    private suspend fun buildBranchContext(
        branchId: Int?,
        warehouseId: Int?
    ): BranchContext {
        val resolver = BranchResolver.load(dao)
        val allowedWarehouseIds: Set<Int>? = when {
            warehouseId != null -> setOf(warehouseId)
            branchId != null -> resolver.warehouses.values
                .filter { it.branchId == branchId }
                .map { it.id }
                .toSet()
            else -> null
        }
        return BranchContext(branchId, warehouseId, resolver, allowedWarehouseIds)
    }

    private data class BranchContext(
        val branchId: Int?,
        val warehouseId: Int?,
        val resolver: BranchResolver,
        val allowedWarehouseIds: Set<Int>?
    ) {
        val warehouses: Map<Int, WarehouseEntity> get() = resolver.warehouses

        fun resolveDocBranch(docBranchId: Int?, docWarehouseId: Int? = null): Int? =
            resolver.resolveDocumentBranch(docBranchId, docWarehouseId)

        fun matchesBranch(docBranchId: Int?, docWarehouseId: Int? = null): Boolean =
            resolver.matchesBranchFilter(branchId, warehouseId, docBranchId, docWarehouseId)
    }

    private fun <T> paginate(list: List<T>, page: Int, pageSize: Int): List<T> {
        val fromIdx = ((page - 1) * pageSize).coerceAtLeast(0)
        if (fromIdx >= list.size) return emptyList()
        val toIdx = (fromIdx + pageSize).coerceAtMost(list.size)
        return list.subList(fromIdx, toIdx)
    }

    private fun toBaseDocAmount(foreignAmount: Double, fxRate: Double): Double =
        MoneyMath.toBase(foreignAmount, fxRate)

    private fun toBaseBdExact(foreignAmount: Double, fxRate: Double): BigDecimal {
        val rate = if (fxRate <= 0.0 || fxRate.isNaN() || fxRate.isInfinite()) BigDecimal.ONE else MoneyMath.bdExact(fxRate)
        return MoneyMath.bdExact(foreignAmount).multiply(rate)
    }

    private fun round2(value: BigDecimal): Double = MoneyMath.round2Double(value)

    private fun fmtDec(value: BigDecimal): String = MoneyMath.formatDecimal(value)

    private fun isExactZeroBd(value: BigDecimal): Boolean = MoneyMath.isExactZero(value)

    private fun isZeroRounded2Bd(value: BigDecimal): Boolean = MoneyMath.isZero2(value)

    private fun invoiceEffectiveTaxableForeign(
        totalAmount: Double,
        discountTotal: Double,
        taxableAmount: Double,
        isTaxInclusive: Boolean
    ): Double {
        return if (taxableAmount > 0.0 || isTaxInclusive) {
            taxableAmount.coerceAtLeast(0.0)
        } else {
            MoneyMath.subtract(totalAmount, discountTotal).coerceAtLeast(0.0)
        }
    }

    private data class TbExactAccTotals(
        val openDebit: BigDecimal,
        val openCredit: BigDecimal,
        val periodDebit: BigDecimal,
        val periodCredit: BigDecimal,
        val closeDebit: BigDecimal,
        val closeCredit: BigDecimal
    )

    private data class TrialBalanceInternalResult(
        val dto: TrialBalanceReportDto,
        val exactByAccountId: Map<Int, TbExactAccTotals>
    )

    // ==================== 1. TRIAL BALANCE ====================

    suspend fun getTrialBalanceReport(rawFilter: ReportFilterRequest): TrialBalanceReportDto =
        computeTrialBalanceInternal(normalizeFilter(rawFilter)).dto

    private suspend fun computeTrialBalanceInternal(
        filter: ReportFilterRequest,
        preloadedResolver: BranchResolver? = null
    ): TrialBalanceInternalResult {
        val accounts = dao.getAccounts().filter { it.isLeaf }.sortedBy { it.code }
        val postedJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
        val jesById = if (filter.branchId != null) {
            val resolver = preloadedResolver ?: BranchResolver.load(dao)
            val resolved = resolver.resolveJournalEntries(postedJes)
            postedJes.filter { resolved[it.id]?.effectiveBranchId == filter.branchId }.associateBy { it.id }
        } else {
            postedJes.associateBy { it.id }
        }

        val allLines = dao.getAllJournalLines()
        val openDebitMap = HashMap<Int, BigDecimal>()
        val openCreditMap = HashMap<Int, BigDecimal>()
        val perDebitMap = HashMap<Int, BigDecimal>()
        val perCreditMap = HashMap<Int, BigDecimal>()

        for (line in allLines) {
            val je = jesById[line.journalEntryId] ?: continue
            val d = MoneyMath.bdExact(line.debit)
            val c = MoneyMath.bdExact(line.credit)
            if (filter.fromDate != null && je.date < filter.fromDate) {
                openDebitMap[line.accountId] = (openDebitMap[line.accountId] ?: BigDecimal.ZERO).add(d)
                openCreditMap[line.accountId] = (openCreditMap[line.accountId] ?: BigDecimal.ZERO).add(c)
            } else if ((filter.fromDate == null || je.date >= filter.fromDate) &&
                (filter.toDate == null || je.date <= filter.toDate)
            ) {
                perDebitMap[line.accountId] = (perDebitMap[line.accountId] ?: BigDecimal.ZERO).add(d)
                perCreditMap[line.accountId] = (perCreditMap[line.accountId] ?: BigDecimal.ZERO).add(c)
            }
        }

        val rows = mutableListOf<TrialBalanceRowDto>()
        val exactByAccountId = HashMap<Int, TbExactAccTotals>()
        var totOpenD = BigDecimal.ZERO
        var totOpenC = BigDecimal.ZERO
        var totPerD = BigDecimal.ZERO
        var totPerC = BigDecimal.ZERO
        var totCloseD = BigDecimal.ZERO
        var totCloseC = BigDecimal.ZERO

        for (acc in accounts) {
            if (filter.accountId != null && acc.id != filter.accountId) continue
            if (filter.search != null) {
                val q = filter.search.lowercase()
                if (!acc.name.lowercase().contains(q) && !acc.code.lowercase().contains(q)) continue
            }

            val oD = openDebitMap[acc.id] ?: BigDecimal.ZERO
            val oC = openCreditMap[acc.id] ?: BigDecimal.ZERO
            val oNet = oD.subtract(oC)
            val openDebit = if (oNet > BigDecimal.ZERO) oNet else BigDecimal.ZERO
            val openCredit = if (oNet < BigDecimal.ZERO) oNet.abs() else BigDecimal.ZERO

            val pD = perDebitMap[acc.id] ?: BigDecimal.ZERO
            val pC = perCreditMap[acc.id] ?: BigDecimal.ZERO

            val closeNet = oNet.add(pD).subtract(pC)
            val closeDebit = if (closeNet > BigDecimal.ZERO) closeNet else BigDecimal.ZERO
            val closeCredit = if (closeNet < BigDecimal.ZERO) closeNet.abs() else BigDecimal.ZERO

            val isAllZero = isExactZeroBd(openDebit) &&
                isExactZeroBd(openCredit) &&
                isExactZeroBd(pD) &&
                isExactZeroBd(pC) &&
                isExactZeroBd(closeDebit) &&
                isExactZeroBd(closeCredit)

            exactByAccountId[acc.id] = TbExactAccTotals(
                openDebit = openDebit,
                openCredit = openCredit,
                periodDebit = pD,
                periodCredit = pC,
                closeDebit = closeDebit,
                closeCredit = closeCredit
            )

            if (isAllZero && !filter.includeZeroBalances) continue

            totOpenD = totOpenD.add(openDebit)
            totOpenC = totOpenC.add(openCredit)
            totPerD = totPerD.add(pD)
            totPerC = totPerC.add(pC)
            totCloseD = totCloseD.add(closeDebit)
            totCloseC = totCloseC.add(closeCredit)

            rows += TrialBalanceRowDto(
                accountId = acc.id,
                code = acc.code,
                name = acc.name,
                type = acc.type,
                normalBalance = acc.normalBalance,
                openingDebit = round2(openDebit),
                openingCredit = round2(openCredit),
                periodDebit = round2(pD),
                periodCredit = round2(pC),
                closingDebit = round2(closeDebit),
                closingCredit = round2(closeCredit),
                openingDebitDecimal = fmtDec(openDebit),
                openingCreditDecimal = fmtDec(openCredit),
                periodDebitDecimal = fmtDec(pD),
                periodCreditDecimal = fmtDec(pC),
                closingDebitDecimal = fmtDec(closeDebit),
                closingCreditDecimal = fmtDec(closeCredit)
            )
        }

        val diffExact = totCloseD.subtract(totCloseC)
        val dto = TrialBalanceReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            branchId = filter.branchId,
            accountId = filter.accountId,
            rows = rows,
            totalOpeningDebit = round2(totOpenD),
            totalOpeningCredit = round2(totOpenC),
            totalPeriodDebit = round2(totPerD),
            totalPeriodCredit = round2(totPerC),
            totalClosingDebit = round2(totCloseD),
            totalClosingCredit = round2(totCloseC),
            difference = round2(diffExact),
            isBalanced = isExactZeroBd(diffExact),
            totalOpeningDebitDecimal = fmtDec(totOpenD),
            totalOpeningCreditDecimal = fmtDec(totOpenC),
            totalPeriodDebitDecimal = fmtDec(totPerD),
            totalPeriodCreditDecimal = fmtDec(totPerC),
            totalClosingDebitDecimal = fmtDec(totCloseD),
            totalClosingCreditDecimal = fmtDec(totCloseC),
            differenceDecimal = fmtDec(diffExact)
        )
        return TrialBalanceInternalResult(dto = dto, exactByAccountId = exactByAccountId)
    }

    // ==================== 2. GENERAL LEDGER ====================

    suspend fun getGeneralLedgerReport(rawFilter: ReportFilterRequest): GeneralLedgerReportDto {
        val filter = normalizeFilter(rawFilter)
        val accountId = filter.accountId
            ?: throw IllegalArgumentException("يرجى تحديد الحساب لعرض دفتر الأستاذ العام")
        val allAccounts = dao.getAccounts()
        val acc = allAccounts.firstOrNull { it.id == accountId }
            ?: throw IllegalArgumentException("الحساب المحدد غير موجود")
        val byId = allAccounts.associateBy { it.id }

        val postedJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
        val resolvedMap = BranchResolver.load(dao).resolveJournalEntries(postedJes)
        val entriesById = postedJes
            .filter { filter.branchId == null || resolvedMap[it.id]?.effectiveBranchId == filter.branchId }
            .associateBy { it.id }

        val accLines = dao.getJournalLinesByAccount(accountId)
            .mapNotNull { line -> entriesById[line.journalEntryId]?.let { je -> line to je } }
            .sortedWith(compareBy({ it.second.date }, { it.second.entryNo }, { it.second.id }, { it.first.id }))

        var openingBalBd = BigDecimal.ZERO
        for ((line, je) in accLines) {
            if (filter.fromDate != null && je.date < filter.fromDate) {
                val lDebit = MoneyMath.bdExact(line.debit)
                val lCredit = MoneyMath.bdExact(line.credit)
                val delta = if (acc.normalBalance == "DEBIT") {
                    lDebit.subtract(lCredit)
                } else {
                    lCredit.subtract(lDebit)
                }
                openingBalBd = openingBalBd.add(delta)
            }
        }

        var runningBd = openingBalBd
        var totDBd = BigDecimal.ZERO
        var totCBd = BigDecimal.ZERO
        val periodRows = mutableListOf<GeneralLedgerRowDto>()
        for ((line, je) in accLines) {
            if (filter.fromDate != null && je.date < filter.fromDate) continue
            if (filter.toDate != null && je.date > filter.toDate) continue
            if (filter.search != null) {
                val q = filter.search.lowercase()
                val match = je.description.lowercase().contains(q) ||
                    (je.referenceNo?.lowercase()?.contains(q) == true) ||
                    (line.note?.lowercase()?.contains(q) == true) ||
                    je.entryNo.toString().contains(q)
                if (!match) continue
            }

            val lDebit = MoneyMath.bdExact(line.debit)
            val lCredit = MoneyMath.bdExact(line.credit)
            totDBd = totDBd.add(lDebit)
            totCBd = totCBd.add(lCredit)
            val delta = if (acc.normalBalance == "DEBIT") {
                lDebit.subtract(lCredit)
            } else {
                lCredit.subtract(lDebit)
            }
            runningBd = runningBd.add(delta)
            val effectiveBranch = resolvedMap[je.id]?.effectiveBranchId
            periodRows += GeneralLedgerRowDto(
                lineId = line.id,
                journalEntryId = je.id,
                entryNo = if (je.entryNo > 0) je.entryNo else je.id,
                date = je.date,
                description = je.description,
                referenceNo = je.referenceNo,
                sourceType = je.sourceType,
                sourceId = je.sourceId,
                invoiceNo = line.invoiceNo,
                branchId = effectiveBranch,
                debit = round2(lDebit),
                credit = round2(lCredit),
                runningBalance = round2(runningBd),
                createdBy = je.createdBy,
                note = line.note,
                debitDecimal = fmtDec(lDebit),
                creditDecimal = fmtDec(lCredit),
                runningBalanceDecimal = fmtDec(runningBd)
            )
        }

        val accDto = AccountDto(
            id = acc.id,
            code = acc.code,
            name = acc.name,
            type = acc.type,
            normalBalance = acc.normalBalance,
            systemKey = acc.systemKey,
            parentId = acc.parentId,
            parentName = acc.parentId?.let { byId[it]?.name },
            isSystem = acc.isSystem,
            isLeaf = acc.isLeaf,
            isActive = acc.isActive,
            debitTotal = round2(totDBd),
            creditTotal = round2(totCBd),
            balance = round2(runningBd),
            debitTotalDecimal = fmtDec(totDBd),
            creditTotalDecimal = fmtDec(totCBd),
            balanceDecimal = fmtDec(runningBd)
        )

        return GeneralLedgerReportDto(
            account = accDto,
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            openingBalance = round2(openingBalBd),
            totalDebit = round2(totDBd),
            totalCredit = round2(totCBd),
            closingBalance = round2(runningBd),
            totalRows = periodRows.size,
            page = filter.page,
            pageSize = filter.pageSize,
            rows = paginate(periodRows, filter.page, filter.pageSize),
            openingBalanceDecimal = fmtDec(openingBalBd),
            totalDebitDecimal = fmtDec(totDBd),
            totalCreditDecimal = fmtDec(totCBd),
            closingBalanceDecimal = fmtDec(runningBd)
        )
    }

    // ==================== 3. PROFIT & LOSS (INCOME STATEMENT) ====================

    private data class PnLComputation(
        val grossRevenue: Double,
        val salesReturns: Double,
        val salesDiscounts: Double,
        val netSales: Double,
        val cogs: Double,
        val grossProfit: Double,
        val operatingExpenses: Double,
        val otherIncome: Double,
        val otherExpenses: Double,
        val netProfit: Double,
        val revenueLines: List<StatementLineItemDto>,
        val cogsLines: List<StatementLineItemDto>,
        val operatingExpenseLines: List<StatementLineItemDto>,
        val otherIncomeLines: List<StatementLineItemDto>,
        val otherExpenseLines: List<StatementLineItemDto>
    )

    private suspend fun computePnLWindow(
        fromDate: String?,
        toDate: String?,
        branchId: Int?,
        includeZeroBalances: Boolean
    ): PnLComputation {
        val accounts = dao.getAccounts().filter { it.isLeaf && (it.type == "REVENUE" || it.type == "EXPENSE") }.sortedBy { it.code }
        val postedJes = dao.getJournalEntries().filter {
            (it.status == "posted" || it.status == "reversed") && it.sourceType != "YEAR_CLOSING"
        }
        val resolvedMap = if (branchId != null) BranchResolver.load(dao).resolveJournalEntries(postedJes) else emptyMap()
        val eligibleJes = postedJes.filter { je ->
            (branchId == null || resolvedMap[je.id]?.effectiveBranchId == branchId) &&
                (fromDate == null || je.date >= fromDate) &&
                (toDate == null || je.date <= toDate)
        }.map { it.id }.toSet()

        val lines = dao.getAllJournalLines().filter { it.journalEntryId in eligibleJes }
        val debitByAcc = HashMap<Int, Double>()
        val creditByAcc = HashMap<Int, Double>()
        for (l in lines) {
            debitByAcc[l.accountId] = MoneyMath.add(debitByAcc[l.accountId] ?: 0.0, l.debit)
            creditByAcc[l.accountId] = MoneyMath.add(creditByAcc[l.accountId] ?: 0.0, l.credit)
        }

        var grossRev = 0.0
        var sReturns = 0.0
        var sDiscounts = 0.0
        var otherInc = 0.0
        var cogs = 0.0
        var opEx = 0.0
        var otherEx = 0.0

        val revLines = mutableListOf<StatementLineItemDto>()
        val cogsLines = mutableListOf<StatementLineItemDto>()
        val opExLines = mutableListOf<StatementLineItemDto>()
        val otherIncLines = mutableListOf<StatementLineItemDto>()
        val otherExLines = mutableListOf<StatementLineItemDto>()

        for (acc in accounts) {
            val d = debitByAcc[acc.id] ?: 0.0
            val c = creditByAcc[acc.id] ?: 0.0
            if (acc.type == "REVENUE") {
                val creditNet = MoneyMath.subtract(c, d) // negative if contra-revenue
                val debitNet = MoneyMath.subtract(d, c)
                val nonZero = !MoneyMath.isZero(creditNet)
                when {
                    acc.systemKey == "SALES_RETURN" || acc.code == "3102" -> {
                        sReturns = MoneyMath.add(sReturns, debitNet)
                        if (nonZero || includeZeroBalances) {
                            revLines += StatementLineItemDto(acc.code, acc.name, -debitNet, section = "REVENUE_CONTRA")
                        }
                    }
                    acc.code == "3103" -> {
                        sDiscounts = MoneyMath.add(sDiscounts, debitNet)
                        if (nonZero || includeZeroBalances) {
                            revLines += StatementLineItemDto(acc.code, acc.name, -debitNet, section = "REVENUE_CONTRA")
                        }
                    }
                    acc.systemKey == "REVENUE" || acc.code.startsWith("31") -> {
                        grossRev = MoneyMath.add(grossRev, creditNet)
                        if (nonZero || includeZeroBalances) {
                            revLines += StatementLineItemDto(acc.code, acc.name, creditNet, section = "REVENUE")
                        }
                    }
                    else -> {
                        otherInc = MoneyMath.add(otherInc, creditNet)
                        if (nonZero || includeZeroBalances) {
                            otherIncLines += StatementLineItemDto(acc.code, acc.name, creditNet, section = "OTHER_INCOME")
                        }
                    }
                }
            } else {
                // EXPENSE
                val debitNet = MoneyMath.subtract(d, c)
                val nonZero = !MoneyMath.isZero(debitNet)
                when {
                    acc.systemKey in setOf("COGS", "PURCHASES", "PURCHASE_RETURN") || acc.code in setOf("4101", "4102", "4103", "4104") -> {
                        cogs = MoneyMath.add(cogs, debitNet)
                        if (nonZero || includeZeroBalances) {
                            cogsLines += StatementLineItemDto(acc.code, acc.name, debitNet, section = "COGS")
                        }
                    }
                    acc.systemKey in setOf("ADJUSTMENT", "FX_LOSS", "FX_GAIN") -> {
                        if (acc.systemKey == "FX_GAIN" || debitNet < 0.0 && acc.systemKey != "ADJUSTMENT") {
                            otherInc = MoneyMath.add(otherInc, -debitNet)
                            if (nonZero || includeZeroBalances) {
                                otherIncLines += StatementLineItemDto(acc.code, acc.name, -debitNet, section = "OTHER_INCOME")
                            }
                        } else {
                            otherEx = MoneyMath.add(otherEx, debitNet)
                            if (nonZero || includeZeroBalances) {
                                otherExLines += StatementLineItemDto(acc.code, acc.name, debitNet, section = "OTHER_EXPENSE")
                            }
                        }
                    }
                    else -> {
                        opEx = MoneyMath.add(opEx, debitNet)
                        if (nonZero || includeZeroBalances) {
                            opExLines += StatementLineItemDto(acc.code, acc.name, debitNet, section = "OPERATING_EXPENSE")
                        }
                    }
                }
            }
        }

        val netSales = MoneyMath.subtract(MoneyMath.subtract(grossRev, sReturns), sDiscounts)
        val grossProfit = MoneyMath.subtract(netSales, cogs)
        val netProfit = MoneyMath.subtract(
            MoneyMath.add(MoneyMath.subtract(grossProfit, opEx), otherInc),
            otherEx
        )

        return PnLComputation(
            grossRevenue = grossRev,
            salesReturns = sReturns,
            salesDiscounts = sDiscounts,
            netSales = netSales,
            cogs = cogs,
            grossProfit = grossProfit,
            operatingExpenses = opEx,
            otherIncome = otherInc,
            otherExpenses = otherEx,
            netProfit = netProfit,
            revenueLines = revLines,
            cogsLines = cogsLines,
            operatingExpenseLines = opExLines,
            otherIncomeLines = otherIncLines,
            otherExpenseLines = otherExLines
        )
    }

    suspend fun getProfitAndLossReport(rawFilter: ReportFilterRequest): ProfitAndLossReportDto {
        val filter = normalizeFilter(rawFilter)
        val cur = computePnLWindow(filter.fromDate, filter.toDate, filter.branchId, filter.includeZeroBalances)
        val hasCompare = filter.compareFromDate != null || filter.compareToDate != null
        val prev = if (hasCompare) {
            computePnLWindow(filter.compareFromDate, filter.compareToDate, filter.branchId, true)
        } else null

        fun mergeComparison(
            curLines: List<StatementLineItemDto>,
            prevLines: List<StatementLineItemDto>?
        ): List<StatementLineItemDto> {
            if (prevLines == null) return curLines
            val prevByCode = prevLines.associateBy { it.code }
            return curLines.map { line ->
                val pAmt = prevByCode[line.code]?.amount ?: 0.0
                val delta = TaxMath.comparePeriodAmounts(line.amount, pAmt)
                line.copy(
                    comparisonAmount = delta.previous,
                    difference = delta.difference,
                    percentChange = delta.percentChange
                )
            }
        }

        val comparisons = if (prev != null) {
            listOf(
                Triple("grossRevenue", "إجمالي الإيرادات", cur.grossRevenue to prev.grossRevenue),
                Triple("netSales", "صافي المبيعات", cur.netSales to prev.netSales),
                Triple("cogs", "تكلفة البضاعة المباعة", cur.cogs to prev.cogs),
                Triple("grossProfit", "مجمل الربح", cur.grossProfit to prev.grossProfit),
                Triple("operatingExpenses", "المصاريف التشغيلية", cur.operatingExpenses to prev.operatingExpenses),
                Triple("netProfit", "صافي الربح / الخسارة", cur.netProfit to prev.netProfit)
            ).map { (key, label, pair) ->
                val d = TaxMath.comparePeriodAmounts(pair.first, pair.second)
                PeriodComparisonMetricDto(key, label, d.current, d.previous, d.difference, d.percentChange)
            }
        } else emptyList()

        return ProfitAndLossReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            compareFromDate = filter.compareFromDate,
            compareToDate = filter.compareToDate,
            branchId = filter.branchId,
            grossRevenue = cur.grossRevenue,
            salesReturns = cur.salesReturns,
            salesDiscounts = cur.salesDiscounts,
            netSales = cur.netSales,
            cogs = cur.cogs,
            grossProfit = cur.grossProfit,
            operatingExpenses = cur.operatingExpenses,
            otherIncome = cur.otherIncome,
            otherExpenses = cur.otherExpenses,
            netProfit = cur.netProfit,
            revenueLines = mergeComparison(cur.revenueLines, prev?.revenueLines),
            cogsLines = mergeComparison(cur.cogsLines, prev?.cogsLines),
            operatingExpenseLines = mergeComparison(cur.operatingExpenseLines, prev?.operatingExpenseLines),
            otherIncomeLines = mergeComparison(cur.otherIncomeLines, prev?.otherIncomeLines),
            otherExpenseLines = mergeComparison(cur.otherExpenseLines, prev?.otherExpenseLines),
            comparison = comparisons
        )
    }

    // ==================== 4. BALANCE SHEET ====================

    suspend fun getBalanceSheetReport(rawFilter: ReportFilterRequest): BalanceSheetReportDto {
        val filter = normalizeFilter(rawFilter)
        val asOf = filter.toDate ?: engine.today()
        val accounts = dao.getAccounts().filter { it.isLeaf }.sortedBy { it.code }
        val postedJes = dao.getJournalEntries().filter {
            (it.status == "posted" || it.status == "reversed") && it.date <= asOf
        }
        val resolvedMap = if (filter.branchId != null) BranchResolver.load(dao).resolveJournalEntries(postedJes) else emptyMap()
        val eligibleJeIds = postedJes
            .filter { filter.branchId == null || resolvedMap[it.id]?.effectiveBranchId == filter.branchId }
            .map { it.id }
            .toSet()

        val allLines = dao.getAllJournalLines().filter { it.journalEntryId in eligibleJeIds }
        val debitByAcc = HashMap<Int, Double>()
        val creditByAcc = HashMap<Int, Double>()
        for (l in allLines) {
            debitByAcc[l.accountId] = MoneyMath.add(debitByAcc[l.accountId] ?: 0.0, l.debit)
            creditByAcc[l.accountId] = MoneyMath.add(creditByAcc[l.accountId] ?: 0.0, l.credit)
        }

        val currentAssets = mutableListOf<StatementLineItemDto>()
        val nonCurrentAssets = mutableListOf<StatementLineItemDto>()
        val currentLiabilities = mutableListOf<StatementLineItemDto>()
        val nonCurrentLiabilities = mutableListOf<StatementLineItemDto>()
        val equityLines = mutableListOf<StatementLineItemDto>()

        var totCurAssets = 0.0
        var totNonCurAssets = 0.0
        var totCurLiab = 0.0
        var totNonCurLiab = 0.0
        var totEqAccounts = 0.0
        var retainedEarnings = 0.0
        var unclosedRev = 0.0
        var unclosedExp = 0.0

        for (acc in accounts) {
            val d = debitByAcc[acc.id] ?: 0.0
            val c = creditByAcc[acc.id] ?: 0.0
            when (acc.type) {
                "ASSET" -> {
                    val bal = MoneyMath.subtract(d, c)
                    val isNonCurrent = acc.code.startsWith("12") || acc.code.startsWith("13")
                    if (!MoneyMath.isZero(bal) || filter.includeZeroBalances) {
                        val item = StatementLineItemDto(acc.code, acc.name, bal, section = if (isNonCurrent) "NON_CURRENT_ASSET" else "CURRENT_ASSET")
                        if (isNonCurrent) nonCurrentAssets += item else currentAssets += item
                    }
                    if (isNonCurrent) totNonCurAssets = MoneyMath.add(totNonCurAssets, bal)
                    else totCurAssets = MoneyMath.add(totCurAssets, bal)
                }
                "LIABILITY" -> {
                    val bal = MoneyMath.subtract(c, d)
                    val isNonCurrent = acc.code.startsWith("22") || acc.code.startsWith("23")
                    if (!MoneyMath.isZero(bal) || filter.includeZeroBalances) {
                        val item = StatementLineItemDto(acc.code, acc.name, bal, section = if (isNonCurrent) "NON_CURRENT_LIABILITY" else "CURRENT_LIABILITY")
                        if (isNonCurrent) nonCurrentLiabilities += item else currentLiabilities += item
                    }
                    if (isNonCurrent) totNonCurLiab = MoneyMath.add(totNonCurLiab, bal)
                    else totCurLiab = MoneyMath.add(totCurLiab, bal)
                }
                "EQUITY" -> {
                    val bal = MoneyMath.subtract(c, d)
                    if (acc.code == "5102" || acc.systemKey == "RETAINED_EARNINGS") {
                        retainedEarnings = MoneyMath.add(retainedEarnings, bal)
                    }
                    if (!MoneyMath.isZero(bal) || filter.includeZeroBalances) {
                        equityLines += StatementLineItemDto(acc.code, acc.name, bal, section = "EQUITY")
                    }
                    totEqAccounts = MoneyMath.add(totEqAccounts, bal)
                }
                "REVENUE" -> {
                    unclosedRev = MoneyMath.add(unclosedRev, MoneyMath.subtract(c, d))
                }
                "EXPENSE" -> {
                    unclosedExp = MoneyMath.add(unclosedExp, MoneyMath.subtract(d, c))
                }
            }
        }

        val unclosedNetProfit = MoneyMath.subtract(unclosedRev, unclosedExp)
        val totalAssets = MoneyMath.add(totCurAssets, totNonCurAssets)
        val totalLiab = MoneyMath.add(totCurLiab, totNonCurLiab)
        val totalEquity = MoneyMath.add(totEqAccounts, unclosedNetProfit)
        val totalLiabAndEq = MoneyMath.add(totalLiab, totalEquity)
        val eqDiff = MoneyMath.subtract(totalAssets, totalLiabAndEq)

        return BalanceSheetReportDto(
            asOfDate = asOf,
            branchId = filter.branchId,
            currentAssets = currentAssets,
            nonCurrentAssets = nonCurrentAssets,
            totalCurrentAssets = totCurAssets,
            totalNonCurrentAssets = totNonCurAssets,
            totalAssets = totalAssets,
            currentLiabilities = currentLiabilities,
            nonCurrentLiabilities = nonCurrentLiabilities,
            totalCurrentLiabilities = totCurLiab,
            totalNonCurrentLiabilities = totNonCurLiab,
            totalLiabilities = totalLiab,
            equityLines = equityLines,
            retainedEarnings = retainedEarnings,
            unclosedNetProfit = unclosedNetProfit,
            totalEquity = totalEquity,
            totalLiabilitiesAndEquity = totalLiabAndEq,
            equationDifference = eqDiff,
            isBalanced = MoneyMath.isZero(eqDiff)
        )
    }

    // ==================== 5. CASH FLOW STATEMENT ====================

    suspend fun getCashFlowReport(rawFilter: ReportFilterRequest): CashFlowReportDto {
        val filter = normalizeFilter(rawFilter)
        val allAccounts = dao.getAccounts()
        val accById = allAccounts.associateBy { it.id }
        val cashAccountIds = allAccounts.filter {
            it.isLeaf && it.type == "ASSET" && (
                it.systemKey in setOf("CASH", "BANK") ||
                    it.code.startsWith("1101") ||
                    it.code.startsWith("1102")
                )
        }.map { it.id }.toSet()

        val postedJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
        val resolvedMap = if (filter.branchId != null) BranchResolver.load(dao).resolveJournalEntries(postedJes) else emptyMap()
        val branchJes = postedJes.filter { filter.branchId == null || resolvedMap[it.id]?.effectiveBranchId == filter.branchId }

        val linesByJe = dao.getAllJournalLines().groupBy { it.journalEntryId }

        var openingCash = 0.0
        var opIn = 0.0
        var opOut = 0.0
        var invIn = 0.0
        var invOut = 0.0
        var finIn = 0.0
        var finOut = 0.0
        var hasMixedSplits = false

        for (je in branchJes) {
            val jeLines = linesByJe[je.id].orEmpty()
            val cashLines = jeLines.filter { it.accountId in cashAccountIds }
            if (cashLines.isEmpty()) continue

            val cashDelta = MoneyMath.subtract(
                MoneyMath.sum(cashLines.map { it.debit }),
                MoneyMath.sum(cashLines.map { it.credit })
            )
            if (MoneyMath.isZero(cashDelta)) continue

            if (filter.fromDate != null && je.date < filter.fromDate) {
                openingCash = MoneyMath.add(openingCash, cashDelta)
                continue
            }
            if (filter.toDate != null && je.date > filter.toDate) continue

            val nonCashLines = jeLines.filter { it.accountId !in cashAccountIds }
            if (nonCashLines.isEmpty()) {
                if (cashDelta > 0) opIn = MoneyMath.add(opIn, cashDelta) else opOut = MoneyMath.add(opOut, abs(cashDelta))
                continue
            }

            var opWeight = 0.0
            var invWeight = 0.0
            var finWeight = 0.0
            for (nl in nonCashLines) {
                val acc = accById[nl.accountId]
                val mag = MoneyMath.add(nl.debit, nl.credit)
                when {
                    acc != null && acc.type == "ASSET" && (acc.code.startsWith("12") || acc.code.startsWith("13")) -> {
                        invWeight = MoneyMath.add(invWeight, mag)
                    }
                    acc != null && (acc.type == "EQUITY" || (acc.type == "LIABILITY" && acc.code.startsWith("22"))) -> {
                        finWeight = MoneyMath.add(finWeight, mag)
                    }
                    else -> opWeight = MoneyMath.add(opWeight, mag)
                }
            }

            val totalWeight = MoneyMath.add(MoneyMath.add(opWeight, invWeight), finWeight)
            val nonZeroBuckets = listOf(opWeight, invWeight, finWeight).count { MoneyMath.isPositive(it) }
            if (nonZeroBuckets > 1) hasMixedSplits = true

            if (!MoneyMath.isPositive(totalWeight)) {
                if (cashDelta > 0) opIn = MoneyMath.add(opIn, cashDelta) else opOut = MoneyMath.add(opOut, abs(cashDelta))
            } else {
                val absDelta = abs(cashDelta)
                val opPart = MoneyMath.round(absDelta * (opWeight / totalWeight))
                val invPart = MoneyMath.round(absDelta * (invWeight / totalWeight))
                val finPart = MoneyMath.subtract(absDelta, MoneyMath.add(opPart, invPart))
                if (cashDelta > 0) {
                    opIn = MoneyMath.add(opIn, opPart)
                    invIn = MoneyMath.add(invIn, invPart)
                    finIn = MoneyMath.add(finIn, finPart)
                } else {
                    opOut = MoneyMath.add(opOut, opPart)
                    invOut = MoneyMath.add(invOut, invPart)
                    finOut = MoneyMath.add(finOut, finPart)
                }
            }
        }

        val opNet = MoneyMath.subtract(opIn, opOut)
        val invNet = MoneyMath.subtract(invIn, invOut)
        val finNet = MoneyMath.subtract(finIn, finOut)
        val netChange = MoneyMath.add(MoneyMath.add(opNet, invNet), finNet)
        val closingCash = MoneyMath.add(openingCash, netChange)

        val actualGlClosing = run {
            var accBal = 0.0
            for (je in branchJes) {
                if (filter.toDate != null && je.date > filter.toDate) continue
                for (l in linesByJe[je.id].orEmpty()) {
                    if (l.accountId in cashAccountIds) {
                        accBal = MoneyMath.add(accBal, MoneyMath.subtract(l.debit, l.credit))
                    }
                }
            }
            accBal
        }

        return CashFlowReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            branchId = filter.branchId,
            openingCashBalance = openingCash,
            totalInflows = MoneyMath.add(MoneyMath.add(opIn, invIn), finIn),
            totalOutflows = MoneyMath.add(MoneyMath.add(opOut, invOut), finOut),
            operatingNet = opNet,
            investingNet = invNet,
            financingNet = finNet,
            netCashChange = netChange,
            closingCashBalance = closingCash,
            isReconciled = MoneyMath.areBalanced(closingCash, actualGlClosing),
            accountingNote = if (hasMixedSplits) {
                "القيود المركبة المصنفة ضمن أكثر من نشاط وزّعت نسبياً وفق أوزان الحسابات المقابلة لحسابات النقدية والبنك."
            } else {
                "التدفقات مشتقة بالكامل من قيود الأستاذ العام المرحلة المرتبطة بحسابات الصندوق والبنك."
            },
            rows = listOf(
                CashFlowActivityRowDto("OPERATING", "التدفقات النقدية من الأنشطة التشغيلية", opIn, opOut, opNet),
                CashFlowActivityRowDto("INVESTING", "التدفقات النقدية من الأنشطة الاستثمارية", invIn, invOut, invNet),
                CashFlowActivityRowDto("FINANCING", "التدفقات النقدية من الأنشطة التمويلية", finIn, finOut, finNet)
            )
        )
    }

    // ==================== 6. SALES REPORT ====================

    suspend fun getSalesReport(rawFilter: ReportFilterRequest): SalesReportDto {
        val filter = normalizeFilter(rawFilter)
        val bCtx = buildBranchContext(filter.branchId, filter.warehouseId)
        val customers = dao.getCustomers().associateBy { it.id }
        val branches = dao.getBranches().associateBy { it.id }
        val targetStatus = filter.status?.lowercase()?.takeIf { it.isNotBlank() } ?: "posted"

        val allItems = dao.getAllSalesInvoiceItems().groupBy { it.invoiceId }
        val allReturnItems = dao.getAllSalesReturnItems().groupBy { it.salesReturnId }
        val postedReturns = dao.getSalesReturns().filter { ret ->
            ret.status == "posted" &&
                (filter.fromDate == null || ret.date >= filter.fromDate) &&
                (filter.toDate == null || ret.date <= filter.toDate) &&
                bCtx.matchesBranch(null, ret.warehouseId)
        }
        val returnsBySaleId = postedReturns.groupBy { it.saleId }

        val filteredInvoices = dao.getSalesInvoices().filter { inv ->
            if (targetStatus != "all" && inv.status != targetStatus) return@filter false
            if (filter.fromDate != null && inv.date < filter.fromDate) return@filter false
            if (filter.toDate != null && inv.date > filter.toDate) return@filter false
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) return@filter false
            if (filter.customerId != null && inv.customerId != filter.customerId) return@filter false
            if (!filter.paymentMethod.isNullOrBlank() && !inv.paymentType.equals(filter.paymentMethod, ignoreCase = true)) return@filter false
            val invItems = allItems[inv.id].orEmpty()
            if (filter.taxConfigId != null && inv.taxConfigId != filter.taxConfigId && invItems.none { it.taxConfigId == filter.taxConfigId }) {
                return@filter false
            }
            if (filter.productId != null && invItems.none { it.productId == filter.productId }) return@filter false
            if (filter.search != null) {
                val q = filter.search.lowercase()
                val custName = inv.customerId?.let { customers[it]?.name }.orEmpty().lowercase()
                if (!inv.no.toString().contains(q) && !custName.contains(q) && !(inv.note?.lowercase()?.contains(q) == true)) {
                    return@filter false
                }
            }
            true
        }

        val rows = mutableListOf<SalesReportRowDto>()
        val byDateMap = linkedMapOf<String, MutableGroupAcc>()
        val byCustMap = linkedMapOf<String, MutableGroupAcc>()
        val byBranchMap = linkedMapOf<String, MutableGroupAcc>()
        val byMethodMap = linkedMapOf<String, MutableGroupAcc>()
        val byProdMap = linkedMapOf<String, MutableGroupAcc>()

        var totGross = 0.0
        var totDisc = 0.0
        var totRet = 0.0
        var totTax = 0.0
        var totNetInvoices = 0.0
        var totPaid = 0.0
        var totOut = 0.0

        for (inv in filteredInvoices) {
            val fx = inv.exchangeRate
            val grossBase = toBaseDocAmount(inv.totalAmount, fx)
            val discBase = toBaseDocAmount(inv.discountTotal, fx)
            val taxableForeign = invoiceEffectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive)
            val taxableBase = toBaseDocAmount(taxableForeign, fx)
            val taxBase = toBaseDocAmount(inv.taxAmount, fx)
            val netBase = if (inv.baseNetAmount > 0.0) inv.baseNetAmount else toBaseDocAmount(inv.netAmount, fx)
            val paidBase = if (inv.status == "posted") toBaseDocAmount(inv.paidAmount, fx).coerceAtMost(netBase) else 0.0
            val outBase = if (inv.status == "posted" && inv.paymentType == "credit") MoneyMath.subtract(netBase, paidBase).coerceAtLeast(0.0) else 0.0
            val rets = returnsBySaleId[inv.id].orEmpty()
            val retBase = MoneyMath.sum(rets.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })

            val custName = inv.customerId?.let { customers[it]?.name } ?: "عميل نقدي"
            val brId = bCtx.resolveDocBranch(inv.branchId, inv.warehouseId)
            val brName = brId?.let { branches[it]?.name } ?: "غير محدد"

            totGross = MoneyMath.add(totGross, grossBase)
            totDisc = MoneyMath.add(totDisc, discBase)
            totRet = MoneyMath.add(totRet, retBase)
            totTax = MoneyMath.add(totTax, taxBase)
            totNetInvoices = MoneyMath.add(totNetInvoices, netBase)
            totPaid = MoneyMath.add(totPaid, paidBase)
            totOut = MoneyMath.add(totOut, outBase)

            rows += SalesReportRowDto(
                id = inv.id,
                invoiceNo = inv.no,
                date = inv.date,
                customerId = inv.customerId,
                customerName = custName,
                branchId = brId,
                branchName = brName,
                paymentType = inv.paymentType,
                status = inv.status,
                grossAmount = grossBase,
                discountTotal = discBase,
                taxableAmount = taxableBase,
                taxAmount = taxBase,
                returnsAmount = retBase,
                netAmount = MoneyMath.subtract(netBase, retBase),
                paidAmount = paidBase,
                outstandingAmount = outBase
            )

            byDateMap.getOrPut(inv.date) { MutableGroupAcc(inv.date, inv.date) }
                .add(1, 0.0, grossBase, discBase, retBase, taxBase, MoneyMath.subtract(netBase, retBase), paidBase, outBase)
            val custKey = (inv.customerId ?: 0).toString()
            byCustMap.getOrPut(custKey) { MutableGroupAcc(custKey, custName) }
                .add(1, 0.0, grossBase, discBase, retBase, taxBase, MoneyMath.subtract(netBase, retBase), paidBase, outBase)
            val brKey = (brId ?: 0).toString()
            byBranchMap.getOrPut(brKey) { MutableGroupAcc(brKey, brName) }
                .add(1, 0.0, grossBase, discBase, retBase, taxBase, MoneyMath.subtract(netBase, retBase), paidBase, outBase)
            val mLabel = when (inv.paymentType) { "cash" -> "نقداً"; "transfer" -> "تحويل بنكي"; else -> "آجل" }
            byMethodMap.getOrPut(inv.paymentType) { MutableGroupAcc(inv.paymentType, mLabel) }
                .add(1, 0.0, grossBase, discBase, retBase, taxBase, MoneyMath.subtract(netBase, retBase), paidBase, outBase)

            for (item in allItems[inv.id].orEmpty()) {
                if (filter.productId != null && item.productId != filter.productId) continue
                val iGross = toBaseDocAmount(MoneyMath.multiply(item.quantity, item.price), fx)
                val iDisc = toBaseDocAmount(item.discount, fx)
                val iTax = toBaseDocAmount(item.taxAmount, fx)
                val iTaxable = toBaseDocAmount(
                    if (item.taxableAmount > 0.0 || item.isTaxInclusive) item.taxableAmount else MoneyMath.subtract(MoneyMath.multiply(item.quantity, item.price), item.discount),
                    fx
                )
                val iNet = MoneyMath.add(iTaxable, iTax)
                val baseQty = MoneyMath.multiply(item.quantity, item.factor, 4)
                val pKey = item.productId.toString()
                byProdMap.getOrPut(pKey) { MutableGroupAcc(pKey, item.productName) }
                    .add(1, baseQty, iGross, iDisc, 0.0, iTax, iNet, 0.0, 0.0)
            }
            for (ret in rets) {
                for (ri in allReturnItems[ret.id].orEmpty()) {
                    if (filter.productId != null && ri.productId != filter.productId) continue
                    val rTaxable = toBaseDocAmount(if (ri.taxableAmount > 0.0) ri.taxableAmount else ri.total, ret.exchangeRate)
                    val rTax = toBaseDocAmount(ri.taxAmount, ret.exchangeRate)
                    val rNet = MoneyMath.add(rTaxable, rTax)
                    val rQty = MoneyMath.multiply(ri.quantity, ri.factor, 4)
                    val pKey = ri.productId.toString()
                    byProdMap.getOrPut(pKey) { MutableGroupAcc(pKey, ri.productName) }
                        .add(0, -rQty, 0.0, 0.0, rNet, -rTax, -rNet, 0.0, 0.0)
                }
            }
        }

        val sortedRows = when (filter.sortBy?.lowercase()) {
            "amount", "net" -> if (filter.sortDir.equals("ASC", true)) rows.sortedBy { it.netAmount } else rows.sortedByDescending { it.netAmount }
            else -> if (filter.sortDir.equals("ASC", true)) rows.sortedWith(compareBy({ it.date }, { it.id })) else rows.sortedWith(compareByDescending<SalesReportRowDto> { it.date }.thenByDescending { it.id })
        }

        return SalesReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            totalInvoices = rows.size,
            grossSales = totGross,
            totalDiscounts = totDisc,
            totalReturns = totRet,
            totalTax = totTax,
            netSales = MoneyMath.subtract(totNetInvoices, totRet),
            totalPaid = totPaid,
            outstandingReceivables = totOut,
            byDate = byDateMap.values.sortedByDescending { it.key }.map { it.toDto() },
            byCustomer = byCustMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byProduct = byProdMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byBranch = byBranchMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byPaymentMethod = byMethodMap.values.sortedByDescending { it.net }.map { it.toDto() },
            totalRows = sortedRows.size,
            page = filter.page,
            pageSize = filter.pageSize,
            rows = paginate(sortedRows, filter.page, filter.pageSize)
        )
    }

    // ==================== 7. PURCHASE REPORT ====================

    suspend fun getPurchaseReport(rawFilter: ReportFilterRequest): PurchaseReportDto {
        val filter = normalizeFilter(rawFilter)
        val bCtx = buildBranchContext(filter.branchId, filter.warehouseId)
        val suppliers = dao.getSuppliers().associateBy { it.id }
        val branches = dao.getBranches().associateBy { it.id }
        val targetStatus = filter.status?.lowercase()?.takeIf { it.isNotBlank() } ?: "posted"

        val allItems = dao.getAllPurchaseInvoiceItems().groupBy { it.invoiceId }
        val allReturnItems = dao.getAllPurchaseReturnItems().groupBy { it.purchaseReturnId }
        val postedReturns = dao.getPurchaseReturns().filter { ret ->
            ret.status == "posted" &&
                (filter.fromDate == null || ret.date >= filter.fromDate) &&
                (filter.toDate == null || ret.date <= filter.toDate) &&
                bCtx.matchesBranch(null, ret.warehouseId)
        }
        val returnsByPurchaseId = postedReturns.groupBy { it.purchaseId }

        val filteredInvoices = dao.getPurchaseInvoices().filter { inv ->
            if (targetStatus != "all" && inv.status != targetStatus) return@filter false
            if (filter.fromDate != null && inv.date < filter.fromDate) return@filter false
            if (filter.toDate != null && inv.date > filter.toDate) return@filter false
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) return@filter false
            if (filter.supplierId != null && inv.supplierId != filter.supplierId) return@filter false
            if (!filter.paymentMethod.isNullOrBlank() && !inv.paymentType.equals(filter.paymentMethod, ignoreCase = true)) return@filter false
            val invItems = allItems[inv.id].orEmpty()
            if (filter.taxConfigId != null && inv.taxConfigId != filter.taxConfigId && invItems.none { it.taxConfigId == filter.taxConfigId }) {
                return@filter false
            }
            if (filter.productId != null && invItems.none { it.productId == filter.productId }) return@filter false
            if (filter.search != null) {
                val q = filter.search.lowercase()
                val supName = suppliers[inv.supplierId]?.name.orEmpty().lowercase()
                if (!inv.invoiceNo.toString().contains(q) && !supName.contains(q) && !(inv.note?.lowercase()?.contains(q) == true)) {
                    return@filter false
                }
            }
            true
        }

        val rows = mutableListOf<PurchaseReportRowDto>()
        val byDateMap = linkedMapOf<String, MutableGroupAcc>()
        val bySupMap = linkedMapOf<String, MutableGroupAcc>()
        val byMethodMap = linkedMapOf<String, MutableGroupAcc>()
        val byProdMap = linkedMapOf<String, MutableGroupAcc>()

        var totGross = 0.0
        var totDisc = 0.0
        var totRet = 0.0
        var totTax = 0.0
        var totNetPurchases = 0.0
        var totPaid = 0.0
        var totOut = 0.0

        for (inv in filteredInvoices) {
            val fx = inv.exchangeRate
            val grossBase = toBaseDocAmount(inv.totalAmount, fx)
            val discBase = toBaseDocAmount(inv.discountTotal, fx)
            val taxableForeign = invoiceEffectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive)
            val taxableBase = toBaseDocAmount(taxableForeign, fx)
            val taxBase = toBaseDocAmount(inv.taxAmount, fx)
            val netBase = if (inv.baseNetAmount > 0.0) inv.baseNetAmount else toBaseDocAmount(inv.netAmount, fx)
            val paidBase = if (inv.status == "posted") toBaseDocAmount(inv.paidAmount, fx).coerceAtMost(netBase) else 0.0
            val outBase = if (inv.status == "posted" && inv.paymentType == "credit") MoneyMath.subtract(netBase, paidBase).coerceAtLeast(0.0) else 0.0
            val rets = returnsByPurchaseId[inv.id].orEmpty()
            val retBase = MoneyMath.sum(rets.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })

            val supName = suppliers[inv.supplierId]?.name ?: "مورد #${inv.supplierId}"
            val brId = bCtx.resolveDocBranch(inv.branchId, inv.warehouseId)
            val brName = brId?.let { branches[it]?.name } ?: "غير محدد"

            totGross = MoneyMath.add(totGross, grossBase)
            totDisc = MoneyMath.add(totDisc, discBase)
            totRet = MoneyMath.add(totRet, retBase)
            totTax = MoneyMath.add(totTax, taxBase)
            totNetPurchases = MoneyMath.add(totNetPurchases, netBase)
            totPaid = MoneyMath.add(totPaid, paidBase)
            totOut = MoneyMath.add(totOut, outBase)

            rows += PurchaseReportRowDto(
                id = inv.id,
                invoiceNo = inv.invoiceNo,
                date = inv.date,
                supplierId = inv.supplierId,
                supplierName = supName,
                branchId = brId,
                branchName = brName,
                paymentType = inv.paymentType,
                status = inv.status,
                grossAmount = grossBase,
                discountTotal = discBase,
                taxableAmount = taxableBase,
                taxAmount = taxBase,
                returnsAmount = retBase,
                netAmount = MoneyMath.subtract(netBase, retBase),
                paidAmount = paidBase,
                outstandingAmount = outBase
            )

            byDateMap.getOrPut(inv.date) { MutableGroupAcc(inv.date, inv.date) }
                .add(1, 0.0, grossBase, discBase, retBase, taxBase, MoneyMath.subtract(netBase, retBase), paidBase, outBase)
            val supKey = inv.supplierId.toString()
            bySupMap.getOrPut(supKey) { MutableGroupAcc(supKey, supName) }
                .add(1, 0.0, grossBase, discBase, retBase, taxBase, MoneyMath.subtract(netBase, retBase), paidBase, outBase)
            val mLabel = when (inv.paymentType) { "cash" -> "نقداً"; "transfer" -> "تحويل بنكي"; else -> "آجل" }
            byMethodMap.getOrPut(inv.paymentType) { MutableGroupAcc(inv.paymentType, mLabel) }
                .add(1, 0.0, grossBase, discBase, retBase, taxBase, MoneyMath.subtract(netBase, retBase), paidBase, outBase)

            for (item in allItems[inv.id].orEmpty()) {
                if (filter.productId != null && item.productId != filter.productId) continue
                val iGross = toBaseDocAmount(MoneyMath.multiply(item.quantity, item.price), fx)
                val iDisc = toBaseDocAmount(item.discount, fx)
                val iTax = toBaseDocAmount(item.taxAmount, fx)
                val iTaxable = toBaseDocAmount(
                    if (item.taxableAmount > 0.0 || item.isTaxInclusive) item.taxableAmount else MoneyMath.subtract(MoneyMath.multiply(item.quantity, item.price), item.discount),
                    fx
                )
                val iNet = MoneyMath.add(iTaxable, iTax)
                val baseQty = MoneyMath.multiply(item.quantity, item.factor, 4)
                val pKey = item.productId.toString()
                byProdMap.getOrPut(pKey) { MutableGroupAcc(pKey, item.productName) }
                    .add(1, baseQty, iGross, iDisc, 0.0, iTax, iNet, 0.0, 0.0)
            }
            for (ret in rets) {
                for (ri in allReturnItems[ret.id].orEmpty()) {
                    if (filter.productId != null && ri.productId != filter.productId) continue
                    val rTaxable = toBaseDocAmount(if (ri.taxableAmount > 0.0) ri.taxableAmount else ri.total, ret.exchangeRate)
                    val rTax = toBaseDocAmount(ri.taxAmount, ret.exchangeRate)
                    val rNet = MoneyMath.add(rTaxable, rTax)
                    val rQty = MoneyMath.multiply(ri.quantity, ri.factor, 4)
                    val pKey = ri.productId.toString()
                    byProdMap.getOrPut(pKey) { MutableGroupAcc(pKey, ri.productName) }
                        .add(0, -rQty, 0.0, 0.0, rNet, -rTax, -rNet, 0.0, 0.0)
                }
            }
        }

        val sortedRows = when (filter.sortBy?.lowercase()) {
            "amount", "net" -> if (filter.sortDir.equals("ASC", true)) rows.sortedBy { it.netAmount } else rows.sortedByDescending { it.netAmount }
            else -> if (filter.sortDir.equals("ASC", true)) rows.sortedWith(compareBy({ it.date }, { it.id })) else rows.sortedWith(compareByDescending<PurchaseReportRowDto> { it.date }.thenByDescending { it.id })
        }

        return PurchaseReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            totalInvoices = rows.size,
            grossPurchases = totGross,
            totalDiscounts = totDisc,
            totalReturns = totRet,
            totalTax = totTax,
            netPurchases = MoneyMath.subtract(totNetPurchases, totRet),
            totalPaid = totPaid,
            outstandingPayables = totOut,
            byDate = byDateMap.values.sortedByDescending { it.key }.map { it.toDto() },
            bySupplier = bySupMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byProduct = byProdMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byPaymentMethod = byMethodMap.values.sortedByDescending { it.net }.map { it.toDto() },
            totalRows = sortedRows.size,
            page = filter.page,
            pageSize = filter.pageSize,
            rows = paginate(sortedRows, filter.page, filter.pageSize)
        )
    }

    // ==================== 8. PARTNER STATEMENT (CUSTOMER / SUPPLIER) ====================

    suspend fun getPartnerStatementReport(
        partnerTypeRaw: String,
        partnerId: Int,
        rawFilter: ReportFilterRequest
    ): PartnerStatementReportDto {
        val filter = normalizeFilter(rawFilter)
        val kind = if (partnerTypeRaw.equals("supplier", ignoreCase = true)) "supplier" else "customer"
        val warehouses = dao.getWarehouses().associateBy { it.id }

        data class RawStmtLine(
            val date: String,
            val order: Int,
            val sourceType: String,
            val sourceId: Int,
            val documentNo: Int?,
            val referenceNo: String?,
            val description: String,
            val debit: Double,
            val credit: Double
        )

        val allLines = mutableListOf<RawStmtLine>()
        val partnerNo: Int
        val partnerName: String
        val isTaxExempt: Boolean
        val initialStaticOpening: Double

        if (kind == "customer") {
            val cust = dao.getCustomerById(partnerId)
                ?: throw IllegalArgumentException("العميل المحدد غير موجود")
            partnerNo = cust.no
            partnerName = cust.name
            isTaxExempt = cust.isTaxExempt
            val postedBatchOpenNet = MoneyMath.sum(
                dao.getOpeningBalanceBatches()
                    .filter { it.status == "posted" }
                    .flatMap { b -> dao.getOpeningBalanceLines(b.id).filter { it.customerId == partnerId } }
                    .map { MoneyMath.subtract(it.debitBase, it.creditBase) }
            )
            val signedStatic = if (cust.balanceType.equals("credit", true)) -cust.openingBalance else cust.openingBalance
            initialStaticOpening = MoneyMath.subtract(signedStatic, postedBatchOpenNet)

            val resolver = BranchResolver.load(dao)
            val allPostedJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
            val resolvedJes = if (filter.branchId != null) resolver.resolveJournalEntries(allPostedJes) else emptyMap()
            val entriesById = allPostedJes
                .filter { filter.branchId == null || resolvedJes[it.id]?.effectiveBranchId == filter.branchId }
                .associateBy { it.id }

            for (inv in dao.getSalesInvoicesByCustomer(partnerId)) {
                if (inv.status != "posted") continue
                if (filter.branchId != null && resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId) != filter.branchId) continue
                val baseNet = if (inv.baseNetAmount > 0.0) inv.baseNetAmount else toBaseDocAmount(inv.netAmount, inv.exchangeRate)
                if (inv.paymentType == "credit") {
                    allLines += RawStmtLine(inv.date, 1, "SALES_INVOICE", inv.id, inv.no, null, "فاتورة مبيعات آجلة #${inv.no}", baseNet, 0.0)
                } else {
                    allLines += RawStmtLine(inv.date, 1, "SALES_INVOICE", inv.id, inv.no, null, "فاتورة مبيعات (${if (inv.paymentType == "transfer") "تحويل" else "نقدي"}) #${inv.no}", baseNet, baseNet)
                }
            }
            for (ret in dao.getSalesReturns()) {
                if (ret.status != "posted" || ret.customerId != partnerId) continue
                if (filter.branchId != null && resolver.resolveDocumentBranch(null, ret.warehouseId) != filter.branchId) continue
                val baseNet = if (ret.baseNetAmount > 0.0) ret.baseNetAmount else toBaseDocAmount(ret.netAmount, ret.exchangeRate)
                if (ret.paymentType == "credit") {
                    allLines += RawStmtLine(ret.date, 2, "SALES_RETURN", ret.id, ret.invoiceNo, null, "مردود مبيعات آجل #${ret.invoiceNo}", 0.0, baseNet)
                } else {
                    allLines += RawStmtLine(ret.date, 2, "SALES_RETURN", ret.id, ret.invoiceNo, null, "مردود مبيعات نقدي/تحويل #${ret.invoiceNo}", baseNet, baseNet)
                }
            }
            for (v in dao.getReceiptVouchersByCustomer(partnerId)) {
                if (v.status != "posted" && v.status != "reversed") continue
                if (filter.branchId != null && v.branchId != filter.branchId) continue
                allLines += RawStmtLine(v.date, 3, "RECEIPT_VOUCHER", v.id, v.no, v.referenceNo, "سند قبض #${v.no}${v.note?.let { " - $it" } ?: ""}", 0.0, v.baseAmount)
            }
            val arId = dao.getAccountBySystemKey("AR")?.id
            for (jl in dao.getJournalLinesByCustomer(partnerId)) {
                val je = entriesById[jl.journalEntryId] ?: continue
                if (arId != null && jl.accountId != arId) continue
                if (je.sourceType in setOf("MANUAL", "OPENING_BALANCE", "REVERSAL")) {
                    allLines += RawStmtLine(je.date, 4, je.sourceType, je.sourceId, je.entryNo, je.referenceNo, je.description, jl.debit, jl.credit)
                }
            }
        } else {
            val sup = dao.getSupplierById(partnerId)
                ?: throw IllegalArgumentException("المورد المحدد غير موجود")
            partnerNo = sup.no
            partnerName = sup.name
            isTaxExempt = sup.isTaxExempt
            val postedBatchOpenNet = MoneyMath.sum(
                dao.getOpeningBalanceBatches()
                    .filter { it.status == "posted" }
                    .flatMap { b -> dao.getOpeningBalanceLines(b.id).filter { it.supplierId == partnerId } }
                    .map { MoneyMath.subtract(it.creditBase, it.debitBase) }
            )
            val signedStatic = if (sup.balanceType.equals("debit", true)) -sup.openingBalance else sup.openingBalance
            initialStaticOpening = MoneyMath.subtract(signedStatic, postedBatchOpenNet)

            val resolver = BranchResolver.load(dao)
            val allPostedJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
            val resolvedJes = if (filter.branchId != null) resolver.resolveJournalEntries(allPostedJes) else emptyMap()
            val entriesById = allPostedJes
                .filter { filter.branchId == null || resolvedJes[it.id]?.effectiveBranchId == filter.branchId }
                .associateBy { it.id }

            for (inv in dao.getPurchaseInvoicesBySupplier(partnerId)) {
                if (inv.status != "posted") continue
                if (filter.branchId != null && resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId) != filter.branchId) continue
                val baseNet = if (inv.baseNetAmount > 0.0) inv.baseNetAmount else toBaseDocAmount(inv.netAmount, inv.exchangeRate)
                if (inv.paymentType == "credit") {
                    allLines += RawStmtLine(inv.date, 1, "PURCHASE_INVOICE", inv.id, inv.invoiceNo, null, "فاتورة مشتريات آجلة #${inv.invoiceNo}", 0.0, baseNet)
                } else {
                    allLines += RawStmtLine(inv.date, 1, "PURCHASE_INVOICE", inv.id, inv.invoiceNo, null, "فاتورة مشتريات (${if (inv.paymentType == "transfer") "تحويل" else "نقدي"}) #${inv.invoiceNo}", baseNet, baseNet)
                }
            }
            for (ret in dao.getPurchaseReturns()) {
                if (ret.status != "posted" || ret.supplierId != partnerId) continue
                if (filter.branchId != null && resolver.resolveDocumentBranch(null, ret.warehouseId) != filter.branchId) continue
                val baseNet = if (ret.baseNetAmount > 0.0) ret.baseNetAmount else toBaseDocAmount(ret.netAmount, ret.exchangeRate)
                if (ret.paymentType == "credit") {
                    allLines += RawStmtLine(ret.date, 2, "PURCHASE_RETURN", ret.id, ret.invoiceNo, null, "مردود مشتريات آجل #${ret.invoiceNo}", baseNet, 0.0)
                } else {
                    allLines += RawStmtLine(ret.date, 2, "PURCHASE_RETURN", ret.id, ret.invoiceNo, null, "مردود مشتريات نقدي/تحويل #${ret.invoiceNo}", baseNet, baseNet)
                }
            }
            for (v in dao.getPaymentVouchersBySupplier(partnerId)) {
                if (v.status != "posted" && v.status != "reversed") continue
                if (filter.branchId != null && v.branchId != filter.branchId) continue
                allLines += RawStmtLine(v.date, 3, "PAYMENT_VOUCHER", v.id, v.no, v.referenceNo, "سند صرف #${v.no}${v.note?.let { " - $it" } ?: ""}", v.baseAmount, 0.0)
            }
            val apId = dao.getAccountBySystemKey("AP")?.id
            for (jl in dao.getJournalLinesBySupplier(partnerId)) {
                val je = entriesById[jl.journalEntryId] ?: continue
                if (apId != null && jl.accountId != apId) continue
                if (je.sourceType in setOf("MANUAL", "OPENING_BALANCE", "REVERSAL")) {
                    allLines += RawStmtLine(je.date, 4, je.sourceType, je.sourceId, je.entryNo, je.referenceNo, je.description, jl.debit, jl.credit)
                }
            }
        }

        val sorted = allLines.sortedWith(compareBy({ it.date }, { it.order }, { it.sourceId }))
        var openingBal = initialStaticOpening
        for (l in sorted) {
            if (filter.fromDate != null && l.date < filter.fromDate) {
                val delta = if (kind == "customer") MoneyMath.subtract(l.debit, l.credit) else MoneyMath.subtract(l.credit, l.debit)
                openingBal = MoneyMath.add(openingBal, delta)
            }
        }

        var running = openingBal
        var totDebit = 0.0
        var totCredit = 0.0
        var totInvoices = 0.0
        var totVouchers = 0.0
        var totReturns = 0.0
        var totAdjustments = 0.0
        val outLines = mutableListOf<PartnerStatementLineDto>()

        for (l in sorted) {
            if (filter.fromDate != null && l.date < filter.fromDate) continue
            if (filter.toDate != null && l.date > filter.toDate) continue
            totDebit = MoneyMath.add(totDebit, l.debit)
            totCredit = MoneyMath.add(totCredit, l.credit)
            val delta = if (kind == "customer") MoneyMath.subtract(l.debit, l.credit) else MoneyMath.subtract(l.credit, l.debit)
            running = MoneyMath.add(running, delta)
            when (l.sourceType) {
                "SALES_INVOICE" -> totInvoices = MoneyMath.add(totInvoices, l.debit)
                "PURCHASE_INVOICE" -> totInvoices = MoneyMath.add(totInvoices, l.credit)
                "SALES_RETURN" -> totReturns = MoneyMath.add(totReturns, l.credit)
                "PURCHASE_RETURN" -> totReturns = MoneyMath.add(totReturns, l.debit)
                "RECEIPT_VOUCHER" -> totVouchers = MoneyMath.add(totVouchers, l.credit)
                "PAYMENT_VOUCHER" -> totVouchers = MoneyMath.add(totVouchers, l.debit)
                else -> totAdjustments = MoneyMath.add(totAdjustments, delta)
            }
            outLines += PartnerStatementLineDto(
                date = l.date,
                sourceType = l.sourceType,
                sourceId = l.sourceId,
                documentNo = l.documentNo,
                referenceNo = l.referenceNo,
                description = l.description,
                debit = l.debit,
                credit = l.credit,
                runningBalance = running
            )
        }

        return PartnerStatementReportDto(
            partnerType = kind,
            partnerId = partnerId,
            partnerNo = partnerNo,
            partnerName = partnerName,
            isTaxExempt = isTaxExempt,
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            openingBalance = openingBal,
            totalInvoices = totInvoices,
            totalReceiptsOrPayments = totVouchers,
            totalReturns = totReturns,
            totalAdjustments = totAdjustments,
            totalDebit = totDebit,
            totalCredit = totCredit,
            closingBalance = running,
            lines = outLines
        )
    }

    // ==================== 9. EXPENSE REPORT ====================

    suspend fun getExpenseReport(rawFilter: ReportFilterRequest): ExpenseReportDto {
        val filter = normalizeFilter(rawFilter)
        val accountsById = dao.getAccounts().associateBy { it.id }
        val targetStatus = filter.status?.lowercase()?.takeIf { it.isNotBlank() } ?: "posted"

        val allExpenses = dao.getExpenses()

        fun filterExpenses(fDate: String?, tDate: String?): List<ExpenseEntity> {
            return allExpenses.filter { exp ->
                if (targetStatus != "all" && exp.status != targetStatus) return@filter false
                if (fDate != null && exp.date < fDate) return@filter false
                if (tDate != null && exp.date > tDate) return@filter false
                if (filter.branchId != null && exp.branchId != filter.branchId) return@filter false
                if (filter.accountId != null && exp.expenseAccountId != filter.accountId) return@filter false
                if (!filter.paymentMethod.isNullOrBlank() && !exp.paymentMode.equals(filter.paymentMethod, ignoreCase = true)) return@filter false
                if (filter.taxConfigId != null && exp.taxConfigId != filter.taxConfigId) return@filter false
                if (filter.search != null) {
                    val q = filter.search.lowercase()
                    val accName = accountsById[exp.expenseAccountId]?.name.orEmpty().lowercase()
                    if (!exp.no.toString().contains(q) &&
                        !exp.categoryName.lowercase().contains(q) &&
                        !(exp.payeeName?.lowercase()?.contains(q) == true) &&
                        !(exp.note?.lowercase()?.contains(q) == true) &&
                        !accName.contains(q)
                    ) return@filter false
                }
                true
            }
        }

        val list = filterExpenses(filter.fromDate, filter.toDate)
        val rows = mutableListOf<ExpenseReportRowDto>()
        val byCatMap = linkedMapOf<String, MutableGroupAcc>()
        val byAccMap = linkedMapOf<String, MutableGroupAcc>()
        val byDateMap = linkedMapOf<String, MutableGroupAcc>()
        val byModeMap = linkedMapOf<String, MutableGroupAcc>()

        var totTaxable = 0.0
        var totTax = 0.0
        var totNet = 0.0

        for (e in list) {
            val fx = e.exchangeRate
            val taxableForeign = if (e.taxableAmount > 0.0 || e.isTaxInclusive) e.taxableAmount else e.amount
            val taxableBase = toBaseDocAmount(taxableForeign, fx)
            val taxBase = toBaseDocAmount(e.taxAmount, fx)
            val netBase = if (e.baseNetAmount > 0.0) e.baseNetAmount else toBaseDocAmount(e.netAmount, fx)
            val accName = accountsById[e.expenseAccountId]?.name ?: ""
            val cat = e.categoryName.ifBlank { accName.ifBlank { "مصروفات عامة" } }

            totTaxable = MoneyMath.add(totTaxable, taxableBase)
            totTax = MoneyMath.add(totTax, taxBase)
            totNet = MoneyMath.add(totNet, netBase)

            rows += ExpenseReportRowDto(
                id = e.id,
                no = e.no,
                date = e.date,
                expenseAccountId = e.expenseAccountId,
                expenseAccountName = accName,
                categoryName = cat,
                payeeName = e.payeeName,
                paymentMode = e.paymentMode,
                branchId = e.branchId,
                status = e.status,
                taxableAmount = taxableBase,
                taxAmount = taxBase,
                netAmount = netBase,
                note = e.note
            )

            byCatMap.getOrPut(cat) { MutableGroupAcc(cat, cat) }
                .add(1, 0.0, taxableBase, 0.0, 0.0, taxBase, netBase, if (e.paymentMode == "PAID") netBase else 0.0, if (e.paymentMode == "UNPAID") netBase else 0.0)
            val aKey = e.expenseAccountId.toString()
            byAccMap.getOrPut(aKey) { MutableGroupAcc(aKey, accName.ifBlank { cat }) }
                .add(1, 0.0, taxableBase, 0.0, 0.0, taxBase, netBase, 0.0, 0.0)
            byDateMap.getOrPut(e.date) { MutableGroupAcc(e.date, e.date) }
                .add(1, 0.0, taxableBase, 0.0, 0.0, taxBase, netBase, 0.0, 0.0)
            val mLabel = if (e.paymentMode == "PAID") "مدفوع مباشرة" else "مستحق (غير مدفوع)"
            byModeMap.getOrPut(e.paymentMode) { MutableGroupAcc(e.paymentMode, mLabel) }
                .add(1, 0.0, taxableBase, 0.0, 0.0, taxBase, netBase, 0.0, 0.0)
        }

        val cmpNet: Double?
        val cmpDiff: Double?
        val cmpPct: Double?
        if (filter.compareFromDate != null || filter.compareToDate != null) {
            val prevList = filterExpenses(filter.compareFromDate, filter.compareToDate)
            val prevTotal = MoneyMath.sum(prevList.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
            val delta = TaxMath.comparePeriodAmounts(totNet, prevTotal)
            cmpNet = delta.previous
            cmpDiff = delta.difference
            cmpPct = delta.percentChange
        } else {
            cmpNet = null
            cmpDiff = null
            cmpPct = null
        }

        val sortedRows = if (filter.sortDir.equals("ASC", true)) {
            rows.sortedWith(compareBy({ it.date }, { it.id }))
        } else {
            rows.sortedWith(compareByDescending<ExpenseReportRowDto> { it.date }.thenByDescending { it.id })
        }

        return ExpenseReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            compareFromDate = filter.compareFromDate,
            compareToDate = filter.compareToDate,
            totalCount = rows.size,
            totalAmountBeforeTax = totTaxable,
            totalTax = totTax,
            totalExpenses = totNet,
            comparisonTotalExpenses = cmpNet,
            comparisonDifference = cmpDiff,
            comparisonPercentChange = cmpPct,
            byCategory = byCatMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byAccount = byAccMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byDate = byDateMap.values.sortedByDescending { it.key }.map { it.toDto() },
            byPaymentMode = byModeMap.values.sortedByDescending { it.net }.map { it.toDto() },
            totalRows = sortedRows.size,
            page = filter.page,
            pageSize = filter.pageSize,
            rows = paginate(sortedRows, filter.page, filter.pageSize)
        )
    }

    // ==================== 10. INVENTORY REPORT ====================

    suspend fun getInventoryReport(rawFilter: ReportFilterRequest): InventoryReportDto {
        val filter = normalizeFilter(rawFilter)
        val bCtx = buildBranchContext(filter.branchId, filter.warehouseId)
        val recon = engine.inventoryControl.getInventoryReconciliationReport()
        val productsById = dao.getProducts().associateBy { it.id }
        val warehousesById = bCtx.warehouses
        val pUnits = dao.getAllProductUnits()

        val filteredBalances = recon.rows.filter { row ->
            (bCtx.allowedWarehouseIds == null || row.warehouseId in bCtx.allowedWarehouseIds) &&
                (filter.productId == null || row.productId == filter.productId) &&
                (filter.search == null || row.productName.contains(filter.search, ignoreCase = true) || row.warehouseName.contains(filter.search, ignoreCase = true))
        }

        val totalVal = MoneyMath.sum(filteredBalances.map { it.totalValue })
        val totalQty = MoneyMath.sum(filteredBalances.map { it.quantityBase }, 4)
        val glBal = recon.inventoryGlBalance
        val variance = MoneyMath.subtract(recon.totalPhysicalValuation, glBal)

        // Accurate lowStockItems using product.minStockLevel (fixes <= 5 hardcode bug!)
        val lowStockItems = dao.getAllProductStocks().mapNotNull { st ->
            if (bCtx.allowedWarehouseIds != null && st.warehouseId !in bCtx.allowedWarehouseIds) return@mapNotNull null
            if (filter.productId != null && st.productId != filter.productId) return@mapNotNull null
            val prod = productsById[st.productId] ?: return@mapNotNull null
            val wh = warehousesById[st.warehouseId] ?: return@mapNotNull null
            if (st.quantity <= prod.minStockLevel) {
                val avg = engine.inventory.effectiveAvgCost(st, pUnits.filter { it.productStockId == st.id })
                LowStockItemDto(
                    productId = prod.id,
                    productNo = prod.no,
                    productName = prod.name,
                    warehouseId = wh.id,
                    warehouseName = wh.name,
                    currentQty = st.quantity,
                    minStockLevel = prod.minStockLevel,
                    deficitQty = MoneyMath.subtract(prod.minStockLevel, st.quantity, 4).coerceAtLeast(0.0),
                    avgCostBase = avg
                )
            } else null
        }.sortedByDescending { it.deficitQty }

        val expiryAlerts = engine.inventory.getExpiryAlertsDto()
        val expiredBatches = expiryAlerts.expiredBatches.filter {
            (bCtx.allowedWarehouseIds == null || it.warehouseId in bCtx.allowedWarehouseIds) &&
                (filter.productId == null || it.productId == filter.productId)
        }
        val expiringSoonBatches = expiryAlerts.expiringSoonBatches.filter {
            (bCtx.allowedWarehouseIds == null || it.warehouseId in bCtx.allowedWarehouseIds) &&
                (filter.productId == null || it.productId == filter.productId)
        }

        val movements = engine.inventory.getStockMovementsFiltered(
            productId = filter.productId,
            warehouseId = filter.warehouseId,
            fromDate = filter.fromDate,
            toDate = filter.toDate
        ).filter { m ->
            bCtx.allowedWarehouseIds == null || m.warehouseId in bCtx.allowedWarehouseIds
        }

        val adjustments = engine.inventoryControl.getAdjustmentsDto().filter { a ->
            (filter.fromDate == null || a.date >= filter.fromDate) &&
                (filter.toDate == null || a.date <= filter.toDate) &&
                (bCtx.allowedWarehouseIds == null || a.warehouseId in bCtx.allowedWarehouseIds)
        }
        val countSessions = engine.inventoryControl.getCountSessionsDto().filter { c ->
            (filter.fromDate == null || c.date >= filter.fromDate) &&
                (filter.toDate == null || c.date <= filter.toDate) &&
                (bCtx.allowedWarehouseIds == null || c.warehouseId in bCtx.allowedWarehouseIds)
        }
        val transfers = engine.inventoryControl.getTransfersDto().filter { t ->
            (filter.fromDate == null || t.date >= filter.fromDate) &&
                (filter.toDate == null || t.date <= filter.toDate) &&
                (bCtx.allowedWarehouseIds == null || t.fromWarehouseId in bCtx.allowedWarehouseIds || t.toWarehouseId in bCtx.allowedWarehouseIds)
        }

        return InventoryReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            warehouseId = filter.warehouseId,
            totalValuation = totalVal,
            totalQuantityBase = totalQty,
            inventoryGlBalance = glBal,
            isGlReconciled = recon.isGlReconciled,
            glVariance = variance,
            lowStockCount = lowStockItems.size,
            expiredBatchesCount = expiredBatches.size,
            expiringSoonBatchesCount = expiringSoonBatches.size,
            adjustmentsCount = adjustments.size,
            stockCountsCount = countSessions.size,
            transfersCount = transfers.size,
            stockBalances = filteredBalances,
            lowStockItems = lowStockItems,
            expiredBatches = expiredBatches,
            expiringSoonBatches = expiringSoonBatches,
            recentMovements = movements.take(200),
            adjustments = adjustments,
            countSessions = countSessions,
            transfers = transfers
        )
    }

    // ==================== 11. TAX REPORT & 4-WAY RECONCILIATION ====================

    private data class MutableTaxRateAcc(
        val taxCode: String,
        val taxName: String,
        val taxType: String,
        val taxRate: Double,
        var count: Int = 0,
        var salesTaxable: BigDecimal = BigDecimal.ZERO,
        var outputTax: BigDecimal = BigDecimal.ZERO,
        var purchTaxable: BigDecimal = BigDecimal.ZERO,
        var inputTax: BigDecimal = BigDecimal.ZERO
    )

    private data class MutableTaxPeriodAcc(
        val periodLabel: String,
        var salesTaxable: BigDecimal = BigDecimal.ZERO,
        var outputTax: BigDecimal = BigDecimal.ZERO,
        var purchTaxable: BigDecimal = BigDecimal.ZERO,
        var inputTax: BigDecimal = BigDecimal.ZERO
    )

    private data class MutableTaxAccountAcc(
        val accountId: Int,
        val accountCode: String,
        val accountName: String,
        val isOutputSide: Boolean,
        var grossTax: BigDecimal = BigDecimal.ZERO,
        var returnReduction: BigDecimal = BigDecimal.ZERO,
        var manualAdj: BigDecimal = BigDecimal.ZERO
    )

    private data class DiscoveredTaxAccounts(
        val defaultOutId: Int?,
        val defaultInId: Int?,
        val outTaxAccountIds: Set<Int>,
        val inTaxAccountIds: Set<Int>,
        val linkedTaxAccountIds: Set<Int>,
        val extraTaxAccountIds: Set<Int>,
        val allTaxAccountIds: List<Int>
    )

    private fun discoverTaxAccounts(
        allAccounts: List<AccountEntity>,
        allTaxConfigs: List<TaxConfigEntity>
    ): DiscoveredTaxAccounts {
        val accountsById = allAccounts.associateBy { it.id }
        val defaultOutId = allAccounts.firstOrNull { it.systemKey == "TAX_OUTPUT" || it.code == "6101" }?.id
        val defaultInId = allAccounts.firstOrNull { it.systemKey == "TAX_INPUT" || it.code == "6102" }?.id

        val outIds = linkedSetOf<Int>()
        val inIds = linkedSetOf<Int>()
        val linkedIds = linkedSetOf<Int>()
        defaultOutId?.let { outIds.add(it); linkedIds.add(it) }
        defaultInId?.let { inIds.add(it); linkedIds.add(it) }
        for (tc in allTaxConfigs) {
            tc.salesAccountId?.let { outIds.add(it); linkedIds.add(it) }
            tc.purchaseAccountId?.let { inIds.add(it); linkedIds.add(it) }
        }

        val childrenByParent = allAccounts.groupBy { it.parentId }
        val taxTreeIds = hashSetOf<Int>()
        val queue = ArrayDeque<Int>()
        allAccounts.filter { it.code == "6000" || it.code == "6100" }.forEach { queue.add(it.id) }
        while (queue.isNotEmpty()) {
            val curId = queue.removeFirst()
            if (taxTreeIds.add(curId)) {
                childrenByParent[curId].orEmpty().forEach { child -> queue.add(child.id) }
            }
        }

        val extraIds = linkedSetOf<Int>()
        for (acc in allAccounts) {
            val isTaxHierarchy = acc.isLeaf && (
                acc.id in taxTreeIds ||
                    acc.code.startsWith("61") ||
                    acc.systemKey == "TAX_OUTPUT" ||
                    acc.systemKey == "TAX_INPUT"
                )
            if (isTaxHierarchy && acc.id !in linkedIds) {
                extraIds.add(acc.id)
                if (acc.normalBalance == "CREDIT") outIds.add(acc.id) else inIds.add(acc.id)
            }
        }

        val allTaxAccountIds = (outIds + inIds).distinct()
            .sortedBy { accountsById[it]?.code ?: it.toString() }

        return DiscoveredTaxAccounts(
            defaultOutId = defaultOutId,
            defaultInId = defaultInId,
            outTaxAccountIds = outIds,
            inTaxAccountIds = inIds,
            linkedTaxAccountIds = linkedIds,
            extraTaxAccountIds = extraIds,
            allTaxAccountIds = allTaxAccountIds
        )
    }

    private fun resolveTaxAccountStrict(
        taxConfigId: Int?,
        isSalesOutput: Boolean,
        taxConfigsById: Map<Int, TaxConfigEntity>,
        accountsById: Map<Int, AccountEntity>,
        defaultOutId: Int?,
        defaultInId: Int?
    ): Int? {
        val configuredId = taxConfigId?.let { taxConfigsById[it] }?.let { tc ->
            if (isSalesOutput) tc.salesAccountId else tc.purchaseAccountId
        }
        if (configuredId != null) {
            val acc = accountsById[configuredId]
            if (acc != null && acc.isLeaf) return acc.id
        }
        return if (isSalesOutput) defaultOutId else defaultInId
    }

    private data class TaxReportInternalResult(
        val dto: TaxReportDto,
        val netOutputTaxExact: BigDecimal,
        val netRecoverableInputTaxExact: BigDecimal,
        val netTaxPayableExact: BigDecimal,
        val manualTaxAdjExact: BigDecimal,
        val netSubledgerTaxByAccount: Map<Int, BigDecimal>
    )

    suspend fun getTaxReport(rawFilter: ReportFilterRequest): TaxReportDto =
        computeTaxReportInternal(normalizeFilter(rawFilter)).dto

    private suspend fun computeTaxReportInternal(
        filter: ReportFilterRequest,
        preloadedBranchCtx: BranchContext? = null
    ): TaxReportInternalResult {
        val bCtx = preloadedBranchCtx ?: buildBranchContext(filter.branchId, filter.warehouseId)
        val customers = dao.getCustomers().associateBy { it.id }
        val suppliers = dao.getSuppliers().associateBy { it.id }
        val allTaxConfigs = dao.getTaxConfigs()
        val taxConfigsById = allTaxConfigs.associateBy { it.id }
        val allAccounts = dao.getAccounts()
        val accountsById = allAccounts.associateBy { it.id }
        val discovered = discoverTaxAccounts(allAccounts, allTaxConfigs)
        val defaultOutId = discovered.defaultOutId
        val defaultInId = discovered.defaultInId

        val salesById = dao.getSalesInvoices().associateBy { it.id }
        val purchById = dao.getPurchaseInvoices().associateBy { it.id }
        val salesItemsByInv = dao.getAllSalesInvoiceItems().groupBy { it.invoiceId }
        val salesRetItemsById = dao.getAllSalesReturnItems().groupBy { it.salesReturnId }
        val purchItemsByInv = dao.getAllPurchaseInvoiceItems().groupBy { it.invoiceId }
        val purchRetItemsById = dao.getAllPurchaseReturnItems().groupBy { it.purchaseReturnId }

        val byRateMap = linkedMapOf<String, MutableTaxRateAcc>()
        val byPeriodMap = linkedMapOf<String, MutableTaxPeriodAcc>()
        val byAccountMap = linkedMapOf<Int, MutableTaxAccountAcc>()
        val docRows = mutableListOf<TaxDocumentLineDto>()

        fun addAccountBreakdown(
            accId: Int?,
            isOutputSide: Boolean,
            grossDelta: BigDecimal,
            returnReductionDelta: BigDecimal
        ) {
            if (accId == null) return
            val acc = accountsById[accId] ?: return
            val entry = byAccountMap.getOrPut(accId) {
                MutableTaxAccountAcc(
                    accountId = accId,
                    accountCode = acc.code,
                    accountName = acc.name,
                    isOutputSide = isOutputSide
                )
            }
            entry.grossTax = entry.grossTax.add(grossDelta)
            entry.returnReduction = entry.returnReduction.add(returnReductionDelta)
        }

        fun addBreakdown(
            date: String,
            code: String,
            name: String,
            type: String,
            rate: Double,
            salesTaxableDelta: BigDecimal,
            outputTaxDelta: BigDecimal,
            purchTaxableDelta: BigDecimal,
            inputTaxDelta: BigDecimal,
            incDoc: Boolean
        ) {
            val rKey = "$code|${MoneyMath.round(rate, 4)}|$type"
            val rAcc = byRateMap.getOrPut(rKey) { MutableTaxRateAcc(code, name, type, rate) }
            if (incDoc) rAcc.count++
            rAcc.salesTaxable = rAcc.salesTaxable.add(salesTaxableDelta)
            rAcc.outputTax = rAcc.outputTax.add(outputTaxDelta)
            rAcc.purchTaxable = rAcc.purchTaxable.add(purchTaxableDelta)
            rAcc.inputTax = rAcc.inputTax.add(inputTaxDelta)

            val pKey = date.take(7).ifBlank { "غير محدد" }
            val pAcc = byPeriodMap.getOrPut(pKey) { MutableTaxPeriodAcc(pKey) }
            pAcc.salesTaxable = pAcc.salesTaxable.add(salesTaxableDelta)
            pAcc.outputTax = pAcc.outputTax.add(outputTaxDelta)
            pAcc.purchTaxable = pAcc.purchTaxable.add(purchTaxableDelta)
            pAcc.inputTax = pAcc.inputTax.add(inputTaxDelta)
        }

        var salesTaxableTot = BigDecimal.ZERO
        var salesRetTaxableTot = BigDecimal.ZERO
        var taxCollectedGross = BigDecimal.ZERO
        var salesRetTaxReduction = BigDecimal.ZERO
        var purchTaxableTot = BigDecimal.ZERO
        var purchRetTaxableTot = BigDecimal.ZERO
        var expenseTaxableTot = BigDecimal.ZERO
        var purchInputTaxGross = BigDecimal.ZERO
        var purchRetTaxReduction = BigDecimal.ZERO
        var expenseInputTax = BigDecimal.ZERO
        var exemptSalesTot = BigDecimal.ZERO
        var zeroSalesTot = BigDecimal.ZERO
        var exemptPurchTot = BigDecimal.ZERO
        var zeroPurchTot = BigDecimal.ZERO

        // 1. Sales Invoices (Posted)
        for (inv in salesById.values) {
            if (inv.status != "posted") continue
            if (filter.fromDate != null && inv.date < filter.fromDate) continue
            if (filter.toDate != null && inv.date > filter.toDate) continue
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) continue
            if (filter.customerId != null && inv.customerId != filter.customerId) continue

            val fx = inv.exchangeRate
            val taxableF = invoiceEffectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive)
            val taxableB = toBaseBdExact(taxableF, fx)
            val taxB = toBaseBdExact(inv.taxAmount, fx)
            val netB = if (inv.baseNetAmount > 0.0) MoneyMath.bdExact(inv.baseNetAmount) else toBaseBdExact(inv.netAmount, fx)
            val custName = inv.customerId?.let { customers[it]?.name } ?: "عميل نقدي"
            val tCode = inv.taxCode.ifBlank { if (inv.isTaxExempt) "EXEMPT" else if (inv.taxRate == 0.0) "ZERO" else "VAT15" }
            val tType = inv.taxType.ifBlank { if (inv.isTaxExempt) "EXEMPT" else if (inv.taxRate == 0.0) "ZERO_RATED" else "VAT" }

            salesTaxableTot = salesTaxableTot.add(taxableB)
            taxCollectedGross = taxCollectedGross.add(taxB)

            val items = salesItemsByInv[inv.id].orEmpty()
            val headerOutAccId = resolveTaxAccountStrict(inv.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
            if (items.isNotEmpty() && items.any { it.taxableAmount > 0.0 || it.taxAmount > 0.0 || it.isTaxExempt }) {
                val seenKeys = hashSetOf<String>()
                var sumItemTax = BigDecimal.ZERO
                for (it in items) {
                    val itemForeignTaxable = if (it.taxableAmount > 0.0 || it.isTaxInclusive) {
                        it.taxableAmount
                    } else {
                        MoneyMath.bdExact(it.quantity).multiply(MoneyMath.bdExact(it.price))
                            .subtract(MoneyMath.bdExact(it.discount)).max(BigDecimal.ZERO).toDouble()
                    }
                    val lTaxable = toBaseBdExact(itemForeignTaxable, fx)
                    val lTax = toBaseBdExact(it.taxAmount, fx)
                    sumItemTax = sumItemTax.add(lTax)
                    val lCode = it.taxCode.ifBlank { tCode }
                    val lType = it.taxType.ifBlank { tType }
                    val lName = it.taxConfigId?.let { id -> taxConfigsById[id]?.name } ?: inv.taxName.ifBlank { lCode }
                    if (it.isTaxExempt || lType == "EXEMPT") exemptSalesTot = exemptSalesTot.add(lTaxable)
                    else if (lType == "ZERO_RATED" || it.taxRate == 0.0) zeroSalesTot = zeroSalesTot.add(lTaxable)
                    addBreakdown(inv.date, lCode, lName, lType, it.taxRate, lTaxable, lTax, BigDecimal.ZERO, BigDecimal.ZERO, seenKeys.add(lCode))
                    val itemOutAcc = resolveTaxAccountStrict(it.taxConfigId ?: inv.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
                    if (!isExactZeroBd(lTax)) addAccountBreakdown(itemOutAcc, true, lTax, BigDecimal.ZERO)
                }
                val roundingDelta = taxB.subtract(sumItemTax)
                if (!isExactZeroBd(roundingDelta)) {
                    addAccountBreakdown(headerOutAccId, true, roundingDelta, BigDecimal.ZERO)
                }
            } else {
                if (inv.isTaxExempt || tType == "EXEMPT") exemptSalesTot = exemptSalesTot.add(taxableB)
                else if (tType == "ZERO_RATED" || inv.taxRate == 0.0) zeroSalesTot = zeroSalesTot.add(taxableB)
                addBreakdown(inv.date, tCode, inv.taxName.ifBlank { tCode }, tType, inv.taxRate, taxableB, taxB, BigDecimal.ZERO, BigDecimal.ZERO, true)
                if (!isExactZeroBd(taxB)) addAccountBreakdown(headerOutAccId, true, taxB, BigDecimal.ZERO)
            }

            docRows += TaxDocumentLineDto(
                sourceType = "SALES_INVOICE",
                sourceId = inv.id,
                documentNo = inv.no,
                date = inv.date,
                partnerOrPayee = custName,
                taxCode = tCode,
                taxType = tType,
                taxRate = inv.taxRate,
                isTaxInclusive = inv.isTaxInclusive,
                isTaxExempt = inv.isTaxExempt,
                taxableAmount = round2(taxableB),
                taxAmount = round2(taxB),
                netAmount = round2(netB),
                taxDirection = if (inv.isTaxExempt) "EXEMPT" else if (isExactZeroBd(taxB)) "ZERO" else "OUTPUT",
                taxableAmountDecimal = fmtDec(taxableB),
                taxAmountDecimal = fmtDec(taxB),
                netAmountDecimal = fmtDec(netB)
            )
        }

        // 2. Sales Returns (Posted - reduces output tax)
        for (ret in dao.getSalesReturns()) {
            if (ret.status != "posted") continue
            if (filter.fromDate != null && ret.date < filter.fromDate) continue
            if (filter.toDate != null && ret.date > filter.toDate) continue
            val fallbackSaleBranch = salesById[ret.saleId]?.let { s -> bCtx.resolveDocBranch(s.branchId, s.warehouseId) }
            val retBranch = bCtx.resolveDocBranch(null, ret.warehouseId) ?: fallbackSaleBranch
            if (!bCtx.matchesBranch(retBranch, ret.warehouseId)) continue
            if (filter.customerId != null && ret.customerId != filter.customerId) continue

            val fx = ret.exchangeRate
            val taxableB = toBaseBdExact(if (ret.taxableAmount > 0.0 || ret.isTaxInclusive) ret.taxableAmount else ret.totalAmount, fx)
            val taxB = toBaseBdExact(ret.taxAmount, fx)
            val netB = if (ret.baseNetAmount > 0.0) MoneyMath.bdExact(ret.baseNetAmount) else toBaseBdExact(ret.netAmount, fx)
            val custName = customers[ret.customerId]?.name ?: ""
            val tCode = ret.taxCode.ifBlank { "VAT15" }
            val tType = ret.taxType.ifBlank { "VAT" }

            salesRetTaxableTot = salesRetTaxableTot.add(taxableB)
            salesRetTaxReduction = salesRetTaxReduction.add(taxB)

            val items = salesRetItemsById[ret.id].orEmpty()
            val headerOutAccId = resolveTaxAccountStrict(ret.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
            if (items.isNotEmpty() && items.any { it.taxableAmount > 0.0 || it.taxAmount > 0.0 }) {
                val seen = hashSetOf<String>()
                var sumItemTax = BigDecimal.ZERO
                for (it in items) {
                    val lTaxable = toBaseBdExact(if (it.taxableAmount > 0.0 || it.isTaxInclusive) it.taxableAmount else it.total, fx)
                    val lTax = toBaseBdExact(it.taxAmount, fx)
                    sumItemTax = sumItemTax.add(lTax)
                    val lCode = it.taxCode.ifBlank { tCode }
                    val lType = it.taxType.ifBlank { tType }
                    val lName = it.taxConfigId?.let { id -> taxConfigsById[id]?.name } ?: ret.taxName.ifBlank { lCode }
                    if (it.isTaxExempt || lType == "EXEMPT") exemptSalesTot = exemptSalesTot.subtract(lTaxable)
                    else if (lType == "ZERO_RATED" || it.taxRate == 0.0) zeroSalesTot = zeroSalesTot.subtract(lTaxable)
                    addBreakdown(ret.date, lCode, lName, lType, it.taxRate, lTaxable.negate(), lTax.negate(), BigDecimal.ZERO, BigDecimal.ZERO, seen.add(lCode))
                    val itemOutAcc = resolveTaxAccountStrict(it.taxConfigId ?: ret.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
                    if (!isExactZeroBd(lTax)) addAccountBreakdown(itemOutAcc, true, BigDecimal.ZERO, lTax)
                }
                val roundingDelta = taxB.subtract(sumItemTax)
                if (!isExactZeroBd(roundingDelta)) {
                    addAccountBreakdown(headerOutAccId, true, BigDecimal.ZERO, roundingDelta)
                }
            } else {
                addBreakdown(ret.date, tCode, ret.taxName.ifBlank { tCode }, tType, ret.taxRate, taxableB.negate(), taxB.negate(), BigDecimal.ZERO, BigDecimal.ZERO, true)
                if (!isExactZeroBd(taxB)) addAccountBreakdown(headerOutAccId, true, BigDecimal.ZERO, taxB)
            }

            val negTaxable = taxableB.negate()
            val negTax = taxB.negate()
            val negNet = netB.negate()
            docRows += TaxDocumentLineDto(
                sourceType = "SALES_RETURN",
                sourceId = ret.id,
                documentNo = ret.invoiceNo,
                date = ret.date,
                partnerOrPayee = custName,
                taxCode = tCode,
                taxType = tType,
                taxRate = ret.taxRate,
                isTaxInclusive = ret.isTaxInclusive,
                isTaxExempt = ret.isTaxExempt,
                taxableAmount = round2(negTaxable),
                taxAmount = round2(negTax),
                netAmount = round2(negNet),
                taxDirection = "OUTPUT",
                taxableAmountDecimal = fmtDec(negTaxable),
                taxAmountDecimal = fmtDec(negTax),
                netAmountDecimal = fmtDec(negNet)
            )
        }

        // 3. Purchase Invoices (Posted)
        for (inv in purchById.values) {
            if (inv.status != "posted") continue
            if (filter.fromDate != null && inv.date < filter.fromDate) continue
            if (filter.toDate != null && inv.date > filter.toDate) continue
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) continue
            if (filter.supplierId != null && inv.supplierId != filter.supplierId) continue

            val fx = inv.exchangeRate
            val taxableF = invoiceEffectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive)
            val taxableB = toBaseBdExact(taxableF, fx)
            val taxB = toBaseBdExact(inv.taxAmount, fx)
            val netB = if (inv.baseNetAmount > 0.0) MoneyMath.bdExact(inv.baseNetAmount) else toBaseBdExact(inv.netAmount, fx)
            val supName = suppliers[inv.supplierId]?.name ?: ""
            val tCode = inv.taxCode.ifBlank { "VAT15" }
            val tType = inv.taxType.ifBlank { "VAT" }

            purchTaxableTot = purchTaxableTot.add(taxableB)
            purchInputTaxGross = purchInputTaxGross.add(taxB)

            val items = purchItemsByInv[inv.id].orEmpty()
            val headerInAccId = resolveTaxAccountStrict(inv.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            if (items.isNotEmpty() && items.any { it.taxableAmount > 0.0 || it.taxAmount > 0.0 || it.isTaxExempt }) {
                val seen = hashSetOf<String>()
                var sumItemTax = BigDecimal.ZERO
                for (it in items) {
                    val itemForeignTaxable = if (it.taxableAmount > 0.0 || it.isTaxInclusive) {
                        it.taxableAmount
                    } else {
                        MoneyMath.bdExact(it.quantity).multiply(MoneyMath.bdExact(it.price))
                            .subtract(MoneyMath.bdExact(it.discount)).max(BigDecimal.ZERO).toDouble()
                    }
                    val lTaxable = toBaseBdExact(itemForeignTaxable, fx)
                    val lTax = toBaseBdExact(it.taxAmount, fx)
                    sumItemTax = sumItemTax.add(lTax)
                    val lCode = it.taxCode.ifBlank { tCode }
                    val lType = it.taxType.ifBlank { tType }
                    val lName = it.taxConfigId?.let { id -> taxConfigsById[id]?.name } ?: inv.taxName.ifBlank { lCode }
                    if (it.isTaxExempt || lType == "EXEMPT") exemptPurchTot = exemptPurchTot.add(lTaxable)
                    else if (lType == "ZERO_RATED" || it.taxRate == 0.0) zeroPurchTot = zeroPurchTot.add(lTaxable)
                    addBreakdown(inv.date, lCode, lName, lType, it.taxRate, BigDecimal.ZERO, BigDecimal.ZERO, lTaxable, lTax, seen.add(lCode))
                    val itemInAcc = resolveTaxAccountStrict(it.taxConfigId ?: inv.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
                    if (!isExactZeroBd(lTax)) addAccountBreakdown(itemInAcc, false, lTax, BigDecimal.ZERO)
                }
                val roundingDelta = taxB.subtract(sumItemTax)
                if (!isExactZeroBd(roundingDelta)) {
                    addAccountBreakdown(headerInAccId, false, roundingDelta, BigDecimal.ZERO)
                }
            } else {
                if (inv.isTaxExempt || tType == "EXEMPT") exemptPurchTot = exemptPurchTot.add(taxableB)
                else if (tType == "ZERO_RATED" || inv.taxRate == 0.0) zeroPurchTot = zeroPurchTot.add(taxableB)
                addBreakdown(inv.date, tCode, inv.taxName.ifBlank { tCode }, tType, inv.taxRate, BigDecimal.ZERO, BigDecimal.ZERO, taxableB, taxB, true)
                if (!isExactZeroBd(taxB)) addAccountBreakdown(headerInAccId, false, taxB, BigDecimal.ZERO)
            }

            docRows += TaxDocumentLineDto(
                sourceType = "PURCHASE_INVOICE",
                sourceId = inv.id,
                documentNo = inv.invoiceNo,
                date = inv.date,
                partnerOrPayee = supName,
                taxCode = tCode,
                taxType = tType,
                taxRate = inv.taxRate,
                isTaxInclusive = inv.isTaxInclusive,
                isTaxExempt = inv.isTaxExempt,
                taxableAmount = round2(taxableB),
                taxAmount = round2(taxB),
                netAmount = round2(netB),
                taxDirection = if (inv.isTaxExempt) "EXEMPT" else if (isExactZeroBd(taxB)) "ZERO" else "INPUT",
                taxableAmountDecimal = fmtDec(taxableB),
                taxAmountDecimal = fmtDec(taxB),
                netAmountDecimal = fmtDec(netB)
            )
        }

        // 4. Purchase Returns (Posted - reduces input tax)
        for (ret in dao.getPurchaseReturns()) {
            if (ret.status != "posted") continue
            if (filter.fromDate != null && ret.date < filter.fromDate) continue
            if (filter.toDate != null && ret.date > filter.toDate) continue
            val fallbackPurchBranch = purchById[ret.purchaseId]?.let { p -> bCtx.resolveDocBranch(p.branchId, p.warehouseId) }
            val retBranch = bCtx.resolveDocBranch(null, ret.warehouseId) ?: fallbackPurchBranch
            if (!bCtx.matchesBranch(retBranch, ret.warehouseId)) continue
            if (filter.supplierId != null && ret.supplierId != filter.supplierId) continue

            val fx = ret.exchangeRate
            val taxableB = toBaseBdExact(if (ret.taxableAmount > 0.0 || ret.isTaxInclusive) ret.taxableAmount else ret.totalAmount, fx)
            val taxB = toBaseBdExact(ret.taxAmount, fx)
            val netB = if (ret.baseNetAmount > 0.0) MoneyMath.bdExact(ret.baseNetAmount) else toBaseBdExact(ret.netAmount, fx)
            val supName = suppliers[ret.supplierId]?.name ?: ""
            val tCode = ret.taxCode.ifBlank { "VAT15" }
            val tType = ret.taxType.ifBlank { "VAT" }

            purchRetTaxableTot = purchRetTaxableTot.add(taxableB)
            purchRetTaxReduction = purchRetTaxReduction.add(taxB)

            val items = purchRetItemsById[ret.id].orEmpty()
            val headerInAccId = resolveTaxAccountStrict(ret.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            if (items.isNotEmpty() && items.any { it.taxableAmount > 0.0 || it.taxAmount > 0.0 }) {
                val seen = hashSetOf<String>()
                var sumItemTax = BigDecimal.ZERO
                for (it in items) {
                    val lTaxable = toBaseBdExact(if (it.taxableAmount > 0.0 || it.isTaxInclusive) it.taxableAmount else it.total, fx)
                    val lTax = toBaseBdExact(it.taxAmount, fx)
                    sumItemTax = sumItemTax.add(lTax)
                    val lCode = it.taxCode.ifBlank { tCode }
                    val lType = it.taxType.ifBlank { tType }
                    val lName = it.taxConfigId?.let { id -> taxConfigsById[id]?.name } ?: ret.taxName.ifBlank { lCode }
                    addBreakdown(ret.date, lCode, lName, lType, it.taxRate, BigDecimal.ZERO, BigDecimal.ZERO, lTaxable.negate(), lTax.negate(), seen.add(lCode))
                    val itemInAcc = resolveTaxAccountStrict(it.taxConfigId ?: ret.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
                    if (!isExactZeroBd(lTax)) addAccountBreakdown(itemInAcc, false, BigDecimal.ZERO, lTax)
                }
                val roundingDelta = taxB.subtract(sumItemTax)
                if (!isExactZeroBd(roundingDelta)) {
                    addAccountBreakdown(headerInAccId, false, BigDecimal.ZERO, roundingDelta)
                }
            } else {
                addBreakdown(ret.date, tCode, ret.taxName.ifBlank { tCode }, tType, ret.taxRate, BigDecimal.ZERO, BigDecimal.ZERO, taxableB.negate(), taxB.negate(), true)
                if (!isExactZeroBd(taxB)) addAccountBreakdown(headerInAccId, false, BigDecimal.ZERO, taxB)
            }

            val negTaxable = taxableB.negate()
            val negTax = taxB.negate()
            val negNet = netB.negate()
            docRows += TaxDocumentLineDto(
                sourceType = "PURCHASE_RETURN",
                sourceId = ret.id,
                documentNo = ret.invoiceNo,
                date = ret.date,
                partnerOrPayee = supName,
                taxCode = tCode,
                taxType = tType,
                taxRate = ret.taxRate,
                isTaxInclusive = ret.isTaxInclusive,
                isTaxExempt = ret.isTaxExempt,
                taxableAmount = round2(negTaxable),
                taxAmount = round2(negTax),
                netAmount = round2(negNet),
                taxDirection = "INPUT",
                taxableAmountDecimal = fmtDec(negTaxable),
                taxAmountDecimal = fmtDec(negTax),
                netAmountDecimal = fmtDec(negNet)
            )
        }

        // 5. Expenses (Posted - recoverable input tax)
        for (exp in dao.getExpenses()) {
            if (exp.status != "posted") continue
            if (filter.fromDate != null && exp.date < filter.fromDate) continue
            if (filter.toDate != null && exp.date > filter.toDate) continue
            if (filter.branchId != null && exp.branchId != filter.branchId) continue
            if (filter.customerId != null || filter.supplierId != null) continue

            val fx = exp.exchangeRate
            val taxableB = toBaseBdExact(if (exp.taxableAmount > 0.0 || exp.isTaxInclusive) exp.taxableAmount else exp.amount, fx)
            val taxB = toBaseBdExact(exp.taxAmount, fx)
            val netB = if (exp.baseNetAmount > 0.0) MoneyMath.bdExact(exp.baseNetAmount) else toBaseBdExact(exp.netAmount, fx)
            val tCode = exp.taxCode.ifBlank { if (!isExactZeroBd(taxB)) "VAT15" else "ZERO" }
            val tType = exp.taxType.ifBlank { if (!isExactZeroBd(taxB)) "VAT" else "ZERO_RATED" }

            expenseTaxableTot = expenseTaxableTot.add(taxableB)
            expenseInputTax = expenseInputTax.add(taxB)
            if (exp.isTaxExempt || tType == "EXEMPT") exemptPurchTot = exemptPurchTot.add(taxableB)
            else if (tType == "ZERO_RATED" || exp.taxRate == 0.0) zeroPurchTot = zeroPurchTot.add(taxableB)

            addBreakdown(exp.date, tCode, exp.taxName.ifBlank { tCode }, tType, exp.taxRate, BigDecimal.ZERO, BigDecimal.ZERO, taxableB, taxB, true)
            if (!isExactZeroBd(taxB)) {
                val expInAccId = resolveTaxAccountStrict(exp.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
                addAccountBreakdown(expInAccId, false, taxB, BigDecimal.ZERO)
            }

            docRows += TaxDocumentLineDto(
                sourceType = "EXPENSE",
                sourceId = exp.id,
                documentNo = exp.no,
                date = exp.date,
                partnerOrPayee = exp.payeeName ?: exp.categoryName,
                taxCode = tCode,
                taxType = tType,
                taxRate = exp.taxRate,
                isTaxInclusive = exp.isTaxInclusive,
                isTaxExempt = exp.isTaxExempt,
                taxableAmount = round2(taxableB),
                taxAmount = round2(taxB),
                netAmount = round2(netB),
                taxDirection = if (exp.isTaxExempt) "EXEMPT" else if (isExactZeroBd(taxB)) "ZERO" else "INPUT",
                taxableAmountDecimal = fmtDec(taxableB),
                taxAmountDecimal = fmtDec(taxB),
                netAmountDecimal = fmtDec(netB)
            )
        }

        // Manual / Opening tax adjustments from GL (lookup reversal originals across ALL dates!)
        val outAccIds = discovered.outTaxAccountIds
        val inAccIds = discovered.inTaxAccountIds
        val allNonDraftJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
        val allJesById = allNonDraftJes.associateBy { it.id }
        val resolvedMap = if (filter.branchId != null) bCtx.resolver.resolveJournalEntries(allNonDraftJes) else emptyMap()
        val periodJes = allNonDraftJes.filter {
            (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate)
        }
        val excludedTaxSources = setOf(
            "INVOICE_SALES", "SALES_INVOICE", "SALES_RETURN",
            "INVOICE_PURCHASE", "PURCHASE_INVOICE", "PURCHASE_RETURN", "EXPENSE"
        )
        val manualJeIds = periodJes
            .filter { je ->
                if (filter.branchId != null && resolvedMap[je.id]?.effectiveBranchId != filter.branchId) return@filter false
                if (je.sourceType in excludedTaxSources) return@filter false
                if (je.sourceType == "REVERSAL" && je.reversalOfId != null) {
                    var orig = allJesById[je.reversalOfId]
                    val visited = hashSetOf(je.id)
                    var hop = 0
                    while (orig != null && orig.sourceType == "REVERSAL" && orig.reversalOfId != null && hop < 5) {
                        if (!visited.add(orig.id)) break
                        orig = allJesById[orig.reversalOfId]
                        hop++
                    }
                    if (orig?.sourceType in excludedTaxSources) return@filter false
                }
                true
            }
            .map { it.id }
            .toSet()

        var manualTaxAdj = BigDecimal.ZERO
        for (jl in dao.getAllJournalLines()) {
            if (jl.journalEntryId !in manualJeIds) continue
            val acc = accountsById[jl.accountId] ?: continue
            val inOut = jl.accountId in outAccIds
            val inIn = jl.accountId in inAccIds
            if (!inOut && !inIn) continue
            val jlCredit = MoneyMath.bdExact(jl.credit)
            val jlDebit = MoneyMath.bdExact(jl.debit)
            val creditMinusDebit = jlCredit.subtract(jlDebit)
            val debitMinusCredit = jlDebit.subtract(jlCredit)
            val isOutputAccount = when {
                inOut && !inIn -> true
                inIn && !inOut -> false
                else -> acc.normalBalance == "CREDIT"
            }
            val signedInAccountDir = if (isOutputAccount) creditMinusDebit else debitMinusCredit
            val netPayableImpact = if (isOutputAccount) creditMinusDebit else debitMinusCredit.negate()
            manualTaxAdj = manualTaxAdj.add(netPayableImpact)

            val accEntry = byAccountMap.getOrPut(jl.accountId) {
                MutableTaxAccountAcc(
                    accountId = jl.accountId,
                    accountCode = acc.code,
                    accountName = acc.name,
                    isOutputSide = isOutputAccount
                )
            }
            accEntry.manualAdj = accEntry.manualAdj.add(signedInAccountDir)
        }

        val netSalesTaxable = salesTaxableTot.subtract(salesRetTaxableTot)
        val netOutputTax = taxCollectedGross.subtract(salesRetTaxReduction)
        val netInputTaxable = purchTaxableTot.subtract(purchRetTaxableTot).add(expenseTaxableTot)
        val netRecoverableInputTax = purchInputTaxGross.subtract(purchRetTaxReduction).add(expenseInputTax)
        val netTaxPayable = netOutputTax.subtract(netRecoverableInputTax).add(manualTaxAdj)

        val netSubledgerByAcc = HashMap<Int, BigDecimal>()
        for ((accId, accVal) in byAccountMap) {
            netSubledgerByAcc[accId] = accVal.grossTax.subtract(accVal.returnReduction)
        }

        val filteredDocRows = docRows.filter { r ->
            (filter.search == null || r.partnerOrPayee.contains(filter.search, true) || r.documentNo.toString().contains(filter.search) || r.taxCode.contains(filter.search, true)) &&
                (filter.taxConfigId == null || taxConfigsById[filter.taxConfigId]?.code == r.taxCode)
        }.sortedWith(compareByDescending<TaxDocumentLineDto> { it.date }.thenByDescending { it.documentNo })

        val dto = TaxReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            branchId = filter.branchId,
            salesTaxableAmount = round2(salesTaxableTot),
            salesReturnsTaxableAmount = round2(salesRetTaxableTot),
            netSalesTaxableAmount = round2(netSalesTaxable),
            taxCollectedGross = round2(taxCollectedGross),
            salesReturnTaxReduction = round2(salesRetTaxReduction),
            netOutputTax = round2(netOutputTax),
            purchaseTaxableAmount = round2(purchTaxableTot),
            purchaseReturnsTaxableAmount = round2(purchRetTaxableTot),
            expenseTaxableAmount = round2(expenseTaxableTot),
            netInputTaxableAmount = round2(netInputTaxable),
            purchaseInputTaxGross = round2(purchInputTaxGross),
            purchaseReturnTaxReduction = round2(purchRetTaxReduction),
            expenseInputTax = round2(expenseInputTax),
            netRecoverableInputTax = round2(netRecoverableInputTax),
            netTaxPayable = round2(netTaxPayable),
            exemptSalesTotal = round2(exemptSalesTot),
            zeroRatedSalesTotal = round2(zeroSalesTot),
            exemptPurchasesTotal = round2(exemptPurchTot),
            zeroRatedPurchasesTotal = round2(zeroPurchTot),
            manualTaxAdjustments = round2(manualTaxAdj),
            byRate = byRateMap.values.map {
                val netT = it.outputTax.subtract(it.inputTax)
                TaxRateBreakdownDto(
                    taxCode = it.taxCode,
                    taxName = it.taxName,
                    taxType = it.taxType,
                    taxRate = it.taxRate,
                    documentCount = it.count,
                    salesTaxableAmount = round2(it.salesTaxable),
                    outputTaxAmount = round2(it.outputTax),
                    purchaseTaxableAmount = round2(it.purchTaxable),
                    inputTaxAmount = round2(it.inputTax),
                    netTaxAmount = round2(netT),
                    salesTaxableAmountDecimal = fmtDec(it.salesTaxable),
                    outputTaxAmountDecimal = fmtDec(it.outputTax),
                    purchaseTaxableAmountDecimal = fmtDec(it.purchTaxable),
                    inputTaxAmountDecimal = fmtDec(it.inputTax),
                    netTaxAmountDecimal = fmtDec(netT)
                )
            }.sortedByDescending { it.taxRate },
            byPeriod = byPeriodMap.values.map {
                val netT = it.outputTax.subtract(it.inputTax)
                TaxPeriodBreakdownDto(
                    periodLabel = it.periodLabel,
                    salesTaxable = round2(it.salesTaxable),
                    outputTax = round2(it.outputTax),
                    purchaseTaxable = round2(it.purchTaxable),
                    inputTax = round2(it.inputTax),
                    netTaxPayable = round2(netT),
                    salesTaxableDecimal = fmtDec(it.salesTaxable),
                    outputTaxDecimal = fmtDec(it.outputTax),
                    purchaseTaxableDecimal = fmtDec(it.purchTaxable),
                    inputTaxDecimal = fmtDec(it.inputTax),
                    netTaxPayableDecimal = fmtDec(netT)
                )
            }.sortedBy { it.periodLabel },
            byAccount = byAccountMap.values.map {
                val netSub = it.grossTax.subtract(it.returnReduction)
                val netAcc = netSub.add(it.manualAdj)
                TaxAccountBreakdownDto(
                    accountId = it.accountId,
                    accountCode = it.accountCode,
                    accountName = it.accountName,
                    isOutputSide = it.isOutputSide,
                    grossTaxAmount = round2(it.grossTax),
                    returnTaxReduction = round2(it.returnReduction),
                    netSubledgerTax = round2(netSub),
                    manualAdjustments = round2(it.manualAdj),
                    netAccountTax = round2(netAcc),
                    grossTaxAmountDecimal = fmtDec(it.grossTax),
                    returnTaxReductionDecimal = fmtDec(it.returnReduction),
                    netSubledgerTaxDecimal = fmtDec(netSub),
                    manualAdjustmentsDecimal = fmtDec(it.manualAdj),
                    netAccountTaxDecimal = fmtDec(netAcc)
                )
            }.sortedBy { it.accountCode },
            totalRows = filteredDocRows.size,
            page = filter.page,
            pageSize = filter.pageSize,
            documents = paginate(filteredDocRows, filter.page, filter.pageSize),
            salesTaxableAmountDecimal = fmtDec(salesTaxableTot),
            salesReturnsTaxableAmountDecimal = fmtDec(salesRetTaxableTot),
            netSalesTaxableAmountDecimal = fmtDec(netSalesTaxable),
            taxCollectedGrossDecimal = fmtDec(taxCollectedGross),
            salesReturnTaxReductionDecimal = fmtDec(salesRetTaxReduction),
            netOutputTaxDecimal = fmtDec(netOutputTax),
            purchaseTaxableAmountDecimal = fmtDec(purchTaxableTot),
            purchaseReturnsTaxableAmountDecimal = fmtDec(purchRetTaxableTot),
            expenseTaxableAmountDecimal = fmtDec(expenseTaxableTot),
            netInputTaxableAmountDecimal = fmtDec(netInputTaxable),
            purchaseInputTaxGrossDecimal = fmtDec(purchInputTaxGross),
            purchaseReturnTaxReductionDecimal = fmtDec(purchRetTaxReduction),
            expenseInputTaxDecimal = fmtDec(expenseInputTax),
            netRecoverableInputTaxDecimal = fmtDec(netRecoverableInputTax),
            netTaxPayableDecimal = fmtDec(netTaxPayable),
            exemptSalesTotalDecimal = fmtDec(exemptSalesTot),
            zeroRatedSalesTotalDecimal = fmtDec(zeroSalesTot),
            exemptPurchasesTotalDecimal = fmtDec(exemptPurchTot),
            zeroRatedPurchasesTotalDecimal = fmtDec(zeroPurchTot),
            manualTaxAdjustmentsDecimal = fmtDec(manualTaxAdj)
        )

        return TaxReportInternalResult(
            dto = dto,
            netOutputTaxExact = netOutputTax,
            netRecoverableInputTaxExact = netRecoverableInputTax,
            netTaxPayableExact = netTaxPayable,
            manualTaxAdjExact = manualTaxAdj,
            netSubledgerTaxByAccount = netSubledgerByAcc
        )
    }

    suspend fun getTaxReconciliationReport(rawFilter: ReportFilterRequest): TaxReconciliationReportDto {
        val filter = normalizeFilter(rawFilter)
        val bCtx = buildBranchContext(filter.branchId, filter.warehouseId)
        val taxInternal = computeTaxReportInternal(filter.copy(page = 1, pageSize = 500), bCtx)
        val taxReport = taxInternal.dto

        val allAccounts = dao.getAccounts()
        val accountsById = allAccounts.associateBy { it.id }
        val taxConfigs = dao.getTaxConfigs()
        val taxConfigsById = taxConfigs.associateBy { it.id }
        val discovered = discoverTaxAccounts(allAccounts, taxConfigs)
        val defaultOutId = discovered.defaultOutId
        val defaultInId = discovered.defaultInId
        val outTaxAccountIds = discovered.outTaxAccountIds
        val inTaxAccountIds = discovered.inTaxAccountIds
        val extraTaxAccountIds = discovered.extraTaxAccountIds
        val allTaxAccountIds = discovered.allTaxAccountIds
        val allTaxAccountSet = allTaxAccountIds.toSet()

        val discrepancies = mutableListOf<TaxReconciliationDiscrepancyDto>()

        // Configuration health checks (active configs referencing missing/inactive/non-leaf accounts)
        for (tc in taxConfigs) {
            if (!tc.isActive) continue
            tc.salesAccountId?.let { id ->
                val acc = accountsById[id]
                if (acc == null || !acc.isActive || !acc.isLeaf) {
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "WARNING",
                        sourceType = "TAX_CONFIG",
                        sourceId = tc.id,
                        documentNo = null,
                        date = "",
                        description = "حساب ضريبة المخرجات (${tc.code}) غير صالح أو غير نشط/غير فرعي",
                        expectedAmount = 0.0,
                        recordedAmount = 0.0,
                        difference = 0.0,
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = "0.00",
                        differenceDecimal = "0.00"
                    )
                }
            }
            tc.purchaseAccountId?.let { id ->
                val acc = accountsById[id]
                if (acc == null || !acc.isActive || !acc.isLeaf) {
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "WARNING",
                        sourceType = "TAX_CONFIG",
                        sourceId = tc.id,
                        documentNo = null,
                        date = "",
                        description = "حساب ضريبة المدخلات (${tc.code}) غير صالح أو غير نشط/غير فرعي",
                        expectedAmount = 0.0,
                        recordedAmount = 0.0,
                        difference = 0.0,
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = "0.00",
                        differenceDecimal = "0.00"
                    )
                }
            }
        }
        val dualMappedIds = outTaxAccountIds.intersect(inTaxAccountIds)
        for (dualId in dualMappedIds) {
            val acc = accountsById[dualId]
            discrepancies += TaxReconciliationDiscrepancyDto(
                severity = "WARNING",
                sourceType = "TAX_ACCOUNT_DUAL",
                sourceId = dualId,
                documentNo = null,
                date = "",
                description = "الحساب الضريبي ${acc?.code ?: dualId} مربوط لكلٍ من المخرجات والمدخلات معاً",
                expectedAmount = 0.0,
                recordedAmount = 0.0,
                difference = 0.0,
                expectedAmountDecimal = "0.00",
                recordedAmountDecimal = "0.00",
                differenceDecimal = "0.00"
            )
        }

        // 1. Source document snapshot per tax account (exact BigDecimal)
        val snapshotNetByAcc = HashMap<Int, BigDecimal>()
        fun addSnap(accId: Int?, signedTax: BigDecimal) {
            if (accId == null || isExactZeroBd(signedTax)) return
            snapshotNetByAcc[accId] = (snapshotNetByAcc[accId] ?: BigDecimal.ZERO).add(signedTax)
        }

        val salesById = dao.getSalesInvoices().associateBy { it.id }
        val purchById = dao.getPurchaseInvoices().associateBy { it.id }
        val salesItemsByInv = dao.getAllSalesInvoiceItems().groupBy { it.invoiceId }
        val salesRetItemsById = dao.getAllSalesReturnItems().groupBy { it.salesReturnId }
        val purchItemsByInv = dao.getAllPurchaseInvoiceItems().groupBy { it.invoiceId }
        val purchRetItemsById = dao.getAllPurchaseReturnItems().groupBy { it.purchaseReturnId }

        val allNonDraftJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
        val allJesById = allNonDraftJes.associateBy { it.id }
        val jeBranchResAll = bCtx.resolver.resolveJournalEntries(allNonDraftJes)
        val jeBySource = allNonDraftJes.groupBy { it.sourceType to it.sourceId }
        val allJeLines = dao.getAllJournalLines().groupBy { it.journalEntryId }

        fun checkDocBranchAndDate(
            sourceType: String,
            sourceId: Int,
            docNo: Int,
            docDate: String,
            docBranchId: Int?,
            jes: List<JournalEntryEntity>
        ) {
            if (docBranchId == null && filter.branchId == null) {
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "WARNING",
                    sourceType = "UNRESOLVABLE_BRANCH",
                    sourceId = sourceId,
                    documentNo = docNo,
                    date = docDate,
                    description = "تعذر تحديد فرع المستند ($sourceType #$docNo) لغياب بيانات الفرع والمستودع",
                    expectedAmount = 0.0,
                    recordedAmount = 0.0,
                    difference = 0.0,
                    expectedAmountDecimal = "0.00",
                    recordedAmountDecimal = "0.00",
                    differenceDecimal = "0.00"
                )
            }
            if (jes.size > 1) {
                val expBd = BigDecimal.ONE
                val recBd = BigDecimal(jes.size)
                val diffBd = recBd.subtract(expBd)
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = sourceType,
                    sourceId = sourceId,
                    documentNo = docNo,
                    date = docDate,
                    description = "تعدد القيود المحاسبية ($sourceType #$docNo: ${jes.size} قيود)",
                    expectedAmount = round2(expBd),
                    recordedAmount = round2(recBd),
                    difference = round2(diffBd),
                    expectedAmountDecimal = fmtDec(expBd),
                    recordedAmountDecimal = fmtDec(recBd),
                    differenceDecimal = fmtDec(diffBd)
                )
            }
            for (je in jes) {
                if ((filter.fromDate != null && je.date < filter.fromDate) || (filter.toDate != null && je.date > filter.toDate)) {
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "ERROR",
                        sourceType = sourceType,
                        sourceId = sourceId,
                        documentNo = docNo,
                        date = je.date,
                        description = "تاريخ القيد (${je.date}) خارج نطاق فلتر التقرير للمستند #$docNo (${docDate})",
                        expectedAmount = 0.0,
                        recordedAmount = 0.0,
                        difference = 0.0,
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = "0.00",
                        differenceDecimal = "0.00"
                    )
                }
                val jeRes = jeBranchResAll[je.id]
                val jeBr = jeRes?.effectiveBranchId
                if (jeRes == null || jeRes.isUnresolvable) {
                    if (filter.branchId == null) {
                        discrepancies += TaxReconciliationDiscrepancyDto(
                            severity = "WARNING",
                            sourceType = "UNRESOLVABLE_BRANCH",
                            sourceId = je.id,
                            documentNo = je.entryNo,
                            date = je.date,
                            description = "تعذر تحديد فرع القيد #${je.entryNo} للمستند ($sourceType #$docNo)",
                            expectedAmount = 0.0,
                            recordedAmount = 0.0,
                            difference = 0.0,
                            expectedAmountDecimal = "0.00",
                            recordedAmountDecimal = "0.00",
                            differenceDecimal = "0.00"
                        )
                    }
                } else if ((docBranchId != null && jeBr != docBranchId) || jeRes.hasBranchConflict) {
                    val expectedBr = docBranchId ?: jeRes.docBranchId ?: 0
                    val recBr = jeRes.headerBranchId ?: jeBr ?: 0
                    val brDiff = expectedBr - recBr
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "ERROR",
                        sourceType = sourceType,
                        sourceId = sourceId,
                        documentNo = docNo,
                        date = docDate,
                        description = "فرع القيد ($recBr) يختلف عن فرع المستند ($expectedBr) للمستند #$docNo",
                        expectedAmount = expectedBr.toDouble(),
                        recordedAmount = recBr.toDouble(),
                        difference = brDiff.toDouble(),
                        expectedAmountDecimal = fmtDec(BigDecimal(expectedBr)),
                        recordedAmountDecimal = fmtDec(BigDecimal(recBr)),
                        differenceDecimal = fmtDec(BigDecimal(brDiff))
                    )
                }
            }
        }

        val postedSalesIdsInScope = hashSetOf<Int>()
        val postedSalesRetIdsInScope = hashSetOf<Int>()
        val postedPurchIdsInScope = hashSetOf<Int>()
        val postedPurchRetIdsInScope = hashSetOf<Int>()
        val postedExpIdsInScope = hashSetOf<Int>()

        // Sales Invoices
        for (inv in salesById.values) {
            if (inv.status != "posted") continue
            if (filter.fromDate != null && inv.date < filter.fromDate) continue
            if (filter.toDate != null && inv.date > filter.toDate) continue
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) continue
            postedSalesIdsInScope.add(inv.id)
            val docBranch = bCtx.resolveDocBranch(inv.branchId, inv.warehouseId)

            val fx = inv.exchangeRate
            val baseTax = toBaseBdExact(inv.taxAmount, fx)
            val headerAccId = resolveTaxAccountStrict(inv.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
            val items = salesItemsByInv[inv.id].orEmpty()
            if (items.any { it.taxAmount > 0.0 }) {
                var sumLineTax = BigDecimal.ZERO
                for (it in items) {
                    val lt = toBaseBdExact(it.taxAmount, fx)
                    sumLineTax = sumLineTax.add(lt)
                    val accId = resolveTaxAccountStrict(it.taxConfigId ?: inv.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
                    addSnap(accId, lt)
                }
                val diff = baseTax.subtract(sumLineTax)
                if (!isExactZeroBd(diff)) addSnap(headerAccId, diff)
            } else {
                addSnap(headerAccId, baseTax)
            }

            val jes = (jeBySource["INVOICE_SALES" to inv.id].orEmpty() + jeBySource["SALES_INVOICE" to inv.id].orEmpty())
                .filter { it.status == "posted" }
            checkDocBranchAndDate("SALES_INVOICE", inv.id, inv.no, inv.date, docBranch, jes)
            var jeTaxAmt = BigDecimal.ZERO
            for (je in jes) {
                for (l in allJeLines[je.id].orEmpty()) {
                    if (l.accountId in outTaxAccountIds) {
                        jeTaxAmt = jeTaxAmt.add(MoneyMath.bdExact(l.credit).subtract(MoneyMath.bdExact(l.debit)))
                    }
                }
            }
            val amtDiff = baseTax.subtract(jeTaxAmt)
            if (!isZeroRounded2Bd(amtDiff)) {
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = "SALES_INVOICE",
                    sourceId = inv.id,
                    documentNo = inv.no,
                    date = inv.date,
                    description = "اختلاف ضريبة المخرجات بين فاتورة المبيعات #${inv.no} والقيد المحاسبي",
                    expectedAmount = round2(baseTax),
                    recordedAmount = round2(jeTaxAmt),
                    difference = round2(amtDiff),
                    expectedAmountDecimal = fmtDec(baseTax),
                    recordedAmountDecimal = fmtDec(jeTaxAmt),
                    differenceDecimal = fmtDec(amtDiff)
                )
            }
        }

        // Sales Returns
        for (ret in dao.getSalesReturns()) {
            if (ret.status != "posted") continue
            if (filter.fromDate != null && ret.date < filter.fromDate) continue
            if (filter.toDate != null && ret.date > filter.toDate) continue
            val fallbackSaleBranch = salesById[ret.saleId]?.let { s -> bCtx.resolveDocBranch(s.branchId, s.warehouseId) }
            val docBranch = bCtx.resolveDocBranch(null, ret.warehouseId) ?: fallbackSaleBranch
            if (!bCtx.matchesBranch(docBranch, ret.warehouseId)) continue
            postedSalesRetIdsInScope.add(ret.id)

            val fx = ret.exchangeRate
            val baseTax = toBaseBdExact(ret.taxAmount, fx)
            val headerAccId = resolveTaxAccountStrict(ret.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
            val items = salesRetItemsById[ret.id].orEmpty()
            if (items.any { it.taxAmount > 0.0 }) {
                var sumLineTax = BigDecimal.ZERO
                for (it in items) {
                    val lt = toBaseBdExact(it.taxAmount, fx)
                    sumLineTax = sumLineTax.add(lt)
                    val accId = resolveTaxAccountStrict(it.taxConfigId ?: ret.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
                    addSnap(accId, lt.negate())
                }
                val diff = baseTax.subtract(sumLineTax)
                if (!isExactZeroBd(diff)) addSnap(headerAccId, diff.negate())
            } else {
                addSnap(headerAccId, baseTax.negate())
            }

            val jes = jeBySource["SALES_RETURN" to ret.id].orEmpty().filter { it.status == "posted" }
            checkDocBranchAndDate("SALES_RETURN", ret.id, ret.invoiceNo, ret.date, docBranch, jes)
            var jeTaxAmt = BigDecimal.ZERO
            for (je in jes) {
                for (l in allJeLines[je.id].orEmpty()) {
                    if (l.accountId in outTaxAccountIds) {
                        jeTaxAmt = jeTaxAmt.add(MoneyMath.bdExact(l.debit).subtract(MoneyMath.bdExact(l.credit)))
                    }
                }
            }
            val amtDiff = baseTax.subtract(jeTaxAmt)
            if (!isZeroRounded2Bd(amtDiff)) {
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = "SALES_RETURN",
                    sourceId = ret.id,
                    documentNo = ret.invoiceNo,
                    date = ret.date,
                    description = "اختلاف ضريبة مردود المبيعات #${ret.invoiceNo} مع القيد المحاسبي",
                    expectedAmount = round2(baseTax),
                    recordedAmount = round2(jeTaxAmt),
                    difference = round2(amtDiff),
                    expectedAmountDecimal = fmtDec(baseTax),
                    recordedAmountDecimal = fmtDec(jeTaxAmt),
                    differenceDecimal = fmtDec(amtDiff)
                )
            }
        }

        // Purchase Invoices
        for (inv in purchById.values) {
            if (inv.status != "posted") continue
            if (filter.fromDate != null && inv.date < filter.fromDate) continue
            if (filter.toDate != null && inv.date > filter.toDate) continue
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) continue
            postedPurchIdsInScope.add(inv.id)
            val docBranch = bCtx.resolveDocBranch(inv.branchId, inv.warehouseId)

            val fx = inv.exchangeRate
            val baseTax = toBaseBdExact(inv.taxAmount, fx)
            val headerAccId = resolveTaxAccountStrict(inv.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            val items = purchItemsByInv[inv.id].orEmpty()
            if (items.any { it.taxAmount > 0.0 }) {
                var sumLineTax = BigDecimal.ZERO
                for (it in items) {
                    val lt = toBaseBdExact(it.taxAmount, fx)
                    sumLineTax = sumLineTax.add(lt)
                    val accId = resolveTaxAccountStrict(it.taxConfigId ?: inv.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
                    addSnap(accId, lt)
                }
                val diff = baseTax.subtract(sumLineTax)
                if (!isExactZeroBd(diff)) addSnap(headerAccId, diff)
            } else {
                addSnap(headerAccId, baseTax)
            }

            val jes = (jeBySource["INVOICE_PURCHASE" to inv.id].orEmpty() + jeBySource["PURCHASE_INVOICE" to inv.id].orEmpty())
                .filter { it.status == "posted" }
            checkDocBranchAndDate("PURCHASE_INVOICE", inv.id, inv.invoiceNo, inv.date, docBranch, jes)
            var jeTaxAmt = BigDecimal.ZERO
            for (je in jes) {
                for (l in allJeLines[je.id].orEmpty()) {
                    if (l.accountId in inTaxAccountIds) {
                        jeTaxAmt = jeTaxAmt.add(MoneyMath.bdExact(l.debit).subtract(MoneyMath.bdExact(l.credit)))
                    }
                }
            }
            val amtDiff = baseTax.subtract(jeTaxAmt)
            if (!isZeroRounded2Bd(amtDiff)) {
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = "PURCHASE_INVOICE",
                    sourceId = inv.id,
                    documentNo = inv.invoiceNo,
                    date = inv.date,
                    description = "اختلاف ضريبة المدخلات بين فاتورة المشتريات #${inv.invoiceNo} والقيد المحاسبي",
                    expectedAmount = round2(baseTax),
                    recordedAmount = round2(jeTaxAmt),
                    difference = round2(amtDiff),
                    expectedAmountDecimal = fmtDec(baseTax),
                    recordedAmountDecimal = fmtDec(jeTaxAmt),
                    differenceDecimal = fmtDec(amtDiff)
                )
            }
        }

        // Purchase Returns
        for (ret in dao.getPurchaseReturns()) {
            if (ret.status != "posted") continue
            if (filter.fromDate != null && ret.date < filter.fromDate) continue
            if (filter.toDate != null && ret.date > filter.toDate) continue
            val fallbackPurchBranch = purchById[ret.purchaseId]?.let { p -> bCtx.resolveDocBranch(p.branchId, p.warehouseId) }
            val docBranch = bCtx.resolveDocBranch(null, ret.warehouseId) ?: fallbackPurchBranch
            if (!bCtx.matchesBranch(docBranch, ret.warehouseId)) continue
            postedPurchRetIdsInScope.add(ret.id)

            val fx = ret.exchangeRate
            val baseTax = toBaseBdExact(ret.taxAmount, fx)
            val headerAccId = resolveTaxAccountStrict(ret.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            val items = purchRetItemsById[ret.id].orEmpty()
            if (items.any { it.taxAmount > 0.0 }) {
                var sumLineTax = BigDecimal.ZERO
                for (it in items) {
                    val lt = toBaseBdExact(it.taxAmount, fx)
                    sumLineTax = sumLineTax.add(lt)
                    val accId = resolveTaxAccountStrict(it.taxConfigId ?: ret.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
                    addSnap(accId, lt.negate())
                }
                val diff = baseTax.subtract(sumLineTax)
                if (!isExactZeroBd(diff)) addSnap(headerAccId, diff.negate())
            } else {
                addSnap(headerAccId, baseTax.negate())
            }

            val jes = jeBySource["PURCHASE_RETURN" to ret.id].orEmpty().filter { it.status == "posted" }
            checkDocBranchAndDate("PURCHASE_RETURN", ret.id, ret.invoiceNo, ret.date, docBranch, jes)
            var jeTaxAmt = BigDecimal.ZERO
            for (je in jes) {
                for (l in allJeLines[je.id].orEmpty()) {
                    if (l.accountId in inTaxAccountIds) {
                        jeTaxAmt = jeTaxAmt.add(MoneyMath.bdExact(l.credit).subtract(MoneyMath.bdExact(l.debit)))
                    }
                }
            }
            val amtDiff = baseTax.subtract(jeTaxAmt)
            if (!isZeroRounded2Bd(amtDiff)) {
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = "PURCHASE_RETURN",
                    sourceId = ret.id,
                    documentNo = ret.invoiceNo,
                    date = ret.date,
                    description = "اختلاف ضريبة مردود المشتريات #${ret.invoiceNo} مع القيد المحاسبي",
                    expectedAmount = round2(baseTax),
                    recordedAmount = round2(jeTaxAmt),
                    difference = round2(amtDiff),
                    expectedAmountDecimal = fmtDec(baseTax),
                    recordedAmountDecimal = fmtDec(jeTaxAmt),
                    differenceDecimal = fmtDec(amtDiff)
                )
            }
        }

        // Expenses (Posted)
        for (exp in dao.getExpenses()) {
            if (exp.status != "posted") continue
            if (filter.fromDate != null && exp.date < filter.fromDate) continue
            if (filter.toDate != null && exp.date > filter.toDate) continue
            if (filter.branchId != null && exp.branchId != filter.branchId) continue
            postedExpIdsInScope.add(exp.id)
            val docBranch = exp.branchId

            val baseTax = toBaseBdExact(exp.taxAmount, exp.exchangeRate)
            val accId = resolveTaxAccountStrict(exp.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            addSnap(accId, baseTax)

            val jes = buildList {
                exp.journalEntryId?.let { jid -> allJesById[jid]?.let { add(it) } }
                jeBySource["EXPENSE" to exp.id].orEmpty().forEach { if (none { ex -> ex.id == it.id }) add(it) }
            }.filter { it.status == "posted" }
            checkDocBranchAndDate("EXPENSE", exp.id, exp.no, exp.date, docBranch, jes)
            var jeTaxAmt = BigDecimal.ZERO
            for (je in jes) {
                for (l in allJeLines[je.id].orEmpty()) {
                    if (l.accountId in inTaxAccountIds) {
                        jeTaxAmt = jeTaxAmt.add(MoneyMath.bdExact(l.debit).subtract(MoneyMath.bdExact(l.credit)))
                    }
                }
            }
            val amtDiff = baseTax.subtract(jeTaxAmt)
            if (!isZeroRounded2Bd(amtDiff)) {
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = "EXPENSE",
                    sourceId = exp.id,
                    documentNo = exp.no,
                    date = exp.date,
                    description = "اختلاف ضريبة المدخلات في المصروف #${exp.no} مع القيد المحاسبي",
                    expectedAmount = round2(baseTax),
                    recordedAmount = round2(jeTaxAmt),
                    difference = round2(amtDiff),
                    expectedAmountDecimal = fmtDec(baseTax),
                    recordedAmountDecimal = fmtDec(jeTaxAmt),
                    differenceDecimal = fmtDec(amtDiff)
                )
            }
        }

        // 2. Period Tax Journal Lines & Orphan/Manual/Reversal/Branch Inspection
        val periodJes = allNonDraftJes.filter { je ->
            val jeRes = jeBranchResAll[je.id]
            val matchesBr = filter.branchId == null || jeRes?.effectiveBranchId == filter.branchId
            matchesBr &&
                (filter.fromDate == null || je.date >= filter.fromDate) &&
                (filter.toDate == null || je.date <= filter.toDate)
        }
        val periodJeIds = periodJes.map { it.id }.toSet()

        val subledgerTaxSources = setOf(
            "INVOICE_SALES", "SALES_INVOICE", "SALES_RETURN",
            "INVOICE_PURCHASE", "PURCHASE_INVOICE", "PURCHASE_RETURN", "EXPENSE"
        )
        val automatedTaxSources = subledgerTaxSources + "REVERSAL"
        val manualAdjByAcc = HashMap<Int, BigDecimal>()
        val flaggedUnresolvableJeIds = discrepancies
            .filter { it.sourceType == "UNRESOLVABLE_BRANCH" }
            .map { it.sourceId }
            .toHashSet()

        for (je in periodJes) {
            val taxTouchLines = allJeLines[je.id].orEmpty().filter { it.accountId in allTaxAccountSet }
            if (taxTouchLines.isEmpty()) continue

            val jeRes = jeBranchResAll[je.id]
            if (filter.branchId == null && (jeRes == null || jeRes.isUnresolvable) && flaggedUnresolvableJeIds.add(je.id)) {
                val grossMove = taxTouchLines.fold(BigDecimal.ZERO) { a, l ->
                    a.add(MoneyMath.bdExact(l.debit)).add(MoneyMath.bdExact(l.credit))
                }
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "WARNING",
                    sourceType = "UNRESOLVABLE_BRANCH",
                    sourceId = je.id,
                    documentNo = je.entryNo,
                    date = je.date,
                    description = "قيد ضريبي #${je.entryNo} بدون فرع محدد (غير قابل للتحديد)",
                    expectedAmount = 0.0,
                    recordedAmount = round2(grossMove),
                    difference = round2(grossMove),
                    expectedAmountDecimal = "0.00",
                    recordedAmountDecimal = fmtDec(grossMove),
                    differenceDecimal = fmtDec(grossMove)
                )
            }

            if (je.sourceType !in automatedTaxSources) {
                var grossMove = BigDecimal.ZERO
                for (l in taxTouchLines) {
                    val lDebit = MoneyMath.bdExact(l.debit)
                    val lCredit = MoneyMath.bdExact(l.credit)
                    grossMove = grossMove.add(lDebit).add(lCredit)
                    val acc = accountsById[l.accountId] ?: continue
                    val signed = if (acc.normalBalance == "CREDIT") {
                        lCredit.subtract(lDebit)
                    } else {
                        lDebit.subtract(lCredit)
                    }
                    manualAdjByAcc[l.accountId] = (manualAdjByAcc[l.accountId] ?: BigDecimal.ZERO).add(signed)
                }
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "WARNING",
                    sourceType = je.sourceType,
                    sourceId = je.id,
                    documentNo = je.entryNo,
                    date = je.date,
                    description = "قيد يدوي/تسوية يؤثر على حساب الضريبة (${je.description})",
                    expectedAmount = 0.0,
                    recordedAmount = round2(grossMove),
                    difference = round2(grossMove),
                    expectedAmountDecimal = "0.00",
                    recordedAmountDecimal = fmtDec(grossMove),
                    differenceDecimal = fmtDec(grossMove)
                )
            } else if (je.sourceType == "REVERSAL") {
                var rootOrig = je.reversalOfId?.let { allJesById[it] }
                val visitedRev = hashSetOf(je.id)
                var hop = 0
                while (rootOrig != null && rootOrig.sourceType == "REVERSAL" && rootOrig.reversalOfId != null && hop < 5) {
                    if (!visitedRev.add(rootOrig.id)) break
                    rootOrig = allJesById[rootOrig.reversalOfId]
                    hop++
                }
                if (rootOrig == null || rootOrig.sourceType !in subledgerTaxSources) {
                    var grossMove = BigDecimal.ZERO
                    for (l in taxTouchLines) {
                        val lDebit = MoneyMath.bdExact(l.debit)
                        val lCredit = MoneyMath.bdExact(l.credit)
                        grossMove = grossMove.add(lDebit).add(lCredit)
                        val acc = accountsById[l.accountId] ?: continue
                        val signed = if (acc.normalBalance == "CREDIT") {
                            lCredit.subtract(lDebit)
                        } else {
                            lDebit.subtract(lCredit)
                        }
                        manualAdjByAcc[l.accountId] = (manualAdjByAcc[l.accountId] ?: BigDecimal.ZERO).add(signed)
                    }
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "WARNING",
                        sourceType = "REVERSAL",
                        sourceId = je.id,
                        documentNo = je.entryNo,
                        date = je.date,
                        description = "قيد عكس يدوي يؤثر على حساب الضريبة (${je.description})",
                        expectedAmount = 0.0,
                        recordedAmount = round2(grossMove),
                        difference = round2(grossMove),
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = fmtDec(grossMove),
                        differenceDecimal = fmtDec(grossMove)
                    )
                } else if ((filter.fromDate != null && rootOrig.date < filter.fromDate) || (filter.toDate != null && rootOrig.date > filter.toDate)) {
                    val grossMove = taxTouchLines.fold(BigDecimal.ZERO) { a, l ->
                        a.add(MoneyMath.bdExact(l.debit)).add(MoneyMath.bdExact(l.credit))
                    }
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "WARNING",
                        sourceType = "REVERSAL_CROSS_PERIOD",
                        sourceId = je.id,
                        documentNo = je.entryNo,
                        date = je.date,
                        description = "قيد عكس مستند ضريبي (${rootOrig.sourceType}) مرحّل في فترة سابقة (${rootOrig.date})",
                        expectedAmount = 0.0,
                        recordedAmount = round2(grossMove),
                        difference = round2(grossMove),
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = fmtDec(grossMove),
                        differenceDecimal = fmtDec(grossMove)
                    )
                }
            } else if (je.status == "posted") {
                val inScope = when (je.sourceType) {
                    "INVOICE_SALES", "SALES_INVOICE" -> je.sourceId in postedSalesIdsInScope
                    "SALES_RETURN" -> je.sourceId in postedSalesRetIdsInScope
                    "INVOICE_PURCHASE", "PURCHASE_INVOICE" -> je.sourceId in postedPurchIdsInScope
                    "PURCHASE_RETURN" -> je.sourceId in postedPurchRetIdsInScope
                    "EXPENSE" -> je.sourceId in postedExpIdsInScope
                    else -> true
                }
                if (!inScope) {
                    val grossMove = taxTouchLines.fold(BigDecimal.ZERO) { a, l ->
                        a.add(MoneyMath.bdExact(l.debit)).add(MoneyMath.bdExact(l.credit))
                    }
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "ERROR",
                        sourceType = je.sourceType,
                        sourceId = je.id,
                        documentNo = je.entryNo,
                        date = je.date,
                        description = "قيد ضريبي لمستند (${je.sourceType} #${je.sourceId}) غير مرحّل أو خارج نطاق المستندات",
                        expectedAmount = 0.0,
                        recordedAmount = round2(grossMove),
                        difference = round2(grossMove),
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = fmtDec(grossMove),
                        differenceDecimal = fmtDec(grossMove)
                    )
                }
            }
        }

        // 3. Independent General Ledger Engine via exact Trial Balance internals
        val tbInternal = computeTrialBalanceInternal(
            filter.copy(
                accountId = null,
                search = null,
                includeZeroBalances = true,
                page = 1,
                pageSize = 500
            ),
            bCtx.resolver
        )
        val tbExactByAccId = tbInternal.exactByAccountId

        // 4. Independent Tax Report exact per-account totals (no snapVal fallback!)
        val reportExactByAccId = taxInternal.netSubledgerTaxByAccount

        val accountChecks = mutableListOf<TaxReconciliationAccountCheckDto>()
        var outSnapTot = BigDecimal.ZERO
        var outJeTot = BigDecimal.ZERO
        var outGlTot = BigDecimal.ZERO
        var outRepTot = BigDecimal.ZERO
        var inSnapTot = BigDecimal.ZERO
        var inJeTot = BigDecimal.ZERO
        var inGlTot = BigDecimal.ZERO
        var inRepTot = BigDecimal.ZERO
        var glOpenPayable = BigDecimal.ZERO
        var glClosePayable = BigDecimal.ZERO

        val allLines = dao.getAllJournalLines()

        for (accId in allTaxAccountIds) {
            val acc = accountsById[accId] ?: continue
            val isOutputSide = when {
                accId in outTaxAccountIds && accId !in inTaxAccountIds -> true
                accId in inTaxAccountIds && accId !in outTaxAccountIds -> false
                else -> acc.normalBalance == "CREDIT"
            }

            // Leg 1: Snapshot (exact BigDecimal)
            val snapVal = snapshotNetByAcc[accId] ?: BigDecimal.ZERO

            // Leg 2: Posted Journal Tax Lines in Period (exact BigDecimal)
            var jeDebitSum = BigDecimal.ZERO
            var jeCreditSum = BigDecimal.ZERO
            for (l in allLines) {
                if (l.accountId == accId && l.journalEntryId in periodJeIds) {
                    jeDebitSum = jeDebitSum.add(MoneyMath.bdExact(l.debit))
                    jeCreditSum = jeCreditSum.add(MoneyMath.bdExact(l.credit))
                }
            }
            val jeSigned = if (acc.normalBalance == "CREDIT") {
                jeCreditSum.subtract(jeDebitSum)
            } else {
                jeDebitSum.subtract(jeCreditSum)
            }

            // Leg 3: Independent General Ledger via exact Trial Balance engine
            val tbExact = tbExactByAccId[accId]
            val glOpen = if (tbExact != null) {
                if (acc.normalBalance == "CREDIT") {
                    tbExact.openCredit.subtract(tbExact.openDebit)
                } else {
                    tbExact.openDebit.subtract(tbExact.openCredit)
                }
            } else BigDecimal.ZERO
            val glSigned = if (tbExact != null) {
                if (acc.normalBalance == "CREDIT") {
                    tbExact.periodCredit.subtract(tbExact.periodDebit)
                } else {
                    tbExact.periodDebit.subtract(tbExact.periodCredit)
                }
            } else BigDecimal.ZERO
            val glClose = if (tbExact != null) {
                if (acc.normalBalance == "CREDIT") {
                    tbExact.closeCredit.subtract(tbExact.closeDebit)
                } else {
                    tbExact.closeDebit.subtract(tbExact.closeCredit)
                }
            } else BigDecimal.ZERO
            val glGrossPeriod = if (tbExact != null) tbExact.periodDebit.add(tbExact.periodCredit) else BigDecimal.ZERO
            val glGrossOpen = if (tbExact != null) tbExact.openDebit.add(tbExact.openCredit) else BigDecimal.ZERO
            val jeGrossPeriod = jeDebitSum.add(jeCreditSum)

            // Skip extra unlinked tax accounts only if completely untouched (exact zero) across all 4 legs and gross/opening/closing
            val isUntouchedExtra = isExactZeroBd(snapVal) &&
                isExactZeroBd(jeGrossPeriod) &&
                isExactZeroBd(glGrossPeriod) &&
                isExactZeroBd(glGrossOpen) &&
                isExactZeroBd(glOpen) &&
                isExactZeroBd(glClose)
            if (accId in extraTaxAccountIds && isUntouchedExtra) {
                continue
            }
            if (accId in extraTaxAccountIds &&
                (!isExactZeroBd(jeGrossPeriod) || !isExactZeroBd(glGrossPeriod) || !isExactZeroBd(glOpen) || !isExactZeroBd(glClose))
            ) {
                val recMovement = if (!isExactZeroBd(glSigned)) glSigned else glGrossPeriod.max(jeGrossPeriod)
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "WARNING",
                    sourceType = "TAX_ACCOUNT_UNLINKED",
                    sourceId = acc.id,
                    documentNo = null,
                    date = "",
                    description = "حركة على حساب ضريبي (${acc.code} - ${acc.name}) غير مربوط بأي إعداد ضريبي",
                    expectedAmount = 0.0,
                    recordedAmount = round2(recMovement),
                    difference = round2(recMovement),
                    expectedAmountDecimal = "0.00",
                    recordedAmountDecimal = fmtDec(recMovement),
                    differenceDecimal = fmtDec(recMovement)
                )
            }

            // Skip inactive linked/unlinked historical tax accounts if completely unused and never posted
            val isCompletelyUnusedInactive = !acc.isActive &&
                isExactZeroBd(snapVal) &&
                isExactZeroBd(jeGrossPeriod) &&
                isExactZeroBd(glGrossPeriod) &&
                isExactZeroBd(glOpen) &&
                isExactZeroBd(glClose)
            if (isCompletelyUnusedInactive) {
                continue
            }

            // Leg 4: Exact sub-ledger tax report amount for this specific account (never falls back to snapVal!)
            val reportSide = reportExactByAccId[accId] ?: BigDecimal.ZERO
            val manualAdj = manualAdjByAcc[accId] ?: BigDecimal.ZERO

            if (isOutputSide) {
                outSnapTot = outSnapTot.add(snapVal)
                outJeTot = outJeTot.add(jeSigned)
                outGlTot = outGlTot.add(glSigned)
                outRepTot = outRepTot.add(reportSide)
                glOpenPayable = glOpenPayable.add(glOpen)
                glClosePayable = glClosePayable.add(glClose)
            } else {
                inSnapTot = inSnapTot.add(snapVal)
                inJeTot = inJeTot.add(jeSigned)
                inGlTot = inGlTot.add(glSigned)
                inRepTot = inRepTot.add(reportSide)
                glOpenPayable = glOpenPayable.subtract(glOpen)
                glClosePayable = glClosePayable.subtract(glClose)
            }

            val sVsJ = snapVal.subtract(jeSigned)
            val jVsG = jeSigned.subtract(glSigned)
            val gVsR = glSigned.subtract(reportSide)
            val rowReconciled = isZeroRounded2Bd(sVsJ) && isExactZeroBd(jVsG) && isZeroRounded2Bd(gVsR)

            accountChecks += TaxReconciliationAccountCheckDto(
                accountId = acc.id,
                accountCode = acc.code,
                accountName = acc.name,
                normalBalance = acc.normalBalance,
                invoiceSnapshotTotal = round2(snapVal),
                journalTaxLinesTotal = round2(jeSigned),
                glLedgerBalance = round2(glSigned),
                reportTaxTotal = round2(reportSide),
                invoiceVsJournalDiff = round2(sVsJ),
                journalVsGlDiff = round2(jVsG),
                glVsReportDiff = round2(gVsR),
                isReconciled = rowReconciled,
                isOutputSide = isOutputSide,
                glOpeningBalance = round2(glOpen),
                glClosingBalance = round2(glClose),
                manualAdjustmentsTotal = round2(manualAdj),
                glBalanceTableAmount = null,
                invoiceSnapshotTotalDecimal = fmtDec(snapVal),
                journalTaxLinesTotalDecimal = fmtDec(jeSigned),
                glLedgerBalanceDecimal = fmtDec(glSigned),
                reportTaxTotalDecimal = fmtDec(reportSide),
                invoiceVsJournalDiffDecimal = fmtDec(sVsJ),
                journalVsGlDiffDecimal = fmtDec(jVsG),
                glVsReportDiffDecimal = fmtDec(gVsR),
                glOpeningBalanceDecimal = fmtDec(glOpen),
                glClosingBalanceDecimal = fmtDec(glClose),
                manualAdjustmentsTotalDecimal = fmtDec(manualAdj),
                glBalanceTableAmountDecimal = null
            )
        }

        val netSnapPayable = outSnapTot.subtract(inSnapTot)
        val netJePayable = outJeTot.subtract(inJeTot)
        val netGlPayable = outGlTot.subtract(inGlTot)
        val netRepPayable = taxInternal.netTaxPayableExact

        val fullyReconciled = discrepancies.none { it.severity == "ERROR" } &&
            accountChecks.all { it.isReconciled } &&
            isZeroRounded2Bd(netSnapPayable.subtract(netJePayable)) &&
            isExactZeroBd(netJePayable.subtract(netGlPayable)) &&
            isZeroRounded2Bd(netGlPayable.subtract(netRepPayable))

        return TaxReconciliationReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            branchId = filter.branchId,
            outputTaxSnapshotTotal = round2(outSnapTot),
            outputTaxJournalTotal = round2(outJeTot),
            outputTaxGlBalance = round2(outGlTot),
            outputTaxReportTotal = round2(taxInternal.netOutputTaxExact),
            inputTaxSnapshotTotal = round2(inSnapTot),
            inputTaxJournalTotal = round2(inJeTot),
            inputTaxGlBalance = round2(inGlTot),
            inputTaxReportTotal = round2(taxInternal.netRecoverableInputTaxExact),
            netSnapshotPayable = round2(netSnapPayable),
            netJournalPayable = round2(netJePayable),
            netGlPayable = round2(netGlPayable),
            netReportPayable = round2(netRepPayable),
            isFullyReconciled = fullyReconciled,
            accountChecks = accountChecks,
            discrepancies = discrepancies,
            manualTaxAdjustments = round2(taxInternal.manualTaxAdjExact),
            glOpeningNetPayable = round2(glOpenPayable),
            glClosingNetPayable = round2(glClosePayable),
            outputTaxSnapshotTotalDecimal = fmtDec(outSnapTot),
            outputTaxJournalTotalDecimal = fmtDec(outJeTot),
            outputTaxGlBalanceDecimal = fmtDec(outGlTot),
            outputTaxReportTotalDecimal = fmtDec(taxInternal.netOutputTaxExact),
            inputTaxSnapshotTotalDecimal = fmtDec(inSnapTot),
            inputTaxJournalTotalDecimal = fmtDec(inJeTot),
            inputTaxGlBalanceDecimal = fmtDec(inGlTot),
            inputTaxReportTotalDecimal = fmtDec(taxInternal.netRecoverableInputTaxExact),
            netSnapshotPayableDecimal = fmtDec(netSnapPayable),
            netJournalPayableDecimal = fmtDec(netJePayable),
            netGlPayableDecimal = fmtDec(netGlPayable),
            netReportPayableDecimal = fmtDec(netRepPayable),
            manualTaxAdjustmentsDecimal = fmtDec(taxInternal.manualTaxAdjExact),
            glOpeningNetPayableDecimal = fmtDec(glOpenPayable),
            glClosingNetPayableDecimal = fmtDec(glClosePayable)
        )
    }

    // ==================== 12. DASHBOARD SUMMARY & ANALYTICS ====================

    suspend fun getDashboardSummary(
        fromDate: String? = null,
        toDate: String? = null,
        branchId: Int? = null,
        warehouseId: Int? = null
    ): DashboardSummaryDto {
        val filter = normalizeFilter(
            ReportFilterRequest(
                fromDate = fromDate,
                toDate = toDate,
                branchId = branchId,
                warehouseId = warehouseId,
                page = 1,
                pageSize = 500
            )
        )
        val bCtx = buildBranchContext(filter.branchId, filter.warehouseId)
        val sales = dao.getSalesInvoices().filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                bCtx.matchesBranch(it.branchId, it.warehouseId)
        }
        val purchases = dao.getPurchaseInvoices().filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                bCtx.matchesBranch(it.branchId, it.warehouseId)
        }
        val sReturns = dao.getSalesReturns().filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                bCtx.matchesBranch(null, it.warehouseId)
        }
        val pReturns = dao.getPurchaseReturns().filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                bCtx.matchesBranch(null, it.warehouseId)
        }

        val totalSales = MoneyMath.sum(sales.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
        val totalPurchases = MoneyMath.sum(purchases.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
        val totalSalesReturns = MoneyMath.sum(sReturns.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
        val totalPurchaseReturns = MoneyMath.sum(pReturns.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })

        val pnl = getProfitAndLossReport(filter)
        val tax = getTaxReport(filter)
        val inv = getInventoryReport(filter)
        val expReport = getExpenseReport(filter)
        val cashSummary = engine.phase2.getCashBankSummary(filter.fromDate, filter.toDate)

        val cashAccCodeBal = cashSummary.accounts.filter { it.accountCode == "1101" }.sumOf { it.netBalance }
        val bankAccCodeBal = cashSummary.accounts.filter { it.accountCode == "1102" }.sumOf { it.netBalance }

        val customers = dao.getCustomers()
        val suppliers = dao.getSuppliers()
        val customerReceivables = MoneyMath.sum(customers.map { it.currentBalance.coerceAtLeast(0.0) })
        val supplierPayables = MoneyMath.sum(suppliers.map { it.currentBalance.coerceAtLeast(0.0) })

        // Daily Sales Chart (sorted ascending, up to 14 latest days in window)
        val retByDate = sReturns.groupBy { it.date }
        val dailyMap = linkedMapOf<String, Pair<Double, Double>>()
        for (s in sales) {
            val net = if (s.baseNetAmount > 0.0) s.baseNetAmount else toBaseDocAmount(s.netAmount, s.exchangeRate)
            val prev = dailyMap[s.date] ?: (0.0 to 0.0)
            dailyMap[s.date] = MoneyMath.add(prev.first, net) to MoneyMath.add(prev.second, 1.0, 0)
        }
        for ((d, list) in retByDate) {
            val retNet = MoneyMath.sum(list.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
            val prev = dailyMap[d] ?: (0.0 to 0.0)
            dailyMap[d] = MoneyMath.subtract(prev.first, retNet) to prev.second
        }
        val dailyChart = dailyMap.entries
            .sortedBy { it.key }
            .takeLast(14)
            .map { (dateStr, pair) ->
                DashboardChartPointDto(
                    label = if (dateStr.length >= 10) dateStr.substring(5, 10) else dateStr,
                    date = dateStr,
                    value = pair.first,
                    secondaryValue = pair.second
                )
            }

        // Monthly series (Sales vs Purchases vs Expenses vs Profit)
        val allExpenses = dao.getExpenses().filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                (filter.branchId == null || it.branchId == filter.branchId)
        }
        val monthsSet = sortedSetOf<String>().apply {
            sales.mapTo(this) { it.date.take(7) }
            purchases.mapTo(this) { it.date.take(7) }
            allExpenses.mapTo(this) { it.date.take(7) }
        }
        val monthlySeries = monthsSet.toList().takeLast(6).map { ym ->
            val mSales = MoneyMath.sum(sales.filter { it.date.startsWith(ym) }.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
            val mSRet = MoneyMath.sum(sReturns.filter { it.date.startsWith(ym) }.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
            val mPurch = MoneyMath.sum(purchases.filter { it.date.startsWith(ym) }.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
            val mPRet = MoneyMath.sum(pReturns.filter { it.date.startsWith(ym) }.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
            val mExp = MoneyMath.sum(allExpenses.filter { it.date.startsWith(ym) }.map { if (it.baseNetAmount > 0.0) it.baseNetAmount else toBaseDocAmount(it.netAmount, it.exchangeRate) })
            val mPnl = computePnLWindow("$ym-01", "$ym-31", filter.branchId, false)
            DashboardMonthlyPointDto(
                month = ym,
                sales = MoneyMath.subtract(mSales, mSRet),
                purchases = MoneyMath.subtract(mPurch, mPRet),
                expenses = mExp,
                netProfit = mPnl.netProfit
            )
        }

        // Top Products & Top Customers from posted sales minus returns
        val salesReport = getSalesReport(filter)
        val productsById = dao.getProducts().associateBy { it.id }
        val topProducts = salesReport.byProduct
            .filter { it.netAmount > 0.0 || it.quantity > 0.0 }
            .take(5)
            .map { g ->
                val pid = g.key.toIntOrNull() ?: 0
                TopProductAnalyticsDto(
                    productId = pid,
                    productNo = productsById[pid]?.no ?: 0,
                    productName = g.label,
                    quantitySold = g.quantity,
                    salesTotal = g.netAmount
                )
            }
        val custById = customers.associateBy { it.id }
        val topCustomers = salesReport.byCustomer
            .filter { (it.key.toIntOrNull() ?: 0) > 0 }
            .take(5)
            .map { g ->
                val cid = g.key.toIntOrNull() ?: 0
                val c = custById[cid]
                TopPartnerAnalyticsDto(
                    partnerId = cid,
                    partnerNo = c?.no ?: 0,
                    partnerName = g.label,
                    invoiceCount = g.count,
                    netTotal = g.netAmount,
                    outstandingBalance = c?.currentBalance ?: g.outstandingAmount
                )
            }

        val alerts = mutableListOf<String>()
        if (inv.lowStockCount > 0) alerts += "يوجد ${inv.lowStockCount} صنف/مستودع عند حد إعادة الطلب أو أقل"
        if (inv.expiredBatchesCount > 0) alerts += "يوجد ${inv.expiredBatchesCount} دفعة منتهية الصلاحية تحتوي على رصيد"
        if (inv.expiringSoonBatchesCount > 0) alerts += "يوجد ${inv.expiringSoonBatchesCount} دفعة تقترب صلاحيتها من الانتهاء"
        if (!inv.isGlReconciled) alerts += "تنبيه: تقييم المخزون الفعلي يختلف عن حساب المخزون بالأستاذ العام بمقدار ${inv.glVariance}"
        if (MoneyMath.isPositive(tax.netTaxPayable)) alerts += "صافي ضريبة مستحقة للسداد: ${tax.netTaxPayable} ر.س"

        return DashboardSummaryDto(
            totalSales = totalSales,
            postedSalesCount = sales.size,
            totalPurchases = totalPurchases,
            postedPurchasesCount = purchases.size,
            totalSalesReturns = totalSalesReturns,
            totalPurchaseReturns = totalPurchaseReturns,
            inventoryValue = inv.totalValuation,
            cashBalance = cashAccCodeBal,
            productsCount = dao.getProducts().size,
            customersCount = customers.size,
            suppliersCount = suppliers.size,
            lowStockCount = inv.lowStockCount,
            netSales = MoneyMath.subtract(totalSales, totalSalesReturns),
            netPurchases = MoneyMath.subtract(totalPurchases, totalPurchaseReturns),
            grossProfit = pnl.grossProfit,
            netProfit = pnl.netProfit,
            totalExpenses = expReport.totalExpenses,
            customerReceivables = customerReceivables,
            supplierPayables = supplierPayables,
            bankBalance = bankAccCodeBal,
            cashAndBankBalance = cashSummary.totalNetBalance,
            outputTaxTotal = tax.netOutputTax,
            inputTaxTotal = tax.netRecoverableInputTax,
            netTaxPayable = tax.netTaxPayable,
            expiredBatchesCount = inv.expiredBatchesCount,
            expiringSoonBatchesCount = inv.expiringSoonBatchesCount,
            dailySalesChart = dailyChart,
            monthlySeries = monthlySeries,
            topProducts = topProducts,
            topCustomers = topCustomers,
            alerts = alerts,
            fromDate = filter.fromDate,
            toDate = filter.toDate
        )
    }

    private class MutableGroupAcc(val key: String, val label: String) {
        var count = 0
        var qty = 0.0
        var gross = 0.0
        var disc = 0.0
        var ret = 0.0
        var tax = 0.0
        var net = 0.0
        var paid = 0.0
        var outstanding = 0.0

        fun add(c: Int, q: Double, g: Double, d: Double, r: Double, t: Double, n: Double, p: Double, o: Double) {
            count += c
            qty = MoneyMath.add(qty, q, 4)
            gross = MoneyMath.add(gross, g)
            disc = MoneyMath.add(disc, d)
            ret = MoneyMath.add(ret, r)
            tax = MoneyMath.add(tax, t)
            net = MoneyMath.add(net, n)
            paid = MoneyMath.add(paid, p)
            outstanding = MoneyMath.add(outstanding, o)
        }

        fun toDto() = GroupSummaryRowDto(
            key = key,
            label = label,
            count = count,
            quantity = qty,
            grossAmount = gross,
            discountAmount = disc,
            returnsAmount = ret,
            taxAmount = tax,
            netAmount = net,
            paidAmount = paid,
            outstandingAmount = outstanding
        )
    }
}
