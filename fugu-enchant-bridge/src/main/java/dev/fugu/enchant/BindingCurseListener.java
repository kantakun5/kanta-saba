package dev.fugu.enchant;

import java.util.Iterator;
import java.util.List;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Binding Curse beyond vanilla: drop / store / swap / place-consume blocked until
 * {@code max(1, soft/4)} deaths release the curse (0.25×soft). Applies to any stack carrying
 * Binding (gacha blocks, held gear, armor). Vanishing on the same stack wins on death.
 */
public final class BindingCurseListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;

    public BindingCurseListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
    }

    static boolean hasBinding(ItemStack stack) {
        return EnchantLevels.level(stack, Enchantment.BINDING_CURSE) > 0;
    }

    private int softBinding(ItemStack stack) {
        int raw = EnchantLevels.level(stack, Enchantment.BINDING_CURSE);
        return EnchantHands.soft(raw, config.softCap(Enchantment.BINDING_CURSE));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (hasBinding(event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (hasBinding(event.getMainHandItem()) || hasBinding(event.getOffHandItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!config.enabled()) {
            return;
        }
        ItemStack used =
                event.getHand() == org.bukkit.inventory.EquipmentSlot.OFF_HAND
                        ? event.getPlayer().getInventory().getItemInOffHand()
                        : event.getPlayer().getInventory().getItemInMainHand();
        if (hasBinding(used)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (hasBinding(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        ItemStack cursor = event.getCursor();

        if (hasBinding(current) && wouldRemoveFromSlot(event)) {
            event.setCancelled(true);
            return;
        }

        if (hasBinding(cursor) && wouldMoveCursorAway(event, player)) {
            event.setCancelled(true);
            return;
        }

        if (event.getClick() == ClickType.NUMBER_KEY) {
            int hotbar = event.getHotbarButton();
            ItemStack hotbarItem =
                    hotbar >= 0 && hotbar < 9 ? player.getInventory().getItem(hotbar) : null;
            if (hasBinding(current) || hasBinding(hotbarItem)) {
                event.setCancelled(true);
                return;
            }
        }

        if (event.getClick() == ClickType.SWAP_OFFHAND) {
            if (hasBinding(current) || hasBinding(player.getInventory().getItemInOffHand())) {
                event.setCancelled(true);
                return;
            }
        }

        if (event.getClick() == ClickType.DROP || event.getClick() == ClickType.CONTROL_DROP) {
            if (hasBinding(current)) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player)) {
            return;
        }
        if (hasBinding(event.getOldCursor()) || hasBinding(event.getCursor())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!config.enabled()) {
            return;
        }
        PlayerInventory inv = event.getEntity().getInventory();
        // Scan all inventory slots once (storage 0..35, armor 36..39, offhand 40) without duplicates.
        for (ItemStack slot : inv.getContents()) {
            keepBound(event, slot);
        }
    }

    private void keepBound(PlayerDeathEvent event, ItemStack stack) {
        if (!hasBinding(stack)) {
            return;
        }
        // Vanishing wins over Binding.
        if (EnchantLevels.level(stack, Enchantment.VANISHING_CURSE) > 0) {
            return;
        }
        int soft = softBinding(stack);
        ItemStack kept = stack.clone();
        int left = BindingDeaths.consumeDeath(kept, soft, plugin);
        if (left <= 0) {
            // Curse lifted — replace the cursed drop in event.getDrops() with the uncursed stack.
            replaceOrRemoveDrop(event.getDrops(), stack, kept);
            return;
        }
        if (replaceOrRemoveDrop(event.getDrops(), stack, null)) {
            event.getItemsToKeep().add(kept);
        }
    }

    /**
     * Removes or replaces {@code original} from {@code drops} matching both item similarity and
     * exact stack amount first (falling back to multi-stack deduction only if stacks were merged or
     * split). Prevents a 1-count stack from wiping a 64-count stack or duplicating items.
     */
    static boolean replaceOrRemoveDrop(
            List<ItemStack> drops, ItemStack original, ItemStack replacement) {
        if (drops == null || original == null || original.getAmount() <= 0) {
            return false;
        }
        for (int i = 0; i < drops.size(); i++) {
            ItemStack drop = drops.get(i);
            if (drop != null
                    && drop.getAmount() == original.getAmount()
                    && drop.isSimilar(original)) {
                if (replacement != null) {
                    drops.set(i, replacement);
                } else {
                    drops.remove(i);
                }
                return true;
            }
        }
        int needed = original.getAmount();
        int available = 0;
        for (ItemStack drop : drops) {
            if (drop != null && drop.isSimilar(original)) {
                available += drop.getAmount();
            }
        }
        if (available < needed) {
            return false;
        }
        Iterator<ItemStack> it = drops.iterator();
        while (it.hasNext() && needed > 0) {
            ItemStack drop = it.next();
            if (drop == null || !drop.isSimilar(original)) {
                continue;
            }
            int amt = drop.getAmount();
            if (amt <= needed) {
                needed -= amt;
                it.remove();
            } else {
                drop.setAmount(amt - needed);
                needed = 0;
            }
        }
        if (replacement != null) {
            drops.add(replacement);
        }
        return true;
    }

    private static boolean wouldRemoveFromSlot(InventoryClickEvent event) {
        ClickType click = event.getClick();
        if (click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT) {
            return true;
        }
        if (click == ClickType.DROP || click == ClickType.CONTROL_DROP) {
            return true;
        }
        if (click == ClickType.NUMBER_KEY) {
            return true;
        }
        if (click == ClickType.SWAP_OFFHAND) {
            return true;
        }
        if (click == ClickType.LEFT || click == ClickType.RIGHT || click == ClickType.DOUBLE_CLICK) {
            return true;
        }
        return event.getAction().name().contains("MOVE")
                || event.getAction().name().contains("PICKUP")
                || event.getAction().name().contains("HOTBAR")
                || event.getAction().name().contains("DROP")
                || event.getAction().name().contains("SWAP");
    }

    private static boolean wouldMoveCursorAway(InventoryClickEvent event, Player player) {
        if (event.getClickedInventory() == null) {
            return false;
        }
        return event.getSlotType() != InventoryType.SlotType.OUTSIDE;
    }
}
