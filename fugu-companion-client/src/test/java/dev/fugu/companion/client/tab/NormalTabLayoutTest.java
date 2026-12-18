package dev.fugu.companion.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.ui.McUiPalette;
import org.junit.jupiter.api.Test;

class NormalTabLayoutTest {

    @Test
    void standardDesktopLayoutHasNonOverlappingSixColumnsAndFooter() {
        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(640, 360, 6, 44, 28, false, 80, 48, 64, 96);

        assertTrue(layout.panelX() >= NormalTabLayout.SIDE_MARGIN);
        assertTrue(layout.panelRight() <= 640 - NormalTabLayout.SIDE_MARGIN);
        assertTrue(layout.panelY() >= NormalTabLayout.TOP_MARGIN);
        assertTrue(layout.panelBottom() <= 360 - NormalTabLayout.BOTTOM_MARGIN);

        assertEquals(6, layout.visibleRows());
        assertEquals(0, layout.hiddenCount());
        assertFalse(layout.hasOverflowRow());

        assertColumnsNonOverlapping(layout);
    }

    @Test
    void narrow640x360GuiScale2ShrinksCleanlyWithoutOverlap() {
        // 640x360 at GUI scale 2 -> 320x180 logical pixels, with Jukebox chip active
        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(320, 180, 5, 42, 26, true, 90, 56, 70, 110);

        assertTrue(layout.panelX() >= NormalTabLayout.SIDE_MARGIN);
        assertTrue(layout.panelRight() <= 320 - NormalTabLayout.SIDE_MARGIN);
        assertTrue(layout.panelBottom() <= 180);
        assertTrue(layout.hasJukeboxChip());
        assertEquals(NormalTabLayout.JUKEBOX_CHIP_WIDTH, layout.jukeboxWidth());

        assertColumnsNonOverlapping(layout);
    }

    @Test
    void manyPlayersClampWithinScreenHeightAndShowOverflowRow() {
        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(640, 360, 40, 44, 28, false, 80, 48, 64, 96);

        assertTrue(layout.hasOverflowRow());
        assertTrue(layout.visibleRows() >= 1);
        assertTrue(layout.visibleRows() < 40);
        assertEquals(40, layout.visibleRows() + layout.hiddenCount());
        assertTrue(
                layout.panelBottom() <= 360 - NormalTabLayout.BOTTOM_MARGIN,
                "panel must not exceed screen bottom margin");
        assertEquals(
                layout.rowsStartY() + layout.visibleRows() * NormalTabLayout.ROW_HEIGHT,
                layout.overflowRowY());
        assertEquals(
                layout.overflowRowY() + NormalTabLayout.OVERFLOW_ROW_HEIGHT, layout.footerY());
        assertEquals(
                "他 " + layout.hiddenCount() + "人（左Alt長押しで全件・検索）",
                NormalTabLayout.overflowLabel(layout.hiddenCount()));
    }

    @Test
    void manyPlayersOnShortScreenStillKeepAtLeastOneVisibleRow() {
        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(320, 180, 25, 42, 26, false, 70, 40, 50, 80);

        assertTrue(layout.hasOverflowRow());
        assertTrue(layout.visibleRows() >= 1);
        assertEquals(25, layout.visibleRows() + layout.hiddenCount());
        assertTrue(layout.panelBottom() <= 180 - NormalTabLayout.BOTTOM_MARGIN);
        assertColumnsNonOverlapping(layout);
    }

    @Test
    void zeroPlayersProducesValidCompactPanel() {
        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(640, 360, 0, 44, 28, false, 60, 40, 40, 60);

        assertEquals(0, layout.visibleRows());
        assertEquals(0, layout.hiddenCount());
        assertFalse(layout.hasOverflowRow());
        assertEquals(layout.rowsStartY(), layout.footerY());
        assertColumnsNonOverlapping(layout);
    }

    @Test
    void reservedRightKeepsPanelClearOfMinimapAndCentersWithinUsableWidth() {
        // 540 - 124 (minimap reservation) = 416 usable; right edge (header/footer right side,
        // incl. ping) must not reach into the reserved area.
        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(540, 360, 6, 44, 28, false, 80, 48, 64, 96, 124);

        assertTrue(layout.panelWidth() <= 416, "panelWidth=" + layout.panelWidth());
        assertTrue(layout.panelRight() <= 416, "panelRight=" + layout.panelRight());
        assertTrue(layout.panelRight() <= 540 - 124);
        assertTrue(layout.pingX() + layout.pingWidth() <= 540 - 124);
        assertEquals((416 - layout.panelWidth()) / 2, layout.panelX());
        assertColumnsNonOverlapping(layout);
    }

    @Test
    void reservedRightShrinksOverwidePanelWithinUsableWidth() {
        NormalTabLayout.Layout legacy =
                NormalTabLayout.compute(540, 360, 6, 44, 28, false, 200, 200, 200, 200);
        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(540, 360, 6, 44, 28, false, 200, 200, 200, 200, 124);

        assertTrue(
                layout.panelRight() <= 416,
                "panelRight=" + layout.panelRight() + " legacyRight=" + legacy.panelRight());
        assertTrue(layout.panelWidth() < legacy.panelWidth());
        assertEquals((416 - layout.panelWidth()) / 2, layout.panelX());
        assertColumnsNonOverlapping(layout);
    }

    @Test
    void reservedRightOnNarrowScreenStillClampsAndKeepsColumnsNonOverlapping() {
        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(320, 180, 5, 42, 26, true, 90, 56, 70, 110, 80);

        // usable = max(200, 320 - 80) = 240
        assertTrue(layout.panelWidth() <= 240, "panelWidth=" + layout.panelWidth());
        assertTrue(layout.panelRight() <= 240, "panelRight=" + layout.panelRight());
        assertEquals((240 - layout.panelWidth()) / 2, layout.panelX());
        assertColumnsNonOverlapping(layout);
    }

    @Test
    void reservedRightZeroOrNegativeMatchesLegacyTenArgCompute() {
        NormalTabLayout.Layout legacy =
                NormalTabLayout.compute(640, 360, 6, 44, 28, true, 80, 48, 64, 96);
        NormalTabLayout.Layout zero =
                NormalTabLayout.compute(640, 360, 6, 44, 28, true, 80, 48, 64, 96, 0);
        NormalTabLayout.Layout negative =
                NormalTabLayout.compute(640, 360, 6, 44, 28, true, 80, 48, 64, 96, -50);

        assertEquals(legacy, zero);
        assertEquals(legacy, negative);
    }

    @Test
    void pingTextAndColorsCoverAllThresholds() {
        assertEquals(TabFieldText.NONE, NormalTabLayout.pingText(-1));
        assertEquals("0ms", NormalTabLayout.pingText(0));
        assertEquals("42ms", NormalTabLayout.pingText(42));
        assertEquals(McUiPalette.DARK_TEXT_MUTED, NormalTabLayout.pingColor(-1));
        assertEquals(McUiPalette.BAR_GOOD, NormalTabLayout.pingColor(35));
        assertEquals(McUiPalette.BAR_MID, NormalTabLayout.pingColor(120));
        assertEquals(McUiPalette.BAR_LOW, NormalTabLayout.pingColor(250));
    }

    private static void assertColumnsNonOverlapping(NormalTabLayout.Layout layout) {
        int innerLeft = layout.panelX() + NormalTabLayout.PAD_X;
        int innerRight = layout.panelRight() - NormalTabLayout.PAD_X;

        assertTrue(layout.faceX() >= innerLeft);
        assertTrue(layout.faceX() + NormalTabLayout.FACE_SIZE < layout.statusX());
        assertTrue(layout.statusX() + layout.statusWidth() < layout.nameX());
        assertTrue(layout.nameWidth() > 0);
        assertTrue(layout.nameX() + layout.nameWidth() < layout.combatClassX());
        assertTrue(layout.combatClassWidth() > 0);
        assertTrue(layout.combatClassX() + layout.combatClassWidth() < layout.jobsX());
        assertTrue(layout.jobsWidth() > 0);
        assertTrue(layout.jobsX() + layout.jobsWidth() < layout.coordsX());
        assertTrue(layout.coordsWidth() > 0);

        if (layout.hasJukeboxChip()) {
            assertTrue(layout.coordsX() + layout.coordsWidth() < layout.jukeboxX());
            assertTrue(layout.jukeboxX() + layout.jukeboxWidth() < layout.pingX());
        } else {
            assertTrue(layout.coordsX() + layout.coordsWidth() < layout.pingX());
        }
        assertTrue(layout.pingX() + layout.pingWidth() <= innerRight);

        assertTrue(layout.headerY() < layout.columnHeaderY());
        assertTrue(layout.columnHeaderY() < layout.rowsStartY());
        assertTrue(layout.rowsStartY() <= layout.footerY());
        assertEquals(layout.panelBottom(), layout.footerY() + NormalTabLayout.FOOTER_HEIGHT);
    }
}
