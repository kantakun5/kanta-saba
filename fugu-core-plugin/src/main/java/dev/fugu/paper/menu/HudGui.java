package dev.fugu.paper.menu;

import dev.fugu.paper.companion.CompanionHudPublisher;
import java.util.List;
import java.util.UUID;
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

    public static final String MONEY = "hud money toggle";
    public static final String STATS = "hud stats toggle";
    public static final String PERF = "hud performance toggle";
    public static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final CompanionHudPublisher publisher;
    private final NamespacedKey actionKey;

    public HudGui(JavaPlugin plugin) {
        this(plugin, null);
    }

    public HudGui(JavaPlugin plugin, CompanionHudPublisher publisher) {
        this.plugin = plugin;
        this.publisher = publisher;
        this.actionKey = new NamespacedKey(plugin, "hud_menu");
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
        UUID id = player.getUniqueId();
        boolean moneyOn = publisher == null || publisher.isMoneyVisible(id);
        boolean statsOn = publisher == null || publisher.isStatsVisible(id);
        boolean perfOn = publisher == null || publisher.isPerfVisible(id);

        inv.setItem(
                11,
                MenuItems.button(
                        actionKey,
                        Material.EMERALD,
                        MONEY,
                        "所持金表示 [" + (moneyOn ? "ON" : "OFF") + "]",
                        moneyOn ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                        List.of(
                                "状態: " + (moneyOn ? "ON (表示中)" : "OFF (非表示)"),
                                "Companion 所持金HUD / サイドバー",
                                "クリックで切り替え"),
                        moneyOn));
        inv.setItem(
                13,
                MenuItems.button(
                        actionKey,
                        Material.DIAMOND_SWORD,
                        STATS,
                        "ATK / DEF / REG [" + (statsOn ? "ON" : "OFF") + "]",
                        statsOn ? NamedTextColor.AQUA : NamedTextColor.GRAY,
                        List.of(
                                "状態: " + (statsOn ? "ON (表示中)" : "OFF (非表示)"),
                                "自分のステータス表示",
                                "クリックで切り替え"),
                        statsOn));
        if (player.isOp()) {
            inv.setItem(
                    15,
                    MenuItems.button(
                            actionKey,
                            Material.REDSTONE,
                            PERF,
                            "TPS / MSPT [" + (perfOn ? "ON" : "OFF") + "]",
                            perfOn ? NamedTextColor.RED : NamedTextColor.GRAY,
                            List.of(
                                    "状態: " + (perfOn ? "ON (表示中)" : "OFF (非表示)"),
                                    "OP のみ",
                                    "クリックで切り替え"),
                            perfOn));
        }
        inv.setItem(
                26,
                MenuItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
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
