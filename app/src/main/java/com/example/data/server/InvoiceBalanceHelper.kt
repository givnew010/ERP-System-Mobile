package com.example.data.server

import com.example.data.local.AccountingDao
import com.example.data.local.InvoicePurchaseEntity
import com.example.data.local.InvoiceSalesEntity
import com.example.data.local.JournalEntryEntity
import com.example.data.local.PaymentVoucherAllocationEntity
import com.example.data.local.PaymentVoucherEntity
import com.example.data.local.PurchaseReturnEntity
import com.example.data.local.ReceiptVoucherAllocationEntity
import com.example.data.local.ReceiptVoucherEntity
import com.example.data.local.SalesReturnEntity
import com.example.util.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

data class InvoiceBalanceResult(
    val net: BigDecimal,
    val paid: BigDecimal,
    val returnCredit: BigDecimal,
    val rawBalance: BigDecimal,
    val outstanding: BigDecimal,
    val creditBalance: BigDecimal,
    val paymentCredit: BigDecimal,
    val returnCreditBalance: BigDecimal
)

data class InvoiceBalanceBaseResult(
    val netBase: BigDecimal,
    val paidBase: BigDecimal,
    val returnCreditBase: BigDecimal,
    val rawBalanceBase: BigDecimal,
    val outstandingBase: BigDecimal,
    val creditBalanceBase: BigDecimal,
    val paymentCreditBase: BigDecimal,
    val returnCreditBalanceBase: BigDecimal
)

/**
 * Single source of truth for invoice outstanding balance calculation in Local Mode (Room).
 * Mirrors backend/src/services/invoiceBalanceService.ts using BigDecimal precision.
 *
 * Rules:
 * - Only posted credit returns (`status == "posted"` and `paymentType == "credit"`) reduce AR/AP balances.
 * - Cash/transfer returns settle directly via Cash/Bank and never reduce credit invoice balances.
 * - Draft, posting, cancelled, and reversed returns are excluded.
 * - Cross-branch returns are excluded when both return and invoice branches are known and differ.
 * - `paidAmount` is preserved strictly as actual payments and is never overwritten with returns.
 */
object InvoiceBalanceHelper {
    private const val DIV_SCALE = 18

    private fun safeFx(rate: BigDecimal?): BigDecimal =
        if (rate != null && rate > BigDecimal.ZERO) rate else BigDecimal.ONE

    private fun normalizeToken(raw: String?): String =
        raw?.trim()?.lowercase(Locale.US).orEmpty()

    private fun normalizeDateIso(raw: String?): String? {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (clean.length >= 10) clean.substring(0, 10) else clean
    }

    private fun hasBranchConflict(vararg branchIds: Int?): Boolean =
        branchIds.filterNotNull().filter { it > 0 }.distinct().size > 1

    private fun isEligibleReturn(
        status: String?,
        paymentType: String?,
        returnInvoiceId: Int,
        expectedInvoiceId: Int?,
        returnPartnerId: Int?,
        expectedPartnerId: Int?,
        returnBranchId: Int?,
        expectedBranchId: Int?,
        returnDate: String?,
        asOfIso: String?
    ): Boolean {
        if (normalizeToken(status) != "posted") return false
        if (normalizeToken(paymentType) != "credit") return false
        if (expectedInvoiceId != null && expectedInvoiceId > 0 && returnInvoiceId != expectedInvoiceId) {
            return false
        }
        if (expectedPartnerId != null && returnPartnerId != null && returnPartnerId != expectedPartnerId) {
            return false
        }
        if (expectedBranchId != null && (returnBranchId == null || returnBranchId != expectedBranchId)) {
            return false
        }
        if (asOfIso != null) {
            val retDateIso = normalizeDateIso(returnDate) ?: return false
            if (retDateIso > asOfIso) return false
        }
        return true
    }

    private fun returnBaseAmount(
        netAmount: BigDecimal,
        baseNetAmount: BigDecimal,
        exchangeRate: BigDecimal
    ): BigDecimal {
        if (baseNetAmount > BigDecimal.ZERO) return baseNetAmount
        return netAmount.multiply(safeFx(exchangeRate))
    }

    private fun returnAmountInInvoiceCurrency(
        retCurrencyId: Int?,
        retExchangeRate: BigDecimal,
        retNetAmount: BigDecimal,
        retBaseNetAmount: BigDecimal,
        invCurrencyId: Int?,
        invExchangeRate: BigDecimal
    ): BigDecimal {
        if (retNetAmount <= BigDecimal.ZERO && retBaseNetAmount <= BigDecimal.ZERO) {
            return BigDecimal.ZERO
        }
        if (retCurrencyId != null && invCurrencyId != null && retCurrencyId == invCurrencyId) {
            return retNetAmount.max(BigDecimal.ZERO)
        }
        val retBase = returnBaseAmount(retNetAmount, retBaseNetAmount, retExchangeRate)
        val invFx = safeFx(invExchangeRate)
        return retBase.divide(invFx, DIV_SCALE, RoundingMode.HALF_UP).max(BigDecimal.ZERO)
    }

    fun sumEligibleSalesReturnCredit(
        inv: InvoiceSalesEntity,
        returns: List<SalesReturnEntity>,
        asOf: String? = null,
        expectedBranchId: Int? = inv.branchId,
        warehouseBranchById: Map<Int, Int?> = emptyMap(),
        branchPredicate: ((SalesReturnEntity) -> Boolean)? = null
    ): BigDecimal {
        val asOfIso = normalizeDateIso(asOf)
        val invoiceWarehouseBranch = warehouseBranchById[inv.warehouseId]
        if (hasBranchConflict(inv.branchId, invoiceWarehouseBranch, expectedBranchId)) {
            return BigDecimal.ZERO
        }
        val effInvBranch = BranchResolver.resolveConsistentOptionalBranchId(
            inv.branchId,
            invoiceWarehouseBranch,
            expectedBranchId
        )
        var total = BigDecimal.ZERO
        for (ret in returns) {
            val returnWarehouseBranch = warehouseBranchById[ret.warehouseId]
            if (hasBranchConflict(ret.branchId, returnWarehouseBranch)) continue
            val effRetBranch = BranchResolver.resolveConsistentOptionalBranchId(
                ret.branchId,
                returnWarehouseBranch
            )
            if (!isEligibleReturn(
                    status = ret.status,
                    paymentType = ret.paymentType,
                    returnInvoiceId = ret.saleId,
                    expectedInvoiceId = inv.id,
                    returnPartnerId = ret.customerId,
                    expectedPartnerId = inv.customerId,
                    returnBranchId = effRetBranch,
                    expectedBranchId = effInvBranch,
                    returnDate = ret.date,
                    asOfIso = asOfIso
                )
            ) continue
            if (branchPredicate != null && !branchPredicate(ret)) continue
            total = total.add(
                returnAmountInInvoiceCurrency(
                    retCurrencyId = ret.currencyId,
                    retExchangeRate = ret.exchangeRate,
                    retNetAmount = ret.netAmount,
                    retBaseNetAmount = ret.baseNetAmount,
                    invCurrencyId = inv.currencyId,
                    invExchangeRate = inv.exchangeRate
                )
            )
        }
        return total
    }

    fun sumEligiblePurchaseReturnCredit(
        inv: InvoicePurchaseEntity,
        returns: List<PurchaseReturnEntity>,
        asOf: String? = null,
        expectedBranchId: Int? = inv.branchId,
        warehouseBranchById: Map<Int, Int?> = emptyMap(),
        branchPredicate: ((PurchaseReturnEntity) -> Boolean)? = null
    ): BigDecimal {
        val asOfIso = normalizeDateIso(asOf)
        val invoiceWarehouseBranch = warehouseBranchById[inv.warehouseId]
        if (hasBranchConflict(inv.branchId, invoiceWarehouseBranch, expectedBranchId)) {
            return BigDecimal.ZERO
        }
        val effInvBranch = BranchResolver.resolveConsistentOptionalBranchId(
            inv.branchId,
            invoiceWarehouseBranch,
            expectedBranchId
        )
        var total = BigDecimal.ZERO
        for (ret in returns) {
            val returnWarehouseBranch = warehouseBranchById[ret.warehouseId]
            if (hasBranchConflict(ret.branchId, returnWarehouseBranch)) continue
            val effRetBranch = BranchResolver.resolveConsistentOptionalBranchId(
                ret.branchId,
                returnWarehouseBranch
            )
            if (!isEligibleReturn(
                    status = ret.status,
                    paymentType = ret.paymentType,
                    returnInvoiceId = ret.purchaseId,
                    expectedInvoiceId = inv.id,
                    returnPartnerId = ret.supplierId,
                    expectedPartnerId = inv.supplierId,
                    returnBranchId = effRetBranch,
                    expectedBranchId = effInvBranch,
                    returnDate = ret.date,
                    asOfIso = asOfIso
                )
            ) continue
            if (branchPredicate != null && !branchPredicate(ret)) continue
            total = total.add(
                returnAmountInInvoiceCurrency(
                    retCurrencyId = ret.currencyId,
                    retExchangeRate = ret.exchangeRate,
                    retNetAmount = ret.netAmount,
                    retBaseNetAmount = ret.baseNetAmount,
                    invCurrencyId = inv.currencyId,
                    invExchangeRate = inv.exchangeRate
                )
            )
        }
        return total
    }

    fun sumEligibleSalesReturnCreditBase(
        inv: InvoiceSalesEntity,
        returns: List<SalesReturnEntity>,
        asOf: String? = null,
        expectedBranchId: Int? = inv.branchId,
        warehouseBranchById: Map<Int, Int?> = emptyMap(),
        branchPredicate: ((SalesReturnEntity) -> Boolean)? = null
    ): BigDecimal {
        val asOfIso = normalizeDateIso(asOf)
        val invoiceWarehouseBranch = warehouseBranchById[inv.warehouseId]
        if (hasBranchConflict(inv.branchId, invoiceWarehouseBranch, expectedBranchId)) {
            return BigDecimal.ZERO
        }
        val effInvBranch = BranchResolver.resolveConsistentOptionalBranchId(
            inv.branchId,
            invoiceWarehouseBranch,
            expectedBranchId
        )
        var total = BigDecimal.ZERO
        for (ret in returns) {
            val returnWarehouseBranch = warehouseBranchById[ret.warehouseId]
            if (hasBranchConflict(ret.branchId, returnWarehouseBranch)) continue
            val effRetBranch = BranchResolver.resolveConsistentOptionalBranchId(
                ret.branchId,
                returnWarehouseBranch
            )
            if (!isEligibleReturn(
                    status = ret.status,
                    paymentType = ret.paymentType,
                    returnInvoiceId = ret.saleId,
                    expectedInvoiceId = inv.id,
                    returnPartnerId = ret.customerId,
                    expectedPartnerId = inv.customerId,
                    returnBranchId = effRetBranch,
                    expectedBranchId = effInvBranch,
                    returnDate = ret.date,
                    asOfIso = asOfIso
                )
            ) continue
            if (branchPredicate != null && !branchPredicate(ret)) continue
            total = total.add(returnBaseAmount(ret.netAmount, ret.baseNetAmount, ret.exchangeRate).max(BigDecimal.ZERO))
        }
        return total
    }

    fun sumEligiblePurchaseReturnCreditBase(
        inv: InvoicePurchaseEntity,
        returns: List<PurchaseReturnEntity>,
        asOf: String? = null,
        expectedBranchId: Int? = inv.branchId,
        warehouseBranchById: Map<Int, Int?> = emptyMap(),
        branchPredicate: ((PurchaseReturnEntity) -> Boolean)? = null
    ): BigDecimal {
        val asOfIso = normalizeDateIso(asOf)
        val invoiceWarehouseBranch = warehouseBranchById[inv.warehouseId]
        if (hasBranchConflict(inv.branchId, invoiceWarehouseBranch, expectedBranchId)) {
            return BigDecimal.ZERO
        }
        val effInvBranch = BranchResolver.resolveConsistentOptionalBranchId(
            inv.branchId,
            invoiceWarehouseBranch,
            expectedBranchId
        )
        var total = BigDecimal.ZERO
        for (ret in returns) {
            val returnWarehouseBranch = warehouseBranchById[ret.warehouseId]
            if (hasBranchConflict(ret.branchId, returnWarehouseBranch)) continue
            val effRetBranch = BranchResolver.resolveConsistentOptionalBranchId(
                ret.branchId,
                returnWarehouseBranch
            )
            if (!isEligibleReturn(
                    status = ret.status,
                    paymentType = ret.paymentType,
                    returnInvoiceId = ret.purchaseId,
                    expectedInvoiceId = inv.id,
                    returnPartnerId = ret.supplierId,
                    expectedPartnerId = inv.supplierId,
                    returnBranchId = effRetBranch,
                    expectedBranchId = effInvBranch,
                    returnDate = ret.date,
                    asOfIso = asOfIso
                )
            ) continue
            if (branchPredicate != null && !branchPredicate(ret)) continue
            total = total.add(returnBaseAmount(ret.netAmount, ret.baseNetAmount, ret.exchangeRate).max(BigDecimal.ZERO))
        }
        return total
    }

    fun computeInvoiceBalance(
        status: String?,
        paymentType: String?,
        netAmount: BigDecimal,
        paidAmount: BigDecimal,
        postedReturnCredit: BigDecimal,
        scale: Int = 2
    ): InvoiceBalanceResult {
        val effScale = scale.coerceIn(0, 6)
        val netBd = MoneyMath.round(netAmount.max(BigDecimal.ZERO), effScale)
        val paidBd = MoneyMath.round(paidAmount.max(BigDecimal.ZERO), effScale)
        val returnCreditBd = MoneyMath.round(postedReturnCredit.max(BigDecimal.ZERO), effScale)

        val isCreditPosted = normalizeToken(status) == "posted" && normalizeToken(paymentType) == "credit"
        if (!isCreditPosted) {
            return InvoiceBalanceResult(
                net = netBd,
                paid = paidBd,
                returnCredit = returnCreditBd,
                rawBalance = BigDecimal.ZERO,
                outstanding = BigDecimal.ZERO,
                creditBalance = BigDecimal.ZERO,
                paymentCredit = BigDecimal.ZERO,
                returnCreditBalance = BigDecimal.ZERO
            )
        }

        val rawBalance = MoneyMath.round(netBd.subtract(paidBd).subtract(returnCreditBd), effScale)
        val outstanding = rawBalance.max(BigDecimal.ZERO)
        val creditBalance = rawBalance.negate().max(BigDecimal.ZERO)
        val paymentCredit = MoneyMath.round(paidBd.subtract(netBd).max(BigDecimal.ZERO), effScale)
        val returnCreditBalance = MoneyMath.round(creditBalance.subtract(paymentCredit).max(BigDecimal.ZERO), effScale)
        return InvoiceBalanceResult(
            net = netBd,
            paid = paidBd,
            returnCredit = returnCreditBd,
            rawBalance = rawBalance,
            outstanding = outstanding,
            creditBalance = creditBalance,
            paymentCredit = paymentCredit,
            returnCreditBalance = returnCreditBalance
        )
    }

    fun computeInvoiceBalanceBase(
        status: String?,
        paymentType: String?,
        exchangeRate: BigDecimal,
        netAmount: BigDecimal,
        baseNetAmount: BigDecimal,
        paidAmount: BigDecimal,
        postedReturnCreditBase: BigDecimal
    ): InvoiceBalanceBaseResult {
        val fx = safeFx(exchangeRate)
        val netBase = if (baseNetAmount > BigDecimal.ZERO) baseNetAmount else netAmount.multiply(fx)
        val isPosted = normalizeToken(status) == "posted"
        val paidBase = if (isPosted) {
            paidAmount.max(BigDecimal.ZERO).multiply(fx)
        } else BigDecimal.ZERO
        val returnCreditBase = postedReturnCreditBase.max(BigDecimal.ZERO)

        if (!isPosted || normalizeToken(paymentType) != "credit") {
            return InvoiceBalanceBaseResult(
                netBase = netBase,
                paidBase = paidBase,
                returnCreditBase = returnCreditBase,
                rawBalanceBase = BigDecimal.ZERO,
                outstandingBase = BigDecimal.ZERO,
                creditBalanceBase = BigDecimal.ZERO,
                paymentCreditBase = BigDecimal.ZERO,
                returnCreditBalanceBase = BigDecimal.ZERO
            )
        }

        val rawBalanceBase = netBase.subtract(paidBase).subtract(returnCreditBase)
        val outstandingBase = rawBalanceBase.max(BigDecimal.ZERO)
        val creditBalanceBase = rawBalanceBase.negate().max(BigDecimal.ZERO)
        val paymentCreditBase = paidBase.subtract(netBase).max(BigDecimal.ZERO)
        val returnCreditBalanceBase = creditBalanceBase.subtract(paymentCreditBase).max(BigDecimal.ZERO)
        return InvoiceBalanceBaseResult(
            netBase = netBase,
            paidBase = paidBase,
            returnCreditBase = returnCreditBase,
            rawBalanceBase = rawBalanceBase,
            outstandingBase = outstandingBase,
            creditBalanceBase = creditBalanceBase,
            paymentCreditBase = paymentCreditBase,
            returnCreditBalanceBase = returnCreditBalanceBase
        )
    }

    suspend fun postedSalesReturnCreditForInvoice(
        inv: InvoiceSalesEntity,
        dao: AccountingDao,
        asOf: String? = null
    ): BigDecimal {
        val returns = dao.getSalesReturns().filter { it.saleId == inv.id }
        if (returns.isEmpty()) return BigDecimal.ZERO
        val whBranchById = dao.getWarehouses().associate { it.id to it.branchId }
        val expectedBranchId = BranchResolver.resolveConsistentOptionalBranchId(
            inv.branchId,
            whBranchById[inv.warehouseId]
        )
        return sumEligibleSalesReturnCredit(
            inv = inv,
            returns = returns,
            asOf = asOf,
            expectedBranchId = expectedBranchId,
            warehouseBranchById = whBranchById
        )
    }

    suspend fun postedPurchaseReturnCreditForInvoice(
        inv: InvoicePurchaseEntity,
        dao: AccountingDao,
        asOf: String? = null
    ): BigDecimal {
        val returns = dao.getPurchaseReturns().filter { it.purchaseId == inv.id }
        if (returns.isEmpty()) return BigDecimal.ZERO
        val whBranchById = dao.getWarehouses().associate { it.id to it.branchId }
        val expectedBranchId = BranchResolver.resolveConsistentOptionalBranchId(
            inv.branchId,
            whBranchById[inv.warehouseId]
        )
        return sumEligiblePurchaseReturnCredit(
            inv = inv,
            returns = returns,
            asOf = asOf,
            expectedBranchId = expectedBranchId,
            warehouseBranchById = whBranchById
        )
    }

    fun salesReturnCreditBaseMap(
        invoices: List<InvoiceSalesEntity>,
        allReturns: List<SalesReturnEntity>,
        asOf: String? = null,
        warehouseBranchById: Map<Int, Int?> = emptyMap(),
        branchPredicate: ((SalesReturnEntity) -> Boolean)? = null
    ): Map<Int, BigDecimal> {
        val bySale = allReturns.groupBy { it.saleId }
        val result = HashMap<Int, BigDecimal>(invoices.size)
        for (inv in invoices) {
            val rets = bySale[inv.id].orEmpty()
            result[inv.id] = sumEligibleSalesReturnCreditBase(
                inv = inv,
                returns = rets,
                asOf = asOf,
                expectedBranchId = BranchResolver.resolveConsistentOptionalBranchId(
                    inv.branchId,
                    warehouseBranchById[inv.warehouseId]
                ),
                warehouseBranchById = warehouseBranchById,
                branchPredicate = branchPredicate
            )
        }
        return result
    }

    fun purchaseReturnCreditBaseMap(
        invoices: List<InvoicePurchaseEntity>,
        allReturns: List<PurchaseReturnEntity>,
        asOf: String? = null,
        warehouseBranchById: Map<Int, Int?> = emptyMap(),
        branchPredicate: ((PurchaseReturnEntity) -> Boolean)? = null
    ): Map<Int, BigDecimal> {
        val byPurchase = allReturns.groupBy { it.purchaseId }
        val result = HashMap<Int, BigDecimal>(invoices.size)
        for (inv in invoices) {
            val rets = byPurchase[inv.id].orEmpty()
            result[inv.id] = sumEligiblePurchaseReturnCreditBase(
                inv = inv,
                returns = rets,
                asOf = asOf,
                expectedBranchId = BranchResolver.resolveConsistentOptionalBranchId(
                    inv.branchId,
                    warehouseBranchById[inv.warehouseId]
                ),
                warehouseBranchById = warehouseBranchById,
                branchPredicate = branchPredicate
            )
        }
        return result
    }

    private fun isVoucherEffectiveAt(
        status: String,
        postingDate: String,
        reversalDate: String?,
        asOf: String
    ): Boolean {
        if (status != "posted" && status != "reversed") return false
        if (postingDate > asOf) return false
        if (status == "reversed" && reversalDate == null) return false
        if (reversalDate != null && reversalDate <= asOf) return false
        return true
    }

    fun salesReceiptAllocationBaseMap(
        invoices: List<InvoiceSalesEntity>,
        vouchers: List<ReceiptVoucherEntity>,
        allocations: List<ReceiptVoucherAllocationEntity>,
        journalEntries: List<JournalEntryEntity>,
        asOf: String,
        warehouseBranchById: Map<Int, Int?>,
        branchPredicate: ((ReceiptVoucherEntity) -> Boolean)? = null
    ): Map<Int, BigDecimal> {
        val invoiceById = invoices.associateBy { it.id }
        val journalById = journalEntries.associateBy { it.id }
        val allocationsByVoucher = allocations.groupBy { it.voucherId }
        val result = HashMap<Int, BigDecimal>(invoices.size)
        invoices.forEach { result[it.id] = BigDecimal.ZERO }

        for (voucher in vouchers) {
            if (voucher.status != "posted" && voucher.status != "reversed") continue
            if (branchPredicate != null && !branchPredicate(voucher)) continue

            val original = voucher.journalEntryId?.let { journalById[it] }
            val reversalId = voucher.reversalJournalEntryId ?: original?.reversedById
            val reversal = reversalId?.let { journalById[it] }
            val postingDate = original?.date ?: voucher.date

            if (!isVoucherEffectiveAt(voucher.status, postingDate, reversal?.date, asOf)) continue

            for (allocation in allocationsByVoucher[voucher.id].orEmpty()) {
                val invoice = invoiceById[allocation.salesInvoiceId] ?: continue
                if (invoice.status != "posted" ||
                    !invoice.paymentType.equals("credit", ignoreCase = true) ||
                    invoice.customerId != voucher.customerId
                ) continue

                val invWhBranch = warehouseBranchById[invoice.warehouseId]
                if (hasBranchConflict(invoice.branchId, invWhBranch)) continue
                val invoiceBranch = BranchResolver.resolveConsistentOptionalBranchId(
                    invoice.branchId,
                    invWhBranch
                )
                if (invoiceBranch != null && voucher.branchId != invoiceBranch) continue

                val fx = if (invoice.exchangeRate > BigDecimal.ZERO) invoice.exchangeRate else BigDecimal.ONE
                val base = allocation.allocatedAmount.multiply(fx)
                    .setScale(2, RoundingMode.HALF_UP)
                result[invoice.id] = (result[invoice.id] ?: BigDecimal.ZERO).add(base)
            }
        }
        return result
    }

    fun purchasePaymentAllocationBaseMap(
        invoices: List<InvoicePurchaseEntity>,
        vouchers: List<PaymentVoucherEntity>,
        allocations: List<PaymentVoucherAllocationEntity>,
        journalEntries: List<JournalEntryEntity>,
        asOf: String,
        warehouseBranchById: Map<Int, Int?>,
        branchPredicate: ((PaymentVoucherEntity) -> Boolean)? = null
    ): Map<Int, BigDecimal> {
        val invoiceById = invoices.associateBy { it.id }
        val journalById = journalEntries.associateBy { it.id }
        val allocationsByVoucher = allocations.groupBy { it.voucherId }
        val result = HashMap<Int, BigDecimal>(invoices.size)
        invoices.forEach { result[it.id] = BigDecimal.ZERO }

        for (voucher in vouchers) {
            if (voucher.voucherType != "SUPPLIER") continue
            if (voucher.status != "posted" && voucher.status != "reversed") continue
            if (branchPredicate != null && !branchPredicate(voucher)) continue

            val original = voucher.journalEntryId?.let { journalById[it] }
            val reversalId = voucher.reversalJournalEntryId ?: original?.reversedById
            val reversal = reversalId?.let { journalById[it] }
            val postingDate = original?.date ?: voucher.date

            if (!isVoucherEffectiveAt(voucher.status, postingDate, reversal?.date, asOf)) continue

            for (allocation in allocationsByVoucher[voucher.id].orEmpty()) {
                val invoice = invoiceById[allocation.purchaseInvoiceId] ?: continue
                if (invoice.status != "posted" ||
                    !invoice.paymentType.equals("credit", ignoreCase = true) ||
                    invoice.supplierId != voucher.supplierId
                ) continue

                val invWhBranch = warehouseBranchById[invoice.warehouseId]
                if (hasBranchConflict(invoice.branchId, invWhBranch)) continue
                val invoiceBranch = BranchResolver.resolveConsistentOptionalBranchId(
                    invoice.branchId,
                    invWhBranch
                )
                if (invoiceBranch != null && voucher.branchId != invoiceBranch) continue

                val fx = if (invoice.exchangeRate > BigDecimal.ZERO) invoice.exchangeRate else BigDecimal.ONE
                val base = allocation.allocatedAmount.multiply(fx)
                    .setScale(2, RoundingMode.HALF_UP)
                result[invoice.id] = (result[invoice.id] ?: BigDecimal.ZERO).add(base)
            }
        }
        return result
    }
}
