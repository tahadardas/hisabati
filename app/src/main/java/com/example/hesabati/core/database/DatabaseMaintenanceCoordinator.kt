package com.example.hesabati.core.database

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates exclusive database maintenance locks across financial writes,
 * WAL-checkpointed backups, atomic restores, and fiscal year closings.
 * Supports safe close -> swap -> reopen lifecycle so restored databases never race with open Room handles.
 */
class DatabaseMaintenanceCoordinator(
    initialDatabase: HesabatiDatabase,
    private val databaseFactory: suspend () -> HesabatiDatabase,
    private val onDatabaseReplaced: ((HesabatiDatabase) -> Unit)? = null
) {
    private val maintenanceMutex = Mutex()

    @Volatile
    private var activeDatabase: HesabatiDatabase = initialDatabase

    fun currentDatabase(): HesabatiDatabase = activeDatabase

    suspend fun <T> withExclusiveMaintenance(block: suspend (HesabatiDatabase) -> T): T {
        return maintenanceMutex.withLock {
            block(activeDatabase)
        }
    }

    /**
     * Closes the active Room database handle safely. Must be called inside [withExclusiveMaintenance].
     */
    fun closeActiveDatabaseLocked() {
        if (activeDatabase.isOpen) {
            runCatching { activeDatabase.checkpointWal() }
            activeDatabase.close()
        }
    }

    /**
     * Reopens a fresh Room database instance after an atomic file/key swap and notifies subscribers.
     * Must be called inside [withExclusiveMaintenance].
     */
    suspend fun reopenDatabaseLocked(): HesabatiDatabase {
        val reopened = databaseFactory()
        activeDatabase = reopened
        onDatabaseReplaced?.invoke(reopened)
        return reopened
    }
}
