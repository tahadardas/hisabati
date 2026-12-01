package com.example.hesabati.core.money

import com.example.hesabati.core.database.CurrencyEntity
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * V3 FIX 08: Centralized Currency-Precision Factory.
 * - Resolves currency scale strictly from [CurrencyEntity.decimalPlaces] (never blindly falls back to 2 for custom currencies).
 * - Distinguishes strictly between:
 *   1. User-entered manual amounts ([createMoney] / [validateAmount]): REJECTS excess fractional digits loudly instead of silently rounding!
 *   2. Calculated amounts ([roundCalculatedAmount]): rounds using [Money.MONEY_MATH_CONTEXT] to exact currency scale.
 */
object MoneyFactory {

    private val CURRENCY_CODE_REGEX = Regex("^[A-Z0-9]{2,8}$")

    fun normalizeCurrencyCode(rawCode: String): String {
        val normalized = ArabicTextUtils.normalizeDigitsToEnglish(rawCode).trim().uppercase(Locale.ROOT)
        require(normalized.isNotBlank() && CURRENCY_CODE_REGEX.matches(normalized)) {
            "رمز العملة غير صالح: '$rawCode' (يجب أن يتكون من 2 إلى 8 أحرف إنجليزية أو أرقام)"
        }
        return normalized
    }

    /**
     * Resolves exact decimal precision from the persisted [currencies] catalog.
     * Throws [IllegalArgumentException] if [requireKnownCurrency] is true and currency is not registered.
     */
    fun resolveScale(
        currencyCode: String,
        currencies: Map<String, CurrencyEntity>,
        requireKnownCurrency: Boolean = true
    ): Int {
        val normalized = normalizeCurrencyCode(currencyCode)
        val entity = currencies[normalized]
        if (entity != null) {
            return entity.decimalPlaces.coerceIn(0, 6)
        }
        if (requireKnownCurrency) {
            throw IllegalArgumentException("العملة غير معرفة في النظام: $normalized")
        }
        return IsoCurrencies.defaultScale(normalized).coerceIn(0, 6)
    }

    fun resolveScaleFromList(
        currencyCode: String,
        currencies: List<CurrencyEntity>,
        requireKnownCurrency: Boolean = true
    ): Int {
        val normalized = normalizeCurrencyCode(currencyCode)
        val entity = currencies.firstOrNull { it.code.equals(normalized, ignoreCase = true) }
        if (entity != null) {
            return entity.decimalPlaces.coerceIn(0, 6)
        }
        if (requireKnownCurrency) {
            throw IllegalArgumentException("العملة غير معرفة في النظام: $normalized")
        }
        return IsoCurrencies.defaultScale(normalized).coerceIn(0, 6)
    }

    /**
     * Validates a manually entered amount against the currency's exact [decimalPlaces].
     * NEVER silently rounds away excess user-entered fractional digits!
     */
    fun validateAmount(
        amount: BigDecimal,
        currencyCode: String,
        scale: Int,
        allowZero: Boolean = false,
        allowNegative: Boolean = false
    ): BigDecimal {
        val normalizedCode = normalizeCurrencyCode(currencyCode)
        val validScale = scale.coerceIn(0, 6)
        Money.checkBounds(amount)
        if (!allowNegative && amount.compareTo(BigDecimal.ZERO) < 0) {
            throw IllegalArgumentException("المبلغ لا يمكن أن يكون سالباً ($normalizedCode)")
        }
        if (!allowZero && amount.compareTo(BigDecimal.ZERO) == 0) {
            throw IllegalArgumentException("المبلغ يجب أن يكون أكبر من صفر ($normalizedCode)")
        }
        val stripped = amount.stripTrailingZeros()
        val effectiveFractionDigits = if (stripped.compareTo(BigDecimal.ZERO) == 0) {
            0
        } else {
            stripped.scale().coerceAtLeast(0)
        }
        if (effectiveFractionDigits > validScale) {
            val scaleDesc = if (validScale == 0) "لا تقبل منازل عشرية" else "تقبل حتى $validScale منازل عشرية فقط"
            throw IllegalArgumentException(
                "دقة المبلغ المدخل (${amount.toPlainString()}) غير مسموح بها للعملة $normalizedCode — هذه العملة $scaleDesc"
            )
        }
        return amount.setScale(validScale, RoundingMode.UNNECESSARY)
    }

    /**
     * Creates a validated [Money] instance for a manually entered amount using exact [CurrencyEntity] scale.
     */
    fun createMoney(
        amount: BigDecimal,
        currencyCode: String,
        currencies: Map<String, CurrencyEntity>,
        allowZero: Boolean = false,
        allowNegative: Boolean = false,
        requireKnownCurrency: Boolean = true
    ): Money {
        val normalized = normalizeCurrencyCode(currencyCode)
        val scale = resolveScale(normalized, currencies, requireKnownCurrency)
        val exact = validateAmount(amount, normalized, scale, allowZero, allowNegative)
        return Money(exact, normalized, scale)
    }

    /**
     * Creates a validated [Money] instance using an already resolved [scale].
     */
    fun createMoneyWithScale(
        amount: BigDecimal,
        currencyCode: String,
        scale: Int,
        allowZero: Boolean = false,
        allowNegative: Boolean = false
    ): Money {
        val normalized = normalizeCurrencyCode(currencyCode)
        val exact = validateAmount(amount, normalized, scale, allowZero, allowNegative)
        return Money(exact, normalized, scale.coerceIn(0, 6))
    }

    /**
     * Rounds a CALCULATED monetary value (e.g., FX conversion, cost basis allocation, commission, P&L)
     * strictly according to currency precision without silently corrupting manual inputs.
     */
    fun roundCalculatedAmount(
        calculatedAmount: BigDecimal,
        currencyCode: String,
        scale: Int
    ): BigDecimal {
        normalizeCurrencyCode(currencyCode)
        val validScale = scale.coerceIn(0, 6)
        val rounded = calculatedAmount.setScale(validScale, RoundingMode.HALF_UP)
        Money.checkBounds(rounded)
        return rounded
    }

    fun roundCalculatedMoney(
        calculatedAmount: BigDecimal,
        currencyCode: String,
        scale: Int
    ): Money {
        val normalized = normalizeCurrencyCode(currencyCode)
        val rounded = roundCalculatedAmount(calculatedAmount, normalized, scale)
        return Money(rounded, normalized, scale.coerceIn(0, 6))
    }
}
