package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class CanonicalDecimalTest {

    @Test
    void acceptsCanonicalPositiveDecimals() {
        for (String value : new String[] {"1", "9", "10", "100", "0.5", "0.05", "0.0001",
                "1.6", "8", "10.25", "123.456", "0.999999999999999999999"}) {
            assertTrue(CanonicalDecimal.isCanonical(value), value);
        }
    }

    @Test
    void rejectsNonCanonicalForms() {
        for (String value : new String[] {"0", "0.0", "1.0", "1.60", "0.50", "0.500", "00.5",
                "01", "007", "1.", ".5", "-1", "+1", "1e2", "1E2", "1e-2", " 1", "1 ", "",
                "1,5", "1..5", "NaN", "Infinity", "0x10", "１２３", "1_000"}) {
            assertFalse(CanonicalDecimal.isCanonical(value), value);
        }
        assertFalse(CanonicalDecimal.isCanonical(null));
    }

    @Test
    void formatStripsTrailingZeroes() {
        assertEquals("1.6", CanonicalDecimal.format(new BigDecimal("1.60")));
        assertEquals("100", CanonicalDecimal.format(new BigDecimal("100.0")));
        assertEquals("0.5", CanonicalDecimal.format(new BigDecimal("0.500")));
        assertEquals("8", CanonicalDecimal.format(8.0));
        assertEquals("1.6", CanonicalDecimal.format(1.6));
        assertEquals("0.05", CanonicalDecimal.format(0.05));
        assertEquals("0.05", CanonicalDecimal.format(new BigDecimal("0.0500")));
    }

    @Test
    void formatRejectsNonPositiveOrNonFinite() {
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.format(BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.format(new BigDecimal("-1")));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.format(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.format(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.format(0.0));
    }

    @Test
    void launchAndTeleportBounds() {
        assertEquals("1.6", CanonicalDecimal.requireLaunchSpeed("1.6"));
        assertEquals("1", CanonicalDecimal.requireLaunchSpeed("1"));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.requireLaunchSpeed("1.7"));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.requireLaunchSpeed("2"));
        assertEquals("8", CanonicalDecimal.requireTeleportDistance("8"));
        assertEquals("7.5", CanonicalDecimal.requireTeleportDistance("7.5"));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.requireTeleportDistance("8.1"));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.requireTeleportDistance("80"));
    }

    @Test
    void boundsUseExactBigDecimalNotDoubleRounding() {
        // These round to exactly 1.6 / 8.0 as doubles, so a double-stage bound
        // check would wrongly accept them; the string-stage BigDecimal
        // comparison must reject them (P2-19).
        assertEquals(1.6, Double.parseDouble("1.6000000000000001"));
        assertEquals(8.0, Double.parseDouble("8.0000000000000001"));
        assertThrows(IllegalArgumentException.class,
                () -> CanonicalDecimal.requireLaunchSpeed("1.6000000000000001"));
        assertThrows(IllegalArgumentException.class,
                () -> CanonicalDecimal.requireTeleportDistance("8.0000000000000001"));
        // Just inside the bounds stays accepted at full precision.
        assertEquals("1.5999999999999999", CanonicalDecimal.requireLaunchSpeed("1.5999999999999999"));
        assertEquals("7.999999999999999", CanonicalDecimal.requireTeleportDistance("7.999999999999999"));
    }

    @Test
    void parseIsExact() {
        assertEquals(new BigDecimal("0.05"), CanonicalDecimal.parse("0.05"));
        assertEquals(1.6, CanonicalDecimal.toDoubleBounded("1.6"));
        assertThrows(IllegalArgumentException.class, () -> CanonicalDecimal.parse("1.60"));
    }
}
