package dev.fugu.bags;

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
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        // No auto-suction into bags inside the raid boundary (B-257 §2): the pickup itself is
        // left to the normal path instead of being cancelled, and bag contents stay unchanged.
        if (BagBoundaryRules.shouldDenyNewOperation(player)) {
            return;
        }
        Item entity = event.getItem();
        ItemStack stack = entity.getItemStack();
        // BagItems.cannotDeposit checks bags, nested containers, and BagCurseRules.hasBindingOrVanishingCurse.
        if (stack == null || BagCurseRules.isAir(stack.getType()) || BagItems.cannotDeposit(stack)) {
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
        PlayerFit.playPickupSound(player, 0.25f, 1.4f);
    }
}
