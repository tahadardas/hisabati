# HESABATI V4 — Comprehensive Repair Report (`V4_REPAIR_REPORT.md`)

- **Repository**: `https://github.com/tahadardas/hisabati.git` (`main`)
- **Base Commit**: `09415f7d60da58004ab607e04074e5e8c86ee63e`
- **Database Version**: `5` -> `6` (`HesabatiDatabase.SCHEMA_VERSION = 6`)
- **Validation Summary**: `47/47` JVM/Robolectric unit tests passed (`failures=0, errors=0, skipped=0`), `:app:lintDebug` passed (`0` errors, `85` warnings), `:app:assembleDebug` succeeded (`45,844,973` bytes), all `lib/arm64-v8a/*.so` verified `align 2**14` (16KB). Live Android instrumentation/emulator UI runs were not executed (`adb devices` returned no attached device/emulator).

---

## Status Legend
- `FIXED_AND_VERIFIED`: Implemented and verified by passing unit/Robolectric tests, Room schema validation, or `llvm-objdump`/Gradle build.
- `FIXED_NOT_RUNTIME_VERIFIED`: Implemented and compiled cleanly; runtime UI behavior on a live Android device/emulator was not executed because no device/emulator was attached.

---

## Phase 01 — Complete Reporting Integration
- **FIX 01 — Full Transaction & ERP Export Snapshot**: `FIXED_AND_VERIFIED`
  - **Files**: `data/FinancialReportRepository.kt`, `data/HesabatiRepository.kt`, `feature/more/MoreAndToolsScreen.kt`
  - **Details**: Added `FinancialReportRepository` with `FinancialReportSnapshot`, `getFullTransactionReportSnapshot`, `getCompanyReportSnapshot`, `getFiscalYearReportSnapshot`, `getPeriodReportSnapshot`, `getErpExportSnapshot`, and `streamTransactionsInBatches` inside `db.withTransaction`. Updated `MoreAndToolsScreen.kt` exports to use `reportRepository` instead of paginated `uiState.transactions`.
  - **Evidence**: `HesabatiV4HardeningValidationTest.fullReportExport_120Transactions_exportsAllAndCompanyReportIsolatesStrictly`.
- **FIX 02 — Trial Balance State Machine & Revision Guard**: `FIXED_AND_VERIFIED`
  - **Files**: `viewmodel/HesabatiScreenStates.kt`, `viewmodel/HesabatiViewModel.kt`, `feature/more/MoreAndToolsScreen.kt`
  - **Details**: Added `TrialBalanceLoadState` (`LOADING`, `READY`, `EMPTY`, `ERROR`, `STALE`), `reportsError`, and revision verification in `ensureReportsComputed`. `ReportsCenterSubScreen` renders each state independently without premature "لا توجد قيود" or "متوازن 100%".
- **FIX 03 — Strict Company Report Isolation**: `FIXED_AND_VERIFIED`
  - **Files**: `feature/companies/CompaniesScreen.kt`, `core/reporting/ReportingAndExportEngine.kt`, `data/FinancialReportRepository.kt`
  - **Details**: Wrapped `generateAndSaveCompanyDailyReport` DAO reads in `db.withTransaction` with explicit `companyId` filtering and defense-in-depth `companyId` + `currencyCode` filtering in `buildCompanyDailyWhatsAppText`.
  - **Evidence**: `HesabatiV4HardeningValidationTest.fullReportExport_120Transactions_exportsAllAndCompanyReportIsolatesStrictly`.

## Phase 02 — Hybrid Wallet Reconciliation
- **FIX 04 — Hybrid Wallet Full vs Owner-Slice Cash Reconciliation**: `FIXED_AND_VERIFIED`
  - **Files**: `viewmodel/HesabatiScreenStates.kt`, `viewmodel/HesabatiViewModel.kt`, `data/HesabatiRepository.kt`, `feature/more/MoreAndToolsScreen.kt`
  - **Details**: Added `ReconciliationMode` (`FULL_WALLET`, `OWNER_SLICE`), `CashReconciliationUiState`, and `reconcileFullWalletCash`. Full-wallet reconciliation sums all owner slices; zero variance saves `ReconciliationEntity` with zero journal entries; non-zero variance requires explicit `adjustmentOwnerId` + `adjustmentSourceType`.
  - **Evidence**: `HesabatiV4HardeningValidationTest.hybridWalletReconciliation_personal300_company700_actual1000_zeroVarianceZeroEntries`.
- **FIX 05 — Ledger Revision & Book Balance Guard**: `FIXED_AND_VERIFIED`
  - **Files**: `core/database/HesabatiDaos.kt`, `data/HesabatiRepository.kt`
  - **Details**: Replaced `getAllTransactionsOnce().size` with lightweight `getTransactionCount()` + `getMaxTransactionCreatedAt()`, forwarded `expectedBookBalanceFromUi`, `expectedLedgerRevision`, `operationDateEpochMs`, and canonical fingerprint including notes/denominations.
- **FIX 06 — Custody Shortage Allocation & Reversal**: `FIXED_AND_VERIFIED`
  - **Files**: `data/TransactionAllocationFactory.kt`, `core/database/EntitiesOperations.kt`, `data/HesabatiRepository.kt`, `data/ReversalRollbackService.kt`
  - **Details**: Added `KIND_RECONCILIATION_CUSTODY`, `reconciledShortageAmount` on `AdvanceEntity` and `CollectionEntity` (subtracted in `remainingCash` / `expectedAccountingBalance`), and full reversal restoration in `ReversalRollbackService`.
  - **Evidence**: `HesabatiV4HardeningValidationTest.hybridWalletReconciliation_companyCustodyShortage_recordsAllocationAndReversesCleanly`.

## Phase 03 — Database Integrity V6
- **FIX 07–08 — ForeignKey.RESTRICT & V5->V6 Migration**: `FIXED_AND_VERIFIED`
  - **Files**: `core/database/EntitiesCore.kt`, `core/database/EntitiesOperations.kt`, `core/database/HesabatiDatabase.kt`
  - **Details**: Upgraded `SCHEMA_VERSION = 6`, added `MIGRATION_5_6` with orphan/duplicate conflict logging and `ForeignKey.RESTRICT` rebuilds on `transaction_allocations`, `advances`, `collections`, `company_expenses`, `custody_source_wallet_allocations`, `gold_disposals`, `debt_payments`, `reconciliations`, plus `PRAGMA foreign_key_check` / `integrity_check`.
  - **Evidence**: `HesabatiSurgicalMaintenanceV2Test` Group A (V2->V3->V4->V5->V6) and `HesabatiV4HardeningValidationTest.v6Database_foreignKeyRestrict_blocksDeletingReferencedCompanyOrTransaction`.
- **FIX 09 — SQLite Immutability Triggers**: `FIXED_AND_VERIFIED`
  - **Files**: `core/database/HesabatiDatabase.kt`
  - **Details**: Added `trg_*_immutable_update` and `trg_*_immutable_delete` on `journal_entries`, `journal_lines`, and `financial_transactions`.
  - **Evidence**: `HesabatiV4HardeningValidationTest.v6Database_immutabilityTriggers_blockUpdateAndDeleteOnPostedJournalsAndTransactions`.
- **FIX 10–11 — Pre-Commit & Post-Commit Integrity Validation**: `FIXED_AND_VERIFIED`
  - **Files**: `core/accounting/FinancialIntegrityChecker.kt`, `data/HesabatiRepository.kt`
  - **Details**: Added SQL orphan & FK checks in `runFullAuditLocked`, split `validateJournalBeforePosting` and `validateCompletedOperationBeforeCommit` invoked inside `runAtomicWrite` prior to commit.
- **FIX 12 — Typed Remediation Commands**: `FIXED_AND_VERIFIED`
  - **Files**: `data/HesabatiRepository.kt`, `viewmodel/HesabatiViewModel.kt`, `feature/more/MoreAndToolsScreen.kt`
  - **Details**: Replaced free-text remediation with `sealed interface RemediationCommand` (`RepairMissingAllocationReference`, `ReconcileCustodySource`, `ResolveHistoricalDuplicate`, `RepairVerifiedAttachmentReference`).

## Phase 04 & 05 — Security Hardening & Restore Safety
- **FIX 13–15 — Encrypted Streaming Backup & Keystore Recovery Staging**: `FIXED_AND_VERIFIED`
  - **Files**: `core/backup/SensitiveTemporaryFileManager.kt`, `core/backup/BackupEngine.kt`, `core/backup/RestoreRecoveryCoordinator.kt`
  - **Details**: Added `BackupCrypto.encryptStream` so backups stream directly into AES-256-GCM without raw temp ZIPs or plaintext SQLCipher key files on disk; moved recovery journal and Keystore-encrypted prefs snapshots to `noBackupFilesDir/recovery/`.
  - **Evidence**: `HesabatiV4HardeningValidationTest.backupRestore_rejectsTamperedFile_wrongPassphrase_andZipPathTraversal`, `HesabatiSurgicalMaintenanceV2Test` Group F.
- **FIX 16–19 — Production Guardrails, Biometric Auth Gate, Auto-Backup Exclusions**: `FIXED_AND_VERIFIED`
  - **Files**: `core/security/SecurityManager.kt`, `core/backup/BackupEngine.kt`, `HesabatiApplication.kt`, `res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`, `res/xml/file_paths.xml`, `feature/more/MoreAndToolsScreen.kt`
  - **Details**: Guarded `isRobolectric()` with `BuildConfig.DEBUG`, gated `setBiometricEnabled(true)` behind PIN/BiometricPrompt verification, excluded recovery/temp/datastore/attachments/backups from Auto Backup and Device Transfer, removed `attachments/` from `FileProvider`.
- **FIX 20–21 — Bounded Streaming XLSX & CSV Formula Injection Protection**: `FIXED_AND_VERIFIED`
  - **Files**: `core/reporting/ReportingAndExportEngine.kt`
  - **Details**: Streaming `XmlPullParser` XLSX import with DTD/external entities disabled, zip traversal & size caps, `r` cell column-index alignment, and `sanitizeCsvCell` preserving negative numbers.
  - **Evidence**: `HesabatiV4HardeningValidationTest.csvFormulaInjection_escapesDangerousPrefixes_preservesNegativeDecimals`, `xlsxImport_emptyB2Cell_alignsC2PhoneColumnCorrectly`.
- **FIX 22–26 — Unified Restore Verification & Read-Only Recovery Review**: `FIXED_AND_VERIFIED`
  - **Files**: `core/backup/RestoreVerificationService.kt`, `core/backup/BackupEngine.kt`, `HesabatiApplication.kt`, `data/HesabatiRepository.kt`, `MainActivity.kt`
  - **Details**: Centralized DB/WAL/attachment/accounting verification in `RestoreVerificationService`, wrote `RestoreStage.COMMITTED` before publishing DB, enforced `READ_ONLY_RECOVERY_REVIEW` write guard in `HesabatiRepository.runAtomicWrite` with UI banner in `MainActivity.kt`, and guarded companion `-wal`/`-shm`/`-journal` files during emergency restore.

## Phase 06–10 — Idempotency, State Architecture, Performance, UI/UX & Toolchain
- **FIX 27–29 — Canonical Fingerprints & QuickEntry Signature**: `FIXED_AND_VERIFIED`
  - **Files**: `data/LedgerPostingService.kt`, `feature/transactions/QuickEntryFormState.kt`
- **FIX 30–31 — Scoped UI State Migration & Concurrent Startup/Restore Serialization**: `FIXED_AND_VERIFIED`
  - **Files**: `feature/more/MoreAndToolsScreen.kt`, `MainActivity.kt`, `HesabatiApplication.kt`
  - **Details**: Removed `HesabatiUiState` from all UI screens (`MoreAndToolsScreen.kt` migrated to scoped states), serialized `recoverByRestoringBackupUri` under `startupMutex`, and mapped `ApplicationStartupState` explicitly.
- **FIX 32–36 — Search Generation Cancellation, `LIMIT + 1`, Arabic Search Normalization, Paging & Index Isolation**: `FIXED_AND_VERIFIED`
  - **Files**: `viewmodel/HesabatiViewModel.kt`, `data/HesabatiRepository.kt`, `core/database/HesabatiDaos.kt`
  - **Evidence**: `HesabatiV4HardeningValidationTest.performanceBenchmark_10000Tx_50000Lines_20Companies_40Wallets_5000Customers` (`idxMs=501ms`, `custSearchMs=10ms`, `txSearchMs=37ms`, `stream10kMs=257ms`).
- **FIX 37–40 — WCAG AA Contrast Tokens, Accessibility, Tab Preservation, Draft Race Guard**: `FIXED_NOT_RUNTIME_VERIFIED`
  - **Files**: `core/designsystem/HesabatiTheme.kt`, `core/designsystem/HesabatiComponents.kt`, `MainActivity.kt`, `viewmodel/HesabatiViewModel.kt`, `feature/transactions/QuickEntryComponents.kt`
  - **Details**: Compiled & linted cleanly; visual contrast & TalkBack on physical device/emulator not executed without attached device.
- **FIX 41–42 — Streaming XLSX Export & Off-Main-Thread Attachment Copy**: `FIXED_AND_VERIFIED`
  - **Files**: `core/reporting/ReportingAndExportEngine.kt`, `feature/transactions/TransactionsAndEntryScreens.kt`
- **FIX 43–44 — Gradle Wrapper & 16KB ELF Alignment**: `FIXED_AND_VERIFIED`
  - **Files**: `gradle/wrapper/gradle-wrapper.jar`, `gradle/wrapper/gradle-wrapper.properties`
  - **Details**: Restored Gradle 9.3.1 wrapper; verified `align 2**14` (16KB) across all `lib/arm64-v8a/*.so` in `deploy/HESABATI-debug.apk` via `llvm-objdump`.
