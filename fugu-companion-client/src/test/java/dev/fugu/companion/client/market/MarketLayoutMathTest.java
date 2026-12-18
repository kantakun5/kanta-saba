package dev.fugu.companion.client.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.market.MarketLayoutMath.Layout;
import dev.fugu.companion.client.market.MarketLayoutMath.PriceBounds;
import dev.fugu.companion.client.market.MarketLayoutMath.Rect;
import dev.fugu.companion.client.market.MarketSnapshot.CandleBar;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarketLayoutMathTest {
    @Test
    void layoutFitsInside720pAndSmallWindowWithNoOverlap() {
        int[][] sizes = {{640, 360}, {480, 270}, {854, 480}};
        for (int[] s : sizes) {
            for (boolean fx : new boolean[] {false, true}) {
                Layout layout = MarketLayoutMath.compute(s[0], s[1], fx);
                Rect screen = new Rect(0, 0, s[0], s[1]);
                assertTrue(screen.containsRect(layout.panel()));
                assertTrue(screen.containsRect(layout.tabBar()));
                assertFalse(layout.leftPane().intersects(layout.rightPane()));
                assertTrue(layout.leftPane().containsRect(layout.leftHeader()));
                assertTrue(layout.leftPane().containsRect(layout.instrumentRail()));
                assertTrue(layout.rightPane().containsRect(layout.rightHeader()));
                assertTrue(layout.rightPane().containsRect(layout.chartWell()));
                assertTrue(layout.rightPane().containsRect(layout.orderDeck()));
                assertTrue(layout.rightPane().containsRect(layout.statusBar()));
                assertFalse(layout.chartWell().intersects(layout.orderDeck()));
                assertFalse(layout.orderDeck().intersects(layout.statusBar()));
                assertTrue(layout.rightPane().containsRect(layout.summaryStrip()));
                assertTrue(layout.rightPane().containsRect(layout.listWell()));
                assertFalse(layout.summaryStrip().intersects(layout.listWell()));
                if (fx) {
                    assertTrue(layout.fxInfoStrip().height() > 0);
                    assertFalse(layout.fxInfoStrip().intersects(layout.chartWell()));
                } else {
                    assertEquals(0, layout.fxInfoStrip().height());
                }
                // All 11 instruments fit cleanly in the left rail on 720p (guiScale=2 -> 640x360)
                if (s[1] >= 360) {
                    Rect lastRow = layout.instrumentRow(10, 11);
                    assertTrue(layout.instrumentRail().containsRect(lastRow));
                }
            }
        }
    }

    @Test
    void fiveTabsFitInsidePanelWidthTabBarWithoutOverlap() {
        // B-238 Visual QA P1: 5-tab bar spans the full panel width so 「チャート・売買」 fits.
        int[][] sizes = {{640, 360}, {854, 480}};
        for (int[] s : sizes) {
            Layout layout = MarketLayoutMath.compute(s[0], s[1], false);
            assertTrue(layout.tabBar().width() >= 400, "tabBar too narrow at " + s[0] + "x" + s[1]);
            assertEquals(layout.panel().x() + 4, layout.tabBar().x());
            for (int i = 0; i < 5; i++) {
                Rect tab = layout.tabRect(i);
                assertTrue(layout.tabBar().containsRect(tab), "tab " + i + " escapes tabBar");
                assertTrue(tab.width() >= 72, "tab " + i + " too narrow: " + tab.width());
                if (i > 0) {
                    Rect prev = layout.tabRect(i - 1);
                    assertFalse(prev.intersects(tab), "tabs " + (i - 1) + " and " + i + " overlap");
                    assertTrue(prev.right() <= tab.x(), "tabs out of order at " + i);
                }
            }
            Rect last = layout.tabRect(4);
            assertEquals(layout.tabBar().right(), last.right());
        }
    }

    @Test
    void chartColorsPassWcagAAOnChartBg() {
        assertTrue(McUiPalette.contrastRatio(MarketLayoutMath.CHART_BULL, MarketLayoutMath.CHART_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(MarketLayoutMath.CHART_BEAR, MarketLayoutMath.CHART_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(MarketLayoutMath.CHART_FLAT, MarketLayoutMath.CHART_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(MarketLayoutMath.CHART_LINE, MarketLayoutMath.CHART_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(MarketLayoutMath.CHART_AXIS_TEXT, MarketLayoutMath.CHART_BG) >= 7.0);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.TEXT_PRIMARY, McUiPalette.WELL_BG) >= 4.5);
    }

    @Test
    void priceBoundsHandlesFlatAndVaryingCandles() {
        PriceBounds flat =
                MarketLayoutMath.computePriceBounds(
                        List.of(new CandleBar(1L, "01:00", 10_000L, 10_000L, 10_000L, 10_000L, 0L, "")));
        assertTrue(flat.maxMinor() > flat.minMinor());
        int midY = MarketLayoutMath.priceToY(10_000L, flat, 10, 100);
        assertTrue(midY >= 10 && midY <= 109);

        PriceBounds varied =
                MarketLayoutMath.computePriceBounds(
                        List.of(
                                new CandleBar(1L, "01:00", 10_000L, 11_000L, 9_500L, 10_800L, 50_000L, ""),
                                new CandleBar(2L, "01:10", 10_800L, 12_000L, 10_200L, 11_500L, 80_000L, "")));
        assertTrue(varied.minMinor() < 9_500L);
        assertTrue(varied.maxMinor() > 12_000L);
        assertEquals(80_000L, varied.maxVolume());
    }

    @Test
    void toastRectsAvoidRaidHudAndStackCleanly() {
        List<Rect> normal = MarketLayoutMath.computeToastRects(640, 360, 2, false, false);
        assertEquals(2, normal.size());
        assertFalse(normal.get(0).intersects(normal.get(1)));
        assertTrue(normal.get(0).right() <= 640);

        List<Rect> shifted = MarketLayoutMath.computeToastRects(640, 360, 1, true, true);
        assertEquals(1, shifted.size());
        assertTrue(shifted.get(0).right() < normal.get(0).x() + 40);
        assertTrue(shifted.get(0).y() > normal.get(0).y());
        assertTrue(MarketLayoutMath.computeToastRects(300, 220, 1, true, false).isEmpty());
    }

    @Test
    void formatHelpersAreReadable() {
        assertEquals("¥1,250", MarketLayoutMath.formatCoins(125_000L));
        assertEquals("¥105.50", MarketLayoutMath.formatCoins(10_550L));
        assertEquals("+¥250", MarketLayoutMath.formatSignedCoins(25_000L));
        assertEquals("-¥100", MarketLayoutMath.formatSignedCoins(-10_000L));
        assertEquals("+3.5%", MarketLayoutMath.formatDeltaBps(350));
    }
}
