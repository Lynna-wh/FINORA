# Changelog FINORA

## [Unreleased] - 2026-12-30 (branch verify/anchor-void-snooze)

### Ditambahkan / Diubah
- **Room v4**: `anchorDay` (transaksi berulang & langganan), `snoozedUntilMillis`; `MIGRATION_3_4`; `4.json` dari kompiler Room.
- **Snooze** hanya menggeser `snoozedUntilMillis`; tanggal jatuh tempo asli, kunci siklus, dan anchor tidak berubah.
- **VOID** menggantikan hapus fisik untuk transaksi berdampak pembukuan, termasuk pembalikan/pemulihan atomik untuk utang, target tabungan, dan pembayaran tagihan; UI "Pulihkan".
- **Perbaikan**: validasi amplop cadangan menolak `schemaVersion` 4 (cadangan baru tidak dapat dipulihkan); `BigInteger.longValueExact` (API 31) diganti agar aman di minSdk 26; urutan antrean aksi notifikasi kini deterministik; `FinoraRoot` kehilangan satu `}` sehingga build main gagal.
- **Cancel Debt** (hanya utang tanpa pembayaran), atomik; regresi backup/restore untuk transaksi VOID tertaut; diagnostik flake instrumentation.
- **Penanda batal utang**: catatan pengguna tidak boleh diawali `[DIBATALKAN]`; utang batal tidak dapat diubah; restore cadangan menolak penanda yang tidak sah (bukan bentuk utang batal tanpa pembayaran). Layar Utang punya bagian "Dibatalkan". Status: perubahan lokal, belum CI.
- CI: trigger `verify/**`, lint, anotasi hasil tes, artefak skema Room.

### Remediasi setelah CI run 53258730361 (commit 568352e; lokal, belum dipublikasikan)
- **Crash navigasi** (`NavController.getGraph()` saat `recreate()`; dibuktikan oleh stack trace run tunggal 17 dan 22): `FinoraRoot` kini memakai `NavigationGate` (murni) dan `isNavGraphReady`; target navigasi tertunda DIPERTAHANKAN sampai graf NavHost terpasang lalu dikonsumsi tepat sekali. `navigateTopLevel` mengembalikan `false` (tanpa menyentuh `graph`) bila graf belum siap.
- **Workflow repetisi notifikasi**: `repeat_notification_flake.sh` tidak lagi `exit 0` tanpa syarat; `summarize_notification_repeat.sh` mengklasifikasi tiap run (PASS/FAIL, ASSERTION/CRASH, kelas gagal-dieksekusi vs tes-dalam-kelas gagal), memverifikasi `ok + fail = total`, dan keluar non-nol pada kegagalan, output hilang/rusak, atau hitungan tidak konsisten. Tes regresi skrip dengan output stub: `test_notification_repeat_scripts.sh` (dijalankan di job build).
- **Diagnostik saja** (asersi dan timeout tidak berubah): log `FinoraNav` (cabang `FinoraRoot`, keputusan efek navigasi, rute/destinasi), snapshot status tambahan pada `waitWithDump`, linimasa khusus untuk `testDatabaseReadErrorShowsRecoverableErrorScreenWithoutPinLockout`. Akar masalah run 25 (`wait[subs-screen]`) dan kelas-1 BELUM diketahui.

- **Celah audit Stage 3 (belum diverifikasi runtime Android/Gradle)**:
  - M18: satu aturan kategori esensial bersama (cocok persis per-token; daftar kosong = semua kategori) dipakai engine dan UI; UI hanya menampilkan kategori pengeluaran; CSV dinormalisasi saat simpan.
  - M09/M10: ekspor CSV/XLSX hanya memuat transaksi aktif (baris VOIDED/REVERSED tidak lagi dapat diimpor ulang sebagai POSTED); kolom CSV `Akun` memakai nama akun; impor menolak tipe yang memerlukan catatan tertaut (pokok utang/piutang, tabungan, refund, saldo awal, rekonsiliasi), melewati baris berstatus VOIDED/REVERSED, memilih lembar transaksi pada workbook XLSX, dan memetakan kolom kategori.
  - M09: pemilih periode laporan (bulan ini, bulan lalu, 3 bulan terakhir, tahun ini; kalender Asia/Jakarta) untuk kartu arus kas, PDF, dan CSV.
  - M13: layar notifikasi menghormati `hideAmounts`; jadwal berulang hanya untuk tipe mandiri (pemasukan, pengeluaran, transfer, transfer tabungan); pemilih kategori difilter menurut jenis.
  - M02/M01: filter Masuk/Keluar mencakup tipe utang/piutang; dialog void/refund menghormati `hideAmounts`; beranda hanya menampilkan transaksi aktif dengan keadaan kosong.
  - Privasi nominal: Akun, Anggaran, Target Tabungan, Pencarian, dan dialog bayar utang kini menghormati `hideAmounts`.
  - Anggaran: layar menampilkan pengeluaran nyata dari `FinancialEngine.evaluateBudgets` (sebelumnya dikodekan 0); kontrol tanpa fungsi dihapus; hapus anggaran/target tabungan kini dapat dijangkau dengan dialog konfirmasi.
  - Aksesibilitas (sumber): `Role.Button`/`Role.DropdownList` pada baris yang dapat diklik, live region pada banner hasil operasi.
  - CI: job `notification-flake-repeat` (hanya push, aditif) dan diagnostik linimasa status pada tes notifikasi. Flake BELUM terselesaikan.


## [1.1.0] - 2026-11-29

### Ditambahkan & Diperluas (`M01–M23`)
- **Penanganan Pengembalian Dana (`REFUND`)**: Dukungan *refund* penuh & sebagian pada transaksi pengeluaran dengan entri ledger *double-entry*, validasi batas atas nominal asal, serta pemotongan akurat pada pengeluaran neto, kategori, anggaran (M05), analitik (M08), dan laporan (M09) tanpa menggelembungkan pemasukan.
- **Impor XLSX Offline Multi-Sheet (M10)**: Pembaca `.xlsx` lokal (`JSZip` di web, `ZipInputStream + XmlPullParser` di Android) dengan pemilih lembar kerja, parsing tanggal/serial Excel, pratinjau valid/duplikat/galat, dan sanitasi karakter formula (`=`, `+`, `-`, `@`).
- **M16 Subscription & Bill Manager**: Pengelolaan langganan & tagihan utilitas, riwayat perubahan tarif (`SubscriptionPriceHistory`), serta pembayaran *Tandai Lunas* atomik idempoten per `cycleKey`.
- **M17 Financial Calendar**: Kalender finansial bulanan, mingguan, dan agenda harian gabungan 6 sumber tanpa duplikasi posting buku besar.
- **M18 Emergency Fund Planner**: Penghitungan kebutuhan dana darurat berdasarkan kategori esensial terpilih, target bulan kustom, progres tabungan tertaut, dan estimasi bulan tercapai.
- **M19 Cash Flow Forecast**: Proyeksi saldo harian deterministik (`7/30/60/90` hari), pengecualian transfer internal, peringatan defisit/saldo rendah, dan simulasi hipotesis.
- **M20 Net Worth History**: Grafik & tabel histori kekayaan bersih (`MONTHLY`/`QUARTERLY`/`YEARLY`) dengan pembeda `ACTUAL` vs `RECONSTRUCTED_ESTIMATE` vs `CURRENT` dan deteksi otomatis snapshot *stale* saat ada transaksi *backdated*.
- **M21 Debt Payoff Planner**: Simulator pelunasan utang *Avalanche*, *Snowball*, dan *Custom Priority* (*read-only* terhadap buku besar) beserta suku bunga tahunan & perbandingan bunga hemat.
- **M22 Home Screen Widgets (A–E) & M23 Notification Actions**: 5 widget native Jetpack Glance Kotlin (`FinoraGlanceWidgets.kt`) dan `NotificationActionReceiver` dengan `PendingIntent.FLAG_IMMUTABLE`, serta simulator interaktif berlabel eksplisit di pratinjau web.
- **Skema v3 Non-Destruktif**: `FinoraDatabase.MIGRATION_2_3` (Room v3) dan `DB_VERSION = 3` (IndexedDB), memperluas `M14` Pencarian Global lintas semua modul, serta 19 suite Vitest termasuk benchmark 1k / 10k / 50k transaksi.

## [2.0.0] - 2026-11-29

### Ditambahkan
- **Arsitektur Buku Besar Ganda (Double-Entry)**: Mesin akuntansi terpusat dengan integer Rupiah (`Long`) untuk saldo akun, arus kas bersih, aset, liabilitas, kekayaan bersih, anggaran, tabungan, serta utang & piutang (memisahkan pokok dan bunga).
- **Fondasi 15 Modul Awal (M01–M15)** pada pratinjau web interaktif offline-first (IndexedDB) dan struktur sumber native Android Kotlin/Jetpack Compose (`com.finora.finance`).
- **Keamanan, Cadangan, Ekspor & Pengujian Dasar**: Hashing PIN `PBKDF2-HMAC-SHA256`, enkripsi cadangan `AES-256-GCM`, ekspor PDF/CSV/XLSX, impor CSV, serta 8 suite uji Vitest.
