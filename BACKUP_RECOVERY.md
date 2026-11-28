# BACKUP_RECOVERY.md — HESABATI Authenticated Backup & Recovery

## Archive Format (`.hesabati-backup`)
- **Magic Header**: `HSBT` (4 bytes) + Format Version `0x01` (1 byte)
- **Key Derivation**: `PBKDF2WithHmacSHA256`, 100,000 iterations, random 16-byte salt, 256-bit AES key derived from user's device-independent recovery passphrase (minimum 6 characters).
- **Authenticated Encryption**: `AES/GCM/NoPadding` with random 12-byte IV, 128-bit GCM authentication tag, and AAD bound to `HSBT`.
- **Payload**: ZIP containing:
  - `manifest.json` (`app`, `schemaVersion`, `createdAtEpochMs`, `tier`, `dbSizeBytes`, `dbChecksumSha256`)
  - `database/hesabati_encrypted.db` (taken strictly after `PRAGMA wal_checkpoint(TRUNCATE)` for SQLite consistency).

## Restore Safety & Rollback
1. Size cap check (max 250MB), magic header & version check.
2. AES-256-GCM decryption & authentication tag verification (immediately rejects wrong passphrase or any tampered byte).
3. Schema version compatibility check & SHA-256 checksum verification of the database snapshot.
4. Pre-restore rollback copy saved (`pre_restore_rollback.db`), WAL/SHM companions cleaned, staging swap performed with automatic rollback if any I/O error occurs.

## Cloud Export & Retention
- Export to Google Drive or external storage uses Android's zero-permission Storage Access Framework (`ActivityResultContracts.CreateDocument` / `OpenDocument`) — fully compliant with Google Play policies.
- Automatic retention policy keeps latest 7 daily, 4 weekly, and 12 monthly local backups.
