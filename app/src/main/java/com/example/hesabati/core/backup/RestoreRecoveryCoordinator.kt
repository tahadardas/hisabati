package com.example.hesabati.core.backup

import android.content.Context
import com.example.hesabati.core.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persistent Crash-Safe Restore State Machine (FIX 09, 10, 11).
 */
@Serializable
enum class RestoreStage {
    PREPARED,
    OLD_DATABASE_SAVED,
    OLD_KEY_SAVED,
    DATABASE_SWAPPED,
    KEY_SWAPPED,
    VERIFYING,
    COMMITTED,
    ROLLING_BACK
}

/**
 * Persisted recovery journal stored in app-private filesDir via atomic file replacement.
 * NEVER stores raw SQLCipher keys — only Android Keystore AES-256-GCM wrapped key references.
 */
@Serializable
data class RestoreRecoveryJournal(
    val operationId: String,
    val stage: RestoreStage,
    val liveDatabasePath: String,
    val stagingDatabasePath: String,
    val rollbackDatabasePath: String,
    val wrappedPreviousKeyReference: String? = null,
    val wrappedNewKeyReference: String? = null,
    val databaseChecksum: String,
    val createdAtEpochMs: Long,
    val isPlainTestDb: Boolean = false
)

/**
 * Deterministic failure injection hooks strictly for Robolectric crash/rollback testing (null in production).
 */
enum class RestoreFailureInjectionPoint {
    AFTER_DB_SWAP_BEFORE_KEY_SWAP,
    AFTER_KEY_SWAP_BEFORE_VERIFY,
    DURING_VERIFY_OPEN,
    DURING_ROLLBACK
}

sealed class RecoveryOutcome {
    data object NoRecoveryNeeded : RecoveryOutcome()
    data class RecoveredForward(val messageAr: String) : RecoveryOutcome()
    data class RolledBackToPrevious(val messageAr: String) : RecoveryOutcome()
    data class RecoveryFailed(val reasonAr: String) : RecoveryOutcome()
}

/**
 * Dedicated Coordinator for Crash-Safe Database Restore & Startup Recovery (FIX 09, 10, 11).
 * Sole responsibility: atomic restore journal persistence, same-filesystem atomic file swaps,
 * and deterministic recovery on app startup BEFORE Room opens or auto-generates a new DB key.
 */
class RestoreRecoveryCoordinator(
    private val context: Context,
    private val securityManager: SecurityManager
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    val journalFile: File
        get() = File(context.filesDir, JOURNAL_FILE_NAME)

    fun readJournalOrNull(): RestoreRecoveryJournal? {
        val file = journalFile
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            json.decodeFromString<RestoreRecoveryJournal>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun hasIncompleteRestore(): Boolean {
        val file = journalFile
        if (!file.exists()) return false
        val journal = readJournalOrNull() ?: return true // Corrupt journal MUST trigger fail-closed recovery!
        return journal.stage != RestoreStage.COMMITTED
    }

    /**
     * Atomically writes the recovery journal using a sibling temp file, fsync, and atomic rename.
     */
    fun writeJournalAtomically(journal: RestoreRecoveryJournal) {
        val target = journalFile
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${JOURNAL_FILE_NAME}.tmp")
        val payload = json.encodeToString(journal).toByteArray(Charsets.UTF_8)
        FileOutputStream(tmp).use { fos ->
            fos.write(payload)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        atomicMoveOrJournaledReplace(tmp, target)
    }

    /**
     * Removes journal and temporary rollback/staging artifacts ONLY after COMMITTED or verified rollback.
     */
    fun clearJournalAndArtifacts(journal: RestoreRecoveryJournal? = readJournalOrNull()) {
        journal?.let { j ->
            deleteDatabaseWithCompanions(File(j.stagingDatabasePath))
            deleteDatabaseWithCompanions(File(j.rollbackDatabasePath))
        }
        journalFile.delete()
        File(context.filesDir, "${JOURNAL_FILE_NAME}.tmp").delete()
    }

    /**
     * Same-filesystem atomic move with fsync fallback. Never directly truncates the live database file.
     */
    fun atomicMoveOrJournaledReplace(source: File, destination: File) {
        destination.parentFile?.mkdirs()
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            syncFileIfExists(destination)
        } catch (_: Exception) {
            // Fallback on filesystems where ATOMIC_MOVE isn't supported across mount points:
            // write to sibling temp file on destination filesystem, fsync, then standard REPLACE_EXISTING move.
            val siblingTmp = File(destination.parentFile, "${destination.name}.swap_tmp")
            source.inputStream().buffered(64 * 1024).use { ins ->
                FileOutputStream(siblingTmp).use { fos ->
                    ins.copyTo(fos, 64 * 1024)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }
            Files.move(
                siblingTmp.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            syncFileIfExists(destination)
            source.delete()
        }
    }

    /**
     * Copies a file safely to a target path with explicit fsync (used when preserving rollback copy).
     */
    fun copyWithSync(source: File, destination: File) {
        destination.parentFile?.mkdirs()
        val tmp = File(destination.parentFile, "${destination.name}.copy_tmp")
        source.inputStream().buffered(64 * 1024).use { ins ->
            FileOutputStream(tmp).use { fos ->
                ins.copyTo(fos, 64 * 1024)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
        }
        atomicMoveOrJournaledReplace(tmp, destination)
    }

    fun deleteDatabaseWithCompanions(dbFile: File) {
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        File("${dbFile.absolutePath}-journal").delete()
    }

    private fun syncFileIfExists(file: File) {
        if (!file.exists()) return
        runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                raf.fd.sync()
            }
        }
    }

    /**
     * Startup crash-recovery entry point (FIX 09).
     * MUST be called in HesabatiApplication.onCreate() BEFORE opening Room or generating a new DB key.
     *
     * @param dbValidator Opens the candidate DB file with the candidate key (or plain in test mode),
     *                    executes `PRAGMA integrity_check` and queries core tables (`financial_transactions`).
     */
    suspend fun recoverInterruptedRestore(
        dbValidator: suspend (dbFile: File, keyBytes: ByteArray?, isPlainTestDb: Boolean) -> Unit
    ): RecoveryOutcome = withContext(Dispatchers.IO) {
        val jFile = journalFile
        if (!jFile.exists()) {
            return@withContext RecoveryOutcome.NoRecoveryNeeded
        }

        val journal = readJournalOrNull()
            ?: return@withContext RecoveryOutcome.RecoveryFailed(
                "ملف سجل تعافي الاستعادة تالف ولا يمكن قراءته — تم إيقاف فتح قاعدة البيانات لحماية أموالك. يرجى استعادة نسخة احتياطية سليمة."
            )

        if (journal.stage == RestoreStage.COMMITTED) {
            clearJournalAndArtifacts(journal)
            return@withContext RecoveryOutcome.NoRecoveryNeeded
        }

        val liveFile = File(journal.liveDatabasePath)
        val rollbackFile = File(journal.rollbackDatabasePath)
        val stagingFile = File(journal.stagingDatabasePath)

        val prevKey = journal.wrappedPreviousKeyReference?.let {
            runCatching { securityManager.unwrapRecoveryKeyMaterial(it) }.getOrNull()
        }
        val newKey = journal.wrappedNewKeyReference?.let {
            runCatching { securityManager.unwrapRecoveryKeyMaterial(it) }.getOrNull()
        }

        try {
            when (journal.stage) {
                RestoreStage.PREPARED,
                RestoreStage.OLD_DATABASE_SAVED,
                RestoreStage.OLD_KEY_SAVED -> {
                    // Live DB and key were never swapped yet — verify live DB opens with previous/current key and clean up.
                    val candidateKey = prevKey ?: securityManager.getExistingDatabasePassphraseOrNull()
                    val verifiedLive = runCatching {
                        if (!liveFile.exists()) throw BackupException("ملف قاعدة البيانات الحية غير موجود")
                        dbValidator(liveFile, candidateKey, journal.isPlainTestDb)
                    }
                    if (verifiedLive.isSuccess) {
                        clearJournalAndArtifacts(journal)
                        return@withContext RecoveryOutcome.RolledBackToPrevious(
                            "تم إلغاء عملية استعادة غير مكتملة قبل المساس بقاعدة البيانات واستعادة الوضع الطبيعي بأمان."
                        )
                    }
                    // Try restoring from rollback copy if live was somehow affected
                    return@withContext performVerifiedRollback(journal, liveFile, rollbackFile, prevKey, dbValidator)
                }

                RestoreStage.DATABASE_SWAPPED -> {
                    // DB file was swapped, but key swap may not have completed.
                    // Prefer completing forward if live DB checksum matches & validates with newKey, otherwise rollback!
                    val liveChecksumMatches = liveFile.exists() &&
                        BackupCrypto.sha256Hex(liveFile).equals(journal.databaseChecksum, ignoreCase = true)
                    if (liveChecksumMatches) {
                        val forwardResult = runCatching {
                            val effectiveNewKey = newKey ?: prevKey ?: securityManager.getExistingDatabasePassphraseOrNull()
                            if (newKey != null) {
                                securityManager.replaceDatabasePassphrase(newKey)
                            }
                            writeJournalAtomically(journal.copy(stage = RestoreStage.KEY_SWAPPED))
                            writeJournalAtomically(journal.copy(stage = RestoreStage.VERIFYING))
                            dbValidator(liveFile, effectiveNewKey, journal.isPlainTestDb)
                            writeJournalAtomically(journal.copy(stage = RestoreStage.COMMITTED))
                            clearJournalAndArtifacts(journal)
                        }
                        if (forwardResult.isSuccess) {
                            return@withContext RecoveryOutcome.RecoveredForward(
                                "تم استكمال عملية الاستعادة المتوقفة والتحقق الكامل من تطابق المفتاح وسلامة قاعدة البيانات."
                            )
                        }
                    }
                    return@withContext performVerifiedRollback(journal, liveFile, rollbackFile, prevKey, dbValidator)
                }

                RestoreStage.KEY_SWAPPED,
                RestoreStage.VERIFYING -> {
                    // Both DB and key were swapped before crash — verify live DB + new key; if valid commit, else rollback.
                    val effectiveNewKey = newKey ?: securityManager.getExistingDatabasePassphraseOrNull()
                    val forwardResult = runCatching {
                        if (!liveFile.exists()) throw BackupException("ملف قاعدة البيانات المستعادة مفقود")
                        dbValidator(liveFile, effectiveNewKey, journal.isPlainTestDb)
                        writeJournalAtomically(journal.copy(stage = RestoreStage.COMMITTED))
                        clearJournalAndArtifacts(journal)
                    }
                    if (forwardResult.isSuccess) {
                        return@withContext RecoveryOutcome.RecoveredForward(
                            "تم التحقق من قاعدة البيانات المستعادة بعد التوقف المفاجئ وتأكيد سلامتها بنجاح."
                        )
                    }
                    return@withContext performVerifiedRollback(journal, liveFile, rollbackFile, prevKey, dbValidator)
                }

                RestoreStage.ROLLING_BACK -> {
                    return@withContext performVerifiedRollback(journal, liveFile, rollbackFile, prevKey, dbValidator)
                }

                RestoreStage.COMMITTED -> {
                    clearJournalAndArtifacts(journal)
                    return@withContext RecoveryOutcome.NoRecoveryNeeded
                }
            }
        } finally {
            prevKey?.fill(0)
            newKey?.fill(0)
        }
    }

    private suspend fun performVerifiedRollback(
        journal: RestoreRecoveryJournal,
        liveFile: File,
        rollbackFile: File,
        prevKey: ByteArray?,
        dbValidator: suspend (dbFile: File, keyBytes: ByteArray?, isPlainTestDb: Boolean) -> Unit
    ): RecoveryOutcome {
        return try {
            writeJournalAtomically(journal.copy(stage = RestoreStage.ROLLING_BACK))
            if (!rollbackFile.exists() || rollbackFile.length() == 0L) {
                return RecoveryOutcome.RecoveryFailed(
                    "تعذر التراجع التلقائي لأن نسخة التراجع الاحتياطية مفقودة. تم إيقاف فتح قاعدة بيانات فارغة لحماية بياناتك."
                )
            }
            // Remove WAL/SHM companions of failed live file before restoring rollback
            File("${liveFile.absolutePath}-wal").delete()
            File("${liveFile.absolutePath}-shm").delete()
            File("${liveFile.absolutePath}-journal").delete()

            copyWithSync(rollbackFile, liveFile)
            if (prevKey != null) {
                securityManager.replaceDatabasePassphrase(prevKey)
            }

            val effectivePrevKey = prevKey ?: securityManager.getExistingDatabasePassphraseOrNull()
            dbValidator(liveFile, effectivePrevKey, journal.isPlainTestDb)

            // Only after live rollback DB + key pass integrity_check & table read do we clear journal/rollback
            clearJournalAndArtifacts(journal)
            RecoveryOutcome.RolledBackToPrevious(
                "تم التراجع الآمن واستعادة قاعدة البيانات والمفتاح السابقين بعد التحقق الكامل من سلامتهما."
            )
        } catch (e: Exception) {
            // CRITICAL: Preserve journal & rollbackFile so nothing is lost and app displays Recovery Error Screen!
            RecoveryOutcome.RecoveryFailed(
                "فشل التعافي التلقائي بعد توقف الاستعادة (${e.message ?: "خطأ غير معروف"}). تم الإبقاء على ملفات التعافي بأمان — يرجى المحاولة مرة أخرى أو استعادة نسخة احتياطية."
            )
        }
    }

    companion object {
        const val JOURNAL_FILE_NAME = "restore_recovery_journal.json"
    }
}
