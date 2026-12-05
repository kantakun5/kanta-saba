package dev.fugu.signshop;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

/** Public browse/search formatting for sign shops. */
public final class ShopBrowser {
    public record Entry(ShopRecord shop, int stock) {}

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
}
