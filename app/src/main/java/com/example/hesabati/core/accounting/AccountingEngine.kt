package com.example.hesabati.core.accounting

import com.example.hesabati.core.model.AccountType
import com.example.hesabati.core.model.AdvanceStatus
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.NormalBalance
import com.example.hesabati.core.model.OwnerType
import com.example.hesabati.core.model.TransactionStatus
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.model.WalletAccessMode
import com.example.hesabati.core.money.Money
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/**
 * Pure Kotlin Double-Entry Accounting Engine (zero Android SDK dependencies).
 * Enforces accounting invariants, balanced journal entries, hybrid wallet owner separation,
 * multi-source expense funding, FIFO/manual collection allocation, and idempotent posting.
 */

enum class AccountRole(
    val codePrefix: String,
    val titleAr: String,
    val accountType: AccountType
) {
    CASH("1100", "النقدية والمحافظ", AccountType.ASSET),
    PENDING_ADVANCE_EXPENSE("1210", "مصاريف سلفة بانتظار الاعتماد", AccountType.ASSET),
    PENDING_COLLECTION_EXPENSE("1220", "مصاريف مقبوضات بانتظار الاعتماد", AccountType.ASSET),
    PERSONAL_RECEIVABLE_FROM_COMPANY("1310", "مستحقات شخصية لدى الشركة", AccountType.ASSET),
    LOAN_RECEIVABLE("1320", "قروض وذمم مدينة للغير", AccountType.ASSET),
    INTERCOMPANY_RECEIVABLE("1330", "ذمم متبادلة مدينة بين الشركات", AccountType.ASSET),
    GOLD_ASSET("1400", "أصول الذهب", AccountType.ASSET),

    ADVANCE_CUSTODY("2110", "عهدة السلف", AccountType.LIABILITY),
    CUSTOMER_COLLECTIONS_LIABILITY("2120", "مقبوضات الزبائن الواجب تسليمها أو تسويتها", AccountType.LIABILITY),
    DEBT_PAYABLE("2210", "ديون والتزامات مستحقة علي", AccountType.LIABILITY),
    INTERCOMPANY_PAYABLE("2220", "ذمم متبادلة دائنة بين الشركات", AccountType.LIABILITY),

    OPENING_EQUITY("3100", "الأرصدة الافتتاحية وحقوق الملكية", AccountType.EQUITY),
    RETAINED_EARNINGS("3200", "أرباح وخسائر مرحلة", AccountType.EQUITY),

    SALARY_INCOME("4100", "إيراد الرواتب", AccountType.REVENUE),
    BONUS_INCOME("4200", "إيراد المكافآت", AccountType.REVENUE),
    PERSONAL_INCOME("4300", "دخل شخصي إضافي", AccountType.REVENUE),
    GOLD_REALIZED_GAIN("4400", "أرباح بيع الذهب المحققة", AccountType.REVENUE),
    FX_GAIN("4500", "أرباح فروق الصرافة", AccountType.REVENUE),

    PERSONAL_EXPENSE("5100", "مصاريف شخصية", AccountType.EXPENSE),
    INTEREST_AND_FEES("5200", "فوائد وعمولات ورسوم", AccountType.EXPENSE),
    GOLD_REALIZED_LOSS("5300", "خسائر بيع الذهب المحققة", AccountType.EXPENSE),
    FX_LOSS("5400", "خسائر فروق الصرافة", AccountType.EXPENSE),
    RECONCILIATION_VARIANCE("5500", "فروقات الجرد النقدي", AccountType.EXPENSE);

    fun accountId(ownerId: String): String = "${codePrefix}_$ownerId"
}

const val PERSONAL_OWNER_ID = "OWNER_PERSONAL"

data class WalletDescriptor(
    val walletId: String,
    val accessMode: WalletAccessMode,
    val allowedOwnerIds: Set<String>,
    val currencyCode: String = "",
    val walletName: String = ""
) {
    fun permitsOwner(ownerId: String): Boolean =
        accessMode == WalletAccessMode.SHARED || allowedOwnerIds.contains(ownerId)

    fun permitsCurrency(currency: String): Boolean =
        currencyCode.isBlank() || currencyCode.equals(currency, ignoreCase = true)
}

data class FundingSplit(
    val sourceType: FundingSourceType,
    val walletId: String,
    val ownerId: String,
    val amount: BigDecimal,
    val advanceId: String? = null,
    val collectionId: String? = null,
    val otherCompanyId: String? = null,
    val allowIntercompanyException: Boolean = false,
    val lenderSourceType: FundingSourceType = FundingSourceType.COMPANY_ADVANCE
)

data class JournalLineDraft(
    val id: String = UUID.randomUUID().toString(),
    val accountId: String,
    val accountRole: AccountRole,
    val ownerId: String,
    val walletId: String? = null,
    val fundingSourceType: FundingSourceType? = null,
    val currencyCode: String,
    val debit: BigDecimal = BigDecimal.ZERO,
    val credit: BigDecimal = BigDecimal.ZERO,
    val functionalCurrencyCode: String = currencyCode,
    val functionalDebit: BigDecimal = debit,
    val functionalCredit: BigDecimal = credit,
    val memo: String = ""
) {
    init {
        require(debit >= BigDecimal.ZERO && credit >= BigDecimal.ZERO) { "لا يسمح بقيم سالبة في سطور القيد" }
        require(functionalDebit >= BigDecimal.ZERO && functionalCredit >= BigDecimal.ZERO) { "لا يسمح بقيم وظيفية سالبة في سطور القيد" }
        require(!(debit > BigDecimal.ZERO && credit > BigDecimal.ZERO)) { "لا يمكن أن يكون السطر مديناً ودائناً في آن واحد" }
        require(!(functionalDebit > BigDecimal.ZERO && functionalCredit > BigDecimal.ZERO)) { "لا يمكن أن يكون السطر مديناً ودائناً وظيفياً في آن واحد" }
        val hasOriginal = debit > BigDecimal.ZERO || credit > BigDecimal.ZERO
        val hasFunctional = functionalDebit > BigDecimal.ZERO || functionalCredit > BigDecimal.ZERO
        require(hasOriginal || hasFunctional) { "قيمة السطر المحاسبي يجب أن تكون أكبر من صفر" }
    }
}

data class JournalEntryDraft(
    val id: String = UUID.randomUUID().toString(),
    val transactionId: String,
    val idempotencyKey: String,
    val transactionType: TransactionType,
    val fiscalYearId: String,
    val entryDateEpochMs: Long,
    val description: String,
    val lines: List<JournalLineDraft>
)

data class AccountingException(override val message: String) : IllegalStateException(message)

/**
 * Posting Requests for every supported operation in HESABATI.
 */
sealed class PostingCommand {
    abstract val transactionId: String
    abstract val idempotencyKey: String
    abstract val fiscalYearId: String
    abstract val dateEpochMs: Long
    abstract val description: String

    data class CompanyAdvance(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val companyOwnerId: String,
        val wallet: WalletDescriptor,
        val money: Money
    ) : PostingCommand()

    data class CustomerCollection(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val companyOwnerId: String,
        val wallet: WalletDescriptor,
        val money: Money
    ) : PostingCommand()

    data class CompanyExpense(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val companyOwnerId: String,
        val currencyCode: String,
        val totalAmount: BigDecimal,
        val splits: List<FundingSplit>,
        val walletsById: Map<String, WalletDescriptor>,
        val currencyScale: Int = com.example.hesabati.core.money.IsoCurrencies.defaultScale(currencyCode)
    ) : PostingCommand()

    data class SettlementApproval(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val companyOwnerId: String,
        val sourceType: FundingSourceType, // COMPANY_ADVANCE, CUSTOMER_COLLECTION, or OTHER_COMPANY_EXCEPTION
        val money: Money,
        val liabilitySourceType: FundingSourceType = sourceType
    ) : PostingCommand()

    data class CashHandover(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val companyOwnerId: String,
        val wallet: WalletDescriptor,
        val sourceType: FundingSourceType, // COMPANY_ADVANCE (Advance Return) or CUSTOMER_COLLECTION
        val money: Money
    ) : PostingCommand()

    data class Reimbursement(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val companyOwnerId: String,
        val personalWallet: WalletDescriptor,
        val money: Money,
        val fromCompanyCustodyWallet: WalletDescriptor? = null,
        val custodySourceType: FundingSourceType? = null
    ) : PostingCommand()

    data class Salary(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val personalWallet: WalletDescriptor,
        val money: Money,
        val isBonus: Boolean = false,
        /** If salary is taken directly from company cash already in custody (ownership transfer). */
        val fromCompanyOwnerId: String? = null,
        val fromCompanyWallet: WalletDescriptor? = null,
        val fromCompanySourceType: FundingSourceType? = null
    ) : PostingCommand()

    data class PersonalIncome(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val personalWallet: WalletDescriptor,
        val money: Money
    ) : PostingCommand()

    data class PersonalExpense(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val personalWallet: WalletDescriptor,
        val money: Money
    ) : PostingCommand()

    data class WalletTransfer(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val ownerId: String,
        val fundingSourceType: FundingSourceType,
        val fromWallet: WalletDescriptor,
        val toWallet: WalletDescriptor,
        val money: Money
    ) : PostingCommand()

    data class FxExchange(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val ownerId: String,
        val fromWallet: WalletDescriptor,
        val toWallet: WalletDescriptor,
        val soldMoney: Money,
        val boughtMoney: Money,
        val commissionInSoldCurrency: BigDecimal = BigDecimal.ZERO,
        val functionalCurrency: String,
        val soldFunctionalValue: BigDecimal,
        val commissionFunctionalValue: BigDecimal = BigDecimal.ZERO,
        val isBuy: Boolean = true,
        val functionalCurrencyScale: Int = com.example.hesabati.core.money.IsoCurrencies.defaultScale(functionalCurrency)
    ) : PostingCommand()

    data class GoldPurchase(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val personalWallet: WalletDescriptor,
        val totalCost: Money
    ) : PostingCommand()

    data class GoldSale(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val personalWallet: WalletDescriptor,
        val proceeds: Money,
        val costBasis: Money,
        val fxRateFromCostToProceeds: BigDecimal? = null,
        val proceedsCurrencyScale: Int = com.example.hesabati.core.money.IsoCurrencies.defaultScale(proceeds.currencyCode),
        val overrideConvertedCostInProceeds: BigDecimal? = null
    ) : PostingCommand()

    data class DebtOperation(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val type: TransactionType, // LOAN_GIVEN, LOAN_RECEIVED_BACK, BORROWING, DEBT_REPAYMENT
        val personalWallet: WalletDescriptor,
        val principal: Money,
        val interestOrFee: BigDecimal = BigDecimal.ZERO
    ) : PostingCommand()

    data class CustomerRefund(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val companyOwnerId: String,
        val wallet: WalletDescriptor,
        val money: Money
    ) : PostingCommand()

    data class IntercompanySettlement(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val debtorCompanyId: String,
        val creditorCompanyId: String,
        val wallet: WalletDescriptor,
        val money: Money,
        val creditorWallet: WalletDescriptor = wallet,
        val debtorSourceType: FundingSourceType = FundingSourceType.COMPANY_ADVANCE,
        val creditorSourceType: FundingSourceType = FundingSourceType.COMPANY_ADVANCE
    ) : PostingCommand()

    data class ReconciliationAdjustment(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val ownerId: String,
        val wallet: WalletDescriptor,
        val varianceAmount: BigDecimal, // positive = surplus, negative = shortage
        val currencyCode: String,
        val fundingSourceType: FundingSourceType = FundingSourceType.PERSONAL_CASH,
        val currencyScale: Int = com.example.hesabati.core.money.IsoCurrencies.defaultScale(currencyCode)
    ) : PostingCommand()

    data class OpeningBalance(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val ownerId: String,
        val wallet: WalletDescriptor,
        val fundingSourceType: FundingSourceType,
        val money: Money
    ) : PostingCommand()

    data class Reversal(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val originalLines: List<JournalLineDraft>
    ) : PostingCommand()

    data class YearClosing(
        override val transactionId: String = UUID.randomUUID().toString(),
        override val idempotencyKey: String = UUID.randomUUID().toString(),
        override val fiscalYearId: String,
        override val dateEpochMs: Long,
        override val description: String,
        val closingLines: List<JournalLineDraft>
    ) : PostingCommand()
}

/**
 * Central Accounting Posting Rules Engine.
 * Produces guaranteed balanced double-entry journals for every financial operation.
 */
object AccountingPostingRules {

    fun generateJournal(command: PostingCommand): JournalEntryDraft {
        val (txType, lines) = when (command) {
            is PostingCommand.CompanyAdvance -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.wallet, command.companyOwnerId)
                TransactionType.COMPANY_ADVANCE to listOf(
                    debitLine(AccountRole.CASH, command.companyOwnerId, command.wallet.walletId, FundingSourceType.COMPANY_ADVANCE, command.money, command.description),
                    creditLine(AccountRole.ADVANCE_CUSTODY, command.companyOwnerId, null, FundingSourceType.COMPANY_ADVANCE, command.money, command.description)
                )
            }

            is PostingCommand.CustomerCollection -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.wallet, command.companyOwnerId)
                TransactionType.CUSTOMER_COLLECTION to listOf(
                    debitLine(AccountRole.CASH, command.companyOwnerId, command.wallet.walletId, FundingSourceType.CUSTOMER_COLLECTION, command.money, command.description),
                    creditLine(AccountRole.CUSTOMER_COLLECTIONS_LIABILITY, command.companyOwnerId, null, FundingSourceType.CUSTOMER_COLLECTION, command.money, command.description)
                )
            }

            is PostingCommand.CompanyExpense -> {
                requirePositive(command.totalAmount)
                if (command.splits.isEmpty()) throw AccountingException("يجب تحديد مصدر تمويل واحد على الأقل للمصروف")
                val sumSplits = command.splits.fold(BigDecimal.ZERO) { acc, s ->
                    requirePositive(s.amount)
                    acc.add(s.amount)
                }
                if (sumSplits.compareTo(command.totalAmount) != 0) {
                    throw AccountingException("مجموع مصادر التمويل ($sumSplits) لا يساوي إجمالي المصروف (${command.totalAmount})")
                }
                val generated = mutableListOf<JournalLineDraft>()
                val isOnlyPersonal = command.splits.all { it.sourceType == FundingSourceType.PERSONAL_CASH }

                for (split in command.splits) {
                    val wallet = command.walletsById[split.walletId]
                        ?: throw AccountingException("المحفظة المحددة غير موجودة: ${split.walletId}")
                    val splitMoney = Money(split.amount, command.currencyCode, command.currencyScale)

                    when (split.sourceType) {
                        FundingSourceType.COMPANY_ADVANCE -> {
                            requireWalletOwner(wallet, command.companyOwnerId)
                            generated += debitLine(AccountRole.PENDING_ADVANCE_EXPENSE, command.companyOwnerId, null, FundingSourceType.COMPANY_ADVANCE, splitMoney, command.description)
                            generated += creditLine(AccountRole.CASH, command.companyOwnerId, wallet.walletId, FundingSourceType.COMPANY_ADVANCE, splitMoney, command.description)
                        }
                        FundingSourceType.CUSTOMER_COLLECTION -> {
                            requireWalletOwner(wallet, command.companyOwnerId)
                            generated += debitLine(AccountRole.PENDING_COLLECTION_EXPENSE, command.companyOwnerId, null, FundingSourceType.CUSTOMER_COLLECTION, splitMoney, command.description)
                            generated += creditLine(AccountRole.CASH, command.companyOwnerId, wallet.walletId, FundingSourceType.CUSTOMER_COLLECTION, splitMoney, command.description)
                        }
                        FundingSourceType.PERSONAL_CASH -> {
                            requireWalletOwner(wallet, PERSONAL_OWNER_ID)
                            generated += debitLine(AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, command.companyOwnerId, null, FundingSourceType.PERSONAL_CASH, splitMoney, command.description)
                            generated += creditLine(AccountRole.CASH, PERSONAL_OWNER_ID, wallet.walletId, FundingSourceType.PERSONAL_CASH, splitMoney, command.description)
                        }
                        FundingSourceType.OTHER_COMPANY_EXCEPTION -> {
                            if (!split.allowIntercompanyException || split.otherCompanyId.isNullOrBlank()) {
                                throw AccountingException("يمنع الصرف من أموال شركة أخرى بدون إجراء استثنائي موثق")
                            }
                            if (split.otherCompanyId == command.companyOwnerId) {
                                throw AccountingException("الشركة الممولة مطابقة لنفس الشركة")
                            }
                            val lenderSource = split.lenderSourceType
                            if (lenderSource != FundingSourceType.COMPANY_ADVANCE && lenderSource != FundingSourceType.CUSTOMER_COLLECTION) {
                                throw AccountingException("مصدر التمويل الاستثنائي من الشركة الممولة يجب أن يكون سلفة أو مقبوضات زبائن")
                            }
                            requireWalletOwner(wallet, split.otherCompanyId)
                            // Record intercompany reciprocal receivable/payable cleanly without hiding ownership
                            generated += debitLine(AccountRole.INTERCOMPANY_RECEIVABLE, split.otherCompanyId, null, FundingSourceType.OTHER_COMPANY_EXCEPTION, splitMoney, "تمويل استثنائي لصالح ${command.companyOwnerId}")
                            generated += creditLine(AccountRole.CASH, split.otherCompanyId, wallet.walletId, lenderSource, splitMoney, command.description)
                            generated += debitLine(AccountRole.PENDING_ADVANCE_EXPENSE, command.companyOwnerId, null, FundingSourceType.OTHER_COMPANY_EXCEPTION, splitMoney, command.description)
                            generated += creditLine(AccountRole.INTERCOMPANY_PAYABLE, command.companyOwnerId, null, FundingSourceType.OTHER_COMPANY_EXCEPTION, splitMoney, "التزام متبادل تجاه ${split.otherCompanyId}")
                        }
                    }
                }
                val txType = if (isOnlyPersonal) TransactionType.PERSONAL_FUNDED_EXPENSE else TransactionType.COMPANY_EXPENSE
                txType to generated
            }

            is PostingCommand.SettlementApproval -> {
                requirePositive(command.money.normalizedAmount)
                // NEVER touches Cash! Only clears pending expense against the corresponding custody liability.
                when (command.sourceType) {
                    FundingSourceType.COMPANY_ADVANCE -> TransactionType.ADVANCE_SETTLEMENT to listOf(
                        debitLine(AccountRole.ADVANCE_CUSTODY, command.companyOwnerId, null, FundingSourceType.COMPANY_ADVANCE, command.money, command.description),
                        creditLine(AccountRole.PENDING_ADVANCE_EXPENSE, command.companyOwnerId, null, FundingSourceType.COMPANY_ADVANCE, command.money, command.description)
                    )
                    FundingSourceType.CUSTOMER_COLLECTION -> TransactionType.COLLECTION_SETTLEMENT to listOf(
                        debitLine(AccountRole.CUSTOMER_COLLECTIONS_LIABILITY, command.companyOwnerId, null, FundingSourceType.CUSTOMER_COLLECTION, command.money, command.description),
                        creditLine(AccountRole.PENDING_COLLECTION_EXPENSE, command.companyOwnerId, null, FundingSourceType.CUSTOMER_COLLECTION, command.money, command.description)
                    )
                    else -> throw AccountingException("نوع مصدر غير صالح لاعتماد التسوية المحاسبية: ${command.sourceType}")
                }
            }

            is PostingCommand.CashHandover -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.wallet, command.companyOwnerId)
                when (command.sourceType) {
                    FundingSourceType.COMPANY_ADVANCE -> TransactionType.ADVANCE_RETURN to listOf(
                        debitLine(AccountRole.ADVANCE_CUSTODY, command.companyOwnerId, null, FundingSourceType.COMPANY_ADVANCE, command.money, command.description),
                        creditLine(AccountRole.CASH, command.companyOwnerId, command.wallet.walletId, FundingSourceType.COMPANY_ADVANCE, command.money, command.description)
                    )
                    FundingSourceType.CUSTOMER_COLLECTION -> TransactionType.CASH_HANDOVER to listOf(
                        debitLine(AccountRole.CUSTOMER_COLLECTIONS_LIABILITY, command.companyOwnerId, null, FundingSourceType.CUSTOMER_COLLECTION, command.money, command.description),
                        creditLine(AccountRole.CASH, command.companyOwnerId, command.wallet.walletId, FundingSourceType.CUSTOMER_COLLECTION, command.money, command.description)
                    )
                    else -> throw AccountingException("مصدر تسليم المحاسب يجب أن يكون سلفة أو مقبوضات زبائن")
                }
            }

            is PostingCommand.Reimbursement -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.personalWallet, PERSONAL_OWNER_ID)
                val lines = mutableListOf(
                    debitLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.money, command.description),
                    creditLine(AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, command.companyOwnerId, null, FundingSourceType.PERSONAL_CASH, command.money, command.description)
                )
                // If reimbursed from company cash already in custody, reduce company cash and company liability accordingly
                if (command.fromCompanyCustodyWallet != null && command.custodySourceType != null) {
                    requireWalletOwner(command.fromCompanyCustodyWallet, command.companyOwnerId)
                    val liabilityRole = when (command.custodySourceType) {
                        FundingSourceType.COMPANY_ADVANCE -> AccountRole.ADVANCE_CUSTODY
                        FundingSourceType.CUSTOMER_COLLECTION -> AccountRole.CUSTOMER_COLLECTIONS_LIABILITY
                        else -> throw AccountingException("مصدر الاسترداد من عهدة الشركة غير صالح")
                    }
                    lines += debitLine(liabilityRole, command.companyOwnerId, null, command.custodySourceType, command.money, "خصم استرداد من عهدة الشركة")
                    lines += creditLine(AccountRole.CASH, command.companyOwnerId, command.fromCompanyCustodyWallet.walletId, command.custodySourceType, command.money, "تحويل ملكية للاسترداد")
                }
                TransactionType.REIMBURSEMENT to lines
            }

            is PostingCommand.Salary -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.personalWallet, PERSONAL_OWNER_ID)
                val incomeRole = if (command.isBonus) AccountRole.BONUS_INCOME else AccountRole.SALARY_INCOME
                val txType = if (command.isBonus) TransactionType.BONUS else TransactionType.SALARY
                val lines = mutableListOf(
                    debitLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.money, command.description),
                    creditLine(incomeRole, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.money, command.description)
                )
                // Salary taken from company funds already in user's custody: documented ownership transfer
                if (command.fromCompanyOwnerId != null) {
                    val compWallet = command.fromCompanyWallet
                        ?: throw AccountingException("يجب تحديد محفظة أموال الشركة عند استلام الراتب من العهدة")
                    val compSource = command.fromCompanySourceType
                        ?: throw AccountingException("يجب تحديد مصدر العهدة (سلفة أو مقبوضات) عند استلام الراتب منها")
                    requireWalletOwner(compWallet, command.fromCompanyOwnerId)
                    val liabilityRole = when (compSource) {
                        FundingSourceType.COMPANY_ADVANCE -> AccountRole.ADVANCE_CUSTODY
                        FundingSourceType.CUSTOMER_COLLECTION -> AccountRole.CUSTOMER_COLLECTIONS_LIABILITY
                        else -> throw AccountingException("مصدر عهدة الشركة غير صالح لصرف الراتب")
                    }
                    lines += debitLine(liabilityRole, command.fromCompanyOwnerId, null, compSource, command.money, "تخفيض عهدة الشركة مقابل راتب موثق")
                    lines += creditLine(AccountRole.CASH, command.fromCompanyOwnerId, compWallet.walletId, compSource, command.money, "انتقال ملكية نقد الشركة إلى الراتب")
                }
                txType to lines
            }

            is PostingCommand.PersonalIncome -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.personalWallet, PERSONAL_OWNER_ID)
                TransactionType.PERSONAL_INCOME to listOf(
                    debitLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.money, command.description),
                    creditLine(AccountRole.PERSONAL_INCOME, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.money, command.description)
                )
            }

            is PostingCommand.PersonalExpense -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.personalWallet, PERSONAL_OWNER_ID)
                TransactionType.PERSONAL_EXPENSE to listOf(
                    debitLine(AccountRole.PERSONAL_EXPENSE, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.money, command.description),
                    creditLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.money, command.description)
                )
            }

            is PostingCommand.WalletTransfer -> {
                requirePositive(command.money.normalizedAmount)
                if (command.fromWallet.walletId == command.toWallet.walletId) {
                    throw AccountingException("المحفظة المرسلة والمستلمة متطابقتان")
                }
                requireWalletOwner(command.fromWallet, command.ownerId)
                requireWalletOwner(command.toWallet, command.ownerId)
                TransactionType.WALLET_TRANSFER to listOf(
                    debitLine(AccountRole.CASH, command.ownerId, command.toWallet.walletId, command.fundingSourceType, command.money, command.description),
                    creditLine(AccountRole.CASH, command.ownerId, command.fromWallet.walletId, command.fundingSourceType, command.money, command.description)
                )
            }

            is PostingCommand.FxExchange -> {
                requirePositive(command.soldMoney.normalizedAmount)
                requirePositive(command.boughtMoney.normalizedAmount)
                if (command.commissionInSoldCurrency < BigDecimal.ZERO) {
                    throw AccountingException("عمولة الصرافة لا يمكن أن تكون سالبة")
                }
                if (command.soldMoney.currencyCode.equals(command.boughtMoney.currencyCode, ignoreCase = true)) {
                    throw AccountingException("عملة البيع والشراء متطابقتان في عملية الصرافة")
                }
                if (command.functionalCurrency.isBlank()) {
                    throw AccountingException("عملة التقييم الوظيفية مطلوبة لقيد الصرافة")
                }
                requireWalletOwner(command.fromWallet, command.ownerId)
                requireWalletOwner(command.toWallet, command.ownerId)
                val funcScale = command.functionalCurrencyScale.coerceIn(0, 6)
                val funcVal = command.soldFunctionalValue.setScale(funcScale, RoundingMode.HALF_UP)
                if (funcVal <= BigDecimal.ZERO) {
                    throw AccountingException("القيمة الوظيفية لعملية الصرافة غير صالحة أو مفقودة — يرجى إدخال سعر صرف صحيح")
                }
                val fxSource = if (command.ownerId == PERSONAL_OWNER_ID) {
                    FundingSourceType.PERSONAL_CASH
                } else {
                    FundingSourceType.COMPANY_ADVANCE
                }

                val lines = mutableListOf(
                    JournalLineDraft(
                        accountId = AccountRole.CASH.accountId(command.ownerId),
                        accountRole = AccountRole.CASH,
                        ownerId = command.ownerId,
                        walletId = command.toWallet.walletId,
                        fundingSourceType = fxSource,
                        currencyCode = command.boughtMoney.currencyCode,
                        debit = command.boughtMoney.normalizedAmount,
                        functionalCurrencyCode = command.functionalCurrency,
                        functionalDebit = funcVal,
                        memo = "شراء ${command.boughtMoney.currencyCode}: ${command.description}"
                    ),
                    JournalLineDraft(
                        accountId = AccountRole.CASH.accountId(command.ownerId),
                        accountRole = AccountRole.CASH,
                        ownerId = command.ownerId,
                        walletId = command.fromWallet.walletId,
                        fundingSourceType = fxSource,
                        currencyCode = command.soldMoney.currencyCode,
                        credit = command.soldMoney.normalizedAmount,
                        functionalCurrencyCode = command.functionalCurrency,
                        functionalCredit = funcVal,
                        memo = "بيع ${command.soldMoney.currencyCode}: ${command.description}"
                    )
                )
                if (command.commissionInSoldCurrency > BigDecimal.ZERO) {
                    val commFuncVal = if (command.commissionFunctionalValue > BigDecimal.ZERO) {
                        command.commissionFunctionalValue.setScale(funcScale, RoundingMode.HALF_UP)
                    } else {
                        funcVal.multiply(command.commissionInSoldCurrency, Money.MONEY_MATH_CONTEXT)
                            .divide(command.soldMoney.normalizedAmount, funcScale, RoundingMode.HALF_UP)
                    }
                    if (commFuncVal <= BigDecimal.ZERO) {
                        throw AccountingException("القيمة الوظيفية لعمولة الصرافة غير صالحة — القيمة صغيرة جداً أو غير متوافقة مع دقة العملة")
                    }
                    lines += JournalLineDraft(
                        accountId = AccountRole.INTEREST_AND_FEES.accountId(command.ownerId),
                        accountRole = AccountRole.INTEREST_AND_FEES,
                        ownerId = command.ownerId,
                        walletId = null,
                        fundingSourceType = fxSource,
                        currencyCode = command.soldMoney.currencyCode,
                        debit = command.commissionInSoldCurrency,
                        functionalCurrencyCode = command.functionalCurrency,
                        functionalDebit = commFuncVal,
                        memo = "عمولة صرافة"
                    )
                    lines += JournalLineDraft(
                        accountId = AccountRole.CASH.accountId(command.ownerId),
                        accountRole = AccountRole.CASH,
                        ownerId = command.ownerId,
                        walletId = command.fromWallet.walletId,
                        fundingSourceType = fxSource,
                        currencyCode = command.soldMoney.currencyCode,
                        credit = command.commissionInSoldCurrency,
                        functionalCurrencyCode = command.functionalCurrency,
                        functionalCredit = commFuncVal,
                        memo = "عمولة صرافة"
                    )
                }
                (if (command.isBuy) TransactionType.FX_BUY else TransactionType.FX_SELL) to lines
            }

            is PostingCommand.GoldPurchase -> {
                requirePositive(command.totalCost.normalizedAmount)
                requireWalletOwner(command.personalWallet, PERSONAL_OWNER_ID)
                TransactionType.GOLD_PURCHASE to listOf(
                    debitLine(AccountRole.GOLD_ASSET, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.totalCost, command.description),
                    creditLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.totalCost, command.description)
                )
            }

            is PostingCommand.GoldSale -> {
                requirePositive(command.proceeds.normalizedAmount)
                requirePositive(command.costBasis.normalizedAmount)
                requireWalletOwner(command.personalWallet, PERSONAL_OWNER_ID)
                val sameCurrency = command.proceeds.currencyCode.equals(command.costBasis.currencyCode, ignoreCase = true)
                val proceedsScale = command.proceedsCurrencyScale.coerceIn(0, 6)
                val lines = mutableListOf<JournalLineDraft>()
                if (sameCurrency) {
                    val diff = command.proceeds - command.costBasis
                    lines += debitLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.proceeds, command.description)
                    lines += creditLine(AccountRole.GOLD_ASSET, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.costBasis, command.description)
                    when {
                        diff.isPositive() -> lines += creditLine(AccountRole.GOLD_REALIZED_GAIN, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, diff, "ربح بيع ذهب محقق")
                        diff.isNegative() -> lines += debitLine(AccountRole.GOLD_REALIZED_LOSS, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, diff.abs(), "خسارة بيع ذهب محققة")
                    }
                } else {
                    val fxRate = command.fxRateFromCostToProceeds
                    if (fxRate == null || fxRate <= BigDecimal.ZERO) {
                        throw AccountingException(
                            "عملة بيع الذهب (${command.proceeds.currencyCode}) تختلف عن عملة تكلفة الشراء (${command.costBasis.currencyCode}) — يرجى إدخال سعر صرف يدوي موجب لإتمام البيع"
                        )
                    }
                    val proceedsCur = command.proceeds.currencyCode
                    val convertedCostInProceeds = (command.overrideConvertedCostInProceeds
                        ?: command.costBasis.normalizedAmount.multiply(fxRate, Money.MONEY_MATH_CONTEXT))
                        .setScale(proceedsScale, RoundingMode.HALF_UP)
                    if (convertedCostInProceeds <= BigDecimal.ZERO) {
                        throw AccountingException("القيمة المعادلة لتكلفة الذهب بعملة البيع غير صالحة")
                    }
                    val proceedsAmount = command.proceeds.normalizedAmount.setScale(proceedsScale, RoundingMode.HALF_UP)
                    val diff = proceedsAmount.subtract(convertedCostInProceeds).setScale(proceedsScale, RoundingMode.HALF_UP)
                    // Debit Cash in proceeds currency (functional = proceedsCur)
                    lines += JournalLineDraft(
                        accountId = AccountRole.CASH.accountId(PERSONAL_OWNER_ID),
                        accountRole = AccountRole.CASH,
                        ownerId = PERSONAL_OWNER_ID,
                        walletId = command.personalWallet.walletId,
                        fundingSourceType = FundingSourceType.PERSONAL_CASH,
                        currencyCode = proceedsCur,
                        debit = proceedsAmount,
                        functionalCurrencyCode = proceedsCur,
                        functionalDebit = proceedsAmount,
                        memo = command.description
                    )
                    // Credit Gold Asset in original acquisition currency with functional value in proceeds currency
                    lines += JournalLineDraft(
                        accountId = AccountRole.GOLD_ASSET.accountId(PERSONAL_OWNER_ID),
                        accountRole = AccountRole.GOLD_ASSET,
                        ownerId = PERSONAL_OWNER_ID,
                        walletId = null,
                        fundingSourceType = FundingSourceType.PERSONAL_CASH,
                        currencyCode = command.costBasis.currencyCode,
                        credit = command.costBasis.normalizedAmount,
                        functionalCurrencyCode = proceedsCur,
                        functionalCredit = convertedCostInProceeds,
                        memo = "تكلفة ذهب مباع (${command.costBasis.currencyCode} بسعر صرف $fxRate)"
                    )
                    when {
                        diff > BigDecimal.ZERO -> lines += creditLine(AccountRole.GOLD_REALIZED_GAIN, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, Money(diff, proceedsCur, proceedsScale), "ربح بيع ذهب محقق")
                        diff < BigDecimal.ZERO -> lines += debitLine(AccountRole.GOLD_REALIZED_LOSS, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, Money(diff.abs(), proceedsCur, proceedsScale), "خسارة بيع ذهب محققة")
                    }
                }
                TransactionType.GOLD_SALE to lines
            }

            is PostingCommand.DebtOperation -> {
                requirePositive(command.principal.normalizedAmount)
                require(command.interestOrFee >= BigDecimal.ZERO) { "الفوائد/الرسوم لا يمكن أن تكون سالبة" }
                requireWalletOwner(command.personalWallet, PERSONAL_OWNER_ID)
                val lines = mutableListOf<JournalLineDraft>()
                when (command.type) {
                    TransactionType.LOAN_GIVEN -> {
                        lines += debitLine(AccountRole.LOAN_RECEIVABLE, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.principal, command.description)
                        lines += creditLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.principal, command.description)
                    }
                    TransactionType.LOAN_RECEIVED_BACK -> {
                        lines += debitLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.principal, command.description)
                        lines += creditLine(AccountRole.LOAN_RECEIVABLE, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.principal, command.description)
                    }
                    TransactionType.BORROWING -> {
                        lines += debitLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.principal, command.description)
                        lines += creditLine(AccountRole.DEBT_PAYABLE, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.principal, command.description)
                    }
                    TransactionType.DEBT_REPAYMENT -> {
                        lines += debitLine(AccountRole.DEBT_PAYABLE, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, command.principal, command.description)
                        lines += creditLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, command.principal, command.description)
                        if (command.interestOrFee > BigDecimal.ZERO) {
                            val feeMoney = Money(command.interestOrFee, command.principal.currencyCode, command.principal.scale)
                            lines += debitLine(AccountRole.INTEREST_AND_FEES, PERSONAL_OWNER_ID, null, FundingSourceType.PERSONAL_CASH, feeMoney, "رسوم/فوائد سداد دين")
                            lines += creditLine(AccountRole.CASH, PERSONAL_OWNER_ID, command.personalWallet.walletId, FundingSourceType.PERSONAL_CASH, feeMoney, "رسوم/فوائد سداد دين")
                        }
                    }
                    else -> throw AccountingException("عملية دين غير مدعومة: ${command.type}")
                }
                command.type to lines
            }

            is PostingCommand.CustomerRefund -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.wallet, command.companyOwnerId)
                TransactionType.CUSTOMER_REFUND to listOf(
                    debitLine(AccountRole.CUSTOMER_COLLECTIONS_LIABILITY, command.companyOwnerId, null, FundingSourceType.CUSTOMER_COLLECTION, command.money, command.description),
                    creditLine(AccountRole.CASH, command.companyOwnerId, command.wallet.walletId, FundingSourceType.CUSTOMER_COLLECTION, command.money, command.description)
                )
            }

            is PostingCommand.IntercompanySettlement -> {
                requirePositive(command.money.normalizedAmount)
                if (command.debtorCompanyId == command.creditorCompanyId) {
                    throw AccountingException("الشركتان متطابقتان")
                }
                if (command.debtorSourceType != FundingSourceType.COMPANY_ADVANCE && command.debtorSourceType != FundingSourceType.CUSTOMER_COLLECTION) {
                    throw AccountingException("مصدر تسوية الشركة المدينة يجب أن يكون سلفة أو مقبوضات زبائن")
                }
                if (command.creditorSourceType != FundingSourceType.COMPANY_ADVANCE && command.creditorSourceType != FundingSourceType.CUSTOMER_COLLECTION) {
                    throw AccountingException("مصدر استلام الشركة الدائنة يجب أن يكون سلفة أو مقبوضات زبائن")
                }
                requireWalletOwner(command.wallet, command.debtorCompanyId)
                requireWalletOwner(command.creditorWallet, command.creditorCompanyId)
                TransactionType.INTERCOMPANY_SETTLEMENT to listOf(
                    debitLine(AccountRole.INTERCOMPANY_PAYABLE, command.debtorCompanyId, null, FundingSourceType.OTHER_COMPANY_EXCEPTION, command.money, command.description),
                    creditLine(AccountRole.CASH, command.debtorCompanyId, command.wallet.walletId, command.debtorSourceType, command.money, command.description),
                    debitLine(AccountRole.CASH, command.creditorCompanyId, command.creditorWallet.walletId, command.creditorSourceType, command.money, command.description),
                    creditLine(AccountRole.INTERCOMPANY_RECEIVABLE, command.creditorCompanyId, null, FundingSourceType.OTHER_COMPANY_EXCEPTION, command.money, command.description)
                )
            }

            is PostingCommand.ReconciliationAdjustment -> {
                if (command.varianceAmount.compareTo(BigDecimal.ZERO) == 0) {
                    throw AccountingException("لا يوجد فرق جرد لتسجيله")
                }
                requireWalletOwner(command.wallet, command.ownerId)
                val absMoney = Money(command.varianceAmount.abs(), command.currencyCode, command.currencyScale)
                val lines = if (command.varianceAmount > BigDecimal.ZERO) {
                    // Surplus
                    listOf(
                        debitLine(AccountRole.CASH, command.ownerId, command.wallet.walletId, command.fundingSourceType, absMoney, command.description),
                        creditLine(AccountRole.RECONCILIATION_VARIANCE, command.ownerId, null, command.fundingSourceType, absMoney, command.description)
                    )
                } else {
                    // Shortage
                    listOf(
                        debitLine(AccountRole.RECONCILIATION_VARIANCE, command.ownerId, null, command.fundingSourceType, absMoney, command.description),
                        creditLine(AccountRole.CASH, command.ownerId, command.wallet.walletId, command.fundingSourceType, absMoney, command.description)
                    )
                }
                TransactionType.RECONCILIATION_ADJUSTMENT to lines
            }

            is PostingCommand.OpeningBalance -> {
                requirePositive(command.money.normalizedAmount)
                requireWalletOwner(command.wallet, command.ownerId)
                val creditRole = when (command.fundingSourceType) {
                    FundingSourceType.PERSONAL_CASH -> AccountRole.OPENING_EQUITY
                    FundingSourceType.COMPANY_ADVANCE -> AccountRole.ADVANCE_CUSTODY
                    FundingSourceType.CUSTOMER_COLLECTION -> AccountRole.CUSTOMER_COLLECTIONS_LIABILITY
                    FundingSourceType.OTHER_COMPANY_EXCEPTION -> AccountRole.OPENING_EQUITY
                }
                TransactionType.OPENING_BALANCE to listOf(
                    debitLine(AccountRole.CASH, command.ownerId, command.wallet.walletId, command.fundingSourceType, command.money, command.description),
                    creditLine(creditRole, command.ownerId, null, command.fundingSourceType, command.money, command.description)
                )
            }

            is PostingCommand.Reversal -> {
                if (command.originalLines.isEmpty()) throw AccountingException("لا توجد سطور قيد أصلية لعكسها")
                val reversedLines = command.originalLines.map { orig ->
                    JournalLineDraft(
                        accountId = orig.accountId,
                        accountRole = orig.accountRole,
                        ownerId = orig.ownerId,
                        walletId = orig.walletId,
                        fundingSourceType = orig.fundingSourceType,
                        currencyCode = orig.currencyCode,
                        debit = orig.credit,
                        credit = orig.debit,
                        functionalCurrencyCode = orig.functionalCurrencyCode,
                        functionalDebit = orig.functionalCredit,
                        functionalCredit = orig.functionalDebit,
                        memo = "عكس: ${orig.memo}"
                    )
                }
                TransactionType.REVERSAL to reversedLines
            }

            is PostingCommand.YearClosing -> {
                if (command.closingLines.size < 2) throw AccountingException("قيد إغلاق السنة المالية يجب أن يحتوي على سطرين على الأقل")
                TransactionType.YEAR_CLOSING to command.closingLines
            }
        }

        val draft = JournalEntryDraft(
            transactionId = command.transactionId,
            idempotencyKey = command.idempotencyKey,
            transactionType = txType,
            fiscalYearId = command.fiscalYearId,
            entryDateEpochMs = command.dateEpochMs,
            description = command.description,
            lines = lines
        )
        validateWalletCurrencies(command, draft)
        JournalValidator.validate(draft)
        return draft
    }

    private fun validateWalletCurrencies(command: PostingCommand, draft: JournalEntryDraft) {
        if (command is PostingCommand.Reversal) return
        val wallets: Map<String, WalletDescriptor> = buildMap {
            fun add(w: WalletDescriptor?) { if (w != null) put(w.walletId, w) }
            when (command) {
                is PostingCommand.CompanyAdvance -> add(command.wallet)
                is PostingCommand.CustomerCollection -> add(command.wallet)
                is PostingCommand.CompanyExpense -> command.walletsById.values.forEach { add(it) }
                is PostingCommand.SettlementApproval -> Unit
                is PostingCommand.CashHandover -> add(command.wallet)
                is PostingCommand.Reimbursement -> {
                    add(command.personalWallet)
                    add(command.fromCompanyCustodyWallet)
                }
                is PostingCommand.Salary -> {
                    add(command.personalWallet)
                    add(command.fromCompanyWallet)
                }
                is PostingCommand.PersonalIncome -> add(command.personalWallet)
                is PostingCommand.PersonalExpense -> add(command.personalWallet)
                is PostingCommand.WalletTransfer -> {
                    add(command.fromWallet)
                    add(command.toWallet)
                }
                is PostingCommand.FxExchange -> {
                    add(command.fromWallet)
                    add(command.toWallet)
                }
                is PostingCommand.GoldPurchase -> add(command.personalWallet)
                is PostingCommand.GoldSale -> add(command.personalWallet)
                is PostingCommand.DebtOperation -> add(command.personalWallet)
                is PostingCommand.OpeningBalance -> add(command.wallet)
                is PostingCommand.ReconciliationAdjustment -> add(command.wallet)
                is PostingCommand.CustomerRefund -> add(command.wallet)
                is PostingCommand.IntercompanySettlement -> {
                    add(command.wallet)
                    add(command.creditorWallet)
                }
                is PostingCommand.Reversal -> Unit
                is PostingCommand.YearClosing -> Unit
            }
        }
        for (line in draft.lines) {
            val wId = line.walletId ?: continue
            val wallet = wallets[wId] ?: continue
            if (!wallet.permitsCurrency(line.currencyCode)) {
                val label = wallet.walletName.ifBlank { wallet.walletId }
                throw AccountingException(
                    "الحساب «$label» مخصّص لعملة ${wallet.currencyCode} فقط ولا يقبل قيوداً بعملة ${line.currencyCode}"
                )
            }
        }
    }

    private fun debitLine(
        role: AccountRole,
        ownerId: String,
        walletId: String?,
        source: FundingSourceType?,
        money: Money,
        memo: String
    ) = JournalLineDraft(
        accountId = role.accountId(ownerId),
        accountRole = role,
        ownerId = ownerId,
        walletId = walletId,
        fundingSourceType = source,
        currencyCode = money.currencyCode,
        debit = money.normalizedAmount,
        functionalCurrencyCode = money.currencyCode,
        functionalDebit = money.normalizedAmount,
        memo = memo
    )

    private fun creditLine(
        role: AccountRole,
        ownerId: String,
        walletId: String?,
        source: FundingSourceType?,
        money: Money,
        memo: String
    ) = JournalLineDraft(
        accountId = role.accountId(ownerId),
        accountRole = role,
        ownerId = ownerId,
        walletId = walletId,
        fundingSourceType = source,
        currencyCode = money.currencyCode,
        credit = money.normalizedAmount,
        functionalCurrencyCode = money.currencyCode,
        functionalCredit = money.normalizedAmount,
        memo = memo
    )

    private fun requirePositive(amount: BigDecimal) {
        if (amount <= BigDecimal.ZERO) {
            throw AccountingException("المبلغ يجب أن يكون أكبر من صفر")
        }
    }

    private fun requireWalletOwner(wallet: WalletDescriptor, ownerId: String) {
        if (!wallet.permitsOwner(ownerId)) {
            throw AccountingException("المحفظة المستقلة لا تسمح بأموال هذا المالك ($ownerId)")
        }
    }
}

/**
 * Validates double-entry balance and structural integrity before any DB commit.
 */
object JournalValidator {
    fun validate(entry: JournalEntryDraft) {
        if (entry.lines.size < 2) {
            throw AccountingException("القيد المحاسبي يجب أن يحتوي على سطرين على الأقل")
        }
        // Check balance grouped by functional currency
        val byFunctionalCurrency = entry.lines.groupBy { it.functionalCurrencyCode }
        for ((currency, lines) in byFunctionalCurrency) {
            val totalDr = lines.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.functionalDebit) }
            val totalCr = lines.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.functionalCredit) }
            if (totalDr.compareTo(totalCr) != 0) {
                throw AccountingException("القيد غير متوازن بعملة $currency: المدين=$totalDr، الدائن=$totalCr")
            }
        }
    }

    fun isTrialBalanceBalanced(lines: List<JournalLineDraft>): Boolean {
        val byFunctionalCurrency = lines.groupBy { it.functionalCurrencyCode }
        return byFunctionalCurrency.values.all { group ->
            val dr = group.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.functionalDebit) }
            val cr = group.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.functionalCredit) }
            dr.compareTo(cr) == 0
        }
    }
}

/**
 * Pure-Kotlin Ledger Balance & Advance Status derivation engine.
 * Single Source of Truth: computes every wallet, owner, and account balance strictly from posted journal lines.
 */
object LedgerBalanceCalculator {

    data class WalletOwnerBalanceKey(
        val walletId: String,
        val ownerId: String,
        val currencyCode: String
    )

    data class AccountBalanceKey(
        val accountRole: AccountRole,
        val ownerId: String,
        val currencyCode: String
    )

    fun computeWalletBalancesByOwner(lines: List<JournalLineDraft>): Map<WalletOwnerBalanceKey, BigDecimal> {
        val result = linkedMapOf<WalletOwnerBalanceKey, BigDecimal>()
        for (line in lines) {
            if (line.accountRole == AccountRole.CASH && line.walletId != null) {
                val key = WalletOwnerBalanceKey(line.walletId, line.ownerId, line.currencyCode)
                val current = result[key] ?: BigDecimal.ZERO
                result[key] = current.add(line.debit).subtract(line.credit)
            }
        }
        return result
    }

    /**
     * Wallet physical total is ALWAYS derived as the sum of owner balances in that wallet.
     */
    fun computeWalletTotal(
        walletId: String,
        currencyCode: String,
        ownerBalances: Map<WalletOwnerBalanceKey, BigDecimal>
    ): BigDecimal {
        return ownerBalances.entries
            .filter { it.key.walletId == walletId && it.key.currencyCode.equals(currencyCode, ignoreCase = true) }
            .fold(BigDecimal.ZERO) { acc, e -> acc.add(e.value) }
    }

    fun computeAccountBalance(
        role: AccountRole,
        ownerId: String,
        currencyCode: String,
        lines: List<JournalLineDraft>
    ): BigDecimal {
        var totalDr = BigDecimal.ZERO
        var totalCr = BigDecimal.ZERO
        for (line in lines) {
            if (line.accountRole == role && line.ownerId == ownerId && line.currencyCode.equals(currencyCode, ignoreCase = true)) {
                totalDr = totalDr.add(line.debit)
                totalCr = totalCr.add(line.credit)
            }
        }
        return when (role.accountType.normalBalance) {
            NormalBalance.DEBIT -> totalDr.subtract(totalCr)
            NormalBalance.CREDIT -> totalCr.subtract(totalDr)
        }
    }

    /**
     * Computes remaining cash for a specific funding source (Advance vs Collection) of a company.
     */
    fun computeSourceCashBalance(
        ownerId: String,
        sourceType: FundingSourceType,
        currencyCode: String,
        lines: List<JournalLineDraft>,
        walletId: String? = null
    ): BigDecimal {
        var bal = BigDecimal.ZERO
        for (line in lines) {
            if (line.accountRole == AccountRole.CASH &&
                line.ownerId == ownerId &&
                line.fundingSourceType == sourceType &&
                line.currencyCode.equals(currencyCode, ignoreCase = true) &&
                (walletId == null || line.walletId == walletId)
            ) {
                bal = bal.add(line.debit).subtract(line.credit)
            }
        }
        return bal
    }

    /**
     * Strictly derives AdvanceStatus from financial figures (never arbitrary manual state).
     */
    fun deriveAdvanceStatus(
        originalAmount: BigDecimal,
        spentAmount: BigDecimal,
        approvedAmount: BigDecimal,
        returnedAmount: BigDecimal
    ): AdvanceStatus {
        val remainingCash = originalAmount.subtract(spentAmount).subtract(returnedAmount)
        val unapprovedSpent = spentAmount.subtract(approvedAmount)
        val accountingBalance = originalAmount.subtract(approvedAmount).subtract(returnedAmount)
        return when {
            accountingBalance.compareTo(BigDecimal.ZERO) <= 0 && remainingCash.compareTo(BigDecimal.ZERO) <= 0 -> AdvanceStatus.CLOSED
            approvedAmount.compareTo(spentAmount) == 0 && spentAmount > BigDecimal.ZERO && remainingCash.compareTo(BigDecimal.ZERO) == 0 -> AdvanceStatus.FULLY_SETTLED
            approvedAmount > BigDecimal.ZERO && (unapprovedSpent > BigDecimal.ZERO || remainingCash > BigDecimal.ZERO) -> AdvanceStatus.PARTIALLY_SETTLED
            unapprovedSpent > BigDecimal.ZERO && remainingCash.compareTo(BigDecimal.ZERO) == 0 -> AdvanceStatus.AWAITING_SETTLEMENT
            spentAmount > BigDecimal.ZERO || returnedAmount > BigDecimal.ZERO -> AdvanceStatus.PARTIALLY_USED
            else -> AdvanceStatus.OPEN
        }
    }
}

/**
 * Pure-Kotlin FIFO & Manual Allocation Engine for Handovers, Expenses, and Savings.
 * Prevents double allocation of the same collection or savings funds.
 */
object AllocationEngine {

    data class AllocatableItem(
        val id: String,
        val dateEpochMs: Long,
        val availableAmount: BigDecimal
    )

    data class ProposedAllocation(
        val itemId: String,
        val allocatedAmount: BigDecimal
    )

    /**
     * Proposes FIFO allocations across available collections/advances.
     */
    fun proposeFifo(
        requestedAmount: BigDecimal,
        items: List<AllocatableItem>
    ): List<ProposedAllocation> {
        if (requestedAmount <= BigDecimal.ZERO) {
            throw AccountingException("المبلغ المطلوب تخصيصه يجب أن يكون أكبر من صفر")
        }
        val totalAvailable = items.fold(BigDecimal.ZERO) { acc, i -> acc.add(i.availableAmount.max(BigDecimal.ZERO)) }
        if (requestedAmount > totalAvailable) {
            throw AccountingException("الرصيد المتاح ($totalAvailable) غير كافٍ لتغطية المبلغ المطلوب ($requestedAmount)")
        }
        var remaining = requestedAmount
        val allocations = mutableListOf<ProposedAllocation>()
        for (item in items.sortedBy { it.dateEpochMs }) {
            if (remaining <= BigDecimal.ZERO) break
            if (item.availableAmount <= BigDecimal.ZERO) continue
            val take = remaining.min(item.availableAmount)
            allocations += ProposedAllocation(item.id, take)
            remaining = remaining.subtract(take)
        }
        return allocations
    }

    /**
     * Validates manual allocations against available balances to prevent over-allocation or double allocation.
     */
    fun validateManualAllocations(
        requestedAmount: BigDecimal,
        manualAllocations: List<ProposedAllocation>,
        availableById: Map<String, BigDecimal>
    ) {
        if (manualAllocations.isEmpty()) throw AccountingException("لا توجد تخصيصات محددة")
        val grouped = manualAllocations.groupBy { it.itemId }
        var totalAllocated = BigDecimal.ZERO
        for ((itemId, allocs) in grouped) {
            val sumForItem = allocs.fold(BigDecimal.ZERO) { acc, a ->
                if (a.allocatedAmount <= BigDecimal.ZERO) throw AccountingException("قيمة التخصيص يجب أن تكون موجبة")
                acc.add(a.allocatedAmount)
            }
            val avail = availableById[itemId] ?: BigDecimal.ZERO
            if (sumForItem > avail) {
                throw AccountingException("التخصيص للعنصر $itemId ($sumForItem) يتجاوز المتاح ($avail) — منع التخصيص المزدوج")
            }
            totalAllocated = totalAllocated.add(sumForItem)
        }
        if (totalAllocated.compareTo(requestedAmount) != 0) {
            throw AccountingException("مجموع التخصيصات ($totalAllocated) لا يساوي المبلغ المطلوب ($requestedAmount)")
        }
    }

    /**
     * Prevents allocating the same unallocated personal cash twice across multiple saving goals.
     */
    fun validateSavingsAllocation(
        personalCashAvailable: BigDecimal,
        currentlyAllocatedToAllGoals: BigDecimal,
        newAllocationRequest: BigDecimal
    ) {
        if (newAllocationRequest <= BigDecimal.ZERO) {
            throw AccountingException("مبلغ تخصيص الادخار يجب أن يكون أكبر من صفر")
        }
        val unallocatedCash = personalCashAvailable.subtract(currentlyAllocatedToAllGoals)
        if (newAllocationRequest > unallocatedCash) {
            throw AccountingException("النقد الشخصي غير المخصص ($unallocatedCash) غير كافٍ لتخصيص ($newAllocationRequest) — يمنع مضاعفة المدخرات")
        }
    }
}
