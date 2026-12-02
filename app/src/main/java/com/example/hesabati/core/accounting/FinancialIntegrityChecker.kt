package com.example.hesabati.core.accounting

import androidx.room.withTransaction
import com.example.hesabati.core.database.DatabaseMaintenanceCoordinator
import com.example.hesabati.core.database.HesabatiDatabase
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionStatus
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.model.WalletAccessMode
import com.example.hesabati.core.money.IsoCurrencies
import com.example.hesabati.data.TransactionAllocationFactory
import com.example.hesabati.data.toDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Read-Only Financial Integrity & Accounting Invariant Auditor (FIX 41–46).
 * Executes all checks inside a single consistent Room transaction snapshot (and optional maintenance lock)
 * without mutating user data, producing an honest 4-state AuditStatus report.
 */
object FinancialIntegrityChecker {

    enum class IntegritySeverity(val labelAr: String) {
        CRITICAL("حرج"),
        WARNING("تحذير"),
        INFO("معلومة")
    }

    enum class AuditStatus(val labelAr: String) {
        HEALTHY("سليم بالكامل"),
        HEALTHY_WITH_WARNINGS("سليم مع تحذيرات"),
        CRITICAL_ERRORS("أخطاء حرجة"),
        INCOMPLETE_AUDIT("فحص غير مكتمل")
    }

    data class IntegrityIssue(
        val severity: IntegritySeverity,
        val category: String,
        val affectedId: String,
        val descriptionAr: String,
        val suggestedActionAr: String
    )

    data class IntegrityReport(
        val checkedAtEpochMs: Long = System.currentTimeMillis(),
        val checkedTransactionsCount: Int,
        val checkedJournalEntriesCount: Int,
        val checkedJournalLinesCount: Int,
        val issues: List<IntegrityIssue>,
        val executedChecks: Int,
        val passedChecks: Int,
        val status: AuditStatus
    ) {
        val totalChecks: Int get() = executedChecks
        val criticalCount: Int get() = issues.count { it.severity == IntegritySeverity.CRITICAL }
        val warningCount: Int get() = issues.count { it.severity == IntegritySeverity.WARNING }
        val failedCategoriesCount: Int get() = issues.map { it.category }.distinct().size
        val isHealthy: Boolean get() = status == AuditStatus.HEALTHY
    }

    /**
     * Runs a full snapshot-consistent audit coordinated with [coordinator] so it never races with
     * concurrent writes or restores (FIX 41).
     */
    suspend fun runFullAudit(
        db: HesabatiDatabase,
        coordinator: DatabaseMaintenanceCoordinator? = null
    ): IntegrityReport {
        return if (coordinator != null) {
            coordinator.withExclusiveMaintenance { activeDb ->
                runFullAuditLocked(activeDb)
            }
        } else {
            runFullAuditLocked(db)
        }
    }

    /**
     * Internal audit entrypoint when the caller ALREADY holds the exclusive maintenance lock
     * (e.g., inside ClosingService.closeFiscalYear). Executes all reads inside a single consistent
     * Room transaction snapshot and NEVER mutates any table.
     */
    internal suspend fun runFullAuditLocked(db: HesabatiDatabase): IntegrityReport = withContext(Dispatchers.IO) {
        val issues = mutableListOf<IntegrityIssue>()
        var executedChecks = 0
        val failedCheckKeys = linkedSetOf<String>()

        fun recordIssue(checkKey: String, issue: IntegrityIssue) {
            issues += issue
            if (issue.severity != IntegritySeverity.INFO) {
                failedCheckKeys += checkKey
            }
        }

        try {
            db.withTransaction {
                val adminDao = db.coreAdminDao()
                val ledgerDao = db.ledgerDao()
                val profDao = db.professionalDao()
                val personalDao = db.personalWealthDao()

                val transactions = ledgerDao.getAllTransactionsOnce()
                val txById = transactions.associateBy { it.id }
                val reversedTxIds = transactions.filter { it.status == TransactionStatus.REVERSED }.map { it.id }.toSet()

                val journalEntries = ledgerDao.getAllJournalEntriesOnce()
                val entriesByTxId = journalEntries.groupBy { it.transactionId }
                val allRawLines = ledgerDao.getAllJournalLinesRawOnce()
                val linesByEntryId = allRawLines.groupBy { it.journalEntryId }
                val postedLines = ledgerDao.getAllPostedJournalLines().map { it.toDraft() }
                val operationExecutions = ledgerDao.getAllOperationExecutions()

                val fiscalYears = adminDao.getAllFiscalYears().associateBy { it.id }
                val currencies = adminDao.getAllCurrencies()
                val currencyScales = currencies.associate { it.code.trim().uppercase() to it.decimalPlaces }
                val wallets = adminDao.getAllWallets().associateBy { it.id }
                val allowedOwnersByWallet = adminDao.getAllWalletAllowedOwners()
                    .groupBy { it.walletId }
                    .mapValues { e -> e.value.map { it.ownerId }.toSet() }
                val companies = adminDao.getAllCompanies()
                val companyById = companies.associateBy { it.id }
                val companyByOwnerId = companies.associateBy { it.ownerId }
                val unresolvedConflicts = adminDao.getUnresolvedIntegrityConflicts()

                val advances = profDao.getAllAdvancesOnce()
                val advanceById = advances.associateBy { it.id }
                val collections = profDao.getAllCollectionsOnce()
                val collectionById = collections.associateBy { it.id }
                val companyExpenses = profDao.getAllCompanyExpensesOnce()
                val expenseSplits = profDao.getAllExpenseSplitsOnce()
                val settlements = profDao.getAllSettlementsOnce()
                val settlementItems = profDao.getAllSettlementItemsOnce()
                val txAllocations = ledgerDao.getAllTransactionAllocationsOnce()
                val custodyWalletAllocs = profDao.getAllCustodyWalletAllocationsOnce()
                val intercompanyFinancings = profDao.getAllIntercompanyFinancingsOnce()
                val intercompanySettlements = profDao.getAllIntercompanySettlementsOnce()
                val reconciliations = db.closingReportingDao().getAllReconciliationsOnce()

                val goldLots = personalDao.getAllGoldLotsIncludingReversed()
                val goldDisposals = personalDao.getAllGoldDisposalsOnce()
                val debts = personalDao.getAllDebtsOnce()
                val debtPayments = personalDao.getAllDebtPaymentsOnce()
                val savingGoals = personalDao.getAllSavingGoals()

                // CHECK 1: Journal entry line count & functional-currency balance
                executedChecks++
                for (je in journalEntries) {
                    val jeLines = linesByEntryId[je.id].orEmpty()
                    if (jeLines.size < 2) {
                        recordIssue(
                            "JOURNAL_BALANCE",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "توازن القيود",
                                affectedId = je.id,
                                descriptionAr = "القيد المحاسبي (${je.id}) يحتوي على أقل من سطرين (${jeLines.size}).",
                                suggestedActionAr = "استعد آخر نسخة احتياطية سليمة أو عالج القيد قبل الإغلاق السنوي."
                            )
                        )
                    }
                    val byFuncCur = jeLines.groupBy { it.functionalCurrencyCode.trim().uppercase() }
                    for ((fCur, grp) in byFuncCur) {
                        val sumDr = grp.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalDebit) }
                        val sumCr = grp.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalCredit) }
                        if (sumDr.compareTo(sumCr) != 0) {
                            recordIssue(
                                "JOURNAL_BALANCE",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "توازن القيود",
                                    affectedId = je.transactionId,
                                    descriptionAr = "القيد (${je.id}) غير متوازن بعملة $fCur: المدين=$sumDr، الدائن=$sumCr.",
                                    suggestedActionAr = "عالج القيد غير المتوازن عبر قيد عكسي أو استعادة نسخة احتياطية."
                                )
                            )
                        }
                    }
                }

                // CHECK 2: 1:1 link between FinancialTransaction and JournalEntry
                executedChecks++
                for (tx in transactions) {
                    if (tx.status == TransactionStatus.DRAFT) continue
                    val entries = entriesByTxId[tx.id].orEmpty()
                    if (entries.size != 1) {
                        recordIssue(
                            "TX_JOURNAL_LINK",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "ربط القيود بالحركات",
                                affectedId = tx.id,
                                descriptionAr = "الحركة (${tx.documentNumber}) مرتبطة بعدد غير صحيح من القيود (${entries.size}).",
                                suggestedActionAr = "تحقق من سلامة قاعدة البيانات أو استعد النسخة الاحتياطية."
                            )
                        )
                    }
                }
                for (je in journalEntries) {
                    if (!txById.containsKey(je.transactionId)) {
                        recordIssue(
                            "TX_JOURNAL_LINK",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "سجلات يتيمة",
                                affectedId = je.id,
                                descriptionAr = "قيد محاسبي يتيم (${je.id}) لا يرتبط بأي حركة مالية موجودة.",
                                suggestedActionAr = "افحص النسخ الاحتياطية السابقة وتجنب الإغلاق السنوي قبل المعالجة."
                            )
                        )
                    }
                }

                // CHECK 3: Orphan operational records & orphaned OperationExecutionEntity references (FIX 45)
                executedChecks++
                val activeAdvances = advances.filter { it.transactionId !in reversedTxIds }
                for (adv in activeAdvances) {
                    if (!txById.containsKey(adv.transactionId)) {
                        recordIssue(
                            "ORPHAN_RECORDS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "سجلات يتيمة",
                                affectedId = adv.id,
                                descriptionAr = "سلفة (${adv.internalNumber}) تشير إلى حركة مالية غير موجودة.",
                                suggestedActionAr = "راجع سجل التدقيق وتأكد من عدم وجود تلف في القاعدة."
                            )
                        )
                    }
                }
                val activeCollections = collections.filter { it.transactionId !in reversedTxIds }
                for (col in activeCollections) {
                    if (!txById.containsKey(col.transactionId)) {
                        recordIssue(
                            "ORPHAN_RECORDS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "سجلات يتيمة",
                                affectedId = col.id,
                                descriptionAr = "مقبوض زبون (${col.customerNameSnapshot}) يشير إلى حركة مالية غير موجودة.",
                                suggestedActionAr = "راجع سجل التدقيق وتأكد من عدم وجود تلف في القاعدة."
                            )
                        )
                    }
                }
                val activeExpenses = companyExpenses.filter { it.transactionId !in reversedTxIds }
                for (exp in activeExpenses) {
                    if (!txById.containsKey(exp.transactionId)) {
                        recordIssue(
                            "ORPHAN_RECORDS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "سجلات يتيمة",
                                affectedId = exp.id,
                                descriptionAr = "مصروف شركة (${exp.description}) يشير إلى حركة مالية غير موجودة.",
                                suggestedActionAr = "راجع سجل التدقيق قبل متابعة التسويات."
                            )
                        )
                    }
                }
                for (st in settlements.filter { !it.isReversed }) {
                    if (st.transactionId != null && !txById.containsKey(st.transactionId)) {
                        recordIssue(
                            "ORPHAN_RECORDS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "سجلات يتيمة",
                                affectedId = st.id,
                                descriptionAr = "سجل تسوية (${st.id}) يشير إلى حركة مالية غير موجودة.",
                                suggestedActionAr = "راجع مركز التسويات وسجل التدقيق."
                            )
                        )
                    }
                }
                for (op in operationExecutions) {
                    val txId = op.transactionId
                    if (!txId.isNullOrBlank() && !txById.containsKey(txId)) {
                        recordIssue(
                            "ORPHAN_RECORDS",
                            IntegrityIssue(
                                severity = IntegritySeverity.WARNING,
                                category = "سجلات يتيمة",
                                affectedId = op.operationKey,
                                descriptionAr = "سجل تنفيذ العملية (${op.operationType}/${op.operationKey}) يشير إلى حركة مالية غير موجودة ($txId).",
                                suggestedActionAr = "تحقق من سجلات التدقيق وتجنب إعادة استخدام نفس مفتاح العملية."
                            )
                        )
                    }
                }

                // CHECK 3B (FIX 09): Explicit SQL orphan & PRAGMA foreign_key_check queries
                executedChecks++
                val sqlDb = db.openHelper.readableDatabase
                val orphanSqlChecks = listOf(
                    "transaction_allocations" to "SELECT a.id FROM transaction_allocations a LEFT JOIN financial_transactions t ON t.id = a.transactionId WHERE t.id IS NULL",
                    "advances" to "SELECT a.id FROM advances a LEFT JOIN financial_transactions t ON t.id = a.transactionId WHERE t.id IS NULL",
                    "collections" to "SELECT c.id FROM collections c LEFT JOIN financial_transactions t ON t.id = c.transactionId WHERE t.id IS NULL",
                    "company_expenses" to "SELECT e.id FROM company_expenses e LEFT JOIN financial_transactions t ON t.id = e.transactionId WHERE t.id IS NULL",
                    "gold_disposals" to "SELECT d.id FROM gold_disposals d LEFT JOIN gold_lots g ON g.id = d.goldLotId WHERE g.id IS NULL",
                    "debt_payments" to "SELECT p.id FROM debt_payments p LEFT JOIN debts d ON d.id = p.debtId WHERE d.id IS NULL",
                    "custody_source_wallet_allocations" to "SELECT c.id FROM custody_source_wallet_allocations c LEFT JOIN companies co ON co.id = c.companyId LEFT JOIN wallets w ON w.id = c.walletId LEFT JOIN owners o ON o.id = c.ownerId WHERE co.id IS NULL OR w.id IS NULL OR o.id IS NULL"
                )
                for ((tbl, sql) in orphanSqlChecks) {
                    sqlDb.query(sql).use { cursor ->
                        while (cursor.moveToNext()) {
                            val orphanId = cursor.getString(0)
                            recordIssue(
                                "ORPHAN_SQL_RELATIONS",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "تخصيص أو سجل يتيم ($tbl)",
                                    affectedId = orphanId,
                                    descriptionAr = "السجل ($orphanId) في جدول ($tbl) يشير إلى مرجع مفقود أو محذوف.",
                                    suggestedActionAr = "عالج التعارض عبر أوامر التصحيح الموثقة."
                                )
                            )
                        }
                    }
                }
                sqlDb.query("PRAGMA foreign_key_check").use { fkCursor ->
                    while (fkCursor.moveToNext()) {
                        val fkTable = fkCursor.getString(0)
                        val fkRowId = fkCursor.getLong(1)
                        val fkParent = fkCursor.getString(2)
                        recordIssue(
                            "FOREIGN_KEY_VIOLATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "انتهاك علاقة مرجعية ($fkTable)",
                                affectedId = "$fkTable#$fkRowId",
                                descriptionAr = "صف ($fkRowId) في ($fkTable) ينتهك المفتاح الأجنبي إلى ($fkParent).",
                                suggestedActionAr = "راجع السجل التاريخي وأصلح المرجع المفقود."
                            )
                        )
                    }
                }

                // CHECK 4: Zero-tolerance Gold reconciliation (FIX 43)
                executedChecks++
                val activeGoldLots = goldLots.filter { !it.isReversed && it.transactionId !in reversedTxIds }
                val activeDisposals = goldDisposals.filter { !it.isReversed && it.transactionId !in reversedTxIds }
                val activeDisposalsByLot = activeDisposals.groupBy { it.goldLotId }

                val lotsCostByCurrency = activeGoldLots
                    .groupBy { it.currencyCode.trim().uppercase() }
                    .mapValues { (cur, list) ->
                        val scale = IsoCurrencies.resolveScale(cur, currencyScales)
                        list.fold(BigDecimal.ZERO) { a, l -> a.add(l.remainingBookCost) }.setScale(scale, RoundingMode.HALF_UP)
                    }
                val goldLedgerCurrencies = postedLines
                    .filter { it.accountRole == AccountRole.GOLD_ASSET && it.ownerId == PERSONAL_OWNER_ID }
                    .map { it.currencyCode.trim().uppercase() }
                    .toSet()

                for (cur in (lotsCostByCurrency.keys + goldLedgerCurrencies)) {
                    val scale = IsoCurrencies.resolveScale(cur, currencyScales)
                    val lotCost = (lotsCostByCurrency[cur] ?: BigDecimal.ZERO).setScale(scale, RoundingMode.HALF_UP)
                    val ledgerGold = LedgerBalanceCalculator.computeAccountBalance(
                        AccountRole.GOLD_ASSET, PERSONAL_OWNER_ID, cur, postedLines
                    ).setScale(scale, RoundingMode.HALF_UP)
                    if (lotCost.compareTo(ledgerGold) != 0) {
                        recordIssue(
                            "GOLD_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الذهب",
                                affectedId = "GOLD_$cur",
                                descriptionAr = "عدم تطابق دقيق لأصول الذهب ($cur): مجموع تكلفة المقتنيات المتبقية=$lotCost مقابل الدفتر=$ledgerGold.",
                                suggestedActionAr = "راجع حركات شراء وبيع الذهب أو عكس حركات البيع الأخيرة."
                            )
                        )
                    }
                }

                for (lot in activeGoldLots) {
                    val scale = IsoCurrencies.resolveScale(lot.currencyCode, currencyScales)
                    if (lot.hasAmbiguousLegacyWeight) {
                        recordIssue(
                            "GOLD_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الذهب",
                                affectedId = lot.id,
                                descriptionAr = "دفعة الذهب (${lot.label}) تحمل وزن غير ذهبي تاريخي غامض يتطلب تسوية يدوية موثقة.",
                                suggestedActionAr = "راجع سجل تعارضات الترحيل قبل عكس أو إغلاق السنة."
                            )
                        )
                    }
                    if (lot.remainingGrossWeightGrams < BigDecimal.ZERO ||
                        lot.remainingNonGoldWeightGrams < BigDecimal.ZERO ||
                        lot.remainingNonGoldWeightGrams > lot.remainingGrossWeightGrams ||
                        lot.remainingBookCost < BigDecimal.ZERO ||
                        lot.remainingGrossWeightGrams > lot.originalGrossWeightGrams ||
                        lot.remainingBookCost > lot.totalAcquisitionCost
                    ) {
                        recordIssue(
                            "GOLD_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الذهب",
                                affectedId = lot.id,
                                descriptionAr = "أوزان أو تكلفة دفترية غير صالحة في مقتنى الذهب (${lot.label}).",
                                suggestedActionAr = "راجع حركات البيع المرتبطة بهذا المقتنى."
                            )
                        )
                    }
                    if (lot.remainingGrossWeightGrams.compareTo(BigDecimal.ZERO) == 0 &&
                        (lot.remainingBookCost.compareTo(BigDecimal.ZERO) != 0 || lot.remainingNonGoldWeightGrams.compareTo(BigDecimal.ZERO) != 0)
                    ) {
                        recordIssue(
                            "GOLD_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الذهب",
                                affectedId = lot.id,
                                descriptionAr = "مقتنى الذهب (${lot.label}) مباع بالكامل وزناً ولكن ما زال يحتفظ بتكلفة متبقية (${lot.remainingBookCost}) أو وزن غير ذهبي (${lot.remainingNonGoldWeightGrams}).",
                                suggestedActionAr = "راجع عملية البيع الأخيرة لهذه الدفعة."
                            )
                        )
                    }
                    val lotDisps = activeDisposalsByLot[lot.id].orEmpty()
                    val sumSoldCost = lotDisps.fold(BigDecimal.ZERO) { a, d -> a.add(d.allocatedCostBasis) }
                    val expectedRemaining = lot.totalAcquisitionCost.subtract(sumSoldCost).setScale(scale, RoundingMode.HALF_UP)
                    val actualRemaining = lot.remainingBookCost.setScale(scale, RoundingMode.HALF_UP)
                    if (expectedRemaining.compareTo(actualRemaining) != 0) {
                        recordIssue(
                            "GOLD_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الذهب",
                                affectedId = lot.id,
                                descriptionAr = "عدم تطابق تكلفة دفعة الذهب (${lot.label}): المتوقع=$expectedRemaining مقابل المسجل=$actualRemaining.",
                                suggestedActionAr = "راجع مبيعات الذهب المرتبطة بهذه الدفعة."
                            )
                        )
                    }
                }

                // Realized gold P/L reconciliation against ledger GOLD_REALIZED_GAIN & GOLD_REALIZED_LOSS
                // Exclude fiscal-year closing entries (isClosingEntry = true) because GOLD_REALIZED_GAIN/LOSS
                // are temporary income-statement accounts zeroed into RETAINED_EARNINGS at year end,
                // whereas gold_disposals stores cumulative historical realized P/L across all years.
                val entryById = journalEntries.associateBy { it.id }
                val nonClosingPostedLines = allRawLines.filter { line ->
                    val entry = entryById[line.journalEntryId]
                    val tx = entry?.let { txById[it.transactionId] }
                    entry != null && !entry.isClosingEntry && tx != null && tx.status != TransactionStatus.DRAFT
                }.map { it.toDraft() }
                val disposalPlByCurrency = activeDisposals
                    .groupBy { it.currencyCode.trim().uppercase() }
                    .mapValues { (cur, list) ->
                        val scale = IsoCurrencies.resolveScale(cur, currencyScales)
                        list.fold(BigDecimal.ZERO) { a, d -> a.add(d.realizedProfitLoss) }.setScale(scale, RoundingMode.HALF_UP)
                    }
                val goldPlLedgerCurrencies = nonClosingPostedLines
                    .filter {
                        it.ownerId == PERSONAL_OWNER_ID &&
                            (it.accountRole == AccountRole.GOLD_REALIZED_GAIN || it.accountRole == AccountRole.GOLD_REALIZED_LOSS)
                    }
                    .map { it.currencyCode.trim().uppercase() }
                    .toSet()
                for (cur in (disposalPlByCurrency.keys + goldPlLedgerCurrencies)) {
                    val scale = IsoCurrencies.resolveScale(cur, currencyScales)
                    val dispPl = (disposalPlByCurrency[cur] ?: BigDecimal.ZERO).setScale(scale, RoundingMode.HALF_UP)
                    val ledgerGain = LedgerBalanceCalculator.computeAccountBalance(AccountRole.GOLD_REALIZED_GAIN, PERSONAL_OWNER_ID, cur, nonClosingPostedLines)
                    val ledgerLoss = LedgerBalanceCalculator.computeAccountBalance(AccountRole.GOLD_REALIZED_LOSS, PERSONAL_OWNER_ID, cur, nonClosingPostedLines)
                    val netLedgerPl = ledgerGain.subtract(ledgerLoss).setScale(scale, RoundingMode.HALF_UP)
                    if (dispPl.compareTo(netLedgerPl) != 0) {
                        recordIssue(
                            "GOLD_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الذهب",
                                affectedId = "GOLD_PL_$cur",
                                descriptionAr = "عدم تطابق أرباح/خسائر بيع الذهب المحققة ($cur): سجل المبيعات=$dispPl مقابل الدفتر=$netLedgerPl.",
                                suggestedActionAr = "راجع قيود بيع الذهب وعملاتها."
                            )
                        )
                    }
                }
                for (disp in activeDisposals) {
                    if (!txById.containsKey(disp.transactionId)) {
                        recordIssue(
                            "GOLD_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "سجلات يتيمة",
                                affectedId = disp.id,
                                descriptionAr = "سجل بيع ذهب يتيم لا يرتبط بحركة مالية.",
                                suggestedActionAr = "تحقق من سلامة جدول مبيعات الذهب."
                            )
                        )
                    }
                    if (disp.hasAmbiguousLegacyWeight) {
                        recordIssue(
                            "GOLD_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الذهب",
                                affectedId = disp.id,
                                descriptionAr = "سجل بيع الذهب (${disp.id}) يحمل وزن غير ذهبي تاريخي غامض.",
                                suggestedActionAr = "راجع سجل تعارضات الترحيل."
                            )
                        )
                    }
                }

                // CHECK 5: Complete Debts & DebtPayments reconciliation (LOAN_RECEIVABLE & DEBT_PAYABLE) (FIX 44)
                executedChecks++
                val debtById = debts.associateBy { it.id }
                val activeDebts = debts.filter { !it.isReversed && (it.transactionId == null || it.transactionId !in reversedTxIds) }
                val activePayments = debtPayments.filter { !it.isReversed && it.transactionId !in reversedTxIds }
                val activePaymentsByDebt = activePayments.groupBy { it.debtId }

                for (pay in activePayments) {
                    if (!txById.containsKey(pay.transactionId)) {
                        recordIssue(
                            "DEBT_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الديون",
                                affectedId = pay.id,
                                descriptionAr = "دفعة دين (${pay.id}) تشير إلى حركة مالية غير موجودة (${pay.transactionId}).",
                                suggestedActionAr = "راجع جدول دفعات الديون."
                            )
                        )
                    }
                    val parentDebt = debtById[pay.debtId]
                    if (parentDebt == null || parentDebt.isReversed || (parentDebt.transactionId != null && parentDebt.transactionId in reversedTxIds)) {
                        recordIssue(
                            "DEBT_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الديون",
                                affectedId = pay.id,
                                descriptionAr = "دفعة دين نشطة (${pay.id}) مرتبطة بدين غير موجود أو معكوس (${pay.debtId}).",
                                suggestedActionAr = "اعكس الدفعة المرتبطة بالدين المعكوس."
                            )
                        )
                    }
                }

                for (debt in activeDebts) {
                    if (debt.transactionId != null && !txById.containsKey(debt.transactionId)) {
                        recordIssue(
                            "DEBT_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الديون",
                                affectedId = debt.id,
                                descriptionAr = "سجل الدين (${debt.counterpartyName}) يشير إلى حركة مالية غير موجودة (${debt.transactionId}).",
                                suggestedActionAr = "راجع سجلات الديون."
                            )
                        )
                    }
                    if (debt.transactionId == null) {
                        recordIssue(
                            "DEBT_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.WARNING,
                                category = "مطابقة الديون",
                                affectedId = debt.id,
                                descriptionAr = "سجل الدين (${debt.counterpartyName}) غير مرتبط بقيد مالي في الأستاذ العام.",
                                suggestedActionAr = "راجع ما إذا كان هذا الدين سجلًا مرجعيًا فقط أم يتطلب قيدًا محاسبيًا."
                            )
                        )
                    }
                    val sumPayments = activePaymentsByDebt[debt.id].orEmpty()
                        .fold(BigDecimal.ZERO) { a, p -> a.add(p.principalPaid) }
                    if (debt.paidAmount.compareTo(sumPayments) != 0) {
                        recordIssue(
                            "DEBT_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الديون",
                                affectedId = debt.id,
                                descriptionAr = "المسدد في سجل الدين (${debt.counterpartyName}: ${debt.paidAmount}) لا يطابق مجموع الدفعات ($sumPayments).",
                                suggestedActionAr = "راجع دفعات هذا الدين أو قم بعكس الدفعة المكررة."
                            )
                        )
                    }
                    if (debt.paidAmount > debt.originalAmount || debt.originalAmount.subtract(debt.paidAmount) < BigDecimal.ZERO) {
                        recordIssue(
                            "DEBT_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الديون",
                                affectedId = debt.id,
                                descriptionAr = "إجمالي السداد (${debt.paidAmount}) يتجاوز أصل الدين (${debt.originalAmount}) لـ ${debt.counterpartyName}.",
                                suggestedActionAr = "قم بعكس الدفعة الزائدة فوراً."
                            )
                        )
                    }
                }

                // Reconcile LOAN_RECEIVABLE
                val lentLinkedByCur = activeDebts
                    .filter { (it.direction == DebtDirection.LENT || it.direction == DebtDirection.COMPANY_RECEIVABLE) && it.transactionId != null }
                    .groupBy { it.currencyCode.trim().uppercase() }
                    .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, d -> a.add(d.remainingAmount) } }
                val loanLedgerCurrencies = postedLines
                    .filter { it.accountRole == AccountRole.LOAN_RECEIVABLE && it.ownerId == PERSONAL_OWNER_ID }
                    .map { it.currencyCode.trim().uppercase() }.toSet()
                for (cur in (lentLinkedByCur.keys + loanLedgerCurrencies)) {
                    val debtRem = lentLinkedByCur[cur] ?: BigDecimal.ZERO
                    val ledgerRem = LedgerBalanceCalculator.computeAccountBalance(AccountRole.LOAN_RECEIVABLE, PERSONAL_OWNER_ID, cur, postedLines)
                    if (debtRem.compareTo(ledgerRem) != 0) {
                        recordIssue(
                            "DEBT_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الديون",
                                affectedId = "LOAN_REC_$cur",
                                descriptionAr = "تباين بين دفتر القروض الممنوحة ($cur: $ledgerRem) ومتبقي سجلات الديون المرتبطة بالدفتر ($debtRem).",
                                suggestedActionAr = "راجع حركات الإقراض والتحصيل المعكوسة أو الناقصة."
                            )
                        )
                    }
                }

                // Reconcile DEBT_PAYABLE (FIX 44)
                val borrowedLinkedByCur = activeDebts
                    .filter { (it.direction == DebtDirection.BORROWED || it.direction == DebtDirection.COMPANY_PAYABLE) && it.transactionId != null }
                    .groupBy { it.currencyCode.trim().uppercase() }
                    .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, d -> a.add(d.remainingAmount) } }
                val payableLedgerCurrencies = postedLines
                    .filter { it.accountRole == AccountRole.DEBT_PAYABLE && it.ownerId == PERSONAL_OWNER_ID }
                    .map { it.currencyCode.trim().uppercase() }.toSet()
                for (cur in (borrowedLinkedByCur.keys + payableLedgerCurrencies)) {
                    val debtRem = borrowedLinkedByCur[cur] ?: BigDecimal.ZERO
                    val ledgerRem = LedgerBalanceCalculator.computeAccountBalance(AccountRole.DEBT_PAYABLE, PERSONAL_OWNER_ID, cur, postedLines)
                    if (debtRem.compareTo(ledgerRem) != 0) {
                        recordIssue(
                            "DEBT_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مطابقة الديون",
                                affectedId = "DEBT_PAY_$cur",
                                descriptionAr = "تباين بين دفتر الديون المستحقة عليك ($cur: $ledgerRem) ومتبقي سجلات الاقتراض المرتبطة بالدفتر ($debtRem).",
                                suggestedActionAr = "راجع حركات الاقتراض والسداد المعكوسة أو الناقصة."
                            )
                        )
                    }
                }

                // CHECK 6: Expense splits sum == CompanyExpense.totalAmount & no over-approval/over-reimbursement
                executedChecks++
                val splitsByExpense = expenseSplits.groupBy { it.companyExpenseId }
                for (exp in activeExpenses) {
                    val splits = splitsByExpense[exp.id].orEmpty()
                    val sumSplits = splits.fold(BigDecimal.ZERO) { a, s -> a.add(s.amount) }
                    if (sumSplits.compareTo(exp.totalAmount) != 0) {
                        recordIssue(
                            "EXPENSE_SPLITS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تخصيص المصاريف",
                                affectedId = exp.id,
                                descriptionAr = "مجموع مصادر تمويل المصروف (${exp.description}: $sumSplits) لا يساوي إجمالي المصروف (${exp.totalAmount}).",
                                suggestedActionAr = "قم بعكس المصروف وإعادة تسجيله بمصادر تمويل مطابقة."
                            )
                        )
                    }
                    for (sp in splits) {
                        if (sp.approvedAmount.add(sp.rejectedAmount) > sp.amount) {
                            recordIssue(
                                "EXPENSE_SPLITS",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "اعتماد مزدوج",
                                    affectedId = sp.id,
                                    descriptionAr = "المعتمد (${sp.approvedAmount}) + المرفوض (${sp.rejectedAmount}) يتجاوز مبلغ التخصيص (${sp.amount}).",
                                    suggestedActionAr = "قم بعكس التسوية المكررة."
                                )
                            )
                        }
                        if (sp.reimbursedAmount.add(sp.rejectedAmount) > sp.amount) {
                            recordIssue(
                                "EXPENSE_SPLITS",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "استرداد زائد",
                                    affectedId = sp.id,
                                    descriptionAr = "المبلغ المسترد (${sp.reimbursedAmount}) يتجاوز مبلغ التخصيص الشخصي (${sp.amount}).",
                                    suggestedActionAr = "قم بعكس قيد الاسترداد الزائد."
                                )
                            )
                        }
                    }
                }

                // CHECK 7: Negative cash at (Wallet, Owner, Currency, FundingSourceType) granularity & ALL wallet_allowed_owners restrictions (FIX 42)
                executedChecks++
                data class WalletSourceKey(
                    val walletId: String,
                    val ownerId: String,
                    val currencyCode: String,
                    val sourceType: FundingSourceType?
                )
                val cashByWalletOwnerCurSource = linkedMapOf<WalletSourceKey, BigDecimal>()
                for (line in postedLines) {
                    if (line.accountRole == AccountRole.CASH && line.walletId != null) {
                        val k = WalletSourceKey(line.walletId, line.ownerId, line.currencyCode.trim().uppercase(), line.fundingSourceType)
                        cashByWalletOwnerCurSource[k] = (cashByWalletOwnerCurSource[k] ?: BigDecimal.ZERO)
                            .add(line.debit).subtract(line.credit)
                    }
                }
                for ((key, balance) in cashByWalletOwnerCurSource) {
                    if (balance < BigDecimal.ZERO) {
                        recordIssue(
                            "CASH_AND_WALLETS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "رصيد نقدي سالب",
                                affectedId = "${key.walletId}_${key.ownerId}_${key.currencyCode}_${key.sourceType?.name ?: "NONE"}",
                                descriptionAr = "رصيد نقدي سالب ($balance ${key.currencyCode}) لمصدر (${key.sourceType?.labelAr ?: "غير محدد"}) للمالك ${key.ownerId} في المحفظة ${wallets[key.walletId]?.name ?: key.walletId}.",
                                suggestedActionAr = "راجع الحركات الأخيرة أو القيود العكسية على هذه المحفظة."
                            )
                        )
                    }
                }

                val walletBalancesByOwner = LedgerBalanceCalculator.computeWalletBalancesByOwner(postedLines)
                for ((key, balance) in walletBalancesByOwner) {
                    if (balance < BigDecimal.ZERO) {
                        recordIssue(
                            "CASH_AND_WALLETS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "رصيد نقدي سالب",
                                affectedId = "${key.walletId}_${key.ownerId}_${key.currencyCode}",
                                descriptionAr = "رصيد نقدي إجمالي سالب ($balance ${key.currencyCode}) للمالك ${key.ownerId} في المحفظة ${wallets[key.walletId]?.name ?: key.walletId}.",
                                suggestedActionAr = "راجع الحركات الأخيرة أو القيود العكسية على هذه المحفظة."
                            )
                        )
                    }
                    val wallet = wallets[key.walletId]
                    if (wallet != null && balance.compareTo(BigDecimal.ZERO) != 0) {
                        val allowed = allowedOwnersByWallet[wallet.id].orEmpty()
                        val descriptor = WalletDescriptor(
                            walletId = wallet.id,
                            accessMode = wallet.accessMode,
                            allowedOwnerIds = allowed,
                            currencyCode = wallet.defaultCurrencyCode,
                            walletName = wallet.name
                        )
                        if (!descriptor.permitsOwner(key.ownerId)) {
                            recordIssue(
                                "CASH_AND_WALLETS",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "صلاحيات المحافظ",
                                    affectedId = wallet.id,
                                    descriptionAr = "توجد أموال ($balance ${key.currencyCode}) لمالك غير مصرح له (${key.ownerId}) داخل المحفظة «${wallet.name}».",
                                    suggestedActionAr = "أضف المالك لقائمة المصرح لهم أو حوّل الرصيد لمحفظة أخرى."
                                )
                            )
                        }
                    }
                }

                // CHECK 8: Advance & Collection bounds
                executedChecks++
                for (adv in activeAdvances) {
                    if (adv.remainingCash < BigDecimal.ZERO || adv.approvedAmount > adv.spentAmount || adv.expectedAccountingBalance < BigDecimal.ZERO) {
                        recordIssue(
                            "CUSTODY_BOUNDS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "سلف الشركات",
                                affectedId = adv.id,
                                descriptionAr = "تجاوز في السلفة (${adv.internalNumber}): المتبقي نقداً=${adv.remainingCash}، المصروف=${adv.spentAmount}، المعتمد=${adv.approvedAmount}.",
                                suggestedActionAr = "راجع الحركات والتسويات المرتبطة بهذه السلفة."
                            )
                        )
                    }
                }
                for (col in activeCollections) {
                    if (col.remainingCash < BigDecimal.ZERO || col.approvedExpenseAmount > col.spentFromCollectionAmount) {
                        recordIssue(
                            "CUSTODY_BOUNDS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "مقبوضات الزبائن",
                                affectedId = col.id,
                                descriptionAr = "تجاوز في مقبوض الزبون (${col.customerNameSnapshot}): المتبقي نقداً=${col.remainingCash}.",
                                suggestedActionAr = "راجع التسليمات أو المصاريف أو الردود المرتبطة بهذه العملية."
                            )
                        )
                    }
                }

                // CHECK 9: Transactions & Fiscal Year date bounds
                executedChecks++
                for (tx in transactions) {
                    if (tx.status == TransactionStatus.DRAFT) continue
                    val fy = fiscalYears[tx.fiscalYearId]
                    if (fy == null) {
                        recordIssue(
                            "FISCAL_YEARS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "السنوات المالية",
                                affectedId = tx.id,
                                descriptionAr = "الحركة (${tx.documentNumber}) مرتبطة بسنة مالية غير موجودة (${tx.fiscalYearId}).",
                                suggestedActionAr = "راجع إعدادات السنوات المالية."
                            )
                        )
                    } else if (!com.example.hesabati.data.LedgerPostingService.containsTimestamp(fy, tx.transactionDateEpochMs)) {
                        if (tx.transactionType != TransactionType.REVERSAL && tx.transactionType != TransactionType.YEAR_CLOSING) {
                            recordIssue(
                                "FISCAL_YEARS",
                                IntegrityIssue(
                                    severity = IntegritySeverity.WARNING,
                                    category = "السنوات المالية",
                                    affectedId = tx.id,
                                    descriptionAr = "تاريخ الحركة (${tx.documentNumber}) خارج نطاق سنتها المالية (${fy.label}).",
                                    suggestedActionAr = "تحقق من تاريخ القيد وسنته المالية قبل الإغلاق السنوي."
                                )
                            )
                        }
                    }
                }

                // CHECK 10: Personal Savings Coverage
                executedChecks++
                val savingsByCurrency = savingGoals
                    .filter { it.allocatedAmount > BigDecimal.ZERO }
                    .groupBy { it.currencyCode.trim().uppercase() }
                    .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, g -> a.add(g.allocatedAmount) } }
                for ((cur, allocated) in savingsByCurrency) {
                    val personalCash = LedgerBalanceCalculator.computeSourceCashBalance(
                        PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, cur, postedLines
                    )
                    if (allocated > personalCash) {
                        recordIssue(
                            "SAVINGS_COVERAGE",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "حماية المدخرات",
                                affectedId = "SAVINGS_$cur",
                                descriptionAr = "إجمالي المدخرات المخصصة بعملة $cur ($allocated) يتجاوز النقد الشخصي المتوفر ($personalCash).",
                                suggestedActionAr = "حرّر جزءاً من مخصصات الادخار أو غذّ الرصيد الشخصي."
                            )
                        )
                    }
                }

                // CHECK 11: Full Custody Mirror & Wallet Allocation Reconciliation (FIX 45)
                executedChecks++
                for (alloc in custodyWalletAllocs) {
                    if (alloc.remainingAmount < BigDecimal.ZERO) {
                        recordIssue(
                            "CUSTODY_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تطابق العهد بالمحافظ",
                                affectedId = alloc.id,
                                descriptionAr = "تخصيص عهدة سالب (${alloc.remainingAmount} ${alloc.currencyCode}) للسجل (${alloc.sourceRecordId}) في المحفظة (${alloc.walletId}).",
                                suggestedActionAr = "راجع الحركات العكسية أو التحويلات المرتبطة بهذه المحفظة."
                            )
                        )
                    }
                }
                val allocsBySource = custodyWalletAllocs.groupBy { it.sourceType to it.sourceRecordId }
                for (adv in activeAdvances) {
                    val sumAlloc = allocsBySource[FundingSourceType.COMPANY_ADVANCE to adv.id].orEmpty()
                        .fold(BigDecimal.ZERO) { a, r -> a.add(r.remainingAmount) }
                    if (sumAlloc.compareTo(adv.remainingCash) != 0) {
                        recordIssue(
                            "CUSTODY_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تطابق العهد بالمحافظ",
                                affectedId = adv.id,
                                descriptionAr = "تباين توزيع السلفة (${adv.internalNumber}) على المحافظ: مجموع المحافظ=$sumAlloc مقابل المتبقي بالسلفة=${adv.remainingCash}.",
                                suggestedActionAr = "راجع التحويلات والمصاريف المرتبطة بهذه السلفة."
                            )
                        )
                    }
                }
                for (col in activeCollections) {
                    val sumAlloc = allocsBySource[FundingSourceType.CUSTOMER_COLLECTION to col.id].orEmpty()
                        .fold(BigDecimal.ZERO) { a, r -> a.add(r.remainingAmount) }
                    if (sumAlloc.compareTo(col.remainingCash) != 0) {
                        recordIssue(
                            "CUSTODY_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تطابق العهد بالمحافظ",
                                affectedId = col.id,
                                descriptionAr = "تباين توزيع مقبوض الزبون (${col.customerNameSnapshot}) على المحافظ: مجموع المحافظ=$sumAlloc مقابل المتبقي=${col.remainingCash}.",
                                suggestedActionAr = "راجع التحويلات والتسليمات المرتبطة بهذا القبض."
                            )
                        )
                    }
                }

                for (comp in companies) {
                    for (srcType in listOf(FundingSourceType.COMPANY_ADVANCE, FundingSourceType.CUSTOMER_COLLECTION)) {
                        val ledgerEntries = cashByWalletOwnerCurSource.entries.filter {
                            it.key.ownerId == comp.ownerId && it.key.sourceType == srcType
                        }
                        val allocEntries = custodyWalletAllocs.filter {
                            it.companyId == comp.id && it.sourceType == srcType
                        }.groupBy { it.walletId to it.currencyCode.trim().uppercase() }
                            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, r -> a.add(r.remainingAmount) } }

                        val allWalletCurKeys = (ledgerEntries.map { it.key.walletId to it.key.currencyCode } + allocEntries.keys).distinct()
                        for ((wId, cur) in allWalletCurKeys) {
                            val ledgerBal = cashByWalletOwnerCurSource[WalletSourceKey(wId, comp.ownerId, cur, srcType)] ?: BigDecimal.ZERO
                            val allocBal = allocEntries[wId to cur] ?: BigDecimal.ZERO
                            if (ledgerBal.compareTo(allocBal) != 0) {
                                recordIssue(
                                    "CUSTODY_RECONCILIATION",
                                    IntegrityIssue(
                                        severity = IntegritySeverity.CRITICAL,
                                        category = "تطابق العهد بالمحافظ",
                                        affectedId = "${comp.id}_${wId}_${srcType.name}_$cur",
                                        descriptionAr = "عدم تطابق رصيد ${srcType.labelAr} لشركة ${comp.name} في محفظة (${wallets[wId]?.name ?: wId}) بعملة $cur: الدفتر=$ledgerBal مقابل تخصيصات المحفظة=$allocBal.",
                                        suggestedActionAr = "راجع حركات الصرف والتحويل والرواتب والتسويات لهذه الشركة."
                                    )
                                )
                            }
                        }
                    }
                }

                // CHECK 12: Intercompany Financing & Settlements Consistency (FIX 45)
                executedChecks++
                val activeFinancings = intercompanyFinancings.filter { !it.isReversed && it.transactionId !in reversedTxIds }
                val activeIcSettlesByFin = intercompanySettlements
                    .filter { !it.isReversed && it.settlementTransactionId !in reversedTxIds }
                    .groupBy { it.financingId }

                for (fin in activeFinancings) {
                    val sumSettled = activeIcSettlesByFin[fin.id].orEmpty()
                        .fold(BigDecimal.ZERO) { a, s -> a.add(s.amount) }
                    if (fin.settledAmount.compareTo(sumSettled) != 0 || fin.settledAmount > fin.amount || fin.approvedAmount > fin.amount) {
                        recordIssue(
                            "INTERCOMPANY_RECONCILIATION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تمويل بين الشركات",
                                affectedId = fin.id,
                                descriptionAr = "تباين في سجل التمويل بين الشركات (${fin.id}): المسوى=${fin.settledAmount} مقابل مجموع التسويات=$sumSettled (الأصل=${fin.amount}).",
                                suggestedActionAr = "راجع تسويات التمويل بين الشركات."
                            )
                        )
                    }
                }
                // Reconcile ledger INTERCOMPANY_RECEIVABLE & INTERCOMPANY_PAYABLE per company & currency
                for (comp in companies) {
                    val icCurrencies = (
                        activeFinancings.filter { it.lenderCompanyId == comp.id || it.borrowerCompanyId == comp.id }.map { it.currencyCode.trim().uppercase() } +
                            postedLines.filter {
                                it.ownerId == comp.ownerId &&
                                    (it.accountRole == AccountRole.INTERCOMPANY_RECEIVABLE || it.accountRole == AccountRole.INTERCOMPANY_PAYABLE)
                            }.map { it.currencyCode.trim().uppercase() }
                        ).toSet()
                    for (cur in icCurrencies) {
                        val expectedRec = activeFinancings
                            .filter { it.lenderCompanyId == comp.id && it.currencyCode.equals(cur, true) }
                            .fold(BigDecimal.ZERO) { a, f -> a.add(f.remainingToSettle) }
                        val ledgerRec = LedgerBalanceCalculator.computeAccountBalance(
                            AccountRole.INTERCOMPANY_RECEIVABLE, comp.ownerId, cur, postedLines
                        )
                        if (expectedRec.compareTo(ledgerRec) != 0) {
                            recordIssue(
                                "INTERCOMPANY_RECONCILIATION",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "تمويل بين الشركات",
                                    affectedId = "IC_REC_${comp.id}_$cur",
                                    descriptionAr = "عدم تطابق مستحقات التمويل بين الشركات لشركة ${comp.name} ($cur): السجل=$expectedRec مقابل الدفتر=$ledgerRec.",
                                    suggestedActionAr = "راجع تسويات التمويل بين الشركات."
                                )
                            )
                        }
                        val expectedPay = activeFinancings
                            .filter { it.borrowerCompanyId == comp.id && it.currencyCode.equals(cur, true) }
                            .fold(BigDecimal.ZERO) { a, f -> a.add(f.remainingToSettle) }
                        val ledgerPay = LedgerBalanceCalculator.computeAccountBalance(
                            AccountRole.INTERCOMPANY_PAYABLE, comp.ownerId, cur, postedLines
                        )
                        if (expectedPay.compareTo(ledgerPay) != 0) {
                            recordIssue(
                                "INTERCOMPANY_RECONCILIATION",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "تمويل بين الشركات",
                                    affectedId = "IC_PAY_${comp.id}_$cur",
                                    descriptionAr = "عدم تطابق التزامات التمويل بين الشركات على شركة ${comp.name} ($cur): السجل=$expectedPay مقابل الدفتر=$ledgerPay.",
                                    suggestedActionAr = "راجع تسويات التمويل بين الشركات."
                                )
                            )
                        }
                    }
                }

                // CHECK 13: Unresolved Integrity Conflicts & Legacy _MIGDUP_ artifacts (FIX 06 & FIX 45)
                executedChecks++
                for (conflict in unresolvedConflicts) {
                    recordIssue(
                        "CONFLICT_REGISTRY",
                        IntegrityIssue(
                            severity = IntegritySeverity.CRITICAL,
                            category = "تعارضات ترحيل وسلامة",
                            affectedId = conflict.recordId,
                            descriptionAr = conflict.descriptionAr,
                            suggestedActionAr = "تتطلب هذه المشكلة مراجعة وتسوية صريحة قبل إغلاق السنة المالية."
                        )
                    )
                }
                for (lot in goldLots.filter { it.transactionId.contains("_MIGDUP_") }) {
                    recordIssue(
                        "CONFLICT_REGISTRY",
                        IntegrityIssue(
                            severity = IntegritySeverity.CRITICAL,
                            category = "تعارضات ترحيل وسلامة",
                            affectedId = lot.id,
                            descriptionAr = "دفعة الذهب (${lot.label}) تحمل معرف ترحيل سابق محوّر (${lot.transactionId}).",
                            suggestedActionAr = "راجع السجل المكرر وعالجه قبل الإغلاق."
                        )
                    )
                }
                for (pay in debtPayments.filter { it.transactionId.contains("_MIGDUP_") }) {
                    recordIssue(
                        "CONFLICT_REGISTRY",
                        IntegrityIssue(
                            severity = IntegritySeverity.CRITICAL,
                            category = "تعارضات ترحيل وسلامة",
                            affectedId = pay.id,
                            descriptionAr = "دفعة الدين (${pay.id}) تحمل معرف ترحيل سابق محوّر (${pay.transactionId}).",
                            suggestedActionAr = "راجع السجل المكرر وعالجه قبل الإغلاق."
                        )
                    )
                }

                // CHECK 14 (FIX 57): Centralized Allocation, Ownership, Wallet Currency, Precision, Functional Sign & Settlements Checks
                executedChecks++
                for (alloc in txAllocations) {
                    TransactionAllocationFactory.validateAllocation(alloc)?.let { err ->
                        recordIssue(
                            "ALLOCATION_VALIDITY",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تخصيصات العمليات",
                                affectedId = alloc.id,
                                descriptionAr = err,
                                suggestedActionAr = "أصلح التخصيص أو راجع التعارضات."
                            )
                        )
                    }
                    if (!txById.containsKey(alloc.transactionId)) {
                        recordIssue(
                            "ALLOCATION_VALIDITY",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تخصيصات يتيمة",
                                affectedId = alloc.id,
                                descriptionAr = "سجل التخصيص (${alloc.allocationKind}/${alloc.id}) يشير إلى حركة غير موجودة (${alloc.transactionId}).",
                                suggestedActionAr = "تحقق من سلامة قاعدة البيانات أو استعد نسخة سليمة."
                            )
                        )
                    }
                    if (alloc.advanceId != null && !advanceById.containsKey(alloc.advanceId)) {
                        recordIssue(
                            "ALLOCATION_VALIDITY",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تخصيصات يتيمة",
                                affectedId = alloc.id,
                                descriptionAr = "تخصيص العملية (${alloc.allocationKind}/${alloc.id}) يشير إلى سلفة غير موجودة (${alloc.advanceId}).",
                                suggestedActionAr = "راجع السجل قبل أي عكس."
                            )
                        )
                    }
                    if (alloc.collectionId != null && !collectionById.containsKey(alloc.collectionId)) {
                        recordIssue(
                            "ALLOCATION_VALIDITY",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تخصيصات يتيمة",
                                affectedId = alloc.id,
                                descriptionAr = "تخصيص العملية (${alloc.allocationKind}/${alloc.id}) يشير إلى قبض غير موجود (${alloc.collectionId}).",
                                suggestedActionAr = "راجع السجل قبل أي عكس."
                            )
                        )
                    }
                }

                for (tx in transactions) {
                    if (tx.status == TransactionStatus.DRAFT) continue
                    // CompanyId <-> OwnerId strict match
                    if (tx.ownerId == PERSONAL_OWNER_ID && !tx.companyId.isNullOrBlank()) {
                        recordIssue(
                            "OWNERSHIP_CONSISTENCY",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "تطابق الملكية",
                                affectedId = tx.id,
                                descriptionAr = "حركة شخصية (${tx.documentNumber}) تحمل معرف شركة (${tx.companyId}).",
                                suggestedActionAr = "اعكس الحركة أو عالج التعارض."
                            )
                        )
                    } else if (!tx.companyId.isNullOrBlank()) {
                        val comp = companyById[tx.companyId]
                        if (comp == null) {
                            recordIssue(
                                "OWNERSHIP_CONSISTENCY",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "تطابق الملكية",
                                    affectedId = tx.id,
                                    descriptionAr = "الحركة (${tx.documentNumber}) مرتبطة بشركة غير موجودة (${tx.companyId}).",
                                    suggestedActionAr = "تحقق من سجل الشركات."
                                )
                            )
                        } else if (tx.ownerId != comp.ownerId && tx.ownerId != PERSONAL_OWNER_ID && tx.transactionType != TransactionType.REVERSAL && tx.transactionType != TransactionType.INTERCOMPANY_SETTLEMENT) {
                            // Cross-company owner mismatch (except personal/reversal/intercompany multi-owner postings)
                            if (companyByOwnerId[tx.ownerId]?.id != tx.companyId) {
                                recordIssue(
                                    "OWNERSHIP_CONSISTENCY",
                                    IntegrityIssue(
                                        severity = IntegritySeverity.CRITICAL,
                                        category = "تطابق الملكية",
                                        affectedId = tx.id,
                                        descriptionAr = "تضارب بين companyId (${tx.companyId}) وownerId (${tx.ownerId}) في الحركة (${tx.documentNumber}).",
                                        suggestedActionAr = "راجع ترحيل الحركة."
                                    )
                                )
                            }
                        }
                    }

                    // Precision validation vs registered CurrencyEntity
                    val curScale = currencyScales[tx.currencyCode.trim().uppercase()]
                    if (curScale == null) {
                        recordIssue(
                            "CURRENCY_PRECISION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "دقة العملات",
                                affectedId = tx.id,
                                descriptionAr = "الحركة (${tx.documentNumber}) تستخدم عملة غير معرفة (${tx.currencyCode}).",
                                suggestedActionAr = "أضف تعريف العملة بالنظام."
                            )
                        )
                    } else if (tx.amount.stripTrailingZeros().scale().coerceAtLeast(0) > curScale) {
                        recordIssue(
                            "CURRENCY_PRECISION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "دقة العملات",
                                affectedId = tx.id,
                                descriptionAr = "مبلغ الحركة (${tx.documentNumber}: ${tx.amount} ${tx.currencyCode}) يتجاوز الدقة العشرية المسموحة ($curScale).",
                                suggestedActionAr = "راجع القيد وتأكد من توافقه مع دقة العملة."
                            )
                        )
                    }
                }

                // Check wallet currency constraints & negative/incompatible functional lines
                for (line in allRawLines) {
                    if (line.functionalDebit < BigDecimal.ZERO || line.functionalCredit < BigDecimal.ZERO ||
                        (line.functionalDebit > BigDecimal.ZERO && line.functionalCredit > BigDecimal.ZERO) ||
                        line.functionalCurrencyCode.isBlank()
                    ) {
                        recordIssue(
                            "FUNCTIONAL_LINE_VALIDITY",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "سطور القيد الوظيفية",
                                affectedId = line.id,
                                descriptionAr = "سطر قيد (${line.id}) يحتوي قيماً وظيفية سالبة أو متضاربة أو بلا عملة وظيفية.",
                                suggestedActionAr = "افحص القيد وأصلح التضارب قبل الإغلاق."
                            )
                        )
                    }
                    val lineScale = currencyScales[line.currencyCode.trim().uppercase()]
                    if (lineScale != null &&
                        (line.debit.stripTrailingZeros().scale().coerceAtLeast(0) > lineScale ||
                            line.credit.stripTrailingZeros().scale().coerceAtLeast(0) > lineScale)
                    ) {
                        recordIssue(
                            "CURRENCY_PRECISION",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "دقة العملات",
                                affectedId = line.id,
                                descriptionAr = "سطر قيد (${line.id}) يتجاوز الدقة المسموحة للعملة ${line.currencyCode} ($lineScale).",
                                suggestedActionAr = "راجع القيد المرتبط."
                            )
                        )
                    }
                    val wId = line.walletId
                    if (wId != null) {
                        val wallet = wallets[wId]
                        if (wallet == null) {
                            recordIssue(
                                "CASH_AND_WALLETS",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "صلاحيات المحافظ",
                                    affectedId = line.id,
                                    descriptionAr = "سطر قيد يشير إلى محفظة غير موجودة ($wId).",
                                    suggestedActionAr = "راجع المحافظ والقيود."
                                )
                            )
                        } else if (wallet.defaultCurrencyCode.isNotBlank() &&
                            !wallet.defaultCurrencyCode.equals(line.currencyCode, ignoreCase = true)
                        ) {
                            recordIssue(
                                "WALLET_CURRENCY_MATCH",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "تطابق عملة المحفظة",
                                    affectedId = line.id,
                                    descriptionAr = "سطر قيد بعملة (${line.currencyCode}) على محفظة «${wallet.name}» المخصّصة لعملة (${wallet.defaultCurrencyCode}).",
                                    suggestedActionAr = "راجع القيد وتأكد من توافق عملة المحفظة."
                                )
                            )
                        }
                    }
                }

                // CHECK 15 (FIX 57): Settlement details, Reimbursements, Reconciliations & OperationExecutions
                executedChecks++
                val itemsBySettlement = settlementItems.groupBy { it.settlementId }
                for (st in settlements.filter { !it.isReversed }) {
                    val items = itemsBySettlement[st.id].orEmpty()
                    if (st.settlementType.name != "EXPENSE_REJECTION") {
                        val sumItems = items.fold(BigDecimal.ZERO) { a, it -> a.add(it.settledAmount) }
                        if (items.isNotEmpty() && sumItems.compareTo(st.approvedAmount) != 0) {
                            recordIssue(
                                "SETTLEMENT_DETAILS",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "تطابق التسويات",
                                    affectedId = st.id,
                                    descriptionAr = "مجموع بنود التسوية ($sumItems) لا يساوي مبلغ التسوية (${st.approvedAmount}).",
                                    suggestedActionAr = "اعكس التسوية وأعد اعتمادها."
                                )
                            )
                        }
                    }
                }
                // Check personal reimbursed splits against active reimbursement settlement items
                val activeReimbSettlementIds = settlements
                    .filter { !it.isReversed && it.settlementType == com.example.hesabati.core.model.SettlementType.PERSONAL_REIMBURSEMENT }
                    .map { it.id }.toSet()
                val reimbSumBySplitId = settlementItems
                    .filter { it.settlementId in activeReimbSettlementIds && it.expenseSplitId != null }
                    .groupBy { it.expenseSplitId!! }
                    .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, it -> a.add(it.settledAmount) } }
                val activeExpIds = activeExpenses.map { it.id }.toSet()
                for (sp in expenseSplits) {
                    if (sp.companyExpenseId !in activeExpIds) continue
                    if (sp.reimbursedAmount > BigDecimal.ZERO) {
                        val recordedReimb = reimbSumBySplitId[sp.id] ?: BigDecimal.ZERO
                        if (recordedReimb.compareTo(sp.reimbursedAmount) != 0) {
                            recordIssue(
                                "REIMBURSEMENT_ALLOCATION",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "استرداد المصاريف",
                                    affectedId = sp.id,
                                    descriptionAr = "المبلغ المسترد في التخصيص (${sp.reimbursedAmount}) لا يطابق بنود تسويات الاسترداد ($recordedReimb).",
                                    suggestedActionAr = "راجع قيود استرداد المصاريف الشخصية."
                                )
                            )
                        }
                    }
                }

                // Check Reconciliations vs adjustment transactions
                for (rec in reconciliations.filter { !it.isReversed }) {
                    if (rec.adjustmentTransactionId != null) {
                        val adjTx = txById[rec.adjustmentTransactionId]
                        if (adjTx == null || adjTx.status == TransactionStatus.REVERSED) {
                            recordIssue(
                                "RECONCILIATION_MATCH",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "مطابقة الجرد",
                                    affectedId = rec.id,
                                    descriptionAr = "عملية الجرد (${rec.id}) تشير إلى قيد تسوية غير موجود أو معكوس.",
                                    suggestedActionAr = "راجع سجل الجرد النقدي."
                                )
                            )
                        } else if (adjTx.amount.compareTo(rec.variance.abs()) != 0) {
                            recordIssue(
                                "RECONCILIATION_MATCH",
                                IntegrityIssue(
                                    severity = IntegritySeverity.CRITICAL,
                                    category = "مطابقة الجرد",
                                    affectedId = rec.id,
                                    descriptionAr = "فرق الجرد (${rec.variance.abs()}) لا يطابق مبلغ قيد التسوية (${adjTx.amount}).",
                                    suggestedActionAr = "اعكس القيد وأعد الجرد."
                                )
                            )
                        }
                    }
                }

                // Check OperationExecutionEntity missing result references
                for (op in operationExecutions) {
                    if (op.resultEntityId.isNullOrBlank() && op.transactionId.isNullOrBlank()) {
                        recordIssue(
                            "OPERATION_EXECUTIONS",
                            IntegrityIssue(
                                severity = IntegritySeverity.CRITICAL,
                                category = "بصمات العمليات",
                                affectedId = op.operationKey,
                                descriptionAr = "بصمة العملية (${op.operationType}/${op.operationKey}) تفتقد معرف النتيجة والحركة المالية.",
                                suggestedActionAr = "راجع سجل العمليات المتكررة."
                            )
                        )
                    }
                }

                val criticalCount = issues.count { it.severity == IntegritySeverity.CRITICAL }
                val warningCount = issues.count { it.severity == IntegritySeverity.WARNING }
                val status = when {
                    criticalCount > 0 -> AuditStatus.CRITICAL_ERRORS
                    warningCount > 0 -> AuditStatus.HEALTHY_WITH_WARNINGS
                    else -> AuditStatus.HEALTHY
                }
                val passedChecks = (executedChecks - failedCheckKeys.size).coerceAtLeast(0)

                IntegrityReport(
                    checkedTransactionsCount = transactions.size,
                    checkedJournalEntriesCount = journalEntries.size,
                    checkedJournalLinesCount = allRawLines.size,
                    issues = issues,
                    executedChecks = executedChecks,
                    passedChecks = passedChecks,
                    status = status
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            issues += IntegrityIssue(
                severity = IntegritySeverity.CRITICAL,
                category = "فشل الفحص",
                affectedId = "AUDIT_ENGINE",
                descriptionAr = "تعذر إكمال فحص السلامة المحاسبية بالكامل: ${e.message ?: "خطأ غير متوقع"}",
                suggestedActionAr = "أعد المحاولة أو افحص سلامة قاعدة البيانات قبل إجراء أي إغلاق."
            )
            IntegrityReport(
                checkedTransactionsCount = 0,
                checkedJournalEntriesCount = 0,
                checkedJournalLinesCount = 0,
                issues = issues,
                executedChecks = executedChecks,
                passedChecks = (executedChecks - failedCheckKeys.size).coerceAtLeast(0),
                status = AuditStatus.INCOMPLETE_AUDIT
            )
        }
    }

    /**
     * FIX 12 (Stage 1): Validates the journal entry, ownership rules, currency scale,
     * and wallet currency rules immediately upon posting the journal entry.
     */
    internal suspend fun validateJournalBeforePosting(
        db: HesabatiDatabase,
        tx: com.example.hesabati.core.database.FinancialTransactionEntity
    ) {
        val adminDao = db.coreAdminDao()
        val ledgerDao = db.ledgerDao()
        val entry = ledgerDao.getJournalEntryByTransactionId(tx.id)
            ?: throw AccountingException("فشل فحص ما قبل التثبيت: الحركة (${tx.documentNumber}) بلا قيد محاسبي")
        val lines = ledgerDao.getLinesByEntryId(entry.id)
        JournalValidator.validate(
            JournalEntryDraft(
                id = entry.id,
                transactionId = tx.id,
                idempotencyKey = tx.idempotencyKey,
                transactionType = tx.transactionType,
                fiscalYearId = entry.fiscalYearId,
                entryDateEpochMs = entry.entryDateEpochMs,
                description = entry.description,
                lines = lines.map { it.toDraft() }
            )
        )
        if (tx.ownerId == PERSONAL_OWNER_ID &&
            !tx.companyId.isNullOrBlank() &&
            tx.transactionType !in setOf(
                TransactionType.SALARY,
                TransactionType.BONUS,
                TransactionType.REIMBURSEMENT,
                TransactionType.REVERSAL
            )
        ) {
            throw AccountingException("فشل فحص ما قبل التثبيت: لا يجوز ارتباط حركة شخصية بمعرف شركة")
        }
        val currencies = adminDao.getAllCurrencies().associateBy { it.code.trim().uppercase() }
        val txScale = currencies[tx.currencyCode.trim().uppercase()]?.decimalPlaces
            ?: throw AccountingException("العملة غير معرفة: ${tx.currencyCode}")
        if (tx.amount.stripTrailingZeros().scale().coerceAtLeast(0) > txScale) {
            throw AccountingException("دقة المبلغ (${tx.amount}) تتجاوز منازل العملة ${tx.currencyCode} ($txScale)")
        }
        val wallets = adminDao.getAllWallets().associateBy { it.id }
        for (line in lines) {
            if (line.functionalDebit < BigDecimal.ZERO || line.functionalCredit < BigDecimal.ZERO ||
                line.functionalCurrencyCode.isBlank()
            ) {
                throw AccountingException("فشل فحص ما قبل التثبيت: سطر قيد وظيفي غير صالح")
            }
            val wId = line.walletId ?: continue
            val wallet = wallets[wId]
                ?: throw AccountingException("فشل فحص ما قبل التثبيت: المحفظة غير موجودة ($wId)")
            if (wallet.defaultCurrencyCode.isNotBlank() &&
                !wallet.defaultCurrencyCode.equals(line.currencyCode, ignoreCase = true)
            ) {
                throw AccountingException("فشل فحص ما قبل التثبيت: عملة القيد (${line.currencyCode}) لا تطابق عملة المحفظة (${wallet.defaultCurrencyCode})")
            }
        }
    }

    /**
     * FIX 12 (Stage 2): Validates all operational records, custody allocations,
     * and affected balances AFTER all operational effects are written inside the Room transaction,
     * right before commit (without running a full DB audit).
     */
    internal suspend fun validateCompletedOperationBeforeCommit(
        db: HesabatiDatabase,
        tx: com.example.hesabati.core.database.FinancialTransactionEntity
    ) {
        val ledgerDao = db.ledgerDao()
        val profDao = db.professionalDao()

        // 1. Validate all TransactionAllocationEntity rows created for this transaction
        for (alloc in ledgerDao.getTransactionAllocations(tx.id)) {
            TransactionAllocationFactory.validateAllocation(alloc)?.let { err ->
                throw AccountingException("فشل التحقق بعد اكتمال العملية: $err")
            }
        }

        // 2. Verify operational mirror exists for operational transaction types
        when (tx.transactionType) {
            TransactionType.COMPANY_ADVANCE -> {
                profDao.getAdvanceByTransactionId(tx.id)
                    ?: throw AccountingException("فشل التحقق بعد اكتمال العملية: سجل السلفة مفقود للحركة (${tx.documentNumber})")
            }
            TransactionType.CUSTOMER_COLLECTION -> {
                profDao.getCollectionByTransactionId(tx.id)
                    ?: throw AccountingException("فشل التحقق بعد اكتمال العملية: سجل المقبوض مفقود للحركة (${tx.documentNumber})")
            }
            TransactionType.COMPANY_EXPENSE -> {
                profDao.getCompanyExpenseByTransactionId(tx.id)
                    ?: throw AccountingException("فشل التحقق بعد اكتمال العملية: سجل مصروف الشركة مفقود للحركة (${tx.documentNumber})")
            }
            else -> Unit
        }

        // 3. Verify affected custody wallet allocations are non-negative for affected company
        val compId = tx.companyId
        if (!compId.isNullOrBlank()) {
            val companyCustodyAllocs = profDao.getCustodyAllocationsForCompany(compId)
            for (cwa in companyCustodyAllocs) {
                if (cwa.remainingAmount < BigDecimal.ZERO) {
                    throw AccountingException("فشل التحقق بعد اكتمال العملية: رصيد تخصيص العهدة أصبح سالباً (${cwa.remainingAmount}) للشركة ($compId)")
                }
            }
        }
    }

    internal suspend fun validatePreCommitTransactionLocked(
        db: HesabatiDatabase,
        tx: com.example.hesabati.core.database.FinancialTransactionEntity
    ) {
        validateJournalBeforePosting(db, tx)
        validateCompletedOperationBeforeCommit(db, tx)
    }
}

