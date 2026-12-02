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
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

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
        // Defense-in-depth strict isolation: never render personal or other-company records
        val isolatedAdvances = data.todayAdvances.filter {
            !it.isReversed && it.companyId == data.company.id && it.currencyCode.equals(data.currencyCode, true)
        }
        val isolatedCollections = data.todayCollections.filter {
            !it.isReversed && it.companyId == data.company.id && it.currencyCode.equals(data.currencyCode, true)
        }
        val isolatedExpenses = data.todayExpenses
            .filter { (exp, _) -> !exp.isReversed && exp.companyId == data.company.id && exp.currencyCode.equals(data.currencyCode, true) }
            .map { (exp, splits) ->
                exp to splits.filter { it.companyExpenseId == exp.id }
            }
        val isolatedHandovers = data.todayHandovers.filter {
            !it.isReversed && it.companyId == data.company.id && it.currencyCode.equals(data.currencyCode, true)
        }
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
            if (isolatedAdvances.isEmpty()) {
                appendLine("- لا توجد سلف مستلمة اليوم")
            } else {
                isolatedAdvances.forEach { adv ->
                    appendLine("- ${fmt(adv.amount)} | ${adv.description}")
                }
            }
            appendLine()

            appendLine("المقبوضات من الزبائن:")
            if (isolatedCollections.isEmpty()) {
                appendLine("- لا توجد مقبوضات اليوم")
            } else {
                isolatedCollections.forEachIndexed { idx, col ->
                    appendLine("${idx + 1}. ${col.customerNameSnapshot}")
                    if (col.customerPhoneSnapshot.isNotBlank()) appendLine("   رقم الهاتف: ${col.customerPhoneSnapshot}")
                    if (col.customerAccountNumberSnapshot.isNotBlank()) appendLine("   رقم الحساب المحاسبي: ${col.customerAccountNumberSnapshot}")
                    appendLine("   المبلغ: ${fmt(col.amount)}")
                    if (col.description.isNotBlank()) appendLine("   البيان: ${col.description}")
                }
            }
            appendLine()

            appendLine("المصاريف:")
            if (isolatedExpenses.isEmpty()) {
                appendLine("- لا توجد مصاريف اليوم")
            } else {
                isolatedExpenses.forEach { (exp, splits) ->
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
            if (isolatedHandovers.isEmpty()) {
                appendLine("- لا توجد تسليمات اليوم")
            } else {
                isolatedHandovers.forEach { h ->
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

    const val MAX_XLSX_COMPRESSED_BYTES: Long = 10L * 1024L * 1024L
    const val MAX_XLSX_UNCOMPRESSED_BYTES: Long = 25L * 1024L * 1024L
    const val MAX_IMPORT_ROWS: Int = 10_000
    const val MAX_IMPORT_COLUMNS: Int = 30
    const val MAX_CELL_TEXT_LENGTH: Int = 500
    private val NEGATIVE_NUMBER_REGEX = Regex("^-[0-9]+(\\.[0-9]+)?$")

    fun sanitizeCsvCell(raw: String): String {
        if (raw.isEmpty()) return raw
        val first = raw.first()
        val isFormulaPrefix = first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r'
        if (isFormulaPrefix && !(first == '-' && NEGATIVE_NUMBER_REGEX.matches(raw.trim()))) {
            return "'$raw"
        }
        return raw
    }

    fun writeXlsxWorkbook(
        outputFile: File,
        sheetName: String,
        headers: List<String>,
        rows: List<List<String>>,
        onProgress: ((Int, Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null
    ): File {
        val safeSheetName = sheetName.replace(Regex("[\\\\/*?:\\[\\]]"), "").take(28).ifBlank { "Report" }
        val totalRows = rows.size + 1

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

        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile), 65536)).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put("[Content_Types].xml", contentTypes)
            put("_rels/.rels", rootRels)
            put("xl/workbook.xml", workbookXml)
            put("xl/_rels/workbook.xml.rels", wbRels)

            // FIX 41: Stream sheet1.xml directly into ZipOutputStream without holding the full XML in memory
            zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            val writer = BufferedWriter(OutputStreamWriter(zos, Charsets.UTF_8), 65536)
            writer.write("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            writer.write("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            writer.write("""<sheetViews><sheetView rightToLeft="1" workbookViewId="0"/></sheetViews>""")
            writer.write("<sheetData>")

            fun writeRow(rowNum: Int, row: List<String>) {
                if (isCancelled?.invoke() == true) throw CancellationException("تم إلغاء التصدير")
                writer.write("""<row r="$rowNum">""")
                row.forEachIndexed { cIdx, cellVal ->
                    val colRef = columnLetter(cIdx) + rowNum
                    val escaped = escapeXml(cellVal)
                    writer.write("""<c r="$colRef" t="inlineStr"><is><t>$escaped</t></is></c>""")
                }
                writer.write("</row>")
            }

            writeRow(1, headers)
            onProgress?.invoke(1, totalRows)
            rows.forEachIndexed { idx, row ->
                writeRow(idx + 2, row)
                if ((idx + 2) % 250 == 0 || idx + 2 == totalRows) {
                    onProgress?.invoke(idx + 2, totalRows)
                }
            }

            writer.write("</sheetData></worksheet>")
            writer.flush()
            zos.closeEntry()
        }
        return outputFile
    }

    fun writeCsvFile(outputFile: File, headers: List<String>, rows: List<List<String>>): File {
        BufferedWriter(OutputStreamWriter(FileOutputStream(outputFile), Charsets.UTF_8), 65536).use { writer ->
            // UTF-8 BOM for proper Arabic display in desktop Excel
            writer.write('\uFEFF'.code)
            (listOf(headers) + rows).forEach { row ->
                val line = row.joinToString(",") { rawCell ->
                    val safeCell = sanitizeCsvCell(rawCell)
                    "\"${safeCell.replace("\"", "\"\"")}\""
                }
                writer.write(line)
                writer.newLine()
            }
            writer.flush()
        }
        return outputFile
    }

    suspend fun writeXlsxWorkbookAsync(
        outputFile: File,
        sheetName: String,
        headers: List<String>,
        rows: List<List<String>>,
        onProgress: ((Int, Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null
    ): File = withContext(Dispatchers.IO) {
        writeXlsxWorkbook(outputFile, sheetName, headers, rows, onProgress, isCancelled)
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

    private class BoundedByteCounterInputStream(
        private val delegate: InputStream,
        private val maxBytes: Long,
        private val onExceededMessage: String
    ) : InputStream() {
        var bytesReadTotal: Long = 0L
            private set

        override fun read(): Int {
            val b = delegate.read()
            if (b != -1) incrementAndCheck(1L)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) incrementAndCheck(n.toLong())
            return n
        }

        private fun incrementAndCheck(delta: Long) {
            bytesReadTotal += delta
            if (bytesReadTotal > maxBytes) {
                throw IllegalArgumentException(onExceededMessage)
            }
        }
    }

    private fun newSafeXmlPullParser(): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        runCatching { factory.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        return factory.newPullParser()
    }

    internal fun columnIndexFromCellRef(cellRef: String?): Int? {
        if (cellRef.isNullOrBlank()) return null
        var col = 0
        var hasLetters = false
        for (ch in cellRef.trim().uppercase(Locale.US)) {
            if (ch in 'A'..'Z') {
                hasLetters = true
                col = col * 26 + (ch.code - 'A'.code + 1)
            } else if (ch.isDigit()) {
                break
            } else {
                return null
            }
        }
        return if (hasLetters && col > 0) col - 1 else null
    }

    fun parseCustomersFromCsv(input: InputStream): List<ParsedCustomerRow> {
        val bounded = BoundedByteCounterInputStream(
            input,
            MAX_XLSX_UNCOMPRESSED_BYTES,
            "حجم ملف CSV يتجاوز الحد الأقصى المسموح (${MAX_XLSX_UNCOMPRESSED_BYTES / (1024 * 1024)}MB)"
        )
        val parsedRows = mutableListOf<List<String>>()
        bounded.bufferedReader(Charsets.UTF_8).useLines { seq ->
            for (line in seq) {
                if (line.isBlank()) continue
                if (parsedRows.size >= MAX_IMPORT_ROWS) {
                    throw IllegalArgumentException("عدد الصفوف يتجاوز الحد الأقصى المسموح ($MAX_IMPORT_ROWS صف)")
                }
                val cols = splitCsvLine(line)
                if (cols.size > MAX_IMPORT_COLUMNS) {
                    throw IllegalArgumentException("عدد الأعمدة (${cols.size}) يتجاوز الحد المسموح ($MAX_IMPORT_COLUMNS)")
                }
                parsedRows += cols.map { it.take(MAX_CELL_TEXT_LENGTH) }
            }
        }
        if (parsedRows.isEmpty()) return emptyList()
        return mapRowsToCustomers(parsedRows)
    }

    suspend fun parseCustomersFromCsvAsync(input: InputStream): List<ParsedCustomerRow> =
        withContext(Dispatchers.IO) { parseCustomersFromCsv(input) }

    fun parseCustomersFromXlsx(
        input: InputStream,
        onProgress: ((Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null
    ): List<ParsedCustomerRow> {
        val sharedStrings = mutableListOf<String>()
        val table = mutableListOf<List<String>>()
        val boundedCompressed = BoundedByteCounterInputStream(
            input,
            MAX_XLSX_COMPRESSED_BYTES,
            "حجم ملف Excel المضغوط يتجاوز الحد الأقصى (${MAX_XLSX_COMPRESSED_BYTES / (1024 * 1024)}MB)"
        )
        var totalUncompressed = 0L

        // Buffer sheet1.xml only via streaming temp or parse in-place? ZipInputStream may encounter sheet1 before sharedStrings.
        // We stream sharedStrings directly if seen first, or buffer bounded sheet1 bytes up to MAX_XLSX_UNCOMPRESSED_BYTES.
        var deferredSheetBytes: ByteArray? = null
        var seenSharedStrings = false

        ZipInputStream(boundedCompressed).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (isCancelled?.invoke() == true) throw CancellationException("تم إلغاء استيراد الملف")
                val entryName = entry.name
                val remainingBudget = MAX_XLSX_UNCOMPRESSED_BYTES - totalUncompressed
                if (remainingBudget <= 0L) {
                    throw IllegalArgumentException("حجم بيانات Excel غير المضغوطة يتجاوز الحد الأقصى (${MAX_XLSX_UNCOMPRESSED_BYTES / (1024 * 1024)}MB)")
                }
                when (entryName) {
                    "xl/sharedStrings.xml" -> {
                        val entryBounded = BoundedByteCounterInputStream(
                            zis,
                            remainingBudget,
                            "تجاوز sharedStrings.xml الحد الأقصى للحجم غير المضغوط"
                        )
                        parseSharedStringsStreaming(entryBounded, sharedStrings)
                        totalUncompressed += entryBounded.bytesReadTotal
                        seenSharedStrings = true
                    }
                    "xl/worksheets/sheet1.xml" -> {
                        val entryBounded = BoundedByteCounterInputStream(
                            zis,
                            remainingBudget,
                            "تجاوز sheet1.xml الحد الأقصى للحجم غير المضغوط"
                        )
                        if (seenSharedStrings) {
                            parseWorksheetStreaming(entryBounded, sharedStrings, table, onProgress, isCancelled)
                            totalUncompressed += entryBounded.bytesReadTotal
                        } else {
                            // Read bounded bytes so we can resolve sharedStrings if sharedStrings comes later in ZIP
                            val baos = ByteArrayOutputStream()
                            val buf = ByteArray(16384)
                            while (true) {
                                val r = entryBounded.read(buf)
                                if (r <= 0) break
                                baos.write(buf, 0, r)
                            }
                            totalUncompressed += entryBounded.bytesReadTotal
                            deferredSheetBytes = baos.toByteArray()
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        deferredSheetBytes?.let { bytes ->
            parseWorksheetStreaming(bytes.inputStream(), sharedStrings, table, onProgress, isCancelled)
        }
        if (table.isEmpty()) return emptyList()
        return mapRowsToCustomers(table)
    }

    suspend fun parseCustomersFromXlsxAsync(
        input: InputStream,
        onProgress: ((Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null
    ): List<ParsedCustomerRow> = withContext(Dispatchers.IO) {
        parseCustomersFromXlsx(input, onProgress, isCancelled)
    }

    private fun parseSharedStringsStreaming(stream: InputStream, out: MutableList<String>) {
        val parser = newSafeXmlPullParser()
        parser.setInput(stream, "UTF-8")
        var inSi = false
        var inT = false
        val currentSi = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> { inSi = true; currentSi.clear() }
                    "t" -> if (inSi) inT = true
                }
                XmlPullParser.TEXT -> if (inSi && inT) {
                    if (currentSi.length < MAX_CELL_TEXT_LENGTH) {
                        currentSi.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inT = false
                    "si" -> {
                        inSi = false
                        out += currentSi.toString().take(MAX_CELL_TEXT_LENGTH)
                    }
                }
            }
            event = parser.next()
        }
    }

    private fun parseWorksheetStreaming(
        stream: InputStream,
        sharedStrings: List<String>,
        table: MutableList<List<String>>,
        onProgress: ((Int) -> Unit)?,
        isCancelled: (() -> Boolean)?
    ) {
        val parser = newSafeXmlPullParser()
        parser.setInput(stream, "UTF-8")
        var currentRow: MutableList<String>? = null
        var currentCellType: String? = null
        var currentCellColIdx: Int? = null
        var fallbackColIdx = 0
        var inV = false
        var inT = false
        val cellText = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (isCancelled?.invoke() == true) throw CancellationException("تم إلغاء استيراد الملف")
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        if (table.size >= MAX_IMPORT_ROWS) {
                            throw IllegalArgumentException("عدد الصفوف يتجاوز الحد الأقصى المسموح ($MAX_IMPORT_ROWS صف)")
                        }
                        currentRow = mutableListOf()
                        fallbackColIdx = 0
                    }
                    "c" -> {
                        val ref = parser.getAttributeValue(null, "r")
                        currentCellType = parser.getAttributeValue(null, "t")
                        currentCellColIdx = columnIndexFromCellRef(ref) ?: fallbackColIdx
                        if ((currentCellColIdx ?: 0) >= MAX_IMPORT_COLUMNS) {
                            throw IllegalArgumentException("رقم العمود يتجاوز الحد الأقصى المسموح ($MAX_IMPORT_COLUMNS عمود)")
                        }
                        cellText.clear()
                    }
                    "v" -> inV = true
                    "t" -> inT = true
                }
                XmlPullParser.TEXT -> if (inV || inT) {
                    if (cellText.length < MAX_CELL_TEXT_LENGTH) {
                        cellText.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> inV = false
                    "t" -> inT = false
                    "c" -> {
                        val row = currentRow
                        val colIdx = currentCellColIdx ?: fallbackColIdx
                        if (row != null) {
                            val resolvedValue = when (currentCellType) {
                                "s" -> {
                                    val idx = cellText.toString().trim().toIntOrNull()
                                    if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                                }
                                else -> cellText.toString()
                            }.trim().take(MAX_CELL_TEXT_LENGTH)
                            // FIX 20: Pad missing empty cells so C2 never shifts into B2!
                            while (row.size <= colIdx) row.add("")
                            row[colIdx] = resolvedValue
                        }
                        fallbackColIdx = colIdx + 1
                        currentCellType = null
                        currentCellColIdx = null
                    }
                    "row" -> {
                        val row = currentRow
                        if (row != null && row.any { it.isNotBlank() }) {
                            table += row
                            if (table.size % 100 == 0) onProgress?.invoke(table.size)
                        }
                        currentRow = null
                    }
                }
            }
            event = parser.next()
        }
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
