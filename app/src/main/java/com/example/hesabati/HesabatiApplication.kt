package com.example.hesabati

import android.app.Application
import com.example.hesabati.core.backup.BackupEngine
import com.example.hesabati.core.database.HesabatiDatabase
import com.example.hesabati.core.security.SecurityManager
import com.example.hesabati.data.HesabatiRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class HesabatiApplication : Application() {

    lateinit var securityManager: SecurityManager
        private set

    lateinit var database: HesabatiDatabase
        private set

    lateinit var repository: HesabatiRepository
        private set

    lateinit var backupEngine: BackupEngine
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        securityManager = SecurityManager(this)
        val isRobolectric = android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        database = if (isRobolectric) {
            HesabatiDatabase.createInMemoryForTest(this)
        } else {
            val passphrase = runBlocking(Dispatchers.IO) {
                securityManager.getOrCreateDatabasePassphrase()
            }
            HesabatiDatabase.createEncrypted(this, passphrase)
        }
        repository = HesabatiRepository(database)
        backupEngine = BackupEngine(this, database)

        if (!isRobolectric) {
            appScope.launch {
                repository.ensureInitialized()
            }
            runCatching { BackupEngine.scheduleDailyBackup(this) }
        }
    }
}
