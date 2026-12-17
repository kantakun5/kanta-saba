package dev.fugu.companion.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeUiLayoutMath.Layout;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import java.util.List;
import org.junit.jupiter.api.Test;

class LifeUiLayoutMathTest {
    private static final int[][] RESOLUTIONS = {
        {320, 180}, {427, 240}, {640, 360}, {1280, 720}, {1920, 1080}
    };

    private static Rect centerOf(Rect r) {
        return new Rect(r.x() + r.width() / 2, r.y() + r.height() / 2, 0, 0);
    }

    private static void assertCenterHits(Rect r, double mx, double my) {
        assertTrue(r.contains(mx, my), "expected hit inside " + r + " at " + mx + "," + my);
    }

    private static void assertDisjoint(List<Rect> rects) {
        for (int i = 0; i < rects.size(); i++) {
            for (int j = i + 1; j < rects.size(); j++) {
                assertFalse(rects.get(i).intersects(rects.get(j)), rects.get(i) + " intersects " + rects.get(j));
            }
        }
    }

    @Test
    void baseSizeMatchesSpecAtLargeResolutions() {
        for (int[] res : new int[][] {{640, 360}, {1280, 720}, {1920, 1080}}) {
            Layout layout = LifeUiLayoutMath.compute(res[0], res[1]);
            assertEquals(LifeUiLayoutMath.BASE_WIDTH, layout.panel().width(), res[0] + "x" + res[1]);
            assertEquals(LifeUiLayoutMath.BASE_HEIGHT, layout.panel().height(), res[0] + "x" + res[1]);
            assertEquals(442, layout.panel().width());
            assertEquals(256, layout.panel().height());
            assertEquals(134, layout.leftDock().width());
            assertEquals(256, layout.leftDock().height());
            assertEquals(304, layout.rightTray().width());
            assertEquals(256, layout.rightTray().height());
            assertEquals(LifeUiLayoutMath.TRAY_X, layout.rightTray().x() - layout.panel().x());
            assertEquals(138, LifeUiLayoutMath.TRAY_X);
            assertEquals(4, layout.gap());
            assertEquals(layout.panel().right(), layout.rightTray().right());
            assertEquals(layout.panel().x(), layout.leftDock().x());
            assertFalse(layout.leftDock().intersects(layout.rightTray()));
        }
    }

    @Test
    void panelTabsAndBackButtonStayInsideScreenAtAllResolutions() {
        for (int[] res : RESOLUTIONS) {
            int sw = res[0];
            int sh = res[1];
            Layout layout = LifeUiLayoutMath.compute(sw, sh);
            assertTrue(layout.screen().containsRect(layout.panel()), "panel at " + sw + "x" + sh);
            assertTrue(layout.screen().containsRect(layout.tabBar()), "tabBar at " + sw + "x" + sh);
            assertTrue(
                    layout.screen().containsRect(layout.backToMenuButton()),
                    "back button at " + sw + "x" + sh + ": " + layout.backToMenuButton());
            assertTrue(layout.panel().containsRect(layout.contentRect()), "content at " + sw + "x" + sh);
            assertFalse(
                    layout.backToMenuButton().intersects(layout.panel()),
                    "back button overlaps panel at " + sw + "x" + sh);
            for (Rect tab : layout.tabs()) {
                assertTrue(layout.tabBar().containsRect(tab), "tab inside tabBar at " + sw + "x" + sh);
            }
        }
    }

    @Test
    void fiveTabsAreDisjointAndHitTestable() {
        Layout layout = LifeUiLayoutMath.compute(1280, 720);
        assertEquals(5, layout.tabs().size());
        assertEquals(LifeUiLayoutMath.TAB_COUNT, layout.tabs().size());
        assertDisjoint(layout.tabs());
        for (int i = 0; i < layout.tabs().size(); i++) {
            Rect tab = layout.tabRect(i);
            double cx = tab.x() + tab.width() / 2.0;
            double cy = tab.y() + tab.height() / 2.0;
            assertEquals(i, layout.tabAt(cx, cy), "tabAt " + i);
            assertEquals(i, LifeUiLayoutMath.tabAt(layout, cx, cy), "static tabAt " + i);
        }
        assertEquals(-1, layout.tabAt(-5, -5));
        assertEquals(-1, layout.tabAt(layout.panel().x(), layout.panel().y()));

        Rect back = layout.backToMenuButton();
        double bx = back.x() + back.width() / 2.0;
        double by = back.y() + back.height() / 2.0;
        assertTrue(layout.isBackButtonHit(bx, by));
        assertTrue(LifeUiLayoutMath.isBackButtonHit(layout, bx, by));
        assertFalse(layout.isBackButtonHit(layout.panel().x() + 10, layout.panel().y() + 10));
    }

    @Test
    void leftDockRegionsAreDisjointAndContained() {
        for (int[] res : RESOLUTIONS) {
            Layout layout = LifeUiLayoutMath.compute(res[0], res[1]);
            var left = layout.left();
            assertEquals(layout.leftDock(), left.container());
            assertEquals(layout.backToMenuButton(), left.backToMenuBtn());
            List<Rect> regions =
                    List.of(left.headerRect(), left.mainSummaryWell(), left.switchWell(), left.footerRect());
            for (Rect r : regions) {
                assertTrue(layout.leftDock().containsRect(r), r + " at " + res[0] + "x" + res[1]);
            }
            assertDisjoint(regions);
            List<Rect> slots = left.mainSlotRects();
            assertEquals(2, slots.size());
            for (Rect r : slots) {
                assertTrue(left.mainSummaryWell().containsRect(r), String.valueOf(r));
            }
            assertDisjoint(slots);
        }
    }

    @Test
    void rosterRowsSevenDisjointWithSubRectsInsideRows() {
        for (int[] res : RESOLUTIONS) {
            Layout layout = LifeUiLayoutMath.compute(res[0], res[1]);
            var roster = layout.roster();
            assertTrue(layout.contentRect().containsRect(roster.listWell()), res[0] + "x" + res[1]);
            List<Rect> rows = roster.jobRows();
            assertEquals(LifeUiLayoutMath.JOB_COUNT, rows.size(), res[0] + "x" + res[1]);
            assertDisjoint(rows);
            for (int i = 0; i < rows.size(); i++) {
                Rect row = rows.get(i);
                assertTrue(roster.listWell().containsRect(row), String.valueOf(row));
                assertTrue(row.containsRect(roster.xpBarRect(row)), "xpBar in " + row);
                assertTrue(row.containsRect(roster.mainBadgeRect(row)), "badge in " + row);
                assertTrue(row.containsRect(roster.directButtonRect(row)), "direct in " + row);
                double cx = row.x() + row.width() / 2.0;
                double cy = row.y() + row.height() / 2.0;
                assertEquals(i, layout.rosterRowAt(cx, cy), "rosterRowAt " + i);
                assertEquals(i, LifeUiLayoutMath.rosterRowAt(layout, cx, cy));
            }
            assertEquals(-1, layout.rosterRowAt(layout.panel().x(), layout.panel().y()));
        }
    }

    @Test
    void skillQuestEconomyAndMilestoneTabsStayInsideContentWithoutOverlap() {
        for (int[] res : RESOLUTIONS) {
            Layout layout = LifeUiLayoutMath.compute(res[0], res[1]);
            Rect content = layout.contentRect();

            var skills = layout.skills();
            assertTrue(content.containsRect(skills.headerWell()));
            assertTrue(content.containsRect(skills.passiveWell()));
            assertTrue(content.containsRect(skills.activeWell()));
            assertDisjoint(List.of(skills.headerWell(), skills.passiveWell(), skills.activeWell()));
            assertEquals(3, skills.passiveRows().size(), res[0] + "x" + res[1]);
            assertDisjoint(skills.passiveRows());
            List<Rect> slots = skills.skillSlotRects();
            assertEquals(2, slots.size());
            assertDisjoint(slots);
            for (int i = 0; i < slots.size(); i++) {
                Rect s = slots.get(i);
                assertCenterHits(s, s.x() + s.width() / 2.0, s.y() + s.height() / 2.0);
                assertEquals(i, LifeUiLayoutMath.skillSlotAt(layout, s.x() + s.width() / 2.0, s.y() + s.height() / 2.0));
            }

            var quests = layout.quests();
            assertTrue(content.containsRect(quests.listWell()));
            assertTrue(content.containsRect(quests.footerBar()));
            assertTrue(quests.footerBar().containsRect(quests.rerollBtn()));
            assertTrue(quests.footerBar().containsRect(quests.resetInfoRect()));
            assertFalse(quests.rerollBtn().intersects(quests.resetInfoRect()));
            assertEquals(3, quests.questRows().size(), res[0] + "x" + res[1]);
            assertDisjoint(quests.questRows());
            for (int i = 0; i < quests.questRows().size(); i++) {
                Rect q = quests.questRow(i);
                assertEquals(i, layout.questRowAt(q.x() + q.width() / 2.0, q.y() + q.height() / 2.0));
            }

            var economy = layout.economy();
            assertTrue(content.containsRect(economy.summaryWell()));
            assertTrue(content.containsRect(economy.gaugeWell()));
            assertTrue(content.containsRect(economy.treasuryBtn()));
            assertDisjoint(
                    List.of(economy.summaryWell(), economy.gaugeWell(), economy.treasuryBtn()));
            assertEquals(3, economy.summaryRows().size(), res[0] + "x" + res[1]);

            var milestones = layout.milestones();
            assertTrue(content.containsRect(milestones.listWell()));
            assertTrue(content.containsRect(milestones.footerBar()));
            assertEquals(6, milestones.milestoneRows().size(), res[0] + "x" + res[1]);
            assertDisjoint(milestones.milestoneRows());
            Rect m0 = milestones.milestoneRows().get(0);
            assertEquals(0, layout.milestoneRowAt(m0.x() + m0.width() / 2.0, m0.y() + m0.height() / 2.0));
        }
    }

    @Test
    void tinyScreensClampSafely() {
        Layout layout = LifeUiLayoutMath.compute(10, 10);
        assertEquals(240, layout.screen().width());
        assertEquals(180, layout.screen().height());
        assertTrue(layout.screen().containsRect(layout.panel()));
        assertTrue(layout.screen().containsRect(layout.backToMenuButton()));
        assertEquals(-1, layout.tabAt(-100, -100));
    }
}
