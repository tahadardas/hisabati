# HESABATI V4 Security Audit (`SECURITY_AUDIT.md`)

## Key Hardening Controls Implemented & Verified
1. **Zero Plaintext Secrets or Unencrypted Staging on Disk**:
   - `BackupCrypto.encryptStream` streams backup ZIP archives directly into AES-256-GCM encrypted `.hesabati-backup` files without writing raw unencrypted ZIPs or SQLCipher keys to disk.
   - Recovery journal (`hesabati_restore_journal.json`) and preferences snapshots live under `context.noBackupFilesDir/recovery/` and are wrapped via Android Keystore (`securityManager.wrapRecoveryKeyMaterial` / `unwrapRecoveryKeyMaterial`).
   - `SensitiveTemporaryFileManager` manages temp files under `noBackupFilesDir/hesabati_temp/` and cleans stale artifacts at startup while preserving active crash-recovery files.
2. **Android Backup & FileProvider Surface**:
   - `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` exclude `recovery/`, `hesabati_temp/`, `datastore/`, `attachments/`, and `hesabati_backups/` from Auto Backup and Device Transfer.
   - `res/xml/file_paths.xml` exposes only `exports/` and `reports/`, removing `attachments/`.
3. **Authentication & Debug Guardrails**:
   - `isRobolectric()` / `isRobolectricTestRuntime()` in `SecurityManager`, `BackupEngine`, and `HesabatiApplication` are strictly gated by `BuildConfig.DEBUG`.
   - `SecurityManager.setBiometricEnabled(enabled = true)` requires verified PIN or `BiometricPrompt` authentication when PIN protection is enabled.
   - PIN entry state in `SecurityLockScreen` uses `remember` (never `rememberSaveable`), preventing PIN leakage into `SavedState`.
4. **Import/Export Injection & Parser Hardening**:
   - `XlsxCsvEngine.sanitizeCsvCell` escapes `=`, `+`, `@`, `-`, `\t`, `\r` formula prefixes while preserving negative numeric decimals (`-123.45`).
   - `XlsxCsvEngine.parseCustomersFromXlsx` uses bounded streaming `XmlPullParser` with DTD/external entities disabled, zip path traversal checks, and `r` cell column alignment.
5. **Static Analysis (`:app:lintDebug`)**:
   - Passed with `0` Errors (`85` Warnings).
