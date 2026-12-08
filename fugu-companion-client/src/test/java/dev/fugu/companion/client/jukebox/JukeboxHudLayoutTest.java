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

    @Test
    void allFiveStylesAndToggleCombinationsAreDisjointAndContainedAcrossResolutions() {
        int[][] screens = {{960, 540}, {640, 360}, {427, 240}, {320, 240}};
        for (JukeboxHudStyle style : JukeboxHudStyle.values()) {
            for (boolean showCover : new boolean[] {true, false}) {
                for (boolean showViz : new boolean[] {true, false}) {
                    int baseW = JukeboxHudLayout.effectiveBaseWidth(style);
                    int baseH = JukeboxHudLayout.effectiveBaseHeight(style, showViz);
                    HudLayout local = JukeboxHudLayout.subRegionsForStyle(baseW, baseH, style, showCover, showViz);
                    assertEquals(baseW, local.hudPanel().width());
                    assertEquals(baseH, local.hudPanel().height());
                    assertStyledSubRegionsValid(local, style, showCover, showViz);

                    for (int[] s : screens) {
                        HudLayout auto = JukeboxHudLayout.computeStyled(
                                HudContext.simple(s[0], s[1]),
                                style,
                                showCover,
                                showViz,
                                false,
                                CombatHudLayout.HudPart.JUKEBOX_HUD.defaultConfig());
                        assertTrue(auto.screen().containsRect(auto.hudPanel()));
                        assertTrue(auto.screen().containsRect(auto.toastRect()));
                        assertFalse(auto.hudPanel().intersects(auto.toastRect()));
                        assertStyledSubRegionsValid(auto, null, showCover, showViz);

                        CombatHudLayout.HudPartConfig customCfg = new CombatHudLayout.HudPartConfig(1.15f, 0.85f, 0.75f, 0.25f);
                        HudLayout custom = JukeboxHudLayout.computeStyled(
                                HudContext.simple(s[0], s[1]),
                                style,
                                showCover,
                                showViz,
                                true,
                                customCfg);
                        CombatHudLayout.ScreenRect expectedRect =
                                CombatHudLayout.computeRect(s[0], s[1], baseW, baseH, customCfg);
                        assertEquals(expectedRect.x(), custom.hudPanel().x());
                        assertEquals(expectedRect.y(), custom.hudPanel().y());
                        assertEquals(expectedRect.width(), custom.hudPanel().width());
                        assertEquals(expectedRect.height(), custom.hudPanel().height());
                        assertTrue(custom.screen().containsRect(custom.hudPanel()));
                        assertStyledSubRegionsValid(custom, style, showCover, showViz);
                    }
                }
            }
        }
        // Verify cover=false expands title width and viz=false shrinks full/glass height cleanly
        HudLayout withCover = JukeboxHudLayout.subRegionsForStyle(198, 90, JukeboxHudStyle.STONE_FULL, true, true);
        HudLayout noCover = JukeboxHudLayout.subRegionsForStyle(198, 90, JukeboxHudStyle.STONE_FULL, false, true);
        assertTrue(noCover.titleRect().width() > withCover.titleRect().width());
        assertTrue(JukeboxHudLayout.effectiveBaseHeight(JukeboxHudStyle.STONE_FULL, false) < 90);
        assertTrue(JukeboxHudLayout.effectiveBaseHeight(JukeboxHudStyle.GLASS_MINIMAL, false) < 66);

        // Extreme narrow screen (240x180) at max 130% scale must clamp cleanly inside screen bounds
        CombatHudLayout.HudPartConfig maxScaleCfg = new CombatHudLayout.HudPartConfig(CombatHudLayout.MAX_SCALE, 1.0f, 0.5f, 0.5f);
        for (JukeboxHudStyle style : JukeboxHudStyle.values()) {
            HudLayout tiny = JukeboxHudLayout.computeStyled(
                    HudContext.simple(240, 180), style, true, true, true, maxScaleCfg);
            assertTrue(tiny.screen().containsRect(tiny.hudPanel()),
                    "Max-scale custom HUD overflowed 240x180 for " + style + ": " + tiny.hudPanel());
            assertStyledSubRegionsValid(tiny, style, true, true);
        }
    }

    private static void assertStyledSubRegionsValid(
            HudLayout hud, JukeboxHudStyle style, boolean showCover, boolean showViz) {
        List<Rect> parts = new java.util.ArrayList<>();
        parts.add(hud.titleRect());
        parts.add(hud.artistRect());
        parts.add(hud.progressRect());
        if (style != JukeboxHudStyle.SLIM_SEEK && !hud.badgeRect().isEmpty()) {
            parts.add(hud.badgeRect());
        }
        if (showCover && style != JukeboxHudStyle.SLIM_SEEK && !hud.coverRect().isEmpty()) {
            parts.add(hud.coverRect());
        }
        if (showViz && style != JukeboxHudStyle.SLIM_SEEK && !hud.vizRect().isEmpty()) {
            parts.add(hud.vizRect());
        }
        for (int i = 0; i < parts.size(); i++) {
            Rect a = parts.get(i);
            assertFalse(a.isEmpty(), "Styled HUD sub-region must not be empty: " + a);
            assertTrue(hud.hudPanel().containsRect(a), "HUD panel " + hud.hudPanel() + " must contain " + a);
            for (int j = i + 1; j < parts.size(); j++) {
                assertFalse(a.intersects(parts.get(j)), "Styled HUD sub-regions overlap: " + a + " vs " + parts.get(j));
            }
        }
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
