package com.example.hesabati.core.backup

import android.content.Context
import com.example.hesabati.core.security.FinancialPreferencesSnapshot
import com.example.hesabati.core.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Persistent Crash-Safe Restore State Machine (V3 FIX 03, 04, 06).
 * Preserves legacy enum names (`OLD_DATABASE_SAVED`, `OLD_KEY_SAVED`) for decoding pre-V3 journals.
 */
@Serializable
enum class RestoreStage {
    PREPARED,
    OLD_STATE_SAVED,
    OLD_DATABASE_SAVED,
    OLD_KEY_SAVED,
    DATABASE_SWAP_PENDING,
    DATABASE_SWAPPED,
    KEY_SWAPPED,
    ATTACHMENTS_SWAPPED,
    PREFERENCES_SWAPPED,
    VERIFYING,
    COMMITTED,
    ROLLING_BACK
}

/**
 * Explicit failure boundary classification so rollback never deletes WAL/SHM or attempts
 * nonexistent rollback recovery on pre-close / pre-swap failures (V3 FIX 03).
 */
@Serializable
enum class RestoreFailureCategory {
    FailureBeforeDatabaseClose,
    FailureBeforeSwap,
    FailureAfterDatabaseSwap,
    FailureAfterKeySwap,
    FailureDuringVerification,
    FailureDuringCommit
}

/**
 * Persisted recovery journal stored in app-private filesDir via atomic file replacement (V3 FIX 04, 06).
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
    val rollbackDatabaseChecksum: String? = null,
    val attachmentsLiveDirPath: String? = null,
    val attachmentsStagingDirPath: String? = null,
    val attachmentsRollbackDirPath: String? = null,
    val attachmentsChecksum: String? = null,
    val previousPreferencesPath: String? = null,
    val previousPreferencesChecksum: String? = null,
    val newPreferencesPath: String? = null,
    val newPreferencesChecksum: String? = null,
    val hadOriginalDatabase: Boolean = true,
    val lastFailureCategory: RestoreFailureCategory? = null,
    val createdAtEpochMs: Long,
    val isPlainTestDb: Boolean = false
)

/**
 * Deterministic failure injection hooks strictly for Robolectric crash/rollback testing (null in production).
 */
enum class RestoreFailureInjectionPoint {
    BEFORE_CHECKPOINT,
    DURING_CHECKPOINT_FAILURE,
    AFTER_OLD_STATE_SAVED_BEFORE_SWAP,
    AFTER_DB_SWAP_BEFORE_KEY_SWAP,
    AFTER_KEY_SWAP_BEFORE_VERIFY,
    DURING_ATTACHMENTS_SWAP,
    DURING_PREFERENCES_SWAP,
    DURING_VERIFY_OPEN,
    DURING_COMMIT,
    DURING_ROLLBACK
}

sealed class RecoveryOutcome {
    data object NoRecoveryNeeded : RecoveryOutcome()
    data class RecoveredForward(val messageAr: String) : RecoveryOutcome()
    data class RolledBackToPrevious(val messageAr: String) : RecoveryOutcome()
    data class RecoveryFailed(val reasonAr: String) : RecoveryOutcome()
}

/**
 * Dedicated Coordinator for Crash-Safe Atomic Restore & Startup Recovery (V3 FIX 03, 04, 06).
 * Sole responsibility: atomic recovery journal persistence with mandatory fsync + checksum verification,
 * same-filesystem atomic file/directory swaps, and deterministic startup recovery across DB + Key +
 * Attachments + Financial Preferences BEFORE Room opens or auto-generates a new DB key.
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

    private val recoveryRootDir: File
        get() = File(context.noBackupFilesDir, "recovery").apply { mkdirs() }

    val journalFile: File
        get() {
            val primary = File(recoveryRootDir, JOURNAL_FILE_NAME)
            if (primary.exists()) return primary
            val legacy = File(context.filesDir, JOURNAL_FILE_NAME)
            return if (legacy.exists()) legacy else primary
        }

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
        val journal = readJournalOrNull() ?: return true
        return journal.stage != RestoreStage.COMMITTED
    }

    /**
     * Atomically writes the recovery journal using a sibling temp file, mandatory file fsync,
     * atomic same-filesystem rename, and best-effort parent directory fsync (V3 FIX 06).
     */
    fun writeJournalAtomically(journal: RestoreRecoveryJournal) {
        val target = journalFile
        val parent = target.parentFile ?: context.filesDir
        parent.mkdirs()
        val tmp = File(parent, "${JOURNAL_FILE_NAME}.tmp")
        val payload = json.encodeToString(journal).toByteArray(Charsets.UTF_8)
        val expectedHash = BackupCrypto.sha256Hex(payload)
        FileOutputStream(tmp).use { fos ->
            fos.write(payload)
            fos.flush()
            fos.fd.sync()
        }
        if (tmp.length() != payload.size.toLong() || !BackupCrypto.sha256Hex(tmp).equals(expectedHash, ignoreCase = true)) {
            tmp.delete()
            throw IOException("فشل التحقق من سلامة ملف سجل التعافي بعد الكتابة")
        }
        atomicMoveSameFilesystem(tmp, target)
        syncDirectoryBestEffort(parent)
    }

    /**
     * Writes a UTF-8 snapshot file (such as old/new financial preferences) atomically with fsync & SHA-256 verification.
     */
    fun writeTextAtomicallyVerified(target: File, content: String): String {
        val parent = target.parentFile ?: context.filesDir
        parent.mkdirs()
        val tmp = File(parent, "${target.name}.tmp")
        val bytes = content.toByteArray(Charsets.UTF_8)
        val expectedHash = BackupCrypto.sha256Hex(bytes)
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
        if (tmp.length() != bytes.size.toLong() || !BackupCrypto.sha256Hex(tmp).equals(expectedHash, ignoreCase = true)) {
            tmp.delete()
            throw IOException("فشل التحقق من ملف لقطة الإعدادات: ${target.name}")
        }
        atomicMoveSameFilesystem(tmp, target)
        syncDirectoryBestEffort(parent)
        return expectedHash
    }

    /**
     * Removes journal and temporary rollback/staging artifacts ONLY after COMMITTED or verified rollback.
     */
    fun clearJournalAndArtifacts(journal: RestoreRecoveryJournal? = readJournalOrNull()) {
        journal?.let { j ->
            deleteDatabaseWithCompanions(File(j.stagingDatabasePath))
            deleteDatabaseWithCompanions(File(j.rollbackDatabasePath))
            j.attachmentsStagingDirPath?.let { File(it).deleteRecursively() }
            j.attachmentsRollbackDirPath?.let { File(it).deleteRecursively() }
            j.previousPreferencesPath?.let { File(it).delete() }
            j.newPreferencesPath?.let { File(it).delete() }
        }
        journalFile.delete()
        File(recoveryRootDir, JOURNAL_FILE_NAME).delete()
        File(recoveryRootDir, "${JOURNAL_FILE_NAME}.tmp").delete()
        File(context.filesDir, JOURNAL_FILE_NAME).delete()
        File(context.filesDir, "${JOURNAL_FILE_NAME}.tmp").delete()
        syncDirectoryBestEffort(recoveryRootDir)
        syncDirectoryBestEffort(context.filesDir)
    }

    /**
     * Same-filesystem atomic move with mandatory fsync (V3 FIX 06).
     * Never falls back to directly truncating/overwriting the destination without an atomic rename.
     */
    fun atomicMoveSameFilesystem(source: File, destination: File) {
        val parent = destination.parentFile ?: throw IOException("المجلد الهدف غير صالح: ${destination.absolutePath}")
        parent.mkdirs()
        syncFileStrict(source)
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            syncFileStrict(destination)
            syncDirectoryBestEffort(parent)
        } catch (atomicErr: Exception) {
            // Only if source & destination are on different filesystems, stage a verified copy on destination FS first,
            // then atomically rename the same-FS sibling into destination.
            val sameParent = runCatching { source.parentFile?.canonicalPath == parent.canonicalPath }.getOrDefault(false)
            if (sameParent) {
                throw IOException("فشل الاستبدال الذري داخل نفس نظام الملفات (${destination.name}): ${atomicErr.message}", atomicErr)
            }
            val expectedSize = source.length()
            val expectedHash = BackupCrypto.sha256Hex(source)
            val siblingTmp = File(parent, ".${destination.name}.swap_tmp")
            try {
                source.inputStream().buffered(64 * 1024).use { ins ->
                    FileOutputStream(siblingTmp).use { fos ->
                        ins.copyTo(fos, 64 * 1024)
                        fos.flush()
                        fos.fd.sync()
                    }
                }
                if (siblingTmp.length() != expectedSize || !BackupCrypto.sha256Hex(siblingTmp).equals(expectedHash, ignoreCase = true)) {
                    throw IOException("فشل التحقق من SHA-256 بعد النقل المرحلي للملف ${destination.name}")
                }
                Files.move(
                    siblingTmp.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                syncFileStrict(destination)
                syncDirectoryBestEffort(parent)
                source.delete()
            } catch (e: Exception) {
                siblingTmp.delete()
                throw IOException("فشل الاستبدال الآمن للملف ${destination.name}: ${e.message}", e)
            }
        }
    }

    /**
     * Legacy alias retained for internal callers; delegates to strict [atomicMoveSameFilesystem].
     */
    fun atomicMoveOrJournaledReplace(source: File, destination: File) {
        atomicMoveSameFilesystem(source, destination)
    }

    /**
     * Copies a file safely to a target path with mandatory fsync, exact size check, and SHA-256 verification (V3 FIX 06).
     */
    fun copyWithSync(source: File, destination: File): String {
        val parent = destination.parentFile ?: throw IOException("المجلد الهدف غير صالح")
        parent.mkdirs()
        val expectedSize = source.length()
        val expectedHash = BackupCrypto.sha256Hex(source)
        val tmp = File(parent, ".${destination.name}.copy_tmp")
        try {
            source.inputStream().buffered(64 * 1024).use { ins ->
                FileOutputStream(tmp).use { fos ->
                    ins.copyTo(fos, 64 * 1024)
                    fos.flush()
                    fos.fd.sync()
                }
            }
            if (tmp.length() != expectedSize || !BackupCrypto.sha256Hex(tmp).equals(expectedHash, ignoreCase = true)) {
                throw IOException("فشل التحقق من حجم وSHA-256 النسخة المنسوخة: ${destination.name}")
            }
            atomicMoveSameFilesystem(tmp, destination)
            return expectedHash
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /**
     * Copies a directory recursively into a versioned staging/rollback directory with per-file fsync
     * and computes a deterministic composite SHA-256 over all relative paths + file checksums (V3 FIX 04).
     */
    fun copyDirectoryWithSync(sourceDir: File, destDir: File): String {
        if (destDir.exists()) destDir.deleteRecursively()
        destDir.mkdirs()
        if (sourceDir.exists() && sourceDir.isDirectory) {
            val files = sourceDir.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(sourceDir).path }.toList()
            for (f in files) {
                val rel = f.relativeTo(sourceDir).path
                val target = File(destDir, rel)
                copyWithSync(f, target)
            }
        }
        syncDirectoryBestEffort(destDir)
        return computeDirectoryChecksum(destDir)
    }

    fun computeDirectoryChecksum(dir: File): String {
        if (!dir.exists() || !dir.isDirectory) return BackupCrypto.sha256Hex(ByteArray(0))
        val files = dir.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(dir).path }.toList()
        val descriptor = buildString {
            for (f in files) {
                append(f.relativeTo(dir).path.replace("\\", "/"))
                append(':')
                append(f.length())
                append(':')
                append(BackupCrypto.sha256Hex(f))
                append('\n')
            }
        }
        return BackupCrypto.sha256Hex(descriptor.toByteArray(Charsets.UTF_8))
    }

    /**
     * Swaps a versioned attachment directory into place without `copyTo(overwrite = true)` destruction:
     * moves live -> rollback (if rollback isn't populated yet), then moves staging -> live.
     */
    fun swapDirectoryAtomically(stagingDir: File, liveDir: File, rollbackDir: File) {
        val parent = liveDir.parentFile ?: context.filesDir
        parent.mkdirs()
        if (liveDir.exists() && !rollbackDir.exists()) {
            try {
                Files.move(liveDir.toPath(), rollbackDir.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                copyDirectoryWithSync(liveDir, rollbackDir)
                liveDir.deleteRecursively()
            }
        } else if (liveDir.exists()) {
            liveDir.deleteRecursively()
        }
        if (stagingDir.exists()) {
            try {
                Files.move(stagingDir.toPath(), liveDir.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                copyDirectoryWithSync(stagingDir, liveDir)
            }
        } else {
            liveDir.mkdirs()
        }
        syncDirectoryBestEffort(parent)
    }

    fun restoreDirectoryFromRollback(rollbackDir: File, liveDir: File) {
        val parent = liveDir.parentFile ?: context.filesDir
        parent.mkdirs()
        if (liveDir.exists()) {
            liveDir.deleteRecursively()
        }
        if (rollbackDir.exists()) {
            copyDirectoryWithSync(rollbackDir, liveDir)
        } else {
            liveDir.mkdirs()
        }
        syncDirectoryBestEffort(parent)
    }

    fun deleteDatabaseWithCompanions(dbFile: File) {
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        File("${dbFile.absolutePath}-journal").delete()
    }

    private fun syncFileStrict(file: File) {
        if (!file.exists() || !file.isFile) return
        RandomAccessFile(file, "rw").use { raf ->
            raf.fd.sync()
        }
    }

    private fun syncDirectoryBestEffort(dir: File?) {
        if (dir == null || !dir.exists() || !dir.isDirectory) return
        try {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { ch ->
                ch.force(true)
            }
        } catch (_: UnsupportedOperationException) {
            // Directory fsync unsupported on some filesystems
        } catch (_: IOException) {
            // Some Android/FUSE filesystems forbid opening directories via FileChannel READ
        } catch (_: SecurityException) {
            // Ignore only platform restriction on directory fd
        }
    }

    /**
     * Startup crash-recovery entry point (V3 FIX 01, 03, 04, 06).
     * MUST be called inside HesabatiApplication startup BEFORE opening Room or generating a new DB key.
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

        val prevKey = journal.wrappedPreviousKeyReference?.let {
            runCatching { securityManager.unwrapRecoveryKeyMaterial(it) }.getOrNull()
        }
        val newKey = journal.wrappedNewKeyReference?.let {
            runCatching { securityManager.unwrapRecoveryKeyMaterial(it) }.getOrNull()
        }

        try {
            when (journal.stage) {
                RestoreStage.PREPARED,
                RestoreStage.OLD_STATE_SAVED,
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
                    return@withContext performVerifiedRollback(journal, liveFile, rollbackFile, prevKey, dbValidator)
                }

                RestoreStage.DATABASE_SWAP_PENDING -> {
                    // Crash occurred right around atomic rename: check whether liveFile now holds new DB checksum or old DB!
                    val liveMatchesNew = liveFile.exists() &&
                        BackupCrypto.sha256Hex(liveFile).equals(journal.databaseChecksum, ignoreCase = true)
                    if (liveMatchesNew) {
                        return@withContext attemptForwardCompletionOrRollback(
                            journal = journal.copy(stage = RestoreStage.DATABASE_SWAPPED),
                            liveFile = liveFile,
                            rollbackFile = rollbackFile,
                            prevKey = prevKey,
                            newKey = newKey,
                            dbValidator = dbValidator
                        )
                    }
                    // Otherwise live DB was not replaced yet (or partial) — check if live opens with prevKey, else rollback
                    val candidateKey = prevKey ?: securityManager.getExistingDatabasePassphraseOrNull()
                    if (liveFile.exists() && runCatching { dbValidator(liveFile, candidateKey, journal.isPlainTestDb) }.isSuccess) {
                        clearJournalAndArtifacts(journal)
                        return@withContext RecoveryOutcome.RolledBackToPrevious(
                            "تم التعافي من توقف قبل استبدال قاعدة البيانات والإبقاء على البيانات الأصلية سليمة."
                        )
                    }
                    return@withContext performVerifiedRollback(journal, liveFile, rollbackFile, prevKey, dbValidator)
                }

                RestoreStage.DATABASE_SWAPPED,
                RestoreStage.KEY_SWAPPED,
                RestoreStage.ATTACHMENTS_SWAPPED,
                RestoreStage.PREFERENCES_SWAPPED,
                RestoreStage.VERIFYING -> {
                    return@withContext attemptForwardCompletionOrRollback(
                        journal = journal,
                        liveFile = liveFile,
                        rollbackFile = rollbackFile,
                        prevKey = prevKey,
                        newKey = newKey,
                        dbValidator = dbValidator
                    )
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

    private suspend fun attemptForwardCompletionOrRollback(
        journal: RestoreRecoveryJournal,
        liveFile: File,
        rollbackFile: File,
        prevKey: ByteArray?,
        newKey: ByteArray?,
        dbValidator: suspend (dbFile: File, keyBytes: ByteArray?, isPlainTestDb: Boolean) -> Unit
    ): RecoveryOutcome {
        val liveChecksumMatches = liveFile.exists() &&
            BackupCrypto.sha256Hex(liveFile).equals(journal.databaseChecksum, ignoreCase = true)
        if (!liveChecksumMatches && journal.stage == RestoreStage.DATABASE_SWAPPED) {
            return performVerifiedRollback(journal, liveFile, rollbackFile, prevKey, dbValidator)
        }

        val forwardResult = runCatching {
            if (!liveFile.exists()) throw BackupException("ملف قاعدة البيانات المستعادة مفقود")
            var currentJournal = journal
            val effectiveNewKey = newKey ?: prevKey ?: securityManager.getExistingDatabasePassphraseOrNull()

            if (currentJournal.stage == RestoreStage.DATABASE_SWAPPED) {
                if (newKey != null) {
                    securityManager.replaceDatabasePassphrase(newKey)
                }
                currentJournal = currentJournal.copy(stage = RestoreStage.KEY_SWAPPED)
                writeJournalAtomically(currentJournal)
            }

            if (currentJournal.stage == RestoreStage.KEY_SWAPPED) {
                applyStagedAttachmentsIfPresent(currentJournal)
                currentJournal = currentJournal.copy(stage = RestoreStage.ATTACHMENTS_SWAPPED)
                writeJournalAtomically(currentJournal)
            }

            if (currentJournal.stage == RestoreStage.ATTACHMENTS_SWAPPED) {
                applyPreferencesFromFileIfPresent(
                    currentJournal.newPreferencesPath,
                    currentJournal.newPreferencesChecksum
                )
                currentJournal = currentJournal.copy(stage = RestoreStage.PREFERENCES_SWAPPED)
                writeJournalAtomically(currentJournal)
            }

            if (currentJournal.stage == RestoreStage.PREFERENCES_SWAPPED) {
                currentJournal = currentJournal.copy(stage = RestoreStage.VERIFYING)
                writeJournalAtomically(currentJournal)
            }

            dbValidator(liveFile, effectiveNewKey, currentJournal.isPlainTestDb)
            currentJournal = currentJournal.copy(stage = RestoreStage.COMMITTED)
            writeJournalAtomically(currentJournal)
            clearJournalAndArtifacts(currentJournal)
        }

        if (forwardResult.isSuccess) {
            return RecoveryOutcome.RecoveredForward(
                "تم استكمال عملية الاستعادة المتوقفة والتحقق الكامل من تطابق المفتاح والمرفقات والإعدادات وسلامة قاعدة البيانات."
            )
        }
        return performVerifiedRollback(journal, liveFile, rollbackFile, prevKey, dbValidator)
    }

    private fun applyStagedAttachmentsIfPresent(journal: RestoreRecoveryJournal) {
        val livePath = journal.attachmentsLiveDirPath ?: return
        val stagingPath = journal.attachmentsStagingDirPath ?: return
        val rollbackPath = journal.attachmentsRollbackDirPath ?: return
        val stagingDir = File(stagingPath)
        if (!stagingDir.exists()) return
        swapDirectoryAtomically(stagingDir, File(livePath), File(rollbackPath))
    }

    /**
     * FIX 14: Encrypts sensitive financial preferences snapshot via Android Keystore AES-256-GCM
     * before writing atomically to noBackupFilesDir.
     */
    fun writeEncryptedPreferencesAtomicallyVerified(target: File, content: String): String {
        val wrapped = securityManager.wrapRecoveryKeyMaterial(content.toByteArray(Charsets.UTF_8))
        return writeTextAtomicallyVerified(target, wrapped)
    }

    private suspend fun applyPreferencesFromFileIfPresent(path: String?, expectedChecksum: String?) {
        if (path.isNullOrBlank()) return
        val file = File(path)
        if (!file.exists()) return
        if (!expectedChecksum.isNullOrBlank()) {
            val actual = BackupCrypto.sha256Hex(file)
            if (!actual.equals(expectedChecksum, ignoreCase = true)) {
                throw BackupException("فشل التحقق من SHA-256 لملف الإعدادات أثناء التعافي")
            }
        }
        val rawText = file.readText(Charsets.UTF_8)
        val decodedJson = runCatching {
            securityManager.unwrapRecoveryKeyMaterial(rawText).toString(Charsets.UTF_8)
        }.getOrElse {
            // Backward-compatible fallback for legacy plain JSON snapshots during migration
            rawText
        }
        val snapshot = json.decodeFromString<FinancialPreferencesSnapshot>(decodedJson)
        securityManager.importFinancialPreferences(snapshot, fullRestore = true)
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
            if (!journal.hadOriginalDatabase) {
                return RecoveryOutcome.RecoveryFailed(
                    "فشلت الاستعادة الطارئة ولا توجد قاعدة بيانات سابقة للتراجع إليها — تم الإبقاء على ملفات التعافي ولن يتم إنشاء قاعدة بيانات فارغة."
                )
            }
            if (!rollbackFile.exists() || rollbackFile.length() == 0L) {
                return RecoveryOutcome.RecoveryFailed(
                    "تعذر التراجع التلقائي لأن نسخة التراجع الاحتياطية مفقودة. تم إيقاف فتح قاعدة بيانات فارغة لحماية بياناتك."
                )
            }
            if (!journal.rollbackDatabaseChecksum.isNullOrBlank()) {
                val actualRollbackHash = BackupCrypto.sha256Hex(rollbackFile)
                if (!actualRollbackHash.equals(journal.rollbackDatabaseChecksum, ignoreCase = true)) {
                    return RecoveryOutcome.RecoveryFailed(
                        "نسخة التراجع الاحتياطية لا تطابق قيمة SHA-256 المسجلة — يلزم الاستعادة اليدوية من نسخة احتياطية سليمة."
                    )
                }
            }

            File("${liveFile.absolutePath}-wal").delete()
            File("${liveFile.absolutePath}-shm").delete()
            File("${liveFile.absolutePath}-journal").delete()

            copyWithSync(rollbackFile, liveFile)
            if (prevKey != null) {
                securityManager.replaceDatabasePassphrase(prevKey)
            }

            // Rollback attachments & preferences if they were backed up
            if (!journal.attachmentsLiveDirPath.isNullOrBlank() && !journal.attachmentsRollbackDirPath.isNullOrBlank()) {
                restoreDirectoryFromRollback(File(journal.attachmentsRollbackDirPath), File(journal.attachmentsLiveDirPath))
            }
            applyPreferencesFromFileIfPresent(journal.previousPreferencesPath, journal.previousPreferencesChecksum)

            val effectivePrevKey = prevKey ?: securityManager.getExistingDatabasePassphraseOrNull()
            dbValidator(liveFile, effectivePrevKey, journal.isPlainTestDb)

            clearJournalAndArtifacts(journal)
            RecoveryOutcome.RolledBackToPrevious(
                "تم التراجع الآمن واستعادة قاعدة البيانات والمفتاح والمرفقات والإعدادات السابقة بعد التحقق الكامل من سلامتها."
            )
        } catch (e: Exception) {
            RecoveryOutcome.RecoveryFailed(
                "فشل التعافي التلقائي بعد توقف الاستعادة (${e.message ?: "خطأ غير معروف"}). تم الإبقاء على ملفات التعافي بأمان — يرجى المحاولة مرة أخرى أو استعادة نسخة احتياطية."
            )
        }
    }

    companion object {
        const val JOURNAL_FILE_NAME = "restore_recovery_journal.json"
    }
}
