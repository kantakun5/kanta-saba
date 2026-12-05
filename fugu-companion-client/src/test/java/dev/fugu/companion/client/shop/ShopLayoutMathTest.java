package dev.fugu.companion.client.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.shop.ShopLayoutMath.Layout;
import dev.fugu.companion.client.shop.ShopLayoutMath.PaginationState;
import dev.fugu.companion.client.shop.ShopLayoutMath.Rect;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShopLayoutMathTest {
    @Test
    void zeroOverlapAndWithinBoundsAcrossResolutions() {
        int[][] sizes = {
            {1280, 720},
            {854, 480},
            {640, 360},
            {427, 240},
            {360, 220}
        };
        for (int[] sz : sizes) {
            int w = sz[0];
            int h = sz[1];
            Layout l = ShopLayoutMath.compute(w, h);
            Rect screen = new Rect(0, 0, w, h);

            assertTrue(screen.containsRect(l.panel()), "panel outside screen at " + w + "x" + h);
            assertTrue(screen.containsRect(l.tabBar()), "tabBar outside screen at " + w + "x" + h);
            assertFalse(l.tabBar().intersects(l.panel()), "tabBar intersects panel at " + w + "x" + h);
            assertEquals(l.rightPane().y(), l.tabBar().bottom(), "tabBar must sit directly atop rightPane");
            assertTrue(l.panel().containsRect(l.leftPane()), "leftPane outside panel");
            assertTrue(l.panel().containsRect(l.rightPane()), "rightPane outside panel");
            assertFalse(l.leftPane().intersects(l.rightPane()), "leftPane overlaps rightPane");

            List<Rect> leftChildren = new java.util.ArrayList<>(List.of(
                    l.previewHeader(),
                    l.modelPreview(),
                    l.moodArea(),
                    l.speechBox(),
                    l.quickChips(),
                    l.inputBox(),
                    l.sendButton()));
            if (!l.dockHint().isEmpty()) {
                leftChildren.add(l.dockHint());
            }
            for (int i = 0; i < leftChildren.size(); i++) {
                Rect a = leftChildren.get(i);
                assertFalse(a.isEmpty(), "empty left rect index " + i + " at " + w + "x" + h);
                assertTrue(l.leftPane().containsRect(a), "left child " + i + " escapes leftPane at " + w + "x" + h);
                for (int j = i + 1; j < leftChildren.size(); j++) {
                    assertFalse(
                            a.intersects(leftChildren.get(j)),
                            "left children " + i + " and " + j + " overlap at " + w + "x" + h);
                }
            }

            List<Rect> rightChildren =
                    List.of(l.rightHeader(), l.searchRow(), l.itemGrid(), l.footer());
            for (int i = 0; i < rightChildren.size(); i++) {
                Rect a = rightChildren.get(i);
                assertFalse(a.isEmpty(), "empty right rect index " + i + " at " + w + "x" + h);
                assertTrue(l.rightPane().containsRect(a), "right child " + i + " escapes rightPane at " + w + "x" + h);
                for (int j = i + 1; j < rightChildren.size(); j++) {
                    assertFalse(
                            a.intersects(rightChildren.get(j)),
                            "right children " + i + " and " + j + " overlap at " + w + "x" + h);
                }
            }

            List<Rect> cells = l.gridCells(l.itemsPerPage(), ShopLayoutMath.DEFAULT_SLOT_CELL_HEIGHT);
            assertFalse(cells.isEmpty(), "gridCells empty at " + w + "x" + h);
            for (int i = 0; i < cells.size(); i++) {
                assertTrue(l.itemGrid().containsRect(cells.get(i)), "grid cell escapes itemGrid at " + w + "x" + h);
                for (int j = i + 1; j < cells.size(); j++) {
                    assertFalse(cells.get(i).intersects(cells.get(j)));
                }
            }

            List<Rect> hub = l.hubCells(9);
            assertEquals(9, hub.size(), "all 9 hub cells must fit at " + w + "x" + h);
            for (int i = 0; i < hub.size(); i++) {
                assertTrue(l.itemGrid().containsRect(hub.get(i)), "hub cell escapes itemGrid at " + w + "x" + h);
                for (int j = i + 1; j < hub.size(); j++) {
                    assertFalse(hub.get(i).intersects(hub.get(j)));
                }
            }
        }
    }

    @Test
    void planCDensityYieldsFiveByFourTwentySlotsAtGuiScale2() {
        Layout hd = ShopLayoutMath.compute(1280, 720);
        Layout gui2 = ShopLayoutMath.compute(640, 360);
        Layout gui3 = ShopLayoutMath.compute(427, 240);

        assertEquals(5, gui2.columns());
        assertEquals(4, gui2.rows());
        assertEquals(20, gui2.itemsPerPage());
        assertEquals(3, gui2.hubColumns());
        assertEquals(9, gui2.hubCells(9).size());
        assertEquals(190, gui2.itemGrid().height());

        assertEquals(5, hd.columns());
        assertEquals(20, hd.itemsPerPage());
        assertEquals(3, hd.hubColumns());
        assertEquals(9, hd.hubCells(9).size());
        assertEquals(3, gui3.hubColumns());
        assertEquals(9, gui3.hubCells(9).size());
    }

    @Test
    void compactPriceFormattersFormatExpectedUnits() {
        assertEquals("無料", ShopLayoutMath.formatCompactPrice(0L, 2));
        assertEquals("¥180", ShopLayoutMath.formatCompactPrice(18_000L, 2));
        assertEquals("¥950", ShopLayoutMath.formatCompactPrice(95_000L, 2));
        assertEquals("¥1.2k", ShopLayoutMath.formatCompactPrice(120_000L, 2));
        assertEquals("¥1.4k", ShopLayoutMath.formatCompactPrice(140_000L, 2));
        assertEquals("¥24.3k", ShopLayoutMath.formatCompactPrice(2_425_000L, 2));
        assertEquals("¥250k", ShopLayoutMath.formatCompactPrice(25_000_000L, 2));
        assertEquals("¥2.5M", ShopLayoutMath.formatCompactPrice(250_000_000L, 2));

        assertEquals("¥0", ShopLayoutMath.formatCompactSignedPrice(0L, 2));
        assertEquals("+¥180", ShopLayoutMath.formatCompactSignedPrice(18_000L, 2));
        assertEquals("+¥1.7k", ShopLayoutMath.formatCompactSignedPrice(172_657L, 2));
        assertEquals("+¥2.5M", ShopLayoutMath.formatCompactSignedPrice(2_500_000L, 0));
        assertEquals("無料", ShopLayoutMath.formatCompactPrice(-100L, 2));
        assertEquals("¥1k", ShopLayoutMath.formatCompactPrice(99_950L, 2));
        assertEquals("¥100k", ShopLayoutMath.formatCompactPrice(9_995_000L, 2));
        assertEquals("¥1M", ShopLayoutMath.formatCompactPrice(99_950_000L, 2));
    }

    @Test
    void bpsPercentFormatsWholeAndFractionalPercentages() {
        assertEquals("0%", ShopLayoutMath.formatBpsPercent(0));
        assertEquals("0.5%", ShopLayoutMath.formatBpsPercent(50));
        assertEquals("1.25%", ShopLayoutMath.formatBpsPercent(125));
        assertEquals("2%", ShopLayoutMath.formatBpsPercent(200));
        assertEquals("1.5%", ShopLayoutMath.formatBpsPercent(-150));
    }

    @Test
    void effectivePaginationTracksLocalAndServerPages() {
        // Pokke: 15 items, perPage=20, serverTotal=1
        PaginationState pokke1 = ShopLayoutMath.computePagination(0, 1, 0, 15, 20);
        assertEquals("1/1", pokke1.label());
        assertFalse(pokke1.hasPrev());
        assertFalse(pokke1.hasNext());
        assertEquals(0, pokke1.clampedScrollIndex());

        // Lila: 37 items, perPage=20, serverTotal=1
        PaginationState lila1 = ShopLayoutMath.computePagination(0, 1, 0, 37, 20);
        assertEquals("1/2", lila1.label());
        assertFalse(lila1.hasPrev());
        assertTrue(lila1.hasNext());

        PaginationState lila2 = ShopLayoutMath.computePagination(0, 1, 20, 37, 20);
        assertEquals("2/2", lila2.label());
        assertTrue(lila2.hasPrev());
        assertFalse(lila2.hasNext());
        assertEquals(20, lila2.clampedScrollIndex());
        assertEquals(17, 37 - lila2.clampedScrollIndex());

        // Single page: 8 items, perPage=20, serverTotal=1
        PaginationState single = ShopLayoutMath.computePagination(0, 1, 0, 8, 20);
        assertEquals("1/1", single.label());
        assertFalse(single.hasPrev());
        assertFalse(single.hasNext());

        // Multi server pages: serverPage=0, serverTotal=3, 10 items, perPage=20
        PaginationState multi = ShopLayoutMath.computePagination(0, 3, 0, 10, 20);
        assertEquals("1/3", multi.label());
        assertFalse(multi.hasPrev());
        assertTrue(multi.hasNext());
    }
}
