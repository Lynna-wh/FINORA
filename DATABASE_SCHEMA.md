# Skema Basis Data FINORA (Versi 3)

Baik Room/SQLite (`android/app/src/main/java/com/finora/finance/data/local/Entities.kt`) maupun IndexedDB (`src/data/database.ts`) menyimpan skema v3 yang memperluas skema v2 secara non-destruktif:

## Entitas Inti v2 (Dipertahankan Penuh)

1. **`accounts`**: `id` (PK), `name`, `type`, `openingBalance` (Long), `cachedBalance` (Long), `currency`, `description`, `icon`, `color`, `isActive`, `isArchived`, `allowOverdraft`, `isDemo`, `createdAt`, `updatedAt`.
2. **`categories`**: `id` (PK), `name`, `kind` (`INCOME`/`EXPENSE`), `parentId`, `icon`, `color`, `isDefault`, `isArchived`, `createdAt`. Indeks: `parentId`, `kind`.
3. **`transactions`**: `id` (PK), `type` (termasuk `REFUND`), `status`, `amount` (Long), `adjustmentSign`, `accountId` (FK `ON DELETE RESTRICT`), `destinationAccountId`, `categoryId`, `subcategoryId`, `debtId`, `savingsGoalId`, **`parentTransactionId`** (ditambah di v3 untuk tautan *refund*), **`subscriptionBillId`** (ditambah di v3 untuk tautan pembayaran tagihan M16), `sourceName`, `description`, `notes`, `dateMillis`, `attachmentId`, `recurringId`, `postingKey` (UNIQUE), `reconciledAt`, `isDemo`, `createdAt`, `updatedAt`. Indeks baru v3: `parentTransactionId`.
4. **`ledger_entries`**: `id` (PK), `transactionId` (FK `ON DELETE CASCADE`), `postingKey`, `side` (`DEBIT`/`CREDIT`), `kind`, `accountId`, `debtId`, `savingsGoalId`, `categoryId`, `amount` (Long), `dateMillis`, `isReversed`, `reversedByTxId`, `createdAt`.
5. **`budgets`** & **`budget_periods`**: Target anggaran bulanan/mingguan/kustom dengan indeks unik `(budgetId, periodKey)`.
6. **`savings_goals`** & **`savings_contributions`**: Target tabungan (`isVirtualAllocation`) dan riwayat kontribusi/penarikan.
7. **`debts`** & **`debt_payments`**: Utang (`BORROWED`) dan piutang (`LENT`), diperluas di v3 dengan **`annualInterestRateBps`**, **`minimumMonthlyPayment`**, dan **`payoffPriorityOrder`** untuk Debt Payoff Planner (M21).
8. **`recurring_transactions`**, **`reminders`**, **`attachments`**, **`app_settings`** (`schemaVersion = 3`), **`backup_metadata`**, **`audit_logs`**.

## Tabel Baru v1.1 (Skema v3)

17. **`subscriptions`**: `id` (PK), `name`, `kind` (`SUBSCRIPTION`/`UTILITY`/`RENT`/`INSTALLMENT`/`INSURANCE`/`OTHER`), `amount` (Long), `cycle`, `customIntervalDays`, `accountId`, `categoryId`, `nextDueMillis` (indexed), `reminderDaysBefore`, `lastPaidCycleKey`, `isAutoReminderEnabled`, `isActive` (indexed), `notes`, `isDemo`, `createdAt`, `updatedAt`.
18. **`subscription_price_history`**: `id` (PK), `subscriptionId` (FK `ON DELETE CASCADE`), `oldAmount` (Long), `newAmount` (Long), `effectiveAt`, `reason`.
19. **`subscription_payments`**: `id` (PK), `subscriptionId` (FK `ON DELETE CASCADE`), `cycleKey`, `amount` (Long), `transactionId`, `accountId`, `paidAt`. Indeks unik: `(subscriptionId, cycleKey)` untuk mencegah pembayaran ganda per siklus.
20. **`calendar_custom_events`**: `id` (PK), `title`, `dateMillis` (indexed), `amount`, `kind` (`INCOME_EXPECTED`/`BILL_PLAN`/`NOTE`), `notes`, `isCompleted`, `isDemo`, `createdAt`.
21. **`emergency_fund_config`**: `id = 'singleton'`, `targetMonths`, `linkedGoalId`, `essentialCategoryIdsCsv` / `essentialCategoryIds`, `monthlyTargetContribution`, `updatedAt`.
22. **`net_worth_snapshots`**: `id` (PK), `periodKey` (UNIQUE), `timestamp`, `totalCash`, `totalReceivables`, `totalAssets`, `totalLiabilities`, `netWorth`, `kind` (`ACTUAL`/`RECONSTRUCTED_ESTIMATE`), `isStale`, `isDemo`.

## Strategi Migrasi & Integritas

- `fallbackToDestructiveMigration()` **dilarang keras** pada RoomDatabase.
- `FinoraDatabase.MIGRATION_1_2` menambahkan tabel `audit_logs` secara non-destruktif.
- `FinoraDatabase.MIGRATION_2_3` menambahkan kolom transaksi & utang serta 6 tabel v1.1 di atas tanpa menghapus data pengguna yang sudah ada, lalu memperbarui `app_settings.schemaVersion = 3`.
- Di pratinjau web, `FinoraRepository.migrateSnapshotIfNeeded()` secara otomatis menaikkan snapshot v2 ke `schemaVersion: 3` dengan nilai default aman bagi entitas baru.
- `verifyDatabaseIntegrity()` menjalankan `PRAGMA integrity_check` di SQLite dan `runReconciliationAudit()` memeriksa keseimbangan Debit/Kredit serta kecocokan saldo akun.
