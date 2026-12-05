package dev.fugu.companion.client.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.shop.ShopLayoutMath.Layout;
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
            assertTrue(l.panel().containsRect(l.leftPane()), "leftPane outside panel");
            assertTrue(l.panel().containsRect(l.rightPane()), "rightPane outside panel");
            assertFalse(l.leftPane().intersects(l.rightPane()), "leftPane overlaps rightPane");

            List<Rect> leftChildren =
                    List.of(
                            l.previewHeader(),
                            l.modelPreview(),
                            l.speechBox(),
                            l.quickChips(),
                            l.inputBox(),
                            l.sendButton());
            for (int i = 0; i < leftChildren.size(); i++) {
                Rect a = leftChildren.get(i);
                assertFalse(a.isEmpty(), "empty left rect index " + i + " at " + w + "x" + h);
                assertTrue(l.leftPane().containsRect(a), "left child " + i + " escapes leftPane");
                for (int j = i + 1; j < leftChildren.size(); j++) {
                    assertFalse(
                            a.intersects(leftChildren.get(j)),
                            "left children " + i + " and " + j + " overlap at " + w + "x" + h);
                }
            }

            List<Rect> rightChildren =
                    List.of(l.rightHeader(), l.tabBar(), l.itemGrid(), l.footer());
            for (int i = 0; i < rightChildren.size(); i++) {
                Rect a = rightChildren.get(i);
                assertFalse(a.isEmpty(), "empty right rect index " + i + " at " + w + "x" + h);
                assertTrue(l.rightPane().containsRect(a), "right child " + i + " escapes rightPane");
                for (int j = i + 1; j < rightChildren.size(); j++) {
                    assertFalse(
                            a.intersects(rightChildren.get(j)),
                            "right children " + i + " and " + j + " overlap at " + w + "x" + h);
                }
            }

            List<Rect> cells = l.gridCells(l.itemsPerPage(), ShopLayoutMath.DEFAULT_ITEM_CELL_HEIGHT);
            assertFalse(cells.isEmpty());
            for (int i = 0; i < cells.size(); i++) {
                assertTrue(l.itemGrid().containsRect(cells.get(i)));
                for (int j = i + 1; j < cells.size(); j++) {
                    assertFalse(cells.get(i).intersects(cells.get(j)));
                }
            }
        }
    }

    @Test
    void responsiveColumnsScaleWithWidth() {
        Layout hd = ShopLayoutMath.compute(1280, 720);
        Layout gui2 = ShopLayoutMath.compute(640, 360);
        Layout gui3 = ShopLayoutMath.compute(427, 240);

        assertEquals(4, hd.columns());
        assertEquals(3, gui2.columns());
        assertEquals(2, gui3.columns());
        assertEquals(3, hd.hubColumns());
        assertEquals(3, gui2.hubColumns());
        assertEquals(3, gui3.hubColumns());
        assertEquals(9, hd.hubCells(9).size());
        assertEquals(9, gui3.hubCells(9).size());
    }
}
