package dev.fugu.companion.client.hud;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.BalanceDeltaAnimator;
import dev.fugu.companion.client.boss.AshvaldHudLayoutMath;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudLayout.ViewportFitRect;
import dev.fugu.companion.client.jukebox.JukeboxHudLayout;
import dev.fugu.companion.client.jukebox.JukeboxHudLayout.HudContext;
import dev.fugu.companion.client.jukebox.JukeboxHudLayout.HudLayout;
import dev.fugu.companion.client.jukebox.JukeboxHudStyle;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.client.onboarding.OnboardingLayoutMath;
import dev.fugu.companion.client.tab.NormalTabLayout;
import java.util.List;
import org.junit.jupiter.api.Test;

class HudOverlapWave2ClientMathTest {

    @Test
    void screenRectHelpersCoverRightBottomEmptyAndIntersects() {
        ScreenRect a = new ScreenRect(10, 10, 20, 10);
        assertEquals(30, a.right());
        assertEquals(20, a.bottom());
        assertFalse(a.isEmpty());
        assertTrue(new ScreenRect(0, 0, 0, 0).isEmpty());
        assertTrue(new ScreenRect(0, 0, -1, 5).isEmpty());
        assertFalse(a.intersects(new ScreenRect(30, 10, 5, 10)), "touching right edge");
        assertFalse(a.intersects(new ScreenRect(10, 20, 20, 5)), "touching bottom edge");
        assertTrue(a.intersects(new ScreenRect(29, 19, 5, 5)));
        assertFalse(a.intersects(null));
        assertFalse(a.intersects(new ScreenRect(0, 0, 0, 0)));
    }

    @Test
    void viewportFitClampsSkillBarAt320x240With130Percent() {
        HudPartConfig cfg130 = new HudPartConfig(1.30f, 0.92f, 0.50f, 0.775f);
        ViewportFitRect fit = CombatHudLayout.computeViewportFitRect(320, 240, 278, 56, cfg130);
        assertEquals(312f / 278f, fit.effectiveScale(), 0.001f);
        assertTrue(fit.rect().width() <= 312, "width=" + fit.rect().width());
        assertTrue(fit.rect().x() >= 4, "x=" + fit.rect());
        assertTrue(fit.rect().x() + fit.rect().width() <= 316, "right=" + fit.rect());
        assertEquals(312, fit.rect().width());

        // Fits comfortably at 640x360: effective scale is the desired scale.
        ViewportFitRect roomy = CombatHudLayout.computeViewportFitRect(640, 360, 278, 56, cfg130);
        assertEquals(1.30f, roomy.effectiveScale(), 1e-6f);
        assertEquals(361, roomy.rect().width());

        // Floor of 0.20 even for absurd base sizes, and null cfg falls back to defaults.
        assertEquals(0.20f, CombatHudLayout.effectiveScaleForViewport(100, 100, 1000, 1000, 1.30f), 1e-6f);
        ViewportFitRect nullCfg = CombatHudLayout.computeViewportFitRect(640, 360, 278, 56, null);
        assertEquals(0.85f, nullCfg.effectiveScale(), 1e-6f);
        assertEquals(236, nullCfg.rect().width());
    }

    @Test
    void ashvaldOffsetMovesWholePlateAndClampsAboveHotbarBand() {
        var base = AshvaldHudLayoutMath.compute(854, 480, 6500.0, 10000.0, 7800.0, 1450.0, 1, true);
        var shifted = AshvaldHudLayoutMath.compute(854, 480, 6500.0, 10000.0, 7800.0, 1450.0, 1, true, 30);
        assertEquals(base.barRect().y() + 30, shifted.barRect().y());
        assertEquals(base.titleY() + 30, shifted.titleY());
        assertEquals(base.subtitleY() + 30, shifted.subtitleY());
        assertEquals(base.frameRect().y() + 30, shifted.frameRect().y());
        assertEquals(base.damageTextY() + 30, shifted.damageTextY());
        assertEquals(base.barRect().x(), shifted.barRect().x());

        // 8-arg delegates with offset 0; negative offsets clamp to 0.
        assertEquals(base, AshvaldHudLayoutMath.compute(854, 480, 6500.0, 10000.0, 7800.0, 1450.0, 1, true));
        assertEquals(base, AshvaldHudLayoutMath.compute(854, 480, 6500.0, 10000.0, 7800.0, 1450.0, 1, true, -99));

        // Huge offset clamps so the bar bottom stays at/above sh-56.
        var huge = AshvaldHudLayoutMath.compute(854, 480, 6500.0, 10000.0, 7800.0, 1450.0, 1, true, 10000);
        assertEquals(480 - 56 - AshvaldHudLayoutMath.BAR_HEIGHT_PX, huge.barRect().y());
    }

    @Test
    void ashvaldPlateRectMirrorsOverlayPlateConstants() {
        var layout = AshvaldHudLayoutMath.compute(854, 480, 6500.0, 10000.0, 7800.0, 1450.0, 1, true);
        // barX=247 barW=360 titleY=22 subtitleY=52; plate padX=6 padTop=4 padBottom=4.
        assertEquals(
                new ScreenRect(241, 18, 372, 47),
                AshvaldHudLayoutMath.estimatePlateRect(854, 480, layout, false, false));
        // Stance gauge adds 6+4 above the subtitle row.
        assertEquals(
                new ScreenRect(241, 18, 372, 57),
                AshvaldHudLayoutMath.estimatePlateRect(854, 480, layout, true, false));
        // Separate warning row adds 13+11 instead of the 9px subtitle content.
        assertEquals(
                new ScreenRect(241, 18, 372, 62),
                AshvaldHudLayoutMath.estimatePlateRect(854, 480, layout, false, true));
        assertEquals(
                new ScreenRect(241, 18, 372, 72),
                AshvaldHudLayoutMath.estimatePlateRect(854, 480, layout, true, true));
        var hidden = AshvaldHudLayoutMath.compute(854, 480, 6500.0, 10000.0, 7800.0, 1450.0, 1, false);
        assertEquals(
                new ScreenRect(0, 0, 0, 0),
                AshvaldHudLayoutMath.estimatePlateRect(854, 480, hidden, true, true));
    }

    @Test
    void balanceDeltaLinesSeparateByPitchAndSingleLineIsLegacy() {
        BalanceDeltaAnimator.Line single = new BalanceDeltaAnimator.Line("+1.00", true, false, 1000L, 3000L);
        int[] one = BalanceDeltaAnimator.resolveNonOverlappingLocalYs(List.of(single), 1500L, false, 0.75f, 10, 10);
        int legacy = -10 + (int) (BalanceDeltaAnimator.floatOffsetY(single.progress(1500L), false, false) / 0.75f);
        assertArrayEquals(new int[] {legacy}, one);
        assertEquals(-28, one[0]);

        List<BalanceDeltaAnimator.Line> four = List.of(
                new BalanceDeltaAnimator.Line("a", true, false, 1000L, 9000L),
                new BalanceDeltaAnimator.Line("b", true, false, 1100L, 9000L),
                new BalanceDeltaAnimator.Line("c", true, false, 1200L, 9000L),
                new BalanceDeltaAnimator.Line("d", true, false, 1300L, 9000L));
        int[] ys = BalanceDeltaAnimator.resolveNonOverlappingLocalYs(four, 2000L, true, 0.75f, 10, 10);
        assertArrayEquals(new int[] {-48, -38, -28, -18}, ys);

        // Rainbow jackpot (10px pitch still enforced against an older normal line).
        List<BalanceDeltaAnimator.Line> mixed = List.of(
                new BalanceDeltaAnimator.Line("a", true, false, 1000L, 9000L),
                new BalanceDeltaAnimator.Line("jackpot", true, true, 5000L, 25000L));
        int[] mixedYs = BalanceDeltaAnimator.resolveNonOverlappingLocalYs(mixed, 6000L, true, 0.75f, 10, 10);
        assertArrayEquals(new int[] {-25, -15}, mixedYs);

        assertEquals(0, BalanceDeltaAnimator.resolveNonOverlappingLocalYs(List.of(), 2000L, false, 0.75f, 10, 10).length);
        assertEquals(0, BalanceDeltaAnimator.resolveNonOverlappingLocalYs(null, 2000L, false, 0.75f, 10, 10).length);
    }

    @Test
    void jukeboxExtraPetObstacleSelectsBelowPetCandidate() {
        Rect pet = new Rect(6, 8, 136, 96);
        // Thin blockers cover the standard candidates without covering (6,108).
        Rect centerBlock = new Rect(6, 200, 198, 25);
        Rect lowerBlock = new Rect(6, 242, 198, 10);
        HudLayout hud = JukeboxHudLayout.computeStyled(
                HudContext.simple(640, 360),
                JukeboxHudStyle.STONE_FULL,
                true,
                true,
                false,
                HudPart.JUKEBOX_HUD.defaultConfig(),
                List.of(pet, centerBlock, lowerBlock));
        assertEquals(new Rect(6, 108, 198, 90), hud.hudPanel());
        assertFalse(hud.hudPanel().intersects(pet));

        // Null extras in the 7-arg form match the legacy 6-arg result exactly.
        HudLayout legacy = JukeboxHudLayout.computeStyled(
                HudContext.simple(640, 360), JukeboxHudStyle.STONE_FULL, true, true, false,
                HudPart.JUKEBOX_HUD.defaultConfig());
        HudLayout withNull = JukeboxHudLayout.computeStyled(
                HudContext.simple(640, 360), JukeboxHudStyle.STONE_FULL, true, true, false,
                HudPart.JUKEBOX_HUD.defaultConfig(), null);
        assertEquals(legacy, withNull);
    }

    @Test
    void onboardingDynamicReservedTopPushesStackKeepingLegacyAt1920() {
        assertEquals(114, OnboardingLayoutMath.MINIMAP_BASE_HEIGHT);
        assertEquals(new OnboardingLayoutMath.Rect(1760, 227, 156, 54), OnboardingLayoutMath.computeMiniHud(1920, 1080));
        assertEquals(OnboardingLayoutMath.computeMiniHud(640, 360), OnboardingLayoutMath.computeMiniHud(640, 360, -1));
        assertEquals(OnboardingLayoutMath.computeMiniHud(640, 360), OnboardingLayoutMath.computeMiniHud(640, 360, 0));

        OnboardingLayoutMath.Rect mini = OnboardingLayoutMath.computeMiniHud(640, 360, 300);
        OnboardingLayoutMath.Rect toast = OnboardingLayoutMath.computeToast(640, 360, 300);
        assertFalse(mini.isEmpty());
        assertFalse(toast.isEmpty());
        assertEquals(300, mini.y());
        assertEquals(mini.bottom() + OnboardingLayoutMath.STACK_GAP, toast.y());
        assertFalse(mini.intersects(toast));

        assertTrue(OnboardingLayoutMath.computeMiniHud(640, 360, 1000).isEmpty());
        assertTrue(OnboardingLayoutMath.computeToast(640, 360, 1000).isEmpty());
    }

    @Test
    void normalTabReservedTopPushesPanelKeepingLegacyWhenUnset() {
        NormalTabLayout.Layout legacy10 =
                NormalTabLayout.compute(640, 360, 6, 44, 28, false, 80, 48, 64, 96);
        assertEquals(legacy10, NormalTabLayout.compute(640, 360, 6, 44, 28, false, 80, 48, 64, 96, 0));
        assertEquals(legacy10, NormalTabLayout.compute(640, 360, 6, 44, 28, false, 80, 48, 64, 96, 0, 0));
        assertEquals(legacy10, NormalTabLayout.compute(640, 360, 6, 44, 28, false, 80, 48, 64, 96, 0, -50));
        assertEquals(legacy10, NormalTabLayout.compute(640, 360, 6, 44, 28, false, 80, 48, 64, 96, 0, NormalTabLayout.TOP_MARGIN));

        NormalTabLayout.Layout pushed =
                NormalTabLayout.compute(640, 360, 6, 44, 28, false, 80, 48, 64, 96, 0, 40);
        assertEquals(40, pushed.panelY());
        assertTrue(pushed.panelBottom() <= 360 - NormalTabLayout.BOTTOM_MARGIN);

        NormalTabLayout.Layout many =
                NormalTabLayout.compute(640, 360, 40, 44, 28, false, 80, 48, 64, 96, 0, 100);
        assertEquals(100, many.panelY());
        assertEquals(14, many.visibleRows());
        assertEquals(26, many.hiddenCount());
        assertTrue(many.panelBottom() <= 360 - NormalTabLayout.BOTTOM_MARGIN);

        // Extreme reservedTop still keeps at least one row inside the bottom margin.
        NormalTabLayout.Layout extreme =
                NormalTabLayout.compute(640, 360, 40, 44, 28, false, 80, 48, 64, 96, 0, 330);
        assertEquals(1, extreme.visibleRows());
        assertTrue(extreme.panelBottom() <= 360 - NormalTabLayout.BOTTOM_MARGIN, "bottom=" + extreme.panelBottom());

        // reservedRight and reservedTop compose.
        NormalTabLayout.Layout both =
                NormalTabLayout.compute(540, 360, 6, 44, 28, false, 80, 48, 64, 96, 124, 40);
        assertEquals(40, both.panelY());
        assertTrue(both.panelRight() <= 416, "panelRight=" + both.panelRight());
    }
}
