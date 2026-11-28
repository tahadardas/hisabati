# HESABATI (حساباتي) — Executed Test & Build Verification Results

- **Date**: 2026-11-28
- **Environment**: Linux Container (JVM + Robolectric; no Android Emulator/ADB attached)
- **Unit & Robolectric Command**: `gradle :app:testDebugUnitTest --console=plain --no-configuration-cache`
- **Unit & Robolectric Outcome**: **BUILD SUCCESSFUL** — **37 executed, 37 passed, 0 failed, 0 errors, 0 skipped**
- **Debug APK Command**: `gradle :app:assembleDebug --console=plain --no-configuration-cache`
- **Debug APK Outcome**: **BUILD SUCCESSFUL**
- **Generated APK Paths**:
  - `app/build/outputs/apk/debug/app-debug.apk`
  - `deploy/HESABATI-debug.apk`

---

## Summary by Test Class (Parsed from `app/build/test-results/testDebugUnitTest/TEST-*.xml`)

| Test Class | Executed | Passed | Failed | Skipped |
|---|---:|---:|---:|---:|
| `com.example.AccountingEngineMandatoryTests` | 11 | 11 | 0 | 0 |
| `com.example.DebtLegalProofEngineTest` | 4 | 4 | 0 | 0 |
| `com.example.ExampleRobolectricTest` | 1 | 1 | 0 | 0 |
| `com.example.ExampleUnitTest` | 1 | 1 | 0 | 0 |
| `com.example.HesabatiRepositoryRobolectricTest` | 6 | 6 | 0 | 0 |
| `com.example.HesabatiSurgicalMaintenanceV2Test` | 6 | 6 | 0 | 0 |
| `com.example.MultiCurrencyWalletEnforcementTest` | 5 | 5 | 0 | 0 |
| `com.example.SmartInputLearningAndDraftTest` | 3 | 3 | 0 | 0 |
| **TOTAL** | **37** | **37** | **0** | **0** |

---

## Complete Executed Test Case Inventory

### 1. `com.example.HesabatiSurgicalMaintenanceV2Test` (6 / 6 PASSED — Mandatory Regression Groups A–F)
1. `Group A - Migration V2 to V3 to V4 preserves legacy data without _MIGDUP_, logs conflicts, enforces triggers, and backfills custody and gold` — **PASSED**
2. `Group B - Idempotency replays exact original results including post-reversal gold sale and rejects mutated payloads` — **PASSED**
3. `Group C - Hybrid wallet transfers track custody allocations strictly with zero cross-wallet fallback, enforce intercompany rules, and block closed days` — **PASSED**
4. `Group D - Reversals restore mirrors and custody allocations, preserve settlement items, guard negative cash and savings, and flag legacy custody salary` — **PASSED**
5. `Group E - Multi-currency supports historical FX asOfEpochMs, 0 and 3 decimal precision, multi-currency gold, company custody FX guard, and FY closing` — **PASSED**
6. `Group F - Backup Format v3, wrong passphrase, tampering, failure injection rollback, startup crash recovery, stale repo generation, and 7-4-12 retention` — **PASSED**

### 2. `com.example.HesabatiRepositoryRobolectricTest` (6 / 6 PASSED)
1. `testAccountingHardeningReversalsReimbursementsCustodySalaryGoldAndAccountantWhatsApp` — **PASSED**
2. `End-to-End Room Test - Partial Settlement, Double Approval Guard, Double Handover Guard & Idempotency` — **PASSED**
3. `Customer Deduplication and Batch Performance Test (200 Atomic Transactions)` — **PASSED**
4. `testLentAndBorrowedDebtsLegalProofWorkflowAndReports` — **PASSED**
5. `Fiscal Year Closing is Idempotent, Closes Temp Accounts, Preserves Permanent Balances, and Allows Prior-Year Settlement` — **PASSED**
6. `Fixed Obligation Editing and Pre-Daily-Closing Transaction Edit with Post-Closing Lock` — **PASSED**

### 3. `com.example.AccountingEngineMandatoryTests` (11 / 11 PASSED)
1. `Company Daily Report strictly excludes personal expenses and includes required Arabic template` — **PASSED**
2. `Test 2 - Collection 20000 + Expense 2000 + Handover 18000 + Approval 2000 zeroes all custody` — **PASSED**
3. `Multi-source expense, salary from custody, wallet transfer, FX, and reversal remain balanced` — **PASSED**
4. `Smart Salary Engine respects exact total allocation and activates Deficit Mode when needed` — **PASSED**
5. `Gold engine calculates exact pure weight, cost basis, and partial lot disposal profit` — **PASSED**
6. `BackupCrypto encrypts and decrypts cleanly and rejects wrong passphrase or tampered bytes` — **PASSED**
7. `Test 1 - Advance + Expense from Advance + Approval keeps cash exact and settles custody` — **PASSED**
8. `Property-Based Invariant - 500 random legal operations preserve balanced ledger and wallet totals` — **PASSED**
9. `Test 4 - Shared Wallet keeps Personal, Company A, and Company B strictly isolated` — **PASSED**
10. `Savings allocation rejects over-allocating beyond unallocated personal cash` — **PASSED**
11. `Test 3 - Company Expense funded from Personal Cash + Reimbursement restores personal cash` — **PASSED**

### 4. `com.example.MultiCurrencyWalletEnforcementTest` (5 / 5 PASSED)
1. `fxExchangeRequiresSoldWalletInSoldCurrencyAndBoughtWalletInBoughtCurrency` — **PASSED**
2. `debtAndCompanyExpenseEnforceWalletCurrency` — **PASSED**
3. `personalExpenseRejectsWrongCurrencyOnWallet` — **PASSED**
4. `customerCollectionAcceptsMatchingCurrencyAndRejectsMismatch` — **PASSED**
5. `walletTransferRequiresSameCurrencyOnSourceAndDestination` — **PASSED**

### 5. `com.example.DebtLegalProofEngineTest` (4 / 4 PASSED)
1. `Payment receipt switches cleanly from partial receipt to final clearance and builds PDF + portfolio report` — **PASSED**
2. `ArabicNumberToWords accurately formats USD, fractions, thousands, and SYP` — **PASSED**
3. `Lender proof message includes full legal elements and explicit debtor admission clause` — **PASSED**
4. `Borrower proof message is a binding first-person written admission` — **PASSED**

### 6. `com.example.SmartInputLearningAndDraftTest` (3 / 3 PASSED)
1. `arabicNormalizationMatchesHamzaAndTaaMarbutaVariations` — **PASSED**
2. `typingSingleArabicLetterSuggestsAllMatchingLearnedDescriptionsIncludingDefiniteArticle` — **PASSED**
3. `draftEncodeDecodeRoundTripPreservesArabicMultilineAndAllFields` — **PASSED**

### 7. `com.example.ExampleRobolectricTest` (1 / 1 PASSED)
1. `app_name matches HESABATI Arabic brand name` — **PASSED**

### 8. `com.example.ExampleUnitTest` (1 / 1 PASSED)
1. `addition_isCorrect` — **PASSED**

---

## Honest Runtime Testing Boundary (Items Requiring Physical Android Hardware)

No physical Android device or emulator (`connectedAndroidTest`) is available in this container environment. Therefore, the following hardware/OS-dependent runtime paths are **NOT** proven by Robolectric alone and must be validated on physical Android handsets prior to production release:

1. **Cross-Device SQLCipher + Android Keystore Backup/Restore**: Backing up on Phone A and restoring on Phone B using native `libsqlcipher.so` and hardware-backed Android Keystore AES-256-GCM wrapping.
2. **Real Process-Kill Crash Recovery**: Killing the Android OS process (`SIGKILL` / battery pull) mid-restore between `DATABASE_SWAPPED` and `KEY_SWAPPED`, then relaunching to verify `HesabatiApplication.onCreate()` recovery UI and Keystore unwrapping.
3. **Google Drive / SAF `OpenDocumentTree` Provider Behavior**: Selecting a persistent directory via Android Storage Access Framework across OEM document providers and Google Drive, revoking permissions in OS settings, and running `DailyBackupWorker` under Doze/App Standby via WorkManager.
4. **Hardware `BiometricPrompt` & App Lock**: Confirming local biometric/PIN enrollment remains device-local and is never leaked into or corrupted by cross-device backups.
5. **Compose UI End-to-End Interaction**: Manual touch verification of button disable/re-enable save lifecycles and ViewModel recreation after live database restore.
