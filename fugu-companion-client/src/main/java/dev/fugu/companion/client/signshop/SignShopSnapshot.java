package dev.fugu.companion.client.signshop;

import java.util.List;

/** Immutable client-side snapshot decoded from {@code fugu:signshop_s2c} ({@code FSS1} v1). */
public record SignShopSnapshot(
        boolean open,
        boolean isAdmin,
        boolean storeReadOnly,
        String activeTab,
        String filterMode,
        String sortMode,
        String query,
        int page,
        int totalPages,
        int totalMatches,
        long playerBalanceMinor,
        int currencyScale,
        int taxPercent,
        String notice,
        boolean noticeError,
        String selectedShopId,
        String armedTradeShopId,
        List<ShopEntry> browseEntries,
        List<ShopEntry> myShops,
        DraftState draft,
        OwnerSalesSummary salesSummary,
        List<SaleRow> recentSales) {

    public static final String TAB_BROWSE = "BROWSE";
    public static final String TAB_MANAGE = "MANAGE";
    public static final String TAB_CREATE = "CREATE";

    public static final String FILTER_ALL = "ALL";
    public static final String FILTER_SELL = "SELL";
    public static final String FILTER_BUY = "BUY";
    public static final String FILTER_IN_STOCK = "IN_STOCK";

    public static final String SORT_DEFAULT = "DEFAULT";
    public static final String SORT_PRICE_ASC = "PRICE_ASC";
    public static final String SORT_PRICE_DESC = "PRICE_DESC";

    public static final String MODE_SELL = "SELL";
    public static final String MODE_BUY = "BUY";

    public static final String PRICING_MANUAL = "MANUAL";
    public static final String PRICING_ORACLE = "ORACLE";

    public SignShopSnapshot {
        activeTab = normalizeTab(activeTab);
        filterMode = normalizeFilter(filterMode);
        sortMode = normalizeSort(sortMode);
        query = query == null ? "" : query;
        page = Math.max(0, page);
        totalPages = Math.max(1, totalPages);
        totalMatches = Math.max(0, totalMatches);
        currencyScale = Math.max(0, Math.min(6, currencyScale));
        taxPercent = Math.max(0, Math.min(100, taxPercent));
        notice = notice == null ? "" : notice;
        selectedShopId = selectedShopId == null ? "" : selectedShopId;
        armedTradeShopId = armedTradeShopId == null ? "" : armedTradeShopId;
        browseEntries = browseEntries == null ? List.of() : List.copyOf(browseEntries);
        myShops = myShops == null ? List.of() : List.copyOf(myShops);
        salesSummary = salesSummary == null ? OwnerSalesSummary.EMPTY : salesSummary;
        recentSales = recentSales == null ? List.of() : List.copyOf(recentSales);
    }

    public static SignShopSnapshot empty() {
        return new SignShopSnapshot(
                false,
                false,
                false,
                TAB_BROWSE,
                FILTER_ALL,
                SORT_DEFAULT,
                "",
                0,
                1,
                0,
                0L,
                2,
                2,
                "",
                false,
                "",
                "",
                List.of(),
                List.of(),
                null,
                OwnerSalesSummary.EMPTY,
                List.of());
    }

    public ShopEntry findSelectedBrowse() {
        if (browseEntries.isEmpty()) {
            return null;
        }
        if (!selectedShopId.isEmpty()) {
            for (ShopEntry e : browseEntries) {
                if (selectedShopId.equals(e.shopId())) {
                    return e;
                }
            }
        }
        return browseEntries.get(0);
    }

    public ShopEntry findSelectedOwned() {
        if (myShops.isEmpty()) {
            return null;
        }
        if (!selectedShopId.isEmpty()) {
            for (ShopEntry e : myShops) {
                if (selectedShopId.equals(e.shopId())) {
                    return e;
                }
            }
        }
        return myShops.get(0);
    }

    public static String normalizeTab(String raw) {
        if (TAB_MANAGE.equalsIgnoreCase(raw)) {
            return TAB_MANAGE;
        }
        if (TAB_CREATE.equalsIgnoreCase(raw)) {
            return TAB_CREATE;
        }
        return TAB_BROWSE;
    }

    public static String normalizeFilter(String raw) {
        if (FILTER_SELL.equalsIgnoreCase(raw)) {
            return FILTER_SELL;
        }
        if (FILTER_BUY.equalsIgnoreCase(raw)) {
            return FILTER_BUY;
        }
        if (FILTER_IN_STOCK.equalsIgnoreCase(raw)) {
            return FILTER_IN_STOCK;
        }
        return FILTER_ALL;
    }

    public static String normalizeSort(String raw) {
        if (SORT_PRICE_ASC.equalsIgnoreCase(raw)) {
            return SORT_PRICE_ASC;
        }
        if (SORT_PRICE_DESC.equalsIgnoreCase(raw)) {
            return SORT_PRICE_DESC;
        }
        return SORT_DEFAULT;
    }

    public record ShopEntry(
            String shopId,
            String ownerName,
            boolean ownedByViewer,
            String mode,
            String pricingMode,
            String materialKey,
            String itemNameJa,
            String enchantSummary,
            boolean highRisk,
            boolean hasCustomMeta,
            long unitPriceMinor,
            long oracleMinor,
            String priceSource,
            int stock,
            String worldName,
            int x,
            int y,
            int z,
            String termsToken) {

        public ShopEntry {
            shopId = shopId == null ? "" : shopId;
            ownerName = ownerName == null ? "" : ownerName;
            mode = MODE_BUY.equalsIgnoreCase(mode) ? MODE_BUY : MODE_SELL;
            pricingMode = PRICING_ORACLE.equalsIgnoreCase(pricingMode) ? PRICING_ORACLE : PRICING_MANUAL;
            materialKey = materialKey == null ? "minecraft:chest" : materialKey;
            itemNameJa = itemNameJa == null ? "" : itemNameJa;
            enchantSummary = enchantSummary == null ? "" : enchantSummary;
            unitPriceMinor = Math.max(0L, unitPriceMinor);
            oracleMinor = Math.max(0L, oracleMinor);
            priceSource = priceSource == null ? "" : priceSource;
            stock = Math.max(0, stock);
            worldName = worldName == null ? "world" : worldName;
            termsToken = termsToken == null ? "" : termsToken;
        }

        public boolean isSell() {
            return MODE_SELL.equals(mode);
        }

        public boolean isOracle() {
            return PRICING_ORACLE.equals(pricingMode);
        }
    }

    public record DraftState(
            boolean isCreate,
            String shopId,
            String worldName,
            int chestX,
            int chestY,
            int chestZ,
            String materialKey,
            String itemNameJa,
            String enchantSummary,
            boolean highRisk,
            String shopMode,
            String pricingMode,
            long manualPriceMinor,
            long oracleMinor,
            int currentStock) {

        public DraftState {
            shopId = shopId == null ? "" : shopId;
            worldName = worldName == null ? "world" : worldName;
            materialKey = materialKey == null ? "minecraft:chest" : materialKey;
            itemNameJa = itemNameJa == null ? "" : itemNameJa;
            enchantSummary = enchantSummary == null ? "" : enchantSummary;
            shopMode = MODE_BUY.equalsIgnoreCase(shopMode) ? MODE_BUY : MODE_SELL;
            pricingMode = PRICING_ORACLE.equalsIgnoreCase(pricingMode) ? PRICING_ORACLE : PRICING_MANUAL;
            manualPriceMinor = Math.max(0L, manualPriceMinor);
            oracleMinor = Math.max(0L, oracleMinor);
            currentStock = Math.max(0, currentStock);
        }
    }

    public record OwnerSalesSummary(
            int sellCount, long sellNetMinor, int buyCount, long buyGrossMinor) {
        public static final OwnerSalesSummary EMPTY = new OwnerSalesSummary(0, 0L, 0, 0L);

        public OwnerSalesSummary {
            sellCount = Math.max(0, sellCount);
            sellNetMinor = Math.max(0L, sellNetMinor);
            buyCount = Math.max(0, buyCount);
            buyGrossMinor = Math.max(0L, buyGrossMinor);
        }
    }

    public record SaleRow(
            long timestampMs,
            String mode,
            String itemNameJa,
            int quantity,
            long grossMinor,
            long netMinor,
            long taxMinor,
            String actorName) {

        public SaleRow {
            timestampMs = Math.max(0L, timestampMs);
            mode = MODE_BUY.equalsIgnoreCase(mode) ? MODE_BUY : MODE_SELL;
            itemNameJa = itemNameJa == null ? "" : itemNameJa;
            quantity = Math.max(1, quantity);
            grossMinor = Math.max(0L, grossMinor);
            netMinor = Math.max(0L, netMinor);
            taxMinor = Math.max(0L, taxMinor);
            actorName = actorName == null ? "" : actorName;
        }
    }
}
