package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.bridge.HandshakeGate;
import dev.fugu.companion.bridge.HudModel;
import dev.fugu.contracts.ids.ClientContractId;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CompanionClientSessionTest {
    @Test
    void enablesHudOnlyAfterHandshake() {
        CompanionClientSession session = new CompanionClientSession();
        HandshakeGate.ServerContract contract =
                new HandshakeGate.ServerContract(
                        new ClientContractId("c1"), 1, 1, "0.1.0", Set.of("hud"));
        assertFalse(session.isEnabled());
        assertThrows(IllegalStateException.class, () -> session.applyHud(new HudModel("p", "1.00", 20.0, 1L)));

        HandshakeGate.HelloMessage hello =
                new HandshakeGate.HelloMessage(
                        true, true, "0.1.0", 1, Set.of("hud"), new ClientContractId("c1"), "dep");
        assertTrue(session.handshake(hello, contract).accepted());
        session.applyHud(new HudModel("p", "1.00", 20.0, 1L));
        assertEquals("1.00", session.currentHud().orElseThrow().balanceMajorExact());
    }
}
