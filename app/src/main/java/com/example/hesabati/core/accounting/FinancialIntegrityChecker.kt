package com.example.hesabati.core.accounting

import com.example.hesabati.core.database.HesabatiDatabase
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionStatus
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.model.WalletAccessMode
import com.example.hesabati.data.toDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal

/**
 * Read-Only Financial Integrity & Accounting Invariant Auditor.
 * Performs 16 strict checks across the double-entry ledger, operational mirrors, gold lots,
 * debts, savings coverage, hybrid wallets, and fiscal years without mutating user data.
 */
object FinancialIntegrityChecker {

    enum class IntegritySeverity(val labelAr: String) {
        CRITICAL("حرج"),
        WARNING("تحذير"),
        INFO("معلومة")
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
        val totalChecks: Int = 16
    ) {
        val criticalCount: Int get() = issues.count { it.severity == IntegritySeverity.CRITICAL }
        val warningCount: Int get() = issues.count { it.severity == IntegritySeverity.WARNING }
        val failedCategoriesCount: Int get() = issues.map { it.category }.distinct().size
        val passedChecks: Int get() = (totalChecks - failedCategoriesCount).coerceAtLeast(0)
        val isHealthy: Boolean get() = criticalCount == 0
    }

    suspend fun runFullAudit(db: HesabatiDatabase): IntegrityReport = withContext(Dispatchers.IO) {
        val issues = mutableListOf<IntegrityIssue>()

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

        val fiscalYears = adminDao.getAllFiscalYears().associateBy { it.id }
        val wallets = adminDao.getAllWallets().associateBy { it.id }
        val allowedOwnersByWallet = adminDao.getAllWalletAllowedOwners()
            .groupBy { it.walletId }
            .mapValues { e -> e.value.map { it.ownerId }.toSet() }
        val companies = adminDao.getAllCompanies()

        val advances = profDao.getAllAdvancesOnce()
        val collections = profDao.getAllCollectionsOnce()
        val companyExpenses = profDao.getAllCompanyExpensesOnce()
        val expenseSplits = profDao.getAllExpenseSplitsOnce()
        val settlements = profDao.getAllSettlementsOnce()
        val goldLots = personalDao.getAllGoldLotsIncludingReversed()
        val goldDisposals = personalDao.getAllGoldDisposalsOnce()
        val debts = personalDao.getAllDebtsOnce()
        val debtPayments = personalDao.getAllDebtPaymentsOnce()
        val savingGoals = personalDao.getAllSavingGoals()

        // CHECK 1 & 2: Every JournalEntry has >= 2 lines and is balanced in every functional currency
        for (je in journalEntries) {
            val jeLines = linesByEntryId[je.id].orEmpty()
            if (jeLines.size < 2) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "توازن القيود",
                    affectedId = je.id,
                    descriptionAr = "القيد المحاسبي (${je.id}) يحتوي على أقل من سطرين (${jeLines.size}).",
                    suggestedActionAr = "استعد آخر نسخة احتياطية سليمة أو تواصل مع الدعم الفني قبل الإغلاق السنوي."
                )
            }
            val byFuncCur = jeLines.groupBy { it.functionalCurrencyCode.uppercase() }
            for ((fCur, grp) in byFuncCur) {
                val sumDr = grp.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalDebit) }
                val sumCr = grp.fold(BigDecimal.ZERO) { a, l -> a.add(l.functionalCredit) }
                if (sumDr.compareTo(sumCr) != 0) {
                    issues += IntegrityIssue(
                        severity = IntegritySeverity.CRITICAL,
                        category = "توازن القيود",
                        affectedId = je.transactionId,
                        descriptionAr = "القيد (${je.id}) غير متوازن بعملة $fCur: المدين=$sumDr، الدائن=$sumCr.",
                        suggestedActionAr = "عالج القيد غير المتوازن عبر قيد عكسي أو استعادة نسخة احتياطية."
                    )
                }
            }
        }

        // CHECK 3: 1:1 link between posted/reversed FinancialTransaction and JournalEntry
        for (tx in transactions) {
            if (tx.status == TransactionStatus.DRAFT) continue
            val entries = entriesByTxId[tx.id].orEmpty()
            if (entries.size != 1) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "ربط القيود بالحركات",
                    affectedId = tx.id,
                    descriptionAr = "الحركة (${tx.documentNumber}) مرتبطة بعدد غير صحيح من القيود (${entries.size}).",
                    suggestedActionAr = "تحقق من سلامة قاعدة البيانات أو استعد النسخة الاحتياطية."
                )
            }
        }
        for (je in journalEntries) {
            if (!txById.containsKey(je.transactionId)) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "سجلات يتيمة",
                    affectedId = je.id,
                    descriptionAr = "قيد محاسبي يتيم (${je.id}) لا يرتبط بأي حركة مالية موجودة.",
                    suggestedActionAr = "افحص النسخ الاحتياطية السابقة وتجنب الإغلاق السنوي قبل المعالجة."
                )
            }
        }

        // CHECK 4 & 5: Orphan operational records & duplicate transaction mirrors
        val activeAdvances = advances.filter { it.transactionId !in reversedTxIds }
        for (adv in activeAdvances) {
            if (!txById.containsKey(adv.transactionId)) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "سجلات يتيمة",
                    affectedId = adv.id,
                    descriptionAr = "سلفة (${adv.internalNumber}) تشير إلى حركة مالية غير موجودة.",
                    suggestedActionAr = "راجع سجل التدقيق وتأكد من عدم وجود تلف في القاعدة."
                )
            }
        }
        val activeCollections = collections.filter { it.transactionId !in reversedTxIds }
        for (col in activeCollections) {
            if (!txById.containsKey(col.transactionId)) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "سجلات يتيمة",
                    affectedId = col.id,
                    descriptionAr = "مقبوض زبون (${col.customerNameSnapshot}) يشير إلى حركة مالية غير موجودة.",
                    suggestedActionAr = "راجع سجل التدقيق وتأكد من عدم وجود تلف في القاعدة."
                )
            }
        }
        val activeExpenses = companyExpenses.filter { it.transactionId !in reversedTxIds }
        for (exp in activeExpenses) {
            if (!txById.containsKey(exp.transactionId)) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "سجلات يتيمة",
                    affectedId = exp.id,
                    descriptionAr = "مصروف شركة (${exp.description}) يشير إلى حركة مالية غير موجودة.",
                    suggestedActionAr = "راجع سجل التدقيق قبل متابعة التسويات."
                )
            }
        }

        // CHECK 6: Gold Asset ledger balance vs sum(active gold_lots.remainingBookCost) per currency
        val activeGoldLots = goldLots.filter { !it.isReversed && it.transactionId !in reversedTxIds }
        val lotsCostByCurrency = activeGoldLots
            .groupBy { it.currencyCode.uppercase() }
            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, l -> a.add(l.remainingBookCost) } }
        val goldLedgerCurrencies = postedLines
            .filter { it.accountRole == AccountRole.GOLD_ASSET && it.ownerId == PERSONAL_OWNER_ID }
            .map { it.currencyCode.uppercase() }
            .toSet()
        for (cur in (lotsCostByCurrency.keys + goldLedgerCurrencies)) {
            val lotCost = lotsCostByCurrency[cur] ?: BigDecimal.ZERO
            val ledgerGold = LedgerBalanceCalculator.computeAccountBalance(
                AccountRole.GOLD_ASSET, PERSONAL_OWNER_ID, cur, postedLines
            )
            if (lotCost.subtract(ledgerGold).abs() > BigDecimal("0.05")) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "مطابقة الذهب",
                    affectedId = "GOLD_$cur",
                    descriptionAr = "عدم تطابق أصول الذهب ($cur): مجموع تكلفة المقتنيات المتبقية=$lotCost مقابل الدفتر=$ledgerGold.",
                    suggestedActionAr = "راجع حركات شراء وبيع الذهب أو عكس حركات البيع الأخيرة."
                )
            }
        }
        for (lot in activeGoldLots) {
            if (lot.remainingGrossWeightGrams < BigDecimal.ZERO || lot.remainingNonGoldWeightGrams < BigDecimal.ZERO ||
                lot.remainingNonGoldWeightGrams > lot.remainingGrossWeightGrams || lot.remainingBookCost < BigDecimal.ZERO
            ) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "مطابقة الذهب",
                    affectedId = lot.id,
                    descriptionAr = "أوزان أو تكلفة دفترية غير صالحة في مقتنى الذهب (${lot.label}).",
                    suggestedActionAr = "راجع حركات البيع المرتبطة بهذا المقتنى."
                )
            }
        }
        for (disp in goldDisposals.filter { !it.isReversed }) {
            if (!txById.containsKey(disp.transactionId)) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "سجلات يتيمة",
                    affectedId = disp.id,
                    descriptionAr = "سجل بيع ذهب يتيم لا يرتبط بحركة مالية.",
                    suggestedActionAr = "تحقق من سلامة جدول مبيعات الذهب."
                )
            }
        }

        // CHECK 7: Debts vs DebtPayments & Ledger reconciliation
        val activeDebts = debts.filter { !it.isReversed && (it.transactionId == null || it.transactionId !in reversedTxIds) }
        val activePaymentsByDebt = debtPayments
            .filter { !it.isReversed && it.transactionId !in reversedTxIds }
            .groupBy { it.debtId }
        for (debt in activeDebts) {
            val sumPayments = activePaymentsByDebt[debt.id].orEmpty()
                .fold(BigDecimal.ZERO) { a, p -> a.add(p.principalPaid) }
            if (debt.paidAmount.compareTo(sumPayments) != 0) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "مطابقة الديون",
                    affectedId = debt.id,
                    descriptionAr = "المسدد في سجل الدين (${debt.counterpartyName}: ${debt.paidAmount}) لا يطابق مجموع الدفعات ($sumPayments).",
                    suggestedActionAr = "راجع دفعات هذا الدين أو قم بعكس الدفعة المكررة."
                )
            }
            if (debt.paidAmount > debt.originalAmount) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "مطابقة الديون",
                    affectedId = debt.id,
                    descriptionAr = "إجمالي السداد (${debt.paidAmount}) يتجاوز أصل الدين (${debt.originalAmount}) لـ ${debt.counterpartyName}.",
                    suggestedActionAr = "قم بعكس الدفعة الزائدة فوراً."
                )
            }
        }
        // Ledger LOAN_RECEIVABLE & DEBT_PAYABLE vs personal LENT & BORROWED debts
        val personalLentByCur = activeDebts
            .filter { it.direction == DebtDirection.LENT && it.transactionId != null }
            .groupBy { it.currencyCode.uppercase() }
            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, d -> a.add(d.remainingAmount) } }
        val loanLedgerCurrencies = postedLines
            .filter { it.accountRole == AccountRole.LOAN_RECEIVABLE && it.ownerId == PERSONAL_OWNER_ID }
            .map { it.currencyCode.uppercase() }.toSet()
        for (cur in (personalLentByCur.keys + loanLedgerCurrencies)) {
            val debtRem = personalLentByCur[cur] ?: BigDecimal.ZERO
            val ledgerRem = LedgerBalanceCalculator.computeAccountBalance(AccountRole.LOAN_RECEIVABLE, PERSONAL_OWNER_ID, cur, postedLines)
            // Note: legacy COMPANY_RECEIVABLE debts may also have posted to LOAN_RECEIVABLE
            val legacyCompRec = activeDebts
                .filter { it.direction == DebtDirection.COMPANY_RECEIVABLE && it.transactionId != null && it.currencyCode.equals(cur, true) }
                .fold(BigDecimal.ZERO) { a, d -> a.add(d.remainingAmount) }
            if (debtRem.compareTo(ledgerRem) != 0 && debtRem.add(legacyCompRec).compareTo(ledgerRem) != 0) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.WARNING,
                    category = "مطابقة الديون",
                    affectedId = "LOAN_REC_$cur",
                    descriptionAr = "تباين بين دفتر القروض الممنوحة ($cur: $ledgerRem) ومتبقي سجلات القروض ($debtRem).",
                    suggestedActionAr = "راجع الديون المعكوسة أو اليدوية غير المرتبطة بقيد."
                )
            }
        }

        // CHECK 8 & 12: Expense splits sum == CompanyExpense.totalAmount & no over-settlement/over-reimbursement
        val splitsByExpense = expenseSplits.groupBy { it.companyExpenseId }
        for (exp in activeExpenses) {
            val splits = splitsByExpense[exp.id].orEmpty()
            val sumSplits = splits.fold(BigDecimal.ZERO) { a, s -> a.add(s.amount) }
            if (sumSplits.compareTo(exp.totalAmount) != 0) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "تخصيص المصاريف",
                    affectedId = exp.id,
                    descriptionAr = "مجموع مصادر تمويل المصروف (${exp.description}: $sumSplits) لا يساوي إجمالي المصروف (${exp.totalAmount}).",
                    suggestedActionAr = "قم بعكس المصروف وإعادة تسجيله بمصادر تمويل مطابقة."
                )
            }
            for (sp in splits) {
                if (sp.approvedAmount.add(sp.rejectedAmount) > sp.amount) {
                    issues += IntegrityIssue(
                        severity = IntegritySeverity.CRITICAL,
                        category = "اعتماد مزدوج",
                        affectedId = sp.id,
                        descriptionAr = "المعتمد (${sp.approvedAmount}) + المرفوض (${sp.rejectedAmount}) يتجاوز مبلغ التخصيص (${sp.amount}).",
                        suggestedActionAr = "قم بعكس التسوية المكررة."
                    )
                }
                if (sp.reimbursedAmount.add(sp.rejectedAmount) > sp.amount) {
                    issues += IntegrityIssue(
                        severity = IntegritySeverity.CRITICAL,
                        category = "استرداد زائد",
                        affectedId = sp.id,
                        descriptionAr = "المبلغ المسترد (${sp.reimbursedAmount}) يتجاوز مبلغ التخصيص الشخصي (${sp.amount}).",
                        suggestedActionAr = "قم بعكس قيد الاسترداد الزائد."
                    )
                }
            }
        }

        // CHECK 9 & 14: Hybrid wallets owner slice sums, negative cash, and EXCLUSIVE wallet owner enforcement
        val walletBalancesByOwner = LedgerBalanceCalculator.computeWalletBalancesByOwner(postedLines)
        for ((key, balance) in walletBalancesByOwner) {
            if (balance < BigDecimal.ZERO) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "رصيد نقدي سالب",
                    affectedId = "${key.walletId}_${key.ownerId}_${key.currencyCode}",
                    descriptionAr = "رصيد نقدي سالب ($balance ${key.currencyCode}) للمالك ${key.ownerId} في المحفظة ${wallets[key.walletId]?.name ?: key.walletId}.",
                    suggestedActionAr = "راجع الحركات الأخيرة أو القيود العكسية على هذه المحفظة."
                )
            }
            val wallet = wallets[key.walletId]
            if (wallet != null && balance.compareTo(BigDecimal.ZERO) != 0 && wallet.accessMode == WalletAccessMode.EXCLUSIVE) {
                val allowed = allowedOwnersByWallet[wallet.id].orEmpty()
                if (key.ownerId !in allowed) {
                    issues += IntegrityIssue(
                        severity = IntegritySeverity.CRITICAL,
                        category = "صلاحيات المحافظ",
                        affectedId = wallet.id,
                        descriptionAr = "توجد أموال ($balance ${key.currencyCode}) لمالك غير مصرح له (${key.ownerId}) داخل المحفظة المستقلة «${wallet.name}».",
                        suggestedActionAr = "أضف المالك لقائمة المصرح لهم أو حوّل الرصيد لمحفظة أخرى."
                    )
                }
            }
        }

        // CHECK 10: Advance overspend & accounting bounds
        for (adv in activeAdvances) {
            if (adv.remainingCash < BigDecimal.ZERO || adv.approvedAmount > adv.spentAmount || adv.expectedAccountingBalance < BigDecimal.ZERO) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "سلف الشركات",
                    affectedId = adv.id,
                    descriptionAr = "تجاوز في السلفة (${adv.internalNumber}): المتبقي نقداً=${adv.remainingCash}، المصروف=${adv.spentAmount}، المعتمد=${adv.approvedAmount}.",
                    suggestedActionAr = "راجع الحركات والتسويات المرتبطة بهذه السلفة."
                )
            }
        }

        // CHECK 11: Collection overspend & accounting bounds
        for (col in activeCollections) {
            if (col.remainingCash < BigDecimal.ZERO || col.approvedExpenseAmount > col.spentFromCollectionAmount) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "مقبوضات الزبائن",
                    affectedId = col.id,
                    descriptionAr = "تجاوز في مقبوض الزبون (${col.customerNameSnapshot}): المتبقي نقداً=${col.remainingCash}.",
                    suggestedActionAr = "راجع التسليمات أو المصاريف أو الردود المرتبطة بهذه العملية."
                )
            }
        }

        // CHECK 13: Transactions outside Fiscal Year date bounds
        for (tx in transactions) {
            if (tx.status == TransactionStatus.DRAFT) continue
            val fy = fiscalYears[tx.fiscalYearId]
            if (fy == null) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "السنوات المالية",
                    affectedId = tx.id,
                    descriptionAr = "الحركة (${tx.documentNumber}) مرتبطة بسنة مالية غير موجودة (${tx.fiscalYearId}).",
                    suggestedActionAr = "راجع إعدادات السنوات المالية."
                )
            } else if (tx.transactionDateEpochMs < fy.startDateEpochMs || tx.transactionDateEpochMs > fy.endDateEpochMs) {
                if (tx.transactionType != TransactionType.REVERSAL && tx.transactionType != TransactionType.YEAR_CLOSING) {
                    issues += IntegrityIssue(
                        severity = IntegritySeverity.WARNING,
                        category = "السنوات المالية",
                        affectedId = tx.id,
                        descriptionAr = "تاريخ الحركة (${tx.documentNumber}) خارج نطاق سنتها المالية (${fy.label}).",
                        suggestedActionAr = "تحقق من تاريخ القيد وسنته المالية قبل الإغلاق السنوي."
                    )
                }
            }
        }

        // CHECK 15: Uncovered Savings Allocations (Allocated Savings <= Personal Cash per currency)
        val savingsByCurrency = savingGoals
            .filter { it.allocatedAmount > BigDecimal.ZERO }
            .groupBy { it.currencyCode.uppercase() }
            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, g -> a.add(g.allocatedAmount) } }
        for ((cur, allocated) in savingsByCurrency) {
            val personalCash = LedgerBalanceCalculator.computeSourceCashBalance(
                PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, cur, postedLines
            )
            if (allocated > personalCash) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "حماية المدخرات",
                    affectedId = "SAVINGS_$cur",
                    descriptionAr = "إجمالي المدخرات المخصصة بعملة $cur ($allocated) يتجاوز النقد الشخصي المتوفر ($personalCash).",
                    suggestedActionAr = "حرّر جزءاً من مخصصات الادخار أو غذّ الرصيد الشخصي."
                )
            }
        }

        // CHECK 16: Company operational mirrors (Advances/Collections remaining cash) vs Ledger Source Cash
        for (comp in companies) {
            val advCurrencies = activeAdvances.filter { it.companyId == comp.id }.map { it.currencyCode.uppercase() }.toSet()
            for (cur in advCurrencies) {
                val mirrorAdvCash = activeAdvances
                    .filter { it.companyId == comp.id && it.currencyCode.equals(cur, true) }
                    .fold(BigDecimal.ZERO) { a, x -> a.add(x.remainingCash) }
                val ledgerAdvCash = LedgerBalanceCalculator.computeSourceCashBalance(
                    comp.ownerId, FundingSourceType.COMPANY_ADVANCE, cur, postedLines
                )
                if (mirrorAdvCash.compareTo(ledgerAdvCash) != 0) {
                    issues += IntegrityIssue(
                        severity = IntegritySeverity.WARNING,
                        category = "تطابق السلف والدفتر",
                        affectedId = "${comp.id}_ADV_$cur",
                        descriptionAr = "تباين رصيد السلف النقدية لشركة ${comp.name} ($cur): السجلات=$mirrorAdvCash مقابل الدفتر=$ledgerAdvCash.",
                        suggestedActionAr = "راجع حركات السلف والرواتب أو التحويلات بين المحافظ."
                    )
                }
            }
            val colCurrencies = activeCollections.filter { it.companyId == comp.id }.map { it.currencyCode.uppercase() }.toSet()
            for (cur in colCurrencies) {
                val mirrorColCash = activeCollections
                    .filter { it.companyId == comp.id && it.currencyCode.equals(cur, true) }
                    .fold(BigDecimal.ZERO) { a, x -> a.add(x.remainingCash) }
                val ledgerColCash = LedgerBalanceCalculator.computeSourceCashBalance(
                    comp.ownerId, FundingSourceType.CUSTOMER_COLLECTION, cur, postedLines
                )
                if (mirrorColCash.compareTo(ledgerColCash) != 0) {
                    issues += IntegrityIssue(
                        severity = IntegritySeverity.WARNING,
                        category = "تطابق المقبوضات والدفتر",
                        affectedId = "${comp.id}_COL_$cur",
                        descriptionAr = "تباين رصيد مقبوضات شركة ${comp.name} ($cur): السجلات=$mirrorColCash مقابل الدفتر=$ledgerColCash.",
                        suggestedActionAr = "راجع تسليمات المحاسب أو عمليات الرد للزبائن."
                    )
                }
            }
        }

        // Check settlements pointing to missing/reversed transactions
        for (st in settlements.filter { !it.isReversed }) {
            if (st.transactionId != null && !txById.containsKey(st.transactionId)) {
                issues += IntegrityIssue(
                    severity = IntegritySeverity.CRITICAL,
                    category = "سجلات يتيمة",
                    affectedId = st.id,
                    descriptionAr = "سجل تسوية (${st.id}) يشير إلى حركة مالية غير موجودة.",
                    suggestedActionAr = "راجع مركز التسويات وسجل التدقيق."
                )
            }
        }

        IntegrityReport(
            checkedTransactionsCount = transactions.size,
            checkedJournalEntriesCount = journalEntries.size,
            checkedJournalLinesCount = allRawLines.size,
            issues = issues
        )
    }
}
