package dev.fugu.lounge.blackjack;

import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import java.util.List;
import java.util.Objects;

/**
 * Pure-Java 3x2 world geometry and surface raycaster for Fugu Lounge 3D Blackjack tables.
 * Uses {@link LoungeGeometry}'s 3x2 right-handed local frame ({@code x in [-1.5, +1.5]},
 * {@code z in [-1.0, +1.0]}, {@code TABLE_SURFACE_Y = 0.88}).
 */
public final class BlackjackWorldGeometry {
    public static final double TABLE_SURFACE_Y = LoungeGeometry.BILLIARD_SURFACE_HEIGHT; // 0.88
    public static final double TABLE_HALF_WIDTH = 1.5;
    public static final double TABLE_HALF_DEPTH = 1.0;

    // Dealer-side interactive fixtures (local X, local Z)
    public static final Vec2 SHOE_LOCAL_XZ = new Vec2(-1.05, -0.58);
    public static final Vec2 CHIP_TRAY_LOCAL_XZ = new Vec2(1.05, -0.58);
    public static final double DEALER_CARDS_LOCAL_Z = -0.45;
    public static final double DEALER_AREA_MIN_X = -0.55;
    public static final double DEALER_AREA_MAX_X = 0.55;
    public static final double DEALER_AREA_MIN_Z = -0.75;
    public static final double DEALER_AREA_MAX_Z = -0.15;

    // Raycast hit radii (meters on table surface)
    public static final double SHOE_HIT_RADIUS = 0.26;
    public static final double CHIP_TRAY_HIT_RADIUS = 0.26;
    public static final double SEAT_HIT_RADIUS = 0.24;

    // Semi-circular 5-seat betting circle centers (local X, local Z)
    public static final List<Vec2> SEAT_LOCAL_XZ = List.of(
            new Vec2(-1.02, 0.18), // Seat 0 (far left)
            new Vec2(-0.54, 0.52), // Seat 1 (mid left)
            new Vec2(0.00, 0.62),  // Seat 2 (center)
            new Vec2(0.54, 0.52),  // Seat 3 (mid right)
            new Vec2(1.02, 0.18)); // Seat 4 (far right)

    // Card and chip placement offsets (meters relative to felt surface y = 0)
    public static final double SEAT_CARD_DELTA_Z = -0.24;
    public static final double SPLIT_HAND_OFFSET_X = 0.14;
    public static final double PLAYER_CARD_FAN_STEP_X = 0.045;
    public static final double PLAYER_CARD_FAN_STEP_Z = -0.025;
    public static final double DEALER_CARD_SPACING_X = 0.16;
    public static final double CARD_BASE_LIFT_Y = 0.006;
    public static final double CARD_STACK_LIFT_Y = 0.003;
    public static final double CHIP_BASE_LIFT_Y = 0.004;
    public static final double INSURANCE_CHIP_DELTA_Z = -0.12;
    public static final double SHOE_LAUNCH_LIFT_Y = 0.06;

    private static final double EPSILON = 1e-9;

    private BlackjackWorldGeometry() {}

    public enum HitZoneType {
        SEAT,
        SHOE,
        CHIP_TRAY,
        DEALER_AREA,
        TABLE_RIM,
        NONE
    }

    public record HitZone(
            HitZoneType type,
            int seatIndex,
            double localX,
            double localZ,
            double distance) {
        public static HitZone none() {
            return new HitZone(HitZoneType.NONE, -1, 0.0, 0.0, Double.POSITIVE_INFINITY);
        }

        public boolean isHit() {
            return type != HitZoneType.NONE;
        }
    }

    // ---- 3x2 Footprint & Coordinate Transform Delegates ----

    public static List<BlockPos> footprint(BlockPos origin, Facing facing) {
        return LoungeGeometry.billiardFootprint(origin, facing);
    }

    public static List<BlockPos> supportFloor(BlockPos origin, Facing facing) {
        return LoungeGeometry.billiardSupportFloor(origin, facing);
    }

    public static List<BlockPos> bodyAir(BlockPos origin, Facing facing) {
        return LoungeGeometry.billiardBodyAir(origin, facing);
    }

    public static List<BlockPos> clearanceBlocks(BlockPos origin, Facing facing) {
        return LoungeGeometry.billiardClearanceBlocks(origin, facing);
    }

    public static Vec3 tableCenter(BlockPos origin, Facing facing) {
        return LoungeGeometry.billiardTableCenter(origin, facing);
    }

    public static Vec3 localToWorld(
            BlockPos origin, Facing facing, double localX, double localY, double localZ) {
        return LoungeGeometry.billiardLocalToWorld(origin, facing, localX, localY, localZ);
    }

    public static Vec3 worldToLocal(BlockPos origin, Facing facing, Vec3 worldPos) {
        return LoungeGeometry.billiardWorldToLocal(origin, facing, worldPos);
    }

    // ---- Raycasting ----

    /**
     * Intersects a player view ray ({@code eyePos + t * normalize(lookDir)}) with the table felt
     * plane ({@code y = origin.y + TABLE_SURFACE_Y}) and classifies the hit zone.
     */
    public static HitZone raycastTableSurface(
            BlockPos origin,
            Facing facing,
            Vec3 eyePos,
            Vec3 lookDir,
            double maxDistance) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        Objects.requireNonNull(eyePos, "eyePos");
        Objects.requireNonNull(lookDir, "lookDir");
        if (maxDistance <= 0.0) {
            return HitZone.none();
        }

        double lenSq =
                lookDir.x() * lookDir.x()
                        + lookDir.y() * lookDir.y()
                        + lookDir.z() * lookDir.z();
        if (lenSq < EPSILON) {
            return HitZone.none();
        }
        double invLen = 1.0 / Math.sqrt(lenSq);
        double dx = lookDir.x() * invLen;
        double dy = lookDir.y() * invLen;
        double dz = lookDir.z() * invLen;

        if (Math.abs(dy) < EPSILON) {
            return HitZone.none();
        }

        double surfaceY = origin.y() + TABLE_SURFACE_Y;
        double t = (surfaceY - eyePos.y()) / dy;
        if (t < 0.0 || t > maxDistance) {
            return HitZone.none();
        }

        Vec3 hitWorld = new Vec3(eyePos.x() + dx * t, surfaceY, eyePos.z() + dz * t);
        Vec3 local = worldToLocal(origin, facing, hitWorld);
        return classifyLocalPoint(local.x(), local.z(), t);
    }

    /** Classifies a table-local {@code (localX, localZ)} point on the felt plane into a {@link HitZone}. */
    public static HitZone classifyLocalPoint(double localX, double localZ, double distance) {
        if (Math.abs(localX) > TABLE_HALF_WIDTH || Math.abs(localZ) > TABLE_HALF_DEPTH) {
            return HitZone.none();
        }

        if (Math.hypot(localX - SHOE_LOCAL_XZ.u(), localZ - SHOE_LOCAL_XZ.v()) <= SHOE_HIT_RADIUS) {
            return new HitZone(HitZoneType.SHOE, -1, localX, localZ, distance);
        }

        if (Math.hypot(localX - CHIP_TRAY_LOCAL_XZ.u(), localZ - CHIP_TRAY_LOCAL_XZ.v())
                <= CHIP_TRAY_HIT_RADIUS) {
            return new HitZone(HitZoneType.CHIP_TRAY, -1, localX, localZ, distance);
        }

        int bestSeat = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int i = 0; i < SEAT_LOCAL_XZ.size(); i++) {
            Vec2 seat = SEAT_LOCAL_XZ.get(i);
            double d = Math.hypot(localX - seat.u(), localZ - seat.v());
            if (d <= SEAT_HIT_RADIUS && d < bestDist) {
                bestDist = d;
                bestSeat = i;
            }
        }
        if (bestSeat >= 0) {
            return new HitZone(HitZoneType.SEAT, bestSeat, localX, localZ, distance);
        }

        if (localX >= DEALER_AREA_MIN_X
                && localX <= DEALER_AREA_MAX_X
                && localZ >= DEALER_AREA_MIN_Z
                && localZ <= DEALER_AREA_MAX_Z) {
            return new HitZone(HitZoneType.DEALER_AREA, -1, localX, localZ, distance);
        }

        return new HitZone(HitZoneType.TABLE_RIM, -1, localX, localZ, distance);
    }

    // ---- Seat, Chip, Card & Shoe Position Helpers ----

    public static Vec2 seatLocalXZ(int seatIndex) {
        if (seatIndex < 0 || seatIndex >= SEAT_LOCAL_XZ.size()) {
            throw new IllegalArgumentException("seatIndex out of bounds: " + seatIndex);
        }
        return SEAT_LOCAL_XZ.get(seatIndex);
    }

    public static Vec3 seatChipLocalPos(int seatIndex) {
        Vec2 xz = seatLocalXZ(seatIndex);
        return new Vec3(xz.u(), CHIP_BASE_LIFT_Y, xz.v());
    }

    public static Vec3 seatChipWorldPos(BlockPos origin, Facing facing, int seatIndex) {
        Vec3 local = seatChipLocalPos(seatIndex);
        return localToWorld(origin, facing, local.x(), local.y(), local.z());
    }

    public static Vec3 seatInsuranceChipLocalPos(int seatIndex) {
        Vec2 xz = seatLocalXZ(seatIndex);
        return new Vec3(xz.u(), CHIP_BASE_LIFT_Y, xz.v() + INSURANCE_CHIP_DELTA_Z);
    }

    public static Vec3 seatInsuranceChipWorldPos(BlockPos origin, Facing facing, int seatIndex) {
        Vec3 local = seatInsuranceChipLocalPos(seatIndex);
        return localToWorld(origin, facing, local.x(), local.y(), local.z());
    }

    /**
     * Local position of a player's card on the felt, supporting single-hand and split (2-hand)
     * layouts with a gentle diagonal fan offset by {@code cardIndex}.
     */
    public static Vec3 playerCardLocalPos(
            int seatIndex, int handIndex, int totalHands, int cardIndex) {
        if (totalHands < 1 || totalHands > BlackjackTableEngine.MAX_HANDS_PER_SEAT) {
            throw new IllegalArgumentException("totalHands out of bounds: " + totalHands);
        }
        if (handIndex < 0 || handIndex >= totalHands) {
            throw new IllegalArgumentException("handIndex out of bounds: " + handIndex);
        }
        if (cardIndex < 0) {
            throw new IllegalArgumentException("cardIndex must be >= 0: " + cardIndex);
        }
        Vec2 seat = seatLocalXZ(seatIndex);
        double splitOffsetX = 0.0;
        if (totalHands == 2) {
            splitOffsetX = (handIndex == 0) ? -SPLIT_HAND_OFFSET_X : SPLIT_HAND_OFFSET_X;
        }
        double lx = seat.u() + splitOffsetX + cardIndex * PLAYER_CARD_FAN_STEP_X;
        double ly = CARD_BASE_LIFT_Y + cardIndex * CARD_STACK_LIFT_Y;
        double lz = seat.v() + SEAT_CARD_DELTA_Z + cardIndex * PLAYER_CARD_FAN_STEP_Z;
        return new Vec3(lx, ly, lz);
    }

    public static Vec3 playerCardWorldPos(
            BlockPos origin,
            Facing facing,
            int seatIndex,
            int handIndex,
            int totalHands,
            int cardIndex) {
        Vec3 local = playerCardLocalPos(seatIndex, handIndex, totalHands, cardIndex);
        return localToWorld(origin, facing, local.x(), local.y(), local.z());
    }

    /** Local position of a dealer card centered along {@code z = -0.45}. */
    public static Vec3 dealerCardLocalPos(int cardIndex, int totalCards) {
        if (totalCards < 1) {
            throw new IllegalArgumentException("totalCards must be >= 1: " + totalCards);
        }
        if (cardIndex < 0 || cardIndex >= totalCards) {
            throw new IllegalArgumentException("cardIndex out of bounds: " + cardIndex);
        }
        double centeredIndex = cardIndex - (totalCards - 1) / 2.0;
        double lx = centeredIndex * DEALER_CARD_SPACING_X;
        double ly = CARD_BASE_LIFT_Y + cardIndex * CARD_STACK_LIFT_Y;
        return new Vec3(lx, ly, DEALER_CARDS_LOCAL_Z);
    }

    public static Vec3 dealerCardWorldPos(
            BlockPos origin, Facing facing, int cardIndex, int totalCards) {
        Vec3 local = dealerCardLocalPos(cardIndex, totalCards);
        return localToWorld(origin, facing, local.x(), local.y(), local.z());
    }

    /** Local launch point at the mouth of the card shoe on the back-left of the table. */
    public static Vec3 shoeLaunchLocalPos() {
        return new Vec3(SHOE_LOCAL_XZ.u(), SHOE_LAUNCH_LIFT_Y, SHOE_LOCAL_XZ.v());
    }

    public static Vec3 shoeLaunchWorldPos(BlockPos origin, Facing facing) {
        Vec3 local = shoeLaunchLocalPos();
        return localToWorld(origin, facing, local.x(), local.y(), local.z());
    }

    public static Vec3 chipTrayWorldPos(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, CHIP_TRAY_LOCAL_XZ.u(), CHIP_BASE_LIFT_Y, CHIP_TRAY_LOCAL_XZ.v());
    }
}
