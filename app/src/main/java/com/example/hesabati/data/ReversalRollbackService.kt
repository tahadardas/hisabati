package com.example.hesabati.data

import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.DebtStatus
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.data.LedgerPostingService.Companion.safeSubtractMirror
import java.math.BigDecimal

/**
 * Exhaustive Operational Mirror Rollback Service.
 * Ensures reversing ANY transaction type synchronizes all operational mirror tables
 * strictly and atomically with zero silent `.max(ZERO)` drift masking.
 */
internal class ReversalRollbackService(
    private val ledgerDao: LedgerDao,
    private val profDao: ProfessionalDao,
    private val personalDao: PersonalWealthDao
) {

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

                    for (sp in splits) {
                        when (sp.sourceType) {
                            FundingSourceType.COMPANY_ADVANCE -> {
                                if (sp.advanceId != null) {
                                    val adv = profDao.getAdvanceById(sp.advanceId)
                                        ?: throw AccountingException("السلفة المرتبطة بالمصروف غير موجودة")
                                    profDao.upsertAdvance(
                                        adv.copy(spentAmount = safeSubtractMirror(adv.spentAmount, sp.amount, "المصروف من السلفة"))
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
                                }
                            }
                            FundingSourceType.OTHER_COMPANY_EXCEPTION -> {
                                // Handled via intercompanyRows & transaction_allocations below
                            }
                            FundingSourceType.PERSONAL_CASH -> Unit
                        }
                    }

                    // Restore lender company custody mirrors & mark intercompany financings reversed
                    val txAllocs = ledgerDao.getTransactionAllocations(origTx.id)
                    for (alloc in txAllocs.filter { it.allocationKind == "INTERCOMPANY_LENDER" }) {
                        if (alloc.advanceId != null) {
                            val adv = profDao.getAdvanceById(alloc.advanceId)
                                ?: throw AccountingException("سلفة الشركة الممولة غير موجودة")
                            profDao.upsertAdvance(
                                adv.copy(spentAmount = safeSubtractMirror(adv.spentAmount, alloc.amount, "تمويل شركة أخرى من سلفة"))
                            )
                        }
                        if (alloc.collectionId != null) {
                            val col = profDao.getCollectionById(alloc.collectionId)
                                ?: throw AccountingException("مقبوضات الشركة الممولة غير موجودة")
                            profDao.upsertCollection(
                                col.copy(spentFromCollectionAmount = safeSubtractMirror(col.spentFromCollectionAmount, alloc.amount, "تمويل شركة أخرى من مقبوضات"))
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
                    val allocs = profDao.getHandoverAllocations(hnd.id)
                    for (alloc in allocs) {
                        if (alloc.collectionId != null) {
                            val col = profDao.getCollectionById(alloc.collectionId)
                                ?: throw AccountingException("عملية القبض المرتبطة بالتسليم غير موجودة")
                            profDao.upsertCollection(
                                col.copy(handedOverAmount = safeSubtractMirror(col.handedOverAmount, alloc.allocatedAmount, "المسلّم من المقبوضات"))
                            )
                        }
                        if (alloc.advanceId != null) {
                            val adv = profDao.getAdvanceById(alloc.advanceId)
                                ?: throw AccountingException("السلفة المرتبطة بالرد غير موجودة")
                            profDao.upsertAdvance(
                                adv.copy(returnedAmount = safeSubtractMirror(adv.returnedAmount, alloc.allocatedAmount, "المردود من السلفة"))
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
                        profDao.insertSettlement(st.copy(isReversed = true))
                    }
                }
            }

            TransactionType.REIMBURSEMENT -> {
                profDao.getSettlementByTransactionId(origTx.id)?.let { st ->
                    if (!st.isReversed) {
                        val items = profDao.getSettlementItems(st.id)
                        val autoApproveAllocs = ledgerDao.getTransactionAllocations(origTx.id)
                            .filter { it.allocationKind == "REIMBURSEMENT_AUTO_APPROVAL" }
                            .associateBy { it.referenceId }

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
                            }
                            if (item.collectionId != null) {
                                val col = profDao.getCollectionById(item.collectionId)
                                    ?: throw AccountingException("عملية القبض المرتبطة بالاسترداد غير موجودة")
                                profDao.upsertCollection(
                                    col.copy(handedOverAmount = safeSubtractMirror(col.handedOverAmount, item.settledAmount, "المسترد من المقبوضات"))
                                )
                            }
                        }
                        profDao.insertSettlement(st.copy(isReversed = true))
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
                }
            }

            TransactionType.SALARY, TransactionType.BONUS -> {
                val allocs = ledgerDao.getTransactionAllocations(origTx.id)
                    .filter { it.allocationKind == "CUSTODY_SALARY" }
                for (alloc in allocs) {
                    if (alloc.advanceId != null) {
                        val adv = profDao.getAdvanceById(alloc.advanceId)
                            ?: throw AccountingException("السلفة المرتبطة بصرف الراتب غير موجودة")
                        profDao.upsertAdvance(
                            adv.copy(returnedAmount = safeSubtractMirror(adv.returnedAmount, alloc.amount, "المصروف كراتب من السلفة"))
                        )
                    }
                    if (alloc.collectionId != null) {
                        val col = profDao.getCollectionById(alloc.collectionId)
                            ?: throw AccountingException("عملية القبض المرتبطة بصرف الراتب غير موجودة")
                        profDao.upsertCollection(
                            col.copy(handedOverAmount = safeSubtractMirror(col.handedOverAmount, alloc.amount, "المصروف كراتب من المقبوضات"))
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
                    val restoredGross = lot.remainingGrossWeightGrams.add(disp.soldGrossWeightGrams)
                    val restoredNonGold = lot.remainingNonGoldWeightGrams.add(disp.soldNonGoldWeightGrams)
                    val restoredBookCost = lot.remainingBookCost.add(disp.allocatedCostBasis)
                    if (restoredGross > lot.originalGrossWeightGrams) {
                        throw AccountingException("تعارض في وزن الذهب عند العكس: الوزن المسترجع ($restoredGross) يتجاوز الوزن الأصلي (${lot.originalGrossWeightGrams})")
                    }
                    personalDao.upsertGoldLot(
                        lot.copy(
                            remainingGrossWeightGrams = restoredGross,
                            remainingNonGoldWeightGrams = restoredNonGold.min(lot.nonGoldWeightGrams),
                            remainingBookCost = restoredBookCost.min(lot.totalAcquisitionCost)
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

                    // Restore debtor/creditor advance/collection allocations
                    val allocs = ledgerDao.getTransactionAllocations(origTx.id)
                    for (alloc in allocs) {
                        when (alloc.allocationKind) {
                            "INTERCOMPANY_SETTLE_DEBTOR" -> {
                                if (alloc.advanceId != null) {
                                    val adv = profDao.getAdvanceById(alloc.advanceId)
                                        ?: throw AccountingException("سلفة الشركة المدينة غير موجودة")
                                    profDao.upsertAdvance(
                                        adv.copy(returnedAmount = safeSubtractMirror(adv.returnedAmount, alloc.amount, "تسوية بين شركات من سلفة"))
                                    )
                                }
                                if (alloc.collectionId != null) {
                                    val col = profDao.getCollectionById(alloc.collectionId)
                                        ?: throw AccountingException("مقبوضات الشركة المدينة غير موجودة")
                                    profDao.upsertCollection(
                                        col.copy(handedOverAmount = safeSubtractMirror(col.handedOverAmount, alloc.amount, "تسوية بين شركات من مقبوضات"))
                                    )
                                }
                            }
                            "INTERCOMPANY_SETTLE_CREDITOR" -> {
                                if (alloc.advanceId != null) {
                                    val adv = profDao.getAdvanceById(alloc.advanceId)
                                        ?: throw AccountingException("سلفة الشركة الدائنة غير موجودة")
                                    profDao.upsertAdvance(
                                        adv.copy(spentAmount = adv.spentAmount.add(alloc.amount))
                                    )
                                }
                                if (alloc.collectionId != null) {
                                    val col = profDao.getCollectionById(alloc.collectionId)
                                        ?: throw AccountingException("مقبوضات الشركة الدائنة غير موجودة")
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

            // Explicitly ledger-only transaction types with no separate operational mirror table
            TransactionType.PERSONAL_INCOME,
            TransactionType.PERSONAL_EXPENSE,
            TransactionType.WALLET_TRANSFER,
            TransactionType.FX_BUY,
            TransactionType.FX_SELL,
            TransactionType.RECONCILIATION_ADJUSTMENT,
            TransactionType.SAVINGS_ALLOCATION,
            TransactionType.SAVINGS_RELEASE,
            TransactionType.SHARED_EXPENSE -> Unit
        }
    }
}
