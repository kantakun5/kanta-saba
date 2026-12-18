package dev.fugu.companion.fabric.client.tab;

import dev.fugu.companion.client.tab.TabFieldText;

/**
 * Parses the server row remainder ({@code name [class] [jobs] [coords]}) so the Companion can put
 * each field at a fixed left edge with the real font width. The server prefix/status is already
 * removed by {@link TabRowText}.
 *
 * <p>The scan is deliberately tolerant: literal legacy colour codes are removed first, and each
 * field is located by the next {@code '['} rather than by "exactly one space". TAB builds the row
 * from several properties, so any stray character between two brackets (an unparsed {@code &8}, a
 * non-breaking space, a reset) used to stop the scan and silently drop Jobs and the coordinates.
 * Now the scan skips such characters and still finds every bracket.
 *
 * <p>If the row does not use this shape, {@code ok=false} and the caller draws the original
 * remainder as-is; if only some brackets are present, {@link Columns#complete()} is false and the
 * caller again keeps every character instead of dropping the missing fields.
 */
public final class TabRowColumns {
    public record Field(String text, boolean bracketed) {
        public static final Field EMPTY = new Field("", false);

        public boolean hasText() {
            return !text.isEmpty();
        }
    }

    public record Columns(String name, Field combatClass, Field jobs, Field coordinates, boolean ok) {
        /** True only when all three bracketed fields were found. */
        public boolean complete() {
            return combatClass.bracketed() && jobs.bracketed() && coordinates.bracketed();
        }
    }

    private static final int MAX_SCAN = 512;

    private TabRowColumns() {}

    public static Columns parse(String remainder) {
        String cleaned =
                TabFieldText.stripLegacy(remainder == null ? "" : remainder)
                        .replace('\u00a0', ' ')
                        .replace('\u3000', ' ');
        String rest = cleaned.strip();
        if (rest.isEmpty()) {
            return empty("", false);
        }
        int open = rest.indexOf('[');
        if (open < 0 || open > MAX_SCAN) {
            return new Columns(rest, Field.EMPTY, Field.EMPTY, Field.EMPTY, false);
        }
        String name = rest.substring(0, open).strip();
        int at = open;
        Field[] fields = new Field[3];
        for (int i = 0; i < fields.length; i++) {
            int next = rest.indexOf('[', Math.min(at, rest.length()));
            if (next < 0 || next > MAX_SCAN) {
                fields[i] = Field.EMPTY;
                continue;
            }
            int close = rest.indexOf(']', next + 1);
            if (close < 0) {
                // Unclosed: keep the visible text but do not pretend the shape is complete.
                fields[i] = new Field(rest.substring(next + 1).strip(), false);
                at = rest.length();
                continue;
            }
            fields[i] = new Field(rest.substring(next + 1, close).strip(), true);
            at = close + 1;
        }
        return new Columns(name, fields[0], fields[1], fields[2], true);
    }

    private static Columns empty(String name, boolean ok) {
        return new Columns(name, Field.EMPTY, Field.EMPTY, Field.EMPTY, ok);
    }
}
