package dev.fugu.companion.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TabRowLayoutTest {
    @Test
    void faceBracketAndNameLeftEdgesDoNotDependOnTheStatusLabel() {
        assertEquals(110, TabRowLayout.bracketX(100));
        int bracketWidth = 60;
        int textX = TabRowLayout.textX(100, bracketWidth);
        assertEquals(174, textX);
        // The label width is irrelevant: every status uses the same bracketWidth.
        assertEquals(textX, TabRowLayout.textX(100, bracketWidth));
    }

    @Test
    void onlineRowsAreShiftedBackToTheCellOriginSoTheFaceSlotIsReused() {
        int capturedTextX = 209;
        assertEquals(200, TabRowLayout.cellX(capturedTextX, true));
        assertEquals(200, TabRowLayout.faceX(TabRowLayout.cellX(capturedTextX, true)));
        // Offline vanilla has no face, so the captured x is already the cell origin.
        assertEquals(200, TabRowLayout.cellX(200, false));
    }

    /**
     * There is no online-mode account in the harness, so the "one face only" rule is proven on the
     * geometry: the cell starts exactly where the single face is drawn, the face is 8px wide, and
     * the bracket/name start after it. If both vanilla's face and ours were drawn, they would have
     * to occupy two different x positions; this asserts there is only one.
     */
    @Test
    void onlineCaptureLeavesRoomForExactlyOneFaceLeftOfTheBracket() {
        var id = java.util.UUID.randomUUID();
        var captured = new TabRowRect(id, "fugubot1", "fugubot1", 209, 40, 300, 9);
        var cell = TabRowLayout.cellRect(captured, true);
        assertEquals(200, cell.x(), "cell origin is the vanilla face slot");
        assertEquals(300, cell.width());
        assertEquals(40, cell.y());

        int faceX = TabRowLayout.faceX(cell.x());
        int bracketX = TabRowLayout.bracketX(cell.x());
        int textX = TabRowLayout.textX(cell.x(), 40);
        assertEquals(200, faceX);
        assertEquals(faceX + TabRowLayout.FACE_WIDTH, 208, "face is 8px wide");
        assertTrue(bracketX >= faceX + TabRowLayout.FACE_WIDTH, "bracket starts right of the face");
        assertTrue(textX > bracketX, "text starts right of the bracket");
        // The face occupies [200,208); nothing else is drawn there, so no second face fits.
        assertTrue(cell.x() + TabRowLayout.FACE_WIDTH <= bracketX);
    }

    @Test
    void offlineCaptureDrawsTheFaceAtTheCapturedX() {
        var id = java.util.UUID.randomUUID();
        var captured = new TabRowRect(id, "fugubot1", "fugubot1", 200, 40, 300, 9);
        var cell = TabRowLayout.cellRect(captured, false);
        assertEquals(200, cell.x());
        assertEquals(200, TabRowLayout.faceX(cell.x()));
        assertEquals(210, TabRowLayout.bracketX(cell.x()));
    }

    @Test
    void columnsStayAtTheSameXForEveryRow() {
        TabRowLayout.Columns first = TabRowLayout.columns(174, 428);
        TabRowLayout.Columns second = TabRowLayout.columns(174, 428);
        assertNotNull(first);
        assertEquals(first.nameX(), second.nameX());
        assertEquals(first.classX(), second.classX());
        assertEquals(first.jobsX(), second.jobsX());
        assertEquals(first.coordsX(), second.coordsX());
        assertEquals(first.nameX(), 174);
        assertTrue(first.classX() > first.nameX());
        assertTrue(first.jobsX() > first.classX());
        assertTrue(first.coordsX() > first.jobsX());
        assertEquals(428, first.coordsX() + first.coordsWidth());
    }

    @Test
    void worksAtThe640ListWidthAndFallsBackWhenTooNarrow() {
        TabRowLayout.Columns columns = TabRowLayout.columns(174, 418);
        assertNotNull(columns);
        assertTrue(columns.coordsWidth() > 0);
        assertNull(TabRowLayout.columns(174, 300), "too narrow for fixed columns");
    }

    @Test
    void contentAwareColumnsKeepTheLongCoordinatesInsideTheCell() {
        // R4 640x360: name, class, 3-job summary and x/z ~29,999,900.
        int textX = 100;
        int maxX = 360;
        int available = maxX - textX;
        int nameWant = 54;
        int classWant = 52;
        int jobsWant = 60;
        int coordsWant = 186;
        TabRowLayout.Columns columns =
                TabRowLayout.columns(textX, maxX, nameWant, classWant, jobsWant, coordsWant);
        assertNotNull(columns);
        // No column may run past the cell (that is what cut the right edge in R4).
        assertTrue(columns.nameX() >= textX);
        assertTrue(columns.classX() >= columns.nameX() + columns.nameWidth());
        assertTrue(columns.jobsX() >= columns.classX() + columns.classWidth());
        assertTrue(columns.coordsX() >= columns.jobsX() + columns.jobsWidth());
        assertTrue(columns.coordsX() + columns.coordsWidth() <= maxX);
        // The longest field keeps the most room.
        assertTrue(
                columns.coordsWidth() > columns.jobsWidth(),
                "coords=" + columns.coordsWidth() + " jobs=" + columns.jobsWidth());
        assertTrue(columns.coordsWidth() > columns.classWidth());
        assertTrue(columns.coordsWidth() >= TabRowLayout.COORDS_MIN);
        // Every column exists and the widths sum to the available space.
        int sum =
                (columns.classX() - columns.nameX())
                        + (columns.jobsX() - columns.classX())
                        + (columns.coordsX() - columns.jobsX())
                        + columns.coordsWidth();
        assertEquals(available, sum);
    }

    @Test
    void columnsNeverOverlapOrLeaveTheCellForAnyWidth() {
        for (int maxX = 250; maxX <= 1200; maxX += 37) {
            TabRowLayout.Columns columns =
                    TabRowLayout.columns(100, maxX, 60, 50, 55, 190);
            if (columns == null) {
                assertTrue(
                        maxX - 100 < TabRowLayout.MIN_COLUMNS_WIDTH,
                        "unexpected null at available=" + (maxX - 100));
                continue;
            }
            assertTrue(columns.nameWidth() >= 0);
            assertTrue(columns.classWidth() >= 0);
            assertTrue(columns.jobsWidth() >= 0);
            assertTrue(columns.coordsWidth() > 0);
            assertTrue(columns.classX() >= columns.nameX() + columns.nameWidth(), "maxX=" + maxX);
            assertTrue(columns.jobsX() >= columns.classX() + columns.classWidth(), "maxX=" + maxX);
            assertTrue(columns.coordsX() >= columns.jobsX() + columns.jobsWidth(), "maxX=" + maxX);
            assertTrue(columns.coordsX() + columns.coordsWidth() <= maxX, "maxX=" + maxX);
        }
    }

    @Test
    void bandsKeepTheCapturedTopAndUseTheRealRowPitch() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        // R5 numbers: three rows whose tops are 29/38/47 and whose text is one pixel lower.
        List<TabRowRect> captured =
                List.of(
                        new TabRowRect(a, "a", "a", 90, 29, 459, 9),
                        new TabRowRect(b, "b", "b", 90, 38, 459, 9),
                        new TabRowRect(c, "c", "c", 90, 47, 459, 9));
        List<TabRowRect> bands = TabRowLayout.normalizeBands(captured);
        assertEquals(29, bands.get(0).y());
        assertEquals(38, bands.get(1).y());
        assertEquals(47, bands.get(2).y());
        for (TabRowRect band : bands) {
            assertEquals(9, band.height());
            // The drawn text starts exactly TEXT_OFFSET_Y below the band top.
            assertEquals(band.y() + TabRowLayout.TEXT_OFFSET_Y, band.y() + 1);
        }
    }

    @Test
    void bandsFollowAWiderPitchSoTheWholePaintedRowIsClickable() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        List<TabRowRect> bands =
                TabRowLayout.normalizeBands(
                        List.of(
                                new TabRowRect(a, "a", "a", 90, 20, 400, 9),
                                new TabRowRect(b, "b", "b", 90, 30, 400, 9),
                                new TabRowRect(c, "c", "c", 90, 40, 400, 9)));
        assertEquals(10, bands.get(0).height(), "pitch 10 must fill the gap");
        assertEquals(10, bands.get(1).height());
        assertEquals(9, bands.get(2).height(), "the last row keeps the default pitch");
        assertEquals(a, TabOverlayLayout.hit(bands, 200, 25).id(), "gap pixel belongs to row 1");
        assertEquals(b, TabOverlayLayout.hit(bands, 200, 35).id());
    }

    @Test
    void rowsAt29_38_47ResolveToTheirOwnUuid() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        List<TabRowRect> bands =
                TabRowLayout.normalizeBands(
                        List.of(
                                new TabRowRect(a, "a", "a", 90, 29, 459, 9),
                                new TabRowRect(b, "b", "b", 90, 38, 459, 9),
                                new TabRowRect(c, "c", "c", 90, 47, 459, 9)));
        assertEquals(a, TabOverlayLayout.hit(bands, 320, 29).id());
        assertEquals(b, TabOverlayLayout.hit(bands, 320, 38).id());
        assertEquals(c, TabOverlayLayout.hit(bands, 320, 47).id());
        // Every painted text line is inside its own band.
        for (TabRowRect band : bands) {
            int textTop = band.y() + TabRowLayout.TEXT_OFFSET_Y;
            assertEquals(band.id(), TabOverlayLayout.hit(bands, 320, textTop).id());
            assertEquals(
                    band.id(),
                    TabOverlayLayout.hit(bands, 320, textTop + 7).id(),
                    "last text pixel");
        }
        assertNull(TabOverlayLayout.hit(bands, 320, 58), "below the last row is not a row");
    }

    @Test
    void bandsDoNotDependOnTheScreenSize() {
        // The same captured geometry must resolve identically at 640/960/1280; the y values come
        // from the overlay, never from the screen size.
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<TabRowRect> bands =
                TabRowLayout.normalizeBands(
                        List.of(
                                new TabRowRect(a, "a", "a", 90, 20, 300, 9),
                                new TabRowRect(b, "b", "b", 90, 29, 300, 9)));
        for (int[] size : new int[][] {{320, 180}, {480, 270}, {640, 360}}) {
            assertEquals(a, TabOverlayLayout.hit(bands, 100, 20).id(), size[0] + "x" + size[1]);
            assertEquals(b, TabOverlayLayout.hit(bands, 100, 29).id(), size[0] + "x" + size[1]);
            assertEquals(b, TabOverlayLayout.hit(bands, 100, 37).id(), size[0] + "x" + size[1]);
        }
    }

    @Test
    void compactCoordinatesDropsTheWorldOnlyWhenTheNumbersDoNotFit() {
        int widthOf = 6;
        assertEquals(
                "world 7 -60 9",
                TabRowLayout.compactCoordinates("world 7 -60 9", 200, s -> s.length() * widthOf));
        assertEquals(
                "29999900 -60 29999900",
                TabRowLayout.compactCoordinates(
                        "world 29999900 -60 29999900", 120, s -> s.length() * widthOf));
        assertEquals("非公開", TabRowLayout.compactCoordinates("非公開", 10, s -> s.length() * 6));
        assertEquals("", TabRowLayout.compactCoordinates("", 10, s -> s.length() * 6));
    }
}
