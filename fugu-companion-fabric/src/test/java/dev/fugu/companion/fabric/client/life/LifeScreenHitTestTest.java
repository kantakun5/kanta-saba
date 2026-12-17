package dev.fugu.companion.fabric.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeJob;
import dev.fugu.companion.client.life.LifeUiLayoutMath;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import java.util.List;
import org.junit.jupiter.api.Test;

class LifeScreenHitTestTest {

    private static LifeUiLayoutMath.Layout layout() {
        return LifeUiLayoutMath.compute(800, 400);
    }

    @Test
    void badgePriorityWinsOverRowEvenWhenBadgeRegisteredFirst() {
        // Regression shape of C-P1-1: legacy registration put the badge before the row,
        // and reverse-scan hit-testing then matched the enclosing row first.
        Rect row = layout().roster().jobRows().get(0);
        Rect badge = layout().roster().mainBadgeRect(row);
        Rect button = layout().roster().directButtonRect(row);
        List<LifeScreenHitTest.Entry> legacyOrder =
                List.of(
                        new LifeScreenHitTest.Entry(badge, LifeScreenHitTest.PRIORITY_INTERACTIVE, "badge"),
                        new LifeScreenHitTest.Entry(row, LifeScreenHitTest.PRIORITY_ROW, "row"),
                        new LifeScreenHitTest.Entry(button, LifeScreenHitTest.PRIORITY_INTERACTIVE, "direct"));

        double badgeX = badge.x() + 1.0;
        double badgeY = badge.y() + 1.0;
        assertTrue(row.contains(badgeX, badgeY), "badge point must also be inside the row");
        assertEquals("badge", LifeScreenHitTest.pick(legacyOrder, badgeX, badgeY).id());
        assertEquals("direct", LifeScreenHitTest.pick(legacyOrder, button.x() + 1.0, button.y() + 1.0).id());
    }

    @Test
    void rosterEntriesPickRowBadgeAndButtonAtTheirOwnPoints() {
        Rect row = layout().roster().jobRows().get(3);
        Rect badge = layout().roster().mainBadgeRect(row);
        Rect button = layout().roster().directButtonRect(row);
        List<LifeScreenHitTest.Entry> entries = LifeScreenHitTest.rosterEntries(row, badge, button);
        assertEquals(List.of("row", "badge", "direct"), entries.stream().map(LifeScreenHitTest.Entry::id).toList());

        double rowOnlyX = badge.right() + 20.0;
        double rowOnlyY = row.y() + row.height() / 2.0;
        assertEquals("row", LifeScreenHitTest.pick(entries, rowOnlyX, rowOnlyY).id());
        assertEquals("badge", LifeScreenHitTest.pick(entries, badge.x() + 1.0, badge.y() + 1.0).id());
        assertEquals(
                "direct",
                LifeScreenHitTest.pick(entries, button.x() + 1.0, button.y() + 1.0).id());
    }

    @Test
    void equalPriorityFallsBackToLastRegisteredAndOutsideMisses() {
        Rect a = new Rect(0, 0, 40, 40);
        Rect b = new Rect(10, 10, 40, 40);
        List<LifeScreenHitTest.Entry> entries =
                List.of(
                        new LifeScreenHitTest.Entry(a, LifeScreenHitTest.PRIORITY_ROW, "a"),
                        new LifeScreenHitTest.Entry(b, LifeScreenHitTest.PRIORITY_ROW, "b"));
        assertEquals("b", LifeScreenHitTest.pick(entries, 20.0, 20.0).id());
        assertEquals(-1, LifeScreenHitTest.pickIndex(entries, 500.0, 500.0));
        assertNull(LifeScreenHitTest.pick(entries, 500.0, 500.0));
        assertEquals(-1, LifeScreenHitTest.pickIndex(List.of(), 0.0, 0.0));
        assertEquals(-1, LifeScreenHitTest.pickIndex(null, 0.0, 0.0));
        assertNotNull(LifeScreenHitTest.pick(entries, 5.0, 5.0));
    }

    @Test
    void blacksmithHasBothForgeAndCraftlevelDirectCommands() {
        // C-P2-3 data side: the screen must render both (see FuguLifeScreen roster).
        assertEquals(List.of("forge", "craftlevel"), LifeJob.BLACKSMITH.directCommands());
        assertEquals("forge", LifeJob.BLACKSMITH.directCommand());
    }
}
