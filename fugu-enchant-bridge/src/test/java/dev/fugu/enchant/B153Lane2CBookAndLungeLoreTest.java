package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

final class B153Lane2CBookAndLungeLoreTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    @Test
    void lungeLoreShowsScaledImpulseAndCapIndicator() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.lunge", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        List<String> lv1 = plain("lunge", 1, cfg);
        List<String> lv3 = plain("lunge", 3, cfg);
        List<String> lv2048 = plain("lunge", 2048, cfg);

        assertTrue(lv1.stream().anyMatch(s -> s.contains("突進0.46") && !s.contains("*")), lv1.toString());
        assertTrue(lv3.stream().anyMatch(s -> s.contains("突進1.37") && !s.contains("*")), lv3.toString());
        assertTrue(lv2048.stream().anyMatch(s -> s.contains("突進5.00*")), lv2048.toString());
    }

    @Test
    void depthStriderAndSwiftSneakLoreReflectCappedWave2Bonuses() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.depth_strider", 0);
        yaml.set("soft-caps.enchants.swift_sneak", 2048);
        yaml.set("depth-strider-water-speed-cap", 5.0);
        yaml.set("swift-sneak-speed-cap", 5.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        List<String> depth3 = plain("depth_strider", 3, cfg);
        List<String> depth2048 = plain("depth_strider", 2048, cfg);
        assertTrue(depth3.stream().anyMatch(s -> s.contains("水中移動×1.00") && !s.contains("*")), depth3.toString());
        assertTrue(depth2048.stream().anyMatch(s -> s.contains("水中×1.00/+500%*")), depth2048.toString());

        List<String> sneak5 = plain("swift_sneak", 5, cfg);
        List<String> sneak2048 = plain("swift_sneak", 2048, cfg);
        assertTrue(sneak5.stream().anyMatch(s -> s.contains("スニーク×0.75") && !s.contains("*")), sneak5.toString());
        assertTrue(sneak2048.stream().anyMatch(s -> s.contains("スニーク×1.00/+500%*")), sneak2048.toString());
    }

    @Test
    void loadoutCatalogIncludesLungeWithJapaneseLabel() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.lunge", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        LinkedHashMap<String, Integer> levels = new LinkedHashMap<>();
        levels.put("lunge", 2048);
        List<EnchantLoadoutCatalog.Row> rows = EnchantLoadoutCatalog.rowsFromLevels(levels, cfg);

        assertEquals(1, rows.size());
        assertEquals("攻撃", rows.get(0).group());
        assertEquals("突進", rows.get(0).label());
        assertEquals("HANDS_SUM", EnchantLoadoutCatalog.modeNameFor("lunge"));
        List<String> lines = EnchantLoadoutCatalog.toLines(rows);
        assertTrue(lines.stream().anyMatch(s -> s.equals("突進  合計Lv2048  突進5.00*")), lines.toString());
    }

    @Test
    void spearMaterialsHaveMaxStackSizeOne() {
        assertEquals(1, CraftEnchantRules.maxStackSizeOf("DIAMOND_SPEAR"));
        assertEquals(1, CraftEnchantRules.maxStackSizeOf("NETHERITE_SPEAR"));
        assertEquals(1, CraftEnchantRules.maxStackSizeOf("IRON_SPEAR"));
    }

    @Test
    void anvilVanillaCapAllowsPureRenameAt39LvAndRejectsNormalRepairOver40() {
        assertEquals(
                AnvilEnchantListener.VanillaCapAction.CAP_RENAME_TO_39,
                AnvilEnchantListener.evaluateVanillaCap(
                        false, 40, GameMode.SURVIVAL, false, true, true));
        assertEquals(
                AnvilEnchantListener.VanillaCapAction.REJECT_TOO_EXPENSIVE,
                AnvilEnchantListener.evaluateVanillaCap(
                        false, 40, GameMode.SURVIVAL, true, true, true));
        assertEquals(
                AnvilEnchantListener.VanillaCapAction.REJECT_TOO_EXPENSIVE,
                AnvilEnchantListener.evaluateVanillaCap(
                        false, 45, GameMode.SURVIVAL, true, true, false));
        assertEquals(
                AnvilEnchantListener.VanillaCapAction.REJECT_TOO_EXPENSIVE,
                AnvilEnchantListener.evaluateVanillaCap(
                        false, 40, GameMode.SURVIVAL, false, true, false));
        assertEquals(
                AnvilEnchantListener.VanillaCapAction.ALLOW,
                AnvilEnchantListener.evaluateVanillaCap(
                        false, 39, GameMode.SURVIVAL, true, true, false));
        assertEquals(
                AnvilEnchantListener.VanillaCapAction.ALLOW,
                AnvilEnchantListener.evaluateVanillaCap(
                        false, 50, GameMode.CREATIVE, true, true, false));
        assertEquals(
                AnvilEnchantListener.VanillaCapAction.ALLOW,
                AnvilEnchantListener.evaluateVanillaCap(
                        true, 50, GameMode.SURVIVAL, true, true, false));

        ItemMeta original = fakeMeta(false, null);
        ItemMeta renamed = fakeMeta(true, Component.text("My Sword"));
        ItemMeta sameName = fakeMeta(false, null);
        assertTrue(AnvilEnchantListener.hasDisplayNameChanged(original, renamed));
        assertFalse(AnvilEnchantListener.hasDisplayNameChanged(original, sameName));
    }

    @Test
    void bookSeparationBlocksActiveEffectsWhilePreservingStoredLevelsAndHasAny() {
        Map<NamespacedKey, Object> pdcStore = new LinkedHashMap<>();
        pdcStore.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        PersistentDataContainer pdc = fakePdc(pdcStore);

        // Unapplied ENCHANTED_BOOK: active level MUST be 0, storedOrAppliedLevel MUST return 2048.
        assertEquals(
                0,
                EnchantLevels.activeLevelFromMaps(
                        true, pdc, Map.of(), "minecraft:sharpness", 0));
        assertEquals(
                0,
                EnchantLevels.activeLevelFromMaps(
                        true, pdc, Map.of("minecraft:sharpness", 255), "minecraft:sharpness", 255));
        assertEquals(
                2048,
                EnchantLevels.storedOrAppliedLevelFromMaps(
                        pdc, Map.of(), Map.of("minecraft:sharpness", 255), "minecraft:sharpness"));

        // Applied weapon: both active and storedOrApplied return 2048.
        assertEquals(
                2048,
                EnchantLevels.activeLevelFromMaps(
                        false, pdc, Map.of("minecraft:sharpness", 255), "minecraft:sharpness", 255));
        assertEquals(
                2048,
                EnchantLevels.storedOrAppliedLevelFromMaps(
                        pdc, Map.of("minecraft:sharpness", 255), Map.of(), "minecraft:sharpness"));

        // Stale PDC without real enchant: both active and storedOrApplied return 0.
        assertEquals(
                0,
                EnchantLevels.activeLevelFromMaps(
                        false, pdc, Map.of(), "minecraft:sharpness", 0));
        assertEquals(
                0,
                EnchantLevels.storedOrAppliedLevelFromMaps(
                        pdc, Map.of(), Map.of(), "minecraft:sharpness"));

        // EnchantmentStorageMeta with stored enchants counts for hasAny (drop protection).
        EnchantmentStorageMeta storedBookMeta = fakeStorageMeta(true);
        EnchantmentStorageMeta emptyBookMeta = fakeStorageMeta(false);
        assertTrue(EnchantLevels.hasAny(storedBookMeta));
        assertFalse(EnchantLevels.hasAny(emptyBookMeta));
        assertTrue(AnvilEnchantListener.isStorageBookMeta(storedBookMeta));
        assertTrue(CraftEnchantListener.isStorageBookMeta(storedBookMeta));
        assertFalse(AnvilEnchantListener.isStorageBookMeta(fakeMeta(false, null)));
        assertFalse(CraftEnchantListener.isStorageBookMeta(fakeMeta(false, null)));
    }

    @Test
    void vanishingBookReadsTrueLevelAbove255AndLoreNeverDowngradesHigherStoredLevel() {
        Map<NamespacedKey, Object> pdcStore = new LinkedHashMap<>();
        pdcStore.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 2048);
        PersistentDataContainer pdc = fakePdc(pdcStore);

        // Stored vanishing book: active level is 0, storedOrAppliedLevel (used by VanishingCurseListener) is 2048.
        assertEquals(
                0,
                EnchantLevels.activeLevelFromMaps(
                        true, pdc, Map.of(), "minecraft:vanishing_curse", 0));
        assertEquals(
                2048,
                EnchantLevels.storedOrAppliedLevelFromMaps(
                        pdc, Map.of(), Map.of("minecraft:vanishing_curse", 255), "minecraft:vanishing_curse"));
        assertEquals(0, VanishingCurseListener.vanishingLevel(null));

        // Lore level resolution never downgrades a higher vanilla/stored level with a lower PDC value.
        assertEquals(255, EnchantStatLore.resolveEffectiveLevel(255, 200));
        assertEquals(2048, EnchantStatLore.resolveEffectiveLevel(255, 2048));
        assertEquals(255, EnchantStatLore.resolveEffectiveLevel(255, 0));
    }

    private static List<String> plain(String key, int level, EnchantBridgeConfig cfg) {
        return EnchantStatLore.buildForKey(key, level, cfg).stream().map(PLAIN::serialize).toList();
    }

    private static ItemMeta fakeMeta(boolean hasDisplayName, Component displayName) {
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("hasDisplayName".equals(name)) {
                                return hasDisplayName;
                            }
                            if ("displayName".equals(name)) {
                                return displayName;
                            }
                            return null;
                        });
    }

    private static EnchantmentStorageMeta fakeStorageMeta(boolean hasStoredEnchants) {
        return (EnchantmentStorageMeta)
                Proxy.newProxyInstance(
                        EnchantmentStorageMeta.class.getClassLoader(),
                        new Class<?>[] {EnchantmentStorageMeta.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("hasEnchants".equals(name)) {
                                return false;
                            }
                            if ("getEnchants".equals(name)) {
                                return Map.of();
                            }
                            if ("hasStoredEnchants".equals(name)) {
                                return hasStoredEnchants;
                            }
                            if ("getStoredEnchants".equals(name)) {
                                return Map.of();
                            }
                            return null;
                        });
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length == 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("remove".equals(name) && args != null && args.length == 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val != null && args[1] instanceof PersistentDataType<?, ?> t) {
                                    if (!t.getPrimitiveType().isInstance(val)) {
                                        throw new IllegalArgumentException("Type mismatch");
                                    }
                                }
                                return val;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> t) {
                                    return t.getPrimitiveType().isInstance(val);
                                }
                                return true;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
