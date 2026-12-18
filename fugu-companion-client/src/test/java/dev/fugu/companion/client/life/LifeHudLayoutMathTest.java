package dev.fugu.companion.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeHudLayoutMath.HudRects;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import org.junit.jupiter.api.Test;

class LifeHudLayoutMathTest {
    @Test
    void subRectsStayInsideBoxAndSlotsAreDisjoint() {
        Rect box = new Rect(6, 300, 188, 44);
        HudRects rects = LifeHudLayoutMath.subdivide(box);
        assertEquals(box, rects.box());
        assertTrue(box.containsRect(rects.mainBadge()), rects.mainBadge().toString());
        assertTrue(box.containsRect(rects.xpBar()), rects.xpBar().toString());
        assertTrue(box.containsRect(rects.skillSlot1()), rects.skillSlot1().toString());
        assertTrue(box.containsRect(rects.skillSlot2()), rects.skillSlot2().toString());
        assertTrue(box.containsRect(rects.pinnedLine()), rects.pinnedLine().toString());
        assertFalse(rects.skillSlot1().intersects(rects.skillSlot2()));
        assertFalse(rects.skillSlot1().intersects(rects.mainBadge()));
        assertTrue(rects.floatArea().bottom() <= box.y(), "float area sits above the box");
        assertTrue(rects.floatArea().y() >= 0);
    }

    @Test
    void tinyAndEmptyBoxesClampSafely() {
        HudRects tiny = LifeHudLayoutMath.subdivide(new Rect(0, 0, 8, 6));
        assertTrue(tiny.skillSlot1().width() >= 0);
        assertTrue(tiny.pinnedLine().height() >= 1 || tiny.pinnedLine().isEmpty());

        HudRects empty = LifeHudLayoutMath.subdivide(null);
        assertTrue(empty.mainBadge().isEmpty());
        assertEquals(new Rect(0, 0, 0, 0), LifeHudLayoutMath.xpFillRect(empty.xpBar(), 0.5));
    }

    @Test
    void everySubRectIsInsideBoxOrEmptyAtTinySizes() {
        int[] sizes = {1, 2, 3, 5, 8, 16, 64, 188};
        for (int w : sizes) {
            for (int h : new int[] {1, 2, 3, 4, 6, 10, 44}) {
                for (int[] origin : new int[][] {{0, 0}, {6, 300}}) {
                    Rect box = new Rect(origin[0], origin[1], w, h);
                    HudRects rects = LifeHudLayoutMath.subdivide(box);
                    String ctx = "box=" + box;
                    assertInsideOrEmpty(box, rects.mainBadge(), ctx);
                    assertInsideOrEmpty(box, rects.xpBar(), ctx);
                    assertInsideOrEmpty(box, rects.skillSlot1(), ctx);
                    assertInsideOrEmpty(box, rects.skillSlot2(), ctx);
                    assertInsideOrEmpty(box, rects.pinnedLine(), ctx);
                    assertTrue(rects.floatArea().y() >= 0, ctx + " floatArea=" + rects.floatArea());
                }
            }
        }
    }

    @Test
    void smallestBoxEmptiesOverflowingSlotsAndLineButNormalBoxKeepsThem() {
        HudRects min = LifeHudLayoutMath.subdivide(new Rect(0, 0, 1, 1));
        assertTrue(min.skillSlot2().isEmpty(), "slot2 must not overflow a 1x1 box: " + min.skillSlot2());
        assertTrue(min.pinnedLine().isEmpty(), "pinned line must not overflow a 1x1 box: " + min.pinnedLine());

        HudRects normal = LifeHudLayoutMath.subdivide(new Rect(6, 300, 188, 44));
        assertFalse(normal.skillSlot2().isEmpty(), "normal box keeps skillSlot2");
        assertFalse(normal.pinnedLine().isEmpty(), "normal box keeps pinnedLine");
    }

    private static void assertInsideOrEmpty(Rect box, Rect sub, String ctx) {
        assertTrue(
                sub.isEmpty() || box.containsRect(sub),
                ctx + " sub=" + sub + " must be inside the box or empty");
    }

    @Test
    void xpFillScalesAndClamps() {
        Rect bar = new Rect(10, 20, 100, 3);
        assertEquals(0, LifeHudLayoutMath.xpFillRect(bar, 0.0).width());
        assertEquals(50, LifeHudLayoutMath.xpFillRect(bar, 0.5).width());
        assertEquals(100, LifeHudLayoutMath.xpFillRect(bar, 1.0).width());
        assertEquals(100, LifeHudLayoutMath.xpFillRect(bar, 1.7).width());
        assertEquals(0, LifeHudLayoutMath.xpFillRect(bar, -0.2).width());
        assertEquals(bar.x(), LifeHudLayoutMath.xpFillRect(bar, 0.5).x());
    }
}
