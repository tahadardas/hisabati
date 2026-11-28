package com.example.hesabati.core.database

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * Thrown when a stale repository or coroutine bound to a pre-restore database generation
 * attempts to execute a write after the database has been closed and replaced.
 */
class StaleDatabaseGenerationException(
    val expectedGeneration: Long,
    val activeGeneration: Long
) : IllegalStateException(
    "تم استبدال قاعدة البيانات بجيل أحدث ($activeGeneration مقابل $expectedGeneration) — يرجى إعادة المحاولة من الواجهة المحدثة"
)

/**
 * Coordinates exclusive database maintenance locks across financial writes,
 * WAL-checkpointed backups, atomic restores, fiscal year closings, and integrity audits.
 * Tracks an atomic generation token so any stale repository handle from before a restore
 * fails fast instead of touching a closed or replaced Room instance.
 */
class DatabaseMaintenanceCoordinator(
    initialDatabase: HesabatiDatabase,
    private val databaseFactory: suspend () -> HesabatiDatabase,
    private val onDatabaseReplaced: ((HesabatiDatabase, Long) -> Unit)? = null
) {
    private val maintenanceMutex = Mutex()
    private val generationCounter = AtomicLong(1L)

    @Volatile
    private var activeDatabase: HesabatiDatabase = initialDatabase

    @Volatile
    private var isActiveDatabaseClosed: Boolean = false

    fun currentDatabase(): HesabatiDatabase = activeDatabase

    fun currentGeneration(): Long = generationCounter.get()

    /**
     * Verifies inside the maintenance lock that the caller's generation and DB handle are still current.
     * Note: Room opens SQLite lazily on the first query, so RoomDatabase.isOpen is false on a freshly
     * constructed instance before its first query; we therefore track explicit closure via [isActiveDatabaseClosed].
     */
    fun verifyGenerationLocked(expectedGeneration: Long, expectedDb: HesabatiDatabase) {
        val currentGen = generationCounter.get()
        if (currentGen != expectedGeneration || activeDatabase !== expectedDb || isActiveDatabaseClosed) {
            throw StaleDatabaseGenerationException(expectedGeneration, currentGen)
        }
    }

    suspend fun <T> withExclusiveMaintenance(block: suspend (HesabatiDatabase) -> T): T {
        return maintenanceMutex.withLock {
            block(activeDatabase)
        }
    }

    /**
     * Acquires the exclusive maintenance lock and validates that the caller's database generation
     * is still current before executing [block]. Used by Repository write paths (FIX 12).
     */
    suspend fun <T> withExclusiveMaintenanceForGeneration(
        expectedGeneration: Long,
        expectedDb: HesabatiDatabase,
        block: suspend (HesabatiDatabase) -> T
    ): T {
        return maintenanceMutex.withLock {
            verifyGenerationLocked(expectedGeneration, expectedDb)
            block(activeDatabase)
        }
    }

    /**
     * Closes the active Room database handle safely. Must be called inside [withExclusiveMaintenance].
     */
    fun closeActiveDatabaseLocked() {
        isActiveDatabaseClosed = true
        if (activeDatabase.isOpen) {
            runCatching { activeDatabase.checkpointWal() }
            activeDatabase.close()
        }
    }

    /**
     * Reopens a fresh Room database instance after an atomic file/key swap, increments the
     * generation token, and notifies subscribers to rebuild Repository & ViewModel cleanly.
     * Must be called inside [withExclusiveMaintenance].
     */
    suspend fun reopenDatabaseLocked(): HesabatiDatabase {
        val reopened = databaseFactory()
        val newGeneration = generationCounter.incrementAndGet()
        activeDatabase = reopened
        isActiveDatabaseClosed = false
        onDatabaseReplaced?.invoke(reopened, newGeneration)
        return reopened
    }
}

