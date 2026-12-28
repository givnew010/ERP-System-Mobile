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

    private fun toBaseBdExact(foreignAmount: BigDecimal, fxRate: BigDecimal): BigDecimal {
        val rate = if (fxRate <= BigDecimal.ZERO) BigDecimal.ONE else fxRate
        return foreignAmount.multiply(rate)
    }

    private fun round2(value: BigDecimal): Double = MoneyMath.round2Double(value)

    private fun fmtDec(value: BigDecimal): String = MoneyMath.formatDecimal(value)

    private fun fmtRate(value: BigDecimal): String = MoneyMath.formatDecimal(value, 0)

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

    private fun invoiceEffectiveTaxableForeign(
        totalAmount: BigDecimal,
        discountTotal: BigDecimal,
        taxableAmount: BigDecimal,
        isTaxInclusive: Boolean
    ): BigDecimal {
        return if (taxableAmount > BigDecimal.ZERO || isTaxInclusive) {
            taxableAmount.max(BigDecimal.ZERO)
        } else {
            totalAmount.subtract(discountTotal).max(BigDecimal.ZERO)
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
        val jesById = postedJes.associateBy { it.id }
        val resolver = if (filter.branchId != null) (preloadedResolver ?: BranchResolver.load(dao)) else null

        val allLines = dao.getAllJournalLines()
        val openDebitMap = HashMap<Int, BigDecimal>()
        val openCreditMap = HashMap<Int, BigDecimal>()
        val perDebitMap = HashMap<Int, BigDecimal>()
        val perCreditMap = HashMap<Int, BigDecimal>()

        for (line in allLines) {
            val je = jesById[line.journalEntryId] ?: continue
            if (filter.currencyId != null && line.currencyId != filter.currencyId) continue
            if (filter.branchId != null && resolver!!.resolveJournalLine(line, je).effectiveBranchId != filter.branchId) continue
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
        val entriesById = postedJes.associateBy { it.id }
        val resolver = BranchResolver.load(dao)

        val accLines = dao.getJournalLinesByAccount(accountId)
            .mapNotNull { line ->
                val je = entriesById[line.journalEntryId] ?: return@mapNotNull null
                val lr = resolver.resolveJournalLine(line, je)
                if (filter.branchId != null && lr.effectiveBranchId != filter.branchId) return@mapNotNull null
                Triple(line, je, lr.effectiveBranchId)
            }
            .sortedWith(compareBy({ it.second.date }, { it.second.entryNo }, { it.second.id }, { it.first.id }))

        var openingBalBd = BigDecimal.ZERO
        for ((line, je, _) in accLines) {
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
        for ((line, je, effectiveBranch) in accLines) {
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
        val grossRevenue: BigDecimal,
        val salesReturns: BigDecimal,
        val salesDiscounts: BigDecimal,
        val netSales: BigDecimal,
        val cogs: BigDecimal,
        val grossProfit: BigDecimal,
        val operatingExpenses: BigDecimal,
        val otherIncome: BigDecimal,
        val otherExpenses: BigDecimal,
        val netProfit: BigDecimal,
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
        val resolver = if (branchId != null) BranchResolver.load(dao) else null
        val eligibleJesById = postedJes.filter { je ->
            (fromDate == null || je.date >= fromDate) &&
                (toDate == null || je.date <= toDate)
        }.associateBy { it.id }

        val lines = dao.getAllJournalLines()
        val debitByAcc = HashMap<Int, BigDecimal>()
        val creditByAcc = HashMap<Int, BigDecimal>()
        for (l in lines) {
            val je = eligibleJesById[l.journalEntryId] ?: continue
            if (branchId != null && resolver!!.resolveJournalLine(l, je).effectiveBranchId != branchId) continue
            debitByAcc[l.accountId] = (debitByAcc[l.accountId] ?: BigDecimal.ZERO).add(MoneyMath.bdExact(l.debit))
            creditByAcc[l.accountId] = (creditByAcc[l.accountId] ?: BigDecimal.ZERO).add(MoneyMath.bdExact(l.credit))
        }

        var grossRev = BigDecimal.ZERO
        var sReturns = BigDecimal.ZERO
        var sDiscounts = BigDecimal.ZERO
        var otherInc = BigDecimal.ZERO
        var cogs = BigDecimal.ZERO
        var opEx = BigDecimal.ZERO
        var otherEx = BigDecimal.ZERO

        val revLines = mutableListOf<StatementLineItemDto>()
        val cogsLines = mutableListOf<StatementLineItemDto>()
        val opExLines = mutableListOf<StatementLineItemDto>()
        val otherIncLines = mutableListOf<StatementLineItemDto>()
        val otherExLines = mutableListOf<StatementLineItemDto>()

        for (acc in accounts) {
            val d = debitByAcc[acc.id] ?: BigDecimal.ZERO
            val c = creditByAcc[acc.id] ?: BigDecimal.ZERO
            if (acc.type == "REVENUE") {
                val creditNet = c.subtract(d)
                val debitNet = d.subtract(c)
                val nonZero = !isExactZeroBd(creditNet)
                when {
                    acc.systemKey == "SALES_RETURN" || acc.code == "3102" -> {
                        sReturns = sReturns.add(debitNet)
                        if (nonZero || includeZeroBalances) {
                            val neg = debitNet.negate()
                            revLines += StatementLineItemDto(acc.code, acc.name, round2(neg), section = "REVENUE_CONTRA", amountDecimal = fmtDec(neg))
                        }
                    }
                    acc.code == "3103" -> {
                        sDiscounts = sDiscounts.add(debitNet)
                        if (nonZero || includeZeroBalances) {
                            val neg = debitNet.negate()
                            revLines += StatementLineItemDto(acc.code, acc.name, round2(neg), section = "REVENUE_CONTRA", amountDecimal = fmtDec(neg))
                        }
                    }
                    acc.systemKey == "REVENUE" || acc.code.startsWith("31") -> {
                        grossRev = grossRev.add(creditNet)
                        if (nonZero || includeZeroBalances) {
                            revLines += StatementLineItemDto(acc.code, acc.name, round2(creditNet), section = "REVENUE", amountDecimal = fmtDec(creditNet))
                        }
                    }
                    else -> {
                        otherInc = otherInc.add(creditNet)
                        if (nonZero || includeZeroBalances) {
                            otherIncLines += StatementLineItemDto(acc.code, acc.name, round2(creditNet), section = "OTHER_INCOME", amountDecimal = fmtDec(creditNet))
                        }
                    }
                }
            } else {
                val debitNet = d.subtract(c)
                val nonZero = !isExactZeroBd(debitNet)
                when {
                    acc.systemKey in setOf("COGS", "PURCHASES", "PURCHASE_RETURN") || acc.code in setOf("4101", "4102", "4103", "4104") -> {
                        cogs = cogs.add(debitNet)
                        if (nonZero || includeZeroBalances) {
                            cogsLines += StatementLineItemDto(acc.code, acc.name, round2(debitNet), section = "COGS", amountDecimal = fmtDec(debitNet))
                        }
                    }
                    acc.systemKey in setOf("ADJUSTMENT", "FX_LOSS", "FX_GAIN") -> {
                        if (acc.systemKey == "FX_GAIN" || (debitNet < BigDecimal.ZERO && acc.systemKey != "ADJUSTMENT")) {
                            val neg = debitNet.negate()
                            otherInc = otherInc.add(neg)
                            if (nonZero || includeZeroBalances) {
                                otherIncLines += StatementLineItemDto(acc.code, acc.name, round2(neg), section = "OTHER_INCOME", amountDecimal = fmtDec(neg))
                            }
                        } else {
                            otherEx = otherEx.add(debitNet)
                            if (nonZero || includeZeroBalances) {
                                otherExLines += StatementLineItemDto(acc.code, acc.name, round2(debitNet), section = "OTHER_EXPENSE", amountDecimal = fmtDec(debitNet))
                            }
                        }
                    }
                    else -> {
                        opEx = opEx.add(debitNet)
                        if (nonZero || includeZeroBalances) {
                            opExLines += StatementLineItemDto(acc.code, acc.name, round2(debitNet), section = "OPERATING_EXPENSE", amountDecimal = fmtDec(debitNet))
                        }
                    }
                }
            }
        }

        val netSales = grossRev.subtract(sReturns).subtract(sDiscounts)
        val grossProfit = netSales.subtract(cogs)
        val netProfit = grossProfit.subtract(opEx).add(otherInc).subtract(otherEx)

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

    private fun computeComparisonPercent(diffBd: BigDecimal, prevBd: BigDecimal): Double? {
        if (isExactZeroBd(prevBd)) return null
        return diffBd.divide(prevBd.abs(), 8, RoundingMode.HALF_UP)
            .multiply(BigDecimal("100"))
            .setScale(2, RoundingMode.HALF_UP)
            .toDouble()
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
                val curBd = MoneyMath.bdOrNull(line.amountDecimal) ?: MoneyMath.bdExact(line.amount)
                val pLine = prevByCode[line.code]
                val prevBd = pLine?.let { MoneyMath.bdOrNull(it.amountDecimal) ?: MoneyMath.bdExact(it.amount) } ?: BigDecimal.ZERO
                val diffBd = curBd.subtract(prevBd)
                line.copy(
                    comparisonAmount = round2(prevBd),
                    difference = round2(diffBd),
                    percentChange = computeComparisonPercent(diffBd, prevBd),
                    comparisonAmountDecimal = fmtDec(prevBd),
                    differenceDecimal = fmtDec(diffBd)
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
                val curBd = pair.first
                val prevBd = pair.second
                val diffBd = curBd.subtract(prevBd)
                PeriodComparisonMetricDto(
                    key = key,
                    label = label,
                    currentAmount = round2(curBd),
                    previousAmount = round2(prevBd),
                    difference = round2(diffBd),
                    percentChange = computeComparisonPercent(diffBd, prevBd),
                    currentAmountDecimal = fmtDec(curBd),
                    previousAmountDecimal = fmtDec(prevBd),
                    differenceDecimal = fmtDec(diffBd)
                )
            }
        } else emptyList()

        return ProfitAndLossReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            compareFromDate = filter.compareFromDate,
            compareToDate = filter.compareToDate,
            branchId = filter.branchId,
            grossRevenue = round2(cur.grossRevenue),
            salesReturns = round2(cur.salesReturns),
            salesDiscounts = round2(cur.salesDiscounts),
            netSales = round2(cur.netSales),
            cogs = round2(cur.cogs),
            grossProfit = round2(cur.grossProfit),
            operatingExpenses = round2(cur.operatingExpenses),
            otherIncome = round2(cur.otherIncome),
            otherExpenses = round2(cur.otherExpenses),
            netProfit = round2(cur.netProfit),
            revenueLines = mergeComparison(cur.revenueLines, prev?.revenueLines),
            cogsLines = mergeComparison(cur.cogsLines, prev?.cogsLines),
            operatingExpenseLines = mergeComparison(cur.operatingExpenseLines, prev?.operatingExpenseLines),
            otherIncomeLines = mergeComparison(cur.otherIncomeLines, prev?.otherIncomeLines),
            otherExpenseLines = mergeComparison(cur.otherExpenseLines, prev?.otherExpenseLines),
            comparison = comparisons,
            grossRevenueDecimal = fmtDec(cur.grossRevenue),
            salesReturnsDecimal = fmtDec(cur.salesReturns),
            salesDiscountsDecimal = fmtDec(cur.salesDiscounts),
            netSalesDecimal = fmtDec(cur.netSales),
            cogsDecimal = fmtDec(cur.cogs),
            grossProfitDecimal = fmtDec(cur.grossProfit),
            operatingExpensesDecimal = fmtDec(cur.operatingExpenses),
            otherIncomeDecimal = fmtDec(cur.otherIncome),
            otherExpensesDecimal = fmtDec(cur.otherExpenses),
            netProfitDecimal = fmtDec(cur.netProfit)
        )
    }

    // ==================== 4. BALANCE SHEET ====================

    suspend fun getBalanceSheetReport(rawFilter: ReportFilterRequest): BalanceSheetReportDto {
        val filter = normalizeFilter(rawFilter)
        val asOf = filter.toDate ?: engine.today()
        val accounts = dao.getAccounts().filter { it.isLeaf }.sortedBy { it.code }
        val eligibleJesById = dao.getJournalEntries().filter {
            (it.status == "posted" || it.status == "reversed") && it.date <= asOf
        }.associateBy { it.id }
        val resolver = if (filter.branchId != null) BranchResolver.load(dao) else null

        val allLines = dao.getAllJournalLines()
        val debitByAcc = HashMap<Int, BigDecimal>()
        val creditByAcc = HashMap<Int, BigDecimal>()
        for (l in allLines) {
            val je = eligibleJesById[l.journalEntryId] ?: continue
            if (filter.branchId != null && resolver!!.resolveJournalLine(l, je).effectiveBranchId != filter.branchId) continue
            debitByAcc[l.accountId] = (debitByAcc[l.accountId] ?: BigDecimal.ZERO).add(MoneyMath.bdExact(l.debit))
            creditByAcc[l.accountId] = (creditByAcc[l.accountId] ?: BigDecimal.ZERO).add(MoneyMath.bdExact(l.credit))
        }

        val currentAssets = mutableListOf<StatementLineItemDto>()
        val nonCurrentAssets = mutableListOf<StatementLineItemDto>()
        val currentLiabilities = mutableListOf<StatementLineItemDto>()
        val nonCurrentLiabilities = mutableListOf<StatementLineItemDto>()
        val equityLines = mutableListOf<StatementLineItemDto>()

        var totCurAssets = BigDecimal.ZERO
        var totNonCurAssets = BigDecimal.ZERO
        var totCurLiab = BigDecimal.ZERO
        var totNonCurLiab = BigDecimal.ZERO
        var totEqAccounts = BigDecimal.ZERO
        var retainedEarnings = BigDecimal.ZERO
        var unclosedRev = BigDecimal.ZERO
        var unclosedExp = BigDecimal.ZERO

        for (acc in accounts) {
            val d = debitByAcc[acc.id] ?: BigDecimal.ZERO
            val c = creditByAcc[acc.id] ?: BigDecimal.ZERO
            when (acc.type) {
                "ASSET" -> {
                    val bal = d.subtract(c)
                    val isNonCurrent = acc.code.startsWith("12") || acc.code.startsWith("13")
                    if (!isExactZeroBd(bal) || filter.includeZeroBalances) {
                        val item = StatementLineItemDto(
                            code = acc.code,
                            label = acc.name,
                            amount = round2(bal),
                            section = if (isNonCurrent) "NON_CURRENT_ASSET" else "CURRENT_ASSET",
                            amountDecimal = fmtDec(bal)
                        )
                        if (isNonCurrent) nonCurrentAssets += item else currentAssets += item
                    }
                    if (isNonCurrent) totNonCurAssets = totNonCurAssets.add(bal)
                    else totCurAssets = totCurAssets.add(bal)
                }
                "LIABILITY" -> {
                    val bal = c.subtract(d)
                    val isNonCurrent = acc.code.startsWith("22") || acc.code.startsWith("23")
                    if (!isExactZeroBd(bal) || filter.includeZeroBalances) {
                        val item = StatementLineItemDto(
                            code = acc.code,
                            label = acc.name,
                            amount = round2(bal),
                            section = if (isNonCurrent) "NON_CURRENT_LIABILITY" else "CURRENT_LIABILITY",
                            amountDecimal = fmtDec(bal)
                        )
                        if (isNonCurrent) nonCurrentLiabilities += item else currentLiabilities += item
                    }
                    if (isNonCurrent) totNonCurLiab = totNonCurLiab.add(bal)
                    else totCurLiab = totCurLiab.add(bal)
                }
                "EQUITY" -> {
                    val bal = c.subtract(d)
                    if (acc.code == "5102" || acc.systemKey == "RETAINED_EARNINGS") {
                        retainedEarnings = retainedEarnings.add(bal)
                    }
                    if (!isExactZeroBd(bal) || filter.includeZeroBalances) {
                        equityLines += StatementLineItemDto(
                            code = acc.code,
                            label = acc.name,
                            amount = round2(bal),
                            section = "EQUITY",
                            amountDecimal = fmtDec(bal)
                        )
                    }
                    totEqAccounts = totEqAccounts.add(bal)
                }
                "REVENUE" -> unclosedRev = unclosedRev.add(c.subtract(d))
                "EXPENSE" -> unclosedExp = unclosedExp.add(d.subtract(c))
            }
        }

        val unclosedNetProfit = unclosedRev.subtract(unclosedExp)
        val totalAssets = totCurAssets.add(totNonCurAssets)
        val totalLiab = totCurLiab.add(totNonCurLiab)
        val totalEquity = totEqAccounts.add(unclosedNetProfit)
        val totalLiabAndEq = totalLiab.add(totalEquity)
        val eqDiff = totalAssets.subtract(totalLiabAndEq)

        return BalanceSheetReportDto(
            asOfDate = asOf,
            branchId = filter.branchId,
            currentAssets = currentAssets,
            nonCurrentAssets = nonCurrentAssets,
            totalCurrentAssets = round2(totCurAssets),
            totalNonCurrentAssets = round2(totNonCurAssets),
            totalAssets = round2(totalAssets),
            currentLiabilities = currentLiabilities,
            nonCurrentLiabilities = nonCurrentLiabilities,
            totalCurrentLiabilities = round2(totCurLiab),
            totalNonCurrentLiabilities = round2(totNonCurLiab),
            totalLiabilities = round2(totalLiab),
            equityLines = equityLines,
            retainedEarnings = round2(retainedEarnings),
            unclosedNetProfit = round2(unclosedNetProfit),
            totalEquity = round2(totalEquity),
            totalLiabilitiesAndEquity = round2(totalLiabAndEq),
            equationDifference = round2(eqDiff),
            isBalanced = isZeroRounded2Bd(eqDiff),
            totalCurrentAssetsDecimal = fmtDec(totCurAssets),
            totalNonCurrentAssetsDecimal = fmtDec(totNonCurAssets),
            totalAssetsDecimal = fmtDec(totalAssets),
            totalCurrentLiabilitiesDecimal = fmtDec(totCurLiab),
            totalNonCurrentLiabilitiesDecimal = fmtDec(totNonCurLiab),
            totalLiabilitiesDecimal = fmtDec(totalLiab),
            retainedEarningsDecimal = fmtDec(retainedEarnings),
            unclosedNetProfitDecimal = fmtDec(unclosedNetProfit),
            totalEquityDecimal = fmtDec(totalEquity),
            totalLiabilitiesAndEquityDecimal = fmtDec(totalLiabAndEq),
            equationDifferenceDecimal = fmtDec(eqDiff)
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
        val resolver = if (filter.branchId != null) BranchResolver.load(dao) else null
        val linesByJe = dao.getAllJournalLines().groupBy { it.journalEntryId }

        var openingCash = BigDecimal.ZERO
        var opIn = BigDecimal.ZERO
        var opOut = BigDecimal.ZERO
        var invIn = BigDecimal.ZERO
        var invOut = BigDecimal.ZERO
        var finIn = BigDecimal.ZERO
        var finOut = BigDecimal.ZERO
        var hasMixedSplits = false

        for (je in postedJes) {
            val jeLines = linesByJe[je.id].orEmpty()
            val cashLines = jeLines.filter { l ->
                l.accountId in cashAccountIds &&
                    (filter.branchId == null || resolver!!.resolveJournalLine(l, je).effectiveBranchId == filter.branchId)
            }
            if (cashLines.isEmpty()) continue

            var cashDebit = BigDecimal.ZERO
            var cashCredit = BigDecimal.ZERO
            for (cl in cashLines) {
                cashDebit = cashDebit.add(MoneyMath.bdExact(cl.debit))
                cashCredit = cashCredit.add(MoneyMath.bdExact(cl.credit))
            }
            val cashDelta = cashDebit.subtract(cashCredit)
            if (isExactZeroBd(cashDelta)) continue

            if (filter.fromDate != null && je.date < filter.fromDate) {
                openingCash = openingCash.add(cashDelta)
                continue
            }
            if (filter.toDate != null && je.date > filter.toDate) continue

            val nonCashLines = jeLines.filter { it.accountId !in cashAccountIds }
            if (nonCashLines.isEmpty()) {
                if (cashDelta > BigDecimal.ZERO) opIn = opIn.add(cashDelta) else opOut = opOut.add(cashDelta.abs())
                continue
            }

            var opWeight = BigDecimal.ZERO
            var invWeight = BigDecimal.ZERO
            var finWeight = BigDecimal.ZERO
            for (nl in nonCashLines) {
                val acc = accById[nl.accountId]
                val mag = MoneyMath.bdExact(nl.debit).add(MoneyMath.bdExact(nl.credit))
                when {
                    acc != null && acc.type == "ASSET" && (acc.code.startsWith("12") || acc.code.startsWith("13")) -> {
                        invWeight = invWeight.add(mag)
                    }
                    acc != null && (acc.type == "EQUITY" || (acc.type == "LIABILITY" && acc.code.startsWith("22"))) -> {
                        finWeight = finWeight.add(mag)
                    }
                    else -> opWeight = opWeight.add(mag)
                }
            }

            val totalWeight = opWeight.add(invWeight).add(finWeight)
            val nonZeroBuckets = listOf(opWeight, invWeight, finWeight).count { it > BigDecimal.ZERO }
            if (nonZeroBuckets > 1) hasMixedSplits = true

            if (totalWeight <= BigDecimal.ZERO) {
                if (cashDelta > BigDecimal.ZERO) opIn = opIn.add(cashDelta) else opOut = opOut.add(cashDelta.abs())
            } else {
                val absDelta = cashDelta.abs()
                val opPart = absDelta.multiply(opWeight).divide(totalWeight, 6, RoundingMode.HALF_UP)
                val invPart = absDelta.multiply(invWeight).divide(totalWeight, 6, RoundingMode.HALF_UP)
                val finPart = absDelta.subtract(opPart).subtract(invPart)
                if (cashDelta > BigDecimal.ZERO) {
                    opIn = opIn.add(opPart)
                    invIn = invIn.add(invPart)
                    finIn = finIn.add(finPart)
                } else {
                    opOut = opOut.add(opPart)
                    invOut = invOut.add(invPart)
                    finOut = finOut.add(finPart)
                }
            }
        }

        val opNet = opIn.subtract(opOut)
        val invNet = invIn.subtract(invOut)
        val finNet = finIn.subtract(finOut)
        val netChange = opNet.add(invNet).add(finNet)
        val closingCash = openingCash.add(netChange)

        val actualGlClosing = run {
            var accBal = BigDecimal.ZERO
            for (je in postedJes) {
                if (filter.toDate != null && je.date > filter.toDate) continue
                for (l in linesByJe[je.id].orEmpty()) {
                    if (l.accountId in cashAccountIds &&
                        (filter.branchId == null || resolver!!.resolveJournalLine(l, je).effectiveBranchId == filter.branchId)
                    ) {
                        accBal = accBal.add(MoneyMath.bdExact(l.debit).subtract(MoneyMath.bdExact(l.credit)))
                    }
                }
            }
            accBal
        }

        val totInflows = opIn.add(invIn).add(finIn)
        val totOutflows = opOut.add(invOut).add(finOut)

        return CashFlowReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            branchId = filter.branchId,
            openingCashBalance = round2(openingCash),
            totalInflows = round2(totInflows),
            totalOutflows = round2(totOutflows),
            operatingNet = round2(opNet),
            investingNet = round2(invNet),
            financingNet = round2(finNet),
            netCashChange = round2(netChange),
            closingCashBalance = round2(closingCash),
            isReconciled = isZeroRounded2Bd(closingCash.subtract(actualGlClosing)),
            accountingNote = if (hasMixedSplits) {
                "القيود المركبة المصنفة ضمن أكثر من نشاط وزّعت نسبياً وفق أوزان الحسابات المقابلة لحسابات النقدية والبنك."
            } else {
                "التدفقات مشتقة بالكامل من قيود الأستاذ العام المرحلة المرتبطة بحسابات الصندوق والبنك."
            },
            rows = listOf(
                CashFlowActivityRowDto("OPERATING", "التدفقات النقدية من الأنشطة التشغيلية", round2(opIn), round2(opOut), round2(opNet), fmtDec(opIn), fmtDec(opOut), fmtDec(opNet)),
                CashFlowActivityRowDto("INVESTING", "التدفقات النقدية من الأنشطة الاستثمارية", round2(invIn), round2(invOut), round2(invNet), fmtDec(invIn), fmtDec(invOut), fmtDec(invNet)),
                CashFlowActivityRowDto("FINANCING", "التدفقات النقدية من الأنشطة التمويلية", round2(finIn), round2(finOut), round2(finNet), fmtDec(finIn), fmtDec(finOut), fmtDec(finNet))
            ),
            openingCashBalanceDecimal = fmtDec(openingCash),
            totalInflowsDecimal = fmtDec(totInflows),
            totalOutflowsDecimal = fmtDec(totOutflows),
            operatingNetDecimal = fmtDec(opNet),
            investingNetDecimal = fmtDec(invNet),
            financingNetDecimal = fmtDec(finNet),
            netCashChangeDecimal = fmtDec(netChange),
            closingCashBalanceDecimal = fmtDec(closingCash)
        )
    }

    // ==================== 6. SALES REPORT ====================

    suspend fun getSalesReport(rawFilter: ReportFilterRequest): SalesReportDto {
        val filter = normalizeFilter(rawFilter)
        val bCtx = buildBranchContext(filter.branchId, filter.warehouseId)
        val customers = dao.getCustomers().associateBy { it.id }
        val branches = dao.getBranches().associateBy { it.id }
        val baseCurrencyCode = dao.getCurrencies().firstOrNull { it.isDefault }?.code
        val targetStatus = filter.status?.lowercase()?.takeIf { it.isNotBlank() } ?: "posted"

        val allSalesInvoices = dao.getSalesInvoices()
        val salesById = allSalesInvoices.associateBy { it.id }
        val allItems = dao.getAllSalesInvoiceItems().groupBy { it.invoiceId }
        val allReturnItems = dao.getAllSalesReturnItems().groupBy { it.salesReturnId }
        val allSalesReturns = dao.getSalesReturns()
        val matchesSalesReturnBranch: (com.example.data.local.SalesReturnEntity) -> Boolean = { ret ->
            val parentBranch = salesById[ret.saleId]?.let { s -> bCtx.resolveDocBranch(s.branchId, s.warehouseId) }
            val retBranch = bCtx.resolveDocBranch(ret.branchId, ret.warehouseId) ?: parentBranch
            bCtx.matchesBranch(retBranch, ret.warehouseId)
        }
        val postedReturns = allSalesReturns.filter { ret ->
            if (ret.status != "posted") return@filter false
            if (filter.fromDate != null && ret.date < filter.fromDate) return@filter false
            if (filter.toDate != null && ret.date > filter.toDate) return@filter false
            matchesSalesReturnBranch(ret)
        }
        val returnsBySaleId = postedReturns.groupBy { it.saleId }

        val filteredInvoices = allSalesInvoices.filter { inv ->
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
        val whBranchById = bCtx.warehouses.mapValues { it.value.branchId }
        val creditRetBaseBySale = InvoiceBalanceHelper.salesReturnCreditBaseMap(
            invoices = filteredInvoices,
            allReturns = allSalesReturns,
            asOf = filter.toDate,
            warehouseBranchById = whBranchById,
            branchPredicate = matchesSalesReturnBranch
        )
        val reportAsOf = filter.toDate ?: engine.today()
        val paidBaseByInvoice = InvoiceBalanceHelper.salesReceiptAllocationBaseMap(
            invoices = filteredInvoices,
            vouchers = dao.getReceiptVouchers(),
            allocations = dao.getAllReceiptVoucherAllocations(),
            journalEntries = dao.getJournalEntries(),
            asOf = reportAsOf,
            warehouseBranchById = whBranchById,
            branchPredicate = { voucher ->
                bCtx.matchesBranch(voucher.branchId, null)
            }
        )

        val rows = mutableListOf<SalesReportRowDto>()
        val byDateMap = linkedMapOf<String, MutableGroupAcc>()
        val byCustMap = linkedMapOf<String, MutableGroupAcc>()
        val byBranchMap = linkedMapOf<String, MutableGroupAcc>()
        val byMethodMap = linkedMapOf<String, MutableGroupAcc>()
        val byProdMap = linkedMapOf<String, MutableGroupAcc>()

        var totGross = BigDecimal.ZERO
        var totDisc = BigDecimal.ZERO
        var totRet = BigDecimal.ZERO
        var totTax = BigDecimal.ZERO
        var totNetInvoices = BigDecimal.ZERO
        var totPaid = BigDecimal.ZERO
        var totOut = BigDecimal.ZERO

        for (inv in filteredInvoices) {
            val fx = inv.exchangeRate
            val grossBase = toBaseBdExact(inv.totalAmount, fx)
            val discBase = toBaseBdExact(inv.discountTotal, fx)
            val taxableForeign = invoiceEffectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive)
            val taxableBase = toBaseBdExact(taxableForeign, fx)
            val taxBase = toBaseBdExact(inv.taxAmount, fx)
            val invoiceNetBase = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount
            else toBaseBdExact(inv.netAmount, fx)
            val historicalPaidBase = if (inv.paymentType.equals("credit", ignoreCase = true)) {
                paidBaseByInvoice[inv.id] ?: BigDecimal.ZERO
            } else {
                toBaseBdExact(inv.paidAmount, fx)
            }
            val balBase = InvoiceBalanceHelper.computeInvoiceBalanceBase(
                status = inv.status,
                paymentType = inv.paymentType,
                exchangeRate = BigDecimal.ONE,
                netAmount = invoiceNetBase,
                baseNetAmount = invoiceNetBase,
                paidAmount = historicalPaidBase,
                postedReturnCreditBase = creditRetBaseBySale[inv.id] ?: BigDecimal.ZERO
            )
            val netBase = balBase.netBase
            val paidBase = balBase.paidBase
            val outBase = balBase.outstandingBase
            val creditBalBase = balBase.creditBalanceBase
            val rets = returnsBySaleId[inv.id].orEmpty()
            var retBase = BigDecimal.ZERO
            for (ret in rets) {
                retBase = retBase.add(if (ret.baseNetAmount > BigDecimal.ZERO) ret.baseNetAmount else toBaseBdExact(ret.netAmount, ret.exchangeRate))
            }
            val rowNetBase = netBase.subtract(retBase)

            val custName = inv.customerId?.let { customers[it]?.name } ?: "عميل نقدي"
            val brId = bCtx.resolveDocBranch(inv.branchId, inv.warehouseId)
            val brName = brId?.let { branches[it]?.name } ?: "غير محدد"

            totGross = totGross.add(grossBase)
            totDisc = totDisc.add(discBase)
            totRet = totRet.add(retBase)
            totTax = totTax.add(taxBase)
            totNetInvoices = totNetInvoices.add(netBase)
            totPaid = totPaid.add(paidBase)
            totOut = totOut.add(outBase)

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
                grossAmount = round2(grossBase),
                discountTotal = round2(discBase),
                taxableAmount = round2(taxableBase),
                taxAmount = round2(taxBase),
                returnsAmount = round2(retBase),
                netAmount = round2(rowNetBase),
                paidAmount = round2(paidBase),
                outstandingAmount = round2(outBase),
                grossAmountDecimal = fmtDec(grossBase),
                discountTotalDecimal = fmtDec(discBase),
                taxableAmountDecimal = fmtDec(taxableBase),
                taxAmountDecimal = fmtDec(taxBase),
                returnsAmountDecimal = fmtDec(retBase),
                netAmountDecimal = fmtDec(rowNetBase),
                paidAmountDecimal = fmtDec(paidBase),
                outstandingAmountDecimal = fmtDec(outBase),
                creditBalance = round2(creditBalBase),
                creditBalanceDecimal = fmtDec(creditBalBase)
            )

            byDateMap.getOrPut(inv.date) { MutableGroupAcc(inv.date, inv.date) }
                .add(1, BigDecimal.ZERO, grossBase, discBase, retBase, taxBase, rowNetBase, paidBase, outBase)
            val custKey = (inv.customerId ?: 0).toString()
            byCustMap.getOrPut(custKey) { MutableGroupAcc(custKey, custName) }
                .add(1, BigDecimal.ZERO, grossBase, discBase, retBase, taxBase, rowNetBase, paidBase, outBase)
            val brKey = (brId ?: 0).toString()
            byBranchMap.getOrPut(brKey) { MutableGroupAcc(brKey, brName) }
                .add(1, BigDecimal.ZERO, grossBase, discBase, retBase, taxBase, rowNetBase, paidBase, outBase)
            val mLabel = when (inv.paymentType) { "cash" -> "نقداً"; "transfer" -> "تحويل بنكي"; else -> "آجل" }
            byMethodMap.getOrPut(inv.paymentType) { MutableGroupAcc(inv.paymentType, mLabel) }
                .add(1, BigDecimal.ZERO, grossBase, discBase, retBase, taxBase, rowNetBase, paidBase, outBase)

            for (item in allItems[inv.id].orEmpty()) {
                if (filter.productId != null && item.productId != filter.productId) continue
                val iGross = toBaseBdExact(item.quantity.multiply(item.price), fx)
                val iDisc = toBaseBdExact(item.discount, fx)
                val iTax = toBaseBdExact(item.taxAmount, fx)
                val iTaxableForeign = if (item.taxableAmount > BigDecimal.ZERO || item.isTaxInclusive) {
                    item.taxableAmount
                } else {
                    item.quantity.multiply(item.price).subtract(item.discount)
                }
                val iTaxable = toBaseBdExact(iTaxableForeign, fx)
                val iNet = iTaxable.add(iTax)
                val baseQty = item.quantity.multiply(item.factor)
                val pKey = item.productId.toString()
                byProdMap.getOrPut(pKey) { MutableGroupAcc(pKey, item.productName) }
                    .add(1, baseQty, iGross, iDisc, BigDecimal.ZERO, iTax, iNet, BigDecimal.ZERO, BigDecimal.ZERO)
            }
            for (ret in rets) {
                for (ri in allReturnItems[ret.id].orEmpty()) {
                    if (filter.productId != null && ri.productId != filter.productId) continue
                    val rTaxable = toBaseBdExact(if (ri.taxableAmount > BigDecimal.ZERO) ri.taxableAmount else ri.total, ret.exchangeRate)
                    val rTax = toBaseBdExact(ri.taxAmount, ret.exchangeRate)
                    val rNet = rTaxable.add(rTax)
                    val rQty = ri.quantity.multiply(ri.factor)
                    val pKey = ri.productId.toString()
                    byProdMap.getOrPut(pKey) { MutableGroupAcc(pKey, ri.productName) }
                        .add(0, rQty.negate(), BigDecimal.ZERO, BigDecimal.ZERO, rNet, rTax.negate(), rNet.negate(), BigDecimal.ZERO, BigDecimal.ZERO)
                }
            }
        }

        val sortedRows = when (filter.sortBy?.lowercase()) {
            "amount", "net" -> if (filter.sortDir.equals("ASC", true)) rows.sortedBy { it.netAmount } else rows.sortedByDescending { it.netAmount }
            else -> if (filter.sortDir.equals("ASC", true)) rows.sortedWith(compareBy({ it.date }, { it.id })) else rows.sortedWith(compareByDescending<SalesReportRowDto> { it.date }.thenByDescending { it.id })
        }

        val netSalesTot = totNetInvoices.subtract(totRet)
        return SalesReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            baseCurrencyCode = baseCurrencyCode,
            totalInvoices = rows.size,
            grossSales = round2(totGross),
            totalDiscounts = round2(totDisc),
            totalReturns = round2(totRet),
            totalTax = round2(totTax),
            netSales = round2(netSalesTot),
            totalPaid = round2(totPaid),
            outstandingReceivables = round2(totOut),
            byDate = byDateMap.values.sortedByDescending { it.key }.map { it.toDto() },
            byCustomer = byCustMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byProduct = byProdMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byBranch = byBranchMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byPaymentMethod = byMethodMap.values.sortedByDescending { it.net }.map { it.toDto() },
            totalRows = sortedRows.size,
            page = filter.page,
            pageSize = filter.pageSize,
            rows = paginate(sortedRows, filter.page, filter.pageSize),
            grossSalesDecimal = fmtDec(totGross),
            totalDiscountsDecimal = fmtDec(totDisc),
            totalReturnsDecimal = fmtDec(totRet),
            totalTaxDecimal = fmtDec(totTax),
            netSalesDecimal = fmtDec(netSalesTot),
            totalPaidDecimal = fmtDec(totPaid),
            outstandingReceivablesDecimal = fmtDec(totOut)
        )
    }

    // ==================== 7. PURCHASE REPORT ====================

    suspend fun getPurchaseReport(rawFilter: ReportFilterRequest): PurchaseReportDto {
        val filter = normalizeFilter(rawFilter)
        val bCtx = buildBranchContext(filter.branchId, filter.warehouseId)
        val suppliers = dao.getSuppliers().associateBy { it.id }
        val branches = dao.getBranches().associateBy { it.id }
        val baseCurrencyCode = dao.getCurrencies().firstOrNull { it.isDefault }?.code
        val targetStatus = filter.status?.lowercase()?.takeIf { it.isNotBlank() } ?: "posted"

        val allPurchaseInvoices = dao.getPurchaseInvoices()
        val purchById = allPurchaseInvoices.associateBy { it.id }
        val allItems = dao.getAllPurchaseInvoiceItems().groupBy { it.invoiceId }
        val allReturnItems = dao.getAllPurchaseReturnItems().groupBy { it.purchaseReturnId }
        val allPurchaseReturns = dao.getPurchaseReturns()
        val matchesPurchaseReturnBranch: (com.example.data.local.PurchaseReturnEntity) -> Boolean = { ret ->
            val parentBranch = purchById[ret.purchaseId]?.let { p -> bCtx.resolveDocBranch(p.branchId, p.warehouseId) }
            val retBranch = bCtx.resolveDocBranch(ret.branchId, ret.warehouseId) ?: parentBranch
            bCtx.matchesBranch(retBranch, ret.warehouseId)
        }
        val postedReturns = allPurchaseReturns.filter { ret ->
            if (ret.status != "posted") return@filter false
            if (filter.fromDate != null && ret.date < filter.fromDate) return@filter false
            if (filter.toDate != null && ret.date > filter.toDate) return@filter false
            matchesPurchaseReturnBranch(ret)
        }
        val returnsByPurchaseId = postedReturns.groupBy { it.purchaseId }

        val filteredInvoices = allPurchaseInvoices.filter { inv ->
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
        val whBranchById = bCtx.warehouses.mapValues { it.value.branchId }
        val creditRetBaseByPurchase = InvoiceBalanceHelper.purchaseReturnCreditBaseMap(
            invoices = filteredInvoices,
            allReturns = allPurchaseReturns,
            asOf = filter.toDate,
            warehouseBranchById = whBranchById,
            branchPredicate = matchesPurchaseReturnBranch
        )
        val reportAsOf = filter.toDate ?: engine.today()
        val paidBaseByInvoice = InvoiceBalanceHelper.purchasePaymentAllocationBaseMap(
            invoices = filteredInvoices,
            vouchers = dao.getPaymentVouchers(),
            allocations = dao.getAllPaymentVoucherAllocations(),
            journalEntries = dao.getJournalEntries(),
            asOf = reportAsOf,
            warehouseBranchById = whBranchById,
            branchPredicate = { voucher ->
                bCtx.matchesBranch(voucher.branchId, null)
            }
        )

        val rows = mutableListOf<PurchaseReportRowDto>()
        val byDateMap = linkedMapOf<String, MutableGroupAcc>()
        val bySupMap = linkedMapOf<String, MutableGroupAcc>()
        val byMethodMap = linkedMapOf<String, MutableGroupAcc>()
        val byProdMap = linkedMapOf<String, MutableGroupAcc>()

        var totGross = BigDecimal.ZERO
        var totDisc = BigDecimal.ZERO
        var totRet = BigDecimal.ZERO
        var totTax = BigDecimal.ZERO
        var totNetPurchases = BigDecimal.ZERO
        var totPaid = BigDecimal.ZERO
        var totOut = BigDecimal.ZERO

        for (inv in filteredInvoices) {
            val fx = inv.exchangeRate
            val grossBase = toBaseBdExact(inv.totalAmount, fx)
            val discBase = toBaseBdExact(inv.discountTotal, fx)
            val taxableForeign = invoiceEffectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive)
            val taxableBase = toBaseBdExact(taxableForeign, fx)
            val taxBase = toBaseBdExact(inv.taxAmount, fx)
            val invoiceNetBase = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount
            else toBaseBdExact(inv.netAmount, fx)
            val historicalPaidBase = if (inv.paymentType.equals("credit", ignoreCase = true)) {
                paidBaseByInvoice[inv.id] ?: BigDecimal.ZERO
            } else {
                toBaseBdExact(inv.paidAmount, fx)
            }
            val balBase = InvoiceBalanceHelper.computeInvoiceBalanceBase(
                status = inv.status,
                paymentType = inv.paymentType,
                exchangeRate = BigDecimal.ONE,
                netAmount = invoiceNetBase,
                baseNetAmount = invoiceNetBase,
                paidAmount = historicalPaidBase,
                postedReturnCreditBase = creditRetBaseByPurchase[inv.id] ?: BigDecimal.ZERO
            )
            val netBase = balBase.netBase
            val paidBase = balBase.paidBase
            val outBase = balBase.outstandingBase
            val creditBalBase = balBase.creditBalanceBase
            val rets = returnsByPurchaseId[inv.id].orEmpty()
            var retBase = BigDecimal.ZERO
            for (ret in rets) {
                retBase = retBase.add(if (ret.baseNetAmount > BigDecimal.ZERO) ret.baseNetAmount else toBaseBdExact(ret.netAmount, ret.exchangeRate))
            }
            val rowNetBase = netBase.subtract(retBase)

            val supName = suppliers[inv.supplierId]?.name ?: "مورد #${inv.supplierId}"
            val brId = bCtx.resolveDocBranch(inv.branchId, inv.warehouseId)
            val brName = brId?.let { branches[it]?.name } ?: "غير محدد"

            totGross = totGross.add(grossBase)
            totDisc = totDisc.add(discBase)
            totRet = totRet.add(retBase)
            totTax = totTax.add(taxBase)
            totNetPurchases = totNetPurchases.add(netBase)
            totPaid = totPaid.add(paidBase)
            totOut = totOut.add(outBase)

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
                grossAmount = round2(grossBase),
                discountTotal = round2(discBase),
                taxableAmount = round2(taxableBase),
                taxAmount = round2(taxBase),
                returnsAmount = round2(retBase),
                netAmount = round2(rowNetBase),
                paidAmount = round2(paidBase),
                outstandingAmount = round2(outBase),
                grossAmountDecimal = fmtDec(grossBase),
                discountTotalDecimal = fmtDec(discBase),
                taxableAmountDecimal = fmtDec(taxableBase),
                taxAmountDecimal = fmtDec(taxBase),
                returnsAmountDecimal = fmtDec(retBase),
                netAmountDecimal = fmtDec(rowNetBase),
                paidAmountDecimal = fmtDec(paidBase),
                outstandingAmountDecimal = fmtDec(outBase),
                creditBalance = round2(creditBalBase),
                creditBalanceDecimal = fmtDec(creditBalBase)
            )

            byDateMap.getOrPut(inv.date) { MutableGroupAcc(inv.date, inv.date) }
                .add(1, BigDecimal.ZERO, grossBase, discBase, retBase, taxBase, rowNetBase, paidBase, outBase)
            val supKey = inv.supplierId.toString()
            bySupMap.getOrPut(supKey) { MutableGroupAcc(supKey, supName) }
                .add(1, BigDecimal.ZERO, grossBase, discBase, retBase, taxBase, rowNetBase, paidBase, outBase)
            val mLabel = when (inv.paymentType) { "cash" -> "نقداً"; "transfer" -> "تحويل بنكي"; else -> "آجل" }
            byMethodMap.getOrPut(inv.paymentType) { MutableGroupAcc(inv.paymentType, mLabel) }
                .add(1, BigDecimal.ZERO, grossBase, discBase, retBase, taxBase, rowNetBase, paidBase, outBase)

            for (item in allItems[inv.id].orEmpty()) {
                if (filter.productId != null && item.productId != filter.productId) continue
                val iGross = toBaseBdExact(item.quantity.multiply(item.price), fx)
                val iDisc = toBaseBdExact(item.discount, fx)
                val iTax = toBaseBdExact(item.taxAmount, fx)
                val iTaxableForeign = if (item.taxableAmount > BigDecimal.ZERO || item.isTaxInclusive) {
                    item.taxableAmount
                } else {
                    item.quantity.multiply(item.price).subtract(item.discount)
                }
                val iTaxable = toBaseBdExact(iTaxableForeign, fx)
                val iNet = iTaxable.add(iTax)
                val baseQty = item.quantity.multiply(item.factor)
                val pKey = item.productId.toString()
                byProdMap.getOrPut(pKey) { MutableGroupAcc(pKey, item.productName) }
                    .add(1, baseQty, iGross, iDisc, BigDecimal.ZERO, iTax, iNet, BigDecimal.ZERO, BigDecimal.ZERO)
            }
            for (ret in rets) {
                for (ri in allReturnItems[ret.id].orEmpty()) {
                    if (filter.productId != null && ri.productId != filter.productId) continue
                    val rTaxable = toBaseBdExact(if (ri.taxableAmount > BigDecimal.ZERO) ri.taxableAmount else ri.total, ret.exchangeRate)
                    val rTax = toBaseBdExact(ri.taxAmount, ret.exchangeRate)
                    val rNet = rTaxable.add(rTax)
                    val rQty = ri.quantity.multiply(ri.factor)
                    val pKey = ri.productId.toString()
                    byProdMap.getOrPut(pKey) { MutableGroupAcc(pKey, ri.productName) }
                        .add(0, rQty.negate(), BigDecimal.ZERO, BigDecimal.ZERO, rNet, rTax.negate(), rNet.negate(), BigDecimal.ZERO, BigDecimal.ZERO)
                }
            }
        }

        val sortedRows = when (filter.sortBy?.lowercase()) {
            "amount", "net" -> if (filter.sortDir.equals("ASC", true)) rows.sortedBy { it.netAmount } else rows.sortedByDescending { it.netAmount }
            else -> if (filter.sortDir.equals("ASC", true)) rows.sortedWith(compareBy({ it.date }, { it.id })) else rows.sortedWith(compareByDescending<PurchaseReportRowDto> { it.date }.thenByDescending { it.id })
        }

        val netPurchasesTot = totNetPurchases.subtract(totRet)
        return PurchaseReportDto(
            fromDate = filter.fromDate,
            toDate = filter.toDate,
            baseCurrencyCode = baseCurrencyCode,
            totalInvoices = rows.size,
            grossPurchases = round2(totGross),
            totalDiscounts = round2(totDisc),
            totalReturns = round2(totRet),
            totalTax = round2(totTax),
            netPurchases = round2(netPurchasesTot),
            totalPaid = round2(totPaid),
            outstandingPayables = round2(totOut),
            byDate = byDateMap.values.sortedByDescending { it.key }.map { it.toDto() },
            bySupplier = bySupMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byProduct = byProdMap.values.sortedByDescending { it.net }.map { it.toDto() },
            byPaymentMethod = byMethodMap.values.sortedByDescending { it.net }.map { it.toDto() },
            totalRows = sortedRows.size,
            page = filter.page,
            pageSize = filter.pageSize,
            rows = paginate(sortedRows, filter.page, filter.pageSize),
            grossPurchasesDecimal = fmtDec(totGross),
            totalDiscountsDecimal = fmtDec(totDisc),
            totalReturnsDecimal = fmtDec(totRet),
            totalTaxDecimal = fmtDec(totTax),
            netPurchasesDecimal = fmtDec(netPurchasesTot),
            totalPaidDecimal = fmtDec(totPaid),
            outstandingPayablesDecimal = fmtDec(totOut)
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
        val baseCurrencyCode = dao.getCurrencies().firstOrNull { it.isDefault }?.code

        data class RawStmtLine(
            val date: String,
            val order: Int,
            val sourceType: String,
            val sourceId: Int,
            val documentNo: Int?,
            val referenceNo: String?,
            val description: String,
            val debit: BigDecimal,
            val credit: BigDecimal
        )

        val allLines = mutableListOf<RawStmtLine>()
        val partnerNo: Int
        val partnerName: String
        val isTaxExempt: Boolean
        val initialStaticOpening: BigDecimal

        if (kind == "customer") {
            val cust = dao.getCustomerById(partnerId)
                ?: throw IllegalArgumentException("العميل المحدد غير موجود")
            partnerNo = cust.no
            partnerName = cust.name
            isTaxExempt = cust.isTaxExempt
            var postedBatchOpenNet = BigDecimal.ZERO
            for (b in dao.getOpeningBalanceBatches().filter { it.status == "posted" }) {
                for (l in dao.getOpeningBalanceLines(b.id)) {
                    if (l.customerId == partnerId) {
                        postedBatchOpenNet = postedBatchOpenNet.add(MoneyMath.bdExact(l.debitBase).subtract(MoneyMath.bdExact(l.creditBase)))
                    }
                }
            }
            val signedStatic = if (cust.balanceType.equals("credit", true)) MoneyMath.bdExact(cust.openingBalance).negate() else MoneyMath.bdExact(cust.openingBalance)
            initialStaticOpening = signedStatic.subtract(postedBatchOpenNet)

            val resolver = BranchResolver.load(dao)
            val entriesById = dao.getJournalEntries()
                .filter { it.status == "posted" || it.status == "reversed" }
                .associateBy { it.id }

            val custInvoices = dao.getSalesInvoicesByCustomer(partnerId)
            val custInvById = custInvoices.associateBy { it.id }
            for (inv in custInvoices) {
                if (inv.status != "posted") continue
                if (filter.branchId != null && resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId) != filter.branchId) continue
                val baseNet = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount else toBaseBdExact(inv.netAmount, inv.exchangeRate)
                if (inv.paymentType == "credit") {
                    allLines += RawStmtLine(inv.date, 1, "SALES_INVOICE", inv.id, inv.no, null, "فاتورة مبيعات آجلة #${inv.no}", baseNet, BigDecimal.ZERO)
                } else {
                    allLines += RawStmtLine(inv.date, 1, "SALES_INVOICE", inv.id, inv.no, null, "فاتورة مبيعات (${if (inv.paymentType == "transfer") "تحويل" else "نقدي"}) #${inv.no}", baseNet, baseNet)
                }
            }
            for (ret in dao.getSalesReturns()) {
                if (ret.status != "posted" || ret.customerId != partnerId) continue
                val parentBranch = custInvById[ret.saleId]?.let { s -> resolver.resolveDocumentBranch(s.branchId, s.warehouseId) } ?: resolver.getSalesBranch(ret.saleId)
                val retBranch = resolver.resolveDocumentBranch(ret.branchId, ret.warehouseId) ?: parentBranch
                if (filter.branchId != null && retBranch != filter.branchId) continue
                val baseNet = if (ret.baseNetAmount > BigDecimal.ZERO) ret.baseNetAmount else toBaseBdExact(ret.netAmount, ret.exchangeRate)
                if (ret.paymentType == "credit") {
                    allLines += RawStmtLine(ret.date, 2, "SALES_RETURN", ret.id, ret.invoiceNo, null, "مردود مبيعات آجل #${ret.invoiceNo}", BigDecimal.ZERO, baseNet)
                } else {
                    allLines += RawStmtLine(ret.date, 2, "SALES_RETURN", ret.id, ret.invoiceNo, null, "مردود مبيعات نقدي/تحويل #${ret.invoiceNo}", baseNet, baseNet)
                }
            }
            val receiptAllocsByVoucher = dao.getAllReceiptVoucherAllocations().groupBy { it.voucherId }
            for (v in dao.getReceiptVouchersByCustomer(partnerId)) {
                if (v.status != "posted" && v.status != "reversed") continue
                val origJe = v.journalEntryId?.let { entriesById[it] }
                val revId = v.reversalJournalEntryId ?: origJe?.reversedById
                val revJe = revId?.let { entriesById[it] }
                if (v.status == "reversed" && revJe == null) continue
                if (filter.branchId != null && v.branchId != filter.branchId) continue

                val postingDate = origJe?.date ?: v.date
                var totalAllocatedForeign = BigDecimal.ZERO
                for (alloc in receiptAllocsByVoucher[v.id].orEmpty()) {
                    totalAllocatedForeign = totalAllocatedForeign.add(alloc.allocatedAmount)
                    val inv = custInvById[alloc.salesInvoiceId] ?: continue
                    if (inv.status != "posted") continue
                    val invBranch = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId)
                    if (invBranch != null && v.branchId != invBranch) continue
                    if (filter.branchId != null && invBranch != filter.branchId) continue
                    val invFx = if (inv.exchangeRate > BigDecimal.ZERO) inv.exchangeRate else BigDecimal.ONE
                    val allocBase = alloc.allocatedAmount.multiply(invFx).setScale(2, RoundingMode.HALF_UP)
                    allLines += RawStmtLine(
                        postingDate,
                        3,
                        "RECEIPT_VOUCHER",
                        v.id,
                        v.no,
                        v.referenceNo,
                        "سند قبض #${v.no} - تخصيص فاتورة #${inv.no}${v.note?.let { " - $it" } ?: ""}",
                        BigDecimal.ZERO,
                        allocBase
                    )
                }

                val unallocatedForeign = v.amount.subtract(totalAllocatedForeign).max(BigDecimal.ZERO)
                if (unallocatedForeign > BigDecimal.ZERO) {
                    val vFx = if (v.exchangeRate > BigDecimal.ZERO) v.exchangeRate else BigDecimal.ONE
                    val advBase = unallocatedForeign.multiply(vFx).setScale(2, RoundingMode.HALF_UP)
                    allLines += RawStmtLine(
                        postingDate,
                        3,
                        "RECEIPT_VOUCHER",
                        v.id,
                        v.no,
                        v.referenceNo,
                        "سند قبض #${v.no} - دفعة مقدمة غير مخصصة${v.note?.let { " - $it" } ?: ""}",
                        BigDecimal.ZERO,
                        advBase
                    )
                }
            }
            val arId = dao.getAccountBySystemKey("AR")?.id
            for (jl in dao.getJournalLinesByCustomer(partnerId)) {
                val je = entriesById[jl.journalEntryId] ?: continue
                if (filter.branchId != null && resolver.resolveJournalLine(jl, je).effectiveBranchId != filter.branchId) continue
                if (arId != null && jl.accountId != arId) continue
                if (je.sourceType in setOf("MANUAL", "OPENING_BALANCE", "REVERSAL")) {
                    allLines += RawStmtLine(je.date, 4, je.sourceType, je.sourceId, je.entryNo, je.referenceNo, je.description, MoneyMath.bdExact(jl.debit), MoneyMath.bdExact(jl.credit))
                }
            }
        } else {
            val sup = dao.getSupplierById(partnerId)
                ?: throw IllegalArgumentException("المورد المحدد غير موجود")
            partnerNo = sup.no
            partnerName = sup.name
            isTaxExempt = sup.isTaxExempt
            var postedBatchOpenNet = BigDecimal.ZERO
            for (b in dao.getOpeningBalanceBatches().filter { it.status == "posted" }) {
                for (l in dao.getOpeningBalanceLines(b.id)) {
                    if (l.supplierId == partnerId) {
                        postedBatchOpenNet = postedBatchOpenNet.add(MoneyMath.bdExact(l.creditBase).subtract(MoneyMath.bdExact(l.debitBase)))
                    }
                }
            }
            val signedStatic = if (sup.balanceType.equals("debit", true)) MoneyMath.bdExact(sup.openingBalance).negate() else MoneyMath.bdExact(sup.openingBalance)
            initialStaticOpening = signedStatic.subtract(postedBatchOpenNet)

            val resolver = BranchResolver.load(dao)
            val entriesById = dao.getJournalEntries()
                .filter { it.status == "posted" || it.status == "reversed" }
                .associateBy { it.id }

            val supInvoices = dao.getPurchaseInvoicesBySupplier(partnerId)
            val supInvById = supInvoices.associateBy { it.id }
            for (inv in supInvoices) {
                if (inv.status != "posted") continue
                if (filter.branchId != null && resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId) != filter.branchId) continue
                val baseNet = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount else toBaseBdExact(inv.netAmount, inv.exchangeRate)
                if (inv.paymentType == "credit") {
                    allLines += RawStmtLine(inv.date, 1, "PURCHASE_INVOICE", inv.id, inv.invoiceNo, null, "فاتورة مشتريات آجلة #${inv.invoiceNo}", BigDecimal.ZERO, baseNet)
                } else {
                    allLines += RawStmtLine(inv.date, 1, "PURCHASE_INVOICE", inv.id, inv.invoiceNo, null, "فاتورة مشتريات (${if (inv.paymentType == "transfer") "تحويل" else "نقدي"}) #${inv.invoiceNo}", baseNet, baseNet)
                }
            }
            for (ret in dao.getPurchaseReturns()) {
                if (ret.status != "posted" || ret.supplierId != partnerId) continue
                val parentBranch = supInvById[ret.purchaseId]?.let { p -> resolver.resolveDocumentBranch(p.branchId, p.warehouseId) } ?: resolver.getPurchaseBranch(ret.purchaseId)
                val retBranch = resolver.resolveDocumentBranch(ret.branchId, ret.warehouseId) ?: parentBranch
                if (filter.branchId != null && retBranch != filter.branchId) continue
                val baseNet = if (ret.baseNetAmount > BigDecimal.ZERO) ret.baseNetAmount else toBaseBdExact(ret.netAmount, ret.exchangeRate)
                if (ret.paymentType == "credit") {
                    allLines += RawStmtLine(ret.date, 2, "PURCHASE_RETURN", ret.id, ret.invoiceNo, null, "مردود مشتريات آجل #${ret.invoiceNo}", baseNet, BigDecimal.ZERO)
                } else {
                    allLines += RawStmtLine(ret.date, 2, "PURCHASE_RETURN", ret.id, ret.invoiceNo, null, "مردود مشتريات نقدي/تحويل #${ret.invoiceNo}", baseNet, baseNet)
                }
            }
            val paymentAllocsByVoucher = dao.getAllPaymentVoucherAllocations().groupBy { it.voucherId }
            for (v in dao.getPaymentVouchersBySupplier(partnerId)) {
                if (v.status != "posted" && v.status != "reversed") continue
                val origJe = v.journalEntryId?.let { entriesById[it] }
                val revId = v.reversalJournalEntryId ?: origJe?.reversedById
                val revJe = revId?.let { entriesById[it] }
                if (v.status == "reversed" && revJe == null) continue
                if (filter.branchId != null && v.branchId != filter.branchId) continue

                val postingDate = origJe?.date ?: v.date
                var totalAllocatedForeign = BigDecimal.ZERO
                for (alloc in paymentAllocsByVoucher[v.id].orEmpty()) {
                    totalAllocatedForeign = totalAllocatedForeign.add(alloc.allocatedAmount)
                    val inv = supInvById[alloc.purchaseInvoiceId] ?: continue
                    if (inv.status != "posted") continue
                    val invBranch = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId)
                    if (invBranch != null && v.branchId != invBranch) continue
                    if (filter.branchId != null && invBranch != filter.branchId) continue
                    val invFx = if (inv.exchangeRate > BigDecimal.ZERO) inv.exchangeRate else BigDecimal.ONE
                    val allocBase = alloc.allocatedAmount.multiply(invFx).setScale(2, RoundingMode.HALF_UP)
                    allLines += RawStmtLine(
                        postingDate,
                        3,
                        "PAYMENT_VOUCHER",
                        v.id,
                        v.no,
                        v.referenceNo,
                        "سند صرف #${v.no} - تخصيص فاتورة #${inv.invoiceNo}${v.note?.let { " - $it" } ?: ""}",
                        allocBase,
                        BigDecimal.ZERO
                    )
                }

                val unallocatedForeign = v.amount.subtract(totalAllocatedForeign).max(BigDecimal.ZERO)
                if (unallocatedForeign > BigDecimal.ZERO) {
                    val vFx = if (v.exchangeRate > BigDecimal.ZERO) v.exchangeRate else BigDecimal.ONE
                    val advBase = unallocatedForeign.multiply(vFx).setScale(2, RoundingMode.HALF_UP)
                    allLines += RawStmtLine(
                        postingDate,
                        3,
                        "PAYMENT_VOUCHER",
                        v.id,
                        v.no,
                        v.referenceNo,
                        "سند صرف #${v.no} - سداد مقدم غير مخصص${v.note?.let { " - $it" } ?: ""}",
                        advBase,
                        BigDecimal.ZERO
                    )
                }
            }
            val apId = dao.getAccountBySystemKey("AP")?.id
            for (jl in dao.getJournalLinesBySupplier(partnerId)) {
                val je = entriesById[jl.journalEntryId] ?: continue
                if (filter.branchId != null && resolver.resolveJournalLine(jl, je).effectiveBranchId != filter.branchId) continue
                if (apId != null && jl.accountId != apId) continue
                if (je.sourceType in setOf("MANUAL", "OPENING_BALANCE", "REVERSAL")) {
                    allLines += RawStmtLine(je.date, 4, je.sourceType, je.sourceId, je.entryNo, je.referenceNo, je.description, MoneyMath.bdExact(jl.debit), MoneyMath.bdExact(jl.credit))
                }
            }
        }

        val sorted = allLines.sortedWith(compareBy({ it.date }, { it.order }, { it.sourceId }))
        var openingBal = initialStaticOpening
        for (l in sorted) {
            if (filter.fromDate != null && l.date < filter.fromDate) {
                val delta = if (kind == "customer") l.debit.subtract(l.credit) else l.credit.subtract(l.debit)
                openingBal = openingBal.add(delta)
            }
        }

        var running = openingBal
        var totDebit = BigDecimal.ZERO
        var totCredit = BigDecimal.ZERO
        var totInvoices = BigDecimal.ZERO
        var totVouchers = BigDecimal.ZERO
        var totReturns = BigDecimal.ZERO
        var totAdjustments = BigDecimal.ZERO
        val outLines = mutableListOf<PartnerStatementLineDto>()

        for (l in sorted) {
            if (filter.fromDate != null && l.date < filter.fromDate) continue
            if (filter.toDate != null && l.date > filter.toDate) continue
            totDebit = totDebit.add(l.debit)
            totCredit = totCredit.add(l.credit)
            val delta = if (kind == "customer") l.debit.subtract(l.credit) else l.credit.subtract(l.debit)
            running = running.add(delta)
            when (l.sourceType) {
                "SALES_INVOICE" -> totInvoices = totInvoices.add(l.debit)
                "PURCHASE_INVOICE" -> totInvoices = totInvoices.add(l.credit)
                "SALES_RETURN" -> totReturns = totReturns.add(l.credit)
                "PURCHASE_RETURN" -> totReturns = totReturns.add(l.debit)
                "RECEIPT_VOUCHER" -> totVouchers = totVouchers.add(l.credit)
                "PAYMENT_VOUCHER" -> totVouchers = totVouchers.add(l.debit)
                else -> totAdjustments = totAdjustments.add(delta)
            }
            outLines += PartnerStatementLineDto(
                date = l.date,
                sourceType = l.sourceType,
                sourceId = l.sourceId,
                documentNo = l.documentNo,
                referenceNo = l.referenceNo,
                description = l.description,
                debit = round2(l.debit),
                credit = round2(l.credit),
                runningBalance = round2(running),
                debitDecimal = fmtDec(l.debit),
                creditDecimal = fmtDec(l.credit),
                runningBalanceDecimal = fmtDec(running)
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
            baseCurrencyCode = baseCurrencyCode,
            openingBalance = round2(openingBal),
            totalInvoices = round2(totInvoices),
            totalReceiptsOrPayments = round2(totVouchers),
            totalReturns = round2(totReturns),
            totalAdjustments = round2(totAdjustments),
            totalDebit = round2(totDebit),
            totalCredit = round2(totCredit),
            closingBalance = round2(running),
            lines = outLines,
            openingBalanceDecimal = fmtDec(openingBal),
            totalInvoicesDecimal = fmtDec(totInvoices),
            totalReceiptsOrPaymentsDecimal = fmtDec(totVouchers),
            totalReturnsDecimal = fmtDec(totReturns),
            totalAdjustmentsDecimal = fmtDec(totAdjustments),
            totalDebitDecimal = fmtDec(totDebit),
            totalCreditDecimal = fmtDec(totCredit),
            closingBalanceDecimal = fmtDec(running)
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

        var totTaxable = BigDecimal.ZERO
        var totTax = BigDecimal.ZERO
        var totNet = BigDecimal.ZERO

        for (e in list) {
            val fx = e.exchangeRate
            val taxableForeign = if (e.taxableAmount > BigDecimal.ZERO || e.isTaxInclusive) e.taxableAmount else e.amount
            val taxableBase = toBaseBdExact(taxableForeign, fx)
            val taxBase = toBaseBdExact(e.taxAmount, fx)
            val netBase = if (e.baseNetAmount > BigDecimal.ZERO) e.baseNetAmount else toBaseBdExact(e.netAmount, fx)
            val accName = accountsById[e.expenseAccountId]?.name ?: ""
            val cat = e.categoryName.ifBlank { accName.ifBlank { "مصروفات عامة" } }

            totTaxable = totTaxable.add(taxableBase)
            totTax = totTax.add(taxBase)
            totNet = totNet.add(netBase)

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
                taxableAmount = round2(taxableBase),
                taxAmount = round2(taxBase),
                netAmount = round2(netBase),
                note = e.note,
                taxableAmountDecimal = fmtDec(taxableBase),
                taxAmountDecimal = fmtDec(taxBase),
                netAmountDecimal = fmtDec(netBase)
            )

            byCatMap.getOrPut(cat) { MutableGroupAcc(cat, cat) }
                .add(1, BigDecimal.ZERO, taxableBase, BigDecimal.ZERO, BigDecimal.ZERO, taxBase, netBase, if (e.paymentMode == "PAID") netBase else BigDecimal.ZERO, if (e.paymentMode == "UNPAID") netBase else BigDecimal.ZERO)
            val aKey = e.expenseAccountId.toString()
            byAccMap.getOrPut(aKey) { MutableGroupAcc(aKey, accName.ifBlank { cat }) }
                .add(1, BigDecimal.ZERO, taxableBase, BigDecimal.ZERO, BigDecimal.ZERO, taxBase, netBase, BigDecimal.ZERO, BigDecimal.ZERO)
            byDateMap.getOrPut(e.date) { MutableGroupAcc(e.date, e.date) }
                .add(1, BigDecimal.ZERO, taxableBase, BigDecimal.ZERO, BigDecimal.ZERO, taxBase, netBase, BigDecimal.ZERO, BigDecimal.ZERO)
            val mLabel = if (e.paymentMode == "PAID") "مدفوع مباشرة" else "مستحق (غير مدفوع)"
            byModeMap.getOrPut(e.paymentMode) { MutableGroupAcc(e.paymentMode, mLabel) }
                .add(1, BigDecimal.ZERO, taxableBase, BigDecimal.ZERO, BigDecimal.ZERO, taxBase, netBase, BigDecimal.ZERO, BigDecimal.ZERO)
        }

        val cmpNet: Double?
        val cmpDiff: Double?
        val cmpPct: Double?
        val cmpNetDec: String?
        val cmpDiffDec: String?
        if (filter.compareFromDate != null || filter.compareToDate != null) {
            val prevList = filterExpenses(filter.compareFromDate, filter.compareToDate)
            var prevTotal = BigDecimal.ZERO
            for (pe in prevList) {
                prevTotal = prevTotal.add(if (pe.baseNetAmount > BigDecimal.ZERO) pe.baseNetAmount else toBaseBdExact(pe.netAmount, pe.exchangeRate))
            }
            val diffBd = totNet.subtract(prevTotal)
            cmpNet = round2(prevTotal)
            cmpDiff = round2(diffBd)
            cmpPct = computeComparisonPercent(diffBd, prevTotal)
            cmpNetDec = fmtDec(prevTotal)
            cmpDiffDec = fmtDec(diffBd)
        } else {
            cmpNet = null
            cmpDiff = null
            cmpPct = null
            cmpNetDec = null
            cmpDiffDec = null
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
            totalAmountBeforeTax = round2(totTaxable),
            totalTax = round2(totTax),
            totalExpenses = round2(totNet),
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
            rows = paginate(sortedRows, filter.page, filter.pageSize),
            totalAmountBeforeTaxDecimal = fmtDec(totTaxable),
            totalTaxDecimal = fmtDec(totTax),
            totalExpensesDecimal = fmtDec(totNet),
            comparisonTotalExpensesDecimal = cmpNetDec,
            comparisonDifferenceDecimal = cmpDiffDec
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

        val totalValBd = MoneyMath.sumBd(filteredBalances.map { MoneyMath.bdOrNull(it.totalValueDecimal) ?: MoneyMath.bdExact(it.totalValue) }, 2)
        val totalQtyBd = MoneyMath.sumBd(filteredBalances.map { MoneyMath.bdOrNull(it.quantityBaseDecimal) ?: MoneyMath.bdExact(it.quantityBase) }, 4)
        val glBalBd = recon.inventoryGlBalanceDecimal?.let { MoneyMath.bd(it) } ?: MoneyMath.bdExact(recon.inventoryGlBalance)
        val physicalTotalBd = recon.totalPhysicalValuationDecimal?.let { MoneyMath.bd(it) } ?: MoneyMath.bdExact(recon.totalPhysicalValuation)
        val varianceBd = MoneyMath.round2(physicalTotalBd.subtract(glBalBd))

        // Accurate lowStockItems using product.minStockLevel (fixes <= 5 hardcode bug!)
        val lowStockItems = dao.getAllProductStocks().mapNotNull { st ->
            if (bCtx.allowedWarehouseIds != null && st.warehouseId !in bCtx.allowedWarehouseIds) return@mapNotNull null
            if (filter.productId != null && st.productId != filter.productId) return@mapNotNull null
            val prod = productsById[st.productId] ?: return@mapNotNull null
            val wh = warehousesById[st.warehouseId] ?: return@mapNotNull null
            if (st.quantity <= prod.minStockLevel) {
                val avgBd = engine.inventory.effectiveAvgCostBd(st, pUnits.filter { it.productStockId == st.id })
                val deficitBd = MoneyMath.round(prod.minStockLevel.subtract(st.quantity).max(BigDecimal.ZERO), 4)
                LowStockItemDto(
                    productId = prod.id,
                    productNo = prod.no,
                    productName = prod.name,
                    warehouseId = wh.id,
                    warehouseName = wh.name,
                    currentQty = st.quantity.toDouble(),
                    minStockLevel = prod.minStockLevel.toDouble(),
                    deficitQty = deficitBd.toDouble(),
                    avgCostBase = avgBd.toDouble(),
                    currentQtyDecimal = MoneyMath.formatDecimal(st.quantity, 0),
                    minStockLevelDecimal = MoneyMath.formatDecimal(prod.minStockLevel, 0),
                    deficitQtyDecimal = MoneyMath.formatDecimal(deficitBd, 0),
                    avgCostBaseDecimal = MoneyMath.formatDecimal(avgBd, 2)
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
            totalValuation = totalValBd.toDouble(),
            totalQuantityBase = totalQtyBd.toDouble(),
            inventoryGlBalance = glBalBd.toDouble(),
            isGlReconciled = recon.isGlReconciled,
            glVariance = varianceBd.toDouble(),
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
            transfers = transfers,
            totalValuationDecimal = fmtDec(totalValBd),
            totalQuantityBaseDecimal = MoneyMath.formatDecimal(totalQtyBd, 0),
            inventoryGlBalanceDecimal = fmtDec(glBalBd),
            glVarianceDecimal = fmtDec(varianceBd)
        )
    }

    // ==================== 11. TAX REPORT & 4-WAY RECONCILIATION ====================

    private data class MutableTaxRateAcc(
        val taxCode: String,
        val taxName: String,
        val taxType: String,
        val taxRate: BigDecimal,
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
        val defaultOutId = allAccounts.firstOrNull { it.systemKey == "TAX_OUTPUT" }?.id
            ?: allAccounts.firstOrNull { it.code == "6101" }?.id
            ?: allAccounts.firstOrNull { it.systemTag?.trim()?.uppercase() == "TAX_OUTPUT" }?.id
        val defaultInId = allAccounts.firstOrNull { it.systemKey == "TAX_INPUT" }?.id
            ?: allAccounts.firstOrNull { it.code == "6102" }?.id
            ?: allAccounts.firstOrNull { it.systemTag?.trim()?.uppercase() == "TAX_INPUT" }?.id

        val outIds = linkedSetOf<Int>()
        val inIds = linkedSetOf<Int>()
        val linkedIds = linkedSetOf<Int>()
        defaultOutId?.let { outIds.add(it); linkedIds.add(it) }
        defaultInId?.let { inIds.add(it); linkedIds.add(it) }
        for (tc in allTaxConfigs) {
            tc.salesAccountId?.let { outIds.add(it); linkedIds.add(it) }
            tc.purchaseAccountId?.let { inIds.add(it); linkedIds.add(it) }
        }

        // Strict tax subtree traversal strictly under parent 6000 / 6100 (NO code prefix guessing, NO amount heuristics!)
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
            if (!acc.isLeaf) continue
            val tag = acc.systemTag?.trim()?.uppercase()
            val isTaggedTax = tag == "TAX_OUTPUT" || tag == "TAX_INPUT" || tag == "TAX"
            val isStrictTaxAccount = isTaggedTax ||
                acc.id in taxTreeIds ||
                acc.systemKey == "TAX_OUTPUT" ||
                acc.systemKey == "TAX_INPUT"
            if (isStrictTaxAccount) {
                val isOut = when {
                    tag == "TAX_OUTPUT" || acc.systemKey == "TAX_OUTPUT" -> true
                    tag == "TAX_INPUT" || acc.systemKey == "TAX_INPUT" -> false
                    else -> acc.normalBalance == "CREDIT"
                }
                if (isOut) outIds.add(acc.id) else inIds.add(acc.id)
                if (acc.id !in linkedIds) {
                    extraIds.add(acc.id)
                }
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

    private enum class TaxJeClassificationKind {
        UNAPPROVED,
        BROKEN_REVERSAL,
        APPROVED_MANUAL,
        APPROVED_OPENING,
        SUBLEDGER_IN_SCOPE,
        ORPHAN_TAX_JE,
        IGNORED
    }

    private data class InScopeSubledgerDocSets(
        val sales: Set<Int>,
        val salesRet: Set<Int>,
        val purch: Set<Int>,
        val purchRet: Set<Int>,
        val exp: Set<Int>
    )

    private data class TaxJeClassification(
        val kind: TaxJeClassificationKind,
        val effectiveSource: String,
        val rootOrig: JournalEntryEntity? = null
    )

    private companion object {
        val APPROVED_TAX_JE_STATUSES = setOf("posted", "reversed")
        val OPENING_TAX_JE_SOURCES = setOf("OPENING", "OPENING_BALANCE", "OPENING_BALANCE_BATCH")
        val SUBLEDGER_TAX_JE_SOURCES = setOf(
            "INVOICE_SALES", "SALES_INVOICE", "SALES_RETURN",
            "INVOICE_PURCHASE", "PURCHASE_INVOICE", "PURCHASE_RETURN", "EXPENSE"
        )
        val BROKEN_REVERSAL_ISSUE_CODES = setOf(
            BranchIssueCode.DEPTH_EXCEEDED,
            BranchIssueCode.DIRECT_CYCLE,
            BranchIssueCode.INDIRECT_CYCLE,
            BranchIssueCode.DANGLING_TARGET,
            BranchIssueCode.DRAFT_IN_CHAIN
        )
    }

    private fun classifyTaxJournalEntry(
        je: JournalEntryEntity,
        jeRes: JeBranchResolution?,
        allJesById: Map<Int, JournalEntryEntity>,
        inScopeDocs: InScopeSubledgerDocSets? = null
    ): TaxJeClassification {
        if (je.status !in APPROVED_TAX_JE_STATUSES) {
            return TaxJeClassification(TaxJeClassificationKind.UNAPPROVED, je.sourceType)
        }
        val src = je.sourceType
        if (src == "REVERSAL") {
            if (jeRes?.issueCode in BROKEN_REVERSAL_ISSUE_CODES) {
                return TaxJeClassification(TaxJeClassificationKind.BROKEN_REVERSAL, "REVERSAL")
            }
            var rootOrig = je.reversalOfId?.let { allJesById[it] }
            val visited = hashSetOf(je.id)
            var hop = 0
            while (rootOrig != null && rootOrig.sourceType == "REVERSAL" && rootOrig.reversalOfId != null && hop < 5) {
                if (!visited.add(rootOrig.id)) break
                rootOrig = allJesById[rootOrig.reversalOfId]
                hop++
            }
            if (rootOrig != null && rootOrig.status !in APPROVED_TAX_JE_STATUSES) {
                return TaxJeClassification(TaxJeClassificationKind.UNAPPROVED, rootOrig.sourceType, rootOrig)
            }
            val rootSrc = rootOrig?.sourceType ?: ""
            return when {
                rootOrig == null || rootSrc == "MANUAL" ->
                    TaxJeClassification(TaxJeClassificationKind.APPROVED_MANUAL, "REVERSAL", rootOrig)
                rootSrc in OPENING_TAX_JE_SOURCES ->
                    TaxJeClassification(TaxJeClassificationKind.APPROVED_OPENING, rootSrc, rootOrig)
                rootSrc in SUBLEDGER_TAX_JE_SOURCES ->
                    TaxJeClassification(TaxJeClassificationKind.SUBLEDGER_IN_SCOPE, rootSrc, rootOrig)
                je.status == "posted" ->
                    TaxJeClassification(TaxJeClassificationKind.ORPHAN_TAX_JE, rootSrc.ifBlank { "REVERSAL" }, rootOrig)
                else ->
                    TaxJeClassification(TaxJeClassificationKind.IGNORED, rootSrc.ifBlank { "REVERSAL" }, rootOrig)
            }
        }
        if (src == "MANUAL") {
            return TaxJeClassification(TaxJeClassificationKind.APPROVED_MANUAL, "MANUAL")
        }
        if (src in OPENING_TAX_JE_SOURCES) {
            return TaxJeClassification(TaxJeClassificationKind.APPROVED_OPENING, src)
        }
        if (inScopeDocs == null) {
            val kind = if (src in SUBLEDGER_TAX_JE_SOURCES) {
                TaxJeClassificationKind.SUBLEDGER_IN_SCOPE
            } else {
                TaxJeClassificationKind.IGNORED
            }
            return TaxJeClassification(kind, src)
        }
        val inScope = when (src) {
            "INVOICE_SALES", "SALES_INVOICE" -> je.sourceId in inScopeDocs.sales
            "SALES_RETURN" -> je.sourceId in inScopeDocs.salesRet
            "INVOICE_PURCHASE", "PURCHASE_INVOICE" -> je.sourceId in inScopeDocs.purch
            "PURCHASE_RETURN" -> je.sourceId in inScopeDocs.purchRet
            "EXPENSE" -> je.sourceId in inScopeDocs.exp
            else -> false
        }
        return when {
            inScope -> TaxJeClassification(TaxJeClassificationKind.SUBLEDGER_IN_SCOPE, src)
            je.status == "posted" -> TaxJeClassification(TaxJeClassificationKind.ORPHAN_TAX_JE, src)
            else -> TaxJeClassification(TaxJeClassificationKind.IGNORED, src)
        }
    }

    private data class TaxReportInternalResult(
        val dto: TaxReportDto,
        val netOutputTaxExact: BigDecimal,
        val netRecoverableInputTaxExact: BigDecimal,
        val netTaxPayableExact: BigDecimal,
        val manualTaxAdjExact: BigDecimal,
        val netSubledgerTaxByAccount: Map<Int, BigDecimal>,
        val netAccountTaxByAccount: Map<Int, BigDecimal>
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

        val salesInvoices = dao.getSalesInvoices()
        val salesById = salesInvoices.associateBy { it.id }
        val purchaseInvoices = dao.getPurchaseInvoices()
        val purchById = purchaseInvoices.associateBy { it.id }
        val salesReturns = dao.getSalesReturns()
        val purchReturns = dao.getPurchaseReturns()
        val expenses = dao.getExpenses()
        val allNonDraftJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
        val allLines = dao.getAllJournalLines()
        val allLinesByJe = allLines.groupBy { it.journalEntryId }

        val discovered = discoverTaxAccounts(
            allAccounts = allAccounts,
            allTaxConfigs = allTaxConfigs
        )
        val defaultOutId = discovered.defaultOutId
        val defaultInId = discovered.defaultInId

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
            rate: BigDecimal,
            salesTaxableDelta: BigDecimal,
            outputTaxDelta: BigDecimal,
            purchTaxableDelta: BigDecimal,
            inputTaxDelta: BigDecimal,
            incDoc: Boolean
        ) {
            val rateKey = MoneyMath.round(rate, 4).stripTrailingZeros().toPlainString()
            val rKey = "$code|$rateKey|$type"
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
            if (filter.currencyId != null && inv.currencyId != filter.currencyId) continue

            val fx = inv.exchangeRate
            val taxableF = invoiceEffectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive)
            val taxableB = toBaseBdExact(taxableF, fx)
            val taxB = toBaseBdExact(inv.taxAmount, fx)
            val netB = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount else toBaseBdExact(inv.netAmount, fx)
            val custName = inv.customerId?.let { customers[it]?.name } ?: "عميل نقدي"
            val isZeroRate = inv.taxRate.compareTo(BigDecimal.ZERO) == 0
            val tCode = inv.taxCode.ifBlank { if (inv.isTaxExempt) "EXEMPT" else if (isZeroRate) "ZERO" else "VAT15" }
            val tType = inv.taxType.ifBlank { if (inv.isTaxExempt) "EXEMPT" else if (isZeroRate) "ZERO_RATED" else "VAT" }

            salesTaxableTot = salesTaxableTot.add(taxableB)
            taxCollectedGross = taxCollectedGross.add(taxB)

            val items = salesItemsByInv[inv.id].orEmpty()
            val headerOutAccId = resolveTaxAccountStrict(inv.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
            if (items.isNotEmpty() && items.any { it.taxableAmount > BigDecimal.ZERO || it.taxAmount > BigDecimal.ZERO || it.isTaxExempt }) {
                val seenKeys = hashSetOf<String>()
                var sumItemTax = BigDecimal.ZERO
                for (it in items) {
                    val itemForeignTaxable = if (it.taxableAmount > BigDecimal.ZERO || it.isTaxInclusive) {
                        it.taxableAmount
                    } else {
                        it.quantity.multiply(it.price).subtract(it.discount).max(BigDecimal.ZERO)
                    }
                    val lTaxable = toBaseBdExact(itemForeignTaxable, fx)
                    val lTax = toBaseBdExact(it.taxAmount, fx)
                    sumItemTax = sumItemTax.add(lTax)
                    val lCode = it.taxCode.ifBlank { tCode }
                    val lType = it.taxType.ifBlank { tType }
                    val lName = it.taxConfigId?.let { id -> taxConfigsById[id]?.name } ?: inv.taxName.ifBlank { lCode }
                    if (it.isTaxExempt || lType == "EXEMPT") exemptSalesTot = exemptSalesTot.add(lTaxable)
                    else if (lType == "ZERO_RATED" || it.taxRate.compareTo(BigDecimal.ZERO) == 0) zeroSalesTot = zeroSalesTot.add(lTaxable)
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
                else if (tType == "ZERO_RATED" || isZeroRate) zeroSalesTot = zeroSalesTot.add(taxableB)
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
                taxRate = inv.taxRate.toDouble(),
                isTaxInclusive = inv.isTaxInclusive,
                isTaxExempt = inv.isTaxExempt,
                taxableAmount = round2(taxableB),
                taxAmount = round2(taxB),
                netAmount = round2(netB),
                taxDirection = if (inv.isTaxExempt) "EXEMPT" else if (isExactZeroBd(taxB)) "ZERO" else "OUTPUT",
                taxableAmountDecimal = fmtDec(taxableB),
                taxAmountDecimal = fmtDec(taxB),
                netAmountDecimal = fmtDec(netB),
                taxRateDecimal = fmtRate(inv.taxRate)
            )
        }

        // 2. Sales Returns (Posted - reduces output tax)
        for (ret in salesReturns) {
            if (ret.status != "posted") continue
            if (filter.fromDate != null && ret.date < filter.fromDate) continue
            if (filter.toDate != null && ret.date > filter.toDate) continue
            val fallbackSaleBranch = salesById[ret.saleId]?.let { s -> bCtx.resolveDocBranch(s.branchId, s.warehouseId) }
            val retBranch = bCtx.resolveDocBranch(ret.branchId, ret.warehouseId) ?: fallbackSaleBranch
            if (!bCtx.matchesBranch(retBranch, ret.warehouseId)) continue
            if (filter.customerId != null && ret.customerId != filter.customerId) continue
            if (filter.currencyId != null && ret.currencyId != filter.currencyId) continue

            val fx = ret.exchangeRate
            val taxableB = toBaseBdExact(if (ret.taxableAmount > BigDecimal.ZERO || ret.isTaxInclusive) ret.taxableAmount else ret.totalAmount, fx)
            val taxB = toBaseBdExact(ret.taxAmount, fx)
            val netB = if (ret.baseNetAmount > BigDecimal.ZERO) ret.baseNetAmount else toBaseBdExact(ret.netAmount, fx)
            val custName = customers[ret.customerId]?.name ?: ""
            val tCode = ret.taxCode.ifBlank { "VAT15" }
            val tType = ret.taxType.ifBlank { "VAT" }

            salesRetTaxableTot = salesRetTaxableTot.add(taxableB)
            salesRetTaxReduction = salesRetTaxReduction.add(taxB)

            val items = salesRetItemsById[ret.id].orEmpty()
            val headerOutAccId = resolveTaxAccountStrict(ret.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
            if (items.isNotEmpty() && items.any { it.taxableAmount > BigDecimal.ZERO || it.taxAmount > BigDecimal.ZERO }) {
                val seen = hashSetOf<String>()
                var sumItemTax = BigDecimal.ZERO
                for (it in items) {
                    val lTaxable = toBaseBdExact(if (it.taxableAmount > BigDecimal.ZERO || it.isTaxInclusive) it.taxableAmount else it.total, fx)
                    val lTax = toBaseBdExact(it.taxAmount, fx)
                    sumItemTax = sumItemTax.add(lTax)
                    val lCode = it.taxCode.ifBlank { tCode }
                    val lType = it.taxType.ifBlank { tType }
                    val lName = it.taxConfigId?.let { id -> taxConfigsById[id]?.name } ?: ret.taxName.ifBlank { lCode }
                    if (it.isTaxExempt || lType == "EXEMPT") exemptSalesTot = exemptSalesTot.subtract(lTaxable)
                    else if (lType == "ZERO_RATED" || it.taxRate.compareTo(BigDecimal.ZERO) == 0) zeroSalesTot = zeroSalesTot.subtract(lTaxable)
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
                taxRate = ret.taxRate.toDouble(),
                isTaxInclusive = ret.isTaxInclusive,
                isTaxExempt = ret.isTaxExempt,
                taxableAmount = round2(negTaxable),
                taxAmount = round2(negTax),
                netAmount = round2(negNet),
                taxDirection = "OUTPUT",
                taxableAmountDecimal = fmtDec(negTaxable),
                taxAmountDecimal = fmtDec(negTax),
                netAmountDecimal = fmtDec(negNet),
                taxRateDecimal = fmtRate(ret.taxRate)
            )
        }

        // 3. Purchase Invoices (Posted)
        for (inv in purchById.values) {
            if (inv.status != "posted") continue
            if (filter.fromDate != null && inv.date < filter.fromDate) continue
            if (filter.toDate != null && inv.date > filter.toDate) continue
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) continue
            if (filter.supplierId != null && inv.supplierId != filter.supplierId) continue
            if (filter.currencyId != null && inv.currencyId != filter.currencyId) continue

            val fx = inv.exchangeRate
            val taxableF = invoiceEffectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive)
            val taxableB = toBaseBdExact(taxableF, fx)
            val taxB = toBaseBdExact(inv.taxAmount, fx)
            val netB = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount else toBaseBdExact(inv.netAmount, fx)
            val supName = suppliers[inv.supplierId]?.name ?: ""
            val isZeroRate = inv.taxRate.compareTo(BigDecimal.ZERO) == 0
            val tCode = inv.taxCode.ifBlank { "VAT15" }
            val tType = inv.taxType.ifBlank { "VAT" }

            purchTaxableTot = purchTaxableTot.add(taxableB)
            purchInputTaxGross = purchInputTaxGross.add(taxB)

            val items = purchItemsByInv[inv.id].orEmpty()
            val headerInAccId = resolveTaxAccountStrict(inv.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            if (items.isNotEmpty() && items.any { it.taxableAmount > BigDecimal.ZERO || it.taxAmount > BigDecimal.ZERO || it.isTaxExempt }) {
                val seen = hashSetOf<String>()
                var sumItemTax = BigDecimal.ZERO
                for (it in items) {
                    val itemForeignTaxable = if (it.taxableAmount > BigDecimal.ZERO || it.isTaxInclusive) {
                        it.taxableAmount
                    } else {
                        it.quantity.multiply(it.price).subtract(it.discount).max(BigDecimal.ZERO)
                    }
                    val lTaxable = toBaseBdExact(itemForeignTaxable, fx)
                    val lTax = toBaseBdExact(it.taxAmount, fx)
                    sumItemTax = sumItemTax.add(lTax)
                    val lCode = it.taxCode.ifBlank { tCode }
                    val lType = it.taxType.ifBlank { tType }
                    val lName = it.taxConfigId?.let { id -> taxConfigsById[id]?.name } ?: inv.taxName.ifBlank { lCode }
                    if (it.isTaxExempt || lType == "EXEMPT") exemptPurchTot = exemptPurchTot.add(lTaxable)
                    else if (lType == "ZERO_RATED" || it.taxRate.compareTo(BigDecimal.ZERO) == 0) zeroPurchTot = zeroPurchTot.add(lTaxable)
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
                else if (tType == "ZERO_RATED" || isZeroRate) zeroPurchTot = zeroPurchTot.add(taxableB)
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
                taxRate = inv.taxRate.toDouble(),
                isTaxInclusive = inv.isTaxInclusive,
                isTaxExempt = inv.isTaxExempt,
                taxableAmount = round2(taxableB),
                taxAmount = round2(taxB),
                netAmount = round2(netB),
                taxDirection = if (inv.isTaxExempt) "EXEMPT" else if (isExactZeroBd(taxB)) "ZERO" else "INPUT",
                taxableAmountDecimal = fmtDec(taxableB),
                taxAmountDecimal = fmtDec(taxB),
                netAmountDecimal = fmtDec(netB),
                taxRateDecimal = fmtRate(inv.taxRate)
            )
        }

        // 4. Purchase Returns (Posted - reduces input tax)
        for (ret in purchReturns) {
            if (ret.status != "posted") continue
            if (filter.fromDate != null && ret.date < filter.fromDate) continue
            if (filter.toDate != null && ret.date > filter.toDate) continue
            val fallbackPurchBranch = purchById[ret.purchaseId]?.let { p -> bCtx.resolveDocBranch(p.branchId, p.warehouseId) }
            val retBranch = bCtx.resolveDocBranch(ret.branchId, ret.warehouseId) ?: fallbackPurchBranch
            if (!bCtx.matchesBranch(retBranch, ret.warehouseId)) continue
            if (filter.supplierId != null && ret.supplierId != filter.supplierId) continue
            if (filter.currencyId != null && ret.currencyId != filter.currencyId) continue

            val fx = ret.exchangeRate
            val taxableB = toBaseBdExact(if (ret.taxableAmount > BigDecimal.ZERO || ret.isTaxInclusive) ret.taxableAmount else ret.totalAmount, fx)
            val taxB = toBaseBdExact(ret.taxAmount, fx)
            val netB = if (ret.baseNetAmount > BigDecimal.ZERO) ret.baseNetAmount else toBaseBdExact(ret.netAmount, fx)
            val supName = suppliers[ret.supplierId]?.name ?: ""
            val tCode = ret.taxCode.ifBlank { "VAT15" }
            val tType = ret.taxType.ifBlank { "VAT" }

            purchRetTaxableTot = purchRetTaxableTot.add(taxableB)
            purchRetTaxReduction = purchRetTaxReduction.add(taxB)

            val items = purchRetItemsById[ret.id].orEmpty()
            val headerInAccId = resolveTaxAccountStrict(ret.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            if (items.isNotEmpty() && items.any { it.taxableAmount > BigDecimal.ZERO || it.taxAmount > BigDecimal.ZERO }) {
                val seen = hashSetOf<String>()
                var sumItemTax = BigDecimal.ZERO
                for (it in items) {
                    val lTaxable = toBaseBdExact(if (it.taxableAmount > BigDecimal.ZERO || it.isTaxInclusive) it.taxableAmount else it.total, fx)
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
                taxRate = ret.taxRate.toDouble(),
                isTaxInclusive = ret.isTaxInclusive,
                isTaxExempt = ret.isTaxExempt,
                taxableAmount = round2(negTaxable),
                taxAmount = round2(negTax),
                netAmount = round2(negNet),
                taxDirection = "INPUT",
                taxableAmountDecimal = fmtDec(negTaxable),
                taxAmountDecimal = fmtDec(negTax),
                netAmountDecimal = fmtDec(negNet),
                taxRateDecimal = fmtRate(ret.taxRate)
            )
        }

        // 5. Expenses (Posted - recoverable input tax)
        for (exp in expenses) {
            if (exp.status != "posted") continue
            if (filter.fromDate != null && exp.date < filter.fromDate) continue
            if (filter.toDate != null && exp.date > filter.toDate) continue
            if (filter.branchId != null && exp.branchId != filter.branchId) continue
            if (filter.customerId != null || filter.supplierId != null) continue
            if (filter.currencyId != null && exp.currencyId != filter.currencyId) continue

            val fx = exp.exchangeRate
            val taxableB = toBaseBdExact(if (exp.taxableAmount > BigDecimal.ZERO || exp.isTaxInclusive) exp.taxableAmount else exp.amount, fx)
            val taxB = toBaseBdExact(exp.taxAmount, fx)
            val netB = if (exp.baseNetAmount > BigDecimal.ZERO) exp.baseNetAmount else toBaseBdExact(exp.netAmount, fx)
            val tCode = exp.taxCode.ifBlank { if (!isExactZeroBd(taxB)) "VAT15" else "ZERO" }
            val tType = exp.taxType.ifBlank { if (!isExactZeroBd(taxB)) "VAT" else "ZERO_RATED" }

            expenseTaxableTot = expenseTaxableTot.add(taxableB)
            expenseInputTax = expenseInputTax.add(taxB)
            if (exp.isTaxExempt || tType == "EXEMPT") exemptPurchTot = exemptPurchTot.add(taxableB)
            else if (tType == "ZERO_RATED" || exp.taxRate.compareTo(BigDecimal.ZERO) == 0) zeroPurchTot = zeroPurchTot.add(taxableB)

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
                taxRate = exp.taxRate.toDouble(),
                isTaxInclusive = exp.isTaxInclusive,
                isTaxExempt = exp.isTaxExempt,
                taxableAmount = round2(taxableB),
                taxAmount = round2(taxB),
                netAmount = round2(netB),
                taxDirection = if (exp.isTaxExempt) "EXEMPT" else if (isExactZeroBd(taxB)) "ZERO" else "INPUT",
                taxableAmountDecimal = fmtDec(taxableB),
                taxAmountDecimal = fmtDec(taxB),
                netAmountDecimal = fmtDec(netB),
                taxRateDecimal = fmtRate(exp.taxRate)
            )
        }

        // Manual tax adjustments from GL (line-level BranchResolver + unified JE classifier)
        val outAccIds = discovered.outTaxAccountIds
        val inAccIds = discovered.inTaxAccountIds
        val allJesById = allNonDraftJes.associateBy { it.id }
        val jeBranchResAll = bCtx.resolver.resolveJournalEntries(allNonDraftJes)
        val periodJes = allNonDraftJes.filter {
            (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate)
        }
        val manualJesById = periodJes
            .filter { je ->
                classifyTaxJournalEntry(je, jeBranchResAll[je.id], allJesById).kind ==
                    TaxJeClassificationKind.APPROVED_MANUAL
            }
            .associateBy { it.id }

        var manualTaxAdj = BigDecimal.ZERO
        for (jl in allLines) {
            val je = manualJesById[jl.journalEntryId] ?: continue
            if (filter.currencyId != null && jl.currencyId != filter.currencyId) continue
            if (filter.branchId != null && bCtx.resolver.resolveJournalLine(jl, je).effectiveBranchId != filter.branchId) {
                continue
            }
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
        val netAccountTaxByAcc = HashMap<Int, BigDecimal>()
        for ((accId, accVal) in byAccountMap) {
            val netSub = accVal.grossTax.subtract(accVal.returnReduction)
            netSubledgerByAcc[accId] = netSub
            netAccountTaxByAcc[accId] = netSub.add(accVal.manualAdj)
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
                    taxRate = it.taxRate.toDouble(),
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
                    netTaxAmountDecimal = fmtDec(netT),
                    taxRateDecimal = fmtRate(it.taxRate)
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
            netSubledgerTaxByAccount = netSubledgerByAcc,
            netAccountTaxByAccount = netAccountTaxByAcc
        )
    }

    suspend fun getTaxReconciliationReport(rawFilter: ReportFilterRequest): TaxReconciliationReportDto {
        val filter = normalizeFilter(rawFilter).copy(
            customerId = null,
            supplierId = null,
            accountId = null,
            productId = null,
            paymentMethod = null,
            status = null,
            taxConfigId = null,
            search = null
        )
        val bCtx = buildBranchContext(filter.branchId, filter.warehouseId)
        val taxInternal = computeTaxReportInternal(filter.copy(page = 1, pageSize = 500), bCtx)
        val taxReport = taxInternal.dto

        val allAccounts = dao.getAccounts()
        val accountsById = allAccounts.associateBy { it.id }
        val taxConfigs = dao.getTaxConfigs()
        val taxConfigsById = taxConfigs.associateBy { it.id }

        val salesInvoices = dao.getSalesInvoices()
        val salesById = salesInvoices.associateBy { it.id }
        val purchaseInvoices = dao.getPurchaseInvoices()
        val purchById = purchaseInvoices.associateBy { it.id }
        val salesReturns = dao.getSalesReturns()
        val purchReturns = dao.getPurchaseReturns()
        val expenses = dao.getExpenses()
        val salesItemsByInv = dao.getAllSalesInvoiceItems().groupBy { it.invoiceId }
        val salesRetItemsById = dao.getAllSalesReturnItems().groupBy { it.salesReturnId }
        val purchItemsByInv = dao.getAllPurchaseInvoiceItems().groupBy { it.invoiceId }
        val purchRetItemsById = dao.getAllPurchaseReturnItems().groupBy { it.purchaseReturnId }

        val financialPeriods = dao.getFinancialPeriods()
        val allNonDraftJes = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
        val allJesById = allNonDraftJes.associateBy { it.id }
        val allLines = dao.getAllJournalLines()
        val allJeLines = allLines.groupBy { it.journalEntryId }

        val discovered = discoverTaxAccounts(
            allAccounts = allAccounts,
            allTaxConfigs = taxConfigs
        )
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

        // Pre-filter period branch diagnostics (non-silent under branch filter)
        val jeBranchResAll = bCtx.resolver.resolveJournalEntries(allNonDraftJes)
        val jeBySource = allNonDraftJes.groupBy { it.sourceType to it.sourceId }
        val brokenIssueCodes = BROKEN_REVERSAL_ISSUE_CODES

        var unresolvableBranchCount = 0
        var unresolvableTaxTotal = BigDecimal.ZERO
        var branchConflictCount = 0
        var branchConflictTaxTotal = BigDecimal.ZERO
        var brokenReversalCount = 0
        var brokenReversalTaxTotal = BigDecimal.ZERO

        val brokenByCodeCount = linkedMapOf<String, Int>()
        val brokenByCodeTotal = linkedMapOf<String, BigDecimal>()
        val countedBrokenJeIds = hashSetOf<Int>()
        val countedConflictJeIds = hashSetOf<Int>()
        val countedUnresolvableJeIds = hashSetOf<Int>()
        val flaggedUnresolvableDocKeys = hashSetOf<Pair<String, Int>>()
        val flaggedConflictDocKeys = hashSetOf<Pair<String, Int>>()
        val docsWithUnresolvableTaxJe = hashSetOf<Pair<String, Int>>()
        val docsWithConflictTaxJe = hashSetOf<Pair<String, Int>>()

        fun canonicalSourceKey(sourceType: String, sourceId: Int): Pair<String, Int> = when (sourceType) {
            "INVOICE_SALES" -> "SALES_INVOICE" to sourceId
            "INVOICE_PURCHASE" -> "PURCHASE_INVOICE" to sourceId
            else -> sourceType to sourceId
        }

        fun chainTouchesTax(je: JournalEntryEntity): Boolean {
            var cur: JournalEntryEntity? = je
            val visited = hashSetOf<Int>()
            var hop = 0
            while (cur != null && hop < 8 && visited.add(cur.id)) {
                if (allJeLines[cur.id].orEmpty().any { it.accountId in allTaxAccountSet }) return true
                cur = cur.reversalOfId?.let { allJesById[it] }
                hop++
            }
            return false
        }

        val allPeriodNonDraftJes = allNonDraftJes.filter {
            (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate)
        }

        for (je in allPeriodNonDraftJes) {
            val lines = allJeLines[je.id].orEmpty()
            val taxTouchLines = lines.filter {
                it.accountId in allTaxAccountSet &&
                    (filter.currencyId == null || it.currencyId == filter.currencyId)
            }
            val jeRes = jeBranchResAll[je.id]
            val isBrokenTaxReversal = jeRes?.issueCode in brokenIssueCodes &&
                (taxTouchLines.isNotEmpty() || (filter.currencyId == null && chainTouchesTax(je)))
            if (taxTouchLines.isEmpty() && !isBrokenTaxReversal) continue

            val lineResPairs = taxTouchLines.map { l -> l to bCtx.resolver.resolveJournalLine(l, je) }
            val jeTaxGrossMove = taxTouchLines.fold(BigDecimal.ZERO) { a, l ->
                a.add(MoneyMath.bdExact(l.debit)).add(MoneyMath.bdExact(l.credit))
            }

            // 1. Broken reversal chain
            if (jeRes?.issueCode in brokenIssueCodes) {
                val code = jeRes!!.issueCode!!
                if (countedBrokenJeIds.add(je.id)) {
                    brokenReversalCount++
                    brokenReversalTaxTotal = brokenReversalTaxTotal.add(jeTaxGrossMove)
                    brokenByCodeCount[code] = (brokenByCodeCount[code] ?: 0) + 1
                    brokenByCodeTotal[code] = (brokenByCodeTotal[code] ?: BigDecimal.ZERO).add(jeTaxGrossMove)
                    if (filter.branchId == null) {
                        discrepancies += TaxReconciliationDiscrepancyDto(
                            severity = "ERROR",
                            sourceType = code,
                            sourceId = je.id,
                            documentNo = je.entryNo,
                            date = je.date,
                            description = "سلسلة عكس معطوبة ($code) في القيد الضريبي #${je.entryNo}",
                            expectedAmount = 0.0,
                            recordedAmount = round2(jeTaxGrossMove),
                            difference = round2(jeTaxGrossMove),
                            expectedAmountDecimal = "0.00",
                            recordedAmountDecimal = fmtDec(jeTaxGrossMove),
                            differenceDecimal = fmtDec(jeTaxGrossMove)
                        )
                    }
                }
                continue
            }

            // 2. Header / Doc / Line Branch Conflict
            val hasLineConflict = lineResPairs.any { it.second.hasAnyConflict }
            val hasJeConflict = jeRes?.hasBranchConflict == true || jeRes?.issueCode == BranchIssueCode.BRANCH_CONFLICT
            if (hasJeConflict || hasLineConflict) {
                val involvedBranches = buildSet {
                    je.branchId?.let(::add)
                    jeRes?.headerBranchId?.let(::add)
                    jeRes?.docBranchId?.let(::add)
                    for ((l, _) in lineResPairs) l.branchId?.let(::add)
                }
                val appliesToFilter = filter.branchId == null ||
                    involvedBranches.isEmpty() ||
                    filter.branchId in involvedBranches
                if (appliesToFilter && countedConflictJeIds.add(je.id)) {
                    val conflictMove = if (hasJeConflict) {
                        jeTaxGrossMove
                    } else {
                        lineResPairs.filter { it.second.hasAnyConflict }.fold(BigDecimal.ZERO) { a, (l, _) ->
                            a.add(MoneyMath.bdExact(l.debit)).add(MoneyMath.bdExact(l.credit))
                        }
                    }
                    branchConflictCount++
                    branchConflictTaxTotal = branchConflictTaxTotal.add(conflictMove)
                    if (je.sourceType in setOf("INVOICE_SALES", "SALES_INVOICE", "SALES_RETURN", "INVOICE_PURCHASE", "PURCHASE_INVOICE", "PURCHASE_RETURN", "EXPENSE")) {
                        docsWithConflictTaxJe.add(canonicalSourceKey(je.sourceType, je.sourceId))
                    }
                    // Line-level / non-subledger conflicts emit BRANCH_CONFLICT unfiltered; subledger header conflicts emit via checkDocBranchAndDate when unfiltered
                    if (filter.branchId == null && (hasLineConflict || je.sourceType !in setOf("INVOICE_SALES", "SALES_INVOICE", "SALES_RETURN", "INVOICE_PURCHASE", "PURCHASE_INVOICE", "PURCHASE_RETURN", "EXPENSE"))) {
                        discrepancies += TaxReconciliationDiscrepancyDto(
                            severity = "ERROR",
                            sourceType = BranchIssueCode.BRANCH_CONFLICT,
                            sourceId = je.id,
                            documentNo = je.entryNo,
                            date = je.date,
                            description = "تعارض فرع في القيد الضريبي #${je.entryNo}",
                            expectedAmount = 0.0,
                            recordedAmount = round2(conflictMove),
                            difference = round2(conflictMove),
                            expectedAmountDecimal = "0.00",
                            recordedAmountDecimal = fmtDec(conflictMove),
                            differenceDecimal = fmtDec(conflictMove)
                        )
                    }
                }
                continue
            }

            // 3. Unresolvable branch on tax lines / entry
            val unresLines = lineResPairs.filter { it.second.isUnresolvable }
            if (unresLines.isNotEmpty() || jeRes == null || (lineResPairs.isEmpty() && jeRes.isUnresolvable)) {
                val unresMove = if (unresLines.isNotEmpty()) {
                    unresLines.fold(BigDecimal.ZERO) { a, (l, _) ->
                        a.add(MoneyMath.bdExact(l.debit)).add(MoneyMath.bdExact(l.credit))
                    }
                } else {
                    jeTaxGrossMove
                }
                if (countedUnresolvableJeIds.add(je.id)) {
                    unresolvableBranchCount++
                    unresolvableTaxTotal = unresolvableTaxTotal.add(unresMove)
                    if (je.sourceType in setOf("INVOICE_SALES", "SALES_INVOICE", "SALES_RETURN", "INVOICE_PURCHASE", "PURCHASE_INVOICE", "PURCHASE_RETURN", "EXPENSE")) {
                        docsWithUnresolvableTaxJe.add(canonicalSourceKey(je.sourceType, je.sourceId))
                    }
                    if (filter.branchId == null) {
                        discrepancies += TaxReconciliationDiscrepancyDto(
                            severity = "WARNING",
                            sourceType = BranchIssueCode.UNRESOLVABLE_BRANCH,
                            sourceId = je.id,
                            documentNo = je.entryNo,
                            date = je.date,
                            description = "قيد ضريبي #${je.entryNo} بدون فرع محدد (غير قابل للتحديد)",
                            expectedAmount = 0.0,
                            recordedAmount = round2(unresMove),
                            difference = round2(unresMove),
                            expectedAmountDecimal = "0.00",
                            recordedAmountDecimal = fmtDec(unresMove),
                            differenceDecimal = fmtDec(unresMove)
                        )
                    }
                }
            }
        }

        // 1. Source document snapshot per tax account (exact BigDecimal)
        val snapshotNetByAcc = HashMap<Int, BigDecimal>()
        fun addSnap(accId: Int?, signedTax: BigDecimal) {
            if (accId == null || isExactZeroBd(signedTax)) return
            snapshotNetByAcc[accId] = (snapshotNetByAcc[accId] ?: BigDecimal.ZERO).add(signedTax)
        }

        fun checkDocBranchAndDate(
            sourceType: String,
            sourceId: Int,
            docNo: Int,
            docDate: String,
            docBranchId: Int?,
            docBaseTax: BigDecimal,
            jes: List<JournalEntryEntity>
        ) {
            if (docBranchId == null) {
                val docKey = sourceType to sourceId
                val isFirstDocFlag = flaggedUnresolvableDocKeys.add(docKey)
                if (docKey !in docsWithUnresolvableTaxJe && isFirstDocFlag) {
                    unresolvableBranchCount++
                    unresolvableTaxTotal = unresolvableTaxTotal.add(docBaseTax.abs())
                }
                if (filter.branchId == null && (isFirstDocFlag || discrepancies.none { it.sourceType == BranchIssueCode.UNRESOLVABLE_BRANCH && it.sourceId == sourceId && it.documentNo == docNo })) {
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "WARNING",
                        sourceType = BranchIssueCode.UNRESOLVABLE_BRANCH,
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
                    if (countedUnresolvableJeIds.add(je.id)) {
                        unresolvableBranchCount++
                        unresolvableTaxTotal = unresolvableTaxTotal.add(docBaseTax.abs())
                    }
                    if (filter.branchId == null) {
                        discrepancies += TaxReconciliationDiscrepancyDto(
                            severity = "WARNING",
                            sourceType = BranchIssueCode.UNRESOLVABLE_BRANCH,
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
                    val docKey = sourceType to sourceId
                    if (docKey !in docsWithConflictTaxJe && countedConflictJeIds.add(je.id) && flaggedConflictDocKeys.add(docKey)) {
                        branchConflictCount++
                        branchConflictTaxTotal = branchConflictTaxTotal.add(docBaseTax.abs())
                    }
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
            if (filter.currencyId != null && inv.currencyId != filter.currencyId) continue
            val docBranch = bCtx.resolveDocBranch(inv.branchId, inv.warehouseId)
            val fx = inv.exchangeRate
            val baseTax = toBaseBdExact(inv.taxAmount, fx)
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) {
                if (docBranch == null && ("SALES_INVOICE" to inv.id) !in docsWithUnresolvableTaxJe && flaggedUnresolvableDocKeys.add("SALES_INVOICE" to inv.id)) {
                    unresolvableBranchCount++
                    unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs())
                }
                continue
            }
            postedSalesIdsInScope.add(inv.id)

            val headerAccId = resolveTaxAccountStrict(inv.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
            val items = salesItemsByInv[inv.id].orEmpty()
            if (items.any { it.taxAmount > BigDecimal.ZERO }) {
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
            checkDocBranchAndDate("SALES_INVOICE", inv.id, inv.no, inv.date, docBranch, baseTax, jes)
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
        for (ret in salesReturns) {
            if (ret.status != "posted") continue
            if (filter.fromDate != null && ret.date < filter.fromDate) continue
            if (filter.toDate != null && ret.date > filter.toDate) continue
            if (filter.currencyId != null && ret.currencyId != filter.currencyId) continue
            val fallbackSaleBranch = salesById[ret.saleId]?.let { s -> bCtx.resolveDocBranch(s.branchId, s.warehouseId) }
            val docBranch = bCtx.resolveDocBranch(ret.branchId, ret.warehouseId) ?: fallbackSaleBranch
            val fx = ret.exchangeRate
            val baseTax = toBaseBdExact(ret.taxAmount, fx)
            if (!bCtx.matchesBranch(docBranch, ret.warehouseId)) {
                if (docBranch == null && ("SALES_RETURN" to ret.id) !in docsWithUnresolvableTaxJe && flaggedUnresolvableDocKeys.add("SALES_RETURN" to ret.id)) {
                    unresolvableBranchCount++
                    unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs())
                }
                continue
            }
            postedSalesRetIdsInScope.add(ret.id)

            val headerAccId = resolveTaxAccountStrict(ret.taxConfigId, true, taxConfigsById, accountsById, defaultOutId, defaultInId)
            val items = salesRetItemsById[ret.id].orEmpty()
            if (items.any { it.taxAmount > BigDecimal.ZERO }) {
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
            checkDocBranchAndDate("SALES_RETURN", ret.id, ret.invoiceNo, ret.date, docBranch, baseTax, jes)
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
            if (filter.currencyId != null && inv.currencyId != filter.currencyId) continue
            val docBranch = bCtx.resolveDocBranch(inv.branchId, inv.warehouseId)
            val fx = inv.exchangeRate
            val baseTax = toBaseBdExact(inv.taxAmount, fx)
            if (!bCtx.matchesBranch(inv.branchId, inv.warehouseId)) {
                if (docBranch == null && ("PURCHASE_INVOICE" to inv.id) !in docsWithUnresolvableTaxJe && flaggedUnresolvableDocKeys.add("PURCHASE_INVOICE" to inv.id)) {
                    unresolvableBranchCount++
                    unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs())
                }
                continue
            }
            postedPurchIdsInScope.add(inv.id)

            val headerAccId = resolveTaxAccountStrict(inv.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            val items = purchItemsByInv[inv.id].orEmpty()
            if (items.any { it.taxAmount > BigDecimal.ZERO }) {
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
            checkDocBranchAndDate("PURCHASE_INVOICE", inv.id, inv.invoiceNo, inv.date, docBranch, baseTax, jes)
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
        for (ret in purchReturns) {
            if (ret.status != "posted") continue
            if (filter.fromDate != null && ret.date < filter.fromDate) continue
            if (filter.toDate != null && ret.date > filter.toDate) continue
            if (filter.currencyId != null && ret.currencyId != filter.currencyId) continue
            val fallbackPurchBranch = purchById[ret.purchaseId]?.let { p -> bCtx.resolveDocBranch(p.branchId, p.warehouseId) }
            val docBranch = bCtx.resolveDocBranch(ret.branchId, ret.warehouseId) ?: fallbackPurchBranch
            val fx = ret.exchangeRate
            val baseTax = toBaseBdExact(ret.taxAmount, fx)
            if (!bCtx.matchesBranch(docBranch, ret.warehouseId)) {
                if (docBranch == null && ("PURCHASE_RETURN" to ret.id) !in docsWithUnresolvableTaxJe && flaggedUnresolvableDocKeys.add("PURCHASE_RETURN" to ret.id)) {
                    unresolvableBranchCount++
                    unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs())
                }
                continue
            }
            postedPurchRetIdsInScope.add(ret.id)

            val headerAccId = resolveTaxAccountStrict(ret.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            val items = purchRetItemsById[ret.id].orEmpty()
            if (items.any { it.taxAmount > BigDecimal.ZERO }) {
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
            checkDocBranchAndDate("PURCHASE_RETURN", ret.id, ret.invoiceNo, ret.date, docBranch, baseTax, jes)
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
        for (exp in expenses) {
            if (exp.status != "posted") continue
            if (filter.fromDate != null && exp.date < filter.fromDate) continue
            if (filter.toDate != null && exp.date > filter.toDate) continue
            if (filter.currencyId != null && exp.currencyId != filter.currencyId) continue
            val docBranch = exp.branchId
            val baseTax = toBaseBdExact(exp.taxAmount, exp.exchangeRate)
            if (filter.branchId != null && exp.branchId != filter.branchId) {
                if (docBranch == null && ("EXPENSE" to exp.id) !in docsWithUnresolvableTaxJe && flaggedUnresolvableDocKeys.add("EXPENSE" to exp.id)) {
                    unresolvableBranchCount++
                    unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs())
                }
                continue
            }
            postedExpIdsInScope.add(exp.id)

            val accId = resolveTaxAccountStrict(exp.taxConfigId, false, taxConfigsById, accountsById, defaultOutId, defaultInId)
            addSnap(accId, baseTax)

            val jes = buildList {
                exp.journalEntryId?.let { jid -> allJesById[jid]?.let { add(it) } }
                jeBySource["EXPENSE" to exp.id].orEmpty().forEach { if (none { ex -> ex.id == it.id }) add(it) }
            }.filter { it.status == "posted" }
            checkDocBranchAndDate("EXPENSE", exp.id, exp.no, exp.date, docBranch, baseTax, jes)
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

        // Emit safe aggregate ERROR diagnostics under filtered mode (never leaking doc numbers or cross-branch amounts!)
        if (filter.branchId != null) {
            if (unresolvableBranchCount > 0) {
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = BranchIssueCode.UNRESOLVABLE_BRANCH,
                    sourceId = 0,
                    documentNo = null,
                    date = "",
                    description = "توجد سجلات ضريبية غير محددة الفرع ($unresolvableBranchCount) قد تؤثر على دقة فلتر الفرع",
                    expectedAmount = 0.0,
                    recordedAmount = round2(unresolvableTaxTotal),
                    difference = round2(unresolvableTaxTotal),
                    expectedAmountDecimal = "0.00",
                    recordedAmountDecimal = fmtDec(unresolvableTaxTotal),
                    differenceDecimal = fmtDec(unresolvableTaxTotal)
                )
            }
            if (branchConflictCount > 0 && discrepancies.none { it.severity == "ERROR" && it.sourceType == BranchIssueCode.BRANCH_CONFLICT }) {
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = BranchIssueCode.BRANCH_CONFLICT,
                    sourceId = 0,
                    documentNo = null,
                    date = "",
                    description = "يوجد تعارض فرع في سجلات ضريبية ($branchConflictCount) خلال الفترة",
                    expectedAmount = 0.0,
                    recordedAmount = round2(branchConflictTaxTotal),
                    difference = round2(branchConflictTaxTotal),
                    expectedAmountDecimal = "0.00",
                    recordedAmountDecimal = fmtDec(branchConflictTaxTotal),
                    differenceDecimal = fmtDec(branchConflictTaxTotal)
                )
            }
            for ((code, cnt) in brokenByCodeCount) {
                val tot = brokenByCodeTotal[code] ?: BigDecimal.ZERO
                discrepancies += TaxReconciliationDiscrepancyDto(
                    severity = "ERROR",
                    sourceType = code,
                    sourceId = 0,
                    documentNo = null,
                    date = "",
                    description = "توجد سلاسل قيود عكسية معطوبة ($code: $cnt) خلال الفترة",
                    expectedAmount = 0.0,
                    recordedAmount = round2(tot),
                    difference = round2(tot),
                    expectedAmountDecimal = "0.00",
                    recordedAmountDecimal = fmtDec(tot),
                    differenceDecimal = fmtDec(tot)
                )
            }
        }

        // 2. Period Tax Journal Lines & Orphan/Manual/Opening/Reversal/Branch Inspection (line-level BranchResolver!)
        val periodJesById = allPeriodNonDraftJes.associateBy { it.id }

        fun resolveJePeriodKey(entry: JournalEntryEntity): String {
            entry.financialPeriodId?.let { return "PID:$it" }
            val matched = financialPeriods.firstOrNull { fp ->
                fp.startDate.isNotBlank() && fp.endDate.isNotBlank() &&
                    entry.date >= fp.startDate && entry.date <= fp.endDate
            }
            if (matched != null) return "PID:${matched.id}"
            return "YM:${entry.date.take(7)}"
        }
        val inScopeDocs = InScopeSubledgerDocSets(
            sales = postedSalesIdsInScope,
            salesRet = postedSalesRetIdsInScope,
            purch = postedPurchIdsInScope,
            purchRet = postedPurchRetIdsInScope,
            exp = postedExpIdsInScope
        )
        val manualAdjByAcc = HashMap<Int, BigDecimal>()

        for (je in allPeriodNonDraftJes) {
            val jeTaxLines = allJeLines[je.id].orEmpty().filter { l ->
                l.accountId in allTaxAccountSet &&
                    (filter.currencyId == null || l.currencyId == filter.currencyId) &&
                    (filter.branchId == null || bCtx.resolver.resolveJournalLine(l, je).effectiveBranchId == filter.branchId)
            }
            if (jeTaxLines.isEmpty()) continue

            val jeRes = jeBranchResAll[je.id] ?: bCtx.resolver.resolveJournalEntry(je)
            val classification = classifyTaxJournalEntry(je, jeRes, allJesById, inScopeDocs)
            if (classification.kind == TaxJeClassificationKind.UNAPPROVED ||
                classification.kind == TaxJeClassificationKind.BROKEN_REVERSAL ||
                classification.kind == TaxJeClassificationKind.IGNORED
            ) {
                continue
            }

            fun sumGrossMove(): BigDecimal = jeTaxLines.fold(BigDecimal.ZERO) { a, l ->
                a.add(MoneyMath.bdExact(l.debit)).add(MoneyMath.bdExact(l.credit))
            }

            when (classification.kind) {
                TaxJeClassificationKind.APPROVED_MANUAL -> {
                    var grossMove = BigDecimal.ZERO
                    for (l in jeTaxLines) {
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
                    val isReversal = je.sourceType == "REVERSAL"
                    val rootOrig = classification.rootOrig
                    val isCrossPeriod = isReversal && rootOrig != null &&
                        resolveJePeriodKey(rootOrig) != resolveJePeriodKey(je)
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "WARNING",
                        sourceType = if (isReversal) (if (isCrossPeriod) "REVERSAL_CROSS_PERIOD" else "REVERSAL") else "MANUAL",
                        sourceId = je.id,
                        documentNo = je.entryNo,
                        date = je.date,
                        description = if (isReversal) {
                            if (isCrossPeriod && rootOrig != null) {
                                "قيد عكس يدوي عبر الفترة (${rootOrig.date}) يؤثر على حساب الضريبة (${je.description})"
                            } else {
                                "قيد عكس يدوي يؤثر على حساب الضريبة (${je.description})"
                            }
                        } else {
                            "قيد يدوي/تسوية يؤثر على حساب الضريبة (${je.description})"
                        },
                        expectedAmount = 0.0,
                        recordedAmount = round2(grossMove),
                        difference = round2(grossMove),
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = fmtDec(grossMove),
                        differenceDecimal = fmtDec(grossMove)
                    )
                }
                TaxJeClassificationKind.APPROVED_OPENING -> {
                    // Handled separately from normal manual adjustments (excluded from manualAdjByAcc / never flagged as orphan)
                    val grossMove = sumGrossMove()
                    val isReversal = je.sourceType == "REVERSAL"
                    val rootOrig = classification.rootOrig
                    val isCrossPeriod = isReversal && rootOrig != null &&
                        resolveJePeriodKey(rootOrig) != resolveJePeriodKey(je)
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "WARNING",
                        sourceType = if (isReversal) (if (isCrossPeriod) "REVERSAL_CROSS_PERIOD" else "REVERSAL") else classification.effectiveSource,
                        sourceId = je.id,
                        documentNo = je.entryNo,
                        date = je.date,
                        description = if (isReversal && rootOrig != null) {
                            "قيد عكس رصيد افتتاحي (${rootOrig.date}) يؤثر على حساب الضريبة (${je.description})"
                        } else {
                            "قيد رصيد افتتاحي يؤثر على حساب الضريبة (${je.description})"
                        },
                        expectedAmount = 0.0,
                        recordedAmount = round2(grossMove),
                        difference = round2(grossMove),
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = fmtDec(grossMove),
                        differenceDecimal = fmtDec(grossMove)
                    )
                }
                TaxJeClassificationKind.SUBLEDGER_IN_SCOPE -> {
                    val rootOrig = classification.rootOrig
                    if (je.sourceType == "REVERSAL" && rootOrig != null &&
                        resolveJePeriodKey(rootOrig) != resolveJePeriodKey(je)
                    ) {
                        val grossMove = sumGrossMove()
                        discrepancies += TaxReconciliationDiscrepancyDto(
                            severity = "WARNING",
                            sourceType = "REVERSAL_CROSS_PERIOD",
                            sourceId = je.id,
                            documentNo = je.entryNo,
                            date = je.date,
                            description = "قيد عكس مستند ضريبي (${classification.effectiveSource}) مرحّل في فترة سابقة (${rootOrig.date})",
                            expectedAmount = 0.0,
                            recordedAmount = round2(grossMove),
                            difference = round2(grossMove),
                            expectedAmountDecimal = "0.00",
                            recordedAmountDecimal = fmtDec(grossMove),
                            differenceDecimal = fmtDec(grossMove)
                        )
                    }
                }
                TaxJeClassificationKind.ORPHAN_TAX_JE -> {
                    val grossMove = sumGrossMove()
                    val rootOrig = classification.rootOrig
                    discrepancies += TaxReconciliationDiscrepancyDto(
                        severity = "ERROR",
                        sourceType = classification.effectiveSource,
                        sourceId = je.id,
                        documentNo = je.entryNo,
                        date = je.date,
                        description = if (je.sourceType == "REVERSAL" && rootOrig != null) {
                            "قيد عكس لمصدر ضريبي غير مرتبط بمستند (${rootOrig.sourceType} #${rootOrig.sourceId})"
                        } else {
                            "قيد ضريبي لمستند (${je.sourceType} #${je.sourceId}) غير مرحّل أو خارج نطاق المستندات"
                        },
                        expectedAmount = 0.0,
                        recordedAmount = round2(grossMove),
                        difference = round2(grossMove),
                        expectedAmountDecimal = "0.00",
                        recordedAmountDecimal = fmtDec(grossMove),
                        differenceDecimal = fmtDec(grossMove)
                    )
                }
                else -> {}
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

        // 4. Independent Tax Report exact per-account totals including approved manual adjustments once (no snapVal fallback!)
        val reportExactByAccId = taxInternal.netAccountTaxByAccount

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

        for (accId in allTaxAccountIds) {
            val acc = accountsById[accId] ?: continue
            val isOutputSide = when {
                accId in outTaxAccountIds && accId !in inTaxAccountIds -> true
                accId in inTaxAccountIds && accId !in outTaxAccountIds -> false
                else -> acc.normalBalance == "CREDIT"
            }

            // Leg 1: Snapshot (exact BigDecimal)
            val snapVal = snapshotNetByAcc[accId] ?: BigDecimal.ZERO

            // Leg 2: Posted Journal Tax Lines in Period (line-level BranchResolver, exact BigDecimal)
            var jeDebitSum = BigDecimal.ZERO
            var jeCreditSum = BigDecimal.ZERO
            for (l in allLines) {
                if (l.accountId != accId) continue
                val je = periodJesById[l.journalEntryId] ?: continue
                if (filter.currencyId != null && l.currencyId != filter.currencyId) continue
                if (filter.branchId != null && bCtx.resolver.resolveJournalLine(l, je).effectiveBranchId != filter.branchId) {
                    continue
                }
                jeDebitSum = jeDebitSum.add(MoneyMath.bdExact(l.debit))
                jeCreditSum = jeCreditSum.add(MoneyMath.bdExact(l.credit))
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

        val hasBranchResolutionIssues = unresolvableBranchCount > 0 ||
            branchConflictCount > 0 ||
            brokenReversalCount > 0

        val fullyReconciled = discrepancies.none { it.severity == "ERROR" } &&
            !(filter.branchId != null && hasBranchResolutionIssues) &&
            branchConflictCount == 0 &&
            brokenReversalCount == 0 &&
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
            glBalanceCheckSupported = false,
            glBalanceCheckApplied = false,
            glBalanceCheckStatus = "UNSUPPORTED_LOCAL_MODE",
            glBalanceSkippedReason = "Local Mode computes GL balances directly from journal entries without a cached GlBalance table.",
            hasBranchResolutionIssues = hasBranchResolutionIssues,
            unresolvableBranchCount = unresolvableBranchCount,
            branchConflictCount = branchConflictCount,
            brokenReversalCount = brokenReversalCount,
            unresolvableTaxTotal = round2(unresolvableTaxTotal),
            branchConflictTaxTotal = round2(branchConflictTaxTotal),
            brokenReversalTaxTotal = round2(brokenReversalTaxTotal),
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
            glClosingNetPayableDecimal = fmtDec(glClosePayable),
            unresolvableTaxTotalDecimal = fmtDec(unresolvableTaxTotal),
            branchConflictTaxTotalDecimal = fmtDec(branchConflictTaxTotal),
            brokenReversalTaxTotalDecimal = fmtDec(brokenReversalTaxTotal)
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
        val allSales = dao.getSalesInvoices()
        val allPurchases = dao.getPurchaseInvoices()
        val salesById = allSales.associateBy { it.id }
        val purchById = allPurchases.associateBy { it.id }

        val sales = allSales.filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                bCtx.matchesBranch(it.branchId, it.warehouseId)
        }
        val purchases = allPurchases.filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                bCtx.matchesBranch(it.branchId, it.warehouseId)
        }
        val sReturns = dao.getSalesReturns().filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                run {
                    val fallback = salesById[it.saleId]?.let { s -> bCtx.resolveDocBranch(s.branchId, s.warehouseId) }
                    val br = bCtx.resolveDocBranch(it.branchId, it.warehouseId) ?: fallback
                    bCtx.matchesBranch(br, it.warehouseId)
                }
        }
        val pReturns = dao.getPurchaseReturns().filter {
            it.status == "posted" &&
                (filter.fromDate == null || it.date >= filter.fromDate) &&
                (filter.toDate == null || it.date <= filter.toDate) &&
                run {
                    val fallback = purchById[it.purchaseId]?.let { p -> bCtx.resolveDocBranch(p.branchId, p.warehouseId) }
                    val br = bCtx.resolveDocBranch(it.branchId, it.warehouseId) ?: fallback
                    bCtx.matchesBranch(br, it.warehouseId)
                }
        }

        val totalSalesBd = sales.fold(BigDecimal.ZERO) { a, it ->
            a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
        }
        val totalPurchasesBd = purchases.fold(BigDecimal.ZERO) { a, it ->
            a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
        }
        val totalSRetBd = sReturns.fold(BigDecimal.ZERO) { a, it ->
            a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
        }
        val totalPRetBd = pReturns.fold(BigDecimal.ZERO) { a, it ->
            a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
        }
        val netSalesBd = totalSalesBd.subtract(totalSRetBd)
        val netPurchasesBd = totalPurchasesBd.subtract(totalPRetBd)

        val pnl = getProfitAndLossReport(filter)
        val tax = getTaxReport(filter)
        val inv = getInventoryReport(filter)
        val expReport = getExpenseReport(filter)
        val cashSummary = engine.phase2.getCashBankSummary(filter.fromDate, filter.toDate, filter.branchId)

        val cashAccCodeBalBd = cashSummary.accounts.filter { it.accountCode == "1101" }
            .fold(BigDecimal.ZERO) { a, it -> a.add(it.netBalanceDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(it.netBalance)) }
        val bankAccCodeBalBd = cashSummary.accounts.filter { it.accountCode == "1102" }
            .fold(BigDecimal.ZERO) { a, it -> a.add(it.netBalanceDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(it.netBalance)) }

        val customers = dao.getCustomers()
        val suppliers = dao.getSuppliers()
        val custRecvBd = customers.fold(BigDecimal.ZERO) { a, c ->
            a.add(c.currentBalance.max(BigDecimal.ZERO))
        }
        val supPayBd = suppliers.fold(BigDecimal.ZERO) { a, s ->
            a.add(s.currentBalance.max(BigDecimal.ZERO))
        }

        // Daily Sales Chart (sorted ascending, up to 14 latest days in window)
        val retByDate = sReturns.groupBy { it.date }
        val dailyMap = linkedMapOf<String, Pair<BigDecimal, Int>>()
        for (s in sales) {
            val net = if (s.baseNetAmount > BigDecimal.ZERO) s.baseNetAmount else toBaseBdExact(s.netAmount, s.exchangeRate)
            val prev = dailyMap[s.date] ?: (BigDecimal.ZERO to 0)
            dailyMap[s.date] = prev.first.add(net) to (prev.second + 1)
        }
        for ((d, list) in retByDate) {
            val retNet = list.fold(BigDecimal.ZERO) { a, it ->
                a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
            }
            val prev = dailyMap[d] ?: (BigDecimal.ZERO to 0)
            dailyMap[d] = prev.first.subtract(retNet) to prev.second
        }
        val dailyChart = dailyMap.entries
            .sortedBy { it.key }
            .takeLast(14)
            .map { (dateStr, pair) ->
                val secBd = BigDecimal(pair.second)
                DashboardChartPointDto(
                    label = if (dateStr.length >= 10) dateStr.substring(5, 10) else dateStr,
                    date = dateStr,
                    value = round2(pair.first),
                    secondaryValue = pair.second.toDouble(),
                    valueDecimal = fmtDec(pair.first),
                    secondaryValueDecimal = secBd.toPlainString()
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
            val mSales = sales.filter { it.date.startsWith(ym) }.fold(BigDecimal.ZERO) { a, it ->
                a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
            }
            val mSRet = sReturns.filter { it.date.startsWith(ym) }.fold(BigDecimal.ZERO) { a, it ->
                a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
            }
            val mPurch = purchases.filter { it.date.startsWith(ym) }.fold(BigDecimal.ZERO) { a, it ->
                a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
            }
            val mPRet = pReturns.filter { it.date.startsWith(ym) }.fold(BigDecimal.ZERO) { a, it ->
                a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
            }
            val mExp = allExpenses.filter { it.date.startsWith(ym) }.fold(BigDecimal.ZERO) { a, it ->
                a.add(if (it.baseNetAmount > BigDecimal.ZERO) it.baseNetAmount else toBaseBdExact(it.netAmount, it.exchangeRate))
            }
            val mPnl = computePnLWindow("$ym-01", "$ym-31", filter.branchId, false)
            val mNetSales = mSales.subtract(mSRet)
            val mNetPurch = mPurch.subtract(mPRet)
            val mProfit = mPnl.netProfit
            DashboardMonthlyPointDto(
                month = ym,
                sales = round2(mNetSales),
                purchases = round2(mNetPurch),
                expenses = round2(mExp),
                netProfit = round2(mProfit),
                salesDecimal = fmtDec(mNetSales),
                purchasesDecimal = fmtDec(mNetPurch),
                expensesDecimal = fmtDec(mExp),
                netProfitDecimal = fmtDec(mProfit)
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
                val qtyBd = g.quantityDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(g.quantity)
                val netBd = g.netAmountDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(g.netAmount)
                TopProductAnalyticsDto(
                    productId = pid,
                    productNo = productsById[pid]?.no ?: 0,
                    productName = g.label,
                    quantitySold = g.quantity,
                    salesTotal = g.netAmount,
                    quantitySoldDecimal = qtyBd.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString(),
                    salesTotalDecimal = fmtDec(netBd)
                )
            }
        val custById = customers.associateBy { it.id }
        val topCustomers = salesReport.byCustomer
            .filter { (it.key.toIntOrNull() ?: 0) > 0 }
            .take(5)
            .map { g ->
                val cid = g.key.toIntOrNull() ?: 0
                val c = custById[cid]
                val netBd = g.netAmountDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(g.netAmount)
                val outBd = c?.currentBalance
                    ?: (g.outstandingAmountDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(g.outstandingAmount))
                TopPartnerAnalyticsDto(
                    partnerId = cid,
                    partnerNo = c?.no ?: 0,
                    partnerName = g.label,
                    invoiceCount = g.count,
                    netTotal = g.netAmount,
                    outstandingBalance = c?.currentBalance?.toDouble() ?: g.outstandingAmount,
                    netTotalDecimal = fmtDec(netBd),
                    outstandingBalanceDecimal = fmtDec(outBd)
                )
            }

        val alerts = mutableListOf<String>()
        if (inv.lowStockCount > 0) alerts += "يوجد ${inv.lowStockCount} صنف/مستودع عند حد إعادة الطلب أو أقل"
        if (inv.expiredBatchesCount > 0) alerts += "يوجد ${inv.expiredBatchesCount} دفعة منتهية الصلاحية تحتوي على رصيد"
        if (inv.expiringSoonBatchesCount > 0) alerts += "يوجد ${inv.expiringSoonBatchesCount} دفعة تقترب صلاحيتها من الانتهاء"
        if (!inv.isGlReconciled) alerts += "تنبيه: تقييم المخزون الفعلي يختلف عن حساب المخزون بالأستاذ العام بمقدار ${inv.glVariance}"
        if (MoneyMath.isPositive(tax.netTaxPayable)) alerts += "صافي ضريبة مستحقة للسداد: ${tax.netTaxPayableDecimal ?: tax.netTaxPayable} ر.س"

        val invValBd = MoneyMath.bdExact(inv.totalValuation)
        val grossProfitBd = pnl.grossProfitDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(pnl.grossProfit)
        val netProfitBd = pnl.netProfitDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(pnl.netProfit)
        val totExpBd = expReport.totalExpensesDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(expReport.totalExpenses)
        val cashAndBankBd = cashSummary.totalNetBalanceDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(cashSummary.totalNetBalance)
        val outTaxBd = tax.netOutputTaxDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(tax.netOutputTax)
        val inTaxBd = tax.netRecoverableInputTaxDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(tax.netRecoverableInputTax)
        val netTaxBd = tax.netTaxPayableDecimal?.let(::BigDecimal) ?: MoneyMath.bdExact(tax.netTaxPayable)

        return DashboardSummaryDto(
            totalSales = round2(totalSalesBd),
            postedSalesCount = sales.size,
            totalPurchases = round2(totalPurchasesBd),
            postedPurchasesCount = purchases.size,
            totalSalesReturns = round2(totalSRetBd),
            totalPurchaseReturns = round2(totalPRetBd),
            inventoryValue = inv.totalValuation,
            cashBalance = round2(cashAccCodeBalBd),
            productsCount = dao.getProducts().size,
            customersCount = customers.size,
            suppliersCount = suppliers.size,
            lowStockCount = inv.lowStockCount,
            netSales = round2(netSalesBd),
            netPurchases = round2(netPurchasesBd),
            grossProfit = pnl.grossProfit,
            netProfit = pnl.netProfit,
            totalExpenses = expReport.totalExpenses,
            customerReceivables = round2(custRecvBd),
            supplierPayables = round2(supPayBd),
            bankBalance = round2(bankAccCodeBalBd),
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
            toDate = filter.toDate,
            totalSalesDecimal = fmtDec(totalSalesBd),
            totalPurchasesDecimal = fmtDec(totalPurchasesBd),
            totalSalesReturnsDecimal = fmtDec(totalSRetBd),
            totalPurchaseReturnsDecimal = fmtDec(totalPRetBd),
            inventoryValueDecimal = fmtDec(invValBd),
            cashBalanceDecimal = fmtDec(cashAccCodeBalBd),
            netSalesDecimal = fmtDec(netSalesBd),
            netPurchasesDecimal = fmtDec(netPurchasesBd),
            grossProfitDecimal = fmtDec(grossProfitBd),
            netProfitDecimal = fmtDec(netProfitBd),
            totalExpensesDecimal = fmtDec(totExpBd),
            customerReceivablesDecimal = fmtDec(custRecvBd),
            supplierPayablesDecimal = fmtDec(supPayBd),
            bankBalanceDecimal = fmtDec(bankAccCodeBalBd),
            cashAndBankBalanceDecimal = fmtDec(cashAndBankBd),
            outputTaxTotalDecimal = fmtDec(outTaxBd),
            inputTaxTotalDecimal = fmtDec(inTaxBd),
            netTaxPayableDecimal = fmtDec(netTaxBd)
        )
    }

    private inner class MutableGroupAcc(val key: String, val label: String) {
        var count = 0
        var qty: BigDecimal = BigDecimal.ZERO
        var gross: BigDecimal = BigDecimal.ZERO
        var disc: BigDecimal = BigDecimal.ZERO
        var ret: BigDecimal = BigDecimal.ZERO
        var tax: BigDecimal = BigDecimal.ZERO
        var net: BigDecimal = BigDecimal.ZERO
        var paid: BigDecimal = BigDecimal.ZERO
        var outstanding: BigDecimal = BigDecimal.ZERO

        fun add(
            c: Int,
            q: BigDecimal,
            g: BigDecimal,
            d: BigDecimal,
            r: BigDecimal,
            t: BigDecimal,
            n: BigDecimal,
            p: BigDecimal,
            o: BigDecimal
        ) {
            count += c
            qty = qty.add(q)
            gross = gross.add(g)
            disc = disc.add(d)
            ret = ret.add(r)
            tax = tax.add(t)
            net = net.add(n)
            paid = paid.add(p)
            outstanding = outstanding.add(o)
        }

        private fun fmtQty(value: BigDecimal): String {
            val stripped = value.setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros()
            return if (stripped.scale() < 0) stripped.setScale(0).toPlainString() else stripped.toPlainString()
        }

        fun toDto() = GroupSummaryRowDto(
            key = key,
            label = label,
            count = count,
            quantity = MoneyMath.round(qty.toDouble(), 4),
            grossAmount = round2(gross),
            discountAmount = round2(disc),
            returnsAmount = round2(ret),
            taxAmount = round2(tax),
            netAmount = round2(net),
            paidAmount = round2(paid),
            outstandingAmount = round2(outstanding),
            quantityDecimal = fmtQty(qty),
            grossAmountDecimal = fmtDec(gross),
            discountAmountDecimal = fmtDec(disc),
            returnsAmountDecimal = fmtDec(ret),
            taxAmountDecimal = fmtDec(tax),
            netAmountDecimal = fmtDec(net),
            paidAmountDecimal = fmtDec(paid),
            outstandingAmountDecimal = fmtDec(outstanding)
        )
    }
}
