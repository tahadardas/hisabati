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
        IntegrityConflictEntity::class,
        AdvanceEntity::class,
        CollectionEntity::class,
        CompanyExpenseEntity::class,
        ExpenseFundingSplitEntity::class,
        IntercompanyFinancingEntity::class,
        IntercompanySettlementEntity::class,
        HandoverEntity::class,
        HandoverAllocationEntity::class,
        CustodySourceWalletAllocationEntity::class,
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
        const val SCHEMA_VERSION = 6

        private fun normalizeDecimalStr(value: BigDecimal): String {
            val stripped = value.stripTrailingZeros()
            return if (stripped.compareTo(BigDecimal.ZERO) == 0) "0" else stripped.toPlainString()
        }

        /**
         * FIX 31: Strict decimal parser for migrations. NEVER silently treats corrupt text as 0.
         * When a stored numeric value cannot be parsed into BigDecimal:
         *  - preserves the original text untouched in SQLite,
         *  - records CORRUPT_DECIMAL_VALUE in integrity_conflicts with table/record/field,
         *  - returns null so callers skip any backfill that depends on the corrupt value.
         */
        private fun parseDecimalStrict(
            db: SupportSQLiteDatabase,
            raw: String?,
            tableName: String,
            recordId: String,
            fieldName: String,
            nullableAllowed: Boolean = false
        ): BigDecimal? {
            if (raw == null) {
                return if (nullableAllowed) BigDecimal.ZERO else {
                    recordMigrationConflict(
                        db = db,
                        id = "corrupt_dec_${tableName}_${recordId}_${fieldName}",
                        conflictType = "CORRUPT_DECIMAL_VALUE",
                        tableName = tableName,
                        recordId = recordId,
                        relatedId = fieldName,
                        descriptionAr = "قيمة رقمية فارغة غير صالحة في الجدول ($tableName) السجل ($recordId) الحقل ($fieldName) — تم الحفاظ على القيمة الأصلية دون تصفير"
                    )
                    null
                }
            }
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                recordMigrationConflict(
                    db = db,
                    id = "corrupt_dec_${tableName}_${recordId}_${fieldName}",
                    conflictType = "CORRUPT_DECIMAL_VALUE",
                    tableName = tableName,
                    recordId = recordId,
                    relatedId = fieldName,
                    descriptionAr = "قيمة رقمية نصية فارغة في الجدول ($tableName) السجل ($recordId) الحقل ($fieldName) — تم الحفاظ على القيمة الأصلية دون تصفير"
                )
                return null
            }
            return try {
                BigDecimal(trimmed)
            } catch (_: NumberFormatException) {
                recordMigrationConflict(
                    db = db,
                    id = "corrupt_dec_${tableName}_${recordId}_${fieldName}",
                    conflictType = "CORRUPT_DECIMAL_VALUE",
                    tableName = tableName,
                    recordId = recordId,
                    relatedId = fieldName,
                    descriptionAr = "قيمة رقمية تالفة ('$trimmed') في الجدول ($tableName) السجل ($recordId) الحقل ($fieldName) — تم الحفاظ عليها دون تحويلها لصفر ومنع أي استكمال يعتمد عليها"
                )
                null
            }
        }

        private fun ensureIntegrityConflictsTable(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `integrity_conflicts` (
                    `id` TEXT NOT NULL,
                    `conflictType` TEXT NOT NULL,
                    `tableName` TEXT NOT NULL,
                    `recordId` TEXT NOT NULL,
                    `relatedId` TEXT,
                    `descriptionAr` TEXT NOT NULL,
                    `isResolved` INTEGER NOT NULL,
                    `resolutionNote` TEXT NOT NULL,
                    `detectedAtEpochMs` INTEGER NOT NULL,
                    `resolvedAtEpochMs` INTEGER,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_integrity_conflicts_conflictType` ON `integrity_conflicts` (`conflictType`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_integrity_conflicts_isResolved` ON `integrity_conflicts` (`isResolved`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_integrity_conflicts_tableName` ON `integrity_conflicts` (`tableName`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_integrity_conflicts_tableName_recordId` ON `integrity_conflicts` (`tableName`, `recordId`)")
        }

        private fun addColumnIfMissing(
            db: SupportSQLiteDatabase,
            table: String,
            column: String,
            definition: String
        ) {
            val exists = db.query("PRAGMA table_info(`$table`)").use { c ->
                var found = false
                while (c.moveToNext()) {
                    if (c.getString(1).equals(column, ignoreCase = true)) {
                        found = true
                        break
                    }
                }
                found
            }
            if (!exists) {
                db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
            }
        }

        private fun recordMigrationConflict(
            db: SupportSQLiteDatabase,
            id: String,
            conflictType: String,
            tableName: String,
            recordId: String,
            relatedId: String?,
            descriptionAr: String
        ) {
            db.execSQL(
                """
                INSERT OR IGNORE INTO `integrity_conflicts`
                (`id`, `conflictType`, `tableName`, `recordId`, `relatedId`, `descriptionAr`, `isResolved`, `resolutionNote`, `detectedAtEpochMs`, `resolvedAtEpochMs`)
                VALUES (?, ?, ?, ?, ?, ?, 0, '', ?, NULL)
                """.trimIndent(),
                arrayOf<Any?>(id, conflictType, tableName, recordId, relatedId, descriptionAr, System.currentTimeMillis())
            )
        }

        private fun scanDuplicateTransactionIds(
            db: SupportSQLiteDatabase,
            table: String,
            arabicLabel: String
        ) {
            db.query(
                """
                SELECT id, transactionId FROM `$table`
                WHERE transactionId IS NOT NULL AND transactionId != ''
                  AND transactionId IN (
                      SELECT transactionId FROM `$table`
                      WHERE transactionId IS NOT NULL AND transactionId != ''
                      GROUP BY transactionId HAVING COUNT(*) > 1
                  )
                ORDER BY rowid ASC
                """.trimIndent()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val recId = cursor.getString(0)
                    val txId = cursor.getString(1)
                    recordMigrationConflict(
                        db = db,
                        id = "dup_${table}_${recId}",
                        conflictType = "LEGACY_DUPLICATE_TRANSACTION_ID",
                        tableName = table,
                        recordId = recId,
                        relatedId = txId,
                        descriptionAr = "تعارض تاريخي: تكرار معرف العملية ($txId) في جدول $arabicLabel للسجل ($recId) — تم الحفاظ على المعرف الأصلي دون تعديل صامت"
                    )
                }
            }
        }

        private fun scanLegacyMigDupIds(
            db: SupportSQLiteDatabase,
            table: String,
            arabicLabel: String
        ) {
            db.query(
                """
                SELECT id, transactionId FROM `$table`
                WHERE transactionId LIKE '%_MIGDUP_%'
                """.trimIndent()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val recId = cursor.getString(0)
                    val txId = cursor.getString(1)
                    recordMigrationConflict(
                        db = db,
                        id = "migdup_${table}_${recId}",
                        conflictType = "LEGACY_MIGDUP_TRANSACTION_ID",
                        tableName = table,
                        recordId = recId,
                        relatedId = txId,
                        descriptionAr = "تعارض ترحيل سابق (_MIGDUP_): السجل ($recId) في $arabicLabel يحمل معرف عملية محوّر ($txId) يتطلب مراجعة"
                    )
                }
            }
        }

        /**
         * Installs SQLite BEFORE INSERT / BEFORE UPDATE triggers blocking ANY new duplicate
         * transactionId on gold_lots, debt_payments, and debts while allowing legacy duplicates
         * to remain intact for audit and allowing @Upsert updates on the same primary key (id).
         */
        fun installUniquenessTriggers(db: SupportSQLiteDatabase) {
            if (db.isReadOnly) return
            val tables = listOf("gold_lots", "debt_payments", "debts")
            tables.forEach { table ->
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_${table}_unique_tx_insert`
                    BEFORE INSERT ON `$table`
                    WHEN NEW.transactionId IS NOT NULL AND NEW.transactionId != ''
                      AND EXISTS (
                          SELECT 1 FROM `$table`
                          WHERE transactionId = NEW.transactionId AND id != NEW.id
                      )
                    BEGIN
                        SELECT RAISE(ABORT, 'DUPLICATE_TRANSACTION_ID_ON_${table}');
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_${table}_unique_tx_update`
                    BEFORE UPDATE OF transactionId ON `$table`
                    WHEN NEW.transactionId IS NOT NULL AND NEW.transactionId != ''
                      AND EXISTS (
                          SELECT 1 FROM `$table`
                          WHERE transactionId = NEW.transactionId AND id != NEW.id
                      )
                    BEGIN
                        SELECT RAISE(ABORT, 'DUPLICATE_TRANSACTION_ID_ON_${table}');
                    END
                    """.trimIndent()
                )
            }

            // FIX 10: Database-level immutability triggers for posted ledger records
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_journal_entries_immutable_update`
                BEFORE UPDATE ON `journal_entries`
                BEGIN
                    SELECT RAISE(ABORT, 'JOURNAL_ENTRY_IMMUTABLE');
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_journal_entries_immutable_delete`
                BEFORE DELETE ON `journal_entries`
                BEGIN
                    SELECT RAISE(ABORT, 'JOURNAL_ENTRY_IMMUTABLE');
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_journal_lines_immutable_update`
                BEFORE UPDATE ON `journal_lines`
                BEGIN
                    SELECT RAISE(ABORT, 'JOURNAL_LINE_IMMUTABLE');
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_journal_lines_immutable_delete`
                BEFORE DELETE ON `journal_lines`
                BEGIN
                    SELECT RAISE(ABORT, 'JOURNAL_LINE_IMMUTABLE');
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_financial_transactions_immutable_delete`
                BEFORE DELETE ON `financial_transactions`
                BEGIN
                    SELECT RAISE(ABORT, 'FINANCIAL_TRANSACTION_IMMUTABLE');
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_financial_transactions_immutable_update`
                BEFORE UPDATE ON `financial_transactions`
                WHEN NEW.amount != OLD.amount
                  OR NEW.currencyCode != OLD.currencyCode
                  OR NEW.transactionType != OLD.transactionType
                  OR NEW.ownerId != OLD.ownerId
                  OR COALESCE(NEW.companyId, '') != COALESCE(OLD.companyId, '')
                  OR NEW.fiscalYearId != OLD.fiscalYearId
                  OR (OLD.status = 'REVERSED' AND NEW.status != 'REVERSED')
                BEGIN
                    SELECT RAISE(ABORT, 'FINANCIAL_TRANSACTION_IMMUTABLE_FIELDS');
                END
                """.trimIndent()
            )
        }

        private val integrityTriggersCallback = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                installUniquenessTriggers(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                installUniquenessTriggers(db)
            }
        }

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
         * Non-destructive Schema v2 -> v3 migration (FIX 06 & FIX 08):
         * - NEVER mutates transactionId into *_MIGDUP_*; records legacy duplicates in integrity_conflicts instead.
         * - Backfills gold_lots.remainingBookCost from actual active gold_disposals.allocatedCostBasis in BigDecimal.
         * - Computes gold_disposals.soldNonGoldWeightGrams / soldNetGoldWeightGrams strictly when nonGold == 0 or divisible,
         *   and flags ambiguous partial disposals with non-gold weight in integrity_conflicts instead of fabricating weights.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureIntegrityConflictsTable(db)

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

                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN karat TEXT NOT NULL DEFAULT '24'")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN soldNonGoldWeightGrams TEXT NOT NULL DEFAULT '0'")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN soldNetGoldWeightGrams TEXT NOT NULL DEFAULT '0'")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN acquisitionCurrencyCode TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN fxRateUsed TEXT")
                db.execSQL("ALTER TABLE gold_disposals ADD COLUMN isReversed INTEGER NOT NULL DEFAULT 0")

                // Exact BigDecimal gold backfill (FIX 08): compute remainingBookCost from actual disposals
                data class LegacyLot(
                    val id: String,
                    val karat: String,
                    val currencyCode: String,
                    val origGross: BigDecimal,
                    val remGross: BigDecimal,
                    val origNonGold: BigDecimal,
                    val totalCost: BigDecimal,
                    val isDivisible: Boolean
                )
                val legacyLots = mutableMapOf<String, LegacyLot>()
                val corruptLotIds = mutableSetOf<String>()
                db.query(
                    """
                    SELECT id, karat, currencyCode, originalGrossWeightGrams, remainingGrossWeightGrams,
                           nonGoldWeightGrams, purchasePrice, craftingFee, commission, isDivisible
                    FROM gold_lots
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val lotId = cursor.getString(0)
                        val origGross = parseDecimalStrict(db, cursor.getString(3), "gold_lots", lotId, "originalGrossWeightGrams")
                        val remGross = parseDecimalStrict(db, cursor.getString(4), "gold_lots", lotId, "remainingGrossWeightGrams")
                        val origNonGold = parseDecimalStrict(db, cursor.getString(5), "gold_lots", lotId, "nonGoldWeightGrams")
                        val purchasePrice = parseDecimalStrict(db, cursor.getString(6), "gold_lots", lotId, "purchasePrice")
                        val craftingFee = parseDecimalStrict(db, cursor.getString(7), "gold_lots", lotId, "craftingFee")
                        val commission = parseDecimalStrict(db, cursor.getString(8), "gold_lots", lotId, "commission")
                        if (origGross == null || remGross == null || origNonGold == null ||
                            purchasePrice == null || craftingFee == null || commission == null
                        ) {
                            corruptLotIds.add(lotId)
                            continue
                        }
                        val lot = LegacyLot(
                            id = lotId,
                            karat = cursor.getString(1) ?: "24",
                            currencyCode = cursor.getString(2) ?: "USD",
                            origGross = origGross,
                            remGross = remGross,
                            origNonGold = origNonGold,
                            totalCost = purchasePrice.add(craftingFee).add(commission),
                            isDivisible = cursor.getInt(9) != 0
                        )
                        legacyLots[lot.id] = lot
                    }
                }

                // Read existing disposals grouped by lot
                data class LegacyDisposal(
                    val id: String,
                    val lotId: String,
                    val soldGross: BigDecimal,
                    val allocatedCostBasis: BigDecimal,
                    val currencyCode: String
                )
                val disposalsByLot = mutableMapOf<String, MutableList<LegacyDisposal>>()
                db.query(
                    "SELECT id, goldLotId, soldGrossWeightGrams, allocatedCostBasis, currencyCode FROM gold_disposals"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val dispId = cursor.getString(0)
                        val lotId = cursor.getString(1)
                        val soldGross = parseDecimalStrict(db, cursor.getString(2), "gold_disposals", dispId, "soldGrossWeightGrams")
                        val allocatedCost = parseDecimalStrict(db, cursor.getString(3), "gold_disposals", dispId, "allocatedCostBasis")
                        if (soldGross == null || allocatedCost == null) {
                            corruptLotIds.add(lotId)
                            continue
                        }
                        val d = LegacyDisposal(
                            id = dispId,
                            lotId = lotId,
                            soldGross = soldGross,
                            allocatedCostBasis = allocatedCost,
                            currencyCode = cursor.getString(4) ?: "USD"
                        )
                        disposalsByLot.getOrPut(d.lotId) { mutableListOf() }.add(d)
                    }
                }

                legacyLots.values.filter { it.id !in corruptLotIds }.forEach { lot ->
                    val lotDisposals = disposalsByLot[lot.id].orEmpty()
                    val disposedCostSum = lotDisposals.fold(BigDecimal.ZERO) { acc, d -> acc.add(d.allocatedCostBasis) }
                    val remBookCost = when {
                        lot.remGross <= BigDecimal.ZERO -> BigDecimal.ZERO
                        lotDisposals.isNotEmpty() -> {
                            val exactRemaining = lot.totalCost.subtract(disposedCostSum)
                            if (exactRemaining < BigDecimal.ZERO) {
                                recordMigrationConflict(
                                    db = db,
                                    id = "gold_cost_neg_${lot.id}",
                                    conflictType = "LEGACY_GOLD_COST_MISMATCH",
                                    tableName = "gold_lots",
                                    recordId = lot.id,
                                    relatedId = null,
                                    descriptionAr = "تباين تاريخي في التكلفة المتبقية لدفعة الذهب (${lot.id}): مجموع تكلفة التصرفات تجاوز تكلفة الشراء"
                                )
                                BigDecimal.ZERO
                            } else exactRemaining
                        }
                        lot.origGross <= BigDecimal.ZERO || lot.remGross.compareTo(lot.origGross) == 0 -> lot.totalCost
                        else -> lot.totalCost.multiply(lot.remGross)
                            .divide(lot.origGross, 2, java.math.RoundingMode.HALF_UP)
                    }

                    var soldNonGoldTotal = BigDecimal.ZERO
                    var ambiguousLot = false

                    lotDisposals.forEach { d ->
                        val isFullLotDisposal = lot.origGross > BigDecimal.ZERO && d.soldGross.compareTo(lot.origGross) == 0
                        val (soldNonGold, soldNetGold) = when {
                            lot.origNonGold.compareTo(BigDecimal.ZERO) == 0 -> {
                                BigDecimal.ZERO to d.soldGross
                            }
                            isFullLotDisposal -> {
                                lot.origNonGold to d.soldGross.subtract(lot.origNonGold).max(BigDecimal.ZERO)
                            }
                            lot.isDivisible && lot.origGross > BigDecimal.ZERO -> {
                                val propNonGold = lot.origNonGold.multiply(d.soldGross)
                                    .divide(lot.origGross, 4, java.math.RoundingMode.HALF_UP)
                                    .min(d.soldGross)
                                propNonGold to d.soldGross.subtract(propNonGold).max(BigDecimal.ZERO)
                            }
                            else -> {
                                ambiguousLot = true
                                recordMigrationConflict(
                                    db = db,
                                    id = "gold_weight_ambig_disp_${d.id}",
                                    conflictType = "LEGACY_AMBIGUOUS_GOLD_WEIGHT",
                                    tableName = "gold_disposals",
                                    recordId = d.id,
                                    relatedId = lot.id,
                                    descriptionAr = "وزن غير ذهبي تاريخي غامض في عملية بيع الذهب (${d.id}) للدفعة (${lot.id}) — يتطلب مراجعة قبل العكس"
                                )
                                BigDecimal.ZERO to d.soldGross
                            }
                        }
                        soldNonGoldTotal = soldNonGoldTotal.add(soldNonGold)
                        db.execSQL(
                            """
                            UPDATE gold_disposals
                            SET karat = ?, soldNonGoldWeightGrams = ?, soldNetGoldWeightGrams = ?, acquisitionCurrencyCode = ?
                            WHERE id = ?
                            """.trimIndent(),
                            arrayOf(
                                lot.karat,
                                normalizeDecimalStr(soldNonGold),
                                normalizeDecimalStr(soldNetGold),
                                lot.currencyCode,
                                d.id
                            )
                        )
                    }

                    val remNonGold = when {
                        lot.remGross <= BigDecimal.ZERO -> BigDecimal.ZERO
                        lot.origNonGold.compareTo(BigDecimal.ZERO) == 0 -> BigDecimal.ZERO
                        lotDisposals.isNotEmpty() && !ambiguousLot -> lot.origNonGold.subtract(soldNonGoldTotal).max(BigDecimal.ZERO)
                        lot.origGross > BigDecimal.ZERO && lot.remGross.compareTo(lot.origGross) == 0 -> lot.origNonGold
                        lot.isDivisible && lot.origGross > BigDecimal.ZERO -> lot.origNonGold.multiply(lot.remGross)
                            .divide(lot.origGross, 4, java.math.RoundingMode.HALF_UP)
                        else -> {
                            ambiguousLot = true
                            recordMigrationConflict(
                                db = db,
                                id = "gold_weight_ambig_lot_${lot.id}",
                                conflictType = "LEGACY_AMBIGUOUS_GOLD_WEIGHT",
                                tableName = "gold_lots",
                                recordId = lot.id,
                                relatedId = null,
                                descriptionAr = "وزن غير ذهبي متبقي غامض في دفعة الذهب (${lot.id}) بعد تصرف جزئي تاريخي"
                            )
                            lot.origNonGold.min(lot.remGross)
                        }
                    }

                    db.execSQL(
                        "UPDATE gold_lots SET remainingNonGoldWeightGrams = ?, remainingBookCost = ? WHERE id = ?",
                        arrayOf(normalizeDecimalStr(remNonGold), normalizeDecimalStr(remBookCost), lot.id)
                    )
                }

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

                // FIX 06: NEVER mutate transactionId with _MIGDUP_. Log duplicates and create non-unique indexes.
                scanDuplicateTransactionIds(db, "gold_lots", "دفعات الذهب")
                scanDuplicateTransactionIds(db, "debt_payments", "سدادات الديون")
                scanDuplicateTransactionIds(db, "debts", "الديون")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gold_lots_transactionId` ON `gold_lots` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_debt_payments_transactionId` ON `debt_payments` (`transactionId`)")
            }
        }

        /**
         * Non-destructive Schema v3 -> v4 migration (FIX 01, 06, 07, 08, 17, 18, 22, 24):
         * - Adds transaction_allocations.referenceId + composite index (allocationKind, referenceId)
         * - Adds integrity_conflicts table & detects any legacy _MIGDUP_ or duplicate transactionIds
         * - Adds custody_source_wallet_allocations & safely backfills provable wallet allocations
         * - Adds settlements intercompany/split linkage & reversal audit fields
         * - Adds gold_lots / gold_disposals hasAmbiguousLegacyWeight flags & marks ambiguous legacy records
         * - Adds backup_history cloud export status & multi-tier retention tags
         * - Replaces unique legacy transactionId indexes on gold_lots/debt_payments with non-unique indexes
         *   paired with BEFORE INSERT / BEFORE UPDATE SQLite triggers preventing all new duplicates.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureIntegrityConflictsTable(db)

                // 1. transaction_allocations.referenceId (FIX 01)
                db.execSQL("ALTER TABLE `transaction_allocations` ADD COLUMN `referenceId` TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_allocationKind_referenceId` ON `transaction_allocations` (`allocationKind`, `referenceId`)")

                // 2. custody_source_wallet_allocations (FIX 22)
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `custody_source_wallet_allocations` (
                        `id` TEXT NOT NULL,
                        `companyId` TEXT NOT NULL,
                        `ownerId` TEXT NOT NULL,
                        `walletId` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `sourceRecordId` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `remainingAmount` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_sourceType_sourceRecordId_walletId_currencyCode` ON `custody_source_wallet_allocations` (`sourceType`, `sourceRecordId`, `walletId`, `currencyCode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_companyId_walletId_sourceType_currencyCode` ON `custody_source_wallet_allocations` (`companyId`, `walletId`, `sourceType`, `currencyCode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_sourceType_sourceRecordId` ON `custody_source_wallet_allocations` (`sourceType`, `sourceRecordId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_walletId` ON `custody_source_wallet_allocations` (`walletId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_ownerId` ON `custody_source_wallet_allocations` (`ownerId`)")

                // 3. settlements linkage & reversal audit fields (FIX 24)
                db.execSQL("ALTER TABLE `settlements` ADD COLUMN `intercompanyFinancingId` TEXT")
                db.execSQL("ALTER TABLE `settlements` ADD COLUMN `expenseSplitId` TEXT")
                db.execSQL("ALTER TABLE `settlements` ADD COLUMN `reversedReason` TEXT")
                db.execSQL("ALTER TABLE `settlements` ADD COLUMN `reversedAtEpochMs` INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_settlements_intercompanyFinancingId` ON `settlements` (`intercompanyFinancingId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_settlements_expenseSplitId` ON `settlements` (`expenseSplitId`)")

                // 4. gold_lots / gold_disposals ambiguity flags (FIX 08)
                db.execSQL("ALTER TABLE `gold_lots` ADD COLUMN `hasAmbiguousLegacyWeight` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `gold_disposals` ADD COLUMN `hasAmbiguousLegacyWeight` INTEGER NOT NULL DEFAULT 0")

                // Mark any gold lots/disposals already flagged in integrity_conflicts or with ambiguous V3 non-gold partial disposals
                db.execSQL(
                    """
                    UPDATE `gold_lots` SET `hasAmbiguousLegacyWeight` = 1
                    WHERE id IN (
                        SELECT recordId FROM `integrity_conflicts`
                        WHERE tableName = 'gold_lots' AND conflictType = 'LEGACY_AMBIGUOUS_GOLD_WEIGHT'
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE `gold_disposals` SET `hasAmbiguousLegacyWeight` = 1
                    WHERE id IN (
                        SELECT recordId FROM `integrity_conflicts`
                        WHERE tableName = 'gold_disposals' AND conflictType = 'LEGACY_AMBIGUOUS_GOLD_WEIGHT'
                    )
                    """.trimIndent()
                )
                // Also detect legacy V3 databases that were upgraded by old MIGRATION_2_3 where soldNonGoldWeightGrams == 0 on a non-gold partial disposal
                db.query(
                    """
                    SELECT gd.id, gd.goldLotId, gd.soldGrossWeightGrams, gd.soldNonGoldWeightGrams,
                           gl.originalGrossWeightGrams, gl.nonGoldWeightGrams, gl.isDivisible
                    FROM gold_disposals gd
                    INNER JOIN gold_lots gl ON gd.goldLotId = gl.id
                    WHERE gd.isReversed = 0
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val dispId = cursor.getString(0)
                        val lotId = cursor.getString(1)
                        val soldGross = parseDecimalStrict(db, cursor.getString(2), "gold_disposals", dispId, "soldGrossWeightGrams")
                        val soldNonGold = parseDecimalStrict(db, cursor.getString(3), "gold_disposals", dispId, "soldNonGoldWeightGrams")
                        val origGross = parseDecimalStrict(db, cursor.getString(4), "gold_lots", lotId, "originalGrossWeightGrams")
                        val origNonGold = parseDecimalStrict(db, cursor.getString(5), "gold_lots", lotId, "nonGoldWeightGrams")
                        if (soldGross == null || soldNonGold == null || origGross == null || origNonGold == null) {
                            continue
                        }
                        val isDivisible = cursor.getInt(6) != 0
                        val isPartial = origGross > BigDecimal.ZERO && soldGross.compareTo(origGross) != 0
                        if (origNonGold > BigDecimal.ZERO && soldNonGold.compareTo(BigDecimal.ZERO) == 0 && (isPartial || !isDivisible)) {
                            db.execSQL("UPDATE `gold_disposals` SET `hasAmbiguousLegacyWeight` = 1 WHERE id = ?", arrayOf(dispId))
                            db.execSQL("UPDATE `gold_lots` SET `hasAmbiguousLegacyWeight` = 1 WHERE id = ?", arrayOf(lotId))
                            recordMigrationConflict(
                                db = db,
                                id = "v3_gold_weight_ambig_$dispId",
                                conflictType = "LEGACY_AMBIGUOUS_GOLD_WEIGHT",
                                tableName = "gold_disposals",
                                recordId = dispId,
                                relatedId = lotId,
                                descriptionAr = "وزن غير ذهبي تاريخي غامض في عملية بيع الذهب ($dispId) للدفعة ($lotId) من قاعدة بيانات سابقة"
                            )
                        }
                    }
                }

                // 5. backup_history cloud export & multi-tier retention fields (FIX 17, 18)
                db.execSQL("ALTER TABLE `backup_history` ADD COLUMN `cloudExportStatus` TEXT NOT NULL DEFAULT 'LOCAL_ONLY'")
                db.execSQL("ALTER TABLE `backup_history` ADD COLUMN `cloudTargetUri` TEXT")
                db.execSQL("ALTER TABLE `backup_history` ADD COLUMN `cloudLastError` TEXT")
                db.execSQL("ALTER TABLE `backup_history` ADD COLUMN `retentionTags` TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_backup_history_cloudExportStatus` ON `backup_history` (`cloudExportStatus`)")
                db.execSQL("UPDATE `backup_history` SET `retentionTags` = `tier` WHERE `retentionTags` = ''")

                // 6. Replace legacy unique transactionId indexes with non-unique indexes + SQLite triggers (FIX 06)
                db.execSQL("DROP INDEX IF EXISTS `index_gold_lots_transactionId`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gold_lots_transactionId` ON `gold_lots` (`transactionId`)")
                db.execSQL("DROP INDEX IF EXISTS `index_debt_payments_transactionId`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_debt_payments_transactionId` ON `debt_payments` (`transactionId`)")

                // Audit legacy duplicates and legacy _MIGDUP_ artifacts without mutating IDs
                scanDuplicateTransactionIds(db, "gold_lots", "دفعات الذهب")
                scanDuplicateTransactionIds(db, "debt_payments", "سدادات الديون")
                scanDuplicateTransactionIds(db, "debts", "الديون")
                scanLegacyMigDupIds(db, "gold_lots", "دفعات الذهب")
                scanLegacyMigDupIds(db, "debt_payments", "سدادات الديون")
                scanLegacyMigDupIds(db, "debts", "الديون")

                // 7. Backfill custody_source_wallet_allocations from provable active advances & collections (FIX 22)
                backfillCustodyWalletAllocations(db)

                // 8. Install SQLite BEFORE INSERT / BEFORE UPDATE triggers blocking new duplicates
                installUniquenessTriggers(db)
            }

            private fun backfillCustodyWalletAllocations(db: SupportSQLiteDatabase) {
                val now = System.currentTimeMillis()
                val companyOwnerMap = mutableMapOf<String, String>()
                db.query("SELECT id, ownerId FROM companies").use { cursor ->
                    while (cursor.moveToNext()) {
                        companyOwnerMap[cursor.getString(0)] = cursor.getString(1)
                    }
                }
                if (companyOwnerMap.isEmpty()) return

                // Compute ledger cash balance per (ownerId, sourceType, currencyCode, walletId)
                // FIX 30 & 31: strict decimal parsing; never drop negative balances before comparison!
                val ledgerCashByOwnerSourceCurWallet = mutableMapOf<Triple<String, String, String>, MutableMap<String, BigDecimal>>()
                val corruptLedgerGroups = mutableSetOf<Triple<String, String, String>>()
                db.query(
                    """
                    SELECT jl.id, jl.ownerId, jl.fundingSourceType, UPPER(jl.currencyCode), jl.walletId, jl.debit, jl.credit
                    FROM journal_lines jl
                    INNER JOIN journal_entries je ON jl.journalEntryId = je.id
                    INNER JOIN financial_transactions ft ON je.transactionId = ft.id
                    WHERE ft.status != 'DRAFT'
                      AND jl.accountRole = 'CASH'
                      AND jl.walletId IS NOT NULL
                      AND jl.fundingSourceType IN ('COMPANY_ADVANCE', 'CUSTOMER_COLLECTION')
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val lineId = cursor.getString(0)
                        val ownerId = cursor.getString(1)
                        val sourceType = cursor.getString(2)
                        val cur = cursor.getString(3)
                        val walletId = cursor.getString(4)
                        val key = Triple(ownerId, sourceType, cur)
                        val debit = parseDecimalStrict(db, cursor.getString(5), "journal_lines", lineId, "debit")
                        val credit = parseDecimalStrict(db, cursor.getString(6), "journal_lines", lineId, "credit")
                        if (debit == null || credit == null) {
                            corruptLedgerGroups.add(key)
                            continue
                        }
                        val net = debit.subtract(credit)
                        val walletMap = ledgerCashByOwnerSourceCurWallet.getOrPut(key) { mutableMapOf() }
                        walletMap[walletId] = (walletMap[walletId] ?: BigDecimal.ZERO).add(net)
                    }
                }

                data class ActiveSourceRecord(
                    val id: String,
                    val companyId: String,
                    val ownerId: String,
                    val walletId: String,
                    val currencyCode: String,
                    val remaining: BigDecimal,
                    val createdAt: Long
                )

                fun processSourceRecords(
                    sourceType: String,
                    records: List<ActiveSourceRecord>,
                    corruptGroups: Set<Triple<String, String, String>>
                ) {
                    val grouped = records.groupBy { Triple(it.ownerId, sourceType, it.currencyCode.uppercase()) }
                    grouped.forEach { (key, groupRecords) ->
                        if (key in corruptLedgerGroups || key in corruptGroups) {
                            return@forEach
                        }
                        val positiveRecords = groupRecords.filter { it.remaining > BigDecimal.ZERO }
                        val negativeRecords = groupRecords.filter { it.remaining < BigDecimal.ZERO }
                        val rawWalletBalances = ledgerCashByOwnerSourceCurWallet[key].orEmpty()
                            .filterValues { it.compareTo(BigDecimal.ZERO) != 0 }
                        val negativeLedgerWallets = rawWalletBalances.filterValues { it < BigDecimal.ZERO }

                        // FIX 30: Negative balances in ledger or operational records are explicit conflicts — NEVER hidden!
                        if (negativeRecords.isNotEmpty() || negativeLedgerWallets.isNotEmpty()) {
                            val companyId = groupRecords.first().companyId
                            recordMigrationConflict(
                                db = db,
                                id = "mig_custody_neg_${key.first}_${key.second}_${key.third}",
                                conflictType = "LEGACY_NEGATIVE_CUSTODY_BALANCE",
                                tableName = "custody_source_wallet_allocations",
                                recordId = companyId,
                                relatedId = "${key.second}:${key.third}",
                                descriptionAr = "تعارض رصيد سالب في العهدة (${key.second}/${key.third}) أثناء الترحيل — تم منع إنشاء تخصيصات وهمية"
                            )
                            return@forEach
                        }

                        if (positiveRecords.isEmpty()) {
                            // No positive operational balance; verify ledger doesn't hold unbacked positive custody cash
                            if (rawWalletBalances.isNotEmpty()) {
                                val companyId = groupRecords.first().companyId
                                recordMigrationConflict(
                                    db = db,
                                    id = "mig_custody_orphan_ledger_${key.first}_${key.second}_${key.third}",
                                    conflictType = "LEGACY_CUSTODY_WALLET_AMBIGUITY",
                                    tableName = "custody_source_wallet_allocations",
                                    recordId = companyId,
                                    relatedId = "${key.second}:${key.third}",
                                    descriptionAr = "يوجد رصيد نقدي في دفتر الأستاذ للعهدة (${key.second}/${key.third}) دون سجل تشغيلي موجب مطابق"
                                )
                            }
                            return@forEach
                        }

                        // FIX 30: If operational records have positive balance but ledger has ZERO cash, record conflict!
                        // Removed `|| walletBalances.isEmpty()` which previously fabricated phantom allocations.
                        if (rawWalletBalances.isEmpty()) {
                            val companyId = positiveRecords.first().companyId
                            recordMigrationConflict(
                                db = db,
                                id = "mig_custody_no_ledger_${key.first}_${key.second}_${key.third}",
                                conflictType = "LEGACY_CUSTODY_MISSING_IN_LEDGER",
                                tableName = "custody_source_wallet_allocations",
                                recordId = companyId,
                                relatedId = "${key.second}:${key.third}",
                                descriptionAr = "توجد سجلات عهدة تشغيلية موجبة (${key.second}/${key.third}) دون رصيد مطابق في دفتر الأستاذ — تم تسجيل تعارض بدلاً من إنشاء تخصيص مزيف"
                            )
                            return@forEach
                        }

                        val sumByOriginalWallet = positiveRecords.groupBy { it.walletId }
                            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { acc, r -> acc.add(r.remaining) } }
                            .filterValues { it.compareTo(BigDecimal.ZERO) != 0 }

                        val exactWalletMatch = rawWalletBalances.keys == sumByOriginalWallet.keys &&
                            rawWalletBalances.all { (wId, bal) ->
                                (sumByOriginalWallet[wId] ?: BigDecimal.ZERO).compareTo(bal) == 0
                            }

                        when {
                            exactWalletMatch -> {
                                positiveRecords.forEach { rec ->
                                    db.execSQL(
                                        """
                                        INSERT OR IGNORE INTO `custody_source_wallet_allocations`
                                        (`id`, `companyId`, `ownerId`, `walletId`, `sourceType`, `sourceRecordId`, `currencyCode`, `remainingAmount`, `createdAtEpochMs`, `updatedAtEpochMs`)
                                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                        """.trimIndent(),
                                        arrayOf<Any?>(
                                            "mig_cwa_${sourceType}_${rec.id}_${rec.walletId}",
                                            rec.companyId,
                                            rec.ownerId,
                                            rec.walletId,
                                            sourceType,
                                            rec.id,
                                            rec.currencyCode.uppercase(),
                                            normalizeDecimalStr(rec.remaining),
                                            rec.createdAt,
                                            now
                                        )
                                    )
                                }
                            }
                            positiveRecords.size == 1 -> {
                                val single = positiveRecords.first()
                                val ledgerTotal = rawWalletBalances.values.fold(BigDecimal.ZERO) { a, b -> a.add(b) }
                                if (ledgerTotal.compareTo(single.remaining) == 0) {
                                    rawWalletBalances.forEach { (wId, wBal) ->
                                        db.execSQL(
                                            """
                                            INSERT OR IGNORE INTO `custody_source_wallet_allocations`
                                            (`id`, `companyId`, `ownerId`, `walletId`, `sourceType`, `sourceRecordId`, `currencyCode`, `remainingAmount`, `createdAtEpochMs`, `updatedAtEpochMs`)
                                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                            """.trimIndent(),
                                            arrayOf<Any?>(
                                                "mig_cwa_${sourceType}_${single.id}_$wId",
                                                single.companyId,
                                                single.ownerId,
                                                wId,
                                                sourceType,
                                                single.id,
                                                single.currencyCode.uppercase(),
                                                normalizeDecimalStr(wBal),
                                                single.createdAt,
                                                now
                                            )
                                        )
                                    }
                                } else {
                                    recordMigrationConflict(
                                        db = db,
                                        id = "mig_custody_drift_${key.first}_${key.second}_${key.third}",
                                        conflictType = "LEGACY_CUSTODY_WALLET_AMBIGUITY",
                                        tableName = "custody_source_wallet_allocations",
                                        recordId = single.id,
                                        relatedId = single.companyId,
                                        descriptionAr = "تعارض تاريخي بين رصيد العهدة (${key.second}/${key.third}) والأستاذ العام — يتطلب مراجعة"
                                    )
                                }
                            }
                            else -> {
                                val companyId = positiveRecords.first().companyId
                                recordMigrationConflict(
                                    db = db,
                                    id = "mig_custody_ambig_${key.first}_${key.second}_${key.third}",
                                    conflictType = "LEGACY_CUSTODY_WALLET_AMBIGUITY",
                                    tableName = "custody_source_wallet_allocations",
                                    recordId = companyId,
                                    relatedId = "${key.second}:${key.third}",
                                    descriptionAr = "تعذر إثبات توزيع سجلات العهدة المتعددة عبر المحافظ بعد تحويلات تاريخية (${key.second} - ${key.third}) — تم تسجيل تعارض للمراجعة دون تخمين"
                                )
                            }
                        }
                    }
                }

                val activeAdvances = mutableListOf<ActiveSourceRecord>()
                val corruptAdvanceGroups = mutableSetOf<Triple<String, String, String>>()
                db.query(
                    """
                    SELECT a.id, a.companyId, a.walletId, a.currencyCode, a.amount, a.spentAmount, a.returnedAmount, a.receivedAtEpochMs
                    FROM advances a
                    LEFT JOIN financial_transactions ft ON a.transactionId = ft.id
                    WHERE ft.status IS NULL OR ft.status != 'REVERSED'
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val recId = cursor.getString(0)
                        val compId = cursor.getString(1)
                        val ownerId = companyOwnerMap[compId] ?: continue
                        val cur = cursor.getString(3)
                        val amt = parseDecimalStrict(db, cursor.getString(4), "advances", recId, "amount")
                        val spent = parseDecimalStrict(db, cursor.getString(5), "advances", recId, "spentAmount")
                        val returned = parseDecimalStrict(db, cursor.getString(6), "advances", recId, "returnedAmount")
                        if (amt == null || spent == null || returned == null) {
                            corruptAdvanceGroups.add(Triple(ownerId, "COMPANY_ADVANCE", cur.uppercase()))
                            continue
                        }
                        val remaining = amt.subtract(spent).subtract(returned)
                        activeAdvances += ActiveSourceRecord(
                            id = recId,
                            companyId = compId,
                            ownerId = ownerId,
                            walletId = cursor.getString(2),
                            currencyCode = cur,
                            remaining = remaining,
                            createdAt = cursor.getLong(7)
                        )
                    }
                }
                processSourceRecords("COMPANY_ADVANCE", activeAdvances, corruptAdvanceGroups)

                val activeCollections = mutableListOf<ActiveSourceRecord>()
                val corruptCollectionGroups = mutableSetOf<Triple<String, String, String>>()
                db.query(
                    """
                    SELECT c.id, c.companyId, c.walletId, c.currencyCode, c.amount, c.handedOverAmount, c.spentFromCollectionAmount, c.refundedAmount, c.collectedAtEpochMs
                    FROM collections c
                    LEFT JOIN financial_transactions ft ON c.transactionId = ft.id
                    WHERE ft.status IS NULL OR ft.status != 'REVERSED'
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val recId = cursor.getString(0)
                        val compId = cursor.getString(1)
                        val ownerId = companyOwnerMap[compId] ?: continue
                        val cur = cursor.getString(3)
                        val amt = parseDecimalStrict(db, cursor.getString(4), "collections", recId, "amount")
                        val handed = parseDecimalStrict(db, cursor.getString(5), "collections", recId, "handedOverAmount")
                        val spent = parseDecimalStrict(db, cursor.getString(6), "collections", recId, "spentFromCollectionAmount")
                        val refunded = parseDecimalStrict(db, cursor.getString(7), "collections", recId, "refundedAmount")
                        if (amt == null || handed == null || spent == null || refunded == null) {
                            corruptCollectionGroups.add(Triple(ownerId, "CUSTOMER_COLLECTION", cur.uppercase()))
                            continue
                        }
                        val remaining = amt.subtract(handed).subtract(spent).subtract(refunded)
                        activeCollections += ActiveSourceRecord(
                            id = recId,
                            companyId = compId,
                            ownerId = ownerId,
                            walletId = cursor.getString(2),
                            currencyCode = cur,
                            remaining = remaining,
                            createdAt = cursor.getLong(8)
                        )
                    }
                }
                processSourceRecords("CUSTOMER_COLLECTION", activeCollections, corruptCollectionGroups)
            }
        }

        /**
         * Non-destructive Schema v4 -> v5 migration (FIX 19, 21, 28, 29, 30, 31, 33, 41):
         * - Adds operation_executions.fingerprintVersion (default 1 for historical rows; new rows use 2).
         * - Adds composite keyset pagination index on financial_transactions (transactionDateEpochMs, createdAtEpochMs, id).
         * - Adds isReversed, reversedAtEpochMs, reversalTransactionId to advances, collections, company_expenses, handovers
         *   and backfills isReversed=1 for any records whose financial_transactions.status = 'REVERSED'.
         * - Adds ownerId, fundingSourceType, idempotencyKey, ledgerRevisionSnapshot, isReversed, reversedAtEpochMs
         *   and adjustmentTransactionId index on reconciliations.
         * - Backfills missing fields on historical transaction_allocations strictly from provable joins (FIX 29).
         * - Audits V4 custody_source_wallet_allocations against actual ledger cash balances (including negatives) without
         *   deleting or randomly redistributing historical data (FIX 30).
         * - Scans core decimal fields strictly and logs CORRUPT_DECIMAL_VALUE conflicts without zeroing (FIX 31).
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureIntegrityConflictsTable(db)

                // 1. FIX 33: Operation execution fingerprint versioning (legacy rows = v1)
                db.execSQL("ALTER TABLE `operation_executions` ADD COLUMN `fingerprintVersion` INTEGER NOT NULL DEFAULT 1")

                // 2. FIX 41: Keyset pagination composite index on financial_transactions
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_transactionDateEpochMs_createdAtEpochMs_id` ON `financial_transactions` (`transactionDateEpochMs`, `createdAtEpochMs`, `id`)")

                // 3. FIX 19: Non-destructive reversal audit fields on operational custody/expense/handover records
                val reversibleTables = listOf("advances", "collections", "company_expenses", "handovers")
                reversibleTables.forEach { table ->
                    addColumnIfMissing(db, table, "isReversed", "INTEGER NOT NULL DEFAULT 0")
                    addColumnIfMissing(db, table, "reversedAtEpochMs", "INTEGER")
                    addColumnIfMissing(db, table, "reversalTransactionId", "TEXT")
                    db.execSQL(
                        """
                        UPDATE `$table`
                        SET `isReversed` = 1,
                            `reversalTransactionId` = (
                                SELECT rl.reversalTransactionId FROM `reversal_links` rl
                                WHERE rl.originalTransactionId = `$table`.transactionId
                                LIMIT 1
                            ),
                            `reversedAtEpochMs` = (
                                SELECT rl.createdAtEpochMs FROM `reversal_links` rl
                                WHERE rl.originalTransactionId = `$table`.transactionId
                                LIMIT 1
                            )
                        WHERE transactionId IN (
                            SELECT id FROM `financial_transactions` WHERE status = 'REVERSED'
                        )
                        """.trimIndent()
                    )
                }

                // 4. FIX 21: Reconciliation owner/source/idempotency/reversal audit fields
                addColumnIfMissing(db, "reconciliations", "ownerId", "TEXT")
                addColumnIfMissing(db, "reconciliations", "fundingSourceType", "TEXT")
                addColumnIfMissing(db, "reconciliations", "idempotencyKey", "TEXT")
                addColumnIfMissing(db, "reconciliations", "ledgerRevisionSnapshot", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "reconciliations", "isReversed", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "reconciliations", "reversedAtEpochMs", "INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reconciliations_adjustmentTransactionId` ON `reconciliations` (`adjustmentTransactionId`)")
                db.execSQL(
                    """
                    UPDATE `reconciliations`
                    SET `isReversed` = 1
                    WHERE adjustmentTransactionId IS NOT NULL
                      AND adjustmentTransactionId IN (
                          SELECT id FROM `financial_transactions` WHERE status = 'REVERSED'
                      )
                    """.trimIndent()
                )

                // 5. FIX 31: Strict decimal scan on core monetary tables (never zeroes corrupt strings)
                auditCorruptDecimalsV5(db)

                // 6. FIX 29: Deterministic backfill of missing historical transaction_allocations metadata
                backfillHistoricalTransactionAllocationsV5(db)

                // 7. FIX 30: Audit existing V4 custody_source_wallet_allocations vs ledger (including negatives)
                auditV4CustodyAllocationsAgainstLedger(db)

                // 8. Re-ensure SQLite uniqueness triggers remain installed
                installUniquenessTriggers(db)
            }

            private fun auditCorruptDecimalsV5(db: SupportSQLiteDatabase) {
                val scans = listOf(
                    Triple("financial_transactions", "id", listOf("amount")),
                    Triple("journal_lines", "id", listOf("debit", "credit", "functionalDebit", "functionalCredit")),
                    Triple("advances", "id", listOf("amount", "spentAmount", "approvedAmount", "returnedAmount")),
                    Triple("collections", "id", listOf("amount", "handedOverAmount", "spentFromCollectionAmount", "approvedExpenseAmount", "refundedAmount")),
                    Triple("custody_source_wallet_allocations", "id", listOf("remainingAmount")),
                    Triple("gold_lots", "id", listOf("originalGrossWeightGrams", "remainingGrossWeightGrams", "nonGoldWeightGrams", "remainingNonGoldWeightGrams", "remainingBookCost")),
                    Triple("debts", "id", listOf("originalAmount", "paidAmount")),
                    Triple("reconciliations", "id", listOf("bookBalance", "actualCountedBalance", "variance"))
                )
                scans.forEach { (table, idCol, cols) ->
                    val selectCols = (listOf(idCol) + cols).joinToString(", ") { "`$it`" }
                    db.query("SELECT $selectCols FROM `$table`").use { cursor ->
                        while (cursor.moveToNext()) {
                            val recId = cursor.getString(0)
                            cols.forEachIndexed { idx, col ->
                                parseDecimalStrict(db, cursor.getString(idx + 1), table, recId, col)
                            }
                        }
                    }
                }
            }

            private fun backfillHistoricalTransactionAllocationsV5(db: SupportSQLiteDatabase) {
                val targetKinds = setOf(
                    "WALLET_TRANSFER_CUSTODY",
                    "INTERCOMPANY_LENDER",
                    "INTERCOMPANY_SETTLE_DEBTOR",
                    "INTERCOMPANY_SETTLE_CREDITOR",
                    "CUSTODY_SALARY",
                    "CUSTOMER_REFUND"
                )
                val ownerToCompany = mutableMapOf<String, String>()
                db.query("SELECT id, ownerId FROM companies").use { c ->
                    while (c.moveToNext()) ownerToCompany[c.getString(1)] = c.getString(0)
                }

                data class RawAlloc(
                    val id: String,
                    val txId: String,
                    val kind: String,
                    val companyId: String?,
                    val walletId: String?,
                    val sourceType: String?,
                    val advanceId: String?,
                    val collectionId: String?,
                    val referenceId: String?
                )

                val incomplete = mutableListOf<RawAlloc>()
                db.query(
                    """
                    SELECT id, transactionId, allocationKind, companyId, walletId, sourceType, advanceId, collectionId, referenceId
                    FROM transaction_allocations
                    WHERE companyId IS NULL OR walletId IS NULL OR sourceType IS NULL
                    """.trimIndent()
                ).use { c ->
                    while (c.moveToNext()) {
                        val kind = c.getString(2)
                        if (kind in targetKinds) {
                            incomplete += RawAlloc(
                                id = c.getString(0),
                                txId = c.getString(1),
                                kind = kind,
                                companyId = c.getString(3),
                                walletId = c.getString(4),
                                sourceType = c.getString(5),
                                advanceId = c.getString(6),
                                collectionId = c.getString(7),
                                referenceId = c.getString(8)
                            )
                        }
                    }
                }
                if (incomplete.isEmpty()) return

                fun querySingleString(sql: String, args: Array<Any?>): String? {
                    db.query(sql, args).use { c ->
                        if (!c.moveToFirst()) return null
                        val first = if (c.isNull(0)) null else c.getString(0)
                        if (c.moveToNext()) return null // ambiguous multiple rows
                        return first
                    }
                }

                incomplete.forEach { alloc ->
                    // Mutually exclusive advanceId / collectionId check
                    if (!alloc.advanceId.isNullOrBlank() && !alloc.collectionId.isNullOrBlank()) {
                        recordMigrationConflict(
                            db = db,
                            id = "v5_alloc_both_sources_${alloc.id}",
                            conflictType = "LEGACY_INCOMPLETE_ALLOCATION",
                            tableName = "transaction_allocations",
                            recordId = alloc.id,
                            relatedId = alloc.txId,
                            descriptionAr = "تعارض تخصيص تاريخي (${alloc.kind}): يحتوي على advanceId وcollectionId معاً"
                        )
                        return@forEach
                    }

                    // Determine sourceType strictly from advanceId / collectionId
                    val derivedSource = when {
                        !alloc.sourceType.isNullOrBlank() -> alloc.sourceType
                        !alloc.advanceId.isNullOrBlank() -> "COMPANY_ADVANCE"
                        !alloc.collectionId.isNullOrBlank() -> "CUSTOMER_COLLECTION"
                        else -> null
                    }

                    // Determine companyId strictly from source record or linked financing/transaction
                    val sourceCompany = when {
                        !alloc.advanceId.isNullOrBlank() -> querySingleString("SELECT companyId FROM advances WHERE id = ?", arrayOf(alloc.advanceId))
                        !alloc.collectionId.isNullOrBlank() -> querySingleString("SELECT companyId FROM collections WHERE id = ?", arrayOf(alloc.collectionId))
                        else -> null
                    }

                    var resolvedCompany = alloc.companyId ?: sourceCompany
                    var resolvedWallet = alloc.walletId
                    var resolvedSource = derivedSource
                    var conflictReason: String? = null

                    if (alloc.companyId != null && sourceCompany != null && alloc.companyId != sourceCompany) {
                        conflictReason = "تعارض companyId في التخصيص مع سجل السلفة/المقبوض"
                    }

                    when (alloc.kind) {
                        "WALLET_TRANSFER_CUSTODY" -> {
                            // Original tx walletId is the sender wallet; verify against CASH credit journal line
                            val txWallet = querySingleString("SELECT walletId FROM financial_transactions WHERE id = ?", arrayOf(alloc.txId))
                            val txOwner = querySingleString("SELECT ownerId FROM financial_transactions WHERE id = ?", arrayOf(alloc.txId))
                            val creditWallets = mutableSetOf<String>()
                            db.query(
                                """
                                SELECT DISTINCT jl.walletId FROM journal_lines jl
                                INNER JOIN journal_entries je ON jl.journalEntryId = je.id
                                WHERE je.transactionId = ? AND jl.accountRole = 'CASH' AND jl.walletId IS NOT NULL AND jl.credit != '0'
                                """.trimIndent(),
                                arrayOf(alloc.txId)
                            ).use { c -> while (c.moveToNext()) creditWallets.add(c.getString(0)) }

                            if (resolvedCompany == null && txOwner != null) {
                                resolvedCompany = ownerToCompany[txOwner]
                            }
                            if (resolvedWallet == null) {
                                resolvedWallet = when {
                                    creditWallets.size == 1 && (txWallet == null || creditWallets.first() == txWallet) -> creditWallets.first()
                                    creditWallets.isEmpty() && !txWallet.isNullOrBlank() -> txWallet
                                    else -> {
                                        conflictReason = "تعذر إثبات محفظة الإرسال لتحويل العهدة التاريخي (${alloc.txId}) بشكل قطعي"
                                        null
                                    }
                                }
                            }
                        }

                        "INTERCOMPANY_LENDER" -> {
                            val financings = mutableListOf<Triple<String, String, String>>()
                            val sql = if (!alloc.referenceId.isNullOrBlank()) {
                                "SELECT lenderCompanyId, walletId, sourceType FROM intercompany_financings WHERE id = ?"
                            } else {
                                "SELECT lenderCompanyId, walletId, sourceType FROM intercompany_financings WHERE transactionId = ?"
                            }
                            val arg = if (!alloc.referenceId.isNullOrBlank()) alloc.referenceId else alloc.txId
                            db.query(sql, arrayOf(arg)).use { c ->
                                while (c.moveToNext()) {
                                    financings += Triple(c.getString(0), c.getString(1), c.getString(2))
                                }
                            }
                            val matching = financings.filter { (lComp, _, lSrc) ->
                                (resolvedCompany == null || lComp == resolvedCompany) &&
                                    (resolvedSource == null || lSrc == resolvedSource)
                            }
                            if (matching.size == 1) {
                                val (lComp, lWal, lSrc) = matching.first()
                                if (resolvedCompany == null) resolvedCompany = lComp
                                if (resolvedWallet == null) resolvedWallet = lWal
                                if (resolvedSource == null) resolvedSource = lSrc
                            } else if (resolvedCompany == null || resolvedWallet == null || resolvedSource == null) {
                                conflictReason = "تخصيص تمويل بين الشركات (${alloc.id}) يطابق ${matching.size} سجل تمويل ولا يمكن استنتاجه قطعياً"
                            }
                        }

                        "INTERCOMPANY_SETTLE_DEBTOR", "INTERCOMPANY_SETTLE_CREDITOR" -> {
                            val isDebtor = alloc.kind == "INTERCOMPANY_SETTLE_DEBTOR"
                            val rows = mutableListOf<Triple<String, String, String>>()
                            db.query(
                                """
                                SELECT icf.borrowerCompanyId, icf.lenderCompanyId,
                                       ics.debtorWalletId, ics.creditorWalletId,
                                       ics.debtorSourceType, ics.creditorSourceType
                                FROM intercompany_settlements ics
                                INNER JOIN intercompany_financings icf ON ics.financingId = icf.id
                                WHERE ics.settlementTransactionId = ?
                                """.trimIndent(),
                                arrayOf(alloc.txId)
                            ).use { c ->
                                while (c.moveToNext()) {
                                    rows += if (isDebtor) {
                                        Triple(c.getString(0), c.getString(2), c.getString(4))
                                    } else {
                                        Triple(c.getString(1), c.getString(3), c.getString(5))
                                    }
                                }
                            }
                            if (rows.size == 1) {
                                val (cId, wId, sType) = rows.first()
                                if (resolvedCompany == null) resolvedCompany = cId
                                else if (resolvedCompany != cId) conflictReason = "تعارض شركة تخصيص التسوية مع سجل التسوية"
                                if (resolvedWallet == null) resolvedWallet = wId
                                if (resolvedSource == null) resolvedSource = sType
                            } else if (resolvedCompany == null || resolvedWallet == null || resolvedSource == null) {
                                conflictReason = "تعذر ربط تخصيص تسوية الشركات (${alloc.id}) بسجل تسوية واحد"
                            }
                        }

                        "CUSTODY_SALARY", "CUSTOMER_REFUND" -> {
                            // Strictly prove walletId from referenceId ONLY IF it matches the CASH credit line on the original transaction
                            val creditWallets = mutableSetOf<String>()
                            db.query(
                                """
                                SELECT DISTINCT jl.walletId FROM journal_lines jl
                                INNER JOIN journal_entries je ON jl.journalEntryId = je.id
                                WHERE je.transactionId = ? AND jl.accountRole = 'CASH' AND jl.walletId IS NOT NULL AND jl.credit != '0'
                                """.trimIndent(),
                                arrayOf(alloc.txId)
                            ).use { c -> while (c.moveToNext()) creditWallets.add(c.getString(0)) }

                            if (resolvedWallet == null) {
                                val refWallet = alloc.referenceId?.takeIf { it.isNotBlank() }
                                resolvedWallet = when {
                                    refWallet != null && creditWallets.size == 1 && creditWallets.first() == refWallet -> refWallet
                                    refWallet == null && creditWallets.size == 1 -> creditWallets.first()
                                    else -> {
                                        conflictReason = "تعذر إثبات محفظة الصرف الفعلية للتخصيص (${alloc.kind}/${alloc.id}) — لا يُسمح بالتخمين"
                                        null
                                    }
                                }
                            }
                            if (alloc.kind == "CUSTOMER_REFUND" && resolvedSource == null) {
                                resolvedSource = "CUSTOMER_COLLECTION"
                            }
                        }
                    }

                    if (conflictReason == null && !resolvedCompany.isNullOrBlank() && !resolvedWallet.isNullOrBlank() && !resolvedSource.isNullOrBlank()) {
                        db.execSQL(
                            "UPDATE `transaction_allocations` SET `companyId` = ?, `walletId` = ?, `sourceType` = ? WHERE `id` = ?",
                            arrayOf(resolvedCompany, resolvedWallet, resolvedSource, alloc.id)
                        )
                    } else {
                        recordMigrationConflict(
                            db = db,
                            id = "v5_alloc_incomplete_${alloc.id}",
                            conflictType = "LEGACY_INCOMPLETE_ALLOCATION",
                            tableName = "transaction_allocations",
                            recordId = alloc.id,
                            relatedId = alloc.txId,
                            descriptionAr = conflictReason ?: "تخصيص تاريخي ناقص (${alloc.kind}) للحركة (${alloc.txId}) — يتطلب مراجعة يدوية قبل العكس"
                        )
                    }
                }
            }

            private fun auditV4CustodyAllocationsAgainstLedger(db: SupportSQLiteDatabase) {
                val ledgerMap = mutableMapOf<List<String>, BigDecimal>()
                db.query(
                    """
                    SELECT jl.id, jl.ownerId, jl.fundingSourceType, UPPER(jl.currencyCode), jl.walletId, jl.debit, jl.credit
                    FROM journal_lines jl
                    INNER JOIN journal_entries je ON jl.journalEntryId = je.id
                    INNER JOIN financial_transactions ft ON je.transactionId = ft.id
                    WHERE ft.status != 'DRAFT'
                      AND jl.accountRole = 'CASH'
                      AND jl.walletId IS NOT NULL
                      AND jl.fundingSourceType IN ('COMPANY_ADVANCE', 'CUSTOMER_COLLECTION')
                    """.trimIndent()
                ).use { c ->
                    while (c.moveToNext()) {
                        val lineId = c.getString(0)
                        val d = parseDecimalStrict(db, c.getString(5), "journal_lines", lineId, "debit") ?: continue
                        val cr = parseDecimalStrict(db, c.getString(6), "journal_lines", lineId, "credit") ?: continue
                        val key = listOf(c.getString(1), c.getString(2), c.getString(3), c.getString(4))
                        ledgerMap[key] = (ledgerMap[key] ?: BigDecimal.ZERO).add(d).subtract(cr)
                    }
                }

                val cwaMap = mutableMapOf<List<String>, BigDecimal>()
                db.query(
                    "SELECT id, ownerId, sourceType, UPPER(currencyCode), walletId, remainingAmount FROM custody_source_wallet_allocations"
                ).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val rem = parseDecimalStrict(db, c.getString(5), "custody_source_wallet_allocations", id, "remainingAmount") ?: continue
                        val key = listOf(c.getString(1), c.getString(2), c.getString(3), c.getString(4))
                        cwaMap[key] = (cwaMap[key] ?: BigDecimal.ZERO).add(rem)
                    }
                }

                val allKeys = (ledgerMap.keys + cwaMap.keys).distinct()
                allKeys.forEach { key ->
                    val ledgerBal = ledgerMap[key] ?: BigDecimal.ZERO
                    val cwaBal = cwaMap[key] ?: BigDecimal.ZERO
                    if (ledgerBal < BigDecimal.ZERO || cwaBal < BigDecimal.ZERO) {
                        recordMigrationConflict(
                            db = db,
                            id = "v5_custody_neg_${key.joinToString("_")}",
                            conflictType = "LEGACY_NEGATIVE_CUSTODY_BALANCE",
                            tableName = "custody_source_wallet_allocations",
                            recordId = key[3],
                            relatedId = "${key[0]}:${key[1]}:${key[2]}",
                            descriptionAr = "رُصد رصيد عهدة سالب في قاعدة V4 (الأستاذ=${normalizeDecimalStr(ledgerBal)}، التخصيص=${normalizeDecimalStr(cwaBal)}) للمحفظة (${key[3]}) — تم الحفاظ على السجل للمراجعة"
                        )
                    } else if (ledgerBal.compareTo(cwaBal) != 0) {
                        recordMigrationConflict(
                            db = db,
                            id = "v5_custody_mismatch_${key.joinToString("_")}",
                            conflictType = "LEGACY_CUSTODY_LEDGER_MISMATCH",
                            tableName = "custody_source_wallet_allocations",
                            recordId = key[3],
                            relatedId = "${key[0]}:${key[1]}:${key[2]}",
                            descriptionAr = "تباين تاريخي في قاعدة V4 بين تخصيص العهدة (${normalizeDecimalStr(cwaBal)}) ورصيد دفتر الأستاذ (${normalizeDecimalStr(ledgerBal)}) للعملة (${key[2]})"
                        )
                    }
                }
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureIntegrityConflictsTable(db)

                // 1. Add V6 columns on customers & financial_transactions
                addColumnIfMissing(db, "customers", "normalizedSearchKey", "TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_normalizedSearchKey` ON `customers` (`normalizedSearchKey`)")
                db.execSQL("UPDATE `customers` SET `normalizedSearchKey` = TRIM(`normalizedSearchName` || ' ' || `normalizedPrimaryPhone`)")

                addColumnIfMissing(db, "financial_transactions", "normalizedDescription", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "financial_transactions", "ledgerRevision", "INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_normalizedDescription` ON `financial_transactions` (`normalizedDescription`)")
                db.execSQL("UPDATE `financial_transactions` SET `normalizedDescription` = TRIM(LOWER(`description`))")

                // 2. Add reconciledShortageAmount on advances & collections
                addColumnIfMissing(db, "advances", "reconciledShortageAmount", "TEXT NOT NULL DEFAULT '0'")
                addColumnIfMissing(db, "collections", "reconciledShortageAmount", "TEXT NOT NULL DEFAULT '0'")

                // 3. Log any pre-existing orphan allocations/records before FK table rebuilds (preserving historical rows)
                db.query("SELECT a.id, a.transactionId FROM `transaction_allocations` a LEFT JOIN `financial_transactions` t ON t.id = a.transactionId WHERE t.id IS NULL").use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val txId = c.getString(1)
                        recordMigrationConflict(db, "v6_orphan_alloc_$id", "ORPHAN_ALLOCATION", "transaction_allocations", id, txId, "تخصيص يتيم يشير إلى حركة مفقودة ($txId)")
                    }
                }

                // 4. Rebuild FK-protected tables with ForeignKey.RESTRICT (FIX 07 & FIX 08)
                db.execSQL("PRAGMA foreign_keys = OFF")

                // 4a. transaction_allocations
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transaction_allocations_new` (
                        `id` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `allocationKind` TEXT NOT NULL,
                        `companyId` TEXT,
                        `walletId` TEXT,
                        `sourceType` TEXT,
                        `advanceId` TEXT,
                        `collectionId` TEXT,
                        `referenceId` TEXT,
                        `amount` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`transactionId`) REFERENCES `financial_transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `transaction_allocations_new` SELECT `id`,`transactionId`,`allocationKind`,`companyId`,`walletId`,`sourceType`,`advanceId`,`collectionId`,`referenceId`,`amount`,`createdAtEpochMs` FROM `transaction_allocations`")
                db.execSQL("DROP TABLE `transaction_allocations`")
                db.execSQL("ALTER TABLE `transaction_allocations_new` RENAME TO `transaction_allocations`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_transactionId` ON `transaction_allocations` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_allocationKind` ON `transaction_allocations` (`allocationKind`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_advanceId` ON `transaction_allocations` (`advanceId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_collectionId` ON `transaction_allocations` (`collectionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_allocations_allocationKind_referenceId` ON `transaction_allocations` (`allocationKind`, `referenceId`)")

                // 4b. advances
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `advances_new` (
                        `id` TEXT NOT NULL,
                        `internalNumber` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `companyId` TEXT NOT NULL,
                        `walletId` TEXT NOT NULL,
                        `amount` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `spentAmount` TEXT NOT NULL,
                        `approvedAmount` TEXT NOT NULL,
                        `returnedAmount` TEXT NOT NULL,
                        `reconciledShortageAmount` TEXT NOT NULL DEFAULT '0',
                        `accountantConfirmedBalance` TEXT,
                        `deliveredBy` TEXT NOT NULL,
                        `companyVoucherNumber` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `receivedAtEpochMs` INTEGER NOT NULL,
                        `attachmentUri` TEXT,
                        `isReversed` INTEGER NOT NULL DEFAULT 0,
                        `reversedAtEpochMs` INTEGER,
                        `reversalTransactionId` TEXT,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`transactionId`) REFERENCES `financial_transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `advances_new` SELECT `id`,`internalNumber`,`transactionId`,`companyId`,`walletId`,`amount`,`currencyCode`,`spentAmount`,`approvedAmount`,`returnedAmount`,`reconciledShortageAmount`,`accountantConfirmedBalance`,`deliveredBy`,`companyVoucherNumber`,`description`,`receivedAtEpochMs`,`attachmentUri`,`isReversed`,`reversedAtEpochMs`,`reversalTransactionId` FROM `advances`")
                db.execSQL("DROP TABLE `advances`")
                db.execSQL("ALTER TABLE `advances_new` RENAME TO `advances`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_advances_companyId` ON `advances` (`companyId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_advances_transactionId` ON `advances` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_advances_companyId_currencyCode_receivedAtEpochMs` ON `advances` (`companyId`, `currencyCode`, `receivedAtEpochMs`)")

                // 4c. collections
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `collections_new` (
                        `id` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `companyId` TEXT NOT NULL,
                        `customerId` TEXT,
                        `customerAccountNumberSnapshot` TEXT NOT NULL,
                        `customerNameSnapshot` TEXT NOT NULL,
                        `customerPhoneSnapshot` TEXT NOT NULL,
                        `amount` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `walletId` TEXT NOT NULL,
                        `paymentMethod` TEXT NOT NULL,
                        `receiptNumber` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `attachmentUri` TEXT,
                        `handedOverAmount` TEXT NOT NULL,
                        `spentFromCollectionAmount` TEXT NOT NULL,
                        `approvedExpenseAmount` TEXT NOT NULL,
                        `refundedAmount` TEXT NOT NULL,
                        `reconciledShortageAmount` TEXT NOT NULL DEFAULT '0',
                        `collectedAtEpochMs` INTEGER NOT NULL,
                        `isReversed` INTEGER NOT NULL DEFAULT 0,
                        `reversedAtEpochMs` INTEGER,
                        `reversalTransactionId` TEXT,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`transactionId`) REFERENCES `financial_transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `collections_new` SELECT `id`,`transactionId`,`companyId`,`customerId`,`customerAccountNumberSnapshot`,`customerNameSnapshot`,`customerPhoneSnapshot`,`amount`,`currencyCode`,`walletId`,`paymentMethod`,`receiptNumber`,`description`,`attachmentUri`,`handedOverAmount`,`spentFromCollectionAmount`,`approvedExpenseAmount`,`refundedAmount`,`reconciledShortageAmount`,`collectedAtEpochMs`,`isReversed`,`reversedAtEpochMs`,`reversalTransactionId` FROM `collections`")
                db.execSQL("DROP TABLE `collections`")
                db.execSQL("ALTER TABLE `collections_new` RENAME TO `collections`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collections_companyId` ON `collections` (`companyId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collections_customerId` ON `collections` (`customerId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_collections_transactionId` ON `collections` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collections_collectedAtEpochMs` ON `collections` (`collectedAtEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collections_companyId_currencyCode_collectedAtEpochMs` ON `collections` (`companyId`, `currencyCode`, `collectedAtEpochMs`)")

                // 4d. company_expenses
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `company_expenses_new` (
                        `id` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `companyId` TEXT NOT NULL,
                        `expenseCategory` TEXT NOT NULL,
                        `totalAmount` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `approvedAmount` TEXT NOT NULL,
                        `rejectedAmount` TEXT NOT NULL,
                        `rejectionReason` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `voucherNumber` TEXT NOT NULL,
                        `attachmentUri` TEXT,
                        `expenseDateEpochMs` INTEGER NOT NULL,
                        `isReversed` INTEGER NOT NULL DEFAULT 0,
                        `reversedAtEpochMs` INTEGER,
                        `reversalTransactionId` TEXT,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`transactionId`) REFERENCES `financial_transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `company_expenses_new` SELECT `id`,`transactionId`,`companyId`,`expenseCategory`,`totalAmount`,`currencyCode`,`approvedAmount`,`rejectedAmount`,`rejectionReason`,`description`,`voucherNumber`,`attachmentUri`,`expenseDateEpochMs`,`isReversed`,`reversedAtEpochMs`,`reversalTransactionId` FROM `company_expenses`")
                db.execSQL("DROP TABLE `company_expenses`")
                db.execSQL("ALTER TABLE `company_expenses_new` RENAME TO `company_expenses`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_company_expenses_companyId` ON `company_expenses` (`companyId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_company_expenses_transactionId` ON `company_expenses` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_company_expenses_expenseDateEpochMs` ON `company_expenses` (`expenseDateEpochMs`)")

                // 4e. custody_source_wallet_allocations
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `custody_source_wallet_allocations_new` (
                        `id` TEXT NOT NULL,
                        `companyId` TEXT NOT NULL,
                        `ownerId` TEXT NOT NULL,
                        `walletId` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `sourceRecordId` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `remainingAmount` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`companyId`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(`walletId`) REFERENCES `wallets`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(`ownerId`) REFERENCES `owners`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `custody_source_wallet_allocations_new` SELECT `id`,`companyId`,`ownerId`,`walletId`,`sourceType`,`sourceRecordId`,`currencyCode`,`remainingAmount`,`createdAtEpochMs`,`updatedAtEpochMs` FROM `custody_source_wallet_allocations`")
                db.execSQL("DROP TABLE `custody_source_wallet_allocations`")
                db.execSQL("ALTER TABLE `custody_source_wallet_allocations_new` RENAME TO `custody_source_wallet_allocations`")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_sourceType_sourceRecordId_walletId_currencyCode` ON `custody_source_wallet_allocations` (`sourceType`, `sourceRecordId`, `walletId`, `currencyCode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_companyId_walletId_sourceType_currencyCode` ON `custody_source_wallet_allocations` (`companyId`, `walletId`, `sourceType`, `currencyCode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_sourceType_sourceRecordId` ON `custody_source_wallet_allocations` (`sourceType`, `sourceRecordId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_walletId` ON `custody_source_wallet_allocations` (`walletId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_custody_source_wallet_allocations_ownerId` ON `custody_source_wallet_allocations` (`ownerId`)")

                // 4f. gold_disposals
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `gold_disposals_new` (
                        `id` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `goldLotId` TEXT NOT NULL,
                        `method` TEXT NOT NULL,
                        `karat` TEXT NOT NULL,
                        `soldGrossWeightGrams` TEXT NOT NULL,
                        `soldNonGoldWeightGrams` TEXT NOT NULL,
                        `soldNetGoldWeightGrams` TEXT NOT NULL,
                        `allocatedCostBasis` TEXT NOT NULL,
                        `saleProceeds` TEXT NOT NULL,
                        `realizedProfitLoss` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `acquisitionCurrencyCode` TEXT NOT NULL,
                        `fxRateUsed` TEXT,
                        `isReversed` INTEGER NOT NULL DEFAULT 0,
                        `hasAmbiguousLegacyWeight` INTEGER NOT NULL,
                        `soldAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`goldLotId`) REFERENCES `gold_lots`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `gold_disposals_new` SELECT `id`,`transactionId`,`goldLotId`,`method`,`karat`,`soldGrossWeightGrams`,`soldNonGoldWeightGrams`,`soldNetGoldWeightGrams`,`allocatedCostBasis`,`saleProceeds`,`realizedProfitLoss`,`currencyCode`,`acquisitionCurrencyCode`,`fxRateUsed`,`isReversed`,`hasAmbiguousLegacyWeight`,`soldAtEpochMs` FROM `gold_disposals`")
                db.execSQL("DROP TABLE `gold_disposals`")
                db.execSQL("ALTER TABLE `gold_disposals_new` RENAME TO `gold_disposals`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gold_disposals_goldLotId` ON `gold_disposals` (`goldLotId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gold_disposals_transactionId` ON `gold_disposals` (`transactionId`)")

                // 4g. debt_payments (RESTRICT instead of CASCADE)
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `debt_payments_new` (
                        `id` TEXT NOT NULL,
                        `debtId` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `principalPaid` TEXT NOT NULL,
                        `interestOrFeePaid` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `isReversed` INTEGER NOT NULL DEFAULT 0,
                        `paidAtEpochMs` INTEGER NOT NULL,
                        `note` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`debtId`) REFERENCES `debts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `debt_payments_new` SELECT `id`,`debtId`,`transactionId`,`principalPaid`,`interestOrFeePaid`,`currencyCode`,`isReversed`,`paidAtEpochMs`,`note` FROM `debt_payments`")
                db.execSQL("DROP TABLE `debt_payments`")
                db.execSQL("ALTER TABLE `debt_payments_new` RENAME TO `debt_payments`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_debt_payments_debtId` ON `debt_payments` (`debtId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_debt_payments_transactionId` ON `debt_payments` (`transactionId`)")

                // 4h. reconciliations (FK + unique idempotencyKey)
                db.query(
                    """
                    SELECT id, idempotencyKey FROM `reconciliations`
                    WHERE idempotencyKey IS NOT NULL AND idempotencyKey IN (
                        SELECT idempotencyKey FROM `reconciliations` WHERE idempotencyKey IS NOT NULL GROUP BY idempotencyKey HAVING COUNT(*) > 1
                    )
                    ORDER BY rowid ASC
                    """.trimIndent()
                ).use { c ->
                    val seenKeys = hashSetOf<String>()
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val key = c.getString(1)
                        if (!seenKeys.add(key)) {
                            recordMigrationConflict(db, "v6_dup_rec_$id", "LEGACY_DUPLICATE_RECONCILIATION_KEY", "reconciliations", id, key, "تكرار مفتاح جرد تاريخي ($key)")
                            db.execSQL("UPDATE `reconciliations` SET `idempotencyKey` = NULL WHERE `id` = ?", arrayOf<Any?>(id))
                        }
                    }
                }
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reconciliations_new` (
                        `id` TEXT NOT NULL,
                        `walletId` TEXT NOT NULL,
                        `currencyCode` TEXT NOT NULL,
                        `ownerId` TEXT,
                        `fundingSourceType` TEXT,
                        `bookBalance` TEXT NOT NULL,
                        `actualCountedBalance` TEXT NOT NULL,
                        `variance` TEXT NOT NULL,
                        `denominationsJson` TEXT NOT NULL,
                        `reason` TEXT NOT NULL,
                        `notes` TEXT NOT NULL,
                        `isSettled` INTEGER NOT NULL,
                        `adjustmentTransactionId` TEXT,
                        `idempotencyKey` TEXT,
                        `ledgerRevisionSnapshot` TEXT NOT NULL,
                        `isReversed` INTEGER NOT NULL DEFAULT 0,
                        `reversedAtEpochMs` INTEGER,
                        `reconciledAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`adjustmentTransactionId`) REFERENCES `financial_transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `reconciliations_new` SELECT `id`,`walletId`,`currencyCode`,`ownerId`,`fundingSourceType`,`bookBalance`,`actualCountedBalance`,`variance`,`denominationsJson`,`reason`,`notes`,`isSettled`,`adjustmentTransactionId`,`idempotencyKey`,`ledgerRevisionSnapshot`,`isReversed`,`reversedAtEpochMs`,`reconciledAtEpochMs` FROM `reconciliations`")
                db.execSQL("DROP TABLE `reconciliations`")
                db.execSQL("ALTER TABLE `reconciliations_new` RENAME TO `reconciliations`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reconciliations_walletId` ON `reconciliations` (`walletId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reconciliations_reconciledAtEpochMs` ON `reconciliations` (`reconciledAtEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reconciliations_adjustmentTransactionId` ON `reconciliations` (`adjustmentTransactionId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_reconciliations_idempotencyKey` ON `reconciliations` (`idempotencyKey`)")

                db.execSQL("PRAGMA foreign_keys = ON")
                installUniquenessTriggers(db)
            }
        }

        fun createEncrypted(context: Context, passphraseBytes: ByteArray): HesabatiDatabase {
            System.loadLibrary("sqlcipher")
            val factory = SupportOpenHelperFactory(passphraseBytes)
            return Room.databaseBuilder(
                context.applicationContext,
                HesabatiDatabase::class.java,
                DB_NAME
            )
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .addCallback(integrityTriggersCallback)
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .addCallback(integrityTriggersCallback)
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .addCallback(integrityTriggersCallback)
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .addCallback(integrityTriggersCallback)
                .allowMainThreadQueries()
                .build()
        }
    }
}

