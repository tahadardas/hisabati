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
import com.example.hesabati.core.accounting.LedgerBalanceIndex
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.backup.BackupEngine
import com.example.hesabati.core.backup.BackupException
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.core.security.AppPreferencesState
import com.example.hesabati.core.security.AppearancePreferencesState
import com.example.hesabati.core.security.BackupPreferencesState
import com.example.hesabati.core.security.DraftPreferencesState
import com.example.hesabati.core.security.FinancialPreferencesState
import com.example.hesabati.core.security.SecurityManager
import com.example.hesabati.core.security.SecurityPreferencesState
import com.example.hesabati.core.smart.FinancialInsightsEngine
import com.example.hesabati.core.smart.GoldValuationEngine
import com.example.hesabati.core.smart.PreIndexedDescriptionCorpus
import com.example.hesabati.core.smart.PreIndexedTextCorpus
import com.example.hesabati.core.smart.SmartInputLearningEngine
import com.example.hesabati.core.smart.TransactionEntryDraft
import com.example.hesabati.data.HesabatiRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicLong

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class HesabatiViewModel(
    val repository: HesabatiRepository,
    val securityManager: SecurityManager,
    val backupEngine: BackupEngine
) : ViewModel() {

    // ======================== INSTRUMENTATION COUNTERS (GROUP F) ========================
    val ledgerIndexRecomputeCount = AtomicLong(0L)
    val valuationRecomputeCount = AtomicLong(0L)
    val draftPersistCount = AtomicLong(0L)
    val transactionSearchQueryCount = AtomicLong(0L)

    // ======================== TRANSIENT & OPERATION STATES ========================
    private val _snackbar = MutableStateFlow<String?>(null)
    private val _isUnlockedSession = MutableStateFlow(false)
    private val _operationState = MutableStateFlow<OperationState>(OperationState.Idle)
    private val _integrityReport = MutableStateFlow<FinancialIntegrityChecker.IntegrityReport?>(null)
    private val _isRunningIntegrityCheck = MutableStateFlow(false)
    private val _draftSaveStatusMessage = MutableStateFlow<String?>(null)
    private val _isCriticalMaintenanceRunning = MutableStateFlow(false)

    // V3 FIX 55: Per-OperationKey single-flight guard + isolated operation status map
    private val activeOperationKeysLock = Any()
    private val activeOperationKeys = mutableSetOf<String>()
    private val _inFlightOperationKeys = MutableStateFlow<Set<String>>(emptySet())
    private val _operationStatesByKey = MutableStateFlow<Map<String, OperationState>>(emptyMap())

    // V3 FIX 46: Single-writer debounced draft saver with generation token
    private val draftMutex = Mutex()
    private var draftOperationJob: Job? = null
    private val draftGeneration = AtomicLong(0L)
    @Volatile
    private var lastPersistedDraftRaw: String? = null

    private val ledgerRevisionCounter = AtomicLong(0L)

    fun isOperationInFlight(operationKey: String): Boolean =
        synchronized(activeOperationKeysLock) { operationKey in activeOperationKeys }

    fun isOperationInFlight(operationKey: OperationKey): Boolean =
        isOperationInFlight(operationKey.key)

    fun getOperationState(operationKey: OperationKey): OperationState =
        _operationStatesByKey.value[operationKey.key] ?: OperationState.Idle

    // ======================== SPLIT PREFERENCES FLOWS (V3 FIX 37) ========================
    private val financialPrefsShared = securityManager.financialPreferencesFlow
        .map { it to true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FinancialPreferencesState() to false)

    private val evalCurrencyFlow: Flow<String> = securityManager.financialPreferencesFlow
        .map { it.evaluationCurrency.trim().uppercase().ifBlank { "USD" } }
        .distinctUntilChanged()

    private val appearancePrefsShared = securityManager.appearancePreferencesFlow
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    private val securityPrefsShared = securityManager.securityPreferencesFlow
        .map { it to true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SecurityPreferencesState() to false)

    private val draftStateShared = securityManager.draftStateFlow
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    private val backupPrefsShared = securityManager.backupPreferencesFlow
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    // ======================== FX GRAPH & CURRENCY SNAPSHOT (V3 FIX 40) ========================
    private data class CurrencyAndRatesSnapshot(
        val currencies: List<CurrencyEntity> = emptyList(),
        val currencyScales: Map<String, Int> = emptyMap(),
        val rates: List<ExchangeRateEntity> = emptyList(),
        val rateRevision: Long = 0L,
        val graph: ExchangeRateResolver.ExchangeRateGraphSnapshot = ExchangeRateResolver.buildSnapshot(emptyList())
    )

    private val currencyAndRatesShared: SharedFlow<CurrencyAndRatesSnapshot> = combine(
        repository.currencies.distinctUntilChanged(),
        repository.exchangeRates.distinctUntilChanged()
    ) { rawCurrencies, rates ->
        val sortedCurrencies = sortCurrenciesForDisplay(rawCurrencies)
        val scales = sortedCurrencies.associate { it.code.uppercase() to it.decimalPlaces }
        ExchangeRateResolver.invalidateCache()
        val rev = ExchangeRateResolver.computeRatesRevision(rates)
        val graph = ExchangeRateResolver.buildSnapshot(rates, asOfEpochMs = null, rateRevision = rev)
        CurrencyAndRatesSnapshot(
            currencies = sortedCurrencies,
            currencyScales = scales,
            rates = rates,
            rateRevision = rev,
            graph = graph
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    // ======================== SINGLE-PASS LEDGER INDEX (V3 FIX 38) ========================
    private data class LedgerDerivedSnapshot(
        val revision: Long,
        val index: LedgerBalanceIndex,
        val ownerMap: Map<String, String>,
        val owners: List<OwnerEntity>,
        val wallets: List<WalletSummaryUi>,
        val lightweightWallets: List<QuickEntryWalletOption>,
        val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal>,
        val personalCashByCurrency: Map<String, BigDecimal>,
        val companyCashByCurrency: Map<String, BigDecimal>,
        val compReceivablesByCurrency: Map<String, BigDecimal>,
        val loanReceivablesByCurrency: Map<String, BigDecimal>,
        val totalPersonalReceivablesByCurrency: Map<String, BigDecimal>,
        val liabilitiesByCurrency: Map<String, BigDecimal>
    )

    private val ledgerDerivedShared: SharedFlow<LedgerDerivedSnapshot> = combine(
        repository.postedLineProjections.distinctUntilChanged(),
        repository.owners.distinctUntilChanged(),
        repository.wallets.distinctUntilChanged(),
        repository.walletAllowedOwners.distinctUntilChanged()
    ) { projections, owners, wallets, allowedOwners ->
        ledgerIndexRecomputeCount.incrementAndGet()
        val rev = ledgerRevisionCounter.incrementAndGet()
        val ownerMap = owners.associate { it.id to it.name }
        val index = LedgerBalanceIndex.buildFromProjections(projections)
        val allowedByWallet = allowedOwners.groupBy { it.walletId }
            .mapValues { (_, list) -> list.map { it.ownerId }.toSet() }

        val walletSourceBalances = HashMap<WalletSourceBalanceKey, BigDecimal>(
            index.balanceByWalletOwnerSourceCurrency.size
        )
        for ((k, v) in index.balanceByWalletOwnerSourceCurrency) {
            walletSourceBalances[WalletSourceBalanceKey(k.walletId, k.ownerId, k.sourceType, k.currencyCode)] = v
        }

        val walletUis = wallets.map { w ->
            val rawSlices = index.walletOwnerSlicesByWallet[w.id].orEmpty()
            val slices = rawSlices.map { s ->
                WalletOwnerSliceUi(
                    ownerId = s.ownerId,
                    ownerName = ownerMap[s.ownerId] ?: s.ownerId,
                    currencyCode = s.currencyCode,
                    balance = s.netBalance,
                    isPersonal = s.ownerId == PERSONAL_OWNER_ID
                )
            }
            val totalsByCur = LinkedHashMap<String, BigDecimal>()
            for (s in slices) {
                totalsByCur[s.currencyCode] = (totalsByCur[s.currencyCode] ?: BigDecimal.ZERO).add(s.balance)
            }
            WalletSummaryUi(
                wallet = w,
                allowedOwnerIds = allowedByWallet[w.id].orEmpty(),
                totalsByCurrency = totalsByCur,
                ownerSlices = slices
            )
        }

        val lightweightWallets = wallets.map { w ->
            QuickEntryWalletOption(
                wallet = w,
                allowedOwnerIds = allowedByWallet[w.id].orEmpty()
            )
        }

        val personalCashByCur = linkedMapOf<String, BigDecimal>()
        val companyCashByCur = linkedMapOf<String, BigDecimal>()
        for ((key, bal) in index.balanceByWalletOwnerCurrency) {
            if (bal.compareTo(BigDecimal.ZERO) == 0) continue
            val cur = key.currencyCode.uppercase()
            if (key.ownerId == PERSONAL_OWNER_ID) {
                personalCashByCur[cur] = (personalCashByCur[cur] ?: BigDecimal.ZERO).add(bal)
            } else {
                companyCashByCur[cur] = (companyCashByCur[cur] ?: BigDecimal.ZERO).add(bal)
            }
        }

        val compReceivablesByCur = linkedMapOf<String, BigDecimal>()
        val loanReceivablesByCur = linkedMapOf<String, BigDecimal>()
        val liabilitiesByCur = linkedMapOf<String, BigDecimal>()
        for ((key, bal) in index.balanceByOwnerCurrencyAccount) {
            if (bal <= BigDecimal.ZERO) continue
            val cur = key.currencyCode.uppercase()
            when (key.accountRole) {
                AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY -> {
                    compReceivablesByCur[cur] = (compReceivablesByCur[cur] ?: BigDecimal.ZERO).add(bal)
                }
                AccountRole.LOAN_RECEIVABLE -> {
                    if (key.ownerId == PERSONAL_OWNER_ID) {
                        loanReceivablesByCur[cur] = (loanReceivablesByCur[cur] ?: BigDecimal.ZERO).add(bal)
                    }
                }
                AccountRole.DEBT_PAYABLE -> {
                    if (key.ownerId == PERSONAL_OWNER_ID) {
                        liabilitiesByCur[cur] = (liabilitiesByCur[cur] ?: BigDecimal.ZERO).add(bal)
                    }
                }
                else -> Unit
            }
        }
        val totalReceivablesByCur = linkedMapOf<String, BigDecimal>()
        loanReceivablesByCur.forEach { (c, a) ->
            totalReceivablesByCur[c] = (totalReceivablesByCur[c] ?: BigDecimal.ZERO).add(a)
        }
        compReceivablesByCur.forEach { (c, a) ->
            totalReceivablesByCur[c] = (totalReceivablesByCur[c] ?: BigDecimal.ZERO).add(a)
        }

        LedgerDerivedSnapshot(
            revision = rev,
            index = index,
            ownerMap = ownerMap,
            owners = owners,
            wallets = walletUis,
            lightweightWallets = lightweightWallets,
            walletSourceBalances = walletSourceBalances,
            personalCashByCurrency = personalCashByCur,
            companyCashByCurrency = companyCashByCur,
            compReceivablesByCurrency = compReceivablesByCur,
            loanReceivablesByCurrency = loanReceivablesByCur,
            totalPersonalReceivablesByCurrency = totalReceivablesByCur,
            liabilitiesByCurrency = liabilitiesByCur
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    // ======================== PRE-GROUPED OPERATIONAL INDEXES (V3 FIX 39) ========================
    private val operationalIndexesShared: SharedFlow<OperationalIndexesSnapshot> = combine(
        combine(
            repository.advances.distinctUntilChanged(),
            repository.collections.distinctUntilChanged(),
            repository.companyExpenses.distinctUntilChanged(),
            repository.expenseSplits.distinctUntilChanged()
        ) { advances, collections, expenses, splits ->
            listOf(advances, collections, expenses, splits)
        },
        combine(
            repository.handovers.distinctUntilChanged(),
            repository.settlements.distinctUntilChanged(),
            repository.intercompanyFinancings.distinctUntilChanged(),
            repository.intercompanySettlements.distinctUntilChanged(),
            repository.reportSnapshots.distinctUntilChanged()
        ) { handovers, settlements, icf, ics, reports ->
            OperationalTailRaw(handovers, settlements, icf, ics, reports)
        }
    ) { firstFour, tail ->
        @Suppress("UNCHECKED_CAST")
        val rawAdvances = firstFour[0] as List<AdvanceEntity>
        @Suppress("UNCHECKED_CAST")
        val rawCollections = firstFour[1] as List<CollectionEntity>
        @Suppress("UNCHECKED_CAST")
        val rawExpenses = firstFour[2] as List<CompanyExpenseEntity>
        @Suppress("UNCHECKED_CAST")
        val rawSplits = firstFour[3] as List<ExpenseFundingSplitEntity>

        val activeAdvs = rawAdvances.filter { !it.isReversed }
        val activeCols = rawCollections.filter { !it.isReversed }
        val activeExps = rawExpenses.filter { !it.isReversed }
        val activeExpIds = HashSet<String>(activeExps.size).apply { activeExps.forEach { add(it.id) } }
        val activeSplits = rawSplits.filter { it.companyExpenseId in activeExpIds }
        val activeHandovers = tail.handovers.filter { !it.isReversed }
        val activeSettlements = tail.settlements.filter { !it.isReversed }
        val activeIcf = tail.icf.filter { !it.isReversed }
        val activeIcs = tail.ics.filter { !it.isReversed }

        val icByCompany = HashMap<String, MutableList<IntercompanyFinancingEntity>>()
        for (ic in activeIcf) {
            icByCompany.getOrPut(ic.borrowerCompanyId) { mutableListOf() }.add(ic)
            if (ic.lenderCompanyId != ic.borrowerCompanyId) {
                icByCompany.getOrPut(ic.lenderCompanyId) { mutableListOf() }.add(ic)
            }
        }
        val icById = activeIcf.associateBy { it.id }
        val icsByCompany = HashMap<String, MutableList<IntercompanySettlementEntity>>()
        for (st in activeIcs) {
            val ic = icById[st.financingId] ?: continue
            icsByCompany.getOrPut(ic.borrowerCompanyId) { mutableListOf() }.add(st)
            if (ic.lenderCompanyId != ic.borrowerCompanyId) {
                icsByCompany.getOrPut(ic.lenderCompanyId) { mutableListOf() }.add(st)
            }
        }

        OperationalIndexesSnapshot(
            activeAdvances = activeAdvs,
            activeCollections = activeCols,
            activeCompanyExpenses = activeExps,
            activeExpenseSplits = activeSplits,
            activeHandovers = activeHandovers,
            activeSettlements = activeSettlements,
            activeIntercompanyFinancings = activeIcf,
            activeIntercompanySettlements = activeIcs,
            advancesByCompany = activeAdvs.groupBy { it.companyId },
            collectionsByCompany = activeCols.groupBy { it.companyId },
            expensesByCompany = activeExps.groupBy { it.companyId },
            splitsByExpense = activeSplits.groupBy { it.companyExpenseId },
            handoversByCompany = activeHandovers.groupBy { it.companyId },
            settlementsByCompany = activeSettlements.groupBy { it.companyId },
            intercompanyByCompany = icByCompany,
            intercompanySettlementsByCompany = icsByCompany,
            reportsByCompany = tail.reports.filter { !it.companyId.isNullOrBlank() }.groupBy { it.companyId!! }
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    // ======================== COMPANY DASHBOARDS IN O(N + C) ========================
    private val companyDashboardsShared: SharedFlow<Pair<List<CompanyEntity>, List<CompanyDashboardUi>>> = combine(
        repository.companies.distinctUntilChanged(),
        ledgerDerivedShared,
        operationalIndexesShared
    ) { companies, ledger, opIdx ->
        val index = ledger.index
        val dashboards = companies.map { comp ->
            val cur = comp.baseCurrencyCode.uppercase()
            val compAdvs = opIdx.advancesByCompany[comp.id].orEmpty()
            val compCols = opIdx.collectionsByCompany[comp.id].orEmpty()
            val compExps = opIdx.expensesByCompany[comp.id].orEmpty()
            val compSets = opIdx.settlementsByCompany[comp.id].orEmpty()
            val compReports = opIdx.reportsByCompany[comp.id].orEmpty()

            val cashInCustody = index.getAccountBalance(AccountRole.CASH, comp.ownerId, cur)
            var totalAdvs = BigDecimal.ZERO
            for (a in compAdvs) {
                if (a.currencyCode.equals(cur, true)) totalAdvs = totalAdvs.add(a.amount)
            }
            val remAdvsCash = index.getOwnerSourceBalance(comp.ownerId, FundingSourceType.COMPANY_ADVANCE, cur)
            val advBalAccountant = index.getAccountBalance(AccountRole.ADVANCE_CUSTODY, comp.ownerId, cur)
            var totalCols = BigDecimal.ZERO
            for (c in compCols) {
                if (c.currencyCode.equals(cur, true)) totalCols = totalCols.add(c.amount)
            }
            val undeliveredCols = index.getOwnerSourceBalance(comp.ownerId, FundingSourceType.CUSTOMER_COLLECTION, cur)
            var unapprovedExps = BigDecimal.ZERO
            for (e in compExps) {
                if (e.currencyCode.equals(cur, true)) unapprovedExps = unapprovedExps.add(e.unapprovedAmount)
            }
            val personalReceivable = index.getAccountBalance(AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, comp.ownerId, cur)
            val icReceivable = index.getAccountBalance(AccountRole.INTERCOMPANY_RECEIVABLE, comp.ownerId, cur)
            val icPayable = index.getAccountBalance(AccountRole.INTERCOMPANY_PAYABLE, comp.ownerId, cur)
            val payableOnMe = advBalAccountant.add(
                index.getAccountBalance(AccountRole.CUSTOMER_COLLECTIONS_LIABILITY, comp.ownerId, cur)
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
        companies to dashboards
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    // ======================== GOLD VALUATION SNAPSHOT (ISOLATED) ========================
    private data class GoldValuationSnapshot(
        val evalCurrency: String,
        val goldSummary: GoldValuationEngine.GoldPortfolioSummary,
        val goldLots: List<GoldLotEntity>,
        val goldDisposals: List<GoldDisposalEntity>,
        val goldPrices: List<GoldPriceEntity>,
        val latestPricePer24kGram: BigDecimal?,
        val completeness: ExchangeRateResolver.ValuationResult
    )

    private val goldValuationShared: SharedFlow<GoldValuationSnapshot> = combine(
        evalCurrencyFlow,
        currencyAndRatesShared,
        repository.goldLots.distinctUntilChanged(),
        repository.goldDisposals.distinctUntilChanged(),
        repository.goldPrices.distinctUntilChanged()
    ) { evalCur, fxSnap, lots, disposals, prices ->
        val graph = fxSnap.graph
        val scales = fxSnap.currencyScales
        val parts = mutableListOf<ExchangeRateResolver.ValuationResult>()

        val realizedGoldByCur = linkedMapOf<String, BigDecimal>()
        for (d in disposals) {
            val c = d.currencyCode.uppercase()
            realizedGoldByCur[c] = (realizedGoldByCur[c] ?: BigDecimal.ZERO).add(d.realizedProfitLoss)
        }
        val realizedRes = graph.evaluateBalances(realizedGoldByCur, evalCur, scales)
        parts += realizedRes

        val mappedLots = lots.map { lot ->
            val bookRes = graph.evaluateBalances(mapOf(lot.currencyCode.uppercase() to lot.remainingBookCost), evalCur, scales)
            val acqRes = graph.evaluateBalances(mapOf(lot.currencyCode.uppercase() to lot.totalAcquisitionCost), evalCur, scales)
            parts += bookRes
            GoldValuationEngine.GoldLotInput(
                id = lot.id,
                acquiredAtEpochMs = lot.acquiredAtEpochMs,
                karat = lot.karat,
                remainingGrossWeightGrams = lot.remainingGrossWeightGrams,
                nonGoldWeightGrams = lot.nonGoldWeightGrams,
                remainingNonGoldWeightGrams = lot.remainingNonGoldWeightGrams,
                totalAcquisitionCost = acqRes.convertedTotal,
                remainingBookCost = bookRes.convertedTotal,
                originalGrossWeightGrams = lot.originalGrossWeightGrams,
                currencyCode = evalCur,
                isDivisible = lot.isDivisible
            )
        }
        val latestPrice = prices.firstOrNull { it.currencyCode.equals(evalCur, true) }?.pricePer24kGram
        val summary = GoldValuationEngine.summarizePortfolio(
            lots = mappedLots,
            manualPricePer24kGram = latestPrice,
            realizedProfitLoss = realizedRes.convertedTotal
        )
        GoldValuationSnapshot(
            evalCurrency = evalCur,
            goldSummary = summary,
            goldLots = lots,
            goldDisposals = disposals,
            goldPrices = prices,
            latestPricePer24kGram = latestPrice,
            completeness = ExchangeRateResolver.combineCompleteness(evalCur, parts, scales)
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    // ======================== FINANCIAL VALUATION SNAPSHOT (V3 FIX 37) ========================
    private data class FinancialValuationSnapshot(
        val evalCurrency: String,
        val personalCash: BigDecimal,
        val availableToSpend: BigDecimal,
        val totalSavingsAllocated: BigDecimal,
        val totalCompanyCash: BigDecimal,
        val totalPendingSettlements: BigDecimal,
        val totalReceivables: BigDecimal,
        val totalLiabilities: BigDecimal,
        val netWorth: BigDecimal,
        val savingsByCurrency: Map<String, BigDecimal>,
        val completeness: ExchangeRateResolver.ValuationResult
    )

    private val financialValuationShared: SharedFlow<FinancialValuationSnapshot> = combine(
        evalCurrencyFlow,
        currencyAndRatesShared,
        ledgerDerivedShared,
        operationalIndexesShared,
        combine(
            repository.savingGoals.distinctUntilChanged(),
            goldValuationShared
        ) { goals, gold -> goals to gold }
    ) { evalCur, fxSnap, ledger, opIdx, (goals, goldSnap) ->
        valuationRecomputeCount.incrementAndGet()
        val graph = fxSnap.graph
        val scales = fxSnap.currencyScales
        val results = mutableListOf<ExchangeRateResolver.ValuationResult>()

        fun evalMap(m: Map<String, BigDecimal>): BigDecimal {
            val res = graph.evaluateBalances(m, evalCur, scales)
            results += res
            return res.convertedTotal
        }

        val personalCashEval = evalMap(ledger.personalCashByCurrency)
        val totalCompanyCashEval = evalMap(ledger.companyCashByCurrency)

        val pendingByCur = linkedMapOf<String, BigDecimal>()
        for (e in opIdx.activeCompanyExpenses) {
            if (e.unapprovedAmount > BigDecimal.ZERO) {
                val cur = e.currencyCode.uppercase()
                pendingByCur[cur] = (pendingByCur[cur] ?: BigDecimal.ZERO).add(e.unapprovedAmount)
            }
        }
        val totalPendingSettlementsEval = evalMap(pendingByCur)

        val savingsByCur = linkedMapOf<String, BigDecimal>()
        for (g in goals) {
            if (g.allocatedAmount > BigDecimal.ZERO) {
                val cur = g.currencyCode.uppercase()
                savingsByCur[cur] = (savingsByCur[cur] ?: BigDecimal.ZERO).add(g.allocatedAmount)
            }
        }
        val totalSavingsEval = evalMap(savingsByCur)
        val availableToSpendEval = personalCashEval.subtract(totalSavingsEval).max(BigDecimal.ZERO)

        val receivablesEval = evalMap(ledger.totalPersonalReceivablesByCurrency)
        val liabilitiesEval = evalMap(ledger.liabilitiesByCurrency)

        results += goldSnap.completeness
        val goldAssetValueEval = goldSnap.goldSummary.estimatedMarketValue ?: goldSnap.goldSummary.totalCostBasis
        val netWorthEval = personalCashEval.add(goldAssetValueEval).add(receivablesEval).subtract(liabilitiesEval)

        FinancialValuationSnapshot(
            evalCurrency = evalCur,
            personalCash = personalCashEval,
            availableToSpend = availableToSpendEval,
            totalSavingsAllocated = totalSavingsEval,
            totalCompanyCash = totalCompanyCashEval,
            totalPendingSettlements = totalPendingSettlementsEval,
            totalReceivables = receivablesEval,
            totalLiabilities = liabilitiesEval,
            netWorth = netWorthEval,
            savingsByCurrency = savingsByCur,
            completeness = ExchangeRateResolver.combineCompleteness(evalCur, results, scales)
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    // ======================== MONTHLY CASHFLOW + BUDGETS (BOUNDED SQL RANGE) ========================
    private data class MonthlyStatsSnapshot(
        val monthlyIncome: BigDecimal = BigDecimal.ZERO,
        val monthlyExpense: BigDecimal = BigDecimal.ZERO,
        val todayIncome: BigDecimal = BigDecimal.ZERO,
        val todayExpense: BigDecimal = BigDecimal.ZERO,
        val todayCollectionsCount: Int = 0,
        val expensesByCategoryThisMonth: Map<String, BigDecimal> = emptyMap(),
        val budgets: List<BudgetProgressUi> = emptyList(),
        val completeness: ExchangeRateResolver.ValuationResult = ExchangeRateResolver.ValuationResult.empty("USD")
    )

    private val monthlyTransactionsShared: SharedFlow<List<FinancialTransactionEntity>> =
        repository.transactionCount
            .distinctUntilChanged()
            .mapLatest {
                val nowDate = LocalDate.now()
                val startOfMonthMs = nowDate.withDayOfMonth(1)
                    .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                withContext(Dispatchers.IO) {
                    repository.getTransactionsInRange(startOfMonthMs, Long.MAX_VALUE)
                }
            }
            .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    private val monthlyStatsShared: SharedFlow<MonthlyStatsSnapshot> = combine(
        monthlyTransactionsShared,
        evalCurrencyFlow,
        currencyAndRatesShared,
        repository.categories.distinctUntilChanged(),
        repository.budgets.distinctUntilChanged()
    ) { monthTxs, evalCur, fxSnap, categories, budgets ->
        val graph = fxSnap.graph
        val scales = fxSnap.currencyScales
        val nowDate = LocalDate.now()
        val monthKey = nowDate.format(DateTimeFormatter.ofPattern("yyyy-MM"))
        val startOfTodayMs = nowDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

        val monthIncByCur = linkedMapOf<String, BigDecimal>()
        val monthExpByCur = linkedMapOf<String, BigDecimal>()
        val todayIncByCur = linkedMapOf<String, BigDecimal>()
        val todayExpByCur = linkedMapOf<String, BigDecimal>()
        var todayCols = 0
        val expByCatName = linkedMapOf<String, BigDecimal>()
        val expByCatIdAndCur = mutableMapOf<Pair<String, String>, BigDecimal>()
        val catNames = categories.associate { it.id to it.nameAr }
        val parts = mutableListOf<ExchangeRateResolver.ValuationResult>()

        for (tx in monthTxs) {
            if (tx.status != TransactionStatus.POSTED) continue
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
                    val vRes = graph.evaluateBalances(mapOf(cur to tx.amount), evalCur, scales)
                    parts += vRes
                    val cName = catNames[tx.categoryId] ?: "مصاريف أخرى"
                    expByCatName[cName] = (expByCatName[cName] ?: BigDecimal.ZERO).add(vRes.convertedTotal)
                    val catKey = (tx.categoryId ?: "cat_other") to cur
                    expByCatIdAndCur[catKey] = (expByCatIdAndCur[catKey] ?: BigDecimal.ZERO).add(tx.amount)
                }
                TransactionType.CUSTOMER_COLLECTION -> {
                    if (tx.transactionDateEpochMs >= startOfTodayMs) todayCols++
                }
                else -> Unit
            }
        }
        val mIncRes = graph.evaluateBalances(monthIncByCur, evalCur, scales).also { parts += it }
        val mExpRes = graph.evaluateBalances(monthExpByCur, evalCur, scales).also { parts += it }
        val tIncRes = graph.evaluateBalances(todayIncByCur, evalCur, scales).also { parts += it }
        val tExpRes = graph.evaluateBalances(todayExpByCur, evalCur, scales).also { parts += it }

        val budgetUis = budgets.map { b ->
            val spent = if (b.monthKey == monthKey) {
                expByCatIdAndCur[b.categoryId to b.currencyCode.uppercase()] ?: BigDecimal.ZERO
            } else {
                BigDecimal.ZERO
            }
            val rem = b.allocatedAmount.subtract(spent)
            val ratio = if (b.allocatedAmount > BigDecimal.ZERO) {
                spent.divide(b.allocatedAmount, 4, RoundingMode.HALF_UP).toFloat().coerceAtLeast(0f)
            } else 0f
            BudgetProgressUi(b, spent, rem, ratio, spent > b.allocatedAmount)
        }

        MonthlyStatsSnapshot(
            monthlyIncome = mIncRes.convertedTotal,
            monthlyExpense = mExpRes.convertedTotal,
            todayIncome = tIncRes.convertedTotal,
            todayExpense = tExpRes.convertedTotal,
            todayCollectionsCount = todayCols,
            expensesByCategoryThisMonth = expByCatName,
            budgets = budgetUis,
            completeness = ExchangeRateResolver.combineCompleteness(evalCur, parts, scales)
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    // ======================== 1. APP SHELL UI STATE (DECOUPLED FROM LEDGER) ========================
    val appShellState: StateFlow<AppShellUiState> = combine(
        combine(
            financialPrefsShared,
            appearancePrefsShared,
            securityPrefsShared,
            draftStateShared
        ) { finPair, appPrefs, secPair, draftPrefs ->
            ShellPrefsBundle(finPair.first, finPair.second, appPrefs, secPair.first, secPair.second, draftPrefs)
        },
        combine(
            currencyAndRatesShared.map { it.currencies }.distinctUntilChanged(),
            repository.fiscalYears.map { fys -> fys.firstOrNull { it.status == FiscalYearStatus.OPEN } }.distinctUntilChanged(),
            repository.integrityConflicts.map { it.size }.distinctUntilChanged()
        ) { currencies, activeFy, conflictsCount ->
            Triple(currencies, activeFy, conflictsCount)
        },
        combine(
            _isUnlockedSession,
            _snackbar,
            _operationState,
            combine(_inFlightOperationKeys, _operationStatesByKey, _isCriticalMaintenanceRunning) { a, b, c ->
                Triple(a, b, c)
            }
        ) { unlocked, snackbar, opState, (inFlight, byKey, critMaint) ->
            ShellRuntimeBundle(unlocked, snackbar, opState, inFlight, byKey, critMaint)
        }
    ) { prefs, meta, rt ->
        val loaded = prefs.finLoaded && prefs.secLoaded
        val draft = TransactionEntryDraft.decode(prefs.draftPrefs.savedTransactionDraftRaw)
        AppShellUiState(
            isLoaded = loaded,
            financialPrefs = prefs.fin,
            appearancePrefs = prefs.app,
            securityPrefs = prefs.sec,
            isLocked = !loaded || (prefs.sec.pinEnabled && !rt.unlocked),
            hasSavedDraft = draft != null,
            savedDraftSummary = draft?.summaryArabic(),
            savedDraftType = draft?.toTransactionType(),
            currencies = meta.first,
            activeFiscalYear = meta.second,
            unresolvedConflictsCount = meta.third,
            snackbarMessage = rt.snackbar,
            operationState = rt.opState,
            inFlightOperationKeys = rt.inFlight,
            operationStatesByKey = rt.byKey,
            isCriticalMaintenanceRunning = rt.critMaint
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppShellUiState())

    // ======================== 2. DASHBOARD UI STATE ========================
    private val dashboardMetaFlow = combine(
        repository.debts.distinctUntilChanged(),
        repository.dailyClosings.distinctUntilChanged(),
        repository.backupHistory.distinctUntilChanged(),
        repository.fiscalYears.distinctUntilChanged(),
        repository.integrityConflicts.map { it.size }.distinctUntilChanged()
    ) { debts, closings, backups, fys, conflicts ->
        DashboardMetaRaw(debts, closings, backups, fys, conflicts)
    }

    private val dashboardComputedFlow = combine(
        combine(
            financialValuationShared,
            goldValuationShared,
            monthlyStatsShared,
            ledgerDerivedShared
        ) { valSnap, goldSnap, monthSnap, ledger ->
            Quad(valSnap, goldSnap, monthSnap, ledger)
        },
        combine(
            companyDashboardsShared,
            operationalIndexesShared,
            currencyAndRatesShared,
            repository.recentTransactions.distinctUntilChanged(),
            dashboardMetaFlow
        ) { compPair, opIdx, fxSnap, recentTxs, meta ->
            DashboardExtras(compPair.second, opIdx, fxSnap, recentTxs, meta)
        }
    ) { coreQuad, extras ->
        val valSnap = coreQuad.first
        val goldSnap = coreQuad.second
        val monthSnap = coreQuad.third
        val ledger = coreQuad.fourth

        val todayKey = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val fiveDaysAgo = System.currentTimeMillis() - 5L * 24 * 60 * 60 * 1000L
        val sevenDaysAhead = System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000L
        val latestBackupMs = extras.meta.backups.firstOrNull()?.createdAtEpochMs
        val daysSinceBackup = latestBackupMs?.let { ((System.currentTimeMillis() - it) / (24L * 60 * 60 * 1000L)).toInt() }
        val combinedCompleteness = ExchangeRateResolver.combineCompleteness(
            valSnap.evalCurrency,
            listOf(valSnap.completeness, monthSnap.completeness),
            extras.fxSnap.currencyScales
        )

        val insights = FinancialInsightsEngine.evaluate(
            FinancialInsightsEngine.InsightsSnapshotInput(
                unsettledAdvancesOlderThanDays = extras.opIdx.activeAdvances.count {
                    it.expectedAccountingBalance > BigDecimal.ZERO && it.receivedAtEpochMs < fiveDaysAgo
                },
                undeliveredCollectionsCount = extras.opIdx.activeCollections.count { it.remainingCash > BigDecimal.ZERO },
                unapprovedCompanyExpensesCount = extras.opIdx.activeCompanyExpenses.count { it.unapprovedAmount > BigDecimal.ZERO },
                personalReceivablesCompaniesCount = extras.companyDashboards.count { it.receivablesForMe > BigDecimal.ZERO },
                exceededBudgetNames = monthSnap.budgets.filter { it.isExceeded }.map { it.budget.categoryNameAr },
                upcomingDebtsWithin7Days = extras.meta.debts.count {
                    !it.isReversed && it.status != DebtStatus.PAID && it.dueDateEpochMs != null && it.dueDateEpochMs <= sevenDaysAhead
                },
                hasClosedToday = extras.meta.closings.any { it.closingDateKey == todayKey && it.isFinalized },
                daysSinceLastBackup = daysSinceBackup,
                missingExchangeRateCurrencies = combinedCompleteness.missingCurrencies,
                openReconciliationVariances = 0 // Evaluated lazily on Reports/Settings to avoid extra table scans on Dashboard
            )
        )

        DashboardUiState(
            isLoaded = true,
            evalCurrency = valSnap.evalCurrency,
            activeFiscalYear = extras.meta.fys.firstOrNull { it.status == FiscalYearStatus.OPEN },
            netWorth = valSnap.netWorth,
            personalCash = valSnap.personalCash,
            availableToSpend = valSnap.availableToSpend,
            totalSavingsAllocated = valSnap.totalSavingsAllocated,
            totalCompanyFundsInCustody = valSnap.totalCompanyCash,
            totalPendingSettlements = valSnap.totalPendingSettlements,
            totalPersonalReceivables = valSnap.totalReceivables,
            totalPersonalLiabilities = valSnap.totalLiabilities,
            monthlyIncome = monthSnap.monthlyIncome,
            monthlyExpense = monthSnap.monthlyExpense,
            todayIncome = monthSnap.todayIncome,
            todayExpense = monthSnap.todayExpense,
            todayCollectionsCount = monthSnap.todayCollectionsCount,
            goldSummary = goldSnap.goldSummary,
            isValuationComplete = combinedCompleteness.isComplete,
            unconvertedBalances = combinedCompleteness.unconvertedBalances,
            missingRateCurrencies = combinedCompleteness.missingCurrencies,
            personalCashByCurrency = ledger.personalCashByCurrency,
            savingsAllocatedByCurrency = valSnap.savingsByCurrency,
            personalReceivablesFromCompaniesByCurrency = ledger.compReceivablesByCurrency,
            expensesByCategoryThisMonth = monthSnap.expensesByCategoryThisMonth,
            companyDashboards = extras.companyDashboards,
            wallets = ledger.wallets,
            recentTransactions = extras.recentTxs,
            insights = insights,
            budgets = monthSnap.budgets,
            currencies = extras.fxSnap.currencies,
            exchangeRates = extras.fxSnap.rates,
            owners = ledger.owners,
            unresolvedConflictsCount = extras.meta.conflicts
        )
    }.flowOn(Dispatchers.Default)

    val dashboardState: StateFlow<DashboardUiState> = combine(
        dashboardComputedFlow,
        appearancePrefsShared
    ) { dash, app ->
        dash.copy(
            useArabicDigits = app.useArabicDigits,
            hideBalances = app.hideBalances
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DashboardUiState())

    // ======================== 3. TRANSACTIONS SCREEN STATE (V3 FIX 41 & 43) ========================
    private data class TransactionSearchFilter(
        val query: String = "",
        val scopeFilter: String = "ALL",
        val typeFilter: TransactionType? = null,
        val companyFilter: String? = null,
        val fromEpochMs: Long? = null,
        val toEpochMs: Long? = null
    )

    private val _txSearchFilter = MutableStateFlow(TransactionSearchFilter())
    private val _txAdditionalPages = MutableStateFlow<List<FinancialTransactionEntity>>(emptyList())
    private val _txFirstPageHasMore = MutableStateFlow(false)
    private val _txExtraHasMore = MutableStateFlow<Boolean?>(null)
    private val _txIsLoadingMore = MutableStateFlow(false)
    private val _txRefreshTrigger = MutableStateFlow(0L)

    fun setTransactionSearchQuery(query: String) {
        _txSearchFilter.update { it.copy(query = query) }
        _txAdditionalPages.value = emptyList()
        _txExtraHasMore.value = null
    }

    fun setTransactionScopeFilter(scope: String) {
        _txSearchFilter.update { it.copy(scopeFilter = scope) }
        _txAdditionalPages.value = emptyList()
        _txExtraHasMore.value = null
    }

    fun setTransactionTypeFilter(type: TransactionType?) {
        _txSearchFilter.update { it.copy(typeFilter = type) }
        _txAdditionalPages.value = emptyList()
        _txExtraHasMore.value = null
    }

    fun setTransactionCompanyFilter(companyId: String?) {
        _txSearchFilter.update { it.copy(companyFilter = companyId) }
        _txAdditionalPages.value = emptyList()
        _txExtraHasMore.value = null
    }

    fun setTransactionDateRange(fromEpochMs: Long?, toEpochMs: Long?) {
        _txSearchFilter.update { it.copy(fromEpochMs = fromEpochMs, toEpochMs = toEpochMs) }
        _txAdditionalPages.value = emptyList()
        _txExtraHasMore.value = null
    }

    fun refreshTransactionsSearch() {
        _txAdditionalPages.value = emptyList()
        _txExtraHasMore.value = null
        _txRefreshTrigger.update { it + 1L }
    }

    private val txSearchGeneration = AtomicLong(0L)
    private var txPageRequestJob: Job? = null

    fun loadNextTransactionsPage() {
        if (_txIsLoadingMore.value) return
        val currentState = transactionsState.value
        if (!currentState.hasMore) return
        val cursor = currentState.items.lastOrNull() ?: return
        val filter = _txSearchFilter.value
        val requestGen = txSearchGeneration.get()
        txPageRequestJob?.cancel()
        _txIsLoadingMore.value = true
        txPageRequestJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                transactionSearchQueryCount.incrementAndGet()
                val nextPage = repository.searchTransactionsPage(
                    query = filter.query,
                    typeFilter = filter.typeFilter,
                    companyIdFilter = filter.companyFilter,
                    fromEpochMs = filter.fromEpochMs,
                    toEpochMs = filter.toEpochMs,
                    scopeFilter = filter.scopeFilter,
                    cursor = cursor,
                    limit = 51
                )
                if (requestGen != txSearchGeneration.get()) return@launch
                val pageItems = nextPage.take(50)
                if (pageItems.isNotEmpty()) {
                    _txAdditionalPages.update { existing ->
                        val seenIds = existing.map { it.id }.toHashSet()
                        existing + pageItems.filter { it.id !in seenIds }
                    }
                }
                _txExtraHasMore.value = nextPage.size > 50
            } finally {
                if (requestGen == txSearchGeneration.get()) {
                    _txIsLoadingMore.value = false
                }
            }
        }
    }

    private val debouncedTxFilterFlow = _txSearchFilter
        .onEach {
            txSearchGeneration.incrementAndGet()
            txPageRequestJob?.cancel()
            _txAdditionalPages.value = emptyList()
            _txExtraHasMore.value = null
            _txIsLoadingMore.value = false
        }
        .debounce { f -> if (f.query.isBlank()) 0L else 250L }
        .distinctUntilChanged()

    private val txFirstPageResultFlow: Flow<Triple<TransactionSearchFilter, List<FinancialTransactionEntity>, Boolean>> =
        combine(
            debouncedTxFilterFlow,
            ledgerDerivedShared.map { it.revision }.distinctUntilChanged(),
            _txRefreshTrigger
        ) { filter, _, _ -> filter to txSearchGeneration.get() }
            .flatMapLatest { (filter, gen) ->
                flow {
                    transactionSearchQueryCount.incrementAndGet()
                    val rows = withContext(Dispatchers.IO) {
                        repository.searchTransactionsPage(
                            query = filter.query,
                            typeFilter = filter.typeFilter,
                            companyIdFilter = filter.companyFilter,
                            fromEpochMs = filter.fromEpochMs,
                            toEpochMs = filter.toEpochMs,
                            scopeFilter = filter.scopeFilter,
                            cursor = null,
                            limit = 51
                        )
                    }
                    if (gen == txSearchGeneration.get()) {
                        _txAdditionalPages.value = emptyList()
                        _txExtraHasMore.value = null
                        val hasMore = rows.size > 50
                        _txFirstPageHasMore.value = hasMore
                        emit(Triple(filter, rows.take(50), hasMore))
                    }
                }
            }

    val transactionsState: StateFlow<TransactionsUiState> = combine(
        combine(
            txFirstPageResultFlow,
            _txAdditionalPages,
            _txExtraHasMore,
            _txIsLoadingMore,
            repository.transactionCount.distinctUntilChanged()
        ) { firstPage, extra, extraHasMore, loadingMore, totalCount ->
            val seenIds = firstPage.second.map { it.id }.toHashSet()
            val merged = firstPage.second + extra.filter { it.id !in seenIds }
            val hasMore = extraHasMore ?: firstPage.third
            TxPageBundle(firstPage.first, merged, hasMore, loadingMore, totalCount)
        },
        combine(
            ledgerDerivedShared,
            currencyAndRatesShared,
            repository.companies.distinctUntilChanged(),
            repository.categories.distinctUntilChanged()
        ) { ledger, fxSnap, companies, cats ->
            Quad(ledger, fxSnap, companies, cats)
        },
        combine(
            evalCurrencyFlow,
            appearancePrefsShared,
            repository.fiscalYears.distinctUntilChanged(),
            repository.dailyClosings.distinctUntilChanged()
        ) { evalCur, app, fys, closings ->
            Quad(evalCur, app, fys, closings)
        }
    ) { page, ref, meta ->
        TransactionsUiState(
            isLoading = false,
            isLoadingMore = page.loadingMore,
            searchQuery = page.filter.query,
            scopeFilter = page.filter.scopeFilter,
            typeFilter = page.filter.typeFilter,
            companyFilter = page.filter.companyFilter,
            fromEpochMs = page.filter.fromEpochMs,
            toEpochMs = page.filter.toEpochMs,
            items = page.items,
            hasMore = page.hasMore,
            totalTransactionCount = page.totalCount,
            evalCurrency = meta.first,
            useArabicDigits = meta.second.useArabicDigits,
            hideBalances = meta.second.hideBalances,
            currencies = ref.second.currencies,
            companies = ref.third,
            wallets = ref.first.wallets,
            owners = ref.first.owners,
            categories = ref.fourth,
            exchangeRates = ref.second.rates,
            fiscalYears = meta.third,
            dailyClosings = meta.fourth
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TransactionsUiState(isLoading = true))

    // ======================== 4. COMPANY LIST UI STATE ========================
    val companyListState: StateFlow<CompanyListUiState> = combine(
        companyDashboardsShared,
        ledgerDerivedShared,
        currencyAndRatesShared,
        combine(evalCurrencyFlow, appearancePrefsShared, repository.fiscalYears.distinctUntilChanged()) { a, b, c ->
            Triple(a, b, c)
        }
    ) { (companies, dashboards), ledger, fxSnap, (evalCur, app, fys) ->
        CompanyListUiState(
            isLoaded = true,
            evalCurrency = evalCur,
            useArabicDigits = app.useArabicDigits,
            hideBalances = app.hideBalances,
            companies = companies,
            companyDashboards = dashboards,
            wallets = ledger.wallets,
            walletSourceBalances = ledger.walletSourceBalances,
            currencies = fxSnap.currencies,
            exchangeRates = fxSnap.rates,
            owners = ledger.owners,
            activeFiscalYear = fys.firstOrNull { it.status == FiscalYearStatus.OPEN }
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CompanyListUiState())

    // ======================== 5. COMPANY DETAIL UI STATE (V3 FIX 49) ========================
    private data class CompanyDetailPaging(
        val companyId: String? = null,
        val customerQuery: String = "",
        val txLimit: Int = 50,
        val advancesLimit: Int = 50,
        val collectionsLimit: Int = 50,
        val expensesLimit: Int = 50,
        val settlementsLimit: Int = 50,
        val customersLimit: Int = 50
    )

    private val _companyDetailPaging = MutableStateFlow(CompanyDetailPaging())

    fun selectCompanyDetail(companyId: String?) {
        _companyDetailPaging.value = CompanyDetailPaging(companyId = companyId)
    }

    fun setCompanyCustomerSearch(query: String) {
        _companyDetailPaging.update { it.copy(customerQuery = query, customersLimit = 50) }
    }

    fun loadMoreCompanyTransactions() {
        _companyDetailPaging.update { it.copy(txLimit = it.txLimit + 50) }
    }

    fun loadMoreCompanyAdvances() {
        _companyDetailPaging.update { it.copy(advancesLimit = it.advancesLimit + 50) }
    }

    fun loadMoreCompanyCollections() {
        _companyDetailPaging.update { it.copy(collectionsLimit = it.collectionsLimit + 50) }
    }

    fun loadMoreCompanyExpenses() {
        _companyDetailPaging.update { it.copy(expensesLimit = it.expensesLimit + 50) }
    }

    fun loadMoreCompanySettlements() {
        _companyDetailPaging.update { it.copy(settlementsLimit = it.settlementsLimit + 50) }
    }

    fun loadMoreCompanyCustomers() {
        _companyDetailPaging.update { it.copy(customersLimit = it.customersLimit + 50) }
    }

    private val companyDetailDebouncedFlow = _companyDetailPaging
        .debounce { p -> if (p.customerQuery.isBlank()) 0L else 200L }
        .distinctUntilChanged()

    private val companyPagedQueriesFlow: Flow<CompanyDetailPagedResult> = combine(
        companyDetailDebouncedFlow,
        repository.transactionCount.distinctUntilChanged(),
        operationalIndexesShared,
        repository.companyCustomerLinks.distinctUntilChanged(),
        repository.customers.map { it.size }.distinctUntilChanged()
    ) { paging, _, _, _, _ -> paging }
        .flatMapLatest { paging ->
            val companyId = paging.companyId
            if (companyId.isNullOrBlank()) {
                flowOf(CompanyDetailPagedResult())
            } else {
                flow {
                    val result = withContext(Dispatchers.IO) {
                        val txs = loadCompanyTransactionsUpTo(companyId, paging.txLimit + 1)
                        val advs = repository.getCompanyAdvancesPage(companyId, paging.advancesLimit + 1, 0)
                        val cols = repository.getCompanyCollectionsPage(companyId, paging.collectionsLimit + 1, 0)
                        val exps = repository.getCompanyExpensesPage(companyId, paging.expensesLimit + 1, 0)
                        val sets = repository.getCompanySettlementsPage(companyId, paging.settlementsLimit + 1, 0)
                        val custs = repository.searchCustomersForCompany(companyId, paging.customerQuery, paging.customersLimit + 1, 0)
                        val custCount = repository.countCustomersForCompany(companyId)
                        CompanyDetailPagedResult(
                            companyId = companyId,
                            customerQuery = paging.customerQuery,
                            transactions = txs.take(paging.txLimit),
                            transactionsHasMore = txs.size > paging.txLimit,
                            advances = advs.take(paging.advancesLimit),
                            advancesHasMore = advs.size > paging.advancesLimit,
                            collections = cols.take(paging.collectionsLimit),
                            collectionsHasMore = cols.size > paging.collectionsLimit,
                            expenses = exps.take(paging.expensesLimit),
                            expensesHasMore = exps.size > paging.expensesLimit,
                            settlements = sets.take(paging.settlementsLimit),
                            settlementsHasMore = sets.size > paging.settlementsLimit,
                            customers = custs.take(paging.customersLimit),
                            customersHasMore = custs.size > paging.customersLimit,
                            customerCount = custCount
                        )
                    }
                    emit(result)
                }
            }
        }

    private suspend fun loadCompanyTransactionsUpTo(companyId: String, totalLimit: Int): List<FinancialTransactionEntity> {
        val result = ArrayList<FinancialTransactionEntity>(totalLimit)
        var cursor: FinancialTransactionEntity? = null
        while (result.size < totalLimit) {
            val batchSize = minOf(100, totalLimit - result.size)
            val page = repository.getCompanyTransactionsPage(companyId, cursor, batchSize)
            if (page.isEmpty()) break
            result.addAll(page)
            if (page.size < batchSize) break
            cursor = page.last()
        }
        return result
    }

    val companyDetailState: StateFlow<CompanyDetailUiState> = combine(
        companyPagedQueriesFlow,
        companyDashboardsShared,
        operationalIndexesShared,
        ledgerDerivedShared,
        combine(
            currencyAndRatesShared,
            financialPrefsShared,
            appearancePrefsShared,
            repository.fiscalYears.distinctUntilChanged(),
            repository.dailyClosings.distinctUntilChanged()
        ) { fxSnap, (finPrefs, _), appPrefs, fys, closings ->
            CompanyDetailMeta(fxSnap, finPrefs, appPrefs, fys, closings)
        }
    ) { paged, (companies, dashboards), opIdx, ledger, meta ->
        val cid = paged.companyId
        val dashboard = dashboards.firstOrNull { it.company.id == cid }
        CompanyDetailUiState(
            companyId = cid,
            dashboard = dashboard,
            isLoading = false,
            evalCurrency = meta.finPrefs.evaluationCurrency.uppercase(),
            useArabicDigits = meta.appPrefs.useArabicDigits,
            hideBalances = meta.appPrefs.hideBalances,
            userFullName = meta.finPrefs.userFullName,
            userNationalId = meta.finPrefs.userNationalId,
            companies = companies,
            owners = ledger.owners,
            wallets = ledger.wallets,
            walletSourceBalances = ledger.walletSourceBalances,
            currencies = meta.fxSnap.currencies,
            exchangeRates = meta.fxSnap.rates,
            fiscalYears = meta.fys,
            dailyClosings = meta.closings,
            transactions = paged.transactions,
            transactionsHasMore = paged.transactionsHasMore,
            advances = paged.advances,
            advancesHasMore = paged.advancesHasMore,
            collections = paged.collections,
            collectionsHasMore = paged.collectionsHasMore,
            expenses = paged.expenses,
            expensesHasMore = paged.expensesHasMore,
            expenseSplitsByExpenseId = opIdx.splitsByExpense,
            settlements = paged.settlements,
            settlementsHasMore = paged.settlementsHasMore,
            handovers = opIdx.handoversByCompany[cid].orEmpty(),
            intercompanyFinancings = opIdx.intercompanyByCompany[cid].orEmpty(),
            intercompanySettlements = opIdx.intercompanySettlementsByCompany[cid].orEmpty(),
            customers = paged.customers,
            customersHasMore = paged.customersHasMore,
            customerSearchQuery = paged.customerQuery,
            customerCount = paged.customerCount
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CompanyDetailUiState())

    // ======================== 6. QUICK ENTRY UI STATE (V3 FIX 44–48) ========================
    private val descriptionCorpusShared: SharedFlow<PreIndexedDescriptionCorpus> =
        repository.transactionCount
            .distinctUntilChanged()
            .mapLatest {
                withContext(Dispatchers.Default) {
                    val sample = withContext(Dispatchers.IO) {
                        repository.searchTransactionsPage("", limit = 300)
                    }
                    SmartInputLearningEngine.buildDescriptionIndex(sample)
                }
            }
            .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    private val quickEntryCustomerAndHandoverCorpuses = combine(
        repository.customers.distinctUntilChanged(),
        operationalIndexesShared.map { it.activeCollections to it.activeHandovers }.distinctUntilChanged()
    ) { customers, (collections, handovers) ->
        val custCandidates = ArrayList<Triple<String, String, Long>>(customers.size + collections.size)
        customers.forEach { cust ->
            custCandidates += Triple(cust.fullName, cust.primaryPhone.ifBlank { "عميل مسجل" }, cust.createdAtEpochMs)
        }
        collections.forEach { col ->
            if (col.customerNameSnapshot.isNotBlank()) {
                custCandidates += Triple(col.customerNameSnapshot, "مقبوض سابق", col.collectedAtEpochMs)
            }
        }
        val handoverCandidates = handovers.map { h ->
            Triple(h.accountantName, "مستلم عهدة سابق", h.handedOverAtEpochMs)
        }
        Triple(
            customers,
            SmartInputLearningEngine.buildTextIndex(custCandidates),
            SmartInputLearningEngine.buildTextIndex(handoverCandidates)
        )
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    val quickEntryState: StateFlow<QuickEntryUiState> = combine(
        combine(
            draftStateShared,
            evalCurrencyFlow,
            appearancePrefsShared,
            _draftSaveStatusMessage,
            _inFlightOperationKeys.map { OperationKey.SaveTransactionLoading.key in it }.distinctUntilChanged()
        ) { draftPrefs, evalCur, app, draftMsg, isSavingTx ->
            QuickEntryPrefsBundle(draftPrefs, evalCur, app, draftMsg, isSavingTx)
        },
        combine(
            ledgerDerivedShared,
            currencyAndRatesShared,
            repository.companies.distinctUntilChanged(),
            repository.categories.distinctUntilChanged(),
            repository.favoriteTemplates.distinctUntilChanged()
        ) { ledger, fxSnap, companies, categories, favs ->
            QuickEntryRefBundle(ledger, fxSnap, companies, categories, favs)
        },
        combine(
            descriptionCorpusShared,
            quickEntryCustomerAndHandoverCorpuses,
            repository.companyCustomerLinks.distinctUntilChanged(),
            repository.fiscalYears.map { it.firstOrNull { fy -> fy.status == FiscalYearStatus.OPEN } }.distinctUntilChanged(),
            repository.dailyClosings.distinctUntilChanged()
        ) { descCorpus, custTuple, links, activeFy, closings ->
            QuickEntryCorpusBundle(descCorpus, custTuple.first, custTuple.second, custTuple.third, links, activeFy, closings)
        }
    ) { prefs, ref, corpus ->
        QuickEntryUiState(
            isLoaded = true,
            evalCurrency = prefs.evalCur,
            useArabicDigits = prefs.app.useArabicDigits,
            hideBalances = prefs.app.hideBalances,
            savedDraft = TransactionEntryDraft.decode(prefs.draftPrefs.savedTransactionDraftRaw),
            lastCompanyId = prefs.draftPrefs.lastCompanyId,
            lastWalletId = prefs.draftPrefs.lastWalletId,
            lastCurrencyCode = prefs.draftPrefs.lastCurrencyCode,
            lastCategoryId = prefs.draftPrefs.lastCategoryId,
            companies = ref.companies,
            owners = ref.ledger.owners,
            currencies = ref.fxSnap.currencies,
            exchangeRates = ref.fxSnap.rates,
            categories = ref.categories,
            lightweightWallets = ref.ledger.lightweightWallets,
            wallets = ref.ledger.wallets,
            walletSourceBalances = ref.ledger.walletSourceBalances,
            customers = corpus.customers,
            companyCustomerLinks = corpus.links,
            favoriteTemplates = ref.favorites,
            descriptionCorpus = corpus.descriptionCorpus,
            customerCorpus = corpus.customerCorpus,
            handoverCorpus = corpus.handoverCorpus,
            activeFiscalYear = corpus.activeFiscalYear,
            dailyClosings = corpus.dailyClosings,
            isSavingTransaction = prefs.isSavingTx,
            draftSaveStatusMessage = prefs.draftMsg
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), QuickEntryUiState())

    // ======================== 7. PERSONAL FINANCE UI STATE (V3 FIX 51) ========================
    private val projectSpendMapShared: Flow<Map<String, Map<String, BigDecimal>>> = combine(
        repository.projects.distinctUntilChanged(),
        repository.transactionCount.distinctUntilChanged()
    ) { projects, _ -> projects }
        .mapLatest { projects ->
            if (projects.isEmpty()) {
                emptyMap()
            } else {
                withContext(Dispatchers.IO) {
                    val map = linkedMapOf<String, Map<String, BigDecimal>>()
                    for (p in projects) {
                        val perCur = repository.getProjectSpendByCurrency(p.id)
                        if (perCur.isNotEmpty()) map[p.id] = perCur
                    }
                    map
                }
            }
        }
        .flowOn(Dispatchers.Default)

    val personalFinanceState: StateFlow<PersonalFinanceUiState> = combine(
        combine(
            financialValuationShared,
            monthlyStatsShared,
            ledgerDerivedShared,
            currencyAndRatesShared,
            appearancePrefsShared
        ) { valSnap, monthSnap, ledger, fxSnap, app ->
            PersonalBaseBundle(valSnap, monthSnap, ledger, fxSnap, app)
        },
        combine(
            repository.categories.distinctUntilChanged(),
            repository.savingGoals.distinctUntilChanged(),
            repository.obligations.distinctUntilChanged(),
            repository.projects.distinctUntilChanged(),
            projectSpendMapShared
        ) { cats, goals, obs, projects, projSpend ->
            PersonalEntitiesBundle(cats, goals, obs, projects, projSpend)
        },
        repository.fiscalYears.map { it.firstOrNull { fy -> fy.status == FiscalYearStatus.OPEN } }.distinctUntilChanged()
    ) { base, ents, activeFy ->
        PersonalFinanceUiState(
            isLoaded = true,
            evalCurrency = base.valSnap.evalCurrency,
            useArabicDigits = base.app.useArabicDigits,
            hideBalances = base.app.hideBalances,
            personalCash = base.valSnap.personalCash,
            availableToSpend = base.valSnap.availableToSpend,
            totalSavingsAllocated = base.valSnap.totalSavingsAllocated,
            personalCashByCurrency = base.ledger.personalCashByCurrency,
            savingsAllocatedByCurrency = base.valSnap.savingsByCurrency,
            wallets = base.ledger.wallets,
            walletSourceBalances = base.ledger.walletSourceBalances,
            currencies = base.fxSnap.currencies,
            exchangeRates = base.fxSnap.rates,
            categories = ents.categories,
            budgets = base.monthSnap.budgets,
            savingGoals = ents.goals,
            obligations = ents.obligations,
            projects = ents.projects,
            projectSpendByCurrency = ents.projectSpend,
            owners = base.ledger.owners,
            activeFiscalYear = activeFy
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PersonalFinanceUiState())

    // ======================== 8. DEBT UI STATE (V3 FIX 50) ========================
    private val _selectedDebtId = MutableStateFlow<String?>(null)

    fun selectDebtForDetail(debtId: String?) {
        _selectedDebtId.value = debtId
    }

    private val selectedDebtPaymentsFlow: Flow<List<DebtPaymentEntity>> = _selectedDebtId
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(emptyList())
            else repository.observeDebtPaymentsForDebt(id)
        }
        .distinctUntilChanged()

    private val debtCounterpartyCorpusFlow: Flow<PreIndexedTextCorpus> = combine(
        repository.debts.distinctUntilChanged(),
        repository.customers.distinctUntilChanged()
    ) { debts, customers ->
        val candidates = ArrayList<Triple<String, String, Long>>(debts.size + customers.size)
        debts.forEach { d ->
            if (d.counterpartyName.isNotBlank()) {
                candidates += Triple(d.counterpartyName, d.direction.labelAr, d.createdAtEpochMs)
            }
        }
        customers.forEach { c ->
            candidates += Triple(c.fullName, c.primaryPhone.ifBlank { "عميل" }, c.createdAtEpochMs)
        }
        SmartInputLearningEngine.buildTextIndex(candidates)
    }.flowOn(Dispatchers.Default)

    val debtState: StateFlow<DebtUiState> = combine(
        combine(
            repository.debts.distinctUntilChanged(),
            _selectedDebtId,
            selectedDebtPaymentsFlow,
            debtCounterpartyCorpusFlow,
            financialValuationShared
        ) { debts, selId, selPayments, corpus, valSnap ->
            DebtMainBundle(debts, selId, selPayments, corpus, valSnap)
        },
        combine(
            ledgerDerivedShared,
            currencyAndRatesShared,
            repository.companies.distinctUntilChanged(),
            repository.customers.distinctUntilChanged()
        ) { ledger, fxSnap, companies, customers ->
            Quad(ledger, fxSnap, companies, customers)
        },
        combine(
            financialPrefsShared,
            appearancePrefsShared,
            _inFlightOperationKeys.map { OperationKey.SaveDebtLoading.key in it }.distinctUntilChanged()
        ) { (finPrefs, _), app, savingDebt ->
            Triple(finPrefs, app, savingDebt)
        }
    ) { main, ref, uiMeta ->
        DebtUiState(
            isLoaded = true,
            evalCurrency = main.valSnap.evalCurrency,
            useArabicDigits = uiMeta.second.useArabicDigits,
            hideBalances = uiMeta.second.hideBalances,
            userFullName = uiMeta.first.userFullName,
            userNationalId = uiMeta.first.userNationalId,
            debts = main.debts,
            selectedDebtId = main.selectedDebtId,
            selectedDebtPayments = main.selectedPayments,
            totalPersonalReceivables = main.valSnap.totalReceivables,
            totalPersonalLiabilities = main.valSnap.totalLiabilities,
            companies = ref.third,
            owners = ref.first.owners,
            wallets = ref.first.wallets,
            walletSourceBalances = ref.first.walletSourceBalances,
            currencies = ref.second.currencies,
            exchangeRates = ref.second.rates,
            customers = ref.fourth,
            counterpartyCorpus = main.corpus,
            isSavingDebt = uiMeta.third
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DebtUiState())

    // ======================== 9. GOLD PORTFOLIO UI STATE (V3 FIX 51) ========================
    val goldPortfolioState: StateFlow<GoldPortfolioUiState> = combine(
        goldValuationShared,
        ledgerDerivedShared,
        currencyAndRatesShared,
        appearancePrefsShared,
        _inFlightOperationKeys.map { key ->
            OperationKey.SaveTransactionLoading.key in key || OperationKey.Custom("save_gold").key in key
        }.distinctUntilChanged()
    ) { goldSnap, ledger, fxSnap, app, savingGold ->
        GoldPortfolioUiState(
            isLoaded = true,
            evalCurrency = goldSnap.evalCurrency,
            useArabicDigits = app.useArabicDigits,
            hideBalances = app.hideBalances,
            goldLots = goldSnap.goldLots,
            goldDisposals = goldSnap.goldDisposals,
            goldPrices = goldSnap.goldPrices,
            goldSummary = goldSnap.goldSummary,
            latestPricePer24kGram = goldSnap.latestPricePer24kGram,
            wallets = ledger.wallets,
            walletSourceBalances = ledger.walletSourceBalances,
            currencies = fxSnap.currencies,
            exchangeRates = fxSnap.rates,
            isSavingGold = savingGold
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), GoldPortfolioUiState())

    // ======================== 10. REPORTS UI STATE (V3 FIX 52: ON-DEMAND CACHED) ========================
    private data class CachedTrialBalanceReport(
        val computedForRevision: Long = -1L,
        val trialBalanceRows: List<ReportingEngine.TrialBalanceRow> = emptyList(),
        val functionalTrialBalanceRows: List<ReportingEngine.FunctionalTrialBalanceRow> = emptyList(),
        val originalCurrencyBalanceRows: List<ReportingEngine.OriginalCurrencyBalanceRow> = emptyList(),
        val isTrialBalanceBalanced: Boolean = true,
        val errorMessage: String? = null
    )

    private val _cachedTrialBalance = MutableStateFlow(CachedTrialBalanceReport())
    private val _isComputingReports = MutableStateFlow(false)
    private val reportsMutex = Mutex()

    fun ensureReportsComputed(force: Boolean = false) {
        viewModelScope.launch(Dispatchers.Default) {
            reportsMutex.withLock {
                val initialSnap = ledgerDerivedShared.first()
                val currentRev = initialSnap.revision
                val current = _cachedTrialBalance.value
                if (!force && current.computedForRevision == currentRev && current.errorMessage == null && currentRev >= 0L) {
                    return@withLock
                }
                _isComputingReports.value = true
                try {
                    val ledgerSnap = ledgerDerivedShared.first()
                    val startRev = ledgerSnap.revision
                    val ownerMap = ledgerSnap.ownerMap
                    val functionalRows = ledgerSnap.index.buildFunctionalTrialBalance(ownerMap)
                    val originalRows = ledgerSnap.index.buildOriginalCurrencyBalances(ownerMap)
                    val legacyRows = functionalRows.map {
                        ReportingEngine.TrialBalanceRow(
                            accountRole = it.accountRole,
                            ownerName = it.ownerName,
                            currencyCode = it.functionalCurrencyCode,
                            totalDebit = it.totalFunctionalDebit,
                            totalCredit = it.totalFunctionalCredit
                        )
                    }
                    // Verify dataRevision did not advance mid-computation
                    val latestRev = ledgerDerivedShared.first().revision
                    if (latestRev != startRev) {
                        val refreshedSnap = ledgerDerivedShared.first()
                        val refOwnerMap = refreshedSnap.ownerMap
                        val refFunc = refreshedSnap.index.buildFunctionalTrialBalance(refOwnerMap)
                        val refOrig = refreshedSnap.index.buildOriginalCurrencyBalances(refOwnerMap)
                        val refLegacy = refFunc.map {
                            ReportingEngine.TrialBalanceRow(
                                accountRole = it.accountRole,
                                ownerName = it.ownerName,
                                currencyCode = it.functionalCurrencyCode,
                                totalDebit = it.totalFunctionalDebit,
                                totalCredit = it.totalFunctionalCredit
                            )
                        }
                        _cachedTrialBalance.value = CachedTrialBalanceReport(
                            computedForRevision = refreshedSnap.revision,
                            trialBalanceRows = refLegacy,
                            functionalTrialBalanceRows = refFunc,
                            originalCurrencyBalanceRows = refOrig,
                            isTrialBalanceBalanced = refreshedSnap.index.isFunctionalTrialBalanceBalanced,
                            errorMessage = null
                        )
                    } else {
                        _cachedTrialBalance.value = CachedTrialBalanceReport(
                            computedForRevision = startRev,
                            trialBalanceRows = legacyRows,
                            functionalTrialBalanceRows = functionalRows,
                            originalCurrencyBalanceRows = originalRows,
                            isTrialBalanceBalanced = ledgerSnap.index.isFunctionalTrialBalanceBalanced,
                            errorMessage = null
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    _cachedTrialBalance.value = _cachedTrialBalance.value.copy(
                        errorMessage = e.message ?: "تعذر حساب ميزان المراجعة"
                    )
                } finally {
                    _isComputingReports.value = false
                }
            }
        }
    }

    val reportsState: StateFlow<ReportsUiState> = combine(
        combine(
            _cachedTrialBalance,
            _isComputingReports,
            ledgerDerivedShared,
            companyDashboardsShared,
            currencyAndRatesShared
        ) { cachedTb, computing, ledger, (companies, dashboards), fxSnap ->
            ReportsCoreBundle(cachedTb, computing, ledger, companies, dashboards, fxSnap)
        },
        combine(
            repository.reportSnapshots.distinctUntilChanged(),
            repository.dailyClosings.distinctUntilChanged(),
            repository.yearClosings.distinctUntilChanged(),
            repository.fiscalYears.distinctUntilChanged(),
            repository.auditLogs.distinctUntilChanged()
        ) { snaps, dc, yc, fys, logs ->
            ReportsHistoryBundle(snaps, dc, yc, fys, logs)
        },
        combine(
            repository.reconciliations.distinctUntilChanged(),
            repository.allIntegrityConflicts.distinctUntilChanged(),
            _integrityReport,
            _isRunningIntegrityCheck,
            combine(
                financialPrefsShared,
                appearancePrefsShared,
                _inFlightOperationKeys.map { OperationKey.ExportReportLoading.key in it }.distinctUntilChanged()
            ) { (fin, _), app, exporting -> Triple(fin, app, exporting) }
        ) { recs, conflicts, intReport, runningInt, (fin, app, exporting) ->
            ReportsTailBundle(recs, conflicts, intReport, runningInt, fin, app, exporting)
        }
    ) { core, hist, tail ->
        ReportsUiState(
            dataRevision = core.ledger.revision,
            computedForRevision = core.cachedTb.computedForRevision,
            isComputingReports = core.computing,
            reportsError = core.cachedTb.errorMessage,
            isExporting = tail.isExporting,
            evalCurrency = tail.fin.evaluationCurrency.uppercase(),
            useArabicDigits = tail.app.useArabicDigits,
            hideBalances = tail.app.hideBalances,
            userFullName = tail.fin.userFullName,
            userNationalId = tail.fin.userNationalId,
            trialBalanceRows = core.cachedTb.trialBalanceRows,
            functionalTrialBalanceRows = core.cachedTb.functionalTrialBalanceRows,
            originalCurrencyBalanceRows = core.cachedTb.originalCurrencyBalanceRows,
            isTrialBalanceBalanced = core.cachedTb.isTrialBalanceBalanced,
            reportSnapshots = hist.reportSnapshots,
            dailyClosings = hist.dailyClosings,
            yearClosings = hist.yearClosings,
            fiscalYears = hist.fiscalYears,
            auditLogs = hist.auditLogs,
            reconciliations = tail.reconciliations,
            companies = core.companies,
            companyDashboards = core.dashboards,
            owners = core.ledger.owners,
            currencies = core.fxSnap.currencies,
            exchangeRates = core.fxSnap.rates,
            wallets = core.ledger.wallets,
            walletSourceBalances = core.ledger.walletSourceBalances,
            integrityReport = tail.integrityReport,
            integrityConflicts = tail.integrityConflicts,
            isRunningIntegrityCheck = tail.isRunningIntegrityCheck
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReportsUiState())

    val cashReconciliationState: StateFlow<CashReconciliationUiState> = combine(
        ledgerDerivedShared,
        currencyAndRatesShared,
        repository.companies.distinctUntilChanged(),
        repository.reconciliations.distinctUntilChanged(),
        combine(financialPrefsShared, appearancePrefsShared) { (fin, _), app -> fin to app }
    ) { ledger, fxSnap, companies, recs, (fin, app) ->
        CashReconciliationUiState(
            wallets = ledger.wallets,
            walletSourceBalances = ledger.walletSourceBalances,
            currencies = fxSnap.currencies,
            owners = ledger.owners,
            companies = companies,
            reconciliations = recs,
            evalCurrency = fin.evaluationCurrency.uppercase(),
            useArabicDigits = app.useArabicDigits,
            ledgerRevision = ledger.revision
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CashReconciliationUiState())

    // ======================== 11. SETTINGS UI STATE ========================
    val settingsState: StateFlow<SettingsUiState> = combine(
        combine(
            financialPrefsShared,
            appearancePrefsShared,
            securityPrefsShared,
            currencyAndRatesShared,
            ledgerDerivedShared
        ) { (fin, _), app, (sec, _), fxSnap, ledger ->
            SettingsBaseBundle(fin, app, sec, fxSnap, ledger)
        },
        combine(
            repository.companies.distinctUntilChanged(),
            repository.fiscalYears.distinctUntilChanged(),
            repository.yearClosings.distinctUntilChanged(),
            repository.dailyClosings.distinctUntilChanged(),
            combine(
                _integrityReport,
                repository.allIntegrityConflicts.distinctUntilChanged(),
                _isRunningIntegrityCheck
            ) { a, b, c -> Triple(a, b, c) }
        ) { companies, fys, yc, dc, (intReport, conflicts, runningInt) ->
            SettingsMetaBundle(companies, fys, yc, dc, intReport, conflicts, runningInt)
        }
    ) { base, meta ->
        SettingsUiState(
            financialPrefs = base.fin,
            appearancePrefs = base.app,
            securityPrefs = base.sec,
            currencies = base.fxSnap.currencies,
            exchangeRates = base.fxSnap.rates,
            fiscalYears = meta.fiscalYears,
            yearClosings = meta.yearClosings,
            dailyClosings = meta.dailyClosings,
            wallets = base.ledger.wallets,
            walletSourceBalances = base.ledger.walletSourceBalances,
            owners = base.ledger.owners,
            companies = meta.companies,
            integrityReport = meta.integrityReport,
            integrityConflicts = meta.integrityConflicts,
            isRunningIntegrityCheck = meta.isRunningIntegrityCheck
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsUiState())

    // ======================== 12. BACKUP UI STATE ========================
    val backupState: StateFlow<BackupUiState> = combine(
        backupPrefsShared,
        repository.backupHistory.distinctUntilChanged(),
        _inFlightOperationKeys
    ) { backupPrefs, history, inFlight ->
        BackupUiState(
            backupPrefs = backupPrefs,
            backupHistory = history,
            isRestoring = OperationKey.RestoreLoading.key in inFlight,
            isExportingBackup = OperationKey.Custom("export_backup").key in inFlight
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BackupUiState())

    // ======================== BACKWARD-COMPATIBILITY `uiState` ========================
    // Composes strictly from the decoupled screen states & cached indexes WITHOUT triggering
    // extra ledger scans, eager trial-balance calculations, or observeAllTransactions().
    val uiState: StateFlow<HesabatiUiState> = combine(
        combine(appShellState, dashboardState, personalFinanceState, goldPortfolioState) { shell, dash, pers, gold ->
            Quad(shell, dash, pers, gold)
        },
        combine(reportsState, debtState, transactionsState, quickEntryState) { rep, debt, txState, entry ->
            Quad(rep, debt, txState, entry)
        },
        combine(backupState, operationalIndexesShared, companyDetailState) { bak, opIdx, compDet ->
            Triple(bak, opIdx, compDet)
        }
    ) { q1, q2, t3 ->
        val shell = q1.first
        val dash = q1.second
        val pers = q1.third
        val gold = q1.fourth
        val rep = q2.first
        val debt = q2.second
        val txState = q2.third
        val entry = q2.fourth
        val bak = t3.first
        val opIdx = t3.second

        val legacyPrefs = AppPreferencesState(
            onboardingCompleted = shell.financialPrefs.onboardingCompleted,
            evaluationCurrency = shell.financialPrefs.evaluationCurrency,
            darkMode = shell.appearancePrefs.darkMode,
            useArabicDigits = shell.appearancePrefs.useArabicDigits,
            hideBalances = shell.appearancePrefs.hideBalances,
            blockScreenshots = shell.securityPrefs.blockScreenshots,
            pinEnabled = shell.securityPrefs.pinEnabled,
            biometricEnabled = shell.securityPrefs.biometricEnabled,
            autoLockMinutes = shell.securityPrefs.autoLockMinutes,
            failedPinAttempts = shell.securityPrefs.failedPinAttempts,
            pinLockoutUntilEpochMs = shell.securityPrefs.pinLockoutUntilEpochMs,
            lastCompanyId = entry.lastCompanyId,
            lastWalletId = entry.lastWalletId,
            lastCurrencyCode = entry.lastCurrencyCode,
            lastCategoryId = entry.lastCategoryId,
            dailyReminderHour = bak.backupPrefs.dailyReminderHour,
            dailyBackupEnabled = bak.backupPrefs.dailyBackupEnabled,
            hasAutoBackupPassphrase = bak.backupPrefs.hasAutoBackupPassphrase,
            backupSafUri = bak.backupPrefs.backupSafUri,
            backupSafLastError = bak.backupPrefs.backupSafLastError,
            lockScreenHideNotificationDetails = shell.securityPrefs.lockScreenHideNotificationDetails,
            userFullName = shell.financialPrefs.userFullName,
            userNationalId = shell.financialPrefs.userNationalId,
            savedTransactionDraftRaw = entry.savedDraft?.encode().orEmpty()
        )

        HesabatiUiState(
            isLoaded = shell.isLoaded,
            prefs = legacyPrefs,
            isLocked = shell.isLocked,
            activeFiscalYear = dash.activeFiscalYear,
            fiscalYears = rep.fiscalYears,
            owners = dash.owners,
            companies = rep.companies,
            companyDashboards = dash.companyDashboards,
            wallets = dash.wallets,
            walletSourceBalances = entry.walletSourceBalances,
            currencies = dash.currencies,
            exchangeRates = dash.exchangeRates,
            transactions = txState.items,
            customers = entry.customers,
            companyCustomerLinks = entry.companyCustomerLinks,
            advances = opIdx.activeAdvances,
            collections = opIdx.activeCollections,
            companyExpenses = opIdx.activeCompanyExpenses,
            expenseSplits = opIdx.activeExpenseSplits,
            handovers = opIdx.activeHandovers,
            settlements = opIdx.activeSettlements,
            intercompanyFinancings = opIdx.activeIntercompanyFinancings,
            intercompanySettlements = opIdx.activeIntercompanySettlements,
            categories = pers.categories,
            obligations = pers.obligations,
            budgets = pers.budgets,
            savingGoals = pers.savingGoals,
            projects = pers.projects,
            projectSpendByCurrency = pers.projectSpendByCurrency,
            goldLots = gold.goldLots,
            goldDisposals = gold.goldDisposals,
            goldPrices = gold.goldPrices,
            goldSummary = gold.goldSummary,
            debts = debt.debts,
            debtPayments = debt.selectedDebtPayments,
            reconciliations = rep.reconciliations,
            dailyClosings = rep.dailyClosings,
            yearClosings = rep.yearClosings,
            reportSnapshots = rep.reportSnapshots,
            auditLogs = rep.auditLogs,
            backupHistory = bak.backupHistory,
            favoriteTemplates = entry.favoriteTemplates,
            trialBalanceRows = rep.trialBalanceRows,
            functionalTrialBalanceRows = rep.functionalTrialBalanceRows,
            originalCurrencyBalanceRows = rep.originalCurrencyBalanceRows,
            isTrialBalanceBalanced = rep.isTrialBalanceBalanced,
            evalCurrency = dash.evalCurrency,
            netWorth = dash.netWorth,
            personalCash = dash.personalCash,
            availableToSpend = dash.availableToSpend,
            totalSavingsAllocated = dash.totalSavingsAllocated,
            totalCompanyFundsInCustody = dash.totalCompanyFundsInCustody,
            totalPendingSettlements = dash.totalPendingSettlements,
            totalPersonalReceivables = dash.totalPersonalReceivables,
            totalPersonalLiabilities = dash.totalPersonalLiabilities,
            monthlyIncome = dash.monthlyIncome,
            monthlyExpense = dash.monthlyExpense,
            todayIncome = dash.todayIncome,
            todayExpense = dash.todayExpense,
            todayCollectionsCount = dash.todayCollectionsCount,
            isValuationComplete = dash.isValuationComplete,
            unconvertedBalances = dash.unconvertedBalances,
            missingRateCurrencies = dash.missingRateCurrencies,
            personalCashByCurrency = dash.personalCashByCurrency,
            savingsAllocatedByCurrency = dash.savingsAllocatedByCurrency,
            personalReceivablesFromCompaniesByCurrency = dash.personalReceivablesFromCompaniesByCurrency,
            expensesByCategoryThisMonth = dash.expensesByCategoryThisMonth,
            insights = dash.insights,
            savedDraft = entry.savedDraft,
            operationState = shell.operationState,
            integrityReport = rep.integrityReport,
            integrityConflicts = rep.integrityConflicts,
            isRunningIntegrityCheck = rep.isRunningIntegrityCheck,
            inFlightOperationKeys = shell.inFlightOperationKeys,
            snackbarMessage = shell.snackbarMessage
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HesabatiUiState())

    // ======================== USER ACTIONS ========================

    fun clearSnackbar() { _snackbar.value = null }
    fun clearOperationState() { _operationState.value = OperationState.Idle }
    fun showMessage(msg: String) { _snackbar.value = msg }
    fun unlockSession() { _isUnlockedSession.value = true }
    fun lockSession() { _isUnlockedSession.value = false }
    fun clearDraftStatusMessage() { _draftSaveStatusMessage.value = null }

    /**
     * V3 FIX 55: Operation-scoped single-flight async executor.
     * Supports typed [OperationKey] so saving in one screen never locks unrelated screens,
     * blocks only during critical DB swap maintenance, and never swallows [CancellationException].
     */
    fun runOperation(
        operationKey: OperationKey,
        successMsg: String? = null,
        loadingLabel: String = "جاري الحفظ...",
        isCriticalMaintenance: Boolean = false,
        onResult: ((Result<Unit>) -> Unit)? = null,
        block: suspend () -> Unit
    ) {
        if (isCriticalMaintenance) {
            _isCriticalMaintenanceRunning.value = true
        }
        runSafely(
            successMsg = successMsg,
            loadingLabel = loadingLabel,
            operationKey = operationKey.key,
            onResult = { res ->
                if (isCriticalMaintenance) {
                    _isCriticalMaintenanceRunning.value = false
                }
                onResult?.invoke(res)
            },
            block = block
        )
    }

    fun runSafely(
        successMsg: String? = null,
        loadingLabel: String = "جاري الحفظ...",
        operationKey: String? = null,
        onResult: ((Result<Unit>) -> Unit)? = null,
        block: suspend () -> Unit
    ) {
        if (_isCriticalMaintenanceRunning.value && operationKey != OperationKey.RestoreLoading.key) {
            _snackbar.value = "تُجرى صيانة حرجة لقاعدة البيانات حالياً — يرجى الانتظار لحين اكتمالها"
            return
        }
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
            val loadingState = OperationState.Loading(loadingLabel)
            _operationState.value = loadingState
            if (operationKey != null) {
                _operationStatesByKey.update { it + (operationKey to loadingState) }
            }
            try {
                block()
                if (successMsg != null) {
                    val s = OperationState.Success(successMsg)
                    _operationState.value = s
                    if (operationKey != null) {
                        _operationStatesByKey.update { it + (operationKey to s) }
                    }
                    _snackbar.value = successMsg
                } else {
                    _operationState.value = OperationState.Idle
                    if (operationKey != null) {
                        _operationStatesByKey.update { it - operationKey }
                    }
                }
                if (onResult != null) {
                    withContext(Dispatchers.Main) { onResult(Result.success(Unit)) }
                }
            } catch (ce: CancellationException) {
                _operationState.value = OperationState.Idle
                if (operationKey != null) {
                    _operationStatesByKey.update { it - operationKey }
                }
                throw ce
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "حدث خطأ غير متوقع"
                val errState = when (e) {
                    is IllegalArgumentException -> OperationState.ValidationError(msg)
                    is AccountingException -> OperationState.AccountingError(msg)
                    is BackupException -> OperationState.BackupError(msg)
                    is StaleDatabaseGenerationException -> OperationState.DatabaseError(msg)
                    is SQLiteException -> OperationState.DatabaseError("خطأ في قاعدة البيانات المحلية: $msg")
                    else -> OperationState.DatabaseError(msg)
                }
                _operationState.value = errState
                if (operationKey != null) {
                    _operationStatesByKey.update { it + (operationKey to errState) }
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
        val opKey = OperationKey.IntegrityAuditLoading.key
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

    fun resolveIntegrityConflict(
        command: HesabatiRepository.RemediationCommand,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) = runSafely(
        successMsg = "تم توثيق معالجة التعارض والتحقق من سلامة الدفتر",
        loadingLabel = "جاري توثيق المعالجة وإعادة الفحص...",
        operationKey = "resolve_conflict_${command.conflictId}",
        onResult = onResult
    ) {
        repository.resolveIntegrityConflict(command)
        _integrityReport.value = repository.runIntegrityAudit()
    }

    fun reconcileWalletCash(
        walletId: String,
        ownerId: String,
        currencyCode: String,
        fundingSourceType: FundingSourceType,
        actualCountedBalance: BigDecimal,
        denominationsJson: String = "",
        reason: String = "",
        notes: String = "",
        postAdjustmentNow: Boolean = false,
        idempotencyKey: String,
        allowAutoReleaseSavings: Boolean = false,
        expectedBookBalanceFromUi: BigDecimal? = null,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) = runSafely(
        successMsg = if (postAdjustmentNow) "تم اعتماد الجرد النقدي وترحيل قيد التسوية بنجاح" else "تم تسجيل نتيجة الجرد النقدي بنجاح",
        loadingLabel = "جاري التحقق من الرصيد الدفتري وحفظ الجرد...",
        operationKey = OperationKey.ReconciliationLoading.key,
        onResult = onResult
    ) {
        repository.reconcileWalletCash(
            walletId = walletId,
            ownerId = ownerId,
            currencyCode = currencyCode,
            fundingSourceType = fundingSourceType,
            actualCountedBalance = actualCountedBalance,
            denominationsJson = denominationsJson,
            reason = reason,
            notes = notes,
            postAdjustmentNow = postAdjustmentNow,
            idempotencyKey = idempotencyKey,
            allowAutoReleaseSavings = allowAutoReleaseSavings,
            expectedBookBalanceFromUi = expectedBookBalanceFromUi
        )
    }

    fun createCurrency(
        code: String,
        nameAr: String,
        nameEn: String,
        symbol: String,
        decimals: Int,
        denominationsCsv: String,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) = runSafely(
        successMsg = "تمت إضافة العملة ($code) بنجاح",
        operationKey = OperationKey.CurrencyMutationLoading.key,
        onResult = onResult
    ) {
        repository.createCurrency(
            code = code,
            nameAr = nameAr,
            nameEn = nameEn,
            symbol = symbol,
            decimals = decimals,
            denominationsCsv = denominationsCsv,
            isCustom = true
        )
    }

    fun updateCurrencyMetadata(
        code: String,
        nameAr: String? = null,
        nameEn: String? = null,
        symbol: String? = null,
        denominationsCsv: String? = null,
        isActive: Boolean? = null,
        decimalPlaces: Int? = null,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) = runSafely(
        successMsg = "تم تحديث بيانات العملة ($code)",
        operationKey = OperationKey.CurrencyMutationLoading.key,
        onResult = onResult
    ) {
        repository.updateCurrencyMetadata(
            code = code,
            nameAr = nameAr,
            nameEn = nameEn,
            symbol = symbol,
            denominationsCsv = denominationsCsv,
            isActive = isActive,
            decimalPlaces = decimalPlaces
        )
    }

    fun toggleHideBalances() = runSafely { securityManager.toggleHideBalances() }
    fun setDarkMode(enabled: Boolean) = runSafely { securityManager.setDarkMode(enabled) }
    fun setArabicDigits(enabled: Boolean) = runSafely { securityManager.setArabicDigits(enabled) }
    fun setEvaluationCurrency(code: String) = runSafely("تم تغيير عملة التقييم إلى $code") { securityManager.setEvaluationCurrency(code) }
    fun setBlockScreenshots(enabled: Boolean) = runSafely { securityManager.setBlockScreenshots(enabled) }
    fun setBiometricEnabled(
        enabled: Boolean,
        authenticatedPin: String? = null,
        biometricVerified: Boolean = false
    ) = runSafely {
        securityManager.setBiometricEnabled(
            enabled = enabled,
            authenticatedPin = authenticatedPin,
            biometricVerified = biometricVerified
        )
    }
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
            } catch (ce: CancellationException) {
                throw ce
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
        if (uri != null) "تم ربط مجلد التصدير الخارجي للنسخ الاحتياطائي التلقائي" else "تم إلغاء ربط مجلد التصدير الخارجي"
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

    fun restoreBackupFromUri(uri: Uri, passphrase: String, onRestored: () -> Unit) = runOperation(
        operationKey = OperationKey.RestoreLoading,
        successMsg = "تم استعادة النسخة الاحتياطية والتحقق من سلامتها بنجاح",
        loadingLabel = "جاري فحص واستعادة النسخة الاحتياطية...",
        isCriticalMaintenance = true,
        onResult = { res -> if (res.isSuccess) onRestored() }
    ) {
        backupEngine.restoreFromUri(uri, passphrase)
    }

    fun setUserLegalIdentity(fullName: String, nationalId: String = "") = runSafely("تم حفظ بياناتك القانونية للتوثيق") {
        securityManager.setUserLegalIdentity(fullName, nationalId)
    }

    /**
     * V3 FIX 46: Debounced single-writer draft saver with generation token & identical-content deduplication.
     * - When [debounceMs] > 0, waits [debounceMs] before persisting on Dispatchers.IO.
     * - Checks `draftGeneration.get() == expectedGen` inside [draftMutex] so a late write never resurrects
     *   a draft cleared after transaction save.
     * - Never writes duplicate DataStore updates if serialized draft equals [lastPersistedDraftRaw].
     * - Displays confirmation status ONLY after disk persistence completes.
     */
    fun saveTransactionDraft(
        draft: TransactionEntryDraft,
        showToast: Boolean = true,
        debounceMs: Long = if (showToast) 0L else 700L
    ) {
        val expectedGen = draftGeneration.get()
        draftOperationJob?.cancel()
        draftOperationJob = viewModelScope.launch(Dispatchers.IO) {
            if (debounceMs > 0L) delay(debounceMs)
            draftMutex.withLock {
                if (draftGeneration.get() != expectedGen) return@withLock
                try {
                    if (draft.hasMeaningfulContent()) {
                        val encoded = draft.encode()
                        if (encoded != lastPersistedDraftRaw) {
                            securityManager.saveTransactionDraft(encoded)
                            lastPersistedDraftRaw = encoded
                            draftPersistCount.incrementAndGet()
                        }
                        _draftSaveStatusMessage.value = "تم حفظ المسودة"
                        if (showToast) _snackbar.value = "تم حفظ القيد كمسودة للرجوع إليه لاحقاً"
                    } else if (lastPersistedDraftRaw != "") {
                        securityManager.clearTransactionDraft()
                        lastPersistedDraftRaw = ""
                        _draftSaveStatusMessage.value = null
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
        draftGeneration.incrementAndGet()
        draftOperationJob?.cancel()
        draftOperationJob = viewModelScope.launch(Dispatchers.IO) {
            draftMutex.withLock {
                try {
                    securityManager.clearTransactionDraft()
                    lastPersistedDraftRaw = ""
                    _draftSaveStatusMessage.value = null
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
        draftGeneration.incrementAndGet()
        draftOperationJob?.cancel()
        draftMutex.withLock {
            securityManager.clearTransactionDraft()
            lastPersistedDraftRaw = ""
            _draftSaveStatusMessage.value = null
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

    private fun sortCurrenciesForDisplay(raw: List<CurrencyEntity>): List<CurrencyEntity> = raw.sortedWith(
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
    )

    // ======================== INTERNAL BUNDLE CLASSES ========================
    private data class OperationalTailRaw(
        val handovers: List<HandoverEntity>,
        val settlements: List<SettlementEntity>,
        val icf: List<IntercompanyFinancingEntity>,
        val ics: List<IntercompanySettlementEntity>,
        val reports: List<ReportSnapshotEntity>
    )

    private data class ShellPrefsBundle(
        val fin: FinancialPreferencesState,
        val finLoaded: Boolean,
        val app: AppearancePreferencesState,
        val sec: SecurityPreferencesState,
        val secLoaded: Boolean,
        val draftPrefs: DraftPreferencesState
    )

    private data class ShellRuntimeBundle(
        val unlocked: Boolean,
        val snackbar: String?,
        val opState: OperationState,
        val inFlight: Set<String>,
        val byKey: Map<String, OperationState>,
        val critMaint: Boolean
    )

    private data class DashboardMetaRaw(
        val debts: List<DebtEntity>,
        val closings: List<DailyClosingEntity>,
        val backups: List<BackupHistoryEntity>,
        val fys: List<FiscalYearEntity>,
        val conflicts: Int
    )

    private data class DashboardExtras(
        val companyDashboards: List<CompanyDashboardUi>,
        val opIdx: OperationalIndexesSnapshot,
        val fxSnap: CurrencyAndRatesSnapshot,
        val recentTxs: List<FinancialTransactionEntity>,
        val meta: DashboardMetaRaw
    )

    private data class TxPageBundle(
        val filter: TransactionSearchFilter,
        val items: List<FinancialTransactionEntity>,
        val hasMore: Boolean,
        val loadingMore: Boolean,
        val totalCount: Int
    )

    private data class CompanyDetailPagedResult(
        val companyId: String = "",
        val customerQuery: String = "",
        val transactions: List<FinancialTransactionEntity> = emptyList(),
        val transactionsHasMore: Boolean = false,
        val advances: List<AdvanceEntity> = emptyList(),
        val advancesHasMore: Boolean = false,
        val collections: List<CollectionEntity> = emptyList(),
        val collectionsHasMore: Boolean = false,
        val expenses: List<CompanyExpenseEntity> = emptyList(),
        val expensesHasMore: Boolean = false,
        val settlements: List<SettlementEntity> = emptyList(),
        val settlementsHasMore: Boolean = false,
        val customers: List<CustomerEntity> = emptyList(),
        val customersHasMore: Boolean = false,
        val customerCount: Int = 0
    )

    private data class CompanyDetailMeta(
        val fxSnap: CurrencyAndRatesSnapshot,
        val finPrefs: FinancialPreferencesState,
        val appPrefs: AppearancePreferencesState,
        val fys: List<FiscalYearEntity>,
        val closings: List<DailyClosingEntity>
    )

    private data class QuickEntryPrefsBundle(
        val draftPrefs: DraftPreferencesState,
        val evalCur: String,
        val app: AppearancePreferencesState,
        val draftMsg: String?,
        val isSavingTx: Boolean
    )

    private data class QuickEntryRefBundle(
        val ledger: LedgerDerivedSnapshot,
        val fxSnap: CurrencyAndRatesSnapshot,
        val companies: List<CompanyEntity>,
        val categories: List<PersonalCategoryEntity>,
        val favorites: List<FavoriteTemplateEntity>
    )

    private data class QuickEntryCorpusBundle(
        val descriptionCorpus: PreIndexedDescriptionCorpus,
        val customers: List<CustomerEntity>,
        val customerCorpus: PreIndexedTextCorpus,
        val handoverCorpus: PreIndexedTextCorpus,
        val links: List<CompanyCustomerLinkEntity>,
        val activeFiscalYear: FiscalYearEntity?,
        val dailyClosings: List<DailyClosingEntity>
    )

    private data class PersonalBaseBundle(
        val valSnap: FinancialValuationSnapshot,
        val monthSnap: MonthlyStatsSnapshot,
        val ledger: LedgerDerivedSnapshot,
        val fxSnap: CurrencyAndRatesSnapshot,
        val app: AppearancePreferencesState
    )

    private data class PersonalEntitiesBundle(
        val categories: List<PersonalCategoryEntity>,
        val goals: List<SavingGoalEntity>,
        val obligations: List<RecurringObligationEntity>,
        val projects: List<ProjectEntity>,
        val projectSpend: Map<String, Map<String, BigDecimal>>
    )

    private data class DebtMainBundle(
        val debts: List<DebtEntity>,
        val selectedDebtId: String?,
        val selectedPayments: List<DebtPaymentEntity>,
        val corpus: PreIndexedTextCorpus,
        val valSnap: FinancialValuationSnapshot
    )

    private data class ReportsCoreBundle(
        val cachedTb: CachedTrialBalanceReport,
        val computing: Boolean,
        val ledger: LedgerDerivedSnapshot,
        val companies: List<CompanyEntity>,
        val dashboards: List<CompanyDashboardUi>,
        val fxSnap: CurrencyAndRatesSnapshot
    )

    private data class ReportsHistoryBundle(
        val reportSnapshots: List<ReportSnapshotEntity>,
        val dailyClosings: List<DailyClosingEntity>,
        val yearClosings: List<YearClosingEntity>,
        val fiscalYears: List<FiscalYearEntity>,
        val auditLogs: List<AuditLogEntity>
    )

    private data class ReportsTailBundle(
        val reconciliations: List<ReconciliationEntity>,
        val integrityConflicts: List<IntegrityConflictEntity>,
        val integrityReport: FinancialIntegrityChecker.IntegrityReport?,
        val isRunningIntegrityCheck: Boolean,
        val fin: FinancialPreferencesState,
        val app: AppearancePreferencesState,
        val isExporting: Boolean
    )

    private data class SettingsBaseBundle(
        val fin: FinancialPreferencesState,
        val app: AppearancePreferencesState,
        val sec: SecurityPreferencesState,
        val fxSnap: CurrencyAndRatesSnapshot,
        val ledger: LedgerDerivedSnapshot
    )

    private data class SettingsMetaBundle(
        val companies: List<CompanyEntity>,
        val fiscalYears: List<FiscalYearEntity>,
        val yearClosings: List<YearClosingEntity>,
        val dailyClosings: List<DailyClosingEntity>,
        val integrityReport: FinancialIntegrityChecker.IntegrityReport?,
        val integrityConflicts: List<IntegrityConflictEntity>,
        val isRunningIntegrityCheck: Boolean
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
