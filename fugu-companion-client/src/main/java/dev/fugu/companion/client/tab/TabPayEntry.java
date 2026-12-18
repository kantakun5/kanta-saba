package dev.fugu.companion.client.tab;

/**
 * Input hygiene and provisional copy for the B-136 pay entry.
 *
 * <p>This is <b>not</b> an amount parser or a payment implementation. It only keeps the text field
 * to digits and one decimal point so a typo cannot become a command with spaces; the server's
 * {@code PayService} decides the exact amount rules (scale, limits, balance, directory) and owns the
 * 3-second intent and the final confirmation GUI.
 *
 * <p>B-215R Phase 1: {@code /pay} is not shipped, so {@link TabOverlayState#payUsable()} stays
 * {@code false} and this entry (its labels/notes/input hygiene) is retained only as the Phase 2
 * contract — it is never reachable from Phase 1 UI/state.
 */
public final class TabPayEntry {
    /** {@code 1000000.00} is 10 characters. */
    public static final int MAX_AMOUNT_CHARS = 10;

    public static final String PROMPT = "送金額（コイン）: ";
    public static final String HINT = "数字と . のみ / Altを離して入力 / Enter で3秒後の最終確認へ / Esc で取消";
    public static final String CONFIRM_LABEL = "この金額で確認へ";
    public static final String ENTRY_LABEL = "送金画面へ";
    public static final String OFFLINE_NOTE = "オフラインの相手です（索引にある場合だけ送金できます）";
    public static final String UNAVAILABLE_NOTE = "このサーバーでは /pay が利用できません";

    private TabPayEntry() {}

    public static boolean accepts(char c, String current) {
        if (current == null) {
            return false;
        }
        if (current.length() >= MAX_AMOUNT_CHARS) {
            return false;
        }
        if (c >= '0' && c <= '9') {
            return true;
        }
        return c == '.' && current.length() > 0 && current.indexOf('.') < 0;
    }

    public static String append(String current, char c) {
        String base = current == null ? "" : current;
        return accepts(c, base) ? base + c : base;
    }

    public static String backspace(String current) {
        if (current == null || current.isEmpty()) {
            return "";
        }
        return current.substring(0, current.length() - 1);
    }
}
