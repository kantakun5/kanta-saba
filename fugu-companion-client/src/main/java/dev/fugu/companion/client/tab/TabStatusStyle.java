package dev.fugu.companion.client.tab;

import java.util.function.ToIntFunction;

/**
 * One place for the fixed-width status bracket in the Companion rows.
 *
 * <p>The bracket's inner width is the widest status label measured with the real font, so Japanese
 * ({@code 離席}) and Latin ({@code online}) share the same bracket width and the label is centered by
 * pixel width, not by spaces. The server-side TAB can only approximate this with full-width spaces
 * (see {@code TabFieldText.fixedStatus}); pixel identity across different fonts is not guaranteed.
 */
public final class TabStatusStyle {
    public static final int PADDING = 3;

    public enum Status {
        ONLINE,
        IDLE,
        DND,
        OFFLINE,
        HIDDEN,
        UNKNOWN
    }

    public record Style(Status status, String label, int color, int bracketColor) {}

    private TabStatusStyle() {}

    public static Style fromLabel(String raw) {
        String label = TabFieldText.statusLabel(raw);
        return switch (label) {
            case TabFieldText.STATUS_ONLINE ->
                    new Style(Status.ONLINE, label, 0xFF55FF55, 0xFF555555);
            case TabFieldText.STATUS_IDLE ->
                    new Style(Status.IDLE, label, 0xFFFFD24A, 0xFF555555);
            case TabFieldText.STATUS_DND ->
                    new Style(Status.DND, label, 0xFFFF6464, 0xFF555555);
            case TabFieldText.STATUS_OFFLINE ->
                    new Style(Status.OFFLINE, label, 0xFFAAAAAA, 0xFF555555);
            case TabFieldText.STATUS_HIDDEN ->
                    new Style(Status.HIDDEN, label, 0xFF888888, 0xFF4A4A4A);
            default -> new Style(Status.UNKNOWN, TabFieldText.STATUS_UNKNOWN, 0xFF888888, 0xFF4A4A4A);
        };
    }

    /** Width of the label area: widest label + padding on both sides. */
    public static int innerWidth(ToIntFunction<String> stringWidth) {
        int widest = 0;
        for (String label :
                new String[] {
                    TabFieldText.STATUS_ONLINE,
                    TabFieldText.STATUS_IDLE,
                    TabFieldText.STATUS_DND,
                    TabFieldText.STATUS_OFFLINE,
                    TabFieldText.STATUS_HIDDEN,
                    TabFieldText.STATUS_UNKNOWN
                }) {
            widest = Math.max(widest, stringWidth.applyAsInt(label));
        }
        return Math.max(18, widest + PADDING * 2);
    }

    public static int bracketWidth(int leftWidth, int innerWidth, int rightWidth) {
        return leftWidth + innerWidth + rightWidth;
    }

    /** Label x so that the label is centered inside the fixed inner area. */
    public static int labelX(int bracketX, int leftWidth, int innerWidth, int labelWidth) {
        int offset = Math.max(0, (innerWidth - labelWidth) / 2);
        return bracketX + leftWidth + offset;
    }

    public static int bracketRightX(int bracketX, int leftWidth, int innerWidth) {
        return bracketX + leftWidth + innerWidth;
    }
}
