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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * V3 FIX 01: Non-blocking asynchronous application startup state machine.
 * Main thread NEVER blocks on runBlocking(Dispatchers.IO) during Application.onCreate().
 */
enum class ApplicationStartupState {
    INITIALIZING,
    RECOVERING,
    OPENING_DATABASE,
    READY,
    READ_ONLY_RECOVERY_REVIEW,
    RECOVERY_REQUIRED
}

class HesabatiApplication : Application() {

    lateinit var securityManager: SecurityManager
        private set

    lateinit var restoreRecoveryCoordinator: RestoreRecoveryCoordinator
        private set

    private val startupMutex = Mutex()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var _database: HesabatiDatabase? = null

    @Volatile
    private var _maintenanceCoordinator: DatabaseMaintenanceCoordinator? = null

    @Volatile
    private var _repository: HesabatiRepository? = null

    @Volatile
    private var _backupEngine: BackupEngine? = null

    private val _startupState = MutableStateFlow(ApplicationStartupState.INITIALIZING)
    val startupState: StateFlow<ApplicationStartupState> = _startupState.asStateFlow()

    val isDatabaseReady: Boolean
        get() = (_startupState.value == ApplicationStartupState.READY ||
            _startupState.value == ApplicationStartupState.READ_ONLY_RECOVERY_REVIEW) &&
            _repository != null && _backupEngine != null

    val isReadOnlyRecoveryReview: Boolean
        get() = _startupState.value == ApplicationStartupState.READ_ONLY_RECOVERY_REVIEW

    fun enterReadOnlyRecoveryReview(reason: String) {
        _recoveryBannerMessage.value = reason
        _startupState.value = ApplicationStartupState.READ_ONLY_RECOVERY_REVIEW
    }

    val database: HesabatiDatabase
        get() = _database ?: throw IllegalStateException("قاعدة البيانات غير جاهزة بعد — الحالة الحالية: ${_startupState.value}")

    val maintenanceCoordinator: DatabaseMaintenanceCoordinator
        get() = _maintenanceCoordinator ?: throw IllegalStateException("منسق الصيانة غير جاهز بعد")

    val repository: HesabatiRepository
        get() {
            if (_startupState.value != ApplicationStartupState.READY) {
                throw IllegalStateException("لا يمكن الوصول إلى المستودع قبل اكتمال تهيئة التطبيق (READY)")
            }
            return _repository ?: throw IllegalStateException("المستودع غير مهيأ")
        }

    val backupEngine: BackupEngine
        get() {
            if (_startupState.value != ApplicationStartupState.READY) {
                throw IllegalStateException("لا يمكن الوصول إلى محرك النسخ الاحتياطي قبل اكتمال التهيئة (READY)")
            }
            return _backupEngine ?: throw IllegalStateException("محرك النسخ الاحتياطي غير مهيأ")
        }

    fun getMaintenanceCoordinatorOrNull(): DatabaseMaintenanceCoordinator? =
        if (_startupState.value == ApplicationStartupState.READY) _maintenanceCoordinator else null

    fun getBackupEngineOrNull(): BackupEngine? =
        if (_startupState.value == ApplicationStartupState.READY) _backupEngine else null

    private val _databaseGeneration = MutableStateFlow(0L)
    val databaseGeneration: StateFlow<Long> = _databaseGeneration.asStateFlow()

    private val _recoveryErrorState = MutableStateFlow<String?>(null)
    val recoveryErrorState: StateFlow<String?> = _recoveryErrorState.asStateFlow()

    private val _recoveryBannerMessage = MutableStateFlow<String?>(null)
    val recoveryBannerMessage: StateFlow<String?> = _recoveryBannerMessage.asStateFlow()

    private fun isRobolectric(): Boolean =
        com.example.BuildConfig.DEBUG && Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    override fun onCreate() {
        super.onCreate()
        securityManager = SecurityManager(this)
        restoreRecoveryCoordinator = RestoreRecoveryCoordinator(this, securityManager)
        val activeRecoveryOpId = restoreRecoveryCoordinator.readJournalOrNull()
            ?.takeIf { it.stage != com.example.hesabati.core.backup.RestoreStage.COMMITTED }
            ?.operationId
        com.example.hesabati.core.backup.SensitiveTemporaryFileManager(this)
            .cleanupStaleFilesOnStartup(activeRecoveryOperationId = activeRecoveryOpId)

        // V3 FIX 01: Launch startup & recovery off Main Thread inside Application CoroutineScope!
        appScope.launch(Dispatchers.IO) {
            bootstrapDatabaseWithRecovery()
        }
    }

    private suspend fun validateCandidateDbFile(
        dbFile: File,
        keyBytes: ByteArray?,
        isPlainTestDb: Boolean
    ) {
        com.example.hesabati.core.backup.RestoreVerificationService.verifyDatabaseFile(
            context = this,
            dbFile = dbFile,
            keyBytes = keyBytes,
            isPlainTestDb = isPlainTestDb,
            runFullAccountingAudit = false
        )
    }

    private suspend fun openDatabaseInternal(): HesabatiDatabase {
        return if (isRobolectric()) {
            HesabatiDatabase.createInMemoryForTest(this)
        } else {
            val dbFile = getDatabasePath(HesabatiDatabase.DB_NAME)
            val dbExists = dbFile.exists() && dbFile.length() > 0L
            // V3 FIX 01: NEVER create an empty DB if original DB exists on disk and key is missing!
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
     * Startup crash-recovery & safe DB initialization serialized by [startupMutex] (V3 FIX 01).
     * Never publishes READY until recovery, DB open, integrity check, AND `ensureInitialized()` succeed!
     */
    suspend fun bootstrapDatabaseWithRecovery(): Boolean = startupMutex.withLock {
        bootstrapDatabaseWithRecoveryInternal()
    }

    private suspend fun bootstrapDatabaseWithRecoveryInternal(): Boolean {
        _startupState.value = ApplicationStartupState.RECOVERING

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
                _database = null
                _repository = null
                _backupEngine = null
                _recoveryErrorState.value = outcome.reasonAr
                _startupState.value = ApplicationStartupState.RECOVERY_REQUIRED
                return false
            }
        }

        _startupState.value = ApplicationStartupState.OPENING_DATABASE
        return try {
            val openedDb = openDatabaseInternal()
            val coordinator = DatabaseMaintenanceCoordinator(
                initialDatabase = openedDb,
                databaseFactory = { openDatabaseInternal() },
                onDatabaseReplaced = { reopenedDb, newGen ->
                    _database = reopenedDb
                    _repository = HesabatiRepository(
                        db = reopenedDb,
                        maintenanceCoordinator = _maintenanceCoordinator!!,
                        expectedGeneration = newGen,
                        isReadOnlyRecoveryReview = { _startupState.value == ApplicationStartupState.READ_ONLY_RECOVERY_REVIEW }
                    )
                    _backupEngine = BackupEngine(
                        context = this,
                        database = reopenedDb,
                        securityManager = securityManager,
                        maintenanceCoordinator = _maintenanceCoordinator,
                        recoveryCoordinator = restoreRecoveryCoordinator,
                        onRecoveryRequired = { reason ->
                            _recoveryErrorState.value = reason
                            _startupState.value = ApplicationStartupState.RECOVERY_REQUIRED
                        }
                    )
                    _recoveryErrorState.value = null
                    _databaseGeneration.value = newGen
                    _startupState.value = ApplicationStartupState.READY
                }
            )
            val initialGen = coordinator.currentGeneration()
            val repo = HesabatiRepository(
                db = openedDb,
                maintenanceCoordinator = coordinator,
                expectedGeneration = initialGen,
                isReadOnlyRecoveryReview = { _startupState.value == ApplicationStartupState.READ_ONLY_RECOVERY_REVIEW }
            )
            val engine = BackupEngine(
                context = this,
                database = openedDb,
                securityManager = securityManager,
                maintenanceCoordinator = coordinator,
                recoveryCoordinator = restoreRecoveryCoordinator,
                onRecoveryRequired = { reason ->
                    _recoveryErrorState.value = reason
                    _startupState.value = ApplicationStartupState.RECOVERY_REQUIRED
                }
            )

            // V3 FIX 01: Ensure seed/reference data (currencies, default fiscal year, categories) BEFORE publishing READY!
            repo.ensureInitialized()

            _database = openedDb
            _maintenanceCoordinator = coordinator
            _repository = repo
            _backupEngine = engine
            _recoveryErrorState.value = null
            _databaseGeneration.value = initialGen
            _startupState.value = ApplicationStartupState.READY

            if (!isRobolectric()) {
                runCatching { BackupEngine.scheduleDailyBackup(this) }
            }
            true
        } catch (e: Exception) {
            _database = null
            _repository = null
            _backupEngine = null
            _recoveryErrorState.value =
                "تعذر فتح قاعدة البيانات بأمان (${e.message ?: "خطأ غير معروف"}). لم يتم إنشاء قاعدة بيانات فارغة لحماية بياناتك — يرجى إعادة المحاولة أو الاستعادة من نسخة احتياطية."
            _startupState.value = ApplicationStartupState.RECOVERY_REQUIRED
            false
        }
    }

    suspend fun retryStartupRecovery(): Boolean = withContext(Dispatchers.IO) {
        bootstrapDatabaseWithRecovery()
    }

    /**
     * V3 FIX 02: Emergency restore from Recovery Error Screen WITHOUT using `createInMemoryForTest()`!
     * Uses `BackupEngine.restoreWithoutActiveDatabaseFromUri()` when no active database is open,
     * then bootstraps and verifies the real live database before publishing READY.
     */
    suspend fun recoverByRestoringBackupUri(sourceUri: Uri, passphrase: String): Result<String> = withContext(Dispatchers.IO) {
        startupMutex.withLock {
            val currentEngine = getBackupEngineOrNull()
            if (currentEngine != null) {
                return@withLock currentEngine.restoreFromUri(sourceUri, passphrase)
            }
            val res = BackupEngine.restoreWithoutActiveDatabaseFromUri(
                context = this@HesabatiApplication,
                securityManager = securityManager,
                recoveryCoordinator = restoreRecoveryCoordinator,
                sourceUri = sourceUri,
                recoveryPassphrase = passphrase
            )
            res.fold(
                onSuccess = { msg ->
                    val ok = bootstrapDatabaseWithRecoveryInternal()
                    if (!ok) {
                        Result.failure(BackupException(_recoveryErrorState.value ?: "تعذر إعادة فتح قاعدة البيانات بعد الاستعادة"))
                    } else {
                        Result.success(msg)
                    }
                },
                onFailure = { Result.failure(it) }
            )
        }
    }

    fun clearRecoveryBanner() {
        _recoveryBannerMessage.value = null
    }
}
