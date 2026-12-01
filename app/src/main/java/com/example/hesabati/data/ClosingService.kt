package com.example.hesabati.data

import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.accounting.AccountingPostingRules
import com.example.hesabati.core.accounting.FinancialIntegrityChecker
import com.example.hesabati.core.accounting.JournalEntryDraft
import com.example.hesabati.core.accounting.JournalLineDraft
import com.example.hesabati.core.accounting.JournalValidator
import com.example.hesabati.core.accounting.PostingCommand
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.FiscalYearStatus
import com.example.hesabati.core.model.TransactionStatus
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Handles Daily Closing and Fiscal Year Closing with strict accounting invariants:
 * - Daily Closing ALWAYS computes opening/closing summaries & as-of-date pending items from DB (FIX 34).
 * - Finalized Daily Closings are strictly immutable — reopening is prohibited by policy (FIX 34).
 * - Fiscal Year Closing requires a verified encrypted backup, runs full integrity audit inside lock (FIX 02 & 32),
 *   and closes temporary accounts preserving BOTH original & historical functional currencies (FIX 33).
 */
internal class ClosingService(
    private val db: HesabatiDatabase,
    private val adminDao: CoreAdminDao,
    private val ledgerDao: LedgerDao,
    private val profDao: ProfessionalDao,
    private val closingDao: ClosingReportingDao,
    private val postingService: LedgerPostingService
) {

    /**
     * Finalizes a Daily Closing strictly computing all figures from the authoritative DB state (FIX 34).
     * Caller-supplied summary/count parameters are ignored to guarantee UI snapshots can never spoof closing figures.
     */
    suspend fun saveDailyClosing(
        scopeKey: String,
        dateKey: String,
        @Suppress("UNUSED_PARAMETER") openingSummary: String = "",
        @Suppress("UNUSED_PARAMETER") closingSummary: String = "",
        @Suppress("UNUSED_PARAMETER") pendingCount: Int = -1
    ): DailyClosingEntity {
        val parsedDate = try {
            LocalDate.parse(dateKey, DateTimeFormatter.ISO_LOCAL_DATE)
        } catch (e: Exception) {
            throw AccountingException("صيغة تاريخ الإغلاق اليومي غير صالحة ($dateKey)")
        }
        val dayStartMs = parsedDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val nextDayStartMs = parsedDate.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

        // Ensure date belongs to an open fiscal year
        postingService.requireOpenFiscalYear(dayStartMs)

        // Block silent overwrite of an already finalized closing
        val existing = closingDao.getDailyClosing(scopeKey, dateKey)
        if (existing != null && existing.isFinalized) {
            throw AccountingException("تم إغلاق يوم $dateKey لنطاق ($scopeKey) مسبقاً — يمنع الكتابة فوق إغلاق نهائي")
        }

        // FIX 34: ALWAYS compute opening/closing summaries & as-of-date pending count strictly from DB
        val resolvedOpening = computeBalanceSummaryBefore(scopeKey, dayStartMs)
        val resolvedClosing = computeBalanceSummaryBefore(scopeKey, nextDayStartMs)
        val resolvedPending = computePendingItemsCountAsOf(scopeKey, nextDayStartMs)

        val entity = (existing?.copy(
            openingBalanceSummary = resolvedOpening,
            closingBalanceSummary = resolvedClosing,
            pendingItemsCount = resolvedPending,
            isFinalized = true,
            closedAtEpochMs = System.currentTimeMillis()
        )) ?: DailyClosingEntity(
            scopeKey = scopeKey,
            closingDateKey = dateKey,
            openingBalanceSummary = resolvedOpening,
            closingBalanceSummary = resolvedClosing,
            pendingItemsCount = resolvedPending,
            isFinalized = true
        )
        closingDao.upsertDailyClosing(entity)
        adminDao.insertAuditLog(
            AuditLogEntity(
                action = "DAILY_CLOSING",
                entityType = "CLOSING",
                entityId = entity.id,
                summary = "إغلاق يومي نهائي ($dateKey) للنطاق $scopeKey — افتتاحي: $resolvedOpening | ختامي: $resolvedClosing | معلقات: $resolvedPending"
            )
        )
        return entity
    }

    /**
     * FIX 34: Reopening a finalized daily closing is strictly prohibited by accounting immutability policy.
     * Historical records with `reopenedReason` remain readable in DB/UI for audit history.
     */
    suspend fun reopenDailyClosing(
        scopeKey: String,
        dateKey: String,
        reason: String
    ): DailyClosingEntity {
        throw AccountingException(
            "إعادة فتح اليوم المغلق ($dateKey / $scopeKey) متوقفة وفق سياسة السلامة المحاسبية — استخدم قيداً عكسياً أو تصحيحياً في يوم مفتوح"
        )
    }

    /**
     * Idempotent Fiscal Year Closing inside a single unified database (FIX 02, 32, 33).
     * - Requires a verified existing pre-closing encrypted backup file (no bypass flag).
     * - Runs full FinancialIntegrityChecker audit inside the held maintenance lock (blocks on CRITICAL or INCOMPLETE_AUDIT).
     * - Verifies trial balance is balanced.
     * - Closes ONLY temporary Revenue/Expense accounts into Retained Earnings preserving BOTH original currency
     *   AND historical functional currency amounts (never revaluing historical functional entries at today's rate).
     * - Verifies post-closing invariants (temporary accounts net zero, balanced functional trial balance, permanent accounts preserved).
     * - Marks current FY CLOSED and opens next FY.
     */
    suspend fun closeFiscalYear(
        fiscalYearId: String,
        verifiedBackup: com.example.hesabati.core.backup.BackupEngine.VerifiedBackup,
        commitClosingJournal: suspend (JournalEntryDraft) -> FinancialTransactionEntity
    ): YearClosingEntity {
        val backupPath = verifiedBackup.history.filePath
        if (backupPath.isBlank() || verifiedBackup.dbChecksumSha256.isBlank()) {
            throw AccountingException("بيانات التحقق من النسخة الاحتياطية غير مكتملة — تم إيقاف إغلاق السنة المالية")
        }
        val backupFile = File(backupPath)
        if (!backupFile.exists() || !backupFile.isFile || backupFile.length() <= 0L) {
            throw AccountingException("ملف النسخة الاحتياطية المتحقق منه غير موجود أو فارغ — تم إيقاف إغلاق السنة المالية")
        }

        closingDao.getYearClosingByFiscalYear(fiscalYearId)?.let {
            throw AccountingException("هذه السنة المالية مغلقة ومرحّلة مسبقاً — يمنع الترحيل المزدوج")
        }
        val fy = adminDao.getFiscalYearById(fiscalYearId) ?: throw AccountingException("السنة المالية غير موجودة")
        if (fy.status == FiscalYearStatus.CLOSED) {
            throw AccountingException("السنة المالية مغلقة مسبقاً")
        }

        // Pre-closing full integrity check (FIX 02 & FIX 32 — locked path avoids re-acquiring coordinator Mutex)
        val auditReport = FinancialIntegrityChecker.runFullAuditLocked(db)
        if (auditReport.status == FinancialIntegrityChecker.AuditStatus.INCOMPLETE_AUDIT) {
            throw AccountingException("تعذر إغلاق السنة المالية لأن فحص السلامة المحاسبية لم يكتمل بشكل سليم")
        }
        if (auditReport.criticalCount > 0) {
            val firstIssue = auditReport.issues.first { it.severity == FinancialIntegrityChecker.IntegritySeverity.CRITICAL }
            throw AccountingException(
                "تعذر إغلاق السنة المالية لوجود ${auditReport.criticalCount} مشكلة حرجة في سلامة البيانات: ${firstIssue.category} (${firstIssue.descriptionAr})"
            )
        }

        val yearLines = ledgerDao.getPostedJournalLinesForYear(fiscalYearId).map { it.toDraft() }
        if (!JournalValidator.isTrialBalanceBalanced(yearLines)) {
            throw AccountingException("ميزان المراجعة غير متوازن — يجب معالجة التباين قبل الإغلاق السنوي")
        }

        // Snapshot permanent accounts before closing so post-closing verification guarantees zero mutation of permanent balances
        data class PermanentKey(val ownerId: String, val role: AccountRole, val origCur: String, val funcCur: String)
        val prePermanentNet = yearLines.filter { it.accountRole.accountType.isPermanent }
            .groupBy { PermanentKey(it.ownerId, it.accountRole, it.currencyCode.trim().uppercase(), it.functionalCurrencyCode.trim().uppercase()) }
            .mapValues { (_, list) ->
                list.fold(BigDecimal.ZERO) { a, l -> a.add(l.debit).subtract(l.credit) } to
                    list.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalDebit).subtract(l.functionalCredit) }
            }

        // FIX 25: Close temporary accounts preserving BOTH original currency AND historical functional currency amounts.
        // Handles cases where netOrig == 0 while netFunc != 0 cleanly without violating JournalLineDraft.
        data class TempGroupKey(
            val ownerId: String,
            val role: AccountRole,
            val origCurrency: String,
            val funcCurrency: String
        )
        data class RetainedKey(
            val ownerId: String,
            val origCurrency: String,
            val funcCurrency: String
        )

        val tempLines = yearLines.filter { !it.accountRole.accountType.isPermanent }
        val grouped = tempLines.groupBy {
            TempGroupKey(
                ownerId = it.ownerId,
                role = it.accountRole,
                origCurrency = it.currencyCode.trim().uppercase(),
                funcCurrency = it.functionalCurrencyCode.trim().uppercase()
            )
        }

        val closingJournalLines = mutableListOf<JournalLineDraft>()
        val retainedOrigAccum = linkedMapOf<RetainedKey, BigDecimal>()
        val retainedFuncAccum = linkedMapOf<RetainedKey, BigDecimal>()

        for ((key, list) in grouped) {
            val netOrig = list.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit).subtract(l.credit) }
            val netFunc = list.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.functionalDebit).subtract(l.functionalCredit) }
            if (netOrig.compareTo(BigDecimal.ZERO) == 0 && netFunc.compareTo(BigDecimal.ZERO) == 0) continue

            val origDebit = if (netOrig < BigDecimal.ZERO) netOrig.abs() else BigDecimal.ZERO
            val origCredit = if (netOrig > BigDecimal.ZERO) netOrig else BigDecimal.ZERO
            val funcDebit = if (netFunc < BigDecimal.ZERO) netFunc.abs() else BigDecimal.ZERO
            val funcCredit = if (netFunc > BigDecimal.ZERO) netFunc else BigDecimal.ZERO

            closingJournalLines += JournalLineDraft(
                accountId = key.role.accountId(key.ownerId),
                accountRole = key.role,
                ownerId = key.ownerId,
                currencyCode = key.origCurrency,
                debit = origDebit,
                credit = origCredit,
                functionalCurrencyCode = key.funcCurrency,
                functionalDebit = funcDebit,
                functionalCredit = funcCredit,
                memo = "إقفال حساب مؤقت نهاية ${fy.label}"
            )

            val rKey = RetainedKey(key.ownerId, key.origCurrency, key.funcCurrency)
            retainedOrigAccum[rKey] = (retainedOrigAccum[rKey] ?: BigDecimal.ZERO).add(netOrig)
            retainedFuncAccum[rKey] = (retainedFuncAccum[rKey] ?: BigDecimal.ZERO).add(netFunc)
        }

        for (rKey in (retainedOrigAccum.keys + retainedFuncAccum.keys)) {
            val netOrig = retainedOrigAccum[rKey] ?: BigDecimal.ZERO
            val netFunc = retainedFuncAccum[rKey] ?: BigDecimal.ZERO
            if (netOrig.compareTo(BigDecimal.ZERO) == 0 && netFunc.compareTo(BigDecimal.ZERO) == 0) continue

            val origDebit = if (netOrig > BigDecimal.ZERO) netOrig else BigDecimal.ZERO
            val origCredit = if (netOrig < BigDecimal.ZERO) netOrig.abs() else BigDecimal.ZERO
            val funcDebit = if (netFunc > BigDecimal.ZERO) netFunc else BigDecimal.ZERO
            val funcCredit = if (netFunc < BigDecimal.ZERO) netFunc.abs() else BigDecimal.ZERO

            closingJournalLines += JournalLineDraft(
                accountId = AccountRole.RETAINED_EARNINGS.accountId(rKey.ownerId),
                accountRole = AccountRole.RETAINED_EARNINGS,
                ownerId = rKey.ownerId,
                currencyCode = rKey.origCurrency,
                debit = origDebit,
                credit = origCredit,
                functionalCurrencyCode = rKey.funcCurrency,
                functionalDebit = funcDebit,
                functionalCredit = funcCredit,
                memo = "ترحيل صافي النتيجة إلى الأرباح المرحلة (${fy.label})"
            )
        }

        val zone = LedgerPostingService.accountingZone()
        val endDateExclusive = LedgerPostingService.effectiveEndExclusive(fy, zone)
        val closingEntryTimestamp = (endDateExclusive - 1L).coerceAtLeast(fy.startDateEpochMs)

        if (closingJournalLines.size >= 2) {
            val closingDraft = AccountingPostingRules.generateJournal(
                PostingCommand.YearClosing(
                    idempotencyKey = "YEAR_CLOSE_$fiscalYearId",
                    fiscalYearId = fiscalYearId,
                    dateEpochMs = closingEntryTimestamp,
                    description = "قيد إقفال الحسابات المؤقتة لنهاية ${fy.label}",
                    closingLines = closingJournalLines
                )
            )
            commitClosingJournal(closingDraft)
        }

        // FIX 25: Post-closing invariant verification inside the transaction
        val postYearLines = ledgerDao.getPostedJournalLinesForYear(fiscalYearId).map { it.toDraft() }
        if (!JournalValidator.isTrialBalanceBalanced(postYearLines)) {
            throw AccountingException("فشل التحقق بعد الإغلاق: ميزان المراجعة الوظيفي للسنة المالية غير متوازن")
        }
        val postTempGroups = postYearLines
            .filter { !it.accountRole.accountType.isPermanent }
            .groupBy {
                TempGroupKey(
                    ownerId = it.ownerId,
                    role = it.accountRole,
                    origCurrency = it.currencyCode.trim().uppercase(),
                    funcCurrency = it.functionalCurrencyCode.trim().uppercase()
                )
            }
        for ((key, lines) in postTempGroups) {
            val remOrig = lines.fold(BigDecimal.ZERO) { a, l -> a.add(l.debit).subtract(l.credit) }
            val remFunc = lines.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalDebit).subtract(l.functionalCredit) }
            if (remOrig.compareTo(BigDecimal.ZERO) != 0 || remFunc.compareTo(BigDecimal.ZERO) != 0) {
                throw AccountingException(
                    "فشل التحقق بعد الإغلاق: الحساب المؤقت (${key.role.name}/${key.origCurrency}) لم يصبح صفراً (أصلي=$remOrig، وظيفي=$remFunc)"
                )
            }
        }
        val postPermanentNet = postYearLines
            .filter { it.accountRole.accountType.isPermanent && it.accountRole != AccountRole.RETAINED_EARNINGS }
            .groupBy { PermanentKey(it.ownerId, it.accountRole, it.currencyCode.trim().uppercase(), it.functionalCurrencyCode.trim().uppercase()) }
            .mapValues { (_, list) ->
                list.fold(BigDecimal.ZERO) { a, l -> a.add(l.debit).subtract(l.credit) } to
                    list.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalDebit).subtract(l.functionalCredit) }
            }
        for ((k, postVal) in postPermanentNet) {
            val preVal = prePermanentNet[k] ?: (BigDecimal.ZERO to BigDecimal.ZERO)
            if (preVal.first.compareTo(postVal.first) != 0 || preVal.second.compareTo(postVal.second) != 0) {
                throw AccountingException("فشل التحقق بعد الإغلاق: تغيرت أرصدة الحساب الدائم (${k.role.name}/${k.origCur}) أثناء الإقفال")
            }
        }

        val now = System.currentTimeMillis()
        adminDao.upsertFiscalYear(
            fy.copy(
                status = FiscalYearStatus.CLOSED,
                closedAtEpochMs = now,
                preClosingBackupRef = backupPath
            )
        )

        // FIX 27: Unified StartInclusive..EndExclusive bounds & NEVER reopen an already CLOSED next fiscal year
        val closingLocalYear = Instant.ofEpochMilli(closingEntryTimestamp).atZone(zone).toLocalDate().year
        val nextYearNum = closingLocalYear + 1
        val (nextStart, nextEndExclusive) = LedgerPostingService.fiscalYearBounds(nextYearNum, zone)
        val nextFyId = "FY-$nextYearNum"
        val existingNext = adminDao.getFiscalYearById(nextFyId)
        val nextFy = when {
            existingNext == null -> FiscalYearEntity(
                id = nextFyId,
                label = "السنة المالية $nextYearNum",
                scopeOwnerId = fy.scopeOwnerId,
                startDateEpochMs = nextStart,
                endDateEpochMs = nextEndExclusive,
                status = FiscalYearStatus.OPEN
            )
            existingNext.status == FiscalYearStatus.CLOSED -> {
                throw AccountingException("السنة المالية التالية ($nextFyId) مغلقة مسبقاً — يمنع تحويل سنة مغلقة إلى مفتوحة تلقائياً")
            }
            else -> existingNext
        }
        if (existingNext == null) {
            adminDao.upsertFiscalYear(nextFy)
        }

        val yearClosing = YearClosingEntity(
            fiscalYearId = fiscalYearId,
            nextFiscalYearId = nextFy.id,
            idempotencyKey = "YC_$fiscalYearId",
            preClosingBackupPath = backupPath,
            summaryJson = "{\"closedYear\":\"${fy.label}\",\"openedYear\":\"${nextFy.label}\",\"closedLines\":${closingJournalLines.size}}"
        )
        closingDao.insertYearClosing(yearClosing)
        adminDao.insertAuditLog(
            AuditLogEntity(
                action = "YEAR_CLOSING",
                entityType = "FISCAL_YEAR",
                entityId = fiscalYearId,
                summary = "إغلاق ${fy.label} وفتح ${nextFy.label} بنجاح (${closingJournalLines.size} بند إقفال)"
            )
        )
        return yearClosing
    }

    private suspend fun computeBalanceSummaryBefore(scopeKey: String, beforeEpochMs: Long): String {
        val lines = ledgerDao.getPostedJournalLinesBefore(beforeEpochMs)
            .filter { it.accountRole == AccountRole.CASH }
        val filtered = if (scopeKey == "ALL") {
            lines
        } else {
            val comp = adminDao.getCompanyById(scopeKey)
            if (comp != null) lines.filter { it.ownerId == comp.ownerId } else lines
        }
        val byCurrency = filtered.groupBy { it.currencyCode.uppercase() }
            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit).subtract(l.credit) } }
            .filterValues { it.compareTo(BigDecimal.ZERO) != 0 }
        if (byCurrency.isEmpty()) return "0"
        return byCurrency.entries.sortedBy { it.key }.joinToString(" | ") { (cur, bal) ->
            "${bal.stripTrailingZeros().toPlainString()} $cur"
        }
    }

    /**
     * Computes as-of-date pending items strictly for operations occurring on or before the closing date (FIX 34).
     */
    private suspend fun computePendingItemsCountAsOf(scopeKey: String, beforeEpochMs: Long): Int {
        val expenses = profDao.getAllCompanyExpensesOnce()
        val collections = profDao.getAllCollectionsOnce()
        val txs = ledgerDao.getAllTransactionsOnce()
        val reversedIds = txs.filter { it.status == TransactionStatus.REVERSED }.map { it.id }.toSet()

        val activeExpenses = expenses.filter {
            it.transactionId !in reversedIds &&
                it.expenseDateEpochMs < beforeEpochMs &&
                (scopeKey == "ALL" || it.companyId == scopeKey)
        }
        val activeCollections = collections.filter {
            it.transactionId !in reversedIds &&
                it.collectedAtEpochMs < beforeEpochMs &&
                (scopeKey == "ALL" || it.companyId == scopeKey)
        }
        val unapprovedCount = activeExpenses.count { it.unapprovedAmount > BigDecimal.ZERO }
        val undeliveredCount = activeCollections.count { it.remainingCash > BigDecimal.ZERO }
        return unapprovedCount + undeliveredCount
    }
}

