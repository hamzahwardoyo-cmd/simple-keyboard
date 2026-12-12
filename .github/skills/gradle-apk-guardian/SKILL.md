---
name: gradle-apk-guardian
description: >
  Penjaga integritas build Gradle, AndroidManifest, resource XML, ProGuard/R8, dan GitHub
  Actions CI/CD untuk proyek Simple Keyboard (`app/build.gradle`, `build.gradle`,
  `AndroidManifest.xml`, `app/proguard-rules.pro`, `.github/workflows/*.yml`). Otomatis aktif
  setiap kali menambah/mengubah file Java, layout/values/xml resources, permission, dependency,
  atau workflow build APK agar 100% lolos `gradle assembleDebug` dan release R8 di GitHub Actions.
---

# Gradle & APK Build Guardian

Checklist verifikasi wajib sebelum dan sesudah setiap modifikasi kode pada proyek `simple-keyboard` (`compileSdk 36`, `targetSdk 36`, `minSdk 24`, JDK 17).

## 1. Audit Dependency & Kompatibilitas SDK
- Proyek inti bersifat **zero-dependency** (`dependencies {}` di `app/build.gradle` kosong). Jangan menambah library eksternal kecuali benar-benar diperlukan dan telah diverifikasi kompatibel dengan `compileSdk 36`, `minSdk 24`, dan `minifyEnabled true` (R8).
- Jika menambah dependency baru (mis. CameraX), periksa apakah AndroidX (`android.useAndroidX=true` di `gradle.properties`) dan aturan `proguard-rules.pro` ikut disesuaikan.
- Pastikan API Android >= 26/28/31 yang dipanggil di Java selalu dijaga dengan `if (Build.VERSION.SDK_INT >= ...)` agar tetap aman di `minSdk 24`.

## 2. Audit `AndroidManifest.xml` & Permission
- Pastikan setiap `<service>`, `<activity>`, dan `<receiver>` memiliki `android:exported` yang eksplisit (wajib untuk `targetSdk >= 31`).
- Verifikasi kecocokan izin terhadap fitur aktif:
  - `android.permission.INTERNET` (untuk `keyboard-ai-gateway`).
  - `android.permission.VIBRATE` (umpan balik haptik keyboard).
  - `android.permission.CAMERA` (wajib ditambahkan **hanya** jika fitur `keyboard-inline-camera-ocr` diaktifkan, idealnya disertai `<uses-feature android:name="android.hardware.camera.any" android:required="false" />`).
- Pastikan `ScreenReaderService` tetap terhubung ke `@xml/screen_reader_config` dan `LatinIME` ke `@xml/method`.

## 3. Audit Java Imports, Tipe Data & XML Resource ID
Setiap selesai menyentuh file Java atau XML, lakukan audit menyeluruh:
- **Java:** Cek semua `import` (tidak ada wildcard rusak/kelas hilang), signature override (`@Override`), visibility modifier, dan ketidakcocokan tipe data.
- **XML Resources:** Cek seluruh referensi `@+id/...`, `@id/...`, `@string/...`, `@drawable/...`, `@xml/...`, dan `@style/...` agar ada definisi pasangannya dan tidak ada duplikasi nama resource di `app/src/main/res/`.

## 4. Sinkronisasi GitHub Actions CI/CD
- Pastikan workflow aktif (`.github/workflows/build-apk.yml`) menggunakan versi JDK (`17`) dan menyuntikkan seluruh `secrets.*` yang didefinisikan sebagai `buildConfigField` di `app/build.gradle`.
- Hindari duplikasi workflow yang membangun APK dengan environment `secrets` tidak lengkap.
- Jika lingkungan eksekusi saat ini tidak memiliki Android SDK/Gradle lokal, **nyatakan secara eksplisit** bahwa kompilasi APK final perlu diverifikasi pada run GitHub Actions.
