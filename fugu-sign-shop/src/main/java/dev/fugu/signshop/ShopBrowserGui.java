package dev.fugu.signshop;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** 54-slot /menu-style vanilla chest GUI browser for sign shops. */
public final class ShopBrowserGui {
    static final int SIZE = 54;
    static final int CONTENT_START = 9;
    static final int PAGE_SIZE = 36;

    static final int SLOT_FILTER_ALL = 0;
    static final int SLOT_FILTER_SELL = 1;
    static final int SLOT_FILTER_BUY = 2;
    static final int SLOT_FILTER_IN_STOCK = 3;
    static final int SLOT_HELP = 4;
    static final int SLOT_SORT = 5;
    static final int SLOT_MY_SALES = 7;
    static final int SLOT_CLOSE = 8;

    static final int SLOT_PREV = 45;
    static final int SLOT_PAGE_INFO = 49;
    static final int SLOT_SEARCH_BADGE = 51;
    static final int SLOT_NEXT = 53;

    private final ShopStore store;
    private final ShopPricing pricing;
    private final ShopSalesLedger salesLedger;

    public ShopBrowserGui(ShopStore store, ShopPricing pricing, ShopSalesLedger salesLedger) {
        this.store = store;
        this.pricing = pricing;
        this.salesLedger = salesLedger;
    }

    public void open(
            Player player,
            ShopBrowser.FilterMode filter,
            ShopBrowser.SortMode sort,
            String query,
            int requestedPage) {
        if (player == null) {
            return;
        }
        ShopBrowser.FilterMode effectiveFilter =
                filter == null ? ShopBrowser.FilterMode.ALL : filter;
        ShopBrowser.SortMode effectiveSort =
                sort == null ? ShopBrowser.SortMode.DEFAULT : sort;
        String effectiveQuery = query == null ? "" : query.trim();

        List<ShopBrowser.Entry> all = ShopBrowser.browse(store, ShopVisuals::stockForSign);
        List<ShopBrowser.Entry> filtered =
                ShopBrowser.filterAndSort(
                        all,
                        effectiveFilter,
                        effectiveSort,
                        effectiveQuery,
                        shop -> pricing.quoteFor(shop).amountMinor());

        int totalPages = totalPages(filtered.size());
        int page = clampPage(requestedPage, totalPages);

        Holder holder = new Holder(effectiveFilter, effectiveSort, effectiveQuery, page, totalPages);
        Inventory inv =
                Bukkit.createInventory(
                        holder,
                        SIZE,
                        Component.text("看板店ブラウザー", NamedTextColor.GOLD, TextDecoration.BOLD));
        holder.inventory = inv;

        ItemStack pane = filler();
        for (int s = 0; s < CONTENT_START; s++) {
            inv.setItem(s, pane);
        }
        for (int s = CONTENT_START + PAGE_SIZE; s < SIZE; s++) {
            inv.setItem(s, pane);
        }

        inv.setItem(
                SLOT_FILTER_ALL,
                filterButton(Material.COMPASS, ShopBrowser.FilterMode.ALL, effectiveFilter));
        inv.setItem(
                SLOT_FILTER_SELL,
                filterButton(Material.EMERALD, ShopBrowser.FilterMode.SELL, effectiveFilter));
        inv.setItem(
                SLOT_FILTER_BUY,
                filterButton(Material.GOLD_INGOT, ShopBrowser.FilterMode.BUY, effectiveFilter));
        inv.setItem(
                SLOT_FILTER_IN_STOCK,
                filterButton(Material.CHEST, ShopBrowser.FilterMode.IN_STOCK, effectiveFilter));
        inv.setItem(SLOT_HELP, helpButton());
        inv.setItem(SLOT_SORT, sortButton(effectiveSort));
        inv.setItem(SLOT_MY_SALES, salesButton(player));
        inv.setItem(
                SLOT_CLOSE,
                button(
                        Material.BARRIER,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of(plain("クリックで画面を閉じる", NamedTextColor.GRAY))));

        if (filtered.isEmpty()) {
            inv.setItem(
                    22,
                    button(
                            Material.BARRIER,
                            "該当する看板店がありません",
                            NamedTextColor.RED,
                            List.of(
                                    plain("フィルターや検索条件を変更してみてください", NamedTextColor.GRAY),
                                    plain("チャット一覧: /fugushop browse", NamedTextColor.DARK_GRAY))));
        } else {
            int from = page * PAGE_SIZE;
            int to = Math.min(filtered.size(), from + PAGE_SIZE);
            for (int i = from; i < to; i++) {
                int slot = CONTENT_START + (i - from);
                ShopBrowser.Entry entry = filtered.get(i);
                holder.slotShops.put(slot, entry);
                ShopPricing.Quote renderedQuote = pricing.quoteFor(entry.shop());
                holder.slotQuotedMinor.put(
                        slot,
                        renderedQuote != null
                                ? renderedQuote.amountMinor()
                                : entry.shop().unitPriceMinor());
                inv.setItem(slot, buildShopIcon(entry, player));
            }
        }

        if (page > 0) {
            inv.setItem(
                    SLOT_PREV,
                    button(
                            Material.ARROW,
                            "◀ 前のページ",
                            NamedTextColor.AQUA,
                            List.of(plain("ページ " + page + " / " + totalPages, NamedTextColor.GRAY))));
        }
        List<Component> pageLore = new ArrayList<>();
        pageLore.add(
                plain(
                        "表示件数: " + filtered.size() + " 件（全 " + all.size() + " 件）",
                        NamedTextColor.GRAY));
        pageLore.add(
                plain(
                        "絞込: " + effectiveFilter.label() + " / 並び替え: " + effectiveSort.label(),
                        NamedTextColor.GRAY));
        if (!effectiveQuery.isEmpty()) {
            pageLore.add(plain("検索語: " + effectiveQuery, NamedTextColor.YELLOW));
        }
        inv.setItem(
                SLOT_PAGE_INFO,
                button(
                        Material.PAPER,
                        "ページ " + (page + 1) + " / " + totalPages,
                        NamedTextColor.GOLD,
                        pageLore));
        if (!effectiveQuery.isEmpty()) {
            inv.setItem(
                    SLOT_SEARCH_BADGE,
                    button(
                            Material.NAME_TAG,
                            "検索: " + effectiveQuery,
                            NamedTextColor.YELLOW,
                            List.of(
                                    plain("一致: " + filtered.size() + " 件", NamedTextColor.GRAY),
                                    plain("クリックで検索条件をクリア", NamedTextColor.AQUA))));
        }
        if (page + 1 < totalPages) {
            inv.setItem(
                    SLOT_NEXT,
                    button(
                            Material.ARROW,
                            "次のページ ▶",
                            NamedTextColor.AQUA,
                            List.of(
                                    plain(
                                            "ページ " + (page + 2) + " / " + totalPages,
                                            NamedTextColor.GRAY))));
        }

        player.openInventory(inv);
    }

    Component formatShopClickMessage(ShopBrowser.Entry entry, Player viewer) {
        return formatShopClickMessage(entry.shop(), entry.stock(), viewer);
    }

    Component formatShopClickMessage(ShopRecord shop, int stock, Player viewer) {
        ShopPricing.Quote quote = pricing.quoteFor(shop);
        int x = shop.hasDistinctSign() ? shop.signX() : shop.chestX();
        int y = shop.hasDistinctSign() ? shop.signY() : shop.chestY();
        int z = shop.hasDistinctSign() ? shop.signZ() : shop.chestZ();
        boolean sell = shop.mode() == ShopMode.SELL;
        String stockText =
                (sell ? "在庫 " : "買取枠 ")
                        + stock
                        + (stock <= 0 ? (sell ? "（売り切れ）" : "（満杯）") : "");
        Long dist = distanceMeters(viewer, shop);
        String distSuffix = dist != null ? "（約" + dist + "m）" : "";
        return Component.text("[看板店] ", NamedTextColor.GOLD)
                .append(Component.text(ItemNames.japanese(shop.template()), NamedTextColor.WHITE))
                .append(Component.text("（", NamedTextColor.GRAY))
                .append(Component.text(shop.mode().label(), shop.mode().color()))
                .append(
                        Component.text(
                                " / " + pricing.format(quote) + " ふぐコイン / " + stockText + "）",
                                NamedTextColor.GRAY))
                .append(Component.text(" 店主: " + shop.ownerName(), NamedTextColor.WHITE))
                .append(
                        Component.text(
                                " — 座標: " + shop.worldName() + " " + x + " " + y + " " + z + distSuffix,
                                NamedTextColor.AQUA))
                .append(Component.text(" / 一覧: /fugushop browse", NamedTextColor.GRAY));
    }

    private ItemStack buildShopIcon(ShopBrowser.Entry entry, Player viewer) {
        ShopRecord shop = entry.shop();
        ItemStack template = shop.template();
        ItemStack icon =
                (template == null || ItemNames.isAir(template.getType()))
                        ? new ItemStack(Material.PAPER)
                        : template.clone();
        icon.setAmount(1);
        ItemMeta meta = icon.getItemMeta();
        if (meta == null) {
            return icon;
        }
        if (!meta.hasDisplayName()) {
            meta.displayName(
                    Component.text(ItemNames.japanese(icon), NamedTextColor.WHITE)
                            .decoration(TextDecoration.ITALIC, false));
        }
        List<Component> lore = new ArrayList<>();
        if (meta.hasLore() && meta.lore() != null) {
            lore.addAll(meta.lore());
        }
        lore.add(plain("────────────", NamedTextColor.DARK_GRAY));
        ShopPricing.Quote quote = pricing.quoteFor(shop);
        boolean sell = shop.mode() == ShopMode.SELL;
        lore.add(
                plain("モード: ", NamedTextColor.GRAY)
                        .append(plain(shop.mode().label(), shop.mode().color())));
        Component priceLine =
                plain("価格: ", NamedTextColor.GRAY)
                        .append(plain(pricing.format(quote) + " ふぐコイン", NamedTextColor.GOLD));
        if (quote.mode() == PricingMode.ORACLE) {
            priceLine = priceLine.append(plain("（相場連動）", NamedTextColor.AQUA));
        }
        lore.add(priceLine);
        String stockLabel = sell ? "在庫: " : "買取枠: ";
        String stockVal =
                entry.stock() > 0
                        ? entry.stock() + " 個"
                        : (sell ? "0 個（売り切れ）" : "0 個（満杯）");
        lore.add(
                plain(stockLabel, NamedTextColor.GRAY)
                        .append(
                                plain(
                                        stockVal,
                                        entry.stock() > 0
                                                ? NamedTextColor.GREEN
                                                : NamedTextColor.RED)));
        lore.add(
                plain("店主: ", NamedTextColor.GRAY)
                        .append(plain(shop.ownerName(), NamedTextColor.WHITE)));
        int x = shop.hasDistinctSign() ? shop.signX() : shop.chestX();
        int y = shop.hasDistinctSign() ? shop.signY() : shop.chestY();
        int z = shop.hasDistinctSign() ? shop.signZ() : shop.chestZ();
        lore.add(
                plain("場所: ", NamedTextColor.GRAY)
                        .append(
                                plain(
                                        shop.worldName() + " (" + x + ", " + y + ", " + z + ")",
                                        NamedTextColor.WHITE)));
        Long dist = distanceMeters(viewer, shop);
        if (dist != null) {
            lore.add(
                    plain("距離: ", NamedTextColor.GRAY)
                            .append(plain("約 " + dist + "m", NamedTextColor.AQUA)));
        } else {
            lore.add(
                    plain("距離: ", NamedTextColor.GRAY)
                            .append(plain("別ワールド", NamedTextColor.DARK_GRAY)));
        }
        boolean isOwner = viewer != null && viewer.getUniqueId().equals(shop.ownerId());
        if (isOwner) {
            lore.add(plain("左クリック: マイ店舗管理GUIを開く", NamedTextColor.GREEN));
            lore.add(plain("右クリック: 座標をチャットに表示", NamedTextColor.YELLOW));
        } else {
            String actionVerb = sell ? "購入" : "売却";
            if (ItemNames.isHighRisk(shop.template())) {
                lore.add(
                        plain(
                                "左クリック: 遠隔" + actionVerb + "（要2クリック確認・一律税2%）",
                                NamedTextColor.YELLOW));
            } else {
                lore.add(
                        plain(
                                "左クリック: 遠隔" + actionVerb + " ×1（現地・遠隔一律 2%）",
                                NamedTextColor.GREEN));
                lore.add(
                        plain(
                                "Shift+左クリック: まとめ" + actionVerb + "（最大×16）",
                                NamedTextColor.AQUA));
            }
            lore.add(plain("右クリック: 座標・距離をチャットに表示", NamedTextColor.YELLOW));
        }
        meta.lore(lore);
        icon.setItemMeta(meta);
        return icon;
    }

    private static ItemStack helpButton() {
        return button(
                Material.OAK_SIGN,
                "看板店の使い方・税制",
                NamedTextColor.GOLD,
                List.of(
                        plain("出品: 商品を持ってチェストを Shift+左クリック", NamedTextColor.GREEN),
                        plain("管理: 自分の店を Shift+左クリック / ここで左クリック", NamedTextColor.AQUA),
                        plain("売買: 現地でもこの画面から遠隔でも一律 税 2%", NamedTextColor.YELLOW),
                        plain("※手持ち満杯時は /fugu claim 郵便へお届け", NamedTextColor.GRAY)));
    }

    private ItemStack filterButton(
            Material material, ShopBrowser.FilterMode mode, ShopBrowser.FilterMode active) {
        boolean selected = mode == active;
        String title = selected ? "▶ " + mode.label() : mode.label();
        NamedTextColor color = selected ? NamedTextColor.GREEN : NamedTextColor.AQUA;
        List<Component> lore =
                selected
                        ? List.of(plain("現在選択中", NamedTextColor.GREEN))
                        : List.of(plain("クリックで絞り込み", NamedTextColor.GRAY));
        ItemStack stack = button(material, title, color, lore);
        if (selected) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.displayName(
                        Component.text(title, NamedTextColor.GREEN, TextDecoration.BOLD)
                                .decoration(TextDecoration.ITALIC, false));
                meta.setEnchantmentGlintOverride(true);
                stack.setItemMeta(meta);
            }
        }
        return stack;
    }

    private ItemStack sortButton(ShopBrowser.SortMode active) {
        List<Component> lore = new ArrayList<>();
        for (ShopBrowser.SortMode m : ShopBrowser.SortMode.values()) {
            boolean current = m == active;
            lore.add(
                    plain(
                            (current ? "▶ " : "  ") + m.label(),
                            current ? NamedTextColor.GREEN : NamedTextColor.GRAY));
        }
        lore.add(plain("クリックで切替", NamedTextColor.YELLOW));
        return button(
                Material.HOPPER,
                "並び替え: " + active.label(),
                NamedTextColor.GOLD,
                lore);
    }

    private ItemStack salesButton(Player player) {
        int scale = pricing != null ? pricing.scale() : 2;
        ShopSalesLedger.OwnerTotals totals =
                salesLedger != null
                        ? salesLedger.totalsForOwner(player.getUniqueId())
                        : ShopSalesLedger.OwnerTotals.EMPTY;
        List<Component> lore = new ArrayList<>();
        lore.add(
                plain(
                        "販売累計: "
                                + totals.sellCount()
                                + "件（+"
                                + ShopPriceParser.formatMinor(totals.sellNetMinor(), scale)
                                + " コイン）",
                        NamedTextColor.GREEN));
        lore.add(
                plain(
                        "買取累計: "
                                + totals.buyCount()
                                + "件（-"
                                + ShopPriceParser.formatMinor(totals.buyGrossMinor(), scale)
                                + " コイン）",
                        NamedTextColor.RED));
        lore.add(plain("クリックで詳細をチャットに表示", NamedTextColor.AQUA));
        return button(Material.WRITABLE_BOOK, "売上履歴", NamedTextColor.GOLD, lore);
    }

    static int totalPages(int itemCount) {
        if (itemCount <= 0) {
            return 1;
        }
        return (itemCount + PAGE_SIZE - 1) / PAGE_SIZE;
    }

    static int clampPage(int page, int totalPages) {
        int max = Math.max(1, totalPages) - 1;
        return Math.max(0, Math.min(page, max));
    }

    static Long distanceMeters(Player viewer, ShopRecord shop) {
        if (viewer == null || shop == null) {
            return null;
        }
        Location loc = viewer.getLocation();
        if (loc == null || loc.getWorld() == null) {
            return null;
        }
        if (!shop.worldName().equals(loc.getWorld().getName())) {
            return null;
        }
        int x = shop.hasDistinctSign() ? shop.signX() : shop.chestX();
        int y = shop.hasDistinctSign() ? shop.signY() : shop.chestY();
        int z = shop.hasDistinctSign() ? shop.signZ() : shop.chestZ();
        return distanceMeters(loc.getX(), loc.getY(), loc.getZ(), x + 0.5, y + 0.5, z + 0.5);
    }

    static long distanceMeters(double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x1 - x2;
        double dy = y1 - y2;
        double dz = z1 - z2;
        return Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
    }

    static void clickSound(Player player) {
        if (player == null || Bukkit.getServer() == null) {
            return;
        }
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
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

    private static ItemStack button(
            Material material, String title, NamedTextColor color, List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(plain(title, color));
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    public static final class Holder implements InventoryHolder {
        final ShopBrowser.FilterMode filter;
        final ShopBrowser.SortMode sort;
        final String query;
        final int page;
        final int totalPages;
        final Map<Integer, ShopBrowser.Entry> slotShops = new LinkedHashMap<>();
        final Map<Integer, Long> slotQuotedMinor = new LinkedHashMap<>();
        Inventory inventory;

        Holder(
                ShopBrowser.FilterMode filter,
                ShopBrowser.SortMode sort,
                String query,
                int page,
                int totalPages) {
            this.filter = filter;
            this.sort = sort;
            this.query = query;
            this.page = page;
            this.totalPages = totalPages;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
