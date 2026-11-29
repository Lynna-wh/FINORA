# Verifikasi Offline-First FINORA (v1.1)

## 1. Ketahanan Tanpa Internet

- **Pratinjau Web**: Seluruh penyimpanan memakai IndexedDB lokal (`finora_offline_db` v3), kriptografi memakai WebCrypto API bawaan browser, PDF memakai `jsPDF` lokal, ekspor & impor XLSX serta bundel Android ZIP memakai `JSZip` lokal, dan tidak ada panggilan API backend/cloud untuk operasi keuangan.
- **Native Android**: `AndroidManifest.xml` tetap tidak mendeklarasikan izin `android.permission.INTERNET` maupun `ACCESS_NETWORK_STATE`, sehingga sistem operasi Android secara fisik memblokir akses jaringan aplikasi termasuk untuk `NotificationActionReceiver`, `XlsxImporter`, dan Jetpack Glance Widgets A–E.

## 2. Status Pengujian Offline pada Emulator Android

- **Status**: *Blocked by a documented technical limitation*.
- **Alasan**: Kontainer eksekusi saat ini tidak memiliki `adb`, Android Emulator, maupun Android SDK sehingga pemutusan jaringan emulator, widget Home Screen launcher, dan aksi `PendingIntent` notifikasi di OS Android tidak dapat dijalankan di sini.
- **Daftar Periksa Uji Offline Lokal (untuk dijalankan di Android Studio / Perangkat Fisik)**:
  1. Instal `app-debug.apk` melalui `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
  2. Aktifkan Mode Pesawat (*Airplane Mode*) atau matikan Wi-Fi dan data seluler.
  3. Lakukan onboarding, catat pemasukan, pengeluaran, `REFUND`, transfer, anggaran, tabungan, utang/piutang, serta langganan/tagihan M16.
  4. Uji impor XLSX offline, ekspor laporan PDF/CSV/XLSX, serta cadangan `.finora.json` v3.
  5. Tambahkan Widget FINORA (A–E) ke Home Screen dan uji aksi notifikasi (*Tandai Lunas*, *Tunda 24 Jam*) saat mode pesawat aktif.
  6. Tutup paksa (*Force Stop*) aplikasi, buka kembali, dan verifikasi seluruh saldo serta histori tetap utuh.
