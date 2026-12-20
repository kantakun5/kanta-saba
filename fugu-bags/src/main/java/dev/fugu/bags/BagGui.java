package dev.fugu.bags;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class BagGui {
    private final BagStore store;

    public BagGui() {
        this(null);
    }

    public BagGui(BagStore store) {
        this.store = store;
    }

    public Inventory createInventory(BagInstance instance, ItemStack shell) {
        Holder holder = new Holder(instance.id(), shell);
        Inventory inv = Bukkit.createInventory(
                holder,
                instance.rarity().inventorySize(),
                Component.text("バックパック [", instance.rarity().color())
                        .append(Component.text(instance.rarity().jaName(), instance.rarity().color()))
                        .append(Component.text("]", instance.rarity().color())));
        holder.inventory = inv;
        fill(instance, inv);
        return inv;
    }

    /** A GUI constructed without a store fails closed, never open. */
    private boolean isBlocked() {
        return store == null || BagWriteGuard.isBlocked(store);
    }

    public boolean openInventory(Player player, Inventory inv) {
        if (isBlocked()) {
            return false;
        }
        player.openInventory(inv);
        return player.isOnline() && inv.equals(player.getOpenInventory().getTopInventory());
    }

    public void open(Player player, BagInstance instance, ItemStack shell) {
        // B-271 §8.2: held/degraded stores refuse with the matching message; the view (and the
        // item movement it enables) never opens behind an unconfirmed ledger.
        if (isBlocked()) {
            player.sendMessage(BagWriteGuard.messageFor(store));
            return;
        }
        Inventory inv = createInventory(instance, shell);
        openInventory(player, inv);
    }

    public void refresh(BagInstance instance, Inventory inv) {
        if (isBlocked()) {
            return;
        }
        fill(instance, inv);
    }

    private void fill(BagInstance instance, Inventory inv) {
        inv.clear();
        for (int i = 0; i < instance.slotCount(); i++) {
            BagSlot slot = instance.slot(i);
            if (slot == null || slot.isEmpty()) {
                continue;
            }
            inv.setItem(i, display(slot, instance.rarity()));
        }
    }

    private static ItemStack display(BagSlot slot, BagRarity rarity) {
        ItemStack display = slot.prototype();
        ItemMeta meta = display.getItemMeta();
        List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
        lore.add(Component.empty());
        lore.add(Component.text(
                        "数量 " + BagMath.formatCount(slot.count()) + " / " + BagMath.formatCount(rarity.maxStack()),
                        NamedTextColor.YELLOW)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("クリック: 1スタック取り出す", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("シフトクリック: 入るだけ取り出す", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        display.setItemMeta(meta);
        display.setAmount(1);
        return display;
    }

    static final class Holder implements InventoryHolder {
        private final java.util.UUID instanceId;
        private final ItemStack shell;
        private Inventory inventory;

        Holder(java.util.UUID instanceId, ItemStack shell) {
            this.instanceId = instanceId;
            this.shell = shell;
        }

        java.util.UUID instanceId() {
            return instanceId;
        }

        ItemStack shell() {
            return shell;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
