package com.example.hesabati.core.accounting

import com.example.hesabati.core.database.ExchangeRateEntity
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.ArrayDeque

/**
 * Deterministic Offline Manual Exchange Rate Resolver.
 * Supports Direct, Inverse, and Cross-Rate (via pivot currency) resolution strictly from user-entered rates.
 * NEVER fabricates or guesses exchange rates when manual rates are missing.
 */
object ExchangeRateResolver {

    enum class ResolutionKind {
        IDENTITY,
        DIRECT,
        INVERSE,
        CROSS
    }

    data class ResolvedRate(
        val fromCurrency: String,
        val toCurrency: String,
        val rate: BigDecimal,
        val kind: ResolutionKind,
        val effectiveDateEpochMs: Long?,
        val pivotCurrency: String? = null
    )

    data class ValuationResult(
        val targetCurrency: String,
        val convertedTotal: BigDecimal,
        val missingCurrencies: List<String>,
        val unconvertedBalances: Map<String, BigDecimal>,
        val isComplete: Boolean
    ) {
        companion object {
            fun empty(targetCurrency: String) = ValuationResult(
                targetCurrency = targetCurrency,
                convertedTotal = BigDecimal.ZERO,
                missingCurrencies = emptyList(),
                unconvertedBalances = emptyMap(),
                isComplete = true
            )
        }
    }

    private val PREFERRED_PIVOTS = listOf("USD", "EUR", "SAR", "AED", "SYP", "TRY")

    /**
     * Resolves the conversion multiplier such that `amountInFrom * rate = amountInTo`.
     * Returns `null` if no valid manual direct, inverse, or cross-rate path exists.
     */
    fun resolveRate(
        fromCurrency: String,
        toCurrency: String,
        rates: List<ExchangeRateEntity>,
        asOfEpochMs: Long? = null
    ): ResolvedRate? {
        val from = fromCurrency.trim().uppercase()
        val to = toCurrency.trim().uppercase()
        if (from.isBlank() || to.isBlank()) return null
        if (from == to) {
            return ResolvedRate(from, to, BigDecimal.ONE, ResolutionKind.IDENTITY, asOfEpochMs)
        }

        val eligible = rates
            .filter { r ->
                r.rate > BigDecimal.ZERO &&
                    (asOfEpochMs == null || r.effectiveDateEpochMs <= asOfEpochMs)
            }
            .sortedWith(compareByDescending<ExchangeRateEntity> { it.effectiveDateEpochMs }.thenByDescending { it.createdAtEpochMs })

        if (eligible.isEmpty()) return null

        // Deduplicate to latest manual rate per ordered pair (from -> to)
        val latestByPair = linkedMapOf<Pair<String, String>, ExchangeRateEntity>()
        for (r in eligible) {
            val pair = r.fromCurrency.trim().uppercase() to r.toCurrency.trim().uppercase()
            if (pair.first != pair.second && !latestByPair.containsKey(pair)) {
                latestByPair[pair] = r
            }
        }

        // 1. Direct rate
        latestByPair[from to to]?.let { direct ->
            return ResolvedRate(
                fromCurrency = from,
                toCurrency = to,
                rate = direct.rate,
                kind = ResolutionKind.DIRECT,
                effectiveDateEpochMs = direct.effectiveDateEpochMs
            )
        }

        // 2. Inverse rate
        latestByPair[to to from]?.let { inv ->
            val invRate = BigDecimal.ONE.divide(inv.rate, 8, RoundingMode.HALF_UP)
            return ResolvedRate(
                fromCurrency = from,
                toCurrency = to,
                rate = invRate,
                kind = ResolutionKind.INVERSE,
                effectiveDateEpochMs = inv.effectiveDateEpochMs
            )
        }

        // 3. Cross rate via pivot currency (single intermediate hop preferred, deterministic pivot order)
        val adjacency = linkedMapOf<String, MutableList<Pair<String, Pair<BigDecimal, Long>>>>()
        for ((pair, entity) in latestByPair) {
            val (a, b) = pair
            adjacency.getOrPut(a) { mutableListOf() } += b to (entity.rate to entity.effectiveDateEpochMs)
            val invRate = BigDecimal.ONE.divide(entity.rate, 10, RoundingMode.HALF_UP)
            adjacency.getOrPut(b) { mutableListOf() } += a to (invRate to entity.effectiveDateEpochMs)
        }

        // Try preferred pivots first for deterministic 1-hop cross rate (e.g. SYP -> USD -> EUR)
        val fromNeighbors = adjacency[from].orEmpty().associate { it.first to it.second }
        for (pivot in PREFERRED_PIVOTS) {
            if (pivot == from || pivot == to) continue
            val leg1 = fromNeighbors[pivot] ?: continue
            val leg2 = adjacency[pivot].orEmpty().firstOrNull { it.first == to }?.second ?: continue
            val crossRate = leg1.first.multiply(leg2.first).setScale(8, RoundingMode.HALF_UP)
            if (crossRate > BigDecimal.ZERO) {
                return ResolvedRate(
                    fromCurrency = from,
                    toCurrency = to,
                    rate = crossRate,
                    kind = ResolutionKind.CROSS,
                    effectiveDateEpochMs = minOf(leg1.second, leg2.second),
                    pivotCurrency = pivot
                )
            }
        }

        // Fallback BFS up to 2 hops across any user-entered manual pivot
        val visited = mutableSetOf(from)
        val queue = ArrayDeque<Triple<String, BigDecimal, Long>>()
        val parentPivot = mutableMapOf<String, String>()
        val depthMap = mutableMapOf(from to 0)
        queue.add(Triple(from, BigDecimal.ONE, Long.MAX_VALUE))

        while (queue.isNotEmpty()) {
            val (cur, accRate, minTs) = queue.removeFirst()
            val depth = depthMap[cur] ?: 0
            if (depth >= 2) continue
            val edges = adjacency[cur].orEmpty()
            for ((next, edgeInfo) in edges) {
                if (next in visited) continue
                val nextRate = accRate.multiply(edgeInfo.first).setScale(8, RoundingMode.HALF_UP)
                val nextTs = minOf(minTs, edgeInfo.second)
                if (next == to && nextRate > BigDecimal.ZERO) {
                    return ResolvedRate(
                        fromCurrency = from,
                        toCurrency = to,
                        rate = nextRate,
                        kind = ResolutionKind.CROSS,
                        effectiveDateEpochMs = if (nextTs == Long.MAX_VALUE) null else nextTs,
                        pivotCurrency = cur
                    )
                }
                visited += next
                depthMap[next] = depth + 1
                parentPivot[next] = cur
                queue.add(Triple(next, nextRate, nextTs))
            }
        }

        return null
    }

    /**
     * Converts a single amount to [targetCurrency], returning null when no manual rate exists.
     */
    fun convertOrNull(
        amount: BigDecimal,
        fromCurrency: String,
        targetCurrency: String,
        rates: List<ExchangeRateEntity>,
        scale: Int = 2,
        asOfEpochMs: Long? = null
    ): BigDecimal? {
        if (amount.compareTo(BigDecimal.ZERO) == 0) return BigDecimal.ZERO
        val resolved = resolveRate(fromCurrency, targetCurrency, rates, asOfEpochMs) ?: return null
        return amount.multiply(resolved.rate).setScale(scale, RoundingMode.HALF_UP)
    }

    /**
     * Evaluates a multi-currency map of balances into [targetCurrency], strictly reporting
     * any missing manual exchange rates and unconverted original balances instead of silently zeroing them.
     */
    fun evaluateBalances(
        balancesByCurrency: Map<String, BigDecimal>,
        targetCurrency: String,
        rates: List<ExchangeRateEntity>,
        asOfEpochMs: Long? = null
    ): ValuationResult {
        val target = targetCurrency.trim().uppercase()
        var convertedTotal = BigDecimal.ZERO
        val missing = linkedSetOf<String>()
        val unconverted = linkedMapOf<String, BigDecimal>()

        for ((rawCur, amount) in balancesByCurrency) {
            if (amount.compareTo(BigDecimal.ZERO) == 0) continue
            val cur = rawCur.trim().uppercase()
            val converted = convertOrNull(amount, cur, target, rates, scale = 2, asOfEpochMs = asOfEpochMs)
            if (converted != null) {
                convertedTotal = convertedTotal.add(converted)
            } else {
                missing += cur
                unconverted[cur] = (unconverted[cur] ?: BigDecimal.ZERO).add(amount)
            }
        }

        return ValuationResult(
            targetCurrency = target,
            convertedTotal = convertedTotal.setScale(2, RoundingMode.HALF_UP),
            missingCurrencies = missing.toList(),
            unconvertedBalances = unconverted,
            isComplete = missing.isEmpty()
        )
    }

    /**
     * Merges multiple ValuationResults (e.g., cash + gold + receivables - liabilities)
     * preserving complete missing-rate visibility.
     */
    fun combineCompleteness(
        targetCurrency: String,
        convertedTotal: BigDecimal,
        parts: List<ValuationResult>
    ): ValuationResult {
        val missing = linkedSetOf<String>()
        val unconverted = linkedMapOf<String, BigDecimal>()
        for (p in parts) {
            missing.addAll(p.missingCurrencies)
            p.unconvertedBalances.forEach { (cur, amt) ->
                unconverted[cur] = (unconverted[cur] ?: BigDecimal.ZERO).add(amt)
            }
        }
        return ValuationResult(
            targetCurrency = targetCurrency,
            convertedTotal = convertedTotal.setScale(2, RoundingMode.HALF_UP),
            missingCurrencies = missing.toList(),
            unconvertedBalances = unconverted,
            isComplete = missing.isEmpty()
        )
    }
}
