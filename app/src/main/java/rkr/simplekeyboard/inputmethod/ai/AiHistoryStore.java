package rkr.simplekeyboard.inputmethod.ai;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class AiHistoryStore {
    private static final String PREFS_NAME = "stealth_ai_history_v1";
    private static final String KEY_THREADS = "threads_json";
    private static final String KEY_ACCURATE_MODE = "ai_accurate_mode";
    private static final int MAX_THREADS = 50;
    private static final int MAX_MESSAGES_PER_THREAD = 16;
    private static final int MAX_SCREEN_CONTEXT_CHARS = 16000;

    public static class ChatMessage {
        public final String role; // "user" or "assistant"
        public final String text;
        public final long timestamp;

        public ChatMessage(String role, String text, long timestamp) {
            this.role = role;
            this.text = text;
            this.timestamp = timestamp;
        }
    }

    public static class HistoryEntry {
        public final String id;
        public final String title;
        public final String action;
        public final String searchQuery;
        public final String screenContext;
        public final long updatedAt;
        public final List<ChatMessage> messages;

        public HistoryEntry(
                String id,
                String title,
                String action,
                String searchQuery,
                String screenContext,
                long updatedAt,
                List<ChatMessage> messages
        ) {
            this.id = id;
            this.title = title;
            this.action = action;
            this.searchQuery = searchQuery;
            this.screenContext = screenContext;
            this.updatedAt = updatedAt;
            this.messages = messages;
        }

        public String formattedTime() {
            return new SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(new Date(updatedAt));
        }
    }

    private final SharedPreferences prefs;

    public AiHistoryStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public synchronized boolean isAccurateMode() {
        return prefs.getBoolean(KEY_ACCURATE_MODE, false);
    }

    public synchronized void setAccurateMode(boolean accurate) {
        prefs.edit().putBoolean(KEY_ACCURATE_MODE, accurate).apply();
    }

    public synchronized int getThreadCount() {
        return loadAllInternal().size();
    }

    public synchronized List<HistoryEntry> listEntries(String manualFilter) {
        List<HistoryEntry> all = loadAllInternal();
        Collections.sort(all, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        String q = manualFilter == null ? "" : manualFilter.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            return all;
        }
        List<HistoryEntry> filtered = new ArrayList<>();
        for (HistoryEntry entry : all) {
            if (matchesQuery(entry, q)) {
                filtered.add(entry);
            }
        }
        return filtered;
    }

    public synchronized HistoryEntry getEntry(String id) {
        if (id == null || id.isEmpty()) return null;
        for (HistoryEntry entry : loadAllInternal()) {
            if (id.equals(entry.id)) {
                return entry;
            }
        }
        return null;
    }

    public synchronized HistoryEntry saveTurn(
            String threadId,
            String action,
            String searchQuery,
            String screenContext,
            String userMsg,
            String assistantMsg
    ) {
        long now = System.currentTimeMillis();
        List<HistoryEntry> all = loadAllInternal();
        HistoryEntry existing = null;
        List<HistoryEntry> rest = new ArrayList<>();

        for (HistoryEntry entry : all) {
            if (threadId != null && threadId.equals(entry.id)) {
                existing = entry;
            } else {
                rest.add(entry);
            }
        }

        List<ChatMessage> messages = new ArrayList<>();
        if (existing != null) {
            messages.addAll(existing.messages);
        }
        messages.add(new ChatMessage("user", safeStr(userMsg), now));
        messages.add(new ChatMessage("assistant", safeStr(assistantMsg), now));

        if (messages.size() > MAX_MESSAGES_PER_THREAD) {
            messages = new ArrayList<>(messages.subList(messages.size() - MAX_MESSAGES_PER_THREAD, messages.size()));
        }

        String finalId = existing != null ? existing.id : ("thr_" + now + "_" + (int) (Math.random() * 9000 + 1000));
        String finalQuery = existing != null ? existing.searchQuery : safeStr(searchQuery);
        String finalTitle = existing != null ? existing.title : summarizeTitle(finalQuery.isEmpty() ? userMsg : finalQuery, action);
        String resolvedScreen = safeStr(screenContext);
        if (resolvedScreen.isEmpty() && existing != null) {
            resolvedScreen = existing.screenContext;
        }
        if (resolvedScreen.length() > MAX_SCREEN_CONTEXT_CHARS) {
            resolvedScreen = resolvedScreen.substring(0, MAX_SCREEN_CONTEXT_CHARS);
        }

        HistoryEntry saved = new HistoryEntry(
                finalId,
                finalTitle,
                safeStr(action).isEmpty() ? "ask" : action,
                finalQuery,
                resolvedScreen,
                now,
                messages
        );

        List<HistoryEntry> updated = new ArrayList<>();
        updated.add(saved);
        updated.addAll(rest);
        Collections.sort(updated, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        if (updated.size() > MAX_THREADS) {
            updated = new ArrayList<>(updated.subList(0, MAX_THREADS));
        }

        persistAllInternal(updated);
        return saved;
    }

    public synchronized void deleteEntry(String id) {
        if (id == null || id.isEmpty()) return;
        List<HistoryEntry> all = loadAllInternal();
        List<HistoryEntry> remaining = new ArrayList<>();
        for (HistoryEntry entry : all) {
            if (!id.equals(entry.id)) {
                remaining.add(entry);
            }
        }
        persistAllInternal(remaining);
    }

    public synchronized void clearAll() {
        prefs.edit().remove(KEY_THREADS).apply();
    }

    private boolean matchesQuery(HistoryEntry entry, String q) {
        if (entry.title.toLowerCase(Locale.ROOT).contains(q)) return true;
        if (entry.searchQuery.toLowerCase(Locale.ROOT).contains(q)) return true;
        if (entry.action.toLowerCase(Locale.ROOT).contains(q)) return true;
        if (entry.screenContext.toLowerCase(Locale.ROOT).contains(q)) return true;
        for (ChatMessage msg : entry.messages) {
            if (msg.text.toLowerCase(Locale.ROOT).contains(q)) return true;
        }
        return false;
    }

    private String summarizeTitle(String raw, String action) {
        String clean = safeStr(raw).replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) {
            if ("scan".equals(action)) return "Scan Soal Halaman";
            if ("vision".equals(action)) return "Scan Gambar Halaman";
            if ("summarize".equals(action)) return "Ringkasan Layar";
            if ("translate_id".equals(action)) return "Terjemahan Indonesia";
            if ("translate_en".equals(action)) return "Terjemahan English";
            return "Percakapan AI";
        }
        return clean.length() > 46 ? clean.substring(0, 46) + "…" : clean;
    }

    private List<HistoryEntry> loadAllInternal() {
        List<HistoryEntry> result = new ArrayList<>();
        String raw = prefs.getString(KEY_THREADS, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                JSONArray msgArr = obj.optJSONArray("messages");
                List<ChatMessage> msgs = new ArrayList<>();
                if (msgArr != null) {
                    for (int j = 0; j < msgArr.length(); j++) {
                        JSONObject mo = msgArr.optJSONObject(j);
                        if (mo == null) continue;
                        msgs.add(new ChatMessage(
                                mo.optString("role", "user"),
                                mo.optString("text", ""),
                                mo.optLong("timestamp", 0L)
                        ));
                    }
                }
                result.add(new HistoryEntry(
                        obj.optString("id", ""),
                        obj.optString("title", "Percakapan"),
                        obj.optString("action", "ask"),
                        obj.optString("searchQuery", ""),
                        obj.optString("screenContext", ""),
                        obj.optLong("updatedAt", 0L),
                        msgs
                ));
            }
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
        return result;
    }

    private void persistAllInternal(List<HistoryEntry> entries) {
        try {
            JSONArray arr = new JSONArray();
            for (HistoryEntry entry : entries) {
                JSONObject obj = new JSONObject();
                obj.put("id", entry.id);
                obj.put("title", entry.title);
                obj.put("action", entry.action);
                obj.put("searchQuery", entry.searchQuery);
                obj.put("screenContext", entry.screenContext);
                obj.put("updatedAt", entry.updatedAt);
                JSONArray msgArr = new JSONArray();
                for (ChatMessage msg : entry.messages) {
                    JSONObject mo = new JSONObject();
                    mo.put("role", msg.role);
                    mo.put("text", msg.text);
                    mo.put("timestamp", msg.timestamp);
                    msgArr.put(mo);
                }
                obj.put("messages", msgArr);
                arr.put(obj);
            }
            prefs.edit().putString(KEY_THREADS, arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    private String safeStr(String s) {
        return s == null ? "" : s.trim();
    }
}
