package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class WorkbenchLevelDisplayTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final LegacyComponentSerializer BUKKIT_HEX =
            LegacyComponentSerializer.builder()
                    .character('§')
                    .hexColors()
                    .useUnusualXRepeatedCharacterHexFormat()
                    .build();

    @Test
    void formatsWorkbenchTitleLegacyHexAndSubtitleAcrossAllLevels() {
        CraftTables tables = CraftTables.defaults();

        assertEquals("作業台 Lv.1 (0/20)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(0, tables)));
        assertEquals("作業台 Lv.1 (19/20)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(19, tables)));
        assertEquals("作業台 Lv.2 (20/60)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(20, tables)));
        assertEquals("作業台 Lv.3 (105/150)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(105, tables)));
        assertEquals("作業台 Lv.4 (299/300)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(299, tables)));
        assertEquals("作業台 Lv.5 (最大)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(300, tables)));
        assertEquals("作業台 Lv.5 (最大)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(9999, tables)));
        assertEquals("作業台 Lv.1 (0/20)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(-5, tables)));

        String legacyLv3 = WorkbenchLevelDisplay.workbenchLegacyTitle(132, tables);
        assertTrue(legacyLv3.contains("§x§0§b§3§d§9§1"), "should preserve Bukkit hex color: " + legacyLv3);
        assertEquals("作業台 Lv.3 (132/150)", PLAIN.serialize(BUKKIT_HEX.deserialize(legacyLv3)));

        assertEquals("作業台 Lv.3（105/150・あと45個）", WorkbenchLevelDisplay.rerollPanelSubtitle(105, tables));
        assertEquals("作業台 Lv.5 最大（累計 312個）", WorkbenchLevelDisplay.rerollPanelSubtitle(312, tables));

        // Edge cases: null tables, negative counts, empty/single custom thresholds.
        assertEquals("作業台 Lv.1 (0/20)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitle(-10, null)));
        assertEquals("作業台 Lv.1（0/20・あと20個）", WorkbenchLevelDisplay.rerollPanelSubtitle(-10, null));
        assertEquals("作業台 Lv.1 (0/20)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitleForThresholds(0, null)));
        assertEquals("作業台 Lv.1 (0/20)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitleForThresholds(0, new int[0])));
        assertEquals("作業台 Lv.1 (最大)", PLAIN.serialize(WorkbenchLevelDisplay.workbenchTitleForThresholds(0, new int[] {0})));
    }

    @Test
    void titleColorsMeetWcagAaContrastOnVanillaWorkbenchBackground() {
        double bgLum = relativeLuminance(0xC6C6C6);
        double baseRatio =
                (bgLum + 0.05) / (relativeLuminance(WorkbenchLevelDisplay.TITLE_BASE_COLOR.value()) + 0.05);
        assertTrue(baseRatio >= 5.0, "TITLE_BASE_COLOR contrast ratio was " + baseRatio);
        double subRatio =
                (bgLum + 0.05) / (relativeLuminance(WorkbenchLevelDisplay.TITLE_SUB_COLOR.value()) + 0.05);
        assertTrue(subRatio >= 5.0, "TITLE_SUB_COLOR contrast ratio was " + subRatio);
        for (int level = 1; level <= 5; level++) {
            TextColor c = WorkbenchLevelDisplay.titleLevelColor(level);
            double ratio = (bgLum + 0.05) / (relativeLuminance(c.value()) + 0.05);
            assertTrue(
                    ratio >= 5.0,
                    "Lv." + level + " color " + c.asHexString() + " contrast ratio was " + ratio);
        }
    }

    @Test
    void lifecycleManagesTitleOverrideLiveSyncAndCleanupWithoutLeaks() {
        CraftTables tables = CraftTables.defaults();
        WorkbenchLevelDisplay display = new WorkbenchLevelDisplay(tables);
        UUID playerId = UUID.randomUUID();
        List<String> updatedTitles = new ArrayList<>();

        // 1) Non-workbench inventory (CHEST / CRAFTING) is untouched.
        assertNull(display.decideTitleOverride(playerId, "CHEST", null, 105));
        assertNull(display.decideTitleOverride(playerId, "CRAFTING", null, 105));
        assertEquals(0, display.managedCountForTest());

        // 2) Existing titleOverride is preserved and NOT managed for live updates.
        assertNull(display.decideTitleOverride(playerId, "WORKBENCH", Component.text("カスタム作業台"), 105));
        assertEquals(0, display.managedCountForTest());
        display.applyRefresh(playerId, true, "WORKBENCH", 106, updatedTitles::add);
        assertTrue(updatedTitles.isEmpty());

        // 3) Vanilla WORKBENCH gets titleOverride and registers for live updates.
        Component title = display.decideTitleOverride(playerId, "WORKBENCH", null, 131);
        assertNotNull(title);
        assertEquals("作業台 Lv.3 (131/150)", PLAIN.serialize(title));
        assertEquals(1, display.managedCountForTest());

        // 4) Crafting live-updates the open workbench title (including level-up Lv.3 -> Lv.4).
        display.applyRefresh(playerId, true, "WORKBENCH", 132, updatedTitles::add);
        display.applyRefresh(playerId, true, "WORKBENCH", 150, updatedTitles::add);
        assertEquals(2, updatedTitles.size());
        assertEquals("作業台 Lv.3 (132/150)", PLAIN.serialize(BUKKIT_HEX.deserialize(updatedTitles.get(0))));
        assertEquals("作業台 Lv.4 (150/300)", PLAIN.serialize(BUKKIT_HEX.deserialize(updatedTitles.get(1))));

        // 5) Closing a non-workbench does NOT clear the managed workbench state.
        display.handleClose(playerId, "CHEST");
        assertEquals(1, display.managedCountForTest());

        // 6) Closing WORKBENCH removes tracked state so subsequent refresh is a no-op.
        display.handleClose(playerId, "WORKBENCH");
        assertEquals(0, display.managedCountForTest());
        display.applyRefresh(playerId, true, "WORKBENCH", 151, updatedTitles::add);
        assertEquals(2, updatedTitles.size());

        // 7) Stale top inventory on refresh auto-cleans without touching non-workbench title.
        display.decideTitleOverride(playerId, "WORKBENCH", null, 299);
        assertEquals(1, display.managedCountForTest());
        display.applyRefresh(playerId, true, "CRAFTING", 300, updatedTitles::add);
        assertEquals(0, display.managedCountForTest());
        assertEquals(2, updatedTitles.size());

        // 8) Quit and shutdown clear all tracked players.
        UUID p2 = UUID.randomUUID();
        display.decideTitleOverride(playerId, "WORKBENCH", null, 300);
        display.decideTitleOverride(p2, "WORKBENCH", null, 5);
        assertEquals(2, display.managedCountForTest());
        display.handleQuit(playerId);
        assertEquals(1, display.managedCountForTest());
        display.shutdown();
        assertEquals(0, display.managedCountForTest());
    }

    private static double relativeLuminance(int rgb) {
        double r = channel(((rgb >> 16) & 0xFF) / 255.0);
        double g = channel(((rgb >> 8) & 0xFF) / 255.0);
        double b = channel((rgb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(double srgb) {
        return srgb <= 0.03928 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
    }
}
