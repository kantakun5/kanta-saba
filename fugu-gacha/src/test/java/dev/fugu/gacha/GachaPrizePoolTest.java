package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

final class GachaPrizePoolTest {
    @Test
    void excludesCreativeOnlyBlocks() {
        assertFalse(GachaPrizePool.includeItem(Material.BARRIER));
        assertFalse(GachaPrizePool.includeItem(Material.COMMAND_BLOCK));
        assertFalse(GachaPrizePool.includeItem(Material.AIR));
    }

    @Test
    void includesSurvivalItems() {
        assertTrue(GachaPrizePool.includeItem(Material.COAL));
        assertTrue(GachaPrizePool.includeItem(Material.DIAMOND_SWORD));
        assertTrue(GachaPrizePool.includeItem(Material.BREAD));
        assertTrue(GachaPrizePool.includeItem(Material.OAK_LOG));
    }

    @Test
    void excludesSpawnEggs() {
        Material egg = Material.matchMaterial("ZOMBIE_SPAWN_EGG");
        if (egg != null) {
            assertFalse(GachaPrizePool.includeItem(egg));
        }
    }

    @Test
    void gachaPrizePdcKeyAndDetector() {
        assertNotNull(GachaPrizePool.GACHA_PRIZE_KEY);
        assertEquals("fugu:gacha_prize", GachaPrizePool.GACHA_PRIZE_KEY.asString());
        assertFalse(GachaPrizePool.isGachaPrize((ItemStack) null));
        assertFalse(GachaPrizePool.isGachaPrize((PersistentDataContainerView) null));
        assertFalse(GachaPrizePool.isGachaPrize(pdcWith("fugu:enchant_true_level")));
        assertTrue(GachaPrizePool.isGachaPrize(pdcWith("fugu:gacha_prize")));
    }

    private static PersistentDataContainerView pdcWith(String... keys) {
        Set<String> keySet = Set.of(keys);
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            if ("has".equals(method.getName())
                                    && args != null
                                    && args.length >= 1
                                    && args[0] instanceof NamespacedKey nk) {
                                return keySet.contains(nk.asString());
                            }
                            if ("isEmpty".equals(method.getName())) {
                                return keySet.isEmpty();
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }
}
