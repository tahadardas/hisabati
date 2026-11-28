# HESABATI (حساباتي) — Final Surgical Maintenance V2 Repair Report

- **Project**: HESABATI (`حساباتي`) — Native Android Offline-First Accounting App
- **Application ID**: `com.aistudio.hesabati.krmqvx` (unchanged)
- **Namespace**: `com.example` (unchanged)
- **Database Schema Version**: `4` (exported at `app/schemas/com.example.hesabati.core.database.HesabatiDatabase/4.json`)
- **Backup Container Format Version**: `3` (streaming PBKDF2WithHmacSHA256 + AES-256-GCM; backward compatible with V1/V2 decryption)
- **Build Result**: `gradle :app:assembleDebug --console=plain --no-configuration-cache` — `BUILD SUCCESSFUL`
- **Test Result**: `gradle :app:testDebugUnitTest --console=plain --no-configuration-cache` — `37/37 PASSED (0 failed, 0 skipped)`

---

## Executive Summary of Fixes (FIX 01 – FIX 50)

### Phase 01 — Compilation Blockers (FIX 01 – FIX 05)
- **FIX 01**: Added `referenceId: String? = null` and composite index `(allocationKind, referenceId)` to `TransactionAllocationEntity` (`core/database/EntitiesCore.kt`) and Room schema V4 / `MIGRATION_3_4`.
- **FIX 02**: Fixed `FinancialIntegrityChecker` references in `data/ClosingService.kt` (`IntegritySeverity.CRITICAL`, `firstIssue.category`, `firstIssue.descriptionAr`).
- **FIX 03**: Restored exact `saleProceeds` aggregation (`disposals.fold(BigDecimal.ZERO) { acc, d -> acc.add(d.saleProceeds) }`) and stored result payload replay in `HesabatiRepository.postGoldSale()` so post-reversal idempotent replays never return empty results.
- **FIX 04**: Added centralized `LedgerPostingService.requireResultEntityId()` and `LedgerPostingService.requireResultTransactionId()` and replaced all unsafe nullable fallbacks (`op.transactionId ?: op.resultEntityId`, `!!`, `orEmpty()`) across `HesabatiRepository.kt`.
- **FIX 05**: Fixed `LedgerPostingService.getAccountBalance()` to evaluate `role.accountType.normalBalance == NormalBalance.DEBIT`.

### Phase 02 — Database Migration Repair (FIX 06 – FIX 08)
- **FIX 06**: Removed destructive `_MIGDUP_` `transactionId` mutation from `HesabatiDatabase.kt`. Legacy duplicates in `gold_lots`, `debt_payments`, and `debts` are preserved intact, logged into `integrity_conflicts`, and future duplicates are blocked by SQLite `BEFORE INSERT` / `BEFORE UPDATE` triggers.
- **FIX 07**: Upgraded `SCHEMA_VERSION` to `4`, implemented `MIGRATION_3_4` alongside hardened `MIGRATION_1_2` and `MIGRATION_2_3`, added `IntegrityConflictEntity` and `CustodySourceWalletAllocationEntity`, added reversal tracking fields (`isReversed`, `reversedAtEpochMs`, `reversalReason`), and exported Room Schema V4 JSON.
- **FIX 08**: Replaced proportional/gross-weight-assuming legacy gold migration with `BigDecimal`-exact backfill from original acquisition cost minus active (non-reversed) `gold_disposals`, flagging ambiguous non-gold/stone weight lots and cost mismatches in `integrity_conflicts`.

### Phase 03 — Crash-Safe Backup & Restore (FIX 09 – FIX 15)
- **FIX 09**: Implemented `core/backup/RestoreRecoveryCoordinator.kt` with a durable 8-stage state machine (`PREPARED`, `OLD_DATABASE_SAVED`, `OLD_KEY_SAVED`, `DATABASE_SWAPPED`, `KEY_SWAPPED`, `VERIFYING`, `COMMITTED`, `ROLLING_BACK`), atomic journal writes, Keystore-wrapped key references (no raw SQLCipher keys in JSON), and `recoverInterruptedRestore()` invoked in `HesabatiApplication.onCreate()` before Room initialization.
- **FIX 10**: Replaced direct `stagingFile.copyTo(liveDbFile)` with same-filesystem staging, WAL checkpoint + full close, atomic `Files.move`/`renameTo` swap with `fsync`, and rollback preservation until post-open verification reaches `COMMITTED`.
- **FIX 11**: Hardened failed restore rollback inside `NonCancellable` critical swap/rollback sections: closes tentative DB, restores rollback DB + previous key, verifies integrity + core table reads, rebuilds repository, and transitions to explicit `RecoveryRequired` state if rollback fails.
- **FIX 12**: Added monotonic `generation` token to `DatabaseMaintenanceCoordinator` and bound `HesabatiRepository` to its creation generation; `runAtomicWrite` rejects stale-generation repositories with `StaleDatabaseGenerationException` and `MainActivity` recreates `ViewModel` on DB generation increments.
- **FIX 13**: Unified `DatabaseMaintenanceCoordinator` under a single non-reentrant `Mutex` with explicit `Locked` internal entry points (`createLocalBackupLocked`, `runFullAuditLocked`, etc.) to prevent nested mutex deadlocks across writes, backup, restore, closing, and integrity audits.
- **FIX 14**: Rewrote `BackupEngine` container creation and extraction using streaming I/O (`BufferedInputStream`, `BufferedOutputStream`, `ZipOutputStream`, streaming AES-256-GCM encryption/decryption with authentication tag verification prior to swap and enforced size caps on both backup and restore).
- **FIX 15**: Expanded Format v3 encrypted container to include DB, DB key, financial preferences, evaluation currency, legal identity, app-managed attachments/debt documents, and manifest with unavailable external `content://` URI reporting, while strictly excluding device Android Keystore keys, biometric credentials, and raw local auth secrets.

### Phase 04 — Automatic Backup & Google Drive / SAF (FIX 16 – FIX 18)
- **FIX 16**: Migrated automatic external backup destination to SAF `OpenDocumentTree` with persistable URI permissions and collision-free unique filenames (`hesabati_daily_YYYY-MM-DD_<uniqueId>.hesabati-backup`), displaying honest provider-limitation messaging when a cloud provider rejects persistent directory selection.
- **FIX 17**: Separated local backup and cloud export statuses (`LOCAL_SUCCESS`, `CLOUD_PENDING`, `CLOUD_FAILED`, `CLOUD_EXPORTED`) in `DailyBackupWorker.doWork()`, retrying pending cloud exports using the existing local artifact and `BackupHistory` record without duplicating local backups, verifying provider writes, and flagging revoked URI permissions.
- **FIX 18**: Hardened 7 Daily / 4 Weekly / 12 Monthly retention policy with multi-tag single-file retention while strictly protecting manual backups, pre-year-closing backups, pending cloud exports, and the last known-good backup.

### Phase 05 — Complete Idempotency (FIX 19 – FIX 21)
- **FIX 19**: Added `OperationRequestIdentity(idempotencyKey, operationDateEpochMs)` persisted across retry cycles and drafts in all transaction/company/debt/personal/gold UI entry paths.
- **FIX 20**: Replaced ad-hoc string concatenation fingerprinting with canonical `kotlinx.serialization` + normalized `BigDecimal` plain strings + null-vs-empty distinction + SHA-256 in `LedgerPostingService.buildRequestFingerprint()`, covering all financial fields across expenses, debts, FX, gold, and settlements.
- **FIX 21**: Removed silent `if (existing != null) return existing` fallback inside `commitJournalAtomic()`; duplicate keys reaching the journal commit layer without passing operation-level idempotency throw `DuplicateOperationException` and roll back the transaction.

### Phase 06 — Wallet Funding Allocation (FIX 22)
- **FIX 22**: Added `CustodySourceWalletAllocationEntity` with unique composite index `(sourceType, sourceRecordId, walletId, currencyCode)`, tracking exact wallet-level custody allocations across advances, collections, wallet transfers, expenses, handovers, refunds, and reversals, eliminating cross-wallet fallback guessing.

### Phase 07 — Intercompany Financing (FIX 23 – FIX 25)
- **FIX 23**: Eliminated silent allocation skips in `settleIntercompanyFinancing()`; enforces exact equality across settlement amount, debtor custody reduction, creditor custody restoration, receivable reduction, and payable reduction, and blocks changing `creditorSourceType` during normal settlement.
- **FIX 24**: Added `reverseIntercompanyApproval()` and non-posting personal expense approval reversal with dependency checks, idempotency, and zero phantom journal entries; preserved original approval history.
- **FIX 25**: Blocked `OTHER_COMPANY_EXCEPTION` splits from bypassing `IntercompanyFinancingEntity` via `settleCompanyExpenseSplit()`, routing each approval type through a single centralized path.

### Phase 08 — Reversal Engine Repair (FIX 26 – FIX 29)
- **FIX 26**: Removed `cleanOperationalMirrors` bypass parameter from public `reverseTransaction()` so every public reversal atomically reverts journal lines, operational mirrors, custody allocations, cash balances, and savings coverage.
- **FIX 27**: Added strict custody-allocation verification on `SALARY` / `BONUS` reversals funded from company custody; incomplete or missing legacy custody allocations abort the reversal and durably log `MISSING_SALARY_CUSTODY_ALLOCATION` in `integrity_conflicts`.
- **FIX 28**: Replaced `@Insert(onConflict = OnConflictStrategy.REPLACE)` on `SettlementEntity` with `ABORT` + `@Update fun updateSettlement(...)`, preserving historical `SettlementItemEntity` records on reversal without triggering SQLite `CASCADE` deletion.
- **FIX 29**: Added post-reversal validation inside the atomic transaction verifying non-negative cash per `(Wallet, Owner, Currency, FundingSourceType)`, non-negative operational allocations, and full personal savings coverage (reporting the exact release amount needed instead of auto-releasing savings).

### Phase 09 — Fiscal & Daily Closing (FIX 30 – FIX 34)
- **FIX 30**: Replaced silent `coerceIn(...)` approval date clamping with strict `postingService.requireOpenFiscalYear(approvalDateEpochMs)` rejection when outside an open fiscal year.
- **FIX 31**: Centralized posting-date and daily-closing enforcement inside `commitJournalAtomic()` across all owners referenced in `draft.lines` (mapping every company owner ID to its `companyId`, checking both `ALL` and every affected company's closed days).
- **FIX 32**: Implemented atomic `closeFiscalYearWithBackup(fiscalYearId, recoveryPassphrase)` under the single Maintenance Lock: runs integrity audit, creates & decrypt/checksum/DB-open verifies a pre-closing backup via `createLocalBackupLocked`, then commits closing journal + FY close + next FY open inside one Room transaction.
- **FIX 33**: Fixed `ClosingService` functional-currency year closing to reverse temporary accounts by exact historical `(Owner, AccountRole, OriginalCurrency, FunctionalCurrency)` amounts into `RETAINED_EARNINGS` without revaluing historical entries at today's FX rate.
- **FIX 34**: Computed `openingSummary`, `closingSummary`, and as-of `pendingCount` server-side inside `ClosingService` from actual DB state, prevented overwriting finalized daily closings, and disabled standard-UI reopening of closed days.

### Phase 10 — Multi-Currency Repair (FIX 35 – FIX 38)
- **FIX 35**: Propagated `asOfEpochMs` through `resolveFunctionalAmountOrNull` and `ExchangeRateResolver.resolveRate` for FX exchanges, FX commissions, gold sales, and historical reports so future manual FX rates never retroactively affect historical postings.
- **FIX 36**: Replaced hardcoded `setScale(2, ...)` with per-currency `decimalPlaces` precision (supporting 0, 2, 3+ decimals) using high-precision intermediate `MathContext` (`DECIMAL128`) and final currency-scale rounding without synthetic `0.01` adjustments.
- **FIX 37**: Validated and recorded provenance for manual `functionalValue` overrides (positive check, functional currency, derived rate, manual flag, operation date) and separated UI display evaluation currency from stored historical functional values.
- **FIX 38**: Resolved `companyId` from `ownerId` on company-owned FX requests, enforced company daily closing checks, and explicitly blocked company custody FX when source-currency custody allocation lineage cannot be updated consistently, preserving personal FX fully.

### Phase 11 — Gold & Debt Consistency (FIX 39 – FIX 40)
- **FIX 39**: Eliminated multi-lot gold sale rounding drift by computing total converted cost once and assigning the residual to the final lot allocation so `SUM(allocatedProceeds) == saleProceeds`, `SUM(convertedCost) == journalGoldCost`, and `SUM(realizedPL) == journalRealizedPL`.
- **FIX 40**: Derived personal receivables/liabilities in Net Worth (`HesabatiViewModel`) directly from posted ledger accounts (`LOAN_RECEIVABLE`, `DEBT_PAYABLE`, `PERSONAL_RECEIVABLE_FROM_COMPANY`) without double-counting `DebtEntity` mirrors or silently dropping legacy company-tagged personal debts.

### Phase 12 — Financial Integrity Checker (FIX 41 – FIX 46)
- **FIX 41**: Executed `FinancialIntegrityChecker.runFullAudit()` inside a single consistent Room transaction coordinated with `DatabaseMaintenanceCoordinator`, with a `runFullAuditLocked()` path for calls already holding the Maintenance Lock.
- **FIX 42**: Expanded negative-cash detection to `(Wallet, Owner, Currency, FundingSourceType)` across both `SHARED` and `EXCLUSIVE` wallets, catching hidden source-level overdrafts even when total owner balance is positive.
- **FIX 43**: Removed the `BigDecimal("0.05")` tolerance in gold audit reconciliation and verified exact currency-scale equality across gold ledger balance, remaining book cost, weights, active disposal allocations, and non-closing realized P&L.
- **FIX 44**: Added complete `DEBT_PAYABLE` ledger reconciliation alongside `LOAN_RECEIVABLE`, verifying `transactionId` / `debtId` referential integrity, active payment sums, non-negative remaining amounts, and reversed-debt exclusion.
- **FIX 45**: Added full custody mirror reconciliation per `(Company, Owner, Currency, FundingSourceType, Wallet, SourceRecord)`, intercompany & settlement allocation verification, `OperationExecutionEntity` result/journal integrity checks, and legacy `_MIGDUP_` / `integrity_conflicts` surfacing.
- **FIX 46**: Introduced explicit 4-state `IntegrityStatus` (`HEALTHY`, `HEALTHY_WITH_WARNINGS`, `CRITICAL_ERRORS`, `INCOMPLETE_AUDIT`), dynamically counted executed checks, blocked FY closing on `CRITICAL_ERRORS` / `INCOMPLETE_AUDIT`, and kept the checker strictly read-only.

### Phase 13 — Final UI & Performance Hardening (FIX 47 – FIX 50)
- **FIX 47**: Added a synchronous single-flight operation guard in `HesabatiViewModel.runSafely()` keyed by submission/operation key before coroutine launch, with `finally` release and `CancellationException` propagation.
- **FIX 48**: Hardened UI save lifecycle across `TransactionsAndEntryScreens`, `CompaniesScreen`, `DebtManagementSection`, `PersonalFinanceScreen`, and `MoreAndToolsScreen` (disabling buttons while saving, preserving form inputs and `OperationRequestIdentity` on failure, resetting cleanly on success).
- **FIX 49**: Preserved active-only `getProjectSpendByCurrency()` and guarded `upsertSavingGoal()` so direct metadata edits cannot bypass `allocateToSavingGoal()` / `releaseFromSavingGoal()` or allocate uncovered personal cash.
- **FIX 50**: Preserved targeted `BigDecimal` SQLite queries in `LedgerPostingService` (no `loadAllDraftLines` regression, no SQLite `REAL`), added `distinctUntilChanged()` / stable lifecycle-aware Flow collection in UI observation.

---

## Additional Production Bugs Discovered & Fixed During Phase 16 Regression Testing

1. **Lazy Room Open Generation Bug (`DatabaseMaintenanceCoordinator.kt`)**: Room opens its underlying SQLite handle lazily, so `activeDatabase.isOpen` is `false` prior to the first query. Replaced `!activeDatabase.isOpen` with an explicit `@Volatile private var isActiveDatabaseClosed: Boolean = false` flag so cold-start writes on Generation 1 are not falsely rejected as stale.
2. **Rolled-Back Conflict Persistence (`ReversalRollbackService.kt` & `HesabatiRepository.kt`)**: Inserting `IntegrityConflictEntity` (`MISSING_SALARY_CUSTODY_ALLOCATION`) inside `db.withTransaction` and throwing `AccountingException` caused Room to roll back the conflict row along with the financial reversal. Added internal `IntegrityConflictBlockingException` caught in `runAtomicWrite` outside `withTransaction` to durably persist the conflict before throwing `AccountingException`.
3. **Audit Alignment for Shared Wallets & Post-FY-Closing Gold P&L (`FinancialIntegrityChecker.kt`)**:
   - Aligned Check 7 owner validation with `WalletDescriptor.permitsOwner(key.ownerId)` while auditing negative cash at `(Wallet, Owner, Currency, FundingSourceType)` across all `SHARED` and `EXCLUSIVE` wallets.
   - Excluded `isClosingEntry = true` journal lines when comparing cumulative `gold_disposals.realizedProfitLoss` against nominal `GOLD_REALIZED_GAIN` / `GOLD_REALIZED_LOSS` balances so post-FY-closing audits remain accurately `HEALTHY`.
4. **Attachment Column Name in Backup & Restore (`BackupEngine.kt`)**: Fixed `collectAttachmentsForBackup` and `restoreAndRebindAttachments` querying `company_expenses.receiptUri` (non-existent column) to query and rebind `attachmentUri` across all 5 attachment-bearing tables (`financial_transactions`, `advances`, `collections`, `company_expenses`, `gold_lots`).
