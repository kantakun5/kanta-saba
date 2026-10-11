package dev.fugu.crafting;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Enchant-bridge replaces the whole lore list on the following tick. Restoring two ticks later
 * puts affix lines back after those enchant lines without editing that plugin.
 */
final class LoreGuardListener implements Listener {
    private static final long RESTORE_DELAY = 2L;

    private final JavaPlugin plugin;
    private final AffixItems items;

    LoreGuardListener(JavaPlugin plugin, AffixItems items) {
        this.plugin = plugin;
        this.items = items;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            later(player, RESTORE_DELAY);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            later(player, RESTORE_DELAY);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        later(event.getPlayer(), RESTORE_DELAY);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        later(event.getPlayer(), RESTORE_DELAY);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            later(player, RESTORE_DELAY);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(PlayerItemDamageEvent event) {
        later(event.getPlayer(), RESTORE_DELAY);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        later(event.getPlayer(), 22L);
    }

    private void later(Player player, long delay) {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                refresh(player);
                            }
                        },
                        delay);
    }

    private void refresh(Player player) {
        PlayerInventory inventory = player.getInventory();
        ItemStack[] contents = inventory.getStorageContents();
        for (int i = 0; i < contents.length; i++) {
            if (restore(contents[i])) {
                inventory.setItem(i, contents[i]);
            }
        }
        ItemStack[] armor = inventory.getArmorContents();
        boolean armorChanged = false;
        for (int i = 0; i < armor.length; i++) {
            if (restore(armor[i])) {
                armorChanged = true;
            }
        }
        if (armorChanged) {
            inventory.setArmorContents(armor);
        }
        ItemStack offhand = inventory.getItemInOffHand();
        if (restore(offhand)) {
            inventory.setItemInOffHand(offhand);
        }
        ItemStack cursor = player.getItemOnCursor();
        if (restore(cursor)) {
            player.setItemOnCursor(cursor);
        }
    }

    private boolean restore(ItemStack stack) {
        AffixRecord record = items.read(stack);
        if (record == null || items.matches(stack, record)) {
            return false;
        }
        items.apply(stack, record);
        return true;
    }
}
