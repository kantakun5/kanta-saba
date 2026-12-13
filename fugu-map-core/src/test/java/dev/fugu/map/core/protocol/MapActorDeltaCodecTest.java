package dev.fugu.map.core.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.map.core.protocol.MapActorDeltaCodec.ActorDelta;
import dev.fugu.map.core.protocol.MapActorDeltaCodec.Frame;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MapActorDeltaCodecTest {
    private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void roundTripAndCompactSize() {
        ActorDelta a1 = new ActorDelta(A, 1.5f, 64f, -2.5f, 64, 128, 192,
                MapActorDeltaCodec.FLAG_SNEAKING | MapActorDeltaCodec.FLAG_SLIM_SKIN, 42, 128, 777);
        ActorDelta a2 = ActorDelta.of(B, 0f, 70f, 0f, -90f, 45f, 180f,
                MapActorDeltaCodec.FLAG_SWIMMING | MapActorDeltaCodec.FLAG_FALL_FLYING, 0, 1.0f, 0);
        Frame frame = new Frame(123_456L, 0x1122334455667788L, List.of(a1, a2));
        byte[] enc = MapActorDeltaCodec.encode(frame);
        assertEquals(MapActorDeltaCodec.HEADER_BYTES + 2 * MapActorDeltaCodec.ACTOR_BYTES, enc.length);
        assertEquals(38, MapActorDeltaCodec.ACTOR_BYTES);
        Frame dec = MapActorDeltaCodec.decode(enc);
        assertEquals(frame, dec);
    }

    @Test
    void emptyFrameRoundTrip() {
        Frame frame = new Frame(0L, 0L, List.of());
        byte[] enc = MapActorDeltaCodec.encode(frame);
        assertEquals(MapActorDeltaCodec.HEADER_BYTES, enc.length);
        assertEquals(frame, MapActorDeltaCodec.decode(enc));
    }

    @Test
    void angleQuantization() {
        assertEquals(0, MapActorDeltaCodec.quantizeAngle(0f));
        assertEquals(64, MapActorDeltaCodec.quantizeAngle(90f));
        assertEquals(128, MapActorDeltaCodec.quantizeAngle(180f));
        assertEquals(192, MapActorDeltaCodec.quantizeAngle(270f));
        assertEquals(192, MapActorDeltaCodec.quantizeAngle(-90f));
        assertEquals(0, MapActorDeltaCodec.quantizeAngle(360f));
        assertEquals(255, MapActorDeltaCodec.quantizeAngle(359f));
        assertEquals(180.0, MapActorDeltaCodec.dequantizeAngle(128), 0.0001);
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.quantizeAngle(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.dequantizeAngle(256));
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.dequantizeAngle(-1));
    }

    @Test
    void actorValidation() {
        assertThrows(IllegalArgumentException.class,
                () -> new ActorDelta(A, Float.NaN, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new ActorDelta(A, 0, 0, 0, 256, 0, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new ActorDelta(A, 0, 0, 0, 0, 0, 0, -1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new ActorDelta(A, 0, 0, 0, 0, 0, 0, 0, 0x10000, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new ActorDelta(A, 0, 0, 0, 0, 0, 0, 0, 0, 256, 0));
        assertThrows(IllegalArgumentException.class,
                () -> ActorDelta.of(A, 0, 0, 0, 0, 0, 0, 0, 0, 1.5f, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new ActorDelta(A, 0, Float.POSITIVE_INFINITY, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    @Test
    void strictDecodeRejections() {
        byte[] good = MapActorDeltaCodec.encode(new Frame(1L, 2L,
                List.of(new ActorDelta(A, 1, 2, 3, 0, 0, 0, 0, 0, 0, 0))));
        byte[] badMagic = good.clone();
        badMagic[0] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.decode(badMagic));
        byte[] badVersion = good.clone();
        badVersion[4] = 9;
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.decode(badVersion));
        assertThrows(IllegalArgumentException.class,
                () -> MapActorDeltaCodec.decode(Arrays.copyOf(good, good.length + 1)));
        assertThrows(IllegalArgumentException.class,
                () -> MapActorDeltaCodec.decode(Arrays.copyOf(good, good.length - 1)));
        // lying actor count (claims 2, carries 1)
        byte[] lying = good.clone();
        lying[21 + 3] = 2;
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.decode(lying));
        byte[] oversize = Arrays.copyOf(good, MapProtocolConstants.MAX_FMA2_BYTES + 1);
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.decode(oversize));
        // NaN coordinate on the wire
        byte[] nan = good.clone();
        // x float starts after header(25) + uuid(16) = 41
        int bits = Float.floatToIntBits(Float.NaN);
        nan[41] = (byte) (bits >>> 24);
        nan[42] = (byte) (bits >>> 16);
        nan[43] = (byte) (bits >>> 8);
        nan[44] = (byte) bits;
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.decode(nan));
    }

    @Test
    void hugeActorCountRejectedWithoutOverflowOrOom() {
        // P0-1 regression: 0x4000_0000 * 38 overflows a 32-bit int to 0, which used to
        // pass the exact-size check against an empty actor section.
        byte[] raw = new byte[MapActorDeltaCodec.HEADER_BYTES];
        System.arraycopy(new byte[] { 0x46, 0x4D, 0x41, 0x32 }, 0, raw, 0, 4); // FMA2
        raw[4] = 1;
        // count at offset 21..24 = 0x4000_0000
        raw[21] = 0x40;
        assertThrows(IllegalArgumentException.class, () -> MapActorDeltaCodec.decode(raw));
    }

    @Test
    void flagConstantsDistinct() {
        int[] flags = {
                MapActorDeltaCodec.FLAG_SNEAKING, MapActorDeltaCodec.FLAG_DASHING,
                MapActorDeltaCodec.FLAG_SWIMMING, MapActorDeltaCodec.FLAG_FALL_FLYING,
                MapActorDeltaCodec.FLAG_RIDING, MapActorDeltaCodec.FLAG_SLIM_SKIN,
                MapActorDeltaCodec.FLAG_ON_GROUND, MapActorDeltaCodec.FLAG_SPRINTING };
        long distinct = Arrays.stream(flags).distinct().count();
        assertEquals(flags.length, distinct);
    }
}
