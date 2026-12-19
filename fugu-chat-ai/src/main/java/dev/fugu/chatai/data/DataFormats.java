package dev.fugu.chatai.data;

import java.util.List;
import java.util.Locale;

/** Shared rendering helpers for snapshot sections: unavailable/unconfirmed are never zero. */
public final class DataFormats {

    public static final String UNAVAILABLE_TEXT = "（取得できませんでした）";
    public static final String UNCONFIRMED_TEXT = "（未確認）";

    public DataFormats() {}

    /** Locale-stable grouped decimal rendering (for example {@code 1,234}). */
    public static String formatInt(long value) {
        return String.format(Locale.US, "%,d", value);
    }

    /** Remaining-to-next formatted, or {@link #UNCONFIRMED_TEXT} when unknown/maxed. */
    public static String formatRemaining(Long remaining) {
        return remaining == null ? UNCONFIRMED_TEXT : formatInt(remaining.longValue());
    }

    /**
     * One section heading plus its typed lines, or the unavailable marker. When the section
     * is available but has no lines, only the heading is rendered (no invented zero rows).
     */
    public static String section(String heading, List<String> lines, boolean available) {
        String head = heading == null ? "" : heading;
        if (!available) {
            return head + "\n" + UNAVAILABLE_TEXT;
        }
        if (lines == null || lines.isEmpty()) {
            return head;
        }
        StringBuilder out = new StringBuilder(head);
        for (String line : lines) {
            out.append('\n').append(line == null ? "" : line);
        }
        return out.toString();
    }
}
