package com.example.hesabati.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CoreAdminDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOwner(owner: OwnerEntity)

    @Query("SELECT * FROM owners WHERE isActive = 1")
    fun observeOwners(): Flow<List<OwnerEntity>>

    @Query("SELECT * FROM owners")
    suspend fun getAllOwners(): List<OwnerEntity>

    @Query("SELECT * FROM owners WHERE id = :id")
    suspend fun getOwner(id: String): OwnerEntity?

    @Upsert
    suspend fun upsertCompany(company: CompanyEntity)

    @Query("SELECT * FROM companies WHERE isActive = 1 ORDER BY name ASC")
    fun observeActiveCompanies(): Flow<List<CompanyEntity>>

    @Query("SELECT * FROM companies ORDER BY name ASC")
    suspend fun getAllCompanies(): List<CompanyEntity>

    @Query("SELECT * FROM companies WHERE id = :id")
    suspend fun getCompanyById(id: String): CompanyEntity?

    @Upsert
    suspend fun upsertAccountant(accountant: AccountantEntity)

    @Query("SELECT * FROM accountants WHERE companyId = :companyId ORDER BY isPrimary DESC, name ASC")
    fun observeAccountants(companyId: String): Flow<List<AccountantEntity>>

    @Upsert
    suspend fun upsertFiscalYear(fiscalYear: FiscalYearEntity)

    @Query("SELECT * FROM fiscal_years ORDER BY startDateEpochMs DESC")
    fun observeFiscalYears(): Flow<List<FiscalYearEntity>>

    @Query("SELECT * FROM fiscal_years ORDER BY startDateEpochMs DESC")
    suspend fun getAllFiscalYears(): List<FiscalYearEntity>

    @Query("SELECT * FROM fiscal_years WHERE status = 'OPEN' ORDER BY startDateEpochMs DESC LIMIT 1")
    suspend fun getOpenFiscalYear(): FiscalYearEntity?

    @Query("SELECT * FROM fiscal_years WHERE id = :id")
    suspend fun getFiscalYearById(id: String): FiscalYearEntity?

    @Query("SELECT * FROM document_sequences WHERE sequenceKey = :key")
    suspend fun getSequence(key: String): DocumentSequenceEntity?

    @Upsert
    suspend fun upsertSequence(sequence: DocumentSequenceEntity)

    @Upsert
    suspend fun upsertCurrency(currency: CurrencyEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCurrencies(currencies: List<CurrencyEntity>)

    @Query("SELECT * FROM currencies WHERE isActive = 1 ORDER BY code ASC")
    fun observeActiveCurrencies(): Flow<List<CurrencyEntity>>

    @Query("SELECT * FROM currencies ORDER BY code ASC")
    suspend fun getAllCurrencies(): List<CurrencyEntity>

    @Upsert
    suspend fun insertExchangeRate(rate: ExchangeRateEntity)

    @Query("SELECT * FROM exchange_rates ORDER BY effectiveDateEpochMs DESC, createdAtEpochMs DESC")
    fun observeExchangeRates(): Flow<List<ExchangeRateEntity>>

    @Query("SELECT * FROM exchange_rates ORDER BY effectiveDateEpochMs DESC, createdAtEpochMs DESC")
    suspend fun getAllExchangeRates(): List<ExchangeRateEntity>

    @Upsert
    suspend fun upsertWallet(wallet: WalletEntity)

    @Query("SELECT * FROM wallets WHERE isActive = 1 ORDER BY createdAtEpochMs ASC")
    fun observeActiveWallets(): Flow<List<WalletEntity>>

    @Query("SELECT * FROM wallets")
    suspend fun getAllWallets(): List<WalletEntity>

    @Query("SELECT * FROM wallets WHERE id = :id")
    suspend fun getWalletById(id: String): WalletEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWalletAllowedOwner(link: WalletAllowedOwnerEntity)

    @Query("DELETE FROM wallet_allowed_owners WHERE walletId = :walletId")
    suspend fun clearWalletAllowedOwners(walletId: String)

    @Query("SELECT * FROM wallet_allowed_owners")
    fun observeWalletAllowedOwners(): Flow<List<WalletAllowedOwnerEntity>>

    @Query("SELECT * FROM wallet_allowed_owners")
    suspend fun getAllWalletAllowedOwners(): List<WalletAllowedOwnerEntity>

    @Query("SELECT ownerId FROM wallet_allowed_owners WHERE walletId = :walletId")
    suspend fun getAllowedOwnerIds(walletId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAccount(account: AccountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAuditLog(log: AuditLogEntity)

    @Query("SELECT * FROM audit_logs ORDER BY createdAtEpochMs DESC LIMIT 300")
    fun observeAuditLogs(): Flow<List<AuditLogEntity>>

    @Upsert
    suspend fun upsertIntegrityConflict(conflict: IntegrityConflictEntity)

    @Query("SELECT * FROM integrity_conflicts WHERE isResolved = 0 ORDER BY detectedAtEpochMs DESC")
    fun observeUnresolvedIntegrityConflicts(): Flow<List<IntegrityConflictEntity>>

    @Query("SELECT * FROM integrity_conflicts WHERE isResolved = 0 ORDER BY detectedAtEpochMs DESC")
    suspend fun getUnresolvedIntegrityConflicts(): List<IntegrityConflictEntity>

    @Query("SELECT * FROM integrity_conflicts ORDER BY detectedAtEpochMs DESC")
    suspend fun getAllIntegrityConflictsOnce(): List<IntegrityConflictEntity>

    @Query("SELECT COUNT(*) FROM integrity_conflicts WHERE isResolved = 0 AND tableName = :tableName AND recordId = :recordId")
    suspend fun countUnresolvedConflictsForRecord(tableName: String, recordId: String): Int
}

@Dao
interface LedgerDao {
    @Query("SELECT * FROM financial_transactions WHERE idempotencyKey = :key LIMIT 1")
    suspend fun findByIdempotencyKey(key: String): FinancialTransactionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransaction(tx: FinancialTransactionEntity)

    @Update
    suspend fun updateTransaction(tx: FinancialTransactionEntity)

    @Query("SELECT * FROM financial_transactions ORDER BY transactionDateEpochMs DESC, createdAtEpochMs DESC")
    fun observeAllTransactions(): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT * FROM financial_transactions WHERE id = :id")
    suspend fun getTransactionById(id: String): FinancialTransactionEntity?

    @Query("SELECT * FROM financial_transactions WHERE companyId = :companyId ORDER BY transactionDateEpochMs DESC")
    fun observeCompanyTransactions(companyId: String): Flow<List<FinancialTransactionEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertJournalEntry(entry: JournalEntryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertJournalLines(lines: List<JournalLineEntity>)

    @Query("SELECT * FROM journal_entries WHERE transactionId = :txId LIMIT 1")
    suspend fun getJournalEntryByTransactionId(txId: String): JournalEntryEntity?

    @Query("SELECT * FROM journal_lines WHERE journalEntryId = :entryId")
    suspend fun getLinesByEntryId(entryId: String): List<JournalLineEntity>

    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT'
    """)
    fun observeAllPostedJournalLines(): Flow<List<JournalLineEntity>>

    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT'
    """)
    suspend fun getAllPostedJournalLines(): List<JournalLineEntity>

    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT' AND je.fiscalYearId = :fiscalYearId
    """)
    suspend fun getPostedJournalLinesForYear(fiscalYearId: String): List<JournalLineEntity>

    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT' AND je.entryDateEpochMs < :beforeEpochMs
    """)
    suspend fun getPostedJournalLinesBefore(beforeEpochMs: Long): List<JournalLineEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertReversalLink(link: ReversalLinkEntity)

    @Query("SELECT * FROM reversal_links WHERE originalTransactionId = :txId LIMIT 1")
    suspend fun getReversalForTransaction(txId: String): ReversalLinkEntity?

    @Query("SELECT * FROM reversal_links")
    suspend fun getAllReversalLinksOnce(): List<ReversalLinkEntity>

    // Operation-level idempotency ledger
    @Query("SELECT * FROM operation_executions WHERE operationKey = :operationKey LIMIT 1")
    suspend fun findOperationByKey(operationKey: String): OperationExecutionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOperationExecution(execution: OperationExecutionEntity)

    @Query("SELECT * FROM operation_executions")
    suspend fun getAllOperationExecutions(): List<OperationExecutionEntity>

    // Exact source allocations for reversals
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransactionAllocations(allocations: List<TransactionAllocationEntity>)

    @Query("SELECT * FROM transaction_allocations WHERE transactionId = :txId")
    suspend fun getTransactionAllocations(txId: String): List<TransactionAllocationEntity>

    @Query("SELECT * FROM transaction_allocations WHERE allocationKind = :kind AND referenceId = :referenceId")
    suspend fun getTransactionAllocationsByReference(kind: String, referenceId: String): List<TransactionAllocationEntity>

    @Query("SELECT * FROM transaction_allocations")
    suspend fun getAllTransactionAllocationsOnce(): List<TransactionAllocationEntity>

    @Query("DELETE FROM transaction_allocations WHERE transactionId = :txId")
    suspend fun deleteTransactionAllocations(txId: String)

    // Targeted indexed balance queries (replaces full-ledger scans on daily writes)
    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT'
          AND jl.accountRole = 'CASH'
          AND jl.ownerId = :ownerId
          AND jl.fundingSourceType = :sourceType
          AND UPPER(jl.currencyCode) = UPPER(:currencyCode)
          AND jl.walletId = :walletId
    """)
    suspend fun getCashLinesForWalletOwnerSource(
        ownerId: String,
        sourceType: com.example.hesabati.core.model.FundingSourceType,
        currencyCode: String,
        walletId: String
    ): List<JournalLineEntity>

    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT'
          AND jl.accountRole = 'CASH'
          AND jl.ownerId = :ownerId
          AND jl.fundingSourceType = :sourceType
          AND UPPER(jl.currencyCode) = UPPER(:currencyCode)
    """)
    suspend fun getCashLinesForOwnerSource(
        ownerId: String,
        sourceType: com.example.hesabati.core.model.FundingSourceType,
        currencyCode: String
    ): List<JournalLineEntity>

    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT'
          AND jl.accountRole = 'CASH'
          AND jl.ownerId = :ownerId
          AND jl.fundingSourceType = :sourceType
          AND UPPER(jl.currencyCode) = UPPER(:currencyCode)
          AND je.entryDateEpochMs < :beforeEpochMs
    """)
    suspend fun getCashLinesForOwnerSourceBefore(
        ownerId: String,
        sourceType: com.example.hesabati.core.model.FundingSourceType,
        currencyCode: String,
        beforeEpochMs: Long
    ): List<JournalLineEntity>

    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT'
          AND jl.walletId = :walletId
    """)
    suspend fun getPostedLinesForWallet(walletId: String): List<JournalLineEntity>

    @Query("""
        SELECT COUNT(*) FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT'
          AND jl.walletId = :walletId
    """)
    suspend fun countPostedLinesForWallet(walletId: String): Int

    @Query("""
        SELECT jl.* FROM journal_lines jl
        INNER JOIN journal_entries je ON jl.journalEntryId = je.id
        INNER JOIN financial_transactions ft ON je.transactionId = ft.id
        WHERE ft.status != 'DRAFT'
          AND jl.accountRole = :role
          AND jl.ownerId = :ownerId
          AND UPPER(jl.currencyCode) = UPPER(:currencyCode)
    """)
    suspend fun getPostedLinesForAccountOwnerCurrency(
        role: com.example.hesabati.core.accounting.AccountRole,
        ownerId: String,
        currencyCode: String
    ): List<JournalLineEntity>

    @Query("""
        SELECT * FROM financial_transactions
        WHERE projectId = :projectId AND status = 'POSTED'
    """)
    suspend fun getPostedTransactionsForProject(projectId: String): List<FinancialTransactionEntity>

    @Query("""
        SELECT * FROM financial_transactions
        WHERE status != 'DRAFT'
        ORDER BY transactionDateEpochMs DESC, createdAtEpochMs DESC
    """)
    suspend fun getAllTransactionsOnce(): List<FinancialTransactionEntity>

    @Query("SELECT * FROM journal_entries")
    suspend fun getAllJournalEntriesOnce(): List<JournalEntryEntity>

    @Query("SELECT * FROM journal_lines")
    suspend fun getAllJournalLinesRawOnce(): List<JournalLineEntity>
}

@Dao
interface ProfessionalDao {
    // Customers
    @Upsert
    suspend fun upsertCustomer(customer: CustomerEntity)

    @Upsert
    suspend fun upsertCompanyCustomerLink(link: CompanyCustomerLinkEntity)

    @Query("SELECT * FROM customers WHERE isActive = 1 ORDER BY fullName ASC")
    fun observeActiveCustomers(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE isActive = 1 AND (normalizedSearchName LIKE '%' || :q || '%' OR normalizedPrimaryPhone LIKE '%' || :q || '%') ORDER BY fullName ASC LIMIT 80")
    fun searchCustomers(q: String): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE normalizedPrimaryPhone = :phone AND :phone != '' LIMIT 1")
    suspend fun findCustomerByPhone(phone: String): CustomerEntity?

    @Query("SELECT * FROM customers WHERE normalizedSearchName = :normName LIMIT 1")
    suspend fun findCustomerByNormalizedName(normName: String): CustomerEntity?

    @Query("SELECT * FROM customers WHERE id = :id")
    suspend fun getCustomerById(id: String): CustomerEntity?

    @Query("SELECT * FROM company_customers")
    fun observeCompanyCustomerLinks(): Flow<List<CompanyCustomerLinkEntity>>

    @Query("SELECT * FROM company_customers WHERE companyId = :companyId AND customerId = :customerId LIMIT 1")
    suspend fun getCompanyCustomerLink(companyId: String, customerId: String): CompanyCustomerLinkEntity?

    @Upsert
    suspend fun insertImportBatch(batch: CustomerImportBatchEntity)

    @Query("SELECT * FROM customer_import_batches ORDER BY createdAtEpochMs DESC LIMIT 20")
    fun observeImportBatches(): Flow<List<CustomerImportBatchEntity>>

    // Advances
    @Upsert
    suspend fun upsertAdvance(advance: AdvanceEntity)

    @Query("SELECT * FROM advances ORDER BY receivedAtEpochMs DESC")
    fun observeAllAdvances(): Flow<List<AdvanceEntity>>

    @Query("SELECT * FROM advances WHERE companyId = :companyId ORDER BY receivedAtEpochMs DESC")
    fun observeCompanyAdvances(companyId: String): Flow<List<AdvanceEntity>>

    @Query("SELECT * FROM advances WHERE id = :id")
    suspend fun getAdvanceById(id: String): AdvanceEntity?

    @Query("SELECT * FROM advances WHERE transactionId = :txId LIMIT 1")
    suspend fun getAdvanceByTransactionId(txId: String): AdvanceEntity?

    @Query("DELETE FROM advances WHERE id = :id")
    suspend fun deleteAdvanceById(id: String)

    @Query("""
        SELECT a.* FROM advances a
        LEFT JOIN financial_transactions ft ON a.transactionId = ft.id
        WHERE a.companyId = :companyId AND a.currencyCode = :currency
          AND (ft.status IS NULL OR ft.status != 'REVERSED')
        ORDER BY a.receivedAtEpochMs ASC
    """)
    suspend fun getCompanyAdvancesForCurrency(companyId: String, currency: String): List<AdvanceEntity>

    // Collections
    @Upsert
    suspend fun upsertCollection(collection: CollectionEntity)

    @Query("SELECT * FROM collections ORDER BY collectedAtEpochMs DESC")
    fun observeAllCollections(): Flow<List<CollectionEntity>>

    @Query("SELECT * FROM collections WHERE companyId = :companyId ORDER BY collectedAtEpochMs DESC")
    fun observeCompanyCollections(companyId: String): Flow<List<CollectionEntity>>

    @Query("SELECT * FROM collections WHERE id = :id")
    suspend fun getCollectionById(id: String): CollectionEntity?

    @Query("SELECT * FROM collections WHERE transactionId = :txId LIMIT 1")
    suspend fun getCollectionByTransactionId(txId: String): CollectionEntity?

    @Query("DELETE FROM collections WHERE id = :id")
    suspend fun deleteCollectionById(id: String)

    @Query("""
        SELECT c.* FROM collections c
        LEFT JOIN financial_transactions ft ON c.transactionId = ft.id
        WHERE c.companyId = :companyId AND c.currencyCode = :currency
          AND (ft.status IS NULL OR ft.status != 'REVERSED')
        ORDER BY c.collectedAtEpochMs ASC
    """)
    suspend fun getCompanyCollectionsForCurrency(companyId: String, currency: String): List<CollectionEntity>

    // Company Expenses & Splits
    @Upsert
    suspend fun upsertCompanyExpense(expense: CompanyExpenseEntity)

    @Upsert
    suspend fun insertExpenseFundingSplits(splits: List<ExpenseFundingSplitEntity>)

    @Update
    suspend fun updateExpenseFundingSplit(split: ExpenseFundingSplitEntity)

    @Query("SELECT * FROM company_expenses ORDER BY expenseDateEpochMs DESC")
    fun observeAllCompanyExpenses(): Flow<List<CompanyExpenseEntity>>

    @Query("SELECT * FROM company_expenses WHERE companyId = :companyId ORDER BY expenseDateEpochMs DESC")
    fun observeCompanyExpenses(companyId: String): Flow<List<CompanyExpenseEntity>>

    @Query("SELECT * FROM company_expenses WHERE id = :id")
    suspend fun getCompanyExpenseById(id: String): CompanyExpenseEntity?

    @Query("SELECT * FROM company_expenses WHERE transactionId = :txId LIMIT 1")
    suspend fun getCompanyExpenseByTransactionId(txId: String): CompanyExpenseEntity?

    @Query("DELETE FROM company_expenses WHERE id = :id")
    suspend fun deleteCompanyExpenseById(id: String)

    @Query("SELECT * FROM expense_funding_splits")
    fun observeAllExpenseSplits(): Flow<List<ExpenseFundingSplitEntity>>

    @Query("SELECT * FROM expense_funding_splits WHERE companyExpenseId = :expenseId")
    suspend fun getSplitsForExpense(expenseId: String): List<ExpenseFundingSplitEntity>

    @Query("SELECT * FROM expense_funding_splits WHERE id = :id")
    suspend fun getExpenseSplitById(id: String): ExpenseFundingSplitEntity?

    @Query("""
        SELECT efs.* FROM expense_funding_splits efs
        INNER JOIN company_expenses ce ON efs.companyExpenseId = ce.id
        LEFT JOIN financial_transactions ft ON ce.transactionId = ft.id
        WHERE ce.companyId = :companyId AND ce.currencyCode = :currencyCode
          AND (ft.status IS NULL OR ft.status != 'REVERSED')
        ORDER BY ce.expenseDateEpochMs ASC
    """)
    suspend fun getCompanyExpenseSplitsForCurrency(companyId: String, currencyCode: String): List<ExpenseFundingSplitEntity>

    // Handovers
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHandover(handover: HandoverEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHandoverAllocations(allocations: List<HandoverAllocationEntity>)

    @Query("SELECT * FROM handovers ORDER BY handedOverAtEpochMs DESC")
    fun observeAllHandovers(): Flow<List<HandoverEntity>>

    @Query("SELECT * FROM handovers WHERE companyId = :companyId ORDER BY handedOverAtEpochMs DESC")
    fun observeCompanyHandovers(companyId: String): Flow<List<HandoverEntity>>

    @Query("SELECT * FROM handovers WHERE transactionId = :txId LIMIT 1")
    suspend fun getHandoverByTransactionId(txId: String): HandoverEntity?

    @Query("SELECT * FROM handover_allocations WHERE handoverId = :handoverId")
    suspend fun getHandoverAllocations(handoverId: String): List<HandoverAllocationEntity>

    @Query("DELETE FROM handovers WHERE id = :id")
    suspend fun deleteHandoverById(id: String)

    // Settlements & Confirmations
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSettlement(settlement: SettlementEntity)

    @Update
    suspend fun updateSettlement(settlement: SettlementEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSettlementItems(items: List<SettlementItemEntity>)

    @Query("SELECT * FROM settlements WHERE transactionId = :txId LIMIT 1")
    suspend fun getSettlementByTransactionId(txId: String): SettlementEntity?

    @Query("SELECT * FROM settlements WHERE intercompanyFinancingId = :financingId ORDER BY recordedAtEpochMs DESC")
    suspend fun getSettlementsByFinancingId(financingId: String): List<SettlementEntity>

    @Query("SELECT * FROM settlements WHERE expenseSplitId = :splitId ORDER BY recordedAtEpochMs DESC")
    suspend fun getSettlementsByExpenseSplitId(splitId: String): List<SettlementEntity>

    @Query("SELECT * FROM settlement_items WHERE settlementId = :settlementId")
    suspend fun getSettlementItems(settlementId: String): List<SettlementItemEntity>

    @Query("DELETE FROM settlements WHERE id = :id")
    suspend fun deleteSettlementById(id: String)

    @Query("SELECT * FROM settlements ORDER BY recordedAtEpochMs DESC")
    fun observeAllSettlements(): Flow<List<SettlementEntity>>

    @Query("SELECT * FROM settlements WHERE companyId = :companyId ORDER BY recordedAtEpochMs DESC")
    fun observeCompanySettlements(companyId: String): Flow<List<SettlementEntity>>

    @Query("""
        SELECT a.* FROM advances a
        LEFT JOIN financial_transactions ft ON a.transactionId = ft.id
        WHERE a.companyId = :companyId AND a.walletId = :walletId AND UPPER(a.currencyCode) = UPPER(:currency)
          AND (ft.status IS NULL OR ft.status != 'REVERSED')
        ORDER BY a.receivedAtEpochMs ASC
    """)
    suspend fun getCompanyAdvancesForWalletAndCurrency(companyId: String, walletId: String, currency: String): List<AdvanceEntity>

    @Query("""
        SELECT c.* FROM collections c
        LEFT JOIN financial_transactions ft ON c.transactionId = ft.id
        WHERE c.companyId = :companyId AND c.walletId = :walletId AND UPPER(c.currencyCode) = UPPER(:currency)
          AND (ft.status IS NULL OR ft.status != 'REVERSED')
        ORDER BY c.collectedAtEpochMs ASC
    """)
    suspend fun getCompanyCollectionsForWalletAndCurrency(companyId: String, walletId: String, currency: String): List<CollectionEntity>

    @Query("SELECT * FROM advances")
    suspend fun getAllAdvancesOnce(): List<AdvanceEntity>

    @Query("SELECT * FROM collections")
    suspend fun getAllCollectionsOnce(): List<CollectionEntity>

    @Query("SELECT * FROM company_expenses")
    suspend fun getAllCompanyExpensesOnce(): List<CompanyExpenseEntity>

    @Query("SELECT * FROM expense_funding_splits")
    suspend fun getAllExpenseSplitsOnce(): List<ExpenseFundingSplitEntity>

    @Query("SELECT * FROM settlements WHERE id = :id")
    suspend fun getSettlementById(id: String): SettlementEntity?

    @Query("SELECT * FROM settlements")
    suspend fun getAllSettlementsOnce(): List<SettlementEntity>

    @Query("SELECT * FROM settlement_items")
    suspend fun getAllSettlementItemsOnce(): List<SettlementItemEntity>

    @Upsert
    suspend fun upsertIntercompanyFinancing(entity: IntercompanyFinancingEntity)

    @Query("SELECT * FROM intercompany_financings ORDER BY createdAtEpochMs DESC")
    fun observeAllIntercompanyFinancings(): Flow<List<IntercompanyFinancingEntity>>

    @Query("SELECT * FROM intercompany_financings")
    suspend fun getAllIntercompanyFinancingsOnce(): List<IntercompanyFinancingEntity>

    @Query("SELECT * FROM intercompany_financings WHERE id = :id")
    suspend fun getIntercompanyFinancingById(id: String): IntercompanyFinancingEntity?

    @Query("SELECT * FROM intercompany_financings WHERE transactionId = :txId")
    suspend fun getIntercompanyFinancingsByTransactionId(txId: String): List<IntercompanyFinancingEntity>

    @Query("SELECT * FROM intercompany_financings WHERE expenseSplitId = :splitId LIMIT 1")
    suspend fun getIntercompanyFinancingBySplitId(splitId: String): IntercompanyFinancingEntity?

    @Upsert
    suspend fun upsertIntercompanySettlement(entity: IntercompanySettlementEntity)

    @Query("SELECT * FROM intercompany_settlements ORDER BY settledAtEpochMs DESC")
    fun observeAllIntercompanySettlements(): Flow<List<IntercompanySettlementEntity>>

    @Query("SELECT * FROM intercompany_settlements")
    suspend fun getAllIntercompanySettlementsOnce(): List<IntercompanySettlementEntity>

    @Query("SELECT * FROM intercompany_settlements WHERE financingId = :financingId")
    suspend fun getSettlementsForFinancing(financingId: String): List<IntercompanySettlementEntity>

    @Query("SELECT * FROM intercompany_settlements WHERE settlementTransactionId = :txId LIMIT 1")
    suspend fun getIntercompanySettlementByTransactionId(txId: String): IntercompanySettlementEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAccountantConfirmation(confirmation: AccountantConfirmationEntity)

    @Query("SELECT * FROM accountant_confirmations WHERE companyId = :companyId ORDER BY confirmedAtEpochMs DESC")
    fun observeCompanyConfirmations(companyId: String): Flow<List<AccountantConfirmationEntity>>

    // Exact wallet-level source custody allocations (FIX 22)
    @Upsert
    suspend fun upsertCustodyWalletAllocation(allocation: CustodySourceWalletAllocationEntity)

    @Query("""
        SELECT * FROM custody_source_wallet_allocations
        WHERE sourceType = :sourceType
          AND sourceRecordId = :sourceRecordId
          AND walletId = :walletId
          AND UPPER(currencyCode) = UPPER(:currencyCode)
        LIMIT 1
    """)
    suspend fun getCustodyWalletAllocation(
        sourceType: com.example.hesabati.core.model.FundingSourceType,
        sourceRecordId: String,
        walletId: String,
        currencyCode: String
    ): CustodySourceWalletAllocationEntity?

    @Query("""
        SELECT * FROM custody_source_wallet_allocations
        WHERE companyId = :companyId
          AND walletId = :walletId
          AND sourceType = :sourceType
          AND UPPER(currencyCode) = UPPER(:currencyCode)
        ORDER BY createdAtEpochMs ASC, id ASC
    """)
    suspend fun getCustodyWalletAllocationsForWallet(
        companyId: String,
        walletId: String,
        sourceType: com.example.hesabati.core.model.FundingSourceType,
        currencyCode: String
    ): List<CustodySourceWalletAllocationEntity>

    @Query("""
        SELECT * FROM custody_source_wallet_allocations
        WHERE sourceType = :sourceType AND sourceRecordId = :sourceRecordId
        ORDER BY createdAtEpochMs ASC, id ASC
    """)
    suspend fun getCustodyWalletAllocationsForSource(
        sourceType: com.example.hesabati.core.model.FundingSourceType,
        sourceRecordId: String
    ): List<CustodySourceWalletAllocationEntity>

    @Query("SELECT * FROM custody_source_wallet_allocations")
    suspend fun getAllCustodyWalletAllocationsOnce(): List<CustodySourceWalletAllocationEntity>
}

@Dao
interface PersonalWealthDao {
    // Categories
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategories(categories: List<PersonalCategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategory(category: PersonalCategoryEntity)

    @Query("SELECT * FROM personal_categories WHERE isActive = 1 ORDER BY isIncome ASC, nameAr ASC")
    fun observeCategories(): Flow<List<PersonalCategoryEntity>>

    // Recurring Obligations
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertObligation(obligation: RecurringObligationEntity)

    @Query("SELECT * FROM recurring_obligations WHERE isActive = 1 ORDER BY dayOfMonth ASC")
    fun observeObligations(): Flow<List<RecurringObligationEntity>>

    @Query("DELETE FROM recurring_obligations WHERE id = :id")
    suspend fun deleteObligation(id: String)

    // Budgets
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBudget(budget: BudgetEntity)

    @Query("SELECT * FROM budgets ORDER BY monthKey DESC, categoryNameAr ASC")
    fun observeBudgets(): Flow<List<BudgetEntity>>

    @Query("DELETE FROM budgets WHERE id = :id")
    suspend fun deleteBudget(id: String)

    // Saving Goals
    @Upsert
    suspend fun upsertSavingGoal(goal: SavingGoalEntity)

    @Upsert
    suspend fun insertSavingAllocation(allocation: SavingAllocationEntity)

    @Query("SELECT * FROM saving_goals ORDER BY priority ASC, createdAtEpochMs ASC")
    fun observeSavingGoals(): Flow<List<SavingGoalEntity>>

    @Query("SELECT * FROM saving_goals")
    suspend fun getAllSavingGoals(): List<SavingGoalEntity>

    @Query("SELECT * FROM saving_goals WHERE id = :id")
    suspend fun getSavingGoalById(id: String): SavingGoalEntity?

    // Projects
    @Upsert
    suspend fun upsertProject(project: ProjectEntity)

    @Query("SELECT * FROM projects ORDER BY createdAtEpochMs DESC")
    fun observeProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY createdAtEpochMs DESC")
    suspend fun getAllProjectsOnce(): List<ProjectEntity>

    // Gold
    @Upsert
    suspend fun upsertGoldLot(lot: GoldLotEntity)

    @Query("SELECT * FROM gold_lots WHERE isReversed = 0 ORDER BY acquiredAtEpochMs ASC")
    fun observeGoldLots(): Flow<List<GoldLotEntity>>

    @Query("SELECT * FROM gold_lots WHERE isReversed = 0 ORDER BY acquiredAtEpochMs ASC")
    suspend fun getAllGoldLots(): List<GoldLotEntity>

    @Query("SELECT * FROM gold_lots ORDER BY acquiredAtEpochMs ASC")
    suspend fun getAllGoldLotsIncludingReversed(): List<GoldLotEntity>

    @Query("SELECT * FROM gold_lots WHERE id = :id")
    suspend fun getGoldLotById(id: String): GoldLotEntity?

    @Query("SELECT * FROM gold_lots WHERE transactionId = :txId LIMIT 1")
    suspend fun getGoldLotByTransactionId(txId: String): GoldLotEntity?

    @Upsert
    suspend fun insertGoldDisposals(disposals: List<GoldDisposalEntity>)

    @Update
    suspend fun updateGoldDisposal(disposal: GoldDisposalEntity)

    @Query("SELECT * FROM gold_disposals WHERE isReversed = 0 ORDER BY soldAtEpochMs DESC")
    fun observeGoldDisposals(): Flow<List<GoldDisposalEntity>>

    @Query("SELECT * FROM gold_disposals WHERE transactionId = :txId")
    suspend fun getGoldDisposalsByTransactionId(txId: String): List<GoldDisposalEntity>

    @Query("SELECT * FROM gold_disposals WHERE goldLotId = :lotId AND isReversed = 0")
    suspend fun getActiveGoldDisposalsForLot(lotId: String): List<GoldDisposalEntity>

    @Query("SELECT * FROM gold_disposals")
    suspend fun getAllGoldDisposalsOnce(): List<GoldDisposalEntity>

    @Upsert
    suspend fun insertGoldPrice(price: GoldPriceEntity)

    @Query("SELECT * FROM gold_prices ORDER BY effectiveDateEpochMs DESC")
    fun observeGoldPrices(): Flow<List<GoldPriceEntity>>

    // Debts
    @Upsert
    suspend fun upsertDebt(debt: DebtEntity)

    @Upsert
    suspend fun insertDebtPayment(payment: DebtPaymentEntity)

    @Update
    suspend fun updateDebtPayment(payment: DebtPaymentEntity)

    @Query("SELECT * FROM debts WHERE isReversed = 0 ORDER BY dueDateEpochMs ASC, createdAtEpochMs DESC")
    fun observeDebts(): Flow<List<DebtEntity>>

    @Query("SELECT * FROM debts")
    suspend fun getAllDebtsOnce(): List<DebtEntity>

    @Query("SELECT * FROM debts WHERE id = :id")
    suspend fun getDebtById(id: String): DebtEntity?

    @Query("SELECT * FROM debts WHERE transactionId = :txId LIMIT 1")
    suspend fun getDebtByTransactionId(txId: String): DebtEntity?

    @Query("SELECT * FROM debt_payments WHERE debtId = :debtId AND isReversed = 0 ORDER BY paidAtEpochMs DESC")
    fun observeDebtPayments(debtId: String): Flow<List<DebtPaymentEntity>>

    @Query("SELECT * FROM debt_payments WHERE debtId = :debtId AND isReversed = 0 ORDER BY paidAtEpochMs DESC")
    suspend fun getActiveDebtPaymentsForDebt(debtId: String): List<DebtPaymentEntity>

    @Query("SELECT * FROM debt_payments WHERE transactionId = :txId LIMIT 1")
    suspend fun getDebtPaymentByTransactionId(txId: String): DebtPaymentEntity?

    @Query("SELECT * FROM debt_payments WHERE isReversed = 0 ORDER BY paidAtEpochMs DESC")
    fun observeAllDebtPayments(): Flow<List<DebtPaymentEntity>>

    @Query("SELECT * FROM debt_payments")
    suspend fun getAllDebtPaymentsOnce(): List<DebtPaymentEntity>
}

@Dao
interface ClosingReportingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReconciliation(rec: ReconciliationEntity)

    @Query("SELECT * FROM reconciliations ORDER BY reconciledAtEpochMs DESC")
    fun observeReconciliations(): Flow<List<ReconciliationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDailyClosing(closing: DailyClosingEntity)

    @Query("SELECT * FROM daily_closings ORDER BY closingDateKey DESC")
    fun observeDailyClosings(): Flow<List<DailyClosingEntity>>

    @Query("SELECT * FROM daily_closings WHERE scopeKey = :scope AND closingDateKey = :dateKey LIMIT 1")
    suspend fun getDailyClosing(scope: String, dateKey: String): DailyClosingEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertYearClosing(closing: YearClosingEntity)

    @Query("SELECT * FROM year_closings ORDER BY closedAtEpochMs DESC")
    fun observeYearClosings(): Flow<List<YearClosingEntity>>

    @Query("SELECT * FROM year_closings WHERE fiscalYearId = :fiscalYearId LIMIT 1")
    suspend fun getYearClosingByFiscalYear(fiscalYearId: String): YearClosingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReportSnapshot(snapshot: ReportSnapshotEntity)

    @Query("SELECT * FROM report_snapshots ORDER BY createdAtEpochMs DESC LIMIT 100")
    fun observeReportSnapshots(): Flow<List<ReportSnapshotEntity>>

    @Query("SELECT * FROM report_snapshots WHERE id = :id")
    suspend fun getReportSnapshotById(id: String): ReportSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShareHistory(history: ShareHistoryEntity)

    @Query("SELECT * FROM share_history ORDER BY sharedAtEpochMs DESC LIMIT 100")
    fun observeShareHistory(): Flow<List<ShareHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBackupHistory(backup: BackupHistoryEntity)

    @Update
    suspend fun updateBackupHistory(backup: BackupHistoryEntity)

    @Query("SELECT * FROM backup_history WHERE id = :id LIMIT 1")
    suspend fun getBackupHistoryById(id: String): BackupHistoryEntity?

    @Query("SELECT * FROM backup_history WHERE cloudExportStatus IN ('CLOUD_PENDING', 'CLOUD_FAILED') ORDER BY createdAtEpochMs ASC")
    suspend fun getPendingCloudBackups(): List<BackupHistoryEntity>

    @Query("SELECT * FROM backup_history ORDER BY createdAtEpochMs DESC")
    fun observeBackupHistory(): Flow<List<BackupHistoryEntity>>

    @Query("SELECT * FROM backup_history ORDER BY createdAtEpochMs DESC")
    suspend fun getAllBackupHistory(): List<BackupHistoryEntity>

    @Query("DELETE FROM backup_history WHERE id = :id")
    suspend fun deleteBackupHistory(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFavoriteTemplate(template: FavoriteTemplateEntity)

    @Query("SELECT * FROM favorite_templates ORDER BY title ASC")
    fun observeFavoriteTemplates(): Flow<List<FavoriteTemplateEntity>>

    @Query("DELETE FROM favorite_templates WHERE id = :id")
    suspend fun deleteFavoriteTemplate(id: String)
}
