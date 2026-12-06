package dev.fugu.minion;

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

/** B-133: minion auto-sell must skip gacha prizes (tagged + legacy layout). */
final class MinionGachaPrizeTest {
    private static final NamespacedKey GACHA_PRIZE = NamespacedKey.fromString("fugu:gacha_prize");

    @Test
    void pureRuleRefusesTaggedAndLegacyPrizes() {
        assertTrue(MinionStackRules.isGachaPrize(true, null, null));
        assertTrue(
                MinionStackRules.isGachaPrize(
                        false, "ガチャ パン", List.of("パン Lv3（相性不問）")));
        assertFalse(MinionStackRules.isGachaPrize(false, "パン", List.of("パン Lv3")));
        assertFalse(MinionStackRules.isGachaPrize(false, "ガチャ パン", List.of("相性不問")));
        assertFalse(MinionStackRules.isGachaPrize(false, null, null));
    }

    @Test
    void skipRefusesTaggedPrize() {
        Map<NamespacedKey, Object> backing = new HashMap<>();
        backing.put(GACHA_PRIZE, (byte) 1);
        ItemStack tagged = stubStack(Material.DIAMOND_SWORD, itemMeta(backing, null, null));
        assertTrue(MinionStackRules.skip(tagged));
    }

    @Test
    void skipRefusesLegacyPrize() {
        ItemStack legacy =
                stubStack(
                        Material.DIAMOND_SWORD,
                        itemMeta(
                                new HashMap<>(),
                                Component.text("ガチャ ダイヤの剣"),
                                List.of(Component.text("ダイヤの剣 Lv5（相性不問）"))));
        assertTrue(MinionStackRules.skip(legacy));
    }

    @Test
    void plainMetaIsNotAGachaPrize() {
        ItemMeta plain = itemMeta(new HashMap<>(), Component.text("丸石"), List.of(Component.text("普通の説明")));
        assertFalse(MinionStackRules.isGachaPrize(plain));
        assertFalse(MinionStackRules.isGachaPrize(null));
    }

    private static ItemMeta itemMeta(
            Map<NamespacedKey, Object> backing, Component name, List<Component> lore) {
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                MinionGachaPrizeTest.class.getClassLoader(),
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
                        MinionGachaPrizeTest.class.getClassLoader(),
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
        // constructor and override everything skip() reads.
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
