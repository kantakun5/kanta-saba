package dev.fugu.companion.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.map.core.visibility.ApproximateCoordinateObfuscator;
import dev.fugu.companion.protocol.ActionC2S;
import dev.fugu.companion.protocol.HelloC2S;
import dev.fugu.companion.protocol.StateS2C;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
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
        assertEquals(
                Optional.of(CoordinateShareService.Visibility.PUBLIC),
                CoordinateShareService.parseVisibility("public"));
        assertTrue(CoordinateShareService.parseVisibility("approximate").isPresent());
        assertTrue(CoordinateShareService.parseVisibility("hidden").isPresent());
        assertEquals(
                Optional.of(CoordinateShareService.Visibility.PARTY),
                CoordinateShareService.parseVisibility("party"));
        assertEquals(
                Optional.of(CoordinateShareService.Visibility.PARTY),
                CoordinateShareService.parseVisibility(" PARTY "));
    }

    @Test
    void tabCoordinatesRespectsApproximate() {
        CoordinateShareService service = new CoordinateShareService(
                playerId -> Optional.of(new CoordinateShareService.ServerCoordinates("world", 150.0, 164.0, -20.0)));
        service.setVisibility("p1", CoordinateShareService.Visibility.APPROXIMATE);
        CoordinateShareService.ServerCoordinates tab = service.tabCoordinates("p1").orElseThrow();
        assertTrue(Double.isNaN(tab.y()), "APPROXIMATE must never publish Y");
        assertTrue(Math.abs(tab.x() - 150.0) <= 50.0 + 1e-9, "snapped X must be the 100m cell centre");
        assertTrue(Math.abs(tab.z() - (-20.0)) <= 50.0 + 1e-9, "snapped Z must be the 100m cell centre");
    }

    @Test
    void approximateMatchesDailyHmacObfuscatorWithInjectedSaltAndClock() {
        byte[] salt = "daily-salt-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        Clock clock = Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC);
        UUID playerUuid = UUID.fromString("33333333-3333-3333-3333-333333333333");
        CoordinateShareService service = new CoordinateShareService(
                playerId -> Optional.of(
                        new CoordinateShareService.ServerCoordinates(
                                "Overworld", 150.0, 164.0, -20.0, "world")),
                salt,
                clock);
        service.setVisibility(playerUuid.toString(), CoordinateShareService.Visibility.APPROXIMATE);

        long epochDay = clock.instant().atZone(ZoneOffset.UTC).toLocalDate().toEpochDay();
        ApproximateCoordinateObfuscator.ApproximatePoint expected =
                new ApproximateCoordinateObfuscator(salt)
                        .snap(playerUuid, "world", epochDay, 150.0, -20.0);
        CoordinateShareService.ServerCoordinates tab =
                service.tabCoordinates(playerUuid.toString()).orElseThrow();
        assertEquals(expected.snappedX(), tab.x(), 1e-9);
        assertEquals(expected.snappedZ(), tab.z(), 1e-9);
        assertTrue(Double.isNaN(tab.y()));
        assertEquals("Overworld", tab.worldName());
        assertEquals("world", tab.rawWorldName());
    }

    @Test
    void serverCoordinatesFourArgConstructorFallsBackRawWorldToDisplayName() {
        CoordinateShareService.ServerCoordinates coords =
                new CoordinateShareService.ServerCoordinates("world", 1, 2, 3);
        assertEquals("world", coords.rawWorldName());
        CoordinateShareService.ServerCoordinates blankRaw =
                new CoordinateShareService.ServerCoordinates("Overworld", 1, 2, 3, "  ");
        assertEquals("Overworld", blankRaw.rawWorldName());
    }

    @Test
    void restrictedWorldsNeverPublishTabCoordinates() {
        for (String rawWorld : List.of("fugu_raid", "fugu_hunt_arena")) {
            CoordinateShareService service = new CoordinateShareService(
                    playerId -> Optional.of(
                            new CoordinateShareService.ServerCoordinates(
                                    "Overworld", 150.0, 64.0, -20.0, rawWorld)));
            assertFalse(service.isMappedWorld(rawWorld));
            assertTrue(service.tabCoordinates("p1").isEmpty(), rawWorld + " PUBLIC must be hidden");
            service.setVisibility("p1", CoordinateShareService.Visibility.APPROXIMATE);
            assertTrue(service.tabCoordinates("p1").isEmpty(), rawWorld + " APPROXIMATE must be hidden");
        }
        CoordinateShareService service = new CoordinateShareService(playerId -> Optional.empty());
        assertTrue(service.isMappedWorld("world"));
        assertTrue(service.isMappedWorld("world_nether"));
        assertTrue(service.isMappedWorld("world_the_end"));
        assertFalse(service.isMappedWorld(null));
        assertFalse(service.isMappedWorld(""));
        assertFalse(service.isMappedWorld("Overworld"));
        service.setMappedWorldFilter(world -> true);
        assertTrue(service.isMappedWorld("fugu_raid"));
        service.setMappedWorldFilter(null);
        assertTrue(service.isMappedWorld("world"));
        assertFalse(service.isMappedWorld("fugu_raid"));
    }

    @Test
    void partyModeHidesGenericTabCoordinates() {
        CoordinateShareService service = new CoordinateShareService(
                playerId -> Optional.of(new CoordinateShareService.ServerCoordinates("world", 10, 64, 20)));
        service.setVisibility("p1", CoordinateShareService.Visibility.PARTY);
        assertEquals(CoordinateShareService.Visibility.PARTY, service.visibilityOf("p1"));
        assertTrue(service.tabCoordinates("p1").isEmpty());
    }

    @Test
    void dailySaltReturnsACopy() {
        byte[] salt = "daily-salt-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        CoordinateShareService service = new CoordinateShareService(
                playerId -> Optional.empty(), salt, Clock.systemUTC());
        byte[] first = service.dailySalt();
        first[0] = (byte) (first[0] ^ 0xFF);
        assertEquals(salt[0], service.dailySalt()[0]);
        assertEquals(salt.length, service.dailySalt().length);
    }

    @Test
    void visibilityAndCoordinateSharedListenersNotifyOnlyOnChangeAndUntilRemoved() {
        CoordinateShareService service = new CoordinateShareService(playerId -> Optional.empty());
        List<String> visibilityEvents = new ArrayList<>();
        List<String> sharedEvents = new ArrayList<>();
        CoordinateShareService.VisibilityChangeListener visibilityListener =
                (playerId, before, after) -> visibilityEvents.add(playerId + ":" + before + "->" + after);
        CoordinateShareService.CoordinateSharedListener sharedListener =
                (playerId, rawWorld, displayWorld, x, y, z, sharedAtMs) -> sharedEvents.add(
                        playerId + ":" + rawWorld + "/" + displayWorld + ":" + x + "," + y + "," + z + "@" + sharedAtMs);
        service.addVisibilityChangeListener(visibilityListener);
        service.addCoordinateSharedListener(sharedListener);

        // Default is PUBLIC, so setting PUBLIC is not a change.
        service.setVisibility("p1", CoordinateShareService.Visibility.PUBLIC);
        assertTrue(visibilityEvents.isEmpty());

        service.setVisibility("p1", CoordinateShareService.Visibility.PARTY);
        service.setVisibility("p1", CoordinateShareService.Visibility.PARTY);
        assertEquals(List.of("p1:PUBLIC->PARTY"), visibilityEvents);

        service.notifyCoordinateShared("p1", "world", "Overworld", 1.0, 64.0, 2.0, 123L);
        assertEquals(List.of("p1:world/Overworld:1.0,64.0,2.0@123"), sharedEvents);

        service.removeVisibilityChangeListener(visibilityListener);
        service.removeCoordinateSharedListener(sharedListener);
        service.setVisibility("p1", CoordinateShareService.Visibility.HIDDEN);
        service.notifyCoordinateShared("p1", "world", "Overworld", 3.0, 64.0, 4.0, 124L);
        assertEquals(List.of("p1:PUBLIC->PARTY"), visibilityEvents);
        assertEquals(1, sharedEvents.size());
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
