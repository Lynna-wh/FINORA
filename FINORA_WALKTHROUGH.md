# FINORA — Canonical Walkthrough & 23-Module Verification Tracker

**Versi Aplikasi:** `v1.1.0` (`versionCode = 2`, Ekstensi Terpadu 23 Modul dari Fondasi `v2.0`)  
**ID Paket Android:** `com.finora.finance`  
**Bahasa / Zona Waktu / Mata Uang:** Bahasa Indonesia (`id-ID`) · `Asia/Jakarta` · Integer `IDR` (`Long` / Safe Integer)  
**Repositori GitHub Target:** `https://github.com/Lynna-wh/FINORA` (cabang `main`)

---

## 1. Ringkasan Eksekusi & Kejujuran Lingkungan

Seluruh **23 modul inti FINORA (`M01–M23`)**, mekanisme `REFUND`, impor `.xlsx` offline, migrasi database non-destruktif `v2 -> v3`, simulator interaktif Web untuk Widget & Aksi Notifikasi, pengujian otomatis, benchmark skala (`1.000 / 10.000 / 50.000` transaksi), dan pembaruan 10 dokumen proyek telah diselesaikan.

**Keterbatasan Lingkungan Kontainer (Dilaporkan Jujur):**
- Kontainer Node.js ini **tidak** memiliki JDK, Gradle, Android SDK (`sdkmanager`), `adb`, emulator Android, maupun CLI/kredensial GitHub (`gh`).
- Oleh karena itu, kode sumber native Android (`android/`) sudah ditulis lengkap dan masuk dalam arsip ekspor ZIP aplikasi, **tetapi kompilasi `app-debug.apk`, pengujian `connectedDebugAndroidTest`, serta eksekusi launcher Jetpack Glance Widget & `PendingIntent` OS Android berstatus `BLOCKED`** hingga dikompilasi di lingkungan Android Studio / JDK lokal Anda.
- Seluruh angka performa dan pengujian di dokumen ini berasal dari eksekusi nyata `tsc --noEmit`, `vite build`, dan `npx vitest run` di workspace ini—**tidak ada data atau hasil test Android yang direkayasa**.

---

## 2. Tabel Status Akhir 23 Modul Inti (`M01–M23`)

| Kode | Modul | Status Web Preview (`src/`) | Status Sumber Native Android (`android/`) | Bukti & Catatan Kejujuran |
| :--- | :--- | :--- | :--- | :--- |
| **M01** | Beranda / Dashboard | `PASS` | `CODE_READY` (build `BLOCKED` SDK) | Ringkasan saldo, arus kas, anggaran, tagihan M16, dana darurat M18, dan widget cepat terverifikasi (`vite build` + `tsc`). |
| **M02** | Transaksi & Buku Besar | `PASS` | `CODE_READY` (build `BLOCKED` SDK) | Pemasukan, pengeluaran, transfer, reversal edit, hapus bebas orphan, & **`REFUND` penuh/sebagian** lolos Vitest. |
| **M03** | Akun & Dompet | `PASS` | `CODE_READY` | Multi-dompet, arsip, aturan overdraft, dan rekonsiliasi buku besar lolos uji regresi. |
| **M04** | Kategori & Subkategori | `PASS` | `CODE_READY` | Kategori default Indonesia, kategori esensial dana darurat, & pemotongan pengeluaran neto saat ada refund. |
| **M05** | Anggaran | `PASS` | `CODE_READY` | `BudgetGauge`, `BudgetBreakdownCard`, & pemotongan belanja anggaran oleh `REFUND` terverifikasi Vitest. |
| **M06** | Tabungan | `PASS` | `CODE_READY` | Tabungan virtual vs transfer antar-akun + tautan ke Dana Darurat (M18) tanpa double-counting aset. |
| **M07** | Utang & Piutang | `PASS` | `CODE_READY` | Pemisahan pokok vs bunga + kolom APR %, cicilan minimum, & urutan prioritas M21. |
| **M08** | Analitik | `PASS` | `CODE_READY` | Tren 6 bulan, kategori terbesar, & rata-rata harian memperhitungkan pengurangan `REFUND`. |
| **M09** | Laporan Keuangan | `PASS` | `CODE_READY` | Filter periode lengkap, konsistensi `grossExpense`/`totalRefunds`/`totalExpense`, ekspor PDF/CSV/XLSX. |
| **M10** | Impor & Ekspor | `PASS` | `CODE_READY` | Impor CSV & **impor `.xlsx` offline multi-sheet** (`parseXlsxWorkbook` / `XlsxImporter`) + sanitasi formula (`=,+,-,@`) + penolakan ZIP rusak lolos Vitest. |
| **M11** | Cadangan & Pulihkan | `PASS` | `CODE_READY` | Cadangan `.finora.json` `schemaVersion: 3` terenkripsi `AES-256-GCM` + `SHA-256` & kompatibel snapshot v2. |
| **M12** | Keamanan & Privasi | `PASS` | `CODE_READY` | PBKDF2 PIN + cooldown, `hideAmounts` & `pinEnabled` dihormati di Widget M22 & simulator. |
| **M13** | Notifikasi & Pengingat | `PASS` | `CODE_READY` | Pengingat lokal + sinkronisasi pengingat tagihan M16 & WorkManager Android. |
| **M14** | Pencarian Global | `PASS` | `CODE_READY` | Diperluas lintas Transaksi, Akun, Kategori, Anggaran, Tabungan, Utang/Piutang, & Langganan (`globalSearchAllModules` lolos Vitest). |
| **M15** | Pengaturan & Onboarding | `PASS` | `CODE_READY` | Tema gelap/terang, akses langsung Simulator Widget/Notifikasi, rekonsiliasi, isolasi data demo, & ekspor ZIP Android v1.1.0. |
| **M16** | Subscription & Bill Manager | `PASS` | `CODE_READY` | Siklus mingguan–kustom, `SubscriptionPriceHistory`, & *Tandai Lunas* idempoten (`sub:{id}:{cycleKey}`) lolos Vitest. |
| **M17** | Financial Calendar | `PASS` | `CODE_READY` | Tampilan bulanan, minggu, & agenda harian gabungan 6 sumber tanpa duplikasi buku besar (`buildFinancialCalendarEvents` lolos Vitest). |
| **M18** | Emergency Fund Planner | `PASS` | `CODE_READY` | Kategori esensial, target `3/6/9/12/kustom` bulan, progres tabungan tertaut, & ETA bulan lolos Vitest. |
| **M19** | Cash Flow Forecast | `PASS` | `CODE_READY` | Proyeksi `7/30/60/90` hari, pengecualian transfer internal, peringatan defisit, & slider skenario lolos Vitest. |
| **M20** | Net Worth History | `PASS` | `CODE_READY` | Snapshot `ACTUAL` vs `RECONSTRUCTED_ESTIMATE` vs `CURRENT` (`MONTHLY/QUARTERLY/YEARLY`) & deteksi *stale* otomatis saat transaksi *backdated* lolos Vitest. |
| **M21** | Debt Payoff Planner | `PASS` | `CODE_READY` | Strategi `AVALANCHE`, `SNOWBALL`, `CUSTOM` (*read-only* terhadap buku besar) + penghematan bunga lolos Vitest. |
| **M22** | Home Screen Widget | `PASS` (Simulator Web Berlabel) | `BLOCKED` (runtime Android) / `CODE_READY` | 5 native Jetpack Glance Widgets (`FinoraGlanceWidgets.kt` + 5 XML) & simulator web interaktif terverifikasi; pengujian launcher Android menunggu Android SDK. |
| **M23** | Notification Actions | `PASS` (Simulator Web Berlabel) | `BLOCKED` (runtime Android) / `CODE_READY` | `NotificationActionReceiver` (`exported="false"`, `PendingIntent.FLAG_IMMUTABLE`), *Mark Paid* idempoten & *Snooze 24h* lolos Vitest; eksekusi OS Android menunggu Android SDK. |

---

## 3. Hasil Pengujian & Benchmark Skala Terverifikasi

### A. Verifikasi Kompilasi, Lint, & Unit Test
- **`tsc --noEmit` (`npm run lint`)**: **LULUS (0 error)**
- **`vite build` (`npm run build`)**: **LULUS**
- **`npx vitest run` (`npm test`)**: **LULUS — 2 berkas, 19/19 tes (`9,45 detik`)**
  - `tests/finora.test.ts`: **8/8 tes lulus** (`356 ms`)
  - `tests/v11_modules_and_benchmarks.test.ts`: **11/11 tes lulus** (`7.864 ms`)

### B. Benchmark Skala Nyata TypeScript / Node.js (`1.000` / `10.000` / `50.000` Transaksi)
*(Catatan jujur: diukur pada `npx vitest run` menggunakan Node.js v22, bukan perangkat Android fisik)*

| Operasi | `N = 1.000` | `N = 10.000` | `N = 50.000` |
| :--- | ---: | ---: | ---: |
| Pembentukan Snapshot + Entri Ledger | 1,2 ms | 24,9 ms | 146,2 ms |
| Pencarian Global + Filter & Sortir | 2,5 ms | 23,6 ms | 21,6 ms |
| Ringkasan Periode & Posisi Finansial | 0,8 ms | 2,5 ms | 5,8 ms |
| Rincian Kategori & Tren 6 Bulan | 8,5 ms | 16,5 ms | 20,9 ms |
| Evaluasi Anggaran | 1,1 ms | 3,0 ms | 7,6 ms |
| Saldo Akun + Audit Rekonsiliasi | 5,0 ms | 43,0 ms | 135,4 ms |
| Perkiraan Arus Kas 90 Hari | 34,0 ms | 17,2 ms | 20,9 ms |
| Seri Histori Kekayaan Bersih | 5,2 ms | 14,5 ms | 29,0 ms |
| Generasi Laporan CSV + PDF | 148,1 ms | 1.136,6 ms | 3.943,9 ms |
| Pemrosesan Jadwal Berulang | 28,8 ms | 316,2 ms | 1.564,8 ms |
| **Delta Memori Heap (`heapUsed`)** | **8,0 MB** | **31,5 MB** | **98,8 MB** |

---

## 4. Inventaris Berkas Utama v1.1

### Web Preview (`src/` & `tests/`)
- **Domain & Database**: `src/domain/types.ts`, `src/domain/defaults.ts`, `src/domain/financialEngine.ts`, `src/domain/planningEngine.ts`, `src/data/database.ts`, `src/io/exporters.ts`
- **Komponen & Layar UI**: `src/App.tsx`, `src/components/DesignSystem.tsx`, `src/components/GlobalSearchModal.tsx`, `src/screens/HomeScreen.tsx`, `src/screens/TransactionsScreen.tsx`, `src/screens/ReportsScreen.tsx`, `src/screens/SubscriptionsScreen.tsx`, `src/screens/CalendarScreen.tsx`, `src/screens/PlanningScreen.tsx`, `src/screens/DebtScreen.tsx`, `src/screens/WidgetsNotificationsSimulatorScreen.tsx`, `src/screens/ProfileSettingsScreen.tsx`
- **Pengujian**: `tests/finora.test.ts`, `tests/v11_modules_and_benchmarks.test.ts`

### Native Android Kotlin (`android/`)
- **Gradle & Manifest**: `android/gradle/libs.versions.toml`, `android/app/build.gradle.kts`, `android/app/src/main/AndroidManifest.xml`
- **Model, Room v3, & Engine**: `Models.kt`, `Entities.kt`, `FinoraDatabase.kt` (`MIGRATION_2_3`), `FinancialEngine.kt`, `PlanningEngine.kt`, `FinoraRepository.kt`, `DocumentExporters.kt` (`XlsxImporter`)
- **Widget, Notifikasi & Deep Link**: `widget/FinoraGlanceWidgets.kt`, `notification/NotificationActionReceiver.kt`, `worker/FinoraWorkers.kt`, `MainActivity.kt`, `res/xml/widget_*_info.xml` (5 berkas), `res/values/strings.xml`
- **Tes Android**: `src/test/.../FinancialEngineTest.kt`, `src/androidTest/.../FinoraDatabaseTest.kt`

---

## 5. Panduan Mengunggah ke GitHub (`https://github.com/Lynna-wh/FINORA`)

Kontainer ini sudah menginisialisasi repositori Git lokal pada cabang `main` dengan `remote origin` terarah ke `https://github.com/Lynna-wh/FINORA.git`, dan **tidak** menyimpan rahasia/API key (`.env*` diabaikan `.gitignore`).

Untuk mendorong (*push*) ke repositori GitHub Anda dari mesin lokal:

```bash
# 1. Unduh atau salin folder proyek ini ke mesin lokal Anda, lalu verifikasi remote & status:
git status
git log --oneline -n 5
git remote -v

# 2. Pastikan otentikasi GitHub (SSH key atau GitHub CLI / Personal Access Token) aktif, lalu push:
git push -u origin main
```

Jika repositori jarak jauh sudah memiliki commit awal (mis. README bawaan GitHub) yang berbeda riwayat:

```bash
git pull origin main --allow-unrelated-histories
git push -u origin main
```

Untuk membangun APK debug Android setelah mengekstrak/mengkloning repositori:

```bash
cd android
./gradlew assembleDebug
./gradlew testDebugUnitTest
```
