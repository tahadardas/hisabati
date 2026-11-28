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
    private val postingService: LedgerPostingService
) {

    private suspend fun ownerIdForCompany(companyId: String): String =
        adminDao.getCompanyById(companyId)?.ownerId
            ?: throw AccountingException("الشركة المرتبطة بالحركة ($companyId) غير موجودة")

    suspend fun rollbackOperationalMirrors(origTx: FinancialTransactionEntity) {
        when (origTx.transactionType) {
            TransactionType.REVERSAL ->
                throw AccountingException("لا يمكن عكس قيد عكسي")

            TransactionType.YEAR_CLOSING ->
                throw AccountingException("يمنع عكس قيد إغلاق السنة المالية")

            TransactionType.COMPANY_ADVANCE, TransactionType.OPENING_BALANCE -> {
                profDao.getAdvanceByTransactionId(origTx.id)?.let { adv ->
                    if (adv.spentAmount > BigDecimal.ZERO || adv.approvedAmount > BigDecimal.ZERO || adv.returnedAmount > BigDecimal.ZERO) {
                        throw AccountingException("لا يمكن عكس أو تعديل سلفة تم الصرف أو التسوية أو الرد منها — قم بعكس الحركات التابعة لها أولاً")
                    }
                    // Verify custody wallet allocations have not been transferred out to another wallet (FIX 22)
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
                    profDao.deleteAdvanceById(adv.id)
                }
            }

            TransactionType.CUSTOMER_COLLECTION -> {
                profDao.getCollectionByTransactionId(origTx.id)?.let { col ->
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
                    profDao.deleteCollectionById(col.id)
                }
            }

            TransactionType.COMPANY_EXPENSE, TransactionType.PERSONAL_FUNDED_EXPENSE -> {
                profDao.getCompanyExpenseByTransactionId(origTx.id)?.let { exp ->
                    val splits = profDao.getSplitsForExpense(exp.id)
                    if (exp.approvedAmount > BigDecimal.ZERO || exp.rejectedAmount > BigDecimal.ZERO ||
                        splits.any { it.approvedAmount > BigDecimal.ZERO || it.reimbursedAmount > BigDecimal.ZERO || it.rejectedAmount > BigDecimal.ZERO }
                    ) {
                        throw AccountingException("لا يمكن عكس أو تعديل مصروف تم اعتماده أو استرداده — قم بعكس التسوية أو الاسترداد أولاً")
                    }

                    // Check intercompany financings tied to this expense
                    val intercompanyRows = profDao.getIntercompanyFinancingsByTransactionId(origTx.id)
                        .filter { !it.isReversed }
                    if (intercompanyRows.any { it.settledAmount > BigDecimal.ZERO || it.approvedAmount > BigDecimal.ZERO }) {
                        throw AccountingException("لا يمكن عكس مصروف ممول من شركة أخرى بعد اعتماده أو تسويته — اعكس التسوية بين الشركات أولاً")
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

                    // Restore lender company custody mirrors & wallet allocations, and mark intercompany financings reversed
                    val txAllocs = ledgerDao.getTransactionAllocations(origTx.id)
                    for (alloc in txAllocs.filter { it.allocationKind == "INTERCOMPANY_LENDER" }) {
                        val lenderCompId = alloc.companyId
                            ?: throw AccountingException("معرف الشركة الممولة مفقود في سجل التمويل بين الشركات")
                        val lenderOwnerId = ownerIdForCompany(lenderCompId)
                        val lenderWalletId = alloc.walletId
                            ?: throw AccountingException("معرف محفظة الشركة الممولة مفقود في سجل التمويل بين الشركات")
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

                    profDao.deleteCompanyExpenseById(exp.id)
                }
            }

            TransactionType.CASH_HANDOVER, TransactionType.ADVANCE_RETURN -> {
                profDao.getHandoverByTransactionId(origTx.id)?.let { hnd ->
                    val compOwnerId = ownerIdForCompany(hnd.companyId)
                    val allocs = profDao.getHandoverAllocations(hnd.id)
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
                    profDao.deleteHandoverById(hnd.id)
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
                    .filter { it.allocationKind == "CUSTOMER_REFUND" }
                if (allocs.isEmpty()) {
                    throw AccountingException("تعذر العثور على رابط عملية القبض الأصلية لعكس رد الزبون — البيانات التاريخية تفتقر للرابط المرجعي")
                }
                for (alloc in allocs) {
                    val colId = alloc.collectionId ?: throw AccountingException("معرّف القبض مفقود في سجل الرد")
                    val col = profDao.getCollectionById(colId) ?: throw AccountingException("عملية القبض الأصلية غير موجودة")
                    profDao.upsertCollection(
                        col.copy(refundedAmount = safeSubtractMirror(col.refundedAmount, alloc.amount, "المردود للزبون"))
                    )
                    val compOwnerId = ownerIdForCompany(col.companyId)
                    postingService.creditCustodyWalletAllocation(
                        companyId = col.companyId,
                        ownerId = compOwnerId,
                        walletId = alloc.walletId ?: col.walletId,
                        sourceType = FundingSourceType.CUSTOMER_COLLECTION,
                        sourceRecordId = col.id,
                        currencyCode = col.currencyCode,
                        delta = alloc.amount
                    )
                }
            }

            TransactionType.SALARY, TransactionType.BONUS -> {
                // FIX 27: Inspect original journal lines to verify whether this salary was custody-funded
                val origEntry = ledgerDao.getJournalEntryByTransactionId(origTx.id)
                val origLines = origEntry?.let { ledgerDao.getLinesByEntryId(it.id) }.orEmpty()
                val custodyCashCredits = origLines.filter {
                    it.accountRole == AccountRole.CASH &&
                        it.credit > BigDecimal.ZERO &&
                        it.ownerId != PERSONAL_OWNER_ID
                }
                val custodyCreditTotal = custodyCashCredits.fold(BigDecimal.ZERO) { acc, l -> acc.add(l.credit) }

                val allocs = ledgerDao.getTransactionAllocations(origTx.id)
                    .filter { it.allocationKind == "CUSTODY_SALARY" }

                if (custodyCreditTotal > BigDecimal.ZERO) {
                    val allocSum = allocs.fold(BigDecimal.ZERO) { acc, a -> acc.add(a.amount) }
                    if (allocs.isEmpty() || allocSum.compareTo(custodyCreditTotal) != 0) {
                        val conflict = IntegrityConflictEntity(
                            id = "salary_custody_missing_${origTx.id}",
                            conflictType = "MISSING_SALARY_CUSTODY_ALLOCATION",
                            tableName = "financial_transactions",
                            recordId = origTx.id,
                            relatedId = origTx.companyId,
                            descriptionAr = "تعذر عكس راتب/مكافأة ممول من عهدة الشركة (${origTx.documentNumber}) لعدم توفر سجل تخصيص دقيق (${allocSum} مقابل ${custodyCreditTotal}) — لم يتم التخمين بـ FIFO"
                        )
                        throw IntegrityConflictBlockingException(
                            conflict = conflict,
                            message = "تعذر عكس الراتب الممول من عهدة الشركة لأن سجل تخصيص مصدر العهدة غير مكتمل أو مفقود (حركة تاريخية قبل التحديث). تم تسجيل تعارض للمراجعة بدلاً من التخمين."
                        )
                    }
                }

                for (alloc in allocs) {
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
                            walletId = alloc.walletId ?: adv.walletId,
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
                            walletId = alloc.walletId ?: col.walletId,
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
                    val restoredSettled = safeSubtractMirror(financing.settledAmount, icSettlement.amount, "المسوّى بين الشركات")
                    profDao.upsertIntercompanyFinancing(financing.copy(settledAmount = restoredSettled))

                    // Restore debtor/creditor advance/collection allocations AND custody wallet allocations (FIX 22 & 23)
                    val allocs = ledgerDao.getTransactionAllocations(origTx.id)
                    for (alloc in allocs) {
                        when (alloc.allocationKind) {
                            "INTERCOMPANY_SETTLE_DEBTOR" -> {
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
                            "INTERCOMPANY_SETTLE_CREDITOR" -> {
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
                        }
                    }
                    profDao.upsertIntercompanySettlement(icSettlement.copy(isReversed = true))
                }
            }

            TransactionType.WALLET_TRANSFER -> {
                // FIX 22: Reverse exact custody wallet allocation movement when reversing a company custody wallet transfer
                val custodyMoves = ledgerDao.getTransactionAllocations(origTx.id)
                    .filter { it.allocationKind == "WALLET_TRANSFER_CUSTODY" }
                if (custodyMoves.isNotEmpty()) {
                    val fromWallet = origTx.walletId
                        ?: throw AccountingException("معرّف المحفظة المصدر مفقود في حركة التحويل")
                    val toWallet = origTx.destinationWalletId
                        ?: throw AccountingException("معرّف المحفظة الهدف مفقود في حركة التحويل")
                    for (move in custodyMoves) {
                        val compId = move.companyId
                            ?: throw AccountingException("معرّف الشركة مفقود في سجل تحويل العهدة")
                        val compOwnerId = ownerIdForCompany(compId)
                        val srcType = move.sourceType
                            ?: throw AccountingException("نوع مصدر العهدة مفقود في سجل تحويل العهدة")
                        val recId = move.advanceId ?: move.collectionId
                            ?: throw AccountingException("معرّف سجل العهدة مفقود في سجل تحويل العهدة")
                        postingService.debitCustodyWalletAllocation(
                            sourceType = srcType,
                            sourceRecordId = recId,
                            walletId = toWallet,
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

            // Explicitly ledger-only transaction types with no separate operational mirror table
            TransactionType.PERSONAL_INCOME,
            TransactionType.PERSONAL_EXPENSE,
            TransactionType.FX_BUY,
            TransactionType.FX_SELL,
            TransactionType.RECONCILIATION_ADJUSTMENT,
            TransactionType.SAVINGS_ALLOCATION,
            TransactionType.SAVINGS_RELEASE,
            TransactionType.SHARED_EXPENSE -> Unit
        }
    }
}

