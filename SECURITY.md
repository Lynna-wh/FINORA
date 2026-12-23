# Arsitektur Keamanan & Privasi FINORA (v1.1)

> **Catatan Kebijakan Rilis Saat Ini (`SECURITY_PRIVACY.md` — Menggantikan Status PIN Aktif):**
> **App-level PIN & pembukaan kunci Biometrik yang bergantung pada PIN berstatus DEFERRED (`APP_PIN_FEATURE_ENABLED = false`) pada aplikasi Android native.**
> Startup, resume, navigasi, process recreation, widget Glance, dan aksi notifikasi **tidak** memblokir atau meminta PIN dalam aplikasi; nilai legacy PIN/biometrik diabaikan secara aman dan non-destruktif tanpa menghapus data pengguna.
>
> **Cakupan per platform:**
> - **Android native (`android/`)**: App PIN dan biometrik bergantung PIN DITANGGUHKAN. Perlindungan yang aktif: `FLAG_SECURE` (opsional), `hideAmounts`, cadangan terenkripsi AES-256-GCM, validasi impor/pemulihan, masking nominal pada widget & notifikasi, `NotificationActionReceiver` `exported="false"`, serta `PendingIntent.FLAG_IMMUTABLE`.
> - **Pratinjau Web (`src/`)**: memiliki fitur kunci PIN PBKDF2 tersendiri yang aktif di pratinjau web; dokumentasi di bawah adalah catatan historis/desain untuk perilaku tersebut.
> Perlindungan independen tetap **AKTIF**: `FLAG_SECURE`, `hideAmounts`, enkripsi cadangan terautentikasi (`BackupCryptoManager` AES-256-GCM + SHA-256), `NotificationActionStore`, `NotificationActionReceiver` (`exported="false"` + `FLAG_IMMUTABLE`), validasi SAF/impor, dan arsitektur offline-first tanpa izin `INTERNET`.
> Bagian di bawah ini tetap dipertahankan sebagai catatan historis desain P0.

## 1. Perlindungan PIN, Widget, & Autentikasi *(Catatan Historis P0 — PIN Ditangguhkan)*

- **Tanpa PIN Teks Polos**: PIN di-hash menggunakan `PBKDF2-HMAC-SHA256` (100.000 iterasi) dengan salt acak 16-byte per pengguna.
- **Batas Percobaan & Cooldown**: Setelah 5 kali kegagalan verifikasi PIN, aplikasi memberlakukan jeda kunci bertingkat (`30 detik`, `60 detik`, dst. hingga `300 detik`).
- **Android Keystore & Biometrik**: Pada proyek Android native (`SecurityManagers.kt`), hash PIN dan metadata disimpan di `EncryptedSharedPreferences` yang dilindungi Android Keystore `MasterKey` (AES-256-GCM), serta mendukung `BiometricPrompt`.
- **Privasi Layar Android, Widget M22 & Notifikasi M23**:
  - `MainActivity` mengaktifkan `WindowManager.LayoutParams.FLAG_SECURE` untuk mencegah tangkapan layar pada aplikasi.
  - Jetpack Glance Widgets A–E (`FinoraGlanceWidgets.kt`) serta simulator web mematuhi pengaturan `hideAmounts` dan `pinEnabled` (menyamarkan nominal saat terkunci atau mode privasi aktif).
  - `NotificationActionReceiver` dideklarasikan dengan `android:exported="false"`, `PendingIntent.FLAG_IMMUTABLE`, dan validasi payload eksplisit agar aplikasi eksternal tidak dapat memalsukan aksi pembayaran.

## 2. Keamanan Impor CSV / XLSX & Cadangan

- **Sanitasi Formula Impor (M10)**: Pembaca CSV maupun OpenXML XLSX offline (`parseXlsxWorkbook` / `XlsxImporter.kt`) membersihkan karakter awalan berisiko injeksi formula (`=`, `+`, `-`, `@`, `\t`, `\r`) pada sel deskripsi dan catatan sebelum pratinjau/impor, serta membatasi jumlah baris maksimum (`25.000` baris/lembar) dan memvalidasi arsip ZIP secara aman.
- **Cadangan Terenkripsi (`.finora.json`)**: Menggunakan kata sandi terpisah dari PIN aplikasi dengan derivasi kunci `PBKDF2-HMAC-SHA256` (120.000 iterasi) dan enkripsi terautentikasi `AES-256-GCM` plus checksum integritas `SHA-256`.
- **Validasi Pra-Restore**: Berkas cadangan didekripsi, diverifikasi checksum `SHA-256`, versi skema (`v2` dan `v3`), dan audit konsistensi buku besar *sebelum* mengganti basis data aktif.
- **Kejujuran Status Enkripsi Database**:
  - Pada pratinjau web, penyimpanan IndexedDB menggunakan isolasi *origin* browser (tidak dienkripsi di level IndexedDB), sementara berkas ekspor cadangan terenkripsi memakai WebCrypto `AES-256-GCM` yang diuji oleh suite Vitest.
  - Pada Android native, `EncryptedSharedPreferences` melindungi kredensial PIN; enkripsi SQLite tingkat berkas penuh memerlukan integrasi dan pengujian dependensi natif saat build Gradle lokal sehingga tidak diklaim aktif sebelum terverifikasi di runtime Android.

## 3. Nol Transmisi Eksternal

- `AndroidManifest.xml` tidak mendeklarasikan izin `INTERNET`.
- Tidak ada analitik eksternal, telemetri, SDK iklan, atau sinkronisasi cloud otomatis.
- Pencatatan audit internal tidak menyimpan PIN atau kata sandi cadangan.
