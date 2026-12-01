package com.example.hesabati.core.reporting

import com.example.hesabati.core.database.DebtEntity
import com.example.hesabati.core.database.DebtPaymentEntity
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.DebtStatus
import com.example.hesabati.core.money.MoneyFormatter
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Arabic Number-to-Words (التفقيط العربي القانوني) for formal debt acknowledgments,
 * promissory notes, receipts, and judicial-grade financial statements.
 * Uses BigDecimal exclusively to prevent floating-point rounding drift.
 */
object ArabicNumberToWords {

    private val ones = arrayOf(
        "", "واحد", "اثنان", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة"
    )
    private val teens = arrayOf(
        "عشرة", "أحد عشر", "اثنا عشر", "ثلاثة عشر", "أربعة عشر",
        "خمسة عشر", "ستة عشر", "سبعة عشر", "ثمانية عشر", "تسعة عشر"
    )
    private val tens = arrayOf(
        "", "عشرة", "عشرون", "ثلاثون", "أربعون", "خمسون",
        "ستون", "سبعون", "ثمانون", "تسعون"
    )
    private val hundreds = arrayOf(
        "", "مائة", "مائتان", "ثلاثمائة", "أربعمائة", "خمسمائة",
        "ستمائة", "سبعمائة", "ثمانمائة", "تسعمائة"
    )

    private data class CurrencyNames(
        val singular: String,
        val dual: String,
        val plural: String,
        val subSingular: String,
        val subPlural: String,
        val decimals: Int = 2
    )

    private val currencyMap = mapOf(
        "USD" to CurrencyNames("دولار أمريكي", "دولاران أمريكيان", "دولارات أمريكية", "سنت", "سنتات"),
        "EUR" to CurrencyNames("يورو", "يورو", "يورو", "سنت", "سنتات"),
        "SYP" to CurrencyNames("ليرة سورية", "ليرتان سوريتان", "ليرات سورية", "قرش", "قروش", 0),
        "TRY" to CurrencyNames("ليرة تركية", "ليرتان تركيتان", "ليرات تركية", "قرش", "قروش"),
        "SAR" to CurrencyNames("ريال سعودي", "ريالان سعوديان", "ريالات سعودية", "هللة", "هللات"),
        "AED" to CurrencyNames("درهم إماراتي", "درهمان إماراتيان", "دراهم إماراتية", "فلس", "فلوس"),
        "JOD" to CurrencyNames("دينار أردني", "ديناران أردنيان", "دنانير أردنية", "قرش", "قروش"),
        "EGP" to CurrencyNames("جنيه مصري", "جنيهان مصريان", "جنيهات مصرية", "قرش", "قروش"),
        "KWD" to CurrencyNames("دينار كويتي", "ديناران كويتيان", "دنانير كويتية", "فلس", "فلوس"),
        "QAR" to CurrencyNames("ريال قطري", "ريالان قطريان", "ريالات قطرية", "درهم", "دراهم"),
        "IQD" to CurrencyNames("دينار عراقي", "ديناران عراقيان", "دنانير عراقية", "فلس", "فلوس", 0),
        "LBP" to CurrencyNames("ليرة لبنانية", "ليرتان لبنانيتان", "ليرات لبنانية", "قرش", "قروش", 0),
        "BHD" to CurrencyNames("دينار بحريني", "ديناران بحرينيان", "دنانير بحرينية", "فلس", "فلوس"),
        "OMR" to CurrencyNames("ريال عماني", "ريالان عمانيان", "ريالات عمانية", "بيسة", "بيسات"),
        "GBP" to CurrencyNames("جنيه إسترليني", "جنيهان إسترلينيان", "جنيهات إسترلينية", "بنس", "بنسات")
    )

    fun convert(amount: BigDecimal, currencyCode: String): String {
        val positive = amount.abs()
        val info = currencyMap[currencyCode.uppercase()]
            ?: CurrencyNames(currencyCode.uppercase(), currencyCode.uppercase(), currencyCode.uppercase(), "جزء", "أجزاء", 2)

        val scaled = positive.setScale(info.decimals.coerceAtLeast(0), RoundingMode.HALF_UP)
        val integerPart = scaled.toBigInteger().toLong()
        val fractionalPart = if (info.decimals > 0) {
            scaled.remainder(BigDecimal.ONE).movePointRight(info.decimals).abs().toLong()
        } else {
            0L
        }

        val mainPhrase = if (integerPart == 0L) {
            "صفر ${info.singular}"
        } else {
            "${numberToArabicWords(integerPart)} ${currencyUnit(integerPart, info.singular, info.dual, info.plural)}"
        }

        val subPhrase = if (fractionalPart > 0L) {
            val subUnit = if (fractionalPart in 3L..10L) info.subPlural else info.subSingular
            " و${numberToArabicWords(fractionalPart)} $subUnit"
        } else {
            ""
        }

        return "$mainPhrase$subPhrase فقط لا غير"
    }

    private fun currencyUnit(n: Long, singular: String, dual: String, plural: String): String {
        val lastTwo = (n % 100L).toInt()
        return when {
            n == 1L -> singular
            n == 2L -> dual
            lastTwo in 3..10 -> plural
            else -> singular
        }
    }

    fun numberToArabicWords(number: Long): String {
        if (number == 0L) return "صفر"
        if (number < 0L) return "سالب ${numberToArabicWords(-number)}"

        val parts = mutableListOf<String>()

        val billions = number / 1_000_000_000L
        val remBillions = number % 1_000_000_000L
        if (billions > 0L) {
            parts += formatScaleGroup(billions, "مليار", "ملياران", "مليارات")
        }

        val millions = remBillions / 1_000_000L
        val remMillions = remBillions % 1_000_000L
        if (millions > 0L) {
            parts += formatScaleGroup(millions, "مليون", "مليونان", "ملايين")
        }

        val thousands = remMillions / 1_000L
        val remainder = (remMillions % 1_000L).toInt()
        if (thousands > 0L) {
            parts += formatScaleGroup(thousands, "ألف", "ألفان", "آلاف")
        }

        if (remainder > 0) {
            parts += convertUnderThousand(remainder)
        }

        return parts.joinToString(" و")
    }

    private fun formatScaleGroup(count: Long, singular: String, dual: String, plural: String): String {
        return when {
            count == 1L -> singular
            count == 2L -> dual
            count in 3L..10L -> "${convertUnderThousand(count.toInt())} $plural"
            else -> "${numberToArabicWords(count)} $singular"
        }
    }

    private fun convertUnderThousand(n: Int): String {
        val h = n / 100
        val rem = n % 100
        val parts = mutableListOf<String>()
        if (h > 0) parts += hundreds[h]
        if (rem > 0) {
            when {
                rem < 10 -> parts += ones[rem]
                rem in 10..19 -> parts += teens[rem - 10]
                else -> {
                    val o = rem % 10
                    val t = rem / 10
                    if (o > 0) {
                        parts += "${ones[o]} و${tens[t]}"
                    } else {
                        parts += tens[t]
                    }
                }
            }
        }
        return parts.joinToString(" و")
    }
}

/**
 * Legal Debt Documentation, Proof Messages, Payment Receipts, Final Clearance,
 * and Portfolio Report Engine.
 *
 * Structures formal Arabic debt notices and written acknowledgments containing all
 * essential evidentiary elements recognized in civil & commercial proof rules:
 * 1. Exact legal roles & full identification of Creditor (الدائن) and Debtor (المدين).
 * 2. Exact principal amount in both figures and Arabic words (التفقيط) + currency.
 * 3. Handover method, exact date & time, due date / installments, and optional witness.
 * 4. Unique document reference number and SHA-256 verification fingerprint.
 * 5. Explicit counterparty written-admission prompt (for Lent) or first-person binding
 *    admission clause (for Borrowed), plus printable wet-ink PDF Promissory Note.
 */
object DebtLegalProofEngine {

    private val dateTimeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd | HH:mm")
    private val dateOnlyFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    fun formatDateTime(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(dateTimeFmt)

    fun formatDateOnly(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(dateOnlyFmt)

    fun resolveDocumentNumber(debt: DebtEntity): String =
        debt.documentNumber.ifBlank { "DEBT-${debt.id.take(8).uppercase()}" }

    fun computeLegalFingerprint(debt: DebtEntity, userFullName: String): String {
        val payload = listOf(
            debt.id,
            resolveDocumentNumber(debt),
            debt.direction.name,
            debt.counterpartyName.trim(),
            userFullName.trim(),
            debt.originalAmount.stripTrailingZeros().toPlainString(),
            debt.currencyCode.uppercase(),
            debt.createdAtEpochMs.toString()
        ).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { "%02X".format(it) }
        return "HSB-${hex.substring(0, 4)}-${hex.substring(4, 8)}-${hex.substring(8, 12)}"
    }

    /**
     * Generates a formal, legally structured WhatsApp / SMS / Email debt proof message.
     * - For LENT (أقرضتُ شخصاً / لي عنده): Formal Lender Notice + Explicit Counterparty Admission Clause.
     * - For BORROWED (اقترضتُ من شخص / عليّ له): Binding First-Person Written Legal Admission.
     */
    fun buildDebtProofWhatsAppMessage(
        debt: DebtEntity,
        userFullName: String,
        userNationalId: String = "",
        payments: List<DebtPaymentEntity> = emptyList(),
        useArabicDigits: Boolean = false
    ): String {
        val docNo = resolveDocumentNumber(debt)
        val fingerprint = computeLegalFingerprint(debt, userFullName)
        val isLent = debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE
        val myDisplayName = userFullName.trim().ifBlank { "صاحب الحساب (يرجى إدخال الاسم الكامل)" }
        val creditorName = if (isLent) myDisplayName else debt.counterpartyName.trim()
        val creditorId = if (isLent) userNationalId.trim() else debt.counterpartyNationalId.trim()
        val debtorName = if (isLent) debt.counterpartyName.trim() else myDisplayName
        val debtorId = if (isLent) debt.counterpartyNationalId.trim() else userNationalId.trim()

        val amountText = MoneyFormatter.format(debt.originalAmount, debt.currencyCode, useArabicDigits)
        val amountWords = ArabicNumberToWords.convert(debt.originalAmount, debt.currencyCode)
        val remainingText = MoneyFormatter.format(debt.remainingAmount, debt.currencyCode, useArabicDigits)
        val remainingWords = ArabicNumberToWords.convert(debt.remainingAmount, debt.currencyCode)
        val createdStr = formatDateTime(debt.createdAtEpochMs)
        val dueStr = debt.dueDateEpochMs?.let { formatDateOnly(it) } ?: "عند الطلب / وفق الاتفاق"
        val handover = debt.handoverMethod.ifBlank { "نقداً باليد" }

        return buildString {
            if (isLent) {
                appendLine("⚖️ *سند إشعار وإثبات دين مالي (طلب إقرار خطي)*")
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
                appendLine("📄 *رقم السند المرجعي:* $docNo")
                appendLine("🗓 *تاريخ ووقت التسليم:* $createdStr")
                appendLine("🔐 *بصمة التوثيق:* $fingerprint")
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
                appendLine("👤 *الطرف الأول (الدائن / المُقرض):* $creditorName")
                if (creditorId.isNotBlank()) appendLine("   • رقم الهوية / الوثيقة: $creditorId")
                appendLine("👤 *الطرف الثاني (المدين / المُقترض):* $debtorName")
                if (debt.counterpartyPhone.isNotBlank()) appendLine("   • رقم الهاتف: ${debt.counterpartyPhone}")
                if (debtorId.isNotBlank()) appendLine("   • رقم الهوية / الوثيقة: $debtorId")
                if (debt.witnessName.isNotBlank()) {
                    val wPhone = if (debt.witnessPhone.isNotBlank()) " (${debt.witnessPhone})" else ""
                    appendLine("👁 *الشاهد:* ${debt.witnessName}$wPhone")
                }
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
                appendLine("💵 *أصل مبلغ الدين:* $amountText")
                appendLine("✍️ *المبلغ كتابةً (تفقيط):* $amountWords")
                appendLine("🤝 *طريقة التسليم:* $handover")
                appendLine("⏳ *موعد الاستحقاق:* $dueStr")
                if (debt.installmentCount > 1) appendLine("🔢 *عدد الأقساط المتفق عليها:* ${debt.installmentCount} قسط")
                if (debt.paidAmount > BigDecimal.ZERO) {
                    val paidStr = MoneyFormatter.format(debt.paidAmount, debt.currencyCode, useArabicDigits)
                    appendLine("✅ *المسدّد حتى تاريخه:* $paidStr (${payments.size} دفعة)")
                    appendLine("📌 *الرصيد المتبقي حالياً:* $remainingText ($remainingWords)")
                }
                if (debt.notes.isNotBlank()) appendLine("📝 *السبب / البيان:* ${debt.notes}")
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
                appendLine("📌 *بند الإقرار القانوني المطلوب (لتوثيق الحق للطرفين):*")
                appendLine("يُرجى من السيد *$debtorName* الرد خطياً في نفس هذه المحادثة بالنص التالي لإثبات الاستلام وإتمام الحجية القانونية:")
                appendLine()
                appendLine("«نعم، أُقرّ أنا $debtorName بكامل أهليتي القانونية باستلامي من $creditorName مبلغاً وقدره ($amountText) — $amountWords — على سبيل الدين الثابت في ذمتي، وأتعهد بسداده كاملاً دون نقصان.»")
                appendLine()
                appendLine("⚖️ _ملاحظة توثيقية: يُحفظ هذا الإشعار مع الرد الخطي كقرينة وإقرار إلكتروني مكتوب على ثبوت المديونية._")
            } else {
                appendLine("⚖️ *إقرار قانوني صريح بمديونية واستلام دين مالي*")
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
                appendLine("📄 *رقم السند المرجعي:* $docNo")
                appendLine("🗓 *تاريخ ووقت الاستلام:* $createdStr")
                appendLine("🔐 *بصمة التوثيق:* $fingerprint")
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
                appendLine("أُقرّ أنا المُرسِل / الموقع أدناه بكامل أهليتي الشرعية والقانونية المعتبرة:")
                appendLine("👤 *المُقِرّ (المدين / المُقترض):* $debtorName")
                if (debtorId.isNotBlank()) appendLine("   • رقم الهوية / الوثيقة: $debtorId")
                appendLine("بأنني قد استلمتُ فعلياً وحقيقةً من:")
                appendLine("👤 *الدائن (المُقرض):* $creditorName")
                if (debt.counterpartyPhone.isNotBlank()) appendLine("   • رقم الهاتف: ${debt.counterpartyPhone}")
                if (creditorId.isNotBlank()) appendLine("   • رقم الهوية / الوثيقة: $creditorId")
                if (debt.witnessName.isNotBlank()) {
                    val wPhone = if (debt.witnessPhone.isNotBlank()) " (${debt.witnessPhone})" else ""
                    appendLine("👁 *الشاهد:* ${debt.witnessName}$wPhone")
                }
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
                appendLine("💵 *مبلغ الدين:* $amountText")
                appendLine("✍️ *المبلغ كتابةً (تفقيط):* $amountWords")
                appendLine("🤝 *طريقة الاستلام:* $handover")
                appendLine("⏳ *موعد السداد المتفق عليه:* $dueStr")
                if (debt.installmentCount > 1) appendLine("🔢 *خطة السداد:* ${debt.installmentCount} قسط")
                if (debt.paidAmount > BigDecimal.ZERO) {
                    val paidStr = MoneyFormatter.format(debt.paidAmount, debt.currencyCode, useArabicDigits)
                    appendLine("✅ *المسدّد حتى تاريخه:* $paidStr (${payments.size} دفعة)")
                    appendLine("📌 *الرصيد المتبقي في ذمتي حالياً:* $remainingText ($remainingWords)")
                }
                if (debt.notes.isNotBlank()) appendLine("📝 *السبب / البيان:* ${debt.notes}")
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
                appendLine("📜 *التعهد القانوني:*")
                appendLine("أعترف وأُقرّ بأن هذا المبلغ دينٌ صحيحٌ ثابتٌ وحالٌّ في ذمتي لصالح الدائن *$creditorName*، وأتعهد بسداده كاملاً دون مماطلة أو إنكار، ويُعدّ هذا الإقرار الخطي المرسل من رقمي حجةً قانونيةً ملزمةً عليّ لإثبات حق الدائن أمام القضاء وكافة الجهات المختصة.")
                appendLine()
                appendLine("✍️ *المُقِرّ:* $debtorName")
            }
            appendLine("— صادر عبر تطبيق حساباتي (HESABATI)")
        }
    }

    /**
     * Generates a formal legal Payment Receipt or Final Clearance (مخالصة وإبراء ذمة نهائي)
     * when a partial or final installment is recorded.
     */
    fun buildPaymentReceiptLegalMessage(
        debt: DebtEntity,
        payment: DebtPaymentEntity,
        userFullName: String,
        useArabicDigits: Boolean = false
    ): String {
        val docNo = resolveDocumentNumber(debt)
        val fingerprint = computeLegalFingerprint(debt, userFullName)
        val isLent = debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE
        val myName = userFullName.trim().ifBlank { "صاحب الحساب" }
        val creditorName = if (isLent) myName else debt.counterpartyName.trim()
        val debtorName = if (isLent) debt.counterpartyName.trim() else myName
        val isFullyCleared = debt.remainingAmount.compareTo(BigDecimal.ZERO) == 0 || debt.status == DebtStatus.PAID

        val paidNowText = MoneyFormatter.format(payment.principalPaid, payment.currencyCode, useArabicDigits)
        val paidNowWords = ArabicNumberToWords.convert(payment.principalPaid, payment.currencyCode)
        val totalPaidText = MoneyFormatter.format(debt.paidAmount, debt.currencyCode, useArabicDigits)
        val origText = MoneyFormatter.format(debt.originalAmount, debt.currencyCode, useArabicDigits)
        val remText = MoneyFormatter.format(debt.remainingAmount, debt.currencyCode, useArabicDigits)
        val remWords = ArabicNumberToWords.convert(debt.remainingAmount, debt.currencyCode)

        return buildString {
            if (isFullyCleared) {
                appendLine("⚖️ *إيصال مخالصة نهائية وإبراء ذمة من دين*")
            } else {
                appendLine("⚖️ *إيصال إثبات دفعة جزئية من دين*")
            }
            appendLine("━━━━━━━━━━━━━━━━━━━━━━")
            appendLine("📄 *مرجع سند الدين:* $docNo")
            appendLine("🗓 *تاريخ ووقت الدفعة:* ${formatDateTime(payment.paidAtEpochMs)}")
            appendLine("🔐 *بصمة التحقق:* $fingerprint")
            appendLine("━━━━━━━━━━━━━━━━━━━━━━")
            appendLine("👤 *الدائن:* $creditorName")
            appendLine("👤 *المدين:* $debtorName")
            appendLine("💵 *مبلغ الدفعة المسدّدة:* $paidNowText")
            appendLine("✍️ *قيمة الدفعة كتابةً:* $paidNowWords")
            if (payment.note.isNotBlank()) appendLine("📝 *ملاحظة الدفعة:* ${payment.note}")
            appendLine("━━━━━━━━━━━━━━━━━━━━━━")
            appendLine("📊 *ملخص حساب الدين بعد الدفعة:*")
            appendLine("• أصل الدين: $origText")
            appendLine("• إجمالي المسدّد حتى الآن: $totalPaidText")
            appendLine("• المتبقي في الذمة: $remText")
            if (isFullyCleared) {
                appendLine()
                appendLine("✅ *بند الإبراء والمخالصة النهائية:*")
                appendLine("تم سداد كامل أصل الدين المذكور أعلاه، وبذلك تبرأ ذمة المدين *$debtorName* تجاه الدائن *$creditorName* إبراءً نهائياً وشاملاً فيما يخص السند رقم ($docNo).")
            } else {
                appendLine("✍️ *المتبقي كتابةً:* $remWords")
                appendLine()
                appendLine("📌 يُرجى تأكيد الاستلام خطياً في هذه المحادثة لتوثيق تنزيل الدفعة من أصل الدين.")
            }
            appendLine("— صادر عبر تطبيق حساباتي (HESABATI)")
        }
    }

    /**
     * Generates the formal printable Arabic PDF Promissory Note + Account Statement body
     * with wet-ink signature lines for Creditor, Debtor, and Witnesses.
     */
    fun buildDebtStatementPdfBody(
        debt: DebtEntity,
        payments: List<DebtPaymentEntity>,
        userFullName: String,
        userNationalId: String = "",
        useArabicDigits: Boolean = false
    ): String {
        val docNo = resolveDocumentNumber(debt)
        val fingerprint = computeLegalFingerprint(debt, userFullName)
        val isLent = debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE
        val myName = userFullName.trim().ifBlank { "صاحب الحساب" }
        val creditorName = if (isLent) myName else debt.counterpartyName.trim()
        val creditorId = if (isLent) userNationalId.trim() else debt.counterpartyNationalId.trim()
        val debtorName = if (isLent) debt.counterpartyName.trim() else myName
        val debtorId = if (isLent) debt.counterpartyNationalId.trim() else userNationalId.trim()

        val origText = MoneyFormatter.format(debt.originalAmount, debt.currencyCode, useArabicDigits)
        val origWords = ArabicNumberToWords.convert(debt.originalAmount, debt.currencyCode)
        val paidText = MoneyFormatter.format(debt.paidAmount, debt.currencyCode, useArabicDigits)
        val remText = MoneyFormatter.format(debt.remainingAmount, debt.currencyCode, useArabicDigits)
        val remWords = ArabicNumberToWords.convert(debt.remainingAmount, debt.currencyCode)

        return buildString {
            appendLine("رقم السند: $docNo  |  بصمة التوثيق: $fingerprint")
            appendLine("تاريخ إنشاء السند: ${formatDateTime(debt.createdAtEpochMs)}")
            appendLine("حالة الدين: ${debt.status.labelAr}  |  طريقة التسليم: ${debt.handoverMethod.ifBlank { "نقداً باليد" }}")
            appendLine("--------------------------------------------------")
            appendLine("أولاً — بيانات أطراف الدين:")
            appendLine("• الطرف الأول (الدائن / المُقرض): $creditorName" + if (creditorId.isNotBlank()) " — هوية/وثيقة: $creditorId" else "")
            appendLine("• الطرف الثاني (المدين / المُقترض): $debtorName" + if (debtorId.isNotBlank()) " — هوية/وثيقة: $debtorId" else "")
            if (debt.counterpartyPhone.isNotBlank()) appendLine("• هاتف الطرف المقابل: ${debt.counterpartyPhone}")
            if (debt.witnessName.isNotBlank()) {
                appendLine("• الشاهد: ${debt.witnessName}" + if (debt.witnessPhone.isNotBlank()) " — هاتف: ${debt.witnessPhone}" else "")
            }
            appendLine("--------------------------------------------------")
            appendLine("ثانياً — نص الإقرار القانوني والمبلغ:")
            appendLine("• أصل مبلغ الدين بالأرقام: $origText")
            appendLine("• أصل مبلغ الدين بالحروف: $origWords")
            appendLine("• موعد الاستحقاق: ${debt.dueDateEpochMs?.let { formatDateOnly(it) } ?: "عند الطلب"}")
            if (debt.installmentCount > 1) appendLine("• عدد الأقساط: ${debt.installmentCount} قسط")
            if (debt.notes.isNotBlank()) appendLine("• البيان والغرض: ${debt.notes}")
            appendLine()
            appendLine("أُقرّ أنا المدين ($debtorName) بكامل أهليتي الشرعية والقانونية باستلامي من الدائن ($creditorName) المبلغ المذكور أعلاه وقدره ($origText) — $origWords — ديناً صحيحاً ثابتاً في ذمتي، وأتعهد بردّه كاملاً في الموعد المحدد دون مماطلة أو إنكار.")
            appendLine("--------------------------------------------------")
            appendLine("ثالثاً — سجل الدفعات وكشف الحساب:")
            if (payments.isEmpty()) {
                appendLine("لا توجد دفعات سداد مسجلة حتى تاريخ إصدار هذا الكشف.")
            } else {
                payments.sortedBy { it.paidAtEpochMs }.forEachIndexed { idx, p ->
                    val pAmt = MoneyFormatter.format(p.principalPaid, p.currencyCode, useArabicDigits)
                    val noteSuffix = if (p.note.isNotBlank()) " — ${p.note}" else ""
                    appendLine("${idx + 1}) ${formatDateTime(p.paidAtEpochMs)} | دفعة: $pAmt$noteSuffix")
                }
            }
            appendLine("--------------------------------------------------")
            appendLine("إجمالي المسدّد: $paidText")
            appendLine("الرصيد المتبقي حالياً: $remText ($remWords)")
            appendLine("--------------------------------------------------")
            appendLine("رابعاً — سجل التوثيق الإلكتروني:")
            appendLine("• إرسال رسالة الإثبات: ${debt.proofSentAtEpochMs?.let { formatDateTime(it) } ?: "لم يُرسل بعد"}")
            appendLine("• تأكيد الإقرار الخطي: ${debt.proofConfirmedAtEpochMs?.let { formatDateTime(it) } ?: "بانتظار التأكيد"}")
            if (debt.proofConfirmationNote.isNotBlank()) appendLine("• ملاحظة التأكيد: ${debt.proofConfirmationNote}")
            appendLine("--------------------------------------------------")
            appendLine("خامساً — التواقيع الخطية (عند الطباعة والتوثيق الورقي):")
            appendLine("توقيع الدائن ($creditorName): _______________________")
            appendLine("توقيع المدين ($debtorName): _______________________")
            appendLine("توقيع الشاهد الأول: ___________________  الشاهد الثاني: ___________________")
        }
    }

    /**
     * Generates a comprehensive portfolio report covering ALL lent and borrowed debts,
     * totals per currency, net debt position, and legal verification status.
     */
    fun buildAllDebtsSummaryReport(
        debts: List<DebtEntity>,
        payments: List<DebtPaymentEntity>,
        userFullName: String,
        useArabicDigits: Boolean = false
    ): String {
        val nowStr = formatDateTime(System.currentTimeMillis())
        val lentActive = debts.filter {
            (it.direction == DebtDirection.LENT || it.direction == DebtDirection.COMPANY_RECEIVABLE) && it.status != DebtStatus.PAID
        }
        val borrowedActive = debts.filter {
            (it.direction == DebtDirection.BORROWED || it.direction == DebtDirection.COMPANY_PAYABLE) && it.status != DebtStatus.PAID
        }
        val paidDebts = debts.filter { it.status == DebtStatus.PAID }

        val lentTotalsByCur = lentActive.groupBy { it.currencyCode }
            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { acc, d -> acc.add(d.remainingAmount) } }
        val borrowedTotalsByCur = borrowedActive.groupBy { it.currencyCode }
            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { acc, d -> acc.add(d.remainingAmount) } }
        val allCurrencies = (lentTotalsByCur.keys + borrowedTotalsByCur.keys).distinct()

        val confirmedCount = debts.count { it.proofConfirmedAtEpochMs != null }
        val sentCount = debts.count { it.proofSentAtEpochMs != null && it.proofConfirmedAtEpochMs == null }
        val unverifiedCount = debts.count { it.proofSentAtEpochMs == null && it.proofConfirmedAtEpochMs == null }
        val paymentsByDebt = payments.groupBy { it.debtId }

        return buildString {
            appendLine("📊 *تقرير الديون والذمم الشامل — حساباتي*")
            if (userFullName.isNotBlank()) appendLine("👤 *صاحب السجل:* $userFullName")
            appendLine("🗓 *تاريخ التقرير:* $nowStr")
            appendLine("━━━━━━━━━━━━━━━━━━━━━━")
            appendLine("📈 *الملخص الإجمالي حسب العملة:*")
            if (allCurrencies.isEmpty()) {
                appendLine("لا توجد ديون نشطة حالياً.")
            } else {
                for (cur in allCurrencies) {
                    val l = lentTotalsByCur[cur] ?: BigDecimal.ZERO
                    val b = borrowedTotalsByCur[cur] ?: BigDecimal.ZERO
                    val net = l.subtract(b)
                    appendLine("• عملة $cur:")
                    appendLine("   🟢 لي عند الناس: ${MoneyFormatter.format(l, cur, useArabicDigits)}")
                    appendLine("   🔴 عليّ للناس: ${MoneyFormatter.format(b, cur, useArabicDigits)}")
                    appendLine("   ⚖️ صافي المركز: ${MoneyFormatter.format(net, cur, useArabicDigits)}")
                }
            }
            appendLine("━━━━━━━━━━━━━━━━━━━━━━")
            appendLine("🔐 *حالة التوثيق القانوني:*")
            appendLine("• مؤكد بالإقرار: $confirmedCount  |  أُرسل الإثبات: $sentCount  |  غير موثّق: $unverifiedCount")
            appendLine("━━━━━━━━━━━━━━━━━━━━━━")

            if (lentActive.isNotEmpty()) {
                appendLine("🟢 *أولاً: الديون التي لي عند الناس (${lentActive.size}):*")
                lentActive.forEachIndexed { idx, d ->
                    val statusTag = proofStatusLabel(d)
                    val rem = MoneyFormatter.format(d.remainingAmount, d.currencyCode, useArabicDigits)
                    val orig = MoneyFormatter.format(d.originalAmount, d.currencyCode, useArabicDigits)
                    val payCount = paymentsByDebt[d.id]?.size ?: 0
                    appendLine("${idx + 1}) ${d.counterpartyName} [${resolveDocumentNumber(d)}]")
                    appendLine("   • المتبقي: $rem (الأصل: $orig | دفعات: $payCount)")
                    appendLine("   • التوثيق: $statusTag | التاريخ: ${formatDateOnly(d.createdAtEpochMs)}")
                }
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
            }

            if (borrowedActive.isNotEmpty()) {
                appendLine("🔴 *ثانياً: الديون التي عليّ للناس (${borrowedActive.size}):*")
                borrowedActive.forEachIndexed { idx, d ->
                    val statusTag = proofStatusLabel(d)
                    val rem = MoneyFormatter.format(d.remainingAmount, d.currencyCode, useArabicDigits)
                    val orig = MoneyFormatter.format(d.originalAmount, d.currencyCode, useArabicDigits)
                    val payCount = paymentsByDebt[d.id]?.size ?: 0
                    appendLine("${idx + 1}) ${d.counterpartyName} [${resolveDocumentNumber(d)}]")
                    appendLine("   • المتبقي: $rem (الأصل: $orig | دفعات: $payCount)")
                    appendLine("   • التوثيق: $statusTag | التاريخ: ${formatDateOnly(d.createdAtEpochMs)}")
                }
                appendLine("━━━━━━━━━━━━━━━━━━━━━━")
            }

            if (paidDebts.isNotEmpty()) {
                appendLine("✅ *ثالثاً: الديون المسددة والمخالَص عليها (${paidDebts.size}):*")
                paidDebts.forEachIndexed { idx, d ->
                    val dirLabel = if (d.direction == DebtDirection.LENT || d.direction == DebtDirection.COMPANY_RECEIVABLE) "لي" else "عليّ"
                    val orig = MoneyFormatter.format(d.originalAmount, d.currencyCode, useArabicDigits)
                    appendLine("${idx + 1}) ${d.counterpartyName} ($dirLabel) — $orig — مسدّد بالكامل [${resolveDocumentNumber(d)}]")
                }
            }
            appendLine("— صادر عبر تطبيق حساباتي (HESABATI)")
        }
    }

    fun proofStatusLabel(debt: DebtEntity): String = when {
        debt.proofConfirmedAtEpochMs != null -> "موثّق ومؤكد قانونياً ✓"
        debt.proofSentAtEpochMs != null -> "تم إرسال الإثبات (بانتظار التأكيد)"
        else -> "غير موثّق بعد"
    }

    suspend fun buildDebtProofWhatsAppMessageAsync(
        debt: DebtEntity,
        userFullName: String,
        userNationalId: String = "",
        payments: List<DebtPaymentEntity> = emptyList(),
        useArabicDigits: Boolean = false
    ): String = withContext(Dispatchers.Default) {
        buildDebtProofWhatsAppMessage(debt, userFullName, userNationalId, payments, useArabicDigits)
    }

    suspend fun buildAllDebtsSummaryReportAsync(
        debts: List<DebtEntity>,
        payments: List<DebtPaymentEntity>,
        userFullName: String,
        useArabicDigits: Boolean = false
    ): String = withContext(Dispatchers.Default) {
        buildAllDebtsSummaryReport(debts, payments, userFullName, useArabicDigits)
    }

    suspend fun buildDebtStatementPdfBodyAsync(
        debt: DebtEntity,
        payments: List<DebtPaymentEntity>,
        userFullName: String,
        userNationalId: String = "",
        useArabicDigits: Boolean = false
    ): String = withContext(Dispatchers.Default) {
        buildDebtStatementPdfBody(debt, payments, userFullName, userNationalId, useArabicDigits)
    }
}
