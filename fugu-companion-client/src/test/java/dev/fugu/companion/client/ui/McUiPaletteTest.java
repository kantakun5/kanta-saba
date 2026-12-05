package dev.fugu.companion.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class McUiPaletteTest {
    private static final List<String> ALL_TRADERS =
            List.of(
                    "general",
                    "blackmarket",
                    "potion",
                    "weapons",
                    "armor",
                    "food",
                    "ores",
                    "magic",
                    "blocks");

    @Test
    void lightSurfaceTextMeetsWcagAaContrastAgainstStonePanel() {
        int[] tokens = {
            McUiPalette.TEXT_TITLE,
            McUiPalette.TEXT_PRIMARY,
            McUiPalette.TEXT_PRICE_GOLD,
            McUiPalette.TEXT_SELL_GREEN,
            McUiPalette.TEXT_ACCENT_BLUE,
            McUiPalette.TEXT_DANGER
        };
        for (int fg : tokens) {
            double ratio = McUiPalette.contrastRatio(fg, McUiPalette.PANEL_BG);
            assertTrue(
                    ratio >= 4.5,
                    String.format("Light token 0x%08X contrast against PANEL_BG was %.2f", fg, ratio));
        }
    }

    @Test
    void disabledCardTextMeetsWcagAaContrastAgainstDisabledBg() {
        int[] tokens = {McUiPalette.TEXT_ON_DISABLED, McUiPalette.TEXT_DANGER};
        for (int fg : tokens) {
            double ratio = McUiPalette.contrastRatio(fg, McUiPalette.CARD_BG_DISABLED);
            assertTrue(
                    ratio >= 4.5,
                    String.format(
                            "Disabled token 0x%08X contrast against CARD_BG_DISABLED was %.2f",
                            fg, ratio));
        }
    }

    @Test
    void disabledButtonTextMeetsContrastAgainstLightStoneButtonBg() {
        double ratio = McUiPalette.contrastRatio(McUiPalette.DISABLED_BTN_TEXT, McUiPalette.DISABLED_BTN_BG);
        assertTrue(
                ratio >= 3.5,
                String.format(
                        "DISABLED_BTN_TEXT contrast against DISABLED_BTN_BG was %.2f", ratio));
    }

    @Test
    void parchmentTextMeetsWcagAaContrastAgainstParchmentBg() {
        int[] tokens = {McUiPalette.PARCHMENT_TEXT, McUiPalette.PARCHMENT_THINKING};
        for (int fg : tokens) {
            double ratio = McUiPalette.contrastRatio(fg, McUiPalette.PARCHMENT_BG);
            assertTrue(
                    ratio >= 4.5,
                    String.format("Parchment token 0x%08X contrast against PARCHMENT_BG was %.2f", fg, ratio));
        }
    }

    @Test
    void darkSurfaceTextMeetsWcagAaContrastAgainstCounterAndStage() {
        int[] tokens = {
            McUiPalette.DARK_TEXT_PRIMARY,
            McUiPalette.DARK_GOLD,
            McUiPalette.DARK_YELLOW,
            McUiPalette.DARK_GREEN,
            McUiPalette.DARK_AQUA,
            McUiPalette.DARK_RED
        };
        int[] darkBgs = {McUiPalette.COUNTER_BG, McUiPalette.STAGE_BG_TOP};
        for (int bg : darkBgs) {
            for (int fg : tokens) {
                double ratio = McUiPalette.contrastRatio(fg, bg);
                assertTrue(
                        ratio >= 4.5,
                        String.format("Dark token 0x%08X contrast against 0x%08X was %.2f", fg, bg, ratio));
            }
        }
    }

    @Test
    void microTagLockedTileAndWoodHeaderMeetWcagAaContrast() {
        int[] microTagTokens = {
            McUiPalette.DARK_GOLD,
            McUiPalette.DARK_GREEN,
            McUiPalette.DARK_CORAL_RED,
            McUiPalette.DARK_TEXT_PRIMARY
        };
        for (int fg : microTagTokens) {
            double ratio = McUiPalette.contrastRatio(fg, McUiPalette.MICRO_TAG_BG);
            assertTrue(
                    ratio >= 4.5,
                    String.format("Micro-tag token 0x%08X contrast against MICRO_TAG_BG was %.2f", fg, ratio));
        }

        double dangerOnLockedRatio = McUiPalette.contrastRatio(McUiPalette.TEXT_DANGER, McUiPalette.SLOT_TILE_LOCKED);
        assertTrue(
                dangerOnLockedRatio >= 4.5,
                String.format("TEXT_DANGER contrast against SLOT_TILE_LOCKED was %.2f", dangerOnLockedRatio));

        double woodHeaderRatio = McUiPalette.contrastRatio(McUiPalette.WOOD_HEADER_TEXT, McUiPalette.WOOD_BEVEL_DARK);
        assertTrue(
                woodHeaderRatio >= 4.5,
                String.format("WOOD_HEADER_TEXT contrast against WOOD_BEVEL_DARK was %.2f", woodHeaderRatio));
    }

    @Test
    void traderAccentsAreOpaqueDistinctAndMuted() {
        Set<Integer> seen = new HashSet<>();
        for (String id : ALL_TRADERS) {
            int argb = McUiPalette.traderAccent(id);
            assertEquals(0xFF, (argb >>> 24) & 0xFF, "Accent must be opaque for " + id);
            assertTrue(seen.add(argb), "Duplicate accent color for " + id);
            int r = (argb >>> 16) & 0xFF;
            int g = (argb >>> 8) & 0xFF;
            int b = argb & 0xFF;
            int maxChannel = Math.max(r, Math.max(g, b));
            assertTrue(
                    maxChannel <= 0xC0,
                    String.format("Accent for %s too bright (maxChannel=0x%02X)", id, maxChannel));
            double sat = McUiPalette.hslSaturation(argb);
            assertTrue(
                    sat <= 0.69,
                    String.format("Accent for %s too saturated (sat=%.3f)", id, sat));
        }
        assertEquals(McUiPalette.DEFAULT_TRADER_ACCENT, McUiPalette.traderAccent(null));
        assertEquals(McUiPalette.DEFAULT_TRADER_ACCENT, McUiPalette.traderAccent("unknown"));
        assertEquals(McUiPalette.traderAccent("blackmarket"), McUiPalette.traderAccent(" BLACKMARKET "));
    }

    @Test
    void moodBarAndEmotionBadgeCoverAllBranches() {
        assertEquals(McUiPalette.BAR_GOOD, McUiPalette.moodBarColor(100));
        assertEquals(McUiPalette.BAR_GOOD, McUiPalette.moodBarColor(65));
        assertEquals(McUiPalette.BAR_MID, McUiPalette.moodBarColor(64));
        assertEquals(McUiPalette.BAR_MID, McUiPalette.moodBarColor(35));
        assertEquals(McUiPalette.BAR_LOW, McUiPalette.moodBarColor(34));
        assertEquals(McUiPalette.BAR_LOW, McUiPalette.moodBarColor(0));

        assertEquals(McUiPalette.DARK_GREEN, McUiPalette.emotionBadgeColor("HAPPY"));
        assertEquals(McUiPalette.DARK_AQUA, McUiPalette.emotionBadgeColor("thinking"));
        assertEquals(McUiPalette.DARK_RED, McUiPalette.emotionBadgeColor("ANNOYED"));
        assertEquals(McUiPalette.DARK_GOLD, McUiPalette.emotionBadgeColor("DEAL"));
        assertEquals(McUiPalette.DARK_TEXT_MUTED, McUiPalette.emotionBadgeColor("NEUTRAL"));
        assertEquals(McUiPalette.DARK_TEXT_MUTED, McUiPalette.emotionBadgeColor(null));
        assertEquals(McUiPalette.DARK_TEXT_MUTED, McUiPalette.emotionBadgeColor(""));
    }
}
