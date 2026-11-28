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
        const val SCHEMA_VERSION = 4

        private fun normalizeDecimalStr(value: BigDecimal): String {
            val stripped = value.stripTrailingZeros()
            return if (stripped.compareTo(BigDecimal.ZERO) == 0) "0" else stripped.toPlainString()
        }

        private fun parseDecimal(raw: String?): BigDecimal =
            raw?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO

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
                db.query(
                    """
                    SELECT id, karat, currencyCode, originalGrossWeightGrams, remainingGrossWeightGrams,
                           nonGoldWeightGrams, purchasePrice, craftingFee, commission, isDivisible
                    FROM gold_lots
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val lot = LegacyLot(
                            id = cursor.getString(0),
                            karat = cursor.getString(1) ?: "24",
                            currencyCode = cursor.getString(2) ?: "USD",
                            origGross = parseDecimal(cursor.getString(3)),
                            remGross = parseDecimal(cursor.getString(4)),
                            origNonGold = parseDecimal(cursor.getString(5)),
                            totalCost = parseDecimal(cursor.getString(6))
                                .add(parseDecimal(cursor.getString(7)))
                                .add(parseDecimal(cursor.getString(8))),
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
                        val d = LegacyDisposal(
                            id = cursor.getString(0),
                            lotId = cursor.getString(1),
                            soldGross = parseDecimal(cursor.getString(2)),
                            allocatedCostBasis = parseDecimal(cursor.getString(3)),
                            currencyCode = cursor.getString(4) ?: "USD"
                        )
                        disposalsByLot.getOrPut(d.lotId) { mutableListOf() }.add(d)
                    }
                }

                legacyLots.values.forEach { lot ->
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
                        val soldGross = parseDecimal(cursor.getString(2))
                        val soldNonGold = parseDecimal(cursor.getString(3))
                        val origGross = parseDecimal(cursor.getString(4))
                        val origNonGold = parseDecimal(cursor.getString(5))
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
                val ledgerCashByOwnerSourceCurWallet = mutableMapOf<Triple<String, String, String>, MutableMap<String, BigDecimal>>()
                db.query(
                    """
                    SELECT jl.ownerId, jl.fundingSourceType, UPPER(jl.currencyCode), jl.walletId, jl.debit, jl.credit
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
                        val ownerId = cursor.getString(0)
                        val sourceType = cursor.getString(1)
                        val cur = cursor.getString(2)
                        val walletId = cursor.getString(3)
                        val net = parseDecimal(cursor.getString(4)).subtract(parseDecimal(cursor.getString(5)))
                        val key = Triple(ownerId, sourceType, cur)
                        val walletMap = ledgerCashByOwnerSourceCurWallet.getOrPut(key) { mutableMapOf() }
                        walletMap[walletId] = (walletMap[walletId] ?: BigDecimal.ZERO).add(net)
                    }
                }

                // Helper to backfill a source type (advances or collections)
                data class ActiveSourceRecord(
                    val id: String,
                    val companyId: String,
                    val ownerId: String,
                    val walletId: String,
                    val currencyCode: String,
                    val remaining: BigDecimal,
                    val createdAt: Long
                )

                fun processSourceRecords(sourceType: String, records: List<ActiveSourceRecord>) {
                    val grouped = records.groupBy { Triple(it.ownerId, sourceType, it.currencyCode.uppercase()) }
                    grouped.forEach { (key, groupRecords) ->
                        val walletBalances = ledgerCashByOwnerSourceCurWallet[key].orEmpty()
                            .filterValues { it > BigDecimal.ZERO }
                        val sumByOriginalWallet = groupRecords.groupBy { it.walletId }
                            .mapValues { (_, list) -> list.fold(BigDecimal.ZERO) { acc, r -> acc.add(r.remaining) } }
                            .filterValues { it > BigDecimal.ZERO }

                        val exactWalletMatch = walletBalances.keys == sumByOriginalWallet.keys &&
                            walletBalances.all { (wId, bal) ->
                                (sumByOriginalWallet[wId] ?: BigDecimal.ZERO).compareTo(bal) == 0
                            }

                        when {
                            exactWalletMatch || walletBalances.isEmpty() -> {
                                // Provable 1-to-1 match with original wallets
                                groupRecords.filter { it.remaining > BigDecimal.ZERO }.forEach { rec ->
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
                            groupRecords.count { it.remaining > BigDecimal.ZERO } == 1 -> {
                                // Single active source record: exact distribution across wallets is provable from ledger
                                val single = groupRecords.first { it.remaining > BigDecimal.ZERO }
                                val ledgerTotal = walletBalances.values.fold(BigDecimal.ZERO) { a, b -> a.add(b) }
                                if (ledgerTotal.compareTo(single.remaining) == 0) {
                                    walletBalances.forEach { (wId, wBal) ->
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
                                // Multiple active records across transferred wallets: cannot guess without inventing ownership
                                val companyId = groupRecords.first().companyId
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
                db.query(
                    """
                    SELECT a.id, a.companyId, a.walletId, a.currencyCode, a.amount, a.spentAmount, a.returnedAmount, a.receivedAtEpochMs
                    FROM advances a
                    LEFT JOIN financial_transactions ft ON a.transactionId = ft.id
                    WHERE ft.status IS NULL OR ft.status != 'REVERSED'
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val compId = cursor.getString(1)
                        val ownerId = companyOwnerMap[compId] ?: continue
                        val remaining = parseDecimal(cursor.getString(4))
                            .subtract(parseDecimal(cursor.getString(5)))
                            .subtract(parseDecimal(cursor.getString(6)))
                        activeAdvances += ActiveSourceRecord(
                            id = cursor.getString(0),
                            companyId = compId,
                            ownerId = ownerId,
                            walletId = cursor.getString(2),
                            currencyCode = cursor.getString(3),
                            remaining = remaining,
                            createdAt = cursor.getLong(7)
                        )
                    }
                }
                processSourceRecords("COMPANY_ADVANCE", activeAdvances)

                val activeCollections = mutableListOf<ActiveSourceRecord>()
                db.query(
                    """
                    SELECT c.id, c.companyId, c.walletId, c.currencyCode, c.amount, c.handedOverAmount, c.spentFromCollectionAmount, c.refundedAmount, c.collectedAtEpochMs
                    FROM collections c
                    LEFT JOIN financial_transactions ft ON c.transactionId = ft.id
                    WHERE ft.status IS NULL OR ft.status != 'REVERSED'
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val compId = cursor.getString(1)
                        val ownerId = companyOwnerMap[compId] ?: continue
                        val remaining = parseDecimal(cursor.getString(4))
                            .subtract(parseDecimal(cursor.getString(5)))
                            .subtract(parseDecimal(cursor.getString(6)))
                            .subtract(parseDecimal(cursor.getString(7)))
                        activeCollections += ActiveSourceRecord(
                            id = cursor.getString(0),
                            companyId = compId,
                            ownerId = ownerId,
                            walletId = cursor.getString(2),
                            currencyCode = cursor.getString(3),
                            remaining = remaining,
                            createdAt = cursor.getLong(8)
                        )
                    }
                }
                processSourceRecords("CUSTOMER_COLLECTION", activeCollections)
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .addCallback(integrityTriggersCallback)
                .allowMainThreadQueries()
                .build()
        }
    }
}

