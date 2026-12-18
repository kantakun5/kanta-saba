package dev.fugu.companion.client.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.onboarding.OnboardingLayoutMath.Rect;
import java.util.List;
import org.junit.jupiter.api.Test;

class OnboardingLayoutMathTest {
    private static final int[][] RESOLUTIONS = {
        {320, 180}, {427, 240}, {480, 270}, {640, 360}, {854, 480}, {1280, 720}, {1920, 1080}
    };

    private static Rect defaultRect(int sw, int sh, int baseW, int baseH, HudPart part) {
        CombatHudLayout.ScreenRect r =
                CombatHudLayout.computeRect(sw, sh, baseW, baseH, part.defaultConfig());
        return new Rect(r.x(), r.y(), r.width(), r.height());
    }

    @Test
    void allRectsStayOnScreenAndStackDoesNotOverlap() {
        for (int[] res : RESOLUTIONS) {
            int sw = res[0];
            int sh = res[1];
            Rect screen = new Rect(0, 0, sw, sh);
            Rect mini = OnboardingLayoutMath.computeMiniHud(sw, sh);
            Rect toast = OnboardingLayoutMath.computeToast(sw, sh);
            Rect welcome = OnboardingLayoutMath.computeWelcomePanel(sw, sh);
            String where = sw + "x" + sh;
            assertFalse(mini.isEmpty(), "mini empty at " + where);
            assertFalse(toast.isEmpty(), "toast empty at " + where);
            assertTrue(screen.containsRect(mini), "mini off-screen at " + where + ": " + mini);
            assertTrue(screen.containsRect(toast), "toast off-screen at " + where + ": " + toast);
            assertTrue(screen.containsRect(welcome), "welcome off-screen at " + where + ": " + welcome);
            assertFalse(mini.intersects(toast), "mini/toast overlap at " + where);
            assertTrue(toast.y() >= mini.bottom(), "toast must sit below mini at " + where);
            // Both stack members hug the right margin.
            assertEquals(sw - OnboardingLayoutMath.MARGIN, mini.right(), where);
            assertEquals(sw - OnboardingLayoutMath.MARGIN, toast.right(), where);
        }
    }

    /**
     * Simultaneous-display guarantee (patrol): the mini-HUD (persistent) and the first-action
     * toast (6s) can be on screen in the same frame. {@code computeMiniHud}/{@code computeToast}
     * are two views of one stack computation, so at every size they are either both empty (stack
     * hides as a unit) or both present with the toast exactly {@code STACK_GAP} below the
     * mini-HUD — never intersecting. Fabric-side market-toast suppression/shifting works on the
     * returned rect copy and needs no extra API here.
     */
    @Test
    void miniHudAndToastNeverOverlapWhenShownTogether() {
        int[] widths = {320, 333, 427, 480, 640, 801, 854, 1280, 1920};
        int[] heights = {180, 187, 240, 270, 360, 451, 480, 720, 1080};
        for (int sw : widths) {
            for (int sh : heights) {
                Rect mini = OnboardingLayoutMath.computeMiniHud(sw, sh);
                Rect toast = OnboardingLayoutMath.computeToast(sw, sh);
                String where = sw + "x" + sh;
                assertEquals(mini.isEmpty(), toast.isEmpty(),
                        "stack members must appear/hide together at " + where);
                if (mini.isEmpty()) {
                    continue;
                }
                assertFalse(mini.intersects(toast), "mini/toast overlap at " + where);
                assertEquals(mini.bottom() + OnboardingLayoutMath.STACK_GAP, toast.y(),
                        "toast must sit exactly one gap below mini-HUD at " + where);
                assertEquals(mini.right(), toast.right(), "stack shares the right margin at " + where);
                Rect screen = new Rect(0, 0, sw, sh);
                assertTrue(screen.containsRect(mini), "mini off-screen at " + where);
                assertTrue(screen.containsRect(toast), "toast off-screen at " + where);
            }
        }
        // Tiny heights: both members empty together (never one without the other).
        int[][] tiny = {{320, 120}, {640, 150}, {100, 100}, {0, 0}, {320, 0}};
        for (int[] res : tiny) {
            Rect mini = OnboardingLayoutMath.computeMiniHud(res[0], res[1]);
            Rect toast = OnboardingLayoutMath.computeToast(res[0], res[1]);
            assertEquals(mini.isEmpty(), toast.isEmpty(),
                    "tiny " + res[0] + "x" + res[1] + " must hide both or neither");
            assertFalse(mini.intersects(toast), "tiny " + res[0] + "x" + res[1]);
        }
    }

    /**
     * Non-interference rationale: mini-HUD/toast live in the right column below the reserved zone
     * computed from the real defaults (minimap 112x114, dummy panel 96x36, first market toast),
     * so they cannot intersect those defaults, nor the top-center defaults (map-nav, raid banner,
     * target bar), which end far above the reserved top at every tested resolution. The raid HUD
     * itself is a suppression context (design §3-7), not a layout-avoidance target.
     */
    @Test
    void stackAvoidsCoVisibleDefaultHudRects() {
        for (int[] res : RESOLUTIONS) {
            int sw = res[0];
            int sh = res[1];
            Rect mini = OnboardingLayoutMath.computeMiniHud(sw, sh);
            Rect toast = OnboardingLayoutMath.computeToast(sw, sh);
            String where = sw + "x" + sh;

            Rect minimap = defaultRect(sw, sh, 112, 114, HudPart.MINIMAP_HUD);
            Rect dummy = defaultRect(sw, sh, 96, 36, HudPart.DUMMY_PANEL);
            Rect mapNav = defaultRect(sw, sh, 220, 33, HudPart.MAP_NAV_HUD);
            Rect raidBanner = defaultRect(sw, sh, 216, 33, HudPart.RAID_BANNER);
            Rect targetBar = defaultRect(sw, sh, 192, 34, HudPart.TARGET_BAR);
            Rect pet = defaultRect(sw, sh, 120, 40, HudPart.PET_HUD);
            for (Rect other : List.of(minimap, dummy, mapNav, raidBanner, targetBar, pet)) {
                assertFalse(mini.intersects(other), "mini vs " + other + " at " + where);
                assertFalse(toast.intersects(other), "toast vs " + other + " at " + where);
            }

            List<MarketLayoutMath.Rect> market =
                    MarketLayoutMath.computeToastRects(sw, sh, 1, false, false);
            assertEquals(1, market.size(), where);
            MarketLayoutMath.Rect marketToast = market.get(0);
            assertTrue(mini.y() >= marketToast.bottom(), "mini must start below market toast at " + where);
            assertTrue(toast.y() >= marketToast.bottom(), "toast below market toast at " + where);
        }
    }

    /**
     * Bottom/center defaults: the skill bar is a combat-mode-only part and the onboarding stack is
     * a life-mode display (it is suppressed in raid/boss/cut-in contexts); at 320x180 the defaults
     * already overlap each other (minimap bottom 119 &gt; skill-bar top ~100), so skill-bar
     * avoidance is asserted from 360px height up. The life HUD (200x46 at 0.85 scale = 170px wide)
     * plus a 200px right-aligned toast exceed a 320px-wide screen jointly, so bottom-left
     * avoidance is asserted from 427px GUI width up, where the columns are disjoint.
     */
    @Test
    void stackAvoidsBottomDefaultsWhereGeometricallyPossible() {
        for (int[] res : RESOLUTIONS) {
            int sw = res[0];
            int sh = res[1];
            Rect mini = OnboardingLayoutMath.computeMiniHud(sw, sh);
            Rect toast = OnboardingLayoutMath.computeToast(sw, sh);
            String where = sw + "x" + sh;
            if (sh >= 360) {
                Rect skillBar = defaultRect(sw, sh, 278, 56, HudPart.SKILL_BAR);
                assertFalse(mini.intersects(skillBar), "mini vs skillBar at " + where);
                assertFalse(toast.intersects(skillBar), "toast vs skillBar at " + where);
            }
            if (sw >= 427) {
                Rect lifeHud = defaultRect(sw, sh, 200, 46, HudPart.LIFE_HUD);
                Rect hint = defaultRect(sw, sh, 96, 36, HudPart.HINT_PANEL);
                assertFalse(mini.intersects(lifeHud), "mini vs lifeHud at " + where);
                assertFalse(toast.intersects(lifeHud), "toast vs lifeHud at " + where);
                assertFalse(mini.intersects(hint), "mini vs hint at " + where);
                assertFalse(toast.intersects(hint), "toast vs hint at " + where);
            }
        }
    }

    @Test
    void exactRectsAt1920x1080() {
        // Reserved top = max(minimap bottom 131, dummy bottom 223, market bottom 44) + gap 4 = 227.
        assertEquals(new Rect(1760, 227, 156, 54), OnboardingLayoutMath.computeMiniHud(1920, 1080));
        assertEquals(new Rect(1716, 285, 200, 38), OnboardingLayoutMath.computeToast(1920, 1080));
        assertEquals(new Rect(780, 435, 360, 210), OnboardingLayoutMath.computeWelcomePanel(1920, 1080));
    }

    @Test
    void welcomePanelShrinksToFitSmallScreens() {
        assertEquals(new Rect(4, 4, 312, 172), OnboardingLayoutMath.computeWelcomePanel(320, 180));
        assertEquals(new Rect(4, 4, 360, 210), OnboardingLayoutMath.computeWelcomePanel(368, 218));
        Rect at480 = OnboardingLayoutMath.computeWelcomePanel(480, 270);
        assertEquals(new Rect(60, 30, 360, 210), at480);
    }

    @Test
    void tinyScreensHideStackInsteadOfOverflowing() {
        // 320x120: the default minimap alone (114px) leaves no room for the stack.
        assertTrue(OnboardingLayoutMath.computeMiniHud(320, 120).isEmpty());
        assertTrue(OnboardingLayoutMath.computeToast(320, 120).isEmpty());
        assertTrue(OnboardingLayoutMath.computeMiniHud(0, 0).isEmpty());
        assertTrue(OnboardingLayoutMath.computeToast(-5, 100).isEmpty());
        assertEquals(0, OnboardingLayoutMath.computeWelcomePanel(0, 0).width());
        assertFalse(OnboardingLayoutMath.computeWelcomePanel(320, 180).isEmpty());
    }

    @Test
    void miniHudLineHeightClampsByGuiScale() {
        assertEquals(9, OnboardingLayoutMath.miniHudLineHeight(0));
        assertEquals(9, OnboardingLayoutMath.miniHudLineHeight(1));
        assertEquals(10, OnboardingLayoutMath.miniHudLineHeight(2));
        assertEquals(11, OnboardingLayoutMath.miniHudLineHeight(3));
        assertEquals(12, OnboardingLayoutMath.miniHudLineHeight(4));
        assertEquals(12, OnboardingLayoutMath.miniHudLineHeight(9));
    }

    @Test
    void rectContainsIntersectsSemantics() {
        Rect a = new Rect(10, 10, 20, 10);
        assertTrue(a.contains(10, 10));
        assertTrue(a.contains(29.5, 19.5));
        assertFalse(a.contains(30, 15), "right edge exclusive");
        assertFalse(a.contains(15, 20), "bottom edge exclusive");
        assertFalse(a.contains(9, 15));
        assertFalse(a.intersects(new Rect(30, 10, 5, 10)), "touching edges do not intersect");
        assertFalse(a.intersects(new Rect(10, 20, 20, 5)), "touching bottom does not intersect");
        assertTrue(a.intersects(new Rect(29, 19, 5, 5)));
        assertFalse(a.intersects(null));
        assertFalse(new Rect(0, 0, 0, 0).intersects(a));
        assertTrue(new Rect(0, 0, 100, 100).containsRect(a));
        assertFalse(a.containsRect(new Rect(0, 0, 100, 100)));
        assertEquals(30, a.right());
        assertEquals(20, a.bottom());
    }
}
