package dev.fugu.auction;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Click/drag handler and 2-click buyout confirmation guard (10s window) for {@link AuctionHouseGui}.
 */
final class AuctionHouseGuiListener implements Listener {
    static final long CONFIRM_WINDOW_MS = 10_000L;

    record PendingConfirm(String listingId, long expiresAtMs) {}

    private final JavaPlugin plugin;
    private final AuctionHouseService house;
    private final AuctionHouseGui gui;
    private final AuctionService liveService;
    private final Map<UUID, PendingConfirm> confirms = new ConcurrentHashMap<>();

    AuctionHouseGuiListener(
            JavaPlugin plugin,
            AuctionHouseService house,
            AuctionHouseGui gui,
            AuctionService liveService) {
        this.plugin = plugin;
        this.house = house;
        this.gui = gui;
        this.liveService = liveService;
    }

    public static boolean needsBuyoutConfirm(
            long buyoutMinor, boolean cursed, long thresholdMinor) {
        if (buyoutMinor <= 0L) {
            return false;
        }
        return cursed || (thresholdMinor > 0L && buyoutMinor >= thresholdMinor);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof AuctionHouseGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        ClickType click = event.getClick();
        if (click != ClickType.LEFT && click != ClickType.RIGHT) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int rawSlot = event.getRawSlot();
        if (rawSlot < 0 || rawSlot >= AuctionHouseGui.SIZE) {
            return;
        }
        clickSound(player);

        switch (rawSlot) {
            case AuctionHouseGui.SLOT_CAT_ALL ->
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.openBrowse(
                                            player,
                                            AuctionHouseItemInspector.Category.ALL,
                                            holder.sort,
                                            holder.query,
                                            0));
            case AuctionHouseGui.SLOT_CAT_WEAPON ->
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.openBrowse(
                                            player,
                                            AuctionHouseItemInspector.Category.WEAPON,
                                            holder.sort,
                                            holder.query,
                                            0));
            case AuctionHouseGui.SLOT_CAT_ARMOR ->
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.openBrowse(
                                            player,
                                            AuctionHouseItemInspector.Category.ARMOR,
                                            holder.sort,
                                            holder.query,
                                            0));
            case AuctionHouseGui.SLOT_CAT_TOOL ->
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.openBrowse(
                                            player,
                                            AuctionHouseItemInspector.Category.TOOL,
                                            holder.sort,
                                            holder.query,
                                            0));
            case AuctionHouseGui.SLOT_CAT_BOOK ->
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.openBrowse(
                                            player,
                                            AuctionHouseItemInspector.Category.BOOK,
                                            holder.sort,
                                            holder.query,
                                            0));
            case AuctionHouseGui.SLOT_CAT_MATERIAL ->
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.openBrowse(
                                            player,
                                            AuctionHouseItemInspector.Category.MATERIAL,
                                            holder.sort,
                                            holder.query,
                                            0));
            case AuctionHouseGui.SLOT_SORT ->
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.openBrowse(
                                            player,
                                            holder.category,
                                            holder.sort.next(),
                                            holder.query,
                                            0));
            case AuctionHouseGui.SLOT_MINE -> deferInventoryAction(player, () -> gui.openMine(player));
            case AuctionHouseGui.SLOT_HISTORY -> deferInventoryAction(player, () -> gui.openHistory(player));
            case AuctionHouseGui.SLOT_PREV -> {
                if (holder.page > 0) {
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.open(
                                            player,
                                            holder.tab,
                                            holder.category,
                                            holder.sort,
                                            holder.query,
                                            holder.page - 1));
                }
            }
            case AuctionHouseGui.SLOT_NEXT -> {
                if (holder.page + 1 < holder.totalPages) {
                    deferInventoryAction(
                            player,
                            () ->
                                    gui.open(
                                            player,
                                            holder.tab,
                                            holder.category,
                                            holder.sort,
                                            holder.query,
                                            holder.page + 1));
                }
            }
            case AuctionHouseGui.SLOT_CLAIM -> {
                house.claimPending(player);
                scheduleRefresh(player, holder);
            }
            case AuctionHouseGui.SLOT_LIVE -> {
                if (liveService != null && liveService.isLiveActive()) {
                    deferInventoryAction(
                            player,
                            () -> {
                                player.closeInventory();
                                player.performCommand("auction join");
                            });
                } else {
                    player.sendMessage(
                            AuctionTexts.personalText(
                                    "現在ライブオークションは開催されていません。/auction live <開始額> で開始できます。"));
                }
            }
            case AuctionHouseGui.SLOT_SEARCH_HINT -> {
                if (!holder.query.isBlank()) {
                    deferInventoryAction(
                            player,
                            () -> gui.openBrowse(player, holder.category, holder.sort, "", 0));
                } else {
                    player.sendMessage(
                            AuctionTexts.personalText(
                                    "検索: /auction search <語> | 出品: /auction post <開始額> [即決額] [時間h]"));
                }
            }
            case AuctionHouseGui.SLOT_CLOSE -> deferInventoryAction(player, player::closeInventory);
            default -> {
                if (rawSlot >= AuctionHouseGui.CONTENT_START && rawSlot <= AuctionHouseGui.CONTENT_END) {
                    handleContentClick(player, holder, rawSlot, click == ClickType.RIGHT);
                }
            }
        }
    }

    private void handleContentClick(
            Player player, AuctionHouseGui.Holder holder, int slot, boolean rightClick) {
        String listingId = holder.listingAt(slot);
        if (listingId == null || listingId.isBlank()) {
            return;
        }
        if (AuctionHouseGui.TAB_MINE.equals(holder.tab)) {
            house.cancelListing(player, listingId);
            scheduleRefresh(player, holder);
            return;
        }
        if (!AuctionHouseGui.TAB_BROWSE.equals(holder.tab)) {
            return;
        }
        AuctionHouseStore.Listing listing;
        try {
            listing = house.store().findById(listingId);
        } catch (IOException ex) {
            player.sendMessage(AuctionTexts.personalText("出品情報の読み込みに失敗しました。"));
            return;
        }
        if (listing == null || !AuctionHouseStore.STATUS_ACTIVE.equals(listing.status())) {
            player.sendMessage(AuctionTexts.personalText("この出品はすでに終了しています。"));
            scheduleRefresh(player, holder);
            return;
        }
        // Skip buyout confirmation and show own-listing message directly when viewer is seller.
        if (listing.sellerUuid().equals(player.getUniqueId())) {
            confirms.remove(player.getUniqueId());
            player.sendMessage(
                    AuctionTexts.personalText(
                            rightClick ? "自分の出品は即決購入できません。" : "自分の出品には入札できません。"));
            return;
        }
        if (rightClick) {
            if (listing.buyoutMinor() <= 0L) {
                player.sendMessage(AuctionTexts.personalText("この出品には即決価格が設定されていません。"));
                return;
            }
            if (!confirmBuyoutOrPrompt(player, listing, true)) {
                return;
            }
            house.buyNow(player, listingId);
            scheduleRefresh(player, holder);
            return;
        }
        long minNext =
                AuctionHouseService.minNextBidMinor(
                        listing.startMinor(),
                        listing.currentBidMinor(),
                        listing.bidCount(),
                        house.config().minBidIncrementBps(),
                        house.config().scale());
        // Left-click at/above buyout triggers buyout: enforce the same 2-click confirmation guard.
        if (listing.buyoutMinor() > 0L && minNext >= listing.buyoutMinor()) {
            if (!confirmBuyoutOrPrompt(player, listing, false)) {
                return;
            }
            house.buyNow(player, listingId);
            scheduleRefresh(player, holder);
            return;
        }
        house.placeBid(player, listingId, minNext);
        scheduleRefresh(player, holder);
    }

    private boolean confirmBuyoutOrPrompt(
            Player player, AuctionHouseStore.Listing listing, boolean rightClick) {
        if (!needsBuyoutConfirm(
                listing.buyoutMinor(),
                listing.cursed(),
                house.config().buyoutConfirmThresholdMinor())) {
            return true;
        }
        long now = System.currentTimeMillis();
        String listingId = listing.id();
        PendingConfirm prev = confirms.get(player.getUniqueId());
        if (prev == null || !listingId.equals(prev.listingId()) || now > prev.expiresAtMs()) {
            confirms.put(player.getUniqueId(), new PendingConfirm(listingId, now + CONFIRM_WINDOW_MS));
            String reason = listing.cursed() ? "呪い付き" : "高額";
            String clickLabel = rightClick ? "右クリック" : "左クリック";
            player.sendMessage(
                    AuctionTexts.personalText(
                            "⚠ "
                                    + reason
                                    + "商品の即決確認: 10秒以内にもう一度"
                                    + clickLabel
                                    + "で確定します（"
                                    + listing.displayName()
                                    + " / "
                                    + AuctionLogic.formatBidCoins(
                                            listing.buyoutMinor(), house.config().scale())
                                    + "）"));
            return false;
        }
        confirms.remove(player.getUniqueId());
        return true;
    }

    private void deferInventoryAction(Player player, Runnable action) {
        if (plugin != null && plugin.isEnabled() && plugin.getServer() != null) {
            plugin.getServer()
                    .getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (player.isOnline()) {
                                    action.run();
                                }
                            });
        } else {
            action.run();
        }
    }

    private void scheduleRefresh(Player player, AuctionHouseGui.Holder prev) {
        if (plugin == null || !plugin.isEnabled() || plugin.getServer() == null) {
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            if (player.getOpenInventory().getTopInventory().getHolder()
                                    instanceof AuctionHouseGui.Holder) {
                                gui.open(
                                        player,
                                        prev.tab,
                                        prev.category,
                                        prev.sort,
                                        prev.query,
                                        prev.page);
                            }
                        },
                        4L);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof AuctionHouseGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof AuctionHouseGui.Holder) {
            confirms.remove(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        confirms.remove(event.getPlayer().getUniqueId());
    }

    private static void clickSound(Player player) {
        if (player.getLocation() != null) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
        }
    }
}
