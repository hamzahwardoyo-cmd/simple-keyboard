package rkr.simplekeyboard.inputmethod.ai;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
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
        final String thinkingLevel;

        ProviderTarget(String name, String endpoint, String streamEndpoint, String apiKey, String model,
                       boolean isFastTier, boolean isNativeGemini, String thinkingLevel) {
            this.name = name;
            this.endpoint = endpoint;
            this.streamEndpoint = streamEndpoint;
            this.apiKey = apiKey;
            this.model = model;
            this.isFastTier = isFastTier;
            this.isNativeGemini = isNativeGemini;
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

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger activeRequestGen = new AtomicInteger(0);
    private final ConcurrentHashMap<String, Long> cooldownUntilMs = new ConcurrentHashMap<>();
    private final Map<String, String> responseCache = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 32;
                }
            }
    );
    private volatile String lastUsageStatus = "AI Siap";

    public interface StreamCallback {
        void onToken(String chunk);
        void onComplete(String fullText);
        void onError(String message);
    }

    public GeminiImeClient(String ignoredEndpointUrl) {}

    public String getLastUsageStatus() {
        return lastUsageStatus;
    }

    public void cancelActiveRequest() {
        activeRequestGen.incrementAndGet();
    }

    public static String cleanReadableOutput(String raw) {
        if (raw == null) return "";
        return raw
                .replaceAll("(?s)<think>.*?</think>", "")
                .replaceAll("(?s)<analisis>.*?</analisis>", "")
                .replaceAll("(?i)</?(think|analisis)>", "")
                .replaceAll("(?m)^\\s*```[a-zA-Z0-9_-]*\\s*$", "")
                .replace("$$", "")
                .replace("$", "")
                .replaceAll("\\\\left|\\\\right", "")
                .replaceAll("\\\\(?:text|mathrm|mathbf|operatorname)\\{([^}]*)\\}", "$1")
                .replaceAll("\\\\frac\\{([A-Za-z0-9]+)\\}\\{([A-Za-z0-9]+)\\}", "$1/$2")
                .replaceAll("\\\\frac\\{([^{}]+)\\}\\{([^{}]+)\\}", "($1)/($2)")
                .replaceAll("\\\\sqrt\\{([^{}]+)\\}", "√($1)")
                .replace("\\times", "×")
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
                .replace("\\pi", "π")
                .replace("^\\circ", "°")
                .replace("\\circ", "°")
                .replace("\\Rightarrow", "=>")
                .replace("\\rightarrow", "->")
                .replace("\\to", "->")
                .replace("\\,", " ")
                .replace("\\;", " ")
                .replace("\\quad", " ")
                .replaceAll("(?m)^\\s*#{1,6}\\s*", "")
                .replaceAll("(?m)^\\s*[-*_]{3,}\\s*$", "")
                .replaceAll("(?m)^\\s*\\*\\s+", "• ")
                .replace("**", "")
                .replace("__", "")
                .replace("`", "")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private List<ProviderTarget> buildTargets(boolean prioritizeFastPrompt) {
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

        if (prioritizeFastPrompt) {
            if (!geminiKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Gemini 3.1 Lite",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:generateContent",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:streamGenerateContent?alt=sse",
                        geminiKey,
                        "gemini-3.1-flash-lite-preview",
                        true,
                        true,
                        "MINIMAL"
                ));
            }
            if (!groqKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Groq Llama-4",
                        "https://api.groq.com/openai/v1/chat/completions",
                        "",
                        groqKey,
                        "meta-llama/llama-4-scout-17b-16e-instruct",
                        true,
                        false,
                        ""
                ));
            }
            if (!geminiKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Gemini 3 Flash",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:generateContent",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:streamGenerateContent?alt=sse",
                        geminiKey,
                        "gemini-3-flash-preview",
                        true,
                        true,
                        "MINIMAL"
                ));
            }
            if (!groqKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Groq GPT-120B",
                        "https://api.groq.com/openai/v1/chat/completions",
                        "",
                        groqKey,
                        "openai/gpt-oss-120b",
                        true,
                        false,
                        ""
                ));
            }
            if (!mistralKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Mistral 8B",
                        "https://api.mistral.ai/v1/chat/completions",
                        "",
                        mistralKey,
                        "ministral-8b-latest",
                        true,
                        false,
                        ""
                ));
            }
            if (!githubKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "GitHub GPT-4.1 Mini",
                        "https://models.github.ai/inference/chat/completions",
                        "",
                        githubKey,
                        "openai/gpt-4.1-mini",
                        true,
                        false,
                        ""
                ));
            }
        } else {
            if (!geminiKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Gemini 3 Flash",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:generateContent",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:streamGenerateContent?alt=sse",
                        geminiKey,
                        "gemini-3-flash-preview",
                        false,
                        true,
                        "LOW"
                ));
                targets.add(new ProviderTarget(
                        "Gemini 3.1 Lite",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:generateContent",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:streamGenerateContent?alt=sse",
                        geminiKey,
                        "gemini-3.1-flash-lite-preview",
                        true,
                        true,
                        "LOW"
                ));
            }
            if (!groqKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Groq GPT-120B",
                        "https://api.groq.com/openai/v1/chat/completions",
                        "",
                        groqKey,
                        "openai/gpt-oss-120b",
                        false,
                        false,
                        ""
                ));
                targets.add(new ProviderTarget(
                        "Groq Llama-4",
                        "https://api.groq.com/openai/v1/chat/completions",
                        "",
                        groqKey,
                        "meta-llama/llama-4-scout-17b-16e-instruct",
                        true,
                        false,
                        ""
                ));
            }
            if (!githubKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "GitHub GPT-4.1 Mini",
                        "https://models.github.ai/inference/chat/completions",
                        "",
                        githubKey,
                        "openai/gpt-4.1-mini",
                        false,
                        false,
                        ""
                ));
            }
            if (!mistralKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Mistral Small",
                        "https://api.mistral.ai/v1/chat/completions",
                        "",
                        mistralKey,
                        "mistral-small-latest",
                        false,
                        false,
                        ""
                ));
            }
        }

        if (!cfUrl.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Cloudflare 70B",
                    cfUrl,
                    "",
                    cfToken,
                    "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
                    false,
                    false,
                    ""
            ));
            targets.add(new ProviderTarget(
                    "Cloudflare 8B",
                    cfUrl,
                    "",
                    cfToken,
                    "@cf/meta/llama-3.1-8b-instruct-fast",
                    true,
                    false,
                    ""
            ));
        }

        if (!openrouterKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "OpenRouter Auto",
                    "https://openrouter.ai/api/v1/chat/completions",
                    "",
                    openrouterKey,
                    "openrouter/free",
                    false,
                    false,
                    ""
            ));
            targets.add(new ProviderTarget(
                    "OpenRouter Llama70B",
                    "https://openrouter.ai/api/v1/chat/completions",
                    "",
                    openrouterKey,
                    "meta-llama/llama-3.3-70b-instruct:free",
                    false,
                    false,
                    ""
            ));
        }

        if (!groqKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Groq 8B",
                    "https://api.groq.com/openai/v1/chat/completions",
                    "",
                    groqKey,
                    "llama-3.1-8b-instant",
                    true,
                    false,
                    ""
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
            durationMs = 300_000L; // 5m for auth/model errors
        } else if (httpCode == 429) {
            durationMs = 60_000L;  // 60s for rate limit
        } else {
            durationMs = 30_000L;  // 30s for transient network/timeout
        }
        cooldownUntilMs.put(target.name, System.currentTimeMillis() + durationMs);
    }

    public void solveWithProgressiveVerification(String initialPrompt, String formatRules, StreamCallback callback) {
        final int reqGen = activeRequestGen.incrementAndGet();
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            String cacheKey = "scan:" + initialPrompt.hashCode();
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

            List<ProviderTarget> allTargets = buildTargets(false);
            if (allTargets.isEmpty()) {
                lastUsageStatus = "API Key kosong saat build";
                postErrorIfCurrent(reqGen, callback, "Semua API Key kosong. Cek Settings > Secrets and variables > Actions di GitHub.");
                return;
            }

            String systemInstruction = "Kamu adalah pakar akademik Indonesia yang menjawab semua jenis soal (Pilihan Ganda, PG Kompleks, Menjodohkan, Isian Singkat, Essay) dengan akurasi 100%. "
                    + "WAJIB tulis JAWABAN FINAL di bagian paling atas sesuai format soal, baru setelah 1 baris kosong tulis Penjelasan: singkat di bawahnya. "
                    + "DILARANG menulis kalimat pembuka, catatan (Note), tag XML, LaTeX ($...$, \\frac, \\times), atau Markdown (**, ##, backtick).";

            List<ChatTurn> singleTurn = new ArrayList<>();
            singleTurn.add(new ChatTurn("user", initialPrompt));

            executePool(reqGen, allTargets, systemInstruction, singleTurn, 13000, true, true, cacheKey, startMs, callback);
        });
    }

    public void reverifyAnswer(String originalContext, String previousDraft, String formatRules, StreamCallback callback) {
        final int reqGen = activeRequestGen.incrementAndGet();
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> allTargets = buildTargets(false);
            if (allTargets.isEmpty()) {
                postErrorIfCurrent(reqGen, callback, "Semua API Key kosong.");
                return;
            }

            String systemInstruction = "Kamu adalah auditor jawaban akademik Indonesia. Periksa ulang jawaban sebelumnya terhadap teks/soal asli secara kritis. "
                    + "Perbaiki kesalahan konsep, hitungan, atau opsi bila ada, atau pertahankan jika sudah 100% tepat. "
                    + "WAJIB tulis JAWABAN FINAL terverifikasi di bagian paling atas, diikuti 1 baris kosong lalu Penjelasan: singkat. "
                    + "DILARANG memakai LaTeX atau Markdown.";

            String verifyPrompt = "PERIKSA ULANG jawaban berikut terhadap soal/konteks asli.\n\n"
                    + "Aturan Format:\n" + formatRules + "\n"
                    + "Jawaban Sebelumnya:\n" + previousDraft + "\n\n"
                    + "Konteks / Soal Asli:\n" + originalContext;

            List<ChatTurn> turns = new ArrayList<>();
            turns.add(new ChatTurn("user", verifyPrompt));

            executePool(reqGen, allTargets, systemInstruction, turns, 14000, true, false, "", startMs, callback);
        });
    }

    public void streamAction(String prompt, String editorText, String action, StreamCallback callback) {
        streamConversation(null, "", prompt, editorText, action, callback);
    }

    public void streamConversation(
            List<ChatTurn> priorTurns,
            String pinnedScreenContext,
            String prompt,
            String editorText,
            String action,
            StreamCallback callback
    ) {
        final int reqGen = activeRequestGen.incrementAndGet();
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> orderedPool = buildTargets(true);
            if (orderedPool.isEmpty()) {
                postErrorIfCurrent(reqGen, callback, "Belum ada API Key.");
                return;
            }

            String sys = buildSystemInstruction(action);
            if (pinnedScreenContext != null && !pinnedScreenContext.trim().isEmpty()) {
                String trimmedCtx = pinnedScreenContext.length() > 14000
                        ? pinnedScreenContext.substring(0, 14000)
                        : pinnedScreenContext;
                sys = sys + "\n\nKonteks Halaman / Soal Terkait:\n" + trimmedCtx;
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

            String cacheKey = (priorTurns == null || priorTurns.isEmpty()) && !"ask".equals(action)
                    ? action + ":" + usr.hashCode()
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

            executePool(reqGen, orderedPool, sys, turns, 8500, false, true, cacheKey, startMs, callback);
        });
    }

    private void executePool(
            int reqGen,
            List<ProviderTarget> pool,
            String systemInstruction,
            List<ChatTurn> turns,
            int readTimeoutMs,
            boolean examMode,
            boolean allowStreaming,
            String cacheKey,
            long startMs,
            StreamCallback callback
    ) {
        StringBuilder errTrace = new StringBuilder();
        int idx = 0;

        // Try fast native Gemini SSE streaming on index 0 first for instant TTFT
        if (allowStreaming && !pool.isEmpty()) {
            ProviderTarget primary = pool.get(0);
            if (primary.isNativeGemini && !primary.streamEndpoint.isEmpty()) {
                AttemptResult streamed = executeGeminiSseStream(reqGen, primary, systemInstruction, turns, readTimeoutMs, callback);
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
                recordFailureCooldown(primary, streamed.httpCode);
                errTrace.append(primary.name).append(": ").append(streamed.errorReason);
                idx = 1;
            }
        }

        // 2-way parallel race for the next two healthy providers to cut tail latency
        if (pool.size() - idx >= 2) {
            final ProviderTarget t1 = pool.get(idx);
            final ProviderTarget t2 = pool.get(idx + 1);
            idx += 2;

            CompletionService<AttemptResult> race = new ExecutorCompletionService<>(executor);
            Future<AttemptResult> f1 = race.submit(() -> executeSingleSync(t1, systemInstruction, turns, readTimeoutMs));
            Future<AttemptResult> f2 = race.submit(() -> executeSingleSync(t2, systemInstruction, turns, readTimeoutMs));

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

            AttemptResult res = executeSingleSync(target, systemInstruction, turns, readTimeoutMs);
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

    private AttemptResult executeSingleSync(ProviderTarget target, String systemText, List<ChatTurn> turns, int readTimeoutMs) {
        AttemptResult res = executeHttpCall(target, systemText, turns, readTimeoutMs, target.isNativeGemini && !target.thinkingLevel.isEmpty());
        if (target.isNativeGemini && !isValidResponse(res.text) && res.httpCode == 400) {
            res = executeHttpCall(target, systemText, turns, readTimeoutMs, false);
        }
        return res;
    }

    private JSONObject buildGeminiRequestBody(ProviderTarget target, String systemText, List<ChatTurn> turns, boolean useThinkingConfig) throws Exception {
        JSONObject body = new JSONObject();
        if (systemText != null && !systemText.trim().isEmpty()) {
            JSONArray sysParts = new JSONArray().put(new JSONObject().put("text", systemText));
            body.put("system_instruction", new JSONObject().put("parts", sysParts));
        }

        JSONArray contents = new JSONArray();
        for (ChatTurn turn : turns) {
            String geminiRole = "assistant".equals(turn.role) ? "model" : "user";
            JSONArray parts = new JSONArray().put(new JSONObject().put("text", turn.text));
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

    private AttemptResult executeGeminiSseStream(
            int reqGen,
            ProviderTarget target,
            String systemText,
            List<ChatTurn> turns,
            int readTimeoutMs,
            StreamCallback callback
    ) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = buildGeminiRequestBody(target, systemText, turns, !target.thinkingLevel.isEmpty());
            URL url = new URL(target.streamEndpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("x-goog-api-key", target.apiKey);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String errBody = readStream(conn.getErrorStream());
                return new AttemptResult(null, extractShortApiError(errBody, code), code);
            }

            StringBuilder full = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (reqGen != activeRequestGen.get()) return new AttemptResult(null, "Cancelled", 0);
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

    private AttemptResult executeHttpCall(ProviderTarget target, String systemText, List<ChatTurn> turns, int readTimeoutMs, boolean useThinkingConfig) {
        HttpURLConnection conn = null;
        try {
            JSONObject body;
            if (target.isNativeGemini) {
                body = buildGeminiRequestBody(target, systemText, turns, useThinkingConfig);
            } else {
                body = new JSONObject();
                JSONArray messages = new JSONArray();
                messages.put(new JSONObject().put("role", "system").put("content", systemText));
                for (ChatTurn turn : turns) {
                    messages.put(new JSONObject().put("role", turn.role).put("content", turn.text));
                }
                body.put("model", target.model);
                body.put("messages", messages);
                body.put("temperature", 0.0);
                body.put("max_tokens", target.isFastTier ? 1536 : 4096);
                body.put("stream", false);
            }

            URL url = new URL(target.endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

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
                String errBody = readStream(conn.getErrorStream());
                return new AttemptResult(null, extractShortApiError(errBody, code), code);
            }

            String rawJson = readStream(conn.getInputStream());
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
        } catch (Exception e) {
            return new AttemptResult(null, e.getClass().getSimpleName(), 0);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String extractShortApiError(String errJson, int httpCode) {
        try {
            JSONObject root = new JSONObject(errJson);
            JSONObject err = root.optJSONObject("error");
            if (err != null) {
                String msg = err.optString("message", "");
                if (!msg.isEmpty()) {
                    return "HTTP " + httpCode + " (" + (msg.length() > 65 ? msg.substring(0, 65) : msg) + ")";
                }
            }
        } catch (Exception ignored) {}
        return "HTTP " + httpCode;
    }

    private String buildSystemInstruction(String action) {
        String base = "You are a helpful AI assistant inside a mobile keyboard.";
        switch (action) {
            case "grammar": return base + " Fix spelling and grammar. Output ONLY the corrected text.";
            case "formal": return base + " Rewrite in a formal tone. Output ONLY the rewritten text.";
            case "casual": return base + " Rewrite in a casual tone. Output ONLY the casual text.";
            case "translate_en": return base + " Translate into English. Output ONLY the translation.";
            case "reply": return base + " Draft a short reply. Output ONLY the reply.";
            default: return base + " Jawab singkat, cepat, dan akurat dalam Bahasa Indonesia. "
                    + "Tulis JAWABAN INTI di baris paling atas, baru setelah 1 baris kosong tulis Penjelasan: singkat di bawahnya. "
                    + "DILARANG memakai LaTeX ($...$, \\frac, \\times) atau Markdown (**, ##, backtick). Gunakan simbol teks biasa (+, -, ×, ÷, /, =, √, ^).";
        }
    }

    private String buildUserMessage(String action, String prompt, String editorText) {
        boolean hasEditor = editorText != null && !editorText.trim().isEmpty();
        boolean hasPrompt = prompt != null && !prompt.trim().isEmpty();
        if ("ask".equals(action)) {
            if (hasEditor && hasPrompt) return "App text:\n" + editorText + "\n\nRequest: " + prompt;
            return hasPrompt ? prompt : (hasEditor ? editorText : "");
        }
        return hasEditor ? editorText : (hasPrompt ? prompt : "");
    }

    private String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }

    private String readStream(InputStream is) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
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
