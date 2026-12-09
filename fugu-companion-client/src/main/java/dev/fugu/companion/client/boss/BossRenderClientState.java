package dev.fugu.companion.client.boss;

import java.util.Optional;
import java.util.UUID;

/**
 * Thread-safe client state holder for the custom 144fps boss renderer and HUD.
 * Smoothly interpolates 10Hz server snapshots, tracks Soulslike delayed HP trail and
 * 3.5-second cumulative hit damage, decays camera shake with distance attenuation,
 * and provides O(1) lock-free world entity suppression.
 */
public final class BossRenderClientState {
    public static final long DEFAULT_INTERP_MS = 100L;
    public static final long MIN_INTERP_MS = 40L;
    public static final long MAX_INTERP_MS = 250L;
    public static final double TELEPORT_SNAP_DISTANCE_SQ = 24.0 * 24.0;
    public static final long TRAIL_HOLD_MS = 450L;
    public static final double TRAIL_DECAY_FRACTION_PER_SEC = 0.28;
    public static final long RECENT_DAMAGE_WINDOW_MS = 3_500L;
    public static final long SHAKE_DECAY_MS = 650L;
    public static final double SHAKE_FULL_DIST_BLOCKS = 8.0;
    public static final double SHAKE_MAX_DIST_BLOCKS = 48.0;
    public static final float REDUCE_MOTION_SHAKE_SCALE = 0.25f;

    private static final BossRenderClientState INSTANCE = new BossRenderClientState();

    private volatile UUID activeEntityUuid;

    private BossRenderSnapshot latest;
    private double prevX;
    private double prevY;
    private double prevZ;
    private float prevYawDeg;
    private double targetX;
    private double targetY;
    private double targetZ;
    private float targetYawDeg;
    private long lastSnapshotAtMs;
    private long interpDurationMs = DEFAULT_INTERP_MS;

    private double trailHp;
    private long trailHoldUntilMs;
    private long lastTrailTickMs;

    private double recentDamage;
    private long lastHitAtMs;

    private float shakePeak;
    private long shakeStartedAtMs;
    private int lastEventSeq = Integer.MIN_VALUE;

    public BossRenderClientState() {}

    public static BossRenderClientState get() {
        return INSTANCE;
    }

    public boolean shouldSuppressWorldEntity(UUID entityUuid) {
        UUID active = this.activeEntityUuid;
        return active != null && active.equals(entityUuid);
    }

    public synchronized boolean isActive() {
        return latest != null && latest.active();
    }

    public synchronized Optional<BossRenderSnapshot> latestSnapshot() {
        return Optional.ofNullable(latest);
    }

    public boolean acceptPacket(byte[] payload, long nowMs) {
        Optional<BossRenderSnapshot> decoded = BossRenderProtocolCodec.decode(payload);
        if (decoded.isEmpty()) {
            return false;
        }
        acceptSnapshot(decoded.get(), nowMs);
        return true;
    }

    public void acceptSnapshot(BossRenderSnapshot snapshot) {
        acceptSnapshot(snapshot, System.currentTimeMillis());
    }

    public synchronized void acceptSnapshot(BossRenderSnapshot snapshot, long nowMs) {
        if (snapshot == null || !snapshot.active() || snapshot.entityUuid() == null) {
            clear();
            return;
        }

        boolean sameEntity =
                latest != null
                        && latest.active()
                        && snapshot.entityUuid().equals(latest.entityUuid());

        if (!sameEntity) {
            this.prevX = snapshot.x();
            this.prevY = snapshot.y();
            this.prevZ = snapshot.z();
            this.prevYawDeg = normalizeYaw(snapshot.yawDeg());
            this.targetX = snapshot.x();
            this.targetY = snapshot.y();
            this.targetZ = snapshot.z();
            this.targetYawDeg = normalizeYaw(snapshot.yawDeg());
            this.lastSnapshotAtMs = nowMs;
            this.interpDurationMs = DEFAULT_INTERP_MS;
            this.trailHp = snapshot.currentHp();
            this.trailHoldUntilMs = nowMs;
            this.lastTrailTickMs = nowMs;
            this.recentDamage = 0.0;
            this.lastHitAtMs = 0L;
            this.shakePeak = 0.0f;
            this.shakeStartedAtMs = 0L;
            this.lastEventSeq = Integer.MIN_VALUE;
        } else {
            // Advance current interpolated position as new start point for seamless 144fps motion.
            double alpha = computeInterpAlpha(nowMs);
            double curX = lerp(prevX, targetX, alpha);
            double curY = lerp(prevY, targetY, alpha);
            double curZ = lerp(prevZ, targetZ, alpha);
            float curYaw = lerpYaw(prevYawDeg, targetYawDeg, (float) alpha);

            double dx = snapshot.x() - curX;
            double dy = snapshot.y() - curY;
            double dz = snapshot.z() - curZ;
            boolean snap = (dx * dx + dy * dy + dz * dz) > TELEPORT_SNAP_DISTANCE_SQ;

            this.prevX = snap ? snapshot.x() : curX;
            this.prevY = snap ? snapshot.y() : curY;
            this.prevZ = snap ? snapshot.z() : curZ;
            this.prevYawDeg = snap ? normalizeYaw(snapshot.yawDeg()) : curYaw;
            this.targetX = snapshot.x();
            this.targetY = snapshot.y();
            this.targetZ = snapshot.z();
            this.targetYawDeg = normalizeYaw(snapshot.yawDeg());

            long elapsed = Math.max(0L, nowMs - this.lastSnapshotAtMs);
            if (elapsed > 0L) {
                this.interpDurationMs = Math.clamp(elapsed, MIN_INTERP_MS, MAX_INTERP_MS);
            }
            this.lastSnapshotAtMs = nowMs;

            // Advance trail before updating HP so delayed red bar tracks smoothly.
            advanceTrailHp(nowMs, latest.currentHp(), latest.maxHp());

            double prevHp = latest.currentHp();
            double nextHp = snapshot.currentHp();
            if (nextHp < prevHp - 1e-6) {
                double dmg = prevHp - nextHp;
                if (lastHitAtMs == 0L || (nowMs - lastHitAtMs) > RECENT_DAMAGE_WINDOW_MS) {
                    this.recentDamage = dmg;
                } else {
                    this.recentDamage += dmg;
                }
                this.lastHitAtMs = nowMs;
                this.trailHp = Math.max(this.trailHp, prevHp);
                this.trailHoldUntilMs = nowMs + TRAIL_HOLD_MS;
            } else if (nextHp > prevHp + 1e-6) {
                this.trailHp = Math.max(this.trailHp, nextHp);
            }
        }

        float incomingShake = Math.clamp(snapshot.cameraShake(), 0.0f, 1.5f);
        if (incomingShake > 0.0f) {
            float currentRaw = rawShakeAt(nowMs);
            if (snapshot.eventSeq() != this.lastEventSeq || incomingShake >= currentRaw) {
                this.shakePeak = incomingShake;
                this.shakeStartedAtMs = nowMs;
            }
        }
        this.lastEventSeq = snapshot.eventSeq();
        this.latest = snapshot;
        this.activeEntityUuid = snapshot.entityUuid();
    }

    public synchronized void clear() {
        this.activeEntityUuid = null;
        this.latest = null;
        this.prevX = 0.0;
        this.prevY = 0.0;
        this.prevZ = 0.0;
        this.prevYawDeg = 0.0f;
        this.targetX = 0.0;
        this.targetY = 0.0;
        this.targetZ = 0.0;
        this.targetYawDeg = 0.0f;
        this.lastSnapshotAtMs = 0L;
        this.interpDurationMs = DEFAULT_INTERP_MS;
        this.trailHp = 0.0;
        this.trailHoldUntilMs = 0L;
        this.lastTrailTickMs = 0L;
        this.recentDamage = 0.0;
        this.lastHitAtMs = 0L;
        this.shakePeak = 0.0f;
        this.shakeStartedAtMs = 0L;
        this.lastEventSeq = Integer.MIN_VALUE;
    }

    public synchronized float currentCameraShake(long nowMs, double distBlocks, boolean reduceMotion) {
        if (latest == null || !latest.active()) {
            return 0.0f;
        }
        float raw = rawShakeAt(nowMs);
        if (raw <= 0.0f) {
            return 0.0f;
        }
        double safeDist = Double.isFinite(distBlocks) ? Math.max(0.0, distBlocks) : SHAKE_MAX_DIST_BLOCKS;
        if (safeDist >= SHAKE_MAX_DIST_BLOCKS) {
            return 0.0f;
        }
        float distFactor;
        if (safeDist <= SHAKE_FULL_DIST_BLOCKS) {
            distFactor = 1.0f;
        } else {
            double t = (safeDist - SHAKE_FULL_DIST_BLOCKS) / (SHAKE_MAX_DIST_BLOCKS - SHAKE_FULL_DIST_BLOCKS);
            distFactor = (float) Math.pow(1.0 - t, 1.5);
        }
        float scaled = raw * distFactor * (reduceMotion ? REDUCE_MOTION_SHAKE_SCALE : 1.0f);
        return Math.clamp(scaled, 0.0f, 1.0f);
    }

    public synchronized Optional<RenderSample> sample(long nowMs) {
        if (latest == null || !latest.active()) {
            return Optional.empty();
        }
        double alpha = computeInterpAlpha(nowMs);
        double rx = lerp(prevX, targetX, alpha);
        double ry = lerp(prevY, targetY, alpha);
        double rz = lerp(prevZ, targetZ, alpha);
        float rYaw = lerpYaw(prevYawDeg, targetYawDeg, (float) alpha);

        advanceTrailHp(nowMs, latest.currentHp(), latest.maxHp());

        double shownRecentDamage =
                (lastHitAtMs > 0L && (nowMs - lastHitAtMs) <= RECENT_DAMAGE_WINDOW_MS)
                        ? recentDamage
                        : 0.0;
        if (shownRecentDamage == 0.0 && lastHitAtMs > 0L && (nowMs - lastHitAtMs) > RECENT_DAMAGE_WINDOW_MS) {
            recentDamage = 0.0;
        }

        int extraMs = (int) Math.clamp(nowMs - lastSnapshotAtMs, 0L, 10_000L);
        int durationMs = latest.motionDurationMs();
        int elapsedMs = latest.motionElapsedMs() + extraMs;
        if (durationMs > 0) {
            boolean looping =
                    latest.motionId() == BossRenderSnapshot.MOTION_IDLE
                            || latest.motionId() == BossRenderSnapshot.MOTION_WALK_DRAG;
            if (looping) {
                elapsedMs = Math.floorMod(elapsedMs, durationMs);
            } else {
                elapsedMs = Math.min(elapsedMs, durationMs);
            }
        }
        float progress = durationMs > 0 ? Math.clamp((float) elapsedMs / (float) durationMs, 0.0f, 1.0f) : 0.0f;

        return Optional.of(
                new RenderSample(
                        latest,
                        rx,
                        ry,
                        rz,
                        rYaw,
                        latest.motionId(),
                        elapsedMs,
                        durationMs,
                        progress,
                        latest.currentHp(),
                        latest.maxHp(),
                        trailHp,
                        shownRecentDamage,
                        latest.phase(),
                        latest.flags(),
                        latest.eventSeq(),
                        latest.isMoltenIgnited(),
                        latest.isWeaponDragging(),
                        latest.isStaggerWindow(),
                        latest.isSlashBurst(),
                        lastSnapshotAtMs));
    }

    private void advanceTrailHp(long nowMs, double currentHp, double maxHp) {
        if (lastTrailTickMs == 0L) {
            lastTrailTickMs = nowMs;
            trailHp = Math.max(trailHp, currentHp);
            return;
        }
        long dtMs = Math.max(0L, nowMs - lastTrailTickMs);
        lastTrailTickMs = nowMs;
        if (trailHp <= currentHp) {
            trailHp = currentHp;
            return;
        }
        if (nowMs <= trailHoldUntilMs) {
            return;
        }
        double dtSec = dtMs / 1000.0;
        double decayRate = Math.max(50.0, maxHp * TRAIL_DECAY_FRACTION_PER_SEC);
        trailHp = Math.max(currentHp, trailHp - decayRate * dtSec);
    }

    private float rawShakeAt(long nowMs) {
        if (shakePeak <= 0.0f || shakeStartedAtMs <= 0L) {
            return 0.0f;
        }
        long elapsed = nowMs - shakeStartedAtMs;
        if (elapsed < 0L || elapsed >= SHAKE_DECAY_MS) {
            return 0.0f;
        }
        float remaining = 1.0f - (float) elapsed / (float) SHAKE_DECAY_MS;
        return shakePeak * remaining * remaining;
    }

    private double computeInterpAlpha(long nowMs) {
        if (interpDurationMs <= 0L) {
            return 1.0;
        }
        double raw = (double) (nowMs - lastSnapshotAtMs) / (double) interpDurationMs;
        return Math.clamp(raw, 0.0, 1.0);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static float lerpYaw(float a, float b, float t) {
        float diff = wrapDegrees(b - a);
        return normalizeYaw(a + diff * t);
    }

    private static float wrapDegrees(float deg) {
        float d = deg % 360.0f;
        if (d >= 180.0f) {
            d -= 360.0f;
        }
        if (d < -180.0f) {
            d += 360.0f;
        }
        return d;
    }

    private static float normalizeYaw(float deg) {
        float d = deg % 360.0f;
        return d < 0.0f ? d + 360.0f : d;
    }

    public record RenderSample(
            BossRenderSnapshot snapshot,
            double renderX,
            double renderY,
            double renderZ,
            float renderYawDeg,
            int motionId,
            int motionElapsedMs,
            int motionDurationMs,
            float motionProgress,
            double currentHp,
            double maxHp,
            double trailHp,
            double recentDamage,
            int phase,
            int flags,
            int eventSeq,
            boolean moltenIgnited,
            boolean weaponDragging,
            boolean staggerWindow,
            boolean slashBurst,
            long lastUpdateMs) {}
}
