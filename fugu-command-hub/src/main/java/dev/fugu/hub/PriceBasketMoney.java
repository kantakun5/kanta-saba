package dev.fugu.hub;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.OptionalLong;

/** Oracle major (a double) to fugu-coin minor. Scale 2 is the server default. */
final class PriceBasketMoney {
    private PriceBasketMoney() {}

    static OptionalLong majorToMinor(double major, int scale) {
        if (scale < 0 || scale > 9 || !Double.isFinite(major) || major <= 0d) {
            return OptionalLong.empty();
        }
        try {
            long minor =
                    BigDecimal.valueOf(major)
                            .movePointRight(scale)
                            .setScale(0, RoundingMode.HALF_UP)
                            .longValueExact();
            if (minor <= 0L) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(minor);
        } catch (ArithmeticException ex) {
            return OptionalLong.empty();
        }
    }

    static OptionalLong lineMinor(long unitMinor, int qty) {
        if (unitMinor <= 0L || qty <= 0) {
            return OptionalLong.empty();
        }
        try {
            long line = Math.multiplyExact(unitMinor, qty);
            if (line <= 0L) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(line);
        } catch (ArithmeticException ex) {
            return OptionalLong.empty();
        }
    }
}
