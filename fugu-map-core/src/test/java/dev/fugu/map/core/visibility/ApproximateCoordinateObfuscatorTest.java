package dev.fugu.map.core.visibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApproximateCoordinateObfuscatorTest {
    private static final byte[] SALT = "daily-salt-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final UUID PLAYER = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @Test
    void snapFormulaExact() {
        assertEquals(50.0, ApproximateCoordinateObfuscator.snapWithOffset(0, 0), 1e-9);
        assertEquals(50.0, ApproximateCoordinateObfuscator.snapWithOffset(99, 0), 1e-9);
        assertEquals(150.0, ApproximateCoordinateObfuscator.snapWithOffset(100, 0), 1e-9);
        assertEquals(-50.0, ApproximateCoordinateObfuscator.snapWithOffset(-1, 0), 1e-9);
        assertEquals(40.0, ApproximateCoordinateObfuscator.snapWithOffset(0, 10), 1e-9);
        assertEquals(40.0, ApproximateCoordinateObfuscator.snapWithOffset(89, 10), 1e-9);
        assertEquals(140.0, ApproximateCoordinateObfuscator.snapWithOffset(90, 10), 1e-9);
    }

    @Test
    void offsetsDeterministicInRangeAndVaryByContext() {
        ApproximateCoordinateObfuscator obf = new ApproximateCoordinateObfuscator(SALT);
        ApproximateCoordinateObfuscator.Offsets a = obf.offsets(PLAYER, "world", 20_000L);
        assertEquals(a, obf.offsets(PLAYER, "world", 20_000L));
        assertTrue(a.offsetX() >= 0 && a.offsetX() <= 99);
        assertTrue(a.offsetZ() >= 0 && a.offsetZ() <= 99);

        Set<ApproximateCoordinateObfuscator.Offsets> contexts = new HashSet<>();
        for (int i = 0; i < 12; i++) {
            contexts.add(obf.offsets(PLAYER, "world_" + i, 20_000L + i));
            contexts.add(obf.offsets(UUID.randomUUID(), "world", 20_000L));
        }
        assertTrue(contexts.size() > 1, "offsets must vary by player/world/day context");
    }

    @Test
    void xAndZOffsetsAreDomainSeparated() {
        ApproximateCoordinateObfuscator obf = new ApproximateCoordinateObfuscator(SALT);
        // Across many contexts, x and z offsets must not be identical pairs everywhere.
        boolean anyDifferent = false;
        for (int day = 0; day < 50 && !anyDifferent; day++) {
            var o = obf.offsets(PLAYER, "world", day);
            anyDifferent = o.offsetX() != o.offsetZ();
        }
        assertTrue(anyDifferent);
    }

    @Test
    void snappedPointHidesYAndIsCellStable() {
        ApproximateCoordinateObfuscator obf = new ApproximateCoordinateObfuscator(SALT);
        var offsets = obf.offsets(PLAYER, "world", 20_000L);
        double cellStartX = Math.floor((123.4 + offsets.offsetX()) / 100.0) * 100.0 - offsets.offsetX();
        var p1 = obf.snap(PLAYER, "world", 20_000L, cellStartX + 1, 55.5);
        var p2 = obf.snap(PLAYER, "world", 20_000L, cellStartX + 42, 55.5);
        assertEquals(p1.snappedX(), p2.snappedX(), 1e-9);
        assertEquals(cellStartX + 50.0, p1.snappedX(), 1e-9);
        assertTrue(p1.y().isEmpty());
        assertTrue(Double.isNaN(p1.yOrNaN()));
        assertEquals(p1, obf.approximate(PLAYER, "world", 20_000L, cellStartX + 1, 55.5));
    }

    @Test
    void validation() {
        assertThrows(IllegalArgumentException.class, () -> new ApproximateCoordinateObfuscator(new byte[15]));
        ApproximateCoordinateObfuscator obf = new ApproximateCoordinateObfuscator(SALT);
        assertThrows(IllegalArgumentException.class, () -> obf.offsets(PLAYER, "world", -1L));
        assertThrows(IllegalArgumentException.class, () -> obf.snap(PLAYER, "world", 0L, Double.NaN, 0));
        assertThrows(IllegalArgumentException.class, () -> obf.snap(PLAYER, "world", 0L, 0, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> ApproximateCoordinateObfuscator.snapWithOffset(0, 100));
        assertThrows(IllegalArgumentException.class, () -> ApproximateCoordinateObfuscator.snapWithOffset(0, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new ApproximateCoordinateObfuscator.Offsets(0, 100));
    }
}
