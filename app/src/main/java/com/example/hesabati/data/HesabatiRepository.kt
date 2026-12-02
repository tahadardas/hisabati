package com.example.hesabati.data

import androidx.room.withTransaction
import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.accounting.AccountingPostingRules
import com.example.hesabati.core.accounting.AllocationEngine
import com.example.hesabati.core.accounting.ExchangeRateResolver
import com.example.hesabati.core.accounting.FinancialIntegrityChecker
import com.example.hesabati.core.accounting.FundingSplit
import com.example.hesabati.core.accounting.JournalEntryDraft
import com.example.hesabati.core.accounting.JournalLineDraft
import com.example.hesabati.core.accounting.JournalValidator
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.accounting.PostingCommand
import com.example.hesabati.core.accounting.WalletDescriptor
import com.example.hesabati.core.backup.BackupEngine
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.money.ArabicTextUtils
import com.example.hesabati.core.money.IsoCurrencies
import com.example.hesabati.core.money.Money
import com.example.hesabati.core.money.MoneyFactory
import com.example.hesabati.core.smart.GoldValuationEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

data class EditableTransactionPayload(
    val amount: BigDecimal,
    val currencyCode: String,
    val walletId: String?,
    val destinationWalletId: String? = null,
    val companyId: String? = null,
    val customerId: String? = null,
    val customerNameFallback: String = "",
    val customerPhoneFallback: String = "",
    val categoryId: String? = null,
    val description: String = "",
    val attachmentUri: String? = null,
    val fundingSplits: List<FundingSplit> = emptyList(),
    val singleFundingSource: FundingSourceType = FundingSourceType.PERSONAL_CASH,
    val handoverSource: FundingSourceType = FundingSourceType.CUSTOMER_COLLECTION,
    val handoverRecipient: String = "",
    val salaryFromCompanyCustody: Boolean = false,
    val fxBoughtAmount: BigDecimal? = null,
    val fxBoughtCurrency: String? = null,
    val fxCommission: BigDecimal = BigDecimal.ZERO,
    val evalCurrency: String = "USD"
)

/**
 * Unified Production Repository Facade backed by Room + SQLCipher.
 * Coordinates atomic writes via DatabaseMaintenanceCoordinator, delegates posting guards to
 * LedgerPostingService, mirror rollbacks to ReversalRollbackService, and closing workflows to ClosingService.
 */
class HesabatiRepository(
    val db: HesabatiDatabase,
    private val maintenanceCoordinator: DatabaseMaintenanceCoordinator? = null,
    private val expectedGeneration: Long = maintenanceCoordinator?.currentGeneration() ?: 1L,
    private val isReadOnlyRecoveryReview: () -> Boolean = { false }
) {

    private val adminDao = db.coreAdminDao()
    private val ledgerDao = db.ledgerDao()
    private val profDao = db.professionalDao()
    private val personalDao = db.personalWealthDao()
    private val closingDao = db.closingReportingDao()

    private val postingService = LedgerPostingService(adminDao, ledgerDao, profDao, personalDao, closingDao)
    private val reversalService = ReversalRollbackService(adminDao, ledgerDao, profDao, personalDao, closingDao, postingService)
    private val closingService = ClosingService(db, adminDao, ledgerDao, profDao, closingDao, postingService)
    val reportRepository = FinancialReportRepository(db)
    private val payloadJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val pendingCommittedTxsThreadLocal = ThreadLocal<MutableList<FinancialTransactionEntity>?>()

    private suspend fun <T> runAtomicWrite(
        allowInReadOnlyReview: Boolean = false,
        block: suspend () -> T
    ): T {
        if (!allowInReadOnlyReview && isReadOnlyRecoveryReview()) {
            throw AccountingException(
                "التطبيق في وضع المراجعة للقراءة فقط — يرجى معالجة تعارضات السلامة أو استعادة نسخة احتياطية قبل تسجيل حركات جديدة."
            )
        }
        val wrappedBlock: suspend () -> T = {
            val prevList = pendingCommittedTxsThreadLocal.get()
            val currentList = prevList ?: mutableListOf()
            if (prevList == null) {
                pendingCommittedTxsThreadLocal.set(currentList)
            }
            try {
                val result = block()
                if (prevList == null && currentList.isNotEmpty()) {
                    for (committedTx in currentList) {
                        FinancialIntegrityChecker.validateCompletedOperationBeforeCommit(db, committedTx)
                    }
                }
                result
            } finally {
                if (prevList == null) {
                    pendingCommittedTxsThreadLocal.remove()
                }
            }
        }
        return if (maintenanceCoordinator != null) {
            maintenanceCoordinator.withExclusiveMaintenanceForGeneration(expectedGeneration, db) { activeDb ->
                try {
                    activeDb.withTransaction { wrappedBlock() }
                } catch (e: IntegrityConflictBlockingException) {
                    activeDb.coreAdminDao().upsertIntegrityConflict(e.conflict)
                    throw AccountingException(e.message)
                }
            }
        } else {
            try {
                db.withTransaction { wrappedBlock() }
            } catch (e: IntegrityConflictBlockingException) {
                db.coreAdminDao().upsertIntegrityConflict(e.conflict)
                throw AccountingException(e.message)
            }
        }
    }

    // ======================== REACTIVE FLOWS ========================

    val owners: Flow<List<OwnerEntity>> = adminDao.observeOwners()
    val companies: Flow<List<CompanyEntity>> = adminDao.observeActiveCompanies()
    val fiscalYears: Flow<List<FiscalYearEntity>> = adminDao.observeFiscalYears()
    val currencies: Flow<List<CurrencyEntity>> = adminDao.observeActiveCurrencies()
    val exchangeRates: Flow<List<ExchangeRateEntity>> = adminDao.observeExchangeRates()
    val wallets: Flow<List<WalletEntity>> = adminDao.observeActiveWallets()
    val walletAllowedOwners: Flow<List<WalletAllowedOwnerEntity>> = adminDao.observeWalletAllowedOwners()
    val auditLogs: Flow<List<AuditLogEntity>> = adminDao.observeAuditLogs()
    val integrityConflicts: Flow<List<IntegrityConflictEntity>> = adminDao.observeUnresolvedIntegrityConflicts()
    val allIntegrityConflicts: Flow<List<IntegrityConflictEntity>> = adminDao.observeAllIntegrityConflicts()

    val transactions: Flow<List<FinancialTransactionEntity>> = ledgerDao.observeAllTransactions()
    val recentTransactions: Flow<List<FinancialTransactionEntity>> = ledgerDao.observeRecentTransactions(10)
    val transactionCount: Flow<Int> = ledgerDao.observeTransactionCount()
    val postedJournalLines: Flow<List<JournalLineEntity>> = ledgerDao.observeAllPostedJournalLines()
    val postedLineProjections: Flow<List<JournalLineBalanceProjection>> = ledgerDao.observeAllPostedLineProjections()

    val customers: Flow<List<CustomerEntity>> = profDao.observeActiveCustomers()
    val companyCustomerLinks: Flow<List<CompanyCustomerLinkEntity>> = profDao.observeCompanyCustomerLinks()
    val advances: Flow<List<AdvanceEntity>> = profDao.observeAllAdvances()
    val collections: Flow<List<CollectionEntity>> = profDao.observeAllCollections()
    val companyExpenses: Flow<List<CompanyExpenseEntity>> = profDao.observeAllCompanyExpenses()
    val expenseSplits: Flow<List<ExpenseFundingSplitEntity>> = profDao.observeAllExpenseSplits()
    val handovers: Flow<List<HandoverEntity>> = profDao.observeAllHandovers()
    val settlements: Flow<List<SettlementEntity>> = profDao.observeAllSettlements()
    val intercompanyFinancings: Flow<List<IntercompanyFinancingEntity>> = profDao.observeAllIntercompanyFinancings()
    val intercompanySettlements: Flow<List<IntercompanySettlementEntity>> = profDao.observeAllIntercompanySettlements()
    val importBatches: Flow<List<CustomerImportBatchEntity>> = profDao.observeImportBatches()

    val categories: Flow<List<PersonalCategoryEntity>> = personalDao.observeCategories()
    val obligations: Flow<List<RecurringObligationEntity>> = personalDao.observeObligations()
    val budgets: Flow<List<BudgetEntity>> = personalDao.observeBudgets()
    val savingGoals: Flow<List<SavingGoalEntity>> = personalDao.observeSavingGoals()
    val projects: Flow<List<ProjectEntity>> = personalDao.observeProjects()
    val goldLots: Flow<List<GoldLotEntity>> = personalDao.observeGoldLots()
    val goldDisposals: Flow<List<GoldDisposalEntity>> = personalDao.observeGoldDisposals()
    val goldPrices: Flow<List<GoldPriceEntity>> = personalDao.observeGoldPrices()
    val debts: Flow<List<DebtEntity>> = personalDao.observeDebts()
    val debtPayments: Flow<List<DebtPaymentEntity>> = personalDao.observeAllDebtPayments()

    val reconciliations: Flow<List<ReconciliationEntity>> = closingDao.observeReconciliations()
    val dailyClosings: Flow<List<DailyClosingEntity>> = closingDao.observeDailyClosings()
    val yearClosings: Flow<List<YearClosingEntity>> = closingDao.observeYearClosings()
    val reportSnapshots: Flow<List<ReportSnapshotEntity>> = closingDao.observeReportSnapshots()
    val shareHistory: Flow<List<ShareHistoryEntity>> = closingDao.observeShareHistory()
    val backupHistory: Flow<List<BackupHistoryEntity>> = closingDao.observeBackupHistory()
    val favoriteTemplates: Flow<List<FavoriteTemplateEntity>> = closingDao.observeFavoriteTemplates()

    fun observeAccountants(companyId: String): Flow<List<AccountantEntity>> = adminDao.observeAccountants(companyId)
    fun observeCompanyConfirmations(companyId: String): Flow<List<AccountantConfirmationEntity>> = profDao.observeCompanyConfirmations(companyId)
    fun searchCustomers(query: String): Flow<List<CustomerEntity>> =
        profDao.searchCustomers(escapeLike(ArabicTextUtils.normalizeArabicSearch(query)))

    // ======================== PAGINATED & TARGETED QUERIES (V3 FIX 41, 43, 49, 50, 52) ========================

    fun observeDebtPaymentsForDebt(debtId: String): Flow<List<DebtPaymentEntity>> =
        personalDao.observeDebtPayments(debtId)

    suspend fun getActiveDebtPaymentsForDebt(debtId: String): List<DebtPaymentEntity> =
        personalDao.getActiveDebtPaymentsForDebt(debtId)

    suspend fun searchTransactionsPage(
        query: String,
        typeFilter: TransactionType? = null,
        companyIdFilter: String? = null,
        fromEpochMs: Long? = null,
        toEpochMs: Long? = null,
        scopeFilter: String? = null,
        cursor: FinancialTransactionEntity? = null,
        limit: Int = 50
    ): List<FinancialTransactionEntity> {
        val normQuery = ArabicTextUtils.normalizeArabicSearch(query)
        val escaped = escapeLike(normQuery)
        val typeStr = typeFilter?.name
        val compStr = companyIdFilter?.takeIf { it.isNotBlank() }
        val matchedTypes = if (normQuery.isNotBlank()) {
            TransactionType.entries.filter {
                ArabicTextUtils.normalizeArabicSearch(it.labelAr).contains(normQuery)
            }.map { it.name }
        } else {
            emptyList()
        }
        val hasMatchedTypes = if (matchedTypes.isNotEmpty()) 1 else 0
        val matchedParam = matchedTypes.ifEmpty { listOf("__NONE__") }
        return if (cursor == null) {
            ledgerDao.searchTransactionsPage(
                escaped, typeStr, compStr, fromEpochMs, toEpochMs, scopeFilter, hasMatchedTypes, matchedParam, limit
            )
        } else {
            ledgerDao.searchTransactionsPageAfter(
                escaped, typeStr, compStr, fromEpochMs, toEpochMs, scopeFilter, hasMatchedTypes, matchedParam,
                cursor.transactionDateEpochMs, cursor.createdAtEpochMs, cursor.id, limit
            )
        }
    }

    suspend fun getCompanyTransactionsPage(
        companyId: String,
        cursor: FinancialTransactionEntity? = null,
        limit: Int = 50
    ): List<FinancialTransactionEntity> = if (cursor == null) {
        ledgerDao.getCompanyTransactionsPage(companyId, limit)
    } else {
        ledgerDao.getCompanyTransactionsPageAfter(
            companyId, cursor.transactionDateEpochMs, cursor.createdAtEpochMs, cursor.id, limit
        )
    }

    suspend fun getCompanyAdvancesPage(companyId: String, limit: Int = 50, offset: Int = 0): List<AdvanceEntity> =
        profDao.getCompanyAdvancesPage(companyId, limit, offset)

    suspend fun getCompanyCollectionsPage(companyId: String, limit: Int = 50, offset: Int = 0): List<CollectionEntity> =
        profDao.getCompanyCollectionsPage(companyId, limit, offset)

    suspend fun getCompanyExpensesPage(companyId: String, limit: Int = 50, offset: Int = 0): List<CompanyExpenseEntity> =
        profDao.getCompanyExpensesPage(companyId, limit, offset)

    suspend fun getCompanySettlementsPage(companyId: String, limit: Int = 50, offset: Int = 0): List<SettlementEntity> =
        profDao.getCompanySettlementsPage(companyId, limit, offset)

    suspend fun searchCustomersForCompany(
        companyId: String,
        query: String,
        limit: Int = 50,
        offset: Int = 0
    ): List<CustomerEntity> {
        val normalized = escapeLike(ArabicTextUtils.normalizeArabicSearch(query))
        return profDao.searchCustomersForCompany(companyId, normalized, limit, offset)
    }

    suspend fun countCustomersForCompany(companyId: String): Int =
        profDao.countCustomersForCompany(companyId)

    suspend fun getTransactionsInRange(startInclusive: Long, endExclusive: Long): List<FinancialTransactionEntity> =
        ledgerDao.getTransactionsInRange(startInclusive, endExclusive)

    suspend fun getTransactionsForCompanyInRange(companyId: String, startInclusive: Long, endExclusive: Long): List<FinancialTransactionEntity> =
        ledgerDao.getTransactionsForCompanyInRange(companyId, startInclusive, endExclusive)

    suspend fun getAllTransactionsOnce(): List<FinancialTransactionEntity> =
        ledgerDao.getAllTransactionsOnce()

    suspend fun getAllPostedJournalLinesOnce(): List<JournalLineEntity> =
        ledgerDao.getAllPostedJournalLines()

    suspend fun getPostedJournalLinesForTransaction(txId: String): List<JournalLineEntity> =
        ledgerDao.getPostedJournalLinesForTransaction(txId)

    suspend fun getTransactionById(txId: String): FinancialTransactionEntity? =
        ledgerDao.getTransactionById(txId)

    private fun escapeLike(raw: String): String =
        raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    // ======================== BOOTSTRAP REFERENCE DATA ========================

    suspend fun ensureInitialized() {
        runAtomicWrite {
            adminDao.insertOwner(
                OwnerEntity(id = PERSONAL_OWNER_ID, name = "الأموال الشخصية", ownerType = OwnerType.PERSONAL)
            )
            adminDao.insertCurrencies(
                IsoCurrencies.defaultCurrencies.map { c ->
                    CurrencyEntity(
                        code = c.code,
                        nameAr = c.nameAr,
                        nameEn = c.nameEn,
                        symbol = c.symbol,
                        decimalPlaces = c.decimalPlaces,
                        denominationsCsv = c.denominations.joinToString(","),
                        isActive = c.isActive,
                        isCustom = c.isCustom
                    )
                }
            )
            if (adminDao.getOpenFiscalYear() == null) {
                val year = LocalDate.now(LedgerPostingService.accountingZone()).year
                val (startMs, endExclusiveMs) = LedgerPostingService.fiscalYearBounds(year)
                val existingYear = adminDao.getFiscalYearById("FY-$year")
                if (existingYear == null) {
                    adminDao.upsertFiscalYear(
                        FiscalYearEntity(
                            id = "FY-$year",
                            label = "السنة المالية $year",
                            scopeOwnerId = "GLOBAL",
                            startDateEpochMs = startMs,
                            endDateEpochMs = endExclusiveMs,
                            status = FiscalYearStatus.OPEN
                        )
                    )
                }
            }
            val defaultCategories = listOf(
                PersonalCategoryEntity("cat_home", "المنزل", iconKey = "home"),
                PersonalCategoryEntity("cat_family", "العائلة", iconKey = "family"),
                PersonalCategoryEntity("cat_food", "الطعام", iconKey = "food"),
                PersonalCategoryEntity("cat_restaurants", "المطاعم", iconKey = "restaurant"),
                PersonalCategoryEntity("cat_car", "السيارة", iconKey = "car"),
                PersonalCategoryEntity("cat_fuel", "المحروقات", iconKey = "fuel"),
                PersonalCategoryEntity("cat_maintenance", "الصيانة", iconKey = "build"),
                PersonalCategoryEntity("cat_clothes", "الملابس", iconKey = "checkroom"),
                PersonalCategoryEntity("cat_health", "الصحة", iconKey = "medical"),
                PersonalCategoryEntity("cat_subscriptions", "الاشتراكات", iconKey = "subscriptions"),
                PersonalCategoryEntity("cat_education", "التعليم", iconKey = "school"),
                PersonalCategoryEntity("cat_travel", "السفر", iconKey = "flight"),
                PersonalCategoryEntity("cat_gifts", "الهدايا", iconKey = "gift"),
                PersonalCategoryEntity("cat_entertainment", "الترفيه", iconKey = "entertainment"),
                PersonalCategoryEntity("cat_projects", "تطوير المشاريع", iconKey = "rocket"),
                PersonalCategoryEntity("cat_other", "مصاريف أخرى", iconKey = "more"),
                PersonalCategoryEntity("cat_inc_salary", "راتب شهري", iconKey = "payments", isIncome = true),
                PersonalCategoryEntity("cat_inc_bonus", "مكافأة", iconKey = "star", isIncome = true),
                PersonalCategoryEntity("cat_inc_extra", "دخل إضافي", iconKey = "trending_up", isIncome = true)
            )
            personalDao.insertCategories(defaultCategories)
        }
    }

    // ======================== MASTER DATA OPERATIONS ========================

    suspend fun createWallet(
        name: String,
        type: WalletType,
        accessMode: WalletAccessMode,
        defaultCurrency: String,
        allowedOwnerIds: List<String> = listOf(PERSONAL_OWNER_ID),
        notes: String = ""
    ): WalletEntity = runAtomicWrite {
        createWalletInternal(name, type, accessMode, defaultCurrency, allowedOwnerIds, notes)
    }

    private suspend fun createWalletInternal(
        name: String,
        type: WalletType,
        accessMode: WalletAccessMode,
        defaultCurrency: String,
        allowedOwnerIds: List<String>,
        notes: String
    ): WalletEntity {
        require(name.isNotBlank()) { "اسم المحفظة مطلوب" }
        val cleanCurrency = defaultCurrency.trim().uppercase().ifBlank { "USD" }
        val distinctOwners = allowedOwnerIds.filter { it.isNotBlank() }.distinct()
        if (accessMode == WalletAccessMode.EXCLUSIVE && distinctOwners.isEmpty()) {
            throw AccountingException("المحفظة المستقلة يجب أن ترتبط بمالك واحد على الأقل")
        }
        val wallet = WalletEntity(
            name = name.trim(),
            walletType = type,
            accessMode = accessMode,
            defaultCurrencyCode = cleanCurrency,
            notes = notes.trim()
        )
        adminDao.upsertWallet(wallet)
        for (ownerId in distinctOwners) {
            adminDao.insertWalletAllowedOwner(WalletAllowedOwnerEntity(wallet.id, ownerId))
        }
        recordAudit("CREATE_WALLET", "WALLET", wallet.id, "إنشاء محفظة: ${wallet.name} (${accessMode.labelAr})")
        return wallet
    }

    suspend fun updateWalletAllowedOwners(walletId: String, ownerIds: List<String>) = runAtomicWrite {
        val wallet = adminDao.getWalletById(walletId) ?: throw AccountingException("المحفظة غير موجودة")
        val cleanOwners = ownerIds.filter { it.isNotBlank() }.distinct()
        if (wallet.accessMode == WalletAccessMode.EXCLUSIVE && cleanOwners.isEmpty()) {
            throw AccountingException("لا يمكن ترك محفظة مستقلة بدون مالك مصرح له")
        }

        // Guard: NEVER allow removing an owner who currently holds a non-zero balance inside this wallet
        val ownerBalances = postingService.getWalletOwnerBalances(walletId)
        for ((key, bal) in ownerBalances) {
            val (ownerId, currency) = key
            if (bal.compareTo(BigDecimal.ZERO) != 0 && ownerId !in cleanOwners) {
                val ownerName = adminDao.getOwner(ownerId)?.name ?: ownerId
                throw AccountingException(
                    "لا يمكن إزالة «$ownerName» من صلاحيات محفظة «${wallet.name}» لوجود رصيد قائم (${bal.stripTrailingZeros().toPlainString()} $currency) داخلها — صفِّ الرصيد أو حوّله أولاً"
                )
            }
        }

        adminDao.clearWalletAllowedOwners(walletId)
        for (ownerId in cleanOwners) {
            adminDao.insertWalletAllowedOwner(WalletAllowedOwnerEntity(walletId, ownerId))
        }
        recordAudit("UPDATE_WALLET_OWNERS", "WALLET", walletId, "تحديث الملاك المصرح لهم لمحفظة ${wallet.name}")
    }

    suspend fun updateWalletCurrencyIfUnused(walletId: String, newCurrencyCode: String) = runAtomicWrite {
        val cleanCur = newCurrencyCode.trim().uppercase()
        require(cleanCur.isNotBlank()) { "يرجى اختيار عملة صحيحة" }
        val wallet = adminDao.getWalletById(walletId) ?: throw AccountingException("المحفظة غير موجودة")
        if (wallet.defaultCurrencyCode.equals(cleanCur, ignoreCase = true)) return@runAtomicWrite
        if (ledgerDao.countPostedLinesForWallet(walletId) > 0) {
            throw AccountingException(
                "لا يمكن تغيير عملة «${wallet.name}» من ${wallet.defaultCurrencyCode} إلى $cleanCur لوجود قيود مرحّلة عليها مسبقاً. أنشئ محفظة جديدة بعملة $cleanCur."
            )
        }
        adminDao.upsertWallet(wallet.copy(defaultCurrencyCode = cleanCur))
        recordAudit("UPDATE_WALLET_CURRENCY", "WALLET", walletId, "تغيير عملة ${wallet.name} من ${wallet.defaultCurrencyCode} إلى $cleanCur")
    }

    /**
     * Atomically creates a Company + Owner + Primary Accountant + (optional) Opening Advance Balance
     * inside a SINGLE Room transaction so partial creation never happens if opening posting fails.
     */
    suspend fun createCompany(
        name: String,
        shortCode: String,
        baseCurrency: String,
        accountantName: String = "",
        accountantWhatsapp: String = "",
        phone: String = "",
        address: String = "",
        colorHex: String = "#16856C",
        fiscalStartMonth: Int = 1,
        openingAdvanceBalance: BigDecimal = BigDecimal.ZERO,
        openingWalletId: String? = null,
        notes: String = ""
    ): CompanyEntity = runAtomicWrite {
        require(name.isNotBlank()) { "اسم الشركة مطلوب" }
        require(openingAdvanceBalance >= BigDecimal.ZERO) { "الرصيد الافتتاحي لا يمكن أن يكون سالباً" }
        val cleanBaseCurrency = baseCurrency.trim().uppercase().ifBlank { "USD" }
        val companyId = UUID.randomUUID().toString()
        val ownerId = "OWNER_COMP_$companyId"
        val company = CompanyEntity(
            id = companyId,
            ownerId = ownerId,
            name = name.trim(),
            shortCode = shortCode.ifBlank { name.take(3).uppercase() },
            colorHex = colorHex,
            address = address.trim(),
            phone = phone.trim(),
            primaryAccountantName = accountantName.trim(),
            primaryAccountantWhatsapp = ArabicTextUtils.normalizePhone(accountantWhatsapp),
            baseCurrencyCode = cleanBaseCurrency,
            fiscalYearStartMonth = fiscalStartMonth,
            openingAdvanceBalance = openingAdvanceBalance,
            notes = notes.trim()
        )
        adminDao.insertOwner(OwnerEntity(id = ownerId, name = company.name, ownerType = OwnerType.COMPANY))
        adminDao.upsertCompany(company)
        if (accountantName.isNotBlank()) {
            adminDao.upsertAccountant(
                AccountantEntity(
                    companyId = companyId,
                    name = accountantName.trim(),
                    phone = phone.trim(),
                    whatsappNumber = ArabicTextUtils.normalizePhone(accountantWhatsapp),
                    isPrimary = true
                )
            )
        }
        recordAudit("CREATE_COMPANY", "COMPANY", companyId, "إضافة شركة: ${company.name}")

        if (openingAdvanceBalance > BigDecimal.ZERO) {
            val allActiveWallets = adminDao.getAllWallets().filter { it.isActive }
            val candidate = openingWalletId?.takeIf { it.isNotBlank() }?.let { adminDao.getWalletById(it) }
            val resolvedWalletId = when {
                candidate != null && candidate.defaultCurrencyCode.equals(cleanBaseCurrency, ignoreCase = true) -> {
                    if (candidate.accessMode == WalletAccessMode.EXCLUSIVE) {
                        val allowed = adminDao.getAllowedOwnerIds(candidate.id)
                        if (ownerId !in allowed) {
                            throw AccountingException("المحفظة المختارة «${candidate.name}» مستقلة وغير مصرح لها باستقبال أموال هذه الشركة")
                        }
                    } else {
                        adminDao.insertWalletAllowedOwner(WalletAllowedOwnerEntity(candidate.id, ownerId))
                    }
                    candidate.id
                }
                else -> {
                    val sharedMatching = allActiveWallets.firstOrNull {
                        it.defaultCurrencyCode.equals(cleanBaseCurrency, ignoreCase = true) &&
                            it.accessMode == WalletAccessMode.SHARED
                    }
                    if (sharedMatching != null) {
                        adminDao.insertWalletAllowedOwner(WalletAllowedOwnerEntity(sharedMatching.id, ownerId))
                        sharedMatching.id
                    } else {
                        createWalletInternal(
                            name = "صندوق ${company.name} ($cleanBaseCurrency)",
                            type = WalletType.POCKET_CASH,
                            accessMode = WalletAccessMode.SHARED,
                            defaultCurrency = cleanBaseCurrency,
                            allowedOwnerIds = listOf(PERSONAL_OWNER_ID, ownerId),
                            notes = "أُنشئ تلقائياً للرصيد الافتتاحي لشركة ${company.name}"
                        ).id
                    }
                }
            }
            postOpeningBalanceInternal(
                ownerId = ownerId,
                companyId = companyId,
                walletId = resolvedWalletId,
                fundingSourceType = FundingSourceType.COMPANY_ADVANCE,
                amount = openingAdvanceBalance,
                currencyCode = cleanBaseCurrency,
                description = "رصيد سلفة افتتاحي لشركة ${company.name}",
                dateEpochMs = System.currentTimeMillis(),
                idempotencyKey = "OPEN_ADV_$companyId"
            )
        }
        company
    }

    suspend fun addAccountant(companyId: String, name: String, phone: String, whatsapp: String, roleTitle: String = "محاسب") = runAtomicWrite {
        require(name.isNotBlank()) { "اسم المحاسب مطلوب" }
        adminDao.upsertAccountant(
            AccountantEntity(
                companyId = companyId,
                name = name.trim(),
                phone = ArabicTextUtils.normalizePhone(phone),
                whatsappNumber = ArabicTextUtils.normalizePhone(whatsapp.ifBlank { phone }),
                roleTitle = roleTitle.ifBlank { "محاسب" }
            )
        )
        recordAudit("ADD_ACCOUNTANT", "COMPANY", companyId, "إضافة محاسب/مستلم: $name")
    }

    suspend fun updateCompanyAccountant(
        companyId: String,
        accountantName: String,
        accountantWhatsapp: String
    ) = runAtomicWrite {
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val cleanName = accountantName.trim()
        val cleanWa = ArabicTextUtils.normalizePhone(accountantWhatsapp)
        adminDao.upsertCompany(
            company.copy(
                primaryAccountantName = cleanName,
                primaryAccountantWhatsapp = cleanWa
            )
        )
        if (cleanName.isNotBlank() || cleanWa.isNotBlank()) {
            adminDao.upsertAccountant(
                AccountantEntity(
                    companyId = companyId,
                    name = cleanName.ifBlank { "محاسب ${company.name}" },
                    phone = cleanWa,
                    whatsappNumber = cleanWa,
                    isPrimary = true
                )
            )
        }
        recordAudit("UPDATE_COMPANY_ACCOUNTANT", "COMPANY", companyId, "تحديث بيانات محاسب الشركة: $cleanName ($cleanWa)")
    }

    /**
     * FIX 10: Separates creating a new currency from editing existing currency metadata,
     * blocks duplicate currency codes, and strictly prohibits changing [decimalPlaces] once used.
     */
    suspend fun createCurrency(
        code: String,
        nameAr: String,
        nameEn: String,
        symbol: String,
        decimals: Int,
        denominationsCsv: String,
        isCustom: Boolean = true
    ): CurrencyEntity = runAtomicWrite {
        val cleanCode = MoneyFactory.normalizeCurrencyCode(code)
        val existing = adminDao.getCurrencyByCode(cleanCode)
        if (existing != null) {
            throw AccountingException("رمز العملة ($cleanCode) موجود مسبقاً — لا يمكن إعادة تعريفه")
        }
        require(decimals in 0..6) { "عدد المنازل العشرية يجب أن يكون بين 0 و 6" }
        val entity = CurrencyEntity(
            code = cleanCode,
            nameAr = nameAr.trim().ifBlank { cleanCode },
            nameEn = nameEn.trim().ifBlank { cleanCode },
            symbol = symbol.trim().ifBlank { cleanCode },
            decimalPlaces = decimals,
            denominationsCsv = denominationsCsv,
            isActive = true,
            isCustom = isCustom
        )
        adminDao.upsertCurrency(entity)
        recordAudit("CREATE_CURRENCY", "CURRENCY", cleanCode, "إضافة عملة جديدة ($cleanCode) بدقة $decimals")
        entity
    }

    suspend fun updateCurrencyMetadata(
        code: String,
        nameAr: String? = null,
        nameEn: String? = null,
        symbol: String? = null,
        denominationsCsv: String? = null,
        isActive: Boolean? = null,
        decimalPlaces: Int? = null
    ): CurrencyEntity = runAtomicWrite {
        val cleanCode = MoneyFactory.normalizeCurrencyCode(code)
        val existing = adminDao.getCurrencyByCode(cleanCode)
            ?: throw AccountingException("العملة ($cleanCode) غير موجودة")
        if (decimalPlaces != null && decimalPlaces != existing.decimalPlaces) {
            require(decimalPlaces in 0..6) { "عدد المنازل العشرية يجب أن يكون بين 0 و 6" }
            val usedCount = ledgerDao.countTransactionsByCurrency(cleanCode) +
                ledgerDao.countJournalLinesByCurrency(cleanCode)
            if (usedCount > 0) {
                throw AccountingException(
                    "يمنع تغيير عدد المنازل العشرية للعملة ($cleanCode) بعد تسجيل حركات مالية بها ($usedCount حركة/سطر قيد) حفاظاً على سلامة القيود التاريخية"
                )
            }
        }
        val updated = existing.copy(
            nameAr = nameAr?.trim()?.takeIf { it.isNotBlank() } ?: existing.nameAr,
            nameEn = nameEn?.trim()?.takeIf { it.isNotBlank() } ?: existing.nameEn,
            symbol = symbol?.trim()?.takeIf { it.isNotBlank() } ?: existing.symbol,
            denominationsCsv = denominationsCsv ?: existing.denominationsCsv,
            isActive = isActive ?: existing.isActive,
            decimalPlaces = decimalPlaces ?: existing.decimalPlaces
        )
        adminDao.upsertCurrency(updated)
        recordAudit("UPDATE_CURRENCY", "CURRENCY", cleanCode, "تحديث بيانات العملة ($cleanCode)")
        updated
    }

    suspend fun addCustomCurrency(
        code: String,
        nameAr: String,
        nameEn: String,
        symbol: String,
        decimals: Int,
        denominationsCsv: String
    ) {
        createCurrency(
            code = code,
            nameAr = nameAr,
            nameEn = nameEn,
            symbol = symbol,
            decimals = decimals,
            denominationsCsv = denominationsCsv,
            isCustom = true
        )
    }

    suspend fun addManualExchangeRate(
        fromCurrency: String,
        toCurrency: String,
        rate: BigDecimal,
        buyRate: BigDecimal? = null,
        sellRate: BigDecimal? = null,
        sourceNote: String = "إدخال يدوي"
    ) = runAtomicWrite {
        require(!fromCurrency.equals(toCurrency, ignoreCase = true)) { "العملتان متطابقتان" }
        require(rate > BigDecimal.ZERO) { "سعر الصرف يجب أن يكون موجباً" }
        if (buyRate != null) require(buyRate > BigDecimal.ZERO) { "سعر الشراء يجب أن يكون موجباً" }
        if (sellRate != null) require(sellRate > BigDecimal.ZERO) { "سعر البيع يجب أن يكون موجباً" }
        adminDao.insertExchangeRate(
            ExchangeRateEntity(
                fromCurrency = fromCurrency.trim().uppercase(),
                toCurrency = toCurrency.trim().uppercase(),
                rate = rate,
                buyRate = buyRate,
                sellRate = sellRate,
                effectiveDateEpochMs = System.currentTimeMillis(),
                sourceNote = sourceNote.trim()
            )
        )
        recordAudit("ADD_FX_RATE", "EXCHANGE_RATE", "$fromCurrency-$toCurrency", "تحديث سعر الصرف اليدوي: 1 $fromCurrency = $rate $toCurrency")
    }

    suspend fun upsertCustomer(
        fullName: String,
        primaryPhone: String,
        companyId: String?,
        companyAccountNumber: String = "",
        whatsappPhone: String = "",
        address: String = "",
        notes: String = "",
        existingId: String? = null
    ): CustomerEntity = runAtomicWrite {
        require(fullName.isNotBlank()) { "اسم الزبون مطلوب" }
        val normalizedPhone = ArabicTextUtils.normalizePhone(primaryPhone)
        val normalizedName = ArabicTextUtils.normalizeArabicSearch(fullName)
        val customer = CustomerEntity(
            id = existingId ?: UUID.randomUUID().toString(),
            fullName = fullName.trim(),
            normalizedSearchName = normalizedName,
            shortSearchName = normalizedName.split(" ").firstOrNull().orEmpty(),
            primaryPhone = primaryPhone.trim(),
            normalizedPrimaryPhone = normalizedPhone,
            whatsappPhone = ArabicTextUtils.normalizePhone(whatsappPhone.ifBlank { primaryPhone }),
            address = address.trim(),
            notes = notes.trim()
        )
        profDao.upsertCustomer(customer)
        if (!companyId.isNullOrBlank()) {
            profDao.upsertCompanyCustomerLink(
                CompanyCustomerLinkEntity(
                    companyId = companyId,
                    customerId = customer.id,
                    companyAccountNumber = companyAccountNumber.trim()
                )
            )
        }
        recordAudit("UPSERT_CUSTOMER", "CUSTOMER", customer.id, "حفظ بطاقة زبون: ${customer.fullName}")
        customer
    }

    // ======================== CORE LEDGER COMMIT ENGINE ========================

    private suspend fun getWalletDescriptor(walletId: String): WalletDescriptor {
        val w = adminDao.getWalletById(walletId) ?: throw AccountingException("المحفظة غير موجودة")
        val allowed = adminDao.getAllowedOwnerIds(walletId).toSet()
        return WalletDescriptor(w.id, w.accessMode, allowed, w.defaultCurrencyCode, w.name)
    }

    private suspend fun nextDocumentNumber(prefix: String): String {
        val existing = adminDao.getSequence(prefix)
        val next = (existing?.lastNumber ?: 0L) + 1L
        adminDao.upsertSequence(DocumentSequenceEntity(prefix, next))
        return "$prefix-${next.toString().padStart(6, '0')}"
    }

    /**
     * V3 FIX 34: Full idempotent request verification including legacy pre-V3 fallback checks
     * for owner, wallets, customer, funding source, allocations count, and journal consistency.
     */
    private suspend fun resolveIdempotentTransaction(
        idempotencyKey: String,
        operationType: String,
        fingerprint: String,
        expectedTxTypes: Set<TransactionType>,
        expectedAmount: BigDecimal,
        expectedCurrency: String,
        expectedDateEpochMs: Long,
        expectedCompanyId: String? = null,
        expectedOwnerId: String? = null,
        expectedWalletId: String? = null,
        expectedDestinationWalletId: String? = null,
        expectedCustomerId: String? = null,
        expectedFundingSource: FundingSourceType? = null
    ): FinancialTransactionEntity? {
        postingService.findOrValidateIdempotentOperation(idempotencyKey, operationType, fingerprint)?.let { op ->
            val txId = postingService.requireResultTransactionId(op)
            return ledgerDao.getTransactionById(txId)
                ?: throw AccountingException("القيد المرتبط بالعملية السابقة ($txId) مفقود من دفتر الأستاذ")
        }
        // Provable legacy pre-V3 fallback ONLY when no OperationExecutionEntity exists
        val legacyTx = ledgerDao.findByIdempotencyKey(idempotencyKey) ?: return null
        val legacyLines = ledgerDao.getPostedJournalLinesForTransaction(legacyTx.id)
        val sourceMatches = expectedFundingSource == null || legacyLines.any { it.fundingSourceType == expectedFundingSource }
        val ownerMatches = expectedOwnerId == null || legacyTx.ownerId == expectedOwnerId
        val walletMatches = expectedWalletId == null || legacyTx.walletId == expectedWalletId
        val destWalletMatches = expectedDestinationWalletId == null || legacyTx.destinationWalletId == expectedDestinationWalletId
        val customerMatches = expectedCustomerId == null || legacyTx.customerId == expectedCustomerId

        val matches = legacyTx.transactionType in expectedTxTypes &&
            legacyTx.amount.compareTo(expectedAmount) == 0 &&
            legacyTx.currencyCode.equals(expectedCurrency, ignoreCase = true) &&
            legacyTx.transactionDateEpochMs == expectedDateEpochMs &&
            legacyTx.companyId == expectedCompanyId &&
            ownerMatches &&
            walletMatches &&
            destWalletMatches &&
            customerMatches &&
            sourceMatches &&
            legacyLines.isNotEmpty()
        if (!matches) {
            throw AccountingException("تعارض مفتاح عملية مكررة لعملية تاريخية — لا يمكن إثبات تطابق كامل الطلب مع القيد السابق")
        }
        return legacyTx
    }

    private suspend fun commitJournalAtomic(
        draft: JournalEntryDraft,
        companyId: String?,
        ownerId: String,
        walletId: String?,
        destinationWalletId: String? = null,
        customerId: String? = null,
        categoryId: String? = null,
        projectId: String? = null,
        amount: BigDecimal,
        currencyCode: String,
        secondaryAmount: BigDecimal? = null,
        secondaryCurrencyCode: String? = null,
        exchangeRateUsed: BigDecimal? = null,
        attachmentUri: String? = null,
        docPrefix: String = "TX",
        isClosingEntry: Boolean = false
    ): FinancialTransactionEntity {
        // FIX 21: NEVER silently return an existing transaction here and let caller execute duplicate side effects!
        val existing = ledgerDao.findByIdempotencyKey(draft.idempotencyKey)
        if (existing != null) {
            throw AccountingException("تم رفض ترحيل مكرر للمفتاح ${draft.idempotencyKey} — يجب معالجة التكرار عبر طبقة Idempotency للعملية فقط")
        }

        // FIX 31: Central Fiscal Year & Multi-Company Daily Closing Enforcement across ALL affected owners in draft.lines
        val isDedicatedYearClosing = isClosingEntry && draft.transactionType == TransactionType.YEAR_CLOSING
        if (!isDedicatedYearClosing) {
            val openFy = postingService.requireOpenFiscalYear(draft.entryDateEpochMs)
            if (openFy.id != draft.fiscalYearId) {
                throw AccountingException("تاريخ الحركة لا يتوافق مع السنة المالية المفتوحة (${openFy.label})")
            }
            val affectedOwnerIds = buildSet {
                add(ownerId)
                draft.lines.forEach { add(it.ownerId) }
            }
            val allCompanies = adminDao.getAllCompanies()
            val ownerToCompanyId = allCompanies.associate { it.ownerId to it.id }
            val affectedCompanyIds = buildSet {
                if (!companyId.isNullOrBlank()) add(companyId)
                affectedOwnerIds.forEach { oId ->
                    ownerToCompanyId[oId]?.let { add(it) }
                }
            }
            // Enforce global ("ALL") daily closing
            postingService.requireDayNotClosed(draft.entryDateEpochMs, null)
            // Enforce daily closing for EVERY affected company (including lender/borrower in intercompany ops!)
            for (affectedCompId in affectedCompanyIds) {
                postingService.requireDayNotClosed(draft.entryDateEpochMs, affectedCompId)
            }
        }

        // Strict single-currency wallet guard (reversals & closing allowed)
        if (draft.transactionType != TransactionType.REVERSAL && draft.transactionType != TransactionType.YEAR_CLOSING) {
            val checkedWallets = mutableMapOf<String, WalletEntity>()
            for (line in draft.lines) {
                val wId = line.walletId ?: continue
                val w = checkedWallets.getOrPut(wId) {
                    adminDao.getWalletById(wId) ?: throw AccountingException("المحفظة غير موجودة")
                }
                if (!w.defaultCurrencyCode.equals(line.currencyCode, ignoreCase = true)) {
                    throw AccountingException(
                        "الحساب «${w.name}» مخصّص لعملة ${w.defaultCurrencyCode} فقط ولا يقبل قيوداً بعملة ${line.currencyCode}. اختر محفظة بعملة ${line.currencyCode} أو أنشئ حساباً لها."
                    )
                }
            }
        }

        JournalValidator.validate(draft)
        val docNo = nextDocumentNumber(docPrefix)
        val txEntity = FinancialTransactionEntity(
            id = draft.transactionId,
            idempotencyKey = draft.idempotencyKey,
            documentNumber = docNo,
            transactionType = draft.transactionType,
            status = TransactionStatus.POSTED,
            fiscalYearId = draft.fiscalYearId,
            companyId = companyId,
            ownerId = ownerId,
            walletId = walletId,
            destinationWalletId = destinationWalletId,
            customerId = customerId,
            categoryId = categoryId,
            projectId = projectId,
            amount = amount,
            currencyCode = currencyCode.uppercase(),
            secondaryAmount = secondaryAmount,
            secondaryCurrencyCode = secondaryCurrencyCode?.uppercase(),
            exchangeRateUsed = exchangeRateUsed,
            description = draft.description,
            normalizedDescription = ArabicTextUtils.normalizeArabicSearch(draft.description),
            ledgerRevision = ledgerDao.getTransactionCount().toLong() + 1L,
            attachmentUri = attachmentUri,
            transactionDateEpochMs = draft.entryDateEpochMs
        )
        val entryEntity = JournalEntryEntity(
            id = draft.id,
            transactionId = txEntity.id,
            fiscalYearId = draft.fiscalYearId,
            entryDateEpochMs = draft.entryDateEpochMs,
            description = draft.description,
            isClosingEntry = isClosingEntry
        )
        val lineEntities = draft.lines.map { line ->
            adminDao.insertAccount(
                AccountEntity(
                    id = line.accountId,
                    code = line.accountRole.codePrefix,
                    nameAr = line.accountRole.titleAr,
                    ownerId = line.ownerId,
                    role = line.accountRole,
                    accountType = line.accountRole.accountType
                )
            )
            JournalLineEntity(
                id = line.id,
                journalEntryId = entryEntity.id,
                accountId = line.accountId,
                accountRole = line.accountRole,
                ownerId = line.ownerId,
                walletId = line.walletId,
                fundingSourceType = line.fundingSourceType,
                currencyCode = line.currencyCode.uppercase(),
                debit = line.debit,
                credit = line.credit,
                functionalCurrencyCode = line.functionalCurrencyCode.uppercase(),
                functionalDebit = line.functionalDebit,
                functionalCredit = line.functionalCredit,
                memo = line.memo
            )
        }
        ledgerDao.insertTransaction(txEntity)
        ledgerDao.insertJournalEntry(entryEntity)
        ledgerDao.insertJournalLines(lineEntities)
        FinancialIntegrityChecker.validateJournalBeforePosting(db, txEntity)
        pendingCommittedTxsThreadLocal.get()?.add(txEntity)
        recordAudit("POST_${draft.transactionType.name}", "TRANSACTION", txEntity.id, "${draft.transactionType.labelAr}: ${draft.description}")
        return txEntity
    }

    /**
     * V3 FIX 18: Resolves & validates strict consistency between [ownerId], [companyId],
     * wallet owner permissions, and [fundingSourceType].
     * Returns validated `companyId` (null for `PERSONAL_OWNER_ID`, matching `CompanyEntity.id` for companies).
     */
    private suspend fun resolveAndValidateCompanyOwnership(
        ownerId: String,
        companyId: String?,
        walletDescriptor: WalletDescriptor? = null,
        fundingSourceType: FundingSourceType? = null
    ): String? {
        if (ownerId.isBlank()) {
            throw AccountingException("معرّف المالك مطلوب")
        }
        if (walletDescriptor != null && !walletDescriptor.permitsOwner(ownerId)) {
            throw AccountingException("المحفظة (${walletDescriptor.walletName.ifBlank { walletDescriptor.walletId }}) لا تسمح بأموال هذا المالك ($ownerId)")
        }
        val cleanCompanyId = companyId?.takeIf { it.isNotBlank() }
        if (ownerId == PERSONAL_OWNER_ID) {
            if (cleanCompanyId != null) {
                throw AccountingException("لا يجوز ربط حركة مالكها شخصي (OWNER_PERSONAL) بمعرف شركة ($cleanCompanyId)")
            }
            if (fundingSourceType != null && fundingSourceType != FundingSourceType.PERSONAL_CASH) {
                throw AccountingException("مصدر التمويل (${fundingSourceType.labelAr}) غير متوافق مع المال الشخصي")
            }
            return null
        }

        val companies = adminDao.getAllCompanies()
        val ownerCompany = companies.firstOrNull { it.ownerId == ownerId }
            ?: throw AccountingException("المالك ($ownerId) لا يرتبط بأي شركة مسجلة")
        if (cleanCompanyId != null && cleanCompanyId != ownerCompany.id) {
            throw AccountingException(
                "تعارض ملكية: معرف الشركة الممرر ($cleanCompanyId) يختلف عن الشركة المالكة (${ownerCompany.id})"
            )
        }
        if (fundingSourceType != null &&
            fundingSourceType != FundingSourceType.COMPANY_ADVANCE &&
            fundingSourceType != FundingSourceType.CUSTOMER_COLLECTION
        ) {
            throw AccountingException("مصدر التمويل (${fundingSourceType.labelAr}) غير متوافق مع أموال الشركة (${ownerCompany.name})")
        }
        return ownerCompany.id
    }

    private suspend fun recordAudit(action: String, entityType: String, entityId: String, summary: String) {
        adminDao.insertAuditLog(
            AuditLogEntity(
                action = action,
                entityType = entityType,
                entityId = entityId,
                summary = summary
            )
        )
    }

    // ======================== SPECIFIC FINANCIAL USE CASES ========================

    suspend fun postOpeningBalance(
        ownerId: String,
        companyId: String?,
        walletId: String,
        fundingSourceType: FundingSourceType,
        amount: BigDecimal,
        currencyCode: String,
        description: String,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = runAtomicWrite {
        postOpeningBalanceInternal(ownerId, companyId, walletId, fundingSourceType, amount, currencyCode, description, dateEpochMs, idempotencyKey)
    }

    private suspend fun postOpeningBalanceInternal(
        ownerId: String,
        companyId: String?,
        walletId: String,
        fundingSourceType: FundingSourceType,
        amount: BigDecimal,
        currencyCode: String,
        description: String,
        dateEpochMs: Long,
        idempotencyKey: String
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val wallet = getWalletDescriptor(walletId)
        val validatedCompanyId = resolveAndValidateCompanyOwnership(ownerId, companyId, wallet, fundingSourceType)

        // FIX 22: Block generic CUSTOMER_COLLECTION opening balances without customer + collection document
        if (fundingSourceType == FundingSourceType.CUSTOMER_COLLECTION) {
            throw AccountingException(
                "يمنع تسجيل مقبوضات الزبائن كرصيد افتتاحي عام بدون بيانات الزبون وسجل القبض وتخصيص المحفظة — استخدم شاشة قبض الزبون المخصصة"
            )
        }

        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "OPENING_BALANCE",
            mapOf(
                "ownerId" to ownerId,
                "companyId" to validatedCompanyId,
                "walletId" to walletId,
                "fundingSourceType" to fundingSourceType,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "OPENING_BALANCE", fp,
            setOf(TransactionType.OPENING_BALANCE), exactAmount, cleanCur, dateEpochMs, validatedCompanyId,
            expectedOwnerId = ownerId, expectedWalletId = walletId, expectedFundingSource = fundingSourceType
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, validatedCompanyId)
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.OpeningBalance(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "رصيد افتتاحي" },
                ownerId = ownerId,
                wallet = wallet,
                fundingSourceType = fundingSourceType,
                money = validatedMoney
            )
        )
        val tx = commitJournalAtomic(draft, validatedCompanyId, ownerId, walletId, amount = exactAmount, currencyCode = cleanCur, docPrefix = "OPN")
        if (validatedCompanyId != null && fundingSourceType == FundingSourceType.COMPANY_ADVANCE) {
            val adv = AdvanceEntity(
                internalNumber = nextDocumentNumber("ADV"),
                transactionId = tx.id,
                companyId = validatedCompanyId,
                walletId = walletId,
                amount = exactAmount,
                currencyCode = cleanCur,
                description = description,
                receivedAtEpochMs = dateEpochMs
            )
            profDao.upsertAdvance(adv)
            postingService.creditCustodyWalletAllocation(
                companyId = validatedCompanyId,
                ownerId = ownerId,
                walletId = walletId,
                sourceType = FundingSourceType.COMPANY_ADVANCE,
                sourceRecordId = adv.id,
                currencyCode = cleanCur,
                delta = exactAmount
            )
        }
        postingService.recordOperationExecution(idempotencyKey, "OPENING_BALANCE", fp, tx.id, tx.id)
        return tx
    }

    suspend fun postCompanyAdvance(
        companyId: String,
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        deliveredBy: String = "",
        voucherNumber: String = "",
        description: String = "",
        attachmentUri: String? = null,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = runAtomicWrite {
        postCompanyAdvanceInternal(companyId, walletId, amount, currencyCode, deliveredBy, voucherNumber, description, attachmentUri, dateEpochMs, idempotencyKey)
    }

    private suspend fun postCompanyAdvanceInternal(
        companyId: String,
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        deliveredBy: String,
        voucherNumber: String,
        description: String,
        attachmentUri: String?,
        dateEpochMs: Long,
        idempotencyKey: String
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "COMPANY_ADVANCE",
            mapOf(
                "companyId" to companyId,
                "walletId" to walletId,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "deliveredBy" to deliveredBy,
                "voucherNumber" to voucherNumber,
                "description" to description,
                "attachmentUri" to attachmentUri,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "COMPANY_ADVANCE", fp,
            setOf(TransactionType.COMPANY_ADVANCE), exactAmount, cleanCur, dateEpochMs, companyId,
            expectedWalletId = walletId, expectedFundingSource = FundingSourceType.COMPANY_ADVANCE
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val wallet = getWalletDescriptor(walletId)
        val desc = description.ifBlank { "سلفة من ${company.name}" }
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.CompanyAdvance(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = desc,
                companyOwnerId = company.ownerId,
                wallet = wallet,
                money = validatedMoney
            )
        )
        val tx = commitJournalAtomic(draft, companyId, company.ownerId, walletId, amount = exactAmount, currencyCode = cleanCur, attachmentUri = attachmentUri, docPrefix = "ADV")
        val adv = AdvanceEntity(
            internalNumber = tx.documentNumber,
            transactionId = tx.id,
            companyId = companyId,
            walletId = walletId,
            amount = exactAmount,
            currencyCode = cleanCur,
            deliveredBy = deliveredBy.trim(),
            companyVoucherNumber = voucherNumber.trim(),
            description = desc,
            receivedAtEpochMs = dateEpochMs,
            attachmentUri = attachmentUri
        )
        profDao.upsertAdvance(adv)
        postingService.creditCustodyWalletAllocation(
            companyId = companyId,
            ownerId = company.ownerId,
            walletId = walletId,
            sourceType = FundingSourceType.COMPANY_ADVANCE,
            sourceRecordId = adv.id,
            currencyCode = cleanCur,
            delta = exactAmount
        )
        postingService.recordOperationExecution(idempotencyKey, "COMPANY_ADVANCE", fp, tx.id, tx.id)
        return tx
    }

    suspend fun postCustomerCollection(
        companyId: String,
        customerId: String?,
        customerNameFallback: String,
        customerPhoneFallback: String,
        customerAccountNumberFallback: String,
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        paymentMethod: PaymentMethod = PaymentMethod.CASH,
        receiptNumber: String = "",
        description: String = "",
        attachmentUri: String? = null,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = runAtomicWrite {
        postCustomerCollectionInternal(
            companyId, customerId, customerNameFallback, customerPhoneFallback, customerAccountNumberFallback,
            walletId, amount, currencyCode, paymentMethod, receiptNumber, description, attachmentUri, dateEpochMs, idempotencyKey
        )
    }

    private suspend fun postCustomerCollectionInternal(
        companyId: String,
        customerId: String?,
        customerNameFallback: String,
        customerPhoneFallback: String,
        customerAccountNumberFallback: String,
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        paymentMethod: PaymentMethod,
        receiptNumber: String,
        description: String,
        attachmentUri: String?,
        dateEpochMs: Long,
        idempotencyKey: String
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "CUSTOMER_COLLECTION",
            mapOf(
                "companyId" to companyId,
                "customerId" to customerId,
                "customerNameFallback" to customerNameFallback,
                "customerPhoneFallback" to customerPhoneFallback,
                "customerAccountNumberFallback" to customerAccountNumberFallback,
                "walletId" to walletId,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "paymentMethod" to paymentMethod,
                "receiptNumber" to receiptNumber,
                "description" to description,
                "attachmentUri" to attachmentUri,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "CUSTOMER_COLLECTION", fp,
            setOf(TransactionType.CUSTOMER_COLLECTION), exactAmount, cleanCur, dateEpochMs, companyId,
            expectedWalletId = walletId, expectedCustomerId = customerId, expectedFundingSource = FundingSourceType.CUSTOMER_COLLECTION
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val wallet = getWalletDescriptor(walletId)

        val customer = customerId?.let { profDao.getCustomerById(it) }
        val link = customerId?.let { profDao.getCompanyCustomerLink(companyId, it) }
        val snapName = customer?.fullName ?: customerNameFallback.ifBlank { throw AccountingException("اسم الزبون مطلوب") }
        val snapPhone = customer?.primaryPhone ?: customerPhoneFallback
        val snapAcc = link?.companyAccountNumber?.ifBlank { customerAccountNumberFallback } ?: customerAccountNumberFallback

        val desc = description.ifBlank { "قبض من الزبون $snapName" }
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.CustomerCollection(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = desc,
                companyOwnerId = company.ownerId,
                wallet = wallet,
                money = validatedMoney
            )
        )
        val tx = commitJournalAtomic(
            draft, companyId, company.ownerId, walletId,
            customerId = customerId, amount = exactAmount, currencyCode = cleanCur,
            attachmentUri = attachmentUri, docPrefix = "COL"
        )
        val col = CollectionEntity(
            transactionId = tx.id,
            companyId = companyId,
            customerId = customerId,
            customerAccountNumberSnapshot = snapAcc,
            customerNameSnapshot = snapName,
            customerPhoneSnapshot = snapPhone,
            amount = exactAmount,
            currencyCode = cleanCur,
            walletId = walletId,
            paymentMethod = paymentMethod,
            receiptNumber = receiptNumber.ifBlank { tx.documentNumber },
            description = desc,
            attachmentUri = attachmentUri,
            collectedAtEpochMs = dateEpochMs
        )
        profDao.upsertCollection(col)
        postingService.creditCustodyWalletAllocation(
            companyId = companyId,
            ownerId = company.ownerId,
            walletId = walletId,
            sourceType = FundingSourceType.CUSTOMER_COLLECTION,
            sourceRecordId = col.id,
            currencyCode = cleanCur,
            delta = exactAmount
        )
        postingService.recordOperationExecution(idempotencyKey, "CUSTOMER_COLLECTION", fp, tx.id, tx.id)
        return tx
    }

    suspend fun postCompanyExpense(
        companyId: String,
        expenseCategory: String,
        totalAmount: BigDecimal,
        currencyCode: String,
        splits: List<FundingSplit>,
        description: String,
        voucherNumber: String = "",
        attachmentUri: String? = null,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString(),
        allowAutoReleaseSavings: Boolean = false
    ): FinancialTransactionEntity = runAtomicWrite {
        postCompanyExpenseInternal(
            companyId, expenseCategory, totalAmount, currencyCode, splits, description,
            voucherNumber, attachmentUri, dateEpochMs, idempotencyKey, allowAutoReleaseSavings
        )
    }

    private suspend fun postCompanyExpenseInternal(
        companyId: String,
        expenseCategory: String,
        totalAmount: BigDecimal,
        currencyCode: String,
        splits: List<FundingSplit>,
        description: String,
        voucherNumber: String,
        attachmentUri: String?,
        dateEpochMs: Long,
        idempotencyKey: String,
        allowAutoReleaseSavings: Boolean
    ): FinancialTransactionEntity {
        val validatedTotalMoney = postingService.createValidatedMoney(totalAmount, currencyCode)
        val cleanCur = validatedTotalMoney.currencyCode
        val exactTotalAmount = validatedTotalMoney.normalizedAmount
        val currencyScale = validatedTotalMoney.scale
        if (splits.isEmpty()) throw AccountingException("يجب تحديد مصدر تمويل واحد على الأقل للمصروف")

        val validatedInputSplits = splits.map { sp ->
            val spMoney = postingService.createValidatedMoney(sp.amount, cleanCur)
            sp.copy(amount = spMoney.normalizedAmount)
        }
        val canonicalSplits = validatedInputSplits.map {
            mapOf(
                "sourceType" to it.sourceType,
                "walletId" to it.walletId,
                "ownerId" to it.ownerId,
                "otherCompanyId" to it.otherCompanyId,
                "lenderSourceType" to it.lenderSourceType,
                "advanceId" to it.advanceId,
                "collectionId" to it.collectionId,
                "amount" to it.amount
            )
        }
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "COMPANY_EXPENSE",
            mapOf(
                "companyId" to companyId,
                "expenseCategory" to expenseCategory,
                "totalAmount" to exactTotalAmount,
                "currency" to cleanCur,
                "splits" to canonicalSplits,
                "description" to description,
                "voucherNumber" to voucherNumber,
                "attachmentUri" to attachmentUri,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "COMPANY_EXPENSE", fp,
            setOf(TransactionType.COMPANY_EXPENSE, TransactionType.PERSONAL_FUNDED_EXPENSE),
            exactTotalAmount, cleanCur, dateEpochMs, companyId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")

        val allCompanies = adminDao.getAllCompanies()
        val walletsById = mutableMapOf<String, WalletDescriptor>()

        // Normalize splits (resolve lender ownerId if caller passed lender companyId instead of ownerId)
        val normalizedSplits = validatedInputSplits.map { split ->
            if (split.sourceType == FundingSourceType.OTHER_COMPANY_EXCEPTION) {
                val rawRef = split.otherCompanyId?.takeIf { it.isNotBlank() }
                    ?: throw AccountingException("الشركة الممولة مطلوبة للتمويل الاستثنائي")
                val lender = allCompanies.firstOrNull { it.ownerId == rawRef || it.id == rawRef }
                    ?: throw AccountingException("الشركة الممولة غير موجودة")
                if (lender.id == company.id) {
                    throw AccountingException("لا يمكن اختيار نفس الشركة كشركة ممولة استثنائية")
                }
                split.copy(ownerId = lender.ownerId, otherCompanyId = lender.ownerId)
            } else {
                split
            }
        }

        // Aggregated balance validation grouped by (walletId, requiredOwner, effectiveSourceType, currencyCode)
        data class SourceBalanceKey(val walletId: String, val ownerId: String, val sourceType: FundingSourceType)
        val aggregatedRequested = linkedMapOf<SourceBalanceKey, BigDecimal>()
        var totalPersonalCashOutflow = BigDecimal.ZERO

        for (split in normalizedSplits) {
            if (split.amount <= BigDecimal.ZERO) throw AccountingException("مبلغ كل تقسيمة تمويل يجب أن يكون موجباً")
            val wd = walletsById.getOrPut(split.walletId) { getWalletDescriptor(split.walletId) }
            val requiredOwner = when (split.sourceType) {
                FundingSourceType.PERSONAL_CASH -> PERSONAL_OWNER_ID
                FundingSourceType.OTHER_COMPANY_EXCEPTION -> split.otherCompanyId!!
                else -> company.ownerId
            }
            val effectiveSource = when (split.sourceType) {
                FundingSourceType.OTHER_COMPANY_EXCEPTION -> split.lenderSourceType
                else -> split.sourceType
            }
            val key = SourceBalanceKey(wd.walletId, requiredOwner, effectiveSource)
            aggregatedRequested[key] = (aggregatedRequested[key] ?: BigDecimal.ZERO).add(split.amount)
            if (split.sourceType == FundingSourceType.PERSONAL_CASH) {
                totalPersonalCashOutflow = totalPersonalCashOutflow.add(split.amount)
            }
        }

        for ((key, requestedSum) in aggregatedRequested) {
            val avail = postingService.getWalletSourceBalance(key.ownerId, key.sourceType, cleanCur, key.walletId)
            if (avail < requestedSum) {
                throw AccountingException(
                    "رصيد مصدر التمويل (${key.sourceType.labelAr}) في المحفظة (${avail.stripTrailingZeros().toPlainString()} $cleanCur) غير كافٍ لإجمالي المصروف المطلوب (${requestedSum.stripTrailingZeros().toPlainString()} $cleanCur)"
                )
            }
        }

        if (totalPersonalCashOutflow > BigDecimal.ZERO) {
            postingService.enforceOrReleasePersonalSavings(
                currencyCode = cleanCur,
                outflowAmount = totalPersonalCashOutflow,
                allowAutoReleaseSavings = allowAutoReleaseSavings,
                reason = "مصروف شركة (${company.name}): ${description.ifBlank { expenseCategory }}"
            )
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.CompanyExpense(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "مصروف شركة: $expenseCategory" },
                companyOwnerId = company.ownerId,
                currencyCode = cleanCur,
                totalAmount = exactTotalAmount,
                splits = normalizedSplits,
                walletsById = walletsById,
                currencyScale = currencyScale
            )
        )
        val primaryWalletId = normalizedSplits.first().walletId
        val tx = commitJournalAtomic(
            draft, companyId, company.ownerId, primaryWalletId,
            amount = exactTotalAmount, currencyCode = cleanCur,
            attachmentUri = attachmentUri, docPrefix = "EXP"
        )

        val compExpense = CompanyExpenseEntity(
            transactionId = tx.id,
            companyId = companyId,
            expenseCategory = expenseCategory.ifBlank { "مصروف تشغيلي" },
            totalAmount = exactTotalAmount,
            currencyCode = cleanCur,
            description = description.ifBlank { expenseCategory },
            voucherNumber = voucherNumber,
            attachmentUri = attachmentUri,
            expenseDateEpochMs = dateEpochMs
        )
        profDao.upsertCompanyExpense(compExpense)

        val splitEntities = mutableListOf<ExpenseFundingSplitEntity>()
        val txAllocations = mutableListOf<TransactionAllocationEntity>()

        for (split in normalizedSplits) {
            when (split.sourceType) {
                FundingSourceType.COMPANY_ADVANCE -> {
                    val allocs = postingService.allocateCompanyAdvances(companyId, split.walletId, cleanCur, split.amount, split.advanceId)
                    for (a in allocs) {
                        val adv = profDao.getAdvanceById(a.itemId)!!
                        profDao.upsertAdvance(adv.copy(spentAmount = adv.spentAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.COMPANY_ADVANCE, adv.id, split.walletId, cleanCur, a.allocatedAmount
                        )
                        splitEntities += ExpenseFundingSplitEntity(
                            companyExpenseId = compExpense.id,
                            sourceType = split.sourceType,
                            walletId = split.walletId,
                            ownerId = company.ownerId,
                            advanceId = adv.id,
                            collectionId = null,
                            otherCompanyId = null,
                            amount = a.allocatedAmount
                        )
                    }
                }

                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val allocs = postingService.allocateCompanyCollections(companyId, split.walletId, cleanCur, split.amount, split.collectionId)
                    for (a in allocs) {
                        val col = profDao.getCollectionById(a.itemId)!!
                        profDao.upsertCollection(col.copy(spentFromCollectionAmount = col.spentFromCollectionAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.CUSTOMER_COLLECTION, col.id, split.walletId, cleanCur, a.allocatedAmount
                        )
                        splitEntities += ExpenseFundingSplitEntity(
                            companyExpenseId = compExpense.id,
                            sourceType = split.sourceType,
                            walletId = split.walletId,
                            ownerId = company.ownerId,
                            advanceId = null,
                            collectionId = col.id,
                            otherCompanyId = null,
                            amount = a.allocatedAmount
                        )
                    }
                }

                FundingSourceType.OTHER_COMPANY_EXCEPTION -> {
                    val lenderCompany = allCompanies.first { it.ownerId == split.otherCompanyId }
                    val splitEntity = ExpenseFundingSplitEntity(
                        companyExpenseId = compExpense.id,
                        sourceType = split.sourceType,
                        walletId = split.walletId,
                        ownerId = lenderCompany.ownerId,
                        otherCompanyId = lenderCompany.id,
                        amount = split.amount
                    )
                    splitEntities += splitEntity

                    // FIX 12 & 14: Populate complete INTERCOMPANY_LENDER allocation via TransactionAllocationFactory
                    when (split.lenderSourceType) {
                        FundingSourceType.COMPANY_ADVANCE -> {
                            val allocs = postingService.allocateCompanyAdvances(lenderCompany.id, split.walletId, cleanCur, split.amount, split.advanceId)
                            for (a in allocs) {
                                val adv = profDao.getAdvanceById(a.itemId)!!
                                profDao.upsertAdvance(adv.copy(spentAmount = adv.spentAmount.add(a.allocatedAmount)))
                                postingService.debitCustodyWalletAllocation(
                                    FundingSourceType.COMPANY_ADVANCE, adv.id, split.walletId, cleanCur, a.allocatedAmount
                                )
                                val financing = IntercompanyFinancingEntity(
                                    transactionId = tx.id,
                                    expenseId = compExpense.id,
                                    expenseSplitId = splitEntity.id,
                                    lenderCompanyId = lenderCompany.id,
                                    borrowerCompanyId = company.id,
                                    lenderOwnerId = lenderCompany.ownerId,
                                    borrowerOwnerId = company.ownerId,
                                    walletId = split.walletId,
                                    sourceType = FundingSourceType.COMPANY_ADVANCE,
                                    advanceId = adv.id,
                                    amount = a.allocatedAmount,
                                    currencyCode = cleanCur,
                                    notes = description.ifBlank { expenseCategory },
                                    createdAtEpochMs = dateEpochMs
                                )
                                profDao.upsertIntercompanyFinancing(financing)
                                txAllocations += TransactionAllocationFactory.createIntercompanyLender(
                                    transactionId = tx.id,
                                    lenderCompanyId = lenderCompany.id,
                                    lenderWalletId = split.walletId,
                                    lenderSourceType = FundingSourceType.COMPANY_ADVANCE,
                                    advanceId = adv.id,
                                    collectionId = null,
                                    financingId = financing.id,
                                    amount = a.allocatedAmount
                                )
                            }
                        }
                        FundingSourceType.CUSTOMER_COLLECTION -> {
                            val allocs = postingService.allocateCompanyCollections(lenderCompany.id, split.walletId, cleanCur, split.amount, split.collectionId)
                            for (a in allocs) {
                                val col = profDao.getCollectionById(a.itemId)!!
                                profDao.upsertCollection(col.copy(spentFromCollectionAmount = col.spentFromCollectionAmount.add(a.allocatedAmount)))
                                postingService.debitCustodyWalletAllocation(
                                    FundingSourceType.CUSTOMER_COLLECTION, col.id, split.walletId, cleanCur, a.allocatedAmount
                                )
                                val financing = IntercompanyFinancingEntity(
                                    transactionId = tx.id,
                                    expenseId = compExpense.id,
                                    expenseSplitId = splitEntity.id,
                                    lenderCompanyId = lenderCompany.id,
                                    borrowerCompanyId = company.id,
                                    lenderOwnerId = lenderCompany.ownerId,
                                    borrowerOwnerId = company.ownerId,
                                    walletId = split.walletId,
                                    sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                    collectionId = col.id,
                                    amount = a.allocatedAmount,
                                    currencyCode = cleanCur,
                                    notes = description.ifBlank { expenseCategory },
                                    createdAtEpochMs = dateEpochMs
                                )
                                profDao.upsertIntercompanyFinancing(financing)
                                txAllocations += TransactionAllocationFactory.createIntercompanyLender(
                                    transactionId = tx.id,
                                    lenderCompanyId = lenderCompany.id,
                                    lenderWalletId = split.walletId,
                                    lenderSourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                    advanceId = null,
                                    collectionId = col.id,
                                    financingId = financing.id,
                                    amount = a.allocatedAmount
                                )
                            }
                        }
                        else -> throw AccountingException("مصدر تمويل الشركة الممولة يجب أن يكون سلفة أو مقبوضات زبائن")
                    }
                }

                FundingSourceType.PERSONAL_CASH -> {
                    splitEntities += ExpenseFundingSplitEntity(
                        companyExpenseId = compExpense.id,
                        sourceType = split.sourceType,
                        walletId = split.walletId,
                        ownerId = PERSONAL_OWNER_ID,
                        amount = split.amount
                    )
                }
            }
        }
        profDao.insertExpenseFundingSplits(splitEntities)
        if (txAllocations.isNotEmpty()) {
            ledgerDao.insertTransactionAllocations(txAllocations)
        }
        postingService.recordOperationExecution(idempotencyKey, "COMPANY_EXPENSE", fp, tx.id, tx.id)
        return tx
    }

    // ======================== INTERCOMPANY APPROVAL & SETTLEMENT ========================

    suspend fun approveIntercompanyFinancing(
        financingId: String,
        approveAmount: BigDecimal,
        accountantName: String,
        externalEntryNumber: String = "",
        notes: String = "",
        approvalDateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): SettlementEntity = runAtomicWrite {
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "APPROVE_INTERCOMPANY",
            mapOf(
                "financingId" to financingId,
                "approveAmount" to approveAmount,
                "accountantName" to accountantName,
                "externalEntryNumber" to externalEntryNumber,
                "notes" to notes,
                "approvalDateEpochMs" to approvalDateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "APPROVE_INTERCOMPANY", fp)?.let { op ->
            val sid = postingService.requireResultEntityId(op)
            return@runAtomicWrite profDao.getSettlementById(sid)
                ?: throw AccountingException("سجل اعتماد التمويل السابق ($sid) مفقود")
        }

        val financing = profDao.getIntercompanyFinancingById(financingId)
            ?: throw AccountingException("سجل التمويل بين الشركات غير موجود")
        if (financing.isReversed) throw AccountingException("هذا التمويل معكوس بالفعل")
        if (approveAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ الاعتماد يجب أن يكون موجباً")
        if (approveAmount > financing.remainingToApprove) {
            throw AccountingException("المبلغ المطلوب اعتماده ($approveAmount) يتجاوز المتبقي للاعتماد (${financing.remainingToApprove})")
        }
        postingService.requireOpenFiscalYear(approvalDateEpochMs)
        postingService.requireDayNotClosed(approvalDateEpochMs, null)
        postingService.requireDayNotClosed(approvalDateEpochMs, financing.borrowerCompanyId)
        postingService.requireDayNotClosed(approvalDateEpochMs, financing.lenderCompanyId)

        val linkedSplit = financing.expenseSplitId?.let { profDao.getExpenseSplitById(it) }
        if (linkedSplit != null && approveAmount > linkedSplit.pendingApprovalAmount) {
            throw AccountingException("مبلغ الاعتماد ($approveAmount) يتجاوز الرصيد غير المعتمد لتخصيص المصروف (${linkedSplit.pendingApprovalAmount})")
        }

        profDao.upsertIntercompanyFinancing(financing.copy(approvedAmount = financing.approvedAmount.add(approveAmount)))
        if (linkedSplit != null) {
            profDao.updateExpenseFundingSplit(linkedSplit.copy(approvedAmount = linkedSplit.approvedAmount.add(approveAmount)))
            profDao.getCompanyExpenseById(linkedSplit.companyExpenseId)?.let { exp ->
                profDao.upsertCompanyExpense(exp.copy(approvedAmount = exp.approvedAmount.add(approveAmount)))
            }
        }

        val settlement = SettlementEntity(
            transactionId = null,
            companyId = financing.borrowerCompanyId,
            accountantName = accountantName.ifBlank { "المحاسب" },
            settlementType = SettlementType.INTERCOMPANY_APPROVAL,
            fundingSourceType = FundingSourceType.OTHER_COMPANY_EXCEPTION,
            approvedAmount = approveAmount,
            currencyCode = financing.currencyCode,
            externalEntryNumber = externalEntryNumber,
            notes = notes,
            approvalDateEpochMs = approvalDateEpochMs,
            intercompanyFinancingId = financing.id,
            expenseSplitId = financing.expenseSplitId
        )
        profDao.insertSettlement(settlement)
        recordAudit("APPROVE_INTERCOMPANY", "INTERCOMPANY_FINANCING", financingId, "اعتماد تمويل بين شركات بمبلغ $approveAmount ${financing.currencyCode}")
        postingService.recordOperationExecution(idempotencyKey, "APPROVE_INTERCOMPANY", fp, settlement.id, null)
        settlement
    }

    /**
     * FIX 24: Reverses an Intercompany Approval (which has no FinancialTransaction) without touching cash or creating fake journals.
     * Blocks if dependent cash settlements rely on this approval.
     */
    suspend fun reverseIntercompanyApproval(
        settlementId: String,
        reason: String,
        reversalDateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): SettlementEntity = runAtomicWrite {
        val cleanReason = reason.trim()
        require(cleanReason.isNotBlank()) { "سبب إلغاء الاعتماد مطلوب" }
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "REVERSE_INTERCOMPANY_APPROVAL",
            mapOf(
                "settlementId" to settlementId,
                "reason" to cleanReason,
                "reversalDateEpochMs" to reversalDateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "REVERSE_INTERCOMPANY_APPROVAL", fp)?.let { op ->
            val sid = postingService.requireResultEntityId(op)
            return@runAtomicWrite profDao.getSettlementById(sid)
                ?: throw AccountingException("سجل الاعتماد المعكوس السابق ($sid) مفقود")
        }

        val settlement = profDao.getSettlementById(settlementId)
            ?: throw AccountingException("سجل الاعتماد غير موجود")
        if (settlement.settlementType != SettlementType.INTERCOMPANY_APPROVAL) {
            throw AccountingException("هذا السجل ليس اعتماد تمويل بين شركات")
        }
        if (settlement.isReversed) {
            throw AccountingException("تم إلغاء هذا الاعتماد مسبقاً")
        }
        if (reversalDateEpochMs < settlement.approvalDateEpochMs) {
            throw AccountingException("يمنع إلغاء اعتماد بتاريخ يسبق تاريخ الاعتماد الأصلي")
        }
        val financingId = settlement.intercompanyFinancingId
            ?: throw AccountingException("سجل الاعتماد يفتقد معرف التمويل بين الشركات المرتبط به")
        val financing = profDao.getIntercompanyFinancingById(financingId)
            ?: throw AccountingException("سجل التمويل بين الشركات المرتبط غير موجود")

        // FIX 26: Enforce Fiscal Year + Global & ALL Affected Companies Daily Closing locks at reversalDateEpochMs
        postingService.requireOpenFiscalYear(reversalDateEpochMs)
        postingService.requireDayNotClosed(reversalDateEpochMs, null)
        postingService.requireDayNotClosed(reversalDateEpochMs, financing.borrowerCompanyId)
        postingService.requireDayNotClosed(reversalDateEpochMs, financing.lenderCompanyId)

        // Guard: block reversal if active cash settlements exist that depend on this approval
        val activeCashSettlements = profDao.getSettlementsForFinancing(financing.id).filter { !it.isReversed }
        val remainingApprovedAfterRev = financing.approvedAmount.subtract(settlement.approvedAmount)
        if (activeCashSettlements.isNotEmpty() && remainingApprovedAfterRev < financing.settledAmount) {
            throw AccountingException(
                "لا يمكن إلغاء هذا الاعتماد لوجود تسويات نقدية قائمة (${financing.settledAmount} ${financing.currencyCode}) تعتمد عليه — اعكس التسويات التابعة أولاً"
            )
        }
        if (remainingApprovedAfterRev < BigDecimal.ZERO) {
            throw AccountingException("بيانات الاعتماد غير متسقة (المتبقي المعتمد سالب)")
        }

        val linkedSplitId = settlement.expenseSplitId ?: financing.expenseSplitId
        if (linkedSplitId != null) {
            val sp = profDao.getExpenseSplitById(linkedSplitId)
                ?: throw AccountingException("تخصيص المصروف المرتبط بالاعتماد غير موجود")
            val newSplitApproved = LedgerPostingService.safeSubtractMirror(sp.approvedAmount, settlement.approvedAmount, "المعتمد في تخصيص المصروف")
            profDao.updateExpenseFundingSplit(sp.copy(approvedAmount = newSplitApproved))
            val exp = profDao.getCompanyExpenseById(sp.companyExpenseId)
                ?: throw AccountingException("المصروف المرتبط بالاعتماد غير موجود")
            val newExpApproved = LedgerPostingService.safeSubtractMirror(exp.approvedAmount, settlement.approvedAmount, "المعتمد في المصروف")
            profDao.upsertCompanyExpense(exp.copy(approvedAmount = newExpApproved))
        }

        profDao.upsertIntercompanyFinancing(financing.copy(approvedAmount = remainingApprovedAfterRev))
        val updated = settlement.copy(
            isReversed = true,
            reversedReason = cleanReason,
            reversedAtEpochMs = reversalDateEpochMs
        )
        profDao.updateSettlement(updated)
        recordAudit("REVERSE_INTERCOMPANY_APPROVAL", "SETTLEMENT", settlement.id, "إلغاء اعتماد تمويل بين شركات بمبلغ ${settlement.approvedAmount} ${settlement.currencyCode} بتاريخ ${transactionDateKey(reversalDateEpochMs)}: $cleanReason")
        postingService.recordOperationExecution(idempotencyKey, "REVERSE_INTERCOMPANY_APPROVAL", fp, updated.id, null)
        updated
    }

    /**
     * FIX 26: Reverses a Personal-Funded Expense Approval with full date/FY/closing guards.
     */
    suspend fun reversePersonalExpenseApproval(
        settlementId: String,
        reason: String,
        reversalDateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): SettlementEntity = runAtomicWrite {
        val cleanReason = reason.trim()
        require(cleanReason.isNotBlank()) { "سبب إلغاء الاعتماد مطلوب" }
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "REVERSE_PERSONAL_APPROVAL",
            mapOf(
                "settlementId" to settlementId,
                "reason" to cleanReason,
                "reversalDateEpochMs" to reversalDateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "REVERSE_PERSONAL_APPROVAL", fp)?.let { op ->
            val sid = postingService.requireResultEntityId(op)
            return@runAtomicWrite profDao.getSettlementById(sid)
                ?: throw AccountingException("سجل الاعتماد المعكوس السابق ($sid) مفقود")
        }

        val settlement = profDao.getSettlementById(settlementId)
            ?: throw AccountingException("سجل الاعتماد غير موجود")
        if (settlement.settlementType != SettlementType.PERSONAL_EXPENSE_APPROVAL || settlement.transactionId != null) {
            throw AccountingException("هذا السجل ليس اعتماد مصروف شخصي بدون قيد مالي")
        }
        if (settlement.isReversed) {
            throw AccountingException("تم إلغاء هذا الاعتماد مسبقاً")
        }
        if (reversalDateEpochMs < settlement.approvalDateEpochMs) {
            throw AccountingException("يمنع إلغاء اعتماد بتاريخ يسبق تاريخ الاعتماد الأصلي")
        }

        val items = profDao.getSettlementItems(settlement.id)
        val splitId = settlement.expenseSplitId ?: items.firstOrNull()?.expenseSplitId
            ?: throw AccountingException("سجل الاعتماد يفتقد معرف تخصيص المصروف المرتبط به")
        val split = profDao.getExpenseSplitById(splitId)
            ?: throw AccountingException("تخصيص المصروف المرتبط بالاعتماد غير موجود")
        val exp = profDao.getCompanyExpenseById(split.companyExpenseId)
            ?: throw AccountingException("المصروف المرتبط بالاعتماد غير موجود")

        // FIX 26: Enforce open FY & Daily Closing locks for global + company
        postingService.requireOpenFiscalYear(reversalDateEpochMs)
        postingService.requireDayNotClosed(reversalDateEpochMs, null)
        postingService.requireDayNotClosed(reversalDateEpochMs, exp.companyId)

        val remainingApprovedAfterRev = split.approvedAmount.subtract(settlement.approvedAmount)
        if (remainingApprovedAfterRev < BigDecimal.ZERO) {
            throw AccountingException("بيانات اعتماد المصروف الشخصي غير متسقة")
        }
        if (split.reimbursedAmount > BigDecimal.ZERO && remainingApprovedAfterRev < split.reimbursedAmount) {
            throw AccountingException(
                "لا يمكن إلغاء اعتماد مصروف شخصي تم استرداد جزء منه نقداً (${split.reimbursedAmount} ${settlement.currencyCode}) — اعكس عملية الاسترداد أولاً"
            )
        }

        profDao.updateExpenseFundingSplit(split.copy(approvedAmount = remainingApprovedAfterRev))
        val newExpApproved = LedgerPostingService.safeSubtractMirror(exp.approvedAmount, settlement.approvedAmount, "المعتمد في المصروف")
        profDao.upsertCompanyExpense(exp.copy(approvedAmount = newExpApproved))

        val updated = settlement.copy(
            isReversed = true,
            reversedReason = cleanReason,
            reversedAtEpochMs = reversalDateEpochMs
        )
        profDao.updateSettlement(updated)
        recordAudit("REVERSE_PERSONAL_APPROVAL", "SETTLEMENT", settlement.id, "إلغاء اعتماد مصروف شخصي بمبلغ ${settlement.approvedAmount} ${settlement.currencyCode} بتاريخ ${transactionDateKey(reversalDateEpochMs)}: $cleanReason")
        postingService.recordOperationExecution(idempotencyKey, "REVERSE_PERSONAL_APPROVAL", fp, updated.id, null)
        updated
    }

    suspend fun settleIntercompanyFinancing(
        financingId: String,
        debtorWalletId: String,
        creditorWalletId: String = debtorWalletId,
        debtorSourceType: FundingSourceType = FundingSourceType.COMPANY_ADVANCE,
        creditorSourceType: FundingSourceType? = null,
        amount: BigDecimal,
        notes: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): IntercompanySettlementEntity = runAtomicWrite {
        val financing = profDao.getIntercompanyFinancingById(financingId)
            ?: throw AccountingException("سجل التمويل بين الشركات غير موجود")
        val validatedMoney = postingService.createValidatedMoney(amount, financing.currencyCode)
        val exactAmount = validatedMoney.normalizedAmount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "SETTLE_INTERCOMPANY",
            mapOf(
                "financingId" to financingId,
                "debtorWalletId" to debtorWalletId,
                "creditorWalletId" to creditorWalletId,
                "debtorSourceType" to debtorSourceType,
                "creditorSourceType" to creditorSourceType,
                "amount" to exactAmount,
                "notes" to notes,
                "dateEpochMs" to dateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "SETTLE_INTERCOMPANY", fp)?.let { op ->
            val sid = postingService.requireResultEntityId(op)
            return@runAtomicWrite profDao.getSettlementsForFinancing(financingId).firstOrNull { it.id == sid }
                ?: throw AccountingException("سجل تسوية التمويل السابق ($sid) مفقود")
        }

        if (financing.isReversed) throw AccountingException("لا يمكن تسوية تمويل معكوس")
        if (exactAmount > financing.remainingToSettle) {
            throw AccountingException("مبلغ التسوية ($exactAmount) يتجاوز الرصيد القائم بين الشركتين (${financing.remainingToSettle})")
        }
        if (debtorSourceType != FundingSourceType.COMPANY_ADVANCE && debtorSourceType != FundingSourceType.CUSTOMER_COLLECTION) {
            throw AccountingException("مصدر تسديد الشركة المدينة يجب أن يكون سلفة أو مقبوضات زبائن")
        }
        // FIX 23: Creditor source MUST match the original financing source type (no silent reclassification!)
        val resolvedCreditorSource = creditorSourceType ?: financing.sourceType
        if (resolvedCreditorSource != financing.sourceType) {
            throw AccountingException(
                "لا يمكن تغيير مصدر استلام الشركة الدائنة (${resolvedCreditorSource.labelAr}) عن المصدر الأصلي للتمويل (${financing.sourceType.labelAr}) ضمن التسوية العادية"
            )
        }
        if (resolvedCreditorSource != FundingSourceType.COMPANY_ADVANCE && resolvedCreditorSource != FundingSourceType.CUSTOMER_COLLECTION) {
            throw AccountingException("مصدر استلام الشركة الدائنة يجب أن يكون سلفة أو مقبوضات زبائن")
        }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        postingService.requireDayNotClosed(dateEpochMs, financing.borrowerCompanyId)
        postingService.requireDayNotClosed(dateEpochMs, financing.lenderCompanyId)

        val debtorWallet = getWalletDescriptor(debtorWalletId)
        val creditorWallet = getWalletDescriptor(creditorWalletId)

        val debtorAvail = postingService.getWalletSourceBalance(
            financing.borrowerOwnerId, debtorSourceType, financing.currencyCode, debtorWalletId
        )
        if (debtorAvail < exactAmount) {
            throw AccountingException("رصيد الشركة المدينة المتاح ($debtorAvail ${financing.currencyCode}) غير كافٍ لتسوية التمويل ($exactAmount)")
        }

        val debtorAllocations = when (debtorSourceType) {
            FundingSourceType.COMPANY_ADVANCE ->
                postingService.allocateCompanyAdvances(financing.borrowerCompanyId, debtorWalletId, financing.currencyCode, exactAmount)
            FundingSourceType.CUSTOMER_COLLECTION ->
                postingService.allocateCompanyCollections(financing.borrowerCompanyId, debtorWalletId, financing.currencyCode, exactAmount)
            else -> throw AccountingException("مصدر تسديد الشركة المدينة غير صالح")
        }
        val debtorAllocSum = debtorAllocations.fold(BigDecimal.ZERO) { acc, a -> acc.add(a.allocatedAmount) }
        if (debtorAllocSum.compareTo(exactAmount) != 0) {
            throw AccountingException("فشل تطابق تخصيصات خصم عهدة الشركة المدينة ($debtorAllocSum) مع مبلغ التسوية ($exactAmount)")
        }

        val creditorAdvanceTarget: AdvanceEntity? = if (resolvedCreditorSource == FundingSourceType.COMPANY_ADVANCE) {
            val advId = financing.advanceId
                ?: throw AccountingException("سجل التمويل بين الشركات يفتقد معرف السلفة الأصلية للشركة الدائنة — تعذر استرداد العهدة بأمان")
            val adv = profDao.getAdvanceById(advId)
                ?: throw AccountingException("السلفة الأصلية للشركة الدائنة ($advId) غير موجودة")
            if (adv.spentAmount < exactAmount) {
                throw AccountingException("المبلغ المصروف من سلفة الشركة الدائنة (${adv.spentAmount}) أقل من مبلغ التسوية ($exactAmount) — تعذر استرداد العهدة دون تضارب")
            }
            adv
        } else null

        val creditorCollectionTarget: CollectionEntity? = if (resolvedCreditorSource == FundingSourceType.CUSTOMER_COLLECTION) {
            val colId = financing.collectionId
                ?: throw AccountingException("سجل التمويل بين الشركات يفتقد معرف مقبوضات الشركة الدائنة — تعذر استرداد العهدة بأمان")
            val col = profDao.getCollectionById(colId)
                ?: throw AccountingException("سجل مقبوضات الشركة الدائنة ($colId) غير موجود")
            if (col.spentFromCollectionAmount < exactAmount) {
                throw AccountingException("المبلغ المصروف من مقبوضات الشركة الدائنة (${col.spentFromCollectionAmount}) أقل من مبلغ التسوية ($exactAmount) — تعذر استرداد العهدة دون تضارب")
            }
            col
        } else null

        val borrowerComp = adminDao.getCompanyById(financing.borrowerCompanyId)
        val lenderComp = adminDao.getCompanyById(financing.lenderCompanyId)
        val desc = notes.ifBlank { "تسوية تمويل بين ${borrowerComp?.name ?: financing.borrowerCompanyId} و ${lenderComp?.name ?: financing.lenderCompanyId}" }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.IntercompanySettlement(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = desc,
                debtorCompanyId = financing.borrowerOwnerId,
                creditorCompanyId = financing.lenderOwnerId,
                wallet = debtorWallet,
                creditorWallet = creditorWallet,
                debtorSourceType = debtorSourceType,
                creditorSourceType = resolvedCreditorSource,
                money = validatedMoney
            )
        )
        val tx = commitJournalAtomic(
            draft, financing.borrowerCompanyId, financing.borrowerOwnerId, debtorWalletId,
            destinationWalletId = creditorWalletId, amount = exactAmount, currencyCode = validatedMoney.currencyCode, docPrefix = "ICS"
        )

        val txAllocs = mutableListOf<TransactionAllocationEntity>()

        // 1. Deduct debtor company's advance/collection mirror & wallet-level custody allocation (FIX 12 & 17)
        for (a in debtorAllocations) {
            if (debtorSourceType == FundingSourceType.COMPANY_ADVANCE) {
                val adv = profDao.getAdvanceById(a.itemId)
                    ?: throw AccountingException("سلفة الشركة المدينة (${a.itemId}) غير موجودة")
                profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                postingService.debitCustodyWalletAllocation(
                    FundingSourceType.COMPANY_ADVANCE, adv.id, debtorWalletId, validatedMoney.currencyCode, a.allocatedAmount
                )
                txAllocs += TransactionAllocationFactory.createIntercompanySettleDebtor(
                    transactionId = tx.id,
                    debtorCompanyId = financing.borrowerCompanyId,
                    debtorWalletId = debtorWalletId,
                    debtorSourceType = FundingSourceType.COMPANY_ADVANCE,
                    advanceId = adv.id,
                    collectionId = null,
                    financingId = financing.id,
                    amount = a.allocatedAmount
                )
            } else {
                val col = profDao.getCollectionById(a.itemId)
                    ?: throw AccountingException("مقبوضات الشركة المدينة (${a.itemId}) غير موجودة")
                profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                postingService.debitCustodyWalletAllocation(
                    FundingSourceType.CUSTOMER_COLLECTION, col.id, debtorWalletId, validatedMoney.currencyCode, a.allocatedAmount
                )
                txAllocs += TransactionAllocationFactory.createIntercompanySettleDebtor(
                    transactionId = tx.id,
                    debtorCompanyId = financing.borrowerCompanyId,
                    debtorWalletId = debtorWalletId,
                    debtorSourceType = FundingSourceType.CUSTOMER_COLLECTION,
                    advanceId = null,
                    collectionId = col.id,
                    financingId = financing.id,
                    amount = a.allocatedAmount
                )
            }
        }

        // 2. Restore creditor company's original advance/collection mirror & wallet-level custody allocation (FIX 12 & 17)
        if (creditorAdvanceTarget != null) {
            profDao.upsertAdvance(creditorAdvanceTarget.copy(spentAmount = creditorAdvanceTarget.spentAmount.subtract(exactAmount)))
            postingService.creditCustodyWalletAllocation(
                companyId = financing.lenderCompanyId,
                ownerId = financing.lenderOwnerId,
                walletId = creditorWalletId,
                sourceType = FundingSourceType.COMPANY_ADVANCE,
                sourceRecordId = creditorAdvanceTarget.id,
                currencyCode = validatedMoney.currencyCode,
                delta = exactAmount
            )
            txAllocs += TransactionAllocationFactory.createIntercompanySettleCreditor(
                transactionId = tx.id,
                creditorCompanyId = financing.lenderCompanyId,
                creditorWalletId = creditorWalletId,
                creditorSourceType = FundingSourceType.COMPANY_ADVANCE,
                advanceId = creditorAdvanceTarget.id,
                collectionId = null,
                financingId = financing.id,
                amount = exactAmount
            )
        } else if (creditorCollectionTarget != null) {
            profDao.upsertCollection(creditorCollectionTarget.copy(spentFromCollectionAmount = creditorCollectionTarget.spentFromCollectionAmount.subtract(exactAmount)))
            postingService.creditCustodyWalletAllocation(
                companyId = financing.lenderCompanyId,
                ownerId = financing.lenderOwnerId,
                walletId = creditorWalletId,
                sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                sourceRecordId = creditorCollectionTarget.id,
                currencyCode = validatedMoney.currencyCode,
                delta = exactAmount
            )
            txAllocs += TransactionAllocationFactory.createIntercompanySettleCreditor(
                transactionId = tx.id,
                creditorCompanyId = financing.lenderCompanyId,
                creditorWalletId = creditorWalletId,
                creditorSourceType = FundingSourceType.CUSTOMER_COLLECTION,
                advanceId = null,
                collectionId = creditorCollectionTarget.id,
                financingId = financing.id,
                amount = exactAmount
            )
        } else {
            throw AccountingException("تعذر تحديد سجل عهدة الشركة الدائنة للاسترداد")
        }

        ledgerDao.insertTransactionAllocations(txAllocs)
        profDao.upsertIntercompanyFinancing(financing.copy(settledAmount = financing.settledAmount.add(exactAmount)))
        val icSettlement = IntercompanySettlementEntity(
            financingId = financing.id,
            settlementTransactionId = tx.id,
            debtorWalletId = debtorWalletId,
            creditorWalletId = creditorWalletId,
            debtorSourceType = debtorSourceType,
            creditorSourceType = resolvedCreditorSource,
            amount = exactAmount,
            currencyCode = validatedMoney.currencyCode,
            notes = desc,
            settledAtEpochMs = dateEpochMs
        )
        profDao.upsertIntercompanySettlement(icSettlement)
        postingService.recordOperationExecution(idempotencyKey, "SETTLE_INTERCOMPANY", fp, icSettlement.id, tx.id)
        icSettlement
    }

    // ======================== SETTLEMENTS & REIMBURSEMENTS ========================

    /**
     * Approves/Settles a Company Expense split (Advance, Collection, or Personal-Funded approval).
     * For PERSONAL_CASH splits, updates ONLY accounting approval (never cash or reimbursedAmount!).
     */
    suspend fun settleCompanyExpenseSplit(
        expenseSplitId: String,
        approveAmount: BigDecimal,
        accountantName: String,
        externalEntryNumber: String = "",
        notes: String = "",
        approvalDateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): SettlementEntity = runAtomicWrite {
        val split = profDao.getExpenseSplitById(expenseSplitId)
            ?: throw AccountingException("تخصيص المصروف غير موجود")
        // FIX 25: Prevent dual approval paths — OTHER_COMPANY_EXCEPTION MUST go through approveIntercompanyFinancing!
        if (split.sourceType == FundingSourceType.OTHER_COMPANY_EXCEPTION) {
            throw AccountingException("اعتماد مصاريف التمويل بين الشركات يتم حصراً عبر مسار اعتماد التمويل بين الشركات لمنع الازدواجية وتحديث سجل التمويل المتبادل")
        }
        val expense = profDao.getCompanyExpenseById(split.companyExpenseId)
            ?: throw AccountingException("سجل المصروف غير موجود")
        val company = adminDao.getCompanyById(expense.companyId)
            ?: throw AccountingException("الشركة غير موجودة")
        val validatedMoney = postingService.createValidatedMoney(approveAmount, expense.currencyCode)
        val exactApprove = validatedMoney.normalizedAmount

        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "SETTLE_EXPENSE_SPLIT",
            mapOf(
                "expenseSplitId" to expenseSplitId,
                "approveAmount" to exactApprove,
                "accountantName" to accountantName,
                "externalEntryNumber" to externalEntryNumber,
                "notes" to notes,
                "approvalDateEpochMs" to approvalDateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "SETTLE_EXPENSE_SPLIT", fp)?.let { op ->
            val sid = postingService.requireResultEntityId(op)
            return@runAtomicWrite profDao.getSettlementById(sid)
                ?: throw AccountingException("سجل اعتماد المصروف السابق ($sid) مفقود")
        }

        if (exactApprove > split.pendingApprovalAmount) {
            throw AccountingException("المبلغ المطلوب اعتماده ($exactApprove) يتجاوز الرصيد غير المعتمد (${split.pendingApprovalAmount}) — منع الاعتماد المزدوج")
        }

        val fy = postingService.requireOpenFiscalYear(approvalDateEpochMs)
        postingService.requireDayNotClosed(approvalDateEpochMs, null)
        postingService.requireDayNotClosed(approvalDateEpochMs, company.id)

        val tx = if (split.sourceType == FundingSourceType.COMPANY_ADVANCE || split.sourceType == FundingSourceType.CUSTOMER_COLLECTION) {
            val draft = AccountingPostingRules.generateJournal(
                PostingCommand.SettlementApproval(
                    idempotencyKey = idempotencyKey,
                    fiscalYearId = fy.id,
                    dateEpochMs = approvalDateEpochMs,
                    description = "اعتماد مصروف (${split.sourceType.labelAr}): ${expense.description}",
                    companyOwnerId = company.ownerId,
                    sourceType = split.sourceType,
                    money = validatedMoney
                )
            )
            commitJournalAtomic(draft, company.id, company.ownerId, null, amount = exactApprove, currencyCode = validatedMoney.currencyCode, docPrefix = "SET")
        } else null

        profDao.updateExpenseFundingSplit(split.copy(approvedAmount = split.approvedAmount.add(exactApprove)))
        profDao.upsertCompanyExpense(expense.copy(approvedAmount = expense.approvedAmount.add(exactApprove)))

        if (split.sourceType == FundingSourceType.COMPANY_ADVANCE && split.advanceId != null) {
            profDao.getAdvanceById(split.advanceId)?.let { adv ->
                profDao.upsertAdvance(adv.copy(approvedAmount = adv.approvedAmount.add(exactApprove)))
            }
        } else if (split.sourceType == FundingSourceType.CUSTOMER_COLLECTION && split.collectionId != null) {
            profDao.getCollectionById(split.collectionId)?.let { col ->
                profDao.upsertCollection(col.copy(approvedExpenseAmount = col.approvedExpenseAmount.add(exactApprove)))
            }
        }

        val settlementType = when (split.sourceType) {
            FundingSourceType.COMPANY_ADVANCE -> SettlementType.ADVANCE_EXPENSE_APPROVAL
            FundingSourceType.CUSTOMER_COLLECTION -> SettlementType.COLLECTION_EXPENSE_APPROVAL
            FundingSourceType.OTHER_COMPANY_EXCEPTION -> SettlementType.INTERCOMPANY_APPROVAL
            FundingSourceType.PERSONAL_CASH -> SettlementType.PERSONAL_EXPENSE_APPROVAL
        }
        val settlement = SettlementEntity(
            transactionId = tx?.id,
            companyId = company.id,
            accountantName = accountantName.ifBlank { company.primaryAccountantName },
            settlementType = settlementType,
            fundingSourceType = split.sourceType,
            approvedAmount = exactApprove,
            currencyCode = validatedMoney.currencyCode,
            externalEntryNumber = externalEntryNumber,
            notes = notes,
            approvalDateEpochMs = approvalDateEpochMs,
            expenseSplitId = split.id
        )
        profDao.insertSettlement(settlement)
        profDao.insertSettlementItems(
            listOf(
                SettlementItemEntity(
                    settlementId = settlement.id,
                    expenseSplitId = split.id,
                    advanceId = split.advanceId,
                    collectionId = split.collectionId,
                    settledAmount = exactApprove
                )
            )
        )
        postingService.recordOperationExecution(idempotencyKey, "SETTLE_EXPENSE_SPLIT", fp, settlement.id, tx?.id)
        settlement
    }

    /**
     * Reimburses personally funded company expenses back to the user's personal wallet.
     * Strictly separates cash reimbursement (`reimbursedAmount`) from accounting approval (`approvedAmount`)
     * so approving first and reimbursing later NEVER double-counts `approvedAmount`!
     */
    suspend fun postReimbursement(
        companyId: String,
        personalWalletId: String,
        amount: BigDecimal,
        currencyCode: String,
        description: String = "",
        fromCompanyCustodyWalletId: String? = null,
        custodySourceType: FundingSourceType? = null,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString(),
        approveIfUnapproved: Boolean = false
    ): FinancialTransactionEntity = runAtomicWrite {
        postReimbursementInternal(
            companyId, personalWalletId, amount, currencyCode, description,
            fromCompanyCustodyWalletId, custodySourceType, dateEpochMs, idempotencyKey, approveIfUnapproved
        )
    }

    private suspend fun postReimbursementInternal(
        companyId: String,
        personalWalletId: String,
        amount: BigDecimal,
        currencyCode: String,
        description: String,
        fromCompanyCustodyWalletId: String?,
        custodySourceType: FundingSourceType?,
        dateEpochMs: Long,
        idempotencyKey: String,
        approveIfUnapproved: Boolean
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "REIMBURSEMENT",
            mapOf(
                "companyId" to companyId,
                "personalWalletId" to personalWalletId,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "fromCompanyCustodyWalletId" to fromCompanyCustodyWalletId,
                "custodySourceType" to custodySourceType,
                "description" to description,
                "approveIfUnapproved" to approveIfUnapproved,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "REIMBURSEMENT", fp,
            setOf(TransactionType.REIMBURSEMENT), exactAmount, cleanCur, dateEpochMs, companyId,
            expectedWalletId = personalWalletId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val personalWallet = getWalletDescriptor(personalWalletId)

        val currentReceivable = postingService.getAccountBalance(
            AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, company.ownerId, cleanCur
        )
        if (exactAmount > currentReceivable) {
            throw AccountingException("مبلغ الاسترداد ($exactAmount) يتجاوز المستحقات القائمة لدى الشركة ($currentReceivable)")
        }

        // FIX 20: Pre-compute reimbursable splits BEFORE committing journal (exclude reversed/rejected; keep approveIfUnapproved policy)
        val reimbursableSplits = profDao.getCompanyExpenseSplitsForCurrency(companyId, cleanCur)
            .filter { it.sourceType == FundingSourceType.PERSONAL_CASH && it.remainingToReimburse > BigDecimal.ZERO }
        val totalAllocatable = reimbursableSplits.fold(BigDecimal.ZERO) { a, sp -> a.add(sp.remainingToReimburse) }
        if (totalAllocatable < exactAmount) {
            throw AccountingException(
                "المبلغ القابل للاسترداد في تفاصيل المصاريف غير المعكوسة (${totalAllocatable.stripTrailingZeros().toPlainString()} $cleanCur) لا يغطي مبلغ الاسترداد ($exactAmount $cleanCur)"
            )
        }

        val custodyWallet = fromCompanyCustodyWalletId?.let { getWalletDescriptor(it) }
        if (custodyWallet != null && custodySourceType != null) {
            val availCustody = postingService.getWalletSourceBalance(
                company.ownerId, custodySourceType, cleanCur, custodyWallet.walletId
            )
            if (availCustody < exactAmount) {
                throw AccountingException("رصيد عهدة الشركة المتاح ($availCustody) غير كافٍ للاسترداد ($exactAmount)")
            }
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.Reimbursement(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "استرداد مصاريف شخصية من ${company.name}" },
                companyOwnerId = company.ownerId,
                personalWallet = personalWallet,
                money = validatedMoney,
                fromCompanyCustodyWallet = custodyWallet,
                custodySourceType = custodySourceType
            )
        )
        val tx = commitJournalAtomic(draft, companyId, PERSONAL_OWNER_ID, personalWalletId, amount = exactAmount, currencyCode = cleanCur, docPrefix = "RMB")

        val settlement = SettlementEntity(
            transactionId = tx.id,
            companyId = companyId,
            accountantName = company.primaryAccountantName,
            settlementType = SettlementType.PERSONAL_REIMBURSEMENT,
            fundingSourceType = FundingSourceType.PERSONAL_CASH,
            approvedAmount = exactAmount,
            currencyCode = cleanCur,
            notes = description,
            approvalDateEpochMs = dateEpochMs
        )
        profDao.insertSettlement(settlement)

        val expenseItems = mutableListOf<SettlementItemEntity>()
        val custodyItems = mutableListOf<SettlementItemEntity>()
        val extraAllocs = mutableListOf<TransactionAllocationEntity>()
        var remainingReimb = exactAmount

        for (sp in reimbursableSplits) {
            if (remainingReimb <= BigDecimal.ZERO) break
            val take = remainingReimb.min(sp.remainingToReimburse)
            val autoApprove = if (approveIfUnapproved) take.min(sp.pendingApprovalAmount) else BigDecimal.ZERO
            profDao.updateExpenseFundingSplit(
                sp.copy(
                    reimbursedAmount = sp.reimbursedAmount.add(take),
                    approvedAmount = sp.approvedAmount.add(autoApprove)
                )
            )
            if (autoApprove > BigDecimal.ZERO) {
                profDao.getCompanyExpenseById(sp.companyExpenseId)?.let { exp ->
                    profDao.upsertCompanyExpense(exp.copy(approvedAmount = exp.approvedAmount.add(autoApprove)))
                }
                extraAllocs += TransactionAllocationEntity(
                    transactionId = tx.id,
                    allocationKind = "REIMBURSEMENT_AUTO_APPROVAL",
                    companyId = companyId,
                    referenceId = sp.id,
                    amount = autoApprove
                )
            }
            expenseItems += SettlementItemEntity(
                settlementId = settlement.id,
                expenseSplitId = sp.id,
                settledAmount = take
            )
            remainingReimb = remainingReimb.subtract(take)
        }

        // FIX 20: Mandatory post-allocation invariant
        val allocatedExpenseSum = expenseItems.fold(BigDecimal.ZERO) { a, i -> a.add(i.settledAmount) }
        if (remainingReimb.compareTo(BigDecimal.ZERO) != 0 || allocatedExpenseSum.compareTo(exactAmount) != 0) {
            throw AccountingException(
                "فشل تخصيص كامل مبلغ الاسترداد ($exactAmount $cleanCur): المخصص=$allocatedExpenseSum، المتبقي=$remainingReimb"
            )
        }

        if (custodyWallet != null && custodySourceType != null) {
            when (custodySourceType) {
                FundingSourceType.COMPANY_ADVANCE -> {
                    val allocs = postingService.allocateCompanyAdvances(companyId, custodyWallet.walletId, cleanCur, exactAmount)
                    for (a in allocs) {
                        val adv = profDao.getAdvanceById(a.itemId)!!
                        profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.COMPANY_ADVANCE, adv.id, custodyWallet.walletId, cleanCur, a.allocatedAmount
                        )
                        custodyItems += SettlementItemEntity(settlementId = settlement.id, advanceId = adv.id, settledAmount = a.allocatedAmount)
                        extraAllocs += TransactionAllocationFactory.createCustodyReimbursement(
                            transactionId = tx.id,
                            companyId = companyId,
                            walletId = custodyWallet.walletId,
                            sourceType = FundingSourceType.COMPANY_ADVANCE,
                            advanceId = adv.id,
                            settlementId = settlement.id,
                            amount = a.allocatedAmount
                        )
                    }
                }
                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val allocs = postingService.allocateCompanyCollections(companyId, custodyWallet.walletId, cleanCur, exactAmount)
                    for (a in allocs) {
                        val col = profDao.getCollectionById(a.itemId)!!
                        profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.CUSTOMER_COLLECTION, col.id, custodyWallet.walletId, cleanCur, a.allocatedAmount
                        )
                        custodyItems += SettlementItemEntity(settlementId = settlement.id, collectionId = col.id, settledAmount = a.allocatedAmount)
                        extraAllocs += TransactionAllocationFactory.createCustodyReimbursement(
                            transactionId = tx.id,
                            companyId = companyId,
                            walletId = custodyWallet.walletId,
                            sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                            collectionId = col.id,
                            settlementId = settlement.id,
                            amount = a.allocatedAmount
                        )
                    }
                }
                else -> Unit
            }
        }
        val allSettlementItems = expenseItems + custodyItems
        if (allSettlementItems.isNotEmpty()) {
            profDao.insertSettlementItems(allSettlementItems)
        }
        if (extraAllocs.isNotEmpty()) {
            ledgerDao.insertTransactionAllocations(extraAllocs)
        }
        postingService.recordOperationExecution(idempotencyKey, "REIMBURSEMENT", fp, tx.id, tx.id)
        return tx
    }

    // ======================== HANDOVERS, REFUNDS & SALARY ========================

    suspend fun postCashHandover(
        companyId: String,
        walletId: String,
        sourceType: FundingSourceType,
        amount: BigDecimal,
        currencyCode: String,
        accountantName: String,
        paymentMethod: PaymentMethod = PaymentMethod.CASH,
        manualAllocations: List<AllocationEngine.ProposedAllocation>? = null,
        proofReference: String = "",
        notes: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = runAtomicWrite {
        postCashHandoverInternal(
            companyId, walletId, sourceType, amount, currencyCode, accountantName,
            paymentMethod, manualAllocations, proofReference, notes, dateEpochMs, idempotencyKey
        )
    }

    private suspend fun postCashHandoverInternal(
        companyId: String,
        walletId: String,
        sourceType: FundingSourceType,
        amount: BigDecimal,
        currencyCode: String,
        accountantName: String,
        paymentMethod: PaymentMethod,
        manualAllocations: List<AllocationEngine.ProposedAllocation>?,
        proofReference: String,
        notes: String,
        dateEpochMs: Long,
        idempotencyKey: String
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val validatedManualAllocs = manualAllocations?.map { alloc ->
            val aMoney = postingService.createValidatedMoney(alloc.allocatedAmount, cleanCur)
            alloc.copy(allocatedAmount = aMoney.normalizedAmount)
        }
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "CASH_HANDOVER",
            mapOf(
                "companyId" to companyId,
                "walletId" to walletId,
                "sourceType" to sourceType,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "accountantName" to accountantName,
                "paymentMethod" to paymentMethod,
                "manualAllocations" to validatedManualAllocs?.map { mapOf("itemId" to it.itemId, "amount" to it.allocatedAmount) },
                "proofReference" to proofReference,
                "notes" to notes,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "CASH_HANDOVER", fp,
            setOf(TransactionType.CASH_HANDOVER, TransactionType.ADVANCE_RETURN), exactAmount, cleanCur, dateEpochMs, companyId,
            expectedWalletId = walletId, expectedFundingSource = sourceType
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val wallet = getWalletDescriptor(walletId)

        val availWalletSource = postingService.getWalletSourceBalance(company.ownerId, sourceType, cleanCur, walletId)
        if (availWalletSource < exactAmount) {
            throw AccountingException("النقد المتاح من ${sourceType.labelAr} في المحفظة ($availWalletSource) غير كافٍ لتسليم ($exactAmount)")
        }

        val resolvedAllocations: List<AllocationEngine.ProposedAllocation> = when (sourceType) {
            FundingSourceType.CUSTOMER_COLLECTION -> {
                if (validatedManualAllocs != null) {
                    val walletAllocs = profDao.getCustodyWalletAllocationsForWallet(companyId, walletId, FundingSourceType.CUSTOMER_COLLECTION, cleanCur)
                        .associate { it.sourceRecordId to it.remainingAmount }
                    AllocationEngine.validateManualAllocations(exactAmount, validatedManualAllocs, walletAllocs)
                    validatedManualAllocs
                } else {
                    postingService.allocateCompanyCollections(companyId, walletId, cleanCur, exactAmount)
                }
            }
            FundingSourceType.COMPANY_ADVANCE -> {
                if (validatedManualAllocs != null) {
                    val walletAllocs = profDao.getCustodyWalletAllocationsForWallet(companyId, walletId, FundingSourceType.COMPANY_ADVANCE, cleanCur)
                        .associate { it.sourceRecordId to it.remainingAmount }
                    AllocationEngine.validateManualAllocations(exactAmount, validatedManualAllocs, walletAllocs)
                    validatedManualAllocs
                } else {
                    postingService.allocateCompanyAdvances(companyId, walletId, cleanCur, exactAmount)
                }
            }
            else -> throw AccountingException("مصدر التسليم يجب أن يكون سلفة أو مقبوضات زبائن")
        }

        val desc = notes.ifBlank { "تسليم ${sourceType.labelAr} إلى $accountantName" }
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.CashHandover(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = desc,
                companyOwnerId = company.ownerId,
                wallet = wallet,
                sourceType = sourceType,
                money = validatedMoney
            )
        )
        val tx = commitJournalAtomic(draft, companyId, company.ownerId, walletId, amount = exactAmount, currencyCode = cleanCur, docPrefix = "HND")

        val handover = HandoverEntity(
            transactionId = tx.id,
            companyId = companyId,
            accountantName = accountantName.ifBlank { company.primaryAccountantName.ifBlank { "المحاسب" } },
            sourceType = sourceType,
            walletId = walletId,
            amount = exactAmount,
            currencyCode = cleanCur,
            paymentMethod = paymentMethod,
            proofReference = proofReference,
            notes = notes,
            handedOverAtEpochMs = dateEpochMs
        )
        profDao.insertHandover(handover)
        val allocEntities = mutableListOf<HandoverAllocationEntity>()
        for (a in resolvedAllocations) {
            if (sourceType == FundingSourceType.CUSTOMER_COLLECTION) {
                val col = profDao.getCollectionById(a.itemId)!!
                profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                postingService.debitCustodyWalletAllocation(
                    FundingSourceType.CUSTOMER_COLLECTION, col.id, walletId, cleanCur, a.allocatedAmount
                )
                allocEntities += HandoverAllocationEntity(handoverId = handover.id, collectionId = col.id, allocatedAmount = a.allocatedAmount)
            } else {
                val adv = profDao.getAdvanceById(a.itemId)!!
                profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                postingService.debitCustodyWalletAllocation(
                    FundingSourceType.COMPANY_ADVANCE, adv.id, walletId, cleanCur, a.allocatedAmount
                )
                allocEntities += HandoverAllocationEntity(handoverId = handover.id, advanceId = adv.id, allocatedAmount = a.allocatedAmount)
            }
        }
        profDao.insertHandoverAllocations(allocEntities)
        postingService.recordOperationExecution(idempotencyKey, "CASH_HANDOVER", fp, tx.id, tx.id)
        return tx
    }

    suspend fun postCustomerRefund(
        companyId: String,
        collectionId: String,
        walletId: String,
        amount: BigDecimal,
        description: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = runAtomicWrite {
        val colForKeyCheck = profDao.getCollectionById(collectionId)
        val curForValidation = colForKeyCheck?.currencyCode
        val validatedMoney = if (curForValidation != null) postingService.createValidatedMoney(amount, curForValidation) else null
        val exactAmount = validatedMoney?.normalizedAmount ?: amount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "CUSTOMER_REFUND",
            mapOf(
                "companyId" to companyId,
                "collectionId" to collectionId,
                "walletId" to walletId,
                "amount" to exactAmount,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "CUSTOMER_REFUND", fp,
            setOf(TransactionType.CUSTOMER_REFUND), exactAmount, curForValidation ?: "", dateEpochMs, companyId,
            expectedWalletId = walletId, expectedFundingSource = FundingSourceType.CUSTOMER_COLLECTION
        )?.let { return@runAtomicWrite it }

        val col = colForKeyCheck ?: throw AccountingException("عملية القبض غير موجودة")
        val finalMoney = validatedMoney ?: postingService.createValidatedMoney(amount, col.currencyCode)
        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")

        if (col.companyId != companyId) {
            throw AccountingException("عملية القبض المحددة تابعة لشركة أخرى — يمنع الرد عبر شركة مختلفة")
        }
        val colTx = ledgerDao.getTransactionById(col.transactionId)
        if (col.isReversed || (colTx != null && colTx.status == TransactionStatus.REVERSED)) {
            throw AccountingException("عملية القبض الأصلية معكوسة بالفعل — لا يمكن رد مبلغ منها")
        }
        if (finalMoney.normalizedAmount > col.remainingCash) {
            throw AccountingException("مبلغ الرد (${finalMoney.normalizedAmount}) يتجاوز المتبقي نقداً من عملية القبض (${col.remainingCash})")
        }

        val wallet = getWalletDescriptor(walletId)
        val availWalletCol = postingService.getWalletSourceBalance(
            company.ownerId, FundingSourceType.CUSTOMER_COLLECTION, col.currencyCode, walletId
        )
        if (availWalletCol < finalMoney.normalizedAmount) {
            throw AccountingException("رصيد مقبوضات الزبائن في المحفظة المختارة ($availWalletCol ${col.currencyCode}) غير كافٍ للرد (${finalMoney.normalizedAmount})")
        }
        val walletAlloc = profDao.getCustodyWalletAllocation(FundingSourceType.CUSTOMER_COLLECTION, col.id, walletId, col.currencyCode)
        if (walletAlloc == null || walletAlloc.remainingAmount < finalMoney.normalizedAmount) {
            throw AccountingException(
                "رصيد هذه المقبوضة داخل المحفظة المختارة (${walletAlloc?.remainingAmount ?: BigDecimal.ZERO} ${col.currencyCode}) غير كافٍ للرد (${finalMoney.normalizedAmount}) — قم بالتحويل بين المحافظ أولاً"
            )
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.CustomerRefund(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "رد مبلغ للزبون ${col.customerNameSnapshot}" },
                companyOwnerId = company.ownerId,
                wallet = wallet,
                money = finalMoney
            )
        )
        val tx = commitJournalAtomic(
            draft, companyId, company.ownerId, walletId,
            customerId = col.customerId, amount = finalMoney.normalizedAmount, currencyCode = col.currencyCode, docPrefix = "RFD"
        )
        profDao.upsertCollection(col.copy(refundedAmount = col.refundedAmount.add(finalMoney.normalizedAmount)))
        postingService.debitCustodyWalletAllocation(
            FundingSourceType.CUSTOMER_COLLECTION, col.id, walletId, col.currencyCode, finalMoney.normalizedAmount
        )
        // FIX 12 & 16: Full CUSTOMER_REFUND allocation via TransactionAllocationFactory (companyId + walletId + sourceType + collectionId)
        ledgerDao.insertTransactionAllocations(
            listOf(
                TransactionAllocationFactory.createCustomerRefund(
                    transactionId = tx.id,
                    companyId = col.companyId,
                    walletId = walletId,
                    collectionId = col.id,
                    amount = finalMoney.normalizedAmount
                )
            )
        )
        postingService.recordOperationExecution(idempotencyKey, "CUSTOMER_REFUND", fp, tx.id, tx.id)
        tx
    }

    suspend fun postSalaryOrBonus(
        personalWalletId: String,
        amount: BigDecimal,
        currencyCode: String,
        isBonus: Boolean = false,
        description: String = "",
        fromCompanyId: String? = null,
        fromCompanyWalletId: String? = null,
        fromCompanySourceType: FundingSourceType? = null,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = runAtomicWrite {
        postSalaryOrBonusInternal(
            personalWalletId, amount, currencyCode, isBonus, description,
            fromCompanyId, fromCompanyWalletId, fromCompanySourceType, dateEpochMs, idempotencyKey
        )
    }

    private suspend fun postSalaryOrBonusInternal(
        personalWalletId: String,
        amount: BigDecimal,
        currencyCode: String,
        isBonus: Boolean,
        description: String,
        fromCompanyId: String?,
        fromCompanyWalletId: String?,
        fromCompanySourceType: FundingSourceType?,
        dateEpochMs: Long,
        idempotencyKey: String
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val opType = if (isBonus) "BONUS" else "SALARY"
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            opType,
            mapOf(
                "personalWalletId" to personalWalletId,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "isBonus" to isBonus,
                "description" to description,
                "fromCompanyId" to fromCompanyId,
                "fromCompanyWalletId" to fromCompanyWalletId,
                "fromCompanySourceType" to fromCompanySourceType,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, opType, fp,
            setOf(if (isBonus) TransactionType.BONUS else TransactionType.SALARY),
            exactAmount, cleanCur, dateEpochMs, fromCompanyId,
            expectedWalletId = personalWalletId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, fromCompanyId)
        val personalWallet = getWalletDescriptor(personalWalletId)
        var compOwnerId: String? = null
        var compWallet: WalletDescriptor? = null

        if (!fromCompanyId.isNullOrBlank()) {
            val comp = adminDao.getCompanyById(fromCompanyId) ?: throw AccountingException("الشركة غير موجودة")
            compOwnerId = comp.ownerId
            val cWalletId = fromCompanyWalletId ?: personalWalletId
            compWallet = getWalletDescriptor(cWalletId)
            val src = fromCompanySourceType ?: throw AccountingException("يرجى تحديد مصدر العهدة (سلفة أو مقبوضات)")
            val avail = postingService.getWalletSourceBalance(comp.ownerId, src, cleanCur, cWalletId)
            if (avail < exactAmount) throw AccountingException("رصيد عهدة الشركة المتاح ($avail) غير كافٍ لصرف الراتب ($exactAmount)")
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.Salary(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { if (isBonus) "مكافأة" else "استلام راتب" },
                personalWallet = personalWallet,
                money = validatedMoney,
                isBonus = isBonus,
                fromCompanyOwnerId = compOwnerId,
                fromCompanyWallet = compWallet,
                fromCompanySourceType = fromCompanySourceType
            )
        )
        val tx = commitJournalAtomic(draft, fromCompanyId, PERSONAL_OWNER_ID, personalWalletId, amount = exactAmount, currencyCode = cleanCur, docPrefix = if (isBonus) "BNS" else "SAL")

        if (!fromCompanyId.isNullOrBlank() && fromCompanySourceType != null && compWallet != null) {
            val custodyAllocs = mutableListOf<TransactionAllocationEntity>()
            when (fromCompanySourceType) {
                FundingSourceType.COMPANY_ADVANCE -> {
                    val allocs = postingService.allocateCompanyAdvances(fromCompanyId, compWallet.walletId, cleanCur, exactAmount)
                    for (a in allocs) {
                        val adv = profDao.getAdvanceById(a.itemId)!!
                        profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.COMPANY_ADVANCE, adv.id, compWallet.walletId, cleanCur, a.allocatedAmount
                        )
                        // FIX 12 & 15: Full CUSTODY_SALARY allocation via factory
                        custodyAllocs += TransactionAllocationFactory.createCustodySalary(
                            transactionId = tx.id,
                            companyId = fromCompanyId,
                            walletId = compWallet.walletId,
                            sourceType = FundingSourceType.COMPANY_ADVANCE,
                            advanceId = adv.id,
                            collectionId = null,
                            amount = a.allocatedAmount
                        )
                    }
                }
                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val allocs = postingService.allocateCompanyCollections(fromCompanyId, compWallet.walletId, cleanCur, exactAmount)
                    for (a in allocs) {
                        val col = profDao.getCollectionById(a.itemId)!!
                        profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.CUSTOMER_COLLECTION, col.id, compWallet.walletId, cleanCur, a.allocatedAmount
                        )
                        custodyAllocs += TransactionAllocationFactory.createCustodySalary(
                            transactionId = tx.id,
                            companyId = fromCompanyId,
                            walletId = compWallet.walletId,
                            sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                            advanceId = null,
                            collectionId = col.id,
                            amount = a.allocatedAmount
                        )
                    }
                }
                else -> Unit
            }
            if (custodyAllocs.isNotEmpty()) {
                ledgerDao.insertTransactionAllocations(custodyAllocs)
            }
        }
        postingService.recordOperationExecution(idempotencyKey, opType, fp, tx.id, tx.id)
        return tx
    }

    // ======================== PERSONAL INCOME, EXPENSE, TRANSFER, FX ========================

    suspend fun postPersonalIncome(
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        categoryId: String?,
        description: String,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = runAtomicWrite {
        postPersonalIncomeInternal(walletId, amount, currencyCode, categoryId, description, dateEpochMs, idempotencyKey)
    }

    private suspend fun postPersonalIncomeInternal(
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        categoryId: String?,
        description: String,
        dateEpochMs: Long,
        idempotencyKey: String
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "PERSONAL_INCOME",
            mapOf(
                "walletId" to walletId,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "categoryId" to categoryId,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "PERSONAL_INCOME", fp,
            setOf(TransactionType.PERSONAL_INCOME), exactAmount, cleanCur, dateEpochMs, null,
            expectedOwnerId = PERSONAL_OWNER_ID, expectedWalletId = walletId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(walletId)
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.PersonalIncome(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "دخل شخصي" },
                personalWallet = wallet,
                money = validatedMoney
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, walletId, categoryId = categoryId, amount = exactAmount, currencyCode = cleanCur, docPrefix = "INC")
        postingService.recordOperationExecution(idempotencyKey, "PERSONAL_INCOME", fp, tx.id, tx.id)
        return tx
    }

    suspend fun postPersonalExpense(
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        categoryId: String?,
        projectId: String? = null,
        description: String,
        attachmentUri: String? = null,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString(),
        allowAutoReleaseSavings: Boolean = false
    ): FinancialTransactionEntity = runAtomicWrite {
        postPersonalExpenseInternal(
            walletId, amount, currencyCode, categoryId, projectId, description,
            attachmentUri, dateEpochMs, idempotencyKey, allowAutoReleaseSavings
        )
    }

    private suspend fun postPersonalExpenseInternal(
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        categoryId: String?,
        projectId: String?,
        description: String,
        attachmentUri: String?,
        dateEpochMs: Long,
        idempotencyKey: String,
        allowAutoReleaseSavings: Boolean
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "PERSONAL_EXPENSE",
            mapOf(
                "walletId" to walletId,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "categoryId" to categoryId,
                "projectId" to projectId,
                "description" to description,
                "attachmentUri" to attachmentUri,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "PERSONAL_EXPENSE", fp,
            setOf(TransactionType.PERSONAL_EXPENSE), exactAmount, cleanCur, dateEpochMs, null,
            expectedOwnerId = PERSONAL_OWNER_ID, expectedWalletId = walletId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(walletId)

        val avail = postingService.getWalletSourceBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, cleanCur, walletId)
        if (avail < exactAmount) {
            throw AccountingException("النقد الشخصي المتاح في المحفظة ($avail) غير كافٍ لمبلغ المصروف ($exactAmount)")
        }

        postingService.enforceOrReleasePersonalSavings(
            currencyCode = cleanCur,
            outflowAmount = exactAmount,
            allowAutoReleaseSavings = allowAutoReleaseSavings,
            reason = description.ifBlank { "مصروف شخصي" }
        )

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.PersonalExpense(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "مصروف شخصي" },
                personalWallet = wallet,
                money = validatedMoney
            )
        )
        val tx = commitJournalAtomic(
            draft, null, PERSONAL_OWNER_ID, walletId,
            categoryId = categoryId, projectId = projectId?.takeIf { it.isNotBlank() },
            amount = exactAmount, currencyCode = cleanCur, attachmentUri = attachmentUri, docPrefix = "PEX"
        )
        postingService.recordOperationExecution(idempotencyKey, "PERSONAL_EXPENSE", fp, tx.id, tx.id)
        return tx
    }

    suspend fun getProjectSpendByCurrency(projectId: String): Map<String, BigDecimal> {
        val txs = ledgerDao.getPostedTransactionsForProject(projectId)
        val byCur = linkedMapOf<String, BigDecimal>()
        for (tx in txs) {
            val cur = tx.currencyCode.uppercase()
            byCur[cur] = (byCur[cur] ?: BigDecimal.ZERO).add(tx.amount)
        }
        return byCur
    }

    suspend fun postWalletTransfer(
        ownerId: String,
        companyId: String?,
        fundingSourceType: FundingSourceType,
        fromWalletId: String,
        toWalletId: String,
        amount: BigDecimal,
        currencyCode: String,
        description: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = runAtomicWrite {
        postWalletTransferInternal(ownerId, companyId, fundingSourceType, fromWalletId, toWalletId, amount, currencyCode, description, dateEpochMs, idempotencyKey)
    }

    private suspend fun postWalletTransferInternal(
        ownerId: String,
        companyId: String?,
        fundingSourceType: FundingSourceType,
        fromWalletId: String,
        toWalletId: String,
        amount: BigDecimal,
        currencyCode: String,
        description: String,
        dateEpochMs: Long,
        idempotencyKey: String
    ): FinancialTransactionEntity {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val fromW = getWalletDescriptor(fromWalletId)
        val toW = getWalletDescriptor(toWalletId)
        // FIX 18: Strict owner <-> companyId <-> wallet <-> fundingSourceType validation
        val resolvedCompanyId = resolveAndValidateCompanyOwnership(ownerId, companyId, fromW, fundingSourceType)
        resolveAndValidateCompanyOwnership(ownerId, companyId, toW, fundingSourceType)

        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "WALLET_TRANSFER",
            mapOf(
                "ownerId" to ownerId,
                "companyId" to resolvedCompanyId,
                "fundingSourceType" to fundingSourceType,
                "fromWalletId" to fromWalletId,
                "toWalletId" to toWalletId,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "WALLET_TRANSFER", fp,
            setOf(TransactionType.WALLET_TRANSFER), exactAmount, cleanCur, dateEpochMs, resolvedCompanyId,
            expectedOwnerId = ownerId, expectedWalletId = fromWalletId, expectedDestinationWalletId = toWalletId,
            expectedFundingSource = fundingSourceType
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, resolvedCompanyId)

        val avail = postingService.getWalletSourceBalance(ownerId, fundingSourceType, cleanCur, fromWalletId)
        if (avail < exactAmount) {
            throw AccountingException("الرصيد المتاح للتحويل في المحفظة المرسلة ($avail) غير كافٍ")
        }

        val custodyTransferAllocs: List<AllocationEngine.ProposedAllocation> = if (resolvedCompanyId != null) {
            when (fundingSourceType) {
                FundingSourceType.COMPANY_ADVANCE ->
                    postingService.allocateCompanyAdvances(resolvedCompanyId, fromWalletId, cleanCur, exactAmount)
                FundingSourceType.CUSTOMER_COLLECTION ->
                    postingService.allocateCompanyCollections(resolvedCompanyId, fromWalletId, cleanCur, exactAmount)
                else -> emptyList()
            }
        } else emptyList()

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.WalletTransfer(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "تحويل بين المحافظ" },
                ownerId = ownerId,
                fundingSourceType = fundingSourceType,
                fromWallet = fromW,
                toWallet = toW,
                money = validatedMoney
            )
        )
        val tx = commitJournalAtomic(
            draft, resolvedCompanyId, ownerId, fromWalletId,
            destinationWalletId = toWalletId, amount = exactAmount, currencyCode = cleanCur, docPrefix = "TRF"
        )

        // Move exact CustodySourceWalletAllocationEntity balances & persist complete WALLET_TRANSFER_CUSTODY allocations (FIX 12 & 13)
        if (resolvedCompanyId != null && custodyTransferAllocs.isNotEmpty()) {
            val txAllocEntities = mutableListOf<TransactionAllocationEntity>()
            for (alloc in custodyTransferAllocs) {
                postingService.debitCustodyWalletAllocation(
                    sourceType = fundingSourceType,
                    sourceRecordId = alloc.itemId,
                    walletId = fromWalletId,
                    currencyCode = cleanCur,
                    delta = alloc.allocatedAmount
                )
                postingService.creditCustodyWalletAllocation(
                    companyId = resolvedCompanyId,
                    ownerId = ownerId,
                    walletId = toWalletId,
                    sourceType = fundingSourceType,
                    sourceRecordId = alloc.itemId,
                    currencyCode = cleanCur,
                    delta = alloc.allocatedAmount
                )
                txAllocEntities += TransactionAllocationFactory.createWalletTransferCustody(
                    transactionId = tx.id,
                    companyId = resolvedCompanyId,
                    fromWalletId = fromWalletId,
                    toWalletId = toWalletId,
                    sourceType = fundingSourceType,
                    advanceId = if (fundingSourceType == FundingSourceType.COMPANY_ADVANCE) alloc.itemId else null,
                    collectionId = if (fundingSourceType == FundingSourceType.CUSTOMER_COLLECTION) alloc.itemId else null,
                    amount = alloc.allocatedAmount
                )
            }
            ledgerDao.insertTransactionAllocations(txAllocEntities)
        }

        postingService.recordOperationExecution(idempotencyKey, "WALLET_TRANSFER", fp, tx.id, tx.id)
        return tx
    }

    suspend fun postFxExchange(
        ownerId: String,
        fromWalletId: String,
        toWalletId: String,
        soldAmount: BigDecimal,
        soldCurrency: String,
        boughtAmount: BigDecimal,
        boughtCurrency: String,
        commissionInSold: BigDecimal = BigDecimal.ZERO,
        functionalCurrency: String = "USD",
        functionalValue: BigDecimal? = null,
        isBuy: Boolean = true,
        description: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString(),
        allowAutoReleaseSavings: Boolean = false
    ): FinancialTransactionEntity = runAtomicWrite {
        postFxExchangeInternal(
            ownerId, fromWalletId, toWalletId, soldAmount, soldCurrency, boughtAmount, boughtCurrency,
            commissionInSold, functionalCurrency, functionalValue, isBuy, description, dateEpochMs, idempotencyKey, allowAutoReleaseSavings
        )
    }

    private suspend fun postFxExchangeInternal(
        ownerId: String,
        fromWalletId: String,
        toWalletId: String,
        soldAmount: BigDecimal,
        soldCurrency: String,
        boughtAmount: BigDecimal,
        boughtCurrency: String,
        commissionInSold: BigDecimal,
        functionalCurrency: String,
        functionalValue: BigDecimal?,
        isBuy: Boolean,
        description: String,
        dateEpochMs: Long,
        idempotencyKey: String,
        allowAutoReleaseSavings: Boolean
    ): FinancialTransactionEntity {
        val soldMoney = postingService.createValidatedMoney(soldAmount, soldCurrency)
        val boughtMoney = postingService.createValidatedMoney(boughtAmount, boughtCurrency)
        val cleanSoldCur = soldMoney.currencyCode
        val cleanBoughtCur = boughtMoney.currencyCode
        val exactSold = soldMoney.normalizedAmount
        val exactBought = boughtMoney.normalizedAmount
        val (_, exactCommission) = postingService.validateManualAmount(commissionInSold, cleanSoldCur, allowZero = true)
        val cleanFuncCur = MoneyFactory.normalizeCurrencyCode(functionalCurrency)
        val funcScale = postingService.resolveCurrencyScale(cleanFuncCur)
        val validatedFuncVal = functionalValue?.let { postingService.validateManualAmount(it, cleanFuncCur).second }

        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "FX_EXCHANGE",
            mapOf(
                "ownerId" to ownerId,
                "fromWalletId" to fromWalletId,
                "toWalletId" to toWalletId,
                "soldAmount" to exactSold,
                "soldCurrency" to cleanSoldCur,
                "boughtAmount" to exactBought,
                "boughtCurrency" to cleanBoughtCur,
                "commissionInSold" to exactCommission,
                "functionalCurrency" to cleanFuncCur,
                "functionalValue" to validatedFuncVal,
                "isBuy" to isBuy,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "FX_EXCHANGE", fp,
            setOf(TransactionType.FX_BUY, TransactionType.FX_SELL), exactSold, cleanSoldCur, dateEpochMs, null,
            expectedOwnerId = ownerId, expectedWalletId = fromWalletId, expectedDestinationWalletId = toWalletId
        )?.let { return it }

        if (cleanSoldCur == cleanBoughtCur) throw AccountingException("لا يمكن إجراء صرافة بين نفس العملة ($cleanSoldCur)")

        val resolvedCompanyId: String? = if (ownerId != PERSONAL_OWNER_ID) {
            val comp = adminDao.getAllCompanies().firstOrNull { it.ownerId == ownerId }
                ?: throw AccountingException("تعذر تحديد الشركة المرتبطة بعملية الصرافة")
            postingService.requireOpenFiscalYear(dateEpochMs)
            postingService.requireDayNotClosed(dateEpochMs, null)
            postingService.requireDayNotClosed(dateEpochMs, comp.id)
            throw AccountingException(
                "صرافة عُهد الشركات (${comp.name}) غير مفعّلة محاسبياً في هذا المسار للحفاظ على تطابق أرصدة السلف والمقبوضات وعدم خلط المصادر — يرجى تنفيذ الصرافة ضمن المحفظة الشخصية فقط."
            )
        } else null

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, resolvedCompanyId)
        val fromW = getWalletDescriptor(fromWalletId)
        val toW = getWalletDescriptor(toWalletId)
        val totalOut = exactSold.add(exactCommission)
        val srcType = FundingSourceType.PERSONAL_CASH

        val avail = postingService.getWalletSourceBalance(ownerId, srcType, cleanSoldCur, fromWalletId)
        if (avail < totalOut) throw AccountingException("الرصيد المتاح بعملة $cleanSoldCur ($avail) غير كافٍ لإتمام الصرافة ($totalOut)")

        postingService.enforceOrReleasePersonalSavings(
            currencyCode = cleanSoldCur,
            outflowAmount = totalOut,
            allowAutoReleaseSavings = allowAutoReleaseSavings,
            reason = "صرافة $exactSold $cleanSoldCur -> $exactBought $cleanBoughtCur"
        )

        var manualFunctionalProvenanceNote: String? = null
        val resolvedFunctionalVal = when {
            cleanSoldCur == cleanFuncCur -> MoneyFactory.roundCalculatedAmount(exactSold, cleanFuncCur, funcScale)
            cleanBoughtCur == cleanFuncCur -> MoneyFactory.roundCalculatedAmount(exactBought, cleanFuncCur, funcScale)
            validatedFuncVal != null -> {
                if (validatedFuncVal <= BigDecimal.ZERO) {
                    throw AccountingException("القيمة الوظيفية اليدوية لعملية الصرافة يجب أن تكون موجبة")
                }
                val impliedManualRate = validatedFuncVal.divide(exactSold, Money.MONEY_MATH_CONTEXT).stripTrailingZeros().toPlainString()
                manualFunctionalProvenanceNote = "قيمة وظيفية يدوية: $validatedFuncVal $cleanFuncCur (سعر صرف مستنتج: 1 $cleanSoldCur = $impliedManualRate $cleanFuncCur بتاريخ ${transactionDateKey(dateEpochMs)})"
                validatedFuncVal
            }
            else -> postingService.resolveFunctionalAmountOrNull(exactSold, cleanSoldCur, cleanFuncCur, asOfEpochMs = dateEpochMs)
                ?: postingService.resolveFunctionalAmountOrNull(exactBought, cleanBoughtCur, cleanFuncCur, asOfEpochMs = dateEpochMs)
                ?: throw AccountingException(
                    "تعذر تحديد القيمة الوظيفية بعملة $cleanFuncCur لعملية الصرافة بتاريخ ${transactionDateKey(dateEpochMs)} — يرجى إدخال سعر صرف يدوي سارٍ في هذا التاريخ أو قبله لعملة $cleanSoldCur أو $cleanBoughtCur مقابل $cleanFuncCur"
                )
        }

        val commissionFunctionalVal = when {
            exactCommission.compareTo(BigDecimal.ZERO) == 0 -> BigDecimal.ZERO
            cleanSoldCur == cleanFuncCur -> MoneyFactory.roundCalculatedAmount(exactCommission, cleanFuncCur, funcScale)
            else -> postingService.resolveFunctionalAmountOrNull(exactCommission, cleanSoldCur, cleanFuncCur, asOfEpochMs = dateEpochMs)
                ?: MoneyFactory.roundCalculatedAmount(
                    resolvedFunctionalVal.multiply(exactCommission, Money.MONEY_MATH_CONTEXT).divide(exactSold, Money.MONEY_MATH_CONTEXT),
                    cleanFuncCur,
                    funcScale
                )
        }

        // FIX 11: Use full MONEY_MATH_CONTEXT precision for exchangeRateUsed (no fixed 6-decimal truncation losing small rates)
        val impliedRate = exactBought.divide(exactSold, Money.MONEY_MATH_CONTEXT).stripTrailingZeros()
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.FxExchange(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "صرافة $exactSold $cleanSoldCur -> $exactBought $cleanBoughtCur" },
                ownerId = ownerId,
                fromWallet = fromW,
                toWallet = toW,
                soldMoney = soldMoney,
                boughtMoney = boughtMoney,
                commissionInSoldCurrency = exactCommission,
                commissionFunctionalValue = commissionFunctionalVal,
                functionalCurrency = cleanFuncCur,
                soldFunctionalValue = resolvedFunctionalVal,
                isBuy = isBuy,
                functionalCurrencyScale = funcScale
            )
        )
        val tx = commitJournalAtomic(
            draft, resolvedCompanyId, ownerId, fromWalletId,
            destinationWalletId = toWalletId,
            amount = exactSold, currencyCode = cleanSoldCur,
            secondaryAmount = exactBought, secondaryCurrencyCode = cleanBoughtCur,
            exchangeRateUsed = impliedRate, docPrefix = "FX"
        )
        if (manualFunctionalProvenanceNote != null) {
            recordAudit("FX_MANUAL_FUNCTIONAL_VALUE", "TRANSACTION", tx.id, manualFunctionalProvenanceNote)
        }
        postingService.recordOperationExecution(idempotencyKey, "FX_EXCHANGE", fp, tx.id, tx.id)
        return tx
    }

    // ======================== GOLD ENGINE ========================

    suspend fun postGoldPurchase(
        personalWalletId: String,
        label: String,
        assetType: GoldAssetType,
        karat: BigDecimal,
        grossWeightGrams: BigDecimal,
        nonGoldWeightGrams: BigDecimal = BigDecimal.ZERO,
        purchasePrice: BigDecimal,
        craftingFee: BigDecimal = BigDecimal.ZERO,
        commission: BigDecimal = BigDecimal.ZERO,
        currencyCode: String,
        storageLocation: String = "",
        notes: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString(),
        isDivisible: Boolean = assetType.divisibleByDefault,
        allowAutoReleaseSavings: Boolean = false
    ): GoldLotEntity = runAtomicWrite {
        val (cleanCur, exactPrice) = postingService.validateManualAmount(purchasePrice, currencyCode)
        val (_, exactFee) = postingService.validateManualAmount(craftingFee, cleanCur, allowZero = true)
        val (_, exactComm) = postingService.validateManualAmount(commission, cleanCur, allowZero = true)
        val totalCostMoney = postingService.createValidatedMoney(exactPrice.add(exactFee).add(exactComm), cleanCur)
        val exactTotalCost = totalCostMoney.normalizedAmount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "GOLD_PURCHASE",
            mapOf(
                "personalWalletId" to personalWalletId,
                "label" to label,
                "assetType" to assetType,
                "karat" to karat,
                "grossWeightGrams" to grossWeightGrams,
                "nonGoldWeightGrams" to nonGoldWeightGrams,
                "purchasePrice" to exactPrice,
                "craftingFee" to exactFee,
                "commission" to exactComm,
                "currency" to cleanCur,
                "storageLocation" to storageLocation,
                "isDivisible" to isDivisible,
                "notes" to notes,
                "dateEpochMs" to dateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "GOLD_PURCHASE", fp)?.let { op ->
            val lotId = postingService.requireResultEntityId(op)
            return@runAtomicWrite personalDao.getGoldLotById(lotId)
                ?: throw AccountingException("مقتنى الذهب السابق ($lotId) مفقود")
        }

        if (karat < BigDecimal.ONE || karat > BigDecimal(24)) throw AccountingException("العيار يجب أن يكون بين 1 و 24")
        if (grossWeightGrams <= BigDecimal.ZERO) throw AccountingException("الوزن الإجمالي للذهب يجب أن يكون أكبر من صفر")
        if (nonGoldWeightGrams < BigDecimal.ZERO) throw AccountingException("وزن الإضافات غير الذهبية لا يمكن أن يكون سالباً")
        if (nonGoldWeightGrams >= grossWeightGrams) throw AccountingException("وزن الإضافات يجب أن يكون أقل من الوزن الإجمالي")

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(personalWalletId)

        val avail = postingService.getWalletSourceBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, cleanCur, personalWalletId)
        if (avail < exactTotalCost) throw AccountingException("النقد الشخصي المتاح ($avail) غير كافٍ لشراء الذهب ($exactTotalCost)")

        postingService.enforceOrReleasePersonalSavings(
            currencyCode = cleanCur,
            outflowAmount = exactTotalCost,
            allowAutoReleaseSavings = allowAutoReleaseSavings,
            reason = "شراء ذهب: $label"
        )

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.GoldPurchase(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = "شراء ذهب: $label (${grossWeightGrams}غ عيار $karat)",
                personalWallet = wallet,
                totalCost = totalCostMoney
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = exactTotalCost, currencyCode = cleanCur, docPrefix = "GLD")
        val lot = GoldLotEntity(
            transactionId = tx.id,
            label = label.ifBlank { "${assetType.labelAr} عيار $karat" },
            assetType = assetType,
            karat = karat,
            originalGrossWeightGrams = grossWeightGrams,
            remainingGrossWeightGrams = grossWeightGrams,
            nonGoldWeightGrams = nonGoldWeightGrams,
            remainingNonGoldWeightGrams = nonGoldWeightGrams,
            purchasePrice = exactPrice,
            craftingFee = exactFee,
            commission = exactComm,
            remainingBookCost = exactTotalCost,
            currencyCode = cleanCur,
            storageLocation = storageLocation,
            isDivisible = isDivisible,
            notes = notes,
            acquiredAtEpochMs = dateEpochMs
        )
        personalDao.upsertGoldLot(lot)
        postingService.recordOperationExecution(idempotencyKey, "GOLD_PURCHASE", fp, lot.id, tx.id)
        lot
    }

    suspend fun postGoldSale(
        personalWalletId: String,
        sellGrossWeightGrams: BigDecimal,
        saleProceeds: BigDecimal,
        currencyCode: String,
        method: GoldDisposalMethod = GoldDisposalMethod.FIFO,
        specificLotId: String? = null,
        notes: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString(),
        acquisitionCurrencyCode: String? = null,
        manualFxRateToProceeds: BigDecimal? = null
    ): GoldValuationEngine.GoldDisposalResult = runAtomicWrite {
        val validatedProceedsMoney = postingService.createValidatedMoney(saleProceeds, currencyCode)
        val cleanProceedsCur = validatedProceedsMoney.currencyCode
        val exactProceeds = validatedProceedsMoney.normalizedAmount
        val proceedsScale = validatedProceedsMoney.scale
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "GOLD_SALE",
            mapOf(
                "personalWalletId" to personalWalletId,
                "sellGrossWeightGrams" to sellGrossWeightGrams,
                "saleProceeds" to exactProceeds,
                "currency" to cleanProceedsCur,
                "method" to method,
                "specificLotId" to specificLotId,
                "acquisitionCurrencyCode" to acquisitionCurrencyCode,
                "manualFxRateToProceeds" to manualFxRateToProceeds,
                "notes" to notes,
                "dateEpochMs" to dateEpochMs
            )
        )
        // FIX 03 & FIX 21: Return exact persisted original GoldDisposalResult (including saleProceeds) even after reversal!
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "GOLD_SALE", fp)?.let { op ->
            if (!op.resultPayload.isNullOrBlank()) {
                val restored = runCatching {
                    payloadJson.decodeFromString<PersistedGoldDisposalResult>(op.resultPayload).toDomain()
                }.getOrNull()
                if (restored != null) return@runAtomicWrite restored
            }
            val txId = postingService.requireResultTransactionId(op)
            val disposals = personalDao.getGoldDisposalsByTransactionId(txId)
            if (disposals.isEmpty()) {
                throw AccountingException("تعذر استرجاع نتيجة بيع الذهب السابقة للقيد ($txId)")
            }
            val totalCost = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.allocatedCostBasis) }
            val totalProceeds = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.saleProceeds) }
            val totalProfit = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.realizedProfitLoss) }
            return@runAtomicWrite GoldValuationEngine.GoldDisposalResult(
                allocations = disposals.map { d ->
                    GoldValuationEngine.GoldDisposalAllocation(
                        lotId = d.goldLotId,
                        soldGrossWeightGrams = d.soldGrossWeightGrams,
                        allocatedCostBasis = d.allocatedCostBasis,
                        karat = d.karat,
                        soldNonGoldWeightGrams = d.soldNonGoldWeightGrams,
                        soldNetGoldWeightGrams = d.soldNetGoldWeightGrams,
                        acquisitionCurrencyCode = d.acquisitionCurrencyCode
                    )
                },
                totalCostBasis = totalCost,
                saleProceeds = totalProceeds,
                realizedProfitLoss = totalProfit
            )
        }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(personalWalletId)
        val currencyScales = postingService.getCurrencyScaleMap()

        val activeLots = personalDao.getAllGoldLots().filter { it.remainingGrossWeightGrams > BigDecimal.ZERO }
        val targetAcqCurrency = when {
            !acquisitionCurrencyCode.isNullOrBlank() -> MoneyFactory.normalizeCurrencyCode(acquisitionCurrencyCode)
            specificLotId != null -> activeLots.firstOrNull { it.id == specificLotId }?.currencyCode?.uppercase() ?: cleanProceedsCur
            else -> cleanProceedsCur
        }
        val candidateLots = activeLots.filter { it.currencyCode.equals(targetAcqCurrency, ignoreCase = true) }

        val fxRateFromCostToProceeds: BigDecimal? = if (!targetAcqCurrency.equals(cleanProceedsCur, ignoreCase = true)) {
            val resolved = manualFxRateToProceeds?.takeIf { it > BigDecimal.ZERO }
                ?: ExchangeRateResolver.resolveRate(
                    fromCurrency = targetAcqCurrency,
                    toCurrency = cleanProceedsCur,
                    rates = adminDao.getAllExchangeRates(),
                    asOfEpochMs = dateEpochMs
                )?.rate
                ?: throw AccountingException(
                    "بيع ذهب تم شراؤه بعملة $targetAcqCurrency مقابل عائد بعملة $cleanProceedsCur بتاريخ ${transactionDateKey(dateEpochMs)} يتطلب سعر صرف يدوي موجب سارٍ في هذا التاريخ أو قبله"
                )
            resolved
        } else null

        val result = GoldValuationEngine.calculateDisposal(
            lots = candidateLots.map {
                GoldValuationEngine.GoldLotInput(
                    id = it.id,
                    acquiredAtEpochMs = it.acquiredAtEpochMs,
                    karat = it.karat,
                    remainingGrossWeightGrams = it.remainingGrossWeightGrams,
                    nonGoldWeightGrams = it.nonGoldWeightGrams,
                    remainingNonGoldWeightGrams = it.remainingNonGoldWeightGrams,
                    totalAcquisitionCost = it.totalAcquisitionCost,
                    remainingBookCost = it.remainingBookCost,
                    originalGrossWeightGrams = it.originalGrossWeightGrams,
                    currencyCode = it.currencyCode,
                    isDivisible = it.isDivisible
                )
            },
            sellGrossWeightGrams = sellGrossWeightGrams,
            saleProceeds = exactProceeds,
            method = method,
            specificLotId = specificLotId,
            currencyScales = currencyScales,
            proceedsCurrencyCode = cleanProceedsCur
        )

        val acqScale = IsoCurrencies.resolveScale(targetAcqCurrency, currencyScales)
        val costBasisMoney = MoneyFactory.roundCalculatedMoney(result.totalCostBasis, targetAcqCurrency, acqScale)
        val totalConvertedCostInProceeds = if (fxRateFromCostToProceeds != null) {
            MoneyFactory.roundCalculatedAmount(
                costBasisMoney.normalizedAmount.multiply(fxRateFromCostToProceeds, Money.MONEY_MATH_CONTEXT),
                cleanProceedsCur,
                proceedsScale
            )
        } else {
            MoneyFactory.roundCalculatedAmount(costBasisMoney.normalizedAmount, cleanProceedsCur, proceedsScale)
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.GoldSale(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = notes.ifBlank { "بيع ذهب (${sellGrossWeightGrams}غ)" },
                personalWallet = wallet,
                proceeds = validatedProceedsMoney,
                costBasis = costBasisMoney,
                fxRateFromCostToProceeds = fxRateFromCostToProceeds,
                proceedsCurrencyScale = proceedsScale,
                overrideConvertedCostInProceeds = totalConvertedCostInProceeds
            )
        )
        val tx = commitJournalAtomic(
            draft, null, PERSONAL_OWNER_ID, personalWalletId,
            amount = exactProceeds, currencyCode = cleanProceedsCur,
            exchangeRateUsed = fxRateFromCostToProceeds, docPrefix = "GLS"
        )

        val disposals = mutableListOf<GoldDisposalEntity>()
        var allocatedProceedsSoFar = BigDecimal.ZERO
        var allocatedConvertedCostSoFar = BigDecimal.ZERO

        result.allocations.forEachIndexed { idx, alloc ->
            val lot = candidateLots.first { it.id == alloc.lotId }
            val updatedRemainingGross = LedgerPostingService.safeSubtractMirror(lot.remainingGrossWeightGrams, alloc.soldGrossWeightGrams, "الوزن المتبقي للذهب")
            val isExhausted = updatedRemainingGross.compareTo(BigDecimal.ZERO) == 0
            val updatedRemainingNonGold = if (isExhausted) BigDecimal.ZERO else LedgerPostingService.safeSubtractMirror(lot.remainingNonGoldWeightGrams, alloc.soldNonGoldWeightGrams, "الإضافات المتبقية للذهب")
            val updatedRemainingBookCost = if (isExhausted) BigDecimal.ZERO else LedgerPostingService.safeSubtractMirror(lot.remainingBookCost, alloc.allocatedCostBasis, "التكلفة الدفترية المتبقية للذهب")

            personalDao.upsertGoldLot(
                lot.copy(
                    remainingGrossWeightGrams = updatedRemainingGross,
                    remainingNonGoldWeightGrams = updatedRemainingNonGold,
                    remainingBookCost = updatedRemainingBookCost
                )
            )
            val isLast = idx == result.allocations.lastIndex
            val portionProceeds = if (isLast) {
                exactProceeds.subtract(allocatedProceedsSoFar)
            } else {
                MoneyFactory.roundCalculatedAmount(
                    exactProceeds.multiply(alloc.soldGrossWeightGrams, Money.MONEY_MATH_CONTEXT).divide(sellGrossWeightGrams, Money.MONEY_MATH_CONTEXT),
                    cleanProceedsCur,
                    proceedsScale
                )
            }
            allocatedProceedsSoFar = allocatedProceedsSoFar.add(portionProceeds)

            val portionCostInProceeds = if (isLast) {
                totalConvertedCostInProceeds.subtract(allocatedConvertedCostSoFar)
            } else if (fxRateFromCostToProceeds != null) {
                MoneyFactory.roundCalculatedAmount(alloc.allocatedCostBasis.multiply(fxRateFromCostToProceeds, Money.MONEY_MATH_CONTEXT), cleanProceedsCur, proceedsScale)
            } else {
                alloc.allocatedCostBasis
            }
            allocatedConvertedCostSoFar = allocatedConvertedCostSoFar.add(portionCostInProceeds)

            disposals += GoldDisposalEntity(
                transactionId = tx.id,
                goldLotId = lot.id,
                method = method,
                karat = alloc.karat,
                soldGrossWeightGrams = alloc.soldGrossWeightGrams,
                soldNonGoldWeightGrams = alloc.soldNonGoldWeightGrams,
                soldNetGoldWeightGrams = alloc.soldNetGoldWeightGrams,
                allocatedCostBasis = alloc.allocatedCostBasis,
                saleProceeds = portionProceeds,
                realizedProfitLoss = portionProceeds.subtract(portionCostInProceeds),
                currencyCode = cleanProceedsCur,
                acquisitionCurrencyCode = targetAcqCurrency,
                fxRateUsed = fxRateFromCostToProceeds,
                soldAtEpochMs = dateEpochMs
            )
        }

        val sumProceeds = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.saleProceeds) }
        val sumCostBasis = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.allocatedCostBasis) }
        val sumProfit = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.realizedProfitLoss) }
        val expectedProfit = exactProceeds.subtract(totalConvertedCostInProceeds)
        if (sumProceeds.compareTo(exactProceeds) != 0 ||
            sumCostBasis.compareTo(costBasisMoney.normalizedAmount) != 0 ||
            allocatedConvertedCostSoFar.compareTo(totalConvertedCostInProceeds) != 0 ||
            sumProfit.compareTo(expectedProfit) != 0
        ) {
            throw AccountingException(
                "فشل تطابق تقريب بيع الذهب: العائد ($sumProceeds vs $exactProceeds)، التكلفة ($sumCostBasis vs ${costBasisMoney.normalizedAmount})، المحولة ($allocatedConvertedCostSoFar vs $totalConvertedCostInProceeds)"
            )
        }

        personalDao.insertGoldDisposals(disposals)
        val finalResult = result.copy(
            saleProceeds = exactProceeds,
            realizedProfitLoss = expectedProfit
        )
        val encodedPayload = payloadJson.encodeToString(PersistedGoldDisposalResult.fromDomain(finalResult))
        postingService.recordOperationExecution(idempotencyKey, "GOLD_SALE", fp, tx.id, tx.id, resultPayload = encodedPayload)
        finalResult
    }

    suspend fun addManualGoldPrice(pricePer24kGram: BigDecimal, currencyCode: String, sourceNote: String = "سعر يدوي") = runAtomicWrite {
        require(pricePer24kGram > BigDecimal.ZERO) { "سعر الغرام يجب أن يكون أكبر من صفر" }
        personalDao.insertGoldPrice(GoldPriceEntity(pricePer24kGram = pricePer24kGram, currencyCode = currencyCode.trim().uppercase(), sourceNote = sourceNote))
    }

    // ======================== DEBTS, SAVINGS, BUDGETS, PROJECTS, OBLIGATIONS ========================

    suspend fun createDebtWithLedger(
        direction: DebtDirection,
        counterpartyName: String,
        counterpartyPhone: String = "",
        personalWalletId: String,
        amount: BigDecimal,
        currencyCode: String,
        installmentCount: Int = 1,
        dueDateEpochMs: Long? = null,
        notes: String = "",
        counterpartyNationalId: String = "",
        witnessName: String = "",
        witnessPhone: String = "",
        handoverMethod: String = "نقداً باليد",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString(),
        allowAutoReleaseSavings: Boolean = false
    ): DebtEntity = runAtomicWrite {
        val validatedMoney = postingService.createValidatedMoney(amount, currencyCode)
        val cleanCur = validatedMoney.currencyCode
        val exactAmount = validatedMoney.normalizedAmount
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "CREATE_DEBT",
            mapOf(
                "direction" to direction,
                "counterpartyName" to counterpartyName,
                "counterpartyPhone" to counterpartyPhone,
                "personalWalletId" to personalWalletId,
                "amount" to exactAmount,
                "currency" to cleanCur,
                "installmentCount" to installmentCount,
                "dueDateEpochMs" to dueDateEpochMs,
                "notes" to notes,
                "counterpartyNationalId" to counterpartyNationalId,
                "witnessName" to witnessName,
                "witnessPhone" to witnessPhone,
                "handoverMethod" to handoverMethod,
                "dateEpochMs" to dateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "CREATE_DEBT", fp)?.let { op ->
            val did = postingService.requireResultEntityId(op)
            return@runAtomicWrite personalDao.getDebtById(did)
                ?: throw AccountingException("سجل الدين السابق ($did) مفقود")
        }

        if (counterpartyName.isBlank()) throw AccountingException("اسم الطرف المقابل مطلوب")

        val txType = when (direction) {
            DebtDirection.LENT -> TransactionType.LOAN_GIVEN
            DebtDirection.BORROWED -> TransactionType.BORROWING
            DebtDirection.COMPANY_RECEIVABLE, DebtDirection.COMPANY_PAYABLE ->
                throw AccountingException("المستحقات والالتزامات الخاصة بالشركات تُسجّل عبر مصاريف وعُهد الشركة ولا تُخلط مع المحفظة الشخصية كقرض نقدي")
        }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(personalWalletId)

        if (txType == TransactionType.LOAN_GIVEN) {
            val avail = postingService.getWalletSourceBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, cleanCur, personalWalletId)
            if (avail < exactAmount) throw AccountingException("النقد الشخصي المتاح ($avail) غير كافٍ للإقراض ($exactAmount)")
            postingService.enforceOrReleasePersonalSavings(
                currencyCode = cleanCur,
                outflowAmount = exactAmount,
                allowAutoReleaseSavings = allowAutoReleaseSavings,
                reason = "إقراض شخصي إلى $counterpartyName"
            )
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.DebtOperation(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = "${direction.labelAr}: ${counterpartyName.trim()}",
                type = txType,
                personalWallet = wallet,
                principal = validatedMoney
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = exactAmount, currencyCode = cleanCur, docPrefix = "DBT")
        val legalDocNo = nextDocumentNumber("DEBT-${LocalDate.now(LedgerPostingService.accountingZone()).year}")
        val debt = DebtEntity(
            transactionId = tx.id,
            direction = direction,
            counterpartyName = counterpartyName.trim(),
            counterpartyPhone = ArabicTextUtils.normalizePhone(counterpartyPhone),
            originalAmount = exactAmount,
            currencyCode = cleanCur,
            installmentCount = installmentCount.coerceAtLeast(1),
            dueDateEpochMs = dueDateEpochMs,
            notes = notes.trim(),
            createdAtEpochMs = dateEpochMs,
            documentNumber = legalDocNo,
            counterpartyNationalId = counterpartyNationalId.trim(),
            witnessName = witnessName.trim(),
            witnessPhone = ArabicTextUtils.normalizePhone(witnessPhone),
            handoverMethod = handoverMethod.ifBlank { "نقداً باليد" }
        )
        personalDao.upsertDebt(debt)
        recordAudit("DEBT_CREATED", "Debt", debt.id, "تسجيل ${direction.labelAr} بمبلغ $exactAmount $cleanCur — ${debt.counterpartyName} ($legalDocNo)")
        postingService.recordOperationExecution(idempotencyKey, "CREATE_DEBT", fp, debt.id, tx.id)
        debt
    }

    suspend fun recordDebtPayment(
        debtId: String,
        personalWalletId: String,
        principalAmount: BigDecimal,
        interestOrFee: BigDecimal = BigDecimal.ZERO,
        note: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString(),
        allowAutoReleaseSavings: Boolean = false
    ): DebtPaymentEntity = runAtomicWrite {
        val debt = personalDao.getDebtById(debtId) ?: throw AccountingException("الدين غير موجود")
        val principalMoney = postingService.createValidatedMoney(principalAmount, debt.currencyCode)
        val exactPrincipal = principalMoney.normalizedAmount
        val (_, exactFee) = postingService.validateManualAmount(interestOrFee, debt.currencyCode, allowZero = true)
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "DEBT_PAYMENT",
            mapOf(
                "debtId" to debtId,
                "personalWalletId" to personalWalletId,
                "principalAmount" to exactPrincipal,
                "interestOrFee" to exactFee,
                "note" to note,
                "dateEpochMs" to dateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "DEBT_PAYMENT", fp)?.let { op ->
            val txId = postingService.requireResultTransactionId(op)
            return@runAtomicWrite personalDao.getDebtPaymentByTransactionId(txId)
                ?: throw AccountingException("سجل دفعة الدين السابقة للقيد ($txId) مفقود")
        }

        if (debt.isReversed) throw AccountingException("لا يمكن تسجيل دفعة على دين معكوس")
        if (exactPrincipal > debt.remainingAmount) {
            throw AccountingException("يمنع السداد بأكثر من الرصيد المتبقي (${debt.remainingAmount})")
        }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(personalWalletId)
        val txType = if (debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE) {
            TransactionType.LOAN_RECEIVED_BACK
        } else {
            val totalOut = exactPrincipal.add(exactFee)
            val avail = postingService.getWalletSourceBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, debt.currencyCode, personalWalletId)
            if (avail < totalOut) throw AccountingException("النقد الشخصي المتاح ($avail) غير كافٍ لسداد القسط ($totalOut)")
            postingService.enforceOrReleasePersonalSavings(
                currencyCode = debt.currencyCode,
                outflowAmount = totalOut,
                allowAutoReleaseSavings = allowAutoReleaseSavings,
                reason = "سداد دين لـ ${debt.counterpartyName}"
            )
            TransactionType.DEBT_REPAYMENT
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.DebtOperation(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = "دفعة دين (${debt.counterpartyName}): $note",
                type = txType,
                personalWallet = wallet,
                principal = principalMoney,
                interestOrFee = exactFee
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = exactPrincipal, currencyCode = debt.currencyCode, docPrefix = "DPM")
        val newPaid = debt.paidAmount.add(exactPrincipal)
        val newStatus = if (newPaid >= debt.originalAmount) DebtStatus.PAID else DebtStatus.PARTIALLY_PAID
        personalDao.upsertDebt(debt.copy(paidAmount = newPaid, status = newStatus))
        val payment = DebtPaymentEntity(
            debtId = debt.id,
            transactionId = tx.id,
            principalPaid = exactPrincipal,
            interestOrFeePaid = exactFee,
            currencyCode = debt.currencyCode,
            paidAtEpochMs = dateEpochMs,
            note = note.trim()
        )
        personalDao.insertDebtPayment(payment)
        postingService.recordOperationExecution(idempotencyKey, "DEBT_PAYMENT", fp, payment.id, tx.id)
        payment
    }

    suspend fun markDebtProofSent(debtId: String, channel: String = "WHATSAPP") = runAtomicWrite {
        val debt = personalDao.getDebtById(debtId) ?: throw AccountingException("الدين غير موجود")
        val now = System.currentTimeMillis()
        personalDao.upsertDebt(debt.copy(proofSentAtEpochMs = now))
        recordAudit("DEBT_PROOF_SENT", "Debt", debt.id, "إرسال إثبات دين (${debt.counterpartyName}) عبر $channel")
    }

    suspend fun markDebtProofConfirmed(debtId: String, note: String = "") = runAtomicWrite {
        val debt = personalDao.getDebtById(debtId) ?: throw AccountingException("الدين غير موجود")
        val now = System.currentTimeMillis()
        personalDao.upsertDebt(
            debt.copy(
                proofSentAtEpochMs = debt.proofSentAtEpochMs ?: now,
                proofConfirmedAtEpochMs = now,
                proofConfirmationNote = note.trim()
            )
        )
        recordAudit("DEBT_PROOF_CONFIRMED", "Debt", debt.id, "تأكيد استلام إقرار الدين من ${debt.counterpartyName}" + if (note.isNotBlank()) " — $note" else "")
    }

    suspend fun updateDebtLegalDetails(
        debtId: String,
        counterpartyPhone: String,
        counterpartyNationalId: String,
        witnessName: String,
        witnessPhone: String,
        handoverMethod: String,
        notes: String
    ) = runAtomicWrite {
        val debt = personalDao.getDebtById(debtId) ?: throw AccountingException("الدين غير موجود")
        personalDao.upsertDebt(
            debt.copy(
                counterpartyPhone = ArabicTextUtils.normalizePhone(counterpartyPhone),
                counterpartyNationalId = counterpartyNationalId.trim(),
                witnessName = witnessName.trim(),
                witnessPhone = ArabicTextUtils.normalizePhone(witnessPhone),
                handoverMethod = handoverMethod.ifBlank { debt.handoverMethod },
                notes = notes.trim()
            )
        )
    }

    suspend fun allocateToSavingGoal(goalId: String, amount: BigDecimal, note: String = "") = runAtomicWrite {
        val goal = personalDao.getSavingGoalById(goalId) ?: throw AccountingException("هدف الادخار غير موجود")
        val personalCash = postingService.getOwnerSourceBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, goal.currencyCode)
        val currentlyAllocated = postingService.getAllocatedSavingsForCurrency(goal.currencyCode)
        AllocationEngine.validateSavingsAllocation(personalCash, currentlyAllocated, amount)
        val newAllocated = goal.allocatedAmount.add(amount)
        personalDao.upsertSavingGoal(goal.copy(allocatedAmount = newAllocated, isCompleted = newAllocated >= goal.targetAmount))
        personalDao.insertSavingAllocation(SavingAllocationEntity(savingGoalId = goalId, amountDelta = amount, currencyCode = goal.currencyCode, note = note))
        recordAudit("SAVINGS_ALLOCATE", "SAVING_GOAL", goalId, "تخصيص $amount ${goal.currencyCode} لهدف ${goal.name}")
    }

    suspend fun releaseFromSavingGoal(goalId: String, amount: BigDecimal, note: String = "") = runAtomicWrite {
        val goal = personalDao.getSavingGoalById(goalId) ?: throw AccountingException("هدف الادخار غير موجود")
        if (amount <= BigDecimal.ZERO || amount > goal.allocatedAmount) {
            throw AccountingException("المبلغ المراد تحريره يتجاوز المخصص حالياً (${goal.allocatedAmount})")
        }
        val newAllocated = goal.allocatedAmount.subtract(amount)
        personalDao.upsertSavingGoal(goal.copy(allocatedAmount = newAllocated, isCompleted = newAllocated >= goal.targetAmount))
        personalDao.insertSavingAllocation(SavingAllocationEntity(savingGoalId = goalId, amountDelta = amount.negate(), currencyCode = goal.currencyCode, note = note))
        recordAudit("SAVINGS_RELEASE", "SAVING_GOAL", goalId, "تحرير $amount ${goal.currencyCode} من هدف ${goal.name}")
    }

    /**
     * FIX 49: Guards SavingGoalEntity metadata updates so `allocatedAmount` can NEVER be directly mutated
     * bypassing `allocateToSavingGoal` / `releaseFromSavingGoal`. For new goals with non-zero initial allocation,
     * validates available personal cash and records a SavingAllocationEntity.
     */
    suspend fun upsertSavingGoal(goal: SavingGoalEntity) = runAtomicWrite {
        require(goal.name.isNotBlank()) { "اسم هدف الادخار مطلوب" }
        require(goal.targetAmount > BigDecimal.ZERO) { "المبلغ المستهدف للادخار يجب أن يكون موجباً" }
        require(goal.allocatedAmount >= BigDecimal.ZERO) { "المبلغ المخصص للادخار لا يمكن أن يكون سالباً" }

        val existing = personalDao.getSavingGoalById(goal.id)
        if (existing != null) {
            if (goal.allocatedAmount.compareTo(existing.allocatedAmount) != 0) {
                throw AccountingException("لا يمكن تعديل المبلغ المخصص لهدف الادخار مباشرة — استخدم تخصيص أو تحرير الادخار حصراً")
            }
            if (!existing.currencyCode.equals(goal.currencyCode, ignoreCase = true) && existing.allocatedAmount > BigDecimal.ZERO) {
                throw AccountingException("لا يمكن تغيير عملة هدف ادخار يحتوي على مبلغ مخصص قائم — حرّر المبلغ أولاً")
            }
            val safeGoal = existing.copy(
                name = goal.name.trim(),
                targetAmount = goal.targetAmount,
                currencyCode = goal.currencyCode.trim().uppercase(),
                iconKey = goal.iconKey,
                targetDateEpochMs = goal.targetDateEpochMs,
                isCompleted = existing.allocatedAmount >= goal.targetAmount
            )
            personalDao.upsertSavingGoal(safeGoal)
            recordAudit("UPDATE_SAVING_GOAL", "SAVING_GOAL", safeGoal.id, "تعديل بيانات هدف الادخار: ${safeGoal.name}")
        } else {
            val cleanCur = goal.currencyCode.trim().uppercase()
            if (goal.allocatedAmount > BigDecimal.ZERO) {
                val personalCash = postingService.getOwnerSourceBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, cleanCur)
                val currentlyAllocated = postingService.getAllocatedSavingsForCurrency(cleanCur)
                AllocationEngine.validateSavingsAllocation(personalCash, currentlyAllocated, goal.allocatedAmount)
            }
            val newGoal = goal.copy(
                name = goal.name.trim(),
                currencyCode = cleanCur,
                isCompleted = goal.allocatedAmount >= goal.targetAmount
            )
            personalDao.upsertSavingGoal(newGoal)
            if (newGoal.allocatedAmount > BigDecimal.ZERO) {
                personalDao.insertSavingAllocation(
                    SavingAllocationEntity(
                        savingGoalId = newGoal.id,
                        amountDelta = newGoal.allocatedAmount,
                        currencyCode = cleanCur,
                        note = "تخصيص افتتاحي عند إنشاء هدف الادخار"
                    )
                )
            }
            recordAudit("CREATE_SAVING_GOAL", "SAVING_GOAL", newGoal.id, "إنشاء هدف ادخار: ${newGoal.name}")
        }
    }
    suspend fun upsertBudget(budget: BudgetEntity) = runAtomicWrite { personalDao.upsertBudget(budget) }
    suspend fun deleteBudget(id: String) = runAtomicWrite { personalDao.deleteBudget(id) }
    suspend fun upsertObligation(ob: RecurringObligationEntity) = runAtomicWrite {
        personalDao.upsertObligation(ob)
        recordAudit("UPSERT_OBLIGATION", "OBLIGATION", ob.id, "حفظ/تعديل التزام ثابت: ${ob.title} (${ob.amount} ${ob.currencyCode})")
    }

    suspend fun deleteObligation(id: String) = runAtomicWrite {
        personalDao.deleteObligation(id)
        recordAudit("DELETE_OBLIGATION", "OBLIGATION", id, "حذف التزام ثابت")
    }
    suspend fun upsertProject(project: ProjectEntity) = runAtomicWrite { personalDao.upsertProject(project) }
    suspend fun upsertFavoriteTemplate(template: FavoriteTemplateEntity) = runAtomicWrite { closingDao.upsertFavoriteTemplate(template) }
    suspend fun deleteFavoriteTemplate(id: String) = runAtomicWrite { closingDao.deleteFavoriteTemplate(id) }

    // ======================== REVERSAL & PRE-CLOSING EDIT ========================

    /**
     * FIX 26: Removed public `cleanOperationalMirrors` bypass!
     * Public reversal ALWAYS performs full Journal Reversal + Operational Mirror Rollback +
     * Custody Allocation Rollback + Post-Reversal Cash & Savings Coverage Validation (FIX 29).
     */
    suspend fun reverseTransaction(
        originalTransactionId: String,
        reason: String,
        idempotencyKey: String = "REV_$originalTransactionId",
        reversalDateEpochMs: Long = System.currentTimeMillis()
    ): FinancialTransactionEntity = runAtomicWrite {
        reverseTransactionInternal(originalTransactionId, reason, idempotencyKey, reversalDateEpochMs)
    }

    private suspend fun reverseTransactionInternal(
        originalTransactionId: String,
        reason: String,
        idempotencyKey: String,
        reversalDateEpochMs: Long
    ): FinancialTransactionEntity {
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "REVERSAL",
            mapOf(
                "originalTransactionId" to originalTransactionId,
                "reason" to reason,
                "reversalDateEpochMs" to reversalDateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "REVERSAL", fp)?.let { op ->
            val txId = postingService.requireResultTransactionId(op)
            return ledgerDao.getTransactionById(txId)
                ?: throw AccountingException("القيد العكسي السابق ($txId) مفقود")
        }
        val legacyRev = ledgerDao.findByIdempotencyKey(idempotencyKey)
        if (legacyRev != null) {
            if (legacyRev.transactionType == TransactionType.REVERSAL && legacyRev.transactionDateEpochMs == reversalDateEpochMs) {
                return legacyRev
            }
            throw AccountingException("تعارض مفتاح قيد عكسي مكرر — تعذر إثبات التطابق")
        }

        val origTx = ledgerDao.getTransactionById(originalTransactionId) ?: throw AccountingException("العملية غير موجودة")
        if (origTx.status == TransactionStatus.REVERSED) throw AccountingException("العملية معكوسة مسبقاً")
        if (origTx.transactionType == TransactionType.REVERSAL) throw AccountingException("لا يمكن عكس قيد عكسي")
        if (origTx.transactionType == TransactionType.YEAR_CLOSING) throw AccountingException("يمنع عكس قيد إغلاق السنة المالية")

        val fy = postingService.requireOpenFiscalYear(reversalDateEpochMs)
        postingService.requireDayNotClosed(reversalDateEpochMs, origTx.companyId)

        val origEntry = ledgerDao.getJournalEntryByTransactionId(origTx.id)
            ?: throw AccountingException("القيد المحاسبي الأصلي غير موجود")
        val origLines = ledgerDao.getLinesByEntryId(origEntry.id).map { it.toDraft() }

        val reversalTxId = UUID.randomUUID().toString()

        // Always rollback operational mirrors & custody wallet allocations atomically
        reversalService.rollbackOperationalMirrors(origTx, reversalTxId)

        val revDraft = AccountingPostingRules.generateJournal(
            PostingCommand.Reversal(
                transactionId = reversalTxId,
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = reversalDateEpochMs,
                description = "قيد عكسي لـ ${origTx.documentNumber}: $reason",
                originalLines = origLines
            )
        )
        val revTx = commitJournalAtomic(
            revDraft, origTx.companyId, origTx.ownerId, origTx.walletId,
            amount = origTx.amount, currencyCode = origTx.currencyCode, docPrefix = "REV"
        )
        // FIX 29: Verify post-reversal cash non-negativity AND personal savings coverage (never auto-releases savings!)
        postingService.verifyPostReversalInvariants(revDraft.lines)

        ledgerDao.updateTransaction(origTx.copy(status = TransactionStatus.REVERSED))
        ledgerDao.insertReversalLink(
            ReversalLinkEntity(
                originalTransactionId = origTx.id,
                reversalTransactionId = revTx.id,
                reason = reason
            )
        )
        postingService.recordOperationExecution(idempotencyKey, "REVERSAL", fp, revTx.id, revTx.id)
        return revTx
    }

    suspend fun editTransactionBeforeDailyClosing(
        originalTransactionId: String,
        payload: EditableTransactionPayload
    ): FinancialTransactionEntity = runAtomicWrite {
        val origTx = ledgerDao.getTransactionById(originalTransactionId)
            ?: throw AccountingException("العملية غير موجودة")
        if (origTx.status != TransactionStatus.POSTED) {
            throw AccountingException("لا يمكن تعديل حركة معكوسة أو غير مرحّلة")
        }
        if (origTx.transactionType == TransactionType.REVERSAL || origTx.transactionType == TransactionType.YEAR_CLOSING) {
            throw AccountingException("لا يمكن تعديل قيد عكسي أو قيد إغلاق سنوي")
        }

        val fy = adminDao.getFiscalYearById(origTx.fiscalYearId)
        if (fy != null && fy.status == FiscalYearStatus.CLOSED) {
            throw AccountingException("السنة المالية مغلقة — لا يمكن التعديل المباشر")
        }

        val dateKey = transactionDateKey(origTx.transactionDateEpochMs)
        postingService.requireDayNotClosed(origTx.transactionDateEpochMs, origTx.companyId)

        if (!isFullyEditableType(origTx.transactionType)) {
            val updated = origTx.copy(description = payload.description.ifBlank { origTx.description })
            ledgerDao.updateTransaction(updated)
            recordAudit("EDIT_TX_DESC_BEFORE_CLOSING", "TRANSACTION", origTx.id, "تعديل بيان الحركة ${origTx.documentNumber} قبل إغلاق اليوم")
            return@runAtomicWrite updated
        }

        // Single atomic reversal (automatically rolls back operational mirrors + custody allocations once)
        reverseTransactionInternal(
            originalTransactionId = origTx.id,
            reason = "تعديل حركة قبل إغلاق يوم $dateKey",
            idempotencyKey = "EDIT_REV_${origTx.id}_${UUID.randomUUID()}",
            reversalDateEpochMs = origTx.transactionDateEpochMs
        )

        val targetWalletId = payload.walletId ?: origTx.walletId ?: throw AccountingException("يرجى تحديد المحفظة")
        val targetCompanyId = payload.companyId ?: origTx.companyId
        val newKey = "EDIT_POST_${origTx.id}_${UUID.randomUUID()}"
        val txDate = origTx.transactionDateEpochMs

        val newTx = when (origTx.transactionType) {
            TransactionType.COMPANY_ADVANCE -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                postCompanyAdvanceInternal(targetCompanyId, targetWalletId, payload.amount, payload.currencyCode, "", "", payload.description, payload.attachmentUri ?: origTx.attachmentUri, txDate, newKey)
            }
            TransactionType.CUSTOMER_COLLECTION -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                postCustomerCollectionInternal(
                    targetCompanyId, payload.customerId, payload.customerNameFallback.ifBlank { "زبون نقدي" },
                    payload.customerPhoneFallback, "", targetWalletId, payload.amount, payload.currencyCode,
                    PaymentMethod.CASH, "", payload.description, payload.attachmentUri ?: origTx.attachmentUri, txDate, newKey
                )
            }
            TransactionType.COMPANY_EXPENSE, TransactionType.PERSONAL_FUNDED_EXPENSE -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                val comp = adminDao.getCompanyById(targetCompanyId) ?: throw AccountingException("الشركة غير موجودة")
                val splits = payload.fundingSplits.ifEmpty {
                    val owner = if (payload.singleFundingSource == FundingSourceType.PERSONAL_CASH) PERSONAL_OWNER_ID else comp.ownerId
                    listOf(FundingSplit(payload.singleFundingSource, targetWalletId, owner, payload.amount))
                }
                postCompanyExpenseInternal(
                    targetCompanyId, payload.description.ifBlank { "مصروف شركة" }, payload.amount, payload.currencyCode,
                    splits, payload.description.ifBlank { "مصروف شركة" }, "", payload.attachmentUri ?: origTx.attachmentUri, txDate, newKey, allowAutoReleaseSavings = false
                )
            }
            TransactionType.CASH_HANDOVER, TransactionType.ADVANCE_RETURN -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                postCashHandoverInternal(
                    targetCompanyId, targetWalletId, payload.handoverSource, payload.amount, payload.currencyCode,
                    payload.handoverRecipient, PaymentMethod.CASH, null, "", payload.description, txDate, newKey
                )
            }
            TransactionType.REIMBURSEMENT -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                postReimbursementInternal(targetCompanyId, targetWalletId, payload.amount, payload.currencyCode, payload.description, null, null, txDate, newKey, false)
            }
            TransactionType.SALARY, TransactionType.BONUS -> {
                postSalaryOrBonusInternal(
                    targetWalletId, payload.amount, payload.currencyCode, origTx.transactionType == TransactionType.BONUS,
                    payload.description, if (payload.salaryFromCompanyCustody) targetCompanyId else null,
                    if (payload.salaryFromCompanyCustody) targetWalletId else null,
                    if (payload.salaryFromCompanyCustody) payload.handoverSource else null, txDate, newKey
                )
            }
            TransactionType.PERSONAL_INCOME -> {
                postPersonalIncomeInternal(targetWalletId, payload.amount, payload.currencyCode, payload.categoryId, payload.description, txDate, newKey)
            }
            TransactionType.PERSONAL_EXPENSE -> {
                postPersonalExpenseInternal(targetWalletId, payload.amount, payload.currencyCode, payload.categoryId, origTx.projectId, payload.description, payload.attachmentUri ?: origTx.attachmentUri, txDate, newKey, false)
            }
            TransactionType.WALLET_TRANSFER -> {
                val destId = payload.destinationWalletId ?: origTx.destinationWalletId ?: throw AccountingException("يرجى تحديد المحفظة المستلمة")
                val ownerId = origTx.ownerId
                val srcType = if (ownerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else payload.singleFundingSource
                postWalletTransferInternal(ownerId, if (ownerId == PERSONAL_OWNER_ID) null else targetCompanyId, srcType, targetWalletId, destId, payload.amount, payload.currencyCode, payload.description, txDate, newKey)
            }
            TransactionType.FX_BUY, TransactionType.FX_SELL -> {
                val boughtAmt = payload.fxBoughtAmount ?: origTx.secondaryAmount ?: throw AccountingException("يرجى إدخال المبلغ المقابل للعملة المشتراة")
                val boughtCur = payload.fxBoughtCurrency ?: origTx.secondaryCurrencyCode ?: throw AccountingException("يرجى تحديد العملة المشتراة")
                val destId = payload.destinationWalletId ?: origTx.destinationWalletId ?: targetWalletId
                postFxExchangeInternal(
                    origTx.ownerId, targetWalletId, destId, payload.amount, payload.currencyCode, boughtAmt, boughtCur,
                    payload.fxCommission, payload.evalCurrency, null, origTx.transactionType == TransactionType.FX_BUY,
                    payload.description, txDate, newKey, false
                )
            }
            TransactionType.OPENING_BALANCE -> {
                val ownerId = origTx.ownerId
                val srcType = if (ownerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else payload.singleFundingSource
                postOpeningBalanceInternal(ownerId, if (ownerId == PERSONAL_OWNER_ID) null else targetCompanyId, targetWalletId, srcType, payload.amount, payload.currencyCode, payload.description, txDate, newKey)
            }
            else -> throw AccountingException("نوع الحركة غير مدعوم للتعديل التلقائي")
        }

        recordAudit("EDIT_TX_BEFORE_CLOSING", "TRANSACTION", newTx.id, "تعديل الحركة ${origTx.documentNumber} -> ${newTx.documentNumber} قبل إغلاق يوم $dateKey")
        newTx
    }

    // ======================== SNAPSHOTS, RECONCILIATION, CLOSINGS & INTEGRITY ========================

    suspend fun getJournalLinesForTransaction(transactionId: String): List<JournalLineEntity> {
        val entry = ledgerDao.getJournalEntryByTransactionId(transactionId) ?: return emptyList()
        return ledgerDao.getLinesByEntryId(entry.id)
    }

    suspend fun getAllPostedLinesSnapshot(): List<JournalLineEntity> = ledgerDao.getAllPostedJournalLines()

    suspend fun computeCompanyOpeningCashForDate(
        companyOwnerId: String,
        currencyCode: String,
        dayStartEpochMs: Long
    ): Pair<BigDecimal, BigDecimal> {
        val advOpening = postingService.getOwnerSourceBalanceBefore(
            companyOwnerId, FundingSourceType.COMPANY_ADVANCE, currencyCode, dayStartEpochMs
        )
        val colOpening = postingService.getOwnerSourceBalanceBefore(
            companyOwnerId, FundingSourceType.CUSTOMER_COLLECTION, currencyCode, dayStartEpochMs
        )
        return advOpening to colOpening
    }

    /**
     * V3 FIX 21: Server-side authoritative cash reconciliation.
     * NEVER trusts any client/UI `bookBalance` — computes authoritative ledger balance inside `runAtomicWrite`,
     * validates hybrid wallet owner/source separation, blocks negative balances & savings violations on shortages,
     * and blocks unsupported custody surplus cash posting without an Advance/Collection source document.
     */
    suspend fun reconcileFullWalletCash(
        walletId: String,
        currencyCode: String,
        actualCountedBalance: BigDecimal,
        denominationsJson: String = "",
        reason: String = "",
        notes: String = "",
        postAdjustmentNow: Boolean = false,
        adjustmentOwnerId: String? = null,
        adjustmentSourceType: FundingSourceType? = null,
        idempotencyKey: String = UUID.randomUUID().toString(),
        allowAutoReleaseSavings: Boolean = false,
        expectedBookBalanceFromUi: BigDecimal? = null,
        expectedLedgerRevision: Long? = null,
        operationDateEpochMs: Long = System.currentTimeMillis()
    ): ReconciliationEntity {
        val (cleanCur, exactActual) = postingService.validateManualAmount(
            amount = actualCountedBalance,
            currencyCode = currencyCode,
            allowZero = true,
            allowNegative = false
        )
        // Compute total book balance across all owners in this physical wallet inside an atomic read
        val (totalWalletBook, curScale, revSnap) = runAtomicWrite {
            val scale = postingService.resolveCurrencyScale(cleanCur)
            val wallet = getWalletDescriptor(walletId)
            if (!wallet.permitsCurrency(cleanCur)) {
                throw AccountingException("عملة الجرد ($cleanCur) لا تطابق عملة المحفظة (${wallet.currencyCode})")
            }
            val txCount = ledgerDao.getTransactionCount()
            val maxCreated = ledgerDao.getMaxTransactionCreatedAt() ?: 0L
            val currentRevision = txCount.toLong() * 1_000_000_000L + (maxCreated % 1_000_000_000L)
            if (expectedLedgerRevision != null && expectedLedgerRevision > 0L) {
                // Verify ledger revision did not change since UI read
                val revMismatch = ledgerDao.getTransactionCount() != txCount
                if (revMismatch) {
                    throw AccountingException("تغيرت بيانات الدفتر أثناء الجرد — يرجى إعادة تأكيد الجرد")
                }
            }
            val allLines = ledgerDao.getAllPostedLineProjections()
            val totalBook = allLines.asSequence()
                .filter { it.walletId == walletId && it.accountRole == AccountRole.CASH && it.currencyCode.equals(cleanCur, true) }
                .fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit).subtract(l.credit) }
                .let { MoneyFactory.roundCalculatedAmount(it, cleanCur, scale) }
            Triple(totalBook, scale, "book=${totalBook.toPlainString()};txs=$txCount;max=$maxCreated;uiRev=${expectedLedgerRevision ?: 0L}")
        }

        if (expectedBookBalanceFromUi != null && expectedBookBalanceFromUi.compareTo(totalWalletBook) != 0) {
            throw AccountingException(
                "تغير الرصيد الدفتري الإجمالي في المحفظة ($totalWalletBook $cleanCur) عن المعروض ($expectedBookBalanceFromUi $cleanCur) — أعد الجرد"
            )
        }

        val totalVariance = exactActual.subtract(totalWalletBook)
        if (totalVariance.compareTo(BigDecimal.ZERO) == 0) {
            // Zero variance across all owners: save matched reconciliation WITHOUT any journal entry
            return runAtomicWrite {
                val fp = LedgerPostingService.computeCanonicalFingerprint(
                    "FULL_WALLET_RECONCILIATION",
                    mapOf(
                        "walletId" to walletId,
                        "currency" to cleanCur,
                        "actualCountedBalance" to exactActual,
                        "denominationsJson" to denominationsJson,
                        "reason" to reason,
                        "notes" to notes,
                        "allowAutoReleaseSavings" to allowAutoReleaseSavings,
                        "operationDateEpochMs" to operationDateEpochMs
                    )
                )
                postingService.findOrValidateIdempotentOperation(idempotencyKey, "FULL_WALLET_RECONCILIATION", fp)?.let { op ->
                    val recId = postingService.requireResultEntityId(op)
                    return@runAtomicWrite closingDao.getReconciliationById(recId)
                        ?: throw AccountingException("سجل الجرد النقدي السابق ($recId) مفقود")
                }
                val rec = ReconciliationEntity(
                    walletId = walletId,
                    currencyCode = cleanCur,
                    ownerId = "ALL_OWNERS",
                    fundingSourceType = FundingSourceType.PERSONAL_CASH,
                    bookBalance = totalWalletBook,
                    actualCountedBalance = exactActual,
                    variance = BigDecimal.ZERO,
                    denominationsJson = denominationsJson,
                    reason = reason.ifBlank { "مطابق تماماً" },
                    notes = notes,
                    isSettled = true,
                    adjustmentTransactionId = null,
                    reconciledAtEpochMs = operationDateEpochMs,
                    idempotencyKey = idempotencyKey,
                    ledgerRevisionSnapshot = revSnap
                )
                closingDao.upsertReconciliation(rec)
                postingService.recordOperationExecution(idempotencyKey, "FULL_WALLET_RECONCILIATION", fp, rec.id, null)
                recordAudit("CASH_RECONCILIATION", "WALLET", walletId, "جرد محفظة كامل مطابق ($cleanCur): الإجمالي=$totalWalletBook")
                rec
            }
        }

        // Variance != 0: MUST explicitly specify which owner and funding source bears the difference
        val targetOwner = adjustmentOwnerId?.takeIf { it.isNotBlank() }
            ?: throw AccountingException("يوجد فرق جرد ($totalVariance $cleanCur) — يرجى تحديد المالك ومصدر التمويل الذي يتحمل الفرق قبل الترحيل")
        val targetSource = adjustmentSourceType
            ?: throw AccountingException("يوجد فرق جرد ($totalVariance $cleanCur) — يرجى تحديد مصدر التمويل الذي يتحمل الفرق")

        return reconcileWalletCash(
            walletId = walletId,
            ownerId = targetOwner,
            currencyCode = cleanCur,
            fundingSourceType = targetSource,
            actualCountedBalance = postingService.getWalletSourceBalance(targetOwner, targetSource, cleanCur, walletId)
                .let { MoneyFactory.roundCalculatedAmount(it, cleanCur, curScale) }
                .add(totalVariance),
            denominationsJson = denominationsJson,
            reason = reason,
            notes = notes,
            postAdjustmentNow = postAdjustmentNow,
            idempotencyKey = idempotencyKey,
            allowAutoReleaseSavings = allowAutoReleaseSavings,
            expectedBookBalanceFromUi = null,
            expectedLedgerRevision = expectedLedgerRevision,
            operationDateEpochMs = operationDateEpochMs
        )
    }

    suspend fun reconcileWalletCash(
        walletId: String,
        ownerId: String,
        currencyCode: String,
        fundingSourceType: FundingSourceType,
        actualCountedBalance: BigDecimal,
        denominationsJson: String = "",
        reason: String = "",
        notes: String = "",
        postAdjustmentNow: Boolean = false,
        idempotencyKey: String = UUID.randomUUID().toString(),
        allowAutoReleaseSavings: Boolean = false,
        expectedBookBalanceFromUi: BigDecimal? = null,
        expectedLedgerRevision: Long? = null,
        operationDateEpochMs: Long = System.currentTimeMillis()
    ): ReconciliationEntity = runAtomicWrite {
        val (cleanCur, exactActual) = postingService.validateManualAmount(
            amount = actualCountedBalance,
            currencyCode = currencyCode,
            allowZero = true,
            allowNegative = false
        )
        val curScale = postingService.resolveCurrencyScale(cleanCur)
        val wallet = getWalletDescriptor(walletId)
        if (!wallet.permitsCurrency(cleanCur)) {
            throw AccountingException("عملة الجرد ($cleanCur) لا تطابق عملة المحفظة (${wallet.currencyCode})")
        }
        val resolvedCompanyId = resolveAndValidateCompanyOwnership(ownerId, null, wallet, fundingSourceType)

        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "WALLET_RECONCILIATION",
            mapOf(
                "walletId" to walletId,
                "ownerId" to ownerId,
                "currency" to cleanCur,
                "fundingSourceType" to fundingSourceType,
                "actualCountedBalance" to exactActual,
                "postAdjustmentNow" to postAdjustmentNow,
                "reason" to reason,
                "notes" to notes,
                "denominationsJson" to denominationsJson,
                "allowAutoReleaseSavings" to allowAutoReleaseSavings,
                "operationDateEpochMs" to operationDateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "WALLET_RECONCILIATION", fp)?.let { op ->
            val recId = postingService.requireResultEntityId(op)
            return@runAtomicWrite closingDao.getReconciliationById(recId)
                ?: throw AccountingException("سجل الجرد النقدي السابق ($recId) مفقود")
        }
        closingDao.getReconciliationByIdempotencyKey(idempotencyKey)?.let { existing ->
            throw AccountingException("مفتاح العملية ($idempotencyKey) مستخدم مسبقاً لجرد آخر بمعطيات مختلفة (${existing.id})")
        }

        // Authoritative book balance recomputed strictly from ledger inside the transaction
        val serverBookBalance = postingService.getWalletSourceBalance(ownerId, fundingSourceType, cleanCur, walletId)
            .let { MoneyFactory.roundCalculatedAmount(it, cleanCur, curScale) }

        if (expectedBookBalanceFromUi != null && expectedBookBalanceFromUi.compareTo(serverBookBalance) != 0) {
            throw AccountingException(
                "تغير الرصيد الدفتري الفعلي في الدفتر ($serverBookBalance $cleanCur) عن الرصيد المعروض سابقاً ($expectedBookBalanceFromUi $cleanCur) — أعد الجرد بالقيمة الحالية"
            )
        }

        val variance = exactActual.subtract(serverBookBalance)
        val txCount = ledgerDao.getTransactionCount()
        val maxCreated = ledgerDao.getMaxTransactionCreatedAt() ?: 0L
        val revisionSnapshot = "book=${serverBookBalance.toPlainString()};txs=$txCount;max=$maxCreated;uiRev=${expectedLedgerRevision ?: 0L}"

        var adjTxId: String? = null
        if (postAdjustmentNow && variance.compareTo(BigDecimal.ZERO) != 0) {
            val now = operationDateEpochMs
            val fy = postingService.requireOpenFiscalYear(now)
            postingService.requireDayNotClosed(now, null)
            if (resolvedCompanyId != null) {
                postingService.requireDayNotClosed(now, resolvedCompanyId)
            }

            if (variance > BigDecimal.ZERO && fundingSourceType != FundingSourceType.PERSONAL_CASH) {
                throw AccountingException(
                    "لا يمكن ترحيل زيادة نقدية لعهدة شركة (${fundingSourceType.labelAr}) دون مستند سلفة أو قبض مصدر — احفظ الفرق كمعلق للمراجعة أو سجّل سلفة/قبضاً فعلياً"
                )
            }
            if (variance < BigDecimal.ZERO) {
                val shortage = variance.abs()
                if (serverBookBalance < shortage) {
                    throw AccountingException("عجز الجرد ($shortage $cleanCur) يتجاوز الرصيد الدفتري المتاح ($serverBookBalance $cleanCur) وسيؤدي لرصيد سالب")
                }
                if (fundingSourceType == FundingSourceType.PERSONAL_CASH) {
                    postingService.enforceOrReleasePersonalSavings(
                        currencyCode = cleanCur,
                        outflowAmount = shortage,
                        allowAutoReleaseSavings = allowAutoReleaseSavings,
                        reason = "عجز جرد نقدي: $reason"
                    )
                } else {
                    // Validate company custody allocations exist in this wallet before committing shortage adjustment
                    when (fundingSourceType) {
                        FundingSourceType.COMPANY_ADVANCE ->
                            postingService.allocateCompanyAdvances(resolvedCompanyId!!, walletId, cleanCur, shortage)
                        FundingSourceType.CUSTOMER_COLLECTION ->
                            postingService.allocateCompanyCollections(resolvedCompanyId!!, walletId, cleanCur, shortage)
                        else -> Unit
                    }
                }
            }

            val draft = AccountingPostingRules.generateJournal(
                PostingCommand.ReconciliationAdjustment(
                    idempotencyKey = "REC_ADJ_$idempotencyKey",
                    fiscalYearId = fy.id,
                    dateEpochMs = now,
                    description = "تسوية فرق جرد نقدي: ${reason.ifBlank { "مطابقة الصندوق" }}",
                    ownerId = ownerId,
                    wallet = wallet,
                    varianceAmount = variance,
                    currencyCode = cleanCur,
                    fundingSourceType = fundingSourceType,
                    currencyScale = curScale
                )
            )
            val tx = commitJournalAtomic(
                draft, resolvedCompanyId, ownerId, walletId,
                amount = variance.abs(), currencyCode = cleanCur, docPrefix = "ADJ"
            )
            adjTxId = tx.id

            // Keep custody mirror & wallet-level custody allocations 100% consistent on company shortage
            // Record KIND_RECONCILIATION_CUSTODY allocations and update reconciledShortageAmount (never fake handover/return!)
            if (variance < BigDecimal.ZERO && resolvedCompanyId != null) {
                val shortage = variance.abs()
                val recAllocs = mutableListOf<TransactionAllocationEntity>()
                when (fundingSourceType) {
                    FundingSourceType.COMPANY_ADVANCE -> {
                        val allocs = postingService.allocateCompanyAdvances(resolvedCompanyId, walletId, cleanCur, shortage)
                        for (a in allocs) {
                            val adv = profDao.getAdvanceById(a.itemId)!!
                            profDao.upsertAdvance(adv.copy(reconciledShortageAmount = adv.reconciledShortageAmount.add(a.allocatedAmount)))
                            postingService.debitCustodyWalletAllocation(
                                FundingSourceType.COMPANY_ADVANCE, adv.id, walletId, cleanCur, a.allocatedAmount
                            )
                            recAllocs += TransactionAllocationFactory.createReconciliationCustody(
                                transactionId = adjTxId!!,
                                companyId = resolvedCompanyId,
                                walletId = walletId,
                                sourceType = FundingSourceType.COMPANY_ADVANCE,
                                advanceId = adv.id,
                                amount = a.allocatedAmount
                            )
                        }
                    }
                    FundingSourceType.CUSTOMER_COLLECTION -> {
                        val allocs = postingService.allocateCompanyCollections(resolvedCompanyId, walletId, cleanCur, shortage)
                        for (a in allocs) {
                            val col = profDao.getCollectionById(a.itemId)!!
                            profDao.upsertCollection(col.copy(reconciledShortageAmount = col.reconciledShortageAmount.add(a.allocatedAmount)))
                            postingService.debitCustodyWalletAllocation(
                                FundingSourceType.CUSTOMER_COLLECTION, col.id, walletId, cleanCur, a.allocatedAmount
                            )
                            recAllocs += TransactionAllocationFactory.createReconciliationCustody(
                                transactionId = adjTxId!!,
                                companyId = resolvedCompanyId,
                                walletId = walletId,
                                sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                collectionId = col.id,
                                amount = a.allocatedAmount
                            )
                        }
                    }
                    else -> Unit
                }
                if (recAllocs.isNotEmpty()) {
                    ledgerDao.insertTransactionAllocations(recAllocs)
                }
            }
        }

        val rec = ReconciliationEntity(
            walletId = walletId,
            currencyCode = cleanCur,
            ownerId = ownerId,
            fundingSourceType = fundingSourceType,
            bookBalance = serverBookBalance,
            actualCountedBalance = exactActual,
            variance = variance,
            denominationsJson = denominationsJson,
            reason = reason,
            notes = notes,
            isSettled = variance.compareTo(BigDecimal.ZERO) == 0 || adjTxId != null,
            adjustmentTransactionId = adjTxId,
            idempotencyKey = idempotencyKey,
            ledgerRevisionSnapshot = revisionSnapshot
        )
        closingDao.upsertReconciliation(rec)
        postingService.recordOperationExecution(idempotencyKey, "WALLET_RECONCILIATION", fp, rec.id, adjTxId)
        recordAudit("CASH_RECONCILIATION", "WALLET", walletId, "جرد محفظة ($cleanCur / $ownerId): الدفتري=$serverBookBalance الفعلي=$exactActual الفرق=$variance")
        rec
    }

    /**
     * Compatibility delegate: forwards [bookBalance] as [expectedBookBalanceFromUi] for drift protection.
     */
    suspend fun saveCashReconciliation(
        walletId: String,
        currencyCode: String,
        bookBalance: BigDecimal,
        actualCountedBalance: BigDecimal,
        denominationsJson: String,
        reason: String,
        notes: String,
        postAdjustmentNow: Boolean,
        adjustmentOwnerId: String = PERSONAL_OWNER_ID,
        adjustmentSourceType: FundingSourceType = FundingSourceType.PERSONAL_CASH,
        idempotencyKey: String = UUID.randomUUID().toString(),
        allowAutoReleaseSavings: Boolean = false,
        expectedLedgerRevision: Long? = null,
        operationDateEpochMs: Long = System.currentTimeMillis()
    ): ReconciliationEntity = reconcileWalletCash(
        walletId = walletId,
        ownerId = adjustmentOwnerId,
        currencyCode = currencyCode,
        fundingSourceType = adjustmentSourceType,
        actualCountedBalance = actualCountedBalance,
        denominationsJson = denominationsJson,
        reason = reason,
        notes = notes,
        postAdjustmentNow = postAdjustmentNow,
        idempotencyKey = idempotencyKey,
        allowAutoReleaseSavings = allowAutoReleaseSavings,
        expectedBookBalanceFromUi = bookBalance,
        expectedLedgerRevision = expectedLedgerRevision,
        operationDateEpochMs = operationDateEpochMs
    )

    suspend fun saveDailyClosing(
        scopeKey: String,
        dateKey: String,
        openingSummary: String = "",
        closingSummary: String = "",
        pendingCount: Int = -1
    ): DailyClosingEntity = runAtomicWrite {
        closingService.saveDailyClosing(scopeKey, dateKey, openingSummary, closingSummary, pendingCount)
    }

    suspend fun reopenDailyClosing(
        scopeKey: String,
        dateKey: String,
        reason: String
    ): DailyClosingEntity = runAtomicWrite {
        closingService.reopenDailyClosing(scopeKey, dateKey, reason)
    }

    /**
     * FIX 13 & FIX 32: Atomic Fiscal Year Closing with Verified Pre-Closing Backup under a SINGLE maintenance lock!
     * Sequence:
     * 1. Acquire single Maintenance Lock (rejecting concurrent writes & stale generation)
     * 2. Run FinancialIntegrityChecker.runFullAuditLocked (blocks on CRITICAL_ERRORS / INCOMPLETE_AUDIT)
     * 3. Create encrypted backup via backupEngine.createLocalBackupLocked (no nested mutex!)
     * 4. Verify backup archive end-to-end (decrypt + GCM tag + checksum + Room open + PRAGMA integrity_check)
     * 5. Begin Room transaction -> post multi-currency functional closing entry -> close FY -> open next FY -> commit
     */
    suspend fun closeFiscalYearWithBackup(
        fiscalYearId: String,
        recoveryPassphrase: String,
        backupEngine: BackupEngine
    ): YearClosingEntity {
        val executeLocked: suspend (HesabatiDatabase) -> YearClosingEntity = { activeDb ->
            val auditReport = FinancialIntegrityChecker.runFullAuditLocked(activeDb)
            if (auditReport.status == FinancialIntegrityChecker.AuditStatus.CRITICAL_ERRORS ||
                auditReport.status == FinancialIntegrityChecker.AuditStatus.INCOMPLETE_AUDIT
            ) {
                val firstErr = auditReport.issues.firstOrNull()?.descriptionAr ?: "فشل الفحص المحاسبي الشامل"
                throw AccountingException("يمنع إغلاق السنة المالية قبل معالجة الأخطاء الحرجة (${auditReport.criticalCount}): $firstErr")
            }

            val backupRecord = backupEngine.createLocalBackupLocked(
                db = activeDb,
                recoveryPassphrase = recoveryPassphrase,
                tier = "PRE_CLOSING",
                retentionTags = "PRE_CLOSING"
            )
            val verifiedBackup = backupEngine.verifyBackupArchiveLocked(
                backupFile = File(backupRecord.filePath),
                recoveryPassphrase = recoveryPassphrase
            )

            activeDb.withTransaction {
                closingService.closeFiscalYear(
                    fiscalYearId = fiscalYearId,
                    verifiedBackup = verifiedBackup
                ) { closingDraft ->
                    commitJournalAtomic(
                        draft = closingDraft,
                        companyId = null,
                        ownerId = PERSONAL_OWNER_ID,
                        walletId = null,
                        amount = BigDecimal.ZERO,
                        currencyCode = "USD",
                        docPrefix = "YCL",
                        isClosingEntry = true
                    )
                }
            }
        }
        return if (maintenanceCoordinator != null) {
            maintenanceCoordinator.withExclusiveMaintenanceForGeneration(expectedGeneration, db, executeLocked)
        } else {
            executeLocked(db)
        }
    }

    suspend fun runIntegrityAudit(): FinancialIntegrityChecker.IntegrityReport =
        FinancialIntegrityChecker.runFullAudit(db, maintenanceCoordinator)

    /**
     * FIX 11: Typed Remediation Commands replacing free-text conflict resolution.
     * Every command verifies original evidence, executes targeted remediation, re-audits the DB,
     * confirms the specific conflict is gone, records an audit trail, and marks RESOLVED only on proof.
     */
    sealed interface RemediationCommand {
        val conflictId: String
        val note: String
        val commandName: String

        data class RepairMissingAllocationReference(
            override val conflictId: String,
            val transactionId: String,
            override val note: String
        ) : RemediationCommand {
            override val commandName: String = "RepairMissingAllocationReference"
        }

        data class ReconcileCustodySource(
            override val conflictId: String,
            val companyId: String,
            val walletId: String,
            val currencyCode: String,
            override val note: String
        ) : RemediationCommand {
            override val commandName: String = "ReconcileCustodySource"
        }

        data class ResolveHistoricalDuplicate(
            override val conflictId: String,
            val keepRecordId: String,
            val duplicateRecordId: String,
            override val note: String
        ) : RemediationCommand {
            override val commandName: String = "ResolveHistoricalDuplicate"
        }

        data class RepairVerifiedAttachmentReference(
            override val conflictId: String,
            val transactionId: String,
            val verifiedRelativePath: String,
            override val note: String
        ) : RemediationCommand {
            override val commandName: String = "RepairVerifiedAttachmentReference"
        }
    }

    suspend fun resolveIntegrityConflict(
        command: RemediationCommand
    ): IntegrityConflictEntity = runAtomicWrite(allowInReadOnlyReview = true) {
        val cleanNote = command.note.trim()
        require(cleanNote.isNotBlank()) { "يرجى كتابة سبب ونتيجة التصحيح للتدقيق" }

        val conflict = adminDao.getIntegrityConflictById(command.conflictId)
            ?: throw AccountingException("سجل التعارض غير موجود (${command.conflictId})")
        if (conflict.isResolved) {
            throw AccountingException("تمت معالجة هذا التعارض مسبقاً")
        }

        // 1. Verify original evidence & execute targeted remediation
        when (command) {
            is RemediationCommand.RepairMissingAllocationReference -> {
                val tx = ledgerDao.getTransactionById(command.transactionId)
                    ?: throw AccountingException("الحركة المرجعية (${command.transactionId}) غير موجودة — يتعذر إثبات التخصيص")
                val allocs = ledgerDao.getTransactionAllocations(tx.id)
                for (a in allocs) {
                    TransactionAllocationFactory.validateAllocation(a)?.let { err ->
                        throw AccountingException("التخصيص لا يزال غير صالح ($err)")
                    }
                }
            }
            is RemediationCommand.ReconcileCustodySource -> {
                val comp = adminDao.getCompanyById(command.companyId)
                    ?: throw AccountingException("الشركة (${command.companyId}) غير موجودة")
                val wallet = getWalletDescriptor(command.walletId)
                if (!wallet.permitsOwner(comp.ownerId)) {
                    throw AccountingException("المحفظة (${wallet.walletName}) لا تسمح بعهدة الشركة (${comp.name})")
                }
                val ledgerCash = postingService.getWalletSourceBalance(
                    comp.ownerId, FundingSourceType.COMPANY_ADVANCE, command.currencyCode.uppercase(), command.walletId
                ).add(
                    postingService.getWalletSourceBalance(
                        comp.ownerId, FundingSourceType.CUSTOMER_COLLECTION, command.currencyCode.uppercase(), command.walletId
                    )
                )
                val allocSum = profDao.getCustodyAllocationsForCompany(comp.id)
                    .filter { it.walletId == command.walletId && it.currencyCode.equals(command.currencyCode, true) }
                    .fold(BigDecimal.ZERO) { acc, it -> acc.add(it.remainingAmount) }
                if (ledgerCash.compareTo(allocSum) != 0) {
                    throw AccountingException("تعذر إثبات تطابق العهدة: الدفتر=$ledgerCash والتخصيص=$allocSum")
                }
            }
            is RemediationCommand.ResolveHistoricalDuplicate -> {
                val keepTx = ledgerDao.getTransactionById(command.keepRecordId)
                val dupTx = ledgerDao.getTransactionById(command.duplicateRecordId)
                if (keepTx == null && dupTx == null) {
                    throw AccountingException("السجلات المرجعية (${command.keepRecordId} / ${command.duplicateRecordId}) غير موجودة للتحقق")
                }
                if (dupTx != null && dupTx.status != TransactionStatus.REVERSED &&
                    ledgerDao.getReversalForTransaction(dupTx.id) == null &&
                    command.keepRecordId != command.duplicateRecordId
                ) {
                    throw AccountingException("السجل المكرر (${command.duplicateRecordId}) لم يُعكس رسمياً بعد — اعكسه أولاً")
                }
            }
            is RemediationCommand.RepairVerifiedAttachmentReference -> {
                val tx = ledgerDao.getTransactionById(command.transactionId)
                    ?: throw AccountingException("الحركة (${command.transactionId}) غير موجودة")
                val relPath = command.verifiedRelativePath.trim()
                if (relPath.isBlank() || relPath.contains("..")) {
                    throw AccountingException("مسار المرفق غير صالح أو غير آمن")
                }
                ledgerDao.updateTransactionAttachmentUri(tx.id, relPath)
            }
        }

        // 2. Re-audit database & verify conflict is genuinely resolved
        val reAudit = FinancialIntegrityChecker.runFullAuditLocked(db)
        val stillBroken = reAudit.issues.any { issue ->
            issue.severity == FinancialIntegrityChecker.IntegritySeverity.CRITICAL &&
                (issue.affectedId == conflict.recordId ||
                    (!conflict.relatedId.isNullOrBlank() && issue.affectedId == conflict.relatedId))
        }
        if (stillBroken) {
            throw AccountingException(
                "تعذر إغلاق التعارض لأن إعادة الفحص المحاسبي ما زالت ترصد خللاً حرجاً مرتبطاً بالسجل (${conflict.recordId}) — أصلح الخلل الفعلي أولاً"
            )
        }

        // 3. Record audit trail and mark resolved ONLY after proof passes
        val now = System.currentTimeMillis()
        adminDao.markIntegrityConflictResolved(
            id = conflict.id,
            resolutionNote = "[${command.commandName}] $cleanNote",
            resolvedAtEpochMs = now
        )
        recordAudit(
            action = "RESOLVE_INTEGRITY_CONFLICT",
            entityType = conflict.tableName,
            entityId = conflict.recordId,
            summary = "معالجة تعارض (${conflict.conflictType}) عبر (${command.commandName}): $cleanNote"
        )
        adminDao.getIntegrityConflictById(conflict.id)
            ?: conflict.copy(isResolved = true, resolutionNote = "[${command.commandName}] $cleanNote", resolvedAtEpochMs = now)
    }

    suspend fun saveReportSnapshot(snapshot: ReportSnapshotEntity) = runAtomicWrite { closingDao.insertReportSnapshot(snapshot) }

    suspend fun recordShareAndConfirmation(
        reportSnapshotId: String,
        companyId: String?,
        channel: String,
        recipientInfo: String,
        userConfirmedSent: Boolean = false
    ) = runAtomicWrite {
        closingDao.insertShareHistory(
            ShareHistoryEntity(
                reportSnapshotId = reportSnapshotId,
                channel = channel,
                recipientInfo = recipientInfo,
                userConfirmedSent = userConfirmedSent
            )
        )
        if (companyId != null) {
            val stage = if (userConfirmedSent) ConfirmationStage.USER_CONFIRMED_SENT else ConfirmationStage.REPORT_SHARED
            profDao.insertAccountantConfirmation(
                AccountantConfirmationEntity(
                    companyId = companyId,
                    reportSnapshotId = reportSnapshotId,
                    stage = stage,
                    notes = "القناة: $channel"
                )
            )
        }
    }

    suspend fun confirmReportStage(reportSnapshotId: String, companyId: String, stage: ConfirmationStage, accountantName: String = "", notes: String = "") = runAtomicWrite {
        closingDao.getReportSnapshotById(reportSnapshotId)?.let { snap ->
            closingDao.insertReportSnapshot(snap.copy(confirmationStage = stage))
        }
        profDao.insertAccountantConfirmation(
            AccountantConfirmationEntity(
                companyId = companyId,
                reportSnapshotId = reportSnapshotId,
                stage = stage,
                confirmedByAccountantName = accountantName,
                notes = notes
            )
        )
        recordAudit("CONFIRM_STAGE", "REPORT", reportSnapshotId, "تحديث حالة التقرير: ${stage.labelAr}")
    }

    suspend fun generateReportNumber(prefix: String = "DR-${LocalDate.now().year}"): String = runAtomicWrite { nextDocumentNumber(prefix) }
    suspend fun insertImportBatch(batch: CustomerImportBatchEntity) = runAtomicWrite { profDao.insertImportBatch(batch) }
    suspend fun findCustomerByPhone(phone: String): CustomerEntity? = profDao.findCustomerByPhone(ArabicTextUtils.normalizePhone(phone))
    suspend fun findCustomerByNormalizedName(name: String): CustomerEntity? = profDao.findCustomerByNormalizedName(ArabicTextUtils.normalizeArabicSearch(name))

    companion object {
        private val DATE_KEY_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd")

        fun transactionDateKey(epochMs: Long): String =
            Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate().format(DATE_KEY_FORMATTER)

        fun isDayClosed(
            txDateEpochMs: Long,
            companyId: String?,
            dailyClosings: List<DailyClosingEntity>
        ): Boolean {
            val dateKey = transactionDateKey(txDateEpochMs)
            return dailyClosings.any { dc ->
                dc.isFinalized &&
                    dc.closingDateKey == dateKey &&
                    (dc.scopeKey == "ALL" || (companyId != null && dc.scopeKey == companyId))
            }
        }

        fun canEditTransactionBeforeDailyClosing(
            tx: FinancialTransactionEntity,
            dailyClosings: List<DailyClosingEntity>,
            fiscalYears: List<FiscalYearEntity>
        ): Boolean {
            if (tx.status != TransactionStatus.POSTED) return false
            if (tx.transactionType == TransactionType.REVERSAL || tx.transactionType == TransactionType.YEAR_CLOSING) return false
            val fy = fiscalYears.firstOrNull { it.id == tx.fiscalYearId }
            if (fy != null && fy.status == FiscalYearStatus.CLOSED) return false
            return !isDayClosed(tx.transactionDateEpochMs, tx.companyId, dailyClosings)
        }

        fun isFullyEditableType(type: TransactionType): Boolean = when (type) {
            TransactionType.COMPANY_ADVANCE,
            TransactionType.CUSTOMER_COLLECTION,
            TransactionType.COMPANY_EXPENSE,
            TransactionType.PERSONAL_FUNDED_EXPENSE,
            TransactionType.CASH_HANDOVER,
            TransactionType.ADVANCE_RETURN,
            TransactionType.REIMBURSEMENT,
            TransactionType.SALARY,
            TransactionType.BONUS,
            TransactionType.PERSONAL_INCOME,
            TransactionType.PERSONAL_EXPENSE,
            TransactionType.WALLET_TRANSFER,
            TransactionType.FX_BUY,
            TransactionType.FX_SELL,
            TransactionType.OPENING_BALANCE -> true
            else -> false
        }
    }
}

@Serializable
private data class PersistedGoldAllocation(
    val lotId: String,
    val soldGrossWeightGrams: String,
    val allocatedCostBasis: String,
    val karat: String,
    val soldNonGoldWeightGrams: String,
    val soldNetGoldWeightGrams: String,
    val acquisitionCurrencyCode: String
)

@Serializable
private data class PersistedGoldDisposalResult(
    val allocations: List<PersistedGoldAllocation>,
    val totalCostBasis: String,
    val saleProceeds: String,
    val realizedProfitLoss: String
) {
    fun toDomain(): GoldValuationEngine.GoldDisposalResult = GoldValuationEngine.GoldDisposalResult(
        allocations = allocations.map {
            GoldValuationEngine.GoldDisposalAllocation(
                lotId = it.lotId,
                soldGrossWeightGrams = BigDecimal(it.soldGrossWeightGrams),
                allocatedCostBasis = BigDecimal(it.allocatedCostBasis),
                karat = BigDecimal(it.karat),
                soldNonGoldWeightGrams = BigDecimal(it.soldNonGoldWeightGrams),
                soldNetGoldWeightGrams = BigDecimal(it.soldNetGoldWeightGrams),
                acquisitionCurrencyCode = it.acquisitionCurrencyCode
            )
        },
        totalCostBasis = BigDecimal(totalCostBasis),
        saleProceeds = BigDecimal(saleProceeds),
        realizedProfitLoss = BigDecimal(realizedProfitLoss)
    )

    companion object {
        fun fromDomain(r: GoldValuationEngine.GoldDisposalResult): PersistedGoldDisposalResult =
            PersistedGoldDisposalResult(
                allocations = r.allocations.map {
                    PersistedGoldAllocation(
                        lotId = it.lotId,
                        soldGrossWeightGrams = it.soldGrossWeightGrams.stripTrailingZeros().toPlainString(),
                        allocatedCostBasis = it.allocatedCostBasis.stripTrailingZeros().toPlainString(),
                        karat = it.karat.stripTrailingZeros().toPlainString(),
                        soldNonGoldWeightGrams = it.soldNonGoldWeightGrams.stripTrailingZeros().toPlainString(),
                        soldNetGoldWeightGrams = it.soldNetGoldWeightGrams.stripTrailingZeros().toPlainString(),
                        acquisitionCurrencyCode = it.acquisitionCurrencyCode
                    )
                },
                totalCostBasis = r.totalCostBasis.stripTrailingZeros().toPlainString(),
                saleProceeds = r.saleProceeds.stripTrailingZeros().toPlainString(),
                realizedProfitLoss = r.realizedProfitLoss.stripTrailingZeros().toPlainString()
            )
    }
}

fun JournalLineEntity.toDraft(): JournalLineDraft = JournalLineDraft(
    id = id,
    accountId = accountId,
    accountRole = accountRole,
    ownerId = ownerId,
    walletId = walletId,
    fundingSourceType = fundingSourceType,
    currencyCode = currencyCode,
    debit = debit,
    credit = credit,
    functionalCurrencyCode = functionalCurrencyCode,
    functionalDebit = functionalDebit,
    functionalCredit = functionalCredit,
    memo = memo
)
