# TEST_PLAN.md — HESABATI Verification & Test Plan

## Automated Test Suites
### 1. Pure JVM Double-Entry & Domain Tests (`AccountingEngineMandatoryTests.kt`)
- **Mandatory Test 1**: Company Advance (10,000) + Expense from Advance (3,000) + Approval (3,000) — verifies zero double cash deduction, exact cash remaining (7,000), and advance custody balance (7,000).
- **Mandatory Test 2**: Customer Collection (20,000) + Expense from Collection (2,000) + Handover Remaining (18,000) + Approval (2,000) — verifies all custody and liability accounts settle to 0.
- **Mandatory Test 3**: Company Expense funded from Personal Cash (5,000) + Reimbursement (5,000) — verifies personal cash restoration and receivable clearing.
- **Mandatory Test 4**: Shared Wallet Multi-Owner Isolation (Personal 10,000 + Company A Advance 5,000 + Company B Collection 8,000 = 23,000; spending 2,000 from Company A leaves Personal 10,000, Company A 3,000, Company B 8,000, Total 21,000).
- **Multi-Source Company Expense**, **Salary from Company Custody in Shared Wallet**, **Wallet Transfer**, **FX Exchange with Commission**, and **Immutable Reversal**.
- **Gold Engine**: Pure 24K weight (`weight * karat / 24`), partial lot disposal cost basis, and realized profit/loss.
- **Savings Guard**: Rejects over-allocating beyond unallocated personal cash.
- **Smart Salary Engine**: Normal 7-tier allocation sum invariant & Deficit Mode protection (no unfunded savings).
- **Company Report Isolation**: Verifies personal net worth/salary/expenses never appear in Company WhatsApp report.
- **BackupCrypto**: AES-256-GCM round-trip, wrong passphrase rejection, and tampered byte rejection.
- **Property-Based Test**: 500 randomized legal financial operations verifying Trial Balance (`sum(debit) == sum(credit)`) and `walletTotal == sum(ownerSlices)`.

### 2. Room SQLite Integration Tests (`HesabatiRepositoryRobolectricTest.kt`)
- Atomic Room `@Transaction` commit verification.
- Idempotency key double-save protection.
- Partial settlement + Double-approval rejection + Double-handover rejection.
- Fiscal Year Closing: closes temporary accounts into Retained Earnings, preserves permanent balances without double-counting, rejects double closing, and permits settling prior-year unsettled expenses in the new open year.
- Arabic customer deduplication by normalized phone and normalized Arabic name.
- 200-transaction atomic batch commit latency check.
