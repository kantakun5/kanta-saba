package dev.fugu.lounge.billiards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.billiards.BilliardSession.State;
import dev.fugu.lounge.core.BilliardPhysics;
import dev.fugu.lounge.core.BilliardPhysics.BallState;
import dev.fugu.lounge.core.BilliardRules;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BilliardRuntimeTest {

    private static InstallationRecord sampleTable(Facing facing) {
        return new InstallationRecord(
                "tbl-1",
                LoungeType.BILLIARDS,
                UUID.randomUUID(),
                "world",
                10,
                64,
                20,
                facing,
                FeltTheme.GREEN,
                true,
                1000L,
                1000L);
    }

    @Test
    void aimYawAndCueYawRoundtripAcrossAllFourFacings() {
        double[] localAngles = {0.0, Math.PI / 2.0, -Math.PI / 2.0, 0.73, -2.15};
        for (Facing facing : Facing.values()) {
            for (double angle : localAngles) {
                double aimLocalX = Math.cos(angle);
                double aimLocalZ = Math.sin(angle);
                double worldAimX = aimLocalX * facing.rightX() + aimLocalZ * facing.modX();
                double worldAimZ = aimLocalX * facing.rightZ() + aimLocalZ * facing.modZ();

                // Player looking along worldAim has yaw atan2(-worldAimX, worldAimZ)
                float playerYaw = (float) Math.toDegrees(Math.atan2(-worldAimX, worldAimZ));
                double computedAim = BilliardSession.worldYawToTableAimRad(facing, playerYaw);
                assertEquals(0.0, BilliardSession.shortestAngleDiffRad(angle, computedAim), 1e-4,
                        "aim roundtrip failed for facing=" + facing + " angle=" + angle);

                // After ItemDisplayRenderer's Y-180 deg flip, entity +Z (-sin(cueYaw), cos(cueYaw))
                // renders along (sin(cueYaw), -cos(cueYaw)), which must equal -worldAim.
                float cueYaw = BilliardSession.cueYawDegrees(facing, angle);
                double cueRad = Math.toRadians(cueYaw);
                double renderedButtX = Math.sin(cueRad);
                double renderedButtZ = -Math.cos(cueRad);
                assertEquals(-worldAimX, renderedButtX, 1e-4, "cue butt X mismatch for " + facing);
                assertEquals(-worldAimZ, renderedButtZ, 1e-4, "cue butt Z mismatch for " + facing);
            }
        }
        assertEquals(6.0f, BilliardTableVisuals.CUE_PITCH_DEGREES, 1e-6f);
    }

    @Test
    void cueLocalPosShiftsBackwardAlongMinusAimDir() {
        Vec3 pos = BilliardTableVisuals.computeCueLocalPos(0.10, -0.20, 0.0, 0.25);
        assertEquals(0.10 - (0.08 + 0.25), pos.x(), 1e-6);
        assertEquals(-0.20, pos.z(), 1e-6);
        assertTrue(pos.y() > BilliardPhysics.BALL_RADIUS + 0.02);
    }

    @Test
    void lampLocalYPlacesDisplayAtCeilingHeightAcrossAllFacings() {
        assertEquals(1.12, BilliardTableVisuals.LAMP_LOCAL_Y, 1e-9);
        BlockPos origin = new BlockPos(10, 64, 20);
        for (Facing facing : Facing.values()) {
            Vec3 lampWorld = LoungeGeometry.billiardLocalToWorld(
                    origin, facing, 0.0, BilliardTableVisuals.LAMP_LOCAL_Y, 0.0);
            assertEquals(origin.y() + 2.00, lampWorld.y(), 1e-9);
        }
    }

    @Test
    void statusDisplaySitsCenteredBelowTiffanyLampAndAboveTableSightlines() {
        assertEquals(0.0, BilliardTableVisuals.STATUS_LOCAL_Z, 1e-9);
        assertTrue(BilliardTableVisuals.STATUS_LOCAL_Y > 0.35,
                "status anchor must stay cleanly above felt and balls");
        double threeLineTopY = BilliardTableVisuals.STATUS_LOCAL_Y + 3 * 0.25 * BilliardTableVisuals.STATUS_SCALE;
        double lowestBulbTipY = BilliardTableVisuals.LAMP_LOCAL_Y - 0.265;
        assertTrue(threeLineTopY < lowestBulbTipY,
                "3-line status plaque top (" + threeLineTopY + ") must stay below lamp bulb tip (" + lowestBulbTipY + ")");
    }

    @Test
    void powerOscillationWaveBouncesBetween15And100Percent() {
        assertEquals(0.15, BilliardSession.oscillatePower01(0), 1e-9);
        assertEquals(0.575, BilliardSession.oscillatePower01(10), 1e-9);
        assertEquals(1.00, BilliardSession.oscillatePower01(20), 1e-9);
        assertEquals(0.575, BilliardSession.oscillatePower01(30), 1e-9);
        assertEquals(0.15, BilliardSession.oscillatePower01(40), 1e-9);
        assertEquals(1.00, BilliardSession.oscillatePower01(60), 1e-9);
        assertTrue(BilliardTableVisuals.computeCueLocalPos(0, 0, 0, BilliardSession.cuePullbackMeters(1.0)).x()
                < BilliardTableVisuals.computeCueLocalPos(0, 0, 0, BilliardSession.cuePullbackMeters(0.15)).x());
        assertTrue(BilliardSession.renderPowerBar(0.5).contains("50%"));
    }

    @Test
    void sneakAimRefinesAtQuarterRate() {
        BilliardSession session = BilliardSession.createSolo(
                sampleTable(Facing.SOUTH), UUID.randomUUID(), "Tester", BilliardRules.Mode.PRACTICE, new Random(1L));
        // Facing SOUTH: yaw=-90 looks +X (angle 0)
        session.updateAimFromPlayerLook(-90.0f, false);
        assertEquals(0.0, session.aimAngleRad(), 1e-4);

        // Turn 40 deg while sneaking -> only 10 deg change
        session.updateAimFromPlayerLook(-50.0f, true);
        assertEquals(Math.toRadians(10.0), session.aimAngleRad(), 1e-4);
    }

    @Test
    void respotAvoidsOverlapsAlongFootSpotLine() {
        List<BallState> balls = List.of(
                new BallState(0, -0.61, 0.0, 0, 0, false, 0, 0, 0, 1),
                new BallState(1, BilliardPhysics.FOOT_SPOT_X, 0.0, 0, 0, false, 0, 0, 0, 1),
                new BallState(2, BilliardPhysics.FOOT_SPOT_X + 0.08, 0.0, 0, 0, false, 0, 0, 0, 1),
                new BallState(8, 0.0, 0.0, 0, 0, true, 0, 0, 0, 1));
        BilliardPhysics phys = BilliardPhysics.fromBalls(balls);
        assertTrue(phys.respotBall(8, BilliardPhysics.FOOT_SPOT_X, 0.0));
        BallState eight = phys.ball(8);
        assertFalse(eight.pocketed());
        double minSep = 2.0 * BilliardPhysics.BALL_RADIUS;
        for (BallState other : phys.balls()) {
            if (other.id() != 8 && !other.pocketed()) {
                double dist = Math.hypot(eight.x() - other.x(), eight.z() - other.z());
                assertTrue(dist >= minSep - 1e-5, "respotted ball overlapped ball " + other.id());
            }
        }
    }

    @Test
    void pocketTrayPositioningAdvancesAlongFootReturnChute() {
        Vec3 first = BilliardTableVisuals.pocketTrayLocalPos(0);
        Vec3 second = BilliardTableVisuals.pocketTrayLocalPos(1);
        Vec3 last = BilliardTableVisuals.pocketTrayLocalPos(14);
        assertEquals(1.34, first.x(), 1e-9);
        assertEquals(-0.22, first.y(), 1e-9);
        assertEquals(-0.35, first.z(), 1e-9);
        assertEquals(0.05, second.z() - first.z(), 1e-9);
        assertEquals(0.35, last.z(), 1e-9);
    }

    @Test
    void raycastFeltLocalClampsKitchenAndTableBounds() {
        BlockPos origin = new BlockPos(10, 64, 20);
        Vec2 hit = BilliardSession.raycastFeltLocal(
                11.5, 66.0, 21.0, 1.0, -1.0, 0.0, origin, Facing.SOUTH, true, -0.61, 0.0);
        assertTrue(hit.u() <= BilliardPhysics.HEAD_SPOT_X + 1e-9);
        assertTrue(hit.u() >= -(BilliardPhysics.HALF_X - BilliardPhysics.BALL_RADIUS) - 1e-9);
        assertTrue(Math.abs(hit.v()) <= BilliardPhysics.HALF_Z - BilliardPhysics.BALL_RADIUS + 1e-9);
    }

    @Test
    void sessionTransitionsAndRunoutTracking() {
        UUID host = UUID.randomUUID();
        UUID challenger = UUID.randomUUID();
        BilliardSession lobby = BilliardSession.createLobby(
                sampleTable(Facing.EAST), host, "Alice", BilliardRules.Mode.EIGHT_BALL, 50_000L, new Random(7L));
        assertEquals(State.LOBBY, lobby.state());
        assertNull(lobby.opponentUuid());
        assertEquals(host, lobby.activePlayerUuid());
        assertTrue(lobby.summaryLine().contains("Alice"));
        assertTrue(lobby.summaryLine().contains("500"));

        lobby.startTwoPlayer(challenger, "Bob", new Random(7L));
        assertEquals(State.AIMING, lobby.state());
        assertEquals(challenger, lobby.opponentUuid());
        assertEquals(host, lobby.activePlayerUuid());
        assertEquals(50_000L, lobby.stakeMinor());

        // Host takes break + follow-up shot without opponent shooting after break -> runout
        lobby.recordShotTaken(host, true);
        lobby.recordShotTaken(host, false);
        assertEquals(2, lobby.totalShotsTaken());
        assertTrue(lobby.isRunoutWin(host));

        // Once opponent shoots after break, no longer a runout
        lobby.recordShotTaken(challenger, false);
        assertFalse(lobby.isRunoutWin(host));

        // Break-scratch-on-8 loss must NOT falsely award runout to opponent who took 0 shots
        BilliardSession scratchOnBreak = BilliardSession.createLobby(
                sampleTable(Facing.SOUTH), host, "Alice", BilliardRules.Mode.EIGHT_BALL, 0L, new Random(8L));
        scratchOnBreak.startTwoPlayer(challenger, "Bob", new Random(8L));
        scratchOnBreak.recordShotTaken(host, true);
        assertEquals(1, scratchOnBreak.shotsTakenBy(host));
        assertEquals(0, scratchOnBreak.shotsTakenBy(challenger));
        assertFalse(scratchOnBreak.isRunoutWin(challenger));

        BilliardSession solo = BilliardSession.createSolo(
                sampleTable(Facing.NORTH), host, "Alice", BilliardRules.Mode.PRACTICE, new Random(3L));
        assertEquals(State.AIMING, solo.state());
        solo.recordShotTaken(host, true);
        solo.resetSoloRack(new Random(4L));
        assertEquals(0, solo.totalShotsTaken());
        assertEquals(State.AIMING, solo.state());
    }

    @Test
    void isPlayerInMatchReflectsOnlyBilliardsStateDespiteExternalMatchCheck(@TempDir Path tmp) throws Exception {
        Ledger noopLedger = new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return CompletableFuture.completedFuture(0L);
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                return CompletableFuture.completedFuture(Pay.good("h1"));
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(Pay.good());
            }
        };
        try (LoungeDatabase db = new LoungeDatabase(tmp.resolve("lounge.db"), 0)) {
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(noopLedger, db);
            BilliardManager manager = new BilliardManager(null, LoungeConfig.defaults(), db, escrow);
            UUID externalOnlyPlayer = UUID.randomUUID();
            manager.setExternalMatchCheck(uuid -> uuid.equals(externalOnlyPlayer));
            assertFalse(manager.isPlayerInMatch(externalOnlyPlayer),
                    "isPlayerInMatch must only report Billiards state, not externalMatchCheck");
        }
    }

    @Test
    void shotTimeoutBoundaryConsecutiveCountAndResetOnNormalShot() {
        UUID host = UUID.randomUUID();
        UUID challenger = UUID.randomUUID();
        BilliardSession session = BilliardSession.createLobby(
                sampleTable(Facing.SOUTH), host, "Alice", BilliardRules.Mode.EIGHT_BALL, 0L, new Random(7L));
        session.startTwoPlayer(challenger, "Bob", new Random(7L));
        assertFalse(session.isTurnTimedOut(1_000_000L), "clock unset -> never timed out");
        session.resetTurnClock(1_000L);
        assertFalse(session.isTurnTimedOut(1_000L + 44_999L));
        assertTrue(session.isTurnTimedOut(1_000L + 45_000L), "45s per shot boundary");
        assertEquals(1, session.registerTimeout(host));
        assertEquals(2, session.registerTimeout(host));
        assertEquals(2, session.consecutiveTimeouts(host));
        session.recordShotTaken(host, false);
        assertEquals(0, session.consecutiveTimeouts(host), "normal shot resets the count");
        assertEquals(45_000L, BilliardSession.SHOT_TIMEOUT_MS);
    }

    @Test
    void directSpecificationAndEightMeterGuards() {
        assertTrue(BilliardManager.canUseDirectSpecification(true, 0L, true));
        assertFalse(BilliardManager.canUseDirectSpecification(true, 1L, true), "wagered matches reject direct specs");
        assertFalse(BilliardManager.canUseDirectSpecification(false, 0L, true), "non-admin rejects direct specs");
        assertFalse(BilliardManager.canUseDirectSpecification(true, 0L, false), "two-player matches reject direct specs");
        assertTrue(BilliardManager.isWithinTableRange(true, 8.0, 0.0, 0.0));
        assertTrue(BilliardManager.isWithinTableRange(true, 0.0, 0.0, 0.0));
        assertFalse(BilliardManager.isWithinTableRange(true, 8.01, 0.0, 0.0));
        assertFalse(BilliardManager.isWithinTableRange(false, 0.0, 0.0, 0.0), "different world rejects");
        assertEquals(8.0, BilliardManager.TABLE_MAX_DISTANCE_METERS, 1e-9);
    }

    private abstract static class BaseStubLedger implements Ledger {
        final AtomicInteger releaseHoldCalls = new AtomicInteger();

        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(0L);
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            releaseHoldCalls.incrementAndGet();
            return CompletableFuture.completedFuture(Pay.good());
        }
    }

    private static Player stubPlayer(UUID id, String name) {
        return (Player) Proxy.newProxyInstance(
                BilliardRuntimeTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    case "toString" -> "StubPlayer[" + name + "]";
                    default -> null;
                });
    }

    private static Object installBukkitServer(Server server) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        Object previous = field.get(null);
        field.set(null, server);
        return previous;
    }

    private static void restoreBukkitServer(Object previous) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, previous);
    }

    private static Server stubServer(Map<UUID, Player> playersById) {
        return (Server) Proxy.newProxyInstance(
                BilliardRuntimeTest.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPlayer" -> args != null && args.length == 1 && args[0] instanceof UUID id
                            ? playersById.get(id)
                            : null;
                    case "isPrimaryThread" -> true;
                    case "toString" -> "StubServer";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                    default -> null;
                });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, BilliardSession> sessionsOf(BilliardManager manager) throws Exception {
        Field field = BilliardManager.class.getDeclaredField("sessionsByInstall");
        field.setAccessible(true);
        return (Map<String, BilliardSession>) field.get(manager);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, String> playerToInstallOf(BilliardManager manager) throws Exception {
        Field field = BilliardManager.class.getDeclaredField("playerToInstall");
        field.setAccessible(true);
        return (Map<UUID, String>) field.get(manager);
    }

    private static boolean awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10L);
        }
        return condition.getAsBoolean();
    }

    @Test
    void joinLobbyLockFailureReleasesChallengerAndRestoresHostSeat(@TempDir Path tmp) throws Exception {
        InstallationRecord rec = sampleTable(Facing.SOUTH);
        UUID hostId = UUID.randomUUID();
        UUID challengerId = UUID.randomUUID();
        Ledger nsfLedger = new BaseStubLedger() {
            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
        };
        try (LoungeDatabase db = new LoungeDatabase(tmp.resolve("billiard-join-nsf.db"), 0)) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(nsfLedger, db);
            BilliardManager manager = new BilliardManager(null, LoungeConfig.defaults(), db, escrow);
            LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
            manager.setParticipationRegistry(registry);

            Player hostPlayer = stubPlayer(hostId, "Alice");
            Player challengerPlayer = stubPlayer(challengerId, "Bob");
            Map<UUID, Player> players = new HashMap<>();
            players.put(hostId, hostPlayer);
            players.put(challengerId, challengerPlayer);

            BilliardSession session = BilliardSession.createLobby(
                    rec, hostId, "Alice", BilliardRules.Mode.EIGHT_BALL, 50_000L, new Random(7L));
            sessionsOf(manager).put(rec.id(), session);
            playerToInstallOf(manager).put(hostId, rec.id());
            registry.tryReserveLobbySeat(hostId, LoungeParticipationRegistry.GameKind.BILLIARDS,
                    rec.id(), System.currentTimeMillis());

            Object previousServer = installBukkitServer(stubServer(players));
            try {
                manager.joinLobby(rec.id(), challengerPlayer);
                assertTrue(awaitTrue(() -> registry.reservationOf(challengerId).isEmpty()
                                && !session.isLockingInProgress()),
                        "challenger reservation must be released after an NSF lock failure");
                assertFalse(manager.isPlayerInMatch(challengerId));
                var hostReservation = registry.reservationOf(hostId);
                assertTrue(hostReservation.isPresent(), "host keeps the lobby seat");
                assertEquals(LoungeParticipationRegistry.State.LOBBY_SEATED, hostReservation.get().state(),
                        "host reservation returns from LOCKING_HOLD to LOBBY_SEATED");
                assertEquals(State.LOBBY, session.state());
            } finally {
                restoreBukkitServer(previousServer);
            }
        }
    }

    @Test
    void joinLobbyExternalMatchRejectionReleasesChallengerAndRestoresHostSeat(@TempDir Path tmp) throws Exception {
        InstallationRecord rec = sampleTable(Facing.SOUTH);
        UUID hostId = UUID.randomUUID();
        UUID challengerId = UUID.randomUUID();
        AtomicBoolean external = new AtomicBoolean(false);
        AtomicInteger holdSeq = new AtomicInteger();
        BaseStubLedger ledger = new BaseStubLedger() {
            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                external.set(true);
                return CompletableFuture.completedFuture(Pay.good("h-" + holdSeq.incrementAndGet()));
            }
        };
        try (LoungeDatabase db = new LoungeDatabase(tmp.resolve("billiard-join-external.db"), 0)) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            BilliardManager manager = new BilliardManager(null, LoungeConfig.defaults(), db, escrow);
            LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
            manager.setParticipationRegistry(registry);
            manager.setExternalMatchCheck(id -> external.get() && id.equals(challengerId));

            Player hostPlayer = stubPlayer(hostId, "Alice");
            Player challengerPlayer = stubPlayer(challengerId, "Bob");
            Map<UUID, Player> players = new HashMap<>();
            players.put(hostId, hostPlayer);
            players.put(challengerId, challengerPlayer);

            BilliardSession session = BilliardSession.createLobby(
                    rec, hostId, "Alice", BilliardRules.Mode.EIGHT_BALL, 50_000L, new Random(7L));
            sessionsOf(manager).put(rec.id(), session);
            playerToInstallOf(manager).put(hostId, rec.id());
            registry.tryReserveLobbySeat(hostId, LoungeParticipationRegistry.GameKind.BILLIARDS,
                    rec.id(), System.currentTimeMillis());

            Object previousServer = installBukkitServer(stubServer(players));
            try {
                manager.joinLobby(rec.id(), challengerPlayer);
                assertTrue(awaitTrue(() -> registry.reservationOf(challengerId).isEmpty()
                                && !session.isLockingInProgress()),
                        "challenger reservation must be released after external-match rejection");
                assertTrue(awaitTrue(() -> ledger.releaseHoldCalls.get() > 0),
                        "escrow holds are released for the rejected match");
                var hostReservation = registry.reservationOf(hostId);
                assertTrue(hostReservation.isPresent(), "host keeps the lobby seat");
                assertEquals(LoungeParticipationRegistry.State.LOBBY_SEATED, hostReservation.get().state());
                assertEquals(State.LOBBY, session.state());
            } finally {
                restoreBukkitServer(previousServer);
            }
        }
    }
}
