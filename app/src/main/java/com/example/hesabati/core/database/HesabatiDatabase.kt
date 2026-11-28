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
        AdvanceEntity::class,
        CollectionEntity::class,
        CompanyExpenseEntity::class,
        ExpenseFundingSplitEntity::class,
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
    version = 2,
    exportSchema = false
)
@TypeConverters(HesabatiTypeConverters::class)
abstract class HesabatiDatabase : RoomDatabase() {
    abstract fun coreAdminDao(): CoreAdminDao
    abstract fun ledgerDao(): LedgerDao
    abstract fun professionalDao(): ProfessionalDao
    abstract fun personalWealthDao(): PersonalWealthDao
    abstract fun closingReportingDao(): ClosingReportingDao

    /**
     * Flushes SQLite WAL safely into the main database file prior to creating an encrypted backup.
     */
    fun checkpointWal() {
        openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { cursor ->
            cursor.moveToFirst()
        }
    }

    companion object {
        const val DB_NAME = "hesabati_encrypted.db"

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
                .addMigrations(MIGRATION_1_2)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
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
                .addMigrations(MIGRATION_1_2)
                .allowMainThreadQueries()
                .build()
        }
    }
}
