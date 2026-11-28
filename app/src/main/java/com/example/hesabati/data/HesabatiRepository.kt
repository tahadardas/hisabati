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
    private val expectedGeneration: Long = maintenanceCoordinator?.currentGeneration() ?: 1L
) {

    private val adminDao = db.coreAdminDao()
    private val ledgerDao = db.ledgerDao()
    private val profDao = db.professionalDao()
    private val personalDao = db.personalWealthDao()
    private val closingDao = db.closingReportingDao()

    private val postingService = LedgerPostingService(adminDao, ledgerDao, profDao, personalDao, closingDao)
    private val reversalService = ReversalRollbackService(adminDao, ledgerDao, profDao, personalDao, postingService)
    private val closingService = ClosingService(db, adminDao, ledgerDao, profDao, closingDao, postingService)
    private val payloadJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private suspend fun <T> runAtomicWrite(block: suspend () -> T): T {
        return if (maintenanceCoordinator != null) {
            maintenanceCoordinator.withExclusiveMaintenanceForGeneration(expectedGeneration, db) { activeDb ->
                try {
                    activeDb.withTransaction { block() }
                } catch (e: IntegrityConflictBlockingException) {
                    activeDb.coreAdminDao().upsertIntegrityConflict(e.conflict)
                    throw AccountingException(e.message)
                }
            }
        } else {
            try {
                db.withTransaction { block() }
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

    val transactions: Flow<List<FinancialTransactionEntity>> = ledgerDao.observeAllTransactions()
    val postedJournalLines: Flow<List<JournalLineEntity>> = ledgerDao.observeAllPostedJournalLines()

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
    fun searchCustomers(query: String): Flow<List<CustomerEntity>> = profDao.searchCustomers(ArabicTextUtils.normalizeArabicSearch(query))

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
                val year = LocalDate.now().year
                val startMs = LocalDate.of(year, 1, 1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val endMs = LocalDate.of(year, 12, 31).atTime(23, 59, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                adminDao.upsertFiscalYear(
                    FiscalYearEntity(
                        id = "FY-$year",
                        label = "السنة المالية $year",
                        scopeOwnerId = "GLOBAL",
                        startDateEpochMs = startMs,
                        endDateEpochMs = endMs,
                        status = FiscalYearStatus.OPEN
                    )
                )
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

    suspend fun addCustomCurrency(
        code: String,
        nameAr: String,
        nameEn: String,
        symbol: String,
        decimals: Int,
        denominationsCsv: String
    ) = runAtomicWrite {
        val cleanCode = code.trim().uppercase()
        require(cleanCode.length in 2..8) { "رمز العملة يجب أن يكون بين 2 و 8 أحرف" }
        adminDao.upsertCurrency(
            CurrencyEntity(
                code = cleanCode,
                nameAr = nameAr.ifBlank { cleanCode },
                nameEn = nameEn.ifBlank { cleanCode },
                symbol = symbol.ifBlank { cleanCode },
                decimalPlaces = decimals.coerceIn(0, 6),
                denominationsCsv = denominationsCsv,
                isActive = true,
                isCustom = true
            )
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

    private suspend fun resolveIdempotentTransaction(
        idempotencyKey: String,
        operationType: String,
        fingerprint: String,
        expectedTxTypes: Set<TransactionType>,
        expectedAmount: BigDecimal,
        expectedCurrency: String,
        expectedDateEpochMs: Long,
        expectedCompanyId: String? = null
    ): FinancialTransactionEntity? {
        postingService.findOrValidateIdempotentOperation(idempotencyKey, operationType, fingerprint)?.let { op ->
            val txId = postingService.requireResultTransactionId(op)
            return ledgerDao.getTransactionById(txId)
                ?: throw AccountingException("القيد المرتبط بالعملية السابقة ($txId) مفقود من دفتر الأستاذ")
        }
        // Provable legacy pre-V3 fallback ONLY when no OperationExecutionEntity exists
        val legacyTx = ledgerDao.findByIdempotencyKey(idempotencyKey) ?: return null
        val matches = legacyTx.transactionType in expectedTxTypes &&
            legacyTx.amount.compareTo(expectedAmount) == 0 &&
            legacyTx.currencyCode.equals(expectedCurrency, ignoreCase = true) &&
            legacyTx.transactionDateEpochMs == expectedDateEpochMs &&
            legacyTx.companyId == expectedCompanyId
        if (!matches) {
            throw AccountingException("تعارض مفتاح عملية مكررة لعملية تاريخية — لا يمكن إثبات تطابق الطلب مع القيد السابق")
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
        recordAudit("POST_${draft.transactionType.name}", "TRANSACTION", txEntity.id, "${draft.transactionType.labelAr}: ${draft.description}")
        return txEntity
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "OPENING_BALANCE",
            mapOf(
                "ownerId" to ownerId,
                "companyId" to companyId,
                "walletId" to walletId,
                "fundingSourceType" to fundingSourceType,
                "amount" to amount,
                "currency" to cleanCur,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "OPENING_BALANCE", fp,
            setOf(TransactionType.OPENING_BALANCE), amount, cleanCur, dateEpochMs, companyId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val wallet = getWalletDescriptor(walletId)
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.OpeningBalance(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "رصيد افتتاحي" },
                ownerId = ownerId,
                wallet = wallet,
                fundingSourceType = fundingSourceType,
                money = Money(amount, cleanCur)
            )
        )
        val tx = commitJournalAtomic(draft, companyId, ownerId, walletId, amount = amount, currencyCode = cleanCur, docPrefix = "OPN")
        if (companyId != null && fundingSourceType == FundingSourceType.COMPANY_ADVANCE) {
            val adv = AdvanceEntity(
                internalNumber = nextDocumentNumber("ADV"),
                transactionId = tx.id,
                companyId = companyId,
                walletId = walletId,
                amount = amount,
                currencyCode = cleanCur,
                description = description,
                receivedAtEpochMs = dateEpochMs
            )
            profDao.upsertAdvance(adv)
            postingService.creditCustodyWalletAllocation(
                companyId = companyId,
                ownerId = ownerId,
                walletId = walletId,
                sourceType = FundingSourceType.COMPANY_ADVANCE,
                sourceRecordId = adv.id,
                currencyCode = cleanCur,
                delta = amount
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "COMPANY_ADVANCE",
            mapOf(
                "companyId" to companyId,
                "walletId" to walletId,
                "amount" to amount,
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
            setOf(TransactionType.COMPANY_ADVANCE), amount, cleanCur, dateEpochMs, companyId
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
                money = Money(amount, cleanCur)
            )
        )
        val tx = commitJournalAtomic(draft, companyId, company.ownerId, walletId, amount = amount, currencyCode = cleanCur, attachmentUri = attachmentUri, docPrefix = "ADV")
        val adv = AdvanceEntity(
            internalNumber = tx.documentNumber,
            transactionId = tx.id,
            companyId = companyId,
            walletId = walletId,
            amount = amount,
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
            delta = amount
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "CUSTOMER_COLLECTION",
            mapOf(
                "companyId" to companyId,
                "customerId" to customerId,
                "customerNameFallback" to customerNameFallback,
                "customerPhoneFallback" to customerPhoneFallback,
                "customerAccountNumberFallback" to customerAccountNumberFallback,
                "walletId" to walletId,
                "amount" to amount,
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
            setOf(TransactionType.CUSTOMER_COLLECTION), amount, cleanCur, dateEpochMs, companyId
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
                money = Money(amount, cleanCur)
            )
        )
        val tx = commitJournalAtomic(
            draft, companyId, company.ownerId, walletId,
            customerId = customerId, amount = amount, currencyCode = cleanCur,
            attachmentUri = attachmentUri, docPrefix = "COL"
        )
        val col = CollectionEntity(
            transactionId = tx.id,
            companyId = companyId,
            customerId = customerId,
            customerAccountNumberSnapshot = snapAcc,
            customerNameSnapshot = snapName,
            customerPhoneSnapshot = snapPhone,
            amount = amount,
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
            delta = amount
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
        val cleanCur = currencyCode.trim().uppercase()
        val canonicalSplits = splits.map {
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
                "totalAmount" to totalAmount,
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
            totalAmount, cleanCur, dateEpochMs, companyId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        if (splits.isEmpty()) throw AccountingException("يجب تحديد مصدر تمويل واحد على الأقل للمصروف")

        val allCompanies = adminDao.getAllCompanies()
        val walletsById = mutableMapOf<String, WalletDescriptor>()

        // Normalize splits (resolve lender ownerId if caller passed lender companyId instead of ownerId)
        val normalizedSplits = splits.map { split ->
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
                totalAmount = totalAmount,
                splits = normalizedSplits,
                walletsById = walletsById
            )
        )
        val primaryWalletId = normalizedSplits.first().walletId
        val tx = commitJournalAtomic(
            draft, companyId, company.ownerId, primaryWalletId,
            amount = totalAmount, currencyCode = cleanCur,
            attachmentUri = attachmentUri, docPrefix = "EXP"
        )

        val compExpense = CompanyExpenseEntity(
            transactionId = tx.id,
            companyId = companyId,
            expenseCategory = expenseCategory.ifBlank { "مصروف تشغيلي" },
            totalAmount = totalAmount,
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

                    // Deduct lender's operational custody mirror + wallet-level custody allocation (FIX 22)
                    when (split.lenderSourceType) {
                        FundingSourceType.COMPANY_ADVANCE -> {
                            val allocs = postingService.allocateCompanyAdvances(lenderCompany.id, split.walletId, cleanCur, split.amount, split.advanceId)
                            for (a in allocs) {
                                val adv = profDao.getAdvanceById(a.itemId)!!
                                profDao.upsertAdvance(adv.copy(spentAmount = adv.spentAmount.add(a.allocatedAmount)))
                                postingService.debitCustodyWalletAllocation(
                                    FundingSourceType.COMPANY_ADVANCE, adv.id, split.walletId, cleanCur, a.allocatedAmount
                                )
                                txAllocations += TransactionAllocationEntity(
                                    transactionId = tx.id,
                                    allocationKind = "INTERCOMPANY_LENDER",
                                    advanceId = adv.id,
                                    referenceId = splitEntity.id,
                                    amount = a.allocatedAmount
                                )
                                profDao.upsertIntercompanyFinancing(
                                    IntercompanyFinancingEntity(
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
                                txAllocations += TransactionAllocationEntity(
                                    transactionId = tx.id,
                                    allocationKind = "INTERCOMPANY_LENDER",
                                    collectionId = col.id,
                                    referenceId = splitEntity.id,
                                    amount = a.allocatedAmount
                                )
                                profDao.upsertIntercompanyFinancing(
                                    IntercompanyFinancingEntity(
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
        idempotencyKey: String = UUID.randomUUID().toString()
    ): SettlementEntity = runAtomicWrite {
        val cleanReason = reason.trim()
        require(cleanReason.isNotBlank()) { "سبب إلغاء الاعتماد مطلوب" }
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "REVERSE_INTERCOMPANY_APPROVAL",
            mapOf("settlementId" to settlementId, "reason" to cleanReason)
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
        val financingId = settlement.intercompanyFinancingId
            ?: throw AccountingException("سجل الاعتماد يفتقد معرف التمويل بين الشركات المرتبط به")
        val financing = profDao.getIntercompanyFinancingById(financingId)
            ?: throw AccountingException("سجل التمويل بين الشركات المرتبط غير موجود")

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
            reversedAtEpochMs = System.currentTimeMillis()
        )
        profDao.updateSettlement(updated)
        recordAudit("REVERSE_INTERCOMPANY_APPROVAL", "SETTLEMENT", settlement.id, "إلغاء اعتماد تمويل بين شركات بمبلغ ${settlement.approvedAmount} ${settlement.currencyCode}: $cleanReason")
        postingService.recordOperationExecution(idempotencyKey, "REVERSE_INTERCOMPANY_APPROVAL", fp, updated.id, null)
        updated
    }

    /**
     * FIX 24: Reverses a Personal-Funded Expense Approval (which has no FinancialTransaction) without touching cash.
     * Blocks if active reimbursements depend on it.
     */
    suspend fun reversePersonalExpenseApproval(
        settlementId: String,
        reason: String,
        idempotencyKey: String = UUID.randomUUID().toString()
    ): SettlementEntity = runAtomicWrite {
        val cleanReason = reason.trim()
        require(cleanReason.isNotBlank()) { "سبب إلغاء الاعتماد مطلوب" }
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "REVERSE_PERSONAL_APPROVAL",
            mapOf("settlementId" to settlementId, "reason" to cleanReason)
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

        val items = profDao.getSettlementItems(settlement.id)
        val splitId = settlement.expenseSplitId ?: items.firstOrNull()?.expenseSplitId
            ?: throw AccountingException("سجل الاعتماد يفتقد معرف تخصيص المصروف المرتبط به")
        val split = profDao.getExpenseSplitById(splitId)
            ?: throw AccountingException("تخصيص المصروف المرتبط بالاعتماد غير موجود")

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
        val exp = profDao.getCompanyExpenseById(split.companyExpenseId)
            ?: throw AccountingException("المصروف المرتبط بالاعتماد غير موجود")
        val newExpApproved = LedgerPostingService.safeSubtractMirror(exp.approvedAmount, settlement.approvedAmount, "المعتمد في المصروف")
        profDao.upsertCompanyExpense(exp.copy(approvedAmount = newExpApproved))

        val updated = settlement.copy(
            isReversed = true,
            reversedReason = cleanReason,
            reversedAtEpochMs = System.currentTimeMillis()
        )
        profDao.updateSettlement(updated)
        recordAudit("REVERSE_PERSONAL_APPROVAL", "SETTLEMENT", settlement.id, "إلغاء اعتماد مصروف شخصي بمبلغ ${settlement.approvedAmount} ${settlement.currencyCode}: $cleanReason")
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
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "SETTLE_INTERCOMPANY",
            mapOf(
                "financingId" to financingId,
                "debtorWalletId" to debtorWalletId,
                "creditorWalletId" to creditorWalletId,
                "debtorSourceType" to debtorSourceType,
                "creditorSourceType" to creditorSourceType,
                "amount" to amount,
                "notes" to notes,
                "dateEpochMs" to dateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "SETTLE_INTERCOMPANY", fp)?.let { op ->
            val sid = postingService.requireResultEntityId(op)
            return@runAtomicWrite profDao.getSettlementsForFinancing(financingId).firstOrNull { it.id == sid }
                ?: throw AccountingException("سجل تسوية التمويل السابق ($sid) مفقود")
        }

        val financing = profDao.getIntercompanyFinancingById(financingId)
            ?: throw AccountingException("سجل التمويل بين الشركات غير موجود")
        if (financing.isReversed) throw AccountingException("لا يمكن تسوية تمويل معكوس")
        if (amount <= BigDecimal.ZERO) throw AccountingException("مبلغ التسوية يجب أن يكون موجباً")
        if (amount > financing.remainingToSettle) {
            throw AccountingException("مبلغ التسوية ($amount) يتجاوز الرصيد القائم بين الشركتين (${financing.remainingToSettle})")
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
        if (debtorAvail < amount) {
            throw AccountingException("رصيد الشركة المدينة المتاح ($debtorAvail ${financing.currencyCode}) غير كافٍ لتسوية التمويل ($amount)")
        }

        // FIX 23: Pre-validate BOTH debtor deduction allocations AND creditor restoration target BEFORE committing journal!
        val debtorAllocations = when (debtorSourceType) {
            FundingSourceType.COMPANY_ADVANCE ->
                postingService.allocateCompanyAdvances(financing.borrowerCompanyId, debtorWalletId, financing.currencyCode, amount)
            FundingSourceType.CUSTOMER_COLLECTION ->
                postingService.allocateCompanyCollections(financing.borrowerCompanyId, debtorWalletId, financing.currencyCode, amount)
            else -> throw AccountingException("مصدر تسديد الشركة المدينة غير صالح")
        }
        val debtorAllocSum = debtorAllocations.fold(BigDecimal.ZERO) { acc, a -> acc.add(a.allocatedAmount) }
        if (debtorAllocSum.compareTo(amount) != 0) {
            throw AccountingException("فشل تطابق تخصيصات خصم عهدة الشركة المدينة ($debtorAllocSum) مع مبلغ التسوية ($amount)")
        }

        val creditorAdvanceTarget: AdvanceEntity? = if (resolvedCreditorSource == FundingSourceType.COMPANY_ADVANCE) {
            val advId = financing.advanceId
                ?: throw AccountingException("سجل التمويل بين الشركات يفتقد معرف السلفة الأصلية للشركة الدائنة — تعذر استرداد العهدة بأمان")
            val adv = profDao.getAdvanceById(advId)
                ?: throw AccountingException("السلفة الأصلية للشركة الدائنة ($advId) غير موجودة")
            if (adv.spentAmount < amount) {
                throw AccountingException("المبلغ المصروف من سلفة الشركة الدائنة (${adv.spentAmount}) أقل من مبلغ التسوية ($amount) — تعذر استرداد العهدة دون تضارب")
            }
            adv
        } else null

        val creditorCollectionTarget: CollectionEntity? = if (resolvedCreditorSource == FundingSourceType.CUSTOMER_COLLECTION) {
            val colId = financing.collectionId
                ?: throw AccountingException("سجل التمويل بين الشركات يفتقد معرف مقبوضات الشركة الدائنة — تعذر استرداد العهدة بأمان")
            val col = profDao.getCollectionById(colId)
                ?: throw AccountingException("سجل مقبوضات الشركة الدائنة ($colId) غير موجود")
            if (col.spentFromCollectionAmount < amount) {
                throw AccountingException("المبلغ المصروف من مقبوضات الشركة الدائنة (${col.spentFromCollectionAmount}) أقل من مبلغ التسوية ($amount) — تعذر استرداد العهدة دون تضارب")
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
                money = Money(amount, financing.currencyCode)
            )
        )
        val tx = commitJournalAtomic(
            draft, financing.borrowerCompanyId, financing.borrowerOwnerId, debtorWalletId,
            destinationWalletId = creditorWalletId, amount = amount, currencyCode = financing.currencyCode, docPrefix = "ICS"
        )

        val txAllocs = mutableListOf<TransactionAllocationEntity>()

        // 1. Deduct debtor company's advance/collection mirror & wallet-level custody allocation (FIX 22 & 23)
        for (a in debtorAllocations) {
            if (debtorSourceType == FundingSourceType.COMPANY_ADVANCE) {
                val adv = profDao.getAdvanceById(a.itemId)
                    ?: throw AccountingException("سلفة الشركة المدينة (${a.itemId}) غير موجودة")
                profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                postingService.debitCustodyWalletAllocation(
                    FundingSourceType.COMPANY_ADVANCE, adv.id, debtorWalletId, financing.currencyCode, a.allocatedAmount
                )
                txAllocs += TransactionAllocationEntity(
                    transactionId = tx.id,
                    allocationKind = "INTERCOMPANY_SETTLE_DEBTOR",
                    advanceId = adv.id,
                    referenceId = financing.id,
                    amount = a.allocatedAmount
                )
            } else {
                val col = profDao.getCollectionById(a.itemId)
                    ?: throw AccountingException("مقبوضات الشركة المدينة (${a.itemId}) غير موجودة")
                profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                postingService.debitCustodyWalletAllocation(
                    FundingSourceType.CUSTOMER_COLLECTION, col.id, debtorWalletId, financing.currencyCode, a.allocatedAmount
                )
                txAllocs += TransactionAllocationEntity(
                    transactionId = tx.id,
                    allocationKind = "INTERCOMPANY_SETTLE_DEBTOR",
                    collectionId = col.id,
                    referenceId = financing.id,
                    amount = a.allocatedAmount
                )
            }
        }

        // 2. Restore creditor company's original advance/collection mirror & wallet-level custody allocation (ZERO silent skips!)
        if (creditorAdvanceTarget != null) {
            profDao.upsertAdvance(creditorAdvanceTarget.copy(spentAmount = creditorAdvanceTarget.spentAmount.subtract(amount)))
            postingService.creditCustodyWalletAllocation(
                companyId = financing.lenderCompanyId,
                ownerId = financing.lenderOwnerId,
                walletId = creditorWalletId,
                sourceType = FundingSourceType.COMPANY_ADVANCE,
                sourceRecordId = creditorAdvanceTarget.id,
                currencyCode = financing.currencyCode,
                delta = amount
            )
            txAllocs += TransactionAllocationEntity(
                transactionId = tx.id,
                allocationKind = "INTERCOMPANY_SETTLE_CREDITOR",
                advanceId = creditorAdvanceTarget.id,
                referenceId = financing.id,
                amount = amount
            )
        } else if (creditorCollectionTarget != null) {
            profDao.upsertCollection(creditorCollectionTarget.copy(spentFromCollectionAmount = creditorCollectionTarget.spentFromCollectionAmount.subtract(amount)))
            postingService.creditCustodyWalletAllocation(
                companyId = financing.lenderCompanyId,
                ownerId = financing.lenderOwnerId,
                walletId = creditorWalletId,
                sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                sourceRecordId = creditorCollectionTarget.id,
                currencyCode = financing.currencyCode,
                delta = amount
            )
            txAllocs += TransactionAllocationEntity(
                transactionId = tx.id,
                allocationKind = "INTERCOMPANY_SETTLE_CREDITOR",
                collectionId = creditorCollectionTarget.id,
                referenceId = financing.id,
                amount = amount
            )
        } else {
            throw AccountingException("تعذر تحديد سجل عهدة الشركة الدائنة للاسترداد")
        }

        ledgerDao.insertTransactionAllocations(txAllocs)
        profDao.upsertIntercompanyFinancing(financing.copy(settledAmount = financing.settledAmount.add(amount)))
        val icSettlement = IntercompanySettlementEntity(
            financingId = financing.id,
            settlementTransactionId = tx.id,
            debtorWalletId = debtorWalletId,
            creditorWalletId = creditorWalletId,
            debtorSourceType = debtorSourceType,
            creditorSourceType = resolvedCreditorSource,
            amount = amount,
            currencyCode = financing.currencyCode,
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
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "SETTLE_EXPENSE_SPLIT",
            mapOf(
                "expenseSplitId" to expenseSplitId,
                "approveAmount" to approveAmount,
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

        if (approveAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ الاعتماد يجب أن يكون أكبر من صفر")
        if (approveAmount > split.pendingApprovalAmount) {
            throw AccountingException("المبلغ المطلوب اعتماده ($approveAmount) يتجاوز الرصيد غير المعتمد (${split.pendingApprovalAmount}) — منع الاعتماد المزدوج")
        }

        // FIX 30: Strictly validate user-chosen approvalDateEpochMs against open fiscal year (NEVER coerceIn!)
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
                    money = Money(approveAmount, expense.currencyCode)
                )
            )
            commitJournalAtomic(draft, company.id, company.ownerId, null, amount = approveAmount, currencyCode = expense.currencyCode, docPrefix = "SET")
        } else null

        profDao.updateExpenseFundingSplit(split.copy(approvedAmount = split.approvedAmount.add(approveAmount)))
        profDao.upsertCompanyExpense(expense.copy(approvedAmount = expense.approvedAmount.add(approveAmount)))

        if (split.sourceType == FundingSourceType.COMPANY_ADVANCE && split.advanceId != null) {
            profDao.getAdvanceById(split.advanceId)?.let { adv ->
                profDao.upsertAdvance(adv.copy(approvedAmount = adv.approvedAmount.add(approveAmount)))
            }
        } else if (split.sourceType == FundingSourceType.CUSTOMER_COLLECTION && split.collectionId != null) {
            profDao.getCollectionById(split.collectionId)?.let { col ->
                profDao.upsertCollection(col.copy(approvedExpenseAmount = col.approvedExpenseAmount.add(approveAmount)))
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
            approvedAmount = approveAmount,
            currencyCode = expense.currencyCode,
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
                    settledAmount = approveAmount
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "REIMBURSEMENT",
            mapOf(
                "companyId" to companyId,
                "personalWalletId" to personalWalletId,
                "amount" to amount,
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
            setOf(TransactionType.REIMBURSEMENT), amount, cleanCur, dateEpochMs, companyId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val personalWallet = getWalletDescriptor(personalWalletId)

        val currentReceivable = postingService.getAccountBalance(
            AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, company.ownerId, cleanCur
        )
        if (amount > currentReceivable) {
            throw AccountingException("مبلغ الاسترداد ($amount) يتجاوز المستحقات القائمة لدى الشركة ($currentReceivable)")
        }

        val custodyWallet = fromCompanyCustodyWalletId?.let { getWalletDescriptor(it) }
        if (custodyWallet != null && custodySourceType != null) {
            val availCustody = postingService.getWalletSourceBalance(
                company.ownerId, custodySourceType, cleanCur, custodyWallet.walletId
            )
            if (availCustody < amount) {
                throw AccountingException("رصيد عهدة الشركة المتاح ($availCustody) غير كافٍ للاسترداد ($amount)")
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
                money = Money(amount, cleanCur),
                fromCompanyCustodyWallet = custodyWallet,
                custodySourceType = custodySourceType
            )
        )
        val tx = commitJournalAtomic(draft, companyId, PERSONAL_OWNER_ID, personalWalletId, amount = amount, currencyCode = cleanCur, docPrefix = "RMB")

        val settlement = SettlementEntity(
            transactionId = tx.id,
            companyId = companyId,
            accountantName = company.primaryAccountantName,
            settlementType = SettlementType.PERSONAL_REIMBURSEMENT,
            fundingSourceType = FundingSourceType.PERSONAL_CASH,
            approvedAmount = amount,
            currencyCode = cleanCur,
            notes = description,
            approvalDateEpochMs = dateEpochMs
        )
        profDao.insertSettlement(settlement)

        val settlementItems = mutableListOf<SettlementItemEntity>()
        val autoApprovalAllocs = mutableListOf<TransactionAllocationEntity>()
        var remainingReimb = amount
        val reimbursableSplits = profDao.getCompanyExpenseSplitsForCurrency(companyId, cleanCur)
            .filter { it.sourceType == FundingSourceType.PERSONAL_CASH && it.remainingToReimburse > BigDecimal.ZERO }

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
                autoApprovalAllocs += TransactionAllocationEntity(
                    transactionId = tx.id,
                    allocationKind = "REIMBURSEMENT_AUTO_APPROVAL",
                    referenceId = sp.id,
                    amount = autoApprove
                )
            }
            settlementItems += SettlementItemEntity(
                settlementId = settlement.id,
                expenseSplitId = sp.id,
                settledAmount = take
            )
            remainingReimb = remainingReimb.subtract(take)
        }

        if (custodyWallet != null && custodySourceType != null) {
            when (custodySourceType) {
                FundingSourceType.COMPANY_ADVANCE -> {
                    val allocs = postingService.allocateCompanyAdvances(companyId, custodyWallet.walletId, cleanCur, amount)
                    for (a in allocs) {
                        val adv = profDao.getAdvanceById(a.itemId)!!
                        profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.COMPANY_ADVANCE, adv.id, custodyWallet.walletId, cleanCur, a.allocatedAmount
                        )
                        settlementItems += SettlementItemEntity(settlementId = settlement.id, advanceId = adv.id, settledAmount = a.allocatedAmount)
                    }
                }
                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val allocs = postingService.allocateCompanyCollections(companyId, custodyWallet.walletId, cleanCur, amount)
                    for (a in allocs) {
                        val col = profDao.getCollectionById(a.itemId)!!
                        profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.CUSTOMER_COLLECTION, col.id, custodyWallet.walletId, cleanCur, a.allocatedAmount
                        )
                        settlementItems += SettlementItemEntity(settlementId = settlement.id, collectionId = col.id, settledAmount = a.allocatedAmount)
                    }
                }
                else -> Unit
            }
        }
        if (settlementItems.isNotEmpty()) {
            profDao.insertSettlementItems(settlementItems)
        }
        if (autoApprovalAllocs.isNotEmpty()) {
            ledgerDao.insertTransactionAllocations(autoApprovalAllocs)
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "CASH_HANDOVER",
            mapOf(
                "companyId" to companyId,
                "walletId" to walletId,
                "sourceType" to sourceType,
                "amount" to amount,
                "currency" to cleanCur,
                "accountantName" to accountantName,
                "paymentMethod" to paymentMethod,
                "manualAllocations" to manualAllocations?.map { mapOf("itemId" to it.itemId, "amount" to it.allocatedAmount) },
                "proofReference" to proofReference,
                "notes" to notes,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "CASH_HANDOVER", fp,
            setOf(TransactionType.CASH_HANDOVER, TransactionType.ADVANCE_RETURN), amount, cleanCur, dateEpochMs, companyId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val wallet = getWalletDescriptor(walletId)

        val availWalletSource = postingService.getWalletSourceBalance(company.ownerId, sourceType, cleanCur, walletId)
        if (availWalletSource < amount) {
            throw AccountingException("النقد المتاح من ${sourceType.labelAr} في المحفظة ($availWalletSource) غير كافٍ لتسليم ($amount)")
        }

        val resolvedAllocations: List<AllocationEngine.ProposedAllocation> = when (sourceType) {
            FundingSourceType.CUSTOMER_COLLECTION -> {
                if (manualAllocations != null) {
                    val walletAllocs = profDao.getCustodyWalletAllocationsForWallet(companyId, walletId, FundingSourceType.CUSTOMER_COLLECTION, cleanCur)
                        .associate { it.sourceRecordId to it.remainingAmount }
                    AllocationEngine.validateManualAllocations(amount, manualAllocations, walletAllocs)
                    manualAllocations
                } else {
                    postingService.allocateCompanyCollections(companyId, walletId, cleanCur, amount)
                }
            }
            FundingSourceType.COMPANY_ADVANCE -> {
                if (manualAllocations != null) {
                    val walletAllocs = profDao.getCustodyWalletAllocationsForWallet(companyId, walletId, FundingSourceType.COMPANY_ADVANCE, cleanCur)
                        .associate { it.sourceRecordId to it.remainingAmount }
                    AllocationEngine.validateManualAllocations(amount, manualAllocations, walletAllocs)
                    manualAllocations
                } else {
                    postingService.allocateCompanyAdvances(companyId, walletId, cleanCur, amount)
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
                money = Money(amount, cleanCur)
            )
        )
        val tx = commitJournalAtomic(draft, companyId, company.ownerId, walletId, amount = amount, currencyCode = cleanCur, docPrefix = "HND")

        val handover = HandoverEntity(
            transactionId = tx.id,
            companyId = companyId,
            accountantName = accountantName.ifBlank { company.primaryAccountantName.ifBlank { "المحاسب" } },
            sourceType = sourceType,
            walletId = walletId,
            amount = amount,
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
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "CUSTOMER_REFUND",
            mapOf(
                "companyId" to companyId,
                "collectionId" to collectionId,
                "walletId" to walletId,
                "amount" to amount,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        val colForKeyCheck = profDao.getCollectionById(collectionId)
        resolveIdempotentTransaction(
            idempotencyKey, "CUSTOMER_REFUND", fp,
            setOf(TransactionType.CUSTOMER_REFUND), amount, colForKeyCheck?.currencyCode ?: "", dateEpochMs, companyId
        )?.let { return@runAtomicWrite it }

        if (amount <= BigDecimal.ZERO) throw AccountingException("مبلغ الرد للزبون يجب أن يكون أكبر من صفر")
        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val col = colForKeyCheck ?: throw AccountingException("عملية القبض غير موجودة")

        if (col.companyId != companyId) {
            throw AccountingException("عملية القبض المحددة تابعة لشركة أخرى — يمنع الرد عبر شركة مختلفة")
        }
        val colTx = ledgerDao.getTransactionById(col.transactionId)
        if (colTx != null && colTx.status == TransactionStatus.REVERSED) {
            throw AccountingException("عملية القبض الأصلية معكوسة بالفعل — لا يمكن رد مبلغ منها")
        }
        if (amount > col.remainingCash) {
            throw AccountingException("مبلغ الرد ($amount) يتجاوز المتبقي نقداً من عملية القبض (${col.remainingCash})")
        }

        val wallet = getWalletDescriptor(walletId)
        val availWalletCol = postingService.getWalletSourceBalance(
            company.ownerId, FundingSourceType.CUSTOMER_COLLECTION, col.currencyCode, walletId
        )
        if (availWalletCol < amount) {
            throw AccountingException("رصيد مقبوضات الزبائن في المحفظة المختارة ($availWalletCol ${col.currencyCode}) غير كافٍ للرد ($amount)")
        }
        // FIX 22: Verify exact wallet-level allocation for this collection inside walletId
        val walletAlloc = profDao.getCustodyWalletAllocation(FundingSourceType.CUSTOMER_COLLECTION, col.id, walletId, col.currencyCode)
        if (walletAlloc == null || walletAlloc.remainingAmount < amount) {
            throw AccountingException(
                "رصيد هذه المقبوضة داخل المحفظة المختارة (${walletAlloc?.remainingAmount ?: BigDecimal.ZERO} ${col.currencyCode}) غير كافٍ للرد ($amount) — قم بالتحويل بين المحافظ أولاً"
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
                money = Money(amount, col.currencyCode)
            )
        )
        val tx = commitJournalAtomic(
            draft, companyId, company.ownerId, walletId,
            customerId = col.customerId, amount = amount, currencyCode = col.currencyCode, docPrefix = "RFD"
        )
        profDao.upsertCollection(col.copy(refundedAmount = col.refundedAmount.add(amount)))
        postingService.debitCustodyWalletAllocation(
            FundingSourceType.CUSTOMER_COLLECTION, col.id, walletId, col.currencyCode, amount
        )
        ledgerDao.insertTransactionAllocations(
            listOf(
                TransactionAllocationEntity(
                    transactionId = tx.id,
                    allocationKind = "CUSTOMER_REFUND",
                    collectionId = col.id,
                    referenceId = walletId,
                    amount = amount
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
        val cleanCur = currencyCode.trim().uppercase()
        val opType = if (isBonus) "BONUS" else "SALARY"
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            opType,
            mapOf(
                "personalWalletId" to personalWalletId,
                "amount" to amount,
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
            amount, cleanCur, dateEpochMs, fromCompanyId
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
            if (avail < amount) throw AccountingException("رصيد عهدة الشركة المتاح ($avail) غير كافٍ لصرف الراتب ($amount)")
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.Salary(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { if (isBonus) "مكافأة" else "استلام راتب" },
                personalWallet = personalWallet,
                money = Money(amount, cleanCur),
                isBonus = isBonus,
                fromCompanyOwnerId = compOwnerId,
                fromCompanyWallet = compWallet,
                fromCompanySourceType = fromCompanySourceType
            )
        )
        val tx = commitJournalAtomic(draft, fromCompanyId, PERSONAL_OWNER_ID, personalWalletId, amount = amount, currencyCode = cleanCur, docPrefix = if (isBonus) "BNS" else "SAL")

        if (!fromCompanyId.isNullOrBlank() && fromCompanySourceType != null && compWallet != null) {
            val custodyAllocs = mutableListOf<TransactionAllocationEntity>()
            when (fromCompanySourceType) {
                FundingSourceType.COMPANY_ADVANCE -> {
                    val allocs = postingService.allocateCompanyAdvances(fromCompanyId, compWallet.walletId, cleanCur, amount)
                    for (a in allocs) {
                        val adv = profDao.getAdvanceById(a.itemId)!!
                        profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.COMPANY_ADVANCE, adv.id, compWallet.walletId, cleanCur, a.allocatedAmount
                        )
                        custodyAllocs += TransactionAllocationEntity(
                            transactionId = tx.id,
                            allocationKind = "CUSTODY_SALARY",
                            advanceId = adv.id,
                            referenceId = compWallet.walletId,
                            amount = a.allocatedAmount
                        )
                    }
                }
                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val allocs = postingService.allocateCompanyCollections(fromCompanyId, compWallet.walletId, cleanCur, amount)
                    for (a in allocs) {
                        val col = profDao.getCollectionById(a.itemId)!!
                        profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                        postingService.debitCustodyWalletAllocation(
                            FundingSourceType.CUSTOMER_COLLECTION, col.id, compWallet.walletId, cleanCur, a.allocatedAmount
                        )
                        custodyAllocs += TransactionAllocationEntity(
                            transactionId = tx.id,
                            allocationKind = "CUSTODY_SALARY",
                            collectionId = col.id,
                            referenceId = compWallet.walletId,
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "PERSONAL_INCOME",
            mapOf(
                "walletId" to walletId,
                "amount" to amount,
                "currency" to cleanCur,
                "categoryId" to categoryId,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "PERSONAL_INCOME", fp,
            setOf(TransactionType.PERSONAL_INCOME), amount, cleanCur, dateEpochMs, null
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
                money = Money(amount, cleanCur)
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, walletId, categoryId = categoryId, amount = amount, currencyCode = cleanCur, docPrefix = "INC")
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "PERSONAL_EXPENSE",
            mapOf(
                "walletId" to walletId,
                "amount" to amount,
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
            setOf(TransactionType.PERSONAL_EXPENSE), amount, cleanCur, dateEpochMs, null
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(walletId)

        val avail = postingService.getWalletSourceBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, cleanCur, walletId)
        if (avail < amount) {
            throw AccountingException("النقد الشخصي المتاح في المحفظة ($avail) غير كافٍ لمبلغ المصروف ($amount)")
        }

        postingService.enforceOrReleasePersonalSavings(
            currencyCode = cleanCur,
            outflowAmount = amount,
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
                money = Money(amount, cleanCur)
            )
        )
        val tx = commitJournalAtomic(
            draft, null, PERSONAL_OWNER_ID, walletId,
            categoryId = categoryId, projectId = projectId?.takeIf { it.isNotBlank() },
            amount = amount, currencyCode = cleanCur, attachmentUri = attachmentUri, docPrefix = "PEX"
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
        val cleanCur = currencyCode.trim().uppercase()
        val resolvedCompanyId = if (ownerId == PERSONAL_OWNER_ID) {
            null
        } else {
            companyId?.takeIf { it.isNotBlank() }
                ?: adminDao.getAllCompanies().firstOrNull { it.ownerId == ownerId }?.id
                ?: throw AccountingException("تعذر تحديد الشركة المرتبطة بالتحويل بين المحافظ")
        }
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "WALLET_TRANSFER",
            mapOf(
                "ownerId" to ownerId,
                "companyId" to resolvedCompanyId,
                "fundingSourceType" to fundingSourceType,
                "fromWalletId" to fromWalletId,
                "toWalletId" to toWalletId,
                "amount" to amount,
                "currency" to cleanCur,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "WALLET_TRANSFER", fp,
            setOf(TransactionType.WALLET_TRANSFER), amount, cleanCur, dateEpochMs, resolvedCompanyId
        )?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, resolvedCompanyId)
        val fromW = getWalletDescriptor(fromWalletId)
        val toW = getWalletDescriptor(toWalletId)

        val avail = postingService.getWalletSourceBalance(ownerId, fundingSourceType, cleanCur, fromWalletId)
        if (avail < amount) {
            throw AccountingException("الرصيد المتاح للتحويل في المحفظة المرسلة ($avail) غير كافٍ")
        }

        // FIX 22: Pre-allocate exact company custody source records inside fromWalletId BEFORE committing transfer
        val custodyTransferAllocs: List<AllocationEngine.ProposedAllocation> = if (resolvedCompanyId != null) {
            when (fundingSourceType) {
                FundingSourceType.COMPANY_ADVANCE ->
                    postingService.allocateCompanyAdvances(resolvedCompanyId, fromWalletId, cleanCur, amount)
                FundingSourceType.CUSTOMER_COLLECTION ->
                    postingService.allocateCompanyCollections(resolvedCompanyId, fromWalletId, cleanCur, amount)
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
                money = Money(amount, cleanCur)
            )
        )
        val tx = commitJournalAtomic(
            draft, resolvedCompanyId, ownerId, fromWalletId,
            destinationWalletId = toWalletId, amount = amount, currencyCode = cleanCur, docPrefix = "TRF"
        )

        // Move exact CustodySourceWalletAllocationEntity balances from fromWalletId -> toWalletId (FIX 22)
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
                txAllocEntities += TransactionAllocationEntity(
                    transactionId = tx.id,
                    allocationKind = "WALLET_TRANSFER_CUSTODY",
                    advanceId = if (fundingSourceType == FundingSourceType.COMPANY_ADVANCE) alloc.itemId else null,
                    collectionId = if (fundingSourceType == FundingSourceType.CUSTOMER_COLLECTION) alloc.itemId else null,
                    referenceId = "$fromWalletId->$toWalletId",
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
        val cleanSoldCur = soldCurrency.trim().uppercase()
        val cleanBoughtCur = boughtCurrency.trim().uppercase()
        val cleanFuncCur = functionalCurrency.trim().uppercase()

        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "FX_EXCHANGE",
            mapOf(
                "ownerId" to ownerId,
                "fromWalletId" to fromWalletId,
                "toWalletId" to toWalletId,
                "soldAmount" to soldAmount,
                "soldCurrency" to cleanSoldCur,
                "boughtAmount" to boughtAmount,
                "boughtCurrency" to cleanBoughtCur,
                "commissionInSold" to commissionInSold,
                "functionalCurrency" to cleanFuncCur,
                "functionalValue" to functionalValue,
                "isBuy" to isBuy,
                "description" to description,
                "dateEpochMs" to dateEpochMs
            )
        )
        resolveIdempotentTransaction(
            idempotencyKey, "FX_EXCHANGE", fp,
            setOf(TransactionType.FX_BUY, TransactionType.FX_SELL), soldAmount, cleanSoldCur, dateEpochMs, null
        )?.let { return it }

        if (cleanSoldCur == cleanBoughtCur) throw AccountingException("لا يمكن إجراء صرافة بين نفس العملة ($cleanSoldCur)")
        if (soldAmount <= BigDecimal.ZERO || boughtAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ البيع ومبلغ الشراء يجب أن يكونا أكبر من صفر")
        if (commissionInSold < BigDecimal.ZERO) throw AccountingException("عمولة الصرافة لا يمكن أن تكون سالبة")

        // FIX 38: Resolve companyId & guard company custody FX cleanly so operational mirrors never diverge!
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
        val totalOut = soldAmount.add(commissionInSold)
        val srcType = FundingSourceType.PERSONAL_CASH

        val avail = postingService.getWalletSourceBalance(ownerId, srcType, cleanSoldCur, fromWalletId)
        if (avail < totalOut) throw AccountingException("الرصيد المتاح بعملة $cleanSoldCur ($avail) غير كافٍ لإتمام الصرافة ($totalOut)")

        postingService.enforceOrReleasePersonalSavings(
            currencyCode = cleanSoldCur,
            outflowAmount = totalOut,
            allowAutoReleaseSavings = allowAutoReleaseSavings,
            reason = "صرافة $soldAmount $cleanSoldCur -> $boughtAmount $cleanBoughtCur"
        )

        val funcScale = postingService.resolveCurrencyScale(cleanFuncCur)
        var manualFunctionalProvenanceNote: String? = null

        // FIX 35, 36, 37: Historical FX rate resolution asOfEpochMs + validated manual functional value provenance
        val resolvedFunctionalVal = when {
            cleanSoldCur == cleanFuncCur -> IsoCurrencies.round(soldAmount, funcScale)
            cleanBoughtCur == cleanFuncCur -> IsoCurrencies.round(boughtAmount, funcScale)
            functionalValue != null -> {
                if (functionalValue <= BigDecimal.ZERO) {
                    throw AccountingException("القيمة الوظيفية اليدوية لعملية الصرافة يجب أن تكون موجبة")
                }
                if (cleanFuncCur.isBlank()) {
                    throw AccountingException("العملة الوظيفية مطلوبة عند إدخال قيمة وظيفية يدوية")
                }
                val roundedManual = IsoCurrencies.round(functionalValue, funcScale)
                val impliedManualRate = roundedManual.divide(soldAmount, Money.MONEY_MATH_CONTEXT).stripTrailingZeros().toPlainString()
                manualFunctionalProvenanceNote = "قيمة وظيفية يدوية: $roundedManual $cleanFuncCur (سعر صرف مستنتج: 1 $cleanSoldCur = $impliedManualRate $cleanFuncCur بتاريخ ${transactionDateKey(dateEpochMs)})"
                roundedManual
            }
            else -> postingService.resolveFunctionalAmountOrNull(soldAmount, cleanSoldCur, cleanFuncCur, asOfEpochMs = dateEpochMs)
                ?: postingService.resolveFunctionalAmountOrNull(boughtAmount, cleanBoughtCur, cleanFuncCur, asOfEpochMs = dateEpochMs)
                ?: throw AccountingException(
                    "تعذر تحديد القيمة الوظيفية بعملة $cleanFuncCur لعملية الصرافة بتاريخ ${transactionDateKey(dateEpochMs)} — يرجى إدخال سعر صرف يدوي سارٍ في هذا التاريخ أو قبله لعملة $cleanSoldCur أو $cleanBoughtCur مقابل $cleanFuncCur"
                )
        }

        val commissionFunctionalVal = when {
            commissionInSold.compareTo(BigDecimal.ZERO) == 0 -> BigDecimal.ZERO
            cleanSoldCur == cleanFuncCur -> IsoCurrencies.round(commissionInSold, funcScale)
            else -> postingService.resolveFunctionalAmountOrNull(commissionInSold, cleanSoldCur, cleanFuncCur, asOfEpochMs = dateEpochMs)
                ?: IsoCurrencies.round(
                    resolvedFunctionalVal.multiply(commissionInSold).divide(soldAmount, Money.MONEY_MATH_CONTEXT),
                    funcScale
                )
        }

        val impliedRate = boughtAmount.divide(soldAmount, 6, RoundingMode.HALF_UP)
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.FxExchange(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "صرافة $soldAmount $cleanSoldCur -> $boughtAmount $cleanBoughtCur" },
                ownerId = ownerId,
                fromWallet = fromW,
                toWallet = toW,
                soldMoney = Money(soldAmount, cleanSoldCur),
                boughtMoney = Money(boughtAmount, cleanBoughtCur),
                commissionInSoldCurrency = commissionInSold,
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
            amount = soldAmount, currencyCode = cleanSoldCur,
            secondaryAmount = boughtAmount, secondaryCurrencyCode = cleanBoughtCur,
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "GOLD_PURCHASE",
            mapOf(
                "personalWalletId" to personalWalletId,
                "label" to label,
                "assetType" to assetType,
                "karat" to karat,
                "grossWeightGrams" to grossWeightGrams,
                "nonGoldWeightGrams" to nonGoldWeightGrams,
                "purchasePrice" to purchasePrice,
                "craftingFee" to craftingFee,
                "commission" to commission,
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

        if (karat <= BigDecimal.ZERO || karat > BigDecimal(24)) throw AccountingException("العيار يجب أن يكون بين 1 و 24")
        if (grossWeightGrams <= BigDecimal.ZERO) throw AccountingException("الوزن الإجمالي للذهب يجب أن يكون أكبر من صفر")
        if (nonGoldWeightGrams < BigDecimal.ZERO) throw AccountingException("وزن الإضافات غير الذهبية لا يمكن أن يكون سالباً")
        if (nonGoldWeightGrams >= grossWeightGrams) throw AccountingException("وزن الإضافات يجب أن يكون أقل من الوزن الإجمالي")
        if (purchasePrice <= BigDecimal.ZERO) throw AccountingException("سعر الشراء يجب أن يكون أكبر من صفر")
        if (craftingFee < BigDecimal.ZERO || commission < BigDecimal.ZERO) throw AccountingException("أجور المصنعية والعمولة لا يمكن أن تكون سالبة")

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(personalWalletId)
        val totalCost = purchasePrice.add(craftingFee).add(commission)

        val avail = postingService.getWalletSourceBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, cleanCur, personalWalletId)
        if (avail < totalCost) throw AccountingException("النقد الشخصي المتاح ($avail) غير كافٍ لشراء الذهب ($totalCost)")

        postingService.enforceOrReleasePersonalSavings(
            currencyCode = cleanCur,
            outflowAmount = totalCost,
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
                totalCost = Money(totalCost, cleanCur)
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = totalCost, currencyCode = cleanCur, docPrefix = "GLD")
        val lot = GoldLotEntity(
            transactionId = tx.id,
            label = label.ifBlank { "${assetType.labelAr} عيار $karat" },
            assetType = assetType,
            karat = karat,
            originalGrossWeightGrams = grossWeightGrams,
            remainingGrossWeightGrams = grossWeightGrams,
            nonGoldWeightGrams = nonGoldWeightGrams,
            remainingNonGoldWeightGrams = nonGoldWeightGrams,
            purchasePrice = purchasePrice,
            craftingFee = craftingFee,
            commission = commission,
            remainingBookCost = totalCost,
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
        val cleanProceedsCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "GOLD_SALE",
            mapOf(
                "personalWalletId" to personalWalletId,
                "sellGrossWeightGrams" to sellGrossWeightGrams,
                "saleProceeds" to saleProceeds,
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
        val proceedsScale = IsoCurrencies.resolveScale(cleanProceedsCur, currencyScales)

        val activeLots = personalDao.getAllGoldLots().filter { it.remainingGrossWeightGrams > BigDecimal.ZERO }
        val targetAcqCurrency = when {
            !acquisitionCurrencyCode.isNullOrBlank() -> acquisitionCurrencyCode.trim().uppercase()
            specificLotId != null -> activeLots.firstOrNull { it.id == specificLotId }?.currencyCode?.uppercase() ?: cleanProceedsCur
            else -> cleanProceedsCur
        }
        val candidateLots = activeLots.filter { it.currencyCode.equals(targetAcqCurrency, ignoreCase = true) }

        // FIX 35: Use historical exchange rate asOfEpochMs = dateEpochMs when converting cost basis to proceeds currency!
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
            saleProceeds = saleProceeds,
            method = method,
            specificLotId = specificLotId,
            currencyScales = currencyScales,
            proceedsCurrencyCode = cleanProceedsCur
        )

        // FIX 36 & FIX 39: Compute Total Converted Cost ONCE using proceeds currency precision,
        // pass it identically to AccountingEngine, and reconcile lot rounding remainder on the final lot!
        val totalConvertedCostInProceeds = if (fxRateFromCostToProceeds != null) {
            IsoCurrencies.round(result.totalCostBasis.multiply(fxRateFromCostToProceeds), proceedsScale)
        } else {
            IsoCurrencies.round(result.totalCostBasis, proceedsScale)
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.GoldSale(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = notes.ifBlank { "بيع ذهب (${sellGrossWeightGrams}غ)" },
                personalWallet = wallet,
                proceeds = Money(saleProceeds, cleanProceedsCur),
                costBasis = Money(result.totalCostBasis, targetAcqCurrency),
                fxRateFromCostToProceeds = fxRateFromCostToProceeds,
                proceedsCurrencyScale = proceedsScale,
                overrideConvertedCostInProceeds = totalConvertedCostInProceeds
            )
        )
        val tx = commitJournalAtomic(
            draft, null, PERSONAL_OWNER_ID, personalWalletId,
            amount = saleProceeds, currencyCode = cleanProceedsCur,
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
                saleProceeds.subtract(allocatedProceedsSoFar)
            } else {
                IsoCurrencies.round(
                    saleProceeds.multiply(alloc.soldGrossWeightGrams).divide(sellGrossWeightGrams, Money.MONEY_MATH_CONTEXT),
                    proceedsScale
                )
            }
            allocatedProceedsSoFar = allocatedProceedsSoFar.add(portionProceeds)

            val portionCostInProceeds = if (isLast) {
                totalConvertedCostInProceeds.subtract(allocatedConvertedCostSoFar)
            } else if (fxRateFromCostToProceeds != null) {
                IsoCurrencies.round(alloc.allocatedCostBasis.multiply(fxRateFromCostToProceeds), proceedsScale)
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

        // Exact Gold Rounding Reconciliation Invariant Verification (FIX 39)
        val sumProceeds = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.saleProceeds) }
        val sumProfit = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.realizedProfitLoss) }
        val expectedProfit = saleProceeds.subtract(totalConvertedCostInProceeds)
        if (sumProceeds.compareTo(saleProceeds) != 0 ||
            allocatedConvertedCostSoFar.compareTo(totalConvertedCostInProceeds) != 0 ||
            sumProfit.compareTo(expectedProfit) != 0
        ) {
            throw AccountingException(
                "فشل تطابق تقريب بيع الذهب: العائد ($sumProceeds vs $saleProceeds)، التكلفة المحولة ($allocatedConvertedCostSoFar vs $totalConvertedCostInProceeds)، الربح ($sumProfit vs $expectedProfit)"
            )
        }

        personalDao.insertGoldDisposals(disposals)
        val finalResult = result.copy(
            saleProceeds = saleProceeds,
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "CREATE_DEBT",
            mapOf(
                "direction" to direction,
                "counterpartyName" to counterpartyName,
                "counterpartyPhone" to counterpartyPhone,
                "personalWalletId" to personalWalletId,
                "amount" to amount,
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
        if (amount <= BigDecimal.ZERO) throw AccountingException("مبلغ الدين يجب أن يكون أكبر من صفر")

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
            if (avail < amount) throw AccountingException("النقد الشخصي المتاح ($avail) غير كافٍ للإقراض ($amount)")
            postingService.enforceOrReleasePersonalSavings(
                currencyCode = cleanCur,
                outflowAmount = amount,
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
                principal = Money(amount, cleanCur)
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = amount, currencyCode = cleanCur, docPrefix = "DBT")
        val legalDocNo = nextDocumentNumber("DEBT-${LocalDate.now().year}")
        val debt = DebtEntity(
            transactionId = tx.id,
            direction = direction,
            counterpartyName = counterpartyName.trim(),
            counterpartyPhone = ArabicTextUtils.normalizePhone(counterpartyPhone),
            originalAmount = amount,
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
        recordAudit("DEBT_CREATED", "Debt", debt.id, "تسجيل ${direction.labelAr} بمبلغ $amount $cleanCur — ${debt.counterpartyName} ($legalDocNo)")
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
        val fp = LedgerPostingService.computeCanonicalFingerprint(
            "DEBT_PAYMENT",
            mapOf(
                "debtId" to debtId,
                "personalWalletId" to personalWalletId,
                "principalAmount" to principalAmount,
                "interestOrFee" to interestOrFee,
                "note" to note,
                "dateEpochMs" to dateEpochMs
            )
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "DEBT_PAYMENT", fp)?.let { op ->
            val txId = postingService.requireResultTransactionId(op)
            return@runAtomicWrite personalDao.getDebtPaymentByTransactionId(txId)
                ?: throw AccountingException("سجل دفعة الدين السابقة للقيد ($txId) مفقود")
        }

        val debt = personalDao.getDebtById(debtId) ?: throw AccountingException("الدين غير موجود")
        if (debt.isReversed) throw AccountingException("لا يمكن تسجيل دفعة على دين معكوس")
        if (principalAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ السداد يجب أن يكون موجباً")
        if (interestOrFee < BigDecimal.ZERO) throw AccountingException("الرسوم أو الفائدة لا يمكن أن تكون سالبة")
        if (principalAmount > debt.remainingAmount) {
            throw AccountingException("يمنع السداد بأكثر من الرصيد المتبقي (${debt.remainingAmount})")
        }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(personalWalletId)
        val txType = if (debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE) {
            TransactionType.LOAN_RECEIVED_BACK
        } else {
            val totalOut = principalAmount.add(interestOrFee)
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
                principal = Money(principalAmount, debt.currencyCode),
                interestOrFee = interestOrFee
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = principalAmount, currencyCode = debt.currencyCode, docPrefix = "DPM")
        val newPaid = debt.paidAmount.add(principalAmount)
        val newStatus = if (newPaid >= debt.originalAmount) DebtStatus.PAID else DebtStatus.PARTIALLY_PAID
        personalDao.upsertDebt(debt.copy(paidAmount = newPaid, status = newStatus))
        val payment = DebtPaymentEntity(
            debtId = debt.id,
            transactionId = tx.id,
            principalPaid = principalAmount,
            interestOrFeePaid = interestOrFee,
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

        // Always rollback operational mirrors & custody wallet allocations atomically
        reversalService.rollbackOperationalMirrors(origTx)

        val revDraft = AccountingPostingRules.generateJournal(
            PostingCommand.Reversal(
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
        adjustmentSourceType: FundingSourceType = FundingSourceType.PERSONAL_CASH
    ): ReconciliationEntity = runAtomicWrite {
        val cleanCur = currencyCode.trim().uppercase()
        val variance = actualCountedBalance.subtract(bookBalance)
        var adjTxId: String? = null
        if (postAdjustmentNow && variance.compareTo(BigDecimal.ZERO) != 0) {
            val now = System.currentTimeMillis()
            val fy = postingService.requireOpenFiscalYear(now)
            postingService.requireDayNotClosed(now, null)
            val wallet = getWalletDescriptor(walletId)
            val draft = AccountingPostingRules.generateJournal(
                PostingCommand.ReconciliationAdjustment(
                    fiscalYearId = fy.id,
                    dateEpochMs = now,
                    description = "تسوية فرق جرد نقدي: $reason",
                    ownerId = adjustmentOwnerId,
                    wallet = wallet,
                    varianceAmount = variance,
                    currencyCode = cleanCur,
                    fundingSourceType = adjustmentSourceType
                )
            )
            val tx = commitJournalAtomic(draft, null, adjustmentOwnerId, walletId, amount = variance.abs(), currencyCode = cleanCur, docPrefix = "ADJ")
            adjTxId = tx.id
        }
        val rec = ReconciliationEntity(
            walletId = walletId,
            currencyCode = cleanCur,
            bookBalance = bookBalance,
            actualCountedBalance = actualCountedBalance,
            variance = variance,
            denominationsJson = denominationsJson,
            reason = reason,
            notes = notes,
            isSettled = variance.compareTo(BigDecimal.ZERO) == 0 || adjTxId != null,
            adjustmentTransactionId = adjTxId
        )
        closingDao.upsertReconciliation(rec)
        recordAudit("CASH_RECONCILIATION", "WALLET", walletId, "جرد محفظة ($cleanCur): الدفتري=$bookBalance الفعلي=$actualCountedBalance الفرق=$variance")
        rec
    }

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
            backupEngine.verifyBackupArchiveLocked(
                backupFile = File(backupRecord.filePath),
                recoveryPassphrase = recoveryPassphrase
            )

            activeDb.withTransaction {
                closingService.closeFiscalYear(
                    fiscalYearId = fiscalYearId,
                    preClosingBackupPath = backupRecord.filePath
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

    suspend fun closeFiscalYear(
        fiscalYearId: String,
        preClosingBackupPath: String
    ): YearClosingEntity = runAtomicWrite {
        closingService.closeFiscalYear(
            fiscalYearId = fiscalYearId,
            preClosingBackupPath = preClosingBackupPath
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

    suspend fun runIntegrityAudit(): FinancialIntegrityChecker.IntegrityReport =
        FinancialIntegrityChecker.runFullAudit(db, maintenanceCoordinator)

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
