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
        String prevLine = "";
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.equals(prevLine)) continue;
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

    private String buildExamFormatRules(List<String> detectedNums) {
        String numberLockRule = detectedNums.isEmpty()
                ? "- WAJIB gunakan nomor soal asli yang tertulis di depan setiap soal.\n"
                : "- NOMOR SOAL DI HALAMAN INI: " + String.join(", ", detectedNums) + ". Jawab SEMUA nomor soal tersebut secara berurutan!\n";
        return numberLockRule
                + "- Baca seluruh teks cerita/wacana dan semua soal dari atas sampai bawah halaman dengan teliti.\n"
                + "- STRUKTUR OUTPUT WAJIB:\n"
                + "  Bagian 1 (PALING ATAS): Tulis semua JAWABAN FINAL langsung sesuai format soal tanpa kalimat pembuka.\n"
                + "  Bagian 2 (DI BAWAHNYA): Setelah seluruh jawaban selesai, buat 1 baris kosong lalu tulis judul Penjelasan: dan berikan penjelasan singkat per nomor.\n"
                + "- DILARANG memakai LaTeX ($...$, \\frac, \\times) atau Markdown (**, ##, backtick). Tulis rumus matematika dengan teks biasa (x, /, +, -, =, √, ^).\n"
                + "- Petakan setiap soal ke 1 dari 5 format jawaban wajib berikut:\n"
                + "  1. [PILIHAN GANDA / BENAR-SALAH] -> Nomor. Huruf. Teks jawaban (contoh: 4. C. Yaumul Hisab atau 11. Benar)\n"
                + "  2. [PILIHAN GANDA KOMPLEKS / KOTAK CENTANG] -> Format bertingkat:\n"
                + "     1A\n"
                + "     -D\n"
                + "     (jika tanpa huruf opsi: 6. Pernyataan 1 lalu baris bawahnya -Pernyataan 3)\n"
                + "  3. [MENJODOHKAN] -> Nomor. 1) Premis A -> Pasangan X | 2) Premis B -> Pasangan Y\n"
                + "  4. [ISIAN SINGKAT] -> Nomor. Jawaban singkat tepat\n"
                + "  5. [ESSAY / URAIAN] -> Nomor. Jawaban uraian inti yang padat dan jelas\n";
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

        outputView.setVisibility(View.VISIBLE);
        outputView.setText(isCrossVerify
                ? "Memeriksa ulang jawaban..."
                : (detectedNums.isEmpty()
                    ? "Memindai 1 halaman penuh..."
                    : "Memindai " + detectedNums.size() + " soal (" + String.join(", ", detectedNums) + ")..."));
        bottomActionRow.setVisibility(View.GONE);

        String extraNote = aiPromptBuffer.length() > 0 ? ("\nKeterangan Tambahan:\n" + aiPromptBuffer.toString() + "\n") : "";
        String formatRules = buildExamFormatRules(detectedNums);
        String fullPrompt = "Jawab SEMUA soal pada halaman berikut dalam Bahasa Indonesia dengan akurasi 100%.\n"
                + "Letakkan JAWABAN FINAL di bagian paling atas, baru setelah itu tulis Penjelasan: di bawahnya.\n\n"
                + formatRules + extraNote + "\n"
                + "Data Halaman Lengkap:\n" + trimmedScreen;

        GeminiImeClient.StreamCallback cb = new GeminiImeClient.StreamCallback() {
            @Override public void onToken(String chunk) {}
            @Override public void onComplete(String fullText) {
                isRequestRunning = false;
                updateUsageBanner();
                String finalAnswer = alignAnswerNumbersWithQuestions(cleanAiAnswer(fullText), detectedNums);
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
