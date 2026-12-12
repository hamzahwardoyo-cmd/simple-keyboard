---
name: simple-keyboard-core
description: >
  Arsitektur inti Android IME untuk proyek Simple Keyboard (`LatinIME`, `InputMethodService`,
  `MainKeyboardView`, `AiStealthController`, `AiHistoryStore`, `ScreenReaderService`). Otomatis aktif
  setiap kali menyentuh kode Java/XML keyboard, posisi atau tinggi `MainKeyboardView`, perhitungan
  `onComputeInsets`, fokus input aplikasi host (`InputConnection`), trigger `..ai` / `..kodder`,
  panel drawer stealth, toolbar histori, atau perutean input `onCodeInput`.
---

# Simple Keyboard Core Architecture

Panduan arsitektur wajib untuk menjaga kestabilan IME Android native (`rkr.simplekeyboard.inputmethod`) saat menambah atau memodifikasi panel AI di atas/dalam area keyboard.

## 1. Kontrak Hook `LatinIME` (`InputMethodService`)
Semua integrasi panel `..ai` / `..kodder` harus melewati 4 titik kontrak di `app/src/main/java/rkr/simplekeyboard/inputmethod/latin/LatinIME.java`:
1. `onCreateInputView()`: Bungkus `keyboardView` dengan `AiStealthController.getRootView()` tanpa mengganti atau membuang `MainKeyboardView`.
2. `onComputeInsets(Insets outInsets)`: Hitung `aiHeight = mAiController.getDrawerHeight()` dan sertakan dalam `visibleTopY` / `contentTopInsets` / `touchableRegion` agar tombol huruf maupun tombol panel AI tidak terpotong atau gagal disentuh.
3. `onFinishInputView(boolean finishingInput)`: Panggil `mAiController.hideStealth(false)` untuk menutup drawer, membatalkan request aktif, dan melepas resource (termasuk sesi kamera inline bila aktif).
4. `onCodeInput(int codePoint, int x, int y, boolean isKeyRepeat)`: Delegasikan ke `mAiController.handleCodeInput(codePoint)`. Kembalikan `true` **hanya** saat trigger `..ai` / `..kodder` terdeteksi atau mode input panel AI/pencarian histori sedang aktif; selain itu teruskan pengetikan normal ke `InputLogic`.

## 2. Integritas Area Keyboard & Fokus Aplikasi Host
- **Dilarang mencuri fokus `EditText` aplikasi host:** Panel di dalam `InputMethodService` tidak boleh memakai `EditText` yang meminta fokus window baru bila mengganggu `InputConnection` host, atau harus memastikan pengetikan diarahkan aman lewat `onCodeInput` + `TextView` preview (`promptPreview`, `historySearchPreview`).
- **Tinggi & Layout:** `rootContainer` wajib mempertahankan `MainKeyboardView` tetap responsif di bagian bawah (`Gravity.BOTTOM`) dan memanggil `rootContainer.requestLayout()` setiap kali visibilitas drawer atau sub-panel berubah.
- **Unicode & Karakter Aman:** Saat menangkap `codePoint` di `handleCodeInput`, gunakan `Character.toChars(codePoint)` (bukan cast `(char) codePoint`) agar emoji/simbol non-BMP tidak korup.

## 3. Isolasi Privasi `AiHistoryStore`
- Pertahankan penyimpanan `SharedPreferences` dengan `Context.MODE_PRIVATE`, batas maksimal `50` thread dan `16` pesan/thread.
- Riwayat AI tidak boleh masuk ke kamus/saran kata keyboard standar dan hanya ditampilkan ketika panel histori dibuka secara manual.

## 4. Handoff Antar-Skill
- Fitur kamera/OCR di dalam panel `..ai` -> ikuti **`keyboard-inline-camera-ocr`**.
- Request LLM/OCR & penanganan error HTTP -> ikuti **`keyboard-ai-gateway`**.
- Perubahan manifest, dependency Gradle, XML ID, atau build CI -> wajib validasi akhir dengan **`gradle-apk-guardian`**.
