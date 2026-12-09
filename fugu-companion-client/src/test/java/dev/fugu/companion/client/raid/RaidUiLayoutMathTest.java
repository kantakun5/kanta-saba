package dev.fugu.companion.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidUiLayoutMath.AdminTabLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.CodexTabLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.Layout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.LeftDockLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.PartyTabLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.Rect;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.SortieTabLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.StatsTabLayout;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RaidUiLayoutMathTest {
    private static final int[][] TEST_SCREENS = {
        {427, 240},
        {640, 360},
        {854, 480},
        {1280, 720},
        {320, 200}
    };

    @Test
    void baseline640x360MatchesPlanCDimensions() {
        Layout layout = RaidUiLayoutMath.compute(640, 360, 5);
        assertEquals(442, layout.panel().width());
        assertEquals(256, layout.panel().height());
        assertEquals(134, layout.leftDock().width());
        assertEquals(256, layout.leftDock().height());
        assertEquals(4, layout.gap());
        assertEquals(304, layout.rightContainer().width());
        assertEquals(256, layout.rightContainer().height());
        assertEquals(layout.leftDock().right() + 4, layout.rightContainer().x());
        assertEquals(18, layout.tabBar().height());
        assertEquals(5, layout.tabs().size());
        assertEquals(layout.rightContainer().y(), layout.tabBar().bottom());
    }

    @Test
    void allRegionsDisjointAndContainedAcrossAllResolutionsAndTabCounts() {
        for (int tabCount : new int[] {4, 5}) {
            for (int[] s : TEST_SCREENS) {
                Layout layout = RaidUiLayoutMath.compute(s[0], s[1], tabCount);
                Rect screen = layout.screen();

                assertTrue(screen.containsRect(layout.panel()));
                assertTrue(screen.containsRect(layout.leftDock()));
                assertTrue(screen.containsRect(layout.rightContainer()));
                assertTrue(screen.containsRect(layout.tabBar()));
                assertFalse(layout.leftDock().intersects(layout.rightContainer()));
                assertEquals(layout.rightContainer().y(), layout.tabBar().bottom());
                assertEquals(tabCount, layout.tabs().size());
                assertAllContainedAndDisjoint(layout.tabBar(), layout.tabs());

                // Right tray body + notice bar
                assertAllContainedAndDisjoint(
                        layout.rightContainer(), List.of(layout.rightBody(), layout.noticeBar()));

                // Left dock & back-to-menu button
                LeftDockLayout left = layout.left();
                Rect backBtn = left.backToMenuBtn();
                assertFalse(backBtn.isEmpty());
                assertTrue(screen.containsRect(backBtn));
                assertFalse(backBtn.intersects(left.container()));
                assertFalse(backBtn.intersects(layout.rightContainer()));
                assertFalse(backBtn.intersects(layout.tabBar()));
                for (Rect tab : layout.tabs()) {
                    assertFalse(backBtn.intersects(tab));
                }

                assertAllContainedAndDisjoint(
                        left.container(),
                        List.of(
                                left.headerBar(),
                                left.balancePill(),
                                left.rankCard(),
                                left.runStatusCard(),
                                left.exchangeCard(),
                                left.classicBtn(),
                                left.refreshBtn()));
                assertFalse(left.runQuickActionBtn().isEmpty());
                assertTrue(left.runStatusCard().containsRect(left.runQuickActionBtn()));
                assertFalse(left.exchangeBtn().isEmpty());
                assertTrue(left.exchangeCard().containsRect(left.exchangeBtn()));

                // Tab 0: Sortie
                Rect body = layout.rightBody();
                SortieTabLayout sortie = layout.sortie();
                assertEquals(4, sortie.tierCards().size());
                List<Rect> sortieAll = new ArrayList<>(sortie.tierCards());
                sortieAll.add(sortie.detailWell());
                sortieAll.add(sortie.startBtn());
                assertAllContainedAndDisjoint(body, sortieAll);

                // Tab 1: Party
                PartyTabLayout party = layout.party();
                assertAllContainedAndDisjoint(
                        body,
                        List.of(
                                party.partyHeaderBar(),
                                party.createLeaveBtn(),
                                party.readyBtn(),
                                party.memberListWell(),
                                party.invitesWell(),
                                party.candidatesWell(),
                                party.candPrevBtn(),
                                party.candNextBtn()));
                assertAllContainedAndDisjoint(party.memberListWell(), party.memberRows());
                assertAllContainedAndDisjoint(party.invitesWell(), party.inviteRows(3));
                assertAllContainedAndDisjoint(party.candidatesWell(), party.candidateRows(3));

                // Tab 2: Stats
                StatsTabLayout stats = layout.stats();
                assertEquals(3, stats.rankingTabBtns().size());
                List<Rect> statsAll = new ArrayList<>();
                statsAll.add(stats.personalWell());
                statsAll.addAll(stats.rankingTabBtns());
                statsAll.add(stats.rankingListWell());
                assertAllContainedAndDisjoint(body, statsAll);
                assertAllContainedAndDisjoint(stats.rankingListWell(), stats.rankingRows());

                // Tab 3: Codex (all 31 B-198 items fit on 1 page)
                CodexTabLayout codex = layout.codex();
                assertEquals(3, codex.filterBtns().size());
                List<Rect> codexAll = new ArrayList<>(codex.filterBtns());
                codexAll.add(codex.slotGridWell());
                codexAll.add(codex.detailWell());
                assertAllContainedAndDisjoint(body, codexAll);
                List<Rect> slots = codex.slotRects(31);
                assertEquals(31, slots.size());
                assertAllContainedAndDisjoint(codex.slotGridWell(), slots);
                if (s[0] >= 427 && s[1] >= 240) {
                    for (Rect slot : slots) {
                        assertEquals(18, slot.width());
                        assertEquals(18, slot.height());
                    }
                }

                // Tab 4: Admin
                AdminTabLayout admin = layout.admin();
                assertAllContainedAndDisjoint(
                        body,
                        List.of(
                                admin.statusWell(),
                                admin.argInputBox(),
                                admin.endRunBtn(),
                                admin.rebuildBtn(),
                                admin.resetCdBtn(),
                                admin.giveSamplesBtn(),
                                admin.refreshAdminBtn()));
            }
        }
    }

    private static void assertAllContainedAndDisjoint(Rect parent, List<Rect> children) {
        for (int i = 0; i < children.size(); i++) {
            Rect a = children.get(i);
            assertFalse(a.isEmpty(), "Child " + i + " must have positive width & height: " + a);
            assertTrue(parent.containsRect(a), "Parent " + parent + " must contain " + a);
            for (int j = i + 1; j < children.size(); j++) {
                Rect b = children.get(j);
                assertFalse(a.intersects(b), "Rects must not overlap: " + a + " vs " + b);
            }
        }
    }
}
