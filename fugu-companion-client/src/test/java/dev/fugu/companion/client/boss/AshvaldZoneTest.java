package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AshvaldZoneTest {
    private static ByteBuffer packet(int count) {
        return ByteBuffer.allocate(21 + count * 61)
                .putInt(0x46415A31).putLong(13).putLong(17).put((byte) count);
    }

    private static void zone(ByteBuffer out, int shape, double size, double secondary) {
        out.put((byte) shape).putDouble(1).putDouble(64).putDouble(-3)
                .putDouble(-3).putDouble(4).putDouble(size).putDouble(secondary)
                .putShort((short) 10).putShort((short) 26);
    }

    @Test
    void judgmentKeepsBothWarningsUntilTheServerReplacesThem() {
        ByteBuffer data = packet(2);
        zone(data, 1, 9.5, 85);
        zone(data, 2, 18, 2.8);
        var frame = AshvaldZone.decode(data.array(), 1000).orElseThrow();
        assertEquals(new UUID(13, 17), frame.bossId());
        var cone = frame.zones().getFirst();
        assertEquals(AshvaldZone.Shape.CONE, cone.shape());
        assertEquals(-0.6, cone.dirX(), 1e-8);
        assertEquals(0.8, cone.dirZ(), 1e-8);
        assertEquals(85, cone.secondary());
        assertEquals(0.5f, cone.progress(150));
        assertEquals(1f, cone.progress(5000));
        assertEquals(AshvaldZone.Shape.LINE, frame.zones().getLast().shape());
        assertEquals(2.8, frame.zones().getLast().secondary());
        assertTrue(AshvaldZone.decode(packet(0).array(), 1800).orElseThrow().zones().isEmpty());
    }

    @Test
    void rejectsCorruptShapesInsteadOfPaintingASafeCenterAsDanger() {
        ByteBuffer data = packet(1);
        zone(data, 3, 13, 5.5);
        assertEquals(5.5, AshvaldZone.decode(data.array(), 0).orElseThrow().zones().getFirst().secondary());
        assertTrue(AshvaldZone.decode(Arrays.copyOf(data.array(), 81), 0).isEmpty());
        assertTrue(AshvaldZone.decode(Arrays.copyOf(data.array(), 83), 0).isEmpty());
        for (double inner : new double[] {0, 14, Double.NaN, Double.POSITIVE_INFINITY}) {
            ByteBuffer bad = packet(1);
            zone(bad, 3, 13, inner);
            assertTrue(AshvaldZone.decode(bad.array(), 0).isEmpty());
        }
    }
}
