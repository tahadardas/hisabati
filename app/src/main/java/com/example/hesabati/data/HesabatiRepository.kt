package com.example.hesabati.data

import androidx.room.withTransaction
import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.accounting.AccountingPostingRules
import com.example.hesabati.core.accounting.AllocationEngine
import com.example.hesabati.core.accounting.FundingSplit
import com.example.hesabati.core.accounting.JournalEntryDraft
import com.example.hesabati.core.accounting.JournalLineDraft
import com.example.hesabati.core.accounting.JournalValidator
import com.example.hesabati.core.accounting.LedgerBalanceCalculator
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
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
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
 * Unified Production Repository backed by Room + SQLCipher.
 * Guarantees atomic @Transaction commits, idempotency enforcement, fiscal year checks,
 * audit logging, and strict separation between Presentation and DAO layers.
 */
class HesabatiRepository(val db: HesabatiDatabase) {

    private val adminDao = db.coreAdminDao()
    private val ledgerDao = db.ledgerDao()
    private val profDao = db.professionalDao()
    private val personalDao = db.personalWealthDao()
    private val closingDao = db.closingReportingDao()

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

    // ======================== BOOTSTRAP REFERENCE DATA (NO FAKE TRANSACTIONS) ========================

    suspend fun ensureInitialized() {
        db.withTransaction {
            // 1. Personal Owner
            adminDao.insertOwner(
                OwnerEntity(id = PERSONAL_OWNER_ID, name = "الأموال الشخصية", ownerType = OwnerType.PERSONAL)
            )
            // 2. ISO 4217 Currencies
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
            // 3. Default Open Fiscal Year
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
            // 4. Default 16 Arabic Personal Expense Categories + Income Categories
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
    ): WalletEntity {
        require(name.isNotBlank()) { "اسم المحفظة مطلوب" }
        val cleanCurrency = defaultCurrency.trim().uppercase().ifBlank { "USD" }
        val wallet = WalletEntity(
            name = name.trim(),
            walletType = type,
            accessMode = accessMode,
            defaultCurrencyCode = cleanCurrency,
            notes = notes.trim()
        )
        db.withTransaction {
            adminDao.upsertWallet(wallet)
            for (ownerId in allowedOwnerIds.distinct()) {
                adminDao.insertWalletAllowedOwner(WalletAllowedOwnerEntity(wallet.id, ownerId))
            }
            recordAudit("CREATE_WALLET", "WALLET", wallet.id, "إنشاء محفظة: ${wallet.name} (${accessMode.labelAr})")
        }
        return wallet
    }

    suspend fun updateWalletAllowedOwners(walletId: String, ownerIds: List<String>) {
        db.withTransaction {
            adminDao.clearWalletAllowedOwners(walletId)
            for (ownerId in ownerIds.distinct()) {
                adminDao.insertWalletAllowedOwner(WalletAllowedOwnerEntity(walletId, ownerId))
            }
            recordAudit("UPDATE_WALLET_OWNERS", "WALLET", walletId, "تحديث الملاك المصرح لهم للمحفظة")
        }
    }

    /**
     * Allows changing a wallet's fixed currency ONLY if no posted journal lines exist on it yet.
     * Once a wallet has posted accounting entries, its currency is permanently locked.
     */
    suspend fun updateWalletCurrencyIfUnused(walletId: String, newCurrencyCode: String) {
        val cleanCur = newCurrencyCode.trim().uppercase()
        require(cleanCur.isNotBlank()) { "يرجى اختيار عملة صحيحة" }
        db.withTransaction {
            val wallet = adminDao.getWalletById(walletId) ?: throw AccountingException("المحفظة غير موجودة")
            if (wallet.defaultCurrencyCode.equals(cleanCur, ignoreCase = true)) return@withTransaction
            val hasEntries = ledgerDao.getAllPostedJournalLines().any { it.walletId == walletId }
            if (hasEntries) {
                throw AccountingException(
                    "لا يمكن تغيير عملة «${wallet.name}» من ${wallet.defaultCurrencyCode} إلى $cleanCur لوجود قيود مرحّلة عليها مسبقاً. أنشئ محفظة جديدة بعملة $cleanCur."
                )
            }
            adminDao.upsertWallet(wallet.copy(defaultCurrencyCode = cleanCur))
            recordAudit("UPDATE_WALLET_CURRENCY", "WALLET", walletId, "تغيير عملة ${wallet.name} من ${wallet.defaultCurrencyCode} إلى $cleanCur")
        }
    }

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
    ): CompanyEntity {
        require(name.isNotBlank()) { "اسم الشركة مطلوب" }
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
            baseCurrencyCode = baseCurrency,
            fiscalYearStartMonth = fiscalStartMonth,
            openingAdvanceBalance = openingAdvanceBalance,
            notes = notes.trim()
        )
        db.withTransaction {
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
        }
        // Post opening advance balance cleanly if specified — always using a wallet matching baseCurrency
        if (openingAdvanceBalance > BigDecimal.ZERO) {
            val resolvedWalletId = run {
                val candidate = openingWalletId?.takeIf { it.isNotBlank() }?.let { adminDao.getWalletById(it) }
                if (candidate != null && candidate.defaultCurrencyCode.equals(baseCurrency, ignoreCase = true)) {
                    candidate.id
                } else {
                    val matchingExisting = adminDao.observeActiveWallets().first()
                        .firstOrNull { it.defaultCurrencyCode.equals(baseCurrency, ignoreCase = true) }
                    if (matchingExisting != null) {
                        matchingExisting.id
                    } else {
                        createWallet(
                            name = "صندوق ${baseCurrency.uppercase()}",
                            type = WalletType.POCKET_CASH,
                            accessMode = WalletAccessMode.SHARED,
                            defaultCurrency = baseCurrency.uppercase(),
                            allowedOwnerIds = listOf(PERSONAL_OWNER_ID, ownerId)
                        ).id
                    }
                }
            }
            postOpeningBalance(
                ownerId = ownerId,
                companyId = companyId,
                walletId = resolvedWalletId,
                fundingSourceType = FundingSourceType.COMPANY_ADVANCE,
                amount = openingAdvanceBalance,
                currencyCode = baseCurrency,
                description = "رصيد سلفة افتتاحي لشركة ${company.name}",
                idempotencyKey = "OPEN_ADV_$companyId"
            )
        }
        return company
    }

    suspend fun addAccountant(companyId: String, name: String, phone: String, whatsapp: String, roleTitle: String = "محاسب") {
        require(name.isNotBlank()) { "اسم المحاسب مطلوب" }
        db.withTransaction {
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
    }

    suspend fun updateCompanyAccountant(
        companyId: String,
        accountantName: String,
        accountantWhatsapp: String
    ) = db.withTransaction {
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
    ) {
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
    ) {
        require(fromCurrency != toCurrency) { "العملتان متطابقتان" }
        require(rate > BigDecimal.ZERO) { "سعر الصرف يجب أن يكون موجباً" }
        db.withTransaction {
            adminDao.insertExchangeRate(
                ExchangeRateEntity(
                    fromCurrency = fromCurrency.uppercase(),
                    toCurrency = toCurrency.uppercase(),
                    rate = rate,
                    buyRate = buyRate,
                    sellRate = sellRate,
                    effectiveDateEpochMs = System.currentTimeMillis(),
                    sourceNote = sourceNote.trim()
                )
            )
            recordAudit("ADD_FX_RATE", "EXCHANGE_RATE", "$fromCurrency-$toCurrency", "تحديث سعر الصرف اليدوي: 1 $fromCurrency = $rate $toCurrency")
        }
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
    ): CustomerEntity {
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
        db.withTransaction {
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
        }
        return customer
    }

    // ======================== CORE LEDGER POSTING ENGINE ========================

    private suspend fun getWalletDescriptor(walletId: String): WalletDescriptor {
        val w = adminDao.getWalletById(walletId) ?: throw AccountingException("المحفظة غير موجودة")
        val allowed = adminDao.getAllowedOwnerIds(walletId).toSet()
        return WalletDescriptor(w.id, w.accessMode, allowed, w.defaultCurrencyCode, w.name)
    }

    private suspend fun requireOpenFiscalYear(txDateEpochMs: Long? = null): FiscalYearEntity {
        val openFy = adminDao.getOpenFiscalYear() ?: throw AccountingException("لا توجد سنة مالية مفتوحة حالياً")
        if (txDateEpochMs != null) {
            val closedYears = adminDao.observeFiscalYears()
            // Verify date is not inside a closed fiscal year
            val allYears = db.withTransaction {
                // Use current open FY; transactions dated before open FY start when prior year is closed are blocked
                openFy
            }
            if (txDateEpochMs < allYears.startDateEpochMs) {
                val priorClosed = closingDao.getYearClosingByFiscalYear("FY-${LocalDate.ofInstant(Instant.ofEpochMilli(txDateEpochMs), ZoneId.systemDefault()).year}")
                if (priorClosed != null) {
                    throw AccountingException("يمنع الترحيل المباشر داخل سنة مالية مغلقة")
                }
            }
        }
        return openFy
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
        docPrefix: String = "TX"
    ): FinancialTransactionEntity {
        // Idempotency guard: never double-post on double-tap!
        val existing = ledgerDao.findByIdempotencyKey(draft.idempotencyKey)
        if (existing != null) return existing

        // Strict single-currency wallet guard (reversals allowed on legacy entries)
        if (draft.transactionType != TransactionType.REVERSAL) {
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
            currencyCode = currencyCode,
            secondaryAmount = secondaryAmount,
            secondaryCurrencyCode = secondaryCurrencyCode,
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
            description = draft.description
        )
        val lineEntities = draft.lines.map { line ->
            // Ensure account record exists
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
                currencyCode = line.currencyCode,
                debit = line.debit,
                credit = line.credit,
                functionalCurrencyCode = line.functionalCurrencyCode,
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

    private suspend fun loadAllDraftLines(): List<JournalLineDraft> =
        ledgerDao.getAllPostedJournalLines().map { it.toDraft() }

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
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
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
                money = Money(amount, currencyCode)
            )
        )
        val tx = commitJournalAtomic(draft, companyId, ownerId, walletId, amount = amount, currencyCode = currencyCode, docPrefix = "OPN")
        if (companyId != null && fundingSourceType == FundingSourceType.COMPANY_ADVANCE) {
            profDao.upsertAdvance(
                AdvanceEntity(
                    internalNumber = nextDocumentNumber("ADV"),
                    transactionId = tx.id,
                    companyId = companyId,
                    walletId = walletId,
                    amount = amount,
                    currencyCode = currencyCode,
                    description = description,
                    receivedAtEpochMs = dateEpochMs
                )
            )
        }
        tx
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
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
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
                money = Money(amount, currencyCode)
            )
        )
        val tx = commitJournalAtomic(draft, companyId, company.ownerId, walletId, amount = amount, currencyCode = currencyCode, attachmentUri = attachmentUri, docPrefix = "ADV")
        profDao.upsertAdvance(
            AdvanceEntity(
                internalNumber = tx.documentNumber,
                transactionId = tx.id,
                companyId = companyId,
                walletId = walletId,
                amount = amount,
                currencyCode = currencyCode,
                deliveredBy = deliveredBy.trim(),
                companyVoucherNumber = voucherNumber.trim(),
                description = desc,
                receivedAtEpochMs = dateEpochMs,
                attachmentUri = attachmentUri
            )
        )
        tx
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
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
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
                money = Money(amount, currencyCode)
            )
        )
        val tx = commitJournalAtomic(
            draft, companyId, company.ownerId, walletId,
            customerId = customerId, amount = amount, currencyCode = currencyCode,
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
                currencyCode = currencyCode,
                walletId = walletId,
                paymentMethod = paymentMethod,
                receiptNumber = receiptNumber.ifBlank { tx.documentNumber },
                description = desc,
                attachmentUri = attachmentUri,
                collectedAtEpochMs = dateEpochMs
            )
        )
        tx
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
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val allLines = loadAllDraftLines()
        val walletsById = mutableMapOf<String, WalletDescriptor>()

        // Validate every funding split has sufficient cash in its exact owner+source+wallet
        for (split in splits) {
            val wd = walletsById.getOrPut(split.walletId) { getWalletDescriptor(split.walletId) }
            val requiredOwner = when (split.sourceType) {
                FundingSourceType.PERSONAL_CASH -> PERSONAL_OWNER_ID
                FundingSourceType.OTHER_COMPANY_EXCEPTION -> split.otherCompanyId ?: throw AccountingException("الشركة الممولة مطلوبة")
                else -> company.ownerId
            }
            val avail = LedgerBalanceCalculator.computeSourceCashBalance(
                ownerId = requiredOwner,
                sourceType = if (split.sourceType == FundingSourceType.OTHER_COMPANY_EXCEPTION) FundingSourceType.COMPANY_ADVANCE else split.sourceType,
                currencyCode = currencyCode,
                lines = allLines,
                walletId = wd.walletId
            )
            if (avail < split.amount) {
                throw AccountingException("رصيد مصدر التمويل (${split.sourceType.labelAr}) في المحفظة ($avail) غير كافٍ لمبلغ المصروف (${split.amount})")
            }
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.CompanyExpense(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "مصروف شركة: $expenseCategory" },
                companyOwnerId = company.ownerId,
                currencyCode = currencyCode,
                totalAmount = totalAmount,
                splits = splits,
                walletsById = walletsById
            )
        )
        val primaryWalletId = splits.first().walletId
        val tx = commitJournalAtomic(
            draft, companyId, company.ownerId, primaryWalletId,
            amount = totalAmount, currencyCode = currencyCode,
            attachmentUri = attachmentUri, docPrefix = "EXP"
        )

        val compExpense = CompanyExpenseEntity(
            transactionId = tx.id,
            companyId = companyId,
            expenseCategory = expenseCategory.ifBlank { "مصروف تشغيلي" },
            totalAmount = totalAmount,
            currencyCode = currencyCode,
            description = description.ifBlank { expenseCategory },
            voucherNumber = voucherNumber,
            attachmentUri = attachmentUri,
            expenseDateEpochMs = dateEpochMs
        )
        profDao.upsertCompanyExpense(compExpense)

        val splitEntities = mutableListOf<ExpenseFundingSplitEntity>()
        for (split in splits) {
            // Update Advance or Collection tracking cleanly (1-to-1 split per FIFO allocation to avoid drift on settlement/reversal)
            if (split.sourceType == FundingSourceType.COMPANY_ADVANCE) {
                val advances = profDao.getCompanyAdvancesForCurrency(companyId, currencyCode)
                if (split.advanceId != null) {
                    val adv = advances.firstOrNull { it.id == split.advanceId }
                        ?: throw AccountingException("السلفة المحددة غير موجودة")
                    if (adv.remainingCash < split.amount) throw AccountingException("المتبقي نقداً في السلفة غير كافٍ")
                    profDao.upsertAdvance(adv.copy(spentAmount = adv.spentAmount.add(split.amount)))
                    splitEntities += ExpenseFundingSplitEntity(
                        companyExpenseId = compExpense.id,
                        sourceType = split.sourceType,
                        walletId = split.walletId,
                        ownerId = split.ownerId,
                        advanceId = adv.id,
                        collectionId = null,
                        otherCompanyId = split.otherCompanyId,
                        amount = split.amount
                    )
                } else {
                    val allocs = AllocationEngine.proposeFifo(
                        split.amount,
                        advances.map { AllocationEngine.AllocatableItem(it.id, it.receivedAtEpochMs, it.remainingCash) }
                    )
                    for (a in allocs) {
                        val adv = advances.first { it.id == a.itemId }
                        profDao.upsertAdvance(adv.copy(spentAmount = adv.spentAmount.add(a.allocatedAmount)))
                        splitEntities += ExpenseFundingSplitEntity(
                            companyExpenseId = compExpense.id,
                            sourceType = split.sourceType,
                            walletId = split.walletId,
                            ownerId = split.ownerId,
                            advanceId = adv.id,
                            collectionId = null,
                            otherCompanyId = split.otherCompanyId,
                            amount = a.allocatedAmount
                        )
                    }
                }
            } else if (split.sourceType == FundingSourceType.CUSTOMER_COLLECTION) {
                val cols = profDao.getCompanyCollectionsForCurrency(companyId, currencyCode)
                if (split.collectionId != null) {
                    val col = cols.firstOrNull { it.id == split.collectionId }
                        ?: throw AccountingException("عملية القبض المحددة غير موجودة")
                    if (col.remainingCash < split.amount) throw AccountingException("المتبقي نقداً في المقبوضات غير كافٍ")
                    profDao.upsertCollection(col.copy(spentFromCollectionAmount = col.spentFromCollectionAmount.add(split.amount)))
                    splitEntities += ExpenseFundingSplitEntity(
                        companyExpenseId = compExpense.id,
                        sourceType = split.sourceType,
                        walletId = split.walletId,
                        ownerId = split.ownerId,
                        advanceId = null,
                        collectionId = col.id,
                        otherCompanyId = split.otherCompanyId,
                        amount = split.amount
                    )
                } else {
                    val allocs = AllocationEngine.proposeFifo(
                        split.amount,
                        cols.map { AllocationEngine.AllocatableItem(it.id, it.collectedAtEpochMs, it.remainingCash) }
                    )
                    for (a in allocs) {
                        val col = cols.first { it.id == a.itemId }
                        profDao.upsertCollection(col.copy(spentFromCollectionAmount = col.spentFromCollectionAmount.add(a.allocatedAmount)))
                        splitEntities += ExpenseFundingSplitEntity(
                            companyExpenseId = compExpense.id,
                            sourceType = split.sourceType,
                            walletId = split.walletId,
                            ownerId = split.ownerId,
                            advanceId = null,
                            collectionId = col.id,
                            otherCompanyId = split.otherCompanyId,
                            amount = a.allocatedAmount
                        )
                    }
                }
            } else {
                splitEntities += ExpenseFundingSplitEntity(
                    companyExpenseId = compExpense.id,
                    sourceType = split.sourceType,
                    walletId = split.walletId,
                    ownerId = split.ownerId,
                    advanceId = split.advanceId,
                    collectionId = split.collectionId,
                    otherCompanyId = split.otherCompanyId,
                    amount = split.amount
                )
            }
        }
        profDao.insertExpenseFundingSplits(splitEntities)
        tx
    }

    /**
     * Approves/Settles a Company Expense split (Advance or Collection funded).
     * NEVER deducts cash a second time! Prevents double-approval.
     * Works even for unsettled expenses from a prior closed fiscal year (posts settlement into current open FY).
     */
    suspend fun settleCompanyExpenseSplit(
        expenseSplitId: String,
        approveAmount: BigDecimal,
        accountantName: String,
        externalEntryNumber: String = "",
        notes: String = "",
        approvalDateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): SettlementEntity = db.withTransaction {
        val split = profDao.getExpenseSplitById(expenseSplitId)
            ?: throw AccountingException("تخصيص المصروف غير موجود")
        val expense = profDao.getCompanyExpenseById(split.companyExpenseId)
            ?: throw AccountingException("سجل المصروف غير موجود")
        val company = adminDao.getCompanyById(expense.companyId)
            ?: throw AccountingException("الشركة غير موجودة")

        if (approveAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ الاعتماد يجب أن يكون أكبر من صفر")
        if (approveAmount > split.pendingSettlementAmount) {
            throw AccountingException("المبلغ المطلوب اعتماده ($approveAmount) يتجاوز الرصيد غير المعتمد (${split.pendingSettlementAmount}) — منع الاعتماد المزدوج")
        }

        val fy = requireOpenFiscalYear() // Always posts settlement into currently open fiscal year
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

        // Update linked Advance or Collection approval total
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
            else -> SettlementType.PERSONAL_EXPENSE_APPROVAL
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
            approvalDateEpochMs = approvalDateEpochMs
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
        settlement
    }

    /**
     * Reimburses personally funded company expenses back to the user's personal wallet.
     * Never creates new personal income!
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
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val personalWallet = getWalletDescriptor(personalWalletId)
        val allLines = loadAllDraftLines()
        val currentReceivable = LedgerBalanceCalculator.computeAccountBalance(
            AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, company.ownerId, currencyCode, allLines
        )
        if (amount > currentReceivable) {
            throw AccountingException("مبلغ الاسترداد ($amount) يتجاوز المستحقات القائمة لدى الشركة ($currentReceivable)")
        }
        val custodyWallet = fromCompanyCustodyWalletId?.let { getWalletDescriptor(it) }
        if (custodyWallet != null && custodySourceType != null) {
            val availCustody = LedgerBalanceCalculator.computeSourceCashBalance(
                company.ownerId, custodySourceType, currencyCode, allLines, custodyWallet.walletId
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
                money = Money(amount, currencyCode),
                fromCompanyCustodyWallet = custodyWallet,
                custodySourceType = custodySourceType
            )
        )
        val tx = commitJournalAtomic(draft, companyId, PERSONAL_OWNER_ID, personalWalletId, amount = amount, currencyCode = currencyCode, docPrefix = "RMB")

        val settlement = SettlementEntity(
            transactionId = tx.id,
            companyId = companyId,
            accountantName = company.primaryAccountantName,
            settlementType = SettlementType.PERSONAL_REIMBURSEMENT,
            fundingSourceType = FundingSourceType.PERSONAL_CASH,
            approvedAmount = amount,
            currencyCode = currencyCode,
            notes = description,
            approvalDateEpochMs = dateEpochMs
        )
        profDao.insertSettlement(settlement)

        // Synchronize personally funded expense splits FIFO so reimbursed expenses clear from pending list
        val settlementItems = mutableListOf<SettlementItemEntity>()
        var remainingReimb = amount
        val pendingPersonalSplits = profDao.getCompanyExpenseSplitsForCurrency(companyId, currencyCode)
            .filter { it.sourceType == FundingSourceType.PERSONAL_CASH && it.pendingSettlementAmount > BigDecimal.ZERO }
        for (sp in pendingPersonalSplits) {
            if (remainingReimb <= BigDecimal.ZERO) break
            val take = remainingReimb.min(sp.pendingSettlementAmount)
            profDao.updateExpenseFundingSplit(sp.copy(reimbursedAmount = sp.reimbursedAmount.add(take)))
            profDao.getCompanyExpenseById(sp.companyExpenseId)?.let { exp ->
                profDao.upsertCompanyExpense(exp.copy(approvedAmount = exp.approvedAmount.add(take)))
            }
            settlementItems += SettlementItemEntity(
                settlementId = settlement.id,
                expenseSplitId = sp.id,
                settledAmount = take
            )
            remainingReimb = remainingReimb.subtract(take)
        }

        // If reimbursed directly from company custody in hand, also keep advance/collection mirror balances synced
        if (custodyWallet != null && custodySourceType != null) {
            when (custodySourceType) {
                FundingSourceType.COMPANY_ADVANCE -> {
                    val advs = profDao.getCompanyAdvancesForCurrency(companyId, currencyCode)
                    val allocs = AllocationEngine.proposeFifo(
                        amount, advs.map { AllocationEngine.AllocatableItem(it.id, it.receivedAtEpochMs, it.remainingCash) }
                    )
                    for (a in allocs) {
                        val adv = advs.first { it.id == a.itemId }
                        profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                        settlementItems += SettlementItemEntity(settlementId = settlement.id, advanceId = adv.id, settledAmount = a.allocatedAmount)
                    }
                }
                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val cols = profDao.getCompanyCollectionsForCurrency(companyId, currencyCode)
                    val allocs = AllocationEngine.proposeFifo(
                        amount, cols.map { AllocationEngine.AllocatableItem(it.id, it.collectedAtEpochMs, it.remainingCash) }
                    )
                    for (a in allocs) {
                        val col = cols.first { it.id == a.itemId }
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
        tx
    }

    /**
     * Handover cash to accountant (either from Customer Collections using FIFO/manual allocation, or Advance Return).
     * Strictly prevents handing over the same collection/advance funds twice!
     */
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
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val wallet = getWalletDescriptor(walletId)

        val allLines = loadAllDraftLines()
        val availWalletSource = LedgerBalanceCalculator.computeSourceCashBalance(
            company.ownerId, sourceType, currencyCode, allLines, walletId
        )
        if (availWalletSource < amount) {
            throw AccountingException("النقد المتاح من ${sourceType.labelAr} في المحفظة ($availWalletSource) غير كافٍ لتسليم ($amount)")
        }

        val resolvedAllocations: List<AllocationEngine.ProposedAllocation> = when (sourceType) {
            FundingSourceType.CUSTOMER_COLLECTION -> {
                val cols = profDao.getCompanyCollectionsForCurrency(companyId, currencyCode)
                if (manualAllocations != null) {
                    AllocationEngine.validateManualAllocations(
                        amount, manualAllocations, cols.associate { it.id to it.remainingCash }
                    )
                    manualAllocations
                } else {
                    AllocationEngine.proposeFifo(
                        amount, cols.map { AllocationEngine.AllocatableItem(it.id, it.collectedAtEpochMs, it.remainingCash) }
                    )
                }
            }
            FundingSourceType.COMPANY_ADVANCE -> {
                val advs = profDao.getCompanyAdvancesForCurrency(companyId, currencyCode)
                if (manualAllocations != null) {
                    AllocationEngine.validateManualAllocations(
                        amount, manualAllocations, advs.associate { it.id to it.remainingCash }
                    )
                    manualAllocations
                } else {
                    AllocationEngine.proposeFifo(
                        amount, advs.map { AllocationEngine.AllocatableItem(it.id, it.receivedAtEpochMs, it.remainingCash) }
                    )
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
                money = Money(amount, currencyCode)
            )
        )
        val tx = commitJournalAtomic(draft, companyId, company.ownerId, walletId, amount = amount, currencyCode = currencyCode, docPrefix = "HND")

        val handover = HandoverEntity(
            transactionId = tx.id,
            companyId = companyId,
            accountantName = accountantName.ifBlank { company.primaryAccountantName.ifBlank { "المحاسب" } },
            sourceType = sourceType,
            walletId = walletId,
            amount = amount,
            currencyCode = currencyCode,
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
        tx
    }

    suspend fun postCustomerRefund(
        companyId: String,
        collectionId: String,
        walletId: String,
        amount: BigDecimal,
        description: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val company = adminDao.getCompanyById(companyId) ?: throw AccountingException("الشركة غير موجودة")
        val col = profDao.getCollectionById(collectionId) ?: throw AccountingException("عملية القبض غير موجودة")
        if (amount > col.remainingCash) throw AccountingException("مبلغ الرد يتجاوز المتبقي نقداً من عملية القبض")
        val wallet = getWalletDescriptor(walletId)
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
        val tx = commitJournalAtomic(draft, companyId, company.ownerId, walletId, customerId = col.customerId, amount = amount, currencyCode = col.currencyCode, docPrefix = "RFD")
        profDao.upsertCollection(col.copy(refundedAmount = col.refundedAmount.add(amount)))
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
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val personalWallet = getWalletDescriptor(personalWalletId)
        var compOwnerId: String? = null
        var compWallet: WalletDescriptor? = null

        if (!fromCompanyId.isNullOrBlank()) {
            val comp = adminDao.getCompanyById(fromCompanyId) ?: throw AccountingException("الشركة غير موجودة")
            compOwnerId = comp.ownerId
            val cWalletId = fromCompanyWalletId ?: personalWalletId
            compWallet = getWalletDescriptor(cWalletId)
            val src = fromCompanySourceType ?: throw AccountingException("يرجى تحديد مصدر العهدة (سلفة أو مقبوضات)")
            val avail = LedgerBalanceCalculator.computeSourceCashBalance(comp.ownerId, src, currencyCode, loadAllDraftLines(), cWalletId)
            if (avail < amount) throw AccountingException("رصيد عهدة الشركة المتاح ($avail) غير كافٍ لصرف الراتب ($amount)")
        }

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.Salary(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { if (isBonus) "مكافأة" else "استلام راتب" },
                personalWallet = personalWallet,
                money = Money(amount, currencyCode),
                isBonus = isBonus,
                fromCompanyOwnerId = compOwnerId,
                fromCompanyWallet = compWallet,
                fromCompanySourceType = fromCompanySourceType
            )
        )
        val tx = commitJournalAtomic(draft, fromCompanyId, PERSONAL_OWNER_ID, personalWalletId, amount = amount, currencyCode = currencyCode, docPrefix = if (isBonus) "BNS" else "SAL")
        // Keep company advance/collection mirror balances synced with ledger when salary is drawn from company custody
        if (!fromCompanyId.isNullOrBlank() && fromCompanySourceType != null) {
            when (fromCompanySourceType) {
                FundingSourceType.COMPANY_ADVANCE -> {
                    val advs = profDao.getCompanyAdvancesForCurrency(fromCompanyId, currencyCode)
                    val totalAvail = advs.fold(BigDecimal.ZERO) { a, x -> a.add(x.remainingCash.max(BigDecimal.ZERO)) }
                    if (totalAvail >= amount) {
                        val allocs = AllocationEngine.proposeFifo(
                            amount, advs.map { AllocationEngine.AllocatableItem(it.id, it.receivedAtEpochMs, it.remainingCash) }
                        )
                        for (a in allocs) {
                            val adv = advs.first { it.id == a.itemId }
                            profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.add(a.allocatedAmount)))
                        }
                    }
                }
                FundingSourceType.CUSTOMER_COLLECTION -> {
                    val cols = profDao.getCompanyCollectionsForCurrency(fromCompanyId, currencyCode)
                    val totalAvail = cols.fold(BigDecimal.ZERO) { a, x -> a.add(x.remainingCash.max(BigDecimal.ZERO)) }
                    if (totalAvail >= amount) {
                        val allocs = AllocationEngine.proposeFifo(
                            amount, cols.map { AllocationEngine.AllocatableItem(it.id, it.collectedAtEpochMs, it.remainingCash) }
                        )
                        for (a in allocs) {
                            val col = cols.first { it.id == a.itemId }
                            profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.add(a.allocatedAmount)))
                        }
                    }
                }
                else -> Unit
            }
        }
        tx
    }

    suspend fun postPersonalIncome(
        walletId: String,
        amount: BigDecimal,
        currencyCode: String,
        categoryId: String?,
        description: String,
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val wallet = getWalletDescriptor(walletId)
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.PersonalIncome(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "دخل شخصي" },
                personalWallet = wallet,
                money = Money(amount, currencyCode)
            )
        )
        commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, walletId, categoryId = categoryId, amount = amount, currencyCode = currencyCode, docPrefix = "INC")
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
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val wallet = getWalletDescriptor(walletId)
        val avail = LedgerBalanceCalculator.computeSourceCashBalance(
            PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, currencyCode, loadAllDraftLines(), walletId
        )
        if (avail < amount) {
            throw AccountingException("النقد الشخصي المتاح في المحفظة ($avail) غير كافٍ لمبلغ المصروف ($amount)")
        }
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.PersonalExpense(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "مصروف شخصي" },
                personalWallet = wallet,
                money = Money(amount, currencyCode)
            )
        )
        val tx = commitJournalAtomic(
            draft, null, PERSONAL_OWNER_ID, walletId,
            categoryId = categoryId, projectId = projectId,
            amount = amount, currencyCode = currencyCode, attachmentUri = attachmentUri, docPrefix = "PEX"
        )
        if (!projectId.isNullOrBlank()) {
            val proj = personalDao.observeProjects()
            // Project spent is updated directly if found via query
        }
        tx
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
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val fromW = getWalletDescriptor(fromWalletId)
        val toW = getWalletDescriptor(toWalletId)
        val avail = LedgerBalanceCalculator.computeSourceCashBalance(ownerId, fundingSourceType, currencyCode, loadAllDraftLines(), fromWalletId)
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
                money = Money(amount, currencyCode)
            )
        )
        commitJournalAtomic(
            draft, companyId, ownerId, fromWalletId,
            destinationWalletId = toWalletId, amount = amount, currencyCode = currencyCode, docPrefix = "TRF"
        )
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
        functionalValue: BigDecimal = soldAmount,
        isBuy: Boolean = true,
        description: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val fromW = getWalletDescriptor(fromWalletId)
        val toW = getWalletDescriptor(toWalletId)
        val totalOut = soldAmount.add(commissionInSold)
        val srcType = if (ownerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else FundingSourceType.COMPANY_ADVANCE
        val avail = LedgerBalanceCalculator.computeSourceCashBalance(ownerId, srcType, soldCurrency, loadAllDraftLines(), fromWalletId)
        if (avail < totalOut) throw AccountingException("الرصيد المتاح بعملة $soldCurrency ($avail) غير كافٍ لإتمام الصرافة ($totalOut)")

        val impliedRate = boughtAmount.divide(soldAmount, 6, java.math.RoundingMode.HALF_UP)
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.FxExchange(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = description.ifBlank { "صرافة $soldAmount $soldCurrency -> $boughtAmount $boughtCurrency" },
                ownerId = ownerId,
                fromWallet = fromW,
                toWallet = toW,
                soldMoney = Money(soldAmount, soldCurrency),
                boughtMoney = Money(boughtAmount, boughtCurrency),
                commissionInSoldCurrency = commissionInSold,
                functionalCurrency = functionalCurrency,
                soldFunctionalValue = functionalValue,
                isBuy = isBuy
            )
        )
        commitJournalAtomic(
            draft, null, ownerId, fromWalletId,
            destinationWalletId = toWalletId,
            amount = soldAmount, currencyCode = soldCurrency,
            secondaryAmount = boughtAmount, secondaryCurrencyCode = boughtCurrency,
            exchangeRateUsed = impliedRate, docPrefix = "FX"
        )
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
        idempotencyKey: String = UUID.randomUUID().toString()
    ): GoldLotEntity = db.withTransaction {
        val fy = requireOpenFiscalYear(dateEpochMs)
        val wallet = getWalletDescriptor(personalWalletId)
        val totalCost = purchasePrice.add(craftingFee).add(commission)
        val avail = LedgerBalanceCalculator.computeSourceCashBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, currencyCode, loadAllDraftLines(), personalWalletId)
        if (avail < totalCost) throw AccountingException("النقد الشخصي المتاح ($avail) غير كافٍ لشراء الذهب ($totalCost)")

        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.GoldPurchase(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = "شراء ذهب: $label (${grossWeightGrams}غ عيار $karat)",
                personalWallet = wallet,
                totalCost = Money(totalCost, currencyCode)
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = totalCost, currencyCode = currencyCode, docPrefix = "GLD")
        val lot = GoldLotEntity(
            transactionId = tx.id,
            label = label.ifBlank { "${assetType.labelAr} عيار $karat" },
            assetType = assetType,
            karat = karat,
            originalGrossWeightGrams = grossWeightGrams,
            remainingGrossWeightGrams = grossWeightGrams,
            nonGoldWeightGrams = nonGoldWeightGrams,
            purchasePrice = purchasePrice,
            craftingFee = craftingFee,
            commission = commission,
            currencyCode = currencyCode,
            storageLocation = storageLocation,
            isDivisible = assetType.divisibleByDefault,
            notes = notes,
            acquiredAtEpochMs = dateEpochMs
        )
        personalDao.upsertGoldLot(lot)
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
        idempotencyKey: String = UUID.randomUUID().toString()
    ): GoldValuationEngine.GoldDisposalResult = db.withTransaction {
        val fy = requireOpenFiscalYear(dateEpochMs)
        val wallet = getWalletDescriptor(personalWalletId)
        val allLots = personalDao.getAllGoldLots().filter { it.currencyCode.equals(currencyCode, ignoreCase = true) && it.remainingGrossWeightGrams > BigDecimal.ZERO }
        val result = GoldValuationEngine.calculateDisposal(
            lots = allLots.map {
                GoldValuationEngine.GoldLotInput(
                    id = it.id,
                    acquiredAtEpochMs = it.acquiredAtEpochMs,
                    karat = it.karat,
                    remainingGrossWeightGrams = it.remainingGrossWeightGrams,
                    nonGoldWeightGrams = it.nonGoldWeightGrams,
                    totalAcquisitionCost = it.totalAcquisitionCost,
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
                proceeds = Money(saleProceeds, currencyCode),
                costBasis = Money(result.totalCostBasis, currencyCode)
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = saleProceeds, currencyCode = currencyCode, docPrefix = "GLS")

        val disposals = mutableListOf<GoldDisposalEntity>()
        var allocatedProceedsSoFar = BigDecimal.ZERO
        result.allocations.forEachIndexed { idx, alloc ->
            val lot = allLots.first { it.id == alloc.lotId }
            val updatedRemaining = lot.remainingGrossWeightGrams.subtract(alloc.soldGrossWeightGrams).max(BigDecimal.ZERO)
            personalDao.upsertGoldLot(lot.copy(remainingGrossWeightGrams = updatedRemaining))
            val portionProceeds = if (idx == result.allocations.lastIndex) {
                saleProceeds.subtract(allocatedProceedsSoFar)
            } else {
                saleProceeds.multiply(alloc.soldGrossWeightGrams)
                    .divide(sellGrossWeightGrams, 2, java.math.RoundingMode.HALF_UP)
            }
            allocatedProceedsSoFar = allocatedProceedsSoFar.add(portionProceeds)
            disposals += GoldDisposalEntity(
                transactionId = tx.id,
                goldLotId = lot.id,
                method = method,
                soldGrossWeightGrams = alloc.soldGrossWeightGrams,
                allocatedCostBasis = alloc.allocatedCostBasis,
                saleProceeds = portionProceeds,
                realizedProfitLoss = portionProceeds.subtract(alloc.allocatedCostBasis),
                currencyCode = currencyCode,
                soldAtEpochMs = dateEpochMs
            )
        }
        personalDao.insertGoldDisposals(disposals)
        result
    }

    suspend fun addManualGoldPrice(pricePer24kGram: BigDecimal, currencyCode: String, sourceNote: String = "سعر يدوي") {
        require(pricePer24kGram > BigDecimal.ZERO) { "سعر الغرام يجب أن يكون أكبر من صفر" }
        personalDao.insertGoldPrice(GoldPriceEntity(pricePer24kGram = pricePer24kGram, currencyCode = currencyCode, sourceNote = sourceNote))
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
        idempotencyKey: String = UUID.randomUUID().toString()
    ): DebtEntity = db.withTransaction {
        val fy = requireOpenFiscalYear(dateEpochMs)
        val wallet = getWalletDescriptor(personalWalletId)
        val txType = when (direction) {
            DebtDirection.LENT -> TransactionType.LOAN_GIVEN
            DebtDirection.BORROWED -> TransactionType.BORROWING
            DebtDirection.COMPANY_RECEIVABLE -> TransactionType.LOAN_GIVEN
            DebtDirection.COMPANY_PAYABLE -> TransactionType.BORROWING
        }
        if (txType == TransactionType.LOAN_GIVEN) {
            val avail = LedgerBalanceCalculator.computeSourceCashBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, currencyCode, loadAllDraftLines(), personalWalletId)
            if (avail < amount) throw AccountingException("النقد الشخصي المتاح ($avail) غير كافٍ للإقراض ($amount)")
        }
        val draft = AccountingPostingRules.generateJournal(
            PostingCommand.DebtOperation(
                idempotencyKey = idempotencyKey,
                fiscalYearId = fy.id,
                dateEpochMs = dateEpochMs,
                description = "${direction.labelAr}: $counterpartyName",
                type = txType,
                personalWallet = wallet,
                principal = Money(amount, currencyCode)
            )
        )
        val tx = commitJournalAtomic(draft, null, PERSONAL_OWNER_ID, personalWalletId, amount = amount, currencyCode = currencyCode, docPrefix = "DBT")
        val legalDocNo = nextDocumentNumber("DEBT-${LocalDate.now().year}")
        val debt = DebtEntity(
            transactionId = tx.id,
            direction = direction,
            counterpartyName = counterpartyName.trim(),
            counterpartyPhone = ArabicTextUtils.normalizePhone(counterpartyPhone),
            originalAmount = amount,
            currencyCode = currencyCode,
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
        adminDao.insertAuditLog(
            AuditLogEntity(
                action = "DEBT_CREATED",
                entityType = "Debt",
                entityId = debt.id,
                summary = "تسجيل ${direction.labelAr} بمبلغ $amount $currencyCode — ${debt.counterpartyName} ($legalDocNo)"
            )
        )
        debt
    }

    suspend fun recordDebtPayment(
        debtId: String,
        personalWalletId: String,
        principalAmount: BigDecimal,
        interestOrFee: BigDecimal = BigDecimal.ZERO,
        note: String = "",
        dateEpochMs: Long = System.currentTimeMillis(),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): DebtPaymentEntity = db.withTransaction {
        val debt = personalDao.getDebtById(debtId) ?: throw AccountingException("الدين غير موجود")
        if (principalAmount <= BigDecimal.ZERO) throw AccountingException("مبلغ السداد يجب أن يكون موجباً")
        if (principalAmount > debt.remainingAmount) {
            throw AccountingException("يمنع السداد بأكثر من الرصيد المتبقي (${debt.remainingAmount})")
        }
        val fy = requireOpenFiscalYear(dateEpochMs)
        val wallet = getWalletDescriptor(personalWalletId)
        val txType = if (debt.direction == DebtDirection.LENT || debt.direction == DebtDirection.COMPANY_RECEIVABLE) {
            TransactionType.LOAN_RECEIVED_BACK
        } else {
            val totalOut = principalAmount.add(interestOrFee)
            val avail = LedgerBalanceCalculator.computeSourceCashBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, debt.currencyCode, loadAllDraftLines(), personalWalletId)
            if (avail < totalOut) throw AccountingException("النقد الشخصي المتاح ($avail) غير كافٍ لسداد القسط ($totalOut)")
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
        payment
    }

    suspend fun markDebtProofSent(debtId: String, channel: String = "WHATSAPP") = db.withTransaction {
        val debt = personalDao.getDebtById(debtId) ?: throw AccountingException("الدين غير موجود")
        val now = System.currentTimeMillis()
        personalDao.upsertDebt(debt.copy(proofSentAtEpochMs = now))
        adminDao.insertAuditLog(
            AuditLogEntity(
                action = "DEBT_PROOF_SENT",
                entityType = "Debt",
                entityId = debt.id,
                summary = "إرسال إثبات دين (${debt.counterpartyName}) عبر $channel"
            )
        )
    }

    suspend fun markDebtProofConfirmed(debtId: String, note: String = "") = db.withTransaction {
        val debt = personalDao.getDebtById(debtId) ?: throw AccountingException("الدين غير موجود")
        val now = System.currentTimeMillis()
        personalDao.upsertDebt(
            debt.copy(
                proofSentAtEpochMs = debt.proofSentAtEpochMs ?: now,
                proofConfirmedAtEpochMs = now,
                proofConfirmationNote = note.trim()
            )
        )
        adminDao.insertAuditLog(
            AuditLogEntity(
                action = "DEBT_PROOF_CONFIRMED",
                entityType = "Debt",
                entityId = debt.id,
                summary = "تأكيد استلام إقرار الدين من ${debt.counterpartyName}" + if (note.isNotBlank()) " — $note" else ""
            )
        )
    }

    suspend fun updateDebtLegalDetails(
        debtId: String,
        counterpartyPhone: String,
        counterpartyNationalId: String,
        witnessName: String,
        witnessPhone: String,
        handoverMethod: String,
        notes: String
    ) = db.withTransaction {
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

    suspend fun allocateToSavingGoal(goalId: String, amount: BigDecimal, note: String = "") = db.withTransaction {
        val goal = personalDao.getSavingGoalById(goalId) ?: throw AccountingException("هدف الادخار غير موجود")
        val allLines = loadAllDraftLines()
        val personalCash = LedgerBalanceCalculator.computeSourceCashBalance(
            PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, goal.currencyCode, allLines
        )
        val currentlyAllocated = personalDao.getAllSavingGoals()
            .filter { it.currencyCode.equals(goal.currencyCode, ignoreCase = true) }
            .fold(BigDecimal.ZERO) { acc, g -> acc.add(g.allocatedAmount) }

        AllocationEngine.validateSavingsAllocation(personalCash, currentlyAllocated, amount)
        val newAllocated = goal.allocatedAmount.add(amount)
        personalDao.upsertSavingGoal(goal.copy(allocatedAmount = newAllocated, isCompleted = newAllocated >= goal.targetAmount))
        personalDao.insertSavingAllocation(SavingAllocationEntity(savingGoalId = goalId, amountDelta = amount, currencyCode = goal.currencyCode, note = note))
        recordAudit("SAVINGS_ALLOCATE", "SAVING_GOAL", goalId, "تخصيص $amount ${goal.currencyCode} لهدف ${goal.name}")
    }

    suspend fun releaseFromSavingGoal(goalId: String, amount: BigDecimal, note: String = "") = db.withTransaction {
        val goal = personalDao.getSavingGoalById(goalId) ?: throw AccountingException("هدف الادخار غير موجود")
        if (amount <= BigDecimal.ZERO || amount > goal.allocatedAmount) {
            throw AccountingException("المبلغ المراد تحريره يتجاوز المخصص حالياً (${goal.allocatedAmount})")
        }
        val newAllocated = goal.allocatedAmount.subtract(amount)
        personalDao.upsertSavingGoal(goal.copy(allocatedAmount = newAllocated, isCompleted = newAllocated >= goal.targetAmount))
        personalDao.insertSavingAllocation(SavingAllocationEntity(savingGoalId = goalId, amountDelta = amount.negate(), currencyCode = goal.currencyCode, note = note))
        recordAudit("SAVINGS_RELEASE", "SAVING_GOAL", goalId, "تحرير $amount ${goal.currencyCode} من هدف ${goal.name}")
    }

    suspend fun upsertSavingGoal(goal: SavingGoalEntity) = personalDao.upsertSavingGoal(goal)
    suspend fun upsertBudget(budget: BudgetEntity) = personalDao.upsertBudget(budget)
    suspend fun deleteBudget(id: String) = personalDao.deleteBudget(id)
    suspend fun upsertObligation(ob: RecurringObligationEntity) = db.withTransaction {
        personalDao.upsertObligation(ob)
        recordAudit("UPSERT_OBLIGATION", "OBLIGATION", ob.id, "حفظ/تعديل التزام ثابت: ${ob.title} (${ob.amount} ${ob.currencyCode})")
    }

    suspend fun deleteObligation(id: String) = db.withTransaction {
        personalDao.deleteObligation(id)
        recordAudit("DELETE_OBLIGATION", "OBLIGATION", id, "حذف التزام ثابت")
    }
    suspend fun upsertProject(project: ProjectEntity) = personalDao.upsertProject(project)
    suspend fun upsertFavoriteTemplate(template: FavoriteTemplateEntity) = closingDao.upsertFavoriteTemplate(template)
    suspend fun deleteFavoriteTemplate(id: String) = closingDao.deleteFavoriteTemplate(id)

    // ======================== REVERSAL, PRE-CLOSING EDIT, RECONCILIATION, DAILY & FISCAL YEAR CLOSINGS ========================

    /**
     * Reverses a posted transaction immutably (never deletes posted journal entries!).
     * Also keeps operational mirror tables synchronized so reversed advances/collections/expenses/handovers
     * never leave ghost balances in dashboards or FIFO allocations.
     */
    suspend fun reverseTransaction(
        originalTransactionId: String,
        reason: String,
        idempotencyKey: String = "REV_$originalTransactionId",
        reversalDateEpochMs: Long = System.currentTimeMillis(),
        cleanOperationalMirrors: Boolean = true
    ): FinancialTransactionEntity = db.withTransaction {
        ledgerDao.findByIdempotencyKey(idempotencyKey)?.let { return@withTransaction it }
        val origTx = ledgerDao.getTransactionById(originalTransactionId) ?: throw AccountingException("العملية غير موجودة")
        if (origTx.status == TransactionStatus.REVERSED) throw AccountingException("العملية معكوسة مسبقاً")
        if (origTx.transactionType == TransactionType.REVERSAL) throw AccountingException("لا يمكن عكس قيد عكسي")

        val origEntry = ledgerDao.getJournalEntryByTransactionId(origTx.id)
            ?: throw AccountingException("القيد المحاسبي الأصلي غير موجود")
        val origLines = ledgerDao.getLinesByEntryId(origEntry.id).map { it.toDraft() }
        val fy = requireOpenFiscalYear()

        if (cleanOperationalMirrors) {
            rollbackOperationalMirrorsForTransaction(origTx)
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
        ledgerDao.updateTransaction(origTx.copy(status = TransactionStatus.REVERSED))
        ledgerDao.insertReversalLink(
            ReversalLinkEntity(
                originalTransactionId = origTx.id,
                reversalTransactionId = revTx.id,
                reason = reason
            )
        )
        revTx
    }

    private suspend fun rollbackOperationalMirrorsForTransaction(origTx: FinancialTransactionEntity) {
        when (origTx.transactionType) {
            TransactionType.COMPANY_ADVANCE, TransactionType.OPENING_BALANCE -> {
                profDao.getAdvanceByTransactionId(origTx.id)?.let { adv ->
                    if (adv.spentAmount > BigDecimal.ZERO || adv.approvedAmount > BigDecimal.ZERO || adv.returnedAmount > BigDecimal.ZERO) {
                        throw AccountingException("لا يمكن عكس أو تعديل سلفة تم الصرف أو التسوية أو الرد منها — قم بعكس الحركات التابعة لها أولاً")
                    }
                    profDao.deleteAdvanceById(adv.id)
                }
            }
            TransactionType.CUSTOMER_COLLECTION -> {
                profDao.getCollectionByTransactionId(origTx.id)?.let { col ->
                    if (col.handedOverAmount > BigDecimal.ZERO || col.spentFromCollectionAmount > BigDecimal.ZERO ||
                        col.approvedExpenseAmount > BigDecimal.ZERO || col.refundedAmount > BigDecimal.ZERO
                    ) {
                        throw AccountingException("لا يمكن عكس أو تعديل قبض تم تسليمه أو الصرف أو الرد منه — قم بعكس الحركات التابعة له أولاً")
                    }
                    profDao.deleteCollectionById(col.id)
                }
            }
            TransactionType.COMPANY_EXPENSE, TransactionType.PERSONAL_FUNDED_EXPENSE -> {
                profDao.getCompanyExpenseByTransactionId(origTx.id)?.let { exp ->
                    val splits = profDao.getSplitsForExpense(exp.id)
                    if (exp.approvedAmount > BigDecimal.ZERO || exp.rejectedAmount > BigDecimal.ZERO ||
                        splits.any { it.approvedAmount > BigDecimal.ZERO || it.reimbursedAmount > BigDecimal.ZERO }
                    ) {
                        throw AccountingException("لا يمكن عكس أو تعديل مصروف تم اعتماده أو استرداده — قم بعكس التسوية أو الاسترداد أولاً")
                    }
                    for (sp in splits) {
                        if (sp.sourceType == FundingSourceType.COMPANY_ADVANCE && sp.advanceId != null) {
                            profDao.getAdvanceById(sp.advanceId)?.let { adv ->
                                profDao.upsertAdvance(adv.copy(spentAmount = adv.spentAmount.subtract(sp.amount).max(BigDecimal.ZERO)))
                            }
                        } else if (sp.sourceType == FundingSourceType.CUSTOMER_COLLECTION && sp.collectionId != null) {
                            profDao.getCollectionById(sp.collectionId)?.let { col ->
                                profDao.upsertCollection(col.copy(spentFromCollectionAmount = col.spentFromCollectionAmount.subtract(sp.amount).max(BigDecimal.ZERO)))
                            }
                        }
                    }
                    profDao.deleteCompanyExpenseById(exp.id)
                }
            }
            TransactionType.CASH_HANDOVER, TransactionType.ADVANCE_RETURN -> {
                profDao.getHandoverByTransactionId(origTx.id)?.let { hnd ->
                    val allocs = profDao.getHandoverAllocations(hnd.id)
                    for (alloc in allocs) {
                        if (alloc.collectionId != null) {
                            profDao.getCollectionById(alloc.collectionId)?.let { col ->
                                profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.subtract(alloc.allocatedAmount).max(BigDecimal.ZERO)))
                            }
                        }
                        if (alloc.advanceId != null) {
                            profDao.getAdvanceById(alloc.advanceId)?.let { adv ->
                                profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.subtract(alloc.allocatedAmount).max(BigDecimal.ZERO)))
                            }
                        }
                    }
                    profDao.deleteHandoverById(hnd.id)
                }
            }
            TransactionType.ADVANCE_SETTLEMENT, TransactionType.COLLECTION_SETTLEMENT, TransactionType.REIMBURSEMENT -> {
                profDao.getSettlementByTransactionId(origTx.id)?.let { st ->
                    val items = profDao.getSettlementItems(st.id)
                    for (item in items) {
                        if (item.expenseSplitId != null) {
                            profDao.getExpenseSplitById(item.expenseSplitId)?.let { sp ->
                                if (origTx.transactionType == TransactionType.REIMBURSEMENT) {
                                    profDao.updateExpenseFundingSplit(sp.copy(reimbursedAmount = sp.reimbursedAmount.subtract(item.settledAmount).max(BigDecimal.ZERO)))
                                } else {
                                    profDao.updateExpenseFundingSplit(sp.copy(approvedAmount = sp.approvedAmount.subtract(item.settledAmount).max(BigDecimal.ZERO)))
                                }
                                profDao.getCompanyExpenseById(sp.companyExpenseId)?.let { exp ->
                                    profDao.upsertCompanyExpense(exp.copy(approvedAmount = exp.approvedAmount.subtract(item.settledAmount).max(BigDecimal.ZERO)))
                                }
                            }
                        }
                        if (item.advanceId != null) {
                            profDao.getAdvanceById(item.advanceId)?.let { adv ->
                                if (origTx.transactionType == TransactionType.REIMBURSEMENT) {
                                    profDao.upsertAdvance(adv.copy(returnedAmount = adv.returnedAmount.subtract(item.settledAmount).max(BigDecimal.ZERO)))
                                } else {
                                    profDao.upsertAdvance(adv.copy(approvedAmount = adv.approvedAmount.subtract(item.settledAmount).max(BigDecimal.ZERO)))
                                }
                            }
                        }
                        if (item.collectionId != null) {
                            profDao.getCollectionById(item.collectionId)?.let { col ->
                                if (origTx.transactionType == TransactionType.REIMBURSEMENT) {
                                    profDao.upsertCollection(col.copy(handedOverAmount = col.handedOverAmount.subtract(item.settledAmount).max(BigDecimal.ZERO)))
                                } else {
                                    profDao.upsertCollection(col.copy(approvedExpenseAmount = col.approvedExpenseAmount.subtract(item.settledAmount).max(BigDecimal.ZERO)))
                                }
                            }
                        }
                    }
                    profDao.deleteSettlementById(st.id)
                }
            }
            else -> Unit
        }
    }

    /**
     * Edits any posted transaction BEFORE its day is closed in daily_closings.
     * Preserves 100% double-entry ledger immutability by atomically reversing the original
     * posted journal entry and posting the corrected entry in the same Room transaction,
     * while keeping operational mirror records (advances, collections, company expenses, handovers)
     * strictly synchronized with zero duplicate rows.
     */
    suspend fun editTransactionBeforeDailyClosing(
        originalTransactionId: String,
        payload: EditableTransactionPayload
    ): FinancialTransactionEntity = db.withTransaction {
        val origTx = ledgerDao.getTransactionById(originalTransactionId)
            ?: throw AccountingException("العملية غير موجودة")
        if (origTx.status != TransactionStatus.POSTED) {
            throw AccountingException("لا يمكن تعديل حركة معكوسة أو غير مرحّلة")
        }
        if (origTx.transactionType == TransactionType.REVERSAL) {
            throw AccountingException("لا يمكن تعديل قيد عكسي")
        }

        val fy = adminDao.getFiscalYearById(origTx.fiscalYearId)
        if (fy != null && fy.status == FiscalYearStatus.CLOSED) {
            throw AccountingException("السنة المالية مغلقة — لا يمكن التعديل المباشر")
        }

        val dateKey = transactionDateKey(origTx.transactionDateEpochMs)
        if (closingDao.getDailyClosing("ALL", dateKey)?.isFinalized == true ||
            (origTx.companyId != null && closingDao.getDailyClosing(origTx.companyId, dateKey)?.isFinalized == true)
        ) {
            throw AccountingException("تم إغلاق يوم $dateKey بالفعل — لا يمكن تعديل الحركة، يرجى التصحيح عبر قيد عكسي")
        }

        // For specialized module transactions (Gold, Debts, Settlements, Refunds, Adjustments), allow safe description update before closing
        if (!isFullyEditableType(origTx.transactionType)) {
            val updated = origTx.copy(description = payload.description.ifBlank { origTx.description })
            ledgerDao.updateTransaction(updated)
            recordAudit(
                "EDIT_TX_DESC_BEFORE_CLOSING",
                "TRANSACTION",
                origTx.id,
                "تعديل بيان الحركة ${origTx.documentNumber} قبل إغلاق اليوم"
            )
            return@withTransaction updated
        }

        // Validate and clean up operational mirror records before reversing & re-posting
        rollbackOperationalMirrorsForTransaction(origTx)

        // Step 1: Atomically reverse the original entry (preserves ledger immutability & restores balances)
        reverseTransaction(
            originalTransactionId = origTx.id,
            reason = "تعديل حركة قبل إغلاق يوم $dateKey",
            idempotencyKey = "EDIT_REV_${origTx.id}_${UUID.randomUUID()}",
            reversalDateEpochMs = origTx.transactionDateEpochMs,
            cleanOperationalMirrors = false
        )

        // Step 2: Re-post the corrected entry with the exact original transaction date
        val targetWalletId = payload.walletId ?: origTx.walletId
            ?: throw AccountingException("يرجى تحديد المحفظة")
        val targetCompanyId = payload.companyId ?: origTx.companyId
        val newKey = "EDIT_POST_${origTx.id}_${UUID.randomUUID()}"
        val txDate = origTx.transactionDateEpochMs

        val newTx = when (origTx.transactionType) {
            TransactionType.COMPANY_ADVANCE -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                postCompanyAdvance(
                    companyId = targetCompanyId,
                    walletId = targetWalletId,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    description = payload.description,
                    attachmentUri = payload.attachmentUri ?: origTx.attachmentUri,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.CUSTOMER_COLLECTION -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                postCustomerCollection(
                    companyId = targetCompanyId,
                    customerId = payload.customerId,
                    customerNameFallback = payload.customerNameFallback.ifBlank { "زبون نقدي" },
                    customerPhoneFallback = payload.customerPhoneFallback,
                    customerAccountNumberFallback = "",
                    walletId = targetWalletId,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    description = payload.description,
                    attachmentUri = payload.attachmentUri ?: origTx.attachmentUri,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.COMPANY_EXPENSE, TransactionType.PERSONAL_FUNDED_EXPENSE -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                val comp = adminDao.getCompanyById(targetCompanyId)
                    ?: throw AccountingException("الشركة غير موجودة")
                val splits = payload.fundingSplits.ifEmpty {
                    val owner = if (payload.singleFundingSource == FundingSourceType.PERSONAL_CASH) PERSONAL_OWNER_ID else comp.ownerId
                    listOf(FundingSplit(payload.singleFundingSource, targetWalletId, owner, payload.amount))
                }
                postCompanyExpense(
                    companyId = targetCompanyId,
                    expenseCategory = payload.description.ifBlank { "مصروف شركة" },
                    totalAmount = payload.amount,
                    currencyCode = payload.currencyCode,
                    splits = splits,
                    description = payload.description.ifBlank { "مصروف شركة" },
                    attachmentUri = payload.attachmentUri ?: origTx.attachmentUri,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.CASH_HANDOVER, TransactionType.ADVANCE_RETURN -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                postCashHandover(
                    companyId = targetCompanyId,
                    walletId = targetWalletId,
                    sourceType = payload.handoverSource,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    accountantName = payload.handoverRecipient,
                    notes = payload.description,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.REIMBURSEMENT -> {
                require(!targetCompanyId.isNullOrBlank()) { "يرجى اختيار الشركة" }
                postReimbursement(
                    companyId = targetCompanyId,
                    personalWalletId = targetWalletId,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    description = payload.description,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.SALARY, TransactionType.BONUS -> {
                postSalaryOrBonus(
                    personalWalletId = targetWalletId,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    isBonus = origTx.transactionType == TransactionType.BONUS,
                    description = payload.description,
                    fromCompanyId = if (payload.salaryFromCompanyCustody) targetCompanyId else null,
                    fromCompanyWalletId = if (payload.salaryFromCompanyCustody) targetWalletId else null,
                    fromCompanySourceType = if (payload.salaryFromCompanyCustody) payload.handoverSource else null,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.PERSONAL_INCOME -> {
                postPersonalIncome(
                    walletId = targetWalletId,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    categoryId = payload.categoryId,
                    description = payload.description,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.PERSONAL_EXPENSE -> {
                postPersonalExpense(
                    walletId = targetWalletId,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    categoryId = payload.categoryId,
                    projectId = origTx.projectId,
                    description = payload.description,
                    attachmentUri = payload.attachmentUri ?: origTx.attachmentUri,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.WALLET_TRANSFER -> {
                val destId = payload.destinationWalletId ?: origTx.destinationWalletId
                    ?: throw AccountingException("يرجى تحديد المحفظة المستلمة")
                val ownerId = origTx.ownerId
                val srcType = if (ownerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else payload.singleFundingSource
                postWalletTransfer(
                    ownerId = ownerId,
                    companyId = if (ownerId == PERSONAL_OWNER_ID) null else targetCompanyId,
                    fundingSourceType = srcType,
                    fromWalletId = targetWalletId,
                    toWalletId = destId,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    description = payload.description,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.FX_BUY, TransactionType.FX_SELL -> {
                val boughtAmt = payload.fxBoughtAmount ?: origTx.secondaryAmount
                    ?: throw AccountingException("يرجى إدخال المبلغ المقابل للعملة المشتراة")
                val boughtCur = payload.fxBoughtCurrency ?: origTx.secondaryCurrencyCode
                    ?: throw AccountingException("يرجى تحديد العملة المشتراة")
                val destId = payload.destinationWalletId ?: origTx.destinationWalletId ?: targetWalletId
                postFxExchange(
                    ownerId = origTx.ownerId,
                    fromWalletId = targetWalletId,
                    toWalletId = destId,
                    soldAmount = payload.amount,
                    soldCurrency = payload.currencyCode,
                    boughtAmount = boughtAmt,
                    boughtCurrency = boughtCur,
                    commissionInSold = payload.fxCommission,
                    functionalCurrency = payload.evalCurrency,
                    functionalValue = if (payload.currencyCode == payload.evalCurrency) payload.amount else boughtAmt,
                    isBuy = origTx.transactionType == TransactionType.FX_BUY,
                    description = payload.description,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            TransactionType.OPENING_BALANCE -> {
                val ownerId = origTx.ownerId
                val srcType = if (ownerId == PERSONAL_OWNER_ID) FundingSourceType.PERSONAL_CASH else payload.singleFundingSource
                postOpeningBalance(
                    ownerId = ownerId,
                    companyId = if (ownerId == PERSONAL_OWNER_ID) null else targetCompanyId,
                    walletId = targetWalletId,
                    fundingSourceType = srcType,
                    amount = payload.amount,
                    currencyCode = payload.currencyCode,
                    description = payload.description,
                    dateEpochMs = txDate,
                    idempotencyKey = newKey
                )
            }
            else -> throw AccountingException("نوع الحركة غير مدعوم للتعديل التلقائي")
        }

        recordAudit(
            "EDIT_TX_BEFORE_CLOSING",
            "TRANSACTION",
            newTx.id,
            "تعديل الحركة ${origTx.documentNumber} -> ${newTx.documentNumber} قبل إغلاق يوم $dateKey"
        )
        newTx
    }

    suspend fun getJournalLinesForTransaction(transactionId: String): List<JournalLineEntity> {
        val entry = ledgerDao.getJournalEntryByTransactionId(transactionId) ?: return emptyList()
        return ledgerDao.getLinesByEntryId(entry.id)
    }

    suspend fun getAllPostedLinesSnapshot(): List<JournalLineEntity> = ledgerDao.getAllPostedJournalLines()

    /**
     * Computes exact carried-forward (opening) cash balances for a company strictly before `dayStartEpochMs`
     * directly from the immutable double-entry ledger: Pair(advanceCash, collectionsCash).
     */
    suspend fun computeCompanyOpeningCashForDate(
        companyOwnerId: String,
        currencyCode: String,
        dayStartEpochMs: Long
    ): Pair<BigDecimal, BigDecimal> {
        val priorLines = ledgerDao.getPostedJournalLinesBefore(dayStartEpochMs).map { it.toDraft() }
        val advOpening = LedgerBalanceCalculator.computeSourceCashBalance(
            ownerId = companyOwnerId,
            sourceType = FundingSourceType.COMPANY_ADVANCE,
            currencyCode = currencyCode,
            lines = priorLines
        ).max(BigDecimal.ZERO)
        val colOpening = LedgerBalanceCalculator.computeSourceCashBalance(
            ownerId = companyOwnerId,
            sourceType = FundingSourceType.CUSTOMER_COLLECTION,
            currencyCode = currencyCode,
            lines = priorLines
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
    ): ReconciliationEntity = db.withTransaction {
        val variance = actualCountedBalance.subtract(bookBalance)
        var adjTxId: String? = null
        if (postAdjustmentNow && variance.compareTo(BigDecimal.ZERO) != 0) {
            val fy = requireOpenFiscalYear()
            val wallet = getWalletDescriptor(walletId)
            val draft = AccountingPostingRules.generateJournal(
                PostingCommand.ReconciliationAdjustment(
                    fiscalYearId = fy.id,
                    dateEpochMs = System.currentTimeMillis(),
                    description = "تسوية فرق جرد نقدي: $reason",
                    ownerId = adjustmentOwnerId,
                    wallet = wallet,
                    varianceAmount = variance,
                    currencyCode = currencyCode,
                    fundingSourceType = adjustmentSourceType
                )
            )
            val tx = commitJournalAtomic(draft, null, adjustmentOwnerId, walletId, amount = variance.abs(), currencyCode = currencyCode, docPrefix = "ADJ")
            adjTxId = tx.id
        }
        val rec = ReconciliationEntity(
            walletId = walletId,
            currencyCode = currencyCode,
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
        recordAudit("CASH_RECONCILIATION", "WALLET", walletId, "جرد محفظة ($currencyCode): الدفتري=$bookBalance الفعلي=$actualCountedBalance الفرق=$variance")
        rec
    }

    suspend fun saveDailyClosing(
        scopeKey: String,
        dateKey: String,
        openingSummary: String,
        closingSummary: String,
        pendingCount: Int
    ): DailyClosingEntity = db.withTransaction {
        val entity = DailyClosingEntity(
            scopeKey = scopeKey,
            closingDateKey = dateKey,
            openingBalanceSummary = openingSummary,
            closingBalanceSummary = closingSummary,
            pendingItemsCount = pendingCount,
            isFinalized = true
        )
        closingDao.upsertDailyClosing(entity)
        recordAudit("DAILY_CLOSING", "CLOSING", entity.id, "إغلاق يومي ($dateKey) للنطاق $scopeKey")
        entity
    }

    /**
     * Idempotent Fiscal Year Closing inside a single unified database.
     * Closes ONLY temporary Revenue/Expense accounts into Retained Earnings so permanent Asset/Liability/Equity balances
     * carry forward seamlessly with ZERO double-counting in cumulative ledger queries!
     */
    suspend fun closeFiscalYear(
        fiscalYearId: String,
        preClosingBackupPath: String
    ): YearClosingEntity = db.withTransaction {
        // Idempotent guard: cannot close or carry forward the same fiscal year twice!
        closingDao.getYearClosingByFiscalYear(fiscalYearId)?.let {
            throw AccountingException("هذه السنة المالية مغلقة ومرحّلة مسبقاً — يمنع الترحيل المزدوج")
        }
        val fy = adminDao.getFiscalYearById(fiscalYearId) ?: throw AccountingException("السنة المالية غير موجودة")
        if (fy.status == FiscalYearStatus.CLOSED) throw AccountingException("السنة المالية مغلقة مسبقاً")

        val yearLines = ledgerDao.getPostedJournalLinesForYear(fiscalYearId).map { it.toDraft() }
        if (!JournalValidator.isTrialBalanceBalanced(yearLines)) {
            throw AccountingException("ميزان المراجعة غير متوازن — يجب معالجة التباين قبل الإغلاق السنوي")
        }

        // Close temporary accounts (REVENUE & EXPENSE) into RETAINED_EARNINGS per owner + currency
        val tempLines = yearLines.filter { !it.accountRole.accountType.isPermanent }
        val grouped = tempLines.groupBy { Triple(it.ownerId, it.currencyCode, it.accountRole) }
        val closingJournalLines = mutableListOf<JournalLineDraft>()
        val netByOwnerCurrency = mutableMapOf<Pair<String, String>, BigDecimal>()

        for ((key, list) in grouped) {
            val (ownerId, currency, role) = key
            val dr = list.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit) }
            val cr = list.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.credit) }
            val net = dr.subtract(cr) // positive = debit balance (expense), negative = credit balance (revenue)
            if (net.compareTo(BigDecimal.ZERO) == 0) continue

            if (net > BigDecimal.ZERO) {
                // Credit the temporary account to zero it out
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
                // Net loss -> Debit Retained Earnings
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
            val closingDraft = JournalEntryDraft(
                transactionId = UUID.randomUUID().toString(),
                idempotencyKey = "YEAR_CLOSE_$fiscalYearId",
                transactionType = TransactionType.REVERSAL,
                fiscalYearId = fiscalYearId,
                entryDateEpochMs = fy.endDateEpochMs,
                description = "قيد إقفال الحسابات المؤقتة لنهاية ${fy.label}",
                lines = closingJournalLines
            )
            commitJournalAtomic(closingDraft, null, PERSONAL_OWNER_ID, null, amount = BigDecimal.ZERO, currencyCode = "USD", docPrefix = "YCL")
        }

        // Close current fiscal year and open next fiscal year
        val now = System.currentTimeMillis()
        adminDao.upsertFiscalYear(fy.copy(status = FiscalYearStatus.CLOSED, closedAtEpochMs = now, preClosingBackupRef = preClosingBackupPath))

        val nextYearNum = LocalDate.ofInstant(Instant.ofEpochMilli(fy.endDateEpochMs), ZoneId.systemDefault()).year + 1
        val nextStart = LocalDate.of(nextYearNum, 1, 1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val nextEnd = LocalDate.of(nextYearNum, 12, 31).atTime(23, 59, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val nextFy = FiscalYearEntity(
            id = "FY-$nextYearNum",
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
        recordAudit("YEAR_CLOSING", "FISCAL_YEAR", fiscalYearId, "إغلاق ${fy.label} وفتح ${nextFy.label} بنجاح")
        yearClosing
    }

    suspend fun saveReportSnapshot(snapshot: ReportSnapshotEntity) = closingDao.insertReportSnapshot(snapshot)

    suspend fun recordShareAndConfirmation(
        reportSnapshotId: String,
        companyId: String?,
        channel: String,
        recipientInfo: String,
        userConfirmedSent: Boolean = false
    ) = db.withTransaction {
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

    suspend fun confirmReportStage(reportSnapshotId: String, companyId: String, stage: ConfirmationStage, accountantName: String = "", notes: String = "") = db.withTransaction {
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

    suspend fun generateReportNumber(prefix: String = "DR-${LocalDate.now().year}"): String = nextDocumentNumber(prefix)
    suspend fun insertImportBatch(batch: CustomerImportBatchEntity) = profDao.insertImportBatch(batch)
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
            if (tx.transactionType == TransactionType.REVERSAL) return false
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
