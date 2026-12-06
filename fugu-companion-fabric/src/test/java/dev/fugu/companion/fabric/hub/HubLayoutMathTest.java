package dev.fugu.companion.fabric.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class HubLayoutMathTest {

    @Test
    void guaranteesZeroOverlapAndContainmentAcrossAllTargetResolutions() {
        int[][] resolutions = {
            {320, 200},
            {427, 240},
            {640, 360},
            {854, 480},
            {1920, 1080}
        };
        for (int[] res : resolutions) {
            int w = res[0];
            int h = res[1];
            HubLayoutMath.Rect screen = new HubLayoutMath.Rect(0, 0, w, h);
            HubLayoutMath.Layout layout = HubLayoutMath.compute(w, h);
            String tag = w + "x" + h;

            assertTrue(layout.frame().containedWithin(screen), "frame out of bounds at " + tag);
            assertEquals(1, layout.columns(), "list pane uses 1 column at " + tag);

            if (w == 640 && h == 360) {
                assertTrue(layout.twoPane(), "640x360 should be 2-pane");
                assertEquals(592, layout.frame().w(), "640x360 frame width");
                assertEquals(328, layout.frame().h(), "640x360 frame height");
            } else if (w <= 427) {
                assertFalse(layout.twoPane(), tag + " should use narrow 1-pane fallback");
            } else {
                assertTrue(layout.twoPane(), tag + " should be 2-pane");
            }

            // Top chrome + body containment and non-overlap
            List<HubLayoutMath.Rect> topChrome =
                    List.of(layout.header(), layout.tabBar(), layout.searchBar());
            for (int i = 0; i < topChrome.size(); i++) {
                HubLayoutMath.Rect a = topChrome.get(i);
                assertTrue(a.w() > 0 && a.h() > 0, "non-empty chrome " + i + " at " + tag);
                assertTrue(a.containedWithin(layout.frame()), "chrome " + i + " escaped frame at " + tag);
                for (int j = i + 1; j < topChrome.size(); j++) {
                    assertFalse(a.intersects(topChrome.get(j)), "chrome overlap at " + tag);
                }
                assertFalse(a.intersects(layout.listPane()), "chrome overlaps listPane at " + tag);
                assertFalse(a.intersects(layout.inspectorPane()), "chrome overlaps inspectorPane at " + tag);
            }

            assertTrue(layout.listPane().w() > 0 && layout.listPane().h() > 0, "non-empty listPane at " + tag);
            assertTrue(layout.listPane().containedWithin(layout.frame()), "listPane escaped frame at " + tag);
            assertTrue(layout.inspectorPane().w() > 0 && layout.inspectorPane().h() > 0, "non-empty inspectorPane at " + tag);
            assertTrue(layout.inspectorPane().containedWithin(layout.frame()), "inspectorPane escaped frame at " + tag);

            if (layout.twoPane()) {
                assertFalse(layout.listPane().intersects(layout.inspectorPane()), "list and inspector overlap at " + tag);
            }

            // Inspector sub-regions containment and non-overlap (legacy + dynamic input/2-row footer)
            assertEquals(layout.inspectorContent(), layout.inspectorContentRect(false, 4));
            assertEquals(layout.inspectorFooter(), layout.inspectorFooterRect(4));
            assertEquals(layout.inspectorScrollbarRect(), layout.inspectorScrollbarRect(false, 4));

            for (boolean hasInput : new boolean[] {false, true}) {
                for (int actionCount : new int[] {0, 4, 5, 8}) {
                    HubLayoutMath.Rect iHeader = layout.inspectorHeader();
                    HubLayoutMath.Rect iContent = layout.inspectorContentRect(hasInput, actionCount);
                    HubLayoutMath.Rect iInput = layout.inspectorInputRect(hasInput, actionCount);
                    HubLayoutMath.Rect iFooter = layout.inspectorFooterRect(actionCount);
                    HubLayoutMath.Rect iScroll = layout.inspectorScrollbarRect(hasInput, actionCount);
                    String modeTag = tag + " input=" + hasInput + " actions=" + actionCount;

                    List<HubLayoutMath.Rect> inspectorRegions = hasInput
                            ? List.of(iHeader, iContent, iInput, iFooter)
                            : List.of(iHeader, iContent, iFooter);
                    for (int i = 0; i < inspectorRegions.size(); i++) {
                        HubLayoutMath.Rect a = inspectorRegions.get(i);
                        assertTrue(a.w() > 0 && a.h() > 0, "non-empty inspector region " + i + " at " + modeTag);
                        assertTrue(a.containedWithin(layout.inspectorPane()), "inspector region " + i + " escaped pane at " + modeTag);
                        for (int j = i + 1; j < inspectorRegions.size(); j++) {
                            assertFalse(a.intersects(inspectorRegions.get(j)), "inspector region overlap at " + modeTag);
                        }
                    }
                    if (hasInput) {
                        assertTrue(iInput.h() >= 20 && iInput.h() <= 22, "input height 20..22 at " + modeTag);
                    }
                    if (actionCount > 4) {
                        assertTrue(iFooter.h() > layout.inspectorFooterRect(4).h(), "2-row footer taller at " + modeTag);
                    }
                    assertTrue(iScroll.containedWithin(iContent), "inspector scrollbar escaped content at " + modeTag);
                }
            }

            // Verify 10 tabs fit inside tabBar without overlap
            for (int i = 0; i < 10; i++) {
                HubLayoutMath.Rect t1 = layout.tabRect(i, 10);
                assertTrue(t1.w() > 0 && t1.containedWithin(layout.tabBar()), "tab " + i + " at " + tag);
                for (int j = i + 1; j < 10; j++) {
                    assertFalse(t1.intersects(layout.tabRect(j, 10)), "tab overlap at " + tag);
                }
            }

            // Verify list cards fit inside listPane horizontally without colliding with scrollbar or each other
            HubLayoutMath.Rect sb = layout.scrollbarRect();
            assertTrue(sb.containedWithin(layout.listPane()), "list scrollbar escaped listPane at " + tag);
            for (int i = 0; i < 5; i++) {
                HubLayoutMath.Rect c = layout.cardRect(i, 0);
                assertTrue(c.x() >= layout.listPane().x() && c.right() <= sb.x(), "card x bounds at " + tag);
                assertFalse(c.intersects(sb), "card overlaps scrollbar at " + tag);
                if (i > 0) {
                    assertFalse(c.intersects(layout.cardRect(i - 1, 0)), "adjacent card overlap at " + tag);
                }
            }
        }
    }

    @Test
    void footerButtonWidthsNeverOverflowAcrossNarrowAndWideContainers() {
        int[] fiveStakes = {36, 42, 48, 56, 64};
        int gap = 4;
        for (int availW : new int[] {0, 12, 40, 80, 150, 220, 292, 400}) {
            int[] widths = HubLayoutMath.distributeFooterButtonWidths(fiveStakes, availW, gap);
            assertEquals(fiveStakes.length, widths.length);
            int cursor = 0;
            for (int i = 0; i < widths.length; i++) {
                assertTrue(widths[i] >= 0, "negative width at availW=" + availW);
                if (widths[i] > 0) {
                    int right = cursor + widths[i];
                    assertTrue(right <= availW, "button " + i + " overflowed availW=" + availW + ": right=" + right);
                    cursor = right + gap;
                }
            }
        }
    }
}
