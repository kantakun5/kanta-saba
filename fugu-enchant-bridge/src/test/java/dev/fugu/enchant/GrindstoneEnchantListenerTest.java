package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

final class GrindstoneEnchantListenerTest {
    @Test
    void clearsAllTrueLevelKeysWhenNoEnchantsRemain() {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        NamespacedKey sharpness = NamespacedKey.fromString("fugu:enchant_true_sharpness");
        NamespacedKey efficiency = NamespacedKey.fromString("fugu:enchant_true_efficiency");
        NamespacedKey other = NamespacedKey.fromString("fugu:unrelated_tag");
        store.put(EnchantTrueLevels.TRUE_LEVEL, 1000);
        store.put(EnchantTrueLevels.TRUE_KEY, "minecraft:sharpness");
        store.put(sharpness, 1000);
        store.put(efficiency, 500);
        store.put(other, "keep-me");

        PersistentDataContainer pdc = fakePdc(store);
        assertTrue(EnchantTrueLevels.prunePersistentData(pdc, Set.of()));

        assertNull(store.get(EnchantTrueLevels.TRUE_LEVEL));
        assertNull(store.get(EnchantTrueLevels.TRUE_KEY));
        assertNull(store.get(sharpness));
        assertNull(store.get(efficiency));
        assertEquals("keep-me", store.get(other));
    }

    @Test
    void keepsOnlyRemainingCurseKeyAndRemovesLegacyPair() {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        NamespacedKey sharpness = NamespacedKey.fromString("fugu:enchant_true_sharpness");
        NamespacedKey binding = NamespacedKey.fromString("fugu:enchant_true_binding_curse");
        store.put(EnchantTrueLevels.TRUE_LEVEL, 999);
        store.put(EnchantTrueLevels.TRUE_KEY, "minecraft:sharpness");
        store.put(sharpness, 999);
        store.put(binding, 400);

        PersistentDataContainer pdc = fakePdc(store);
        assertTrue(
                EnchantTrueLevels.prunePersistentData(
                        pdc, Set.of("minecraft:binding_curse")));

        assertNull(store.get(EnchantTrueLevels.TRUE_LEVEL));
        assertNull(store.get(EnchantTrueLevels.TRUE_KEY));
        assertNull(store.get(sharpness));
        assertEquals(400, store.get(binding));
    }

    @Test
    void promotesLegacyPairIfRemainingEnchantHadOnlyLegacyKey() {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        NamespacedKey binding = NamespacedKey.fromString("fugu:enchant_true_binding_curse");
        store.put(EnchantTrueLevels.TRUE_LEVEL, 750);
        store.put(EnchantTrueLevels.TRUE_KEY, "minecraft:binding_curse");

        PersistentDataContainer pdc = fakePdc(store);
        assertTrue(
                EnchantTrueLevels.prunePersistentData(
                        pdc, Set.of("minecraft:binding_curse")));

        assertNull(store.get(EnchantTrueLevels.TRUE_LEVEL));
        assertNull(store.get(EnchantTrueLevels.TRUE_KEY));
        assertEquals(750, store.get(binding));
    }

    @Test
    void returnsFalseWhenNothingToPrune() {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(NamespacedKey.fromString("other:key"), 1);
        PersistentDataContainer pdc = fakePdc(store);
        assertFalse(EnchantTrueLevels.prunePersistentData(pdc, Set.of()));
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
                                return store.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            if ("getOrDefault".equals(name) && args != null && args.length >= 3) {
                                return store.getOrDefault((NamespacedKey) args[0], args[2]);
                            }
                            return null;
                        });
    }
}
