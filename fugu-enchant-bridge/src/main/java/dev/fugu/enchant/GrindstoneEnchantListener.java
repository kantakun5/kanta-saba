package dev.fugu.enchant;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Strips stale {@code fugu:enchant_true_*} PDC entries when disenchanting items on a grindstone
 * (High #33), keeping only keys for any remaining enchantments (such as curses) and refreshing
 * lore.
 */
final class GrindstoneEnchantListener implements Listener {
    private final EnchantLoreService loreService;
    private final EnchantBridgeConfig config;

    GrindstoneEnchantListener(EnchantLoreService loreService, EnchantBridgeConfig config) {
        this.loreService = loreService;
        this.config = config;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        if (config != null && !config.enabled()) {
            return;
        }
        ItemStack result = event.getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            return;
        }
        boolean changed = EnchantTrueLevels.pruneRemovedEnchants(meta);
        if (changed) {
            result.setItemMeta(meta);
        }
        boolean loreChanged = loreService != null && loreService.refresh(result);
        if (changed || loreChanged) {
            event.setResult(result);
        }
    }
}
