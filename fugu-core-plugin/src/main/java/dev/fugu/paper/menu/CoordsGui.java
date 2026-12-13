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
            Component.text("座標", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final String SHARE = "coords";
    static final String PUBLIC = "coords visibility public";
    static final String APPROX = "coords visibility approximate";
    static final String PARTY = "coords visibility party";
    static final String HIDDEN = "coords visibility hidden";
    static final String CLOSE = "close";

    static final int INVENTORY_SIZE = 27;
    static final int SHARE_SLOT = 11;
    static final int PUBLIC_SLOT = 12;
    static final int APPROX_SLOT = 13;
    static final int PARTY_SLOT = 14;
    static final int HIDDEN_SLOT = 15;
    static final int CLOSE_SLOT = 26;

    /** Actual button layout consumed by {@link #open(Player)} (package-private for tests). */
    record ButtonSpec(
            int slot, Material material, String action, String label, NamedTextColor color, List<String> lore) {}

    static final List<ButtonSpec> BUTTONS =
            List.of(
                    new ButtonSpec(
                            SHARE_SLOT,
                            Material.COMPASS,
                            SHARE,
                            "今の座標を共有",
                            NamedTextColor.GREEN,
                            List.of("チャットに貼る")),
                    new ButtonSpec(
                            PUBLIC_SLOT,
                            Material.LIME_DYE,
                            PUBLIC,
                            "TAB: 公開",
                            NamedTextColor.GREEN,
                            List.of("正確な座標")),
                    new ButtonSpec(
                            APPROX_SLOT,
                            Material.YELLOW_DYE,
                            APPROX,
                            "TAB: だいたい",
                            NamedTextColor.YELLOW,
                            List.of("おおまかな位置だけ")),
                    new ButtonSpec(
                            PARTY_SLOT,
                            Material.LIGHT_BLUE_DYE,
                            PARTY,
                            "TAB: パーティ限定",
                            NamedTextColor.AQUA,
                            List.of("パーティメンバーだけ")),
                    new ButtonSpec(
                            HIDDEN_SLOT, Material.GRAY_DYE, HIDDEN, "TAB: 隠す", NamedTextColor.GRAY, List.of()),
                    new ButtonSpec(
                            CLOSE_SLOT, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));

    static ButtonSpec buttonSpec(String action) {
        for (ButtonSpec spec : BUTTONS) {
            if (spec.action().equals(action)) {
                return spec;
            }
        }
        return null;
    }

    private final JavaPlugin plugin;
    private final NamespacedKey actionKey;

    public CoordsGui(JavaPlugin plugin) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "coords_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, INVENTORY_SIZE, TITLE);
        holder.inventory = inv;
        MenuItems.fill(inv);
        for (ButtonSpec spec : BUTTONS) {
            inv.setItem(
                    spec.slot(),
                    MenuItems.button(
                            actionKey,
                            spec.material(),
                            spec.action(),
                            spec.label(),
                            spec.color(),
                            spec.lore()));
        }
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
