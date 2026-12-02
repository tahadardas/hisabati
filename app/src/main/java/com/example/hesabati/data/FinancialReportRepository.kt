package com.example.hesabati.data

import androidx.room.withTransaction
import com.example.hesabati.core.database.FinancialTransactionEntity
import com.example.hesabati.core.database.HesabatiDatabase
import com.example.hesabati.core.database.JournalLineEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Consistent point-in-time snapshot for full financial reporting and ERP exports.
 * Always read inside a single Room transaction so transactions and journal lines
 * belong to the exact same committed database state with zero orphaned records.
 */
data class FinancialReportSnapshot(
    val transactions: List<FinancialTransactionEntity>,
    val journalLines: List<JournalLineEntity>,
    val generatedAtEpochMs: Long,
    val dataRevision: Long
)

class FinancialReportRepository(
    private val db: HesabatiDatabase
) {
    private val ledgerDao get() = db.ledgerDao()

    companion object {
        private const val BATCH_SIZE = 500
    }

    /**
     * Reads ALL transactions in cursor-paginated batches and ALL posted journal lines
     * inside a single consistent Room read transaction.
     */
    suspend fun getFullTransactionReportSnapshot(
        dataRevision: Long = 0L
    ): FinancialReportSnapshot = withContext(Dispatchers.IO) {
        db.withTransaction {
            val allTransactions = readAllTransactionsBatchedLocked()
            val txIds = allTransactions.mapTo(HashSet(allTransactions.size)) { it.id }
            val allLines = filterLinesToTransactionsLocked(txIds)
            FinancialReportSnapshot(
                transactions = allTransactions,
                journalLines = allLines,
                generatedAtEpochMs = System.currentTimeMillis(),
                dataRevision = dataRevision
            )
        }
    }

    /**
     * Reads ONLY transactions and journal lines strictly belonging to [companyId].
     */
    suspend fun getCompanyReportSnapshot(
        companyId: String,
        dataRevision: Long = 0L
    ): FinancialReportSnapshot = withContext(Dispatchers.IO) {
        db.withTransaction {
            val companyTransactions = readCompanyTransactionsBatchedLocked(companyId)
            val txIds = companyTransactions.mapTo(HashSet(companyTransactions.size)) { it.id }
            val scopedLines = filterLinesToTransactionsLocked(txIds)
            FinancialReportSnapshot(
                transactions = companyTransactions,
                journalLines = scopedLines,
                generatedAtEpochMs = System.currentTimeMillis(),
                dataRevision = dataRevision
            )
        }
    }

    /**
     * Reads transactions and journal lines strictly belonging to [fiscalYearId].
     */
    suspend fun getFiscalYearReportSnapshot(
        fiscalYearId: String,
        dataRevision: Long = 0L
    ): FinancialReportSnapshot = withContext(Dispatchers.IO) {
        db.withTransaction {
            val lines = ledgerDao.getPostedJournalLinesForYear(fiscalYearId)
            val entryIds = lines.mapTo(HashSet()) { it.journalEntryId }
            val allEntries = ledgerDao.getAllJournalEntriesOnce()
            val txIds = allEntries.asSequence()
                .filter { it.id in entryIds || it.fiscalYearId == fiscalYearId }
                .map { it.transactionId }
                .toHashSet()
            val txs = readAllTransactionsBatchedLocked().filter { it.id in txIds }
            FinancialReportSnapshot(
                transactions = txs,
                journalLines = lines,
                generatedAtEpochMs = System.currentTimeMillis(),
                dataRevision = dataRevision
            )
        }
    }

    /**
     * Reads transactions and journal lines within [fromEpochMs, toEpochMs),
     * optionally isolated to [companyId].
     */
    suspend fun getPeriodReportSnapshot(
        fromEpochMs: Long,
        toEpochMs: Long,
        companyId: String? = null,
        dataRevision: Long = 0L
    ): FinancialReportSnapshot = withContext(Dispatchers.IO) {
        db.withTransaction {
            val txs = if (companyId.isNullOrBlank()) {
                ledgerDao.getTransactionsInRange(fromEpochMs, toEpochMs)
            } else {
                ledgerDao.getTransactionsForCompanyInRange(companyId, fromEpochMs, toEpochMs)
            }
            val txIds = txs.mapTo(HashSet(txs.size)) { it.id }
            val scopedLines = filterLinesToTransactionsLocked(txIds)
            FinancialReportSnapshot(
                transactions = txs,
                journalLines = scopedLines,
                generatedAtEpochMs = System.currentTimeMillis(),
                dataRevision = dataRevision
            )
        }
    }

    /**
     * Produces an ERP-ready consistent snapshot where every journal line's transactionId
     * is guaranteed to exist in [FinancialReportSnapshot.transactions] (no orphaned records).
     */
    suspend fun getErpExportSnapshot(
        companyId: String? = null,
        fiscalYearId: String? = null,
        fromEpochMs: Long? = null,
        toEpochMs: Long? = null,
        dataRevision: Long = 0L
    ): FinancialReportSnapshot = withContext(Dispatchers.IO) {
        db.withTransaction {
            val baseTxs = when {
                fromEpochMs != null && toEpochMs != null && !companyId.isNullOrBlank() ->
                    ledgerDao.getTransactionsForCompanyInRange(companyId, fromEpochMs, toEpochMs)
                fromEpochMs != null && toEpochMs != null ->
                    ledgerDao.getTransactionsInRange(fromEpochMs, toEpochMs)
                !companyId.isNullOrBlank() ->
                    readCompanyTransactionsBatchedLocked(companyId)
                else ->
                    readAllTransactionsBatchedLocked()
            }

            val finalTxs = if (!fiscalYearId.isNullOrBlank()) {
                val fyTxIds = ledgerDao.getAllJournalEntriesOnce()
                    .asSequence()
                    .filter { it.fiscalYearId == fiscalYearId }
                    .map { it.transactionId }
                    .toHashSet()
                baseTxs.filter { it.id in fyTxIds }
            } else {
                baseTxs
            }

            val txIds = finalTxs.mapTo(HashSet(finalTxs.size)) { it.id }
            val scopedLines = filterLinesToTransactionsLocked(txIds)
            FinancialReportSnapshot(
                transactions = finalTxs,
                journalLines = scopedLines,
                generatedAtEpochMs = System.currentTimeMillis(),
                dataRevision = dataRevision
            )
        }
    }

    /**
     * Streams all transactions in deterministic cursor batches inside a single Room transaction
     * for large-scale streaming exports (e.g. 10,000+ rows).
     */
    suspend fun streamTransactionsInBatches(
        batchSize: Int = BATCH_SIZE,
        onBatch: suspend (List<FinancialTransactionEntity>) -> Unit
    ) = withContext(Dispatchers.IO) {
        db.withTransaction {
            var page = ledgerDao.getTransactionsPage(batchSize)
            while (page.isNotEmpty()) {
                onBatch(page)
                if (page.size < batchSize) break
                val last = page.last()
                page = ledgerDao.getTransactionsPageAfter(
                    lastTxDate = last.transactionDateEpochMs,
                    lastCreatedAt = last.createdAtEpochMs,
                    lastId = last.id,
                    limit = batchSize
                )
            }
        }
    }

    private suspend fun readAllTransactionsBatchedLocked(): List<FinancialTransactionEntity> {
        val result = ArrayList<FinancialTransactionEntity>(BATCH_SIZE)
        var page = ledgerDao.getTransactionsPage(BATCH_SIZE)
        while (page.isNotEmpty()) {
            result.addAll(page)
            if (page.size < BATCH_SIZE) break
            val last = page.last()
            page = ledgerDao.getTransactionsPageAfter(
                lastTxDate = last.transactionDateEpochMs,
                lastCreatedAt = last.createdAtEpochMs,
                lastId = last.id,
                limit = BATCH_SIZE
            )
        }
        return result
    }

    private suspend fun readCompanyTransactionsBatchedLocked(companyId: String): List<FinancialTransactionEntity> {
        val result = ArrayList<FinancialTransactionEntity>(BATCH_SIZE)
        var page = ledgerDao.getCompanyTransactionsPage(companyId, BATCH_SIZE)
        while (page.isNotEmpty()) {
            result.addAll(page)
            if (page.size < BATCH_SIZE) break
            val last = page.last()
            page = ledgerDao.getCompanyTransactionsPageAfter(
                companyId = companyId,
                lastTxDate = last.transactionDateEpochMs,
                lastCreatedAt = last.createdAtEpochMs,
                lastId = last.id,
                limit = BATCH_SIZE
            )
        }
        return result
    }

    private suspend fun filterLinesToTransactionsLocked(txIds: Set<String>): List<JournalLineEntity> {
        if (txIds.isEmpty()) return emptyList()
        val entries = ledgerDao.getAllJournalEntriesOnce()
        val entryIds = entries.asSequence()
            .filter { it.transactionId in txIds }
            .map { it.id }
            .toHashSet()
        if (entryIds.isEmpty()) return emptyList()
        return ledgerDao.getAllPostedJournalLines().filter { it.journalEntryId in entryIds }
    }
}
