package com.example.hesabati.core.backup

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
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
import com.example.hesabati.core.security.FinancialPreferencesSnapshot
import com.example.hesabati.core.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.UUID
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
data class BackupAttachmentManifestEntry(
    val archivePath: String,
    val relativePath: String,
    val originalPath: String,
    val sizeBytes: Long,
    val sha256: String
)

@Serializable
data class BackupManifest(
    val app: String = "HESABATI",
    val formatVersion: Int = BackupCrypto.FORMAT_VERSION_V3.toInt(),
    val schemaVersion: Int = HesabatiDatabase.SCHEMA_VERSION,
    val createdAtEpochMs: Long,
    val tier: String = "MANUAL",
    val dbSizeBytes: Long,
    val dbChecksumSha256: String,
    val includesDatabaseKey: Boolean = true,
    val keyChecksumSha256: String? = null,
    val isPlainTestDb: Boolean = false,
    val includesFinancialPreferences: Boolean = false,
    val preferencesChecksumSha256: String? = null,
    val attachments: List<BackupAttachmentManifestEntry> = emptyList(),
    val unrecoverableExternalAttachmentUris: List<String> = emptyList(),
    val isComplete: Boolean = true
)

/**
 * Cryptographic Authenticated Backup Engine for `.hesabati-backup` files (FIX 14 & FIX 15).
 * - Format Version 3 (current): streaming AES-256-GCM container with DB + DB key + financial preferences + app-managed attachments.
 * - Backward-compatible decryption for Format Version 1 & Version 2.
 * - Uses PBKDF2WithHmacSHA256 (100,000 iterations, random 16-byte salt) + AES-256-GCM (12-byte IV, 128-bit auth tag).
 * - Binds header magic + format version via GCM AAD.
 * - Uses 64KB chunked streaming I/O (never loads entire DB + ZIP + ciphertext into RAM simultaneously).
 */
object BackupCrypto {
    private val MAGIC = byteArrayOf('H'.code.toByte(), 'S'.code.toByte(), 'B'.code.toByte(), 'T'.code.toByte())
    const val FORMAT_VERSION_V1: Byte = 1
    const val FORMAT_VERSION_V2: Byte = 2
    const val FORMAT_VERSION_V3: Byte = 3
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val GCM_TAG_BYTES = 16
    private const val HEADER_SIZE = 4 + 1 + SALT_LEN + IV_LEN
    private const val PBKDF2_ITERATIONS = 100_000
    private const val KEY_BITS = 256
    private const val IO_BUFFER_SIZE = 64 * 1024

    data class DecryptedPayload(
        val formatVersion: Int,
        val zipBytes: ByteArray
    )

    data class DecryptedFileResult(
        val formatVersion: Int,
        val plainZipFile: File,
        val plainBytesCount: Long
    )

    /**
     * Streams [plainZipFile] into [encryptedOutFile] encrypted with AES-256-GCM, returning SHA-256 of the encrypted output.
     */
    fun encryptFile(
        plainZipFile: File,
        encryptedOutFile: File,
        recoveryPassphrase: String,
        formatVersion: Byte = FORMAT_VERSION_V3,
        maxEncryptedBytes: Long = BackupEngine.MAX_ENCRYPTED_BYTES
    ): String {
        require(recoveryPassphrase.length >= 6) { "مفتاح الاستعادة يجب أن يتكون من 6 أحرف على الأقل" }
        val estimatedSize = HEADER_SIZE + plainZipFile.length() + GCM_TAG_BYTES
        if (estimatedSize > maxEncryptedBytes) {
            throw BackupException("حجم النسخة الاحتياطية المشفرة يتجاوز الحد المسموح (${maxEncryptedBytes / (1024 * 1024)}MB)")
        }

        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(recoveryPassphrase, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(buildAad(formatVersion))

        val sha = MessageDigest.getInstance("SHA-256")
        var totalWritten = 0L

        fun writeTracked(out: OutputStream, bytes: ByteArray, offset: Int = 0, len: Int = bytes.size) {
            if (len <= 0) return
            totalWritten += len
            if (totalWritten > maxEncryptedBytes) {
                throw BackupException("تجاوزت النسخة الاحتياطية الحد الأقصى للحجم المسموح به")
            }
            out.write(bytes, offset, len)
            sha.update(bytes, offset, len)
        }

        BufferedInputStream(FileInputStream(plainZipFile), IO_BUFFER_SIZE).use { ins ->
            FileOutputStream(encryptedOutFile).use { fos ->
                BufferedOutputStream(fos, IO_BUFFER_SIZE).use { bos ->
                    writeTracked(bos, MAGIC)
                    writeTracked(bos, byteArrayOf(formatVersion))
                    writeTracked(bos, salt)
                    writeTracked(bos, iv)

                    val buffer = ByteArray(IO_BUFFER_SIZE)
                    while (true) {
                        val read = ins.read(buffer)
                        if (read <= 0) break
                        val encryptedChunk = cipher.update(buffer, 0, read)
                        if (encryptedChunk != null && encryptedChunk.isNotEmpty()) {
                            writeTracked(bos, encryptedChunk)
                        }
                    }
                    val finalChunk = cipher.doFinal()
                    if (finalChunk != null && finalChunk.isNotEmpty()) {
                        writeTracked(bos, finalChunk)
                    }
                    bos.flush()
                }
                runCatching { fos.fd.sync() }
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * FIX 13: Streams a ZIP archive directly into an AES-256-GCM encrypted output file
     * without ever writing an unencrypted ZIP containing the raw SQLCipher key to disk.
     */
    fun encryptStream(
        encryptedOutFile: File,
        recoveryPassphrase: String,
        formatVersion: Byte = FORMAT_VERSION_V3,
        maxEncryptedBytes: Long = BackupEngine.MAX_ENCRYPTED_BYTES,
        writePlainPayload: (OutputStream) -> Unit
    ): String {
        require(recoveryPassphrase.length >= 6) { "مفتاح الاستعادة يجب أن يتكون من 6 أحرف على الأقل" }
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(recoveryPassphrase, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(buildAad(formatVersion))

        val sha = MessageDigest.getInstance("SHA-256")
        var totalWritten = 0L

        fun writeTracked(out: OutputStream, bytes: ByteArray, offset: Int = 0, len: Int = bytes.size) {
            if (len <= 0) return
            totalWritten += len
            if (totalWritten > maxEncryptedBytes) {
                throw BackupException("تجاوزت النسخة الاحتياطية الحد الأقصى للحجم المسموح به")
            }
            out.write(bytes, offset, len)
            sha.update(bytes, offset, len)
        }

        FileOutputStream(encryptedOutFile).use { fos ->
            BufferedOutputStream(fos, IO_BUFFER_SIZE).use { bos ->
                writeTracked(bos, MAGIC)
                writeTracked(bos, byteArrayOf(formatVersion))
                writeTracked(bos, salt)
                writeTracked(bos, iv)

                val encryptingStream = object : OutputStream() {
                    override fun write(b: Int) {
                        val single = byteArrayOf(b.toByte())
                        val enc = cipher.update(single, 0, 1)
                        if (enc != null && enc.isNotEmpty()) writeTracked(bos, enc)
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (len <= 0) return
                        val enc = cipher.update(b, off, len)
                        if (enc != null && enc.isNotEmpty()) writeTracked(bos, enc)
                    }

                    override fun flush() {
                        bos.flush()
                    }
                }
                writePlainPayload(encryptingStream)
                val finalChunk = cipher.doFinal()
                if (finalChunk != null && finalChunk.isNotEmpty()) {
                    writeTracked(bos, finalChunk)
                }
                bos.flush()
            }
            runCatching { fos.fd.sync() }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Streams [encryptedInFile] into [plainZipOutFile] verifying the AES-256-GCM Authentication Tag completely
     * via `cipher.doFinal()` BEFORE returning. Deletes [plainZipOutFile] immediately on any authentication failure.
     */
    fun decryptFileWithVersion(
        encryptedInFile: File,
        plainZipOutFile: File,
        recoveryPassphrase: String,
        maxEncryptedBytes: Long = BackupEngine.MAX_ENCRYPTED_BYTES,
        maxPlainZipBytes: Long = BackupEngine.MAX_UNCOMPRESSED_BYTES
    ): DecryptedFileResult {
        val fileLen = encryptedInFile.length()
        if (fileLen <= HEADER_SIZE + GCM_TAG_BYTES) {
            throw BackupException("ملف النسخة الاحتياطية تالف أو غير مكتمل")
        }
        if (fileLen > maxEncryptedBytes) {
            throw BackupException("حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح (${maxEncryptedBytes / (1024 * 1024)}MB)")
        }

        try {
            BufferedInputStream(FileInputStream(encryptedInFile), IO_BUFFER_SIZE).use { ins ->
                val header = ByteArray(HEADER_SIZE)
                readFullyOrThrow(ins, header, "تعذر قراءة ترويسة ملف النسخة الاحتياطية")

                val magicSlice = header.copyOfRange(0, MAGIC.size)
                if (!magicSlice.contentEquals(MAGIC)) {
                    throw BackupException("صيغة الملف غير صالحة — ليس ملف .hesabati-backup")
                }
                val version = header[MAGIC.size]
                if (version != FORMAT_VERSION_V1 && version != FORMAT_VERSION_V2 && version != FORMAT_VERSION_V3) {
                    throw BackupException("إصدار النسخة الاحتياطية غير مدعوم ($version)")
                }
                val saltStart = MAGIC.size + 1
                val ivStart = saltStart + SALT_LEN
                val salt = header.copyOfRange(saltStart, ivStart)
                val iv = header.copyOfRange(ivStart, HEADER_SIZE)

                val key = deriveKey(recoveryPassphrase, salt)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(buildAad(version))

                var plainWritten = 0L
                BufferedOutputStream(FileOutputStream(plainZipOutFile), IO_BUFFER_SIZE).use { bos ->
                    val buffer = ByteArray(IO_BUFFER_SIZE)
                    while (true) {
                        val read = ins.read(buffer)
                        if (read <= 0) break
                        val outChunk = cipher.update(buffer, 0, read)
                        if (outChunk != null && outChunk.isNotEmpty()) {
                            plainWritten += outChunk.size
                            if (plainWritten > maxPlainZipBytes) {
                                throw BackupException("حجم البيانات المفكوكة يتجاوز الحد الآمن المسموح به")
                            }
                            bos.write(outChunk)
                        }
                    }
                    // Verify AES-GCM 128-bit authentication tag before trusting any decrypted byte
                    val finalPlain = cipher.doFinal()
                    if (finalPlain != null && finalPlain.isNotEmpty()) {
                        plainWritten += finalPlain.size
                        if (plainWritten > maxPlainZipBytes) {
                            throw BackupException("حجم البيانات المفكوكة يتجاوز الحد الآمن المسموح به")
                        }
                        bos.write(finalPlain)
                    }
                    bos.flush()
                }
                return DecryptedFileResult(version.toInt(), plainZipOutFile, plainWritten)
            }
        } catch (e: AEADBadTagException) {
            plainZipOutFile.delete()
            throw BackupException("كلمة الاستعادة غير صحيحة أو تم العبث بملف النسخة الاحتياطية")
        } catch (e: BackupException) {
            plainZipOutFile.delete()
            throw e
        } catch (e: Exception) {
            plainZipOutFile.delete()
            throw BackupException("فشل فك تشفير النسخة الاحتياطية: ${e.message}")
        }
    }

    fun encrypt(
        plainZipBytes: ByteArray,
        recoveryPassphrase: String,
        formatVersion: Byte = FORMAT_VERSION_V3
    ): ByteArray {
        require(recoveryPassphrase.length >= 6) { "مفتاح الاستعادة يجب أن يتكون من 6 أحرف على الأقل" }
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(recoveryPassphrase, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(buildAad(formatVersion))
        val ciphertext = cipher.doFinal(plainZipBytes)

        val out = ByteArrayOutputStream(HEADER_SIZE + ciphertext.size)
        out.write(MAGIC)
        out.write(formatVersion.toInt())
        out.write(salt)
        out.write(iv)
        out.write(ciphertext)
        return out.toByteArray()
    }

    fun decryptWithVersion(encryptedBytes: ByteArray, recoveryPassphrase: String): DecryptedPayload {
        if (encryptedBytes.size <= HEADER_SIZE + GCM_TAG_BYTES) {
            throw BackupException("ملف النسخة الاحتياطية تالف أو غير مكتمل")
        }
        val magicSlice = encryptedBytes.copyOfRange(0, MAGIC.size)
        if (!magicSlice.contentEquals(MAGIC)) {
            throw BackupException("صيغة الملف غير صالحة — ليس ملف .hesabati-backup")
        }
        val version = encryptedBytes[MAGIC.size]
        if (version != FORMAT_VERSION_V1 && version != FORMAT_VERSION_V2 && version != FORMAT_VERSION_V3) {
            throw BackupException("إصدار النسخة الاحتياطية غير مدعوم ($version)")
        }
        val saltStart = MAGIC.size + 1
        val ivStart = saltStart + SALT_LEN
        val salt = encryptedBytes.copyOfRange(saltStart, ivStart)
        val iv = encryptedBytes.copyOfRange(ivStart, HEADER_SIZE)
        val ciphertext = encryptedBytes.copyOfRange(HEADER_SIZE, encryptedBytes.size)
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

    fun sha256Hex(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file), IO_BUFFER_SIZE).use { ins ->
            val buf = ByteArray(IO_BUFFER_SIZE)
            while (true) {
                val read = ins.read(buf)
                if (read <= 0) break
                sha.update(buf, 0, read)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readFullyOrThrow(ins: InputStream, target: ByteArray, errorMsg: String) {
        var offset = 0
        while (offset < target.size) {
            val read = ins.read(target, offset, target.size - offset)
            if (read <= 0) throw BackupException(errorMsg)
            offset += read
        }
    }

    private fun buildAad(version: Byte): ByteArray =
        if (version == FORMAT_VERSION_V1) MAGIC else MAGIC + byteArrayOf(version)

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }
}

open class BackupException(override val message: String) : IllegalStateException(message)

class BackupRecoveryRequiredException(message: String) : BackupException(message)

class BackupEngine(
    private val context: Context,
    private val database: HesabatiDatabase,
    private val securityManager: SecurityManager? = null,
    private val maintenanceCoordinator: DatabaseMaintenanceCoordinator? = null,
    private val recoveryCoordinator: RestoreRecoveryCoordinator? = securityManager?.let { RestoreRecoveryCoordinator(context, it) },
    private val onRecoveryRequired: ((String) -> Unit)? = null
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val backupsDir: File
        get() = File(context.filesDir, "backups").apply { mkdirs() }

    private val attachmentsDir: File
        get() = File(context.filesDir, "attachments").apply { mkdirs() }

    private val privateTempDir: File
        get() = File(context.cacheDir, "hb_tmp").apply { mkdirs() }

    private fun activeDb(): HesabatiDatabase = maintenanceCoordinator?.currentDatabase() ?: database
    private fun isRobolectric(): Boolean =
        com.example.BuildConfig.DEBUG && Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    private suspend fun <T> runExclusive(block: suspend (HesabatiDatabase) -> T): T {
        val coordinator = maintenanceCoordinator
        return if (coordinator != null) {
            coordinator.withExclusiveMaintenance(block)
        } else {
            block(database)
        }
    }

    /**
     * Public wrapper acquiring the single maintenance lock (FIX 13).
     */
    suspend fun createLocalBackup(
        recoveryPassphrase: String,
        tier: String = "MANUAL",
        retentionTags: String = tier
    ): BackupHistoryEntity = withContext(Dispatchers.IO) {
        require(recoveryPassphrase.length >= 6) { "مفتاح الاستعادة يجب أن يتكون من 6 أحرف على الأقل" }
        runExclusive { db ->
            createLocalBackupLocked(db, recoveryPassphrase, tier, retentionTags)
        }
    }

    /**
     * Internal locked backup creator — MUST only be called when `maintenanceCoordinator` lock is already held (FIX 13).
     * Implements streaming I/O (FIX 14) and Format Version 3 complete container (FIX 15).
     */
    internal suspend fun createLocalBackupLocked(
        db: HesabatiDatabase,
        recoveryPassphrase: String,
        tier: String = "MANUAL",
        retentionTags: String = tier
    ): BackupHistoryEntity = withContext(Dispatchers.IO) {
        require(recoveryPassphrase.length >= 6) { "مفتاح الاستعادة يجب أن يتكون من 6 أحرف على الأقل" }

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
        val dbSize = dbFile.length()
        if (dbSize > MAX_UNCOMPRESSED_BYTES) {
            throw BackupException("حجم قاعدة البيانات يتجاوز الحد الأقصى المسموح للنسخ الاحتياطي")
        }
        val dbChecksum = BackupCrypto.sha256Hex(dbFile)

        // Fetch raw SQLCipher key to embed ONLY inside the AES-256-GCM encrypted container
        val dbKeyBytes: ByteArray? = if (!isRobolectric() && securityManager != null) {
            securityManager.getOrCreateDatabasePassphrase()
        } else {
            securityManager?.let { runCatching { it.getOrCreateDatabasePassphrase() }.getOrNull() }
        }

        val opId = UUID.randomUUID().toString().take(8)
        val tmpEncryptedFile = File(backupsDir, "backup_stage_${opId}.hesabati-backup.tmp")

        try {
            val prefsSnapshot = securityManager?.exportFinancialPreferences()
            val prefsBytes = prefsSnapshot?.let { json.encodeToString(it).toByteArray(Charsets.UTF_8) }
            val prefsChecksum = prefsBytes?.let { BackupCrypto.sha256Hex(it) }

            // Collect app-managed attachments & detect unrecoverable external content:// URIs (FIX 15)
            val collectedAttachments = collectAttachmentsForBackup(db)

            val keyChecksum = dbKeyBytes?.let { BackupCrypto.sha256Hex(it) }
            val manifest = BackupManifest(
                app = "HESABATI",
                formatVersion = BackupCrypto.FORMAT_VERSION_V3.toInt(),
                schemaVersion = HesabatiDatabase.SCHEMA_VERSION,
                createdAtEpochMs = System.currentTimeMillis(),
                tier = tier,
                dbSizeBytes = dbSize,
                dbChecksumSha256 = dbChecksum,
                includesDatabaseKey = dbKeyBytes != null,
                keyChecksumSha256 = keyChecksum,
                isPlainTestDb = isRobolectric(),
                includesFinancialPreferences = prefsBytes != null,
                preferencesChecksumSha256 = prefsChecksum,
                attachments = collectedAttachments.entries,
                unrecoverableExternalAttachmentUris = collectedAttachments.unrecoverableExternalUris,
                isComplete = collectedAttachments.unrecoverableExternalUris.isEmpty()
            )
            val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)

            // 2 & 3 (FIX 13): Stream ZIP directly into AES-256-GCM encryption stream (zero raw temp ZIP on disk!)
            var totalUncompressed = 0L
            fun checkUncompressedBudget(addBytes: Long) {
                totalUncompressed += addBytes
                if (totalUncompressed > MAX_UNCOMPRESSED_BYTES) {
                    throw BackupException("حجم بيانات النسخة الاحتياطية غير المضغوطة يتجاوز الحد الأقصى المسموح (${MAX_UNCOMPRESSED_BYTES / (1024 * 1024)}MB)")
                }
            }

            val fileChecksum = BackupCrypto.encryptStream(
                encryptedOutFile = tmpEncryptedFile,
                recoveryPassphrase = recoveryPassphrase,
                formatVersion = BackupCrypto.FORMAT_VERSION_V3,
                maxEncryptedBytes = MAX_ENCRYPTED_BYTES
            ) { encryptedPipeOut ->
                ZipOutputStream(BufferedOutputStream(encryptedPipeOut, IO_BUFFER_SIZE)).use { zos ->
                    checkUncompressedBudget(manifestBytes.size.toLong())
                    zos.putNextEntry(ZipEntry(ENTRY_MANIFEST))
                    zos.write(manifestBytes)
                    zos.closeEntry()

                    checkUncompressedBudget(dbSize)
                    zos.putNextEntry(ZipEntry(ENTRY_DATABASE))
                    streamFileToOutput(dbFile, zos)
                    zos.closeEntry()

                    if (dbKeyBytes != null) {
                        checkUncompressedBudget(dbKeyBytes.size.toLong())
                        zos.putNextEntry(ZipEntry(ENTRY_SQLCIPHER_KEY))
                        zos.write(dbKeyBytes)
                        zos.closeEntry()
                    }

                    if (prefsBytes != null) {
                        checkUncompressedBudget(prefsBytes.size.toLong())
                        zos.putNextEntry(ZipEntry(ENTRY_FINANCIAL_PREFS))
                        zos.write(prefsBytes)
                        zos.closeEntry()
                    }

                    for ((entryMeta, sourceFile) in collectedAttachments.filesToZip) {
                        checkUncompressedBudget(entryMeta.sizeBytes)
                        zos.putNextEntry(ZipEntry(entryMeta.archivePath))
                        streamFileToOutput(sourceFile, zos)
                        zos.closeEntry()
                    }
                    zos.flush()
                }
            }

            // Unique filename with date + UUID suffix to prevent second-level collisions (FIX 16)
            val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
            val fileName = "hesabati_${tier.lowercase(Locale.US)}_${stamp}_${opId}.hesabati-backup"
            val outFile = File(backupsDir, fileName)
            val coordinator = recoveryCoordinator
            if (coordinator != null) {
                coordinator.atomicMoveOrJournaledReplace(tmpEncryptedFile, outFile)
            } else {
                if (!tmpEncryptedFile.renameTo(outFile)) {
                    tmpEncryptedFile.copyTo(outFile, overwrite = true)
                    tmpEncryptedFile.delete()
                }
            }

            val history = BackupHistoryEntity(
                fileName = fileName,
                filePath = outFile.absolutePath,
                sizeBytes = outFile.length(),
                checksumSha256 = fileChecksum,
                tier = tier,
                destination = "LOCAL",
                cloudExportStatus = CLOUD_STATUS_LOCAL_ONLY,
                retentionTags = retentionTags.ifBlank { tier }
            )
            db.closingReportingDao().insertBackupHistory(history)
            enforceRetentionPolicy(db)
            history
        } finally {
            dbKeyBytes?.fill(0)
            SensitiveTemporaryFileManager(context).removeFile(tmpEncryptedFile)
        }
    }

    /**
     * Strongly-typed proof that a backup archive passed full decryption, GCM tag verification,
     * manifest/checksum checks, and Room + SQLite integrity verification (V3 FIX 23).
     */
    data class VerifiedBackup(
        val history: BackupHistoryEntity,
        val formatVersion: Int,
        val schemaVersion: Int,
        val dbChecksumSha256: String,
        val verifiedAtEpochMs: Long = System.currentTimeMillis()
    )

    /**
     * Verifies an encrypted backup archive end-to-end (decryption, GCM tag, manifest, checksums, Room open,
     * PRAGMA integrity_check, PRAGMA foreign_key_check) without touching the live database.
     * Used by Year Closing (FIX 23 / 32) under the already-held maintenance lock.
     */
    internal suspend fun verifyBackupArchiveLocked(
        backupFile: File,
        recoveryPassphrase: String,
        history: BackupHistoryEntity? = null,
        expectedLiveDbChecksum: String? = null
    ): VerifiedBackup = withContext(Dispatchers.IO) {
        if (!backupFile.exists() || backupFile.length() == 0L) {
            throw BackupException("ملف النسخة الاحتياطية غير موجود للتحقق")
        }
        val opId = UUID.randomUUID().toString().take(8)
        val tempZip = File(privateTempDir, "verify_zip_${opId}.zip")
        val tempExtractDir = File(privateTempDir, "vx_${opId}").apply { mkdirs() }
        var embeddedKey: ByteArray? = null
        try {
            val decrypted = BackupCrypto.decryptFileWithVersion(
                encryptedInFile = backupFile,
                plainZipOutFile = tempZip,
                recoveryPassphrase = recoveryPassphrase
            )
            val extracted = extractZipFileSafely(tempZip, tempExtractDir)
            val parsed = parseAndVerifyExtractedBackup(decrypted.formatVersion, extracted)
            embeddedKey = parsed.embeddedKeyBytes
            if (!expectedLiveDbChecksum.isNullOrBlank() &&
                !parsed.manifest.dbChecksumSha256.equals(expectedLiveDbChecksum, ignoreCase = true)
            ) {
                throw BackupException("النسخة الاحتياطية لا تطابق الحالة الحالية لقاعدة البيانات")
            }
            val keyToValidate = embeddedKey ?: securityManager?.getExistingDatabasePassphraseOrNull()
            validateStagedDatabase(parsed.dbFile, keyToValidate, parsed.manifest.isPlainTestDb)
            VerifiedBackup(
                history = history ?: BackupHistoryEntity(
                    fileName = backupFile.name,
                    filePath = backupFile.absolutePath,
                    sizeBytes = backupFile.length(),
                    checksumSha256 = BackupCrypto.sha256Hex(backupFile),
                    tier = parsed.manifest.tier,
                    destination = "LOCAL"
                ),
                formatVersion = decrypted.formatVersion,
                schemaVersion = parsed.manifest.schemaVersion,
                dbChecksumSha256 = parsed.manifest.dbChecksumSha256
            )
        } finally {
            embeddedKey?.fill(0)
            secureDeleteTempFile(tempZip)
            tempExtractDir.deleteRecursively()
        }
    }

    /**
     * Exports an encrypted backup file to a SAF folder Tree URI (`OpenDocumentTree`), creating a brand-new unique
     * file per backup instead of overwriting a single file (FIX 16), and verifying the written document (FIX 17).
     */
    suspend fun exportBackupToTreeUri(
        backupFile: File,
        treeOrDocUri: Uri,
        uniqueFileName: String = buildUniqueCloudBackupFileName()
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!backupFile.exists() || !backupFile.canRead()) {
                throw BackupException("ملف النسخة الاحتياطية غير موجود أو لا يمكن قراءته")
            }
            val resolver = context.contentResolver
            val targetDocUri: Uri = if (DocumentsContract.isTreeUri(treeOrDocUri)) {
                val treeDocId = DocumentsContract.getTreeDocumentId(treeOrDocUri)
                val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeOrDocUri, treeDocId)
                try {
                    DocumentsContract.createDocument(
                        resolver,
                        parentDocUri,
                        "application/octet-stream",
                        uniqueFileName
                    ) ?: throw BackupException("تعذر إنشاء ملف جديد داخل مجلد النسخ الاحتياطي — قد لا يدعم المزود المحدد الإنشاء التلقائي")
                } catch (e: SecurityException) {
                    throw BackupPermissionRevokedException("تم إلغاء صلاحية الوصول إلى مجلد النسخ الاحتياطي — يرجى إعادة اختيار المجلد")
                } catch (e: UnsupportedOperationException) {
                    throw BackupException("مزود التخزين السحابي المختار لا يدعم إنشاء ملفات تلقائياً داخل المجلد عبر SAF — يمكنك استخدام التصدير اليدوي المشفر")
                }
            } else {
                treeOrDocUri
            }

            var totalWritten = 0L
            try {
                resolver.openOutputStream(targetDocUri, "w")?.use { os ->
                    BufferedInputStream(FileInputStream(backupFile), IO_BUFFER_SIZE).use { ins ->
                        val buffer = ByteArray(IO_BUFFER_SIZE)
                        while (true) {
                            val read = ins.read(buffer)
                            if (read <= 0) break
                            os.write(buffer, 0, read)
                            totalWritten += read
                        }
                    }
                    os.flush()
                } ?: throw BackupException("تعذر فتح وجهة التصدير المحددة — يرجى إعادة منح صلاحية المجلد")
            } catch (e: SecurityException) {
                throw BackupPermissionRevokedException("انتهت صلاحية الوصول إلى الوجهة السحابية — يرجى إعادة اختيار المجلد")
            }

            if (totalWritten != backupFile.length()) {
                throw BackupException("لم يكتمل كتابة ملف النسخة الاحتياطية بالكامل ($totalWritten / ${backupFile.length()})")
            }

            val verifiedSize = querySafDocumentSize(targetDocUri)
            if (verifiedSize != null && verifiedSize != backupFile.length()) {
                throw BackupException("حجم الملف المُصدّر عبر المزود ($verifiedSize) لا يطابق حجم النسخة المحلية (${backupFile.length()})")
            }

            targetDocUri.toString()
        }
    }

    suspend fun exportBackupToUri(backupFile: File, targetUri: Uri): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            exportBackupToTreeUri(backupFile, targetUri, backupFile.name).getOrThrow()
            backupFile.length()
        }
    }

    suspend fun restoreFromUri(
        sourceUri: Uri,
        recoveryPassphrase: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val opId = UUID.randomUUID().toString().take(8)
        val tempEncrypted = File(privateTempDir, "restore_in_${opId}.hesabati-backup")
        try {
            runCatching {
                context.contentResolver.openInputStream(sourceUri)?.use { ins ->
                    copyBoundedStreamToFile(ins, tempEncrypted, MAX_ENCRYPTED_BYTES)
                } ?: throw BackupException("تعذر قراءة ملف النسخة الاحتياطية من المصدر المحدد")
                restoreFromEncryptedFile(tempEncrypted, recoveryPassphrase).getOrThrow()
            }
        } finally {
            secureDeleteTempFile(tempEncrypted)
        }
    }

    suspend fun restoreFromEncryptedBytes(
        encryptedBytes: ByteArray,
        recoveryPassphrase: String,
        failureInjectionPoint: RestoreFailureInjectionPoint? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val opId = UUID.randomUUID().toString().take(8)
        val tempEncrypted = File(privateTempDir, "restore_bytes_${opId}.hesabati-backup")
        try {
            runCatching {
                if (encryptedBytes.size.toLong() > MAX_ENCRYPTED_BYTES) {
                    throw BackupException("حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح (${MAX_ENCRYPTED_BYTES / (1024 * 1024)}MB)")
                }
                tempEncrypted.writeBytes(encryptedBytes)
                restoreFromEncryptedFile(tempEncrypted, recoveryPassphrase, failureInjectionPoint).getOrThrow()
            }
        } finally {
            secureDeleteTempFile(tempEncrypted)
        }
    }

    /**
     * Crash-Safe, Streaming, Atomic Restore Pipeline (V3 FIX 03, 04, 05, 06, 07).
     */
    suspend fun restoreFromEncryptedFile(
        encryptedFile: File,
        recoveryPassphrase: String,
        failureInjectionPoint: RestoreFailureInjectionPoint? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val opId = UUID.randomUUID().toString().take(8)
        val tempZipFile = File(privateTempDir, "rz_${opId}.zip")
        val tempExtractDir = File(privateTempDir, "rx_${opId}").apply { mkdirs() }
        var embeddedKeyBytes: ByteArray? = null

        try {
            runCatching {
                // Phase 1 (Cancellable): Decrypt & verify GCM tag completely before extracting any ZIP entry
                val decrypted = BackupCrypto.decryptFileWithVersion(
                    encryptedInFile = encryptedFile,
                    plainZipOutFile = tempZipFile,
                    recoveryPassphrase = recoveryPassphrase
                )

                // Phase 2 (Cancellable): Safe bounded streaming ZIP extraction with path-traversal protection
                val extracted = extractZipFileSafely(tempZipFile, tempExtractDir)
                val parsed = parseAndVerifyExtractedBackup(decrypted.formatVersion, extracted)
                embeddedKeyBytes = parsed.embeddedKeyBytes

                val keyToValidate = embeddedKeyBytes ?: securityManager?.getExistingDatabasePassphraseOrNull()
                try {
                    validateStagedDatabase(parsed.dbFile, keyToValidate, parsed.manifest.isPlainTestDb)
                } catch (e: Exception) {
                    if (decrypted.formatVersion == BackupCrypto.FORMAT_VERSION_V1.toInt()) {
                        throw BackupException("تعذر فتح النسخة القديمة (إصدار 1) على هذا الجهاز لأن مفتاح التشفير مرتبط بالجهاز الأصلي فقط. يرجى إنشاء نسخة احتياطية حديثة.")
                    }
                    throw BackupException("فشل فحص سلامة قاعدة البيانات المستعادة قبل الاستبدال: ${e.message}")
                }

                // Phase 3: Exclusive maintenance lock + NonCancellable atomic journaled swap & verified rollback
                runExclusive { currentDb ->
                    withContext(NonCancellable) {
                        performAtomicSwapWithJournalLocked(
                            currentDb = currentDb,
                            opId = opId,
                            parsed = parsed,
                            embeddedKeyBytes = embeddedKeyBytes,
                            failureInjectionPoint = failureInjectionPoint
                        )
                    }
                }
            }
        } finally {
            embeddedKeyBytes?.fill(0)
            secureDeleteTempFile(tempZipFile)
            tempExtractDir.deleteRecursively()
        }
    }

    private suspend fun performAtomicSwapWithJournalLocked(
        currentDb: HesabatiDatabase,
        opId: String,
        parsed: ParsedBackupContent,
        embeddedKeyBytes: ByteArray?,
        failureInjectionPoint: RestoreFailureInjectionPoint?
    ): String {
        val liveDbFile = resolveDatabaseFile(currentDb)
        val dbDir = liveDbFile.parentFile ?: context.filesDir
        dbDir.mkdirs()

        // Same-filesystem staging & rollback files + versioned attachments & preferences snapshots (V3 FIX 04)
        val sameFsStagingFile = File(dbDir, ".hesabati_staging_${opId}.db")
        val rollbackFile = File(dbDir, ".hesabati_rollback_${opId}.db")
        val attStagingDir = File(context.filesDir, ".attachments_staging_${opId}")
        val attRollbackDir = File(context.filesDir, ".attachments_rollback_${opId}")
        val noBackupRecoveryDir = File(context.noBackupFilesDir, "recovery").apply { mkdirs() }
        val prevPrefsFile = File(noBackupRecoveryDir, ".prefs_rollback_${opId}.enc")
        val newPrefsFile = File(noBackupRecoveryDir, ".prefs_staging_${opId}.enc")
        val coordinator = recoveryCoordinator

        val previousKey: ByteArray? = securityManager?.let {
            runCatching { it.getExistingDatabasePassphraseOrNull() }.getOrNull()
        }

        val wrappedPrevKeyRef = if (previousKey != null && securityManager != null) {
            securityManager.wrapRecoveryKeyMaterial(previousKey)
        } else null
        val wrappedNewKeyRef = if (embeddedKeyBytes != null && securityManager != null) {
            securityManager.wrapRecoveryKeyMaterial(embeddedKeyBytes)
        } else null

        var journal = RestoreRecoveryJournal(
            operationId = opId,
            stage = RestoreStage.PREPARED,
            liveDatabasePath = liveDbFile.absolutePath,
            stagingDatabasePath = sameFsStagingFile.absolutePath,
            rollbackDatabasePath = rollbackFile.absolutePath,
            wrappedPreviousKeyReference = wrappedPrevKeyRef,
            wrappedNewKeyReference = wrappedNewKeyRef,
            databaseChecksum = parsed.manifest.dbChecksumSha256,
            attachmentsLiveDirPath = attachmentsDir.absolutePath,
            attachmentsStagingDirPath = attStagingDir.absolutePath,
            attachmentsRollbackDirPath = attRollbackDir.absolutePath,
            previousPreferencesPath = prevPrefsFile.absolutePath,
            newPreferencesPath = if (parsed.preferencesSnapshot != null) newPrefsFile.absolutePath else null,
            hadOriginalDatabase = liveDbFile.exists() && liveDbFile.length() > 0L,
            createdAtEpochMs = System.currentTimeMillis(),
            isPlainTestDb = parsed.manifest.isPlainTestDb || isRobolectric()
        )

        // Track exact failure boundary (V3 FIX 03)
        var failureCategory = RestoreFailureCategory.FailureBeforeDatabaseClose
        var candidateDb: HesabatiDatabase? = null

        try {
            // Prepare same-filesystem staging DB + versioned staging attachments + preferences snapshots BEFORE closing live DB
            if (coordinator != null) {
                coordinator.copyWithSync(parsed.dbFile, sameFsStagingFile)
                val attStageHash = stageAttachmentsIntoVersionedDir(parsed.extractedAttachments, attStagingDir, coordinator)
                val prevPrefsHash = securityManager?.exportFinancialPreferences()?.let { snap ->
                    coordinator.writeEncryptedPreferencesAtomicallyVerified(prevPrefsFile, json.encodeToString(snap))
                }
                val newPrefsHash = parsed.preferencesSnapshot?.let { snap ->
                    coordinator.writeEncryptedPreferencesAtomicallyVerified(newPrefsFile, json.encodeToString(snap))
                }
                journal = journal.copy(
                    attachmentsChecksum = attStageHash,
                    previousPreferencesChecksum = prevPrefsHash,
                    newPreferencesChecksum = newPrefsHash
                )
                coordinator.writeJournalAtomically(journal)
            } else {
                parsed.dbFile.copyTo(sameFsStagingFile, overwrite = true)
                stageAttachmentsIntoVersionedDir(parsed.extractedAttachments, attStagingDir, null)
            }

            if (failureInjectionPoint == RestoreFailureInjectionPoint.BEFORE_CHECKPOINT) {
                throw BackupException("INJECTED_FAILURE: BEFORE_CHECKPOINT")
            }

            // Flush WAL cleanly BEFORE closing DB (V3 FIX 03: failure here MUST NOT delete WAL/SHM or invoke rollback!)
            if (failureInjectionPoint == RestoreFailureInjectionPoint.DURING_CHECKPOINT_FAILURE) {
                throw BackupException("تعذر إتمام WAL Checkpoint قبل حفظ نسخة التراجع — قاعدة البيانات مشغولة (INJECTED)")
            }
            var ckpt = currentDb.checkpointWal()
            if (!ckpt.isClean) ckpt = currentDb.checkpointWal()
            if (!ckpt.isClean) {
                throw BackupException("تعذر إتمام WAL Checkpoint قبل حفظ نسخة التراجع — قاعدة البيانات مشغولة")
            }

            // Close active Room handles BEFORE touching live DB / WAL / SHM files
            failureCategory = RestoreFailureCategory.FailureBeforeSwap
            maintenanceCoordinator?.closeActiveDatabaseLocked(skipCheckpoint = true) ?: run {
                if (currentDb.isOpen) currentDb.close()
            }

            // Remove WAL/SHM only AFTER clean checkpoint AND Room close
            File("${liveDbFile.absolutePath}-wal").delete()
            File("${liveDbFile.absolutePath}-shm").delete()
            File("${liveDbFile.absolutePath}-journal").delete()

            // Save full OLD STATE: rollback DB + rollback attachments + wrapped keys (V3 FIX 04)
            var rollbackDbHash: String? = null
            if (liveDbFile.exists() && liveDbFile.length() > 0L) {
                rollbackDbHash = if (coordinator != null) {
                    coordinator.copyWithSync(liveDbFile, rollbackFile)
                } else {
                    liveDbFile.copyTo(rollbackFile, overwrite = true)
                    BackupCrypto.sha256Hex(rollbackFile)
                }
            }
            if (coordinator != null) {
                coordinator.copyDirectoryWithSync(attachmentsDir, attRollbackDir)
            } else if (attachmentsDir.exists()) {
                attachmentsDir.copyRecursively(attRollbackDir, overwrite = true)
            }

            journal = journal.copy(
                stage = RestoreStage.OLD_STATE_SAVED,
                rollbackDatabaseChecksum = rollbackDbHash
            )
            coordinator?.writeJournalAtomically(journal)

            if (failureInjectionPoint == RestoreFailureInjectionPoint.AFTER_OLD_STATE_SAVED_BEFORE_SWAP) {
                throw BackupException("INJECTED_FAILURE: AFTER_OLD_STATE_SAVED_BEFORE_SWAP")
            }

            // Record DATABASE_SWAP_PENDING immediately before atomic rename (V3 FIX 04)
            journal = journal.copy(stage = RestoreStage.DATABASE_SWAP_PENDING)
            coordinator?.writeJournalAtomically(journal)

            // Atomic same-filesystem swap of live DB
            failureCategory = RestoreFailureCategory.FailureAfterDatabaseSwap
            if (coordinator != null) {
                coordinator.atomicMoveSameFilesystem(sameFsStagingFile, liveDbFile)
            } else {
                if (!sameFsStagingFile.renameTo(liveDbFile)) {
                    throw BackupException("فشل الاستبدال الذري لملف قاعدة البيانات")
                }
            }
            journal = journal.copy(stage = RestoreStage.DATABASE_SWAPPED)
            coordinator?.writeJournalAtomically(journal)

            if (failureInjectionPoint == RestoreFailureInjectionPoint.AFTER_DB_SWAP_BEFORE_KEY_SWAP) {
                throw BackupException("INJECTED_FAILURE: AFTER_DB_SWAP_BEFORE_KEY_SWAP")
            }

            // Swap Keystore-wrapped SQLCipher DB key
            failureCategory = RestoreFailureCategory.FailureAfterKeySwap
            if (embeddedKeyBytes != null && securityManager != null) {
                securityManager.replaceDatabasePassphrase(embeddedKeyBytes)
            }
            journal = journal.copy(stage = RestoreStage.KEY_SWAPPED)
            coordinator?.writeJournalAtomically(journal)

            if (failureInjectionPoint == RestoreFailureInjectionPoint.AFTER_KEY_SWAP_BEFORE_VERIFY) {
                throw BackupException("INJECTED_FAILURE: AFTER_KEY_SWAP_BEFORE_VERIFY")
            }

            // Swap versioned attachments directory atomically (V3 FIX 04 — NO copyTo overwrite!)
            if (failureInjectionPoint == RestoreFailureInjectionPoint.DURING_ATTACHMENTS_SWAP) {
                throw BackupException("INJECTED_FAILURE: DURING_ATTACHMENTS_SWAP")
            }
            if (coordinator != null) {
                coordinator.swapDirectoryAtomically(attStagingDir, attachmentsDir, attRollbackDir)
            } else {
                if (attachmentsDir.exists()) attachmentsDir.deleteRecursively()
                if (attStagingDir.exists()) attStagingDir.copyRecursively(attachmentsDir, overwrite = true)
            }
            journal = journal.copy(stage = RestoreStage.ATTACHMENTS_SWAPPED)
            coordinator?.writeJournalAtomically(journal)

            // Swap financial preferences atomically (V3 FIX 04 & FIX 07)
            if (failureInjectionPoint == RestoreFailureInjectionPoint.DURING_PREFERENCES_SWAP) {
                throw BackupException("INJECTED_FAILURE: DURING_PREFERENCES_SWAP")
            }
            parsed.preferencesSnapshot?.let { snapshot ->
                securityManager?.importFinancialPreferences(snapshot, fullRestore = true)
            }
            journal = journal.copy(stage = RestoreStage.PREFERENCES_SWAPPED)
            coordinator?.writeJournalAtomically(journal)

            // Phase VERIFYING (V3 FIX 05): Open CANDIDATE database WITHOUT publishing generation yet!
            failureCategory = RestoreFailureCategory.FailureDuringVerification
            journal = journal.copy(stage = RestoreStage.VERIFYING)
            coordinator?.writeJournalAtomically(journal)

            if (failureInjectionPoint == RestoreFailureInjectionPoint.DURING_VERIFY_OPEN) {
                throw BackupException("INJECTED_FAILURE: DURING_VERIFY_OPEN")
            }

            val verificationDb = if (maintenanceCoordinator != null) {
                maintenanceCoordinator.openCandidateDatabaseLocked().also { candidateDb = it }
            } else {
                currentDb
            }

            // 1, 2 & 3 (FIX 22, 25, 26): Unified verification + attachment rebind + CRITICAL_ERRORS guard
            val reboundCount = rebindAttachmentPathsInDb(verificationDb, parsed.extractedAttachments)
            val expectedHashes = parsed.manifest.attachments.associate { it.relativePath to it.sha256 }
            val verificationOutcome = RestoreVerificationService.verifyOpenDatabase(
                db = verificationDb,
                attachmentsDir = if (parsed.extractedAttachments.isNotEmpty()) attachmentsDir else null,
                expectedAttachmentHashes = expectedHashes,
                runFullAccountingAudit = true
            )
            val auditReport = verificationOutcome.auditReport
            val hasHistoricalOnlyConflicts = auditReport.issues.isNotEmpty() && auditReport.issues.all {
                it.category.contains("LEGACY") || it.category.contains("CONFLICT") || it.category.contains("MIGDUP")
            }
            if (auditReport.status == com.example.hesabati.core.accounting.FinancialIntegrityChecker.AuditStatus.CRITICAL_ERRORS &&
                !hasHistoricalOnlyConflicts
            ) {
                throw BackupException(
                    "مرفوض نشر القاعدة المستعادة: تم رصد ${auditReport.criticalCount} أخطاء محاسبية حرجة تتطلب المراجعة والإصلاح قبل التشغيل"
                )
            }

            // Phase COMMITTED: Persist COMMITTED permanently BEFORE publishing new generation (FIX 25)
            failureCategory = RestoreFailureCategory.FailureDuringCommit
            if (failureInjectionPoint == RestoreFailureInjectionPoint.DURING_COMMIT) {
                throw BackupException("INJECTED_FAILURE: DURING_COMMIT")
            }

            journal = journal.copy(stage = RestoreStage.COMMITTED)
            coordinator?.writeJournalAtomically(journal)

            if (maintenanceCoordinator != null && candidateDb != null) {
                maintenanceCoordinator.publishVerifiedDatabaseLocked(candidateDb!!)
                candidateDb = null
            }

            coordinator?.clearJournalAndArtifacts(journal) ?: run {
                rollbackFile.delete()
                sameFsStagingFile.delete()
                attStagingDir.deleteRecursively()
                attRollbackDir.deleteRecursively()
                prevPrefsFile.delete()
                newPrefsFile.delete()
            }

            val incompleteWarning = if (!parsed.manifest.isComplete && parsed.manifest.unrecoverableExternalAttachmentUris.isNotEmpty()) {
                " تنبيه: توجد ${parsed.manifest.unrecoverableExternalAttachmentUris.size} مرفقات خارجية لم تكن قابلة للاستعادة."
            } else ""
            val attachmentInfo = if (reboundCount > 0) " وتمت استعادة $reboundCount مرفق." else ""
            val auditNote = when {
                auditReport.status == com.example.hesabati.core.accounting.FinancialIntegrityChecker.AuditStatus.CRITICAL_ERRORS && hasHistoricalOnlyConflicts ->
                    " تنبيه: النسخة المستعادة تحتوي تعارضات تاريخية مثبتة (${auditReport.issues.size}) — يرجى مراجعتها من شاشة السلامة المالية."
                auditReport.status == com.example.hesabati.core.accounting.FinancialIntegrityChecker.AuditStatus.CRITICAL_ERRORS ->
                    " تنبيه: تم رصد ${auditReport.issues.size} ملاحظات سلامة مالية في النسخة المستعادة — يرجى مراجعة فحص السلامة."
                auditReport.status == com.example.hesabati.core.accounting.FinancialIntegrityChecker.AuditStatus.HEALTHY_WITH_WARNINGS ->
                    " ملاحظة: توجد ${auditReport.issues.size} تحذيرات محاسبية للمراجعة."
                else -> ""
            }
            return "تم التحقق الكامل من التشفير وChecksum وسلامة قاعدة البيانات واستعادتها بنجاح (${parsed.manifest.dbSizeBytes / 1024} KB).$attachmentInfo$incompleteWarning$auditNote"
        } catch (originalError: Exception) {
            // Always close unpublished candidate DB first (V3 FIX 05)
            maintenanceCoordinator?.closeCandidateDatabaseLocked(candidateDb)
            candidateDb = null

            // V3 FIX 03: Handle pre-close failures cleanly WITHOUT deleting WAL/SHM or touching nonexistent rollback!
            if (failureCategory == RestoreFailureCategory.FailureBeforeDatabaseClose) {
                coordinator?.clearJournalAndArtifacts(journal) ?: run {
                    sameFsStagingFile.delete()
                    attStagingDir.deleteRecursively()
                    prevPrefsFile.delete()
                    newPrefsFile.delete()
                }
                throw BackupException(
                    "فشلت الاستعادة قبل إغلاق قاعدة البيانات (${originalError.message}). بقيت قاعدة البيانات الأصلية سليمة ومفتوحة دون أي تغيير."
                )
            }

            // V3 FIX 03: Failure AFTER close, BEFORE swap — original live DB was NEVER overwritten!
            if (failureCategory == RestoreFailureCategory.FailureBeforeSwap) {
                val reopenOriginalResult = runCatching {
                    val reopened = maintenanceCoordinator?.openCandidateDatabaseLocked()
                    if (reopened != null) {
                        verifyLiveDatabaseReadable(reopened)
                        maintenanceCoordinator.publishVerifiedDatabaseLocked(reopened)
                    } else {
                        validateStagedDatabase(liveDbFile, previousKey, journal.isPlainTestDb)
                    }
                    coordinator?.clearJournalAndArtifacts(journal) ?: run {
                        sameFsStagingFile.delete()
                        rollbackFile.delete()
                        attStagingDir.deleteRecursively()
                        attRollbackDir.deleteRecursively()
                        prevPrefsFile.delete()
                        newPrefsFile.delete()
                    }
                }
                if (reopenOriginalResult.isSuccess) {
                    throw BackupException(
                        "فشلت الاستعادة قبل استبدال الملفات (${originalError.message}) وتمت إعادة فتح قاعدة البيانات الأصلية والتحقق من سلامتها بنجاح."
                    )
                }
                val recoveryReason =
                    "فشلت الاستعادة قبل الاستبدال وتعذر إعادة فتح القاعدة الأصلية (${reopenOriginalResult.exceptionOrNull()?.message}). تم حفظ ملفات التعافي بأمان."
                onRecoveryRequired?.invoke(recoveryReason)
                throw BackupRecoveryRequiredException(recoveryReason)
            }

            // V3 FIX 03 & 04: Failure AFTER swap — full verified rollback of DB + Key + Attachments + Preferences
            journal = journal.copy(
                stage = RestoreStage.ROLLING_BACK,
                lastFailureCategory = failureCategory
            )
            runCatching { coordinator?.writeJournalAtomically(journal) }

            val rollbackResult = runCatching {
                maintenanceCoordinator?.closeActiveDatabaseLocked(skipCheckpoint = true)

                if (failureInjectionPoint == RestoreFailureInjectionPoint.DURING_ROLLBACK) {
                    throw BackupException("INJECTED_FAILURE: DURING_ROLLBACK")
                }

                // 1. Clean WAL/SHM companions of failed live DB
                File("${liveDbFile.absolutePath}-wal").delete()
                File("${liveDbFile.absolutePath}-shm").delete()
                File("${liveDbFile.absolutePath}-journal").delete()

                // 2. Verify & restore previous DB file from rollback copy
                if (!rollbackFile.exists() || rollbackFile.length() == 0L) {
                    throw BackupException("ملف نسخة التراجع غير موجود")
                }
                if (!journal.rollbackDatabaseChecksum.isNullOrBlank()) {
                    val actualRollbackHash = BackupCrypto.sha256Hex(rollbackFile)
                    if (!actualRollbackHash.equals(journal.rollbackDatabaseChecksum, ignoreCase = true)) {
                        throw BackupException("فشل التحقق من SHA-256 لملف نسخة التراجع")
                    }
                }
                if (coordinator != null) {
                    coordinator.copyWithSync(rollbackFile, liveDbFile)
                } else {
                    rollbackFile.copyTo(liveDbFile, overwrite = true)
                }

                // 3. Restore previous SQLCipher DB key
                if (previousKey != null && securityManager != null) {
                    securityManager.replaceDatabasePassphrase(previousKey)
                }

                // 4. Restore previous versioned attachments & financial preferences
                if (coordinator != null) {
                    coordinator.restoreDirectoryFromRollback(attRollbackDir, attachmentsDir)
                } else if (attRollbackDir.exists()) {
                    if (attachmentsDir.exists()) attachmentsDir.deleteRecursively()
                    attRollbackDir.copyRecursively(attachmentsDir, overwrite = true)
                }
                val sec = securityManager
                if (prevPrefsFile.exists() && sec != null) {
                    val rawPrevPrefs = prevPrefsFile.readText(Charsets.UTF_8)
                    val decodedPrevPrefs = runCatching {
                        sec.unwrapRecoveryKeyMaterial(rawPrevPrefs).toString(Charsets.UTF_8)
                    }.getOrElse { rawPrevPrefs }
                    val prevSnap = json.decodeFromString<FinancialPreferencesSnapshot>(decodedPrevPrefs)
                    sec.importFinancialPreferences(prevSnap, fullRestore = true)
                }

                // 5. Open previous DB as CANDIDATE, verify integrity + core table reads, ONLY then publish!
                if (maintenanceCoordinator != null) {
                    val restoredCandidate = maintenanceCoordinator.openCandidateDatabaseLocked()
                    try {
                        verifyLiveDatabaseReadable(restoredCandidate)
                        maintenanceCoordinator.publishVerifiedDatabaseLocked(restoredCandidate)
                    } catch (e: Exception) {
                        maintenanceCoordinator.closeCandidateDatabaseLocked(restoredCandidate)
                        throw e
                    }
                } else {
                    validateStagedDatabase(liveDbFile, previousKey, journal.isPlainTestDb)
                }

                // 6. ONLY after rollback verification succeeds: clean up journal & rollback artifacts
                coordinator?.clearJournalAndArtifacts(journal) ?: run {
                    rollbackFile.delete()
                    sameFsStagingFile.delete()
                    attStagingDir.deleteRecursively()
                    attRollbackDir.deleteRecursively()
                    prevPrefsFile.delete()
                    newPrefsFile.delete()
                }
            }

            if (rollbackResult.isSuccess) {
                throw BackupException(
                    "فشلت الاستعادة (${originalError.message}) وتم التراجع الفعلي والتحقق من سلامة قاعدة البيانات والمرفقات والإعدادات السابقة بنجاح."
                )
            } else {
                val recoveryReason =
                    "فشلت الاستعادة (${originalError.message}) وتعذر إتمام التراجع التلقائي (${rollbackResult.exceptionOrNull()?.message}). تم حفظ ملفات التعافي بأمان — يلزم تنفيذ الاستعادة/التعافي قبل استخدام التطبيق."
                onRecoveryRequired?.invoke(recoveryReason)
                throw BackupRecoveryRequiredException(recoveryReason)
            }
        } finally {
            previousKey?.fill(0)
        }
    }

    private fun verifyLiveDatabaseReadable(db: HesabatiDatabase) {
        val readable = db.openHelper.readableDatabase
        readable.query("PRAGMA integrity_check").use { c ->
            val ok = c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)
            if (!ok) throw BackupException("فشل فحص سلامة قاعدة البيانات (PRAGMA integrity_check)")
        }
        readable.query("PRAGMA foreign_key_check").use { c ->
            if (c.moveToFirst()) {
                val table = runCatching { c.getString(0) }.getOrDefault("unknown")
                throw BackupException("فشل فحص العلاقات المرجعية في قاعدة البيانات (foreign_key_check: $table)")
            }
        }
        readable.query("SELECT COUNT(*) FROM financial_transactions").use { c ->
            if (!c.moveToFirst()) throw BackupException("تعذر قراءة جدول الحركات المالية بعد إعادة الفتح")
        }
        readable.query("SELECT COUNT(*) FROM wallets").use { c ->
            if (!c.moveToFirst()) throw BackupException("تعذر قراءة جدول المحافظ بعد إعادة الفتح")
        }
        readable.query("SELECT COUNT(*) FROM currencies").use { c ->
            if (!c.moveToFirst()) throw BackupException("تعذر قراءة جدول العملات بعد إعادة الفتح")
        }
    }

    fun validateStagedDatabase(
        stagingFile: File,
        keyBytes: ByteArray?,
        isPlainTestDb: Boolean
    ) {
        // V3 FIX 07: NEVER allow plain unencrypted SQLite in production builds!
        if (isPlainTestDb && !isRobolectric()) {
            throw BackupException("مرفوض أمنياً: لا يُسمح باستعادة قاعدة بيانات غير مشفرة (isPlainTestDb) في نسخة الإنتاج")
        }
        val stagingDb = if (isRobolectric() && isPlainTestDb) {
            HesabatiDatabase.openStagingPlainForTestValidation(context, stagingFile)
        } else if (isRobolectric()) {
            HesabatiDatabase.openStagingPlainForTestValidation(context, stagingFile)
        } else {
            val key = keyBytes ?: throw BackupException("مفتاح فك تشفير قاعدة البيانات غير متوفر")
            HesabatiDatabase.openStagingEncryptedForValidation(context, stagingFile, key)
        }
        try {
            verifyLiveDatabaseReadable(stagingDb)
        } finally {
            stagingDb.close()
        }
    }

    private fun stageAttachmentsIntoVersionedDir(
        extractedAttachments: List<Pair<BackupAttachmentManifestEntry, File>>,
        stagingDir: File,
        coordinator: RestoreRecoveryCoordinator?
    ): String {
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        stagingDir.mkdirs()
        for ((meta, extractedFile) in extractedAttachments) {
            val safeRel = meta.relativePath.replace("\\", "/").trimStart('/')
            if (safeRel.contains("..") || safeRel.isBlank()) continue
            val destFile = File(stagingDir, safeRel)
            if (coordinator != null) {
                coordinator.copyWithSync(extractedFile, destFile)
            } else {
                destFile.parentFile?.mkdirs()
                extractedFile.copyTo(destFile, overwrite = true)
            }
        }
        return coordinator?.computeDirectoryChecksum(stagingDir) ?: BackupCrypto.sha256Hex(ByteArray(0))
    }

    private fun rebindAttachmentPathsInDb(
        db: HesabatiDatabase,
        extractedAttachments: List<Pair<BackupAttachmentManifestEntry, File>>
    ): Int {
        if (extractedAttachments.isEmpty()) return 0
        val pathMap = linkedMapOf<String, String>()
        val destRoot = attachmentsDir
        val canonicalRoot = destRoot.canonicalPath
        val seenDestPaths = HashSet<String>()
        var verifiedCount = 0

        for ((meta, extractedFile) in extractedAttachments) {
            val safeRel = meta.relativePath.replace("\\", "/").trimStart('/')
            if (safeRel.contains("..") || safeRel.isBlank()) continue
            if (!extractedFile.exists()) {
                throw BackupException("ملف المرفق المستخرج مفقود: ${meta.relativePath}")
            }
            val actualSha = BackupCrypto.sha256Hex(extractedFile)
            if (!actualSha.equals(meta.sha256, ignoreCase = true)) {
                throw BackupException("فشل التحقق من SHA-256 للمرفق: ${meta.relativePath}")
            }
            val destFile = File(destRoot, safeRel)
            val canonicalDest = destFile.canonicalPath
            if (!canonicalDest.startsWith(canonicalRoot + File.separator) && canonicalDest != canonicalRoot) {
                continue
            }
            if (!seenDestPaths.add(canonicalDest)) {
                throw BackupException("تضارب مسار المرفق المستعاد: ${meta.relativePath}")
            }
            pathMap[meta.originalPath] = destFile.absolutePath
            pathMap["file://${meta.originalPath}"] = destFile.absolutePath
            // Also support relativePath-based attachment references (FIX 24)
            pathMap[safeRel] = destFile.absolutePath
            verifiedCount++
        }

        if (pathMap.isNotEmpty()) {
            val attachmentTables = listOf(
                "financial_transactions",
                "advances",
                "collections",
                "company_expenses",
                "gold_lots"
            )
            val writable = db.openHelper.writableDatabase
            pathMap.forEach { (oldPath, newPath) ->
                if (oldPath != newPath) {
                    for (table in attachmentTables) {
                        writable.execSQL(
                            "UPDATE `$table` SET attachmentUri = ? WHERE attachmentUri = ?",
                            arrayOf<Any>(newPath, oldPath)
                        )
                    }
                }
            }
        }
        return verifiedCount
    }

    private data class CollectedAttachments(
        val entries: List<BackupAttachmentManifestEntry>,
        val filesToZip: List<Pair<BackupAttachmentManifestEntry, File>>,
        val unrecoverableExternalUris: List<String>
    )

    private suspend fun collectAttachmentsForBackup(db: HesabatiDatabase): CollectedAttachments {
        val entries = mutableListOf<BackupAttachmentManifestEntry>()
        val filesToZip = mutableListOf<Pair<BackupAttachmentManifestEntry, File>>()
        val unrecoverable = linkedSetOf<String>()
        val seenPaths = linkedSetOf<String>()

        fun includeAppManagedFile(file: File, relativePath: String) {
            val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            if (!seenPaths.add(canonical)) return
            if (!file.exists() || !file.isFile || !file.canRead()) return
            val safeRel = relativePath.replace("\\", "/").trimStart('/')
            if (safeRel.contains("..") || safeRel.isBlank()) return
            val archivePath = "$ATTACHMENTS_PREFIX$safeRel"
            val entry = BackupAttachmentManifestEntry(
                archivePath = archivePath,
                relativePath = safeRel,
                originalPath = file.absolutePath,
                sizeBytes = file.length(),
                sha256 = BackupCrypto.sha256Hex(file)
            )
            entries += entry
            filesToZip += entry to file
        }

        val rootAttDir = attachmentsDir
        if (rootAttDir.exists()) {
            rootAttDir.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = runCatching { f.relativeTo(rootAttDir).path }.getOrDefault(f.name)
                includeAppManagedFile(f, rel)
            }
        }

        val attachmentTables = listOf(
            "financial_transactions",
            "advances",
            "collections",
            "company_expenses",
            "gold_lots"
        )
        val dbUris = buildList {
            val readable = db.openHelper.readableDatabase
            for (table in attachmentTables) {
                readable.query(
                    "SELECT attachmentUri FROM `$table` WHERE attachmentUri IS NOT NULL AND attachmentUri != ''"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }
        }
        val filesDirCanonical = runCatching { context.filesDir.canonicalPath }.getOrDefault(context.filesDir.absolutePath)
        dbUris.distinct().forEach { ref ->
            val trimmed = ref.trim()
            if (trimmed.startsWith("content://", ignoreCase = true)) {
                unrecoverable += trimmed
            } else {
                val file = if (trimmed.startsWith("file://", ignoreCase = true)) {
                    runCatching { File(Uri.parse(trimmed).path.orEmpty()) }.getOrNull()
                } else {
                    File(trimmed)
                }
                val fileCanonical = file?.let { runCatching { it.canonicalPath }.getOrNull() }
                if (file != null && file.exists() && file.isFile && fileCanonical != null && fileCanonical.startsWith(filesDirCanonical)) {
                    val rel = runCatching { file.relativeTo(attachmentsDir).path }.getOrNull()
                        ?.takeIf { !it.startsWith("..") }
                        ?: "refs/${file.name}"
                    includeAppManagedFile(file, rel)
                } else {
                    unrecoverable += trimmed
                }
            }
        }

        return CollectedAttachments(entries, filesToZip, unrecoverable.toList())
    }

    internal data class ParsedBackupContent(
        val manifest: BackupManifest,
        val dbFile: File,
        val embeddedKeyBytes: ByteArray?,
        val preferencesSnapshot: FinancialPreferencesSnapshot?,
        val extractedAttachments: List<Pair<BackupAttachmentManifestEntry, File>>
    )

    internal fun parseAndVerifyExtractedBackup(
        formatVersion: Int,
        extractedFiles: Map<String, File>
    ): ParsedBackupContent {
        val manifestFile = extractedFiles[ENTRY_MANIFEST]
            ?: throw BackupException("النسخة الاحتياطية لا تحتوي على ملف Manifest صالح")
        val dbFile = extractedFiles[ENTRY_DATABASE]
            ?: throw BackupException("النسخة الاحتياطية لا تحتوي على ملف قاعدة البيانات")
        val keyFile = extractedFiles[ENTRY_SQLCIPHER_KEY]
        val prefsFile = extractedFiles[ENTRY_FINANCIAL_PREFS]

        val manifest = try {
            json.decodeFromString<BackupManifest>(manifestFile.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            throw BackupException("تعذر قراءة بيانات Manifest في النسخة الاحتياطية (تالف أو غير صالح)")
        }

        if (manifest.app != "HESABATI") {
            throw BackupException("ملف النسخة الاحتياطية لا يخص تطبيق حساباتي")
        }
        // V3 FIX 07: Verify header Format Version matches Manifest Format Version (allowing legacy V1/V2 manifests that omitted formatVersion)
        if (formatVersion >= BackupCrypto.FORMAT_VERSION_V3.toInt() && manifest.formatVersion != formatVersion) {
            throw BackupException("تضارب في إصدار حاوية النسخة الاحتياطية بين الترويسة ($formatVersion) وManifest (${manifest.formatVersion})")
        }
        if (formatVersion == BackupCrypto.FORMAT_VERSION_V2.toInt() &&
            manifest.formatVersion != BackupCrypto.FORMAT_VERSION_V2.toInt() &&
            manifest.formatVersion != BackupCrypto.FORMAT_VERSION_V3.toInt()
        ) {
            throw BackupException("إصدار Manifest (${manifest.formatVersion}) غير متوافق مع ترويسة V2")
        }
        // V3 FIX 07: Reject plain unencrypted test DB in production builds!
        if (manifest.isPlainTestDb && !isRobolectric()) {
            throw BackupException("مرفوض أمنياً: النسخة الاحتياطية تحتوي قاعدة بيانات اختبار غير مشفرة ولا يمكن استعادتها في نسخة الإنتاج")
        }
        if (manifest.schemaVersion < 1 || manifest.schemaVersion > HesabatiDatabase.SCHEMA_VERSION) {
            throw BackupException(
                "إصدار قاعدة البيانات في النسخة (${manifest.schemaVersion}) أحدث من إصدار التطبيق الحالي (${HesabatiDatabase.SCHEMA_VERSION}) — يرجى تحديث التطبيق أولاً"
            )
        }
        if (manifest.dbSizeBytes != dbFile.length()) {
            throw BackupException("حجم قاعدة البيانات لا يطابق قيمة Manifest — الملف تالف")
        }
        if (manifest.dbChecksumSha256.isBlank()) {
            throw BackupException("قيمة التحقق SHA-256 مفقودة في Manifest")
        }
        val actualDbHash = BackupCrypto.sha256Hex(dbFile)
        if (!manifest.dbChecksumSha256.equals(actualDbHash, ignoreCase = true)) {
            throw BackupException("فشل التحقق من سلامة البيانات (Checksum Mismatch)")
        }

        val embeddedKeyBytes: ByteArray? = if (manifest.includesDatabaseKey) {
            val kFile = keyFile
                ?: throw BackupException("النسخة الاحتياطية تفتقد مفتاح التشفير المضمن")
            val key = kFile.readBytes()
            if (key.size != 32) {
                key.fill(0)
                throw BackupException("مفتاح قاعدة البيانات المضمن غير صالح")
            }
            val expectedKeyHash = manifest.keyChecksumSha256
            if (expectedKeyHash.isNullOrBlank() || !expectedKeyHash.equals(BackupCrypto.sha256Hex(key), ignoreCase = true)) {
                key.fill(0)
                throw BackupException("فشل التحقق من سلامة مفتاح قاعدة البيانات المضمن")
            }
            key
        } else {
            null
        }

        // V3 FIX 07: Reject missing preferences file whenever Manifest declares includesFinancialPreferences = true!
        val prefsSnapshot: FinancialPreferencesSnapshot? = if (manifest.includesFinancialPreferences) {
            val pFile = prefsFile ?: run {
                embeddedKeyBytes?.fill(0)
                throw BackupException("ملف الإعدادات المالية مفقود رغم إعلان Manifest عن وجوده — النسخة ناقصة أو تالفة")
            }
            val expectedPrefsHash = manifest.preferencesChecksumSha256
            if (expectedPrefsHash.isNullOrBlank() || !expectedPrefsHash.equals(BackupCrypto.sha256Hex(pFile), ignoreCase = true)) {
                embeddedKeyBytes?.fill(0)
                throw BackupException("فشل التحقق من SHA-256 لملف الإعدادات المالية المضمن")
            }
            runCatching {
                json.decodeFromString<FinancialPreferencesSnapshot>(pFile.readText(Charsets.UTF_8))
            }.getOrElse {
                embeddedKeyBytes?.fill(0)
                throw BackupException("ملف الإعدادات المالية المضمن تالف")
            }
        } else {
            null
        }

        val extractedAttachments = mutableListOf<Pair<BackupAttachmentManifestEntry, File>>()
        for (attMeta in manifest.attachments) {
            val file = extractedFiles[attMeta.archivePath] ?: run {
                embeddedKeyBytes?.fill(0)
                throw BackupException("المرفق المضمن مفقود من الأرشيف: ${attMeta.relativePath}")
            }
            if (file.length() != attMeta.sizeBytes || !BackupCrypto.sha256Hex(file).equals(attMeta.sha256, ignoreCase = true)) {
                embeddedKeyBytes?.fill(0)
                throw BackupException("فشل التحقق من سلامة المرفق المضمن: ${attMeta.relativePath}")
            }
            extractedAttachments += attMeta to file
        }

        return ParsedBackupContent(
            manifest = manifest,
            dbFile = dbFile,
            embeddedKeyBytes = embeddedKeyBytes,
            preferencesSnapshot = prefsSnapshot,
            extractedAttachments = extractedAttachments
        )
    }

    internal fun extractZipFileSafely(zipFile: File, destDir: File): Map<String, File> {
        val result = linkedMapOf<String, File>()
        var entryCount = 0
        var totalUncompressed = 0L
        val canonicalDestRoot = destDir.canonicalPath

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), IO_BUFFER_SIZE)).use { zis ->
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
                    val outFile = File(destDir, name)
                    if (!outFile.canonicalPath.startsWith(canonicalDestRoot + File.separator)) {
                        throw BackupException("محاولة تخطي المسار داخل النسخة الاحتياطية: $name")
                    }
                    outFile.parentFile?.mkdirs()
                    val remainingBudget = (MAX_UNCOMPRESSED_BYTES - totalUncompressed).coerceAtLeast(0L)
                    val written = copyBoundedStreamToFile(zis, outFile, remainingBudget)
                    totalUncompressed += written
                    result[name] = outFile
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun copyBoundedStreamToFile(ins: InputStream, outFile: File, maxBytes: Long): Long {
        var total = 0L
        BufferedOutputStream(FileOutputStream(outFile), IO_BUFFER_SIZE).use { bos ->
            val buffer = ByteArray(IO_BUFFER_SIZE)
            while (true) {
                val read = ins.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw BackupException("حجم البيانات يتجاوز الحد الآمن المسموح به")
                }
                bos.write(buffer, 0, read)
            }
            bos.flush()
        }
        return total
    }

    private fun streamFileToOutput(file: File, out: OutputStream) {
        BufferedInputStream(FileInputStream(file), IO_BUFFER_SIZE).use { ins ->
            val buffer = ByteArray(IO_BUFFER_SIZE)
            while (true) {
                val read = ins.read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
            }
        }
    }

    private fun secureDeleteTempFile(file: File) {
        if (!file.exists()) return
        runCatching { file.delete() }
    }

    private fun querySafDocumentSize(docUri: Uri): Long? {
        return runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else null
                } else null
            }
        }.getOrNull()
    }

    private fun resolveDatabaseFile(db: HesabatiDatabase): File {
        val path = runCatching { db.openHelper.readableDatabase.path }.getOrNull()
        if (!path.isNullOrBlank() && path != ":memory:") {
            val f = File(path)
            if (f.exists()) return f
        }
        return context.getDatabasePath(HesabatiDatabase.DB_NAME)
    }

    internal suspend fun enforceRetentionPolicy(db: HesabatiDatabase = activeDb()) {
        val all = db.closingReportingDao().getAllBackupHistory()
            .sortedByDescending { it.createdAtEpochMs }
        if (all.isEmpty()) return

        val protectedIds = linkedSetOf<String>()
        all.filter {
            it.tier == "MANUAL" ||
                it.tier == "PRE_CLOSING" ||
                it.cloudExportStatus == CLOUD_STATUS_PENDING
        }.forEach { protectedIds += it.id }

        all.firstOrNull { File(it.filePath).exists() && File(it.filePath).length() > 0L }
            ?.let { protectedIds += it.id }

        val quotas = mapOf("DAILY" to 7, "WEEKLY" to 4, "MONTHLY" to 12)
        for ((tag, maxKeep) in quotas) {
            all.filter { backup ->
                val tags = backup.retentionTags
                    .split(',')
                    .map { it.trim().uppercase(Locale.US) }
                    .filter { it.isNotEmpty() }
                    .ifEmpty { listOf(backup.tier.uppercase(Locale.US)) }
                tag in tags
            }.take(maxKeep).forEach { protectedIds += it.id }
        }

        for (candidate in all) {
            if (candidate.id in protectedIds) continue
            val file = File(candidate.filePath)
            val deleted = !file.exists() || file.delete()
            if (deleted) {
                db.closingReportingDao().deleteBackupHistory(candidate.id)
            }
        }
    }

    companion object {
        private const val DAILY_BACKUP_WORK = "hesabati_daily_local_backup"
        private const val ENTRY_MANIFEST = "manifest.json"
        private const val ENTRY_DATABASE = "database/${HesabatiDatabase.DB_NAME}"
        private const val ENTRY_SQLCIPHER_KEY = "key/sqlcipher.key"
        private const val ENTRY_FINANCIAL_PREFS = "preferences/financial_prefs.json"
        private const val ATTACHMENTS_PREFIX = "attachments/"
        private const val IO_BUFFER_SIZE = 64 * 1024

        const val CLOUD_STATUS_LOCAL_ONLY = "LOCAL_ONLY"
        const val CLOUD_STATUS_PENDING = "CLOUD_PENDING"
        const val CLOUD_STATUS_EXPORTED = "CLOUD_EXPORTED"
        const val CLOUD_STATUS_FAILED = "CLOUD_FAILED"

        const val MAX_ENCRYPTED_BYTES = 250L * 1024 * 1024
        const val MAX_UNCOMPRESSED_BYTES = 300L * 1024 * 1024
        const val MAX_ZIP_ENTRIES = 500

        /**
         * V3 FIX 02: Standalone Emergency Restore without an active/open Room database!
         * NEVER uses `createInMemoryForTest()`.
         * Performs bounded read -> AES-GCM decrypt -> safe ZIP extract -> SQLCipher key check ->
         * real staged DB open (running migrations + integrity_check + foreign_key_check) -> close ->
         * rollback backup of existing live file if present -> atomic journaled swap of DB + Key +
         * Attachments + Financial Preferences -> real live DB verification!
         */
        suspend fun restoreWithoutActiveDatabase(
            context: Context,
            securityManager: SecurityManager,
            recoveryCoordinator: RestoreRecoveryCoordinator,
            encryptedFile: File,
            recoveryPassphrase: String,
            targetLiveDbFile: File = context.getDatabasePath(HesabatiDatabase.DB_NAME),
            failureInjectionPoint: RestoreFailureInjectionPoint? = null
        ): Result<String> = withContext(Dispatchers.IO) {
            val isRobo = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
            val jsonParser = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
            val opId = UUID.randomUUID().toString().take(8)
            val privateTmp = File(context.cacheDir, "hesabati_emergency_tmp").apply { mkdirs() }
            val tempZipFile = File(privateTmp, "emergency_zip_${opId}.zip")
            val tempExtractDir = File(privateTmp, "emergency_extract_${opId}").apply { mkdirs() }
            var embeddedKeyBytes: ByteArray? = null
            var previousKey: ByteArray? = null
            var keepTempForRecovery = false

            try {
                runCatching {
                    // 1. Bounded read + AES-256-GCM decryption & authentication
                    val decrypted = BackupCrypto.decryptFileWithVersion(
                        encryptedInFile = encryptedFile,
                        plainZipOutFile = tempZipFile,
                        recoveryPassphrase = recoveryPassphrase
                    )

                    // 2. Bounded safe ZIP extraction (anti-traversal, anti-dup, size budget)
                    val extracted = linkedMapOf<String, File>()
                    var entryCount = 0
                    var totalUncompressed = 0L
                    val canonicalRoot = tempExtractDir.canonicalPath
                    ZipInputStream(BufferedInputStream(FileInputStream(tempZipFile), IO_BUFFER_SIZE)).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            entryCount++
                            if (entryCount > MAX_ZIP_ENTRIES) throw BackupException("ملف النسخة الاحتياطية يحتوي على عدد مريب من الملفات")
                            val name = entry.name
                            if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.contains("\\")) {
                                throw BackupException("مسار ملف غير آمن داخل النسخة الاحتياطية: $name")
                            }
                            if (extracted.containsKey(name)) throw BackupException("ملف مكرر داخل النسخة الاحتياطية: $name")
                            if (!entry.isDirectory) {
                                val outFile = File(tempExtractDir, name)
                                if (!outFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                                    throw BackupException("محاولة تخطي المسار داخل النسخة الاحتياطية: $name")
                                }
                                outFile.parentFile?.mkdirs()
                                var entryTotal = 0L
                                val budget = (MAX_UNCOMPRESSED_BYTES - totalUncompressed).coerceAtLeast(0L)
                                BufferedOutputStream(FileOutputStream(outFile), IO_BUFFER_SIZE).use { bos ->
                                    val buf = ByteArray(IO_BUFFER_SIZE)
                                    while (true) {
                                        val r = zis.read(buf)
                                        if (r <= 0) break
                                        entryTotal += r
                                        if (entryTotal > budget) throw BackupException("حجم البيانات يتجاوز الحد الآمن المسموح به")
                                        bos.write(buf, 0, r)
                                    }
                                    bos.flush()
                                }
                                totalUncompressed += entryTotal
                                extracted[name] = outFile
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }

                    // 3. Manifest, formatVersion, production plain-DB guard & mandatory checksums
                    val manifestFile = extracted[ENTRY_MANIFEST]
                        ?: throw BackupException("النسخة الاحتياطية لا تحتوي على ملف Manifest صالح")
                    val stagedDbSource = extracted[ENTRY_DATABASE]
                        ?: throw BackupException("النسخة الاحتياطية لا تحتوي على ملف قاعدة البيانات")
                    val manifest = jsonParser.decodeFromString<BackupManifest>(manifestFile.readText(Charsets.UTF_8))
                    if (manifest.app != "HESABATI") throw BackupException("ملف النسخة الاحتياطية لا يخص تطبيق حساباتي")
                    if (decrypted.formatVersion >= BackupCrypto.FORMAT_VERSION_V3.toInt() && manifest.formatVersion != decrypted.formatVersion) {
                        throw BackupException("تضارب إصدار النسخة الاحتياطية بين الترويسة وManifest")
                    }
                    if (manifest.isPlainTestDb && !isRobo) {
                        throw BackupException("مرفوض أمنياً: لا يُسمح باستعادة قاعدة بيانات غير مشفرة في نسخة الإنتاج")
                    }
                    if (manifest.schemaVersion < 1 || manifest.schemaVersion > HesabatiDatabase.SCHEMA_VERSION) {
                        throw BackupException("إصدار قاعدة البيانات (${manifest.schemaVersion}) أحدث من إصدار التطبيق الحالي")
                    }
                    if (manifest.dbSizeBytes != stagedDbSource.length() ||
                        !manifest.dbChecksumSha256.equals(BackupCrypto.sha256Hex(stagedDbSource), ignoreCase = true)
                    ) {
                        throw BackupException("فشل التحقق من SHA-256 لقاعدة البيانات داخل النسخة")
                    }

                    embeddedKeyBytes = if (manifest.includesDatabaseKey) {
                        val kf = extracted[ENTRY_SQLCIPHER_KEY] ?: throw BackupException("مفتاح التشفير المضمن مفقود")
                        val key = kf.readBytes()
                        if (key.size != 32 || manifest.keyChecksumSha256.isNullOrBlank() ||
                            !manifest.keyChecksumSha256.equals(BackupCrypto.sha256Hex(key), ignoreCase = true)
                        ) {
                            key.fill(0)
                            throw BackupException("فشل التحقق من مفتاح SQLCipher المضمن")
                        }
                        key
                    } else null

                    val prefsSnapshot = if (manifest.includesFinancialPreferences) {
                        val pf = extracted[ENTRY_FINANCIAL_PREFS]
                            ?: throw BackupException("ملف الإعدادات المالية مفقود رغم إعلان Manifest عن وجوده")
                        if (manifest.preferencesChecksumSha256.isNullOrBlank() ||
                            !manifest.preferencesChecksumSha256.equals(BackupCrypto.sha256Hex(pf), ignoreCase = true)
                        ) {
                            throw BackupException("فشل التحقق من SHA-256 لملف الإعدادات المالية")
                        }
                        jsonParser.decodeFromString<FinancialPreferencesSnapshot>(pf.readText(Charsets.UTF_8))
                    } else null

                    val extractedAttachments = mutableListOf<Pair<BackupAttachmentManifestEntry, File>>()
                    for (att in manifest.attachments) {
                        val f = extracted[att.archivePath] ?: throw BackupException("المرفق المضمن مفقود: ${att.relativePath}")
                        if (f.length() != att.sizeBytes || !BackupCrypto.sha256Hex(f).equals(att.sha256, ignoreCase = true)) {
                            throw BackupException("فشل التحقق من سلامة المرفق: ${att.relativePath}")
                        }
                        extractedAttachments += att to f
                    }

                    // 4. Open REAL staged database (runs Room Migrations + PRAGMA integrity_check + foreign_key_check) & close
                    val effectiveNewKey = embeddedKeyBytes ?: securityManager.getExistingDatabasePassphraseOrNull()
                    fun openAndVerifyFile(file: File, keyBytes: ByteArray?, plainFlag: Boolean) {
                        val db = if (isRobo || plainFlag) {
                            HesabatiDatabase.openStagingPlainForTestValidation(context, file)
                        } else {
                            val k = keyBytes ?: throw BackupException("مفتاح فك تشفير قاعدة البيانات غير متوفر")
                            HesabatiDatabase.openStagingEncryptedForValidation(context, file, k)
                        }
                        try {
                            val readable = db.openHelper.readableDatabase
                            readable.query("PRAGMA integrity_check").use { c ->
                                if (!c.moveToFirst() || !c.getString(0).equals("ok", ignoreCase = true)) {
                                    throw BackupException("فشل فحص سلامة قاعدة البيانات المرحلية")
                                }
                            }
                            readable.query("PRAGMA foreign_key_check").use { c ->
                                if (c.moveToFirst()) throw BackupException("فشل فحص العلاقات المرجعية في قاعدة البيانات المرحلية")
                            }
                            readable.query("SELECT COUNT(*) FROM financial_transactions").use { c ->
                                if (!c.moveToFirst()) throw BackupException("تعذر قراءة الحركات المالية من قاعدة البيانات المرحلية")
                            }
                            db.checkpointWal()
                        } finally {
                            db.close()
                        }
                    }

                    openAndVerifyFile(stagedDbSource, effectiveNewKey, manifest.isPlainTestDb)

                    // 5. Journaled atomic swap on same filesystem with NonCancellable protection
                    withContext(NonCancellable) {
                        val dbDir = targetLiveDbFile.parentFile ?: context.filesDir
                        dbDir.mkdirs()
                        val sameFsStaging = File(dbDir, ".hesabati_emergency_stage_${opId}.db")
                        val rollbackFile = File(dbDir, ".hesabati_emergency_rollback_${opId}.db")
                        val attLiveDir = File(context.filesDir, "attachments").apply { mkdirs() }
                        val attStageDir = File(context.filesDir, ".attachments_emergency_stage_${opId}")
                        val attRollbackDir = File(context.filesDir, ".attachments_emergency_rollback_${opId}")
                        val prevPrefsFile = File(context.filesDir, ".prefs_emergency_rollback_${opId}.json")
                        val newPrefsFile = File(context.filesDir, ".prefs_emergency_stage_${opId}.json")

                        previousKey = runCatching { securityManager.getExistingDatabasePassphraseOrNull() }.getOrNull()
                        val hadOriginalDb = targetLiveDbFile.exists() && targetLiveDbFile.length() > 0L

                        val stageHash = recoveryCoordinator.copyWithSync(stagedDbSource, sameFsStaging)
                        val attHash = run {
                            if (attStageDir.exists()) attStageDir.deleteRecursively()
                            attStageDir.mkdirs()
                            for ((meta, file) in extractedAttachments) {
                                val safeRel = meta.relativePath.replace("\\", "/").trimStart('/')
                                if (safeRel.contains("..") || safeRel.isBlank()) continue
                                recoveryCoordinator.copyWithSync(file, File(attStageDir, safeRel))
                            }
                            recoveryCoordinator.computeDirectoryChecksum(attStageDir)
                        }
                        val prevPrefsHash = runCatching { securityManager.exportFinancialPreferences() }.getOrNull()?.let { snap ->
                            recoveryCoordinator.writeTextAtomicallyVerified(prevPrefsFile, jsonParser.encodeToString(snap))
                        }
                        val newPrefsHash = prefsSnapshot?.let { snap ->
                            recoveryCoordinator.writeTextAtomicallyVerified(newPrefsFile, jsonParser.encodeToString(snap))
                        }

                        var journal = RestoreRecoveryJournal(
                            operationId = opId,
                            stage = RestoreStage.PREPARED,
                            liveDatabasePath = targetLiveDbFile.absolutePath,
                            stagingDatabasePath = sameFsStaging.absolutePath,
                            rollbackDatabasePath = rollbackFile.absolutePath,
                            wrappedPreviousKeyReference = previousKey?.let { securityManager.wrapRecoveryKeyMaterial(it) },
                            wrappedNewKeyReference = embeddedKeyBytes?.let { securityManager.wrapRecoveryKeyMaterial(it) },
                            databaseChecksum = stageHash,
                            attachmentsLiveDirPath = attLiveDir.absolutePath,
                            attachmentsStagingDirPath = attStageDir.absolutePath,
                            attachmentsRollbackDirPath = attRollbackDir.absolutePath,
                            attachmentsChecksum = attHash,
                            previousPreferencesPath = prevPrefsFile.absolutePath,
                            previousPreferencesChecksum = prevPrefsHash,
                            newPreferencesPath = if (prefsSnapshot != null) newPrefsFile.absolutePath else null,
                            newPreferencesChecksum = newPrefsHash,
                            hadOriginalDatabase = hadOriginalDb,
                            createdAtEpochMs = System.currentTimeMillis(),
                            isPlainTestDb = manifest.isPlainTestDb || isRobo
                        )
                        recoveryCoordinator.writeJournalAtomically(journal)

                        try {
                            val rollbackHash = if (hadOriginalDb) {
                                recoveryCoordinator.copyWithSync(targetLiveDbFile, rollbackFile)
                            } else null
                            // FIX 23: Preserve companion WAL/SHM/journal files alongside rollbackFile BEFORE deleting live WAL
                            listOf("-wal", "-shm", "-journal").forEach { suffix ->
                                val liveComp = File("${targetLiveDbFile.absolutePath}$suffix")
                                val rbComp = File("${rollbackFile.absolutePath}$suffix")
                                if (liveComp.exists() && liveComp.length() > 0L) {
                                    recoveryCoordinator.copyWithSync(liveComp, rbComp)
                                }
                            }
                            recoveryCoordinator.copyDirectoryWithSync(attLiveDir, attRollbackDir)
                            journal = journal.copy(
                                stage = RestoreStage.OLD_STATE_SAVED,
                                rollbackDatabaseChecksum = rollbackHash
                            )
                            recoveryCoordinator.writeJournalAtomically(journal)

                            // Now safe to clean stale companion WAL/SHM before atomic swap
                            File("${targetLiveDbFile.absolutePath}-wal").delete()
                            File("${targetLiveDbFile.absolutePath}-shm").delete()
                            File("${targetLiveDbFile.absolutePath}-journal").delete()

                            journal = journal.copy(stage = RestoreStage.DATABASE_SWAP_PENDING)
                            recoveryCoordinator.writeJournalAtomically(journal)

                            recoveryCoordinator.atomicMoveSameFilesystem(sameFsStaging, targetLiveDbFile)
                            journal = journal.copy(stage = RestoreStage.DATABASE_SWAPPED)
                            recoveryCoordinator.writeJournalAtomically(journal)

                            if (failureInjectionPoint == RestoreFailureInjectionPoint.AFTER_DB_SWAP_BEFORE_KEY_SWAP) {
                                throw BackupException("INJECTED_FAILURE: AFTER_DB_SWAP_BEFORE_KEY_SWAP")
                            }

                            if (embeddedKeyBytes != null) {
                                securityManager.replaceDatabasePassphrase(embeddedKeyBytes!!)
                            }
                            journal = journal.copy(stage = RestoreStage.KEY_SWAPPED)
                            recoveryCoordinator.writeJournalAtomically(journal)

                            recoveryCoordinator.swapDirectoryAtomically(attStageDir, attLiveDir, attRollbackDir)
                            journal = journal.copy(stage = RestoreStage.ATTACHMENTS_SWAPPED)
                            recoveryCoordinator.writeJournalAtomically(journal)

                            prefsSnapshot?.let { securityManager.importFinancialPreferences(it, fullRestore = true) }
                            journal = journal.copy(stage = RestoreStage.PREFERENCES_SWAPPED)
                            recoveryCoordinator.writeJournalAtomically(journal)

                            journal = journal.copy(stage = RestoreStage.VERIFYING)
                            recoveryCoordinator.writeJournalAtomically(journal)

                            // Final real-file verification on live target DB
                            openAndVerifyFile(targetLiveDbFile, effectiveNewKey, manifest.isPlainTestDb)

                            journal = journal.copy(stage = RestoreStage.COMMITTED)
                            recoveryCoordinator.writeJournalAtomically(journal)
                            recoveryCoordinator.clearJournalAndArtifacts(journal)
                        } catch (err: Exception) {
                            if (hadOriginalDb && rollbackFile.exists()) {
                                val rbRes = runCatching {
                                    journal = journal.copy(stage = RestoreStage.ROLLING_BACK)
                                    recoveryCoordinator.writeJournalAtomically(journal)
                                    File("${targetLiveDbFile.absolutePath}-wal").delete()
                                    File("${targetLiveDbFile.absolutePath}-shm").delete()
                                    File("${targetLiveDbFile.absolutePath}-journal").delete()
                                    recoveryCoordinator.copyWithSync(rollbackFile, targetLiveDbFile)
                                    listOf("-wal", "-shm", "-journal").forEach { suffix ->
                                        val rbComp = File("${rollbackFile.absolutePath}$suffix")
                                        val liveComp = File("${targetLiveDbFile.absolutePath}$suffix")
                                        if (rbComp.exists() && rbComp.length() > 0L) {
                                            recoveryCoordinator.copyWithSync(rbComp, liveComp)
                                        }
                                    }
                                    previousKey?.let { securityManager.replaceDatabasePassphrase(it) }
                                    recoveryCoordinator.restoreDirectoryFromRollback(attRollbackDir, attLiveDir)
                                    if (prevPrefsFile.exists()) {
                                        val rawPrevPrefs = prevPrefsFile.readText(Charsets.UTF_8)
                                        val decodedPrevPrefs = runCatching {
                                            securityManager.unwrapRecoveryKeyMaterial(rawPrevPrefs).toString(Charsets.UTF_8)
                                        }.getOrElse { rawPrevPrefs }
                                        val prevSnap = jsonParser.decodeFromString<FinancialPreferencesSnapshot>(decodedPrevPrefs)
                                        securityManager.importFinancialPreferences(prevSnap, fullRestore = true)
                                    }
                                    recoveryCoordinator.clearJournalAndArtifacts(journal)
                                }
                                if (rbRes.isFailure) {
                                    keepTempForRecovery = true
                                }
                            } else {
                                // V3 FIX 02: No valid original DB to roll back to — preserve recovery files & NEVER create empty DB!
                                keepTempForRecovery = true
                            }
                            throw err
                        }
                    }

                    "تمت الاستعادة الطارئة والتحقق الكامل من قاعدة البيانات بنجاح (${manifest.dbSizeBytes / 1024} KB)."
                }
            } finally {
                embeddedKeyBytes?.fill(0)
                previousKey?.fill(0)
                if (!keepTempForRecovery) {
                    runCatching { tempZipFile.delete() }
                    runCatching { tempExtractDir.deleteRecursively() }
                }
            }
        }

        suspend fun restoreWithoutActiveDatabaseFromUri(
            context: Context,
            securityManager: SecurityManager,
            recoveryCoordinator: RestoreRecoveryCoordinator,
            sourceUri: Uri,
            recoveryPassphrase: String
        ): Result<String> = withContext(Dispatchers.IO) {
            val opId = UUID.randomUUID().toString().take(8)
            val tmpDir = File(context.cacheDir, "hesabati_emergency_tmp").apply { mkdirs() }
            val tempEncrypted = File(tmpDir, "emergency_in_${opId}.hesabati-backup")
            try {
                runCatching {
                    context.contentResolver.openInputStream(sourceUri)?.use { ins ->
                        var total = 0L
                        BufferedOutputStream(FileOutputStream(tempEncrypted), IO_BUFFER_SIZE).use { bos ->
                            val buf = ByteArray(IO_BUFFER_SIZE)
                            while (true) {
                                val r = ins.read(buf)
                                if (r <= 0) break
                                total += r
                                if (total > MAX_ENCRYPTED_BYTES) {
                                    throw BackupException("حجم ملف النسخة الاحتياطية يتجاوز الحد المسموح (${MAX_ENCRYPTED_BYTES / (1024 * 1024)}MB)")
                                }
                                bos.write(buf, 0, r)
                            }
                            bos.flush()
                        }
                    } ?: throw BackupException("تعذر قراءة ملف النسخة الاحتياطية من المصدر المحدد")
                    restoreWithoutActiveDatabase(
                        context = context,
                        securityManager = securityManager,
                        recoveryCoordinator = recoveryCoordinator,
                        encryptedFile = tempEncrypted,
                        recoveryPassphrase = recoveryPassphrase
                    ).getOrThrow()
                }
            } finally {
                runCatching { tempEncrypted.delete() }
            }
        }

        fun buildUniqueCloudBackupFileName(date: LocalDate = LocalDate.now()): String {
            val uid = UUID.randomUUID().toString().replace("-", "").take(8)
            return "hesabati_daily_${date}_${uid}.hesabati-backup"
        }

        fun computeRetentionTagsForDate(date: LocalDate): Pair<String, String> {
            val tags = mutableListOf("DAILY")
            if (date.dayOfWeek == DayOfWeek.SUNDAY) tags += "WEEKLY"
            if (date.dayOfMonth == 1) tags += "MONTHLY"
            val primaryTier = when {
                "MONTHLY" in tags -> "MONTHLY"
                "WEEKLY" in tags -> "WEEKLY"
                else -> "DAILY"
            }
            return primaryTier to tags.joinToString(",")
        }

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

class BackupPermissionRevokedException(message: String) : BackupException(message)

/**
 * Real Scheduled Daily Backup Worker (V3 FIX 56):
 * - Coordinates EVERY database read/write with `DatabaseMaintenanceCoordinator` and active generation checks.
 * - NEVER retains a stale DAO reference across a restore generation boundary.
 * - Releases the maintenance lock during external SAF uploads, then re-verifies the DB generation before updating BackupHistory.
 */
class DailyBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? HesabatiApplication ?: return Result.failure()
        if (!app.isDatabaseReady || app.recoveryErrorState.value != null) {
            return Result.retry()
        }
        val coordinator = app.getMaintenanceCoordinatorOrNull() ?: return Result.retry()
        val engine = app.getBackupEngineOrNull() ?: return Result.retry()

        val prefs = app.securityManager.backupPreferencesFlow.first()
        if (!prefs.dailyBackupEnabled) {
            return Result.success()
        }
        val autoPassphrase = app.securityManager.getAutoBackupPassphraseOrNull()
        if (autoPassphrase.isNullOrBlank()) {
            runCatching {
                coordinator.withExclusiveMaintenanceAndGeneration { db, _ ->
                    db.coreAdminDao().insertAuditLog(
                        AuditLogEntity(
                            action = "AUTO_BACKUP_SKIPPED",
                            entityType = "BACKUP",
                            entityId = "DAILY_WORKER",
                            summary = "لم يُنفّذ النسخ الاحتياطي التلقائي لعدم إعداد مفتاح الاستعادة التلقائي"
                        )
                    )
                }
            }
            return Result.failure()
        }

        val today = LocalDate.now()
        val (primaryTier, retentionTags) = BackupEngine.computeRetentionTagsForDate(today)
        val safUriStr = app.securityManager.getBackupSafUri()

        return try {
            // 1. Inside Maintenance Lock: inspect today's history, create local backup if needed, collect pending cloud items, and capture DB generation!
            val (capturedGeneration, pendingItems) = coordinator.withExclusiveMaintenanceAndGeneration { db, gen ->
                val closingDao = db.closingReportingDao()
                val startOfTodayMs = today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                val existingTodayAuto = closingDao.getAllBackupHistory().firstOrNull {
                    it.createdAtEpochMs >= startOfTodayMs &&
                        it.tier in setOf("DAILY", "WEEKLY", "MONTHLY") &&
                        File(it.filePath).exists() &&
                        File(it.filePath).length() > 0L
                }

                val todayBackup = existingTodayAuto ?: engine.createLocalBackupLocked(
                    db = db,
                    recoveryPassphrase = autoPassphrase,
                    tier = primaryTier,
                    retentionTags = retentionTags
                )

                if (!safUriStr.isNullOrBlank() && todayBackup.cloudExportStatus == BackupEngine.CLOUD_STATUS_LOCAL_ONLY) {
                    closingDao.updateBackupHistory(
                        todayBackup.copy(
                            cloudExportStatus = BackupEngine.CLOUD_STATUS_PENDING,
                            cloudLastError = null
                        )
                    )
                }

                val pending = if (!safUriStr.isNullOrBlank()) closingDao.getPendingCloudBackups() else emptyList()
                gen to pending
            }

            // 2. Outside Maintenance Lock: perform potentially slow SAF/cloud upload while local file stays protected via CLOUD_PENDING
            if (!safUriStr.isNullOrBlank() && pendingItems.isNotEmpty()) {
                val treeUri = Uri.parse(safUriStr)
                var anyTransientCloudError = false

                for (item in pendingItems) {
                    // Abort cleanly if DB was replaced while we were uploading! (V3 FIX 56)
                    if (coordinator.currentGeneration() != capturedGeneration) {
                        return Result.retry()
                    }

                    val localFile = File(item.filePath)
                    if (!localFile.exists() || localFile.length() == 0L) {
                        runCatching {
                            coordinator.withExclusiveMaintenanceForGeneration(capturedGeneration) { db ->
                                db.closingReportingDao().updateBackupHistory(
                                    item.copy(
                                        cloudExportStatus = BackupEngine.CLOUD_STATUS_FAILED,
                                        cloudLastError = "الملف المحلي للنسخة غير موجود لإعادة الرفع"
                                    )
                                )
                            }
                        }
                        continue
                    }

                    val exportRes = engine.exportBackupToTreeUri(
                        backupFile = localFile,
                        treeOrDocUri = treeUri,
                        uniqueFileName = BackupEngine.buildUniqueCloudBackupFileName(today)
                    )

                    // Re-acquire Maintenance Lock & verify generation BEFORE writing result back to DB!
                    try {
                        if (exportRes.isSuccess) {
                            val exportedUri = exportRes.getOrThrow()
                            coordinator.withExclusiveMaintenanceForGeneration(capturedGeneration) { db ->
                                val current = db.closingReportingDao().getAllBackupHistory().firstOrNull { it.id == item.id }
                                if (current != null) {
                                    db.closingReportingDao().updateBackupHistory(
                                        current.copy(
                                            destination = "LOCAL+SAF",
                                            cloudExportStatus = BackupEngine.CLOUD_STATUS_EXPORTED,
                                            cloudTargetUri = exportedUri,
                                            cloudLastError = null
                                        )
                                    )
                                }
                            }
                            app.securityManager.setBackupSafLastError(null)
                        } else {
                            val err = exportRes.exceptionOrNull()
                            val msg = err?.message ?: "فشل التصدير إلى المجلد السحابي (SAF)"
                            if (err is BackupPermissionRevokedException) {
                                coordinator.withExclusiveMaintenanceForGeneration(capturedGeneration) { db ->
                                    db.closingReportingDao().updateBackupHistory(
                                        item.copy(
                                            cloudExportStatus = BackupEngine.CLOUD_STATUS_FAILED,
                                            cloudLastError = msg
                                        )
                                    )
                                    db.coreAdminDao().insertAuditLog(
                                        AuditLogEntity(
                                            action = "AUTO_BACKUP_SAF_PERMISSION_REVOKED",
                                            entityType = "BACKUP",
                                            entityId = item.id,
                                            summary = msg
                                        )
                                    )
                                }
                                app.securityManager.setBackupSafLastError(msg)
                                return Result.failure()
                            } else {
                                coordinator.withExclusiveMaintenanceForGeneration(capturedGeneration) { db ->
                                    db.closingReportingDao().updateBackupHistory(
                                        item.copy(
                                            cloudExportStatus = BackupEngine.CLOUD_STATUS_PENDING,
                                            cloudLastError = msg
                                        )
                                    )
                                    db.coreAdminDao().insertAuditLog(
                                        AuditLogEntity(
                                            action = "AUTO_BACKUP_SAF_PENDING_RETRY",
                                            entityType = "BACKUP",
                                            entityId = item.id,
                                            summary = "تم حفظ النسخة المحلية وسيتم إعادة محاولة التصدير الخارجي: $msg"
                                        )
                                    )
                                }
                                app.securityManager.setBackupSafLastError(msg)
                                anyTransientCloudError = true
                            }
                        }
                    } catch (_: com.example.hesabati.core.database.StaleDatabaseGenerationException) {
                        // DB generation changed mid-upload — NEVER write stale worker state into the new DB!
                        return Result.retry()
                    }
                }
                if (anyTransientCloudError) {
                    return Result.retry()
                }
            }

            Result.success()
        } catch (_: com.example.hesabati.core.database.StaleDatabaseGenerationException) {
            Result.retry()
        } catch (_: IOException) {
            Result.retry()
        } catch (e: BackupException) {
            if (e.message.contains("مشغولة")) Result.retry() else Result.failure()
        } catch (_: Exception) {
            Result.failure()
        }
    }
}
