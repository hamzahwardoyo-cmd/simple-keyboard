package rkr.simplekeyboard.inputmethod.ai;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import rkr.simplekeyboard.inputmethod.BuildConfig;

public class GeminiImeClient {

    public static class ChatTurn {
        public final String role; // "user" or "assistant"
        public final String text;

        public ChatTurn(String role, String text) {
            this.role = role;
            this.text = text;
        }
    }

    private static class ProviderTarget {
        final String name;
        final String endpoint;
        final String streamEndpoint;
        final String apiKey;
        final String model;
        final boolean isFastTier;
        final boolean isNativeGemini;
        final boolean supportsVision;
        final String thinkingLevel;

        ProviderTarget(String name, String endpoint, String streamEndpoint, String apiKey, String model,
                       boolean isFastTier, boolean isNativeGemini, boolean supportsVision, String thinkingLevel) {
            this.name = name;
            this.endpoint = endpoint;
            this.streamEndpoint = streamEndpoint;
            this.apiKey = apiKey;
            this.model = model;
            this.isFastTier = isFastTier;
            this.isNativeGemini = isNativeGemini;
            this.supportsVision = supportsVision;
            this.thinkingLevel = thinkingLevel;
        }
    }

    private static class AttemptResult {
        final String text;
        final String errorReason;
        final int httpCode;

        AttemptResult(String text, String errorReason, int httpCode) {
            this.text = text;
            this.errorReason = errorReason;
            this.httpCode = httpCode;
        }
    }

    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int CACHE_CAPACITY = 80;

    private static final Pattern THINK_BLOCK = Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern ANALISIS_BLOCK = Pattern.compile("(?s)<analisis>.*?</analisis>");
    private static final Pattern UNCLOSED_THINK = Pattern.compile("(?is)<(think|analisis)>.*$");
    private static final Pattern TAG_REMNANT = Pattern.compile("(?i)</?(think|analisis)>");
    private static final Pattern CODE_FENCE = Pattern.compile("(?m)^\\s*```[a-zA-Z0-9_-]*\\s*$");
    private static final Pattern LATEX_LR = Pattern.compile("\\\\left|\\\\right");
    private static final Pattern LATEX_WRAPPER = Pattern.compile("\\\\(?:text|mathrm|mathbf|mathit|operatorname|bar|hat|vec)\\{([^}]*)\\}");
    private static final Pattern LATEX_FRAC_SIMPLE = Pattern.compile("\\\\frac\\{([A-Za-z0-9]+)\\}\\{([A-Za-z0-9]+)\\}");
    private static final Pattern LATEX_FRAC_COMPLEX = Pattern.compile("\\\\frac\\{([^{}]+)\\}\\{([^{}]+)\\}");
    private static final Pattern LATEX_SQRT = Pattern.compile("\\\\sqrt\\{([^{}]+)\\}");
    private static final Pattern MD_LINK = Pattern.compile("\\[([^\\]]+)\\]\\((https?://[^)]+)\\)");
    private static final Pattern MD_HEADING = Pattern.compile("(?m)^\\s*#{1,6}\\s*");
    private static final Pattern MD_HR = Pattern.compile("(?m)^\\s*[-*_]{3,}\\s*$");
    private static final Pattern MD_BULLET = Pattern.compile("(?m)^\\s*\\*\\s+");
    private static final Pattern MULTI_NEWLINE = Pattern.compile("\\n{3,}");
    private static final Pattern SPLIT_EXPLANATION = Pattern.compile("(?i)^(?:penjelasan|pembahasan|catatan|note)\\s*[:\\-]?.*");

    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "AiGatewayWorker");
        t.setDaemon(true);
        return t;
    });
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger activeRequestGen = new AtomicInteger(0);
    private final ConcurrentHashMap<String, Long> cooldownUntilMs = new ConcurrentHashMap<>();
    private final Map<String, String> responseCache = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(CACHE_CAPACITY, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > CACHE_CAPACITY;
                }
            }
    );
    private volatile String lastUsageStatus;

    public interface StreamCallback {
        default void onReset() {}
        void onToken(String chunk);
        void onComplete(String fullText);
        void onError(String message);
    }

    public GeminiImeClient(String ignoredEndpointUrl) {
        int count = getConfiguredProviderCount();
        this.lastUsageStatus = count > 0 ? ("Siap · " + count + " API") : "API Key kosong";
    }

    public int getConfiguredProviderCount() {
        int count = 0;
        if (!safeTrim(BuildConfig.GEMINI_API_KEY).isEmpty()) count++;
        if (!safeTrim(BuildConfig.GROQ_API_KEY).isEmpty()) count++;
        if (!safeTrim(BuildConfig.CF_ACCOUNT_ID).isEmpty() && !safeTrim(BuildConfig.CF_API_TOKEN).isEmpty()) count++;
        if (!safeTrim(BuildConfig.OPENROUTER_API_KEY).isEmpty()) count++;
        if (!safeTrim(BuildConfig.MISTRAL_API_KEY).isEmpty()) count++;
        if (!safeTrim(BuildConfig.GH_MODELS_API_KEY).isEmpty()) count++;
        return count;
    }

    public String getLastUsageStatus() {
        return lastUsageStatus;
    }

    public void cancelActiveRequest() {
        activeRequestGen.incrementAndGet();
    }

    public static String cleanReadableOutput(String raw) {
        if (raw == null) return "";
        String out = THINK_BLOCK.matcher(raw).replaceAll("");
        out = ANALISIS_BLOCK.matcher(out).replaceAll("");
        out = UNCLOSED_THINK.matcher(out).replaceAll("");
        out = TAG_REMNANT.matcher(out).replaceAll("");
        out = CODE_FENCE.matcher(out).replaceAll("");
        out = MD_LINK.matcher(out).replaceAll("$1");
        out = out.replace("$$", "").replace("$", "");
        out = LATEX_LR.matcher(out).replaceAll("");
        out = LATEX_WRAPPER.matcher(out).replaceAll("$1");
        out = LATEX_FRAC_SIMPLE.matcher(out).replaceAll("$1/$2");
        out = LATEX_FRAC_COMPLEX.matcher(out).replaceAll("($1)/($2)");
        out = LATEX_SQRT.matcher(out).replaceAll("√($1)");
        out = out.replace("\\times", "×")
                .replace("\\div", "÷")
                .replace("\\cdot", "·")
                .replace("\\pm", "±")
                .replace("\\leq", "≤")
                .replace("\\le", "≤")
                .replace("\\geq", "≥")
                .replace("\\ge", "≥")
                .replace("\\neq", "≠")
                .replace("\\ne", "≠")
                .replace("\\approx", "≈")
                .replace("\\equiv", "≡")
                .replace("\\propto", "∝")
                .replace("\\infty", "∞")
                .replace("\\sum", "Σ")
                .replace("\\pi", "π")
                .replace("\\alpha", "α")
                .replace("\\beta", "β")
                .replace("\\gamma", "γ")
                .replace("\\theta", "θ")
                .replace("\\lambda", "λ")
                .replace("\\sigma", "σ")
                .replace("\\omega", "ω")
                .replace("\\Omega", "Ω")
                .replace("\\Delta", "Δ")
                .replace("\\in", "∈")
                .replace("\\cup", "∪")
                .replace("\\cap", "∩")
                .replace("\\subset", "⊂")
                .replace("^\\circ", "°")
                .replace("\\circ", "°")
                .replace("\\deg", "°")
                .replace("\\%", "%")
                .replace("^{2}", "²")
                .replace("^{3}", "³")
                .replace("\\Rightarrow", "=>")
                .replace("\\rightarrow", "->")
                .replace("\\to", "->")
                .replace("\\,", " ")
                .replace("\\;", " ")
                .replace("\\quad", " ");
        out = MD_HEADING.matcher(out).replaceAll("");
        out = MD_HR.matcher(out).replaceAll("");
        out = MD_BULLET.matcher(out).replaceAll("• ");
        out = out.replace("**", "").replace("__", "").replace("`", "");
        out = MULTI_NEWLINE.matcher(out).replaceAll("\n\n");
        return out.trim();
    }

    public static String extractFinalAnswerOnly(String fullOutput) {
        if (fullOutput == null) return "";
        String[] lines = fullOutput.split("\\r?\\n");
        List<String> core = new ArrayList<>();
        for (String line : lines) {
            String t = line.trim();
            if (SPLIT_EXPLANATION.matcher(t).matches()) {
                break;
            }
            core.add(line);
        }
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < core.size(); i++) {
            if (i > 0) joined.append('\n');
            joined.append(core.get(i));
        }
        String res = joined.toString().trim();
        return res.isEmpty() ? fullOutput.trim() : res;
    }

    private List<ProviderTarget> buildTargets(boolean accurateMode, boolean visionOnly, boolean isExamOrVision) {
        List<ProviderTarget> targets = new ArrayList<>();
        String geminiKey = safeTrim(BuildConfig.GEMINI_API_KEY);
        String groqKey = safeTrim(BuildConfig.GROQ_API_KEY);
        String cfAccountId = safeTrim(BuildConfig.CF_ACCOUNT_ID);
        String cfToken = safeTrim(BuildConfig.CF_API_TOKEN);
        String openrouterKey = safeTrim(BuildConfig.OPENROUTER_API_KEY);
        String mistralKey = safeTrim(BuildConfig.MISTRAL_API_KEY);
        String githubKey = safeTrim(BuildConfig.GH_MODELS_API_KEY);

        String cfUrl = (!cfAccountId.isEmpty() && !cfToken.isEmpty())
                ? "https://api.cloudflare.com/client/v4/accounts/" + cfAccountId + "/ai/v1/chat/completions"
                : "";

        if (accurateMode) {
            String geminiFlashThinking = isExamOrVision ? "LOW" : "LOW";
            if (!geminiKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Gemini 3 Flash",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:generateContent",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:streamGenerateContent?alt=sse",
                        geminiKey,
                        "gemini-3-flash-preview",
                        false, true, true, geminiFlashThinking
                ));
            }
            if (!visionOnly && !groqKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Groq GPT-120B",
                        "https://api.groq.com/openai/v1/chat/completions",
                        "",
                        groqKey,
                        "openai/gpt-oss-120b",
                        false, false, false, ""
                ));
            }
            if (!githubKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "GitHub GPT-4.1 Mini",
                        "https://models.github.ai/inference/chat/completions",
                        "",
                        githubKey,
                        "openai/gpt-4.1-mini",
                        false, false, true, ""
                ));
            }
            if (!geminiKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Gemini 3.1 Lite",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:generateContent",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:streamGenerateContent?alt=sse",
                        geminiKey,
                        "gemini-3.1-flash-lite-preview",
                        true, true, true, "LOW"
                ));
            }
            if (!groqKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Groq Llama-4",
                        "https://api.groq.com/openai/v1/chat/completions",
                        "",
                        groqKey,
                        "meta-llama/llama-4-scout-17b-16e-instruct",
                        true, false, true, ""
                ));
            }
            if (!mistralKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Mistral Small",
                        "https://api.mistral.ai/v1/chat/completions",
                        "",
                        mistralKey,
                        "mistral-small-latest",
                        false, false, true, ""
                ));
            }
        } else {
            if (!geminiKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Gemini 3.1 Lite",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:generateContent",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:streamGenerateContent?alt=sse",
                        geminiKey,
                        "gemini-3.1-flash-lite-preview",
                        true, true, true, "MINIMAL"
                ));
            }
            if (!groqKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Groq Llama-4",
                        "https://api.groq.com/openai/v1/chat/completions",
                        "",
                        groqKey,
                        "meta-llama/llama-4-scout-17b-16e-instruct",
                        true, false, true, ""
                ));
            }
            if (!geminiKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Gemini 3 Flash",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:generateContent",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:streamGenerateContent?alt=sse",
                        geminiKey,
                        "gemini-3-flash-preview",
                        true, true, true, "MINIMAL"
                ));
            }
            if (!visionOnly && !groqKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Groq GPT-120B",
                        "https://api.groq.com/openai/v1/chat/completions",
                        "",
                        groqKey,
                        "openai/gpt-oss-120b",
                        true, false, false, ""
                ));
            }
            if (!visionOnly && !mistralKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Mistral 8B",
                        "https://api.mistral.ai/v1/chat/completions",
                        "",
                        mistralKey,
                        "ministral-8b-latest",
                        true, false, false, ""
                ));
            }
            if (!githubKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "GitHub GPT-4.1 Mini",
                        "https://models.github.ai/inference/chat/completions",
                        "",
                        githubKey,
                        "openai/gpt-4.1-mini",
                        true, false, true, ""
                ));
            }
        }

        if (!visionOnly && !cfUrl.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Cloudflare 70B",
                    cfUrl,
                    "",
                    cfToken,
                    "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
                    !accurateMode, false, false, ""
            ));
            targets.add(new ProviderTarget(
                    "Cloudflare 8B",
                    cfUrl,
                    "",
                    cfToken,
                    "@cf/meta/llama-3.1-8b-instruct-fast",
                    true, false, false, ""
            ));
        }

        if (!openrouterKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "OpenRouter Auto",
                    "https://openrouter.ai/api/v1/chat/completions",
                    "",
                    openrouterKey,
                    "openrouter/free",
                    false, false, true, ""
            ));
            if (!visionOnly) {
                targets.add(new ProviderTarget(
                        "OpenRouter Llama70B",
                        "https://openrouter.ai/api/v1/chat/completions",
                        "",
                        openrouterKey,
                        "meta-llama/llama-3.3-70b-instruct:free",
                        false, false, false, ""
                ));
            }
        }

        if (!visionOnly && !groqKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Groq 8B",
                    "https://api.groq.com/openai/v1/chat/completions",
                    "",
                    groqKey,
                    "llama-3.1-8b-instant",
                    true, false, false, ""
            ));
        }

        return orderByHealth(targets);
    }

    private List<ProviderTarget> orderByHealth(List<ProviderTarget> all) {
        long now = System.currentTimeMillis();
        List<ProviderTarget> healthy = new ArrayList<>();
        for (ProviderTarget t : all) {
            Long until = cooldownUntilMs.get(t.name);
            if (until == null || until <= now) {
                healthy.add(t);
            }
        }
        if (healthy.isEmpty()) {
            cooldownUntilMs.clear();
            return all;
        }
        return healthy;
    }

    private void recordFailureCooldown(ProviderTarget target, int httpCode) {
        long durationMs;
        if (httpCode == 401 || httpCode == 403 || httpCode == 404) {
            durationMs = 300_000L;
        } else if (httpCode == 429) {
            durationMs = 60_000L;
        } else {
            durationMs = 25_000L;
        }
        cooldownUntilMs.put(target.name, System.currentTimeMillis() + durationMs);
    }

    public void solveWithProgressiveVerification(String initialPrompt, String formatRules, StreamCallback callback) {
        solveWithProgressiveVerification(initialPrompt, formatRules, true, callback);
    }

    public void solveWithProgressiveVerification(
            String initialPrompt,
            String formatRules,
            boolean accurateMode,
            StreamCallback callback
    ) {
        final int reqGen = activeRequestGen.incrementAndGet();
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            String cacheKey = sha256((accurateMode ? "acc:" : "fast:") + "scan:" + initialPrompt);
            String cached = responseCache.get(cacheKey);
            if (cached != null && isUsableExamResponse(cached)) {
                lastUsageStatus = "0.0dtk · Cache";
                mainHandler.post(() -> {
                    if (reqGen == activeRequestGen.get()) {
                        callback.onToken(cached);
                        callback.onComplete(cached);
                    }
                });
                return;
            }

            List<ProviderTarget> allTargets = buildTargets(accurateMode, false, true);
            if (allTargets.isEmpty()) {
                lastUsageStatus = "API Key kosong saat build";
                postErrorIfCurrent(reqGen, callback, "Semua API Key kosong. Cek GitHub Secrets.");
                return;
            }

            String systemInstruction = "Kamu adalah pakar akademik Indonesia yang menjawab semua jenis soal (Pilihan Ganda, PG Kompleks, Menjodohkan, Isian Singkat, Essay) dengan akurasi 100%. "
                    + "WAJIB tulis JAWABAN FINAL di bagian paling atas sesuai format soal, baru setelah 1 baris kosong tulis Penjelasan: singkat di bawahnya. "
                    + "DILARANG menulis kalimat pembuka, catatan (Note), tag XML, LaTeX ($...$, \\frac, \\times), atau Markdown (**, ##, backtick).";

            List<ChatTurn> singleTurn = new ArrayList<>();
            singleTurn.add(new ChatTurn("user", initialPrompt));

            executePool(reqGen, allTargets, systemInstruction, singleTurn, null, accurateMode ? 15000 : 11000, true, true, cacheKey, startMs, callback);
        });
    }

    public void solveImageWithVision(
            byte[] jpegBytes,
            String screenTextHint,
            String formatRules,
            String extraPrompt,
            StreamCallback callback
    ) {
        solveImageWithVision(jpegBytes, screenTextHint, formatRules, extraPrompt, true, callback);
    }

    public void solveImageWithVision(
            byte[] jpegBytes,
            String screenTextHint,
            String formatRules,
            String extraPrompt,
            boolean accurateMode,
            StreamCallback callback
    ) {
        final int reqGen = activeRequestGen.incrementAndGet();
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            if (jpegBytes == null || jpegBytes.length == 0) {
                postErrorIfCurrent(reqGen, callback, "Gambar layar kosong atau gagal diambil.");
                return;
            }

            List<ProviderTarget> visionTargets = buildTargets(accurateMode, true, true);
            if (visionTargets.isEmpty()) {
                lastUsageStatus = "API Vision tidak tersedia";
                postErrorIfCurrent(reqGen, callback, "Belum ada API Key Vision aktif (Gemini/Groq/GitHub/OpenRouter).");
                return;
            }

            String base64Jpeg = Base64.encodeToString(jpegBytes, Base64.NO_WRAP);
            StringBuilder userInstruction = new StringBuilder();
            userInstruction.append("Baca gambar halaman soal ini (termasuk rumus matematika, grafik, tabel, diagram, atau pilihan bergambar) dengan teliti lalu jawab SEMUA soal yang terlihat dalam Bahasa Indonesia dengan akurasi 100%.\n")
                    .append("WAJIB letakkan JAWABAN FINAL di baris paling atas sesuai format soal, baru setelah 1 baris kosong tulis 'Penjelasan:' singkat di bawahnya.\n")
                    .append("DILARANG memakai LaTeX ($...$, \\frac) atau Markdown (**, ##, backtick).");
            if (formatRules != null && !formatRules.trim().isEmpty()) {
                userInstruction.append("\n\n").append(formatRules.trim());
            }
            if (screenTextHint != null && !screenTextHint.trim().isEmpty()) {
                String trimmedHint = screenTextHint.length() > 4000 ? screenTextHint.substring(0, 4000) : screenTextHint;
                userInstruction.append("\n\nTeks Pendamping Terbaca di Layar:\n").append(trimmedHint);
            }
            if (extraPrompt != null && !extraPrompt.trim().isEmpty()) {
                userInstruction.append("\n\nInstruksi Tambahan Pengguna:\n").append(extraPrompt.trim());
            }

            String systemInstruction = "Kamu adalah pakar akademik & OCR visual Indonesia. Baca soal bergambar dan jawab langsung dengan akurat tanpa basa-basi.";

            List<ChatTurn> singleTurn = new ArrayList<>();
            singleTurn.add(new ChatTurn("user", userInstruction.toString()));

            executePool(reqGen, visionTargets, systemInstruction, singleTurn, base64Jpeg, accurateMode ? 17000 : 13000, true, true, "", startMs, callback);
        });
    }

    public void reverifyAnswer(String originalContext, String previousDraft, String formatRules, StreamCallback callback) {
        reverifyAnswer(originalContext, previousDraft, formatRules != null && !formatRules.trim().isEmpty(), true, callback);
    }

    public void reverifyAnswer(String originalContext, String previousDraft, boolean isExamMode, StreamCallback callback) {
        reverifyAnswer(originalContext, previousDraft, isExamMode, true, callback);
    }

    public void reverifyAnswer(
            String originalContext,
            String previousDraft,
            boolean isExamMode,
            boolean accurateMode,
            StreamCallback callback
    ) {
        final int reqGen = activeRequestGen.incrementAndGet();
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> allTargets = buildTargets(accurateMode, false, isExamMode);
            if (allTargets.isEmpty()) {
                postErrorIfCurrent(reqGen, callback, "Semua API Key kosong.");
                return;
            }

            String systemInstruction;
            String verifyPrompt;
            if (isExamMode) {
                systemInstruction = "Kamu adalah auditor jawaban akademik Indonesia. Periksa ulang jawaban sebelumnya terhadap teks/soal asli secara kritis. "
                        + "Perbaiki kesalahan konsep, hitungan, atau opsi bila ada, atau pertahankan jika sudah 100% tepat. "
                        + "WAJIB tulis JAWABAN FINAL terverifikasi di bagian paling atas, diikuti 1 baris kosong lalu Penjelasan: singkat. "
                        + "DILARANG memakai LaTeX atau Markdown.";
                verifyPrompt = "PERIKSA ULANG jawaban berikut terhadap soal/konteks asli.\n\n"
                        + "Jawaban Sebelumnya:\n" + previousDraft + "\n\n"
                        + "Konteks / Soal Asli:\n" + originalContext;
            } else {
                systemInstruction = "Kamu adalah auditor akurasi Bahasa Indonesia. Periksa ulang jawaban sebelumnya terhadap pertanyaan pengguna. "
                        + "Perbaiki jika ada kekeliruan fakta/logika, atau ringkas agar lebih tepat. DILARANG memakai LaTeX atau Markdown.";
                verifyPrompt = "PERIKSA ULANG jawaban berikut terhadap pertanyaan/konteks asli:\n\n"
                        + "Jawaban Sebelumnya:\n" + previousDraft + "\n\n"
                        + "Pertanyaan / Konteks:\n" + originalContext;
            }

            List<ChatTurn> turns = new ArrayList<>();
            turns.add(new ChatTurn("user", verifyPrompt));

            executePool(reqGen, allTargets, systemInstruction, turns, null, 15000, isExamMode, false, "", startMs, callback);
        });
    }

    public void streamAction(String prompt, String editorText, String action, StreamCallback callback) {
        streamConversation(null, "", prompt, editorText, action, false, callback);
    }

    public void streamConversation(
            List<ChatTurn> priorTurns,
            String pinnedScreenContext,
            String prompt,
            String editorText,
            String action,
            StreamCallback callback
    ) {
        streamConversation(priorTurns, pinnedScreenContext, prompt, editorText, action, false, callback);
    }

    public void streamConversation(
            List<ChatTurn> priorTurns,
            String pinnedScreenContext,
            String prompt,
            String editorText,
            String action,
            boolean accurateMode,
            StreamCallback callback
    ) {
        final int reqGen = activeRequestGen.incrementAndGet();
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> orderedPool = buildTargets(accurateMode, false, false);
            if (orderedPool.isEmpty()) {
                postErrorIfCurrent(reqGen, callback, "Belum ada API Key.");
                return;
            }

            String sys = buildSystemInstruction(action);
            String trimmedCtx = "";
            if (pinnedScreenContext != null && !pinnedScreenContext.trim().isEmpty()) {
                trimmedCtx = pinnedScreenContext.length() > 14000
                        ? pinnedScreenContext.substring(0, 14000)
                        : pinnedScreenContext;
                sys = sys + "\n\nKonteks Halaman / Layar Terkait:\n" + trimmedCtx;
            }

            String usr = buildUserMessage(action, prompt, editorText);
            List<ChatTurn> turns = new ArrayList<>();
            if (priorTurns != null) {
                int start = Math.max(0, priorTurns.size() - 8);
                for (int i = start; i < priorTurns.size(); i++) {
                    turns.add(priorTurns.get(i));
                }
            }
            turns.add(new ChatTurn("user", usr));

            String cacheKey = (priorTurns == null || priorTurns.isEmpty()) && !"ask".equals(action) && !"compress_answer".equals(action)
                    ? sha256((accurateMode ? "acc:" : "fast:") + action + "\n" + trimmedCtx + "\n" + usr)
                    : "";
            if (!cacheKey.isEmpty()) {
                String cached = responseCache.get(cacheKey);
                if (cached != null && isValidResponse(cached)) {
                    lastUsageStatus = "0.0dtk · Cache";
                    mainHandler.post(() -> {
                        if (reqGen == activeRequestGen.get()) {
                            callback.onToken(cached);
                            callback.onComplete(cached);
                        }
                    });
                    return;
                }
            }

            executePool(reqGen, orderedPool, sys, turns, null, accurateMode ? 12000 : 8500, false, true, cacheKey, startMs, callback);
        });
    }

    private void executePool(
            int reqGen,
            List<ProviderTarget> pool,
            String systemInstruction,
            List<ChatTurn> turns,
            String base64Jpeg,
            int readTimeoutMs,
            boolean examMode,
            boolean allowStreaming,
            String cacheKey,
            long startMs,
            StreamCallback callback
    ) {
        StringBuilder errTrace = new StringBuilder();
        int idx = 0;

        if (allowStreaming && !pool.isEmpty()) {
            ProviderTarget primary = pool.get(0);
            if (primary.isNativeGemini && !primary.streamEndpoint.isEmpty()) {
                AttemptResult streamed = executeGeminiSseStream(reqGen, primary, systemInstruction, turns, base64Jpeg, readTimeoutMs, callback);
                if (reqGen != activeRequestGen.get()) return;
                boolean ok = examMode ? isUsableExamResponse(streamed.text) : isValidResponse(streamed.text);
                if (ok) {
                    cooldownUntilMs.remove(primary.name);
                    double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
                    lastUsageStatus = String.format(Locale.US, "%.1fdtk · %s", elapsedSec, primary.name);
                    final String finalOut = cleanReadableOutput(streamed.text);
                    if (cacheKey != null && !cacheKey.isEmpty()) responseCache.put(cacheKey, finalOut);
                    mainHandler.post(() -> {
                        if (reqGen == activeRequestGen.get()) callback.onComplete(finalOut);
                    });
                    return;
                }
                mainHandler.post(() -> {
                    if (reqGen == activeRequestGen.get()) callback.onReset();
                });
                recordFailureCooldown(primary, streamed.httpCode);
                errTrace.append(primary.name).append(": ").append(streamed.errorReason);
                idx = 1;
            }
        }

        if (pool.size() - idx >= 2) {
            final ProviderTarget t1 = pool.get(idx);
            final ProviderTarget t2 = pool.get(idx + 1);
            idx += 2;

            CompletionService<AttemptResult> race = new ExecutorCompletionService<>(executor);
            Future<AttemptResult> f1 = race.submit(() -> executeSingleSync(t1, systemInstruction, turns, base64Jpeg, readTimeoutMs));
            Future<AttemptResult> f2 = race.submit(() -> executeSingleSync(t2, systemInstruction, turns, base64Jpeg, readTimeoutMs));

            for (int r = 0; r < 2; r++) {
                if (reqGen != activeRequestGen.get()) {
                    f1.cancel(true);
                    f2.cancel(true);
                    return;
                }
                try {
                    Future<AttemptResult> doneFuture = race.take();
                    AttemptResult res = doneFuture.get();
                    ProviderTarget winner = (doneFuture == f1) ? t1 : t2;
                    boolean ok = examMode ? isUsableExamResponse(res.text) : isValidResponse(res.text);
                    if (ok) {
                        f1.cancel(true);
                        f2.cancel(true);
                        cooldownUntilMs.remove(winner.name);
                        double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
                        lastUsageStatus = String.format(Locale.US, "%.1fdtk · %s", elapsedSec, winner.name);
                        final String finalOut = cleanReadableOutput(res.text);
                        if (cacheKey != null && !cacheKey.isEmpty()) responseCache.put(cacheKey, finalOut);
                        mainHandler.post(() -> {
                            if (reqGen == activeRequestGen.get()) {
                                if (allowStreaming) callback.onToken(finalOut);
                                callback.onComplete(finalOut);
                            }
                        });
                        return;
                    }
                    recordFailureCooldown(winner, res.httpCode);
                    if (errTrace.length() > 0) errTrace.append(" | ");
                    errTrace.append(winner.name).append(": ").append(res.errorReason);
                } catch (Exception ignored) {}
            }
        }

        for (; idx < pool.size(); idx++) {
            ProviderTarget target = pool.get(idx);
            if (reqGen != activeRequestGen.get()) return;

            AttemptResult res = executeSingleSync(target, systemInstruction, turns, base64Jpeg, readTimeoutMs);
            if (reqGen != activeRequestGen.get()) return;

            boolean ok = examMode ? isUsableExamResponse(res.text) : isValidResponse(res.text);
            if (ok) {
                cooldownUntilMs.remove(target.name);
                double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
                lastUsageStatus = String.format(Locale.US, "%.1fdtk · %s", elapsedSec, target.name);
                final String finalOut = cleanReadableOutput(res.text);
                if (cacheKey != null && !cacheKey.isEmpty()) responseCache.put(cacheKey, finalOut);
                mainHandler.post(() -> {
                    if (reqGen == activeRequestGen.get()) {
                        if (allowStreaming) callback.onToken(finalOut);
                        callback.onComplete(finalOut);
                    }
                });
                return;
            }

            recordFailureCooldown(target, res.httpCode);
            if (errTrace.length() > 0) errTrace.append(" | ");
            String reason = !res.errorReason.isEmpty() ? res.errorReason : "Respons tidak valid";
            errTrace.append(target.name).append(": ").append(reason);
        }

        lastUsageStatus = "Gagal menghubungi AI";
        postErrorIfCurrent(reqGen, callback, "Gagal (" + errTrace + ")");
    }

    private boolean isUsableExamResponse(String s) {
        if (!isValidResponse(s)) return false;
        String lower = s.trim().toLowerCase(Locale.US);
        return !lower.startsWith("(note:")
                && !lower.startsWith("i cannot")
                && !lower.startsWith("maaf, saya tidak dapat");
    }

    private boolean isValidResponse(String s) {
        if (s == null) return false;
        String t = s.trim();
        return !t.isEmpty() && !"null".equalsIgnoreCase(t);
    }

    private AttemptResult executeSingleSync(
            ProviderTarget target,
            String systemText,
            List<ChatTurn> turns,
            String base64Jpeg,
            int readTimeoutMs
    ) {
        AttemptResult res = executeHttpCall(
                target, systemText, turns, base64Jpeg, readTimeoutMs,
                target.isNativeGemini && !target.thinkingLevel.isEmpty()
        );
        if (target.isNativeGemini && !isValidResponse(res.text) && res.httpCode == 400) {
            res = executeHttpCall(target, systemText, turns, base64Jpeg, readTimeoutMs, false);
        }
        return res;
    }

    private JSONObject buildGeminiRequestBody(
            ProviderTarget target,
            String systemText,
            List<ChatTurn> turns,
            String base64Jpeg,
            boolean useThinkingConfig
    ) throws Exception {
        JSONObject body = new JSONObject();
        if (systemText != null && !systemText.trim().isEmpty()) {
            JSONArray sysParts = new JSONArray().put(new JSONObject().put("text", systemText));
            body.put("system_instruction", new JSONObject().put("parts", sysParts));
        }

        JSONArray contents = new JSONArray();
        for (int i = 0; i < turns.size(); i++) {
            ChatTurn turn = turns.get(i);
            String geminiRole = "assistant".equals(turn.role) ? "model" : "user";
            JSONArray parts = new JSONArray().put(new JSONObject().put("text", turn.text));
            if (i == turns.size() - 1 && "user".equals(turn.role) && base64Jpeg != null && !base64Jpeg.isEmpty()) {
                JSONObject inlineData = new JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", base64Jpeg);
                parts.put(new JSONObject().put("inline_data", inlineData));
            }
            contents.put(new JSONObject().put("role", geminiRole).put("parts", parts));
        }
        body.put("contents", contents);

        JSONObject genConfig = new JSONObject();
        genConfig.put("temperature", 0.0);
        genConfig.put("maxOutputTokens", target.isFastTier ? 1536 : 4096);
        if (useThinkingConfig) {
            genConfig.put("thinkingConfig", new JSONObject().put("thinkingLevel", target.thinkingLevel));
        }
        body.put("generationConfig", genConfig);
        return body;
    }

    private JSONObject buildOpenAiRequestBody(
            ProviderTarget target,
            String systemText,
            List<ChatTurn> turns,
            String base64Jpeg
    ) throws Exception {
        JSONObject body = new JSONObject();
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "system").put("content", systemText));

        for (int i = 0; i < turns.size(); i++) {
            ChatTurn turn = turns.get(i);
            if (i == turns.size() - 1 && "user".equals(turn.role) && base64Jpeg != null && !base64Jpeg.isEmpty()) {
                JSONArray contentArr = new JSONArray();
                contentArr.put(new JSONObject().put("type", "text").put("text", turn.text));
                contentArr.put(new JSONObject()
                        .put("type", "image_url")
                        .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + base64Jpeg)));
                messages.put(new JSONObject().put("role", "user").put("content", contentArr));
            } else {
                messages.put(new JSONObject().put("role", turn.role).put("content", turn.text));
            }
        }
        body.put("model", target.model);
        body.put("messages", messages);
        body.put("temperature", 0.0);
        body.put("max_tokens", target.isFastTier ? 1536 : 4096);
        body.put("stream", false);
        return body;
    }

    private AttemptResult executeGeminiSseStream(
            int reqGen,
            ProviderTarget target,
            String systemText,
            List<ChatTurn> turns,
            String base64Jpeg,
            int readTimeoutMs,
            StreamCallback callback
    ) {
        AttemptResult res = executeGeminiSseStreamOnce(
                reqGen, target, systemText, turns, base64Jpeg, readTimeoutMs,
                !target.thinkingLevel.isEmpty(), callback
        );
        if (res.httpCode == 400 && !target.thinkingLevel.isEmpty() && reqGen == activeRequestGen.get()) {
            res = executeGeminiSseStreamOnce(reqGen, target, systemText, turns, base64Jpeg, readTimeoutMs, false, callback);
        }
        return res;
    }

    private AttemptResult executeGeminiSseStreamOnce(
            int reqGen,
            ProviderTarget target,
            String systemText,
            List<ChatTurn> turns,
            String base64Jpeg,
            int readTimeoutMs,
            boolean useThinkingConfig,
            StreamCallback callback
    ) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = buildGeminiRequestBody(target, systemText, turns, base64Jpeg, useThinkingConfig);
            URL url = new URL(target.streamEndpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            conn.setRequestProperty("x-goog-api-key", target.apiKey);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String errBody = readStream(conn.getErrorStream(), conn.getContentEncoding());
                return new AttemptResult(null, extractShortApiError(errBody, code), code);
            }

            StringBuilder full = new StringBuilder();
            InputStream rawIs = unwrapStream(conn.getInputStream(), conn.getContentEncoding());
            try (BufferedReader br = new BufferedReader(new InputStreamReader(rawIs, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (reqGen != activeRequestGen.get()) return new AttemptResult(null, "Dibatalkan", 0);
                    if (!line.startsWith("data:")) continue;
                    String payload = line.substring(5).trim();
                    if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
                    String chunk = extractGeminiChunkText(payload);
                    if (!chunk.isEmpty()) {
                        full.append(chunk);
                        final String cleanChunk = chunk;
                        mainHandler.post(() -> {
                            if (reqGen == activeRequestGen.get()) callback.onToken(cleanChunk);
                        });
                    }
                }
            }
            String result = full.toString().trim();
            return isValidResponse(result)
                    ? new AttemptResult(result, "", 200)
                    : new AttemptResult(null, "Stream kosong", 200);
        } catch (SocketTimeoutException e) {
            return new AttemptResult(null, "Timeout", 0);
        } catch (UnknownHostException e) {
            return new AttemptResult(null, "Offline/DNS gagal", 0);
        } catch (Exception e) {
            return new AttemptResult(null, e.getClass().getSimpleName(), 0);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String extractGeminiChunkText(String jsonStr) {
        try {
            JSONObject obj = new JSONObject(jsonStr);
            JSONArray candidates = obj.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) return "";
            JSONObject contentObj = candidates.optJSONObject(0).optJSONObject("content");
            if (contentObj == null) return "";
            JSONArray parts = contentObj.optJSONArray("parts");
            if (parts == null) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p != null && !p.optBoolean("thought", false)) {
                    String txt = p.optString("text", "");
                    if (!"null".equalsIgnoreCase(txt.trim())) sb.append(txt);
                }
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private AttemptResult executeHttpCall(
            ProviderTarget target,
            String systemText,
            List<ChatTurn> turns,
            String base64Jpeg,
            int readTimeoutMs,
            boolean useThinkingConfig
    ) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = target.isNativeGemini
                    ? buildGeminiRequestBody(target, systemText, turns, base64Jpeg, useThinkingConfig)
                    : buildOpenAiRequestBody(target, systemText, turns, base64Jpeg);

            URL url = new URL(target.endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept-Encoding", "gzip");

            if (target.isNativeGemini) {
                conn.setRequestProperty("x-goog-api-key", target.apiKey);
            } else {
                conn.setRequestProperty("Authorization", "Bearer " + target.apiKey);
                if (target.endpoint.contains("openrouter.ai")) {
                    conn.setRequestProperty("HTTP-Referer", "https://github.com/hamzahwardoyo-cmd/simple-keyboard");
                    conn.setRequestProperty("X-Title", "Simple Keyboard AI");
                } else if (target.endpoint.contains("models.github.ai")) {
                    conn.setRequestProperty("Accept", "application/vnd.github+json");
                    conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                }
            }

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String errBody = readStream(conn.getErrorStream(), conn.getContentEncoding());
                return new AttemptResult(null, extractShortApiError(errBody, code), code);
            }

            String rawJson = readStream(conn.getInputStream(), conn.getContentEncoding());
            JSONObject obj = new JSONObject(rawJson);

            if (target.isNativeGemini) {
                String extracted = extractGeminiChunkText(rawJson).trim();
                return isValidResponse(extracted)
                        ? new AttemptResult(extracted, "", code)
                        : new AttemptResult(null, "Teks kosong", code);
            } else {
                JSONArray choices = obj.optJSONArray("choices");
                if (choices == null || choices.length() == 0) {
                    return new AttemptResult(null, "Choices kosong", code);
                }
                JSONObject msgObj = choices.optJSONObject(0).optJSONObject("message");
                if (msgObj == null) {
                    return new AttemptResult(null, "Message kosong", code);
                }
                String content = msgObj.isNull("content") ? "" : msgObj.optString("content", "").trim();
                return isValidResponse(content)
                        ? new AttemptResult(content, "", code)
                        : new AttemptResult(null, "Content null", code);
            }
        } catch (SocketTimeoutException e) {
            return new AttemptResult(null, "Timeout", 0);
        } catch (UnknownHostException e) {
            return new AttemptResult(null, "Offline/DNS gagal", 0);
        } catch (Exception e) {
            return new AttemptResult(null, e.getClass().getSimpleName(), 0);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String extractShortApiError(String errJson, int httpCode) {
        String prefix;
        switch (httpCode) {
            case 400: prefix = "HTTP 400 (Payload/Model)"; break;
            case 401: prefix = "HTTP 401 (Key invalid)"; break;
            case 403: prefix = "HTTP 403 (Akses ditolak)"; break;
            case 404: prefix = "HTTP 404 (Model tidak ada)"; break;
            case 429: prefix = "HTTP 429 (Limit)"; break;
            case 500:
            case 502:
            case 503:
            case 504: prefix = "HTTP " + httpCode + " (Server sibuk)"; break;
            default: prefix = "HTTP " + httpCode; break;
        }
        try {
            JSONObject root = new JSONObject(errJson);
            JSONObject err = root.optJSONObject("error");
            if (err != null) {
                String msg = err.optString("message", "");
                if (!msg.isEmpty()) {
                    return prefix + ": " + (msg.length() > 48 ? msg.substring(0, 48) : msg);
                }
            }
        } catch (Exception ignored) {}
        return prefix;
    }

    private String buildSystemInstruction(String action) {
        String base = "Kamu adalah asisten AI cerdas di dalam keyboard Android. DILARANG memakai LaTeX ($...$, \\frac) atau Markdown (**, ##, backtick).";
        switch (action) {
            case "summarize":
                return base + " Ringkas inti informasi dari teks/halaman berikut menjadi poin-poin paling penting (maksimal 4-5 poin singkat) dalam Bahasa Indonesia yang jelas.";
            case "compress_answer":
                return base + " Padatkan jawaban berikut menjadi versi paling singkat dan langsung ke intinya (1-3 baris maksimal) tanpa menghilangkan jawaban utama.";
            case "explain":
                return base + " Jelaskan maksud, istilah, atau materi berikut secara sederhana, runtut, dan mudah dipahami dalam Bahasa Indonesia.";
            case "translate_id":
                return base + " Terjemahkan teks berikut ke Bahasa Indonesia yang natural dan akurat. Tulis HANYA hasil terjemahannya tanpa pembuka.";
            case "translate_en":
                return base + " Translate the text into natural, fluent English. Output ONLY the translation without extra commentary.";
            case "grammar":
                return base + " Perbaiki ejaan, tanda baca, dan tata bahasa teks berikut (pertahankan bahasa aslinya: Indonesia atau Inggris). Tulis HANYA teks yang sudah diperbaiki.";
            case "formal":
                return base + " Ubah gaya bahasa teks berikut menjadi sopan, rapi, dan profesional (pertahankan bahasa aslinya). Tulis HANYA hasil ubahannya.";
            case "casual":
                return base + " Ubah gaya bahasa teks berikut menjadi santai, akrab, dan natural (pertahankan bahasa aslinya). Tulis HANYA hasil ubahannya.";
            case "reply":
                return base + " Buatkan 2 opsi balasan singkat yang relevan, sopan/natural sesuai konteks pesan atau layar (gunakan bahasa yang sesuai). Format:\n1. ...\n2. ...";
            default:
                return base + " Jawab singkat, cepat, dan akurat dalam Bahasa Indonesia. "
                        + "Tulis JAWABAN INTI di baris paling atas, baru setelah 1 baris kosong tulis Penjelasan: singkat di bawahnya. "
                        + "Gunakan simbol teks biasa (+, -, ×, ÷, /, =, √, ^).";
        }
    }

    private String buildUserMessage(String action, String prompt, String editorText) {
        boolean hasEditor = editorText != null && !editorText.trim().isEmpty();
        boolean hasPrompt = prompt != null && !prompt.trim().isEmpty();
        if ("ask".equals(action)) {
            if (hasEditor && hasPrompt) return "Teks di kolom input:\n" + editorText + "\n\nPermintaan: " + prompt;
            return hasPrompt ? prompt : (hasEditor ? editorText : "");
        }
        if ("compress_answer".equals(action)) {
            return hasPrompt ? prompt : (hasEditor ? editorText : "");
        }
        if (hasPrompt && hasEditor) {
            return "Instruksi: " + prompt + "\n\nTeks:\n" + editorText;
        }
        return hasPrompt ? prompt : (hasEditor ? editorText : "");
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format(Locale.US, "%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            return String.valueOf(input.hashCode());
        }
    }

    private String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }

    private InputStream unwrapStream(InputStream is, String contentEncoding) {
        if (is == null) return null;
        if (contentEncoding != null && contentEncoding.toLowerCase(Locale.US).contains("gzip")) {
            try {
                return new GZIPInputStream(is);
            } catch (Exception ignored) {}
        }
        return is;
    }

    private String readStream(InputStream is, String contentEncoding) {
        if (is == null) return "";
        InputStream unwrapped = unwrapStream(is, contentEncoding);
        try (BufferedReader br = new BufferedReader(new InputStreamReader(unwrapped, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l);
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void postErrorIfCurrent(int reqGen, StreamCallback cb, String msg) {
        mainHandler.post(() -> {
            if (reqGen == activeRequestGen.get()) cb.onError(msg);
        });
    }
}
