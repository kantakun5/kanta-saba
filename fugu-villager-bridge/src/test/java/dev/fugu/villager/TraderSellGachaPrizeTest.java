package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/** B-133: trader sell tab must treat tagged gacha prizes as non-plain. */
final class TraderSellGachaPrizeTest {
    private static final NamespacedKey GACHA_PRIZE = NamespacedKey.fromString("fugu:gacha_prize");

    @Test
    void taggedGachaPrizeIsNotPlain() {
        Map<NamespacedKey, Object> backing = new HashMap<>();
        backing.put(GACHA_PRIZE, (byte) 1);
        ItemStack tagged = stubStack(Material.DIAMOND_SWORD, 1, meta(backing));

        assertFalse(TraderSellService.isPlain(tagged, Material.DIAMOND_SWORD));
    }

    @Test
    void untaggedItemStaysPlain() {
        ItemStack plain = stubStack(Material.DIAMOND_SWORD, 1, meta(new HashMap<>()));

        assertTrue(TraderSellService.isPlain(plain, Material.DIAMOND_SWORD));
    }

    @Test
    void wrongMaterialIsRejected() {
        ItemStack plain = stubStack(Material.DIAMOND_SWORD, 1, meta(new HashMap<>()));

        assertFalse(TraderSellService.isPlain(plain, Material.IRON_SWORD));
    }

    private static ItemMeta meta(Map<NamespacedKey, Object> backing) {
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                TraderSellGachaPrizeTest.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "get" -> backing.get(args[0]);
                                            case "has" -> backing.containsKey(args[0]);
                                            case "set" -> {
                                                backing.put((NamespacedKey) args[0], args[2]);
                                                yield null;
                                            }
                                            default -> null;
                                        });
        return (ItemMeta)
                Proxy.newProxyInstance(
                        TraderSellGachaPrizeTest.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "hasDisplayName" -> false;
                                    case "hasLore" -> false;
                                    case "getEnchants" ->
                                            java.util.Map.<org.bukkit.enchantments.Enchantment, Integer>
                                                    of();
                                    default -> null;
                                });
    }

    private static ItemStack stubStack(Material material, int amount, ItemMeta meta) {
        // Headless Paper has no server-backed ItemStack factory, so stub the protected no-arg
        // constructor and override everything isPlain() reads.
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public int getAmount() {
                return amount;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }
        };
    }
}
