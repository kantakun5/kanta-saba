package dev.fugu.vault;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** D-018 exact Vault amount conversion helpers. */
public final class VaultAmountConverter {
    private VaultAmountConverter() {}

    public static long toMinorExact(BigDecimal major, int scale) {
        Objects.requireNonNull(major, "major");
        requireScale(scale);
        try {
            return major.setScale(scale, RoundingMode.UNNECESSARY).movePointRight(scale).longValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("amount is not exact for scale=" + scale + ": " + major, ex);
        }
    }

    public static BigDecimal toMajorExact(long amountMinor, int scale) {
        requireScale(scale);
        return BigDecimal.valueOf(amountMinor, scale).setScale(scale, RoundingMode.UNNECESSARY);
    }

    public static long fromDoubleExact(double value, int scale) {
        requireScale(scale);
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("double amount must be finite");
        }
        if (value < 0.0d || Double.doubleToRawLongBits(value) == Double.doubleToRawLongBits(-0.0d)) {
            throw new IllegalArgumentException("double amount must be non-negative and not -0.0: " + value);
        }
        try {
            BigDecimal major = BigDecimal.valueOf(value);
            return major.setScale(scale, RoundingMode.UNNECESSARY).movePointRight(scale).longValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("double amount is not exact for scale=" + scale + ": " + value, ex);
        }
    }

    public static boolean isRoundTripSafeDouble(long amountMinor, int scale) {
        requireScale(scale);
        BigDecimal major = toMajorExact(amountMinor, scale);
        double asDouble = major.doubleValue();
        try {
            long roundTrip = fromDoubleExact(asDouble, scale);
            return roundTrip == amountMinor;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static void requireScale(int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("scale must be >= 0");
        }
    }
}
