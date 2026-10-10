package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class CoinflipMathTest {
    @Test
    void majorToMinorScale2() {
        assertEquals(10000L, CoinflipMath.majorToMinor(100.00d, 2));
        assertEquals(100L, CoinflipMath.majorToMinor(1.00d, 2));
    }

    @Test
    void rejectsNonExactScale() {
        assertThrows(ArithmeticException.class, () -> CoinflipMath.majorToMinor(1.001d, 2));
    }

    @Test
    void winnerPick() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertEquals(a, CoinflipMath.winner(a, b, true));
        assertEquals(b, CoinflipMath.winner(a, b, false));
    }
}
