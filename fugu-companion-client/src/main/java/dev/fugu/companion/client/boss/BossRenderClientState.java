package dev.fugu.companion.client.boss;

import java.util.Optional;
import java.util.UUID;

/**
 * Thread-safe client state holder for the custom 144fps boss renderer and HUD.
 * Smoothly interpolates 10Hz server snapshots, tracks Soulslike delayed HP trail and
 * 3.5-second cumulative hit damage, decays camera shake with distance attenuation,
 * and provides O(1) lock-free world entity suppression.
 *
 * <p>Position interpolation is cubic Hermite between successive snapshots: the segment
 * endpoints are the snapshot positions, the end tangent is the segment-average velocity
 * and the start tangent is the velocity arriving from the previous segment, which keeps
 * velocity continuous across snapshot boundaries while lunges/leaps stay smooth. The
 * hermite result is clamped to each axis' segment bounds, so a sudden stop or reversal
 * can never overshoot past the target snapshot (no ice-slide). For the first segment
 * after a spawn both tangents equal the segment velocity, reducing exactly to the
 * legacy linear interpolation.
 *
 * <p>Protocol-v2 extras: stance meter accessors, a 320ms parry-flash decay (with a
 * 200ms hitstop window) triggered on the rising edge of {@code FLAG_PARRY_FLASH}, and a
 * 180ms hit-flinch decay triggered by an HP drop or {@code FLAG_HIT_FLINCH}.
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

    /** Parry flash overlay decay window (alpha 1 -> 0). */
    public static final long PARRY_FLASH_DECAY_MS = 320L;
    /** Alias for {@link #PARRY_FLASH_DECAY_MS}. */
    public static final long PARRY_FLASH_MS = PARRY_FLASH_DECAY_MS;
    /** Client hitstop window after a parry flash edge (also usable as a freeze-frame FX). */
    public static final long PARRY_HITSTOP_MS = 200L;
    /** Hit-flinch overlay decay window (alpha 1 -> 0). */
    public static final long HIT_FLINCH_DECAY_MS = 180L;
    /** Alias for {@link #HIT_FLINCH_DECAY_MS}. */
    public static final long HIT_FLINCH_MS = HIT_FLINCH_DECAY_MS;

    /**
     * Stance-break duration shown by the remaining-ratio gauge (3s). Must stay in
     * sync with the server's {@code AshvaldStanceTracker.STAGGER_DURATION_MS} (3000ms),
     * otherwise the gauge drains slower than the actual stagger window.
     */
    public static final long STANCE_BREAK_DURATION_MS = 3_000L;
    /** Stance-break center-banner window: 140ms fade-in, hold to 1400ms, fade out to 2000ms. */
    public static final long STANCE_BREAK_BANNER_MS = 2_000L;
    /** Parry center-banner window: 90ms fade-in, hold to 650ms, fade out to 950ms. */
    public static final long PARRY_BANNER_MS = 950L;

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

    // Hermite tangents (blocks/sec, deg/sec) for the in-flight segment.
    private double startVelX;
    private double startVelY;
    private double startVelZ;
    private double endVelX;
    private double endVelY;
    private double endVelZ;
    private float startYawVelDegPerSec;
    private float endYawVelDegPerSec;

    private double trailHp;
    private long trailHoldUntilMs;
    private long lastTrailTickMs;

    private double recentDamage;
    private long lastHitAtMs;

    private float shakePeak;
    private long shakeStartedAtMs;
    private int lastEventSeq = Integer.MIN_VALUE;

    // Rising-edge stamps (ms); -1 = never triggered. Kept separate from lastHitAtMs
    // whose 0 sentinel is part of the legacy recent-damage window logic.
    private long parryFlashAtMs = -1L;
    private long hitFlinchFlagAtMs = -1L;
    private long damageFlinchAtMs = -1L;
    /** Rising-edge stamp of the current stance break; -1 while not broken. */
    private long stanceBrokenAtMs = -1L;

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

    /** Current stance meter value; {@code 0} when absent (v1) or non-finite. */
    public synchronized float stance() {
        return latest == null ? 0.0f : sanitizeStance(latest.stance());
    }

    /** Current stance meter maximum; {@code 0} when absent (v1) or non-finite. */
    public synchronized float maxStance() {
        return latest == null ? 0.0f : sanitizeStance(latest.maxStance());
    }

    /** Stance fill in {@code [0, 1]}; {@code 0} when no meter is active. */
    public synchronized float stanceRatio() {
        return latest == null ? 0.0f : latest.stanceRatio();
    }

    /**
     * True when the boss is stance-broken: either the wire flag is set or the
     * stance meter has filled completely ({@code stance >= maxStance > 0}).
     */
    public synchronized boolean isStanceBroken() {
        if (latest == null || !latest.active()) {
            return false;
        }
        if (latest.isStanceBroken()) {
            return true;
        }
        float max = maxStance();
        return max > 0.0f && stance() >= max;
    }

    /**
     * Remaining stance-break gauge in {@code [0, 1]}: drains linearly over
     * {@link #STANCE_BREAK_DURATION_MS} from the break's rising edge.
     * {@code 0} while not stance-broken (or before any break was stamped).
     */
    public synchronized float stanceBreakRemainingRatio(long nowMs) {
        if (!isStanceBroken() || stanceBrokenAtMs < 0L) {
            return 0.0f;
        }
        return Math.clamp(
                1.0f - (float) (nowMs - stanceBrokenAtMs) / (float) STANCE_BREAK_DURATION_MS,
                0.0f,
                1.0f);
    }

    /**
     * Stance-break center-banner alpha: 140ms linear fade-in, hold at 1.0
     * until 1400ms, then linear fade-out over 600ms to 0 at
     * {@link #STANCE_BREAK_BANNER_MS}.
     */
    public synchronized float stanceBreakBannerAlpha(long nowMs) {
        if (stanceBrokenAtMs < 0L || !isActive()) {
            return 0.0f;
        }
        long elapsed = nowMs - stanceBrokenAtMs;
        if (elapsed < 0L || elapsed >= STANCE_BREAK_BANNER_MS) {
            return 0.0f;
        }
        if (elapsed < 140L) {
            return (float) elapsed / 140.0f;
        }
        if (elapsed < 1400L) {
            return 1.0f;
        }
        return Math.clamp((float) (STANCE_BREAK_BANNER_MS - elapsed) / 600.0f, 0.0f, 1.0f);
    }

    /**
     * Parry center-banner alpha: 90ms linear fade-in, hold at 1.0 until
     * 650ms, then linear fade-out over 300ms to 0 at {@link #PARRY_BANNER_MS}.
     */
    public synchronized float parryBannerAlpha(long nowMs) {
        if (parryFlashAtMs < 0L || !isActive()) {
            return 0.0f;
        }
        long elapsed = nowMs - parryFlashAtMs;
        if (elapsed < 0L || elapsed >= PARRY_BANNER_MS) {
            return 0.0f;
        }
        if (elapsed < 90L) {
            return (float) elapsed / 90.0f;
        }
        if (elapsed < 650L) {
            return 1.0f;
        }
        return Math.clamp((float) (PARRY_BANNER_MS - elapsed) / 300.0f, 0.0f, 1.0f);
    }

    /** Wire-flag or filled-meter stance-break test for an incoming snapshot. */
    private static boolean isSnapshotStanceBroken(BossRenderSnapshot snapshot) {
        if (snapshot.isStanceBroken()) {
            return true;
        }
        float max = sanitizeStance(snapshot.maxStance());
        return max > 0.0f && sanitizeStance(snapshot.stance()) >= max;
    }

    /** Parry flash alpha: 1 at the {@code FLAG_PARRY_FLASH} rising edge, decaying to 0 over 320ms. */
    public synchronized float parryFlashAlpha(long nowMs) {
        return decayAlpha(parryFlashAtMs, nowMs, PARRY_FLASH_DECAY_MS);
    }

    /**
     * Remaining client hitstop time after a parry flash edge, up to {@link #PARRY_HITSTOP_MS}.
     * Returns {@code 0} once the 200ms window has elapsed (or before any parry).
     */
    public synchronized long parryHitstopRemainingMs(long nowMs) {
        if (parryFlashAtMs < 0L) {
            return 0L;
        }
        long elapsed = nowMs - parryFlashAtMs;
        if (elapsed < 0L || elapsed >= PARRY_HITSTOP_MS) {
            return 0L;
        }
        return PARRY_HITSTOP_MS - elapsed;
    }

    /**
     * Hit-flinch alpha: 1 at the most recent HP drop (or {@code FLAG_HIT_FLINCH} rising
     * edge), decaying to 0 over 180ms.
     */
    public synchronized float hitFlinchAlpha(long nowMs) {
        return Math.max(
                decayAlpha(hitFlinchFlagAtMs, nowMs, HIT_FLINCH_DECAY_MS),
                decayAlpha(damageFlinchAtMs, nowMs, HIT_FLINCH_DECAY_MS));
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
        // Capture rising-edge baselines before mutating any state.
        boolean sameUuidForEdge =
                snapshot != null
                        && snapshot.entityUuid() != null
                        && latest != null
                        && latest.active()
                        && snapshot.entityUuid().equals(latest.entityUuid());
        boolean prevParryFlash = sameUuidForEdge && latest.isParryFlash();
        boolean prevHitFlinch = sameUuidForEdge && latest.isHitFlinch();
        boolean prevStanceBroken = sameUuidForEdge && isStanceBroken();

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
            this.startVelX = 0.0;
            this.startVelY = 0.0;
            this.startVelZ = 0.0;
            this.endVelX = 0.0;
            this.endVelY = 0.0;
            this.endVelZ = 0.0;
            this.startYawVelDegPerSec = 0.0f;
            this.endYawVelDegPerSec = 0.0f;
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
            // A different entity must never inherit the previous boss's transient
            // flash stamps: a parry/hit-flinch decay still in flight (or a stance
            // break) from the old entity would otherwise bleed onto the new one.
            // The rising-edge stamps below re-stamp from nowMs when the fresh
            // snapshot itself carries the flag, so only stale stamps are wiped.
            this.parryFlashAtMs = -1L;
            this.hitFlinchFlagAtMs = -1L;
            this.damageFlinchAtMs = -1L;
            this.stanceBrokenAtMs = -1L;
        } else {
            // Advance current interpolated position + velocity as the seamless
            // start of the next Hermite segment (144fps continuity).
            double alpha = computeInterpAlpha(nowMs);
            double oldDurSec = Math.max(1L, this.interpDurationMs) / 1000.0;
            double curX = hermiteAxis(prevX, targetX, startVelX, endVelX, oldDurSec, alpha);
            double curY = hermiteAxis(prevY, targetY, startVelY, endVelY, oldDurSec, alpha);
            double curZ = hermiteAxis(prevZ, targetZ, startVelZ, endVelZ, oldDurSec, alpha);
            float curYawU = hermiteYawRaw(alpha);
            float curYaw = normalizeYaw(curYawU);
            double curVelX = hermiteDerivative(prevX, targetX, startVelX, endVelX, oldDurSec, alpha);
            double curVelY = hermiteDerivative(prevY, targetY, startVelY, endVelY, oldDurSec, alpha);
            double curVelZ = hermiteDerivative(prevZ, targetZ, startVelZ, endVelZ, oldDurSec, alpha);
            float curYawVel = hermiteYawDerivative(alpha);
            // A stationary previous segment (spawn point, or an already-stopped boss)
            // carries no meaningful incoming velocity: seeding the new segment with
            // the segment-average velocity instead keeps the motion purely linear
            // rather than easing in from a phantom standstill.
            double oldTravelX = targetX - prevX;
            double oldTravelY = targetY - prevY;
            double oldTravelZ = targetZ - prevZ;
            boolean oldStationary =
                    (oldTravelX * oldTravelX + oldTravelY * oldTravelY + oldTravelZ * oldTravelZ) < 1e-18;
            boolean oldYawStationary = Math.abs(wrapDegrees(targetYawDeg - prevYawDeg)) < 1e-6f;

            long elapsed = Math.max(0L, nowMs - this.lastSnapshotAtMs);
            if (elapsed > 0L) {
                this.interpDurationMs = Math.clamp(elapsed, MIN_INTERP_MS, MAX_INTERP_MS);
            }
            double newDurSec = Math.max(1L, this.interpDurationMs) / 1000.0;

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

            if (snap) {
                this.startVelX = 0.0;
                this.startVelY = 0.0;
                this.startVelZ = 0.0;
                this.endVelX = 0.0;
                this.endVelY = 0.0;
                this.endVelZ = 0.0;
                this.startYawVelDegPerSec = 0.0f;
                this.endYawVelDegPerSec = 0.0f;
            } else {
                double avgVelX = dx / newDurSec;
                double avgVelY = dy / newDurSec;
                double avgVelZ = dz / newDurSec;
                if (oldStationary) {
                    this.startVelX = avgVelX;
                    this.startVelY = avgVelY;
                    this.startVelZ = avgVelZ;
                } else {
                    double[] start = capStartVelocity(curVelX, curVelY, curVelZ, avgVelX, avgVelY, avgVelZ);
                    this.startVelX = start[0];
                    this.startVelY = start[1];
                    this.startVelZ = start[2];
                }
                this.endVelX = avgVelX;
                this.endVelY = avgVelY;
                this.endVelZ = avgVelZ;

                float yawDelta = wrapDegrees(this.targetYawDeg - curYaw);
                float avgYawVel = (float) (yawDelta / newDurSec);
                this.startYawVelDegPerSec =
                        oldYawStationary ? avgYawVel : capStartYawVelocity(curYawVel, avgYawVel);
                this.endYawVelDegPerSec = avgYawVel;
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
                this.damageFlinchAtMs = nowMs;
                this.trailHp = Math.max(this.trailHp, prevHp);
                this.trailHoldUntilMs = nowMs + TRAIL_HOLD_MS;
            } else if (nextHp > prevHp + 1e-6) {
                this.trailHp = Math.max(this.trailHp, nextHp);
            }
        }

        // Rising-edge stamps for the transient v2 flashes (after the branch resets
        // above, so a fresh entity carrying the flag still stamps with nowMs).
        if (snapshot.isParryFlash() && !prevParryFlash) {
            this.parryFlashAtMs = nowMs;
        }
        if (snapshot.isHitFlinch() && !prevHitFlinch) {
            this.hitFlinchFlagAtMs = nowMs;
        }
        // Stance-break edge stamp: rising edge (wire flag or a filled meter)
        // records nowMs, resolution clears it, a held break keeps the stamp.
        boolean nowStanceBroken = isSnapshotStanceBroken(snapshot);
        if (nowStanceBroken && !prevStanceBroken) {
            this.stanceBrokenAtMs = nowMs;
        } else if (!nowStanceBroken) {
            this.stanceBrokenAtMs = -1L;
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
        this.startVelX = 0.0;
        this.startVelY = 0.0;
        this.startVelZ = 0.0;
        this.endVelX = 0.0;
        this.endVelY = 0.0;
        this.endVelZ = 0.0;
        this.startYawVelDegPerSec = 0.0f;
        this.endYawVelDegPerSec = 0.0f;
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
        this.parryFlashAtMs = -1L;
        this.hitFlinchFlagAtMs = -1L;
        this.damageFlinchAtMs = -1L;
        this.stanceBrokenAtMs = -1L;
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
        double durSec = Math.max(1L, interpDurationMs) / 1000.0;
        double rx = hermiteAxis(prevX, targetX, startVelX, endVelX, durSec, alpha);
        double ry = hermiteAxis(prevY, targetY, startVelY, endVelY, durSec, alpha);
        double rz = hermiteAxis(prevZ, targetZ, startVelZ, endVelZ, durSec, alpha);
        float rYaw = normalizeYaw(hermiteYawRaw(alpha));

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

    /** Cubic Hermite on one axis, clamped to the segment bounds (never overshoots). */
    private static double hermiteAxis(double p0, double p1, double v0, double v1, double durSec, double u) {
        if (durSec <= 0.0 || !Double.isFinite(durSec)) {
            return lerp(p0, p1, u);
        }
        double u2 = u * u;
        double u3 = u2 * u;
        double h00 = 2.0 * u3 - 3.0 * u2 + 1.0;
        double h10 = u3 - 2.0 * u2 + u;
        double h01 = -2.0 * u3 + 3.0 * u2;
        double h11 = u3 - u2;
        double raw = h00 * p0 + h10 * durSec * v0 + h01 * p1 + h11 * durSec * v1;
        double lo = Math.min(p0, p1);
        double hi = Math.max(p0, p1);
        return Math.clamp(raw, lo, hi);
    }

    /** Hermite velocity (per second) at normalized {@code u} on one axis. */
    private static double hermiteDerivative(double p0, double p1, double v0, double v1, double durSec, double u) {
        if (durSec <= 0.0 || !Double.isFinite(durSec)) {
            return 0.0;
        }
        double u2 = u * u;
        double dh00 = 6.0 * u2 - 6.0 * u;
        double dh10 = 3.0 * u2 - 4.0 * u + 1.0;
        double dh01 = -6.0 * u2 + 6.0 * u;
        double dh11 = 3.0 * u2 - 2.0 * u;
        double dpDu = dh00 * p0 + dh10 * durSec * v0 + dh01 * p1 + dh11 * durSec * v1;
        return dpDu / durSec;
    }

    /** Unwrapped Hermite yaw for the in-flight segment (shortest-arc end point). */
    private float hermiteYawRaw(double u) {
        float p0 = prevYawDeg;
        float delta = wrapDegrees(targetYawDeg - prevYawDeg);
        float p1 = p0 + delta;
        double durSec = Math.max(1L, interpDurationMs) / 1000.0;
        double raw = hermiteAxis(p0, p1, startYawVelDegPerSec, endYawVelDegPerSec, durSec, u);
        return (float) raw;
    }

    private float hermiteYawDerivative(double u) {
        float p0 = prevYawDeg;
        float delta = wrapDegrees(targetYawDeg - prevYawDeg);
        float p1 = p0 + delta;
        double durSec = Math.max(1L, interpDurationMs) / 1000.0;
        return (float) hermiteDerivative(p0, p1, startYawVelDegPerSec, endYawVelDegPerSec, durSec, u);
    }

    /**
     * Caps the velocity arriving into a new segment so it cannot blast past the new
     * target: a boss that suddenly stops/reverses loses most of its incoming speed
     * (anti ice-slide), while steady fast motion keeps its velocity continuity.
     */
    private static double[] capStartVelocity(
            double inX, double inY, double inZ, double avgX, double avgY, double avgZ) {
        double avgLen = Math.sqrt(avgX * avgX + avgY * avgY + avgZ * avgZ);
        if (avgLen < 1e-9 || !Double.isFinite(avgLen)) {
            return new double[] {0.0, 0.0, 0.0};
        }
        double scale = 1.0;
        double dot = inX * avgX + inY * avgY + inZ * avgZ;
        if (dot < 0.0) {
            scale *= 0.25;
        }
        double inLen = Math.sqrt(inX * inX + inY * inY + inZ * inZ) * scale;
        double maxLen = 2.5 * avgLen;
        if (inLen > maxLen && inLen > 0.0) {
            scale *= maxLen / inLen;
        }
        return new double[] {
            sanitizeVelocity(inX * scale), sanitizeVelocity(inY * scale), sanitizeVelocity(inZ * scale)
        };
    }

    private static float capStartYawVelocity(float incomingDegPerSec, float avgDegPerSec) {
        if (!Float.isFinite(incomingDegPerSec) || !Float.isFinite(avgDegPerSec) || Math.abs(avgDegPerSec) < 1e-6f) {
            return 0.0f;
        }
        float scale = 1.0f;
        if (incomingDegPerSec * avgDegPerSec < 0.0f) {
            scale *= 0.25f;
        }
        float capped = incomingDegPerSec * scale;
        float maxAbs = 2.5f * Math.abs(avgDegPerSec);
        return Math.clamp(capped, -maxAbs, maxAbs);
    }

    private static double sanitizeVelocity(double v) {
        return Double.isFinite(v) ? v : 0.0;
    }

    private static float sanitizeStance(float v) {
        return Float.isFinite(v) ? Math.max(0.0f, v) : 0.0f;
    }

    private static float decayAlpha(long stampMs, long nowMs, long durationMs) {
        if (stampMs < 0L || durationMs <= 0L) {
            return 0.0f;
        }
        long elapsed = nowMs - stampMs;
        if (elapsed < 0L || elapsed >= durationMs) {
            return 0.0f;
        }
        return 1.0f - (float) elapsed / (float) durationMs;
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
