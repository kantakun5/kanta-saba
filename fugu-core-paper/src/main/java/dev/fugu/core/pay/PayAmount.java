package dev.fugu.core.pay;

import dev.fugu.api.pay.PayRequest;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.money.MoneyParser;
import java.util.Objects;

/**
 * Exact decimal parsing for {@code /pay}.
 *
 * <p>Only digits with at most two decimals are accepted. Commas, signs, exponents, {@code NaN} and
 * {@code Infinity} are rejected by {@link MoneyParser}; this class adds the positive check that the
 * parser already performs for zero and the B-136 per-request ceiling of
 * {@link PayRequest#MAX_AMOUNT_MINOR}. No {@code double} is involved anywhere.
 */
public final class PayAmount {
    private PayAmount() {}

    public record Parsed(long amountMinor) {}

    /** Thrown for every rejected amount. {@code code} is stable for tests and chat text. */
    public static final class InvalidAmountException extends IllegalArgumentException {
        public enum Code {
            FORMAT,
            NOT_POSITIVE,
            TOO_LARGE,
            EXACTNESS
        }

        private final Code code;

        public InvalidAmountException(Code code, String message, Throwable cause) {
            super(message, cause);
            this.code = Objects.requireNonNull(code, "code");
        }

        public Code code() {
            return code;
        }
    }

    /**
     * Parses a human amount into minor units at the given currency scale and enforces
     * {@code 1 <= minor <= MAX_AMOUNT_MINOR}.
     */
    public static long parseMinor(CurrencyId currencyId, String raw, int scale) {
        Objects.requireNonNull(currencyId, "currencyId");
        if (raw == null) {
            throw new InvalidAmountException(InvalidAmountException.Code.FORMAT, "amount is null", null);
        }
        final Money money;
        try {
            money = MoneyParser.parseMajorExact(currencyId, raw, scale);
        } catch (IllegalArgumentException ex) {
            String message = ex.getMessage() == null ? "" : ex.getMessage();
            InvalidAmountException.Code code =
                    message.contains("exact") || message.contains("scale")
                            ? InvalidAmountException.Code.EXACTNESS
                            : message.contains("positive")
                                    ? InvalidAmountException.Code.NOT_POSITIVE
                                    : InvalidAmountException.Code.FORMAT;
            throw new InvalidAmountException(code, "invalid amount: " + raw, ex);
        }
        long minor = money.amountMinor();
        if (minor < 1L) {
            throw new InvalidAmountException(
                    InvalidAmountException.Code.NOT_POSITIVE, "amount must be positive", null);
        }
        if (minor > PayRequest.MAX_AMOUNT_MINOR) {
            throw new InvalidAmountException(
                    InvalidAmountException.Code.TOO_LARGE,
                    "amount exceeds " + PayRequest.MAX_AMOUNT_MINOR + " minor",
                    null);
        }
        return minor;
    }

    /** Formats minor units for chat without floating point. */
    public static String formatMajor(long amountMinor, int scale) {
        long unit = 1L;
        for (int i = 0; i < scale; i++) {
            unit *= 10L;
        }
        boolean negative = amountMinor < 0L;
        long abs = Math.abs(amountMinor);
        long whole = abs / unit;
        long fraction = abs % unit;
        StringBuilder out = new StringBuilder();
        if (negative) {
            out.append('-');
        }
        out.append(whole);
        if (scale > 0) {
            out.append('.');
            String digits = Long.toString(fraction);
            for (int i = digits.length(); i < scale; i++) {
                out.append('0');
            }
            out.append(digits);
        }
        return out.toString();
    }
}
