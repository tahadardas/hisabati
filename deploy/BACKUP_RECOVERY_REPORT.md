# HESABATI V4 Backup & Recovery Report (`BACKUP_RECOVERY_REPORT.md`)

## Hardened Backup & Restore Architecture
1. **Streaming Encrypted Container (`BackupEngine` + `BackupCrypto.encryptStream`)**:
   - Backups stream ZIP entries directly into AES-256-GCM encrypted `.hesabati-backup` containers (`Format v3`), eliminating unencrypted temporary ZIPs and plaintext SQLCipher keys on disk.
2. **Unified Pre-Swap Verification (`RestoreVerificationService`)**:
   - Verifies DB file readability, WAL checkpoint cleanliness, `PRAGMA integrity_check == "ok"`, `PRAGMA foreign_key_check`, attachment SHA-256 & path containment, and `FinancialIntegrityChecker.runFullAuditLocked`.
3. **Atomic Swap, Crash Recovery & Rollback (`RestoreRecoveryCoordinator`)**:
   - Recovery journal (`noBackupFilesDir/recovery/hesabati_restore_journal.json`) and Keystore-encrypted preferences snapshots (`wrapRecoveryKeyMaterial` / `unwrapRecoveryKeyMaterial`) survive process death.
   - `RestoreStage.COMMITTED` is persisted before `publishVerifiedDatabaseLocked`.
   - Emergency restore backs up and restores companion `-wal`, `-shm`, and `-journal` files.
   - `HesabatiApplication.recoverByRestoringBackupUri` is serialized under `startupMutex` to prevent concurrent restore/startup races.
   - `READ_ONLY_RECOVERY_REVIEW` blocks financial writes in `HesabatiRepository.runAtomicWrite` while allowing integrity conflict resolution and backup/restore actions.

## Verification Evidence
- `HesabatiSurgicalMaintenanceV2Test > Group F`: Verified Format v3 backup, wrong passphrase rejection, GCM tamper detection, failure injection rollback (`AFTER_DB_SWAP_BEFORE_KEY_SWAP`, `AFTER_KEY_SWAP_BEFORE_VERIFY`, `DURING_VERIFY_OPEN`), simulated crash recovery rollback, and end-to-end restore.
- `HesabatiV4HardeningValidationTest > backupRestore_rejectsTamperedFile_wrongPassphrase_andZipPathTraversal`: Verified clean `hesabati_temp`, wrong passphrase/tampered/path-traversal rejection.
- `HesabatiRepositoryRobolectricTest > Fiscal Year Closing...`: Verified pre-closing backup creation and verification.
