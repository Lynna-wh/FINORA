# Arsitektur Sistem FINORA (v1.1)

FINORA menerapkan arsitektur berlapis (*Clean / MVVM Architecture*) agar seluruh perhitungan keuangan bersifat tunggal, deterministik, dan dapat diaudit baik di Android native (`android/`) maupun di pratinjau web (`src/`).

## Diagram Arsitektur

```
┌─────────────────────────────────────────────────────────────────────┐
│                        PRESENTATION & WIDGET LAYER                  │
│  Jetpack Compose + Jetpack Glance Widgets A–E (Android)             │
│  NotificationActionReceiver (PendingIntent) + Deep Links (Android)  │
│  React + Tailwind v4 + Interactive Widget/Notif Simulator (Web)     │
│  All 23 Modules (M01–M23) · Global Search M14 · QuickActionModal    │
└───────────────────────────────┬─────────────────────────────────────┘
                                │ StateFlow / Reactive Subscription
┌───────────────────────────────▼─────────────────────────────────────┐
│                CENTRAL FINANCIAL & PLANNING ENGINES                 │
│  FinancialEngine (Kotlin) / financialEngine.ts (TypeScript)         │
│  PlanningEngine (Kotlin)  / planningEngine.ts (TypeScript)          │
│  · Double-Entry Ledger Builder (Debits == Credits, incl. REFUND)    │
│  · M16 Subscriptions · M17 Calendar · M18 Emergency Fund            │
│  · M19 Cash Flow Forecast · M20 Net Worth History · M21 Debt Payoff │
│  · Reconciliation Audit (Orphans, Mismatches, Duplicate Keys)       │
└───────────────────────────────┬─────────────────────────────────────┘
                                │ Atomic DB Transactions
┌───────────────────────────────▼─────────────────────────────────────┐
│                 DATA, SECURITY & EXPORT INFRASTRUCTURE              │
│  Room / SQLite v3 + MIGRATION_2_3 (Android) · IndexedDB v3 (Web)    │
│  AES-256-GCM Backup + PBKDF2 + SHA-256 · tanpa PIN aplikasi (Android)│
│  PdfDocument / jsPDF · OpenXML XLSX Export & Offline XLSX Import    │
│  WorkManager + BroadcastReceiver + FinoraWidgetUpdater              │
└─────────────────────────────────────────────────────────────────────┘
```

## Prinsip Desain Arsitektur

1. **Satu Sumber Kebenaran Akuntansi**: Layar Dasbor, Anggaran, Dompet, Laporan, Dana Darurat, Perkiraan Arus Kas, dan Widget semuanya membaca output dari `FinancialEngine` dan `PlanningEngine` sehingga angka antar-layar tidak pernah berselisih.
2. **Simulasi *Read-Only* Terpisah**: Perencana Pelunasan Utang (M21), Perkiraan Arus Kas (M19), dan Kalender Keuangan (M17) tidak pernah menulis transaksi semu ke buku besar atau memodifikasi `cachedBalance`.
3. **Operasi Atomik & Idempoten**: Setiap mutasi transaksi, `REFUND`, maupun *Tandai Lunas* langganan (`sub:{id}:{cycleKey}`) dieksekusi di dalam `db.withTransaction` (Android) atau salinan snapshot tervalidasi + penulisan IndexedDB tunggal (Web) dengan `postingKey` unik.
4. **Pemisahan Data Demo (`isDemo`)**: Data demo untuk seluruh modul (termasuk langganan, agenda kalender, dan snapshot kekayaan bersih) ditandai eksplisit sehingga dapat dimuat dan dibersihkan tanpa menyentuh data asli pengguna.
