package dev.fugu.servershop;

/** Buy/sell spread vs Oracle minor (D-047: no round-trip profit). */
public final class ShopSpread {
    private ShopSpread() {}

    public static long buyMinor(long oracleMinor, int buyBps) {
        if (buyBps < 1) {
            buyBps = 10_000;
        }
        if (oracleMinor <= 0L) {
            return 1L;
        }
        long buy = ceilDiv(Math.multiplyExact(oracleMinor, buyBps), 10_000L);
        return Math.max(1L, buy);
    }

    /**
     * Player receives this when selling to the server. Always strictly less than {@code buyMinor}
     * when buyMinor &gt; 1; returns 0 if a positive spread cannot be formed.
     */
    public static long sellMinor(long oracleMinor, int sellBps, long buyMinor) {
        if (buyMinor <= 1L) {
            return 0L;
        }
        if (sellBps < 0) {
            sellBps = 0;
        }
        long sell = Math.multiplyExact(Math.max(0L, oracleMinor), sellBps) / 10_000L;
        if (sell >= buyMinor) {
            sell = buyMinor - 1L;
        }
        return Math.max(1L, sell);
    }

    /** Listed shop price (not Oracle): sell is {@code sellBps} of buy, always strictly less. */
    public static long listedSellMinor(long buyMinor, int sellBps) {
        if (buyMinor <= 1L) {
            return 0L;
        }
        if (sellBps < 0) {
            sellBps = 0;
        }
        long sell = Math.multiplyExact(buyMinor, (long) sellBps) / 10_000L;
        if (sell >= buyMinor) {
            sell = buyMinor - 1L;
        }
        return Math.max(1L, sell);
    }

    static long ceilDiv(long numerator, long denominator) {
        return Math.addExact(numerator, denominator - 1L) / denominator;
    }
}
