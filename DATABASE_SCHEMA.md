# Skema Basis Data FINORA (Room versi 4; skema web v3)

Baik Room/SQLite (`android/app/src/main/java/com/finora/finance/data/local/Entities.kt`) maupun IndexedDB (`src/data/database.ts`) menyimpan skema v3 yang memperluas skema v2 secara non-destruktif:

## Entitas Inti v2 (Dipertahankan Penuh)

1. **`accounts`**: `id` (PK), `name`, `type`, `openingBalance` (Long), `cachedBalance` (Long), `currency`, `description`, `icon`, `color`, `isActive`, `isArchived`, `allowOverdraft`, `isDemo`, `createdAt`, `updatedAt`.
2. **`categories`**: `id` (PK), `name`, `kind` (`INCOME`/`EXPENSE`), `parentId`, `icon`, `color`, `isDefault`, `isArchived`, `createdAt`. Indeks: `parentId`, `kind`.
3. **`transactions`**: `id` (PK), `type` (termasuk `REFUND`), `status`, `amount` (Long), `adjustmentSign`, `accountId` (FK `ON DELETE RESTRICT`), `destinationAccountId`, `categoryId`, `subcategoryId`, `debtId`, `savingsGoalId`, **`parentTransactionId`** (ditambah di v3 untuk tautan *refund*), **`subscriptionBillId`** (ditambah di v3 untuk tautan pembayaran tagihan M16), `sourceName`, `description`, `notes`, `dateMillis`, `attachmentId`, `recurringId`, `postingKey` (UNIQUE), `reconciledAt`, `isDemo`, `createdAt`, `updatedAt`. Indeks baru v3: `parentTransactionId`.
4. **`ledger_entries`**: `id` (PK), `transactionId` (FK `ON DELETE CASCADE`), `postingKey`, `side` (`DEBIT`/`CREDIT`), `kind`, `accountId`, `debtId`, `savingsGoalId`, `categoryId`, `amount` (Long), `dateMillis`, `isReversed`, `reversedByTxId`, `createdAt`.
5. **`budgets`** & **`budget_periods`**: Target anggaran bulanan/mingguan/kustom dengan indeks unik `(budgetId, periodKey)`.
6. **`savings_goals`** & **`savings_contributions`**: Target tabungan (`isVirtualAllocation`) dan riwayat kontribusi/penarikan.
7. **`debts`** & **`debt_payments`**: Utang (`BORROWED`) dan piutang (`LENT`), diperluas di v3 dengan **`annualInterestRateBps`**, **`minimumMonthlyPayment`**, dan **`payoffPriorityOrder`** untuk Debt Payoff Planner (M21).
8. **`recurring_transactions`**, **`reminders`**, **`attachments`**, **`app_settings`** (`schemaVersion = 4` di Android, 3 di pratinjau web), **`backup_metadata`**, **`audit_logs`**.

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

## Room v4 (Android) — anchor day, VOID, snooze

- `recurring_transactions.anchorDay INTEGER NOT NULL DEFAULT 0` dan `subscriptions.anchorDay` (hari-dalam-bulan yang dimaksud, 1..31, Asia/Jakarta). `0` = belum diset → fallback deterministik `PlanningEngine.legacyAnchorDay` (hari `nextDue`; bila `nextDue` hari terakhir bulan dan hari `createdAt` lebih besar → hari `createdAt`). Anchor **tidak pernah** disimpulkan dari tanggal eksekusi terakhir.
- `subscriptions.snoozedUntilMillis INTEGER` (nullable): waktu pengingat setelah ditunda. Snooze **tidak** mengubah `nextDueMillis` (identitas siklus), `anchorDay`, atau `lastPaidCycleKey`; pembayaran menghapus snooze.
- `MIGRATION_3_4` menambah kolom, mengisi `anchorDay` (SQL = `RecurrenceMigrationSql`, identik dengan fallback Kotlin; diverifikasi pada 405 baris), lalu `app_settings.schemaVersion = 4`. Tidak ada tabel/baris yang dihapus.
- Berkas skema hasil kompiler Room: `android/app/schemas/com.finora.finance.data.local.FinoraDatabase/4.json` (identityHash `c8aebffea45efed00000fb24e0480da8`, SHA-256 berkas `4bb448d8b97effbb5765cf134c3205422fde1ddda0a40753bc853f2ef43c4d70`), diambil verbatim dari build CI (bukan dibuat tangan).
- Cadangan: DTO membawa `anchorDay` & `snoozedUntilMillis` (default aman); cadangan v1–v3 dipulihkan dengan fallback anchor di atas. Validasi amplop menerima `schemaVersion` 1..4.

### Keterbatasan snooze legacy (v3)
Pada v3, snooze menggeser `nextDueMillis` tanpa jejak. Riwayat itu tidak dapat direkonstruksi; migrasi memperlakukan nilai tersimpan sebagai tanggal jatuh tempo asli (`snoozedUntilMillis = NULL`). Dampak: tagihan yang sedang tertunda saat upgrade dapat tampil jatuh tempo +24 jam dan, bila bergeser melewati batas bulan, memakai kunci siklus bulan berikutnya. Snooze baru selalu benar. Diuji di `LinkedVoidTest.legacyShiftedSnoozeIsTreatedAsOriginalDueDateWithoutInventedHistory`.

### VOID (keputusan 4.2)
Transaksi yang memengaruhi pembukuan tidak dihapus fisik; status `VOIDED`, baris ledger ditandai `isReversed` dengan marker `void-<txId>` (refund turunan: `voidcascade-<parentId>`), dan semua mesin (saldo, anggaran, analitik, laporan, forecast, net worth) mengabaikannya. State tertaut dibalik atomik dalam transaksi Room yang sama (`VoidPolicy.Linked*`):
- Utang/piutang: pokok/bunga terbayar dikurangi; `isSettled` dihitung ulang. Pencairan awal (`DEBT_BORROW`/`DEBT_LEND`) tidak dapat di-void.
- Target tabungan: `currentAmount`/`isCompleted` disesuaikan; ditolak bila hasilnya negatif.
- Tagihan: hanya siklus terakhir yang dibayar; jatuh tempo asli dipulihkan via `PlanningEngine.previousDueMillis` (invers eksak atau ditolak); `subscription_payments` baris transaksi itu dihapus agar siklus dapat dibayar ulang (posting key berakhiran `:rN`). Snooze yang dihapus oleh pembayaran tidak dipulihkan.
- Unvoid hanya bila hasilnya konsisten (tidak melebihi pokok, siklus belum berpindah, dst.); tidak ada pembalikan ganda.

### Cancel Debt (keputusan produk opsi 2; tanpa perubahan skema)
Hanya utang **tanpa pembayaran sama sekali** (tidak ada baris `debt_payments`, tidak ada transaksi aktif lain bertaut selain `debtinit:<id>`) yang dapat dibatalkan; divalidasi dari data DB di dalam transaksi Room. Representasi: transaksi pencairan awal di-VOID (ledger dibalik, riwayat tidak dihapus), baris `debts` mempertahankan `principalAmount` (audit rekonsiliasi mewajibkan pokok > 0 dan paid ≤ pokok) tetapi `paidPrincipalAmount = principalAmount`, `interest=0`, `isSettled=1` dengan `notes` berawalan `[DIBATALKAN]`; tidak ada baris `debt_payments` dibuat. Outstanding 0 + settled → dikecualikan dari daftar aktif, outstanding, forecast, net worth. Nominal semula juga ada pada transaksi VOID dan audit `DEBT_CANCEL`. (Representasi awal principal=0 ditolak oleh audit rekonsiliasi dan validasi restore — ditemukan oleh tes instrumentation CI run 52951231236.) Void ditolak bila membuat saldo akun negatif (seluruh pembatalan di-rollback). Pembatalan tidak dapat dipulihkan (unvoid origination ditolak); catat ulang bila keliru. Backup/restore membawa semua kolom ini sehingga status tetap benar. Batasan: utang tanpa transaksi pencairan awal ikut dibatalkan hanya pada barisnya; tidak ada cascade-void pembayaran (bukan keputusan yang dipilih).

**Aturan penanda `[DIBATALKAN]` (tanpa perubahan skema; status pada commit 9627798+ lokal, BELUM diverifikasi CI):**
- Status batal = `isSettled` **dan** `notes` diawali tepat `[DIBATALKAN]` (`DebtCancelPolicy.isCancelled`). Penanda hanya dibuat oleh `DebtCancelPolicy.cancelled`.
- Jalur tulis `debts.notes`: `createDebt` dan `updateDebtPlanMetadata` menolak catatan pengguna yang diawali penanda; `updateDebtPlanMetadata` juga menolak utang yang sudah dibatalkan; `cancelDebt` menulis penanda; `recordDebtPayment`/VOID tertaut tidak mengubah `notes`; **restore cadangan** memvalidasi lewat `DebtCancelPolicy.restoreMarkerViolation` di `FinoraBackupCodec.decodeAndValidate` (sebelum DB diubah, sehingga restore tetap atomik). Tidak ada impor CSV/XLSX untuk utang.
- Bentuk sah utang batal pada restore: `isSettled`, `paidPrincipalAmount == principalAmount > 0`, `interestPaidOrReceived == 0`, dan tidak ada baris `debt_payments` untuk utang itu. Penanda pada utang lain (aktif, ada pembayaran, nominal tak konsisten) ditolak dan seluruh restore gagal tanpa perubahan data (kebijakan `require` yang sama dengan validasi integritas lain). Cadangan lama tanpa penanda tidak terpengaruh.
- UI: layar Utang memisahkan "Belum Lunas", "Lunas" (settled dan bukan batal), dan "Dibatalkan"; kartu batal tanpa tombol bayar/ubah/hapus.
