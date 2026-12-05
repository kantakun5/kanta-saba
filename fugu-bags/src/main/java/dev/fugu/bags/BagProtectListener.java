package dev.fugu.bags;

import org.bukkit.block.Crafter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/** Filled bags cannot enter chests, hoppers, frames, or other containers (D-036). Empty bags can. */
public final class BagProtectListener implements Listener {
    private final BagService bags;

    public BagProtectListener(BagService bags) {
        this.bags = bags;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof BagGui.Holder) {
            return;
        }
        boolean playerTop = isPlayerTop(top);
        ItemStack current = event.getCurrentItem();
        ItemStack cursor = event.getCursor();
        ClickType click = event.getClick();
        InventoryAction action = event.getAction();

        if (BagProtectRules.shouldCancelBundleClick(
                click,
                action,
                playerTop,
                bags.isBag(current),
                bags.isBag(cursor),
                isEmpty(current),
                isEmpty(cursor))) {
            event.setCancelled(true);
            return;
        }

        if (playerTop) {
            return;
        }

        Inventory clicked = event.getClickedInventory();
        int hotbar = event.getHotbarButton();
        ItemStack hotbarItem =
                (click == ClickType.NUMBER_KEY && hotbar >= 0 && hotbar < 9)
                        ? player.getInventory().getItem(hotbar)
                        : null;
        ItemStack offHandItem =
                click == ClickType.SWAP_OFFHAND
                        ? player.getInventory().getItemInOffHand()
                        : null;

        if (BagProtectRules.shouldDenyExternalContainerClick(
                click,
                action,
                event.isShiftClick(),
                clicked != null && clicked.equals(top),
                clicked instanceof PlayerInventory,
                bags.isFilledBag(current),
                bags.isFilledBag(cursor),
                bags.isFilledBag(hotbarItem),
                bags.isFilledBag(offHandItem))) {
            deny(event, player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof BagGui.Holder || isPlayerTop(top)) {
            return;
        }
        if (!bags.isFilledBag(event.getOldCursor())) {
            return;
        }
        int topSize = top.getSize();
        for (int slot : event.getRawSlots()) {
            if (slot < topSize) {
                deny(event, player);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (containsBag(event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCraftItem(CraftItemEvent event) {
        if (containsBag(event.getInventory().getMatrix())) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        if (event.getBlock().getState() instanceof Crafter crafter
                && containsBag(crafter.getInventory().getContents())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        AnvilInventory inv = event.getInventory();
        if (bags.isBag(inv.getFirstItem())
                || bags.isBag(inv.getSecondItem())
                || bags.isBag(event.getResult())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEnchantItem(EnchantItemEvent event) {
        if (bags.isBag(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHopperMove(InventoryMoveItemEvent event) {
        if (bags.isFilledBag(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHopperPickup(InventoryPickupItemEvent event) {
        if (bags.isFilledBag(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFrame(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        PlayerInventory inv = player.getInventory();
        EquipmentSlot hand = event.getHand();
        boolean blocked =
                BagProtectRules.isUsedHandFilledBag(
                        hand,
                        bags.isFilledBag(inv.getItemInMainHand()),
                        bags.isFilledBag(inv.getItemInOffHand()));
        if (blocked) {
            event.setCancelled(true);
            player.sendMessage("§c中身入りバッグは額縁などへ置けません");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        // Players may pick up filled bags. Non-players (hopper minecart via this path) skip.
        if (!(event.getEntity() instanceof Player) && bags.isFilledBag(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    private boolean containsBag(ItemStack[] items) {
        if (items == null) {
            return false;
        }
        for (ItemStack item : items) {
            if (bags.isBag(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isEmpty(ItemStack stack) {
        return stack == null || stack.getType().isAir() || stack.getAmount() <= 0;
    }

    private static boolean isPlayerTop(Inventory top) {
        return BagProtectRules.isPlayerTopType(top.getType()) || top instanceof PlayerInventory;
    }

    private static void deny(org.bukkit.event.Cancellable event, Player player) {
        event.setCancelled(true);
        player.sendMessage("§c中身入りバッグはチェスト等に入れられません（空なら可）");
    }
}
