package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CoinTextTest {
    @Test
    void formatsWholeAndFractionalCoins() {
        assertEquals("2,500", CoinText.format(250_000L, 2));
        assertEquals("1,500", CoinText.format(150_000L, 2));
        assertEquals("123.45", CoinText.format(12_345L, 2));
        assertEquals("100", CoinText.format(100L, 0));
    }
}
