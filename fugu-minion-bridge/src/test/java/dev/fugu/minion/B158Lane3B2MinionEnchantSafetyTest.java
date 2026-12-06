package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class B158Lane3B2MinionEnchantSafetyTest {
    @Test
    void raidNamespacePdcKeysAreAllProtected() {
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_raid:raid_loot")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_raid:raid_run_id")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_raid:sealed_skill_tier")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_raid:raid_key_tier")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_raid:artifact_id")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_raid:artifact_value_minor")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_raid:artifact_tier")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_raid:future_key", "val")));
        assertTrue(MinionStackRules.skip(null));
    }

    @Test
    void airStacksAreHandledSafelyOffline() {
        for (Material air : new Material[] {Material.AIR, Material.CAVE_AIR, Material.VOID_AIR, null}) {
            ItemStack airStack = airStack(air);
            assertTrue(MinionStackRules.skip(airStack));
            assertFalse(MinionStackRules.isGachaPrizeItem(airStack));
            assertFalse(MinionStackRules.isTraderBought(airStack));
            assertEquals(0, MinionStackRules.enchantLevelList(airStack).length);
            assertEquals(0, MinionStackRules.enchantLevels(airStack));
        }
    }

    @Test
    void bindingAndVanishingCursesAreBlockedAcrossBaseTrueAndLegacyPdc() {
        assertTrue(MinionStackRules.hasCurse(Map.of("binding_curse", 1), null));
        assertTrue(MinionStackRules.hasCurse(Map.of("minecraft:vanishing_curse", 1), null));
        assertFalse(MinionStackRules.hasCurse(Map.of("binding_curse", 0, "sharpness", 5), null));
        assertFalse(MinionStackRules.hasCurse(Map.of("sharpness", 2048), null));

        PersistentDataContainerView pdcBinding =
                pdcOf("fugu:enchant_true_binding_curse", 1);
        PersistentDataContainerView pdcVanishing =
                pdcOf("fugu:enchant_true_vanishing_curse", 2048);
        assertTrue(MinionStackRules.hasCurse(Map.of(), pdcBinding));
        assertTrue(MinionStackRules.hasCurse(Map.of(), pdcVanishing));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcBinding));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcVanishing));

        Map<NamespacedKey, Object> legacyCurse = new LinkedHashMap<>();
        legacyCurse.put(MinionStackRules.TRUE_KEY, "minecraft:binding_curse");
        legacyCurse.put(MinionStackRules.TRUE_LEVEL, 1);
        PersistentDataContainerView legacyPdc = pdcFromMap(legacyCurse);
        assertTrue(MinionStackRules.hasCurse(Map.of(), legacyPdc));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(legacyPdc));
    }

    @Test
    void cursesAreExcludedFromPositiveEnchantBonus() {
        Map<String, Integer> base = new LinkedHashMap<>();
        base.put("sharpness", 255);
        base.put("binding_curse", 1);
        base.put("vanishing_curse", 2048);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 2048);
        pdcMap.put(MinionStackRules.TRUE_KEY, "minecraft:binding_curse");
        pdcMap.put(MinionStackRules.TRUE_LEVEL, 999);

        int[] levels = MinionStackRules.extractLevels(base, pdcFromMap(pdcMap));
        assertArrayEquals(new int[] {2048}, levels);

        int[] curseOnly =
                MinionStackRules.extractLevels(
                        Map.of("binding_curse", 1), pdcOf("fugu:enchant_true_vanishing_curse", 5));
        assertEquals(0, curseOnly.length);
    }

    @Test
    void traderBoughtGetsZeroEnchantBonusIdenticalToGachaPrize() {
        assertFalse(MinionStackRules.isTraderBought(null));
        assertFalse(MinionStackRules.isGachaPrizeItem(null));
        assertFalse(MinionStackRules.isTraderBoughtPdc(null));
        assertTrue(MinionStackRules.isTraderBoughtPdc(pdcWith("fugu:trader_bought")));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:trader_bought")));

        Map<String, Integer> base = Map.of("sharpness", 5, "efficiency", 5);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(MinionStackRules.TRADER_BOUGHT, (byte) 1);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(MinionStackRules.TRUE_LEVEL, 1024);
        pdcMap.put(MinionStackRules.TRUE_KEY, "minecraft:efficiency");

        int[] extracted = MinionStackRules.extractLevels(base, pdcFromMap(pdcMap));
        assertEquals(0, extracted.length);

        MinionPriceMath.ShopRates rates =
                MinionPriceMath.rates(2, 12_000, 8_000, 100L, 45, 2000);
        assertEquals(8_000L, MinionPriceMath.unitSellMinor(rates, 100.0d, new int[] {2048}, true));
        assertEquals(8_000L, MinionPriceMath.unitSellMinor(rates, 100.0d, extracted));
    }

    @Test
    void pdcOnlyEnchantTrueKeysAreReadWithoutBaseEnchants() {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_looting"), 512);

        int[] levels = MinionStackRules.extractLevels(Map.of(), pdcFromMap(pdcMap));
        Arrays.sort(levels);
        assertArrayEquals(new int[] {512, 2048}, levels);
    }

    @Test
    void oracleLogSkipsEnchantInflatedSalesWhileKeepingPlainSales() {
        assertTrue(MinionBatchRunner.shouldRecordTradeLog(0L));
        assertFalse(MinionBatchRunner.shouldRecordTradeLog(1L));
        assertFalse(MinionBatchRunner.shouldRecordTradeLog(4_500L));

        MinionSellPlanner.Plan plan =
                new MinionSellPlanner.Plan(
                        List.of(
                                new MinionSellPlanner.Take(
                                        "chest|0", "minecraft:diamond", 10, 80_000L),
                                new MinionSellPlanner.Take(
                                        "chest|1", "minecraft:diamond_sword", 1, 208_000L),
                                new MinionSellPlanner.Take(
                                        "chest|2", "minecraft:iron_sword", 1, 4_000L)),
                        292_000L);
        Map<String, Long> bonuses =
                Map.of(
                        "chest|0", 0L,
                        "chest|1", 200_000L,
                        "chest|2", 0L);

        List<SellJournal.Sale> recorded = MinionBatchRunner.filterOracleEligibleSales(plan, bonuses);
        assertEquals(2, recorded.size());
        assertEquals("minecraft:diamond", recorded.get(0).targetId());
        assertEquals("minecraft:iron_sword", recorded.get(1).targetId());
    }

    private static ItemStack airStack(Material material) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean hasItemMeta() {
                return false;
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }

    private static PersistentDataContainerView pdcWith(String... keys) {
        Map<NamespacedKey, Object> map = new LinkedHashMap<>();
        for (String key : keys) {
            NamespacedKey nk = NamespacedKey.fromString(key);
            if (nk != null) {
                map.put(nk, (byte) 1);
            }
        }
        return pdcFromMap(map);
    }

    private static PersistentDataContainerView pdcOf(String key, Object value) {
        Map<NamespacedKey, Object> map = new LinkedHashMap<>();
        NamespacedKey nk = NamespacedKey.fromString(key);
        if (nk != null) {
            map.put(nk, value);
        }
        return pdcFromMap(map);
    }

    private static PersistentDataContainerView pdcFromMap(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                NamespacedKey key = (NamespacedKey) args[0];
                                Object val = store.get(key);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException(
                                            "Type mismatch for " + args[0]);
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            throw new UnsupportedOperationException(name);
                        });
    }
}
