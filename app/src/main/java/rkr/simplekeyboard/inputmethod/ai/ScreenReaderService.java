package rkr.simplekeyboard.inputmethod.ai;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ScreenReaderService extends AccessibilityService {
    public interface ScreenChangeListener {
        void onScreenContentChanged();
    }

    public interface ScreenImageCallback {
        void onImageCaptured(byte[] jpegBytes);
        void onError(String message);
    }

    private static final String SELF_PKG = "rkr.simplekeyboard.inputmethod";
    private static final int MAX_NODES_TRAVERSE = 2500;
    private static final int MAX_CAPTURED_CHARS = 20000;
    private static final int MAX_SCREENSHOT_DIM_PX = 1440;
    private static final int SCREENSHOT_JPEG_QUALITY = 82;

    private static final Pattern QUESTION_NUM_PATTERN = Pattern.compile(
            "^(?:soal\\s*|no\\.?\\s*)?(\\d{1,3})\\s*[.):\\-]\\s*(.*)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern OPTION_PREFIX_PATTERN = Pattern.compile("^[A-Fa-f][.)]\\s+.*");
    private static final Pattern STRUCT_OPTION_PATTERN = Pattern.compile("^[A-Ea-e][.)]\\s+.*");
    private static final Pattern STRUCT_NUM_PATTERN = Pattern.compile("^\\d{1,3}[.):\\-]\\s+.*");
    private static final Pattern POIN_PATTERN = Pattern.compile("^\\d+\\s*poin$");
    private static final Pattern PAGE_OF_PATTERN = Pattern.compile("^(?:halaman|page)\\s+\\d+\\s+(?:dari|of)\\s+\\d+$");
    private static final Pattern INLINE_WHITESPACE = Pattern.compile("[ \\t\\u00A0]+");

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService SCREENSHOT_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ScreenImageCapture");
        t.setDaemon(true);
        return t;
    });

    private static volatile ScreenReaderService instance;
    private static volatile ScreenChangeListener listener;

    public static void setScreenChangeListener(ScreenChangeListener l) {
        listener = l;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        ScreenChangeListener activeListener = listener;
        if (activeListener != null && event != null) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null && SELF_PKG.equals(pkg.toString())) {
                return;
            }
            int type = event.getEventType();
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    || type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
                activeListener.onScreenContentChanged();
            }
        }
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) instance = null;
    }

    public static boolean isConnected() {
        return instance != null;
    }

    public static void captureScreenImage(int cropBottomPx, ScreenImageCallback callback) {
        ScreenReaderService svc = instance;
        if (svc == null) {
            MAIN_HANDLER.post(() -> callback.onError("Aktifkan 'Simple Keyboard Screen Scanner' di Pengaturan > Aksesibilitas HP dulu."));
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            MAIN_HANDLER.post(() -> callback.onError("Scan Gambar 1-tap memerlukan Android 11 ke atas. Gunakan Scan Soal untuk teks."));
            return;
        }

        try {
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, SCREENSHOT_EXECUTOR, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult screenshot) {
                    HardwareBuffer buffer = screenshot.getHardwareBuffer();
                    ColorSpace colorSpace = screenshot.getColorSpace();
                    Bitmap hwBitmap = null;
                    Bitmap softBitmap = null;
                    Bitmap croppedBitmap = null;
                    Bitmap finalBitmap = null;
                    try {
                        if (buffer == null) {
                            MAIN_HANDLER.post(() -> callback.onError("Buffer gambar layar kosong."));
                            return;
                        }
                        hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace);
                        if (hwBitmap == null) {
                            MAIN_HANDLER.post(() -> callback.onError("Gagal membaca gambar layar."));
                            return;
                        }
                        softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false);
                        if (softBitmap == null) {
                            MAIN_HANDLER.post(() -> callback.onError("Gagal menyalin bitmap layar."));
                            return;
                        }

                        int w = softBitmap.getWidth();
                        int h = softBitmap.getHeight();
                        int cropH = h;
                        if (cropBottomPx > 0 && cropBottomPx < (int) (h * 0.78f)) {
                            cropH = Math.max(120, h - cropBottomPx);
                        }
                        croppedBitmap = (cropH < h)
                                ? Bitmap.createBitmap(softBitmap, 0, 0, w, cropH)
                                : softBitmap;

                        int cw = croppedBitmap.getWidth();
                        int ch = croppedBitmap.getHeight();
                        int maxSide = Math.max(cw, ch);
                        if (maxSide > MAX_SCREENSHOT_DIM_PX) {
                            float scale = (float) MAX_SCREENSHOT_DIM_PX / maxSide;
                            int targetW = Math.max(1, Math.round(cw * scale));
                            int targetH = Math.max(1, Math.round(ch * scale));
                            finalBitmap = Bitmap.createScaledBitmap(croppedBitmap, targetW, targetH, true);
                        } else {
                            finalBitmap = croppedBitmap;
                        }

                        ByteArrayOutputStream baos = new ByteArrayOutputStream(96 * 1024);
                        finalBitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, baos);
                        final byte[] jpegBytes = baos.toByteArray();
                        MAIN_HANDLER.post(() -> callback.onImageCaptured(jpegBytes));
                    } catch (Throwable t) {
                        MAIN_HANDLER.post(() -> callback.onError("Gagal memproses gambar layar."));
                    } finally {
                        if (finalBitmap != null && finalBitmap != croppedBitmap && finalBitmap != softBitmap && !finalBitmap.isRecycled()) {
                            finalBitmap.recycle();
                        }
                        if (croppedBitmap != null && croppedBitmap != softBitmap && !croppedBitmap.isRecycled()) {
                            croppedBitmap.recycle();
                        }
                        if (softBitmap != null && !softBitmap.isRecycled()) {
                            softBitmap.recycle();
                        }
                        if (hwBitmap != null && !hwBitmap.isRecycled()) {
                            hwBitmap.recycle();
                        }
                        if (buffer != null) {
                            try {
                                buffer.close();
                            } catch (Exception ignored) {}
                        }
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    String reason;
                    if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                        reason = "Izin screenshot belum aktif. Matikan lalu aktifkan ulang Screen Scanner di Aksesibilitas.";
                    } else if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        reason = "Terlalu cepat. Tunggu 1 detik lalu tekan Scan Gambar lagi.";
                    } else if (errorCode == 6) {
                        reason = "Halaman ini memblokir tangkapan layar (layar terproteksi).";
                    } else {
                        reason = "Gagal memindai gambar layar (kode " + errorCode + ").";
                    }
                    MAIN_HANDLER.post(() -> callback.onError(reason));
                }
            });
        } catch (Throwable t) {
            MAIN_HANDLER.post(() -> callback.onError("Scan Gambar tidak didukung di perangkat ini."));
        }
    }

    public static String captureScreenText() {
        ScreenReaderService svc = instance;
        if (svc == null) return "";
        List<String> lines = new ArrayList<>(64);
        int[] state = new int[]{0, 0}; // [0]=visitedNodes, [1]=totalChars

        List<AccessibilityWindowInfo> windows = svc.getWindows();
        if (windows != null) {
            for (AccessibilityWindowInfo win : windows) {
                if (win == null) continue;
                int type = win.getType();
                if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                        || type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                    continue;
                }
                AccessibilityNodeInfo root = win.getRoot();
                if (root != null) {
                    try {
                        CharSequence pkg = root.getPackageName();
                        if (pkg != null && !SELF_PKG.equals(pkg.toString())) {
                            root.refresh();
                            String[] lastTypeTag = new String[]{""};
                            collectAllPageNodes(root, lastTypeTag, state, lines);
                        }
                    } finally {
                        safeRecycle(root);
                    }
                }
            }
        }

        if (lines.isEmpty()) {
            AccessibilityNodeInfo activeRoot = svc.getRootInActiveWindow();
            if (activeRoot != null) {
                try {
                    CharSequence pkg = activeRoot.getPackageName();
                    if (pkg == null || !SELF_PKG.equals(pkg.toString())) {
                        activeRoot.refresh();
                        String[] lastTypeTag = new String[]{""};
                        collectAllPageNodes(activeRoot, lastTypeTag, state, lines);
                    }
                } finally {
                    safeRecycle(activeRoot);
                }
            }
        }

        StringBuilder sb = new StringBuilder(Math.min(4096, state[1] + 64));
        Set<String> seenNonStructured = new HashSet<>();
        String prev = "";
        for (String line : lines) {
            if (line.equals(prev)) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            boolean isStructured = line.startsWith("[SOAL NOMOR ")
                    || line.startsWith("[TIPE:")
                    || line.startsWith("[OPSI]")
                    || "benar".equals(lower)
                    || "salah".equals(lower)
                    || "true".equals(lower)
                    || "false".equals(lower)
                    || STRUCT_OPTION_PATTERN.matcher(line).matches()
                    || STRUCT_NUM_PATTERN.matcher(line).matches();
            if (!isStructured) {
                if (!seenNonStructured.add(lower)) continue;
            }
            prev = line;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    private static String normalizeNodeString(CharSequence cs) {
        if (cs == null) return "";
        return INLINE_WHITESPACE.matcher(cs.toString()).replaceAll(" ").trim();
    }

    private static String detectElementTypeTag(AccessibilityNodeInfo node, String clsLower) {
        String roleDesc = "";
        Bundle extras = node.getExtras();
        if (extras != null) {
            CharSequence rd = extras.getCharSequence("AccessibilityNodeInfo.roleDescription");
            if (rd != null) roleDesc = rd.toString().toLowerCase(Locale.ROOT);
        }

        if (clsLower.contains("checkbox") || roleDesc.contains("check box") || roleDesc.contains("kotak centang")) {
            return "[TIPE: KOTAK CENTANG / PGK]";
        }
        if (clsLower.contains("radiobutton") || roleDesc.contains("radio button") || roleDesc.contains("tombol radio")) {
            return "[TIPE: BULAT / PG-BENAR-SALAH]";
        }
        if (clsLower.contains("spinner") || clsLower.contains("autocompletetextview")
                || clsLower.contains("gridview") || clsLower.contains("tablelayout")
                || roleDesc.contains("drop down") || roleDesc.contains("dropdown")
                || roleDesc.contains("combobox") || roleDesc.contains("daftar pilihan")) {
            return "[TIPE: MENJODOHKAN / DROPDOWN]";
        }
        if (node.isEditable() || clsLower.contains("edittext")) {
            return node.isMultiLine()
                    ? "[TIPE: PARAGRAF / ISIAN-URAIAN]"
                    : "[TIPE: JAWABAN SINGKAT / ISIAN]";
        }
        return "";
    }

    private static boolean collectAllPageNodes(
            AccessibilityNodeInfo node,
            String[] lastTypeTag,
            int[] state,
            List<String> out
    ) {
        if (node == null) return false;
        if (state[0] >= MAX_NODES_TRAVERSE || state[1] >= MAX_CAPTURED_CHARS) return true;
        state[0]++;

        CharSequence clsCs = node.getClassName();
        String cls = clsCs != null ? clsCs.toString().toLowerCase(Locale.ROOT) : "";
        boolean isImg = cls.contains("image") || cls.contains("svg") || cls.contains("canvas");
        String uiTypeTag = detectElementTypeTag(node, cls);

        String textStr = normalizeNodeString(node.getText());
        String descStr = normalizeNodeString(node.getContentDescription());
        String tooltipStr = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                ? normalizeNodeString(node.getTooltipText())
                : "";

        if (!uiTypeTag.isEmpty() && !uiTypeTag.equals(lastTypeTag[0])) {
            lastTypeTag[0] = uiTypeTag;
            out.add(uiTypeTag);
            state[1] += uiTypeTag.length();
        }

        boolean isSelectableOption = "[TIPE: BULAT / PG-BENAR-SALAH]".equals(uiTypeTag)
                || "[TIPE: KOTAK CENTANG / PGK]".equals(uiTypeTag);

        if (!textStr.isEmpty() && !isNoiseUiText(textStr)) {
            String candidate = isSelectableOption
                    && !OPTION_PREFIX_PATTERN.matcher(textStr).matches()
                    && !QUESTION_NUM_PATTERN.matcher(textStr).matches()
                    ? "[OPSI] " + textStr
                    : textStr;
            appendFormattedLine(out, candidate, lastTypeTag, state);
        }
        if (!descStr.isEmpty() && !descStr.equals(textStr) && !isNoiseUiText(descStr)) {
            appendFormattedLine(out, isImg ? "[Gambar Soal]: " + descStr : descStr, lastTypeTag, state);
        }
        if (!tooltipStr.isEmpty() && !tooltipStr.equals(textStr) && !tooltipStr.equals(descStr) && !isNoiseUiText(tooltipStr)) {
            appendFormattedLine(out, "[Keterangan Gambar]: " + tooltipStr, lastTypeTag, state);
        }

        if (state[1] >= MAX_CAPTURED_CHARS) return true;

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    if (collectAllPageNodes(child, lastTypeTag, state, out)) {
                        return true;
                    }
                } finally {
                    safeRecycle(child);
                }
            }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private static void safeRecycle(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                node.recycle();
            } catch (Exception ignored) {}
        }
    }

    private static void appendFormattedLine(List<String> out, String rawLine, String[] lastTypeTag, int[] state) {
        Matcher m = QUESTION_NUM_PATTERN.matcher(rawLine);
        String formatted;
        if (m.matches()) {
            String qNum = m.group(1);
            String rest = m.group(2) != null ? m.group(2).trim() : "";
            lastTypeTag[0] = "";
            formatted = "[SOAL NOMOR " + qNum + "] " + qNum + ". " + rest;
        } else {
            formatted = rawLine;
        }
        out.add(formatted);
        state[1] += formatted.length() + 1;
    }

    private static boolean isNoiseUiText(String s) {
        String lower = s.toLowerCase(Locale.ROOT).trim();
        return "cari di halaman".equals(lower)
                || "pertanyaan ini wajib diisi".equals(lower)
                || "wajib diisi".equals(lower)
                || "opsional".equals(lower)
                || "batalkan pilihan".equals(lower)
                || "hapus pilihan".equals(lower)
                || "clear selection".equals(lower)
                || "kirim".equals(lower)
                || "submit".equals(lower)
                || "berikutnya".equals(lower)
                || "selanjutnya".equals(lower)
                || "kembali".equals(lower)
                || "next".equals(lower)
                || "back".equals(lower)
                || "lihat skor".equals(lower)
                || "kosongkan formulir".equals(lower)
                || "jawaban anda".equals(lower)
                || POIN_PATTERN.matcher(lower).matches()
                || PAGE_OF_PATTERN.matcher(lower).matches();
    }
}
