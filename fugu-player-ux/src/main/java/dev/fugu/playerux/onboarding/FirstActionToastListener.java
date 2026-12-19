package dev.fugu.playerux.onboarding;

import org.bukkit.Bukkit;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * First-action toast triggers (MONITOR, ignoreCancelled). Availability is gated on the real
 * plugin being enabled (plus the external Jobs {@code jobs} command for mining) and restricted
 * raid/hunt worlds never propose a toast. The service enforces the lifetime bit, the pending
 * slot and the 3s interval.
 */
public final class FirstActionToastListener implements Listener {

    private final OnboardingService service;

    public FirstActionToastListener(OnboardingService service) {
        this.service = service;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        trigger(event.getPlayer(), FirstActionToasts.ID_MINING);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        if (event.getView().getType() != InventoryType.WORKBENCH) {
            return;
        }
        if (event.getRecipe() == null) {
            return;
        }
        ItemStack result = event.getRecipe().getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        if (event.getWhoClicked() instanceof Player player) {
            trigger(player, FirstActionToasts.ID_CRAFT);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        HumanEntity who = event.getPlayer();
        if (!(who instanceof Player player)) {
            return;
        }
        int toastId =
                switch (event.getInventory().getType()) {
                    case ANVIL -> FirstActionToasts.ID_ANVIL;
                    case BREWING -> FirstActionToasts.ID_BREWING;
                    case FURNACE, SMOKER -> FirstActionToasts.ID_COOKING;
                    default -> -1;
                };
        if (toastId >= 0) {
            trigger(player, toastId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH) {
            return;
        }
        trigger(event.getPlayer(), FirstActionToasts.ID_FISHING);
    }

    private void trigger(Player player, int toastId) {
        if (player == null || !player.isOnline() || !service.enabled()) {
            return;
        }
        if (QuickActionValidator.isRestrictedWorldName(player.getWorld().getName())) {
            return;
        }
        if (!available(toastId)) {
            return;
        }
        service.tryOfferToast(player.getUniqueId(), toastId);
    }

    static boolean available(int toastId) {
        Plugin plugin = Bukkit.getPluginManager().getPlugin(FirstActionToasts.pluginName(toastId));
        if (plugin == null || !plugin.isEnabled()) {
            return false;
        }
        if (FirstActionToasts.requiresJobsCommand(toastId)) {
            return Bukkit.getPluginCommand("jobs") != null;
        }
        return true;
    }
}
