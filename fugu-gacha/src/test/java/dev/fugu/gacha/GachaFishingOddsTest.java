package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class GachaFishingOddsTest {
    @Test
    void baseGateIsOneInFifty() {
        assertEquals(0.02, GachaFishingOdds.ticketChance(0), 1e-12);
        assertEquals(GachaFishingOdds.BASE_CHANCE, GachaFishingOdds.ticketChance(0), 1e-12);
    }

    @Test
    void gateIsTenTimesBaseAtLuck2048() {
        assertEquals(
                GachaFishingOdds.BASE_CHANCE * GachaFishingOdds.GATE_MULTIPLIER_AT_MAX,
                GachaFishingOdds.ticketChance(GachaFishingOdds.LUCK_CAP),
                1e-12);
        assertEquals(0.20, GachaFishingOdds.ticketChance(2048), 1e-12);
    }

    @Test
    void luckScalesGateMonotonicallyTowardTenX() {
        double low = GachaFishingOdds.ticketChance(0);
        double mid = GachaFishingOdds.ticketChance(1024);
        double high = GachaFishingOdds.ticketChance(2048);
        assertTrue(low < mid);
        assertTrue(mid < high);
        assertEquals(0.02, low, 1e-12);
        assertEquals(0.11, mid, 1e-12); // 1 + 9*0.5 = 5.5× → 0.11
        assertEquals(0.20, high, 1e-12);
    }

    @Test
    void luckAboveCapDoesNotIncreaseFurther() {
        assertEquals(
                GachaFishingOdds.ticketChance(2048),
                GachaFishingOdds.ticketChance(99999),
                1e-12);
    }

    @Test
    void rarityAbsoluteChanceIsGateTimesWeightShare() {
        double normalDirt = GachaFishingOdds.rarityAbsoluteChance(
                2048, false, GachaTicketItems.Rarity.DIRT);
        assertEquals(0.11265, normalDirt, 0.00001);
        assertEquals(
                0.20 * GachaChestListener.chance(GachaTicketItems.Rarity.DIRT, false)
                        / GachaFishingOdds.weightSum(false),
                normalDirt,
                1e-12);

        double endDirt = GachaFishingOdds.rarityAbsoluteChance(
                2048, true, GachaTicketItems.Rarity.DIRT);
        assertEquals(0.11668, endDirt, 0.00001);
    }

    @Test
    void allRarityChancesAddUpToTheGate() {
        for (boolean endLike : new boolean[] {false, true}) {
            double sum = 0.0;
            for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
                if (rarity.chestLoot()) {
                    sum += GachaFishingOdds.rarityAbsoluteChance(1024, endLike, rarity);
                }
            }
            assertEquals(GachaFishingOdds.ticketChance(1024), sum, 1e-12);
        }
    }

    @Test
    void combineLuckIsAdditiveAndClampedWithConsumed() {
        assertEquals(92, GachaFishingOdds.combineLuck(46, 46, 0));
        assertEquals(2048, GachaFishingOdds.combineLuck(1500, 1500, 0));
        assertEquals(600, GachaFishingOdds.combineLuck(100, 200, 300));
        assertEquals(2048, GachaFishingOdds.combineLuck(1000, 600, 600));
        assertEquals(10, GachaFishingOdds.combineLuck(-5, 10, -2));
        assertEquals(
                2048,
                GachaFishingOdds.combineLuck(
                        Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Test
    void consumedLuckReadsPlayerPdcWithTypeSafety() {
        assertEquals(0, GachaFishingOdds.consumedLuck(null));
        Map<NamespacedKey, Object> valid = new LinkedHashMap<>();
        valid.put(GachaFishingOdds.CONSUMED_LOTS_KEY, 350);
        assertEquals(350, GachaFishingOdds.consumedLuck(fakePdc(valid)));

        Map<NamespacedKey, Object> corrupt = new LinkedHashMap<>();
        corrupt.put(GachaFishingOdds.CONSUMED_LOTS_KEY, "not-an-int");
        assertEquals(0, GachaFishingOdds.consumedLuck(fakePdc(corrupt)));
    }

    @Test
    void trueLevelPrefersPerEnchantFallsBackToLegacyAndGuardsCorruptTypes() {
        Map<NamespacedKey, Object> both = new LinkedHashMap<>();
        both.put(GachaFishingOdds.PER_ENCHANT_LOTS_KEY, 2048);
        both.put(GachaFishingOdds.TRUE_KEY, "minecraft:luck_of_the_sea");
        both.put(GachaFishingOdds.TRUE_LEVEL, 500);
        assertEquals(2048, GachaFishingOdds.trueLevel(fakePdc(both), "minecraft:luck_of_the_sea"));

        Map<NamespacedKey, Object> legacyOnly = new LinkedHashMap<>();
        legacyOnly.put(GachaFishingOdds.TRUE_KEY, "luck_of_the_sea");
        legacyOnly.put(GachaFishingOdds.TRUE_LEVEL, 1200);
        assertEquals(
                1200, GachaFishingOdds.trueLevel(fakePdc(legacyOnly), "minecraft:luck_of_the_sea"));

        Map<NamespacedKey, Object> otherEnchant = new LinkedHashMap<>();
        otherEnchant.put(GachaFishingOdds.TRUE_KEY, "minecraft:lure");
        otherEnchant.put(GachaFishingOdds.TRUE_LEVEL, 1200);
        assertEquals(
                0, GachaFishingOdds.trueLevel(fakePdc(otherEnchant), "minecraft:luck_of_the_sea"));

        Map<NamespacedKey, Object> corruptPerWithValidLegacy = new LinkedHashMap<>();
        corruptPerWithValidLegacy.put(GachaFishingOdds.PER_ENCHANT_LOTS_KEY, "bad-string");
        corruptPerWithValidLegacy.put(GachaFishingOdds.TRUE_KEY, "minecraft:luck_of_the_sea");
        corruptPerWithValidLegacy.put(GachaFishingOdds.TRUE_LEVEL, 777);
        assertEquals(
                777,
                GachaFishingOdds.trueLevel(
                        fakePdc(corruptPerWithValidLegacy), "minecraft:luck_of_the_sea"));

        Map<NamespacedKey, Object> corruptLegacy = new LinkedHashMap<>();
        corruptLegacy.put(GachaFishingOdds.TRUE_KEY, 123);
        corruptLegacy.put(GachaFishingOdds.TRUE_LEVEL, "bad-int");
        assertEquals(0, GachaFishingOdds.trueLevel(fakePdc(corruptLegacy), "minecraft:luck_of_the_sea"));
    }

    @Test
    void resolveAppliedLevelMaxesWithVanillaIgnoresDisenchantedAndExcludesBooks() {
        Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        pdc.put(GachaFishingOdds.PER_ENCHANT_LOTS_KEY, 2048);
        ItemMeta rodMeta = fakeMeta(ItemMeta.class, pdc);

        assertEquals(
                2048,
                GachaFishingOdds.resolveAppliedLevel(
                        Material.FISHING_ROD, rodMeta, true, 255, "minecraft:luck_of_the_sea"));

        Map<NamespacedKey, Object> smallTruePdc = new LinkedHashMap<>();
        smallTruePdc.put(GachaFishingOdds.PER_ENCHANT_LOTS_KEY, 3);
        assertEquals(
                10,
                GachaFishingOdds.resolveAppliedLevel(
                        Material.FISHING_ROD,
                        fakeMeta(ItemMeta.class, smallTruePdc),
                        true,
                        10,
                        "minecraft:luck_of_the_sea"));

        // Disenchanted rod with stale PDC must return 0.
        assertEquals(
                0,
                GachaFishingOdds.resolveAppliedLevel(
                        Material.FISHING_ROD, rodMeta, false, 0, "minecraft:luck_of_the_sea"));

        // Unapplied ENCHANTED_BOOK or EnchantmentStorageMeta must return 0.
        assertEquals(
                0,
                GachaFishingOdds.resolveAppliedLevel(
                        Material.ENCHANTED_BOOK, rodMeta, true, 255, "minecraft:luck_of_the_sea"));
        ItemMeta storageMeta = fakeMeta(EnchantmentStorageMeta.class, pdc);
        assertEquals(
                0,
                GachaFishingOdds.resolveAppliedLevel(
                        Material.FISHING_ROD, storageMeta, true, 255, "minecraft:luck_of_the_sea"));

        // AIR / CAVE_AIR / VOID_AIR / null material must return 0 without calling Material.isAir().
        assertEquals(
                0,
                GachaFishingOdds.resolveAppliedLevel(
                        Material.AIR, rodMeta, true, 255, "minecraft:luck_of_the_sea"));
        assertEquals(
                0,
                GachaFishingOdds.resolveAppliedLevel(
                        Material.CAVE_AIR, rodMeta, true, 255, "minecraft:luck_of_the_sea"));
        assertEquals(
                0,
                GachaFishingOdds.resolveAppliedLevel(
                        Material.VOID_AIR, rodMeta, true, 255, "minecraft:luck_of_the_sea"));
        assertEquals(
                0,
                GachaFishingOdds.resolveAppliedLevel(
                        null, rodMeta, true, 255, "minecraft:luck_of_the_sea"));
    }

    private static <T extends ItemMeta> T fakeMeta(Class<T> type, Map<NamespacedKey, Object> store) {
        PersistentDataContainer pdc = fakePdc(store);
        return type.cast(
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            if ("getPersistentDataContainer".equals(method.getName())) {
                                return pdc;
                            }
                            return null;
                        }));
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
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
