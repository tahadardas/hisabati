package com.example.hesabati.core.money

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Immutable Currency Value Object supporting ISO 4217 and custom user-defined currencies.
 */
data class CurrencyDef(
    val code: String,
    val nameAr: String,
    val nameEn: String,
    val symbol: String,
    val decimalPlaces: Int = 2,
    val denominations: List<String> = emptyList(),
    val isActive: Boolean = true,
    val isCustom: Boolean = false
) {
    init {
        require(code.isNotBlank() && code.length <= 8) { "رمز العملة غير صالح" }
        require(decimalPlaces in 0..6) { "عدد المنازل العشرية يجب أن يكون بين 0 و 6" }
    }

    val roundingMode: RoundingMode get() = RoundingMode.HALF_UP
}

/**
 * Immutable Money Value Object strictly backed by BigDecimal.
 * Prohibits Float/Double arithmetic and blocks direct addition of mismatched currencies.
 */
data class Money(
    val amount: BigDecimal,
    val currencyCode: String,
    val scale: Int = IsoCurrencies.defaultScale(currencyCode)
) : Comparable<Money> {

    val normalizedAmount: BigDecimal = amount.setScale(scale, RoundingMode.HALF_UP)

    operator fun plus(other: Money): Money {
        requireSameCurrency(other)
        val result = normalizedAmount.add(other.normalizedAmount)
        checkBounds(result)
        return Money(result, currencyCode, scale)
    }

    operator fun minus(other: Money): Money {
        requireSameCurrency(other)
        val result = normalizedAmount.subtract(other.normalizedAmount)
        checkBounds(result)
        return Money(result, currencyCode, scale)
    }

    operator fun unaryMinus(): Money = Money(normalizedAmount.negate(), currencyCode, scale)

    fun multiply(factor: BigDecimal): Money {
        val result = normalizedAmount.multiply(factor, MONEY_MATH_CONTEXT).setScale(scale, RoundingMode.HALF_UP)
        checkBounds(result)
        return Money(result, currencyCode, scale)
    }

    fun divide(divisor: BigDecimal): Money {
        require(divisor.compareTo(BigDecimal.ZERO) != 0) { "لا يمكن القسمة على صفر" }
        val result = normalizedAmount.divide(divisor, scale, RoundingMode.HALF_UP)
        checkBounds(result)
        return Money(result, currencyCode, scale)
    }

    fun isZero(): Boolean = normalizedAmount.compareTo(BigDecimal.ZERO) == 0
    fun isPositive(): Boolean = normalizedAmount.compareTo(BigDecimal.ZERO) > 0
    fun isNegative(): Boolean = normalizedAmount.compareTo(BigDecimal.ZERO) < 0
    fun abs(): Money = Money(normalizedAmount.abs(), currencyCode, scale)

    fun toDbString(): String = normalizedAmount.stripTrailingZeros().let {
        if (it.compareTo(BigDecimal.ZERO) == 0) "0" else it.toPlainString()
    }

    override fun compareTo(other: Money): Int {
        requireSameCurrency(other)
        return normalizedAmount.compareTo(other.normalizedAmount)
    }

    private fun requireSameCurrency(other: Money) {
        require(currencyCode.equals(other.currencyCode, ignoreCase = true)) {
            "لا يمكن جمع أو مقارنة عملتين مختلفتين مباشرة: $currencyCode و ${other.currencyCode}"
        }
    }

    companion object {
        val MONEY_MATH_CONTEXT: MathContext = MathContext(24, RoundingMode.HALF_UP)
        private val MAX_ALLOWED = BigDecimal("999999999999999.999999")
        private val MIN_ALLOWED = MAX_ALLOWED.negate()

        fun zero(currencyCode: String): Money = Money(BigDecimal.ZERO, currencyCode)

        fun of(value: String, currencyCode: String): Money {
            val cleaned = ArabicTextUtils.normalizeDigitsToEnglish(value).replace(",", "").trim()
            val bd = try {
                BigDecimal(cleaned)
            } catch (e: NumberFormatException) {
                throw IllegalArgumentException("صيغة المبلغ غير صحيحة: $value")
            }
            checkBounds(bd)
            return Money(bd, currencyCode)
        }

        fun of(value: Long, currencyCode: String): Money = Money(BigDecimal.valueOf(value), currencyCode)

        fun checkBounds(value: BigDecimal) {
            require(value <= MAX_ALLOWED && value >= MIN_ALLOWED) {
                "المبلغ يتجاوز الحدود المحاسبية المسموح بها"
            }
        }
    }
}

/**
 * Immutable ExchangeRate Value Object. All rates in HESABATI are manual.
 */
data class ExchangeRate(
    val id: String,
    val fromCurrency: String,
    val toCurrency: String,
    val rate: BigDecimal,
    val buyRate: BigDecimal? = null,
    val sellRate: BigDecimal? = null,
    val effectiveDateEpochMs: Long,
    val sourceNote: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis()
) {
    init {
        require(fromCurrency != toCurrency) { "العملة المصدر والهدف متطابقتان" }
        require(rate > BigDecimal.ZERO) { "سعر الصرف يجب أن يكون أكبر من صفر" }
    }

    fun convert(money: Money, targetScale: Int = IsoCurrencies.defaultScale(toCurrency)): Money {
        require(money.currencyCode.equals(fromCurrency, ignoreCase = true)) {
            "عملة المبلغ ${money.currencyCode} لا تطابق عملة السعر المصدر $fromCurrency"
        }
        val converted = money.normalizedAmount.multiply(rate, Money.MONEY_MATH_CONTEXT)
            .setScale(targetScale, RoundingMode.HALF_UP)
        Money.checkBounds(converted)
        return Money(converted, toCurrency, targetScale)
    }

    fun inverse(): ExchangeRate = ExchangeRate(
        id = "${id}_inv",
        fromCurrency = toCurrency,
        toCurrency = fromCurrency,
        rate = BigDecimal.ONE.divide(rate, Money.MONEY_MATH_CONTEXT),
        buyRate = sellRate?.let { if (it > BigDecimal.ZERO) BigDecimal.ONE.divide(it, Money.MONEY_MATH_CONTEXT) else null },
        sellRate = buyRate?.let { if (it > BigDecimal.ZERO) BigDecimal.ONE.divide(it, Money.MONEY_MATH_CONTEXT) else null },
        effectiveDateEpochMs = effectiveDateEpochMs,
        sourceNote = sourceNote,
        createdAtEpochMs = createdAtEpochMs
    )
}

/**
 * Formats monetary amounts with thousands separators, optional Arabic-Indic numerals, and privacy masking.
 */
object MoneyFormatter {
    fun format(
        amount: BigDecimal,
        currencyCode: String,
        useArabicDigits: Boolean = false,
        hideBalances: Boolean = false,
        includeSymbol: Boolean = true,
        scaleOverride: Int? = null
    ): String {
        if (hideBalances) return if (includeSymbol) "•••••• $currencyCode" else "••••••"
        val scale = scaleOverride ?: IsoCurrencies.defaultScale(currencyCode)
        val symbols = DecimalFormatSymbols(Locale.US).apply {
            groupingSeparator = ','
            decimalSeparator = '.'
        }
        val pattern = if (scale == 0) "#,##0" else "#,##0." + "0".repeat(scale)
        val df = DecimalFormat(pattern, symbols)
        val formattedNumber = df.format(amount.setScale(scale, RoundingMode.HALF_UP))
        val localizedNumber = if (useArabicDigits) ArabicTextUtils.toArabicIndicDigits(formattedNumber) else formattedNumber
        return if (includeSymbol) "$localizedNumber $currencyCode" else localizedNumber
    }

    fun format(
        money: Money,
        useArabicDigits: Boolean = false,
        hideBalances: Boolean = false,
        includeSymbol: Boolean = true
    ): String = format(money.normalizedAmount, money.currencyCode, useArabicDigits, hideBalances, includeSymbol, money.scale)

    fun formatPlain(
        amount: BigDecimal,
        decimals: Int = 2,
        useArabicDigits: Boolean = false
    ): String {
        val symbols = DecimalFormatSymbols(Locale.US).apply {
            groupingSeparator = ','
            decimalSeparator = '.'
        }
        val pattern = if (decimals == 0) "#,##0" else "#,##0." + "#".repeat(decimals)
        val raw = DecimalFormat(pattern, symbols).format(amount.setScale(decimals, RoundingMode.HALF_UP))
        return if (useArabicDigits) ArabicTextUtils.toArabicIndicDigits(raw) else raw
    }
}

/**
 * Arabic text normalization for fast customer/transaction search and numeral conversion.
 */
object ArabicTextUtils {
    private val arabicDigits = charArrayOf('٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩')
    private val persianDigits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

    fun normalizeDigitsToEnglish(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val arIdx = arabicDigits.indexOf(ch)
            val faIdx = persianDigits.indexOf(ch)
            when {
                arIdx >= 0 -> sb.append(('0'.code + arIdx).toChar())
                faIdx >= 0 -> sb.append(('0'.code + faIdx).toChar())
                ch == '٬' -> sb.append(',')
                ch == '٫' -> sb.append('.')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun toArabicIndicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '0'..'9') {
                sb.append(arabicDigits[ch - '0'])
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Normalizes common Arabic spelling variations (أ/إ/آ -> ا, ة -> ه, ى -> ي, strips tashkeel/tatweel)
     * for instant tolerant search across customers and transactions.
     */
    fun normalizeArabicSearch(input: String): String {
        val cleaned = normalizeDigitsToEnglish(input).lowercase(Locale.ROOT).trim()
        val sb = StringBuilder(cleaned.length)
        for (ch in cleaned) {
            when (ch) {
                'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                'ة' -> sb.append('ه')
                'ى' -> sb.append('ي')
                'ؤ' -> sb.append('و')
                'ئ' -> sb.append('ي')
                'ـ' -> Unit // tatweel
                in '\u064B'..'\u065F', '\u0670' -> Unit // diacritics
                else -> sb.append(ch)
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ")
    }

    fun normalizePhone(phone: String): String {
        val digits = normalizeDigitsToEnglish(phone).filter { it.isDigit() || it == '+' }
        return when {
            digits.startsWith("00") -> "+" + digits.drop(2)
            else -> digits
        }
    }
}

/**
 * Standard ISO 4217 currency catalog with pre-configured regional denominations for cash counting.
 */
object IsoCurrencies {
    val defaultCurrencies: List<CurrencyDef> = listOf(
        CurrencyDef(
            code = "USD", nameAr = "دولار أمريكي", nameEn = "US Dollar", symbol = "$", decimalPlaces = 2,
            denominations = listOf("100", "50", "20", "10", "5", "2", "1")
        ),
        CurrencyDef(
            code = "SYP", nameAr = "ليرة سورية", nameEn = "Syrian Pound", symbol = "ل.س", decimalPlaces = 0,
            denominations = listOf("5000", "2000", "1000", "500", "200", "100")
        ),
        CurrencyDef(
            code = "EUR", nameAr = "يورو", nameEn = "Euro", symbol = "€", decimalPlaces = 2,
            denominations = listOf("500", "200", "100", "50", "20", "10", "5")
        ),
        CurrencyDef(
            code = "SAR", nameAr = "ريال سعودي", nameEn = "Saudi Riyal", symbol = "ر.س", decimalPlaces = 2,
            denominations = listOf("500", "200", "100", "50", "20", "10", "5", "1")
        ),
        CurrencyDef(
            code = "AED", nameAr = "درهم إماراتي", nameEn = "UAE Dirham", symbol = "د.إ", decimalPlaces = 2,
            denominations = listOf("1000", "500", "200", "100", "50", "20", "10", "5")
        ),
        CurrencyDef(
            code = "TRY", nameAr = "ليرة تركية", nameEn = "Turkish Lira", symbol = "₺", decimalPlaces = 2,
            denominations = listOf("200", "100", "50", "20", "10", "5")
        ),
        CurrencyDef(
            code = "JOD", nameAr = "دينار أردني", nameEn = "Jordanian Dinar", symbol = "د.أ", decimalPlaces = 3,
            denominations = listOf("50", "20", "10", "5", "1")
        ),
        CurrencyDef(
            code = "GBP", nameAr = "جنيه إسترليني", nameEn = "British Pound", symbol = "£", decimalPlaces = 2,
            denominations = listOf("50", "20", "10", "5")
        ),
        CurrencyDef(
            code = "CHF", nameAr = "فرنك سويسري", nameEn = "Swiss Franc", symbol = "CHF", decimalPlaces = 2,
            denominations = listOf("1000", "200", "100", "50", "20", "10")
        ),
        CurrencyDef(
            code = "EGP", nameAr = "جنيه مصري", nameEn = "Egyptian Pound", symbol = "ج.م", decimalPlaces = 2,
            denominations = listOf("200", "100", "50", "20", "10", "5")
        ),
        CurrencyDef(
            code = "KWD", nameAr = "دينار كويتي", nameEn = "Kuwaiti Dinar", symbol = "د.ك", decimalPlaces = 3,
            denominations = listOf("20", "10", "5", "1", "0.5", "0.25")
        ),
        CurrencyDef(
            code = "QAR", nameAr = "ريال قطري", nameEn = "Qatari Riyal", symbol = "ر.ق", decimalPlaces = 2,
            denominations = listOf("500", "200", "100", "50", "10", "5", "1")
        ),
        CurrencyDef(
            code = "IQD", nameAr = "دينار عراقي", nameEn = "Iraqi Dinar", symbol = "د.ع", decimalPlaces = 0,
            denominations = listOf("50000", "25000", "10000", "5000", "1000", "500", "250")
        ),
        CurrencyDef(
            code = "LBP", nameAr = "ليرة لبنانية", nameEn = "Lebanese Pound", symbol = "ل.ل", decimalPlaces = 0,
            denominations = listOf("100000", "50000", "20000", "10000", "5000", "1000")
        )
    )

    private val scaleMap: Map<String, Int> = defaultCurrencies.associate { it.code to it.decimalPlaces }

    fun defaultScale(code: String): Int = scaleMap[code.uppercase(Locale.ROOT)] ?: 2

    fun resolveScale(code: String, customScales: Map<String, Int> = emptyMap()): Int {
        val normalized = code.trim().uppercase(Locale.ROOT)
        return (customScales[normalized] ?: defaultScale(normalized)).coerceIn(0, 6)
    }

    fun round(amount: BigDecimal, scale: Int): BigDecimal {
        return amount.setScale(scale.coerceIn(0, 6), RoundingMode.HALF_UP)
    }

    fun round(amount: BigDecimal, code: String, customScales: Map<String, Int> = emptyMap()): BigDecimal {
        val scale = resolveScale(code, customScales)
        return amount.setScale(scale, RoundingMode.HALF_UP)
    }

    fun find(code: String): CurrencyDef? = defaultCurrencies.firstOrNull { it.code.equals(code, ignoreCase = true) }
}
