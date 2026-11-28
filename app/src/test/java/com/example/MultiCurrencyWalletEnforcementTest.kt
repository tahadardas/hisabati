package com.example

import com.example.hesabati.core.accounting.AccountingException
import com.example.hesabati.core.accounting.AccountingPostingRules
import com.example.hesabati.core.accounting.FundingSplit
import com.example.hesabati.core.accounting.PERSONAL_OWNER_ID
import com.example.hesabati.core.accounting.PostingCommand
import com.example.hesabati.core.accounting.WalletDescriptor
import com.example.hesabati.core.model.FundingSourceType
import com.example.hesabati.core.model.TransactionType
import com.example.hesabati.core.model.WalletAccessMode
import com.example.hesabati.core.money.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigDecimal

class MultiCurrencyWalletEnforcementTest {

    private val pocketUsd = WalletDescriptor(
        walletId = "w_pocket_usd",
        accessMode = WalletAccessMode.SHARED,
        allowedOwnerIds = setOf(PERSONAL_OWNER_ID),
        currencyCode = "USD",
        walletName = "صندوق الجيب المشترك"
    )

    private val pocketSyp = WalletDescriptor(
        walletId = "w_pocket_syp",
        accessMode = WalletAccessMode.SHARED,
        allowedOwnerIds = setOf(PERSONAL_OWNER_ID),
        currencyCode = "SYP",
        walletName = "صندوق الليرة السورية"
    )

    private val bankUsd = WalletDescriptor(
        walletId = "w_bank_usd",
        accessMode = WalletAccessMode.SHARED,
        allowedOwnerIds = setOf(PERSONAL_OWNER_ID),
        currencyCode = "USD",
        walletName = "الحساب البنكي دولار"
    )

    @Test
    fun personalExpenseRejectsWrongCurrencyOnWallet() {
        val cmd = PostingCommand.PersonalExpense(
            fiscalYearId = "FY-2026",
            dateEpochMs = 1_700_000_000_000L,
            description = "شراء مستلزمات بالليرة من صندوق دولار",
            personalWallet = pocketUsd,
            money = Money(BigDecimal("50000"), "SYP")
        )
        try {
            AccountingPostingRules.generateJournal(cmd)
            fail("Expected AccountingException for SYP entry into USD wallet")
        } catch (ex: AccountingException) {
            assertTrue(ex.message.orEmpty().contains("صندوق الجيب المشترك"))
            assertTrue(ex.message.orEmpty().contains("USD"))
            assertTrue(ex.message.orEmpty().contains("SYP"))
        }
    }

    @Test
    fun customerCollectionAcceptsMatchingCurrencyAndRejectsMismatch() {
        val valid = PostingCommand.CustomerCollection(
            fiscalYearId = "FY-2026",
            dateEpochMs = 1_700_000_000_000L,
            description = "قبض زبون بالدولار",
            companyOwnerId = "OWNER_COMP_1",
            wallet = pocketUsd,
            money = Money(BigDecimal("250"), "USD")
        )
        val draft = AccountingPostingRules.generateJournal(valid)
        assertEquals(2, draft.lines.size)

        val invalid = valid.copy(money = Money(BigDecimal("250"), "EUR"))
        try {
            AccountingPostingRules.generateJournal(invalid)
            fail("Expected AccountingException for EUR collection into USD wallet")
        } catch (ex: AccountingException) {
            assertTrue(ex.message.orEmpty().contains("USD"))
            assertTrue(ex.message.orEmpty().contains("EUR"))
        }
    }

    @Test
    fun walletTransferRequiresSameCurrencyOnSourceAndDestination() {
        val crossCurrencyTransfer = PostingCommand.WalletTransfer(
            fiscalYearId = "FY-2026",
            dateEpochMs = 1_700_000_000_000L,
            description = "تحويل بين محفظة دولار ومحفظة ليرة",
            ownerId = PERSONAL_OWNER_ID,
            fundingSourceType = FundingSourceType.PERSONAL_CASH,
            fromWallet = pocketUsd,
            toWallet = pocketSyp,
            money = Money(BigDecimal("100"), "USD")
        )
        try {
            AccountingPostingRules.generateJournal(crossCurrencyTransfer)
            fail("Expected AccountingException for transfer into wallet of different currency")
        } catch (ex: AccountingException) {
            assertTrue(ex.message.orEmpty().contains("SYP"))
            assertTrue(ex.message.orEmpty().contains("USD"))
        }

        val sameCurrencyTransfer = crossCurrencyTransfer.copy(toWallet = bankUsd)
        val draft = AccountingPostingRules.generateJournal(sameCurrencyTransfer)
        assertEquals(2, draft.lines.size)
    }

    @Test
    fun fxExchangeRequiresSoldWalletInSoldCurrencyAndBoughtWalletInBoughtCurrency() {
        val validFx = PostingCommand.FxExchange(
            fiscalYearId = "FY-2026",
            dateEpochMs = 1_700_000_000_000L,
            description = "تصريف دولار إلى ليرة سورية",
            ownerId = PERSONAL_OWNER_ID,
            fromWallet = pocketUsd,
            toWallet = pocketSyp,
            soldMoney = Money(BigDecimal("100"), "USD"),
            boughtMoney = Money(BigDecimal("1400000"), "SYP"),
            functionalCurrency = "USD",
            soldFunctionalValue = BigDecimal("100")
        )
        val draft = AccountingPostingRules.generateJournal(validFx)
        assertEquals(2, draft.lines.size)

        val wrongDestFx = validFx.copy(toWallet = bankUsd)
        try {
            AccountingPostingRules.generateJournal(wrongDestFx)
            fail("Expected AccountingException when FX bought wallet currency mismatches boughtMoney")
        } catch (ex: AccountingException) {
            assertTrue(ex.message.orEmpty().contains("SYP"))
        }
    }

    @Test
    fun debtAndCompanyExpenseEnforceWalletCurrency() {
        val wrongDebt = PostingCommand.DebtOperation(
            fiscalYearId = "FY-2026",
            dateEpochMs = 1_700_000_000_000L,
            description = "إقراض بالليرة من صندوق دولار",
            type = TransactionType.LOAN_GIVEN,
            personalWallet = pocketUsd,
            principal = Money(BigDecimal("500000"), "SYP")
        )
        try {
            AccountingPostingRules.generateJournal(wrongDebt)
            fail("Expected AccountingException for debt in wrong currency")
        } catch (_: AccountingException) {
            // expected
        }

        val wrongExpense = PostingCommand.CompanyExpense(
            fiscalYearId = "FY-2026",
            dateEpochMs = 1_700_000_000_000L,
            description = "مصروف شركة بعملة مخالفة للصندوق",
            companyOwnerId = "OWNER_COMP_1",
            currencyCode = "TRY",
            totalAmount = BigDecimal("1000"),
            splits = listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, pocketUsd.walletId, "OWNER_COMP_1", BigDecimal("1000"))),
            walletsById = mapOf(pocketUsd.walletId to pocketUsd)
        )
        try {
            AccountingPostingRules.generateJournal(wrongExpense)
            fail("Expected AccountingException for company expense in wrong currency")
        } catch (_: AccountingException) {
            // expected
        }
    }
}
