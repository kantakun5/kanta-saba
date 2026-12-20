package dev.fugu.bags;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Sound;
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
        // B-271/LB01: an already-open view must not move items while writes are blocked.
        // The event is already cancelled above, so refusing here changes nothing for the player.
        // B-271 §8.2: held/degraded stores refuse with the matching message before any movement.
        if (BagWriteGuard.refuseIfBlocked(bags.store(), () -> player.sendMessage(BagWriteGuard.messageFor(bags.store())))) {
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
            withdraw(player, instance, event.getSlot(), event.isShiftClick(), top, holder.shell());
            return;
        }
        if (clicked instanceof PlayerInventory playerInv) {
            if (BagCurseRules.hasBindingOrVanishingCurse(current)) {
                denyCurse(player);
                return;
            }
            deposit(player, instance, playerInv, event.getSlot(), top, holder.shell());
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

    private void deposit(
            Player player, BagInstance instance, PlayerInventory inv, int slot,
            Inventory top, ItemStack shell) {
        // Read-only pre-checks with their own messages run before the journaled operation;
        // the movement itself happens inside BagService.guiDeposit (B-271 §8.2).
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
        BagService.GuiDepositResult result = bags.guiDeposit(player, instance, inv, slot);
        switch (result.outcome()) {
            case CONFIRMED -> {
                if (result.accepted() <= 0L) {
                    player.sendMessage(
                            Component.text("入りません（満杯または非対応）", NamedTextColor.RED));
                } else {
                    player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.4f, 1.2f);
                }
                bags.guiRefresh(player, instance, top, shell);
            }
            case DENIED -> refuseAndClose(player);
            case UNKNOWN -> holdAndClose(player);
        }
    }

    private void withdraw(
            Player player, BagInstance instance, int slot, boolean shift,
            Inventory top, ItemStack shell) {
        BagSlot bagSlot = instance.slot(slot);
        if (bagSlot == null || bagSlot.isEmpty()) {
            return;
        }
        ItemStack proto = bagSlot.prototype();
        int vanilla = BagMath.vanillaStackSize(proto.getMaxStackSize());
        // B-271追加: the room cap applies to plain clicks too, not only Shift. A plain click
        // asks for one vanilla stack, but it is capped to the room that actually exists; with
        // no room at all the click is refused here with no journaled operation or side effect
        // (BagService.guiWithdraw re-verifies the same cap before its effect as defense in
        // depth, so an overflow drop can no longer fail verification into UNKNOWN/held).
        long wanted = shift ? bagSlot.count() : vanilla;
        long requested =
                Math.min(wanted, Math.min(bagSlot.count(), PlayerFit.countRoom(player.getInventory(), proto)));
        if (requested <= 0L) {
            player.sendMessage(Component.text("インベントリに空きがありません", NamedTextColor.RED));
            return;
        }
        BagService.GuiWithdrawResult result = bags.guiWithdraw(player, instance, slot, requested);
        switch (result.outcome()) {
            case CONFIRMED -> {
                player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.4f, 0.8f);
                bags.guiRefresh(player, instance, top, shell);
            }
            case DENIED -> refuseAndClose(player);
            case UNKNOWN -> holdAndClose(player);
        }
    }

    /** DENIED: nothing moved; show the blocked/degraded refusal and close the view. */
    private void refuseAndClose(Player player) {
        player.sendMessage(BagWriteGuard.messageFor(bags.store()));
        player.closeInventory();
    }

    /** UNKNOWN: the effect may have happened but is unconfirmed; never show success. */
    private void holdAndClose(Player player) {
        player.sendMessage(BagWriteGuard.HELD_MESSAGE);
        player.closeInventory();
    }

    private static void denyCurse(Player player) {
        player.sendMessage(Component.text("呪い付きアイテム（束縛/消滅）はバッグに入れられません", NamedTextColor.RED));
    }
}
