package rkr.simplekeyboard.inputmethod.ai;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AiStealthController {
    private static final String SECRET_TRIGGER = "..kodder";

    private static final Pattern TAG_NUM_PATTERN = Pattern.compile("\\[SOAL NOMOR (\\d{1,3})\\]");
    private static final Pattern QUESTION_HEADER_PATTERN = Pattern.compile(
            "^(?:\\[SOAL NOMOR (\\d{1,3})\\]\\s*)?(?:soal\\s*|no\\.?\\s*)?(\\d{1,3})\\s*\\.\\s+.*$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern POOL_PATTERN = Pattern.compile("^(?:opsi|pilihan)\\s*[:\\-]\\s*(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern OPT_PATTERN = Pattern.compile("^([A-Fa-f])[.)]\\s+(.+)$");
    private static final Pattern BULLET_PREFIX_PATTERN = Pattern.compile("^[•\\-*]\\s+.*");
    private static final Pattern STRUCT_OPTION_PATTERN = Pattern.compile("^[A-Ea-e][.)]\\s+.*");
    private static final Pattern STRUCT_NUM_PATTERN = Pattern.compile("^\\d{1,3}[.):\\-]\\s+.*");
    private static final Pattern POIN_PATTERN = Pattern.compile("^\\d+\\s*poin$");
    private static final Pattern PAGE_OF_PATTERN = Pattern.compile("^(?:halaman|page)\\s+\\d+\\s+(?:dari|of)\\s+\\d+$");
    private static final Pattern PG_OR_NUM_LINE_PATTERN = Pattern.compile("^(\\d{1,3})(?:\\s*[.):\\-]\\s*(.*)|([A-Fa-f](?:\\s*[.)]\\s*.*)?))$");
    private static final Pattern PRIMARY_NUM_LINE_PATTERN = Pattern.compile("^(\\d{1,3})(?:\\s*[.):\\-]\\s*(.*)|([A-Za-z].*))$");
    private static final Pattern STRIP_NUM_PATTERN = Pattern.compile("^\\d{1,3}\\s*[.):\\-]?\\s*");
    private static final Pattern LETTER_AND_TEXT_PATTERN = Pattern.compile("^([A-Fa-f])\\s*[.)\\-:]\\s*(.+)$");
    private static final Pattern SINGLE_LETTER_PATTERN = Pattern.compile("^([A-Fa-f])$");
    private static final Pattern ARROW_TARGET_PATTERN = Pattern.compile("(->\\s*)([^|\\n]+?)(\\s*(?=\\||$))");

    private final InputMethodService ime;
    private final View keyboardView;
    private final GeminiImeClient geminiClient;
    private final AiHistoryStore historyStore;
    private final LinearLayout rootContainer, drawer, bottomActionRow;
    private final HorizontalScrollView bottomActionScroll;
    private final LinearLayout historyPanel, historyListContainer;
    private final TextView promptPreview, usageStatusView, outputView, historySearchPreview, threadStatusView;
    private final Button askBtn, stopBtn, modeToggleBtn;
    private final Button insertCoreBtn, insertAllBtn, copyBtn, reverifyBtn, compressBtn;
    private final Button historyToggleBtn, historySearchBtn, wipeHistoryBtn;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private final StringBuilder typedTriggerBuffer = new StringBuilder();
    private final StringBuilder aiPromptBuffer = new StringBuilder();
    private final StringBuilder aiOutputBuffer = new StringBuilder();
    private final StringBuilder historySearchBuffer = new StringBuilder();
    private final List<GeminiImeClient.ChatTurn> activeTurns = new ArrayList<>();

    private boolean isUnlocked = false, isRequestRunning = false;
    private boolean isHistoryOpen = false, isHistorySearchMode = false, wipeConfirmArmed = false;
    private boolean lastModeWasExam = false;
    private boolean isAccurateMode;
    private String lastScannedScreenText = "";
    private String activeThreadId = null;
    private long lastShiftTapMs = 0L;

    public AiStealthController(InputMethodService ime, View keyboardView, String backendUrl) {
        this.ime = ime;
        this.keyboardView = keyboardView;
        this.geminiClient = new GeminiImeClient(backendUrl);
        this.historyStore = new AiHistoryStore(ime);
        this.isAccurateMode = historyStore.isAccurateMode();
        Context ctx = ime;

        rootContainer = new LinearLayout(ctx);
        rootContainer.setOrientation(LinearLayout.VERTICAL);
        rootContainer.setGravity(Gravity.BOTTOM);
        rootContainer.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

        drawer = new LinearLayout(ctx);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackground(makeTopSheetDrawable("#080E1D", "#23324D", 14, ctx));
        int hPadMain = dp(ctx, 10);
        drawer.setPadding(hPadMain, dp(ctx, 6), hPadMain, dp(ctx, 9));
        drawer.setVisibility(View.GONE);

        // Subtle drag handle indicator
        View handleBar = new View(ctx);
        handleBar.setBackground(makeRoundedDrawable("#334155", "#334155", 2, 0, ctx));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(ctx, 36), dp(ctx, 3));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(ctx, 6);
        handleBar.setLayoutParams(handleLp);
        drawer.addView(handleBar);

        // Top compact status header
        LinearLayout statusRow = new LinearLayout(ctx);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(0, 0, 0, dp(ctx, 7));

        TextView brandBadge = new TextView(ctx);
        brandBadge.setText("AI STEALTH");
        brandBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        brandBadge.setTypeface(Typeface.DEFAULT_BOLD);
        brandBadge.setTextColor(Color.parseColor("#60A5FA"));
        brandBadge.setBackground(makeRoundedDrawable("#0F1E38", "#1D4ED8", 6, 1, ctx));
        brandBadge.setPadding(dp(ctx, 7), dp(ctx, 3), dp(ctx, 7), dp(ctx, 3));

        usageStatusView = new TextView(ctx);
        usageStatusView.setTextColor(Color.parseColor("#38BDF8"));
        usageStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        usageStatusView.setSingleLine(true);
        LinearLayout.LayoutParams usageLp = new LinearLayout.LayoutParams(0, -2, 1f);
        usageLp.setMarginStart(dp(ctx, 7));
        usageLp.setMarginEnd(dp(ctx, 4));
        usageStatusView.setLayoutParams(usageLp);
        usageStatusView.setText(geminiClient.getLastUsageStatus());

        modeToggleBtn = new Button(ctx);
        modeToggleBtn.setAllCaps(false);
        modeToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        modeToggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        modeToggleBtn.setMinimumHeight(0);
        modeToggleBtn.setMinHeight(0);
        modeToggleBtn.setMinimumWidth(0);
        modeToggleBtn.setMinWidth(0);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(-2, dp(ctx, 24));
        modeLp.setMarginEnd(dp(ctx, 5));
        modeToggleBtn.setLayoutParams(modeLp);
        modeToggleBtn.setPadding(dp(ctx, 8), 0, dp(ctx, 8), 0);
        modeToggleBtn.setOnClickListener(v -> toggleAccurateMode());
        syncModeButtonVisual();

        threadStatusView = new TextView(ctx);
        threadStatusView.setTextColor(Color.parseColor("#CBD5E1"));
        threadStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        threadStatusView.setBackground(makeRoundedDrawable("#131C31", "#263449", 6, 1, ctx));
        threadStatusView.setPadding(dp(ctx, 7), dp(ctx, 3), dp(ctx, 7), dp(ctx, 3));
        threadStatusView.setText("Baru");

        statusRow.addView(brandBadge);
        statusRow.addView(usageStatusView);
        statusRow.addView(modeToggleBtn);
        statusRow.addView(threadStatusView);
        drawer.addView(statusRow);

        // Prompt input card
        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setBackground(makeRoundedDrawable("#0F172A", "#334155", 11, 1, ctx));
        topRow.setPadding(dp(ctx, 7), dp(ctx, 5), dp(ctx, 6), dp(ctx, 5));

        promptPreview = new TextView(ctx);
        promptPreview.setHint("Ketik prompt, Scan Soal, atau Scan Gambar...");
        promptPreview.setTextColor(Color.parseColor("#F8FAFC"));
        promptPreview.setHintTextColor(Color.parseColor("#64748B"));
        promptPreview.setBackgroundColor(Color.TRANSPARENT);
        promptPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        promptPreview.setMinLines(1);
        promptPreview.setMaxLines(4);
        promptPreview.setVerticalScrollBarEnabled(true);
        promptPreview.setMovementMethod(new ScrollingMovementMethod());
        int inPad = dp(ctx, 4);
        promptPreview.setPadding(inPad, inPad, inPad, inPad);
        promptPreview.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));

        askBtn = makeSmallButton(ctx, "Kirim", "#2563EB", "#3B82F6", true);
        askBtn.setOnClickListener(v -> runNormalAction("ask"));

        stopBtn = makeSmallButton(ctx, "Stop", "#991B1B", "#EF4444", true);
        stopBtn.setVisibility(View.GONE);
        stopBtn.setOnClickListener(v -> stopActiveRequest());

        Button hideBtn = makeSmallButton(ctx, "Tutup", "#1E293B", "#334155", false);
        hideBtn.setOnClickListener(v -> hideStealth(true));

        topRow.addView(promptPreview);
        topRow.addView(askBtn);
        topRow.addView(stopBtn);
        topRow.addView(hideBtn);
        drawer.addView(topRow);

        // Action toolbar
        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actionsRow = new LinearLayout(ctx);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setPadding(0, dp(ctx, 7), 0, dp(ctx, 6));

        Button scanBtn = makeSmallButton(ctx, "Scan Soal", "#059669", "#10B981", true);
        scanBtn.setOnClickListener(v -> scanScreenAndSolve());
        actionsRow.addView(scanBtn);

        Button scanImageBtn = makeSmallButton(ctx, "Scan Gambar", "#0284C7", "#38BDF8", true);
        scanImageBtn.setOnClickListener(v -> scanScreenImageAndSolve());
        actionsRow.addView(scanImageBtn);

        historyToggleBtn = makeSmallButton(ctx, "Histori", "#0F766E", "#14B8A6", false);
        historyToggleBtn.setOnClickListener(v -> toggleHistoryPanel());
        actionsRow.addView(historyToggleBtn);

        addStyledActionButton(ctx, actionsRow, "Ringkas", "summarize", "#312E81", "#6366F1", true);
        addStyledActionButton(ctx, actionsRow, "Translate ID", "translate_id", "#1E293B", "#3B82F6", false);
        addStyledActionButton(ctx, actionsRow, "Translate EN", "translate_en", "#131C31", "#263449", false);
        addStyledActionButton(ctx, actionsRow, "Jelaskan", "explain", "#131C31", "#263449", false);
        addStyledActionButton(ctx, actionsRow, "Smart Reply", "reply", "#131C31", "#263449", false);
        addStyledActionButton(ctx, actionsRow, "Grammar", "grammar", "#131C31", "#263449", false);
        addStyledActionButton(ctx, actionsRow, "Formal", "formal", "#131C31", "#263449", false);
        addStyledActionButton(ctx, actionsRow, "Santai", "casual", "#131C31", "#263449", false);

        Button newChatBtn = makeSmallButton(ctx, "Baru", "#1E293B", "#334155", false);
        newChatBtn.setOnClickListener(v -> startNewConversation());
        actionsRow.addView(newChatBtn);

        Button pasteBtn = makeSmallButton(ctx, "Paste", "#1E293B", "#334155", false);
        pasteBtn.setOnClickListener(v -> pasteClipboardToPrompt());
        actionsRow.addView(pasteBtn);

        Button clearBtn = makeSmallButton(ctx, "Clear", "#7F1D1D", "#991B1B", false);
        clearBtn.setOnClickListener(v -> clearStealthPrompt());
        actionsRow.addView(clearBtn);

        scroll.addView(actionsRow);
        drawer.addView(scroll);

        // Separate, auto-hidden manual history panel
        historyPanel = new LinearLayout(ctx);
        historyPanel.setOrientation(LinearLayout.VERTICAL);
        historyPanel.setBackground(makeRoundedDrawable("#0F172A", "#23324D", 10, 1, ctx));
        int hPad = dp(ctx, 8);
        historyPanel.setPadding(hPad, hPad, hPad, hPad);
        LinearLayout.LayoutParams histLp = new LinearLayout.LayoutParams(-1, -2);
        histLp.bottomMargin = dp(ctx, 6);
        historyPanel.setLayoutParams(histLp);
        historyPanel.setVisibility(View.GONE);

        LinearLayout searchBarRow = new LinearLayout(ctx);
        searchBarRow.setOrientation(LinearLayout.HORIZONTAL);
        searchBarRow.setGravity(Gravity.CENTER_VERTICAL);

        historySearchPreview = new TextView(ctx);
        historySearchPreview.setHint("Cari manual di histori (tekan Cari lalu ketik)...");
        historySearchPreview.setTextColor(Color.parseColor("#F8FAFC"));
        historySearchPreview.setHintTextColor(Color.parseColor("#64748B"));
        historySearchPreview.setBackground(makeRoundedDrawable("#1E293B", "#334155", 8, 1, ctx));
        historySearchPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        historySearchPreview.setSingleLine(true);
        historySearchPreview.setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6));
        historySearchPreview.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        historySearchPreview.setOnClickListener(v -> setHistorySearchMode(true));

        historySearchBtn = makeSmallButton(ctx, "Cari", "#2563EB", "#3B82F6", false);
        historySearchBtn.setOnClickListener(v -> setHistorySearchMode(!isHistorySearchMode));

        Button resetSearchBtn = makeSmallButton(ctx, "Reset", "#1E293B", "#334155", false);
        resetSearchBtn.setOnClickListener(v -> {
            historySearchBuffer.setLength(0);
            setHistorySearchMode(false);
            refreshHistoryList();
        });

        wipeHistoryBtn = makeSmallButton(ctx, "Hapus", "#7F1D1D", "#991B1B", false);
        wipeHistoryBtn.setOnClickListener(v -> handleWipeAllHistory());

        searchBarRow.addView(historySearchPreview);
        searchBarRow.addView(historySearchBtn);
        searchBarRow.addView(resetSearchBtn);
        searchBarRow.addView(wipeHistoryBtn);
        historyPanel.addView(searchBarRow);

        ScrollView historyScroll = new ScrollView(ctx);
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(-1, dp(ctx, 142));
        hsLp.topMargin = dp(ctx, 6);
        historyScroll.setLayoutParams(hsLp);

        historyListContainer = new LinearLayout(ctx);
        historyListContainer.setOrientation(LinearLayout.VERTICAL);
        historyScroll.addView(historyListContainer);
        historyPanel.addView(historyScroll);
        drawer.addView(historyPanel);

        // Answer card
        outputView = new TextView(ctx);
        outputView.setTextColor(Color.parseColor("#F1F5F9"));
        outputView.setBackground(makeRoundedDrawable("#0E172A", "#26354D", 11, 1, ctx));
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        outputView.setLineSpacing(dp(ctx, 2), 1.18f);
        outputView.setMaxLines(11);
        outputView.setVerticalScrollBarEnabled(true);
        outputView.setMovementMethod(new ScrollingMovementMethod());
        int outPad = dp(ctx, 10);
        outputView.setPadding(outPad, outPad, outPad, outPad);
        outputView.setVisibility(View.GONE);
        drawer.addView(outputView);

        // Scrollable output action bar so buttons never clip on small screens
        bottomActionScroll = new HorizontalScrollView(ctx);
        bottomActionScroll.setHorizontalScrollBarEnabled(false);
        bottomActionScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams basLp = new LinearLayout.LayoutParams(-1, -2);
        basLp.topMargin = dp(ctx, 6);
        bottomActionScroll.setLayoutParams(basLp);

        bottomActionRow = new LinearLayout(ctx);
        bottomActionRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomActionRow.setGravity(Gravity.CENTER_VERTICAL);

        insertCoreBtn = makeSmallButton(ctx, "Sisip Inti", "#059669", "#10B981", true);
        insertCoreBtn.setOnClickListener(v -> insertOutputToEditor(true));

        insertAllBtn = makeSmallButton(ctx, "Sisip Semua", "#0F766E", "#14B8A6", false);
        insertAllBtn.setOnClickListener(v -> insertOutputToEditor(false));

        copyBtn = makeSmallButton(ctx, "Salin", "#2563EB", "#3B82F6", false);
        copyBtn.setOnClickListener(v -> copyOutputToClipboard());

        reverifyBtn = makeSmallButton(ctx, "Cek Ulang", "#D97706", "#F59E0B", false);
        reverifyBtn.setOnClickListener(v -> manuallyReverifyAnswer());

        compressBtn = makeSmallButton(ctx, "Ringkas Hasil", "#4338CA", "#6366F1", false);
        compressBtn.setOnClickListener(v -> compressCurrentOutput());

        bottomActionRow.addView(insertCoreBtn);
        bottomActionRow.addView(insertAllBtn);
        bottomActionRow.addView(copyBtn);
        bottomActionRow.addView(reverifyBtn);
        bottomActionRow.addView(compressBtn);
        bottomActionScroll.addView(bottomActionRow);
        drawer.addView(bottomActionScroll);

        rootContainer.addView(drawer, new LinearLayout.LayoutParams(-1, -2));
        rootContainer.addView(keyboardView, new LinearLayout.LayoutParams(-1, -2));
        refreshHistoryToggleLabel();
    }

    private void toggleAccurateMode() {
        isAccurateMode = !isAccurateMode;
        historyStore.setAccurateMode(isAccurateMode);
        syncModeButtonVisual();
        usageStatusView.setText(isAccurateMode ? "Mode Akurat (Detail)" : "Mode Cepat (Kilat)");
    }

    private void syncModeButtonVisual() {
        if (isAccurateMode) {
            modeToggleBtn.setText("🎯 Akurat");
            modeToggleBtn.setTextColor(Color.parseColor("#E9D5FF"));
            modeToggleBtn.setBackground(makeRoundedDrawable("#2E1065", "#7C3AED", 6, 1, ime));
        } else {
            modeToggleBtn.setText("⚡ Cepat");
            modeToggleBtn.setTextColor(Color.parseColor("#BFDBFE"));
            modeToggleBtn.setBackground(makeRoundedDrawable("#0F2447", "#2563EB", 6, 1, ime));
        }
    }

    private void setRequestRunningState(boolean running) {
        isRequestRunning = running;
        askBtn.setVisibility(running ? View.GONE : View.VISIBLE);
        stopBtn.setVisibility(running ? View.VISIBLE : View.GONE);
    }

    private void stopActiveRequest() {
        if (!isRequestRunning) return;
        geminiClient.cancelActiveRequest();
        setRequestRunningState(false);
        usageStatusView.setText("Dibatalkan");
        if (aiOutputBuffer.length() > 0) {
            String partial = GeminiImeClient.cleanReadableOutput(aiOutputBuffer.toString());
            aiOutputBuffer.setLength(0);
            aiOutputBuffer.append(partial);
            outputView.setText(partial + "\n\n[Dihentikan]");
            bottomActionScroll.setVisibility(partial.isEmpty() ? View.GONE : View.VISIBLE);
        } else {
            outputView.setVisibility(View.VISIBLE);
            outputView.setText("Permintaan dihentikan.");
            bottomActionScroll.setVisibility(View.GONE);
        }
        rootContainer.requestLayout();
    }

    private void refreshHistoryToggleLabel() {
        if (isHistoryOpen) {
            historyToggleBtn.setText("Tutup Histori");
        } else {
            int count = historyStore.getThreadCount();
            historyToggleBtn.setText(count > 0 ? ("Histori (" + count + ")") : "Histori");
        }
    }

    private void startNewConversation() {
        geminiClient.cancelActiveRequest();
        setRequestRunningState(false);
        lastModeWasExam = false;
        activeThreadId = null;
        activeTurns.clear();
        clearStealthPrompt();
        threadStatusView.setText("Baru");
        usageStatusView.setText(geminiClient.getLastUsageStatus());
    }

    private void clearStealthPrompt() {
        geminiClient.cancelActiveRequest();
        setRequestRunningState(false);
        aiPromptBuffer.setLength(0);
        lastScannedScreenText = "";
        aiOutputBuffer.setLength(0);
        promptPreview.setText("");
        promptPreview.setHint("Ketik prompt, Scan Soal, atau Scan Gambar...");
        outputView.setText("");
        outputView.setVisibility(View.GONE);
        bottomActionScroll.setVisibility(View.GONE);
        rootContainer.requestLayout();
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
        refreshHistoryToggleLabel();
        updateUsageBanner();
        drawer.setVisibility(View.VISIBLE);
        keyboardView.setVisibility(View.VISIBLE);
        rootContainer.requestLayout();
    }

    public void hideStealth(boolean wipeBuffers) {
        geminiClient.cancelActiveRequest();
        setRequestRunningState(false);
        isUnlocked = false;
        isHistoryOpen = false;
        isHistorySearchMode = false;
        wipeConfirmArmed = false;
        historyPanel.setVisibility(View.GONE);
        refreshHistoryToggleLabel();
        drawer.setVisibility(View.GONE);
        keyboardView.setVisibility(View.VISIBLE);
        if (wipeBuffers) {
            activeThreadId = null;
            activeTurns.clear();
            lastModeWasExam = false;
            threadStatusView.setText("Baru");
            clearStealthPrompt();
        }
        rootContainer.requestLayout();
    }

    private void toggleHistoryPanel() {
        isHistoryOpen = !isHistoryOpen;
        if (isHistoryOpen) {
            historyPanel.setVisibility(View.VISIBLE);
            refreshHistoryToggleLabel();
            refreshHistoryList();
        } else {
            setHistorySearchMode(false);
            historyPanel.setVisibility(View.GONE);
            refreshHistoryToggleLabel();
        }
        rootContainer.requestLayout();
    }

    private void setHistorySearchMode(boolean enabled) {
        isHistorySearchMode = enabled;
        if (enabled) {
            historySearchBtn.setText("Ketik...");
            historySearchBtn.setBackground(makeRoundedDrawable("#059669", "#10B981", 8, 1, ime));
            historySearchPreview.setText(historySearchBuffer.toString());
        } else {
            historySearchBtn.setText("Cari");
            historySearchBtn.setBackground(makeRoundedDrawable("#2563EB", "#3B82F6", 8, 1, ime));
        }
    }

    private void handleWipeAllHistory() {
        if (!wipeConfirmArmed) {
            wipeConfirmArmed = true;
            wipeHistoryBtn.setText("Yakin?");
            uiHandler.postDelayed(() -> {
                wipeConfirmArmed = false;
                wipeHistoryBtn.setText("Hapus");
            }, 2500);
            return;
        }
        wipeConfirmArmed = false;
        wipeHistoryBtn.setText("Hapus");
        historyStore.clearAll();
        activeThreadId = null;
        activeTurns.clear();
        threadStatusView.setText("Baru");
        refreshHistoryToggleLabel();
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
            row.setBackground(makeRoundedDrawable("#151F34", "#263449", 8, 1, ctx));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
            rLp.bottomMargin = dp(ctx, 5);
            row.setLayoutParams(rLp);
            int rPad = dp(ctx, 7);
            row.setPadding(rPad, rPad, rPad, rPad);
            row.setOnClickListener(v -> openHistoryEntry(entry));

            LinearLayout metaCol = new LinearLayout(ctx);
            metaCol.setOrientation(LinearLayout.VERTICAL);
            metaCol.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));

            TextView titleView = new TextView(ctx);
            titleView.setText(entry.title);
            titleView.setTextColor(Color.parseColor("#F8FAFC"));
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            titleView.setSingleLine(true);

            TextView subView = new TextView(ctx);
            String kindLabel = resolveActionBadge(entry.action);
            subView.setText(kindLabel + " · " + entry.messages.size() + " pesan · " + entry.formattedTime());
            subView.setTextColor(Color.parseColor("#94A3B8"));
            subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            subView.setSingleLine(true);

            metaCol.addView(titleView);
            metaCol.addView(subView);

            Button openBtn = makeSmallButton(ctx, "Buka", "#2563EB", "#3B82F6", false);
            openBtn.setOnClickListener(v -> openHistoryEntry(entry));

            Button delBtn = makeSmallButton(ctx, "×", "#7F1D1D", "#991B1B", false);
            delBtn.setOnClickListener(v -> {
                historyStore.deleteEntry(entry.id);
                if (entry.id.equals(activeThreadId)) {
                    activeThreadId = null;
                    activeTurns.clear();
                    threadStatusView.setText("Baru");
                }
                refreshHistoryToggleLabel();
                refreshHistoryList();
            });

            row.addView(metaCol);
            row.addView(openBtn);
            row.addView(delBtn);
            historyListContainer.addView(row);
        }
    }

    private String resolveActionBadge(String action) {
        if ("scan".equals(action)) return "SCAN SOAL";
        if ("vision".equals(action)) return "SCAN GAMBAR";
        if ("reverify".equals(action)) return "CEK ULANG";
        if ("summarize".equals(action)) return "RINGKAS";
        if ("translate_id".equals(action)) return "ID";
        if ("translate_en".equals(action)) return "EN";
        if ("explain".equals(action)) return "JELASKAN";
        return action == null ? "CHAT" : action.toUpperCase(Locale.ROOT);
    }

    private void openHistoryEntry(AiHistoryStore.HistoryEntry entry) {
        activeThreadId = entry.id;
        activeTurns.clear();
        for (AiHistoryStore.ChatMessage msg : entry.messages) {
            activeTurns.add(new GeminiImeClient.ChatTurn(msg.role, msg.text));
        }
        lastScannedScreenText = entry.screenContext != null ? entry.screenContext : "";
        lastModeWasExam = "scan".equals(entry.action) || "vision".equals(entry.action) || "reverify".equals(entry.action);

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
        bottomActionScroll.setVisibility(aiOutputBuffer.length() > 0 ? View.VISIBLE : View.GONE);
        threadStatusView.setText("Chat " + entry.messages.size());

        setHistorySearchMode(false);
        isHistoryOpen = false;
        historyPanel.setVisibility(View.GONE);
        refreshHistoryToggleLabel();
        rootContainer.requestLayout();
    }

    public boolean handleCodeInput(int codePoint) {
        if (codePoint == -1) {
            long now = System.currentTimeMillis();
            if (isUnlocked && now - lastShiftTapMs < 350) {
                hideStealth(true);
                lastShiftTapMs = 0L;
                return true;
            }
            lastShiftTapMs = now;
            return false;
        }
        if (isUnlocked) {
            if (isHistoryOpen && isHistorySearchMode) {
                if (codePoint == -5) {
                    deleteLastCodePoint(historySearchBuffer);
                    refreshHistoryList();
                    return true;
                } else if (codePoint == 10) {
                    setHistorySearchMode(false);
                    refreshHistoryList();
                    return true;
                } else if (codePoint >= 32) {
                    historySearchBuffer.append(Character.toChars(codePoint));
                    refreshHistoryList();
                    return true;
                }
                return false;
            }

            if (codePoint == -5) {
                deleteLastCodePoint(aiPromptBuffer);
                syncPromptPreview();
                return true;
            } else if (codePoint == 10) {
                aiPromptBuffer.append('\n');
                syncPromptPreview();
                return true;
            } else if (codePoint >= 32) {
                aiPromptBuffer.append(Character.toChars(codePoint));
                syncPromptPreview();
                return true;
            }
            return false;
        }
        if (codePoint >= 32) {
            typedTriggerBuffer.append(Character.toChars(codePoint));
            if (typedTriggerBuffer.length() > 16) {
                typedTriggerBuffer.delete(0, typedTriggerBuffer.length() - 16);
            }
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

    private void deleteLastCodePoint(StringBuilder sb) {
        int len = sb.length();
        if (len == 0) return;
        if (len >= 2 && Character.isLowSurrogate(sb.charAt(len - 1)) && Character.isHighSurrogate(sb.charAt(len - 2))) {
            sb.delete(len - 2, len);
        } else {
            sb.deleteCharAt(len - 1);
        }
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
        rootContainer.requestLayout();
    }

    private void insertOutputToEditor(boolean coreOnly) {
        if (aiOutputBuffer.length() == 0) return;
        String raw = aiOutputBuffer.toString();
        String textToInsert = coreOnly ? GeminiImeClient.extractFinalAnswerOnly(raw) : raw;
        if (textToInsert.isEmpty()) textToInsert = raw;

        InputConnection ic = ime.getCurrentInputConnection();
        if (ic != null) {
            ic.beginBatchEdit();
            ic.commitText(textToInsert, 1);
            ic.endBatchEdit();
            Button targetBtn = coreOnly ? insertCoreBtn : insertAllBtn;
            String origLabel = coreOnly ? "Sisip Inti" : "Sisip Semua";
            targetBtn.setText("Tersisip!");
            uiHandler.postDelayed(() -> targetBtn.setText(origLabel), 1200);
        } else {
            ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("AI Answer", textToInsert));
            }
            usageStatusView.setText("Kolom ketik tidak aktif · Disalin");
        }
    }

    private void copyOutputToClipboard() {
        if (aiOutputBuffer.length() == 0) return;
        ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("AI Answer", aiOutputBuffer.toString()));
            copyBtn.setText("Tersalin!");
            uiHandler.postDelayed(() -> copyBtn.setText("Salin"), 1200);
        }
    }

    private String cleanCapturedScreenText(String raw) {
        if (raw == null) return "";
        String[] lines = raw.split("\\r?\\n");
        StringBuilder sb = new StringBuilder();
        Set<String> seenNonStructured = new HashSet<>();
        String prevLine = "";
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.equals(prevLine)) continue;
            String lower = t.toLowerCase(Locale.ROOT);
            if ("wajib diisi".equals(lower) || "opsional".equals(lower)
                    || "hapus pilihan".equals(lower) || "clear selection".equals(lower)
                    || "submit".equals(lower) || "berikutnya".equals(lower)
                    || "selanjutnya".equals(lower) || "kembali".equals(lower)
                    || "next".equals(lower) || "back".equals(lower)
                    || "lihat skor".equals(lower)
                    || POIN_PATTERN.matcher(lower).matches()
                    || PAGE_OF_PATTERN.matcher(lower).matches()) {
                continue;
            }
            boolean isStructured = t.startsWith("[SOAL NOMOR ")
                    || t.startsWith("[TIPE:")
                    || t.startsWith("[OPSI]")
                    || "benar".equals(lower)
                    || "salah".equals(lower)
                    || "true".equals(lower)
                    || "false".equals(lower)
                    || STRUCT_OPTION_PATTERN.matcher(t).matches()
                    || STRUCT_NUM_PATTERN.matcher(t).matches();
            if (!isStructured) {
                if (!seenNonStructured.add(lower)) continue;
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
            promptAccessibilitySetup();
            return;
        }

        String screenText = cleanCapturedScreenText(ScreenReaderService.captureScreenText());
        if (screenText.isEmpty()) {
            outputView.setVisibility(View.VISIBLE);
            outputView.setText("Tidak ada teks soal terbaca. Coba tekan 'Scan Gambar' jika soal berupa gambar/rumus.");
            rootContainer.requestLayout();
            return;
        }
        activeThreadId = null;
        activeTurns.clear();
        lastScannedScreenText = screenText;
        startProgressiveVerifiedSolve(screenText, "[Scan 1 Halaman Penuh]", false);
    }

    private void scanScreenImageAndSolve() {
        if (isRequestRunning) return;
        if (!ScreenReaderService.isConnected()) {
            promptAccessibilitySetup();
            return;
        }

        setRequestRunningState(true);
        lastModeWasExam = true;
        activeThreadId = null;
        activeTurns.clear();
        aiOutputBuffer.setLength(0);
        if (aiPromptBuffer.length() == 0) {
            promptPreview.setHint("[Scan Gambar Halaman]");
        }

        if (isHistoryOpen) {
            setHistorySearchMode(false);
            isHistoryOpen = false;
            historyPanel.setVisibility(View.GONE);
            refreshHistoryToggleLabel();
        }
        outputView.setVisibility(View.GONE);
        bottomActionScroll.setVisibility(View.GONE);
        rootContainer.requestLayout();

        uiHandler.postDelayed(() -> {
            if (!isUnlocked || !isRequestRunning) {
                setRequestRunningState(false);
                return;
            }
            final int cropBottomPx = rootContainer.getHeight();
            final String screenTextHint = cleanCapturedScreenText(ScreenReaderService.captureScreenText());
            final String trimmedHint = screenTextHint.length() > 6000 ? screenTextHint.substring(0, 6000) : screenTextHint;
            lastScannedScreenText = trimmedHint;

            outputView.setVisibility(View.VISIBLE);
            outputView.setText("Memindai gambar halaman...");
            rootContainer.requestLayout();

            ScreenReaderService.captureScreenImage(cropBottomPx, new ScreenReaderService.ScreenImageCallback() {
                @Override
                public void onImageCaptured(byte[] jpegBytes) {
                    if (!isUnlocked || !isRequestRunning) {
                        setRequestRunningState(false);
                        return;
                    }
                    solveCapturedScreenImage(jpegBytes, trimmedHint);
                }

                @Override
                public void onError(String message) {
                    setRequestRunningState(false);
                    updateUsageBanner();
                    outputView.setVisibility(View.VISIBLE);
                    outputView.setText(message);
                    rootContainer.requestLayout();
                }
            });
        }, 70);
    }

    private void promptAccessibilitySetup() {
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Aktifkan 'Simple Keyboard Screen Scanner' di Pengaturan > Aksesibilitas HP dulu.");
        rootContainer.requestLayout();
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ime.startActivity(i);
        } catch (Exception ignored) {}
    }

    private void solveCapturedScreenImage(byte[] jpegBytes, String screenTextHint) {
        final List<String> detectedNums = extractDetectedQuestionNumbers(screenTextHint);
        final List<QuestionMeta> detectedMetas = parseQuestionMetas(screenTextHint);
        final String formatMap = formatQuestionMap(detectedMetas);
        final String optionLock = buildAvailableOptionsLock(detectedMetas);
        final String formatRules = detectedMetas.isEmpty() && detectedNums.isEmpty()
                ? ""
                : buildExamFormatRules(detectedNums, formatMap, optionLock);
        final String extraNote = aiPromptBuffer.toString().trim();

        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Menganalisis gambar soal...");
        rootContainer.requestLayout();

        geminiClient.solveImageWithVision(jpegBytes, screenTextHint, formatRules, extraNote, isAccurateMode, new GeminiImeClient.StreamCallback() {
            @Override
            public void onReset() {
                aiOutputBuffer.setLength(0);
                outputView.setText("Mencoba model cadangan...");
            }

            @Override
            public void onToken(String chunk) {
                if (aiOutputBuffer.length() == 0) {
                    outputView.setText("");
                }
                aiOutputBuffer.append(chunk);
                outputView.setText(GeminiImeClient.cleanReadableOutput(aiOutputBuffer.toString()));
            }

            @Override
            public void onComplete(String fullText) {
                setRequestRunningState(false);
                updateUsageBanner();
                String cleaned = cleanAiAnswer(fullText);
                String aligned = detectedNums.isEmpty() ? cleaned : alignAnswerNumbersWithQuestions(cleaned, detectedNums);
                String finalAnswer = detectedMetas.isEmpty() ? aligned : reconcileAnswersWithOptions(aligned, detectedMetas);
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(finalAnswer);
                if (finalAnswer.isEmpty()) {
                    outputView.setText("Gagal membaca soal dari gambar halaman.");
                    return;
                }
                outputView.setText(finalAnswer);
                bottomActionScroll.setVisibility(View.VISIBLE);
                String summary = extraNote.isEmpty() ? "[Scan Gambar Halaman]" : "[Scan Gambar] " + extraNote;
                saveTurnToHistory("vision", summary, screenTextHint, summary, finalAnswer);
                rootContainer.requestLayout();
            }

            @Override
            public void onError(String msg) {
                setRequestRunningState(false);
                updateUsageBanner();
                outputView.setText("Error: " + msg);
                rootContainer.requestLayout();
            }
        });
    }

    private void manuallyReverifyAnswer() {
        if (isRequestRunning || aiOutputBuffer.length() == 0) return;
        String contextSource = !lastScannedScreenText.isEmpty() ? lastScannedScreenText : aiPromptBuffer.toString().trim();
        if (contextSource.isEmpty() && !activeTurns.isEmpty()) {
            contextSource = activeTurns.get(activeTurns.size() - 1).text;
        }
        if (contextSource.isEmpty()) contextSource = "Pertanyaan sebelumnya";

        if (lastModeWasExam && !lastScannedScreenText.isEmpty()) {
            startProgressiveVerifiedSolve(contextSource, "[Cek Ulang]", true);
            return;
        }

        setRequestRunningState(true);
        final String previousDraft = aiOutputBuffer.toString();
        aiOutputBuffer.setLength(0);
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Memeriksa ulang jawaban...");
        bottomActionScroll.setVisibility(View.GONE);
        rootContainer.requestLayout();

        final String finalCtx = contextSource;
        geminiClient.reverifyAnswer(finalCtx, previousDraft, lastModeWasExam, isAccurateMode, new GeminiImeClient.StreamCallback() {
            @Override
            public void onReset() {
                aiOutputBuffer.setLength(0);
            }

            @Override
            public void onToken(String chunk) {
                if (aiOutputBuffer.length() == 0) outputView.setText("");
                aiOutputBuffer.append(chunk);
                outputView.setText(GeminiImeClient.cleanReadableOutput(aiOutputBuffer.toString()));
            }

            @Override
            public void onComplete(String fullText) {
                setRequestRunningState(false);
                updateUsageBanner();
                String finalOut = GeminiImeClient.cleanReadableOutput(fullText);
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(finalOut);
                outputView.setText(finalOut);
                bottomActionScroll.setVisibility(finalOut.isEmpty() ? View.GONE : View.VISIBLE);
                if (!finalOut.isEmpty()) {
                    saveTurnToHistory("reverify", "[Cek Ulang]", lastScannedScreenText, "[Cek Ulang]", finalOut);
                }
                rootContainer.requestLayout();
            }

            @Override
            public void onError(String msg) {
                setRequestRunningState(false);
                updateUsageBanner();
                outputView.setText("Error: " + msg);
                rootContainer.requestLayout();
            }
        });
    }

    private void compressCurrentOutput() {
        if (isRequestRunning || aiOutputBuffer.length() == 0) return;
        final String currentAnswer = aiOutputBuffer.toString();
        setRequestRunningState(true);
        aiOutputBuffer.setLength(0);
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Meringkas jawaban...");
        bottomActionScroll.setVisibility(View.GONE);
        rootContainer.requestLayout();

        geminiClient.streamConversation(null, "", currentAnswer, "", "compress_answer", isAccurateMode, new GeminiImeClient.StreamCallback() {
            @Override
            public void onReset() {
                aiOutputBuffer.setLength(0);
            }

            @Override
            public void onToken(String chunk) {
                if (aiOutputBuffer.length() == 0) outputView.setText("");
                aiOutputBuffer.append(chunk);
                outputView.setText(GeminiImeClient.cleanReadableOutput(aiOutputBuffer.toString()));
            }

            @Override
            public void onComplete(String fullText) {
                setRequestRunningState(false);
                updateUsageBanner();
                String finalOut = GeminiImeClient.cleanReadableOutput(fullText);
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(finalOut);
                outputView.setText(finalOut);
                bottomActionScroll.setVisibility(finalOut.isEmpty() ? View.GONE : View.VISIBLE);
                rootContainer.requestLayout();
            }

            @Override
            public void onError(String msg) {
                setRequestRunningState(false);
                updateUsageBanner();
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(currentAnswer);
                outputView.setText("Error: " + msg);
                bottomActionScroll.setVisibility(View.VISIBLE);
                rootContainer.requestLayout();
            }
        });
    }

    private List<String> extractDetectedQuestionNumbers(String text) {
        List<String> nums = new ArrayList<>();
        if (text == null || text.isEmpty()) return nums;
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
        List<QuestionMeta> metas = new ArrayList<>();
        if (screenText == null || screenText.isEmpty()) return metas;
        String[] lines = screenText.split("\\r?\\n");
        String currentNum = "";
        List<String> blockLines = new ArrayList<>();

        for (String line : lines) {
            Matcher m = QUESTION_HEADER_PATTERN.matcher(line);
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

        for (int i = 1; i < blockLines.size(); i++) {
            String t = blockLines.get(i).trim();
            if (t.isEmpty() || t.startsWith("[TIPE:") || t.startsWith("[SOAL NOMOR ")) continue;
            Matcher pm = POOL_PATTERN.matcher(t);
            if (pm.matches()) {
                for (String item : pm.group(1).split("[|;,]")) {
                    String c = item.trim();
                    if (!c.isEmpty() && !meta.pool.contains(c)) meta.pool.add(c);
                }
                continue;
            }
            Matcher om = OPT_PATTERN.matcher(t);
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
                        || POOL_PATTERN.matcher(t).matches()) continue;
                if (t.startsWith("[OPSI]")) t = t.substring(6).trim();
                else if (BULLET_PREFIX_PATTERN.matcher(t).matches()) t = t.replaceFirst("^[•\\-*]\\s+", "").trim();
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
        return joinStrings(", ", parts);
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
                        .append(joinStrings(" | ", m.pool)).append("]\n");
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

    private int findNextUnusedMeta(List<QuestionMeta> metas, boolean[] used, String num) {
        for (int k = 0; k < metas.size(); k++) {
            if (!used[k] && num.equals(metas.get(k).number)) {
                used[k] = true;
                return k;
            }
        }
        for (int k = 0; k < metas.size(); k++) {
            if (num.equals(metas.get(k).number)) return k;
        }
        return -1;
    }

    private String reconcileAnswersWithOptions(String answerText, List<QuestionMeta> metas) {
        if (answerText == null || answerText.trim().isEmpty() || metas.isEmpty()) return answerText;
        boolean[] usedMetas = new boolean[metas.size()];

        String[] lines = answerText.split("\\r?\\n");
        int splitIdx = lines.length;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().toLowerCase(Locale.ROOT).startsWith("penjelasan")) {
                splitIdx = i;
                break;
            }
        }

        List<String> outLines = new ArrayList<>();
        int i = 0;
        while (i < splitIdx) {
            String t = lines[i].trim();
            if (t.isEmpty()) {
                outLines.add("");
                i++;
                continue;
            }
            Matcher pm = PG_OR_NUM_LINE_PATTERN.matcher(t);
            int metaIdx = pm.matches() ? findNextUnusedMeta(metas, usedMetas, pm.group(1)) : -1;
            if (metaIdx < 0) {
                outLines.add(t);
                i++;
                continue;
            }

            QuestionMeta meta = metas.get(metaIdx);
            List<String> seg = new ArrayList<>();
            seg.add(t);
            i++;
            while (i < splitIdx && lines[i].trim().startsWith("-")) {
                seg.add(lines[i].trim());
                i++;
            }

            if ("PG".equals(meta.format) && !meta.optLetters.isEmpty()) {
                String body = STRIP_NUM_PATTERN.matcher(seg.get(0)).replaceFirst("").trim();
                int idx;
                Matcher lt = LETTER_AND_TEXT_PATTERN.matcher(body);
                Matcher sl = SINGLE_LETTER_PATTERN.matcher(body);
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
                String firstBody = STRIP_NUM_PATTERN.matcher(seg.get(0)).replaceFirst("").trim();
                for (String part : firstBody.split("[|,;]")) {
                    if (!part.trim().isEmpty()) rawTokens.add(part.trim());
                }
                for (int s = 1; s < seg.size(); s++) {
                    String sub = seg.get(s).replaceFirst("^-+\\s*", "").trim();
                    if (!sub.isEmpty()) rawTokens.add(sub);
                }
                List<String> chosenLetters = new ArrayList<>();
                for (String tok : rawTokens) {
                    int idx;
                    Matcher lt = LETTER_AND_TEXT_PATTERN.matcher(tok);
                    Matcher sl = SINGLE_LETTER_PATTERN.matcher(tok);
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
                Matcher am = ARROW_TARGET_PATTERN.matcher(seg.get(0));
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
        return joinStrings("\n", outLines);
    }

    private String buildExamFormatRules(List<String> detectedNums, String formatMap, String optionLock) {
        String numberLockRule;
        if (!formatMap.isEmpty()) {
            numberLockRule = "- PETA FORMAT SOAL TERDETEKSI: " + formatMap + ". Wajib jawab SEMUA nomor tersebut secara berurutan!\n";
        } else if (!detectedNums.isEmpty()) {
            numberLockRule = "- NOMOR SOAL DI HALAMAN INI: " + joinStrings(", ", detectedNums) + ". Jawab SEMUA nomor soal tersebut secara berurutan!\n";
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
        setRequestRunningState(true);
        lastModeWasExam = true;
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
                    : "Memindai " + detectedNums.size() + " soal (" + joinStrings(", ", detectedNums) + ")..."));
        bottomActionScroll.setVisibility(View.GONE);
        rootContainer.requestLayout();

        String extraNote = aiPromptBuffer.length() > 0 ? ("\nKeterangan Tambahan:\n" + aiPromptBuffer.toString() + "\n") : "";
        String formatRules = buildExamFormatRules(detectedNums, formatMap, optionLock);
        String fullPrompt = "Jawab SEMUA soal pada halaman berikut dalam Bahasa Indonesia dengan akurasi 100%.\n"
                + "Letakkan JAWABAN FINAL di bagian paling atas, baru setelah itu tulis Penjelasan: di bawahnya.\n\n"
                + formatRules + extraNote + "\n"
                + "Data Halaman Lengkap:\n" + trimmedScreen;

        GeminiImeClient.StreamCallback cb = new GeminiImeClient.StreamCallback() {
            @Override
            public void onReset() {
                aiOutputBuffer.setLength(0);
                outputView.setText("Mencoba model cadangan...");
            }

            @Override
            public void onToken(String chunk) {
                if (aiOutputBuffer.length() == 0) {
                    outputView.setText("");
                }
                aiOutputBuffer.append(chunk);
                outputView.setText(GeminiImeClient.cleanReadableOutput(aiOutputBuffer.toString()));
            }

            @Override
            public void onComplete(String fullText) {
                setRequestRunningState(false);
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
                bottomActionScroll.setVisibility(View.VISIBLE);

                String userSummary = isCrossVerify
                        ? "[Cek Ulang]"
                        : (aiPromptBuffer.length() > 0 ? aiPromptBuffer.toString().trim() : "[Scan Soal: " + (detectedNums.isEmpty() ? "1 Halaman" : joinStrings(", ", detectedNums)) + "]");
                saveTurnToHistory(isCrossVerify ? "reverify" : "scan", userSummary, trimmedScreen, userSummary, finalAnswer);
                rootContainer.requestLayout();
            }

            @Override
            public void onError(String msg) {
                setRequestRunningState(false);
                updateUsageBanner();
                outputView.setText("Error: " + msg);
                rootContainer.requestLayout();
            }
        };

        if (isCrossVerify && !previousDraft.isEmpty()) {
            geminiClient.reverifyAnswer(trimmedScreen, previousDraft, true, isAccurateMode, cb);
        } else {
            geminiClient.solveWithProgressiveVerification(fullPrompt, formatRules, isAccurateMode, cb);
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
        threadStatusView.setText("Chat " + saved.messages.size());
        refreshHistoryToggleLabel();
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

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("penjelasan")) {
                break;
            }
            if (trimmed.startsWith("-")) continue;
            if (PRIMARY_NUM_LINE_PATTERN.matcher(trimmed).matches()) {
                primaryAnswerLines.add(i);
            }
        }

        if (primaryAnswerLines.size() == expectedNums.size()) {
            for (int k = 0; k < primaryAnswerLines.size(); k++) {
                int lineIdx = primaryAnswerLines.get(k);
                String trimmed = lines[lineIdx].trim();
                Matcher m = PRIMARY_NUM_LINE_PATTERN.matcher(trimmed);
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
            String lower = t.toLowerCase(Locale.ROOT);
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

    private boolean supportsScreenAutoFallback(String action) {
        return "summarize".equals(action)
                || "translate_id".equals(action)
                || "translate_en".equals(action)
                || "reply".equals(action)
                || "explain".equals(action);
    }

    private void runNormalAction(String action) {
        if (isRequestRunning) return;
        String editorText = readHostEditorText();
        String combinedPrompt = aiPromptBuffer.toString().trim();

        if ("ask".equals(action) && combinedPrompt.isEmpty() && !lastScannedScreenText.isEmpty() && activeTurns.isEmpty()) {
            startProgressiveVerifiedSolve(lastScannedScreenText, "[Scan Layar]", false);
            return;
        }

        // Smart 1-tap fallback to screen context for summarize/translate/reply/explain when no prompt & editor text
        if (combinedPrompt.isEmpty() && editorText.trim().isEmpty() && supportsScreenAutoFallback(action)) {
            if (lastScannedScreenText.isEmpty() && ScreenReaderService.isConnected()) {
                String captured = cleanCapturedScreenText(ScreenReaderService.captureScreenText());
                if (!captured.isEmpty()) {
                    lastScannedScreenText = captured.length() > 14000 ? captured.substring(0, 14000) : captured;
                }
            }
            if (!lastScannedScreenText.isEmpty()) {
                combinedPrompt = "Proses konten layar berikut sesuai instruksi sistem.";
            }
        }

        if (combinedPrompt.isEmpty() && editorText.trim().isEmpty()) {
            outputView.setVisibility(View.VISIBLE);
            outputView.setText("Ketik prompt, pilih teks, atau tekan Scan Soal / Scan Gambar.");
            rootContainer.requestLayout();
            return;
        }

        lastModeWasExam = false;
        aiOutputBuffer.setLength(0);
        setRequestRunningState(true);
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Memproses...");
        bottomActionScroll.setVisibility(View.GONE);
        rootContainer.requestLayout();

        final String userLabel = !combinedPrompt.isEmpty() ? combinedPrompt : editorText;
        geminiClient.streamConversation(activeTurns, lastScannedScreenText, combinedPrompt, editorText, action, isAccurateMode, new GeminiImeClient.StreamCallback() {
            @Override
            public void onReset() {
                aiOutputBuffer.setLength(0);
                outputView.setText("Mencoba model cadangan...");
            }

            @Override
            public void onToken(String chunk) {
                if (aiOutputBuffer.length() == 0) outputView.setText("");
                aiOutputBuffer.append(chunk);
                outputView.setText(GeminiImeClient.cleanReadableOutput(aiOutputBuffer.toString()));
            }

            @Override
            public void onComplete(String fullText) {
                setRequestRunningState(false);
                updateUsageBanner();
                String finalOut = GeminiImeClient.cleanReadableOutput(fullText);
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(finalOut);
                outputView.setText(finalOut);
                bottomActionScroll.setVisibility(finalOut.isEmpty() ? View.GONE : View.VISIBLE);
                if (!finalOut.isEmpty()) {
                    aiPromptBuffer.setLength(0);
                    syncPromptPreview();
                    saveTurnToHistory(action, userLabel, lastScannedScreenText, userLabel, finalOut);
                }
                rootContainer.requestLayout();
            }

            @Override
            public void onError(String msg) {
                setRequestRunningState(false);
                updateUsageBanner();
                outputView.setText("Error: " + msg);
                rootContainer.requestLayout();
            }
        });
    }

    private String readHostEditorText() {
        InputConnection ic = ime.getCurrentInputConnection();
        if (ic == null) return "";
        ExtractedText et = ic.getExtractedText(new ExtractedTextRequest(), 0);
        return et != null && et.text != null ? et.text.toString() : "";
    }

    private String joinStrings(String delimiter, List<String> items) {
        if (items == null || items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(delimiter);
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private void addStyledActionButton(
            Context ctx,
            LinearLayout parent,
            String label,
            String action,
            String hexBg,
            String hexStroke,
            boolean bold
    ) {
        Button btn = makeSmallButton(ctx, label, hexBg, hexStroke, bold);
        btn.setOnClickListener(v -> runNormalAction(action));
        parent.addView(btn);
    }

    private Button makeSmallButton(Context ctx, String label, String hexBg, String hexStroke, boolean bold) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setTextColor(Color.WHITE);
        b.setBackground(makeRoundedDrawable(hexBg, hexStroke, 8, 1, ctx));
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(ctx, 30));
        lp.setMarginStart(dp(ctx, 5));
        b.setLayoutParams(lp);
        int hp = dp(ctx, 10);
        b.setPadding(hp, 0, hp, 0);
        return b;
    }

    private GradientDrawable makeRoundedDrawable(String hexBg, String hexStroke, int radiusDp, int strokeDp, Context ctx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hexBg));
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0) {
            gd.setStroke(dp(ctx, strokeDp), Color.parseColor(hexStroke));
        }
        return gd;
    }

    private GradientDrawable makeTopSheetDrawable(String hexBg, String hexStroke, int topRadiusDp, Context ctx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hexBg));
        float r = dp(ctx, topRadiusDp);
        gd.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        gd.setStroke(2, Color.parseColor(hexStroke));
        return gd;
    }

    private int dp(Context ctx, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics());
    }
}
