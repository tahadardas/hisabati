# HESABATI V4 Performance Report (`PERFORMANCE_REPORT.md`)

## Optimizations Implemented
1. **Scoped ViewModel State Flows & Ledger Index Isolation**:
   - `MoreAndToolsScreen.kt` and `MainActivity.kt` collect dedicated scoped flows (`appShellState`, `reportsState`, `backupState`, `settingsState`, `cashReconciliationState`), avoiding full-screen recomposition on unrelated state updates.
2. **Search Generation Cancellation & `LIMIT + 1` Keyset Pagination**:
   - `HesabatiViewModel` cancels stale `txPageRequestJob` requests, tracks `txSearchGeneration`, and fetches `51` (`LIMIT + 1`) rows to compute `hasMore` without extra `COUNT(*)` queries.
3. **Normalized Search Columns & Composite Indexes**:
   - Added indexed `customers.normalizedSearchKey` and `financial_transactions.normalizedDescription` in V6.
4. **Batched Streaming Exports & Imports**:
   - `FinancialReportRepository.streamTransactionsInBatches` and `XlsxCsvEngine.writeXlsxWorkbook` stream large datasets in 500-row batches / `BufferedWriter` without holding full unpaginated exports in UI state.
   - Attachment copy from `photoPicker` runs on `Dispatchers.IO`.

## Measured Benchmark (`HesabatiV4HardeningValidationTest`)
Executed under Robolectric SDK 34 (`in-memory SQLite`):
- **Dataset**: `20` companies, `40` wallets, `5,000` customers, `10,000` transactions, `50,000` balanced journal lines
- **Measured Timings**:
  - `seedMs`: `4160 ms`
  - `LedgerBalanceIndex.buildFromProjections` (50,000 lines): `501 ms`
  - Paged customer search (`5,000` rows, `limit = 50`): `10 ms`
  - Paged transaction search (`10,000` rows, `limit = 50`): `37 ms`
  - Batched streaming (`10,000` transactions, `batchSize = 500`): `257 ms`
