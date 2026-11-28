# AGENTS.md — HESABATI (حساباتي) Engineering Guide

## Project Identity
- **App Name**: حساباتي | HESABATI
- **Tagline**: أموالك تحت سيطرتك.
- **Platform**: Native Android (Kotlin + Jetpack Compose + Material 3, Full Arabic RTL)
- **Architecture**: 100% Offline-First, zero backend, zero Firebase, zero external AI/LLM APIs, zero ads/analytics, zero voice input.

## Non-Negotiable Engineering Invariants
1. **Money Representation**: `BigDecimal` exclusively in Kotlin; canonical normalized `TEXT` in Room/SQLite. Never `Float`, `Double`, or SQLite `REAL`.
2. **True Double-Entry Ledger**: Every financial movement posts a balanced `JournalEntryEntity` + `JournalLineEntity` list inside `db.withTransaction` with `sum(debit) == sum(credit)` and unique `idempotencyKey`.
3. **Immutability**: Posted journal entries are never deleted or mutated. Corrections happen exclusively via `PostingCommand.Reversal`.
4. **Hybrid Wallet Separation**: Physical wallet totals are always derived from `sum(ownerSlices)` across `OWNER_PERSONAL` and each independent `CompanyEntity.ownerId`.
5. **Strict Report Isolation**: Company daily reports (WhatsApp/PDF/Excel) never include personal finances or other companies' transactions.
6. **Encryption & Security**: Local Room database encrypted via SQLCipher (`net.zetetic:sqlcipher-android`) with Android Keystore AES-256-GCM key wrapping; backups use PBKDF2WithHmacSHA256 + AES-256-GCM (`.hesabati-backup`) + SHA-256 checksum manifest.

## Build & Test Commands
- Compile: `gradle :app:compileDebugKotlin`
- Run Unit & Robolectric Tests: `gradle :app:testDebugUnitTest`
- Build Debug APK: `gradle :app:assembleDebug`
