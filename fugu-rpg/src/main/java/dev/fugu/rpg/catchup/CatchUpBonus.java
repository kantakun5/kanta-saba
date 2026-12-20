package dev.fugu.rpg.catchup;

import dev.fugu.rpg.LifetimeXpStore;
import java.util.List;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/** Gap, idle gate, and the integer bonus applied to XP and drop stacks. */
public final class CatchUpBonus {
    private final CatchUpSettings settings;
    private final IntSupplier serverDay;
    private final LifetimeXpStore lifetime;
    private final CatchUpLedger ledger;
    private final CatchUpActivity activity;
    private final LongSupplier clock;

    public CatchUpBonus(
            CatchUpSettings settings,
            IntSupplier serverDay,
            LifetimeXpStore lifetime,
            CatchUpLedger ledger,
            CatchUpActivity activity,
            LongSupplier clock) {
        this.settings = settings;
        this.serverDay = serverDay;
        this.lifetime = lifetime;
        this.ledger = ledger;
        this.activity = activity;
        this.clock = clock;
    }

    public CatchUpSettings settings() {
        return settings;
    }

    /** True only when both backing stores are present and healthy (strict load succeeded). */
    public boolean isHealthy() {
        return lifetime != null
                && ledger != null
                && lifetime.ensureHealthy()
                && ledger.ensureHealthy();
    }

    public long now() {
        return clock.getAsLong();
    }

    public void markActive(UUID id, long nowMillis) {
        activity.mark(id, nowMillis);
    }

    public void clearActive(UUID id) {
        activity.forget(id);
    }

    public boolean countsAsMove(double dx, double dy, double dz) {
        return CatchUpActivity.movedEnough(dx, dy, dz, settings.moveBlocks());
    }

    public Snapshot snapshot(UUID id) {
        return snapshot(id, now());
    }

    public Snapshot snapshot(UUID id, long nowMillis) {
        int day = Math.max(1, serverDay.getAsInt());
        long expected =
                CatchUpMath.expectedXp(day, settings.graceDays(), settings.xpPerServerDay());
        long progress = CatchUpMath.progress(lifetime.get(id), ledger.get(id));
        double fraction =
                settings.enabled()
                        ? CatchUpMath.bonusFraction(progress, expected, settings.maxBonusPercent())
                        : 0d;
        return new Snapshot(progress, expected, fraction, settings.enabled(), activity.active(id, nowMillis));
    }

    public List<String> lines(UUID id) {
        Snapshot s = snapshot(id);
        return CatchUpTexts.lines(
                s.enabled,
                s.progressXp,
                s.expectedXp,
                s.fraction,
                s.active,
                settings.mobDamageReduction());
    }

    /**
     * Damage from a mob after the catch-up cut. Callers pass only mob hits. Idle players and a
     * disabled cut keep {@code damage}.
     */
    public double scaleMobDamage(UUID id, double damage, long nowMillis) {
        if (!(damage > 0d) || Double.isNaN(damage)) {
            return damage;
        }
        if (!settings.mobDamageReduction() || !settings.enabled() || !activity.active(id, nowMillis)) {
            return damage;
        }
        return CatchUpMath.reducedMobDamage(damage, snapshot(id, nowMillis).fraction);
    }

    /** XP the player should receive. Idle or caught-up players keep {@code base}. */
    public int applyXp(UUID id, int base, long nowMillis, double roll) {
        if (base <= 0 || !settings.enabled() || !activity.active(id, nowMillis)) {
            return Math.max(0, base);
        }
        int extra = CatchUpMath.extraCount(base, snapshot(id, nowMillis).fraction, roll);
        if (extra <= 0) {
            return base;
        }
        if (base > Integer.MAX_VALUE - extra) {
            return Integer.MAX_VALUE;
        }
        return base + extra;
    }

    /** Extra counts aligned with {@code amounts}. Empty when the bonus does not apply. */
    public int[] extraCounts(UUID id, int[] amounts, long nowMillis, double[] rolls) {
        int[] out = new int[amounts.length];
        if (!settings.enabled() || !activity.active(id, nowMillis)) {
            return out;
        }
        double fraction = snapshot(id, nowMillis).fraction;
        if (fraction <= 0d) {
            return out;
        }
        for (int i = 0; i < amounts.length; i++) {
            double roll = rolls != null && i < rolls.length ? rolls[i] : 0d;
            out[i] = CatchUpMath.extraCount(amounts[i], fraction, roll);
        }
        return out;
    }

    /** Base dropped XP, counted even while idle so an unattended farm still catches up. */
    public void creditKill(UUID id, int baseDroppedExp) {
        if (!settings.enabled() || baseDroppedExp <= 0) {
            return;
        }
        ledger.add(id, baseDroppedExp);
    }

    /**
     * B-305 aligned update of both stores. Returns {@code true} only when both stores were
     * healthy beforehand ({@link #isHealthy()}) and both saves succeeded; on any failure the
     * in-memory values of both stores are rolled back to their previous existence/value and
     * {@code false} is returned. A store already persisted in this call is restored by a
     * compensating save; if that compensating save also fails, {@code lifetime} is marked
     * degraded (protection mode: {@code loadedSuccessfully=false}, {@code loadGeneration=0},
     * SEVERE log) so subsequent writes are suppressed instead of silently diverging or
     * overwriting the piecemeal-persisted state.
     */
    public synchronized boolean trySetProgress(UUID id, long xp) {
        if (id == null || !isHealthy()) {
            return false;
        }
        long value = Math.max(0L, xp);
        boolean lifetimeExisted = lifetime.known(id);
        long lifetimeOld = lifetime.get(id);
        boolean ledgerExisted = ledger.known(id);
        long ledgerOld = ledger.get(id);
        lifetime.set(id, value);
        ledger.set(id, value);
        boolean lifetimeSaved = lifetime.trySave();
        if (lifetimeSaved && ledger.trySave()) {
            return true;
        }
        if (lifetimeExisted) {
            lifetime.set(id, lifetimeOld);
        } else {
            lifetime.remove(id);
        }
        if (lifetimeSaved) {
            // Compensating save so disk does not diverge from the rolled-back memory.
            boolean compensated = lifetime.trySave();
            if (!compensated) {
                lifetime.markDegraded(
                        "Compensating rollback save failed in CatchUpBonus.trySetProgress for "
                                + id);
            }
        }
        if (ledgerExisted) {
            ledger.set(id, ledgerOld);
        } else {
            ledger.remove(id);
        }
        return false;
    }

    /** Ops/smoke. Aligns lifetime XP and kill credit, then saves both. */
    public void setProgress(UUID id, long xp) {
        trySetProgress(id, xp);
    }

    public void save() {
        ledger.save();
    }

    public static final class Snapshot {
        public final long progressXp;
        public final long expectedXp;
        public final double fraction;
        public final boolean enabled;
        public final boolean active;

        public Snapshot(long progressXp, long expectedXp, double fraction, boolean enabled, boolean active) {
            this.progressXp = progressXp;
            this.expectedXp = expectedXp;
            this.fraction = fraction;
            this.enabled = enabled;
            this.active = active;
        }
    }
}
