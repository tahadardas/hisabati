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
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.money.ArabicTextUtils
import com.example.hesabati.core.money.IsoCurrencies
import com.example.hesabati.core.money.Money
import com.example.hesabati.core.smart.GoldValuationEngine
import kotlinx.coroutines.flow.Flow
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
    private val maintenanceCoordinator: DatabaseMaintenanceCoordinator? = null
) {

    private val adminDao = db.coreAdminDao()
    private val ledgerDao = db.ledgerDao()
    private val profDao = db.professionalDao()
    private val personalDao = db.personalWealthDao()
    private val closingDao = db.closingReportingDao()

    private val postingService = LedgerPostingService(adminDao, ledgerDao, profDao, personalDao, closingDao)
    private val reversalService = ReversalRollbackService(ledgerDao, profDao, personalDao)
    private val closingService = ClosingService(db, adminDao, ledgerDao, profDao, closingDao, postingService)

    private suspend fun <T> runAtomicWrite(block: suspend () -> T): T {
        return if (maintenanceCoordinator != null) {
            maintenanceCoordinator.withExclusiveMaintenance {
                db.withTransaction { block() }
            }
        } else {
            db.withTransaction { block() }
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
        val existing = ledgerDao.findByIdempotencyKey(draft.idempotencyKey)
        if (existing != null) return existing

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
        val fp = LedgerPostingService.computeFingerprint("OPENING_BALANCE", ownerId, companyId, walletId, fundingSourceType, amount, cleanCur, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "OPENING_BALANCE", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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
            profDao.upsertAdvance(
                AdvanceEntity(
                    internalNumber = nextDocumentNumber("ADV"),
                    transactionId = tx.id,
                    companyId = companyId,
                    walletId = walletId,
                    amount = amount,
                    currencyCode = cleanCur,
                    description = description,
                    receivedAtEpochMs = dateEpochMs
                )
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
        val fp = LedgerPostingService.computeFingerprint("COMPANY_ADVANCE", companyId, walletId, amount, cleanCur, dateEpochMs, description)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "COMPANY_ADVANCE", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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
        profDao.upsertAdvance(
            AdvanceEntity(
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
        val fp = LedgerPostingService.computeFingerprint("CUSTOMER_COLLECTION", companyId, customerId, customerNameFallback, walletId, amount, cleanCur, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "CUSTOMER_COLLECTION", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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
        profDao.upsertCollection(
            CollectionEntity(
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
        val splitSig = splits.map {
            "${it.sourceType}:${it.walletId}:${it.ownerId}:${it.otherCompanyId}:${it.lenderSourceType}:${it.amount.stripTrailingZeros().toPlainString()}"
        }
        val fp = LedgerPostingService.computeFingerprint("COMPANY_EXPENSE", companyId, totalAmount, cleanCur, splitSig, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "COMPANY_EXPENSE", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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

                    // Deduct lender's operational custody mirror & record intercompany financing rows
                    when (split.lenderSourceType) {
                        FundingSourceType.COMPANY_ADVANCE -> {
                            val allocs = postingService.allocateCompanyAdvances(lenderCompany.id, split.walletId, cleanCur, split.amount, split.advanceId)
                            for (a in allocs) {
                                val adv = profDao.getAdvanceById(a.itemId)!!
                                profDao.upsertAdvance(adv.copy(spentAmount = adv.spentAmount.add(a.allocatedAmount)))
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
        val fp = LedgerPostingService.computeFingerprint("APPROVE_INTERCOMPANY", financingId, approveAmount, accountantName, externalEntryNumber)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "APPROVE_INTERCOMPANY", fp)?.let { op ->
            return@runAtomicWrite profDao.getSettlementById(op.resultEntityId)!!
        }

        val financing = profDao.getIntercompanyFinancingById(financingId)
            ?: throw AccountingException("سجل التمويل بين الشركات غير موجود")
        if (financing.isReversed) throw AccountingException("هذا التمويل معكوس بالفعل")
        if (approveAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ الاعتماد يجب أن يكون موجباً")
        if (approveAmount > financing.remainingToApprove) {
            throw AccountingException("المبلغ المطلوب اعتماده ($approveAmount) يتجاوز المتبقي للاعتماد (${financing.remainingToApprove})")
        }
        postingService.requireOpenFiscalYear(approvalDateEpochMs)
        postingService.requireDayNotClosed(approvalDateEpochMs, financing.borrowerCompanyId)

        profDao.upsertIntercompanyFinancing(financing.copy(approvedAmount = financing.approvedAmount.add(approveAmount)))
        financing.expenseSplitId?.let { spId ->
            profDao.getExpenseSplitById(spId)?.let { sp ->
                val addAmt = approveAmount.min(sp.pendingApprovalAmount)
                if (addAmt > BigDecimal.ZERO) {
                    profDao.updateExpenseFundingSplit(sp.copy(approvedAmount = sp.approvedAmount.add(addAmt)))
                    profDao.getCompanyExpenseById(sp.companyExpenseId)?.let { exp ->
                        profDao.upsertCompanyExpense(exp.copy(approvedAmount = exp.approvedAmount.add(addAmt)))
                    }
                }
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
            approvalDateEpochMs = approvalDateEpochMs
        )
        profDao.insertSettlement(settlement)
        recordAudit("APPROVE_INTERCOMPANY", "INTERCOMPANY_FINANCING", financingId, "اعتماد تمويل بين شركات بمبلغ $approveAmount ${financing.currencyCode}")
        postingService.recordOperationExecution(idempotencyKey, "APPROVE_INTERCOMPANY", fp, settlement.id, null)
        settlement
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
        val fp = LedgerPostingService.computeFingerprint(
            "SETTLE_INTERCOMPANY", financingId, debtorWalletId, creditorWalletId, debtorSourceType, creditorSourceType, amount, dateEpochMs
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "SETTLE_INTERCOMPANY", fp)?.let { op ->
            val existing = profDao.getSettlementsForFinancing(financingId).firstOrNull { it.id == op.resultEntityId }
            if (existing != null) return@runAtomicWrite existing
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
        val resolvedCreditorSource = creditorSourceType ?: financing.sourceType
        if (resolvedCreditorSource != FundingSourceType.COMPANY_ADVANCE && resolvedCreditorSource != FundingSourceType.CUSTOMER_COLLECTION) {
            throw AccountingException("مصدر استلام الشركة الدائنة يجب أن يكون سلفة أو مقبوضات زبائن")
        }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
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

        val borrowerComp = adminDao.getCompanyById(financing.borrowerCompanyId)
        val lenderComp = adminDao.getCompanyById(financing.lenderCompanyId)
        val desc = notes.ifBlank { "تسوية تمويل بين ${borrowerComp?.name ?: financing.borrowerCompanyId} و ${lenderComp?.name ?: financing.lenderCompanyId}" }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.IntercompanySettlement(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = desc,
                debtorCompanyOwnerId = financing.borrowerOwnerId,
                creditorCompanyOwnerId = financing.lenderOwnerId,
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

        // 1. Deduct debtor company's advance/collection mirror
        when (debtorSourceType) {
            FundingSourceType.COMPANY_ADVANCE -> {
                val allocs = postingService.allocateCompanyAdvances(financing.borrowerCompanyId, debtorWalletId, financing.currencyCode, amount)
                for (a in allocs) {
                    val adv = profDao.getAdvanceById(a.itemId)!!
                    profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                    txAllocs += TransactionAllocationEntity(
                        transactionId = tx.id,
                        allocationKind = "INTERCOMPANY_SETTLE_DEBTOR",
                        advanceId = adv.id,
                        referenceId = financing.id,
                        amount = a.allocatedAmount
                    )
                }
            }
            FundingSourceType.CUSTOMER_COLLECTION -> {
                val allocs = postingService.allocateCompanyCollections(financing.borrowerCompanyId, debtorWalletId, financing.currencyCode, amount)
                for (a in allocs) {
                    val col = profDao.getCollectionById(a.itemId)!!
                    profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                    txAllocs += TransactionAllocationEntity(
                        transactionId = tx.id,
                        allocationKind = "INTERCOMPANY_SETTLE_DEBTOR",
                        collectionId = col.id,
                        referenceId = financing.id,
                        amount = a.allocatedAmount
                    )
                }
            }
            else -> Unit
        }

        // 2. Restore creditor company's original advance/collection mirror so its remainingCash matches Ledger CASH
        if (resolvedCreditorSource == FundingSourceType.COMPANY_ADVANCE && financing.advanceId != null) {
            profDao.getAdvanceById(financing.advanceId)?.let { adv ->
                if (adv.spentAmount >= amount) {
                    profDao.upsertAdvance(adv.copy(spentAmount = adv.spentAmount.subtract(amount)))
                    txAllocs += TransactionAllocationEntity(
                        transactionId = tx.id,
                        allocationKind = "INTERCOMPANY_SETTLE_CREDITOR",
                        advanceId = adv.id,
                        referenceId = financing.id,
                        amount = amount
                    )
                }
            }
        } else if (resolvedCreditorSource == FundingSourceType.CUSTOMER_COLLECTION && financing.collectionId != null) {
            profDao.getCollectionById(financing.collectionId)?.let { col ->
                if (col.spentFromCollectionAmount >= amount) {
                    profDao.upsertCollection(col.copy(spentFromCollectionAmount = col.spentFromCollectionAmount.subtract(amount)))
                    txAllocs += TransactionAllocationEntity(
                        transactionId = tx.id,
                        allocationKind = "INTERCOMPANY_SETTLE_CREDITOR",
                        collectionId = col.id,
                        referenceId = financing.id,
                        amount = amount
                    )
                }
            }
        }

        if (txAllocs.isNotEmpty()) {
            ledgerDao.insertTransactionAllocations(txAllocs)
        }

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
        val fp = LedgerPostingService.computeFingerprint("SETTLE_EXPENSE_SPLIT", expenseSplitId, approveAmount, accountantName, externalEntryNumber)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "SETTLE_EXPENSE_SPLIT", fp)?.let { op ->
            return@runAtomicWrite profDao.getSettlementById(op.resultEntityId)!!
        }

        val split = profDao.getExpenseSplitById(expenseSplitId)
            ?: throw AccountingException("تخصيص المصروف غير موجود")
        val expense = profDao.getCompanyExpenseById(split.companyExpenseId)
            ?: throw AccountingException("سجل المصروف غير موجود")
        val company = adminDao.getCompanyById(expense.companyId)
            ?: throw AccountingException("الشركة غير موجودة")

        if (approveAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ الاعتماد يجب أن يكون أكبر من صفر")
        if (approveAmount > split.pendingApprovalAmount) {
            throw AccountingException("المبلغ المطلوب اعتماده ($approveAmount) يتجاوز الرصيد غير المعتمد (${split.pendingApprovalAmount}) — منع الاعتماد المزدوج")
        }

        // Settlement approval always posts into currently open fiscal year
        val fy = adminDao.getOpenFiscalYear() ?: throw AccountingException("لا توجد سنة مالية مفتوحة حالياً")
        val effectiveApprovalDate = approvalDateEpochMs.coerceIn(fy.startDateEpochMs, fy.endDateEpochMs)
        postingService.requireDayNotClosed(effectiveApprovalDate, company.id)

        val tx = if (split.sourceType == FundingSourceType.COMPANY_ADVANCE || split.sourceType == FundingSourceType.CUSTOMER_COLLECTION) {
            val draft = AccountingPostingRules.generateJournal(
                PostingCommand.SettlementApproval(
                    idempotencyKey = idempotencyKey,
                    fiscalYearId = fy.id,
                    dateEpochMs = effectiveApprovalDate,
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
            approvalDateEpochMs = effectiveApprovalDate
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
        val fp = LedgerPostingService.computeFingerprint(
            "REIMBURSEMENT", companyId, personalWalletId, amount, cleanCur, fromCompanyCustodyWalletId, custodySourceType, dateEpochMs
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "REIMBURSEMENT", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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
                        settlementItems += SettlementItemEntity(settlementId = settlement.id, advanceId = adv.id, settledAmount = a.allocatedAmount)
                    }
                }
                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val allocs = postingService.allocateCompanyCollections(companyId, custodyWallet.walletId, cleanCur, amount)
                    for (a in allocs) {
                        val col = profDao.getCollectionById(a.itemId)!!
                        profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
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
        val fp = LedgerPostingService.computeFingerprint("CASH_HANDOVER", companyId, walletId, sourceType, amount, cleanCur, accountantName, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "CASH_HANDOVER", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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
                    val cols = profDao.getCompanyCollectionsForCurrency(companyId, cleanCur)
                    AllocationEngine.validateManualAllocations(amount, manualAllocations, cols.associate { it.id to it.remainingCash })
                    manualAllocations
                } else {
                    postingService.allocateCompanyCollections(companyId, walletId, cleanCur, amount)
                }
            }
            FundingSourceType.COMPANY_ADVANCE -> {
                if (manualAllocations != null) {
                    val advs = profDao.getCompanyAdvancesForCurrency(companyId, cleanCur)
                    AllocationEngine.validateManualAllocations(amount, manualAllocations, advs.associate { it.id to it.remainingCash })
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
                allocEntities += HandoverAllocationEntity(handoverId = handover.id, collectionId = col.id, allocatedAmount = a.allocatedAmount)
            } else {
                val adv = profDao.getAdvanceById(a.itemId)!!
                profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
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
        val fp = LedgerPostingService.computeFingerprint("CUSTOMER_REFUND", companyId, collectionId, walletId, amount, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "CUSTOMER_REFUND", fp)?.let { op ->
            return@runAtomicWrite ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@runAtomicWrite it }

        if (amount <= BigDecimal.ZERO) throw AccountingException("مبلغ الرد للزبون يجب أن يكون أكبر من صفر")
        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val col = profDao.getCollectionById(collectionId) ?: throw AccountingException("عملية القبض غير موجودة")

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
        ledgerDao.insertTransactionAllocations(
            listOf(
                TransactionAllocationEntity(
                    transactionId = tx.id,
                    allocationKind = "CUSTOMER_REFUND",
                    collectionId = col.id,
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
        val fp = LedgerPostingService.computeFingerprint(
            opType, personalWalletId, amount, cleanCur, fromCompanyId, fromCompanyWalletId, fromCompanySourceType, dateEpochMs
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, opType, fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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
                        custodyAllocs += TransactionAllocationEntity(
                            transactionId = tx.id,
                            allocationKind = "CUSTODY_SALARY",
                            advanceId = adv.id,
                            amount = a.allocatedAmount
                        )
                    }
                }
                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val allocs = postingService.allocateCompanyCollections(fromCompanyId, compWallet.walletId, cleanCur, amount)
                    for (a in allocs) {
                        val col = profDao.getCollectionById(a.itemId)!!
                        profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                        custodyAllocs += TransactionAllocationEntity(
                            transactionId = tx.id,
                            allocationKind = "CUSTODY_SALARY",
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
        val cleanCur = currencyCode.trim().uppercase()
        val fp = LedgerPostingService.computeFingerprint("PERSONAL_INCOME", walletId, amount, cleanCur, categoryId, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "PERSONAL_INCOME", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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
        val fp = LedgerPostingService.computeFingerprint("PERSONAL_EXPENSE", walletId, amount, cleanCur, categoryId, projectId, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "PERSONAL_EXPENSE", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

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
        val fp = LedgerPostingService.computeFingerprint("WALLET_TRANSFER", ownerId, companyId, fundingSourceType, fromWalletId, toWalletId, amount, cleanCur, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "WALLET_TRANSFER", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, companyId)
        val fromW = getWalletDescriptor(fromWalletId)
        val toW = getWalletDescriptor(toWalletId)

        val avail = postingService.getWalletSourceBalance(ownerId, fundingSourceType, cleanCur, fromWalletId)
        if (avail < amount) {
            throw AccountingException("الرصيد المتاح للتحويل في المحفظة المرسلة ($avail) غير كافٍ")
        }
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
            draft, companyId, ownerId, fromWalletId,
            destinationWalletId = toWalletId, amount = amount, currencyCode = cleanCur, docPrefix = "TRF"
        )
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

        val fp = LedgerPostingService.computeFingerprint(
            "FX_EXCHANGE", ownerId, fromWalletId, toWalletId, soldAmount, cleanSoldCur, boughtAmount, cleanBoughtCur, commissionInSold, isBuy, dateEpochMs
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "FX_EXCHANGE", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

        if (cleanSoldCur == cleanBoughtCur) throw AccountingException("لا يمكن إجراء صرافة بين نفس العملة ($cleanSoldCur)")
        if (soldAmount <= BigDecimal.ZERO || boughtAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ البيع ومبلغ الشراء يجب أن يكونا أكبر من صفر")
        if (commissionInSold < BigDecimal.ZERO) throw AccountingException("عمولة الصرافة لا يمكن أن تكون سالبة")

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val fromW = getWalletDescriptor(fromWalletId)
        val toW = getWalletDescriptor(toWalletId)
        val totalOut = soldAmount.add(commissionInSold)
        val srcType = if (ownerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else FundingSourceType.COMPANY_ADVANCE

        val avail = postingService.getWalletSourceBalance(ownerId, srcType, cleanSoldCur, fromWalletId)
        if (avail < totalOut) throw AccountingException("الرصيد المتاح بعملة $cleanSoldCur ($avail) غير كافٍ لإتمام الصرافة ($totalOut)")

        if (ownerId == PERSONAL_OWNER_ID) {
            postingService.enforceOrReleasePersonalSavings(
                currencyCode = cleanSoldCur,
                outflowAmount = totalOut,
                allowAutoReleaseSavings = allowAutoReleaseSavings,
                reason = "صرافة $soldAmount $cleanSoldCur -> $boughtAmount $cleanBoughtCur"
            )
        }

        val resolvedFunctionalVal = when {
            cleanSoldCur == cleanFuncCur -> soldAmount
            cleanBoughtCur == cleanFuncCur -> boughtAmount
            functionalValue != null && functionalValue > BigDecimal.ZERO -> functionalValue
            else -> postingService.resolveFunctionalAmountOrNull(soldAmount, cleanSoldCur, cleanFuncCur)
                ?: postingService.resolveFunctionalAmountOrNull(boughtAmount, cleanBoughtCur, cleanFuncCur)
                ?: throw AccountingException(
                    "تعذر تحديد القيمة الوظيفية بعملة $cleanFuncCur لعملية الصرافة — يرجى إدخال سعر صرف يدوي لعملة $cleanSoldCur أو $cleanBoughtCur مقابل $cleanFuncCur"
                )
        }

        val commissionFunctionalVal = when {
            commissionInSold.compareTo(BigDecimal.ZERO) == 0 -> BigDecimal.ZERO
            cleanSoldCur == cleanFuncCur -> commissionInSold
            else -> postingService.resolveFunctionalAmountOrNull(commissionInSold, cleanSoldCur, cleanFuncCur)
                ?: resolvedFunctionalVal.multiply(commissionInSold).divide(soldAmount, 2, RoundingMode.HALF_UP)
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
                isBuy = isBuy
            )
        )
        val tx = commitJournalAtomic(
            draft, null, ownerId, fromWalletId,
            destinationWalletId = toWalletId,
            amount = soldAmount, currencyCode = cleanSoldCur,
            secondaryAmount = boughtAmount, secondaryCurrencyCode = cleanBoughtCur,
            exchangeRateUsed = impliedRate, docPrefix = "FX"
        )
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
        val fp = LedgerPostingService.computeFingerprint(
            "GOLD_PURCHASE", personalWalletId, assetType, karat, grossWeightGrams, nonGoldWeightGrams, purchasePrice, craftingFee, commission, cleanCur, dateEpochMs
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "GOLD_PURCHASE", fp)?.let { op ->
            return@runAtomicWrite personalDao.getGoldLotById(op.resultEntityId)!!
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
        val fp = LedgerPostingService.computeFingerprint(
            "GOLD_SALE", personalWalletId, sellGrossWeightGrams, saleProceeds, cleanProceedsCur, method, specificLotId, acquisitionCurrencyCode, manualFxRateToProceeds, dateEpochMs
        )
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "GOLD_SALE", fp)?.let { op ->
            val disposals = personalDao.getGoldDisposalsByTransactionId(op.transactionId ?: op.resultEntityId).filter { !it.isReversed }
            val totalCost = disposals.fold(BigDecimal.ZERO) { a, d -> a.add(d.allocatedCostBasis) }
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
                realizedProfitLoss = totalProfit
            )
        }

        val fy = postingService.requireOpenFiscalYear(dateEpochMs)
        postingService.requireDayNotClosed(dateEpochMs, null)
        val wallet = getWalletDescriptor(personalWalletId)

        val activeLots = personalDao.getAllGoldLots().filter { it.remainingGrossWeightGrams > BigDecimal.ZERO }
        val targetAcqCurrency = when {
            !acquisitionCurrencyCode.isNullOrBlank() -> acquisitionCurrencyCode.trim().uppercase()
            specificLotId != null -> activeLots.firstOrNull { it.id == specificLotId }?.currencyCode?.uppercase() ?: cleanProceedsCur
            else -> cleanProceedsCur
        }
        val candidateLots = activeLots.filter { it.currencyCode.equals(targetAcqCurrency, ignoreCase = true) }

        val fxRateFromCostToProceeds: BigDecimal? = if (!targetAcqCurrency.equals(cleanProceedsCur, ignoreCase = true)) {
            val resolved = manualFxRateToProceeds?.takeIf { it > BigDecimal.ZERO }
                ?: ExchangeRateResolver.resolveRate(targetAcqCurrency, cleanProceedsCur, adminDao.getAllExchangeRates())?.rate
                ?: throw AccountingException(
                    "بيع ذهب تم شراؤه بعملة $targetAcqCurrency مقابل عائد بعملة $cleanProceedsCur يتطلب سعر صرف يدوي موجب بين العملتين"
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
            specificLotId = specificLotId
        )

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.GoldSale(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = notes.ifBlank { "بيع ذهب (${sellGrossWeightGrams}غ)" },
                personalWallet = wallet,
                proceeds = Money(saleProceeds, cleanProceedsCur),
                costBasis = Money(result.totalCostBasis, targetAcqCurrency),
                fxRateFromCostToProceeds = fxRateFromCostToProceeds
            )
        )
        val tx = commitJournalAtomic(
            draft, null, PERSONAL_OWNER_ID, personalWalletId,
            amount = saleProceeds, currencyCode = cleanProceedsCur,
            exchangeRateUsed = fxRateFromCostToProceeds, docPrefix = "GLS"
        )

        val disposals = mutableListOf<GoldDisposalEntity>()
        var allocatedProceedsSoFar = BigDecimal.ZERO
        var totalCostInProceedsCur = BigDecimal.ZERO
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
            val portionProceeds = if (idx == result.allocations.lastIndex) {
                saleProceeds.subtract(allocatedProceedsSoFar)
            } else {
                saleProceeds.multiply(alloc.soldGrossWeightGrams)
                    .divide(sellGrossWeightGrams, 2, RoundingMode.HALF_UP)
            }
            allocatedProceedsSoFar = allocatedProceedsSoFar.add(portionProceeds)
            val portionCostInProceeds = if (fxRateFromCostToProceeds != null) {
                alloc.allocatedCostBasis.multiply(fxRateFromCostToProceeds).setScale(2, RoundingMode.HALF_UP)
            } else {
                alloc.allocatedCostBasis
            }
            totalCostInProceedsCur = totalCostInProceedsCur.add(portionCostInProceeds)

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
        personalDao.insertGoldDisposals(disposals)
        postingService.recordOperationExecution(idempotencyKey, "GOLD_SALE", fp, tx.id, tx.id)
        result.copy(realizedProfitLoss = saleProceeds.subtract(totalCostInProceedsCur))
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
        val fp = LedgerPostingService.computeFingerprint("CREATE_DEBT", direction, counterpartyName, personalWalletId, amount, cleanCur, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "CREATE_DEBT", fp)?.let { op ->
            return@runAtomicWrite personalDao.getDebtById(op.resultEntityId)!!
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
        val fp = LedgerPostingService.computeFingerprint("DEBT_PAYMENT", debtId, personalWalletId, principalAmount, interestOrFee, dateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "DEBT_PAYMENT", fp)?.let { op ->
            return@runAtomicWrite personalDao.getDebtPaymentByTransactionId(op.transactionId ?: "")!!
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

    suspend fun upsertSavingGoal(goal: SavingGoalEntity) = runAtomicWrite { personalDao.upsertSavingGoal(goal) }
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

    suspend fun reverseTransaction(
        originalTransactionId: String,
        reason: String,
        idempotencyKey: String = "REV_$originalTransactionId",
        reversalDateEpochMs: Long = System.currentTimeMillis(),
        cleanOperationalMirrors: Boolean = true
    ): FinancialTransactionEntity = runAtomicWrite {
        reverseTransactionInternal(originalTransactionId, reason, idempotencyKey, reversalDateEpochMs, cleanOperationalMirrors)
    }

    private suspend fun reverseTransactionInternal(
        originalTransactionId: String,
        reason: String,
        idempotencyKey: String,
        reversalDateEpochMs: Long,
        cleanOperationalMirrors: Boolean
    ): FinancialTransactionEntity {
        val fp = LedgerPostingService.computeFingerprint("REVERSAL", originalTransactionId, reason, reversalDateEpochMs)
        postingService.findOrValidateIdempotentOperation(idempotencyKey, "REVERSAL", fp)?.let { op ->
            return ledgerDao.getTransactionById(op.transactionId ?: op.resultEntityId)!!
        }
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return it }

        val origTx = ledgerDao.getTransactionById(originalTransactionId) ?: throw AccountingException("العملية غير موجودة")
        if (origTx.status == TransactionStatus.REVERSED) throw AccountingException("العملية معكوسة مسبقاً")
        if (origTx.transactionType == TransactionType.REVERSAL) throw AccountingException("لا يمكن عكس قيد عكسي")
        if (origTx.transactionType == TransactionType.YEAR_CLOSING) throw AccountingException("يمنع عكس قيد إغلاق السنة المالية")

        val fy = postingService.requireOpenFiscalYear(reversalDateEpochMs)
        postingService.requireDayNotClosed(reversalDateEpochMs, origTx.companyId)

        val origEntry = ledgerDao.getJournalEntryByTransactionId(origTx.id)
            ?: throw AccountingException("القيد المحاسبي الأصلي غير موجود")
        val origLines = ledgerDao.getLinesByEntryId(origEntry.id).map { it.toDraft() }

        if (cleanOperationalMirrors) {
            reversalService.rollbackOperationalMirrors(origTx)
        }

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
        // Guard: reversing an inflow whose cash was already spent cannot leave negative cash
        postingService.verifyPostReversalCashNonNegative(revDraft.lines)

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

        // Rollback mirrors + reverse original entry inside the SAME atomic transaction
        reversalService.rollbackOperationalMirrors(origTx)
        reverseTransactionInternal(
            originalTransactionId = origTx.id,
            reason = "تعديل حركة قبل إغلاق يوم $dateKey",
            idempotencyKey = "EDIT_REV_${origTx.id}_${UUID.randomUUID()}",
            reversalDateEpochMs = origTx.transactionDateEpochMs,
            cleanOperationalMirrors = false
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
        ).max(BigDecimal.ZERO)
        val colOpening = postingService.getOwnerSourceBalanceBefore(
            companyOwnerId, FundingSourceType.CUSTOMER_COLLECTION, currencyCode, dayStartEpochMs
        ).max(BigDecimal.ZERO)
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

    suspend fun closeFiscalYear(
        fiscalYearId: String,
        preClosingBackupPath: String,
        verifyBackupFileExists: Boolean = false
    ): YearClosingEntity = runAtomicWrite {
        closingService.closeFiscalYear(
            fiscalYearId = fiscalYearId,
            preClosingBackupPath = preClosingBackupPath,
            verifyBackupFileExists = verifyBackupFileExists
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
        FinancialIntegrityChecker.runFullAudit(db)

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
