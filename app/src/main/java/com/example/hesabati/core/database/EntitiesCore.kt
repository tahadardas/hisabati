package com.example.hesabati.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.model.AccountType
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.OwnerType
import com.example.hesabati.core.model.TransactionStatus
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.model.WalletAccessMode
import com.example.hesabati.core.model.WalletType
import com.example.hesabati.core.model.FiscalYearStatus
import java.math.BigDecimal
import java.util.UUID

// ======================== ADMINISTRATION ========================

@Entity(tableName = "owners")
data class OwnerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val ownerType: OwnerType,
    val isActive: Boolean = true,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "companies",
    foreignKeys = [
        ForeignKey(entity = OwnerEntity::class, parentColumns = ["id"], childColumns = ["ownerId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index("ownerId", unique = true), Index("isActive")]
)
data class CompanyEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val ownerId: String,
    val name: String,
    val shortCode: String,
    val colorHex: String = "#16856C",
    val address: String = "",
    val phone: String = "",
    val primaryAccountantName: String = "",
    val primaryAccountantWhatsapp: String = "",
    val baseCurrencyCode: String = "SYP",
    val fiscalYearStartMonth: Int = 1,
    val openingAdvanceBalance: BigDecimal = BigDecimal.ZERO,
    val isActive: Boolean = true,
    val notes: String = "",
    val externalSystemCode: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "accountants",
    foreignKeys = [
        ForeignKey(entity = CompanyEntity::class, parentColumns = ["id"], childColumns = ["companyId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("companyId")]
)
data class AccountantEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val companyId: String,
    val name: String,
    val phone: String = "",
    val whatsappNumber: String = "",
    val roleTitle: String = "محاسب",
    val isPrimary: Boolean = false,
    val notes: String = ""
)

@Entity(
    tableName = "fiscal_years",
    indices = [Index("scopeOwnerId"), Index("status")]
)
data class FiscalYearEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val label: String,
    val scopeOwnerId: String, // "GLOBAL" or companyId
    val startDateEpochMs: Long,
    val endDateEpochMs: Long,
    val status: FiscalYearStatus = FiscalYearStatus.OPEN,
    val closedAtEpochMs: Long? = null,
    val preClosingBackupRef: String? = null
)

@Entity(tableName = "document_sequences")
data class DocumentSequenceEntity(
    @PrimaryKey val sequenceKey: String, // e.g., "DR-2026", "ADV-COMP1"
    val lastNumber: Long = 0
)

// ======================== CUSTOMERS & CONTACTS ========================

@Entity(
    tableName = "customers",
    indices = [
        Index("normalizedSearchName"),
        Index("normalizedSearchKey"),
        Index("normalizedPrimaryPhone"),
        Index("isActive")
    ]
)
data class CustomerEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val fullName: String,
    val normalizedSearchName: String,
    val shortSearchName: String = "",
    @ColumnInfo(defaultValue = "") val normalizedSearchKey: String = "",
    val primaryPhone: String = "",
    val normalizedPrimaryPhone: String = "",
    val extraPhonesCsv: String = "",
    val whatsappPhone: String = "",
    val countryCode: String = "+963",
    val address: String = "",
    val notes: String = "",
    val nextCollectionDateEpochMs: Long? = null,
    val expectedCollectionAmount: BigDecimal = BigDecimal.ZERO,
    val expectedCurrencyCode: String = "SYP",
    val isActive: Boolean = true,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "company_customers",
    primaryKeys = ["companyId", "customerId"],
    foreignKeys = [
        ForeignKey(entity = CompanyEntity::class, parentColumns = ["id"], childColumns = ["companyId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = CustomerEntity::class, parentColumns = ["id"], childColumns = ["customerId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("customerId"), Index("companyAccountNumber")]
)
data class CompanyCustomerLinkEntity(
    val companyId: String,
    val customerId: String,
    val companyAccountNumber: String = "",
    val externalId: String = ""
)

@Entity(tableName = "customer_import_batches")
data class CustomerImportBatchEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val sourceType: String, // CONTACTS, XLSX, CSV
    val fileName: String,
    val companyId: String?,
    val importedCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
    val errorSummary: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

// ======================== WALLETS & CURRENCIES ========================

@Entity(
    tableName = "wallets",
    indices = [Index("isActive")]
)
data class WalletEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val walletType: WalletType,
    val accessMode: WalletAccessMode,
    val defaultCurrencyCode: String = "USD",
    val isActive: Boolean = true,
    val notes: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "wallet_allowed_owners",
    primaryKeys = ["walletId", "ownerId"],
    foreignKeys = [
        ForeignKey(entity = WalletEntity::class, parentColumns = ["id"], childColumns = ["walletId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = OwnerEntity::class, parentColumns = ["id"], childColumns = ["ownerId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("ownerId")]
)
data class WalletAllowedOwnerEntity(
    val walletId: String,
    val ownerId: String
)

@Entity(tableName = "currencies")
data class CurrencyEntity(
    @PrimaryKey val code: String,
    val nameAr: String,
    val nameEn: String,
    val symbol: String,
    val decimalPlaces: Int = 2,
    val denominationsCsv: String = "",
    val isActive: Boolean = true,
    val isCustom: Boolean = false
)

@Entity(
    tableName = "exchange_rates",
    indices = [Index(value = ["fromCurrency", "toCurrency", "effectiveDateEpochMs"])]
)
data class ExchangeRateEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val fromCurrency: String,
    val toCurrency: String,
    val rate: BigDecimal,
    val buyRate: BigDecimal? = null,
    val sellRate: BigDecimal? = null,
    val effectiveDateEpochMs: Long,
    val sourceNote: String = "",
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

// ======================== ACCOUNTING ENGINE CORE ========================

@Entity(
    tableName = "accounts",
    indices = [Index("ownerId"), Index("role")]
)
data class AccountEntity(
    @PrimaryKey val id: String,
    val code: String,
    val nameAr: String,
    val ownerId: String,
    val role: AccountRole,
    val accountType: AccountType
)

@Entity(
    tableName = "financial_transactions",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index("transactionDateEpochMs"),
        Index("transactionType"),
        Index("companyId"),
        Index("status"),
        Index("fiscalYearId"),
        Index(value = ["companyId", "transactionDateEpochMs"]),
        Index(value = ["fiscalYearId", "status", "transactionDateEpochMs"]),
        Index(value = ["projectId", "status"]),
        Index(value = ["transactionDateEpochMs", "createdAtEpochMs", "id"]),
        Index("normalizedDescription")
    ]
)
data class FinancialTransactionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val idempotencyKey: String,
    val documentNumber: String = "",
    val transactionType: TransactionType,
    val status: TransactionStatus = TransactionStatus.POSTED,
    val fiscalYearId: String,
    val companyId: String? = null,
    val ownerId: String,
    val walletId: String? = null,
    val destinationWalletId: String? = null,
    val customerId: String? = null,
    val categoryId: String? = null,
    val projectId: String? = null,
    val amount: BigDecimal,
    val currencyCode: String,
    val secondaryAmount: BigDecimal? = null,
    val secondaryCurrencyCode: String? = null,
    val exchangeRateUsed: BigDecimal? = null,
    val description: String,
    @ColumnInfo(defaultValue = "") val normalizedDescription: String = "",
    @ColumnInfo(defaultValue = "0") val ledgerRevision: Long = 0L,
    val tagsCsv: String = "",
    val attachmentUri: String? = null,
    val transactionDateEpochMs: Long,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "journal_entries",
    foreignKeys = [
        ForeignKey(entity = FinancialTransactionEntity::class, parentColumns = ["id"], childColumns = ["transactionId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index("transactionId", unique = true), Index("fiscalYearId"), Index("entryDateEpochMs")]
)
data class JournalEntryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val fiscalYearId: String,
    val entryDateEpochMs: Long,
    val description: String,
    val isClosingEntry: Boolean = false,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "journal_lines",
    foreignKeys = [
        ForeignKey(entity = JournalEntryEntity::class, parentColumns = ["id"], childColumns = ["journalEntryId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index("journalEntryId"),
        Index("accountRole"),
        Index("ownerId"),
        Index("walletId"),
        Index("currencyCode"),
        Index("fundingSourceType"),
        Index(value = ["ownerId", "currencyCode", "accountRole"]),
        Index(value = ["walletId", "ownerId", "fundingSourceType", "currencyCode"]),
        Index(value = ["accountRole", "ownerId", "walletId", "currencyCode"])
    ]
)
data class JournalLineEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val journalEntryId: String,
    val accountId: String,
    val accountRole: AccountRole,
    val ownerId: String,
    val walletId: String?,
    val fundingSourceType: FundingSourceType?,
    val currencyCode: String,
    val debit: BigDecimal,
    val credit: BigDecimal,
    val functionalCurrencyCode: String,
    val functionalDebit: BigDecimal,
    val functionalCredit: BigDecimal,
    val memo: String = ""
)

@Entity(
    tableName = "reversal_links",
    indices = [Index("originalTransactionId", unique = true), Index("reversalTransactionId", unique = true)]
)
data class ReversalLinkEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val originalTransactionId: String,
    val reversalTransactionId: String,
    val replacementTransactionId: String? = null,
    val reason: String,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

/**
 * Operation-level idempotency ledger storing request fingerprints so duplicate retries return
 * the original result deterministically while mismatched payloads on the same key fail loudly.
 */
@Entity(
    tableName = "operation_executions",
    indices = [Index("operationType"), Index("transactionId")]
)
data class OperationExecutionEntity(
    @PrimaryKey val operationKey: String,
    val operationType: String,
    val requestFingerprint: String,
    val fingerprintVersion: Int = 2,
    val transactionId: String? = null,
    val resultEntityId: String? = null,
    val resultPayload: String = "",
    val completedAtEpochMs: Long = System.currentTimeMillis()
)

/**
 * Exact allocation audit trail for transactions that draw from advances/collections
 * (custody-funded salary/bonus, customer refunds, intercompany financing, custody reimbursements)
 * so reversals roll back the exact source rows instead of guessing FIFO.
 */
@Entity(
    tableName = "transaction_allocations",
    foreignKeys = [
        ForeignKey(
            entity = FinancialTransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index("transactionId"),
        Index("allocationKind"),
        Index("advanceId"),
        Index("collectionId"),
        Index(value = ["allocationKind", "referenceId"])
    ]
)
data class TransactionAllocationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val allocationKind: String,
    val companyId: String? = null,
    val walletId: String? = null,
    val sourceType: FundingSourceType? = null,
    val advanceId: String? = null,
    val collectionId: String? = null,
    val referenceId: String? = null,
    val amount: BigDecimal,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

/**
 * Durable integrity conflict registry recording migration anomalies, legacy duplicate IDs,
 * ambiguous gold weights, custody allocation gaps, or unresolvable legacy states so they are
 * surfaced explicitly to the user and FinancialIntegrityChecker instead of silently mutated.
 */
@Entity(
    tableName = "integrity_conflicts",
    indices = [
        Index("conflictType"),
        Index("isResolved"),
        Index("tableName"),
        Index(value = ["tableName", "recordId"])
    ]
)
data class IntegrityConflictEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val conflictType: String,
    val tableName: String,
    val recordId: String,
    val relatedId: String? = null,
    val descriptionAr: String,
    val isResolved: Boolean = false,
    val resolutionNote: String = "",
    val detectedAtEpochMs: Long = System.currentTimeMillis(),
    val resolvedAtEpochMs: Long? = null
)
