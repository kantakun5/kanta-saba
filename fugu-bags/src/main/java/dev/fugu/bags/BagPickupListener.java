package dev.fugu.bags;

import org.bukkit.Sound;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.inventory.ItemStack;

/**
 * If a carried bag already holds that item type, world pickups go into the bag first
 * (even when the inventory is full).
 */
public final class BagPickupListener implements Listener {
    private final BagService bags;

    public BagPickupListener(BagService bags) {
        this.bags = bags;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        // BUG-004 / P-024: defence in depth. Bukkit already skips cancelled events for this
        // handler, but the guard keeps a direct call (or a future priority change) from siphoning
        // an item that another plugin already cancelled.
        if (event == null || event.isCancelled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        Item entity = event.getItem();
        ItemStack stack = entity.getItemStack();
        if (stack == null || stack.getType().isAir() || BagItems.cannotDeposit(stack)) {
            return;
        }
        long accepted = bags.autoDeposit(player, stack);
        if (accepted <= 0L) {
            return;
        }
        int left = stack.getAmount() - (int) accepted;
        event.setCancelled(true);
        if (left <= 0) {
            entity.remove();
        } else {
            ItemStack remain = stack.clone();
            remain.setAmount(left);
            entity.setItemStack(remain);
            entity.setPickupDelay(2);
        }
        bags.refreshCarriedShells(player);
        player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.25f, 1.4f);
    }
}
