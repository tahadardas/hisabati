# DATABASE_SCHEMA.md — HESABATI Encrypted Room/SQLCipher Schema

## Storage Engine
- **Engine**: SQLite via AndroidX Room 2.7 + SQLCipher (`net.zetetic:sqlcipher-android:4.6.1`).
- **Encryption**: 256-bit random passphrase generated once and wrapped with Android Keystore AES-256-GCM (`HesabatiDbMasterKey`).
- **Monetary Precision**: Every monetary amount, FX rate, and gold weight is stored via `HesabatiTypeConverters` as canonical plain-string `TEXT` (`BigDecimal`), never `REAL`.
- **Identifiers**: UUID v4 strings for all entity primary keys.

## Normalized Table Groups (45 Tables)
1. **Core & Multi-Company**: `owners`, `companies`, `accountants`, `fiscal_years`, `document_sequences`, `currencies`, `exchange_rates`.
2. **Hybrid Wallets**: `wallets`, `wallet_allowed_owners`.
3. **Customers**: `customers`, `company_customer_links`, `customer_import_batches`.
4. **Immutable Double-Entry Ledger**: `accounts`, `financial_transactions` (unique `idempotencyKey`), `journal_entries`, `journal_lines`, `reversal_links`.
5. **Professional Company Operations**: `advances`, `collections`, `company_expenses`, `expense_funding_splits`, `handovers`, `handover_allocations`, `settlements`, `settlement_allocations`, `accountant_confirmations`.
6. **Personal Finance, Budgets & Projects**: `personal_categories`, `recurring_obligations`, `salary_allocation_plans`, `budgets`, `saving_goals`, `saving_allocations`, `projects`, `project_transactions`.
7. **Gold & Debts**: `gold_lots`, `gold_disposals`, `gold_prices`, `debts`, `debt_payments`.
8. **Control, Closings, Reports, Audit & Backup**: `reconciliations`, `daily_closings`, `year_closings` (unique `fiscalYearId`), `report_snapshots`, `share_history`, `audit_logs`, `backup_history`, `favorite_templates`.
