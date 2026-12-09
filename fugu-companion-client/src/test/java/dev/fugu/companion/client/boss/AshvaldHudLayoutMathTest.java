package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AshvaldHudLayoutMathTest {

    @Test
    void computesCenteredSoulslikeTopBarAnd55PercentPhaseMarkerWithoutBottomHudOverlap() {
        var layout =
                AshvaldHudLayoutMath.compute(
                        854, 480, 6500.0, 10000.0, 7800.0, 1450.4, 1, true);

        assertTrue(layout.visible());
        assertEquals(0.65, layout.hpRatio(), 1e-6);
        assertEquals(0.78, layout.trailRatio(), 1e-6);
        assertFalse(layout.phase2Active());
        assertEquals("1,450", layout.formattedRecentDamage());

        // Horizontally centered
        int center = layout.barRect().x() + layout.barRect().width() / 2;
        assertTrue(Math.abs(center - 427) <= 1);
        // Top-center area, completely clear of bottom survival hearts/hotbar and ActionBar warnings
        assertTrue(layout.titleY() >= 16 && layout.titleY() <= 28);
        assertTrue(layout.barRect().y() >= 28 && layout.barRect().y() <= 44);
        assertTrue(layout.subtitleY() + 12 < 360 - 80);
        // Fill <= trail <= full bar
        assertTrue(layout.fillRect().width() < layout.trailRect().width());
        assertTrue(layout.trailRect().width() <= layout.barRect().width());
        // Phase marker at 55% of bar width
        int expectedMarker =
                layout.barRect().x()
                        + (int) Math.round(layout.barRect().width() * AshvaldHudLayoutMath.PHASE2_THRESHOLD_RATIO);
        assertEquals(expectedMarker, layout.phaseMarkerX());
    }

    @Test
    void activatesPhase2BelowThresholdAndHidesWhenInactive() {
        var p2 = AshvaldHudLayoutMath.compute(640, 360, 5000.0, 10000.0, 5000.0, 0.0, 2, true);
        assertTrue(p2.visible());
        assertTrue(p2.phase2Active());
        assertEquals("", p2.formattedRecentDamage());

        var hidden = AshvaldHudLayoutMath.compute(640, 360, 5000.0, 10000.0, 5000.0, 0.0, 1, false);
        assertFalse(hidden.visible());
        assertEquals(AshvaldHudLayoutMath.HudLayout.HIDDEN, hidden);
    }
}
