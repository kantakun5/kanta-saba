package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.BagCurseSpi;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class B154Lane3A1EnchantBridgeTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    @AfterEach
    void cleanupStaticState() {
        LastPlayerDamager.clear();
        ConsumedEnchantStore.clearCache();
    }

    @Test
    void mergeLorePreservesForeignLoreAndKeepsAffixAtTailWithoutDuplicating() {
        Component bagLine =
                Component.text("Bag: 12/27 slots").insertion(EnchantBridgeContract.LORE_INSERTION_BAG);
        Component customLine = Component.text("Soulbound Relic");
        Component affixLine =
                Component.text("Affix: +10% Attack").insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX);

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.sharpness", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        List<Component> bridgeV1 = EnchantStatLore.buildForKey("sharpness", 100, cfg);
        for (Component c : bridgeV1) {
            assertEquals(EnchantBridgeContract.LORE_INSERTION_BRIDGE, c.insertion());
        }

        // Initial merge puts foreign/bag/custom before Bridge, and Bridge right before affix.
        List<Component> initial = List.of(bagLine, customLine, affixLine);
        List<Component> firstMerge = EnchantLoreService.mergeLore(initial, bridgeV1, false);
        assertEquals(bagLine, firstMerge.get(0));
        assertEquals(customLine, firstMerge.get(1));
        assertEquals(affixLine, firstMerge.get(firstMerge.size() - 1));
        assertTrue(EnchantLoreService.hasBridgeLore(firstMerge));

        // Re-merge with updated Bridge lore replaces ONLY Bridge lines (zero duplication).
        List<Component> bridgeV2 = EnchantStatLore.buildForKey("sharpness", 2048, cfg);
        List<Component> secondMerge = EnchantLoreService.mergeLore(firstMerge, bridgeV2, false);
        assertEquals(2 + bridgeV2.size() + 1, secondMerge.size());
        assertEquals(bagLine, secondMerge.get(0));
        assertEquals(customLine, secondMerge.get(1));
        assertEquals(affixLine, secondMerge.get(secondMerge.size() - 1));
        assertTrue(secondMerge.stream().anyMatch(c -> PLAIN.serialize(c).contains("Lv2048")));
        assertFalse(secondMerge.stream().anyMatch(c -> PLAIN.serialize(c).contains("Lv100")));

        // Empty bridgeLines (grindstone / Binding release) strips ONLY Bridge lines, never foreign!
        List<Component> stripped = EnchantLoreService.mergeLore(secondMerge, List.of(), false);
        assertEquals(List.of(bagLine, customLine, affixLine), stripped);
        assertFalse(EnchantLoreService.hasBridgeLore(stripped));
    }

    @Test
    void mergeLoreMigratesLegacyFullAndCompactBlocksWithoutTouchingForeignLore() {
        Component bagLine =
                Component.text("Bag: Rare").insertion(EnchantBridgeContract.LORE_INSERTION_BAG);
        Component affixLine =
                Component.text("Affix: Swift").insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX);
        Component customAfter = Component.text("Custom Note");

        List<Component> legacyFull =
                List.of(
                        bagLine,
                        Component.text("✦ 実効 ×1"),
                        Component.text("— 攻撃 —"),
                        Component.text("ダメージ増加 Lv5  +3.0ダメ"),
                        Component.text(EnchantBridgeContract.LEGACY_BRIDGE_FOOTER),
                        affixLine);
        List<Component> newBridge =
                EnchantStatLore.buildForKey("sharpness", 10, new EnchantBridgeConfig(new YamlConfiguration()));
        List<Component> migratedFull = EnchantLoreService.mergeLore(legacyFull, newBridge, true);
        assertEquals(bagLine, migratedFull.get(0));
        assertEquals(affixLine, migratedFull.get(migratedFull.size() - 1));
        assertFalse(migratedFull.stream().anyMatch(c -> PLAIN.serialize(c).contains("Lv5")));
        assertTrue(migratedFull.stream().anyMatch(c -> PLAIN.serialize(c).contains("Lv10")));

        List<Component> legacyCompact =
                List.of(
                        bagLine,
                        Component.text("✦ エンチャント"),
                        Component.text("ダメージ増加  Lv5"),
                        customAfter,
                        affixLine);
        List<Component> strippedCompact = EnchantLoreService.mergeLore(legacyCompact, List.of(), true);
        assertEquals(List.of(bagLine, customAfter, affixLine), strippedCompact);
    }

    @Test
    void statLoreCapsSingleItemSharpnessPowerPreventsLongOverflowAndMarksResultCaps() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.sharpness", 2048);
        yaml.set("soft-caps.enchants.power", 2048);
        yaml.set("soft-caps.enchants.fire_aspect", 0);
        yaml.set("soft-caps.enchants.flame", 0);
        yaml.set("soft-caps.enchants.looting", 2048);
        yaml.set("soft-caps.enchants.fortune", 2048);
        yaml.set("soft-caps.enchants.efficiency", 2048);
        yaml.set("soft-caps.enchants.frost_walker", 2048);
        yaml.set("soft-caps.enchants.soul_speed", 2048);
        yaml.set("soft-caps.enchants.depth_strider", 0);
        yaml.set("soft-caps.enchants.swift_sneak", 2048);
        yaml.set("soft-caps.enchants.lunge", 2048);
        yaml.set("soft-caps.enchants.protection", 2048);
        yaml.set("soft-caps.enchants.fire_protection", 2048);
        yaml.set("soft-caps.enchants.blast_protection", 2048);
        yaml.set("soft-caps.enchants.projectile_protection", 2048);
        yaml.set("soft-caps.enchants.feather_falling", 2048);
        yaml.set("bonus-damage-cap", 0);
        yaml.set("fire-ticks-cap", 0);
        yaml.set("protection-flat-cap", 100.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        // Single-item hover lore must cap sharpness/power at softCap (2048) instead of raw 4096.
        List<String> sharp4096 =
                EnchantStatLore.buildForKey("sharpness", 4096, cfg).stream().map(PLAIN::serialize).toList();
        assertTrue(sharp4096.stream().anyMatch(s -> s.contains("+1024.5ダメ*")), sharp4096.toString());

        List<String> power4096 =
                EnchantStatLore.buildForKey("power", 4096, cfg).stream().map(PLAIN::serialize).toList();
        assertTrue(power4096.stream().anyMatch(s -> s.contains("矢+1024.5*")), power4096.toString());

        // Combined loadout lore must NOT re-apply per-slot softCap to 4096.
        assertEquals("+2048.5ダメ", EnchantStatLore.effectOnlyCombined("sharpness", 4096, cfg));
        assertEquals("矢+2048.5", EnchantStatLore.effectOnlyCombined("power", 4096, cfg));

        // Long math (80L * soft) prevents negative int overflow for huge levels.
        String hugeFire = EnchantStatLore.effectOnlyCombined("fire_aspect", 30_000_000, cfg);
        assertFalse(hugeFire.contains("-"), "Fire aspect must not overflow negative: " + hugeFire);
        String hugeFlame = EnchantStatLore.effectOnlyCombined("flame", 30_000_000, cfg);
        assertFalse(hugeFlame.contains("-"), "Flame must not overflow negative: " + hugeFlame);

        // Result-cap '*' indicators on effectOnlyCombined & single-item buildForKey.
        assertTrue(EnchantStatLore.effectOnlyCombined("looting", 2048, cfg).endsWith("*"));
        assertTrue(EnchantStatLore.effectOnlyCombined("fortune", 2048, cfg).endsWith("*"));
        assertTrue(EnchantStatLore.effectOnlyCombined("efficiency", 2048, cfg).endsWith("*"));
        assertTrue(EnchantStatLore.effectOnlyCombined("frost_walker", 2048, cfg).endsWith("*"));
        assertTrue(EnchantStatLore.effectOnlyCombined("soul_speed", 2048, cfg).endsWith("*"));
        assertTrue(EnchantStatLore.effectOnlyCombined("depth_strider", 2048, cfg).endsWith("*"));
        assertTrue(EnchantStatLore.effectOnlyCombined("swift_sneak", 2048, cfg).endsWith("*"));
        assertTrue(EnchantStatLore.effectOnlyCombined("lunge", 2048, cfg).endsWith("*"));
        assertEquals("−100.00カット*", EnchantStatLore.effectOnlyCombined("protection", 1000, cfg));
        assertEquals("炎−100.00/燃焼−500t*", EnchantStatLore.effectOnlyCombined("fire_protection", 1000, cfg));
        assertEquals("爆−100.00/KB−500.00*", EnchantStatLore.effectOnlyCombined("blast_protection", 1000, cfg));
        assertEquals("射−100.00*", EnchantStatLore.effectOnlyCombined("projectile_protection", 1000, cfg));
        assertEquals("落−100.00*", EnchantStatLore.effectOnlyCombined("feather_falling", 1000, cfg));

        assertEquals(EnchantBridgeContract.LORE_INSERTION_BRIDGE, EnchantStatLore.footerHint(null).insertion());
    }

    @Test
    void loadoutCatalogModesSumLabelsThornsAndMissingEnchantsAreAccurate() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.thorns", 2048);
        yaml.set("soft-caps.enchants.sharpness", 2048);
        yaml.set("soft-caps.enchants.unbreaking", 2048);
        yaml.set("soft-caps.enchants.mending", 2048);
        yaml.set("soft-caps.enchants.binding_curse", 2048);
        yaml.set("soft-caps.enchants.vanishing_curse", 2048);
        yaml.set("protection-flat-cap", 50.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        assertEquals("TOTAL_GEAR_SUM", EnchantLoadoutCatalog.modeNameFor("depth_strider"));
        assertEquals("TOTAL_GEAR_SUM", EnchantLoadoutCatalog.modeNameFor("swift_sneak"));
        assertEquals("TOTAL_GEAR_SUM", EnchantLoadoutCatalog.modeNameFor("respiration"));
        assertEquals("THORNS_GEAR", EnchantLoadoutCatalog.modeNameFor("thorns"));
        assertEquals("EQUIP_MAX", EnchantLoadoutCatalog.modeNameFor("unbreaking"));
        assertEquals("EQUIP_MAX", EnchantLoadoutCatalog.modeNameFor("mending"));
        assertEquals("EQUIP_MAX", EnchantLoadoutCatalog.modeNameFor("binding_curse"));
        assertEquals("INVENTORY_MAX", EnchantLoadoutCatalog.modeNameFor("vanishing_curse"));
        assertEquals(10, EnchantSoftCaps.DEFAULT_SOFT_CAP);

        assertEquals("発動60%/反射500%", EnchantLoadoutCatalog.thornsEffect(2048, 3, cfg));
        assertEquals("発動100%/反射500%*", EnchantLoadoutCatalog.thornsEffect(4096, 6, cfg));

        LinkedHashMap<String, Integer> levels = new LinkedHashMap<>();
        levels.put("fire_protection", 200);
        levels.put("sharpness", 4096);
        levels.put("depth_strider", 2048);
        levels.put("unbreaking", 2048);
        levels.put("mending", 2048);
        levels.put("binding_curse", 2048);
        levels.put("vanishing_curse", 2048);
        List<String> lines = EnchantLoadoutCatalog.toLines(EnchantLoadoutCatalog.rowsFromLevels(levels, cfg));
        assertTrue(lines.stream().anyMatch(s -> s.contains("火炎耐性  合計Lv200  炎−50.00/燃焼−100t*")), lines.toString());
        assertTrue(lines.stream().anyMatch(s -> s.equals("ダメージ増加  合計Lv4096  +2048.5ダメ")), lines.toString());
        assertTrue(lines.stream().anyMatch(s -> s.contains("水中歩行  合計Lv2048")), lines.toString());
        assertTrue(lines.stream().anyMatch(s -> s.equals("耐久力  Lv2048  耐久×2049")), lines.toString());
        assertTrue(lines.stream().anyMatch(s -> s.equals("修繕  Lv2048  修繕+12288/XP")), lines.toString());
        assertTrue(lines.stream().anyMatch(s -> s.equals("束縛の呪い  Lv2048  束縛1024死")), lines.toString());
        assertTrue(lines.stream().anyMatch(s -> s.equals("消滅の呪い  Lv2048  消滅Wipe100%")), lines.toString());
    }

    @Test
    void placedSnapshotsSaveAtomicallyWithoutLeftoverTmpAndReloadCleanly(@TempDir Path tempDir)
            throws Exception {
        Path target = tempDir.resolve("placed-enchant-snapshots.yml");
        Path tmp = tempDir.resolve("placed-enchant-snapshots.yml.tmp");

        Map<String, String> v1 = Map.of("world:1:64:2", "AQIDBA==");
        PlacedEnchantSnapshotListener.saveSnapshotAtomic(target, v1);
        assertTrue(Files.exists(target));
        assertFalse(Files.exists(tmp), "Atomic save must not leave .tmp file behind");
        YamlConfiguration loadedV1 = YamlConfiguration.loadConfiguration(target.toFile());
        assertEquals("AQIDBA==", loadedV1.getString("world:1:64:2"));

        Map<String, String> v2 = Map.of("world:9:70:-3", "BQYHCA==");
        PlacedEnchantSnapshotListener.saveSnapshotAtomic(target, v2);
        assertFalse(Files.exists(tmp));
        YamlConfiguration loadedV2 = YamlConfiguration.loadConfiguration(target.toFile());
        assertNull(loadedV2.getString("world:1:64:2"));
        assertEquals("BQYHCA==", loadedV2.getString("world:9:70:-3"));
    }

    @Test
    void lastPlayerDamagerTtlSweepAndLifecycleMethodsExist() throws Exception {
        UUID oldVictim = UUID.randomUUID();
        UUID freshVictim = UUID.randomUUID();
        UUID attacker = UUID.randomUUID();
        long t0 = 1_000_000L;
        LastPlayerDamager.remember(oldVictim, attacker, t0);
        LastPlayerDamager.remember(freshVictim, attacker, t0 + LastPlayerDamager.EXPIRY_MS);
        assertEquals(2, LastPlayerDamager.size());

        int pruned = LastPlayerDamager.sweepExpired(t0 + LastPlayerDamager.EXPIRY_MS + 1L);
        assertEquals(1, pruned);
        assertEquals(1, LastPlayerDamager.size());
        LastPlayerDamager.clear();
        assertEquals(0, LastPlayerDamager.size());
        assertFalse(ConsumedEnchantStore.hasAny(null));

        EventHandler removeHandler =
                DroppedEnchantItemListener.class
                        .getDeclaredMethod("onEntityRemove", EntityRemoveEvent.class)
                        .getAnnotation(EventHandler.class);
        assertNotNull(removeHandler);

        EventHandler loadHandler =
                DroppedEnchantItemListener.class
                        .getDeclaredMethod("onEntitiesLoad", EntitiesLoadEvent.class)
                        .getAnnotation(EventHandler.class);
        assertNotNull(loadHandler);

        for (Class<?> listener :
                List.of(
                        DroppedEnchantItemListener.class,
                        PlacedEnchantSnapshotListener.class,
                        MovementEnchantListener.class,
                        ToolEnchantListener.class,
                        RangedEnchantListener.class,
                        TridentEnchantBridgeListener.class,
                        PiercingReachListener.class)) {
            assertNotNull(listener.getDeclaredMethod("stop"), listener.getSimpleName() + "#stop");
        }
        assertNotNull(ConsumedEnchantStore.class.getDeclaredMethod("clearCache"));
        assertNotNull(ConsumedEnchantStore.class.getDeclaredMethod("hasAny", Player.class));
    }

    @Test
    void vanishingCurseListenerIntegratesWithBagCurseSpi() {
        UUID bagInInv = UUID.randomUUID();
        UUID vanishedBagShell = UUID.randomUUID();
        UUID survivingBagShell = UUID.randomUUID();

        Map<NamespacedKey, Object> bagPdcStore = new LinkedHashMap<>();
        bagPdcStore.put(
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE, EnchantBridgeContract.BAG_INSTANCE_KEY),
                bagInInv.toString());
        ItemMeta bagMeta = fakeMeta(bagPdcStore);
        assertEquals(bagInInv, VanishingCurseListener.extractBagId(bagMeta));

        Map<NamespacedKey, Object> badPdcStore = new LinkedHashMap<>();
        badPdcStore.put(
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE, EnchantBridgeContract.BAG_INSTANCE_KEY),
                "not-a-uuid");
        assertNull(VanishingCurseListener.extractBagId(fakeMeta(badPdcStore)));
        assertNull(VanishingCurseListener.extractBagId((ItemMeta) null));

        List<UUID> deleted = new ArrayList<>();
        List<UUID> stripped = new ArrayList<>();
        BagCurseSpi spi =
                new BagCurseSpi() {
                    @Override
                    public int maxVanishingLevelInBag(UUID bagId) {
                        return bagInInv.equals(bagId) ? 2048 : 0;
                    }

                    @Override
                    public boolean bagHasVanishingContents(UUID bagId) {
                        return bagInInv.equals(bagId) || survivingBagShell.equals(bagId);
                    }

                    @Override
                    public int stripVanishingItemsInBag(UUID bagId) {
                        stripped.add(bagId);
                        return 1;
                    }

                    @Override
                    public boolean deleteBagInstance(UUID bagId) {
                        deleted.add(bagId);
                        return true;
                    }
                };

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.vanishing_curse", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        int maxSoft =
                VanishingCurseListener.maxBagVanishingSoft(
                        List.of(survivingBagShell, bagInInv), 2048, spi);
        assertEquals(2048, maxSoft);
        assertEquals(1.0, cfg.vanishingInventoryWipeChance(maxSoft), 1e-9);

        // Full wipe deletes all carried bags exactly once.
        VanishingCurseListener.deleteWipedBags(
                List.of(bagInInv, survivingBagShell, bagInInv), spi);
        assertEquals(List.of(bagInInv, survivingBagShell), deleted);

        // Non-wipe deletes vanished bag shells and strips surviving bag shells.
        deleted.clear();
        stripped.clear();
        VanishingCurseListener.reconcileBagsNoWipe(
                List.of(vanishedBagShell),
                List.of(vanishedBagShell, survivingBagShell),
                spi);
        assertEquals(List.of(vanishedBagShell), deleted);
        assertEquals(List.of(survivingBagShell), stripped);
    }

    @Test
    void vanishingScanIncludesItemsToKeepBagAndInventoryPickupPreservesStackedMarkers() {
        UUID bagInKeepOnly = UUID.randomUUID();
        BagCurseSpi spi =
                new BagCurseSpi() {
                    @Override
                    public int maxVanishingLevelInBag(UUID bagId) {
                        return bagInKeepOnly.equals(bagId) ? 2048 : 0;
                    }

                    @Override
                    public boolean bagHasVanishingContents(UUID bagId) {
                        return bagInKeepOnly.equals(bagId);
                    }

                    @Override
                    public int stripVanishingItemsInBag(UUID bagId) {
                        return 0;
                    }

                    @Override
                    public boolean deleteBagInstance(UUID bagId) {
                        return true;
                    }
                };

        Map<NamespacedKey, Object> keepBagPdc = new LinkedHashMap<>();
        keepBagPdc.put(
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE, EnchantBridgeContract.BAG_INSTANCE_KEY),
                bagInKeepOnly.toString());
        ItemMeta keepBagMeta = fakeMeta(keepBagPdc);

        // Bag present ONLY in itemsToKeep (moved from 2x2 grid/cursor by BindingCurseListener)
        // must still contribute Lv2048 to maxVanishingSoft and trigger the 100% wipe roll.
        int maxFromKeep =
                VanishingCurseListener.maxVanishingSoftEntries(
                        List.of(),
                        List.of(),
                        List.of(keepBagMeta),
                        meta -> {
                            UUID id = VanishingCurseListener.extractBagId(meta);
                            return id == null
                                    ? 0
                                    : EnchantHands.soft(spi.maxVanishingLevelInBag(id), 2048);
                        });
        assertEquals(2048, maxFromKeep);
        assertEquals(
                1.0,
                new EnchantBridgeConfig(new YamlConfiguration())
                        .vanishingInventoryWipeChance(maxFromKeep),
                1e-9);
        assertTrue(
                java.util.Arrays.stream(VanishingCurseListener.class.getDeclaredMethods())
                        .anyMatch(
                                m ->
                                        "maxVanishingSoft".equals(m.getName())
                                                && m.getParameterCount() == 5));

        // Hopper / inventory pickup keeps BridgeDropMarker when stack amount > 1 (partial absorption)
        // and clears only when final single-item stack (amount <= 1) is absorbed.
        assertTrue(DroppedEnchantItemListener.shouldKeepMarkerAfterInventoryPickup(64));
        assertTrue(DroppedEnchantItemListener.shouldKeepMarkerAfterInventoryPickup(2));
        assertFalse(DroppedEnchantItemListener.shouldKeepMarkerAfterInventoryPickup(1));
        assertFalse(DroppedEnchantItemListener.shouldKeepMarkerAfterInventoryPickup(0));
    }

    private static ItemMeta fakeMeta(Map<NamespacedKey, Object> pdcStore) {
        PersistentDataContainer pdc = fakePdc(pdcStore);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                "getPersistentDataContainer".equals(method.getName()) ? pdc : null);
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                return store.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
