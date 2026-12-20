package com.example.util

import java.math.BigDecimal
import java.math.RoundingMode

data class PrecisionInvoiceTotals(
    val totalAmount: Double,
    val discountTotal: Double,
    val taxableAmount: Double,
    val taxAmount: Double,
    val netAmount: Double
)

data class PrecisionInvoiceTotalsBd(
    val totalAmount: BigDecimal,
    val discountTotal: BigDecimal,
    val taxableAmount: BigDecimal,
    val taxAmount: BigDecimal,
    val netAmount: BigDecimal
)

object MoneyMath {
    private val ZERO = BigDecimal.ZERO
    private val DEFAULT_TAX_RATE = BigDecimal("0.15")

    fun canonical(value: BigDecimal): BigDecimal {
        if (value.compareTo(ZERO) == 0) return ZERO
        val stripped = value.stripTrailingZeros()
        return if (stripped.scale() < 0) {
            stripped.setScale(0, RoundingMode.UNNECESSARY)
        } else {
            stripped
        }
    }

    fun bd(value: Double): BigDecimal =
        if (value.isNaN() || value.isInfinite()) ZERO else canonical(BigDecimal.valueOf(value))

    fun bd(value: String?): BigDecimal =
        bdOrNull(value)?.let(::canonical) ?: ZERO

    fun bdExact(value: Double): BigDecimal =
        if (value.isNaN() || value.isInfinite()) ZERO else BigDecimal.valueOf(value)

    fun bdExact(value: BigDecimal): BigDecimal = value

    fun bdOrNull(value: String?): BigDecimal? {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return try {
            canonical(BigDecimal(raw))
        } catch (_: NumberFormatException) {
            null
        }
    }

    fun resolveDtoDecimal(doubleVal: Double, decimalStr: String?): BigDecimal {
        return bdOrNull(decimalStr) ?: bdExact(doubleVal)
    }

    fun resolveExchangeRateDecimal(doubleVal: Double, decimalStr: String?): BigDecimal {
        return bdOrNull(decimalStr) ?: bdExact(doubleVal)
    }

    fun resolveOptionalDtoDecimal(doubleVal: Double?, decimalStr: String?): BigDecimal? {
        return bdOrNull(decimalStr) ?: doubleVal?.let(::bdExact)
    }

    fun round2(value: BigDecimal): BigDecimal =
        value.setScale(2, RoundingMode.HALF_UP)

    fun round(value: BigDecimal, decimals: Int = 2): BigDecimal =
        value.setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP)

    fun roundFx(value: BigDecimal): BigDecimal =
        value.setScale(6, RoundingMode.HALF_UP)

    fun round2Double(value: BigDecimal): Double =
        round2(value).toDouble()

    fun isExactZero(value: BigDecimal): Boolean =
        value.compareTo(ZERO) == 0

    fun isZero2(value: BigDecimal): Boolean =
        round2(value).compareTo(ZERO) == 0

    fun isZero(value: BigDecimal, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        return value.setScale(scale, RoundingMode.HALF_UP)
            .compareTo(ZERO.setScale(scale, RoundingMode.HALF_UP)) == 0
    }

    fun isPositive(value: BigDecimal, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        return value.setScale(scale, RoundingMode.HALF_UP)
            .compareTo(ZERO.setScale(scale, RoundingMode.HALF_UP)) > 0
    }

    fun areBalanced(debitTotal: BigDecimal, creditTotal: BigDecimal, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        return debitTotal.setScale(scale, RoundingMode.HALF_UP)
            .compareTo(creditTotal.setScale(scale, RoundingMode.HALF_UP)) == 0
    }

    fun toBase(foreignAmount: BigDecimal, exchangeRate: BigDecimal, baseDecimals: Int = 2): BigDecimal {
        val rate = if (exchangeRate.compareTo(ZERO) <= 0) BigDecimal.ONE else exchangeRate
        return foreignAmount.multiply(rate).setScale(baseDecimals.coerceIn(0, 6), RoundingMode.HALF_UP)
    }

    fun sumBd(values: Iterable<BigDecimal>, decimals: Int? = null): BigDecimal {
        var acc = ZERO
        for (v in values) acc = acc.add(v)
        return if (decimals != null) acc.setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP) else acc
    }

    fun formatDecimal(value: BigDecimal, minScale: Int = 2): String {
        val targetScale = minScale.coerceIn(0, 6)
        if (value.compareTo(ZERO) == 0) {
            return if (targetScale == 0) "0" else ZERO.setScale(targetScale, RoundingMode.UNNECESSARY).toPlainString()
        }
        val stripped = value.stripTrailingZeros()
        val normalized = if (stripped.scale() < targetScale) {
            stripped.setScale(targetScale, RoundingMode.UNNECESSARY)
        } else {
            stripped
        }
        return normalized.toPlainString()
    }

    fun formatDecimal(value: Double): String = formatDecimal(bdExact(value), 2)

    fun round(value: Double, decimals: Int = 2): Double {
        val scale = decimals.coerceIn(0, 6)
        return bdExact(value).setScale(scale, RoundingMode.HALF_UP).toDouble()
    }

    fun roundFx(value: Double): Double = round(value, 6)

    fun add(a: Double, b: Double, decimals: Int = 2): Double =
        bdExact(a).add(bdExact(b)).setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()

    fun subtract(a: Double, b: Double, decimals: Int = 2): Double =
        bdExact(a).subtract(bdExact(b)).setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()

    fun multiply(a: Double, b: Double, decimals: Int = 2): Double =
        bdExact(a).multiply(bdExact(b)).setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()

    fun divide(a: Double, b: Double, decimals: Int = 4): Double {
        val denom = bdExact(b)
        if (denom.compareTo(ZERO) == 0) return 0.0
        return bdExact(a).divide(denom, decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()
    }

    fun toBase(foreignAmount: Double, exchangeRate: Double, baseDecimals: Int = 2): Double {
        val rateBd = if (exchangeRate <= 0.0 || exchangeRate.isNaN() || exchangeRate.isInfinite()) BigDecimal.ONE else bdExact(exchangeRate)
        return toBase(bdExact(foreignAmount), rateBd, baseDecimals).toDouble()
    }

    fun sum(values: Iterable<Double>, decimals: Int = 2): Double {
        var acc = ZERO
        for (v in values) {
            acc = acc.add(bdExact(v))
        }
        return acc.setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()
    }

    fun areBalanced(debitTotal: Double, creditTotal: Double, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        val d = bdExact(debitTotal).setScale(scale, RoundingMode.HALF_UP)
        val c = bdExact(creditTotal).setScale(scale, RoundingMode.HALF_UP)
        return d.compareTo(c) == 0
    }

    fun isZero(value: Double, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        return bdExact(value).setScale(scale, RoundingMode.HALF_UP).compareTo(ZERO.setScale(scale, RoundingMode.HALF_UP)) == 0
    }

    fun isPositive(value: Double, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        return bdExact(value).setScale(scale, RoundingMode.HALF_UP).compareTo(ZERO.setScale(scale, RoundingMode.HALF_UP)) > 0
    }

    fun computeInvoiceTotalsBd(
        lines: List<Triple<BigDecimal, BigDecimal, BigDecimal>>, // quantity, price, discount
        taxRate: BigDecimal = DEFAULT_TAX_RATE,
        decimals: Int = 2
    ): PrecisionInvoiceTotalsBd {
        val scale = decimals.coerceIn(0, 6)
        var gross = ZERO
        var disc = ZERO
        for ((qty, price, d) in lines) {
            gross = gross.add(qty.multiply(price))
            disc = disc.add(d)
        }
        val roundedGross = gross.setScale(scale, RoundingMode.HALF_UP)
        val roundedDisc = disc.setScale(scale, RoundingMode.HALF_UP)
        val taxable = roundedGross.subtract(roundedDisc).max(ZERO)
        val tax = taxable.multiply(taxRate).setScale(scale, RoundingMode.HALF_UP)
        val net = taxable.add(tax).setScale(scale, RoundingMode.HALF_UP)
        return PrecisionInvoiceTotalsBd(
            totalAmount = roundedGross,
            discountTotal = roundedDisc,
            taxableAmount = taxable,
            taxAmount = tax,
            netAmount = net
        )
    }

    fun computeInvoiceTotals(
        lines: List<Triple<Double, Double, Double>>, // quantity, price, discount
        taxRate: Double = 0.15,
        decimals: Int = 2
    ): PrecisionInvoiceTotals {
        val rateBd = if (taxRate == 0.15) DEFAULT_TAX_RATE else bd(taxRate)
        val bdTotals = computeInvoiceTotalsBd(
            lines = lines.map { (qty, price, d) -> Triple(bd(qty), bd(price), bd(d)) },
            taxRate = rateBd,
            decimals = decimals
        )
        return PrecisionInvoiceTotals(
            totalAmount = bdTotals.totalAmount.toDouble(),
            discountTotal = bdTotals.discountTotal.toDouble(),
            taxableAmount = bdTotals.taxableAmount.toDouble(),
            taxAmount = bdTotals.taxAmount.toDouble(),
            netAmount = bdTotals.netAmount.toDouble()
        )
    }

    fun computeTaxAndNetBd(
        taxableAmount: BigDecimal,
        taxRate: BigDecimal = DEFAULT_TAX_RATE,
        decimals: Int = 2
    ): Pair<BigDecimal, BigDecimal> {
        val scale = decimals.coerceIn(0, 6)
        val taxable = taxableAmount.max(ZERO).setScale(scale, RoundingMode.HALF_UP)
        val tax = taxable.multiply(taxRate).setScale(scale, RoundingMode.HALF_UP)
        val net = taxable.add(tax).setScale(scale, RoundingMode.HALF_UP)
        return tax to net
    }

    fun computeTaxAndNet(
        taxableAmount: Double,
        taxRate: Double = 0.15,
        decimals: Int = 2
    ): Pair<Double, Double> {
        val rateBd = if (taxRate == 0.15) DEFAULT_TAX_RATE else bd(taxRate)
        val (tax, net) = computeTaxAndNetBd(bd(taxableAmount), rateBd, decimals)
        return tax.toDouble() to net.toDouble()
    }
}
