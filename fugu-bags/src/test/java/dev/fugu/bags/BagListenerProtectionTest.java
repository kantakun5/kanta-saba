package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.entity.Allay;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

/** Regression tests for BUG-004, BUG-019, BUG-020, BUG-074. */
class BagListenerProtectionTest {
    private static final class MarkerStack extends ItemStack {
        private final Material type;
        private final boolean filledBag;

        MarkerStack(Material type, boolean filledBag) {
            this.type = type;
            this.filledBag = filledBag;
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
            return false;
        }

        @Override
        public org.bukkit.inventory.meta.ItemMeta getItemMeta() {
            return null;
        }

        @Override
        public ItemStack clone() {
            return new MarkerStack(type, filledBag);
        }
    }

    @Test
    void bagPickupListenerIgnoresCancelledEvents() throws Exception {
        Method m = BagPickupListener.class.getMethod("onPickup", EntityPickupItemEvent.class);
        EventHandler ann = m.getAnnotation(EventHandler.class);
        assertTrue(ann != null && ann.ignoreCancelled(), "BagPickupListener must set ignoreCancelled = true");

        // P-024: prove the behaviour, not just the annotation. A cancelled pickup must not reach
        // BagService.autoDeposit and must not remove/shrink the dropped item entity. The stubs
        // raise if the handler touches them at all, so any regression fails loudly.
        BagPickupListener listener = new BagPickupListener(new BagService(null, null));
        PickupHarness harness = new PickupHarness();

        EntityPickupItemEvent cancelled =
                new EntityPickupItemEvent(harness.player, harness.item, 0);
        cancelled.setCancelled(true);
        listener.onPickup(cancelled);

        assertTrue(cancelled.isCancelled());
        assertEquals(0, harness.itemStackReads.get(), "cancelled pickup must not inspect the item stack");
        assertEquals(0, harness.autoDepositCalls.get(), "cancelled pickup must not auto-deposit");
        assertEquals(0, harness.itemRemoves.get(), "cancelled pickup must not remove the entity");
        assertEquals(0, harness.itemWrites.get(), "cancelled pickup must not rewrite the entity stack");
        assertEquals(0, harness.sounds.get(), "cancelled pickup must not play the pickup sound");

        // A non-cancelled pickup by a non-player still runs through the handler (guard is not
        // over-broad); it exits at the entity-type check without touching the item.
        org.bukkit.entity.LivingEntity mob =
                (org.bukkit.entity.LivingEntity)
                        Proxy.newProxyInstance(
                                org.bukkit.entity.LivingEntity.class.getClassLoader(),
                                new Class<?>[] {org.bukkit.entity.LivingEntity.class},
                                (p, method, args) -> defaultValue(method.getReturnType()));
        EntityPickupItemEvent live = new EntityPickupItemEvent(mob, harness.item, 0);
        listener.onPickup(live);
        assertFalse(live.isCancelled());
        assertEquals(0, harness.itemStackReads.get(), "non-player pickup must not read the item stack");
        assertEquals(0, harness.itemRemoves.get(), "nothing was stored, so the entity stays");
    }

    @Test
    void numberKeyAndSwapOffhandIntoTopContainerBlockFilledBags() {
        MarkerStack filledBag = new MarkerStack(Material.BUNDLE, true);
        MarkerStack emptyAir = new MarkerStack(Material.AIR, false);
        BagProtectListener listener = new BagProtectListener(s -> s instanceof MarkerStack ms && ms.filledBag);

        Inventory chestTop = proxyInventory(Inventory.class, InventoryType.CHEST, 27, null, null);
        PlayerInventory playerInv = proxyPlayerInventory(filledBag, filledBag, 3);
        Player player = proxyPlayer(playerInv);
        InventoryView view = proxyView(player, chestTop, playerInv, emptyAir);

        // NUMBER_KEY hovering top chest slot 0 with filled bag in hotbar slot 3
        InventoryClickEvent numKey =
                new InventoryClickEvent(
                        view,
                        InventoryType.SlotType.CONTAINER,
                        0,
                        ClickType.NUMBER_KEY,
                        InventoryAction.HOTBAR_SWAP,
                        3);
        listener.onClick(numKey);
        assertTrue(numKey.isCancelled(), "NUMBER_KEY into chest must block filled bag in hotbar");

        // SWAP_OFFHAND hovering top chest slot 0 with filled bag in offhand
        InventoryClickEvent swapOff =
                new InventoryClickEvent(
                        view,
                        InventoryType.SlotType.CONTAINER,
                        0,
                        ClickType.SWAP_OFFHAND,
                        InventoryAction.HOTBAR_SWAP);
        listener.onClick(swapOff);
        assertTrue(swapOff.isCancelled(), "SWAP_OFFHAND into chest must block filled bag in offhand");
    }

    @Test
    void onFrameChecksEventHandAndOnlyBlocksItemHoldingEntities() {
        MarkerStack filledBag = new MarkerStack(Material.BUNDLE, true);
        MarkerStack stick = new MarkerStack(Material.STICK, false);
        BagProtectListener listener = new BagProtectListener(s -> s instanceof MarkerStack ms && ms.filledBag);

        // Main hand has stick, offhand has filled bag
        PlayerInventory inv = proxyPlayerInventory(stick, filledBag, -1);
        Player player = proxyPlayer(inv);

        ItemFrame frame = proxyEntity(ItemFrame.class);
        ArmorStand stand = proxyEntity(ArmorStand.class);
        Allay allay = proxyEntity(Allay.class);
        Villager villager = proxyEntity(Villager.class);

        // Offhand filled bag on ItemFrame -> cancelled (BUG-020)
        PlayerInteractEntityEvent offhandFrame =
                new PlayerInteractEntityEvent(player, frame, EquipmentSlot.OFF_HAND);
        listener.onFrame(offhandFrame);
        assertTrue(offhandFrame.isCancelled(), "Offhand filled bag into ItemFrame must be cancelled");

        // Main hand stick on ItemFrame -> allowed
        PlayerInteractEntityEvent mainStickFrame =
                new PlayerInteractEntityEvent(player, frame, EquipmentSlot.HAND);
        listener.onFrame(mainStickFrame);
        assertFalse(mainStickFrame.isCancelled(), "Mainhand stick on ItemFrame must stay allowed");

        // Offhand filled bag on ArmorStand & Allay -> cancelled
        PlayerInteractEntityEvent offStand =
                new PlayerInteractEntityEvent(player, stand, EquipmentSlot.OFF_HAND);
        listener.onFrame(offStand);
        assertTrue(offStand.isCancelled());

        PlayerInteractEntityEvent offAllay =
                new PlayerInteractEntityEvent(player, allay, EquipmentSlot.OFF_HAND);
        listener.onFrame(offAllay);
        assertTrue(offAllay.isCancelled());

        // Filled bag on Villager -> NOT cancelled (BUG-074)
        PlayerInteractEntityEvent bagOnVillager =
                new PlayerInteractEntityEvent(player, villager, EquipmentSlot.OFF_HAND);
        listener.onFrame(bagOnVillager);
        assertFalse(bagOnVillager.isCancelled(), "Villager interaction must not be cancelled when holding filled bag");
    }

    @SuppressWarnings("unchecked")
    private static <T extends Entity> T proxyEntity(Class<T> iface) {
        return (T) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] {iface}, (p, m, a) -> defaultValue(m.getReturnType()));
    }

    /** World-less stubs for a player picking up a dropped item (P-024). */
    private static final class PickupHarness {
        final AtomicInteger autoDepositCalls = new AtomicInteger();
        final AtomicInteger itemStackReads = new AtomicInteger();
        final AtomicInteger itemRemoves = new AtomicInteger();
        final AtomicInteger itemWrites = new AtomicInteger();
        final AtomicInteger sounds = new AtomicInteger();
        final Item item;
        final Player player;

        PickupHarness() {
            item =
                    (Item)
                            Proxy.newProxyInstance(
                                    Item.class.getClassLoader(),
                                    new Class<?>[] {Item.class},
                                    (p, m, a) ->
                                            switch (m.getName()) {
                                                case "getItemStack" -> {
                                                    itemStackReads.incrementAndGet();
                                                    throw new AssertionError(
                                                            "cancelled pickup must not read the item stack");
                                                }
                                                case "remove" -> {
                                                    itemRemoves.incrementAndGet();
                                                    yield null;
                                                }
                                                case "setItemStack" -> {
                                                    itemWrites.incrementAndGet();
                                                    yield null;
                                                }
                                                default -> defaultValue(m.getReturnType());
                                            });
            player =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (p, m, a) ->
                                            switch (m.getName()) {
                                                case "getUniqueId" -> UUID.randomUUID();
                                                case "isOnline" -> true;
                                                case "getOpenInventory" -> {
                                                    autoDepositCalls.incrementAndGet();
                                                    throw new AssertionError(
                                                            "cancelled pickup must not auto-deposit");
                                                }
                                                case "playSound" -> {
                                                    sounds.incrementAndGet();
                                                    yield null;
                                                }
                                                default -> defaultValue(m.getReturnType());
                                            });
        }
    }

    private static Inventory proxyInventory(Class<?> iface, InventoryType type, int size, ItemStack main, ItemStack off) {
        return (Inventory) Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[] {iface},
                (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getType" -> type;
                        case "getSize" -> size;
                        case "getHolder" -> null;
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> defaultValue(method.getReturnType());
                    };
                });
    }

    private static PlayerInventory proxyPlayerInventory(ItemStack main, ItemStack off, int hotbarBagSlot) {
        return (PlayerInventory) Proxy.newProxyInstance(
                PlayerInventory.class.getClassLoader(),
                new Class<?>[] {PlayerInventory.class},
                (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getItemInMainHand" -> main;
                        case "getItemInOffHand" -> off;
                        case "getItem" -> (args != null && args.length == 1 && args[0] instanceof Integer slot && slot == hotbarBagSlot)
                                ? main
                                : new MarkerStack(Material.AIR, false);
                        case "getType" -> InventoryType.PLAYER;
                        case "getSize" -> 36;
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> defaultValue(method.getReturnType());
                    };
                });
    }

    private static Player proxyPlayer(PlayerInventory inv) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getInventory" -> inv;
                        case "getItemOnCursor" -> new MarkerStack(Material.AIR, false);
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> defaultValue(method.getReturnType());
                    };
                });
    }

    private static InventoryView proxyView(Player player, Inventory top, PlayerInventory bottom, ItemStack slotItem) {
        return (InventoryView) Proxy.newProxyInstance(
                InventoryView.class.getClassLoader(),
                new Class<?>[] {InventoryView.class},
                (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getPlayer" -> player;
                        case "getTopInventory" -> top;
                        case "getBottomInventory" -> bottom;
                        case "getInventory" -> {
                            int raw = (Integer) args[0];
                            yield raw < top.getSize() ? top : bottom;
                        }
                        case "convertSlot" -> (Integer) args[0];
                        case "getItem" -> slotItem;
                        case "getCursor" -> new MarkerStack(Material.AIR, false);
                        case "getType" -> top.getType();
                        case "getViewers" -> List.of(player);
                        default -> defaultValue(method.getReturnType());
                    };
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0d;
        if (type == float.class) return 0.0f;
        return null;
    }
}
