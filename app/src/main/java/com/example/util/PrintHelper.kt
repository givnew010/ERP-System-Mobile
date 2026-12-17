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

    private fun fmt(v: Double): String = MoneyMath.formatDecimal(MoneyMath.bd(v))
    private fun fmtDec(decimalStr: String?, fallback: Double, minScale: Int = 2): String =
        MoneyMath.formatDecimal(MoneyMath.resolveDtoDecimal(fallback, decimalStr), minScale)
    private fun fmtPct(rate: Double, rateDecimal: String? = null): String {
        val bd = MoneyMath.resolveDtoDecimal(rate, rateDecimal)
            .multiply(java.math.BigDecimal(100))
            .stripTrailingZeros()
        return if (bd.compareTo(java.math.BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
    }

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
        note: String?,
        taxName: String? = null,
        taxRate: Double? = null,
        isTaxExempt: Boolean = false,
        totalAmountDecimal: String? = null,
        discountTotalDecimal: String? = null,
        taxAmountDecimal: String? = null,
        netAmountDecimal: String? = null,
        taxRateDecimal: String? = null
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
        val resolvedTaxLabel = when {
            isTaxExempt -> "ضريبة (معفى 0%)"
            !taxName.isNullOrBlank() && taxRate != null -> {
                val pct = fmtPct(taxRate, taxRateDecimal)
                "${escapeHtml(taxName)} ($pct%)"
            }
            taxRate != null -> {
                val pct = fmtPct(taxRate, taxRateDecimal)
                "الضريبة ($pct%)"
            }
            else -> "الضريبة"
        }

        val rowsHtml = items.mapIndexed { idx, it ->
            val qtyBd = MoneyMath.resolveDtoDecimal(it.quantity, it.quantityDecimal)
            val priceBd = MoneyMath.resolveDtoDecimal(it.price, it.priceDecimal)
            val discBd = MoneyMath.resolveDtoDecimal(it.discount, it.discountDecimal)
            val taxableBd = MoneyMath.resolveDtoDecimal(it.taxableAmount, it.taxableAmountDecimal)
            val taxBd = MoneyMath.resolveDtoDecimal(it.taxAmount, it.taxAmountDecimal)
            val snapshotNet = taxableBd.add(taxBd)
            val lineNetBd = if (snapshotNet > java.math.BigDecimal.ZERO) snapshotNet else qtyBd.multiply(priceBd).subtract(discBd)
            """
            <tr>
              <td>${idx + 1}</td>
              <td>${escapeHtml(it.productName)}</td>
              <td>${escapeHtml(it.unitName)}</td>
              <td>${MoneyMath.formatDecimal(qtyBd, 2)}</td>
              <td>${MoneyMath.formatDecimal(priceBd, 2)}</td>
              <td>${MoneyMath.formatDecimal(discBd, 2)}</td>
              <td>${MoneyMath.formatDecimal(lineNetBd, 2)}</td>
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
            <div><span>الإجمالي قبل الخصم:</span><span>${fmtDec(totalAmountDecimal, totalAmount)}</span></div>
            <div><span>إجمالي الخصم:</span><span>${fmtDec(discountTotalDecimal, discountTotal)}</span></div>
            <div><span>$resolvedTaxLabel:</span><span>${fmtDec(taxAmountDecimal, taxAmount)}</span></div>
            <div class="net"><span>الصافي المستحق:</span><span>${fmtDec(netAmountDecimal, netAmount)} ر.س</span></div>
          </div>
        </body>
        </html>
        """.trimIndent()
    }

    fun buildVoucherHtml(
        title: String,
        voucherNo: Int,
        date: String,
        partyLabel: String,
        partyName: String,
        cashAccountName: String,
        paymentMethod: String,
        currencyCode: String,
        exchangeRate: Double,
        amount: Double,
        baseAmount: Double,
        status: String,
        referenceNo: String?,
        note: String?,
        allocations: List<VoucherAllocationDto> = emptyList(),
        exchangeRateDecimal: String? = null,
        amountDecimal: String? = null,
        baseAmountDecimal: String? = null
    ): String {
        val payAr = when (paymentMethod) {
            "cash" -> "نقداً"
            "transfer" -> "تحويل بنكي"
            "check" -> "شيك"
            else -> escapeHtml(paymentMethod)
        }
        val statusAr = when (status) {
            "posted" -> "مرحّل"
            "reversed" -> "معكوس"
            else -> "مسودة"
        }
        val safeCompany = escapeHtml(companyProfile.companyName.ifBlank { "نظام البسيط المحاسبي والمخزني" })
        val safeTitle = escapeHtml(title)
        val safeDate = escapeHtml(date)
        val safePartyLabel = escapeHtml(partyLabel)
        val safePartyName = escapeHtml(partyName)
        val safeCash = escapeHtml(cashAccountName)
        val safeCurr = escapeHtml(currencyCode)
        val safeRef = referenceNo?.takeIf { it.isNotBlank() }?.let { escapeHtml(it) }
        val safeNote = note?.takeIf { it.isNotBlank() }?.let { escapeHtml(it) }

        val allocHtml = if (allocations.isEmpty()) "" else {
            val rows = allocations.mapIndexed { i, a ->
                """
                <tr>
                  <td>${i + 1}</td>
                  <td>#${a.invoiceNo}</td>
                  <td>${escapeHtml(a.invoiceDate)}</td>
                  <td>${fmtDec(a.invoiceNetAmountDecimal, a.invoiceNetAmount)}</td>
                  <td>${fmtDec(a.allocatedAmountDecimal, a.allocatedAmount)} $safeCurr</td>
                </tr>
                """.trimIndent()
            }.joinToString("\n")
            """
            <h3 style="margin-top:20px;color:#0F3D3E;">التوزيع على الفواتير</h3>
            <table>
              <thead><tr><th>#</th><th>رقم الفاتورة</th><th>التاريخ</th><th>صافي الفاتورة</th><th>المبلغ المخصص</th></tr></thead>
              <tbody>$rows</tbody>
            </table>
            """.trimIndent()
        }

        return """
        <!DOCTYPE html>
        <html dir="rtl" lang="ar">
        <head>
        <meta charset="UTF-8">
        <style>
          body { font-family: sans-serif; padding: 24px; color: #0f172a; }
          .header { display: flex; justify-content: space-between; border-bottom: 3px solid #0F3D3E; padding-bottom: 12px; margin-bottom: 20px; }
          .brand { color: #0F3D3E; font-size: 22px; font-weight: bold; }
          .meta { font-size: 13px; line-height: 1.9; }
          table { width: 100%; border-collapse: collapse; margin-top: 10px; font-size: 13px; }
          th { background: #0F3D3E; color: white; padding: 8px; text-align: right; }
          td { border-bottom: 1px solid #cbd5e1; padding: 8px; }
          .amount-box { margin-top: 20px; border: 2px solid #0F3D3E; border-radius: 8px; padding: 14px; background: #f8fafc; }
          .amount-box div { display: flex; justify-content: space-between; margin-bottom: 6px; font-size: 14px; }
          .main-amt { font-weight: bold; font-size: 17px; color: #0F3D3E; }
        </style>
        </head>
        <body>
          <div class="header">
            <div>
              <div class="brand">$safeCompany</div>
              <div>$safeTitle</div>
            </div>
            <div class="meta">
              <div>رقم السند: <b>#$voucherNo</b></div>
              <div>التاريخ: <b>$safeDate</b></div>
              <div>الحالة: <b>$statusAr</b></div>
            </div>
          </div>
          <div class="meta">
            <div>$safePartyLabel: <b>$safePartyName</b></div>
            <div>الحساب النقدي/البنكي: <b>$safeCash</b></div>
            <div>طريقة الدفع: <b>$payAr</b></div>
            ${if (safeRef != null) "<div>المرجع: <b>$safeRef</b></div>" else ""}
            ${if (safeNote != null) "<div>البيان: $safeNote</div>" else ""}
          </div>
          $allocHtml
          <div class="amount-box">
            <div class="main-amt"><span>المبلغ:</span><span>${fmtDec(amountDecimal, amount)} $safeCurr</span></div>
            <div><span>سعر الصرف:</span><span>${fmtDec(exchangeRateDecimal, exchangeRate)}</span></div>
            <div><span>المقابل بالعملة الأساسية:</span><span>${fmtDec(baseAmountDecimal, baseAmount)} ر.س</span></div>
          </div>
        </body>
        </html>
        """.trimIndent()
    }

    fun buildExpenseHtml(exp: ExpenseDto): String {
        val statusAr = when (exp.status) {
            "posted" -> "مرحّل"
            "reversed" -> "معكوس"
            else -> "مسودة"
        }
        val modeAr = if (exp.paymentMode == "UNPAID") "آجل (مصروفات مستحقة)" else "مدفوع مباشرة"
        val safeCompany = escapeHtml(companyProfile.companyName.ifBlank { "نظام البسيط المحاسبي والمخزني" })
        val safeAcc = escapeHtml(exp.expenseAccountName)
        val safeCash = escapeHtml(exp.cashAccountName.ifBlank { "-" })
        val safePayee = escapeHtml(exp.payeeName ?: "-")
        val safeCurr = escapeHtml(exp.currencyCode)
        val safeNote = exp.note?.takeIf { it.isNotBlank() }?.let { escapeHtml(it) }
        val taxLabel = when {
            exp.isTaxExempt == true -> "الضريبة (معفى)"
            !exp.taxName.isNullOrBlank() && exp.taxRate != null -> {
                val pct = fmtPct(exp.taxRate, exp.taxRateDecimal)
                "${escapeHtml(exp.taxName)} ($pct%)"
            }
            else -> "الضريبة"
        }
        val taxableBd = MoneyMath.resolveDtoDecimal(exp.taxableAmount, exp.taxableAmountDecimal)
        val preTaxStr = if (taxableBd > java.math.BigDecimal.ZERO) {
            MoneyMath.formatDecimal(taxableBd)
        } else {
            fmtDec(exp.amountDecimal, exp.amount)
        }
        return """
        <!DOCTYPE html>
        <html dir="rtl" lang="ar">
        <head>
        <meta charset="UTF-8">
        <style>
          body { font-family: sans-serif; padding: 24px; color: #0f172a; }
          .header { display: flex; justify-content: space-between; border-bottom: 3px solid #0F3D3E; padding-bottom: 12px; margin-bottom: 20px; }
          .brand { color: #0F3D3E; font-size: 22px; font-weight: bold; }
          .meta { font-size: 13px; line-height: 1.9; }
          .totals { margin-top: 20px; width: 320px; margin-right: auto; border: 1px solid #cbd5e1; padding: 12px; border-radius: 8px; }
          .totals div { display: flex; justify-content: space-between; margin-bottom: 6px; }
          .net { font-weight: bold; font-size: 16px; color: #0F3D3E; border-top: 1px solid #cbd5e1; padding-top: 6px; }
        </style>
        </head>
        <body>
          <div class="header">
            <div>
              <div class="brand">$safeCompany</div>
              <div>سند مصروف</div>
            </div>
            <div class="meta">
              <div>رقم المصروف: <b>#${exp.no}</b></div>
              <div>التاريخ: <b>${escapeHtml(exp.date)}</b></div>
              <div>الحالة: <b>$statusAr</b></div>
            </div>
          </div>
          <div class="meta">
            <div>حساب المصروف: <b>$safeAcc</b></div>
            <div>طريقة الإثبات: <b>$modeAr</b></div>
            <div>حساب الصندوق/البنك: <b>$safeCash</b></div>
            <div>المستفيد: <b>$safePayee</b></div>
            ${if (safeNote != null) "<div>البيان: $safeNote</div>" else ""}
          </div>
          <div class="totals">
            <div><span>المبلغ قبل الضريبة:</span><span>$preTaxStr $safeCurr</span></div>
            <div><span>$taxLabel:</span><span>${fmtDec(exp.taxAmountDecimal, exp.taxAmount)} $safeCurr</span></div>
            <div class="net"><span>الإجمالي:</span><span>${fmtDec(exp.netAmountDecimal, exp.netAmount)} $safeCurr</span></div>
            <div><span>المقابل بالأساسية (صرف ${fmtDec(exp.exchangeRateDecimal, exp.exchangeRate)}):</span><span>${fmtDec(exp.baseNetAmountDecimal, exp.baseNetAmount)} ر.س</span></div>
          </div>
        </body>
        </html>
        """.trimIndent()
    }

    fun buildJournalEntryHtml(je: JournalEntryDto): String {
        val statusAr = when (je.status) {
            "posted" -> "مرحّل"
            "reversed" -> "معكوس"
            else -> "مسودة"
        }
        val safeCompany = escapeHtml(companyProfile.companyName.ifBlank { "نظام البسيط المحاسبي والمخزني" })
        val rows = je.lines.mapIndexed { idx, l ->
            """
            <tr>
              <td>${idx + 1}</td>
              <td>${escapeHtml(l.accountCode)} - ${escapeHtml(l.accountName)}</td>
              <td>${fmtDec(l.debitDecimal, l.debit)}</td>
              <td>${fmtDec(l.creditDecimal, l.credit)}</td>
              <td>${escapeHtml(l.note ?: "")}</td>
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
          tfoot td { font-weight: bold; background: #f1f5f9; }
        </style>
        </head>
        <body>
          <div class="header">
            <div>
              <div class="brand">$safeCompany</div>
              <div>قيد يومية محاسبي</div>
            </div>
            <div class="meta">
              <div>رقم القيد: <b>#${if (je.entryNo > 0) je.entryNo else je.id}</b></div>
              <div>التاريخ: <b>${escapeHtml(je.date)}</b></div>
              <div>المصدر: <b>${escapeHtml(je.sourceType)}</b> • <b>$statusAr</b></div>
            </div>
          </div>
          <div class="meta">
            <div>البيان: <b>${escapeHtml(je.description)}</b></div>
            ${if (!je.referenceNo.isNullOrBlank()) "<div>المرجع: <b>${escapeHtml(je.referenceNo)}</b></div>" else ""}
          </div>
          <table>
            <thead><tr><th>#</th><th>الحساب</th><th>مدين</th><th>دائن</th><th>ملاحظة</th></tr></thead>
            <tbody>$rows</tbody>
            <tfoot><tr><td colspan="2">الإجمالي</td><td>${fmtDec(je.totalDebitDecimal, je.totalDebit)}</td><td>${fmtDec(je.totalCreditDecimal, je.totalCredit)}</td><td></td></tr></tfoot>
          </table>
        </body>
        </html>
        """.trimIndent()
    }

    fun buildAccountLedgerHtml(ledger: AccountLedgerDto): String {
        val safeCompany = escapeHtml(companyProfile.companyName.ifBlank { "نظام البسيط المحاسبي والمخزني" })
        val rows = ledger.lines.joinToString("\n") { l ->
            """
            <tr>
              <td>#${l.entryNo}</td>
              <td>${escapeHtml(l.date)}</td>
              <td>${escapeHtml(l.description)}</td>
              <td>${fmtDec(l.debitDecimal, l.debit)}</td>
              <td>${fmtDec(l.creditDecimal, l.credit)}</td>
              <td><b>${fmtDec(l.runningBalanceDecimal, l.runningBalance)}</b></td>
            </tr>
            """.trimIndent()
        }
        return """
        <!DOCTYPE html>
        <html dir="rtl" lang="ar">
        <head>
        <meta charset="UTF-8">
        <style>
          body { font-family: sans-serif; padding: 24px; color: #0f172a; }
          h2 { color: #0F3D3E; border-bottom: 2px solid #C98A2B; padding-bottom: 8px; }
          .summary { display: flex; gap: 16px; margin-bottom: 12px; font-size: 13px; }
          table { width: 100%; border-collapse: collapse; margin-top: 12px; font-size: 12.5px; }
          th { background: #0F3D3E; color: white; padding: 8px; text-align: right; }
          td { border-bottom: 1px solid #e2e8f0; padding: 7px; }
        </style>
        </head>
        <body>
          <h2>$safeCompany - كشف حساب: ${escapeHtml(ledger.account.code)} ${escapeHtml(ledger.account.name)}</h2>
          <div class="summary">
            <div>الرصيد الافتتاحي للفترة: <b>${fmtDec(ledger.openingBalanceDecimal, ledger.openingBalance)}</b></div>
            <div>إجمالي مدين: <b>${fmtDec(ledger.totalDebitDecimal, ledger.totalDebit)}</b></div>
            <div>إجمالي دائن: <b>${fmtDec(ledger.totalCreditDecimal, ledger.totalCredit)}</b></div>
            <div>الرصيد الختامي: <b>${fmtDec(ledger.closingBalanceDecimal, ledger.closingBalance)}</b></div>
          </div>
          <table>
            <thead><tr><th>القيد</th><th>التاريخ</th><th>البيان</th><th>مدين</th><th>دائن</th><th>الرصيد الجاري</th></tr></thead>
            <tbody>$rows</tbody>
          </table>
        </body>
        </html>
        """.trimIndent()
    }

    fun buildReportHtml(
        title: String,
        headers: List<String>,
        rows: List<List<String>>,
        summaryPairs: List<Pair<String, String>> = emptyList()
    ): String {
        val th = headers.joinToString("") { "<th>${escapeHtml(it)}</th>" }
        val tr = rows.joinToString("\n") { row ->
            "<tr>" + row.joinToString("") { "<td>${escapeHtml(it)}</td>" } + "</tr>"
        }
        val safeCompany = escapeHtml(companyProfile.companyName.ifBlank { "نظام البسيط المحاسبي والمخزني" })
        val safeTitle = escapeHtml(title)
        val summaryHtml = if (summaryPairs.isEmpty()) "" else {
            "<div class=\"summary\">" + summaryPairs.joinToString("") { (k, v) ->
                "<div><span>${escapeHtml(k)}: </span><b>${escapeHtml(v)}</b></div>"
            } + "</div>"
        }
        return """
        <!DOCTYPE html>
        <html dir="rtl" lang="ar">
        <head>
        <meta charset="UTF-8">
        <style>
          body { font-family: sans-serif; padding: 24px; color: #0f172a; }
          h2 { color: #0F3D3E; border-bottom: 2px solid #C98A2B; padding-bottom: 8px; }
          .summary { display: flex; flex-wrap: wrap; gap: 18px; margin-bottom: 12px; font-size: 13px; background: #f8fafc; padding: 10px; border-radius: 8px; }
          table { width: 100%; border-collapse: collapse; margin-top: 12px; font-size: 13px; }
          th { background: #0F3D3E; color: white; padding: 8px; text-align: right; }
          td { border-bottom: 1px solid #e2e8f0; padding: 8px; }
        </style>
        </head>
        <body>
          <h2>$safeCompany - $safeTitle</h2>
          $summaryHtml
          <table><thead><tr>$th</tr></thead><tbody>$tr</tbody></table>
        </body>
        </html>
        """.trimIndent()
    }
}

