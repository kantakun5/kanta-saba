package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/** B-133: gacha prize PDC tagging + survival/adventure-only coin gacha. */
final class GachaPrizeSafetyTest {
    @Test
    void gachaPrizeKeyIsTheCanonicalKey() {
        assertEquals("fugu", GachaPrizePool.GACHA_PRIZE_KEY.getNamespace());
        assertEquals("gacha_prize", GachaPrizePool.GACHA_PRIZE_KEY.getKey());
        assertEquals("fugu:gacha_prize", GachaPrizePool.GACHA_PRIZE_KEY.toString());
    }

    @Test
    void markGachaPrizeStoresByteOneInThePdc() {
        Map<NamespacedKey, Object> backing = new HashMap<>();
        ItemMeta meta = stubMeta(backing);

        GachaPrizePool.markGachaPrize(meta);

        assertTrue(backing.containsKey(GachaPrizePool.GACHA_PRIZE_KEY));
        assertEquals(Byte.valueOf((byte) 1), backing.get(GachaPrizePool.GACHA_PRIZE_KEY));
    }

    @Test
    void markGachaPrizeIgnoresNullMeta() {
        GachaPrizePool.markGachaPrize((ItemMeta) null);
    }

    @Test
    void coinPullAllowsOnlySurvivalAndAdventure() {
        assertTrue(GachaPullService.coinPullAllowed(GameMode.SURVIVAL));
        assertTrue(GachaPullService.coinPullAllowed(GameMode.ADVENTURE));
        assertFalse(GachaPullService.coinPullAllowed(GameMode.CREATIVE));
        assertFalse(GachaPullService.coinPullAllowed(GameMode.SPECTATOR));
        assertFalse(GachaPullService.coinPullAllowed(null));
    }

    private static ItemMeta stubMeta(Map<NamespacedKey, Object> backing) {
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                GachaPrizeSafetyTest.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    return switch (method.getName()) {
                                        case "set" -> {
                                            backing.put((NamespacedKey) args[0], args[2]);
                                            yield null;
                                        }
                                        case "remove" -> {
                                            backing.remove(args[0]);
                                            yield null;
                                        }
                                        case "get" -> backing.get(args[0]);
                                        case "has" -> backing.containsKey(args[0]);
                                        default -> null;
                                    };
                                });
        return (ItemMeta)
                Proxy.newProxyInstance(
                        GachaPrizeSafetyTest.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                "getPersistentDataContainer".equals(method.getName()) ? pdc : null);
    }
}
