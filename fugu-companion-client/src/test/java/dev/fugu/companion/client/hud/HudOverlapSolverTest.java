package dev.fugu.companion.client.hud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.hud.HudOverlapSolver.EditorOverlapReport;
import dev.fugu.companion.client.hud.HudOverlapSolver.SolvedHudLayout;
import dev.fugu.companion.client.hud.HudOverlapSolver.SolverInput;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HudOverlapSolverTest {
    private static final ScreenRect MAP_NAV = new ScreenRect(212, 8, 216, 33);
    private static final ScreenRect ASHVALD_BASE = new ScreenRect(134, 18, 372, 47);
    private static final ScreenRect RAID_HUD = new ScreenRect(500, 4, 136, 178);
    private static final ScreenRect RAID_BANNER = new ScreenRect(212, 36, 216, 33);
    private static final ScreenRect MINIMAP = new ScreenRect(524, 10, 112, 114);
    private static final ScreenRect TARGET = new ScreenRect(224, 40, 192, 34);
    private static final ScreenRect DUMMY = new ScreenRect(540, 68, 96, 36);

    private static final class In {
        int sw = 640;
        int sh = 360;
        int updateW;
        int vanilla;
        int perfW;
        boolean mapNavActive;
        ScreenRect mapNavDesired = MAP_NAV;
        boolean ashvaldActive;
        ScreenRect ashvaldBase = ASHVALD_BASE;
        boolean raidActive;
        ScreenRect raidHudDesired = RAID_HUD;
        boolean raidBannerActive;
        ScreenRect raidBannerDesired = RAID_BANNER;
        boolean minimapVisible;
        ScreenRect minimapDesired = MINIMAP;
        boolean targetActive;
        boolean targetBoss;
        String targetName = "";
        ScreenRect targetDesired = TARGET;
        boolean dummyActive;
        ScreenRect dummyDesired = DUMMY;
        int marketCount;
        boolean petActive;

        SolverInput build() {
            return new SolverInput(sw, sh, updateW, vanilla, perfW, mapNavActive, mapNavDesired,
                    ashvaldActive, ashvaldBase, raidActive, raidHudDesired, raidBannerActive, raidBannerDesired,
                    minimapVisible, minimapDesired, targetActive, targetBoss, targetName, targetDesired,
                    dummyActive, dummyDesired, marketCount, petActive);
        }
    }

    private static SolvedHudLayout solve(In in) {
        return HudOverlapSolver.solve(in.build());
    }

    @Test
    void raidSuppressesMinimapAndRestoresWhenRaidEnds() {
        In in = new In();
        in.minimapVisible = true;
        SolvedHudLayout peace = solve(in);
        assertFalse(peace.minimapSuppressed());
        assertEquals(MINIMAP, peace.minimapRect());

        in.raidActive = true;
        SolvedHudLayout raid = solve(in);
        assertTrue(raid.minimapSuppressed());
        assertEquals(HudOverlapSolver.EMPTY_RECT, raid.minimapRect());
        assertEquals(RAID_HUD, raid.raidHudRect());
    }

    @Test
    void topCenterStacksUpdateNoticeVanillaMapNavAshvaldAndMobTarget() {
        In in = new In();
        in.updateW = 120;
        in.vanilla = 1;
        in.mapNavActive = true;
        in.ashvaldActive = true;
        in.targetActive = true;
        in.targetName = "スライム";
        SolvedHudLayout solved = solve(in);

        assertEquals(new ScreenRect(260, 4, 120, 8), solved.updateNoticeRect());
        assertEquals(new ScreenRect(228, 12, 184, 16), solved.vanillaBossRect());
        assertEquals(32, solved.mapNavRect().y());
        assertEquals(69, solved.ashvaldPlateRect().y());
        assertEquals(51, solved.ashvaldTopOffsetY());
        assertFalse(solved.targetBarSuppressed());
        assertEquals(120, solved.targetBarRect().y());
        assertFalse(solved.mapNavRect().intersects(solved.vanillaBossRect()));
        assertFalse(solved.ashvaldPlateRect().intersects(solved.mapNavRect()));
        assertFalse(solved.targetBarRect().intersects(solved.ashvaldPlateRect()));
        assertEquals(120 + 34, solved.topCenterReservedBottom());
    }

    @Test
    void vanillaBossCountIsCappedByVanillaMaxBars() {
        In in = new In();
        in.vanilla = 99;
        SolvedHudLayout solved = solve(in);
        // 360px: maxBars = (120-12)/19+1 = 6, height = 6*19-3 = 111.
        assertEquals(new ScreenRect(228, 12, 184, 111), solved.vanillaBossRect());
    }

    @Test
    void ashvaldDuplicateTargetIsSuppressedButMobTargetStacksBelowPlate() {
        In in = new In();
        in.ashvaldActive = true;
        in.targetActive = true;
        in.targetBoss = true;
        SolvedHudLayout boss = solve(in);
        assertTrue(boss.targetBarSuppressed());
        assertEquals(HudOverlapSolver.EMPTY_RECT, boss.targetBarRect());

        in.targetBoss = false;
        in.targetName = "灰燼の覇王・アシュヴァルド";
        assertTrue(solve(in).targetBarSuppressed());

        in.targetName = "普通の雑魚";
        SolvedHudLayout mob = solve(in);
        assertFalse(mob.targetBarSuppressed());
        assertFalse(mob.targetBarRect().isEmpty());
        assertFalse(mob.targetBarRect().intersects(mob.ashvaldPlateRect()));
    }

    @Test
    void raidBannerStacksBelowAshvaldPlate() {
        In in = new In();
        in.mapNavActive = true;
        in.ashvaldActive = true;
        in.raidActive = true;
        in.raidBannerActive = true;
        SolvedHudLayout solved = solve(in);
        // vanilla=0: MAP_NAV bottom=41 -> ASHVALD y=45,bottom=92 -> RAID_BANNER y=96.
        assertEquals(96, solved.raidBannerRect().y());
        assertEquals(
                solved.ashvaldPlateRect().bottom() + HudOverlapSolver.STACK_GAP_PX,
                solved.raidBannerRect().y());
        assertFalse(solved.raidBannerRect().intersects(solved.ashvaldPlateRect()));
        assertFalse(solved.raidBannerRect().intersects(solved.mapNavRect()));
    }

    @Test
    void perfLinePushesMinimapThenDummyDownAndSetsOnboardingBottom() {
        In in = new In();
        in.perfW = 100;
        in.minimapVisible = true;
        in.dummyActive = true;
        SolvedHudLayout solved = solve(in);
        assertEquals(new ScreenRect(534, 6, 100, 8), solved.perfLineRect());
        assertEquals(18, solved.minimapRect().y());
        assertEquals(136, solved.dummyRect().y());
        assertEquals(172, solved.rightColumnBottomForOnboarding());
        assertFalse(solved.minimapRect().intersects(solved.perfLineRect()));
        assertFalse(solved.dummyRect().intersects(solved.minimapRect()));
    }

    @Test
    void marketToastsShiftLeftOfMinimapAt640() {
        In in = new In();
        in.minimapVisible = true;
        in.marketCount = 2;
        SolvedHudLayout solved = solve(in);
        assertEquals(2, solved.marketToastRects().size());
        assertEquals(340, solved.marketToastRects().get(0).x());
        assertEquals(6, solved.marketToastRects().get(0).y());
        assertEquals(48, solved.marketToastRects().get(1).y());
        for (var toast : solved.marketToastRects()) {
            assertFalse(
                    toast.x() < solved.minimapRect().right() && toast.x() + toast.width() > solved.minimapRect().x()
                            && toast.y() < solved.minimapRect().bottom() && toast.y() + toast.height() > solved.minimapRect().y());
        }
    }

    @Test
    void marketToastsStackBelowRaidHudWhenNoRoomOnLeft() {
        In in = new In();
        in.sw = 320;
        in.raidActive = true;
        in.raidHudDesired = new ScreenRect(180, 4, 136, 178);
        in.marketCount = 2;
        SolvedHudLayout solved = solve(in);
        assertEquals(2, solved.marketToastRects().size());
        assertEquals(136, solved.marketToastRects().get(0).x());
        assertEquals(186, solved.marketToastRects().get(0).y());
        assertEquals(228, solved.marketToastRects().get(1).y());
    }

    @Test
    void petPettingPushesDamagePopupBelowGauge() {
        In in = new In();
        SolvedHudLayout plain = solve(in);
        assertEquals(HudOverlapSolver.EMPTY_RECT, plain.petPettingRect());
        assertEquals(196, plain.damagePopupY());

        in.petActive = true;
        SolvedHudLayout petting = solve(in);
        assertEquals(new ScreenRect(272, 196, 96, 22), petting.petPettingRect());
        assertEquals(222, petting.damagePopupY());
    }

    @Test
    void inactiveInputYieldsEmptyRectsAndSentinelBottoms() {
        SolvedHudLayout solved = solve(new In());
        assertEquals(HudOverlapSolver.EMPTY_RECT, solved.updateNoticeRect());
        assertEquals(HudOverlapSolver.EMPTY_RECT, solved.vanillaBossRect());
        assertEquals(HudOverlapSolver.EMPTY_RECT, solved.mapNavRect());
        assertEquals(HudOverlapSolver.EMPTY_RECT, solved.ashvaldPlateRect());
        assertEquals(0, solved.ashvaldTopOffsetY());
        assertFalse(solved.targetBarSuppressed());
        assertTrue(solved.minimapSuppressed());
        assertEquals(List.of(), solved.marketToastRects());
        assertEquals(-1, solved.rightColumnBottomForOnboarding());
        assertEquals(-1, solved.topCenterReservedBottom());
    }

    @Test
    void detectEditorOverlapsCountsPairsInEnumOrder() {
        Map<HudPart, ScreenRect> visible = new EnumMap<>(HudPart.class);
        visible.put(HudPart.SKILL_BAR, new ScreenRect(0, 0, 100, 50));
        visible.put(HudPart.TARGET_BAR, new ScreenRect(50, 25, 100, 50));
        visible.put(HudPart.MINIMAP_HUD, new ScreenRect(500, 0, 100, 50));
        visible.put(HudPart.PET_HUD, new ScreenRect(0, 0, 0, 0));
        EditorOverlapReport report = HudOverlapSolver.detectEditorOverlaps(visible);
        assertEquals(1, report.pairCount());
        assertEquals(List.of(HudPart.TARGET_BAR), report.overlapsByPart().get(HudPart.SKILL_BAR));
        assertEquals(List.of(HudPart.SKILL_BAR), report.overlapsByPart().get(HudPart.TARGET_BAR));
        assertFalse(report.overlapsByPart().containsKey(HudPart.MINIMAP_HUD));
        assertFalse(report.overlapsByPart().containsKey(HudPart.PET_HUD));
        assertEquals(0, HudOverlapSolver.detectEditorOverlaps(null).pairCount());
        assertEquals(0, HudOverlapSolver.detectEditorOverlaps(Map.of()).pairCount());
    }

    @Test
    void ashvaldDuplicateTargetHelperCoversBossFlagAndNames() {
        assertTrue(HudOverlapSolver.isAshvaldDuplicateTarget(true, true, null));
        assertTrue(HudOverlapSolver.isAshvaldDuplicateTarget(true, false, "灰燼の覇王・アシュヴァルド"));
        assertTrue(HudOverlapSolver.isAshvaldDuplicateTarget(true, false, "Ashvald Boss"));
        assertTrue(HudOverlapSolver.isAshvaldDuplicateTarget(true, false, "  ASHVALD  "));
        assertFalse(HudOverlapSolver.isAshvaldDuplicateTarget(false, true, "アシュヴァルド"));
        assertFalse(HudOverlapSolver.isAshvaldDuplicateTarget(true, false, "スライム"));
        assertFalse(HudOverlapSolver.isAshvaldDuplicateTarget(true, false, null));
    }
}
