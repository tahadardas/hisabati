package com.example.hesabati.core.backup

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.hesabati.HesabatiApplication
import com.example.hesabati.core.database.AuditLogEntity
import com.example.hesabati.core.database.BackupHistoryEntity
import com.example.hesabati.core.database.DatabaseMaintenanceCoordinator
import com.example.hesabati.core.database.HesabatiDatabase
import com.example.hesabati.core.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Extensible BackupProvider contract (supports local storage & Android SAF / Google Drive).
 */
interface BackupProvider {
    val providerName: String
    suspend fun exportBackup(sourceBackupFile: File, targetUri: Uri? = null): Result<String>
}

@Serializable
data class BackupManifest(
    val app: String = "HESABATI",
    val formatVersion: Int = BackupCrypto.FORMAT_VERSION_V2.toInt(),
    val schemaVersion: Int = HesabatiDatabase.SCHEMA_VERSION,
    val createdAtEpochMs: Long,
    val tier: String = "MANUAL",
    val dbSizeBytes: Long,
    val dbChecksumSha256: String,
    val includesDatabaseKey: Boolean = true,
    val keyChecksumSha256: String? = null,
    val isPlainTestDb: Boolean = false
)

@Serializable
private data class RestoreJournalState(
    val startedAtEpochMs: Long,
    val rollbackDbPath: String,
    val stage: String
)

/**
 * Cryptographic Authenticated Backup Engine for `.hesabati-backup` files.
 * - Supports Format Version 2 (device-independent: embeds SQLCipher DB key inside the AES-256-GCM recovery container)
 *   and backward-compatible reading of legacy Format Version 1.
 * - Uses PBKDF2WithHmacSHA256 (100,000 iterations, random 16-byte salt) + AES-256-GCM (12-byte IV, 128-bit auth tag).
 * - Binds header magic + format version via GCM AAD.
 */
object BackupCrypto {
    private val MAGIC = byteArrayOf('H'.code.toByte(), 'S'.code.toByte(), 'B'.code.toByte(), 'T'.code.toByte())
    const val FORMAT_VERSION_V1: Byte = 1
    const val FORMAT_VERSION_V2: Byte = 2
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val PBKDF2_ITERATIONS = 100_000
    private const val KEY_BITS = 256

    data class DecryptedPayload(
        val formatVersion: Int,
        val zipBytes: ByteArray
    )

    fun encrypt(
        plainZipBytes: ByteArray,
        recoveryPassphrase: String,
        formatVersion: Byte = FORMAT_VERSION_V2
    ): ByteArray {
        require(recoveryPassphrase.length >= 6) { "مفتاح الاستعادة يجب أن يتكون من 6 أحرف على الأقل" }
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(recoveryPassphrase, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(buildAad(formatVersion))
        val ciphertext = cipher.doFinal(plainZipBytes)

        val out = ByteArrayOutputStream(MAGIC.size + 1 + SALT_LEN + IV_LEN + ciphertext.size)
        out.write(MAGIC)
        out.write(formatVersion.toInt())
        out.write(salt)
        out.write(iv)
        out.write(ciphertext)
        return out.toByteArray()
    }

    fun decryptWithVersion(encryptedBytes: ByteArray, recoveryPassphrase: String): DecryptedPayload {
        val headerSize = MAGIC.size + 1 + SALT_LEN + IV_LEN
        if (encryptedBytes.size <= headerSize + 16) {
            throw BackupException("ملف النسخة الاحتياطية تالف أو غير مكتمل")
        }
        val magicSlice = encryptedBytes.copyOfRange(0, MAGIC.size)
        if (!magicSlice.contentEquals(MAGIC)) {
            throw BackupException("صيغة الملف غير صالحة — ليس ملف .hesabati-backup")
        }
        val version = encryptedBytes[MAGIC.size]
        if (version != FORMAT_VERSION_V1 && version != FORMAT_VERSION_V2) {
            throw BackupException("إصدار النسخة الاحتياطية غير مدعوم ($version)")
        }
        val saltStart = MAGIC.size + 1
        val ivStart = saltStart + SALT_LEN
        val cipherStart = ivStart + IV_LEN

        val salt = encryptedBytes.copyOfRange(saltStart, ivStart)
        val iv = encryptedBytes.copyOfRange(ivStart, cipherStart)
        val ciphertext = encryptedBytes.copyOfRange(cipherStart, encryptedBytes.size)
        val key = deriveKey(recoveryPassphrase, salt)

        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(buildAad(version))
            cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            throw BackupException("كلمة الاستعادة غير صحيحة أو تم العبث بملف النسخة الاحتياطية")
        } catch (e: Exception) {
            throw BackupException("فشل فك تشفير النسخة الاحتياطية: ${e.message}")
        }
        return DecryptedPayload(version.toInt(), plain)
    }

    fun decrypt(encryptedBytes: ByteArray, recoveryPassphrase: String): ByteArray =
        decryptWithVersion(encryptedBytes, recoveryPassphrase).zipBytes

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun buildAad(version: Byte): ByteArray =
        if (version == FORMAT_VERSION_V1) MAGIC else MAGIC + byteArrayOf(version)

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }
}

class BackupException(override val message: String) : IllegalStateException(message)

class BackupEngine(
    private val context: Context,
    private val database: HesabatiDatabase,
    private val securityManager: SecurityManager? = null,
    private val maintenanceCoordinator: DatabaseMaintenanceCoordinator? = null
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val backupsDir: File
        get() = File(context.filesDir, "backups").apply { mkdirs() }

    private fun activeDb(): HesabatiDatabase = maintenanceCoordinator?.currentDatabase() ?: database
    private fun isRobolectric(): Boolean = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    private suspend fun <T> runExclusive(block: suspend (HesabatiDatabase) -> T): T {
        val coordinator = maintenanceCoordinator
        return if (coordinator != null) {
            coordinator.withExclusiveMaintenance(block)
        } else {
            block(database)
        }
    }

    /**
     * Creates a consistent, WAL-checkpointed, AES-256-GCM encrypted `.hesabati-backup` archive (Format v2).
     * Embeds the SQLCipher DB key inside the encrypted recovery container so backups restore cleanly on a new device.
     */
    suspend fun createLocalBackup(
        recoveryPassphrase: String,
        tier: String = "MANUAL"
    ): BackupHistoryEntity = withContext(Dispatchers.IO) {
        require(recoveryPassphrase.length >= 6) { "مفتاح الاستعادة يجب أن يتكون من 6 أحرف على الأقل" }

        runExclusive { db ->
            // 1. Flush WAL cleanly and verify busy == 0
            var checkpoint = db.checkpointWal()
            if (!checkpoint.isClean) {
                checkpoint = db.checkpointWal()
            }
            if (!checkpoint.isClean) {
                throw BackupException("قاعدة البيانات مشغولة بعملية كتابة حالياً — تعذر إنشاء نسخة احتياطية متسقة، يرجى المحاولة بعد ثوانٍ")
            }

            val dbFile = resolveDatabaseFile(db)
            if (!dbFile.exists() || dbFile.length() == 0L) {
                throw BackupException("ملف قاعدة البيانات غير متوفر لإنشاء نسخة احتياطية")
            }
            val dbBytes = dbFile.readBytes()
            val dbChecksum = BackupCrypto.sha256Hex(dbBytes)

            // Fetch raw SQLCipher key to embed inside the AES-256-GCM recovery-passphrase container
            val dbKeyBytes: ByteArray? = if (!isRobolectric() && securityManager != null) {
                securityManager.getOrCreateDatabasePassphrase()
            } else {
                securityManager?.let { runCatching { it.getOrCreateDatabasePassphrase() }.getOrNull() }
            }

            try {
                val keyChecksum = dbKeyBytes?.let { BackupCrypto.sha256Hex(it) }
                val manifest = BackupManifest(
                    app = "HESABATI",
                    formatVersion = BackupCrypto.FORMAT_VERSION_V2.toInt(),
                    schemaVersion = HesabatiDatabase.SCHEMA_VERSION,
                    createdAtEpochMs = System.currentTimeMillis(),
                    tier = tier,
                    dbSizeBytes = dbBytes.size.toLong(),
                    dbChecksumSha256 = dbChecksum,
                    includesDatabaseKey = dbKeyBytes != null,
                    keyChecksumSha256 = keyChecksum,
                    isPlainTestDb = isRobolectric()
                )
                val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)

                // 2. Build ZIP payload containing manifest + DB snapshot + wrapped SQLCipher key
                val zipBytes = ByteArrayOutputStream().use { baos ->
                    ZipOutputStream(baos).use { zos ->
                        zos.putNextEntry(ZipEntry(ENTRY_MANIFEST))
                        zos.write(manifestBytes)
                        zos.closeEntry()

                        zos.putNextEntry(ZipEntry(ENTRY_DATABASE))
                        zos.write(dbBytes)
                        zos.closeEntry()

                        if (dbKeyBytes != null) {
                            zos.putNextEntry(ZipEntry(ENTRY_SQLCIPHER_KEY))
                            zos.write(dbKeyBytes)
                            zos.closeEntry()
                        }
                    }
                    baos.toByteArray()
                }

                // 3. Encrypt ZIP payload with Format Version 2 AES-256-GCM
                val encryptedBytes = BackupCrypto.encrypt(zipBytes, recoveryPassphrase, BackupCrypto.FORMAT_VERSION_V2)
                val fileChecksum = BackupCrypto.sha256Hex(encryptedBytes)

                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val fileName = "hesabati_${tier.lowercase(Locale.US)}_$stamp.hesabati-backup"
                val tmpFile = File(backupsDir, "$fileName.tmp")
                val outFile = File(backupsDir, fileName)
                tmpFile.writeBytes(encryptedBytes)
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.copyTo(outFile, overwrite = true)
                    tmpFile.delete()
                }

                val history = BackupHistoryEntity(
                    fileName = fileName,
                    filePath = outFile.absolutePath,
                    sizeBytes = outFile.length(),
                    checksumSha256 = fileChecksum,
                    tier = tier,
                    destination = "LOCAL"
                )
                db.closingReportingDao().insertBackupHistory(history)
                enforceRetentionPolicy(db)
                history
            } finally {
                dbKeyBytes?.fill(0)
            }
        }
    }

    /**
     * Exports an encrypted backup file to any SAF destination (including Google Drive via Android SAF),
     * streaming in bounded chunks and verifying actual bytes written.
     */
    suspend fun exportBackupToUri(backupFile: File, targetUri: Uri): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            if (!backupFile.exists() || !backupFile.canRead()) {
                throw BackupException("ملف النسخة الاحتياطية غير موجود أو لا يمكن قراءته")
            }
            var totalWritten = 0L
            context.contentResolver.openOutputStream(targetUri)?.use { os ->
                backupFile.inputStream().use { ins ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = ins.read(buffer)
                        if (read <= 0) break
                        os.write(buffer, 0, read)
                        totalWritten += read
                    }
                }
                os.flush()
            } ?: throw BackupException("تعذر فتح وجهة التصدير المحددة — يرجى إعادة منح صلاحية المجلد")
            if (totalWritten != backupFile.length()) {
                throw BackupException("لم يكتمل تصدير النسخة الاحتياطية بشكل كامل")
            }
            totalWritten
        }
    }

    /**
     * Reads an encrypted backup safely from a Content Uri with strict size cap before restoring.
     */
    suspend fun restoreFromUri(
        sourceUri: Uri,
        recoveryPassphrase: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = context.contentResolver.openInputStream(sourceUri)?.use { ins ->
                readBoundedStream(ins, MAX_ENCRYPTED_BYTES)
            } ?: throw BackupException("تعذر قراءة ملف النسخة الاحتياطية من المصدر المحدد")
            restoreFromEncryptedBytes(bytes, recoveryPassphrase).getOrThrow()
        }
    }

    /**
     * Safe Atomic Restore Pipeline:
     * 1. Bounded size & AES-256-GCM decryption (v2 + legacy v1 support)
     * 2. ZIP bomb, entry-count, path-traversal, and duplicate-entry protection
     * 3. Structured JSON Manifest parsing & Schema Version compatibility check
     * 4. Mandatory SHA-256 & exact byte-size verification for DB and key
     * 5. Staging DB verification: open SQLCipher/SQLite + PRAGMA integrity_check + core table query
     * 6. Exclusive maintenance lock -> save rollback DB + rollback key + write restore journal
     * 7. Close Room -> remove WAL/SHM -> swap DB file & replace Keystore DB key -> reopen Room -> verify
     * 8. Automatic rollback of BOTH DB file and key on any failure.
     */
    suspend fun restoreFromEncryptedBytes(
        encryptedBytes: ByteArray,
        recoveryPassphrase: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (encryptedBytes.size.toLong() > MAX_ENCRYPTED_BYTES) {
                throw BackupException("حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح (250MB)")
            }
            val decrypted = BackupCrypto.decryptWithVersion(encryptedBytes, recoveryPassphrase)
            val entries = extractZipSafely(decrypted.zipBytes)

            val manifestRaw = entries[ENTRY_MANIFEST]?.toString(Charsets.UTF_8)
                ?: throw BackupException("النسخة الاحتياطية لا تحتوي على ملف Manifest صالح")
            val dbBytes = entries[ENTRY_DATABASE]
                ?: throw BackupException("النسخة الاحتياطية لا تحتوي على ملف قاعدة البيانات")
            val embeddedKeyBytes = entries[ENTRY_SQLCIPHER_KEY]

            val manifest = try {
                json.decodeFromString<BackupManifest>(manifestRaw)
            } catch (e: Exception) {
                throw BackupException("تعذر قراءة بيانات Manifest في النسخة الاحتياطية (تالف أو غير صالح)")
            }

            if (manifest.app != "HESABATI") {
                throw BackupException("ملف النسخة الاحتياطية لا يخص تطبيق حساباتي")
            }
            if (manifest.schemaVersion < 1 || manifest.schemaVersion > HesabatiDatabase.SCHEMA_VERSION) {
                throw BackupException(
                    "إصدار قاعدة البيانات في النسخة (${manifest.schemaVersion}) أحدث من إصدار التطبيق الحالي (${HesabatiDatabase.SCHEMA_VERSION}) — يرجى تحديث التطبيق أولاً"
                )
            }
            if (manifest.dbSizeBytes != dbBytes.size.toLong()) {
                throw BackupException("حجم قاعدة البيانات لا يطابق قيمة Manifest — الملف تالف")
            }
            if (manifest.dbChecksumSha256.isBlank()) {
                throw BackupException("قيمة التحقق SHA-256 مفقودة في Manifest")
            }
            val actualDbHash = BackupCrypto.sha256Hex(dbBytes)
            if (!manifest.dbChecksumSha256.equals(actualDbHash, ignoreCase = true)) {
                throw BackupException("فشل التحقق من سلامة البيانات (Checksum Mismatch)")
            }

            if (manifest.includesDatabaseKey) {
                val key = embeddedKeyBytes
                    ?: throw BackupException("النسخة الاحتياطية (إصدار 2) تفتقد مفتاح التشفير المضمن")
                if (key.size != 32) {
                    throw BackupException("مفتاح قاعدة البيانات المضمن غير صالح")
                }
                val expectedKeyHash = manifest.keyChecksumSha256
                if (expectedKeyHash.isNullOrBlank() || !expectedKeyHash.equals(BackupCrypto.sha256Hex(key), ignoreCase = true)) {
                    throw BackupException("فشل التحقق من سلامة مفتاح قاعدة البيانات المضمن")
                }
            } else if (decrypted.formatVersion == BackupCrypto.FORMAT_VERSION_V1.toInt() && !isRobolectric()) {
                // Legacy v1 backup: can only open on the same device whose Keystore still holds the matching SQLCipher key
            }

            // Stage DB file and validate BEFORE touching the live database
            val stagingFile = File(backupsDir, "staging_restore_${System.currentTimeMillis()}.db")
            stagingFile.writeBytes(dbBytes)
            val keyToValidate = embeddedKeyBytes ?: securityManager?.getOrCreateDatabasePassphrase()
            try {
                validateStagedDatabase(stagingFile, keyToValidate, manifest.isPlainTestDb)
            } catch (e: Exception) {
                stagingFile.delete()
                File("${stagingFile.absolutePath}-wal").delete()
                File("${stagingFile.absolutePath}-shm").delete()
                if (decrypted.formatVersion == BackupCrypto.FORMAT_VERSION_V1.toInt()) {
                    throw BackupException("تعذر فتح النسخة القديمة (إصدار 1) على هذا الجهاز لأن مفتاح التشفير مرتبط بالجهاز الأصلي فقط. يرجى إنشاء نسخة احتياطية حديثة (إصدار 2).")
                }
                throw BackupException("فشل فحص سلامة قاعدة البيانات المستعادة قبل الاستبدال: ${e.message}")
            }

            // Exclusive maintenance lock: backup current DB & key, close Room, swap atomically, reopen & verify
            runExclusive { currentDb ->
                val liveDbFile = resolveDatabaseFile(currentDb)
                val rollbackFile = File(backupsDir, "pre_restore_rollback.db")
                val journalFile = File(backupsDir, "restore_journal.json")
                val previousKey: ByteArray? = securityManager?.let {
                    runCatching { it.getOrCreateDatabasePassphrase() }.getOrNull()
                }

                try {
                    currentDb.checkpointWal()
                    if (liveDbFile.exists()) {
                        liveDbFile.copyTo(rollbackFile, overwrite = true)
                    }
                    journalFile.writeText(
                        json.encodeToString(
                            RestoreJournalState(
                                startedAtEpochMs = System.currentTimeMillis(),
                                rollbackDbPath = rollbackFile.absolutePath,
                                stage = "SWAPPING"
                            )
                        )
                    )

                    // Close active Room handles before touching files
                    maintenanceCoordinator?.closeActiveDatabaseLocked() ?: run {
                        if (currentDb.isOpen) currentDb.close()
                    }

                    // Clean WAL/SHM companions before swap
                    File("${liveDbFile.absolutePath}-wal").delete()
                    File("${liveDbFile.absolutePath}-shm").delete()

                    // Swap DB file + update wrapped Keystore DB key if v2
                    stagingFile.copyTo(liveDbFile, overwrite = true)
                    if (embeddedKeyBytes != null && securityManager != null) {
                        securityManager.replaceDatabasePassphrase(embeddedKeyBytes)
                    }

                    // Reopen database & verify live read
                    if (maintenanceCoordinator != null) {
                        val reopened = maintenanceCoordinator.reopenDatabaseLocked()
                        reopened.openHelper.readableDatabase.query("PRAGMA integrity_check").use { c ->
                            val ok = c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)
                            if (!ok) throw BackupException("فشل فحص السلامة بعد إعادة فتح قاعدة البيانات")
                        }
                    }

                    stagingFile.delete()
                    File("${stagingFile.absolutePath}-wal").delete()
                    File("${stagingFile.absolutePath}-shm").delete()
                    journalFile.delete()
                    rollbackFile.delete()

                    "تم التحقق الكامل من التشفير وChecksum وسلامة قاعدة البيانات واستعادتها بنجاح (${dbBytes.size / 1024} KB)."
                } catch (e: Exception) {
                    // Rollback BOTH DB file AND previous DB key atomically
                    runCatching {
                        File("${liveDbFile.absolutePath}-wal").delete()
                        File("${liveDbFile.absolutePath}-shm").delete()
                        if (rollbackFile.exists()) {
                            rollbackFile.copyTo(liveDbFile, overwrite = true)
                        }
                        if (previousKey != null && securityManager != null) {
                            securityManager.replaceDatabasePassphrase(previousKey)
                        }
                        maintenanceCoordinator?.reopenDatabaseLocked()
                        journalFile.delete()
                    }
                    stagingFile.delete()
                    throw BackupException("حدث خطأ أثناء الاستبدال وتم التراجع الكامل للحالة السابقة تلقائياً: ${e.message}")
                } finally {
                    previousKey?.fill(0)
                    embeddedKeyBytes?.fill(0)
                }
            }
        }
    }

    private fun validateStagedDatabase(
        stagingFile: File,
        keyBytes: ByteArray?,
        isPlainTestDb: Boolean
    ) {
        val stagingDb = if (isRobolectric() || isPlainTestDb) {
            HesabatiDatabase.openStagingPlainForTestValidation(context, stagingFile)
        } else {
            val key = keyBytes ?: throw BackupException("مفتاح فك تشفير قاعدة البيانات غير متوفر")
            HesabatiDatabase.openStagingEncryptedForValidation(context, stagingFile, key)
        }
        try {
            val readable = stagingDb.openHelper.readableDatabase
            readable.query("PRAGMA integrity_check").use { cursor ->
                val result = if (cursor.moveToFirst()) cursor.getString(0) else ""
                if (!result.equals("ok", ignoreCase = true)) {
                    throw BackupException("قاعدة البيانات المستعادة غير سليمة (integrity_check=$result)")
                }
            }
            readable.query("SELECT COUNT(*) FROM financial_transactions").use { cursor ->
                if (!cursor.moveToFirst()) {
                    throw BackupException("تعذر قراءة جدول الحركات المالية من النسخة المستعادة")
                }
            }
        } finally {
            stagingDb.close()
        }
    }

    private fun extractZipSafely(zipBytes: ByteArray): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        var entryCount = 0
        var totalUncompressed = 0L

        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw BackupException("ملف النسخة الاحتياطية يحتوي على عدد مريب من الملفات")
                }
                val name = entry.name
                if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.contains("\\")) {
                    throw BackupException("مسار ملف غير آمن داخل النسخة الاحتياطية: $name")
                }
                if (result.containsKey(name)) {
                    throw BackupException("ملف مكرر داخل النسخة الاحتياطية: $name")
                }
                if (!entry.isDirectory) {
                    val remainingBudget = (MAX_UNCOMPRESSED_BYTES - totalUncompressed).coerceAtLeast(0L)
                    val content = readBoundedStream(zis, remainingBudget)
                    totalUncompressed += content.size.toLong()
                    result[name] = content
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun readBoundedStream(ins: java.io.InputStream, maxBytes: Long): ByteArray {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val read = ins.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw BackupException("حجم البيانات غير المضغوطة يتجاوز الحد الآمن المسموح به")
            }
            baos.write(buffer, 0, read)
        }
        return baos.toByteArray()
    }

    private fun resolveDatabaseFile(db: HesabatiDatabase): File {
        val path = runCatching { db.openHelper.readableDatabase.path }.getOrNull()
        if (!path.isNullOrBlank() && path != ":memory:") {
            val f = File(path)
            if (f.exists()) return f
        }
        return context.getDatabasePath(HesabatiDatabase.DB_NAME)
    }

    /**
     * Retention policy: keep latest 7 daily, 4 weekly, 12 monthly backups.
     * NEVER deletes MANUAL or PRE_CLOSING backups.
     * NEVER removes a BackupHistoryEntity row if deleting the physical file failed.
     */
    internal suspend fun enforceRetentionPolicy(db: HesabatiDatabase = activeDb()) {
        val all = db.closingReportingDao().getAllBackupHistory()
        val limits = mapOf("DAILY" to 7, "WEEKLY" to 4, "MONTHLY" to 12)
        for ((tier, maxKeep) in limits) {
            val list = all.filter { it.tier == tier }
            if (list.size > maxKeep) {
                list.drop(maxKeep).forEach { stale ->
                    val file = File(stale.filePath)
                    val deleted = !file.exists() || file.delete()
                    if (deleted) {
                        db.closingReportingDao().deleteBackupHistory(stale.id)
                    }
                }
            }
        }
    }

    companion object {
        private const val DAILY_BACKUP_WORK = "hesabati_daily_local_backup"
        private const val ENTRY_MANIFEST = "manifest.json"
        private const val ENTRY_DATABASE = "database/${HesabatiDatabase.DB_NAME}"
        private const val ENTRY_SQLCIPHER_KEY = "key/sqlcipher.key"
        const val MAX_ENCRYPTED_BYTES = 250L * 1024 * 1024
        const val MAX_UNCOMPRESSED_BYTES = 300L * 1024 * 1024
        const val MAX_ZIP_ENTRIES = 20

        fun scheduleDailyBackup(context: Context) {
            val req = PeriodicWorkRequestBuilder<DailyBackupWorker>(24, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                DAILY_BACKUP_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}

/**
 * Real Scheduled Daily Backup Worker:
 * - Honors `dailyBackupEnabled` preference.
 * - Uses the Keystore-wrapped automatic backup passphrase (never plaintext).
 * - Creates a verified WAL-checkpointed Format v2 snapshot with automatic DAILY/WEEKLY/MONTHLY tiering.
 * - Exports to configured SAF destination URI if available, recording honest success/failure.
 * - Returns Result.retry() on transient I/O errors and Result.failure() on permanent config errors.
 */
class DailyBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? HesabatiApplication ?: return Result.failure()
        val prefs = app.securityManager.preferencesFlow.first()
        if (!prefs.dailyBackupEnabled) {
            return Result.success()
        }
        val autoPassphrase = app.securityManager.getAutoBackupPassphraseOrNull()
        if (autoPassphrase.isNullOrBlank()) {
            // Permanent configuration issue until user configures automatic backup passphrase in Security/Backup settings
            runCatching {
                app.database.coreAdminDao().insertAuditLog(
                    AuditLogEntity(
                        action = "AUTO_BACKUP_SKIPPED",
                        entityType = "BACKUP",
                        entityId = "DAILY_WORKER",
                        summary = "لم يُنفّذ النسخ الاحتياطي التلقائي لعدم إعداد مفتاح الاستعادة التلقائي"
                    )
                )
            }
            return Result.failure()
        }

        val today = LocalDate.now()
        val tier = when {
            today.dayOfMonth == 1 -> "MONTHLY"
            today.dayOfWeek == DayOfWeek.SUNDAY -> "WEEKLY"
            else -> "DAILY"
        }

        return try {
            val created = app.backupEngine.createLocalBackup(autoPassphrase, tier = tier)
            val safUriStr = app.securityManager.getBackupSafUri()
            if (!safUriStr.isNullOrBlank()) {
                val exportRes = app.backupEngine.exportBackupToUri(File(created.filePath), Uri.parse(safUriStr))
                if (exportRes.isSuccess) {
                    app.database.closingReportingDao().insertBackupHistory(
                        created.copy(destination = "LOCAL+SAF")
                    )
                } else {
                    app.database.coreAdminDao().insertAuditLog(
                        AuditLogEntity(
                            action = "AUTO_BACKUP_SAF_FAILED",
                            entityType = "BACKUP",
                            entityId = created.id,
                            summary = "تم حفظ النسخة المحلية لكن تعذر التصدير إلى المجلد الخارجي (SAF): ${exportRes.exceptionOrNull()?.message.orEmpty()}"
                        )
                    )
                }
            }
            Result.success()
        } catch (e: IOException) {
            Result.retry()
        } catch (e: BackupException) {
            if (e.message.contains("مشغولة")) Result.retry() else Result.failure()
        } catch (e: Exception) {
            Result.failure()
        }
    }
}
