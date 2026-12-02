package com.example.hesabati.data

import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.database.TransactionAllocationEntity
import com.example.hesabati.core.model.FundingSourceType
import java.math.BigDecimal

/**
 * V3 FIX 12: Centralized validated factory for [TransactionAllocationEntity].
 * Prevents financial paths from inserting incomplete custody/settlement allocations that break reversals.
 */
object TransactionAllocationFactory {

    const val KIND_WALLET_TRANSFER_CUSTODY = "WALLET_TRANSFER_CUSTODY"
    const val KIND_INTERCOMPANY_LENDER = "INTERCOMPANY_LENDER"
    const val KIND_INTERCOMPANY_SETTLE_DEBTOR = "INTERCOMPANY_SETTLE_DEBTOR"
    const val KIND_INTERCOMPANY_SETTLE_CREDITOR = "INTERCOMPANY_SETTLE_CREDITOR"
    const val KIND_CUSTODY_SALARY = "CUSTODY_SALARY"
    const val KIND_CUSTOMER_REFUND = "CUSTOMER_REFUND"
    const val KIND_CUSTODY_REIMBURSEMENT = "CUSTODY_REIMBURSEMENT"
    const val KIND_RECONCILIATION_CUSTODY = "RECONCILIATION_CUSTODY"

    val CUSTODY_KINDS: Set<String> = setOf(
        KIND_WALLET_TRANSFER_CUSTODY,
        KIND_INTERCOMPANY_LENDER,
        KIND_INTERCOMPANY_SETTLE_DEBTOR,
        KIND_INTERCOMPANY_SETTLE_CREDITOR,
        KIND_CUSTODY_SALARY,
        KIND_CUSTOMER_REFUND,
        KIND_CUSTODY_REIMBURSEMENT,
        KIND_RECONCILIATION_CUSTODY
    )

    fun createWalletTransferCustody(
        transactionId: String,
        companyId: String,
        fromWalletId: String,
        toWalletId: String,
        sourceType: FundingSourceType,
        advanceId: String? = null,
        collectionId: String? = null,
        amount: BigDecimal
    ): TransactionAllocationEntity = createValidated(
        transactionId = transactionId,
        allocationKind = KIND_WALLET_TRANSFER_CUSTODY,
        companyId = companyId,
        walletId = fromWalletId,
        sourceType = sourceType,
        advanceId = advanceId,
        collectionId = collectionId,
        referenceId = toWalletId,
        amount = amount
    )

    fun createIntercompanyLender(
        transactionId: String,
        lenderCompanyId: String,
        lenderWalletId: String,
        lenderSourceType: FundingSourceType,
        advanceId: String? = null,
        collectionId: String? = null,
        financingId: String,
        amount: BigDecimal
    ): TransactionAllocationEntity = createValidated(
        transactionId = transactionId,
        allocationKind = KIND_INTERCOMPANY_LENDER,
        companyId = lenderCompanyId,
        walletId = lenderWalletId,
        sourceType = lenderSourceType,
        advanceId = advanceId,
        collectionId = collectionId,
        referenceId = financingId,
        amount = amount
    )

    fun createIntercompanySettleDebtor(
        transactionId: String,
        debtorCompanyId: String,
        debtorWalletId: String,
        debtorSourceType: FundingSourceType,
        advanceId: String? = null,
        collectionId: String? = null,
        financingId: String,
        amount: BigDecimal
    ): TransactionAllocationEntity = createValidated(
        transactionId = transactionId,
        allocationKind = KIND_INTERCOMPANY_SETTLE_DEBTOR,
        companyId = debtorCompanyId,
        walletId = debtorWalletId,
        sourceType = debtorSourceType,
        advanceId = advanceId,
        collectionId = collectionId,
        referenceId = financingId,
        amount = amount
    )

    fun createIntercompanySettleCreditor(
        transactionId: String,
        creditorCompanyId: String,
        creditorWalletId: String,
        creditorSourceType: FundingSourceType,
        advanceId: String? = null,
        collectionId: String? = null,
        financingId: String,
        amount: BigDecimal
    ): TransactionAllocationEntity = createValidated(
        transactionId = transactionId,
        allocationKind = KIND_INTERCOMPANY_SETTLE_CREDITOR,
        companyId = creditorCompanyId,
        walletId = creditorWalletId,
        sourceType = creditorSourceType,
        advanceId = advanceId,
        collectionId = collectionId,
        referenceId = financingId,
        amount = amount
    )

    fun createCustodySalary(
        transactionId: String,
        companyId: String,
        walletId: String,
        sourceType: FundingSourceType,
        advanceId: String? = null,
        collectionId: String? = null,
        amount: BigDecimal
    ): TransactionAllocationEntity = createValidated(
        transactionId = transactionId,
        allocationKind = KIND_CUSTODY_SALARY,
        companyId = companyId,
        walletId = walletId,
        sourceType = sourceType,
        advanceId = advanceId,
        collectionId = collectionId,
        referenceId = walletId,
        amount = amount
    )

    fun createCustomerRefund(
        transactionId: String,
        companyId: String,
        walletId: String,
        collectionId: String,
        amount: BigDecimal
    ): TransactionAllocationEntity = createValidated(
        transactionId = transactionId,
        allocationKind = KIND_CUSTOMER_REFUND,
        companyId = companyId,
        walletId = walletId,
        sourceType = FundingSourceType.CUSTOMER_COLLECTION,
        advanceId = null,
        collectionId = collectionId,
        referenceId = walletId,
        amount = amount
    )

    fun createCustodyReimbursement(
        transactionId: String,
        companyId: String,
        walletId: String,
        sourceType: FundingSourceType,
        advanceId: String? = null,
        collectionId: String? = null,
        settlementId: String,
        amount: BigDecimal
    ): TransactionAllocationEntity = createValidated(
        transactionId = transactionId,
        allocationKind = KIND_CUSTODY_REIMBURSEMENT,
        companyId = companyId,
        walletId = walletId,
        sourceType = sourceType,
        advanceId = advanceId,
        collectionId = collectionId,
        referenceId = settlementId,
        amount = amount
    )

    fun createValidated(
        transactionId: String,
        allocationKind: String,
        companyId: String?,
        walletId: String?,
        sourceType: FundingSourceType?,
        advanceId: String?,
        collectionId: String?,
        referenceId: String?,
        amount: BigDecimal
    ): TransactionAllocationEntity {
        if (transactionId.isBlank()) {
            throw AccountingException("معرف الحركة المالي مفقود في سجل التخصيص ($allocationKind)")
        }
        if (allocationKind.isBlank()) {
            throw AccountingException("نوع التخصيص المالي مفقود")
        }
        if (amount <= BigDecimal.ZERO) {
            throw AccountingException("مبلغ التخصيص يجب أن يكون أكبر من صفر ($allocationKind)")
        }
        val entity = TransactionAllocationEntity(
            transactionId = transactionId,
            allocationKind = allocationKind,
            companyId = companyId?.takeIf { it.isNotBlank() },
            walletId = walletId?.takeIf { it.isNotBlank() },
            sourceType = sourceType,
            advanceId = advanceId?.takeIf { it.isNotBlank() },
            collectionId = collectionId?.takeIf { it.isNotBlank() },
            referenceId = referenceId?.takeIf { it.isNotBlank() },
            amount = amount
        )
        validateAllocation(entity)?.let { err ->
            throw AccountingException(err)
        }
        return entity
    }

    /**
     * Validates mandatory fields per [TransactionAllocationEntity.allocationKind].
     * Returns an Arabic error description if invalid, or null if valid.
     * Shared with [com.example.hesabati.core.accounting.FinancialIntegrityChecker] (V3 FIX 57).
     */
    fun createReconciliationCustody(
        transactionId: String,
        companyId: String,
        walletId: String,
        sourceType: FundingSourceType,
        advanceId: String? = null,
        collectionId: String? = null,
        reconciliationId: String? = null,
        amount: BigDecimal
    ): TransactionAllocationEntity = createValidated(
        transactionId = transactionId,
        allocationKind = KIND_RECONCILIATION_CUSTODY,
        companyId = companyId,
        walletId = walletId,
        sourceType = sourceType,
        advanceId = advanceId,
        collectionId = collectionId,
        referenceId = reconciliationId,
        amount = amount
    )

    fun validateAllocation(alloc: TransactionAllocationEntity): String? {
        if (alloc.transactionId.isBlank()) return "تخصيص بلا معرف حركة مالية (${alloc.id})"
        if (alloc.amount <= BigDecimal.ZERO) return "تخصيص بمبلغ غير موجب (${alloc.id})"

        val hasAdv = !alloc.advanceId.isNullOrBlank()
        val hasCol = !alloc.collectionId.isNullOrBlank()
        if (hasAdv && hasCol) {
            return "لا يجوز ربط التخصيص بسلفة ومقبوض معاً في سجل واحد (${alloc.allocationKind} / ${alloc.id})"
        }

        if (alloc.allocationKind in CUSTODY_KINDS) {
            if (alloc.companyId.isNullOrBlank()) {
                return "تخصيص عهدة يفتقد معرف الشركة (${alloc.allocationKind} / ${alloc.id})"
            }
            if (alloc.walletId.isNullOrBlank()) {
                return "تخصيص عهدة يفتقد معرف المحفظة (${alloc.allocationKind} / ${alloc.id})"
            }
            if (alloc.sourceType == null) {
                return "تخصيص عهدة يفتقد نوع مصدر التمويل (${alloc.allocationKind} / ${alloc.id})"
            }
            when (alloc.sourceType) {
                FundingSourceType.COMPANY_ADVANCE -> if (!hasAdv) {
                    return "تخصيص سلفة شركة يفتقد advanceId (${alloc.allocationKind} / ${alloc.id})"
                }
                FundingSourceType.CUSTOMER_COLLECTION -> if (!hasCol) {
                    return "تخصيص مقبوضات زبائن يفتقد collectionId (${alloc.allocationKind} / ${alloc.id})"
                }
                else -> return "نوع مصدر غير صالح لتخصيص عهدة (${alloc.sourceType} / ${alloc.id})"
            }
        }

        when (alloc.allocationKind) {
            KIND_WALLET_TRANSFER_CUSTODY -> {
                if (alloc.referenceId.isNullOrBlank()) {
                    return "تخصيص تحويل العهدة يفتقد معرف المحفظة المستلمة (referenceId) (${alloc.id})"
                }
                if (alloc.referenceId == alloc.walletId) {
                    return "تخصيص تحويل العهدة يشير إلى نفس المحفظة كمصدر ووجهة (${alloc.id})"
                }
            }
            KIND_INTERCOMPANY_LENDER,
            KIND_INTERCOMPANY_SETTLE_DEBTOR,
            KIND_INTERCOMPANY_SETTLE_CREDITOR -> {
                if (alloc.referenceId.isNullOrBlank()) {
                    return "تخصيص التمويل/التسوية بين الشركات يفتقد معرف التمويل (referenceId) (${alloc.id})"
                }
            }
            KIND_CUSTOMER_REFUND -> {
                if (alloc.sourceType != FundingSourceType.CUSTOMER_COLLECTION || !hasCol) {
                    return "تخصيص رد مقبوضات زبون يجب أن يكون مرتبطاً بمقبوض فعلي (${alloc.id})"
                }
            }
        }
        return null
    }
}
