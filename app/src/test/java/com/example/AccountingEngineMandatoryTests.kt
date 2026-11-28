package com.example

import com.example.hesabati.core.accounting.*
import com.example.hesabati.core.backup.BackupCrypto
import com.example.hesabati.core.backup.BackupException
import com.example.hesabati.core.database.CompanyEntity
import com.example.hesabati.core.model.*
import com.example.hesabati.core.money.Money
import com.example.hesabati.core.reporting.ReportingEngine
import com.example.hesabati.core.smart.GoldValuationEngine
import com.example.hesabati.core.smart.SmartSalaryAllocationEngine
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import kotlin.random.Random

/**
 * Mandatory Accounting, Gold, Smart Salary, Backup Crypto, Report Isolation,
 * and Property-Based Double-Entry Invariant Test Suite for HESABATI.
 */
class AccountingEngineMandatoryTests {

    private val fy = "FY-2026"
    private val now = 1_760_000_000_000L
    private val companyA = "OWNER_COMP_A"
    private val companyB = "OWNER_COMP_B"
    private val sharedWallet = WalletDescriptor("W_SHARED", WalletAccessMode.SHARED, setOf(PERSONAL_OWNER_ID, companyA, companyB))
    private val bankWallet = WalletDescriptor("W_BANK", WalletAccessMode.SHARED, setOf(PERSONAL_OWNER_ID, companyA, companyB))

    private fun bd(s: String) = BigDecimal(s)
    private fun assertMoneyEq(expected: String, actual: BigDecimal) {
        assertEquals("Expected $expected but got $actual", 0, bd(expected).compareTo(actual))
    }

    /**
     * Mandatory Test 1: Advance + Expense from Advance + Approval/Settlement (NO Double Cash Deduction)
     */
    @Test
    fun `Test 1 - Advance + Expense from Advance + Approval keeps cash exact and settles custody`() {
        val ledger = mutableListOf<JournalLineDraft>()
        fun post(cmd: PostingCommand) {
            val draft = AccountingPostingRules.generateJournal(cmd)
            JournalValidator.validate(draft)
            ledger += draft.lines
        }

        // 1) Receive 10,000 SYP advance
        post(PostingCommand.CompanyAdvance(fiscalYearId = fy, dateEpochMs = now, description = "سلفة تشغيلية", companyOwnerId = companyA, wallet = sharedWallet, money = Money(bd("10000"), "SYP")))
        assertMoneyEq("10000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, companyA, "SYP", ledger))
        assertMoneyEq("10000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.ADVANCE_CUSTODY, companyA, "SYP", ledger))

        // 2) Spend 3,000 SYP from Advance
        post(
            PostingCommand.CompanyExpense(
                fiscalYearId = fy, dateEpochMs = now, description = "وقود سيارة الشركة",
                companyOwnerId = companyA, currencyCode = "SYP", totalAmount = bd("3000"),
                splits = listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, sharedWallet.walletId, companyA, bd("3000"))),
                walletsById = mapOf(sharedWallet.walletId to sharedWallet)
            )
        )
        assertMoneyEq("7000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, companyA, "SYP", ledger))
        assertMoneyEq("3000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PENDING_ADVANCE_EXPENSE, companyA, "SYP", ledger))
        assertMoneyEq("10000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.ADVANCE_CUSTODY, companyA, "SYP", ledger))

        // 3) Approve/Settle 3,000 SYP -> Cash MUST STAY 7,000 (never deducted again!), Advance Custody = 7,000, Pending = 0
        post(
            PostingCommand.SettlementApproval(
                fiscalYearId = fy, dateEpochMs = now, description = "اعتماد مصروف الوقود",
                companyOwnerId = companyA, sourceType = FundingSourceType.COMPANY_ADVANCE, money = Money(bd("3000"), "SYP")
            )
        )
        assertMoneyEq("7000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, companyA, "SYP", ledger))
        assertMoneyEq("0", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PENDING_ADVANCE_EXPENSE, companyA, "SYP", ledger))
        assertMoneyEq("7000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.ADVANCE_CUSTODY, companyA, "SYP", ledger))
        assertTrue(JournalValidator.isTrialBalanceBalanced(ledger))
    }

    /**
     * Mandatory Test 2: Collection + Expense from Collection + Handover Remaining + Approval
     */
    @Test
    fun `Test 2 - Collection 20000 + Expense 2000 + Handover 18000 + Approval 2000 zeroes all custody`() {
        val ledger = mutableListOf<JournalLineDraft>()
        fun post(cmd: PostingCommand) {
            val draft = AccountingPostingRules.generateJournal(cmd)
            JournalValidator.validate(draft)
            ledger += draft.lines
        }

        post(PostingCommand.CustomerCollection(fiscalYearId = fy, dateEpochMs = now, description = "قبض من الزبون أحمد", companyOwnerId = companyA, wallet = sharedWallet, money = Money(bd("20000"), "SYP")))
        post(
            PostingCommand.CompanyExpense(
                fiscalYearId = fy, dateEpochMs = now, description = "نقل بضاعة",
                companyOwnerId = companyA, currencyCode = "SYP", totalAmount = bd("2000"),
                splits = listOf(FundingSplit(FundingSourceType.CUSTOMER_COLLECTION, sharedWallet.walletId, companyA, bd("2000"))),
                walletsById = mapOf(sharedWallet.walletId to sharedWallet)
            )
        )
        post(PostingCommand.CashHandover(fiscalYearId = fy, dateEpochMs = now, description = "تسليم المتبقي للمحاسب", companyOwnerId = companyA, wallet = sharedWallet, sourceType = FundingSourceType.CUSTOMER_COLLECTION, money = Money(bd("18000"), "SYP")))
        post(PostingCommand.SettlementApproval(fiscalYearId = fy, dateEpochMs = now, description = "اعتماد مصروف النقل", companyOwnerId = companyA, sourceType = FundingSourceType.CUSTOMER_COLLECTION, money = Money(bd("2000"), "SYP")))

        assertMoneyEq("0", LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, companyA, "SYP", ledger))
        assertMoneyEq("0", LedgerBalanceCalculator.computeAccountBalance(AccountRole.CUSTOMER_COLLECTIONS_LIABILITY, companyA, "SYP", ledger))
        assertMoneyEq("0", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PENDING_COLLECTION_EXPENSE, companyA, "SYP", ledger))
        assertTrue(JournalValidator.isTrialBalanceBalanced(ledger))
    }

    /**
     * Mandatory Test 3: Company Expense from Personal Cash + Reimbursement
     */
    @Test
    fun `Test 3 - Company Expense funded from Personal Cash + Reimbursement restores personal cash`() {
        val ledger = mutableListOf<JournalLineDraft>()
        fun post(cmd: PostingCommand) {
            val draft = AccountingPostingRules.generateJournal(cmd)
            JournalValidator.validate(draft)
            ledger += draft.lines
        }

        post(PostingCommand.OpeningBalance(fiscalYearId = fy, dateEpochMs = now, description = "افتتاحي", ownerId = PERSONAL_OWNER_ID, wallet = sharedWallet, fundingSourceType = FundingSourceType.PERSONAL_CASH, money = Money(bd("10000"), "SYP")))

        post(
            PostingCommand.CompanyExpense(
                fiscalYearId = fy, dateEpochMs = now, description = "صيانة طارئة للشركة",
                companyOwnerId = companyA, currencyCode = "SYP", totalAmount = bd("5000"),
                splits = listOf(FundingSplit(FundingSourceType.PERSONAL_CASH, sharedWallet.walletId, PERSONAL_OWNER_ID, bd("5000"))),
                walletsById = mapOf(sharedWallet.walletId to sharedWallet)
            )
        )
        assertMoneyEq("5000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, PERSONAL_OWNER_ID, "SYP", ledger))
        assertMoneyEq("5000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, companyA, "SYP", ledger))

        post(PostingCommand.Reimbursement(fiscalYearId = fy, dateEpochMs = now, description = "استرداد من الشركة", companyOwnerId = companyA, personalWallet = sharedWallet, money = Money(bd("5000"), "SYP")))
        assertMoneyEq("10000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, PERSONAL_OWNER_ID, "SYP", ledger))
        assertMoneyEq("0", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, companyA, "SYP", ledger))
        assertTrue(JournalValidator.isTrialBalanceBalanced(ledger))
    }

    /**
     * Mandatory Test 4: Shared Wallet Multi-Owner Isolation
     */
    @Test
    fun `Test 4 - Shared Wallet keeps Personal, Company A, and Company B strictly isolated`() {
        val ledger = mutableListOf<JournalLineDraft>()
        fun post(cmd: PostingCommand) {
            val draft = AccountingPostingRules.generateJournal(cmd)
            JournalValidator.validate(draft)
            ledger += draft.lines
        }

        post(PostingCommand.OpeningBalance(fiscalYearId = fy, dateEpochMs = now, description = "شخصي", ownerId = PERSONAL_OWNER_ID, wallet = sharedWallet, fundingSourceType = FundingSourceType.PERSONAL_CASH, money = Money(bd("10000"), "USD")))
        post(PostingCommand.CompanyAdvance(fiscalYearId = fy, dateEpochMs = now, description = "سلفة أ", companyOwnerId = companyA, wallet = sharedWallet, money = Money(bd("5000"), "USD")))
        post(PostingCommand.CustomerCollection(fiscalYearId = fy, dateEpochMs = now, description = "قبض ب", companyOwnerId = companyB, wallet = sharedWallet, money = Money(bd("8000"), "USD")))

        val beforeSlices = LedgerBalanceCalculator.computeWalletBalancesByOwner(ledger)
        assertMoneyEq("23000", LedgerBalanceCalculator.computeWalletTotal(sharedWallet.walletId, "USD", beforeSlices))

        post(
            PostingCommand.CompanyExpense(
                fiscalYearId = fy, dateEpochMs = now, description = "مصروف أ",
                companyOwnerId = companyA, currencyCode = "USD", totalAmount = bd("2000"),
                splits = listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, sharedWallet.walletId, companyA, bd("2000"))),
                walletsById = mapOf(sharedWallet.walletId to sharedWallet)
            )
        )

        val afterSlices = LedgerBalanceCalculator.computeWalletBalancesByOwner(ledger)
        assertMoneyEq("10000", afterSlices[LedgerBalanceCalculator.WalletOwnerBalanceKey(sharedWallet.walletId, PERSONAL_OWNER_ID, "USD")] ?: BigDecimal.ZERO)
        assertMoneyEq("3000", afterSlices[LedgerBalanceCalculator.WalletOwnerBalanceKey(sharedWallet.walletId, companyA, "USD")] ?: BigDecimal.ZERO)
        assertMoneyEq("8000", afterSlices[LedgerBalanceCalculator.WalletOwnerBalanceKey(sharedWallet.walletId, companyB, "USD")] ?: BigDecimal.ZERO)
        assertMoneyEq("21000", LedgerBalanceCalculator.computeWalletTotal(sharedWallet.walletId, "USD", afterSlices))
        assertTrue(JournalValidator.isTrialBalanceBalanced(ledger))
    }

    /**
     * Multi-Source Company Expense + Salary from Company Custody + Wallet Transfer + FX Exchange + Reversal
     */
    @Test
    fun `Multi-source expense, salary from custody, wallet transfer, FX, and reversal remain balanced`() {
        val ledger = mutableListOf<JournalLineDraft>()
        fun post(cmd: PostingCommand): JournalEntryDraft {
            val draft = AccountingPostingRules.generateJournal(cmd)
            JournalValidator.validate(draft)
            ledger += draft.lines
            return draft
        }

        post(PostingCommand.OpeningBalance(fiscalYearId = fy, dateEpochMs = now, description = "شخصي", ownerId = PERSONAL_OWNER_ID, wallet = sharedWallet, fundingSourceType = FundingSourceType.PERSONAL_CASH, money = Money(bd("5000"), "USD")))
        post(PostingCommand.CompanyAdvance(fiscalYearId = fy, dateEpochMs = now, description = "سلفة", companyOwnerId = companyA, wallet = sharedWallet, money = Money(bd("3000"), "USD")))
        post(PostingCommand.CustomerCollection(fiscalYearId = fy, dateEpochMs = now, description = "قبض", companyOwnerId = companyA, wallet = sharedWallet, money = Money(bd("4000"), "USD")))

        // Multi-source expense = 6000 (2000 Advance + 2500 Collection + 1500 Personal)
        post(
            PostingCommand.CompanyExpense(
                fiscalYearId = fy, dateEpochMs = now, description = "مصروف متعدد المصادر",
                companyOwnerId = companyA, currencyCode = "USD", totalAmount = bd("6000"),
                splits = listOf(
                    FundingSplit(FundingSourceType.COMPANY_ADVANCE, sharedWallet.walletId, companyA, bd("2000")),
                    FundingSplit(FundingSourceType.CUSTOMER_COLLECTION, sharedWallet.walletId, companyA, bd("2500")),
                    FundingSplit(FundingSourceType.PERSONAL_CASH, sharedWallet.walletId, PERSONAL_OWNER_ID, bd("1500"))
                ),
                walletsById = mapOf(sharedWallet.walletId to sharedWallet)
            )
        )
        assertMoneyEq("2000", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PENDING_ADVANCE_EXPENSE, companyA, "USD", ledger))
        assertMoneyEq("2500", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PENDING_COLLECTION_EXPENSE, companyA, "USD", ledger))
        assertMoneyEq("1500", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PERSONAL_RECEIVABLE_FROM_COMPANY, companyA, "USD", ledger))

        // Salary 1,000 taken from Company A Collection custody in shared wallet -> physical wallet total unchanged, ownership shifts!
        val beforeTotal = LedgerBalanceCalculator.computeWalletTotal(sharedWallet.walletId, "USD", LedgerBalanceCalculator.computeWalletBalancesByOwner(ledger))
        post(
            PostingCommand.Salary(
                fiscalYearId = fy, dateEpochMs = now, description = "راتب من مقبوضات الشركة",
                personalWallet = sharedWallet, money = Money(bd("1000"), "USD"),
                fromCompanyOwnerId = companyA, fromCompanyWallet = sharedWallet, fromCompanySourceType = FundingSourceType.CUSTOMER_COLLECTION
            )
        )
        val afterTotal = LedgerBalanceCalculator.computeWalletTotal(sharedWallet.walletId, "USD", LedgerBalanceCalculator.computeWalletBalancesByOwner(ledger))
        assertEquals(0, beforeTotal.compareTo(afterTotal))
        assertMoneyEq("4500", LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, PERSONAL_OWNER_ID, "USD", ledger))

        // Wallet Transfer 1,000 USD from Shared Wallet to Bank Wallet
        post(
            PostingCommand.WalletTransfer(
                fiscalYearId = fy, dateEpochMs = now, description = "تحويل للبنك",
                ownerId = PERSONAL_OWNER_ID, fundingSourceType = FundingSourceType.PERSONAL_CASH,
                fromWallet = sharedWallet, toWallet = bankWallet, money = Money(bd("1000"), "USD")
            )
        )
        assertMoneyEq("1000", LedgerBalanceCalculator.computeSourceCashBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, "USD", ledger, bankWallet.walletId))

        // FX Exchange: Sell 500 USD -> Buy 7,500,000 SYP with 5 USD commission
        post(
            PostingCommand.FxExchange(
                fiscalYearId = fy, dateEpochMs = now, description = "صرافة دولار لليرة",
                ownerId = PERSONAL_OWNER_ID, fromWallet = bankWallet, toWallet = sharedWallet,
                soldMoney = Money(bd("500"), "USD"), boughtMoney = Money(bd("7500000"), "SYP"),
                commissionInSoldCurrency = bd("5"), functionalCurrency = "USD", soldFunctionalValue = bd("500")
            )
        )
        assertMoneyEq("495", LedgerBalanceCalculator.computeSourceCashBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, "USD", ledger, bankWallet.walletId))
        assertMoneyEq("7500000", LedgerBalanceCalculator.computeSourceCashBalance(PERSONAL_OWNER_ID, FundingSourceType.PERSONAL_CASH, "SYP", ledger, sharedWallet.walletId))

        // Reversal of a Personal Expense zeroes its exact effect
        val expDraft = post(PostingCommand.PersonalExpense(fiscalYearId = fy, dateEpochMs = now, description = "مصروف خاطئ", personalWallet = sharedWallet, money = Money(bd("250"), "USD")))
        post(PostingCommand.Reversal(fiscalYearId = fy, dateEpochMs = now, description = "عكس القيد الخاطئ", originalLines = expDraft.lines))
        assertMoneyEq("0", LedgerBalanceCalculator.computeAccountBalance(AccountRole.PERSONAL_EXPENSE, PERSONAL_OWNER_ID, "USD", ledger))
        assertTrue(JournalValidator.isTrialBalanceBalanced(ledger))
    }

    /**
     * Gold Valuation (Pure Weight = weight * karat / 24), Partial Lot Disposal & Realized P/L
     */
    @Test
    fun `Gold engine calculates exact pure weight, cost basis, and partial lot disposal profit`() {
        val pure21k = GoldValuationEngine.computePureWeight(bd("10"), bd("21"))
        assertEquals(0, bd("8.7500").compareTo(pure21k))

        val lot = GoldValuationEngine.GoldLotInput(
            id = "LOT_1",
            acquiredAtEpochMs = now,
            karat = bd("21"),
            remainingGrossWeightGrams = bd("10"),
            nonGoldWeightGrams = BigDecimal.ZERO,
            totalAcquisitionCost = bd("800"),
            originalGrossWeightGrams = bd("10"),
            currencyCode = "USD",
            isDivisible = true
        )
        // Sell 4g for 400 USD -> cost basis = 320 USD -> realized gain = +80 USD
        val disposal = GoldValuationEngine.calculateDisposal(
            lots = listOf(lot),
            sellGrossWeightGrams = bd("4"),
            saleProceeds = bd("400"),
            method = GoldDisposalMethod.SPECIFIC_LOT,
            specificLotId = "LOT_1"
        )
        assertMoneyEq("320", disposal.totalCostBasis)
        assertMoneyEq("80", disposal.realizedProfitLoss)
        assertEquals(1, disposal.allocations.size)
        assertEquals(0, bd("4").compareTo(disposal.allocations.first().soldGrossWeightGrams))
    }

    /**
     * Savings Non-Double-Allocation Guard
     */
    @Test(expected = AccountingException::class)
    fun `Savings allocation rejects over-allocating beyond unallocated personal cash`() {
        AllocationEngine.validateSavingsAllocation(
            personalCashAvailable = bd("1000"),
            currentlyAllocatedToAllGoals = bd("800"),
            newAllocationRequest = bd("300")
        )
    }

    /**
     * Smart Salary Allocation Engine (Normal & Deficit Modes)
     */
    @Test
    fun `Smart Salary Engine respects exact total allocation and activates Deficit Mode when needed`() {
        val normal = SmartSalaryAllocationEngine.computePlan(
            SmartSalaryAllocationEngine.SalaryAllocationInput(
                salaryAmount = bd("2000"),
                currencyCode = "USD",
                daysUntilNextSalary = 30,
                fixedObligations = listOf(SmartSalaryAllocationEngine.ObligationInput("ob1", "إيجار", bd("600"))),
                dueDebtsTotal = bd("100"),
                essentialLivingEstimate = bd("500"),
                historicalMonthlyAverageSpend = bd("500"),
                emergencyFundTarget = bd("3000"),
                emergencyFundCurrent = bd("500"),
                savingGoals = emptyList(),
                strategy = SalaryStrategy.BALANCED
            )
        )
        assertFalse(normal.isDeficit)
        val sumNormal = normal.buckets.fold(BigDecimal.ZERO) { a: BigDecimal, b -> a.add(b.amount) }
        assertEquals(0, bd("2000").compareTo(sumNormal))

        val deficit = SmartSalaryAllocationEngine.computePlan(
            SmartSalaryAllocationEngine.SalaryAllocationInput(
                salaryAmount = bd("800"),
                currencyCode = "USD",
                daysUntilNextSalary = 30,
                fixedObligations = listOf(SmartSalaryAllocationEngine.ObligationInput("ob1", "إيجار وفواتير", bd("900"))),
                dueDebtsTotal = bd("200"),
                essentialLivingEstimate = bd("300"),
                historicalMonthlyAverageSpend = bd("300"),
                emergencyFundTarget = bd("2000"),
                emergencyFundCurrent = BigDecimal.ZERO,
                savingGoals = emptyList(),
                strategy = SalaryStrategy.SAVINGS_FIRST
            )
        )
        assertTrue(deficit.isDeficit)
        assertEquals(0, bd("300").compareTo(deficit.deficitAmount))
    }

    /**
     * Company Daily Report Isolation: Personal finances NEVER appear in Company WhatsApp Report
     */
    @Test
    fun `Company Daily Report strictly excludes personal expenses and includes required Arabic template`() {
        val company = CompanyEntity(id = "C1", ownerId = companyA, name = "شركة الأفق للتجارة", shortCode = "AFQ", baseCurrencyCode = "SYP")
        val reportText = ReportingEngine.buildCompanyDailyWhatsAppText(
            ReportingEngine.CompanyDailyReportData(
                reportNumber = "DR-2026-0001",
                company = company,
                dateText = "2026-11-25",
                currencyCode = "SYP",
                carriedForwardAdvanceCash = bd("5000"),
                carriedForwardCollectionsCash = BigDecimal.ZERO,
                todayAdvances = emptyList(),
                todayCollections = emptyList(),
                todayExpenses = emptyList(),
                todayHandovers = emptyList(),
                closingAdvanceCash = bd("5000"),
                closingCollectionsCash = BigDecimal.ZERO,
                pendingAdvanceSettlement = BigDecimal.ZERO,
                pendingCollectionSettlement = BigDecimal.ZERO,
                pendingPersonalReceivable = BigDecimal.ZERO
            )
        )
        assertTrue(reportText.contains("التقرير المالي اليومي"))
        assertTrue(reportText.contains("شركة الأفق للتجارة"))
        assertTrue(reportText.contains("صادر عن تطبيق حساباتي."))
        assertFalse(reportText.contains("صافي الثروة"))
        assertFalse(reportText.contains("راتب"))
    }

    /**
     * Encrypted Backup (.hesabati-backup) Round-Trip + Wrong Passphrase + Tampered File Detection
     */
    @Test
    fun `BackupCrypto encrypts and decrypts cleanly and rejects wrong passphrase or tampered bytes`() {
        val payload = "HESABATI_SQLCIPHER_SNAPSHOT_PAYLOAD_2026".toByteArray(Charsets.UTF_8)
        val encrypted = BackupCrypto.encrypt(payload, "StrongPass#2026")
        val decrypted = BackupCrypto.decrypt(encrypted, "StrongPass#2026")
        assertArrayEquals(payload, decrypted)

        try {
            BackupCrypto.decrypt(encrypted, "WrongPass#9999")
            fail("Expected BackupException on wrong passphrase")
        } catch (_: BackupException) { /* expected */ }

        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex - 3] = (tampered[tampered.lastIndex - 3].toInt() xor 0xFF).toByte()
        try {
            BackupCrypto.decrypt(tampered, "StrongPass#2026")
            fail("Expected BackupException on tampered backup file")
        } catch (_: BackupException) { /* expected */ }
    }

    /**
     * Property-Based Test: 500 Randomized Legal Financial Operations
     * Invariant: Trial Balance MUST remain balanced (sum(debits) == sum(credits)) across all functional lines,
     * and physical wallet balance ALWAYS equals exact sum of owner slices!
     */
    @Test
    fun `Property-Based Invariant - 500 random legal operations preserve balanced ledger and wallet totals`() {
        val rng = Random(20261125)
        val ledger = mutableListOf<JournalLineDraft>()
        fun post(cmd: PostingCommand) {
            val draft = AccountingPostingRules.generateJournal(cmd)
            JournalValidator.validate(draft)
            ledger += draft.lines
        }

        post(PostingCommand.OpeningBalance(fiscalYearId = fy, dateEpochMs = now, description = "Seed P", ownerId = PERSONAL_OWNER_ID, wallet = sharedWallet, fundingSourceType = FundingSourceType.PERSONAL_CASH, money = Money(bd("100000"), "USD")))
        post(PostingCommand.CompanyAdvance(fiscalYearId = fy, dateEpochMs = now, description = "Seed A", companyOwnerId = companyA, wallet = sharedWallet, money = Money(bd("100000"), "USD")))
        post(PostingCommand.CustomerCollection(fiscalYearId = fy, dateEpochMs = now, description = "Seed B", companyOwnerId = companyB, wallet = sharedWallet, money = Money(bd("100000"), "USD")))

        repeat(500) { idx ->
            val amt = BigDecimal(rng.nextInt(1, 500))
            when (rng.nextInt(8)) {
                0 -> post(PostingCommand.PersonalIncome(fiscalYearId = fy, dateEpochMs = now + idx, description = "Inc $idx", personalWallet = sharedWallet, money = Money(amt, "USD")))
                1 -> post(PostingCommand.PersonalExpense(fiscalYearId = fy, dateEpochMs = now + idx, description = "Exp $idx", personalWallet = sharedWallet, money = Money(amt, "USD")))
                2 -> post(PostingCommand.CompanyAdvance(fiscalYearId = fy, dateEpochMs = now + idx, description = "Adv $idx", companyOwnerId = companyA, wallet = sharedWallet, money = Money(amt, "USD")))
                3 -> post(PostingCommand.CustomerCollection(fiscalYearId = fy, dateEpochMs = now + idx, description = "Col $idx", companyOwnerId = companyB, wallet = sharedWallet, money = Money(amt, "USD")))
                4 -> post(
                    PostingCommand.CompanyExpense(
                        fiscalYearId = fy, dateEpochMs = now + idx, description = "CExp $idx",
                        companyOwnerId = companyA, currencyCode = "USD", totalAmount = amt,
                        splits = listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, sharedWallet.walletId, companyA, amt)),
                        walletsById = mapOf(sharedWallet.walletId to sharedWallet)
                    )
                )
                5 -> post(
                    PostingCommand.WalletTransfer(
                        fiscalYearId = fy, dateEpochMs = now + idx, description = "Trf $idx",
                        ownerId = PERSONAL_OWNER_ID, fundingSourceType = FundingSourceType.PERSONAL_CASH,
                        fromWallet = sharedWallet, toWallet = bankWallet, money = Money(amt, "USD")
                    )
                )
                6 -> post(PostingCommand.Salary(fiscalYearId = fy, dateEpochMs = now + idx, description = "Sal $idx", personalWallet = sharedWallet, money = Money(amt, "USD")))
                7 -> post(PostingCommand.DebtOperation(fiscalYearId = fy, dateEpochMs = now + idx, description = "Debt $idx", type = TransactionType.BORROWING, personalWallet = sharedWallet, principal = Money(amt, "USD")))
            }
        }

        assertTrue("Trial balance MUST be strictly balanced after 500 random operations", JournalValidator.isTrialBalanceBalanced(ledger))

        val slices = LedgerBalanceCalculator.computeWalletBalancesByOwner(ledger)
        val totalSharedFromSlices = LedgerBalanceCalculator.computeWalletTotal(sharedWallet.walletId, "USD", slices)
        val totalSharedDirect = ledger.filter { it.accountRole == AccountRole.CASH && it.walletId == sharedWallet.walletId }
            .fold(BigDecimal.ZERO) { acc, l -> acc.add(l.debit).subtract(l.credit) }
        assertEquals(0, totalSharedFromSlices.compareTo(totalSharedDirect))
    }
}
