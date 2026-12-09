package dev.fugu.companion.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TabOverlayLayoutTest {
    private static final TabOverlayLayout.Rect LIST =
            new TabOverlayLayout.Rect(200, 20, 300, 180);

    private static void assertInside(
            TabOverlayLayout.Rect rect, int width, int height, String name) {
        String message = name + "=" + rect + " screen=" + width + "x" + height;
        assertTrue(rect.x() >= TabOverlayLayout.MARGIN, message);
        assertTrue(rect.y() >= TabOverlayLayout.MARGIN, message);
        assertTrue(rect.right() <= width - TabOverlayLayout.MARGIN, message);
        assertTrue(rect.bottom() <= height - TabOverlayLayout.MARGIN, message);
    }

    private static void assertTargetSize(int width, int height, TabOverlayLayout.Rect list) {
        TabOverlayLayout.Layout layout = TabOverlayLayout.compute(width, height, list, 9);
        String screen = width + "x" + height;
        assertTrue(layout.panel().width() > 0, "panel missing at " + screen);
        assertFalse(
                layout.panel().intersects(list),
                "panel overlaps list at " + screen + " panel=" + layout.panel());
        assertInside(layout.panel(), width, height, "panel@" + screen);
        assertInside(layout.notice(), width, height, "notice@" + screen);
        assertTrue(layout.notice().inside(layout.panel()), "notice outside panel at " + screen);
        for (TabOverlayLayout.Rect line : layout.lines()) {
            assertTrue(line.inside(layout.panel()), "line outside panel at " + screen);
            assertFalse(
                    line.intersects(layout.notice()), "line overlaps notice at " + screen);
            assertFalse(
                    line.intersects(layout.search()), "line overlaps search at " + screen);
        }
        if (layout.trade().height() > 0) {
            assertTrue(layout.trade().inside(layout.panel()), "trade outside panel at " + screen);
            assertTrue(layout.pay().inside(layout.panel()), "pay outside panel at " + screen);
        }
    }

    @Test
    void placesPanelBesideTheListWhenThereIsRoom() {
        TabOverlayLayout.Layout layout = TabOverlayLayout.compute(854, 480, LIST, 8);
        assertEquals(LIST.right() + TabOverlayLayout.GAP, layout.panel().x());
        assertEquals(TabOverlayLayout.PANEL_WIDTH, layout.panel().width());
        assertEquals(8, layout.visibleLines());
        assertTrue(layout.trade().inside(layout.panel()));
        assertTrue(layout.pay().inside(layout.panel()));
        assertInside(layout.panel(), 854, 480, "panel");
    }

    @Test
    void targetScreensNeverOverlapTheListOrTheFooter() {
        // GUI-scaled sizes for 1280x720, 960x540 and 640x360 at scale 2.
        assertTargetSize(640, 360, new TabOverlayLayout.Rect(189, 10, 262, 37));
        assertTargetSize(480, 270, new TabOverlayLayout.Rect(109, 10, 262, 37));
        assertTargetSize(320, 180, new TabOverlayLayout.Rect(29, 10, 262, 37));
    }

    @Test
    void shortScreenUsesCompactModeAndStillShowsLines() {
        TabOverlayLayout.Layout layout =
                TabOverlayLayout.compute(320, 180, new TabOverlayLayout.Rect(29, 10, 262, 37), 9);
        assertTrue(layout.compact(), "tiny screen should drop the search row");
        assertTrue(layout.panel().y() >= 10 + 37 + TabOverlayLayout.FOOTER_RESERVE);
        assertTrue(layout.visibleLines() >= 3);
        assertTrue(layout.visibleLines() < 9);
        assertTrue(layout.trade().height() > 0);
        assertTrue(layout.pay().height() > 0);
        assertEquals(0, layout.search().height());
    }

    @Test
    void widthScreenPanelDropsSearchInsteadOfCoveringRows() {
        TabOverlayLayout.Layout side = TabOverlayLayout.compute(640, 360, LIST, 9);
        assertFalse(side.compact());
        assertTrue(side.search().height() > 0);
    }

    @Test
    void noFreeSpaceReturnsNoPanelRatherThanOverlapping() {
        TabOverlayLayout.Rect huge = new TabOverlayLayout.Rect(4, 4, 852, 472);
        TabOverlayLayout.Layout layout = TabOverlayLayout.compute(854, 480, huge, 9);
        assertEquals(0, layout.panel().width());
        assertEquals(0, layout.visibleLines());
    }

    @Test
    void detailOnlyModeKeepsTheListHiddenAndFitsThePanel() {
        TabOverlayLayout.Layout layout = TabOverlayLayout.computeDetailOnly(640, 360, 9);
        assertEquals(0, layout.list().width());
        assertTrue(layout.panel().width() >= 500);
        assertInside(layout.panel(), 640, 360, "detail-panel");
        assertEquals(9, layout.visibleLines());
        assertTrue(layout.back().height() > 0, "back button");
        assertTrue(layout.back().inside(layout.panel()));
        assertTrue(layout.close().inside(layout.panel()));
        assertTrue(layout.trade().inside(layout.panel()));
        assertTrue(layout.pay().inside(layout.panel()));
        for (TabOverlayLayout.Rect line : layout.lines()) {
            assertFalse(line.intersects(layout.notice()), "line/notice overlap");
            assertFalse(line.intersects(layout.search()), "line/search overlap");
            assertFalse(line.intersects(layout.back()), "line/back overlap");
        }
    }

    @Test
    void detailOnlyModeWorksAtTheTinyGuiSize() {
        TabOverlayLayout.Layout layout = TabOverlayLayout.computeDetailOnly(320, 180, 9);
        assertTrue(layout.panel().width() > 300);
        assertTrue(layout.visibleLines() >= 7);
        assertTrue(layout.back().inside(layout.panel()));
        assertTrue(layout.trade().inside(layout.panel()));
        assertInside(layout.panel(), 320, 180, "tiny-detail");
    }

    @Test
    void flowDetailKeepsContentNoticeSearchAndButtonsDisjoint() {
        for (int[] size : new int[][] {{320, 180}, {640, 360}, {960, 540}, {1280, 720}}) {
            for (int needed : new int[] {0, 40, 120, 400}) {
                TabOverlayLayout.DetailFlow flow =
                        TabOverlayLayout.computeDetailFlow(size[0], size[1], needed, true);
                String at = size[0] + "x" + size[1] + " needed=" + needed;
                assertInside(flow.panel(), size[0], size[1], "flow-panel@" + at);
                assertTrue(flow.content().height() >= 0, at);
                assertTrue(
                        flow.content().bottom() <= flow.notice().y(),
                        "content overlaps notice at " + at);
                assertTrue(
                        flow.notice().bottom() <= flow.search().y() + 1
                                || flow.notice().bottom() <= flow.trade().y(),
                        "notice overlaps the bottom block at " + at);
                assertTrue(flow.search().bottom() <= flow.trade().y(), "search overlaps buttons at " + at);
                assertTrue(flow.trade().bottom() <= flow.pay().y(), "trade overlaps pay at " + at);
                assertTrue(flow.pay().bottom() <= flow.panel().bottom(), "pay leaves the panel at " + at);
                assertTrue(flow.back().bottom() <= flow.content().y(), "back overlaps content at " + at);
                assertTrue(
                        flow.close().right() <= flow.panel().right(),
                        "close leaves the panel at " + at);
            }
        }
    }

    @Test
    void flowDetailShrinksContentWhenTheScreenIsShort() {
        TabOverlayLayout.DetailFlow tall =
                TabOverlayLayout.computeDetailFlow(320, 180, 200, true);
        assertTrue(tall.content().height() < 200, "content must be clamped to the screen");
        assertTrue(tall.content().height() > 0);
        assertTrue(tall.content().bottom() <= tall.trade().y());
    }

    @Test
    void fallbackListStaysOnScreen() {
        TabOverlayLayout.Rect rect = TabOverlayLayout.fallbackList(320, 240, 12);
        assertInside(rect, 320, 240, "fallback");
        TabOverlayLayout.Rect tiny = TabOverlayLayout.fallbackList(120, 80, 20);
        assertInside(tiny, 120, 80, "tiny");
    }

    @Test
    void hitUsesTheDrawnRowGeometry() {
        UUID id = UUID.randomUUID();
        TabRowRect row = new TabRowRect(id, "Disp", "Plain", 100, 50, 120, 9);
        List<TabRowRect> rows = List.of(row);
        assertNotNull(TabOverlayLayout.hit(rows, 100, 50));
        assertNotNull(TabOverlayLayout.hit(rows, 219, 58));
        assertNull(TabOverlayLayout.hit(rows, 220, 58));
        // One pixel past the band is inside the edge tolerance; further away is not a row.
        assertNotNull(TabOverlayLayout.hit(rows, 100, 59));
        assertNull(TabOverlayLayout.hit(rows, 100, 61));
        assertFalse(row.contains(99, 50));
    }

    @Test
    void aClickOnTheSecondRowSelectsTheSecondRow() {
        // R4 640x360: two 9px rows at y=20 and y=29.
        UUID first = UUID.fromString("11111111-1111-4111-8111-111111111111");
        UUID second = UUID.fromString("22222222-2222-4222-8222-222222222222");
        TabRowRect row1 = new TabRowRect(first, "fugubot1", "fugubot1", 90, 20, 459, 9);
        TabRowRect row2 = new TabRowRect(second, "fugubot2", "fugubot2", 90, 29, 459, 9);
        List<TabRowRect> rows = List.of(row1, row2);

        assertEquals(first, TabOverlayLayout.hit(rows, 320, 20).id());
        assertEquals(first, TabOverlayLayout.hit(rows, 320, 28).id());
        assertEquals(second, TabOverlayLayout.hit(rows, 320, 29).id(), "first pixel of row 2");
        assertEquals(second, TabOverlayLayout.hit(rows, 320, 33).id(), "row 2 centre");
        assertEquals(second, TabOverlayLayout.hit(rows, 320, 37).id(), "last pixel of row 2");
        // One or two pixels past the lower edge still mean the row the player aimed at.
        assertEquals(second, TabOverlayLayout.hit(rows, 320, 38).id());
        assertEquals(second, TabOverlayLayout.hit(rows, 320, 39).id());
        assertNull(TabOverlayLayout.hit(rows, 320, 41), "far below is not a row");
    }

    @Test
    void hitOrderDoesNotMatterWhenRectsOverlap() {
        UUID first = UUID.fromString("11111111-1111-4111-8111-111111111111");
        UUID second = UUID.fromString("22222222-2222-4222-8222-222222222222");
        // A duplicated/expanded capture can overlap; the nearest centre must win, not list order.
        TabRowRect tall = new TabRowRect(first, "a", "a", 90, 20, 300, 18);
        TabRowRect exact = new TabRowRect(second, "b", "b", 90, 29, 300, 9);
        assertEquals(second, TabOverlayLayout.hit(List.of(tall, exact), 200, 33).id());
        assertEquals(second, TabOverlayLayout.hit(List.of(exact, tall), 200, 33).id());
    }

    @Test
    void aClickOutsideEveryRowOnTheXAxisIsNotARowClick() {
        TabRowRect row = new TabRowRect(UUID.randomUUID(), "a", "a", 90, 20, 100, 9);
        assertNull(TabOverlayLayout.hit(List.of(row), 89, 24));
        assertNull(TabOverlayLayout.hit(List.of(row), 190, 24));
    }

    @Test
    void unionCoversAllRows() {
        List<TabRowRect> rows =
                List.of(
                        new TabRowRect(UUID.randomUUID(), "a", "a", 10, 20, 100, 9),
                        new TabRowRect(UUID.randomUUID(), "b", "b", 120, 40, 100, 9));
        TabOverlayLayout.Rect union = TabOverlayLayout.unionOf(rows);
        assertEquals(10, union.x());
        assertEquals(20, union.y());
        assertEquals(210, union.width());
        assertEquals(29, union.height());
    }
}
