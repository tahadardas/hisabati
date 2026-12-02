package com.example.hesabati.core.backup

import android.content.Context
import java.io.File
import java.util.UUID

/**
 * FIX 15: Centralized lifecycle manager for sensitive temporary files and short-lived export caches.
 * - Isolates sensitive staging files inside noBackupFilesDir (excluded from Android Auto Backup & Device Transfer).
 * - Tracks operation ownership and cleans orphaned temp files on startup WITHOUT deleting active recovery artifacts.
 * - Enforces short retention cleanup for temporary PDF/Excel exports.
 * - Never writes raw encryption keys to disk and never logs sensitive file contents.
 */
class SensitiveTemporaryFileManager(private val context: Context) {

    val sensitiveTempRoot: File
        get() = File(context.noBackupFilesDir, "hesabati_temp").apply { mkdirs() }

    val exportCacheDir: File
        get() = File(context.cacheDir, "exports").apply { mkdirs() }

    val reportCacheDir: File
        get() = File(context.cacheDir, "reports").apply { mkdirs() }

    fun createOperationTempDir(operationId: String = UUID.randomUUID().toString().take(8)): File {
        return File(sensitiveTempRoot, "op_$operationId").apply { mkdirs() }
    }

    fun createTempFile(operationId: String, prefix: String, suffix: String): File {
        val dir = createOperationTempDir(operationId)
        return File(dir, "${prefix}_${UUID.randomUUID().toString().take(6)}$suffix")
    }

    fun cleanupOperationDir(operationDir: File?) {
        if (operationDir == null || !operationDir.exists()) return
        runCatching { operationDir.deleteRecursively() }
    }

    fun removeFile(file: File?) {
        if (file == null || !file.exists()) return
        runCatching { file.delete() }
    }

    /**
     * Startup cleanup: removes stale orphaned temporary files and expired PDF/Excel exports,
     * while strictly preserving any active recovery journal or rollback files.
     */
    fun cleanupStaleFilesOnStartup(
        activeRecoveryOperationId: String? = null,
        exportRetentionMs: Long = 24L * 60L * 60L * 1000L
    ) {
        val now = System.currentTimeMillis()
        // Clean orphaned sensitive temp directories not belonging to an active recovery
        sensitiveTempRoot.listFiles()?.forEach { child ->
            val isActiveOp = !activeRecoveryOperationId.isNullOrBlank() &&
                child.name.contains(activeRecoveryOperationId)
            if (!isActiveOp) {
                runCatching {
                    if (child.isDirectory) child.deleteRecursively() else child.delete()
                }
            }
        }
        // Clean expired temporary export/report files
        listOf(exportCacheDir, reportCacheDir).forEach { dir ->
            dir.listFiles()?.forEach { f ->
                if (now - f.lastModified() > exportRetentionMs) {
                    runCatching { f.delete() }
                }
            }
        }
    }
}
