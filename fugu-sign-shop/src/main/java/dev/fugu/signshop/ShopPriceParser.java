package dev.fugu.signshop;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Exact major→minor for shop prices (scale=2, UNNECESSARY). */
public final class ShopPriceParser {
    private ShopPriceParser() {}

    public static long toMinorExact(String text, int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("scale");
        }
        BigDecimal major = new BigDecimal(text.trim()).setScale(scale, RoundingMode.UNNECESSARY);
        if (major.signum() <= 0) {
            throw new IllegalArgumentException("price must be positive");
        }
        return major.movePointRight(scale).longValueExact();
    }

    public static String formatMinor(long minor, int scale) {
        return BigDecimal.valueOf(minor, scale).toPlainString();
    }
}
