package dev.fugu.signshop;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Exact major→minor for shop prices (scale=2, UNNECESSARY). */
public final class ShopPriceParser {
    /** 1 billion coins at scale=2; prevents Math.multiplyExact overflow during tax calculation. */
    public static final long MAX_PRICE_MINOR = 100_000_000_000L;

    private ShopPriceParser() {}

    public static long toMinorExact(String text, int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("scale");
        }
        if (text == null) {
            throw new IllegalArgumentException("price missing");
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw new IllegalArgumentException("price invalid");
        }
        BigDecimal major = new BigDecimal(trimmed).setScale(scale, RoundingMode.UNNECESSARY);
        if (major.signum() <= 0) {
            throw new IllegalArgumentException("price must be positive");
        }
        long minor = major.movePointRight(scale).longValueExact();
        if (minor > MAX_PRICE_MINOR) {
            throw new IllegalArgumentException(
                    "price exceeds max (" + formatMinor(MAX_PRICE_MINOR, scale) + ")");
        }
        return minor;
    }

    public static String formatMinor(long minor, int scale) {
        return BigDecimal.valueOf(minor, scale).toPlainString();
    }
}
