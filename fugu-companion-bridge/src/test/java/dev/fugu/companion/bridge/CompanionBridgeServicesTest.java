package dev.fugu.companion.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.companion.protocol.ActionC2S;
import dev.fugu.companion.protocol.HelloC2S;
import dev.fugu.companion.protocol.StateS2C;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompanionBridgeServicesTest {
    @Test
    void handshakeRejectsDistinguishedFailuresButNotDeploymentOnlyDrift() {
        ConfigurationHandshakeGate gate = ConfigurationHandshakeGate.defaults(
                "1.0.0", List.of("hud", "coords"), "cc-v1", "deploy-A");

        assertEquals(
                HandshakeRejectReason.MISSING_MOD,
                gate.evaluateMissingMod().reason().orElseThrow());
        assertEquals(
                HandshakeRejectReason.TIMEOUT,
                gate.evaluateTimeout(10_001).reason().orElseThrow());
        assertTrue(gate.evaluateTimeout(100).awaiting());

        HelloC2S good = new HelloC2S(1, 1, "1.0.0", List.of("hud", "coords"), "cc-v1", 1L);
        assertTrue(gate.evaluateHello(good, "deploy-B-different").accepted());

        assertEquals(
                HandshakeRejectReason.VERSION_MISMATCH,
                gate.evaluateHello(
                                new HelloC2S(1, 1, "0.9.0", List.of("hud", "coords"), "cc-v1", 1L),
                                "deploy-A")
                        .reason()
                        .orElseThrow());
        assertEquals(
                HandshakeRejectReason.PROTOCOL_MISMATCH,
                gate.evaluateHello(
                                new HelloC2S(9, 9, "1.0.0", List.of("hud", "coords"), "cc-v1", 1L),
                                "deploy-A")
                        .reason()
                        .orElseThrow());
        assertEquals(
                HandshakeRejectReason.FEATURE_MISMATCH,
                gate.evaluateHello(new HelloC2S(1, 1, "1.0.0", List.of("hud"), "cc-v1", 1L), "deploy-A")
                        .reason()
                        .orElseThrow());
        assertEquals(
                HandshakeRejectReason.CLIENT_CONTRACT_MISMATCH,
                gate.evaluateHello(
                                new HelloC2S(1, 1, "1.0.0", List.of("hud", "coords"), "cc-other", 1L),
                                "deploy-A")
                        .reason()
                        .orElseThrow());
        assertEquals(
                HandshakeRejectReason.NONCE_MISMATCH,
                gate.evaluateHello(
                                new HelloC2S(1, 1, "1.0.0", List.of("hud", "coords"), "cc-v1", 999L),
                                "deploy-A",
                                42L)
                        .reason()
                        .orElseThrow());
        assertTrue(
                gate.evaluateHello(
                                new HelloC2S(1, 1, "1.0.0", List.of("hud", "coords"), "cc-v1", 42L),
                                "deploy-B-different",
                                42L)
                        .accepted());
    }

    @Test
    void coordinateShareIgnoresClientDeclaredCoordsAndDefaultsPublic() {
        CoordinateShareService service = new CoordinateShareService(
                playerId -> Optional.of(new CoordinateShareService.ServerCoordinates("world", 10, 64, 20)));
        assertEquals(CoordinateShareService.Visibility.PUBLIC, service.visibilityOf("p1"));

        ActionC2S action = ActionC2S.shareCoordinatesWithClientCoords(1L, 2L, 999, 999, 999);
        CoordinateShareService.ShareResult shared = service.handleAction("p1", action);
        assertTrue(shared.shared());
        assertEquals(10.0d, shared.coordinates().orElseThrow().x());
        assertTrue(shared.ignoredClientDeclaredCoords());

        service.setVisibility("p1", CoordinateShareService.Visibility.HIDDEN);
        CoordinateShareService.ShareResult hiddenShare = service.handleAction("p1", action);
        assertTrue(hiddenShare.shared());
        assertEquals(10.0d, hiddenShare.coordinates().orElseThrow().x());
        assertTrue(service.tabCoordinates("p1").isEmpty());
    }

    @Test
    void parseVisibilityModes() {
        assertTrue(CoordinateShareService.parseVisibility("public").isPresent());
        assertTrue(CoordinateShareService.parseVisibility("approximate").isPresent());
        assertTrue(CoordinateShareService.parseVisibility("hidden").isPresent());
        assertTrue(CoordinateShareService.parseVisibility("party").isEmpty());
    }

    @Test
    void tabCoordinatesRespectsApproximate() {
        CoordinateShareService service = new CoordinateShareService(
                playerId -> Optional.of(new CoordinateShareService.ServerCoordinates("world", 150.0, 164.0, -20.0)));
        service.setVisibility("p1", CoordinateShareService.Visibility.APPROXIMATE);
        CoordinateShareService.ServerCoordinates tab = service.tabCoordinates("p1").orElseThrow();
        assertEquals(100.0, tab.x());
        assertEquals(100.0, tab.y());
        assertEquals(-100.0, tab.z());
    }

    @Test
    void hudPublisherEmitsAbsoluteBalanceAndSequence() {
        java.util.concurrent.atomic.AtomicInteger balanceCalls =
                new java.util.concurrent.atomic.AtomicInteger();
        CurrencyService currencyService = new CurrencyService() {
            @Override
            public BalanceResult getBalance(BalanceRequest request) {
                balanceCalls.incrementAndGet();
                return BalanceResult.ok(Money.ofMinor(request.currencyId(), 250L));
            }

            @Override
            public PostingResult postSourceReward(PostingRequest request) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.INTERNAL);
            }
        };
        HudStatePublisher publisher = new HudStatePublisher(
                currencyService, new CurrencyId("fugu:coin"), 1, 1, () -> 20.0d, () -> 11.0d);
        ControlContext ctx = new ControlContext(new DeploymentId("d1"), 1L);
        StateS2C first = publisher.snapshot(new PlayerId("p1"), ctx);
        StateS2C second = publisher.snapshot(new PlayerId("p1"), ctx);
        StateS2C cached = publisher.snapshotWithBalance(999L);
        assertEquals(250L, first.balanceMinor());
        assertEquals(1L, first.sequence());
        assertEquals(2L, second.sequence());
        assertEquals(20.0d, first.tps());
        assertEquals(11.0d, first.mspt());
        assertEquals(999L, cached.balanceMinor());
        assertEquals(3L, cached.sequence());
        assertEquals(2, balanceCalls.get());
    }
}
