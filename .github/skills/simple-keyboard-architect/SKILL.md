---
name: simple-keyboard-architect
description: Arsitek wajib proyek Simple Keyboard Android IME. Otomatis aktif (auto-trigger) setiap kali ada permintaan, debugging, atau perubahan terkait kode Java, XML layout/resources, AndroidManifest.xml, panel ..ai atau ..kodder, kamera/OCR atau live camera scan, API AI (Gemini, OpenRouter, Cloudflare, Groq, Mistral, GitHub Models), app/build.gradle, atau build APK via .github/workflows/build-apk.yml. Pastikan skill ini selalu dipakai sebelum menulis atau mengubah file Android/Gradle/workflow apa pun.
---

# Simple Keyboard Architect

Panduan arsitektur wajib untuk setiap pengembangan fitur, perbaikan bug, dan audit pada aplikasi Android native Simple Keyboard.

## Aturan Wajib Sebelum & Sesudah Mengubah Kode

### 1. Audit Manifest, Gradle & CI Sebelum Tambah Dependency atau Permission
- Selalu periksa `app/src/main/AndroidManifest.xml`, `app/build.gradle`, dan `.github/workflows/build-apk.yml` **sebelum** menambah dependency atau permission baru (misalnya `CAMERA`, `INTERNET`, `RECORD_AUDIO`, atau library baru).
- Proyek ini secara default **zero-dependency** (`dependencies {}` di `app/build.gradle` kosong) menggunakan Android SDK/JDK 17 murni (`compileSdk 36`, `targetSdk 36`, `minSdk 24`). Hindari menambah library eksternal kecuali benar-benar diminta user dan kompatibel dengan release R8 (`minifyEnabled true`).

### 2. Jaga Integritas MainKeyboardView & Fokus Input Aplikasi Host
- Semua panel tambahan di atas atau di dalam keyboard (termasuk panel `..ai` / stealth drawer `..kodder`, toolbar histori, dan fitur kamera/OCR live scan) **tidak boleh** merusak tinggi/posisi `MainKeyboardView` maupun mengunci fokus input aplikasi host (`EditText` WebView, browser kuis, chat).
- Hormati kontrak hook di `rkr.simplekeyboard.inputmethod.latin.LatinIME`:
  - `onCreateInputView()`: bungkus `mKeyboardSwitcher.onCreateInputView()` melalui `AiStealthController.getRootView()`.
  - `onComputeInsets()`: sertakan `AiStealthController.getDrawerHeight()` dalam perhitungan `visibleTopInsets` / touchable insets agar tombol huruf tidak terpotong atau gagal disentuh.
  - `onFinishInputView()`: otomatis tutup panel via `hideStealth(false)` dan hentikan sesi kamera/scanner jika aktif.
  - `onCodeInput()`: alihkan pengetikan ke `AiStealthController.handleCodeInput(codePoint)` hanya saat mode stealth/pencarian histori aktif.
- Pertahankan isolasi privasi `AiHistoryStore` (`MODE_PRIVATE`, maks 50 thread & 16 pesan/thread, tersembunyi otomatis, hanya dicari manual) agar tidak pernah bocor ke saran kata keyboard normal.

### 3. Keamanan API Key (Zero Hardcoded Secrets)
- **Dilarang keras** menuliskan API key, token, atau credential plaintext langsung di file Java, XML, maupun script mana pun.
- Semua key provider AI (`GEMINI_API_KEY`, `OPENROUTER_API_KEY`, `CF_ACCOUNT_ID`, `CF_API_TOKEN`, `GROQ_API_KEY`, `MISTRAL_API_KEY`, `GH_MODELS_API_KEY`) wajib disuntikkan melalui `BuildConfig` di `app/build.gradle`, `local.properties`, atau GitHub Secrets di `.github/workflows/build-apk.yml`.

### 4. Verifikasi Kompilasi Java, XML Resource ID & CI Gradle
- Setiap selesai mengubah file Java atau XML:
  - Periksa kesesuaian seluruh `import`, visibility modifier, signature method, dan kompatibilitas JDK 17 + Android `minSdk 24` (jaga API >= 26/28 dengan cek `Build.VERSION.SDK_INT`).
  - Periksa kecocokan seluruh resource ID XML (`@+id/...`, `@id/...`, `@string/...`, `@xml/...`) serta deklarasi service/permission di `AndroidManifest.xml` (termasuk `ScreenReaderService` dan `res/xml/screen_reader_config.xml`).
  - Pastikan tidak ada error compile Gradle atau ProGuard/R8 untuk workflow `.github/workflows/build-apk.yml`. Bila container web tidak memiliki JDK/Android SDK, wajib nyatakan secara jujur bahwa build APK perlu diverifikasi di GitHub Actions.
