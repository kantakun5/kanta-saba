package dev.fugu.api.protect;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class RegionProbeContextTest {

    @Test
    void defaultIsNotProbing() {
        assertFalse(RegionProbeContext.isProbing());
    }

    @Test
    void nestedEnterKeepsProbingUntilOuterExit() {
        RegionProbeContext.enter();
        RegionProbeContext.enter();
        try {
            assertTrue(RegionProbeContext.isProbing());
        } finally {
            RegionProbeContext.exit();
        }
        assertTrue(RegionProbeContext.isProbing());
        RegionProbeContext.exit();
        assertFalse(RegionProbeContext.isProbing());
    }

    @Test
    void unbalancedExtraExitClearsSafely() {
        RegionProbeContext.enter();
        RegionProbeContext.exit();
        RegionProbeContext.exit();
        assertFalse(RegionProbeContext.isProbing());
    }
}
