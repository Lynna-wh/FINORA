# Panduan Build & Instalasi APK FINORA (v1.1.0)

## 1. Informasi Artefak Target Android

- **Package ID**: `com.finora.finance`
- **Version Name**: `1.1.0`
- **Version Code**: `2`
- **Minimum SDK**: API 26 (Android 8.0)
- **Target / Compile SDK**: API 35 (Android 15)
- **Dependensi Baru v1.1**: `androidx.glance:glance-appwidget:1.1.1` dan `androidx.glance:glance-material3:1.1.1`
- **Keterbatasan Lingkungan Saat Ini**: Kontainer workspace ini berbasis Node.js tanpa JDK 17, Gradle, maupun Android SDK, sehingga file `app-debug.apk` tidak dihasilkan di server ini. Gunakan tombol **Unduh Proyek Native Android (.zip)** di menu **Profil & Pengaturan** atau gunakan folder `android/` langsung.

## 2. Langkah Membangun Debug APK Secara Lokal

Prasyarat: **JDK 17** dan **Android SDK (API 35)** atau **Android Studio Ladybug / terbaru**.

1. Ekstrak `finora-android-source.zip` (atau masuk ke folder `android/`).
2. Di terminal, jalankan:
   ```bash
   ./gradlew assembleDebug
   ```
3. Lokasi berkas APK hasil build:
   ```text
   app/build/outputs/apk/debug/app-debug.apk
   ```
4. Instal ke emulator atau perangkat Android (USB Debugging aktif):
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
5. Menjalankan uji unit lokal & instrumentasi Room:
   ```bash
   ./gradlew testDebugUnitTest
   ./gradlew connectedDebugAndroidTest
   ```

## 3. Penandatanganan Release APK (`app-release.apk`)

Jangan pernah menyertakan kredensial keystore di dalam kode sumber. Untuk build rilis bertanda tangan:

1. Buat keystore lokal dengan `keytool`.
2. Konfigurasikan variabel lingkungan atau `keystore.properties` di luar Git (sudah diabaikan oleh `.gitignore`).
3. Jalankan `./gradlew assembleRelease` (menghasilkan `app/build/outputs/apk/release/app-release.apk`).
