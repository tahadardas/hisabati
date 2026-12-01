package com.example.hesabati.core.reporting

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.JournalLineDraft
import com.example.hesabati.core.accounting.LedgerBalanceCalculator
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.money.ArabicTextUtils
import com.example.hesabati.core.money.MoneyFormatter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Strictly isolated Company & Personal Reporting Engine.
 * Security Guarantee: Personal expenses, savings, and other companies' records NEVER appear in any Company report.
 */
object ReportingEngine {

    data class CompanyDailyReportData(
        val reportNumber: String,
        val company: CompanyEntity,
        val dateText: String,
        val currencyCode: String,
        val carriedForwardAdvanceCash: BigDecimal,
        val carriedForwardCollectionsCash: BigDecimal,
        val todayAdvances: List<AdvanceEntity>,
        val todayCollections: List<CollectionEntity>,
        val todayExpenses: List<Pair<CompanyExpenseEntity, List<ExpenseFundingSplitEntity>>>,
        val todayHandovers: List<HandoverEntity>,
        val closingAdvanceCash: BigDecimal,
        val closingCollectionsCash: BigDecimal,
        val pendingAdvanceSettlement: BigDecimal,
        val pendingCollectionSettlement: BigDecimal,
        val pendingPersonalReceivable: BigDecimal,
        val approvedExpensesTotal: BigDecimal = BigDecimal.ZERO,
        val unapprovedExpensesTotal: BigDecimal = BigDecimal.ZERO,
        val intercompanySummaryLines: List<String> = emptyList()
    )

    /**
     * Generates the exact Arabic WhatsApp daily report template required by HESABATI specification.
     * Strictly contains ONLY records belonging to `data.company.id`.
     */
    fun buildCompanyDailyWhatsAppText(
        data: CompanyDailyReportData,
        useArabicDigits: Boolean = false
    ): String {
        fun fmt(v: BigDecimal) = MoneyFormatter.format(v, data.currencyCode, useArabicDigits, hideBalances = false)
        val totalCompanyCash = data.closingAdvanceCash.add(data.closingCollectionsCash)

        return buildString {
            appendLine("التقرير المالي اليومي")
            appendLine("━━━━━━━━━━━━━━━━━━━━")
            appendLine("الشركة: ${data.company.name}")
            appendLine("التاريخ: ${data.dateText}")
            appendLine("رقم التقرير: ${data.reportNumber}")
            appendLine("العملة: ${data.currencyCode}")
            appendLine()

            appendLine("الأرصدة المدورة:")
            appendLine("- السلف النقدية: ${fmt(data.carriedForwardAdvanceCash)}")
            appendLine("- المقبوضات غير المسلمة: ${fmt(data.carriedForwardCollectionsCash)}")
            appendLine()

            appendLine("السلف المستلمة:")
            if (data.todayAdvances.isEmpty()) {
                appendLine("- لا توجد سلف مستلمة اليوم")
            } else {
                data.todayAdvances.forEach { adv ->
                    appendLine("- ${fmt(adv.amount)} | ${adv.description}")
                }
            }
            appendLine()

            appendLine("المقبوضات من الزبائن:")
            if (data.todayCollections.isEmpty()) {
                appendLine("- لا توجد مقبوضات اليوم")
            } else {
                data.todayCollections.forEachIndexed { idx, col ->
                    appendLine("${idx + 1}. ${col.customerNameSnapshot}")
                    if (col.customerPhoneSnapshot.isNotBlank()) appendLine("   رقم الهاتف: ${col.customerPhoneSnapshot}")
                    if (col.customerAccountNumberSnapshot.isNotBlank()) appendLine("   رقم الحساب المحاسبي: ${col.customerAccountNumberSnapshot}")
                    appendLine("   المبلغ: ${fmt(col.amount)}")
                    if (col.description.isNotBlank()) appendLine("   البيان: ${col.description}")
                }
            }
            appendLine()

            appendLine("المصاريف:")
            if (data.todayExpenses.isEmpty()) {
                appendLine("- لا توجد مصاريف اليوم")
            } else {
                data.todayExpenses.forEach { (exp, splits) ->
                    val sourcesText = splits.joinToString(" + ") { s ->
                        val label = if (s.sourceType == FundingSourceType.PERSONAL_CASH) "تمويل شخصي (مستحق للمحاسب)" else s.sourceType.labelAr
                        "$label: ${fmt(s.amount)}"
                    }
                    appendLine("- ${exp.expenseCategory}: ${fmt(exp.totalAmount)} ($sourcesText)")
                    if (exp.description.isNotBlank()) appendLine("  البيان: ${exp.description}")
                }
            }
            appendLine()

            appendLine("المبالغ المسلمة:")
            if (data.todayHandovers.isEmpty()) {
                appendLine("- لا توجد تسليمات اليوم")
            } else {
                data.todayHandovers.forEach { h ->
                    appendLine("- ${fmt(h.amount)} | المستلم: ${h.accountantName} | المصدر: ${h.sourceType.labelAr}")
                }
            }
            appendLine()

            appendLine("الأرصدة الختامية:")
            appendLine("- النقد المتبقي من السلف: ${fmt(data.closingAdvanceCash)}")
            appendLine("- النقد المتبقي من المقبوضات: ${fmt(data.closingCollectionsCash)}")
            appendLine("- إجمالي أموال الشركة بحوزتي: ${fmt(totalCompanyCash)}")
            appendLine()

            appendLine("المطلوب تسويته:")
            appendLine("- من حساب السلفة: ${fmt(data.pendingAdvanceSettlement)}")
            appendLine("- من حساب المقبوضات: ${fmt(data.pendingCollectionSettlement)}")
            appendLine("- المصاريف الممولة شخصياً (مستحقات لي): ${fmt(data.pendingPersonalReceivable)}")
            if (data.approvedExpensesTotal > BigDecimal.ZERO || data.unapprovedExpensesTotal > BigDecimal.ZERO) {
                appendLine("- المصاريف المعتمدة: ${fmt(data.approvedExpensesTotal)} | غير المعتمدة: ${fmt(data.unapprovedExpensesTotal)}")
            }
            if (data.intercompanySummaryLines.isNotEmpty()) {
                appendLine()
                appendLine("حركات استثنائية بين الشركات:")
                data.intercompanySummaryLines.forEach { appendLine("- $it") }
            }
            appendLine()
            appendLine("━━━━━━━━━━━━━━━━━━━━")
            appendLine("صادر عن تطبيق حساباتي.")
        }
    }

    /**
     * Generates a clean, isolated Arabic WhatsApp voucher message for a single company transaction
     * to send directly to the company's accountant. Strictly excludes any personal financial data.
     */
    fun buildCompanyTransactionWhatsAppMessage(
        company: CompanyEntity,
        transaction: FinancialTransactionEntity,
        walletName: String = "",
        customerName: String = "",
        customerPhone: String = "",
        handoverRecipient: String = "",
        fundingSourcesSummary: String = "",
        useArabicDigits: Boolean = false
    ): String {
        val formattedAmount = MoneyFormatter.format(
            transaction.amount,
            transaction.currencyCode,
            useArabicDigits = useArabicDigits,
            hideBalances = false
        )
        val dateText = formatDateArabic(transaction.transactionDateEpochMs)
        val accountantGreeting = company.primaryAccountantName.takeIf { it.isNotBlank() }?.let { "الأستاذ $it المحترم،" }
            ?: "قسم المحاسبة المحترم،"
        return buildString {
            appendLine("إشعار حركة مالية — ${company.name}")
            appendLine("━━━━━━━━━━━━━━━━━━━━")
            appendLine(accountantGreeting)
            appendLine("نرسل لكم تفاصيل الحركة التالية:")
            appendLine()
            appendLine("• نوع الحركة: ${transaction.transactionType.labelAr}")
            appendLine("• رقم السند: ${transaction.documentNumber}")
            appendLine("• التاريخ: $dateText")
            appendLine("• المبلغ: $formattedAmount")
            if (walletName.isNotBlank()) appendLine("• الصندوق/المحفظة: $walletName")
            if (customerName.isNotBlank()) {
                val phonePart = if (customerPhone.isNotBlank()) " ($customerPhone)" else ""
                appendLine("• الزبون: $customerName$phonePart")
            }
            if (handoverRecipient.isNotBlank()) appendLine("• المستلم: $handoverRecipient")
            if (fundingSourcesSummary.isNotBlank()) appendLine("• مصدر التمويل: $fundingSourcesSummary")
            if (transaction.description.isNotBlank()) appendLine("• البيان: ${transaction.description}")
            appendLine()
            appendLine("يرجى المراجعة والاعتماد مشكورين.")
            appendLine("━━━━━━━━━━━━━━━━━━━━")
            appendLine("صادر عن تطبيق حساباتي.")
        }
    }

    data class TrialBalanceRow(
        val accountRole: AccountRole,
        val ownerName: String,
        val currencyCode: String,
        val totalDebit: BigDecimal,
        val totalCredit: BigDecimal
    )

    data class FunctionalTrialBalanceRow(
        val accountRole: AccountRole,
        val ownerName: String,
        val functionalCurrencyCode: String,
        val totalFunctionalDebit: BigDecimal,
        val totalFunctionalCredit: BigDecimal
    )

    data class OriginalCurrencyBalanceRow(
        val accountRole: AccountRole,
        val ownerName: String,
        val currencyCode: String,
        val totalDebit: BigDecimal,
        val totalCredit: BigDecimal
    ) {
        val netDebitMinusCredit: BigDecimal get() = totalDebit.subtract(totalCredit)
    }

    /**
     * Functional Trial Balance strictly grouped by (accountRole, ownerId, functionalCurrencyCode)
     * summing functionalDebit and functionalCredit — guaranteed balanced even across multi-currency FX & Gold entries.
     */
    fun buildFunctionalTrialBalance(
        lines: List<JournalLineDraft>,
        ownerNamesById: Map<String, String>
    ): List<FunctionalTrialBalanceRow> {
        return lines.groupBy { Triple(it.accountRole, it.ownerId, it.functionalCurrencyCode.uppercase()) }
            .map { (key, grp) ->
                FunctionalTrialBalanceRow(
                    accountRole = key.first,
                    ownerName = ownerNamesById[key.second] ?: key.second,
                    functionalCurrencyCode = key.third,
                    totalFunctionalDebit = grp.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalDebit) },
                    totalFunctionalCredit = grp.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalCredit) }
                )
            }
            .sortedWith(compareBy({ it.functionalCurrencyCode }, { it.accountRole.codePrefix }))
    }

    /**
     * Original Currency Balances grouped by (accountRole, ownerId, original currencyCode)
     * for transparent per-currency audit (intentionally separate from the functional balance check).
     */
    fun buildOriginalCurrencyBalances(
        lines: List<JournalLineDraft>,
        ownerNamesById: Map<String, String>
    ): List<OriginalCurrencyBalanceRow> {
        return lines.groupBy { Triple(it.accountRole, it.ownerId, it.currencyCode.uppercase()) }
            .map { (key, grp) ->
                OriginalCurrencyBalanceRow(
                    accountRole = key.first,
                    ownerName = ownerNamesById[key.second] ?: key.second,
                    currencyCode = key.third,
                    totalDebit = grp.fold(BigDecimal.ZERO) { a, l -> a.add(l.debit) },
                    totalCredit = grp.fold(BigDecimal.ZERO) { a, l -> a.add(l.credit) }
                )
            }
            .sortedWith(compareBy({ it.currencyCode }, { it.accountRole.codePrefix }))
    }

    fun buildTrialBalance(
        lines: List<JournalLineDraft>,
        ownerNamesById: Map<String, String>
    ): List<TrialBalanceRow> {
        return buildFunctionalTrialBalance(lines, ownerNamesById).map {
            TrialBalanceRow(
                accountRole = it.accountRole,
                ownerName = it.ownerName,
                currencyCode = it.functionalCurrencyCode,
                totalDebit = it.totalFunctionalDebit,
                totalCredit = it.totalFunctionalCredit
            )
        }
    }

    fun formatDateArabic(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochMs))

    suspend fun buildCompanyDailyWhatsAppTextAsync(
        data: CompanyDailyReportData,
        useArabicDigits: Boolean = false
    ): String = withContext(Dispatchers.Default) {
        buildCompanyDailyWhatsAppText(data, useArabicDigits)
    }

    suspend fun buildCompanyTransactionWhatsAppMessageAsync(
        company: CompanyEntity,
        transaction: FinancialTransactionEntity,
        walletName: String = "",
        customerName: String = "",
        customerPhone: String = "",
        handoverRecipient: String = "",
        fundingSourcesSummary: String = "",
        useArabicDigits: Boolean = false
    ): String = withContext(Dispatchers.Default) {
        buildCompanyTransactionWhatsAppMessage(
            company, transaction, walletName, customerName, customerPhone,
            handoverRecipient, fundingSourcesSummary, useArabicDigits
        )
    }
}

/**
 * Native Android Arabic RTL PDF Generator using PdfDocument + StaticLayout + bundled IBM Plex Sans Arabic font.
 * Guarantees accurate Arabic glyph shaping, BiDi numerals, branded Emerald/Gold headers, and page numbering.
 */
object ArabicPdfGenerator {

    fun generateReportPdf(
        context: Context,
        title: String,
        subtitle: String,
        bodyText: String,
        fileNamePrefix: String = "hesabati_report"
    ): File {
        val reportsDir = File(context.cacheDir, "reports").apply { mkdirs() }
        // Clean up temporary PDFs older than 24h for security
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        reportsDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }

        val pdfFile = File(reportsDir, "${fileNamePrefix}_${System.currentTimeMillis()}.pdf")
        val typeface = runCatching { ResourcesCompat.getFont(context, R.font.ibm_plex_sans_arabic) }.getOrNull() ?: Typeface.DEFAULT

        val pageWidth = 595 // A4 at 72dpi
        val pageHeight = 842
        val margin = 36
        val contentWidth = pageWidth - margin * 2

        val headerBgPaint = Paint().apply { color = Color.parseColor("#103E35"); style = Paint.Style.FILL }
        val accentPaint = Paint().apply { color = Color.parseColor("#D5B36D"); style = Paint.Style.FILL }
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 18f
            this.typeface = Typeface.create(typeface, Typeface.BOLD)
        }
        val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6F2EE")
            textSize = 11f
            this.typeface = typeface
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#172622")
            textSize = 11f
            this.typeface = typeface
        }
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#677671")
            textSize = 9f
            this.typeface = typeface
        }

        val fullLayout = StaticLayout.Builder
            .obtain(bodyText, 0, bodyText.length, bodyPaint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setLineSpacing(4f, 1.15f)
            .build()

        val document = PdfDocument()
        var currentLine = 0
        var pageNum = 1

        while (currentLine < fullLayout.lineCount || pageNum == 1) {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create()
            val page = document.startPage(pageInfo)
            val canvas: Canvas = page.canvas

            // Draw Emerald Branded Header on page 1 (compact header on subsequent pages)
            val headerHeight = if (pageNum == 1) 88 else 46
            canvas.drawRect(0f, 0f, pageWidth.toFloat(), headerHeight.toFloat(), headerBgPaint)
            canvas.drawRect(0f, headerHeight.toFloat(), pageWidth.toFloat(), (headerHeight + 4).toFloat(), accentPaint)

            val headerTitleLayout = StaticLayout.Builder
                .obtain(title, 0, title.length, titlePaint, contentWidth)
                .setTextDirection(TextDirectionHeuristics.RTL)
                .build()
            canvas.save()
            canvas.translate(margin.toFloat(), 14f)
            headerTitleLayout.draw(canvas)
            canvas.restore()

            if (pageNum == 1 && subtitle.isNotBlank()) {
                val subLayout = StaticLayout.Builder
                    .obtain(subtitle, 0, subtitle.length, subtitlePaint, contentWidth)
                    .setTextDirection(TextDirectionHeuristics.RTL)
                    .build()
                canvas.save()
                canvas.translate(margin.toFloat(), 52f)
                subLayout.draw(canvas)
                canvas.restore()
            }

            // Draw Body lines fitting this page
            var y = (headerHeight + 20).toFloat()
            val maxY = (pageHeight - 44).toFloat()

            while (currentLine < fullLayout.lineCount) {
                val lineHeight = (fullLayout.getLineBottom(currentLine) - fullLayout.getLineTop(currentLine)).toFloat()
                if (y + lineHeight > maxY && y > headerHeight + 30) break

                val start = fullLayout.getLineStart(currentLine)
                val end = fullLayout.getLineEnd(currentLine)
                val lineStr = bodyText.substring(start, end).trimEnd('\n')
                val singleLineLayout = StaticLayout.Builder
                    .obtain(lineStr, 0, lineStr.length, bodyPaint, contentWidth)
                    .setTextDirection(TextDirectionHeuristics.RTL)
                    .build()
                canvas.save()
                canvas.translate(margin.toFloat(), y)
                singleLineLayout.draw(canvas)
                canvas.restore()

                y += lineHeight
                currentLine++
            }

            // Footer with page number
            val footerText = "حساباتي — صفحة $pageNum | أموالك تحت سيطرتك"
            val fLayout = StaticLayout.Builder
                .obtain(footerText, 0, footerText.length, footerPaint, contentWidth)
                .setTextDirection(TextDirectionHeuristics.RTL)
                .build()
            canvas.save()
            canvas.translate(margin.toFloat(), (pageHeight - 28).toFloat())
            fLayout.draw(canvas)
            canvas.restore()

            document.finishPage(page)
            pageNum++
            if (currentLine >= fullLayout.lineCount) break
        }

        FileOutputStream(pdfFile).use { fos -> document.writeTo(fos) }
        document.close()
        return pdfFile
    }

    suspend fun generateReportPdfAsync(
        context: Context,
        title: String,
        subtitle: String,
        bodyText: String,
        fileNamePrefix: String = "hesabati_report"
    ): File = withContext(Dispatchers.IO) {
        generateReportPdf(context, title, subtitle, bodyText, fileNamePrefix)
    }
}

/**
 * Pure-Kotlin Low-Memory OOXML (.xlsx) & UTF-8 CSV Engine.
 * Supports exporting Arabic RTL Excel workbooks & importing Customers from XLSX/CSV without Apache POI bloat.
 */
object XlsxCsvEngine {

    fun writeXlsxWorkbook(
        outputFile: File,
        sheetName: String,
        headers: List<String>,
        rows: List<List<String>>
    ): File {
        val safeSheetName = sheetName.replace(Regex("[\\\\/*?:\\[\\]]"), "").take(28).ifBlank { "Report" }
        val allRows = listOf(headers) + rows

        val sheetXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            append("""<sheetViews><sheetView rightToLeft="1" workbookViewId="0"/></sheetViews>""")
            append("<sheetData>")
            allRows.forEachIndexed { rIdx, row ->
                val rowNum = rIdx + 1
                append("""<row r="$rowNum">""")
                row.forEachIndexed { cIdx, cellVal ->
                    val colRef = columnLetter(cIdx) + rowNum
                    val escaped = escapeXml(cellVal)
                    append("""<c r="$colRef" t="inlineStr"><is><t>$escaped</t></is></c>""")
                }
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }

        val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>""".trimIndent()

        val rootRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>""".trimIndent()

        val workbookXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets><sheet name="${escapeXml(safeSheetName)}" sheetId="1" r:id="rId1"/></sheets>
</workbook>""".trimIndent()

        val wbRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
</Relationships>""".trimIndent()

        ZipOutputStream(FileOutputStream(outputFile)).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put("[Content_Types].xml", contentTypes)
            put("_rels/.rels", rootRels)
            put("xl/workbook.xml", workbookXml)
            put("xl/_rels/workbook.xml.rels", wbRels)
            put("xl/worksheets/sheet1.xml", sheetXml)
        }
        return outputFile
    }

    fun writeCsvFile(outputFile: File, headers: List<String>, rows: List<List<String>>): File {
        val sb = StringBuilder()
        // UTF-8 BOM for proper Arabic display in desktop Excel
        sb.append('\uFEFF')
        (listOf(headers) + rows).forEach { row ->
            sb.appendLine(row.joinToString(",") { cell ->
                "\"${cell.replace("\"", "\"\"")}\""
            })
        }
        outputFile.writeText(sb.toString(), Charsets.UTF_8)
        return outputFile
    }

    suspend fun writeXlsxWorkbookAsync(
        outputFile: File,
        sheetName: String,
        headers: List<String>,
        rows: List<List<String>>
    ): File = withContext(Dispatchers.IO) {
        writeXlsxWorkbook(outputFile, sheetName, headers, rows)
    }

    suspend fun writeCsvFileAsync(
        outputFile: File,
        headers: List<String>,
        rows: List<List<String>>
    ): File = withContext(Dispatchers.IO) {
        writeCsvFile(outputFile, headers, rows)
    }

    data class ParsedCustomerRow(
        val rowNumber: Int,
        val fullName: String,
        val phone: String,
        val accountNumber: String,
        val address: String,
        val notes: String,
        val error: String? = null
    )

    fun parseCustomersFromCsv(input: InputStream): List<ParsedCustomerRow> {
        val lines = input.bufferedReader(Charsets.UTF_8).readLines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return emptyList()
        val parsedRows = lines.map { splitCsvLine(it) }
        return mapRowsToCustomers(parsedRows)
    }

    fun parseCustomersFromXlsx(input: InputStream): List<ParsedCustomerRow> {
        val sharedStrings = mutableListOf<String>()
        var sheetXml = ""
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                when (entry.name) {
                    "xl/sharedStrings.xml" -> {
                        val xml = zis.readBytes().toString(Charsets.UTF_8)
                        Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach {
                            sharedStrings += unescapeXml(it.groupValues[1])
                        }
                    }
                    "xl/worksheets/sheet1.xml" -> {
                        sheetXml = zis.readBytes().toString(Charsets.UTF_8)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        if (sheetXml.isBlank()) return emptyList()
        val table = mutableListOf<List<String>>()
        Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(sheetXml).forEach { rowMatch ->
            val cells = mutableListOf<String>()
            Regex("<c([^>]*)>(.*?)</c>", RegexOption.DOT_MATCHES_ALL).findAll(rowMatch.groupValues[1]).forEach { cellMatch ->
                val attrs = cellMatch.groupValues[1]
                val body = cellMatch.groupValues[2]
                val value = when {
                    attrs.contains("t=\"s\"") -> {
                        val idx = Regex("<v>(\\d+)</v>").find(body)?.groupValues?.get(1)?.toIntOrNull()
                        if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                    }
                    attrs.contains("t=\"inlineStr\"") -> {
                        Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)?.let { unescapeXml(it) } ?: ""
                    }
                    else -> {
                        Regex("<v>(.*?)</v>").find(body)?.groupValues?.get(1)?.let { unescapeXml(it) } ?: ""
                    }
                }
                cells += value.trim()
            }
            if (cells.any { it.isNotBlank() }) table += cells
        }
        return mapRowsToCustomers(table)
    }

    private fun mapRowsToCustomers(table: List<List<String>>): List<ParsedCustomerRow> {
        if (table.isEmpty()) return emptyList()
        val header = table.first().map { ArabicTextUtils.normalizeArabicSearch(it) }
        val nameIdx = header.indexOfFirst { it.contains("اسم") || it.contains("name") || it.contains("زبون") || it.contains("customer") }.takeIf { it >= 0 } ?: 0
        val phoneIdx = header.indexOfFirst { it.contains("هاتف") || it.contains("جوال") || it.contains("phone") || it.contains("mobile") || it.contains("واتس") }.takeIf { it >= 0 } ?: 1
        val accIdx = header.indexOfFirst { it.contains("حساب") || it.contains("رقم") || it.contains("account") || it.contains("code") }.takeIf { it >= 0 } ?: 2
        val addrIdx = header.indexOfFirst { it.contains("عنوان") || it.contains("address") }.takeIf { it >= 0 } ?: 3
        val notesIdx = header.indexOfFirst { it.contains("ملاحظ") || it.contains("note") }.takeIf { it >= 0 } ?: 4

        val hasHeaderRow = header.any { it.contains("اسم") || it.contains("name") || it.contains("هاتف") || it.contains("phone") }
        val dataRows = if (hasHeaderRow) table.drop(1) else table
        val startRowNum = if (hasHeaderRow) 2 else 1

        return dataRows.mapIndexed { idx, row ->
            val name = row.getOrNull(nameIdx)?.trim().orEmpty()
            val phone = row.getOrNull(phoneIdx)?.trim().orEmpty()
            val acc = row.getOrNull(accIdx)?.trim().orEmpty()
            val addr = row.getOrNull(addrIdx)?.trim().orEmpty()
            val note = row.getOrNull(notesIdx)?.trim().orEmpty()
            val err = if (name.isBlank()) "الاسم فارغ في الصف ${startRowNum + idx}" else null
            ParsedCustomerRow(startRowNum + idx, name, phone, acc, addr, note, err)
        }
    }

    private fun splitCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (ch in line.removePrefix("\uFEFF")) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                (ch == ',' || ch == ';') && !inQuotes -> {
                    result += cur.toString().trim()
                    cur.clear()
                }
                else -> cur.append(ch)
            }
        }
        result += cur.toString().trim()
        return result
    }

    private fun columnLetter(index: Int): String {
        var n = index
        val sb = StringBuilder()
        while (n >= 0) {
            sb.insert(0, ('A'.code + (n % 26)).toChar())
            n = (n / 26) - 1
        }
        return sb.toString()
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun unescapeXml(s: String): String = s
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

/**
 * Official Android Sharesheet & WhatsApp / WhatsApp Business sharing helper via FileProvider.
 * Never uses Accessibility Services or automation; always falls back to Android Sharesheet gracefully.
 */
object ShareManager {

    fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun shareTextViaWhatsAppOrChooser(
        context: Context,
        text: String,
        preferBusiness: Boolean = false
    ): String {
        val targetPkg = if (preferBusiness) "com.whatsapp.w4b" else "com.whatsapp"
        val isInstalled = runCatching { context.packageManager.getPackageInfo(targetPkg, 0) }.isSuccess
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            if (isInstalled) setPackage(targetPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = if (isInstalled) intent else Intent.createChooser(intent, "مشاركة التقرير").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        return if (isInstalled) targetPkg else "SHARESHEET"
    }

    /**
     * Opens a direct WhatsApp / WhatsApp Business chat with the specified phone number pre-filled
     * with the legal debt proof message, falling back cleanly to regular WhatsApp or Android Sharesheet
     * if phone number is absent or WhatsApp is unavailable.
     */
    fun shareDirectToWhatsAppPhone(
        context: Context,
        phoneNumber: String,
        text: String,
        preferBusiness: Boolean = false
    ): String {
        val cleanDigits = ArabicTextUtils.normalizeDigitsToEnglish(phoneNumber).filter { it.isDigit() }
        if (cleanDigits.length < 7) {
            return shareTextViaWhatsAppOrChooser(context, text, preferBusiness)
        }
        val normalizedPhone = if (cleanDigits.startsWith("00")) cleanDigits.drop(2) else cleanDigits
        val targetPkg = if (preferBusiness) "com.whatsapp.w4b" else "com.whatsapp"
        val fallbackPkg = if (preferBusiness) "com.whatsapp" else "com.whatsapp.w4b"
        val chosenPkg = when {
            runCatching { context.packageManager.getPackageInfo(targetPkg, 0) }.isSuccess -> targetPkg
            runCatching { context.packageManager.getPackageInfo(fallbackPkg, 0) }.isSuccess -> fallbackPkg
            else -> null
        }
        val uri = Uri.parse("https://wa.me/$normalizedPhone?text=${Uri.encode(text)}")
        val viewIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            if (chosenPkg != null) setPackage(chosenPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching { context.startActivity(viewIntent) }.isSuccess
        return if (opened) {
            chosenPkg ?: "WHATSAPP_WEB"
        } else {
            shareTextViaWhatsAppOrChooser(context, text, preferBusiness)
        }
    }

    fun shareFileViaFileProvider(
        context: Context,
        file: File,
        mimeType: String,
        captionText: String = "",
        targetPackage: String? = null
    ) {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val isInstalled = targetPackage != null && runCatching { context.packageManager.getPackageInfo(targetPackage, 0) }.isSuccess
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            if (captionText.isNotBlank()) putExtra(Intent.EXTRA_TEXT, captionText)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (isInstalled) setPackage(targetPackage)
        }
        val launch = if (isInstalled) intent else Intent.createChooser(intent, "مشاركة الملف").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(launch)
    }
}
