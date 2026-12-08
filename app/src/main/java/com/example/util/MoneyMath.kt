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

object MoneyMath {
    private val ZERO = BigDecimal.ZERO
    private val DEFAULT_TAX_RATE = BigDecimal("0.15")

    fun bd(value: Double): BigDecimal =
        if (value.isNaN() || value.isInfinite()) ZERO else BigDecimal.valueOf(value)

    fun bdExact(value: Double): BigDecimal = bd(value)

    fun bdOrNull(value: String?): BigDecimal? {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return try {
            BigDecimal(raw)
        } catch (_: NumberFormatException) {
            null
        }
    }

    fun round2(value: BigDecimal): BigDecimal =
        value.setScale(2, RoundingMode.HALF_UP)

    fun round2Double(value: BigDecimal): Double =
        round2(value).toDouble()

    fun isExactZero(value: BigDecimal): Boolean =
        value.compareTo(ZERO) == 0

    fun isZero2(value: BigDecimal): Boolean =
        round2(value).compareTo(ZERO) == 0

    fun formatDecimal(value: BigDecimal): String {
        if (value.compareTo(ZERO) == 0) return "0.00"
        val stripped = value.stripTrailingZeros()
        val normalized = if (stripped.scale() < 2) {
            stripped.setScale(2, RoundingMode.UNNECESSARY)
        } else {
            stripped
        }
        return normalized.toPlainString()
    }

    fun formatDecimal(value: Double): String = formatDecimal(bd(value))

    fun round(value: Double, decimals: Int = 2): Double {
        val scale = decimals.coerceIn(0, 6)
        return bd(value).setScale(scale, RoundingMode.HALF_UP).toDouble()
    }

    fun roundFx(value: Double): Double = round(value, 6)

    fun add(a: Double, b: Double, decimals: Int = 2): Double =
        bd(a).add(bd(b)).setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()

    fun subtract(a: Double, b: Double, decimals: Int = 2): Double =
        bd(a).subtract(bd(b)).setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()

    fun multiply(a: Double, b: Double, decimals: Int = 2): Double =
        bd(a).multiply(bd(b)).setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()

    fun divide(a: Double, b: Double, decimals: Int = 4): Double {
        val denom = bd(b)
        if (denom.compareTo(ZERO) == 0) return 0.0
        return bd(a).divide(denom, decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()
    }

    fun toBase(foreignAmount: Double, exchangeRate: Double, baseDecimals: Int = 2): Double {
        val rate = if (exchangeRate <= 0.0 || exchangeRate.isNaN() || exchangeRate.isInfinite()) 1.0 else exchangeRate
        return multiply(foreignAmount, rate, baseDecimals)
    }

    fun sum(values: Iterable<Double>, decimals: Int = 2): Double {
        var acc = ZERO
        for (v in values) {
            acc = acc.add(bd(v))
        }
        return acc.setScale(decimals.coerceIn(0, 6), RoundingMode.HALF_UP).toDouble()
    }

    fun areBalanced(debitTotal: Double, creditTotal: Double, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        val d = bd(debitTotal).setScale(scale, RoundingMode.HALF_UP)
        val c = bd(creditTotal).setScale(scale, RoundingMode.HALF_UP)
        return d.compareTo(c) == 0
    }

    fun isZero(value: Double, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        return bd(value).setScale(scale, RoundingMode.HALF_UP).compareTo(ZERO.setScale(scale, RoundingMode.HALF_UP)) == 0
    }

    fun isPositive(value: Double, decimals: Int = 2): Boolean {
        val scale = decimals.coerceIn(0, 6)
        return bd(value).setScale(scale, RoundingMode.HALF_UP).compareTo(ZERO.setScale(scale, RoundingMode.HALF_UP)) > 0
    }

    fun computeInvoiceTotals(
        lines: List<Triple<Double, Double, Double>>, // quantity, price, discount
        taxRate: Double = 0.15,
        decimals: Int = 2
    ): PrecisionInvoiceTotals {
        val scale = decimals.coerceIn(0, 6)
        var gross = ZERO
        var disc = ZERO
        for ((qty, price, d) in lines) {
            gross = gross.add(bd(qty).multiply(bd(price)))
            disc = disc.add(bd(d))
        }
        val roundedGross = gross.setScale(scale, RoundingMode.HALF_UP)
        val roundedDisc = disc.setScale(scale, RoundingMode.HALF_UP)
        val taxable = roundedGross.subtract(roundedDisc).max(ZERO)
        val rateBd = if (taxRate == 0.15) DEFAULT_TAX_RATE else bd(taxRate)
        val tax = taxable.multiply(rateBd).setScale(scale, RoundingMode.HALF_UP)
        val net = taxable.add(tax).setScale(scale, RoundingMode.HALF_UP)
        return PrecisionInvoiceTotals(
            totalAmount = roundedGross.toDouble(),
            discountTotal = roundedDisc.toDouble(),
            taxableAmount = taxable.toDouble(),
            taxAmount = tax.toDouble(),
            netAmount = net.toDouble()
        )
    }

    fun computeTaxAndNet(
        taxableAmount: Double,
        taxRate: Double = 0.15,
        decimals: Int = 2
    ): Pair<Double, Double> {
        val scale = decimals.coerceIn(0, 6)
        val taxable = bd(taxableAmount).max(ZERO).setScale(scale, RoundingMode.HALF_UP)
        val rateBd = if (taxRate == 0.15) DEFAULT_TAX_RATE else bd(taxRate)
        val tax = taxable.multiply(rateBd).setScale(scale, RoundingMode.HALF_UP)
        val net = taxable.add(tax).setScale(scale, RoundingMode.HALF_UP)
        return tax.toDouble() to net.toDouble()
    }
}
