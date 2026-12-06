package dev.fugu.enchant;

import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Allows block items into the four armor slots. Uses {@code ignoreCancelled=false} because vanilla
 * cancels non-armor into armor slots before our logic would otherwise run.
 */
public final class BlockArmorEquipListener implements Listener {
    private final EnchantBridgeConfig config;
    private volatile Predicate<UUID> busyGuard;

    public BlockArmorEquipListener(EnchantBridgeConfig config) {
        this.config = config;
    }

    public void setBusyGuard(Predicate<UUID> busyGuard) {
        this.busyGuard = busyGuard;
    }

    private boolean isBusy(Player player) {
        Predicate<UUID> guard = this.busyGuard;
        return guard != null && player != null && guard.test(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onClick(InventoryClickEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (isBusy(player)) {
            event.setCancelled(true);
            return;
        }
        if (event.getClickedInventory() == null) {
            return;
        }

        // Shift-click must keep vanilla inventory↔hotbar moves. Auto-equipping here
        // would steal every block (all blocks are equippable) whenever an armor slot is empty.
        if (event.isShiftClick()) {
            return;
        }

        if (!isArmorSlot(event)) {
            return;
        }

        ItemStack cursor = event.getCursor();
        ItemStack inSlot = event.getCurrentItem();
        ClickType click = event.getClick();

        if (BindingCurseListener.hasBinding(inSlot) || BindingCurseListener.hasBinding(cursor)) {
            event.setCancelled(true);
            return;
        }

        // Hotbar key → armor slot
        if (click == ClickType.NUMBER_KEY) {
            int hb = event.getHotbarButton();
            if (hb < 0) {
                return;
            }
            ItemStack hot = player.getInventory().getItem(hb);
            if (!isEquippableBlock(hot) && !isEquippableBlock(inSlot)) {
                return;
            }
            if (BindingCurseListener.hasBinding(hot)) {
                event.setCancelled(true);
                return;
            }
            if (isEquippableBlock(hot)) {
                event.setCancelled(true);
                boolean slotOccupied = !empty(inSlot);
                if (slotOccupied && hot.getAmount() > 1) {
                    int emptySlot = player.getInventory().firstEmpty();
                    if (emptySlot < 0) {
                        return;
                    }
                    ItemStack moved = takeOne(hot);
                    if (moved == null) {
                        return;
                    }
                    player.getInventory().setItem(emptySlot, cloneOrNull(inSlot));
                    player.getInventory().setItem(hb, hot.getAmount() <= 0 ? null : hot);
                    event.setCurrentItem(moved);
                    player.updateInventory();
                    return;
                }
                ItemStack moved = takeOne(hot);
                if (moved == null) {
                    return;
                }
                if (slotOccupied) {
                    player.getInventory().setItem(hb, cloneOrNull(inSlot));
                } else {
                    player.getInventory().setItem(hb, hot.getAmount() <= 0 ? null : hot);
                }
                event.setCurrentItem(moved);
                player.updateInventory();
            }
            return;
        }

        if (click != ClickType.LEFT && click != ClickType.RIGHT) {
            return;
        }
        if (!isEquippableBlock(cursor)) {
            return;
        }

        event.setCancelled(true);
        ItemStack previous = cloneOrNull(inSlot);
        if (previous == null) {
            ItemStack one = takeOne(cursor);
            if (one == null) {
                return;
            }
            event.setCurrentItem(one);
            event.getView().setCursor(cursor.getAmount() <= 0 ? null : cursor);
        } else {
            if (cursor.getAmount() > 1) {
                return;
            }
            ItemStack one = takeOne(cursor);
            if (one == null) {
                return;
            }
            event.setCurrentItem(one);
            event.getView().setCursor(previous);
        }
        player.updateInventory();
    }

    /** Sneak + right-click air: equip one block into the first empty armor slot. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_AIR) {
            return;
        }
        Player player = event.getPlayer();
        if (isBusy(player)) {
            event.setCancelled(true);
            return;
        }
        if (!player.isSneaking()) {
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (!isEquippableBlock(hand)) {
            return;
        }
        EquipmentSlot dest = firstEmptyArmorSlot(player.getInventory());
        if (dest == null) {
            return;
        }
        event.setCancelled(true);
        ItemStack moved = takeOne(hand);
        if (moved == null) {
            return;
        }
        setArmor(player.getInventory(), dest, moved);
        if (hand.getAmount() <= 0) {
            player.getInventory().setItemInMainHand(null);
        }
        player.updateInventory();
    }

    static boolean isEquippableBlock(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        Material type = stack.getType();
        return type.isBlock() && type.isItem();
    }

    private static ItemStack cloneOrNull(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        return stack.clone();
    }

    private static boolean isArmorSlot(InventoryClickEvent event) {
        return event.getSlotType() == InventoryType.SlotType.ARMOR;
    }

    private static EquipmentSlot firstEmptyArmorSlot(PlayerInventory inv) {
        if (empty(inv.getHelmet())) {
            return EquipmentSlot.HEAD;
        }
        if (empty(inv.getChestplate())) {
            return EquipmentSlot.CHEST;
        }
        if (empty(inv.getLeggings())) {
            return EquipmentSlot.LEGS;
        }
        if (empty(inv.getBoots())) {
            return EquipmentSlot.FEET;
        }
        return null;
    }

    private static void setArmor(PlayerInventory inv, EquipmentSlot slot, ItemStack stack) {
        switch (slot) {
            case HEAD -> inv.setHelmet(stack);
            case CHEST -> inv.setChestplate(stack);
            case LEGS -> inv.setLeggings(stack);
            case FEET -> inv.setBoots(stack);
            default -> {}
        }
    }

    private static boolean empty(ItemStack stack) {
        return stack == null || stack.getType().isAir();
    }

    private static ItemStack takeOne(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return null;
        }
        ItemStack one = stack.clone();
        one.setAmount(1);
        stack.setAmount(stack.getAmount() - 1);
        return one;
    }
}
