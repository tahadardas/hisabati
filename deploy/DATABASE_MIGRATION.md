# HESABATI (حساباتي) — Database Migration Guide (V1 → V2 → V3 → V4)

- **Database Class**: `com.example.hesabati.core.database.HesabatiDatabase`
- **Current Schema Version**: `4`
- **Exported Schema Artifact**: `app/schemas/com.example.hesabati.core.database.HesabatiDatabase/4.json`
- **Destructive Migration Policy**: **Strictly Disabled** (zero `fallbackToDestructiveMigration()`).

---

## Supported Upgrade Paths

All upgrade paths preserve 100% of historical financial records without mutating `transactionId` values or deleting duplicates:
1. `V1 → V2 → V3 → V4`
2. `V2 → V3 → V4`
3. `V3 → V4`
4. Fresh Install directly at `V4`

---

## Key Schema Changes in V4 (`MIGRATION_3_4` + Hardened `MIGRATION_2_3`)

### 1. New Tables
- **`integrity_conflicts`** (`IntegrityConflictEntity`):
  - Durable registry of legacy data anomalies detected during migration or runtime guards that require explicit accounting reconciliation rather than silent auto-mutation.
  - Columns: `id`, `conflictType`, `tableName`, `recordId`, `relatedTransactionId`, `severity`, `descriptionAr`, `resolved`, `createdAtEpochMs`, `resolvedAtEpochMs`.
  - Conflict types recorded:
    - `LEGACY_DUPLICATE_TRANSACTION_ID`
    - `LEGACY_MIGDUP_TRANSACTION_ID` (detects any pre-existing `_MIGDUP_` rows from prior V3 installs without guessing their original ID)
    - `LEGACY_AMBIGUOUS_GOLD_WEIGHT`
    - `LEGACY_GOLD_COST_MISMATCH`
    - `LEGACY_CUSTODY_WALLET_AMBIGUITY`
    - `MISSING_SALARY_CUSTODY_ALLOCATION` (recorded during blocked legacy custody salary reversals)
- **`custody_source_wallet_allocations`** (`CustodySourceWalletAllocationEntity`):
  - Tracks exact remaining cash per `(sourceType, sourceRecordId, walletId, currencyCode)` for company advances and customer collections across wallet transfers, expenses, handovers, refunds, and reversals.
  - Unique composite index: `index_custody_source_wallet_unique(sourceType, sourceRecordId, walletId, currencyCode)`.

### 2. Modified Tables & Indexes
- **`transaction_allocations`**:
  - Added `referenceId TEXT` (nullable) and index `index_transaction_allocations_allocationKind_referenceId`.
- **`settlements`** & **`intercompany_financings`** / approval records:
  - Added reversal metadata (`isReversed`, `reversedAtEpochMs`, `reversalReason`) so approvals and settlements can be reversed cleanly without `SQLite REPLACE` cascade deletion of `settlement_items`.
- **`gold_lots`**, **`debt_payments`**, **`debts`**:
  - Replaced migration-blocking `UNIQUE` indexes on `transactionId` with non-unique query indexes (`index_gold_lots_transactionId`, `index_debt_payments_transactionId`, `index_debts_transactionId`) combined with **database-enforced SQLite triggers**.

---

## Non-Destructive Duplicate Protection (FIX 06)

- Legacy `_MIGDUP_` renaming logic has been **completely removed** from `HesabatiDatabase.kt`.
- During `MIGRATION_2_3` and `MIGRATION_3_4`:
  1. Existing duplicate `transactionId` values in `gold_lots`, `debt_payments`, and `debts` are left completely untouched.
  2. Each duplicate group is inserted into `integrity_conflicts` as `LEGACY_DUPLICATE_TRANSACTION_ID` (`CRITICAL`).
  3. Any pre-existing `_MIGDUP_` markers from earlier V3 databases are detected and logged as `LEGACY_MIGDUP_TRANSACTION_ID` without speculative relinking.
  4. **6 SQLite Triggers** (`trg_gold_lots_no_dup_tx_insert/update`, `trg_debt_payments_no_dup_tx_insert/update`, `trg_debts_no_dup_tx_insert/update`) are installed on both migration and fresh creation (`onCreate` / `onOpen`) to abort any **new** duplicate `transactionId` write at the database engine level (`RAISE(ABORT, ...)`).

---

## Provable Backfills (FIX 08 & FIX 22)

### Gold Inventory Backfill (`MIGRATION_2_3` / `MIGRATION_3_4`)
- Computes `remainingBookCost` using `BigDecimal` from `acquisitionCost - SUM(active gold_disposals.allocatedCostBasis)` (strictly excluding reversed disposals).
- Computes `remainingGrossWeightGrams` and `remainingNonGoldWeightGrams` without assuming `soldNetGoldWeightGrams == soldGrossWeightGrams` for stone-bearing items.
- When a partially sold legacy lot contains non-gold/stone weight whose historical allocation cannot be proven deterministically, the migration preserves the record and logs `LEGACY_AMBIGUOUS_GOLD_WEIGHT`.
- When computed remaining cost is negative or inconsistent with active disposals, logs `LEGACY_GOLD_COST_MISMATCH`.

### Custody Wallet Allocation Backfill (`MIGRATION_3_4`)
- Backfills `custody_source_wallet_allocations` exclusively from provable single-wallet `advances` and `collections` records whose active remaining cash matches wallet custody balances.
- Whenever historical cross-wallet movement makes exact wallet attribution unprovable, logs `LEGACY_CUSTODY_WALLET_AMBIGUITY` in `integrity_conflicts` instead of guessing.

---

## Verification Evidence
- Verified end-to-end in `HesabatiSurgicalMaintenanceV2Test` (**Group A**):
  - Constructs a genuine V2 SQLite database with legacy duplicate `gold_lots.transactionId`, duplicate `debt_payments.transactionId`, a stone-bearing partially sold gold lot, and provable advance/collection records.
  - Executes Room `MIGRATION_2_3` → `MIGRATION_3_4` → Room schema validator → SQLite triggers.
  - Confirms zero `_MIGDUP_` mutations, preserved original `transactionId` values, logged `integrity_conflicts` (`LEGACY_DUPLICATE_TRANSACTION_ID`, `LEGACY_AMBIGUOUS_GOLD_WEIGHT`), SQLite trigger rejection of newly attempted duplicates, and provable `custody_source_wallet_allocations` creation.
