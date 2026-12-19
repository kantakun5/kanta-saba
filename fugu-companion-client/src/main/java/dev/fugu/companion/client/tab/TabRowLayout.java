package dev.fugu.companion.client.tab;

/**
 * Fixed left edges inside one player-list cell. Every row uses the same face x, bracket x and
 * text x (plus the same column fractions), so a longer status label or a longer name cannot shift
 * the next column.
 *
 * <p>Coordinates are relative to the cell origin: vanilla draws the face in the first 9px and starts
 * the row text right of it, so the captured row rect (taken at the text x) is shifted back with
 * {@link #cellX(int, boolean)} before use.
 *
 * <p>Pure integers for unit tests; the screen supplies the real column width and the font-derived
 * bracket width.
 */
public final class TabRowLayout {
    public record Columns(
            int nameX,
            int nameWidth,
            int classX,
            int classWidth,
            int jobsX,
            int jobsWidth,
            int coordsX,
            int coordsWidth) {}

    public static final int FACE_WIDTH = 8;
    public static final int FACE_GAP = 2;
    public static final int BRACKET_GAP = 4;
    public static final int MIN_COLUMNS_WIDTH = 150;
    /** Vanilla draws the face in this slot, and starts the row text right of it. */
    public static final int VANILLA_FACE_SLOT = 9;
    /** Vanilla row pitch when the next row cannot be measured. */
    public static final int DEFAULT_ROW_PITCH = 9;
    /** The row text is painted one pixel below its band top (same for every row). */
    public static final int TEXT_OFFSET_Y = 1;

    private TabRowLayout() {}

    /** Row cell origin. Online vanilla rows are captured at the text x, 9px right of the cell. */
    public static int cellX(int textX, boolean vanillaFace) {
        return vanillaFace ? textX - VANILLA_FACE_SLOT : textX;
    }

    /**
     * Converts a captured row to the cell that will be drawn.
     *
     * <p>Online vanilla draws the face in the 9px slot and reports the text x, so the cell starts 9px
     * left of the capture; offline the capture is already the cell. The returned rect therefore
     * starts exactly where the one face is drawn, which keeps the face single and means hover, the
     * outline and the drawn pixels all share one rectangle.
     */
    public static TabRowRect cellRect(TabRowRect row, boolean vanillaFace) {
        int cellX = cellX(row.x(), vanillaFace);
        return cellX == row.x()
                ? row
                : new TabRowRect(
                        row.id(),
                        row.displayName(),
                        row.plainName(),
                        cellX,
                        row.y(),
                        row.width(),
                        row.height());
    }

    public static int faceX(int cellX) {
        return cellX;
    }

    /**
     * One band per row: {@code x}/{@code y} untouched, height = the distance to the next row in the
     * same column (or {@link #DEFAULT_ROW_PITCH}). This is the only rectangle used for covering,
     * drawing, hover, the outline and the click, so a painted row and its clickable band can never
     * differ. The last row keeps at least {@link #DEFAULT_ROW_PITCH} so the last text line is
     * clickable too.
     */
    public static java.util.List<TabRowRect> normalizeBands(java.util.List<TabRowRect> rows) {
        if (rows == null || rows.isEmpty()) {
            return java.util.List.of();
        }
        java.util.List<TabRowRect> sorted = new java.util.ArrayList<>(rows);
        sorted.sort(
                java.util.Comparator.comparingInt(TabRowRect::x)
                        .thenComparingInt(TabRowRect::y));
        java.util.List<TabRowRect> out = new java.util.ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            TabRowRect row = sorted.get(i);
            int pitch = DEFAULT_ROW_PITCH;
            for (int j = i + 1; j < sorted.size(); j++) {
                TabRowRect next = sorted.get(j);
                if (next.x() == row.x() && next.y() > row.y()) {
                    pitch = Math.max(1, next.y() - row.y());
                    break;
                }
            }
            int height = Math.max(Math.max(1, row.height()), pitch);
            out.add(
                    height == row.height()
                            ? row
                            : new TabRowRect(
                                    row.id(),
                                    row.displayName(),
                                    row.plainName(),
                                    row.x(),
                                    row.y(),
                                    row.width(),
                                    height));
        }
        return out;
    }

    public static int bracketX(int cellX) {
        return cellX + FACE_WIDTH + FACE_GAP;
    }

    public static int textX(int cellX, int bracketWidth) {
        return bracketX(cellX) + bracketWidth + BRACKET_GAP;
    }

    /**
     * Fixed four-column layout with content-aware widths.
     *
     * <p>R4 cut the public coordinates at 640x360: the old fractions gave the last column only ~20%
     * of the cell even when it held a 20-character coordinate string. Each column now asks for the
     * width its own text needs; when the cell is too narrow the columns shrink towards their
     * minimums in proportion to that need, so the longest field (the coordinates) keeps the most
     * space. Nothing is negative and the sum never exceeds the cell.
     *
     * @return null when the available width is too small for fixed columns (caller falls back).
     */
    public static Columns columns(
            int textX, int maxX, int nameWant, int classWant, int jobsWant, int coordsWant) {
        int available = maxX - textX;
        if (available < MIN_COLUMNS_WIDTH) {
            return null;
        }
        int[] want = {
            Math.max(1, nameWant), Math.max(1, classWant), Math.max(1, jobsWant), Math.max(1, coordsWant)
        };
        int[] min = {NAME_MIN, CLASS_MIN, JOBS_MIN, COORDS_MIN};
        int minSum = NAME_MIN + CLASS_MIN + JOBS_MIN + COORDS_MIN;
        if (available < minSum) {
            return null;
        }
        int[] width = new int[4];
        int wantSum = 0;
        for (int i = 0; i < 4; i++) {
            width[i] = Math.min(want[i], available);
            wantSum += width[i];
        }
        if (wantSum <= available) {
            // Everything fits: give the spare to the coordinates (the last column) so it is never
            // artificially short.
            width[3] += available - wantSum;
        } else {
            int extra = available - minSum;
            int wantExtra = Math.max(1, wantSum - minSum);
            int used = 0;
            for (int i = 0; i < 4; i++) {
                int room = Math.max(0, width[i] - min[i]);
                width[i] = min[i] + (int) ((long) room * extra / wantExtra);
                used += width[i];
            }
            // Any rounding remainder goes to the coordinates column.
            width[3] += available - used;
        }
        int classX = textX + width[0];
        int jobsX = classX + width[1];
        int coordsX = jobsX + width[2];
        return new Columns(
                textX,
                Math.max(0, width[0] - 4),
                classX,
                Math.max(0, width[1] - 3),
                jobsX,
                Math.max(0, width[2] - 3),
                coordsX,
                Math.max(0, maxX - coordsX));
    }

    /**
     * Old fraction layout kept for callers that have no measured text; the screen uses the
     * content-aware overload.
     */
    public static Columns columns(int textX, int maxX) {
        int available = maxX - textX;
        return columns(
                textX,
                maxX,
                Math.max(40, available * 30 / 100),
                Math.max(28, available * 16 / 100),
                Math.max(28, available * 20 / 100),
                Math.max(28, available * 20 / 100));
    }

    /**
     * Drops the world name only when the full coordinates cannot fit: {@code world 29999900 -60
     * 29999900} becomes {@code 29999900 -60 29999900}, so the numbers (the part the design keeps)
     * survive instead of being cut. Text without a space (e.g. {@code 非公開}) is unchanged.
     */
    public static String compactCoordinates(
            String value, int width, java.util.function.ToIntFunction<String> widthOf) {
        if (value == null || value.isEmpty() || width <= 0) {
            return value == null ? "" : value;
        }
        if (widthOf.applyAsInt(value) <= width) {
            return value;
        }
        int space = value.indexOf(' ');
        if (space <= 0) {
            return value;
        }
        String rest = value.substring(space + 1).strip();
        return rest.isEmpty() ? value : rest;
    }

    public static final int NAME_MIN = 40;
    public static final int CLASS_MIN = 26;
    public static final int JOBS_MIN = 26;
    public static final int COORDS_MIN = 22;
}
