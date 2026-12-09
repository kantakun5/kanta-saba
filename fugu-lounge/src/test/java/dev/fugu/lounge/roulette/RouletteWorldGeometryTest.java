package dev.fugu.lounge.roulette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.roulette.RouletteWorldGeometry.AimResult;
import dev.fugu.lounge.roulette.RouletteWorldGeometry.HitZone;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RouletteWorldGeometryTest {

    @Test
    void all157SpotsRoundtripExactlyFromLocalPosToUvAndBack() {
        assertEquals(RouletteBetSpot.TOTAL_SPOTS, RouletteBetSpot.ALL_SPOTS.size());

        for (RouletteBetSpot spot : RouletteBetSpot.ALL_SPOTS) {
            Vec3 local = RouletteWorldGeometry.spotLocalPos(spot.id());
            assertEquals(0.0, local.y(), 1e-9, "Spot Y must lie on felt plane: " + spot.id());
            assertTrue(
                    local.x() >= RouletteWorldGeometry.FELT_MIN_X && local.x() <= RouletteWorldGeometry.FELT_MAX_X,
                    "Spot localX out of felt bounds: " + spot.id() + " -> " + local.x());
            assertTrue(
                    local.z() >= RouletteWorldGeometry.FELT_MIN_Z && local.z() <= RouletteWorldGeometry.FELT_MAX_Z,
                    "Spot localZ out of felt bounds: " + spot.id() + " -> " + local.z());

            double u = RouletteWorldGeometry.localXToU(local.x());
            double v = RouletteWorldGeometry.localZToV(local.z());
            Optional<RouletteBetSpot> resolved = RouletteWorldGeometry.resolveSpotAtUv(u, v);
            assertTrue(resolved.isPresent(), "Expected spot at UV (" + u + ", " + v + ") for " + spot.id());
            assertEquals(
                    spot.id(),
                    resolved.get().id(),
                    "Roundtrip mismatch for " + spot.id() + " at UV (" + u + ", " + v + ")");
        }

        // Verify all 37 straight spots match RouletteTableVisuals.feltLocalPosForNumber
        for (int n = 0; n <= 36; n++) {
            Vec3 fromVisuals = RouletteTableVisuals.feltLocalPosForNumber(n);
            Vec3 fromGeometry = RouletteWorldGeometry.spotLocalPos("S_" + n);
            assertEquals(fromVisuals.x(), fromGeometry.x(), 1e-9, "Straight X mismatch for " + n);
            assertEquals(fromVisuals.y(), fromGeometry.y(), 1e-9, "Straight Y mismatch for " + n);
            assertEquals(fromVisuals.z(), fromGeometry.z(), 1e-9, "Straight Z mismatch for " + n);
        }

        // Unknown / null / blank IDs fall back to legacy chip stack position
        for (String unknown : new String[] {null, "", "   ", "UNKNOWN_SPOT"}) {
            Vec3 fb = RouletteWorldGeometry.spotLocalPos(unknown);
            assertEquals(RouletteTableVisuals.CHIPS_LOCAL_X, fb.x(), 1e-9);
            assertEquals(0.0, fb.y(), 1e-9);
            assertEquals(RouletteTableVisuals.CHIPS_LOCAL_Z, fb.z(), 1e-9);
        }
    }

    @Test
    void raycastTableClassifiesAllZonesAcrossAllFourFacings() {
        for (Facing facing : Facing.values()) {
            InstallationRecord record = sampleRecord(facing);

            // 1. WHEEL center hit
            AimResult wheelAim = raycastAtLocalTarget(record, -0.90, 0.0, 1.2, 1.0);
            assertEquals(HitZone.WHEEL, wheelAim.zone(), "WHEEL failed for " + facing);
            assertNull(wheelAim.spot());
            assertEquals(-0.90, wheelAim.localX(), 1e-6);
            assertEquals(0.0, wheelAim.localZ(), 1e-6);
            assertTrue(wheelAim.distanceMeters() > 0.1 && wheelAim.distanceMeters() <= 5.0);

            // 2. CHIP_RACK hit
            AimResult rackAim = raycastAtLocalTarget(record, 0.55, -0.58, 1.0, 1.2);
            assertEquals(HitZone.CHIP_RACK, rackAim.zone(), "CHIP_RACK failed for " + facing);
            assertNull(rackAim.spot());
            assertEquals(0.55, rackAim.localX(), 1e-6);
            assertEquals(-0.58, rackAim.localZ(), 1e-6);

            // 3. FELT hits (straight, split, corner, zero trio, six-line, column, dozen, outside)
            String[] sampleSpots = {
                "S_0", "S_17", "H_0_2", "H_14_17", "H_16_17",
                "ST_0_2_3", "ST_1_2_3", "C_0_1_2_3", "C_1_2_4_5",
                "L_1_6", "COL_2", "DOZ_3", "RED"
            };
            for (String spotId : sampleSpots) {
                Vec3 spotLocal = RouletteWorldGeometry.spotLocalPos(spotId);
                AimResult feltAim = raycastAtLocalTarget(record, spotLocal.x(), spotLocal.z(), 1.1, 0.9);
                assertEquals(HitZone.FELT, feltAim.zone(), "FELT failed for " + facing + " " + spotId);
                assertNotNull(feltAim.spot(), "Expected spot for " + facing + " " + spotId);
                assertEquals(spotId, feltAim.spot().id(), "Spot mismatch for " + facing);

                Vec3 highlight = RouletteWorldGeometry.zoneHighlightLocalPos(feltAim);
                assertEquals(spotLocal.x(), highlight.x(), 1e-9);
                assertEquals(0.0, highlight.y(), 1e-9);
                assertEquals(spotLocal.z(), highlight.z(), 1e-9);
            }

            // 4. NONE: beyond 5.0m reach
            AimResult tooFar = raycastAtLocalTarget(record, 0.50, 0.0, 4.5, 4.5);
            assertEquals(HitZone.NONE, tooFar.zone(), "Too-far ray must return NONE for " + facing);
            assertNull(tooFar.spot());

            // 5. NONE: upward look direction
            Vec3 eyeWorld = LoungeGeometry.rouletteLocalToWorld(record.origin(), facing, 0.50, 1.0, 1.0);
            AimResult upward = RouletteWorldGeometry.raycastTable(record, eyeWorld, new Vec3(0.0, 0.5, -0.5));
            assertEquals(HitZone.NONE, upward.zone(), "Upward ray must return NONE for " + facing);
            assertNull(upward.spot());

            // 6. NONE: hits table plane outside all zones
            AimResult offTable = raycastAtLocalTarget(record, 2.50, 0.0, 1.0, 0.8);
            assertEquals(HitZone.NONE, offTable.zone(), "Off-table ray must return NONE for " + facing);
            assertNull(offTable.spot());
        }
    }

    @Test
    void zoneHighlightLocalPosUsesAimPointWhenNoSpot() {
        AimResult wheel = new AimResult(HitZone.WHEEL, -0.85, 0.12, null, 1.8);
        Vec3 wheelHi = RouletteWorldGeometry.zoneHighlightLocalPos(wheel);
        assertEquals(-0.85, wheelHi.x(), 1e-9);
        assertEquals(0.0, wheelHi.y(), 1e-9);
        assertEquals(0.12, wheelHi.z(), 1e-9);

        AimResult feltMargin = new AimResult(HitZone.FELT, 0.01, -0.37, null, 1.5);
        Vec3 marginHi = RouletteWorldGeometry.zoneHighlightLocalPos(feltMargin);
        assertEquals(0.01, marginHi.x(), 1e-9);
        assertEquals(0.0, marginHi.y(), 1e-9);
        assertEquals(-0.37, marginHi.z(), 1e-9);
    }

    private static InstallationRecord sampleRecord(Facing facing) {
        return new InstallationRecord(
                "roulette-" + facing.name(),
                LoungeType.ROULETTE_TABLE,
                UUID.randomUUID(),
                "world",
                12,
                64,
                -18,
                facing,
                FeltTheme.GREEN,
                true,
                1_700_000_000_000L,
                1_700_000_000_000L);
    }

    private static AimResult raycastAtLocalTarget(
            InstallationRecord record, double targetLx, double targetLz, double eyeHeightAboveFelt, double backZ) {
        Vec3 targetWorld = LoungeGeometry.rouletteLocalToWorld(
                record.origin(), record.facing(), targetLx, 0.0, targetLz);
        Vec3 eyeWorld = LoungeGeometry.rouletteLocalToWorld(
                record.origin(), record.facing(), targetLx, eyeHeightAboveFelt, targetLz + backZ);
        Vec3 dirWorld = new Vec3(
                targetWorld.x() - eyeWorld.x(),
                targetWorld.y() - eyeWorld.y(),
                targetWorld.z() - eyeWorld.z());
        return RouletteWorldGeometry.raycastTable(record, eyeWorld, dirWorld);
    }
}
