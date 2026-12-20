package dev.fugu.bags;

import java.util.logging.Level;
import org.bukkit.Bukkit;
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
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        // B-271/LB01: while blocked, leave the event untouched so vanilla pickup into the
        // player's own inventory proceeds normally and no item is lost into an unsavable bag.
        // B-271 §8.2: the ground reduction (entity remove / stack shrink) now runs inside the
        // journaled autoDeposit effect and is verified against the bag gain before CONFIRMED,
        // so this listener never removes from the world after confirmation (no double
        // removal, and no crash window where a confirmed bag gain coexists with the ground
        // item).
        // B-271追加: the detailed outcome drives the event. DENIED (including the service-side
        // no-candidate/no-room fast path, which appends no journal and saves nothing) leaves
        // the event untouched for vanilla pickup. UNKNOWN cancels the event so the same ground
        // item cannot also be picked up vanilla-side on top of the unconfirmed bag gain, and
        // shows the held message instead of any success feedback.
        if (BagWriteGuard.isBlocked(bags.store())) {
            return;
        }
        Item entity = event.getItem();
        ItemStack stack = entity.getItemStack();
        // BagItems.cannotDeposit checks bags, nested containers, and BagCurseRules.hasBindingOrVanishingCurse.
        if (stack == null || BagCurseRules.isAir(stack.getType()) || BagItems.cannotDeposit(stack)) {
            return;
        }
        BagService.AutoDepositResult result =
                bags.autoDepositDetailed(player, stack, new EntityGroundItem(entity, stack));
        switch (result.outcome()) {
            case CONFIRMED -> {
                if (result.taken() <= 0L) {
                    return;
                }
                // CONFIRMED: the ground side was already reduced by exactly `taken` inside the
                // effect. Cancelling only stops the vanilla pickup of any remainder (a partial
                // fill leaves the rest on the ground); the world entity is not touched again.
                event.setCancelled(true);
                bags.refreshCarriedShells(player);
                player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.25f, 1.4f);
            }
            case UNKNOWN -> {
                event.setCancelled(true);
                player.sendMessage(BagWriteGuard.HELD_MESSAGE);
                try {
                    Bukkit.getLogger()
                            .log(
                                    Level.WARNING,
                                    "Bag pickup auto-deposit outcome unknown; pickup cancelled and held for manual reconciliation");
                } catch (RuntimeException | LinkageError ignored) {
                    // Logging must never undo the cancellation above.
                }
            }
            case DENIED -> {
                // Provably nothing moved into a bag: vanilla pickup proceeds as before.
                return;
            }
        }
    }

    /**
     * Ground-side handle over the world item entity: a full take removes the entity, a partial
     * take shrinks its stack to the remainder. The reported amount is read back from this
     * handle's own tracked state, so the service verifier compares the actual reduction
     * against the bag gain instead of trusting the removal call.
     */
    private static final class EntityGroundItem implements BagService.GroundItemHandle {
        private final Item entity;
        private final ItemStack template;
        private int currentAmount;
        private boolean removed;

        EntityGroundItem(Item entity, ItemStack stack) {
            this.entity = entity;
            this.template = stack.clone();
            this.currentAmount = stack.getAmount();
        }

        @Override
        public int currentAmount() {
            return removed ? 0 : currentAmount;
        }

        @Override
        public boolean reduceBy(long taken) {
            if (taken < 0L || taken > currentAmount || removed) {
                return false;
            }
            if (taken == 0L) {
                return true;
            }
            if (taken >= currentAmount) {
                entity.remove();
                removed = true;
                currentAmount = 0;
                return true;
            }
            int left = (int) (currentAmount - taken);
            ItemStack remain = template.clone();
            remain.setAmount(left);
            entity.setItemStack(remain);
            entity.setPickupDelay(2);
            currentAmount = left;
            return true;
        }
    }
}
