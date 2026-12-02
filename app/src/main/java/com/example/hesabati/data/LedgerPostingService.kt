package com.example.hesabati.data

import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.accounting.AllocationEngine
import com.example.hesabati.core.accounting.ExchangeRateResolver
import com.example.hesabati.core.accounting.JournalLineDraft
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.FiscalYearStatus
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.NormalBalance
import com.example.hesabati.core.money.IsoCurrencies
import com.example.hesabati.core.money.Money
import com.example.hesabati.core.money.MoneyFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Immutable request identity owned by the UI form/action session (FIX 19).
 * Prevents duplicate submissions across double-taps, retries, or dialog re-clicks
 * while guaranteeing a fresh identity whenever the user starts a new operation or edits financial fields.
 */
data class OperationRequestIdentity(
    val idempotencyKey: String = UUID.randomUUID().toString(),
    val operationDateEpochMs: Long = System.currentTimeMillis()
)

/**
 * Focused domain service backing HesabatiRepository:
 * - Strict Fiscal Year & Daily Closing posting date policy
 * - Operation-level idempotency with canonical JSON SHA-256 request fingerprinting
 * - Targeted indexed balance queries (eliminates full-ledger scans on daily writes)
 * - Personal savings protection with optional atomic user-approved release & post-reversal verification
 * - Exact wallet-level source custody allocations (zero cross-wallet fallback)
 * - Safe operational mirror arithmetic (never silently masks negative drift with .max(ZERO))
 */
internal class LedgerPostingService(
    private val adminDao: CoreAdminDao,
    private val ledgerDao: LedgerDao,
    private val profDao: ProfessionalDao,
    private val personalDao: PersonalWealthDao,
    private val closingDao: ClosingReportingDao
) {

    companion object {
        const val SAVINGS_PROTECTION_PREFIX = "SAVINGS_PROTECTION:"
        const val FINGERPRINT_VERSION_CANONICAL_JSON = 2
        private val DATE_KEY_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val CANONICAL_JSON = Json { encodeDefaults = true }

        fun accountingZone(): ZoneId = ZoneId.systemDefault()

        fun fiscalYearBounds(year: Int, zone: ZoneId = accountingZone()): Pair<Long, Long> {
            val startInclusive = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
            val endExclusive = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
            return startInclusive to endExclusive
        }

        /**
         * FIX 27: Normalizes legacy `23:59:59` inclusive year ends vs V5 `[startInclusive, endExclusive)` bounds
         * so sub-second timestamps on Dec 31 23:59:59.xxx are never dropped.
         */
        fun effectiveEndExclusive(fy: FiscalYearEntity, zone: ZoneId = accountingZone()): Long {
            val zdt = Instant.ofEpochMilli(fy.endDateEpochMs).atZone(zone)
            return if (zdt.hour == 23 && zdt.minute == 59 && zdt.second == 59) {
                zdt.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            } else if (zdt.hour == 0 && zdt.minute == 0 && zdt.second == 0 && zdt.nano == 0) {
                fy.endDateEpochMs
            } else {
                fy.endDateEpochMs + 1L
            }
        }

        fun containsTimestamp(fy: FiscalYearEntity, epochMs: Long, zone: ZoneId = accountingZone()): Boolean {
            return epochMs >= fy.startDateEpochMs && epochMs < effectiveEndExclusive(fy, zone)
        }

        fun dateKey(epochMs: Long): String =
            Instant.ofEpochMilli(epochMs).atZone(accountingZone()).toLocalDate().format(DATE_KEY_FORMATTER)

        private fun normalizeBigDecimal(bd: BigDecimal): String {
            val stripped = bd.stripTrailingZeros()
            return if (stripped.compareTo(BigDecimal.ZERO) == 0) "0" else stripped.toPlainString()
        }

        private fun toCanonicalJsonElement(value: Any?): JsonElement = when (value) {
            null -> JsonNull
            is JsonElement -> value
            is BigDecimal -> JsonPrimitive(normalizeBigDecimal(value))
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Enum<*> -> JsonPrimitive(value.name)
            is String -> JsonPrimitive(value.trim())
            is Pair<*, *> -> JsonArray(listOf(toCanonicalJsonElement(value.first), toCanonicalJsonElement(value.second)))
            is Triple<*, *, *> -> JsonArray(
                listOf(
                    toCanonicalJsonElement(value.first),
                    toCanonicalJsonElement(value.second),
                    toCanonicalJsonElement(value.third)
                )
            )
            is Map<*, *> -> {
                val sorted = linkedMapOf<String, JsonElement>()
                value.entries
                    .sortedBy { it.key.toString() }
                    .forEach { (k, v) -> sorted[k.toString()] = toCanonicalJsonElement(v) }
                JsonObject(sorted)
            }
            is Iterable<*> -> JsonArray(value.map { toCanonicalJsonElement(it) })
            else -> JsonPrimitive(value.toString())
        }

        /**
         * Canonical JSON SHA-256 request fingerprint (FIX 20).
         * - Distinguishes null (JsonNull) vs empty string ("")
         * - Normalizes BigDecimal values deterministically
         * - Sorts map keys deterministically
         * - Immune to delimiter collision attacks
         */
        fun computeCanonicalFingerprint(operationType: String, fields: Map<String, Any?>): String {
            val payloadMap = linkedMapOf<String, JsonElement>()
            payloadMap["_op"] = JsonPrimitive(operationType.trim().uppercase())
            fields.entries
                .sortedBy { it.key }
                .forEach { (k, v) ->
                    val normalized = if (k.contains("currency", ignoreCase = true) && v is String) {
                        JsonPrimitive(v.trim().uppercase())
                    } else {
                        toCanonicalJsonElement(v)
                    }
                    payloadMap[k] = normalized
                }
            val serialized = CANONICAL_JSON.encodeToString(JsonObject.serializer(), JsonObject(payloadMap))
            val digest = MessageDigest.getInstance("SHA-256").digest(serialized.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        /**
         * Compatibility canonical JSON array fingerprint for positional callers.
         */
        fun computeFingerprint(operationType: String, vararg parts: Any?): String {
            val payload = JsonObject(
                mapOf(
                    "_op" to JsonPrimitive(operationType.trim().uppercase()),
                    "_args" to JsonArray(parts.map { toCanonicalJsonElement(it) })
                )
            )
            val serialized = CANONICAL_JSON.encodeToString(JsonObject.serializer(), payload)
            val digest = MessageDigest.getInstance("SHA-256").digest(serialized.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun safeSubtractMirror(current: BigDecimal, delta: BigDecimal, fieldLabel: String): BigDecimal {
            val res = current.subtract(delta)
            if (res < BigDecimal.ZERO) {
                throw AccountingException(
                    "تعارض محاسبي في السجل التشغيلي ($fieldLabel): محاولة طرح ${delta.stripTrailingZeros().toPlainString()} من رصيد ${current.stripTrailingZeros().toPlainString()}"
                )
            }
            return res
        }
    }

    // ======================== OPERATION-LEVEL IDEMPOTENCY ========================

    suspend fun findOrValidateIdempotentOperation(
        operationKey: String,
        operationType: String,
        fingerprint: String,
        legacyFingerprint: String? = null
    ): OperationExecutionEntity? {
        val existing = ledgerDao.findOperationByKey(operationKey) ?: return null
        if (existing.operationType != operationType) {
            throw AccountingException(
                "مفتاح العملية (idempotencyKey) مستخدم مسبقاً لعملية مختلفة (${existing.operationType}) — تم رفض التكرار لحماية سلامة الدفتر"
            )
        }
        val matched = if (existing.fingerprintVersion <= 1) {
            when {
                existing.requestFingerprint == fingerprint -> true
                legacyFingerprint != null && existing.requestFingerprint == legacyFingerprint -> true
                legacyFingerprint == null -> throw AccountingException(
                    "تعذر إثبات هوية الطلب التاريخي (بصمة قديمة بدون مرجع إثبات) — تم رفض إعادة التنفيذ لحماية الدفتر"
                )
                else -> false
            }
        } else {
            existing.requestFingerprint == fingerprint
        }
        if (!matched) {
            throw AccountingException(
                "مفتاح العملية (idempotencyKey) مستخدم مسبقاً ببيانات مختلفة — تم رفض التكرار لحماية سلامة الدفتر"
            )
        }
        return existing
    }

    suspend fun recordOperationExecution(
        operationKey: String,
        operationType: String,
        fingerprint: String,
        resultEntityId: String,
        transactionId: String?,
        resultPayload: String = "",
        fingerprintVersion: Int = FINGERPRINT_VERSION_CANONICAL_JSON
    ) {
        val existing = ledgerDao.findOperationByKey(operationKey)
        if (existing != null) {
            if (existing.operationType != operationType ||
                existing.requestFingerprint != fingerprint ||
                existing.resultEntityId != resultEntityId ||
                existing.transactionId != transactionId
            ) {
                throw AccountingException(
                    "فشل تسجيل بصمة العملية: المفتاح ($operationKey) موجود مسبقاً بنوع أو بصمة أو نتيجة مختلفة"
                )
            }
            return
        }
        ledgerDao.insertOperationExecution(
            OperationExecutionEntity(
                operationKey = operationKey,
                operationType = operationType,
                requestFingerprint = fingerprint,
                fingerprintVersion = fingerprintVersion,
                resultEntityId = resultEntityId,
                transactionId = transactionId,
                resultPayload = resultPayload
            )
        )
    }

    /**
     * Strict non-null extractor for idempotent entity IDs (FIX 04).
     */
    fun requireResultEntityId(op: OperationExecutionEntity): String =
        op.resultEntityId?.takeIf { it.isNotBlank() }
            ?: op.transactionId?.takeIf { it.isNotBlank() }
            ?: throw AccountingException(
                "سجل تنفيذ العملية (${op.operationKey}) يفتقر إلى معرّف النتيجة المرجعي"
            )

    /**
     * Strict non-null extractor for idempotent transaction IDs (FIX 04).
     */
    fun requireResultTransactionId(op: OperationExecutionEntity): String =
        op.transactionId?.takeIf { it.isNotBlank() }
            ?: op.resultEntityId?.takeIf { it.isNotBlank() }
            ?: throw AccountingException(
                "سجل تنفيذ العملية (${op.operationKey}) يفتقر إلى معرّف الحركة المالية المرجعي"
            )

    // ======================== POSTING DATE POLICY ========================

    /**
     * Strictly resolves an OPEN fiscal year whose [startDateEpochMs..endDateEpochMs] covers [txDateEpochMs].
     * Rejects closed fiscal years, future/unopened years, and out-of-range dates.
     */
    suspend fun requireOpenFiscalYear(
        txDateEpochMs: Long = System.currentTimeMillis(),
        expectedFiscalYearId: String? = null
    ): FiscalYearEntity {
        val allYears = adminDao.getAllFiscalYears()
        if (allYears.isEmpty()) {
            throw AccountingException("لا توجد سنة مالية مفتوحة حالياً")
        }

        val zone = accountingZone()

        // 1. Explicitly reject if date falls inside ANY closed fiscal year using unified [StartInclusive, EndExclusive)
        val closedMatch = allYears.firstOrNull { fy ->
            fy.status == FiscalYearStatus.CLOSED && containsTimestamp(fy, txDateEpochMs, zone)
        }
        if (closedMatch != null) {
            throw AccountingException("يمنع الترحيل المباشر داخل سنة مالية مغلقة (${closedMatch.label})")
        }

        // Also guard against closed calendar year recorded in year_closings
        val calendarYear = Instant.ofEpochMilli(txDateEpochMs).atZone(zone).toLocalDate().year
        val closedByRecord = closingDao.getYearClosingByFiscalYear("FY-$calendarYear")
        if (closedByRecord != null) {
            throw AccountingException("يمنع الترحيل المباشر داخل السنة المالية المغلقة (FY-$calendarYear)")
        }

        // 2. Find OPEN fiscal year covering [startInclusive, endExclusive)
        val openMatches = allYears.filter { fy ->
            fy.status == FiscalYearStatus.OPEN && containsTimestamp(fy, txDateEpochMs, zone)
        }
        val matched = when {
            expectedFiscalYearId != null -> openMatches.firstOrNull { it.id == expectedFiscalYearId }
                ?: throw AccountingException("التاريخ المحدد لا يقع ضمن السنة المالية المفتوحة المطلوبة ($expectedFiscalYearId)")
            openMatches.isNotEmpty() -> openMatches.first()
            else -> {
                val activeOpen = allYears.firstOrNull { it.status == FiscalYearStatus.OPEN }
                    ?: throw AccountingException("لا توجد سنة مالية مفتوحة حالياً")
                val txDate = Instant.ofEpochMilli(txDateEpochMs).atZone(zone).toLocalDate()
                throw AccountingException(
                    "التاريخ ($txDate) خارج نطاق السنة المالية المفتوحة (${activeOpen.label}) — يرجى التحقق من التاريخ أو فتح السنة المالية المناسبة"
                )
            }
        }
        return matched
    }

    /**
     * Enforces Daily Closing immutability.
     * Blocks posting, editing, or deleting on a closed day (either scope "ALL" or specific companyId).
     */
    suspend fun requireDayNotClosed(txDateEpochMs: Long, companyId: String?) {
        val dk = dateKey(txDateEpochMs)
        if (closingDao.getDailyClosing("ALL", dk)?.isFinalized == true) {
            throw AccountingException("اليوم ($dk) مغلق محاسبياً — لا يمكن الترحيل أو التعديل فيه؛ سجّل قيداً تصحيحياً أو عكسياً في يوم مفتوح")
        }
        if (!companyId.isNullOrBlank() && closingDao.getDailyClosing(companyId, dk)?.isFinalized == true) {
            throw AccountingException("يوم ($dk) مغلق محاسبياً لهذه الشركة — لا يمكن الترحيل أو التعديل فيه؛ سجّل قيداً تصحيحياً أو عكسياً في يوم مفتوح")
        }
    }

    // ======================== TARGETED INDEXED BALANCE QUERIES ========================

    suspend fun getWalletSourceBalance(
        ownerId: String,
        sourceType: FundingSourceType,
        currencyCode: String,
        walletId: String
    ): BigDecimal {
        val lines = ledgerDao.getCashLinesForWalletOwnerSource(ownerId, sourceType, currencyCode, walletId)
        return lines.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit).subtract(l.credit) }
    }

    suspend fun getOwnerSourceBalance(
        ownerId: String,
        sourceType: FundingSourceType,
        currencyCode: String
    ): BigDecimal {
        val lines = ledgerDao.getCashLinesForOwnerSource(ownerId, sourceType, currencyCode)
        return lines.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit).subtract(l.credit) }
    }

    suspend fun getOwnerSourceBalanceBefore(
        ownerId: String,
        sourceType: FundingSourceType,
        currencyCode: String,
        beforeEpochMs: Long
    ): BigDecimal {
        val lines = ledgerDao.getCashLinesForOwnerSourceBefore(ownerId, sourceType, currencyCode, beforeEpochMs)
        return lines.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit).subtract(l.credit) }
    }

    suspend fun getAccountBalance(
        role: AccountRole,
        ownerId: String,
        currencyCode: String
    ): BigDecimal {
        val lines = ledgerDao.getPostedLinesForAccountOwnerCurrency(role, ownerId, currencyCode)
        return lines.fold(BigDecimal.ZERO) { acc, l ->
            // FIX 05: Use NormalBalance enum directly
            if (role.accountType.normalBalance == NormalBalance.DEBIT) {
                acc.add(l.debit).subtract(l.credit)
            } else {
                acc.add(l.credit).subtract(l.debit)
            }
        }
    }

    suspend fun getWalletOwnerBalances(walletId: String): Map<Pair<String, String>, BigDecimal> {
        val lines = ledgerDao.getPostedLinesForWallet(walletId)
        val result = linkedMapOf<Pair<String, String>, BigDecimal>()
        for (l in lines) {
            if (l.accountRole != AccountRole.CASH) continue
            val key = l.ownerId to l.currencyCode.uppercase()
            val prev = result[key] ?: BigDecimal.ZERO
            result[key] = prev.add(l.debit).subtract(l.credit)
        }
        return result
    }

    // ======================== PERSONAL SAVINGS PROTECTION ========================

    suspend fun getAllocatedSavingsForCurrency(currencyCode: String): BigDecimal {
        return personalDao.getAllSavingGoals()
            .filter { it.currencyCode.equals(currencyCode, ignoreCase = true) }
            .fold(BigDecimal.ZERO) { acc, g -> acc.add(g.allocatedAmount) }
    }

    /**
     * Protects allocated personal savings from accidental overspending.
     * Available Personal Cash = Total Personal Cash(currency) - Total Allocated Savings(currency).
     * If outflow exceeds available cash, either throws a clear SAVINGS_PROTECTION error or,
     * when [allowAutoReleaseSavings] is explicitly approved by the user, atomically releases
     * the exact shortfall inside the active DB transaction.
     */
    suspend fun enforceOrReleasePersonalSavings(
        currencyCode: String,
        outflowAmount: BigDecimal,
        allowAutoReleaseSavings: Boolean,
        reason: String
    ) {
        if (outflowAmount <= BigDecimal.ZERO) return
        val totalPersonalCash = getOwnerSourceBalance(
            ownerId = PERSONAL_OWNER_ID,
            sourceType = FundingSourceType.PERSONAL_CASH,
            currencyCode = currencyCode
        )
        val allocatedSavings = getAllocatedSavingsForCurrency(currencyCode)
        if (allocatedSavings <= BigDecimal.ZERO) return

        val freePersonalCash = totalPersonalCash.subtract(allocatedSavings)
        if (freePersonalCash >= outflowAmount) return

        val neededRelease = outflowAmount.subtract(freePersonalCash)
        if (!allowAutoReleaseSavings) {
            val freeDisplay = freePersonalCash.max(BigDecimal.ZERO).stripTrailingZeros().toPlainString()
            val needDisplay = neededRelease.stripTrailingZeros().toPlainString()
            val outDisplay = outflowAmount.stripTrailingZeros().toPlainString()
            throw AccountingException(
                "${SAVINGS_PROTECTION_PREFIX}النقد الشخصي المتاح للإنفاق بعد استبعاد المدخرات المخصّصة ($freeDisplay $currencyCode) غير كافٍ للمبلغ ($outDisplay $currencyCode). يلزم تحرير $needDisplay $currencyCode من أهداف الادخار أولاً."
            )
        }

        // Release from non-emergency lowest-priority goals first, emergency fund last
        val eligibleGoals = personalDao.getAllSavingGoals()
            .filter { it.currencyCode.equals(currencyCode, ignoreCase = true) && it.allocatedAmount > BigDecimal.ZERO }
            .sortedWith(
                compareBy<SavingGoalEntity> { it.isEmergencyFund }
                    .thenByDescending { it.priority }
                    .thenByDescending { it.createdAtEpochMs }
            )

        var remainingToRelease = neededRelease
        for (goal in eligibleGoals) {
            if (remainingToRelease <= BigDecimal.ZERO) break
            val take = remainingToRelease.min(goal.allocatedAmount)
            val updatedAlloc = safeSubtractMirror(goal.allocatedAmount, take, "مدخرات ${goal.name}")
            personalDao.upsertSavingGoal(
                goal.copy(
                    allocatedAmount = updatedAlloc,
                    isCompleted = updatedAlloc >= goal.targetAmount
                )
            )
            personalDao.insertSavingAllocation(
                SavingAllocationEntity(
                    savingGoalId = goal.id,
                    amountDelta = take.negate(),
                    currencyCode = goal.currencyCode,
                    note = "تحرير بموافقة المستخدم لتغطية عملية: $reason"
                )
            )
            adminDao.insertAuditLog(
                AuditLogEntity(
                    action = "SAVINGS_AUTO_RELEASE",
                    entityType = "SAVING_GOAL",
                    entityId = goal.id,
                    summary = "تحرير ${take.stripTrailingZeros().toPlainString()} ${goal.currencyCode} من ${goal.name} لتغطية: $reason"
                )
            )
            remainingToRelease = remainingToRelease.subtract(take)
        }
        if (remainingToRelease > BigDecimal.ZERO) {
            throw AccountingException("رصيد المدخرات المخصّصة غير كافٍ لتغطية الفرق المطلوب")
        }
    }

    // ======================== EXACT WALLET-LEVEL CUSTODY ALLOCATIONS (FIX 22) ========================

    suspend fun creditCustodyWalletAllocation(
        companyId: String,
        ownerId: String,
        walletId: String,
        sourceType: FundingSourceType,
        sourceRecordId: String,
        currencyCode: String,
        delta: BigDecimal
    ) {
        if (delta <= BigDecimal.ZERO) return
        val normCur = currencyCode.trim().uppercase()
        val now = System.currentTimeMillis()
        val existing = profDao.getCustodyWalletAllocation(sourceType, sourceRecordId, walletId, normCur)
        if (existing != null) {
            profDao.upsertCustodyWalletAllocation(
                existing.copy(
                    remainingAmount = existing.remainingAmount.add(delta),
                    updatedAtEpochMs = now
                )
            )
        } else {
            profDao.upsertCustodyWalletAllocation(
                CustodySourceWalletAllocationEntity(
                    companyId = companyId,
                    ownerId = ownerId,
                    walletId = walletId,
                    sourceType = sourceType,
                    sourceRecordId = sourceRecordId,
                    currencyCode = normCur,
                    remainingAmount = delta,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                )
            )
        }
    }

    suspend fun debitCustodyWalletAllocation(
        sourceType: FundingSourceType,
        sourceRecordId: String,
        walletId: String,
        currencyCode: String,
        delta: BigDecimal
    ) {
        if (delta <= BigDecimal.ZERO) return
        val normCur = currencyCode.trim().uppercase()
        val existing = profDao.getCustodyWalletAllocation(sourceType, sourceRecordId, walletId, normCur)
            ?: throw AccountingException(
                "لا يوجد رصيد عهدة مخصص للسجل ($sourceRecordId) داخل هذه المحفظة ($walletId) بعملة $normCur"
            )
        val newRemaining = safeSubtractMirror(
            existing.remainingAmount,
            delta,
            "رصيد العهدة بالمحفظة ($walletId / $sourceRecordId)"
        )
        profDao.upsertCustodyWalletAllocation(
            existing.copy(
                remainingAmount = newRemaining,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    /**
     * Transfers exact custody source allocations from [fromWalletId] to [toWalletId] inside a wallet transfer
     * so subsequent wallet-scoped expenses/handovers/reversals stay 100% faithful to physical wallet custody.
     */
    suspend fun transferCustodyWalletAllocations(
        companyId: String,
        ownerId: String,
        fromWalletId: String,
        toWalletId: String,
        sourceType: FundingSourceType,
        currencyCode: String,
        amount: BigDecimal
    ): List<AllocationEngine.ProposedAllocation> {
        val normCur = currencyCode.trim().uppercase()
        val availableRows = profDao.getCustodyWalletAllocationsForWallet(companyId, fromWalletId, sourceType, normCur)
            .filter { it.remainingAmount > BigDecimal.ZERO }
        val totalAvail = availableRows.fold(BigDecimal.ZERO) { acc, r -> acc.add(r.remainingAmount) }
        if (totalAvail < amount) {
            throw AccountingException(
                "رصيد العهدة المخصص في المحفظة المصدر (${totalAvail.stripTrailingZeros().toPlainString()} $normCur) غير كافٍ لتحويل (${amount.stripTrailingZeros().toPlainString()} $normCur)"
            )
        }

        val moved = mutableListOf<AllocationEngine.ProposedAllocation>()
        var left = amount
        for (row in availableRows) {
            if (left <= BigDecimal.ZERO) break
            val take = left.min(row.remainingAmount)
            debitCustodyWalletAllocation(sourceType, row.sourceRecordId, fromWalletId, normCur, take)
            creditCustodyWalletAllocation(companyId, ownerId, toWalletId, sourceType, row.sourceRecordId, normCur, take)
            moved += AllocationEngine.ProposedAllocation(row.sourceRecordId, take)
            left = left.subtract(take)
        }
        return moved
    }

    /**
     * Strict wallet-scoped Advance allocation (FIX 22): NEVER falls back to advances sitting in other wallets.
     */
    suspend fun allocateCompanyAdvances(
        companyId: String,
        walletId: String,
        currencyCode: String,
        amount: BigDecimal,
        explicitAdvanceId: String? = null
    ): List<AllocationEngine.ProposedAllocation> {
        val normCur = currencyCode.trim().uppercase()
        val allActiveById = profDao.getCompanyAdvancesForCurrency(companyId, normCur).associateBy { it.id }

        if (explicitAdvanceId != null) {
            val adv = allActiveById[explicitAdvanceId]
                ?: throw AccountingException("السلفة المحددة غير موجودة أو تابعة لشركة/عملة أخرى")
            val walletAlloc = profDao.getCustodyWalletAllocation(
                FundingSourceType.COMPANY_ADVANCE, adv.id, walletId, normCur
            )
            val walletAvail = walletAlloc?.remainingAmount ?: BigDecimal.ZERO
            if (walletAvail < amount || adv.remainingCash < amount) {
                throw AccountingException(
                    "المتبقي من السلفة (${adv.internalNumber}) داخل هذه المحفظة (${walletAvail.stripTrailingZeros().toPlainString()} $normCur) غير كافٍ للمبلغ (${amount.stripTrailingZeros().toPlainString()} $normCur)"
                )
            }
            return listOf(AllocationEngine.ProposedAllocation(adv.id, amount))
        }

        val walletRows = profDao.getCustodyWalletAllocationsForWallet(
            companyId, walletId, FundingSourceType.COMPANY_ADVANCE, normCur
        ).filter { it.remainingAmount > BigDecimal.ZERO && allActiveById.containsKey(it.sourceRecordId) }

        // Sort strictly by advance receipt date (FIFO within the exact wallet)
        val ordered = walletRows.sortedBy { allActiveById[it.sourceRecordId]?.receivedAtEpochMs ?: it.createdAtEpochMs }
        val totalAvail = ordered.fold(BigDecimal.ZERO) { acc, r ->
            val adv = allActiveById[r.sourceRecordId]!!
            acc.add(r.remainingAmount.min(adv.remainingCash.max(BigDecimal.ZERO)))
        }
        if (totalAvail < amount) {
            throw AccountingException(
                "رصيد سلف الشركة داخل هذه المحفظة (${totalAvail.stripTrailingZeros().toPlainString()} $normCur) غير كافٍ للمبلغ (${amount.stripTrailingZeros().toPlainString()} $normCur) — يمنع السحب من سلف موجودة في محافظ أخرى"
            )
        }

        val result = mutableListOf<AllocationEngine.ProposedAllocation>()
        var left = amount
        for (row in ordered) {
            if (left <= BigDecimal.ZERO) break
            val adv = allActiveById[row.sourceRecordId] ?: continue
            val usable = row.remainingAmount.min(adv.remainingCash.max(BigDecimal.ZERO))
            if (usable <= BigDecimal.ZERO) continue
            val take = left.min(usable)
            result += AllocationEngine.ProposedAllocation(adv.id, take)
            left = left.subtract(take)
        }
        if (left > BigDecimal.ZERO) {
            throw AccountingException("تعذر تغطية كامل المبلغ من سلف هذه المحفظة ($left $normCur متبقٍ)")
        }
        return result
    }

    /**
     * Strict wallet-scoped Collection allocation (FIX 22): NEVER falls back to collections sitting in other wallets.
     */
    suspend fun allocateCompanyCollections(
        companyId: String,
        walletId: String,
        currencyCode: String,
        amount: BigDecimal,
        explicitCollectionId: String? = null
    ): List<AllocationEngine.ProposedAllocation> {
        val normCur = currencyCode.trim().uppercase()
        val allActiveById = profDao.getCompanyCollectionsForCurrency(companyId, normCur).associateBy { it.id }

        if (explicitCollectionId != null) {
            val col = allActiveById[explicitCollectionId]
                ?: throw AccountingException("عملية القبض المحددة غير موجودة أو تابعة لشركة/عملة أخرى")
            val walletAlloc = profDao.getCustodyWalletAllocation(
                FundingSourceType.CUSTOMER_COLLECTION, col.id, walletId, normCur
            )
            val walletAvail = walletAlloc?.remainingAmount ?: BigDecimal.ZERO
            if (walletAvail < amount || col.remainingCash < amount) {
                throw AccountingException(
                    "المتبقي من مقبوض الزبون (${col.customerNameSnapshot}) داخل هذه المحفظة (${walletAvail.stripTrailingZeros().toPlainString()} $normCur) غير كافٍ للمبلغ (${amount.stripTrailingZeros().toPlainString()} $normCur)"
                )
            }
            return listOf(AllocationEngine.ProposedAllocation(col.id, amount))
        }

        val walletRows = profDao.getCustodyWalletAllocationsForWallet(
            companyId, walletId, FundingSourceType.CUSTOMER_COLLECTION, normCur
        ).filter { it.remainingAmount > BigDecimal.ZERO && allActiveById.containsKey(it.sourceRecordId) }

        val ordered = walletRows.sortedBy { allActiveById[it.sourceRecordId]?.collectedAtEpochMs ?: it.createdAtEpochMs }
        val totalAvail = ordered.fold(BigDecimal.ZERO) { acc, r ->
            val col = allActiveById[r.sourceRecordId]!!
            acc.add(r.remainingAmount.min(col.remainingCash.max(BigDecimal.ZERO)))
        }
        if (totalAvail < amount) {
            throw AccountingException(
                "رصيد مقبوضات الزبائن داخل هذه المحفظة (${totalAvail.stripTrailingZeros().toPlainString()} $normCur) غير كافٍ للمبلغ (${amount.stripTrailingZeros().toPlainString()} $normCur) — يمنع السحب من مقبوضات موجودة في محافظ أخرى"
            )
        }

        val result = mutableListOf<AllocationEngine.ProposedAllocation>()
        var left = amount
        for (row in ordered) {
            if (left <= BigDecimal.ZERO) break
            val col = allActiveById[row.sourceRecordId] ?: continue
            val usable = row.remainingAmount.min(col.remainingCash.max(BigDecimal.ZERO))
            if (usable <= BigDecimal.ZERO) continue
            val take = left.min(usable)
            result += AllocationEngine.ProposedAllocation(col.id, take)
            left = left.subtract(take)
        }
        if (left > BigDecimal.ZERO) {
            throw AccountingException("تعذر تغطية كامل المبلغ من مقبوضات هذه المحفظة ($left $normCur متبقٍ)")
        }
        return result
    }

    // ======================== POST-REVERSAL INVARIANT GUARDS (FIX 29) ========================

    suspend fun verifyPostReversalCashNonNegative(reversalLines: List<JournalLineDraft>) {
        verifyPostReversalInvariants(reversalLines)
    }

    /**
     * Verifies ALL post-reversal cash & personal savings invariants atomically:
     * 1. No `(wallet, owner, currency, fundingSourceType)` cash balance drops below zero.
     * 2. For every affected personal cash currency, remaining personal cash still covers 100% of allocated savings
     *    (throws clear SAVINGS_PROTECTION error with exact shortfall; never auto-releases savings on reversal).
     */
    suspend fun verifyPostReversalInvariants(reversalLines: List<JournalLineDraft>) {
        data class CashKey(
            val ownerId: String,
            val sourceType: FundingSourceType,
            val currencyCode: String,
            val walletId: String
        )
        val affected = reversalLines.mapNotNull { l ->
            if (l.accountRole == AccountRole.CASH && l.credit > BigDecimal.ZERO && l.walletId != null && l.fundingSourceType != null) {
                CashKey(l.ownerId, l.fundingSourceType, l.currencyCode.uppercase(), l.walletId)
            } else null
        }.distinct()

        for (key in affected) {
            val bal = getWalletSourceBalance(key.ownerId, key.sourceType, key.currencyCode, key.walletId)
            if (bal < BigDecimal.ZERO) {
                throw AccountingException(
                    "لا يمكن عكس هذه الحركة لأن النقد الناتج عنها قد تم صرفه أو تحويله أو تسليمه بالفعل (الرصيد المتبقي سيصبح سالباً: ${bal.stripTrailingZeros().toPlainString()} ${key.currencyCode}). اعكس حركات الصرف أو التحويل التابعة أولاً."
                )
            }
        }

        // Personal savings coverage guard after reversal (FIX 29)
        val affectedPersonalCurrencies = reversalLines
            .filter {
                it.accountRole == AccountRole.CASH &&
                    it.credit > BigDecimal.ZERO &&
                    it.ownerId == PERSONAL_OWNER_ID &&
                    it.fundingSourceType == FundingSourceType.PERSONAL_CASH
            }
            .map { it.currencyCode.trim().uppercase() }
            .distinct()

        for (cur in affectedPersonalCurrencies) {
            val allocatedSavings = getAllocatedSavingsForCurrency(cur)
            if (allocatedSavings <= BigDecimal.ZERO) continue
            val remainingPersonalCash = getOwnerSourceBalance(
                ownerId = PERSONAL_OWNER_ID,
                sourceType = FundingSourceType.PERSONAL_CASH,
                currencyCode = cur
            )
            if (remainingPersonalCash < allocatedSavings) {
                val shortfall = allocatedSavings.subtract(remainingPersonalCash)
                throw AccountingException(
                    "${SAVINGS_PROTECTION_PREFIX}لا يمكن عكس هذه الحركة لأن الرصيد النقدي الشخصي المتبقي (${remainingPersonalCash.stripTrailingZeros().toPlainString()} $cur) سيصبح أقل من المدخرات المخصّصة (${allocatedSavings.stripTrailingZeros().toPlainString()} $cur) بعجز قدره ${shortfall.stripTrailingZeros().toPlainString()} $cur. يرجى تحرير هذا المبلغ من أهداف الادخار أولاً."
                )
            }
        }
    }

    // ======================== CURRENCY PRECISION & HISTORICAL FX HELPERS (FIX 08, 35, 36) ========================

    suspend fun getCurrencyMap(): Map<String, CurrencyEntity> =
        adminDao.getAllCurrencies().associateBy { MoneyFactory.normalizeCurrencyCode(it.code) }

    suspend fun getCurrencyScaleMap(): Map<String, Int> =
        getCurrencyMap().mapValues { it.value.decimalPlaces }

    suspend fun resolveCurrencyScale(currencyCode: String): Int {
        val currencies = getCurrencyMap()
        return try {
            MoneyFactory.resolveScale(currencyCode, currencies, requireKnownCurrency = true)
        } catch (e: IllegalArgumentException) {
            throw AccountingException(e.message ?: "العملة غير معرفة في النظام: $currencyCode")
        }
    }

    suspend fun createValidatedMoney(
        amount: BigDecimal,
        currencyCode: String,
        allowZero: Boolean = false
    ): Money {
        val currencies = getCurrencyMap()
        return try {
            MoneyFactory.createMoney(
                amount = amount,
                currencyCode = currencyCode,
                currencies = currencies,
                allowZero = allowZero,
                allowNegative = false,
                requireKnownCurrency = true
            )
        } catch (e: IllegalArgumentException) {
            throw AccountingException(e.message ?: "قيمة مالية غير صالحة")
        }
    }

    suspend fun validateManualAmount(
        amount: BigDecimal,
        currencyCode: String,
        allowZero: Boolean = false,
        allowNegative: Boolean = false
    ): Pair<String, BigDecimal> {
        val currencies = getCurrencyMap()
        return try {
            val clean = MoneyFactory.normalizeCurrencyCode(currencyCode)
            val scale = MoneyFactory.resolveScale(clean, currencies, requireKnownCurrency = true)
            val validated = MoneyFactory.validateAmount(amount, clean, scale, allowZero, allowNegative)
            clean to validated
        } catch (e: IllegalArgumentException) {
            throw AccountingException(e.message ?: "دقة أو قيمة المبلغ غير صالحة")
        }
    }

    suspend fun resolveFunctionalAmountOrNull(
        amount: BigDecimal,
        fromCurrency: String,
        functionalCurrency: String,
        asOfEpochMs: Long? = null
    ): BigDecimal? {
        val scale = resolveCurrencyScale(functionalCurrency)
        if (fromCurrency.equals(functionalCurrency, ignoreCase = true)) {
            return MoneyFactory.roundCalculatedAmount(amount, functionalCurrency, scale)
        }
        val rates = adminDao.getAllExchangeRates()
        val resolved = ExchangeRateResolver.resolveRate(
            fromCurrency = fromCurrency,
            toCurrency = functionalCurrency,
            rates = rates,
            asOfEpochMs = asOfEpochMs
        ) ?: return null
        val converted = amount.multiply(resolved.rate, Money.MONEY_MATH_CONTEXT)
        return MoneyFactory.roundCalculatedAmount(converted, functionalCurrency, scale)
    }
}

