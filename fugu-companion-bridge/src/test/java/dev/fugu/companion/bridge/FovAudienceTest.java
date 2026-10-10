package dev.fugu.companion.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.protocol.FovS2C;
import dev.fugu.companion.protocol.HelloC2S;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FovAudienceTest {
    @Test
    void oldClientAndMissingCompanionAreNotSent() {
        HelloC2S oldClient = new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-s0-s3-v1", 0L);
        assertEquals(FovAudience.Support.OLD, FovAudience.support(oldClient, true));
        assertFalse(FovAudience.shouldSend(FovAudience.support(oldClient, false)));
        assertTrue(FovAudience.encodeIfReady(FovAudience.Support.OLD, 1.4d, 10, 900, 10).isEmpty());

        assertEquals(FovAudience.Support.NONE, FovAudience.support(null, false));
        assertTrue(FovAudience.encodeIfReady(FovAudience.Support.NONE, 0.6d, 10, 900, 10).isEmpty());

        HelloC2S futureProtocol = new HelloC2S(9, 9, "0.1.0", List.of("hud", "fov"), "cc-s0-s3-v1", 0L);
        assertEquals(FovAudience.Support.OLD, FovAudience.support(futureProtocol, true));
    }

    @Test
    void readyClientEncodesClampedFov() {
        HelloC2S ready = new HelloC2S(1, 1, "0.1.0", List.of("hud", FovS2C.FEATURE), "cc-s0-s3-v1", 0L);
        assertEquals(FovAudience.Support.READY, FovAudience.support(ready, false));
        assertEquals(FovAudience.Support.READY, FovAudience.support(null, true));

        Optional<byte[]> encoded = FovAudience.encodeIfReady(FovAudience.Support.READY, 2.0d, 10, 0, 10);
        FovS2C decoded = FovS2C.decode(encoded.orElseThrow());
        assertEquals(1.4d, decoded.multiplier());
        assertTrue(decoded.reset());
        assertEquals(0, decoded.holdTicks());
    }
}
