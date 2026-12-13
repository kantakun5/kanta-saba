package dev.fugu.lounge.darts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.DartRules.Mode;
import dev.fugu.lounge.core.DartboardScoring;
import dev.fugu.lounge.core.DartboardScoring.HitResult;
import dev.fugu.lounge.core.DartboardScoring.ParabolicFlight;
import dev.fugu.lounge.core.DartboardScoring.ParabolicFlight.FlightSample;
import dev.fugu.lounge.core.DartboardScoring.Ring;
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
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DartRuntimeTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000301");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000302");

    @Test
    void rayPlaneBoardIntersectionWorksAcrossAllFourFacings() {
        BlockPos wall = new BlockPos(10, 65, -20);
        for (Facing facing : Facing.values()) {
            Vec3 targetWorld = LoungeGeometry.dartLocalToWorld(wall, facing, 0.25, -0.40);
            Vec3 eye = new Vec3(
                    targetWorld.x() + 2.4 * facing.modX() + 0.3 * facing.rightX(),
                    targetWorld.y() + 0.15,
                    targetWorld.z() + 2.4 * facing.modZ() + 0.3 * facing.rightZ());
            Vec3 dir = new Vec3(
                    targetWorld.x() - eye.x(),
                    targetWorld.y() - eye.y(),
                    targetWorld.z() - eye.z());

            Optional<Vec2> hit = DartboardVisuals.raycastBoardPlane(
                    wall, facing, eye, dir, DartboardVisuals.MAX_AIM_DISTANCE);
            assertTrue(hit.isPresent(), "Expected hit for facing " + facing);
            assertEquals(0.25, hit.get().u(), 1e-6, "u mismatch for " + facing);
            assertEquals(-0.40, hit.get().v(), 1e-6, "v mismatch for " + facing);

            // Ray pointing away from board should return empty
            Vec3 awayDir = new Vec3(-dir.x(), -dir.y(), -dir.z());
            assertTrue(DartboardVisuals.raycastBoardPlane(wall, facing, eye, awayDir, 6.5).isEmpty());

            // Ray beyond maxDistance should return empty
            assertTrue(DartboardVisuals.raycastBoardPlane(wall, facing, eye, dir, 1.0).isEmpty());
        }
    }

    @Test
    void cabinetAndChalkboardCoordinatesMatchWallAndFaceOffsets() {
        BlockPos wall = new BlockPos(0, 64, 0);
        for (Facing facing : Facing.values()) {
            Vec3 face = LoungeGeometry.dartBoardFaceCenter(wall, facing);
            Vec3 cab = DartboardVisuals.cabinetWorldPosition(wall, facing);
            // Cabinet back at z=8.0 sits 0.145m behind dartBoardFaceCenter (wallFront + 0.005m)
            assertEquals(face.x() - 0.145 * facing.modX(), cab.x(), 1e-6);
            assertEquals(face.y(), cab.y(), 1e-6);
            assertEquals(face.z() - 0.145 * facing.modZ(), cab.z(), 1e-6);

            Vec3 wallFront = LoungeGeometry.dartWallFaceCenter(wall, facing);
            Vec3 leftChalk = DartboardVisuals.chalkboardWorldPosition(wall, facing, false);
            Vec3 rightChalk = DartboardVisuals.chalkboardWorldPosition(wall, facing, true);
            assertEquals(wallFront.y() - 0.18, leftChalk.y(), 1e-6);
            assertEquals(wallFront.y() - 0.06, rightChalk.y(), 1e-6);
            assertEquals(wallFront.x() - 0.910 * facing.rightX() + 0.281 * facing.modX(), leftChalk.x(), 1e-6);
            assertEquals(wallFront.z() - 0.910 * facing.rightZ() + 0.281 * facing.modZ(), leftChalk.z(), 1e-6);
            assertEquals(wallFront.x() + 0.910 * facing.rightX() + 0.281 * facing.modX(), rightChalk.x(), 1e-6);
            assertEquals(wallFront.z() + 0.910 * facing.rightZ() + 0.281 * facing.modZ(), rightChalk.z(), 1e-6);

            assertEquals(facing.opposite().yawDegrees(), DartboardVisuals.itemDisplayBoardYaw(facing), 1e-6);
            assertEquals(facing.yawDegrees() - 22.5f, DartboardVisuals.chalkboardYaw(facing, false), 1e-6);
            assertEquals(facing.yawDegrees() + 22.5f, DartboardVisuals.chalkboardYaw(facing, true), 1e-6);
        }
        assertEquals(0.19f, DartboardVisuals.CHALK_SCALE, 1e-6);
    }

    @Test
    void celebrationRingPositionsStayOutsideDartboardAcrossAllFacings() {
        BlockPos wall = new BlockPos(5, 65, -12);
        for (Facing facing : Facing.values()) {
            Vec3 boardCenter = LoungeGeometry.dartBoardFaceCenter(wall, facing);
            List<Vec3> ring = DartboardVisuals.celebrationRingPositions(wall, facing, 12, 0.64);
            assertEquals(12, ring.size(), "expected 12 ring points for " + facing);
            for (Vec3 point : ring) {
                double dx = point.x() - boardCenter.x();
                double dy = point.y() - boardCenter.y();
                double dz = point.z() - boardCenter.z();
                double normalOffset = dx * facing.modX() + dz * facing.modZ();
                double planeRadius = Math.hypot(dx * facing.rightX() + dz * facing.rightZ(), dy);
                double dist3d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                assertEquals(0.06, normalOffset, 1e-6, "outward offset mismatch for " + facing);
                assertEquals(0.64, planeRadius, 1e-6, "ring radius mismatch for " + facing);
                assertTrue(dist3d > 0.55, "ring point too close to board center: " + dist3d);
            }
        }
        assertTrue(DartboardVisuals.celebrationRingPositions(wall, Facing.NORTH, 0, 0.64).isEmpty());
    }

    @Test
    void breathingSwayIsReducedWhenSneakingAndClamped() {
        assertEquals(0.11, DartboardVisuals.breathingAmplitude(false), 1e-6);
        assertEquals(0.04, DartboardVisuals.breathingAmplitude(true), 1e-6);

        double maxStandOffset = 0.0;
        double maxSneakOffset = 0.0;
        for (long tick = 0; tick < 200; tick++) {
            Vec2 stand = DartboardVisuals.applyBreathingSway(0.0, 0.0, tick, false);
            Vec2 sneak = DartboardVisuals.applyBreathingSway(0.0, 0.0, tick, true);
            maxStandOffset = Math.max(maxStandOffset, Math.hypot(stand.u(), stand.v()));
            maxSneakOffset = Math.max(maxSneakOffset, Math.hypot(sneak.u(), sneak.v()));
        }
        assertTrue(maxStandOffset > 0.09 && maxStandOffset <= 0.16, "stand sway=" + maxStandOffset);
        assertTrue(maxSneakOffset > 0.03 && maxSneakOffset <= 0.06, "sneak sway=" + maxSneakOffset);
        assertTrue(maxSneakOffset < maxStandOffset * 0.5);

        Vec2 clamped = DartboardVisuals.applyBreathingSway(2.0, -2.0, 10L, false);
        assertEquals(1.35, clamped.u(), 1e-6);
        assertEquals(-1.35, clamped.v(), 1e-6);
    }

    @Test
    void timingBarOscillatesSmoothlyAndAccuracyCurveRewardsCenterSweetSpot() {
        assertEquals(0.0, DartboardVisuals.timingCursorAtTick(0), 1e-6);
        assertEquals(1.0, DartboardVisuals.timingCursorAtTick(DartboardVisuals.TIMING_PERIOD_TICKS / 2), 1e-6);
        assertEquals(0.0, DartboardVisuals.timingCursorAtTick(DartboardVisuals.TIMING_PERIOD_TICKS), 1e-6);
        assertEquals(0.5, DartboardVisuals.timingCursorAtTick(DartboardVisuals.TIMING_PERIOD_TICKS / 4), 1e-6);

        // Sweet spot [0.42..0.58] gives tiny 0.015 scatter
        assertEquals(0.015, DartboardVisuals.timingScatterRadius(0.42), 1e-6);
        assertEquals(0.015, DartboardVisuals.timingScatterRadius(0.50), 1e-6);
        assertEquals(0.015, DartboardVisuals.timingScatterRadius(0.58), 1e-6);

        // Outer edges reach up to 0.18 scatter
        assertEquals(0.18, DartboardVisuals.timingScatterRadius(0.0), 1e-6);
        assertEquals(0.18, DartboardVisuals.timingScatterRadius(1.0), 1e-6);
        assertTrue(DartboardVisuals.timingScatterRadius(0.25) > DartboardVisuals.timingScatterRadius(0.45));
        assertTrue(DartboardVisuals.timingScatterRadius(0.10) > DartboardVisuals.timingScatterRadius(0.25));

        Vec2 zeroSpread = DartboardVisuals.applyTimingScatter(0.1, -0.2, 0.5, 0.0, 0.0);
        assertEquals(0.1, zeroSpread.u(), 1e-6);
        assertEquals(-0.2, zeroSpread.v(), 1e-6);

        String bar = DartboardVisuals.renderTimingBarPlain(0.5);
        assertTrue(bar.startsWith("[") && bar.endsWith("]"));
        assertTrue(bar.contains("|"));
    }

    @Test
    void chalkboardFormattingIncludes501CheckoutCricketMarksAndIdlePrompt() {
        String idleLeft = DartboardVisuals.formatIdleLeftText();
        assertTrue(idleLeft.contains("ダーツボード"));
        assertTrue(idleLeft.contains("右クリックで開始"));

        // 501 DO with remaining <= 170 (e.g. 501 - 180 - 180 = 141 -> T20 -> T19 -> D12)
        DartRules x01 = new DartRules(Mode.X01_501, List.of(P1, P2), true);
        HitResult t20 = new HitResult(Ring.TRIPLE, 20, 3, 60, "T20", "トリプル 20");
        x01.recordThrow(t20);
        x01.recordThrow(t20);
        x01.recordThrow(t20); // P1 = 321 (TON 80!)
        HitResult miss = DartboardScoring.score(2.0, 0.0);
        x01.recordThrow(miss);
        x01.recordThrow(miss);
        x01.recordThrow(miss);
        x01.recordThrow(t20);
        x01.recordThrow(t20);
        x01.recordThrow(t20); // P1 = 141
        x01.recordThrow(miss);
        x01.recordThrow(miss);
        x01.recordThrow(miss); // Back to P1 with remaining = 141

        String left501 = DartboardVisuals.formatLeftChalkboard(
                Mode.X01_501,
                true,
                50_000L,
                List.of("Alice", "Bob"),
                new int[] {x01.score(0), x01.score(1)},
                x01.activePlayerIndex(),
                false,
                2,
                false,
                false,
                null,
                Set.of());
        assertTrue(left501.contains("501 DO"));
        assertTrue(left501.contains("▶ Alice: 141"));
        assertTrue(left501.contains("Bob: 501"));
        assertTrue(left501.contains("500C"));

        String right501 = DartboardVisuals.formatRightChalkboard(x01, t20, "TON 80!");
        assertTrue(right501.contains("OUT: "));
        assertTrue(right501.contains("T20 -> T19 -> D12"));
        assertTrue(right501.contains("🔥 TON 80!!"));

        // Cricket marks table (· / ✕ / ⊗ / ◉)
        assertEquals("·", DartboardVisuals.formatCricketMarkSymbol(0));
        assertEquals("✕", DartboardVisuals.formatCricketMarkSymbol(1));
        assertEquals("⊗", DartboardVisuals.formatCricketMarkSymbol(2));
        assertEquals("◉", DartboardVisuals.formatCricketMarkSymbol(3));

        DartRules cricket = new DartRules(Mode.CRICKET, List.of(P1, P2), false);
        cricket.recordThrow(t20); // 20 -> 3 marks (◉)
        cricket.recordThrow(new HitResult(Ring.DOUBLE, 19, 2, 38, "D19", "")); // 19 -> 2 marks (⊗)
        cricket.recordThrow(new HitResult(Ring.OUTER_SINGLE, 18, 1, 18, "S18", "")); // 18 -> 1 mark (✕)
        String rightCricket = DartboardVisuals.formatRightChalkboard(cricket, null, "");
        assertTrue(rightCricket.contains("20:◉ ·"));
        assertTrue(rightCricket.contains("19:⊗ ·"));
        assertTrue(rightCricket.contains("18:✕ ·"));
        assertTrue(rightCricket.contains("B :· ·"));
    }

    @Test
    void dartColorsAndWobbleCurveAreDeterministic() {
        assertEquals("dart_arrow_red", DartboardVisuals.dartModelIdForPlayer(0));
        assertEquals("dart_arrow_blue", DartboardVisuals.dartModelIdForPlayer(1));
        assertEquals("dart_arrow_gold", DartboardVisuals.dartModelIdForPlayer(2));
        assertEquals("dart_arrow_emerald", DartboardVisuals.dartModelIdForPlayer(3));
        assertEquals("dart_arrow_red", DartboardVisuals.dartModelIdForPlayer(4));

        assertEquals(6.0, DartboardVisuals.wobbleDegreesAtTick(0), 1e-6);
        assertEquals(-3.0, DartboardVisuals.wobbleDegreesAtTick(1), 1e-6);
        assertEquals(1.0, DartboardVisuals.wobbleDegreesAtTick(2), 1e-6);
        assertEquals(0.0, DartboardVisuals.wobbleDegreesAtTick(3), 1e-6);
        assertFalse(DartboardVisuals.formatCallout("BUST!", null).isEmpty());
        assertEquals("💥 BUST!", DartboardVisuals.formatCallout("BUST!", null));
        assertEquals(
                "🎯 BULLSEYE!",
                DartboardVisuals.formatCallout("", new HitResult(Ring.INNER_BULL, 25, 2, 50, "DBULL", "")));
    }

    @Test
    void flightYawPitchAlignmentMatchesFacingAcrossAllFourDirections() {
        BlockPos wall = new BlockPos(0, 64, 0);
        for (Facing facing : Facing.values()) {
            Vec3 end = LoungeGeometry.dartLocalToWorld(wall, facing, 0.0, 0.0);
            Vec3 start = new Vec3(
                    end.x() + 2.4 * facing.modX(),
                    end.y() + 0.10,
                    end.z() + 2.4 * facing.modZ());
            List<FlightSample> samples = ParabolicFlight.computeDefault(start, end);
            assertEquals(8, samples.size());
            float expectedYaw = facing.opposite().yawDegrees();
            for (FlightSample sample : samples) {
                double diff = Math.abs(wrapAngle180(sample.yawDegrees() - expectedYaw));
                assertTrue(diff < 1e-3, "yaw mismatch for " + facing + ": " + sample.yawDegrees());
            }
            assertTrue(samples.get(0).pitchDegrees() < 0f, "early flight pitches upward (<0)");
            assertTrue(samples.get(samples.size() - 1).pitchDegrees() > 0f, "late flight pitches downward (>0)");
        }
    }

    @Test
    void clickDebounceAndPreThrowCancelRulesWork() {
        assertTrue(DartManager.isClickDebounced(10L, 10L));
        assertFalse(DartManager.isClickDebounced(11L, 10L));
        assertFalse(DartManager.isClickDebounced(0L, null));

        assertTrue(DartManager.canCancelWithoutForfeit(false, DartSession.State.AIMING, 0));
        assertTrue(DartManager.canCancelWithoutForfeit(false, DartSession.State.TIMING, 0));
        assertFalse(DartManager.canCancelWithoutForfeit(true, DartSession.State.AIMING, 0));
        assertFalse(DartManager.canCancelWithoutForfeit(false, DartSession.State.AIMING, 1));
        assertFalse(DartManager.canCancelWithoutForfeit(false, DartSession.State.FLIGHT, 0));
        assertFalse(DartManager.canCancelWithoutForfeit(false, DartSession.State.LOBBY, 0));
        assertFalse(DartManager.canCancelWithoutForfeit(false, DartSession.State.FINISHED, 0));
    }

    @Test
    void throwTimeoutBoundaryConsecutiveCountAndReset() {
        dev.fugu.lounge.db.LoungeDatabase.InstallationRecord rec =
                new dev.fugu.lounge.db.LoungeDatabase.InstallationRecord(
                        "dart-1", dev.fugu.lounge.core.LoungeType.DARTS, UUID.randomUUID(), "world",
                        0, 64, 0, Facing.SOUTH, dev.fugu.lounge.core.FeltTheme.GREEN, true, 1000L, 1000L);
        DartSession session = new DartSession(
                UUID.randomUUID(), rec, Mode.X01_501, false, 2, 0L, P1, "Alice", DartSession.State.LOBBY);
        session.addLobbyPlayer(P2, "Bob");
        session.initRules();
        assertFalse(session.isTurnTimedOut(1_000_000L), "clock unset -> never timed out");
        session.resetTurnClock(2_000L);
        assertFalse(session.isTurnTimedOut(2_000L + 29_999L));
        assertTrue(session.isTurnTimedOut(2_000L + 30_000L), "30s per throw boundary");
        assertEquals(1, session.registerTimeout(P1));
        assertEquals(2, session.registerTimeout(P1));
        session.resetConsecutiveTimeouts(P1);
        assertEquals(0, session.consecutiveTimeouts(P1), "normal throw resets the count");
        assertEquals(30_000L, DartSession.THROW_TIMEOUT_MS);
    }

    @Test
    void directSpecificationAndEightMeterGuards() {
        assertTrue(DartManager.canUseDirectSpecification(true, 0L, true));
        assertFalse(DartManager.canUseDirectSpecification(true, 100L, true));
        assertFalse(DartManager.canUseDirectSpecification(false, 0L, true));
        assertFalse(DartManager.canUseDirectSpecification(true, 0L, false));
        assertTrue(DartManager.isWithinTableRange(true, 0.0, 8.0, 0.0));
        assertFalse(DartManager.isWithinTableRange(true, 0.0, 8.01, 0.0));
        assertFalse(DartManager.isWithinTableRange(false, 0.0, 0.0, 0.0));
        assertEquals(8.0, DartManager.TABLE_MAX_DISTANCE_METERS, 1e-9);
    }

    private static Ledger stubLedger() {
        return new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return CompletableFuture.completedFuture(1_000_000L);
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
                return CompletableFuture.completedFuture(Pay.good("h-" + opId + ":" + step));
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
    }

    private static final class TestPlugin extends JavaPlugin {
        @Override
        public org.bukkit.configuration.file.FileConfiguration getConfig() {
            return null;
        }

        @Override
        public java.util.logging.Logger getLogger() {
            return java.util.logging.Logger.getLogger("DartRuntimeTest");
        }
    }

    private static DartManager newManager(LoungeDatabase db) throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
        JavaPlugin plugin = (JavaPlugin) allocate.invoke(unsafe, TestPlugin.class);
        Field enabled = JavaPlugin.class.getDeclaredField("isEnabled");
        enabled.setAccessible(true);
        enabled.setBoolean(plugin, true);
        return new DartManager(plugin, LoungeConfig.defaults(), db, new WagerEscrowCoordinator(stubLedger(), db));
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }

    private static World stubWorld(String name) {
        return (World) Proxy.newProxyInstance(
                DartRuntimeTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> {
                    Object result = switch (method.getName()) {
                        case "getName" -> name;
                        case "isChunkLoaded" -> false;
                        case "equals" -> args != null && args.length == 1 && proxy == args[0];
                        case "hashCode" -> name.hashCode();
                        case "toString" -> "StubWorld[" + name + "]";
                        default -> null;
                    };
                    return result != null ? result : defaultValue(method.getReturnType());
                });
    }

    private static Player stubPlayer(UUID id, String name, World world, Location location) {
        return (Player) Proxy.newProxyInstance(
                DartRuntimeTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    Object result = switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> name;
                        case "isOnline" -> true;
                        case "getWorld" -> world;
                        case "getLocation", "getEyeLocation" -> location;
                        case "equals" -> args != null && args.length == 1 && proxy == args[0];
                        case "hashCode" -> id.hashCode();
                        case "toString" -> "StubPlayer[" + name + "]";
                        default -> null;
                    };
                    return result != null ? result : defaultValue(method.getReturnType());
                });
    }

    private static Server stubServer(World world, Map<UUID, Player> playersById) {
        return (Server) Proxy.newProxyInstance(
                DartRuntimeTest.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, args) -> {
                    Object result = switch (method.getName()) {
                        case "getWorld" -> world;
                        case "getPlayer" -> args != null && args.length == 1 && args[0] instanceof UUID id
                                ? playersById.get(id)
                                : null;
                        case "isPrimaryThread" -> true;
                        case "toString" -> "StubServer";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> args != null && args.length == 1 && proxy == args[0];
                        default -> null;
                    };
                    return result != null ? result : defaultValue(method.getReturnType());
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

    @SuppressWarnings("unchecked")
    private static Map<String, DartSession> sessionsOf(DartManager manager) throws Exception {
        Field field = DartManager.class.getDeclaredField("sessionsByInstall");
        field.setAccessible(true);
        return (Map<String, DartSession>) field.get(manager);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, String> installByPlayerOf(DartManager manager) throws Exception {
        Field field = DartManager.class.getDeclaredField("installByPlayer");
        field.setAccessible(true);
        return (Map<UUID, String>) field.get(manager);
    }

    private static InstallationRecord dartTable() {
        return new InstallationRecord(
                "dart-1", LoungeType.DARTS, UUID.randomUUID(), "world",
                10, 64, 20, Facing.SOUTH, dev.fugu.lounge.core.FeltTheme.GREEN, true, 1000L, 1000L);
    }

    @Test
    void throwFromCommandWithoutArgsUsesTimingFlowAndRejectsPartialSpecs(@TempDir Path tmp) throws Exception {
        InstallationRecord rec = dartTable();
        try (LoungeDatabase db = new LoungeDatabase(tmp.resolve("dart-throw.db"), 0)) {
            DartManager manager = newManager(db);
            World world = stubWorld("world");
            Vec3 center = LoungeGeometry.dartBoardFaceCenter(rec.origin(), rec.facing());
            Location loc = new Location(world, center.x() + 2.0, center.y() + 0.2, center.z() + 0.5);
            Player alice = stubPlayer(P1, "Alice", world, loc);
            Player bob = stubPlayer(P2, "Bob", world, loc);
            Map<UUID, Player> players = new HashMap<>();
            players.put(P1, alice);
            players.put(P2, bob);

            DartSession session = new DartSession(
                    UUID.randomUUID(), rec, Mode.X01_501, false, 2, 0L, P1, "Alice", DartSession.State.LOBBY);
            session.addLobbyPlayer(P2, "Bob");
            session.initRules();
            session.setAim(0.10, -0.20);
            sessionsOf(manager).put(rec.id(), session);
            installByPlayerOf(manager).put(P1, rec.id());
            installByPlayerOf(manager).put(P2, rec.id());

            Object previousServer = installBukkitServer(stubServer(world, players));
            try {
                assertFalse(manager.throwFromCommand(alice, 0.10, null), "U-only spec must be rejected");
                assertFalse(manager.throwFromCommand(alice, null, -0.20), "V-only spec must be rejected");
                assertEquals(DartSession.State.AIMING, session.state());
                assertFalse(manager.throwFromCommand(alice, 0.0, 0.0),
                        "direct spec by a non-admin in a multiplayer session must be rejected");
                assertEquals(DartSession.State.AIMING, session.state());

                assertTrue(manager.throwFromCommand(alice, null, null));
                assertEquals(DartSession.State.TIMING, session.state(),
                        "no-argument command must enter the timing bar, not launch directly");
                assertEquals(0.10, session.lockedAimU(), 1e-9);
                assertEquals(-0.20, session.lockedAimV(), 1e-9);

                Vec2 edgeImpact = DartManager.timingImpact(session, 0.0, 1.0);
                assertEquals(0.28, edgeImpact.u(), 1e-9, "cursor 0 scatter radius is 0.18");
                assertEquals(-0.20, edgeImpact.v(), 1e-9);
                for (int i = 0; i < 8; i++) {
                    session.incrementTimingTicks();
                }
                Vec2 sweetImpact = DartManager.timingImpact(session, 0.0, 1.0);
                assertEquals(0.115, sweetImpact.u(), 1e-9, "sweet-spot scatter radius is 0.015");
                assertEquals(-0.20, sweetImpact.v(), 1e-9);

                assertTrue(manager.throwFromCommand(alice, null, null));
                assertEquals(DartSession.State.FLIGHT, session.state());
                double dist = Math.hypot(
                        session.flightImpactU() - session.lockedAimU(),
                        session.flightImpactV() - session.lockedAimV());
                assertTrue(dist > 0.0, "launched impact must pass through timing scatter");
                assertTrue(dist <= 0.015 + 1e-9, "sweet-spot impact stays within the scatter radius");
            } finally {
                restoreBukkitServer(previousServer);
            }
        }
    }

    @Test
    void nonHostLobbyLeaveAndDespawnReleaseRegistryReservations(@TempDir Path tmp) throws Exception {
        InstallationRecord rec = dartTable();
        try (LoungeDatabase db = new LoungeDatabase(tmp.resolve("dart-leak.db"), 0)) {
            DartManager manager = newManager(db);
            LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
            manager.setParticipationRegistry(registry);

            World world = stubWorld("world");
            Location loc = new Location(world, 12.0, 65.0, 20.0);
            Player alice = stubPlayer(P1, "Alice", world, loc);
            Player bob = stubPlayer(P2, "Bob", world, loc);
            Map<UUID, Player> players = new HashMap<>();
            players.put(P1, alice);
            players.put(P2, bob);

            DartSession session = new DartSession(
                    UUID.randomUUID(), rec, Mode.X01_501, false, 4, 0L, P1, "Alice", DartSession.State.LOBBY);
            session.addLobbyPlayer(P2, "Bob");
            sessionsOf(manager).put(rec.id(), session);
            installByPlayerOf(manager).put(P1, rec.id());
            installByPlayerOf(manager).put(P2, rec.id());
            long now = System.currentTimeMillis();
            registry.tryReserveLobbySeat(P1, LoungeParticipationRegistry.GameKind.DARTS, rec.id(), now);
            registry.tryReserveLobbySeat(P2, LoungeParticipationRegistry.GameKind.DARTS, rec.id(), now);

            Object previousServer = installBukkitServer(stubServer(world, players));
            try {
                manager.leaveOrForfeit(bob, false);
                assertTrue(registry.reservationOf(P2).isEmpty(),
                        "non-host lobby leave must release the participation reservation");
                assertFalse(manager.isPlayerInMatch(P2));
                assertFalse(session.playerUuids().contains(P2));
                assertTrue(registry.reservationOf(P1).isPresent(), "host keeps the lobby seat");

                manager.despawnVisuals(rec.id());
                assertTrue(registry.reservationOf(P1).isEmpty(),
                        "despawnVisuals must release the remaining lobby reservations");
                assertFalse(manager.hasActiveMatch(rec.id()));
            } finally {
                restoreBukkitServer(previousServer);
            }
        }
    }

    @Test
    void forfeitInThreePlayerMatchResetsNextPlayerTurnClock(@TempDir Path tmp) throws Exception {
        InstallationRecord rec = dartTable();
        UUID p3 = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tmp.resolve("dart-clock.db"), 0)) {
            DartManager manager = newManager(db);
            World world = stubWorld("world");
            Location loc = new Location(world, 12.0, 65.0, 20.0);
            Player alice = stubPlayer(P1, "Alice", world, loc);
            Player bob = stubPlayer(P2, "Bob", world, loc);
            Player carol = stubPlayer(p3, "Carol", world, loc);
            Map<UUID, Player> players = new HashMap<>();
            players.put(P1, alice);
            players.put(P2, bob);
            players.put(p3, carol);

            DartSession session = new DartSession(
                    UUID.randomUUID(), rec, Mode.X01_501, false, 3, 0L, P1, "Alice", DartSession.State.LOBBY);
            session.addLobbyPlayer(P2, "Bob");
            session.addLobbyPlayer(p3, "Carol");
            session.initRules();
            session.resetTurnClock(1_000L);
            sessionsOf(manager).put(rec.id(), session);
            installByPlayerOf(manager).put(P1, rec.id());
            installByPlayerOf(manager).put(P2, rec.id());
            installByPlayerOf(manager).put(p3, rec.id());

            Object previousServer = installBukkitServer(stubServer(world, players));
            try {
                manager.leaveOrForfeit(alice, true);
                assertEquals(DartSession.State.AIMING, session.state());
                assertEquals(P2, session.activePlayerUuid());
                assertTrue(session.turnStartedMs() > 1_000L,
                        "the next player's 30s clock must restart after a forfeit");
                assertFalse(session.isTurnTimedOut(System.currentTimeMillis() + 29_000L));
            } finally {
                restoreBukkitServer(previousServer);
            }
        }
    }

    private static double wrapAngle180(double deg) {
        double res = deg % 360.0;
        if (res > 180.0) {
            res -= 360.0;
        }
        if (res <= -180.0) {
            res += 360.0;
        }
        return res;
    }
}
