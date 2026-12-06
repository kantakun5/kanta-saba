package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Server-side Paper 26.2 glowing Red Ground AoE Telegraph renderer and exact 2D containment engine.
 *
 * <p>Supports 4 exact shapes ({@link Shape#CIRCLE}, {@link Shape#CONE}, {@link Shape#LINE},
 * {@link Shape#DONUT} including safe-band donuts) rendered via non-persistent fullbright thin
 * {@link BlockDisplay} layers with smooth {@code 0% -> 100%} charge interpolation, bounded display
 * budgets, and bulletproof PDC orphan cleanup.
 */
public final class HuntGroundAoE {
    public static final NamespacedKey TELEGRAPH_DISPLAY_KEY =
            new NamespacedKey("fugurpg", "fugu_hunt_telegraph_display");

    public static final int MAX_DISPLAYS_PER_ZONE = 72;
    public static final int MAX_GLOBAL_DISPLAYS = 160;

    public static final double LAYER_BED_Y = 0.030d;
    public static final double LAYER_CHARGE_Y = 0.045d;
    public static final double LAYER_RIM_Y = 0.060d;

    public static final float THICKNESS_BED = 0.025f;
    public static final float THICKNESS_CHARGE = 0.022f;
    public static final float THICKNESS_RIM = 0.032f;

    public static final float MIN_CHARGE_SCALE = 0.05f;
    public static final float VIEW_RANGE = 1.5f;
    private static final double EPS = 1.0e-9d;
    private static final double MICRO_Y_STEP = 0.0009d;

    private static final Particle.DustOptions CRIMSON_DUST =
            new Particle.DustOptions(Color.fromRGB(0xFF, 0x20, 0x20), 1.55f);
    private static final Particle.DustOptions SAFE_GREEN_DUST =
            new Particle.DustOptions(Color.fromRGB(0x38, 0xFF, 0x7A), 1.45f);

    private static final Set<Zone> ACTIVE_ZONES = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> ACTIVE_DISPLAY_IDS = ConcurrentHashMap.newKeySet();

    private HuntGroundAoE() {}

    public enum Shape {
        CIRCLE,
        CONE,
        LINE,
        DONUT
    }

    public enum Layer {
        BED,
        CHARGE,
        RIM,
        SAFE_BED,
        SAFE_RIM
    }

    public enum ChargeMode {
        NONE,
        SCALE_XZ_CENTERED,
        SWEEP_Z_FROM_ANCHOR,
        SCALE_RADIAL_FROM_ORIGIN,
        EXPAND_RING_OUTWARD
    }

    /** Immutable specification of a single ground AoE zone. */
    public record ZoneSpec(
            Shape shape,
            Location anchor,
            double dirX,
            double dirZ,
            double primarySize,
            double secondarySize,
            double safeBandInnerRadius) {

        public static ZoneSpec circle(Location center, double radius) {
            return new ZoneSpec(Shape.CIRCLE, safeClone(center), 0.0d, 1.0d, radius, 0.0d, 0.0d);
        }

        public static ZoneSpec cone(
                Location origin, double dirX, double dirZ, double length, double halfAngleDeg) {
            return new ZoneSpec(Shape.CONE, safeClone(origin), dirX, dirZ, length, halfAngleDeg, 0.0d);
        }

        public static ZoneSpec line(
                Location origin, double dirX, double dirZ, double length, double halfWidth) {
            return new ZoneSpec(Shape.LINE, safeClone(origin), dirX, dirZ, length, halfWidth, 0.0d);
        }

        /** Standard donut: vivid green safe center [0..safeInnerRadius], red danger [safeInnerRadius..outerRadius]. */
        public static ZoneSpec donut(Location center, double safeInnerRadius, double outerRadius) {
            return new ZoneSpec(Shape.DONUT, safeClone(center), 0.0d, 1.0d, outerRadius, safeInnerRadius, 0.0d);
        }

        /**
         * Safe-band donut (e.g. Inferno Nova): red danger inner [0..innerDangerRadius], vivid green safe
         * band [innerDangerRadius..safeOuterRadius], red danger outer [safeOuterRadius..outerRadius].
         */
        public static ZoneSpec safeBandDonut(
                Location center, double innerDangerRadius, double safeOuterRadius, double outerRadius) {
            return new ZoneSpec(
                    Shape.DONUT, safeClone(center), 0.0d, 1.0d, outerRadius, safeOuterRadius, innerDangerRadius);
        }

        public boolean hasSafeBand() {
            return shape == Shape.DONUT && safeBandInnerRadius > EPS;
        }

        public double boundingRadius() {
            return switch (shape) {
                case CIRCLE, DONUT -> Math.max(0.5d, primarySize);
                case CONE -> Math.max(0.5d, primarySize);
                case LINE -> Math.max(0.5d, Math.hypot(primarySize, secondarySize));
            };
        }

        /** Exact 1:1 horizontal containment check for the danger area of this zone. */
        public boolean contains(Location at) {
            if (at == null || anchor == null) {
                return false;
            }
            if (at.getWorld() != null && anchor.getWorld() != null && at.getWorld() != anchor.getWorld()) {
                return false;
            }
            return containsDanger(at.getX(), at.getZ());
        }

        public boolean containsDanger(double px, double pz) {
            if (anchor == null) {
                return false;
            }
            double ox = anchor.getX();
            double oz = anchor.getZ();
            return switch (shape) {
                case CIRCLE -> containsCircle(ox, oz, primarySize, px, pz);
                case CONE -> containsCone(ox, oz, dirX, dirZ, primarySize, secondarySize, px, pz);
                case LINE -> containsLine(ox, oz, dirX, dirZ, primarySize, secondarySize, px, pz);
                case DONUT -> hasSafeBand()
                        ? containsSafeBandDonutDanger(ox, oz, safeBandInnerRadius, secondarySize, primarySize, px, pz)
                        : containsDonutDanger(ox, oz, secondarySize, primarySize, px, pz);
            };
        }

        public boolean containsSafe(double px, double pz) {
            if (anchor == null || shape != Shape.DONUT) {
                return false;
            }
            double ox = anchor.getX();
            double oz = anchor.getZ();
            return hasSafeBand()
                    ? containsSafeBandDonutSafe(ox, oz, safeBandInnerRadius, secondarySize, px, pz)
                    : containsDonutSafe(ox, oz, secondarySize, px, pz);
        }
    }

    /** Deterministic descriptor for one thin flat BlockDisplay slab in a zone layout. */
    public record SlabSpec(
            Layer layer,
            Material material,
            double offsetX,
            double offsetY,
            double offsetZ,
            float yawRad,
            float scaleX,
            float scaleY,
            float scaleZ,
            float localOffsetZ,
            ChargeMode chargeMode) {

        public Transformation transformationAt(double progress01) {
            if (chargeMode == ChargeMode.NONE) {
                return anchoredSlabTransformation(scaleX, scaleY, scaleZ, localOffsetZ, yawRad);
            }
            float f = chargeScaleFactor(progress01);
            return switch (chargeMode) {
                case NONE -> anchoredSlabTransformation(scaleX, scaleY, scaleZ, localOffsetZ, yawRad);
                case SCALE_XZ_CENTERED -> {
                    float sx = Math.max(0.02f, scaleX * f);
                    float sz = Math.max(0.02f, scaleZ * f);
                    yield centeredSlabTransformation(sx, scaleY, sz, yawRad);
                }
                case SWEEP_Z_FROM_ANCHOR -> {
                    float sz = Math.max(0.02f, scaleZ * f);
                    yield anchoredSlabTransformation(scaleX, scaleY, sz, localOffsetZ, yawRad);
                }
                case SCALE_RADIAL_FROM_ORIGIN -> {
                    float sx = Math.max(0.02f, scaleX * f);
                    float sz = Math.max(0.02f, scaleZ * f);
                    float oz = localOffsetZ * f;
                    yield anchoredSlabTransformation(sx, scaleY, sz, oz, yawRad);
                }
                case EXPAND_RING_OUTWARD -> {
                    float sz = Math.max(0.02f, scaleZ * f);
                    float rIn = Math.max(0.01f, localOffsetZ);
                    float fullMid = rIn + scaleZ * 0.5f;
                    float curMid = rIn + sz * 0.5f;
                    float widthRatio = fullMid > 1.0e-4f ? (curMid / fullMid) : f;
                    float sx = Math.max(0.02f, scaleX * widthRatio);
                    yield anchoredSlabTransformation(sx, scaleY, sz, localOffsetZ, yawRad);
                }
            };
        }
    }

    public record LayoutPlan(Shape shape, List<SlabSpec> slabs) {
        public LayoutPlan {
            slabs = List.copyOf(slabs);
        }
    }

    // ------------------------------------------------------------------ Pure Geometry & Math API

    public static double clampProgress(double progress01) {
        if (!Double.isFinite(progress01)) {
            return 0.0d;
        }
        return Math.max(0.0d, Math.min(1.0d, progress01));
    }

    public static float chargeScaleFactor(double progress01) {
        return (float) (MIN_CHARGE_SCALE + (1.0d - MIN_CHARGE_SCALE) * clampProgress(progress01));
    }

    public static boolean containsCircle(double cx, double cz, double radius, double px, double pz) {
        if (!allFinite(cx, cz, radius, px, pz) || radius <= 0.0d) {
            return false;
        }
        double dx = px - cx;
        double dz = pz - cz;
        return dx * dx + dz * dz <= radius * radius + EPS;
    }

    public static boolean containsCone(
            double ox,
            double oz,
            double dirX,
            double dirZ,
            double length,
            double halfAngleDeg,
            double px,
            double pz) {
        if (!allFinite(ox, oz, dirX, dirZ, length, halfAngleDeg, px, pz)
                || length <= 0.0d
                || halfAngleDeg <= 0.0d) {
            return false;
        }
        double dLenSq = dirX * dirX + dirZ * dirZ;
        if (dLenSq < 1.0e-12d) {
            return false;
        }
        double dx = px - ox;
        double dz = pz - oz;
        double distSq = dx * dx + dz * dz;
        if (distSq > length * length + EPS) {
            return false;
        }
        if (distSq <= 1.0e-12d || halfAngleDeg >= 180.0d) {
            return true;
        }
        double invDir = 1.0d / Math.sqrt(dLenSq);
        double ux = dirX * invDir;
        double uz = dirZ * invDir;
        double dot = (dx * ux + dz * uz) / Math.sqrt(distSq);
        double cosHalf = Math.cos(Math.toRadians(halfAngleDeg));
        return dot >= cosHalf - EPS;
    }

    public static boolean containsLine(
            double ox,
            double oz,
            double dirX,
            double dirZ,
            double length,
            double halfWidth,
            double px,
            double pz) {
        if (!allFinite(ox, oz, dirX, dirZ, length, halfWidth, px, pz)
                || length <= 0.0d
                || halfWidth <= 0.0d) {
            return false;
        }
        double dLenSq = dirX * dirX + dirZ * dirZ;
        if (dLenSq < 1.0e-12d) {
            return false;
        }
        double invDir = 1.0d / Math.sqrt(dLenSq);
        double ux = dirX * invDir;
        double uz = dirZ * invDir;
        double dx = px - ox;
        double dz = pz - oz;
        double along = dx * ux + dz * uz;
        if (along < -EPS || along > length + EPS) {
            return false;
        }
        double perp = Math.abs(dx * (-uz) + dz * ux);
        return perp <= halfWidth + EPS;
    }

    public static boolean containsDonutSafe(
            double cx, double cz, double safeInnerRadius, double px, double pz) {
        if (!allFinite(cx, cz, safeInnerRadius, px, pz) || safeInnerRadius <= 0.0d) {
            return false;
        }
        double dx = px - cx;
        double dz = pz - cz;
        return dx * dx + dz * dz <= safeInnerRadius * safeInnerRadius + EPS;
    }

    public static boolean containsDonutDanger(
            double cx, double cz, double safeInnerRadius, double outerRadius, double px, double pz) {
        if (!allFinite(cx, cz, safeInnerRadius, outerRadius, px, pz) || outerRadius <= 0.0d) {
            return false;
        }
        double safe = Math.max(0.0d, safeInnerRadius);
        if (outerRadius <= safe + EPS) {
            return false;
        }
        double dx = px - cx;
        double dz = pz - cz;
        double d2 = dx * dx + dz * dz;
        return d2 > safe * safe + EPS && d2 <= outerRadius * outerRadius + EPS;
    }

    public static boolean containsSafeBandDonutSafe(
            double cx, double cz, double innerDangerRadius, double safeOuterRadius, double px, double pz) {
        if (!allFinite(cx, cz, innerDangerRadius, safeOuterRadius, px, pz)
                || innerDangerRadius < 0.0d
                || safeOuterRadius <= innerDangerRadius) {
            return false;
        }
        double dx = px - cx;
        double dz = pz - cz;
        double d = Math.hypot(dx, dz);
        return d >= innerDangerRadius - EPS && d <= safeOuterRadius + EPS;
    }

    public static boolean containsSafeBandDonutDanger(
            double cx,
            double cz,
            double innerDangerRadius,
            double safeOuterRadius,
            double outerRadius,
            double px,
            double pz) {
        if (!allFinite(cx, cz, innerDangerRadius, safeOuterRadius, outerRadius, px, pz)
                || outerRadius <= 0.0d) {
            return false;
        }
        double dx = px - cx;
        double dz = pz - cz;
        double d = Math.hypot(dx, dz);
        if (d > outerRadius + EPS) {
            return false;
        }
        return !containsSafeBandDonutSafe(cx, cz, innerDangerRadius, safeOuterRadius, px, pz);
    }

    /**
     * Computes the exact Paper/Minecraft {@link Transformation} so a {@link BlockDisplay} slab of
     * size {@code (scaleX, scaleY, scaleZ)} rotated by {@code yawRad} around +Y has its bottom center
     * {@code (0.5, 0, 0.5)} placed precisely at the entity's local origin {@code (0, 0, 0)}.
     */
    public static Transformation centeredSlabTransformation(
            float scaleX, float scaleY, float scaleZ, float yawRad) {
        return anchoredSlabTransformation(scaleX, scaleY, scaleZ, -scaleZ * 0.5f, yawRad);
    }

    /**
     * Computes the exact Paper/Minecraft {@link Transformation} for a {@link BlockDisplay} slab
     * rotated by {@code yawRad} around +Y whose local X is centered at 0, local Y spans [0..scaleY],
     * and local Z spans {@code [localOffsetZ .. localOffsetZ + scaleZ]}.
     *
     * <p>Minecraft applies {@code M = T * leftRotation * scale * rightRotation}. With
     * {@code rightRotation = identity} and {@code T = leftRotation * (-scaleX/2, 0, localOffsetZ)},
     * local point {@code (0.5, 0, 0)} maps to {@code leftRotation * (0, 0, localOffsetZ)}.
     */
    public static Transformation anchoredSlabTransformation(
            float scaleX, float scaleY, float scaleZ, float localOffsetZ, float yawRad) {
        Quaternionf leftRot = new Quaternionf().rotateY(yawRad);
        Vector3f translation = leftRot.transform(new Vector3f(-scaleX * 0.5f, 0.0f, localOffsetZ));
        return new Transformation(
                translation, leftRot, new Vector3f(scaleX, scaleY, scaleZ), new Quaternionf());
    }

    public static float directionYawRad(double dirX, double dirZ) {
        double lenSq = dirX * dirX + dirZ * dirZ;
        if (!Double.isFinite(lenSq) || lenSq < 1.0e-12d) {
            return 0.0f;
        }
        return (float) Math.atan2(dirX, dirZ);
    }

    // ------------------------------------------------------------------ Deterministic Layout Planners

    public static LayoutPlan plan(ZoneSpec spec) {
        if (spec == null) {
            return new LayoutPlan(Shape.CIRCLE, List.of());
        }
        return switch (spec.shape()) {
            case CIRCLE -> planCircle(spec.primarySize());
            case CONE -> planCone(spec.dirX(), spec.dirZ(), spec.primarySize(), spec.secondarySize());
            case LINE -> planLine(spec.dirX(), spec.dirZ(), spec.primarySize(), spec.secondarySize());
            case DONUT -> spec.hasSafeBand()
                    ? planSafeBandDonut(spec.safeBandInnerRadius(), spec.secondarySize(), spec.primarySize())
                    : planDonut(spec.secondarySize(), spec.primarySize());
        };
    }

    /**
     * Deterministic circular AoE layout: inscribed regular 2K-gon strips (bed + expanding charge)
     * plus tangent scarlet perimeter rim bars. Display count is always {@code <= 32 <= 72}.
     */
    public static LayoutPlan planCircle(double radius) {
        double r = Math.max(0.5d, Double.isFinite(radius) ? radius : 1.0d);
        int strips = r > 6.0d ? 8 : 6;
        int rimSegs = strips * 2;
        List<SlabSpec> slabs = new ArrayList<>(strips * 2 + rimSegs);

        double halfAngle = Math.PI / (2.0d * strips);
        float stripLen = (float) (2.0d * r * Math.cos(halfAngle));
        float stripWid = (float) (2.0d * r * Math.sin(halfAngle));

        for (int i = 0; i < strips; i++) {
            float yaw = (float) (i * (Math.PI / strips));
            double microY = i * MICRO_Y_STEP;
            slabs.add(
                    new SlabSpec(
                            Layer.BED,
                            Material.RED_STAINED_GLASS,
                            0.0d,
                            LAYER_BED_Y + microY,
                            0.0d,
                            yaw,
                            stripWid,
                            THICKNESS_BED,
                            stripLen,
                            -stripLen * 0.5f,
                            ChargeMode.NONE));
            slabs.add(
                    new SlabSpec(
                            Layer.CHARGE,
                            Material.RED_CONCRETE,
                            0.0d,
                            LAYER_CHARGE_Y + microY,
                            0.0d,
                            yaw,
                            stripWid,
                            THICKNESS_CHARGE,
                            stripLen,
                            -stripLen * 0.5f,
                            ChargeMode.SCALE_XZ_CENTERED));
        }
        addRingPerimeter(slabs, r, rimSegs, Layer.RIM, Material.RED_CONCRETE, LAYER_RIM_Y, THICKNESS_RIM, rimWidth(r));
        return new LayoutPlan(Shape.CIRCLE, capPlan(slabs));
    }

    /**
     * Deterministic cone/fan AoE layout: 2-tier radial slices (bed + expanding charge) plus 2 radial
     * side bars and curved outer arc rim. Display count is always {@code <= 46 <= 72}.
     */
    public static LayoutPlan planCone(double dirX, double dirZ, double length, double halfAngleDeg) {
        double len = Math.max(0.5d, Double.isFinite(length) ? length : 1.0d);
        double halfDeg = Math.max(5.0d, Math.min(175.0d, Double.isFinite(halfAngleDeg) ? halfAngleDeg : 45.0d));
        double halfRad = Math.toRadians(halfDeg);
        float baseYaw = directionYawRad(dirX, dirZ);
        int slices = Math.max(4, Math.min(8, (int) Math.ceil((2.0d * halfDeg) / 14.0d)));
        double sliceStep = (2.0d * halfRad) / slices;

        List<SlabSpec> slabs = new ArrayList<>(slices * 5 + 2);
        double r0Inner = len * 0.04d;
        double r1Inner = len * 0.53d;
        double r0Outer = len * 0.49d;
        double r1Outer = len * 0.99d;
        float innerDepth = (float) (r1Inner - r0Inner);
        float outerDepth = (float) (r1Outer - r0Outer);
        float innerWidth = (float) Math.max(0.18d, 2.0d * (len * 0.34d) * Math.sin(sliceStep * 0.5d) * 1.06d);
        float outerWidth = (float) Math.max(0.22d, 2.0d * (len * 0.84d) * Math.sin(sliceStep * 0.5d) * 1.06d);

        for (int i = 0; i < slices; i++) {
            double relAngle = -halfRad + (i + 0.5d) * sliceStep;
            float sliceYaw = (float) (baseYaw + relAngle);
            double microY = (i % 4) * MICRO_Y_STEP;

            slabs.add(
                    new SlabSpec(
                            Layer.BED,
                            Material.RED_STAINED_GLASS,
                            0.0d,
                            LAYER_BED_Y + microY,
                            0.0d,
                            sliceYaw,
                            innerWidth,
                            THICKNESS_BED,
                            innerDepth,
                            (float) r0Inner,
                            ChargeMode.NONE));
            slabs.add(
                    new SlabSpec(
                            Layer.BED,
                            Material.RED_STAINED_GLASS,
                            0.0d,
                            LAYER_BED_Y + MICRO_Y_STEP * 4 + microY,
                            0.0d,
                            sliceYaw,
                            outerWidth,
                            THICKNESS_BED,
                            outerDepth,
                            (float) r0Outer,
                            ChargeMode.NONE));
            slabs.add(
                    new SlabSpec(
                            Layer.CHARGE,
                            Material.RED_CONCRETE,
                            0.0d,
                            LAYER_CHARGE_Y + microY,
                            0.0d,
                            sliceYaw,
                            innerWidth,
                            THICKNESS_CHARGE,
                            innerDepth,
                            (float) r0Inner,
                            ChargeMode.SCALE_RADIAL_FROM_ORIGIN));
            slabs.add(
                    new SlabSpec(
                            Layer.CHARGE,
                            Material.RED_CONCRETE,
                            0.0d,
                            LAYER_CHARGE_Y + MICRO_Y_STEP * 4 + microY,
                            0.0d,
                            sliceYaw,
                            outerWidth,
                            THICKNESS_CHARGE,
                            outerDepth,
                            (float) r0Outer,
                            ChargeMode.SCALE_RADIAL_FROM_ORIGIN));
        }

        float rimThickness = rimWidth(len);
        // Two straight side borders from apex to outer edge
        for (int side : new int[] {-1, 1}) {
            float edgeYaw = (float) (baseYaw + side * halfRad);
            slabs.add(
                    new SlabSpec(
                            Layer.RIM,
                            Material.RED_CONCRETE,
                            0.0d,
                            LAYER_RIM_Y,
                            0.0d,
                            edgeYaw,
                            rimThickness,
                            THICKNESS_RIM,
                            (float) len,
                            0.0f,
                            ChargeMode.NONE));
        }
        // Curved outer arc perimeter bars
        float chordLen = (float) (2.0d * len * Math.sin(sliceStep * 0.5d) + rimThickness * 0.5d);
        for (int i = 0; i < slices; i++) {
            double relAngle = -halfRad + (i + 0.5d) * sliceStep;
            double worldAngle = baseYaw + relAngle;
            double cx = Math.sin(worldAngle) * len;
            double cz = Math.cos(worldAngle) * len;
            float barYaw = (float) (worldAngle + Math.PI * 0.5d);
            slabs.add(
                    new SlabSpec(
                            Layer.RIM,
                            Material.RED_CONCRETE,
                            cx,
                            LAYER_RIM_Y + 0.001d,
                            cz,
                            barYaw,
                            rimThickness,
                            THICKNESS_RIM,
                            chordLen,
                            -chordLen * 0.5f,
                            ChargeMode.NONE));
        }
        return new LayoutPlan(Shape.CONE, capPlan(slabs));
    }

    /**
     * Deterministic straight line/lane AoE layout: 1 danger bed, 1 forward-sweeping charge fill, and
     * 4 perimeter rail bars. Display count is always {@code 6 <= 72}.
     */
    public static LayoutPlan planLine(double dirX, double dirZ, double length, double halfWidth) {
        double len = Math.max(0.5d, Double.isFinite(length) ? length : 1.0d);
        double hw = Math.max(0.25d, Double.isFinite(halfWidth) ? halfWidth : 1.0d);
        float yaw = directionYawRad(dirX, dirZ);
        float fullW = (float) (hw * 2.0d);
        float railW = (float) Math.min(0.30d, Math.max(0.18d, hw * 0.14d));

        double ux = Math.sin(yaw);
        double uz = Math.cos(yaw);
        double rx = Math.cos(yaw);
        double rz = -Math.sin(yaw);

        List<SlabSpec> slabs = new ArrayList<>(6);
        slabs.add(
                new SlabSpec(
                        Layer.BED,
                        Material.RED_STAINED_GLASS,
                        0.0d,
                        LAYER_BED_Y,
                        0.0d,
                        yaw,
                        fullW,
                        THICKNESS_BED,
                        (float) len,
                        0.0f,
                        ChargeMode.NONE));
        slabs.add(
                new SlabSpec(
                        Layer.CHARGE,
                        Material.RED_CONCRETE,
                        0.0d,
                        LAYER_CHARGE_Y,
                        0.0d,
                        yaw,
                        fullW,
                        THICKNESS_CHARGE,
                        (float) len,
                        0.0f,
                        ChargeMode.SWEEP_Z_FROM_ANCHOR));
        // Left and right rails
        for (int side : new int[] {-1, 1}) {
            slabs.add(
                    new SlabSpec(
                            Layer.RIM,
                            Material.RED_CONCRETE,
                            rx * side * hw,
                            LAYER_RIM_Y,
                            rz * side * hw,
                            yaw,
                            railW,
                            THICKNESS_RIM,
                            (float) len,
                            0.0f,
                            ChargeMode.NONE));
        }
        // Start and end caps
        slabs.add(
                new SlabSpec(
                        Layer.RIM,
                        Material.RED_CONCRETE,
                        0.0d,
                        LAYER_RIM_Y + 0.001d,
                        0.0d,
                        yaw,
                        fullW + railW,
                        THICKNESS_RIM,
                        railW,
                        -railW * 0.5f,
                        ChargeMode.NONE));
        slabs.add(
                new SlabSpec(
                        Layer.RIM,
                        Material.RED_CONCRETE,
                        ux * len,
                        LAYER_RIM_Y + 0.001d,
                        uz * len,
                        yaw,
                        fullW + railW,
                        THICKNESS_RIM,
                        railW,
                        -railW * 0.5f,
                        ChargeMode.NONE));
        return new LayoutPlan(Shape.LINE, capPlan(slabs));
    }

    /**
     * Deterministic standard donut layout: vivid green safe inner disc + green border ring, surrounded
     * by bright red danger ring (bed + outward-expanding charge + outer rim). Always {@code <= 66 <= 72}.
     */
    public static LayoutPlan planDonut(double safeInnerRadius, double outerRadius) {
        double rIn = Math.max(0.5d, Double.isFinite(safeInnerRadius) ? safeInnerRadius : 3.0d);
        double rOut = Math.max(rIn + 0.75d, Double.isFinite(outerRadius) ? outerRadius : rIn + 4.0d);
        int safeStrips = 6;
        int safeRimSegs = 12;
        int ringSegs = 16;
        List<SlabSpec> slabs = new ArrayList<>(safeStrips + safeRimSegs + ringSegs * 3);

        double safeHalfAngle = Math.PI / (2.0d * safeStrips);
        float safeLen = (float) (2.0d * rIn * Math.cos(safeHalfAngle));
        float safeWid = (float) (2.0d * rIn * Math.sin(safeHalfAngle));
        for (int i = 0; i < safeStrips; i++) {
            float yaw = (float) (i * (Math.PI / safeStrips));
            slabs.add(
                    new SlabSpec(
                            Layer.SAFE_BED,
                            Material.LIME_STAINED_GLASS,
                            0.0d,
                            LAYER_BED_Y + i * MICRO_Y_STEP,
                            0.0d,
                            yaw,
                            safeWid,
                            THICKNESS_BED,
                            safeLen,
                            -safeLen * 0.5f,
                            ChargeMode.NONE));
        }
        addRingPerimeter(
                slabs,
                rIn,
                safeRimSegs,
                Layer.SAFE_RIM,
                Material.LIME_CONCRETE,
                LAYER_RIM_Y + 0.003d,
                THICKNESS_RIM + 0.004f,
                rimWidth(rIn));

        addAnnulusDangerRing(slabs, rIn, rOut, ringSegs, true);
        return new LayoutPlan(Shape.DONUT, capPlan(slabs));
    }

    /**
     * Deterministic safe-band donut layout (e.g. Ignis Rex Inferno Nova): red inner danger disc
     * {@code [0..innerDanger]}, vivid green safe band {@code [innerDanger..safeOuter]}, red outer
     * danger ring {@code [safeOuter..outerRadius]}. Always {@code <= 68 <= 72}.
     */
    public static LayoutPlan planSafeBandDonut(
            double innerDangerRadius, double safeOuterRadius, double outerRadius) {
        double rInner = Math.max(0.5d, Double.isFinite(innerDangerRadius) ? innerDangerRadius : 5.0d);
        double rSafeOut = Math.max(rInner + 0.75d, Double.isFinite(safeOuterRadius) ? safeOuterRadius : rInner + 4.0d);
        double rOuter = Math.max(rSafeOut + 0.75d, Double.isFinite(outerRadius) ? outerRadius : rSafeOut + 6.0d);

        int innerStrips = 4;
        int segs = 10;
        List<SlabSpec> slabs = new ArrayList<>(innerStrips * 2 + segs * 6);

        // Inner red danger disc [0..rInner]
        double innerHalf = Math.PI / (2.0d * innerStrips);
        float innerLen = (float) (2.0d * rInner * Math.cos(innerHalf));
        float innerWid = (float) (2.0d * rInner * Math.sin(innerHalf));
        for (int i = 0; i < innerStrips; i++) {
            float yaw = (float) (i * (Math.PI / innerStrips));
            double microY = i * MICRO_Y_STEP;
            slabs.add(
                    new SlabSpec(
                            Layer.BED,
                            Material.RED_STAINED_GLASS,
                            0.0d,
                            LAYER_BED_Y + microY,
                            0.0d,
                            yaw,
                            innerWid,
                            THICKNESS_BED,
                            innerLen,
                            -innerLen * 0.5f,
                            ChargeMode.NONE));
            slabs.add(
                    new SlabSpec(
                            Layer.CHARGE,
                            Material.RED_CONCRETE,
                            0.0d,
                            LAYER_CHARGE_Y + microY,
                            0.0d,
                            yaw,
                            innerWid,
                            THICKNESS_CHARGE,
                            innerLen,
                            -innerLen * 0.5f,
                            ChargeMode.SCALE_XZ_CENTERED));
        }

        // Green safe band [rInner..rSafeOut]
        float bandDepth = (float) (rSafeOut - rInner);
        double bandMid = (rInner + rSafeOut) * 0.5d;
        float bandWidth = (float) (2.0d * bandMid * Math.tan(Math.PI / segs) * 1.04d);
        for (int i = 0; i < segs; i++) {
            float yaw = (float) (i * (2.0d * Math.PI / segs));
            slabs.add(
                    new SlabSpec(
                            Layer.SAFE_BED,
                            Material.LIME_STAINED_GLASS,
                            0.0d,
                            LAYER_BED_Y + (i % 2) * MICRO_Y_STEP,
                            0.0d,
                            yaw,
                            bandWidth,
                            THICKNESS_BED,
                            bandDepth,
                            (float) rInner,
                            ChargeMode.NONE));
        }
        addRingPerimeter(
                slabs,
                rInner,
                segs,
                Layer.SAFE_RIM,
                Material.LIME_CONCRETE,
                LAYER_RIM_Y + 0.004d,
                THICKNESS_RIM + 0.004f,
                rimWidth(rInner));
        addRingPerimeter(
                slabs,
                rSafeOut,
                segs,
                Layer.SAFE_RIM,
                Material.LIME_CONCRETE,
                LAYER_RIM_Y + 0.004d,
                THICKNESS_RIM + 0.004f,
                rimWidth(rSafeOut));

        // Outer red danger ring [rSafeOut..rOuter]
        addAnnulusDangerRing(slabs, rSafeOut, rOuter, segs, true);
        return new LayoutPlan(Shape.DONUT, capPlan(slabs));
    }

    private static void addAnnulusDangerRing(
            List<SlabSpec> slabs, double rIn, double rOut, int segs, boolean includeOuterRim) {
        float depth = (float) (rOut - rIn);
        double rMid = (rIn + rOut) * 0.5d;
        float segWidth = (float) (2.0d * rMid * Math.tan(Math.PI / segs) * 1.05d);
        for (int i = 0; i < segs; i++) {
            float yaw = (float) (i * (2.0d * Math.PI / segs));
            double microY = (i % 2) * MICRO_Y_STEP;
            slabs.add(
                    new SlabSpec(
                            Layer.BED,
                            Material.RED_STAINED_GLASS,
                            0.0d,
                            LAYER_BED_Y + microY,
                            0.0d,
                            yaw,
                            segWidth,
                            THICKNESS_BED,
                            depth,
                            (float) rIn,
                            ChargeMode.NONE));
            slabs.add(
                    new SlabSpec(
                            Layer.CHARGE,
                            Material.RED_CONCRETE,
                            0.0d,
                            LAYER_CHARGE_Y + microY,
                            0.0d,
                            yaw,
                            segWidth,
                            THICKNESS_CHARGE,
                            depth,
                            (float) rIn,
                            ChargeMode.EXPAND_RING_OUTWARD));
        }
        if (includeOuterRim) {
            addRingPerimeter(
                    slabs, rOut, segs, Layer.RIM, Material.RED_CONCRETE, LAYER_RIM_Y, THICKNESS_RIM, rimWidth(rOut));
        }
    }

    private static void addRingPerimeter(
            List<SlabSpec> slabs,
            double radius,
            int segs,
            Layer layer,
            Material material,
            double yOffset,
            float thickness,
            float barWidth) {
        float chord = (float) (2.0d * radius * Math.sin(Math.PI / segs) + barWidth * 0.55d);
        for (int i = 0; i < segs; i++) {
            double angle = i * (2.0d * Math.PI / segs);
            double cx = Math.sin(angle) * radius;
            double cz = Math.cos(angle) * radius;
            float barYaw = (float) (angle + Math.PI * 0.5d);
            slabs.add(
                    new SlabSpec(
                            layer,
                            material,
                            cx,
                            yOffset + (i % 2) * 0.0005d,
                            cz,
                            barYaw,
                            barWidth,
                            thickness,
                            chord,
                            -chord * 0.5f,
                            ChargeMode.NONE));
        }
    }

    private static float rimWidth(double radius) {
        return (float) Math.min(0.34d, Math.max(0.20d, radius * 0.032d));
    }

    private static List<SlabSpec> capPlan(List<SlabSpec> raw) {
        if (raw.size() <= MAX_DISPLAYS_PER_ZONE) {
            return raw;
        }
        return prioritizeSlabs(raw, MAX_DISPLAYS_PER_ZONE);
    }

    private static List<SlabSpec> prioritizeSlabs(List<SlabSpec> raw, int limit) {
        if (limit <= 0 || raw.isEmpty()) {
            return List.of();
        }
        if (raw.size() <= limit) {
            return raw;
        }
        List<SlabSpec> out = new ArrayList<>(limit);
        Layer[] order = {Layer.SAFE_RIM, Layer.RIM, Layer.CHARGE, Layer.SAFE_BED, Layer.BED};
        for (Layer layer : order) {
            for (SlabSpec spec : raw) {
                if (spec.layer() == layer && out.size() < limit) {
                    out.add(spec);
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ Live Zone Lifecycle

    public static Zone spawn(ZoneSpec spec) {
        if (spec == null || spec.anchor() == null) {
            return new Zone(spec, 0.0d, List.of());
        }
        pruneInactive();
        Location anchor = spec.anchor().clone();
        double groundY = resolveGroundY(anchor);
        World world = anchor.getWorld();
        if (world == null) {
            return new Zone(spec, groundY, List.of());
        }
        LayoutPlan plan = plan(spec);
        int remainingBudget = Math.max(0, MAX_GLOBAL_DISPLAYS - ACTIVE_DISPLAY_IDS.size());
        List<SlabSpec> chosen = prioritizeSlabs(plan.slabs(), Math.min(MAX_DISPLAYS_PER_ZONE, remainingBudget));
        List<SpawnedSlab> spawned = new ArrayList<>(chosen.size());
        for (SlabSpec slab : chosen) {
            BlockDisplay display = spawnSlabDisplay(world, anchor, groundY, slab, 0.0d);
            if (display != null) {
                UUID id = safeUuid(display);
                if (id != null) {
                    ACTIVE_DISPLAY_IDS.add(id);
                }
                spawned.add(new SpawnedSlab(slab, display, id));
            }
        }
        Zone zone = new Zone(spec, groundY, spawned);
        ACTIVE_ZONES.add(zone);
        return zone;
    }

    public static int activeZoneCount() {
        pruneInactive();
        return ACTIVE_ZONES.size();
    }

    public static int activeDisplayCount() {
        pruneInactive();
        return ACTIVE_DISPLAY_IDS.size();
    }

    public static void clearAll() {
        for (Zone zone : new ArrayList<>(ACTIVE_ZONES)) {
            zone.close();
        }
        ACTIVE_ZONES.clear();
        ACTIVE_DISPLAY_IDS.clear();
    }

    public static int sweepOrphanDisplays(World world) {
        if (world == null) {
            return 0;
        }
        try {
            return sweepOrphanDisplays(world.getEntitiesByClass(BlockDisplay.class));
        } catch (RuntimeException ignored) {
            try {
                return sweepOrphanDisplays(world.getEntities());
            } catch (RuntimeException ignoredToo) {
                return 0;
            }
        }
    }

    public static int sweepOrphanDisplays(Chunk chunk) {
        if (chunk == null) {
            return 0;
        }
        try {
            Entity[] entities = chunk.getEntities();
            if (entities == null || entities.length == 0) {
                return 0;
            }
            List<Entity> list = new ArrayList<>(entities.length);
            Collections.addAll(list, entities);
            return sweepOrphanDisplays(list);
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    public static int sweepOrphanDisplays(Iterable<? extends Entity> entities) {
        if (entities == null) {
            return 0;
        }
        int removed = 0;
        for (Entity entity : entities) {
            if (entity == null || !isTaggedTelegraphDisplay(entity)) {
                continue;
            }
            UUID id = safeUuid(entity);
            if (id != null && ACTIVE_DISPLAY_IDS.contains(id)) {
                continue;
            }
            try {
                entity.remove();
                removed++;
            } catch (RuntimeException ignored) {
                // Best-effort cleanup
            }
        }
        return removed;
    }

    public static int sweepAllLoadedWorlds() {
        int removed = 0;
        try {
            if (Bukkit.getServer() == null) {
                return 0;
            }
            for (World world : Bukkit.getWorlds()) {
                removed += sweepOrphanDisplays(world);
            }
        } catch (RuntimeException ignored) {
            // Server unavailable in unit test environment
        }
        return removed;
    }

    public static boolean isTaggedTelegraphDisplay(Entity entity) {
        if (entity == null) {
            return false;
        }
        try {
            return entity.getPersistentDataContainer().has(TELEGRAPH_DISPLAY_KEY, PersistentDataType.BYTE);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void pruneInactive() {
        for (Zone zone : new ArrayList<>(ACTIVE_ZONES)) {
            if (zone.isClosed()) {
                ACTIVE_ZONES.remove(zone);
            }
        }
    }

    private static BlockDisplay spawnSlabDisplay(
            World world, Location anchor, double groundY, SlabSpec slab, double initialProgress) {
        try {
            Location loc =
                    new Location(
                            world,
                            anchor.getX() + slab.offsetX(),
                            groundY + slab.offsetY(),
                            anchor.getZ() + slab.offsetZ());
            BlockData data = safeBlockData(slab.material());
            Transformation transform = slab.transformationAt(initialProgress);
            return world.spawn(
                    loc,
                    BlockDisplay.class,
                    display -> {
                        display.setPersistent(false);
                        display.setBillboard(Display.Billboard.FIXED);
                        display.setBrightness(new Display.Brightness(15, 15));
                        display.setShadowRadius(0.0f);
                        display.setShadowStrength(0.0f);
                        display.setViewRange(VIEW_RANGE);
                        display.setInterpolationDelay(0);
                        display.setInterpolationDuration(2);
                        if (data != null) {
                            display.setBlock(data);
                        }
                        display.setTransformation(transform);
                        display.getPersistentDataContainer()
                                .set(TELEGRAPH_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 1);
                    });
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Snaps ground AoE cleanly onto solid arena floor even if target/boss is mid-jump. */
    static double resolveGroundY(Location loc) {
        if (loc == null) {
            return 0.0d;
        }
        double fallback = loc.getY();
        World world = loc.getWorld();
        if (world == null) {
            return fallback;
        }
        try {
            int bx = loc.getBlockX();
            int bz = loc.getBlockZ();
            int startY = (int) Math.floor(fallback - 0.05d);
            for (int dy = 0; dy <= 6; dy++) {
                Block block = world.getBlockAt(bx, startY - dy, bz);
                if (block == null) {
                    continue;
                }
                Material type = block.getType();
                if (type != null && type.isSolid() && type != Material.BARRIER) {
                    double surfaceY = block.getY() + 1.0d;
                    return surfaceY <= fallback + 0.1d ? surfaceY : fallback;
                }
            }
        } catch (RuntimeException ignored) {
            // Mock worlds without block grids fall back cleanly to loc.getY()
        }
        return fallback;
    }

    private static BlockData safeBlockData(Material material) {
        if (material == null) {
            return null;
        }
        try {
            return material.createBlockData();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static UUID safeUuid(Entity entity) {
        try {
            return entity.getUniqueId();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Location safeClone(Location loc) {
        return loc == null ? null : loc.clone();
    }

    private static boolean allFinite(double... values) {
        for (double v : values) {
            if (!Double.isFinite(v)) {
                return false;
            }
        }
        return true;
    }

    private record SpawnedSlab(SlabSpec spec, BlockDisplay display, UUID id) {}

    /** Active ground AoE handle; always call {@link #close()} on impact, cancel, or shutdown. */
    public static final class Zone implements AutoCloseable {
        private final ZoneSpec spec;
        private final double groundY;
        private final List<SpawnedSlab> slabs;
        private volatile boolean closed;
        private volatile double lastProgress;

        private Zone(ZoneSpec spec, double groundY, List<SpawnedSlab> slabs) {
            this.spec = spec;
            this.groundY = groundY;
            this.slabs = slabs;
        }

        public ZoneSpec spec() {
            return spec;
        }

        public double groundY() {
            return groundY;
        }

        public int displayCount() {
            return closed ? 0 : slabs.size();
        }

        public double lastProgress() {
            return lastProgress;
        }

        public boolean isClosed() {
            return closed;
        }

        public void updateProgress(double progress01) {
            if (closed) {
                return;
            }
            double clamped = clampProgress(progress01);
            lastProgress = clamped;
            for (SpawnedSlab entry : slabs) {
                if (entry.spec().chargeMode() == ChargeMode.NONE) {
                    continue;
                }
                BlockDisplay display = entry.display();
                if (display == null) {
                    continue;
                }
                try {
                    if (!display.isValid()) {
                        continue;
                    }
                    display.setInterpolationDelay(0);
                    display.setInterpolationDuration(2);
                    display.setTransformation(entry.spec().transformationAt(clamped));
                } catch (RuntimeException ignored) {
                    // Best-effort update
                }
            }
            emitPerimeterPulse();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            ACTIVE_ZONES.remove(this);
            for (SpawnedSlab entry : slabs) {
                if (entry.id() != null) {
                    ACTIVE_DISPLAY_IDS.remove(entry.id());
                }
                BlockDisplay display = entry.display();
                if (display != null) {
                    try {
                        display.remove();
                    } catch (RuntimeException ignored) {
                        // Best-effort cleanup
                    }
                }
            }
        }

        private void emitPerimeterPulse() {
            if (spec == null || spec.anchor() == null || spec.anchor().getWorld() == null) {
                return;
            }
            World world = spec.anchor().getWorld();
            double ox = spec.anchor().getX();
            double oz = spec.anchor().getZ();
            double y = groundY + 0.14d;
            switch (spec.shape()) {
                case CIRCLE -> spawnDustRing(world, ox, y, oz, spec.primarySize(), CRIMSON_DUST, 20);
                case CONE -> spawnDustCone(
                        world, ox, y, oz, spec.dirX(), spec.dirZ(), spec.primarySize(), spec.secondarySize());
                case LINE -> spawnDustLine(
                        world, ox, y, oz, spec.dirX(), spec.dirZ(), spec.primarySize(), spec.secondarySize());
                case DONUT -> {
                    if (spec.hasSafeBand()) {
                        spawnDustRing(world, ox, y, oz, spec.safeBandInnerRadius(), SAFE_GREEN_DUST, 18);
                        spawnDustRing(world, ox, y, oz, spec.secondarySize(), SAFE_GREEN_DUST, 22);
                        spawnDustRing(world, ox, y, oz, spec.primarySize(), CRIMSON_DUST, 28);
                    } else {
                        spawnDustRing(world, ox, y, oz, spec.secondarySize(), SAFE_GREEN_DUST, 20);
                        spawnDustRing(world, ox, y, oz, spec.primarySize(), CRIMSON_DUST, 28);
                    }
                }
            }
        }

        private static void spawnDustRing(
                World world, double cx, double y, double cz, double radius, Particle.DustOptions dust, int points) {
            int n = Math.max(8, points);
            for (int i = 0; i < n; i++) {
                double a = i * (2.0d * Math.PI / n);
                safeDust(world, cx + Math.cos(a) * radius, y, cz + Math.sin(a) * radius, dust);
            }
        }

        private static void spawnDustCone(
                World world,
                double ox,
                double y,
                double oz,
                double dirX,
                double dirZ,
                double length,
                double halfAngleDeg) {
            float baseYaw = directionYawRad(dirX, dirZ);
            double halfRad = Math.toRadians(Math.max(5.0d, Math.min(175.0d, halfAngleDeg)));
            for (int side : new int[] {-1, 1}) {
                double angle = baseYaw + side * halfRad;
                double sx = Math.sin(angle);
                double sz = Math.cos(angle);
                for (int step = 1; step <= 6; step++) {
                    double d = length * (step / 6.0d);
                    safeDust(world, ox + sx * d, y, oz + sz * d, CRIMSON_DUST);
                }
            }
            for (int i = 0; i <= 10; i++) {
                double angle = baseYaw - halfRad + (2.0d * halfRad) * (i / 10.0d);
                safeDust(world, ox + Math.sin(angle) * length, y, oz + Math.cos(angle) * length, CRIMSON_DUST);
            }
        }

        private static void spawnDustLine(
                World world,
                double ox,
                double y,
                double oz,
                double dirX,
                double dirZ,
                double length,
                double halfWidth) {
            float yaw = directionYawRad(dirX, dirZ);
            double ux = Math.sin(yaw);
            double uz = Math.cos(yaw);
            double rx = Math.cos(yaw);
            double rz = -Math.sin(yaw);
            int steps = Math.max(6, Math.min(14, (int) Math.ceil(length * 0.75d)));
            for (int i = 0; i <= steps; i++) {
                double d = length * ((double) i / steps);
                safeDust(world, ox + ux * d + rx * halfWidth, y, oz + uz * d + rz * halfWidth, CRIMSON_DUST);
                safeDust(world, ox + ux * d - rx * halfWidth, y, oz + uz * d - rz * halfWidth, CRIMSON_DUST);
            }
        }

        private static void safeDust(World world, double x, double y, double z, Particle.DustOptions dust) {
            try {
                world.spawnParticle(Particle.DUST, x, y, z, 1, 0.0, 0.0, 0.0, 0.0, dust, true);
            } catch (RuntimeException ignored) {
                // Never break combat on mocked/unloaded world
            }
        }
    }
}
