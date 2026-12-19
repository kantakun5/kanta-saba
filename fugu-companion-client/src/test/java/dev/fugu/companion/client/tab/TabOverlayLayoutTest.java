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

    private static void assertInsideScreen(
            TabOverlayLayout.Rect rect, int width, int height, String name) {
        String message = name + "=" + rect + " screen=" + width + "x" + height;
        assertTrue(rect.x() >= TabOverlayLayout.WINDOW_MARGIN, message);
        assertTrue(rect.y() >= TabOverlayLayout.WINDOW_MARGIN, message);
        assertTrue(rect.right() <= width - TabOverlayLayout.WINDOW_MARGIN, message);
        assertTrue(rect.bottom() <= height - TabOverlayLayout.WINDOW_MARGIN, message);
    }

    @Test
    void standardWideScreenUsesBase442x256TwoPaneDisjointGeometry() {
        TabOverlayLayout.UnifiedLayout layout =
                TabOverlayLayout.computeUnified(640, 360, false, false, false, false);

        assertTrue(layout.wide(), "640x360 must use 2-pane wide mode");
        assertFalse(layout.narrowDetailView());
        assertEquals(TabOverlayLayout.BASE_WIDTH, layout.window().width());
        assertEquals(TabOverlayLayout.BASE_HEIGHT, layout.window().height());
        assertInsideScreen(layout.window(), 640, 360, "window");

        // Header, footer, and panes all live inside the floating stone container
        assertTrue(layout.header().inside(layout.window()));
        assertEquals(TabOverlayLayout.HEADER_HEIGHT, layout.header().height());
        assertTrue(layout.closeButton().inside(layout.header()));
        assertEquals(TabOverlayLayout.CLOSE_BUTTON_SIZE, layout.closeButton().width());
        assertEquals(TabOverlayLayout.CLOSE_BUTTON_SIZE, layout.closeButton().height());
        assertTrue(layout.backButton().isEmpty(), "wide mode does not show back button");
        assertTrue(layout.footer().inside(layout.window()));

        // Left & right panes are non-overlapping and separated by the vertical divider
        assertFalse(layout.leftPane().isEmpty());
        assertFalse(layout.rightPane().isEmpty());
        assertFalse(layout.leftPane().intersects(layout.rightPane()));
        assertFalse(layout.leftPane().intersects(layout.divider()));
        assertFalse(layout.rightPane().intersects(layout.divider()));
        assertTrue(layout.leftPane().right() <= layout.divider().x());
        assertTrue(layout.divider().right() <= layout.rightPane().x());

        // Left pane is ~52% width
        double ratio =
                (double) layout.leftPane().width()
                        / (layout.leftPane().width() + layout.rightPane().width());
        assertTrue(ratio >= 0.50 && ratio <= 0.54, "left pane ratio=" + ratio);

        // Search bar and list well are disjoint inside left pane
        assertEquals(TabOverlayLayout.UNIFIED_SEARCH_HEIGHT, layout.searchBar().height());
        assertTrue(layout.searchBar().inside(layout.leftPane()));
        assertTrue(layout.listWell().inside(layout.leftPane()));
        assertFalse(layout.searchBar().intersects(layout.listWell()));

        // Right pane: header card, parchment, and 2-column action buttons are disjoint
        assertEquals(TabOverlayLayout.DETAIL_HEADER_HEIGHT, layout.detailHeader().height());
        assertTrue(layout.detailHeader().inside(layout.rightPane()));
        assertTrue(layout.detailParchment().inside(layout.rightPane()));
        assertFalse(layout.detailHeader().intersects(layout.detailParchment()));
        assertEquals(TabOverlayLayout.ACTION_BUTTON_HEIGHT, layout.tradeButton().height());
        assertEquals(TabOverlayLayout.ACTION_BUTTON_HEIGHT, layout.payButton().height());
        assertTrue(layout.tradeButton().width() >= 90, "trade button wide enough for Japanese label");
        assertTrue(layout.payButton().width() >= 90, "pay button wide enough for Japanese label");
        assertFalse(layout.tradeButton().intersects(layout.payButton()));
        assertFalse(layout.detailParchment().intersects(layout.tradeButton()));
        assertFalse(layout.detailParchment().intersects(layout.payButton()));
        assertTrue(layout.payInput().isEmpty());
    }

    @Test
    void payModeReplacesActionButtonsWithAmountInputAndConfirmCancelPair() {
        TabOverlayLayout.UnifiedLayout layout =
                TabOverlayLayout.computeUnified(640, 360, false, false, true, true);

        assertTrue(layout.payMode());
        assertTrue(layout.tradeButton().isEmpty());
        assertTrue(layout.payButton().isEmpty());
        assertEquals(TabOverlayLayout.PAY_INPUT_HEIGHT, layout.payInput().height());
        assertEquals(TabOverlayLayout.ACTION_BUTTON_HEIGHT, layout.payConfirmButton().height());
        assertEquals(TabOverlayLayout.ACTION_BUTTON_HEIGHT, layout.payCancelButton().height());
        assertTrue(layout.payInput().inside(layout.rightPane()));
        assertTrue(layout.payConfirmButton().inside(layout.rightPane()));
        assertTrue(layout.payCancelButton().inside(layout.rightPane()));
        assertFalse(layout.payConfirmButton().intersects(layout.payCancelButton()));
        assertFalse(layout.payInput().intersects(layout.payConfirmButton()));
        assertFalse(layout.noticeBanner().isEmpty());
        assertFalse(layout.detailParchment().intersects(layout.noticeBanner()));
        assertFalse(layout.noticeBanner().intersects(layout.payInput()));
    }

    @Test
    void narrowScreenSwitchesToSinglePaneListAndDetailViews() {
        // Logical width < 360 -> 1-pane list view
        TabOverlayLayout.UnifiedLayout listOnly =
                TabOverlayLayout.computeUnified(320, 200, false, false, false, false);
        assertFalse(listOnly.wide());
        assertFalse(listOnly.narrowDetailView());
        assertInsideScreen(listOnly.window(), 320, 200, "narrow-list");
        assertEquals(TabOverlayLayout.SHORT_HEADER_HEIGHT, listOnly.header().height());
        assertFalse(listOnly.leftPane().isEmpty());
        assertTrue(listOnly.rightPane().isEmpty());
        assertTrue(listOnly.backButton().isEmpty());

        // 1-pane detail view shows back button and hides list pane
        TabOverlayLayout.UnifiedLayout detailOnly =
                TabOverlayLayout.computeUnified(320, 200, false, true, false, false);
        assertFalse(detailOnly.wide());
        assertTrue(detailOnly.narrowDetailView());
        assertTrue(detailOnly.leftPane().isEmpty());
        assertFalse(detailOnly.rightPane().isEmpty());
        assertFalse(detailOnly.backButton().isEmpty());
        assertTrue(detailOnly.backButton().inside(detailOnly.header()));
        assertFalse(detailOnly.backButton().intersects(detailOnly.closeButton()));
        assertTrue(detailOnly.tradeButton().inside(detailOnly.rightPane()));
        assertTrue(detailOnly.payButton().inside(detailOnly.rightPane()));

        // Force single pane even on wider logical width (e.g. physical window < 800x450)
        TabOverlayLayout.UnifiedLayout forced =
                TabOverlayLayout.computeUnified(480, 270, true, false, false, false);
        assertFalse(forced.wide());
        assertTrue(forced.rightPane().isEmpty());
    }

    @Test
    void clampsSafelyAcrossCommonResolutions() {
        int[][] sizes = {{320, 180}, {427, 240}, {480, 270}, {640, 360}, {960, 540}};
        for (int[] size : sizes) {
            for (boolean pay : new boolean[] {false, true}) {
                for (boolean notice : new boolean[] {false, true}) {
                    TabOverlayLayout.UnifiedLayout l =
                            TabOverlayLayout.computeUnified(size[0], size[1], false, false, pay, notice);
                    assertInsideScreen(l.window(), size[0], size[1], size[0] + "x" + size[1]);
                    assertTrue(l.header().inside(l.window()));
                    assertTrue(l.footer().inside(l.window()));
                    assertFalse(l.header().intersects(l.footer()));
                    if (l.wide()) {
                        assertFalse(l.leftPane().intersects(l.rightPane()));
                    }
                }
            }
        }
    }

    @Test
    void scrollAndRowRectCalculationsClampCleanly() {
        TabOverlayLayout.UnifiedLayout layout =
                TabOverlayLayout.computeUnified(640, 360, false, false, false, false);
        int contentH = TabOverlayLayout.listContentHeight(20);
        assertEquals(20 * TabOverlayLayout.ROW_HEIGHT + 19 * TabOverlayLayout.ROW_GAP, contentH);

        int maxScroll = TabOverlayLayout.maxScroll(contentH, layout.listViewport().height());
        assertTrue(maxScroll > 0, "20 players must require scrolling");
        assertEquals(0, TabOverlayLayout.clampScroll(-50, contentH, layout.listViewport().height()));
        assertEquals(
                maxScroll,
                TabOverlayLayout.clampScroll(99_999, contentH, layout.listViewport().height()));

        TabOverlayLayout.Rect row0 =
                TabOverlayLayout.listRowRect(layout.listViewport(), 0, 0, true);
        TabOverlayLayout.Rect row1 =
                TabOverlayLayout.listRowRect(layout.listViewport(), 1, 0, true);
        assertEquals(TabOverlayLayout.ROW_HEIGHT, row0.height());
        assertEquals(row0.bottom() + TabOverlayLayout.ROW_GAP, row1.y());
        assertFalse(row0.intersects(layout.listScrollbar()), "row must not overlap scrollbar");

        TabOverlayLayout.Rect thumbTop =
                TabOverlayLayout.scrollbarThumb(
                        layout.listScrollbar(), contentH, layout.listViewport().height(), 0);
        TabOverlayLayout.Rect thumbBottom =
                TabOverlayLayout.scrollbarThumb(
                        layout.listScrollbar(), contentH, layout.listViewport().height(), maxScroll);
        assertTrue(thumbTop.inside(layout.listScrollbar()));
        assertTrue(thumbBottom.inside(layout.listScrollbar()));
        assertEquals(layout.listScrollbar().y(), thumbTop.y());
        assertEquals(layout.listScrollbar().bottom(), thumbBottom.bottom());

        // When all items fit, scrollbar thumb is empty
        TabOverlayLayout.Rect noThumb =
                TabOverlayLayout.scrollbarThumb(
                        layout.listScrollbar(),
                        TabOverlayLayout.listContentHeight(2),
                        layout.listViewport().height(),
                        0);
        assertTrue(noThumb.isEmpty());
    }

    @Test
    void hitUsesNearestRowCenterAndEdgeTolerance() {
        UUID first = UUID.fromString("11111111-1111-4111-8111-111111111111");
        UUID second = UUID.fromString("22222222-2222-4222-8222-222222222222");
        TabRowRect row1 = new TabRowRect(first, "fugubot1", "fugubot1", 20, 40, 180, 22);
        TabRowRect row2 = new TabRowRect(second, "fugubot2", "fugubot2", 20, 64, 180, 22);
        List<TabRowRect> rows = List.of(row1, row2);

        assertEquals(first, TabOverlayLayout.hit(rows, 80, 50).id());
        assertEquals(second, TabOverlayLayout.hit(rows, 80, 70).id());
        assertNull(TabOverlayLayout.hit(rows, 10, 50));
        assertNotNull(TabOverlayLayout.hit(rows, 80, 86));
        assertNull(TabOverlayLayout.hit(rows, 80, 90));
    }
}
