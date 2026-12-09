package dev.fugu.core.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.api.pay.PayRequest;
import dev.fugu.contracts.ids.CurrencyId;
import org.junit.jupiter.api.Test;

/** B-136 exact-decimal amount rules: BigDecimal only, scale 2, 1..1,000,000.00 inclusive. */
class PayAmountTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");

    @Test
    void acceptsExactAmountsIncludingTheBoundary() {
        assertEquals(100L, PayAmount.parseMinor(COIN, "1", 2));
        assertEquals(150L, PayAmount.parseMinor(COIN, "1.5", 2));
        assertEquals(150L, PayAmount.parseMinor(COIN, "1.50", 2));
        assertEquals(1L, PayAmount.parseMinor(COIN, "0.01", 2));
        assertEquals(100_000_000L, PayAmount.parseMinor(COIN, "1000000", 2));
        assertEquals(100_000_000L, PayAmount.parseMinor(COIN, "1000000.00", 2));
        assertEquals(PayRequest.MAX_AMOUNT_MINOR, 100_000_000L);
    }

    @Test
    void rejectsZeroNegativeAndMalformedInput() {
        for (String raw : new String[] {"0", "0.00", "-1", "+1", "1,000", "1e3", "NaN", "Infinity", "", " 1"}) {
            assertThrows(
                    PayAmount.InvalidAmountException.class,
                    () -> PayAmount.parseMinor(COIN, raw, 2),
                    raw);
        }
        assertThrows(
                PayAmount.InvalidAmountException.class, () -> PayAmount.parseMinor(COIN, null, 2));
    }

    @Test
    void rejectsMoreThanTwoDecimalsInsteadOfRounding() {
        PayAmount.InvalidAmountException ex =
                assertThrows(
                        PayAmount.InvalidAmountException.class,
                        () -> PayAmount.parseMinor(COIN, "1.001", 2));
        assertEquals(PayAmount.InvalidAmountException.Code.FORMAT, ex.code());
        PayAmount.InvalidAmountException wrongScale =
                assertThrows(
                        PayAmount.InvalidAmountException.class,
                        () -> PayAmount.parseMinor(COIN, "1.5", 0));
        assertEquals(PayAmount.InvalidAmountException.Code.EXACTNESS, wrongScale.code());
        assertThrows(
                PayAmount.InvalidAmountException.class,
                () -> PayAmount.parseMinor(COIN, "0.000000000000000001", 2));
    }

    @Test
    void enforcesTheOneMillionCeiling() {
        PayAmount.InvalidAmountException ex =
                assertThrows(
                        PayAmount.InvalidAmountException.class,
                        () -> PayAmount.parseMinor(COIN, "1000000.01", 2));
        assertEquals(PayAmount.InvalidAmountException.Code.TOO_LARGE, ex.code());
        assertThrows(
                PayAmount.InvalidAmountException.class,
                () -> PayAmount.parseMinor(COIN, "99999999999999999999", 2));
    }

    @Test
    void formatsWithoutFloatingPoint() {
        assertEquals("1.00", PayAmount.formatMajor(100L, 2));
        assertEquals("0.01", PayAmount.formatMajor(1L, 2));
        assertEquals("1000000.00", PayAmount.formatMajor(100_000_000L, 2));
        assertEquals("-1.50", PayAmount.formatMajor(-150L, 2));
    }
}
