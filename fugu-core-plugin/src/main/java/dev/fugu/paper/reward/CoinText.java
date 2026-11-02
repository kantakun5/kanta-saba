package dev.fugu.paper.reward;

import java.util.Locale;

/** Formats minor units with the server currency scale (default 2). */
final class CoinText {
    private CoinText() {}

    static String format(long minor, int scale) {
        int digits = Math.max(0, Math.min(6, scale));
        double divisor = Math.pow(10.0, digits);
        return String.format(Locale.ROOT, "%." + digits + "f", minor / divisor);
    }

    static String coin(long minor, int scale) {
        return format(minor, scale) + " coin";
    }
}
