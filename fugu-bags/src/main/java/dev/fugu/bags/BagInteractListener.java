package dev.fugu.bags;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public final class BagInteractListener implements Listener {
    private final BagService bags;

    public BagInteractListener(BagService bags) {
        this.bags = bags;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        if (!BagItems.isBag(item)) {
            return;
        }
        if (BagProtectRules.shouldCancelInteractUseOnly(
                event.getHand(), action, event.getPlayer().isSneaking())) {
            event.setCancelled(true);
            return;
        }
        event.setCancelled(true);
        if (BagWriteGuard.refuseIfBlocked(bags.store(), () -> event.getPlayer().sendMessage(BagWriteGuard.messageFor(bags.store())))) {
            return;
        }
        bags.open(event.getPlayer(), item);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryOpen(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClick() != ClickType.RIGHT) {
            return;
        }
        InventoryType topType = event.getView().getTopInventory().getType();
        if (topType != InventoryType.CRAFTING && topType != InventoryType.PLAYER) {
            return;
        }
        if (!(event.getClickedInventory() instanceof PlayerInventory)) {
            return;
        }
        ItemStack cursor = event.getCursor();
        if (cursor != null && !cursor.getType().isAir()) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        if (!BagItems.isBag(current)) {
            return;
        }
        event.setCancelled(true);
        if (BagWriteGuard.refuseIfBlocked(bags.store(), () -> player.sendMessage(BagWriteGuard.messageFor(bags.store())))) {
            return;
        }
        bags.open(player, current);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        closeIfOpen(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent event) {
        closeIfOpen(event.getEntity());
    }

    /**
     * Idempotent post-VanishingCurse sweep: strips any remaining vanishing contents from carried
     * bags (e.g. when FuguEnchantBridge is disabled) and refreshes shell lore.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeathCurseSweep(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (player == null) {
            return;
        }
        sweepBagStacks(player.getInventory().getContents());
        sweepBagStacks(event.getDrops());
        sweepBagStacks(event.getItemsToKeep());
    }

    private void sweepBagStacks(ItemStack[] stacks) {
        if (stacks == null) {
            return;
        }
        for (ItemStack stack : stacks) {
            sweepBagStack(stack);
        }
    }

    private void sweepBagStacks(List<ItemStack> stacks) {
        if (stacks == null) {
            return;
        }
        for (ItemStack stack : stacks) {
            sweepBagStack(stack);
        }
    }

    private void sweepBagStack(ItemStack stack) {
        // B-271/LB01: stripping vanishing items deletes bag contents, so it stays off while
        // the load is incomplete (contents are kept rather than deleted without persistence).
        // B-271 §8.2: the strip is journaled and confirmed before the shell lore is refreshed;
        // on DENIED/UNKNOWN (store now blocked/held) the lore refresh is skipped as well.
        if (BagWriteGuard.isBlocked(bags.store())) {
            return;
        }
        UUID bagId = bags.instanceId(stack);
        if (bagId == null) {
            return;
        }
        BagInstance instance = bags.store().get(bagId);
        if (instance == null) {
            return;
        }
        bags.stripVanishingItemsInBag(bagId);
        if (!BagWriteGuard.isBlocked(bags.store())) {
            BagItems.refreshLore(stack, instance);
        }
    }

    private void closeIfOpen(Player player) {
        Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getHolder() instanceof BagGui.Holder holder) {
            player.closeInventory();
            BagInstance instance = bags.store().get(holder.instanceId());
            if (instance != null) {
                instance.unlockOpen(player.getUniqueId(), top);
            }
        }
    }
}
