package dev.fugu.companion.fabric.client.alchemy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.alchemy.AlchemyAction;
import dev.fugu.companion.client.alchemy.AlchemyClientState;
import dev.fugu.companion.client.alchemy.AlchemySnapshot;
import dev.fugu.companion.client.alchemy.AlchemySnapshot.VanillaEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.alchemy.FuguAlchemyScreen.ActiveListSpec;
import dev.fugu.companion.fabric.client.alchemy.FuguAlchemyScreen.GridSpec;
import dev.fugu.companion.fabric.client.alchemy.FuguAlchemyScreen.Layout;
import dev.fugu.companion.fabric.client.alchemy.FuguAlchemyScreen.Rect;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class FuguAlchemyScreenContractTest {

    @Test
    void layoutGuaranteesContainmentAndZeroOverlapAcrossResolutions() {
        int[][] resolutions = {
            {320, 200},
            {427, 240},
            {640, 360},
            {854, 480},
            {1920, 1080}
        };
        for (int[] res : resolutions) {
            int w = res[0];
            int h = res[1];
            Rect screen = new Rect(0, 0, w, h);
            Layout l = FuguAlchemyScreen.computeLayout(w, h);
            String tag = w + "x" + h;

            assertTrue(l.leftPane().containedWithin(screen), "leftPane out of screen at " + tag);
            assertTrue(l.rightPane().containedWithin(screen), "rightPane out of screen at " + tag);
            assertTrue(l.tabBar().containedWithin(screen), "tabBar out of screen at " + tag);
            assertFalse(l.leftPane().intersects(l.rightPane()), "left/right panes overlap at " + tag);
            assertEquals(l.rightPane().x() + 4, l.tabBar().x(), "tabBar aligned to rightPane at " + tag);

            if (w >= 640 && h >= 360) {
                assertEquals(154, l.leftPane().width(), "target leftDock width 154 at " + tag);
                assertEquals(284, l.rightPane().width(), "target rightTray width 284 at " + tag);
                assertEquals(256, l.leftPane().height(), "target height 256 at " + tag);
            }

            // 4 top tabs never overlap and fit inside tabBar
            for (int i = 0; i < 4; i++) {
                Rect t = l.tabRect(i);
                assertTrue(t.containedWithin(l.tabBar()), "tab " + i + " escaped tabBar at " + tag);
                for (int j = i + 1; j < 4; j++) {
                    assertFalse(t.intersects(l.tabRect(j)), "tabs overlap at " + tag);
                }
            }

            // Left dock regions (standard mode & vanilla mode)
            List<Rect> leftStandard =
                    List.of(l.leftHeader(), l.cauldronStage(), l.infoCardStandard(), l.brewBtn(), l.rankLabelRow(), l.rankBar());
            for (int i = 0; i < leftStandard.size(); i++) {
                Rect a = leftStandard.get(i);
                assertTrue(a.containedWithin(l.leftPane()), "left standard " + i + " escaped at " + tag);
                for (int j = i + 1; j < leftStandard.size(); j++) {
                    assertFalse(a.intersects(leftStandard.get(j)), "left standard overlap at " + tag);
                }
            }

            List<Rect> leftVanilla =
                    List.of(l.leftHeader(), l.cauldronStage(), l.infoCardVanilla(), l.modifierBtn(), l.brewBtn(), l.rankLabelRow(), l.rankBar());
            for (int i = 0; i < leftVanilla.size(); i++) {
                Rect a = leftVanilla.get(i);
                assertTrue(a.containedWithin(l.leftPane()), "left vanilla " + i + " escaped at " + tag);
                for (int j = i + 1; j < leftVanilla.size(); j++) {
                    assertFalse(a.intersects(leftVanilla.get(j)), "left vanilla overlap at " + tag);
                }
            }

            // Right pane regions
            List<Rect> rightRegions = List.of(l.rightHeader(), l.rightWell(), l.noticeStrip());
            for (int i = 0; i < rightRegions.size(); i++) {
                Rect a = rightRegions.get(i);
                assertTrue(a.containedWithin(l.rightPane()), "right region " + i + " escaped at " + tag);
                for (int j = i + 1; j < rightRegions.size(); j++) {
                    assertFalse(a.intersects(rightRegions.get(j)), "right region overlap at " + tag);
                }
            }
            assertTrue(l.f9Badge().containedWithin(l.rightHeader()), "f9Badge escaped header at " + tag);
            assertTrue(l.closeBtn().containedWithin(l.rightHeader()), "closeBtn escaped header at " + tag);
            assertFalse(l.f9Badge().intersects(l.closeBtn()), "f9Badge and closeBtn overlap at " + tag);

            // Well bottom action/pager buttons fit & don't overlap each other
            List<Rect> wellBtns = List.of(l.wellPrevBtn(), l.activeClearAllBtn(), l.wellNextBtn());
            for (int i = 0; i < wellBtns.size(); i++) {
                Rect a = wellBtns.get(i);
                assertTrue(a.containedWithin(l.rightWell()), "well button " + i + " escaped well at " + tag);
                for (int j = i + 1; j < wellBtns.size(); j++) {
                    assertFalse(a.intersects(wellBtns.get(j)), "well buttons overlap at " + tag);
                }
            }

            // Grid cells strictly fit inside rightWell and never touch compact pager buttons
            GridSpec gs = FuguAlchemyScreen.computeGridSpec(l.rightWell(), 23);
            assertTrue(gs.tileH() >= 32, "grid tileH must fit slot + tag at " + tag);
            for (int idx = 0; idx < gs.cellsPerPage(); idx++) {
                Rect cell = gs.cellRect(idx);
                assertTrue(cell.containedWithin(l.rightWell()), "grid cell " + idx + " escaped well at " + tag);
                if (gs.compactPagerActive()) {
                    for (Rect btn : wellBtns) {
                        assertFalse(cell.intersects(btn), "grid cell " + idx + " hit pager at " + tag);
                    }
                }
            }

            // Active effect cards strictly fit above well buttons & inside rightWell
            ActiveListSpec as = FuguAlchemyScreen.computeActiveSpec(l.rightWell(), l.activeClearAllBtn());
            for (int idx = 0; idx < as.cardsPerPage(); idx++) {
                Rect card = as.cardRect(l.rightWell(), idx);
                assertTrue(card.containedWithin(l.rightWell()), "active card " + idx + " escaped well at " + tag);
                for (Rect btn : wellBtns) {
                    assertFalse(card.intersects(btn), "active card " + idx + " hit button at " + tag);
                }
            }

            // Cauldron tab status + actionRow + guide strictly fit inside rightWell without overlap
            List<Rect> cauldronParts = List.of(l.cauldronStatusRect(), l.cauldronActionRow(), l.cauldronGuideRect());
            for (int i = 0; i < cauldronParts.size(); i++) {
                Rect a = cauldronParts.get(i);
                assertTrue(a.containedWithin(l.rightWell()), "cauldron part " + i + " escaped well at " + tag);
                for (int j = i + 1; j < cauldronParts.size(); j++) {
                    assertFalse(a.intersects(cauldronParts.get(j)), "cauldron parts overlap at " + tag);
                }
            }
        }
    }

    @Test
    void activeListPageClampAndVanillaModifierHelpersWorkCorrectly() {
        // P1-5: shrinking activeEffects clamps listPage cleanly
        assertEquals(1, FuguAlchemyScreen.clampPage(1, 5, 4));
        assertEquals(0, FuguAlchemyScreen.clampPage(1, 4, 4));
        assertEquals(0, FuguAlchemyScreen.clampPage(3, 0, 4));
        assertEquals(0, FuguAlchemyScreen.clampPage(-2, 10, 4));

        // P2-3: vanilla modifier support & extra ingredients
        VanillaEntry healing =
                new VanillaEntry(
                        "healing",
                        "治癒のポーション",
                        "即時HP回復",
                        0xF82423,
                        List.of("nether_wart", "glistering_melon_slice"),
                        List.of("ネザーウォート", "きらめくスイカの薄切り"),
                        "光石:II / 火薬:投擲 / 竜息:残留",
                        true);
        assertFalse(FuguAlchemyScreen.isVanillaModifierSupported(healing, AlchemyAction.MOD_EXTENDED));
        assertTrue(FuguAlchemyScreen.isVanillaModifierSupported(healing, AlchemyAction.MOD_UPGRADED));
        assertTrue(FuguAlchemyScreen.isVanillaModifierSupported(healing, AlchemyAction.MOD_SPLASH));
        assertTrue(FuguAlchemyScreen.isVanillaModifierSupported(healing, AlchemyAction.MOD_LINGERING));
        assertEquals(
                List.of("nether_wart", "glistering_melon_slice", "gunpowder", "dragon_breath"),
                FuguAlchemyScreen.effectiveVanillaIngredients(healing, AlchemyAction.MOD_LINGERING));
        assertEquals(
                List.of("ネザーウォート", "きらめくスイカの薄切り", "火薬", "ドラゴンブレス"),
                FuguAlchemyScreen.effectiveVanillaIngredientNamesJa(healing, AlchemyAction.MOD_LINGERING));

        // P2-4: crisp short labels for long vanilla potion names
        assertEquals("水中呼吸", FuguAlchemyScreen.vanillaShortLabel("water_breathing", "水中呼吸のポーション", false));
        assertEquals("水中", FuguAlchemyScreen.vanillaShortLabel("water_breathing", "水中呼吸のポーション", true));
        assertEquals("タートル", FuguAlchemyScreen.vanillaShortLabel("turtle_master", "タートルマスターのポーション", false));
        assertEquals("亀甲", FuguAlchemyScreen.vanillaShortLabel("turtle_master", "タートルマスターのポーション", true));
        assertEquals("スライム", FuguAlchemyScreen.vanillaShortLabel("oozing", "スライム化のポーション", false));
        assertEquals("粘液", FuguAlchemyScreen.vanillaShortLabel("oozing", "スライム化のポーション", true));
    }

    @Test
    void visualQaAndPatrolR2PolishHelpersBehaveCorrectly() {
        // P2-1: 5-mode cycle label shows index 1/5..5/5
        assertEquals("強化: 通常 (1/5)", FuguAlchemyScreen.formatModifierButtonLabel(AlchemyAction.MOD_NONE));
        assertEquals("強化: 延長 (2/5)", FuguAlchemyScreen.formatModifierButtonLabel(AlchemyAction.MOD_EXTENDED));
        assertEquals("強化: 強化II (3/5)", FuguAlchemyScreen.formatModifierButtonLabel(AlchemyAction.MOD_UPGRADED));
        assertEquals("強化: 投擲 (4/5)", FuguAlchemyScreen.formatModifierButtonLabel(AlchemyAction.MOD_SPLASH));
        assertEquals("強化: 残留 (5/5)", FuguAlchemyScreen.formatModifierButtonLabel(AlchemyAction.MOD_LINGERING));

        // Patrol-B R2-P2-1: survival bottleCount == 0 surfaces 瓶不足 and disables brew
        assertEquals("瓶不足", FuguAlchemyScreen.resolveBrewButtonLabel(true, true, true, true));
        assertFalse(FuguAlchemyScreen.isBrewButtonActive(true, true, true, true));
        assertEquals("手持ち素材で調合", FuguAlchemyScreen.resolveBrewButtonLabel(true, true, true, false));
        assertTrue(FuguAlchemyScreen.isBrewButtonActive(true, true, true, false));
        assertEquals("素材不足", FuguAlchemyScreen.resolveBrewButtonLabel(true, true, false, true));
        assertEquals("強化非対応", FuguAlchemyScreen.resolveBrewButtonLabel(true, false, false, true));

        // P2-4: muted ribbon lowers extreme saturation
        int muted = FuguAlchemyScreen.muteRibbonArgb(0xFF00FF); // bright magenta
        assertTrue(McUiPalette.hslSaturation(muted) < 0.72, "Muted ribbon saturation too high: " + McUiPalette.hslSaturation(muted));

        // P2-5: cauldron summary deduplicates X/6
        assertEquals("完成予定: 回収マグネットの霊薬", FuguAlchemyScreen.formatCauldronSummaryLine("素材 2/6・予定: 回収マグネットの霊薬", "回収マグネットの霊薬"));
        assertEquals("待機中", FuguAlchemyScreen.formatCauldronSummaryLine("素材 2/6・待機中", ""));
    }

    @Test
    void screenUsesPlanCNonNeonPaletteWithWcagAaContrastAndNoTestHookLeak() throws Exception {
        assertTrue(McUiPalette.contrastRatio(McUiPalette.PARCHMENT_TEXT, McUiPalette.PARCHMENT_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.TEXT_PRIMARY, McUiPalette.PANEL_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.TEXT_SELL_GREEN, McUiPalette.PARCHMENT_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.TEXT_DANGER, McUiPalette.PARCHMENT_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.DARK_GOLD, McUiPalette.MICRO_TAG_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.DARK_GREEN, McUiPalette.MICRO_TAG_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.WOOD_HEADER_TEXT, McUiPalette.WOOD_BEVEL_DARK) >= 4.5);

        Path src = Path.of("src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java");
        String code = Files.readString(src, StandardCharsets.UTF_8);
        assertFalse(code.contains("0xFF0B101B"), "Must not use dark-navy neon bg");
        assertFalse(code.contains("0xFF0F172A"), "Must not use slate neon bg");
        assertFalse(code.contains("pose.scale"), "All text on FuguAlchemyScreen must stay crisp 1.0x");
        assertFalse(code.contains("setSnapshotForTest"), "Production code must not call setSnapshotForTest");
        assertFalse(code.contains("BLOCK_BREWING_STAND_BREW") || code.contains("block.brewing_stand.brew"),
                "Brew completion sound must be server-authoritative");
        assertFalse(code.contains("B-185"), "Internal batch ID B-185 must not leak to player UI");
        assertFalse(code.contains("B-199"), "Internal batch ID B-199 must not leak to player UI");
        assertFalse(code.contains("alchemy_cauldron"), "Internal item ID must not leak to player UI");
        assertFalse(code.contains("マグマ/アメジスト"), "Obsolete pedestal guide text must stay removed");
        assertFalse(code.contains("錬金釜"), "Obsolete 錬金釜 label must be unified to 錬金炉");
        assertFalse(code.contains("6m以内"), "Nearby radius text must match 7m");
        assertTrue(code.contains("7m以内"), "Nearby radius text 7m以内 must be present");
        assertTrue(code.contains("禁断の錬金炉"), "Dedicated 2x2 Alchemy Furnace guide must be present");
        assertFalse(code.contains("\"濃縮+\""), "Must use unambiguous 濃縮率 label");
        assertTrue(code.contains("FovClientSettings.reduceMotion()"), "Must obey F9 reduceMotion");
        assertTrue(code.contains("DataComponents.POTION_CONTENTS"), "Must tint potion ItemStacks");
        assertTrue(code.contains("font.split"), "Left dock card must wrap long descriptions");
    }

    @Test
    void tabNormalizationAndVanillaModifierCycleCoverAllFourTabs() {
        assertEquals(AlchemySnapshot.TAB_DEX, AlchemySnapshot.normalizeTab(null));
        assertEquals(AlchemySnapshot.TAB_DEX, AlchemySnapshot.normalizeTab("unknown"));
        assertEquals(AlchemySnapshot.TAB_VANILLA, AlchemySnapshot.normalizeTab("vanilla"));
        assertEquals(AlchemySnapshot.TAB_ACTIVE, AlchemySnapshot.normalizeTab("ACTIVE"));
        assertEquals(AlchemySnapshot.TAB_CAULDRON, AlchemySnapshot.normalizeTab("cauldron"));

        AlchemyClientState.get().reset();
        assertEquals(AlchemyAction.MOD_NONE, AlchemyClientState.get().vanillaModifier());
        AlchemyClientState.get().cycleVanillaModifier();
        assertEquals(AlchemyAction.MOD_EXTENDED, AlchemyClientState.get().vanillaModifier());
        AlchemyClientState.get().cycleVanillaModifier();
        assertEquals(AlchemyAction.MOD_UPGRADED, AlchemyClientState.get().vanillaModifier());
        AlchemyClientState.get().cycleVanillaModifier();
        assertEquals(AlchemyAction.MOD_SPLASH, AlchemyClientState.get().vanillaModifier());
        AlchemyClientState.get().cycleVanillaModifier();
        assertEquals(AlchemyAction.MOD_LINGERING, AlchemyClientState.get().vanillaModifier());
        AlchemyClientState.get().cycleVanillaModifier();
        assertEquals(AlchemyAction.MOD_NONE, AlchemyClientState.get().vanillaModifier());
    }
}
