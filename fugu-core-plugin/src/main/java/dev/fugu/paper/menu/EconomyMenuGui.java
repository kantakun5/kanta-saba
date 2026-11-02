package dev.fugu.paper.menu;

import java.util.List;
import java.util.function.ToIntFunction;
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

public final class EconomyMenuGui {
    public static final Component TITLE =
            Component.text("ふぐコイン", NamedTextColor.GREEN).decoration(TextDecoration.BOLD, true);

    static final String BALANCE = "fugu balance";
    static final String TOP = "baltop";
    static final String MAILBOX = "fugu mailbox";
    static final String CLAIM = "fugu claim";
    static final String STATUS = "fugu status";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final NamespacedKey actionKey;
    private final ToIntFunction<Player> mailboxPending;

    public EconomyMenuGui(JavaPlugin plugin, ToIntFunction<Player> mailboxPending) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "econ_menu");
        this.mailboxPending = mailboxPending;
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        MenuItems.fill(inv);
        int pending = mailboxPending == null ? 0 : mailboxPending.applyAsInt(player);
        boolean unknown = pending < 0;
        boolean hasMail = pending > 0;
        inv.setItem(
                10,
                MenuItems.button(
                        actionKey, Material.EMERALD, BALANCE, "残高", NamedTextColor.GREEN, List.of("/fugu balance")));
        inv.setItem(
                11,
                MenuItems.button(
                        actionKey,
                        Material.GOLD_INGOT,
                        TOP,
                        "所持金トップ",
                        NamedTextColor.GOLD,
                        List.of("/baltop")));
        inv.setItem(
                12,
                MailboxIcons.button(
                        actionKey,
                        MAILBOX,
                        "郵便一覧",
                        hasMail,
                        List.of(
                                "/fugu mailbox",
                                unknown
                                        ? "未受取を確認中…"
                                        : hasMail ? "未受取 " + pending + " 件" : "空")));
        inv.setItem(
                14,
                MailboxIcons.button(
                        actionKey,
                        CLAIM,
                        hasMail ? "受け取る（未受取あり）" : "受け取る",
                        hasMail,
                        List.of(
                                unknown
                                        ? "未受取を確認中…"
                                        : hasMail
                                                ? "赤い丸 = まだ受け取っていないアイテム"
                                                : "未受取なし",
                                "クリックで全部受け取る")));
        inv.setItem(
                16,
                MenuItems.button(
                        actionKey, Material.COMPASS, STATUS, "サーバー状態", NamedTextColor.YELLOW, List.of("/fugu status")));
        inv.setItem(
                26,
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
