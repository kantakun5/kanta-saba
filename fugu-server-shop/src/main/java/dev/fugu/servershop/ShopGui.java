package dev.fugu.servershop;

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
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopGui {
    public static final Component TITLE =
            Component.text("サーバーショップ", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final int ITEMS_PER_PAGE = 45;
    static final int SLOT_PREV = 45;
    static final int SLOT_INFO = 46;
    static final int SLOT_NEXT = 47;
    static final int SLOT_HOME = 48;
    static final int SLOT_BUY = 49;
    static final int SLOT_SELL = 50;
    static final int SLOT_QTY = 51;
    static final int SLOT_CLOSE = 53;

    public enum Mode {
        BUY,
        SELL
    }

    public enum View {
        HOME,
        LIST,
        SEARCH
    }

    public enum QtyMode {
        X1(1, "×1（Shiftで×16）"),
        X16(16, "×16"),
        X64(64, "×64");

        private final int amount;
        private final String label;

        QtyMode(int amount, String label) {
            this.amount = amount;
            this.label = label;
        }

        public int amount() {
            return amount;
        }

        public String label() {
            return label;
        }

        public QtyMode next() {
            return switch (this) {
                case X1 -> X16;
                case X16 -> X64;
                case X64 -> X1;
            };
        }
    }

    private final JavaPlugin plugin;
    private final ShopCatalog catalog;
    private final ShopBagCatalog bags;
    private final ShopTicketCatalog tickets;
    private final ShopPricing pricing;
    private final NamespacedKey actionKey;
    private final NamespacedKey categoryKey;
    private final NamespacedKey materialKey;
    private final NamespacedKey bagRarityKey;
    private final NamespacedKey potionKindKey;
    private final NamespacedKey buyKey;
    private final NamespacedKey sellKey;
    private final NamespacedKey versionKey;
    private final NamespacedKey sourceKey;

    public ShopGui(
            JavaPlugin plugin,
            ShopCatalog catalog,
            ShopBagCatalog bags,
            ShopTicketCatalog tickets,
            ShopPricing pricing) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.bags = bags;
        this.tickets = tickets;
        this.pricing = pricing;
        this.actionKey = new NamespacedKey(plugin, "shop_action");
        this.categoryKey = new NamespacedKey(plugin, "shop_cat");
        this.materialKey = new NamespacedKey(plugin, "shop_mat");
        this.bagRarityKey = new NamespacedKey(plugin, "shop_bag");
        this.potionKindKey = new NamespacedKey(plugin, "shop_potion");
        this.buyKey = new NamespacedKey(plugin, "shop_buy");
        this.sellKey = new NamespacedKey(plugin, "shop_sell");
        this.versionKey = new NamespacedKey(plugin, "shop_ver");
        this.sourceKey = new NamespacedKey(plugin, "shop_src");
    }

    public void open(Player player, Mode mode) {
        Holder holder = new Holder(player.getUniqueId(), View.HOME, null, 0, mode);
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    public void openCategory(Player player, Holder holder, String categoryId, int page) {
        holder.view = View.LIST;
        holder.categoryId = categoryId;
        holder.searchQuery = null;
        holder.page = Math.max(0, page);
        fill(player, holder, holder.inventory);
        player.updateInventory();
    }

    public void openSearch(Player player, String query, Mode mode) {
        Holder holder = new Holder(player.getUniqueId(), View.SEARCH, null, 0, mode);
        holder.searchQuery = query == null ? "" : query.trim();
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    public void openPage(Player player, Holder holder, int page) {
        if (holder.view == View.SEARCH) {
            holder.page = Math.max(0, page);
            fill(player, holder, holder.inventory);
            player.updateInventory();
            return;
        }
        openCategory(player, holder, holder.categoryId, page);
    }

    public void setMode(Player player, Holder holder, Mode mode) {
        holder.mode = mode;
        fill(player, holder, holder.inventory);
        player.updateInventory();
    }

    public void cycleQtyMode(Player player, Holder holder) {
        holder.qtyMode = holder.qtyMode.next();
        fill(player, holder, holder.inventory);
        player.updateInventory();
    }

    static int resolveClickQty(QtyMode qtyMode, boolean shiftClick, int defaultShiftQty) {
        QtyMode mode = qtyMode == null ? QtyMode.X1 : qtyMode;
        if (mode == QtyMode.X1) {
            return shiftClick ? Math.max(1, defaultShiftQty) : 1;
        }
        return mode.amount();
    }

    public void refresh(Player player, Holder holder) {
        if (holder == null) {
            return;
        }
        if (player.getOpenInventory().getTopInventory().getHolder() != holder) {
            return;
        }
        fill(player, holder, holder.inventory);
        player.updateInventory();
    }

    private void fill(Player player, Holder holder, Inventory inv) {
        inv.clear();
        if (holder.view == View.HOME) {
            fillHome(inv, holder);
        } else {
            fillList(player, inv, holder);
        }
        fillChrome(inv, holder);
    }

    private void fillHome(Inventory inv, Holder holder) {
        List<ShopCatalog.Category> cats = catalog.categories();
        for (int i = 0; i < cats.size() && i < ITEMS_PER_PAGE; i++) {
            ShopCatalog.Category cat = cats.get(i);
            ItemStack icon = new ItemStack(cat.icon());
            ItemMeta meta = icon.getItemMeta();
            meta.displayName(
                    Component.text(cat.title(), NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text(cat.items().size() + " 品", NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("クリックで開く", NamedTextColor.AQUA)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "cat");
            meta.getPersistentDataContainer().set(categoryKey, PersistentDataType.STRING, cat.id());
            icon.setItemMeta(meta);
            inv.setItem(i, icon);
        }
        int extra = cats.size();
        if (bags.enabled() && extra < ITEMS_PER_PAGE) {
            ItemStack icon = new ItemStack(bags.icon());
            ItemMeta meta = icon.getItemMeta();
            meta.displayName(
                    Component.text(bags.title(), NamedTextColor.LIGHT_PURPLE)
                            .decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            lore.add(
                    Component.text(bags.listings().size() + " 段階（仮価格）", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            if (!BagSoftDep.available()) {
                lore.add(Component.text("FuguBags が起動していません", NamedTextColor.RED)
                        .decoration(TextDecoration.ITALIC, false));
            } else {
                lore.add(Component.text("クリックで開く", NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "cat");
            meta.getPersistentDataContainer()
                    .set(categoryKey, PersistentDataType.STRING, ShopBagCatalog.CATEGORY_ID);
            icon.setItemMeta(meta);
            inv.setItem(extra, icon);
            extra++;
        }
        if (tickets.enabled() && extra < ITEMS_PER_PAGE) {
            ItemStack icon = new ItemStack(tickets.icon());
            ItemMeta meta = icon.getItemMeta();
            meta.displayName(
                    Component.text(tickets.title(), NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            lore.add(Component.text(
                            "Common "
                                    + TicketSoftDep.unitCostLabel()
                                    + " コイン・日"
                                    + TicketSoftDep.dailyCap()
                                    + "枚",
                            NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
            if (!TicketSoftDep.available()) {
                lore.add(Component.text("FuguGacha が起動していません", NamedTextColor.RED)
                        .decoration(TextDecoration.ITALIC, false));
            } else {
                lore.add(Component.text("クリックで開く", NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "cat");
            meta.getPersistentDataContainer()
                    .set(categoryKey, PersistentDataType.STRING, ShopTicketCatalog.CATEGORY_ID);
            icon.setItemMeta(meta);
            inv.setItem(extra, icon);
            extra++;
        }
        List<String> potionKinds = PotionSoftDep.pricedKinds();
        if (ShopPotionRules.showCategory(PotionSoftDep.available(), potionKinds.size())
                && extra < ITEMS_PER_PAGE) {
            ItemStack icon = new ItemStack(potionIcon());
            ItemMeta meta = icon.getItemMeta();
            meta.displayName(
                    Component.text(potionTitle(), NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text(
                                            ShopTexts.potionCategoryLine1(potionKinds.size()),
                                            NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text(ShopTexts.potionCategoryLine2(), NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "cat");
            meta.getPersistentDataContainer()
                    .set(categoryKey, PersistentDataType.STRING, ShopPotionRules.CATEGORY_ID);
            icon.setItemMeta(meta);
            inv.setItem(extra, icon);
        }
        if (holder.mode == Mode.SELL) {
            inv.setItem(
                    8,
                    chrome(
                            Material.HOPPER,
                            "noop",
                            "なんでも買取",
                            NamedTextColor.RED,
                            List.of(
                                    Component.text("下のインベントリをクリックして売却", NamedTextColor.AQUA)
                                            .decoration(TextDecoration.ITALIC, false),
                                    Component.text("左クリック ×1 / シフトでそのスロット全部", NamedTextColor.GRAY)
                                            .decoration(TextDecoration.ITALIC, false),
                                    Component.text(
                                                    ShopTexts.enchantHint(
                                                            pricing.enchantBase(), pricing.enchantCapMajor()),
                                                    NamedTextColor.GOLD)
                                            .decoration(TextDecoration.ITALIC, false),
                                    Component.text("中身のあるシュルカー等は不可", NamedTextColor.DARK_GRAY)
                                            .decoration(TextDecoration.ITALIC, false))));
        }
    }

    private void fillList(Player player, Inventory inv, Holder holder) {
        if (ShopBagCatalog.CATEGORY_ID.equals(holder.categoryId)) {
            fillBagList(inv, holder);
            return;
        }
        if (ShopTicketCatalog.CATEGORY_ID.equals(holder.categoryId)) {
            fillTicketList(player, inv, holder);
            return;
        }
        if (ShopPotionRules.CATEGORY_ID.equals(holder.categoryId)) {
            fillPotionList(inv, holder);
            return;
        }
        if (holder.view == View.SEARCH) {
            fillMaterials(player, inv, holder, ShopSearch.search(catalog, holder.searchQuery));
            return;
        }
        ShopCatalog.Category cat = catalog.byId(holder.categoryId);
        if (cat == null) {
            holder.view = View.HOME;
            fillHome(inv, holder);
            return;
        }
        List<Material> items = cat.items();
        fillMaterials(player, inv, holder, items);
    }

    private void fillMaterials(
            Player player, Inventory inv, Holder holder, List<Material> items) {
        int from = holder.page * ITEMS_PER_PAGE;
        if (items.isEmpty()) {
            ItemStack empty = new ItemStack(Material.BARRIER);
            ItemMeta meta = empty.getItemMeta();
            if (meta != null) {
                meta.displayName(
                        Component.text("該当なし", NamedTextColor.RED)
                                .decoration(TextDecoration.ITALIC, false));
                meta.lore(
                        List.of(
                                Component.text("別の語で検索してください", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false)));
                empty.setItemMeta(meta);
            }
            inv.setItem(22, empty);
            return;
        }
        for (int i = 0; i < ITEMS_PER_PAGE && from + i < items.size(); i++) {
            Material mat = items.get(from + i);
            ShopPricing.Quote q = pricing.quote(mat);
            ItemStack stack = new ItemStack(mat);
            ItemMeta meta = stack.getItemMeta();
            meta.displayName(
                    Component.translatable(mat.translationKey())
                            .color(NamedTextColor.WHITE)
                            .decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            lore.add(Component.empty());
            lore.add(
                    Component.text(
                                    "購入  "
                                            + pricing.formatMinor(q.buyMinor())
                                            + " ふぐコイン",
                                    NamedTextColor.GREEN)
                            .decoration(TextDecoration.ITALIC, false));
            if (q.sellMinor() > 0) {
                lore.add(
                        Component.text(
                                        "買取  "
                                                + pricing.formatMinor(q.sellMinor())
                                                + " ふぐコイン",
                                        NamedTextColor.RED)
                                .decoration(TextDecoration.ITALIC, false));
            } else {
                lore.add(
                        Component.text("買取  不可", NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false));
            }
            int clickQty = holder.qtyMode == QtyMode.X1 ? 1 : holder.qtyMode.amount();
            lore.add(
                    Component.text(
                                    (holder.mode == Mode.BUY ? "左クリックで購入 ×" : "左クリックで売却 ×") + clickQty,
                                    NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text(
                                    holder.qtyMode == QtyMode.X1
                                            ? "シフトクリック ×16 / 下欄で×64切替"
                                            : "数量モード固定: " + holder.qtyMode.label(),
                                    NamedTextColor.DARK_AQUA)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text(
                                    breakdown(q),
                                    NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            if (holder.mode == Mode.SELL) {
                lore.add(
                        Component.text("エンチャント付きは下のインベントリから", NamedTextColor.GOLD)
                                .decoration(TextDecoration.ITALIC, false));
            }
            lore.add(
                    Component.text("Oracle " + q.source() + " v" + q.oracleVersion(), NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            if (holder.mode == Mode.SELL) {
                int have = InventoryFit.count(player.getInventory(), new ItemStack(mat));
                lore.add(
                        Component.text("所持 " + have, NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(actionKey, PersistentDataType.STRING, "item");
            pdc.set(materialKey, PersistentDataType.STRING, mat.name());
            pdc.set(buyKey, PersistentDataType.LONG, q.buyMinor());
            pdc.set(sellKey, PersistentDataType.LONG, q.sellMinor());
            pdc.set(versionKey, PersistentDataType.LONG, q.oracleVersion());
            pdc.set(sourceKey, PersistentDataType.STRING, q.source());
            stack.setItemMeta(meta);
            inv.setItem(i, stack);
        }
    }

    private String breakdown(ShopPricing.Quote quote) {
        if (!"oracle".equals(quote.source())) {
            return "内訳: Oracle価格なし（フォールバック "
                    + pricing.formatMinor(quote.oracleMinor())
                    + "）";
        }
        return "内訳: Oracle "
                + pricing.formatMinor(quote.oracleMinor())
                + " → 買値 "
                + pricing.formatMinor(quote.buyMinor())
                + " (×"
                + ratio(pricing.buyBps())
                + ") / 売値 "
                + pricing.formatMinor(quote.sellMinor())
                + " (×"
                + ratio(pricing.sellBps())
                + ")";
    }

    private static String ratio(int bps) {
        return String.format(java.util.Locale.ROOT, "%.2f", bps / 10_000.0);
    }

    private void fillBagList(Inventory inv, Holder holder) {
        if (!bags.enabled()) {
            holder.view = View.HOME;
            holder.categoryId = null;
            fillHome(inv, holder);
            return;
        }
        List<ShopBagCatalog.Listing> listings = bags.listings();
        for (int i = 0; i < listings.size() && i < ITEMS_PER_PAGE; i++) {
            ShopBagCatalog.Listing listing = listings.get(i);
            ItemStack stack = BagSoftDep.displayIcon(listing.rarity());
            ItemMeta meta = stack.getItemMeta();
            List<Component> lore = new ArrayList<>();
            lore.add(Component.empty());
            lore.addAll(BagSoftDep.extraLore(listing.rarity()));
            lore.add(
                    Component.text(
                                    "購入  "
                                            + pricing.formatMinor(listing.buyMinor())
                                            + " ふぐコイン",
                                    NamedTextColor.GREEN)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text(
                                    "買取  "
                                            + pricing.formatMinor(listing.sellMinor())
                                            + " ふぐコイン（空のみ）",
                                    NamedTextColor.RED)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text("仮価格", NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text(
                                    holder.mode == Mode.BUY ? "クリックで購入 ×1" : "空の同レアを売却",
                                    NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(actionKey, PersistentDataType.STRING, "bag");
            pdc.set(bagRarityKey, PersistentDataType.STRING, listing.rarity());
            pdc.set(buyKey, PersistentDataType.LONG, listing.buyMinor());
            pdc.set(sellKey, PersistentDataType.LONG, listing.sellMinor());
            stack.setItemMeta(meta);
            inv.setItem(i, stack);
        }
    }

    private void fillTicketList(Player player, Inventory inv, Holder holder) {
        if (!tickets.enabled()) {
            holder.view = View.HOME;
            holder.categoryId = null;
            fillHome(inv, holder);
            return;
        }
        ItemStack stack = TicketSoftDep.displayIcon();
        ItemMeta meta = stack.getItemMeta();
        List<Component> lore = new ArrayList<>();
        lore.add(Component.empty());
        lore.addAll(TicketSoftDep.extraLore(player));
        if (holder.mode == Mode.BUY) {
            lore.add(
                    Component.text("左クリック ×1 / シフトで残数まで", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
        } else {
            lore.add(
                    Component.text("チケットは購入のみ（買取は下のインベントリ）", NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lore);
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "ticket");
        stack.setItemMeta(meta);
        inv.setItem(0, stack);
    }

    private void fillPotionList(Inventory inv, Holder holder) {
        List<String> kinds = PotionSoftDep.pricedKinds();
        if (!ShopPotionRules.showCategory(PotionSoftDep.available(), kinds.size())) {
            holder.view = View.HOME;
            holder.categoryId = null;
            holder.page = 0;
            fillHome(inv, holder);
            return;
        }
        int slot = 0;
        for (String kindId : kinds) {
            if (slot >= ITEMS_PER_PAGE) {
                break;
            }
            long buyMinor = ShopPotionRules.buyMinor(PotionSoftDep.priceCoins(kindId), pricing.scale());
            if (buyMinor < 1L) {
                continue;
            }
            ItemStack stack = PotionSoftDep.create(kindId, 1);
            if (stack == null) {
                continue;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                continue;
            }
            List<Component> lore = new ArrayList<>();
            if (meta.lore() != null) {
                lore.addAll(meta.lore());
            }
            lore.add(Component.empty());
            lore.add(
                    Component.text(ShopTexts.buyLine(pricing.formatMinor(buyMinor)), NamedTextColor.GREEN)
                            .decoration(TextDecoration.ITALIC, false));
            if (holder.mode == Mode.BUY) {
                if (ShopPotionRules.sellMinor() > 0L && ShopPotionRules.allowsSell()) {
                    lore.add(
                            Component.text(
                                            ShopTexts.sellLine(pricing.formatMinor(ShopPotionRules.sellMinor())),
                                            NamedTextColor.RED)
                                    .decoration(TextDecoration.ITALIC, false));
                } else {
                    lore.add(
                            Component.text(ShopTexts.unsellable(), NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false));
                }
                lore.add(
                        Component.text(ShopTexts.buyOne(), NamedTextColor.AQUA)
                                .decoration(TextDecoration.ITALIC, false));
                lore.add(
                        Component.text(ShopTexts.buyShift(), NamedTextColor.DARK_AQUA)
                                .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(actionKey, PersistentDataType.STRING, "potion");
            pdc.set(potionKindKey, PersistentDataType.STRING, kindId);
            pdc.set(buyKey, PersistentDataType.LONG, buyMinor);
            stack.setItemMeta(meta);
            inv.setItem(slot, stack);
            slot++;
        }
    }

    private void fillChrome(Inventory inv, Holder holder) {
        boolean list = holder.view == View.LIST;
        boolean search = holder.view == View.SEARCH;
        boolean bagsList = ShopBagCatalog.CATEGORY_ID.equals(holder.categoryId);
        boolean ticketsList = ShopTicketCatalog.CATEGORY_ID.equals(holder.categoryId);
        boolean potionsList = ShopPotionRules.CATEGORY_ID.equals(holder.categoryId);
        ShopCatalog.Category cat =
                list && !bagsList && !ticketsList && !potionsList ? catalog.byId(holder.categoryId) : null;
        List<Material> searchItems =
                search ? ShopSearch.search(catalog, holder.searchQuery) : List.of();
        int pages =
                search
                        ? Math.max(1, (searchItems.size() + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE)
                        : cat == null
                                ? 1
                                : Math.max(1, (cat.items().size() + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE);
        if ((list || search) && holder.page > 0) {
            inv.setItem(
                    SLOT_PREV,
                    chrome(
                            Material.ARROW,
                            "page_prev",
                            "前のページ",
                            NamedTextColor.YELLOW,
                            List.of()));
        }
        String infoTitle;
        if (search) {
            infoTitle =
                    "検索: "
                            + holder.searchQuery
                            + "  "
                            + searchItems.size()
                            + "件"
                            + (pages > 1 ? "  " + (holder.page + 1) + "/" + pages : "");
        } else if (list && cat != null) {
            infoTitle = cat.title() + "  " + (holder.page + 1) + "/" + pages;
        } else if (bagsList) {
            infoTitle = bags.title();
        } else if (ticketsList) {
            infoTitle = tickets.title();
        } else if (potionsList) {
            infoTitle = potionTitle();
        } else if (holder.mode == Mode.SELL) {
            infoTitle = "なんでも買取";
        } else {
            infoTitle = "カテゴリを選ぶ";
        }
        inv.setItem(
                SLOT_INFO,
                chrome(
                        Material.BOOK,
                        "noop",
                        infoTitle,
                        NamedTextColor.WHITE,
                        List.of(
                                Component.text(
                                                holder.mode == Mode.BUY ? "モード: 購入" : "モード: 買取（なんでも）",
                                                holder.mode == Mode.BUY
                                                        ? NamedTextColor.GREEN
                                                        : NamedTextColor.RED)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text(
                                                holder.mode == Mode.BUY
                                                        ? "上の品をクリックして購入"
                                                        : "下のインベントリをクリックして売却",
                                                NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text(
                                                holder.mode == Mode.SELL
                                                        ? ShopTexts.enchantHint(
                                                                pricing.enchantBase(), pricing.enchantCapMajor())
                                                        : "サーバーから買う（通貨が消える）",
                                                holder.mode == Mode.SELL
                                                        ? NamedTextColor.GOLD
                                                        : NamedTextColor.DARK_GRAY)
                                        .decoration(TextDecoration.ITALIC, false))));
        if ((list || search) && holder.page + 1 < pages) {
            inv.setItem(
                    SLOT_NEXT,
                    chrome(
                            Material.ARROW,
                            "page_next",
                            "次のページ",
                            NamedTextColor.YELLOW,
                            List.of()));
        }
        if (list || search) {
            inv.setItem(
                    SLOT_HOME,
                    chrome(
                            Material.CHEST,
                            "home",
                            "カテゴリへ戻る",
                            NamedTextColor.GOLD,
                            List.of()));
        }
        ItemStack buy =
                chrome(
                        Material.LIME_CONCRETE,
                        "mode_buy",
                        "購入モード",
                        NamedTextColor.GREEN,
                        List.of(
                                Component.text("サーバーから買う（通貨が消える）", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false)));
        ItemStack sell =
                chrome(
                        Material.RED_CONCRETE,
                        "mode_sell",
                        "買取モード",
                        NamedTextColor.RED,
                        List.of(
                                Component.text("下のインベントリをクリック（なんでも）", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text(
                                                ShopTexts.enchantHint(
                                                        pricing.enchantBase(), pricing.enchantCapMajor()),
                                                NamedTextColor.GOLD)
                                        .decoration(TextDecoration.ITALIC, false)));
        if (holder.mode == Mode.BUY) {
            ItemMeta meta = buy.getItemMeta();
            meta.setEnchantmentGlintOverride(true);
            buy.setItemMeta(meta);
        } else {
            ItemMeta meta = sell.getItemMeta();
            meta.setEnchantmentGlintOverride(true);
            sell.setItemMeta(meta);
        }
        inv.setItem(SLOT_BUY, buy);
        inv.setItem(SLOT_SELL, sell);
        inv.setItem(
                SLOT_QTY,
                chrome(
                        Material.CHEST_MINECART,
                        "qty_cycle",
                        "売買数量: " + holder.qtyMode.label(),
                        NamedTextColor.AQUA,
                        List.of(
                                Component.text("クリックで ×1 / ×16 / ×64 を切替", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text("×1 のときは従来どおり Shift で ×16", NamedTextColor.DARK_GRAY)
                                        .decoration(TextDecoration.ITALIC, false))));
        inv.setItem(
                SLOT_CLOSE,
                chrome(
                        Material.BARRIER,
                        "close",
                        "閉じる",
                        NamedTextColor.DARK_RED,
                        List.of()));
    }

    private ItemStack chrome(
            Material material, String action, String name, NamedTextColor color, List<Component> extraLore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        if (!extraLore.isEmpty()) {
            meta.lore(extraLore);
        }
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        stack.setItemMeta(meta);
        return stack;
    }

    String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    String readCategory(ItemStack stack) {
        return stack.getItemMeta().getPersistentDataContainer().get(categoryKey, PersistentDataType.STRING);
    }

    String readMaterial(ItemStack stack) {
        return stack.getItemMeta().getPersistentDataContainer().get(materialKey, PersistentDataType.STRING);
    }

    String readBagRarity(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(bagRarityKey, PersistentDataType.STRING);
    }

    private String potionTitle() {
        String title = plugin.getConfig().getString("potions.title", ShopTexts.potionCategory());
        if (title == null || title.isBlank()) {
            return ShopTexts.potionCategory();
        }
        return title;
    }

    private Material potionIcon() {
        String raw = plugin.getConfig().getString("potions.icon", "BREWING_STAND");
        if (raw == null || raw.isBlank()) {
            return Material.BREWING_STAND;
        }
        try {
            Material parsed = Material.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
            if (parsed.isItem() && !parsed.isAir()) {
                return parsed;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall through to the brewing stand.
        }
        return Material.BREWING_STAND;
    }

    String readPotionKind(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(potionKindKey, PersistentDataType.STRING);
    }

    long readLong(ItemStack stack, NamespacedKey key, long def) {
        Long v = stack.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.LONG);
        return v == null ? def : v;
    }

    String readSource(ItemStack stack) {
        String s = stack.getItemMeta().getPersistentDataContainer().get(sourceKey, PersistentDataType.STRING);
        return s == null ? "" : s;
    }

    NamespacedKey buyKey() {
        return buyKey;
    }

    NamespacedKey sellKey() {
        return sellKey;
    }

    NamespacedKey versionKey() {
        return versionKey;
    }

    JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        final UUID playerId;
        View view;
        String categoryId;
        String searchQuery;
        int page;
        Mode mode;
        QtyMode qtyMode = QtyMode.X1;
        Inventory inventory;

        Holder(UUID playerId, View view, String categoryId, int page, Mode mode) {
            this.playerId = playerId;
            this.view = view;
            this.categoryId = categoryId;
            this.page = page;
            this.mode = mode;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
