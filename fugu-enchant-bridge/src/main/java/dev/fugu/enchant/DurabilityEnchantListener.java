package dev.fugu.enchant;

import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Unbreaking: expand max durability to {@code base × (1 + soft)} and wear by original damage
 * (no RNG skip).
 */
public final class DurabilityEnchantListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;

    public DurabilityEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(PlayerItemDamageEvent event) {
        if (!config.enabled()) {
            return;
        }
        ItemStack item = event.getItem();
        int raw = EnchantLevels.level(item, Enchantment.UNBREAKING);
        if (raw <= 0) {
            return;
        }
        int soft = EnchantHands.soft(raw, config.softCap(Enchantment.UNBREAKING));
        if (soft <= 0) {
            return;
        }
        UnbreakingDurability.apply(item, soft, plugin);
        // Real durability only — undo vanilla Unbreaking chance reduction.
        int wear = Math.max(1, event.getOriginalDamage());
        event.setDamage(wear);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemMend(PlayerItemMendEvent event) {
        if (!config.enabled()) {
            return;
        }
        ItemStack item = event.getItem();
        int raw = EnchantLevels.level(item, Enchantment.MENDING);
        if (raw <= 0) {
            return;
        }
        int soft = EnchantHands.soft(raw, config.softCap(Enchantment.MENDING));
        int perXp = config.mendingRepairPerXp(soft);
        if (shouldCancelVanillaMend(perXp)) {
            event.setCancelled(true);
        }
    }

    static boolean shouldCancelVanillaMend(int perXp) {
        return perXp > 2;
    }
}
