package dev.fugu.auction;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * 54-slot vanilla chest GUI for the permanent Auction House ({@code /menu} style, non-neon).
 */
final class AuctionHouseGui {
    static final int SIZE = 54;
    static final int PAGE_SIZE = 36;
    static final int CONTENT_START = 9;
    static final int CONTENT_END = 44;

    static final int SLOT_CAT_ALL = 0;
    static final int SLOT_CAT_WEAPON = 1;
    static final int SLOT_CAT_ARMOR = 2;
    static final int SLOT_CAT_TOOL = 3;
    static final int SLOT_CAT_BOOK = 4;
    static final int SLOT_CAT_MATERIAL = 5;
    static final int SLOT_SORT = 6;
    static final int SLOT_MINE = 7;
    static final int SLOT_HISTORY = 8;

    static final int SLOT_PREV = 45;
    static final int SLOT_PAGE_INFO = 46;
    static final int SLOT_NEXT = 47;
    static final int SLOT_CLAIM = 49;
    static final int SLOT_LIVE = 50;
    static final int SLOT_SEARCH_HINT = 51;
    static final int SLOT_CLOSE = 53;

    static final String TAB_BROWSE = "BROWSE";
    static final String TAB_MINE = "MINE";
    static final String TAB_HISTORY = "HISTORY";

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(ZoneId.of("Asia/Tokyo"));

    static final class Holder implements InventoryHolder {
        final UUID viewerId;
        final String tab;
        final AuctionHouseItemInspector.Category category;
        final AuctionHouseStore.SortOrder sort;
        final String query;
        final int page;
        final int totalPages;
        final Map<Integer, String> slotListingIds = new HashMap<>();
        Inventory inventory;

        Holder(
                UUID viewerId,
                String tab,
                AuctionHouseItemInspector.Category category,
                AuctionHouseStore.SortOrder sort,
                String query,
                int page,
                int totalPages) {
            this.viewerId = viewerId;
            this.tab = tab;
            this.category = category;
            this.sort = sort;
            this.query = query == null ? "" : query;
            this.page = page;
            this.totalPages = totalPages;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }

        String listingAt(int slot) {
            return slotListingIds.get(slot);
        }
    }

    private final AuctionHouseService house;
    private final AuctionService liveService;

    AuctionHouseGui(AuctionHouseService house, AuctionService liveService) {
        this.house = house;
        this.liveService = liveService;
    }

    void openBrowse(Player player) {
        open(
                player,
                TAB_BROWSE,
                AuctionHouseItemInspector.Category.ALL,
                AuctionHouseStore.SortOrder.NEWEST,
                "",
                0);
    }

    void openBrowse(
            Player player,
            AuctionHouseItemInspector.Category category,
            AuctionHouseStore.SortOrder sort,
            String query,
            int page) {
        open(player, TAB_BROWSE, category, sort, query, page);
    }

    void openMine(Player player) {
        open(
                player,
                TAB_MINE,
                AuctionHouseItemInspector.Category.ALL,
                AuctionHouseStore.SortOrder.NEWEST,
                "",
                0);
    }

    void openHistory(Player player) {
        open(
                player,
                TAB_HISTORY,
                AuctionHouseItemInspector.Category.ALL,
                AuctionHouseStore.SortOrder.NEWEST,
                "",
                0);
    }

    void open(
            Player player,
            String tab,
            AuctionHouseItemInspector.Category category,
            AuctionHouseStore.SortOrder sort,
            String query,
            int requestedPage) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!house.isEnabled()) {
            player.sendMessage(AuctionTexts.personalText("オークションハウスは現在停止中です。"));
            return;
        }
        AuctionHouseItemInspector.Category cat =
                category == null ? AuctionHouseItemInspector.Category.ALL : category;
        AuctionHouseStore.SortOrder order =
                sort == null ? AuctionHouseStore.SortOrder.NEWEST : sort;
        String normalizedTab = normalizeTab(tab);
        String cleanQuery = query == null ? "" : query.trim();
        UUID playerId = player.getUniqueId();

        List<AuctionHouseStore.Listing> listings = List.of();
        List<AuctionHouseStore.HistoryEntry> history = List.of();
        int myActiveCount = 0;
        try {
            myActiveCount = house.store().countActiveBySeller(playerId);
            if (TAB_MINE.equals(normalizedTab)) {
                listings = house.store().listActiveBySeller(playerId);
            } else if (TAB_HISTORY.equals(normalizedTab)) {
                history = house.store().listRecentHistory(AuctionHouseStore.MAX_HISTORY_QUERY);
            } else {
                listings = house.store().queryActive(cat, cleanQuery, order);
            }
        } catch (IOException ex) {
            player.sendMessage(AuctionTexts.personalText("出品一覧の読み込みに失敗しました。"));
            return;
        }

        int totalItems = TAB_HISTORY.equals(normalizedTab) ? history.size() : listings.size();
        int totalPages = Math.max(1, (totalItems + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(0, Math.min(requestedPage, totalPages - 1));

        Component title =
                Component.text(titleText(normalizedTab, cat, cleanQuery), NamedTextColor.GOLD, TextDecoration.BOLD);
        Holder holder = new Holder(playerId, normalizedTab, cat, order, cleanQuery, page, totalPages);
        Inventory inv = Bukkit.createInventory(holder, SIZE, title);
        holder.inventory = inv;

        ItemStack pane = filler();
        for (int i = 45; i < SIZE; i++) {
            inv.setItem(i, pane);
        }

        // Top row (0..8): Category filter tabs + Sort + My Listings + History
        inv.setItem(
                SLOT_CAT_ALL,
                categoryButton(
                        Material.COMPASS,
                        AuctionHouseItemInspector.Category.ALL,
                        TAB_BROWSE.equals(normalizedTab) && cat == AuctionHouseItemInspector.Category.ALL));
        inv.setItem(
                SLOT_CAT_WEAPON,
                categoryButton(
                        Material.DIAMOND_SWORD,
                        AuctionHouseItemInspector.Category.WEAPON,
                        TAB_BROWSE.equals(normalizedTab) && cat == AuctionHouseItemInspector.Category.WEAPON));
        inv.setItem(
                SLOT_CAT_ARMOR,
                categoryButton(
                        Material.DIAMOND_CHESTPLATE,
                        AuctionHouseItemInspector.Category.ARMOR,
                        TAB_BROWSE.equals(normalizedTab) && cat == AuctionHouseItemInspector.Category.ARMOR));
        inv.setItem(
                SLOT_CAT_TOOL,
                categoryButton(
                        Material.DIAMOND_PICKAXE,
                        AuctionHouseItemInspector.Category.TOOL,
                        TAB_BROWSE.equals(normalizedTab) && cat == AuctionHouseItemInspector.Category.TOOL));
        inv.setItem(
                SLOT_CAT_BOOK,
                categoryButton(
                        Material.ENCHANTED_BOOK,
                        AuctionHouseItemInspector.Category.BOOK,
                        TAB_BROWSE.equals(normalizedTab) && cat == AuctionHouseItemInspector.Category.BOOK));
        inv.setItem(
                SLOT_CAT_MATERIAL,
                categoryButton(
                        Material.DIAMOND,
                        AuctionHouseItemInspector.Category.MATERIAL,
                        TAB_BROWSE.equals(normalizedTab) && cat == AuctionHouseItemInspector.Category.MATERIAL));
        inv.setItem(SLOT_SORT, sortButton(order));
        inv.setItem(
                SLOT_MINE,
                myListingsButton(
                        myActiveCount,
                        house.config().maxListingsPerPlayer(),
                        TAB_MINE.equals(normalizedTab)));
        inv.setItem(SLOT_HISTORY, historyButton(TAB_HISTORY.equals(normalizedTab)));

        // Center rows (9..44)
        long now = System.currentTimeMillis();
        int start = page * PAGE_SIZE;
        if (TAB_HISTORY.equals(normalizedTab)) {
            if (history.isEmpty()) {
                inv.setItem(22, emptyIndicator("取引履歴はまだありません"));
            } else {
                for (int i = 0; i < PAGE_SIZE && start + i < history.size(); i++) {
                    inv.setItem(CONTENT_START + i, renderHistoryItem(history.get(start + i)));
                }
            }
        } else {
            if (listings.isEmpty()) {
                String emptyMsg =
                        TAB_MINE.equals(normalizedTab)
                                ? "出品中のアイテムはありません（/auction post <開始額> [即決額]）"
                                : (cleanQuery.isEmpty()
                                        ? "該当する出品はありません"
                                        : "検索「" + cleanQuery + "」に一致する出品はありません");
                inv.setItem(22, emptyIndicator(emptyMsg));
            } else {
                boolean mineView = TAB_MINE.equals(normalizedTab);
                for (int i = 0; i < PAGE_SIZE && start + i < listings.size(); i++) {
                    AuctionHouseStore.Listing listing = listings.get(start + i);
                    int slot = CONTENT_START + i;
                    inv.setItem(slot, renderListingItem(listing, playerId, mineView, now));
                    holder.slotListingIds.put(slot, listing.id());
                }
            }
        }

        // Bottom row (45..53)
        if (page > 0) {
            inv.setItem(
                    SLOT_PREV,
                    simpleButton(
                            Material.ARROW,
                            "前のページ",
                            NamedTextColor.AQUA,
                            List.of("ページ " + page + " へ戻る")));
        }
        inv.setItem(
                SLOT_PAGE_INFO,
                pageInfoButton(playerId, page, totalPages, totalItems, cat, order, cleanQuery));
        if (page + 1 < totalPages) {
            inv.setItem(
                    SLOT_NEXT,
                    simpleButton(
                            Material.ARROW,
                            "次のページ",
                            NamedTextColor.AQUA,
                            List.of("ページ " + (page + 2) + " へ進む")));
        }

        int pendingCount = house.pendingCount(playerId);
        inv.setItem(SLOT_CLAIM, claimButton(pendingCount));
        inv.setItem(SLOT_LIVE, liveStatusButton());
        inv.setItem(SLOT_SEARCH_HINT, searchHintButton(cleanQuery));
        inv.setItem(
                SLOT_CLOSE,
                simpleButton(Material.BARRIER, "閉じる", NamedTextColor.RED, List.of("メニューを閉じる")));

        player.openInventory(inv);
    }

    private ItemStack renderListingItem(
            AuctionHouseStore.Listing l, UUID viewerId, boolean mineView, long nowMs) {
        ItemStack stack = decodeDisplayStack(l.itemB64(), l.material(), l.amount());
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        List<Component> lore = new ArrayList<>();
        if (meta.hasLore() && meta.lore() != null) {
            lore.addAll(meta.lore());
        }
        int scale = house.config().scale();
        long minNext =
                AuctionHouseService.minNextBidMinor(
                        l.startMinor(),
                        l.currentBidMinor(),
                        l.bidCount(),
                        house.config().minBidIncrementBps(),
                        scale);
        long remMs = Math.max(0L, l.endsAtMs() - nowMs);
        boolean own = viewerId != null && viewerId.equals(l.sellerUuid());

        lore.add(line("──────────────", NamedTextColor.DARK_GRAY));
        lore.add(line("出品ID: #" + l.shortId(), NamedTextColor.GRAY));
        lore.add(line("出品者: " + l.sellerName(), NamedTextColor.YELLOW));
        if (l.bidCount() > 0) {
            lore.add(
                    line(
                            "現在額: "
                                    + AuctionLogic.formatBidCoins(l.currentBidMinor(), scale)
                                    + "（入札 "
                                    + l.bidCount()
                                    + "件 / "
                                    + (l.bidderName() == null ? "" : l.bidderName())
                                    + "）",
                            NamedTextColor.GOLD));
        } else {
            lore.add(
                    line(
                            "開始額: "
                                    + AuctionLogic.formatBidCoins(l.startMinor(), scale)
                                    + "（入札なし）",
                            NamedTextColor.WHITE));
        }
        lore.add(line("次回最低入札: " + AuctionLogic.formatBidCoins(minNext, scale), NamedTextColor.AQUA));
        if (l.buyoutMinor() > 0L) {
            lore.add(
                    line(
                            "即決額: " + AuctionLogic.formatBidCoins(l.buyoutMinor(), scale),
                            NamedTextColor.GREEN));
        }
        lore.add(line("残り時間: " + AuctionHouseService.formatRemainingShort(remMs), NamedTextColor.YELLOW));
        if (l.affixSummary() != null && !l.affixSummary().isBlank()) {
            lore.add(line("付加効果: " + l.affixSummary(), NamedTextColor.LIGHT_PURPLE));
        }
        if (l.cursed()) {
            lore.add(line("⚠ 呪い付きアイテム（即決時は2回クリック確認）", NamedTextColor.RED));
        }
        if (mineView) {
            if (l.bidCount() == 0) {
                lore.add(line("クリック: 出品キャンセル（アイテム返却）", NamedTextColor.RED));
            } else {
                lore.add(line("入札ありのためキャンセル不可", NamedTextColor.GRAY));
            }
        } else if (own) {
            lore.add(line("自分の出品（[自分の出品]タブから取消可）", NamedTextColor.GRAY));
        } else {
            boolean buyoutConfirm =
                    l.buyoutMinor() > 0L
                            && AuctionHouseGuiListener.needsBuyoutConfirm(
                                    l.buyoutMinor(),
                                    l.cursed(),
                                    house.config().buyoutConfirmThresholdMinor());
            if (l.buyoutMinor() > 0L && minNext >= l.buyoutMinor()) {
                lore.add(
                        line(
                                "左クリック: 即決購入（"
                                        + AuctionLogic.formatBidCoins(l.buyoutMinor(), scale)
                                        + "）"
                                        + (buyoutConfirm ? " ※2回確認" : ""),
                                NamedTextColor.GREEN));
            } else {
                lore.add(
                        line(
                                "左クリック: 入札（" + AuctionLogic.formatBidCoins(minNext, scale) + "）",
                                NamedTextColor.AQUA));
            }
            if (l.buyoutMinor() > 0L) {
                lore.add(
                        line(
                                "右クリック: 即決購入（"
                                        + AuctionLogic.formatBidCoins(l.buyoutMinor(), scale)
                                        + "）"
                                        + (buyoutConfirm ? " ※2回確認" : ""),
                                NamedTextColor.GREEN));
            }
        }
        meta.lore(lore);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack renderHistoryItem(AuctionHouseStore.HistoryEntry h) {
        Material mat = Material.matchMaterial(h.material());
        if (mat == null || AuctionTexts.isAir(mat)) {
            mat = Material.PAPER;
        }
        ItemStack stack = new ItemStack(mat, Math.max(1, Math.min(64, h.amount())));
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        int scale = house.config().scale();
        meta.displayName(
                Component.text(h.displayName() + " x" + h.amount(), NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        lore.add(
                line(
                        (h.buyout() ? "[即決] " : "[落札] ")
                                + AuctionLogic.formatBidCoins(h.priceMinor(), scale),
                        h.buyout() ? NamedTextColor.GREEN : NamedTextColor.AQUA));
        lore.add(line("出品者: " + h.sellerName() + " → 購入者: " + h.buyerName(), NamedTextColor.WHITE));
        lore.add(
                line(
                        "税: "
                                + AuctionLogic.formatExactNumber(h.taxMinor(), scale)
                                + " / 受取: "
                                + AuctionLogic.formatSettleCoins(h.netMinor(), scale),
                        NamedTextColor.GRAY));
        lore.add(line("成立日時: " + TIME_FMT.format(Instant.ofEpochMilli(h.settledAtMs())), NamedTextColor.GRAY));
        meta.lore(lore);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack decodeDisplayStack(String itemB64, String materialName, int amount) {
        if (itemB64 != null && !itemB64.isBlank()) {
            try {
                ItemStack decoded = ItemStack.deserializeBytes(Base64.getDecoder().decode(itemB64));
                if (decoded != null && !AuctionTexts.isAir(decoded.getType())) {
                    return decoded.clone();
                }
            } catch (RuntimeException ignored) {
                // fall back to material icon
            }
        }
        Material mat = Material.matchMaterial(materialName == null ? "" : materialName);
        if (mat == null || AuctionTexts.isAir(mat)) {
            mat = Material.PAPER;
        }
        return new ItemStack(mat, Math.max(1, Math.min(64, amount)));
    }

    private static ItemStack categoryButton(
            Material material, AuctionHouseItemInspector.Category cat, boolean selected) {
        List<String> lore = new ArrayList<>();
        lore.add(selected ? "[選択中のカテゴリ]" : "クリックでこのカテゴリを表示");
        return simpleButton(
                material,
                (selected ? "▶ " : "") + cat.label(),
                selected ? NamedTextColor.GOLD : NamedTextColor.AQUA,
                lore);
    }

    private static ItemStack sortButton(AuctionHouseStore.SortOrder active) {
        List<String> lore = new ArrayList<>();
        for (AuctionHouseStore.SortOrder s : AuctionHouseStore.SortOrder.values()) {
            lore.add((s == active ? "▶ " : "  ") + s.label());
        }
        lore.add("クリックで並び順を切替");
        return simpleButton(Material.HOPPER, "並び替え: " + active.label(), NamedTextColor.YELLOW, lore);
    }

    private static ItemStack myListingsButton(int myCount, int maxPerPlayer, boolean selected) {
        return simpleButton(
                Material.CHEST,
                (selected ? "▶ " : "") + "自分の出品 (" + myCount + "/" + maxPerPlayer + ")",
                selected ? NamedTextColor.GOLD : NamedTextColor.YELLOW,
                List.of("自分の出品一覧とキャンセル", "出品: /auction post <開始額> [即決額] [時間h]"));
    }

    private static ItemStack historyButton(boolean selected) {
        return simpleButton(
                Material.WRITABLE_BOOK,
                (selected ? "▶ " : "") + "取引履歴",
                selected ? NamedTextColor.GOLD : NamedTextColor.YELLOW,
                List.of("直近の落札・即決履歴を表示"));
    }

    private ItemStack pageInfoButton(
            UUID playerId,
            int page,
            int totalPages,
            int totalItems,
            AuctionHouseItemInspector.Category cat,
            AuctionHouseStore.SortOrder order,
            String query) {
        List<String> lore = new ArrayList<>();
        Optional<Long> bal = house.economy().balanceMinor(playerId);
        if (bal.isPresent()) {
            lore.add("残高: " + AuctionLogic.formatBidCoins(bal.get(), house.config().scale()));
        }
        lore.add("件数: " + totalItems + "件 | カテゴリ: " + cat.label());
        lore.add("並び順: " + order.label() + " | 手数料: " + house.config().taxPercent() + "%");
        if (!query.isBlank()) {
            lore.add("検索中: 「" + query + "」");
        }
        return simpleButton(
                Material.PAPER,
                "ページ " + (page + 1) + " / " + totalPages,
                NamedTextColor.YELLOW,
                lore);
    }

    private static ItemStack claimButton(int pendingCount) {
        return simpleButton(
                Material.ENDER_CHEST,
                "未受取回収 (" + pendingCount + "件)",
                pendingCount > 0 ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                pendingCount > 0
                        ? List.of("クリックで未受取アイテムを受け取る", "/auction claim でも回収できます")
                        : List.of("未受取アイテムはありません"));
    }

    private ItemStack liveStatusButton() {
        boolean active = liveService != null && liveService.isLiveActive();
        String summary = liveService == null ? "" : liveService.liveSummary();
        if (active) {
            return simpleButton(
                    Material.BELL,
                    "ライブオークション開催中！",
                    NamedTextColor.GOLD,
                    List.of(summary, "クリックで /auction join に参加"));
        }
        return simpleButton(
                Material.BELL,
                "ライブオークション（待機中）",
                NamedTextColor.GRAY,
                List.of("現在ライブ開催はありません", "開始: /auction live <開始額> または /auction sell <開始額>"));
    }

    private static ItemStack searchHintButton(String query) {
        List<String> lore = new ArrayList<>();
        lore.add("出品: /auction post <開始額> [即決額] [時間h]");
        lore.add("検索: /auction search <キーワード>");
        lore.add("入札: /auction bid <ID> <金額>");
        lore.add("即決: /auction buy <ID>");
        if (!query.isBlank()) {
            lore.add("クリックで検索フィルタ「" + query + "」を解除");
        }
        return simpleButton(
                Material.OAK_SIGN,
                query.isBlank() ? "検索・出品のヒント" : "検索中: " + query + "（クリックで解除）",
                query.isBlank() ? NamedTextColor.AQUA : NamedTextColor.YELLOW,
                lore);
    }

    private static ItemStack emptyIndicator(String msg) {
        return simpleButton(Material.PAPER, msg, NamedTextColor.GRAY, List.of());
    }

    private static ItemStack filler() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack simpleButton(
            Material material, String title, NamedTextColor color, List<String> loreLines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            for (String s : loreLines) {
                lore.add(line(s, NamedTextColor.GRAY));
            }
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text == null ? "" : text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static String titleText(
            String tab, AuctionHouseItemInspector.Category cat, String query) {
        if (TAB_MINE.equals(tab)) {
            return "オークションハウス｜自分の出品";
        }
        if (TAB_HISTORY.equals(tab)) {
            return "オークションハウス｜取引履歴";
        }
        if (!query.isBlank()) {
            return "オークションハウス｜検索: " + (query.length() > 12 ? query.substring(0, 12) : query);
        }
        return "オークションハウス｜" + cat.label();
    }

    private static String normalizeTab(String raw) {
        if (raw == null) {
            return TAB_BROWSE;
        }
        return switch (raw.trim().toUpperCase(java.util.Locale.ROOT)) {
            case TAB_MINE -> TAB_MINE;
            case TAB_HISTORY -> TAB_HISTORY;
            default -> TAB_BROWSE;
        };
    }
}
