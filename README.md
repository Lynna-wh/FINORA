# FINORA — Aplikasi Manajemen Keuangan Pribadi Offline-First (v1.1)

> *"Understand Your Money. Control Your Spending. Build Your Future."*

FINORA adalah aplikasi manajemen keuangan pribadi *offline-first* berbahasa Indonesia (`id-ID`, `Asia/Jakarta`, mata uang Rupiah `IDR` presisi integer) berbasis mesin buku besar *double-entry*. Versi **v1.1** memperluas fondasi 15 modul (`M01–M15`) menjadi **23 Modul Inti (`M01–M23`)** secara terpadu tanpa merusak skema atau data pengguna.

## Ringkasan Pengiriman (Dual Delivery)

Karena kontainer eksekusi ini adalah lingkungan Node.js/web tanpa JDK, Android SDK, Gradle, maupun Android Emulator, proyek ini mengirimkan dua artefak sinkron:

1. **Proyek Native Android Kotlin + Jetpack Compose (`v1.1.0`)** di direktori `android/` (`com.finora.finance`, `minSdk = 26`, `targetSdk = 35`, `versionCode = 2`, `versionName = "1.1.0"`) dengan Room v3 + `MIGRATION_2_3`, DataStore, WorkManager, **Jetpack Glance Widgets (A–E)**, **`PendingIntent` Notification Actions (`NotificationActionReceiver`)**, Android Keystore (pemulihan kredensial legacy, tidak mengaktifkan PIN), Storage Access Framework, serta pengujian JUnit & Room. *App PIN dan biometrik dalam aplikasi telah DIHAPUS sepenuhnya dari aplikasi Android native; lihat `SECURITY.md`.* Proyek ini juga dapat diunduh langsung sebagai arsip `.zip` dari menu **Profil & Pengaturan**.
2. **Aplikasi Pratinjau Web Interaktif Offline-First** di `src/` yang berjalan di port `3000` dengan penyimpanan lokal IndexedDB v3, seluruh 23 modul (`M01–M23`), mesin buku besar *double-entry* + `REFUND`, kalkulator perencanaan finansial, grafik SVG, ekspor PDF/CSV/XLSX, impor CSV & XLSX multi-lembar offline, tanpa PIN aplikasi, cadangan terenkripsi AES-256-GCM, serta simulator interaktif berlabel untuk Widget A–E & Aksi Notifikasi Android.

## Daftar 23 Modul Inti (`M01–M23`)

- **M01 Beranda**: Saldo tersedia, aset, liabilitas, kekayaan bersih, arus kas bersih, pengukur anggaran, grafik historis, wawasan jujur, ringkasan tagihan/dana darurat, dan mode sembunyikan nominal.
- **M02 Transaksi & Buku Besar**: Pemasukan, pengeluaran, transfer, **`REFUND` (penuh/sebagian dengan validasi batas sisa)**, edit dengan pembalikan buku besar, duplikasi, hapus bebas *orphan*, lampiran struk lokal, dan jadwal berulang idempoten.
- **M03 Akun & Dompet**: Tunai, bank, e-wallet, tabungan, kustom; arsip/nonaktif; aturan *overdraft*; rekonsiliasi saldo.
- **M04 Kategori & Subkategori**: Kategori pemasukan & pengeluaran Indonesia bawaan beserta warna, arsip, kategori esensial dana darurat, dan dampak net *refund*.
- **M05 Anggaran**: Pengukur setengah lingkaran (*BudgetGauge*), rincian kategori (*BudgetBreakdownCard*), pemotongan pengeluaran bersih saat ada *refund*, dan ambang peringatan 75%/90%/100% kustom.
- **M06 Tabungan**: Target dana dengan pemisahan ketat antara alokasi virtual (tanpa pengeluaran palsu/aset ganda) dan transfer antar-akun, terhubung ke Dana Darurat (M18).
- **M07 Utang & Piutang**: Pencatatan pokok pinjaman/piutang, cicilan sebagian, pemisahan bunga, suku bunga tahunan (APR %), cicilan minimum bulanan, serta integrasi ke Debt Payoff Planner (M21).
- **M08 Analitik**: Tren 6 bulan, rasio tabungan, rata-rata harian, kategori terbesar (memperhitungkan *refund*), dan perlindungan terhadap kesimpulan saat data belum cukup.
- **M09 Laporan Keuangan**: Periode harian hingga seumur hidup & kustom, ekspor PDF, CSV, dan XLSX multi-lembar.
- **M10 Impor & Ekspor**: Impor **CSV & XLSX multi-sheet offline** dengan pemetaan kolom, parsing Rupiah/tanggal/serial Excel, sanitasi injeksi formula (`=`, `+`, `-`, `@`), deteksi duplikat, dan pratinjau galat baris.
- **M11 Cadangan & Pulihkan**: Berkas `.finora.json` berversi (`schemaVersion: 3`) dengan checksum `SHA-256`, enkripsi opsional `AES-256-GCM`, dan validasi ketat sebelum menimpa database.
- **M12 Keamanan & Privasi**: **Android native — implementasi App PIN dan kunci biometrik telah DIHAPUS sepenuhnya dari source dan APK**; tidak ada layar kunci, aktivasi, pemulihan, atau navigasi ber-gerbang PIN. Nilai legacy `pinEnabled`/`biometricEnabled` di Room diabaikan dengan aman (non-destruktif). Perlindungan aktif: `FLAG_SECURE` (larang tangkapan layar bila diaktifkan), `hideAmounts`, cadangan terenkripsi `AES-256-GCM`, validasi impor/pemulihan, masking nominal pada notifikasi & widget, serta perlindungan komponen Android (`exported="false"`, `PendingIntent.FLAG_IMMUTABLE`). **Pratinjau Web (`src/`)** mengikuti keputusan produk yang sama: tidak ada kunci PIN aplikasi; lihat `SECURITY.md`.
- **M13 Notifikasi & Pengingat**: Pengingat lokal untuk tagihan (M16), jatuh tempo utang, dan jadwal kustom (WorkManager di Android).
- **M14 Pencarian Global**: Pencarian lintas **transaksi, dompet & akun, kategori, anggaran, tabungan, utang/piutang, dan langganan/tagihan**.
- **M15 Pengaturan & Onboarding**: Tema gelap/terang/sistem, format tanggal, alat audit rekonsiliasi, pengelola data demo terisolasi, akses simulator widget/notifikasi, dan ekspor proyek Android ZIP.
- **M16 Subscription & Bill Manager**: Siklus mingguan–kustom, riwayat perubahan tarif (`SubscriptionPriceHistory`), *Mark as Paid* atomik idempoten per `cycleKey`, dan log pembayaran.
- **M17 Financial Calendar**: Tampilan bulanan, minggu, dan agenda harian gabungan 6 sumber agenda tanpa duplikasi buku besar.
- **M18 Emergency Fund Planner**: Kategori esensial terpilih, target `3/6/9/12/kustom` bulan, penautan tabungan, saran setoran bulanan & ETA bulan.
- **M19 Cash Flow Forecast**: Proyeksi deterministik `7/30/60/90` hari (mengecualikan transfer internal), peringatan defisit/saldo rendah, dan slider simulasi hipotesis.
- **M20 Net Worth History**: Snapshot `ACTUAL` vs `RECONSTRUCTED_ESTIMATE` vs `CURRENT`, tren bulanan/kuartalan/tahunan, serta deteksi snapshot *stale* saat ada transaksi *backdated*.
- **M21 Debt Payoff Planner**: Strategi *Avalanche*, *Snowball*, dan *Custom Priority* beserta penghematan bunga vs baseline (simulasi *read-only* tanpa mengubah buku besar).
- **M22 Home Screen Widgets**: 5 native Jetpack Glance `GlanceAppWidget` Kotlin (Widget A–E) + simulator web interaktif berlabel.
- **M23 Notification Actions**: `NotificationActionReceiver` + `PendingIntent` Kotlin (*Tandai Lunas*, *Tunda 24 Jam*, *Catat Pembayaran*, *Lihat Detail*) + simulator web berlabel.

## Catatan Status Utang Batal (Stage 3, belum diverifikasi CI)
Utang tanpa pembayaran dapat dibatalkan (transaksi pencairan di-VOID, riwayat dan audit dipertahankan). Penanda `[DIBATALKAN]` pada catatan dilindungi: tidak dapat diketik pengguna, utang batal tidak dapat diubah, dan restore cadangan menolak penanda palsu. Lihat `DATABASE_SCHEMA.md` dan `TESTING.md` untuk status pengujian.

## Dokumen Terkait

- [FINORA_WALKTHROUGH.md](FINORA_WALKTHROUGH.md) — Walkthrough kanonik 23 modul, hasil benchmark 1k/10k/50k, daftar berkas, & panduan GitHub
- [ARCHITECTURE.md](ARCHITECTURE.md)
- [DATABASE_SCHEMA.md](DATABASE_SCHEMA.md)
- [FINANCIAL_RULES.md](FINANCIAL_RULES.md)
- [SECURITY.md](SECURITY.md)
- [TESTING.md](TESTING.md)
- [OFFLINE_VERIFICATION.md](OFFLINE_VERIFICATION.md)
- [BUILD_AND_INSTALL.md](BUILD_AND_INSTALL.md)
- [CHANGELOG.md](CHANGELOG.md)
- [PROGRESS.md](PROGRESS.md)
