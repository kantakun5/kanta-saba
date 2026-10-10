package dev.fugu.paper.menu;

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
import org.bukkit.plugin.java.JavaPlugin;

public final class CoordsGui {
    public static final Component TITLE =
            Component.text("座標", NamedTextColor.AQUA).decoration(TextDecoration.BOLD, true);

    static final String SHARE = "coords";
    static final String PUBLIC = "coords visibility public";
    static final String APPROX = "coords visibility approximate";
    static final String HIDDEN = "coords visibility hidden";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final NamespacedKey actionKey;

    public CoordsGui(JavaPlugin plugin) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "coords_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        MenuItems.fill(inv);
        inv.setItem(
                11,
                MenuItems.button(
                        actionKey, Material.COMPASS, SHARE, "今の座標を共有", NamedTextColor.GREEN, List.of("チャットに貼る")));
        inv.setItem(
                13,
                MenuItems.button(
                        actionKey, Material.LIME_DYE, PUBLIC, "TAB: 公開", NamedTextColor.GREEN, List.of("正確な座標")));
        inv.setItem(
                14,
                MenuItems.button(
                        actionKey,
                        Material.YELLOW_DYE,
                        APPROX,
                        "TAB: だいたい",
                        NamedTextColor.YELLOW,
                        List.of("おおまかな位置だけ")));
        inv.setItem(
                15,
                MenuItems.button(
                        actionKey, Material.GRAY_DYE, HIDDEN, "TAB: 隠す", NamedTextColor.GRAY, List.of()));
        inv.setItem(
                22,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
        player.openInventory(inv);
    }

    public String readAction(ItemStack stack) {
        return MenuItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
