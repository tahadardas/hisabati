package com.example.hesabati.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.model.AccountType
import com.example.hesabati.core.model.ConfirmationStage
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.DebtStatus
import com.example.hesabati.core.model.FiscalYearStatus
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.GoldAssetType
import com.example.hesabati.core.model.GoldDisposalMethod
import com.example.hesabati.core.model.OwnerType
import com.example.hesabati.core.model.PaymentMethod
import com.example.hesabati.core.model.ReportType
import com.example.hesabati.core.model.SettlementType
import com.example.hesabati.core.model.TransactionStatus
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.model.WalletAccessMode
import com.example.hesabati.core.model.WalletType
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.math.BigDecimal

class HesabatiTypeConverters {
    @TypeConverter
    fun fromBigDecimal(value: BigDecimal?): String? = value?.stripTrailingZeros()?.let {
        if (it.compareTo(BigDecimal.ZERO) == 0) "0" else it.toPlainString()
    }

    @TypeConverter
    fun toBigDecimal(value: String?): BigDecimal? = value?.let { BigDecimal(it) }

    @TypeConverter fun fromOwnerType(v: OwnerType): String = v.name
    @TypeConverter fun toOwnerType(v: String): OwnerType = OwnerType.valueOf(v)

    @TypeConverter fun fromFiscalYearStatus(v: FiscalYearStatus): String = v.name
    @TypeConverter fun toFiscalYearStatus(v: String): FiscalYearStatus = FiscalYearStatus.valueOf(v)

    @TypeConverter fun fromWalletType(v: WalletType): String = v.name
    @TypeConverter fun toWalletType(v: String): WalletType = WalletType.valueOf(v)

    @TypeConverter fun fromWalletAccessMode(v: WalletAccessMode): String = v.name
    @TypeConverter fun toWalletAccessMode(v: String): WalletAccessMode = WalletAccessMode.valueOf(v)

    @TypeConverter fun fromAccountRole(v: AccountRole): String = v.name
    @TypeConverter fun toAccountRole(v: String): AccountRole = AccountRole.valueOf(v)

    @TypeConverter fun fromAccountType(v: AccountType): String = v.name
    @TypeConverter fun toAccountType(v: String): AccountType = AccountType.valueOf(v)

    @TypeConverter fun fromTransactionType(v: TransactionType): String = v.name
    @TypeConverter fun toTransactionType(v: String): TransactionType = TransactionType.valueOf(v)

    @TypeConverter fun fromTransactionStatus(v: TransactionStatus): String = v.name
    @TypeConverter fun toTransactionStatus(v: String): TransactionStatus = TransactionStatus.valueOf(v)

    @TypeConverter fun fromFundingSourceType(v: FundingSourceType?): String? = v?.name
    @TypeConverter fun toFundingSourceType(v: String?): FundingSourceType? = v?.let { FundingSourceType.valueOf(it) }

    @TypeConverter fun fromPaymentMethod(v: PaymentMethod): String = v.name
    @TypeConverter fun toPaymentMethod(v: String): PaymentMethod = PaymentMethod.valueOf(v)

    @TypeConverter fun fromSettlementType(v: SettlementType): String = v.name
    @TypeConverter fun toSettlementType(v: String): SettlementType = SettlementType.valueOf(v)

    @TypeConverter fun fromConfirmationStage(v: ConfirmationStage): String = v.name
    @TypeConverter fun toConfirmationStage(v: String): ConfirmationStage = ConfirmationStage.valueOf(v)

    @TypeConverter fun fromGoldAssetType(v: GoldAssetType): String = v.name
    @TypeConverter fun toGoldAssetType(v: String): GoldAssetType = GoldAssetType.valueOf(v)

    @TypeConverter fun fromGoldDisposalMethod(v: GoldDisposalMethod): String = v.name
    @TypeConverter fun toGoldDisposalMethod(v: String): GoldDisposalMethod = GoldDisposalMethod.valueOf(v)

    @TypeConverter fun fromDebtDirection(v: DebtDirection): String = v.name
    @TypeConverter fun toDebtDirection(v: String): DebtDirection = DebtDirection.valueOf(v)

    @TypeConverter fun fromDebtStatus(v: DebtStatus): String = v.name
    @TypeConverter fun toDebtStatus(v: String): DebtStatus = DebtStatus.valueOf(v)

    @TypeConverter fun fromReportType(v: ReportType): String = v.name
    @TypeConverter fun toReportType(v: String): ReportType = ReportType.valueOf(v)
}

@Database(
    entities = [
        OwnerEntity::class,
        CompanyEntity::class,
        AccountantEntity::class,
        FiscalYearEntity::class,
        DocumentSequenceEntity::class,
        CustomerEntity::class,
        CompanyCustomerLinkEntity::class,
        CustomerImportBatchEntity::class,
        WalletEntity::class,
        WalletAllowedOwnerEntity::class,
        CurrencyEntity::class,
        ExchangeRateEntity::class,
        AccountEntity::class,
        FinancialTransactionEntity::class,
        JournalEntryEntity::class,
        JournalLineEntity::class,
        ReversalLinkEntity::class,
        OperationExecutionEntity::class,
        TransactionAllocationEntity::class,
        AdvanceEntity::class,
        CollectionEntity::class,
        CompanyExpenseEntity::class,
        ExpenseFundingSplitEntity::class,
        IntercompanyFinancingEntity::class,
        IntercompanySettlementEntity::class,
        HandoverEntity::class,
        HandoverAllocationEntity::class,
        SettlementEntity::class,
        SettlementItemEntity::class,
        AccountantConfirmationEntity::class,
        PersonalCategoryEntity::class,
        RecurringObligationEntity::class,
        BudgetEntity::class,
        SavingGoalEntity::class,
        SavingAllocationEntity::class,
        ProjectEntity::class,
        GoldLotEntity::class,
        GoldDisposalEntity::class,
        GoldPriceEntity::class,
        DebtEntity::class,
        DebtPaymentEntity::class,
        ReconciliationEntity::class,
        DailyClosingEntity::class,
        YearClosingEntity::class,
        ReportSnapshotEntity::class,
        ShareHistoryEntity::class,
        AuditLogEntity::class,
        BackupHistoryEntity::class,
        FavoriteTemplateEntity::class
    ],
    version = HesabatiDatabase.SCHEMA_VERSION,
    exportSchema = true
)
@TypeConverters(HesabatiTypeConverters::class)
abstract class HesabatiDatabase : RoomDatabase() {
    abstract fun coreAdminDao(): CoreAdminDao
    abstract fun ledgerDao(): LedgerDao
    abstract fun professionalDao(): ProfessionalDao
    abstract fun personalWealthDao(): PersonalWealthDao
    abstract fun closingReportingDao(): ClosingReportingDao

    data class WalCheckpointResult(
        val busy: Int,
        val logFrames: Int,
        val checkpointedFrames: Int
    ) {
        val isClean: Boolean get() = busy == 0
    }

    /**
     * Flushes SQLite WAL safely into the main database file prior to creating an encrypted backup,
     * returning the SQLite checkpoint diagnostics so callers can verify busy == 0.
     */
    fun checkpointWal(): WalCheckpointResult {
        return openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
            if (cursor.moveToFirst() && cursor.columnCount >= 3) {
                WalCheckpointResult(
                    busy = cursor.getInt(0),
                    logFrames = cursor.getInt(1),
                    checkpointedFrames = cursor.getInt(2)
                )
            } else {
                WalCheckpointResult(busy = 0, logFrames = 0, checkpointedFrames = 0)
            }
        }
    }

    companion object {
        const val DB_NAME = "hesabati_encrypted.db"
        const val SCHEMA_VERSION = 3

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE debts ADD COLUMN documentNumber TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE debts ADD COLUMN counterpartyNationalId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE debts ADD COLUMN witnessName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE debts ADD COLUMN witnessPhone TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE debts ADD COLUMN handoverMethod TEXT NOT NULL DEFAULT 'نقداً باليد'")
                db.execSQL("ALTER TABLE debts ADD COLUMN proofSentAtEpochMs INTEGER")
                db.execSQL("ALTER TABLE debts ADD COLUMN proofConfirmedAtEpochMs INTEGER")
                db.execSQL("ALTER TABLE debts ADD COLUMN proofConfirmationNote TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * Non-destructive Schema v2 -> v3 migration:
         * - Adds operation_executions (operation-level idempotency with request fingerprinting)
         * - Adds transaction_allocations (exact audit trail for custody salary/bonus, refunds, intercompany)
         * - Adds intercompany_financings & intercompany_settlements (full OTHER_COMPANY_EXCEPTION lifecycle)
         * - Adds gold remainingNonGoldWeightGrams, remainingBookCost, isReversed, disposal karat/net/FX columns
         * - Adds split rejectedAmount, debt/debt_payment/settlement isReversed flags
         * - Adds composite & unique performance/integrity indexes after safe data audit
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. New core tables
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `operation_executions` (
                        `operationKey` TEXT NOT NULL,
                        `operationType` TEXT NOT NULL,
                        `requestFingerprint` TEXT NOT NULL,
                        `transactionId` TEXT,
                        `resultEntityId` TEXT,
                        `resultPayload` TEXT NOT NULL,
                        `completedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`operationKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_executions_operationType` ON `operation_executions` (`operationType`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_operation_executions_transactionId` ON `operation_executions` (`transactionId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transaction_allocations` (
                        `id` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `allocationKind` TEXT NOT NULL,
                        `companyId` TEXT,
                        `walletId` TEXT,
                        `sourceType` TEXT,
                        `advanceId` TEXT,
                        `collectionId` TEXT,
                        `amount` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_transactionId` ON `transaction_allocations` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_allocationKind` ON `transaction_allocations` (`allocationKind`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_advanceId` ON `transaction_allocations` (`advanceId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_collectionId` ON `transaction_allocations` (`collectionId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `intercompany_financings` (
                        `id` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `expenseId` TEXT,
                        `expenseSplitId` TEXT,
                        `lenderCompanyId` TEXT NOT NULL,
                        `borrowerCompanyId` TEXT NOT NULL,
                        `lenderOwnerId` TEXT NOT NULL,
                        `borrowerOwnerId` TEXT NOT NULL,
                        `walletId` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `advanceId` TEXT,
                        `collectionId` TEXT,
                        `amount` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `approvedAmount` TEXT NOT NULL,
                        `settledAmount` TEXT NOT NULL,
                        `isReversed` INTEGER NOT NULL,
                        `notes` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intercompany_financings_transactionId` ON `intercompany_financings` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intercompany_financings_lenderCompanyId` ON `intercompany_financings` (`lenderCompanyId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intercompany_financings_borrowerCompanyId` ON `intercompany_financings` (`borrowerCompanyId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intercompany_financings_expenseId` ON `intercompany_financings` (`expenseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intercompany_financings_expenseSplitId` ON `intercompany_financings` (`expenseSplitId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `intercompany_settlements` (
                        `id` TEXT NOT NULL,
                        `financingId` TEXT NOT NULL,
                        `settlementTransactionId` TEXT NOT NULL,
                        `debtorWalletId` TEXT NOT NULL,
                        `creditorWalletId` TEXT NOT NULL,
                        `debtorSourceType` TEXT NOT NULL,
                        `creditorSourceType` TEXT NOT NULL,
                        `amount` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `isReversed` INTEGER NOT NULL,
                        `notes` TEXT NOT NULL,
                        `settledAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`financingId`) REFERENCES `intercompany_financings`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_intercompany_settlements_financingId` ON `intercompany_settlements` (`financingId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_intercompany_settlements_settlementTransactionId` ON `intercompany_settlements` (`settlementTransactionId`)")

                // 2. Extend existing tables non-destructively
                db.execSQL("ALTER TABLE expense_funding_splits ADD COLUMN rejectedAmount TEXT NOT NULL DEFAULT '0'")
                db.execSQL("ALTER TABLE settlements ADD COLUMN isReversed INTEGER NOT NULL DEFAULT 0")

                db.execSQL("ALTER TABLE gold_lots ADD COLUMN remainingNonGoldWeightGrams TEXT NOT NULL DEFAULT '0'")
                db.execSQL("ALTER TABLE gold_lots ADD COLUMN remainingBookCost TEXT NOT NULL DEFAULT '0'")
                db.execSQL("ALTER TABLE gold_lots ADD COLUMN isReversed INTEGER NOT NULL DEFAULT 0")

                // Backfill gold_lots remainingNonGoldWeightGrams & remainingBookCost using exact BigDecimal in Kotlin
                db.query("SELECT id, originalGrossWeightGrams, remainingGrossWeightGrams, nonGoldWeightGrams, purchasePrice, craftingFee, commission FROM gold_lots").use { cursor ->
                    while (cursor.moveToNext()) {
                        val lotId = cursor.getString(0)
                        val origGross = cursor.getString(1)?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO
                        val remGross = cursor.getString(2)?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO
                        val origNonGold = cursor.getString(3)?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO
                        val price = cursor.getString(4)?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO
                        val craft = cursor.getString(5)?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO
                        val comm = cursor.getString(6)?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO
                        val totalCost = price.add(craft).add(comm)

                        val remNonGold = when {
                            remGross <= BigDecimal.ZERO -> BigDecimal.ZERO
                            origGross <= BigDecimal.ZERO -> origNonGold
                            remGross.compareTo(origGross) == 0 -> origNonGold
                            else -> origNonGold.multiply(remGross).divide(origGross, 4, java.math.RoundingMode.HALF_UP)
                        }
                        val remBookCost = when {
                            remGross <= BigDecimal.ZERO -> BigDecimal.ZERO
                            origGross <= BigDecimal.ZERO -> totalCost
                            remGross.compareTo(origGross) == 0 -> totalCost
                            else -> totalCost.multiply(remGross).divide(origGross, 2, java.math.RoundingMode.HALF_UP)
                        }
                        val normNonGold = remNonGold.stripTrailingZeros().let { if (it.compareTo(BigDecimal.ZERO) == 0) "0" else it.toPlainString() }
                        val normCost = remBookCost.stripTrailingZeros().let { if (it.compareTo(BigDecimal.ZERO) == 0) "0" else it.toPlainString() }
                        db.execSQL(
                            "UPDATE gold_lots SET remainingNonGoldWeightGrams = ?, remainingBookCost = ? WHERE id = ?",
                            arrayOf(normNonGold, normCost, lotId)
                        )
                    }
                }

                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN karat TEXT NOT NULL DEFAULT '24'")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN soldNonGoldWeightGrams TEXT NOT NULL DEFAULT '0'")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN soldNetGoldWeightGrams TEXT NOT NULL DEFAULT '0'")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN acquisitionCurrencyCode TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN fxRateUsed TEXT")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN isReversed INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    UPDATE gold_disposals
                    SET soldNetGoldWeightGrams = soldGrossWeightGrams,
                        acquisitionCurrencyCode = currencyCode,
                        karat = COALESCE((SELECT gl.karat FROM gold_lots gl WHERE gl.id = gold_disposals.goldLotId), '24')
                    """.trimIndent()
                )

                db.execSQL("ALTER TABLE debts ADD COLUMN isReversed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE debt_payments ADD COLUMN isReversed INTEGER NOT NULL DEFAULT 0")

                // 3. Composite & Integrity Indexes
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_companyId_transactionDateEpochMs` ON `financial_transactions` (`companyId`, `transactionDateEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_fiscalYearId_status_transactionDateEpochMs` ON `financial_transactions` (`fiscalYearId`, `status`, `transactionDateEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_projectId_status` ON `financial_transactions` (`projectId`, `status`)")

                db.execSQL("CREATE INDEX IF NOT EXISTS `index_journal_lines_ownerId_currencyCode_accountRole` ON `journal_lines` (`ownerId`, `currencyCode`, `accountRole`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_journal_lines_walletId_ownerId_fundingSourceType_currencyCode` ON `journal_lines` (`walletId`, `ownerId`, `fundingSourceType`, `currencyCode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_journal_lines_accountRole_ownerId_walletId_currencyCode` ON `journal_lines` (`accountRole`, `ownerId`, `walletId`, `currencyCode`)")

                db.execSQL("CREATE INDEX IF NOT EXISTS `index_advances_companyId_currencyCode_receivedAtEpochMs` ON `advances` (`companyId`, `currencyCode`, `receivedAtEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collections_companyId_currencyCode_collectedAtEpochMs` ON `collections` (`companyId`, `currencyCode`, `collectedAtEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_funding_splits_sourceType_companyExpenseId` ON `expense_funding_splits` (`sourceType`, `companyExpenseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_settlements_transactionId` ON `settlements` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_debts_transactionId` ON `debts` (`transactionId`)")

                // Safe audit before adding unique indexes on legacy rows (append deterministic suffix only if duplicate exists)
                ensureUniqueColumnBeforeIndex(db, "gold_lots", "transactionId")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_gold_lots_transactionId` ON `gold_lots` (`transactionId`)")

                ensureUniqueColumnBeforeIndex(db, "debt_payments", "transactionId")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_debt_payments_transactionId` ON `debt_payments` (`transactionId`)")
            }

            private fun ensureUniqueColumnBeforeIndex(db: SupportSQLiteDatabase, table: String, column: String) {
                val dupIds = mutableListOf<Pair<String, String>>()
                db.query(
                    """
                    SELECT id, $column FROM $table
                    WHERE $column IN (
                        SELECT $column FROM $table GROUP BY $column HAVING COUNT(*) > 1
                    )
                    ORDER BY rowid ASC
                    """.trimIndent()
                ).use { cursor ->
                    val seen = mutableSetOf<String>()
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        val value = cursor.getString(1) ?: continue
                        if (!seen.add(value)) {
                            dupIds += id to value
                        }
                    }
                }
                dupIds.forEachIndexed { idx, (id, value) ->
                    db.execSQL(
                        "UPDATE $table SET $column = ? WHERE id = ?",
                        arrayOf("${value}_MIGDUP_${idx + 1}", id)
                    )
                }
            }
        }

        fun createEncrypted(context: Context, passphraseBytes: ByteArray): HesabatiDatabase {
            // Load native SQLCipher library safely
            System.loadLibrary("sqlcipher")
            val factory = SupportOpenHelperFactory(passphraseBytes)
            return Room.databaseBuilder(
                context.applicationContext,
                HesabatiDatabase::class.java,
                DB_NAME
            )
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        }

        /**
         * Opens a staged encrypted SQLCipher file at an arbitrary path for pre-swap backup integrity verification.
         */
        fun openStagingEncryptedForValidation(
            context: Context,
            stagingDbFile: java.io.File,
            passphraseBytes: ByteArray
        ): HesabatiDatabase {
            System.loadLibrary("sqlcipher")
            val factory = SupportOpenHelperFactory(passphraseBytes)
            return Room.databaseBuilder(
                context.applicationContext,
                HesabatiDatabase::class.java,
                stagingDbFile.absolutePath
            )
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
        }

        /**
         * Opens a staged plain SQLite file at an arbitrary path (for Robolectric/JVM tests where native SQLCipher .so is absent).
         */
        fun openStagingPlainForTestValidation(
            context: Context,
            stagingDbFile: java.io.File
        ): HesabatiDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                HesabatiDatabase::class.java,
                stagingDbFile.absolutePath
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .allowMainThreadQueries()
                .build()
        }

        /**
         * In-memory database builder strictly for local JVM/Robolectric unit tests where Android native .so is absent.
         */
        fun createInMemoryForTest(context: Context): HesabatiDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                HesabatiDatabase::class.java
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .allowMainThreadQueries()
                .build()
        }
    }
}
