package dev.fugu.enchant;

import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.inventory.GrindstoneInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Strips stale {@code fugu:enchant_true_*} PDC entries when disenchanting items on a grindstone
 * (High #33), restores expanded Unbreaking maxDamage back to base, clears stale Infinity use
 * budgets, propagates {@code fugu:gacha_prize}, and refreshes lore.
 */
final class GrindstoneEnchantListener implements Listener {
    private final EnchantLoreService loreService;
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;

    GrindstoneEnchantListener(EnchantLoreService loreService, EnchantBridgeConfig config) {
        this(loreService, config, loreService != null ? loreService.plugin() : null);
    }

    GrindstoneEnchantListener(
            EnchantLoreService loreService, EnchantBridgeConfig config, JavaPlugin plugin) {
        this.loreService = loreService;
        this.config = config;
        this.plugin = plugin;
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
        GrindstoneInventory inventory = event.getInventory();
        boolean changed = false;
        if (EnchantTrueLevels.hasGachaPrize(inventory.getUpperItem())
                || EnchantTrueLevels.hasGachaPrize(inventory.getLowerItem())) {
            changed |= EnchantTrueLevels.markGachaPrize(meta);
        }
        changed |= EnchantTrueLevels.pruneRemovedEnchants(meta);
        if (changed) {
            result.setItemMeta(meta);
        }
        if (plugin != null) {
            if (EnchantLevels.storedOrAppliedLevel(result, Enchantment.UNBREAKING) <= 0) {
                changed |= UnbreakingDurability.resetToBase(result, plugin);
            }
            if (EnchantLevels.storedOrAppliedLevel(result, Enchantment.INFINITY) <= 0) {
                changed |= removeIntPdc(result, InfinityUses.key(plugin));
            }
            if (EnchantLevels.storedOrAppliedLevel(result, Enchantment.BINDING_CURSE) <= 0) {
                changed |= removeIntPdc(result, BindingDeaths.key(plugin));
            }
        }
        boolean loreChanged = loreService != null && loreService.refresh(result);
        if (changed || loreChanged) {
            event.setResult(result);
        }
    }

    private static boolean removeIntPdc(ItemStack stack, NamespacedKey key) {
        if (stack == null || key == null || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null
                || !meta.getPersistentDataContainer().has(key, PersistentDataType.INTEGER)) {
            return false;
        }
        meta.getPersistentDataContainer().remove(key);
        stack.setItemMeta(meta);
        return true;
    }
}
