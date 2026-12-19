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

/**
 * Keeps enchanted items stamped with always-on condensed Bridge stats in lore.
 *
 * <p>B-243a coordination with BetterMending: every delayed task re-evaluates at execution time.
 * The applying target slot (matched by individual fingerprint) is suppressed while a BetterMending
 * operation is in its window; any other slot actually rewritten notifies {@link
 * BetterMendingListener#notifyExternalItemMutation} so the reservation's mutation sequence
 * invalidates correctly.
 */
public final class EnchantLoreListener implements Listener {
    private final EnchantLoreService lore;
    private final JavaPlugin plugin;
    private volatile BetterMendingListener betterMending;

    public EnchantLoreListener(EnchantLoreService lore, JavaPlugin plugin) {
        this.lore = lore;
        this.plugin = plugin;
    }

    /** Injects the BetterMending listener created later during enable (may be called once). */
    public void setBetterMendingListener(BetterMendingListener betterMending) {
        this.betterMending = betterMending;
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
                            Player player = event.getPlayer();
                            if (player == null || !player.isOnline()) {
                                return;
                            }
                            ItemStack damaged = event.getItem();
                            int slot = findDamageSlot(player, damaged);
                            if (slot >= 0) {
                                refreshSlot(player, slot, player.getInventory().getItem(slot));
                                return;
                            }
                            // Ambiguous/no exact slot: rewrite the event item (never suppress),
                            // then notify so any in-flight reservation invalidates.
                            if (lore.refresh(damaged)) {
                                replaceHeldStack(player, damaged);
                                notifyExternal(player.getUniqueId());
                            }
                        });
    }

    /**
     * Finds the unique candidate slot ({@code held, 40, 36..39}) whose individual fingerprint
     * matches the damaged item. Returns -1 when there is no unique match (twin stacks included).
     */
    private static int findDamageSlot(Player player, ItemStack damaged) {
        if (player == null || damaged == null || damaged.getType().isAir()) {
            return -1;
        }
        String target;
        try {
            target = EnchantPdcIntegrityValidator.individualFingerprint(damaged);
        } catch (RuntimeException e) {
            return -1;
        }
        if (target.isEmpty()) {
            return -1;
        }
        PlayerInventory inv = player.getInventory();
        int[] candidates = {inv.getHeldItemSlot(), 40, 36, 37, 38, 39};
        int found = -1;
        for (int slot : candidates) {
            ItemStack current = inv.getItem(slot);
            if (current == null || current.getType().isAir()) {
                continue;
            }
            String fp;
            try {
                fp = EnchantPdcIntegrityValidator.individualFingerprint(current);
            } catch (RuntimeException e) {
                continue;
            }
            if (target.equals(fp)) {
                if (found >= 0) {
                    return -1; // twin ambiguity: never suppress
                }
                found = slot;
            }
        }
        return found;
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
                            int heldSlot = player.getInventory().getHeldItemSlot();
                            refreshSlot(player, heldSlot, player.getInventory().getItem(heldSlot));
                            refreshSlot(player, 40, player.getInventory().getItemInOffHand());
                        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            Player player = event.getPlayer();
                            int heldSlot = player.getInventory().getHeldItemSlot();
                            refreshSlot(player, heldSlot, player.getInventory().getItemInMainHand());
                            refreshSlot(player, 40, player.getInventory().getItemInOffHand());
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

    /**
     * Refreshes one inventory slot unless it is the BetterMending applying target right now.
     * Notifies the mutation sequence only when a rewrite actually happens outside the window.
     */
    boolean refreshSlot(Player player, int invSlot, ItemStack stack) {
        if (player == null || stack == null || stack.getType().isAir()) {
            return false;
        }
        BetterMendingListener mending = betterMending;
        if (mending != null) {
            String fp;
            try {
                fp = EnchantPdcIntegrityValidator.fingerprintCore(stack);
            } catch (RuntimeException e) {
                fp = "";
            }
            if (!fp.isEmpty() && mending.isApplyingTarget(player.getUniqueId(), invSlot, fp)) {
                return false;
            }
        }
        boolean changed = lore.refresh(stack);
        if (changed) {
            // Set the (possibly mutated in place) stack back for armor/offhand safety.
            if (invSlot == 40) {
                player.getInventory().setItemInOffHand(stack);
            } else if (invSlot >= 36 && invSlot <= 39) {
                player.getInventory().setItem(invSlot, stack);
            }
            notifyExternal(player.getUniqueId());
        }
        return changed;
    }

    private void notifyExternal(java.util.UUID playerId) {
        BetterMendingListener mending = betterMending;
        if (mending != null && playerId != null) {
            mending.notifyExternalItemMutation(playerId);
        }
    }

    void refreshPlayer(Player player) {
        if (player == null || !player.isOnline() || !lore.enabled()) {
            return;
        }
        PlayerInventory inv = player.getInventory();
        boolean changed = false;
        for (int invSlot = 0; invSlot <= 35; invSlot++) {
            ItemStack stack = inv.getItem(invSlot);
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            if (refreshSlot(player, invSlot, stack)) {
                inv.setItem(invSlot, stack);
                changed = true;
            }
        }
        for (int invSlot = 36; invSlot <= 39; invSlot++) {
            ItemStack stack = inv.getItem(invSlot);
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            if (refreshSlot(player, invSlot, stack)) {
                inv.setItem(invSlot, stack);
                changed = true;
            }
        }
        ItemStack off = inv.getItemInOffHand();
        if (off != null && !off.getType().isAir() && refreshSlot(player, 40, off)) {
            inv.setItemInOffHand(off);
            changed = true;
        }
        if (changed) {
            player.updateInventory();
        }
    }
}
