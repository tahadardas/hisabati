package com.example.hesabati.feature.transactions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.hesabati.core.accounting.FundingSplit
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.database.CollectionEntity
import com.example.hesabati.core.database.CompanyEntity
import com.example.hesabati.core.database.ExpenseFundingSplitEntity
import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.database.HandoverEntity
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.smart.TransactionEntryDraft
import com.example.hesabati.data.LedgerPostingService
import com.example.hesabati.data.OperationRequestIdentity
import com.example.hesabati.viewmodel.QuickEntryUiState
import com.example.hesabati.viewmodel.QuickEntryWalletOption
import java.math.BigDecimal

/**
 * V3 FIX 35: Immutable command snapshot captured synchronously on Save button click.
 * Guarantees neither ongoing UI typing nor background draft updates mutate values passed to repository.
 */
@Immutable
data class ImmutableTransactionSubmission(
    val editingTransactionId: String?,
    val transactionType: TransactionType,
    val amount: BigDecimal,
    val currencyCode: String,
    val evalCurrency: String,
    val walletId: String,
    val destWalletId: String,
    val companyId: String,
    val customerId: String?,
    val customerManualName: String,
    val customerManualPhone: String,
    val categoryId: String,
    val description: String,
    val attachmentUri: String?,
    val fundingSplits: List<FundingSplit>,
    val singleFundingSource: FundingSourceType,
    val handoverSource: FundingSourceType,
    val handoverRecipient: String,
    val salaryFromCompanyCustody: Boolean,
    val fxBoughtCurrency: String,
    val fxBoughtAmount: BigDecimal?,
    val fxCommission: BigDecimal,
    val requestIdentity: OperationRequestIdentity,
    val allowAutoReleaseSavings: Boolean
)

/**
 * V3 FIX 44, 46, 47: Independent state holder for QuickTransactionEntrySheet.
 * Owns form fields, idempotent requestIdentity, draft conversion, and immutable save snapshots.
 */
@Stable
class QuickEntryFormState(
    val isEditMode: Boolean,
    val isFullEditSupported: Boolean,
    initialRestoredFromDraft: Boolean,
    initialType: TransactionType,
    initialAmountText: String,
    initialWalletId: String,
    initialCurrencyCode: String,
    initialDestWalletId: String,
    initialCompanyId: String,
    initialCustomerId: String?,
    initialCustomerManualName: String,
    initialCustomerManualPhone: String,
    initialCategoryId: String,
    initialDescription: String,
    initialAttachmentUri: String?,
    initialSplitFromAdvance: String,
    initialSplitFromCollection: String,
    initialSplitFromPersonal: String,
    initialSplitFromOtherCompany: String,
    initialAdvSplitWalletId: String,
    initialColSplitWalletId: String,
    initialPersonalSplitWalletId: String,
    initialOtherCompanySplitWalletId: String,
    initialOtherCompanyLenderId: String,
    initialOtherCompanyLenderSource: FundingSourceType,
    initialUseMultiSource: Boolean,
    initialSingleFundingSource: FundingSourceType,
    initialHandoverSource: FundingSourceType,
    initialHandoverRecipient: String,
    initialSalaryFromCompanyCustody: Boolean,
    initialFxBoughtCurrency: String,
    initialFxBoughtAmount: String,
    initialFxCommission: String,
    initialRequestIdentity: OperationRequestIdentity,
    private val editOrigAmount: BigDecimal? = null,
    private val editOrigDescription: String = "",
    private val editOrigWalletId: String = "",
    private val editOrigCurrencyCode: String = ""
) {
    var restoredFromDraft by mutableStateOf(initialRestoredFromDraft)
    var selectedType by mutableStateOf(initialType)
    var amountText by mutableStateOf(initialAmountText)
    var selectedWalletId by mutableStateOf(initialWalletId)
    var currencyCode by mutableStateOf(initialCurrencyCode)
    var destWalletId by mutableStateOf(initialDestWalletId)
    var selectedCompanyId by mutableStateOf(initialCompanyId)
    var selectedCustomerId by mutableStateOf(initialCustomerId)
    var customerManualName by mutableStateOf(initialCustomerManualName)
    var customerManualPhone by mutableStateOf(initialCustomerManualPhone)
    var selectedCategoryId by mutableStateOf(initialCategoryId)
    var description by mutableStateOf(initialDescription)
    var attachmentUri by mutableStateOf(initialAttachmentUri)

    var useMultiSource by mutableStateOf(initialUseMultiSource)
    var singleFundingSource by mutableStateOf(initialSingleFundingSource)
    var splitFromAdvance by mutableStateOf(initialSplitFromAdvance)
    var splitFromCollection by mutableStateOf(initialSplitFromCollection)
    var splitFromPersonal by mutableStateOf(initialSplitFromPersonal)
    var splitFromOtherCompany by mutableStateOf(initialSplitFromOtherCompany)
    var advSplitWalletId by mutableStateOf(initialAdvSplitWalletId)
    var colSplitWalletId by mutableStateOf(initialColSplitWalletId)
    var personalSplitWalletId by mutableStateOf(initialPersonalSplitWalletId)
    var otherCompanySplitWalletId by mutableStateOf(initialOtherCompanySplitWalletId)
    var otherCompanyLenderId by mutableStateOf(initialOtherCompanyLenderId)
    var otherCompanyLenderSource by mutableStateOf(initialOtherCompanyLenderSource)

    var handoverSource by mutableStateOf(initialHandoverSource)
    var handoverRecipient by mutableStateOf(initialHandoverRecipient)
    var salaryFromCompanyCustody by mutableStateOf(initialSalaryFromCompanyCustody)

    var fxBoughtCurrency by mutableStateOf(initialFxBoughtCurrency)
    var fxBoughtAmount by mutableStateOf(initialFxBoughtAmount)
    var fxCommission by mutableStateOf(initialFxCommission)

    var requestIdentity by mutableStateOf(initialRequestIdentity)
    var lastAttemptedPayloadSig by mutableStateOf<String?>(null)
    var showExitGuardDialog by mutableStateOf(false)
    var wasExplicitlyDiscarded by mutableStateOf(false)
    var wasSubmittedSuccessfully by mutableStateOf(false)
    var autoDraftSavedVisible by mutableStateOf(initialRestoredFromDraft)
    var savingsProtectionMessage by mutableStateOf<String?>(null)
    var savingsProtectionAddAnother by mutableStateOf(false)
    var editDetailsHydrated by mutableStateOf(false)

    val isFxType: Boolean
        get() = selectedType == TransactionType.FX_BUY || selectedType == TransactionType.FX_SELL

    fun hasUnsavedChanges(): Boolean = if (isEditMode) {
        val origAmtPlain = editOrigAmount?.stripTrailingZeros()?.toPlainString().orEmpty()
        amountText != origAmtPlain ||
            description != editOrigDescription ||
            selectedWalletId != editOrigWalletId ||
            currencyCode != editOrigCurrencyCode
    } else {
        amountText.isNotBlank() ||
            description.isNotBlank() ||
            customerManualName.isNotBlank() ||
            customerManualPhone.isNotBlank() ||
            handoverRecipient.isNotBlank() ||
            fxBoughtAmount.isNotBlank() ||
            splitFromAdvance.isNotBlank() ||
            splitFromCollection.isNotBlank() ||
            splitFromPersonal.isNotBlank() ||
            splitFromOtherCompany.isNotBlank() ||
            attachmentUri != null
    }

    /**
     * V3 FIX 46: Persists ALL multi-source split wallets, lender fields, and requestIdentity.
     */
    fun buildCurrentDraft(): TransactionEntryDraft = TransactionEntryDraft(
        transactionTypeName = selectedType.name,
        amountText = amountText,
        currencyCode = currencyCode,
        walletId = selectedWalletId,
        destWalletId = destWalletId,
        companyId = selectedCompanyId,
        customerId = selectedCustomerId.orEmpty(),
        customerManualName = customerManualName,
        customerManualPhone = customerManualPhone,
        categoryId = selectedCategoryId,
        description = description,
        attachmentUri = attachmentUri.orEmpty(),
        useMultiSource = useMultiSource,
        singleFundingSourceName = singleFundingSource.name,
        splitFromAdvance = splitFromAdvance,
        splitFromCollection = splitFromCollection,
        splitFromPersonal = splitFromPersonal,
        splitFromOtherCompany = splitFromOtherCompany,
        advSplitWalletId = advSplitWalletId,
        colSplitWalletId = colSplitWalletId,
        personalSplitWalletId = personalSplitWalletId,
        otherCompanySplitWalletId = otherCompanySplitWalletId,
        otherCompanyLenderId = otherCompanyLenderId,
        otherCompanyLenderSource = otherCompanyLenderSource.name,
        handoverSourceName = handoverSource.name,
        handoverRecipient = handoverRecipient,
        salaryFromCompanyCustody = salaryFromCompanyCustody,
        fxBoughtCurrency = fxBoughtCurrency,
        fxBoughtAmount = fxBoughtAmount,
        fxCommission = fxCommission,
        savedAtEpochMs = 0L, // Keep canonical timestamp neutral so identical edits deduplicate cleanly
        operationIdempotencyKey = requestIdentity.idempotencyKey,
        operationDateEpochMs = requestIdentity.operationDateEpochMs
    )

    fun applyDraft(draft: TransactionEntryDraft, validWalletIds: Set<String>) {
        selectedType = when (val t = draft.toTransactionType()) {
            TransactionType.PERSONAL_FUNDED_EXPENSE -> TransactionType.COMPANY_EXPENSE
            TransactionType.ADVANCE_RETURN -> TransactionType.CASH_HANDOVER
            else -> t
        }
        amountText = draft.amountText
        if (draft.currencyCode.isNotBlank()) currencyCode = draft.currencyCode
        if (draft.walletId.isNotBlank() && draft.walletId in validWalletIds) {
            selectedWalletId = draft.walletId
        }
        if (draft.destWalletId.isNotBlank() && draft.destWalletId in validWalletIds) {
            destWalletId = draft.destWalletId
        }
        if (draft.companyId.isNotBlank()) selectedCompanyId = draft.companyId
        selectedCustomerId = draft.customerId.ifBlank { null }
        customerManualName = draft.customerManualName
        customerManualPhone = draft.customerManualPhone
        if (draft.categoryId.isNotBlank()) selectedCategoryId = draft.categoryId
        description = draft.description
        attachmentUri = draft.attachmentUri.ifBlank { null }
        useMultiSource = draft.useMultiSource
        singleFundingSource = draft.toSingleFundingSource()
        splitFromAdvance = draft.splitFromAdvance
        splitFromCollection = draft.splitFromCollection
        splitFromPersonal = draft.splitFromPersonal
        splitFromOtherCompany = draft.splitFromOtherCompany
        if (draft.advSplitWalletId.isNotBlank() && draft.advSplitWalletId in validWalletIds) {
            advSplitWalletId = draft.advSplitWalletId
        }
        if (draft.colSplitWalletId.isNotBlank() && draft.colSplitWalletId in validWalletIds) {
            colSplitWalletId = draft.colSplitWalletId
        }
        if (draft.personalSplitWalletId.isNotBlank() && draft.personalSplitWalletId in validWalletIds) {
            personalSplitWalletId = draft.personalSplitWalletId
        }
        if (draft.otherCompanySplitWalletId.isNotBlank() && draft.otherCompanySplitWalletId in validWalletIds) {
            otherCompanySplitWalletId = draft.otherCompanySplitWalletId
        }
        if (draft.otherCompanyLenderId.isNotBlank()) otherCompanyLenderId = draft.otherCompanyLenderId
        otherCompanyLenderSource = draft.toOtherCompanyLenderSource()
        handoverSource = draft.toHandoverSource()
        handoverRecipient = draft.handoverRecipient
        salaryFromCompanyCustody = draft.salaryFromCompanyCustody
        if (draft.fxBoughtCurrency.isNotBlank()) fxBoughtCurrency = draft.fxBoughtCurrency
        fxBoughtAmount = draft.fxBoughtAmount
        fxCommission = draft.fxCommission
        if (draft.operationIdempotencyKey.isNotBlank() && draft.operationDateEpochMs > 0L) {
            requestIdentity = OperationRequestIdentity(draft.operationIdempotencyKey, draft.operationDateEpochMs)
        }
        lastAttemptedPayloadSig = null
        restoredFromDraft = true
    }

    fun hydrateEditDetails(
        editingTransaction: FinancialTransactionEntity,
        existingCollection: CollectionEntity?,
        existingExpenseSplits: List<ExpenseFundingSplitEntity>,
        existingHandover: HandoverEntity?,
        companies: List<CompanyEntity>
    ) {
        if (editDetailsHydrated) return
        editDetailsHydrated = true
        if (editingTransaction.customerId == null && existingCollection != null) {
            customerManualName = existingCollection.customerNameSnapshot
            customerManualPhone = existingCollection.customerPhoneSnapshot
        }
        if (existingExpenseSplits.isNotEmpty()) {
            val advSplit = existingExpenseSplits.firstOrNull { it.sourceType == FundingSourceType.COMPANY_ADVANCE }
            val colSplit = existingExpenseSplits.firstOrNull { it.sourceType == FundingSourceType.CUSTOMER_COLLECTION }
            val perSplit = existingExpenseSplits.firstOrNull { it.sourceType == FundingSourceType.PERSONAL_CASH }
            val othSplit = existingExpenseSplits.firstOrNull { it.sourceType == FundingSourceType.OTHER_COMPANY_EXCEPTION }
            splitFromAdvance = advSplit?.amount?.stripTrailingZeros()?.toPlainString().orEmpty()
            splitFromCollection = colSplit?.amount?.stripTrailingZeros()?.toPlainString().orEmpty()
            splitFromPersonal = perSplit?.amount?.stripTrailingZeros()?.toPlainString().orEmpty()
            splitFromOtherCompany = othSplit?.amount?.stripTrailingZeros()?.toPlainString().orEmpty()
            advSplit?.walletId?.let { advSplitWalletId = it }
            colSplit?.walletId?.let { colSplitWalletId = it }
            personalSplitWalletId = perSplit?.walletId ?: selectedWalletId
            if (othSplit != null) {
                othSplit.walletId.let { otherCompanySplitWalletId = it }
                companies.firstOrNull { it.ownerId == othSplit.ownerId }?.id?.let { otherCompanyLenderId = it }
            }
            useMultiSource = existingExpenseSplits.size > 1
            singleFundingSource = existingExpenseSplits.first().sourceType
        }
        if (existingHandover != null) {
            handoverSource = existingHandover.sourceType
            handoverRecipient = existingHandover.accountantName
        }
    }

    fun resetForNext() {
        amountText = ""
        description = ""
        selectedCustomerId = null
        customerManualName = ""
        customerManualPhone = ""
        handoverRecipient = ""
        splitFromAdvance = ""
        splitFromCollection = ""
        splitFromPersonal = ""
        splitFromOtherCompany = ""
        fxBoughtAmount = ""
        fxCommission = ""
        attachmentUri = null
        requestIdentity = OperationRequestIdentity()
        lastAttemptedPayloadSig = null
        restoredFromDraft = false
        autoDraftSavedVisible = false
    }

    fun computeCurrentFormSignature(): String = LedgerPostingService.computeCanonicalFingerprint(
        "QUICK_ENTRY_FORM",
        mapOf(
            "selectedType" to selectedType.name,
            "amountText" to amountText.trim(),
            "currencyCode" to currencyCode.uppercase(),
            "selectedWalletId" to selectedWalletId,
            "destWalletId" to destWalletId,
            "selectedCompanyId" to selectedCompanyId,
            "selectedCustomerId" to selectedCustomerId.orEmpty(),
            "customerManualName" to customerManualName.trim(),
            "customerManualPhone" to customerManualPhone.trim(),
            "selectedCategoryId" to selectedCategoryId,
            "description" to description.trim(),
            "attachmentUri" to attachmentUri.orEmpty(),
            "useMultiSource" to useMultiSource,
            "singleFundingSource" to singleFundingSource.name,
            "splitFromAdvance" to splitFromAdvance.trim(),
            "splitFromCollection" to splitFromCollection.trim(),
            "splitFromPersonal" to splitFromPersonal.trim(),
            "splitFromOtherCompany" to splitFromOtherCompany.trim(),
            "otherCompanyLenderId" to otherCompanyLenderId,
            "otherCompanyLenderSource" to otherCompanyLenderSource.name,
            "advSplitWalletId" to advSplitWalletId,
            "colSplitWalletId" to colSplitWalletId,
            "personalSplitWalletId" to personalSplitWalletId,
            "otherCompanySplitWalletId" to otherCompanySplitWalletId,
            "handoverSource" to handoverSource.name,
            "handoverRecipient" to handoverRecipient.trim(),
            "salaryFromCompanyCustody" to salaryFromCompanyCustody,
            "fxBoughtCurrency" to fxBoughtCurrency.uppercase(),
            "fxBoughtAmount" to fxBoughtAmount.trim(),
            "fxCommission" to fxCommission.trim()
        )
    )

    fun buildCompanyExpenseSplits(comp: CompanyEntity, totalAmt: BigDecimal, companies: List<CompanyEntity>): List<FundingSplit> {
        return if (useMultiSource) {
            buildList {
                (splitFromAdvance.toBigDecimalOrNull() ?: BigDecimal.ZERO).takeIf { it > BigDecimal.ZERO }?.let {
                    add(FundingSplit(FundingSourceType.COMPANY_ADVANCE, advSplitWalletId.ifBlank { selectedWalletId }, comp.ownerId, it))
                }
                (splitFromCollection.toBigDecimalOrNull() ?: BigDecimal.ZERO).takeIf { it > BigDecimal.ZERO }?.let {
                    add(FundingSplit(FundingSourceType.CUSTOMER_COLLECTION, colSplitWalletId.ifBlank { selectedWalletId }, comp.ownerId, it))
                }
                (splitFromPersonal.toBigDecimalOrNull() ?: BigDecimal.ZERO).takeIf { it > BigDecimal.ZERO }?.let {
                    add(FundingSplit(FundingSourceType.PERSONAL_CASH, personalSplitWalletId.ifBlank { selectedWalletId }, PERSONAL_OWNER_ID, it))
                }
                (splitFromOtherCompany.toBigDecimalOrNull() ?: BigDecimal.ZERO).takeIf { it > BigDecimal.ZERO }?.let {
                    val lenderComp = companies.firstOrNull { c -> c.id == otherCompanyLenderId }
                        ?: throw IllegalArgumentException("يرجى اختيار الشركة المموّلة للتمويل الاستثنائي")
                    add(
                        FundingSplit(
                            sourceType = FundingSourceType.OTHER_COMPANY_EXCEPTION,
                            walletId = otherCompanySplitWalletId.ifBlank { selectedWalletId },
                            ownerId = lenderComp.ownerId,
                            amount = it,
                            otherCompanyId = lenderComp.id,
                            allowIntercompanyException = true,
                            lenderSourceType = otherCompanyLenderSource
                        )
                    )
                }
            }
        } else {
            val lenderComp = if (singleFundingSource == FundingSourceType.OTHER_COMPANY_EXCEPTION) {
                companies.firstOrNull { c -> c.id == otherCompanyLenderId }
                    ?: throw IllegalArgumentException("يرجى اختيار الشركة المموّلة")
            } else null
            val owner = when (singleFundingSource) {
                FundingSourceType.PERSONAL_CASH -> PERSONAL_OWNER_ID
                FundingSourceType.OTHER_COMPANY_EXCEPTION -> lenderComp!!.ownerId
                else -> comp.ownerId
            }
            listOf(
                FundingSplit(
                    sourceType = singleFundingSource,
                    walletId = selectedWalletId,
                    ownerId = owner,
                    amount = totalAmt,
                    otherCompanyId = lenderComp?.id,
                    allowIntercompanyException = singleFundingSource == FundingSourceType.OTHER_COMPANY_EXCEPTION,
                    lenderSourceType = otherCompanyLenderSource
                )
            )
        }
    }

    /**
     * V3 FIX 35: Synchronously snapshots immutable values + rotates idempotency key if user edited payload before retry.
     */
    fun buildImmutableSubmission(
        editingTransaction: FinancialTransactionEntity?,
        evalCurrency: String,
        companies: List<CompanyEntity>,
        allowAutoReleaseSavings: Boolean
    ): ImmutableTransactionSubmission {
        val sig = computeCurrentFormSignature()
        if (lastAttemptedPayloadSig != null && lastAttemptedPayloadSig != sig) {
            requestIdentity = OperationRequestIdentity()
        }
        lastAttemptedPayloadSig = sig
        val amt = amountText.toBigDecimalOrNull() ?: editingTransaction?.amount ?: BigDecimal.ZERO
        val comp = companies.firstOrNull { it.id == selectedCompanyId }
        val splits = if (selectedType == TransactionType.COMPANY_EXPENSE && comp != null && amt > BigDecimal.ZERO) {
            buildCompanyExpenseSplits(comp, amt, companies)
        } else emptyList()

        return ImmutableTransactionSubmission(
            editingTransactionId = editingTransaction?.id,
            transactionType = selectedType,
            amount = amt,
            currencyCode = currencyCode.uppercase(),
            evalCurrency = evalCurrency,
            walletId = selectedWalletId,
            destWalletId = destWalletId,
            companyId = selectedCompanyId,
            customerId = selectedCustomerId,
            customerManualName = customerManualName.trim(),
            customerManualPhone = customerManualPhone.trim(),
            categoryId = selectedCategoryId,
            description = description.trim(),
            attachmentUri = attachmentUri,
            fundingSplits = splits,
            singleFundingSource = singleFundingSource,
            handoverSource = handoverSource,
            handoverRecipient = handoverRecipient.trim(),
            salaryFromCompanyCustody = salaryFromCompanyCustody,
            fxBoughtCurrency = fxBoughtCurrency.uppercase(),
            fxBoughtAmount = fxBoughtAmount.toBigDecimalOrNull(),
            fxCommission = fxCommission.toBigDecimalOrNull() ?: BigDecimal.ZERO,
            requestIdentity = requestIdentity,
            allowAutoReleaseSavings = allowAutoReleaseSavings
        )
    }
}

/**
 * V3 FIX 47: Selects valid source wallets filtered by currency AND resolved owner/funding source
 * without coupling to volatile wallet balances.
 */
fun filterEligibleSourceWallets(
    lightweightWallets: List<QuickEntryWalletOption>,
    currencyCode: String,
    selectedType: TransactionType,
    selectedCompanyId: String,
    companies: List<CompanyEntity>,
    singleFundingSource: FundingSourceType,
    otherCompanyLenderId: String,
    salaryFromCompanyCustody: Boolean
): List<QuickEntryWalletOption> {
    val currencyMatches = lightweightWallets.filter {
        it.isActive && it.currencyCode.equals(currencyCode, ignoreCase = true)
    }
    if (currencyMatches.isEmpty()) return emptyList()

    val targetOwnerId = resolveTargetOwnerForEntry(
        selectedType = selectedType,
        selectedCompanyId = selectedCompanyId,
        companies = companies,
        singleFundingSource = singleFundingSource,
        otherCompanyLenderId = otherCompanyLenderId,
        salaryFromCompanyCustody = salaryFromCompanyCustody
    ) ?: return currencyMatches

    val ownerMatches = currencyMatches.filter {
        it.allowedOwnerIds.isEmpty() || targetOwnerId in it.allowedOwnerIds
    }
    return ownerMatches.ifEmpty { currencyMatches }
}

fun resolveTargetOwnerForEntry(
    selectedType: TransactionType,
    selectedCompanyId: String,
    companies: List<CompanyEntity>,
    singleFundingSource: FundingSourceType,
    otherCompanyLenderId: String,
    salaryFromCompanyCustody: Boolean
): String? {
    val compOwner = companies.firstOrNull { it.id == selectedCompanyId }?.ownerId
    return when (selectedType) {
        TransactionType.COMPANY_ADVANCE,
        TransactionType.CUSTOMER_COLLECTION,
        TransactionType.CASH_HANDOVER,
        TransactionType.ADVANCE_RETURN -> compOwner
        TransactionType.COMPANY_EXPENSE -> when (singleFundingSource) {
            FundingSourceType.PERSONAL_CASH -> PERSONAL_OWNER_ID
            FundingSourceType.OTHER_COMPANY_EXCEPTION ->
                companies.firstOrNull { it.id == otherCompanyLenderId }?.ownerId ?: compOwner
            else -> compOwner
        }
        TransactionType.WALLET_TRANSFER,
        TransactionType.OPENING_BALANCE -> {
            if (selectedCompanyId.isNotBlank() && singleFundingSource != FundingSourceType.PERSONAL_CASH) compOwner
            else PERSONAL_OWNER_ID
        }
        TransactionType.SALARY, TransactionType.BONUS -> {
            if (salaryFromCompanyCustody && compOwner != null) compOwner else PERSONAL_OWNER_ID
        }
        TransactionType.PERSONAL_EXPENSE,
        TransactionType.PERSONAL_INCOME,
        TransactionType.REIMBURSEMENT,
        TransactionType.FX_BUY,
        TransactionType.FX_SELL,
        TransactionType.PERSONAL_FUNDED_EXPENSE -> PERSONAL_OWNER_ID
        else -> null
    }
}

@Composable
fun rememberQuickEntryFormState(
    initialType: TransactionType,
    entryState: QuickEntryUiState,
    editingTransaction: FinancialTransactionEntity?,
    resumeDraft: Boolean,
    isFullEditSupported: Boolean
): QuickEntryFormState {
    val editingTxId = editingTransaction?.id
    return remember(editingTxId, resumeDraft) {
        val draft = if (editingTransaction == null && resumeDraft) entryState.savedDraft else null
        val rawType = editingTransaction?.transactionType ?: draft?.toTransactionType() ?: initialType
        val normalizedType = when (rawType) {
            TransactionType.PERSONAL_FUNDED_EXPENSE -> TransactionType.COMPANY_EXPENSE
            TransactionType.ADVANCE_RETURN -> TransactionType.CASH_HANDOVER
            else -> rawType
        }
        val walletIds = entryState.lightweightWallets.map { it.walletId }.toSet()
        val companyId = editingTransaction?.companyId
            ?: draft?.companyId?.takeIf { it.isNotBlank() }
            ?: entryState.lastCompanyId.ifBlank { entryState.companies.firstOrNull()?.id.orEmpty() }

        val initialSingleSource = if (editingTransaction?.transactionType == TransactionType.PERSONAL_FUNDED_EXPENSE) {
            FundingSourceType.PERSONAL_CASH
        } else {
            draft?.toSingleFundingSource() ?: FundingSourceType.COMPANY_ADVANCE
        }
        val initialLenderId = draft?.otherCompanyLenderId?.takeIf { id -> entryState.companies.any { it.id == id } }
            ?: entryState.companies.firstOrNull { it.id != companyId }?.id.orEmpty()
        val initialLenderSource = draft?.toOtherCompanyLenderSource() ?: FundingSourceType.COMPANY_ADVANCE
        val salaryCustody = if (editingTransaction != null) {
            editingTransaction.transactionType in listOf(TransactionType.SALARY, TransactionType.BONUS) &&
                !editingTransaction.companyId.isNullOrBlank()
        } else {
            draft?.salaryFromCompanyCustody ?: false
        }

        val preferredCurrency = editingTransaction?.currencyCode
            ?: draft?.currencyCode?.takeIf { it.isNotBlank() }
            ?: entryState.lastCurrencyCode.ifBlank { entryState.evalCurrency }

        val eligibleForInitial = filterEligibleSourceWallets(
            lightweightWallets = entryState.lightweightWallets,
            currencyCode = preferredCurrency,
            selectedType = normalizedType,
            selectedCompanyId = companyId,
            companies = entryState.companies,
            singleFundingSource = initialSingleSource,
            otherCompanyLenderId = initialLenderId,
            salaryFromCompanyCustody = salaryCustody
        )

        val walletId = editingTransaction?.walletId
            ?: draft?.walletId?.takeIf { it in walletIds }
            ?: entryState.lastWalletId.takeIf { id -> eligibleForInitial.any { it.walletId == id } }
            ?: eligibleForInitial.firstOrNull()?.walletId
            ?: entryState.lastWalletId.takeIf { it in walletIds }
            ?: entryState.lightweightWallets.firstOrNull()?.walletId.orEmpty()

        val walletCur = entryState.lightweightWallets.firstOrNull { it.walletId == walletId }?.currencyCode
        val currency = editingTransaction?.currencyCode
            ?: draft?.currencyCode?.takeIf { it.isNotBlank() }
            ?: walletCur
            ?: preferredCurrency

        val defaultDest = entryState.lightweightWallets.firstOrNull {
            it.walletId != walletId && it.currencyCode.equals(currency, true)
        }?.walletId.orEmpty()
        val destId = editingTransaction?.destinationWalletId
            ?: draft?.destWalletId?.takeIf { it in walletIds }
            ?: defaultDest

        val customerId = editingTransaction?.customerId
            ?: draft?.customerId?.takeIf { it.isNotBlank() }
        val categoryId = editingTransaction?.categoryId
            ?: draft?.categoryId?.takeIf { it.isNotBlank() }
            ?: entryState.lastCategoryId.ifBlank { entryState.categories.firstOrNull { !it.isIncome }?.id.orEmpty() }

        val hSource = if (editingTransaction?.transactionType == TransactionType.ADVANCE_RETURN) {
            FundingSourceType.COMPANY_ADVANCE
        } else {
            draft?.toHandoverSource() ?: FundingSourceType.CUSTOMER_COLLECTION
        }

        val restoredKey = draft?.operationIdempotencyKey?.takeIf { it.isNotBlank() }
        val restoredDate = draft?.operationDateEpochMs?.takeIf { it > 0L }
        val identity = if (restoredKey != null && restoredDate != null) {
            OperationRequestIdentity(restoredKey, restoredDate)
        } else {
            OperationRequestIdentity()
        }

        QuickEntryFormState(
            isEditMode = editingTransaction != null,
            isFullEditSupported = isFullEditSupported,
            initialRestoredFromDraft = draft != null,
            initialType = normalizedType,
            initialAmountText = editingTransaction?.amount?.stripTrailingZeros()?.toPlainString()
                ?: draft?.amountText.orEmpty(),
            initialWalletId = walletId,
            initialCurrencyCode = currency,
            initialDestWalletId = destId,
            initialCompanyId = companyId,
            initialCustomerId = customerId,
            initialCustomerManualName = draft?.customerManualName.orEmpty(),
            initialCustomerManualPhone = draft?.customerManualPhone.orEmpty(),
            initialCategoryId = categoryId,
            initialDescription = editingTransaction?.description ?: draft?.description.orEmpty(),
            initialAttachmentUri = editingTransaction?.attachmentUri ?: draft?.attachmentUri?.takeIf { it.isNotBlank() },
            initialSplitFromAdvance = draft?.splitFromAdvance.orEmpty(),
            initialSplitFromCollection = draft?.splitFromCollection.orEmpty(),
            initialSplitFromPersonal = draft?.splitFromPersonal.orEmpty(),
            initialSplitFromOtherCompany = draft?.splitFromOtherCompany.orEmpty(),
            initialAdvSplitWalletId = draft?.advSplitWalletId?.takeIf { it in walletIds } ?: walletId,
            initialColSplitWalletId = draft?.colSplitWalletId?.takeIf { it in walletIds } ?: walletId,
            initialPersonalSplitWalletId = draft?.personalSplitWalletId?.takeIf { it in walletIds } ?: walletId,
            initialOtherCompanySplitWalletId = draft?.otherCompanySplitWalletId?.takeIf { it in walletIds } ?: walletId,
            initialOtherCompanyLenderId = initialLenderId,
            initialOtherCompanyLenderSource = initialLenderSource,
            initialUseMultiSource = draft?.useMultiSource ?: false,
            initialSingleFundingSource = initialSingleSource,
            initialHandoverSource = hSource,
            initialHandoverRecipient = draft?.handoverRecipient.orEmpty(),
            initialSalaryFromCompanyCustody = salaryCustody,
            initialFxBoughtCurrency = editingTransaction?.secondaryCurrencyCode
                ?: draft?.fxBoughtCurrency?.takeIf { it.isNotBlank() }
                ?: if (currency == "USD") "SYP" else "USD",
            initialFxBoughtAmount = editingTransaction?.secondaryAmount?.stripTrailingZeros()?.toPlainString()
                ?: draft?.fxBoughtAmount.orEmpty(),
            initialFxCommission = draft?.fxCommission.orEmpty(),
            initialRequestIdentity = identity,
            editOrigAmount = editingTransaction?.amount,
            editOrigDescription = editingTransaction?.description.orEmpty(),
            editOrigWalletId = editingTransaction?.walletId.orEmpty(),
            editOrigCurrencyCode = editingTransaction?.currencyCode.orEmpty()
        )
    }
}
