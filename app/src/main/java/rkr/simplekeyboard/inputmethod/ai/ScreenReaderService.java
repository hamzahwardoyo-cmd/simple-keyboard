package rkr.simplekeyboard.inputmethod.ai;

import android.accessibilityservice.AccessibilityService;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ScreenReaderService extends AccessibilityService {
    public interface ScreenChangeListener {
        void onScreenContentChanged();
    }

    private static final int MAX_NODES_TRAVERSE = 2500;
    private static final int MAX_CAPTURED_CHARS = 20000;
    private static final Pattern QUESTION_NUM_PATTERN = Pattern.compile("^(?:soal\\s*|no\\.?\\s*)?(\\d{1,3})\\s*[.):\\-]\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static ScreenReaderService instance;
    private static ScreenChangeListener listener;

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
        if (listener != null && event != null) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null && "rkr.simplekeyboard.inputmethod".equals(pkg.toString())) {
                return;
            }
            int type = event.getEventType();
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    || type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
                listener.onScreenContentChanged();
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

    public static String captureScreenText() {
        if (instance == null) return "";
        List<String> lines = new ArrayList<>();
        int[] state = new int[]{0, 0}; // [0]=visitedNodes, [1]=totalChars

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            List<AccessibilityWindowInfo> windows = instance.getWindows();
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
                        CharSequence pkg = root.getPackageName();
                        if (pkg != null && !"rkr.simplekeyboard.inputmethod".equals(pkg.toString())) {
                            root.refresh();
                            String[] lastTypeTag = new String[]{""};
                            collectAllPageNodes(root, lastTypeTag, state, lines);
                        }
                    }
                }
            }
        }

        if (lines.isEmpty()) {
            AccessibilityNodeInfo activeRoot = instance.getRootInActiveWindow();
            if (activeRoot != null) {
                CharSequence pkg = activeRoot.getPackageName();
                if (pkg == null || !"rkr.simplekeyboard.inputmethod".equals(pkg.toString())) {
                    activeRoot.refresh();
                    String[] lastTypeTag = new String[]{""};
                    collectAllPageNodes(activeRoot, lastTypeTag, state, lines);
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        java.util.Set<String> seenNonStructured = new java.util.HashSet<>();
        String prev = "";
        for (String line : lines) {
            if (line.equals(prev)) continue;
            String lower = line.toLowerCase(java.util.Locale.ROOT);
            boolean isStructured = line.startsWith("[SOAL NOMOR ")
                    || line.startsWith("[TIPE:")
                    || line.startsWith("[OPSI]")
                    || lower.equals("benar")
                    || lower.equals("salah")
                    || lower.equals("true")
                    || lower.equals("false")
                    || line.matches("^[A-Ea-e][.)]\\s+.*")
                    || line.matches("^\\d{1,3}[.):\\-]\\s+.*");
            if (!isStructured) {
                if (seenNonStructured.contains(lower)) continue;
                seenNonStructured.add(lower);
            }
            prev = line;
            if (sb.length() > 0) sb.append("\n");
            sb.append(line);
        }
        return sb.toString();
    }

    private static String detectElementTypeTag(AccessibilityNodeInfo node, String clsLower) {
        String roleDesc = "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            Bundle extras = node.getExtras();
            if (extras != null) {
                CharSequence rd = extras.getCharSequence("AccessibilityNodeInfo.roleDescription");
                if (rd != null) roleDesc = rd.toString().toLowerCase();
            }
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
            if (node.isMultiLine()) {
                return "[TIPE: PARAGRAF / ISIAN-URAIAN]";
            } else {
                return "[TIPE: JAWABAN SINGKAT / ISIAN]";
            }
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

        String cls = node.getClassName() != null ? node.getClassName().toString().toLowerCase() : "";
        boolean isImg = cls.contains("image") || cls.contains("svg") || cls.contains("canvas");
        String uiTypeTag = detectElementTypeTag(node, cls);

        String textStr = node.getText() != null ? node.getText().toString().trim() : "";
        String descStr = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
        String tooltipStr = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && node.getTooltipText() != null)
                ? node.getTooltipText().toString().trim() : "";

        if (!uiTypeTag.isEmpty() && !uiTypeTag.equals(lastTypeTag[0])) {
            lastTypeTag[0] = uiTypeTag;
            out.add(uiTypeTag);
            state[1] += uiTypeTag.length();
        }
        boolean isSelectableOption = "[TIPE: BULAT / PG-BENAR-SALAH]".equals(uiTypeTag)
                || "[TIPE: KOTAK CENTANG / PGK]".equals(uiTypeTag);
        if (!textStr.isEmpty() && !isNoiseUiText(textStr)) {
            String candidate = isSelectableOption
                    && !textStr.matches("^[A-Fa-f][.)]\\s+.*")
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
                if (collectAllPageNodes(child, lastTypeTag, state, out)) {
                    return true;
                }
            }
        }
        return false;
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
        String lower = s.toLowerCase(java.util.Locale.ROOT).trim();
        return lower.equals("cari di halaman")
                || lower.equals("pertanyaan ini wajib diisi")
                || lower.equals("wajib diisi")
                || lower.equals("opsional")
                || lower.equals("batalkan pilihan")
                || lower.equals("hapus pilihan")
                || lower.equals("clear selection")
                || lower.equals("kirim")
                || lower.equals("submit")
                || lower.equals("berikutnya")
                || lower.equals("selanjutnya")
                || lower.equals("kembali")
                || lower.equals("next")
                || lower.equals("back")
                || lower.equals("lihat skor")
                || lower.equals("kosongkan formulir")
                || lower.equals("jawaban anda")
                || lower.matches("^\\d+\\s*poin$")
                || lower.matches("^(?:halaman|page)\\s+\\d+\\s+(?:dari|of)\\s+\\d+$");
    }
}
