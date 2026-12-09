package dev.fugu.lounge.roulette;

import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Pure-Java 3D table raycasting and 157-spot European roulette felt UV/local-space mapping.
 * Coordinates match {@code generate_lounge_models.py} ({@code build_roulette_table_half} and
 * {@code generate_roulette_felt_texture}) to the pixel.
 */
public final class RouletteWorldGeometry {
    public static final double MAX_REACH_METERS = 5.0;
    public static final double MIN_REACH_METERS = 0.1;

    public static final double WHEEL_CENTER_X = -0.90;
    public static final double WHEEL_CENTER_Z = 0.0;
    public static final double WHEEL_RADIUS = 0.48;
    public static final double WHEEL_MIN_X = -1.42;
    public static final double WHEEL_MAX_X = -0.38;
    public static final double WHEEL_MIN_Z = -0.48;
    public static final double WHEEL_MAX_Z = 0.48;

    public static final double CHIP_RACK_MIN_X = 0.06;
    public static final double CHIP_RACK_MAX_X = 1.04;
    public static final double CHIP_RACK_MIN_Z = -0.76;
    public static final double CHIP_RACK_MAX_Z = -0.42;

    public static final double FELT_MIN_X = 0.0;
    public static final double FELT_MAX_X = 1.2125;
    public static final double FELT_MIN_Z = -0.375;
    public static final double FELT_MAX_Z = 0.375;

    public static final double FELT_TEX_WIDTH = 416.0;
    public static final double FELT_TEX_HEIGHT = 256.0;

    private static final double ZERO_U0 = 8.0;
    private static final double GRID_U0 = 36.0;
    private static final double COL_W = 28.0;
    private static final double GRID_U1 = GRID_U0 + COL_W * 12.0; // 372.0
    private static final double COL_BOX_U1 = 408.0;

    private static final double GRID_V0 = 24.0;
    private static final double ROW_H = 42.0;
    private static final double GRID_V1 = GRID_V0 + ROW_H * 3.0; // 150.0
    private static final double DOZEN_V1 = 192.0;
    private static final double OUTSIDE_V1 = 234.0;

    private static final double EDGE_U = 5.5;
    private static final double EDGE_V = 7.5;
    private static final double BOTTOM_EDGE_BELOW_V = 5.0;

    private static final Vec3 FALLBACK_SPOT_POS =
            new Vec3(RouletteTableVisuals.CHIPS_LOCAL_X, 0.0, RouletteTableVisuals.CHIPS_LOCAL_Z);

    private static final Map<String, Vec3> SPOT_LOCAL_POSITIONS = buildSpotLocalPositions();

    private RouletteWorldGeometry() {}

    public enum HitZone {
        WHEEL,
        CHIP_RACK,
        FELT,
        NONE
    }

    public record AimResult(
            HitZone zone,
            double localX,
            double localZ,
            RouletteBetSpot spot,
            double distanceMeters) {}

    /**
     * Raycasts a player's world-space eye and look direction onto the roulette table plane ({@code localY = 0.0}).
     */
    public static AimResult raycastTable(InstallationRecord record, Vec3 eyeWorld, Vec3 lookDirWorld) {
        if (record == null || eyeWorld == null || lookDirWorld == null) {
            return new AimResult(HitZone.NONE, 0.0, 0.0, null, Double.POSITIVE_INFINITY);
        }
        double dirLen = Math.sqrt(
                lookDirWorld.x() * lookDirWorld.x()
                        + lookDirWorld.y() * lookDirWorld.y()
                        + lookDirWorld.z() * lookDirWorld.z());
        if (!Double.isFinite(dirLen) || dirLen < 1e-9) {
            return new AimResult(HitZone.NONE, 0.0, 0.0, null, Double.POSITIVE_INFINITY);
        }

        double ux = lookDirWorld.x() / dirLen;
        double uy = lookDirWorld.y() / dirLen;
        double uz = lookDirWorld.z() / dirLen;

        Facing facing = record.facing();
        Vec3 eyeLocal = LoungeGeometry.rouletteWorldToLocal(record.origin(), facing, eyeWorld);
        double dirLocalX = ux * facing.rightX() + uz * facing.rightZ();
        double dirLocalY = uy;
        double dirLocalZ = ux * facing.modX() + uz * facing.modZ();

        if (dirLocalY >= -1e-4) {
            return new AimResult(HitZone.NONE, 0.0, 0.0, null, Double.POSITIVE_INFINITY);
        }

        double t = -eyeLocal.y() / dirLocalY;
        if (!Double.isFinite(t) || t < MIN_REACH_METERS || t > MAX_REACH_METERS) {
            return new AimResult(HitZone.NONE, 0.0, 0.0, null, Double.POSITIVE_INFINITY);
        }

        double lx = eyeLocal.x() + t * dirLocalX;
        double lz = eyeLocal.z() + t * dirLocalZ;

        if (isInWheelZone(lx, lz)) {
            return new AimResult(HitZone.WHEEL, lx, lz, null, t);
        }
        if (isInChipRackZone(lx, lz)) {
            return new AimResult(HitZone.CHIP_RACK, lx, lz, null, t);
        }
        if (isInFeltZone(lx, lz)) {
            double u = localXToU(lx);
            double v = localZToV(lz);
            RouletteBetSpot spot = resolveSpotAtUv(u, v).orElse(null);
            return new AimResult(HitZone.FELT, lx, lz, spot, t);
        }
        return new AimResult(HitZone.NONE, lx, lz, null, t);
    }

    /**
     * Resolves a texture-space {@code (u, v)} pixel coordinate inside the {@code 416x256} betting layout
     * into one of the 157 canonical {@link RouletteBetSpot} definitions.
     */
    public static Optional<RouletteBetSpot> resolveSpotAtUv(double u, double v) {
        if (!Double.isFinite(u) || !Double.isFinite(v)) {
            return Optional.empty();
        }

        // 1. Right edge of '0' cell (Zero Splits, Zero Trios, First Four)
        if (u >= GRID_U0 - EDGE_U && u <= GRID_U0 + EDGE_U
                && v >= GRID_V0 && v <= GRID_V1 + BOTTOM_EDGE_BELOW_V) {
            if (v >= GRID_V1 - EDGE_V) {
                return RouletteBetSpot.findById("C_0_1_2_3");
            }
            double row01 = GRID_V0 + ROW_H; // 66.0
            double row12 = GRID_V0 + ROW_H * 2.0; // 108.0
            if (Math.abs(v - row01) <= EDGE_V) {
                return RouletteBetSpot.findById("ST_0_2_3");
            }
            if (Math.abs(v - row12) <= EDGE_V) {
                return RouletteBetSpot.findById("ST_0_1_2");
            }
            if (v < row01) {
                return RouletteBetSpot.findById("H_0_3");
            }
            if (v < row12) {
                return RouletteBetSpot.findById("H_0_2");
            }
            return RouletteBetSpot.findById("H_0_1");
        }

        // 2. '0' cell interior
        if (u >= ZERO_U0 && u < GRID_U0 - EDGE_U && v >= GRID_V0 && v <= GRID_V1) {
            return RouletteBetSpot.findById("S_0");
        }

        // 3. Bottom edge of 1..36 grid (Streets and Six Lines)
        if (u > GRID_U0 + EDGE_U && u <= GRID_U1
                && v >= GRID_V1 - EDGE_V && v <= GRID_V1 + BOTTOM_EDGE_BELOW_V) {
            double gridU = u - GRID_U0;
            int nearestBoundary = (int) Math.round(gridU / COL_W);
            if (nearestBoundary >= 1 && nearestBoundary <= 11
                    && Math.abs(gridU - nearestBoundary * COL_W) <= EDGE_U) {
                int leftCol = nearestBoundary - 1;
                int s = 3 * leftCol + 1;
                int e = s + 5;
                return RouletteBetSpot.findById("L_" + s + "_" + e);
            }
            int col = clampInt((int) Math.floor(gridU / COL_W), 0, 11);
            int s = 3 * col + 1;
            return RouletteBetSpot.findById("ST_" + s + "_" + (s + 1) + "_" + (s + 2));
        }

        // 4. 12x3 numbered grid interior (Straight, Vertical/Horizontal Split, Interior Corner)
        if (u > GRID_U0 + EDGE_U && u < GRID_U1 && v >= GRID_V0 && v < GRID_V1 - EDGE_V) {
            double gridU = u - GRID_U0;
            double gridV = v - GRID_V0;

            int vBoundary = (int) Math.round(gridU / COL_W);
            boolean onVertical = vBoundary >= 1 && vBoundary <= 11
                    && Math.abs(gridU - vBoundary * COL_W) <= EDGE_U;

            int hBoundary = (int) Math.round(gridV / ROW_H);
            boolean onHorizontal = hBoundary >= 1 && hBoundary <= 2
                    && Math.abs(gridV - hBoundary * ROW_H) <= EDGE_V;

            if (onVertical && onHorizontal) {
                int leftCol = vBoundary - 1;
                int base = hBoundary == 1 ? (3 * leftCol + 2) : (3 * leftCol + 1);
                return RouletteBetSpot.findById(
                        "C_" + base + "_" + (base + 1) + "_" + (base + 3) + "_" + (base + 4));
            }
            if (onVertical) {
                int leftCol = vBoundary - 1;
                int row = clampInt((int) Math.floor(gridV / ROW_H), 0, 2);
                int a = 3 * leftCol + (3 - row);
                return RouletteBetSpot.findById("H_" + a + "_" + (a + 3));
            }
            if (onHorizontal) {
                int col = clampInt((int) Math.floor(gridU / COL_W), 0, 11);
                int a = hBoundary == 1 ? (3 * col + 2) : (3 * col + 1);
                return RouletteBetSpot.findById("H_" + a + "_" + (a + 1));
            }
            int col = clampInt((int) Math.floor(gridU / COL_W), 0, 11);
            int row = clampInt((int) Math.floor(gridV / ROW_H), 0, 2);
            int num = 3 * col + (3 - row);
            return RouletteBetSpot.findById("S_" + num);
        }

        // 5. 2:1 Columns
        if (u >= GRID_U1 && u <= COL_BOX_U1 && v >= GRID_V0 && v <= GRID_V1) {
            int row = clampInt((int) Math.floor((v - GRID_V0) / ROW_H), 0, 2);
            return switch (row) {
                case 0 -> RouletteBetSpot.findById("COL_3");
                case 1 -> RouletteBetSpot.findById("COL_2");
                default -> RouletteBetSpot.findById("COL_1");
            };
        }

        // 6. Dozens (1st 12 / 2nd 12 / 3rd 12)
        if (u >= GRID_U0 && u <= GRID_U1 && v > GRID_V1 + BOTTOM_EDGE_BELOW_V && v <= DOZEN_V1) {
            int dozIdx = clampInt((int) Math.floor((u - GRID_U0) / (COL_W * 4.0)), 0, 2);
            return switch (dozIdx) {
                case 0 -> RouletteBetSpot.findById("DOZ_1");
                case 1 -> RouletteBetSpot.findById("DOZ_2");
                default -> RouletteBetSpot.findById("DOZ_3");
            };
        }

        // 7. Outside even-money boxes (1-18, EVEN, RED, BLACK, ODD, 19-36)
        if (u >= GRID_U0 && u <= GRID_U1 && v > DOZEN_V1 && v <= OUTSIDE_V1) {
            int outIdx = clampInt((int) Math.floor((u - GRID_U0) / (COL_W * 2.0)), 0, 5);
            return switch (outIdx) {
                case 0 -> RouletteBetSpot.findById("LOW");
                case 1 -> RouletteBetSpot.findById("EVEN");
                case 2 -> RouletteBetSpot.findById("RED");
                case 3 -> RouletteBetSpot.findById("BLACK");
                case 4 -> RouletteBetSpot.findById("ODD");
                default -> RouletteBetSpot.findById("HIGH");
            };
        }

        return Optional.empty();
    }

    /**
     * Returns the exact table-local {@code (lx, 0.0, lz)} position for any of the 157 roulette spots.
     * Unknown or null IDs fall back to {@code (CHIPS_LOCAL_X, 0.0, CHIPS_LOCAL_Z)}.
     */
    public static Vec3 spotLocalPos(String spotId) {
        if (spotId == null || spotId.isBlank()) {
            return FALLBACK_SPOT_POS;
        }
        Vec3 pos = SPOT_LOCAL_POSITIONS.get(spotId.trim().toUpperCase(Locale.ROOT));
        return pos != null ? pos : FALLBACK_SPOT_POS;
    }

    /**
     * Returns the table-local highlight coordinate for an aim result.
     */
    public static Vec3 zoneHighlightLocalPos(AimResult aim) {
        if (aim == null) {
            return new Vec3(0.0, 0.0, 0.0);
        }
        if (aim.zone() == HitZone.FELT && aim.spot() != null) {
            return spotLocalPos(aim.spot().id());
        }
        return new Vec3(aim.localX(), 0.0, aim.localZ());
    }

    public static double localXToU(double localX) {
        return (localX / FELT_MAX_X) * FELT_TEX_WIDTH;
    }

    public static double localZToV(double localZ) {
        return ((localZ - FELT_MIN_Z) / (FELT_MAX_Z - FELT_MIN_Z)) * FELT_TEX_HEIGHT;
    }

    public static double uToLocalX(double u) {
        return (u / FELT_TEX_WIDTH) * FELT_MAX_X;
    }

    public static double vToLocalZ(double v) {
        return FELT_MIN_Z + (v / FELT_TEX_HEIGHT) * (FELT_MAX_Z - FELT_MIN_Z);
    }

    private static boolean isInWheelZone(double lx, double lz) {
        double dx = lx - WHEEL_CENTER_X;
        double dz = lz - WHEEL_CENTER_Z;
        if (dx * dx + dz * dz <= WHEEL_RADIUS * WHEEL_RADIUS) {
            return true;
        }
        return lx >= WHEEL_MIN_X && lx <= WHEEL_MAX_X && lz >= WHEEL_MIN_Z && lz <= WHEEL_MAX_Z;
    }

    private static boolean isInChipRackZone(double lx, double lz) {
        return lx >= CHIP_RACK_MIN_X && lx <= CHIP_RACK_MAX_X
                && lz >= CHIP_RACK_MIN_Z && lz <= CHIP_RACK_MAX_Z;
    }

    private static boolean isInFeltZone(double lx, double lz) {
        return lx >= FELT_MIN_X && lx <= FELT_MAX_X
                && lz >= FELT_MIN_Z && lz <= FELT_MAX_Z;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static Vec3 uvToLocal(double u, double v) {
        return new Vec3(uToLocalX(u), 0.0, vToLocalZ(v));
    }

    private static Map<String, Vec3> buildSpotLocalPositions() {
        Map<String, Vec3> map = new LinkedHashMap<>(RouletteBetSpot.TOTAL_SPOTS * 2);

        // 1. Straight (37)
        map.put("S_0", uvToLocal(ZERO_U0 + 14.0, GRID_V0 + ROW_H * 1.5));
        for (int n = 1; n <= 36; n++) {
            int col = (n - 1) / 3;
            int row = 2 - ((n - 1) % 3);
            map.put("S_" + n, uvToLocal(GRID_U0 + col * COL_W + COL_W * 0.5, GRID_V0 + row * ROW_H + ROW_H * 0.5));
        }

        // 2. Splits (60): zero splits (3) + vertical (24) + horizontal (33)
        map.put("H_0_3", uvToLocal(GRID_U0, GRID_V0 + ROW_H * 0.5));
        map.put("H_0_2", uvToLocal(GRID_U0, GRID_V0 + ROW_H * 1.5));
        map.put("H_0_1", uvToLocal(GRID_U0, GRID_V0 + ROW_H * 2.5));
        for (int c = 0; c <= 11; c++) {
            double uCenter = GRID_U0 + c * COL_W + COL_W * 0.5;
            int base = 3 * c + 1;
            map.put("H_" + base + "_" + (base + 1), uvToLocal(uCenter, GRID_V0 + ROW_H * 2.0));
            map.put("H_" + (base + 1) + "_" + (base + 2), uvToLocal(uCenter, GRID_V0 + ROW_H));
        }
        for (int c = 0; c <= 10; c++) {
            double uBorder = GRID_U0 + (c + 1) * COL_W;
            for (int r = 1; r <= 3; r++) {
                int a = 3 * c + r;
                int row = 3 - r;
                map.put("H_" + a + "_" + (a + 3), uvToLocal(uBorder, GRID_V0 + row * ROW_H + ROW_H * 0.5));
            }
        }

        // 3. Streets / Trios (14)
        map.put("ST_0_2_3", uvToLocal(GRID_U0, GRID_V0 + ROW_H));
        map.put("ST_0_1_2", uvToLocal(GRID_U0, GRID_V0 + ROW_H * 2.0));
        for (int c = 0; c <= 11; c++) {
            int s = 3 * c + 1;
            map.put("ST_" + s + "_" + (s + 1) + "_" + (s + 2),
                    uvToLocal(GRID_U0 + c * COL_W + COL_W * 0.5, GRID_V1));
        }

        // 4. Corners / First Four (23)
        map.put("C_0_1_2_3", uvToLocal(GRID_U0, GRID_V1));
        for (int c = 0; c <= 10; c++) {
            double uBorder = GRID_U0 + (c + 1) * COL_W;
            int b1 = 3 * c + 1;
            map.put("C_" + b1 + "_" + (b1 + 1) + "_" + (b1 + 3) + "_" + (b1 + 4),
                    uvToLocal(uBorder, GRID_V0 + ROW_H * 2.0));
            int b2 = 3 * c + 2;
            map.put("C_" + b2 + "_" + (b2 + 1) + "_" + (b2 + 3) + "_" + (b2 + 4),
                    uvToLocal(uBorder, GRID_V0 + ROW_H));
        }

        // 5. Six Lines (11)
        for (int c = 0; c <= 10; c++) {
            int s = 3 * c + 1;
            int e = s + 5;
            map.put("L_" + s + "_" + e, uvToLocal(GRID_U0 + (c + 1) * COL_W, GRID_V1));
        }

        // 6. Dozens (3)
        double dozV = GRID_V1 + (DOZEN_V1 - GRID_V1) * 0.5;
        double dozW = COL_W * 4.0;
        map.put("DOZ_1", uvToLocal(GRID_U0 + dozW * 0.5, dozV));
        map.put("DOZ_2", uvToLocal(GRID_U0 + dozW * 1.5, dozV));
        map.put("DOZ_3", uvToLocal(GRID_U0 + dozW * 2.5, dozV));

        // 7. Columns (3)
        double colBoxU = (GRID_U1 + COL_BOX_U1) * 0.5;
        map.put("COL_3", uvToLocal(colBoxU, GRID_V0 + ROW_H * 0.5));
        map.put("COL_2", uvToLocal(colBoxU, GRID_V0 + ROW_H * 1.5));
        map.put("COL_1", uvToLocal(colBoxU, GRID_V0 + ROW_H * 2.5));

        // 8. Even Money / Outside (6)
        double outV = DOZEN_V1 + (OUTSIDE_V1 - DOZEN_V1) * 0.5;
        double outW = COL_W * 2.0;
        map.put("LOW", uvToLocal(GRID_U0 + outW * 0.5, outV));
        map.put("EVEN", uvToLocal(GRID_U0 + outW * 1.5, outV));
        map.put("RED", uvToLocal(GRID_U0 + outW * 2.5, outV));
        map.put("BLACK", uvToLocal(GRID_U0 + outW * 3.5, outV));
        map.put("ODD", uvToLocal(GRID_U0 + outW * 4.5, outV));
        map.put("HIGH", uvToLocal(GRID_U0 + outW * 5.5, outV));

        if (map.size() != RouletteBetSpot.TOTAL_SPOTS) {
            throw new IllegalStateException(
                    "Expected " + RouletteBetSpot.TOTAL_SPOTS + " spot coordinates, got " + map.size());
        }
        return Collections.unmodifiableMap(map);
    }
}
