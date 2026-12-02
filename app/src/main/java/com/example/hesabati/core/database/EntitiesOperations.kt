package com.example.hesabati.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.hesabati.core.model.ConfirmationStage
import com.example.hesabati.core.model.DebtDirection
import com.example.hesabati.core.model.DebtStatus
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.GoldAssetType
import com.example.hesabati.core.model.GoldDisposalMethod
import com.example.hesabati.core.model.PaymentMethod
import com.example.hesabati.core.model.ReportType
import com.example.hesabati.core.model.SettlementType
import java.math.BigDecimal
import java.util.UUID

// ======================== PROFESSIONAL FINANCE: ADVANCES, COLLECTIONS, EXPENSES, HANDOVERS ========================

@Entity(
    tableName = "advances",
    foreignKeys = [
        ForeignKey(entity = FinancialTransactionEntity::class, parentColumns = ["id"], childColumns = ["transactionId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index("companyId"),
        Index("transactionId", unique = true),
        Index(value = ["companyId", "currencyCode", "receivedAtEpochMs"])
    ]
)
data class AdvanceEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val internalNumber: String,
    val transactionId: String,
    val companyId: String,
    val walletId: String,
    val amount: BigDecimal,
    val currencyCode: String,
    val spentAmount: BigDecimal = BigDecimal.ZERO,
    val approvedAmount: BigDecimal = BigDecimal.ZERO,
    val returnedAmount: BigDecimal = BigDecimal.ZERO,
    @ColumnInfo(defaultValue = "0") val reconciledShortageAmount: BigDecimal = BigDecimal.ZERO,
    val accountantConfirmedBalance: BigDecimal? = null,
    val deliveredBy: String = "",
    val companyVoucherNumber: String = "",
    val description: String = "",
    val receivedAtEpochMs: Long,
    val attachmentUri: String? = null,
    @ColumnInfo(defaultValue = "0") val isReversed: Boolean = false,
    val reversedAtEpochMs: Long? = null,
    val reversalTransactionId: String? = null
) {
    val remainingCash: BigDecimal get() = if (isReversed) BigDecimal.ZERO else amount.subtract(spentAmount).subtract(returnedAmount).subtract(reconciledShortageAmount)
    val expectedAccountingBalance: BigDecimal get() = if (isReversed) BigDecimal.ZERO else amount.subtract(approvedAmount).subtract(returnedAmount).subtract(reconciledShortageAmount)
    val matchingVariance: BigDecimal? get() = if (isReversed) null else accountantConfirmedBalance?.subtract(expectedAccountingBalance)
}

@Entity(
    tableName = "collections",
    foreignKeys = [
        ForeignKey(entity = FinancialTransactionEntity::class, parentColumns = ["id"], childColumns = ["transactionId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index("companyId"),
        Index("customerId"),
        Index("transactionId", unique = true),
        Index("collectedAtEpochMs"),
        Index(value = ["companyId", "currencyCode", "collectedAtEpochMs"])
    ]
)
data class CollectionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val companyId: String,
    val customerId: String?,
    // Snapshot preserved permanently so editing customer card never mutates historical reports
    val customerAccountNumberSnapshot: String = "",
    val customerNameSnapshot: String,
    val customerPhoneSnapshot: String = "",
    val amount: BigDecimal,
    val currencyCode: String,
    val walletId: String,
    val paymentMethod: PaymentMethod = PaymentMethod.CASH,
    val receiptNumber: String = "",
    val description: String = "",
    val attachmentUri: String? = null,
    val handedOverAmount: BigDecimal = BigDecimal.ZERO,
    val spentFromCollectionAmount: BigDecimal = BigDecimal.ZERO,
    val approvedExpenseAmount: BigDecimal = BigDecimal.ZERO,
    val refundedAmount: BigDecimal = BigDecimal.ZERO,
    @ColumnInfo(defaultValue = "0") val reconciledShortageAmount: BigDecimal = BigDecimal.ZERO,
    val collectedAtEpochMs: Long,
    @ColumnInfo(defaultValue = "0") val isReversed: Boolean = false,
    val reversedAtEpochMs: Long? = null,
    val reversalTransactionId: String? = null
) {
    val remainingCash: BigDecimal
        get() = if (isReversed) BigDecimal.ZERO else amount.subtract(handedOverAmount).subtract(spentFromCollectionAmount).subtract(refundedAmount).subtract(reconciledShortageAmount)
}

@Entity(
    tableName = "company_expenses",
    foreignKeys = [
        ForeignKey(entity = FinancialTransactionEntity::class, parentColumns = ["id"], childColumns = ["transactionId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index("companyId"), Index("transactionId", unique = true), Index("expenseDateEpochMs")]
)
data class CompanyExpenseEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val companyId: String,
    val expenseCategory: String,
    val totalAmount: BigDecimal,
    val currencyCode: String,
    val approvedAmount: BigDecimal = BigDecimal.ZERO,
    val rejectedAmount: BigDecimal = BigDecimal.ZERO,
    val rejectionReason: String = "",
    val description: String,
    val voucherNumber: String = "",
    val attachmentUri: String? = null,
    val expenseDateEpochMs: Long,
    @ColumnInfo(defaultValue = "0") val isReversed: Boolean = false,
    val reversedAtEpochMs: Long? = null,
    val reversalTransactionId: String? = null
) {
    val unapprovedAmount: BigDecimal
        get() = if (isReversed) BigDecimal.ZERO else totalAmount.subtract(approvedAmount).subtract(rejectedAmount).max(BigDecimal.ZERO)
}

@Entity(
    tableName = "expense_funding_splits",
    foreignKeys = [
        ForeignKey(entity = CompanyExpenseEntity::class, parentColumns = ["id"], childColumns = ["companyExpenseId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [
        Index("companyExpenseId"),
        Index("advanceId"),
        Index("collectionId"),
        Index(value = ["sourceType", "companyExpenseId"])
    ]
)
data class ExpenseFundingSplitEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val companyExpenseId: String,
    val sourceType: FundingSourceType,
    val walletId: String,
    val ownerId: String,
    val advanceId: String? = null,
    val collectionId: String? = null,
    val otherCompanyId: String? = null,
    val amount: BigDecimal,
    val approvedAmount: BigDecimal = BigDecimal.ZERO,
    val reimbursedAmount: BigDecimal = BigDecimal.ZERO,
    val rejectedAmount: BigDecimal = BigDecimal.ZERO
) {
    /** Pending accountant approval (independent of cash reimbursement for personal-funded splits). */
    val pendingApprovalAmount: BigDecimal
        get() = amount.subtract(approvedAmount).subtract(rejectedAmount).max(BigDecimal.ZERO)

    /** Remaining cash to reimburse for personally funded expenses (independent of accounting approval). */
    val remainingToReimburse: BigDecimal
        get() = if (sourceType == FundingSourceType.PERSONAL_CASH) {
            amount.subtract(reimbursedAmount).subtract(rejectedAmount).max(BigDecimal.ZERO)
        } else BigDecimal.ZERO

    /** Pending settlement approval amount (never double-subtracts approved + reimbursed). */
    val pendingSettlementAmount: BigDecimal
        get() = pendingApprovalAmount
}

/**
 * Full operational tracking for documented intercompany exception financing (OTHER_COMPANY_EXCEPTION).
 */
@Entity(
    tableName = "intercompany_financings",
    indices = [
        Index("transactionId"),
        Index("lenderCompanyId"),
        Index("borrowerCompanyId"),
        Index("expenseId"),
        Index("expenseSplitId")
    ]
)
data class IntercompanyFinancingEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val expenseId: String? = null,
    val expenseSplitId: String? = null,
    val lenderCompanyId: String,
    val borrowerCompanyId: String,
    val lenderOwnerId: String,
    val borrowerOwnerId: String,
    val walletId: String,
    val sourceType: FundingSourceType,
    val advanceId: String? = null,
    val collectionId: String? = null,
    val amount: BigDecimal,
    val currencyCode: String,
    val approvedAmount: BigDecimal = BigDecimal.ZERO,
    val settledAmount: BigDecimal = BigDecimal.ZERO,
    val isReversed: Boolean = false,
    val notes: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis()
) {
    val remainingToSettle: BigDecimal
        get() = if (isReversed) BigDecimal.ZERO else amount.subtract(settledAmount).max(BigDecimal.ZERO)

    val remainingToApprove: BigDecimal
        get() = if (isReversed) BigDecimal.ZERO else amount.subtract(approvedAmount).max(BigDecimal.ZERO)
}

@Entity(
    tableName = "intercompany_settlements",
    foreignKeys = [
        ForeignKey(entity = IntercompanyFinancingEntity::class, parentColumns = ["id"], childColumns = ["financingId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index("financingId"),
        Index("settlementTransactionId", unique = true)
    ]
)
data class IntercompanySettlementEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val financingId: String,
    val settlementTransactionId: String,
    val debtorWalletId: String,
    val creditorWalletId: String,
    val debtorSourceType: FundingSourceType,
    val creditorSourceType: FundingSourceType,
    val amount: BigDecimal,
    val currencyCode: String,
    val isReversed: Boolean = false,
    val notes: String = "",
    val settledAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "handovers",
    indices = [Index("companyId"), Index("transactionId", unique = true), Index("handedOverAtEpochMs")]
)
data class HandoverEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val companyId: String,
    val accountantName: String,
    val sourceType: FundingSourceType,
    val walletId: String,
    val amount: BigDecimal,
    val currencyCode: String,
    val paymentMethod: PaymentMethod = PaymentMethod.CASH,
    val proofReference: String = "",
    val notes: String = "",
    val handedOverAtEpochMs: Long,
    val isReversed: Boolean = false,
    val reversedAtEpochMs: Long? = null,
    val reversalTransactionId: String? = null
)

@Entity(
    tableName = "handover_allocations",
    foreignKeys = [
        ForeignKey(entity = HandoverEntity::class, parentColumns = ["id"], childColumns = ["handoverId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("handoverId"), Index("collectionId"), Index("advanceId")]
)
data class HandoverAllocationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val handoverId: String,
    val collectionId: String? = null,
    val advanceId: String? = null,
    val allocatedAmount: BigDecimal
)

/**
 * Exact wallet-level source custody ledger tracking how much remaining cash of each specific
 * AdvanceEntity or CollectionEntity currently physically resides in each wallet.
 * Maintained atomically across receipts, expenses, handovers, refunds, salaries, transfers,
 * intercompany operations, and reversals — preventing cross-wallet custody leakage.
 */
@Entity(
    tableName = "custody_source_wallet_allocations",
    foreignKeys = [
        ForeignKey(entity = CompanyEntity::class, parentColumns = ["id"], childColumns = ["companyId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = WalletEntity::class, parentColumns = ["id"], childColumns = ["walletId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = OwnerEntity::class, parentColumns = ["id"], childColumns = ["ownerId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index(
            value = ["sourceType", "sourceRecordId", "walletId", "currencyCode"],
            unique = true
        ),
        Index(value = ["companyId", "walletId", "sourceType", "currencyCode"]),
        Index(value = ["sourceType", "sourceRecordId"]),
        Index(value = ["walletId"]),
        Index(value = ["ownerId"])
    ]
)
data class CustodySourceWalletAllocationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val companyId: String,
    val ownerId: String,
    val walletId: String,
    val sourceType: FundingSourceType,
    val sourceRecordId: String,
    val currencyCode: String,
    val remainingAmount: BigDecimal,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)


// ======================== SETTLEMENTS & CONFIRMATIONS ========================

@Entity(
    tableName = "settlements",
    indices = [
        Index("companyId"),
        Index("approvalDateEpochMs"),
        Index("transactionId"),
        Index("intercompanyFinancingId"),
        Index("expenseSplitId")
    ]
)
data class SettlementEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String?,
    val companyId: String,
    val accountantName: String,
    val settlementType: SettlementType,
    val fundingSourceType: FundingSourceType,
    val approvedAmount: BigDecimal,
    val currencyCode: String,
    val externalEntryNumber: String = "",
    val notes: String = "",
    val rejectionReason: String = "",
    val approvalDateEpochMs: Long,
    val isReversed: Boolean = false,
    val intercompanyFinancingId: String? = null,
    val expenseSplitId: String? = null,
    val reversedReason: String? = null,
    val reversedAtEpochMs: Long? = null,
    val recordedAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "settlement_items",
    foreignKeys = [
        ForeignKey(entity = SettlementEntity::class, parentColumns = ["id"], childColumns = ["settlementId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("settlementId"), Index("expenseSplitId")]
)
data class SettlementItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val settlementId: String,
    val expenseSplitId: String? = null,
    val advanceId: String? = null,
    val collectionId: String? = null,
    val settledAmount: BigDecimal
)

@Entity(
    tableName = "accountant_confirmations",
    indices = [Index("companyId"), Index("reportSnapshotId")]
)
data class AccountantConfirmationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val companyId: String,
    val reportSnapshotId: String?,
    val stage: ConfirmationStage,
    val confirmedByAccountantName: String = "",
    val notes: String = "",
    val confirmedAtEpochMs: Long = System.currentTimeMillis()
)

// ======================== PERSONAL FINANCE, BUDGETS, SAVINGS, PROJECTS ========================

@Entity(tableName = "personal_categories")
data class PersonalCategoryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val nameAr: String,
    val parentCategoryId: String? = null,
    val iconKey: String = "category",
    val isIncome: Boolean = false,
    val isDefault: Boolean = true,
    val isActive: Boolean = true
)

@Entity(tableName = "recurring_obligations")
data class RecurringObligationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val categoryId: String?,
    val amount: BigDecimal,
    val currencyCode: String,
    val dayOfMonth: Int = 1,
    val isEssential: Boolean = true,
    val isIncomeTemplate: Boolean = false,
    val lastExecutedMonthKey: String? = null, // "2026-11"
    val isActive: Boolean = true
)

@Entity(
    tableName = "budgets",
    indices = [Index(value = ["categoryId", "monthKey", "currencyCode"], unique = true)]
)
data class BudgetEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val categoryId: String,
    val categoryNameAr: String,
    val monthKey: String, // YYYY-MM
    val currencyCode: String,
    val allocatedAmount: BigDecimal,
    val rolloverUnused: Boolean = false,
    val alertThresholdPercent: Int = 80
)

@Entity(tableName = "saving_goals")
data class SavingGoalEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val iconKey: String = "savings",
    val currencyCode: String,
    val targetAmount: BigDecimal,
    val allocatedAmount: BigDecimal = BigDecimal.ZERO,
    val monthlyContribution: BigDecimal = BigDecimal.ZERO,
    val targetDateEpochMs: Long? = null,
    val priority: Int = 1,
    val linkedWalletId: String? = null,
    val isEmergencyFund: Boolean = false,
    val isCompleted: Boolean = false,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "saving_allocations",
    indices = [Index("savingGoalId")]
)
data class SavingAllocationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val savingGoalId: String,
    val amountDelta: BigDecimal, // positive = allocate, negative = release
    val currencyCode: String,
    val note: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String = "",
    val currencyCode: String,
    val budgetAmount: BigDecimal,
    val targetAmount: BigDecimal,
    val allocatedFunding: BigDecimal = BigDecimal.ZERO,
    val spentAmount: BigDecimal = BigDecimal.ZERO,
    val isCompleted: Boolean = false,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

// ======================== GOLD & DEBTS ========================

@Entity(
    tableName = "gold_lots",
    indices = [Index("acquiredAtEpochMs"), Index("transactionId")]
)
data class GoldLotEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val label: String,
    val assetType: GoldAssetType,
    val karat: BigDecimal,
    val originalGrossWeightGrams: BigDecimal,
    val remainingGrossWeightGrams: BigDecimal,
    val nonGoldWeightGrams: BigDecimal = BigDecimal.ZERO,
    val remainingNonGoldWeightGrams: BigDecimal = nonGoldWeightGrams,
    val purchasePrice: BigDecimal,
    val craftingFee: BigDecimal = BigDecimal.ZERO,
    val commission: BigDecimal = BigDecimal.ZERO,
    val remainingBookCost: BigDecimal = purchasePrice.add(craftingFee).add(commission),
    val currencyCode: String,
    val storageLocation: String = "",
    val isDivisible: Boolean = true,
    val isReversed: Boolean = false,
    val hasAmbiguousLegacyWeight: Boolean = false,
    val notes: String = "",
    val attachmentUri: String? = null,
    val acquiredAtEpochMs: Long
) {
    val totalAcquisitionCost: BigDecimal get() = purchasePrice.add(craftingFee).add(commission)
    val originalNetGoldWeightGrams: BigDecimal get() = originalGrossWeightGrams.subtract(nonGoldWeightGrams).max(BigDecimal.ZERO)
    val remainingNetGoldWeightGrams: BigDecimal get() = remainingGrossWeightGrams.subtract(remainingNonGoldWeightGrams).max(BigDecimal.ZERO)
}

@Entity(
    tableName = "gold_disposals",
    foreignKeys = [
        ForeignKey(entity = GoldLotEntity::class, parentColumns = ["id"], childColumns = ["goldLotId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index("goldLotId"), Index("transactionId")]
)
data class GoldDisposalEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val goldLotId: String,
    val method: GoldDisposalMethod,
    val karat: BigDecimal = BigDecimal(24),
    val soldGrossWeightGrams: BigDecimal,
    val soldNonGoldWeightGrams: BigDecimal = BigDecimal.ZERO,
    val soldNetGoldWeightGrams: BigDecimal = soldGrossWeightGrams,
    val allocatedCostBasis: BigDecimal,
    val saleProceeds: BigDecimal,
    val realizedProfitLoss: BigDecimal,
    val currencyCode: String,
    val acquisitionCurrencyCode: String = currencyCode,
    val fxRateUsed: BigDecimal? = null,
    @ColumnInfo(defaultValue = "0") val isReversed: Boolean = false,
    val hasAmbiguousLegacyWeight: Boolean = false,
    val soldAtEpochMs: Long
)

@Entity(
    tableName = "gold_prices",
    indices = [Index("effectiveDateEpochMs")]
)
data class GoldPriceEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val pricePer24kGram: BigDecimal,
    val currencyCode: String,
    val sourceNote: String = "سعر يدوي",
    val effectiveDateEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "debts",
    indices = [Index("direction"), Index("status"), Index("dueDateEpochMs"), Index("transactionId")]
)
data class DebtEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String?,
    val direction: DebtDirection,
    val counterpartyName: String,
    val counterpartyPhone: String = "",
    val companyId: String? = null,
    val originalAmount: BigDecimal,
    val paidAmount: BigDecimal = BigDecimal.ZERO,
    val currencyCode: String,
    val installmentCount: Int = 1,
    val dueDateEpochMs: Long? = null,
    val status: DebtStatus = DebtStatus.ACTIVE,
    val isReversed: Boolean = false,
    val notes: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val documentNumber: String = "",
    val counterpartyNationalId: String = "",
    val witnessName: String = "",
    val witnessPhone: String = "",
    val handoverMethod: String = "نقداً باليد",
    val proofSentAtEpochMs: Long? = null,
    val proofConfirmedAtEpochMs: Long? = null,
    val proofConfirmationNote: String = ""
) {
    val remainingAmount: BigDecimal get() = if (isReversed) BigDecimal.ZERO else originalAmount.subtract(paidAmount).max(BigDecimal.ZERO)
}

@Entity(
    tableName = "debt_payments",
    foreignKeys = [
        ForeignKey(entity = DebtEntity::class, parentColumns = ["id"], childColumns = ["debtId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index("debtId"), Index("transactionId")]
)
data class DebtPaymentEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val debtId: String,
    val transactionId: String,
    val principalPaid: BigDecimal,
    val interestOrFeePaid: BigDecimal = BigDecimal.ZERO,
    val currencyCode: String,
    @ColumnInfo(defaultValue = "0") val isReversed: Boolean = false,
    val paidAtEpochMs: Long,
    val note: String = ""
)

// ======================== RECONCILIATION, CLOSINGS, REPORTS, AUDIT, BACKUP ========================

@Entity(
    tableName = "reconciliations",
    foreignKeys = [
        ForeignKey(entity = FinancialTransactionEntity::class, parentColumns = ["id"], childColumns = ["adjustmentTransactionId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index("walletId"),
        Index("reconciledAtEpochMs"),
        Index("adjustmentTransactionId"),
        Index(value = ["idempotencyKey"], unique = true)
    ]
)
data class ReconciliationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val walletId: String,
    val currencyCode: String,
    val ownerId: String? = null,
    val fundingSourceType: FundingSourceType? = null,
    val bookBalance: BigDecimal,
    val actualCountedBalance: BigDecimal,
    val variance: BigDecimal,
    val denominationsJson: String = "",
    val reason: String = "",
    val notes: String = "",
    val isSettled: Boolean = false,
    val adjustmentTransactionId: String? = null,
    val idempotencyKey: String? = null,
    val ledgerRevisionSnapshot: String = "",
    @ColumnInfo(defaultValue = "0") val isReversed: Boolean = false,
    val reversedAtEpochMs: Long? = null,
    val reconciledAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "daily_closings",
    indices = [Index(value = ["scopeKey", "closingDateKey"], unique = true)]
)
data class DailyClosingEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val scopeKey: String, // "ALL" or companyId
    val closingDateKey: String, // YYYY-MM-DD
    val openingBalanceSummary: String,
    val closingBalanceSummary: String,
    val pendingItemsCount: Int,
    val isFinalized: Boolean = true,
    val reopenedReason: String? = null,
    val closedAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "year_closings",
    indices = [Index(value = ["fiscalYearId"], unique = true)]
)
data class YearClosingEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val fiscalYearId: String,
    val nextFiscalYearId: String,
    val idempotencyKey: String,
    val preClosingBackupPath: String,
    val summaryJson: String,
    val closedAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "report_snapshots",
    indices = [Index("companyId"), Index("reportType"), Index("createdAtEpochMs")]
)
data class ReportSnapshotEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val reportNumber: String,
    val reportType: ReportType,
    val companyId: String?,
    val currencyCode: String,
    val title: String,
    val formattedTextContent: String,
    val confirmationStage: ConfirmationStage = ConfirmationStage.REPORT_SHARED,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "share_history",
    indices = [Index("reportSnapshotId")]
)
data class ShareHistoryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val reportSnapshotId: String,
    val channel: String, // WHATSAPP, WHATSAPP_BUSINESS, PDF_SHARE, EXCEL_EXPORT, COPY
    val recipientInfo: String,
    val userConfirmedSent: Boolean = false,
    val sharedAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "audit_logs",
    indices = [Index("createdAtEpochMs"), Index("entityType")]
)
data class AuditLogEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val action: String,
    val entityType: String,
    val entityId: String,
    val summary: String,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "backup_history",
    indices = [Index("createdAtEpochMs"), Index("cloudExportStatus")]
)
data class BackupHistoryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val checksumSha256: String,
    val tier: String, // DAILY, WEEKLY, MONTHLY, MANUAL, PRE_CLOSING
    val destination: String, // LOCAL, SAF_EXPORT
    val cloudExportStatus: String = "LOCAL_ONLY", // LOCAL_ONLY, CLOUD_PENDING, CLOUD_EXPORTED, CLOUD_FAILED
    val cloudTargetUri: String? = null,
    val cloudLastError: String? = null,
    val retentionTags: String = "", // Comma-separated e.g. "DAILY,WEEKLY,MONTHLY"
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "favorite_templates")
data class FavoriteTemplateEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val transactionTypeName: String,
    val companyId: String?,
    val walletId: String?,
    val currencyCode: String,
    val defaultAmount: BigDecimal,
    val categoryId: String?,
    val description: String
)
