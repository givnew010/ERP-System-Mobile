package com.example.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.data.local.AppGeneralSettings
import com.example.data.network.*
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ExportColumn(
    val header: String,
    val weight: Float = 1f,
    val isNumeric: Boolean = false
)

data class ExportSheetData(
    val name: String,
    val columns: List<ExportColumn>,
    val rows: List<List<String>>,
    val totalsRow: List<String>? = null
)

data class ReportExportTable(
    val title: String,
    val subtitle: String = "",
    val filterSummary: String = "",
    val columns: List<ExportColumn>,
    val rows: List<List<String>>,
    val totalsRow: List<String>? = null,
    val summaryPairs: List<Pair<String, String>> = emptyList(),
    val extraSheets: List<ExportSheetData> = emptyList()
)

/**
 * Unified Phase 4 Report Export & Print Engine:
 * - Multi-page Arabic RTL PdfDocument generator
 * - Multi-sheet Excel SpreadsheetML (.xls XML) exporter
 * - UTF-8 BOM RFC-4180 CSV exporter
 * - Android PrintManager HTML bridge
 */
object ExportManager {

    private fun fmt(v: Double): String = MoneyMath.formatDecimal(MoneyMath.round2(MoneyMath.bd(v)))
    private fun fmtDec(decimalStr: String?, fallback: Double): String =
        MoneyMath.bdOrNull(decimalStr)?.let { MoneyMath.formatDecimal(it) } ?: fmt(fallback)
    private fun fmtRatePct(decimalStr: String?, fallback: Double): String {
        val bd = (MoneyMath.bdOrNull(decimalStr) ?: MoneyMath.bd(fallback))
            .multiply(java.math.BigDecimal(100))
            .stripTrailingZeros()
        return if (bd.compareTo(java.math.BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
    }
    private fun fmtQty(v: Double): String = String.format(Locale.US, "%.3f", v).trimEnd('0').trimEnd('.')

    private fun nowStamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())

    private fun periodLine(from: String?, to: String?): String {
        val f = from?.takeIf { it.isNotBlank() }
        val t = to?.takeIf { it.isNotBlank() }
        return when {
            f != null && t != null -> "الفترة: من $f إلى $t"
            f != null -> "من تاريخ: $f"
            t != null -> "حتى تاريخ: $t"
            else -> "الفترة: كافة السجلات المرحّلة"
        }
    }

    // ==================== STREAM & URI WRITERS ====================

    fun exportCsvToUri(context: Context, uri: Uri, table: ReportExportTable) {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            writeCsv(out, table)
        } ?: error("تعذر فتح مسار الحفظ لتصدير CSV")
    }

    fun exportExcelToUri(context: Context, uri: Uri, table: ReportExportTable) {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            writeExcelSpreadsheetMl(out, table)
        } ?: error("تعذر فتح مسار الحفظ لتصدير Excel")
    }

    fun exportPdfToUri(
        context: Context,
        uri: Uri,
        table: ReportExportTable,
        company: AppGeneralSettings
    ) {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            writePdf(out, table, company)
        } ?: error("تعذر فتح مسار الحفظ لتصدير PDF")
    }

    fun printReport(context: Context, table: ReportExportTable, company: AppGeneralSettings) {
        PrintHelper.updateCompanyProfile(company)
        val extraSummary = if (table.filterSummary.isNotBlank()) {
            listOf("نطاق التقرير" to table.filterSummary) + table.summaryPairs
        } else {
            table.summaryPairs
        }
        val allRows = if (table.totalsRow != null) table.rows + listOf(table.totalsRow) else table.rows
        val html = PrintHelper.buildReportHtml(
            title = table.title,
            headers = table.columns.map { it.header },
            rows = allRows,
            summaryPairs = extraSummary
        )
        PrintHelper.printHtml(context, table.title, html)
    }

    // ==================== UTF-8 BOM CSV ====================

    fun buildCsvString(table: ReportExportTable): String {
        val sb = StringBuilder()
        sb.append('\uFEFF')
        sb.append(csvRow(listOf(table.title))).append("\r\n")
        if (table.filterSummary.isNotBlank()) {
            sb.append(csvRow(listOf(table.filterSummary))).append("\r\n")
        }
        if (table.summaryPairs.isNotEmpty()) {
            table.summaryPairs.forEach { (k, v) ->
                sb.append(csvRow(listOf(k, v))).append("\r\n")
            }
            sb.append("\r\n")
        }
        sb.append(csvRow(table.columns.map { it.header })).append("\r\n")
        table.rows.forEach { row ->
            sb.append(csvRow(row)).append("\r\n")
        }
        table.totalsRow?.let { tot ->
            sb.append(csvRow(tot)).append("\r\n")
        }
        return sb.toString()
    }

    fun writeCsv(outputStream: OutputStream, table: ReportExportTable) {
        val bytes = buildCsvString(table).toByteArray(Charsets.UTF_8)
        outputStream.write(bytes)
        outputStream.flush()
    }

    private fun csvRow(cells: List<String>): String =
        cells.joinToString(",") { cell ->
            val sanitized = if (cell.isNotEmpty() && cell[0] in charArrayOf('=', '+', '-', '@') && cell.toBigDecimalOrNull() == null) {
                "'$cell"
            } else cell
            "\"" + sanitized.replace("\"", "\"\"") + "\""
        }

    // ==================== EXCEL SPREADSHEETML (.XLS XML) ====================

    fun buildExcelSpreadsheetMl(table: ReportExportTable): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<?mso-application progid=\"Excel.Sheet\"?>\n")
        sb.append("<Workbook xmlns=\"urn:schemas-microsoft-com:office:spreadsheet\"\n")
        sb.append(" xmlns:o=\"urn:schemas-microsoft-com:office:office\"\n")
        sb.append(" xmlns:x=\"urn:schemas-microsoft-com:office:excel\"\n")
        sb.append(" xmlns:ss=\"urn:schemas-microsoft-com:office:spreadsheet\">\n")
        sb.append("<Styles>\n")
        sb.append("  <Style ss:ID=\"Default\" ss:Name=\"Normal\"><Alignment ss:Horizontal=\"Right\" ss:Vertical=\"Center\"/><Font ss:FontName=\"Arial\" ss:Size=\"10\"/></Style>\n")
        sb.append("  <Style ss:ID=\"Title\"><Font ss:FontName=\"Arial\" ss:Size=\"14\" ss:Bold=\"1\" ss:Color=\"#0F3D3E\"/></Style>\n")
        sb.append("  <Style ss:ID=\"Header\"><Interior ss:Color=\"#0F3D3E\" ss:Pattern=\"Solid\"/><Font ss:FontName=\"Arial\" ss:Size=\"10\" ss:Bold=\"1\" ss:Color=\"#FFFFFF\"/><Alignment ss:Horizontal=\"Center\" ss:Vertical=\"Center\"/></Style>\n")
        sb.append("  <Style ss:ID=\"Total\"><Interior ss:Color=\"#E2E8F0\" ss:Pattern=\"Solid\"/><Font ss:FontName=\"Arial\" ss:Size=\"10\" ss:Bold=\"1\"/></Style>\n")
        sb.append("  <Style ss:ID=\"Num\"><NumberFormat ss:Format=\"#,##0.00\"/><Alignment ss:Horizontal=\"Left\" ss:Vertical=\"Center\"/></Style>\n")
        sb.append("</Styles>\n")

        // Summary worksheet when summary pairs exist
        if (table.summaryPairs.isNotEmpty()) {
            appendWorksheet(
                sb = sb,
                sheetName = "الملخص",
                title = table.title,
                subtitle = table.filterSummary,
                columns = listOf(ExportColumn("البند", 2f), ExportColumn("القيمة", 1.5f, isNumeric = true)),
                rows = table.summaryPairs.map { listOf(it.first, it.second) },
                totalsRow = null
            )
        }

        appendWorksheet(
            sb = sb,
            sheetName = "التفاصيل",
            title = table.title,
            subtitle = table.filterSummary,
            columns = table.columns,
            rows = table.rows,
            totalsRow = table.totalsRow
        )

        table.extraSheets.forEach { sheet ->
            appendWorksheet(
                sb = sb,
                sheetName = sheet.name,
                title = "${table.title} - ${sheet.name}",
                subtitle = table.filterSummary,
                columns = sheet.columns,
                rows = sheet.rows,
                totalsRow = sheet.totalsRow
            )
        }

        sb.append("</Workbook>\n")
        return sb.toString()
    }

    fun writeExcelSpreadsheetMl(outputStream: OutputStream, table: ReportExportTable) {
        val bytes = buildExcelSpreadsheetMl(table).toByteArray(Charsets.UTF_8)
        outputStream.write(bytes)
        outputStream.flush()
    }

    private fun appendWorksheet(
        sb: StringBuilder,
        sheetName: String,
        title: String,
        subtitle: String,
        columns: List<ExportColumn>,
        rows: List<List<String>>,
        totalsRow: List<String>?
    ) {
        val safeName = sheetName.replace(Regex("[\\\\/*?:\\[\\]]"), "_").take(31).ifBlank { "Sheet" }
        sb.append("<Worksheet ss:Name=\"${escapeXml(safeName)}\" ss:RightToLeft=\"1\">\n<Table>\n")
        columns.forEach { col ->
            val width = (col.weight * 80f).coerceIn(60f, 240f).toInt()
            sb.append("  <Column ss:Width=\"$width\"/>\n")
        }
        sb.append("  <Row><Cell ss:StyleID=\"Title\"><Data ss:Type=\"String\">${escapeXml(title)}</Data></Cell></Row>\n")
        if (subtitle.isNotBlank()) {
            sb.append("  <Row><Cell><Data ss:Type=\"String\">${escapeXml(subtitle)}</Data></Cell></Row>\n")
        }
        sb.append("  <Row/>\n")
        sb.append("  <Row>\n")
        columns.forEach { col ->
            sb.append("    <Cell ss:StyleID=\"Header\"><Data ss:Type=\"String\">${escapeXml(col.header)}</Data></Cell>\n")
        }
        sb.append("  </Row>\n")

        rows.forEach { row ->
            sb.append("  <Row>\n")
            columns.forEachIndexed { idx, col ->
                val raw = row.getOrElse(idx) { "" }
                appendExcelCell(sb, raw, col.isNumeric, isTotal = false)
            }
            sb.append("  </Row>\n")
        }

        if (totalsRow != null) {
            sb.append("  <Row>\n")
            columns.forEachIndexed { idx, col ->
                val raw = totalsRow.getOrElse(idx) { "" }
                appendExcelCell(sb, raw, col.isNumeric, isTotal = true)
            }
            sb.append("  </Row>\n")
        }
        sb.append("</Table>\n</Worksheet>\n")
    }

    private fun appendExcelCell(sb: StringBuilder, raw: String, numericHint: Boolean, isTotal: Boolean) {
        val numBd = if (numericHint) raw.replace(",", "").trim().toBigDecimalOrNull() else null
        if (numBd != null) {
            val style = if (isTotal) "Total" else "Num"
            sb.append("    <Cell ss:StyleID=\"$style\"><Data ss:Type=\"Number\">${numBd.toPlainString()}</Data></Cell>\n")
        } else {
            val styleAttr = if (isTotal) " ss:StyleID=\"Total\"" else ""
            sb.append("    <Cell$styleAttr><Data ss:Type=\"String\">${escapeXml(raw)}</Data></Cell>\n")
        }
    }

    private fun escapeXml(s: String): String = buildString(s.length + 12) {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    // ==================== MULTI-PAGE ARABIC RTL PDF ====================

    fun writePdf(
        outputStream: OutputStream,
        table: ReportExportTable,
        company: AppGeneralSettings
    ) {
        val doc = PdfDocument()
        try {
        // A4 at 72 dpi (or landscape when many columns)
        val isWide = table.columns.size >= 7
        val pageWidth = if (isWide) 842 else 595
        val pageHeight = if (isWide) 595 else 842
        val margin = 28f
        val contentWidth = pageWidth - margin * 2f
        val footerTop = pageHeight - 28f
        val bodyBottomLimit = footerTop - 14f

        val totalWeight = table.columns.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
        // RTL: columns rendered from right to left
        val colRects = ArrayList<Pair<Float, Float>>(table.columns.size)
        var cursorRight = pageWidth - margin
        table.columns.forEach { col ->
            val w = (col.weight / totalWeight) * contentWidth
            val left = cursorRight - w
            colRects += left to cursorRight
            cursorRight = left
        }

        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F3D3E")
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            textSize = 8.5f
            textAlign = Paint.Align.RIGHT
        }
        val headerBgPaint = Paint().apply {
            color = Color.parseColor("#0F3D3E")
            style = Paint.Style.FILL
        }
        val altRowBgPaint = Paint().apply {
            color = Color.parseColor("#F8FAFC")
            style = Paint.Style.FILL
        }
        val totalBgPaint = Paint().apply {
            color = Color.parseColor("#E2E8F0")
            style = Paint.Style.FILL
        }
        val borderPaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 0.7f
        }
        val headerTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 8.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val cellTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 8f
        }
        val totalTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F3D3E")
            textSize = 8.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 8f
            textAlign = Paint.Align.CENTER
        }

        // Pre-render instruction list of pages first so we know total page count for "صفحة X من Y"
        val pagesData = mutableListOf<PdfPagePlan>()
        val firstPageStartY = measureHeaderHeight(table, company)
        val contPageStartY = 64f
        val rowPadV = 5f
        val headerRowH = 24f

        val allRows = mutableListOf<Pair<List<String>, Boolean>>()
        table.rows.forEach { allRows += it to false }
        table.totalsRow?.let { allRows += it to true }

        var rowIndex = 0
        var isFirstPage = true
        while (rowIndex < allRows.size || isFirstPage) {
            var y = (if (isFirstPage) firstPageStartY else contPageStartY) + headerRowH
            val pageRows = mutableListOf<Triple<List<String>, Boolean, Float>>()
            while (rowIndex < allRows.size) {
                val (row, isTot) = allRows[rowIndex]
                val h = measureRowHeight(row, colRects, if (isTot) totalTextPaint else cellTextPaint, rowPadV)
                if (y + h > bodyBottomLimit && pageRows.isNotEmpty()) {
                    break
                }
                pageRows += Triple(row, isTot, h)
                y += h
                rowIndex++
            }
            pagesData += PdfPagePlan(isFirstPage = isFirstPage, rows = pageRows)
            isFirstPage = false
        }

        val totalPages = pagesData.size.coerceAtLeast(1)
        val generatedAt = nowStamp()

        pagesData.forEachIndexed { idx, plan ->
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, idx + 1).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas
            var y = margin + 12f

            val rightEdge = pageWidth - margin
            if (plan.isFirstPage) {
                val companyName = company.companyName.ifBlank { "نظام البسيط المحاسبي والمخزني" }
                canvas.drawText(companyName, rightEdge, y, brandPaint)
                y += 14f
                val infoParts = listOfNotNull(
                    company.taxNumber.takeIf { it.isNotBlank() }?.let { "الرقم الضريبي: $it" },
                    company.companyPhone.takeIf { it.isNotBlank() }?.let { "هاتف: $it" },
                    company.companyAddress.takeIf { it.isNotBlank() }
                ).joinToString("  |  ")
                if (infoParts.isNotBlank()) {
                    canvas.drawText(infoParts, rightEdge, y, metaPaint)
                    y += 12f
                }
                canvas.drawLine(margin, y, rightEdge, y, borderPaint)
                y += 14f
                canvas.drawText(table.title, rightEdge, y, titlePaint)
                y += 12f
                val subLine = listOfNotNull(
                    table.filterSummary.takeIf { it.isNotBlank() },
                    "تاريخ الطباعة: $generatedAt"
                ).joinToString("  •  ")
                canvas.drawText(subLine, rightEdge, y, metaPaint)
                y += 10f

                if (table.summaryPairs.isNotEmpty()) {
                    val summaryLine = table.summaryPairs.take(6).joinToString("   |   ") { "${it.first}: ${it.second}" }
                    y += 8f
                    canvas.drawText(summaryLine, rightEdge, y, metaPaint)
                    y += 10f
                } else {
                    y += 6f
                }
            } else {
                canvas.drawText("${company.companyName.ifBlank { "نظام البسيط" }} — ${table.title}", rightEdge, y, titlePaint)
                y += 18f
            }

            // Table Header
            canvas.drawRect(margin, y, rightEdge, y + headerRowH, headerBgPaint)
            table.columns.forEachIndexed { cIdx, col ->
                val (cLeft, cRight) = colRects[cIdx]
                drawCellText(
                    canvas = canvas,
                    text = col.header,
                    left = cLeft + 4f,
                    right = cRight - 4f,
                    top = y + 4f,
                    paint = headerTextPaint,
                    alignRight = true
                )
            }
            y += headerRowH

            if (plan.rows.isEmpty()) {
                canvas.drawText("لا توجد بيانات مطابقة لنطاق التصفية المحدد", rightEdge - 8f, y + 18f, metaPaint)
            } else {
                plan.rows.forEachIndexed { rIdx, (row, isTot, rowH) ->
                    if (isTot) {
                        canvas.drawRect(margin, y, rightEdge, y + rowH, totalBgPaint)
                    } else if (rIdx % 2 == 1) {
                        canvas.drawRect(margin, y, rightEdge, y + rowH, altRowBgPaint)
                    }
                    val paint = if (isTot) totalTextPaint else cellTextPaint
                    table.columns.forEachIndexed { cIdx, col ->
                        val (cLeft, cRight) = colRects[cIdx]
                        val valStr = row.getOrElse(cIdx) { "" }
                        drawCellText(
                            canvas = canvas,
                            text = valStr,
                            left = cLeft + 4f,
                            right = cRight - 4f,
                            top = y + rowPadV,
                            paint = paint,
                            alignRight = !col.isNumeric
                        )
                    }
                    canvas.drawLine(margin, y + rowH, rightEdge, y + rowH, borderPaint)
                    y += rowH
                }
            }

            // Footer
            canvas.drawLine(margin, footerTop - 6f, rightEdge, footerTop - 6f, borderPaint)
            canvas.drawText(
                "صفحة ${idx + 1} من $totalPages",
                pageWidth / 2f,
                footerTop + 8f,
                footerPaint
            )
            doc.finishPage(page)
        }

        doc.writeTo(outputStream)
        outputStream.flush()
        } finally {
            runCatching { doc.close() }
        }
    }

    private data class PdfPagePlan(
        val isFirstPage: Boolean,
        val rows: List<Triple<List<String>, Boolean, Float>>
    )

    private fun measureHeaderHeight(table: ReportExportTable, company: AppGeneralSettings): Float {
        var h = 28f + 12f + 14f + 14f + 12f + 10f
        if (company.taxNumber.isNotBlank() || company.companyPhone.isNotBlank() || company.companyAddress.isNotBlank()) {
            h += 12f
        }
        if (table.summaryPairs.isNotEmpty()) h += 18f else h += 6f
        return h
    }

    private fun measureRowHeight(
        row: List<String>,
        colRects: List<Pair<Float, Float>>,
        paint: TextPaint,
        padV: Float
    ): Float {
        var maxH = 14f
        colRects.forEachIndexed { idx, (left, right) ->
            val width = (right - left - 8f).toInt().coerceAtLeast(16)
            val txt = row.getOrElse(idx) { "" }
            val layout = StaticLayout.Builder.obtain(txt, 0, txt.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(3)
                .build()
            if (layout.height.toFloat() > maxH) {
                maxH = layout.height.toFloat()
            }
        }
        return maxH + padV * 2f
    }

    private fun drawCellText(
        canvas: Canvas,
        text: String,
        left: Float,
        right: Float,
        top: Float,
        paint: TextPaint,
        alignRight: Boolean
    ) {
        val width = (right - left).toInt().coerceAtLeast(12)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(if (alignRight) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(3)
            .build()
        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
    }

    // ==================== REPORT DTO TO TABLE CONVERTERS ====================

    fun fromTrialBalance(r: TrialBalanceReportDto): ReportExportTable = ReportExportTable(
        title = "ميزان المراجعة",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("الرمز", 0.7f),
            ExportColumn("الحساب", 2.0f),
            ExportColumn("افتتاحي مدين", 1.0f, true),
            ExportColumn("افتتاحي دائن", 1.0f, true),
            ExportColumn("حركة مدين", 1.0f, true),
            ExportColumn("حركة دائن", 1.0f, true),
            ExportColumn("ختامي مدين", 1.0f, true),
            ExportColumn("ختامي دائن", 1.0f, true)
        ),
        rows = r.rows.map {
            listOf(
                it.code, it.name,
                fmtDec(it.openingDebitDecimal, it.openingDebit), fmtDec(it.openingCreditDecimal, it.openingCredit),
                fmtDec(it.periodDebitDecimal, it.periodDebit), fmtDec(it.periodCreditDecimal, it.periodCredit),
                fmtDec(it.closingDebitDecimal, it.closingDebit), fmtDec(it.closingCreditDecimal, it.closingCredit)
            )
        },
        totalsRow = listOf(
            "", "الإجمالي",
            fmtDec(r.totalOpeningDebitDecimal, r.totalOpeningDebit), fmtDec(r.totalOpeningCreditDecimal, r.totalOpeningCredit),
            fmtDec(r.totalPeriodDebitDecimal, r.totalPeriodDebit), fmtDec(r.totalPeriodCreditDecimal, r.totalPeriodCredit),
            fmtDec(r.totalClosingDebitDecimal, r.totalClosingDebit), fmtDec(r.totalClosingCreditDecimal, r.totalClosingCredit)
        ),
        summaryPairs = listOf(
            "حالة التوازن" to if (r.isBalanced) "متوازن" else "غير متوازن",
            "الفرق" to fmtDec(r.differenceDecimal, r.difference),
            "عدد الحسابات" to r.rows.size.toString()
        )
    )

    fun fromGeneralLedger(r: GeneralLedgerReportDto): ReportExportTable = ReportExportTable(
        title = "دفتر الأستاذ العام: ${r.account.code} - ${r.account.name}",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("القيد", 0.7f),
            ExportColumn("التاريخ", 1.0f),
            ExportColumn("البيان", 2.2f),
            ExportColumn("المصدر", 1.0f),
            ExportColumn("مدين", 0.9f, true),
            ExportColumn("دائن", 0.9f, true),
            ExportColumn("الرصيد الجاري", 1.0f, true)
        ),
        rows = r.rows.map {
            listOf(
                "#${it.entryNo}", it.date, it.description, it.sourceType,
                fmtDec(it.debitDecimal, it.debit), fmtDec(it.creditDecimal, it.credit), fmtDec(it.runningBalanceDecimal, it.runningBalance)
            )
        },
        totalsRow = listOf(
            "", "", "الإجمالي", "",
            fmtDec(r.totalDebitDecimal, r.totalDebit), fmtDec(r.totalCreditDecimal, r.totalCredit), fmtDec(r.closingBalanceDecimal, r.closingBalance)
        ),
        summaryPairs = listOf(
            "الرصيد الافتتاحي" to fmtDec(r.openingBalanceDecimal, r.openingBalance),
            "إجمالي مدين" to fmtDec(r.totalDebitDecimal, r.totalDebit),
            "إجمالي دائن" to fmtDec(r.totalCreditDecimal, r.totalCredit),
            "الرصيد الختامي" to fmtDec(r.closingBalanceDecimal, r.closingBalance)
        )
    )

    fun fromProfitAndLoss(r: ProfitAndLossReportDto): ReportExportTable {
        val rows = mutableListOf<List<String>>()
        fun addSection(secName: String, lines: List<StatementLineItemDto>) {
            lines.forEach {
                val comp = it.comparisonAmount?.let { ca -> fmtDec(it.comparisonAmountDecimal, ca) }
                    ?: it.comparisonAmountDecimal?.let { cd -> fmtDec(cd, 0.0) }
                    ?: "-"
                rows += listOf(secName, it.code, it.label, fmtDec(it.amountDecimal, it.amount), comp)
            }
        }
        addSection("الإيرادات", r.revenueLines)
        addSection("تكلفة المبيعات", r.cogsLines)
        addSection("المصاريف التشغيلية", r.operatingExpenseLines)
        addSection("إيرادات أخرى", r.otherIncomeLines)
        addSection("مصاريف أخرى", r.otherExpenseLines)
        return ReportExportTable(
            title = "قائمة الأرباح والخسائر",
            filterSummary = periodLine(r.fromDate, r.toDate),
            columns = listOf(
                ExportColumn("القسم", 1.2f),
                ExportColumn("الرمز", 0.7f),
                ExportColumn("البند", 2.0f),
                ExportColumn("الفترة الحالية", 1.1f, true),
                ExportColumn("فترة المقارنة", 1.1f, true)
            ),
            rows = rows,
            totalsRow = listOf("الصافي", "", "صافي الربح / الخسارة", fmtDec(r.netProfitDecimal, r.netProfit), ""),
            summaryPairs = listOf(
                "صافي المبيعات" to fmtDec(r.netSalesDecimal, r.netSales),
                "مجمل الربح" to fmtDec(r.grossProfitDecimal, r.grossProfit),
                "المصاريف التشغيلية" to fmtDec(r.operatingExpensesDecimal, r.operatingExpenses),
                "صافي الربح" to fmtDec(r.netProfitDecimal, r.netProfit)
            )
        )
    }

    fun fromBalanceSheet(r: BalanceSheetReportDto): ReportExportTable {
        val rows = mutableListOf<List<String>>()
        fun addSection(sec: String, list: List<StatementLineItemDto>) {
            list.forEach { rows += listOf(sec, it.code, it.label, fmtDec(it.amountDecimal, it.amount)) }
        }
        addSection("الأصول المتداولة", r.currentAssets)
        addSection("الأصول غير المتداولة", r.nonCurrentAssets)
        addSection("الالتزامات المتداولة", r.currentLiabilities)
        addSection("الالتزامات غير المتداولة", r.nonCurrentLiabilities)
        addSection("حقوق الملكية", r.equityLines)
        rows += listOf("حقوق الملكية", "", "أرباح الفترة المفتوحة", fmtDec(r.unclosedNetProfitDecimal, r.unclosedNetProfit))

        return ReportExportTable(
            title = "الميزانية العمومية",
            filterSummary = "كما في تاريخ: ${r.asOfDate}",
            columns = listOf(
                ExportColumn("القسم", 1.3f),
                ExportColumn("الرمز", 0.8f),
                ExportColumn("الحساب", 2.2f),
                ExportColumn("الرصيد", 1.2f, true)
            ),
            rows = rows,
            totalsRow = listOf("معادلة الميزانية", "", "الأصول / (الالتزامات + الملكية)", "${fmtDec(r.totalAssetsDecimal, r.totalAssets)} / ${fmtDec(r.totalLiabilitiesAndEquityDecimal, r.totalLiabilitiesAndEquity)}"),
            summaryPairs = listOf(
                "إجمالي الأصول" to fmtDec(r.totalAssetsDecimal, r.totalAssets),
                "إجمالي الالتزامات" to fmtDec(r.totalLiabilitiesDecimal, r.totalLiabilities),
                "إجمالي حقوق الملكية" to fmtDec(r.totalEquityDecimal, r.totalEquity),
                "التوازن المحاسبي" to if (r.isBalanced) "متوازنة" else "فرق ${fmtDec(r.equationDifferenceDecimal, r.equationDifference)}"
            )
        )
    }

    fun fromCashFlow(r: CashFlowReportDto): ReportExportTable = ReportExportTable(
        title = "تقرير التدفقات النقدية",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("النشاط", 1.1f),
            ExportColumn("البيان", 2.2f),
            ExportColumn("التدفقات الداخلة", 1.1f, true),
            ExportColumn("التدفقات الخارجة", 1.1f, true),
            ExportColumn("الصافي", 1.1f, true)
        ),
        rows = r.rows.map {
            listOf(it.activityType, it.label, fmtDec(it.inflowDecimal, it.inflow), fmtDec(it.outflowDecimal, it.outflow), fmtDec(it.netCashDecimal, it.netCash))
        },
        totalsRow = listOf("", "صافي التغير النقدي", fmtDec(r.totalInflowsDecimal, r.totalInflows), fmtDec(r.totalOutflowsDecimal, r.totalOutflows), fmtDec(r.netCashChangeDecimal, r.netCashChange)),
        summaryPairs = listOf(
            "الرصيد الافتتاحي للنقدية" to fmtDec(r.openingCashBalanceDecimal, r.openingCashBalance),
            "التدفق التشغيلي" to fmtDec(r.operatingNetDecimal, r.operatingNet),
            "صافي التغير النقدي" to fmtDec(r.netCashChangeDecimal, r.netCashChange),
            "الرصيد الختامي للنقدية" to fmtDec(r.closingCashBalanceDecimal, r.closingCashBalance)
        )
    )

    fun fromSalesReport(r: SalesReportDto): ReportExportTable = ReportExportTable(
        title = "تقرير المبيعات التفصيلي",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("رقم الفاتورة", 0.8f),
            ExportColumn("التاريخ", 1.0f),
            ExportColumn("العميل", 1.8f),
            ExportColumn("الدفع", 0.8f),
            ExportColumn("قبل الضريبة", 1.0f, true),
            ExportColumn("الضريبة", 0.9f, true),
            ExportColumn("الصافي", 1.0f, true),
            ExportColumn("المتبقي", 0.9f, true)
        ),
        rows = r.rows.map {
            listOf(
                "#${it.invoiceNo}", it.date, it.customerName, it.paymentType,
                fmtDec(it.taxableAmountDecimal, it.taxableAmount),
                fmtDec(it.taxAmountDecimal, it.taxAmount),
                fmtDec(it.netAmountDecimal, it.netAmount),
                fmtDec(it.outstandingAmountDecimal, it.outstandingAmount)
            )
        },
        totalsRow = listOf(
            "", "${r.totalInvoices} فاتورة", "الإجمالي", "",
            fmtDec(r.grossSalesDecimal, r.grossSales),
            fmtDec(r.totalTaxDecimal, r.totalTax),
            fmtDec(r.netSalesDecimal, r.netSales),
            fmtDec(r.outstandingReceivablesDecimal, r.outstandingReceivables)
        ),
        summaryPairs = listOf(
            "إجمالي المبيعات" to fmtDec(r.grossSalesDecimal, r.grossSales),
            "المرتجعات" to fmtDec(r.totalReturnsDecimal, r.totalReturns),
            "الضريبة" to fmtDec(r.totalTaxDecimal, r.totalTax),
            "صافي المبيعات" to fmtDec(r.netSalesDecimal, r.netSales)
        ),
        extraSheets = listOfNotNull(
            r.byCustomer.takeIf { it.isNotEmpty() }?.let { list ->
                ExportSheetData(
                    name = "حسب العميل",
                    columns = listOf(ExportColumn("العميل", 2f), ExportColumn("العدد", 0.8f, true), ExportColumn("الصافي", 1.2f, true), ExportColumn("المتبقي", 1.2f, true)),
                    rows = list.map { listOf(it.label, it.count.toString(), fmtDec(it.netAmountDecimal, it.netAmount), fmtDec(it.outstandingAmountDecimal, it.outstandingAmount)) }
                )
            }
        )
    )

    fun fromPurchaseReport(r: PurchaseReportDto): ReportExportTable = ReportExportTable(
        title = "تقرير المشتريات التفصيلي",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("رقم الفاتورة", 0.8f),
            ExportColumn("التاريخ", 1.0f),
            ExportColumn("المورد", 1.8f),
            ExportColumn("الدفع", 0.8f),
            ExportColumn("قبل الضريبة", 1.0f, true),
            ExportColumn("الضريبة", 0.9f, true),
            ExportColumn("الصافي", 1.0f, true),
            ExportColumn("المتبقي", 0.9f, true)
        ),
        rows = r.rows.map {
            listOf(
                "#${it.invoiceNo}", it.date, it.supplierName, it.paymentType,
                fmtDec(it.taxableAmountDecimal, it.taxableAmount),
                fmtDec(it.taxAmountDecimal, it.taxAmount),
                fmtDec(it.netAmountDecimal, it.netAmount),
                fmtDec(it.outstandingAmountDecimal, it.outstandingAmount)
            )
        },
        totalsRow = listOf(
            "", "${r.totalInvoices} فاتورة", "الإجمالي", "",
            fmtDec(r.grossPurchasesDecimal, r.grossPurchases),
            fmtDec(r.totalTaxDecimal, r.totalTax),
            fmtDec(r.netPurchasesDecimal, r.netPurchases),
            fmtDec(r.outstandingPayablesDecimal, r.outstandingPayables)
        ),
        summaryPairs = listOf(
            "إجمالي المشتريات" to fmtDec(r.grossPurchasesDecimal, r.grossPurchases),
            "المرتجعات" to fmtDec(r.totalReturnsDecimal, r.totalReturns),
            "ضريبة المدخلات" to fmtDec(r.totalTaxDecimal, r.totalTax),
            "صافي المشتريات" to fmtDec(r.netPurchasesDecimal, r.netPurchases)
        )
    )

    fun fromPartnerStatement(r: PartnerStatementReportDto): ReportExportTable = ReportExportTable(
        title = "كشف حساب ${if (r.partnerType == "customer") "عميل" else "مورد"}: ${r.partnerName}",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("التاريخ", 1.0f),
            ExportColumn("النوع", 1.1f),
            ExportColumn("رقم المستند", 0.8f),
            ExportColumn("البيان", 2.0f),
            ExportColumn("مدين", 0.9f, true),
            ExportColumn("دائن", 0.9f, true),
            ExportColumn("الرصيد", 1.0f, true)
        ),
        rows = r.lines.map {
            listOf(
                it.date, it.sourceType, it.documentNo?.let { n -> "#$n" } ?: "-", it.description,
                fmtDec(it.debitDecimal, it.debit), fmtDec(it.creditDecimal, it.credit), fmtDec(it.runningBalanceDecimal, it.runningBalance)
            )
        },
        totalsRow = listOf("", "", "", "الإجمالي", fmtDec(r.totalDebitDecimal, r.totalDebit), fmtDec(r.totalCreditDecimal, r.totalCredit), fmtDec(r.closingBalanceDecimal, r.closingBalance)),
        summaryPairs = listOf(
            "الرصيد الافتتاحي" to fmtDec(r.openingBalanceDecimal, r.openingBalance),
            "الفواتير" to fmtDec(r.totalInvoicesDecimal, r.totalInvoices),
            "السندات" to fmtDec(r.totalReceiptsOrPaymentsDecimal, r.totalReceiptsOrPayments),
            "الرصيد الختامي" to fmtDec(r.closingBalanceDecimal, r.closingBalance)
        )
    )

    fun fromExpenseReport(r: ExpenseReportDto): ReportExportTable = ReportExportTable(
        title = "تقرير المصروفات",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("رقم السند", 0.8f),
            ExportColumn("التاريخ", 1.0f),
            ExportColumn("حساب المصروف", 1.7f),
            ExportColumn("المستفيد", 1.4f),
            ExportColumn("قبل الضريبة", 1.0f, true),
            ExportColumn("الضريبة", 0.9f, true),
            ExportColumn("الإجمالي", 1.0f, true)
        ),
        rows = r.rows.map {
            listOf(
                "#${it.no}", it.date, it.expenseAccountName, it.payeeName ?: "-",
                fmtDec(it.taxableAmountDecimal, it.taxableAmount),
                fmtDec(it.taxAmountDecimal, it.taxAmount),
                fmtDec(it.netAmountDecimal, it.netAmount)
            )
        },
        totalsRow = listOf(
            "", "${r.totalCount} مصروف", "الإجمالي", "",
            fmtDec(r.totalAmountBeforeTaxDecimal, r.totalAmountBeforeTax),
            fmtDec(r.totalTaxDecimal, r.totalTax),
            fmtDec(r.totalExpensesDecimal, r.totalExpenses)
        ),
        summaryPairs = listOf(
            "عدد السندات" to r.totalCount.toString(),
            "المبلغ قبل الضريبة" to fmtDec(r.totalAmountBeforeTaxDecimal, r.totalAmountBeforeTax),
            "الضريبة" to fmtDec(r.totalTaxDecimal, r.totalTax),
            "إجمالي المصروفات" to fmtDec(r.totalExpensesDecimal, r.totalExpenses)
        )
    )

    fun fromInventoryReport(r: InventoryReportDto): ReportExportTable = ReportExportTable(
        title = "تقرير تقييم وحركة المخزون",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("المنتج", 2.0f),
            ExportColumn("المستودع", 1.4f),
            ExportColumn("الكمية", 0.9f, true),
            ExportColumn("متوسط التكلفة", 1.0f, true),
            ExportColumn("إجمالي القيمة", 1.1f, true)
        ),
        rows = r.stockBalances.map {
            listOf(it.productName, it.warehouseName, fmtQty(it.quantityBase), fmtDec(it.avgCostBaseDecimal, it.avgCostBase), fmtDec(it.totalValueDecimal, it.totalValue))
        },
        totalsRow = listOf("الإجمالي", "", fmtQty(r.totalQuantityBase), "", fmtDec(r.totalValuationDecimal, r.totalValuation)),
        summaryPairs = listOf(
            "إجمالي التقييم" to fmtDec(r.totalValuationDecimal, r.totalValuation),
            "رصيد الأستاذ العام" to fmtDec(r.inventoryGlBalanceDecimal, r.inventoryGlBalance),
            "حالة المطابقة" to if (r.isGlReconciled) "متطابق" else "فرق ${fmtDec(r.glVarianceDecimal, r.glVariance)}",
            "نواقص المخزون" to r.lowStockCount.toString()
        )
    )

    fun fromTaxReport(r: TaxReportDto): ReportExportTable = ReportExportTable(
        title = "تقرير الإقرار الضريبي",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("المستند", 1.1f),
            ExportColumn("الرقم", 0.7f),
            ExportColumn("التاريخ", 0.95f),
            ExportColumn("الطرف", 1.5f),
            ExportColumn("رمز الضريبة", 0.8f),
            ExportColumn("النسبة %", 0.7f, true),
            ExportColumn("الخاضع", 1.0f, true),
            ExportColumn("الضريبة", 0.9f, true)
        ),
        rows = r.documents.map {
            listOf(
                it.sourceType, "#${it.documentNo}", it.date, it.partnerOrPayee, it.taxCode,
                fmtRatePct(it.taxRateDecimal, it.taxRate), fmtDec(it.taxableAmountDecimal, it.taxableAmount), fmtDec(it.taxAmountDecimal, it.taxAmount)
            )
        },
        totalsRow = listOf(
            "ملخص الضريبة", "", "", "صافي المخرجات / صافي المستحق", "", "",
            fmtDec(r.netOutputTaxDecimal, r.netOutputTax), fmtDec(r.netTaxPayableDecimal, r.netTaxPayable)
        ),
        summaryPairs = listOf(
            "صافي ضريبة المخرجات" to fmtDec(r.netOutputTaxDecimal, r.netOutputTax),
            "صافي ضريبة المدخلات المستردة" to fmtDec(r.netRecoverableInputTaxDecimal, r.netRecoverableInputTax),
            "تسويات ضريبية يدوية" to fmtDec(r.manualTaxAdjustmentsDecimal, r.manualTaxAdjustments),
            "صافي الضريبة المستحقة" to fmtDec(r.netTaxPayableDecimal, r.netTaxPayable),
            "المبيعات المعفاة" to fmtDec(r.exemptSalesTotalDecimal, r.exemptSalesTotal)
        ),
        extraSheets = listOfNotNull(
            r.byRate.takeIf { it.isNotEmpty() }?.let { rates ->
                ExportSheetData(
                    name = "حسب فئة الضريبة",
                    columns = listOf(
                        ExportColumn("الرمز", 0.8f),
                        ExportColumn("الاسم", 1.5f),
                        ExportColumn("النسبة %", 0.8f, true),
                        ExportColumn("ضريبة المخرجات", 1.1f, true),
                        ExportColumn("ضريبة المدخلات", 1.1f, true),
                        ExportColumn("الصافي", 1.1f, true)
                    ),
                    rows = rates.map {
                        listOf(
                            it.taxCode, it.taxName, fmtRatePct(it.taxRateDecimal, it.taxRate),
                            fmtDec(it.outputTaxAmountDecimal, it.outputTaxAmount),
                            fmtDec(it.inputTaxAmountDecimal, it.inputTaxAmount),
                            fmtDec(it.netTaxAmountDecimal, it.netTaxAmount)
                        )
                    }
                )
            },
            r.byPeriod.takeIf { it.isNotEmpty() }?.let { periods ->
                ExportSheetData(
                    name = "حسب الفترة",
                    columns = listOf(
                        ExportColumn("الفترة", 1.2f),
                        ExportColumn("مبيعات خاضعة", 1.1f, true),
                        ExportColumn("ضريبة المخرجات", 1.1f, true),
                        ExportColumn("مشتريات خاضعة", 1.1f, true),
                        ExportColumn("ضريبة المدخلات", 1.1f, true),
                        ExportColumn("صافي المستحق", 1.1f, true)
                    ),
                    rows = periods.map {
                        listOf(
                            it.periodLabel,
                            fmtDec(it.salesTaxableDecimal, it.salesTaxable),
                            fmtDec(it.outputTaxDecimal, it.outputTax),
                            fmtDec(it.purchaseTaxableDecimal, it.purchaseTaxable),
                            fmtDec(it.inputTaxDecimal, it.inputTax),
                            fmtDec(it.netTaxPayableDecimal, it.netTaxPayable)
                        )
                    }
                )
            },
            r.byAccount.takeIf { it.isNotEmpty() }?.let { accounts ->
                ExportSheetData(
                    name = "حسب الحساب الضريبي",
                    columns = listOf(
                        ExportColumn("الرمز", 0.8f),
                        ExportColumn("اسم الحساب", 1.6f),
                        ExportColumn("الجانب", 0.8f),
                        ExportColumn("إجمالي الضريبة", 1.0f, true),
                        ExportColumn("تخفيض المرتجعات", 1.0f, true),
                        ExportColumn("تسويات يدوية", 1.0f, true),
                        ExportColumn("الصافي", 1.0f, true)
                    ),
                    rows = accounts.map {
                        listOf(
                            it.accountCode,
                            it.accountName,
                            if (it.isOutputSide) "مخرجات" else "مدخلات",
                            fmtDec(it.grossTaxAmountDecimal, it.grossTaxAmount),
                            fmtDec(it.returnTaxReductionDecimal, it.returnTaxReduction),
                            fmtDec(it.manualAdjustmentsDecimal, it.manualAdjustments),
                            fmtDec(it.netAccountTaxDecimal, it.netAccountTax)
                        )
                    }
                )
            }
        )
    )

    fun fromTaxReconciliation(r: TaxReconciliationReportDto): ReportExportTable = ReportExportTable(
        title = "تقرير مطابقة الضريبة الرباعية",
        filterSummary = periodLine(r.fromDate, r.toDate),
        columns = listOf(
            ExportColumn("الرمز", 0.7f),
            ExportColumn("الحساب الضريبي", 1.5f),
            ExportColumn("لقطات الفواتير", 0.9f, true),
            ExportColumn("قيود اليومية", 0.9f, true),
            ExportColumn("حركة الأستاذ", 0.9f, true),
            ExportColumn("التقرير الضريبي", 0.9f, true),
            ExportColumn("افتتاحي الأستاذ", 0.9f, true),
            ExportColumn("ختامي الأستاذ", 0.9f, true),
            ExportColumn("الحالة", 0.8f)
        ),
        rows = r.accountChecks.map {
            listOf(
                it.accountCode, it.accountName,
                fmtDec(it.invoiceSnapshotTotalDecimal, it.invoiceSnapshotTotal),
                fmtDec(it.journalTaxLinesTotalDecimal, it.journalTaxLinesTotal),
                fmtDec(it.glLedgerBalanceDecimal, it.glLedgerBalance),
                fmtDec(it.reportTaxTotalDecimal, it.reportTaxTotal),
                fmtDec(it.glOpeningBalanceDecimal, it.glOpeningBalance),
                fmtDec(it.glClosingBalanceDecimal, it.glClosingBalance),
                if (it.isReconciled) "متطابق" else "يوجد فرق"
            )
        },
        totalsRow = listOf(
            "", "صافي الضريبة المستحقة",
            fmtDec(r.netSnapshotPayableDecimal, r.netSnapshotPayable),
            fmtDec(r.netJournalPayableDecimal, r.netJournalPayable),
            fmtDec(r.netGlPayableDecimal, r.netGlPayable),
            fmtDec(r.netReportPayableDecimal, r.netReportPayable),
            fmtDec(r.glOpeningNetPayableDecimal, r.glOpeningNetPayable),
            fmtDec(r.glClosingNetPayableDecimal, r.glClosingNetPayable),
            if (r.isFullyReconciled) "متطابق" else "فرق"
        ),
        summaryPairs = listOf(
            "الحالة الكلية للمطابقة" to if (r.isFullyReconciled) "متطابقة تماماً" else "توجد فروقات",
            "صافي ضريبة المخرجات (الأستاذ)" to fmtDec(r.outputTaxGlBalanceDecimal, r.outputTaxGlBalance),
            "صافي ضريبة المدخلات (الأستاذ)" to fmtDec(r.inputTaxGlBalanceDecimal, r.inputTaxGlBalance),
            "تسويات يدوية على حسابات الضريبة" to fmtDec(r.manualTaxAdjustmentsDecimal, r.manualTaxAdjustments),
            "فحص رصيد الأستاذ المحفوظ" to when (r.glBalanceCheckStatus) {
                "APPLIED" -> "مفعّل ومنطبق"
                "SKIPPED_PARTIAL_OR_BRANCH_FILTER" -> "متخطى (${r.glBalanceSkippedReason ?: "نطاق جزئي/فرعي"})"
                else -> "غير متاح محلياً (${r.glBalanceSkippedReason ?: "UNSUPPORTED_LOCAL_MODE"})"
            },
            "تشخيص دقة الفروع" to if (r.hasBranchResolutionIssues) {
                "غير محدد ${r.unresolvableBranchCount} (${fmtDec(r.unresolvableTaxTotalDecimal, r.unresolvableTaxTotal)}) • تضارب ${r.branchConflictCount} (${fmtDec(r.branchConflictTaxTotalDecimal, r.branchConflictTaxTotal)}) • سلاسل عكسية ${r.brokenReversalCount} (${fmtDec(r.brokenReversalTaxTotalDecimal, r.brokenReversalTaxTotal)})"
            } else {
                "سليم"
            },
            "عدد الفروقات المكتشفة" to r.discrepancies.size.toString()
        ),
        extraSheets = listOfNotNull(
            r.discrepancies.takeIf { it.isNotEmpty() }?.let { diffs ->
                ExportSheetData(
                    name = "الفروقات المكتشفة",
                    columns = listOf(
                        ExportColumn("الخطورة", 0.7f),
                        ExportColumn("النوع", 1.1f),
                        ExportColumn("رقم المستند", 0.8f),
                        ExportColumn("التاريخ", 0.9f),
                        ExportColumn("الوصف", 2.2f),
                        ExportColumn("المتوقع", 0.9f, true),
                        ExportColumn("المسجل", 0.9f, true),
                        ExportColumn("الفرق", 0.9f, true)
                    ),
                    rows = diffs.map { d ->
                        listOf(
                            d.severity,
                            d.sourceType,
                            d.documentNo?.let { "#$it" } ?: "-",
                            d.date,
                            d.description,
                            fmtDec(d.expectedAmountDecimal, d.expectedAmount),
                            fmtDec(d.recordedAmountDecimal, d.recordedAmount),
                            fmtDec(d.differenceDecimal, d.difference)
                        )
                    }
                )
            }
        )
    )
}
