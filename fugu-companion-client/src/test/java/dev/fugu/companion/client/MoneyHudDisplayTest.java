package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MoneyHudDisplayTest {
    @Test
    void formatsYenAmountLine() {
        assertEquals("¥1,234.56", MoneyHudDisplay.formatBalanceLine("1234.56"));
        assertEquals("¥1,000.00", MoneyHudDisplay.formatBalanceLine("1000.00"));
        assertEquals("¥--", MoneyHudDisplay.formatBalanceLine("--"));
    }
}
