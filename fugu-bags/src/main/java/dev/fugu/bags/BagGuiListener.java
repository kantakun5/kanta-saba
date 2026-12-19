package dev.fugu.bags;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public final class BagGuiListener implements Listener {
    private final BagService bags;

    public BagGuiListener(BagService bags) {
        this.bags = bags;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof BagGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        BagInstance instance = bags.store().get(holder.instanceId());
        if (instance == null || !instance.isOwnedBy(player.getUniqueId(), top)) {
            player.closeInventory();
            return;
        }
        // Re-validate the current position before applying any deposit/withdraw: a view opened
        // in the normal world must not mutate bag contents after the player entered the raid.
        if (BagBoundaryRules.shouldDenyNewOperation(player)) {
            player.sendMessage(Component.text(BagBoundaryRules.RAID_DENIED, NamedTextColor.RED));
            player.closeInventory();
            return;
        }
        ClickType type = event.getClick();
        ItemStack current = event.getCurrentItem();
        int hotbar = event.getHotbarButton();
        ItemStack hotbarItem =
                (type == ClickType.NUMBER_KEY && hotbar >= 0 && hotbar < 9)
                        ? player.getInventory().getItem(hotbar)
                        : null;
        ItemStack offHandItem =
                type == ClickType.SWAP_OFFHAND
                        ? player.getInventory().getItemInOffHand()
                        : null;
        if (BagCurseRules.hasBindingOrVanishingCurse(hotbarItem)
                || BagCurseRules.hasBindingOrVanishingCurse(offHandItem)) {
            denyCurse(player);
            return;
        }
        if (type == ClickType.NUMBER_KEY
                || type == ClickType.SWAP_OFFHAND
                || type == ClickType.DROP
                || type == ClickType.CONTROL_DROP
                || type == ClickType.DOUBLE_CLICK
                || type == ClickType.CREATIVE) {
            return;
        }
        Inventory clicked = event.getClickedInventory();
        if (clicked == null) {
            return;
        }
        if (clicked.equals(top)) {
            withdraw(player, instance, event.getSlot(), event.isShiftClick());
            bags.guiRefresh(player, instance, top, holder.shell());
            return;
        }
        if (clicked instanceof PlayerInventory playerInv) {
            if (BagCurseRules.hasBindingOrVanishingCurse(current)) {
                denyCurse(player);
                return;
            }
            deposit(player, instance, playerInv, event.getSlot());
            bags.guiRefresh(player, instance, top, holder.shell());
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof BagGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Inventory closed = event.getInventory();
        if (!(closed.getHolder() instanceof BagGui.Holder holder)) {
            return;
        }
        BagInstance instance = bags.store().get(holder.instanceId());
        if (instance != null && instance.unlockOpen(player.getUniqueId(), closed)) {
            bags.refreshShell(player, instance, holder.shell());
        }
    }

    private void deposit(Player player, BagInstance instance, PlayerInventory inv, int slot) {
        ItemStack current = inv.getItem(slot);
        if (current == null || BagCurseRules.isAir(current.getType())) {
            return;
        }
        if (BagItems.isBag(current)) {
            player.sendMessage(Component.text("バッグの中にバッグは入れられません", NamedTextColor.RED));
            return;
        }
        if (NestedContainers.isContainer(current)) {
            player.sendMessage(Component.text("シュルカー・バンドル等は入れられません", NamedTextColor.RED));
            return;
        }
        if (BagCurseRules.hasBindingOrVanishingCurse(current)) {
            denyCurse(player);
            return;
        }
        ItemStack removed = PlayerFit.takeClicked(inv, slot, current.getAmount());
        if (removed == null) {
            return;
        }
        long accepted = instance.deposit(removed);
        int leftover = removed.getAmount() - (int) accepted;
        if (leftover > 0) {
            removed.setAmount(leftover);
            PlayerFit.restore(inv, slot, removed);
        }
        if (accepted <= 0L) {
            player.sendMessage(Component.text("入りません（満杯または非対応）", NamedTextColor.RED));
            return;
        }
        PlayerFit.playPickupSound(player, 0.4f, 1.2f);
    }

    private void withdraw(Player player, BagInstance instance, int slot, boolean shift) {
        BagSlot bagSlot = instance.slot(slot);
        if (bagSlot == null || bagSlot.isEmpty()) {
            return;
        }
        ItemStack proto = bagSlot.prototype();
        int vanilla = BagMath.vanillaStackSize(proto.getMaxStackSize());
        long room = PlayerFit.countRoom(player.getInventory(), proto);
        long requested =
                BagBoundaryRules.cappedWithdrawRequest(bagSlot.count(), vanilla, shift, room);
        if (requested <= 0L) {
            player.sendMessage(Component.text("インベントリに空きがありません", NamedTextColor.RED));
            return;
        }
        long beforeCount = bagSlot.count();
        var stacks = instance.takeVanilla(slot, requested);
        if (stacks.isEmpty()) {
            return;
        }
        long unplaced = 0L;
        for (ItemStack stack : stacks) {
            for (ItemStack leftover : PlayerFit.give(player, stack)) {
                long accepted = instance.deposit(leftover);
                long remain = leftover.getAmount() - accepted;
                if (remain > 0L) {
                    unplaced += remain;
                }
            }
        }
        if (unplaced > 0L) {
            // Overflow that neither the inventory nor a redeposit could place (e.g. legacy
            // items the bag now refuses) goes back into the same slot, capped at its pre-take
            // count: nothing is dropped at the player's feet and nothing is lost or duplicated.
            bagSlot.add(unplaced, beforeCount);
        }
        PlayerFit.playPickupSound(player, 0.4f, 0.8f);
    }

    private static void denyCurse(Player player) {
        player.sendMessage(Component.text("呪い付きアイテム（束縛/消滅）はバッグに入れられません", NamedTextColor.RED));
    }
}
