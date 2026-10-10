package dev.fugu.contracts.money;

import dev.fugu.contracts.ids.CurrencyId;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * D-018 canonical amount parser.
 */
public final class MoneyParser {
    private static final Pattern CANONICAL_MAGNITUDE = Pattern.compile("^[1-9][0-9]*$");
    private static final Pattern HUMAN_MAJOR = Pattern.compile("^(0|[1-9][0-9]*)(\\.[0-9]{1,2})?$");

    private MoneyParser() {
    }

    public static long parseAmountMinorMagnitude(String raw) {
        Objects.requireNonNull(raw, "raw");
        if (!CANONICAL_MAGNITUDE.matcher(raw).matches()) {
            throw new IllegalArgumentException("Invalid canonical amount magnitude: " + raw);
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Amount exceeds long range: " + raw, ex);
        }
    }

    public static Money parseMajorExact(CurrencyId currencyId, String raw) {
        return parseMajorExact(currencyId, raw, 2);
    }

    public static Money parseMajorExact(CurrencyId currencyId, String raw, int scale) {
        Objects.requireNonNull(currencyId, "currencyId");
        Objects.requireNonNull(raw, "raw");
        if (scale < 0) {
            throw new IllegalArgumentException("scale must be >= 0");
        }
        if (raw.indexOf('e') >= 0 || raw.indexOf('E') >= 0 || raw.indexOf('+') >= 0 || raw.indexOf(',') >= 0
                || raw.indexOf('-') >= 0 || raw.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("Invalid human major amount: " + raw);
        }
        if (!HUMAN_MAJOR.matcher(raw).matches()) {
            throw new IllegalArgumentException("Invalid human major amount: " + raw);
        }
        if (raw.contains(".")) {
            String fraction = raw.substring(raw.indexOf('.') + 1);
            if (fraction.length() > scale) {
                throw new IllegalArgumentException("Human amount is not exact for scale=" + scale + ": " + raw);
            }
        }
        BigDecimal major = new BigDecimal(raw);
        if (major.signum() <= 0) {
            throw new IllegalArgumentException("Human amount must be positive: " + raw);
        }
        try {
            long minor = major.movePointRight(scale).setScale(0, RoundingMode.UNNECESSARY).longValueExact();
            return new Money(currencyId, minor);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Human amount is not exact for scale=" + scale + ": " + raw, ex);
        }
    }
}
