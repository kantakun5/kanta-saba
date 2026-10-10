package dev.fugu.jobs;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Converts Jobs double MONEY into Core minor units (scale=2 HALF_EVEN). */
public final class JobsMoneyConverter {
    private JobsMoneyConverter() {}

    /**
     * @return minor units, or 0 if non-positive / non-finite after rounding
     */
    public static long toMinorHalfEven(double money, int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("scale must be >= 0");
        }
        if (!Double.isFinite(money) || money <= 0.0d) {
            return 0L;
        }
        BigDecimal major = BigDecimal.valueOf(money).setScale(scale, RoundingMode.HALF_EVEN);
        if (major.signum() <= 0) {
            return 0L;
        }
        return major.movePointRight(scale).longValueExact();
    }
}
