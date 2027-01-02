# Arsitektur Keamanan & Privasi FINORA (v1.1)

> **Catatan Kebijakan Rilis Saat Ini:**
> **App-level PIN dan kunci Biometrik telah DIHAPUS sepenuhnya dari aplikasi Android native** (`PinSecurityManager`, `PinLockScreen`, `PinSecurityController`, `APP_PIN_FEATURE_ENABLED`, dependensi `androidx.biometric` dan `androidx.security-crypto` tidak ada lagi di source maupun APK).
> Startup, resume, navigasi, process recreation, widget Glance, dan aksi notifikasi **tidak** memblokir atau meminta PIN/biometrik; kolom legacy Room `pinEnabled`/`biometricEnabled` diabaikan secara aman dan non-destruktif (tetap tersimpan, tidak pernah mengunci aplikasi) tanpa menghapus data pengguna.
>
> **Cakupan per platform:**
> - **Android native (`android/`)**: tidak ada App PIN maupun kunci biometrik dalam aplikasi; keamanan mengandalkan kunci layar perangkat Android. Perlindungan yang aktif: `FLAG_SECURE` (opsional), `hideAmounts`, cadangan terenkripsi AES-256-GCM, validasi impor/pemulihan, masking nominal pada widget & notifikasi, `NotificationActionReceiver` `exported="false"`, serta `PendingIntent.FLAG_IMMUTABLE`.
> - **Pratinjau Web (`src/`)**: implementasi PIN (`PinLockScreen.tsx`, `hashPinPBKDF2`, `verifyPinPBKDF2`, formulir onboarding/pengaturan PIN) juga telah DIHAPUS; kolom legacy pada snapshot IndexedDB diabaikan. Cadangan AES-256-GCM + PBKDF2 + SHA-256 tetap aktif; dokumentasi di bawah adalah catatan historis P0.
> Perlindungan independen tetap **AKTIF**: `FLAG_SECURE`, `hideAmounts`, enkripsi cadangan terautentikasi (`BackupCryptoManager` AES-256-GCM + SHA-256), `NotificationActionStore`, `NotificationActionReceiver` (`exported="false"` + `FLAG_IMMUTABLE`), validasi SAF/impor, dan arsitektur offline-first tanpa izin `INTERNET`.
> Bagian di bawah ini tetap dipertahankan sebagai catatan historis desain P0.

## 1. Perlindungan PIN, Widget, & Autentikasi *(Catatan Historis P0 — Implementasi PIN Android & Web Telah Dihapus)*

- **[DIHAPUS — historis P0]** PIN di-hash menggunakan `PBKDF2-HMAC-SHA256` (100.000 iterasi) dengan salt acak 16-byte per pengguna.
- **[DIHAPUS — historis P0]** Batas percobaan & cooldown: setelah 5 kali kegagalan verifikasi PIN, aplikasi memberlakukan jeda kunci bertingkat (`30 detik`, `60 detik`, dst. hingga `300 detik`).
- **Android Keystore & Biometrik (dihapus)**: implementasi lama di `SecurityManagers.kt` (`PinSecurityManager`, `EncryptedSharedPreferences`, `BiometricPrompt`) telah dihapus; yang tersisa hanya `BackupCryptoManager` (AES-256-GCM + PBKDF2 + SHA-256 untuk cadangan).
- **Privasi Layar Android, Widget M22 & Notifikasi M23**:
  - `MainActivity` mengaktifkan `WindowManager.LayoutParams.FLAG_SECURE` untuk mencegah tangkapan layar pada aplikasi.
  - Jetpack Glance Widgets A–E (`FinoraGlanceWidgets.kt`) dan simulator web (`src/screens/WidgetsNotificationsSimulatorScreen.tsx`) menyamarkan nominal saat `hideAmounts` aktif atau pengaturan belum tersedia; flag legacy `pinEnabled` diabaikan.
  - `hideAmounts` menyamarkan **nominal uang** (saldo, batas, target, nominal transaksi/tagihan). Nama (akun, anggaran, target, langganan) dan persentase progres tidak disamarkan; widget Tagihan Mendatang menampilkan nama langganan dan tanggal jatuh tempo dengan nominal tersamar. Ini perilaku yang didokumentasikan, bukan asumsi baru; jika nama harus disamarkan, itu keputusan produk terpisah.
  - Layar Akun, Anggaran, Target Tabungan, Pencarian, Notifikasi, dan dialog void/refund/bayar utang kini menghormati `hideAmounts` (sebelumnya sebagian menampilkan nominal apa adanya). Pratinjau impor CSV/XLSX sengaja tidak menyamarkan nominal agar dapat diverifikasi pengguna sebelum disimpan (keputusan produk terbuka). Belum diverifikasi runtime Android.
  - `NotificationActionReceiver` dideklarasikan dengan `android:exported="false"`, `PendingIntent.FLAG_IMMUTABLE`, dan validasi payload eksplisit agar aplikasi eksternal tidak dapat memalsukan aksi pembayaran.

## 2. Keamanan Impor CSV / XLSX & Cadangan

- **Sanitasi Formula Impor (M10)**: Pembaca CSV maupun OpenXML XLSX offline (`parseXlsxWorkbook` / `XlsxImporter.kt`) membersihkan karakter awalan berisiko injeksi formula (`=`, `+`, `-`, `@`, `\t`, `\r`) pada sel deskripsi dan catatan sebelum pratinjau/impor, serta membatasi jumlah baris maksimum (`25.000` baris/lembar) dan memvalidasi arsip ZIP secara aman.
- **Cadangan Terenkripsi (`.finora.json`)**: Menggunakan kata sandi terpisah dari PIN aplikasi dengan derivasi kunci `PBKDF2-HMAC-SHA256` (120.000 iterasi) dan enkripsi terautentikasi `AES-256-GCM` plus checksum integritas `SHA-256`.
- **Validasi Pra-Restore**: Berkas cadangan didekripsi, diverifikasi checksum `SHA-256`, versi skema (`v2` dan `v3`), dan audit konsistensi buku besar *sebelum* mengganti basis data aktif.
- **Kejujuran Status Enkripsi Database**:
  - Pada pratinjau web, penyimpanan IndexedDB menggunakan isolasi *origin* browser (tidak dienkripsi di level IndexedDB), sementara berkas ekspor cadangan terenkripsi memakai WebCrypto `AES-256-GCM` yang diuji oleh suite Vitest.
  - Pada Android native tidak ada lagi `EncryptedSharedPreferences` (dihapus bersama PIN); enkripsi SQLite tingkat berkas penuh memerlukan integrasi dan pengujian dependensi natif saat build Gradle lokal sehingga tidak diklaim aktif sebelum terverifikasi di runtime Android.

### Integritas status utang batal pada cadangan
Restore menolak (sebelum mengubah data apa pun) cadangan yang memuat `[DIBATALKAN]` pada utang yang bukan bentuk utang batal buatan aplikasi, agar catatan/cadangan palsu tidak dapat menyamarkan utang biasa sebagai batal. Enkripsi AES-256-GCM/PBKDF2/SHA-256 tidak berubah. Belum diverifikasi runtime/CI.

## 3. Nol Transmisi Eksternal

- `AndroidManifest.xml` tidak mendeklarasikan izin `INTERNET`.
- Tidak ada analitik eksternal, telemetri, SDK iklan, atau sinkronisasi cloud otomatis.
- Pencatatan audit internal tidak menyimpan PIN atau kata sandi cadangan.
