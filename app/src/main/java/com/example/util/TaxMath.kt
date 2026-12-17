package com.example.util

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

data class LineTaxInput(
    val quantity: Double,
    val price: Double,
    val discount: Double = 0.0,
    val taxRate: Double = 0.15,
    val isInclusive: Boolean = false,
    val isExempt: Boolean = false,
    val taxType: String = "VAT", // VAT | SALES | WITHHOLDING | ZERO_RATED | EXEMPT
    val taxConfigId: Int? = null,
    val taxCode: String = "VAT15",
    val taxName: String = "ضريبة القيمة المضافة",
    val quantityBd: BigDecimal? = null,
    val priceBd: BigDecimal? = null,
    val discountBd: BigDecimal? = null,
    val taxRateBd: BigDecimal? = null
)

data class LineTaxResult(
    val grossAmount: Double,
    val discountAmount: Double,
    val taxableAmount: Double,
    val taxAmount: Double,
    val netAmount: Double,
    val effectiveRate: Double,
    val isInclusive: Boolean,
    val isExempt: Boolean,
    val taxType: String,
    val taxConfigId: Int?,
    val taxCode: String,
    val taxName: String,
    val grossAmountBd: BigDecimal = MoneyMath.bdExact(grossAmount),
    val discountAmountBd: BigDecimal = MoneyMath.bdExact(discountAmount),
    val taxableAmountBd: BigDecimal = MoneyMath.bdExact(taxableAmount),
    val taxAmountBd: BigDecimal = MoneyMath.bdExact(taxAmount),
    val netAmountBd: BigDecimal = MoneyMath.bdExact(netAmount),
    val effectiveRateBd: BigDecimal = MoneyMath.bdExact(effectiveRate)
)

data class DocumentTaxAggregate(
    val totalAmount: Double,
    val discountTotal: Double,
    val taxableAmount: Double,
    val taxAmount: Double,
    val netAmount: Double,
    val lines: List<LineTaxResult>,
    val totalAmountBd: BigDecimal = MoneyMath.bdExact(totalAmount),
    val discountTotalBd: BigDecimal = MoneyMath.bdExact(discountTotal),
    val taxableAmountBd: BigDecimal = MoneyMath.bdExact(taxableAmount),
    val taxAmountBd: BigDecimal = MoneyMath.bdExact(taxAmount),
    val netAmountBd: BigDecimal = MoneyMath.bdExact(netAmount)
)

data class ComparisonDelta(
    val current: Double,
    val previous: Double,
    val difference: Double,
    val percentChange: Double?,
    val currentBd: BigDecimal = MoneyMath.bdExact(current),
    val previousBd: BigDecimal = MoneyMath.bdExact(previous),
    val differenceBd: BigDecimal = MoneyMath.bdExact(difference)
)

/**
 * Pure BigDecimal financial and tax calculator for Phase 4.
 * Supports Exclusive, Inclusive, Zero-Rated, Exempt, Mixed-rate document aggregation,
 * proportional partial returns, and safe division-by-zero guarded period comparisons.
 */
object TaxMath {
    private val ZERO = BigDecimal.ZERO
    private val ONE = BigDecimal.ONE
    private val HUNDRED = BigDecimal("100")
    private val MC = MathContext(12, RoundingMode.HALF_UP)

    fun bd(value: Double): BigDecimal = MoneyMath.bdExact(value)

    fun isZeroTaxType(taxType: String?, isExempt: Boolean, rate: Double): Boolean =
        isZeroTaxType(taxType, isExempt, bd(rate))

    fun isZeroTaxType(taxType: String?, isExempt: Boolean, rate: BigDecimal): Boolean {
        if (isExempt) return true
        val t = taxType.orEmpty().uppercase()
        if (t == "EXEMPT" || t == "ZERO_RATED") return true
        return rate.compareTo(ZERO) <= 0
    }

    fun computeLineTax(input: LineTaxInput, decimals: Int = 2): LineTaxResult {
        val scale = decimals.coerceIn(0, 6)
        val qtyBd = (input.quantityBd ?: bd(input.quantity)).max(ZERO)
        val priceBd = (input.priceBd ?: bd(input.price)).max(ZERO)
        val rawGross = qtyBd.multiply(priceBd)
        val gross = rawGross.setScale(scale, RoundingMode.HALF_UP)
        val disc = (input.discountBd ?: bd(input.discount)).max(ZERO).setScale(scale, RoundingMode.HALF_UP)
        val afterDiscount = gross.subtract(disc).max(ZERO)

        val exemptFlag = input.isExempt || input.taxType.equals("EXEMPT", ignoreCase = true)
        val zeroRatedFlag = input.taxType.equals("ZERO_RATED", ignoreCase = true)
        val clampedRate = (input.taxRateBd ?: bd(input.taxRate)).max(ZERO)

        if (exemptFlag || zeroRatedFlag || clampedRate.compareTo(ZERO) == 0) {
            return LineTaxResult(
                grossAmount = gross.toDouble(),
                discountAmount = disc.toDouble(),
                taxableAmount = afterDiscount.toDouble(),
                taxAmount = 0.0,
                netAmount = afterDiscount.toDouble(),
                effectiveRate = 0.0,
                isInclusive = input.isInclusive,
                isExempt = exemptFlag,
                taxType = when {
                    exemptFlag -> "EXEMPT"
                    zeroRatedFlag -> "ZERO_RATED"
                    else -> input.taxType.uppercase()
                },
                taxConfigId = input.taxConfigId,
                taxCode = input.taxCode,
                taxName = input.taxName,
                grossAmountBd = gross,
                discountAmountBd = disc,
                taxableAmountBd = afterDiscount,
                taxAmountBd = ZERO,
                netAmountBd = afterDiscount,
                effectiveRateBd = ZERO
            )
        }

        return if (input.isInclusive) {
            // Tax-inclusive: netAfterDiscount includes tax -> tax = afterDiscount * rate / (1 + rate),
            // taxable = afterDiscount - tax so taxable + tax == netAmount identically.
            val divisor = ONE.add(clampedRate)
            val tax = afterDiscount
                .multiply(clampedRate)
                .divide(divisor, 10, RoundingMode.HALF_UP)
                .setScale(scale, RoundingMode.HALF_UP)
            val taxable = afterDiscount.subtract(tax).max(ZERO).setScale(scale, RoundingMode.HALF_UP)
            val net = afterDiscount.setScale(scale, RoundingMode.HALF_UP)
            LineTaxResult(
                grossAmount = gross.toDouble(),
                discountAmount = disc.toDouble(),
                taxableAmount = taxable.toDouble(),
                taxAmount = tax.toDouble(),
                netAmount = net.toDouble(),
                effectiveRate = clampedRate.toDouble(),
                isInclusive = true,
                isExempt = false,
                taxType = input.taxType.uppercase(),
                taxConfigId = input.taxConfigId,
                taxCode = input.taxCode,
                taxName = input.taxName,
                grossAmountBd = gross,
                discountAmountBd = disc,
                taxableAmountBd = taxable,
                taxAmountBd = tax,
                netAmountBd = net,
                effectiveRateBd = clampedRate
            )
        } else {
            val taxable = afterDiscount.setScale(scale, RoundingMode.HALF_UP)
            val tax = taxable.multiply(clampedRate).setScale(scale, RoundingMode.HALF_UP)
            val net = taxable.add(tax).setScale(scale, RoundingMode.HALF_UP)
            LineTaxResult(
                grossAmount = gross.toDouble(),
                discountAmount = disc.toDouble(),
                taxableAmount = taxable.toDouble(),
                taxAmount = tax.toDouble(),
                netAmount = net.toDouble(),
                effectiveRate = clampedRate.toDouble(),
                isInclusive = false,
                isExempt = false,
                taxType = input.taxType.uppercase(),
                taxConfigId = input.taxConfigId,
                taxCode = input.taxCode,
                taxName = input.taxName,
                grossAmountBd = gross,
                discountAmountBd = disc,
                taxableAmountBd = taxable,
                taxAmountBd = tax,
                netAmountBd = net,
                effectiveRateBd = clampedRate
            )
        }
    }

    fun aggregateDocumentLines(lines: List<LineTaxInput>, decimals: Int = 2): DocumentTaxAggregate {
        val scale = decimals.coerceIn(0, 6)
        val computed = lines.map { computeLineTax(it, scale) }
        var totalGross = ZERO
        var totalDisc = ZERO
        var totalTaxable = ZERO
        var totalTax = ZERO
        var totalNet = ZERO

        for (line in computed) {
            totalGross = totalGross.add(line.grossAmountBd)
            totalDisc = totalDisc.add(line.discountAmountBd)
            totalTaxable = totalTaxable.add(line.taxableAmountBd)
            totalTax = totalTax.add(line.taxAmountBd)
            totalNet = totalNet.add(line.netAmountBd)
        }

        val totGrossScaled = totalGross.setScale(scale, RoundingMode.HALF_UP)
        val totDiscScaled = totalDisc.setScale(scale, RoundingMode.HALF_UP)
        val totTaxableScaled = totalTaxable.setScale(scale, RoundingMode.HALF_UP)
        val totTaxScaled = totalTax.setScale(scale, RoundingMode.HALF_UP)
        val totNetScaled = totalNet.setScale(scale, RoundingMode.HALF_UP)

        return DocumentTaxAggregate(
            totalAmount = totGrossScaled.toDouble(),
            discountTotal = totDiscScaled.toDouble(),
            taxableAmount = totTaxableScaled.toDouble(),
            taxAmount = totTaxScaled.toDouble(),
            netAmount = totNetScaled.toDouble(),
            lines = computed,
            totalAmountBd = totGrossScaled,
            discountTotalBd = totDiscScaled,
            taxableAmountBd = totTaxableScaled,
            taxAmountBd = totTaxScaled,
            netAmountBd = totNetScaled
        )
    }

    /**
     * Computes standalone amount + tax + net (used for Expenses and Tax Previews).
     */
    fun computeAmountTax(
        amount: Double,
        taxRate: Double,
        isInclusive: Boolean = false,
        isExempt: Boolean = false,
        taxType: String = "VAT",
        decimals: Int = 2
    ): Triple<Double, Double, Double> {
        val res = computeLineTax(
            LineTaxInput(
                quantity = 1.0,
                price = amount,
                discount = 0.0,
                taxRate = taxRate,
                isInclusive = isInclusive,
                isExempt = isExempt,
                taxType = taxType
            ),
            decimals = decimals
        )
        return Triple(res.taxableAmount, res.taxAmount, res.netAmount)
    }

    fun computeAmountTaxBd(
        amount: BigDecimal,
        taxRate: BigDecimal,
        isInclusive: Boolean = false,
        isExempt: Boolean = false,
        taxType: String = "VAT",
        decimals: Int = 2
    ): Triple<BigDecimal, BigDecimal, BigDecimal> {
        val res = computeLineTax(
            LineTaxInput(
                quantity = 1.0,
                price = amount.toDouble(),
                discount = 0.0,
                taxRate = taxRate.toDouble(),
                isInclusive = isInclusive,
                isExempt = isExempt,
                taxType = taxType,
                quantityBd = ONE,
                priceBd = amount,
                discountBd = ZERO,
                taxRateBd = taxRate
            ),
            decimals = decimals
        )
        return Triple(res.taxableAmountBd, res.taxAmountBd, res.netAmountBd)
    }

    /**
     * Computes exact proportional taxableAmount & taxAmount for partial or full returns,
     * preserving original inclusive/exclusive snapshot semantics and preventing rounding overflow.
     */
    fun computeProportionalReturnLine(
        returnQuantity: Double,
        returnUnitPrice: Double,
        originalQuantity: Double,
        originalTaxableAmount: Double,
        originalTaxAmount: Double,
        originalTaxRate: Double,
        isInclusive: Boolean,
        isExempt: Boolean,
        taxType: String,
        decimals: Int = 2
    ): LineTaxResult = computeProportionalReturnLine(
        returnQuantity = bd(returnQuantity),
        returnUnitPrice = bd(returnUnitPrice),
        originalQuantity = bd(originalQuantity),
        originalTaxableAmount = bd(originalTaxableAmount),
        originalTaxAmount = bd(originalTaxAmount),
        originalTaxRate = bd(originalTaxRate),
        isInclusive = isInclusive,
        isExempt = isExempt,
        taxType = taxType,
        decimals = decimals
    )

    fun computeProportionalReturnLine(
        returnQuantity: BigDecimal,
        returnUnitPrice: BigDecimal,
        originalQuantity: BigDecimal,
        originalTaxableAmount: BigDecimal,
        originalTaxAmount: BigDecimal,
        originalTaxRate: BigDecimal,
        isInclusive: Boolean,
        isExempt: Boolean,
        taxType: String,
        decimals: Int = 2
    ): LineTaxResult {
        val scale = decimals.coerceIn(0, 6)
        val retQty = returnQuantity.max(ZERO)
        val origQty = originalQuantity

        if (isZeroTaxType(taxType, isExempt, originalTaxRate)) {
            val gross = retQty.multiply(returnUnitPrice).setScale(scale, RoundingMode.HALF_UP)
            return LineTaxResult(
                grossAmount = gross.toDouble(),
                discountAmount = 0.0,
                taxableAmount = gross.toDouble(),
                taxAmount = 0.0,
                netAmount = gross.toDouble(),
                effectiveRate = 0.0,
                isInclusive = isInclusive,
                isExempt = isExempt || taxType.equals("EXEMPT", ignoreCase = true),
                taxType = if (isExempt) "EXEMPT" else taxType.uppercase(),
                taxConfigId = null,
                taxCode = if (isExempt) "EXEMPT" else "ZERO",
                taxName = "",
                grossAmountBd = gross,
                discountAmountBd = ZERO,
                taxableAmountBd = gross,
                taxAmountBd = ZERO,
                netAmountBd = gross,
                effectiveRateBd = ZERO
            )
        }

        if (origQty.compareTo(ZERO) > 0 && originalTaxableAmount.compareTo(ZERO) > 0) {
            val ratio = retQty.divide(origQty, 10, RoundingMode.HALF_UP).min(ONE)
            val retTaxable = originalTaxableAmount.multiply(ratio).setScale(scale, RoundingMode.HALF_UP)
            val retTax = originalTaxAmount.multiply(ratio).setScale(scale, RoundingMode.HALF_UP)
            val retNet = retTaxable.add(retTax).setScale(scale, RoundingMode.HALF_UP)
            val gross = retQty.multiply(returnUnitPrice).setScale(scale, RoundingMode.HALF_UP)
            return LineTaxResult(
                grossAmount = gross.toDouble(),
                discountAmount = 0.0,
                taxableAmount = retTaxable.toDouble(),
                taxAmount = retTax.toDouble(),
                netAmount = retNet.toDouble(),
                effectiveRate = originalTaxRate.toDouble(),
                isInclusive = isInclusive,
                isExempt = false,
                taxType = taxType.uppercase(),
                taxConfigId = null,
                taxCode = "",
                taxName = "",
                grossAmountBd = gross,
                discountAmountBd = ZERO,
                taxableAmountBd = retTaxable,
                taxAmountBd = retTax,
                netAmountBd = retNet,
                effectiveRateBd = originalTaxRate
            )
        }

        return computeLineTax(
            LineTaxInput(
                quantity = retQty.toDouble(),
                price = returnUnitPrice.toDouble(),
                discount = 0.0,
                taxRate = originalTaxRate.toDouble(),
                isInclusive = isInclusive,
                isExempt = isExempt,
                taxType = taxType,
                quantityBd = retQty,
                priceBd = returnUnitPrice,
                discountBd = ZERO,
                taxRateBd = originalTaxRate
            ),
            decimals = scale
        )
    }

    fun comparePeriodAmounts(current: Double, previous: Double, decimals: Int = 2): ComparisonDelta =
        comparePeriodAmounts(bd(current), bd(previous), decimals)

    fun comparePeriodAmounts(current: BigDecimal, previous: BigDecimal, decimals: Int = 2): ComparisonDelta {
        val scale = decimals.coerceIn(0, 6)
        val cur = current.setScale(scale, RoundingMode.HALF_UP)
        val prev = previous.setScale(scale, RoundingMode.HALF_UP)
        val diff = cur.subtract(prev).setScale(scale, RoundingMode.HALF_UP)
        val pct: Double? = if (prev.compareTo(ZERO) == 0) {
            null
        } else {
            diff.divide(prev.abs(), MC).multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP).toDouble()
        }
        return ComparisonDelta(
            current = cur.toDouble(),
            previous = prev.toDouble(),
            difference = diff.toDouble(),
            percentChange = pct,
            currentBd = cur,
            previousBd = prev,
            differenceBd = diff
        )
    }
}
