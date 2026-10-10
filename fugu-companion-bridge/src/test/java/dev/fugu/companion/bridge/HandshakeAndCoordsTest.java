package dev.fugu.companion.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.protocol.ActionC2S;
import dev.fugu.contracts.ids.ClientContractId;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HandshakeAndCoordsTest {
    @Test
    void acceptsMatchingContractEvenIfDeploymentDiffers() {
        HandshakeGate gate = new HandshakeGate();
        HandshakeGate.ServerContract contract =
                new HandshakeGate.ServerContract(
                        new ClientContractId("client-1"), 1, 1, "0.1.0", Set.of("hud", "coords"));
        HandshakeGate.HelloMessage hello =
                new HandshakeGate.HelloMessage(
                        true,
                        true,
                        "0.1.0",
                        1,
                        Set.of("hud", "coords"),
                        new ClientContractId("client-1"),
                        "other-deployment");
        assertTrue(gate.evaluate(hello, contract).accepted());
    }

    @Test
    void rejectsContractMismatch() {
        HandshakeGate gate = new HandshakeGate();
        HandshakeGate.ServerContract contract =
                new HandshakeGate.ServerContract(
                        new ClientContractId("client-1"), 1, 1, "0.1.0", Set.of("hud"));
        HandshakeGate.HelloMessage hello =
                new HandshakeGate.HelloMessage(
                        true,
                        true,
                        "0.1.0",
                        1,
                        Set.of("hud"),
                        new ClientContractId("client-2"),
                        "dep");
        HandshakeGate.HandshakeResult result = gate.evaluate(hello, contract);
        assertFalse(result.accepted());
        assertEquals(HandshakeGate.DisconnectReason.CLIENT_CONTRACT_MISMATCH, result.reason());
    }

    @Test
    void ignoresClientCoordinates() {
        CoordinateShareService service = new CoordinateShareService(
                playerId -> Optional.of(
                        new CoordinateShareService.ServerCoordinates("world", 10.0, 64.0, -20.0)));
        service.setVisibility("p1", CoordinateShareService.Visibility.PUBLIC);
        CoordinateShareService.ShareResult result = service.handleAction(
                "p1",
                ActionC2S.shareCoordinatesWithClientCoords(1L, 2L, 1.0, 2.0, 3.0));
        assertTrue(result.shared());
        assertTrue(result.ignoredClientDeclaredCoords());
        assertEquals(10.0, result.coordinates().orElseThrow().x());
        assertEquals(64.0, result.coordinates().orElseThrow().y());
        assertEquals(-20.0, result.coordinates().orElseThrow().z());
    }

    @Test
    void hudModelCarriesReadOnlyProjection() {
        HudModel hud = new HudModel("player-1", "12.34", 19.9, 3L);
        assertEquals("12.34", hud.balanceMajorExact());
        assertEquals(3L, hud.controlEpoch());
    }
}
