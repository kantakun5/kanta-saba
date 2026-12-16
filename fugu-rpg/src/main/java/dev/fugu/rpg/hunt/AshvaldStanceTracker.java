package dev.fugu.rpg.hunt;

/**
 * Pure-Java stance (体勢) tracker for Ashvald. No Bukkit dependency so it can be
 * unit-tested with synthetic timestamps.体勢が 0 に到達すると体勢崩し
 * (stagger) が 3 秒だけ発火し、その間は二重発火しない。
 */
public final class AshvaldStanceTracker {
    public static final double PHASE1_MAX_STANCE = 100.0;
    public static final double PHASE2_MAX_STANCE = 120.0;
    public static final double JUST_DODGE_STANCE_DAMAGE = 40.0;
    public static final double HIT_STANCE_MIN = 5.0;
    public static final double HIT_STANCE_MAX = 12.0;
    public static final long STAGGER_DURATION_MS = 3_000L;
    public static final double STAGGER_DAMAGE_MULTIPLIER = 1.5d;
    public static final long REGEN_DELAY_MS = 8_000L;
    public static final double REGEN_PER_SEC = 8.0d;

    /** Raw damage at (or above) which a normal hit deals {@link #HIT_STANCE_MAX} stance damage. */
    static final double HEAVY_HIT_REFERENCE_DAMAGE = 20.0d;

    private double maxStance = PHASE1_MAX_STANCE;
    private double currentStance = PHASE1_MAX_STANCE;
    private boolean staggered;
    private long staggerUntilMs;
    private long lastDamageMs = Long.MIN_VALUE;
    private long lastTickMs = Long.MIN_VALUE;

    public AshvaldStanceTracker() {}

    public AshvaldStanceTracker(int phase) {
        onPhaseChange(phase);
        currentStance = maxStance;
    }

    public void onPhaseChange(int phase) {
        maxStance = phase >= 2 ? PHASE2_MAX_STANCE : PHASE1_MAX_STANCE;
        if (currentStance > maxStance) {
            currentStance = maxStance;
        }
    }

    /**
     * Applies stance damage from a normal player hit, scaled linearly from
     * {@link #HIT_STANCE_MIN} (any positive hit) to {@link #HIT_STANCE_MAX}
     * at {@link #HEAVY_HIT_REFERENCE_DAMAGE} raw damage.
     *
     * @return true only on the hit that newly breaks stance (reaches 0)
     */
    public boolean applyHitDamage(double rawDamage, long nowMs) {
        if (isStaggered(nowMs)) {
            return false;
        }
        if (!Double.isFinite(rawDamage) || rawDamage <= 0.0d) {
            return false;
        }
        double ratio = Math.max(0.0d, Math.min(1.0d, rawDamage / HEAVY_HIT_REFERENCE_DAMAGE));
        double stanceDamage = HIT_STANCE_MIN + (HIT_STANCE_MAX - HIT_STANCE_MIN) * ratio;
        return applyStanceDamage(stanceDamage, nowMs);
    }

    /**
     * Applies the fixed just-dodge parry stance damage.
     *
     * @return true only on the parry that newly breaks stance (reaches 0)
     */
    public boolean applyJustDodgeParry(long nowMs) {
        if (isStaggered(nowMs)) {
            return false;
        }
        return applyStanceDamage(JUST_DODGE_STANCE_DAMAGE, nowMs);
    }

    private boolean applyStanceDamage(double stanceDamage, long nowMs) {
        currentStance = Math.max(0.0d, currentStance - stanceDamage);
        lastDamageMs = nowMs;
        lastTickMs = nowMs;
        if (currentStance <= 0.0d) {
            currentStance = 0.0d;
            staggered = true;
            staggerUntilMs = nowMs + STAGGER_DURATION_MS;
            return true;
        }
        return false;
    }

    /**
     * Advances regeneration / stagger expiry. After {@link #REGEN_DELAY_MS}
     * without taking stance damage, stance regenerates at
     * {@link #REGEN_PER_SEC} per second up to the phase maximum. When the
     * stagger window ends, stance is fully restored.
     */
    public void tick(long nowMs) {
        if (expireStaggerIfNeeded(nowMs)) {
            return;
        }
        if (staggered) {
            lastTickMs = nowMs;
            return;
        }
        if (lastDamageMs == Long.MIN_VALUE || lastTickMs == Long.MIN_VALUE) {
            lastTickMs = nowMs;
            return;
        }
        long deltaMs = nowMs - lastTickMs;
        if (deltaMs <= 0L) {
            lastTickMs = nowMs;
            return;
        }
        long idleMs = nowMs - lastDamageMs;
        if (idleMs > REGEN_DELAY_MS) {
            long regenMs = Math.min(deltaMs, idleMs - REGEN_DELAY_MS);
            currentStance = Math.min(maxStance, currentStance + REGEN_PER_SEC * (regenMs / 1000.0d));
        }
        lastTickMs = nowMs;
    }

    public boolean isStaggered(long nowMs) {
        if (!staggered) {
            return false;
        }
        if (expireStaggerIfNeeded(nowMs)) {
            return false;
        }
        return true;
    }

    public double damageMultiplier(long nowMs) {
        return isStaggered(nowMs) ? STAGGER_DAMAGE_MULTIPLIER : 1.0d;
    }

    public double currentStance() {
        return currentStance;
    }

    public double maxStance() {
        return maxStance;
    }

    private boolean expireStaggerIfNeeded(long nowMs) {
        if (!staggered || nowMs < staggerUntilMs) {
            return false;
        }
        staggered = false;
        currentStance = maxStance;
        lastDamageMs = nowMs;
        lastTickMs = nowMs;
        return true;
    }
}
