---
name: keyboard-ai-gateway
description: >
  Gerbang koneksi REST API AI untuk Simple Keyboard (`GeminiImeClient`, Gemini, OpenRouter,
  Cloudflare Workers AI, Groq, Mistral, GitHub Models). Otomatis aktif setiap kali mengubah
  endpoint AI, payload JSON/multimodal, SSE streaming, response caching, cooldown provider,
  penanganan timeout/HTTP error (400, 401, 403, 429, 500), atau injeksi API key lewat
  `BuildConfig` / `local.properties` / GitHub Secrets.
---

# Keyboard AI Gateway

Standar keamanan, keandalan jaringan, dan penanganan error untuk seluruh komunikasi API AI di `rkr.simplekeyboard.inputmethod.ai.GeminiImeClient`.

## 1. Keamanan API Key (Zero Hardcoded Secrets)
- **Dilarang keras** menuliskan API key, token Bearer, Account ID, atau URL rahasia secara plaintext di file `.java`, `.xml`, atau `.gradle`.
- Seluruh credential (`GEMINI_API_KEY`, `OPENROUTER_API_KEY`, `CF_ACCOUNT_ID`, `CF_API_TOKEN`, `GROQ_API_KEY`, `MISTRAL_API_KEY`, `GH_MODELS_API_KEY`) wajib masuk melalui:
  1. GitHub Secrets pada `.github/workflows/build-apk.yml` (environment variables), atau
  2. `local.properties` / environment lokal -> `buildConfigField` di `app/build.gradle` -> dibaca via `BuildConfig.*`.
- Jangan pernah mencetak API key ke `Log.*`, pesan error UI, atau `AiHistoryStore`.

## 2. Timeout, Failover & Penanganan HTTP Error
Setiap pemanggilan `HttpURLConnection` wajib mengatur `connectTimeout` (mis. `2500ms`) dan `readTimeout` terukur, serta dijalankan di background `ExecutorService` dengan pembatalan berbasis `activeRequestGen` (generation counter) agar respons lama tidak menimpa UI terbaru.
- **Tangani status error secara eksplisit & ringkas untuk UI panel `..ai`:**
  - `400`: Payload/parameter tidak valid (coba fallback tanpa parameter opsional seperti `thinkingConfig`, atau tampilkan ringkas `HTTP 400`).
  - `401` / `403`: API key tidak valid/ditolak (aktifkan cooldown provider 5 menit, lanjut failover; jika semua gagal tampilkan pesan singkat di panel).
  - `429`: Rate limit tercapai (aktifkan cooldown provider 60 detik, segera failover ke provider sehat berikutnya).
  - `500`–`504` / Timeout (`SocketTimeoutException`): Error server/jaringan sementara (cooldown singkat 30 detik, lanjut failover).
- **Wajib reset buffer UI (`aiOutputBuffer`)** ketika provider SSE streaming gagal di tengah jalan dan berpindah ke provider fallback agar teks tidak bertumpuk.

## 3. Caching & Sanitasi Output
- Kunci `responseCache` wajib menyertakan seluruh faktor penentu jawaban (`action` + `pinnedScreenContext` + `userPrompt`), bukan hanya hash prompt.
- Bersihkan output dari tag `<think>`, `<analisis>`, blok Markdown (`**`, `##`, backtick), dan LaTeX (`$...$`, `\frac`) sebelum ditampilkan atau disisipkan ke `InputConnection` host.

## 4. Handoff Antar-Skill
- Perubahan `buildConfigField` di `app/build.gradle` atau `secrets.*` di workflow -> audit dengan **`gradle-apk-guardian`**.
- Payload gambar dari kamera inline -> terima hasil terkompresi dari **`keyboard-inline-camera-ocr`**.
