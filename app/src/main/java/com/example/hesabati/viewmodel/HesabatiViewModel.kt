package com.example.hesabati.viewmodel

import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.accounting.ExchangeRateResolver
import com.example.hesabati.core.accounting.FinancialIntegrityChecker
import com.example.hesabati.core.accounting.JournalValidator
import com.example.hesabati.core.accounting.LedgerBalanceCalculator
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.backup.BackupEngine
import com.example.hesabati.core.backup.BackupException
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

sealed class OperationState {
    data object Idle : OperationState()
    data class Loading(val label: String = "جاري الحفظ...") : OperationState()
    data class Success(val message: String) : OperationState()
    data class ValidationError(val message: String) : OperationState()
    data class AccountingError(val message: String) : OperationState()
    data class DatabaseError(val message: String) : OperationState()
    data class BackupError(val message: String) : OperationState()
}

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

data class WalletSourceBalanceKey(
    val walletId: String,
    val ownerId: String,
    val sourceType: FundingSourceType,
    val currencyCode: String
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
    val lastSettlementDate: String?,
    val intercompanyReceivable: BigDecimal = BigDecimal.ZERO,
    val intercompanyPayable: BigDecimal = BigDecimal.ZERO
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
    val isLocked: Boolean = true, // Fail-closed until prefs are loaded and verified
    val activeFiscalYear: FiscalYearEntity? = null,
    val fiscalYears: List<FiscalYearEntity> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val companies: List<CompanyEntity> = emptyList(),
    val companyDashboards: List<CompanyDashboardUi> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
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
    val intercompanyFinancings: List<IntercompanyFinancingEntity> = emptyList(),
    val intercompanySettlements: List<IntercompanySettlementEntity> = emptyList(),
    val categories: List<PersonalCategoryEntity> = emptyList(),
    val obligations: List<RecurringObligationEntity> = emptyList(),
    val budgets: List<BudgetProgressUi> = emptyList(),
    val savingGoals: List<SavingGoalEntity> = emptyList(),
    val projects: List<ProjectEntity> = emptyList(),
    val projectSpendByCurrency: Map<String, Map<String, BigDecimal>> = emptyMap(),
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
    val functionalTrialBalanceRows: List<ReportingEngine.FunctionalTrialBalanceRow> = emptyList(),
    val originalCurrencyBalanceRows: List<ReportingEngine.OriginalCurrencyBalanceRow> = emptyList(),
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
    val isValuationComplete: Boolean = true,
    val unconvertedBalances: Map<String, BigDecimal> = emptyMap(),
    val missingRateCurrencies: List<String> = emptyList(),
    val personalCashByCurrency: Map<String, BigDecimal> = emptyMap(),
    val savingsAllocatedByCurrency: Map<String, BigDecimal> = emptyMap(),
    val personalReceivablesFromCompaniesByCurrency: Map<String, BigDecimal> = emptyMap(),
    val expensesByCategoryThisMonth: Map<String, BigDecimal> = emptyMap(),
    val insights: List<FinancialInsightsEngine.FinancialInsight> = emptyList(),
    val savedDraft: TransactionEntryDraft? = null,
    val operationState: OperationState = OperationState.Idle,
    val integrityReport: FinancialIntegrityChecker.IntegrityReport? = null,
    val integrityConflicts: List<IntegrityConflictEntity> = emptyList(),
    val isRunningIntegrityCheck: Boolean = false,
    val inFlightOperationKeys: Set<String> = emptySet(),
    val snackbarMessage: String? = null
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal {
        return walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
    }
}

class HesabatiViewModel(
    val repository: HesabatiRepository,
    val securityManager: SecurityManager,
    val backupEngine: BackupEngine
) : ViewModel() {

    private val _snackbar = MutableStateFlow<String?>(null)
    private val _isUnlockedSession = MutableStateFlow(false)
    private val _operationState = MutableStateFlow<OperationState>(OperationState.Idle)
    private val _integrityReport = MutableStateFlow<FinancialIntegrityChecker.IntegrityReport?>(null)
    private val _isRunningIntegrityCheck = MutableStateFlow(false)
    // FIX 47: Atomic Single-Flight Operation Guard (synchronously checked BEFORE launching coroutine)
    private val activeOperationKeysLock = Any()
    private val activeOperationKeys = mutableSetOf<String>()
    private val _inFlightOperationKeys = MutableStateFlow<Set<String>>(emptySet())
    private val draftMutex = Mutex()
    private var draftOperationJob: Job? = null

    fun isOperationInFlight(operationKey: String): Boolean =
        synchronized(activeOperationKeysLock) { operationKey in activeOperationKeys }

    private val coreBundle = combine(
        securityManager.preferencesFlow,
        repository.owners,
        repository.companies,
        repository.wallets,
        repository.walletAllowedOwners
    ) { prefs, owners, companies, wallets, walletOwners ->
        CoreBundle(prefs, owners, companies, wallets, walletOwners)
    }.distinctUntilChanged()

    private val ledgerBundle = combine(
        repository.transactions,
        repository.postedJournalLines,
        repository.currencies,
        repository.exchangeRates,
        repository.fiscalYears
    ) { txs, lines, currencies, rates, fys ->
        LedgerBundle(txs, lines, currencies, rates, fys)
    }.distinctUntilChanged()

    private val profBundle = combine(
        repository.customers,
        repository.companyCustomerLinks,
        repository.advances,
        repository.collections,
        repository.companyExpenses
    ) { customers, links, advances, collections, compExpenses ->
        ProfBundle(customers, links, advances, collections, compExpenses)
    }.distinctUntilChanged()

    private val profBundle2 = combine(
        repository.expenseSplits,
        repository.handovers,
        repository.settlements,
        repository.categories,
        repository.obligations
    ) { splits, handovers, settlements, cats, obs ->
        ProfBundle2(splits, handovers, settlements, cats, obs)
    }.distinctUntilChanged()

    private val wealthBundle = combine(
        repository.budgets,
        repository.savingGoals,
        repository.projects,
        repository.goldLots,
        repository.goldDisposals
    ) { budgets, goals, projects, lots, disposals ->
        WealthBundle(budgets, goals, projects, lots, disposals)
    }.distinctUntilChanged()

    private val systemBundle = combine(
        repository.goldPrices,
        repository.debts,
        repository.reconciliations,
        repository.dailyClosings,
        repository.reportSnapshots
    ) { goldPrices, debts, recs, dailyClosings, reports ->
        SystemBundle(goldPrices, debts, recs, dailyClosings, reports)
    }.distinctUntilChanged()

    private val extraBundle = combine(
        repository.yearClosings,
        repository.auditLogs,
        repository.backupHistory,
        repository.favoriteTemplates,
        combine(
            repository.debtPayments,
            repository.intercompanyFinancings,
            repository.intercompanySettlements
        ) { dp, icf, ics -> Triple(dp, icf, ics) }
    ) { ycs, logs, backups, favs, extraTriple ->
        ExtraBundle(ycs, logs, backups, favs, extraTriple.first, extraTriple.second, extraTriple.third)
    }.distinctUntilChanged()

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
        .distinctUntilChanged()

    private val transientStateFlow = combine(
        combine(_snackbar, _isUnlockedSession, _operationState) { snackbar, unlocked, opState ->
            Triple(snackbar, unlocked, opState)
        },
        combine(_integrityReport, _isRunningIntegrityCheck, _inFlightOperationKeys, repository.integrityConflicts) { report, running, inFlight, conflicts ->
            Quad(report, running, inFlight, conflicts)
        }
    ) { a, b ->
        TransientUiState(
            snackbar = a.first,
            unlocked = a.second,
            operationState = a.third,
            integrityReport = b.first,
            isRunningIntegrityCheck = b.second,
            inFlightOperationKeys = b.third,
            integrityConflicts = b.fourth
        )
    }.distinctUntilChanged()

    // Fast outer combine: snackbar, unlock, operation state, and integrity checks NEVER trigger full ledger recomputation
    val uiState: StateFlow<HesabatiUiState> = combine(
        computedStateFlow,
        transientStateFlow
    ) { base, transient ->
        base.copy(
            isLocked = base.prefs.pinEnabled && !transient.unlocked,
            operationState = transient.operationState,
            integrityReport = transient.integrityReport,
            integrityConflicts = transient.integrityConflicts,
            isRunningIntegrityCheck = transient.isRunningIntegrityCheck,
            inFlightOperationKeys = transient.inFlightOperationKeys,
            snackbarMessage = transient.snackbar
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
        val evalCur = core.prefs.evaluationCurrency.uppercase()
        val draftLines = ledger.lines.map { it.toDraft() }
        val ownerMap = core.owners.associate { it.id to it.name }
        val walletBalancesByOwner = LedgerBalanceCalculator.computeWalletBalancesByOwner(draftLines)
        val allowedByWallet = core.walletOwners.groupBy { it.walletId }.mapValues { e -> e.value.map { it.ownerId }.toSet() }

        // Precompute exact wallet+owner+source+currency balances for fast UI display
        val walletSourceBalances = mutableMapOf<WalletSourceBalanceKey, BigDecimal>()
        for (l in draftLines) {
            if (l.accountRole == AccountRole.CASH && l.walletId != null && l.fundingSourceType != null) {
                val k = WalletSourceBalanceKey(l.walletId, l.ownerId, l.fundingSourceType, l.currencyCode.uppercase())
                walletSourceBalances[k] = (walletSourceBalances[k] ?: BigDecimal.ZERO).add(l.debit).subtract(l.credit)
            }
        }

        // Track valuation completeness across ALL conversions via ExchangeRateResolver
        val valuationResults = mutableListOf<ExchangeRateResolver.ValuationResult>()
        fun evalMap(byCurrency: Map<String, BigDecimal>): BigDecimal {
            val res = ExchangeRateResolver.evaluateBalances(byCurrency, evalCur, ledger.rates)
            valuationResults += res
            return res.convertedTotal
        }
        fun evalSingle(amount: BigDecimal, currency: String): BigDecimal {
            if (amount.compareTo(BigDecimal.ZERO) == 0) return BigDecimal.ZERO
            return evalMap(mapOf(currency.uppercase() to amount))
        }

        // Hybrid Wallets: strictly derived from owner slices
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
        val personalCashByCur = linkedMapOf<String, BigDecimal>()
        val companyCashByCur = linkedMapOf<String, BigDecimal>()
        walletBalancesByOwner.forEach { (key, bal) ->
            if (bal.compareTo(BigDecimal.ZERO) == 0) return@forEach
            val cur = key.currencyCode.uppercase()
            if (key.ownerId == PERSONAL_OWNER_ID) {
                personalCashByCur[cur] = (personalCashByCur[cur] ?: BigDecimal.ZERO).add(bal)
            } else {
                companyCashByCur[cur] = (companyCashByCur[cur] ?: BigDecimal.ZERO).add(bal)
            }
        }
        val personalCashEval = evalMap(personalCashByCur)
        val totalCompanyCashEval = evalMap(companyCashByCur)

        // Exclude reversed operational mirror rows
        val reversedTxIds = ledger.txs.filter { it.status == TransactionStatus.REVERSED }.map { it.id }.toSet()
        val activeAdvances = prof.advances.filter { it.transactionId !in reversedTxIds }
        val activeCollections = prof.collections.filter { it.transactionId !in reversedTxIds }
        val activeCompanyExpenses = prof.companyExpenses.filter { it.transactionId !in reversedTxIds }
        val activeCompanyExpenseIds = activeCompanyExpenses.map { it.id }.toSet()
        val activeExpenseSplits = prof2.splits.filter { it.companyExpenseId in activeCompanyExpenseIds }
        val activeHandovers = prof2.handovers.filter { it.transactionId !in reversedTxIds }
        val activeSettlements = prof2.settlements.filter { !it.isReversed && (it.transactionId == null || it.transactionId !in reversedTxIds) }
        val activeIntercompanyFinancings = extra.intercompanyFinancings.filter { !it.isReversed }
        val activeIntercompanySettlements = extra.intercompanySettlements.filter { !it.isReversed }

        // Per-Company Dashboards
        val companyDashboards = core.companies.map { comp ->
            val cur = comp.baseCurrencyCode.uppercase()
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
            val icReceivable = LedgerBalanceCalculator.computeAccountBalance(AccountRole.INTERCOMPANY_RECEIVABLE, comp.ownerId, cur, draftLines)
            val icPayable = LedgerBalanceCalculator.computeAccountBalance(AccountRole.INTERCOMPANY_PAYABLE, comp.ownerId, cur, draftLines)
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
                lastSettlementDate = compSets.firstOrNull()?.let { ReportingEngine.formatDateArabic(it.approvalDateEpochMs) },
                intercompanyReceivable = icReceivable,
                intercompanyPayable = icPayable
            )
        }

        val pendingSettlementsByCur = linkedMapOf<String, BigDecimal>()
        activeCompanyExpenses.forEach { e ->
            if (e.unapprovedAmount > BigDecimal.ZERO) {
                val cur = e.currencyCode.uppercase()
                pendingSettlementsByCur[cur] = (pendingSettlementsByCur[cur] ?: BigDecimal.ZERO).add(e.unapprovedAmount)
            }
        }
        val totalPendingSettlementsEval = evalMap(pendingSettlementsByCur)

        // Savings Allocated per currency & in eval currency
        val savingsByCur = linkedMapOf<String, BigDecimal>()
        wealth.goals.forEach { g ->
            if (g.allocatedAmount > BigDecimal.ZERO) {
                val cur = g.currencyCode.uppercase()
                savingsByCur[cur] = (savingsByCur[cur] ?: BigDecimal.ZERO).add(g.allocatedAmount)
            }
        }
        val totalSavingsEval = evalMap(savingsByCur)
        val availableToSpendEval = personalCashEval.subtract(totalSavingsEval).max(BigDecimal.ZERO)

        // Gold Portfolio Summary (uses remainingBookCost & remainingNonGoldWeightGrams!)
        val latestGoldPrice = sys.goldPrices.firstOrNull { it.currencyCode.equals(evalCur, true) }?.pricePer24kGram
        val realizedGoldByCur = linkedMapOf<String, BigDecimal>()
        wealth.disposals.forEach { d ->
            val cur = d.currencyCode.uppercase()
            realizedGoldByCur[cur] = (realizedGoldByCur[cur] ?: BigDecimal.ZERO).add(d.realizedProfitLoss)
        }
        val realizedGoldEval = evalMap(realizedGoldByCur)

        val goldSummary = GoldValuationEngine.summarizePortfolio(
            lots = wealth.lots.map {
                val evalBookCost = evalSingle(it.remainingBookCost, it.currencyCode)
                val evalTotalAcq = evalSingle(it.totalAcquisitionCost, it.currencyCode)
                GoldValuationEngine.GoldLotInput(
                    id = it.id,
                    acquiredAtEpochMs = it.acquiredAtEpochMs,
                    karat = it.karat,
                    remainingGrossWeightGrams = it.remainingGrossWeightGrams,
                    nonGoldWeightGrams = it.nonGoldWeightGrams,
                    remainingNonGoldWeightGrams = it.remainingNonGoldWeightGrams,
                    totalAcquisitionCost = evalTotalAcq,
                    remainingBookCost = evalBookCost,
                    originalGrossWeightGrams = it.originalGrossWeightGrams,
                    currencyCode = evalCur,
                    isDivisible = it.isDivisible
                )
            },
            manualPricePer24kGram = latestGoldPrice,
            realizedProfitLoss = realizedGoldEval
        )
        val goldAssetValueEval = goldSummary.estimatedMarketValue ?: goldSummary.totalCostBasis

        // FIX 40: Derive Personal Receivables & Liabilities strictly from the Double-Entry Ledger!
        // Includes historical legacy company-typed debts that were posted into personal ledger accounts
        // (LOAN_RECEIVABLE / DEBT_PAYABLE) without ever double-counting DebtEntity + Ledger balances.
        val compReceivablesByCur = linkedMapOf<String, BigDecimal>()
        val loanReceivablesByCur = linkedMapOf<String, BigDecimal>()
        val debtPayablesByCur = linkedMapOf<String, BigDecimal>()

        for (l in draftLines) {
            val cur = l.currencyCode.uppercase()
            when (l.accountRole) {
                AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY -> {
                    compReceivablesByCur[cur] = (compReceivablesByCur[cur] ?: BigDecimal.ZERO)
                        .add(l.debit).subtract(l.credit)
                }
                AccountRole.LOAN_RECEIVABLE -> {
                    if (l.ownerId == PERSONAL_OWNER_ID) {
                        loanReceivablesByCur[cur] = (loanReceivablesByCur[cur] ?: BigDecimal.ZERO)
                            .add(l.debit).subtract(l.credit)
                    }
                }
                AccountRole.DEBT_PAYABLE -> {
                    if (l.ownerId == PERSONAL_OWNER_ID) {
                        debtPayablesByCur[cur] = (debtPayablesByCur[cur] ?: BigDecimal.ZERO)
                            .add(l.credit).subtract(l.debit)
                    }
                }
                else -> Unit
            }
        }
        val positiveCompReceivablesByCur = compReceivablesByCur.filterValues { it > BigDecimal.ZERO }
        val positiveLoanReceivablesByCur = loanReceivablesByCur.filterValues { it > BigDecimal.ZERO }
        val totalReceivablesByCur = linkedMapOf<String, BigDecimal>()
        positiveLoanReceivablesByCur.forEach { (cur, amt) ->
            totalReceivablesByCur[cur] = (totalReceivablesByCur[cur] ?: BigDecimal.ZERO).add(amt)
        }
        positiveCompReceivablesByCur.forEach { (cur, amt) ->
            totalReceivablesByCur[cur] = (totalReceivablesByCur[cur] ?: BigDecimal.ZERO).add(amt)
        }
        val receivablesEval = evalMap(totalReceivablesByCur)

        val liabilitiesByCur = debtPayablesByCur.filterValues { it > BigDecimal.ZERO }
        val liabilitiesEval = evalMap(liabilitiesByCur)

        val netWorthEval = personalCashEval.add(goldAssetValueEval).add(receivablesEval).subtract(liabilitiesEval)

        // Ledger-derived Project Spending per Currency (Phase 06 #25 — excludes reversed transactions!)
        val projectSpendMap = mutableMapOf<String, MutableMap<String, BigDecimal>>()
        ledger.txs.filter { it.status == TransactionStatus.POSTED && !it.projectId.isNullOrBlank() }.forEach { tx ->
            val pid = tx.projectId!!
            val cur = tx.currencyCode.uppercase()
            val perCur = projectSpendMap.getOrPut(pid) { linkedMapOf() }
            perCur[cur] = (perCur[cur] ?: BigDecimal.ZERO).add(tx.amount)
        }

        // Monthly & Today Personal Income / Expense + Budgets
        val nowDate = LocalDate.now()
        val monthKey = nowDate.format(DateTimeFormatter.ofPattern("yyyy-MM"))
        val todayKey = nowDate.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val startOfMonthMs = nowDate.withDayOfMonth(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val startOfTodayMs = nowDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

        val monthIncByCur = linkedMapOf<String, BigDecimal>()
        val monthExpByCur = linkedMapOf<String, BigDecimal>()
        val todayIncByCur = linkedMapOf<String, BigDecimal>()
        val todayExpByCur = linkedMapOf<String, BigDecimal>()
        var todayCols = 0
        val expByCatName = linkedMapOf<String, BigDecimal>()
        val expByCatIdAndCur = mutableMapOf<Pair<String, String>, BigDecimal>()
        val catNames = prof2.categories.associate { it.id to it.nameAr }

        ledger.txs.filter { it.status == TransactionStatus.POSTED }.forEach { tx ->
            if (tx.transactionDateEpochMs >= startOfMonthMs) {
                val cur = tx.currencyCode.uppercase()
                when (tx.transactionType) {
                    TransactionType.SALARY, TransactionType.BONUS, TransactionType.PERSONAL_INCOME -> {
                        monthIncByCur[cur] = (monthIncByCur[cur] ?: BigDecimal.ZERO).add(tx.amount)
                        if (tx.transactionDateEpochMs >= startOfTodayMs) {
                            todayIncByCur[cur] = (todayIncByCur[cur] ?: BigDecimal.ZERO).add(tx.amount)
                        }
                    }
                    TransactionType.PERSONAL_EXPENSE -> {
                        monthExpByCur[cur] = (monthExpByCur[cur] ?: BigDecimal.ZERO).add(tx.amount)
                        if (tx.transactionDateEpochMs >= startOfTodayMs) {
                            todayExpByCur[cur] = (todayExpByCur[cur] ?: BigDecimal.ZERO).add(tx.amount)
                        }
                        val v = evalSingle(tx.amount, cur)
                        val cName = catNames[tx.categoryId] ?: "مصاريف أخرى"
                        expByCatName[cName] = (expByCatName[cName] ?: BigDecimal.ZERO).add(v)
                        val catKey = (tx.categoryId ?: "cat_other") to cur
                        expByCatIdAndCur[catKey] = (expByCatIdAndCur[catKey] ?: BigDecimal.ZERO).add(tx.amount)
                    }
                    TransactionType.CUSTOMER_COLLECTION -> {
                        if (tx.transactionDateEpochMs >= startOfTodayMs) todayCols++
                    }
                    else -> Unit
                }
            }
        }
        val monthInc = evalMap(monthIncByCur)
        val monthExp = evalMap(monthExpByCur)
        val todayInc = evalMap(todayIncByCur)
        val todayExp = evalMap(todayExpByCur)

        val budgetUis = wealth.budgets.map { b ->
            val spent = if (b.monthKey == monthKey) expByCatIdAndCur[b.categoryId to b.currencyCode.uppercase()] ?: BigDecimal.ZERO else BigDecimal.ZERO
            val rem = b.allocatedAmount.subtract(spent)
            val ratio = if (b.allocatedAmount > BigDecimal.ZERO) {
                spent.divide(b.allocatedAmount, 4, RoundingMode.HALF_UP).toFloat().coerceAtLeast(0f)
            } else 0f
            BudgetProgressUi(b, spent, rem, ratio, spent > b.allocatedAmount)
        }

        // Aggregate valuation completeness
        val combinedCompleteness = ExchangeRateResolver.combineCompleteness(evalCur, valuationResults)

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
                upcomingDebtsWithin7Days = sys.debts.count { !it.isReversed && it.status != DebtStatus.PAID && it.dueDateEpochMs != null && it.dueDateEpochMs <= sevenDaysAhead },
                hasClosedToday = sys.dailyClosings.any { it.closingDateKey == todayKey && it.isFinalized },
                daysSinceLastBackup = daysSinceBackup,
                missingExchangeRateCurrencies = combinedCompleteness.missingCurrencies,
                openReconciliationVariances = sys.reconciliations.count { !it.isSettled && it.variance.compareTo(BigDecimal.ZERO) != 0 }
            )
        )

        val functionalTrialBalance = ReportingEngine.buildFunctionalTrialBalance(draftLines, ownerMap)
        val originalCurrencyBalances = ReportingEngine.buildOriginalCurrencyBalances(draftLines, ownerMap)
        val balanced = JournalValidator.isTrialBalanceBalanced(draftLines)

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
            walletSourceBalances = walletSourceBalances,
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
            intercompanyFinancings = activeIntercompanyFinancings,
            intercompanySettlements = activeIntercompanySettlements,
            categories = prof2.categories,
            obligations = prof2.obligations,
            budgets = budgetUis,
            savingGoals = wealth.goals,
            projects = wealth.projects,
            projectSpendByCurrency = projectSpendMap,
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
            trialBalanceRows = functionalTrialBalance.map {
                ReportingEngine.TrialBalanceRow(
                    accountRole = it.accountRole,
                    ownerName = it.ownerName,
                    currencyCode = it.functionalCurrencyCode,
                    totalDebit = it.totalFunctionalDebit,
                    totalCredit = it.totalFunctionalCredit
                )
            },
            functionalTrialBalanceRows = functionalTrialBalance,
            originalCurrencyBalanceRows = originalCurrencyBalances,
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
            isValuationComplete = combinedCompleteness.isComplete,
            unconvertedBalances = combinedCompleteness.unconvertedBalances,
            missingRateCurrencies = combinedCompleteness.missingCurrencies,
            personalCashByCurrency = personalCashByCur,
            savingsAllocatedByCurrency = savingsByCur,
            personalReceivablesFromCompaniesByCurrency = positiveCompReceivablesByCur,
            expensesByCategoryThisMonth = expByCatName,
            insights = insights,
            savedDraft = TransactionEntryDraft.decode(core.prefs.savedTransactionDraftRaw),
            snackbarMessage = null
        )
    }

    // ======================== USER ACTIONS ========================

    fun clearSnackbar() { _snackbar.value = null }
    fun clearOperationState() { _operationState.value = OperationState.Idle }
    fun showMessage(msg: String) { _snackbar.value = msg }
    fun unlockSession() { _isUnlockedSession.value = true }
    fun lockSession() { _isUnlockedSession.value = false }

    /**
     * FIX 47: Typed, cancellation-safe async executor with an atomic Single-Flight Operation Guard.
     * Reserves [operationKey] synchronously BEFORE launching the coroutine so concurrent/double-tap
     * submissions for the same key are rejected without starting a duplicate coroutine or mutating
     * the first operation's state. Always releases the reservation inside `finally`.
     */
    fun runSafely(
        successMsg: String? = null,
        loadingLabel: String = "جاري الحفظ...",
        operationKey: String? = null,
        onResult: ((Result<Unit>) -> Unit)? = null,
        block: suspend () -> Unit
    ) {
        if (operationKey != null) {
            val acquired = synchronized(activeOperationKeysLock) {
                if (operationKey in activeOperationKeys) {
                    false
                } else {
                    activeOperationKeys.add(operationKey)
                    _inFlightOperationKeys.value = activeOperationKeys.toSet()
                    true
                }
            }
            if (!acquired) return
        }

        viewModelScope.launch(Dispatchers.IO) {
            _operationState.value = OperationState.Loading(loadingLabel)
            try {
                block()
                if (successMsg != null) {
                    _operationState.value = OperationState.Success(successMsg)
                    _snackbar.value = successMsg
                } else {
                    _operationState.value = OperationState.Idle
                }
                if (onResult != null) {
                    withContext(Dispatchers.Main) { onResult(Result.success(Unit)) }
                }
            } catch (ce: CancellationException) {
                _operationState.value = OperationState.Idle
                throw ce
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "حدث خطأ غير متوقع"
                _operationState.value = when (e) {
                    is IllegalArgumentException -> OperationState.ValidationError(msg)
                    is AccountingException -> OperationState.AccountingError(msg)
                    is BackupException -> OperationState.BackupError(msg)
                    is StaleDatabaseGenerationException -> OperationState.DatabaseError(msg)
                    is SQLiteException -> OperationState.DatabaseError("خطأ في قاعدة البيانات المحلية: $msg")
                    else -> OperationState.DatabaseError(msg)
                }
                _snackbar.value = msg
                if (onResult != null) {
                    withContext(Dispatchers.Main) { onResult(Result.failure(e)) }
                }
            } finally {
                if (operationKey != null) {
                    synchronized(activeOperationKeysLock) {
                        activeOperationKeys.remove(operationKey)
                        _inFlightOperationKeys.value = activeOperationKeys.toSet()
                    }
                }
            }
        }
    }

    fun runFinancialIntegrityCheck() {
        val opKey = "integrity_audit"
        val acquired = synchronized(activeOperationKeysLock) {
            if (opKey in activeOperationKeys) false
            else {
                activeOperationKeys.add(opKey)
                _inFlightOperationKeys.value = activeOperationKeys.toSet()
                true
            }
        }
        if (!acquired) return

        viewModelScope.launch(Dispatchers.IO) {
            _isRunningIntegrityCheck.value = true
            try {
                val report = repository.runIntegrityAudit()
                _integrityReport.value = report
                _snackbar.value = when (report.status) {
                    FinancialIntegrityChecker.AuditStatus.HEALTHY ->
                        "فحص السلامة: جميع القواعد المحاسبية سليمة (${report.passedChecks}/${report.executedChecks})"
                    FinancialIntegrityChecker.AuditStatus.HEALTHY_WITH_WARNINGS ->
                        "فحص السلامة: سليم مع ${report.warningCount} تحذير يتطلب المراجعة (${report.passedChecks}/${report.executedChecks})"
                    FinancialIntegrityChecker.AuditStatus.CRITICAL_ERRORS ->
                        "فحص السلامة: تم اكتشاف ${report.criticalCount} مشكلة حرجة و ${report.warningCount} تنبيه"
                    FinancialIntegrityChecker.AuditStatus.INCOMPLETE_AUDIT ->
                        "فحص السلامة غير مكتمل — تعذر التحقق من جميع القواعد المحاسبية"
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _snackbar.value = e.message ?: "تعذر إتمام فحص سلامة البيانات"
            } finally {
                _isRunningIntegrityCheck.value = false
                synchronized(activeOperationKeysLock) {
                    activeOperationKeys.remove(opKey)
                    _inFlightOperationKeys.value = activeOperationKeys.toSet()
                }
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
    fun setDailyBackupEnabled(enabled: Boolean) = runSafely { securityManager.setDailyBackupEnabled(enabled) }

    fun setPin(pin: String, currentPinIfEnabled: String? = null, onResult: ((Result<Unit>) -> Unit)? = null) = runSafely(
        successMsg = "تم حفظ رمز الحماية بنجاح",
        onResult = onResult
    ) {
        securityManager.setPin(pin, currentPinIfEnabled)
        _isUnlockedSession.value = true
    }

    fun disablePin(currentPin: String, onResult: ((SecurityManager.PinVerifyResult) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = securityManager.disablePin(currentPin)
            when (res) {
                is SecurityManager.PinVerifyResult.Success -> _snackbar.value = "تم إلغاء رمز الحماية بنجاح"
                is SecurityManager.PinVerifyResult.Failed -> _snackbar.value = "رمز الحماية الحالي غير صحيح (المتبقي ${res.remainingAttempts} محاولات)"
                is SecurityManager.PinVerifyResult.LockedOut -> _snackbar.value = "الحساب مقفل مؤقتاً لمدة ${res.secondsRemaining} ثانية"
                is SecurityManager.PinVerifyResult.CorruptedConfig -> _snackbar.value = res.message
            }
            if (onResult != null) {
                withContext(Dispatchers.Main) { onResult(res) }
            }
        }
    }

    fun changePin(currentPin: String, newPin: String, onResult: ((SecurityManager.PinVerifyResult) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = securityManager.changePin(currentPin, newPin)
                when (res) {
                    is SecurityManager.PinVerifyResult.Success -> _snackbar.value = "تم تغيير رمز الحماية بنجاح"
                    is SecurityManager.PinVerifyResult.Failed -> _snackbar.value = "رمز الحماية الحالي غير صحيح (المتبقي ${res.remainingAttempts} محاولات)"
                    is SecurityManager.PinVerifyResult.LockedOut -> _snackbar.value = "الحساب مقفل مؤقتاً لمدة ${res.secondsRemaining} ثانية"
                    is SecurityManager.PinVerifyResult.CorruptedConfig -> _snackbar.value = res.message
                }
                if (onResult != null) {
                    withContext(Dispatchers.Main) { onResult(res) }
                }
            } catch (e: Exception) {
                _snackbar.value = e.message ?: "تعذر تغيير رمز الحماية"
            }
        }
    }

    fun setAutoBackupPassphrase(passphrase: String, onResult: ((Result<Unit>) -> Unit)? = null) = runSafely(
        successMsg = "تم حفظ عبارة النسخ الاحتياطي التلقائي بأمان",
        onResult = onResult
    ) {
        securityManager.setAutoBackupPassphrase(passphrase)
    }

    fun clearAutoBackupPassphrase() = runSafely("تم مسح عبارة النسخ الاحتياطي التلقائي") {
        securityManager.clearAutoBackupPassphrase()
    }

    fun setBackupSafUri(uri: String?) = runSafely(
        if (uri != null) "تم ربط مجلد التصدير الخارجي للنسخ الاحتياطي التلقائي" else "تم إلغاء ربط مجلد التصدير الخارجي"
    ) {
        securityManager.setBackupSafUri(uri)
        securityManager.setBackupSafLastError(null)
    }

    fun closeFiscalYearWithBackup(
        fiscalYearId: String,
        fiscalYearLabel: String,
        recoveryPassphrase: String,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) = runSafely(
        successMsg = "تم إنشاء النسخة الموثّقة وإغلاق $fiscalYearLabel وفتح السنة المالية الجديدة بنجاح",
        loadingLabel = "جاري التدقيق والنسخ الاحتياطي وإغلاق السنة...",
        operationKey = "close_fy_$fiscalYearId",
        onResult = onResult
    ) {
        repository.closeFiscalYearWithBackup(
            fiscalYearId = fiscalYearId,
            recoveryPassphrase = recoveryPassphrase,
            backupEngine = backupEngine
        )
    }

    fun reverseIntercompanyApproval(
        settlementId: String,
        reason: String,
        idempotencyKey: String,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) = runSafely(
        successMsg = "تم إلغاء اعتماد التمويل بين الشركات وتحديث الرصيد غير المعتمد بنجاح",
        operationKey = "rev_ic_app_$idempotencyKey",
        onResult = onResult
    ) {
        repository.reverseIntercompanyApproval(
            settlementId = settlementId,
            reason = reason,
            idempotencyKey = idempotencyKey
        )
    }

    fun reversePersonalExpenseApproval(
        settlementId: String,
        reason: String,
        idempotencyKey: String,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) = runSafely(
        successMsg = "تم إلغاء الاعتماد المحاسبي للمصروف الشخصي بنجاح",
        operationKey = "rev_pers_app_$idempotencyKey",
        onResult = onResult
    ) {
        repository.reversePersonalExpenseApproval(
            settlementId = settlementId,
            reason = reason,
            idempotencyKey = idempotencyKey
        )
    }

    fun restoreBackupFromUri(uri: Uri, passphrase: String, onRestored: () -> Unit) = runSafely(
        successMsg = "تم استعادة النسخة الاحتياطية والتحقق من سلامتها بنجاح",
        loadingLabel = "جاري فحص واستعادة النسخة الاحتياطية...",
        operationKey = "restore_backup",
        onResult = { res -> if (res.isSuccess) onRestored() }
    ) {
        backupEngine.restoreFromUri(uri, passphrase)
    }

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
                } catch (ce: CancellationException) {
                    throw ce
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
                } catch (ce: CancellationException) {
                    throw ce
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

    private data class TransientUiState(
        val snackbar: String?,
        val unlocked: Boolean,
        val operationState: OperationState,
        val integrityReport: FinancialIntegrityChecker.IntegrityReport?,
        val isRunningIntegrityCheck: Boolean,
        val inFlightOperationKeys: Set<String>,
        val integrityConflicts: List<IntegrityConflictEntity>
    )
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
        val debtPayments: List<DebtPaymentEntity>,
        val intercompanyFinancings: List<IntercompanyFinancingEntity>,
        val intercompanySettlements: List<IntercompanySettlementEntity>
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
