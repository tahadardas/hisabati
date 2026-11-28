package com.example.hesabati

import android.app.Application
import com.example.hesabati.core.backup.BackupEngine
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

class HesabatiApplication : Application() {

    lateinit var securityManager: SecurityManager
        private set

    @Volatile
    lateinit var database: HesabatiDatabase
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

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        securityManager = SecurityManager(this)
        val isRobolectric = android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

        suspend fun openDatabase(): HesabatiDatabase {
            return if (isRobolectric) {
                HesabatiDatabase.createInMemoryForTest(this)
            } else {
                val passphrase = securityManager.getOrCreateDatabasePassphrase()
                HesabatiDatabase.createEncrypted(this, passphrase)
            }
        }

        database = runBlocking(Dispatchers.IO) { openDatabase() }
        maintenanceCoordinator = DatabaseMaintenanceCoordinator(
            initialDatabase = database,
            databaseFactory = { openDatabase() },
            onDatabaseReplaced = { reopenedDb ->
                database = reopenedDb
                repository = HesabatiRepository(reopenedDb, maintenanceCoordinator)
                backupEngine = BackupEngine(this, reopenedDb, securityManager, maintenanceCoordinator)
                _databaseGeneration.value = _databaseGeneration.value + 1L
            }
        )
        repository = HesabatiRepository(database, maintenanceCoordinator)
        backupEngine = BackupEngine(this, database, securityManager, maintenanceCoordinator)

        if (!isRobolectric) {
            appScope.launch {
                repository.ensureInitialized()
            }
            runCatching { BackupEngine.scheduleDailyBackup(this) }
        }
    }
}
