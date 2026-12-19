package dev.fugu.chatai.data;

import java.util.List;

/** Shared rendering helpers for snapshot sections: unavailable/unconfirmed are never zero. */
public final class DataFormats {

    public static final String UNAVAILABLE_TEXT = "（取得できませんでした）";
    public static final String UNCONFIRMED_TEXT = "（未確認）";

    public DataFormats() {}

    public static String formatInt(long value) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Remaining-to-next formatted, or {@link #UNCONFIRMED_TEXT} when unknown/maxed. */
    public static String formatRemaining(Long remaining) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** One section heading plus its typed lines, or the unavailable marker. */
    public static String section(String heading, List<String> lines, boolean available) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
