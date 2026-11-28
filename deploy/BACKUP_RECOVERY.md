# HESABATI (حساباتي) — Backup, Restore & Crash-Safe Recovery Architecture

- **Container Format Version**: `3` (streaming PBKDF2WithHmacSHA256 + AES-256-GCM; backward compatible with V1 and V2 decryption)
- **Key Wrapping**: Android Keystore AES-256-GCM (`SecurityManager`) — raw SQLCipher passphrases are never persisted in plaintext JSON.
- **Concurrency Coordination**: Single non-reentrant `DatabaseMaintenanceCoordinator` Mutex with monotonic `generation` tokens.

---

## 1. Streaming Encrypted Backup Container (Format v3 — FIX 14 & FIX 15)

### Included in Encrypted Archive
1. Checkpointed SQLCipher financial database (`hesabati.db`)
2. Wrapped database key entry inside the encrypted container (never written unencrypted to shared storage)
3. Financial preferences & evaluation currency configuration
4. Legal identity metadata
5. Application-managed attachments and debt documents across all 5 attachment-bearing tables (`financial_transactions`, `advances`, `collections`, `company_expenses`, `gold_lots`), rebound to restored local paths on restore
6. `manifest.json` containing container format version, schema version, SHA-256 checksums, creation timestamp, and an explicit list of any unexportable external `content://` URIs (so partial attachment coverage is reported honestly)

### Explicitly Excluded
- Device-bound Android Keystore keys
- Biometric enrollment / hardware credentials
- Raw local PIN / authentication secrets

### Streaming I/O & Size Limits
- Backup creation streams ZIP entries through `BufferedOutputStream` → `ZipOutputStream` → authenticated AES-256-GCM streaming cipher directly to disk (avoiding loading the full DB, ZIP, and ciphertext simultaneously into JVM heap).
- Restore decrypts and authenticates the full AES-GCM tag and verifies SHA-256 checksums **before** staging or opening the database.
- Maximum archive/entry size caps are enforced on **both** backup creation and restore extraction; temporary files are securely deleted on both success and failure.

---

## 2. Crash-Safe Restore State Machine (`RestoreRecoveryCoordinator` — FIX 09, FIX 10, FIX 11)

Persistent journal file (written via atomic temp-file + `fsync` + atomic rename inside app-private storage) tracks:
`operationId`, `stage`, `liveDatabasePath`, `stagingDatabasePath`, `rollbackDatabasePath`, `wrappedPreviousKeyReference`, `wrappedNewKeyReference`, `databaseChecksum`, `createdAtEpochMs`.

### Stages
1. `PREPARED` — Staging database validated on same filesystem; journal written atomically.
2. `OLD_DATABASE_SAVED` — Live Room instance closed, WAL checkpointed, previous DB moved/copied safely to rollback path and `fsync`ed.
3. `OLD_KEY_SAVED` — Previous and new SQLCipher keys persisted as Keystore-wrapped references (zero raw keys in JSON).
4. `DATABASE_SWAPPED` — Staging DB atomically moved into live DB path (replacing prior `copyTo` overwrite).
5. `KEY_SWAPPED` — Active SQLCipher key updated to the new wrapped key.
6. `VERIFYING` — Reopened DB passes SQLite `PRAGMA integrity_check`, schema compatibility check, and core table read checks.
7. `COMMITTED` — Only after verification succeeds are rollback artifacts cleaned up and the journal finalized.
8. `ROLLING_BACK` — Entered on any failure inside `NonCancellable` critical section: closes tentative DB, restores rollback DB and previous key, verifies restored previous DB integrity + reads, rebuilds repository. If rollback itself fails, preserves journal & rollback DB and enters explicit `RecoveryRequired` mode (never shows false success or creates an empty DB).

### Startup Crash Recovery (`HesabatiApplication.onCreate`)
- `RestoreRecoveryCoordinator.recoverInterruptedRestore()` runs **before** Room initialization and **before** automatic key generation.
- If an incomplete journal exists:
  - Interrupted at `DATABASE_SWAPPED` (after file swap, before key swap): deterministically rolls back or completes with verified key-file alignment.
  - Interrupted at `KEY_SWAPPED` / `VERIFYING`: verifies live DB with the new key and completes to `COMMITTED`, or executes full rollback to previous DB + previous key.
  - Unrecoverable state blocks financial operations and displays the dedicated `RecoveryErrorScreen` instead of silently spawning an empty database.

---

## 3. Stale Repository Generation & Deadlock Prevention (FIX 12 & FIX 13)

- `DatabaseMaintenanceCoordinator` increments its monotonic `generation` counter whenever the live Room instance is closed/reopened during restore.
- Every `HesabatiRepository` captures its bound `databaseGeneration` at creation.
- Inside `runAtomicWrite()`, after acquiring the exclusive Maintenance Mutex, the repository validates `expectedGeneration == activeGeneration` and object identity of the live DB; stale queued writes fail cleanly with `StaleDatabaseGenerationException`.
- `MainActivity` observes generation changes and recreates the `HesabatiViewModel` cleanly (cancelling old coroutines/observers).
- All nested maintenance callers (e.g., `closeFiscalYearWithBackup` calling `createLocalBackupLocked` and `runFullAuditLocked`) invoke internal `*Locked` methods so the single `Mutex` can never deadlock.

---

## 4. Automatic Backup, SAF / Google Drive Export & Retention (FIX 16, FIX 17, FIX 18)

- **SAF Destination**: Uses `OpenDocumentTree` with persistable read/write URI permissions and creates a unique file per backup (`hesabati_daily_YYYY-MM-DD_<uniqueId>.hesabati-backup`). If a provider (such as certain Android Google Drive SAF providers) does not support persistent directory creation, local automatic backups continue and the UI states honestly that automatic cloud sync is unavailable for that provider while manual encrypted export remains available.
- **Export State & Retry**: `DailyBackupWorker` tracks `LOCAL_SUCCESS`, `CLOUD_PENDING`, `CLOUD_FAILED`, and `CLOUD_EXPORTED` independently, retrying failed external exports using the existing local backup file and original `BackupHistory` record without duplicating local backups. Revoked URI permissions are surfaced as requiring destination re-selection.
- **7 / 4 / 12 Retention Policy**: Retains 7 Daily, 4 Weekly, and 12 Monthly backups using multi-label retention on single physical files, while never deleting manual backups, pre-year-closing backups, backups pending cloud export, or the last known-good backup.

---

## 5. Verification Boundary (Robolectric vs Real Physical Device)

- **Verified via Robolectric (`HesabatiSurgicalMaintenanceV2Test` Group F)**:
  - Format v3 encrypted backup creation & full restore round-trip (including attachment handling & preferences).
  - Wrong passphrase rejection and tampered ciphertext rejection (AES-GCM auth tag verification).
  - Failure-injected restore rollback preserving prior financial records.
  - Crash recovery simulation after `DATABASE_SWAPPED` (before key swap) and after `KEY_SWAPPED`.
  - Stale repository generation rejection (`StaleDatabaseGenerationException`).
  - 7/4/12 retention policy protecting manual, pre-closing, and cloud-pending backups.
- **Requires Physical Android Device Verification**:
  - Hardware-backed Android Keystore (`StrongBox` / TEE) key wrapping across process kill & reboot.
  - Native SQLCipher (`libsqlcipher.so`) cross-device backup/restore between two physical Android handsets.
  - Physical Google Drive / OEM SAF `OpenDocumentTree` provider compatibility and WorkManager background scheduling under Doze mode.
  - Real `BiometricPrompt` hardware authentication exclusion verification after cross-device restore.
