package dev.fugu.companion.client.emoji;

/** Pure Java geometry and insertion parser helpers for inline chat emoji and picker UI. */
public final class EmojiPickerLayout {
    public static final String INSERTION_PREFIX = "fugu_emoji:";
    public static final int CHAT_BUTTON_WIDTH = 22;
    public static final int CHAT_BUTTON_HEIGHT = 12;

    public static final int PICKER_WIDTH = 164;
    public static final int PICKER_HEIGHT = 190;
    public static final int PICKER_COLS = 6;
    public static final int PICKER_VISIBLE_ROWS = 4;
    public static final int PICKER_CELL_SIZE = 22;
    public static final int PICKER_MAX_RECENT = 6;
    public static final int LABEL_HEIGHT = 8;

    public static final int AUTOCOMPLETE_MAX_ROWS = 6;
    public static final int AUTOCOMPLETE_ROW_HEIGHT = 16;
    public static final int AUTOCOMPLETE_WIDTH = 172;

    /** B-296 §12.3: anchored picker is invalid (NO_FIT) below this available height. */
    public static final int PICKER_MIN_AVAILABLE_HEIGHT = 120;

    private EmojiPickerLayout() {}

    public record ParsedInsertion(String id, String alias) {}

    public record Rect(int x, int y, int width, int height) {
        public boolean contains(double mx, double my) {
            return width > 0
                    && height > 0
                    && mx >= x
                    && mx < x + width
                    && my >= y
                    && my < y + height;
        }

        public int bottom() {
            return y + height;
        }

        public int right() {
            return x + width;
        }
    }

    public record PickerGeometry(
            Rect panel,
            Rect header,
            Rect animToggle,
            Rect searchBox,
            int recentLabelY,
            Rect recentWell,
            Rect recentRow,
            int gridLabelY,
            Rect gridWell,
            Rect grid,
            Rect scrollbar,
            int visibleRows) {
        public Rect recentCellRect(int index) {
            if (index < 0 || index >= PICKER_MAX_RECENT) {
                return new Rect(0, 0, 0, 0);
            }
            return new Rect(
                    recentRow.x() + index * PICKER_CELL_SIZE,
                    recentRow.y(),
                    PICKER_CELL_SIZE,
                    PICKER_CELL_SIZE);
        }

        public Rect gridCellRect(int visibleIndex) {
            if (visibleIndex < 0 || visibleIndex >= PICKER_COLS * visibleRows) {
                return new Rect(0, 0, 0, 0);
            }
            int col = visibleIndex % PICKER_COLS;
            int row = visibleIndex / PICKER_COLS;
            return new Rect(
                    grid.x() + col * PICKER_CELL_SIZE,
                    grid.y() + row * PICKER_CELL_SIZE,
                    PICKER_CELL_SIZE,
                    PICKER_CELL_SIZE);
        }

        public int recentIndexAt(double mx, double my, int recentCount) {
            if (!recentRow.contains(mx, my) || recentCount <= 0) {
                return -1;
            }
            int idx = (int) ((mx - recentRow.x()) / PICKER_CELL_SIZE);
            int max = Math.min(PICKER_MAX_RECENT, recentCount);
            return (idx >= 0 && idx < max) ? idx : -1;
        }

        public int gridIndexAt(double mx, double my, int scrollRow, int totalCount) {
            if (!grid.contains(mx, my) || totalCount <= 0) {
                return -1;
            }
            int col = (int) ((mx - grid.x()) / PICKER_CELL_SIZE);
            int row = (int) ((my - grid.y()) / PICKER_CELL_SIZE);
            if (col < 0 || col >= PICKER_COLS || row < 0 || row >= visibleRows) {
                return -1;
            }
            int index = (Math.max(0, scrollRow) + row) * PICKER_COLS + col;
            return index < totalCount ? index : -1;
        }
    }

    public record AutocompleteGeometry(Rect panel, int rowCount) {
        public Rect rowRect(int index) {
            if (index < 0 || index >= rowCount) {
                return new Rect(0, 0, 0, 0);
            }
            return new Rect(
                    panel.x() + 3,
                    panel.y() + 3 + index * AUTOCOMPLETE_ROW_HEIGHT,
                    panel.width() - 6,
                    AUTOCOMPLETE_ROW_HEIGHT);
        }

        public int rowIndexAt(double mx, double my) {
            if (rowCount <= 0 || !panel.contains(mx, my)) {
                return -1;
            }
            for (int i = 0; i < rowCount; i++) {
                if (rowRect(i).contains(mx, my)) {
                    return i;
                }
            }
            return -1;
        }
    }

    /**
     * Anchored picker result (B-296 §12.3). When {@code valid} is false the picker does not
     * fit ({@code availableHeight < PICKER_MIN_AVAILABLE_HEIGHT}): {@code visibleRows} is 0
     * and {@code geometry} is all zero-size rects whose {@code contains} is always false, so
     * the whole picker must be treated as unusable (no draw, no hit, no key/scroll consume).
     * {@code panelHeight} still carries the computed {@code min(PICKER_HEIGHT, availableHeight)}
     * for diagnostics. Valid instances delegate rect accessors to {@code geometry}.
     */
    public record AnchoredPickerGeometry(
            boolean valid,
            int availableHeight,
            int panelHeight,
            int visibleRows,
            PickerGeometry geometry) {
        /** Alias for {@link #valid}. */
        public boolean fits() {
            return valid;
        }

        public Rect panel() {
            return geometry.panel();
        }

        public Rect header() {
            return geometry.header();
        }

        public Rect animToggle() {
            return geometry.animToggle();
        }

        public Rect searchBox() {
            return geometry.searchBox();
        }

        public int recentLabelY() {
            return geometry.recentLabelY();
        }

        public Rect recentWell() {
            return geometry.recentWell();
        }

        public Rect recentRow() {
            return geometry.recentRow();
        }

        public int gridLabelY() {
            return geometry.gridLabelY();
        }

        public Rect gridWell() {
            return geometry.gridWell();
        }

        public Rect grid() {
            return geometry.grid();
        }

        public Rect scrollbar() {
            return geometry.scrollbar();
        }

        public Rect recentCellRect(int index) {
            return valid ? geometry.recentCellRect(index) : new Rect(0, 0, 0, 0);
        }

        public Rect gridCellRect(int visibleIndex) {
            return valid ? geometry.gridCellRect(visibleIndex) : new Rect(0, 0, 0, 0);
        }

        public int recentIndexAt(double mx, double my, int recentCount) {
            return valid ? geometry.recentIndexAt(mx, my, recentCount) : -1;
        }

        public int gridIndexAt(double mx, double my, int scrollRow, int totalCount) {
            return valid ? geometry.gridIndexAt(mx, my, scrollRow, totalCount) : -1;
        }
    }

    /**
     * Anchored autocomplete result (B-296 §12.3). When {@code valid} is false no row fits:
     * {@code rowCount} is 0 and {@code geometry} is a zero-size rect (no draw, no key consume).
     */
    public record AnchoredAutocompleteGeometry(
            boolean valid,
            int availableHeight,
            int rowCount,
            AutocompleteGeometry geometry) {
        /** Alias for {@link #valid}. */
        public boolean fits() {
            return valid;
        }

        public Rect panel() {
            return geometry.panel();
        }

        public Rect rowRect(int index) {
            return geometry.rowRect(index);
        }

        public int rowIndexAt(double mx, double my) {
            return geometry.rowIndexAt(mx, my);
        }
    }

    private static PickerGeometry zeroPickerGeometry() {
        Rect zero = new Rect(0, 0, 0, 0);
        return new PickerGeometry(zero, zero, zero, zero, 0, zero, zero, 0, zero, zero, zero, 0);
    }

    /** Anchored panel height: {@code min(PICKER_HEIGHT, availableHeight)} clamped to {@code >= 0}. */
    public static int anchoredPickerPanelHeight(int availableHeight) {
        return Math.min(PICKER_HEIGHT, Math.max(0, availableHeight));
    }

    /** Anchored visible grid rows: {@code min(4, floor((panelHeight - 98) / 22))} clamped to {@code [0, 4]}. */
    public static int anchoredPickerVisibleRows(int panelHeight) {
        int rows = Math.floorDiv(panelHeight - 98, PICKER_CELL_SIZE);
        return Math.max(0, Math.min(PICKER_VISIBLE_ROWS, rows));
    }

    /** Parses {@code fugu_emoji:<id>:<alias>} insertion metadata, returning null if malformed. */
    public static ParsedInsertion parseInsertion(String insertion) {
        if (insertion == null || !insertion.startsWith(INSERTION_PREFIX)) {
            return null;
        }
        String rest = insertion.substring(INSERTION_PREFIX.length());
        int sep = rest.indexOf(':');
        if (sep <= 0 || sep >= rest.length() - 1) {
            return null;
        }
        String id = rest.substring(0, sep);
        String alias = rest.substring(sep + 1);
        if (!DiscordEmojiCatalog.isValidId(id) || !DiscordEmojiCatalog.isValidName(alias)) {
            return null;
        }
        return new ParsedInsertion(id, alias);
    }

    public static Rect chatEmojiButtonRect(int screenWidth, int screenHeight) {
        int x = Math.max(2, screenWidth - 2 - CHAT_BUTTON_WIDTH);
        int y = Math.max(2, screenHeight - 14);
        return new Rect(x, y, CHAT_BUTTON_WIDTH, CHAT_BUTTON_HEIGHT);
    }

    public static int chatInputWidth(int screenWidth) {
        return Math.max(40, screenWidth - 8 - CHAT_BUTTON_WIDTH - 4);
    }

    public static PickerGeometry pickerLayout(int screenWidth, int screenHeight) {
        int w = PICKER_WIDTH;
        int maxAvailH = Math.max(118, screenHeight - 20);
        int h = Math.min(PICKER_HEIGHT, maxAvailH);
        int x = Math.max(4, Math.min(screenWidth - w - 4, screenWidth - w - 2));
        int y = Math.max(4, screenHeight - 16 - h);

        Rect panel = new Rect(x, y, w, h);
        int innerX = x + 7;
        int innerW = w - 14;
        Rect header = new Rect(innerX, y + 6, innerW, 13);
        Rect animToggle = new Rect(innerX + innerW - 56, y + 6, 56, 13);
        Rect searchBox = new Rect(innerX, y + 22, innerW, 14);

        int recentLabelY = y + 39;
        int recentWellY = y + 49;
        int gridW = PICKER_COLS * PICKER_CELL_SIZE;
        Rect recentRow = new Rect(innerX + 2, recentWellY + 2, gridW, PICKER_CELL_SIZE);
        Rect recentWell = new Rect(innerX, recentWellY, gridW + 4, PICKER_CELL_SIZE + 4);

        int gridLabelY = y + 78;
        int gridWellY = y + 88;
        int gridWellOffset = gridWellY - y;
        int availGridH = Math.max(PICKER_CELL_SIZE + 4, h - gridWellOffset - 6);
        int visibleRows =
                Math.max(
                        1,
                        Math.min(
                                PICKER_VISIBLE_ROWS,
                                (availGridH - 4) / PICKER_CELL_SIZE));
        int gridH = visibleRows * PICKER_CELL_SIZE;
        Rect grid = new Rect(innerX + 2, gridWellY + 2, gridW, gridH);
        Rect gridWell = new Rect(innerX, gridWellY, gridW + 4, gridH + 4);
        Rect scrollbar = new Rect(innerX + gridW + 7, gridWellY, 6, gridH + 4);
        return new PickerGeometry(
                panel,
                header,
                animToggle,
                searchBox,
                recentLabelY,
                recentWell,
                recentRow,
                gridLabelY,
                gridWell,
                grid,
                scrollbar,
                visibleRows);
    }

    public static AutocompleteGeometry autocompleteLayout(
            int screenWidth, int screenHeight, int matchCount) {
        int rows = Math.max(0, Math.min(AUTOCOMPLETE_MAX_ROWS, matchCount));
        if (rows == 0) {
            return new AutocompleteGeometry(new Rect(0, 0, 0, 0), 0);
        }
        int w = Math.min(AUTOCOMPLETE_WIDTH, Math.max(80, screenWidth - 8));
        int h = rows * AUTOCOMPLETE_ROW_HEIGHT + 6;
        int x = 4;
        int y = Math.max(4, screenHeight - 16 - h);
        return new AutocompleteGeometry(new Rect(x, y, w, h), rows);
    }

    /**
     * Anchored picker layout (B-296 §12.3). Reuses the existing offsets (searchBox +22,
     * recentWell +49, gridWell +88, grid +90) and X rule; the panel bottom sits on
     * {@link ChatOverlayAnchor#anchorBottom} and the height is clamped to the available
     * height. Invalid when {@code availableHeight < PICKER_MIN_AVAILABLE_HEIGHT} (120):
     * returns {@code valid=false}, {@code visibleRows=0} and zero-size geometry.
     */
    public static AnchoredPickerGeometry pickerLayoutAnchored(
            int screenWidth, int screenHeight, int inputTopY) {
        int availableHeight = ChatOverlayAnchor.availableHeight(inputTopY, screenHeight);
        int panelHeight = anchoredPickerPanelHeight(availableHeight);
        if (availableHeight < PICKER_MIN_AVAILABLE_HEIGHT) {
            return new AnchoredPickerGeometry(
                    false, availableHeight, panelHeight, 0, zeroPickerGeometry());
        }
        int visibleRows = anchoredPickerVisibleRows(panelHeight);
        int w = PICKER_WIDTH;
        int x = Math.max(4, Math.min(screenWidth - w - 4, screenWidth - w - 2));
        int y = ChatOverlayAnchor.panelTop(panelHeight, inputTopY, screenHeight);

        Rect panel = new Rect(x, y, w, panelHeight);
        int innerX = x + 7;
        int innerW = w - 14;
        Rect header = new Rect(innerX, y + 6, innerW, 13);
        Rect animToggle = new Rect(innerX + innerW - 56, y + 6, 56, 13);
        Rect searchBox = new Rect(innerX, y + 22, innerW, 14);

        int recentLabelY = y + 39;
        int recentWellY = y + 49;
        int gridW = PICKER_COLS * PICKER_CELL_SIZE;
        Rect recentRow = new Rect(innerX + 2, recentWellY + 2, gridW, PICKER_CELL_SIZE);
        Rect recentWell = new Rect(innerX, recentWellY, gridW + 4, PICKER_CELL_SIZE + 4);

        int gridLabelY = y + 78;
        int gridWellY = y + 88;
        int gridH = visibleRows * PICKER_CELL_SIZE;
        Rect grid = new Rect(innerX + 2, gridWellY + 2, gridW, gridH);
        Rect gridWell = new Rect(innerX, gridWellY, gridW + 4, gridH + 4);
        Rect scrollbar = new Rect(innerX + gridW + 7, gridWellY, 6, gridH + 4);
        PickerGeometry geometry =
                new PickerGeometry(
                        panel,
                        header,
                        animToggle,
                        searchBox,
                        recentLabelY,
                        recentWell,
                        recentRow,
                        gridLabelY,
                        gridWell,
                        grid,
                        scrollbar,
                        visibleRows);
        return new AnchoredPickerGeometry(
                true, availableHeight, panelHeight, visibleRows, geometry);
    }

    /**
     * Anchored autocomplete layout (B-296 §12.3). Row count is
     * {@code min(6, matchCount, floor((availableHeight - 6) / 16))}; {@code <= 0} rows means
     * invalid (no draw, no key consume). Width and X rules mirror {@link #autocompleteLayout}.
     */
    public static AnchoredAutocompleteGeometry autocompleteLayoutAnchored(
            int screenWidth, int screenHeight, int matchCount, int inputTopY) {
        int availableHeight = ChatOverlayAnchor.availableHeight(inputTopY, screenHeight);
        int byHeight =
                Math.floorDiv(availableHeight - 6, AUTOCOMPLETE_ROW_HEIGHT);
        int rows =
                Math.min(
                        AUTOCOMPLETE_MAX_ROWS,
                        Math.min(Math.max(0, matchCount), byHeight));
        if (rows <= 0) {
            return new AnchoredAutocompleteGeometry(
                    false,
                    availableHeight,
                    0,
                    new AutocompleteGeometry(new Rect(0, 0, 0, 0), 0));
        }
        int w = Math.min(AUTOCOMPLETE_WIDTH, Math.max(80, screenWidth - 8));
        int h = rows * AUTOCOMPLETE_ROW_HEIGHT + 6;
        int y = ChatOverlayAnchor.panelTop(h, inputTopY, screenHeight);
        return new AnchoredAutocompleteGeometry(
                true,
                availableHeight,
                rows,
                new AutocompleteGeometry(new Rect(4, y, w, h), rows));
    }

    public static int totalRows(int totalItems) {
        if (totalItems <= 0) {
            return 0;
        }
        return (totalItems + PICKER_COLS - 1) / PICKER_COLS;
    }

    public static int maxScrollRow(int totalItems) {
        return maxScrollRow(totalItems, PICKER_VISIBLE_ROWS);
    }

    public static int maxScrollRow(int totalItems, int visibleRows) {
        int vis = Math.max(1, visibleRows);
        return Math.max(0, totalRows(totalItems) - vis);
    }

    public static int clampScrollRow(int row, int totalItems) {
        return clampScrollRow(row, totalItems, PICKER_VISIBLE_ROWS);
    }

    public static int clampScrollRow(int row, int totalItems, int visibleRows) {
        return Math.max(0, Math.min(maxScrollRow(totalItems, visibleRows), row));
    }
}
