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

public final class HudGui {
    public static final Component TITLE =
            Component.text("HUD", NamedTextColor.AQUA).decoration(TextDecoration.BOLD, true);

    static final String MONEY = "hud money toggle";
    static final String STATS = "hud stats toggle";
    static final String PERF = "hud performance toggle";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final NamespacedKey actionKey;

    public HudGui(JavaPlugin plugin) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "hud_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        MenuItems.fill(inv);
        inv.setItem(
                11,
                MenuItems.button(
                        actionKey, Material.EMERALD, MONEY, "所持金表示", NamedTextColor.GREEN, List.of("Companion サイドバー")));
        inv.setItem(
                13,
                MenuItems.button(
                        actionKey,
                        Material.DIAMOND_SWORD,
                        STATS,
                        "ATK / DEF / REG",
                        NamedTextColor.AQUA,
                        List.of("自分のステ表示")));
        if (player.isOp()) {
            inv.setItem(
                    15,
                    MenuItems.button(
                            actionKey, Material.REDSTONE, PERF, "TPS / MSPT", NamedTextColor.RED, List.of("OP のみ")));
        }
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
