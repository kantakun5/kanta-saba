package dev.fugu.lounge.darts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.DartRules.Mode;
import dev.fugu.lounge.core.DartboardScoring;
import dev.fugu.lounge.core.DartboardScoring.HitResult;
import dev.fugu.lounge.core.DartboardScoring.ParabolicFlight;
import dev.fugu.lounge.core.DartboardScoring.ParabolicFlight.FlightSample;
import dev.fugu.lounge.core.DartboardScoring.Ring;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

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
