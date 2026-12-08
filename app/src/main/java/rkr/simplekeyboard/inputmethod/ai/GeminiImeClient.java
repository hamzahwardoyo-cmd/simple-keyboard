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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rkr.simplekeyboard.inputmethod.BuildConfig;

public class GeminiImeClient {

    private static class ProviderTarget {
        final String name;
        final String endpoint;
        final String apiKey;
        final String model;
        final boolean isFastTier;
        final boolean isNativeGemini;
        final String thinkingLevel;

        ProviderTarget(String name, String endpoint, String apiKey, String model,
                       boolean isFastTier, boolean isNativeGemini, String thinkingLevel) {
            this.name = name;
            this.endpoint = endpoint;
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

        AttemptResult(String text, String errorReason) {
            this.text = text;
            this.errorReason = errorReason;
        }
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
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
            if (!groqKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Groq Llama-4",
                        "https://api.groq.com/openai/v1/chat/completions",
                        groqKey,
                        "meta-llama/llama-4-scout-17b-16e-instruct",
                        true,
                        false,
                        ""
                ));
            }
            if (!geminiKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Gemini 3.1 Lite",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:generateContent",
                        geminiKey,
                        "gemini-3.1-flash-lite-preview",
                        true,
                        true,
                        "MINIMAL"
                ));
                targets.add(new ProviderTarget(
                        "Gemini 3 Flash",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:generateContent",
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
                        geminiKey,
                        "gemini-3-flash-preview",
                        false,
                        true,
                        "LOW"
                ));
                targets.add(new ProviderTarget(
                        "Gemini 3.1 Lite",
                        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:generateContent",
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
                        groqKey,
                        "openai/gpt-oss-120b",
                        false,
                        false,
                        ""
                ));
                targets.add(new ProviderTarget(
                        "Groq Llama-4",
                        "https://api.groq.com/openai/v1/chat/completions",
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
                    cfToken,
                    "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
                    false,
                    false,
                    ""
            ));
            targets.add(new ProviderTarget(
                    "Cloudflare 8B",
                    cfUrl,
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
                    openrouterKey,
                    "openrouter/free",
                    false,
                    false,
                    ""
            ));
            targets.add(new ProviderTarget(
                    "OpenRouter Llama70B",
                    "https://openrouter.ai/api/v1/chat/completions",
                    openrouterKey,
                    "meta-llama/llama-3.3-70b-instruct:free",
                    false,
                    false,
                    ""
            ));
        }

        if (prioritizeFastPrompt) {
            if (!mistralKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Mistral Small",
                        "https://api.mistral.ai/v1/chat/completions",
                        mistralKey,
                        "mistral-small-latest",
                        false,
                        false,
                        ""
                ));
            }
            if (!githubKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "GitHub GPT-4o Mini",
                        "https://models.github.ai/inference/chat/completions",
                        githubKey,
                        "openai/gpt-4o-mini",
                        true,
                        false,
                        ""
                ));
            }
        } else {
            if (!githubKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "GitHub GPT-4o Mini",
                        "https://models.github.ai/inference/chat/completions",
                        githubKey,
                        "openai/gpt-4o-mini",
                        true,
                        false,
                        ""
                ));
            }
            if (!mistralKey.isEmpty()) {
                targets.add(new ProviderTarget(
                        "Mistral 8B",
                        "https://api.mistral.ai/v1/chat/completions",
                        mistralKey,
                        "ministral-8b-latest",
                        true,
                        false,
                        ""
                ));
            }
        }

        if (!groqKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Groq 8B",
                    "https://api.groq.com/openai/v1/chat/completions",
                    groqKey,
                    "llama-3.1-8b-instant",
                    true,
                    false,
                    ""
            ));
        }

        return targets;
    }

    public void solveWithProgressiveVerification(String initialPrompt, String formatRules, StreamCallback callback) {
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> allTargets = buildTargets(false);
            if (allTargets.isEmpty()) {
                lastUsageStatus = "API Key kosong saat build";
                postError(callback, "Semua API Key kosong. Cek Settings > Secrets and variables > Actions di GitHub.");
                return;
            }

            String systemInstruction = "Kamu adalah pakar akademik Indonesia yang menjawab semua jenis soal (Pilihan Ganda, PG Kompleks, Menjodohkan, Isian Singkat, Essay) dengan akurasi 100%. "
                    + "WAJIB tulis JAWABAN FINAL di bagian paling atas sesuai format soal, baru setelah 1 baris kosong tulis Penjelasan: singkat di bawahnya. "
                    + "DILARANG menulis kalimat pembuka, catatan (Note), tag XML, LaTeX ($...$, \\frac, \\times), atau Markdown (**, ##, backtick).";

            String finalAnswer = "";
            String usedName = "";
            StringBuilder errorTrace = new StringBuilder();

            for (ProviderTarget target : allTargets) {
                AttemptResult res = executeSingleSync(target, systemInstruction, initialPrompt, 15000);
                if (isUsableExamResponse(res.text)) {
                    finalAnswer = cleanReadableOutput(res.text);
                    usedName = target.name;
                    break;
                } else {
                    if (errorTrace.length() > 0) errorTrace.append(" | ");
                    String reason = !res.errorReason.isEmpty() ? res.errorReason : "Respons tidak valid";
                    errorTrace.append(target.name).append(": ").append(reason);
                }
            }

            if (!isUsableExamResponse(finalAnswer)) {
                lastUsageStatus = "Gagal menghubungi AI";
                String detail = errorTrace.length() > 0 ? errorTrace.toString() : "Tidak ada respons dari server AI";
                postError(callback, detail);
                return;
            }

            double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
            lastUsageStatus = String.format(Locale.US, "%.1fdtk | %s", elapsedSec, usedName);
            final String outputToReturn = finalAnswer;
            mainHandler.post(() -> callback.onComplete(outputToReturn));
        });
    }

    public void streamAction(String prompt, String editorText, String action, StreamCallback callback) {
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> orderedPool = buildTargets(true);
            if (orderedPool.isEmpty()) {
                postError(callback, "Belum ada API Key.");
                return;
            }

            String sys = buildSystemInstruction(action);
            String usr = buildUserMessage(action, prompt, editorText);

            AttemptResult success = null;
            ProviderTarget usedTarget = null;
            StringBuilder errTrace = new StringBuilder();

            for (ProviderTarget target : orderedPool) {
                AttemptResult res = executeSingleSync(target, sys, usr, 9000);
                if (isValidResponse(res.text)) {
                    success = res;
                    usedTarget = target;
                    break;
                }
                if (errTrace.length() > 0) errTrace.append(" | ");
                errTrace.append(target.name).append(": ").append(res.errorReason);
            }

            if (success == null || usedTarget == null) {
                lastUsageStatus = "Gagal menghubungi AI";
                postError(callback, "Gagal (" + errTrace + ")");
                return;
            }

            double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
            lastUsageStatus = String.format(Locale.US, "%.1fdtk | %s", elapsedSec, usedTarget.name);
            final String finalOut = cleanReadableOutput(success.text);
            mainHandler.post(() -> {
                callback.onToken(finalOut);
                callback.onComplete(finalOut);
            });
        });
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

    private AttemptResult executeSingleSync(ProviderTarget target, String systemText, String userText, int readTimeoutMs) {
        AttemptResult res = executeHttpCall(target, systemText, userText, readTimeoutMs, target.isNativeGemini && !target.thinkingLevel.isEmpty());
        if (target.isNativeGemini && !isValidResponse(res.text) && res.errorReason.startsWith("HTTP 400")) {
            res = executeHttpCall(target, systemText, userText, readTimeoutMs, false);
        }
        return res;
    }

    private AttemptResult executeHttpCall(ProviderTarget target, String systemText, String userText, int readTimeoutMs, boolean useThinkingConfig) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            if (target.isNativeGemini) {
                String combinedPrompt = systemText + "\n\n" + userText;
                JSONArray userParts = new JSONArray().put(new JSONObject().put("text", combinedPrompt));
                JSONArray contents = new JSONArray().put(new JSONObject().put("role", "user").put("parts", userParts));
                body.put("contents", contents);

                JSONObject genConfig = new JSONObject();
                genConfig.put("temperature", 0.0);
                genConfig.put("maxOutputTokens", target.isFastTier ? 1536 : 4096);
                if (useThinkingConfig) {
                    genConfig.put("thinkingConfig", new JSONObject().put("thinkingLevel", target.thinkingLevel));
                }
                body.put("generationConfig", genConfig);
            } else {
                JSONArray messages = new JSONArray();
                messages.put(new JSONObject().put("role", "system").put("content", systemText));
                messages.put(new JSONObject().put("role", "user").put("content", userText));
                body.put("model", target.model);
                body.put("messages", messages);
                body.put("temperature", 0.0);
                body.put("max_tokens", target.isFastTier ? 1536 : 4096);
                body.put("stream", false);
            }

            URL url = new URL(target.endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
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
                return new AttemptResult(null, extractShortApiError(errBody, code));
            }

            String rawJson = readStream(conn.getInputStream());
            JSONObject obj = new JSONObject(rawJson);

            if (target.isNativeGemini) {
                JSONArray candidates = obj.optJSONArray("candidates");
                if (candidates == null || candidates.length() == 0) {
                    return new AttemptResult(null, "Candidates kosong");
                }
                JSONObject contentObj = candidates.optJSONObject(0).optJSONObject("content");
                if (contentObj == null) {
                    return new AttemptResult(null, "Content kosong");
                }
                JSONArray parts = contentObj.optJSONArray("parts");
                if (parts == null || parts.length() == 0) {
                    return new AttemptResult(null, "Parts kosong");
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.optJSONObject(i);
                    if (p != null && !p.optBoolean("thought", false)) {
                        String txt = p.optString("text", "");
                        if (!"null".equalsIgnoreCase(txt.trim())) {
                            sb.append(txt);
                        }
                    }
                }
                String extracted = sb.toString().trim();
                return isValidResponse(extracted)
                        ? new AttemptResult(extracted, "")
                        : new AttemptResult(null, "Teks kosong");
            } else {
                JSONArray choices = obj.optJSONArray("choices");
                if (choices == null || choices.length() == 0) {
                    return new AttemptResult(null, "Choices kosong");
                }
                JSONObject msgObj = choices.optJSONObject(0).optJSONObject("message");
                if (msgObj == null) {
                    return new AttemptResult(null, "Message kosong");
                }
                String content = msgObj.isNull("content") ? "" : msgObj.optString("content", "").trim();
                return isValidResponse(content)
                        ? new AttemptResult(content, "")
                        : new AttemptResult(null, "Content null");
            }
        } catch (Exception e) {
            return new AttemptResult(null, e.getClass().getSimpleName());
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

    private void postError(StreamCallback cb, String msg) {
        mainHandler.post(() -> cb.onError(msg));
    }
}
