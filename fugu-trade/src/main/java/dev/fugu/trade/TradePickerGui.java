package dev.fugu.trade;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** `/trade` with no args, also `/menu` entry. */
final class TradePickerGui {
    static final String PLAYER_PREFIX = "player:";

    private final JavaPlugin plugin;
    private final NamespacedKey actionKey;

    TradePickerGui(JavaPlugin plugin) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "trade_pick");
    }

    void open(Player player) {
        Holder holder = new Holder();
        Inventory inv =
                Bukkit.createInventory(
                        holder,
                        54,
                        Component.text("取引する相手", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true));
        holder.inventory = inv;
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        var fillerMeta = filler.getItemMeta();
        fillerMeta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        filler.setItemMeta(fillerMeta);
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        ItemStack hint = new ItemStack(Material.BOOK);
        var hintMeta = hint.getItemMeta();
        hintMeta.displayName(Component.text("頭をクリック", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
        hintMeta.lore(
                List.of(
                        Component.text("/trade <名前> でも可。距離・戦闘制限なし", NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
        hint.setItemMeta(hintMeta);
        inv.setItem(4, hint);

        List<Player> others = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.getUniqueId().equals(player.getUniqueId())) {
                others.add(online);
            }
        }
        int slot = 18;
        for (Player other : others) {
            if (slot >= 45) {
                break;
            }
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(other);
            meta.displayName(
                    Component.text(other.getName(), NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text("クリックで取引開始", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer()
                    .set(actionKey, PersistentDataType.STRING, PLAYER_PREFIX + other.getName());
            head.setItemMeta(meta);
            inv.setItem(slot, head);
            slot++;
            if (slot % 9 == 8) {
                slot += 2;
            }
        }
        if (others.isEmpty()) {
            ItemStack empty = new ItemStack(Material.BARRIER);
            var emptyMeta = empty.getItemMeta();
            emptyMeta.displayName(Component.text("他にオンラインのプレイヤーがいません", NamedTextColor.RED)
                    .decoration(TextDecoration.ITALIC, false));
            emptyMeta.lore(List.of(
                    Component.text("/trade <名前> でも可", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)));
            empty.setItemMeta(emptyMeta);
            inv.setItem(22, empty);
        }
        ItemStack close = new ItemStack(Material.BARRIER);
        var closeMeta = close.getItemMeta();
        closeMeta.displayName(Component.text("閉じる", NamedTextColor.RED)
                .decoration(TextDecoration.ITALIC, false));
        closeMeta.getPersistentDataContainer()
                .set(actionKey, PersistentDataType.STRING, "close");
        close.setItemMeta(closeMeta);
        inv.setItem(53, close);
        player.openInventory(inv);
    }

    String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    JavaPlugin plugin() {
        return plugin;
    }

    static final class Holder implements InventoryHolder {
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
