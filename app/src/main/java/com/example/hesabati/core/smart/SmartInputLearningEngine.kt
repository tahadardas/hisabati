package com.example.hesabati.core.smart

import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionStatus
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.money.ArabicTextUtils

/**
 * Persistent draft snapshot for an in-progress financial entry.
 * Uses pure-Kotlin deterministic key=value encoding with escape sequences so it works
 * identically in Android DataStore and local JVM unit tests with zero external dependencies.
 */
data class TransactionEntryDraft(
    val transactionTypeName: String = TransactionType.PERSONAL_EXPENSE.name,
    val amountText: String = "",
    val currencyCode: String = "USD",
    val walletId: String = "",
    val destWalletId: String = "",
    val companyId: String = "",
    val customerId: String = "",
    val customerManualName: String = "",
    val customerManualPhone: String = "",
    val categoryId: String = "",
    val description: String = "",
    val attachmentUri: String = "",
    val useMultiSource: Boolean = false,
    val singleFundingSourceName: String = FundingSourceType.COMPANY_ADVANCE.name,
    val splitFromAdvance: String = "",
    val splitFromCollection: String = "",
    val splitFromPersonal: String = "",
    val splitFromOtherCompany: String = "",
    val advSplitWalletId: String = "",
    val colSplitWalletId: String = "",
    val personalSplitWalletId: String = "",
    val otherCompanySplitWalletId: String = "",
    val otherCompanyLenderId: String = "",
    val otherCompanyLenderSource: String = FundingSourceType.COMPANY_ADVANCE.name,
    val handoverSourceName: String = FundingSourceType.CUSTOMER_COLLECTION.name,
    val handoverRecipient: String = "",
    val salaryFromCompanyCustody: Boolean = false,
    val fxBoughtCurrency: String = "",
    val fxBoughtAmount: String = "",
    val fxCommission: String = "",
    val savedAtEpochMs: Long = System.currentTimeMillis(),
    val operationIdempotencyKey: String = "",
    val operationDateEpochMs: Long = 0L
) {
    fun toTransactionType(): TransactionType =
        runCatching { TransactionType.valueOf(transactionTypeName) }.getOrDefault(TransactionType.PERSONAL_EXPENSE)

    fun toSingleFundingSource(): FundingSourceType =
        runCatching { FundingSourceType.valueOf(singleFundingSourceName) }.getOrDefault(FundingSourceType.COMPANY_ADVANCE)

    fun toOtherCompanyLenderSource(): FundingSourceType =
        runCatching { FundingSourceType.valueOf(otherCompanyLenderSource) }.getOrDefault(FundingSourceType.COMPANY_ADVANCE)

    fun toHandoverSource(): FundingSourceType =
        runCatching { FundingSourceType.valueOf(handoverSourceName) }.getOrDefault(FundingSourceType.CUSTOMER_COLLECTION)

    fun hasMeaningfulContent(): Boolean =
        amountText.isNotBlank() ||
            description.isNotBlank() ||
            customerManualName.isNotBlank() ||
            customerManualPhone.isNotBlank() ||
            handoverRecipient.isNotBlank() ||
            fxBoughtAmount.isNotBlank() ||
            splitFromAdvance.isNotBlank() ||
            splitFromCollection.isNotBlank() ||
            splitFromPersonal.isNotBlank() ||
            splitFromOtherCompany.isNotBlank() ||
            attachmentUri.isNotBlank()

    fun summaryArabic(): String {
        val typeLabel = toTransactionType().labelAr
        val parts = buildList {
            add(typeLabel)
            if (amountText.isNotBlank()) add("$amountText $currencyCode")
            if (description.isNotBlank()) add(description.trim().take(28))
            else if (customerManualName.isNotBlank()) add(customerManualName.trim().take(24))
        }
        return parts.joinToString(" • ")
    }

    fun encode(): String {
        val entries = listOf(
            "t" to transactionTypeName,
            "a" to amountText,
            "c" to currencyCode,
            "w" to walletId,
            "dw" to destWalletId,
            "co" to companyId,
            "cu" to customerId,
            "cmn" to customerManualName,
            "cmp" to customerManualPhone,
            "cat" to categoryId,
            "d" to description,
            "att" to attachmentUri,
            "ms" to useMultiSource.toString(),
            "sfs" to singleFundingSourceName,
            "sa" to splitFromAdvance,
            "sc" to splitFromCollection,
            "sp" to splitFromPersonal,
            "soc" to splitFromOtherCompany,
            "aw" to advSplitWalletId,
            "cw" to colSplitWalletId,
            "pw" to personalSplitWalletId,
            "ocw" to otherCompanySplitWalletId,
            "ocl" to otherCompanyLenderId,
            "ocls" to otherCompanyLenderSource,
            "hs" to handoverSourceName,
            "hr" to handoverRecipient,
            "sfc" to salaryFromCompanyCustody.toString(),
            "fxc" to fxBoughtCurrency,
            "fxa" to fxBoughtAmount,
            "fxm" to fxCommission,
            "ts" to savedAtEpochMs.toString(),
            "ik" to operationIdempotencyKey,
            "od" to operationDateEpochMs.toString()
        )
        return entries.joinToString("\n") { (k, v) -> "$k=${escape(v)}" }
    }

    companion object {
        private fun escape(value: String): String = value
            .replace("\\", "\\\\")
            .replace("\n", "\\n")
            .replace("\r", "\\r")

        private fun unescape(value: String): String {
            val sb = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val ch = value[i]
                if (ch == '\\' && i + 1 < value.length) {
                    when (value[i + 1]) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        '\\' -> sb.append('\\')
                        else -> sb.append(value[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }

        fun decode(raw: String?): TransactionEntryDraft? {
            if (raw.isNullOrBlank()) return null
            val map = mutableMapOf<String, String>()
            for (line in raw.split('\n')) {
                val idx = line.indexOf('=')
                if (idx <= 0) continue
                val key = line.substring(0, idx)
                val value = unescape(line.substring(idx + 1))
                map[key] = value
            }
            if (map.isEmpty()) return null
            val draft = TransactionEntryDraft(
                transactionTypeName = map["t"] ?: TransactionType.PERSONAL_EXPENSE.name,
                amountText = map["a"] ?: "",
                currencyCode = map["c"] ?: "USD",
                walletId = map["w"] ?: "",
                destWalletId = map["dw"] ?: "",
                companyId = map["co"] ?: "",
                customerId = map["cu"] ?: "",
                customerManualName = map["cmn"] ?: "",
                customerManualPhone = map["cmp"] ?: "",
                categoryId = map["cat"] ?: "",
                description = map["d"] ?: "",
                attachmentUri = map["att"] ?: "",
                useMultiSource = map["ms"]?.toBooleanStrictOrNull() ?: false,
                singleFundingSourceName = map["sfs"] ?: FundingSourceType.COMPANY_ADVANCE.name,
                splitFromAdvance = map["sa"] ?: "",
                splitFromCollection = map["sc"] ?: "",
                splitFromPersonal = map["sp"] ?: "",
                splitFromOtherCompany = map["soc"] ?: "",
                advSplitWalletId = map["aw"] ?: "",
                colSplitWalletId = map["cw"] ?: "",
                personalSplitWalletId = map["pw"] ?: "",
                otherCompanySplitWalletId = map["ocw"] ?: "",
                otherCompanyLenderId = map["ocl"] ?: "",
                otherCompanyLenderSource = map["ocls"] ?: FundingSourceType.COMPANY_ADVANCE.name,
                handoverSourceName = map["hs"] ?: FundingSourceType.CUSTOMER_COLLECTION.name,
                handoverRecipient = map["hr"] ?: "",
                salaryFromCompanyCustody = map["sfc"]?.toBooleanStrictOrNull() ?: false,
                fxBoughtCurrency = map["fxc"] ?: "",
                fxBoughtAmount = map["fxa"] ?: "",
                fxCommission = map["fxm"] ?: "",
                savedAtEpochMs = map["ts"]?.toLongOrNull() ?: 0L,
                operationIdempotencyKey = map["ik"] ?: "",
                operationDateEpochMs = map["od"]?.toLongOrNull() ?: 0L
            )
            return draft.takeIf { it.hasMeaningfulContent() }
        }
    }
}

/**
 * Learned autocomplete suggestion ranked by Arabic prefix/word match, transaction-type affinity,
 * historical usage frequency, and recency.
 */
data class LearnedSuggestion(
    val text: String,
    val usageCount: Int,
    val lastUsedEpochMs: Long,
    val preferredCategoryId: String? = null,
    val secondaryInfo: String = "",
    val sameTypeMatch: Boolean = false,
    val matchTier: Int = 0
)

/**
 * V3 FIX 48: Pre-indexed candidate store built ONCE on background data change,
 * allowing sub-millisecond O(distinct_buckets) filtering on keystrokes without re-normalizing/sorting raw history.
 */
class PreIndexedDescriptionCorpus(
    private val items: List<IndexedDescriptionEntry>
) {
    data class IndexedDescriptionEntry(
        val normalizedText: String,
        val displayText: String,
        val totalCount: Int,
        val countByType: Map<TransactionType, Int>,
        val lastUsedEpochMs: Long,
        val preferredCategoryId: String?
    )

    companion object {
        val EMPTY = PreIndexedDescriptionCorpus(emptyList())
    }

    fun search(
        query: String,
        currentType: TransactionType? = null,
        maxResults: Int = 6
    ): List<LearnedSuggestion> {
        val trimmedQuery = query.trim()
        val normQuery = ArabicTextUtils.normalizeArabicSearch(trimmedQuery)
        val safeLimit = maxResults.coerceIn(1, 7)
        val matched = ArrayList<LearnedSuggestion>(safeLimit * 2)

        for (entry in items) {
            if (trimmedQuery.isNotBlank() && entry.displayText.trim().equals(trimmedQuery, ignoreCase = true)) {
                continue
            }
            val tier = SmartInputLearningEngine.computeMatchTier(entry.normalizedText, normQuery) ?: continue
            val sameType = currentType != null && (entry.countByType[currentType] ?: 0) > 0
            matched += LearnedSuggestion(
                text = entry.displayText,
                usageCount = entry.totalCount,
                lastUsedEpochMs = entry.lastUsedEpochMs,
                preferredCategoryId = entry.preferredCategoryId,
                sameTypeMatch = sameType,
                matchTier = tier
            )
        }

        return matched
            .sortedWith(
                compareBy<LearnedSuggestion> { it.matchTier }
                    .thenByDescending { it.sameTypeMatch }
                    .thenByDescending { it.usageCount }
                    .thenByDescending { it.lastUsedEpochMs }
            )
            .take(safeLimit)
    }
}

class PreIndexedTextCorpus(
    private val items: List<IndexedTextEntry>
) {
    data class IndexedTextEntry(
        val normalizedText: String,
        val displayText: String,
        val secondaryInfo: String,
        val count: Int,
        val lastEpochMs: Long
    )

    companion object {
        val EMPTY = PreIndexedTextCorpus(emptyList())
    }

    fun search(query: String, maxResults: Int = 6): List<LearnedSuggestion> {
        val trimmedQuery = query.trim()
        val normQuery = ArabicTextUtils.normalizeArabicSearch(trimmedQuery)
        val safeLimit = maxResults.coerceIn(1, 7)
        val out = ArrayList<LearnedSuggestion>(safeLimit * 2)
        for (entry in items) {
            if (trimmedQuery.isNotBlank() && entry.displayText.trim().equals(trimmedQuery, ignoreCase = true)) continue
            val tier = SmartInputLearningEngine.computeMatchTier(entry.normalizedText, normQuery) ?: continue
            out += LearnedSuggestion(
                text = entry.displayText,
                usageCount = entry.count,
                lastUsedEpochMs = entry.lastEpochMs,
                secondaryInfo = entry.secondaryInfo,
                matchTier = tier
            )
        }
        return out
            .sortedWith(
                compareBy<LearnedSuggestion> { it.matchTier }
                    .thenByDescending { it.usageCount }
                    .thenByDescending { it.lastUsedEpochMs }
            )
            .take(safeLimit)
    }
}

/**
 * 100% offline, deterministic Arabic-aware input learning & autocomplete engine.
 * Learns automatically from posted transactions, customers, handovers, and debts.
 * Handles Arabic spelling normalization (أ/إ/آ→ا، ة→ه، ى→ي، diacritics) and the definite
 * article "ال" so typing "خ" surfaces "خبز", "الخبز", "خبز عربي", and "شراء خبز".
 */
object SmartInputLearningEngine {

    private fun stripArabicDefiniteArticle(normalized: String): String =
        if (normalized.length > 2 && normalized.startsWith("ال")) normalized.substring(2) else normalized

    /**
     * Computes match quality tier:
     * 0 = starts with query (directly or after stripping Arabic "ال")
     * 1 = any word starts with query (directly or after stripping Arabic "ال")
     * 2 = contains query anywhere
     * null = no match
     */
    internal fun computeMatchTier(candidateNormalized: String, queryNormalized: String): Int? {
        if (queryNormalized.isBlank()) return 0
        if (candidateNormalized.isBlank()) return null

        val queryBare = stripArabicDefiniteArticle(queryNormalized)
        val candBare = stripArabicDefiniteArticle(candidateNormalized)

        if (candidateNormalized.startsWith(queryNormalized) ||
            candBare.startsWith(queryNormalized) ||
            (queryBare != queryNormalized && queryBare.isNotBlank() && (candidateNormalized.startsWith(queryBare) || candBare.startsWith(queryBare)))
        ) {
            return 0
        }

        val words = candidateNormalized.split(' ')
        for (w in words) {
            if (w.isBlank()) continue
            val wBare = stripArabicDefiniteArticle(w)
            if (w.startsWith(queryNormalized) ||
                wBare.startsWith(queryNormalized) ||
                (queryBare != queryNormalized && queryBare.isNotBlank() && (w.startsWith(queryBare) || wBare.startsWith(queryBare)))
            ) {
                return 1
            }
        }

        if (candidateNormalized.contains(queryNormalized) ||
            (queryBare != queryNormalized && queryBare.isNotBlank() && candidateNormalized.contains(queryBare))
        ) {
            return 2
        }

        return null
    }

    private class DescriptionBucket(
        var latestDisplayText: String,
        var totalCount: Int,
        var sameTypeCountByType: MutableMap<TransactionType, Int> = mutableMapOf(),
        var sameTypeCount: Int,
        var lastUsedEpochMs: Long,
        val categoryCounts: MutableMap<String, Int> = mutableMapOf()
    )


    fun buildDescriptionIndex(transactions: List<FinancialTransactionEntity>): PreIndexedDescriptionCorpus {
        val buckets = linkedMapOf<String, DescriptionBucket>()
        for (tx in transactions) {
            if (tx.transactionType == TransactionType.REVERSAL) continue
            if (tx.status == TransactionStatus.REVERSED) continue
            val rawDesc = tx.description.trim()
            if (rawDesc.length < 2) continue
            if (rawDesc.startsWith("عكس:") || rawDesc.startsWith("تعديل حركة")) continue

            val norm = ArabicTextUtils.normalizeArabicSearch(rawDesc)
            if (norm.isBlank()) continue

            val bucket = buckets[norm]
            if (bucket == null) {
                val created = DescriptionBucket(
                    latestDisplayText = rawDesc,
                    totalCount = 1,
                    sameTypeCount = 0,
                    lastUsedEpochMs = tx.transactionDateEpochMs
                )
                created.sameTypeCountByType[tx.transactionType] = 1
                tx.categoryId?.takeIf { it.isNotBlank() }?.let { created.categoryCounts[it] = 1 }
                buckets[norm] = created
            } else {
                bucket.totalCount++
                bucket.sameTypeCountByType[tx.transactionType] =
                    (bucket.sameTypeCountByType[tx.transactionType] ?: 0) + 1
                if (tx.transactionDateEpochMs >= bucket.lastUsedEpochMs) {
                    bucket.lastUsedEpochMs = tx.transactionDateEpochMs
                    bucket.latestDisplayText = rawDesc
                }
                tx.categoryId?.takeIf { it.isNotBlank() }?.let { cat ->
                    bucket.categoryCounts[cat] = (bucket.categoryCounts[cat] ?: 0) + 1
                }
            }
        }
        val entries = buckets.map { (norm, b) ->
            PreIndexedDescriptionCorpus.IndexedDescriptionEntry(
                normalizedText = norm,
                displayText = b.latestDisplayText,
                totalCount = b.totalCount,
                countByType = b.sameTypeCountByType.toMap(),
                lastUsedEpochMs = b.lastUsedEpochMs,
                preferredCategoryId = b.categoryCounts.maxByOrNull { it.value }?.key
            )
        }
        return PreIndexedDescriptionCorpus(entries)
    }

    fun buildTextIndex(candidates: List<Triple<String, String, Long>>): PreIndexedTextCorpus {
        class SimpleBucket(var display: String, var secondary: String, var count: Int, var lastEpochMs: Long)
        val buckets = linkedMapOf<String, SimpleBucket>()
        for ((rawText, secondary, ts) in candidates) {
            val cleaned = rawText.trim()
            if (cleaned.length < 2) continue
            val norm = ArabicTextUtils.normalizeArabicSearch(cleaned)
            if (norm.isBlank()) continue
            val existing = buckets[norm]
            if (existing == null) {
                buckets[norm] = SimpleBucket(cleaned, secondary.trim(), 1, ts)
            } else {
                existing.count++
                if (ts >= existing.lastEpochMs) {
                    existing.lastEpochMs = ts
                    existing.display = cleaned
                    if (secondary.isNotBlank()) existing.secondary = secondary.trim()
                }
            }
        }
        val entries = buckets.map { (norm, b) ->
            PreIndexedTextCorpus.IndexedTextEntry(
                normalizedText = norm,
                displayText = b.display,
                secondaryInfo = b.secondary,
                count = b.count,
                lastEpochMs = b.lastEpochMs
            )
        }
        return PreIndexedTextCorpus(entries)
    }

    fun suggestDescriptions(
        query: String,
        transactions: List<FinancialTransactionEntity>,
        currentType: TransactionType? = null,
        maxResults: Int = 6
    ): List<LearnedSuggestion> {
        return buildDescriptionIndex(transactions).search(query, currentType, maxResults)
    }

    /**
     * Generic Arabic-aware suggestion engine for customer names, accountant/recipient names,
     * debt counterparties, and custom notes.
     */
    fun suggestTextItems(
        query: String,
        candidates: List<Triple<String, String, Long>>, // (text, secondaryInfo, epochMs)
        maxResults: Int = 6
    ): List<LearnedSuggestion> {
        return buildTextIndex(candidates).search(query, maxResults)
    }
}
