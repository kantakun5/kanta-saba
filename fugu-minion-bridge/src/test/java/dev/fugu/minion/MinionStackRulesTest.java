package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class MinionStackRulesTest {
    @Test
    void skipProtectsCustomItemsRegardlessOfPdcTypeAndAllowsPlainOrGachaPrizePdc() {
        assertTrue(MinionStackRules.skip(null));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(null));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWith()));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:gacha_prize")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:bag_instance")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:gacha_ticket_rarity")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugupotions:kind")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucrafting:affix_body")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucrafting:affix_rarity")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucombat:skill_id")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucombat:training_dummy_item")));

        // Type changes on protected keys must NOT bypass protection
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu:bag_instance", 42)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu:gacha_ticket_rarity", 99)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugupotions:kind", (byte) 7)));
    }

    @Test
    void cookingPdcNamespaceIsProtectedRegardlessOfKeyOrValueType() {
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:dish_id", "fried_rice")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:utensil_id", "iron_skillet")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:seasoning_id", "salt")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:ingredient_id", "rice")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:seed_id", "tomato_seed")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:feast_table", 1)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:visual_id", (byte) 1)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_cooking:dish_id")));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking_other:dish_id", "x")));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWithNullKeys()));
    }

    @Test
    void bossLifePdcNamespaceIsProtectedRegardlessOfKeyOrValueType() {
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
        String ns = BossResidueCatalog.PDC_NAMESPACE + ":";
        assertTrue(MinionStackRules.hasProtectedCustomPdc(
                pdcOf(ns + BossResidueCatalog.PDC_RESIDUE_ID, "nikillum_blade_residue")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(
                pdcOf(ns + BossResidueCatalog.PDC_REFINED_ID, "nikillum_refined")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(
                pdcOf(ns + BossResidueCatalog.PDC_BOSS_ONLY, (byte) 1)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(
                pdcOf(ns + BossResidueCatalog.PDC_BOSS_ID, "nikillum")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(
                pdcOf(ns + BossResidueCatalog.PDC_TIER, 2)));
        // Namespace-unit rule: future processed items (Slice 2) in the same namespace are covered.
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_bosslife:future_processed_id", "boss_dish")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_bosslife:residue_id")));
        // Value type changes must NOT bypass protection.
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_bosslife:residue_id", 42)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_bosslife:boss_only", "yes")));
    }

    @Test
    void bossLifeProtectionLeavesExistingProtectionAndPlainItemsUnchanged() {
        // No PDC / unrelated namespaces stay sellable (conventional behaviour).
        assertFalse(MinionStackRules.hasProtectedCustomPdc(null));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWith()));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:gacha_prize")));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_bosslife_other:residue_id", "x")));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu:residue_id", "x")));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWithNullKeys()));
        // Existing protections are unchanged.
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:bag_instance")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:gacha_ticket_rarity")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugupotions:kind", (byte) 7)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:dish_id", "fried_rice")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu_raid:raid_loot")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucombat:skill_id")));
    }

    @Test
    void skipProtectsBossLifeItemViaItemStack() {
        // skip(ItemStack) 経由でも fugu_bosslife PDC 付きアイテムは保護される
        ItemStack bossLife = stackWithMeta(metaWithPdc(
                pdcContainerOf("fugu_bosslife:residue_id", "nikillum_blade_residue")));
        assertTrue(MinionStackRules.skip(bossLife));
        // 対照: メタなし通常品は skip されない
        assertFalse(MinionStackRules.skip(stackWithMeta(null)));
    }

    @Test
    void filledContainerProbeFailureFallsBackToLegacyDetection() {
        // B-251 patrol follow-up: filledContainer now also probes Paper DataComponents
        // (CONTAINER / BUNDLE_CONTENTS), mirroring fugu-trade. Headless,
        // DataComponentTypes cannot initialise (no server RegistryAccess), so these
        // tests pin the mandated fallback: probe failure must not propagate and the
        // legacy BundleMeta result must be preserved. filledContainer is exercised
        // directly because skip()'s meta path touches Keys (AxMinions is compileOnly
        // and absent from the test runtime).
        ItemMeta plainMeta = metaWithPdc(pdcContainerOf("other:key", "x"));

        assertTrue(MinionStackRules.filledContainer(
                stackWithThrowingData(Material.BUNDLE, bundleMeta(true))));
        assertFalse(MinionStackRules.filledContainer(
                stackWithThrowingData(Material.BUNDLE, bundleMeta(false))));
        assertFalse(MinionStackRules.filledContainer(
                stackWithThrowingData(Material.DIAMOND, plainMeta)));
        assertFalse(MinionStackRules.filledContainer(
                stackWithThrowingData(Material.DIAMOND, null)));
        assertFalse(MinionStackRules.filledContainer(null));

        // skip() with no meta goes straight to filledContainer and falls back likewise.
        assertFalse(MinionStackRules.skip(stackWithThrowingData(Material.DIAMOND, null)));
    }

    @Test
    void gachaPrizePdcDropsEnchantBonusToZero() {
        assertTrue(MinionStackRules.isGachaPrize(pdcWith("fugu:gacha_prize")));
        assertTrue(MinionStackRules.isGachaPrize(pdcOf("fugu:gacha_prize", "yes")));
        assertFalse(MinionStackRules.isGachaPrize(pdcWith("fugu:enchant_true_level")));
        assertFalse(MinionStackRules.isGachaPrize(null));
        assertEquals(0, MinionStackRules.enchantLevelList((ItemStack) null).length);
        assertEquals(0, MinionStackRules.enchantLevels((ItemStack) null));

        Map<String, Integer> base = Map.of("sharpness", 255, "efficiency", 255);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(MinionStackRules.GACHA_PRIZE, (byte) 1);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(MinionStackRules.TRUE_LEVEL, 2048);
        pdcMap.put(MinionStackRules.TRUE_KEY, "minecraft:sharpness");

        int[] extracted = MinionStackRules.extractLevels(base, pdcFromMap(pdcMap));
        assertEquals(0, extracted.length);
        assertEquals(0, MinionStackRules.enchantLevels(base, pdcFromMap(pdcMap)));

        MinionPriceMath.ShopRates rates =
                MinionPriceMath.rates(2, 12_000, 8_000, 100L, 45, 2000);
        long baseOnly = MinionPriceMath.unitSellMinor(rates, 100.0d, extracted);
        long enchanted = MinionPriceMath.unitSellMinor(rates, 100.0d, new int[] {2048});
        assertEquals(8_000L, baseOnly);
        assertTrue(enchanted > baseOnly);
    }

    @Test
    void singleAndMultiplePerEnchantTrueKeysOverrideVanilla255() {
        Map<String, Integer> singleBase = Map.of("sharpness", 255);
        int[] single = MinionStackRules.extractLevels(singleBase, pdcOf("fugu:enchant_true_sharpness", 2048));
        assertArrayEquals(new int[] {2048}, single);

        Map<String, Integer> multiBase = new LinkedHashMap<>();
        multiBase.put("sharpness", 255);
        multiBase.put("efficiency", 255);
        multiBase.put("unbreaking", 3);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_efficiency"), 1500);

        int[] multi = MinionStackRules.extractLevels(multiBase, pdcFromMap(pdcMap));
        Arrays.sort(multi);
        assertArrayEquals(new int[] {3, 1500, 2048}, multi);
        assertEquals(3 + 1500 + 2048, MinionStackRules.enchantLevels(multiBase, pdcFromMap(pdcMap)));
    }

    @Test
    void legacyTrueLevelAndKeyFallbackAppliesToMatchingEnchant() {
        Map<String, Integer> base = Map.of("minecraft:sharpness", 255, "unbreaking", 5);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(MinionStackRules.TRUE_LEVEL, 2048);
        pdcMap.put(MinionStackRules.TRUE_KEY, "minecraft:SHARPNESS");

        int[] levels = MinionStackRules.extractLevels(base, pdcFromMap(pdcMap));
        Arrays.sort(levels);
        assertArrayEquals(new int[] {5, 2048}, levels);

        Map<NamespacedKey, Object> barePdc = new LinkedHashMap<>();
        barePdc.put(MinionStackRules.TRUE_LEVEL, 1024);
        barePdc.put(MinionStackRules.TRUE_KEY, "unbreaking");
        int[] bareLevels = MinionStackRules.extractLevels(base, pdcFromMap(barePdc));
        Arrays.sort(bareLevels);
        assertArrayEquals(new int[] {255, 1024}, bareLevels);
    }

    @Test
    void grindstonePromotedPerEnchantKeyWorksWithLegacyRemoved() {
        Map<String, Integer> base = Map.of("sharpness", 255);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);

        int[] levels = MinionStackRules.extractLevels(base, pdcFromMap(pdcMap));
        assertArrayEquals(new int[] {2048}, levels);
        assertEquals(2048, MinionStackRules.enchantLevels(base, pdcFromMap(pdcMap)));
    }

    @Test
    void pdcOnlyTrueEnchantAndLegacyFallbackAreReadViaContract() {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(MinionStackRules.TRUE_LEVEL, 1500);
        pdcMap.put(MinionStackRules.TRUE_KEY, "minecraft:efficiency");
        PersistentDataContainerView pdc = pdcFromMap(pdcMap);

        int[] pdcOnly = MinionStackRules.extractLevels(Map.of(), pdc);
        Arrays.sort(pdcOnly);
        assertArrayEquals(new int[] {1500, 2048}, pdcOnly);
        assertEquals(3548, MinionStackRules.enchantLevels(Map.of(), pdc));

        Map<String, Integer> otherBase = Map.of("unbreaking", 3);
        int[] combined = MinionStackRules.extractLevels(otherBase, pdc);
        Arrays.sort(combined);
        assertArrayEquals(new int[] {3, 1500, 2048}, combined);
    }

    @Test
    void malformedWrongTypePdcDoesNotThrowOrZeroOutValidEnchants() {
        Map<String, Integer> base = new LinkedHashMap<>();
        base.put("sharpness", 255);
        base.put("efficiency", 255);

        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), "not-an-integer");
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_efficiency"), 1500);
        pdcMap.put(MinionStackRules.TRUE_LEVEL, "bad-int");
        pdcMap.put(MinionStackRules.TRUE_KEY, 12345);

        int[] levels = MinionStackRules.extractLevels(base, pdcFromMap(pdcMap));
        Arrays.sort(levels);
        assertArrayEquals(new int[] {255, 1500}, levels);
    }

    @Test
    void trueLevelTakesMaxWithExistingAndClampsSumOverflow() {
        Map<String, Integer> base = Map.of("sharpness", 500, "efficiency", 255);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 200);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_efficiency"), 1500);

        int[] levels = MinionStackRules.extractLevels(base, pdcFromMap(pdcMap));
        Arrays.sort(levels);
        assertArrayEquals(new int[] {500, 1500}, levels);

        Map<String, Integer> huge = Map.of("sharpness", Integer.MAX_VALUE, "efficiency", 10);
        assertEquals(Integer.MAX_VALUE, MinionStackRules.enchantLevels(huge, null));
    }

    @Test
    void equipmentPolicyProtectsAll3dEquipmentMalformedEntriesAndTableB() {
        // Table A: every 3D equipment identity (design §7.1) must skip the sale.
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu:trader_equipment", "EQ:fugu-combat:training_dummy")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_lounge:place_item", "billiards")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_lounge:place_item", "life_game_table")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_fishing:kit_kind", "aquarium")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_fishing:kit_kind", "gyotaku")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugumarket:board_item_size", "4x4")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugumarket:board_item_instrument", "")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_potions:alchemy_cauldron", (byte) 1)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_cooking:utensil_id", "iron_skillet")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugucombat:training_dummy_item", (byte) 1)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugucombat:dummy_origin_id", "order:abc")));

        // Table C: malformed equipment PDC (wrong type / undefined value) fails closed.
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu:trader_equipment", (byte) 1)));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu:trader_equipment", "EQ:unknown")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_potions:alchemy_cauldron", "yes")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_lounge:place_item", "unknown_table")));

        // Table B: pre-existing protected keys at full strength.
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_lounge:claim_op_id", "op-1")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_potions:concentrated", (byte) 1)));

        // Deliberate exclusions stay unprotected (policy parity, no namespace wildcards).
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu_potions:kind", "strength")));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcOf("fugu:gacha_prize", (byte) 1)));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcOf("minecraft:display_name", "x")));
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

    private static BundleMeta bundleMeta(boolean hasItems) {
        PersistentDataContainer emptyPdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "isEmpty" -> true;
                                            case "has" -> false;
                                            case "get" -> null;
                                            case "getKeys" -> Set.of();
                                            default -> throw new UnsupportedOperationException(method.getName());
                                        });
        return (BundleMeta)
                Proxy.newProxyInstance(
                        BundleMeta.class.getClassLoader(),
                        new Class<?>[] {BundleMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> emptyPdc;
                                    case "getEnchants" -> Map.of();
                                    case "hasItems" -> hasItems;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static ItemStack stackWithThrowingData(Material type, ItemMeta meta) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public boolean hasData(DataComponentType componentType) {
                throw new RuntimeException("no craft delegate in test double");
            }

            @Override
            public <T> T getData(DataComponentType.Valued<T> componentType) {
                throw new RuntimeException("no craft delegate in test double");
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }

    // skip(ItemStack) 用: B158Lane3B2MinionEnchantSafetyTest 等と同作法の匿名 ItemStack + Proxy ItemMeta
    private static ItemStack stackWithMeta(ItemMeta meta) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return Material.PAPER;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }

    private static ItemMeta metaWithPdc(PersistentDataContainer pdc) {
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "getEnchants" -> Map.of();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    private static PersistentDataContainer pdcContainerOf(String key, Object value) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(NamespacedKey.fromString(key), value);
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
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

    private static PersistentDataContainerView pdcWithNullKeys() {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "has" -> false;
                                    case "get" -> null;
                                    case "getKeys" -> null;
                                    case "isEmpty" -> true;
                                    default -> throw new UnsupportedOperationException(method.getName());
                                });
    }
}
