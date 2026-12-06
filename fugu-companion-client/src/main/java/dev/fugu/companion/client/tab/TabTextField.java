package dev.fugu.companion.client.tab;

import java.util.function.ToIntFunction;

/**
 * Horizontal scrolling for the custom search field (no EditBox). The value is never truncated; only
 * the drawn window moves so the caret stays visible. Used for 36-character UUIDs and pastes.
 */
public final class TabTextField {
    public static final String CARET = "_";

    public record View(String text, boolean clippedLeft, boolean clippedRight) {
        public String display() {
            return (clippedLeft ? "…" : "") + text + (clippedRight ? "…" : "");
        }
    }

    private TabTextField() {}

    public static View view(
            String text, int cursor, int maxWidth, ToIntFunction<String> stringWidth) {
        String base = text == null ? "" : text;
        int at = Math.max(0, Math.min(cursor, base.length()));
        String withCaret = base.substring(0, at) + CARET + base.substring(at);
        if (maxWidth <= 0) {
            return new View("", false, false);
        }
        if (stringWidth.applyAsInt(withCaret) <= maxWidth) {
            return new View(withCaret, false, false);
        }
        int start = at;
        int end = at;
        String current = CARET;
        int ellipsis = stringWidth.applyAsInt("…");
        boolean canLeft = start > 0;
        boolean canRight = end < base.length();
        while (true) {
            boolean grew = false;
            if (canLeft) {
                String next = base.charAt(start - 1) + current;
                int reserve =
                        (start - 1 > 0 ? ellipsis : 0)
                                + (end < base.length() ? ellipsis : 0);
                if (stringWidth.applyAsInt(next) + reserve <= maxWidth) {
                    current = next;
                    start--;
                    grew = true;
                    canLeft = start > 0;
                } else {
                    canLeft = false;
                }
            }
            if (canRight) {
                String next = current + base.charAt(end);
                int reserve =
                        (start > 0 ? ellipsis : 0)
                                + (end + 1 < base.length() ? ellipsis : 0);
                if (stringWidth.applyAsInt(next) + reserve <= maxWidth) {
                    current = next;
                    end++;
                    grew = true;
                    canRight = end < base.length();
                } else {
                    canRight = false;
                }
            }
            if (!grew) {
                break;
            }
        }
        return new View(current, start > 0, end < base.length());
    }

    /** Inserts text at the caret, ignoring characters beyond {@code maxChars}. @return new caret. */
    public static int insert(StringBuilder text, int cursor, String value, int maxChars) {
        if (text == null || value == null) {
            return Math.max(0, cursor);
        }
        int at = Math.max(0, Math.min(cursor, text.length()));
        int inserted = 0;
        for (int i = 0; i < value.length() && text.length() < maxChars; i++) {
            char c = value.charAt(i);
            if (!allowed(c)) {
                continue;
            }
            text.insert(at + inserted, c);
            inserted++;
        }
        return at + inserted;
    }

    public static boolean allowed(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
    }
}
