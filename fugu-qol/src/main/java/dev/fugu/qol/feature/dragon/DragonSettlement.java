package dev.fugu.qol.feature.dragon;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Single settlement state machine for one dragon encounter (§4.4 (1)).
 *
 * <p>Accounting separates {@code settledAccountingHp} (the last settled accounting HP) from
 * {@code clampedLiveHp} (the live HP re-read). Healing is accounted exactly once: either through
 * {@code EntityRegainHealthEvent} ({@link #onRegainHealth}) which settles the pending hit first and
 * advances {@code settledAccountingHp} by the applied heal, or through the tick-end residual in
 * {@link #settleTickEnd} for unexplained increases. Tick-end residual accounting is fully suppressed
 * while {@code dyingPendingConfirm || dyingPhaseEntered} (§4.4), and after a confirmed DYING entry
 * {@code settledAccountingHp == 0.0} while {@code clampedLiveHp == 1.0}.
 *
 * <p>Identities (both with {@code ε = 1e-4}): {@code gross == player + unknown + unexplained} where
 * {@code gross} is derived from those three buckets, and {@code gross - total_healing == initial - final}.
 *
 * <p>All methods are synchronized; in production they are called on the main thread only.
 */
public final class DragonSettlement {

    public static final double EPS = 1e-4;

    public enum AttributionKind {
        PLAYER,
        UNKNOWN_NON_PLAYER
    }

    /** A confirmed (settled) damage row; {@code hit_seq} is gapless per encounter. */
    public record HitRecord(
            String encounterId,
            long hitSeq,
            UUID actorUuid,
            AttributionKind kind,
            double rawFinalDamage,
            double effectiveHpDrop,
            long tick,
            String cause) {}

    public record CrystalRecord(UUID crystalUuid, UUID actorUuid, AttributionKind kind, long tick) {}

    /** Result of one tick-end settlement; {@code suppressedByDying} marks the DYING suppression. */
    public record TickEndResult(
            boolean suppressedByDying, HitRecord settledHit, double residualHealingApplied, double residualUnexplainedApplied) {}

    /** Internal pending hit. {@code eventRef} is compared by reference identity only (§4.4 condition ④). */
    private static final class PendingHit {
        // Mutable only for same-tick crystal chain attribution (retroactivelyAttributeCrystal).
        UUID actorUuid;
        AttributionKind kind;
        final double rawFinalDamage;
        final double beforeTotal;
        final double afterTotal;
        final double absorptionAfter;
        final long tick;
        final String cause;
        final Object eventRef;

        PendingHit(UUID actorUuid, AttributionKind kind, double rawFinalDamage, double beforeTotal, double afterTotal,
                double absorptionAfter, long tick, String cause, Object eventRef) {
            this.actorUuid = actorUuid;
            this.kind = kind;
            this.rawFinalDamage = rawFinalDamage;
            this.beforeTotal = beforeTotal;
            this.afterTotal = afterTotal;
            this.absorptionAfter = absorptionAfter;
            this.tick = tick;
            this.cause = cause;
            this.eventRef = eventRef;
        }
    }

    private final String encounterId;
    private final UUID dragonUuid;
    private final UUID worldUuid;
    private final long bootGen;
    private final double initialHp;
    private final double maxHealth;
    private final long startedMs;

    private double settledAccountingHp;
    private double clampedLiveHp;
    private double finalHp;
    private boolean dyingPendingConfirm;
    private boolean dyingPhaseEntered;
    private boolean remainingOneAfterFailedDying;
    private boolean deathSettled;
    private PendingHit pendingHit;
    private long settledHitSeq;
    private double totalHealing;
    private double attributedPlayerDamageTotal;
    private double unknownNonPlayerDamageTotal;
    private double unexplainedHpDrop;

    private final List<HitRecord> hits = new ArrayList<>();
    /** Settled {@code hit_seq}s rewritten by same-tick crystal chain attribution (latest value per seq). */
    private final List<HitRecord> retroactivelyAttributedHits = new ArrayList<>();
    private final List<CrystalRecord> crystals = new ArrayList<>();
    private final Map<UUID, CrystalRecord> crystalByUuid = new HashMap<>();
    private final Map<Long, List<CrystalRecord>> crystalBufferByTick = new HashMap<>();

    public DragonSettlement(
            String encounterId, UUID dragonUuid, UUID worldUuid, long bootGen, double initialHp, double maxHealth, long startedMs) {
        this.encounterId = Objects.requireNonNull(encounterId, "encounterId");
        this.dragonUuid = Objects.requireNonNull(dragonUuid, "dragonUuid");
        this.worldUuid = Objects.requireNonNull(worldUuid, "worldUuid");
        this.bootGen = bootGen;
        if (!Double.isFinite(initialHp) || initialHp < 0.0 || !Double.isFinite(maxHealth) || maxHealth <= 0.0) {
            throw new IllegalArgumentException("invalid initial/max hp: " + initialHp + "/" + maxHealth);
        }
        this.initialHp = initialHp;
        this.maxHealth = maxHealth;
        this.startedMs = startedMs;
        this.settledAccountingHp = initialHp;
        this.clampedLiveHp = initialHp;
        this.finalHp = initialHp;
    }

    // ---- damage ingress ----

    /**
     * Buffers a damage event as {@code pendingHit}. Any previous pending hit is settled first with its
     * captured post-damage total, and the accounting HP is synchronised to {@code beforeTotal}:
     * an unexplained increase is healing (tick-end residual semantics), an unexplained decrease is
     * {@code unexplained_hp_drop} (e.g. damage while unloaded).
     *
     * <p>A {@code null} actor is resolved against the same-tick crystal buffer: a crystal broken in
     * the same tick attributes its feedback/explosion damage to the crystal destroyer (§4.4).
     */
    public synchronized void bufferDamage(
            UUID actorOrNull, double rawFinalDamage, double beforeTotal, double afterTotal,
            double absorptionAfter, long tick, Object eventRef, String cause) {
        settlePendingCaptured();
        if (beforeTotal > settledAccountingHp + EPS) {
            double heal = beforeTotal - settledAccountingHp;
            totalHealing += heal;
            settledAccountingHp = beforeTotal;
        } else if (beforeTotal < settledAccountingHp - EPS) {
            unexplainedHpDrop += settledAccountingHp - beforeTotal;
            settledAccountingHp = beforeTotal;
        }
        UUID actor = actorOrNull;
        AttributionKind kind;
        if (actor != null) {
            kind = AttributionKind.PLAYER;
        } else {
            UUID crystalActor = null;
            for (CrystalRecord crystal : crystalBufferByTick.getOrDefault(tick, List.of())) {
                if (crystal.kind() == AttributionKind.PLAYER && crystal.actorUuid() != null) {
                    crystalActor = crystal.actorUuid();
                    break;
                }
            }
            if (crystalActor != null) {
                actor = crystalActor;
                kind = AttributionKind.PLAYER;
            } else {
                kind = AttributionKind.UNKNOWN_NON_PLAYER;
            }
        }
        pendingHit = new PendingHit(actor, kind, rawFinalDamage, beforeTotal, Math.max(0.0, afterTotal), absorptionAfter, tick,
                cause == null ? "" : cause, eventRef);
        clampedLiveHp = clampHp(afterTotal - absorptionAfter);
    }

    /**
     * Regain-health ingress: settle the pending hit first, then add the actually applied heal
     * {@code min(maxHealth - settledAccountingHp, amount)} to {@code total_healing} and advance the
     * accounting HP immediately, so the tick-end pass can never count the same heal twice.
     */
    public synchronized double onRegainHealth(double amount, double liveHpAfter, double absorptionAfter) {
        settlePendingCaptured();
        double applied = Math.min(maxHealth - settledAccountingHp, Math.max(0.0, amount));
        if (applied < 0.0) {
            applied = 0.0;
        }
        totalHealing += applied;
        settledAccountingHp += applied;
        clampedLiveHp = clampHp(liveHpAfter);
        finalHp = settledAccountingHp;
        return applied;
    }

    // ---- tick end ----

    /**
     * Tick-end settlement. While {@code dyingPendingConfirm || dyingPhaseEntered} the whole tick-end
     * accounting (pending settlement and residual healing) is suppressed; only {@code clampedLiveHp}
     * tracks the live HP. Otherwise the pending hit is settled and only the unexplained residual
     * increase above {@code settledAccountingHp + ε} is booked as healing (residual decrease is
     * unexplained drop).
     */
    public synchronized TickEndResult settleTickEnd(double liveHp, double absorption) {
        clampedLiveHp = clampHp(liveHp);
        if (dyingPendingConfirm || dyingPhaseEntered) {
            return new TickEndResult(true, null, 0.0, 0.0);
        }
        HitRecord settled = settlePendingCaptured();
        double liveTotal = Math.max(0.0, liveHp + absorption);
        double residualHeal = 0.0;
        double residualUnexplained = 0.0;
        if (liveTotal > settledAccountingHp + EPS) {
            residualHeal = liveTotal - settledAccountingHp;
            totalHealing += residualHeal;
            settledAccountingHp = liveTotal;
        } else if (liveTotal < settledAccountingHp - EPS) {
            residualUnexplained = settledAccountingHp - liveTotal;
            unexplainedHpDrop += residualUnexplained;
            settledAccountingHp = liveTotal;
        }
        finalHp = settledAccountingHp;
        return new TickEndResult(false, settled, residualHeal, residualUnexplained);
    }

    // ---- Phase.DYING ----

    /**
     * {@code EnderDragonChangePhaseEvent -> DYING} first detection. Deliberately bypasses the general
     * settlement (the pending hit is not consumed). Only the strict 4 conditions set
     * {@code dyingPendingConfirm}: ① pending hit from the current tick, ② {@code finalDamage >=
     * beforeTotal - ε}, ③ {@code liveHp <= 1.0 + ε}, ④ {@code lastDamageCause == pending.eventRef}
     * by reference identity (no cause loosening). On failure the pending hit is discarded and the
     * real drop down to {@code 1.0} becomes unexplained; the remaining {@code 1.0} is booked as
     * unexplained at death.
     */
    public synchronized boolean enterDying(long currentTick, double liveHp, Object lastDamageCauseRef) {
        if (dyingPhaseEntered) {
            return false;
        }
        if (dyingPendingConfirm) {
            return true;
        }
        PendingHit pending = pendingHit;
        boolean conditions = pending != null
                && pending.tick == currentTick
                && pending.rawFinalDamage >= pending.beforeTotal - EPS
                && liveHp <= 1.0 + EPS
                && lastDamageCauseRef == pending.eventRef;
        clampedLiveHp = clampHp(liveHp);
        if (conditions) {
            dyingPendingConfirm = true;
            return true;
        }
        failDyingEntry();
        return false;
    }

    /**
     * Next-tick re-confirmation. On a real {@code Phase.DYING} the full {@code beforeTotal} (including
     * the final {@code 1.0}) is attributed to the lethal hit exactly once, {@code settledAccountingHp}
     * becomes {@code 0.0} while {@code clampedLiveHp} stays {@code 1.0}, and the later {@code 1.0 -> 0.0}
     * transition is never double-counted.
     */
    public synchronized boolean confirmDying(boolean actualPhaseIsDying) {
        if (!dyingPendingConfirm) {
            return false;
        }
        if (!actualPhaseIsDying) {
            dyingPendingConfirm = false;
            failDyingEntry();
            return false;
        }
        dyingPendingConfirm = false;
        dyingPhaseEntered = true;
        if (pendingHit != null) {
            applyPendingWithAfter(0.0);
        }
        settledAccountingHp = 0.0;
        clampedLiveHp = 1.0;
        finalHp = 0.0;
        return true;
    }

    private void failDyingEntry() {
        if (pendingHit != null) {
            unexplainedHpDrop += Math.max(0.0, pendingHit.beforeTotal - 1.0);
            pendingHit = null;
        } else {
            unexplainedHpDrop += Math.max(0.0, settledAccountingHp - 1.0);
        }
        settledAccountingHp = 1.0;
        clampedLiveHp = 1.0;
        finalHp = 1.0;
        remainingOneAfterFailedDying = true;
    }

    // ---- death ----

    /**
     * Death settlement. DYING-confirmed deaths add nothing (the final 1.0 was already attributed).
     * A failed DYING entry books the remaining 1.0 as unexplained. Otherwise a same-tick lethal
     * pending hit (①② only — the sitting/perch death rule, {@code dyingPhaseEntered == false}) is
     * settled with {@code effectiveAfterTotal = 0.0}; any other pending hit settles with its captured
     * after-total and the rest is unexplained.
     */
    public synchronized void onDeath(long tick, double liveHpAfterDeath) {
        if (deathSettled) {
            return;
        }
        if (dyingPhaseEntered) {
            // Already fully attributed at DYING confirmation; 1.0 -> 0.0 must not be re-counted.
        } else if (remainingOneAfterFailedDying) {
            unexplainedHpDrop += 1.0;
            remainingOneAfterFailedDying = false;
        } else if (pendingHit != null) {
            if (pendingHit.tick == tick && pendingHit.rawFinalDamage >= pendingHit.beforeTotal - EPS) {
                applyPendingWithAfter(0.0);
            } else {
                settlePendingCaptured();
                if (settledAccountingHp > EPS) {
                    unexplainedHpDrop += settledAccountingHp;
                }
            }
            pendingHit = null;
        } else if (settledAccountingHp > EPS) {
            unexplainedHpDrop += settledAccountingHp;
        }
        settledAccountingHp = 0.0;
        clampedLiveHp = clampHp(liveHpAfterDeath);
        finalHp = 0.0;
        deathSettled = true;
    }

    /** Books HP lost while the dragon was unloaded/tracked with a gap (§4.4 re-load rule). */
    public synchronized void addUnexplainedDrop(double amount) {
        if (!(amount > 0.0)) {
            return;
        }
        unexplainedHpDrop += amount;
        settledAccountingHp = Math.max(0.0, settledAccountingHp - amount);
        finalHp = settledAccountingHp;
    }

    // ---- crystals ----

    /**
     * Records a crystal break (duplicate crystal UUID is ignored). The break is buffered per tick so
     * same-tick crystal feedback/explosion damage with no direct player damager is attributed to the
     * destroyer by {@link #bufferDamage}.
     */
    public synchronized boolean recordCrystalBreak(UUID crystalUuid, UUID actorOrNull, long tick) {
        Objects.requireNonNull(crystalUuid, "crystalUuid");
        if (crystalByUuid.containsKey(crystalUuid)) {
            return false;
        }
        AttributionKind kind = actorOrNull != null ? AttributionKind.PLAYER : AttributionKind.UNKNOWN_NON_PLAYER;
        CrystalRecord record = new CrystalRecord(crystalUuid, actorOrNull, kind, tick);
        crystals.add(record);
        crystalByUuid.put(crystalUuid, record);
        crystalBufferByTick.computeIfAbsent(tick, ignored -> new ArrayList<>()).add(record);
        return true;
    }

    /**
     * Same-tick crystal chain attribution (retroactive): a crystal-feedback/explosion hit may be
     * buffered before the crystal break itself is recorded (event order within one tick). When the
     * break is later attributed to a destroyer, rewrite that tick's still-pending unknown hit —
     * or, if it already settled, the settled hit record and its bucket totals — to the destroyer.
     * Only the first unknown hit of the tick is rewritten; player-attributed hits are never touched.
     */
    public synchronized boolean retroactivelyAttributeCrystal(UUID crystalUuid, UUID destroyerOrNull, long tick) {
        CrystalRecord crystal = crystalUuid == null ? null : crystalByUuid.get(crystalUuid);
        UUID destroyer = destroyerOrNull != null ? destroyerOrNull
                : (crystal == null ? null : crystal.actorUuid());
        if (destroyer == null) {
            return false;
        }
        if (pendingHit != null && pendingHit.tick == tick
                && pendingHit.kind == AttributionKind.UNKNOWN_NON_PLAYER && pendingHit.actorUuid == null) {
            pendingHit.actorUuid = destroyer;
            pendingHit.kind = AttributionKind.PLAYER;
            return true;
        }
        for (int i = hits.size() - 1; i >= 0; i--) {
            HitRecord hit = hits.get(i);
            if (hit.tick() == tick && hit.kind() == AttributionKind.UNKNOWN_NON_PLAYER && hit.actorUuid() == null) {
                HitRecord rewritten = new HitRecord(hit.encounterId(), hit.hitSeq(), destroyer, AttributionKind.PLAYER,
                        hit.rawFinalDamage(), hit.effectiveHpDrop(), hit.tick(), hit.cause());
                hits.set(i, rewritten);
                // Track the rewritten seq: if this hit was already persisted as UNKNOWN, the
                // listener must UPDATE the durable row (actor/kind) instead of only appending new seqs.
                retroactivelyAttributedHits.removeIf(tracked -> tracked.hitSeq() == rewritten.hitSeq());
                retroactivelyAttributedHits.add(rewritten);
                unknownNonPlayerDamageTotal -= hit.effectiveHpDrop();
                attributedPlayerDamageTotal += hit.effectiveHpDrop();
                return true;
            }
        }
        return false;
    }

    // ---- internals ----

    private HitRecord settlePendingCaptured() {
        if (pendingHit == null) {
            return null;
        }
        return applyPendingWithAfter(pendingHit.afterTotal);
    }

    private HitRecord applyPendingWithAfter(double effectiveAfterTotal) {
        PendingHit pending = pendingHit;
        pendingHit = null;
        double drop = Math.max(0.0, pending.beforeTotal - effectiveAfterTotal);
        long seq = ++settledHitSeq;
        HitRecord hit = new HitRecord(encounterId, seq, pending.actorUuid, pending.kind, pending.rawFinalDamage, drop, pending.tick, pending.cause);
        hits.add(hit);
        if (pending.kind == AttributionKind.PLAYER) {
            attributedPlayerDamageTotal += drop;
        } else {
            unknownNonPlayerDamageTotal += drop;
        }
        settledAccountingHp = Math.max(0.0, effectiveAfterTotal);
        clampedLiveHp = clampHp(effectiveAfterTotal - pending.absorptionAfter);
        finalHp = settledAccountingHp;
        return hit;
    }

    private double clampHp(double hp) {
        if (Double.isNaN(hp)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(maxHealth, hp));
    }

    // ---- views ----

    public synchronized List<DragonPayoutPlanner.Participant> participants() {
        Map<UUID, Double> damage = new HashMap<>();
        for (HitRecord hit : hits) {
            if (hit.kind() == AttributionKind.PLAYER && hit.actorUuid() != null) {
                damage.merge(hit.actorUuid(), hit.effectiveHpDrop(), Double::sum);
            }
        }
        Map<UUID, Integer> crystalCounts = new HashMap<>();
        for (CrystalRecord crystal : crystals) {
            if (crystal.kind() == AttributionKind.PLAYER && crystal.actorUuid() != null) {
                crystalCounts.merge(crystal.actorUuid(), 1, Integer::sum);
            }
        }
        Map<UUID, DragonPayoutPlanner.Participant> merged = new HashMap<>();
        damage.forEach((uuid, dmg) -> merged.put(uuid, new DragonPayoutPlanner.Participant(uuid, dmg, crystalCounts.getOrDefault(uuid, 0))));
        crystalCounts.forEach((uuid, count) -> merged.putIfAbsent(uuid, new DragonPayoutPlanner.Participant(uuid, 0.0, count)));
        List<DragonPayoutPlanner.Participant> result = new ArrayList<>(merged.values());
        result.sort(Comparator.comparing(participant -> participant.playerUuid().toString()));
        return List.copyOf(result);
    }

    public synchronized boolean identityHolds() {
        double gross = grossHpDrop();
        boolean first = Math.abs(gross - (attributedPlayerDamageTotal + unknownNonPlayerDamageTotal + unexplainedHpDrop)) <= EPS;
        boolean second = Math.abs((gross - totalHealing) - (initialHp - finalHp)) <= EPS;
        return first && second;
    }

    public synchronized Map<UUID, Double> playerDamageTotals() {
        Map<UUID, Double> damage = new LinkedHashMap<>();
        for (DragonPayoutPlanner.Participant participant : participants()) {
            damage.put(participant.playerUuid(), participant.damage());
        }
        return Map.copyOf(damage);
    }

    public synchronized Map<UUID, Integer> playerCrystalCounts() {
        Map<UUID, Integer> counts = new LinkedHashMap<>();
        for (DragonPayoutPlanner.Participant participant : participants()) {
            if (participant.crystals() > 0) {
                counts.put(participant.playerUuid(), participant.crystals());
            }
        }
        return Map.copyOf(counts);
    }

    public String encounterId() { return encounterId; }
    public UUID dragonUuid() { return dragonUuid; }
    public UUID worldUuid() { return worldUuid; }
    public long bootGen() { return bootGen; }
    public double initialHp() { return initialHp; }
    public double maxHealth() { return maxHealth; }
    public long startedMs() { return startedMs; }

    public synchronized double settledAccountingHp() { return settledAccountingHp; }
    public synchronized double clampedLiveHp() { return clampedLiveHp; }
    public synchronized double finalHp() { return finalHp; }
    public synchronized boolean dyingPendingConfirm() { return dyingPendingConfirm; }
    public synchronized boolean dyingPhaseEntered() { return dyingPhaseEntered; }
    public synchronized boolean pendingHitPresent() { return pendingHit != null; }
    public synchronized long settledHitSeq() { return settledHitSeq; }
    public synchronized double totalHealing() { return totalHealing; }
    public synchronized double attributedPlayerDamageTotal() { return attributedPlayerDamageTotal; }
    public synchronized double unknownNonPlayerDamageTotal() { return unknownNonPlayerDamageTotal; }
    public synchronized double unexplainedHpDrop() { return unexplainedHpDrop; }
    public synchronized List<HitRecord> hits() { return List.copyOf(hits); }
    /** Settled hits rewritten by retroactive crystal attribution (latest value per hit_seq); may be empty. */
    public synchronized List<HitRecord> retroactivelyAttributedHits() { return List.copyOf(retroactivelyAttributedHits); }
    public synchronized List<CrystalRecord> crystals() { return List.copyOf(crystals); }

    public synchronized int attributedCrystalCount() {
        int count = 0;
        for (CrystalRecord crystal : crystals) {
            if (crystal.kind() == AttributionKind.PLAYER) {
                count++;
            }
        }
        return count;
    }

    public synchronized int unknownCrystalCount() {
        int count = 0;
        for (CrystalRecord crystal : crystals) {
            if (crystal.kind() == AttributionKind.UNKNOWN_NON_PLAYER) {
                count++;
            }
        }
        return count;
    }

    /** Derived gross drop; keeps the first identity true by construction. */
    public synchronized double grossHpDrop() {
        return attributedPlayerDamageTotal + unknownNonPlayerDamageTotal + unexplainedHpDrop;
    }

    public synchronized double unattributedDamage() {
        return unexplainedHpDrop + unknownNonPlayerDamageTotal;
    }
}
