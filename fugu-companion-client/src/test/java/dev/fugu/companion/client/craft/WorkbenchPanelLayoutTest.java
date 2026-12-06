package dev.fugu.companion.client.craft;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.craft.WorkbenchPanelLayout.Mode;
import dev.fugu.companion.client.craft.WorkbenchPanelLayout.Plan;
import dev.fugu.companion.client.craft.WorkbenchPanelLayout.Rect;
import org.junit.jupiter.api.Test;

final class WorkbenchPanelLayoutTest {
    @Test
    void expandsCleanlyRightOfWorkbenchWithAndWithoutRecipeBookAtGuiScale2() {
        // 1280x720 at GUI Scale 2 -> 640x360
        Plan closed = WorkbenchPanelLayout.solve(640, 360, 232, 97, 176, 166, false, true);
        assertEquals(Mode.EXPANDED, closed.mode());
        assertFalse(closed.compactLabels());
        assertEquals(414, closed.panelRect().x());
        assertEquals(97, closed.panelRect().y());
        assertEquals(148, closed.panelRect().w());
        assertEquals(166, closed.panelRect().h());
        assertInBoundsAndDisjoint(closed, 640, 360, 232, 97, 176, 166);

        // Recipe book open shifts wbLeft right by 77px (232 -> 309)
        Plan recipeOpen = WorkbenchPanelLayout.solve(640, 360, 309, 97, 176, 166, false, true);
        assertEquals(Mode.EXPANDED, recipeOpen.mode());
        assertFalse(recipeOpen.compactLabels());
        assertEquals(491, recipeOpen.panelRect().x());
        assertEquals(145, recipeOpen.panelRect().w());
        assertInBoundsAndDisjoint(recipeOpen, 640, 360, 309, 97, 176, 166);
    }

    @Test
    void adaptsToCompactModeAutoCollapseAndManualCollapseAcrossNarrowViewports() {
        // 1280x720 at GUI Scale 3 -> 426x240, recipe book closed -> compact expanded
        Plan scale3Closed = WorkbenchPanelLayout.solve(426, 240, 125, 37, 176, 166, false, true);
        assertEquals(Mode.EXPANDED, scale3Closed.mode());
        assertTrue(scale3Closed.compactLabels());
        assertEquals(115, scale3Closed.panelRect().w());
        assertInBoundsAndDisjoint(scale3Closed, 426, 240, 125, 37, 176, 166);

        // GUI Scale 3 with recipe book open (wbLeft=202) -> auto-collapses to right chip
        Plan scale3Open = WorkbenchPanelLayout.solve(426, 240, 202, 37, 176, 166, false, true);
        assertEquals(Mode.COLLAPSED_AUTO, scale3Open.mode());
        assertTrue(scale3Open.panelRect().isEmpty());
        assertTrue(scale3Open.ctaRect().isEmpty());
        assertTrue(scale3Open.chipCompactLabel());
        assertInBoundsAndDisjoint(scale3Open, 426, 240, 202, 37, 176, 166);

        // Manual collapse when space is ample
        Plan manual = WorkbenchPanelLayout.solve(640, 360, 232, 97, 176, 166, true, true);
        assertEquals(Mode.COLLAPSED_MANUAL, manual.mode());
        assertFalse(manual.chipCompactLabel());
        assertInBoundsAndDisjoint(manual, 640, 360, 232, 97, 176, 166);

        // Ultra-narrow right margin but space above workbench -> above-workbench chip
        Plan above = WorkbenchPanelLayout.solve(320, 240, 140, 40, 176, 166, false, true);
        assertEquals(Mode.COLLAPSED_AUTO, above.mode());
        assertTrue(above.toggleRect().bottom() <= 40);
        assertInBoundsAndDisjoint(above, 320, 240, 140, 40, 176, 166);

        // No snapshot -> always hidden
        assertEquals(Mode.HIDDEN, WorkbenchPanelLayout.solve(640, 360, 232, 97, 176, 166, false, false).mode());

        // Extremely cramped viewport where neither right nor top fits -> hidden
        assertEquals(Mode.HIDDEN, WorkbenchPanelLayout.solve(180, 170, 2, 2, 176, 166, false, true).mode());

        // Rect.contains boundary checks
        Rect box = new Rect(10, 20, 30, 40);
        assertTrue(box.contains(10.0, 20.0));
        assertTrue(box.contains(39.9, 59.9));
        assertFalse(box.contains(9.9, 20.0));
        assertFalse(box.contains(40.0, 20.0));
        assertFalse(box.contains(10.0, 60.0));
        assertFalse(WorkbenchPanelLayout.EMPTY.contains(0.0, 0.0));
    }

    private static void assertInBoundsAndDisjoint(
            Plan plan, int sw, int sh, int wbX, int wbY, int wbW, int wbH) {
        Rect wb = new Rect(wbX, wbY, wbW, wbH);
        if (!plan.panelRect().isEmpty()) {
            assertInside(plan.panelRect(), sw, sh);
            assertFalse(overlaps(plan.panelRect(), wb), "panel overlaps workbench");
            assertContains(plan.panelRect(), plan.toggleRect());
            assertContains(plan.panelRect(), plan.ctaRect());
            assertFalse(overlaps(plan.toggleRect(), plan.ctaRect()), "toggle overlaps cta");
        } else if (!plan.toggleRect().isEmpty()) {
            assertInside(plan.toggleRect(), sw, sh);
            assertFalse(overlaps(plan.toggleRect(), wb), "chip overlaps workbench");
        }
    }

    private static void assertInside(Rect r, int sw, int sh) {
        assertTrue(r.x() >= 0 && r.y() >= 0 && r.right() <= sw && r.bottom() <= sh, "out of bounds: " + r);
    }

    private static void assertContains(Rect outer, Rect inner) {
        assertTrue(
                inner.x() >= outer.x()
                        && inner.y() >= outer.y()
                        && inner.right() <= outer.right()
                        && inner.bottom() <= outer.bottom(),
                inner + " not inside " + outer);
    }

    private static boolean overlaps(Rect a, Rect b) {
        return a.x() < b.right() && a.right() > b.x() && a.y() < b.bottom() && a.bottom() > b.y();
    }
}
