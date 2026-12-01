package com.example.hesabati.core.accounting

import com.example.hesabati.core.database.JournalLineBalanceProjection
import com.example.hesabati.core.database.JournalLineEntity
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.NormalBalance
import com.example.hesabati.core.reporting.ReportingEngine
import java.math.BigDecimal

/**
 * V3 FIX 38: Single-pass O(N) HashMap ledger balance index backed exclusively by [BigDecimal].
 * Eliminates repeated full scans of `journal_lines` per company, wallet, and account.
 */
class LedgerBalanceIndex private constructor(
    val balanceByOwnerCurrencyAccount: Map<OwnerCurrencyAccountKey, BigDecimal>,
    val balanceByWalletOwnerSourceCurrency: Map<WalletOwnerSourceCurrencyKey, BigDecimal>,
    val balanceByWalletOwnerCurrency: Map<WalletOwnerCurrencyKey, BigDecimal>,
    val balanceByWalletCurrency: Map<WalletCurrencyKey, BigDecimal>,
    val balanceByOwnerSourceCurrency: Map<OwnerSourceCurrencyKey, BigDecimal>,
    val walletOwnerSlicesByWallet: Map<String, List<WalletOwnerCurrencySlice>>,
    val functionalTrialBalanceIndex: Map<FunctionalTrialKey, DebitCreditPair>,
    val originalCurrencyBalanceIndex: Map<OriginalCurrencyKey, DebitCreditPair>,
    val isFunctionalTrialBalanceBalanced: Boolean
) {

    data class OwnerCurrencyAccountKey(
        val ownerId: String,
        val currencyCode: String,
        val accountRole: AccountRole
    )

    data class WalletOwnerSourceCurrencyKey(
        val walletId: String,
        val ownerId: String,
        val sourceType: FundingSourceType,
        val currencyCode: String
    )

    data class WalletOwnerCurrencyKey(
        val walletId: String,
        val ownerId: String,
        val currencyCode: String
    )

    data class WalletCurrencyKey(
        val walletId: String,
        val currencyCode: String
    )

    data class OwnerSourceCurrencyKey(
        val ownerId: String,
        val sourceType: FundingSourceType,
        val currencyCode: String
    )

    data class FunctionalTrialKey(
        val accountRole: AccountRole,
        val ownerId: String,
        val functionalCurrencyCode: String
    )

    data class OriginalCurrencyKey(
        val accountRole: AccountRole,
        val ownerId: String,
        val currencyCode: String
    )

    data class DebitCreditPair(
        val debit: BigDecimal,
        val credit: BigDecimal
    ) {
        fun add(d: BigDecimal, c: BigDecimal): DebitCreditPair =
            DebitCreditPair(debit.add(d), credit.add(c))
    }

    data class WalletOwnerCurrencySlice(
        val ownerId: String,
        val currencyCode: String,
        val netBalance: BigDecimal
    )

    fun getAccountBalance(role: AccountRole, ownerId: String, currencyCode: String): BigDecimal =
        balanceByOwnerCurrencyAccount[OwnerCurrencyAccountKey(ownerId, currencyCode.uppercase(), role)]
            ?: BigDecimal.ZERO

    fun getWalletSourceBalance(
        walletId: String,
        ownerId: String,
        sourceType: FundingSourceType,
        currencyCode: String
    ): BigDecimal =
        balanceByWalletOwnerSourceCurrency[
            WalletOwnerSourceCurrencyKey(walletId, ownerId, sourceType, currencyCode.uppercase())
        ] ?: BigDecimal.ZERO

    fun getWalletOwnerBalance(walletId: String, ownerId: String, currencyCode: String): BigDecimal =
        balanceByWalletOwnerCurrency[WalletOwnerCurrencyKey(walletId, ownerId, currencyCode.uppercase())]
            ?: BigDecimal.ZERO

    fun getWalletTotalBalance(walletId: String, currencyCode: String): BigDecimal =
        balanceByWalletCurrency[WalletCurrencyKey(walletId, currencyCode.uppercase())]
            ?: BigDecimal.ZERO

    fun getOwnerSourceBalance(
        ownerId: String,
        sourceType: FundingSourceType,
        currencyCode: String
    ): BigDecimal =
        balanceByOwnerSourceCurrency[OwnerSourceCurrencyKey(ownerId, sourceType, currencyCode.uppercase())]
            ?: BigDecimal.ZERO

    fun buildFunctionalTrialBalance(ownerNamesById: Map<String, String>): List<ReportingEngine.FunctionalTrialBalanceRow> {
        return functionalTrialBalanceIndex.entries
            .map { (k, pair) ->
                ReportingEngine.FunctionalTrialBalanceRow(
                    accountRole = k.accountRole,
                    ownerName = ownerNamesById[k.ownerId] ?: k.ownerId,
                    functionalCurrencyCode = k.functionalCurrencyCode,
                    totalFunctionalDebit = pair.debit,
                    totalFunctionalCredit = pair.credit
                )
            }
            .sortedWith(compareBy({ it.functionalCurrencyCode }, { it.accountRole.codePrefix }))
    }

    fun buildOriginalCurrencyBalances(ownerNamesById: Map<String, String>): List<ReportingEngine.OriginalCurrencyBalanceRow> {
        return originalCurrencyBalanceIndex.entries
            .map { (k, pair) ->
                ReportingEngine.OriginalCurrencyBalanceRow(
                    accountRole = k.accountRole,
                    ownerName = ownerNamesById[k.ownerId] ?: k.ownerId,
                    currencyCode = k.currencyCode,
                    totalDebit = pair.debit,
                    totalCredit = pair.credit
                )
            }
            .sortedWith(compareBy({ it.currencyCode }, { it.accountRole.codePrefix }))
    }

    companion object {
        val EMPTY = buildFromProjections(emptyList())

        fun buildFromEntities(lines: List<JournalLineEntity>): LedgerBalanceIndex {
            val projections = lines.map {
                JournalLineBalanceProjection(
                    journalEntryId = it.journalEntryId,
                    accountRole = it.accountRole,
                    ownerId = it.ownerId,
                    walletId = it.walletId,
                    fundingSourceType = it.fundingSourceType,
                    currencyCode = it.currencyCode,
                    debit = it.debit,
                    credit = it.credit,
                    functionalCurrencyCode = it.functionalCurrencyCode,
                    functionalDebit = it.functionalDebit,
                    functionalCredit = it.functionalCredit
                )
            }
            return buildFromProjections(projections)
        }

        fun buildFromDrafts(lines: List<JournalLineDraft>): LedgerBalanceIndex {
            val projections = lines.map {
                JournalLineBalanceProjection(
                    journalEntryId = "",
                    accountRole = it.accountRole,
                    ownerId = it.ownerId,
                    walletId = it.walletId,
                    fundingSourceType = it.fundingSourceType,
                    currencyCode = it.currencyCode,
                    debit = it.debit,
                    credit = it.credit,
                    functionalCurrencyCode = it.functionalCurrencyCode,
                    functionalDebit = it.functionalDebit,
                    functionalCredit = it.functionalCredit
                )
            }
            return buildFromProjections(projections)
        }

        /**
         * Builds EVERY account, wallet, source, functional trial balance, and original-currency map
         * in a single O(N) pass over [lines] using BigDecimal only.
         */
        fun buildFromProjections(lines: List<JournalLineBalanceProjection>): LedgerBalanceIndex {
            val ownerAccountDrCr = HashMap<OwnerCurrencyAccountKey, DebitCreditPair>(lines.size / 2 + 16)
            val walletOwnerSource = HashMap<WalletOwnerSourceCurrencyKey, BigDecimal>(lines.size / 4 + 16)
            val walletOwner = HashMap<WalletOwnerCurrencyKey, BigDecimal>(lines.size / 4 + 16)
            val walletTotal = HashMap<WalletCurrencyKey, BigDecimal>(32)
            val ownerSource = HashMap<OwnerSourceCurrencyKey, BigDecimal>(32)
            val funcTrial = HashMap<FunctionalTrialKey, DebitCreditPair>(64)
            val origBal = HashMap<OriginalCurrencyKey, DebitCreditPair>(64)
            val funcBalanceSums = HashMap<String, DebitCreditPair>(8)

            for (l in lines) {
                val origCur = l.currencyCode.uppercase()
                val funcCur = l.functionalCurrencyCode.uppercase()
                val drMinusCr = l.debit.subtract(l.credit)

                val ocaKey = OwnerCurrencyAccountKey(l.ownerId, origCur, l.accountRole)
                val prevOca = ownerAccountDrCr[ocaKey]
                ownerAccountDrCr[ocaKey] = if (prevOca == null) {
                    DebitCreditPair(l.debit, l.credit)
                } else {
                    prevOca.add(l.debit, l.credit)
                }

                if (l.accountRole == AccountRole.CASH && l.walletId != null) {
                    val wKey = WalletCurrencyKey(l.walletId, origCur)
                    walletTotal[wKey] = (walletTotal[wKey] ?: BigDecimal.ZERO).add(drMinusCr)

                    val woKey = WalletOwnerCurrencyKey(l.walletId, l.ownerId, origCur)
                    walletOwner[woKey] = (walletOwner[woKey] ?: BigDecimal.ZERO).add(drMinusCr)

                    if (l.fundingSourceType != null) {
                        val wosKey = WalletOwnerSourceCurrencyKey(l.walletId, l.ownerId, l.fundingSourceType, origCur)
                        walletOwnerSource[wosKey] = (walletOwnerSource[wosKey] ?: BigDecimal.ZERO).add(drMinusCr)

                        val osKey = OwnerSourceCurrencyKey(l.ownerId, l.fundingSourceType, origCur)
                        ownerSource[osKey] = (ownerSource[osKey] ?: BigDecimal.ZERO).add(drMinusCr)
                    }
                } else if (l.accountRole == AccountRole.CASH && l.fundingSourceType != null) {
                    val osKey = OwnerSourceCurrencyKey(l.ownerId, l.fundingSourceType, origCur)
                    ownerSource[osKey] = (ownerSource[osKey] ?: BigDecimal.ZERO).add(drMinusCr)
                }

                val ftKey = FunctionalTrialKey(l.accountRole, l.ownerId, funcCur)
                val prevFt = funcTrial[ftKey]
                funcTrial[ftKey] = if (prevFt == null) {
                    DebitCreditPair(l.functionalDebit, l.functionalCredit)
                } else {
                    prevFt.add(l.functionalDebit, l.functionalCredit)
                }

                val obKey = OriginalCurrencyKey(l.accountRole, l.ownerId, origCur)
                val prevOb = origBal[obKey]
                origBal[obKey] = if (prevOb == null) {
                    DebitCreditPair(l.debit, l.credit)
                } else {
                    prevOb.add(l.debit, l.credit)
                }

                val prevFuncSum = funcBalanceSums[funcCur]
                funcBalanceSums[funcCur] = if (prevFuncSum == null) {
                    DebitCreditPair(l.functionalDebit, l.functionalCredit)
                } else {
                    prevFuncSum.add(l.functionalDebit, l.functionalCredit)
                }
            }

            val accountBalances = HashMap<OwnerCurrencyAccountKey, BigDecimal>(ownerAccountDrCr.size)
            for ((key, pair) in ownerAccountDrCr) {
                accountBalances[key] = when (key.accountRole.accountType.normalBalance) {
                    NormalBalance.DEBIT -> pair.debit.subtract(pair.credit)
                    NormalBalance.CREDIT -> pair.credit.subtract(pair.debit)
                }
            }

            val slicesByWallet = HashMap<String, MutableList<WalletOwnerCurrencySlice>>()
            for ((key, bal) in walletOwner) {
                if (bal.compareTo(BigDecimal.ZERO) == 0) continue
                slicesByWallet.getOrPut(key.walletId) { mutableListOf() }
                    .add(WalletOwnerCurrencySlice(key.ownerId, key.currencyCode, bal))
            }

            val isBalanced = funcBalanceSums.values.all { it.debit.compareTo(it.credit) == 0 }

            return LedgerBalanceIndex(
                balanceByOwnerCurrencyAccount = accountBalances,
                balanceByWalletOwnerSourceCurrency = walletOwnerSource,
                balanceByWalletOwnerCurrency = walletOwner,
                balanceByWalletCurrency = walletTotal,
                balanceByOwnerSourceCurrency = ownerSource,
                walletOwnerSlicesByWallet = slicesByWallet,
                functionalTrialBalanceIndex = funcTrial,
                originalCurrencyBalanceIndex = origBal,
                isFunctionalTrialBalanceBalanced = isBalanced
            )
        }
    }
}
