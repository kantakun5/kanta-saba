package dev.fugu.enchant;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;

/** Keeps enchanted items stamped with always-on condensed Bridge stats in lore. */
public final class EnchantLoreListener implements Listener {
    private final EnchantLoreService lore;
    private final JavaPlugin plugin;

    public EnchantLoreListener(EnchantLoreService lore, JavaPlugin plugin) {
        this.lore = lore;
        this.plugin = plugin;
    }

    public void start() {
        // no polling — lore is always-on and only rewritten when enchants/sig change
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            ItemStack item = event.getItem();
                            if (lore.refresh(item)) {
                                Player player = event.getPlayer();
                                replaceHeldStack(player, item);
                            }
                        });
    }

    private static void replaceHeldStack(Player player, ItemStack item) {
        ItemStack main = player.getInventory().getItemInMainHand();
        if (main != null && main.isSimilar(item)) {
            player.getInventory().setItemInMainHand(item);
            return;
        }
        ItemStack off = player.getInventory().getItemInOffHand();
        if (off != null && off.isSimilar(item)) {
            player.getInventory().setItemInOffHand(item);
            return;
        }
        ItemStack[] armor = player.getInventory().getArmorContents();
        boolean changed = false;
        for (int i = 0; i < armor.length; i++) {
            if (armor[i] != null && armor[i].isSimilar(item)) {
                armor[i] = item;
                changed = true;
            }
        }
        if (changed) {
            player.getInventory().setArmorContents(armor);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(plugin, () -> refreshPlayer(event.getPlayer()), 20L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshPlayer(player));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            Player player = event.getPlayer();
                            lore.refresh(player.getInventory().getItem(event.getNewSlot()));
                            lore.refresh(player.getInventory().getItemInOffHand());
                        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            lore.refresh(event.getMainHandItem());
                            lore.refresh(event.getOffHandItem());
                        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshPlayer(player));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshPlayer(player));
    }

    void refreshPlayer(Player player) {
        if (player == null || !player.isOnline() || !lore.enabled()) {
            return;
        }
        PlayerInventory inv = player.getInventory();
        boolean changed = false;
        ItemStack[] contents = inv.getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack stack = contents[i];
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            if (lore.refresh(stack)) {
                inv.setItem(i, stack);
                changed = true;
            }
        }
        ItemStack[] armor = inv.getArmorContents();
        boolean armorChanged = false;
        for (ItemStack stack : armor) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            if (lore.refresh(stack)) {
                armorChanged = true;
            }
        }
        if (armorChanged) {
            inv.setArmorContents(armor);
            changed = true;
        }
        ItemStack off = inv.getItemInOffHand();
        if (lore.refresh(off)) {
            inv.setItemInOffHand(off);
            changed = true;
        }
        if (changed) {
            player.updateInventory();
        }
    }
}
