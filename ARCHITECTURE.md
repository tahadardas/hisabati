# ARCHITECTURE.md — HESABATI (حساباتي)

## Architectural Pattern
Clean Modular Single-Activity MVVM with unidirectional Compose state (`StateFlow<HesabatiUiState>`) and strict separation of pure domain logic from Android/Room infrastructure.

## Package Structure (`com.example.hesabati`)
- `core/money/`: `CurrencyDef`, `Money`, `ExchangeRate`, `MoneyFormatter`, `ArabicTextUtils`, `IsoCurrencies`
- `core/model/`: Domain enums (`TransactionType` [30 types], `OwnerType`, `FundingSourceType`, `WalletAccessMode`, `GoldKarat`, `SalaryStrategy`, etc.)
- `core/accounting/`: Pure Kotlin Double-Entry Engine (`AccountRole`, `PostingCommand`, `AccountingPostingRules`, `JournalValidator`, `LedgerBalanceCalculator`, `AllocationEngine`) — zero Android SDK dependencies.
- `core/smart/`: Deterministic local engines (`SmartSalaryAllocationEngine`, `GoldValuationEngine`, `FinancialInsightsEngine`).
- `core/database/`: 45 normalized Room entities (`EntitiesCore.kt`, `EntitiesOperations.kt`), 4 DAOs (`HesabatiDaos.kt`), `HesabatiDatabase` (SQLCipher `SupportOpenHelperFactory`, WAL checkpointing, in-memory test factory).
- `core/security/`: `SecurityManager` (Android Keystore AES-256-GCM key wrapping, PBKDF2 PIN hash + 5-attempt lockout, DataStore preferences).
- `core/backup/`: `BackupCrypto` + `BackupEngine` + `DailyBackupWorker` (`.hesabati-backup`, WAL checkpoint, SAF export, atomic rollback restore, 7/4/12 retention policy).
- `core/reporting/`: `ReportingEngine` (isolated Company Daily WhatsApp template + Trial Balance), `ArabicPdfGenerator` (`PdfDocument` + `StaticLayout` + IBM Plex Sans Arabic), `XlsxCsvEngine` (pure-Kotlin OOXML `.xlsx` + UTF-8 BOM CSV), `ShareManager` (official Intents + FileProvider).
- `data/`: `HesabatiRepository` — atomic `@Transaction` orchestrator for every business operation.
- `integration/`: `ContactsImporter` (local-only on-demand `READ_CONTACTS`), `AccountingIntegration` + `StandardAccountingExcelIntegration` (ERP Excel export).
- `viewmodel/`: `HesabatiViewModel` — reactive multi-flow aggregation computing derived dashboard KPIs, hybrid wallet owner slices, 12-metric company dashboards, gold valuation, budgets, insights, and live trial balance.
- `core/designsystem/`: `HesabatiTheme` (Emerald Premium Light & Dark themes + IBM Plex Sans Arabic typography), `HesabatiComponents`.
- `feature/`: `onboarding`, `dashboard`, `transactions`, `companies`, `personal`, `more`.
- `MainActivity.kt` (`FragmentActivity`): Edge-to-edge, dynamic `FLAG_SECURE`, background auto-lock, adaptive `NavigationBar` / `NavigationRail`, and modal sheets.
