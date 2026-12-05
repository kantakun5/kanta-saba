package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.EnchantBridgeQuery;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.Test;

class B154EnchantQueryFallbackTest {
    @Test
    void delegatesToEnchantBridgeQuerySpiWhenRegistered() {
        UUID playerId = UUID.randomUUID();
        EnchantBridgeQuery query =
                new EnchantBridgeQuery() {
                    @Override
                    public List<String> loadoutLines(UUID id) {
                        assertEquals(playerId, id);
                        return List.of("— 攻撃 —", "ダメージ増加  Lv2048  +1024.5ダメ");
                    }

                    @Override
                    public double sharpnessBonus(UUID id) {
                        assertEquals(playerId, id);
                        return 1024.5;
                    }

                    @Override
                    public double protectionFlat(UUID id) {
                        assertEquals(playerId, id);
                        return 14.0;
                    }
                };
        Player player = fakePlayer(playerId, query, null, null, null);

        assertEquals(
                List.of("— 攻撃 —", "ダメージ増加  Lv2048  +1024.5ダメ"),
                EquipEnchantSummary.bodyLines(player));
        assertEquals(1024.5, CombatStats.sharpnessBonus(player), 1e-9);
        assertEquals(14.0, CombatStats.protectionFlat(player), 1e-9);
    }

    @Test
    void fallbackReadsTruePdcFormatsJapaneseAndExcludesEnchantedBooks() {
        UUID playerId = UUID.randomUUID();
        Map<NamespacedKey, Object> mainPdc = new LinkedHashMap<>();
        mainPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        ItemStack mainSword = new FakeItemStack(Material.DIAMOND_SWORD, false, mainPdc);

        Map<NamespacedKey, Object> offPdc = new LinkedHashMap<>();
        offPdc.put(NamespacedKey.fromString("fugu:enchant_true_key"), "sharpness");
        offPdc.put(NamespacedKey.fromString("fugu:enchant_true_level"), 12);
        ItemStack offSword = new FakeItemStack(Material.IRON_SWORD, false, offPdc);

        Map<NamespacedKey, Object> helmPdc = new LinkedHashMap<>();
        helmPdc.put(NamespacedKey.fromString("fugu:enchant_true_protection"), 400);
        ItemStack helmet = new FakeItemStack(Material.DIAMOND_HELMET, false, helmPdc);

        // Unapplied ENCHANTED_BOOK in offhand must be ignored even with true PDC.
        Map<NamespacedKey, Object> bookPdc = new LinkedHashMap<>();
        bookPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 9999);
        bookPdc.put(NamespacedKey.fromString("fugu:enchant_true_looting"), 500);
        ItemStack book = new FakeItemStack(Material.ENCHANTED_BOOK, true, bookPdc);

        Player playerWithBooksIgnored = fakePlayer(playerId, null, helmet, mainSword, book);
        List<String> linesWithBook = EquipEnchantSummary.bodyLines(playerWithBooksIgnored);
        assertTrue(linesWithBook.contains("防護  合計Lv400"), () -> linesWithBook.toString());
        assertTrue(linesWithBook.contains("ダメージ増加  合計Lv2048"), () -> linesWithBook.toString());
        assertFalse(linesWithBook.stream().anyMatch(s -> s.contains("ドロップ増加")));
        assertEquals(0.5 * 2048 + 0.5, CombatStats.sharpnessBonus(playerWithBooksIgnored), 1e-9);
        assertEquals(0.0, CombatStats.protectionFlat(playerWithBooksIgnored), 1e-9);

        // Main + off swords sum additively in fallback.
        Player playerTwoSwords = fakePlayer(playerId, null, helmet, mainSword, offSword);
        List<String> twoSwordLines = EquipEnchantSummary.bodyLines(playerTwoSwords);
        assertTrue(twoSwordLines.contains("ダメージ増加  合計Lv2060"), () -> twoSwordLines.toString());
        assertEquals(0.5 * 2060 + 0.5, CombatStats.sharpnessBonus(playerTwoSwords), 1e-9);
    }

    @Test
    void resolveEffectiveEnchantsMergesBasePerEnchantAndLegacyWithoutDowngrade() {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_efficiency"), 1024);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_key"), "minecraft:unbreaking");
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_level"), 500);
        PersistentDataContainer pdc = fakePdc(pdcMap);

        Map<String, Integer> resolved =
                EquipEnchantSummary.resolveEffectiveEnchants(
                        Map.of("minecraft:efficiency", 5, "minecraft:fortune", 3), pdc);
        assertEquals(1024, resolved.get("efficiency"));
        assertEquals(3, resolved.get("fortune"));
        assertEquals(500, resolved.get("unbreaking"));
        assertEquals("効率強化", EnchantBridgeContract.formatDisplayNameJa("efficiency"));

        // Base > PDC does not downgrade.
        assertEquals(10, CombatStats.resolveSharpnessLevel(10, fakePdc(Map.of(
                NamespacedKey.fromString("fugu:enchant_true_sharpness"), 5))));
    }

    private static Player fakePlayer(
            UUID playerId,
            EnchantBridgeQuery query,
            ItemStack helmet,
            ItemStack mainHand,
            ItemStack offHand) {
        ServicesManager services =
                (ServicesManager) Proxy.newProxyInstance(
                        ServicesManager.class.getClassLoader(),
                        new Class<?>[] {ServicesManager.class},
                        (proxy, method, args) -> {
                            if ("load".equals(method.getName())
                                    && args != null
                                    && args.length == 1
                                    && EnchantBridgeQuery.class.equals(args[0])) {
                                return query;
                            }
                            return defaultReturn(method.getReturnType());
                        });
        Server server =
                (Server) Proxy.newProxyInstance(
                        Server.class.getClassLoader(),
                        new Class<?>[] {Server.class},
                        (proxy, method, args) -> {
                            if ("getServicesManager".equals(method.getName())) {
                                return services;
                            }
                            return defaultReturn(method.getReturnType());
                        });
        PlayerInventory inv =
                (PlayerInventory) Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getHelmet" -> helmet;
                                    case "getChestplate", "getLeggings", "getBoots" -> null;
                                    case "getItemInMainHand" -> mainHand;
                                    case "getItemInOffHand" -> offHand;
                                    default -> defaultReturn(method.getReturnType());
                                });
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) ->
                        switch (method.getName()) {
                            case "getUniqueId" -> playerId;
                            case "getServer" -> server;
                            case "getInventory" -> inv;
                            default -> defaultReturn(method.getReturnType());
                        });
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private final ItemMeta meta;

        FakeItemStack(Material type, boolean storageMeta, Map<NamespacedKey, Object> pdc) {
            this.type = type;
            this.meta = fakeMeta(storageMeta, pdc);
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return 1;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }
    }

    private static ItemMeta fakeMeta(boolean storageMeta, Map<NamespacedKey, Object> pdcValues) {
        PersistentDataContainer pdc = fakePdc(pdcValues);
        Class<?>[] interfaces =
                storageMeta
                        ? new Class<?>[] {EnchantmentStorageMeta.class}
                        : new Class<?>[] {ItemMeta.class};
        return (ItemMeta) Proxy.newProxyInstance(
                ItemMeta.class.getClassLoader(),
                interfaces,
                (proxy, method, args) ->
                        switch (method.getName()) {
                            case "getEnchants", "getStoredEnchants" -> Map.of();
                            case "hasEnchants", "hasStoredEnchants" -> false;
                            case "getPersistentDataContainer" -> pdc;
                            default -> defaultReturn(method.getReturnType());
                        });
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("has".equals(name) && args != null && args.length >= 1) {
                        Object val = store.get((NamespacedKey) args[0]);
                        if (val == null) {
                            return false;
                        }
                        if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> type) {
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
                            return null;
                        }
                        return val;
                    }
                    if ("getKeys".equals(name)) {
                        return Set.copyOf(store.keySet());
                    }
                    if ("isEmpty".equals(name)) {
                        return store.isEmpty();
                    }
                    return defaultReturn(method.getReturnType());
                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
