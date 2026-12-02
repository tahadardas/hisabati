package com.example.hesabati.data

import com.example.hesabati.core.accounting.AccountRole
import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.DebtStatus
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.data.LedgerPostingService.Companion.safeSubtractMirror
import java.math.BigDecimal

/**
 * Thrown inside a rolled-back Room transaction when an operation is blocked due to a legacy data
 * integrity conflict that MUST still be durably persisted to `integrity_conflicts` after rollback.
 */
class IntegrityConflictBlockingException(
    val conflict: IntegrityConflictEntity,
    override val message: String
) : IllegalStateException(message)

/**
 * Exhaustive Operational Mirror Rollback Service.
 * Ensures reversing ANY transaction type synchronizes all operational mirror tables
 * and exact wallet-level custody allocations strictly and atomically with zero silent `.max(ZERO)` drift masking.
 */
internal class ReversalRollbackService(
    private val adminDao: CoreAdminDao,
    private val ledgerDao: LedgerDao,
    private val profDao: ProfessionalDao,
    private val personalDao: PersonalWealthDao,
    private val closingDao: ClosingReportingDao,
    private val postingService: LedgerPostingService
) {

    private suspend fun ownerIdForCompany(companyId: String): String =
        adminDao.getCompanyById(companyId)?.ownerId
            ?: throw AccountingException("الشركة المرتبطة بالحركة ($companyId) غير موجودة")

    private fun blockingConflict(
        id: String,
        conflictType: String,
        tableName: String,
        recordId: String,
        relatedId: String?,
        descriptionAr: String,
        userMessage: String
    ): IntegrityConflictBlockingException {
        return IntegrityConflictBlockingException(
            conflict = IntegrityConflictEntity(
                id = id,
                conflictType = conflictType,
                tableName = tableName,
                recordId = recordId,
                relatedId = relatedId,
                descriptionAr = descriptionAr
            ),
            message = userMessage
        )
    }

    suspend fun rollbackOperationalMirrors(origTx: FinancialTransactionEntity, reversalTxId: String) {
        val now = System.currentTimeMillis()
        when (origTx.transactionType) {
            TransactionType.REVERSAL ->
                throw AccountingException("لا يمكن عكس قيد عكسي")

            TransactionType.YEAR_CLOSING ->
                throw AccountingException("يمنع عكس قيد إغلاق السنة المالية")

            TransactionType.COMPANY_ADVANCE, TransactionType.OPENING_BALANCE -> {
                profDao.getAdvanceByTransactionId(origTx.id)?.let { adv ->
                    if (adv.isReversed) throw AccountingException("هذه السلفة معكوسة مسبقاً")
                    if (adv.spentAmount > BigDecimal.ZERO || adv.approvedAmount > BigDecimal.ZERO || adv.returnedAmount > BigDecimal.ZERO) {
                        throw AccountingException("لا يمكن عكس أو تعديل سلفة تم الصرف أو التسوية أو الرد منها — قم بعكس الحركات التابعة لها أولاً")
                    }
                    val allocs = profDao.getCustodyWalletAllocationsForSource(FundingSourceType.COMPANY_ADVANCE, adv.id)
                    val nonOrigWallet = allocs.firstOrNull { it.walletId != adv.walletId && it.remainingAmount > BigDecimal.ZERO }
                    if (nonOrigWallet != null) {
                        throw AccountingException("لا يمكن عكس السلفة لأن جزءاً منها قد تم تحويله إلى محفظة أخرى — اعكس حركة التحويل أولاً")
                    }
                    postingService.debitCustodyWalletAllocation(
                        sourceType = FundingSourceType.COMPANY_ADVANCE,
                        sourceRecordId = adv.id,
                        walletId = adv.walletId,
                        currencyCode = adv.currencyCode,
                        delta = adv.amount
                    )
                    // FIX 19: Non-destructive reversal — preserve history instead of deleting
                    profDao.updateAdvance(
                        adv.copy(
                            isReversed = true,
                            reversedAtEpochMs = now,
                            reversalTransactionId = reversalTxId
                        )
                    )
                }
            }

            TransactionType.CUSTOMER_COLLECTION -> {
                profDao.getCollectionByTransactionId(origTx.id)?.let { col ->
                    if (col.isReversed) throw AccountingException("عملية القبض معكوسة مسبقاً")
                    if (col.handedOverAmount > BigDecimal.ZERO || col.spentFromCollectionAmount > BigDecimal.ZERO ||
                        col.approvedExpenseAmount > BigDecimal.ZERO || col.refundedAmount > BigDecimal.ZERO
                    ) {
                        throw AccountingException("لا يمكن عكس أو تعديل قبض تم تسليمه أو الصرف أو الرد منه — قم بعكس الحركات التابعة له أولاً")
                    }
                    val allocs = profDao.getCustodyWalletAllocationsForSource(FundingSourceType.CUSTOMER_COLLECTION, col.id)
                    val nonOrigWallet = allocs.firstOrNull { it.walletId != col.walletId && it.remainingAmount > BigDecimal.ZERO }
                    if (nonOrigWallet != null) {
                        throw AccountingException("لا يمكن عكس القبض لأن جزءاً منه قد تم تحويله إلى محفظة أخرى — اعكس حركة التحويل أولاً")
                    }
                    postingService.debitCustodyWalletAllocation(
                        sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                        sourceRecordId = col.id,
                        walletId = col.walletId,
                        currencyCode = col.currencyCode,
                        delta = col.amount
                    )
                    // FIX 19: Non-destructive reversal — preserve history instead of deleting
                    profDao.updateCollection(
                        col.copy(
                            isReversed = true,
                            reversedAtEpochMs = now,
                            reversalTransactionId = reversalTxId
                        )
                    )
                }
            }

            TransactionType.COMPANY_EXPENSE, TransactionType.PERSONAL_FUNDED_EXPENSE -> {
                profDao.getCompanyExpenseByTransactionId(origTx.id)?.let { exp ->
                    if (exp.isReversed) throw AccountingException("هذا المصروف معكوس مسبقاً")
                    val splits = profDao.getSplitsForExpense(exp.id)
                    if (exp.approvedAmount > BigDecimal.ZERO || exp.rejectedAmount > BigDecimal.ZERO ||
                        splits.any { it.approvedAmount > BigDecimal.ZERO || it.reimbursedAmount > BigDecimal.ZERO || it.rejectedAmount > BigDecimal.ZERO }
                    ) {
                        throw AccountingException("لا يمكن عكس أو تعديل مصروف تم اعتماده أو استرداده — قم بعكس التسوية أو الاسترداد أولاً")
                    }

                    // FIX 14: Validate intercompany financings & allocations BEFORE mutating any record (no partial reversal)
                    val intercompanyRows = profDao.getIntercompanyFinancingsByTransactionId(origTx.id)
                        .filter { !it.isReversed }
                    if (intercompanyRows.any { it.settledAmount > BigDecimal.ZERO || it.approvedAmount > BigDecimal.ZERO }) {
                        throw AccountingException("لا يمكن عكس مصروف ممول من شركة أخرى بعد اعتماده أو تسويته — اعكس التسوية بين الشركات أولاً")
                    }
                    val icSplits = splits.filter { it.sourceType == FundingSourceType.OTHER_COMPANY_EXCEPTION }
                    val txAllocs = ledgerDao.getTransactionAllocations(origTx.id)
                    val lenderAllocs = txAllocs.filter { it.allocationKind == TransactionAllocationFactory.KIND_INTERCOMPANY_LENDER }
                    if (icSplits.isNotEmpty() || intercompanyRows.isNotEmpty()) {
                        val expectedIcSum = icSplits.fold(BigDecimal.ZERO) { a, s -> a.add(s.amount) }
                        val actualLenderSum = lenderAllocs.fold(BigDecimal.ZERO) { a, al -> a.add(al.amount) }
                        if (lenderAllocs.isEmpty() || actualLenderSum.compareTo(expectedIcSum) != 0) {
                            throw blockingConflict(
                                id = "ic_lender_missing_${origTx.id}",
                                conflictType = "MISSING_INTERCOMPANY_ALLOCATION",
                                tableName = "financial_transactions",
                                recordId = origTx.id,
                                relatedId = origTx.companyId,
                                descriptionAr = "تخصيص التمويل بين الشركات غير مكتمل أو مفقود للمصروف (${origTx.documentNumber}): المتوقع=$expectedIcSum مقابل المسجل=$actualLenderSum",
                                userMessage = "تعذر عكس المصروف الممول من شركة أخرى لأن سجل تخصيص الشركة الممولة ناقص أو غير مطابق"
                            )
                        }
                        val finById = intercompanyRows.associateBy { it.id }
                        for (alloc in lenderAllocs) {
                            val err = TransactionAllocationFactory.validateAllocation(alloc)
                            val matchingFin = alloc.referenceId?.let { finById[it] }
                                ?: intercompanyRows.firstOrNull { fin ->
                                    fin.lenderCompanyId == alloc.companyId &&
                                        fin.walletId == alloc.walletId &&
                                        fin.sourceType == alloc.sourceType &&
                                        (fin.advanceId == alloc.advanceId && fin.collectionId == alloc.collectionId)
                                }
                            if (err != null || matchingFin == null ||
                                alloc.companyId != matchingFin.lenderCompanyId ||
                                alloc.walletId != matchingFin.walletId ||
                                alloc.sourceType != matchingFin.sourceType ||
                                (alloc.advanceId != matchingFin.advanceId && alloc.collectionId != matchingFin.collectionId)
                            ) {
                                throw blockingConflict(
                                    id = "ic_lender_mismatch_${alloc.id}",
                                    conflictType = "INVALID_INTERCOMPANY_ALLOCATION",
                                    tableName = "transaction_allocations",
                                    recordId = alloc.id,
                                    relatedId = origTx.id,
                                    descriptionAr = err ?: "تباين بين تخصيص تمويل الشركة الممولة (${alloc.id}) وسجل التمويل المرتبط",
                                    userMessage = "تعذر عكس المصروف الممول من شركة أخرى لعدم تطابق بيانات الشركة أو المحفظة أو المصدر أو العهدة"
                                )
                            }
                        }
                    }

                    val borrowerOwnerId = ownerIdForCompany(exp.companyId)
                    for (sp in splits) {
                        when (sp.sourceType) {
                            FundingSourceType.COMPANY_ADVANCE -> {
                                if (sp.advanceId != null) {
                                    val adv = profDao.getAdvanceById(sp.advanceId)
                                        ?: throw AccountingException("السلفة المرتبطة بالمصروف غير موجودة")
                                    profDao.upsertAdvance(
                                        adv.copy(spentAmount = safeSubtractMirror(adv.spentAmount, sp.amount, "المصروف من السلفة"))
                                    )
                                    postingService.creditCustodyWalletAllocation(
                                        companyId = exp.companyId,
                                        ownerId = borrowerOwnerId,
                                        walletId = sp.walletId,
                                        sourceType = FundingSourceType.COMPANY_ADVANCE,
                                        sourceRecordId = adv.id,
                                        currencyCode = exp.currencyCode,
                                        delta = sp.amount
                                    )
                                }
                            }
                            FundingSourceType.CUSTOMER_COLLECTION -> {
                                if (sp.collectionId != null) {
                                    val col = profDao.getCollectionById(sp.collectionId)
                                        ?: throw AccountingException("عملية القبض المرتبطة بالمصروف غير موجودة")
                                    profDao.upsertCollection(
                                        col.copy(spentFromCollectionAmount = safeSubtractMirror(col.spentFromCollectionAmount, sp.amount, "المصروف من المقبوضات"))
                                    )
                                    postingService.creditCustodyWalletAllocation(
                                        companyId = exp.companyId,
                                        ownerId = borrowerOwnerId,
                                        walletId = sp.walletId,
                                        sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                        sourceRecordId = col.id,
                                        currencyCode = exp.currencyCode,
                                        delta = sp.amount
                                    )
                                }
                            }
                            FundingSourceType.OTHER_COMPANY_EXCEPTION -> Unit
                            FundingSourceType.PERSONAL_CASH -> Unit
                        }
                    }

                    for (alloc in lenderAllocs) {
                        val lenderCompId = alloc.companyId!!
                        val lenderOwnerId = ownerIdForCompany(lenderCompId)
                        val lenderWalletId = alloc.walletId!!
                        if (alloc.advanceId != null) {
                            val adv = profDao.getAdvanceById(alloc.advanceId)
                                ?: throw AccountingException("سلفة الشركة الممولة غير موجودة")
                            profDao.upsertAdvance(
                                adv.copy(spentAmount = safeSubtractMirror(adv.spentAmount, alloc.amount, "تمويل شركة أخرى من سلفة"))
                            )
                            postingService.creditCustodyWalletAllocation(
                                companyId = lenderCompId,
                                ownerId = lenderOwnerId,
                                walletId = lenderWalletId,
                                sourceType = FundingSourceType.COMPANY_ADVANCE,
                                sourceRecordId = adv.id,
                                currencyCode = exp.currencyCode,
                                delta = alloc.amount
                            )
                        }
                        if (alloc.collectionId != null) {
                            val col = profDao.getCollectionById(alloc.collectionId)
                                ?: throw AccountingException("مقبوضات الشركة الممولة غير موجودة")
                            profDao.upsertCollection(
                                col.copy(spentFromCollectionAmount = safeSubtractMirror(col.spentFromCollectionAmount, alloc.amount, "تمويل شركة أخرى من مقبوضات"))
                            )
                            postingService.creditCustodyWalletAllocation(
                                companyId = lenderCompId,
                                ownerId = lenderOwnerId,
                                walletId = lenderWalletId,
                                sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                sourceRecordId = col.id,
                                currencyCode = exp.currencyCode,
                                delta = alloc.amount
                            )
                        }
                    }
                    for (ic in intercompanyRows) {
                        profDao.upsertIntercompanyFinancing(ic.copy(isReversed = true))
                    }

                    // FIX 19: Non-destructive reversal — keep expense_funding_splits & attachments intact
                    profDao.updateCompanyExpense(
                        exp.copy(
                            isReversed = true,
                            reversedAtEpochMs = now,
                            reversalTransactionId = reversalTxId
                        )
                    )
                }
            }

            TransactionType.CASH_HANDOVER, TransactionType.ADVANCE_RETURN -> {
                profDao.getHandoverByTransactionId(origTx.id)?.let { hnd ->
                    if (hnd.isReversed) throw AccountingException("عملية التسليم معكوسة مسبقاً")
                    val compOwnerId = ownerIdForCompany(hnd.companyId)
                    val allocs = profDao.getHandoverAllocations(hnd.id)
                    val allocSum = allocs.fold(BigDecimal.ZERO) { a, al -> a.add(al.allocatedAmount) }
                    if (allocs.isEmpty() || allocSum.compareTo(hnd.amount) != 0) {
                        throw blockingConflict(
                            id = "handover_alloc_missing_${hnd.id}",
                            conflictType = "MISSING_HANDOVER_ALLOCATION",
                            tableName = "handovers",
                            recordId = hnd.id,
                            relatedId = origTx.id,
                            descriptionAr = "تخصيصات تسليم/رد العهدة غير مكتملة ($allocSum مقابل ${hnd.amount})",
                            userMessage = "تعذر عكس عملية التسليم لعدم تطابق تخصيصاتها"
                        )
                    }
                    for (alloc in allocs) {
                        if (alloc.collectionId != null) {
                            val col = profDao.getCollectionById(alloc.collectionId)
                                ?: throw AccountingException("عملية القبض المرتبطة بالتسليم غير موجودة")
                            profDao.upsertCollection(
                                col.copy(handedOverAmount = safeSubtractMirror(col.handedOverAmount, alloc.allocatedAmount, "المسلّم من المقبوضات"))
                            )
                            postingService.creditCustodyWalletAllocation(
                                companyId = hnd.companyId,
                                ownerId = compOwnerId,
                                walletId = hnd.walletId,
                                sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                sourceRecordId = col.id,
                                currencyCode = hnd.currencyCode,
                                delta = alloc.allocatedAmount
                            )
                        }
                        if (alloc.advanceId != null) {
                            val adv = profDao.getAdvanceById(alloc.advanceId)
                                ?: throw AccountingException("السلفة المرتبطة بالرد غير موجودة")
                            profDao.upsertAdvance(
                                adv.copy(returnedAmount = safeSubtractMirror(adv.returnedAmount, alloc.allocatedAmount, "المردود من السلفة"))
                            )
                            postingService.creditCustodyWalletAllocation(
                                companyId = hnd.companyId,
                                ownerId = compOwnerId,
                                walletId = hnd.walletId,
                                sourceType = FundingSourceType.COMPANY_ADVANCE,
                                sourceRecordId = adv.id,
                                currencyCode = hnd.currencyCode,
                                delta = alloc.allocatedAmount
                            )
                        }
                    }
                    // FIX 19: Non-destructive reversal — preserve handover & allocation history
                    profDao.updateHandover(
                        hnd.copy(
                            isReversed = true,
                            reversedAtEpochMs = now,
                            reversalTransactionId = reversalTxId
                        )
                    )
                }
            }

            TransactionType.ADVANCE_SETTLEMENT, TransactionType.COLLECTION_SETTLEMENT -> {
                profDao.getSettlementByTransactionId(origTx.id)?.let { st ->
                    if (!st.isReversed) {
                        val items = profDao.getSettlementItems(st.id)
                        for (item in items) {
                            if (item.expenseSplitId != null) {
                                val sp = profDao.getExpenseSplitById(item.expenseSplitId)
                                    ?: throw AccountingException("تخصيص المصروف المرتبط بالتسوية غير موجود")
                                profDao.updateExpenseFundingSplit(
                                    sp.copy(approvedAmount = safeSubtractMirror(sp.approvedAmount, item.settledAmount, "المعتمد على التخصيص"))
                                )
                                profDao.getCompanyExpenseById(sp.companyExpenseId)?.let { exp ->
                                    profDao.upsertCompanyExpense(
                                        exp.copy(approvedAmount = safeSubtractMirror(exp.approvedAmount, item.settledAmount, "المعتمد على المصروف"))
                                    )
                                }
                            }
                            if (item.advanceId != null) {
                                val adv = profDao.getAdvanceById(item.advanceId)
                                    ?: throw AccountingException("السلفة المرتبطة بالتسوية غير موجودة")
                                profDao.upsertAdvance(
                                    adv.copy(approvedAmount = safeSubtractMirror(adv.approvedAmount, item.settledAmount, "المعتمد من السلفة"))
                                )
                            }
                            if (item.collectionId != null) {
                                val col = profDao.getCollectionById(item.collectionId)
                                    ?: throw AccountingException("عملية القبض المرتبطة بالتسوية غير موجودة")
                                profDao.upsertCollection(
                                    col.copy(approvedExpenseAmount = safeSubtractMirror(col.approvedExpenseAmount, item.settledAmount, "المعتمد من المقبوضات"))
                                )
                            }
                        }
                        // FIX 28: Use @Update instead of OnConflictStrategy.REPLACE to avoid CASCADE deleting settlement_items
                        profDao.updateSettlement(
                            st.copy(isReversed = true, reversedAtEpochMs = System.currentTimeMillis())
                        )
                    }
                }
            }

            TransactionType.REIMBURSEMENT -> {
                profDao.getSettlementByTransactionId(origTx.id)?.let { st ->
                    if (!st.isReversed) {
                        val compOwnerId = ownerIdForCompany(st.companyId)
                        val items = profDao.getSettlementItems(st.id)
                        val txAllocs = ledgerDao.getTransactionAllocations(origTx.id)
                        val autoApproveAllocs = txAllocs
                            .filter { it.allocationKind == "REIMBURSEMENT_AUTO_APPROVAL" }
                            .associateBy { it.referenceId }
                        val custodyWalletIdFromJournal = ledgerDao.getJournalEntryByTransactionId(origTx.id)?.let { je ->
                            ledgerDao.getLinesByEntryId(je.id)
                                .firstOrNull { it.accountRole == AccountRole.CASH && it.credit > BigDecimal.ZERO && it.ownerId == compOwnerId }
                                ?.walletId
                        }

                        for (item in items) {
                            if (item.expenseSplitId != null) {
                                val sp = profDao.getExpenseSplitById(item.expenseSplitId)
                                    ?: throw AccountingException("تخصيص المصروف الشخصي المرتبط بالاسترداد غير موجود")
                                val autoApprovedAmt = autoApproveAllocs[sp.id]?.amount ?: BigDecimal.ZERO
                                val newReimb = safeSubtractMirror(sp.reimbursedAmount, item.settledAmount, "المسترد على التخصيص")
                                val newApproved = if (autoApprovedAmt > BigDecimal.ZERO) {
                                    safeSubtractMirror(sp.approvedAmount, autoApprovedAmt, "المعتمد تلقائياً عند الاسترداد")
                                } else sp.approvedAmount
                                profDao.updateExpenseFundingSplit(
                                    sp.copy(reimbursedAmount = newReimb, approvedAmount = newApproved)
                                )
                                if (autoApprovedAmt > BigDecimal.ZERO) {
                                    profDao.getCompanyExpenseById(sp.companyExpenseId)?.let { exp ->
                                        profDao.upsertCompanyExpense(
                                            exp.copy(approvedAmount = safeSubtractMirror(exp.approvedAmount, autoApprovedAmt, "المعتمد على المصروف"))
                                        )
                                    }
                                }
                            }
                            if (item.advanceId != null) {
                                val adv = profDao.getAdvanceById(item.advanceId)
                                    ?: throw AccountingException("السلفة المرتبطة بالاسترداد غير موجودة")
                                profDao.upsertAdvance(
                                    adv.copy(returnedAmount = safeSubtractMirror(adv.returnedAmount, item.settledAmount, "المسترد من السلفة"))
                                )
                                val wId = custodyWalletIdFromJournal ?: adv.walletId
                                postingService.creditCustodyWalletAllocation(
                                    companyId = st.companyId,
                                    ownerId = compOwnerId,
                                    walletId = wId,
                                    sourceType = FundingSourceType.COMPANY_ADVANCE,
                                    sourceRecordId = adv.id,
                                    currencyCode = st.currencyCode,
                                    delta = item.settledAmount
                                )
                            }
                            if (item.collectionId != null) {
                                val col = profDao.getCollectionById(item.collectionId)
                                    ?: throw AccountingException("عملية القبض المرتبطة بالاسترداد غير موجودة")
                                profDao.upsertCollection(
                                    col.copy(handedOverAmount = safeSubtractMirror(col.handedOverAmount, item.settledAmount, "المسترد من المقبوضات"))
                                )
                                val wId = custodyWalletIdFromJournal ?: col.walletId
                                postingService.creditCustodyWalletAllocation(
                                    companyId = st.companyId,
                                    ownerId = compOwnerId,
                                    walletId = wId,
                                    sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                    sourceRecordId = col.id,
                                    currencyCode = st.currencyCode,
                                    delta = item.settledAmount
                                )
                            }
                        }
                        // FIX 28: Use @Update instead of OnConflictStrategy.REPLACE
                        profDao.updateSettlement(
                            st.copy(isReversed = true, reversedAtEpochMs = System.currentTimeMillis())
                        )
                    }
                }
            }

            TransactionType.CUSTOMER_REFUND -> {
                val allocs = ledgerDao.getTransactionAllocations(origTx.id)
                    .filter { it.allocationKind == TransactionAllocationFactory.KIND_CUSTOMER_REFUND }
                val sumRefundAllocs = allocs.fold(BigDecimal.ZERO) { a, al -> a.add(al.amount) }
                if (allocs.isEmpty() || sumRefundAllocs.compareTo(origTx.amount) != 0) {
                    throw blockingConflict(
                        id = "refund_alloc_missing_${origTx.id}",
                        conflictType = "MISSING_REFUND_ALLOCATION",
                        tableName = "financial_transactions",
                        recordId = origTx.id,
                        relatedId = origTx.companyId,
                        descriptionAr = "تخصيص رد الزبون غير موجود أو ناقص للحركة (${origTx.documentNumber}) — تعذر إثبات المحفظة المصروف منها",
                        userMessage = "تعذر عكس رد الزبون لعدم توفر سجل التخصيص الكامل والمثبت للمحفظة — تم تسجيل تعارض للمراجعة"
                    )
                }
                for (alloc in allocs) {
                    val err = TransactionAllocationFactory.validateAllocation(alloc)
                    val refundWalletId = alloc.walletId
                    val colId = alloc.collectionId
                    if (err != null || refundWalletId.isNullOrBlank() || colId.isNullOrBlank()) {
                        throw blockingConflict(
                            id = "refund_alloc_invalid_${alloc.id}",
                            conflictType = "INVALID_REFUND_ALLOCATION",
                            tableName = "transaction_allocations",
                            recordId = alloc.id,
                            relatedId = origTx.id,
                            descriptionAr = err ?: "سجل تخصيص رد الزبون (${alloc.id}) يفتقد المحفظة أو المقبوض الفعلي",
                            userMessage = "تعذر عكس رد الزبون لعدم إثبات المحفظة التي رُدّت منها الأموال"
                        )
                    }
                    val col = profDao.getCollectionById(colId) ?: throw AccountingException("عملية القبض الأصلية غير موجودة")
                    if (alloc.companyId != col.companyId) {
                        throw AccountingException("تضارب معرف الشركة في تخصيص رد الزبون")
                    }
                    profDao.upsertCollection(
                        col.copy(refundedAmount = safeSubtractMirror(col.refundedAmount, alloc.amount, "المردود للزبون"))
                    )
                    val compOwnerId = ownerIdForCompany(col.companyId)
                    postingService.creditCustodyWalletAllocation(
                        companyId = col.companyId,
                        ownerId = compOwnerId,
                        walletId = refundWalletId,
                        sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                        sourceRecordId = col.id,
                        currencyCode = col.currencyCode,
                        delta = alloc.amount
                    )
                }
            }

            TransactionType.SALARY, TransactionType.BONUS -> {
                val origEntry = ledgerDao.getJournalEntryByTransactionId(origTx.id)
                val origLines = origEntry?.let { ledgerDao.getLinesByEntryId(it.id) }.orEmpty()
                val custodyCashCredits = origLines.filter {
                    it.accountRole == AccountRole.CASH &&
                        it.credit > BigDecimal.ZERO &&
                        it.ownerId != PERSONAL_OWNER_ID
                }
                val custodyCreditTotal = custodyCashCredits.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.credit) }
                val custodyWalletIdsInJournal = custodyCashCredits.mapNotNull { it.walletId }.toSet()

                val allocs = ledgerDao.getTransactionAllocations(origTx.id)
                    .filter { it.allocationKind == TransactionAllocationFactory.KIND_CUSTODY_SALARY }

                if (custodyCreditTotal > BigDecimal.ZERO) {
                    val allocSum = allocs.fold(BigDecimal.ZERO) { acc, a -> acc.add(a.amount) }
                    if (allocs.isEmpty() || allocSum.compareTo(custodyCreditTotal) != 0) {
                        throw blockingConflict(
                            id = "salary_custody_missing_${origTx.id}",
                            conflictType = "MISSING_SALARY_CUSTODY_ALLOCATION",
                            tableName = "financial_transactions",
                            recordId = origTx.id,
                            relatedId = origTx.companyId,
                            descriptionAr = "تعذر عكس راتب/مكافأة ممول من عهدة الشركة (${origTx.documentNumber}) لعدم توفر سجل تخصيص دقيق (${allocSum} مقابل ${custodyCreditTotal}) — لم يتم التخمين بـ FIFO",
                            userMessage = "تعذر عكس الراتب الممول من عهدة الشركة لأن سجل تخصيص مصدر العهدة غير مكتمل أو مفقود. تم تسجيل تعارض للمراجعة بدلاً من التخمين."
                        )
                    }
                }

                // FIX 15: Pre-validate EVERY custody salary allocation strictly (NO `alloc.walletId ?: adv.walletId` guessing!)
                for (alloc in allocs) {
                    val err = TransactionAllocationFactory.validateAllocation(alloc)
                    val provenWalletId = alloc.walletId?.takeIf { it.isNotBlank() }
                    val walletMatchesJournal = provenWalletId != null &&
                        (custodyWalletIdsInJournal.isEmpty() || provenWalletId in custodyWalletIdsInJournal)
                    if (err != null || !walletMatchesJournal) {
                        throw blockingConflict(
                            id = "salary_wallet_unproven_${alloc.id}",
                            conflictType = "UNPROVEN_SALARY_WALLET_ALLOCATION",
                            tableName = "transaction_allocations",
                            recordId = alloc.id,
                            relatedId = origTx.id,
                            descriptionAr = err ?: "تخصيص راتب العهدة (${alloc.id}) يفتقد محفظة صرف مثبتة تطابق القيد الأصلي — يمنع التخمين بمحفظة استلام السلفة",
                            userMessage = "تعذر عكس الراتب الممول من العهدة لعدم إثبات محفظة الصرف الفعلية"
                        )
                    }
                }

                for (alloc in allocs) {
                    val provenWalletId = alloc.walletId!!
                    if (alloc.advanceId != null) {
                        val adv = profDao.getAdvanceById(alloc.advanceId)
                            ?: throw AccountingException("السلفة المرتبطة بصرف الراتب غير موجودة")
                        profDao.upsertAdvance(
                            adv.copy(returnedAmount = safeSubtractMirror(adv.returnedAmount, alloc.amount, "المصروف كراتب من السلفة"))
                        )
                        val compOwnerId = ownerIdForCompany(adv.companyId)
                        postingService.creditCustodyWalletAllocation(
                            companyId = adv.companyId,
                            ownerId = compOwnerId,
                            walletId = provenWalletId,
                            sourceType = FundingSourceType.COMPANY_ADVANCE,
                            sourceRecordId = adv.id,
                            currencyCode = adv.currencyCode,
                            delta = alloc.amount
                        )
                    }
                    if (alloc.collectionId != null) {
                        val col = profDao.getCollectionById(alloc.collectionId)
                            ?: throw AccountingException("عملية القبض المرتبطة بصرف الراتب غير موجودة")
                        profDao.upsertCollection(
                            col.copy(handedOverAmount = safeSubtractMirror(col.handedOverAmount, alloc.amount, "المصروف كراتب من المقبوضات"))
                        )
                        val compOwnerId = ownerIdForCompany(col.companyId)
                        postingService.creditCustodyWalletAllocation(
                            companyId = col.companyId,
                            ownerId = compOwnerId,
                            walletId = provenWalletId,
                            sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                            sourceRecordId = col.id,
                            currencyCode = col.currencyCode,
                            delta = alloc.amount
                        )
                    }
                }
            }

            TransactionType.GOLD_PURCHASE -> {
                val lot = personalDao.getGoldLotByTransactionId(origTx.id)
                    ?: throw AccountingException("سجل دفعة الذهب المرتبطة بهذه العملية غير موجود")
                val activeDisposals = personalDao.getActiveGoldDisposalsForLot(lot.id)
                if (activeDisposals.isNotEmpty() || lot.remainingGrossWeightGrams.compareTo(lot.originalGrossWeightGrams) != 0) {
                    throw AccountingException("لا يمكن عكس شراء دفعة ذهب تم بيع جزء أو كل منها — قم بعكس عمليات بيع الذهب التابعة لها أولاً")
                }
                personalDao.upsertGoldLot(lot.copy(isReversed = true))
            }

            TransactionType.GOLD_SALE -> {
                val disposals = personalDao.getGoldDisposalsByTransactionId(origTx.id)
                    .filter { !it.isReversed }
                if (disposals.isEmpty()) {
                    throw AccountingException("سجلات التصرف بالذهب المرتبطة بعملية البيع غير موجودة")
                }
                for (disp in disposals) {
                    val lot = personalDao.getGoldLotById(disp.goldLotId)
                        ?: throw AccountingException("دفعة الذهب الأصلية غير موجودة")
                    // FIX 08: Block reversal if legacy non-gold weight is flagged ambiguous
                    if (disp.hasAmbiguousLegacyWeight || lot.hasAmbiguousLegacyWeight ||
                        adminDao.countUnresolvedConflictsForRecord("gold_disposals", disp.id) > 0 ||
                        adminDao.countUnresolvedConflictsForRecord("gold_lots", lot.id) > 0
                    ) {
                        throw AccountingException(
                            "لا يمكن عكس بيع الذهب لوجود وزن غير ذهبي تاريخي غامض في الدفعة (${lot.label}) يتطلب تسوية ومراجعة أولاً"
                        )
                    }
                    val restoredGross = lot.remainingGrossWeightGrams.add(disp.soldGrossWeightGrams)
                    val restoredNonGold = lot.remainingNonGoldWeightGrams.add(disp.soldNonGoldWeightGrams)
                    val restoredBookCost = lot.remainingBookCost.add(disp.allocatedCostBasis)
                    if (restoredGross > lot.originalGrossWeightGrams) {
                        throw AccountingException("تعارض في وزن الذهب عند العكس: الوزن المسترجع ($restoredGross) يتجاوز الوزن الأصلي (${lot.originalGrossWeightGrams})")
                    }
                    if (restoredNonGold > lot.nonGoldWeightGrams) {
                        throw AccountingException("تعارض في الوزن غير الذهبي عند العكس: المسترجع ($restoredNonGold) يتجاوز الأصل (${lot.nonGoldWeightGrams})")
                    }
                    if (restoredBookCost > lot.totalAcquisitionCost) {
                        throw AccountingException("تعارض في التكلفة الدفترية للذهب عند العكس: المسترجع ($restoredBookCost) يتجاوز تكلفة الشراء (${lot.totalAcquisitionCost})")
                    }
                    personalDao.upsertGoldLot(
                        lot.copy(
                            remainingGrossWeightGrams = restoredGross,
                            remainingNonGoldWeightGrams = restoredNonGold,
                            remainingBookCost = restoredBookCost
                        )
                    )
                    personalDao.updateGoldDisposal(disp.copy(isReversed = true))
                }
            }

            TransactionType.LOAN_GIVEN, TransactionType.BORROWING -> {
                val debt = personalDao.getDebtByTransactionId(origTx.id)
                    ?: throw AccountingException("سجل الدين المرتبط بهذه الحركة غير موجود")
                val activePayments = personalDao.getActiveDebtPaymentsForDebt(debt.id)
                if (activePayments.isNotEmpty() || debt.paidAmount > BigDecimal.ZERO) {
                    throw AccountingException("لا يمكن عكس دين تم تسجيل دفعات سداد عليه — قم بعكس دفعات السداد التابعة له أولاً")
                }
                personalDao.upsertDebt(debt.copy(isReversed = true))
            }

            TransactionType.LOAN_RECEIVED_BACK, TransactionType.DEBT_REPAYMENT -> {
                val payment = personalDao.getDebtPaymentByTransactionId(origTx.id)
                    ?: throw AccountingException("سجل دفعة الدين المرتبطة بهذه الحركة غير موجود")
                if (!payment.isReversed) {
                    val debt = personalDao.getDebtById(payment.debtId)
                        ?: throw AccountingException("سجل الدين الأصلي المرتبط بالدفعة غير موجود")
                    val newPaid = safeSubtractMirror(debt.paidAmount, payment.principalPaid, "المسدد من الدين")
                    val newStatus = when {
                        newPaid.compareTo(BigDecimal.ZERO) == 0 -> DebtStatus.ACTIVE
                        newPaid >= debt.originalAmount -> DebtStatus.PAID
                        else -> DebtStatus.PARTIALLY_PAID
                    }
                    personalDao.upsertDebt(debt.copy(paidAmount = newPaid, status = newStatus))
                    personalDao.updateDebtPayment(payment.copy(isReversed = true))
                }
            }

            TransactionType.INTERCOMPANY_SETTLEMENT -> {
                val icSettlement = profDao.getIntercompanySettlementByTransactionId(origTx.id)
                    ?: throw AccountingException("سجل التسوية بين الشركات غير موجود")
                if (!icSettlement.isReversed) {
                    val financing = profDao.getIntercompanyFinancingById(icSettlement.financingId)
                        ?: throw AccountingException("سجل التمويل بين الشركات الأصلي غير موجود")

                    // FIX 17: Validate debtor & creditor allocations sum == settlement amount & fields complete BEFORE any update
                    val allocs = ledgerDao.getTransactionAllocations(origTx.id)
                    val debtorAllocs = allocs.filter { it.allocationKind == TransactionAllocationFactory.KIND_INTERCOMPANY_SETTLE_DEBTOR }
                    val creditorAllocs = allocs.filter { it.allocationKind == TransactionAllocationFactory.KIND_INTERCOMPANY_SETTLE_CREDITOR }
                    val debtorSum = debtorAllocs.fold(BigDecimal.ZERO) { a, al -> a.add(al.amount) }
                    val creditorSum = creditorAllocs.fold(BigDecimal.ZERO) { a, al -> a.add(al.amount) }

                    if (debtorAllocs.isEmpty() || debtorSum.compareTo(icSettlement.amount) != 0 ||
                        creditorAllocs.isEmpty() || creditorSum.compareTo(icSettlement.amount) != 0
                    ) {
                        throw blockingConflict(
                            id = "ic_settle_alloc_incomplete_${origTx.id}",
                            conflictType = "INCOMPLETE_INTERCOMPANY_SETTLEMENT_ALLOCATION",
                            tableName = "intercompany_settlements",
                            recordId = icSettlement.id,
                            relatedId = origTx.id,
                            descriptionAr = "تخصيصات تسوية الشركات غير مكتملة: المدين=$debtorSum، الدائن=$creditorSum، مبلغ التسوية=${icSettlement.amount}",
                            userMessage = "تعذر عكس التسوية بين الشركات لأن تخصيصات المدين أو الدائن ناقصة أو غير مطابقة لمبلغ التسوية"
                        )
                    }
                    for (alloc in debtorAllocs) {
                        val err = TransactionAllocationFactory.validateAllocation(alloc)
                        if (err != null || alloc.companyId != financing.borrowerCompanyId ||
                            alloc.walletId != icSettlement.debtorWalletId ||
                            alloc.sourceType != icSettlement.debtorSourceType
                        ) {
                            throw blockingConflict(
                                id = "ic_settle_debtor_invalid_${alloc.id}",
                                conflictType = "INVALID_INTERCOMPANY_SETTLEMENT_ALLOCATION",
                                tableName = "transaction_allocations",
                                recordId = alloc.id,
                                relatedId = origTx.id,
                                descriptionAr = err ?: "تباين تخصيص الشركة المدينة (${alloc.id}) عن سجل التسوية بين الشركات",
                                userMessage = "تعذر عكس التسوية لعدم تطابق بيانات تخصيص الشركة المدينة"
                            )
                        }
                    }
                    for (alloc in creditorAllocs) {
                        val err = TransactionAllocationFactory.validateAllocation(alloc)
                        if (err != null || alloc.companyId != financing.lenderCompanyId ||
                            alloc.walletId != icSettlement.creditorWalletId ||
                            alloc.sourceType != icSettlement.creditorSourceType
                        ) {
                            throw blockingConflict(
                                id = "ic_settle_creditor_invalid_${alloc.id}",
                                conflictType = "INVALID_INTERCOMPANY_SETTLEMENT_ALLOCATION",
                                tableName = "transaction_allocations",
                                recordId = alloc.id,
                                relatedId = origTx.id,
                                descriptionAr = err ?: "تباين تخصيص الشركة الدائنة (${alloc.id}) عن سجل التسوية بين الشركات",
                                userMessage = "تعذر عكس التسوية لعدم تطابق بيانات تخصيص الشركة الدائنة"
                            )
                        }
                    }

                    val restoredSettled = safeSubtractMirror(financing.settledAmount, icSettlement.amount, "المسوّى بين الشركات")
                    profDao.upsertIntercompanyFinancing(financing.copy(settledAmount = restoredSettled))

                    for (alloc in debtorAllocs) {
                        val debtorOwnerId = financing.borrowerOwnerId
                        if (alloc.advanceId != null) {
                            val adv = profDao.getAdvanceById(alloc.advanceId)
                                ?: throw AccountingException("سلفة الشركة المدينة غير موجودة")
                            profDao.upsertAdvance(
                                adv.copy(returnedAmount = safeSubtractMirror(adv.returnedAmount, alloc.amount, "تسوية بين شركات من سلفة"))
                            )
                            postingService.creditCustodyWalletAllocation(
                                companyId = financing.borrowerCompanyId,
                                ownerId = debtorOwnerId,
                                walletId = icSettlement.debtorWalletId,
                                sourceType = FundingSourceType.COMPANY_ADVANCE,
                                sourceRecordId = adv.id,
                                currencyCode = icSettlement.currencyCode,
                                delta = alloc.amount
                            )
                        }
                        if (alloc.collectionId != null) {
                            val col = profDao.getCollectionById(alloc.collectionId)
                                ?: throw AccountingException("مقبوضات الشركة المدينة غير موجودة")
                            profDao.upsertCollection(
                                col.copy(handedOverAmount = safeSubtractMirror(col.handedOverAmount, alloc.amount, "تسوية بين شركات من مقبوضات"))
                            )
                            postingService.creditCustodyWalletAllocation(
                                companyId = financing.borrowerCompanyId,
                                ownerId = debtorOwnerId,
                                walletId = icSettlement.debtorWalletId,
                                sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                sourceRecordId = col.id,
                                currencyCode = icSettlement.currencyCode,
                                delta = alloc.amount
                            )
                        }
                    }
                    for (alloc in creditorAllocs) {
                        if (alloc.advanceId != null) {
                            val adv = profDao.getAdvanceById(alloc.advanceId)
                                ?: throw AccountingException("سلفة الشركة الدائنة غير موجودة")
                            postingService.debitCustodyWalletAllocation(
                                sourceType = FundingSourceType.COMPANY_ADVANCE,
                                sourceRecordId = adv.id,
                                walletId = icSettlement.creditorWalletId,
                                currencyCode = icSettlement.currencyCode,
                                delta = alloc.amount
                            )
                            profDao.upsertAdvance(
                                adv.copy(spentAmount = adv.spentAmount.add(alloc.amount))
                            )
                        }
                        if (alloc.collectionId != null) {
                            val col = profDao.getCollectionById(alloc.collectionId)
                                ?: throw AccountingException("مقبوضات الشركة الدائنة غير موجودة")
                            postingService.debitCustodyWalletAllocation(
                                sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                sourceRecordId = col.id,
                                walletId = icSettlement.creditorWalletId,
                                currencyCode = icSettlement.currencyCode,
                                delta = alloc.amount
                            )
                            profDao.upsertCollection(
                                col.copy(spentFromCollectionAmount = col.spentFromCollectionAmount.add(alloc.amount))
                            )
                        }
                    }
                    profDao.upsertIntercompanySettlement(icSettlement.copy(isReversed = true))
                }
            }

            TransactionType.WALLET_TRANSFER -> {
                // FIX 13: Verify whether original transfer moved company custody; never ignore missing custody allocations
                val origLines = ledgerDao.getPostedJournalLinesForTransaction(origTx.id)
                val custodyCashLines = origLines.filter {
                    it.accountRole == AccountRole.CASH &&
                        (it.fundingSourceType == FundingSourceType.COMPANY_ADVANCE ||
                            it.fundingSourceType == FundingSourceType.CUSTOMER_COLLECTION)
                }
                val custodyMoves = ledgerDao.getTransactionAllocations(origTx.id)
                    .filter { it.allocationKind == TransactionAllocationFactory.KIND_WALLET_TRANSFER_CUSTODY }

                if (custodyCashLines.isNotEmpty() || (origTx.ownerId != PERSONAL_OWNER_ID && origTx.companyId != null)) {
                    val sumMoves = custodyMoves.fold(BigDecimal.ZERO) { a, m -> a.add(m.amount) }
                    if (custodyMoves.isEmpty() || sumMoves.compareTo(origTx.amount) != 0) {
                        throw blockingConflict(
                            id = "wallet_transfer_custody_missing_${origTx.id}",
                            conflictType = "MISSING_WALLET_TRANSFER_CUSTODY_ALLOCATION",
                            tableName = "financial_transactions",
                            recordId = origTx.id,
                            relatedId = origTx.companyId,
                            descriptionAr = "حركة تحويل عهدة (${origTx.documentNumber}) تفتقد تخصيصات مصدر العهدة المطابقة للمبلغ ($sumMoves مقابل ${origTx.amount}) — تم منع العكس",
                            userMessage = "تعذر عكس تحويل العهدة لأن تخصيصات العهدة التاريخية ناقصة أو مفقودة — تم تسجيل تعارض للمراجعة"
                        )
                    }
                    val fromWallet = origTx.walletId
                        ?: throw AccountingException("معرّف المحفظة المصدر مفقود في حركة التحويل")
                    val toWallet = origTx.destinationWalletId
                        ?: throw AccountingException("معرّف المحفظة الهدف مفقود في حركة التحويل")
                    for (move in custodyMoves) {
                        val err = TransactionAllocationFactory.validateAllocation(move)
                        if (err != null || move.walletId != fromWallet || (move.referenceId != null && move.referenceId != toWallet)) {
                            throw blockingConflict(
                                id = "wallet_transfer_custody_invalid_${move.id}",
                                conflictType = "INVALID_WALLET_TRANSFER_CUSTODY_ALLOCATION",
                                tableName = "transaction_allocations",
                                recordId = move.id,
                                relatedId = origTx.id,
                                descriptionAr = err ?: "تباين محافظ تخصيص تحويل العهدة (${move.id}) عن حركة التحويل الأصلية",
                                userMessage = "تعذر عكس تحويل العهدة لعدم تطابق المحفظة المرسلة والمستلمة في التخصيص"
                            )
                        }
                    }
                    for (move in custodyMoves) {
                        val compId = move.companyId!!
                        val compOwnerId = ownerIdForCompany(compId)
                        val srcType = move.sourceType!!
                        val recId = (move.advanceId ?: move.collectionId)!!
                        val destWallet = move.referenceId ?: toWallet
                        postingService.debitCustodyWalletAllocation(
                            sourceType = srcType,
                            sourceRecordId = recId,
                            walletId = destWallet,
                            currencyCode = origTx.currencyCode,
                            delta = move.amount
                        )
                        postingService.creditCustodyWalletAllocation(
                            companyId = compId,
                            ownerId = compOwnerId,
                            walletId = fromWallet,
                            sourceType = srcType,
                            sourceRecordId = recId,
                            currencyCode = origTx.currencyCode,
                            delta = move.amount
                        )
                    }
                }
            }

            TransactionType.RECONCILIATION_ADJUSTMENT -> {
                // FIX 06: Restore all KIND_RECONCILIATION_CUSTODY allocations before marking ReconciliationEntity reversed
                val rec = closingDao.getReconciliationByAdjustmentTransactionId(origTx.id)
                val recCustodyAllocs = ledgerDao.getTransactionAllocations(origTx.id)
                    .filter { it.allocationKind == TransactionAllocationFactory.KIND_RECONCILIATION_CUSTODY }
                if (recCustodyAllocs.isNotEmpty()) {
                    val allocSum = recCustodyAllocs.fold(BigDecimal.ZERO) { acc, a -> acc.add(a.amount) }
                    if (allocSum.compareTo(origTx.amount) != 0) {
                        throw AccountingException("تعارض مجموع تخصيصات عجز الجرد ($allocSum) مع مبلغ قيد التسوية (${origTx.amount})")
                    }
                    for (alloc in recCustodyAllocs) {
                        val compId = alloc.companyId ?: throw AccountingException("تخصيص عجز جرد بلا معرف شركة (${alloc.id})")
                        val wId = alloc.walletId ?: throw AccountingException("تخصيص عجز جرد بلا معرف محفظة (${alloc.id})")
                        val srcType = alloc.sourceType ?: throw AccountingException("تخصيص عجز جرد بلا مصدر تمويل (${alloc.id})")
                        val compOwnerId = ownerIdForCompany(compId)
                        when (srcType) {
                            FundingSourceType.COMPANY_ADVANCE -> {
                                val advId = alloc.advanceId ?: throw AccountingException("تخصيص عجز سلفة بلا advanceId (${alloc.id})")
                                val adv = profDao.getAdvanceById(advId)
                                    ?: throw AccountingException("السلفة الأصلية ($advId) مفقودة عند عكس الجرد")
                                val restoredShortage = adv.reconciledShortageAmount.subtract(alloc.amount).max(BigDecimal.ZERO)
                                profDao.upsertAdvance(adv.copy(reconciledShortageAmount = restoredShortage))
                                postingService.creditCustodyWalletAllocation(
                                    companyId = compId,
                                    ownerId = compOwnerId,
                                    walletId = wId,
                                    sourceType = FundingSourceType.COMPANY_ADVANCE,
                                    sourceRecordId = advId,
                                    currencyCode = origTx.currencyCode,
                                    delta = alloc.amount
                                )
                            }
                            FundingSourceType.CUSTOMER_COLLECTION -> {
                                val colId = alloc.collectionId ?: throw AccountingException("تخصيص عجز مقبوضات بلا collectionId (${alloc.id})")
                                val col = profDao.getCollectionById(colId)
                                    ?: throw AccountingException("المقبوض الأصلي ($colId) مفقود عند عكس الجرد")
                                val restoredShortage = col.reconciledShortageAmount.subtract(alloc.amount).max(BigDecimal.ZERO)
                                profDao.upsertCollection(col.copy(reconciledShortageAmount = restoredShortage))
                                postingService.creditCustodyWalletAllocation(
                                    companyId = compId,
                                    ownerId = compOwnerId,
                                    walletId = wId,
                                    sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                                    sourceRecordId = colId,
                                    currencyCode = origTx.currencyCode,
                                    delta = alloc.amount
                                )
                            }
                            else -> throw AccountingException("مصدر تمويل غير مدعوم في عكس عجز الجرد: $srcType")
                        }
                    }
                }
                rec?.let {
                    if (!it.isReversed) {
                        closingDao.upsertReconciliation(
                            it.copy(
                                isReversed = true,
                                reversedAtEpochMs = now
                            )
                        )
                    }
                }
            }

            // Explicitly ledger-only transaction types with no separate operational mirror table
            TransactionType.PERSONAL_INCOME,
            TransactionType.PERSONAL_EXPENSE,
            TransactionType.FX_BUY,
            TransactionType.FX_SELL,
            TransactionType.SAVINGS_ALLOCATION,
            TransactionType.SAVINGS_RELEASE,
            TransactionType.SHARED_EXPENSE -> Unit
        }
    }
}

