package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.hesabati.core.accounting.*
import com.example.hesabati.core.backup.*
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.security.SecurityManager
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
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * HESABATI — FINAL SURGICAL MAINTENANCE V2 (Phase 15)
 * Comprehensive Regression Suite covering all 6 mandatory groups:
 * A. Migration V2 -> V3 -> V4 (zero data mutation, conflict logging, triggers, custody & gold backfill)
 * B. End-to-End Idempotency & Payload Fingerprint Enforcement (including post-reversal replay)
 * C. Hybrid Wallets, Strict Custody Allocations, Intercompany Approvals/Settlements & Closing Guards
 * D. Reversals (refunds, custody salaries, gold, debts, settlements preserving items, negative-cash/savings guards)
 * E. Multi-Currency (historical FX asOfEpochMs, 0/3-decimal precision, multi-currency gold & FY closing)
 * F. Backup & Restore Format v3 (streaming GCM, failure injection, crash recovery, stale generation, retention 7/4/12)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HesabatiSurgicalMaintenanceV2Test {

    private lateinit var context: Context
    private lateinit var db: HesabatiDatabase
    private lateinit var repo: HesabatiRepository
    private val tempFilesToClean = mutableListOf<File>()

    private fun bd(s: String) = BigDecimal(s)

    private fun assertMoneyEq(expected: String, actual: BigDecimal, msg: String = "") {
        assertEquals(
            if (msg.isBlank()) "Expected $expected but got $actual" else "$msg (expected $expected, got $actual)",
            0,
            bd(expected).compareTo(actual)
        )
    }

    private suspend fun getJournalLinesForTx(database: HesabatiDatabase, txId: String): List<JournalLineEntity> {
        val entry = database.ledgerDao().getJournalEntryByTransactionId(txId)
            ?: return emptyList()
        return database.ledgerDao().getLinesByEntryId(entry.id)
    }

    @Before
    fun setup() = runTest {
        context = ApplicationProvider.getApplicationContext()
        db = HesabatiDatabase.createInMemoryForTest(context)
        repo = HesabatiRepository(db)
        repo.ensureInitialized()
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        tempFilesToClean.forEach { f ->
            runCatching {
                if (f.isDirectory) f.deleteRecursively() else f.delete()
            }
        }
        tempFilesToClean.clear()
    }

    private fun createTempDbFile(prefix: String): File {
        val dir = File(context.cacheDir, "test_dbs_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        tempFilesToClean += dir
        return File(dir, "$prefix.db")
    }

    // =========================================================================
    // GROUP A: MIGRATION V2 -> V3 -> V4
    // =========================================================================

    @Test
    fun `Group A - Migration V2 to V3 to V4 preserves legacy data without _MIGDUP_, logs conflicts, enforces triggers, and backfills custody and gold`() = runTest {
        val dbFile = createTempDbFile("legacy_v2_migration")
        val now = 1_760_000_000_000L

        // 1. Bootstrap exact Room schema, downgrade cleanly to genuine V2 (PRAGMA user_version = 2),
        //    and seed V2 fixtures with duplicate transactionIds, ambiguous gold lot, and custody records.
        HesabatiDatabase.openStagingPlainForTestValidation(context, dbFile).apply {
            openHelper.writableDatabase // trigger Room onCreate so all tables exist
            close()
        }
        val v2Sql = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            downgradeSchemaToExactV2(v2Sql)
            v2Sql.execSQL("PRAGMA user_version = 2")
            v2Sql.execSQL("PRAGMA foreign_keys = ON")

            v2Sql.execSQL("INSERT INTO owners (id,name,ownerType,isActive,createdAtEpochMs) VALUES ('OWNER_PERSONAL','الحساب الشخصي','PERSONAL',1,$now)")
            v2Sql.execSQL("INSERT INTO owners (id,name,ownerType,isActive,createdAtEpochMs) VALUES ('OWNER_COMP_A','شركة أ','COMPANY',1,$now)")
            v2Sql.execSQL(
                """INSERT INTO companies (id,ownerId,name,shortCode,colorHex,address,phone,primaryAccountantName,primaryAccountantWhatsapp,baseCurrencyCode,fiscalYearStartMonth,openingAdvanceBalance,isActive,notes,externalSystemCode,createdAtEpochMs)
                   VALUES ('COMP_A','OWNER_COMP_A','شركة أ','A','#1565C0','','','محاسب','','USD',1,'0',1,'','',$now)"""
            )
            v2Sql.execSQL(
                """INSERT INTO fiscal_years (id,label,scopeOwnerId,startDateEpochMs,endDateEpochMs,status,closedAtEpochMs,preClosingBackupRef)
                   VALUES ('FY-2026','السنة المالية 2026','OWNER_PERSONAL',${now - 86_400_000L},${now + 31_536_000_000L},'OPEN',NULL,NULL)"""
            )
            v2Sql.execSQL("INSERT INTO wallets (id,name,walletType,accessMode,defaultCurrencyCode,isActive,notes,createdAtEpochMs) VALUES ('W1','صندوق أ','POCKET_CASH','SHARED','USD',1,'',$now)")
            v2Sql.execSQL("INSERT INTO wallets (id,name,walletType,accessMode,defaultCurrencyCode,isActive,notes,createdAtEpochMs) VALUES ('W2','صندوق ب','POCKET_CASH','SHARED','USD',1,'',$now)")
            v2Sql.execSQL("INSERT INTO currencies (code,nameAr,nameEn,symbol,decimalPlaces,denominationsCsv,isActive,isCustom) VALUES ('USD','دولار أمريكي','US Dollar','$',2,'1,5,10,20,50,100',1,0)")

            fun insertV2Tx(id: String, doc: String, type: String, compId: String?, ownerId: String, amount: String, desc: String) {
                v2Sql.execSQL(
                    """INSERT INTO financial_transactions (id,idempotencyKey,documentNumber,transactionType,status,fiscalYearId,companyId,ownerId,walletId,destinationWalletId,customerId,categoryId,projectId,amount,currencyCode,secondaryAmount,secondaryCurrencyCode,exchangeRateUsed,description,tagsCsv,attachmentUri,transactionDateEpochMs,createdAtEpochMs)
                       VALUES (?,?,?,?, 'POSTED','FY-2026',?,?,'W1',NULL,NULL,NULL,NULL,?,'USD',NULL,NULL,NULL,?,'',NULL,?,?)""",
                    arrayOf<Any?>(id, "KEY_$id", doc, type, compId, ownerId, amount, desc, now, now)
                )
            }
            insertV2Tx("TX_GOLD_DUP", "GLD-1", "GOLD_PURCHASE", null, "OWNER_PERSONAL", "500", "شراء ذهب")
            insertV2Tx("TX_GOLD_AMBIG", "GLD-2", "GOLD_PURCHASE", null, "OWNER_PERSONAL", "1000", "شراء طقم ذهب")
            insertV2Tx("TX_DEBT_1", "DBT-1", "LOAN_GIVEN", null, "OWNER_PERSONAL", "400", "إقراض")
            insertV2Tx("TX_DPAY_DUP", "DPY-1", "DEBT_PAYMENT_RECEIVED", null, "OWNER_PERSONAL", "100", "سداد")
            insertV2Tx("TX_ADV_1", "ADV-1", "COMPANY_ADVANCE", "COMP_A", "OWNER_COMP_A", "1000", "سلفة")
            insertV2Tx("TX_COL_1", "COL-1", "CUSTOMER_COLLECTION", "COMP_A", "OWNER_COMP_A", "600", "قبض")

            // Ledger journal entries/lines for ADV_1 (800 remaining cash in W1) and COL_1 (500 remaining cash in W1) so provable backfill matches!
            v2Sql.execSQL("INSERT INTO journal_entries (id,transactionId,fiscalYearId,entryDateEpochMs,description,isClosingEntry,createdAtEpochMs) VALUES ('JE_ADV_1','TX_ADV_1','FY-2026',$now,'سلفة',0,$now)")
            v2Sql.execSQL("INSERT INTO journal_lines (id,journalEntryId,accountId,accountRole,ownerId,walletId,fundingSourceType,currencyCode,debit,credit,functionalCurrencyCode,functionalDebit,functionalCredit,memo) VALUES ('JL_ADV_1_D','JE_ADV_1','ACC_CASH','CASH','OWNER_COMP_A','W1','COMPANY_ADVANCE','USD','800','0','USD','800','0','')")
            v2Sql.execSQL("INSERT INTO journal_lines (id,journalEntryId,accountId,accountRole,ownerId,walletId,fundingSourceType,currencyCode,debit,credit,functionalCurrencyCode,functionalDebit,functionalCredit,memo) VALUES ('JL_ADV_1_C','JE_ADV_1','ACC_ADV','ADVANCE_CUSTODY','OWNER_COMP_A',NULL,'COMPANY_ADVANCE','USD','0','800','USD','0','800','')")

            v2Sql.execSQL("INSERT INTO journal_entries (id,transactionId,fiscalYearId,entryDateEpochMs,description,isClosingEntry,createdAtEpochMs) VALUES ('JE_COL_1','TX_COL_1','FY-2026',$now,'قبض',0,$now)")
            v2Sql.execSQL("INSERT INTO journal_lines (id,journalEntryId,accountId,accountRole,ownerId,walletId,fundingSourceType,currencyCode,debit,credit,functionalCurrencyCode,functionalDebit,functionalCredit,memo) VALUES ('JL_COL_1_D','JE_COL_1','ACC_CASH','CASH','OWNER_COMP_A','W1','CUSTOMER_COLLECTION','USD','500','0','USD','500','0','')")
            v2Sql.execSQL("INSERT INTO journal_lines (id,journalEntryId,accountId,accountRole,ownerId,walletId,fundingSourceType,currencyCode,debit,credit,functionalCurrencyCode,functionalDebit,functionalCredit,memo) VALUES ('JL_COL_1_C','JE_COL_1','ACC_COL','CUSTOMER_COLLECTIONS_LIABILITY','OWNER_COMP_A',NULL,'CUSTOMER_COLLECTION','USD','0','500','USD','0','500','')")

            // Duplicate gold_lots.transactionId ('TX_GOLD_DUP') — MUST NOT be renamed to _MIGDUP_!
            v2Sql.execSQL(
                """INSERT INTO gold_lots (id,transactionId,label,assetType,karat,originalGrossWeightGrams,remainingGrossWeightGrams,nonGoldWeightGrams,purchasePrice,craftingFee,commission,currencyCode,storageLocation,isDivisible,notes,attachmentUri,acquiredAtEpochMs)
                   VALUES ('LOT_DUP_1','TX_GOLD_DUP','قطعة 1','GOLD_COIN','21','5','5','0','250','0','0','USD','',1,'',NULL,$now)"""
            )
            v2Sql.execSQL(
                """INSERT INTO gold_lots (id,transactionId,label,assetType,karat,originalGrossWeightGrams,remainingGrossWeightGrams,nonGoldWeightGrams,purchasePrice,craftingFee,commission,currencyCode,storageLocation,isDivisible,notes,attachmentUri,acquiredAtEpochMs)
                   VALUES ('LOT_DUP_2','TX_GOLD_DUP','قطعة 2','GOLD_COIN','21','5','5','0','250','0','0','USD','',1,'',NULL,$now)"""
            )

            // Non-divisible gold lot with non-gold stone weight + partial disposal -> ambiguous legacy weight!
            v2Sql.execSQL(
                """INSERT INTO gold_lots (id,transactionId,label,assetType,karat,originalGrossWeightGrams,remainingGrossWeightGrams,nonGoldWeightGrams,purchasePrice,craftingFee,commission,currencyCode,storageLocation,isDivisible,notes,attachmentUri,acquiredAtEpochMs)
                   VALUES ('LOT_AMBIG','TX_GOLD_AMBIG','خاتم مرصع','JEWELRY','21','10','6','2','900','80','20','USD','',0,'',NULL,$now)"""
            )
            v2Sql.execSQL(
                """INSERT INTO gold_disposals (id,transactionId,goldLotId,method,soldGrossWeightGrams,allocatedCostBasis,saleProceeds,realizedProfitLoss,currencyCode,soldAtEpochMs)
                   VALUES ('DISP_AMBIG','TX_GOLD_AMBIG','LOT_AMBIG','FIFO','4','400','450','50','USD',$now)"""
            )

            // Debt + duplicate debt_payments.transactionId ('TX_DPAY_DUP')
            v2Sql.execSQL(
                """INSERT INTO debts (id,transactionId,direction,counterpartyName,counterpartyPhone,companyId,originalAmount,paidAmount,currencyCode,installmentCount,dueDateEpochMs,status,notes,createdAtEpochMs,documentNumber,counterpartyNationalId,witnessName,witnessPhone,handoverMethod,proofSentAtEpochMs,proofConfirmedAtEpochMs,proofConfirmationNote)
                   VALUES ('DEBT_1','TX_DEBT_1','LENT','خالد','0999',NULL,'400','200','USD',1,NULL,'PARTIALLY_PAID','',$now,'DEBT-1','','','','نقداً',NULL,NULL,'')"""
            )
            v2Sql.execSQL(
                """INSERT INTO debt_payments (id,debtId,transactionId,principalPaid,interestOrFeePaid,currencyCode,paidAtEpochMs,note)
                   VALUES ('DPAY_1','DEBT_1','TX_DPAY_DUP','100','0','USD',$now,'دفعة 1')"""
            )
            v2Sql.execSQL(
                """INSERT INTO debt_payments (id,debtId,transactionId,principalPaid,interestOrFeePaid,currencyCode,paidAtEpochMs,note)
                   VALUES ('DPAY_2','DEBT_1','TX_DPAY_DUP','100','0','USD',$now,'دفعة 2')"""
            )

            // Provable Advance (1000 in W1, 200 spent -> 800 remaining) & Collection (600 in W1, 100 refunded -> 500 remaining)
            v2Sql.execSQL(
                """INSERT INTO advances (id,internalNumber,transactionId,companyId,walletId,amount,currencyCode,spentAmount,approvedAmount,returnedAmount,accountantConfirmedBalance,deliveredBy,companyVoucherNumber,description,receivedAtEpochMs,attachmentUri)
                   VALUES ('ADV_1','ADV-001','TX_ADV_1','COMP_A','W1','1000','USD','200','0','0',NULL,'','','',$now,NULL)"""
            )
            v2Sql.execSQL(
                """INSERT INTO collections (id,transactionId,companyId,customerId,customerAccountNumberSnapshot,customerNameSnapshot,customerPhoneSnapshot,amount,currencyCode,walletId,paymentMethod,receiptNumber,description,attachmentUri,handedOverAmount,spentFromCollectionAmount,approvedExpenseAmount,refundedAmount,collectedAtEpochMs)
                   VALUES ('COL_1','TX_COL_1','COMP_A',NULL,'','زبون','','600','USD','W1','CASH','','',NULL,'0','0','0','100',$now)"""
            )
        } finally {
            v2Sql.close()
        }

        // 2. Open with Room at Schema V4 running MIGRATION_2_3 -> MIGRATION_3_4 + integrity triggers
        val migratedDb = HesabatiDatabase.openStagingPlainForTestValidation(context, dbFile)
        try {
            // Verify ZERO _MIGDUP_ mutation on gold_lots and debt_payments
            val lots = migratedDb.personalWealthDao().getAllGoldLots()
            val dupLots = lots.filter { it.id == "LOT_DUP_1" || it.id == "LOT_DUP_2" }
            assertEquals(2, dupLots.size)
            dupLots.forEach {
                assertEquals("Original transactionId MUST be preserved untouched", "TX_GOLD_DUP", it.transactionId)
                assertFalse(it.transactionId.contains("_MIGDUP_"))
            }

            val dpays = migratedDb.personalWealthDao().getAllDebtPaymentsOnce()
            assertEquals(2, dpays.size)
            dpays.forEach {
                assertEquals("Original debt_payment transactionId MUST be preserved", "TX_DPAY_DUP", it.transactionId)
                assertFalse(it.transactionId.contains("_MIGDUP_"))
            }

            // Verify conflicts were logged to integrity_conflicts
            val conflicts = migratedDb.coreAdminDao().getUnresolvedIntegrityConflicts()
            assertTrue("Duplicate gold_lots conflict must be logged", conflicts.any { it.tableName == "gold_lots" && it.conflictType == "LEGACY_DUPLICATE_TRANSACTION_ID" })
            assertTrue("Duplicate debt_payments conflict must be logged", conflicts.any { it.tableName == "debt_payments" && it.conflictType == "LEGACY_DUPLICATE_TRANSACTION_ID" })
            assertTrue("Ambiguous legacy gold weight conflict must be logged", conflicts.any { it.conflictType == "LEGACY_AMBIGUOUS_GOLD_WEIGHT" })

            // Verify exact BigDecimal gold backfill: purchase(900+80+20=1000) - disposal(400) = 600, and hasAmbiguousLegacyWeight = true
            val ambigLot = migratedDb.personalWealthDao().getGoldLotById("LOT_AMBIG")!!
            assertMoneyEq("600", ambigLot.remainingBookCost, "Exact BigDecimal remainingBookCost backfill")
            assertTrue("Ambiguous non-divisible lot must be flagged hasAmbiguousLegacyWeight", ambigLot.hasAmbiguousLegacyWeight)

            // Verify custody_source_wallet_allocations provably backfilled for ADV_1 (800 in W1) and COL_1 (500 in W1)
            val advAllocs = migratedDb.professionalDao().getCustodyWalletAllocationsForSource(FundingSourceType.COMPANY_ADVANCE, "ADV_1")
            assertEquals(1, advAllocs.size)
            assertEquals("W1", advAllocs.first().walletId)
            assertMoneyEq("800", advAllocs.first().remainingAmount)

            val colAllocs = migratedDb.professionalDao().getCustodyWalletAllocationsForSource(FundingSourceType.CUSTOMER_COLLECTION, "COL_1")
            assertEquals(1, colAllocs.size)
            assertEquals("W1", colAllocs.first().walletId)
            assertMoneyEq("500", colAllocs.first().remainingAmount)

            // Verify BEFORE INSERT trigger blocks any NEW duplicate transactionId on gold_lots & debt_payments
            val writable = migratedDb.openHelper.writableDatabase
            try {
                writable.execSQL(
                    """INSERT INTO gold_lots (id,transactionId,label,assetType,karat,originalGrossWeightGrams,remainingGrossWeightGrams,nonGoldWeightGrams,remainingNonGoldWeightGrams,purchasePrice,craftingFee,commission,remainingBookCost,currencyCode,storageLocation,isDivisible,isReversed,hasAmbiguousLegacyWeight,notes,attachmentUri,acquiredAtEpochMs)
                       VALUES ('LOT_NEW_DUP','TX_GOLD_DUP','محاولة تكرار','GOLD_COIN','21','1','1','0','0','50','0','0','50','USD','',1,0,0,'',NULL,$now)"""
                )
                fail("Expected SQLite trigger to block new duplicate gold_lots.transactionId")
            } catch (e: Exception) {
                assertTrue(e.message.orEmpty().contains("DUPLICATE_TRANSACTION_ID_ON_gold_lots") || e.message.orEmpty().contains("ABORT"))
            }

            try {
                writable.execSQL(
                    """INSERT INTO debt_payments (id,debtId,transactionId,principalPaid,interestOrFeePaid,currencyCode,isReversed,paidAtEpochMs,note)
                       VALUES ('DPAY_NEW_DUP','DEBT_1','TX_DPAY_DUP','10','0','USD',0,$now,'مكرر')"""
                )
                fail("Expected SQLite trigger to block new duplicate debt_payments.transactionId")
            } catch (e: Exception) {
                assertTrue(e.message.orEmpty().contains("DUPLICATE_TRANSACTION_ID_ON_debt_payments") || e.message.orEmpty().contains("ABORT"))
            }
        } finally {
            migratedDb.close()
        }
    }

    // =========================================================================
    // GROUP B: IDEMPOTENCY
    // =========================================================================

    @Test
    fun `Group B - Idempotency replays exact original results including post-reversal gold sale and rejects mutated payloads`() = runTest {
        val wallet = repo.createWallet("محفظة رئيسية", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        val compA = repo.createCompany("شركة ألف", "ALP", "USD", "محاسب أ", "")
        val compB = repo.createCompany("شركة باء", "BET", "USD", "محاسب ب", "")
        val now = System.currentTimeMillis()

        repo.postOpeningBalance(PERSONAL_OWNER_ID, null, wallet.id, FundingSourceType.PERSONAL_CASH, bd("5000"), "USD", "افتتاحي", dateEpochMs = now)

        // 1. Debt creation replay + mutated payload rejection
        val debt1 = repo.createDebtWithLedger(
            direction = DebtDirection.LENT, counterpartyName = "عماد", personalWalletId = wallet.id,
            amount = bd("300"), currencyCode = "USD", dateEpochMs = now, idempotencyKey = "IDEM_DEBT_CREATE"
        )
        val debt1Replay = repo.createDebtWithLedger(
            direction = DebtDirection.LENT, counterpartyName = "عماد", personalWalletId = wallet.id,
            amount = bd("300"), currencyCode = "USD", dateEpochMs = now, idempotencyKey = "IDEM_DEBT_CREATE"
        )
        assertEquals(debt1.id, debt1Replay.id)
        try {
            repo.createDebtWithLedger(
                direction = DebtDirection.LENT, counterpartyName = "عماد", personalWalletId = wallet.id,
                amount = bd("350"), currencyCode = "USD", dateEpochMs = now, idempotencyKey = "IDEM_DEBT_CREATE"
            )
            fail("Mutated payload with same idempotencyKey MUST throw AccountingException")
        } catch (_: AccountingException) { /* expected */ }

        // 2. Debt payment replay
        val dpay1 = repo.recordDebtPayment(debt1.id, wallet.id, bd("100"), dateEpochMs = now, idempotencyKey = "IDEM_DPAY_1")
        val dpay1Replay = repo.recordDebtPayment(debt1.id, wallet.id, bd("100"), dateEpochMs = now, idempotencyKey = "IDEM_DPAY_1")
        assertEquals(dpay1.id, dpay1Replay.id)
        assertEquals(1, repo.debtPayments.first().size)

        // 3. Gold sale replay BEFORE and AFTER reversing the gold sale (FIX 21 resultPayload!)
        repo.postGoldPurchase(
            personalWalletId = wallet.id, label = "سبيكة", assetType = GoldAssetType.BULLION,
            karat = bd("24"), grossWeightGrams = bd("10"), purchasePrice = bd("800"),
            currencyCode = "USD", dateEpochMs = now
        )
        val saleRes = repo.postGoldSale(
            personalWalletId = wallet.id, sellGrossWeightGrams = bd("4"), saleProceeds = bd("400"),
            currencyCode = "USD", dateEpochMs = now, idempotencyKey = "IDEM_GOLD_SALE"
        )
        val saleReplay1 = repo.postGoldSale(
            personalWalletId = wallet.id, sellGrossWeightGrams = bd("4"), saleProceeds = bd("400"),
            currencyCode = "USD", dateEpochMs = now, idempotencyKey = "IDEM_GOLD_SALE"
        )
        assertMoneyEq(saleRes.realizedProfitLoss.toPlainString(), saleReplay1.realizedProfitLoss)

        // Reverse the gold sale, then replay the original gold sale key -> MUST return original resultPayload!
        val saleTx = db.ledgerDao().getAllTransactionsOnce().first { it.idempotencyKey == "IDEM_GOLD_SALE" }
        repo.reverseTransaction(saleTx.id, "تصحيح بيع ذهب")
        val saleReplayAfterRev = repo.postGoldSale(
            personalWalletId = wallet.id, sellGrossWeightGrams = bd("4"), saleProceeds = bd("400"),
            currencyCode = "USD", dateEpochMs = now, idempotencyKey = "IDEM_GOLD_SALE"
        )
        assertMoneyEq(saleRes.totalCostBasis.toPlainString(), saleReplayAfterRev.totalCostBasis)
        assertMoneyEq(saleRes.realizedProfitLoss.toPlainString(), saleReplayAfterRev.realizedProfitLoss)

        // 4. Expense split approval replay + Intercompany settlement replay
        repo.postCompanyAdvance(compA.id, wallet.id, bd("1000"), "USD", "سلفة أ", dateEpochMs = now)
        repo.postCompanyAdvance(compB.id, wallet.id, bd("1000"), "USD", "سلفة ب", dateEpochMs = now)
        repo.postCompanyExpense(
            compA.id, "وقود", bd("200"), "USD",
            listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, wallet.id, compA.ownerId, bd("200"))),
            "بنزين", dateEpochMs = now
        )
        val splitA = repo.expenseSplits.first().first()
        val setA1 = repo.settleCompanyExpenseSplit(splitA.id, bd("200"), "محاسب أ", approvalDateEpochMs = now, idempotencyKey = "IDEM_SPLIT_A")
        val setA2 = repo.settleCompanyExpenseSplit(splitA.id, bd("200"), "محاسب أ", approvalDateEpochMs = now, idempotencyKey = "IDEM_SPLIT_A")
        assertEquals(setA1.id, setA2.id)

        // Intercompany expense + settlement replay
        repo.postCompanyExpense(
            compB.id, "شحن", bd("300"), "USD",
            listOf(
                FundingSplit(
                    sourceType = FundingSourceType.OTHER_COMPANY_EXCEPTION,
                    walletId = wallet.id,
                    ownerId = compA.ownerId,
                    amount = bd("300"),
                    otherCompanyId = compA.id,
                    allowIntercompanyException = true,
                    lenderSourceType = FundingSourceType.COMPANY_ADVANCE
                )
            ),
            "دفع من أ لصالح ب", dateEpochMs = now
        )
        val financing = repo.intercompanyFinancings.first().first()
        val icSet1 = repo.settleIntercompanyFinancing(
            financingId = financing.id, debtorWalletId = wallet.id, creditorWalletId = wallet.id,
            debtorSourceType = FundingSourceType.COMPANY_ADVANCE, creditorSourceType = FundingSourceType.COMPANY_ADVANCE,
            amount = bd("150"), dateEpochMs = now, idempotencyKey = "IDEM_IC_SET"
        )
        val icSet2 = repo.settleIntercompanyFinancing(
            financingId = financing.id, debtorWalletId = wallet.id, creditorWalletId = wallet.id,
            debtorSourceType = FundingSourceType.COMPANY_ADVANCE, creditorSourceType = FundingSourceType.COMPANY_ADVANCE,
            amount = bd("150"), dateEpochMs = now, idempotencyKey = "IDEM_IC_SET"
        )
        assertEquals(icSet1.id, icSet2.id)
        assertEquals(1, repo.intercompanySettlements.first().size)

        // 5. Direct duplicate insertTransaction with same idempotencyKey MUST be rejected by SQLite UNIQUE constraint
        val fy = db.coreAdminDao().getOpenFiscalYear()!!
        try {
            db.ledgerDao().insertTransaction(
                FinancialTransactionEntity(
                    documentNumber = "DUP-RAW-1", fiscalYearId = fy.id, transactionType = TransactionType.PERSONAL_INCOME,
                    ownerId = PERSONAL_OWNER_ID, walletId = wallet.id, amount = bd("10"), currencyCode = "USD",
                    description = "مكرر مباشر", idempotencyKey = "IDEM_DEBT_CREATE", transactionDateEpochMs = now
                )
            )
            fail("SQLite UNIQUE index on financial_transactions.idempotencyKey MUST reject duplicate insert")
        } catch (_: Exception) { /* expected SQLiteConstraintException */ }

        val audit = repo.runIntegrityAudit()
        assertEquals(FinancialIntegrityChecker.AuditStatus.HEALTHY, audit.status)
    }

    // =========================================================================
    // GROUP C: CUSTODY & INTERCOMPANY
    // =========================================================================

    @Test
    fun `Group C - Hybrid wallet transfers track custody allocations strictly with zero cross-wallet fallback, enforce intercompany rules, and block closed days`() = runTest {
        val walletA = repo.createWallet("محفظة أ", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        val walletB = repo.createWallet("محفظة ب", WalletType.BANK_ACCOUNT, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        val compA = repo.createCompany("شركة النور", "NOR", "USD", "محاسب أ", "")
        val compB = repo.createCompany("شركة الفجر", "FJR", "USD", "محاسب ب", "")
        val now = System.currentTimeMillis()

        repo.postOpeningBalance(PERSONAL_OWNER_ID, null, walletA.id, FundingSourceType.PERSONAL_CASH, bd("2000"), "USD", "شخصي", dateEpochMs = now)
        repo.postCompanyAdvance(compA.id, walletA.id, bd("1000"), "USD", "سلفة أ في المحفظة أ", dateEpochMs = now)
        repo.postCompanyAdvance(compB.id, walletB.id, bd("1000"), "USD", "سلفة ب في المحفظة ب", dateEpochMs = now)

        // 1. Transfer entire 1000 USD of Company A advance from Wallet A -> Wallet B
        repo.postWalletTransfer(
            ownerId = compA.ownerId, companyId = compA.id, fundingSourceType = FundingSourceType.COMPANY_ADVANCE,
            fromWalletId = walletA.id, toWalletId = walletB.id, amount = bd("1000"), currencyCode = "USD",
            description = "تحويل السلفة للمحفظة ب", dateEpochMs = now
        )

        // Verify CustodySourceWalletAllocation moved completely to Wallet B
        val advA = db.professionalDao().getCompanyAdvancesForCurrency(compA.id, "USD").first()
        val allocs = db.professionalDao().getCustodyWalletAllocationsForSource(FundingSourceType.COMPANY_ADVANCE, advA.id)
        val remInA = allocs.filter { it.walletId == walletA.id }.fold(BigDecimal.ZERO) { acc, x -> acc.add(x.remainingAmount) }
        val remInB = allocs.filter { it.walletId == walletB.id }.fold(BigDecimal.ZERO) { acc, x -> acc.add(x.remainingAmount) }
        assertMoneyEq("0", remInA)
        assertMoneyEq("1000", remInB)

        // 2. Spending from Wallet A MUST be rejected (zero cross-wallet fallback even though Wallet B has 1000!)
        try {
            repo.postCompanyExpense(
                compA.id, "قرطاسية", bd("100"), "USD",
                listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, walletA.id, compA.ownerId, bd("100"))),
                "محاولة صرف من المحفظة الفارغة", dateEpochMs = now
            )
            fail("Expected AccountingException: Wallet A has 0 advance balance and cross-wallet fallback is prohibited")
        } catch (_: AccountingException) { /* expected */ }

        // Spending 200 from Wallet B succeeds
        repo.postCompanyExpense(
            compA.id, "قرطاسية", bd("200"), "USD",
            listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, walletB.id, compA.ownerId, bd("200"))),
            "صرف من المحفظة ب", dateEpochMs = now
        )

        // 3. Intercompany expense: Company A pays 400 from Advance (Wallet B) for Company B
        repo.postCompanyExpense(
            compB.id, "مواد", bd("400"), "USD",
            listOf(
                FundingSplit(
                    sourceType = FundingSourceType.OTHER_COMPANY_EXCEPTION,
                    walletId = walletB.id,
                    ownerId = compA.ownerId,
                    amount = bd("400"),
                    otherCompanyId = compA.id,
                    allowIntercompanyException = true,
                    lenderSourceType = FundingSourceType.COMPANY_ADVANCE
                )
            ),
            "شراء لصالح شركة الفجر من سلفة النور", dateEpochMs = now
        )
        val icSplit = repo.expenseSplits.first().first { it.sourceType == FundingSourceType.OTHER_COMPANY_EXCEPTION }
        val financing = repo.intercompanyFinancings.first().first()

        // FIX 25: settleCompanyExpenseSplit MUST reject OTHER_COMPANY_EXCEPTION!
        try {
            repo.settleCompanyExpenseSplit(icSplit.id, bd("400"), "محاسب ب", approvalDateEpochMs = now)
            fail("settleCompanyExpenseSplit MUST reject OTHER_COMPANY_EXCEPTION")
        } catch (_: AccountingException) { /* expected */ }

        // Approve intercompany financing -> reverse approval -> re-approve
        val icApproval1 = repo.approveIntercompanyFinancing(financing.id, bd("400"), "محاسب ب", approvalDateEpochMs = now)
        assertEquals(SettlementType.INTERCOMPANY_APPROVAL, icApproval1.settlementType)
        assertNull(icApproval1.transactionId)

        val reversedApproval = repo.reverseIntercompanyApproval(icApproval1.id, "تصحيح اعتماد")
        assertTrue(reversedApproval.isReversed)
        assertMoneyEq("0", db.professionalDao().getIntercompanyFinancingById(financing.id)!!.approvedAmount)

        val icApproval2 = repo.approveIntercompanyFinancing(financing.id, bd("400"), "محاسب ب", approvalDateEpochMs = now)
        assertMoneyEq("400", db.professionalDao().getIntercompanyFinancingById(financing.id)!!.approvedAmount)

        // FIX 23: creditorSourceType mismatch MUST be rejected
        try {
            repo.settleIntercompanyFinancing(
                financingId = financing.id, debtorWalletId = walletB.id, creditorWalletId = walletB.id,
                debtorSourceType = FundingSourceType.COMPANY_ADVANCE,
                creditorSourceType = FundingSourceType.CUSTOMER_COLLECTION,
                amount = bd("200"), dateEpochMs = now
            )
            fail("Expected AccountingException on creditorSourceType mismatch")
        } catch (_: AccountingException) { /* expected */ }

        // Valid partial intercompany cash settlement (200 USD)
        val icCashSet = repo.settleIntercompanyFinancing(
            financingId = financing.id, debtorWalletId = walletB.id, creditorWalletId = walletB.id,
            debtorSourceType = FundingSourceType.COMPANY_ADVANCE,
            creditorSourceType = FundingSourceType.COMPANY_ADVANCE,
            amount = bd("200"), dateEpochMs = now
        )
        assertMoneyEq("200", db.professionalDao().getIntercompanyFinancingById(financing.id)!!.settledAmount)

        // Attempting to reverse approval while dependent cash settlement exists MUST be blocked!
        try {
            repo.reverseIntercompanyApproval(icApproval2.id, "محاولة إلغاء غير صالحة")
            fail("Expected AccountingException when reversing approval with dependent cash settlement")
        } catch (_: AccountingException) { /* expected */ }

        // Reverse cash settlement -> restores financing.settledAmount to 0 and restores custody allocations!
        repo.reverseTransaction(icCashSet.settlementTransactionId, "عكس تسوية بين شركات")
        assertMoneyEq("0", db.professionalDao().getIntercompanyFinancingById(financing.id)!!.settledAmount)

        // 4. Personal-funded company expense approval & non-transactional reversal
        repo.postCompanyExpense(
            compA.id, "ضيافة", bd("120"), "USD",
            listOf(FundingSplit(FundingSourceType.PERSONAL_CASH, walletA.id, PERSONAL_OWNER_ID, bd("120"))),
            "ضيافة من الشخصي", dateEpochMs = now
        )
        val personalSplit = repo.expenseSplits.first().first { it.sourceType == FundingSourceType.PERSONAL_CASH }
        val pApproval = repo.settleCompanyExpenseSplit(personalSplit.id, bd("120"), "محاسب أ", approvalDateEpochMs = now)
        assertEquals(SettlementType.PERSONAL_EXPENSE_APPROVAL, pApproval.settlementType)
        assertNull(pApproval.transactionId)

        val revPApproval = repo.reversePersonalExpenseApproval(pApproval.id, "مراجعة فاتورة")
        assertTrue(revPApproval.isReversed)
        assertMoneyEq("0", db.professionalDao().getExpenseSplitById(personalSplit.id)!!.approvedAmount)

        // 5. Daily closing on Company A blocks intercompany operations affecting Company A
        val dayKey = HesabatiRepository.transactionDateKey(now)
        repo.saveDailyClosing(compA.id, dayKey, "فتح", "إغلاق أ")
        try {
            repo.settleIntercompanyFinancing(
                financingId = financing.id, debtorWalletId = walletB.id, creditorWalletId = walletB.id,
                debtorSourceType = FundingSourceType.COMPANY_ADVANCE,
                creditorSourceType = FundingSourceType.COMPANY_ADVANCE,
                amount = bd("100"), dateEpochMs = now
            )
            fail("Expected AccountingException because lender company A's day is closed")
        } catch (_: AccountingException) { /* expected */ }

        val audit = repo.runIntegrityAudit()
        assertEquals(FinancialIntegrityChecker.AuditStatus.HEALTHY, audit.status)
    }

    // =========================================================================
    // GROUP D: REVERSAL
    // =========================================================================

    @Test
    fun `Group D - Reversals restore mirrors and custody allocations, preserve settlement items, guard negative cash and savings, and flag legacy custody salary`() = runTest {
        val wallet = repo.createWallet("صندوق العمل", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
        val company = repo.createCompany("شركة السند", "SND", "USD", "محاسب السند", "")
        val now = System.currentTimeMillis()

        repo.postOpeningBalance(PERSONAL_OWNER_ID, null, wallet.id, FundingSourceType.PERSONAL_CASH, bd("1000"), "USD", "افتتاحي", dateEpochMs = now)
        repo.postCompanyAdvance(company.id, wallet.id, bd("800"), "USD", "سلفة", dateEpochMs = now)

        // 1. Customer collection + Customer refund -> reverse refund -> restores collection.remainingCash
        repo.postCustomerCollection(company.id, null, "زبون س", "", "", wallet.id, bd("500"), "USD", dateEpochMs = now)
        val col = repo.collections.first().first()
        val refundTx = repo.postCustomerRefund(company.id, col.id, wallet.id, bd("150"), "رد جزئي", dateEpochMs = now)
        assertMoneyEq("350", db.professionalDao().getCollectionById(col.id)!!.remainingCash)

        repo.reverseTransaction(refundTx.id, "إلغاء الرد")
        assertMoneyEq("500", db.professionalDao().getCollectionById(col.id)!!.remainingCash)

        // 2. Custody-funded salary -> reverse -> restores Advance.returnedAmount & custody allocation
        val salTx = repo.postSalaryOrBonus(
            personalWalletId = wallet.id, amount = bd("200"), currencyCode = "USD", isBonus = false,
            description = "راتب من السلفة", fromCompanyId = company.id, fromCompanyWalletId = wallet.id,
            fromCompanySourceType = FundingSourceType.COMPANY_ADVANCE, dateEpochMs = now
        )
        assertMoneyEq("600", db.professionalDao().getCompanyAdvancesForCurrency(company.id, "USD").first().remainingCash)

        repo.reverseTransaction(salTx.id, "عكس راتب عهدة")
        assertMoneyEq("800", db.professionalDao().getCompanyAdvancesForCurrency(company.id, "USD").first().remainingCash)

        // 3. Reverse debt payment -> restores debt status & paidAmount
        val debt = repo.createDebtWithLedger(DebtDirection.LENT, "مازن", personalWalletId = wallet.id, amount = bd("300"), currencyCode = "USD", dateEpochMs = now)
        val dpay = repo.recordDebtPayment(debt.id, wallet.id, bd("300"), dateEpochMs = now)
        assertEquals(DebtStatus.PAID, db.personalWealthDao().getDebtById(debt.id)!!.status)
        repo.reverseTransaction(dpay.transactionId, "عكس سداد خاطئ")
        val debtAfterRev = db.personalWealthDao().getDebtById(debt.id)!!
        assertEquals(DebtStatus.ACTIVE, debtAfterRev.status)
        assertMoneyEq("0", debtAfterRev.paidAmount)

        // 4. Reverse gold sale -> restores gold lot weight & remainingBookCost
        val goldLot = repo.postGoldPurchase(
            personalWalletId = wallet.id, label = "ليرة", assetType = GoldAssetType.GOLD_COIN,
            karat = bd("21"), grossWeightGrams = bd("8"), purchasePrice = bd("400"), currencyCode = "USD",
            dateEpochMs = now, isDivisible = true
        )
        repo.postGoldSale(wallet.id, bd("4"), bd("250"), "USD", dateEpochMs = now, idempotencyKey = "GOLD_SALE_REV_TEST")
        assertMoneyEq("4", db.personalWealthDao().getGoldLotById(goldLot.id)!!.remainingGrossWeightGrams)
        val goldSaleTx = db.ledgerDao().getAllTransactionsOnce().first { it.idempotencyKey == "GOLD_SALE_REV_TEST" }
        repo.reverseTransaction(goldSaleTx.id, "إلغاء بيع ذهب")
        val lotAfterRev = db.personalWealthDao().getGoldLotById(goldLot.id)!!
        assertMoneyEq("8", lotAfterRev.remainingGrossWeightGrams)
        assertMoneyEq("400", lotAfterRev.remainingBookCost)

        // 5. Reverse Settlement (COMPANY_ADVANCE approval) -> MUST preserve SettlementItemEntity rows (FIX 27)!
        repo.postCompanyExpense(
            company.id, "صيانة", bd("100"), "USD",
            listOf(FundingSplit(FundingSourceType.COMPANY_ADVANCE, wallet.id, company.ownerId, bd("100"))),
            "صيانة", dateEpochMs = now
        )
        val split = repo.expenseSplits.first().first()
        val settlement = repo.settleCompanyExpenseSplit(split.id, bd("100"), "محاسب", approvalDateEpochMs = now)
        assertEquals(1, db.professionalDao().getSettlementItems(settlement.id).size)
        repo.reverseTransaction(settlement.transactionId!!, "عكس اعتماد")
        assertTrue(db.professionalDao().getSettlementById(settlement.id)!!.isReversed)
        assertEquals("SettlementItemEntity rows MUST survive settlement reversal!", 1, db.professionalDao().getSettlementItems(settlement.id).size)

        // 6. Reverse inflow that would break savings coverage OR cause negative cash MUST be rejected WITHOUT auto-releasing savings (FIX 29)
        val incTx = repo.postPersonalIncome(wallet.id, bd("500"), "USD", "cat_other", "دخل إضافي", dateEpochMs = now)
        val currentPersonalCash = LedgerBalanceCalculator.computeAccountBalance(
            AccountRole.CASH, PERSONAL_OWNER_ID, "USD", repo.getAllPostedLinesSnapshot().map { it.toDraft() }
        )
        val goal = SavingGoalEntity(name = "هدف طوارئ", targetAmount = currentPersonalCash, currencyCode = "USD")
        repo.upsertSavingGoal(goal)
        repo.allocateToSavingGoal(goal.id, currentPersonalCash, "تخصيص كامل النقد")

        try {
            repo.reverseTransaction(incTx.id, "محاولة عكس تكسر تغطية الادخار")
            fail("Expected AccountingException when reversal would violate personal savings coverage")
        } catch (_: AccountingException) { /* expected */ }
        // Confirm savings were NOT silently auto-released!
        assertMoneyEq(currentPersonalCash.toPlainString(), db.personalWealthDao().getSavingGoalById(goal.id)!!.allocatedAmount)

        // Release savings, spend almost everything, then attempt reversing incTx -> MUST fail on negative cash!
        repo.releaseFromSavingGoal(goal.id, currentPersonalCash, "فك التخصيص للاختبار")
        repo.postPersonalExpense(wallet.id, currentPersonalCash.subtract(bd("10")), "USD", "cat_other", null, "مصروف كبير", dateEpochMs = now)
        try {
            repo.reverseTransaction(incTx.id, "محاولة عكس تسبب نقداً سالباً")
            fail("Expected AccountingException when reversal would cause negative cash")
        } catch (_: AccountingException) { /* expected */ }

        // 7. Legacy custody salary missing CUSTODY_SALARY allocation rows MUST block reversal AND log IntegrityConflictEntity (FIX 28)
        val legacySalTx = repo.postSalaryOrBonus(
            personalWalletId = wallet.id, amount = bd("100"), currencyCode = "USD", isBonus = false,
            description = "راتب عهدة قديم", fromCompanyId = company.id, fromCompanyWalletId = wallet.id,
            fromCompanySourceType = FundingSourceType.COMPANY_ADVANCE, dateEpochMs = now
        )
        db.openHelper.writableDatabase.execSQL(
            "DELETE FROM transaction_allocations WHERE transactionId = ? AND allocationKind = 'CUSTODY_SALARY'",
            arrayOf(legacySalTx.id)
        )
        try {
            repo.reverseTransaction(legacySalTx.id, "محاولة عكس راتب قديم بدون تخصيص")
            fail("Expected AccountingException when CUSTODY_SALARY allocation rows are missing")
        } catch (_: AccountingException) { /* expected */ }
        val conflicts = db.coreAdminDao().getUnresolvedIntegrityConflicts()
        assertTrue(
            "Missing CUSTODY_SALARY allocation MUST log IntegrityConflictEntity",
            conflicts.any { it.conflictType == "MISSING_SALARY_CUSTODY_ALLOCATION" && it.recordId == legacySalTx.id }
        )
    }

    // =========================================================================
    // GROUP E: MULTI-CURRENCY
    // =========================================================================

    @Test
    fun `Group E - Multi-currency supports historical FX asOfEpochMs, 0 and 3 decimal precision, multi-currency gold, company custody FX guard, and FY closing`() = runTest {
        val dbFile = createTempDbFile("multicurrency_fy_close")
        val fileDb = HesabatiDatabase.openStagingPlainForTestValidation(context, dbFile)
        val openedDbs = mutableListOf(fileDb)
        val coordinator = DatabaseMaintenanceCoordinator(
            initialDatabase = fileDb,
            databaseFactory = { HesabatiDatabase.openStagingPlainForTestValidation(context, dbFile).also { openedDbs += it } }
        )
        val fileRepo = HesabatiRepository(fileDb, coordinator, coordinator.currentGeneration())
        val security = SecurityManager(context)
        val backupEngine = BackupEngine(context, fileDb, security, coordinator)

        try {
            fileRepo.ensureInitialized()
            val t2 = System.currentTimeMillis()
            val t1 = t2 - 86_400_000L

            fileRepo.addCustomCurrency("JPY", "ين ياباني", "Japanese Yen", "¥", 0, "1000,5000,10000")
            if (fileDb.coreAdminDao().getCurrencyByCode("KWD") == null) {
                fileRepo.addCustomCurrency("KWD", "دينار كويتي", "Kuwaiti Dinar", "د.ك", 3, "1,5,10,20")
            }

            val wUsd = fileRepo.createWallet("محفظة دولار", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))
            val wEur = fileRepo.createWallet("محفظة يورو", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "EUR", listOf(PERSONAL_OWNER_ID))
            val wTry = fileRepo.createWallet("محفظة تركي", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "TRY", listOf(PERSONAL_OWNER_ID))
            val wJpy = fileRepo.createWallet("محفظة ين", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "JPY", listOf(PERSONAL_OWNER_ID))
            val wKwd = fileRepo.createWallet("محفظة دينار", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "KWD", listOf(PERSONAL_OWNER_ID))
            val company = fileRepo.createCompany("شركة دولية", "INT", "USD", "محاسب", "")

            // Seed historical FX rates at t1 and a different rate later at t2
            fileDb.coreAdminDao().insertExchangeRate(ExchangeRateEntity(fromCurrency = "EUR", toCurrency = "USD", rate = bd("1.10"), effectiveDateEpochMs = t1))
            fileDb.coreAdminDao().insertExchangeRate(ExchangeRateEntity(fromCurrency = "EUR", toCurrency = "USD", rate = bd("1.50"), effectiveDateEpochMs = t2))
            fileDb.coreAdminDao().insertExchangeRate(ExchangeRateEntity(fromCurrency = "TRY", toCurrency = "USD", rate = bd("0.03"), effectiveDateEpochMs = t1))
            fileDb.coreAdminDao().insertExchangeRate(ExchangeRateEntity(fromCurrency = "JPY", toCurrency = "USD", rate = bd("0.0067"), effectiveDateEpochMs = t1))
            fileDb.coreAdminDao().insertExchangeRate(ExchangeRateEntity(fromCurrency = "KWD", toCurrency = "USD", rate = bd("3.25"), effectiveDateEpochMs = t1))

            // 1. Historical FX asOfEpochMs: EUR -> TRY at t1 MUST use 1.10 EUR/USD (= 110 USD), NOT later 1.50 (= 150 USD)!
            fileRepo.postOpeningBalance(PERSONAL_OWNER_ID, null, wEur.id, FundingSourceType.PERSONAL_CASH, bd("500"), "EUR", "افتتاحي يورو", dateEpochMs = t1)
            val fxTx = fileRepo.postFxExchange(
                ownerId = PERSONAL_OWNER_ID, fromWalletId = wEur.id, toWalletId = wTry.id,
                soldAmount = bd("100"), soldCurrency = "EUR", boughtAmount = bd("3600"), boughtCurrency = "TRY",
                functionalCurrency = "USD", dateEpochMs = t1
            )
            val fxLines = getJournalLinesForTx(fileDb, fxTx.id)
            assertTrue(
                "Historical FX at t1 must value 100 EUR at 110.00 USD (not later 150.00)",
                fxLines.isNotEmpty() && fxLines.all { it.functionalDebit.add(it.functionalCredit).compareTo(bd("110")) == 0 }
            )

            // 2. Non-2-decimal currencies: 3-decimal KWD and 0-decimal JPY preserved accurately
            fileRepo.postOpeningBalance(PERSONAL_OWNER_ID, null, wKwd.id, FundingSourceType.PERSONAL_CASH, bd("100.000"), "KWD", "دينار", dateEpochMs = t1)
            fileRepo.postPersonalExpense(wKwd.id, bd("12.345"), "KWD", "cat_food", null, "مصروف 3 خانات", dateEpochMs = t1)
            val kwdBal = LedgerBalanceCalculator.computeAccountBalance(
                AccountRole.CASH, PERSONAL_OWNER_ID, "KWD", fileRepo.getAllPostedLinesSnapshot().map { it.toDraft() }
            )
            assertMoneyEq("87.655", kwdBal, "3-decimal KWD balance MUST not be truncated to 2 decimals")

            fileRepo.postOpeningBalance(PERSONAL_OWNER_ID, null, wJpy.id, FundingSourceType.PERSONAL_CASH, bd("10000"), "JPY", "ين", dateEpochMs = t1)
            fileRepo.postPersonalExpense(wJpy.id, bd("1250"), "JPY", "cat_food", null, "مصروف ين", dateEpochMs = t1)
            val jpyBal = LedgerBalanceCalculator.computeAccountBalance(
                AccountRole.CASH, PERSONAL_OWNER_ID, "JPY", fileRepo.getAllPostedLinesSnapshot().map { it.toDraft() }
            )
            assertMoneyEq("8750", jpyBal, "0-decimal JPY balance")

            // 3. Multi-lot multi-currency gold sale (bought in USD across 3 lots, sold in EUR at 0.90 EUR/USD)
            fileRepo.postOpeningBalance(PERSONAL_OWNER_ID, null, wUsd.id, FundingSourceType.PERSONAL_CASH, bd("1000"), "USD", "دولار", dateEpochMs = t1)
            repeat(3) { i ->
                fileRepo.postGoldPurchase(
                    personalWalletId = wUsd.id, label = "ليرة $i", assetType = GoldAssetType.GOLD_COIN,
                    karat = bd("21"), grossWeightGrams = bd("1"), purchasePrice = bd("33.33"),
                    currencyCode = "USD", dateEpochMs = t1, isDivisible = true
                )
            }
            val goldSaleRes = fileRepo.postGoldSale(
                personalWalletId = wEur.id, sellGrossWeightGrams = bd("3"), saleProceeds = bd("100.00"),
                currencyCode = "EUR", acquisitionCurrencyCode = "USD", manualFxRateToProceeds = bd("0.90"),
                dateEpochMs = t1, idempotencyKey = "MULTI_CUR_GOLD_SALE"
            )
            val disposals = fileDb.personalWealthDao().getAllGoldDisposalsOnce().filter { !it.isReversed }
            val sumProceeds = disposals.fold(BigDecimal.ZERO) { acc, d -> acc.add(d.saleProceeds) }
            val sumRealized = disposals.fold(BigDecimal.ZERO) { acc, d -> acc.add(d.realizedProfitLoss) }
            assertMoneyEq("100.00", sumProceeds, "Sum of disposal proceeds must equal exact saleProceeds")
            assertMoneyEq(goldSaleRes.realizedProfitLoss.toPlainString(), sumRealized, "Sum of disposal P/L must match result P/L")

            // 4. Company custody FX cleanly rejected (FIX 38)
            fileRepo.postCompanyAdvance(company.id, wUsd.id, bd("500"), "USD", "سلفة", dateEpochMs = t1)
            try {
                fileRepo.postFxExchange(
                    ownerId = company.ownerId, fromWalletId = wUsd.id, toWalletId = wEur.id,
                    soldAmount = bd("100"), soldCurrency = "USD", boughtAmount = bd("90"), boughtCurrency = "EUR",
                    dateEpochMs = t1
                )
                fail("Expected AccountingException rejecting company custody FX")
            } catch (_: AccountingException) { /* expected */ }

            // 5. Multi-currency Fiscal Year closing under single lock (FIX 13 & FIX 33) — NO deadlock, temporary accounts zeroed!
            val openFy = fileDb.coreAdminDao().getOpenFiscalYear()!!
            val closing = fileRepo.closeFiscalYearWithBackup(openFy.id, "StrongFY#2026", backupEngine)
            assertTrue(File(closing.preClosingBackupPath).exists())
            tempFilesToClean += File(closing.preClosingBackupPath)

            val linesAfterClose = fileRepo.getAllPostedLinesSnapshot().map { it.toDraft() }
            assertTrue("Trial balance MUST remain balanced after multi-currency FY closing", JournalValidator.isTrialBalanceBalanced(linesAfterClose))
            val closingTx = fileDb.ledgerDao().getAllTransactionsOnce().firstOrNull { it.documentNumber.startsWith("YCL") }
            assertNotNull("Fiscal year closing transaction must be posted", closingTx)
            val closingLines = getJournalLinesForTx(fileDb, closingTx!!.id)
            assertTrue("Multi-currency FY closing must close temporary accounts into RETAINED_EARNINGS", closingLines.any { it.accountRole == AccountRole.RETAINED_EARNINGS })

            val finalAudit = fileRepo.runIntegrityAudit()
            assertEquals(FinancialIntegrityChecker.AuditStatus.HEALTHY, finalAudit.status)
        } finally {
            openedDbs.distinct().forEach { d -> runCatching { d.close() } }
        }
    }

    // =========================================================================
    // GROUP F: BACKUP & RESTORE (FAILURE INJECTION, RECOVERY, STALE GEN, RETENTION)
    // =========================================================================

    @Test
    fun `Group F - Backup Format v3, wrong passphrase, tampering, failure injection rollback, startup crash recovery, stale repo generation, and 7-4-12 retention`() = runTest {
        val dbFile = createTempDbFile("backup_restore_v3")
        val initialDb = HesabatiDatabase.openStagingPlainForTestValidation(context, dbFile)
        val openedDbs = mutableListOf(initialDb)
        var latestDb: HesabatiDatabase = initialDb
        var latestGen: Long = 1L

        val coordinator = DatabaseMaintenanceCoordinator(
            initialDatabase = initialDb,
            databaseFactory = {
                HesabatiDatabase.openStagingPlainForTestValidation(context, dbFile).also { openedDbs += it }
            },
            onDatabaseReplaced = { newDb, newGen ->
                latestDb = newDb
                latestGen = newGen
            }
        )
        val security = SecurityManager(context)
        val recovery = RestoreRecoveryCoordinator(context, security)
        recovery.clearJournalAndArtifacts()

        val initialGen = coordinator.currentGeneration()
        val oldRepo = HesabatiRepository(initialDb, coordinator, initialGen)
        val backupEngine = BackupEngine(context, initialDb, security, coordinator, recovery)

        try {
            oldRepo.ensureInitialized()
            security.setEvaluationCurrency("EUR")
            val wallet = oldRepo.createWallet("محفظة النسخ", WalletType.POCKET_CASH, WalletAccessMode.SHARED, "USD", listOf(PERSONAL_OWNER_ID))

            // Create an app-managed attachment AND reference an external content:// attachment
            val attDir = File(context.filesDir, "attachments").apply { mkdirs() }
            val localAtt = File(attDir, "receipt_test_${UUID.randomUUID().toString().take(6)}.txt").apply {
                writeText("RECEIPT_PAYLOAD_ORIGINAL_2026")
            }
            tempFilesToClean += localAtt

            val origTx = oldRepo.postOpeningBalance(PERSONAL_OWNER_ID, null, wallet.id, FundingSourceType.PERSONAL_CASH, bd("2500"), "USD", "رصيد قبل النسخ")
            initialDb.openHelper.writableDatabase.execSQL(
                "UPDATE financial_transactions SET attachmentUri = ? WHERE id = ?",
                arrayOf(localAtt.absolutePath, origTx.id)
            )
            val extTx = oldRepo.postPersonalIncome(wallet.id, bd("100"), "USD", "cat_other", "حركة بمرفق خارجي")
            initialDb.openHelper.writableDatabase.execSQL(
                "UPDATE financial_transactions SET attachmentUri = ? WHERE id = ?",
                arrayOf("content://media/external/images/media/999", extTx.id)
            )

            // 1. Create Format v3 Backup
            val pass = "HesabatiPass#2026"
            val backupRecord = backupEngine.createLocalBackup(pass, tier = "MANUAL", retentionTags = "MANUAL")
            val backupFile = File(backupRecord.filePath)
            tempFilesToClean += backupFile
            assertTrue(backupFile.exists() && backupFile.length() > 0L)

            // 2. Reject wrong recovery passphrase
            val wrongPassRes = backupEngine.restoreFromEncryptedFile(
                encryptedFile = backupFile,
                recoveryPassphrase = "WrongPass#9999"
            )
            assertTrue("Wrong passphrase MUST fail restore", wrongPassRes.isFailure)

            // 3. Reject corrupted/tampered backup archive
            val tamperedFile = File(context.cacheDir, "tampered_${UUID.randomUUID()}.hesabati-backup")
            tempFilesToClean += tamperedFile
            val rawBytes = backupFile.readBytes()
            rawBytes[rawBytes.size - 10] = (rawBytes[rawBytes.size - 10].toInt() xor 0x55).toByte()
            tamperedFile.writeBytes(rawBytes)
            val tamperedRes = backupEngine.restoreFromEncryptedFile(
                encryptedFile = tamperedFile,
                recoveryPassphrase = pass
            )
            assertTrue("Tampered backup MUST fail GCM authentication", tamperedRes.isFailure)

            // Mutate live DB, prefs, and delete local attachment to verify restore brings everything back
            oldRepo.postPersonalExpense(wallet.id, bd("500"), "USD", "cat_other", null, "مصروف بعد النسخ سيتم التراجع عنه")
            security.setEvaluationCurrency("TRY")
            localAtt.delete()
            assertFalse(localAtt.exists())

            // 4. Failure Injection: AFTER_DB_SWAP_BEFORE_KEY_SWAP -> rolls back cleanly to pre-restore state!
            val inj1 = backupEngine.restoreFromEncryptedFile(
                encryptedFile = backupFile,
                recoveryPassphrase = pass,
                failureInjectionPoint = RestoreFailureInjectionPoint.AFTER_DB_SWAP_BEFORE_KEY_SWAP
            )
            assertTrue("Failure injection AFTER_DB_SWAP_BEFORE_KEY_SWAP MUST fail restore and roll back", inj1.isFailure)
            assertFalse("Journal must be cleared after verified rollback", recovery.hasIncompleteRestore())
            assertEquals(3, coordinator.currentDatabase().ledgerDao().getAllTransactionsOnce().size)

            // 5. Failure Injection: AFTER_KEY_SWAP_BEFORE_VERIFY -> rolls back cleanly
            val inj2 = backupEngine.restoreFromEncryptedFile(
                encryptedFile = backupFile,
                recoveryPassphrase = pass,
                failureInjectionPoint = RestoreFailureInjectionPoint.AFTER_KEY_SWAP_BEFORE_VERIFY
            )
            assertTrue("Failure injection AFTER_KEY_SWAP_BEFORE_VERIFY MUST fail restore and roll back", inj2.isFailure)
            assertFalse(recovery.hasIncompleteRestore())

            // 6. Failure Injection: DURING_VERIFY_OPEN -> rolls back cleanly
            val inj3 = backupEngine.restoreFromEncryptedFile(
                encryptedFile = backupFile,
                recoveryPassphrase = pass,
                failureInjectionPoint = RestoreFailureInjectionPoint.DURING_VERIFY_OPEN
            )
            assertTrue("Failure injection DURING_VERIFY_OPEN MUST fail restore and roll back", inj3.isFailure)
            assertFalse(recovery.hasIncompleteRestore())

            // 7. Startup Crash Recovery simulation (journal left at DATABASE_SWAPPED before process died)
            // Use a dedicated un-held file copy so Windows NTFS doesn't block ATOMIC_MOVE on an open SQLite handle.
            val simLiveFile = File(dbFile.parentFile, "${dbFile.name}.sim_live")
            val rollbackCopy = File(dbFile.parentFile, "${dbFile.name}.rollback_sim")
            tempFilesToClean += simLiveFile
            tempFilesToClean += rollbackCopy
            recovery.copyWithSync(dbFile, simLiveFile)
            recovery.copyWithSync(dbFile, rollbackCopy)
            recovery.writeJournalAtomically(
                RestoreRecoveryJournal(
                    operationId = "SIM_CRASH_1",
                    stage = RestoreStage.DATABASE_SWAPPED,
                    liveDatabasePath = simLiveFile.absolutePath,
                    stagingDatabasePath = File(dbFile.parentFile, "nonexistent_stage.db").absolutePath,
                    rollbackDatabasePath = rollbackCopy.absolutePath,
                    databaseChecksum = "MISMATCH_FORCES_ROLLBACK",
                    createdAtEpochMs = System.currentTimeMillis(),
                    isPlainTestDb = true
                )
            )
            assertTrue(recovery.hasIncompleteRestore())
            val startupOutcome = recovery.recoverInterruptedRestore { candidateFile, keyBytes, isPlain ->
                backupEngine.validateStagedDatabase(candidateFile, keyBytes, isPlain)
            }
            assertTrue("Startup crash recovery must roll back cleanly (was: $startupOutcome)", startupOutcome is RecoveryOutcome.RolledBackToPrevious)
            assertFalse("Journal must be cleared after verified startup rollback", recovery.hasIncompleteRestore())

            // 8. Clean End-to-End Restore of Format v3 Backup -> restores DB, prefs, attachment, flags external URI, and bumps generation!
            val restoreRes = backupEngine.restoreFromEncryptedFile(
                encryptedFile = backupFile,
                recoveryPassphrase = pass
            )
            assertTrue("Clean Format v3 restore MUST succeed: ${restoreRes.exceptionOrNull()?.message}", restoreRes.isSuccess)
            val msg = restoreRes.getOrThrow()
            assertEquals("Financial preferences must be restored to EUR", "EUR", security.preferencesFlow.first().evaluationCurrency)
            assertTrue("App-managed attachment must be restored", localAtt.exists())
            assertEquals("RECEIPT_PAYLOAD_ORIGINAL_2026", localAtt.readText())
            assertTrue(
                "Restore message must warn about unrecoverable external content:// attachment",
                msg.contains("مرفقات خارجية")
            )
            assertEquals("Post-backup expense must be gone after restore", 2, latestDb.ledgerDao().getAllTransactionsOnce().size)
            assertTrue("Generation must increment after restore", latestGen > initialGen)

            // 9. Stale Repository Generation Guard (FIX 12): calling oldRepo MUST throw StaleDatabaseGenerationException!
            try {
                oldRepo.postPersonalIncome(wallet.id, bd("50"), "USD", "cat_other", "محاولة كتابة من مستودع قديم")
                fail("Stale HesabatiRepository MUST throw StaleDatabaseGenerationException after restore")
            } catch (_: StaleDatabaseGenerationException) { /* expected */ }

            // Fresh repository with latestGen works cleanly
            val newRepo = HesabatiRepository(latestDb, coordinator, latestGen)
            newRepo.postPersonalIncome(wallet.id, bd("50"), "USD", "cat_other", "حركة بعد الاستعادة")

            // 10. Multi-tier Retention Policy 7 DAILY / 4 WEEKLY / 12 MONTHLY + Protected Tags (FIX 18)
            val retDir = File(context.cacheDir, "retention_${UUID.randomUUID().toString().take(6)}").apply { mkdirs() }
            tempFilesToClean += retDir
            val closingDao = latestDb.closingReportingDao()
            closingDao.getAllBackupHistory().forEach { closingDao.deleteBackupHistory(it.id) }

            var ts = 1_760_000_000_000L
            suspend fun insertFakeBackup(id: String, tier: String, tags: String, cloudStatus: String = BackupEngine.CLOUD_STATUS_LOCAL_ONLY) {
                ts += 1000L
                val f = File(retDir, "$id.hesabati-backup").apply { writeBytes(byteArrayOf(1, 2, 3)) }
                closingDao.insertBackupHistory(
                    BackupHistoryEntity(
                        id = id, fileName = "$id.hesabati-backup", filePath = f.absolutePath,
                        sizeBytes = 3L, checksumSha256 = "abc", tier = tier, destination = "LOCAL",
                        cloudExportStatus = cloudStatus, retentionTags = tags, createdAtEpochMs = ts
                    )
                )
            }

            repeat(10) { i -> insertFakeBackup("daily_$i", "DAILY", "DAILY") }
            repeat(6) { i -> insertFakeBackup("weekly_$i", "WEEKLY", "WEEKLY") }
            repeat(14) { i -> insertFakeBackup("monthly_$i", "MONTHLY", "MONTHLY") }
            insertFakeBackup("manual_1", "MANUAL", "MANUAL")
            insertFakeBackup("preclose_1", "PRE_CLOSING", "PRE_CLOSING")
            insertFakeBackup("pending_cloud_1", "DAILY", "DAILY", BackupEngine.CLOUD_STATUS_PENDING)

            backupEngine.enforceRetentionPolicy(latestDb)
            val remaining = closingDao.getAllBackupHistory()
            val remainingIds = remaining.map { it.id }.toSet()

            assertTrue("MANUAL must be protected", "manual_1" in remainingIds)
            assertTrue("PRE_CLOSING must be protected", "preclose_1" in remainingIds)
            assertTrue("CLOUD_PENDING must be protected", "pending_cloud_1" in remainingIds)
            assertEquals(4, remaining.count { it.tier == "WEEKLY" })
            assertEquals(12, remaining.count { it.tier == "MONTHLY" })
            assertFalse("Oldest daily_0 must be pruned", "daily_0" in remainingIds)
            assertFalse("Oldest weekly_0 must be pruned", "weekly_0" in remainingIds)
            assertFalse("Oldest monthly_0 must be pruned", "monthly_0" in remainingIds)
            assertTrue("Newest weekly_5 must be kept", "weekly_5" in remainingIds)
            assertTrue("Newest monthly_13 must be kept", "monthly_13" in remainingIds)
            val (_, multiTags) = BackupEngine.computeRetentionTagsForDate(LocalDate.of(2026, 2, 1))
            assertEquals("DAILY,WEEKLY,MONTHLY", multiTags)
        } finally {
            recovery.clearJournalAndArtifacts()
            openedDbs.distinct().forEach { d -> runCatching { d.close() } }
        }
    }

    // =========================================================================
    // HELPER: EXACT V2 SCHEMA DOWNGRADE FOR GROUP A MIGRATION TEST
    // =========================================================================

    private fun downgradeSchemaToExactV2(sql: SQLiteDatabase) {
        sql.execSQL("PRAGMA foreign_keys = OFF")
        // Drop triggers added in V4 & V6
        listOf("gold_lots", "debt_payments", "debts").forEach { tbl ->
            sql.execSQL("DROP TRIGGER IF EXISTS `trg_${tbl}_unique_tx_insert`")
            sql.execSQL("DROP TRIGGER IF EXISTS `trg_${tbl}_unique_tx_update`")
        }
        listOf("journal_entries", "journal_lines", "financial_transactions").forEach { tbl ->
            sql.execSQL("DROP TRIGGER IF EXISTS `trg_${tbl}_immutable_update`")
            sql.execSQL("DROP TRIGGER IF EXISTS `trg_${tbl}_immutable_delete`")
        }
        // Drop V6 indexes & columns added on preserved tables so genuine V2 inserts succeed
        sql.execSQL("DROP INDEX IF EXISTS `index_financial_transactions_normalizedDescription`")
        sql.execSQL("DROP INDEX IF EXISTS `index_customers_normalizedSearchKey`")
        sql.execSQL("DROP INDEX IF EXISTS `index_reconciliations_adjustmentTransactionId`")
        sql.execSQL("DROP INDEX IF EXISTS `index_reconciliations_idempotencyKey`")
        runCatching { sql.execSQL("ALTER TABLE `financial_transactions` DROP COLUMN `normalizedDescription`") }
        runCatching { sql.execSQL("ALTER TABLE `financial_transactions` DROP COLUMN `ledgerRevision`") }
        runCatching { sql.execSQL("ALTER TABLE `customers` DROP COLUMN `normalizedSearchKey`") }
        listOf("advances", "collections", "company_expenses", "handovers").forEach { tbl ->
            runCatching { sql.execSQL("ALTER TABLE `$tbl` DROP COLUMN `isReversed`") }
            runCatching { sql.execSQL("ALTER TABLE `$tbl` DROP COLUMN `reversedAtEpochMs`") }
            runCatching { sql.execSQL("ALTER TABLE `$tbl` DROP COLUMN `reversalTransactionId`") }
        }
        listOf("advances", "collections").forEach { tbl ->
            runCatching { sql.execSQL("ALTER TABLE `$tbl` DROP COLUMN `reconciledShortageAmount`") }
        }
        listOf("ownerId", "fundingSourceType", "idempotencyKey", "ledgerRevisionSnapshot", "isReversed", "reversedAtEpochMs").forEach { col ->
            runCatching { sql.execSQL("ALTER TABLE `reconciliations` DROP COLUMN `$col`") }
        }
        // Drop tables added in V3 & V4
        listOf(
            "custody_source_wallet_allocations",
            "intercompany_settlements",
            "intercompany_financings",
            "transaction_allocations",
            "operation_executions",
            "integrity_conflicts"
        ).forEach { tbl ->
            sql.execSQL("DROP TABLE IF EXISTS `$tbl`")
        }
        // Drop indexes added in V3 & V4 (must drop before dropping indexed columns)
        listOf(
            "index_financial_transactions_companyId_transactionDateEpochMs",
            "index_financial_transactions_fiscalYearId_status_transactionDateEpochMs",
            "index_financial_transactions_projectId_status",
            "index_journal_lines_ownerId_currencyCode_accountRole",
            "index_journal_lines_walletId_ownerId_fundingSourceType_currencyCode",
            "index_journal_lines_accountRole_ownerId_walletId_currencyCode",
            "index_advances_companyId_currencyCode_receivedAtEpochMs",
            "index_collections_companyId_currencyCode_collectedAtEpochMs",
            "index_expense_funding_splits_sourceType_companyExpenseId",
            "index_settlements_transactionId",
            "index_settlements_intercompanyFinancingId",
            "index_settlements_expenseSplitId",
            "index_debts_transactionId",
            "index_gold_lots_transactionId",
            "index_debt_payments_transactionId",
            "index_backup_history_cloudExportStatus"
        ).forEach { idx ->
            sql.execSQL("DROP INDEX IF EXISTS `$idx`")
        }
        // Recreate the 7 tables modified by MIGRATION_2_3 / MIGRATION_3_4 in exact V2 shape
        // (compatible with all SQLite versions including Robolectric without ALTER TABLE DROP COLUMN)
        listOf(
            "expense_funding_splits",
            "settlements",
            "gold_lots",
            "gold_disposals",
            "debts",
            "debt_payments",
            "backup_history"
        ).forEach { tbl ->
            sql.execSQL("DROP TABLE IF EXISTS `$tbl`")
        }
        sql.execSQL(
            """CREATE TABLE `expense_funding_splits` (
                `id` TEXT NOT NULL, `companyExpenseId` TEXT NOT NULL, `sourceType` TEXT NOT NULL,
                `walletId` TEXT NOT NULL, `ownerId` TEXT NOT NULL, `advanceId` TEXT,
                `collectionId` TEXT, `otherCompanyId` TEXT, `amount` TEXT NOT NULL,
                `approvedAmount` TEXT NOT NULL, `reimbursedAmount` TEXT NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`companyExpenseId`) REFERENCES `company_expenses`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )"""
        )
        sql.execSQL("CREATE INDEX `index_expense_funding_splits_companyExpenseId` ON `expense_funding_splits` (`companyExpenseId`)")
        sql.execSQL("CREATE INDEX `index_expense_funding_splits_advanceId` ON `expense_funding_splits` (`advanceId`)")
        sql.execSQL("CREATE INDEX `index_expense_funding_splits_collectionId` ON `expense_funding_splits` (`collectionId`)")

        sql.execSQL(
            """CREATE TABLE `settlements` (
                `id` TEXT NOT NULL, `transactionId` TEXT, `companyId` TEXT NOT NULL,
                `accountantName` TEXT NOT NULL, `settlementType` TEXT NOT NULL, `fundingSourceType` TEXT NOT NULL,
                `approvedAmount` TEXT NOT NULL, `currencyCode` TEXT NOT NULL, `externalEntryNumber` TEXT NOT NULL,
                `notes` TEXT NOT NULL, `rejectionReason` TEXT NOT NULL, `approvalDateEpochMs` INTEGER NOT NULL,
                `recordedAtEpochMs` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )"""
        )
        sql.execSQL("CREATE INDEX `index_settlements_companyId` ON `settlements` (`companyId`)")
        sql.execSQL("CREATE INDEX `index_settlements_approvalDateEpochMs` ON `settlements` (`approvalDateEpochMs`)")

        sql.execSQL(
            """CREATE TABLE `gold_lots` (
                `id` TEXT NOT NULL, `transactionId` TEXT NOT NULL, `label` TEXT NOT NULL,
                `assetType` TEXT NOT NULL, `karat` TEXT NOT NULL, `originalGrossWeightGrams` TEXT NOT NULL,
                `remainingGrossWeightGrams` TEXT NOT NULL, `nonGoldWeightGrams` TEXT NOT NULL,
                `purchasePrice` TEXT NOT NULL, `craftingFee` TEXT NOT NULL, `commission` TEXT NOT NULL,
                `currencyCode` TEXT NOT NULL, `storageLocation` TEXT NOT NULL, `isDivisible` INTEGER NOT NULL,
                `notes` TEXT NOT NULL, `attachmentUri` TEXT, `acquiredAtEpochMs` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )"""
        )
        sql.execSQL("CREATE INDEX `index_gold_lots_acquiredAtEpochMs` ON `gold_lots` (`acquiredAtEpochMs`)")

        sql.execSQL(
            """CREATE TABLE `gold_disposals` (
                `id` TEXT NOT NULL, `transactionId` TEXT NOT NULL, `goldLotId` TEXT NOT NULL,
                `method` TEXT NOT NULL, `soldGrossWeightGrams` TEXT NOT NULL, `allocatedCostBasis` TEXT NOT NULL,
                `saleProceeds` TEXT NOT NULL, `realizedProfitLoss` TEXT NOT NULL, `currencyCode` TEXT NOT NULL,
                `soldAtEpochMs` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )"""
        )
        sql.execSQL("CREATE INDEX `index_gold_disposals_goldLotId` ON `gold_disposals` (`goldLotId`)")
        sql.execSQL("CREATE INDEX `index_gold_disposals_transactionId` ON `gold_disposals` (`transactionId`)")

        sql.execSQL(
            """CREATE TABLE `debts` (
                `id` TEXT NOT NULL, `transactionId` TEXT, `direction` TEXT NOT NULL,
                `counterpartyName` TEXT NOT NULL, `counterpartyPhone` TEXT NOT NULL, `companyId` TEXT,
                `originalAmount` TEXT NOT NULL, `paidAmount` TEXT NOT NULL, `currencyCode` TEXT NOT NULL,
                `installmentCount` INTEGER NOT NULL, `dueDateEpochMs` INTEGER, `status` TEXT NOT NULL,
                `notes` TEXT NOT NULL, `createdAtEpochMs` INTEGER NOT NULL, `documentNumber` TEXT NOT NULL,
                `counterpartyNationalId` TEXT NOT NULL, `witnessName` TEXT NOT NULL, `witnessPhone` TEXT NOT NULL,
                `handoverMethod` TEXT NOT NULL, `proofSentAtEpochMs` INTEGER, `proofConfirmedAtEpochMs` INTEGER,
                `proofConfirmationNote` TEXT NOT NULL,
                PRIMARY KEY(`id`)
            )"""
        )
        sql.execSQL("CREATE INDEX `index_debts_direction` ON `debts` (`direction`)")
        sql.execSQL("CREATE INDEX `index_debts_status` ON `debts` (`status`)")
        sql.execSQL("CREATE INDEX `index_debts_dueDateEpochMs` ON `debts` (`dueDateEpochMs`)")

        sql.execSQL(
            """CREATE TABLE `debt_payments` (
                `id` TEXT NOT NULL, `debtId` TEXT NOT NULL, `transactionId` TEXT NOT NULL,
                `principalPaid` TEXT NOT NULL, `interestOrFeePaid` TEXT NOT NULL, `currencyCode` TEXT NOT NULL,
                `paidAtEpochMs` INTEGER NOT NULL, `note` TEXT NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`debtId`) REFERENCES `debts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )"""
        )
        sql.execSQL("CREATE INDEX `index_debt_payments_debtId` ON `debt_payments` (`debtId`)")

        sql.execSQL(
            """CREATE TABLE `backup_history` (
                `id` TEXT NOT NULL, `fileName` TEXT NOT NULL, `filePath` TEXT NOT NULL,
                `sizeBytes` INTEGER NOT NULL, `checksumSha256` TEXT NOT NULL, `tier` TEXT NOT NULL,
                `destination` TEXT NOT NULL, `createdAtEpochMs` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )"""
        )
        sql.execSQL("CREATE INDEX `index_backup_history_createdAtEpochMs` ON `backup_history` (`createdAtEpochMs`)")
    }
}
