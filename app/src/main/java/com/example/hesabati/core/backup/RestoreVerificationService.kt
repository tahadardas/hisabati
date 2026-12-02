package com.example.hesabati.core.backup

import android.content.Context
import android.os.Build
import com.example.hesabati.core.accounting.FinancialIntegrityChecker
import com.example.hesabati.core.database.HesabatiDatabase
import java.io.File

/**
 * FIX 26: Unified Restore Verification Service shared across normal restore,
 * emergency restore, and startup crash recovery.
 * Never swallows critical failures with runCatching.
 */
object RestoreVerificationService {

    data class VerificationOutcome(
        val auditReport: FinancialIntegrityChecker.IntegrityReport,
        val walClean: Boolean,
        val verifiedAttachmentsCount: Int
    )

    private fun isRobolectricDebug(): Boolean =
        com.example.BuildConfig.DEBUG && Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    /**
     * Verifies a staged or live database file end-to-end:
     * Room schema, SQLCipher key, SQLite integrity_check, PRAGMA foreign_key_check,
     * FinancialIntegrityChecker, WAL checkpoint status, and attachment containment/hashes.
     */
    suspend fun verifyDatabaseFile(
        context: Context,
        dbFile: File,
        keyBytes: ByteArray?,
        isPlainTestDb: Boolean,
        attachmentsDir: File? = null,
        expectedAttachmentHashes: Map<String, String> = emptyMap(),
        runFullAccountingAudit: Boolean = true
    ): VerificationOutcome {
        if (isPlainTestDb && !isRobolectricDebug()) {
            throw BackupException("لا يُسمح بفتح قاعدة بيانات اختبار غير مشفرة في نسخة الإنتاج")
        }
        if (!dbFile.exists() || dbFile.length() == 0L) {
            throw BackupException("ملف قاعدة البيانات المرشح مفقود أو فارغ")
        }

        val stagingDb = if (isPlainTestDb && isRobolectricDebug()) {
            HesabatiDatabase.openStagingPlainForTestValidation(context, dbFile)
        } else {
            val key = keyBytes ?: throw BackupException("مفتاح فك تشفير قاعدة البيانات غير متوفر")
            HesabatiDatabase.openStagingEncryptedForValidation(context, dbFile, key)
        }

        return try {
            verifyOpenDatabase(
                db = stagingDb,
                attachmentsDir = attachmentsDir,
                expectedAttachmentHashes = expectedAttachmentHashes,
                runFullAccountingAudit = runFullAccountingAudit
            )
        } finally {
            stagingDb.close()
        }
    }

    suspend fun verifyOpenDatabase(
        db: HesabatiDatabase,
        attachmentsDir: File? = null,
        expectedAttachmentHashes: Map<String, String> = emptyMap(),
        runFullAccountingAudit: Boolean = true
    ): VerificationOutcome {
        val readable = db.openHelper.readableDatabase
        readable.query("PRAGMA integrity_check").use { c ->
            val ok = c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)
            if (!ok) throw BackupException("فشل فحص سلامة بنية SQLite (integrity_check)")
        }
        readable.query("PRAGMA foreign_key_check").use { c ->
            if (c.moveToFirst()) {
                val tbl = c.getString(0)
                throw BackupException("فشل فحص العلاقات المرجعية (foreign_key_check) في جدول $tbl")
            }
        }
        readable.query("SELECT COUNT(*) FROM financial_transactions").use { c ->
            if (!c.moveToFirst()) throw BackupException("تعذر قراءة جدول الحركات المالية")
        }

        val walResult = db.checkpointWal()
        if (!walResult.isClean) {
            throw BackupException("تعذر دمج ملف WAL بالكامل أثناء التحقق (busy=${walResult.busy})")
        }

        var verifiedAttachments = 0
        if (attachmentsDir != null && expectedAttachmentHashes.isNotEmpty()) {
            val canonicalRoot = attachmentsDir.canonicalPath
            val seenPaths = HashSet<String>()
            for ((relPath, expectedSha) in expectedAttachmentHashes) {
                val safeRel = relPath.replace("\\", "/").trimStart('/')
                if (safeRel.isBlank() || safeRel.contains("..")) {
                    throw BackupException("مسار مرفق غير آمن: $relPath")
                }
                val file = File(attachmentsDir, safeRel)
                val canonicalFile = file.canonicalPath
                if (!canonicalFile.startsWith(canonicalRoot + File.separator) && canonicalFile != canonicalRoot) {
                    throw BackupException("مسار مرفق خارج المجلد المخصص: $relPath")
                }
                if (!seenPaths.add(canonicalFile)) {
                    throw BackupException("تكرار مسار مرفق مستعاد: $relPath")
                }
                if (!file.exists()) {
                    throw BackupException("ملف المرفق المستعاد مفقود: $relPath")
                }
                val actualSha = BackupCrypto.sha256Hex(file)
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    throw BackupException("تلف بصمة SHA-256 للمرفق: $relPath")
                }
                verifiedAttachments++
            }
        }

        val auditReport = if (runFullAccountingAudit) {
            FinancialIntegrityChecker.runFullAuditLocked(db)
        } else {
            FinancialIntegrityChecker.IntegrityReport(
                issues = emptyList(),
                checkedTransactionsCount = 0,
                checkedJournalEntriesCount = 0,
                checkedJournalLinesCount = 0,
                executedChecks = 0,
                passedChecks = 0,
                status = FinancialIntegrityChecker.AuditStatus.HEALTHY
            )
        }
        if (auditReport.status == FinancialIntegrityChecker.AuditStatus.INCOMPLETE_AUDIT) {
            throw BackupException("تعذر إتمام الفحص المحاسبي الكامل على قاعدة البيانات")
        }

        return VerificationOutcome(
            auditReport = auditReport,
            walClean = walResult.isClean,
            verifiedAttachmentsCount = verifiedAttachments
        )
    }
}
