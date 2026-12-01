package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Regression tests for BUG-112, BUG-113, BUG-114, BUG-115 (fugu-market Wave 2). */
final class MarketSafetyRegressionTest {
    @Test
    void bug112BoundedHttpReaderRejectsOversizedPayload() throws Exception {
        byte[] okBytes = "{\"rate\":150.25}".getBytes(StandardCharsets.UTF_8);
        assertEquals(
                "{\"rate\":150.25}",
                FxHttp.readBoundedUtf8(new ByteArrayInputStream(okBytes), 128));

        byte[] huge = new byte[200];
        assertThrows(
                IOException.class,
                () -> FxHttp.readBoundedUtf8(new ByteArrayInputStream(huge), 128));
    }

    @Test
    void bug114ExceedsCapAndSaturatingAddNeverWrapNegative() {
        long cap = Long.MAX_VALUE;
        assertTrue(MarketBook.exceedsCap(Long.MAX_VALUE - 5, 10, cap));
        assertFalse(MarketBook.exceedsCap(Long.MAX_VALUE - 10, 10, cap));
        assertTrue(MarketBook.exceedsCap(100, 1, 100));
        assertEquals(Long.MAX_VALUE, MarketBook.saturatingAdd(Long.MAX_VALUE - 5, 100));
    }

    @Test
    void bug115SafeCoinsToMinorFallsBackInsteadOfThrowingOnOverflow() {
        long huge = Long.MAX_VALUE;
        assertEquals(500L * MarketMath.MINOR_PER_COIN, MarketSettings.safeCoinsToMinor(huge, 500L));
        assertEquals(500L * MarketMath.MINOR_PER_COIN, MarketSettings.safeCoinsToMinor(-10L, 500L));
        assertEquals(123L * MarketMath.MINOR_PER_COIN, MarketSettings.safeCoinsToMinor(123L, 500L));
    }
}
