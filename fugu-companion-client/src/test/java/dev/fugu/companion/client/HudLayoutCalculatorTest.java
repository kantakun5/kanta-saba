package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HudLayoutCalculatorTest {
    @Test
    void compactJukeboxAndSlotOddsNeverOverlapAcrossResolutions() {
        int[][] resolutions = {
            {320, 240},
            {640, 480},
            {854, 480},
            {1280, 720},
            {1920, 1080}
        };
        int[] panelHeights = {24, 60, 110, 160, 200};

        for (int[] res : resolutions) {
            int sw = res[0];
            int sh = res[1];
            int panelW = Math.max(64, Math.min(sw / 3, 220));
            for (int panelH : panelHeights) {
                HudLayoutCalculator.Layout layout =
                        HudLayoutCalculator.compute(sw, sh, true, true, true, panelW, panelH);

                assertTrue(layout.jukeboxCompact(), "Jukebox must compact when slot odds are visible");
                assertEquals(8, layout.jukebox().x());
                assertEquals(8, layout.jukebox().y());
                assertEquals(HudLayoutCalculator.COMPACT_CARD_H, layout.jukebox().height());
                assertTrue(
                        layout.slotOdds().y() >= Math.max(36, (sh - panelH) / 2),
                        "SlotOdds y must be >= max(36, (sh - panelH)/2)");

                assertFalse(
                        layout.jukebox().overlaps(layout.slotOdds()),
                        "Jukebox and SlotOdds overlapped at " + sw + "x" + sh + " panelH=" + panelH);
                assertFalse(
                        layout.jukebox().overlaps(layout.toast()),
                        "Jukebox and Toast overlapped at " + sw + "x" + sh + " panelH=" + panelH);
                assertFalse(
                        layout.slotOdds().overlaps(layout.toast()),
                        "SlotOdds and Toast overlapped at " + sw + "x" + sh + " panelH=" + panelH);
            }
        }
    }

    @Test
    void toastOnlyWithSlotOddsAlsoNeverOverlaps() {
        HudLayoutCalculator.Layout layout =
                HudLayoutCalculator.compute(320, 240, false, true, true, 106, 180);
        assertTrue(layout.jukebox().isEmpty());
        assertFalse(layout.toast().overlaps(layout.slotOdds()));
        assertEquals(8, layout.toast().y());
        assertTrue(layout.slotOdds().y() >= 36);
    }

    @Test
    void normalJukeboxUsedWhenSlotOddsHidden() {
        HudLayoutCalculator.Layout layout =
                HudLayoutCalculator.compute(1920, 1080, true, true, false, 0, 0);
        assertFalse(layout.jukeboxCompact());
        assertEquals(HudLayoutCalculator.NORMAL_CARD_H, layout.jukebox().height());
        assertEquals(1080 / 2 - 44, layout.jukebox().y());
        assertFalse(layout.jukebox().overlaps(layout.toast()));
        assertTrue(layout.slotOdds().isEmpty());
    }

    @Test
    void jukeboxAndToastNeverOverlapAcrossAllResolutionsWhenSlotOddsHidden() {
        int[][] resolutions = {
            {240, 120},
            {260, 120},
            {320, 120},
            {320, 240},
            {480, 270},
            {640, 480},
            {854, 480},
            {1280, 720},
            {1920, 1080}
        };
        for (int[] res : resolutions) {
            int sw = res[0];
            int sh = res[1];
            HudLayoutCalculator.Layout withToast =
                    HudLayoutCalculator.compute(sw, sh, true, true, false, 0, 0);
            assertFalse(
                    withToast.jukebox().overlaps(withToast.toast()),
                    "Jukebox and Toast overlapped at " + sw + "x" + sh);
            assertTrue(withToast.jukebox().right() <= sw, "Jukebox exceeded width at " + sw + "x" + sh);
            assertTrue(withToast.jukebox().bottom() <= sh, "Jukebox exceeded height at " + sw + "x" + sh);
            assertTrue(withToast.toast().right() <= sw, "Toast exceeded width at " + sw + "x" + sh);
            assertTrue(withToast.toast().bottom() <= sh, "Toast exceeded height at " + sw + "x" + sh);
            assertTrue(withToast.slotOdds().isEmpty());

            HudLayoutCalculator.Layout withoutToast =
                    HudLayoutCalculator.compute(sw, sh, true, false, false, 0, 0);
            assertTrue(withoutToast.toast().isEmpty());
            assertTrue(withoutToast.slotOdds().isEmpty());
        }

        HudLayoutCalculator.Layout lowRes =
                HudLayoutCalculator.compute(240, 120, true, true, false, 0, 0);
        assertTrue(lowRes.jukeboxCompact(), "240x120 must auto-compact Jukebox when toast is visible");
        assertEquals(HudLayoutCalculator.COMPACT_CARD_H, lowRes.jukebox().height());
        assertFalse(lowRes.jukebox().overlaps(lowRes.toast()));
    }
}
