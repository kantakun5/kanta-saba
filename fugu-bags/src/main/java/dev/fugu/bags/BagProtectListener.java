package dev.fugu.bags;

import org.bukkit.entity.Allay;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/** Filled bags cannot enter chests, hoppers, frames, or other containers (D-036). Empty bags can. */
public final class BagProtectListener implements Listener {
    private final java.util.function.Predicate<ItemStack> filledBagCheck;

    public BagProtectListener(BagService bags) {
        this(bags::isFilledBag);
    }

    BagProtectListener(java.util.function.Predicate<ItemStack> filledBagCheck) {
        this.filledBagCheck = filledBagCheck;
    }

    private boolean isFilledBag(ItemStack stack) {
        return filledBagCheck.test(stack);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof BagGui.Holder) {
            return;
        }
        if (isPlayerTop(top)) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        ItemStack cursor = event.getCursor();
        Inventory clicked = event.getClickedInventory();
        InventoryAction action = event.getAction();
        if (event.isShiftClick()
                && clicked instanceof PlayerInventory
                && isFilledBag(current)) {
            deny(event, player);
            return;
        }
        if (clicked != null
                && clicked.equals(top)
                && isFilledBag(cursor)
                && action != InventoryAction.PICKUP_ALL
                && action != InventoryAction.PICKUP_HALF
                && action != InventoryAction.PICKUP_ONE
                && action != InventoryAction.PICKUP_SOME) {
            deny(event, player);
            return;
        }
        if (event.getClick().isKeyboardClick()) {
            if (clicked instanceof PlayerInventory && isFilledBag(current)) {
                deny(event, player);
                return;
            }
            if (clicked != null && clicked.equals(top)) {
                int hotbar = event.getHotbarButton();
                if (hotbar >= 0 && isFilledBag(player.getInventory().getItem(hotbar))) {
                    deny(event, player);
                    return;
                }
                if (event.getClick() == ClickType.SWAP_OFFHAND
                        && isFilledBag(player.getInventory().getItemInOffHand())) {
                    deny(event, player);
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof BagGui.Holder || isPlayerTop(top)) {
            return;
        }
        if (!isFilledBag(event.getOldCursor())) {
            return;
        }
        int topSize = top.getSize();
        for (int slot : event.getRawSlots()) {
            if (slot < topSize) {
                deny(event, player);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHopperMove(InventoryMoveItemEvent event) {
        if (isFilledBag(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHopperPickup(InventoryPickupItemEvent event) {
        if (isFilledBag(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFrame(PlayerInteractEntityEvent event) {
        if (!isItemHoldingEntity(event.getRightClicked())) {
            return;
        }
        ItemStack hand =
                event.getHand() == EquipmentSlot.OFF_HAND
                        ? event.getPlayer().getInventory().getItemInOffHand()
                        : event.getPlayer().getInventory().getItemInMainHand();
        if (isFilledBag(hand)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§c中身入りバッグは額縁などへ置けません");
        }
    }

    static boolean isItemHoldingEntity(Entity entity) {
        return entity instanceof ItemFrame || entity instanceof ArmorStand || entity instanceof Allay;
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        // Players may pick up filled bags. Non-players (hopper minecart via this path) skip.
        if (!(event.getEntity() instanceof Player) && isFilledBag(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    private static boolean isPlayerTop(Inventory top) {
        InventoryType type = top.getType();
        return type == InventoryType.CRAFTING || type == InventoryType.PLAYER || top instanceof PlayerInventory;
    }

    private static void deny(org.bukkit.event.Cancellable event, Player player) {
        event.setCancelled(true);
        player.sendMessage("§c中身入りバッグはチェスト等に入れられません（空なら可）");
    }
}
