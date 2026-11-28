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
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Focused domain service backing HesabatiRepository:
 * - Strict Fiscal Year & Daily Closing posting date policy
 * - Operation-level idempotency with SHA-256 request fingerprinting
 * - Targeted indexed balance queries (eliminates full-ledger scans on daily writes)
 * - Personal savings protection with optional atomic user-approved release
 * - Wallet-aware FIFO allocation for advances and collections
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
        private val DATE_KEY_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd")

        fun dateKey(epochMs: Long): String =
            Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate().format(DATE_KEY_FORMATTER)

        fun computeFingerprint(operationType: String, vararg parts: Any?): String {
            val canonical = buildString {
                append(operationType.uppercase())
                for (p in parts) {
                    append('|')
                    when (p) {
                        null -> append("<null>")
                        is BigDecimal -> append(p.stripTrailingZeros().toPlainString())
                        is String -> append(p.trim())
                        is Iterable<*> -> {
                            append('[')
                            p.forEachIndexed { idx, item ->
                                if (idx > 0) append(',')
                                append(item.toString())
                            }
                            append(']')
                        }
                        else -> append(p.toString())
                    }
                }
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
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
        fingerprint: String
    ): OperationExecutionEntity? {
        val existing = ledgerDao.findOperationByKey(operationKey) ?: return null
        if (existing.operationType != operationType || existing.requestFingerprint != fingerprint) {
            throw AccountingException(
                "مفتاح العملية (idempotencyKey) مستخدم مسبقاً لعملية مختلفة — تم رفض التكرار لحماية سلامة الدفتر"
            )
        }
        return existing
    }

    suspend fun recordOperationExecution(
        operationKey: String,
        operationType: String,
        fingerprint: String,
        resultEntityId: String,
        transactionId: String?
    ) {
        if (ledgerDao.findOperationByKey(operationKey) != null) return
        ledgerDao.insertOperationExecution(
            OperationExecutionEntity(
                operationKey = operationKey,
                operationType = operationType,
                requestFingerprint = fingerprint,
                resultEntityId = resultEntityId,
                transactionId = transactionId
            )
        )
    }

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

        // 1. Explicitly reject if date falls inside ANY closed fiscal year
        val closedMatch = allYears.firstOrNull { fy ->
            fy.status == FiscalYearStatus.CLOSED &&
                txDateEpochMs >= fy.startDateEpochMs &&
                txDateEpochMs <= fy.endDateEpochMs
        }
        if (closedMatch != null) {
            throw AccountingException("يمنع الترحيل المباشر داخل سنة مالية مغلقة (${closedMatch.label})")
        }

        // Also guard against closed calendar year recorded in year_closings
        val calendarYear = Instant.ofEpochMilli(txDateEpochMs).atZone(ZoneId.systemDefault()).toLocalDate().year
        val closedByRecord = closingDao.getYearClosingByFiscalYear("FY-$calendarYear")
        if (closedByRecord != null) {
            throw AccountingException("يمنع الترحيل المباشر داخل السنة المالية المغلقة (FY-$calendarYear)")
        }

        // 2. Find OPEN fiscal year covering txDateEpochMs
        val openMatches = allYears.filter { fy ->
            fy.status == FiscalYearStatus.OPEN &&
                txDateEpochMs >= fy.startDateEpochMs &&
                txDateEpochMs <= fy.endDateEpochMs
        }
        val matched = when {
            expectedFiscalYearId != null -> openMatches.firstOrNull { it.id == expectedFiscalYearId }
                ?: throw AccountingException("التاريخ المحدد لا يقع ضمن السنة المالية المفتوحة المطلوبة ($expectedFiscalYearId)")
            openMatches.isNotEmpty() -> openMatches.first()
            else -> {
                val activeOpen = allYears.firstOrNull { it.status == FiscalYearStatus.OPEN }
                    ?: throw AccountingException("لا توجد سنة مالية مفتوحة حالياً")
                val txDate = Instant.ofEpochMilli(txDateEpochMs).atZone(ZoneId.systemDefault()).toLocalDate()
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
            throw AccountingException("يوم ($dk) مغلق محاسبياً لهذه الشركة — لا يمكن الترحيل أو التعديل فيه؛ سجّل قيداً تصحيحياً في يوم مفتوح")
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
            if (role.accountType.isDebitNormal) {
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

    // ======================== WALLET-AWARE ADVANCE & COLLECTION ALLOCATIONS ========================

    suspend fun allocateCompanyAdvances(
        companyId: String,
        walletId: String,
        currencyCode: String,
        amount: BigDecimal,
        explicitAdvanceId: String? = null
    ): List<AllocationEngine.ProposedAllocation> {
        val allInCurrency = profDao.getCompanyAdvancesForCurrency(companyId, currencyCode)
        if (explicitAdvanceId != null) {
            val adv = allInCurrency.firstOrNull { it.id == explicitAdvanceId }
                ?: throw AccountingException("السلفة المحددة غير موجودة أو تابعة لشركة/عملة أخرى")
            if (adv.remainingCash < amount) {
                throw AccountingException("المتبقي نقداً في السلفة (${adv.remainingCash}) غير كافٍ للمبلغ ($amount)")
            }
            return listOf(AllocationEngine.ProposedAllocation(adv.id, amount))
        }

        // Prefer advances originally received into this exact wallet; fall back to transferred advances in same currency
        val sameWallet = profDao.getCompanyAdvancesForWalletAndCurrency(companyId, walletId, currencyCode)
        val sameWalletIds = sameWallet.map { it.id }.toSet()
        val otherWallets = allInCurrency.filter { it.id !in sameWalletIds }
        val ordered = sameWallet + otherWallets

        val remaining = ordered.filter { it.remainingCash > BigDecimal.ZERO }
        val totalAvail = remaining.fold(BigDecimal.ZERO) { acc, a -> acc.add(a.remainingCash) }
        if (totalAvail < amount) {
            throw AccountingException("مجموع المتبقي في سلف الشركة ($totalAvail $currencyCode) غير كافٍ للمبلغ ($amount)")
        }

        val result = mutableListOf<AllocationEngine.ProposedAllocation>()
        var left = amount
        for (adv in remaining) {
            if (left <= BigDecimal.ZERO) break
            val take = left.min(adv.remainingCash)
            result += AllocationEngine.ProposedAllocation(adv.id, take)
            left = left.subtract(take)
        }
        return result
    }

    suspend fun allocateCompanyCollections(
        companyId: String,
        walletId: String,
        currencyCode: String,
        amount: BigDecimal,
        explicitCollectionId: String? = null
    ): List<AllocationEngine.ProposedAllocation> {
        val allInCurrency = profDao.getCompanyCollectionsForCurrency(companyId, currencyCode)
        if (explicitCollectionId != null) {
            val col = allInCurrency.firstOrNull { it.id == explicitCollectionId }
                ?: throw AccountingException("عملية القبض المحددة غير موجودة أو تابعة لشركة/عملة أخرى")
            if (col.remainingCash < amount) {
                throw AccountingException("المتبقي نقداً في عملية القبض (${col.remainingCash}) غير كافٍ للمبلغ ($amount)")
            }
            return listOf(AllocationEngine.ProposedAllocation(col.id, amount))
        }

        val sameWallet = profDao.getCompanyCollectionsForWalletAndCurrency(companyId, walletId, currencyCode)
        val sameWalletIds = sameWallet.map { it.id }.toSet()
        val otherWallets = allInCurrency.filter { it.id !in sameWalletIds }
        val ordered = sameWallet + otherWallets

        val remaining = ordered.filter { it.remainingCash > BigDecimal.ZERO }
        val totalAvail = remaining.fold(BigDecimal.ZERO) { acc, c -> acc.add(c.remainingCash) }
        if (totalAvail < amount) {
            throw AccountingException("مجموع المتبقي في مقبوضات الزبائن ($totalAvail $currencyCode) غير كافٍ للمبلغ ($amount)")
        }

        val result = mutableListOf<AllocationEngine.ProposedAllocation>()
        var left = amount
        for (col in remaining) {
            if (left <= BigDecimal.ZERO) break
            val take = left.min(col.remainingCash)
            result += AllocationEngine.ProposedAllocation(col.id, take)
            left = left.subtract(take)
        }
        return result
    }

    // ======================== POST-REVERSAL CASH GUARD ========================

    suspend fun verifyPostReversalCashNonNegative(reversalLines: List<JournalLineDraft>) {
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
    }

    // ======================== FX FUNCTIONAL VALUE HELPER ========================

    suspend fun resolveFunctionalAmountOrNull(
        amount: BigDecimal,
        fromCurrency: String,
        functionalCurrency: String
    ): BigDecimal? {
        if (fromCurrency.equals(functionalCurrency, ignoreCase = true)) return amount
        val rates = adminDao.getAllExchangeRates()
        val resolved = ExchangeRateResolver.resolveRate(fromCurrency, functionalCurrency, rates) ?: return null
        return amount.multiply(resolved.rate).setScale(2, java.math.RoundingMode.HALF_UP)
    }
}
