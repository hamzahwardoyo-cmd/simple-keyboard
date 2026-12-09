package rkr.simplekeyboard.inputmethod.ai;

import android.content.*;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.*;
import android.provider.Settings;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AiStealthController {
    private static final String SECRET_TRIGGER = "..kodder";
    private static final Pattern TAG_NUM_PATTERN = Pattern.compile("\\[SOAL NOMOR (\\d{1,3})\\]");

    private final InputMethodService ime;
    private final View keyboardView;
    private final GeminiImeClient geminiClient;
    private final AiHistoryStore historyStore;
    private final LinearLayout rootContainer, drawer, bottomActionRow;
    private final LinearLayout historyPanel, historyListContainer;
    private final TextView promptPreview, usageStatusView, outputView, historySearchPreview, threadStatusView;
    private final Button insertBtn, copyBtn, reverifyBtn, historyToggleBtn, historySearchBtn, wipeHistoryBtn;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private final StringBuilder typedTriggerBuffer = new StringBuilder();
    private final StringBuilder aiPromptBuffer = new StringBuilder();
    private final StringBuilder aiOutputBuffer = new StringBuilder();
    private final StringBuilder historySearchBuffer = new StringBuilder();
    private final List<GeminiImeClient.ChatTurn> activeTurns = new ArrayList<>();

    private boolean isUnlocked = false, isRequestRunning = false;
    private boolean isHistoryOpen = false, isHistorySearchMode = false, wipeConfirmArmed = false;
    private String lastScannedScreenText = "";
    private String activeThreadId = null;
    private long lastShiftTapMs = 0L;

    public AiStealthController(InputMethodService ime, View keyboardView, String backendUrl) {
        this.ime = ime;
        this.keyboardView = keyboardView;
        this.geminiClient = new GeminiImeClient(backendUrl);
        this.historyStore = new AiHistoryStore(ime);
        Context ctx = ime;

        rootContainer = new LinearLayout(ctx);
        rootContainer.setOrientation(LinearLayout.VERTICAL);
        rootContainer.setGravity(Gravity.BOTTOM);
        rootContainer.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

        drawer = new LinearLayout(ctx);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackgroundColor(Color.parseColor("#111827"));
        int pad = dp(ctx, 8);
        drawer.setPadding(pad, pad, pad, pad);
        drawer.setVisibility(View.GONE);

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.TOP);

        promptPreview = new TextView(ctx);
        promptPreview.setHint("Ketik prompt di sini atau tekan Scan Soal...");
        promptPreview.setTextColor(Color.parseColor("#F8FAFC"));
        promptPreview.setHintTextColor(Color.parseColor("#94A3B8"));
        promptPreview.setBackgroundColor(Color.parseColor("#1E293B"));
        promptPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        promptPreview.setMinLines(1);
        promptPreview.setMaxLines(4);
        promptPreview.setVerticalScrollBarEnabled(true);
        promptPreview.setMovementMethod(new ScrollingMovementMethod());
        int inPad = dp(ctx, 6);
        promptPreview.setPadding(inPad, inPad, inPad, inPad);
        promptPreview.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));

        Button askBtn = makeSmallButton(ctx, "Send", "#2563EB");
        askBtn.setOnClickListener(v -> runNormalAction("ask"));

        Button hideBtn = makeSmallButton(ctx, "Hide", "#334155");
        hideBtn.setOnClickListener(v -> hideStealth(true));

        topRow.addView(promptPreview);
        topRow.addView(askBtn);
        topRow.addView(hideBtn);
        drawer.addView(topRow);

        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actionsRow = new LinearLayout(ctx);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setPadding(0, dp(ctx, 5), 0, dp(ctx, 3));

        Button scanBtn = makeSmallButton(ctx, "Scan Soal", "#059669");
        scanBtn.setOnClickListener(v -> scanScreenAndSolve());
        actionsRow.addView(scanBtn);

        historyToggleBtn = makeSmallButton(ctx, "Histori", "#0F766E");
        historyToggleBtn.setOnClickListener(v -> toggleHistoryPanel());
        actionsRow.addView(historyToggleBtn);

        Button newChatBtn = makeSmallButton(ctx, "Chat Baru", "#475569");
        newChatBtn.setOnClickListener(v -> startNewConversation());
        actionsRow.addView(newChatBtn);

        Button clearBtn = makeSmallButton(ctx, "Clear", "#7F1D1D");
        clearBtn.setOnClickListener(v -> clearStealthPrompt());
        actionsRow.addView(clearBtn);

        Button pasteBtn = makeSmallButton(ctx, "Paste", "#475569");
        pasteBtn.setOnClickListener(v -> pasteClipboardToPrompt());
        actionsRow.addView(pasteBtn);

        addActionButton(ctx, actionsRow, "Fix Grammar", "grammar");
        addActionButton(ctx, actionsRow, "Formal", "formal");
        addActionButton(ctx, actionsRow, "Casual", "casual");
        addActionButton(ctx, actionsRow, "Translate EN", "translate_en");
        addActionButton(ctx, actionsRow, "Smart Reply", "reply");
        scroll.addView(actionsRow);
        drawer.addView(scroll);

        // Separate, auto-hidden manual history panel
        historyPanel = new LinearLayout(ctx);
        historyPanel.setOrientation(LinearLayout.VERTICAL);
        historyPanel.setBackgroundColor(Color.parseColor("#0F172A"));
        int hPad = dp(ctx, 6);
        historyPanel.setPadding(hPad, hPad, hPad, hPad);
        historyPanel.setVisibility(View.GONE);

        LinearLayout searchBarRow = new LinearLayout(ctx);
        searchBarRow.setOrientation(LinearLayout.HORIZONTAL);
        searchBarRow.setGravity(Gravity.CENTER_VERTICAL);

        historySearchPreview = new TextView(ctx);
        historySearchPreview.setHint("Cari manual di histori (tekan Cari lalu ketik)...");
        historySearchPreview.setTextColor(Color.parseColor("#F8FAFC"));
        historySearchPreview.setHintTextColor(Color.parseColor("#94A3B8"));
        historySearchPreview.setBackgroundColor(Color.parseColor("#1E293B"));
        historySearchPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        historySearchPreview.setSingleLine(true);
        historySearchPreview.setPadding(inPad, inPad, inPad, inPad);
        historySearchPreview.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        historySearchPreview.setOnClickListener(v -> setHistorySearchMode(true));

        historySearchBtn = makeSmallButton(ctx, "Cari", "#2563EB");
        historySearchBtn.setOnClickListener(v -> setHistorySearchMode(!isHistorySearchMode));

        Button resetSearchBtn = makeSmallButton(ctx, "Reset", "#475569");
        resetSearchBtn.setOnClickListener(v -> {
            historySearchBuffer.setLength(0);
            setHistorySearchMode(false);
            refreshHistoryList();
        });

        wipeHistoryBtn = makeSmallButton(ctx, "Hapus Semua", "#7F1D1D");
        wipeHistoryBtn.setOnClickListener(v -> handleWipeAllHistory());

        searchBarRow.addView(historySearchPreview);
        searchBarRow.addView(historySearchBtn);
        searchBarRow.addView(resetSearchBtn);
        searchBarRow.addView(wipeHistoryBtn);
        historyPanel.addView(searchBarRow);

        ScrollView historyScroll = new ScrollView(ctx);
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(-1, dp(ctx, 140));
        hsLp.topMargin = dp(ctx, 5);
        historyScroll.setLayoutParams(hsLp);

        historyListContainer = new LinearLayout(ctx);
        historyListContainer.setOrientation(LinearLayout.VERTICAL);
        historyScroll.addView(historyListContainer);
        historyPanel.addView(historyScroll);
        drawer.addView(historyPanel);

        LinearLayout statusRow = new LinearLayout(ctx);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setPadding(0, dp(ctx, 2), 0, dp(ctx, 2));

        usageStatusView = new TextView(ctx);
        usageStatusView.setTextColor(Color.parseColor("#38BDF8"));
        usageStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        usageStatusView.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        usageStatusView.setText(geminiClient.getLastUsageStatus());

        threadStatusView = new TextView(ctx);
        threadStatusView.setTextColor(Color.parseColor("#94A3B8"));
        threadStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        threadStatusView.setText("Thread Baru");

        statusRow.addView(usageStatusView);
        statusRow.addView(threadStatusView);
        drawer.addView(statusRow);

        outputView = new TextView(ctx);
        outputView.setTextColor(Color.parseColor("#F8FAFC"));
        outputView.setBackgroundColor(Color.parseColor("#1E293B"));
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        outputView.setMaxLines(12);
        outputView.setMovementMethod(new ScrollingMovementMethod());
        int outPad = dp(ctx, 8);
        outputView.setPadding(outPad, outPad, outPad, outPad);
        outputView.setVisibility(View.GONE);
        drawer.addView(outputView);

        bottomActionRow = new LinearLayout(ctx);
        bottomActionRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomActionRow.setPadding(0, dp(ctx, 5), 0, 0);
        bottomActionRow.setVisibility(View.GONE);

        insertBtn = makeSmallButton(ctx, "Insert Jawaban", "#059669");
        insertBtn.setOnClickListener(v -> insertOutputToEditor());

        copyBtn = makeSmallButton(ctx, "Copy Jawaban", "#2563EB");
        copyBtn.setOnClickListener(v -> copyOutputToClipboard());

        reverifyBtn = makeSmallButton(ctx, "Cek Ulang", "#D97706");
        reverifyBtn.setOnClickListener(v -> manuallyReverifyAnswer());

        bottomActionRow.addView(insertBtn);
        bottomActionRow.addView(copyBtn);
        bottomActionRow.addView(reverifyBtn);
        drawer.addView(bottomActionRow);

        rootContainer.addView(drawer, new LinearLayout.LayoutParams(-1, -2));
        rootContainer.addView(keyboardView, new LinearLayout.LayoutParams(-1, -2));
    }

    private void startNewConversation() {
        geminiClient.cancelActiveRequest();
        isRequestRunning = false;
        activeThreadId = null;
        activeTurns.clear();
        clearStealthPrompt();
        threadStatusView.setText("Thread Baru");
    }

    private void clearStealthPrompt() {
        geminiClient.cancelActiveRequest();
        isRequestRunning = false;
        aiPromptBuffer.setLength(0);
        lastScannedScreenText = "";
        aiOutputBuffer.setLength(0);
        promptPreview.setText("");
        outputView.setText("");
        outputView.setVisibility(View.GONE);
        bottomActionRow.setVisibility(View.GONE);
    }

    private void updateUsageBanner() {
        usageStatusView.setText(geminiClient.getLastUsageStatus());
    }

    public View getRootView() { return rootContainer; }
    public int getDrawerHeight() { return drawer.getVisibility() == View.VISIBLE ? drawer.getHeight() : 0; }
    public boolean isUnlocked() { return isUnlocked; }

    public void unlock() {
        isUnlocked = true;
        isHistoryOpen = false;
        isHistorySearchMode = false;
        historyPanel.setVisibility(View.GONE);
        historyToggleBtn.setText("Histori");
        updateUsageBanner();
        drawer.setVisibility(View.VISIBLE);
        keyboardView.setVisibility(View.VISIBLE);
        rootContainer.requestLayout();
    }

    public void hideStealth(boolean wipeBuffers) {
        geminiClient.cancelActiveRequest();
        isRequestRunning = false;
        isUnlocked = false;
        isHistoryOpen = false;
        isHistorySearchMode = false;
        wipeConfirmArmed = false;
        historyPanel.setVisibility(View.GONE);
        historyToggleBtn.setText("Histori");
        drawer.setVisibility(View.GONE);
        keyboardView.setVisibility(View.VISIBLE);
        if (wipeBuffers) {
            activeThreadId = null;
            activeTurns.clear();
            threadStatusView.setText("Thread Baru");
            clearStealthPrompt();
        }
        rootContainer.requestLayout();
    }

    private void toggleHistoryPanel() {
        isHistoryOpen = !isHistoryOpen;
        if (isHistoryOpen) {
            historyPanel.setVisibility(View.VISIBLE);
            historyToggleBtn.setText("Tutup Histori");
            refreshHistoryList();
        } else {
            setHistorySearchMode(false);
            historyPanel.setVisibility(View.GONE);
            historyToggleBtn.setText("Histori");
        }
        rootContainer.requestLayout();
    }

    private void setHistorySearchMode(boolean enabled) {
        isHistorySearchMode = enabled;
        if (enabled) {
            historySearchBtn.setText("Ketik...");
            historySearchBtn.setBackgroundColor(Color.parseColor("#059669"));
            historySearchPreview.setText(historySearchBuffer.toString());
        } else {
            historySearchBtn.setText("Cari");
            historySearchBtn.setBackgroundColor(Color.parseColor("#2563EB"));
        }
    }

    private void handleWipeAllHistory() {
        if (!wipeConfirmArmed) {
            wipeConfirmArmed = true;
            wipeHistoryBtn.setText("Yakin Hapus?");
            uiHandler.postDelayed(() -> {
                wipeConfirmArmed = false;
                wipeHistoryBtn.setText("Hapus Semua");
            }, 2500);
            return;
        }
        wipeConfirmArmed = false;
        wipeHistoryBtn.setText("Hapus Semua");
        historyStore.clearAll();
        activeThreadId = null;
        activeTurns.clear();
        threadStatusView.setText("Thread Baru");
        refreshHistoryList();
    }

    private void refreshHistoryList() {
        Context ctx = ime;
        historyListContainer.removeAllViews();
        String query = historySearchBuffer.toString();
        historySearchPreview.setText(query);

        List<AiHistoryStore.HistoryEntry> entries = historyStore.listEntries(query);
        if (entries.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText(query.trim().isEmpty()
                    ? "Belum ada histori penelusuran atau percakapan."
                    : "Tidak ada histori cocok dengan \"" + query.trim() + "\".");
            empty.setTextColor(Color.parseColor("#94A3B8"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            empty.setPadding(dp(ctx, 4), dp(ctx, 8), dp(ctx, 4), dp(ctx, 8));
            historyListContainer.addView(empty);
            return;
        }

        for (AiHistoryStore.HistoryEntry entry : entries) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(Color.parseColor("#1E293B"));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
            rLp.bottomMargin = dp(ctx, 4);
            row.setLayoutParams(rLp);
            int rPad = dp(ctx, 6);
            row.setPadding(rPad, rPad, rPad, rPad);

            LinearLayout metaCol = new LinearLayout(ctx);
            metaCol.setOrientation(LinearLayout.VERTICAL);
            metaCol.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));

            TextView titleView = new TextView(ctx);
            titleView.setText(entry.title);
            titleView.setTextColor(Color.parseColor("#F8FAFC"));
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            titleView.setSingleLine(true);

            TextView subView = new TextView(ctx);
            String kindLabel = "scan".equals(entry.action) ? "Scan" : entry.action.toUpperCase(Locale.ROOT);
            subView.setText(kindLabel + " · " + entry.messages.size() + " pesan · " + entry.formattedTime());
            subView.setTextColor(Color.parseColor("#94A3B8"));
            subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            subView.setSingleLine(true);

            metaCol.addView(titleView);
            metaCol.addView(subView);

            Button openBtn = makeSmallButton(ctx, "Buka", "#2563EB");
            openBtn.setOnClickListener(v -> openHistoryEntry(entry));

            Button delBtn = makeSmallButton(ctx, "×", "#7F1D1D");
            delBtn.setOnClickListener(v -> {
                historyStore.deleteEntry(entry.id);
                if (entry.id.equals(activeThreadId)) {
                    activeThreadId = null;
                    activeTurns.clear();
                    threadStatusView.setText("Thread Baru");
                }
                refreshHistoryList();
            });

            row.addView(metaCol);
            row.addView(openBtn);
            row.addView(delBtn);
            historyListContainer.addView(row);
        }
    }

    private void openHistoryEntry(AiHistoryStore.HistoryEntry entry) {
        activeThreadId = entry.id;
        activeTurns.clear();
        for (AiHistoryStore.ChatMessage msg : entry.messages) {
            activeTurns.add(new GeminiImeClient.ChatTurn(msg.role, msg.text));
        }
        lastScannedScreenText = entry.screenContext != null ? entry.screenContext : "";

        StringBuilder display = new StringBuilder();
        for (int i = 0; i < entry.messages.size(); i++) {
            AiHistoryStore.ChatMessage m = entry.messages.get(i);
            if (i > 0) display.append("\n\n");
            display.append("user".equals(m.role) ? "Anda: " : "AI: ").append(m.text);
        }
        aiOutputBuffer.setLength(0);
        if (!entry.messages.isEmpty()) {
            aiOutputBuffer.append(entry.messages.get(entry.messages.size() - 1).text);
        }
        outputView.setVisibility(View.VISIBLE);
        outputView.setText(display.toString());
        bottomActionRow.setVisibility(aiOutputBuffer.length() > 0 ? View.VISIBLE : View.GONE);
        threadStatusView.setText("Lanjut Thread (" + entry.messages.size() + " pesan)");

        setHistorySearchMode(false);
        isHistoryOpen = false;
        historyPanel.setVisibility(View.GONE);
        historyToggleBtn.setText("Histori");
        rootContainer.requestLayout();
    }

    public boolean handleCodeInput(int codePoint) {
        if (codePoint == -1) {
            long now = System.currentTimeMillis();
            if (isUnlocked && now - lastShiftTapMs < 350) { hideStealth(true); lastShiftTapMs = 0L; return true; }
            lastShiftTapMs = now;
            return false;
        }
        if (isUnlocked) {
            if (isHistoryOpen && isHistorySearchMode) {
                if (codePoint == -5) {
                    if (historySearchBuffer.length() > 0) {
                        historySearchBuffer.deleteCharAt(historySearchBuffer.length() - 1);
                    }
                    refreshHistoryList();
                    return true;
                } else if (codePoint == 10) {
                    setHistorySearchMode(false);
                    refreshHistoryList();
                    return true;
                } else if (codePoint >= 32) {
                    historySearchBuffer.append((char) codePoint);
                    refreshHistoryList();
                    return true;
                }
                return false;
            }

            if (codePoint == -5) {
                if (aiPromptBuffer.length() > 0) aiPromptBuffer.deleteCharAt(aiPromptBuffer.length() - 1);
                syncPromptPreview();
                return true;
            } else if (codePoint == 10) {
                aiPromptBuffer.append('\n');
                syncPromptPreview();
                return true;
            } else if (codePoint >= 32) {
                aiPromptBuffer.append((char) codePoint);
                syncPromptPreview();
                return true;
            }
            return false;
        }
        if (codePoint >= 32) {
            typedTriggerBuffer.append((char) codePoint);
            if (typedTriggerBuffer.length() > 16) typedTriggerBuffer.delete(0, typedTriggerBuffer.length() - 16);
            if (typedTriggerBuffer.toString().endsWith(SECRET_TRIGGER)) {
                InputConnection ic = ime.getCurrentInputConnection();
                if (ic != null) ic.deleteSurroundingText(SECRET_TRIGGER.length() - 1, 0);
                typedTriggerBuffer.setLength(0);
                unlock();
                return true;
            }
        }
        return false;
    }

    private void syncPromptPreview() {
        promptPreview.setText(aiPromptBuffer.toString());
        promptPreview.post(() -> {
            if (promptPreview.getLayout() != null) {
                int scrollAmount = promptPreview.getLayout().getLineTop(promptPreview.getLineCount()) - promptPreview.getHeight();
                promptPreview.scrollTo(0, Math.max(scrollAmount, 0));
            }
        });
    }

    private void pasteClipboardToPrompt() {
        ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence pasted = cm.getPrimaryClip().getItemAt(0).coerceToText(ime);
            if (pasted != null && pasted.length() > 0) {
                if (isHistoryOpen && isHistorySearchMode) {
                    historySearchBuffer.append(pasted.toString().trim());
                    refreshHistoryList();
                    return;
                }
                if (aiPromptBuffer.length() > 0) aiPromptBuffer.append('\n');
                aiPromptBuffer.append(pasted.toString().trim());
                syncPromptPreview();
                return;
            }
        }
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Clipboard kosong.");
    }

    private void insertOutputToEditor() {
        if (aiOutputBuffer.length() == 0) return;
        String textToInsert = aiOutputBuffer.toString();
        InputConnection ic = ime.getCurrentInputConnection();
        if (ic != null) {
            ic.beginBatchEdit();
            ic.commitText(textToInsert, 1);
            ic.endBatchEdit();
            insertBtn.setText("Tersisip!");
            uiHandler.postDelayed(() -> insertBtn.setText("Insert Jawaban"), 1200);
        } else {
            ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("AI Answer", textToInsert));
            }
            usageStatusView.setText("Kolom ketik tidak aktif · Disalin ke clipboard");
        }
    }

    private void copyOutputToClipboard() {
        if (aiOutputBuffer.length() == 0) return;
        ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("AI Answer", aiOutputBuffer.toString()));
            copyBtn.setText("Tersalin!");
            uiHandler.postDelayed(() -> copyBtn.setText("Copy Jawaban"), 1200);
        }
    }

    private String cleanCapturedScreenText(String raw) {
        if (raw == null) return "";
        String[] lines = raw.split("\\r?\\n");
        StringBuilder sb = new StringBuilder();
        java.util.Set<String> seenNonStructured = new java.util.HashSet<>();
        String prevLine = "";
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.equals(prevLine)) continue;
            String lower = t.toLowerCase(Locale.ROOT);
            if (lower.equals("wajib diisi") || lower.equals("opsional")
                    || lower.equals("hapus pilihan") || lower.equals("clear selection")
                    || lower.equals("submit") || lower.equals("berikutnya")
                    || lower.equals("selanjutnya") || lower.equals("kembali")
                    || lower.equals("next") || lower.equals("back")
                    || lower.equals("lihat skor")
                    || lower.matches("^\\d+\\s*poin$")
                    || lower.matches("^(?:halaman|page)\\s+\\d+\\s+(?:dari|of)\\s+\\d+$")) {
                continue;
            }
            boolean isStructured = t.startsWith("[SOAL NOMOR ")
                    || t.startsWith("[TIPE:")
                    || t.startsWith("[OPSI]")
                    || lower.equals("benar")
                    || lower.equals("salah")
                    || lower.equals("true")
                    || lower.equals("false")
                    || t.matches("^[A-Ea-e][.)]\\s+.*")
                    || t.matches("^\\d{1,3}[.):\\-]\\s+.*");
            if (!isStructured) {
                if (seenNonStructured.contains(lower)) continue;
                seenNonStructured.add(lower);
            }
            prevLine = t;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
        }
        return sb.toString().trim();
    }

    private void scanScreenAndSolve() {
        if (isRequestRunning) return;
        if (!ScreenReaderService.isConnected()) {
            outputView.setVisibility(View.VISIBLE);
            outputView.setText("Aktifkan 'Simple Keyboard Screen Scanner' di Pengaturan > Aksesibilitas HP dulu.");
            try { Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS); i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); ime.startActivity(i); } catch (Exception ignored) {}
            return;
        }

        String screenText = cleanCapturedScreenText(ScreenReaderService.captureScreenText());
        if (screenText.isEmpty()) {
            outputView.setVisibility(View.VISIBLE);
            outputView.setText("Tidak ada teks/gambar soal yang terbaca di halaman ini.");
            return;
        }
        activeThreadId = null;
        activeTurns.clear();
        lastScannedScreenText = screenText;
        startProgressiveVerifiedSolve(screenText, "[Scan 1 Halaman Penuh]", false);
    }

    private void manuallyReverifyAnswer() {
        if (isRequestRunning) return;
        String contextSource = !lastScannedScreenText.isEmpty() ? lastScannedScreenText : aiPromptBuffer.toString();
        if (contextSource.isEmpty()) return;
        startProgressiveVerifiedSolve(contextSource, "[Cek Ulang]", true);
    }

    private List<String> extractDetectedQuestionNumbers(String text) {
        List<String> nums = new ArrayList<>();
        Matcher m = TAG_NUM_PATTERN.matcher(text);
        while (m.find()) {
            String n = m.group(1);
            if (!nums.contains(n)) nums.add(n);
        }
        return nums;
    }

    private boolean isNextNumber(String current, String next) {
        try {
            return Integer.parseInt(next) == Integer.parseInt(current) + 1;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private String classifyBlockFormat(String blockText) {
        String upper = blockText.toUpperCase(Locale.ROOT);
        String lower = blockText.toLowerCase(Locale.ROOT);
        if (upper.contains("[TIPE: KOTAK CENTANG / PGK]")
                || lower.contains("pilih dua") || lower.contains("lebih dari satu")
                || lower.contains("kotak centang") || lower.contains("pilihan ganda kompleks")) {
            return "PGK";
        }
        if (upper.contains("[TIPE: MENJODOHKAN")
                || lower.contains("jodohkan") || lower.contains("pasangkan")
                || lower.contains("cocokkan") || lower.contains("tarik garis")
                || (lower.contains("1)") && lower.contains("2)"))) {
            return "MENJODOHKAN";
        }
        if (upper.contains("[TIPE: PARAGRAF / ISIAN-URAIAN]")
                || lower.contains("uraikan") || lower.contains("jelaskan")
                || lower.contains("mengapa") || lower.contains("bagaimana")
                || lower.contains("analisis")) {
            return "URAIAN";
        }
        if (upper.contains("[TIPE: JAWABAN SINGKAT / ISIAN]")
                || lower.contains("____") || lower.contains("isi titik") || lower.contains("isian singkat")) {
            return "ISIAN";
        }
        if (upper.contains("[TIPE: BULAT / PG-BENAR-SALAH]")
                || Pattern.compile("\\b[A-E]\\.\\s+").matcher(blockText).find()
                || (lower.contains("benar") && lower.contains("salah"))) {
            return "PG";
        }
        return "ISIAN";
    }

    private static class QuestionMeta {
        final String number;
        final String format;
        final List<String> optLetters = new ArrayList<>();
        final List<String> optTexts = new ArrayList<>();
        final List<String> pool = new ArrayList<>();

        QuestionMeta(String number, String format) {
            this.number = number;
            this.format = format;
        }
    }

    private List<QuestionMeta> parseQuestionMetas(String screenText) {
        String[] lines = screenText.split("\\r?\\n");
        List<QuestionMeta> metas = new ArrayList<>();
        String currentNum = "";
        List<String> blockLines = new ArrayList<>();
        Pattern header = Pattern.compile("^(?:\\[SOAL NOMOR (\\d{1,3})\\]\\s*)?(?:soal\\s*|no\\.?\\s*)?(\\d{1,3})\\s*\\.\\s+.*$", Pattern.CASE_INSENSITIVE);

        for (String line : lines) {
            Matcher m = header.matcher(line);
            if (m.matches()) {
                String cand = m.group(1) != null ? m.group(1) : m.group(2);
                if (m.group(1) != null || currentNum.isEmpty() || isNextNumber(currentNum, cand)) {
                    if (!currentNum.isEmpty()) {
                        metas.add(buildQuestionMeta(currentNum, blockLines));
                    }
                    currentNum = cand;
                    blockLines.clear();
                    blockLines.add(line);
                    continue;
                }
            }
            if (!currentNum.isEmpty()) {
                blockLines.add(line);
            }
        }
        if (!currentNum.isEmpty()) {
            metas.add(buildQuestionMeta(currentNum, blockLines));
        }
        return metas;
    }

    private QuestionMeta buildQuestionMeta(String num, List<String> blockLines) {
        StringBuilder sb = new StringBuilder();
        for (String l : blockLines) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(l);
        }
        String fmt = classifyBlockFormat(sb.toString());
        QuestionMeta meta = new QuestionMeta(num, fmt);

        Pattern poolPattern = Pattern.compile("^(?:opsi|pilihan)\\s*[:\\-]\\s*(.+)$", Pattern.CASE_INSENSITIVE);
        Pattern optPattern = Pattern.compile("^([A-Fa-f])[.)]\\s+(.+)$");

        for (int i = 1; i < blockLines.size(); i++) {
            String t = blockLines.get(i).trim();
            if (t.isEmpty() || t.startsWith("[TIPE:") || t.startsWith("[SOAL NOMOR ")) continue;
            Matcher pm = poolPattern.matcher(t);
            if (pm.matches()) {
                for (String item : pm.group(1).split("[|;,]")) {
                    String c = item.trim();
                    if (!c.isEmpty() && !meta.pool.contains(c)) meta.pool.add(c);
                }
                continue;
            }
            Matcher om = optPattern.matcher(t);
            if (om.matches()) {
                meta.optLetters.add(om.group(1).toUpperCase(Locale.ROOT));
                meta.optTexts.add(om.group(2).trim());
            }
        }

        if (meta.optLetters.isEmpty() && ("PG".equals(fmt) || "PGK".equals(fmt))) {
            String[] letters = new String[]{"A", "B", "C", "D", "E", "F"};
            for (int i = 1; i < blockLines.size() && meta.optLetters.size() < letters.length; i++) {
                String t = blockLines.get(i).trim();
                if (t.isEmpty() || t.startsWith("[TIPE:") || t.startsWith("[SOAL NOMOR ")
                        || t.startsWith("[Gambar") || t.startsWith("[Keterangan")
                        || poolPattern.matcher(t).matches()) continue;
                if (t.startsWith("[OPSI]")) t = t.substring(6).trim();
                else if (t.matches("^[•\\-*]\\s+.*")) t = t.replaceFirst("^[•\\-*]\\s+", "").trim();
                if (!t.isEmpty()) {
                    meta.optLetters.add(letters[meta.optLetters.size()]);
                    meta.optTexts.add(t);
                }
            }
        }
        return meta;
    }

    private String formatQuestionMap(List<QuestionMeta> metas) {
        List<String> parts = new ArrayList<>();
        for (QuestionMeta m : metas) parts.add(m.number + " -> " + m.format);
        return String.join(", ", parts);
    }

    private String buildAvailableOptionsLock(List<QuestionMeta> metas) {
        StringBuilder sb = new StringBuilder();
        for (QuestionMeta m : metas) {
            if (!m.optLetters.isEmpty()) {
                sb.append("- Soal ").append(m.number).append(" [").append(m.format).append("]: ");
                for (int i = 0; i < m.optLetters.size(); i++) {
                    if (i > 0) sb.append(" | ");
                    sb.append(m.optLetters.get(i)).append(". ").append(m.optTexts.get(i));
                }
                sb.append('\n');
            } else if (!m.pool.isEmpty()) {
                sb.append("- Soal ").append(m.number).append(" [").append(m.format).append("]: Opsi pasangan=[")
                  .append(String.join(" | ", m.pool)).append("]\n");
            }
        }
        if (sb.length() == 0) return "";
        return "DAFTAR OPSI TERSEDIA (WAJIB pilih HANYA dari opsi di bawah ini, huruf dan teks harus cocok persis):\n"
                + sb.toString();
    }

    private String normalizeMatchText(String s) {
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .replaceFirst("^[•\\-*]\\s+", "")
                .replaceAll("[.,;:!?]+$", "")
                .trim();
    }

    private int matchOptionIdxByText(String rawText, QuestionMeta meta) {
        String needle = normalizeMatchText(rawText);
        if (needle.isEmpty() || meta.optTexts.isEmpty()) return -1;
        for (int i = 0; i < meta.optTexts.size(); i++) {
            if (normalizeMatchText(meta.optTexts.get(i)).equals(needle)) return i;
        }
        if (needle.length() >= 3) {
            int matchIdx = -1;
            int hits = 0;
            for (int i = 0; i < meta.optTexts.size(); i++) {
                String cand = normalizeMatchText(meta.optTexts.get(i));
                if (cand.contains(needle) || needle.contains(cand)) {
                    matchIdx = i;
                    hits++;
                }
            }
            if (hits == 1) return matchIdx;
        }
        return -1;
    }

    private int findLetterIdx(String letter, QuestionMeta meta) {
        String target = letter.toUpperCase(Locale.ROOT);
        for (int i = 0; i < meta.optLetters.size(); i++) {
            if (meta.optLetters.get(i).equals(target)) return i;
        }
        return -1;
    }

    private String snapPoolValue(String rawTarget, List<String> pool) {
        String trimmed = rawTarget.trim();
        String needle = normalizeMatchText(trimmed);
        if (needle.isEmpty() || pool.isEmpty()) return trimmed;
        for (String p : pool) {
            if (normalizeMatchText(p).equals(needle)) return p;
        }
        if (needle.length() >= 2) {
            String best = null;
            int hits = 0;
            for (String p : pool) {
                String cand = normalizeMatchText(p);
                if (cand.contains(needle) || needle.contains(cand)) {
                    best = p;
                    hits++;
                }
            }
            if (hits == 1 && best != null) return best;
        }
        return trimmed;
    }

    private String reconcileAnswersWithOptions(String answerText, List<QuestionMeta> metas) {
        if (answerText == null || answerText.trim().isEmpty() || metas.isEmpty()) return answerText;
        java.util.Map<String, QuestionMeta> byNum = new java.util.HashMap<>();
        for (QuestionMeta m : metas) byNum.put(m.number, m);

        String[] lines = answerText.split("\\r?\\n");
        int splitIdx = lines.length;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().toLowerCase(Locale.ROOT).startsWith("penjelasan")) {
                splitIdx = i;
                break;
            }
        }

        Pattern primaryRe = Pattern.compile("^(\\d{1,3})(?:\\s*[.):\\-]\\s*(.*)|([A-Fa-f](?:\\s*[.)]\\s*.*)?))$");
        Pattern stripNumRe = Pattern.compile("^\\d{1,3}\\s*[.):\\-]?\\s*");
        Pattern letterAndTextRe = Pattern.compile("^([A-Fa-f])\\s*[.)\\-:]\\s*(.+)$");
        Pattern singleLetterRe = Pattern.compile("^([A-Fa-f])$");
        Pattern arrowTargetRe = Pattern.compile("(->\\s*)([^|\\n]+?)(\\s*(?=\\||$))");

        List<String> outLines = new ArrayList<>();
        int i = 0;
        while (i < splitIdx) {
            String t = lines[i].trim();
            if (t.isEmpty()) {
                outLines.add("");
                i++;
                continue;
            }
            Matcher pm = primaryRe.matcher(t);
            if (!pm.matches() || !byNum.containsKey(pm.group(1))) {
                outLines.add(t);
                i++;
                continue;
            }

            QuestionMeta meta = byNum.get(pm.group(1));
            List<String> seg = new ArrayList<>();
            seg.add(t);
            i++;
            while (i < splitIdx && lines[i].trim().startsWith("-")) {
                seg.add(lines[i].trim());
                i++;
            }

            if ("PG".equals(meta.format) && !meta.optLetters.isEmpty()) {
                String body = stripNumRe.matcher(seg.get(0)).replaceFirst("").trim();
                int idx = -1;
                Matcher lt = letterAndTextRe.matcher(body);
                Matcher sl = singleLetterRe.matcher(body);
                if (lt.matches()) {
                    idx = matchOptionIdxByText(lt.group(2), meta);
                    if (idx < 0) idx = findLetterIdx(lt.group(1), meta);
                } else if (sl.matches()) {
                    idx = findLetterIdx(sl.group(1), meta);
                } else {
                    idx = matchOptionIdxByText(body, meta);
                }
                if (idx >= 0) {
                    outLines.add(meta.number + ". " + meta.optLetters.get(idx) + ". " + meta.optTexts.get(idx));
                    continue;
                }
            } else if ("PGK".equals(meta.format) && !meta.optLetters.isEmpty()) {
                List<String> rawTokens = new ArrayList<>();
                String firstBody = stripNumRe.matcher(seg.get(0)).replaceFirst("").trim();
                for (String part : firstBody.split("[|,;]")) {
                    if (!part.trim().isEmpty()) rawTokens.add(part.trim());
                }
                for (int s = 1; s < seg.size(); s++) {
                    String sub = seg.get(s).replaceFirst("^-+\\s*", "").trim();
                    if (!sub.isEmpty()) rawTokens.add(sub);
                }
                List<String> chosenLetters = new ArrayList<>();
                for (String tok : rawTokens) {
                    int idx = -1;
                    Matcher lt = letterAndTextRe.matcher(tok);
                    Matcher sl = singleLetterRe.matcher(tok);
                    if (lt.matches()) {
                        idx = matchOptionIdxByText(lt.group(2), meta);
                        if (idx < 0) idx = findLetterIdx(lt.group(1), meta);
                    } else if (sl.matches()) {
                        idx = findLetterIdx(sl.group(1), meta);
                    } else {
                        idx = matchOptionIdxByText(tok, meta);
                    }
                    if (idx >= 0) {
                        String l = meta.optLetters.get(idx);
                        if (!chosenLetters.contains(l)) chosenLetters.add(l);
                    }
                }
                if (!chosenLetters.isEmpty()) {
                    outLines.add(meta.number + chosenLetters.get(0));
                    for (int c = 1; c < chosenLetters.size(); c++) {
                        outLines.add("-" + chosenLetters.get(c));
                    }
                    continue;
                }
            } else if ("MENJODOHKAN".equals(meta.format) && !meta.pool.isEmpty()) {
                Matcher am = arrowTargetRe.matcher(seg.get(0));
                StringBuffer replaced = new StringBuffer();
                while (am.find()) {
                    String rep = am.group(1) + snapPoolValue(am.group(2), meta.pool) + am.group(3);
                    am.appendReplacement(replaced, Matcher.quoteReplacement(rep));
                }
                am.appendTail(replaced);
                outLines.add(replaced.toString());
                continue;
            }

            outLines.addAll(seg);
        }

        for (int t = splitIdx; t < lines.length; t++) {
            outLines.add(lines[t]);
        }
        return String.join("\n", outLines);
    }

    private String buildExamFormatRules(List<String> detectedNums, String formatMap, String optionLock) {
        String numberLockRule;
        if (!formatMap.isEmpty()) {
            numberLockRule = "- PETA FORMAT SOAL TERDETEKSI: " + formatMap + ". Wajib jawab SEMUA nomor tersebut secara berurutan!\n";
        } else if (!detectedNums.isEmpty()) {
            numberLockRule = "- NOMOR SOAL DI HALAMAN INI: " + String.join(", ", detectedNums) + ". Jawab SEMUA nomor soal tersebut secara berurutan!\n";
        } else {
            numberLockRule = "- WAJIB gunakan nomor soal asli yang tertulis di depan setiap soal.\n";
        }
        return numberLockRule
                + (!optionLock.isEmpty() ? optionLock : "")
                + "- Baca seluruh teks cerita/wacana dan semua soal dari atas sampai bawah halaman dengan teliti.\n"
                + "- STRUKTUR OUTPUT WAJIB:\n"
                + "  Bagian 1 (PALING ATAS): Tulis semua JAWABAN FINAL langsung sesuai format soal tanpa kalimat pembuka.\n"
                + "  Bagian 2 (DI BAWAHNYA): Setelah seluruh jawaban selesai, buat 1 baris kosong lalu tulis judul Penjelasan: dan berikan penjelasan singkat per nomor.\n"
                + "- DILARANG memakai LaTeX ($...$, \\frac, \\times) atau Markdown (**, ##, backtick). Tulis rumus matematika dengan teks biasa (x, /, +, -, =, √, ^).\n"
                + "- Petakan setiap soal ke 1 dari 5 format jawaban wajib berikut:\n"
                + "  1. [PG] Pilihan Ganda / Benar-Salah -> Nomor. Huruf. Teks jawaban persis (contoh: 4. C. Yaumul Hisab)\n"
                + "  2. [PGK] Pilihan Ganda Kompleks / Kotak Centang -> Format bertingkat:\n"
                + "     1A\n"
                + "     -D\n"
                + "  3. [MENJODOHKAN] -> Nomor. 1) Premis A -> Pasangan X | 2) Premis B -> Pasangan Y (persis dari Opsi pasangan)\n"
                + "  4. [ISIAN] Isian Singkat -> Nomor. Jawaban singkat tepat\n"
                + "  5. [URAIAN] Essay / Uraian -> Nomor. Jawaban uraian inti yang padat dan jelas\n";
    }

    private void startProgressiveVerifiedSolve(String rawScreenText, String statusLabel, boolean isCrossVerify) {
        isRequestRunning = true;
        final String previousDraft = aiOutputBuffer.toString();
        aiOutputBuffer.setLength(0);
        if (aiPromptBuffer.length() == 0) {
            promptPreview.setHint(statusLabel);
        }

        String trimmedScreen = rawScreenText.length() > 19000 ? rawScreenText.substring(0, 19000) : rawScreenText;
        List<String> detectedNums = extractDetectedQuestionNumbers(trimmedScreen);
        final List<QuestionMeta> detectedMetas = parseQuestionMetas(trimmedScreen);
        String formatMap = formatQuestionMap(detectedMetas);
        String optionLock = buildAvailableOptionsLock(detectedMetas);

        outputView.setVisibility(View.VISIBLE);
        outputView.setText(isCrossVerify
                ? "Memeriksa ulang jawaban..."
                : (detectedNums.isEmpty()
                    ? "Memindai 1 halaman penuh..."
                    : "Memindai " + detectedNums.size() + " soal (" + String.join(", ", detectedNums) + ")..."));
        bottomActionRow.setVisibility(View.GONE);

        String extraNote = aiPromptBuffer.length() > 0 ? ("\nKeterangan Tambahan:\n" + aiPromptBuffer.toString() + "\n") : "";
        String formatRules = buildExamFormatRules(detectedNums, formatMap, optionLock);
        String fullPrompt = "Jawab SEMUA soal pada halaman berikut dalam Bahasa Indonesia dengan akurasi 100%.\n"
                + "Letakkan JAWABAN FINAL di bagian paling atas, baru setelah itu tulis Penjelasan: di bawahnya.\n\n"
                + formatRules + extraNote + "\n"
                + "Data Halaman Lengkap:\n" + trimmedScreen;

        GeminiImeClient.StreamCallback cb = new GeminiImeClient.StreamCallback() {
            @Override public void onToken(String chunk) {
                if (aiOutputBuffer.length() == 0) {
                    outputView.setText("");
                }
                aiOutputBuffer.append(chunk);
                outputView.setText(GeminiImeClient.cleanReadableOutput(aiOutputBuffer.toString()));
            }
            @Override public void onComplete(String fullText) {
                isRequestRunning = false;
                updateUsageBanner();
                String aligned = alignAnswerNumbersWithQuestions(cleanAiAnswer(fullText), detectedNums);
                String finalAnswer = reconcileAnswersWithOptions(aligned, detectedMetas);
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(finalAnswer);
                if (finalAnswer.isEmpty()) {
                    outputView.setText("Gagal mendapatkan jawaban dari AI.");
                    return;
                }
                outputView.setText(finalAnswer);
                bottomActionRow.setVisibility(View.VISIBLE);

                String userSummary = isCrossVerify
                        ? "[Cek Ulang]"
                        : (aiPromptBuffer.length() > 0 ? aiPromptBuffer.toString().trim() : "[Scan Soal: " + (detectedNums.isEmpty() ? "1 Halaman" : String.join(", ", detectedNums)) + "]");
                saveTurnToHistory(isCrossVerify ? "reverify" : "scan", userSummary, trimmedScreen, userSummary, finalAnswer);
            }
            @Override public void onError(String msg) {
                isRequestRunning = false;
                updateUsageBanner();
                outputView.setText("Error: " + msg);
            }
        };

        if (isCrossVerify && !previousDraft.isEmpty()) {
            geminiClient.reverifyAnswer(trimmedScreen, previousDraft, formatRules, cb);
        } else {
            geminiClient.solveWithProgressiveVerification(fullPrompt, formatRules, cb);
        }
    }

    private void saveTurnToHistory(String action, String searchQuery, String screenContext, String userMsg, String assistantMsg) {
        AiHistoryStore.HistoryEntry saved = historyStore.saveTurn(
                activeThreadId,
                action,
                searchQuery,
                screenContext,
                userMsg,
                assistantMsg
        );
        activeThreadId = saved.id;
        activeTurns.clear();
        for (AiHistoryStore.ChatMessage msg : saved.messages) {
            activeTurns.add(new GeminiImeClient.ChatTurn(msg.role, msg.text));
        }
        threadStatusView.setText("Thread (" + saved.messages.size() + " pesan)");
        if (isHistoryOpen) {
            refreshHistoryList();
        }
    }

    private String alignAnswerNumbersWithQuestions(String answerText, List<String> expectedNums) {
        if (answerText == null || answerText.isEmpty() || expectedNums == null || expectedNums.isEmpty()) {
            return answerText;
        }
        String[] lines = answerText.split("\\r?\\n");
        List<Integer> primaryAnswerLines = new ArrayList<>();
        Pattern primaryLinePattern = Pattern.compile("^(\\d{1,3})(?:\\s*[.):\\-]\\s*(.*)|([A-Za-z].*))$");

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.toLowerCase().startsWith("penjelasan")) {
                break;
            }
            if (trimmed.startsWith("-")) continue;
            if (primaryLinePattern.matcher(trimmed).matches()) {
                primaryAnswerLines.add(i);
            }
        }

        if (primaryAnswerLines.size() == expectedNums.size()) {
            for (int k = 0; k < primaryAnswerLines.size(); k++) {
                int lineIdx = primaryAnswerLines.get(k);
                String trimmed = lines[lineIdx].trim();
                Matcher m = primaryLinePattern.matcher(trimmed);
                if (m.matches()) {
                    if (m.group(2) != null) {
                        lines[lineIdx] = expectedNums.get(k) + ". " + m.group(2);
                    } else if (m.group(3) != null) {
                        lines[lineIdx] = expectedNums.get(k) + m.group(3);
                    }
                }
            }
            StringBuilder rebuilt = new StringBuilder();
            for (String l : lines) {
                if (rebuilt.length() > 0) rebuilt.append("\n");
                rebuilt.append(l);
            }
            return rebuilt.toString();
        }
        return answerText;
    }

    private String cleanAiAnswer(String rawResponse) {
        if (rawResponse == null) return "";
        String cleaned = GeminiImeClient.cleanReadableOutput(rawResponse);
        StringBuilder sb = new StringBuilder();
        for (String line : cleaned.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
                    sb.append('\n');
                }
                continue;
            }
            String lower = t.toLowerCase();
            if (lower.startsWith("berikut ")
                    || lower.startsWith("jawaban yang benar")
                    || lower.startsWith("tentu")
                    || lower.startsWith("jawaban final:")
                    || lower.startsWith("we need ")
                    || lower.startsWith("(note:")
                    || lower.startsWith("note:")
                    || lower.startsWith("let's ")
                    || lower.startsWith("i will ")) {
                continue;
            }
            if (sb.length() > 0) sb.append("\n");
            sb.append(t);
        }
        return sb.length() > 0 ? sb.toString().trim() : cleaned;
    }

    private void runNormalAction(String action) {
        if (isRequestRunning) return;
        String editorText = readHostEditorText();
        String combinedPrompt = aiPromptBuffer.toString().trim();

        if ("ask".equals(action) && combinedPrompt.isEmpty() && !lastScannedScreenText.isEmpty() && activeTurns.isEmpty()) {
            startProgressiveVerifiedSolve(lastScannedScreenText, "[Scan Layar]", false);
            return;
        }
        if (combinedPrompt.isEmpty() && editorText.isEmpty()) {
            outputView.setVisibility(View.VISIBLE);
            outputView.setText("Ketik prompt terlebih dahulu.");
            return;
        }

        aiOutputBuffer.setLength(0);
        isRequestRunning = true;
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Mencari jawaban...");
        bottomActionRow.setVisibility(View.GONE);

        final String userLabel = !combinedPrompt.isEmpty() ? combinedPrompt : editorText;
        geminiClient.streamConversation(activeTurns, lastScannedScreenText, combinedPrompt, editorText, action, new GeminiImeClient.StreamCallback() {
            @Override public void onToken(String chunk) {
                if ("Mencari jawaban...".equals(outputView.getText().toString())) outputView.setText("");
                aiOutputBuffer.append(chunk);
                outputView.setText(aiOutputBuffer.toString());
            }
            @Override public void onComplete(String fullText) {
                isRequestRunning = false;
                updateUsageBanner();
                String finalOut = GeminiImeClient.cleanReadableOutput(fullText);
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(finalOut);
                outputView.setText(finalOut);
                bottomActionRow.setVisibility(finalOut.isEmpty() ? View.GONE : View.VISIBLE);
                if (!finalOut.isEmpty()) {
                    aiPromptBuffer.setLength(0);
                    syncPromptPreview();
                    saveTurnToHistory(action, userLabel, lastScannedScreenText, userLabel, finalOut);
                }
            }
            @Override public void onError(String msg) {
                isRequestRunning = false;
                updateUsageBanner();
                outputView.setText("Error: " + msg);
            }
        });
    }

    private String readHostEditorText() {
        InputConnection ic = ime.getCurrentInputConnection();
        if (ic == null) return "";
        ExtractedText et = ic.getExtractedText(new ExtractedTextRequest(), 0);
        return et != null && et.text != null ? et.text.toString() : "";
    }

    private void addActionButton(Context ctx, LinearLayout parent, String label, String action) {
        Button btn = makeSmallButton(ctx, label, "#1E293B");
        btn.setOnClickListener(v -> runNormalAction(action));
        parent.addView(btn);
    }

    private Button makeSmallButton(Context ctx, String label, String hexBg) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(ctx, 32));
        lp.setMarginStart(dp(ctx, 5));
        b.setLayoutParams(lp);
        int hp = dp(ctx, 9);
        b.setPadding(hp, 0, hp, 0);
        return b;
    }

    private int dp(Context ctx, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics());
    }
}
