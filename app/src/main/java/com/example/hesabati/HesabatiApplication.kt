package com.example.hesabati

import android.app.Application
import android.net.Uri
import android.os.Build
import com.example.hesabati.core.backup.BackupEngine
import com.example.hesabati.core.backup.BackupException
import com.example.hesabati.core.backup.RecoveryOutcome
import com.example.hesabati.core.backup.RestoreRecoveryCoordinator
import com.example.hesabati.core.database.DatabaseMaintenanceCoordinator
import com.example.hesabati.core.database.HesabatiDatabase
import com.example.hesabati.core.security.SecurityManager
import com.example.hesabati.data.HesabatiRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

class HesabatiApplication : Application() {

    lateinit var securityManager: SecurityManager
        private set

    lateinit var restoreRecoveryCoordinator: RestoreRecoveryCoordinator
        private set

    @Volatile
    lateinit var database: HesabatiDatabase
        private set

    @Volatile
    var isDatabaseReady: Boolean = false
        private set

    lateinit var maintenanceCoordinator: DatabaseMaintenanceCoordinator
        private set

    @Volatile
    lateinit var repository: HesabatiRepository
        private set

    lateinit var backupEngine: BackupEngine
        private set

    private val _databaseGeneration = MutableStateFlow(0L)
    val databaseGeneration: StateFlow<Long> = _databaseGeneration.asStateFlow()

    private val _recoveryErrorState = MutableStateFlow<String?>(null)
    val recoveryErrorState: StateFlow<String?> = _recoveryErrorState.asStateFlow()

    private val _recoveryBannerMessage = MutableStateFlow<String?>(null)
    val recoveryBannerMessage: StateFlow<String?> = _recoveryBannerMessage.asStateFlow()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun isRobolectric(): Boolean = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    override fun onCreate() {
        super.onCreate()
        securityManager = SecurityManager(this)
        restoreRecoveryCoordinator = RestoreRecoveryCoordinator(this, securityManager)

        runBlocking(Dispatchers.IO) {
            bootstrapDatabaseWithRecovery()
        }
    }

    private suspend fun validateCandidateDbFile(
        dbFile: File,
        keyBytes: ByteArray?,
        isPlainTestDb: Boolean
    ) {
        val stagingDb = if (isRobolectric() || isPlainTestDb) {
            HesabatiDatabase.openStagingPlainForTestValidation(this, dbFile)
        } else {
            val key = keyBytes ?: throw BackupException("مفتاح فك تشفير قاعدة البيانات غير متوفر")
            HesabatiDatabase.openStagingEncryptedForValidation(this, dbFile, key)
        }
        try {
            val readable = stagingDb.openHelper.readableDatabase
            readable.query("PRAGMA integrity_check").use { c ->
                val ok = c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)
                if (!ok) throw BackupException("فشل فحص سلامة قاعدة البيانات")
            }
            readable.query("SELECT COUNT(*) FROM financial_transactions").use { c ->
                if (!c.moveToFirst()) throw BackupException("تعذر قراءة جدول الحركات المالية")
            }
        } finally {
            stagingDb.close()
        }
    }

    private suspend fun openDatabaseInternal(): HesabatiDatabase {
        return if (isRobolectric()) {
            HesabatiDatabase.createInMemoryForTest(this)
        } else {
            val dbFile = getDatabasePath(HesabatiDatabase.DB_NAME)
            val dbExists = dbFile.exists() && dbFile.length() > 0L
            // FIX 09: If DB file already exists on disk but key is missing, NEVER silently create a new key/empty DB!
            val passphrase = if (dbExists) {
                securityManager.getExistingDatabasePassphraseOrNull()
                    ?: throw BackupException("ملف قاعدة البيانات موجود ولكن مفتاح التشفير مفقود — يلزم الاستعادة من نسخة احتياطية")
            } else {
                securityManager.getOrCreateDatabasePassphrase()
            }
            val db = HesabatiDatabase.createEncrypted(this, passphrase)
            if (dbExists) {
                db.openHelper.readableDatabase.query("PRAGMA integrity_check").use { c ->
                    val ok = c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)
                    if (!ok) {
                        db.close()
                        throw BackupException("فشل فحص سلامة قاعدة البيانات عند التشغيل")
                    }
                }
            }
            db
        }
    }

    /**
     * Startup crash-recovery & safe DB initialization (FIX 09, 11, 12).
     * Runs BEFORE Room opens or any new key is generated.
     */
    private suspend fun bootstrapDatabaseWithRecovery(): Boolean {
        val outcome = restoreRecoveryCoordinator.recoverInterruptedRestore { file, key, plain ->
            validateCandidateDbFile(file, key, plain)
        }

        when (outcome) {
            is RecoveryOutcome.NoRecoveryNeeded -> Unit
            is RecoveryOutcome.RecoveredForward -> {
                _recoveryBannerMessage.value = outcome.messageAr
            }
            is RecoveryOutcome.RolledBackToPrevious -> {
                _recoveryBannerMessage.value = outcome.messageAr
            }
            is RecoveryOutcome.RecoveryFailed -> {
                // CRITICAL (FIX 09): Do NOT open an empty DB! Block app into Recovery Error Screen.
                isDatabaseReady = false
                _recoveryErrorState.value = outcome.reasonAr
                return false
            }
        }

        return try {
            val openedDb = openDatabaseInternal()
            database = openedDb
            maintenanceCoordinator = DatabaseMaintenanceCoordinator(
                initialDatabase = openedDb,
                databaseFactory = { openDatabaseInternal() },
                onDatabaseReplaced = { reopenedDb, newGen ->
                    database = reopenedDb
                    repository = HesabatiRepository(
                        db = reopenedDb,
                        maintenanceCoordinator = maintenanceCoordinator,
                        expectedGeneration = newGen
                    )
                    backupEngine = BackupEngine(
                        context = this,
                        database = reopenedDb,
                        securityManager = securityManager,
                        maintenanceCoordinator = maintenanceCoordinator,
                        recoveryCoordinator = restoreRecoveryCoordinator,
                        onRecoveryRequired = { reason ->
                            isDatabaseReady = false
                            _recoveryErrorState.value = reason
                        }
                    )
                    isDatabaseReady = true
                    _recoveryErrorState.value = null
                    _databaseGeneration.value = newGen
                }
            )
            val initialGen = maintenanceCoordinator.currentGeneration()
            repository = HesabatiRepository(
                db = openedDb,
                maintenanceCoordinator = maintenanceCoordinator,
                expectedGeneration = initialGen
            )
            backupEngine = BackupEngine(
                context = this,
                database = openedDb,
                securityManager = securityManager,
                maintenanceCoordinator = maintenanceCoordinator,
                recoveryCoordinator = restoreRecoveryCoordinator,
                onRecoveryRequired = { reason ->
                    isDatabaseReady = false
                    _recoveryErrorState.value = reason
                }
            )
            isDatabaseReady = true
            _recoveryErrorState.value = null
            _databaseGeneration.value = initialGen

            if (!isRobolectric()) {
                appScope.launch {
                    repository.ensureInitialized()
                }
                runCatching { BackupEngine.scheduleDailyBackup(this) }
            }
            true
        } catch (e: Exception) {
            isDatabaseReady = false
            _recoveryErrorState.value =
                "تعذر فتح قاعدة البيانات بأمان (${e.message ?: "خطأ غير معروف"}). لم يتم إنشاء قاعدة بيانات فارغة لحماية بياناتك — يرجى إعادة المحاولة أو الاستعادة من نسخة احتياطية."
            false
        }
    }

    suspend fun retryStartupRecovery(): Boolean = withContext(Dispatchers.IO) {
        bootstrapDatabaseWithRecovery()
    }

    /**
     * Allows user on Recovery Error Screen to restore directly from an encrypted `.hesabati-backup` file.
     */
    suspend fun recoverByRestoringBackupUri(sourceUri: Uri, passphrase: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val tempEngine = if (::backupEngine.isInitialized && isDatabaseReady) {
                backupEngine
            } else {
                // Direct standalone recovery restore into live DB path when no DB could be opened
                val standaloneDb = HesabatiDatabase.createInMemoryForTest(this@HesabatiApplication)
                try {
                    val tempBackupFile = File(cacheDir, "emergency_restore_${System.currentTimeMillis()}.hesabati-backup")
                    try {
                        contentResolver.openInputStream(sourceUri)?.use { ins ->
                            tempBackupFile.outputStream().use { out -> ins.copyTo(out) }
                        } ?: throw BackupException("تعذر قراءة ملف النسخة الاحتياطية")
                        val dummyEngine = BackupEngine(
                            context = this@HesabatiApplication,
                            database = standaloneDb,
                            securityManager = securityManager,
                            maintenanceCoordinator = null,
                            recoveryCoordinator = restoreRecoveryCoordinator
                        )
                        val res = dummyEngine.restoreFromEncryptedFile(tempBackupFile, passphrase).getOrThrow()
                        val ok = bootstrapDatabaseWithRecovery()
                        if (!ok) {
                            throw BackupException(_recoveryErrorState.value ?: "تعذر إعادة تشغيل قاعدة البيانات بعد الاستعادة")
                        }
                        return@runCatching res
                    } finally {
                        tempBackupFile.delete()
                    }
                } finally {
                    standaloneDb.close()
                }
            }
            tempEngine.restoreFromUri(sourceUri, passphrase).getOrThrow()
        }
    }

    fun clearRecoveryBanner() {
        _recoveryBannerMessage.value = null
    }
}
