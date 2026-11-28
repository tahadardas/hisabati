package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.hesabati.core.accounting.*
import com.example.hesabati.core.database.HesabatiDatabase
import com.example.hesabati.core.database.RecurringObligationEntity
import com.example.hesabati.core.model.*
import com.example.hesabati.data.EditableTransactionPayload
import com.example.hesabati.data.HesabatiRepository
import com.example.hesabati.data.toDraft
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/**
 * End-to-End Room SQLite Integration Tests (Robolectric) verifying atomic transactions,
 * idempotency keys, double-approval/double-handover rejection, fiscal year closing idempotency,
 * customer deduplication, and batch posting performance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HesabatiRepositoryRobolectricTest {

    private lateinit var db: HesabatiDatabase
    private lateinit var repo: HesabatiRepository

    private fun bd(s: String) = BigDecimal(s)

    @Before
    fun setup() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = HesabatiDatabase.createInMemoryForTest(context)
        repo = HesabatiRepository(db)
        repo.ensureInitialized()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `End-to-End Room Test - Partial Settlement, Double Approval Guard, Double Handover Guard & Idempotency`() = runTest {
        val wallet = repo.createWallet("الجيب المشترك", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "SYP", listOf(PERSONAL_OWNER_ID))
        val company = repo.createCompany("شركة النور", "NOR", "SYP", "محاسب النور", "+963999111222")

        // Idempotency guard: calling twice with same key & identical payload creates ONLY ONE transaction
        val advDate = System.currentTimeMillis()
        val tx1 = repo.postCompanyAdvance(company.id, wallet.id, bd("10000"), "SYP", "سلفة أولى", dateEpochMs = advDate, idempotencyKey = "IDEM_ADV_1")
        val tx1Dup = repo.postCompanyAdvance(company.id, wallet.id, bd("10000"), "SYP", "سلفة أولى", dateEpochMs = advDate, idempotencyKey = "IDEM_ADV_1")
        assertEquals(tx1.id, tx1Dup.id)

        // Expense 3,000 from Advance
        repo.postCompanyExpense(
            companyId = company.id,
            expenseCategory = "محروقات",
            totalAmount = bd("3000"),
            currencyCode = "SYP",
            splits = listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, wallet.id, company.ownerId, bd("3000"))),
            description = "فاتورة بنزين"
        )

        val splits = repo.expenseSplits.first()
        assertEquals(1, splits.size)
        val splitId = splits.first().id

        // Partial settlement 1,000 + remaining 2,000 succeeds
        repo.settleCompanyExpenseSplit(splitId, bd("1000"), "محاسب النور", "EXT-1")
        repo.settleCompanyExpenseSplit(splitId, bd("2000"), "محاسب النور", "EXT-2")

        // Attempting to approve again MUST throw AccountingException (Double-approval guard!)
        try {
            repo.settleCompanyExpenseSplit(splitId, bd("500"), "محاسب النور", "EXT-3")
            fail("Expected AccountingException on double-approval")
        } catch (_: AccountingException) { /* expected */ }

        // Customer collection 20,000 -> Handover 20,000 -> Second handover MUST fail (Double-handover guard!)
        repo.postCustomerCollection(company.id, null, "زبون تجريبي", "0911111111", "ACC-1", wallet.id, bd("20000"), "SYP")
        repo.postCashHandover(company.id, wallet.id, FundingSourceType.CUSTOMER_COLLECTION, bd("20000"), "SYP", "محاسب النور")
        try {
            repo.postCashHandover(company.id, wallet.id, FundingSourceType.CUSTOMER_COLLECTION, bd("1000"), "SYP", "محاسب النور")
            fail("Expected AccountingException on double-handover")
        } catch (_: AccountingException) { /* expected */ }

        // Verify Room ledger is 100% balanced
        val allLines = repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        assertTrue(JournalValidator.isTrialBalanceBalanced(allLines))
        val cashBal = LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, company.ownerId, "SYP", allLines)
        assertEquals(0, bd("7000").compareTo(cashBal))
    }

    @Test
    fun `Fiscal Year Closing is Idempotent, Closes Temp Accounts, Preserves Permanent Balances, and Allows Prior-Year Settlement`() = runTest {
        val wallet = repo.createWallet("محفظة رئيسية", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        val company = repo.createCompany("شركة الشرق", "SHQ", "USD", "محاسب الشرق", "")

        // Personal salary 1,000 + Personal expense 200 -> Cash = 800, Net Income = 800
        repo.postSalaryOrBonus(wallet.id, bd("1000"), "USD", isBonus = false, description = "راتب")
        repo.postPersonalExpense(wallet.id, bd("200"), "USD", "cat_food", null, "غداء")

        // Unsettled Company Advance 500 + Expense 150 (unapproved at year end)
        repo.postCompanyAdvance(company.id, wallet.id, bd("500"), "USD", "سلفة")
        repo.postCompanyExpense(
            company.id, "مواصلات", bd("150"), "USD",
            listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, wallet.id, company.ownerId, bd("150"))),
            "مواصلات نهاية السنة"
        )
        val splitId = repo.expenseSplits.first().first().id
        val currentFy = db.coreAdminDao().getOpenFiscalYear()!!

        // Close Fiscal Year (FIX 02/32 requires an actual existing non-empty backup file on disk)
        val preCloseBackup = java.io.File.createTempFile("pre_close_", ".hesabati-backup").apply {
            writeBytes("HESABATI_TEST_BACKUP_FILE".toByteArray())
            deleteOnExit()
        }
        val preCloseBackup2 = java.io.File.createTempFile("pre_close_2_", ".hesabati-backup").apply {
            writeBytes("HESABATI_TEST_BACKUP_FILE_2".toByteArray())
            deleteOnExit()
        }
        repo.closeFiscalYear(currentFy.id, preCloseBackup.absolutePath)

        // Second closing of SAME fiscal year MUST fail (Idempotency guard!)
        try {
            repo.closeFiscalYear(currentFy.id, preCloseBackup2.absolutePath)
            fail("Expected AccountingException on double fiscal year closing")
        } catch (_: AccountingException) { /* expected */ }

        // Permanent Personal Cash MUST remain exactly 800 (zero double-counting!) and Retained Earnings = 800
        val afterLines = repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        assertTrue(JournalValidator.isTrialBalanceBalanced(afterLines))
        assertEquals(0, bd("800").compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, PERSONAL_OWNER_ID, "USD", afterLines)))
        assertEquals(0, bd("800").compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.RETAINED_EARNINGS, PERSONAL_OWNER_ID, "USD", afterLines)))
        assertEquals(0, BigDecimal.ZERO.compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.SALARY_INCOME, PERSONAL_OWNER_ID, "USD", afterLines)))
        assertEquals(0, BigDecimal.ZERO.compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.PERSONAL_EXPENSE, PERSONAL_OWNER_ID, "USD", afterLines)))

        // Prior-year unsettled company expense can be approved seamlessly in the NEW open fiscal year!
        val nextFy = db.coreAdminDao().getOpenFiscalYear()!!
        repo.settleCompanyExpenseSplit(
            splitId, bd("150"), "محاسب الشرق", "NEW-YR-SET-1",
            approvalDateEpochMs = nextFy.startDateEpochMs + 86_400_000L
        )
        val finalLines = repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        assertTrue(JournalValidator.isTrialBalanceBalanced(finalLines))
        assertEquals(0, BigDecimal.ZERO.compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.PENDING_ADVANCE_EXPENSE, company.ownerId, "USD", finalLines)))
    }

    @Test
    fun `Customer Deduplication and Batch Performance Test (200 Atomic Transactions)`() = runTest {
        val wallet = repo.createWallet("محفظة سريعة", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        val company = repo.createCompany("شركة السرعة", "SPD", "USD", "أحمد", "")

        // Customer duplicate detection by normalized Arabic name & phone
        val c1 = repo.upsertCustomer("أحمد محمد الحسن", "0999-123-456", company.id, "ACC-99")
        val foundByPhone = repo.findCustomerByPhone("0999 123 456")
        val foundByName = repo.findCustomerByNormalizedName("احمد محمد الحسن")
        assertEquals(c1.id, foundByPhone?.id)
        assertEquals(c1.id, foundByName?.id)

        // Batch benchmark: post 200 atomic double-entry transactions & verify balanced trial balance
        val startMs = System.currentTimeMillis()
        repo.postOpeningBalance(PERSONAL_OWNER_ID, null, wallet.id, FundingSourceType.PERSONAL_CASH, bd("50000"), "USD", "رصيد اختبار")
        repeat(200) { i ->
            repo.postPersonalExpense(wallet.id, bd("10"), "USD", "cat_other", null, "حركة اختبار #$i")
        }
        val elapsedMs = System.currentTimeMillis() - startMs
        val lines = repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        assertTrue("Ledger must remain balanced after 200 atomic Room commits", JournalValidator.isTrialBalanceBalanced(lines))
        assertEquals(0, bd("48000").compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, PERSONAL_OWNER_ID, "USD", lines)))
        println("HESABATI_BENCHMARK: 200 atomic Room double-entry commits completed in ${elapsedMs}ms")
    }

    @Test
    fun `Fixed Obligation Editing and Pre-Daily-Closing Transaction Edit with Post-Closing Lock`() = runTest {
        val wallet = repo.createWallet("محفظة يومية", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        val company = repo.createCompany("شركة الأمل", "AML", "USD", "خالد", "")

        // 1. Fixed obligation: create rent 300 USD -> update after moving house to 450 USD
        val rent = RecurringObligationEntity(
            title = "إيجار البيت القديم",
            categoryId = "cat_home",
            amount = bd("300"),
            currencyCode = "USD",
            dayOfMonth = 1,
            isEssential = true
        )
        repo.upsertObligation(rent)
        val updatedRent = rent.copy(title = "إيجار البيت الجديد", amount = bd("450"), dayOfMonth = 5)
        repo.upsertObligation(updatedRent)

        val obligations = repo.obligations.first()
        assertEquals(1, obligations.size)
        assertEquals("إيجار البيت الجديد", obligations.first().title)
        assertEquals(0, bd("450").compareTo(obligations.first().amount))
        assertEquals(5, obligations.first().dayOfMonth)

        // 2. Pre-daily-closing transaction edit: Personal Expense & Customer Collection
        repo.postOpeningBalance(PERSONAL_OWNER_ID, null, wallet.id, FundingSourceType.PERSONAL_CASH, bd("1000"), "USD", "رصيد افتتاحي")
        val origExpense = repo.postPersonalExpense(wallet.id, bd("200"), "USD", "cat_food", null, "غداء خطأ")

        // Edit personal expense from 200 -> 250 before daily closing
        val editedExpense = repo.editTransactionBeforeDailyClosing(
            originalTransactionId = origExpense.id,
            payload = EditableTransactionPayload(
                amount = bd("250"),
                currencyCode = "USD",
                walletId = wallet.id,
                categoryId = "cat_food",
                description = "غداء مصحح"
            )
        )
        assertEquals(0, bd("250").compareTo(editedExpense.amount))
        assertEquals("غداء مصحح", editedExpense.description)

        // Edit customer collection from 100 -> 175 USD before daily closing (no duplicate CollectionEntity!)
        val origColTx = repo.postCustomerCollection(company.id, null, "زبون أ", "09123", "", wallet.id, bd("100"), "USD", description = "قبض أولي")
        val editedColTx = repo.editTransactionBeforeDailyClosing(
            originalTransactionId = origColTx.id,
            payload = EditableTransactionPayload(
                amount = bd("175"),
                currencyCode = "USD",
                walletId = wallet.id,
                companyId = company.id,
                customerNameFallback = "زبون أ",
                description = "قبض مصحح"
            )
        )
        assertEquals(0, bd("175").compareTo(editedColTx.amount))
        val cols = repo.collections.first()
        assertEquals(1, cols.size)
        assertEquals(0, bd("175").compareTo(cols.first().amount))

        // Verify double-entry ledger is 100% balanced and balances reflect exact edited amounts
        val lines = repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        assertTrue(JournalValidator.isTrialBalanceBalanced(lines))
        assertEquals(0, bd("750").compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, PERSONAL_OWNER_ID, "USD", lines)))
        assertEquals(0, bd("175").compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, company.ownerId, "USD", lines)))

        // 3. Finalize Daily Closing -> further direct edits on that day MUST be rejected!
        val todayKey = HesabatiRepository.transactionDateKey(editedExpense.transactionDateEpochMs)
        repo.saveDailyClosing("ALL", todayKey, "فتح", "إغلاق", 0)
        try {
            repo.editTransactionBeforeDailyClosing(
                originalTransactionId = editedExpense.id,
                payload = EditableTransactionPayload(
                    amount = bd("300"),
                    currencyCode = "USD",
                    walletId = wallet.id,
                    description = "محاولة تعديل بعد الإغلاق"
                )
            )
            fail("Expected AccountingException after daily closing")
        } catch (_: AccountingException) { /* expected */ }
    }

    @Test
    fun testLentAndBorrowedDebtsLegalProofWorkflowAndReports() = runTest {
        val wallet = repo.createWallet("محفظة الكاش", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        repo.postOpeningBalance(PERSONAL_OWNER_ID, null, wallet.id, FundingSourceType.PERSONAL_CASH, bd("2000"), "USD", "رصيد افتتاحي")

        // 1. Arabic Number-to-Words (تفقيط) verification
        val words500 = com.example.hesabati.core.reporting.ArabicNumberToWords.convert(bd("500"), "USD")
        assertTrue(words500.contains("خمسمائة") && words500.contains("دولار أمريكي") && words500.endsWith("فقط لا غير"))
        val wordsFraction = com.example.hesabati.core.reporting.ArabicNumberToWords.convert(bd("1250.50"), "USD")
        assertTrue(wordsFraction.contains("ألف") && wordsFraction.contains("مائتان") && wordsFraction.contains("خمسون") && wordsFraction.contains("سنت"))

        // 2. Record a LENT debt (أقرضتُ شخصاً / دين لي) with witness & handover method
        val lentDebt = repo.createDebtWithLedger(
            direction = DebtDirection.LENT,
            counterpartyName = "خالد منصور",
            counterpartyPhone = "+963944112233",
            personalWalletId = wallet.id,
            amount = bd("500"),
            currencyCode = "USD",
            installmentCount = 2,
            notes = "سلفة شخصية لمدة شهر",
            counterpartyNationalId = "01020304050",
            witnessName = "سامر علي",
            witnessPhone = "0955667788",
            handoverMethod = "نقداً باليد"
        )
        assertTrue(lentDebt.documentNumber.startsWith("DEBT-"))
        assertEquals("01020304050", lentDebt.counterpartyNationalId)
        assertEquals("سامر علي", lentDebt.witnessName)

        // Lender legal proof message must identify parties, include تفقيط, SHA-256 fingerprint, and admission request clause
        val lentProofMsg = com.example.hesabati.core.reporting.DebtLegalProofEngine.buildDebtProofWhatsAppMessage(
            debt = lentDebt,
            userFullName = "أحمد المحمد",
            userNationalId = "9988776655"
        )
        assertTrue(lentProofMsg.contains("سند إشعار وإثبات دين مالي"))
        assertTrue(lentProofMsg.contains("أحمد المحمد"))
        assertTrue(lentProofMsg.contains("خالد منصور"))
        assertTrue(lentProofMsg.contains("خمسمائة دولار أمريكي فقط لا غير"))
        assertTrue(lentProofMsg.contains("HSB-"))
        assertTrue(lentProofMsg.contains("أُقرّ أنا خالد منصور"))
        assertTrue(lentProofMsg.contains("سامر علي"))

        // Mark proof sent & confirmed
        repo.markDebtProofSent(lentDebt.id, "WHATSAPP")
        repo.markDebtProofConfirmed(lentDebt.id, "رد بالموافقة عبر واتساب")
        val confirmedLent = db.personalWealthDao().getDebtById(lentDebt.id)!!
        assertNotNull(confirmedLent.proofSentAtEpochMs)
        assertNotNull(confirmedLent.proofConfirmedAtEpochMs)

        // 3. Record a BORROWED debt (اقترضتُ من شخص / دين عليّ)
        val borrowedDebt = repo.createDebtWithLedger(
            direction = DebtDirection.BORROWED,
            counterpartyName = "طارق حسن",
            counterpartyPhone = "+963933998877",
            personalWalletId = wallet.id,
            amount = bd("300"),
            currencyCode = "USD",
            handoverMethod = "تحويل بنكي",
            notes = "قرض مؤقت لشراء معدات"
        )
        val borrowedProofMsg = com.example.hesabati.core.reporting.DebtLegalProofEngine.buildDebtProofWhatsAppMessage(
            debt = borrowedDebt,
            userFullName = "أحمد المحمد"
        )
        assertTrue(borrowedProofMsg.contains("إقرار قانوني صريح بمديونية"))
        assertTrue(borrowedProofMsg.contains("ثلاثمائة دولار أمريكي فقط لا غير"))
        assertTrue(borrowedProofMsg.contains("حجةً قانونيةً ملزمةً عليّ"))

        // 4. Record partial & final repayments on lentDebt -> verify receipt & final clearance (مخالصة)
        val p1 = repo.recordDebtPayment(lentDebt.id, wallet.id, bd("200"), note = "الدفعة الأولى")
        val afterP1 = db.personalWealthDao().getDebtById(lentDebt.id)!!
        assertEquals(DebtStatus.PARTIALLY_PAID, afterP1.status)
        val partialReceipt = com.example.hesabati.core.reporting.DebtLegalProofEngine.buildPaymentReceiptLegalMessage(
            debt = afterP1,
            payment = p1,
            userFullName = "أحمد المحمد"
        )
        assertTrue(partialReceipt.contains("إيصال إثبات دفعة جزئية"))

        val p2 = repo.recordDebtPayment(lentDebt.id, wallet.id, bd("300"), note = "الدفعة الختامية")
        val afterP2 = db.personalWealthDao().getDebtById(lentDebt.id)!!
        assertEquals(DebtStatus.PAID, afterP2.status)
        val clearanceReceipt = com.example.hesabati.core.reporting.DebtLegalProofEngine.buildPaymentReceiptLegalMessage(
            debt = afterP2,
            payment = p2,
            userFullName = "أحمد المحمد"
        )
        assertTrue(clearanceReceipt.contains("إيصال مخالصة نهائية وإبراء ذمة"))

        // 5. Verify comprehensive portfolio report & PDF body
        val allDebts = repo.debts.first()
        val allPayments = repo.debtPayments.first()
        assertEquals(2, allPayments.size)
        val portfolioReport = com.example.hesabati.core.reporting.DebtLegalProofEngine.buildAllDebtsSummaryReport(
            debts = allDebts,
            payments = allPayments,
            userFullName = "أحمد المحمد"
        )
        assertTrue(portfolioReport.contains("تقرير الديون والذمم الشامل"))
        assertTrue(portfolioReport.contains("طارق حسن"))
        assertTrue(portfolioReport.contains("خالد منصور"))

        val pdfBody = com.example.hesabati.core.reporting.DebtLegalProofEngine.buildDebtStatementPdfBody(
            debt = afterP2,
            payments = allPayments,
            userFullName = "أحمد المحمد"
        )
        assertTrue(pdfBody.contains("توقيع الدائن") && pdfBody.contains("توقيع المدين"))

        // 6. Double-entry trial balance MUST remain 100% balanced & personal cash = 2000 - 500 + 300 + 200 + 300 = 2300
        val lines = repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        assertTrue(JournalValidator.isTrialBalanceBalanced(lines))
        assertEquals(0, bd("2300").compareTo(LedgerBalanceCalculator.computeAccountBalance(AccountRole.CASH, PERSONAL_OWNER_ID, "USD", lines)))
    }

    @Test
    fun testAccountingHardeningReversalsReimbursementsCustodySalaryGoldAndAccountantWhatsApp() = runTest {
        val wallet = repo.createWallet("صندوق الدولار", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        val company = repo.createCompany("شركة البيان", "BYN", "USD", "الأستاذ مازن", "+963988776655")

        // 0. Opening personal cash
        repo.postOpeningBalance(PERSONAL_OWNER_ID, null, wallet.id, FundingSourceType.PERSONAL_CASH, bd("2000"), "USD", "رصيد شخصي افتتاحي")

        // 1. Multi-advance FIFO expense (adv1 = 100, adv2 = 100, expense = 150) -> 2 splits (100 + 50) -> reversal restores BOTH advances cleanly
        val adv1Tx = repo.postCompanyAdvance(company.id, wallet.id, bd("100"), "USD", "سلفة 1")
        val adv2Tx = repo.postCompanyAdvance(company.id, wallet.id, bd("100"), "USD", "سلفة 2")
        val multiExpTx = repo.postCompanyExpense(
            companyId = company.id,
            expenseCategory = "مواد تشغيل",
            totalAmount = bd("150"),
            currencyCode = "USD",
            splits = listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, wallet.id, company.ownerId, bd("150"))),
            description = "شراء مستلزمات"
        )
        val splitsBeforeReverse = db.professionalDao().getSplitsForExpense(
            db.professionalDao().getCompanyExpenseByTransactionId(multiExpTx.id)!!.id
        )
        assertEquals("FIFO across 2 advances must produce 2 1-to-1 splits", 2, splitsBeforeReverse.size)
        assertEquals(0, bd("100").compareTo(splitsBeforeReverse[0].amount))
        assertEquals(0, bd("50").compareTo(splitsBeforeReverse[1].amount))

        // Reverse the multi-advance expense and verify BOTH advances have spentAmount == 0 & remainingCash == 100
        repo.reverseTransaction(multiExpTx.id, "إلغاء فاتورة مكررة")
        val advsAfterReverse = db.professionalDao().getCompanyAdvancesForCurrency(company.id, "USD")
        assertEquals(2, advsAfterReverse.size)
        assertEquals(0, BigDecimal.ZERO.compareTo(advsAfterReverse[0].spentAmount))
        assertEquals(0, BigDecimal.ZERO.compareTo(advsAfterReverse[1].spentAmount))
        assertEquals(0, bd("100").compareTo(advsAfterReverse[0].remainingCash))
        assertEquals(0, bd("100").compareTo(advsAfterReverse[1].remainingCash))

        // 2. Personal-funded company expense -> Reimbursement clears ExpenseFundingSplitEntity & CompanyExpenseEntity
        val personalExpTx = repo.postCompanyExpense(
            companyId = company.id,
            expenseCategory = "ضيافة عملاء",
            totalAmount = bd("80"),
            currencyCode = "USD",
            splits = listOf(FundingSplit(FundingSourceType.PERSONAL_CASH, wallet.id, PERSONAL_OWNER_ID, bd("80"))),
            description = "ضيافة زبائن من المال الشخصي"
        )
        val personalCompExp = db.professionalDao().getCompanyExpenseByTransactionId(personalExpTx.id)!!
        assertEquals(0, bd("80").compareTo(personalCompExp.unapprovedAmount))

        repo.postReimbursement(
            companyId = company.id,
            personalWalletId = wallet.id,
            amount = bd("80"),
            currencyCode = "USD",
            description = "استرداد مصاريف الضيافة",
            approveIfUnapproved = true
        )
        val personalCompExpAfter = db.professionalDao().getCompanyExpenseByTransactionId(personalExpTx.id)!!
        val personalSplitsAfter = db.professionalDao().getSplitsForExpense(personalCompExp.id)
        assertEquals(0, BigDecimal.ZERO.compareTo(personalSplitsAfter.first().remainingToReimburse))
        assertEquals(0, BigDecimal.ZERO.compareTo(personalCompExpAfter.unapprovedAmount))
        assertEquals(0, BigDecimal.ZERO.compareTo(personalSplitsAfter.first().pendingSettlementAmount))

        // 3. Salary drawn from company custody (50 USD from advance) syncs AdvanceEntity.returnedAmount with Ledger!
        repo.postSalaryOrBonus(
            personalWalletId = wallet.id,
            amount = bd("50"),
            currencyCode = "USD",
            isBonus = false,
            description = "دفعة راتب من عهدة السلفة",
            fromCompanyId = company.id,
            fromCompanyWalletId = wallet.id,
            fromCompanySourceType = FundingSourceType.COMPANY_ADVANCE
        )
        val advsAfterSalary = db.professionalDao().getCompanyAdvancesForCurrency(company.id, "USD")
        val mirrorRemainingAdvCash = advsAfterSalary.fold(BigDecimal.ZERO) { acc, a -> acc.add(a.remainingCash) }
        val linesAfterSalary = repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        val ledgerRemainingAdvCash = LedgerBalanceCalculator.computeSourceCashBalance(
            company.ownerId, FundingSourceType.COMPANY_ADVANCE, "USD", linesAfterSalary
        )
        assertEquals("Mirror advance cash MUST equal ledger advance cash after custody salary", 0, ledgerRemainingAdvCash.compareTo(mirrorRemainingAdvCash))
        assertEquals(0, bd("150").compareTo(ledgerRemainingAdvCash))

        // 4. Multi-lot gold sale with non-divisible proceeds (3 lots x 1g, sold for 100.00 -> zero rounding drift!)
        repo.postGoldPurchase(
            personalWalletId = wallet.id,
            label = "ليرة 1",
            assetType = GoldAssetType.GOLD_COIN,
            karat = bd("21"),
            grossWeightGrams = bd("1"),
            purchasePrice = bd("25"),
            currencyCode = "USD",
            isDivisible = true
        )
        repo.postGoldPurchase(
            personalWalletId = wallet.id,
            label = "ليرة 2",
            assetType = GoldAssetType.GOLD_COIN,
            karat = bd("21"),
            grossWeightGrams = bd("1"),
            purchasePrice = bd("25"),
            currencyCode = "USD",
            isDivisible = true
        )
        repo.postGoldPurchase(
            personalWalletId = wallet.id,
            label = "ليرة 3",
            assetType = GoldAssetType.GOLD_COIN,
            karat = bd("21"),
            grossWeightGrams = bd("1"),
            purchasePrice = bd("25"),
            currencyCode = "USD",
            isDivisible = true
        )
        repo.postGoldSale(
            personalWalletId = wallet.id,
            sellGrossWeightGrams = bd("3"),
            saleProceeds = bd("100"),
            currencyCode = "USD",
            notes = "بيع 3 غرام"
        )

        // 5. Ledger-based opening cash calculation for future timestamp reflects current 150 USD advance cash
        val futureEpoch = System.currentTimeMillis() + 86_400_000L
        val (openingAdv, openingCol) = repo.computeCompanyOpeningCashForDate(company.ownerId, "USD", futureEpoch)
        assertEquals(0, bd("150").compareTo(openingAdv))
        assertEquals(0, BigDecimal.ZERO.compareTo(openingCol))

        // 6. Update company accountant & build isolated WhatsApp transaction voucher
        repo.updateCompanyAccountant(company.id, "الأستاذ سامي", "+963911223344")
        val updatedComp = db.coreAdminDao().getCompanyById(company.id)!!
        assertEquals("الأستاذ سامي", updatedComp.primaryAccountantName)
        assertEquals("+963911223344", updatedComp.primaryAccountantWhatsapp)

        val voucher = com.example.hesabati.core.reporting.ReportingEngine.buildCompanyTransactionWhatsAppMessage(
            company = updatedComp,
            transaction = adv1Tx,
            walletName = wallet.name,
            useArabicDigits = false
        )
        assertTrue(voucher.contains("شركة البيان"))
        assertTrue(voucher.contains("الأستاذ سامي"))
        assertTrue(voucher.contains(adv1Tx.documentNumber))
        assertFalse("Company WhatsApp voucher must never leak personal expenses", voucher.contains("رصيد شخصي افتتاحي"))

        // 7. Final trial balance across ALL operations must be 100% balanced!
        val finalLines = repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        assertTrue("Final double-entry trial balance must be strictly balanced", JournalValidator.isTrialBalanceBalanced(finalLines))
    }
}
