package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuctionItemPreviewTest {
    @TempDir Path temp;

    @Test
    void renamedAndGachaItemShowsRealMaterialAndTagAndHoverWithTrueEnchantsAndDurability() {
        Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        pdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdc.put(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1);

        // Pure offline inspection with Map<String, Integer> enchant keys (no Enchantment.<clinit>)
        AuctionTexts.ItemInspection info =
                AuctionTexts.inspectParts(
                        Material.WOODEN_SWORD,
                        1,
                        Component.text("神の最強剣"),
                        Map.of("minecraft:sharpness", 255),
                        fakePdc(pdc),
                        2039,
                        2049);

        String plainLabel = plain(AuctionTexts.itemFromInspection(info));
        assertTrue(plainLabel.contains("神の最強剣"));
        assertTrue(plainLabel.contains("WOODEN_SWORD"), "renamed item must expose real material");
        assertTrue(plainLabel.contains("[ガチャ景品]"), "gacha item must show visible tag");

        Component comp = AuctionTexts.itemComponentFromInspection(info);
        assertEquals(plainLabel, plain(comp));
        HoverEvent<?> hover = comp.hoverEvent();
        assertNotNull(hover);
        assertEquals(HoverEvent.Action.SHOW_TEXT, hover.action());
        String hoverText = plain((Component) hover.value());
        assertTrue(hoverText.contains("実素材: WOODEN_SWORD"));
        assertTrue(hoverText.contains("sharpness Lv2048"));
        assertTrue(hoverText.contains("耐久: 2039/2049"));
        assertTrue(hoverText.contains("[ガチャ景品・査定ボーナス対象外]"));

        // ItemStack / ItemMeta path without Enchantment registry constants
        ItemMeta meta =
                fakeDamageableMeta(
                        Component.text("神の最強剣"), pdc, 10, 2049);
        ItemStack scamSword = fakeStack(Material.WOODEN_SWORD, 1, meta);
        String stackLabel = plain(AuctionTexts.item(scamSword));
        assertTrue(stackLabel.contains("神の最強剣"));
        assertTrue(stackLabel.contains("WOODEN_SWORD"));
        assertTrue(stackLabel.contains("[ガチャ景品]"));
        String stackHover = plain((Component) AuctionTexts.itemComponent(scamSword).hoverEvent().value());
        assertTrue(stackHover.contains("耐久: 2039/2049"));
        assertTrue(stackHover.contains("[ガチャ景品・査定ボーナス対象外]"));
    }

    @Test
    void storedEnchantedBookReadsTrueEnchantsAndLegacyFallbackSafely() {
        Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        pdc.put(NamespacedKey.fromString("fugu:enchant_true_level"), 1024);
        pdc.put(NamespacedKey.fromString("fugu:enchant_true_key"), "minecraft:efficiency");
        // Wrong-type value must be ignored safely thanks to pdc.has(key, type) guard
        pdc.put(NamespacedKey.fromString("fugu:enchant_true_unbreaking"), "corrupt-string");

        AuctionTexts.ItemInspection bookInfo =
                AuctionTexts.inspectParts(
                        Material.ENCHANTED_BOOK,
                        1,
                        null,
                        Map.of("minecraft:efficiency", 255, "minecraft:unbreaking", 3),
                        fakePdc(pdc),
                        -1,
                        -1);

        Component comp = AuctionTexts.itemComponentFromInspection(bookInfo);
        String label = plain(comp);
        assertFalse(label.contains("[ガチャ景品]"));
        String hoverText = plain((Component) comp.hoverEvent().value());
        assertTrue(hoverText.contains("実素材: ENCHANTED_BOOK"));
        assertTrue(hoverText.contains("efficiency Lv1024"));
        assertTrue(hoverText.contains("unbreaking Lv3"));

        // P2-4: legacy key normalization strips whitespace & namespace before case-insensitive match
        Map<NamespacedKey, Object> spacedPdc = new LinkedHashMap<>();
        spacedPdc.put(NamespacedKey.fromString("fugu:enchant_true_level"), 2048);
        spacedPdc.put(NamespacedKey.fromString("fugu:enchant_true_key"), "  EFFICIENCY  ");
        Map<String, Integer> resolvedSpaced =
                AuctionTexts.resolveTrueEnchants(
                        Map.of("minecraft:efficiency", 255), fakePdc(spacedPdc));
        assertEquals(2048, resolvedSpaced.get("efficiency"));

        // Empty EnchantmentStorageMeta ItemStack path does not throw
        ItemStack emptyBook =
                fakeStack(Material.ENCHANTED_BOOK, 1, fakeStorageMeta(null, Map.of()));
        String emptyBookHover =
                plain((Component) AuctionTexts.itemComponent(emptyBook).hoverEvent().value());
        assertTrue(emptyBookHover.contains("実素材: ENCHANTED_BOOK"));
    }

    @Test
    void auctionCommandRoutesInfoSubcommandAndTabCompletesIt() {
        Logger logger = Logger.getLogger("AuctionInfoCmdTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger,
                        "fugu_coin",
                        50,
                        UUID.randomUUID(),
                        Optional::empty,
                        () -> Optional.of(new ControlContext(new DeploymentId("dep"), 1L)));
        AuctionService service =
                new AuctionService(
                        null,
                        economy,
                        new AuctionStore(temp.toFile(), logger),
                        new AuctionPendingStore(temp.toFile(), logger),
                        2,
                        2,
                        120_000L,
                        120_000L,
                        10_000L,
                        15_000L,
                        500L,
                        1_000_000_000L,
                        logger,
                        () -> true,
                        Runnable::run,
                        Runnable::run);
        AuctionCommand cmd = new AuctionCommand(service);
        List<String> msgs = new ArrayList<>();
        Player player = fakePlayer(UUID.randomUUID(), msgs);
        assertTrue(cmd.onCommand(player, null, "auction", new String[] {"info"}));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("進行中の出品はありません")));

        List<String> completions = cmd.onTabComplete(player, null, "auction", new String[] {"in"});
        assertEquals(List.of("info"), completions);
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static ItemStack fakeStack(Material type, int amount, ItemMeta meta) {
        return new ItemStack() {
            private int qty = amount;

            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return qty;
            }

            @Override
            public void setAmount(int next) {
                this.qty = next;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public ItemStack clone() {
                return fakeStack(type, qty, meta);
            }
        };
    }

    private static ItemMeta fakeDamageableMeta(
            Component displayName,
            Map<NamespacedKey, Object> pdcStore,
            int damage,
            Integer maxDamage) {
        PersistentDataContainer pdc = fakePdc(pdcStore);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {Damageable.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "hasDisplayName", "hasCustomName" -> displayName != null;
                                    case "displayName", "customName" -> displayName;
                                    case "getEnchants" -> Map.of();
                                    case "hasEnchants" -> false;
                                    case "hasDamage" -> damage > 0;
                                    case "getDamage" -> damage;
                                    case "hasMaxDamage" -> maxDamage != null;
                                    case "getMaxDamage" -> maxDamage != null ? maxDamage : 0;
                                    case "getPersistentDataContainer" -> pdc;
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static ItemMeta fakeStorageMeta(
            Component displayName, Map<NamespacedKey, Object> pdcStore) {
        PersistentDataContainer pdc = fakePdc(pdcStore);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {EnchantmentStorageMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "hasDisplayName", "hasCustomName" -> displayName != null;
                                    case "displayName", "customName" -> displayName;
                                    case "getEnchants", "getStoredEnchants" -> Map.of();
                                    case "hasEnchants", "hasStoredEnchants" -> false;
                                    case "getPersistentDataContainer" -> pdc;
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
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
                                    throw new IllegalArgumentException("type mismatch");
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

    private static Player fakePlayer(UUID id, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> true;
                                    case "hasPermission" -> true;
                                    case "sendMessage" -> {
                                        if (args != null && args.length > 0 && args[0] != null) {
                                            if (args[0] instanceof Component comp) {
                                                messages.add(plain(comp));
                                            } else {
                                                messages.add(args[0].toString());
                                            }
                                        }
                                        yield null;
                                    }
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
