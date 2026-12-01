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
 *
 * V3 Hardening (FIX 05 & FIX 56):
 * - Separates `openCandidateDatabaseLocked()` from `publishVerifiedDatabaseLocked()` so an
 *   unverified candidate DB is NEVER published to Repository/ViewModel.
 * - Exposes generation-aware maintenance locking for `DailyBackupWorker`.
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

    fun isDatabaseClosed(): Boolean = isActiveDatabaseClosed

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
     * Acquires the exclusive maintenance lock and provides both the active database and its
     * current generation token (FIX 56).
     */
    suspend fun <T> withExclusiveMaintenanceAndGeneration(
        block: suspend (db: HesabatiDatabase, generation: Long) -> T
    ): T {
        return maintenanceMutex.withLock {
            if (isActiveDatabaseClosed) {
                throw StaleDatabaseGenerationException(generationCounter.get(), generationCounter.get())
            }
            block(activeDatabase, generationCounter.get())
        }
    }

    /**
     * Acquires the exclusive maintenance lock and validates that the caller's database generation
     * is still current before executing [block]. Used by Repository write paths (FIX 12) and
     * DailyBackupWorker post-export history updates (FIX 56).
     */
    suspend fun <T> withExclusiveMaintenanceForGeneration(
        expectedGeneration: Long,
        expectedDb: HesabatiDatabase? = null,
        block: suspend (HesabatiDatabase) -> T
    ): T {
        return maintenanceMutex.withLock {
            val currentGen = generationCounter.get()
            if (currentGen != expectedGeneration || isActiveDatabaseClosed || (expectedDb != null && activeDatabase !== expectedDb)) {
                throw StaleDatabaseGenerationException(expectedGeneration, currentGen)
            }
            block(activeDatabase)
        }
    }

    /**
     * Closes the active Room database handle safely. Must be called inside [withExclusiveMaintenance].
     */
    fun closeActiveDatabaseLocked(skipCheckpoint: Boolean = false) {
        isActiveDatabaseClosed = true
        if (activeDatabase.isOpen) {
            if (!skipCheckpoint) {
                runCatching { activeDatabase.checkpointWal() }
            }
            activeDatabase.close()
        }
    }

    /**
     * FIX 05: Opens a candidate Room database handle WITHOUT mutating [activeDatabase],
     * incrementing the generation token, or notifying subscribers.
     * Caller MUST verify integrity_check, foreign_key_check, Room schema, core tables,
     * FinancialIntegrityChecker, attachments, and preferences before calling [publishVerifiedDatabaseLocked].
     */
    suspend fun openCandidateDatabaseLocked(): HesabatiDatabase {
        return databaseFactory()
    }

    /**
     * Safely closes an unverified candidate database handle if verification fails.
     */
    fun closeCandidateDatabaseLocked(candidate: HesabatiDatabase?) {
        if (candidate == null) return
        if (candidate === activeDatabase) return
        runCatching {
            if (candidate.isOpen) candidate.close()
        }
    }

    /**
     * FIX 05: Publishes a fully verified candidate database as the new live generation,
     * incrementing the generation counter and rebuilding Repository & ViewModel.
     * Must ONLY be called after all verification checks pass while holding [maintenanceMutex].
     */
    fun publishVerifiedDatabaseLocked(verifiedCandidate: HesabatiDatabase): HesabatiDatabase {
        val newGeneration = generationCounter.incrementAndGet()
        activeDatabase = verifiedCandidate
        isActiveDatabaseClosed = false
        onDatabaseReplaced?.invoke(verifiedCandidate, newGeneration)
        return verifiedCandidate
    }
}
