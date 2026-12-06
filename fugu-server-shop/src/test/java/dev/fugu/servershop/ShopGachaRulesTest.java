package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/** B-133: server shop must refuse gacha prizes (tagged + legacy layout). */
final class ShopGachaRulesTest {
    @Test
    void taggedPrizeIsRefused() {
        assertTrue(ShopGachaRules.isGachaPrize(true, null, null));
        assertTrue(ShopGachaRules.isGachaPrize(true, "普通のアイテム", List.of("普通の説明")));
    }

    @Test
    void legacyLayoutIsRefused() {
        assertTrue(
                ShopGachaRules.isGachaPrize(
                        false, "ガチャ ダイヤの剣 · ダメージ増加 5", List.of("ダイヤの剣 Lv5（相性不問）")));
        assertTrue(
                ShopGachaRules.isGachaPrize(
                        false, "ガチャ パン", List.of("パン", "食べ物 Lv3（相性不問）")));
    }

    @Test
    void plainItemIsAllowed() {
        assertFalse(ShopGachaRules.isGachaPrize(false, null, null));
        assertFalse(ShopGachaRules.isGachaPrize(false, "ダイヤの剣", List.of("普通の説明")));
        // Name prefix without the legacy lore marker is not a gacha prize.
        assertFalse(ShopGachaRules.isGachaPrize(false, "ガチャ ダイヤの剣", List.of("相性不問")));
        // Lore marker without the legacy name prefix is not a gacha prize either.
        assertFalse(ShopGachaRules.isGachaPrize(false, "ダイヤの剣", List.of("（相性不問）")));
        assertFalse(ShopGachaRules.isGachaPrize(false, "ガチャ ダイヤの剣", null));
    }

    @Test
    void stackWithPdcTagIsRefused() {
        ItemStack tagged = stubStack(Material.DIAMOND_SWORD, meta(taggedBacking(), null, null));
        assertTrue(ShopGachaRules.isGachaPrize(tagged));
    }

    @Test
    void untaggedStackIsAllowed() {
        ItemStack plain = stubStack(Material.DIAMOND_SWORD, meta(new HashMap<>(), null, null));
        assertFalse(ShopGachaRules.isGachaPrize(plain));
        ItemStack noMeta = stubStack(Material.DIAMOND_SWORD, null);
        assertFalse(ShopGachaRules.isGachaPrize(noMeta));
        assertFalse(ShopGachaRules.isGachaPrize(null));
    }

    @Test
    void legacyStackIsRefused() {
        ItemStack legacy =
                stubStack(
                        Material.DIAMOND_SWORD,
                        meta(
                                new HashMap<>(),
                                Component.text("ガチャ ダイヤの剣"),
                                List.of(Component.text("ダイヤの剣 Lv5（相性不問）"))));
        assertTrue(ShopGachaRules.isGachaPrize(legacy));
    }

    private static Map<NamespacedKey, Object> taggedBacking() {
        Map<NamespacedKey, Object> backing = new HashMap<>();
        backing.put(ShopGachaRules.GACHA_PRIZE_KEY, (byte) 1);
        return backing;
    }

    private static ItemMeta meta(
            Map<NamespacedKey, Object> pdcBacking, Component name, List<Component> lore) {
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                ShopGachaRulesTest.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "get" -> pdcBacking.get(args[0]);
                                            case "has" -> pdcBacking.containsKey(args[0]);
                                            case "set" -> {
                                                pdcBacking.put((NamespacedKey) args[0], args[2]);
                                                yield null;
                                            }
                                            default -> null;
                                        });
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ShopGachaRulesTest.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "hasDisplayName" -> name != null;
                                    case "displayName" -> name;
                                    case "hasLore" -> lore != null;
                                    case "lore" -> lore;
                                    default -> null;
                                });
    }

    private static ItemStack stubStack(Material material, ItemMeta meta) {
        // Headless Paper has no server-backed ItemStack factory, so stub the protected no-arg
        // constructor and override everything the rule reads (same pattern as GachaTestSupport).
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
            public boolean isEmpty() {
                return false;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }
        };
    }
}
