package com.example.hesabati.viewmodel

import com.example.hesabati.core.accounting.ExchangeRateResolver
import com.example.hesabati.core.accounting.FinancialIntegrityChecker
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.core.security.AppPreferencesState
import com.example.hesabati.core.security.AppearancePreferencesState
import com.example.hesabati.core.security.BackupPreferencesState
import com.example.hesabati.core.security.FinancialPreferencesState
import com.example.hesabati.core.security.SecurityPreferencesState
import com.example.hesabati.core.smart.FinancialInsightsEngine
import com.example.hesabati.core.smart.GoldValuationEngine
import com.example.hesabati.core.smart.PreIndexedDescriptionCorpus
import com.example.hesabati.core.smart.PreIndexedTextCorpus
import com.example.hesabati.core.smart.TransactionEntryDraft
import java.math.BigDecimal

sealed class OperationState {
    data object Idle : OperationState()
    data class Loading(val label: String = "جاري الحفظ...") : OperationState()
    data class Success(val message: String) : OperationState()
    data class ValidationError(val message: String) : OperationState()
    data class AccountingError(val message: String) : OperationState()
    data class DatabaseError(val message: String) : OperationState()
    data class BackupError(val message: String) : OperationState()
}

/**
 * V3 FIX 55: Operation-scoped key identifiers so saving a debt, transaction,
 * exporting a report, or restoring never locks unrelated screens behind a global spinner.
 */
sealed interface OperationKey {
    val key: String

    data object SaveTransactionLoading : OperationKey {
        override val key: String = "save_transaction"
    }

    data object SaveDebtLoading : OperationKey {
        override val key: String = "save_debt"
    }

    data object RestoreLoading : OperationKey {
        override val key: String = "restore_backup"
    }

    data object ExportReportLoading : OperationKey {
        override val key: String = "export_report"
    }

    data class ApproveSettlementLoading(val id: String) : OperationKey {
        override val key: String = "approve_settlement_$id"
    }

    data object IntegrityAuditLoading : OperationKey {
        override val key: String = "integrity_audit"
    }

    data object ReconciliationLoading : OperationKey {
        override val key: String = "reconciliation"
    }

    data object CurrencyMutationLoading : OperationKey {
        override val key: String = "currency_mutation"
    }

    data class Custom(override val key: String) : OperationKey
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

/**
 * V3 FIX 47: Lightweight wallet option carrying ONLY configuration & ownership (no balances).
 * Prevents wallet selection side-effects from looping when ledger balances update.
 */
data class QuickEntryWalletOption(
    val wallet: WalletEntity,
    val allowedOwnerIds: Set<String>
) {
    val walletId: String get() = wallet.id
    val currencyCode: String get() = wallet.defaultCurrencyCode
    val isActive: Boolean get() = wallet.isActive
}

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

/**
 * V3 FIX 39: Pre-grouped operational snapshot computed once per data revision outside per-company loops.
 */
data class OperationalIndexesSnapshot(
    val activeAdvances: List<AdvanceEntity> = emptyList(),
    val activeCollections: List<CollectionEntity> = emptyList(),
    val activeCompanyExpenses: List<CompanyExpenseEntity> = emptyList(),
    val activeExpenseSplits: List<ExpenseFundingSplitEntity> = emptyList(),
    val activeHandovers: List<HandoverEntity> = emptyList(),
    val activeSettlements: List<SettlementEntity> = emptyList(),
    val activeIntercompanyFinancings: List<IntercompanyFinancingEntity> = emptyList(),
    val activeIntercompanySettlements: List<IntercompanySettlementEntity> = emptyList(),
    val advancesByCompany: Map<String, List<AdvanceEntity>> = emptyMap(),
    val collectionsByCompany: Map<String, List<CollectionEntity>> = emptyMap(),
    val expensesByCompany: Map<String, List<CompanyExpenseEntity>> = emptyMap(),
    val splitsByExpense: Map<String, List<ExpenseFundingSplitEntity>> = emptyMap(),
    val handoversByCompany: Map<String, List<HandoverEntity>> = emptyMap(),
    val settlementsByCompany: Map<String, List<SettlementEntity>> = emptyMap(),
    val intercompanyByCompany: Map<String, List<IntercompanyFinancingEntity>> = emptyMap(),
    val intercompanySettlementsByCompany: Map<String, List<IntercompanySettlementEntity>> = emptyMap(),
    val reportsByCompany: Map<String, List<ReportSnapshotEntity>> = emptyMap()
)

// ======================== V3 FIX 36: 12 SCREEN-SCOPED UI STATES ========================

data class AppShellUiState(
    val isLoaded: Boolean = false,
    val financialPrefs: FinancialPreferencesState = FinancialPreferencesState(),
    val appearancePrefs: AppearancePreferencesState = AppearancePreferencesState(),
    val securityPrefs: SecurityPreferencesState = SecurityPreferencesState(),
    val isLocked: Boolean = true, // Fail-closed until DataStore prefs are read & PIN verified
    val hasSavedDraft: Boolean = false,
    val savedDraftSummary: String? = null,
    val savedDraftType: TransactionType? = null,
    val currencies: List<CurrencyEntity> = emptyList(),
    val activeFiscalYear: FiscalYearEntity? = null,
    val unresolvedConflictsCount: Int = 0,
    val snackbarMessage: String? = null,
    val operationState: OperationState = OperationState.Idle,
    val inFlightOperationKeys: Set<String> = emptySet(),
    val operationStatesByKey: Map<String, OperationState> = emptyMap(),
    val isCriticalMaintenanceRunning: Boolean = false
)

data class DashboardUiState(
    val isLoaded: Boolean = false,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val activeFiscalYear: FiscalYearEntity? = null,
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
    val goldSummary: GoldValuationEngine.GoldPortfolioSummary? = null,
    val isValuationComplete: Boolean = true,
    val unconvertedBalances: Map<String, BigDecimal> = emptyMap(),
    val missingRateCurrencies: List<String> = emptyList(),
    val personalCashByCurrency: Map<String, BigDecimal> = emptyMap(),
    val savingsAllocatedByCurrency: Map<String, BigDecimal> = emptyMap(),
    val personalReceivablesFromCompaniesByCurrency: Map<String, BigDecimal> = emptyMap(),
    val expensesByCategoryThisMonth: Map<String, BigDecimal> = emptyMap(),
    val companyDashboards: List<CompanyDashboardUi> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val recentTransactions: List<FinancialTransactionEntity> = emptyList(),
    val insights: List<FinancialInsightsEngine.FinancialInsight> = emptyList(),
    val budgets: List<BudgetProgressUi> = emptyList(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val unresolvedConflictsCount: Int = 0
)

data class TransactionsUiState(
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val searchQuery: String = "",
    val scopeFilter: String = "ALL",
    val typeFilter: TransactionType? = null,
    val companyFilter: String? = null,
    val fromEpochMs: Long? = null,
    val toEpochMs: Long? = null,
    val items: List<FinancialTransactionEntity> = emptyList(),
    val hasMore: Boolean = false,
    val totalTransactionCount: Int = 0,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val currencies: List<CurrencyEntity> = emptyList(),
    val companies: List<CompanyEntity> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val categories: List<PersonalCategoryEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val fiscalYears: List<FiscalYearEntity> = emptyList(),
    val dailyClosings: List<DailyClosingEntity> = emptyList()
)

data class CompanyListUiState(
    val isLoaded: Boolean = false,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val companies: List<CompanyEntity> = emptyList(),
    val companyDashboards: List<CompanyDashboardUi> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val activeFiscalYear: FiscalYearEntity? = null
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

data class CompanyDetailUiState(
    val companyId: String = "",
    val dashboard: CompanyDashboardUi? = null,
    val isLoading: Boolean = false,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val userFullName: String = "",
    val userNationalId: String = "",
    val companies: List<CompanyEntity> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val fiscalYears: List<FiscalYearEntity> = emptyList(),
    val dailyClosings: List<DailyClosingEntity> = emptyList(),
    val transactions: List<FinancialTransactionEntity> = emptyList(),
    val transactionsHasMore: Boolean = false,
    val advances: List<AdvanceEntity> = emptyList(),
    val advancesHasMore: Boolean = false,
    val collections: List<CollectionEntity> = emptyList(),
    val collectionsHasMore: Boolean = false,
    val expenses: List<CompanyExpenseEntity> = emptyList(),
    val expensesHasMore: Boolean = false,
    val expenseSplitsByExpenseId: Map<String, List<ExpenseFundingSplitEntity>> = emptyMap(),
    val settlements: List<SettlementEntity> = emptyList(),
    val settlementsHasMore: Boolean = false,
    val handovers: List<HandoverEntity> = emptyList(),
    val intercompanyFinancings: List<IntercompanyFinancingEntity> = emptyList(),
    val intercompanySettlements: List<IntercompanySettlementEntity> = emptyList(),
    val customers: List<CustomerEntity> = emptyList(),
    val customersHasMore: Boolean = false,
    val customerSearchQuery: String = "",
    val customerCount: Int = 0
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

data class QuickEntryUiState(
    val isLoaded: Boolean = false,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val savedDraft: TransactionEntryDraft? = null,
    val lastCompanyId: String = "",
    val lastWalletId: String = "",
    val lastCurrencyCode: String = "USD",
    val lastCategoryId: String = "",
    val companies: List<CompanyEntity> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val categories: List<PersonalCategoryEntity> = emptyList(),
    val lightweightWallets: List<QuickEntryWalletOption> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val customers: List<CustomerEntity> = emptyList(),
    val companyCustomerLinks: List<CompanyCustomerLinkEntity> = emptyList(),
    val favoriteTemplates: List<FavoriteTemplateEntity> = emptyList(),
    val descriptionCorpus: PreIndexedDescriptionCorpus = PreIndexedDescriptionCorpus.EMPTY,
    val customerCorpus: PreIndexedTextCorpus = PreIndexedTextCorpus.EMPTY,
    val handoverCorpus: PreIndexedTextCorpus = PreIndexedTextCorpus.EMPTY,
    val activeFiscalYear: FiscalYearEntity? = null,
    val dailyClosings: List<DailyClosingEntity> = emptyList(),
    val isSavingTransaction: Boolean = false,
    val draftSaveStatusMessage: String? = null
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

data class PersonalFinanceUiState(
    val isLoaded: Boolean = false,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val personalCash: BigDecimal = BigDecimal.ZERO,
    val availableToSpend: BigDecimal = BigDecimal.ZERO,
    val totalSavingsAllocated: BigDecimal = BigDecimal.ZERO,
    val personalCashByCurrency: Map<String, BigDecimal> = emptyMap(),
    val savingsAllocatedByCurrency: Map<String, BigDecimal> = emptyMap(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val categories: List<PersonalCategoryEntity> = emptyList(),
    val budgets: List<BudgetProgressUi> = emptyList(),
    val savingGoals: List<SavingGoalEntity> = emptyList(),
    val obligations: List<RecurringObligationEntity> = emptyList(),
    val projects: List<ProjectEntity> = emptyList(),
    val projectSpendByCurrency: Map<String, Map<String, BigDecimal>> = emptyMap(),
    val owners: List<OwnerEntity> = emptyList(),
    val activeFiscalYear: FiscalYearEntity? = null
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

data class DebtUiState(
    val isLoaded: Boolean = false,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val userFullName: String = "",
    val userNationalId: String = "",
    val debts: List<DebtEntity> = emptyList(),
    val selectedDebtId: String? = null,
    val selectedDebtPayments: List<DebtPaymentEntity> = emptyList(),
    val totalPersonalReceivables: BigDecimal = BigDecimal.ZERO,
    val totalPersonalLiabilities: BigDecimal = BigDecimal.ZERO,
    val companies: List<CompanyEntity> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val customers: List<CustomerEntity> = emptyList(),
    val counterpartyCorpus: PreIndexedTextCorpus = PreIndexedTextCorpus.EMPTY,
    val isSavingDebt: Boolean = false
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

data class GoldPortfolioUiState(
    val isLoaded: Boolean = false,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val goldLots: List<GoldLotEntity> = emptyList(),
    val goldDisposals: List<GoldDisposalEntity> = emptyList(),
    val goldPrices: List<GoldPriceEntity> = emptyList(),
    val goldSummary: GoldValuationEngine.GoldPortfolioSummary? = null,
    val latestPricePer24kGram: BigDecimal? = null,
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val isSavingGold: Boolean = false
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

enum class TrialBalanceLoadState {
    LOADING,
    READY,
    EMPTY,
    ERROR,
    STALE
}

data class ReportsUiState(
    val dataRevision: Long = 0L,
    val computedForRevision: Long = -1L,
    val isComputingReports: Boolean = false,
    val reportsError: String? = null,
    val isExporting: Boolean = false,
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val userFullName: String = "",
    val userNationalId: String = "",
    val trialBalanceRows: List<ReportingEngine.TrialBalanceRow> = emptyList(),
    val functionalTrialBalanceRows: List<ReportingEngine.FunctionalTrialBalanceRow> = emptyList(),
    val originalCurrencyBalanceRows: List<ReportingEngine.OriginalCurrencyBalanceRow> = emptyList(),
    val isTrialBalanceBalanced: Boolean = true,
    val reportSnapshots: List<ReportSnapshotEntity> = emptyList(),
    val dailyClosings: List<DailyClosingEntity> = emptyList(),
    val yearClosings: List<YearClosingEntity> = emptyList(),
    val fiscalYears: List<FiscalYearEntity> = emptyList(),
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val reconciliations: List<ReconciliationEntity> = emptyList(),
    val companies: List<CompanyEntity> = emptyList(),
    val companyDashboards: List<CompanyDashboardUi> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val integrityReport: FinancialIntegrityChecker.IntegrityReport? = null,
    val integrityConflicts: List<IntegrityConflictEntity> = emptyList(),
    val isRunningIntegrityCheck: Boolean = false
) {
    val trialBalanceLoadState: TrialBalanceLoadState
        get() = when {
            reportsError != null -> TrialBalanceLoadState.ERROR
            isComputingReports || computedForRevision < 0L -> TrialBalanceLoadState.LOADING
            computedForRevision != dataRevision -> TrialBalanceLoadState.STALE
            functionalTrialBalanceRows.isEmpty() && originalCurrencyBalanceRows.isEmpty() -> TrialBalanceLoadState.EMPTY
            else -> TrialBalanceLoadState.READY
        }

    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

enum class ReconciliationMode {
    FULL_WALLET,
    OWNER_SLICE
}

data class CashReconciliationUiState(
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val owners: List<OwnerEntity> = emptyList(),
    val companies: List<CompanyEntity> = emptyList(),
    val reconciliations: List<ReconciliationEntity> = emptyList(),
    val evalCurrency: String = "USD",
    val useArabicDigits: Boolean = false,
    val ledgerRevision: Long = 0L
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

data class SettingsUiState(
    val financialPrefs: FinancialPreferencesState = FinancialPreferencesState(),
    val appearancePrefs: AppearancePreferencesState = AppearancePreferencesState(),
    val securityPrefs: SecurityPreferencesState = SecurityPreferencesState(),
    val currencies: List<CurrencyEntity> = emptyList(),
    val exchangeRates: List<ExchangeRateEntity> = emptyList(),
    val fiscalYears: List<FiscalYearEntity> = emptyList(),
    val yearClosings: List<YearClosingEntity> = emptyList(),
    val dailyClosings: List<DailyClosingEntity> = emptyList(),
    val wallets: List<WalletSummaryUi> = emptyList(),
    val walletSourceBalances: Map<WalletSourceBalanceKey, BigDecimal> = emptyMap(),
    val owners: List<OwnerEntity> = emptyList(),
    val companies: List<CompanyEntity> = emptyList(),
    val integrityReport: FinancialIntegrityChecker.IntegrityReport? = null,
    val integrityConflicts: List<IntegrityConflictEntity> = emptyList(),
    val isRunningIntegrityCheck: Boolean = false
) {
    fun getSourceBalance(walletId: String, ownerId: String, sourceType: FundingSourceType, currencyCode: String): BigDecimal =
        walletSourceBalances[WalletSourceBalanceKey(walletId, ownerId, sourceType, currencyCode.uppercase())] ?: BigDecimal.ZERO
}

data class BackupUiState(
    val backupPrefs: BackupPreferencesState = BackupPreferencesState(),
    val backupHistory: List<BackupHistoryEntity> = emptyList(),
    val isRestoring: Boolean = false,
    val isExportingBackup: Boolean = false
)

/**
 * Compatibility composite state preserved temporarily for legacy tests/callers.
 * Screen Composables must observe the dedicated screen-scoped flows above instead of this object.
 */
data class HesabatiUiState(
    val isLoaded: Boolean = false,
    val prefs: AppPreferencesState = AppPreferencesState(),
    val isLocked: Boolean = true,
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
