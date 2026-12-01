package dev.fugu.companion.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.protocol.HelloC2S;
import dev.fugu.companion.protocol.HelloS2C;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Regression tests for W4-B fugu-companion-bridge fix (BUG-059). */
final class CompanionWave4SafetyTest {
    @Test
    void bug059HandshakeRequiresMatchingNonZeroNonceAndPreventsReplay() {
        ConfigurationHandshakeGate gate =
                ConfigurationHandshakeGate.defaults("1.0.0", List.of("hud"), "cc-v1", "deploy-A");
        assertThrows(IllegalArgumentException.class, () -> gate.createChallenge(0L));

        HelloS2C challenge = gate.createChallenge(987654321L);
        assertEquals(987654321L, challenge.nonce());

        // Zero nonce rejected.
        HelloC2S zeroNonce = new HelloC2S(1, 1, "1.0.0", List.of("hud"), "cc-v1", 0L);
        var zeroOut = gate.evaluateHello(zeroNonce, "deploy-A", 987654321L);
        assertFalse(zeroOut.accepted());
        assertEquals(HandshakeRejectReason.NONCE_MISMATCH, zeroOut.reason().orElseThrow());

        // Wrong nonce rejected.
        HelloC2S wrongNonce = new HelloC2S(1, 1, "1.0.0", List.of("hud"), "cc-v1", 111111L);
        var wrongOut = gate.evaluateHello(wrongNonce, "deploy-A", 987654321L);
        assertFalse(wrongOut.accepted());
        assertEquals(HandshakeRejectReason.NONCE_MISMATCH, wrongOut.reason().orElseThrow());

        // Matching nonce accepted ONCE.
        HelloC2S valid = new HelloC2S(1, 1, "1.0.0", List.of("hud"), "cc-v1", 987654321L);
        assertTrue(gate.evaluateHello(valid, "deploy-A", 987654321L).accepted());

        // Replaying the same HelloC2S with the already-consumed nonce MUST fail.
        var replay = gate.evaluateHello(valid, "deploy-A", 987654321L);
        assertFalse(replay.accepted());
        assertEquals(HandshakeRejectReason.NONCE_MISMATCH, replay.reason().orElseThrow());
    }
}
