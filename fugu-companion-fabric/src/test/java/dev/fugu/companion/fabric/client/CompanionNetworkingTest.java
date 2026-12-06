package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.bridge.ConfigurationHandshakeGate;
import dev.fugu.companion.protocol.HelloC2S;
import dev.fugu.companion.protocol.HelloS2C;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompanionNetworkingTest {
    @Test
    void buildHelloMatchesServerGateContract() {
        ConfigurationHandshakeGate gate =
                ConfigurationHandshakeGate.defaults(
                        "0.1.0", List.of("hud"), "cc-s0-s3-v1", "deploy-s3-paper-26.2-87");
        HelloC2S hello = CompanionNetworking.buildHello(0L);
        assertEquals("0.1.0", hello.modVersion());
        assertEquals("cc-s0-s3-v1", hello.clientContractId());
        assertTrue(hello.features().contains("hud"));
        assertTrue(gate.evaluateHello(hello, "").accepted());
    }

    @Test
    void challengeReplyEchoesServerNonceAndPassesGate() {
        ConfigurationHandshakeGate gate =
                ConfigurationHandshakeGate.defaults(
                        "0.1.0", List.of("hud"), "cc-s0-s3-v1", "deploy-s3-paper-26.2-87");
        long nonce = 0x1234_5678_9ABC_DEF0L;
        HelloS2C challenge = gate.createChallenge(nonce);

        byte[] replyBytes = CompanionNetworking.buildChallengeReplyBytes(challenge.encode());
        assertNotNull(replyBytes);
        HelloC2S reply = HelloC2S.decode(replyBytes);
        assertEquals(nonce, reply.serverNonce());
        assertTrue(gate.evaluateHello(reply, "", nonce).accepted());
    }

    @Test
    void challengeReplyRejectsNullEmptyOversizedAndMalformed() {
        assertNull(CompanionNetworking.buildChallengeReplyBytes(null));
        assertNull(CompanionNetworking.buildChallengeReplyBytes(new byte[0]));
        assertNull(
                CompanionNetworking.buildChallengeReplyBytes(
                        new byte[CompanionNetworking.MAX_HELLO_CHALLENGE_BYTES + 1]));
        assertThrows(
                IllegalArgumentException.class,
                () -> CompanionNetworking.buildChallengeReplyBytes(new byte[] {0, 1, 2, 3}));
    }
}
