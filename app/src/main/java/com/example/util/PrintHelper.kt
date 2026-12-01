package com.example.util

import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.data.local.AppGeneralSettings
import com.example.data.network.*
import java.util.Locale

object PrintHelper {
    @Volatile
    private var companyProfile: AppGeneralSettings = AppGeneralSettings()

    fun updateCompanyProfile(settings: AppGeneralSettings) {
        companyProfile = settings
    }

    internal fun escapeHtml(raw: String): String = buildString(raw.length + 16) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#x27;")
                else -> append(ch)
            }
        }
    }

    fun printHtml(context: Context, jobName: String, htmlContent: String) {
        val webView = WebView(context)
        webView.settings.javaScriptEnabled = false
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
                if (printManager != null && view != null) {
                    val printAdapter = view.createPrintDocumentAdapter(jobName)
                    printManager.print(
                        jobName,
                        printAdapter,
                        PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build()
                    )
                }
            }
        }
        webView.loadDataWithBaseURL(null, htmlContent, "text/HTML", "UTF-8", null)
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)

    fun buildInvoiceHtml(
        title: String,
        invoiceNo: Int,
        date: String,
        partyLabel: String,
        partyName: String,
        paymentType: String,
        status: String,
        items: List<InvoiceItemDto>,
        totalAmount: Double,
        discountTotal: Double,
        taxAmount: Double,
        netAmount: Double,
        note: String?
    ): String {
        val payAr = when (paymentType) {
            "cash" -> "نقداً"
            "credit" -> "آجل"
            "transfer" -> "تحويل بنكي"
            else -> escapeHtml(paymentType)
        }
        val statusAr = if (status == "posted") "مرحّلة" else "مسودة"
        val safeCompany = escapeHtml(companyProfile.companyName.ifBlank { "نظام البسيط المحاسبي والمخزني" })
        val safeTitle = escapeHtml(title)
        val safeTax = escapeHtml(companyProfile.taxNumber)
        val safeContact = escapeHtml(
            listOf(companyProfile.companyPhone, companyProfile.companyAddress)
                .filter { it.isNotBlank() }
                .joinToString(" • ")
        )
        val safeDate = escapeHtml(date)
        val safePartyLabel = escapeHtml(partyLabel)
        val safePartyName = escapeHtml(partyName)
        val safeNote = note?.takeIf { it.isNotBlank() }?.let { escapeHtml(it) }

        val rowsHtml = items.mapIndexed { idx, it ->
            val lineNet = (it.quantity * it.price) - it.discount
            """
            <tr>
              <td>${idx + 1}</td>
              <td>${escapeHtml(it.productName)}</td>
              <td>${escapeHtml(it.unitName)}</td>
              <td>${fmt(it.quantity)}</td>
              <td>${fmt(it.price)}</td>
              <td>${fmt(it.discount)}</td>
              <td>${fmt(lineNet)}</td>
            </tr>
            """.trimIndent()
        }.joinToString("\n")

        return """
        <!DOCTYPE html>
        <html dir="rtl" lang="ar">
        <head>
        <meta charset="UTF-8">
        <style>
          body { font-family: sans-serif; padding: 24px; color: #0f172a; }
          .header { display: flex; justify-content: space-between; border-bottom: 3px solid #0F3D3E; padding-bottom: 12px; margin-bottom: 20px; }
          .brand { color: #0F3D3E; font-size: 22px; font-weight: bold; }
          .meta { font-size: 13px; line-height: 1.8; }
          table { width: 100%; border-collapse: collapse; margin-top: 16px; font-size: 13px; }
          th { background: #0F3D3E; color: white; padding: 8px; text-align: right; }
          td { border-bottom: 1px solid #cbd5e1; padding: 8px; }
          .totals { margin-top: 20px; width: 280px; margin-right: auto; border: 1px solid #cbd5e1; padding: 12px; border-radius: 8px; }
          .totals div { display: flex; justify-content: space-between; margin-bottom: 6px; }
          .net { font-weight: bold; font-size: 16px; color: #0F3D3E; border-top: 1px solid #cbd5e1; padding-top: 6px; }
        </style>
        </head>
        <body>
          <div class="header">
            <div>
              <div class="brand">$safeCompany</div>
              <div>$safeTitle</div>
              ${if (safeTax.isNotBlank()) "<div class=\"meta\">الرقم الضريبي: <b>$safeTax</b></div>" else ""}
              ${if (safeContact.isNotBlank()) "<div class=\"meta\">$safeContact</div>" else ""}
            </div>
            <div class="meta">
              <div>رقم المستند: <b>#$invoiceNo</b></div>
              <div>التاريخ: <b>$safeDate</b></div>
              <div>الحالة: <b>$statusAr</b></div>
            </div>
          </div>
          <div class="meta">
            <div>$safePartyLabel: <b>$safePartyName</b></div>
            <div>طريقة الدفع: <b>$payAr</b></div>
            ${if (safeNote != null) "<div>ملاحظات: $safeNote</div>" else ""}
          </div>
          <table>
            <thead>
              <tr><th>#</th><th>المنتج</th><th>الوحدة</th><th>الكمية</th><th>السعر</th><th>الخصم</th><th>الإجمالي</th></tr>
            </thead>
            <tbody>$rowsHtml</tbody>
          </table>
          <div class="totals">
            <div><span>الإجمالي قبل الخصم:</span><span>${fmt(totalAmount)}</span></div>
            <div><span>إجمالي الخصم:</span><span>${fmt(discountTotal)}</span></div>
            <div><span>ضريبة القيمة المضافة (15%):</span><span>${fmt(taxAmount)}</span></div>
            <div class="net"><span>الصافي المستحق:</span><span>${fmt(netAmount)} ر.س</span></div>
          </div>
        </body>
        </html>
        """.trimIndent()
    }

    fun buildReportHtml(title: String, headers: List<String>, rows: List<List<String>>): String {
        val th = headers.joinToString("") { "<th>${escapeHtml(it)}</th>" }
        val tr = rows.joinToString("\n") { row ->
            "<tr>" + row.joinToString("") { "<td>${escapeHtml(it)}</td>" } + "</tr>"
        }
        val safeCompany = escapeHtml(companyProfile.companyName.ifBlank { "نظام البسيط المحاسبي والمخزني" })
        val safeTitle = escapeHtml(title)
        return """
        <!DOCTYPE html>
        <html dir="rtl" lang="ar">
        <head>
        <meta charset="UTF-8">
        <style>
          body { font-family: sans-serif; padding: 24px; color: #0f172a; }
          h2 { color: #0F3D3E; border-bottom: 2px solid #C98A2B; padding-bottom: 8px; }
          table { width: 100%; border-collapse: collapse; margin-top: 16px; font-size: 13px; }
          th { background: #0F3D3E; color: white; padding: 8px; text-align: right; }
          td { border-bottom: 1px solid #e2e8f0; padding: 8px; }
        </style>
        </head>
        <body>
          <h2>$safeCompany - $safeTitle</h2>
          <table><thead><tr>$th</tr></thead><tbody>$tr</tbody></table>
        </body>
        </html>
        """.trimIndent()
    }
}
