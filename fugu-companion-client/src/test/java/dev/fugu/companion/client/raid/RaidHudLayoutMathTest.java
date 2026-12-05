package dev.fugu.companion.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidHudLayoutMath.Layout;
import dev.fugu.companion.client.raid.RaidHudLayoutMath.Rect;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.List;
import org.junit.jupiter.api.Test;

class RaidHudLayoutMathTest {
    private static final int[][] RESOLUTIONS = {
        {1280, 720},
        {854, 480},
        {640, 360},
        {427, 240},
        {360, 220}
    };

    @Test
    void zeroOverlapAndWithinBoundsAcrossAllFiveResolutions() {
        for (int[] res : RESOLUTIONS) {
            int w = res[0];
            int h = res[1];
            Rect screen = new Rect(0, 0, w, h);
            Layout layout = RaidHudLayoutMath.compute(w, h);

            assertTrue(screen.containsRect(layout.rightPanel()), "rightPanel out of bounds at " + w + "x" + h);
            assertTrue(layout.rightPanel().y() >= RaidHudLayoutMath.OUTER_MARGIN);
            assertTrue(w - layout.rightPanel().right() >= RaidHudLayoutMath.OUTER_MARGIN);
            assertTrue(screen.containsRect(layout.topBanner()), "topBanner out of bounds at " + w + "x" + h);
            assertFalse(layout.topBanner().isEmpty(), "topBanner empty in worst-case at " + w + "x" + h);
            assertFalse(
                    layout.rightPanel().intersects(layout.topBanner()),
                    "rightPanel overlaps topBanner at " + w + "x" + h);

            List<Rect> rightChildren = List.of(
                    layout.header(),
                    layout.floorRoom(),
                    layout.minimapWell(),
                    layout.lootPill(),
                    layout.threatBar(),
                    layout.partyBox());
            for (int i = 0; i < rightChildren.size(); i++) {
                Rect a = rightChildren.get(i);
                assertFalse(a.isEmpty(), "right child " + i + " empty at " + w + "x" + h);
                assertTrue(layout.rightPanel().containsRect(a), "right child " + i + " escapes panel at " + w + "x" + h);
                for (int j = i + 1; j < rightChildren.size(); j++) {
                    assertFalse(
                            a.intersects(rightChildren.get(j)),
                            "right children " + i + " and " + j + " overlap at " + w + "x" + h);
                }
            }

            List<Rect> bannerChildren = List.of(layout.bossBar(), layout.extractBar(), layout.downedBar());
            for (int i = 0; i < bannerChildren.size(); i++) {
                Rect a = bannerChildren.get(i);
                assertFalse(a.isEmpty(), "banner child " + i + " empty at " + w + "x" + h);
                assertTrue(layout.topBanner().containsRect(a), "banner child " + i + " escapes banner at " + w + "x" + h);
                for (int j = i + 1; j < bannerChildren.size(); j++) {
                    assertFalse(
                            a.intersects(bannerChildren.get(j)),
                            "banner children " + i + " and " + j + " overlap at " + w + "x" + h);
                }
            }
        }
    }

    @Test
    void soloSnapshotOmitsBannerAndPartyRowsCleanly() {
        RaidHudSnapshot solo = new RaidHudSnapshot(
                true, 1, "Tier1 地下", 600, 900, 1, 2, "石室", "入口", 1200L, 2, 0, 15, "",
                0, 0, 0, false, false, "", 0, 0, 0, false, 0,
                List.of(), 5, 5, 2, 2, List.of());
        for (int[] res : RESOLUTIONS) {
            Layout l = RaidHudLayoutMath.compute(res[0], res[1], solo);
            assertTrue(l.topBanner().isEmpty());
            assertTrue(l.partyBox().isEmpty());
            assertEquals(0, l.partyRows());
            assertTrue(new Rect(0, 0, res[0], res[1]).containsRect(l.rightPanel()));
        }
    }

    @Test
    void contrastAndNonNeonPaletteInvariantsHold() {
        // Every light-surface text color actually used on PANEL_BG (#C6C6C6) by RaidHudOverlay
        int[] lightTokensUsed = {
            McUiPalette.TEXT_TITLE,
            McUiPalette.TEXT_PRIMARY,
            McUiPalette.TEXT_PRICE_GOLD,
            McUiPalette.TEXT_SELL_GREEN,
            McUiPalette.TEXT_ACCENT_BLUE,
            McUiPalette.TEXT_DANGER
        };
        for (int fg : lightTokensUsed) {
            double ratio = McUiPalette.contrastRatio(fg, McUiPalette.PANEL_BG);
            assertTrue(ratio >= 4.5, String.format("Light token 0x%08X ratio=%.2f", fg, ratio));
        }
        // Document why TEXT_SECONDARY (#555555) must not be placed on PANEL_BG (#C6C6C6) for Raid HUD
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_SECONDARY, McUiPalette.PANEL_BG) < 4.5,
                "TEXT_SECONDARY should remain documented below 4.5:1 so TEXT_TITLE is used");

        int[] darkTokens = {McUiPalette.DARK_GOLD, McUiPalette.DARK_TEXT_PRIMARY};
        for (int fg : darkTokens) {
            double ratio = McUiPalette.contrastRatio(fg, McUiPalette.COUNTER_BG);
            assertTrue(ratio >= 4.5, String.format("Dark token 0x%08X ratio=%.2f", fg, ratio));
        }

        for (int type = 0; type <= RaidHudSnapshot.CELL_ALTAR; type++) {
            for (boolean visited : new boolean[] {false, true}) {
                int argb = RaidHudLayoutMath.cellColor(type, visited);
                assertEquals(0xFF, (argb >>> 24) & 0xFF);
                assertTrue(McUiPalette.hslSaturation(argb) <= 0.69, "Cell color too saturated for type " + type);
            }
        }
    }

    @Test
    void formattingAndConstantsMatchRaidSpec() {
        assertEquals(15_000, RaidHudSnapshot.DOWNED_TOTAL_MS);
        assertEquals(8, RaidHudSnapshot.MAX_GRID_SIZE);
        assertEquals("00:00", RaidHudLayoutMath.formatClock(-5));
        assertEquals("01:59", RaidHudLayoutMath.formatClock(119));
        assertEquals("15:00", RaidHudLayoutMath.formatClock(900));
        assertEquals("¥0", RaidHudLayoutMath.formatYen(0));
        assertEquals("¥12,345", RaidHudLayoutMath.formatYen(12345));
        assertEquals("-¥500", RaidHudLayoutMath.formatYen(-500));
        assertEquals(McUiPalette.BAR_GOOD, RaidHudLayoutMath.threatBarColor(20));
        assertEquals(McUiPalette.BAR_MID, RaidHudLayoutMath.threatBarColor(40));
        assertEquals(McUiPalette.BAR_LOW, RaidHudLayoutMath.threatBarColor(75));
    }
}
