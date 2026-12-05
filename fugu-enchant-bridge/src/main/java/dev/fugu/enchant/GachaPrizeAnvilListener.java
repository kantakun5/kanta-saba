package dev.fugu.enchant;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Propagates {@code fugu:gacha_prize} whenever either anvil input carries it, preventing tag
 * stripping via combining a gacha item/book onto a vanilla base item.
 */
final class GachaPrizeAnvilListener implements Listener {
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        ItemStack result = event.getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        AnvilInventory inventory = event.getInventory();
        ItemStack first = inventory.getFirstItem();
        ItemStack second = inventory.getSecondItem();
        if (!EnchantTrueLevels.hasGachaPrize(first) && !EnchantTrueLevels.hasGachaPrize(second)) {
            return;
        }
        ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            return;
        }
        if (EnchantTrueLevels.markGachaPrize(meta)) {
            result.setItemMeta(meta);
            event.setResult(result);
        }
    }
}
