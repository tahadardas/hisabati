package com.example.hesabati.core.accounting

import com.example.hesabati.core.database.ExchangeRateEntity
import com.example.hesabati.core.money.IsoCurrencies
import com.example.hesabati.core.money.Money
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * Deterministic Offline Manual Exchange Rate Resolver (V3 FIX 11 & FIX 40).
 * - Uses [Money.MONEY_MATH_CONTEXT] (24 significant digits) for all intermediate rate math so tiny inverse rates
 *   never collapse to zero, while final amounts are rounded strictly to target currency decimalPlaces.
 * - Provides [ExchangeRateGraphSnapshot] cached by `(rateRevision, asOfEpochMs)` so UI valuation passes
 *   NEVER re-sort all exchange rates or rebuild adjacency graphs per wallet/gold lot/debt!
 * - NEVER fabricates or guesses exchange rates when manual rates are missing.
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
    private val RATE_MATH_CONTEXT = Money.MONEY_MATH_CONTEXT

    /**
     * V3 FIX 40: Pre-built immutable FX graph snapshot for a specific `(rateRevision, asOfEpochMs)`.
     * Caches resolved pair multipliers in O(1) after first lookup.
     */
    class ExchangeRateGraphSnapshot(
        val rateRevision: Long,
        val asOfEpochMs: Long?,
        private val latestByPair: Map<Pair<String, String>, ExchangeRateEntity>,
        private val adjacency: Map<String, List<Pair<String, Pair<BigDecimal, Long>>>>
    ) {
        private val resolvedPairCache = ConcurrentHashMap<Pair<String, String>, ResolvedRate?>()
        private val missingSentinel = ResolvedRate("__MISS__", "__MISS__", BigDecimal.ONE, ResolutionKind.IDENTITY, null)
        private val pairCacheInternal = ConcurrentHashMap<Pair<String, String>, ResolvedRate>()

        fun resolveRate(fromCurrency: String, toCurrency: String): ResolvedRate? {
            val from = fromCurrency.trim().uppercase()
            val to = toCurrency.trim().uppercase()
            if (from.isBlank() || to.isBlank()) return null
            if (from == to) {
                return ResolvedRate(from, to, BigDecimal.ONE, ResolutionKind.IDENTITY, asOfEpochMs)
            }
            val key = from to to
            pairCacheInternal[key]?.let { cached ->
                return if (cached === missingSentinel) null else cached
            }
            val computed = computeRate(from, to)
            pairCacheInternal[key] = computed ?: missingSentinel
            return computed
        }

        private fun computeRate(from: String, to: String): ResolvedRate? {
            if (latestByPair.isEmpty()) return null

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

            // 2. Inverse rate (high-precision 24 significant digits)
            latestByPair[to to from]?.let { inv ->
                val invRate = BigDecimal.ONE.divide(inv.rate, RATE_MATH_CONTEXT)
                if (invRate > BigDecimal.ZERO) {
                    return ResolvedRate(
                        fromCurrency = from,
                        toCurrency = to,
                        rate = invRate,
                        kind = ResolutionKind.INVERSE,
                        effectiveDateEpochMs = inv.effectiveDateEpochMs
                    )
                }
            }

            // 3. Preferred 1-hop pivot cross rate
            val fromNeighbors = adjacency[from].orEmpty().associate { it.first to it.second }
            for (pivot in PREFERRED_PIVOTS) {
                if (pivot == from || pivot == to) continue
                val leg1 = fromNeighbors[pivot] ?: continue
                val leg2 = adjacency[pivot].orEmpty().firstOrNull { it.first == to }?.second ?: continue
                val crossRate = leg1.first.multiply(leg2.first, RATE_MATH_CONTEXT)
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

            // 4. Fallback BFS up to 2 hops
            val visited = mutableSetOf(from)
            val queue = ArrayDeque<Triple<String, BigDecimal, Long>>()
            val depthMap = mutableMapOf(from to 0)
            queue.add(Triple(from, BigDecimal.ONE, Long.MAX_VALUE))

            while (queue.isNotEmpty()) {
                val (cur, accRate, minTs) = queue.removeFirst()
                val depth = depthMap[cur] ?: 0
                if (depth >= 2) continue
                val edges = adjacency[cur].orEmpty()
                for ((next, edgeInfo) in edges) {
                    if (next in visited) continue
                    val nextRate = accRate.multiply(edgeInfo.first, RATE_MATH_CONTEXT)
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
                    queue.add(Triple(next, nextRate, nextTs))
                }
            }
            return null
        }

        fun convertOrNull(
            amount: BigDecimal,
            fromCurrency: String,
            targetCurrency: String,
            scale: Int = IsoCurrencies.defaultScale(targetCurrency)
        ): BigDecimal? {
            if (amount.compareTo(BigDecimal.ZERO) == 0) {
                return BigDecimal.ZERO.setScale(scale.coerceIn(0, 6), RoundingMode.HALF_UP)
            }
            val resolved = resolveRate(fromCurrency, targetCurrency) ?: return null
            return amount.multiply(resolved.rate, RATE_MATH_CONTEXT).setScale(scale.coerceIn(0, 6), RoundingMode.HALF_UP)
        }

        fun evaluateBalances(
            balancesByCurrency: Map<String, BigDecimal>,
            targetCurrency: String,
            currencyScales: Map<String, Int> = emptyMap()
        ): ValuationResult {
            val target = targetCurrency.trim().uppercase()
            val targetScale = IsoCurrencies.resolveScale(target, currencyScales)
            var convertedTotal = BigDecimal.ZERO
            val missing = linkedSetOf<String>()
            val unconverted = linkedMapOf<String, BigDecimal>()

            for ((rawCur, amount) in balancesByCurrency) {
                if (amount.compareTo(BigDecimal.ZERO) == 0) continue
                val cur = rawCur.trim().uppercase()
                val converted = convertOrNull(amount, cur, target, scale = targetScale)
                if (converted != null) {
                    convertedTotal = convertedTotal.add(converted)
                } else {
                    missing += cur
                    unconverted[cur] = (unconverted[cur] ?: BigDecimal.ZERO).add(amount)
                }
            }

            return ValuationResult(
                targetCurrency = target,
                convertedTotal = convertedTotal.setScale(targetScale, RoundingMode.HALF_UP),
                missingCurrencies = missing.toList(),
                unconvertedBalances = unconverted,
                isComplete = missing.isEmpty()
            )
        }
    }

    private data class SnapshotCacheKey(val rateRevision: Long, val asOfEpochMs: Long?)
    private val snapshotCache = ConcurrentHashMap<SnapshotCacheKey, ExchangeRateGraphSnapshot>()
    private const val MAX_SNAPSHOT_CACHE_SIZE = 32

    fun computeRatesRevision(rates: List<ExchangeRateEntity>): Long {
        var h = 1125899906842597L
        for (r in rates) {
            h = 31L * h + r.id.hashCode()
            h = 31L * h + r.effectiveDateEpochMs
            h = 31L * h + r.rate.stripTrailingZeros().hashCode()
        }
        return h
    }

    fun invalidateCache() {
        snapshotCache.clear()
    }

    fun buildSnapshot(
        rates: List<ExchangeRateEntity>,
        asOfEpochMs: Long? = null,
        rateRevision: Long = computeRatesRevision(rates)
    ): ExchangeRateGraphSnapshot {
        val key = SnapshotCacheKey(rateRevision, asOfEpochMs)
        snapshotCache[key]?.let { return it }

        val eligible = rates
            .filter { r ->
                r.rate > BigDecimal.ZERO &&
                    (asOfEpochMs == null || r.effectiveDateEpochMs <= asOfEpochMs)
            }
            .sortedWith(compareByDescending<ExchangeRateEntity> { it.effectiveDateEpochMs }.thenByDescending { it.createdAtEpochMs })

        val latestByPair = linkedMapOf<Pair<String, String>, ExchangeRateEntity>()
        for (r in eligible) {
            val pair = r.fromCurrency.trim().uppercase() to r.toCurrency.trim().uppercase()
            if (pair.first != pair.second && !latestByPair.containsKey(pair)) {
                latestByPair[pair] = r
            }
        }

        val adjacency = linkedMapOf<String, MutableList<Pair<String, Pair<BigDecimal, Long>>>>()
        for ((pair, entity) in latestByPair) {
            val (a, b) = pair
            adjacency.getOrPut(a) { mutableListOf() } += b to (entity.rate to entity.effectiveDateEpochMs)
            val invRate = BigDecimal.ONE.divide(entity.rate, RATE_MATH_CONTEXT)
            if (invRate > BigDecimal.ZERO) {
                adjacency.getOrPut(b) { mutableListOf() } += a to (invRate to entity.effectiveDateEpochMs)
            }
        }

        val snap = ExchangeRateGraphSnapshot(
            rateRevision = rateRevision,
            asOfEpochMs = asOfEpochMs,
            latestByPair = latestByPair,
            adjacency = adjacency
        )
        if (snapshotCache.size >= MAX_SNAPSHOT_CACHE_SIZE) {
            snapshotCache.clear()
        }
        snapshotCache[key] = snap
        return snap
    }

    fun resolveRate(
        fromCurrency: String,
        toCurrency: String,
        rates: List<ExchangeRateEntity>,
        asOfEpochMs: Long? = null
    ): ResolvedRate? {
        return buildSnapshot(rates, asOfEpochMs).resolveRate(fromCurrency, toCurrency)
    }

    fun convertOrNull(
        amount: BigDecimal,
        fromCurrency: String,
        targetCurrency: String,
        rates: List<ExchangeRateEntity>,
        scale: Int = IsoCurrencies.defaultScale(targetCurrency),
        asOfEpochMs: Long? = null
    ): BigDecimal? {
        return buildSnapshot(rates, asOfEpochMs).convertOrNull(amount, fromCurrency, targetCurrency, scale)
    }

    fun evaluateBalances(
        balancesByCurrency: Map<String, BigDecimal>,
        targetCurrency: String,
        rates: List<ExchangeRateEntity>,
        asOfEpochMs: Long? = null,
        currencyScales: Map<String, Int> = emptyMap()
    ): ValuationResult {
        return buildSnapshot(rates, asOfEpochMs).evaluateBalances(balancesByCurrency, targetCurrency, currencyScales)
    }

    fun combineCompleteness(
        targetCurrency: String,
        convertedTotal: BigDecimal,
        parts: List<ValuationResult>,
        currencyScales: Map<String, Int> = emptyMap()
    ): ValuationResult {
        val targetScale = IsoCurrencies.resolveScale(targetCurrency, currencyScales)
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
            convertedTotal = convertedTotal.setScale(targetScale, RoundingMode.HALF_UP),
            missingCurrencies = missing.toList(),
            unconvertedBalances = unconverted,
            isComplete = missing.isEmpty()
        )
    }

    fun combineCompleteness(
        targetCurrency: String,
        parts: List<ValuationResult>,
        currencyScales: Map<String, Int> = emptyMap()
    ): ValuationResult {
        val sum = parts.fold(BigDecimal.ZERO) { acc, p -> acc.add(p.convertedTotal) }
        return combineCompleteness(targetCurrency, sum, parts, currencyScales)
    }
}
