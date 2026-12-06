package dev.fugu.auction;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Non-mod vanilla chest GUI for {@code /auction}. */
final class AuctionGui implements Listener {
    private static final Component TITLE =
            Component.text("オークション", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    private static final String ACT_JOIN = "join";
    private static final String ACT_REQ_CANCEL = "req_cancel";
    private static final String ACT_CONFIRM_CANCEL = "confirm_cancel";
    private static final String ACT_BID_10 = "bid_10";
    private static final String ACT_BID_100 = "bid_100";
    private static final String ACT_BID_1000 = "bid_1000";
    private static final String ACT_REFRESH = "refresh";
    private static final String ACT_CLOSE = "close";

    private final FuguAuctionPlugin plugin;
    private final AuctionService service;
    private final NamespacedKey actionKey;

    AuctionGui(FuguAuctionPlugin plugin, AuctionService service) {
        this.plugin = plugin;
        this.service = service;
        this.actionKey = new NamespacedKey(plugin, "auction_gui_act");
    }

    void open(Player player) {
        Holder holder = new Holder(player.getUniqueId());
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        paint(player, holder);
        player.openInventory(inv);
    }

    private void paint(Player player, Holder holder) {
        Inventory inv = holder.inventory;
        ItemStack filler = filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        AuctionService.StatusSnapshot snap = service.statusSnapshot(player.getUniqueId());
        if (snap.phase() == AuctionService.PhaseView.IDLE) {
            holder.confirmCancelLotId = null;
            String handDesc = service.describeMainHand(player);
            String reject = service.mainHandRejectReason(player);
            inv.setItem(
                    4,
                    button(
                            Material.NAME_TAG,
                            "noop",
                            "現在の出品: なし",
                            NamedTextColor.YELLOW,
                            List.of("現在開催中のオークションはありません")));
            inv.setItem(
                    13,
                    button(
                            reject == null ? Material.EMERALD : Material.BOOK,
                            "noop",
                            "手持ちアイテムを出品するには",
                            NamedTextColor.AQUA,
                            List.of(
                                    "手持ち: " + handDesc,
                                    reject == null ? "出品可能なアイテムです" : reject,
                                    "/auction sell <最低額> で出品できます",
                                    "Companion 導入時は /menu から入力出品も可能")));
        } else if (snap.phase() == AuctionService.PhaseView.JOINING) {
            String clock = AuctionLogic.formatClock(snap.remainMs());
            String minCoins = AuctionLogic.formatBidCoins(snap.minMinor(), snap.scale());
            ItemStack statusIcon =
                    snap.itemStack() != null ? snap.itemStack().clone() : new ItemStack(Material.NAME_TAG);
            ItemMeta sm = statusIcon.getItemMeta();
            if (sm != null) {
                sm.displayName(line("告知中: " + snap.itemName(), NamedTextColor.GOLD));
                sm.lore(
                        List.of(
                                line("出品者: " + snap.sellerName(), NamedTextColor.GRAY),
                                line("最低額: " + minCoins, NamedTextColor.WHITE),
                                line("開始まで: " + clock, NamedTextColor.YELLOW),
                                line("参加者: " + snap.participantCount() + "人", NamedTextColor.AQUA)));
                statusIcon.setItemMeta(sm);
            }
            inv.setItem(4, statusIcon);
            if (snap.callerIsSeller()) {
                boolean confirming =
                        holder.confirmCancelLotId != null
                                && snap.lotId() != null
                                && snap.lotId().equals(holder.confirmCancelLotId);
                inv.setItem(
                        13,
                        button(
                                confirming ? Material.TNT : Material.RED_CONCRETE,
                                confirming ? ACT_CONFIRM_CANCEL : ACT_REQ_CANCEL,
                                confirming ? "もう一度クリックで取消確定" : "出品を取り消す",
                                NamedTextColor.RED,
                                List.of(confirming ? "アイテムは持ち物に戻ります" : "入札開始前のみ取り消せます")));
            } else if (snap.callerJoined()) {
                inv.setItem(
                        13,
                        button(
                                Material.LIME_CONCRETE,
                                "noop",
                                "参加済み",
                                NamedTextColor.GREEN,
                                List.of("開始まで " + clock + " お待ちください")));
            } else {
                inv.setItem(
                        13,
                        button(
                                Material.EMERALD,
                                ACT_JOIN,
                                "オークションに参加する",
                                NamedTextColor.GREEN,
                                List.of("クリックで参加登録します")));
            }
        } else if (snap.phase() == AuctionService.PhaseView.BIDDING) {
            holder.confirmCancelLotId = null;
            String clock = AuctionLogic.formatClock(snap.remainMs());
            String minCoins = AuctionLogic.formatBidCoins(snap.minMinor(), snap.scale());
            String highCoins =
                    snap.highMinor() > 0L
                            ? AuctionLogic.formatBidCoins(snap.highMinor(), snap.scale())
                            : "なし";
            ItemStack statusIcon =
                    snap.itemStack() != null ? snap.itemStack().clone() : new ItemStack(Material.NAME_TAG);
            ItemMeta sm = statusIcon.getItemMeta();
            if (sm != null) {
                sm.displayName(line("入札中: " + snap.itemName(), NamedTextColor.GOLD));
                sm.lore(
                        List.of(
                                line("出品者: " + snap.sellerName(), NamedTextColor.GRAY),
                                line("最低額: " + minCoins, NamedTextColor.GRAY),
                                line(
                                        "最高額: " + highCoins + (snap.highMinor() > 0L ? " (" + snap.highBidderName() + ")" : ""),
                                        NamedTextColor.WHITE),
                                line("残り時間: " + clock, NamedTextColor.YELLOW)));
                statusIcon.setItemMeta(sm);
            }
            inv.setItem(4, statusIcon);
            if (snap.callerJoined() && !snap.callerIsSeller()) {
                long b10 = AuctionHubPanelProvider.incrementalBidMinor(snap, 10L);
                long b100 = AuctionHubPanelProvider.incrementalBidMinor(snap, 100L);
                long b1000 = AuctionHubPanelProvider.incrementalBidMinor(snap, 1_000L);
                inv.setItem(
                        11,
                        button(
                                Material.GOLD_NUGGET,
                                ACT_BID_10,
                                "+10 で入札",
                                NamedTextColor.YELLOW,
                                List.of("入札額: " + AuctionLogic.formatBidCoins(b10, snap.scale()))));
                inv.setItem(
                        13,
                        button(
                                Material.GOLD_INGOT,
                                ACT_BID_100,
                                "+100 で入札",
                                NamedTextColor.GOLD,
                                List.of("入札額: " + AuctionLogic.formatBidCoins(b100, snap.scale()))));
                inv.setItem(
                        15,
                        button(
                                Material.GOLD_BLOCK,
                                ACT_BID_1000,
                                "+1,000 で入札",
                                NamedTextColor.GREEN,
                                List.of("入札額: " + AuctionLogic.formatBidCoins(b1000, snap.scale()))));
            } else {
                inv.setItem(
                        13,
                        button(
                                Material.BARRIER,
                                "noop",
                                snap.callerIsSeller() ? "出品者は入札できません" : "未参加のため入札できません",
                                NamedTextColor.RED,
                                List.of("告知中に参加したプレイヤーのみ入札できます")));
            }
        } else {
            holder.confirmCancelLotId = null;
            inv.setItem(
                    13,
                    button(
                            Material.CLOCK,
                            "noop",
                            "精算中…",
                            NamedTextColor.YELLOW,
                            List.of(snap.itemName())));
        }

        inv.setItem(
                22,
                button(
                        Material.CLOCK,
                        ACT_REFRESH,
                        "最新状態に更新",
                        NamedTextColor.AQUA,
                        List.of("クリックで再読み込み")));
        inv.setItem(
                26,
                button(
                        Material.BARRIER,
                        ACT_CLOSE,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of("メニューへ戻る / 閉じる")));
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        String action = readAction(clicked);
        if (action == null || "noop".equals(action)) {
            return;
        }
        switch (action) {
            case ACT_REFRESH -> {
                paint(player, holder);
                player.updateInventory();
            }
            case ACT_CLOSE -> {
                player.closeInventory();
                try {
                    plugin.getServer()
                            .getScheduler()
                            .runTask(
                                    plugin,
                                    () -> {
                                        if (player.isOnline()
                                                && plugin.getServer()
                                                        .getPluginManager()
                                                        .isPluginEnabled("FuguCommandHub")) {
                                            player.performCommand("menu");
                                        }
                                    });
                } catch (RuntimeException ignored) {
                    // Ignore during shutdown.
                }
            }
            case ACT_JOIN -> {
                AuctionService.ActionOutcome res = service.joinFromUi(player);
                player.sendMessage(res.message());
                paint(player, holder);
                player.updateInventory();
            }
            case ACT_REQ_CANCEL -> {
                AuctionService.StatusSnapshot snap = service.statusSnapshot(player.getUniqueId());
                if (snap.phase() == AuctionService.PhaseView.JOINING && snap.callerIsSeller()) {
                    holder.confirmCancelLotId = snap.lotId();
                }
                paint(player, holder);
                player.updateInventory();
            }
            case ACT_CONFIRM_CANCEL -> {
                holder.confirmCancelLotId = null;
                AuctionService.ActionOutcome res = service.cancelFromUi(player);
                player.sendMessage(res.message());
                paint(player, holder);
                player.updateInventory();
            }
            case ACT_BID_10 -> quickBid(player, holder, 10L);
            case ACT_BID_100 -> quickBid(player, holder, 100L);
            case ACT_BID_1000 -> quickBid(player, holder, 1_000L);
            default -> {}
        }
    }

    private void quickBid(Player player, Holder holder, long deltaMajor) {
        AuctionService.StatusSnapshot snap = service.statusSnapshot(player.getUniqueId());
        long amount = AuctionHubPanelProvider.incrementalBidMinor(snap, deltaMajor);
        AuctionService.ActionOutcome res = service.bidFromUi(player, amount);
        player.sendMessage(res.message());
        paint(player, holder);
        player.updateInventory();
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    private String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(actionKey, PersistentDataType.STRING);
    }

    private ItemStack button(
            Material material, String action, String name, NamedTextColor color, List<String> loreLines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(line(name, color));
            List<Component> lore = new ArrayList<>();
            for (String row : loreLines) {
                if (row != null && !row.isBlank()) {
                    lore.add(line(row, NamedTextColor.GRAY));
                }
            }
            meta.lore(lore);
            if (action != null && !action.isBlank()) {
                meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack filler() {
        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = pane.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
            pane.setItemMeta(meta);
        }
        return pane;
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text == null ? "" : text, color).decoration(TextDecoration.ITALIC, false);
    }

    static final class Holder implements InventoryHolder {
        final UUID playerId;
        UUID confirmCancelLotId;
        Inventory inventory;

        Holder(UUID playerId) {
            this.playerId = playerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
