package dev.fugu.paper.reward;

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
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Announcement-style online bonus GUI (D-025 / DEF-022 thin). */
public final class OnlineBonusGui {
    public static final Component TITLE =
            Component.text("連続接続ボーナス", NamedTextColor.AQUA).decoration(TextDecoration.BOLD, true);

    public static final String ACTION_CLAIM = "claim";
    public static final String ACTION_CLOSE = "close";

    private final JavaPlugin plugin;
    private final OnlineBonusService service;
    private final int currencyScale;
    private final NamespacedKey actionKey;

    public OnlineBonusGui(JavaPlugin plugin, OnlineBonusService service, int currencyScale) {
        this.plugin = plugin;
        this.service = service;
        this.currencyScale = Math.max(0, currencyScale);
        this.actionKey = new NamespacedKey(plugin, "onlinebonus_action");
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
        inv.clear();
        var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
        var snap = service.snapshot(playerId);

        inv.setItem(4, infoItem(snap));
        inv.setItem(11, pending15Item(snap));
        inv.setItem(15, pending60Item(snap));
        if (snap.pending15() > 0 || snap.pending60() > 0) {
            inv.setItem(13, claimItem(snap));
        } else {
            inv.setItem(13, waitingItem(snap));
        }
        inv.setItem(26, actionItem(Material.BARRIER, ACTION_CLOSE, "閉じる", NamedTextColor.RED));
    }

    private ItemStack infoItem(OnlineBonusService.Snapshot snap) {
        ItemStack stack = new ItemStack(Material.CLOCK);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text("お知らせ", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("period " + snap.periodId(), NamedTextColor.GRAY));
        lore.add(
                Component.text(
                        "session " + (snap.sessionMs() / 60_000L) + "分 / 次の15分まで "
                                + Math.max(0L, snap.next15InMs() / 1000L)
                                + "秒",
                        NamedTextColor.WHITE));
        lore.add(
                Component.text(
                        "今日 15分 "
                                + snap.claimed15()
                                + "/"
                                + snap.cap15()
                                + " · 60分 "
                                + snap.claimed60()
                                + "/"
                                + snap.cap60(),
                        NamedTextColor.AQUA));
        lore.add(
                Component.text(
                        "upgrade段 "
                                + snap.upgradeTier()
                                + " / 累計接続 "
                                + (snap.cumulativeOnlineMs() / 3_600_000L)
                                + "h",
                        NamedTextColor.DARK_AQUA));
        lore.add(Component.empty());
        lore.add(
                Component.text(
                        "15分 → +"
                                + CoinText.format(snap.coinMinorPer15(), currencyScale)
                                + " coin",
                        NamedTextColor.DARK_GRAY));
        lore.add(Component.text("60分 → Common ticket", NamedTextColor.DARK_GRAY));
        lore.add(Component.text("切断で連続タイマーはリセット", NamedTextColor.DARK_GRAY));
        meta.lore(lore);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack pending15Item(OnlineBonusService.Snapshot snap) {
        ItemStack stack = new ItemStack(Material.GOLD_NUGGET);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("15分枠 未受取 ×" + snap.pending15(), NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(
                List.of(
                        Component.text(
                                "1枠 = +"
                                        + CoinText.format(snap.coinMinorPer15(), currencyScale)
                                        + " coin",
                                NamedTextColor.GRAY),
                        Component.text(
                                "今日 " + snap.claimed15() + "/" + snap.cap15(), NamedTextColor.DARK_GRAY)));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack pending60Item(OnlineBonusService.Snapshot snap) {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("60分枠 未受取 ×" + snap.pending60(), NamedTextColor.GREEN)
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(
                List.of(
                        Component.text("1枠 = Common ticket", NamedTextColor.GRAY),
                        Component.text(
                                "今日 " + snap.claimed60() + "/" + snap.cap60(), NamedTextColor.DARK_GRAY),
                        Component.text("手渡しは /fugu claim", NamedTextColor.AQUA)));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack claimItem(OnlineBonusService.Snapshot snap) {
        ItemStack stack = new ItemStack(Material.CHEST);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("受け取る", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false));
        meta.lore(
                List.of(
                        Component.text(
                                "15分×" + snap.pending15() + " / 60分×" + snap.pending60(),
                                NamedTextColor.WHITE),
                        Component.text("クリックで claim", NamedTextColor.AQUA)));
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, ACTION_CLAIM);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack waitingItem(OnlineBonusService.Snapshot snap) {
        ItemStack stack = new ItemStack(Material.LIME_DYE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("受け取り待ちなし", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false));
        meta.lore(
                List.of(
                        Component.text(
                                "次の15分まで " + Math.max(0L, snap.next15InMs() / 1000L) + "秒",
                                NamedTextColor.GRAY),
                        Component.text("接続を続けてね", NamedTextColor.DARK_GRAY)));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack actionItem(Material material, String action, String name, NamedTextColor color) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        stack.setItemMeta(meta);
        return stack;
    }

    public String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    public OnlineBonusService service() {
        return service;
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
