package dev.fugu.enchant;

import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Food/potion enchants stay on the player until death. {@link ConsumedEnchantStore} keeps them in
 * player PDC and {@link EnchantHands} merges them into every effect calculation.
 */
public final class ConsumedEnchantListener implements Listener {
    private final EnchantBridgeConfig config;

    public ConsumedEnchantListener(EnchantBridgeConfig config) {
        this.config = config;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (!config.enabled()) {
            return;
        }
        ItemStack replacement = event.getReplacement();
        boolean replacementHasInfinity =
                replacement != null && EnchantLevels.level(replacement, Enchantment.INFINITY) > 0;
        if (!shouldAbsorbConsumed(replacementHasInfinity)) {
            return;
        }
        ConsumedEnchantStore.addAll(event.getPlayer(), event.getItem());
    }

    static boolean shouldAbsorbConsumed(boolean replacementHasInfinity) {
        return !replacementHasInfinity;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        ConsumedEnchantStore.clear(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        ConsumedEnchantStore.warm(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        ConsumedEnchantStore.unload(event.getPlayer());
    }
}
