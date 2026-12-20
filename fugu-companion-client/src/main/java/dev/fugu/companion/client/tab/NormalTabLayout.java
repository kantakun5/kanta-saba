package dev.fugu.companion.client.tab;

import dev.fugu.companion.client.ui.McUiPalette;

/**
 * Pure geometry and clamping math for the enhanced normal TAB HUD (dark vanilla-toned backdrop with
 * 6 pixel-aligned columns, header, column labels, optional Jukebox listening chip, ping, and
 * footer).
 *
 * <p>Pure Java with zero Minecraft/Fabric dependencies so column widths, narrow-screen shrinking
 * (640x360), multi-player row clamping, and non-overlap invariants can be verified in unit tests.
 */
public final class NormalTabLayout {
    public static final int TOP_MARGIN = 10;
    public static final int BOTTOM_MARGIN = 10;
    public static final int SIDE_MARGIN = 8;
    public static final int PAD_X = 6;

    public static final int HEADER_HEIGHT = 18;
    public static final int COLUMN_HEADER_HEIGHT = 13;
    public static final int ROW_HEIGHT = 13;
    public static final int OVERFLOW_ROW_HEIGHT = 13;
    public static final int FOOTER_HEIGHT = 15;

    public static final int FACE_SIZE = 9;
    public static final int FACE_GAP = 4;
    public static final int COL_GAP = 6;
    public static final int NARROW_COL_GAP = 4;

    public static final int JUKEBOX_CHIP_WIDTH = 28;
    public static final int JUKEBOX_CHIP_GAP = 4;
    public static final int PING_GAP = 5;
    public static final int MIN_PING_WIDTH = 24;

    public static final int MIN_PREFERRED_WIDTH = 340;
    public static final int MAX_PANEL_WIDTH = 480;

    public static final int NAME_MIN = 44;
    public static final int CLASS_MIN = 28;
    public static final int JOBS_MIN = 28;
    public static final int COORDS_MIN = 32;

    public record Layout(
            int panelX,
            int panelY,
            int panelWidth,
            int panelHeight,
            int headerY,
            int columnHeaderY,
            int rowsStartY,
            int overflowRowY,
            int footerY,
            int visibleRows,
            int hiddenCount,
            boolean hasOverflowRow,
            boolean hasJukeboxChip,
            int faceX,
            int statusX,
            int statusWidth,
            int nameX,
            int nameWidth,
            int combatClassX,
            int combatClassWidth,
            int jobsX,
            int jobsWidth,
            int coordsX,
            int coordsWidth,
            int jukeboxX,
            int jukeboxWidth,
            int pingX,
            int pingWidth) {

        public int panelRight() {
            return panelX + panelWidth;
        }

        public int panelBottom() {
            return panelY + panelHeight;
        }

        public int rowY(int index) {
            return rowsStartY + index * ROW_HEIGHT;
        }
    }

    private NormalTabLayout() {}

    public static Layout compute(
            int screenWidth,
            int screenHeight,
            int totalPlayers,
            int bracketWidth,
            int pingWidth,
            boolean hasJukeboxChip,
            int nameWant,
            int classWant,
            int jobsWant,
            int coordsWant) {
        return compute(
                screenWidth,
                screenHeight,
                totalPlayers,
                bracketWidth,
                pingWidth,
                hasJukeboxChip,
                nameWant,
                classWant,
                jobsWant,
                coordsWant,
                0);
    }

    /**
     * @param reservedRight width reserved at the right edge (e.g. minimap); {@code <= 0} keeps the
     *     legacy full-width behaviour, {@code > 0} confines the panel to the remaining usable width
     *     {@code max(200, screenWidth - reservedRight)}
     */
    public static Layout compute(
            int screenWidth,
            int screenHeight,
            int totalPlayers,
            int bracketWidth,
            int pingWidth,
            boolean hasJukeboxChip,
            int nameWant,
            int classWant,
            int jobsWant,
            int coordsWant,
            int reservedRight) {
        return compute(
                screenWidth,
                screenHeight,
                totalPlayers,
                bracketWidth,
                pingWidth,
                hasJukeboxChip,
                nameWant,
                classWant,
                jobsWant,
                coordsWant,
                reservedRight,
                0);
    }

    /**
     * @param reservedTop minimum panel top pushed below active top-center HUDs; {@code <= TOP_MARGIN}
     *     keeps the legacy 11-arg behaviour exactly, otherwise the panel is pushed down to
     *     {@code reservedTop} while at least one row plus header/footer fits above the bottom margin
     */
    public static Layout compute(
            int screenWidth,
            int screenHeight,
            int totalPlayers,
            int bracketWidth,
            int pingWidth,
            boolean hasJukeboxChip,
            int nameWant,
            int classWant,
            int jobsWant,
            int coordsWant,
            int reservedRight,
            int reservedTop) {
        int safeScreenW = Math.max(200, screenWidth);
        int safeScreenH = Math.max(100, screenHeight);
        int safePlayers = Math.max(0, totalPlayers);
        int safeBracketW = Math.max(24, bracketWidth);
        int safePingW = Math.max(MIN_PING_WIDTH, pingWidth);

        int wName = Math.max(NAME_MIN, nameWant);
        int wClass = Math.max(CLASS_MIN, classWant);
        int wJobs = Math.max(JOBS_MIN, jobsWant);
        int wCoords = Math.max(COORDS_MIN, coordsWant);

        int jukeboxReserve = hasJukeboxChip ? (JUKEBOX_CHIP_GAP + JUKEBOX_CHIP_WIDTH) : 0;
        int desiredInner =
                FACE_SIZE
                        + FACE_GAP
                        + safeBracketW
                        + COL_GAP
                        + wName
                        + COL_GAP
                        + wClass
                        + COL_GAP
                        + wJobs
                        + COL_GAP
                        + wCoords
                        + jukeboxReserve
                        + PING_GAP
                        + safePingW;

        int effectiveScreenW =
                reservedRight > 0
                        ? Math.max(200, safeScreenW - reservedRight)
                        : safeScreenW;
        int maxAllowedW = Math.max(180, effectiveScreenW - SIDE_MARGIN * 2);
        int preferredMinW = Math.min(MIN_PREFERRED_WIDTH, maxAllowedW);
        int panelWidth =
                Math.min(
                        maxAllowedW,
                        Math.max(preferredMinW, Math.min(MAX_PANEL_WIDTH, desiredInner + PAD_X * 2)));
        int panelX = Math.max(0, (effectiveScreenW - panelWidth) / 2);

        int fixedChromeH = HEADER_HEIGHT + COLUMN_HEADER_HEIGHT + FOOTER_HEIGHT;
        int effectiveTop = reservedTop > TOP_MARGIN ? reservedTop : TOP_MARGIN;
        int maxPanelH = Math.max(fixedChromeH + ROW_HEIGHT, safeScreenH - effectiveTop - BOTTOM_MARGIN);
        int availRowsH = Math.max(ROW_HEIGHT, maxPanelH - fixedChromeH);

        int visibleRows;
        int hiddenCount;
        boolean hasOverflowRow;
        if (safePlayers == 0) {
            visibleRows = 0;
            hiddenCount = 0;
            hasOverflowRow = false;
        } else if (safePlayers * ROW_HEIGHT <= availRowsH) {
            visibleRows = safePlayers;
            hiddenCount = 0;
            hasOverflowRow = false;
        } else {
            int maxVisible = Math.max(1, (availRowsH - OVERFLOW_ROW_HEIGHT) / ROW_HEIGHT);
            if (maxVisible >= safePlayers) {
                visibleRows = safePlayers;
                hiddenCount = 0;
                hasOverflowRow = false;
            } else {
                visibleRows = maxVisible;
                hiddenCount = safePlayers - visibleRows;
                hasOverflowRow = true;
            }
        }

        int rowsAreaH =
                visibleRows * ROW_HEIGHT + (hasOverflowRow ? OVERFLOW_ROW_HEIGHT : 0);
        int panelHeight = fixedChromeH + rowsAreaH;
        int panelY;
        if (reservedTop <= TOP_MARGIN) {
            panelY =
                    panelHeight + TOP_MARGIN + BOTTOM_MARGIN <= safeScreenH
                            ? TOP_MARGIN
                            : Math.max(2, (safeScreenH - panelHeight) / 2);
        } else {
            int maxAllowedY = Math.max(2, safeScreenH - BOTTOM_MARGIN - panelHeight);
            panelY = Math.min(effectiveTop, maxAllowedY);
        }

        int headerY = panelY;
        int columnHeaderY = headerY + HEADER_HEIGHT;
        int rowsStartY = columnHeaderY + COLUMN_HEADER_HEIGHT;
        int overflowRowY = rowsStartY + visibleRows * ROW_HEIGHT;
        int footerY = rowsStartY + rowsAreaH;

        int innerLeft = panelX + PAD_X;
        int innerRight = panelX + panelWidth - PAD_X;

        int faceX = innerLeft;
        int statusX = faceX + FACE_SIZE + FACE_GAP;
        int pingX = innerRight - safePingW;
        int jukeboxX = hasJukeboxChip ? (pingX - PING_GAP - JUKEBOX_CHIP_WIDTH) : pingX;
        int jukeboxW = hasJukeboxChip ? JUKEBOX_CHIP_WIDTH : 0;
        int columnsRight =
                hasJukeboxChip ? (jukeboxX - JUKEBOX_CHIP_GAP) : (pingX - PING_GAP);

        int preliminaryAvail = columnsRight - (statusX + safeBracketW + COL_GAP);
        int colGap = preliminaryAvail < 190 ? NARROW_COL_GAP : COL_GAP;
        int columnsLeft = statusX + safeBracketW + colGap;

        int availForCols = Math.max(4, (columnsRight - columnsLeft) - colGap * 3);
        int[] widths = distributeColumns(availForCols, wName, wClass, wJobs, wCoords);

        int nameX = columnsLeft;
        int nameW = widths[0];
        int combatClassX = nameX + nameW + colGap;
        int combatClassW = widths[1];
        int jobsX = combatClassX + combatClassW + colGap;
        int jobsW = widths[2];
        int coordsX = jobsX + jobsW + colGap;
        int coordsW = Math.max(0, columnsRight - coordsX);

        return new Layout(
                panelX,
                panelY,
                panelWidth,
                panelHeight,
                headerY,
                columnHeaderY,
                rowsStartY,
                overflowRowY,
                footerY,
                visibleRows,
                hiddenCount,
                hasOverflowRow,
                hasJukeboxChip,
                faceX,
                statusX,
                safeBracketW,
                nameX,
                nameW,
                combatClassX,
                combatClassW,
                jobsX,
                jobsW,
                coordsX,
                coordsW,
                jukeboxX,
                jukeboxW,
                pingX,
                safePingW);
    }

    private static int[] distributeColumns(
            int available, int nameWant, int classWant, int jobsWant, int coordsWant) {
        int[] min = {NAME_MIN, CLASS_MIN, JOBS_MIN, COORDS_MIN};
        int[] want = {
            Math.max(min[0], nameWant),
            Math.max(min[1], classWant),
            Math.max(min[2], jobsWant),
            Math.max(min[3], coordsWant)
        };
        int minSum = min[0] + min[1] + min[2] + min[3];
        int wantSum = want[0] + want[1] + want[2] + want[3];
        int[] out = new int[4];

        if (available >= wantSum) {
            int spare = available - wantSum;
            int addName = spare * 35 / 100;
            int addJobs = spare * 20 / 100;
            int addClass = spare * 10 / 100;
            int addCoords = spare - addName - addJobs - addClass;
            out[0] = want[0] + addName;
            out[1] = want[1] + addClass;
            out[2] = want[2] + addJobs;
            out[3] = want[3] + addCoords;
        } else if (available >= minSum) {
            int extra = available - minSum;
            int wantExtra = Math.max(1, wantSum - minSum);
            int used = 0;
            for (int i = 0; i < 4; i++) {
                int room = Math.max(0, want[i] - min[i]);
                out[i] = min[i] + (int) ((long) room * extra / wantExtra);
                used += out[i];
            }
            out[3] += available - used;
        } else {
            int used = 0;
            for (int i = 0; i < 4; i++) {
                out[i] = Math.max(1, (int) ((long) min[i] * available / minSum));
                used += out[i];
            }
            int diff = available - used;
            out[3] = Math.max(1, out[3] + diff);
        }
        return out;
    }

    public static String overflowLabel(int hiddenCount) {
        int count = Math.max(1, hiddenCount);
        return "他 " + count + "人（左Alt長押しで全件・検索）";
    }

    public static String pingText(int latencyMs) {
        return latencyMs < 0 ? TabFieldText.NONE : latencyMs + "ms";
    }

    public static int pingColor(int latencyMs) {
        if (latencyMs < 0) {
            return McUiPalette.DARK_TEXT_MUTED;
        }
        if (latencyMs < 80) {
            return McUiPalette.BAR_GOOD;
        }
        if (latencyMs < 180) {
            return McUiPalette.BAR_MID;
        }
        return McUiPalette.BAR_LOW;
    }
}
