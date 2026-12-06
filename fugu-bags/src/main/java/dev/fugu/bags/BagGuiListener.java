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
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import java.util.UUID;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;

public final class BagGuiListener implements Listener {
    private final BagService bags;

    public BagGuiListener(BagService bags) {
        this.bags = bags;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof BagPickerGui.Holder) {
            event.setCancelled(true);
            if (event.getClickedInventory() == null || !event.getClickedInventory().equals(top)) {
                return;
            }
            handlePickerClick(player, event.getCurrentItem());
            return;
        }
        if (!(top.getHolder() instanceof BagGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        BagInstance instance = bags.store().get(holder.instanceId());
        if (instance == null || instance.lock() == BagInstance.Lock.ESCROW) {
            player.closeInventory();
            return;
        }
        ClickType type = event.getClick();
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
            withdraw(player, instance, holder, event.getSlot(), event.isShiftClick());
            bags.guiRefresh(player, instance, top, holder.shell());
            return;
        }
        if (clicked instanceof PlayerInventory playerInv) {
            deposit(player, instance, playerInv, event.getSlot(), event.isShiftClick());
            bags.guiRefresh(player, instance, top, holder.shell());
        }
    }

    private void handlePickerClick(Player player, ItemStack clicked) {
        if (clicked == null || !clicked.hasItemMeta()) {
            return;
        }
        var pdc = clicked.getItemMeta().getPersistentDataContainer();
        String action = pdc.get(BagPickerGui.ACTION_KEY, PersistentDataType.STRING);
        if (BagPickerGui.ACT_CLOSE.equals(action)) {
            player.closeInventory();
            return;
        }
        if (!BagPickerGui.ACT_OPEN.equals(action)) {
            return;
        }
        Integer slot = pdc.get(BagPickerGui.SLOT_KEY, PersistentDataType.INTEGER);
        String rawId = pdc.get(BagPickerGui.INSTANCE_KEY, PersistentDataType.STRING);
        if (slot == null || rawId == null) {
            player.closeInventory();
            return;
        }
        UUID expectedId;
        try {
            expectedId = UUID.fromString(rawId);
        } catch (IllegalArgumentException ex) {
            player.closeInventory();
            return;
        }
        ItemStack target = player.getInventory().getItem(slot);
        UUID actualId = BagItems.instanceId(target).orElse(null);
        player.closeInventory();
        if (!expectedId.equals(actualId)) {
            player.sendMessage("§cバッグの位置が変わりました。もう一度 /bag を実行してください");
            return;
        }
        bags.open(player, target);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof BagGui.Holder || holder instanceof BagPickerGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getInventory().getHolder() instanceof BagGui.Holder holder)) {
            return;
        }
        BagInstance instance = bags.store().get(holder.instanceId());
        if (instance != null) {
            instance.unlockOpen(player.getUniqueId());
            bags.refreshShell(player, instance, holder.shell());
        }
    }

    private void deposit(
            Player player, BagInstance instance, PlayerInventory inv, int slot, boolean all) {
        ItemStack current = inv.getItem(slot);
        if (current == null || current.getType().isAir()) {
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
        int take = all ? current.getAmount() : current.getAmount();
        ItemStack removed = PlayerFit.takeClicked(inv, slot, take);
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
        player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.4f, 1.2f);
    }

    private void withdraw(
            Player player, BagInstance instance, BagGui.Holder holder, int slot, boolean shift) {
        BagSlot bagSlot = instance.slot(slot);
        if (bagSlot == null || bagSlot.isEmpty()) {
            return;
        }
        ItemStack proto = bagSlot.prototype();
        int vanilla = BagMath.vanillaStackSize(proto.getMaxStackSize());
        long requested = vanilla;
        if (shift) {
            requested = Math.min(bagSlot.count(), PlayerFit.countRoom(player.getInventory(), proto));
            if (requested <= 0L) {
                player.sendMessage(Component.text("インベントリに空きがありません", NamedTextColor.RED));
                return;
            }
        }
        var stacks = instance.takeVanilla(slot, requested);
        if (stacks.isEmpty()) {
            return;
        }
        for (ItemStack stack : stacks) {
            PlayerFit.giveOrDrop(player, stack);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.4f, 0.8f);
    }
}
