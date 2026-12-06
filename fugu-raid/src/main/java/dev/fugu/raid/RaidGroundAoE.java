package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Paper 26.2 server-side flat glowing {@link BlockDisplay} red ground AoE telegraph renderer.
 *
 * <p>Supports {@link Shape#CIRCLE} and {@link Shape#LINE_AND_CIRCLE} with three non-z-fighting
 * layers: translucent crimson floor ({@code RED_STAINED_GLASS} at {@code y+0.03}), smoothly
 * expanding {@code 0% -> 100%} inner charge fill ({@code RED_CONCRETE} at {@code y+0.045}), and
 * crisp glowing scarlet outer rim ({@code RED_CONCRETE} at {@code y+0.06}).
 */
public final class RaidGroundAoE {
    public static final NamespacedKey TELEGRAPH_DISPLAY_KEY =
            Objects.requireNonNull(
                    NamespacedKey.fromString("fugu_raid:fugu_raid_telegraph_display"));
    public static final String TELEGRAPH_SCOREBOARD_TAG = "fugu_raid_telegraph_display";
    public static final int MAX_DISPLAYS_PER_AOE = 64;

    static final double FLOOR_Y_OFFSET = 0.03;
    static final double CHARGE_Y_OFFSET = 0.045;
    static final double RIM_Y_OFFSET = 0.06;
    static final double CORRIDOR_FLOOR_Y_OFFSET = 0.032;
    static final double CORRIDOR_CHARGE_Y_OFFSET = 0.047;
    static final double CORRIDOR_RIM_Y_OFFSET = 0.062;
    static final float FLOOR_THICKNESS = 0.012f;
    static final float CHARGE_THICKNESS = 0.012f;
    static final float RIM_THICKNESS = 0.018f;
    static final float VIEW_RANGE = 1.5f;
    static final int CHARGE_INTERPOLATION_TICKS = 2;
    static final double CONTAINMENT_Y_TOLERANCE = 4.5;

    private static final int CIRCLE_CHORD_STRIPS = 8;
    private static final int CIRCLE_RIM_SEGMENTS = 16;
    private static final String ANONYMOUS_RUN_KEY = "__no_run__";

    private static final Set<Handle> ACTIVE_HANDLES = ConcurrentHashMap.newKeySet();
    private static final Map<String, Set<Handle>> HANDLES_BY_RUN = new ConcurrentHashMap<>();
    private static final Set<UUID> ACTIVE_DISPLAY_IDS = ConcurrentHashMap.newKeySet();

    public enum Shape {
        CIRCLE,
        LINE_AND_CIRCLE
    }

    private RaidGroundAoE() {}

    /**
     * Computes a {@link Transformation} for a flat {@link BlockDisplay} slab rotated by {@code
     * yawRad} around Y so its bottom face center {@code (0.5, 0, 0.5)} maps exactly to {@code (0,
     * 0, 0)} under Minecraft's {@code T * leftRotation * scale * rightRotation} order.
     */
    public static Transformation centeredSlabTransform(
            float sx, float sy, float sz, float yawRad) {
        Quaternionf leftRot = new Quaternionf().rotateY(yawRad);
        Vector3f translation = leftRot.transform(new Vector3f(-0.5f * sx, 0f, -0.5f * sz));
        return new Transformation(
                translation, leftRot, new Vector3f(sx, sy, sz), new Quaternionf());
    }

    /**
     * Computes a {@link Transformation} for a forward-growing corridor charge slab anchored at its
     * start edge center {@code (0.5, 0, 0)} and extending along {@code +Z} rotated by {@code
     * yawRad}.
     */
    public static Transformation anchoredLineChargeTransform(
            float sx, float sy, float sz, float yawRad) {
        Quaternionf leftRot = new Quaternionf().rotateY(yawRad);
        Vector3f translation = leftRot.transform(new Vector3f(-0.5f * sx, 0f, 0f));
        return new Transformation(
                translation, leftRot, new Vector3f(sx, sy, sz), new Quaternionf());
    }

    /** Computes a non-rotated chord strip transformation centered at {@code (0, 0, centerOffsetZ)}. */
    static Transformation chordStripTransform(
            float width, float thickness, float stripDepth, float centerOffsetZ) {
        Vector3f translation =
                new Vector3f(-0.5f * width, 0f, centerOffsetZ - 0.5f * stripDepth);
        return new Transformation(
                translation,
                new Quaternionf(),
                new Vector3f(width, thickness, stripDepth),
                new Quaternionf());
    }

    /** Pure 2D circle containment check on the XZ plane. */
    public static boolean containsCircleXZ(
            double cx, double cz, double radius, double px, double pz) {
        if (!Double.isFinite(cx)
                || !Double.isFinite(cz)
                || !Double.isFinite(radius)
                || radius <= 0.0
                || !Double.isFinite(px)
                || !Double.isFinite(pz)) {
            return false;
        }
        double dx = px - cx;
        double dz = pz - cz;
        return (dx * dx + dz * dz) <= (radius * radius);
    }

    /**
     * Pure 2D containment check for a finite corridor {@code [origin, dest]} with {@code
     * halfWidth} unioned with an impact circle of {@code impactRadius} centered at {@code dest}.
     */
    public static boolean containsLineAndCircleXZ(
            double ox,
            double oz,
            double dx,
            double dz,
            double halfWidth,
            double impactRadius,
            double px,
            double pz) {
        if (containsCircleXZ(dx, dz, impactRadius, px, pz)) {
            return true;
        }
        if (!Double.isFinite(ox)
                || !Double.isFinite(oz)
                || !Double.isFinite(dx)
                || !Double.isFinite(dz)
                || !Double.isFinite(halfWidth)
                || halfWidth <= 0.0
                || !Double.isFinite(px)
                || !Double.isFinite(pz)) {
            return false;
        }
        double vx = dx - ox;
        double vz = dz - oz;
        double lenSq = vx * vx + vz * vz;
        if (lenSq < 1e-6) {
            return containsCircleXZ(dx, dz, Math.max(halfWidth, impactRadius), px, pz);
        }
        double t = ((px - ox) * vx + (pz - oz) * vz) / lenSq;
        if (t < 0.0 || t > 1.0) {
            return false;
        }
        double closestX = ox + t * vx;
        double closestZ = oz + t * vz;
        double perpX = px - closestX;
        double perpZ = pz - closestZ;
        return (perpX * perpX + perpZ * perpZ) <= (halfWidth * halfWidth);
    }

    /**
     * Resolves a flush floor Y coordinate at {@code loc} by probing up to 3 blocks downward for a
     * solid non-barrier block, falling back safely to {@code fallbackY} (or {@code loc.getY()}) in
     * headless mocks or when no solid floor is found.
     */
    public static double resolveGroundY(Location loc, double fallbackY) {
        double safeFallback =
                Double.isFinite(fallbackY)
                        ? fallbackY
                        : (loc != null && Double.isFinite(loc.getY()) ? loc.getY() : 0.0);
        if (loc == null) {
            return safeFallback;
        }
        double startLocY = Double.isFinite(loc.getY()) ? loc.getY() : safeFallback;
        World world = loc.getWorld();
        if (world == null) {
            return safeFallback;
        }
        try {
            int bx = loc.getBlockX();
            int bz = loc.getBlockZ();
            int startY = (int) Math.floor(startLocY - 0.05);
            for (int dy = 0; dy <= 3; dy++) {
                int probeY = startY - dy;
                Block block = world.getBlockAt(bx, probeY, bz);
                if (block == null) {
                    continue;
                }
                Material type = block.getType();
                if (type == null || type == Material.BARRIER || isAirMaterial(type)) {
                    continue;
                }
                boolean solid = false;
                try {
                    solid = type.isSolid();
                } catch (Throwable ignored) {
                    // Headless/unbootstrapped Material fallback
                }
                if (!solid) {
                    try {
                        solid = !block.isPassable() && !block.isLiquid();
                    } catch (Throwable ignored) {
                        // Minimal mock Block fallback
                    }
                }
                if (solid) {
                    double surfaceY = probeY + 1.0;
                    return surfaceY <= startLocY + 0.1 ? surfaceY : safeFallback;
                }
            }
        } catch (Throwable ignored) {
            // Headless mock worlds without block grids fall back cleanly
        }
        return safeFallback;
    }

    private static boolean isAirMaterial(Material type) {
        return type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR;
    }

    /** Spawns a glowing crimson circle telegraph centered at {@code center} with {@code radius}. */
    public static Handle spawnCircle(
            World world, String runId, Location center, double radius) {
        double safeRadius = (Double.isFinite(radius) && radius > 0.25) ? radius : 1.0;
        Location safeCenter = center != null ? center.clone() : new Location(world, 0.0, 0.0, 0.0);
        if (safeCenter.getWorld() == null && world != null) {
            safeCenter.setWorld(world);
        }
        safeCenter.setY(resolveGroundY(safeCenter, safeCenter.getY()));
        List<BlockDisplay> allDisplays = new ArrayList<>(32);
        List<BlockDisplay> circleChargeStrips = new ArrayList<>(CIRCLE_CHORD_STRIPS);
        BlockData glassData = resolveBlockData(Material.RED_STAINED_GLASS);
        BlockData concreteData = resolveBlockData(Material.RED_CONCRETE);

        if (world != null) {
            spawnCircleGeometry(
                    world,
                    runId,
                    safeCenter,
                    safeRadius,
                    FLOOR_Y_OFFSET,
                    CHARGE_Y_OFFSET,
                    RIM_Y_OFFSET,
                    glassData,
                    concreteData,
                    allDisplays,
                    circleChargeStrips);
        }
        Handle handle =
                new Handle(
                        Shape.CIRCLE,
                        runId,
                        safeCenter,
                        safeCenter,
                        safeCenter,
                        safeRadius,
                        0.0,
                        0.0,
                        0.0f,
                        allDisplays,
                        circleChargeStrips,
                        null);
        registerHandle(handle);
        return handle;
    }

    /**
     * Spawns a combined line corridor + destination circle telegraph from {@code origin} to {@code
     * dest}.
     */
    public static Handle spawnLineAndCircle(
            World world,
            String runId,
            Location origin,
            Location dest,
            double halfWidth,
            double impactRadius) {
        double safeHalfWidth =
                (Double.isFinite(halfWidth) && halfWidth > 0.2) ? halfWidth : 1.5;
        double safeImpactRadius =
                (Double.isFinite(impactRadius) && impactRadius > 0.25) ? impactRadius : 2.5;
        Location safeDest = dest != null ? dest.clone() : new Location(world, 0.0, 0.0, 0.0);
        Location safeOrigin = origin != null ? origin.clone() : safeDest.clone();
        if (safeDest.getWorld() == null && world != null) {
            safeDest.setWorld(world);
        }
        if (safeOrigin.getWorld() == null && world != null) {
            safeOrigin.setWorld(world);
        }
        double baseY = resolveGroundY(safeDest, safeDest.getY());
        safeDest.setY(baseY);
        safeOrigin.setY(baseY);

        double vx = safeDest.getX() - safeOrigin.getX();
        double vz = safeDest.getZ() - safeOrigin.getZ();
        double length = Math.hypot(vx, vz);
        float yawRad = length > 1e-4 ? (float) Math.atan2(vx, vz) : 0.0f;

        List<BlockDisplay> allDisplays = new ArrayList<>(40);
        List<BlockDisplay> circleChargeStrips = new ArrayList<>(CIRCLE_CHORD_STRIPS);
        BlockDisplay corridorCharge = null;
        BlockData glassData = resolveBlockData(Material.RED_STAINED_GLASS);
        BlockData concreteData = resolveBlockData(Material.RED_CONCRETE);

        if (world != null) {
            if (length > 0.25) {
                double midX = (safeOrigin.getX() + safeDest.getX()) * 0.5;
                double midZ = (safeOrigin.getZ() + safeDest.getZ()) * 0.5;
                float corridorWidth = (float) (safeHalfWidth * 2.0);
                float corridorLen = (float) length;

                Location floorLoc = new Location(world, midX, baseY + CORRIDOR_FLOOR_Y_OFFSET, midZ);
                spawnPart(
                        world,
                        runId,
                        floorLoc,
                        glassData,
                        centeredSlabTransform(corridorWidth, FLOOR_THICKNESS, corridorLen, yawRad),
                        allDisplays);

                Location chargeLoc =
                        new Location(
                                world,
                                safeOrigin.getX(),
                                baseY + CORRIDOR_CHARGE_Y_OFFSET,
                                safeOrigin.getZ());
                corridorCharge =
                        spawnPart(
                                world,
                                runId,
                                chargeLoc,
                                concreteData,
                                anchoredLineChargeTransform(
                                        corridorWidth * 0.92f,
                                        CHARGE_THICKNESS,
                                        Math.max(0.15f, corridorLen * 0.06f),
                                        yawRad),
                                allDisplays);

                double nx = -vz / length;
                double nz = vx / length;
                float rimW = 0.18f;
                for (int side : new int[] {-1, 1}) {
                    Location rimLoc =
                            new Location(
                                    world,
                                    midX + nx * safeHalfWidth * side,
                                    baseY + CORRIDOR_RIM_Y_OFFSET,
                                    midZ + nz * safeHalfWidth * side);
                    spawnPart(
                            world,
                            runId,
                            rimLoc,
                            concreteData,
                            centeredSlabTransform(rimW, RIM_THICKNESS, corridorLen, yawRad),
                            allDisplays);
                }
            }

            spawnCircleGeometry(
                    world,
                    runId,
                    safeDest,
                    safeImpactRadius,
                    FLOOR_Y_OFFSET,
                    CHARGE_Y_OFFSET,
                    RIM_Y_OFFSET,
                    glassData,
                    concreteData,
                    allDisplays,
                    circleChargeStrips);
        }

        Handle handle =
                new Handle(
                        Shape.LINE_AND_CIRCLE,
                        runId,
                        safeDest,
                        safeOrigin,
                        safeDest,
                        safeImpactRadius,
                        safeHalfWidth,
                        length,
                        yawRad,
                        allDisplays,
                        circleChargeStrips,
                        corridorCharge);
        registerHandle(handle);
        return handle;
    }

    /** Returns {@code true} if {@code entity} carries the raid telegraph display PDC marker. */
    public static boolean isTelegraphDisplay(Entity entity) {
        if (entity == null) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc != null) {
            if (pdc.has(TELEGRAPH_DISPLAY_KEY, PersistentDataType.BYTE)) {
                Byte marker = pdc.get(TELEGRAPH_DISPLAY_KEY, PersistentDataType.BYTE);
                if (marker != null && marker == (byte) 1) {
                    return true;
                }
            } else if (pdc.has(TELEGRAPH_DISPLAY_KEY, PersistentDataType.INTEGER)) {
                Integer intMarker = pdc.get(TELEGRAPH_DISPLAY_KEY, PersistentDataType.INTEGER);
                if (intMarker != null && intMarker == 1) {
                    return true;
                }
            }
        }
        Set<String> tags = entity.getScoreboardTags();
        return tags != null && tags.contains(TELEGRAPH_SCOREBOARD_TAG);
    }

    /** Reads the {@link RaidBossService#MOB_RUN_ID_KEY} stored on a telegraph display, or null. */
    public static String telegraphRunId(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        return pdc == null ? null : pdc.get(RaidBossService.MOB_RUN_ID_KEY, PersistentDataType.STRING);
    }

    public static boolean isTrackedDisplay(UUID entityId) {
        return entityId != null && ACTIVE_DISPLAY_IDS.contains(entityId);
    }

    /** Clears and removes all active telegraph AoEs associated with {@code runId}. */
    public static int clearRun(String runId) {
        String key = normalizeRunKey(runId);
        Set<Handle> handles = HANDLES_BY_RUN.remove(key);
        if (handles == null || handles.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (Handle handle : List.copyOf(handles)) {
            if (handle != null) {
                removed += handle.clearAndCount();
            }
        }
        return removed;
    }

    /** Clears and removes every active telegraph AoE across all runs. */
    public static int clearAll() {
        List<Handle> snapshot = List.copyOf(ACTIVE_HANDLES);
        ACTIVE_HANDLES.clear();
        HANDLES_BY_RUN.clear();
        int removed = 0;
        for (Handle handle : snapshot) {
            if (handle != null) {
                removed += handle.clearAndCount();
            }
        }
        ACTIVE_DISPLAY_IDS.clear();
        return removed;
    }

    /** Sweeps any orphaned telegraph displays loaded in {@code raidWorldName}. */
    public static int sweepOrphans(EntitiesLoadEvent event, String raidWorldName) {
        if (event == null || event.getWorld() == null) {
            return 0;
        }
        if (raidWorldName != null
                && !raidWorldName.isBlank()
                && !raidWorldName.equals(event.getWorld().getName())) {
            return 0;
        }
        return sweepOrphans(event.getEntities(), null);
    }

    /**
     * Removes any entity tagged as a telegraph display that is either untracked or belongs to a
     * stale {@code runId} (when {@code expectedRunId} is non-null).
     */
    public static int sweepOrphans(Collection<? extends Entity> entities, String expectedRunId) {
        if (entities == null || entities.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (Entity entity : new ArrayList<>(entities)) {
            if (entity == null) {
                continue;
            }
            try {
                if (!isTelegraphDisplay(entity)) {
                    continue;
                }
                UUID id = safeUuid(entity);
                boolean tracked = id != null && ACTIVE_DISPLAY_IDS.contains(id);
                boolean staleRun =
                        expectedRunId != null && !expectedRunId.equals(telegraphRunId(entity));
                if (!tracked || staleRun) {
                    entity.remove();
                    if (id != null) {
                        ACTIVE_DISPLAY_IDS.remove(id);
                    }
                    removed++;
                }
            } catch (RuntimeException ignored) {
                // Best-effort orphan sweep
            }
        }
        return removed;
    }

    public static int activeHandleCount() {
        return ACTIVE_HANDLES.size();
    }

    public static int activeDisplayCount() {
        return ACTIVE_DISPLAY_IDS.size();
    }

    /** Live handle for an active red ground AoE telegraph. */
    public static final class Handle {
        private final Shape shape;
        private final String runId;
        private final Location center;
        private final Location origin;
        private final Location dest;
        private final double radius;
        private final double halfWidth;
        private final double corridorLength;
        private final float corridorYawRad;
        private final List<BlockDisplay> displays;
        private final List<BlockDisplay> circleChargeStrips;
        private final BlockDisplay corridorCharge;
        private final AtomicBoolean cleared = new AtomicBoolean(false);
        private volatile double lastProgress;

        Handle(
                Shape shape,
                String runId,
                Location center,
                Location origin,
                Location dest,
                double radius,
                double halfWidth,
                double corridorLength,
                float corridorYawRad,
                List<BlockDisplay> displays,
                List<BlockDisplay> circleChargeStrips,
                BlockDisplay corridorCharge) {
            this.shape = shape;
            this.runId = runId;
            this.center = center.clone();
            this.origin = origin.clone();
            this.dest = dest.clone();
            this.radius = radius;
            this.halfWidth = halfWidth;
            this.corridorLength = corridorLength;
            this.corridorYawRad = corridorYawRad;
            this.displays = List.copyOf(displays);
            this.circleChargeStrips = List.copyOf(circleChargeStrips);
            this.corridorCharge = corridorCharge;
        }

        public Shape shape() {
            return shape;
        }

        public String runId() {
            return runId;
        }

        public Location center() {
            return center.clone();
        }

        public Location origin() {
            return origin.clone();
        }

        public Location dest() {
            return dest.clone();
        }

        public double radius() {
            return radius;
        }

        public double halfWidth() {
            return halfWidth;
        }

        public int displayCount() {
            return displays.size();
        }

        public boolean isCleared() {
            return cleared.get();
        }

        public double lastProgress() {
            return lastProgress;
        }

        /**
         * Smoothly updates the inner crimson charge fill from {@code 0.0} to {@code 1.0} using
         * Paper display interpolation ({@code delay=0, duration=2}).
         */
        public void updateProgress(double rawProgress) {
            if (cleared.get()) {
                return;
            }
            double clamped = Double.isFinite(rawProgress) ? Math.max(0.0, Math.min(1.0, rawProgress)) : 0.0;
            this.lastProgress = clamped;
            double chargeScale = Math.max(0.05, clamped);
            double fillRadius = radius * chargeScale;
            float stripDepth = (float) ((2.0 * fillRadius) / CIRCLE_CHORD_STRIPS);

            for (int i = 0; i < circleChargeStrips.size(); i++) {
                BlockDisplay strip = circleChargeStrips.get(i);
                if (strip == null) {
                    continue;
                }
                double zMid = -fillRadius + (i + 0.5) * stripDepth;
                double halfChord = Math.sqrt(Math.max(0.0, fillRadius * fillRadius - zMid * zMid));
                float width = (float) Math.max(0.08, 2.0 * halfChord);
                Transformation tx =
                        chordStripTransform(width, CHARGE_THICKNESS, stripDepth, (float) zMid);
                applyInterpolatedTransform(strip, tx);
            }

            if (corridorCharge != null && corridorLength > 0.25) {
                float width = (float) (halfWidth * 1.85);
                float len = (float) Math.max(0.15, corridorLength * chargeScale);
                Transformation tx =
                        anchoredLineChargeTransform(width, CHARGE_THICKNESS, len, corridorYawRad);
                applyInterpolatedTransform(corridorCharge, tx);
            }
        }

        /** Returns {@code true} if {@code location} is currently inside this AoE's hit zone. */
        public boolean contains(Location location) {
            if (location == null) {
                return false;
            }
            if (location.getWorld() != null
                    && center.getWorld() != null
                    && !location.getWorld().equals(center.getWorld())) {
                return false;
            }
            if (Math.abs(location.getY() - center.getY()) > CONTAINMENT_Y_TOLERANCE) {
                return false;
            }
            if (shape == Shape.LINE_AND_CIRCLE) {
                return containsLineAndCircleXZ(
                        origin.getX(),
                        origin.getZ(),
                        dest.getX(),
                        dest.getZ(),
                        halfWidth,
                        radius,
                        location.getX(),
                        location.getZ());
            }
            return containsCircleXZ(
                    center.getX(), center.getZ(), radius, location.getX(), location.getZ());
        }

        /** Removes all owned {@link BlockDisplay} entities for this telegraph (idempotent). */
        public void clear() {
            clearAndCount();
        }

        int clearAndCount() {
            if (!cleared.compareAndSet(false, true)) {
                return 0;
            }
            unregisterHandle(this);
            int removed = 0;
            for (BlockDisplay display : displays) {
                if (display == null) {
                    continue;
                }
                UUID id = safeUuid(display);
                if (id != null) {
                    ACTIVE_DISPLAY_IDS.remove(id);
                }
                try {
                    display.remove();
                    removed++;
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup in tests or unloaded chunks
                }
            }
            return removed;
        }
    }

    private static void spawnCircleGeometry(
            World world,
            String runId,
            Location center,
            double radius,
            double floorYOffset,
            double chargeYOffset,
            double rimYOffset,
            BlockData glassData,
            BlockData concreteData,
            List<BlockDisplay> allDisplays,
            List<BlockDisplay> chargeStripsOut) {
        double baseX = center.getX();
        double baseY = center.getY();
        double baseZ = center.getZ();
        float fullStripDepth = (float) ((2.0 * radius) / CIRCLE_CHORD_STRIPS);

        // Layer 1: translucent crimson floor (8 non-overlapping chord strips, zero z-fighting)
        Location floorOrigin = new Location(world, baseX, baseY + floorYOffset, baseZ);
        for (int i = 0; i < CIRCLE_CHORD_STRIPS; i++) {
            double zMid = -radius + (i + 0.5) * fullStripDepth;
            double halfChord = Math.sqrt(Math.max(0.0, radius * radius - zMid * zMid));
            float width = (float) Math.max(0.12, 2.0 * halfChord);
            spawnPart(
                    world,
                    runId,
                    floorOrigin,
                    glassData,
                    chordStripTransform(width, FLOOR_THICKNESS, fullStripDepth, (float) zMid),
                    allDisplays);
        }

        // Layer 2: inner expanding charge fill (starts at 5%, smoothly expands to 100%)
        double initRadius = radius * 0.05;
        float initStripDepth = (float) ((2.0 * initRadius) / CIRCLE_CHORD_STRIPS);
        Location chargeOrigin = new Location(world, baseX, baseY + chargeYOffset, baseZ);
        for (int i = 0; i < CIRCLE_CHORD_STRIPS; i++) {
            double zMid = -initRadius + (i + 0.5) * initStripDepth;
            double halfChord = Math.sqrt(Math.max(0.0, initRadius * initRadius - zMid * zMid));
            float width = (float) Math.max(0.08, 2.0 * halfChord);
            BlockDisplay strip =
                    spawnPart(
                            world,
                            runId,
                            chargeOrigin,
                            concreteData,
                            chordStripTransform(
                                    width, CHARGE_THICKNESS, initStripDepth, (float) zMid),
                            allDisplays);
            if (strip != null) {
                chargeStripsOut.add(strip);
            }
        }

        // Layer 3: crisp glowing scarlet outer rim (16 centered tangent slabs)
        float rimWidth = (float) Math.max(0.16, Math.min(0.30, radius * 0.035));
        float segLen = (float) (2.0 * radius * Math.tan(Math.PI / CIRCLE_RIM_SEGMENTS) * 1.04);
        double step = (2.0 * Math.PI) / CIRCLE_RIM_SEGMENTS;
        for (int k = 0; k < CIRCLE_RIM_SEGMENTS; k++) {
            double theta = (k + 0.5) * step;
            double rx = baseX + Math.cos(theta) * radius;
            double rz = baseZ + Math.sin(theta) * radius;
            Location rimLoc = new Location(world, rx, baseY + rimYOffset, rz);
            spawnPart(
                    world,
                    runId,
                    rimLoc,
                    concreteData,
                    centeredSlabTransform(rimWidth, RIM_THICKNESS, segLen, (float) -theta),
                    allDisplays);
        }
    }

    private static BlockDisplay spawnPart(
            World world,
            String runId,
            Location loc,
            BlockData blockData,
            Transformation transform,
            List<BlockDisplay> collector) {
        if (world == null || loc == null || collector.size() >= MAX_DISPLAYS_PER_AOE) {
            return null;
        }
        try {
            BlockDisplay spawned =
                    world.spawn(
                            loc,
                            BlockDisplay.class,
                            display -> {
                                display.setPersistent(false);
                                display.setInvulnerable(true);
                                display.setGravity(false);
                                display.setShadowRadius(0f);
                                display.setShadowStrength(0f);
                                display.setViewRange(VIEW_RANGE);
                                display.setBillboard(Display.Billboard.FIXED);
                                display.setBrightness(new Display.Brightness(15, 15));
                                display.addScoreboardTag(TELEGRAPH_SCOREBOARD_TAG);
                                PersistentDataContainer pdc = display.getPersistentDataContainer();
                                if (pdc != null) {
                                    pdc.set(TELEGRAPH_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 1);
                                    if (runId != null && !runId.isBlank()) {
                                        pdc.set(
                                                RaidBossService.MOB_RUN_ID_KEY,
                                                PersistentDataType.STRING,
                                                runId);
                                    }
                                }
                                if (blockData != null) {
                                    display.setBlock(blockData);
                                }
                                display.setTransformation(transform);
                            });
            if (spawned == null) {
                return null;
            }
            collector.add(spawned);
            UUID id = safeUuid(spawned);
            if (id != null) {
                ACTIVE_DISPLAY_IDS.add(id);
            }
            return spawned;
        } catch (Throwable ignored) {
            // Headless or partial World mock safety (e.g. legacy mocks returning non-BlockDisplay)
            return null;
        }
    }

    private static void applyInterpolatedTransform(BlockDisplay display, Transformation tx) {
        try {
            if (!display.isValid() || display.isDead()) {
                return;
            }
            display.setInterpolationDelay(0);
            display.setInterpolationDuration(CHARGE_INTERPOLATION_TICKS);
            display.setTransformation(tx);
        } catch (RuntimeException ignored) {
            // Mock/test double safety
        }
    }

    private static void registerHandle(Handle handle) {
        ACTIVE_HANDLES.add(handle);
        HANDLES_BY_RUN
                .computeIfAbsent(normalizeRunKey(handle.runId), ignored -> ConcurrentHashMap.newKeySet())
                .add(handle);
    }

    private static void unregisterHandle(Handle handle) {
        ACTIVE_HANDLES.remove(handle);
        String key = normalizeRunKey(handle.runId);
        Set<Handle> set = HANDLES_BY_RUN.get(key);
        if (set != null) {
            set.remove(handle);
            if (set.isEmpty()) {
                HANDLES_BY_RUN.remove(key, set);
            }
        }
    }

    private static String normalizeRunKey(String runId) {
        return (runId == null || runId.isBlank()) ? ANONYMOUS_RUN_KEY : runId;
    }

    private static BlockData resolveBlockData(Material material) {
        if (material == null || Bukkit.getServer() == null) {
            return null;
        }
        try {
            return Bukkit.createBlockData(material);
        } catch (Throwable ignored) {
            try {
                return material.createBlockData();
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    private static UUID safeUuid(Entity entity) {
        try {
            return entity.getUniqueId();
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
