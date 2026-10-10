package dev.fugu.contracts.money;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.CurrencyId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyParserTest {
    private static final CurrencyId CURRENCY = new CurrencyId("fugu_coin");

    @Test
    void parsesExactScale2Major() {
        Money money = MoneyParser.parseMajorExact(CURRENCY, "1.23");
        assertEquals(123L, money.amountMinor());
        assertEquals("1.23", MoneyFormatter.formatMajorExact(money));
    }

    @Test
    void formatsFractionalBoundaries() {
        assertEquals("0.01", MoneyFormatter.formatMajorExact(new Money(CURRENCY, 1)));
        assertEquals("0.10", MoneyFormatter.formatMajorExact(new Money(CURRENCY, 10)));
        assertEquals("0.29", MoneyFormatter.formatMajorExact(new Money(CURRENCY, 29)));
    }

    @Test
    void parsesPositiveMinorMagnitude() {
        assertEquals(100L, MoneyParser.parseAmountMinorMagnitude("100"));
    }

    @Test
    void acceptsExactScaleExpansionForOneFractionalDigit() {
        // D-018: UNNECESSARY conversion — "1.2" == "1.20" at scale=2
        assertEquals(120L, MoneyParser.parseMajorExact(CURRENCY, "1.2").amountMinor());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e2", "1E2", "+1.00", "1,234.00", "-0", "-0.00", "0", "0.00", "1.234", "01.00", " 1.00"})
    void rejectsInvalidMajor(String raw) {
        assertThrows(IllegalArgumentException.class, () -> MoneyParser.parseMajorExact(CURRENCY, raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "+1", "1.0", "1e2", "01", "1,000"})
    void rejectsInvalidMinor(String raw) {
        assertThrows(IllegalArgumentException.class, () -> MoneyParser.parseAmountMinorMagnitude(raw));
    }

    @Test
    void moneyArithmeticIsExact() {
        Money a = new Money(CURRENCY, 29);
        Money b = new Money(CURRENCY, 10);
        assertEquals(39L, a.add(b).amountMinor());
        assertTrue(a.subtract(b).isPositive());
    }
}
