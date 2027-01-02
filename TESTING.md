# Pengujian & Kriteria Penerimaan FINORA (v1.1)

## 1. Hasil Eksekusi Pengujian Otomatis di Workspace Ini

Perintah yang dijalankan: `npm test` (`npx vitest run`).

- **Status**: **LULUS (2 berkas uji · 19/19 tes lulus dalam 9,45 detik)**.
  - `tests/finora.test.ts`: **8/8 tes lulus** (`356 ms`)
  - `tests/v11_modules_and_benchmarks.test.ts`: **11/11 tes lulus** (`7.864 ms`)
- **Cakupan Uji v2.0 + v1.1 yang Benar-Benar Dieksekusi**:
  1. Invarian Rupiah (`Long`/Safe Integer), skenario lengkap 13 langkah (transfer, tabungan virtual, utang, piutang, bunga), *overdraft*, reversal edit transaksi, penghapusan bebas *orphan*, dan penguncian `RECONCILED`.
  2. *(Hashing PIN dihapus bersama fitur App PIN; tidak lagi diuji)* Enkripsi/dekripsi cadangan `AES-256-GCM` & checksum `SHA-256`, isolasi data demo (`isDemo`).
  3. **`REFUND` Penuh/Sebagian (M02/M05/M08/M09)**: Mengurangi pengeluaran neto & anggaran tanpa menaikkan `totalIncome` serta menolak *over-refund*.
  4. **M16 & M23**: Pembuatan langganan/tagihan, preservasi `SubscriptionPriceHistory`, aksi notifikasi *Tunda 24 Jam* (`snoozeNotificationTarget`), serta *Tandai Lunas* atomik & idempoten.
  5. **M17 Kalender Keuangan**: Agregasi 6 sumber agenda (*transaksi, langganan, jadwal berulang, jatuh tempo utang, pengingat, agenda kustom*) tanpa mengubah buku besar.
  6. **M18 Dana Darurat**: Rata-rata kategori esensial terpilih (dikurangi *refund*), progres tabungan tertaut, defisit & ETA.
  7. **M19 Perkiraan Arus Kas**: Proyeksi deterministik `7/30/60/90` hari, pengecualian transfer internal, dan deteksi peringatan defisit.
  8. **M20 Histori Kekayaan Bersih**: Snapshot `ACTUAL` vs `RECONSTRUCTED_ESTIMATE` vs `CURRENT`, dan penandaan `isStale = true` saat ada transaksi *backdated*.
  9. **M21 Perencana Pelunasan Utang & M14 Pencarian Global**: Perbandingan strategi `AVALANCHE`, `SNOWBALL`, `CUSTOM` (*read-only* terhadap buku besar) dan pencarian lintas seluruh modul.
  10. **M10 Offline XLSX Round-Trip & Keamanan**: Ekspor OpenXML 5 lembar -> `parseXlsxWorkbook` -> `previewTabularImport`, sanitasi injeksi formula (`=SUM(1+1)` -> `SUM(1+1)`), serta penolakan ZIP korup.

## 2. Benchmark Skala TypeScript / Node.js (`1.000` / `10.000` / `50.000` Transaksi)

Diukur langsung pada `tests/v11_modules_and_benchmarks.test.ts` (catatan jujur: ini adalah benchmark mesin kalkulasi TypeScript di runtime Node.js/Vitest, **bukan** benchmark runtime SQLite/Android pada perangkat Android fisik):

| Operasi | `N = 1.000` | `N = 10.000` | `N = 50.000` |
| :--- | ---: | ---: | ---: |
| Pembentukan Snapshot + Ledger | 1,2 ms | 24,9 ms | 146,2 ms |
| Pencarian Global + Filter/Sort | 2,5 ms | 23,6 ms | 21,6 ms |
| Ringkasan Periode & Posisi Finansial | 0,8 ms | 2,5 ms | 5,8 ms |
| Rincian Kategori & Tren 6 Bulan | 8,5 ms | 16,5 ms | 20,9 ms |
| Evaluasi Anggaran | 1,1 ms | 3,0 ms | 7,6 ms |
| Saldo Akun + Audit Rekonsiliasi | 5,0 ms | 43,0 ms | 135,4 ms |
| Perkiraan Arus Kas 90 Hari | 34,0 ms | 17,2 ms | 20,9 ms |
| Seri Histori Kekayaan Bersih | 5,2 ms | 14,5 ms | 29,0 ms |
| Pembuatan Laporan CSV + PDF | 148,1 ms | 1.136,6 ms | 3.943,9 ms |
| Pemrosesan Jadwal Berulang | 28,8 ms | 316,2 ms | 1.564,8 ms |
| **Delta Memori Heap (`heapUsed`)** | **8,0 MB** | **31,5 MB** | **98,8 MB** |

## 3. Pengujian Native Android (Tertulis, Membutuhkan JDK/Android SDK Lokal)

- `android/app/src/test/java/com/finora/finance/FinancialEngineTest.kt` (JUnit 4: skenario Rupiah v2.0, `REFUND`, `PlanningEngine` M16–M21, sanitasi formula `XlsxImporter`, dan benchmark 1k/10k).
- `android/app/src/androidTest/java/com/finora/finance/FinoraDatabaseTest.kt` (Room in-memory & `MIGRATION_2_3` non-destruktif, `recordRefund`, serta idempotensi `markSubscriptionPaid`).
- **Status di kontainer ini**: *Blocked by a documented technical limitation* (JDK, Gradle, dan Android SDK/Emulator tidak terpasang di kontainer web ini).

## 4. Ringkasan Kesiapan Modul (`M01–M23`)

| Kelompok | Pratinjau Web Interaktif (`src/`) | Kode Native Android (`android/`) |
| :--- | :--- | :--- |
| **M01–M21** | Implemented and verified (Vite build, `tsc --noEmit`, 19/19 Vitest) | Implemented (menunggu kompilasi Gradle & Android SDK lokal) |
| **M22 & M23** | Simulator web interaktif berlabel eksplisit (terverifikasi TS & UI) | Kode Jetpack Glance A–E & `NotificationActionReceiver` tertulis; eksekusi OS/Launcher Android *Blocked by missing Android SDK/Emulator* |

## Hasil verifikasi CI — branch `verify/anchor-void-snooze`

**Baseline terverifikasi (commit 804327c, run 52740268921):** assembleDebug PASS · lintDebug PASS · JVM 148/148 · instrumentation API 35 53/53 · repeat-run: FLAG_SECURE tunggal 40/40, kelas `FinoraComposeUiTest` 9/10 (lihat flake di bawah).

**Commit 87bb402 (run 52956038297):** build PASS · JVM 151/151 · API 35 instrumentation 56/57 (FAIL: 1) — Cancel Debt (4 tes) dan backup/restore VOID tertaut PASS; satu-satunya kegagalan `testNotificationActionsAndRecordPaymentContextDrain...` di FinoraComposeUiTest.kt:450. Repeat: FLAG_SECURE tunggal 40/40, kelas penuh 9/10. APK CI 87bb402 sha256 415a60e9855cd87b15f62edac5536a5f7abf605b238f89b5997ffe92ee9bb0a5 (audit statis lihat laporan).

**Perubahan lokal setelah 87bb402 (belum di-push, belum di-CI):** bagian UI "Dibatalkan" terpisah dari "Lunas", diagnostik flake (dump state + latensi banner), tes `testRepeatedBackupRestoreIsIdempotent...`. Status: NOT VERIFIED.

**Perubahan lokal setelah 9627798 (belum di-push, belum di-CI):** validasi penanda pada restore (`restoreMarkerViolation` di `decodeAndValidate`). Bukti lokal: harness JVM 48/48 (`restoreMarkerViolationAcceptsOnlyAppShapedCancelledDebts`); tes JVM codec `backupDecoderRejectsForgedCancelMarkerAndAcceptsLegitCancelledDebt` (Stage2DomainAndDataUnitTest) dan tes instrumentation `testRestoreRejectsForgedCancelMarkerOnSettledDebtAtomically`, `testRestoreRejectsMarkerOnActiveDebtAndKeepsLegitCancelledMarkerAcrossRepeatedRestore` BELUM dijalankan (harness lokal tidak bisa mengompilasi kelas Stage2 / tidak ada emulator). Status: NOT VERIFIED.

**Perubahan lokal berikutnya (commit terpisah di atas a95b26f, belum di-push, belum di-CI):** penjagaan agar catatan pengguna tidak bisa diawali penanda `[DIBATALKAN]` dan utang yang sudah dibatalkan tidak bisa diubah lewat `updateDebtPlanMetadata`. Bukti lokal: harness JVM 47/47 (termasuk `userNotesCannotSpoofCancelledMarker`); tes instrumentation `testUserNotesCannotSpoofCancelledStateAndCancelledDebtCannotBeEdited` BELUM dijalankan (tidak ada emulator lokal). Status: NOT VERIFIED.

### Flake `FinoraComposeUiTest`
- Penyebab terbukti (state dump CI): race setup test — activity diluncurkan sebelum `@Before` mengosongkan DB → VM berhenti di `SETTINGS_DATABASE_ERROR`. Diperbaiki di setup test (assertion tidak berubah): kelas penuh 4/10 gagal → 0/10 (fed559a).
- Sisa (juga gagal pada suite penuh 87bb402): 1/10 kegagalan pada `testNotificationActionsAndRecordPaymentContextDrain...` (804327c) dengan penyebab belum teridentifikasi; tidak dapat direproduksi lokal (tanpa emulator). Diagnostik `waitWithDump` ditambahkan (kondisi & timeout tidak berubah) agar kegagalan berikutnya melaporkan keadaan VM/store. Jangan dianggap diperbaiki sampai pengulangan CI bersih dan penyebab diketahui.

### Batasan lingkungan
- APK diaudit statis di dalam CI (artefak tidak dapat diunduh dari lingkungan kerja); keberadaan class di DEX bukan bukti perilaku runtime.

## Celah audit Stage 3 — penutupan lokal (commit setelah `31325eb`)

Semua hasil di bawah adalah subset yang dijalankan pada harness JVM lokal (kompiler Kotlin tertanam + JUnit 4.13.2). Ini BUKAN suite Gradle penuh, BUKAN lint, BUKAN instrumentation API 35, dan BUKAN verifikasi runtime Android.

- `Stage3AuditRegressionTest` (tes baru, 20 tes): aturan kategori esensial (M18), ekspor/impor CSV dan XLSX aktif-saja, penolakan tipe tertaut, baris berstatus VOIDED/REVERSED, pemilih lembar XLSX (M09/M10), daftar tipe jadwal berulang (M13), pengelompokan arah transaksi terhadap sisi kas ledger nyata (M02), evaluasi anggaran (M04), rentang periode laporan (M09). Dijalankan: 20/20.
- `FinancialEngineTest` 5/5 dan `Stage3ModulesUnitTest` 11/11 kini juga dapat dijalankan pada harness (tanpa `DefaultSeedData`).
- Perubahan UI Compose (layar anggaran/tabungan/akun/pencarian, pemilih periode, peran aksesibilitas) hanya diperiksa sintaksisnya (0 galat sintaks, 68 berkas); TIDAK dikompilasi.
- Tes instrumentation baru tidak ditambahkan untuk perubahan UI; perlu dijalankan CI API 35.
- Diagnostik flake notifikasi: `FinoraComposeUiTest.waitWithDump` merekam linimasa status (kondisi dan timeout 5.000 ms tidak berubah); job CI `notification-flake-repeat` menjalankan 30 tes tunggal dan 10 kelas penuh serta mengunggah logcat. Belum dijalankan.


## Remediasi setelah CI run 53258730361 (lokal; belum ada bukti CI untuk commit baru)

Hasil CI nyata run 53258730361 (commit 568352e): build + JVM 174/174; instrumentation 61/61 (perangkat `emulator-5554 - 15` = API 35); FLAG_SECURE 40/40 tunggal dan 10/10 kelas; repetisi notifikasi: tunggal 27 lulus / 3 gagal (run 17 dan 22 = `IllegalStateException setGraph()`, run 25 = timeout `wait[subs-screen]`), kelas 9 OK / 1 gagal (tes LAIN: `testDatabaseReadErrorShowsRecoverableErrorScreenWithoutPinLockout`).

Diverifikasi lokal (harness JVM, BUKAN Gradle/lint/instrumentation): `NavigationGateTest` 6/6, `Stage3AuditRegressionTest` 20/20, `FinancialEngineTest` 5/5, `Stage3ModulesUnitTest` + `ModuleRegistryAndRateConversionTest` 26/26; tes skrip stub 22/22; skrip ringkasan dijalankan pada artefak CI asli (menghasilkan 27/3 dan 9/1, exit 1); pemeriksaan sintaks seluruh pohon 0 galat. TIDAK dijalankan: kompilasi Gradle/Compose, lint, instrumentation (termasuk tes baru `testPendingNavTargetSurvivesRecreationIsRetainedUntilGraphReadyAndConsumedOnce`), ulangan 30+10 setelah perbaikan. Flake belum dinyatakan selesai.
