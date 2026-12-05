package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

final class GachaPrizePropagationTest {
    @Test
    void craftPropagatesGachaPrizeEvenWithoutEnchantTransfer() {
        Map<NamespacedKey, Object> plainIng = new LinkedHashMap<>();
        Map<NamespacedKey, Object> gachaIng = new LinkedHashMap<>();
        gachaIng.put(EnchantTrueLevels.GACHA_PRIZE_KEY, (byte) 1);
        Map<NamespacedKey, Object> resultStore = new LinkedHashMap<>();

        assertTrue(
                EnchantTrueLevels.propagateGachaPrize(
                        List.of(fakePdc(plainIng), fakePdc(gachaIng)), fakePdc(resultStore)));
        assertEquals((byte) 1, resultStore.get(EnchantTrueLevels.GACHA_PRIZE_KEY));
        assertFalse(CraftEnchantListener.hasAnyGachaPrize(null));
    }

    @Test
    void craftDoesNotMarkResultWhenNoIngredientIsGachaPrize() {
        Map<NamespacedKey, Object> plain1 = new LinkedHashMap<>();
        Map<NamespacedKey, Object> plain2 = new LinkedHashMap<>();
        Map<NamespacedKey, Object> resultStore = new LinkedHashMap<>();

        assertFalse(
                EnchantTrueLevels.propagateGachaPrize(
                        List.of(fakePdc(plain1), fakePdc(plain2)), fakePdc(resultStore)));
        assertNull(resultStore.get(EnchantTrueLevels.GACHA_PRIZE_KEY));
    }

    @Test
    void anvilPropagatesGachaPrizeFromEitherInputToResult() {
        Map<NamespacedKey, Object> vanillaFirst = new LinkedHashMap<>();
        Map<NamespacedKey, Object> gachaSecond = new LinkedHashMap<>();
        gachaSecond.put(EnchantTrueLevels.GACHA_PRIZE_KEY, (byte) 1);
        Map<NamespacedKey, Object> resultFromSecond = new LinkedHashMap<>();

        assertTrue(
                EnchantTrueLevels.propagateGachaPrizeFromInputs(
                        fakePdc(vanillaFirst), fakePdc(gachaSecond), fakePdc(resultFromSecond)));
        assertEquals((byte) 1, resultFromSecond.get(EnchantTrueLevels.GACHA_PRIZE_KEY));

        Map<NamespacedKey, Object> gachaFirst = new LinkedHashMap<>();
        gachaFirst.put(EnchantTrueLevels.GACHA_PRIZE_KEY, (byte) 1);
        Map<NamespacedKey, Object> vanillaSecond = new LinkedHashMap<>();
        Map<NamespacedKey, Object> resultFromFirst = new LinkedHashMap<>();
        assertTrue(
                EnchantTrueLevels.propagateGachaPrizeFromInputs(
                        fakePdc(gachaFirst), fakePdc(vanillaSecond), fakePdc(resultFromFirst)));
        assertEquals((byte) 1, resultFromFirst.get(EnchantTrueLevels.GACHA_PRIZE_KEY));

        Map<NamespacedKey, Object> resultPlain = new LinkedHashMap<>();
        assertFalse(
                EnchantTrueLevels.propagateGachaPrizeFromInputs(
                        fakePdc(vanillaFirst), fakePdc(vanillaSecond), fakePdc(resultPlain)));
        assertNull(resultPlain.get(EnchantTrueLevels.GACHA_PRIZE_KEY));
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
