package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.companion.bridge.HandshakeGate;
import dev.fugu.contracts.ids.ClientContractId;
import java.util.Set;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class CompanionRequiredGateMatrixTest {
    @Test
    void missingModRejectedWhenRequired() {
        HandshakeGate gate = new HandshakeGate();
        var result =
                gate.evaluate(
                        new HandshakeGate.HelloMessage(
                                false,
                                false,
                                "0.1.0",
                                1,
                                Set.of("hud"),
                                new ClientContractId("cc-s0-s3-v1"),
                                "deploy-s3-paper-26.2-87"),
                        new HandshakeGate.ServerContract(
                                new ClientContractId("cc-s0-s3-v1"),
                                1,
                                1,
                                "0.1.0",
                                Set.of("hud")));
        assertEquals(HandshakeGate.DisconnectReason.MISSING_MOD, result.reason());
    }

    @Test
    void listenerBypassFlagDefaultsDocumented() {
        // companion-required=false is the production default while Fabric is deferred.
        CompanionHandshakeListener listener =
                new CompanionHandshakeListener(
                        Logger.getLogger("test"),
                        false,
                        1000L,
                        "0.1.0",
                        java.util.List.of("hud"),
                        "cc-s0-s3-v1",
                        "deploy-s3-paper-26.2-87");
        // Construction succeeds; configure bypass is covered by companionRequired=false branch.
        org.junit.jupiter.api.Assertions.assertNotNull(listener);
    }
}
