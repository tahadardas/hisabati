package com.example.hesabati.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.AllocationEngine
import com.example.hesabati.core.accounting.FundingSplit
import com.example.hesabati.core.accounting.LedgerBalanceCalculator
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.backup.BackupEngine
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.core.security.AppPreferencesState
import com.example.hesabati.core.security.SecurityManager
import com.example.hesabati.core.smart.FinancialInsightsEngine
import com.example.hesabati.core.smart.GoldValuationEngine
import com.example.hesabati.core.smart.TransactionEntryDraft
import com.example.hesabati.data.HesabatiRepository
import com.example.hesabati.data.toDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class WalletOwnerSliceUi(
    val ownerId: String,
    val ownerName: String,
    val currencyCode: String,
    val balance: BigDecimal,
    val isPersonal: Boolean
)

data class WalletSummaryUi(
    val wallet: WalletEntity,
    val allowedOwnerIds: Set<String>,
    val totalsByCurrency: Map<String, BigDecimal>,
    val ownerSlices: List<WalletOwnerSliceUi>
)

data class CompanyDashboardUi(
    val company: CompanyEntity,
    val currencyCode: String,
    val cashInCustody: BigDecimal,
    val totalAdvancesReceived: BigDecimal,
    val remainingAdvancesCash: BigDecimal,
    val advanceBalanceWithAccountant: BigDecimal,
    val totalCustomerCollections: BigDecimal,
    val undeliveredCollectionsCash: BigDecimal,
    val unapprovedExpensesTotal: BigDecimal,
    val personalFundedExpensesPending: BigDecimal,
    val receivablesForMe: BigDecimal,
    val payablesOnMe: BigDecimal,
    val lastDailyReportDate: String?,
    val lastSettlementDate: String?
)

data class BudgetProgressUi(
    val budget: BudgetEntity,
    val spent: BigDecimal,
    val remaining: BigDecimal,
    val ratio: Float,
    val isExceeded: Boolean
)

data class HesabatiUiState(
    val isLoaded: Boolean = false,
    val prefs: AppPreferencesState = AppPreferencesState(),
    val isLocked: Boolean = false,
    val activeFiscalYear: FiscalYearEntity? = null,
    val fiscalYears: List<FiscalYearEntity> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val companies: List<CompanyEntity> = emptyList(),
    val companyDashboards: List<CompanyDashboardUi> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val transactions: List<FinancialTransactionEntity> = emptyList(),
    val customers: List<CustomerEntity> = emptyList(),
    val companyCustomerLinks: List<CompanyCustomerLinkEntity> = emptyList(),
    val advances: List<AdvanceEntity> = emptyList(),
    val collections: List<CollectionEntity> = emptyList(),
    val companyExpenses: List<CompanyExpenseEntity> = emptyList(),
    val expenseSplits: List<ExpenseFundingSplitEntity> = emptyList(),
    val handovers: List<HandoverEntity> = emptyList(),
    val settlements: List<SettlementEntity> = emptyList(),
    val categories: List<PersonalCategoryEntity> = emptyList(),
    val obligations: List<RecurringObligationEntity> = emptyList(),
    val budgets: List<BudgetProgressUi> = emptyList(),
    val savingGoals: List<SavingGoalEntity> = emptyList(),
    val projects: List<ProjectEntity> = emptyList(),
    val goldLots: List<GoldLotEntity> = emptyList(),
    val goldDisposals: List<GoldDisposalEntity> = emptyList(),
    val goldPrices: List<GoldPriceEntity> = emptyList(),
    val goldSummary: GoldValuationEngine.GoldPortfolioSummary? = null,
    val debts: List<DebtEntity> = emptyList(),
    val debtPayments: List<DebtPaymentEntity> = emptyList(),
    val reconciliations: List<ReconciliationEntity> = emptyList(),
    val dailyClosings: List<DailyClosingEntity> = emptyList(),
    val yearClosings: List<YearClosingEntity> = emptyList(),
    val reportSnapshots: List<ReportSnapshotEntity> = emptyList(),
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val backupHistory: List<BackupHistoryEntity> = emptyList(),
    val favoriteTemplates: List<FavoriteTemplateEntity> = emptyList(),
    val trialBalanceRows: List<ReportingEngine.TrialBalanceRow> = emptyList(),
    val isTrialBalanceBalanced: Boolean = true,
    // Derived Dashboard Metrics (in evaluation currency)
    val evalCurrency: String = "USD",
    val netWorth: BigDecimal = BigDecimal.ZERO,
    val personalCash: BigDecimal = BigDecimal.ZERO,
    val availableToSpend: BigDecimal = BigDecimal.ZERO,
    val totalSavingsAllocated: BigDecimal = BigDecimal.ZERO,
    val totalCompanyFundsInCustody: BigDecimal = BigDecimal.ZERO,
    val totalPendingSettlements: BigDecimal = BigDecimal.ZERO,
    val totalPersonalReceivables: BigDecimal = BigDecimal.ZERO,
    val totalPersonalLiabilities: BigDecimal = BigDecimal.ZERO,
    val monthlyIncome: BigDecimal = BigDecimal.ZERO,
    val monthlyExpense: BigDecimal = BigDecimal.ZERO,
    val todayIncome: BigDecimal = BigDecimal.ZERO,
    val todayExpense: BigDecimal = BigDecimal.ZERO,
    val todayCollectionsCount: Int = 0,
    val missingRateCurrencies: List<String> = emptyList(),
    val personalCashByCurrency: Map<String, BigDecimal> = emptyMap(),
    val expensesByCategoryThisMonth: Map<String, BigDecimal> = emptyMap(),
    val insights: List<FinancialInsightsEngine.FinancialInsight> = emptyList(),
    val savedDraft: TransactionEntryDraft? = null,
    val snackbarMessage: String? = null
)

class HesabatiViewModel(
    val repository: HesabatiRepository,
    val securityManager: SecurityManager,
    val backupEngine: BackupEngine
) : ViewModel() {

    private val _snackbar = MutableStateFlow<String?>(null)
    private val _isUnlockedSession = MutableStateFlow(false)
    private val draftMutex = Mutex()
    private var draftOperationJob: Job? = null

    private val coreBundle = combine(
        securityManager.preferencesFlow,
        repository.owners,
        repository.companies,
        repository.wallets,
        repository.walletAllowedOwners
    ) { prefs, owners, companies, wallets, walletOwners ->
        CoreBundle(prefs, owners, companies, wallets, walletOwners)
    }

    private val ledgerBundle = combine(
        repository.transactions,
        repository.postedJournalLines,
        repository.currencies,
        repository.exchangeRates,
        repository.fiscalYears
    ) { txs, lines, currencies, rates, fys ->
        LedgerBundle(txs, lines, currencies, rates, fys)
    }

    private val profBundle = combine(
        repository.customers,
        repository.companyCustomerLinks,
        repository.advances,
        repository.collections,
        repository.companyExpenses
    ) { customers, links, advances, collections, compExpenses ->
        ProfBundle(customers, links, advances, collections, compExpenses)
    }

    private val profBundle2 = combine(
        repository.expenseSplits,
        repository.handovers,
        repository.settlements,
        repository.categories,
        repository.obligations
    ) { splits, handovers, settlements, cats, obs ->
        ProfBundle2(splits, handovers, settlements, cats, obs)
    }

    private val wealthBundle = combine(
        repository.budgets,
        repository.savingGoals,
        repository.projects,
        repository.goldLots,
        repository.goldDisposals
    ) { budgets, goals, projects, lots, disposals ->
        WealthBundle(budgets, goals, projects, lots, disposals)
    }

    private val systemBundle = combine(
        repository.goldPrices,
        repository.debts,
        repository.reconciliations,
        repository.dailyClosings,
        repository.reportSnapshots
    ) { goldPrices, debts, recs, dailyClosings, reports ->
        SystemBundle(goldPrices, debts, recs, dailyClosings, reports)
    }

    private val extraBundle = combine(
        repository.yearClosings,
        repository.auditLogs,
        repository.backupHistory,
        repository.favoriteTemplates,
        repository.debtPayments
    ) { ycs, logs, backups, favs, debtPayments ->
        ExtraBundle(ycs, logs, backups, favs, debtPayments)
    }

    private val computedStateFlow: Flow<HesabatiUiState> = combine(
        combine(coreBundle, ledgerBundle, profBundle) { a, b, c -> Triple(a, b, c) },
        combine(profBundle2, wealthBundle, systemBundle, extraBundle) { d, e, f, g -> Quad(d, e, f, g) }
    ) { firstThree, lastFour ->
        computeUiState(
            firstThree.first, firstThree.second, firstThree.third,
            lastFour.first, lastFour.second, lastFour.third, lastFour.fourth
        )
    }
        .flowOn(Dispatchers.Default)

    // Fast outer combine: snackbar & unlock toggles NEVER trigger expensive ledger/trial-balance recomputation
    val uiState: StateFlow<HesabatiUiState> = combine(
        computedStateFlow,
        _snackbar,
        _isUnlockedSession
    ) { base, snackbar, unlocked ->
        base.copy(
            isLocked = base.prefs.pinEnabled && !unlocked,
            snackbarMessage = snackbar
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HesabatiUiState())

    private fun computeUiState(
        core: CoreBundle,
        ledger: LedgerBundle,
        prof: ProfBundle,
        prof2: ProfBundle2,
        wealth: WealthBundle,
        sys: SystemBundle,
        extra: ExtraBundle
    ): HesabatiUiState {
        val evalCur = core.prefs.evaluationCurrency
        val draftLines = ledger.lines.map { it.toDraft() }
        val ownerMap = core.owners.associate { it.id to it.name }
        val walletBalancesByOwner = LedgerBalanceCalculator.computeWalletBalancesByOwner(draftLines)
        val allowedByWallet = core.walletOwners.groupBy { it.walletId }.mapValues { e -> e.value.map { it.ownerId }.toSet() }

        // Latest manual FX rate lookup (no fabricated rates!)
        val missingRates = linkedSetOf<String>()
        fun toEval(amount: BigDecimal, currency: String): BigDecimal {
            if (amount.compareTo(BigDecimal.ZERO) == 0) return BigDecimal.ZERO
            if (currency.equals(evalCur, ignoreCase = true)) return amount
            val direct = ledger.rates.firstOrNull {
                it.fromCurrency.equals(currency, true) && it.toCurrency.equals(evalCur, true)
            }
            if (direct != null) return amount.multiply(direct.rate).setScale(2, RoundingMode.HALF_UP)
            val inverse = ledger.rates.firstOrNull {
                it.fromCurrency.equals(evalCur, true) && it.toCurrency.equals(currency, true) && it.rate > BigDecimal.ZERO
            }
            if (inverse != null) return amount.divide(inverse.rate, 2, RoundingMode.HALF_UP)
            missingRates += currency
            return BigDecimal.ZERO
        }

        // Hybrid Wallets: strictly derived from owner slices (never stored mutable totals!)
        val walletUis = core.wallets.map { w ->
            val slices = walletBalancesByOwner.entries
                .filter { it.key.walletId == w.id && it.value.compareTo(BigDecimal.ZERO) != 0 }
                .map { (k, v) ->
                    WalletOwnerSliceUi(
                        ownerId = k.ownerId,
                        ownerName = ownerMap[k.ownerId] ?: k.ownerId,
                        currencyCode = k.currencyCode,
                        balance = v,
                        isPersonal = k.ownerId == PERSONAL_OWNER_ID
                    )
                }
            val totalsByCur = slices.groupBy { it.currencyCode }
                .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { a, s -> a.add(s.balance) } }
            WalletSummaryUi(
                wallet = w,
                allowedOwnerIds = allowedByWallet[w.id].orEmpty(),
                totalsByCurrency = totalsByCur,
                ownerSlices = slices
            )
        }

        // Personal cash per currency & in eval currency
        val personalCashByCur = mutableMapOf<String, BigDecimal>()
        walletBalancesByOwner.forEach { (key, bal) ->
            if (key.ownerId == PERSONAL_OWNER_ID && bal.compareTo(BigDecimal.ZERO) != 0) {
                personalCashByCur[key.currencyCode] = (personalCashByCur[key.currencyCode] ?: BigDecimal.ZERO).add(bal)
            }
        }
        val personalCashEval = personalCashByCur.entries.fold(BigDecimal.ZERO) { acc, (cur, amt) ->
            acc.add(toEval(amt, cur))
        }

        // Company Funds in Custody
        var totalCompanyCashEval = BigDecimal.ZERO
        walletBalancesByOwner.forEach { (key, bal) ->
            if (key.ownerId != PERSONAL_OWNER_ID && bal.compareTo(BigDecimal.ZERO) != 0) {
                totalCompanyCashEval = totalCompanyCashEval.add(toEval(bal, key.currencyCode))
            }
        }

        // Exclude any operational mirror rows whose underlying transaction was reversed
        val reversedTxIds = ledger.txs.filter { it.status == TransactionStatus.REVERSED }.map { it.id }.toSet()
        val activeAdvances = prof.advances.filter { it.transactionId !in reversedTxIds }
        val activeCollections = prof.collections.filter { it.transactionId !in reversedTxIds }
        val activeCompanyExpenses = prof.companyExpenses.filter { it.transactionId !in reversedTxIds }
        val activeCompanyExpenseIds = activeCompanyExpenses.map { it.id }.toSet()
        val activeExpenseSplits = prof2.splits.filter { it.companyExpenseId in activeCompanyExpenseIds }
        val activeHandovers = prof2.handovers.filter { it.transactionId !in reversedTxIds }
        val activeSettlements = prof2.settlements.filter { it.transactionId == null || it.transactionId !in reversedTxIds }

        // Per-Company 12-Metric Dashboards
        val companyDashboards = core.companies.map { comp ->
            val cur = comp.baseCurrencyCode
            val compAdvs = activeAdvances.filter { it.companyId == comp.id }
            val compCols = activeCollections.filter { it.companyId == comp.id }
            val compExps = activeCompanyExpenses.filter { it.companyId == comp.id }
            val compSets = activeSettlements.filter { it.companyId == comp.id }
            val compReports = sys.reports.filter { it.companyId == comp.id }

            val cashInCustody = LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, comp.ownerId, cur, draftLines)
            val totalAdvs = compAdvs.filter { it.currencyCode.equals(cur, true) }.fold(BigDecimal.ZERO) { a, x -> a.add(x.amount) }
            val remAdvsCash = LedgerBalanceCalculator.computeSourceCashBalance(comp.ownerId, FundingSourceType.COMPANY_ADVANCE, cur, draftLines)
            val advBalAccountant = LedgerBalanceCalculator.computeAccountBalance(AccountRole.ADVANCE_CUSTODY, comp.ownerId, cur, draftLines)
            val totalCols = compCols.filter { it.currencyCode.equals(cur, true) }.fold(BigDecimal.ZERO) { a, x -> a.add(x.amount) }
            val undeliveredCols = LedgerBalanceCalculator.computeSourceCashBalance(comp.ownerId, FundingSourceType.CUSTOMER_COLLECTION, cur, draftLines)
            val unapprovedExps = compExps.filter { it.currencyCode.equals(cur, true) }.fold(BigDecimal.ZERO) { a, x -> a.add(x.unapprovedAmount) }
            val personalReceivable = LedgerBalanceCalculator.computeAccountBalance(AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, comp.ownerId, cur, draftLines)
            val payableOnMe = advBalAccountant.add(
                LedgerBalanceCalculator.computeAccountBalance(AccountRole.CUSTOMER_COLLECTIONS_LIABILITY, comp.ownerId, cur, draftLines)
            )

            CompanyDashboardUi(
                company = comp,
                currencyCode = cur,
                cashInCustody = cashInCustody,
                totalAdvancesReceived = totalAdvs,
                remainingAdvancesCash = remAdvsCash,
                advanceBalanceWithAccountant = advBalAccountant,
                totalCustomerCollections = totalCols,
                undeliveredCollectionsCash = undeliveredCols,
                unapprovedExpensesTotal = unapprovedExps,
                personalFundedExpensesPending = personalReceivable,
                receivablesForMe = personalReceivable,
                payablesOnMe = payableOnMe,
                lastDailyReportDate = compReports.firstOrNull()?.let { ReportingEngine.formatDateArabic(it.createdAtEpochMs) },
                lastSettlementDate = compSets.firstOrNull()?.let { ReportingEngine.formatDateArabic(it.approvalDateEpochMs) }
            )
        }

        val totalPendingSettlementsEval = activeCompanyExpenses.fold(BigDecimal.ZERO) { acc, e ->
            acc.add(toEval(e.unapprovedAmount, e.currencyCode))
        }

        // Savings Allocated (never double-counted in Net Worth; subtracted from Personal Cash for Available To Spend)
        val totalSavingsEval = wealth.goals.fold(BigDecimal.ZERO) { acc, g ->
            acc.add(toEval(g.allocatedAmount, g.currencyCode))
        }
        val availableToSpendEval = personalCashEval.subtract(totalSavingsEval).max(BigDecimal.ZERO)

        // Gold Portfolio Summary (in eval currency where manual price exists)
        val latestGoldPrice = sys.goldPrices.firstOrNull { it.currencyCode.equals(evalCur, true) }?.pricePer24kGram
        val realizedGoldEval = wealth.disposals.fold(BigDecimal.ZERO) { acc, d -> acc.add(toEval(d.realizedProfitLoss, d.currencyCode)) }
        val goldSummary = GoldValuationEngine.summarizePortfolio(
            lots = wealth.lots.map {
                GoldValuationEngine.GoldLotInput(
                    id = it.id, acquiredAtEpochMs = it.acquiredAtEpochMs, karat = it.karat,
                    remainingGrossWeightGrams = it.remainingGrossWeightGrams, nonGoldWeightGrams = it.nonGoldWeightGrams,
                    totalAcquisitionCost = toEval(it.totalAcquisitionCost, it.currencyCode),
                    originalGrossWeightGrams = it.originalGrossWeightGrams,
                    currencyCode = evalCur, isDivisible = it.isDivisible
                )
            },
            manualPricePer24kGram = latestGoldPrice,
            realizedProfitLoss = realizedGoldEval
        )
        val goldAssetValueEval = goldSummary.estimatedMarketValue ?: goldSummary.totalCostBasis

        // Receivables (Loans given + Personal receivables from companies) & Liabilities (Borrowed debts)
        var receivablesEval = sys.debts
            .filter { (it.direction == DebtDirection.LENT || it.direction == DebtDirection.COMPANY_RECEIVABLE) && it.status != DebtStatus.PAID }
            .fold(BigDecimal.ZERO) { acc, d -> acc.add(toEval(d.remainingAmount, d.currencyCode)) }
        companyDashboards.forEach { cd ->
            receivablesEval = receivablesEval.add(toEval(cd.receivablesForMe, cd.currencyCode))
        }
        val liabilitiesEval = sys.debts
            .filter { (it.direction == DebtDirection.BORROWED || it.direction == DebtDirection.COMPANY_PAYABLE) && it.status != DebtStatus.PAID }
            .fold(BigDecimal.ZERO) { acc, d -> acc.add(toEval(d.remainingAmount, d.currencyCode)) }

        // True Personal Net Worth = Personal Cash + Gold Asset + Personal Receivables - Personal Liabilities
        // (Company funds in custody are EXCLUDED; Savings & Project allocations are NOT double-counted!)
        val netWorthEval = personalCashEval.add(goldAssetValueEval).add(receivablesEval).subtract(liabilitiesEval)

        // Monthly & Today Personal Income / Expense + Budgets
        val nowDate = LocalDate.now()
        val monthKey = nowDate.format(DateTimeFormatter.ofPattern("yyyy-MM"))
        val todayKey = nowDate.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val startOfMonthMs = nowDate.withDayOfMonth(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val startOfTodayMs = nowDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

        var monthInc = BigDecimal.ZERO
        var monthExp = BigDecimal.ZERO
        var todayInc = BigDecimal.ZERO
        var todayExp = BigDecimal.ZERO
        var todayCols = 0
        val expByCatName = linkedMapOf<String, BigDecimal>()
        val expByCatIdAndCur = mutableMapOf<Pair<String, String>, BigDecimal>()
        val catNames = prof2.categories.associate { it.id to it.nameAr }

        ledger.txs.filter { it.status == TransactionStatus.POSTED }.forEach { tx ->
            if (tx.transactionDateEpochMs >= startOfMonthMs) {
                when (tx.transactionType) {
                    TransactionType.SALARY, TransactionType.BONUS, TransactionType.PERSONAL_INCOME -> {
                        val v = toEval(tx.amount, tx.currencyCode)
                        monthInc = monthInc.add(v)
                        if (tx.transactionDateEpochMs >= startOfTodayMs) todayInc = todayInc.add(v)
                    }
                    TransactionType.PERSONAL_EXPENSE -> {
                        val v = toEval(tx.amount, tx.currencyCode)
                        monthExp = monthExp.add(v)
                        if (tx.transactionDateEpochMs >= startOfTodayMs) todayExp = todayExp.add(v)
                        val cName = catNames[tx.categoryId] ?: "مصاريف أخرى"
                        expByCatName[cName] = (expByCatName[cName] ?: BigDecimal.ZERO).add(v)
                        val catKey = (tx.categoryId ?: "cat_other") to tx.currencyCode
                        expByCatIdAndCur[catKey] = (expByCatIdAndCur[catKey] ?: BigDecimal.ZERO).add(tx.amount)
                    }
                    TransactionType.CUSTOMER_COLLECTION -> {
                        if (tx.transactionDateEpochMs >= startOfTodayMs) todayCols++
                    }
                    else -> Unit
                }
            }
        }

        val budgetUis = wealth.budgets.map { b ->
            val spent = if (b.monthKey == monthKey) expByCatIdAndCur[b.categoryId to b.currencyCode] ?: BigDecimal.ZERO else BigDecimal.ZERO
            val rem = b.allocatedAmount.subtract(spent)
            val ratio = if (b.allocatedAmount > BigDecimal.ZERO) {
                spent.divide(b.allocatedAmount, 4, RoundingMode.HALF_UP).toFloat().coerceAtLeast(0f)
            } else 0f
            BudgetProgressUi(b, spent, rem, ratio, spent > b.allocatedAmount)
        }

        // Local Explainable Insights
        val fiveDaysAgo = System.currentTimeMillis() - 5L * 24 * 60 * 60 * 1000L
        val sevenDaysAhead = System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000L
        val latestBackupMs = extra.backups.firstOrNull()?.createdAtEpochMs
        val daysSinceBackup = latestBackupMs?.let { ((System.currentTimeMillis() - it) / (24L * 60 * 60 * 1000L)).toInt() }

        val insights = FinancialInsightsEngine.evaluate(
            FinancialInsightsEngine.InsightsSnapshotInput(
                unsettledAdvancesOlderThanDays = activeAdvances.count { it.expectedAccountingBalance > BigDecimal.ZERO && it.receivedAtEpochMs < fiveDaysAgo },
                undeliveredCollectionsCount = activeCollections.count { it.remainingCash > BigDecimal.ZERO },
                unapprovedCompanyExpensesCount = activeCompanyExpenses.count { it.unapprovedAmount > BigDecimal.ZERO },
                personalReceivablesCompaniesCount = companyDashboards.count { it.receivablesForMe > BigDecimal.ZERO },
                exceededBudgetNames = budgetUis.filter { it.isExceeded }.map { it.budget.categoryNameAr },
                upcomingDebtsWithin7Days = sys.debts.count { it.status != DebtStatus.PAID && it.dueDateEpochMs != null && it.dueDateEpochMs <= sevenDaysAhead },
                hasClosedToday = sys.dailyClosings.any { it.closingDateKey == todayKey },
                daysSinceLastBackup = daysSinceBackup,
                missingExchangeRateCurrencies = missingRates.toList(),
                openReconciliationVariances = sys.reconciliations.count { !it.isSettled && it.variance.compareTo(BigDecimal.ZERO) != 0 }
            )
        )

        val trialBalance = ReportingEngine.buildTrialBalance(draftLines, ownerMap)
        val balanced = com.example.hesabati.core.accounting.JournalValidator.isTrialBalanceBalanced(draftLines)

        return HesabatiUiState(
            isLoaded = true,
            prefs = core.prefs,
            isLocked = core.prefs.pinEnabled,
            activeFiscalYear = ledger.fiscalYears.firstOrNull { it.status == FiscalYearStatus.OPEN },
            fiscalYears = ledger.fiscalYears,
            owners = core.owners,
            companies = core.companies,
            companyDashboards = companyDashboards,
            wallets = walletUis,
            currencies = ledger.currencies.sortedWith(
                compareBy<CurrencyEntity> {
                    when (it.code.uppercase()) {
                        "USD" -> 0
                        "SYP" -> 1
                        "EUR" -> 2
                        "TRY" -> 3
                        "SAR" -> 4
                        "AED" -> 5
                        "JOD" -> 6
                        "IQD" -> 7
                        "EGP" -> 8
                        "KWD" -> 9
                        "QAR" -> 10
                        "BHD" -> 11
                        "OMR" -> 12
                        "GBP" -> 13
                        "LBP" -> 14
                        else -> 50
                    }
                }.thenBy { it.code }
            ),
            exchangeRates = ledger.rates,
            transactions = ledger.txs,
            customers = prof.customers,
            companyCustomerLinks = prof.links,
            advances = activeAdvances,
            collections = activeCollections,
            companyExpenses = activeCompanyExpenses,
            expenseSplits = activeExpenseSplits,
            handovers = activeHandovers,
            settlements = activeSettlements,
            categories = prof2.categories,
            obligations = prof2.obligations,
            budgets = budgetUis,
            savingGoals = wealth.goals,
            projects = wealth.projects,
            goldLots = wealth.lots,
            goldDisposals = wealth.disposals,
            goldPrices = sys.goldPrices,
            goldSummary = goldSummary,
            debts = sys.debts,
            debtPayments = extra.debtPayments,
            reconciliations = sys.reconciliations,
            dailyClosings = sys.dailyClosings,
            yearClosings = extra.yearClosings,
            reportSnapshots = sys.reports,
            auditLogs = extra.auditLogs,
            backupHistory = extra.backups,
            favoriteTemplates = extra.favorites,
            trialBalanceRows = trialBalance,
            isTrialBalanceBalanced = balanced,
            evalCurrency = evalCur,
            netWorth = netWorthEval,
            personalCash = personalCashEval,
            availableToSpend = availableToSpendEval,
            totalSavingsAllocated = totalSavingsEval,
            totalCompanyFundsInCustody = totalCompanyCashEval,
            totalPendingSettlements = totalPendingSettlementsEval,
            totalPersonalReceivables = receivablesEval,
            totalPersonalLiabilities = liabilitiesEval,
            monthlyIncome = monthInc,
            monthlyExpense = monthExp,
            todayIncome = todayInc,
            todayExpense = todayExp,
            todayCollectionsCount = todayCols,
            missingRateCurrencies = missingRates.toList(),
            personalCashByCurrency = personalCashByCur,
            expensesByCategoryThisMonth = expByCatName,
            insights = insights,
            savedDraft = TransactionEntryDraft.decode(core.prefs.savedTransactionDraftRaw),
            snackbarMessage = null
        )
    }

    // ======================== USER ACTIONS ========================

    fun clearSnackbar() { _snackbar.value = null }
    fun showMessage(msg: String) { _snackbar.value = msg }
    fun unlockSession() { _isUnlockedSession.value = true }
    fun lockSession() { _isUnlockedSession.value = false }

    fun runSafely(successMsg: String? = null, block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
                if (successMsg != null) _snackbar.value = successMsg
            } catch (e: Exception) {
                _snackbar.value = e.message ?: "حدث خطأ غير متوقع"
            }
        }
    }

    fun toggleHideBalances() = runSafely { securityManager.toggleHideBalances() }
    fun setDarkMode(enabled: Boolean) = runSafely { securityManager.setDarkMode(enabled) }
    fun setArabicDigits(enabled: Boolean) = runSafely { securityManager.setArabicDigits(enabled) }
    fun setEvaluationCurrency(code: String) = runSafely("تم تغيير عملة التقييم إلى $code") { securityManager.setEvaluationCurrency(code) }
    fun setBlockScreenshots(enabled: Boolean) = runSafely { securityManager.setBlockScreenshots(enabled) }
    fun setBiometricEnabled(enabled: Boolean) = runSafely { securityManager.setBiometricEnabled(enabled) }
    fun setAutoLockMinutes(min: Int) = runSafely { securityManager.setAutoLockMinutes(min) }
    fun setPin(pin: String) = runSafely("تم تفعيل رمز الحماية بنجاح") {
        securityManager.setPin(pin)
        _isUnlockedSession.value = true
    }
    fun disablePin() = runSafely("تم إلغاء رمز الحماية") { securityManager.disablePin() }
    fun setUserLegalIdentity(fullName: String, nationalId: String = "") = runSafely("تم حفظ بياناتك القانونية للتوثيق") {
        securityManager.setUserLegalIdentity(fullName, nationalId)
    }

    fun saveTransactionDraft(draft: TransactionEntryDraft, showToast: Boolean = true) {
        draftOperationJob?.cancel()
        draftOperationJob = viewModelScope.launch(Dispatchers.IO) {
            draftMutex.withLock {
                try {
                    if (draft.hasMeaningfulContent()) {
                        securityManager.saveTransactionDraft(draft.encode())
                        if (showToast) _snackbar.value = "تم حفظ القيد كمسودة للرجوع إليه لاحقاً"
                    } else {
                        securityManager.clearTransactionDraft()
                    }
                } catch (e: Exception) {
                    if (showToast) _snackbar.value = e.message ?: "تعذر حفظ المسودة"
                }
            }
        }
    }

    fun clearTransactionDraft(showToast: Boolean = false) {
        draftOperationJob?.cancel()
        draftOperationJob = viewModelScope.launch(Dispatchers.IO) {
            draftMutex.withLock {
                try {
                    securityManager.clearTransactionDraft()
                    if (showToast) _snackbar.value = "تم مسح المسودة"
                } catch (e: Exception) {
                    if (showToast) _snackbar.value = e.message ?: "تعذر مسح المسودة"
                }
            }
        }
    }

    suspend fun clearTransactionDraftImmediate() {
        draftOperationJob?.cancel()
        draftMutex.withLock {
            securityManager.clearTransactionDraft()
        }
    }

    fun updateCompanyAccountant(companyId: String, name: String, whatsapp: String) = runSafely("تم حفظ بيانات محاسب الشركة بنجاح") {
        repository.updateCompanyAccountant(companyId, name, whatsapp)
    }

    fun finishOnboarding(
        evalCurrency: String,
        walletName: String,
        walletCurrency: String = evalCurrency,
        walletType: WalletType,
        walletMode: WalletAccessMode,
        openingPersonalAmount: BigDecimal,
        companyName: String,
        companyCurrency: String,
        accountantName: String,
        accountantWhatsapp: String,
        openingAdvance: BigDecimal,
        pinCode: String?
    ) = runSafely("مرحباً بك في حساباتي!") {
        val resolvedWalletCurrency = walletCurrency.trim().uppercase().ifBlank { evalCurrency }
        securityManager.setEvaluationCurrency(evalCurrency)
        if (!pinCode.isNullOrBlank() && pinCode.length >= 4) {
            securityManager.setPin(pinCode)
            _isUnlockedSession.value = true
        }
        val wallet = repository.createWallet(
            name = walletName.ifBlank { "صندوق الجيب المشترك" },
            type = walletType,
            accessMode = walletMode,
            defaultCurrency = resolvedWalletCurrency,
            allowedOwnerIds = listOf(PERSONAL_OWNER_ID)
        )
        securityManager.rememberLastEntryDefaults(walletId = wallet.id, currencyCode = resolvedWalletCurrency)

        if (openingPersonalAmount > BigDecimal.ZERO) {
            repository.postOpeningBalance(
                ownerId = PERSONAL_OWNER_ID,
                companyId = null,
                walletId = wallet.id,
                fundingSourceType = FundingSourceType.PERSONAL_CASH,
                amount = openingPersonalAmount,
                currencyCode = resolvedWalletCurrency,
                description = "الرصيد الشخصي الافتتاحي"
            )
        }
        if (companyName.isNotBlank()) {
            val resolvedCompCurrency = companyCurrency.ifBlank { resolvedWalletCurrency }
            val comp = repository.createCompany(
                name = companyName,
                shortCode = companyName.take(3).uppercase(),
                baseCurrency = resolvedCompCurrency,
                accountantName = accountantName,
                accountantWhatsapp = accountantWhatsapp,
                openingAdvanceBalance = openingAdvance,
                openingWalletId = if (resolvedCompCurrency.equals(resolvedWalletCurrency, ignoreCase = true)) wallet.id else null
            )
            securityManager.rememberLastEntryDefaults(companyId = comp.id)
        }
        securityManager.completeOnboarding()
    }

    private data class CoreBundle(
        val prefs: AppPreferencesState,
        val owners: List<OwnerEntity>,
        val companies: List<CompanyEntity>,
        val wallets: List<WalletEntity>,
        val walletOwners: List<WalletAllowedOwnerEntity>
    )
    private data class LedgerBundle(
        val txs: List<FinancialTransactionEntity>,
        val lines: List<JournalLineEntity>,
        val currencies: List<CurrencyEntity>,
        val rates: List<ExchangeRateEntity>,
        val fiscalYears: List<FiscalYearEntity>
    )
    private data class ProfBundle(
        val customers: List<CustomerEntity>,
        val links: List<CompanyCustomerLinkEntity>,
        val advances: List<AdvanceEntity>,
        val collections: List<CollectionEntity>,
        val companyExpenses: List<CompanyExpenseEntity>
    )
    private data class ProfBundle2(
        val splits: List<ExpenseFundingSplitEntity>,
        val handovers: List<HandoverEntity>,
        val settlements: List<SettlementEntity>,
        val categories: List<PersonalCategoryEntity>,
        val obligations: List<RecurringObligationEntity>
    )
    private data class WealthBundle(
        val budgets: List<BudgetEntity>,
        val goals: List<SavingGoalEntity>,
        val projects: List<ProjectEntity>,
        val lots: List<GoldLotEntity>,
        val disposals: List<GoldDisposalEntity>
    )
    private data class SystemBundle(
        val goldPrices: List<GoldPriceEntity>,
        val debts: List<DebtEntity>,
        val reconciliations: List<ReconciliationEntity>,
        val dailyClosings: List<DailyClosingEntity>,
        val reports: List<ReportSnapshotEntity>
    )
    private data class ExtraBundle(
        val yearClosings: List<YearClosingEntity>,
        val auditLogs: List<AuditLogEntity>,
        val backups: List<BackupHistoryEntity>,
        val favorites: List<FavoriteTemplateEntity>,
        val debtPayments: List<DebtPaymentEntity>
    )
    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    class Factory(
        private val repo: HesabatiRepository,
        private val security: SecurityManager,
        private val backup: BackupEngine
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = HesabatiViewModel(repo, security, backup) as T
    }
}
