package dev.fugu.companion.client.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.jukebox.JukeboxHudLayout.HudContext;
import dev.fugu.companion.client.jukebox.JukeboxHudLayout.HudLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.raid.RaidHudLayoutMath;
import java.util.List;
import org.junit.jupiter.api.Test;

class JukeboxHudLayoutTest {
    @Test
    void standard720pAnd1080pUses198x90LeftCenterPanelAndDisjointSubRegions() {
        HudLayout hud = JukeboxHudLayout.compute(640, 360);
        assertFalse(hud.compact());
        assertEquals(198, hud.hudPanel().width());
        assertEquals(90, hud.hudPanel().height());
        assertEquals(JukeboxHudLayout.HUD_MARGIN, hud.hudPanel().x());
        assertTrue(hud.screen().containsRect(hud.hudPanel()));
        assertTrue(hud.screen().containsRect(hud.toastRect()));
        assertFalse(hud.hudPanel().intersects(hud.toastRect()));

        assertSubRegionsValid(hud);
    }

    @Test
    void lowResolutionsSwitchToCompactMiniBarWithoutCollisions() {
        for (int[] s : new int[][] {{427, 240}, {380, 240}}) {
            HudLayout hud = JukeboxHudLayout.compute(s[0], s[1]);
            assertTrue(hud.compact(), "Expected compact HUD at " + s[0] + "x" + s[1]);
            assertEquals(JukeboxHudLayout.COMPACT_HUD_HEIGHT, hud.hudPanel().height());
            assertTrue(hud.screen().containsRect(hud.hudPanel()));
            assertTrue(hud.screen().containsRect(hud.toastRect()));
            assertFalse(hud.hudPanel().intersects(hud.toastRect()));
            Rect hotbar = hotbarRect(s[0], s[1]);
            assertFalse(hud.hudPanel().intersects(hotbar));
            assertFalse(hud.toastRect().intersects(hotbar));
            assertSubRegionsValid(hud);
        }
    }

    @Test
    void avoidsSlotOddsCombatRaidAndMarketToasts() {
        int sw = 640;
        int sh = 360;
        Rect slotOdds = new Rect(6, 140, 160, 72);
        CombatHudLayout.ScreenRect cs = CombatHudLayout.computeRect(
                sw, sh, 278, 54, CombatHudLayout.HudPart.SKILL_BAR.defaultConfig());
        Rect combatSkill = new Rect(cs.x(), cs.y(), cs.width(), cs.height());
        Rect combatHint = new Rect(4, sh - 60, 120, 56);

        HudContext ctx = new HudContext(
                sw, sh, true, slotOdds, true, combatSkill, combatHint, true, true, 2);
        HudLayout hud = JukeboxHudLayout.compute(ctx);

        assertTrue(hud.screen().containsRect(hud.hudPanel()));
        assertTrue(hud.screen().containsRect(hud.toastRect()));
        assertFalse(hud.hudPanel().intersects(slotOdds));
        assertFalse(hud.hudPanel().intersects(combatSkill));
        assertFalse(hud.hudPanel().intersects(combatHint));
        assertFalse(hud.hudPanel().intersects(hotbarRect(sw, sh)));
        assertFalse(hud.hudPanel().intersects(hud.toastRect()));

        RaidHudLayoutMath.Layout raid = RaidHudLayoutMath.compute(sw, sh);
        Rect raidRight = new Rect(
                raid.rightPanel().x(), raid.rightPanel().y(), raid.rightPanel().width(), raid.rightPanel().height());
        assertFalse(hud.toastRect().intersects(raidRight));
        assertFalse(hud.toastRect().intersects(hotbarRect(sw, sh)));

        for (MarketLayoutMath.Rect mr : MarketLayoutMath.computeToastRects(sw, sh, 2, true, true)) {
            Rect marketToast = new Rect(mr.x(), mr.y(), mr.width(), mr.height());
            assertFalse(hud.toastRect().intersects(marketToast));
        }
    }

    @Test
    void crowdedLowResLayoutStillStaysWithinScreenAndDisjointFromToast() {
        HudLayout hud = JukeboxHudLayout.compute(380, 240, true, true, true, true, 1);
        assertTrue(hud.compact());
        assertTrue(hud.screen().containsRect(hud.hudPanel()));
        assertTrue(hud.screen().containsRect(hud.toastRect()));
        assertFalse(hud.hudPanel().intersects(hud.toastRect()));
        assertFalse(hud.toastRect().intersects(hotbarRect(380, 240)));
        assertSubRegionsValid(hud);
    }

    private static void assertSubRegionsValid(HudLayout hud) {
        List<Rect> parts = new java.util.ArrayList<>(List.of(
                hud.coverRect(),
                hud.badgeRect(),
                hud.titleRect(),
                hud.artistRect(),
                hud.progressRect()));
        if (!hud.vizRect().isEmpty()) {
            parts.add(hud.vizRect());
            List<Rect> bars = hud.vizBarRects(JukeboxLayoutMath.VIZ_BAR_COUNT);
            assertEquals(JukeboxLayoutMath.VIZ_BAR_COUNT, bars.size());
            for (Rect b : bars) {
                assertTrue(hud.vizRect().containsRect(b));
            }
        }
        for (int i = 0; i < parts.size(); i++) {
            Rect a = parts.get(i);
            assertFalse(a.isEmpty(), "HUD sub-region must not be empty: " + a);
            assertTrue(hud.hudPanel().containsRect(a), "HUD panel must contain " + a);
            for (int j = i + 1; j < parts.size(); j++) {
                assertFalse(a.intersects(parts.get(j)), "HUD sub-regions overlap: " + a + " vs " + parts.get(j));
            }
        }
    }

    private static Rect hotbarRect(int sw, int sh) {
        int hotbarW = Math.min(sw, 200);
        int hotbarH = sh >= 260 ? 54 : 44;
        return new Rect((sw - hotbarW) / 2, sh - hotbarH, hotbarW, hotbarH);
    }
}
