package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.Crafter;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.GrindstoneInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.SmithingInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/** B-133 P1-01: gacha prize tags must survive crafting / anvil / grindstone / smithing / smelting. */
final class GachaPrizePropagationTest {
    private static final GachaPrizePropagationListener LISTENER =
            new GachaPrizePropagationListener();

    @Test
    void craftingPropagatesTagToResult() {
        ItemStack tagged = new StubStack(Material.DIAMOND_SWORD).tagged();
        ItemStack[] out = {new StubStack(Material.DIAMOND_BLOCK)};
        CraftingInventory inventory =
                proxy(
                        CraftingInventory.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getMatrix" -> new ItemStack[] {tagged, new StubStack(Material.DIRT)};
                                    case "getResult" -> out[0];
                                    case "setResult" -> {
                                        out[0] = (ItemStack) args[0];
                                        yield null;
                                    }
                                    default -> null;
                                });
        PrepareItemCraftEvent event =
                new PrepareItemCraftEvent(inventory, view(inventory), false);

        LISTENER.onPrepareItemCraft(event);

        assertTagged(out[0]);
    }

    @Test
    void craftingPropagatesLegacyPrizeToResult() {
        ItemStack legacy =
                new StubStack(Material.DIAMOND_SWORD)
                        .legacy("ガチャ ダイヤの剣", "ダイヤの剣 Lv5（相性不問）");
        ItemStack[] out = {new StubStack(Material.DIAMOND_BLOCK)};
        CraftingInventory inventory =
                proxy(
                        CraftingInventory.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getMatrix" -> new ItemStack[] {legacy};
                                    case "getResult" -> out[0];
                                    case "setResult" -> {
                                        out[0] = (ItemStack) args[0];
                                        yield null;
                                    }
                                    default -> null;
                                });

        LISTENER.onPrepareItemCraft(
                new PrepareItemCraftEvent(inventory, view(inventory), false));

        assertTagged(out[0]);
    }

    @Test
    void anvilPropagatesTag() {
        ItemStack tagged = new StubStack(Material.DIAMOND_SWORD).tagged();
        AnvilInventory inventory =
                itemInventory(
                        AnvilInventory.class,
                        new ItemStack[] {tagged, new StubStack(Material.DIAMOND), null});
        PrepareAnvilEvent event =
                new PrepareAnvilEvent(
                        anvilView(inventory), new StubStack(Material.DIAMOND_SWORD));

        LISTENER.onPrepareAnvil(event);

        assertTagged(event.getResult());
    }

    @Test
    void grindstonePropagatesTagAfterEnchantStrip() {
        ItemStack tagged = new StubStack(Material.DIAMOND_SWORD).tagged();
        GrindstoneInventory inventory =
                itemInventory(
                        GrindstoneInventory.class,
                        new ItemStack[] {tagged, new StubStack(Material.DIAMOND_SWORD), null});
        PrepareGrindstoneEvent event =
                new PrepareGrindstoneEvent(
                        view(inventory), new StubStack(Material.DIAMOND_SWORD));

        LISTENER.onPrepareGrindstone(event);

        assertTagged(event.getResult());
    }

    @Test
    void smithingPropagatesTag() {
        ItemStack tagged = new StubStack(Material.DIAMOND_SWORD).tagged();
        SmithingInventory inventory =
                itemInventory(
                        SmithingInventory.class,
                        new ItemStack[] {
                            new StubStack(Material.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                            tagged,
                            new StubStack(Material.NETHERITE_INGOT)
                        });
        PrepareSmithingEvent event =
                new PrepareSmithingEvent(
                        view(inventory), new StubStack(Material.DIAMOND_SWORD));

        LISTENER.onPrepareSmithing(event);

        assertTagged(event.getResult());
    }

    @Test
    void furnacePropagatesTag() {
        ItemStack tagged = new StubStack(Material.IRON_ORE).tagged();
        FurnaceSmeltEvent event =
                new FurnaceSmeltEvent(
                        proxy(Block.class, (method, args) -> null),
                        tagged,
                        new StubStack(Material.IRON_INGOT),
                        (org.bukkit.inventory.CookingRecipe<?>) null);

        LISTENER.onFurnaceSmelt(event);

        assertTagged(event.getResult());
    }

    @Test
    void crafterPropagatesTag() {
        ItemStack tagged = new StubStack(Material.DIAMOND).tagged();
        ItemStack[] contents = {tagged, new StubStack(Material.DIAMOND), null};
        Inventory inventory =
                proxy(
                        Inventory.class,
                        (method, args) ->
                                "getContents".equals(method.getName()) ? contents : null);
        Crafter crafter =
                proxy(
                        Crafter.class,
                        (method, args) ->
                                "getInventory".equals(method.getName()) ? inventory : null);
        Block block =
                proxy(
                        Block.class,
                        (method, args) -> "getState".equals(method.getName()) ? crafter : null);
        CrafterCraftEvent event =
                new CrafterCraftEvent(block, null, new StubStack(Material.DIAMOND_BLOCK));

        LISTENER.onCrafterCraft(event);

        assertTagged(event.getResult());
    }

    @Test
    void plainInputsStayUntagged() {
        ItemStack result = new StubStack(Material.DIAMOND_BLOCK);

        assertFalse(
                GachaPrizePropagationListener.propagate(
                        result, new StubStack(Material.DIAMOND), null));
        assertFalse(GachaPrizePool.isGachaPrize(result));
        assertNull(tagOf(result));
    }

    private static void assertTagged(ItemStack stack) {
        assertEquals(Byte.valueOf((byte) 1), tagOf(stack));
        // Same rule the server shop / minion / trader buyback paths read (PDC BYTE 1).
        assertTrue(GachaPrizePool.isGachaPrize(stack));
    }

    private static Byte tagOf(ItemStack stack) {
        if (stack == null || stack.getItemMeta() == null) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(GachaPrizePool.GACHA_PRIZE_KEY, PersistentDataType.BYTE);
    }

    private static InventoryView view(Inventory top) {
        return proxy(
                InventoryView.class,
                (method, args) ->
                        "getTopInventory".equals(method.getName()) ? top : null);
    }

    private static org.bukkit.inventory.view.AnvilView anvilView(Inventory top) {
        return proxy(
                org.bukkit.inventory.view.AnvilView.class,
                (method, args) ->
                        "getTopInventory".equals(method.getName()) ? top : null);
    }

    private static <T extends Inventory> T itemInventory(Class<T> type, ItemStack[] slots) {
        return proxy(
                type,
                (method, args) -> {
                    if ("getItem".equals(method.getName()) && args[0] instanceof Integer slot) {
                        return slot >= 0 && slot < slots.length ? slots[slot] : null;
                    }
                    return null;
                });
    }

    private static <T> T proxy(Class<T> type, BiFunction<Method, Object[], Object> handler) {
        return type.cast(
                Proxy.newProxyInstance(
                        GachaPrizePropagationTest.class.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            if (method.getDeclaringClass() == Object.class) {
                                return switch (method.getName()) {
                                    case "toString" -> "Test" + type.getSimpleName();
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "equals" -> proxy == args[0];
                                    default -> null;
                                };
                            }
                            Object result = handler.apply(method, args == null ? new Object[0] : args);
                            if (result != null) {
                                return result;
                            }
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) {
                                return false;
                            }
                            if (returnType == int.class) {
                                return 0;
                            }
                            if (returnType == long.class) {
                                return 0L;
                            }
                            return null;
                        }));
    }

    /** ItemStack stub: real ItemStack construction needs a server-backed Registry in headless. */
    private static final class StubStack extends ItemStack {
        private final Material type;
        private final Map<NamespacedKey, Object> pdc = new HashMap<>();
        private final ItemMeta meta;
        private Component displayName;
        private List<Component> lore;

        StubStack(Material type) {
            super();
            this.type = type;
            PersistentDataContainer container =
                    proxy(
                            PersistentDataContainer.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "get" -> pdc.get(args[0]);
                                        case "has" -> pdc.containsKey(args[0]);
                                        case "set" -> {
                                            pdc.put((NamespacedKey) args[0], args[2]);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            this.meta =
                    proxy(
                            ItemMeta.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getPersistentDataContainer" -> container;
                                        case "hasDisplayName" -> displayName != null;
                                        case "displayName" -> displayName;
                                        case "hasLore" -> lore != null;
                                        case "lore" -> lore;
                                        default -> null;
                                    });
        }

        StubStack tagged() {
            pdc.put(GachaPrizePool.GACHA_PRIZE_KEY, (byte) 1);
            return this;
        }

        StubStack legacy(String name, String loreLine) {
            this.displayName = Component.text(name);
            this.lore = List.of(Component.text(loreLine));
            return this;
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
        public boolean isEmpty() {
            return false;
        }

        @Override
        public boolean hasItemMeta() {
            return true;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            return true;
        }

        @Override
        public ItemStack clone() {
            StubStack copy = new StubStack(type);
            copy.pdc.putAll(pdc);
            copy.displayName = displayName;
            copy.lore = lore;
            return copy;
        }
    }
}
