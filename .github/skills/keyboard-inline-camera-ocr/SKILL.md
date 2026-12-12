---
name: keyboard-inline-camera-ocr
description: >
  Panduan fitur live camera scan dan OCR inline langsung di dalam panel `..ai` / `..kodder`
  Simple Keyboard tanpa membuka aplikasi kamera atau galeri eksternal. Otomatis aktif saat
  membangun, memperbaiki, atau mengaudit `SurfaceView`, `TextureView`, `CameraX`, `Camera2`,
  `ImageAnalysis`, `Bitmap` kompresi, izin `CAMERA`, atau pencegahan memory leak kamera pada
  `InputMethodService` / `AiStealthController`.
---

# Keyboard Inline Camera & OCR

Standar implementasi kamera langsung di dalam drawer keyboard (`InputMethodService`) agar stabil, hemat memori, dan tidak memicu crash pada `LatinIME`.

## 1. Aturan Wajib Inline Camera (Zero External Intent)
- **Dilarang meluncurkan `MediaStore.ACTION_IMAGE_CAPTURE` atau intent galeri eksternal** karena akan menutup sesi IME dan memindahkan fokus keluar dari aplikasi host.
- Preview kamera (`TextureView` / `SurfaceView` atau `PreviewView`) harus dirender langsung di dalam container drawer `AiStealthController` dengan ukuran terukur agar `MainKeyboardView` tetap dapat disentuh (koordinasikan tinggi via `simple-keyboard-core`).

## 2. Manajemen Lifecycle & Anti-Memory Leak
`InputMethodService` tidak memiliki `LifecycleOwner` bawaan seperti `AppCompatActivity`.
- Jika menggunakan **CameraX** (`minSdk 24`): implementasikan `LifecycleOwner` kustom (`LifecycleRegistry`) yang hanya berada pada state `STARTED`/`RESUMED` saat panel kamera terbuka, dan turun ke `CREATED`/`DESTROYED` saat ditutup.
- Jika menggunakan **Camera2 / `CameraManager`** (zero-dependency): kelola `CameraDevice`, `CameraCaptureSession`, `ImageReader`, dan `HandlerThread` secara eksplisit.
- **Wajib lepas semua resource kamera** (`captureSession.close()`, `cameraDevice.close()`, `imageReader.close()`, `handlerThread.quitSafely()`, `unbindAll()`) pada semua kondisi berikut:
  1. User menutup panel kamera atau menekan tombol `Hide` (`hideStealth`).
  2. `LatinIME.onFinishInputView()` atau `onWindowHidden()` dipanggil sistem.
  3. Terjadi `onSurfaceTextureDestroyed` / `surfaceDestroyed` atau error kamera.
- Hindari menyimpan referensi `Context`/`View` statis ke thread kamera; pastikan semua callback UI kembali ke `MainLooper`.

## 3. Izin `CAMERA` Runtime & Manifest
- Cek `ContextCompat.checkSelfPermission` / `ime.checkSelfPermission(Manifest.permission.CAMERA)` sebelum membuka kamera.
- Karena `InputMethodService` tidak bisa memanggil `requestPermissions` langsung, jika izin belum diberikan, arahkan dengan aman ke `SettingsActivity` atau `ACTION_APPLICATION_DETAILS_SETTINGS` menggunakan `FLAG_ACTIVITY_NEW_TASK` dan tampilkan instruksi ringkas di UI panel `..ai`.

## 4. Kompresi Gambar & Payload OCR
- Sebelum mengirim frame/foto ke API AI/OCR:
  - Downscale `Bitmap` ke sisi terpanjang maksimal `1024px–1280px` (hindari `OutOfMemoryError`).
  - Kompres ke JPEG dengan kualitas `70%–80%` (atau menyesuaikan batas payload API) lalu recycle `Bitmap` sementara (`bitmap.recycle()`) segera setelah byte array/Base64 selesai dibentuk.
  - Kirim payload melalui **`keyboard-ai-gateway`** dan pastikan perubahan permission/dependency diaudit dengan **`gradle-apk-guardian`**.
