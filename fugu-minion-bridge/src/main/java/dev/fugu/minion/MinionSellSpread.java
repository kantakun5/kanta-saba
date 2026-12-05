package dev.fugu.minion;

/**
 * Computes buy and sell minor prices from the price oracle and this plugin's own spread rates
 * ({@code buy-bps} / {@code sell-bps}) so that {@code sellMinor < buyMinor}.
 */
public final class MinionSellSpread {
    private MinionSellSpread() {}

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

    /** Player receives this when selling to the server. 0 when a positive spread cannot be formed. */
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

    static long ceilDiv(long numerator, long denominator) {
        return Math.addExact(numerator, denominator - 1L) / denominator;
    }
}
