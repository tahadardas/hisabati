package com.example

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import com.example.hesabati.core.accounting.*
import com.example.hesabati.core.backup.*
import com.example.hesabati.core.database.*
import com.example.hesabati.core.model.*
import com.example.hesabati.core.reporting.XlsxCsvEngine
import com.example.hesabati.core.security.SecurityManager
import com.example.hesabati.data.HesabatiRepository
import com.example.hesabati.data.TransactionAllocationFactory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * HESABATI V4 — Phase 11 Comprehensive Hardening Validation Suite
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HesabatiV4HardeningValidationTest {

    private lateinit var context: Context
    private lateinit var db: HesabatiDatabase
    private lateinit var repo: HesabatiRepository
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = HesabatiDatabase.createInMemoryForTest(context)
        repo = HesabatiRepository(db)
    }

    @After
    fun teardown() {
        db.close()
        tempFiles.forEach { it.deleteRecursively() }
    }

    // =========================================================================
    // 11A — DATABASE V6 TRIGGERS & FOREIGN KEY INTEGRITY
    // =========================================================================

    private suspend fun createDefaultWallet(name: String = "محفظة رئيسية"): String =
        repo.createWallet(
            name = name,
            type = WalletType.POCKET_CASH,
            accessMode = WalletAccessMode.SHARED,
            defaultCurrency = "USD"
        ).id

    @Test
    fun v6Database_immutabilityTriggers_blockUpdateAndDeleteOnPostedJournalsAndTransactions() = runTest {
        repo.ensureInitialized()
        val walletId = createDefaultWallet()
        val tx = repo.postPersonalIncome(
            walletId = walletId,
            amount = BigDecimal("250.00"),
            currencyCode = "USD",
            categoryId = "cat_salary",
            description = "راتب شهري",
            idempotencyKey = "v4_trig_${UUID.randomUUID()}"
        )

        val sqlDb = db.openHelper.writableDatabase

        var deleteTxBlocked = false
        try {
            sqlDb.execSQL("DELETE FROM financial_transactions WHERE id = '${tx.id}'")
        } catch (_: SQLiteException) {
            deleteTxBlocked = true
        }
        assertTrue("Immutability trigger must block DELETE on financial_transactions", deleteTxBlocked)

        var updateJournalBlocked = false
        try {
            sqlDb.execSQL("UPDATE journal_entries SET description = 'tampered' WHERE transactionId = '${tx.id}'")
        } catch (_: SQLiteException) {
            updateJournalBlocked = true
        }
        assertTrue("Immutability trigger must block UPDATE on journal_entries", updateJournalBlocked)

        var deleteLineBlocked = false
        try {
            sqlDb.execSQL("DELETE FROM journal_lines")
        } catch (_: SQLiteException) {
            deleteLineBlocked = true
        }
        assertTrue("Immutability trigger must block DELETE on journal_lines", deleteLineBlocked)
    }

    @Test
    fun v6Database_foreignKeyRestrict_blocksDeletingReferencedCompanyOrTransaction() = runTest {
        repo.ensureInitialized()
        val walletId = createDefaultWallet()
        val company = repo.createCompany(name = "شركة الاختبار V6", shortCode = "V6T", baseCurrency = "USD")
        repo.postCompanyAdvance(
            companyId = company.id,
            walletId = walletId,
            amount = BigDecimal("500.00"),
            currencyCode = "USD",
            description = "سلفة تشغيلية",
            idempotencyKey = "v4_fk_${UUID.randomUUID()}"
        )

        val sqlDb = db.openHelper.writableDatabase
        sqlDb.execSQL("PRAGMA foreign_keys = ON")

        var deleteCompanyBlocked = false
        try {
            sqlDb.execSQL("DELETE FROM companies WHERE id = '${company.id}'")
        } catch (_: SQLiteException) {
            deleteCompanyBlocked = true
        }
        assertTrue("FK RESTRICT must block deleting company referenced by advances", deleteCompanyBlocked)
    }

    @Test
    fun v6Database_pragmaIntegrityAndForeignKeyCheck_areCleanAfterOperations() = runTest {
        repo.ensureInitialized()
        val walletId = createDefaultWallet()
        repo.postPersonalIncome(
            walletId = walletId,
            amount = BigDecimal("1000.00"),
            currencyCode = "USD",
            categoryId = "cat_salary",
            description = "إيداع",
            idempotencyKey = "v4_chk_${UUID.randomUUID()}"
        )
        val sqlDb = db.openHelper.readableDatabase
        sqlDb.query("PRAGMA integrity_check").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("ok", c.getString(0).lowercase())
        }
        sqlDb.query("PRAGMA foreign_key_check").use { c ->
            assertFalse("PRAGMA foreign_key_check must return 0 violations", c.moveToFirst())
        }
    }

    // =========================================================================
    // 11B — HYBRID WALLET RECONCILIATION, CUSTODY REVERSAL & REPORT ISOLATION
    // =========================================================================

    @Test
    fun hybridWalletReconciliation_personal300_company700_actual1000_zeroVarianceZeroEntries() = runTest {
        repo.ensureInitialized()
        val company = repo.createCompany(name = "شركة ألفا", shortCode = "ALP", baseCurrency = "USD")
        val wallet = repo.createWallet(
            name = "الصندوق المشترك",
            type = WalletType.POCKET_CASH,
            accessMode = WalletAccessMode.SHARED,
            defaultCurrency = "USD",
            allowedOwnerIds = listOf(PERSONAL_OWNER_ID, company.ownerId)
        )

        // 300 USD personal + 700 USD company custody = 1000 USD physical cash
        repo.postPersonalIncome(
            walletId = wallet.id,
            amount = BigDecimal("300.00"),
            currencyCode = "USD",
            categoryId = "cat_salary",
            description = "رصيد شخصي",
            idempotencyKey = "hyb_p_${UUID.randomUUID()}"
        )
        repo.postCompanyAdvance(
            companyId = company.id,
            walletId = wallet.id,
            amount = BigDecimal("700.00"),
            currencyCode = "USD",
            description = "عهدة الشركة",
            idempotencyKey = "hyb_c_${UUID.randomUUID()}"
        )

        val entriesBefore = db.ledgerDao().getAllJournalEntriesOnce().size

        val rec = repo.reconcileFullWalletCash(
            walletId = wallet.id,
            currencyCode = "USD",
            actualCountedBalance = BigDecimal("1000.00"),
            reason = "جرد مطابق",
            idempotencyKey = "rec_full_${UUID.randomUUID()}"
        )

        val entriesAfter = db.ledgerDao().getAllJournalEntriesOnce().size
        assertEquals(0, BigDecimal.ZERO.compareTo(rec.variance))
        assertEquals(0, BigDecimal("1000.00").compareTo(rec.bookBalance))
        assertEquals("Zero journal entries should be created when full wallet matches 1000", entriesBefore, entriesAfter)
    }

    @Test
    fun hybridWalletReconciliation_companyCustodyShortage_recordsAllocationAndReversesCleanly() = runTest {
        repo.ensureInitialized()
        val company = repo.createCompany(name = "شركة بيتا", shortCode = "BET", baseCurrency = "USD")
        val wallet = repo.createWallet(
            name = "صندوق العهدة",
            type = WalletType.POCKET_CASH,
            accessMode = WalletAccessMode.SHARED,
            defaultCurrency = "USD",
            allowedOwnerIds = listOf(PERSONAL_OWNER_ID, company.ownerId)
        )

        val advTx = repo.postCompanyAdvance(
            companyId = company.id,
            walletId = wallet.id,
            amount = BigDecimal("700.00"),
            currencyCode = "USD",
            description = "سلفة الشركة",
            idempotencyKey = "short_adv_${UUID.randomUUID()}"
        )
        val adv = db.professionalDao().getAdvanceByTransactionId(advTx.id)!!

        // Actual is 650 -> 50 shortage attributed to company advance custody
        val rec = repo.reconcileFullWalletCash(
            walletId = wallet.id,
            currencyCode = "USD",
            actualCountedBalance = BigDecimal("650.00"),
            reason = "عجز جرد",
            postAdjustmentNow = true,
            adjustmentOwnerId = company.ownerId,
            adjustmentSourceType = FundingSourceType.COMPANY_ADVANCE,
            idempotencyKey = "rec_short_${UUID.randomUUID()}"
        )

        assertNotNull(rec.adjustmentTransactionId)
        val advAfterShortage = db.professionalDao().getAdvanceById(adv.id)!!
        assertEquals(0, BigDecimal("50.00").compareTo(advAfterShortage.reconciledShortageAmount))
        assertEquals(0, BigDecimal("650.00").compareTo(advAfterShortage.remainingCash))

        val allocs = db.ledgerDao().getTransactionAllocations(rec.adjustmentTransactionId!!)
        assertTrue(allocs.any { it.allocationKind == TransactionAllocationFactory.KIND_RECONCILIATION_CUSTODY })

        // Reverse the adjustment transaction
        repo.reverseTransaction(
            originalTransactionId = rec.adjustmentTransactionId!!,
            reason = "تصحيح الجرد",
            idempotencyKey = "rev_short_${UUID.randomUUID()}"
        )

        val advAfterReversal = db.professionalDao().getAdvanceById(adv.id)!!
        assertEquals(0, BigDecimal.ZERO.compareTo(advAfterReversal.reconciledShortageAmount))
        assertEquals(0, BigDecimal("700.00").compareTo(advAfterReversal.remainingCash))
    }

    @Test
    fun fullReportExport_120Transactions_exportsAllAndCompanyReportIsolatesStrictly() = runTest {
        repo.ensureInitialized()
        val walletId = createDefaultWallet()
        val companyA = repo.createCompany(name = "شركة أ", shortCode = "CA", baseCurrency = "USD")
        val companyB = repo.createCompany(name = "شركة ب", shortCode = "CB", baseCurrency = "USD")

        repeat(60) { i ->
            repo.postPersonalIncome(
                walletId = walletId,
                amount = BigDecimal("10.00"),
                currencyCode = "USD",
                categoryId = "cat_salary",
                description = "شخصي $i",
                idempotencyKey = "exp_p_$i"
            )
        }
        repeat(30) { i ->
            repo.postCompanyAdvance(
                companyId = companyA.id,
                walletId = walletId,
                amount = BigDecimal("20.00"),
                currencyCode = "USD",
                description = "سلفة أ $i",
                idempotencyKey = "exp_a_$i"
            )
        }
        repeat(30) { i ->
            repo.postCompanyAdvance(
                companyId = companyB.id,
                walletId = walletId,
                amount = BigDecimal("30.00"),
                currencyCode = "USD",
                description = "سلفة ب $i",
                idempotencyKey = "exp_b_$i"
            )
        }

        val fullSnap = repo.reportRepository.getFullTransactionReportSnapshot()
        assertEquals(120, fullSnap.transactions.size)

        val erpSnap = repo.reportRepository.getErpExportSnapshot()
        assertEquals(120, erpSnap.transactions.size)
        val txIds = erpSnap.transactions.map { it.id }.toSet()
        val entryTxMap = db.ledgerDao().getAllJournalEntriesOnce().associate { it.id to it.transactionId }
        assertTrue(erpSnap.journalLines.all { entryTxMap[it.journalEntryId] in txIds })

        val companyASnap = repo.reportRepository.getCompanyReportSnapshot(companyA.id)
        assertEquals(30, companyASnap.transactions.size)
        assertTrue(companyASnap.transactions.all { it.companyId == companyA.id })
    }

    // =========================================================================
    // 11C — SECURITY, CSV FORMULA INJECTION & XLSX ALIGNMENT
    // =========================================================================

    @Test
    fun csvFormulaInjection_escapesDangerousPrefixes_preservesNegativeDecimals() {
        assertEquals("'=CMD()", XlsxCsvEngine.sanitizeCsvCell("=CMD()"))
        assertEquals("'+1+1", XlsxCsvEngine.sanitizeCsvCell("+1+1"))
        assertEquals("'@SUM(A1:A2)", XlsxCsvEngine.sanitizeCsvCell("@SUM(A1:A2)"))
        assertEquals("'-cmd", XlsxCsvEngine.sanitizeCsvCell("-cmd"))
        assertEquals("-123.45", XlsxCsvEngine.sanitizeCsvCell("-123.45"))
        assertEquals("-0.5", XlsxCsvEngine.sanitizeCsvCell("-0.5"))
    }

    @Test
    fun xlsxImport_emptyB2Cell_alignsC2PhoneColumnCorrectly() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            val xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>الاسم</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>الهاتف</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>رقم الحساب</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="inlineStr"><is><t>أحمد</t></is></c>
                      <c r="C2" t="inlineStr"><is><t>AC-99</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>
            """.trimIndent()
            zos.write(xml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val rows = XlsxCsvEngine.parseCustomersFromXlsx(ByteArrayInputStream(baos.toByteArray()))
        assertEquals(1, rows.size)
        assertEquals("أحمد", rows[0].fullName)
        assertEquals("", rows[0].phone)
        assertEquals("AC-99", rows[0].accountNumber)
    }

    @Test
    fun backupRestore_rejectsTamperedFile_wrongPassphrase_andZipPathTraversal() = runTest {
        val dbDir = File(context.cacheDir, "v4_bkp_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        tempFiles.add(dbDir)
        val dbFile = File(dbDir, "bkp_test.db")
        val fileDb = HesabatiDatabase.openStagingPlainForTestValidation(context, dbFile)
        val fileRepo = HesabatiRepository(fileDb)
        try {
            fileRepo.ensureInitialized()
            val sec = SecurityManager(context)
            val engine = BackupEngine(context, fileDb, sec)

            val bkpEntity = engine.createLocalBackup(
                recoveryPassphrase = "StrongPassphrase!2026",
                tier = "MANUAL"
            )
            val outFile = File(bkpEntity.filePath)
            tempFiles.add(outFile)
            assertTrue(outFile.exists())

            // Verify no raw SQLCipher key or unencrypted temp ZIP was left behind
            val tempRoot = File(context.noBackupFilesDir, "hesabati_temp")
            if (tempRoot.exists()) {
                assertEquals(0, tempRoot.listFiles()?.size ?: 0)
            }

            // Wrong passphrase rejected
            val wrongPassRes = engine.restoreFromEncryptedFile(outFile, "WrongPassphrase")
            assertTrue(wrongPassRes.isFailure)

            // Tampered file rejected
            val bytes = outFile.readBytes()
            bytes[bytes.size - 10] = (bytes[bytes.size - 10].toInt() xor 0xFF).toByte()
            val tampered = File(context.cacheDir, "v4_tampered_${UUID.randomUUID()}.hesabati-backup")
            tempFiles.add(tampered)
            tampered.writeBytes(bytes)
            val tamperedRes = engine.restoreFromEncryptedFile(tampered, "StrongPassphrase!2026")
            assertTrue(tamperedRes.isFailure)

            // Zip path traversal entry rejected in XLSX parser
            val traversalXlsx = ByteArrayOutputStream()
            ZipOutputStream(traversalXlsx).use { zos ->
                zos.putNextEntry(ZipEntry("../../evil.xml"))
                zos.write("<bad/>".toByteArray())
                zos.closeEntry()
            }
            val parsed = XlsxCsvEngine.parseCustomersFromXlsx(ByteArrayInputStream(traversalXlsx.toByteArray()))
            assertTrue("Zip path traversal entry must not be parsed as sheet1", parsed.isEmpty())
        } finally {
            fileDb.close()
        }
    }

    // =========================================================================
    // 11E — PERFORMANCE BENCHMARK (10,000 TX / 50,000 LINES / 20 COMPANIES / 40 WALLETS / 5,000 CUSTOMERS)
    // =========================================================================

    @Test
    fun performanceBenchmark_10000Tx_50000Lines_20Companies_40Wallets_5000Customers() = runTest {
        repo.ensureInitialized()
        val sqlDb = db.openHelper.writableDatabase
        val now = System.currentTimeMillis()
        val defaultFy = db.coreAdminDao().getAllFiscalYears().first().id

        val seedStart = System.currentTimeMillis()
        for (c in 1..20) {
            repo.createCompany(name = "شركة قياس $c", shortCode = "C$c", baseCurrency = "USD")
        }
        val benchWallets = (1..40).map { w ->
            repo.createWallet(
                name = "محفظة قياس $w",
                type = WalletType.POCKET_CASH,
                accessMode = WalletAccessMode.SHARED,
                defaultCurrency = "USD"
            )
        }
        val benchWalletId = benchWallets.first().id
        sqlDb.beginTransaction()
        try {
            for (cu in 1..5000) {
                val name = "عميل قياس رقم $cu"
                val phone = "09000$cu"
                sqlDb.execSQL(
                    "INSERT INTO customers (id, fullName, normalizedSearchName, shortSearchName, normalizedSearchKey, primaryPhone, normalizedPrimaryPhone, extraPhonesCsv, whatsappPhone, countryCode, address, notes, nextCollectionDateEpochMs, expectedCollectionAmount, expectedCurrencyCode, isActive, createdAtEpochMs) VALUES (?, ?, ?, '', ?, ?, ?, '', '', '+963', '', '', NULL, '0', 'SYP', 1, ?)",
                    arrayOf<Any>("cust_bench_$cu", name, name, name, phone, phone, now)
                )
            }
            for (t in 1..10000) {
                val txId = "tx_bench_$t"
                val entryId = "je_bench_$t"
                val desc = "حركة قياس أداء $t"
                sqlDb.execSQL(
                    "INSERT INTO financial_transactions (id, idempotencyKey, documentNumber, transactionType, status, fiscalYearId, companyId, ownerId, walletId, destinationWalletId, customerId, categoryId, projectId, amount, currencyCode, secondaryAmount, secondaryCurrencyCode, exchangeRateUsed, description, normalizedDescription, ledgerRevision, tagsCsv, attachmentUri, transactionDateEpochMs, createdAtEpochMs) VALUES (?, ?, '', 'PERSONAL_EXPENSE', 'POSTED', ?, NULL, 'OWNER_PERSONAL', ?, NULL, NULL, 'cat_food', NULL, '10.00', 'USD', NULL, NULL, NULL, ?, ?, ?, '', NULL, ?, ?)",
                    arrayOf<Any>(txId, "idem_bench_$t", defaultFy, benchWalletId, desc, desc, t.toLong(), now + t, now + t)
                )
                sqlDb.execSQL(
                    "INSERT INTO journal_entries (id, transactionId, fiscalYearId, entryDateEpochMs, description, isClosingEntry, createdAtEpochMs) VALUES (?, ?, ?, ?, ?, 0, ?)",
                    arrayOf<Any>(entryId, txId, defaultFy, now + t, desc, now + t)
                )
                sqlDb.execSQL(
                    "INSERT INTO journal_lines (id, journalEntryId, accountId, accountRole, ownerId, walletId, fundingSourceType, currencyCode, debit, credit, functionalCurrencyCode, functionalDebit, functionalCredit, memo) VALUES (?, ?, 'acc_exp', 'PERSONAL_EXPENSE', 'OWNER_PERSONAL', ?, 'PERSONAL_CASH', 'USD', '10.00', '0', 'USD', '10.00', '0', '')",
                    arrayOf<Any>("jl_${t}_0", entryId, benchWalletId)
                )
                for (l in 1..4) {
                    sqlDb.execSQL(
                        "INSERT INTO journal_lines (id, journalEntryId, accountId, accountRole, ownerId, walletId, fundingSourceType, currencyCode, debit, credit, functionalCurrencyCode, functionalDebit, functionalCredit, memo) VALUES (?, ?, 'acc_cash', 'CASH', 'OWNER_PERSONAL', ?, 'PERSONAL_CASH', 'USD', '0', '2.50', 'USD', '0', '2.50', '')",
                        arrayOf<Any>("jl_${t}_$l", entryId, benchWalletId)
                    )
                }
            }
            sqlDb.setTransactionSuccessful()
        } finally {
            sqlDb.endTransaction()
        }
        val seedMs = System.currentTimeMillis() - seedStart

        val projections = db.ledgerDao().getAllPostedLineProjections()
        assertTrue(projections.isNotEmpty())
        val idxStart = System.currentTimeMillis()
        val index = LedgerBalanceIndex.buildFromProjections(projections)
        val idxMs = System.currentTimeMillis() - idxStart
        assertNotNull(index)

        val custStart = System.currentTimeMillis()
        val custResults = db.professionalDao().searchCustomersOnce("4999", 50)
        val custMs = System.currentTimeMillis() - custStart
        assertTrue(custResults.isNotEmpty())

        val txStart = System.currentTimeMillis()
        val txResults = repo.searchTransactionsPage(query = "9999", limit = 50)
        val txMs = System.currentTimeMillis() - txStart
        assertTrue(txResults.isNotEmpty())

        val streamStart = System.currentTimeMillis()
        var streamedCount = 0
        repo.reportRepository.streamTransactionsInBatches(batchSize = 500) { batch ->
            streamedCount += batch.size
        }
        val streamMs = System.currentTimeMillis() - streamStart
        assertEquals(10000, streamedCount)

        println("PERF_BENCHMARK seedMs=$seedMs idxMs=$idxMs custSearchMs=$custMs txSearchMs=$txMs stream10kMs=$streamMs")
        assertTrue("LedgerBalanceIndex build over 50k lines should be < 2000ms (was ${idxMs}ms)", idxMs < 2000)
        assertTrue("Paged customer search over 5k rows should be < 500ms (was ${custMs}ms)", custMs < 500)
        assertTrue("Paged tx search over 10k rows should be < 500ms (was ${txMs}ms)", txMs < 500)
    }
}
