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
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu_potions:alchemy_cauldron"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu_potions:alchemy_cauldron"), false));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugucombat:skill_id"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugucombat:training_dummy_item"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu:gacha_ticket_rarity"), true));
        assertFalse(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu:bag_instance"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu:bag_instance"), false));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu_raid:raid_loot"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu_raid:raid_run_id"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugu_raid:sealed_skill_tier"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(pdcWith("fugu_raid:raid_key_tier"), true));
    }

    @Test
    void cookingPdcNamespaceIsBlockedRegardlessOfBagServiceAndZeroesArtifactValue() {
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:dish_id", "fried_rice"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:dish_id", "fried_rice"), false));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:utensil_id", "iron_skillet"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:utensil_id", "iron_skillet"), false));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:seasoning_id", "salt"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:seasoning_id", "salt"), false));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:ingredient_id", "rice"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:ingredient_id", "rice"), false));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:seed_id", "tomato_seed"), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:seed_id", "tomato_seed"), false));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:feast_table", 1), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:feast_table", 1), false));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:visual_id", (byte) 1), true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking:visual_id", (byte) 1), false));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(pdcOf("fugu_cooking:dish_id", "fried_rice")));

        Map<NamespacedKey, Object> mixed = artifactMap("mixed_cooking", 2, 100_000L);
        mixed.put(NamespacedKey.fromString("fugu_cooking:dish_id"), "fried_rice");
        PersistentDataContainerView mixedView = pdcFromMap(mixed);
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(mixedView, true));
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(mixedView, false));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(mixedView));

        assertFalse(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking_other:dish_id", "x"), true));
        assertFalse(TraderEnchantments.hasBlockedCustomPdc(pdcOf("fugu_cooking_other:dish_id", "x"), false));
        assertFalse(TraderEnchantments.hasBlockedCustomPdc(pdcWithNullKeys(), true));
        assertFalse(TraderEnchantments.hasBlockedCustomPdc(pdcWithNullKeys(), false));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(pdcWithNullKeys()));
    }

    @Test
    void raidArtifactAppraisalExtractsValidAndRejectsInvalidOrUnextracted() {
        assertFalse(TraderEnchantments.hasAnyRaidArtifactPdc((ItemStack) null));
        assertFalse(TraderEnchantments.hasAnyRaidArtifactPdc((PersistentDataContainerView) null));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor((ItemStack) null));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor((PersistentDataContainerView) null));

        // Extracted artifacts across tiers 1..4
        assertEquals(
                1_250_000L,
                TraderEnchantments.raidArtifactValueMinor(
                        artifactPdc("ancient_core", 1, 1_250_000L)));
        assertEquals(
                TraderEnchantments.MAX_RAID_ARTIFACT_UNIT_MINOR,
                TraderEnchantments.raidArtifactValueMinor(
                        artifactPdc(
                                "mythic_crown",
                                4,
                                TraderEnchantments.MAX_RAID_ARTIFACT_UNIT_MINOR)));

        // Reject 0, negative, and overflow-unsafe values
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(artifactPdc("bad_zero", 1, 0L)));
        assertEquals(
                0L, TraderEnchantments.raidArtifactValueMinor(artifactPdc("bad_neg", 2, -500L)));
        assertEquals(
                0L,
                TraderEnchantments.raidArtifactValueMinor(
                        artifactPdc("bad_min", 2, Long.MIN_VALUE)));
        assertEquals(
                0L,
                TraderEnchantments.raidArtifactValueMinor(
                        artifactPdc(
                                "bad_over_cap",
                                4,
                                TraderEnchantments.MAX_RAID_ARTIFACT_UNIT_MINOR + 1L)));
        assertEquals(
                0L,
                TraderEnchantments.raidArtifactValueMinor(
                        artifactPdc("bad_max", 4, Long.MAX_VALUE)));

        // Reject invalid tier, blank/missing id, or type mismatch
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(artifactPdc("bad_t0", 0, 1000L)));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(artifactPdc("bad_t5", 5, 1000L)));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(artifactPdc("   ", 2, 1000L)));
        Map<NamespacedKey, Object> wrongType = new LinkedHashMap<>();
        wrongType.put(TraderEnchantments.RAID_ARTIFACT_ID, "bad_type");
        wrongType.put(TraderEnchantments.RAID_ARTIFACT_TIER, 2);
        wrongType.put(TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, "10000");
        assertTrue(TraderEnchantments.hasAnyRaidArtifactPdc(pdcFromMap(wrongType)));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(pdcFromMap(wrongType)));

        // Unextracted raid_loot or raid_run_id must fail-closed even when all artifact keys are present
        Map<NamespacedKey, Object> unextracted = artifactMap("stolen_relic", 3, 5_000_000L);
        unextracted.put(TraderEnchantments.RAID_LOOT, (byte) 1);
        PersistentDataContainerView unextractedView = pdcFromMap(unextracted);
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(unextractedView, true));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(unextractedView));

        Map<NamespacedKey, Object> runTagged = artifactMap("run_tagged_relic", 3, 5_000_000L);
        runTagged.put(TraderEnchantments.RAID_RUN_ID, "run-123");
        PersistentDataContainerView runTaggedView = pdcFromMap(runTagged);
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(runTaggedView, true));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(runTaggedView));

        // Sealed skill & raid key must also fail-closed
        Map<NamespacedKey, Object> sealed = artifactMap("mixed_sealed", 2, 100_000L);
        sealed.put(TraderEnchantments.RAID_SEALED_SKILL_TIER, 3);
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcFromMap(sealed), true));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(pdcFromMap(sealed)));

        Map<NamespacedKey, Object> key = artifactMap("mixed_key", 2, 100_000L);
        key.put(TraderEnchantments.RAID_KEY_TIER, 1);
        assertTrue(TraderEnchantments.hasBlockedCustomPdc(pdcFromMap(key), true));
        assertEquals(0L, TraderEnchantments.raidArtifactValueMinor(pdcFromMap(key)));
    }

    private static PersistentDataContainerView artifactPdc(String id, int tier, long valueMinor) {
        return pdcFromMap(artifactMap(id, tier, valueMinor));
    }

    private static Map<NamespacedKey, Object> artifactMap(String id, int tier, long valueMinor) {
        Map<NamespacedKey, Object> map = new LinkedHashMap<>();
        map.put(TraderEnchantments.RAID_ARTIFACT_ID, id);
        map.put(TraderEnchantments.RAID_ARTIFACT_TIER, tier);
        map.put(TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, valueMinor);
        return map;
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

    private static PersistentDataContainerView pdcOf(String key, Object value) {
        Map<NamespacedKey, Object> map = new LinkedHashMap<>();
        NamespacedKey nk = NamespacedKey.fromString(key);
        if (nk != null) {
            map.put(nk, value);
        }
        return pdcFromMap(map);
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
