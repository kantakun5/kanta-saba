package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class TraderEnchantmentsTest {
    @Test
    void gachaPrizePdcDetectedAndReceivesZeroEnchantBonus() {
        assertFalse(TraderEnchantments.isGachaPrize((ItemStack) null));
        assertFalse(TraderEnchantments.isGachaPrize((PersistentDataContainerView) null));
        assertFalse(TraderEnchantments.isGachaPrize(pdcWith("fugu:enchant_true_level")));
        assertTrue(TraderEnchantments.isGachaPrize(pdcWith("fugu:gacha_prize")));

        Map<String, Integer> base = Map.of("sharpness", 5, "unbreaking", 3);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 1500);
        pdcMap.put(TraderEnchantments.TRUE_LEVEL, 1500);
        pdcMap.put(TraderEnchantments.TRUE_KEY, "minecraft:sharpness");

        int[] levels = TraderEnchantments.extractLevels(base, pdcFromMap(pdcMap));
        assertEquals(0, levels.length);
        assertEquals(0L, TraderBuybackMath.enchantBonusMinor(levels, 45, 2000, 2));
    }

    @Test
    void perEnchantTrueKeysAndLegacyKeyBothExtracted() {
        Map<String, Integer> base = new LinkedHashMap<>();
        base.put("sharpness", 5);
        base.put("efficiency", 5);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 1500);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_efficiency"), 800);
        pdcMap.put(TraderEnchantments.TRUE_LEVEL, 600);
        pdcMap.put(TraderEnchantments.TRUE_KEY, "minecraft:unbreaking");

        int[] levels = TraderEnchantments.extractLevels(base, pdcFromMap(pdcMap));
        Arrays.sort(levels);
        assertArrayEquals(new int[] {600, 800, 1500}, levels);
    }

    @Test
    void perEnchantTrueKeyTakesMaxOverVanillaLevel() {
        Map<String, Integer> base = Map.of("sharpness", 5);
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 300);

        int[] levels = TraderEnchantments.extractLevels(base, pdcFromMap(pdcMap));
        assertArrayEquals(new int[] {300}, levels);
    }

    @Test
    void directPdcBlockCatchesPotionsSkillsDummiesTicketsAndDisabledBags() {
        assertFalse(TraderEnchantments.hasBlockedCustomPdc((ItemStack) null, true));
        assertFalse(TraderEnchantments.hasBlockedCustomPdc((PersistentDataContainerView) null, true));
        assertFalse(TraderEnchantments.hasBlockedCustomPdc(pdcWith(), true));
        assertFalse(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu:gacha_prize"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugupotions:kind"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugucombat:skill_id"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugucombat:training_dummy_item"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu:gacha_ticket_rarity"), true));
        assertFalse(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu:bag_instance"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu:bag_instance"), false));
    }

    @Test
    void mismatchedPdcTypesAreSafelyIgnoredWithoutThrowing() {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), "not-an-int");
        pdcMap.put(TraderEnchantments.TRUE_LEVEL, "bad-int");
        pdcMap.put(TraderEnchantments.TRUE_KEY, 42);

        int[] levels = TraderEnchantments.extractLevels(Map.of("sharpness", 5), pdcFromMap(pdcMap));
        assertArrayEquals(new int[] {5}, levels);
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
