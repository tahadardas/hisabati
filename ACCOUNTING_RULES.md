# ACCOUNTING_RULES.md — HESABATI Double-Entry Specification

## Core Ledger Invariants
1. **Balance Equation**: Every posted `JournalEntry` MUST satisfy `sum(functionalDebit) == sum(functionalCredit)` with at least 2 lines, all strictly positive amounts (`BigDecimal`).
2. **No Silent Mutation**: Posted entries are immutable (`TransactionStatus.POSTED`). Corrections require `PostingCommand.Reversal`, swapping debits and credits and linking via `ReversalLinkEntity`.
3. **No Double Cash Deduction on Approval**:
   - **Step A — Company Expense from Advance**:
     - Dr `PENDING_ADVANCE_EXPENSE (1210)`
     - Cr `CASH (1100)` [Owner = Company, Source = `COMPANY_ADVANCE`]
   - **Step B — Approval / Settlement of Advance Expense**:
     - Dr `ADVANCE_CUSTODY (2110)`
     - Cr `PENDING_ADVANCE_EXPENSE (1210)`
     - *(Cash is NOT touched again!)*
4. **Customer Collection Lifecycle**:
   - **Collection**: Dr `CASH (1100)` [Company, `CUSTOMER_COLLECTION`] / Cr `CUSTOMER_COLLECTIONS_LIABILITY (2120)`
   - **Expense from Collection**: Dr `PENDING_COLLECTION_EXPENSE (1220)` / Cr `CASH (1100)` [Company, `CUSTOMER_COLLECTION`]
   - **Handover to Accountant**: Dr `CUSTOMER_COLLECTIONS_LIABILITY (2120)` / Cr `CASH (1100)` [Company, `CUSTOMER_COLLECTION`]
   - **Approval of Collection Expense**: Dr `CUSTOMER_COLLECTIONS_LIABILITY (2120)` / Cr `PENDING_COLLECTION_EXPENSE (1220)`
5. **Personal Funding of Company Expense & Reimbursement**:
   - **Expense from Personal Cash**: Dr `PERSONAL_RECEIVABLE_FROM_COMPANY (1310)` / Cr `CASH (1100)` [Owner = `OWNER_PERSONAL`, Source = `PERSONAL_CASH`]
   - **Reimbursement**: Dr `CASH (1100)` [Personal] / Cr `PERSONAL_RECEIVABLE_FROM_COMPANY (1310)`
6. **Multi-Source Company Expense**:
   - Supports arbitrary combinations of `COMPANY_ADVANCE`, `CUSTOMER_COLLECTION`, `PERSONAL_CASH`, and `OTHER_COMPANY_EXCEPTION` in a single atomic journal entry; sum of splits must equal total expense.
7. **Salary Taken From Company Custody (Shared Wallet)**:
   - Physical wallet total remains unchanged while ownership shifts cleanly from Company Custody (`ADVANCE_CUSTODY` or `CUSTOMER_COLLECTIONS_LIABILITY`) to `OWNER_PERSONAL` cash + `SALARY_INCOME (4100)`.
8. **True Personal Net Worth**:
   - `Personal Net Worth = Personal Cash + Gold Asset (Market or Cost Basis) + Personal Receivables - Personal Liabilities`
   - Company funds in custody are **excluded**.
   - Savings goal allocations are **never double-counted** (they partition `Personal Cash` into `Allocated Savings` vs `Available to Spend`).
9. **Gold Pure Weight & Disposal**:
   - `Pure24kGrams = GrossWeightGrams * Karat / 24`
   - Partial lot disposal calculates proportional cost basis and posts `GOLD_REALIZED_GAIN (4400)` or `GOLD_REALIZED_LOSS (5300)`.
10. **Idempotent Fiscal Year Closing**:
    - Closes only temporary Revenue (`4xxx`) and Expense (`5xxx`) accounts into `RETAINED_EARNINGS (3200)` per owner & currency.
    - Permanent Asset/Liability/Equity balances carry forward without double-counting inside the single database.
    - Guarded by unique index on `YearClosingEntity.fiscalYearId`.
