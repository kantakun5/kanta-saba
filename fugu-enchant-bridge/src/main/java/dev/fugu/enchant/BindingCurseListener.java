package dev.fugu.enchant;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
 * {@code max(1, soft/2)} deaths release the curse (0.5×soft). Applies to any stack carrying Binding
 * (gacha blocks, held gear, armor). Vanishing on the same stack wins on death.
 */
public final class BindingCurseListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final EnchantLoreService loreService;

    public BindingCurseListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this(config, plugin, null);
    }

    public BindingCurseListener(
            EnchantBridgeConfig config, JavaPlugin plugin, EnchantLoreService loreService) {
        this.config = config;
        this.plugin = plugin;
        this.loreService = loreService;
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
            int hb = event.getHotbarButton();
            ItemStack hotbar = hb >= 0 ? player.getInventory().getItem(hb) : null;
            if (hasBinding(current) || hasBinding(hotbar)) {
                event.setCancelled(true);
                return;
            }
        }

        if (event.getClick() == ClickType.SWAP_OFFHAND) {
            ItemStack offhand = player.getInventory().getItemInOffHand();
            if (hasBinding(current) || hasBinding(offhand)) {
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

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!config.enabled()) {
            return;
        }
        PlayerInventory inv = event.getEntity().getInventory();
        if (shouldUseKeepInventoryPath(event.getKeepInventory())) {
            processKeepInventoryDeath(inv);
            return;
        }
        Set<Integer> handledDropIndices = new HashSet<>();
        // Scan all 41 slots (0..35 storage including mainhand, 36..39 armor, 40 offhand) without
        // double-processing mainhand.
        for (int slot = 0; slot < inv.getSize(); slot++) {
            keepBound(event, inv.getItem(slot), handledDropIndices);
        }
        // Also process any remaining bound items dropped from cursor or 2x2 crafting grid.
        List<ItemStack> drops = event.getDrops();
        for (int i = 0; i < drops.size(); i++) {
            if (handledDropIndices.contains(i)) {
                continue;
            }
            ItemStack drop = drops.get(i);
            if (!hasBinding(drop) || EnchantLevels.level(drop, Enchantment.VANISHING_CURSE) > 0) {
                continue;
            }
            ItemStack kept = drop.clone();
            int left = BindingDeaths.consumeDeath(kept, softBinding(drop), plugin);
            if (left <= 0) {
                if (loreService != null) {
                    loreService.refresh(kept);
                }
                drops.set(i, kept);
            } else {
                event.getItemsToKeep().add(kept);
                drops.set(i, null);
            }
        }
        drops.removeIf(item -> item == null || item.getType().isAir());
    }

    static boolean shouldUseKeepInventoryPath(boolean keepInventory) {
        return keepInventory;
    }

    private void processKeepInventoryDeath(PlayerInventory inv) {
        for (int slot = 0; slot < inv.getSize(); slot++) {
            ItemStack stack = inv.getItem(slot);
            if (!hasBinding(stack) || EnchantLevels.level(stack, Enchantment.VANISHING_CURSE) > 0) {
                continue;
            }
            ItemStack kept = stack.clone();
            BindingDeaths.consumeDeath(kept, softBinding(stack), plugin);
            if (loreService != null) {
                loreService.refresh(kept);
            }
            inv.setItem(slot, kept);
        }
    }

    private void keepBound(
            PlayerDeathEvent event, ItemStack stack, Set<Integer> handledDropIndices) {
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
        List<ItemStack> drops = event.getDrops();
        int matchIdx = findMatchingDropIndex(drops, stack, handledDropIndices);
        if (left <= 0) {
            // Curse lifted — refresh lore and replace the cursed item in drops with kept.
            if (loreService != null) {
                loreService.refresh(kept);
            }
            if (matchIdx >= 0) {
                drops.set(matchIdx, kept);
                handledDropIndices.add(matchIdx);
            }
            return;
        }
        event.getItemsToKeep().add(kept);
        if (matchIdx >= 0) {
            drops.set(matchIdx, null);
            handledDropIndices.add(matchIdx);
        }
    }

    private static int findMatchingDropIndex(
            List<ItemStack> drops, ItemStack stack, Set<Integer> handledDropIndices) {
        int targetAmount = stack.getAmount();
        for (int i = 0; i < drops.size(); i++) {
            if (handledDropIndices.contains(i)) {
                continue;
            }
            ItemStack drop = drops.get(i);
            if (drop != null && drop.getAmount() == targetAmount && drop.isSimilar(stack)) {
                return i;
            }
        }
        for (int i = 0; i < drops.size(); i++) {
            if (handledDropIndices.contains(i)) {
                continue;
            }
            ItemStack drop = drops.get(i);
            if (drop != null && drop.isSimilar(stack)) {
                return i;
            }
        }
        return -1;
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
