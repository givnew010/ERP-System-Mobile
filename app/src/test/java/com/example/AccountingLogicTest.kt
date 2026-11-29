package com.example

import com.example.data.network.InvoiceItemDto
import com.example.data.network.SalesInvoiceDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountingLogicTest {

    @Test
    fun salesInvoiceDtoSerializesAndDeserializesViaMoshi() {
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val adapter = moshi.adapter(SalesInvoiceDto::class.java)

        val invoice = SalesInvoiceDto(
            id = 1,
            no = 105,
            date = "2026-11-29",
            paymentType = "credit",
            status = "posted",
            customerId = 2,
            customerName = "شركة الأفق",
            totalAmount = 1000.0,
            discountTotal = 100.0,
            taxAmount = 135.0,
            netAmount = 1035.0,
            items = listOf(
                InvoiceItemDto(
                    productStockId = 1,
                    productId = 1,
                    productName = "طابعة حرارية",
                    unitName = "حبة",
                    factor = 1.0,
                    quantity = 2.0,
                    price = 500.0,
                    discount = 100.0
                )
            )
        )

        val json = adapter.toJson(invoice)
        val parsed = adapter.fromJson(json)!!
        assertEquals(105, parsed.no)
        assertEquals(1035.0, parsed.netAmount, 0.001)
        assertTrue(parsed.items.size == 1)
        assertEquals("طابعة حرارية", parsed.items.first().productName)
    }
}
