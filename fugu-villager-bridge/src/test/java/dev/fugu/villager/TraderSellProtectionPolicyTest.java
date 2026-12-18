package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/** B-238 §7.1: shared EquipmentProtectionPolicy integration in the sell appraisal guards. */
class TraderSellProtectionPolicyTest {

    @Test
    void equipmentIdentityKeysAreProtected() {
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugu:trader_equipment", "EQ:fugu-lounge:billiards"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugu_lounge:place_item", "billiards"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugumarket:board_item_size", "2x2"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugu_cooking:utensil_id", "stone_oven"), true));
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugucombat:dummy_origin_id", "order:abc"), true));
    }

    @Test
    void malformedEquipmentPdcFailsClosed() {
        // Alchemy cauldron stored as STRING (wrong type) must still protect.
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugu_potions:alchemy_cauldron", "not-a-byte"), true));
        // Undefined lounge place value is malformed equipment -> protected.
        assertTrue(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugu_lounge:place_item", "not_a_real_table"), true));
    }

    @Test
    void ordinaryPdcIsNotEquipmentProtected() {
        assertFalse(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugu:enchant_true_level", 1500), true));
        assertFalse(
                TraderEnchantments.hasBlockedCustomPdc(
                        pdcWith("fugu:gacha_prize", (byte) 1), true));
    }

    @Test
    void slotFingerprintsJsonRoundTrips() {
        Map<Integer, String> fingerprints = Map.of(3, "a".repeat(64), 17, "b".repeat(64));
        String json = TraderSellService.slotFingerprintsJson(fingerprints);
        assertEquals(fingerprints, TraderSellService.parseSlotFingerprintsJson(json));
    }

    private static PersistentDataContainerView pdcWith(String key, Object value) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(NamespacedKey.fromString(key), value);
        return pdcFromMap(store);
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
