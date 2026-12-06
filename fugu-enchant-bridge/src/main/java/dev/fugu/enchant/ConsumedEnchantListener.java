package dev.fugu.enchant;

import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Food/potion enchants stay on the player until death or a milk bucket. {@link
 * ConsumedEnchantStore} keeps them in player PDC and {@link EnchantHands} merges them into every
 * effect calculation.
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
        ItemStack item = event.getItem();
        if (item != null && item.getType() == Material.MILK_BUCKET) {
            // Milk cleanses instead of granting: never store the bucket's own enchants.
            int cleared = ConsumedEnchantStore.clearReturningCount(event.getPlayer());
            if (cleared > 0) {
                event.getPlayer().sendMessage(milkCleanseMessage(cleared));
            }
            return;
        }
        ConsumedEnchantStore.addAll(event.getPlayer(), item);
    }

    /** Japanese confirmation shown when milk removed at least one consumed enchant. */
    static String milkCleanseMessage(int cleared) {
        return "牛乳を飲んで、食べ物・ポーションのエンチャント効果を解除しました（" + cleared + " 種）";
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
