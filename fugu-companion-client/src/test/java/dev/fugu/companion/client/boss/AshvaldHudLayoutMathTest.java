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
        // 1.0f typography metrics: bar 10px, title 14px above bar, subtitle 6px below bar
        assertEquals(10, AshvaldHudLayoutMath.BAR_HEIGHT_PX);
        assertEquals(22, AshvaldHudLayoutMath.TOP_MARGIN_PX);
        assertEquals(14, AshvaldHudLayoutMath.TITLE_OFFSET_ABOVE_BAR_PX);
        assertEquals(AshvaldHudLayoutMath.BAR_HEIGHT_PX, layout.barRect().height());
        assertEquals(AshvaldHudLayoutMath.TITLE_OFFSET_ABOVE_BAR_PX, layout.barRect().y() - layout.titleY());
        assertEquals(
                layout.barRect().y() + AshvaldHudLayoutMath.BAR_HEIGHT_PX + 6, layout.subtitleY());
        assertEquals(layout.titleY(), layout.damageTextY());
        // Top-center area, completely clear of bottom survival hearts/hotbar and ActionBar warnings.
        // Title at y=22 leaves room for the dark backdrop plate (4px above title) inside the screen.
        assertTrue(layout.titleY() >= 16 && layout.titleY() <= 28);
        assertTrue(layout.titleY() - 4 >= 0);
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
    void layoutAndBackdropPlateFitInsideViewportAtEverySupportedResolution() {
        int[][] sizes = {{427, 240}, {640, 360}, {854, 480}, {960, 540}};
        double[][] hpCases = {{10000.0, 10000.0}, {6500.0, 7800.0}, {0.0, 0.0}};
        for (int[] size : sizes) {
            int screenW = size[0];
            int screenH = size[1];
            for (double[] hp : hpCases) {
                var layout =
                        AshvaldHudLayoutMath.compute(
                                screenW, screenH, hp[0], 10000.0, Math.max(hp[0], hp[1]), 250.0, 1, true);
                assertTrue(layout.visible(), screenW + "x" + screenH);
                // Bar + frame horizontally inside the viewport (plate adds 6px each side of the bar)
                assertTrue(layout.barRect().x() - 6 >= 0, "plate left inside " + screenW);
                assertTrue(
                        layout.barRect().x() + layout.barRect().width() + 6 <= screenW,
                        "plate right inside " + screenW);
                assertTrue(layout.frameRect().x() >= 0 && layout.frameRect().y() >= 0);
                assertTrue(
                        layout.frameRect().x() + layout.frameRect().width() <= screenW
                                && layout.frameRect().y() + layout.frameRect().height() <= screenH);
                // Title row, bar row, and subtitle row never overlap and stay on screen:
                // title text is 9px at 1.0f, plate reserves 4px above title and 4px below subtitle.
                assertTrue(layout.titleY() - 4 >= 0, "plate top inside " + screenH);
                assertTrue(layout.titleY() + 9 <= layout.barRect().y(), "title above bar");
                assertTrue(
                        layout.barRect().y() + layout.barRect().height() <= layout.subtitleY(),
                        "bar above subtitle");
                assertTrue(layout.subtitleY() + 9 + 4 <= screenH, "plate bottom inside " + screenH);
                assertTrue(layout.subtitleY() + 9 < screenH - 80, "clear of bottom HUD at " + screenH);
                // Fill <= trail <= full bar, phase marker inside the bar
                assertTrue(layout.fillRect().width() <= layout.trailRect().width());
                assertTrue(layout.trailRect().width() <= layout.barRect().width());
                assertTrue(layout.phaseMarkerX() > layout.barRect().x());
                assertTrue(
                        layout.phaseMarkerX()
                                < layout.barRect().x() + layout.barRect().width());
            }
        }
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
