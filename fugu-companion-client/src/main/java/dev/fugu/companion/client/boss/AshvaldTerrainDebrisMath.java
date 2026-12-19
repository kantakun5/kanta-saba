package dev.fugu.companion.client.boss;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Pure-Java terrain-destruction &amp; spark math for Ashvald V2:
 * tumbling rock {@link BlockFragment}s blasted radially out of craters (gravity
 * {@code -18 m/s²}, ground bounce, spin), small drag-chips sheared off by the
 * trailing greatsword, fast {@link SparkStreak} streams trailing the blade drag,
 * the platinum/gold parry burst with its cross flash, and lingering
 * {@link CraterDecal} scorch marks. All collections are hard-capped (96 / 160 / 16)
 * with oldest-first eviction, and all randomness is seedable for deterministic tests.
 */
public final class AshvaldTerrainDebrisMath {
    public static final int MAX_BLOCK_FRAGMENTS = 96;
    public static final int MAX_FRAGMENTS = MAX_BLOCK_FRAGMENTS;
    public static final int MAX_SPARK_STREAKS = 160;
    public static final int MAX_SPARKS = MAX_SPARK_STREAKS;
    public static final int MAX_CRATER_DECALS = 16;
    public static final int MAX_DECALS = MAX_CRATER_DECALS;

    public static final float GRAVITY_MPS2 = -18.0f;
    public static final double GRAVITY = -18.0;
    public static final float MAX_STEP_SEC = 0.05f;

    public static final int CRATER_MIN_FRAGMENTS = 18;
    public static final int CRATER_MAX_FRAGMENTS = 32;
    public static final int PARRY_SPARK_COUNT = 36;

    // V3.18: the V3.17 ochre wedges (width up to 0.034m) read as
    // fat paper triangles / a yellow grass tuft under MC 26.2's TRANSLUCENT
    // eyes blend. Every spark is now a white-hot needle: near-white cores
    // (0xFFFFFCE0-class), vivid molten-orange tails, widths pinned to
    // 0.006..0.014m (renderer hard-caps the head half-width at 0.015m with a
    // 0.001m point tail), and impact/parry origins scattered over a ring so
    // no single-point fountain can form.
    /** Drag-spark molten core (pure white-hot lemon). */
    public static final int MOLTEN_CORE_ARGB = 0xFFFFFCE0;
    /** Drag-spark molten tail (vivid molten orange). */
    public static final int MOLTEN_TAIL_ARGB = 0xFFFF6E14;
    /** Impact-spark core (white-hot lemon). */
    public static final int IMPACT_MOLTEN_CORE_ARGB = 0xFFFFFCE4;
    /** Impact-spark tail (vivid molten orange). */
    public static final int IMPACT_MOLTEN_TAIL_ARGB = 0xFFFF5E10;
    /** Parry-burst core (pure white platinum). */
    public static final int PARRY_CORE_ARGB = 0xFFFFFFFF;
    /** Parry-burst tail (bright gold). */
    public static final int PARRY_TAIL_ARGB = 0xFFFFC840;
    /** Legacy alias kept equal to {@link #PARRY_CORE_ARGB} for source compatibility. */
    public static final int PARRY_PLATINUM_ARGB = PARRY_CORE_ARGB;
    /** Legacy alias kept equal to {@link #PARRY_TAIL_ARGB} for source compatibility. */
    public static final int PARRY_GOLD_ARGB = PARRY_TAIL_ARGB;
    /** Legacy alias kept equal to {@link #PARRY_CORE_ARGB} for source compatibility. */
    public static final int PARRY_GOLD_CORE_ARGB = PARRY_CORE_ARGB;
    public static final float PARRY_CROSS_LIFETIME_SEC = 0.65f;

    private static final int[] FRAGMENT_TINTS = {
        0xFF3A2E28, 0xFF4A3A30, 0xFF2E2622, 0xFF574439, 0xFF6B4A33
    };
    private static final int[] CHIP_TINTS = {0xFF8A7A66, 0xFFA08B6E, 0xFF77644E, 0xFFB59B78};

    /**
     * One tumbling chunk of shattered terrain. Rotations are radians, half-size is
     * the bounding half-extent in meters (ground contact at {@code y - halfSize}).
     */
    public record BlockFragment(
            double x,
            double y,
            double z,
            double vx,
            double vy,
            double vz,
            float rx,
            float ry,
            float rz,
            float vrx,
            float vry,
            float vrz,
            float halfSize,
            int argbTint,
            float emissiveCore,
            float ageSec,
            float lifetimeSec) {
        public float lifeFraction() {
            return lifetimeSec <= 0.0f ? 1.0f : Math.clamp(ageSec / lifetimeSec, 0.0f, 1.0f);
        }

        /** Fade-out alpha: opaque most of life, easing away over the last 30%. */
        public float alpha() {
            float t = lifeFraction();
            return t > 0.70f ? Math.clamp((1.0f - t) / 0.30f, 0.0f, 1.0f) : 1.0f;
        }
    }

    /** One velocity-aligned spark streak (head at x,y,z, tail trailing along -v). */
    public record SparkStreak(
            double x,
            double y,
            double z,
            double vx,
            double vy,
            double vz,
            float length,
            float width,
            int argbCore,
            int argbTail,
            float ageSec,
            float lifetimeSec) {
        public float lifeFraction() {
            return lifetimeSec <= 0.0f ? 1.0f : Math.clamp(ageSec / lifetimeSec, 0.0f, 1.0f);
        }

        public float alpha() {
            return 1.0f - lifeFraction();
        }

        public double tailX() {
            double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
            return len <= 1e-9 ? x : x - vx / len * length;
        }

        public double tailY() {
            double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
            return len <= 1e-9 ? y : y - vy / len * length;
        }

        public double tailZ() {
            double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
            return len <= 1e-9 ? z : z - vz / len * length;
        }
    }

    /** Ground scorch/crack decal left behind by a crater burst. */
    public record CraterDecal(
            double x, double y, double z, float radius, long spawnedAtMs, long durationMs, boolean molten, long crackSeed) {
        public float progressAt(long nowMs) {
            if (durationMs <= 0L) {
                return 1.0f;
            }
            return Math.clamp((float) (nowMs - spawnedAtMs) / (float) durationMs, 0.0f, 1.0f);
        }

        public float alphaAt(long nowMs) {
            if (durationMs <= 0L) {
                return 0.0f;
            }
            long age = nowMs - spawnedAtMs;
            if (age < 0L || age >= durationMs) {
                return 0.0f;
            }
            float t = (float) age / (float) durationMs;
            if (t < 0.08f) {
                return t / 0.08f;
            }
            if (t > 0.65f) {
                return Math.clamp((1.0f - t) / 0.35f, 0.0f, 1.0f);
            }
            return 1.0f;
        }

        public boolean expiredAt(long nowMs) {
            return durationMs <= 0L || nowMs < spawnedAtMs || (nowMs - spawnedAtMs) >= durationMs;
        }
    }

    /** Cross-shaped clang flash spawned by a parry burst (renderer draws the X/plus flare). */
    public record ParryCrossFlash(
            double x, double y, double z, float size, float intensity, float ageSec, float lifetimeSec, float yawDeg) {
        public float alpha() {
            if (lifetimeSec <= 0.0f) {
                return 0.0f;
            }
            return Math.clamp(1.0f - ageSec / lifetimeSec, 0.0f, 1.0f) * Math.clamp(intensity, 0.0f, 1.0f);
        }
    }

    private static final class MutableDecal {
        CraterDecal decal;
        float ageSec;

        MutableDecal(CraterDecal decal) {
            this.decal = decal;
            this.ageSec = 0.0f;
        }
    }

    private final List<BlockFragment> fragments = new ArrayList<>();
    private final List<SparkStreak> sparks = new ArrayList<>();
    private final List<MutableDecal> decals = new ArrayList<>();
    private final SplittableRandom rng;

    private ParryCrossFlash crossFlash;

    public AshvaldTerrainDebrisMath() {
        this(0xA57A1D5L);
    }

    public AshvaldTerrainDebrisMath(long seed) {
        this.rng = new SplittableRandom(seed);
    }

    public synchronized void clear() {
        fragments.clear();
        sparks.clear();
        decals.clear();
        crossFlash = null;
    }

    // --- Spawning: crater burst ------------------------------------------------

    /** Spawns a crater blast of 18-32 fragments peeling radially upward. */
    public synchronized int spawnCraterBurst(double x, double y, double z, float radius, boolean molten, long seed) {
        return spawnCraterBurst(x, y, z, 0, radius, molten, seed);
    }

    /**
     * Counted crater burst: {@code count <= 0} rolls the standard 18-32 range,
     * positive counts clamp into {@code [18, 32]}. Returns fragments actually added.
     */
    public synchronized int spawnCraterBurst(
            double x, double y, double z, int count, float radius, boolean molten, long seed) {
        if (!finite(x, y, z)) {
            return 0;
        }
        SplittableRandom r = new SplittableRandom(seed);
        int n = count <= 0
                ? CRATER_MIN_FRAGMENTS + r.nextInt(CRATER_MAX_FRAGMENTS - CRATER_MIN_FRAGMENTS + 1)
                : Math.clamp(count, CRATER_MIN_FRAGMENTS, CRATER_MAX_FRAGMENTS);
        float safeRadius = Float.isFinite(radius) ? Math.clamp(radius, 0.5f, 16.0f) : 3.0f;
        int added = 0;
        for (int i = 0; i < n; i++) {
            double angle = (2.0 * Math.PI * i) / n + r.nextDouble(-0.3, 0.3);
            double radial = r.nextDouble(0.15, 1.0) * safeRadius * 0.55;
            // V3.16: final horizontal speed is the literal 1.6..4.8 band (no radius
            // multiplier) so large-radius bursts stay small/heavy instead of
            // flinging camera-blocking slabs across the screen.
            double horizSpeed = r.nextDouble(1.6, 4.8);
            BlockFragment f =
                    new BlockFragment(
                            x + Math.cos(angle) * radial,
                            y + r.nextDouble(0.05, 0.45),
                            z + Math.sin(angle) * radial,
                            Math.cos(angle) * horizSpeed,
                            r.nextDouble(1.6, 4.0),
                            Math.sin(angle) * horizSpeed,
                            (float) r.nextDouble(0.0, Math.PI * 2.0),
                            (float) r.nextDouble(0.0, Math.PI * 2.0),
                            (float) r.nextDouble(0.0, Math.PI * 2.0),
                            (float) r.nextDouble(-9.0, 9.0),
                            (float) r.nextDouble(-9.0, 9.0),
                            (float) r.nextDouble(-9.0, 9.0),
                            (float) r.nextDouble(0.026, 0.068),
                            FRAGMENT_TINTS[r.nextInt(FRAGMENT_TINTS.length)],
                            molten
                                    ? 0.20f + (float) r.nextDouble() * 0.30f
                                    : (float) r.nextDouble() * 0.10f,
                            0.0f,
                            (float) r.nextDouble(0.26, 0.52));
            addFragment(f);
            added++;
        }
        return added;
    }

    /** Crater burst plus its lingering ground decal. */
    public synchronized int spawnCraterBurst(
            double x,
            double y,
            double z,
            float radius,
            boolean molten,
            long nowMs,
            long decalDurationMs,
            long seed) {
        int added = spawnCraterBurst(x, y, z, radius, molten, seed);
        spawnCraterDecal(x, y, z, radius, nowMs, decalDurationMs, molten, seed ^ 0x43A7E5L);
        return added;
    }

    // --- Spawning: drag chips & sparks -----------------------------------------

    /** Chips sheared off the ground against the blade's drag velocity, opposite its travel. */
    public synchronized int spawnDragChips(
            double x, double y, double z, double dragVx, double dragVy, double dragVz, int count, long seed) {
        return spawnDragChips(x, y, z, dragVx, dragVy, dragVz, count, false, seed);
    }

    public synchronized int spawnDragChips(
            double x,
            double y,
            double z,
            double dragVx,
            double dragVy,
            double dragVz,
            int count,
            boolean molten,
            long seed) {
        if (!finite(x, y, z) || !finite(dragVx, dragVy, dragVz)) {
            return 0;
        }
        int n = Math.clamp(count, 0, MAX_BLOCK_FRAGMENTS);
        if (n == 0) {
            return 0;
        }
        SplittableRandom r = new SplittableRandom(seed);
        double len = Math.hypot(dragVx, dragVz);
        double dirX = len > 1e-9 ? dragVx / len : 1.0;
        double dirZ = len > 1e-9 ? dragVz / len : 0.0;
        double speedScale = Math.clamp(len / 6.0, 0.35, 2.0);
        int added = 0;
        for (int i = 0; i < n; i++) {
            double back = r.nextDouble(1.0, 4.5) * speedScale;
            double lateral = r.nextDouble(-1.4, 1.4) * speedScale;
            BlockFragment f =
                    new BlockFragment(
                            x + r.nextDouble(-0.15, 0.15),
                            y + r.nextDouble(0.02, 0.18),
                            z + r.nextDouble(-0.15, 0.15),
                            -dirX * back + -dirZ * lateral,
                            r.nextDouble(0.45, 1.45) * speedScale,
                            -dirZ * back + dirX * lateral,
                            (float) r.nextDouble(0.0, Math.PI * 2.0),
                            (float) r.nextDouble(0.0, Math.PI * 2.0),
                            (float) r.nextDouble(0.0, Math.PI * 2.0),
                            (float) r.nextDouble(-14.0, 14.0),
                            (float) r.nextDouble(-14.0, 14.0),
                            (float) r.nextDouble(-14.0, 14.0),
                            (float) r.nextDouble(0.02, 0.055),
                            CHIP_TINTS[r.nextInt(CHIP_TINTS.length)],
                            molten ? (float) r.nextDouble(0.4, 0.9) : (float) r.nextDouble(0.05, 0.30),
                            0.0f,
                            (float) r.nextDouble(0.18, 0.38));
            addFragment(f);
            added++;
        }
        return added;
    }

    /** Direction-less drag chips (random ejection cone), for simple call sites. */
    public synchronized int spawnDragChips(double x, double y, double z, int count, long seed) {
        if (!finite(x, y, z)) {
            return 0;
        }
        SplittableRandom r = new SplittableRandom(seed);
        double angle = r.nextDouble(0.0, Math.PI * 2.0);
        return spawnDragChips(x, y, z, Math.cos(angle) * 6.0, 0.0, Math.sin(angle) * 6.0, count, seed);
    }

    /** Molten spark stream thrown backward off a dragging blade tip. */
    public synchronized int spawnDragSparks(
            double x, double y, double z, double dragVx, double dragVy, double dragVz, int count, long seed) {
        if (!finite(x, y, z) || !finite(dragVx, dragVy, dragVz)) {
            return 0;
        }
        int n = Math.clamp(count, 0, MAX_SPARK_STREAKS);
        if (n == 0) {
            return 0;
        }
        SplittableRandom r = new SplittableRandom(seed);
        double len = Math.hypot(dragVx, dragVz);
        double dirX = len > 1e-9 ? dragVx / len : 1.0;
        double dirZ = len > 1e-9 ? dragVz / len : 0.0;
        double speedScale = Math.clamp(len / 8.0, 0.4, 2.0);
        int added = 0;
        for (int i = 0; i < n; i++) {
            double back = r.nextDouble(5.0, 13.0) * speedScale;
            double lateral = r.nextDouble(-2.5, 2.5) * speedScale;
            SparkStreak s =
                    new SparkStreak(
                            x + r.nextDouble(-0.1, 0.1),
                            y + r.nextDouble(0.02, 0.12),
                            z + r.nextDouble(-0.1, 0.1),
                            -dirX * back + -dirZ * lateral,
                            r.nextDouble(1.0, 5.0) * speedScale,
                            -dirZ * back + dirX * lateral,
                            (float) r.nextDouble(0.22, 0.48),
                            (float) r.nextDouble(0.006, 0.011),
                            MOLTEN_CORE_ARGB,
                            MOLTEN_TAIL_ARGB,
                            0.0f,
                            (float) r.nextDouble(0.16, 0.32));
            addSpark(s);
            added++;
        }
        return added;
    }

    /** Direction-less drag sparks (random ejection cone), for simple call sites. */
    public synchronized int spawnDragSparks(double x, double y, double z, int count, long seed) {
        if (!finite(x, y, z)) {
            return 0;
        }
        SplittableRandom r = new SplittableRandom(seed);
        double angle = r.nextDouble(0.0, Math.PI * 2.0);
        return spawnDragSparks(x, y, z, Math.cos(angle) * 8.0, 0.0, Math.sin(angle) * 8.0, count, seed);
    }

    /**
     * Wide-scatter impact spark needles around an impact point. Spawn origins
     * are scattered over a 0.35..1.55 m ring around {@code (x, y, z)} (never a
     * single point -- that is what read as a yellow grass tuft): horizontal
     * speed 3.2..9.2 m/s, {@code vy} 2.2..8.2 m/s, length 0.28..0.64 m,
     * width 0.007..0.012 m, lifetime 0.22..0.42 s. Both phases burn the
     * white-hot {@link #IMPACT_MOLTEN_CORE_ARGB} /
     * {@link #IMPACT_MOLTEN_TAIL_ARGB} ramp. The {@code molten} flag is
     * retained for signature compatibility. Returns streaks added.
     */
    public synchronized int spawnImpactSparks(double x, double y, double z, int count, boolean molten, long seed) {
        if (!finite(x, y, z)) {
            return 0;
        }
        int n = Math.clamp(count, 0, MAX_SPARK_STREAKS);
        if (n == 0) {
            return 0;
        }
        SplittableRandom r = new SplittableRandom(seed);
        int coreArgb = IMPACT_MOLTEN_CORE_ARGB;
        int tailArgb = IMPACT_MOLTEN_TAIL_ARGB;
        int added = 0;
        for (int i = 0; i < n; i++) {
            double angle = r.nextDouble(0.0, Math.PI * 2.0);
            double scatterR = r.nextDouble(0.35, 1.55);
            double horiz = r.nextDouble(3.2, 9.2);
            SparkStreak s =
                    new SparkStreak(
                            x + Math.cos(angle) * scatterR,
                            y,
                            z + Math.sin(angle) * scatterR,
                            Math.cos(angle) * horiz,
                            r.nextDouble(2.2, 8.2),
                            Math.sin(angle) * horiz,
                            (float) r.nextDouble(0.28, 0.64),
                            (float) r.nextDouble(0.007, 0.012),
                            coreArgb,
                            tailArgb,
                            0.0f,
                            (float) r.nextDouble(0.22, 0.42));
            addSpark(s);
            added++;
        }
        return added;
    }

    // --- Spawning: parry burst & decals -----------------------------------------

    /** Platinum/gold parry burst (36 sparks by default) plus the cross-flash state. */
    public synchronized int spawnParryBurst(double x, double y, double z, long seed) {
        return spawnParryBurst(x, y, z, PARRY_SPARK_COUNT, seed);
    }

    public synchronized int spawnParryBurst(double x, double y, double z, float yawDeg, long seed) {
        int added = spawnParryBurst(x, y, z, PARRY_SPARK_COUNT, seed);
        if (added > 0 && Float.isFinite(yawDeg)) {
            crossFlash =
                    new ParryCrossFlash(x, y, z, 2.65f, 1.0f, 0.0f, PARRY_CROSS_LIFETIME_SEC, yawDeg);
        }
        return added;
    }

    public synchronized int spawnParryBurst(double x, double y, double z, int count, long seed) {
        if (!finite(x, y, z)) {
            return 0;
        }
        int n = count <= 0 ? PARRY_SPARK_COUNT : Math.clamp(count, 1, 64);
        SplittableRandom r = new SplittableRandom(seed);
        int added = 0;
        for (int i = 0; i < n; i++) {
            double angle = i * 2.399963 + r.nextDouble(-0.35, 0.35); // golden-angle spread
            double scatterAngle = r.nextDouble(0.0, Math.PI * 2.0);
            double scatterR = r.nextDouble(0.15, 0.45);
            double horiz = r.nextDouble(8.0, 18.0);
            SparkStreak s =
                    new SparkStreak(
                            x + Math.cos(scatterAngle) * scatterR,
                            y,
                            z + Math.sin(scatterAngle) * scatterR,
                            Math.cos(angle) * horiz,
                            r.nextDouble(-2.0, 7.0),
                            Math.sin(angle) * horiz,
                            (float) r.nextDouble(0.45, 1.05),
                            (float) r.nextDouble(0.008, 0.014),
                            PARRY_CORE_ARGB,
                            PARRY_TAIL_ARGB,
                            0.0f,
                            (float) r.nextDouble(0.36, 0.60));
            addSpark(s);
            added++;
        }
        crossFlash = new ParryCrossFlash(x, y, z, 2.65f, 1.0f, 0.0f, PARRY_CROSS_LIFETIME_SEC, 0.0f);
        return added;
    }

    /** Registers a ground decal (oldest evicted past the 16 cap). Returns true if added. */
    public synchronized boolean spawnCraterDecal(
            double x,
            double y,
            double z,
            float radius,
            long spawnedAtMs,
            long durationMs,
            boolean molten,
            long crackSeed) {
        if (!finite(x, y, z) || !Float.isFinite(radius) || radius <= 0.0f) {
            return false;
        }
        long duration = durationMs > 0L ? durationMs : 4_000L;
        long seed = crackSeed != 0L ? crackSeed : rng.nextLong();
        while (decals.size() >= MAX_CRATER_DECALS) {
            decals.remove(0);
        }
        decals.add(
                new MutableDecal(
                        new CraterDecal(
                                x, y, z, Math.clamp(radius, 0.3f, 12.0f), spawnedAtMs, duration, molten, seed)));
        return true;
    }

    public synchronized boolean spawnCraterDecal(
            double x, double y, double z, float radius, long spawnedAtMs, boolean molten) {
        return spawnCraterDecal(x, y, z, radius, spawnedAtMs, 4_000L, molten, 0L);
    }

    // --- Simulation --------------------------------------------------------------

    /**
     * Advances fragments and sparks under gravity ({@code -18 m/s²} fragments,
     * {@code -9 m/s²} sparks with drag), ground bounce at {@code groundY}, spin,
     * decal aging, and lifetime expiry. Large {@code dtSec} values are substepped
     * (max 0.05s each, total capped at 2s) so tunneling/expiry stay consistent.
     */
    public synchronized void step(float dtSec, double groundY) {
        if (!Float.isFinite(dtSec) || dtSec <= 0.0f || !Double.isFinite(groundY)) {
            return;
        }
        float total = Math.min(dtSec, 2.0f);
        float remaining = total;
        while (remaining > 0.0f) {
            float dt = Math.min(remaining, MAX_STEP_SEC);
            remaining -= dt;
            stepFragments(dt, groundY);
            stepSparks(dt, groundY);
        }
        for (int i = decals.size() - 1; i >= 0; i--) {
            MutableDecal d = decals.get(i);
            d.ageSec += total;
            if (d.ageSec * 1000.0f >= d.decal.durationMs()) {
                decals.remove(i);
            }
        }
        if (crossFlash != null) {
            float age = crossFlash.ageSec() + total;
            crossFlash =
                    age >= crossFlash.lifetimeSec()
                            ? null
                            : new ParryCrossFlash(
                                    crossFlash.x(), crossFlash.y(), crossFlash.z(),
                                    crossFlash.size(), crossFlash.intensity(), age,
                                    crossFlash.lifetimeSec(), crossFlash.yawDeg());
        }
    }

    private void stepFragments(float dt, double groundY) {
        for (int i = fragments.size() - 1; i >= 0; i--) {
            BlockFragment f = fragments.get(i);
            float age = f.ageSec() + dt;
            if (age >= f.lifetimeSec()) {
                fragments.remove(i);
                continue;
            }
            double vy = f.vy() + GRAVITY_MPS2 * dt;
            double nx = f.x() + f.vx() * dt;
            double ny = f.y() + vy * dt;
            double nz = f.z() + f.vz() * dt;
            double vx = f.vx();
            double vz = f.vz();
            float vrx = f.vrx();
            float vry = f.vry();
            float vrz = f.vrz();
            double floorY = groundY + f.halfSize();
            if (ny < floorY) {
                ny = floorY;
                vy = Math.abs(vy) > 0.5 ? -vy * 0.32 : 0.0;
                vx *= 0.65;
                vz *= 0.65;
                vrx *= 0.70f;
                vry *= 0.70f;
                vrz *= 0.70f;
            }
            fragments.set(
                    i,
                    new BlockFragment(
                            nx, ny, nz, vx, vy, vz,
                            f.rx() + vrx * dt, f.ry() + vry * dt, f.rz() + vrz * dt,
                            vrx, vry, vrz,
                            f.halfSize(), f.argbTint(), f.emissiveCore(), age, f.lifetimeSec()));
        }
    }

    private void stepSparks(float dt, double groundY) {
        double drag = Math.exp(-1.2 * dt);
        for (int i = sparks.size() - 1; i >= 0; i--) {
            SparkStreak s = sparks.get(i);
            float age = s.ageSec() + dt;
            if (age >= s.lifetimeSec()) {
                sparks.remove(i);
                continue;
            }
            double vy = s.vy() - 9.0 * dt;
            double vx = s.vx() * drag;
            double vz = s.vz() * drag;
            double ny = s.y() + vy * dt;
            if (ny < groundY) {
                ny = groundY;
                vy = Math.abs(vy) > 0.4 ? -vy * 0.30 : 0.0;
            }
            sparks.set(
                    i,
                    new SparkStreak(
                            s.x() + vx * dt, ny, s.z() + vz * dt, vx, vy, vz,
                            s.length(), s.width(), s.argbCore(), s.argbTail(), age, s.lifetimeSec()));
        }
    }

    // --- Accessors -----------------------------------------------------------------

    public synchronized List<BlockFragment> fragments() {
        return List.copyOf(fragments);
    }

    public synchronized List<BlockFragment> blockFragments() {
        return fragments();
    }

    public synchronized List<BlockFragment> activeFragments() {
        return fragments();
    }

    public synchronized List<SparkStreak> sparks() {
        return List.copyOf(sparks);
    }

    public synchronized List<SparkStreak> sparkStreaks() {
        return sparks();
    }

    public synchronized List<SparkStreak> activeSparks() {
        return sparks();
    }

    /** Live decals filtered by wall-clock age at {@code nowMs}. */
    public synchronized List<CraterDecal> activeDecals(long nowMs) {
        decals.removeIf(d -> d.decal.expiredAt(nowMs));
        List<CraterDecal> out = new ArrayList<>(decals.size());
        for (MutableDecal d : decals) {
            out.add(d.decal);
        }
        return List.copyOf(out);
    }

    /** Live decals filtered by accumulated {@link #step(float, double)} age. */
    public synchronized List<CraterDecal> activeDecals() {
        List<CraterDecal> out = new ArrayList<>(decals.size());
        for (MutableDecal d : decals) {
            out.add(d.decal);
        }
        return List.copyOf(out);
    }

    public synchronized List<CraterDecal> decals() {
        return activeDecals();
    }

    public synchronized List<CraterDecal> craterDecals() {
        return activeDecals();
    }

    public synchronized int fragmentCount() {
        return fragments.size();
    }

    public synchronized int blockFragmentCount() {
        return fragments.size();
    }

    public synchronized int sparkCount() {
        return sparks.size();
    }

    public synchronized int sparkStreakCount() {
        return sparks.size();
    }

    public synchronized int decalCount() {
        return decals.size();
    }

    public synchronized int craterDecalCount() {
        return decals.size();
    }

    /** Latest parry cross flash, or {@code null} once it has faded / if none was spawned. */
    public synchronized ParryCrossFlash latestParryCrossFlash() {
        return crossFlash;
    }

    public synchronized ParryCrossFlash parryCrossFlash() {
        return crossFlash;
    }

    public synchronized ParryCrossFlash crossFlash() {
        return crossFlash;
    }

    /** Current cross-flash alpha in {@code [0, 1]}; {@code 0} when no flash is live. */
    public synchronized float parryCrossAlpha() {
        return crossFlash == null ? 0.0f : crossFlash.alpha();
    }

    public synchronized float crossFlashAlpha() {
        return parryCrossAlpha();
    }

    private void addFragment(BlockFragment f) {
        while (fragments.size() >= MAX_BLOCK_FRAGMENTS) {
            fragments.remove(0);
        }
        fragments.add(f);
    }

    private void addSpark(SparkStreak s) {
        while (sparks.size() >= MAX_SPARK_STREAKS) {
            sparks.remove(0);
        }
        sparks.add(s);
    }

    private static boolean finite(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }
}
