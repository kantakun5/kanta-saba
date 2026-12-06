package dev.fugu.signshop;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;

/** Public browse/search formatting for sign shops. */
public final class ShopBrowser {
    public record Entry(ShopRecord shop, int stock) {}

    public enum FilterMode {
        ALL("すべて"),
        SELL("販売のみ"),
        BUY("買取のみ"),
        IN_STOCK("在庫あり");

        private final String label;

        FilterMode(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum SortMode {
        DEFAULT("登録順"),
        PRICE_ASC("安い順"),
        PRICE_DESC("高い順");

        private final String label;

        SortMode(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public SortMode next() {
            return switch (this) {
                case DEFAULT -> PRICE_ASC;
                case PRICE_ASC -> PRICE_DESC;
                case PRICE_DESC -> DEFAULT;
            };
        }
    }

    private ShopBrowser() {}

    public static List<Entry> browse(ShopStore store, ToIntFunction<ShopRecord> stockFn) {
        List<Entry> out = new ArrayList<>();
        for (ShopRecord shop : store.all()) {
            out.add(new Entry(shop, Math.max(0, stockFn.applyAsInt(shop))));
        }
        return List.copyOf(out);
    }

    public static List<Entry> search(
            ShopStore store, String query, ToIntFunction<ShopRecord> stockFn) {
        String q = normalize(query);
        if (q.isEmpty()) {
            return List.of();
        }
        List<Entry> out = new ArrayList<>();
        for (ShopRecord shop : store.all()) {
            if (matches(shop, q)) {
                out.add(new Entry(shop, Math.max(0, stockFn.applyAsInt(shop))));
            }
        }
        return List.copyOf(out);
    }

    static boolean matches(ShopRecord shop, String normalizedQuery) {
        return matches(
                ItemNames.japanese(shop.template()),
                shop.template().getType().name(),
                shop.ownerName(),
                shop.mode().label(),
                normalizedQuery);
    }

    static boolean matches(
            String itemName,
            String materialName,
            String ownerName,
            String modeLabel,
            String query) {
        String q = normalize(query);
        if (q.isEmpty()) {
            return false;
        }
        return normalize(itemName).contains(q)
                || normalize(materialName).contains(q)
                || normalize(ownerName).contains(q)
                || normalize(modeLabel).contains(q);
    }

    public static String line(Entry entry, ShopPricing pricing) {
        ShopRecord shop = entry.shop();
        ShopPricing.Quote quote = pricing.quoteFor(shop);
        boolean sell = shop.mode() == ShopMode.SELL;
        String stock =
                (sell ? "在庫 " : "買取枠 ")
                        + entry.stock()
                        + (entry.stock() <= 0 ? (sell ? "（売り切れ）" : "（満杯）") : "");
        int x = shop.hasDistinctSign() ? shop.signX() : shop.chestX();
        int y = shop.hasDistinctSign() ? shop.signY() : shop.chestY();
        int z = shop.hasDistinctSign() ? shop.signZ() : shop.chestZ();
        return ItemNames.japanese(shop.template())
                + " / "
                + stock
                + " / "
                + pricing.format(quote)
                + " ふぐコイン / "
                + shop.mode().label()
                + " / "
                + shop.ownerName()
                + " / "
                + shop.worldName()
                + " "
                + x
                + " "
                + y
                + " "
                + z;
    }

    static int resolveStock(boolean chunkLoaded, int liveStock, Integer cachedStock) {
        if (chunkLoaded) {
            return Math.max(0, liveStock);
        }
        return cachedStock == null ? 0 : Math.max(0, cachedStock);
    }

    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().toLowerCase(Locale.ROOT).replace("_", "").replace(" ", "");
    }

    public static List<Entry> filterAndSort(
            List<Entry> entries,
            FilterMode filter,
            SortMode sort,
            String query,
            ToLongFunction<ShopRecord> priceFn) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        FilterMode effectiveFilter = filter == null ? FilterMode.ALL : filter;
        SortMode effectiveSort = sort == null ? SortMode.DEFAULT : sort;
        String normalizedQuery = normalize(query);
        ToLongFunction<ShopRecord> effectivePriceFn =
                priceFn != null ? priceFn : ShopRecord::unitPriceMinor;

        List<Entry> filtered = new ArrayList<>(entries.size());
        for (Entry entry : entries) {
            if (entry == null || entry.shop() == null) {
                continue;
            }
            ShopRecord shop = entry.shop();
            boolean passFilter =
                    switch (effectiveFilter) {
                        case ALL -> true;
                        case SELL -> shop.mode() == ShopMode.SELL;
                        case BUY -> shop.mode() == ShopMode.BUY;
                        case IN_STOCK -> entry.stock() > 0;
                    };
            if (!passFilter) {
                continue;
            }
            if (!normalizedQuery.isEmpty()) {
                String itemName = ItemNames.japanese(shop.template());
                String materialName =
                        shop.template() == null ? "" : shop.template().getType().name();
                if (!matches(
                        itemName,
                        materialName,
                        shop.ownerName(),
                        shop.mode().label(),
                        normalizedQuery)) {
                    continue;
                }
            }
            filtered.add(entry);
        }
        if (effectiveSort == SortMode.DEFAULT || filtered.size() <= 1) {
            return List.copyOf(filtered);
        }
        record PricedEntry(Entry entry, long price) {}
        List<PricedEntry> priced = new ArrayList<>(filtered.size());
        for (Entry entry : filtered) {
            priced.add(new PricedEntry(entry, effectivePriceFn.applyAsLong(entry.shop())));
        }
        Comparator<PricedEntry> comparator =
                effectiveSort == SortMode.PRICE_ASC
                        ? Comparator.comparingLong(PricedEntry::price)
                        : Comparator.comparingLong(PricedEntry::price).reversed();
        priced.sort(comparator);
        List<Entry> sorted = new ArrayList<>(priced.size());
        for (PricedEntry pe : priced) {
            sorted.add(pe.entry());
        }
        return List.copyOf(sorted);
    }
}
