package dev.fugu.paper.menu;

import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.paper.companion.CoordinateShareBridge;
import java.util.List;
import java.util.Locale;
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

    public static final String SHARE = "coords";
    public static final String PUBLIC = "coords visibility public";
    public static final String APPROX = "coords visibility approximate";
    public static final String HIDDEN = "coords visibility hidden";
    public static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final CoordinateShareBridge bridge;
    private final NamespacedKey actionKey;

    public CoordsGui(JavaPlugin plugin) {
        this(plugin, null);
    }

    public CoordsGui(JavaPlugin plugin, CoordinateShareBridge bridge) {
        this.plugin = plugin;
        this.bridge = bridge;
        this.actionKey = new NamespacedKey(plugin, "coords_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        fill(player, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder)) {
            return;
        }
        fill(player, player.getOpenInventory().getTopInventory());
    }

    private void fill(Player player, Inventory inv) {
        MenuItems.fill(inv);
        CoordinateShareService.Visibility current =
                bridge == null
                        ? CoordinateShareService.Visibility.PUBLIC
                        : bridge.visibilityOf(player.getUniqueId());
        CoordinateShareService.ServerCoordinates coords =
                bridge == null
                        ? new CoordinateShareService.ServerCoordinates(
                                player.getWorld().getName(),
                                player.getLocation().getX(),
                                player.getLocation().getY(),
                                player.getLocation().getZ())
                        : bridge.currentCoordinates(player);

        inv.setItem(
                4,
                MenuItems.button(
                        actionKey,
                        Material.MAP,
                        "noop",
                        "現在位置とTAB設定",
                        NamedTextColor.AQUA,
                        List.of(
                                "ワールド: " + coords.worldName(),
                                String.format(
                                        Locale.ROOT,
                                        "座標: %.1f / %.1f / %.1f",
                                        coords.x(),
                                        coords.y(),
                                        coords.z()),
                                "TAB表示: " + visibilityLabel(current))));
        inv.setItem(
                11,
                MenuItems.button(
                        actionKey,
                        Material.COMPASS,
                        SHARE,
                        "今の座標を共有",
                        NamedTextColor.GREEN,
                        List.of("チャットに現在座標を貼る")));

        boolean isPublic = current == CoordinateShareService.Visibility.PUBLIC;
        boolean isApprox = current == CoordinateShareService.Visibility.APPROXIMATE;
        boolean isHidden = current == CoordinateShareService.Visibility.HIDDEN;

        inv.setItem(
                13,
                MenuItems.button(
                        actionKey,
                        Material.LIME_DYE,
                        PUBLIC,
                        "TAB: 公開" + (isPublic ? " (選択中)" : ""),
                        NamedTextColor.GREEN,
                        List.of("正確な座標", isPublic ? "現在の設定" : "クリックで変更"),
                        isPublic));
        inv.setItem(
                14,
                MenuItems.button(
                        actionKey,
                        Material.YELLOW_DYE,
                        APPROX,
                        "TAB: だいたい" + (isApprox ? " (選択中)" : ""),
                        NamedTextColor.YELLOW,
                        List.of("100m 単位のおおまかな位置", isApprox ? "現在の設定" : "クリックで変更"),
                        isApprox));
        inv.setItem(
                15,
                MenuItems.button(
                        actionKey,
                        Material.GRAY_DYE,
                        HIDDEN,
                        "TAB: 隠す" + (isHidden ? " (選択中)" : ""),
                        NamedTextColor.GRAY,
                        List.of("TAB に座標を出さない", isHidden ? "現在の設定" : "クリックで変更"),
                        isHidden));
        inv.setItem(
                26,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    public static String visibilityLabel(CoordinateShareService.Visibility visibility) {
        return switch (visibility) {
            case PUBLIC -> "公開";
            case APPROXIMATE -> "だいたい";
            case HIDDEN -> "隠す";
            case PARTY -> "パーティ";
        };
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
