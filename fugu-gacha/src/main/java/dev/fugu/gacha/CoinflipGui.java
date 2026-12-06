package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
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
import org.bukkit.plugin.java.JavaPlugin;

public final class CoinflipGui {
    public static final Component TITLE =
            Component.text("コイントス", NamedTextColor.YELLOW).decoration(TextDecoration.BOLD, true);

    static final String STAKE_1 = "stake:1.00";
    static final String STAKE_5 = "stake:5.00";
    static final String STAKE_10 = "stake:10.00";
    static final String STAKE_50 = "stake:50.00";
    static final String STAKE_100 = "stake:100.00";
    static final String STAKE_500 = "stake:500.00";
    static final String STAKE_1000 = "stake:1000.00";
    static final String ACCEPT = "accept";
    static final String DENY = "deny";
    static final String CANCEL_OUTGOING = "cancel_outgoing";
    static final String PREV_PAGE = "prev_page";
    static final String NEXT_PAGE = "next_page";
    static final String CLOSE = "close";
    static final String PLAYER_PREFIX = "player:";

    private static final int PAGE_SIZE = 21;

    private final JavaPlugin plugin;
    private final CoinflipService service;
    private final NamespacedKey actionKey;

    public CoinflipGui(JavaPlugin plugin, CoinflipService service) {
        this.plugin = plugin;
        this.service = service;
        this.actionKey = new NamespacedKey(plugin, "cf_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        holder.stake = "1.00";
        holder.page = 0;
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player, Holder holder) {
        fill(player, holder, holder.inventory);
        player.updateInventory();
    }

    void fill(Player player, Holder holder, Inventory inv) {
        ItemStack filler = GachaGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        Optional<CoinflipService.Incoming> incoming = service.incoming(player.getUniqueId());
        Optional<CoinflipService.Outgoing> outgoing = service.outgoing(player.getUniqueId());
        if (incoming.isPresent()) {
            CoinflipService.Incoming in = incoming.get();
            inv.setItem(
                    4,
                    GachaGuiItems.button(
                            actionKey,
                            Material.SUNFLOWER,
                            "noop",
                            "挑戦が来ている",
                            NamedTextColor.GOLD,
                            List.of(in.challengerName() + " から " + in.amountLabel())));
            inv.setItem(
                    11,
                    GachaGuiItems.button(
                            actionKey, Material.LIME_DYE, ACCEPT, "承認", NamedTextColor.GREEN, List.of("勝負を受ける")));
            inv.setItem(
                    15,
                    GachaGuiItems.button(
                            actionKey, Material.RED_DYE, DENY, "拒否", NamedTextColor.RED, List.of("挑戦を断る")));
        } else if (outgoing.isPresent()) {
            CoinflipService.Outgoing out = outgoing.get();
            inv.setItem(
                    4,
                    GachaGuiItems.button(
                            actionKey,
                            Material.CLOCK,
                            "noop",
                            "送信中の挑戦: " + out.targetName(),
                            NamedTextColor.GOLD,
                            List.of("金額: " + out.amountLabel(), "相手の返答待ちです")));
            inv.setItem(
                    13,
                    GachaGuiItems.button(
                            actionKey,
                            Material.RED_DYE,
                            CANCEL_OUTGOING,
                            "送信済み挑戦をキャンセル",
                            NamedTextColor.RED,
                            List.of(out.targetName() + " への挑戦を取り消します")));
        } else {
            inv.setItem(
                    4,
                    GachaGuiItems.button(
                            actionKey,
                            Material.BOOK,
                            "noop",
                            "相手をクリック（賭け金 " + holder.stake + "）",
                            NamedTextColor.YELLOW,
                            List.of("下の頭をクリックで挑戦", "下の行で賭け金を選択")));
        }

        placeStakeButton(inv, 45, Material.GOLD_NUGGET, STAKE_1, "1", "1.00", holder.stake);
        placeStakeButton(inv, 46, Material.GOLD_NUGGET, STAKE_5, "5", "5.00", holder.stake);
        placeStakeButton(inv, 47, Material.GOLD_INGOT, STAKE_10, "10", "10.00", holder.stake);
        placeStakeButton(inv, 48, Material.GOLD_INGOT, STAKE_50, "50", "50.00", holder.stake);
        placeStakeButton(inv, 49, Material.GOLD_BLOCK, STAKE_100, "100", "100.00", holder.stake);
        placeStakeButton(inv, 50, Material.DIAMOND, STAKE_500, "500", "500.00", holder.stake);
        placeStakeButton(inv, 51, Material.NETHER_STAR, STAKE_1000, "1,000", "1000.00", holder.stake);
        inv.setItem(
                53,
                GachaGuiItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));

        List<Player> others = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.getUniqueId().equals(player.getUniqueId())) {
                others.add(online);
            }
        }
        others.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
        int totalPages = Math.max(1, (others.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        if (holder.page >= totalPages) {
            holder.page = totalPages - 1;
        }
        if (holder.page < 0) {
            holder.page = 0;
        }
        if (holder.page > 0) {
            inv.setItem(
                    9,
                    GachaGuiItems.button(
                            actionKey,
                            Material.ARROW,
                            PREV_PAGE,
                            "前のページ (" + holder.page + "/" + totalPages + ")",
                            NamedTextColor.AQUA,
                            List.of()));
        }
        if (holder.page + 1 < totalPages) {
            inv.setItem(
                    17,
                    GachaGuiItems.button(
                            actionKey,
                            Material.ARROW,
                            NEXT_PAGE,
                            "次のページ (" + (holder.page + 2) + "/" + totalPages + ")",
                            NamedTextColor.AQUA,
                            List.of()));
        }

        int start = holder.page * PAGE_SIZE;
        int end = Math.min(others.size(), start + PAGE_SIZE);
        int slot = 19;
        for (int i = start; i < end; i++) {
            Player other = others.get(i);
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(other);
            meta.displayName(
                    Component.text(other.getName(), NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text("クリックで " + holder.stake + " を挑戦", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer()
                    .set(actionKey, org.bukkit.persistence.PersistentDataType.STRING, PLAYER_PREFIX + other.getName());
            head.setItemMeta(meta);
            inv.setItem(slot, head);
            slot++;
            if (slot % 9 == 8) {
                slot += 2;
            }
        }
    }

    private void placeStakeButton(
            Inventory inv,
            int slot,
            Material material,
            String action,
            String label,
            String stakeVal,
            String selectedStake) {
        boolean selected = stakeVal.equals(selectedStake);
        inv.setItem(
                slot,
                GachaGuiItems.button(
                        actionKey,
                        material,
                        action,
                        label,
                        selected ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                        List.of(selected ? "選択中" : "クリックで賭け金選択")));
    }

    public String readAction(ItemStack stack) {
        return GachaGuiItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public CoinflipService service() {
        return service;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        String stake = "1.00";
        int page;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
