package com.example.hesabati.data

import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.accounting.AccountingPostingRules
import com.example.hesabati.core.accounting.FinancialIntegrityChecker
import com.example.hesabati.core.accounting.JournalEntryDraft
import com.example.hesabati.core.accounting.JournalLineDraft
import com.example.hesabati.core.accounting.JournalValidator
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.accounting.PostingCommand
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.FiscalYearStatus
import com.example.hesabati.core.model.FundingSourceType
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Handles Daily Closing, Reopening, Fiscal Year Closing, and Cash Reconciliation
 * with strict accounting invariants and integrity pre-checks.
 */
internal class ClosingService(
    private val db: HesabatiDatabase,
    private val adminDao: CoreAdminDao,
    private val ledgerDao: LedgerDao,
    private val profDao: ProfessionalDao,
    private val closingDao: ClosingReportingDao,
    private val postingService: LedgerPostingService
) {

    suspend fun saveDailyClosing(
        scopeKey: String,
        dateKey: String,
        openingSummary: String = "",
        closingSummary: String = "",
        pendingCount: Int = -1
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

        // Compute real opening/closing summaries & pending items from ledger when caller leaves defaults blank
        val resolvedOpening = if (openingSummary.isNotBlank()) openingSummary else computeBalanceSummaryBefore(scopeKey, dayStartMs)
        val resolvedClosing = if (closingSummary.isNotBlank()) closingSummary else computeBalanceSummaryBefore(scopeKey, nextDayStartMs)
        val resolvedPending = if (pendingCount >= 0) pendingCount else computePendingItemsCount(scopeKey)

        val entity = (existing?.copy(
            openingBalanceSummary = resolvedOpening,
            closingBalanceSummary = resolvedClosing,
            pendingItemsCount = resolvedPending,
            isFinalized = true,
            reopenedReason = null,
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
                summary = "إغلاق يومي نهائي ($dateKey) للنطاق $scopeKey — معلقات: $resolvedPending"
            )
        )
        return entity
    }

    suspend fun reopenDailyClosing(
        scopeKey: String,
        dateKey: String,
        reason: String
    ): DailyClosingEntity {
        val cleanReason = reason.trim()
        if (cleanReason.isBlank()) {
            throw AccountingException("سبب إعادة فتح اليوم مطلوب للتوثيق في سجل التدقيق")
        }
        val parsedDate = try {
            LocalDate.parse(dateKey, DateTimeFormatter.ISO_LOCAL_DATE)
        } catch (e: Exception) {
            throw AccountingException("صيغة تاريخ الإغلاق غير صالحة ($dateKey)")
        }
        val dayStartMs = parsedDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        postingService.requireOpenFiscalYear(dayStartMs)

        val existing = closingDao.getDailyClosing(scopeKey, dateKey)
            ?: throw AccountingException("لا يوجد إغلاق يومي مسجل بتاريخ $dateKey للنطاق $scopeKey")
        if (!existing.isFinalized) {
            throw AccountingException("يوم $dateKey مفتوح بالفعل")
        }

        val reopened = existing.copy(
            isFinalized = false,
            reopenedReason = cleanReason
        )
        closingDao.upsertDailyClosing(reopened)
        adminDao.insertAuditLog(
            AuditLogEntity(
                action = "REOPEN_DAILY_CLOSING",
                entityType = "CLOSING",
                entityId = reopened.id,
                summary = "إعادة فتح اليوم ($dateKey / $scopeKey) — السبب: $cleanReason"
            )
        )
        return reopened
    }

    /**
     * Idempotent Fiscal Year Closing inside a single unified database.
     * - Runs full FinancialIntegrityChecker audit (blocks if any CRITICAL violation exists).
     * - Verifies trial balance is balanced.
     * - Closes ONLY temporary Revenue/Expense accounts into Retained Earnings using TransactionType.YEAR_CLOSING.
     * - Marks current FY CLOSED and opens next FY.
     */
    suspend fun closeFiscalYear(
        fiscalYearId: String,
        preClosingBackupPath: String,
        verifyBackupFileExists: Boolean = false,
        commitClosingJournal: suspend (JournalEntryDraft) -> FinancialTransactionEntity
    ): YearClosingEntity {
        if (preClosingBackupPath.isBlank()) {
            throw AccountingException("يجب إنشاء نسخة احتياطية مشفرة قبل إغلاق السنة المالية")
        }
        if (verifyBackupFileExists) {
            val f = File(preClosingBackupPath)
            if (!f.exists() || f.length() <= 0L) {
                throw AccountingException("ملف النسخة الاحتياطية قبل الإغلاق غير موجود أو فارغ")
            }
        }

        closingDao.getYearClosingByFiscalYear(fiscalYearId)?.let {
            throw AccountingException("هذه السنة المالية مغلقة ومرحّلة مسبقاً — يمنع الترحيل المزدوج")
        }
        val fy = adminDao.getFiscalYearById(fiscalYearId) ?: throw AccountingException("السنة المالية غير موجودة")
        if (fy.status == FiscalYearStatus.CLOSED) {
            throw AccountingException("السنة المالية مغلقة مسبقاً")
        }

        // Pre-closing full integrity check
        val auditReport = FinancialIntegrityChecker.runFullAudit(db)
        if (auditReport.criticalCount > 0) {
            val firstIssue = auditReport.issues.first { it.severity == FinancialIntegrityChecker.IssueSeverity.CRITICAL }
            throw AccountingException(
                "تعذر إغلاق السنة المالية لوجود ${auditReport.criticalCount} مشكلة حرجة في سلامة البيانات: ${firstIssue.titleAr} (${firstIssue.detailsAr})"
            )
        }

        val yearLines = ledgerDao.getPostedJournalLinesForYear(fiscalYearId).map { it.toDraft() }
        if (!JournalValidator.isTrialBalanceBalanced(yearLines)) {
            throw AccountingException("ميزان المراجعة غير متوازن — يجب معالجة التباين قبل الإغلاق السنوي")
        }

        // Close temporary accounts (REVENUE & EXPENSE) into RETAINED_EARNINGS per owner + currency
        val tempLines = yearLines.filter { !it.accountRole.accountType.isPermanent }
        val grouped = tempLines.groupBy { Triple(it.ownerId, it.currencyCode.uppercase(), it.accountRole) }
        val closingJournalLines = mutableListOf<JournalLineDraft>()
        val netByOwnerCurrency = mutableMapOf<Pair<String, String>, BigDecimal>()

        for ((key, list) in grouped) {
            val (ownerId, currency, role) = key
            val dr = list.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit) }
            val cr = list.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.credit) }
            val net = dr.subtract(cr) // positive = debit balance (expense), negative = credit balance (revenue)
            if (net.compareTo(BigDecimal.ZERO) == 0) continue

            if (net > BigDecimal.ZERO) {
                closingJournalLines += JournalLineDraft(
                    accountId = role.accountId(ownerId), accountRole = role, ownerId = ownerId,
                    currencyCode = currency, credit = net, functionalCurrencyCode = currency, functionalCredit = net,
                    memo = "إقفال حساب مؤقت نهاية ${fy.label}"
                )
            } else {
                val absNet = net.abs()
                closingJournalLines += JournalLineDraft(
                    accountId = role.accountId(ownerId), accountRole = role, ownerId = ownerId,
                    currencyCode = currency, debit = absNet, functionalCurrencyCode = currency, functionalDebit = absNet,
                    memo = "إقفال حساب مؤقت نهاية ${fy.label}"
                )
            }
            val ocKey = ownerId to currency
            netByOwnerCurrency[ocKey] = (netByOwnerCurrency[ocKey] ?: BigDecimal.ZERO).add(net)
        }

        for ((ocKey, netDrMinusCr) in netByOwnerCurrency) {
            if (netDrMinusCr.compareTo(BigDecimal.ZERO) == 0) continue
            val (ownerId, currency) = ocKey
            if (netDrMinusCr > BigDecimal.ZERO) {
                closingJournalLines += JournalLineDraft(
                    accountId = AccountRole.RETAINED_EARNINGS.accountId(ownerId),
                    accountRole = AccountRole.RETAINED_EARNINGS, ownerId = ownerId,
                    currencyCode = currency, debit = netDrMinusCr, functionalCurrencyCode = currency, functionalDebit = netDrMinusCr,
                    memo = "ترحيل صافي النتيجة إلى الأرباح المرحلة (${fy.label})"
                )
            } else {
                val profit = netDrMinusCr.abs()
                closingJournalLines += JournalLineDraft(
                    accountId = AccountRole.RETAINED_EARNINGS.accountId(ownerId),
                    accountRole = AccountRole.RETAINED_EARNINGS, ownerId = ownerId,
                    currencyCode = currency, credit = profit, functionalCurrencyCode = currency, functionalCredit = profit,
                    memo = "ترحيل صافي النتيجة إلى الأرباح المرحلة (${fy.label})"
                )
            }
        }

        if (closingJournalLines.size >= 2) {
            val closingDraft = AccountingPostingRules.generateJournal(
                PostingCommand.YearClosing(
                    idempotencyKey = "YEAR_CLOSE_$fiscalYearId",
                    fiscalYearId = fiscalYearId,
                    dateEpochMs = fy.endDateEpochMs,
                    description = "قيد إقفال الحسابات المؤقتة لنهاية ${fy.label}",
                    closingLines = closingJournalLines
                )
            )
            commitClosingJournal(closingDraft)
        }

        val now = System.currentTimeMillis()
        adminDao.upsertFiscalYear(
            fy.copy(
                status = FiscalYearStatus.CLOSED,
                closedAtEpochMs = now,
                preClosingBackupRef = preClosingBackupPath
            )
        )

        val nextYearNum = LocalDate.ofInstant(Instant.ofEpochMilli(fy.endDateEpochMs), ZoneId.systemDefault()).year + 1
        val nextStart = LocalDate.of(nextYearNum, 1, 1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val nextEnd = LocalDate.of(nextYearNum, 12, 31).atTime(23, 59, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val nextFyId = "FY-$nextYearNum"
        val existingNext = adminDao.getFiscalYearById(nextFyId)
        val nextFy = existingNext?.copy(status = FiscalYearStatus.OPEN) ?: FiscalYearEntity(
            id = nextFyId,
            label = "السنة المالية $nextYearNum",
            scopeOwnerId = fy.scopeOwnerId,
            startDateEpochMs = nextStart,
            endDateEpochMs = nextEnd,
            status = FiscalYearStatus.OPEN
        )
        adminDao.upsertFiscalYear(nextFy)

        val yearClosing = YearClosingEntity(
            fiscalYearId = fiscalYearId,
            nextFiscalYearId = nextFy.id,
            idempotencyKey = "YC_$fiscalYearId",
            preClosingBackupPath = preClosingBackupPath,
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

    private suspend fun computePendingItemsCount(scopeKey: String): Int {
        val expenses = profDao.getAllCompanyExpensesOnce()
        val collections = profDao.getAllCollectionsOnce()
        val txs = ledgerDao.getAllTransactionsOnce()
        val reversedIds = txs.filter { it.status == com.example.hesabati.core.model.TransactionStatus.REVERSED }.map { it.id }.toSet()

        val activeExpenses = expenses.filter {
            it.transactionId !in reversedIds && (scopeKey == "ALL" || it.companyId == scopeKey)
        }
        val activeCollections = collections.filter {
            it.transactionId !in reversedIds && (scopeKey == "ALL" || it.companyId == scopeKey)
        }
        val unapprovedCount = activeExpenses.count { it.unapprovedAmount > BigDecimal.ZERO }
        val undeliveredCount = activeCollections.count { it.remainingCash > BigDecimal.ZERO }
        return unapprovedCount + undeliveredCount
    }
}
