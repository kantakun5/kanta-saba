package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** B-251 解禁ゲート（config 既定 OFF）と GUI 区分表示の固定テスト。 */
class BossToolGateTest {
    private static YamlConfiguration yaml(String text) throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(text);
        return config;
    }

    @Test
    void bossToolsConfigDefaultsOffAndReadsYamlExplicitly() throws Exception {
        assertFalse(BossToolConfig.DISABLED.enabled());
        assertTrue(BossToolConfig.ENABLED.enabled());
        assertEquals("boss-tools.enabled", BossToolConfig.CONFIG_PATH);
        assertFalse(BossToolConfig.load(null).enabled());
        assertFalse(BossToolConfig.load(yaml("rarity-weights:\n  level-1: [60, 25, 10, 4, 1]\n")).enabled());
        assertFalse(BossToolConfig.load(yaml("boss-tools:\n  enabled: false\n")).enabled());
        assertTrue(BossToolConfig.load(yaml("boss-tools:\n  enabled: true\n")).enabled());
    }

    @Test
    void recipeDescriptorsAreHiddenWhenDisabledAndUniqueWhenEnabled() {
        assertEquals(List.of(), BossToolRecipes.descriptorsFor(BossToolConfig.DISABLED));
        assertEquals(List.of(), BossToolRecipes.descriptorsFor(null));

        List<BossToolCatalog.RecipeDescriptor> descriptors =
                BossToolRecipes.descriptorsFor(BossToolConfig.ENABLED);
        assertEquals(2, descriptors.size());
        Set<String> keys = new HashSet<>();
        Set<String> toolIds = new HashSet<>();
        for (BossToolCatalog.RecipeDescriptor descriptor : descriptors) {
            assertTrue(keys.add(descriptor.key()), descriptor.key());
            assertTrue(toolIds.add(descriptor.toolId()), descriptor.toolId());
            assertEquals("IRON_INGOT", descriptor.commonMaterialName());
            assertTrue(descriptor.refinedBaseMaterialNames().contains("IRON_INGOT"));
            assertTrue(descriptor.refinedBaseMaterialNames().contains("NETHERITE_INGOT"));
            assertTrue(descriptor.refinedBaseMaterialNames().contains("MAGMA_CREAM"));
            assertTrue(descriptor.refinedBaseMaterialNames().contains("NETHERITE_SCRAP"));
        }
        assertEquals(Set.of("boss_whetstone", "boss_reinforce_kit"), toolIds);
        assertTrue(keys.contains("fugucrafting:boss_whetstone"));
        assertTrue(keys.contains("fugucrafting:boss_reinforce_kit"));
        assertTrue(
                BossToolRecipes.isBossRecipeKey(
                        new org.bukkit.NamespacedKey("fugucrafting", "boss_whetstone")));
        assertTrue(
                BossToolRecipes.isBossRecipeKey(
                        new org.bukkit.NamespacedKey("fugucrafting", "boss_reinforce_kit")));
        assertFalse(
                BossToolRecipes.isBossRecipeKey(
                        new org.bukkit.NamespacedKey("fugucrafting", "iron_sword")));
        assertFalse(BossToolRecipes.isBossRecipeKey(null));
    }

    @Test
    void catalogDescriptorsMatchDefinitionsOneToOne() {
        List<BossToolCatalog.RecipeDescriptor> fromCatalog = BossToolCatalog.descriptors();
        assertEquals(BossToolCatalog.all().size(), fromCatalog.size());
        for (int i = 0; i < fromCatalog.size(); i++) {
            assertEquals(BossToolCatalog.all().get(i).id(), fromCatalog.get(i).toolId());
        }
    }

    @Test
    void craftGuiBossToolSlotsAreUniqueFreeAndGated() {
        assertEquals(List.of(), CraftGui.bossToolSlots(false));
        List<Integer> slots = CraftGui.bossToolSlots(true);
        assertEquals(3, slots.size());
        Set<Integer> occupied = new HashSet<>();
        occupied.add(CraftGui.HEADER_SLOT);
        occupied.add(CraftGui.BACK_SLOT);
        occupied.add(CraftGui.SUBVIEW_CLOSE_SLOT);
        for (int slot : CraftGui.catalogSlots()) {
            occupied.add(slot);
        }
        for (int slot : slots) {
            assertTrue(slot >= 0 && slot < CraftGui.GUI_SIZE, "slot " + slot);
            assertTrue(occupied.add(slot), "boss slot collides: " + slot);
        }
        assertTrue(CraftGui.bossToolGuideLines(BossToolCatalog.WHETSTONE).stream()
                .anyMatch(line -> line.contains("精錬・鋸刃の残滓")));
        assertTrue(CraftGui.bossToolGuideLines(BossToolCatalog.REINFORCE).stream()
                .anyMatch(line -> line.contains("精錬・灰燼の残滓")));
    }

    @Test
    void hubPanelGuideShowsBossToolSectionOnlyWhenEnabled() {
        CraftTables tables = CraftTables.defaults();
        HubPanelView off =
                CraftingHubPanelProvider.buildView(42, tables, CraftingHubPanelProvider.Tab.GUIDE);
        assertEquals(3, off.sections().size());
        assertFalse(
                off.sections().stream().anyMatch(s -> s.heading().startsWith("王殺しの道具")));

        HubPanelView on =
                CraftingHubPanelProvider.buildView(
                        42, tables, CraftingHubPanelProvider.Tab.GUIDE, "", HubPanelView.TONE_INFO, true);
        assertEquals(4, on.sections().size());
        HubPanelView.Section boss = on.sections().get(3);
        assertEquals("王殺しの道具（対ボス準備品）", boss.heading());
        assertEquals(2, boss.rows().size());
        assertEquals("王殺しの砥石", boss.rows().get(0).label());
        assertEquals("王殺しの補強", boss.rows().get(1).label());
        assertTrue(boss.rows().get(0).subtext().contains("鉄インゴット"));
        assertTrue(boss.rows().get(1).subtext().contains("精錬・炉心の残滓"));
        // 付加効果図鑑の位置（2 番目）は有効時も不変。
        assertEquals("12種の付加効果", on.sections().get(1).heading());
        assertEquals(12, on.sections().get(1).rows().size());
    }

    @Test
    void shippedConfigDefaultsBossToolsOff() throws Exception {
        try (var input = BossToolGateTest.class.getResourceAsStream("/config.yml")) {
            org.junit.jupiter.api.Assertions.assertNotNull(input, "shipped config.yml must be on classpath");
            YamlConfiguration shipped =
                    YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(input, java.nio.charset.StandardCharsets.UTF_8));
            assertTrue(shipped.isSet("boss-tools.enabled"), "boss-tools.enabled must be present");
            assertFalse(shipped.getBoolean("boss-tools.enabled", true));
            assertFalse(BossToolConfig.load(shipped).enabled());
        }
    }
}
