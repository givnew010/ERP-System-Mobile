package com.example

import com.example.data.network.TrialBalanceReportDto
import com.example.data.network.TrialBalanceRowDto
import com.example.util.ExportManager
import com.example.util.LineTaxInput
import com.example.util.TaxMath
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class Phase4TaxAndReportingUnitTest {

    @Test
    fun `taxMath exclusive calculation handles discount before tax and rounding`() {
        val line = TaxMath.computeLineTax(
            LineTaxInput(
                quantity = 3.0,
                price = 19.99,
                discount = 0.97,
                taxRate = 0.15,
                isInclusive = false,
                isExempt = false,
                taxType = "VAT"
            )
        )
        assertEquals(59.97, line.grossAmount, 0.0001)
        assertEquals(0.97, line.discountAmount, 0.0001)
        assertEquals(59.00, line.taxableAmount, 0.0001)
        assertEquals(8.85, line.taxAmount, 0.0001)
        assertEquals(67.85, line.netAmount, 0.0001)
        assertEquals(0.15, line.effectiveRate, 0.0001)
        assertFalse(line.isInclusive)
        assertFalse(line.isExempt)
    }

    @Test
    fun `taxMath inclusive calculation guarantees taxable plus tax equals netAmount`() {
        val amounts = listOf(115.0, 99.99, 100.0, 0.01, 250.37)
        for (amt in amounts) {
            val res = TaxMath.computeLineTax(
                LineTaxInput(
                    quantity = 1.0,
                    price = amt,
                    discount = 0.0,
                    taxRate = 0.15,
                    isInclusive = true,
                    taxType = "VAT"
                )
            )
            assertEquals("Net must remain exact input for $amt", amt, res.netAmount, 0.0001)
            assertEquals(
                "taxableAmount + taxAmount must equal netAmount for $amt",
                res.netAmount,
                res.taxableAmount + res.taxAmount,
                0.0001
            )
            assertTrue(res.isInclusive)
        }
        val standard = TaxMath.computeAmountTax(115.0, 0.15, isInclusive = true)
        assertEquals(100.0, standard.first, 0.0001)
        assertEquals(15.0, standard.second, 0.0001)
        assertEquals(115.0, standard.third, 0.0001)
    }

    @Test
    fun `taxMath zero rated and exempt always yield zero tax`() {
        val zero = TaxMath.computeLineTax(
            LineTaxInput(quantity = 2.0, price = 150.0, taxRate = 0.15, taxType = "ZERO_RATED")
        )
        assertEquals(300.0, zero.taxableAmount, 0.0001)
        assertEquals(0.0, zero.taxAmount, 0.0001)
        assertEquals(300.0, zero.netAmount, 0.0001)
        assertEquals("ZERO_RATED", zero.taxType)
        assertFalse(zero.isExempt)

        val exempt = TaxMath.computeLineTax(
            LineTaxInput(quantity = 2.0, price = 150.0, taxRate = 0.15, isExempt = true, taxType = "VAT")
        )
        assertEquals(300.0, exempt.taxableAmount, 0.0001)
        assertEquals(0.0, exempt.taxAmount, 0.0001)
        assertEquals(300.0, exempt.netAmount, 0.0001)
        assertEquals("EXEMPT", exempt.taxType)
        assertTrue(exempt.isExempt)
    }

    @Test
    fun `taxMath mixed multi-rate document aggregation is exact`() {
        val agg = TaxMath.aggregateDocumentLines(
            listOf(
                LineTaxInput(quantity = 1.0, price = 100.0, taxRate = 0.15, isInclusive = false, taxCode = "VAT15"),
                LineTaxInput(quantity = 2.0, price = 100.0, taxRate = 0.05, isInclusive = false, taxCode = "VAT5"),
                LineTaxInput(quantity = 1.0, price = 115.0, taxRate = 0.15, isInclusive = true, taxCode = "VAT15_INC"),
                LineTaxInput(quantity = 1.0, price = 50.0, taxRate = 0.0, isExempt = true, taxType = "EXEMPT", taxCode = "EXEMPT")
            )
        )
        assertEquals(465.0, agg.totalAmount, 0.0001)
        assertEquals(450.0, agg.taxableAmount, 0.0001)
        assertEquals(40.0, agg.taxAmount, 0.0001)
        assertEquals(490.0, agg.netAmount, 0.0001)
        assertEquals(4, agg.lines.size)
    }

    @Test
    fun `taxMath proportional return preserves original inclusive or exclusive tax snapshot`() {
        val partialInc = TaxMath.computeProportionalReturnLine(
            returnQuantity = 1.0,
            returnUnitPrice = 115.0,
            originalQuantity = 4.0,
            originalTaxableAmount = 400.0,
            originalTaxAmount = 60.0,
            originalTaxRate = 0.15,
            isInclusive = true,
            isExempt = false,
            taxType = "VAT"
        )
        assertEquals(100.0, partialInc.taxableAmount, 0.0001)
        assertEquals(15.0, partialInc.taxAmount, 0.0001)
        assertEquals(115.0, partialInc.netAmount, 0.0001)

        val partialExempt = TaxMath.computeProportionalReturnLine(
            returnQuantity = 2.0,
            returnUnitPrice = 50.0,
            originalQuantity = 4.0,
            originalTaxableAmount = 200.0,
            originalTaxAmount = 0.0,
            originalTaxRate = 0.15,
            isInclusive = false,
            isExempt = true,
            taxType = "EXEMPT"
        )
        assertEquals(100.0, partialExempt.taxableAmount, 0.0001)
        assertEquals(0.0, partialExempt.taxAmount, 0.0001)
        assertEquals(100.0, partialExempt.netAmount, 0.0001)
    }

    @Test
    fun `taxMath comparePeriodAmounts guards zero previous and computes negative variance`() {
        val normal = TaxMath.comparePeriodAmounts(1200.0, 1000.0)
        assertEquals(200.0, normal.difference, 0.0001)
        assertEquals(20.0, normal.percentChange!!, 0.0001)

        val drop = TaxMath.comparePeriodAmounts(750.0, 1000.0)
        assertEquals(-250.0, drop.difference, 0.0001)
        assertEquals(-25.0, drop.percentChange!!, 0.0001)

        val fromZero = TaxMath.comparePeriodAmounts(500.0, 0.0)
        assertEquals(500.0, fromZero.difference, 0.0001)
        assertNull(fromZero.percentChange)
    }

    @Test
    fun `exportManager builds UTF8 BOM CSV with formula injection guard and valid SpreadsheetML Excel XML`() {
        val tb = TrialBalanceReportDto(
            totalClosingDebit = 1500.0,
            totalClosingCredit = 1500.0,
            isBalanced = true,
            difference = 0.0,
            rows = listOf(
                TrialBalanceRowDto(
                    accountId = 1,
                    code = "1101",
                    name = "الصندوق, \"الرئيسي\"",
                    type = "ASSET",
                    normalBalance = "DEBIT",
                    closingDebit = 1500.0,
                    closingCredit = 0.0
                ),
                TrialBalanceRowDto(
                    accountId = 2,
                    code = "3101",
                    name = "=SUM(A1:A2)",
                    type = "REVENUE",
                    normalBalance = "CREDIT",
                    closingDebit = 0.0,
                    closingCredit = 1500.0
                )
            )
        )
        val table = ExportManager.fromTrialBalance(tb)
        val csv = ExportManager.buildCsvString(table)
        assertTrue("CSV must start with UTF-8 BOM", csv.startsWith("\uFEFF"))
        assertTrue("CSV must escape quotes", csv.contains("\"\"الرئيسي\"\""))
        assertTrue("CSV must neutralize formula injection", csv.contains("'=SUM(A1:A2)"))
        assertTrue("CSV must contain formatted decimal", csv.contains("1500.00"))

        val excelOut = ByteArrayOutputStream()
        ExportManager.writeExcelSpreadsheetMl(excelOut, table)
        val xml = excelOut.toString(Charsets.UTF_8.name())
        assertTrue(xml.contains("<Workbook"))
        assertTrue(xml.contains("progid=\"Excel.Sheet\""))
        assertTrue(xml.contains("<Worksheet"))
        assertTrue(xml.contains(">1500.00<"))
    }
}
