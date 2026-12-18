package dev.fugu.companion.client.tab;

import java.util.ArrayList;
import java.util.List;

/**
 * Content-driven vertical flow for the detail view (B-135 R3 fix).
 *
 * <p>R3's 640x360 detail drew every field at a fixed 9px pitch and trimmed the value blindly, so long
 * Japanese labels, UUIDs, coordinates and money overlapped each other and the notice/search rows.
 * This class places each field from the height of its <em>actual</em> wrapped value lines, so a long
 * value takes two or three lines and pushes the following fields down instead of colliding.
 *
 * <p>Pure integers: the caller wraps the values with the real font width and passes the resulting
 * lines. Nothing here knows about Minecraft.
 */
public final class TabDetailFlow {
    public static final int LINE = 9;
    public static final int FIELD_GAP = 2;

    /** One field with its value already wrapped to the value column width. */
    public record Entry(String label, List<String> valueLines) {
        public Entry {
            valueLines = valueLines == null || valueLines.isEmpty() ? List.of("") : List.copyOf(valueLines);
        }

        public static Entry of(String label, String value) {
            return new Entry(label, List.of(value == null ? "" : value));
        }
    }

    /**
     * @param labelY where the label is drawn (same as {@code y} unless stacked)
     * @param valueY where the first value line is drawn
     * @param height the full height this field occupies, including {@link #FIELD_GAP}
     */
    public record Row(int y, int labelY, int valueY, Entry entry, int height) {}

    /**
     * @param height the used height from {@code top}
     * @param hidden fields that did not fit (the caller shows "他 N 項目")
     */
    public record Result(List<Row> rows, int height, int hidden) {
        public Result {
            rows = List.copyOf(rows);
        }
    }

    private TabDetailFlow() {}

    /**
     * @param stacked true when the label goes on its own line (narrow detail panel) instead of a
     *     left label column; labels never overlap their value in either mode
     * @param maxHeight how much vertical room the content area has
     */
    public static Result layout(
            List<Entry> entries, int top, int maxHeight, boolean stacked) {
        if (entries == null || entries.isEmpty()) {
            return new Result(List.of(), 0, 0);
        }
        int limit = Math.max(0, maxHeight);
        List<Row> rows = new ArrayList<>(entries.size());
        int y = top;
        int hidden = 0;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            int lines = Math.max(1, entry.valueLines().size());
            int height = lines * LINE + FIELD_GAP + (stacked ? LINE : 0);
            if (y - top + height > limit) {
                hidden = entries.size() - i;
                break;
            }
            int labelY = y;
            int valueY = stacked ? y + LINE : y;
            rows.add(new Row(y, labelY, valueY, entry, height));
            y += height;
        }
        return new Result(rows, y - top, hidden);
    }
}
