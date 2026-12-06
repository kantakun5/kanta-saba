package dev.fugu.trade;

import java.util.ArrayList;
import java.util.Comparator;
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
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** {@code /trade} with no args, also {@code /menu} entry. */
final class TradePickerGui {
    static final String PLAYER_PREFIX = "player:";
    static final String ACT_PREV = "page_prev";
    static final String ACT_NEXT = "page_next";
    static final String ACT_CLOSE = "close";
    static final int PAGE_SIZE = 21;
    static final int SLOT_PREV = 45;
    static final int SLOT_PAGE_INFO = 49;
    static final int SLOT_NEXT = 47;
    static final int SLOT_CLOSE = 53;
    static final int[] PLAYER_SLOTS = {
        19, 20, 21, 22, 23, 24, 25,
        28, 29, 30, 31, 32, 33, 34,
        37, 38, 39, 40, 41, 42, 43
    };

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
        holder.page = 0;
        paint(player, holder);
        player.openInventory(inv);
    }

    void openPage(Player player, Holder holder, int requestedPage) {
        if (holder == null || holder.inventory == null) {
            return;
        }
        holder.page = requestedPage;
        paint(player, holder);
        player.updateInventory();
    }

    private void paint(Player player, Holder holder) {
        Inventory inv = holder.inventory;
        ItemStack filler = filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        ItemStack hint = new ItemStack(Material.BOOK);
        ItemMeta hintMeta = hint.getItemMeta();
        hintMeta.displayName(
                Component.text("頭をクリック", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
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
        others.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));

        int totalPages = totalPages(others.size());
        int page = clampPage(holder.page, totalPages);
        holder.page = page;
        int from = page * PAGE_SIZE;
        int to = Math.min(others.size(), from + PAGE_SIZE);

        for (int i = from; i < to; i++) {
            Player other = others.get(i);
            int slot = playerSlotForIndex(i - from);
            if (slot < 0) {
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
        }
        if (others.isEmpty()) {
            ItemStack empty = new ItemStack(Material.BARRIER);
            ItemMeta emptyMeta = empty.getItemMeta();
            emptyMeta.displayName(
                    Component.text("他にオンラインのプレイヤーがいません", NamedTextColor.RED)
                            .decoration(TextDecoration.ITALIC, false));
            emptyMeta.lore(
                    List.of(
                            Component.text("/trade <名前> でも可", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            empty.setItemMeta(emptyMeta);
            inv.setItem(22, empty);
        }

        if (page > 0) {
            inv.setItem(SLOT_PREV, button(Material.ARROW, ACT_PREV, "前のページ", NamedTextColor.YELLOW));
        }
        if (totalPages > 1) {
            inv.setItem(
                    SLOT_PAGE_INFO,
                    button(
                            Material.PAPER,
                            "noop",
                            "ページ " + (page + 1) + " / " + totalPages + " (" + others.size() + "人)",
                            NamedTextColor.WHITE));
        }
        if (page + 1 < totalPages) {
            inv.setItem(SLOT_NEXT, button(Material.ARROW, ACT_NEXT, "次のページ", NamedTextColor.YELLOW));
        }
        inv.setItem(SLOT_CLOSE, button(Material.BARRIER, ACT_CLOSE, "閉じる", NamedTextColor.RED));
    }

    static int totalPages(int playerCount) {
        if (playerCount <= 0) {
            return 1;
        }
        return Math.max(1, (playerCount + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    static int clampPage(int page, int totalPages) {
        int max = Math.max(1, totalPages);
        return Math.max(0, Math.min(page, max - 1));
    }

    static int playerSlotForIndex(int indexInPage) {
        if (indexInPage < 0 || indexInPage >= PLAYER_SLOTS.length) {
            return -1;
        }
        return PLAYER_SLOTS[indexInPage];
    }

    private ItemStack button(Material mat, String action, String label, NamedTextColor color) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(label, color).decoration(TextDecoration.ITALIC, false));
            if (action != null && !action.isBlank()) {
                meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    private static ItemStack filler() {
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta fillerMeta = filler.getItemMeta();
        fillerMeta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        filler.setItemMeta(fillerMeta);
        return filler;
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
        int page;
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
