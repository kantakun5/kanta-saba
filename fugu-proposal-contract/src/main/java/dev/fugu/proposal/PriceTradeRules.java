package dev.fugu.proposal;

/** Min trades before a price may move. Rare means the catalog price is at least {@link #RARE_PRICE}. */
public final class PriceTradeRules {
    public static final double RARE_PRICE = 1000.0;
    public static final int COMMON_MIN_TRADES = 3;
    public static final long COMMON_MIN_QTY = 16L;
    public static final int RARE_MIN_TRADES = 10;
    public static final long RARE_MIN_QTY = 64L;

    private PriceTradeRules() {}

    public static boolean rare(double price) {
        return Double.isFinite(price) && price >= RARE_PRICE;
    }

    /** CLI common minimums can only make the rare bar higher. */
    public static int minTrades(double price, int commonMinTrades) {
        int common = Math.max(0, commonMinTrades);
        return rare(price) ? Math.max(common, RARE_MIN_TRADES) : common;
    }

    public static long minQty(double price, long commonMinQty) {
        long common = Math.max(0L, commonMinQty);
        return rare(price) ? Math.max(common, RARE_MIN_QTY) : common;
    }

    public static boolean enough(double price, long trades, long qty, int commonMinTrades, long commonMinQty) {
        return trades >= minTrades(price, commonMinTrades) && qty >= minQty(price, commonMinQty);
    }
}
