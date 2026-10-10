package dev.fugu.contracts.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public final class MoneyFormatter {
    private MoneyFormatter() {
    }

    public static String formatMajorExact(Money money) {
        return formatMajorExact(money, 2);
    }

    public static String formatMajorExact(Money money, int scale) {
        Objects.requireNonNull(money, "money");
        return formatMajorExact(money.amountMinor(), scale);
    }

    public static String formatMajorExact(long amountMinor, int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("scale must be >= 0");
        }
        BigDecimal major = BigDecimal.valueOf(amountMinor, scale);
        return major.setScale(scale, RoundingMode.UNNECESSARY).toPlainString();
    }

    public static String canonicalMagnitude(long amountMinor) {
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("canonical magnitude must be positive");
        }
        return Long.toString(amountMinor);
    }
}
