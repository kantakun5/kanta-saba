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
            assertTrue(content.containsRect(skills.masteryWell()));
            assertTrue(content.containsRect(skills.weeklyWell()));
            assertTrue(content.containsRect(skills.passiveWell()));
            assertTrue(content.containsRect(skills.activeWell()));
            assertDisjoint(
                    List.of(
                            skills.headerWell(),
                            skills.masteryWell(),
                            skills.weeklyWell(),
                            skills.passiveWell(),
                            skills.activeWell()));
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
            assertTrue(content.containsRect(milestones.codexWell()));
            assertTrue(content.containsRect(milestones.listWell()));
            assertTrue(content.containsRect(milestones.footerBar()));
            assertDisjoint(
                    List.of(milestones.codexWell(), milestones.listWell(), milestones.footerBar()));
            assertTrue(
                    milestones.milestoneRows().size() >= 4,
                    "milestone rows at " + res[0] + "x" + res[1] + ": " + milestones.milestoneRows().size());
            assertDisjoint(milestones.milestoneRows());
            Rect m0 = milestones.milestoneRows().get(0);
            assertEquals(0, layout.milestoneRowAt(m0.x() + m0.width() / 2.0, m0.y() + m0.height() / 2.0));
        }
    }

    @Test
    void skillTabWaveCRegionsContainWeeklyButtonsAndMasteryBar() {
        for (int[] res : RESOLUTIONS) {
            Layout layout = LifeUiLayoutMath.compute(res[0], res[1]);
            Rect content = layout.contentRect();
            var skills = layout.skills();
            String where = res[0] + "x" + res[1];

            assertTrue(content.containsRect(skills.masteryWell()), where);
            assertTrue(content.containsRect(skills.weeklyWell()), where);
            assertTrue(skills.masteryWell().containsRect(skills.masteryProgressBar()), where);
            assertFalse(skills.masteryProgressBar().isEmpty(), where);

            Rect weeklyHeading = skills.weeklyHeadingRect();
            assertFalse(weeklyHeading.isEmpty(), where);
            assertTrue(skills.weeklyWell().containsRect(weeklyHeading), where + " " + weeklyHeading);
            assertEquals(2, skills.weeklyRowLayouts().size(), where);
            assertEquals(LifeUiLayoutMath.WEEKLY_ROW_COUNT, skills.weeklyRowLayouts().size(), where);
            List<Rect> weeklyRows = skills.weeklyRowLayouts().stream().map(w -> w.row()).toList();
            assertDisjoint(weeklyRows);
            for (var weekly : skills.weeklyRowLayouts()) {
                assertTrue(skills.weeklyWell().containsRect(weekly.row()), where + " " + weekly.row());
                assertFalse(weeklyHeading.intersects(weekly.row()), where + " heading vs row " + weekly.row());
                assertFalse(weeklyHeading.intersects(weekly.bossBtn()), where + " heading vs bossBtn");
                assertFalse(weeklyHeading.intersects(weekly.xpBtn()), where + " heading vs xpBtn");
                assertFalse(weeklyHeading.intersects(weekly.claimBtn()), where + " heading vs claimBtn");
                assertTrue(weekly.row().y() >= weeklyHeading.bottom() + 1, where + " row below heading");
                assertTrue(weekly.row().containsRect(weekly.bossBtn()), where + " " + weekly.bossBtn());
                assertTrue(weekly.row().containsRect(weekly.xpBtn()), where + " " + weekly.xpBtn());
                assertTrue(weekly.row().containsRect(weekly.claimBtn()), where + " " + weekly.claimBtn());
                assertDisjoint(List.of(weekly.bossBtn(), weekly.xpBtn(), weekly.claimBtn()));
                assertTrue(
                        weekly.bossBtn().x() > weekly.row().x(),
                        "job label area stays left of the buttons at " + where + ": " + weekly);
                assertTrue(weekly.bossBtn().x() < weekly.xpBtn().x(), where);
                assertTrue(weekly.xpBtn().x() < weekly.claimBtn().x(), where);
            }

            for (Rect slot : skills.skillSlotRects()) {
                assertTrue(skills.activeWell().containsRect(slot), where + " " + slot);
            }
            assertEquals(2, skills.skillSlotRects().size(), where);
        }
    }

    @Test
    void weeklyHeadingAndRowsFitFullWidthAtBaseSize() {
        Layout layout = LifeUiLayoutMath.compute(1280, 720);
        assertEquals(442, layout.panel().width());
        assertEquals(256, layout.panel().height());
        assertEquals(292, layout.contentRect().width());
        assertEquals(244, layout.contentRect().height());

        var skills = layout.skills();
        assertTrue(skills.weeklyWell().height() >= 60, "weeklyH=" + skills.weeklyWell().height());
        assertTrue(skills.activeWell().height() >= 36, "activeH=" + skills.activeWell().height());
        Rect heading = skills.weeklyHeadingRect();
        assertTrue(skills.weeklyWell().containsRect(heading), String.valueOf(heading));
        assertTrue(heading.width() >= 240, "heading width=" + heading.width());
        assertTrue(heading.width() >= 280, "heading width=" + heading.width());
        assertTrue(heading.height() >= 10 && heading.height() <= 11, "heading height=" + heading.height());

        assertEquals(2, skills.weeklyRowLayouts().size());
        for (var weekly : skills.weeklyRowLayouts()) {
            assertTrue(skills.weeklyWell().containsRect(weekly.row()), String.valueOf(weekly.row()));
            assertFalse(heading.intersects(weekly.row()), "heading vs row " + weekly.row());
            assertTrue(weekly.row().height() >= 21, "row height=" + weekly.row().height());
            assertTrue(weekly.row().height() <= 22, "row height=" + weekly.row().height());
            assertTrue(weekly.row().containsRect(weekly.bossBtn()), String.valueOf(weekly.bossBtn()));
            assertTrue(weekly.row().containsRect(weekly.xpBtn()), String.valueOf(weekly.xpBtn()));
            assertTrue(weekly.row().containsRect(weekly.claimBtn()), String.valueOf(weekly.claimBtn()));
            assertFalse(heading.intersects(weekly.bossBtn()), "heading vs bossBtn");
            assertFalse(heading.intersects(weekly.xpBtn()), "heading vs xpBtn");
            assertFalse(heading.intersects(weekly.claimBtn()), "heading vs claimBtn");
            assertDisjoint(List.of(weekly.bossBtn(), weekly.xpBtn(), weekly.claimBtn()));
            assertTrue(weekly.bossBtn().width() >= 40, "bossBtn width=" + weekly.bossBtn().width());
            assertTrue(weekly.xpBtn().width() >= 40, "xpBtn width=" + weekly.xpBtn().width());
            assertTrue(weekly.claimBtn().width() >= 40, "claimBtn width=" + weekly.claimBtn().width());
            int leftTextArea = weekly.bossBtn().x() - weekly.row().x();
            assertTrue(leftTextArea >= 120, "leftTextArea=" + leftTextArea);
            assertTrue(leftTextArea >= 135, "leftTextArea=" + leftTextArea);
        }
        assertTrue(
                skills.weeklyRowLayouts().get(0).row().y() >= heading.bottom() + 1,
                "first row starts below the heading");
    }

    @Test
    void milestoneTabWaveCCodexGridHas35DisjointContainedHitTestableCells() {
        for (int[] res : RESOLUTIONS) {
            Layout layout = LifeUiLayoutMath.compute(res[0], res[1]);
            Rect content = layout.contentRect();
            var milestones = layout.milestones();
            String where = res[0] + "x" + res[1];

            assertTrue(content.containsRect(milestones.codexWell()), where);
            assertTrue(content.containsRect(milestones.listWell()), where);
            assertTrue(content.containsRect(milestones.footerBar()), where);
            assertDisjoint(
                    List.of(milestones.codexWell(), milestones.listWell(), milestones.footerBar()));

            List<Rect> cells = milestones.codexCells();
            assertEquals(35, cells.size(), where);
            assertEquals(LifeUiLayoutMath.CODEX_CELL_COUNT, cells.size(), where);
            assertDisjoint(cells);
            // Column-header / row-label reserves survive the tightened insets.
            Rect firstCell = cells.get(0);
            int leftOffset = firstCell.x() - milestones.codexWell().x();
            int topOffset = firstCell.y() - milestones.codexWell().y();
            assertTrue(leftOffset >= 30 && leftOffset <= 44, where + " leftInset=" + leftOffset);
            assertTrue(topOffset >= 18 && topOffset <= 22, where + " topInset=" + topOffset);
            for (int i = 0; i < cells.size(); i++) {
                Rect cell = cells.get(i);
                assertTrue(milestones.codexWell().containsRect(cell), where + " cell " + i + " " + cell);
                double cx = cell.x() + cell.width() / 2.0;
                double cy = cell.y() + cell.height() / 2.0;
                assertEquals(i, LifeUiLayoutMath.codexCellAt(layout, cx, cy), where + " cell " + i);
                assertEquals(i, layout.codexCellAt(cx, cy), where + " cell " + i);
                assertEquals(i % 5, LifeUiLayoutMath.codexSlotIndex(i), where + " slot of " + i);
                assertEquals(i / 5, LifeUiLayoutMath.codexJobIndex(i), where + " job of " + i);
                assertEquals(cell, milestones.codexCellRect(i), where + " rect " + i);
            }
            assertEquals(-1, LifeUiLayoutMath.codexCellAt(layout, -5, -5), where);
            assertEquals(-1, LifeUiLayoutMath.codexSlotIndex(-1), where);

            assertTrue(milestones.milestoneRows().size() >= 4, where);
            assertTrue(milestones.milestoneRows().size() <= 6, where);
            for (int i = 0; i < milestones.milestoneRows().size(); i++) {
                Rect row = milestones.milestoneRows().get(i);
                assertTrue(milestones.listWell().containsRect(row), where + " row " + i);
                double cx = row.x() + row.width() / 2.0;
                double cy = row.y() + row.height() / 2.0;
                assertEquals(i, layout.milestoneRowAt(cx, cy), where + " milestoneRowAt " + i);
                assertEquals(i, LifeUiLayoutMath.milestoneRowAt(layout, cx, cy), where + " static " + i);
            }
        }
    }

    @Test
    void codexCellsAtBaseSizeAreAtLeast10pxTall() {
        Layout layout = LifeUiLayoutMath.compute(1280, 720);
        assertEquals(442, layout.panel().width());
        assertEquals(256, layout.panel().height());
        assertEquals(292, layout.contentRect().width());
        assertEquals(244, layout.contentRect().height());

        var milestones = layout.milestones();
        List<Rect> cells = milestones.codexCells();
        assertEquals(35, cells.size());
        assertDisjoint(cells);
        Rect firstCell = cells.get(0);
        assertTrue(firstCell.x() - milestones.codexWell().x() >= 30, String.valueOf(firstCell));
        assertTrue(firstCell.y() - milestones.codexWell().y() >= 18, String.valueOf(firstCell));
        for (int i = 0; i < cells.size(); i++) {
            Rect cell = cells.get(i);
            assertTrue(milestones.codexWell().containsRect(cell), "cell " + i + " " + cell);
            assertTrue(cell.height() >= 10, "cell " + i + " height=" + cell.height());
            assertTrue(cell.height() <= 11, "cell " + i + " height=" + cell.height());
            double cx = cell.x() + cell.width() / 2.0;
            double cy = cell.y() + cell.height() / 2.0;
            assertEquals(i, LifeUiLayoutMath.codexCellAt(layout, cx, cy), "cell " + i);
        }
    }

    @Test
    void waveCRegionsClampSafelyOnTinyScreens() {
        Layout layout = LifeUiLayoutMath.compute(10, 10);
        Rect content = layout.contentRect();
        var skills = layout.skills();
        assertTrue(content.containsRect(skills.headerWell()));
        assertTrue(content.containsRect(skills.masteryWell()));
        assertTrue(content.containsRect(skills.weeklyWell()));
        assertTrue(content.containsRect(skills.passiveWell()));
        assertTrue(content.containsRect(skills.activeWell()));
        assertDisjoint(
                List.of(
                        skills.headerWell(),
                        skills.masteryWell(),
                        skills.weeklyWell(),
                        skills.passiveWell(),
                        skills.activeWell()));
        assertEquals(2, skills.weeklyRowLayouts().size());
        assertTrue(skills.weeklyWell().containsRect(skills.weeklyHeadingRect()));
        for (var weekly : skills.weeklyRowLayouts()) {
            assertFalse(skills.weeklyHeadingRect().intersects(weekly.row()));
            assertTrue(skills.weeklyWell().containsRect(weekly.row()));
        }
        assertTrue(skills.masteryWell().containsRect(skills.masteryProgressBar()));

        var milestones = layout.milestones();
        assertTrue(content.containsRect(milestones.codexWell()));
        assertTrue(content.containsRect(milestones.listWell()));
        assertTrue(content.containsRect(milestones.footerBar()));
        assertEquals(35, milestones.codexCells().size());
        assertDisjoint(milestones.codexCells());
        Rect firstTinyCell = milestones.codexCells().get(0);
        assertTrue(firstTinyCell.x() - milestones.codexWell().x() >= 30, String.valueOf(firstTinyCell));
        assertTrue(firstTinyCell.y() - milestones.codexWell().y() >= 18, String.valueOf(firstTinyCell));
        for (Rect cell : milestones.codexCells()) {
            assertTrue(milestones.codexWell().containsRect(cell), String.valueOf(cell));
        }
        assertTrue(milestones.milestoneRows().size() >= 4);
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
